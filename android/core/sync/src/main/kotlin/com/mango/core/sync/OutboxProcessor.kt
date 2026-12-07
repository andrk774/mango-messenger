package com.mango.core.sync

import androidx.room.withTransaction
import com.mango.core.common.AppError
import com.mango.core.common.Logger
import com.mango.core.common.Outcome
import com.mango.core.common.Redact
import com.mango.core.common.RetryPolicy
import com.mango.core.common.TimeProvider
import com.mango.core.data.outbox.AddTaskCommentPayload
import com.mango.core.data.outbox.CreateTaskPayload
import com.mango.core.data.outbox.DeleteMessagePayload
import com.mango.core.data.outbox.DeleteTaskPayload
import com.mango.core.data.outbox.PatchTaskPayload
import com.mango.core.data.outbox.SetTaskAssigneesPayload
import com.mango.core.data.outbox.EditMessagePayload
import com.mango.core.data.outbox.MarkReadPayload
import com.mango.core.data.outbox.OpType
import com.mango.core.data.outbox.OutboxJson
import com.mango.core.data.outbox.SendMessagePayload
import com.mango.core.database.MangoDatabase
import com.mango.core.database.entity.OutboxOperationEntity
import com.mango.core.database.entity.OutboxStatus
import com.mango.core.model.MessageDeliveryStatus
import com.mango.core.model.SyncStatus
import com.mango.core.common.map
import com.mango.core.network.MessagingRemoteDataSource
import com.mango.core.network.TasksRemoteDataSource
import com.mango.core.network.AttachmentsRemoteDataSource
import com.mango.core.network.dto.UploadTicketRequestDto
import com.mango.core.data.outbox.UploadAttachmentPayload
import java.io.File
import java.time.Instant
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton

/** Итог одного прохода по очереди. */
data class OutboxRunResult(
    val processed: Int,
    val failed: Int,
    val retriesScheduled: Int,
) {
    val hasWork: Boolean get() = processed + failed + retriesScheduled > 0
}

/**
 * Отправка операций из очереди на сервер.
 *
 * Это недостающее звено между локальной записью и сервером: репозитории
 * уже кладут операции в очередь, схема уже гарантирует отсутствие
 * дубликатов — здесь операции наконец уезжают.
 *
 * Повтор при неизвестном исходе безопасен: ключом идемпотентности служит
 * `clientMsgId`, и сервер возвращает ранее созданное сообщение вместо
 * создания второго.
 */
@Singleton
class OutboxProcessor @Inject constructor(
    private val database: MangoDatabase,
    private val remote: MessagingRemoteDataSource,
    private val tasksRemote: TasksRemoteDataSource,
    private val attachmentsRemote: AttachmentsRemoteDataSource,
    private val applier: EventApplier,
    private val conflicts: TaskConflictNotifier,
    private val time: TimeProvider,
    private val logger: Logger,
    private val accountGuard: com.mango.core.data.session.AccountGuard,
    private val retryPolicy: RetryPolicy = RetryPolicy.Default,
) {

    private val outboxDao = database.outboxDao()
    private val messageDao = database.messageDao()
    private val conversationDao = database.conversationDao()
    private val attachmentDao = database.attachmentDao()

    /**
     * Один проход выполняется в единственном экземпляре.
     *
     * Запуск по расписанию, по появлению сети и вручную может совпасть.
     * Без замка две копии прохода взяли бы одни и те же операции
     * и отправили каждую дважды — от дубликата спасла бы только
     * серверная идемпотентность, но лишние запросы ни к чему.
     */
    private val runMutex = Mutex()

    suspend fun hasPendingWork(): Boolean = outboxDao.all().any {
        it.opType in SUPPORTED_OP_TYPES && it.status in listOf(OutboxStatus.PENDING, OutboxStatus.IN_FLIGHT, OutboxStatus.BLOCKED)
    }

    /** Drain newly unblocked dependencies, with a bound for one worker execution. */
    suspend fun runUntilIdle(maxBatches: Int = 10): OutboxRunResult {
        var total = OutboxRunResult(0, 0, 0)
        repeat(maxBatches) {
            val batch = runOnce()
            total = OutboxRunResult(total.processed + batch.processed, total.failed + batch.failed, total.retriesScheduled + batch.retriesScheduled)
            if (batch.processed == 0 && batch.failed == 0) return total
        }
        return total
    }

    suspend fun runOnce(limit: Int = BATCH_SIZE): OutboxRunResult = runMutex.withLock {
        // Очередь принадлежит владельцу базы. Без подтверждённой сессии
        // того же пользователя ни одна операция не уходит и не теряет попыток.
        accountGuard.withVerifiedOwner { runOnceVerified(limit) } ?: run {
            logger.i(TAG, "очередь не обрабатывается: владелец сессии не подтверждён")
            OutboxRunResult(0, 0, 0)
        }
    }

    private suspend fun runOnceVerified(limit: Int): OutboxRunResult {
        val now = time.nowMillis()

        // Восстановление после обрыва: операции, оставшиеся в полёте,
        // возвращаются в очередь. Повтор безопасен по построению.
        outboxDao.recoverInFlight(now)
        outboxDao.unblockResolved(now)

        val batch = outboxDao.nextBatchOfTypes(now, SUPPORTED_OP_TYPES, limit)
        if (batch.isEmpty()) return OutboxRunResult(0, 0, 0)

        var processed = 0
        var failed = 0
        var retries = 0

        for (operation in batch) {
            outboxDao.updateStatus(operation.id, OutboxStatus.IN_FLIGHT, time.nowMillis())

            when (val outcome = dispatch(operation)) {
                is Outcome.Success -> {
                    // Delete and apply in one durable commit. A crash or storage
                    // failure must leave the original idempotency key available
                    // for retry, and must not unblock dependent operations.
                    database.withTransaction {
                        // Pending task patches are overlaid by the applier, so
                        // remove this acknowledged patch before applying its reply.
                        outboxDao.delete(operation.id)
                        outcome.value.invoke()
                        outboxDao.unblockResolved(time.nowMillis())
                    }
                    outcome.value.notifyCommitted()
                    processed++
                }

                is Outcome.Failure -> {
                    val error = outcome.error
                    if (error == AppError.Unauthorized) {
                        // Сервер не признал сессию даже после попытки обновления.
                        // Вина не операции: она возвращается в очередь без
                        // расхода попытки, а остаток порции не отправляется.
                        // Следующий проход начнётся только с подтверждённой сессией.
                        outboxDao.updateStatus(operation.id, OutboxStatus.PENDING, time.nowMillis())
                        retries++
                        break
                    }
                    if (retryPolicy.shouldRetry(error, operation.attemptCount)) {
                        val delay = retryPolicy.effectiveDelayMillis(error, operation.attemptCount)
                        val retryAt = time.nowMillis().let { now ->
                            if (now > Long.MAX_VALUE - delay) Long.MAX_VALUE else now + delay
                        }
                        outboxDao.scheduleRetry(
                            id = operation.id,
                            nextAttemptAt = retryAt,
                            error = error::class.simpleName,
                            nowMillis = time.nowMillis(),
                        )
                        retries++
                    } else {
                        // Повтор не изменит исход: операция остаётся
                        // в очереди со статусом отказа, и решение
                        // принимает пользователь.
                        database.withTransaction {
                            outboxDao.markFailed(
                                operation.id,
                                error = describe(error),
                                nowMillis = time.nowMillis(),
                            )
                            markEntityFailed(operation)
                            failDependents(operation)
                        }
                        failed++
                    }
                }
            }
        }

        logger.i(
            TAG,
            "очередь: отправлено $processed, отложено $retries, отклонено $failed",
        )
        return OutboxRunResult(processed, failed, retries)
    }

    /**
     * Отправка операции.
     *
     * Успех несёт действие «применить ответ сервера», которое выполняется
     * после удаления операции из очереди (см. [runOnce]).
     */
    private suspend fun dispatch(operation: OutboxOperationEntity): Outcome<LocalCommit> {
        // An operation queued before enrollment must not leak its plaintext after
        // the conversation has switched transports. Keep it visible as failed.
        val payload = runCatching { OutboxJson.parseToJsonElement(operation.payloadJson) as? kotlinx.serialization.json.JsonObject }.getOrNull()
        val group = (payload?.get("conversationId") as? kotlinx.serialization.json.JsonPrimitive)?.content
            ?: if (operation.entityType == "MESSAGE") messageDao.findById(operation.entityId)?.conversationId else null
        if (group != null && database.conversationDao().findById(group)?.e2eeRequired == true && operation.opType != OpType.SAVE_DRAFT) {
            return Outcome.Failure(AppError.Validation(mapOf("encryption" to "Чат защищён. Операция старого формата не отправлена.")))
        }
        return when (operation.opType) {
            OpType.SEND_MESSAGE -> sendMessage(operation)
            OpType.EDIT_MESSAGE -> editMessage(operation)
            OpType.DELETE_MESSAGE -> deleteMessage(operation)
            OpType.MARK_READ -> markRead(operation)
            OpType.UPLOAD_ATTACHMENT -> uploadAttachment(operation)

            // Черновик живёт только на устройстве: серверного хранения
            // для него нет, поэтому операция просто считается выполненной.
            OpType.SAVE_DRAFT -> Outcome.Success(NOTHING)

            OpType.CREATE_TASK -> createTask(operation)
            OpType.PATCH_TASK -> patchTask(operation)
            OpType.DELETE_TASK -> deleteTask(operation)
            OpType.SET_TASK_ASSIGNEES -> setAssignees(operation)
            OpType.ADD_TASK_COMMENT -> addComment(operation)

            else -> Outcome.Failure(
                AppError.Unknown(
                    IllegalStateException("Операция ${operation.opType} не поддерживается"),
                ),
            )
        }
    }

    // ─────────────────────────── сообщения ───────────────────────────

    private suspend fun sendMessage(operation: OutboxOperationEntity): Outcome<LocalCommit> {
        val payload = decode<SendMessagePayload>(operation) ?: return malformed(operation)

        return remote.sendMessage(
            conversationId = payload.conversationId,
            clientMsgId = payload.clientMsgId,
            body = payload.text,
            replyToId = payload.replyToId,
            type = payload.type,
            attachmentIds = payload.attachmentIds,
        ).map { message ->
            // Ответ применяется тем же кодом, что и событие из сокета:
            // одно место, где серверное сообщение попадает в базу.
            LocalCommit { applier.applyServerMessage(message) }
        }
    }

    private suspend fun editMessage(operation: OutboxOperationEntity): Outcome<LocalCommit> {
        val payload = decode<EditMessagePayload>(operation) ?: return malformed(operation)
        return remote.editMessage(payload.messageId, payload.text)
            .map { message -> LocalCommit { applier.applyServerMessage(message) } }
    }

    private suspend fun deleteMessage(operation: OutboxOperationEntity): Outcome<LocalCommit> {
        val payload = decode<DeleteMessagePayload>(operation) ?: return malformed(operation)
        return remote.deleteMessage(payload.messageId).map { NOTHING }
    }

    private suspend fun markRead(operation: OutboxOperationEntity): Outcome<LocalCommit> {
        val payload = decode<MarkReadPayload>(operation) ?: return malformed(operation)
        return remote.markRead(payload.conversationId, payload.seq).map {
            LocalCommit {
                // A confirmed read cursor also completes older failed read receipts.
                // Never clear unrelated conversations or receipts beyond this cursor.
                outboxDao.all().filter { it.opType == OpType.MARK_READ && it.status == OutboxStatus.FAILED }
                    .forEach { stale ->
                        val old = runCatching { OutboxJson.decodeFromString<MarkReadPayload>(stale.payloadJson) }.getOrNull()
                        if (old != null && old.conversationId == payload.conversationId && old.seq <= payload.seq) {
                            outboxDao.delete(stale.id)
                        }
                    }
            }
        }
    }

    // ──────────────────────────── вложения ────────────────────────────

    /**
     * Загрузка файла: разрешение → передача содержимого.
     *
     * Разрешение запрашивается при каждой попытке: оно живёт 15 минут,
     * а между попытками может пройти больше. Повторный запрос с тем же
     * идентификатором безопасен; если файл уже принят (ответ на прошлую
     * попытку потерялся), сервер так и скажет, и передача пропускается.
     */
    private suspend fun uploadAttachment(operation: OutboxOperationEntity): Outcome<LocalCommit> {
        val payload = decode<UploadAttachmentPayload>(operation) ?: return malformed(operation)
        val file = File(payload.localPath)
        if (!file.isFile) {
            return Outcome.Failure(AppError.Validation(mapOf("file" to "Файл больше недоступен на устройстве")))
        }

        val ticket = attachmentsRemote.uploadTicket(
            UploadTicketRequestDto(
                attachmentId = payload.attachmentId,
                conversationId = payload.conversationId,
                mimeType = payload.mimeType,
                sizeBytes = payload.sizeBytes,
                checksumSha256 = payload.sha256,
                fileName = payload.fileName,
                width = payload.width,
                height = payload.height,
                durationMs = payload.durationMs,
            ),
        )
        val done = LocalCommit { attachmentDao.updateStatus(payload.attachmentId, SyncStatus.SYNCED, null) }

        return when (ticket) {
            is Outcome.Failure -> ticket
            is Outcome.Success ->
                if (ticket.value.uploaded) {
                    Outcome.Success(done)
                } else {
                    attachmentsRemote.upload(ticket.value.uploadUrl, file, payload.mimeType) { progress ->
                        attachmentDao.updateProgressBlocking(payload.attachmentId, progress)
                    }.map { done }
                }
        }
    }

    /**
     * Отказ операции, от которой зависят другие.
     *
     * Сообщение, ждущее загрузки файла, без неё не уйдёт никогда: оставлять
     * его в очереди «заблокированным» значило бы показывать пользователю
     * вечное «отправляется». Оно получает отказ вместе с загрузкой.
     */
    private suspend fun failDependents(operation: OutboxOperationEntity) {
        outboxDao.blockedDependentsOf(operation.clientOpId).forEach { dependent ->
            outboxDao.markFailed(dependent.id, error = "Не выполнена операция, от которой зависит эта", nowMillis = time.nowMillis())
            markEntityFailed(dependent)
            failDependents(dependent)
        }
    }

    // ───────────────────────────── задачи ─────────────────────────────

    private suspend fun createTask(operation: OutboxOperationEntity): Outcome<LocalCommit> {
        val payload = decode<CreateTaskPayload>(operation) ?: return malformed(operation)

        return tasksRemote.create(
            taskId = payload.taskId,
            title = payload.title,
            description = payload.description,
            priority = payload.priority,
            dueAt = payload.dueAtMillis?.let(Instant::ofEpochMilli),
            conversationId = payload.conversationId,
            parentTaskId = payload.parentTaskId,
            assigneeIds = payload.assigneeIds,
            sourceMessageId = payload.sourceMessageId,
        ).map { task -> LocalCommit { applier.applyServerTask(task) } }
    }

    /**
     * Частичное изменение задачи.
     *
     * Сервер разрешает конфликт по полям и возвращает итог вместе со
     * списком полей, где его версия победила. Итог записывается как
     * истина; о проигравших полях сообщается интерфейсу — пользователь
     * должен узнать, что его правка не прошла, а не обнаружить это сам.
     */
    private suspend fun patchTask(operation: OutboxOperationEntity): Outcome<LocalCommit> {
        val payload = decode<PatchTaskPayload>(operation) ?: return malformed(operation)

        return tasksRemote.patch(
            taskId = payload.taskId,
            baseVersion = payload.baseVersion,
            changedFields = payload.changedFields,
            fieldTimestamps = payload.fieldTimestamps,
        ).map { response ->
            LocalCommit(notifyCommitted = {
                if (response.conflicts.isNotEmpty()) {
                    conflicts.report(TaskConflict(response.task.id, response.task.title, response.conflicts))
                }
            }) {
                applier.applyServerTask(response.task)
            }
        }
    }

    private suspend fun deleteTask(operation: OutboxOperationEntity): Outcome<LocalCommit> {
        val payload = decode<DeleteTaskPayload>(operation) ?: return malformed(operation)
        return tasksRemote.delete(payload.taskId).map { NOTHING }
    }

    private suspend fun setAssignees(operation: OutboxOperationEntity): Outcome<LocalCommit> {
        val payload = decode<SetTaskAssigneesPayload>(operation) ?: return malformed(operation)
        return tasksRemote.assignees(payload.taskId, payload.add, payload.remove)
            .map { task -> LocalCommit { applier.applyServerTask(task) } }
    }

    private suspend fun addComment(operation: OutboxOperationEntity): Outcome<LocalCommit> {
        val payload = decode<AddTaskCommentPayload>(operation) ?: return malformed(operation)
        // Идентификатор локальной копии служит ключом дедупликации:
        // повтор после обрыва не создаст второй комментарий.
        return tasksRemote.addComment(payload.taskId, clientOpId = payload.commentId, body = payload.body)
            .map { comment -> LocalCommit { applier.applyServerComment(comment) } }
    }

    /**
     * Помечает связанную запись как не отправленную.
     *
     * Без этого сообщение осталось бы в состоянии «отправляется» навсегда,
     * и пользователь не узнал бы, что оно не ушло.
     */
    private suspend fun markEntityFailed(operation: OutboxOperationEntity) {
        when (operation.entityType) {
            "MESSAGE" -> messageDao.updateStatus(
                id = operation.entityId,
                status = MessageDeliveryStatus.FAILED,
                syncStatus = SyncStatus.FAILED,
            )

            "TASK" -> database.taskDao().updateSyncStatus(operation.entityId, SyncStatus.FAILED)

            "ATTACHMENT" -> attachmentDao.updateStatus(operation.entityId, SyncStatus.FAILED, null)
        }
    }

    private inline fun <reified T> decode(operation: OutboxOperationEntity): T? =
        runCatching { OutboxJson.decodeFromString<T>(operation.payloadJson) }
            .onFailure {
                logger.e(
                    TAG,
                    "не удалось разобрать операцию ${Redact.id(operation.clientOpId)}",
                    it,
                )
            }
            .getOrNull()

    /**
     * Операция с нечитаемым содержимым.
     *
     * Повторять бессмысленно: содержимое не станет корректным само собой.
     * Такое возможно после обновления приложения, изменившего формат.
     */
    private fun malformed(operation: OutboxOperationEntity): Outcome<Nothing> =
        Outcome.Failure(
            AppError.Validation(
                mapOf("payload" to "Операция ${operation.opType} записана в неизвестном формате"),
            ),
        )

    private fun describe(error: AppError): String = when (error) {
        is AppError.Validation -> error.fieldErrors.values.firstOrNull() ?: "Данные отклонены"
        AppError.Forbidden -> "Нет прав на операцию"
        is AppError.NotFound -> "Объект не найден"
        is AppError.Conflict -> "Конфликт изменений"
        else -> error::class.simpleName ?: "Ошибка"
    }

    companion object {
        const val BATCH_SIZE = 20
        private const val TAG = "OutboxProcessor"

        /**
         * Типы операций, которые принимает текущая версия сервера.
         *
         * Выборка из очереди фильтруется по этому списку: операция, которую
         * сервер ещё не умеет принимать, не должна занимать порцию и мешать
         * отправке остальных.
         */
        val SUPPORTED_OP_TYPES = listOf(
            OpType.SEND_MESSAGE,
            OpType.EDIT_MESSAGE,
            OpType.DELETE_MESSAGE,
            OpType.MARK_READ,
            OpType.SAVE_DRAFT,
            OpType.CREATE_TASK,
            OpType.PATCH_TASK,
            OpType.DELETE_TASK,
            OpType.SET_TASK_ASSIGNEES,
            OpType.ADD_TASK_COMMENT,
            OpType.UPLOAD_ATTACHMENT,
        )

        private val NOTHING = LocalCommit { }
    }
}

/**
 * Database changes committed atomically with removing the outbox operation.
 * UI notifications are emitted only after the transaction succeeds.
 */
private class LocalCommit(
    val notifyCommitted: () -> Unit = {},
    private val apply: suspend () -> Unit,
) {
    suspend operator fun invoke() = apply()
}

/** Правка задачи, проигравшая конкурирующему изменению. */
data class TaskConflict(
    val taskId: String,
    val taskTitle: String,
    val fields: List<String>,
)

/**
 * Канал уведомлений о проигравших правках.
 *
 * Обработка очереди идёт в фоне, без экрана; интерфейс подписывается сюда
 * и показывает «задача изменена на другом устройстве». Канал не хранит
 * историю: уведомление нужно, только пока пользователь смотрит на экран,
 * а сама проигравшая правка сохранена в истории задачи на сервере.
 */
@Singleton
class TaskConflictNotifier @Inject constructor() {
    private val _conflicts = kotlinx.coroutines.flow.MutableSharedFlow<TaskConflict>(
        extraBufferCapacity = 16,
        onBufferOverflow = kotlinx.coroutines.channels.BufferOverflow.DROP_OLDEST,
    )
    val conflicts: kotlinx.coroutines.flow.SharedFlow<TaskConflict> = _conflicts

    fun report(conflict: TaskConflict) {
        _conflicts.tryEmit(conflict)
    }
}
