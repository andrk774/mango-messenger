# Сборка образа backend.
#
# Многоэтапная сборка: JVM, веб и WASM собираются внутри контейнеров.
# Lock-файлы и проверка происхождения криптографических файлов защищают
# от случайной упаковки устаревших локальных бинарников. Это не доказательство
# побайтовой воспроизводимости: базовые образы пока заданы изменяемыми тегами,
# а установка системных пакетов использует сеть.

# ──────────────────────────── этап сборки ────────────────────────────
# Build from the repository root: docker build -f backend/Dockerfile .
# The crypto engine is rebuilt from pinned source, never copied from a workstation binary.
FROM rust:1.91.0-bookworm AS crypto
RUN apt-get update && apt-get install -y --no-install-recommends python3 && rm -rf /var/lib/apt/lists/*
RUN rustup target add wasm32-unknown-unknown && cargo install --locked wasm-bindgen-cli --version 0.2.130
WORKDIR /crypto/mango-e2ee
COPY crypto/mango-e2ee/ ./
RUN bash scripts/build.sh web

FROM node:24-alpine AS landing
WORKDIR /landing
COPY backend/landing/package.json backend/landing/package-lock.json ./
RUN npm ci --no-fund
COPY backend/landing/ ./
RUN npm run build

FROM eclipse-temurin:21-jdk-alpine AS build

WORKDIR /src

# Сначала копируются только файлы сборки. Слой с загруженными
# зависимостями переиспользуется, пока не изменился их список, —
# правка исходников не вызывает повторную загрузку.
COPY backend/gradle gradle
COPY backend/gradlew backend/settings.gradle.kts backend/build.gradle.kts backend/gradle.properties ./
# ВНИМАНИЕ: при добавлении модуля его файл сборки нужно добавить сюда,
# иначе перестанет работать кеширование слоя с зависимостями.
COPY backend/common/build.gradle.kts common/
COPY backend/auth/build.gradle.kts auth/
COPY backend/sync/build.gradle.kts sync/
COPY backend/messaging/build.gradle.kts messaging/
COPY backend/realtime/build.gradle.kts realtime/
COPY backend/tasks/build.gradle.kts tasks/
COPY backend/storage/build.gradle.kts storage/
COPY backend/notifications/build.gradle.kts notifications/
COPY backend/app/build.gradle.kts app/

RUN chmod +x gradlew && \
    ./gradlew --no-daemon --quiet :app:dependencies --configuration runtimeClasspath > /dev/null 2>&1 || true

# Исходники копируются целиком. Перечисление модулей здесь приводило
# к тому, что новый модуль молча не попадал в образ и собирался
# устаревший код — сборка при этом завершалась без явной ошибки.
COPY backend/ .
COPY --from=crypto /crypto/mango-e2ee /crypto/mango-e2ee
COPY --from=landing /landing/dist ./landing/dist

# Тесты здесь не запускаются намеренно: интеграционные поднимают
# контейнер PostgreSQL, а Docker-in-Docker во время сборки образа
# недоступен. Тесты — отдельный шаг конвейера до сборки образа.
RUN ./gradlew --no-daemon :app:installDist -PlandingPrebuilt=true -x test

# ─────────────────────────── этап выполнения ───────────────────────────
FROM eclipse-temurin:21-jre-alpine AS runtime
RUN apk add --no-cache postgresql17-client

# Процесс не от root: компрометация приложения не должна давать
# прав на запись в системные каталоги контейнера.
RUN addgroup -S mango && adduser -S mango -G mango

# Каталог вложений создаётся заранее с нужным владельцем: новый том
# Docker наследует владельца каталога из образа. Без этого том
# принадлежал бы root, и загрузка файлов падала бы с отказом в доступе.
RUN mkdir -p /data/attachments && chown mango:mango /data/attachments
RUN mkdir -p /data/backups && chown mango:mango /data/backups && chmod 700 /data/backups

WORKDIR /opt/mango
COPY --from=build --chown=mango:mango /src/app/build/install/app ./

USER mango

EXPOSE 8080

ENV JAVA_OPTS="-XX:MaxRAMPercentage=75 -XX:+UseSerialGC -Dfile.encoding=UTF-8"

# MaxRAMPercentage вместо -Xmx: JVM учитывает лимит памяти контейнера,
# а не память хоста. Без этого в контейнере с лимитом 512 МБ JVM
# считала бы доступной всю память машины и была бы убита OOM-killer-ом.

HEALTHCHECK --interval=10s --timeout=3s --start-period=40s --retries=5 \
    CMD wget --quiet --tries=1 --spider http://127.0.0.1:8080/v1/health || exit 1

ENTRYPOINT ["./bin/app"]
