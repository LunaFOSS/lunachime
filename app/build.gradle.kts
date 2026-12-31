plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

val releaseSigningVariables = listOf(
    "LUNA_KEYSTORE_FILE", "LUNA_KEYSTORE_PASSWORD", "LUNA_KEY_ALIAS", "LUNA_KEY_PASSWORD",
)

fun signingFlag(name: String) = providers.gradleProperty(name).orNull?.let {
    requireNotNull(it.toBooleanStrictOrNull()) { "$name must be true or false." }
} ?: false

val hasReleaseSigning = signingFlag("signRelease")
val signReleaseWithDebugKey = signingFlag("signReleaseWithDebugKey")
require(!hasReleaseSigning || !signReleaseWithDebugKey) {
    "Release credentials and debug signing cannot be combined."
}

android {
    namespace = "com.lunachime.app"
    compileSdk = 37
    defaultConfig {
        applicationId = "com.lunachime.app"
        minSdk = 26
        targetSdk = 36
        versionCode = 38
        versionName = "1.1.0"
    }
    buildFeatures {
        buildConfig = true
        compose = true
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    if (hasReleaseSigning) {
        val releaseSigningValues = releaseSigningVariables.associateWith { name ->
            requireNotNull(providers.environmentVariable(name).orNull?.takeIf { it.isNotEmpty() }) {
                "Set $name to sign a release."
            }
        }
        signingConfigs.create("release") {
            storeFile = rootProject.file(releaseSigningValues.getValue("LUNA_KEYSTORE_FILE"))
            storePassword = releaseSigningValues["LUNA_KEYSTORE_PASSWORD"]
            keyAlias = releaseSigningValues["LUNA_KEY_ALIAS"]
            keyPassword = releaseSigningValues["LUNA_KEY_PASSWORD"]
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            signingConfig = when {
                hasReleaseSigning -> signingConfigs.getByName("release")
                signReleaseWithDebugKey -> signingConfigs.getByName("debug")
                else -> null
            }
        }
    }
    lint { abortOnError = true }
    testOptions { unitTests.isIncludeAndroidResources = true }
}

kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}

dependencies {
    implementation(project(":core"))
    implementation(platform("androidx.compose:compose-bom:2026.08.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended:1.7.8")
    implementation("androidx.activity:activity-compose:1.11.0")
    implementation("androidx.core:core-ktx:1.17.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.4")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.18.1")
    testImplementation("androidx.test:core:1.7.0")
    testImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}

tasks.withType<Test>().configureEach {
    providers.environmentVariable("LUNA_ROBOLECTRIC_DIR").orNull?.let { root ->
        val sdks = rootProject.file("$root/sdk")
        systemProperty("robolectric.dependency.dir", sdks.absolutePath)
        systemProperty("robolectric.offline", "true")
        inputs.files(sdks).withPropertyName("robolectricSdks").withPathSensitivity(PathSensitivity.RELATIVE)
    }
    jvmArgs("--enable-native-access=ALL-UNNAMED", "--add-opens=java.base/java.lang=ALL-UNNAMED", "--add-opens=java.base/java.io=ALL-UNNAMED")
}

tasks.register("checkReleaseNotices") {
    group = "verification"
    description = "Checks the packaged GPL and the release dependency inventory."
    val assets = layout.projectDirectory.dir("src/main/assets")
    val license = rootProject.layout.projectDirectory.file("LICENSE")
    val packagedLicense = assets.file("licenses/luna-license.txt")
    val notices = assets.file("third-party-notices.txt")
    val coordinates = configurations.named("releaseRuntimeClasspath").map { classpath ->
        classpath.incoming.resolutionResult.allComponents.mapNotNull {
            (it.id as? ModuleComponentIdentifier)?.displayName
        }.toSortedSet()
    }
    inputs.files(license, packagedLicense, notices)
    inputs.property("coordinates", coordinates)
    doLast {
        check(license.asFile.readBytes().contentEquals(packagedLicense.asFile.readBytes())) {
            "The packaged app license must match LICENSE."
        }
        val coordinate = Regex("""[\w.-]+:[\w.-]+:[\w.+-]+""")
        val listed = notices.asFile.readLines().filter(coordinate::matches).toSet()
        val resolved = coordinates.get()
        check(listed == resolved) {
            "Review third-party-notices.txt. Missing: ${resolved - listed}. Unused: ${listed - resolved}."
        }
    }
}
