# Historical pre-implementation audit

This audit records the initial source state. Current implemented behavior and limitations are in PROJECT_STATUS.md (2026-11-30), with executed evidence in TEST_REPORT.md.

# Mango Messenger — аудит интеграции Mango ID

Дата: 2026-11-29. Репозиторий `C:\dev\mango-messenger`, ветка `main`, исходный HEAD `846e429`.

Статус: IN_PROGRESS. Рабочее дерево содержит большой объём ранее существовавших изменений Android, backend, web, инфраструктуры и тестов. Они сохранены. Коммиты, push, установка APK и production deployment не выполнялись.

## Фактическое устройство

Backend: Kotlin 2.4.20, Ktor 3.6.1, JDK 21, модульная Gradle-сборка. Веб-клиент — статические HTML/JS, обслуживаемые backend; Android — нативный Kotlin. PostgreSQL 17 с JDBC/Hikari, Flyway; исходная схема использует citext, jsonb, частичные уникальные индексы. Redis используется для лимитов и отзыва сессий. Docker Compose содержит PostgreSQL, Redis, Mailpit, backend, Caddy. Это не готовая конфигурация нового VPS.

Основные источники: `backend/common/.../Config.kt`, `Database.kt`, `SessionRevocations.kt`, `RedisRateLimiter.kt`; `backend/auth/.../AuthService.kt`, `AuthRepository.kt`, `AuthRoutes.kt`, `BrowserSession.kt`; `backend/app/.../Main.kt`; `infrastructure/docker/docker-compose.yml`.

## Авторизация и данные

Регистрация, подтверждение email, вход, восстановление пароля, JWT access token, ротация хешированных refresh tokens, устройства и локальные UUID пользователей уже существуют. Связи сообщений/задач/вложений опираются на локальный UUID. Его менять нельзя.

`users.email` и `password_hash` NOT NULL; email уникален для неудалённых пользователей. Поэтому автоматическое создание внешнего пользователя требует отдельного дизайна отсутствующего локального пароля и конфликтов email. Подмена пользователя по совпавшему email недопустима. Роли должны оставаться локальными.

Существующий браузерный cookie: `mango_browser_refresh`, HttpOnly, host-only, Path=/v1/auth, SameSite=Strict. Это ещё не требуемый `__Host-messenger_session`. Предусмотрена проверка браузерного заголовка и Origin. Существующие изменения этого механизма не принадлежат данному этапу. OIDC callback, ID-token validation, discovery/JWKS, account linking, backchannel logout и Android AppAuth/PKCE в этом этапе не реализованы.

## Добавлено локально

* `FederatedAuthConfig`: строгий контракт режимов standalone/hybrid/ecosystem, явные флаги, обязательные настройки включённого провайдера, запрет независимого custom provider в ecosystem, обязательный openid и запрет отключения PKCE. Секрет не выводится в toString. **Контракт пока не подключён к AppConfig/маршрутам; установка этих env ещё не меняет авторизацию.**
* `V020__federated_identity_links.sql`: добавочная таблица связей с уникальностью issuer+subject и user+provider. Существующие UUID, данные и роли не меняются. Миграция не применялась к рабочей БД.
* `FederatedIdentityRepository`: поиск только issuer+subject, INSERT с ON CONFLICT DO NOTHING, без автоматического связывания email и перезаписи владельца. Никакой публичный маршрут пока его не вызывает.

## Следующая интеграция

Планируемый web client `mango-messenger-web`; callback `https://messenger.mangoecosystem.ru/v1/auth/oidc/mango/callback`. Custom callback `/v1/auth/oidc/custom/callback`. Это согласуемые адреса, не работающие endpoints. Android client `mango-messenger-android` — public S256; redirect ещё не зарегистрирован и не реализован.

Нужны mature OIDC library, защищённый HTTP discovery/JWKS транспорт (DNS/IP/redirect SSRF checks), одноразовые state/nonce/verifier с привязкой браузера, строгая валидация токена и transactional provisioning. Одной валидации синтаксиса issuer недостаточно для SSRF защиты. Затем backend enforcement всех локальных входов/регистрации/сброса в ecosystem, безопасное explicit linking, UI, host-only cookie, native PKCE и logout с отзывом sockets.

## Проверка

PASS: `:common:test --tests '*FederatedAuthConfigTest'` — 5 тестов.
PASS: `:auth:test` — существующие unit tests и компиляция нового repository.
NOT_RUN: применение V020/конкурентные SQL тесты, полный app suite, настоящий Keycloak/custom OIDC, browser/native SSO, logout, APK, VPS. Результаты unit tests не подтверждают готовность SSO.
