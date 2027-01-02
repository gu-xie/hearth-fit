import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
}

val keystorePropertiesFile = rootProject.file("keystore.properties")
val keystoreProperties = Properties().apply {
    if (keystorePropertiesFile.exists()) {
        keystorePropertiesFile.inputStream().use { load(it) }
    }
}

val stagingAccountUrlProp = (project.findProperty("hearth.accountControlPlaneUrl") as String?)
    ?.trim()
    ?.takeIf { it.startsWith("https://") }
    ?: "https://app.hearthfit.app"

val debugGeminiEndpointProp = (project.findProperty("hearth.debugGeminiEndpoint") as String?)
    ?.trim()
    ?.takeIf { it.startsWith("ws://127.0.0.1") || it.startsWith("ws://localhost") }
    ?: ""

android {
    namespace = "app.hearthfit.android"
    compileSdk = 35
    ndkVersion = "27.0.12077973"
    externalNativeBuild {
        ndkBuild { path = file("src/main/jni/Android.mk") }
    }

    defaultConfig {
        applicationId = "app.hearthfit.android"
        minSdk = 26
        targetSdk = 35
        versionCode = 22
        versionName = "0.1.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        vectorDrawables {
            useSupportLibrary = true
        }
    }

    signingConfigs {
        if (keystorePropertiesFile.exists()) {
            create("release") {
                storeFile = rootProject.file(keystoreProperties.getProperty("storeFile"))
                storePassword = keystoreProperties.getProperty("storePassword")
                keyAlias = keystoreProperties.getProperty("keyAlias")
                keyPassword = keystoreProperties.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            buildConfigField("String", "ACCOUNT_CONTROL_PLANE_URL", "\"https://app.hearthfit.app\"")
            buildConfigField("String", "DEBUG_GEMINI_LIVE_ENDPOINT", "\"\"")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            signingConfig = signingConfigs.findByName("release")
        }
        debug {
            if (project.hasProperty("hearth.replicaGate")) applicationIdSuffix = ".replicatest"
            if (project.findProperty("hearth.stagingGate") == "true") {
                require(stagingAccountUrlProp.trimEnd('/') == "https://staging-app.hearthfit.app") {
                    "The isolated QA app must use the staging account service."
                }
                applicationIdSuffix = ".staginggate"
            }
            if (project.hasProperty("hearth.replicaBenchmark")) {
                // Keep the isolated loopback fixture and debug signing. Measure ART
                // without the debugger and with the same optimizer rules as release.
                require(applicationIdSuffix == ".replicatest")
                isDebuggable = false
                isMinifyEnabled = true
                isShrinkResources = true
                buildConfigField("boolean", "DEBUG", "true")
                proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            }
            buildConfigField(
                "String",
                "ACCOUNT_CONTROL_PLANE_URL",
                "\"${stagingAccountUrlProp.replace("\"", "")}\""
            )
            buildConfigField(
                "String",
                "DEBUG_GEMINI_LIVE_ENDPOINT",
                "\"${debugGeminiEndpointProp.replace("\"", "")}\""
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
        freeCompilerArgs += listOf(
            "-opt-in=androidx.compose.foundation.layout.ExperimentalLayoutApi",
            "-opt-in=androidx.compose.material3.ExperimentalMaterial3Api",
        )
    }

    testOptions.unitTests.isIncludeAndroidResources = true

    buildFeatures {
        compose = true
        buildConfig = true
    }

    sourceSets["androidTest"].assets.srcDir("../../vault/contracts")
    sourceSets["androidTest"].assets.srcDir("../../docs/sync/fixtures")
    sourceSets["test"].resources.srcDir("../../docs/sync/fixtures")
    sourceSets["main"].assets.srcDir("../../HearthFit/CardioReport.bundle")
    if (project.hasProperty("cardioFixtures")) {
        sourceSets["debug"].assets.srcDir("../../Tests/CardioReport/fixtures")
    }

    androidResources {
        noCompress += listOf("mp4")
    }

    packaging {
        dex.useLegacyPackaging = false
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
    }
}

dependencies {
    implementation(project(":core"))
    implementation("androidx.sqlite:sqlite:2.4.0")
    implementation("net.zetetic:sqlcipher-android:4.13.0")
    testImplementation("androidx.sqlite:sqlite-framework:2.4.0")

    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-process:2.8.7")
    implementation("androidx.activity:activity-compose:1.9.3")

    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")

    implementation("androidx.media3:media3-exoplayer:1.5.0")
    implementation("androidx.media3:media3-ui:1.5.0")

    implementation("androidx.health.connect:connect-client:1.1.0-beta01")
    implementation("androidx.browser:browser:1.8.0")
    implementation("androidx.work:work-runtime-ktx:2.10.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.google.crypto.tink:tink-android:1.15.0")
    implementation("com.google.mlkit:text-recognition:16.0.1")

    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    testImplementation(platform("androidx.compose:compose-bom:2024.12.01"))
    testImplementation("androidx.compose.ui:ui-test-junit4")
    testImplementation("junit:junit:4.13.2")
    testImplementation(kotlin("test-junit"))
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.9.0")
    testImplementation("org.robolectric:robolectric:4.14.1")

    androidTestImplementation(platform("androidx.compose:compose-bom:2024.12.01"))
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test:rules:1.6.1")

    debugImplementation("androidx.compose.ui:ui-tooling")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}

// The synthetic loopback vault must observe a fresh upload in this test invocation.
tasks.withType<Test>().configureEach {
    if (System.getenv("HEARTH_QA_PORT") != null) {
        outputs.upToDateWhen { false }
        outputs.doNotCacheIf("uses a process-local test vault") { true }
    }
}
