package com.via.link.ipc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** An installed app keeps using the interface it was built with, so nothing in api/v1 may ever change or disappear. */
class InterfaceCompatibilityTest {
    private val method = Regex("""[\w<>\[\] ]+\([^)]*\)\s*=\s*\d+;""")

    private fun methods(file: File) = method.findAll(file.readText().replace(Regex("""/\*.*?\*/""", RegexOption.DOT_MATCHES_ALL), ""))
        .map { it.value.trim().replace(Regex("\\s+"), " ") }.toList()

    @Test fun `every method of version 1 still exists unchanged`() {
        val saved = File("api/v1").listFiles()!!.sorted()
        assertEquals(3, saved.size)
        for (old in saved) {
            val now = methods(File("src/main/aidl/com/via/link/ipc", old.name))
            assertTrue(old.name, methods(old).isNotEmpty())
            assertEquals(old.name, emptyList<String>(), methods(old) - now.toSet())
            val numbers = now.map { it.substringAfterLast('=') }
            assertEquals("${old.name} uses a number twice", numbers.distinct(), numbers)
        }
    }
}
