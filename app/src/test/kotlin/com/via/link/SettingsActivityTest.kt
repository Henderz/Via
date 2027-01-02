package com.via.link

import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.widget.Button
import android.widget.EditText
import android.widget.Spinner
import android.widget.TextView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
class SettingsActivityTest {
    private val activity = Robolectric.setupActivity(SettingsActivity::class.java)
    private fun edit(id: Int) = activity.findViewById<EditText>(id)
    private fun tap(id: Int) = activity.findViewById<Button>(id).performClick()

    @Test fun `recommended time limits are marked and selected`() {
        fun selected(id: Int) = activity.findViewById<Spinner>(id).selectedItem
        assertEquals("3 seconds (recommended)", selected(R.id.timeout_status))
        assertEquals("5 seconds (recommended)", selected(R.id.timeout_connect))
        assertEquals("2 minutes (recommended)", selected(R.id.timeout_reply))
    }

    private fun contrast(a: Int, b: Int): Double {
        val (light, dark) = listOf(a, b).map { Color.luminance(it) + 0.05 }.sortedDescending()
        return light / dark
    }

    private fun checkContrast() {
        val background = activity.getColor(R.color.background)
        assertEquals(background, (activity.window.decorView.background as ColorDrawable).color)
        val timeout = activity.findViewById<Spinner>(R.id.timeout_reply)
        timeout.setSelection(4)
        timeout.measure(0, 0)
        timeout.layout(0, 0, 500, 100)
        val chosen = timeout.selectedView as TextView
        val inList = timeout.adapter.getDropDownView(4, null, timeout) as TextView
        assertEquals("5 minutes", chosen.text.toString())
        assertEquals("5 minutes", inList.text.toString())
        val popup = (timeout.popupBackground as ColorDrawable).color
        val pairs = mapOf(
            "chosen value" to (chosen.currentTextColor to background),
            "value in the list" to (inList.currentTextColor to popup),
            "address" to (edit(R.id.address).currentTextColor to background),
            "example" to (edit(R.id.address).currentHintTextColor to background),
            "test result" to (activity.findViewById<TextView>(R.id.test_result).currentTextColor to background),
            "button" to (activity.findViewById<Button>(R.id.save).currentTextColor to activity.getColor(R.color.button)),
        )
        for ((name, colors) in pairs) assertTrue(name, contrast(colors.first, colors.second) >= 4.5)
    }

    @Test @Config(qualifiers = "notnight") fun `everything is readable in light mode`() = checkContrast()
    @Test @Config(qualifiers = "night") fun `everything is readable in dark mode`() = checkContrast()

    @Test fun `only saves a valid address`() {
        edit(R.id.address).setText("http://llm.example.com")
        edit(R.id.model).setText("your-model-name")
        tap(R.id.save)
        assertNotNull(edit(R.id.address).error)
        assertNull(Settings(activity).llm())
        edit(R.id.address).setText("https://llm.example.com/v1")
        tap(R.id.save)
        assertNull(edit(R.id.address).error)
        assertEquals("your-model-name", Settings(activity).llm()?.model)
    }

    @Test fun `shows the IP address and where it comes from`() {
        val network = Network.get(activity)
        fun shown(): String {
            val output = activity.findViewById<TextView>(R.id.resolved)
            repeat(100) {
                ShadowLooper.idleMainLooper(1500, TimeUnit.MILLISECONDS)
                if (output.text.contains("IP address:")) return output.text.toString()
                Thread.sleep(50)
            }
            return output.text.toString()
        }
        try {
            network.setOverrides(listOf(DnsOverride("*.example.com", "192.0.2.1")))
            edit(R.id.address).setText("https://llm.example.com/v1")
            assertEquals("IP address: 192.0.2.1 (from your DNS overrides)", shown())
            edit(R.id.address).setText("https://localhost")
            assertTrue(shown(), shown().endsWith("(from the system's DNS)"))
            edit(R.id.address).setText("https://192.0.2.7")
            assertEquals("IP address: 192.0.2.7 (no DNS needed)", shown())
        } finally {
            network.setOverrides(emptyList())
        }
    }

    @Test fun `thinking is saved`() {
        val choice = activity.findViewById<Spinner>(R.id.thinking)
        assertEquals("Off (recommended)", choice.selectedItem)
        edit(R.id.address).setText("https://llm.example.com")
        edit(R.id.model).setText("your-model-name")
        choice.setSelection(1)
        assertEquals("Leave it to the server", choice.selectedItem)
        tap(R.id.save)
        assertEquals(Thinking.SERVER, Settings(activity).thinking)
        val reopened = Robolectric.setupActivity(SettingsActivity::class.java)
        assertEquals(1, reopened.findViewById<Spinner>(R.id.thinking).selectedItemPosition)
    }

    @Test fun `shows and clears recent use`() {
        UsageLog(activity).add("llm", "com.example.app")
        val shown = Robolectric.setupActivity(SettingsActivity::class.java)
        assertTrue(shown.findViewById<TextView>(R.id.usage).text.endsWith("com.example.app · llm"))
        shown.findViewById<Button>(R.id.clear_usage).performClick()
        assertEquals("Nothing yet", shown.findViewById<TextView>(R.id.usage).text.toString())
    }
}
