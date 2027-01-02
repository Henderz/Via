package com.via.link

import android.annotation.SuppressLint
import android.content.Context

/** What can be chosen for one timeout. */
internal enum class Timeout(val choices: List<Int>, val recommended: Int) {
    STATUS(listOf(2, 3, 5), 3),
    CONNECT(listOf(3, 5, 10, 20), 5),
    REPLY(listOf(30, 60, 120, 180, 300, 600), 120),
}

/** Depends on the model and how the server was started. Reasoning is never returned to an app, with either of them. */
internal enum class Thinking {
    /** Recommended. */
    OFF,

    /** Sends nothing about thinking, for models that refuse to turn it off. */
    SERVER,
}

internal class LlmConfig(
    val address: ServerAddress,
    val model: String,
    val statusTimeoutMs: Int,
    val connectTimeoutMs: Int,
    val replyTimeoutMs: Int,
    val thinking: Thinking = Thinking.OFF,
)

/** Only the owner sets these, in [SettingsActivity]. Apps can never read or change them. */
internal class Settings(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    val address get() = prefs.getString("address", null).orEmpty()
    val model get() = prefs.getString("model", null).orEmpty()
    /** A value that can't be chosen anymore counts as the recommended one. */
    fun seconds(timeout: Timeout) =
        prefs.getInt(timeout.name, timeout.recommended).takeIf { it in timeout.choices } ?: timeout.recommended

    val thinking get() = Thinking.entries.find { it.name == prefs.getString("thinking", null) } ?: Thinking.OFF

    @SuppressLint("ApplySharedPref") // so that nothing is lost if Android stops the app right afterwards
    fun save(address: String, model: String, seconds: Map<Timeout, Int>, thinking: Thinking = Thinking.OFF) {
        val editor = prefs.edit().putString("address", address.trim()).putString("model", model.trim())
            .putString("thinking", thinking.name)
        seconds.forEach { (timeout, value) -> editor.putInt(timeout.name, value) }
        editor.commit()
    }

    /** Null if the server isn't set up. */
    fun llm() = config(address, model, thinking, ::seconds)

    companion object {
        fun config(address: String, model: String, thinking: Thinking, seconds: (Timeout) -> Int): LlmConfig? {
            val parsed = ServerAddress.parse(address) ?: return null
            if (model.isBlank()) return null
            return LlmConfig(parsed, model.trim(), seconds(Timeout.STATUS) * 1000,
                seconds(Timeout.CONNECT) * 1000, seconds(Timeout.REPLY) * 1000, thinking)
        }
    }
}
