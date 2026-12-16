package com.example.sigenergyauto

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.util.TypedValue
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.example.sigenergyauto.data.EndpointPrefs
import com.example.sigenergyauto.data.SigenCloudRepository
import com.example.sigenergyauto.data.SigenRegion
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.launch

/**
 * Phone-only settings: car polling behaviour, phone theme, diagnostics and about info.
 * Kept off the main screen so the sign-in flow stays uncluttered.
 */
class SettingsActivity : AppCompatActivity() {

    private lateinit var prefs: EndpointPrefs
    private lateinit var repository: SigenCloudRepository

    private lateinit var copyButton: Button
    private lateinit var shareButton: Button
    private lateinit var reportOutput: TextView

    private val padPx by lazy { (20 * resources.displayMetrics.density).toInt() }
    private val halfPadPx by lazy { padPx / 2 }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = EndpointPrefs(this)
        repository = SigenCloudRepository(prefs)

        supportActionBar?.apply {
            title = "Settings"
            setDisplayHomeAsUpEnabled(true)
        }

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(padPx, halfPadPx, padPx, padPx)
        }
        container.addView(
            Button(this).apply {
                text = "← Back"
                setOnClickListener { finish() }
            }
        )

        // Car screen
        container.addView(sectionHeader("Car screen"))
        container.addView(label("Refresh frequency"))
        container.addView(refreshSpinner())
        container.addView(body("How often the car screen asks SigenCloud for a new reading while data is live."))

        container.addView(
            CheckBox(this).apply {
                text = "Poll less often while offline"
                isChecked = prefs.backOffWhenOffline
                setPadding(0, halfPadPx, 0, 0)
                setOnCheckedChangeListener { _, checked -> prefs.backOffWhenOffline = checked }
            }
        )
        container.addView(
            body("Backs off up to a minute between attempts when the station is offline or fetches fail, then returns to the normal rate.")
        )

        container.addView(label("Usable battery capacity"))
        val capacityInput = android.widget.EditText(this).apply {
            hint = "kWh, optional"
            inputType = android.text.InputType.TYPE_CLASS_NUMBER or
                android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL
            if (prefs.batteryCapacityKwh > 0.0) {
                setText(String.format(java.util.Locale.US, "%.1f", prefs.batteryCapacityKwh))
            }
        }
        container.addView(capacityInput)
        container.addView(body(
            "SigenCloud usually supplies this automatically. Enter the usable battery capacity only if the bracketed kWh value is missing."
        ))
        container.addView(Button(this).apply {
            text = "Save battery capacity"
            setOnClickListener {
                val capacity = capacityInput.text.toString().trim().replace(',', '.').toDoubleOrNull()
                if (capacity != null && capacity > 0.0) {
                    prefs.batteryCapacityKwh = capacity
                    android.widget.Toast.makeText(this@SettingsActivity, "Battery capacity saved", android.widget.Toast.LENGTH_SHORT).show()
                } else {
                    android.widget.Toast.makeText(this@SettingsActivity, "Enter a capacity in kWh", android.widget.Toast.LENGTH_SHORT).show()
                }
            }
        })

        // Appearance
        container.addView(sectionHeader("Phone appearance"))
        container.addView(label("Theme"))
        container.addView(themeSpinner())
        container.addView(body("Only affects this phone app. Android Auto decides its own colours."))

        // Diagnostics
        container.addView(sectionHeader("Diagnostics"))
        container.addView(
            body(
                "Copies connection status, the current reading and a redacted raw smart-load response. " +
                    "Passwords, tokens, station IDs and device serials are removed. Review it before sharing."
            )
        )

        val buttonRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, halfPadPx, 0, halfPadPx)
        }
        copyButton = Button(this).apply { text = "Copy diagnostic" }
        shareButton = Button(this).apply { text = "Share" }
        buttonRow.addView(copyButton, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        buttonRow.addView(shareButton, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        container.addView(buttonRow)

        reportOutput = TextView(this).apply {
            text = "No report collected yet."
            textSize = 11f
            typeface = Typeface.MONOSPACE
            setTextIsSelectable(true)
            setPadding(halfPadPx, halfPadPx, halfPadPx, halfPadPx)
        }
        container.addView(reportOutput)

        copyButton.setOnClickListener { copyDiagnostic() }
        shareButton.setOnClickListener { shareDiagnostic() }

        // About
        container.addView(sectionHeader("About"))
        container.addView(body(buildString {
            appendLine("Version ${versionLabel()}")
            appendLine("Region: ${SigenRegion.fromId(prefs.region).displayName}")
            appendLine(
                if (prefs.hasCredentials()) {
                    "Signed in as ${prefs.email}"
                } else {
                    "Not signed in"
                }
            )
            if (prefs.stationName.isNotBlank()) {
                append("Station: ${prefs.stationName}")
            }
        }.trimEnd()))

        container.addView(
            Button(this).apply {
                text = "Restore default settings"
                setOnClickListener { confirmRestoreDefaults() }
            }
        )

        setContentView(ScrollView(this).apply { addView(container) })
    }

    override fun onSupportNavigateUp(): Boolean {
        finish()
        return true
    }

    private fun refreshSpinner(): Spinner {
        val intervals = (listOf(10, 15, 30, 60) + prefs.refreshIntervalSec).distinct().sorted()
        val labels = intervals.map { "$it seconds" }
        val spinner = Spinner(this).apply {
            adapter = ArrayAdapter(
                this@SettingsActivity,
                android.R.layout.simple_spinner_dropdown_item,
                labels
            )
            setSelection(intervals.indexOf(prefs.refreshIntervalSec).coerceAtLeast(0))
        }

        var ready = false
        spinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (!ready) {
                    ready = true
                    return
                }
                prefs.refreshIntervalSec = intervals[position]
            }

            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }
        return spinner
    }

    private fun themeSpinner(): Spinner {
        val ids = listOf("system", "light", "dark")
        val labels = listOf("Follow system", "Light", "Dark")
        val spinner = Spinner(this).apply {
            adapter = ArrayAdapter(
                this@SettingsActivity,
                android.R.layout.simple_spinner_dropdown_item,
                labels
            )
            setSelection(ids.indexOf(prefs.themeMode).coerceAtLeast(0))
        }

        var ready = false
        spinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (!ready) {
                    ready = true
                    return
                }
                prefs.themeMode = ids[position]
                SigenergyApp.applyTheme(prefs)
            }

            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }
        return spinner
    }

    private fun copyDiagnostic() {
        collectReport { report ->
            val clipboard = getSystemService(ClipboardManager::class.java)
            clipboard?.setPrimaryClip(ClipData.newPlainText("Sigenergy diagnostic", report))
            Toast.makeText(this, "Diagnostic copied", Toast.LENGTH_SHORT).show()
        }
    }

    private fun shareDiagnostic() {
        collectReport { report ->
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_SUBJECT, "Sigenergy Auto diagnostic")
                putExtra(Intent.EXTRA_TEXT, report)
            }
            startActivity(Intent.createChooser(send, "Share diagnostic"))
        }
    }

    private fun collectReport(onReady: (String) -> Unit) {
        copyButton.isEnabled = false
        shareButton.isEnabled = false
        reportOutput.text = "Collecting diagnostic…"

        lifecycleScope.launch {
            val report = runCatching { repository.buildDiagnosticReport(versionLabel()) }
                .getOrElse { "Diagnostic failed: ${it.message}" }
            reportOutput.text = report
            copyButton.isEnabled = true
            shareButton.isEnabled = true
            onReady(report)
        }
    }

    private fun confirmRestoreDefaults() {
        MaterialAlertDialogBuilder(this)
            .setTitle("Restore default settings?")
            .setMessage("Resets polling, back-off and theme. Your SigenCloud login is kept.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Restore") { _, _ ->
                prefs.restoreDefaultSettings()
                SigenergyApp.applyTheme(prefs)
                Toast.makeText(this, "Settings restored", Toast.LENGTH_SHORT).show()
                recreate()
            }
            .show()
    }

    private fun versionLabel(): String {
        return runCatching {
            val info = packageManager.getPackageInfo(packageName, 0)
            val code = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                info.longVersionCode
            } else {
                @Suppress("DEPRECATION")
                info.versionCode.toLong()
            }
            "${info.versionName ?: "?"} ($code)"
        }.getOrDefault("unknown")
    }

    private fun sectionHeader(title: String): TextView {
        return TextView(this).apply {
            text = title.uppercase()
            textSize = 11f
            letterSpacing = 0.1f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(themeColor(com.google.android.material.R.attr.colorPrimary))
            setPadding(0, padPx + halfPadPx, 0, halfPadPx)
        }
    }

    private fun label(text: String): TextView {
        return TextView(this).apply {
            this.text = text
            textSize = 14f
            setPadding(0, halfPadPx, 0, halfPadPx / 2)
        }
    }

    private fun body(text: String): TextView {
        return TextView(this).apply {
            this.text = text
            textSize = 12f
            setTextColor(themeColor(android.R.attr.textColorSecondary))
            setPadding(0, halfPadPx, 0, halfPadPx)
        }
    }

    private fun themeColor(attr: Int): Int {
        val value = TypedValue()
        if (!theme.resolveAttribute(attr, value, true)) return ContextCompat.getColor(this, android.R.color.darker_gray)
        return if (value.resourceId != 0) ContextCompat.getColor(this, value.resourceId) else value.data
    }
}
