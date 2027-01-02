package com.via.link

import android.annotation.SuppressLint
import android.content.Context

/** What can be chosen for one timeout. */
internal enum class Timeout(val choices: List<Int>, val recommended: Int) {
    STATUS(listOf(2, 3, 5), 3),
    CONNECT(listOf(3, 5, 10, 20), 5),
    REPLY(listOf(30, 60, 120, 180, 300, 600), 120),
}

internal class LlmConfig(
    val address: ServerAddress,
    val model: String,
    val statusTimeoutMs: Int,
    val connectTimeoutMs: Int,
    val replyTimeoutMs: Int,
)

/** Only the owner sets these, in [SettingsActivity]. Apps can never read or change them. */
internal class Settings(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    val address get() = prefs.getString("address", null).orEmpty()
    val model get() = prefs.getString("model", null).orEmpty()
    /** A value that can't be chosen anymore counts as the recommended one. */
    fun seconds(timeout: Timeout) =
        prefs.getInt(timeout.name, timeout.recommended).takeIf { it in timeout.choices } ?: timeout.recommended

    @SuppressLint("ApplySharedPref") // so that nothing is lost if Android stops the app right afterwards
    fun save(address: String, model: String, seconds: Map<Timeout, Int>) {
        val editor = prefs.edit().putString("address", address.trim()).putString("model", model.trim())
        seconds.forEach { (timeout, value) -> editor.putInt(timeout.name, value) }
        editor.commit()
    }

    /** Null if the server isn't set up. */
    fun llm() = config(address, model, ::seconds)

    companion object {
        fun config(address: String, model: String, seconds: (Timeout) -> Int): LlmConfig? {
            val parsed = ServerAddress.parse(address) ?: return null
            if (model.isBlank()) return null
            return LlmConfig(parsed, model.trim(), seconds(Timeout.STATUS) * 1000,
                seconds(Timeout.CONNECT) * 1000, seconds(Timeout.REPLY) * 1000)
        }
    }
}
