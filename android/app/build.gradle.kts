import java.security.MessageDigest
import java.net.URI
import org.gradle.api.artifacts.component.ModuleComponentIdentifier
plugins { id("com.android.application"); id("org.jetbrains.kotlin.android"); id("org.jetbrains.kotlin.plugin.compose") }
val nativeTdlib = providers.gradleProperty("nativeTdlib").orNull == "true"
val ownerLivePilot = providers.gradleProperty("ownerLivePilot").orNull == "true"
check(!ownerLivePilot || nativeTdlib) { "Owner live pilot requires nativeTdlib" }
// Private login acceptance only. Never inject credentials into the existing public CI artifacts.
// Installed APKs are inspectable; this is not a secret-storage mechanism.
val privateLoginSetting = providers.environmentVariable("TGPOSTONE_PRIVATE_LOGIN_ACCEPTANCE").orNull
check(privateLoginSetting == null || privateLoginSetting == "false" || privateLoginSetting == "true") {
    "Invalid private login acceptance setting"
}
val privateLoginAcceptance = privateLoginSetting == "true"
// Only the separate, owner-only private delivery workflow may use credentials
// on GitHub-hosted runners. The workflow checks repository visibility before
// secrets are available. These additional environment checks are defense in depth.
val privateBuildRepository = "kawsar98dd-lang/tgpostone-private-build"
val privateBuildApproved = providers.environmentVariable("TGPOSTONE_PRIVATE_BUILD_APPROVED").orNull == "true"
val privateBuildHostAllowed = if (providers.environmentVariable("GITHUB_ACTIONS").orNull == "true") {
    privateBuildApproved &&
        providers.environmentVariable("GITHUB_REPOSITORY").orNull == privateBuildRepository &&
        providers.environmentVariable("GITHUB_EVENT_NAME").orNull == "workflow_dispatch" &&
        providers.environmentVariable("GITHUB_ACTOR").orNull == "kawsar98dd-lang" &&
        providers.environmentVariable("GITHUB_TRIGGERING_ACTOR").orNull == "kawsar98dd-lang" &&
        providers.environmentVariable("GITHUB_WORKFLOW_REF").orNull ==
            "$privateBuildRepository/.github/workflows/private-acceptance.yml@refs/heads/release/v12.0.1-customer-candidate"
} else {
    !privateBuildApproved && providers.environmentVariable("CI").orNull.isNullOrEmpty()
}
// Separate explicit owner test target; never enabled in public CI.
val privateTextSetting = providers.environmentVariable("TGPOSTONE_PRIVATE_OWNED_TEXT_ACCEPTANCE").orNull
val privateTextChat = providers.environmentVariable("TGPOSTONE_PRIVATE_OWNED_TEXT_CHAT_ID").orNull
check(privateTextSetting == null || privateTextSetting == "true" || privateTextSetting == "false") {
    "Invalid private text acceptance setting"
}
val privateTextAcceptance = privateTextSetting == "true"
val privateOnceSetting = providers.environmentVariable("TGPOSTONE_PRIVATE_OWNED_ONCE_ACCEPTANCE").orNull
check(privateOnceSetting == null || privateOnceSetting == "true" || privateOnceSetting == "false") {
    "Invalid private once acceptance setting"
}
val privateOnceAcceptance = privateOnceSetting == "true"
// Group-first owner acceptance: one foreground, manually reviewed text post.
// Never enable group dispatch in public CI or unattended jobs.
val privateGroupSetting = providers.environmentVariable("TGPOSTONE_PRIVATE_GROUP_SINGLE_TEXT").orNull
check(privateGroupSetting == null || privateGroupSetting == "true" || privateGroupSetting == "false") {
    "Invalid private group single text setting"
}
val privateGroupAcceptance = privateGroupSetting == "true"
val privateGroupMediaSetting = providers.environmentVariable("TGPOSTONE_PRIVATE_GROUP_SINGLE_MEDIA").orNull
check(privateGroupMediaSetting == null || privateGroupMediaSetting == "true" || privateGroupMediaSetting == "false") {
    "Invalid private group single media setting"
}
val privateGroupMediaAcceptance = privateGroupMediaSetting == "true"
// Owned-channel acceptance only; fresh creator identity checked before every dispatch.
val privateOwnedContentSetting = providers.environmentVariable("TGPOSTONE_PRIVATE_OWNED_CONTENT").orNull
check(privateOwnedContentSetting == null || privateOwnedContentSetting == "true" || privateOwnedContentSetting == "false") {
    "Invalid private owned content setting"
}
val privateOwnedContentAcceptance = privateOwnedContentSetting == "true"
check(!privateOwnedContentAcceptance || privateGroupAcceptance) { "Owned content acceptance requires isolated private group candidate" }
check(!privateGroupMediaAcceptance || privateGroupAcceptance) { "Private single-group media requires private group acceptance" }
if (privateGroupAcceptance) {
    check(privateLoginAcceptance && nativeTdlib && !ownerLivePilot && !privateTextAcceptance && !privateOnceAcceptance) {
        "Private group acceptance requires isolated native customer login and no channel acceptance"
    }
    check(privateBuildHostAllowed) { "Private group acceptance needs an approved private build host" }
}
check(!privateOnceAcceptance || privateTextAcceptance) { "Private once requires pinned private text acceptance" }
if (privateTextAcceptance) {
    check(privateLoginAcceptance && nativeTdlib && !ownerLivePilot) { "Private owned text requires private customer login" }
    check(privateBuildHostAllowed) { "Private text acceptance needs an approved private build host" }
    check(privateTextChat?.matches(Regex("-[1-9][0-9]{0,18}")) == true &&
        (privateTextChat?.toLongOrNull() ?: 0L) < 0L) { "One explicit owned test channel required" }
} else {
    check(privateTextChat == null) { "Unexpected private text target" }
}
val privateApiId = providers.environmentVariable("TGPOSTONE_TELEGRAM_API_ID").orNull
val privateApiHash = providers.environmentVariable("TGPOSTONE_TELEGRAM_API_HASH").orNull
if (privateLoginAcceptance) {
    check(nativeTdlib && !ownerLivePilot) { "Private customer login requires native TDLib" }
    check(privateBuildHostAllowed) {
        "Private credentials require the owner-controlled private build host"
    }
    check(privateApiId?.matches(Regex("[1-9][0-9]{0,9}")) == true &&
        (privateApiId.toIntOrNull() ?: 0) > 0 &&
        privateApiHash?.matches(Regex("[0-9a-fA-F]{32}")) == true) {
        "Registered product Telegram application configuration required"
    }
} else {
    check(privateApiId == null && privateApiHash == null) { "Unexpected private Telegram configuration" }
}
// V13.5 staged public configuration; no secrets, no native dispatch enablement.
val projectConfigNames = listOf("tgpProjectId","tgpLicenseOrigin","tgpLicenseKid","tgpLicenseSpki","tgpOperationalOrigin")
val projectConfig = projectConfigNames.associateWith { providers.gradleProperty(it).orNull }
val projectLicenseConfigured = projectConfig.values.any { it != null }
val projectNativeAcceptance = providers.gradleProperty("tgpNativeLoginAcceptance").orNull == "true"
val projectOwnedTextAcceptance = providers.gradleProperty("tgpOwnedTextAcceptance").orNull == "true"
check(!projectOwnedTextAcceptance || projectNativeAcceptance) { "V2 owned text requires approved native acceptance" }
check(!projectNativeAcceptance || (projectLicenseConfigured && privateLoginAcceptance && nativeTdlib && privateBuildHostAllowed && !ownerLivePilot && !privateGroupAcceptance && !privateGroupMediaAcceptance && !privateOwnedContentAcceptance && !privateTextAcceptance && !privateOnceAcceptance)) { "V2 native acceptance requires approved private login-only build" }
fun projectPublicValue(name: String): String = projectConfig[name] ?: ""
fun projectHttpsOrigin(value: String): Boolean = runCatching {
    val u = URI(value)
    u.scheme == "https" && u.host != null && u.userInfo == null && u.path.isEmpty() && u.query == null && u.fragment == null &&
        u.port == -1 && value.matches(Regex("https://[a-z0-9.-]+")) && !u.host.endsWith(".invalid")
}.getOrDefault(false)
if (projectLicenseConfigured) {
    check(projectConfig.values.all { !it.isNullOrEmpty() }) { "Incomplete reviewed project config" }
    check(projectPublicValue("tgpProjectId").matches(Regex("[a-z0-9_-]{1,64}")))
    check(projectPublicValue("tgpLicenseKid").matches(Regex("[A-Za-z0-9_-]{1,32}")))
    check(projectPublicValue("tgpLicenseSpki").matches(Regex("[A-Za-z0-9_-]{122}")))
    check(projectHttpsOrigin(projectPublicValue("tgpLicenseOrigin")) && projectHttpsOrigin(projectPublicValue("tgpOperationalOrigin")))
    check(projectPublicValue("tgpLicenseOrigin") != projectPublicValue("tgpOperationalOrigin"))
    check((!privateLoginAcceptance || projectNativeAcceptance) && !ownerLivePilot) { "V2 native admission requires explicit private acceptance" }
}

val tdlibRoot = layout.projectDirectory.dir("generated/tdlib")
if (nativeTdlib) {
    listOf("java/org/drinkless/tdlib/Client.java", "java/org/drinkless/tdlib/TdApi.java", "libs/arm64-v8a/libtdjni.so", "libs/x86_64/libtdjni.so", "PROVENANCE.txt", "SHA256SUMS.txt").forEach {
        check(tdlibRoot.file(it).asFile.isFile) { "Native TDLib artifact missing: $it. Run scripts/build_tdlib_android.sh." }
    }
    val provenance = tdlibRoot.file("PROVENANCE.txt").asFile.readLines()
    check("TDLib=13dc0eb1222c037858df722cb0141ec436bb23b2" in provenance && "OpenSSL=938b2b47eb2a7c2d12fd0f23aa14b560249883ca" in provenance)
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
        ndkVersion = "28.2.13676358"
        sourceSets.getByName("main").java.srcDirs("src/native/java", tdlibRoot.dir("java"))
        sourceSets.getByName("main").jniLibs.srcDir(tdlibRoot.dir("libs"))
        sourceSets.getByName("androidTest").java.srcDir("src/nativeAndroidTest/java")
        defaultConfig { ndk { abiFilters += setOf("arm64-v8a", "x86_64") } }
    }
    if (!nativeTdlib) sourceSets.getByName("main").java.srcDir("src/noNative/java")
    namespace = "com.nativeautoposter.pro"
    compileSdk = 35
    buildToolsVersion = "35.0.0"
    defaultConfig { applicationId = "com.nativeautoposter.pro"; minSdk = 26; targetSdk = 35; versionCode = if(projectLicenseConfigured) 39 else if(privateOwnedContentAcceptance) 38 else if(privateGroupAcceptance) 36 else 34; versionName = if(privateOwnedContentAcceptance) "12.0.3" else if(privateGroupAcceptance) "12.0.1" else "11.2.3"; buildConfigField("boolean", "OWNER_LIVE_PILOT", "false"); buildConfigField("boolean", "COMMERCIAL_CANDIDATE", "false"); buildConfigField("boolean", "PROJECT_LICENSE_V2", "false"); buildConfigField("boolean", "PROJECT_NATIVE_ACCEPTANCE", "false"); buildConfigField("boolean", "PROJECT_OWNED_TEXT_ACCEPTANCE", "false"); buildConfigField("String", "TGP_PROJECT_ID", "\"\""); buildConfigField("String", "TGP_LICENSE_ORIGIN", "\"\""); buildConfigField("String", "TGP_LICENSE_KID", "\"\""); buildConfigField("String", "TGP_LICENSE_SPKI", "\"\""); buildConfigField("String", "TGP_OPERATIONAL_ORIGIN", "\"\""); buildConfigField("boolean", "CUSTOMER_PRIVATE_LOGIN", "false"); buildConfigField("boolean", "CUSTOMER_PRIVATE_GROUP_SINGLE_TEXT", "false"); buildConfigField("boolean", "CUSTOMER_PRIVATE_GROUP_SINGLE_MEDIA", "false"); buildConfigField("boolean", "CUSTOMER_PRIVATE_OWNED_CONTENT", "false"); buildConfigField("boolean", "CUSTOMER_PRIVATE_OWNED_TEXT", "false"); buildConfigField("boolean", "CUSTOMER_PRIVATE_OWNED_ONCE", "false"); buildConfigField("long", "CUSTOMER_PRIVATE_OWNED_TEXT_CHAT", "0L"); buildConfigField("int", "CUSTOMER_TELEGRAM_API_ID", "0"); buildConfigField("String", "CUSTOMER_TELEGRAM_API_HASH", "\"\""); testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner" }
    lint { abortOnError = true; textReport = true; xmlReport = true }
    buildFeatures { compose = true; buildConfig = true }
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
        create("ownerPilot") {
            initWith(getByName("release"))
            applicationIdSuffix = ".pilot"
            versionNameSuffix = "-pilot"
            isDebuggable = false
            signingConfig = null
            buildConfigField("boolean", "OWNER_LIVE_PILOT", ownerLivePilot.toString())
            matchingFallbacks += listOf("release")
        }
        // Isolated commercial enrollment candidate; never signed by owner-pilot workflow.
        create("customerCandidate") {
            initWith(getByName("release"))
            applicationIdSuffix = ".customer"
            versionNameSuffix = "-customer-candidate"
            isDebuggable = false
            signingConfig = null
            buildConfigField("boolean", "COMMERCIAL_CANDIDATE", "true")
            buildConfigField("boolean", "PROJECT_LICENSE_V2", projectLicenseConfigured.toString())
            buildConfigField("boolean", "PROJECT_NATIVE_ACCEPTANCE", projectNativeAcceptance.toString())
            buildConfigField("boolean", "PROJECT_OWNED_TEXT_ACCEPTANCE", projectOwnedTextAcceptance.toString())
            if(projectLicenseConfigured){versionNameSuffix="-v2-license-acceptance"}
            listOf("TGP_PROJECT_ID" to "tgpProjectId","TGP_LICENSE_ORIGIN" to "tgpLicenseOrigin","TGP_LICENSE_KID" to "tgpLicenseKid","TGP_LICENSE_SPKI" to "tgpLicenseSpki","TGP_OPERATIONAL_ORIGIN" to "tgpOperationalOrigin").forEach { (field, prop) ->
                buildConfigField("String", field, "\"" + projectPublicValue(prop) + "\"")
            }
            if (privateLoginAcceptance) {
                buildConfigField("boolean", "CUSTOMER_PRIVATE_LOGIN", "true")
                buildConfigField("boolean", "CUSTOMER_PRIVATE_GROUP_SINGLE_TEXT", privateGroupAcceptance.toString())
                buildConfigField("boolean", "CUSTOMER_PRIVATE_GROUP_SINGLE_MEDIA", privateGroupMediaAcceptance.toString())
                buildConfigField("boolean", "CUSTOMER_PRIVATE_OWNED_CONTENT", privateOwnedContentAcceptance.toString())
                if (privateTextAcceptance) {
                    buildConfigField("boolean", "CUSTOMER_PRIVATE_OWNED_TEXT", "true")
                    buildConfigField("boolean", "CUSTOMER_PRIVATE_OWNED_ONCE", privateOnceAcceptance.toString())
                    buildConfigField("long", "CUSTOMER_PRIVATE_OWNED_TEXT_CHAT", checkNotNull(privateTextChat) + "L")
                }
                buildConfigField("int", "CUSTOMER_TELEGRAM_API_ID", checkNotNull(privateApiId))
                buildConfigField("String", "CUSTOMER_TELEGRAM_API_HASH", "\"" + checkNotNull(privateApiHash) + "\"")
            }
            matchingFallbacks += listOf("release")
        }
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

/** Resolved Maven runtime coordinates, not merely declared direct dependencies. */
tasks.register("nativeDependencyInventory") {
    val report = layout.buildDirectory.file("reports/security/maven-runtime.tsv")
    outputs.file(report)
    outputs.upToDateWhen { false }
    doLast {
        val coordinates = listOf("debugRuntimeClasspath", "releaseRuntimeClasspath", "customerCandidateRuntimeClasspath")
            .flatMap { name -> configurations.getByName(name).incoming.resolutionResult.allComponents.mapNotNull { it.id as? ModuleComponentIdentifier } }
            .map { "${it.group}:${it.module}\t${it.version}" }.distinct().sorted()
        check(coordinates.isNotEmpty()) { "No resolved runtime dependencies" }
        report.get().asFile.apply { parentFile.mkdirs(); writeText(coordinates.joinToString("\n", postfix = "\n")) }
    }
}

/** Resolve AGP's actual UTP artifacts before booting the emulator. CI-only, no dependency override. */
tasks.register("prepareNativeInstrumentationDependencies") {
    doLast {
        check(nativeTdlib) { "Native instrumentation requires nativeTdlib" }
        val utp = configurations.filter { it.isCanBeResolved && it.name.startsWith("_internal-unified-test-platform-") }
        check(utp.any { it.name == "_internal-unified-test-platform-android-device-provider-ddmlib" }) { "AGP UTP provider configuration missing" }
        utp.sortedBy { it.name }.forEach { configuration ->
            val resolved = configuration.resolve()
            check(resolved.all { it.isFile }) { "UTP artifact missing" }
            println("Resolved "+configuration.name+": "+resolved.size+" artifacts")
        }
    }
}
