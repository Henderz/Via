package com.via.link

import java.net.URI
import java.net.URISyntaxException
import java.net.URL

/** The server's address from the settings, with or without /v1 at the end. */
internal class ServerAddress private constructor(val host: String, private val base: String) {
    val health get() = URL("$base/health")
    val chat get() = URL("$base/v1/chat/completions")

    companion object {
        /** Returns null if it isn't a plain HTTPS address. */
        fun parse(input: String): ServerAddress? {
            val text = input.trim().let { if ("://" in it) it else "https://$it" }
            val uri = try {
                URI(text)
            } catch (_: URISyntaxException) {
                return null
            }
            if (!uri.scheme.equals("https", ignoreCase = true)) return null
            if (uri.host.isNullOrEmpty() || uri.port == 0 || uri.port > 65535) return null
            if (uri.rawUserInfo != null || uri.rawQuery != null || uri.rawFragment != null) return null
            val path = uri.rawPath.trimEnd('/').removeSuffix("/v1").trimEnd('/')
            val port = if (uri.port == -1) "" else ":${uri.port}"
            return ServerAddress(uri.host.removeSurrounding("[", "]"), "https://${uri.host}$port$path")
        }
    }
}
