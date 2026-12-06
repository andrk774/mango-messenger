# Mango Messenger — аудит 2026-12-01

## Заключение и границы

Локально исправлены подтверждённые дефекты синхронизации Android, обновления токена при неверных часах и срока доступа открытого WebSocket. Серверные проверки: **106/106**, выбранные Android unit/Room проверки: **117/117**. Собран подписанный APK. Это результат на текущем рабочем дереве, не утверждение о публикации исправлений на VPS. Production не изменён.

**OPEN / High:** runtime Messenger в production использует PostgreSQL-роль `mango` с superuser/CREATEDB/CREATEROLE/BYPASSRLS. Подтверждение координатора: `C:\dev\mango-audit-20261201\vps-inventory.json`; секреты не выводились. Подготовлены и проверены на одноразовой БД отдельная роль runtime и команда миграций. Переключение production остаётся отдельной операцией с резервной копией и проверкой восстановления.

Демонстрация: пригоден тестовый кандидат с синтетическими данными. Ежедневное использование: кандидат после проверки обновления и офлайн-восстановления на устройстве. Публичный релиз: **не подтверждён** — остаются избыточные права БД, неполная динамическая Android-проверка и отсутствие двух физических устройств. Наличие TLS не означает E2EE: ADR-0009 явно фиксирует отсутствие сквозного шифрования сообщений; MLS prototype не меняет этот статус.

## Исходное состояние

- Репозиторий `C:\dev\mango-messenger`; исходный `main`, HEAD `846e4293b7f31c3a48ae3e580c66a7f0813b6869`.
- Перед работой 271 dirty/untracked запись; сохранены в `evidence/baseline-status.txt`. Создана ветка `audit/2026-12-01-messenger`, существующие изменения сохранены. Коммиты и push не выполнялись.
- Backend: Kotlin/Ktor, модули auth/common/messaging/sync/tasks/realtime/storage/notifications/app, PostgreSQL/Flyway, Redis. Android: Kotlin/Compose/Hilt/Room/WorkManager, HTTP/WS, необязательный FCM.
- Изучены README, ADR-0009, ADR-0013 (refresh rotation/reuse), ADR-0017 (revocation). AGENTS.md/SECURITY.md в исследованных корне и родителях не найдены.
- JDK 21 из Android Studio JBR; backend Gradle 9.3.1, Android Gradle 9.9.2 / AGP 9.5.3; compile SDK 37, target 36, min 26. Java 8 из PATH не использовалась для сборки.
- Локального Docker нет. Backend integration выполнены в отдельном PostgreSQL 17.12 контейнере (384 MiB, 1 CPU, только loopback) и JRE 21 контейнере (1536 MiB, 2 CPU), без production credentials/volumes. БД `mango_audit_<random>`; тесты требуют специальный URL, имя и явное подтверждение удаления тестовых данных.
- Первый запуск integration через SSH-туннель упёрся в 5-минутный timeout Flyway; это не PASS и не дефект продукта. После размещения тестовой JVM рядом с одноразовой БД проверки выполнены за 52 секунды. `evidence/backend-integration-baseline.log` сохраняет ограничение исходного прогона.

## Реестр подтверждённых находок

Все ссылки ниже относятся к указанному HEAD плюс сохранённое dirty-дерево; новые изменения не получили отдельного commit SHA. CVE не назначались. CWE указаны только для подтверждённой категории.

| ID / серьёзность | Условие и влияние | Причина / место | Исправление и доказательство | Статус / остаточный риск |
|---|---|---|---|---|
| MM-SYNC-01 High, целостность | Ошибка обработки известного события позволяла записать cursor и навсегда пропустить изменение | `EventApplier.kt:73`, подавление исключения внутри Room transaction | Исключение откатывает всю страницу; `SyncEngine.kt:107` возвращает Storage failure, курсор не продвигается. `malformed known event rolls back the whole batch and cursor` RED→GREEN | DONE локально; требуется физическая проверка восстановления после обрыва |
| MM-SYNC-02 Medium | Повтор старой страницы откатывал cursor и сбрасывал needsReset | `EventApplier.kt:73`, безусловный upsert состояния | max(previous cursor, batch cursor), сохранение reset; `older batch never regresses the durable cursor or clears reset flag` RED→GREEN | DONE; неизвестные будущие типы событий по-прежнему пропускаются намеренно |
| MM-SYNC-03 High, целостность | Позднее WS-событие подтверждало ещё не полученные HTTP события; возможна неполная история | `EventApplier.kt:99`, realtime вызывал applyBatch | WS применяет данные, но не подтверждает durable HTTP cursor; `realtime does not acknowledge missing journal events` RED→GREEN | DONE; порядок остальных типов событий не исчерпывающе проверен |
| MM-SYNC-04 Medium | Старое MESSAGE_CREATED после WS удаления могло воскресить сообщение; старый replay мог затереть правку | `EventApplier.kt:205` | Сохранение tombstone и более свежего editedAt; `journal replay cannot resurrect a message deleted over websocket` GREEN | DONE; старые удалённые сообщения без локального tombstone восстанавливаются упорядоченной HTTP догонкой |
| MM-AUTH-01 High, CWE-613 | Сокет, открытый действующим JWT, продолжал принимать/отправлять данные после exp, пока сессия не отозвана | `RealtimeRoutes.kt:62`, `TokenService.kt:145`; exp проверялся только при AUTH | Срок сохранён в claims; проверка перед кадрами и каждые 5 сек в простое; обязательный exp. RED: получен Pong после срока. GREEN: сокет закрыт. `evidence/backend-realtime-red.log` и `backend-integration-green.log` | DONE локально; idle close до 5 сек, активные кадры проверяются сразу; production не обновлён |
| MM-AUTH-02 Medium, надёжность | При отставших часах 401 повторялся с тем же отклонённым токеном; интерфейс оставался без доступа | `SessionManager.refresh`, `TokenAuthenticator.authenticate` | Передаётся rejectedAccessToken, принудительный refresh именно этого токена; waiter использует уже полученный новый токен. `SessionRefreshTest` RED→GREEN | DONE; полноценная гонка переключения аккаунтов и process death требуют отдельной динамической проверки |
| MM-DB-01 High, CWE-250 | Компрометация приложения с DB superuser расширяет доступ за пределы нужных таблиц | production username/role из inventory координатора | `--migrate-only`, `infrastructure/docker/runtime-role.sql`, `DATABASE_ROLES.md`. В отдельной БД DML проходит, DDL/Flyway DELETE отказаны; runtime flags false | OPEN в production; локальная подготовка DONE, не выполнено переключение/проверка всех административных jobs |
| MM-DOC-01 Low | ADR ошибочно обещал возвращение JWT окна при отказе Redis, хотя код уже проверяет БД | ADR-0017, `SessionRevocations.kt` | Добавлено уточнение; тест с полностью пустым кэшем подтверждает 401 после logout для access и refresh | DONE; реальная авария Redis с таймаутами не моделировалась |

## Матрица доступа и выполненные проверки

| Роль / ситуация | Ожидаемая граница | Проверка / результат |
|---|---|---|
| Не вошедший | Закрытые API недоступны | AuthFlowIntegrationTest, AdminIntegrationTest — DONE |
| Пользователь A и B в диалоге | Отправка, история, seq, события; повтор clientMsgId без дубликата | MessagingIntegrationTest: идемпотентность, 12 параллельных отправок и последовательные seq — DONE |
| Посторонний C | Не читать/писать чужой чат; не видеть чужие события/поиск/вложения | MessagingIntegrationTest, AttachmentsIntegrationTest — DONE |
| Автор / чужое сообщение | Изменение своего сообщения; запрет чужого | MessagingIntegrationTest — DONE |
| Участник группы | Не назначать роли, не добавлять/удалять участников | GroupsIntegrationTest — DONE |
| Администратор группы | Удаляет участника, не владельца/другого администратора | GroupsIntegrationTest — DONE |
| Владелец группы | Назначает роли, передаёт владение | GroupsIntegrationTest — DONE |
| Удалённый участник | Потеря доступа и событие удаления | GroupsIntegrationTest — DONE |
| USER / MODERATOR / ADMIN / OWNER | Ограничение административных настроек и опасных операций | AdminIntegrationTest — DONE для существующих сценариев, не полная матрица всех endpoint |
| Отозванная/заблокированная сессия | HTTP отказ, WS отключение | AuthFlowIntegrationTest, AdminIntegrationTest — DONE |
| Ротация/повтор refresh/сброс пароля | Старые access/refresh после явного отзыва не принимаются | AuthFlowIntegrationTest — DONE; одновременно старый access после обычной ROTATED допустим до exp |
| OIDC identity/linking | issuer+subject; совпадение email не связывает аккаунты | FederatedSessionIntegrationTest — DONE; live Keycloak flow не выполнялся |
| Промах кэша revocations | Отзыв всё равно подтверждается БД | Новый AuthFlow test с SessionRevocations.Disabled — DONE; не эквивалент реального failover Redis |

SQL в изученных auth/messages/session участках использует prepared parameters; динамические части построены сервером. Найденный ProcessBuilder резервирования получает отдельные аргументы фиксированных pg-утилит, не shell-строку пользователя. Это ограниченный обзор, не доказательство отсутствия всех injection/SSRF. Полный dependency/CVE scan, DoS/load и сторонние AI/payment интеграции остаются OPEN/BLOCKED; массовых upgrades не делалось.

## Android / MASVS и MASTG

Использованы категории MASVS 2.1.0 / MASTG 2.0.0; это карта выполненных проверок, не сертификация соответствия. ASVS 5.0.0 применяется к backend. Номера отдельных MASTG тестов не приписываются частичным наблюдениям.

| Область | Фактическое покрытие | Статус |
|---|---|---|
| MASVS-STORAGE / CRYPTO | TokenStore с Keystore-шифрованием, проверка сохранения; Room rollback и outbox unit tests. APK allowBackup=false | DONE для static/unit; извлечение данных на физическом устройстве BLOCKED в этом подпроходе |
| MASVS-AUTH | Mutex refresh, отказ revoked token, OIDC state/PKCE unit tests, исправление clock skew, WebSocket exp | DONE для выбранных tests; live SSO на телефоне отдельно у координатора |
| MASVS-NETWORK | APK release manifest и network-security XML, HTTPS адрес сборки, cleartext=false для release config | DONE static; MITM/TLS negative на устройстве OPEN |
| MASVS-PLATFORM | Собственные непубличные сервисы/FileProvider; экспортированный callback имеет custom scheme. Системные/Firebase receivers дополнительно сверены по manifest | DONE static; hijack/deep-link/IPC dynamic OPEN |
| MASVS-CODE | Signed release, minification, unit tests, не debuggable; versionCode=1 | DONE build; SCA/новый release version policy OPEN |
| MASVS-PRIVACY | Логи тестов синтетические, секреты исключены; backup disabled | Частичная проверка; содержимое всех runtime логов и screenshots OPEN |
| MASVS-RESILIENCE | Root/tamper не заявлены как обязательная граница доступа | OPEN; серверные права не полагаются на root detection |

APK дополнительно содержит локальный CA для **mango.home.arpa** только. Release manifest выбирает `network_security_config_lan` (без debug cleartext исключений); публичный messenger.mangoecosystem.ru использует системные trust anchors. Наличие неиспользуемого debug XML ресурса в APK не означает, что он активен. Это локальная подписанная сборка, не Play Store выпуск; сертификат `CN=Mango Local Release`.

Итоговый APK: `artifacts/releases/mango-20261201-audit-release.apk`.
SHA256: `66BCD2FF2A27862EFADAAE81DD1891FF3E6E8678DC65822DBDEF453C52CA7D95`.
Сертификат SHA256: `bbf7011fe02b99842a15900a19e8ecaac06a6c82b3a855b72a3e45b986897970`.
Пакет `com.mango.messenger`, versionCode 1, versionName 0.1.0-alpha01. Совпадение подписи с исходным APK подтверждено. Установка/визуальная проверка Galaxy выполняется координатором; этот отчёт её не подменяет unit тестами.

## Протокол синхронизации и UX

Фактически выполнены независимые HTTP сценарии A/B/C в testApplication, дедупликация clientMsgId, seq, HTTP/WS доставка и Room replay/rollback. Это не тест двух физических Android.

Для приёмки на двух устройствах: A и B входят разными синтетическими аккаунтами, открывают общий чат; A отправляет 50 текстов и B 50 (уникальные clientMsgId), сверяются id/seq/body, нет дубликатов. На B отключить сеть, на A изменить/удалить сообщения и приложить файл известного SHA256; на B создать outbox-записи, принудительно завершить процесс и включить сеть. Сверить доставку, очередь, tombstones, курсор, порядок и hash файла после восстановления. Затем повторить с airplane mode, reconnect WS, logout/password reset, низким местом и process death. Доказательства — очищенные логи, database counts и экран обоих устройств. **BLOCKED:** доступен один Galaxy; второго физического Android нет. FCM delivery, calls/media, Doze и двусторонний Bluetooth этим проходом не подтверждены.

| До | После | Измерение |
|---|---|---|
| Возможна молча пропущенная страница sync | Сбой страницы сохраняет прежний cursor и позволяет повторить | Room regression tests |
| WS мог пропустить историю при reconnect | HTTP cursor подтверждает только HTTP страницу | EventApplierTest |
| 401 при неверных часах повторял старый токен | Один обмен rejected token, повторный waiter использует новый | SessionRefreshTest |

Новых экранов и дублирующих функций не добавлено; лимит «до трёх улучшений по проектам» не расходуется на фиктивные функции. Кандидаты следующего этапа: понятный статус повторной синхронизации; явное действие повторить сбой outbox; проверка восстановления черновика после process death; доступное объяснение завершённой сессии. Нужно сначала сверить существующие экраны. TalkBack, крупный шрифт и время выполнения пользовательского сценария не измерялись.

## Команды, доказательства, откат

Все локальные Gradle команды запускаются с JAVA_HOME `C:\Program Files\Android\Android Studio\jbr`, 2026-12-01. Логи в `evidence/` не содержат production credentials.

| Команда / сценарий | Результат / exit | Доказательство |
|---|---|---|
| backend gradlew :common:test :auth:test :messaging:test :sync:test :tasks:test :app:compileTestKotlin --max-workers=2 | PASS / 0, включая up-to-date | backend-baseline.log |
| Android :core:sync:testDebugUnitTest --tests *EventApplierTest* до исправления | 14 tests, 3 expected FAIL / 1 | android-sync-red.log |
| SessionRefreshTest до исправления | 1 expected FAIL / 1 | android-refresh-red.log |
| Android :core:network:testDebugUnitTest :core:sync:testDebugUnitTest :core:security:testDebugUnitTest :core:database:testDebugUnitTest --max-workers=2 | 117 tests, 0 failed / 0 | android-final-green.log, android-test-counts.json |
| Backend :auth:test :app:auditBundle -I ../scripts/audit-bundle.gradle | PASS / 0; auth 36 tests | backend-bundle-green.log, backend-auth-test-counts.json |
| AuditJUnitRunner RealtimeIntegrationTest (до исправления) | 10 tests, 1 expected FAIL / 1 | backend-realtime-red.log |
| AuditJUnitRunner RealtimeIntegrationTest AuthFlowIntegrationTest FederatedSessionIntegrationTest MessagingIntegrationTest GroupsIntegrationTest KanbanIntegrationTest AttachmentsIntegrationTest AdminIntegrationTest RateLimitTest | 106 tests, 0 failed / 0 | backend-integration-green.log |
| audit-messenger-role-check.py | DML allowed, DDL/Flyway denied; dump restored / 0 | backend-runtime-role-restore.log |
| audit-messenger-run.py --migrate-only | 21 migrations validated, no HTTP started / 0 | backend-migrate-only.log |
| scripts/build-release.ps1 -ServerUrl https://messenger.mangoecosystem.ru/ -ServerIp 186.243.218.139 | PASS / 0 | android-release-final.log |
| apksigner verify --print-certs; aapt dump badging/xmltree | PASS / 0 | apk-audit.txt, apk-manifest-audit.txt, apk-network-security-audit.txt |
| audit-messenger-lab.py --stop; close tunnel; remove local synthetic credentials | DONE / 0 (SSH tunnel interrupted intentionally) | lab-cleanup.log |

Для повторения тестов на локальном Docker используются обычные Gradle tests/Testcontainers. Для отсутствующего Docker подготовлены scripts/audit-bundle.gradle, AuditJUnitRunner.java и охраняемый AuditTestDatabase. Не направлять тесты на рабочую БД: resetDatabase выполняет TRUNCATE. VPS harness — пример именно для одноразового стенда, не production deploy.

Новых schema migrations в исправлениях нет; existing Flyway history не изменялась. Синтетический dump восстановлен в отдельную БД, но это не доказательство восстановления реальных файлов/медиа и вне-VPS backup. Порядок разделения ролей и ограничения admin backup описаны в DATABASE_ROLES.md. Runtime не должен получать DDL ради встроенных backup/restore jobs.

Откат: предыдущий backend image и APK с тем же сертификатом, сохранение пользовательских данных; не очищать Room/outbox. Откат sync-кода возвращает обнаруженные риски, поэтому предпочтительно исправлять вперёд. DB role rollback — только конфигурация после оценки риска; новую роль/данные не удалять автоматически. Production rollout требует отдельной проверяемой версии, поскольку исходное дерево содержало большой незавершённый набор изменений.

Изменения доступны в ветке и `audit-changes.patch`; сопровождающее описание PR — `PR_DESCRIPTION.md`. Патч выделяет именно этот проход, сохраняя предшествующие dirty изменения.
