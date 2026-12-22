import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("org.jetbrains.kotlin.jvm")
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    testImplementation(kotlin("test"))
    testImplementation(platform("org.junit:junit-bom:5.11.4"))
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.test {
    useJUnitPlatform()
    testLogging {
        // Print the full message of a failed assertion into the build log.
        events("failed")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}

// The app version lives in gradle.properties and is baked into a resource that
// both apps read through CoreInfo.
tasks.processResources {
    val appVersion = providers.gradleProperty("appVersion").get()
    inputs.property("appVersion", appVersion)
    filesMatching("myfolder-version.properties") {
        expand("appVersion" to appVersion)
    }
}
