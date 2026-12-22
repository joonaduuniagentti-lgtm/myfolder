plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

val appVersion = providers.gradleProperty("appVersion").get()
val appVersionCode = providers.gradleProperty("appVersionCode").get().toInt()

android {
    namespace = "io.github.joonaduuniagentti.myfolder"
    compileSdk = 37

    defaultConfig {
        applicationId = "io.github.joonaduuniagentti.myfolder"
        minSdk = 30
        targetSdk = 37
        versionCode = appVersionCode
        versionName = appVersion
        // Grants the permissions and points the shared tests at the phone's storage.
        testInstrumentationRunner = "io.github.joonaduuniagentti.myfolder.MyFolderTestRunner"
    }

    // The sync engine's own tests are compiled into the Android test app too, so the whole
    // suite also runs on a real Android system (emulator) and not only on Linux and Windows.
    sourceSets {
        // The screens and the look are shared with the computer's app.
        getByName("main") {
            kotlin.srcDir(rootProject.file("ui/src"))
            res.srcDir(rootProject.file("ui/res"))
        }
        getByName("androidTest") {
            kotlin.srcDir(rootProject.file("core/src/test/kotlin"))
        }
    }

    // The key that signs the releases is not in the repository. The pipeline takes it from the
    // repository's secrets and tells here where the file is. Without it the app is signed with
    // the machine's own debug key: good for testing, but it does not install over a release.
    val signingKey = providers.environmentVariable("MYFOLDER_SIGNING_KEY").orNull
    val signingPassword = providers.environmentVariable("MYFOLDER_SIGNING_PASSWORD").orNull
    if (signingKey != null) {
        signingConfigs.create("release") {
            storeFile = file(signingKey)
            storeType = "pkcs12"
            storePassword = signingPassword
            keyAlias = "myfolder"
            keyPassword = signingPassword
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName(if (signingKey != null) "release" else "debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }

    lint {
        abortOnError = false
    }
}

dependencies {
    implementation(project(":core"))

    implementation(platform("androidx.compose:compose-bom:2026.09.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("com.journeyapps:zxing-android-embedded:4.3.0") // reads the pairing QR code

    androidTestImplementation(kotlin("test-junit")) // lets the core tests (kotlin.test) run as JUnit 4 tests
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test:core:1.6.1")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    // Lets a test press the app's buttons and read its screens.
    androidTestImplementation(platform("androidx.compose:compose-bom:2026.09.00"))
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
}
