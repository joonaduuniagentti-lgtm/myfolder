plugins {
    id("com.android.application") version "9.5.3" apply false
    id("org.jetbrains.kotlin.jvm") version "2.4.21" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.4.21" apply false
    id("org.jetbrains.compose") version "1.12.2" apply false
}

// Repositories are declared per project (not in settings) because the Compose
// desktop plugin adds its own repository for the Windows installer tooling.
allprojects {
    repositories {
        google()
        mavenCentral()
    }
}
