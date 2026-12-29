package com.mango.backend.app

import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import com.mango.backend.common.queryOne

import com.mango.backend.common.accountSessionAllowed

import com.mango.backend.notifications.FcmPushProvider
import com.mango.backend.notifications.LoggingPushProvider
import com.mango.backend.notifications.PushProvider
import com.mango.backend.notifications.PushRepository
import com.mango.backend.notifications.PushService
import com.mango.backend.notifications.PushingEventBus
import com.mango.backend.notifications.ReminderScheduler
import com.mango.backend.notifications.notificationsRoutes
import com.mango.backend.storage.AttachmentService
import com.mango.backend.storage.AttachmentsRepository
import com.mango.backend.storage.FileSystemBlobStorage
import com.mango.backend.storage.UrlSigner
import com.mango.backend.storage.attachmentsRoutes
import java.nio.file.Path
import com.mango.backend.auth.AuthRepository
import com.mango.backend.auth.AuthService
import com.mango.backend.auth.JWT_AUTH
import com.mango.backend.auth.LoggingMailSender
import com.mango.backend.auth.MailSender
import com.mango.backend.auth.PasswordHasher
import com.mango.backend.auth.SmtpMailSender
import com.mango.backend.auth.TokenService
import com.mango.backend.auth.authRoutes
import com.mango.backend.auth.federatedAuthRoutes
import com.mango.backend.common.ApiJson
import com.mango.backend.common.AppConfig
import com.mango.backend.common.RateLimits
import com.mango.backend.common.Database
import com.mango.backend.common.InMemoryRateLimiter
import com.mango.backend.common.RedisRateLimiter
import com.mango.backend.common.InMemorySessionRevocations
import com.mango.backend.common.RedisSessionRevocations
import com.mango.backend.common.SessionRevocations
import com.mango.backend.common.RateLimiter
import com.mango.backend.common.SystemTime
import com.mango.backend.common.TimeSource
import com.mango.backend.common.UuidV7Generator
import com.mango.backend.messaging.ConversationService
import com.mango.backend.messaging.MessageService
import com.mango.backend.messaging.MessagingRepository
import com.mango.backend.messaging.messagingRoutes
import com.mango.backend.messaging.e2ee.e2eeRoutes
import com.mango.backend.realtime.DEFAULT_AUTH_TIMEOUT_MILLIS
import com.mango.backend.realtime.HEARTBEAT_SECONDS
import com.mango.backend.realtime.LocalEventBus
import com.mango.backend.realtime.RedisEventBus
import com.mango.backend.realtime.WebSocketHub
import com.mango.backend.realtime.realtimeRoutes
import com.mango.backend.sync.EventBus
import com.mango.backend.sync.EventLog
import com.mango.backend.sync.SyncService
import com.mango.backend.sync.syncRoutes
import com.mango.backend.tasks.TaskService
import com.mango.backend.tasks.TasksRepository
import com.mango.backend.tasks.KanbanService
import com.mango.backend.tasks.kanbanRoutes
import com.mango.backend.tasks.tasksRoutes
import com.mango.backend.tasks.automationTaskRoutes
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.Application
import io.ktor.server.application.install
import io.ktor.server.auth.Authentication
import io.ktor.server.auth.jwt.JWTPrincipal
import io.ktor.server.auth.jwt.jwt
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import io.ktor.server.plugins.calllogging.CallLogging
import io.ktor.server.plugins.callid.CallId
import io.ktor.server.plugins.callid.callIdMdc
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.plugins.defaultheaders.DefaultHeaders
import io.ktor.server.websocket.WebSockets
import io.ktor.server.websocket.pingPeriod
import io.ktor.server.websocket.timeout
import kotlin.time.Duration.Companion.seconds
import io.ktor.server.routing.routing
import org.slf4j.LoggerFactory
import org.slf4j.event.Level
import java.util.UUID

private val log = LoggerFactory.getLogger("MangoBackend")

fun main(args: Array<String>) {
    if (args.isNotEmpty()) {
        kotlin.system.exitProcess(runOwnerCommand(args))
    }
    val config = AppConfig.load()
    com.mango.backend.common.ErrorReporter.installLogging()
    log.info("запуск Mango backend, окружение {}", config.environment)

    if (config.database.runMigrations) {
        Migrations.run(config.database)
    }

    val database = Database(
        jdbcUrl = config.database.jdbcUrl,
        username = config.database.username,
        password = config.database.password,
        poolSize = config.database.poolSize,
    )

    // Почта включается настройкой: в окружении без SMTP письма уходят
    // только в журнал, и регистрация всё равно работает.
    val mailSender: MailSender = if (config.mail.enabled) {
        SmtpMailSender(config.mail)
    } else {
        LoggingMailSender()
    }

    // Реестр подключений этого процесса и способ доставки событий.
    // Redis нужен только для нескольких экземпляров; при одном достаточно
    // локальной доставки, и лишняя зависимость в разработке не требуется.
    // Счётчики ограничения частоты: общие при наличии Redis, иначе локальные.
    val rateLimiter = if (config.redis.enabled) {
        RedisRateLimiter(config.redis.url)
    } else {
        InMemoryRateLimiter(SystemTime)
    }

    // Список отозванных сессий. Закрывает окно, в котором уже выданный
    // access token продолжал бы работать после закрытия сессии.
    val revocations = if (config.redis.enabled) {
        RedisSessionRevocations(config.redis.url)
    } else {
        InMemorySessionRevocations(SystemTime)
    }

    val hub = WebSocketHub()
    val eventBus = if (config.redis.enabled) {
        RedisEventBus(config.redis.url, hub)
    } else {
        LocalEventBus(hub)
    }

    val pushProvider = pushProviderFor(config)

    val server = embeddedServer(
        factory = Netty,
        port = config.http.port,
        host = config.http.host,
    ) {
        mangoModule(
            config = config,
            database = database,
            mailSender = mailSender,
            rateLimiter = rateLimiter,
            hub = hub,
            eventBus = eventBus,
            revocations = revocations,
            pushProvider = pushProvider,
            startBackgroundJobs = true,
            e2eeStaging = System.getenv("MANGO_E2EE_STAGING") == "true" && config.environment != AppConfig.Environment.PRODUCTION,
        )
    }

    // Корректная остановка: Netty дорабатывает принятые запросы, после чего
    // закрывается пул соединений. Без этого контейнер при деплое обрывал бы
    // запросы на полпути, а незакрытый пул держал бы соединения в PostgreSQL.
    Runtime.getRuntime().addShutdownHook(
        Thread {
            log.info("остановка сервера")
            server.stop(gracePeriodMillis = 3_000, timeoutMillis = 10_000)
            (eventBus as? AutoCloseable)?.let { runCatching(it::close) }
            (rateLimiter as? AutoCloseable)?.let { runCatching(it::close) }
            (revocations as? AutoCloseable)?.let { runCatching(it::close) }
            database.close()
        },
    )

    server.start(wait = true)
}

/**
 * Композиционный корень.
 *
 * Зависимости собираются вручную, без DI-контейнера: граф небольшой,
 * виден целиком, а отсутствие рефлексии означает, что ошибка связывания
 * обнаруживается компилятором, а не в рантайме при первом запросе.
 */
fun Application.mangoModule(
    config: AppConfig,
    database: Database,
    time: TimeSource = SystemTime,
    mailSender: MailSender = LoggingMailSender(),
    rateLimiter: RateLimiter = InMemoryRateLimiter(time),
    hub: WebSocketHub = WebSocketHub(),
    eventBus: EventBus = LocalEventBus(hub),
    wsAuthTimeoutMillis: Long = DEFAULT_AUTH_TIMEOUT_MILLIS,
    revocations: SessionRevocations = InMemorySessionRevocations(time),
    pushProvider: PushProvider = LoggingPushProvider(),
    startBackgroundJobs: Boolean = false,
    e2eeStaging: Boolean = false,
) {
    val ids = UuidV7Generator()
    val tokenService = TokenService(config.jwt, time)
    val passwordHasher = PasswordHasher(config.password)
    val authRepository = AuthRepository()
    val adminService = AdminService(database, config, time)
    val callSettings = if(config.environment == AppConfig.Environment.TEST) CallSettingsStore(database, ByteArray(32){43}) else CallSettingsStore(database)
    kotlinx.coroutines.runBlocking { adminService.migrateSmtpKey() }

    // Журнал событий — основа синхронизации. Рассылка в реальном времени
    // подключается отдельно: её отсутствие не теряет события, клиент
    // получит их при сверке по курсору.
    val eventLog = EventLog(time)
    val syncService = SyncService(database, eventLog)

    // Push уходит после фиксации изменения, на том экземпляре, где оно
    // произошло: шина событий оборачивается отправкой уведомлений.
    val pushService = PushService(
        database = database,
        repository = PushRepository(),
        authRepository = authRepository,
        provider = pushProvider,
        time = time,
    )
    val eventBus: EventBus = PushingEventBus(eventBus, pushService, this)
    if (startBackgroundJobs) ReminderScheduler(pushService).start(this)
    val noticePush = NoticeWebPush(database)
    val noticeBatches = NoticeBatches(database, adminService, eventLog, eventBus, mailSender, time)
    if (startBackgroundJobs) noticeBatches.start(this, noticePush)

    val messagingRepository = MessagingRepository()
    val conversationService = ConversationService(
        database = database,
        repository = messagingRepository,
        eventLog = eventLog,
        eventBus = eventBus,
        ids = ids,
        time = time,
    )
    val messageService = MessageService(
        database = database,
        repository = messagingRepository,
        eventLog = eventLog,
        eventBus = eventBus,
        ids = ids,
        time = time,
        rateLimiter = rateLimiter,
    )

    if(startBackgroundJobs) launch {
        while(isActive){
            kotlinx.coroutines.delay(5000)
            try { deliverScheduled(database, messageService) }
            catch(e:kotlinx.coroutines.CancellationException){throw e}
            catch(_:Exception){log.warn("Не удалось проверить очередь отложенных сообщений")}
            try { messageService.expireDue() }
            catch(e:kotlinx.coroutines.CancellationException){throw e}
            catch(_:Exception){log.warn("Не удалось обработать таймеры сообщений")}
        }
    }
    val taskService = TaskService(
        database = database,
        repository = TasksRepository(),
        eventLog = eventLog,
        eventBus = eventBus,
        ids = ids,
        time = time,
    )

    // Вложения: файлы в каталоге за интерфейсом BlobStorage (ADR-0019).
    val attachmentService = AttachmentService(
        database = database,
        repository = AttachmentsRepository(),
        storage = FileSystemBlobStorage(Path.of(config.storage.directory)),
        signer = UrlSigner(config.storage.signingKey),
        time = time,
        maxFileBytes = config.storage.maxFileBytes,
    )

    val authService = AuthService(
        database = database,
        repository = authRepository,
        passwordHasher = passwordHasher,
        tokens = tokenService,
        ids = ids,
        time = time,
        mail = adminService.mailSender(mailSender),
        revocations = revocations,
        accessTokenTtl = config.jwt.accessTokenTtl,
        federation = config.federation,
    )

    install(DefaultHeaders) {
        // Браузер не должен угадывать тип содержимого: это защита от
        // исполнения загруженного файла как скрипта.
        header("X-Content-Type-Options", "nosniff")
        header("X-Frame-Options", "DENY")
        header("Referrer-Policy", "no-referrer")
        header("Cache-Control", "no-store")
    }

    install(CallId) {
        // Идентификатор запроса: клиент может прислать свой, иначе
        // генерируется новый. Он возвращается в ошибке как traceId,
        // поэтому обращение пользователя сопоставимо с записью в журнале.
        header("X-Request-Id")
        generate { UUID.randomUUID().toString() }
        verify { it.isNotBlank() && it.length <= 128 }
        replyToHeader("X-Request-Id")
    }

    install(CallLogging) {
        level = Level.INFO
        callIdMdc("requestId")
        // Пути с токенами в запросе не логируются целиком: токен
        // восстановления приходит в теле, но ссылки могут нести его и в пути.
        filter { call -> !call.request.local.uri.startsWith("/v1/health") }
    }

    install(ContentNegotiation) {
        json(ApiJson)
    }

    install(WebSockets) {
        // Ping на уровне протокола: без него соединение молча умирает
        // за NAT и у мобильного оператора, а клиент продолжает считать,
        // что получает события.
        pingPeriod = HEARTBEAT_SECONDS.seconds
        timeout = (HEARTBEAT_SECONDS * 2).seconds
        maxFrameSize = 64L * 1024
        masking = false
    }

    install(Authentication) {
        jwt(JWT_AUTH) {
            realm = "mango"
            verifier(tokenService.verifier)
            validate { credential ->
                // Проверка подписи и срока уже выполнена verifier-ом.
                // Здесь проверяется наличие обязательных утверждений:
                // токен без идентификатора сессии бесполезен.
                val subject = credential.payload.subject
                val sessionId = credential.payload
                    .getClaim(TokenService.CLAIM_SESSION)
                    .asString()
                when {
                    subject.isNullOrBlank() || sessionId.isNullOrBlank() -> null

                    // Сессия могла быть закрыта раньше, чем истёк токен:
                    // при выходе, смене пароля или обнаружении кражи.
                    // Без этой проверки украденный access продолжал бы
                    // работать до конца своего срока.
                    revocations.isRevoked(UUID.fromString(sessionId)) -> null

                    !database.readOnly { it.accountSessionAllowed(UUID.fromString(subject), UUID.fromString(sessionId)) } -> null

                    config.federation.mode == com.mango.backend.common.FederatedAuthConfig.Mode.ECOSYSTEM &&
                        !database.readOnly { c -> c.queryOne("SELECT auth_provider FROM sessions WHERE id=?", UUID.fromString(sessionId)) { it.getString(1) } == "mango" } -> null

                    else -> JWTPrincipal(credential.payload)
                }
            }
        }
    }

    configureErrorHandling(config)

    routing {
        federatedAuthRoutes(config.federation, authService)
        healthRoutes(database)
        nearbyRoutes(database, time, rateLimiter)
        authRoutes(
            authService,
            database,
            authRepository,
            rateLimiter,
            registerLimit = if (config.environment == AppConfig.Environment.LOCAL) {
                RateLimits.REGISTER_LIMIT_LOCAL
            } else {
                RateLimits.REGISTER_LIMIT
            },
        )
        syncRoutes(syncService)
        messagingRoutes(conversationService, messageService)
        chatFolderRoutes(database)
        scheduleRoutes(database)
        chatPollRoutes(database)
        if (e2eeStaging) {
            e2eeRoutes(com.mango.backend.messaging.e2ee.E2eeRelay(database, rateLimiter))
        }
        cloudboxRoutes(database, conversationService, messageService, hub)
        realtimeRoutes(hub, tokenService, syncService, wsAuthTimeoutMillis) { claims ->
            !revocations.isRevoked(claims.sessionId) && database.readOnly { c -> c.accountSessionAllowed(claims.userId, claims.sessionId) && (config.federation.mode != com.mango.backend.common.FederatedAuthConfig.Mode.ECOSYSTEM || c.queryOne("SELECT auth_provider FROM sessions WHERE id=?", claims.sessionId) { it.getString(1) } == "mango") }
        }
        adminRoutes(adminService)
        kubernetesApiRoutes(adminService)
        supportRoutes(database,adminService,rateLimiter)
        errorReportRoutes(rateLimiter)
        imageGenerationRoutes(database,adminService)
        textAiRoutes(database,adminService)
        backupRoutes(config.database,database,adminService)
        analyticsRoutes(database,adminService,callSettings)
        callSettingsRoutes(adminService,callSettings)
        webRoutes(database,rateLimiter,callSettings,e2eeEnabled=e2eeStaging)
        tasksRoutes(taskService)
        automationTaskRoutes(taskService, database)
        kanbanRoutes(KanbanService(database))
        attachmentsRoutes(attachmentService)
        transcriptRoutes(TranscriptService(database,attachmentService))
        notificationsRoutes(pushService)
        noticeRoutes(database, noticeBatches, noticePush, rateLimiter)
    }
}

/**
 * Провайдер push по настройке.
 *
 * Отсутствие ключа Firebase — штатный режим разработки, а не ошибка:
 * сервер работает, уведомления пишутся в журнал. Битый ключ — тоже не
 * повод не запускаться: переписка важнее уведомлений.
 */
private fun pushProviderFor(config: AppConfig): PushProvider {
    val path = config.push.credentialsFile?.let { java.nio.file.Path.of(it) }
    if (path == null || !java.nio.file.Files.isRegularFile(path)) {
        log.info("push: ключ Firebase не задан — уведомления только в журнале")
        return LoggingPushProvider()
    }
    return runCatching { FcmPushProvider.fromFile(path) }
        .onSuccess { log.info("push: FCM включён") }
        .getOrElse {
            log.error("push: ключ Firebase не прочитан ({}), уведомления только в журнале", it.message)
            LoggingPushProvider()
        }
}
