package com.mango.core.sync

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mango.core.common.DefaultDispatcherProvider
import com.mango.core.common.Outcome
import com.mango.core.common.UuidV7Generator
import com.mango.core.data.repository.ChatOrganizationRepository
import com.mango.core.data.repository.DefaultConversationRepository
import com.mango.core.model.ConversationId
import kotlinx.coroutines.flow.first
import com.mango.core.common.MutableTimeProvider
import com.mango.core.common.NoOpLogger
import com.mango.core.common.RetryPolicy
import com.mango.core.data.outbox.OpType
import com.mango.core.data.outbox.OutboxJson
import com.mango.core.data.outbox.SendMessagePayload
import com.mango.core.data.outbox.UploadAttachmentPayload
import com.mango.core.data.mapper.toEntity
import com.mango.core.database.MangoDatabase
import com.mango.core.database.entity.AttachmentEntity
import com.mango.core.database.entity.ConversationEntity
import com.mango.core.database.entity.MessageEntity
import com.mango.core.database.entity.OutboxOperationEntity
import com.mango.core.database.entity.OutboxStatus
import com.mango.core.database.entity.UserEntity
import com.mango.core.model.ConversationType
import com.mango.core.model.MemberRole
import com.mango.core.model.MessageDeliveryStatus
import com.mango.core.model.MessageType
import com.mango.core.model.PresenceStatus
import com.mango.core.model.SyncStatus
import com.mango.core.network.AttachmentsRemoteDataSource
import com.mango.core.network.MessagingRemoteDataSource
import com.mango.core.network.TasksRemoteDataSource
import com.mango.core.network.api.AttachmentsApi
import com.mango.core.network.api.BlobTransferApi
import com.mango.core.network.api.MessagingApi
import com.mango.core.network.api.TasksApi
import com.mango.core.network.dto.SyncEventDto
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import java.io.File
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Группы и вложения на клиенте: очередь загрузки и применение событий.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
class GroupsAndAttachmentsSyncTest {

    private lateinit var server: MockWebServer
    private lateinit var database: MangoDatabase
    private lateinit var session: TestSession
    private lateinit var applier: EventApplier
    private lateinit var messaging: MessagingRemoteDataSource
    private lateinit var processor: OutboxProcessor

    private val time = MutableTimeProvider(Instant.ofEpochMilli(1_700_000_000_000))
    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false }

    private val me = "user-me"
    private val chat = "conv-1"

    @Before
    fun setUp() = runTest {
        server = MockWebServer()
        server.start()
        database = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            MangoDatabase::class.java,
        ).allowMainThreadQueries().build()
        session = TestSession(database)
        session.signIn(me)

        val retrofit = Retrofit.Builder()
            .baseUrl(server.url("/"))
            .client(OkHttpClient())
            .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
            .build()

        applier = EventApplier(database, json, NoOpLogger())
        messaging = MessagingRemoteDataSource(retrofit.create(MessagingApi::class.java))
        processor = OutboxProcessor(
            database = database,
            remote = messaging,
            tasksRemote = TasksRemoteDataSource(retrofit.create(TasksApi::class.java)),
            attachmentsRemote = AttachmentsRemoteDataSource(
                retrofit.create(AttachmentsApi::class.java),
                retrofit.create(BlobTransferApi::class.java),
            ),
            applier = applier,
            conflicts = TaskConflictNotifier(),
            time = time,
            logger = NoOpLogger(),
            accountGuard = session.guard,
            retryPolicy = RetryPolicy.Default,
        )

        database.userDao().upsert(UserEntity(me, "me", "Я", null, null, PresenceStatus.ONLINE, null, isMe = true, updatedAt = 1))
        database.conversationDao().upsert(
            ConversationEntity(
                id = chat, type = ConversationType.GROUP, title = "Команда", avatarUrl = null,
                mutedUntil = null, draft = null, myRole = MemberRole.MEMBER, leftAt = null, updatedAt = 1,
            ),
        )
    }

    @After
    fun tearDown() {
        database.close()
        server.close()
    }

    // ───────────────────────────── загрузка ─────────────────────────────

    @Test
    fun `файл загружается, затем уходит сообщение со ссылкой на него`() = runTest {
        val file = File.createTempFile("att", ".png").apply { writeBytes(ByteArray(1000) { it.toByte() }) }
        queueAttachmentMessage(file)

        respond(201, """{"attachmentId":"att-1","uploadUrl":"/v1/attachments/att-1/content?expires=1&signature=s","expiresAt":"2026-11-13T10:00:00Z","uploaded":false}""")
        respond(204, "")
        respond(201, serverMessage(clientMsgId = "msg-local", id = "msg-server"))

        // A single worker execution must drain the upload and its dependent message.
        processor.runUntilIdle()
        assertEquals(false, processor.hasPendingWork())

        val ticket = server.takeRequest()
        assertEquals("/v1/attachments/upload-ticket", ticket.url.encodedPath)
        val upload = server.takeRequest()
        assertEquals("PUT", upload.method)
        assertEquals(1000L, upload.bodySize)
        assertNull(upload.headers["Authorization"], "Токен не должен уходить по ссылке хранилища")
        val send = server.takeRequest()
        assertTrue(send.body!!.utf8().contains("\"attachmentIds\":[\"att-1\"]"), send.body!!.utf8())

        val attachment = database.attachmentDao().findById("att-1")!!
        assertEquals("msg-server", attachment.messageId, "Вложение переехало на серверный id сообщения")
        assertEquals(file.path, attachment.localUri, "Свой файл не нужно скачивать заново")
        assertEquals(SyncStatus.SYNCED, attachment.syncStatus)
        assertTrue(database.outboxDao().all().isEmpty())
    }

    @Test
    fun `уже принятый файл не загружается повторно`() = runTest {
        val file = File.createTempFile("att", ".png").apply { writeBytes(ByteArray(10)) }
        queueAttachmentMessage(file)
        respond(200, """{"attachmentId":"att-1","uploadUrl":"/x","expiresAt":"2026-11-13T10:00:00Z","uploaded":true}""")

        processor.runOnce()

        assertEquals(1, server.requestCount, "После ответа «уже загружен» передачи нет")
        assertNull(database.outboxDao().findByClientOpId("upload-1"))
    }

    @Test
    fun `отказ в загрузке помечает и сообщение — оно не повиснет в «отправляется»`() = runTest {
        val file = File.createTempFile("att", ".png").apply { writeBytes(ByteArray(10)) }
        queueAttachmentMessage(file)
        respond(415, """{"code":"UNSUPPORTED_MEDIA_TYPE","message":"Тип файла не поддерживается"}""")

        processor.runOnce()

        assertEquals(SyncStatus.FAILED, database.attachmentDao().findById("att-1")!!.syncStatus)
        val message = database.messageDao().findById("msg-local")!!
        assertEquals(MessageDeliveryStatus.FAILED, message.deliveryStatus)
        assertEquals(OutboxStatus.FAILED, database.outboxDao().findByClientOpId("msg-local")!!.status)
    }

    @Test
    fun `удалённый с устройства файл — окончательный отказ, а не вечные повторы`() = runTest {
        queueAttachmentMessage(File("/does/not/exist.png"))

        processor.runOnce()

        assertEquals(0, server.requestCount)
        assertEquals(MessageDeliveryStatus.FAILED, database.messageDao().findById("msg-local")!!.deliveryStatus)
    }

    // ───────────────────────────── события ─────────────────────────────

    @Test
    fun `исключение самого пользователя убирает группу с устройства`() = runTest {
        database.messageDao().upsert(localMessage("m-1", body = "старое"))

        applier.applyBatch(listOf(event(1, "CONVERSATION_MEMBER_REMOVED", """{"conversationId":"$chat","userId":"$me"}""")))

        assertNull(database.conversationDao().findById(chat))
        assertNull(database.messageDao().findById("m-1"), "Переписка удалена вместе с группой")
    }

    @Test
    fun `исключение другого участника убирает только его`() = runTest {
        applier.applyBatch(
            listOf(
                event(1, "CONVERSATION_MEMBER_ADDED", """{"conversationId":"$chat","members":[${member("user-b", "Борис")}]}"""),
                event(2, "CONVERSATION_MEMBER_REMOVED", """{"conversationId":"$chat","userId":"user-b"}"""),
            ),
        )

        assertNotNull(database.conversationDao().findById(chat))
        assertTrue(database.conversationDao().membersOf(chat).none { it.userId == "user-b" })
    }

    @Test
    fun `сведения об участнике-себе не сбрасывают отметку «это я»`() = runTest {
        applier.applyBatch(
            listOf(event(1, "CONVERSATION_MEMBER_UPDATED", """{"conversationId":"$chat","member":${member(me, "Я", "ADMIN")}}""")),
        )

        assertEquals(me, database.userDao().currentUserId(), "Без отметки приложение не знает, кто вошёл")
        assertEquals(MemberRole.ADMIN, database.conversationDao().roleOf(chat, me))
    }

    @Test
    fun pagingDeduplicatesConversationsAndSupportsLegacyLastPage() = runTest {
        val repo = DefaultConversationRepository(database, messaging, UuidV7Generator(), time, DefaultDispatcherProvider())
        val one = conversationDto("Первый")
        val duplicate = conversationDto("Дубликат")
        val two = conversationDto("Второй").replace(chat, "conv-2")
        respond(200, """{"items":[$one],"lastEventId":3,"nextCursor":"next +/>"}""")
        respond(200, """{"items":[$duplicate,$two],"lastEventId":4}""")
        assertTrue(repo.refresh() is Outcome.Success)
        assertEquals("200", server.takeRequest().url.queryParameter("limit"))
        assertEquals("next +/>", server.takeRequest().url.queryParameter("cursor"))
        assertEquals(setOf("Первый","Второй"), repo.observeConversations().first().map { it.title }.toSet())
    }

    @Test
    fun muteRequiresServerAcknowledgementAndKeepsOtherPreferences() = runTest {
        val repo = DefaultConversationRepository(database, messaging, UuidV7Generator(), time, DefaultDispatcherProvider())
        val dao = database.conversationDao()
        dao.setOrganization(chat, pinned = true, archived = false)
        val payload = conversationDto("Чат").dropLast(1)
        respond(200, """$payload,"mutedUntil":"9999-12-31T00:00:00Z"}""")
        assertTrue(repo.setMuted(ConversationId(chat), true) is Outcome.Success)
        val request = server.takeRequest()
        assertEquals("/v1/conversations/$chat/mute", request.url.encodedPath)
        assertEquals("""{"muted":true}""", request.body!!.utf8())
        respond(403, "{}")
        assertTrue(repo.setMuted(ConversationId(chat), false) is Outcome.Failure)
        assertNotNull(dao.findById(chat)!!.mutedUntil)
        respond(200, conversationDto("Чат"))
        assertTrue(repo.setMuted(ConversationId(chat), false) is Outcome.Success)
        assertNull(dao.findById(chat)!!.mutedUntil)
        assertTrue(dao.findById(chat)!!.isPinned)
    }

    @Test
    fun organizationUsesPartialUpdatesAndVersionedFoldersOnlyForCurrentAccount() = runTest {
        val repo = ChatOrganizationRepository(database, messaging, session.guard, DefaultDispatcherProvider())
        val dao = database.conversationDao()
        dao.updateDraft(chat, "черновик", 1)
        dao.advanceLastReadSeq(chat, 9)
        val payload = conversationDto("Чат").dropLast(1)
        respond(200, """$payload,"isPinned":true}""")
        assertTrue(repo.organize(ConversationId(chat), pinned = true) is Outcome.Success)
        val request = server.takeRequest()
        assertEquals("/v1/conversations/$chat/organization", request.url.encodedPath)
        assertEquals("""{"pinned":true}""", request.body!!.utf8())
        val stored = dao.findById(chat)!!
        assertTrue(stored.isPinned)
        assertEquals("черновик", stored.draft)
        assertEquals(9L, stored.lastReadSeq)

        respond(200, """{"items":[{"id":"f","title":"Проект","rule":"manual","version":3,"include":["$chat"]}]}""")
        assertTrue(repo.refreshFolders() is Outcome.Success)
        assertEquals("/v1/chat-folders", server.takeRequest().url.encodedPath)
        val folder = repo.folders().first().single()
        assertEquals(setOf(chat), folder.include)
        respond(409, "{}")
        assertTrue(repo.saveFolder(folder.copy(title = "Конфликт")) is Outcome.Failure)
        assertEquals(folder, repo.folders().first().single())
        val put = server.takeRequest()
        assertEquals("PUT", put.method)
        assertEquals("/v1/chat-folders/f", put.url.encodedPath)
        assertTrue(put.body!!.utf8().contains(""""version":3"""))
        respond(200, """{"version":4}""")
        assertTrue(repo.saveFolder(folder.copy(title = "Команда")) is Outcome.Success)
        server.takeRequest()
        val updated = repo.folders().first().single()
        assertEquals(4, updated.version)
        respond(200, """{"deleted":true}""")
        assertTrue(repo.saveFolder(updated, delete = true) is Outcome.Success)
        assertEquals("4", server.takeRequest().url.queryParameter("version"))
        assertTrue(repo.folders().first().isEmpty())
        session.signIn("someone-else")
        assertTrue(repo.organize(ConversationId(chat), archived = true) is Outcome.Failure)
        assertTrue(repo.refreshFolders() is Outcome.Failure)
        assertEquals(5, server.requestCount)
    }

    @Test
    fun organizationFollowsSnapshotWhileDraftAndReadStateStayIntact() = runTest {
        val dao = database.conversationDao()
        dao.updateDraft(chat, "черновик", 1)
        val payload = conversationDto("Чат").dropLast(1)
        applier.applyBatch(listOf(event(1, "CONVERSATION_UPDATED", """{"conversation":$payload,"isPinned":true}}""")))
        assertTrue(dao.findById(chat)!!.isPinned)
        applier.applyBatch(listOf(event(2, "CONVERSATION_UPDATED", """{"conversation":$payload,"isArchived":true}}""")))
        val archived = dao.findById(chat)!!
        assertTrue(archived.isArchived && !archived.isPinned)
        assertEquals("черновик", archived.draft)
    }

    @Test
    fun `обновление карточки чата не стирает черновик`() = runTest {
        database.conversationDao().updateDraft(chat, "недописанное", 2)

        applier.applyBatch(listOf(event(1, "CONVERSATION_UPDATED", """{"conversation":${conversationDto("Новое название")}}""")))

        val stored = database.conversationDao().findById(chat)!!
        assertEquals("Новое название", stored.title)
        assertEquals("недописанное", stored.draft)
    }

    @Test
    fun `системное сообщение хранит структуру события`() = runTest {
        applier.applyBatch(
            listOf(
                event(
                    1, "MESSAGE_CREATED",
                    """{"message":${serverMessage(
                        clientMsgId = "system:x", id = "sys-1", type = "SYSTEM",
                        extra = ""","system":{"kind":"MEMBERS_ADDED","actorId":"user-a","actorName":"Анна","targets":[{"userId":"user-b","name":"Борис"}]}""",
                    )}}""",
                ),
            ),
        )

        val stored = database.messageDao().findById("sys-1")!!
        assertEquals(MessageType.SYSTEM, stored.type)
        val domain = com.mango.core.data.mapper.SystemEventCodec.decode(stored.body)!!
        assertEquals(com.mango.core.model.SystemEventKind.MEMBERS_ADDED, domain.kind)
        assertEquals("Борис", domain.targets.single().name)
    }

    @Test
    fun `чужое вложение запоминается без локального файла`() = runTest {
        applier.applyBatch(
            listOf(
                event(
                    1, "MESSAGE_CREATED",
                    """{"message":${serverMessage(
                        clientMsgId = "their", id = "msg-2", type = "IMAGE",
                        extra = ""","attachments":[{"id":"att-9","mimeType":"image/png","sizeBytes":5,"fileName":"a.png","width":10,"height":20}]""",
                    )}}""",
                ),
            ),
        )

        val attachment = database.attachmentDao().findById("att-9")!!
        assertEquals("msg-2", attachment.messageId)
        assertNull(attachment.localUri)
        assertEquals(10, attachment.width)
    }

    // ─────────────────────────── вспомогательное ───────────────────────────

    private suspend fun queueAttachmentMessage(file: File) {
        database.messageDao().upsert(localMessage("msg-local", type = MessageType.IMAGE, pending = true))
        database.attachmentDao().upsert(
            AttachmentEntity(
                id = "att-1", messageId = "msg-local", taskId = null, mimeType = "image/png",
                sizeBytes = file.takeIf { it.exists() }?.length() ?: 10, fileName = "a.png", remoteUrl = null,
                localUri = file.path, width = null, height = null, durationMs = null,
                uploadProgress = 0f, syncStatus = SyncStatus.PENDING, createdAt = 1,
            ),
        )
        enqueue(
            "upload-1", OpType.UPLOAD_ATTACHMENT, "ATTACHMENT", "att-1",
            OutboxJson.encodeToString(
                UploadAttachmentPayload(
                    attachmentId = "att-1", conversationId = chat, localPath = file.path,
                    mimeType = "image/png", sizeBytes = file.takeIf { it.exists() }?.length() ?: 10,
                    sha256 = "0".repeat(64), fileName = "a.png",
                ),
            ),
        )
        enqueue(
            "msg-local", OpType.SEND_MESSAGE, "MESSAGE", "msg-local",
            OutboxJson.encodeToString(
                SendMessagePayload(chat, "msg-local", text = null, type = "IMAGE", attachmentIds = listOf("att-1")),
            ),
            dependsOn = "upload-1",
        )
    }

    private suspend fun enqueue(
        id: String,
        opType: String,
        entityType: String,
        entityId: String,
        payload: String,
        dependsOn: String? = null,
    ) = database.outboxDao().enqueue(
        OutboxOperationEntity(
            id = id, clientOpId = id, opType = opType, entityType = entityType, entityId = entityId,
            payloadJson = payload, status = if (dependsOn == null) OutboxStatus.PENDING else OutboxStatus.BLOCKED,
            attemptCount = 0, nextAttemptAt = 0, lastError = null, dependsOnOpId = dependsOn,
            createdAt = 1, updatedAt = 1,
        ),
    )

    private fun localMessage(
        id: String,
        type: MessageType = MessageType.TEXT,
        body: String? = null,
        pending: Boolean = false,
    ) = MessageEntity(
        id = id, conversationId = chat, senderId = me, clientMsgId = id, seq = if (pending) null else 1,
        type = type, body = body, replyToId = null, replyToSenderName = null, replyToSnapshot = null,
        forwardedFromId = null, forwardedFromSenderName = null,
        deliveryStatus = if (pending) MessageDeliveryStatus.PENDING else MessageDeliveryStatus.SENT,
        syncStatus = if (pending) SyncStatus.PENDING else SyncStatus.SYNCED,
        pinnedAt = null, editedAt = null, deletedAt = null, createdAt = 1,
    )

    private fun respond(code: Int, body: String) {
        server.enqueue(
            MockResponse.Builder().code(code).setHeader("Content-Type", "application/json").body(body).build(),
        )
    }

    private fun serverMessage(
        clientMsgId: String,
        id: String,
        type: String = "IMAGE",
        extra: String = ""","attachments":[{"id":"att-1","mimeType":"image/png","sizeBytes":1000,"fileName":"a.png"}]""",
    ) = """{"id":"$id","conversationId":"$chat","senderId":"$me","senderName":"Я","clientMsgId":"$clientMsgId",
        "seq":5,"type":"$type","createdAt":"2026-11-13T10:00:00Z"$extra}"""

    private fun member(id: String, name: String, role: String = "MEMBER") =
        """{"userId":"$id","username":"$id","displayName":"$name","role":"$role","joinedAt":"2026-11-13T10:00:00Z","lastReadSeq":0}"""

    private fun conversationDto(title: String) =
        """{"id":"$chat","type":"GROUP","title":"$title","memberCount":3,"myRole":"MEMBER","lastEventSeq":4,
            "lastReadSeq":0,"unreadCount":0,"createdAt":"2026-11-13T10:00:00Z","updatedAt":"2026-11-13T10:00:00Z"}"""

    private fun event(id: Long, type: String, payload: String) = SyncEventDto(
        id = id,
        scope = "CONVERSATION",
        scopeId = chat,
        type = type,
        payload = json.parseToJsonElement(payload),
        createdAt = Instant.ofEpochMilli(1_700_000_000_000),
    )
}
