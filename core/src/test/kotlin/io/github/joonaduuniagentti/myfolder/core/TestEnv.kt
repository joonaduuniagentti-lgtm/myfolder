package io.github.joonaduuniagentti.myfolder.core

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths

/**
 * Where and how the tests run. On a computer nothing is set and the defaults apply. The
 * Android test runner sets the properties below, so that the very same tests run on a
 * phone's shared storage and wait longer on a slow emulator.
 */
object TestEnv {
    /** Folder on the device's shared storage for the folders under test, or null to use a temporary folder. */
    val sharedStorage: Path?
        get() = System.getProperty("myfolder.test.shared")?.let { Files.createDirectories(Paths.get(it)) }

    /** Waits are multiplied by this. */
    val slowness: Long get() = System.getProperty("myfolder.test.slowness")?.toLongOrNull() ?: 1L
}
