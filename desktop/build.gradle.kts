import org.jetbrains.compose.desktop.application.dsl.TargetFormat
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("org.jetbrains.kotlin.jvm")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.compose")
}

val appVersion = providers.gradleProperty("appVersion").get()

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

// The screens and the look are shared with the phone's app; the fonts are read as resources.
sourceSets {
    main {
        kotlin.srcDir(rootProject.file("ui/src"))
        resources.srcDir(rootProject.file("ui/res"))
    }
}

dependencies {
    implementation(project(":core"))
    implementation(compose.desktop.currentOs)
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
    implementation("com.google.zxing:core:3.5.3") // draws the pairing QR code
    implementation("net.java.dev.jna:jna:5.17.0") // asks Windows for the shortcuts that work in every program
    testImplementation(kotlin("test"))
    testImplementation("org.jetbrains.compose.ui:ui-test:1.12.2") // presses the buttons and the keys of the real screens
    testImplementation(platform("org.junit:junit-bom:5.11.4"))
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

// What is behind the shared screens and needs no window: the open note and the moving about.
tasks.test {
    useJUnitPlatform()
    testLogging {
        events("passed", "failed")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}

// Draws the screens into pictures without a window, for looking at them while they are being made.
tasks.register<JavaExec>("pictures") {
    classpath = sourceSets["test"].runtimeClasspath
    mainClass = "io.github.joonaduuniagentti.myfolder.desktop.PicturesKt"
    args(layout.buildDirectory.dir("pictures").get().asFile.path)
}

compose.desktop {
    application {
        mainClass = "io.github.joonaduuniagentti.myfolder.desktop.MainKt"

        nativeDistributions {
            targetFormats(TargetFormat.Msi)
            packageName = "MyFolder"
            packageVersion = appVersion
            // Parts of Java the packaged runtime must include: elliptic-curve cryptography for the
            // encrypted connection, and the Windows whole-tree folder watcher.
            modules("jdk.crypto.ec", "jdk.unsupported")
            description = "MyFolder"
            vendor = "MyFolder"
            // Extra files for the installed app: the small program behind the right-click entry
            // "Lähetä puhelimeen" (see desktop/helper), which the pipeline compiles into this folder.
            appResourcesRootDir.set(project.layout.projectDirectory.dir("resources"))

            windows {
                // Installs for the current user, so no administrator rights are needed.
                perUserInstall = true
                menuGroup = "MyFolder"
                menu = true
                shortcut = true
                // Fixed id: a newer installer upgrades the old installation in place.
                upgradeUuid = "9818d76b-d5ca-4393-b907-d3cfeab57ad9"
            }
        }
    }
}
