# Сборка модуля чатов для установленного профиля

Скрипт `assemble.py` предназначен для профиля Messenger с темами, временными сообщениями и отдельным маршрутом личных напоминаний. Используйте JDK 21 и Gradle 9.5.0. Скрипт сверяет SHA-256 входного `messaging.jar` и пяти изменяемых исходников. Для иной версии сервера сначала сопоставьте её API и схему данных с исходниками.

Входной каталог `PRIOR` содержит девять библиотек установленного сервера. Потребуются `app.jar`, `auth.jar`, `common.jar`, `messaging.jar`, `notifications.jar`, `realtime.jar`, `storage.jar`, `sync.jar` и `tasks.jar`. Используйте отдельный временный каталог. Не добавляйте серверные файлы в Git.

Из корня репозитория задайте `PRIOR` и выполните команды. Задача Gradle ниже получает только внешние зависимости. Она запускается в отдельной копии проверенной версии.

```bash
set -euo pipefail
: "${PRIOR:?Укажите путь к исходным библиотекам}"
TEMP=$(mktemp -d)
git archive 74a2775c92b8c12a4840f46080c82a1d61abac72 backend | tar -x -C "$TEMP"
cat >>"$TEMP/backend/app/build.gradle.kts" <<'KTS'

tasks.register<Copy>("externalDeps") {
    from(configurations.runtimeClasspath.get().incoming.artifactView {
        componentFilter { it is org.gradle.api.artifacts.component.ModuleComponentIdentifier }
    }.files)
    into(layout.buildDirectory.dir("install/app/lib"))
}
KTS
gradle -p "$TEMP/backend" :app:externalDeps
WORK="$TEMP/profile"
TOOL=scripts/compat/chat-organization/assemble.py
python3 "$TOOL" prepare --backend "$TEMP/backend" --prior "$PRIOR" --work "$WORK"
gradle -p "$WORK/compiler" :messaging:jar
python3 "$TOOL" assemble --backend "$TEMP/backend" --prior "$PRIOR" --work "$WORK"
gradle -p "$WORK/checks" :app:test
sha256sum "$WORK/dist/messaging.jar"
```

Файл `installed.patch` сохраняет выборку сообщений по темам и отправку с таймером. Код регистрации маршрутов включает личные напоминания и новые параметры чата. Для работающего коннектора CloudBox сохранён прежний метод получения списка чатов без курсора. Другие модули и дополнительные модели сообщений берутся из установленного профиля. При упаковке скрипт допускает изменения только в перечисленных семействах классов и сравнивает итоговое содержимое архива с ожидаемым.

Для тестов требуется PostgreSQL 17 через Testcontainers или отдельная одноразовая БД с настройками `AuditTestDatabase`. В тестовый путь миграций добавляется V045. В данном профиле таблицы папок уже созданы в V032. Тесты используют `app.jar` исходного профиля и собранный `messaging.jar`.

Скрипт не обновляет сервер. Перед переключением на новый модуль нужно подготовить `V045__chat_organization.sql` и совместимый веб-клиент. Для отката храните исходные библиотеки вместе.

Для шести ресурсов веб-клиента используйте `python3 scripts/compat/chat-organization/web.py PRIOR_WEB OUTPUT` из чистой рабочей копии релиза. Укажите каталог исходных ресурсов профиля и новый каталог вывода. Скрипт сверит исходные файлы и запишет `web/` и `manifest.json` с контрольными суммами. Перед публикацией проверьте результат вместе с остальными ресурсами профиля. Передайте путь к полному каталогу как второй аргумент тестовым сценариям после имени модуля Playwright.
