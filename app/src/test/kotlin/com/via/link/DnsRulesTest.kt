package com.via.link

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.net.InetAddress

@RunWith(RobolectricTestRunner::class)
class DnsRulesTest {
    private fun entry(domain: String, enabled: Boolean = true) = DnsOverride(domain, "192.0.2.1", enabled)

    private val entries = listOf(
        entry("*.example.com"), entry("llm.example.com"), entry("*.home.example.com"), entry("off.example.org", false),
        entry("*.example.org"), entry("a.example.net", false),
    )

    private fun find(host: String) = DnsRules.find(entries, host)?.domain

    @Test fun `exact name comes first, then the longest wildcard`() {
        assertEquals("llm.example.com", find("llm.example.com"))
        assertEquals("*.example.com", find("other.example.com"))
        assertEquals("*.home.example.com", find("llm.home.example.com"))
        assertEquals("*.home.example.com", DnsRules.find(entries.reversed(), "llm.home.example.com")?.domain)
        assertEquals("*.example.com", find("a.b.example.com"))
    }

    @Test fun `upper and lower case are the same`() = assertEquals("llm.example.com", find("LLM.Example.COM"))

    @Test fun `dot at the end doesn't matter`() = assertEquals("llm.example.com", find("llm.example.com."))

    @Test fun `wildcard doesn't stand for the name itself or similar names`() {
        assertNull(find("example.com"))
        assertNull(find("notexample.com"))
        assertNull(find("llm.example.com.test"))
        assertNull(find(".example.com"))
    }

    @Test fun `entries that are off don't count`() {
        assertEquals("*.example.org", find("off.example.org"))
        assertNull(find("a.example.net"))
        assertNull(DnsRules.find(emptyList(), "llm.example.com"))
    }

    @Test fun `domains are normalized`() {
        assertEquals("llm.example.com", DnsRules.normalizeDomain(" LLM.Example.com. "))
        assertEquals("*.example.com", DnsRules.normalizeDomain("*.EXAMPLE.com"))
        assertEquals("*.test", DnsRules.normalizeDomain("*.test"))
        assertEquals("localname", DnsRules.normalizeDomain("localname"))
        assertEquals("xn--bcher-kva.example", DnsRules.normalizeDomain("b\u00fccher.example"))
    }

    @Test fun `invalid domains are refused`() {
        for (input in listOf("", " ", "*", "*.", "*example.com", "a.*.example.com", "*.*.example.com", "a..example.com",
            ".example.com", "https://example.com", "example.com/v1", "example.com:443", "-a.example.com", "a b.example.com",
            "192.0.2.1", "*.0.2.1", "2001:db8::1", "a".repeat(64) + ".example.com", "a.".repeat(127) + "com")) {
            assertNull(input, DnsRules.normalizeDomain(input))
        }
    }

    @Test fun `only complete IP addresses are accepted`() {
        assertEquals("192.0.2.1", DnsRules.parseAddress(" 192.0.2.1 ")?.hostAddress)
        assertEquals(InetAddress.getByName("2001:db8::1"), DnsRules.parseAddress("2001:DB8:0::1"))
        for (input in listOf("", "192.0.2", "192.0.2.256", "192.0.2.1.5", "192.0.2.1.", "192.0.2.01", "1", "example.com", "localhost", "192.0.2.1:80",
            "192.0.2.1/24", "2001:db8::g", "0.0.0.0", "::", "255.255.255.255", "224.0.0.1", "ff02::1")) {
            assertNull(input, DnsRules.parseAddress(input))
        }
    }

    @Test fun `list survives saving`() = assertEquals(entries, DnsRules.decode(DnsRules.encode(entries)))
}
