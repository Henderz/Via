package com.via.link

import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Test

/** Single steps, started with arguments by emulator-tests/run.sh. */
class ServerTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val arguments = InstrumentationRegistry.getArguments()
    private val address get() = arguments.getString("address")!!

    /** Such as "llm.invalid=10.0.2.2". */
    private val overrides get() = listOfNotNull(arguments.getString("override")?.split('=')?.let { (domain, ip) -> DnsOverride(domain, ip) })

    @Test fun configure() {
        Settings(context).save(address, "your-model-name", mapOf(Timeout.REPLY to 120))
        DnsOverrides(context).save(overrides)
        UsageLog(context).clear()
    }

    @Test fun connection() {
        val results = ConnectionTest(LlmBackend(Network(overrides))).run(Settings.config(address, "your-model-name", Thinking.OFF) { it.recommended }!!, Cancellation())
        val failed = results.find { it.outcome == ConnectionTest.Outcome.FAILED }
        assertEquals(arguments.getString("expected"), failed?.run { "$step-$reason-$certificate" } ?: "passed")
    }

    @Test fun usage() {
        val entries = UsageLog(context).entries()
        assertEquals(setOf("llm com.via.link.testclient"), entries.map { "${it.service} ${it.packageName}" }.toSet())
    }
}
