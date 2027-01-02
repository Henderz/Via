package com.via.link

import android.app.Service
import android.content.Intent
import android.os.IBinder
import android.os.Parcel
import com.via.link.ipc.IViaLink
import com.via.link.ipc.Protocol

class ViaLinkService : Service() {
    private lateinit var gate: CallerGate
    private lateinit var llm: LlmService

    override fun onCreate() {
        gate = CallerGate(this)
        val settings = Settings(this)
        val usage = UsageLog(this)
        llm = LlmService(gate, LlmBackend(Network.get(this)), settings::llm) { uid ->
            packageManager.getPackagesForUid(uid)?.firstOrNull()?.let { usage.add(Protocol.SERVICE_LLM, it) }
        }
    }

    // Android doesn't say who is binding, so this can't check it. Every call to the binder does
    override fun onBind(intent: Intent): IBinder = Root(gate) { name -> if (name == Protocol.SERVICE_LLM) llm else null }

    override fun onDestroy() = llm.cancelAll()

    internal class Root(private val gate: CallerGate, private val services: (String) -> IBinder?) : IViaLink.Stub() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            gate.enforce()
            return super.onTransact(code, data, reply, flags)
        }

        override fun getVersion() = Protocol.VERSION
        override fun getService(name: String, clientVersion: Int): IBinder? = services(name)
    }
}
