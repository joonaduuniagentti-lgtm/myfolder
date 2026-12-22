package io.github.joonaduuniagentti.myfolder.core

import kotlin.test.Test
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class CoreInfoTest {
    @Test
    fun versionIsBakedIn() {
        assertNotEquals("?", CoreInfo.version)
        assertTrue(Regex("""\d+\.\d+\.\d+""").matches(CoreInfo.version), CoreInfo.version)
    }
}
