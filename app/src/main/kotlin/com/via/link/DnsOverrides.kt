package com.via.link

import android.annotation.SuppressLint
import android.content.Context
import android.net.InetAddresses
import org.json.JSONArray
import org.json.JSONObject
import java.net.IDN
import java.net.InetAddress

/** [domain] is a full name, or `*.` and a name, which stands for everything below that name but not for the name itself. */
internal data class DnsOverride(val domain: String, val address: String, val enabled: Boolean = true) {
    val isWildcard get() = domain.startsWith("*.")

    fun matches(host: String) = if (isWildcard) host.endsWith(domain.drop(1)) && host.length >= domain.length else host == domain
}

/** The rules, without any storage or network. */
internal object DnsRules {
    private val LABEL = Regex("[a-z0-9_]([a-z0-9_-]{0,61}[a-z0-9_])?")
    private val IPV4 = Regex("""((25[0-5]|2[0-4]\d|1\d\d|[1-9]?\d)(\.(?!$)|$)){4}""")
    private val IPV6 = Regex("[0-9A-Fa-f.]*:[0-9A-Fa-f:.]*") // only roughly, Android checks the rest

    /** The entry that decides about [host], or null if the system should be asked. */
    fun find(entries: List<DnsOverride>, host: String): DnsOverride? {
        val name = host.lowercase().removeSuffix(".")
        val matching = entries.filter { it.enabled && it.matches(name) }
        return matching.find { !it.isWildcard } ?: matching.maxByOrNull { it.domain.length }
    }

    /** Lower case, without a dot at the end. Null if it isn't a valid name or wildcard. */
    fun normalizeDomain(input: String): String? {
        val text = input.trim().removeSuffix(".")
        val prefix = if (text.startsWith("*.")) "*." else ""
        val name = try {
            IDN.toASCII(text.removePrefix(prefix)).lowercase()
        } catch (_: IllegalArgumentException) {
            return null
        }
        val labels = name.split('.')
        if (name.length > 253 || !labels.all(LABEL::matches)) return null
        if (labels.last().all(Char::isDigit)) return null // an IP address, which is never looked up
        return prefix + name
    }

    /** Only takes complete IPv4 and IPv6 addresses, and never looks anything up. */
    fun parseAddress(input: String): InetAddress? {
        val text = input.trim()
        if (!IPV4.matches(text) && !IPV6.matches(text)) return null
        return try {
            InetAddresses.parseNumericAddress(text).takeUnless {
                it.isAnyLocalAddress || it.isMulticastAddress || it.hostAddress == "255.255.255.255"
            }
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    fun encode(entries: List<DnsOverride>): String = JSONArray().apply {
        for (it in entries) put(JSONObject().put("domain", it.domain).put("address", it.address).put("enabled", it.enabled))
    }.toString()

    fun decode(text: String): List<DnsOverride> {
        val array = JSONArray(text)
        return (0 until array.length()).map { i ->
            array.getJSONObject(i).run { DnsOverride(getString("domain"), getString("address"), getBoolean("enabled")) }
        }
    }
}

/** The list that the owner edits in [DnsOverridesActivity]. Empty at first. Apps can never read or change it. */
internal class DnsOverrides(context: Context) {
    private val prefs = context.getSharedPreferences("dns_overrides", Context.MODE_PRIVATE)

    fun entries(): List<DnsOverride> = prefs.getString("entries", null)?.let(DnsRules::decode).orEmpty()

    @SuppressLint("ApplySharedPref") // so that nothing is lost if Android stops the app right afterwards
    fun save(entries: List<DnsOverride>) {
        val sorted = entries.sortedBy { it.domain.removePrefix("*.") + if (it.isWildcard) " " else "" }
        prefs.edit().putString("entries", DnsRules.encode(sorted)).commit()
    }
}
