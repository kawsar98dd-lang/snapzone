import java.security.MessageDigest
plugins { id("com.android.application"); id("org.jetbrains.kotlin.android"); id("org.jetbrains.kotlin.plugin.compose") }
val nativeTdlib = providers.gradleProperty("nativeTdlib").orNull == "true"
val tdlibRoot = layout.projectDirectory.dir("generated/tdlib")
if (nativeTdlib) {
    listOf("java/org/drinkless/tdlib/Client.java", "java/org/drinkless/tdlib/TdApi.java", "libs/arm64-v8a/libtdjni.so", "libs/x86_64/libtdjni.so", "PROVENANCE.txt", "SHA256SUMS.txt").forEach {
        check(tdlibRoot.file(it).asFile.isFile) { "Native TDLib artifact missing: $it. Run scripts/build_tdlib_android.sh." }
    }
    val provenance = tdlibRoot.file("PROVENANCE.txt").asFile.readLines()
    check("TDLib=13dc0eb1222c037858df722cb0141ec436bb23b2" in provenance && "OpenSSL=67b5686b4419b4cb8caa502711c41815f5279751" in provenance)
    val hashes = tdlibRoot.file("SHA256SUMS.txt").asFile.readLines().associate { it.substringAfter("  ") to it.substringBefore("  ") }
    val generated = listOf("java/org/drinkless/tdlib/Client.java", "java/org/drinkless/tdlib/TdApi.java", "libs/arm64-v8a/libtdjni.so", "libs/x86_64/libtdjni.so")
    generated.forEach { path ->
        val md = MessageDigest.getInstance("SHA-256")
        tdlibRoot.file(path).asFile.inputStream().use { input ->
            val buffer = ByteArray(65536)
            while (true) { val n = input.read(buffer); if (n < 0) break; md.update(buffer, 0, n) }
        }
        check(md.digest().joinToString("") { "%02x".format(it.toInt() and 255) } == hashes[path]) { "TDLib artifact checksum mismatch: $path" }
    }
}
android {
    if (nativeTdlib) {
        sourceSets.getByName("main").java.srcDirs("src/native/java", tdlibRoot.dir("java"))
        sourceSets.getByName("main").jniLibs.srcDir(tdlibRoot.dir("libs"))
        sourceSets.getByName("androidTest").java.srcDir("src/nativeAndroidTest/java")
        defaultConfig { ndk { abiFilters += setOf("arm64-v8a", "x86_64") } }
    }
    namespace = "com.nativeautoposter.pro"
    compileSdk = 35
    buildToolsVersion = "35.0.0"
    defaultConfig { applicationId = "com.nativeautoposter.pro"; minSdk = 26; targetSdk = 35; versionCode = 27; versionName = "11.0.0-native-foundation-dev"; testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner" }
    buildFeatures { compose = true }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
    buildTypes {
        debug { applicationIdSuffix = ".dev"; versionNameSuffix = "-debug" }
        // Stable owner review is a separate install from ephemeral CI debug.
        // Signed only in the manual owner signing workflow.
        create("review") {
            initWith(getByName("debug"))
            applicationIdSuffix = ".review"
            versionNameSuffix = "-review"
            isDebuggable = true
            signingConfig = null
            matchingFallbacks += listOf("debug")
        }
        release { isMinifyEnabled = false; isDebuggable = false }
        create("staging") {
            initWith(getByName("release"))
            applicationIdSuffix = ".staging"
            versionNameSuffix = "-staging"
            isDebuggable = false
            matchingFallbacks += listOf("release")
        }
    }
}
dependencies {
    testImplementation("junit:junit:4.13.2")
    if (nativeTdlib) {
        implementation("androidx.annotation:annotation:1.9.1")
        androidTestImplementation("androidx.test:runner:1.6.2")
        androidTestImplementation("androidx.test.ext:junit:1.2.1")
    }
    implementation(platform("androidx.compose:compose-bom:2025.02.00"))
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.ui:ui")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.1")
}
