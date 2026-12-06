import java.security.MessageDigest

plugins {
    id("mango.android.library")
    id("mango.android.hilt")
}

android {
    namespace = "com.mango.core.security"
    defaultConfig { consumerProguardFiles("consumer-rules.pro") }
    // Built from pinned Rust sources with crypto/mango-e2ee/scripts/build.sh android.
    sourceSets.getByName("main").jniLibs.srcDir(rootProject.file("../crypto/mango-e2ee/build/android"))
}

dependencies {
    implementation(projects.core.common)
    implementation(libs.androidx.core.ktx)

    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.junit)
}

val cryptoRoot = rootProject.file("../crypto/mango-e2ee")
val verifyNativeE2ee by tasks.registering {
    description = "Reject missing or stale MLS native binaries before release packaging"
    val sourceTree = fileTree(cryptoRoot) {
        include("Cargo.toml", "Cargo.lock", "rust-toolchain.toml", "src/**/*.rs", "web/**/*.mjs", "scripts/build.sh", "scripts/provenance.py")
    }
    inputs.files(sourceTree, cryptoRoot.resolve("build/android/provenance.json"), cryptoRoot.resolve("build/android/arm64-v8a/libmango_e2ee.so"))
    doLast {
        fun sha(file: java.io.File): String {
            require(file.isFile) { "Missing E2EE file: ${file.name}; run scripts/build.sh android" }
            val hash = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buffer = ByteArray(65536)
                while (true) { val read = input.read(buffer); if (read < 0) break; hash.update(buffer, 0, read) }
            }
            return hash.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
        }
        val manifestFile = cryptoRoot.resolve("build/android/provenance.json")
        require(manifestFile.isFile) { "Missing E2EE provenance; run scripts/build.sh android" }
        val manifest = groovy.json.JsonSlurper().parse(manifestFile) as Map<*, *>
        require(manifest["format"] == 1 && manifest["target"] == "android") { "Invalid E2EE provenance" }
        val currentSources = sourceTree.files.associate { it.relativeTo(cryptoRoot).invariantSeparatorsPath to sha(it) }
        require(manifest["sources"] == currentSources) { "E2EE sources changed; rebuild native engine before release" }
        val artifact = "arm64-v8a/libmango_e2ee.so"
        require(manifest["artifacts"] == mapOf(artifact to sha(cryptoRoot.resolve("build/android/$artifact")))) { "Native E2EE binary changed; rebuild before release" }
    }
}
tasks.configureEach {
    if (name == "preReleaseBuild") dependsOn(verifyNativeE2ee)
}
