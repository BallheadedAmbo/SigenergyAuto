package com.example.sigenergyauto

import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.example.sigenergyauto.data.EndpointPrefs
import com.example.sigenergyauto.data.GridFlowDirection
import com.example.sigenergyauto.data.SigenCloudRepository
import com.example.sigenergyauto.data.SigenRegion
import kotlinx.coroutines.launch
import java.util.Locale

class MainActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val prefs = EndpointPrefs(this)
        val repository = SigenCloudRepository(prefs)

        val pad = (16 * resources.displayMetrics.density).toInt()
        val halfPad = pad / 2
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }

        val header = TextView(this).apply {
            text = "Sigenergy Android Auto"
            textSize = 22f
            setPadding(0, 0, 0, halfPad)
        }

        val subtitle = TextView(this).apply {
            text = "Sign in with your SigenCloud account to view live Battery, Solar, House Load, Grid flow and Smart Loads on Android Auto."
            setPadding(0, 0, 0, pad)
        }

        val regionLabel = TextView(this).apply {
            text = "Region"
            setPadding(0, 0, 0, halfPad / 2)
        }

        val regions = SigenRegion.entries
        val regionSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(
                this@MainActivity,
                android.R.layout.simple_spinner_dropdown_item,
                regions.map { it.displayName }
            )
            setSelection(regions.indexOf(SigenRegion.fromId(prefs.region)).coerceAtLeast(0))
        }

        val emailInput = EditText(this).apply {
            hint = "SigenCloud Email"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
            setText(prefs.email)
        }

        val passwordInput = EditText(this).apply {
            hint = "Password"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setText(prefs.password)
        }

        val demoCheckBox = CheckBox(this).apply {
            text = "Demo mode (offline preview without login)"
            isChecked = prefs.useDemoMode
            setPadding(0, halfPad, 0, halfPad)
        }

        val statusOutput = TextView(this).apply {
            text = if (prefs.hasCredentials()) {
                "Status: Credentials saved (${prefs.email}). Tap Sign In & Test to verify."
            } else {
                "Status: Not signed in"
            }
            setPadding(0, pad, 0, pad)
        }

        val signInButton = Button(this).apply {
            text = "Sign In & Test Feed"
        }

        val signOutButton = Button(this).apply {
            text = "Sign Out / Clear Saved Login"
        }

        val settingsButton = Button(this).apply {
            text = "Settings"
            setOnClickListener { startActivity(Intent(this@MainActivity, SettingsActivity::class.java)) }
        }

        val autoHint = TextView(this).apply {
            text = "Android Auto sideload tip: Open Phone Settings -> Connected devices -> Android Auto -> tap Version 10 times to enable Developer Mode -> 3-dot menu -> Developer settings -> enable Unknown sources."
            textSize = 12f
            setPadding(0, pad, 0, 0)
        }

        fun fetchAndDisplay() {
            signInButton.isEnabled = false
            statusOutput.text = "Connecting to SigenCloud..."
            lifecycleScope.launch {
                runCatching { repository.fetchTelemetry() }
                    .onSuccess { data ->
                        val gridLabel = when (data.gridDirection) {
                            GridFlowDirection.EXPORTING -> "Exporting"
                            GridFlowDirection.IMPORTING -> "Importing"
                            GridFlowDirection.BALANCED -> "Balanced"
                        }
                        statusOutput.text = buildString {
                            if (data.stationName.isNotBlank()) {
                                appendLine("Station: ${data.stationName}")
                            }
                            appendLine("Status: ${data.statusLabel}")
                            val conditionText = buildString {
                                append(data.condition.name.lowercase(Locale.US))
                                data.conditionDetail?.takeIf { it.isNotBlank() }?.let { append(" ($it)") }
                            }
                            appendLine("Station health: $conditionText")
                            appendLine(
                                "Sample age: " + describeSampleAge(
                                    (System.currentTimeMillis() - (data.dataTimestampMs ?: data.fetchedAtMs))
                                        .coerceAtLeast(0L)
                                )
                            )
                            appendLine("Battery: ${data.batteryPercent}%")
                            appendLine(String.format(Locale.US, "Solar: %.2f kW", data.solarKw))
                            appendLine(String.format(Locale.US, "House Load: %.2f kW", data.houseLoadKw))
                            appendLine(String.format(Locale.US, "Grid: %.2f kW (%s)", data.gridKw, gridLabel))
                        }
                    }
                    .onFailure { err ->
                        statusOutput.text = "Error: ${err.message}"
                    }
                signInButton.isEnabled = true
            }
        }

        signInButton.setOnClickListener {
            val newEmail = emailInput.text.toString().trim()
            val newPassword = passwordInput.text.toString()
            val newRegion = regions[regionSpinner.selectedItemPosition].id
            val demoMode = demoCheckBox.isChecked

            if (!demoMode && (newEmail.isBlank() || newPassword.isBlank())) {
                statusOutput.text = "Error: Enter both your email and password (or enable Demo mode)."
                return@setOnClickListener
            }

            if (newEmail != prefs.email || newPassword != prefs.password || newRegion != prefs.region) {
                prefs.clearAuthCache()
            }

            prefs.email = newEmail
            prefs.password = newPassword
            prefs.region = newRegion
            prefs.useDemoMode = demoMode

            fetchAndDisplay()
        }

        signOutButton.setOnClickListener {
            prefs.clearAllCredentials()
            prefs.useDemoMode = false
            emailInput.setText("")
            passwordInput.setText("")
            demoCheckBox.isChecked = false
            statusOutput.text = "Status: Signed out and credentials cleared."
        }

        container.addView(header)
        container.addView(subtitle)
        container.addView(regionLabel)
        container.addView(regionSpinner)
        container.addView(emailInput)
        container.addView(passwordInput)
        container.addView(demoCheckBox)
        container.addView(signInButton)
        container.addView(signOutButton)
        container.addView(settingsButton)
        container.addView(statusOutput)
        container.addView(autoHint)

        setContentView(ScrollView(this).apply { addView(container) })
    }

    private fun describeSampleAge(ageMs: Long): String {
        val seconds = ageMs / 1000L
        return when {
            seconds < 60L -> "${seconds}s ago"
            seconds < 3600L -> "${seconds / 60L}m ago"
            else -> "${seconds / 3600L}h ${(seconds % 3600L) / 60L}m ago"
        }
    }
}
