import java.security.MessageDigest

plugins {
    alias(libs.plugins.kotlin.serialization)
    application
}

// :app — композиционный корень: конфигурация, миграции, DI «руками»,
// маршрутизация, запуск сервера.
dependencies {
    implementation(projects.common)
    implementation(projects.auth)
    implementation(projects.sync)
    implementation(projects.messaging)
    implementation(projects.realtime)
    implementation(projects.tasks)
    implementation(projects.storage)
    implementation(projects.notifications)

    implementation(libs.ktor.server.core)
    implementation(libs.ktor.server.netty)
    implementation(libs.ktor.server.content.negotiation)
    implementation(libs.ktor.server.status.pages)
    implementation(libs.ktor.server.call.logging)
    implementation(libs.ktor.server.call.id)
    implementation(libs.ktor.server.default.headers)
    implementation(libs.ktor.server.auth)
    implementation(libs.ktor.server.auth.jwt)
    implementation(libs.ktor.server.websockets)
    implementation(libs.ktor.serialization.json)

    implementation(libs.flyway.core)
    runtimeOnly(libs.flyway.postgresql)

    testImplementation(libs.ktor.server.test.host)
    testImplementation(libs.ktor.client.content.negotiation)
    testImplementation(libs.ktor.client.websockets)
    testImplementation(libs.testcontainers.core)
    testImplementation(libs.testcontainers.postgresql)
    testImplementation(libs.snakeyaml)
}

application {
    mainClass.set("com.mango.backend.app.MainKt")
}

val landingDir = rootProject.layout.projectDirectory.dir("landing")
val landingPrebuilt = providers.gradleProperty("landingPrebuilt").map { it == "true" }.orElse(false)
val npmCommand = if (System.getProperty("os.name").startsWith("Windows")) "npm.cmd" else "npm"
val installLandingDependencies by tasks.registering(Exec::class) {
    workingDir(landingDir)
    commandLine(npmCommand, "ci", "--no-fund")
    inputs.files(landingDir.file("package.json"), landingDir.file("package-lock.json"))
    outputs.file(landingDir.file("node_modules/.package-lock.json"))
    onlyIf { !landingPrebuilt.get() }
}
val buildLanding by tasks.registering(Exec::class) {
    dependsOn(installLandingDependencies)
    workingDir(landingDir)
    commandLine(npmCommand, "run", "build")
    inputs.files(fileTree(landingDir) { exclude("node_modules/**", "dist/**", "test-results/**", "playwright-report/**") })
    outputs.dir(landingDir.dir("dist"))
    onlyIf { !landingPrebuilt.get() }
}
val cryptoRoot = rootProject.file("../crypto/mango-e2ee")
val verifyWebE2ee by tasks.registering {
    description = "Reject missing, changed or stale MLS WASM before backend/web packaging"
    val sources = fileTree(cryptoRoot) {
        include("Cargo.toml", "Cargo.lock", "rust-toolchain.toml", "src/**/*.rs", "web/**/*.mjs", "scripts/build.sh", "scripts/provenance.py")
    }
    inputs.files(sources, fileTree(cryptoRoot.resolve("build/web")))
    doLast {
        fun sha(file: java.io.File): String {
            require(file.isFile) { "Missing E2EE file: ${file.name}; run scripts/build.sh web" }
            val hash = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buffer = ByteArray(65536)
                while (true) { val count = input.read(buffer); if (count < 0) break; hash.update(buffer, 0, count) }
            }
            return hash.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
        }
        val file = cryptoRoot.resolve("build/web/provenance.json")
        require(file.isFile) { "Missing E2EE provenance; run scripts/build.sh web" }
        val manifest = groovy.json.JsonSlurper().parse(file) as Map<*, *>
        require(manifest["format"] == 1 && manifest["target"] == "web") { "Invalid E2EE provenance" }
        require(manifest["sources"] == sources.files.associate { it.relativeTo(cryptoRoot).invariantSeparatorsPath to sha(it) }) { "E2EE sources changed; rebuild WASM" }
        val names = listOf("mango_e2ee.js", "mango_e2ee_bg.wasm", "mango_e2ee.d.ts", "mango_e2ee_bg.wasm.d.ts")
        require(manifest["artifacts"] == names.associateWith { sha(cryptoRoot.resolve("build/web/$it")) }) { "E2EE WASM changed; rebuild before packaging" }
    }
}

tasks.named<ProcessResources>("processResources") {
    dependsOn(buildLanding, verifyWebE2ee)
    from(landingDir.dir("dist")) { into("web") }
    from(rootProject.file("../crypto/mango-e2ee/build/web")) { into("web/e2ee") }
    from(rootProject.file("../crypto/mango-e2ee/web")) { into("web/e2ee") }
    doFirst {
        listOf("index.html", "landing.js", "landing.css").forEach {
            require(landingDir.file("dist/$it").asFile.isFile) { "Missing landing build: $it" }
        }
    }
}

// installDist вместо fat jar: даёт каталог bin/ + lib/, который напрямую
// копируется в образ. Это избавляет от плагина shadow и от слияния
// META-INF/services, на котором ломаются JDBC-драйверы.
tasks.named<JavaExec>("run") {
    // Локальный запуск читает .env-подобные переменные из окружения оболочки.
    systemProperty("io.ktor.development", "true")
}

tasks.named<Test>("test") {
    // The test application never calls this reserved domain. Keep integration
    // tests independent of workstation/production connection settings.
    environment("CLOUDBOX_REDIRECT_URI", "https://cloudbox.example.test/api/connections/messenger/callback")
    // Register the optional Forms route for OpenAPI presence checks. These
    // synthetic values belong only to the test JVM, never the packaged server.
    environment("MANGO_FORMS_KEY", "synthetic-forms-key-for-contract-tests-only")
    environment("MANGO_FORMS_OWNER_ID", "00000000-0000-7000-8000-000000000001")
    // Контрактный тест читает спецификацию API из общей документации.
    // Без явного входа правка спецификации не перезапускала бы тесты:
    // Gradle считал бы результат актуальным. В образе Docker каталога
    // docs нет, поэтому вход объявлен коллекцией — отсутствие не ошибка.
    inputs.files(rootProject.file("../docs/api/openapi.yaml"))
        .withPropertyName("openApiSpec")
        .withPathSensitivity(PathSensitivity.RELATIVE)
}
