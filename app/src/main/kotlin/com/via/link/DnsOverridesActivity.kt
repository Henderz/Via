package com.via.link

import android.app.Activity
import android.app.AlertDialog
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.ListView
import android.widget.Switch
import android.widget.TextView

/** The list of names and the IP addresses they lead to. Applies to every service, and every change applies at once. */
class DnsOverridesActivity : Activity() {
    private lateinit var store: DnsOverrides
    private var entries = emptyList<DnsOverride>()

    private val adapter = object : BaseAdapter() {
        override fun getCount() = entries.size
        override fun getItem(position: Int) = entries[position]
        override fun getItemId(position: Int) = position.toLong()

        override fun getView(position: Int, old: View?, parent: ViewGroup): View {
            val entry = entries[position]
            val view = old ?: layoutInflater.inflate(R.layout.dns_override, parent, false)
            view.findViewById<TextView>(R.id.domain).text = entry.domain
            view.findViewById<TextView>(R.id.ip).text = entry.address
            view.findViewById<View>(R.id.entry).setOnClickListener { edit(entry) }
            view.findViewById<Switch>(R.id.enabled).apply {
                setOnCheckedChangeListener(null) // the view may have belonged to another entry
                isChecked = entry.enabled
                contentDescription = getString(R.string.dns_use, entry.domain)
                setOnCheckedChangeListener { _, checked -> replace(entry, entry.copy(enabled = checked)) }
            }
            return view
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.dns_overrides)
        actionBar?.setDisplayHomeAsUpEnabled(true)
        store = DnsOverrides(this)
        entries = store.entries()
        findViewById<ListView>(R.id.entries).apply {
            adapter = this@DnsOverridesActivity.adapter
            emptyView = this@DnsOverridesActivity.findViewById(R.id.empty)
        }
        findViewById<Button>(R.id.add).setOnClickListener { edit(null) }
    }

    override fun onNavigateUp(): Boolean {
        finish()
        return true
    }

    /** Removes [old] if [new] is null, and adds [new] if [old] is null. */
    private fun replace(old: DnsOverride?, new: DnsOverride?) {
        store.save(entries - setOfNotNull(old) + listOfNotNull(new))
        entries = store.entries()
        Network.get(this).setOverrides(entries)
        adapter.notifyDataSetChanged()
    }

    private fun edit(old: DnsOverride?) {
        val view = layoutInflater.inflate(R.layout.dns_override_edit, null)
        val domain = view.findViewById<EditText>(R.id.edit_domain)
        val ip = view.findViewById<EditText>(R.id.edit_ip)
        domain.setText(old?.domain)
        ip.setText(old?.address)
        val dialog = AlertDialog.Builder(this)
            .setTitle(if (old == null) R.string.dns_add else R.string.dns_edit)
            .setView(view)
            .setPositiveButton(R.string.save, null)
            .setNegativeButton(android.R.string.cancel, null)
            .apply { if (old != null) setNeutralButton(R.string.dns_delete) { _, _ -> replace(old, null) } }
            .show()
        // set afterwards, so that the dialog stays open if something is wrong
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val name = DnsRules.normalizeDomain(domain.text.toString())
            val address = DnsRules.parseAddress(ip.text.toString())?.hostAddress
            domain.error = when {
                name == null -> getString(R.string.dns_domain_invalid)
                entries.any { it != old && it.domain == name } -> getString(R.string.dns_domain_duplicate)
                else -> null
            }
            ip.error = if (address == null) getString(R.string.dns_ip_invalid) else null
            if (name == null || address == null || domain.error != null) return@setOnClickListener
            replace(old, DnsOverride(name, address, old?.enabled ?: true))
            dialog.dismiss()
        }
    }
}
