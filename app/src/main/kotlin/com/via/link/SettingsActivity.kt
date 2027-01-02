package com.via.link

import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.text.format.DateUtils
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import com.via.link.client.Reason
import com.via.link.ipc.Protocol
import com.via.link.ipc.Signers
import java.security.MessageDigest
import kotlin.concurrent.thread

class SettingsActivity : Activity() {
    private lateinit var settings: Settings
    private lateinit var usage: UsageLog
    private lateinit var address: EditText
    private lateinit var model: EditText
    private lateinit var timeouts: Map<Timeout, Spinner>
    private lateinit var thinking: Spinner
    private lateinit var testButton: Button
    private lateinit var testResult: TextView
    private lateinit var resolved: ResolvedAddress
    private var runningTest: Cancellation? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.settings)
        settings = Settings(this)
        usage = UsageLog(this)

        address = findViewById(R.id.address)
        model = findViewById(R.id.model)
        testButton = findViewById(R.id.test)
        testResult = findViewById(R.id.test_result)
        timeouts = mapOf(
            Timeout.STATUS to findViewById(R.id.timeout_status),
            Timeout.CONNECT to findViewById(R.id.timeout_connect),
            Timeout.REPLY to findViewById(R.id.timeout_reply),
        )
        address.setText(settings.address)
        model.setText(settings.model)
        thinking = findViewById(R.id.thinking)
        show(thinking, listOf(getString(R.string.recommended, getString(R.string.thinking_off)), getString(R.string.thinking_server)))
        thinking.setSelection(settings.thinking.ordinal)
        timeouts.forEach { (timeout, spinner) ->
            show(spinner, timeout.choices.map { label(it, it == timeout.recommended) })
            spinner.setSelection(timeout.choices.indexOf(settings.seconds(timeout)).coerceAtLeast(0))
        }

        resolved = ResolvedAddress(address, findViewById(R.id.resolved), Network.get(this))
        findViewById<Button>(R.id.dns_overrides).setOnClickListener {
            startActivity(Intent(this, DnsOverridesActivity::class.java))
        }
        findViewById<Button>(R.id.save).setOnClickListener { if (isValid()) save() }
        testButton.setOnClickListener { if (runningTest != null) stopTest() else if (isValid()) startTest() }
        findViewById<Button>(R.id.clear_usage).setOnClickListener {
            usage.clear()
            showUsage()
        }
        findViewById<TextView>(R.id.fingerprint).text = fingerprint()
    }

    override fun onResume() {
        super.onResume()
        showUsage()
        resolved.refresh() // the overrides or the network may have changed
    }

    override fun onDestroy() {
        stopTest()
        resolved.stop()
        super.onDestroy()
    }

    private fun show(spinner: Spinner, choices: List<String>) {
        spinner.adapter = ArrayAdapter(this, R.layout.choice, choices).apply { setDropDownViewResource(R.layout.choice_in_list) }
    }

    private fun chosenThinking() = Thinking.entries[thinking.selectedItemPosition]

    private fun label(seconds: Int, recommended: Boolean): String {
        val time = if (seconds < 120) resources.getQuantityString(R.plurals.seconds, seconds, seconds)
        else resources.getQuantityString(R.plurals.minutes, seconds / 60, seconds / 60)
        return if (recommended) getString(R.string.recommended, time) else time
    }

    private fun chosen(timeout: Timeout) = timeout.choices[timeouts.getValue(timeout).selectedItemPosition]

    private fun isValid(): Boolean {
        address.error = if (ServerAddress.parse(address.text.toString()) == null) getString(R.string.address_invalid) else null
        model.error = if (model.text.isBlank()) getString(R.string.model_missing) else null
        return address.error == null && model.error == null
    }

    private fun save() {
        settings.save(address.text.toString(), model.text.toString(), Timeout.entries.associateWith(::chosen), chosenThinking())
        Toast.makeText(this, R.string.saved, Toast.LENGTH_SHORT).show()
    }

    /** Uses what is on the screen, also if it isn't saved yet. */
    private fun startTest() {
        val config = Settings.config(address.text.toString(), model.text.toString(), chosenThinking(), ::chosen) ?: return
        val cancellation = Cancellation()
        runningTest = cancellation
        resolved.refresh()
        testButton.setText(R.string.test_stop)
        testResult.setText(R.string.test_running)
        thread {
            val text = try {
                ConnectionTest(LlmBackend(Network.get(this))).run(config, cancellation).joinToString("\n") { describe(it) }
            } catch (_: CancelledException) {
                return@thread
            }
            runOnUiThread {
                if (runningTest !== cancellation) return@runOnUiThread
                runningTest = null
                testButton.setText(R.string.test_start)
                testResult.text = text
            }
        }
    }

    private fun stopTest() {
        val cancellation = runningTest ?: return
        runningTest = null
        testButton.setText(R.string.test_start)
        testResult.setText(R.string.test_stopped)
        thread { cancellation.cancel() } // closes a connection, which isn't allowed on the main thread
    }

    private fun describe(result: ConnectionTest.Result): String {
        val step = getString(when (result.step) {
            ConnectionTest.Step.ADDRESS -> R.string.step_address
            ConnectionTest.Step.CERTIFICATE -> R.string.step_certificate
            ConnectionTest.Step.HEALTH -> R.string.step_health
            ConnectionTest.Step.CHAT -> R.string.step_chat
        })
        return when (result.outcome) {
            ConnectionTest.Outcome.PASSED -> getString(R.string.step_passed, step)
            ConnectionTest.Outcome.NOT_RUN -> getString(R.string.step_not_run, step)
            ConnectionTest.Outcome.FAILED -> getString(R.string.step_failed, step, explanation(result))
        }
    }

    private fun explanation(result: ConnectionTest.Result): String {
        val text = getString(explain(result))
        if (result.reason != Reason.SERVER_ERROR || result.httpCode == null) return text
        val withCode = getString(R.string.with_http_code, text, result.httpCode)
        val mayBeThinking = result.step == ConnectionTest.Step.CHAT && result.httpCode in listOf(400, 500)
        return if (mayBeThinking) withCode + "\n" + getString(R.string.thinking_hint) else withCode
    }

    private fun explain(result: ConnectionTest.Result): Int = when (result.certificate) {
        CertificateProblem.NOT_TRUSTED -> R.string.certificate_not_trusted
        CertificateProblem.EXPIRED -> R.string.certificate_expired
        CertificateProblem.WRONG_NAME -> R.string.certificate_wrong_name
        CertificateProblem.NO_HTTPS -> R.string.certificate_no_https
        null -> when (result.reason) {
            Reason.DNS -> R.string.reason_dns
            Reason.UNREACHABLE -> R.string.reason_unreachable
            Reason.TIMEOUT -> R.string.reason_timeout
            Reason.CONNECTION_LOST -> R.string.reason_connection_lost
            Reason.REDIRECTED -> R.string.reason_redirected
            Reason.MODEL_LOADING -> R.string.reason_loading
            Reason.CONVERSATION_TOO_LONG -> R.string.reason_too_long
            Reason.BUSY -> R.string.reason_busy
            Reason.NO_ANSWER -> R.string.reason_no_answer
            else -> R.string.reason_server_error
        }
    }

    private fun showUsage() {
        val entries = usage.entries()
        findViewById<TextView>(R.id.usage).text = if (entries.isEmpty()) getString(R.string.usage_empty)
        else entries.joinToString("\n") {
            val time = DateUtils.formatDateTime(this, it.time,
                DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_ALL)
            getString(R.string.usage_entry, time, appName(it.packageName), it.service)
        }
    }

    private fun appName(packageName: String): String = try {
        packageManager.getApplicationLabel(packageManager.getApplicationInfo(packageName, 0)).toString()
    } catch (_: PackageManager.NameNotFoundException) {
        packageName // uninstalled, or not visible to Via Link at the moment
    }

    /** Not a secret. Lets the owner compare the key with the one in the build logs. */
    private fun fingerprint() = Signers.of(packageManager, Protocol.PACKAGE).joinToString("\n") { signer ->
        MessageDigest.getInstance("SHA-256").digest(signer.toByteArray()).joinToString("") { "%02x".format(it) }
    }
}
