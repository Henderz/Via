package com.via.link.ipc

/** Shared by Via Link and the client library. Apps use [com.via.link.client.ViaLink] instead. */
object Protocol {
    const val PACKAGE = "com.via.link"
    const val SERVICE_CLASS = "com.via.link.ViaLinkService"
    const val VERSION = 1

    const val SERVICE_LLM = "llm"
    const val LLM_VERSION = 1

    const val STATUS_READY = 0
    const val STATUS_LOADING = 1
    const val STATUS_UNAVAILABLE = 2

    /** Limits for the encoded text. Anything larger is refused, never shortened. */
    const val MAX_REQUEST_BYTES = 2 * 1024 * 1024
    const val MAX_REPLY_BYTES = 4 * 1024 * 1024
}
