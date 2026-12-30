import java.net.URI
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.Properties

plugins {
    id("com.android.application")
    kotlin("android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Resolved at build time only. A clean install works with airplane mode on.
val modelAssets = layout.buildDirectory.dir("generated/whisper/assets")
val modelRevision = "5359861c739e955e79d9a303bcbc70fb988958b1"
val modelSha256 = "818710568da3ca15689e31a743197b520007872ff9576237bda97bd1b469c3d7"
val prepareSpeechModel by tasks.registering {
    val modelUrl = "https://huggingface.co/ggerganov/whisper.cpp/resolve/$modelRevision/ggml-tiny-q5_1.bin"
    inputs.property("url", modelUrl)
    inputs.property("sha256", modelSha256)
    val destination = modelAssets.map { it.file("whisper-tiny.bin") }
    outputs.file(destination)
    doLast {
        val file = destination.get().asFile
        file.parentFile.mkdirs()
        val part = Files.createTempFile(file.parentFile.toPath(), "whisper", ".part")
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            URI(modelUrl).toURL().openConnection().apply {
                connectTimeout = 30_000
                readTimeout = 120_000
            }.getInputStream().use { stream ->
                DigestInputStream(stream, digest).use { input ->
                    Files.newOutputStream(part).use { output -> input.copyTo(output) }
                }
            }
            check(digest.digest().joinToString("") { "%02x".format(it) } == modelSha256) {
                "Whisper model checksum mismatch"
            }
            Files.move(part, file.toPath(), StandardCopyOption.REPLACE_EXISTING)
        } finally {
            Files.deleteIfExists(part)
        }
    }
}

// Labs › Dictation sounds plays desktop Hex's own sound sets, read from the repository rather than copied: the
// dictation sounds of each set only (none of the onboarding sounds), as assets/sounds/<set>/<sound>.wav.
val soundAssets = layout.buildDirectory.dir("generated/sounds/assets")
val prepareDictationSounds by tasks.registering(Sync::class) {
    val sets = listOf("classic", "signature", "click", "soft", "wood", "analog", "thock")
    val sounds = listOf("start", "stop", "done", "cancel", "error")
    from(rootProject.file("../resources/audio/sounds")) {
        sets.forEach { set -> sounds.forEach { include("$set/$it.wav") } }
    }
    into(soundAssets.map { it.dir("sounds") })
}

// Release signing data comes only from environment variables or from a properties file outside this
// repository, never from a checked-in path or the debug key (see BUILDING.md). Environment variables
// win over the properties file: HEX_ANDROID_KEYSTORE_FILE, HEX_ANDROID_KEYSTORE_PASSWORD,
// HEX_ANDROID_KEY_ALIAS and HEX_ANDROID_KEY_PASSWORD, or HEX_ANDROID_KEYSTORE_PROPERTIES pointing at a
// properties file with storeFile/storePassword/keyAlias/keyPassword (storeFile relative to that file).
val repoRoot = rootProject.projectDir.parentFile.canonicalFile
fun signingEnv(name: String) = providers.environmentVariable(name).orNull?.trim()?.takeIf { it.isNotEmpty() }
val uploadProperties = signingEnv("HEX_ANDROID_KEYSTORE_PROPERTIES")?.let(::file)
    ?: File(System.getProperty("user.home"), ".config/hex-android/keystore.properties")
val upload = Properties().apply {
    if (uploadProperties.isFile) uploadProperties.inputStream().use(::load)
}
fun uploadValue(key: String, envName: String) = signingEnv(envName) ?: upload.getProperty(key)?.takeIf { it.isNotBlank() }
val uploadStoreFile = signingEnv("HEX_ANDROID_KEYSTORE_FILE")?.let { rootProject.file(it).canonicalFile }
    ?: uploadValue("storeFile", "HEX_ANDROID_KEYSTORE_FILE")?.let { uploadProperties.parentFile.resolve(it).canonicalFile }
val uploadStorePassword = uploadValue("storePassword", "HEX_ANDROID_KEYSTORE_PASSWORD")
val uploadKeyAlias = uploadValue("keyAlias", "HEX_ANDROID_KEY_ALIAS")
val uploadKeyPassword = uploadValue("keyPassword", "HEX_ANDROID_KEY_PASSWORD")
val requireUploadKey by tasks.registering {
    doLast {
        check(!uploadProperties.canonicalFile.toPath().startsWith(repoRoot.toPath())) {
            "Release signing properties file must be outside the repository " +
                "(HEX_ANDROID_KEYSTORE_PROPERTIES, or ~/.config/hex-android/keystore.properties)."
        }
        val missing = mutableListOf<String>()
        if (uploadStoreFile == null) missing += "storeFile (HEX_ANDROID_KEYSTORE_FILE, or storeFile in the properties file)"
        if (uploadStorePassword == null) missing += "storePassword (HEX_ANDROID_KEYSTORE_PASSWORD, or storePassword in the properties file)"
        if (uploadKeyAlias == null) missing += "keyAlias (HEX_ANDROID_KEY_ALIAS, or keyAlias in the properties file)"
        if (uploadKeyPassword == null) missing += "keyPassword (HEX_ANDROID_KEY_PASSWORD, or keyPassword in the properties file)"
        check(missing.isEmpty()) {
            "Release signing is not configured; missing: ${missing.joinToString(", ")}. " +
                "Create your own keystore outside this repository and supply it through those environment " +
                "variables or a properties file outside the repository (see BUILDING.md). " +
                "There is no fallback to the debug key."
        }
        check(!uploadStoreFile!!.toPath().startsWith(repoRoot.toPath())) {
            "Release keystore must be outside the repository."
        }
        check(uploadStoreFile.isFile) {
            "Release keystore file not found (check HEX_ANDROID_KEYSTORE_FILE or storeFile in the properties file)."
        }
    }
}

// Hex Preview (the `preview` build type) is signed with its own key, never the Play upload key, read the same way.
val previewProperties = providers.environmentVariable("HEX_ANDROID_PREVIEW_KEYSTORE_PROPERTIES").orNull
    ?.let(::file) ?: File(System.getProperty("user.home"), ".config/hex-android-preview/keystore.properties")
val previewKey = Properties().apply {
    if (previewProperties.isFile) previewProperties.inputStream().use(::load)
}
val requirePreviewKey by tasks.registering {
    doLast {
        check(listOf("storeFile", "storePassword", "keyAlias", "keyPassword").all { !previewKey.getProperty(it).isNullOrBlank() } &&
            previewProperties.parentFile.resolve(previewKey.getProperty("storeFile")).isFile) {
            "Hex Preview packaging requires the preview keystore and its keystore.properties."
        }
    }
}
// A Hex Preview build's number: the count of commits up to the commit it builds, which only grows.
// A local build without it is build 1 and updates to any published one. (No preview build type is
// defined in this fork; see below.)
val previewBuild = providers.gradleProperty("hexPreviewBuild").orNull?.toInt() ?: 1
// Hex Melior: no preview update channel. The preview build type below is removed, so nothing in this fork
// can fetch Hex's channel (its sources under src/preview stay in the tree, unwired).
// Send feedback's Bellhop report key (gradle.properties, or -PhexFeedbackKey=…): publishable, it can only send feedback
// to Hex's inbox, and kept out of the source so it can be rotated. Empty: the build has no Send feedback.
val feedbackKey = providers.gradleProperty("hexFeedbackKey").orNull?.trim().orEmpty()
check(feedbackKey.isEmpty() || Regex("bh_pub_[0-9a-f]{64}").matches(feedbackKey)) { "hexFeedbackKey must be a Bellhop report key (bh_pub_…)" }

android {
    namespace = "ly.anoma.hex"
    // Hex Melior: pin the installed build-tools so AGP uses them instead of auto-downloading its default
    // (35.0.0) into a possibly shared, read-only SDK. See BUILDING.md.
    buildToolsVersion = "36.0.0"
    compileSdk = 36
    ndkVersion = "27.2.12479018"

    defaultConfig {
        // Hex Melior: an independent applicationId so this fork installs beside official Hex. The Kotlin
        // namespace above stays ly.anoma.hex (see BUILDING.md).
        applicationId = "app.hexmelior"
        minSdk = 31
        targetSdk = 36
        versionCode = 15
        versionName = "0.5.2"
        testInstrumentationRunner = "ly.anoma.hex.keyboard.PanelTestRunner"
        buildConfigField("String", "FEEDBACK_KEY", "\"$feedbackKey\"")
        // Labs › Diagnostics: Hex Preview and debug builds (below), never the Play release.
        buildConfigField("boolean", "DIAGNOSTICS", "false")
        ndk { abiFilters += "arm64-v8a" }
        externalNativeBuild.cmake {
            arguments += listOf("-DANDROID_STL=c++_static", "-DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON")
            targets += listOf("hexspeech", "hexspeech_v82", "hexenglish", "hexenglish_v82", "hextinyasr")
        }
    }
    externalNativeBuild.cmake {
        path = file("src/main/cpp/CMakeLists.txt")
        version = "3.22.1"
    }
    signingConfigs {
        create("upload") {
            storeFile = uploadStoreFile
            storePassword = uploadStorePassword
            keyAlias = uploadKeyAlias
            keyPassword = uploadKeyPassword
        }
        create("preview") {
            storeFile = previewKey.getProperty("storeFile")?.let { previewProperties.parentFile.resolve(it) }
            storePassword = previewKey.getProperty("storePassword")
            keyAlias = previewKey.getProperty("keyAlias")
            keyPassword = previewKey.getProperty("keyPassword")
        }
    }
    buildTypes {
        debug { buildConfigField("boolean", "DIAGNOSTICS", "true") }
        release {
            // A proper release build: not debuggable, and signed only with the upload key above
            // (requireUploadKey fails packaging with a clear message when it is missing).
            isDebuggable = false
            isJniDebuggable = false
            // Code shrinking stays off: it is not proven here for dictation, the keyboard and
            // settings, so the release build ships the same code as debug, only non-debuggable
            // and signed as above.
            isMinifyEnabled = false
            isShrinkResources = false
            signingConfig = signingConfigs.getByName("upload")
        }
        // Hex Melior: upstream's Hex Preview build type (an APK outside Google Play with its own updater in
        // src/preview, checking Hex's channel) is not defined here, so this fork has no updater at all:
        // debug and release use src/play's empty one, as Play builds do.
    }
    sourceSets["debug"].java.srcDir("src/play/java")
    sourceSets["release"].java.srcDir("src/play/java")
    // Labs › Diagnostics' speed-test clip ships only where the page does.
    sourceSets["debug"].assets.srcDir("src/diagnostics/assets")
    packaging.resources.excludes += "DebugProbesKt.bin"
    buildFeatures { compose = true; buildConfig = true }
    // TypingModel.asset maps each typing file through openFd, which fails on a compressed asset (TypingAssetsTest).
    // Labs › Dictation sounds hands SoundPool each sound through openFd too.
    androidResources { noCompress += listOf("bin", "hextm", "valid", "capitals", "spellings", "wav") }
    sourceSets["main"].assets.srcDir(modelAssets)
    sourceSets["main"].assets.srcDir(soundAssets)
    // The Hex words file's shared cases, read by path rather than copied.
    sourceSets["test"].resources.srcDir("../../tests/fixtures/hex-words")
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

androidComponents {
    onVariants(selector().withBuildType("preview")) { variant ->
        val name = "${android.defaultConfig.versionName}-preview.$previewBuild"
        variant.outputs.forEach { it.versionCode.set(previewBuild); it.versionName.set(name) }
    }
}

kotlin.compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
tasks.matching { it.name in setOf("packageRelease", "packageReleaseBundle", "signReleaseBundle", "bundleRelease", "assembleRelease", "lintVitalRelease") }
    .configureEach { dependsOn(requireUploadKey) }
tasks.matching { it.name in setOf("packagePreview", "assemblePreview") }.configureEach { dependsOn(requirePreviewKey) }
// Unmodified InterVariable.ttf from rsms/inter v4.1, stored locally for offline builds.
val verifyInter by tasks.registering {
    val font = file("src/main/res/font/inter_variable.ttf")
    inputs.file(font)
    doLast {
        check(MessageDigest.getInstance("SHA-256").digest(font.readBytes()).joinToString("") { "%02x".format(it) }
            == "4989b125924991b90d05b2d16e0e388c48f7d5bb8b30539bbf9c755278d0ccaf") { "Inter v4.1 checksum mismatch" }
    }
}
// Pin the licensed HXTM files. An older prototype word-pair list cannot slip into an APK.
val verifyTypingModels by tasks.registering {
    val dir = file("src/main/assets/typing")
    val names = listOf("en.hextm", "es.hextm", "de.hextm", "nb.hextm", "fr.hextm", "it.hextm", "pt.hextm", "en.valid",
        "es.valid", "de.valid", "nb.valid", "fr.valid", "it.valid", "pt.valid",
        "en.capitals", "es.capitals", "de.capitals", "fr.capitals", "it.capitals", "pt.capitals", "en.spellings")
    val manifest = dir.resolve("SHA256SUMS")
    inputs.files(names.map(dir::resolve) + manifest)
    doLast {
        val entries = manifest.readLines().map { it.trim().split(Regex("\\s+")) }.associate { it.last() to it.first() }
        check(entries.keys == names.toSet())
        for (name in names) {
            val actual = MessageDigest.getInstance("SHA-256").digest(dir.resolve(name).readBytes()).joinToString("") { "%02x".format(it) }
            check(entries[name] == actual) { "Unverified typing model: $name" }
        }
    }
}
tasks.named("preBuild").configure { dependsOn(prepareSpeechModel, prepareDictationSounds, verifyInter, verifyTypingModels) }
// Every native library the APK ships, Hex's own and AndroidX's prebuilt ones, gets the check Hex's get when they are built
// (src/main/cpp/check-imports.cmake): no call that starts, replaces or traces a process or loads a shared object, and
// nothing exported but JNI entry points.
tasks.matching { it.name.matches(Regex("merge(Debug|Release|Preview)NativeLibs")) }.configureEach {
    val script = file("src/main/cpp/check-imports.cmake")
    // Hex Melior: CMake 3.22.1 may live outside the SDK (cmake.dir in local.properties, see BUILDING.md),
    // so a shared, read-only SDK needs no cmake installed into it.
    val cmake = run {
        val local = Properties().apply {
            rootProject.file("local.properties").takeIf { it.isFile }?.inputStream()?.use(::load)
        }
        val fromDir = local.getProperty("cmake.dir")?.let { rootProject.file(it).resolve("bin/cmake") }
        if (fromDir != null && fromDir.isFile) fromDir else android.sdkDirectory.resolve("cmake/3.22.1/bin/cmake")
    }
    val nm = android.ndkDirectory.resolve("toolchains/llvm/prebuilt").listFiles().orEmpty().map { it.resolve("bin/llvm-nm") }
    doLast {
        val tool = nm.first { it.canExecute() }
        val libraries = outputs.files.asFileTree.matching { include("**/*.so") }.files
        check(libraries.isNotEmpty()) { "No native libraries to check" }
        for (library in libraries) {
            val process = ProcessBuilder(cmake.path, "-DNM=${tool.path}", "-DLIB=${library.path}", "-P", script.path)
                .redirectErrorStream(true).start()
            val output = process.inputStream.bufferedReader().readText()
            check(process.waitFor() == 0) { output.trim() }
        }
    }
}

dependencies {
    implementation("androidx.activity:activity-compose:1.10.1")
    // The style bundle Android's password managers require to render inline suggestions in the strip.
    implementation("androidx.autofill:autofill:1.1.0")
    implementation(platform("androidx.compose:compose-bom:2025.05.01"))
    implementation("androidx.compose.material3:material3")
    // The keyboard's emoji panel (Apache 2.0): categories, recents and skin tones, all kept on the device.
    implementation("androidx.emoji2:emoji2-emojipicker:1.7.0")
    implementation("androidx.emoji2:emoji2:1.7.0")
    // The release manifest removes the benchmark-only ProfileInstallReceiver (src/release). It already
    // arrives transitively at runtime; naming it here puts the class on the compile classpath so
    // lintRelease's MissingClass check passes.
    implementation("androidx.profileinstaller:profileinstaller:1.4.0")
    testImplementation("junit:junit:4.13.2")
    androidTestImplementation(platform("androidx.compose:compose-bom:2025.05.01"))
    androidTestImplementation("androidx.startup:startup-runtime:1.1.1")
    androidTestImplementation("junit:junit:4.13.2")
}
