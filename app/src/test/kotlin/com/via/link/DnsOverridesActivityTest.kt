package com.via.link

import android.app.AlertDialog
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ListView
import android.widget.Switch
import android.widget.TextView
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.shadows.ShadowAlertDialog
import org.robolectric.shadows.ShadowLooper
import java.net.InetAddress

@RunWith(RobolectricTestRunner::class)
class DnsOverridesActivityTest {
    private val network = Network.get(RuntimeEnvironment.getApplication())
    private lateinit var activity: DnsOverridesActivity
    private val saved get() = DnsOverrides(activity).entries()
    private val dialog get() = ShadowAlertDialog.getLatestAlertDialog()

    @Before fun open() {
        network.setOverrides(emptyList())
        activity = Robolectric.setupActivity(DnsOverridesActivity::class.java)
    }

    @After fun reset() = network.setOverrides(emptyList())

    private fun row(position: Int): View {
        val list = activity.findViewById<ListView>(R.id.entries)
        return list.adapter.getView(position, null, FrameLayout(activity))
    }

    private fun enter(domain: String, ip: String) {
        dialog.findViewById<EditText>(R.id.edit_domain).setText(domain)
        dialog.findViewById<EditText>(R.id.edit_ip).setText(ip)
        press(AlertDialog.BUTTON_POSITIVE)
    }

    private fun press(button: Int) {
        dialog.getButton(button).performClick()
        ShadowLooper.idleMainLooper()
    }

    private fun add(domain: String, ip: String) {
        activity.findViewById<Button>(R.id.add).performClick()
        enter(domain, ip)
    }

    private fun override(host: String) = network.dns.resolve(host).addresses.single().hostAddress

    @Test fun `starts empty`() {
        assertTrue(saved.isEmpty())
        assertEquals(View.VISIBLE, activity.findViewById<View>(R.id.empty).visibility)
        // the theme's insets once replaced the padding
        assertTrue((activity.findViewById<View>(R.id.add).parent as View).paddingLeft > 0)
    }

    @Test fun `add, edit, turn off and delete apply at once`() {
        add("LLM.example.com", "192.0.2.1")
        add("*.example.com", "2001:db8::1")
        assertEquals(setOf("llm.example.com", "*.example.com"), saved.map { it.domain }.toSet())
        assertEquals("192.0.2.1", override("llm.example.com"))

        val position = saved.indexOfFirst { it.domain == "llm.example.com" }
        assertEquals("192.0.2.1", row(position).findViewById<TextView>(R.id.ip).text.toString())
        row(position).findViewById<View>(R.id.entry).performClick()
        enter("llm.example.com", "192.0.2.2")
        assertEquals("192.0.2.2", override("llm.example.com"))

        row(position).findViewById<Switch>(R.id.enabled).performClick()
        assertFalse(saved[position].enabled)
        assertEquals(InetAddress.getByName("2001:db8::1").hostAddress, override("llm.example.com"))
        row(position).findViewById<Switch>(R.id.enabled).performClick()
        assertEquals("192.0.2.2", override("llm.example.com"))

        row(position).findViewById<View>(R.id.entry).performClick()
        press(AlertDialog.BUTTON_NEUTRAL)
        assertEquals(listOf("*.example.com"), saved.map { it.domain })
        assertEquals(InetAddress.getByName("2001:db8::1").hostAddress, override("llm.example.com"))
    }

    @Test fun `editing keeps an entry turned off`() {
        add("llm.example.com", "192.0.2.1")
        row(0).findViewById<Switch>(R.id.enabled).performClick()
        row(0).findViewById<View>(R.id.entry).performClick()
        enter("other.example.com", "192.0.2.1")
        assertEquals(listOf(DnsOverride("other.example.com", "192.0.2.1", false)), saved)
    }

    @Test fun `mistakes are explained and nothing is saved`() {
        add("https://llm.example.com", "192.0.2")
        assertTrue(dialog.isShowing)
        assertNotNull(dialog.findViewById<EditText>(R.id.edit_domain).error)
        assertNotNull(dialog.findViewById<EditText>(R.id.edit_ip).error)
        assertTrue(saved.isEmpty())
        enter("llm.example.com", "192.0.2.1")
        assertFalse(dialog.isShowing)

        add("Llm.Example.Com.", "192.0.2.9")
        assertEquals("This domain is already in the list", dialog.findViewById<EditText>(R.id.edit_domain).error.toString())
        assertEquals("192.0.2.1", saved.single().address)
    }
}
