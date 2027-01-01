package com.via.link.testclient

import android.app.Activity
import android.os.Bundle
import android.widget.Button
import android.widget.TextView
import com.via.link.client.ChatMessage
import com.via.link.client.ChatOptions
import com.via.link.client.ChatResult
import com.via.link.client.Role
import com.via.link.client.ViaCall
import com.via.link.client.ViaLink

/** Also shows how to use the client library. Only sends something when a button is tapped. */
class MainActivity : Activity() {
    private lateinit var via: ViaLink
    private lateinit var output: TextView
    private var call: ViaCall? = null
    private var latest = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.main)
        via = ViaLink(this)
        output = findViewById(R.id.output)

        button(R.id.check_status) {
            start { show -> via.llm.status { show(it.toString()) } }
        }
        button(R.id.send_sample) { chat("What color is a ripe banana? Answer in one short sentence.", 256) }
        button(R.id.send_long) { chat("Write a story about a lighthouse, as long as you can.", 4096) }
        button(R.id.cancel) { call?.cancel() }
    }

    override fun onDestroy() {
        via.close()
        super.onDestroy()
    }

    private fun button(id: Int, onClick: () -> Unit) = findViewById<Button>(id).setOnClickListener { onClick() }

    private fun start(new: (show: (String) -> Unit) -> ViaCall) {
        call?.cancel()
        output.setText(R.string.waiting)
        val number = ++latest
        call = new { text -> if (number == latest) output.text = text } // ignores the result of an earlier call
    }

    private fun chat(text: String, maxTokens: Int) = start { show ->
        via.llm.chat(listOf(ChatMessage(Role.USER, text)), ChatOptions(maxTokens = maxTokens)) { result ->
            show(when (result) {
                is ChatResult.Reply ->
                    if (result.truncated) "${result.text}\n\n[truncated]" else result.text
                else -> result.toString()
            })
        }
    }
}
