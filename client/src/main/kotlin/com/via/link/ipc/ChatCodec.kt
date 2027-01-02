package com.via.link.ipc

import com.via.link.client.ChatMessage
import com.via.link.client.ChatOptions
import com.via.link.client.Role
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** The text that goes through the pipes. */
object ChatCodec {
    class Request(val messages: List<ChatMessage>, val options: ChatOptions)
    class Reply(val text: String, val truncated: Boolean)

    /** Deliberately has no content in its message, so that none can end up in a log. */
    class InvalidException(reason: String) : Exception(reason)

    const val MAX_TOKENS_LIMIT = 32768
    const val MAX_TIMEOUT_SECONDS = 600

    /** Only the owner chooses the model. The other two would break how Via Link sends messages and reads replies. */
    private val RESERVED = setOf("model", "messages", "stream")

    fun encodeRequest(messages: List<ChatMessage>, options: ChatOptions): ByteArray {
        validate(messages, options)
        val list = JSONArray()
        for (message in messages) list.put(JSONObject().put("role", message.role.wire).put("text", message.text))
        val json = JSONObject().put("messages", list)
        options.maxTokens?.let { json.put("maxTokens", it) }
        options.temperature?.let { json.put("temperature", it) }
        options.topP?.let { json.put("topP", it) }
        options.replyTimeoutSeconds?.let { json.put("replyTimeoutSeconds", it) }
        options.extraJson?.let { json.put("extra", parseExtra(it)) }
        return json.toString().toByteArray()
    }

    /** Strict: refuses everything it doesn't know. Only what is in "extra" is passed on to the server, in the body. */
    fun decodeRequest(bytes: ByteArray): Request {
        try {
            val json = JSONObject(String(bytes, Charsets.UTF_8))
            onlyKeys(json, setOf("messages", "maxTokens", "temperature", "topP", "replyTimeoutSeconds", "extra"))
            val list = json.getJSONArray("messages")
            val messages = (0 until list.length()).map { i ->
                val item = list.getJSONObject(i)
                onlyKeys(item, setOf("role", "text"))
                val role = Role.entries.find { it.wire == item.get("role") } ?: throw InvalidException("unknown role")
                ChatMessage(role, item.get("text") as? String ?: throw InvalidException("text is not a string"))
            }
            val options = ChatOptions(
                maxTokens = integer(json, "maxTokens"),
                temperature = number(json, "temperature")?.toDouble(),
                topP = number(json, "topP")?.toDouble(),
                replyTimeoutSeconds = integer(json, "replyTimeoutSeconds"),
                extraJson = if (json.has("extra")) json.getJSONObject("extra").toString() else null,
            )
            validate(messages, options)
            return Request(messages, options)
        } catch (_: JSONException) {
            throw InvalidException("not valid JSON") // without the cause, its message can contain the text
        }
    }

    fun encodeReply(text: String, truncated: Boolean): ByteArray =
        JSONObject().put("text", text).put("truncated", truncated).toString().toByteArray()

    fun decodeReply(bytes: ByteArray): Reply {
        try {
            val json = JSONObject(String(bytes, Charsets.UTF_8))
            return Reply(json.getString("text"), json.getBoolean("truncated"))
        } catch (_: JSONException) {
            throw InvalidException("not valid JSON")
        }
    }

    /** What the app wants to pass on, checked. Never null if [text] isn't. */
    fun parseExtra(text: String): JSONObject {
        val extra = try {
            JSONObject(text)
        } catch (_: JSONException) {
            throw InvalidException("extraJson is not a JSON object")
        }
        if (extra.keys().asSequence().any { it in RESERVED }) throw InvalidException("extraJson has a reserved name")
        return extra
    }

    private fun validate(messages: List<ChatMessage>, options: ChatOptions) {
        fun require(ok: Boolean, what: String) { if (!ok) throw InvalidException(what) }
        require(messages.isNotEmpty(), "no messages")
        require(options.maxTokens == null || options.maxTokens in 1..MAX_TOKENS_LIMIT, "maxTokens out of range")
        require(options.temperature == null || options.temperature in 0.0..2.0, "temperature out of range")
        require(options.topP == null || (options.topP > 0.0 && options.topP <= 1.0), "topP out of range")
        require(options.replyTimeoutSeconds == null || options.replyTimeoutSeconds in 1..MAX_TIMEOUT_SECONDS, "replyTimeoutSeconds out of range")
        options.extraJson?.let(::parseExtra)
    }

    private fun number(json: JSONObject, key: String): Number? =
        if (!json.has(key)) null else json.get(key) as? Number ?: throw InvalidException("$key is not a number")

    private fun integer(json: JSONObject, key: String): Int? =
        number(json, key)?.let { it as? Int ?: throw InvalidException("$key is not an integer") }

    private fun onlyKeys(json: JSONObject, known: Set<String>) {
        if (json.keys().asSequence().any { it !in known }) throw InvalidException("unknown field")
    }
}
