package com.via.link

import android.app.Application
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.Signature
import android.content.pm.SigningInfo
import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import com.via.link.ipc.ILlmService
import com.via.link.ipc.IViaLink
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowBinder

@RunWith(RobolectricTestRunner::class)
class CallerGateTest {
    private val context: Application = RuntimeEnvironment.getApplication()
    private val ours = Signature("0011")
    private val other = Signature("2233")
    private lateinit var gate: CallerGate
    private lateinit var llm: LlmService
    private lateinit var root: ViaLinkService.Root

    private fun install(name: String, uid: Int, vararg signers: Signature) {
        val signing = Shadow.newInstanceOf(SigningInfo::class.java)
        shadowOf(signing).setSignatures(signers)
        shadowOf(context.packageManager).installPackage(PackageInfo().apply {
            packageName = name
            signingInfo = signing
            applicationInfo = ApplicationInfo().also { it.packageName = name; it.uid = uid }
        })
    }

    private fun uid(uid: Int, vararg packages: String) = shadowOf(context.packageManager).setPackagesForUid(uid, *packages)

    @Before fun setUp() {
        install(context.packageName, 10001, ours)
        install("same", 10002, ours)
        install("different", 10003, other)
        install("extra", 10004, ours, other)
        uid(10002, "same")
        uid(10003, "different")
        uid(10004, "extra")
        uid(10005, "same", "different")
        gate = CallerGate(context)
        llm = LlmService(gate, LlmBackend(Network(emptyList())), { null }, {})
        root = ViaLinkService.Root(gate) { if (it == "llm") llm else null }
    }

    @After fun tearDown() = ShadowBinder.reset()

    @Test fun `only the same signature is allowed`() {
        assertTrue(gate.isAllowed(10002))
        assertFalse(gate.isAllowed(10003))
        assertFalse("additional signer", gate.isAllowed(10004))
        assertFalse("one of the apps that share the UID has another key", gate.isAllowed(10005))
        assertFalse("unknown UID", gate.isAllowed(19999))
    }

    private fun transact(binder: IBinder, code: Int) {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
            binder.transact(code, data, reply, 0)
            // the exception travels in the reply, like between real apps
            reply.setDataPosition(0)
            if (reply.dataSize() > 0) reply.readException()
        } finally {
            data.recycle()
            reply.recycle()
        }
    }

    @Test fun `every method of every service refuses a different signature`() {
        ShadowBinder.setCallingUid(10003)
        for (binder in listOf(root, llm)) {
            for (code in (Binder.FIRST_CALL_TRANSACTION..Binder.FIRST_CALL_TRANSACTION + 50) + IBinder.INTERFACE_TRANSACTION + IBinder.DUMP_TRANSACTION) {
                assertThrows("$code", SecurityException::class.java) { transact(binder, code) }
            }
        }
    }

    @Test fun `identity is checked again on every call`() {
        ShadowBinder.setCallingUid(10002)
        transact(root, IBinder.DUMP_TRANSACTION)
        ShadowBinder.setCallingUid(10003)
        assertThrows(SecurityException::class.java) { transact(root, IBinder.DUMP_TRANSACTION) }
    }

    /** Fails if a service is added without adding it to the test above. */
    @Test fun `llm is the only service`() {
        assertNotNull(root.getService("llm", 1))
        assertNull(root.getService("comfyui", 1))
        assertNull(root.getService("https://llm.example.com", 1))
        assertEquals(1, (root as IViaLink).version)
        assertEquals(1, (llm as ILlmService).version)
    }
}
