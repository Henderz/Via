package com.via.link

import android.content.Context
import okhttp3.ConnectionPool
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Protocol
import java.net.InetAddress
import java.net.Proxy
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Looks at the owner's list first, and only asks the system if nothing matches.
 *
 * Being a data class matters: OkHttp only reuses a connection if it was made with an equal Dns. So no connection from
 * before an edit is ever reused, not even one that was busy while the list was changed.
 */
internal data class OverrideDns(private val entries: List<DnsOverride>, private val system: Dns) : Dns {
    class Result(val addresses: List<InetAddress>, val isOverride: Boolean)

    override fun lookup(hostname: String) = resolve(hostname).addresses

    fun resolve(host: String): Result {
        val entry = DnsRules.find(entries, host) ?: return Result(system.lookup(host), false)
        // only this address, and never the system's answer as a second choice
        val address = DnsRules.parseAddress(entry.address) ?: throw UnknownHostException()
        return Result(listOf(address), true)
    }
}

/** The only way to the network. Every service must use [client], so that the DNS overrides apply to all of them. */
internal class Network(
    entries: List<DnsOverride>,
    private val system: Dns = Dns.SYSTEM,
    configure: OkHttpClient.Builder.() -> Unit = {},
) {
    // Short, because the phone can change networks at any time
    private val pool = ConnectionPool(5, 30, TimeUnit.SECONDS)

    private val base = OkHttpClient.Builder()
        .connectionPool(pool)
        .followRedirects(false)
        .followSslRedirects(false)
        .protocols(listOf(Protocol.HTTP_1_1)) // cancelling then closes the connection, which every server notices
        .proxy(Proxy.NO_PROXY) // a proxy would look up the name itself and ignore the overrides
        .apply(configure)
        .build()

    @Volatile
    var dns = OverrideDns(entries, system)
        private set

    /** Shares its connections and threads with all others. Uses the overrides as they are right now. */
    val client: OkHttpClient get() = base.newBuilder().dns(dns).build()

    /** Applies to everything that starts from now on. */
    fun setOverrides(entries: List<DnsOverride>) {
        dns = OverrideDns(entries, system)
        thread { pool.evictAll() } // closes connections, which isn't allowed on the main thread
    }

    companion object {
        private var instance: Network? = null

        /** One for the whole app, so that an edit also reaches a service that is already running. */
        @Synchronized
        fun get(context: Context): Network =
            instance ?: Network(DnsOverrides(context.applicationContext).entries()).also { instance = it }
    }
}
