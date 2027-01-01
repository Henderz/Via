package com.via.link

import android.annotation.SuppressLint
import android.content.Context

/** Which app used which service, and when. Nothing else may ever be added here, see CLAUDE.md. */
internal class UsageLog(context: Context) {
    class Entry(val time: Long, val service: String, val packageName: String)

    private val prefs = context.getSharedPreferences("usage", Context.MODE_PRIVATE)

    fun add(service: String, packageName: String, time: Long = System.currentTimeMillis()) = synchronized(LOCK) {
        save(listOf(Entry(time, service, packageName)) + entries())
    }

    /** Newest first. */
    fun entries(): List<Entry> = synchronized(LOCK) {
        prefs.getString("entries", null).orEmpty().lines().mapNotNull { line ->
            val (time, service, app) = line.split(' ').takeIf { it.size == 3 } ?: return@mapNotNull null
            Entry(time.toLongOrNull() ?: return@mapNotNull null, service, app)
        }
    }

    fun clear() = synchronized(LOCK) { save(emptyList()) }

    @SuppressLint("ApplySharedPref") // so that nothing is lost if Android stops the app right afterwards
    private fun save(entries: List<Entry>) {
        val text = entries.take(MAX_ENTRIES).joinToString("\n") { "${it.time} ${it.service} ${it.packageName}" }
        prefs.edit().putString("entries", text).commit()
    }

    private companion object {
        val LOCK = Any()
        const val MAX_ENTRIES = 200
    }
}
