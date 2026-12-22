package io.github.joonaduuniagentti.myfolder.core

import java.util.Properties

/** Facts shared by the Android and Windows apps. */
object CoreInfo {
    /** TCP port the phone listens on. */
    const val DEFAULT_PORT: Int = 47115

    /** App version from gradle.properties, or "?" if the resource is missing. */
    val version: String by lazy {
        val stream = CoreInfo::class.java.getResourceAsStream("/myfolder-version.properties")
        if (stream == null) {
            "?"
        } else {
            stream.use { Properties().apply { load(it) }.getProperty("version", "?") }
        }
    }
}
