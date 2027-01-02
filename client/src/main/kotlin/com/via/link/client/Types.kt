package com.via.link.client

enum class Role(val wire: String) { SYSTEM("system"), USER("user"), ASSISTANT("assistant") }

/** [toString] leaves out the text, so that it can't end up in a log by accident. */
data class ChatMessage(val role: Role, val text: String) {
    override fun toString() = "ChatMessage(role=$role, ${text.length} characters)"
}

/** Anything left out uses the server's default. */
data class ChatOptions(
    /** 1 to 32768 */
    val maxTokens: Int? = null,
    /** 0 to 2 */
    val temperature: Double? = null,
    /** above 0, up to 1 */
    val topP: Double? = null,
    /**
     * How long the full reply may take, 1 to 600 seconds. Overrides the limit in Via Link's settings for this call.
     * Starts once Via Link is connected to the server, and ends with [Reason.TIMEOUT].
     */
    val replyTimeoutSeconds: Int? = null,
    /**
     * A JSON object with any other parameters for the server, such as `{"reasoning_effort":"low","top_k":20}`.
     * They are passed on as they are, and come before the options above and Via Link's defaults.
     *
     * Via Link turns thinking off, unless this has `reasoning_effort` or `enable_thinking` (in `chat_template_kwargs`).
     * Then only what is given here is sent about it. The model's thoughts are never part of the reply either way.
     *
     * `model`, `messages` and `stream` are refused with [Reason.INVALID_REQUEST], because Via Link sets them.
     */
    val extraJson: String? = null,
) {
    /** Leaves out the content of [extraJson], because it can contain private text. */
    override fun toString() = "ChatOptions(maxTokens=$maxTokens, temperature=$temperature, topP=$topP, " +
        "replyTimeoutSeconds=$replyTimeoutSeconds, extraJson=${extraJson?.length} characters)"
}

enum class Availability { READY_TO_CONNECT, NOT_INSTALLED, WRONG_SIGNATURE, UNSUPPORTED_ANDROID }

sealed interface LlmStatus {
    data object Ready : LlmStatus
    data object Loading : LlmStatus
    data class Unavailable(val reason: Reason) : LlmStatus
}

sealed interface ChatResult {
    /** [truncated] means that the model stopped early, because it reached maxTokens or the end of its context. */
    data class Reply(val text: String, val truncated: Boolean) : ChatResult {
        override fun toString() = "Reply(${text.length} characters, truncated=$truncated)"
    }
    data class Failed(val reason: Reason) : ChatResult
    data object Cancelled : ChatResult
}

interface ViaCall {
    /** Can be called at any time and from any thread. Does nothing if the call is already finished. */
    fun cancel()
}

interface LlmClient {
    /** A cancelled status check never calls [onResult]. */
    fun status(onResult: (LlmStatus) -> Unit): ViaCall

    /** Calls [onResult] exactly once. Messages are sent completely or not at all, they are never shortened. */
    fun chat(
        messages: List<ChatMessage>,
        options: ChatOptions = ChatOptions(),
        onResult: (ChatResult) -> Unit,
    ): ViaCall
}

/** Why something failed. Never contains the server's address, the model's name or any text from the server. */
enum class Reason(val code: Int) {
    /** A newer Via Link sent a reason that this library doesn't know. */
    UNKNOWN(0),

    // Reported by Via Link. Never change a number, they are part of the interface.
    /** The server isn't set up in Via Link yet. */
    NOT_CONFIGURED(1),
    /** The server's name could not be found. */
    DNS(2),
    /** The computer didn't answer. It may be off or on another network. */
    UNREACHABLE(3),
    /** The server's certificate isn't trusted, is expired or is for another name. */
    CERTIFICATE(4),
    /** The server accepted the request but didn't answer in time. */
    TIMEOUT(5),
    /** The connection broke after the request was sent. */
    CONNECTION_LOST(6),
    /** The server tried to send the request somewhere else, which Via Link never follows. */
    REDIRECTED(7),
    /** The model is still loading. Try again in a while. */
    MODEL_LOADING(8),
    /** The conversation is too long for the model. Nothing was shortened and there is no reply. */
    CONVERSATION_TOO_LONG(9),
    /** The request is over 2 MB, or the reply over 4 MB. */
    TOO_LARGE(10),
    /** Too many calls at the same time. */
    BUSY(11),
    /** No messages, or an option out of range. */
    INVALID_REQUEST(12),
    /** Any other error from the server. */
    SERVER_ERROR(13),
    /** The model only returned reasoning or nothing at all. */
    NO_ANSWER(14),

    // Found by this library, before anything is sent
    NOT_INSTALLED(100),
    WRONG_SIGNATURE(101),
    UNSUPPORTED_ANDROID(102),
    /** Android didn't start Via Link, for example because the phone wasn't unlocked since the last restart. */
    VIA_LINK_UNAVAILABLE(103),
    /** Via Link refused this app. */
    REFUSED(104),
    /** The installed Via Link doesn't have this service. */
    UNSUPPORTED_SERVICE(105),
    /** Via Link stopped or was updated during the call. */
    DISCONNECTED(106),
    /** [ViaLink.close] was called. */
    CLOSED(107);

    internal companion object {
        fun of(code: Int) = entries.find { it.code == code } ?: UNKNOWN
    }
}
