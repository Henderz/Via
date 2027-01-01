package com.via.link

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

    @Test fun `shows and clears recent use`() {
        UsageLog(activity).add("llm", "com.example.app")
        val shown = Robolectric.setupActivity(SettingsActivity::class.java)
        assertTrue(shown.findViewById<TextView>(R.id.usage).text.endsWith("com.example.app · llm"))
        shown.findViewById<Button>(R.id.clear_usage).performClick()
        assertEquals("Nothing yet", shown.findViewById<TextView>(R.id.usage).text.toString())
    }
}
