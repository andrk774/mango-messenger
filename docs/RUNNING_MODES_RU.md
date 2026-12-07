# Mango Messenger: отдельно и в Mango Ecosystem

![Вход Messenger](screenshots/launch-messenger.png)

Реальный публичный экран веб-клиента без пользовательской сессии, 3 декабря 2026.

Проверено по файлам проекта 3 декабря 2026. Команды рассчитаны на PowerShell, если явно не указан Linux. Docker-команды запускаются из корня соответствующего проекта. Для контейнерной сборки нужны Git и Docker Engine/Compose v2; Windows — Docker Desktop с Linux containers. `docker compose config --quiet` проверяет конфигурацию, не выводя секреты.


## Подготовка криптографических модулей

В текущей предварительной версии перед сборкой сервера/Android нужно собрать WASM/JNI из закреплённых Rust-исходников. Выполните инструкции [crypto/mango-e2ee/README.md](../crypto/mango-e2ee/README.md) и проверку `scripts/verify-e2ee-assets.ps1`. Бинарные WASM/JNI не хранятся в Git; Gradle намеренно отклоняет отсутствующие или устаревшие результаты сборки.

## Без экосистемы

```powershell
git clone https://github.com/andrk774/mango-messenger.git
cd mango-messenger
if (-not (Test-Path .env)) { Copy-Item .env.example .env }
notepad .env
```

Задайте собственные `MANGO_JWT_SECRET` (не менее 32 символов) и `POSTGRES_PASSWORD`, `MANGO_ENV=LOCAL`, `BACKEND_PORT=8081`. Генератор случайного значения и полный список переменных — в README. Затем:

```powershell
if (-not (Test-Path secrets/smtp-encryption.key)) { .\scripts\initialize-smtp-key.ps1 }
.\scripts\initialize-calls-key.ps1
docker compose --env-file .env -f infrastructure/docker/docker-compose.yml config --quiet
docker compose --env-file .env -f infrastructure/docker/docker-compose.yml up -d --build
docker compose --env-file .env -f infrastructure/docker/docker-compose.yml ps
Invoke-RestMethod http://127.0.0.1:8081/v1/health
```

Состав: backend, PostgreSQL, Redis, Mailpit, речь и Caddy. Первая загрузка модели речи может быть долгой. Если одновременно запущен общий портал, порт HTTPS 443 уже занят: назначьте `LAN_HTTPS_PORT=8443` для отдельного теста либо запускайте только backend с зависимостями, используя единый proxy для экосистемы.

Откройте `http://127.0.0.1:8081/web/`. Зарегистрируйтесь, подтвердите письмо в `http://127.0.0.1:8026/`. Первый владелец назначается оператором сервера:

```powershell
docker compose --env-file .env -f infrastructure/docker/docker-compose.yml exec backend /opt/mango/bin/app --bootstrap-owner YOUR_USERNAME
```

Подставьте username собственного подтверждённого аккаунта. Обновите вход, откройте `/admin/`. Задачи и доски — самостоятельные разделы; сервер и веб-клиент не требуют Mango ID.

## В экосистеме

### Подготовка Mango ID и режим входа

Сначала выполните [общую инструкцию Mango Ecosystem](https://github.com/andrk774/mango-ecosystem/blob/main/docs/RUNNING_RU.md). База приложения остаётся отдельной; общую БД пользователей между сервисами подключать нельзя.

Важная граница версии: описанный ниже контракт Mango ID присутствует в текущих исходниках рабочей разработки, но не обязательно в опубликованном default branch этого приложения. В этой публикации обновляется документация, а не весь накопленный код. Перед включением выполните указанную проверку исходника. Если файл отсутствует, используйте самостоятельный режим и дождитесь выпуска интеграции; одни переменные окружения её не добавляют.

Первое подключение делайте в `hybrid`: сохраняется местный вход и появляется Mango ID. После проверки и привязки существующих аккаунтов можно выбрать `ecosystem` — местный вход отключается. Связь определяется `issuer + sub`, совпадение email не выдаёт доступ и не переносит данные. Права администратора каждого приложения проверяются отдельно; единое назначение владельца во всех сервисах не считается завершённым.

Проверка: `Test-Path backend/common/src/main/kotlin/com/mango/backend/common/FederatedAuthConfig.kt`. Создайте `compose.identity.yaml` в корне:

```yaml
services:
  backend:
    environment:
      AUTH_MODE: hybrid
      ECOSYSTEM_ENABLED: "true"
      MANGO_ID_ENABLED: "true"
      ACCOUNT_LINKING_ENABLED: "true"
      MANGO_PUBLIC_ORIGIN: ${MANGO_PUBLIC_ORIGIN:?set HTTPS origin}
      MANGO_ID_ISSUER: ${MANGO_ID_ISSUER:?set issuer}
      MANGO_ID_CLIENT_ID: mango-messenger-web
      MANGO_ID_CLIENT_SECRET: ${MANGO_ID_CLIENT_SECRET:?set private secret}
```

В `.env`: `MANGO_PUBLIC_ORIGIN=https://messenger.YOUR_DOMAIN`, issuer `https://id.YOUR_DOMAIN/realms/mango-ecosystem`, отдельный секрет. Keycloak client `mango-messenger-web`: confidential, Code + S256 PKCE; callback `/v1/auth/oidc/mango/callback`, backchannel `/v1/auth/oidc/mango/backchannel-logout` на домене Messenger, post-logout `https://messenger.YOUR_DOMAIN/web/`.

```powershell
docker compose --env-file .env -f infrastructure/docker/docker-compose.yml -f compose.identity.yaml config --quiet
docker compose --env-file .env -f infrastructure/docker/docker-compose.yml -f compose.identity.yaml up -d --build backend
```

Общий HTTPS proxy должен доставлять HTTP и WebSocket в backend:8080. На локальном CA контракт использует `OIDC_LOCAL_ISSUER`, `OIDC_LOCAL_IP`, `OIDC_LOCAL_CA_FILE`; это отдельная настройка доверия, не отключение TLS.

## Android

Установите Android Studio, SDK и JDK согласно `android`/Gradle-конфигурации. Из каталога `android` выполните `./gradlew.bat :app:assembleDebug` (PowerShell — `.\gradlew.bat :app:assembleDebug`). Подключите разблокированный Galaxy, выполните `adb devices`: должен быть `device`, не `unauthorized`. Установка тестовой сборки: `.\gradlew.bat :app:installDebug`. Адрес backend задаётся настройкой клиента/сборки по `docs/LOCAL_RELEASE.md`; localhost телефона не адрес ПК. Для выпуска нужен отдельный release keystore, который в Git не хранится.

Проверьте два клиента: сообщения, вложение, offline/reconnect, push, звонок и видеосвязь в обе стороны. Наличие APK и `/v1/health` эти сценарии не подтверждает.

## Проверка результата

Успешный healthcheck означает доступность процесса, а не готовность всех функций. В чистом профиле браузера проверьте вход, выход, повторный вход и сохранение тестовых данных после перезапуска. Для Mango ID дополнительно проверьте возврат на исходный сервис, выход и повторный вход уже связанного пользователя. Не проверяйте это массовыми операциями над рабочими аккаунтами.

## Обновление, остановка и резервные копии

1. Запишите текущий commit (`git rev-parse HEAD`), тег образа и список действующих Compose-файлов. На рабочем сервере сохраняйте все overlays, а не только базовый файл.
2. Сохраните БД, пользовательские файлы и секреты в закрытую копию вне сервера. Проверяйте восстановление в отдельную пустую БД; архив без проверки восстановления недостаточен.
3. Обновляйте чистый checkout через `git pull --ff-only`. При локальных изменениях сначала сохраните их; `reset --hard` здесь не нужен.
4. Повторите команду сборки/запуска из выбранного режима, проверьте health и вход. Миграции могут потребовать отдельного плана отката БД; возврат старого образа не всегда достаточен.
5. Для обычной остановки замените `up -d --build` на `stop`, сохранив все `-f`, `--env-file` и project name. Затем `start`. **Не используйте `down -v`: это удаляет тома.**

## Если не работает

| Симптом | Проверка |
| --- | --- |
| Docker daemon недоступен | Запустите Docker Desktop с Linux containers; `docker version` должен показать Client и Server. |
| Порт занят | Проверьте `Get-NetTCPConnection -State Listen`; меняйте только внешний порт и соответствующий публичный URL. |
| Контейнер перезапускается | `docker compose … ps`, затем `logs --tail 100` нужного сервиса; не публикуйте журналы с токенами. |
| База отвергает пароль | Изменение `.env` не меняет пароль существующего пользователя PostgreSQL. Согласуйте пароль с БД, не удаляйте том. |
| `invalid_redirect_uri` | URI клиента должен точно совпасть с HTTPS-доменом и callback, включая путь. |
| Вход возвращает на форму | Проверьте часы сервера, HTTPS, Secure cookies, issuer, клиентский секрет и доверенные proxy. Не отключайте проверку TLS. |
| На телефоне не открывается localhost | На Galaxy localhost — сам телефон. Используйте доступный адрес сервера, HTTPS и проверьте маршруты VPN. |
| Письмо не пришло | Mailpit — локальный почтовый приёмник. Для внешней почты нужны SMTP, корректный отправитель, SPF/DKIM и проверка доставки. |

Секреты, `.env`, дампы, журналы, cookies и данные пользователей в GitHub не загружаются. В примерах ниже/выше значения-заглушки нужно заменить своими.
