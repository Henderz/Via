package com.via.link

import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.widget.EditText
import android.widget.TextView
import java.io.IOException
import kotlin.concurrent.thread

/** Shows in a service's settings which IP address its server's name leads to, and where that comes from. */
internal class ResolvedAddress(private val address: EditText, private val output: TextView, private val network: Network) {
    private val handler = Handler(Looper.getMainLooper())
    private val lookUp = Runnable(::refresh)
    private var latest = 0

    init {
        address.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                latest++
                output.text = ""
                handler.removeCallbacks(lookUp)
                handler.postDelayed(lookUp, 1000) // not for every letter
            }
        })
    }

    fun refresh() {
        handler.removeCallbacks(lookUp)
        val number = ++latest
        val host = ServerAddress.parse(address.text.toString())?.host
        if (host == null) {
            output.text = ""
            return
        }
        output.setText(R.string.resolving)
        thread {
            val result = try {
                network.dns.resolve(host)
            } catch (_: IOException) {
                null
            }
            handler.post {
                if (number != latest) return@post
                val addresses = result?.addresses?.joinToString(", ") { it.hostAddress.orEmpty() }
                output.text = when {
                    result == null -> output.context.getString(R.string.resolved_failed)
                    result.isOverride -> output.context.getString(R.string.resolved_override, addresses)
                    DnsRules.parseAddress(host) != null -> output.context.getString(R.string.resolved_not_needed, addresses)
                    else -> output.context.getString(R.string.resolved_system, addresses)
                }
            }
        }
    }

    fun stop() {
        latest++
        handler.removeCallbacks(lookUp)
    }
}
