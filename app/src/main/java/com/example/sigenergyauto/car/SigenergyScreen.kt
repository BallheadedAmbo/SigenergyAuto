package com.example.sigenergyauto.car

import android.graphics.Color
import androidx.annotation.DrawableRes
import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.ActionStrip
import androidx.car.app.model.CarColor
import androidx.car.app.model.CarIcon
import androidx.car.app.model.GridItem
import androidx.car.app.model.GridTemplate
import androidx.car.app.model.ItemList
import androidx.car.app.model.MessageTemplate
import androidx.car.app.model.Template
import androidx.core.graphics.drawable.IconCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.example.sigenergyauto.R
import com.example.sigenergyauto.data.EnergyRepository
import com.example.sigenergyauto.data.EndpointPrefs
import com.example.sigenergyauto.data.GridFlowDirection
import com.example.sigenergyauto.data.MetricType
import com.example.sigenergyauto.data.NotSignedInException
import com.example.sigenergyauto.data.SigenergyTelemetry
import com.example.sigenergyauto.data.SystemCondition
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.abs

class SigenergyScreen(
    carContext: CarContext,
    private val repository: EnergyRepository
) : Screen(carContext), DefaultLifecycleObserver {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val settings = EndpointPrefs(carContext)
    private var pollingJob: Job? = null
    private var telemetry: SigenergyTelemetry? = null
    private var errorMessage: String? = null
    private var needsSignIn = false
    private var isLoading = true

    private val accentBattery = Color.rgb(46, 230, 197)
    private val accentSolar = Color.rgb(255, 200, 87)
    private val accentLoad = Color.rgb(77, 163, 255)
    private val accentGrid = Color.rgb(155, 140, 255)
    private val accentMuted = Color.rgb(122, 135, 152)
    private val accentFault = Color.rgb(255, 107, 107)

    init {
        lifecycle.addObserver(this)
    }

    override fun onStart(owner: LifecycleOwner) {
        startAutoRefresh()
    }

    override fun onStop(owner: LifecycleOwner) {
        pollingJob?.cancel()
        pollingJob = null
    }

    override fun onDestroy(owner: LifecycleOwner) {
        pollingJob?.cancel()
        scope.cancel()
    }

    private fun startAutoRefresh() {
        pollingJob?.cancel()
        pollingJob = scope.launch {
            while (isActive) {
                fetchOnce()
                delay(nextRefreshDelayMs())
            }
        }
    }

    /** Keep the chosen live rate when healthy, but slow repeated requests during outages. */
    private fun nextRefreshDelayMs(): Long {
        val normalDelay = settings.refreshIntervalSec * 1000L
        if (!settings.backOffWhenOffline) return normalDelay

        val data = telemetry
        val sampleAge = data?.let {
            (System.currentTimeMillis() - (it.dataTimestampMs ?: it.fetchedAtMs)).coerceAtLeast(0L)
        } ?: Long.MAX_VALUE
        val offline = errorMessage != null ||
            data?.condition == SystemCondition.OFFLINE ||
            sampleAge >= OFFLINE_AFTER_MS
        return if (offline) maxOf(normalDelay, OFFLINE_RETRY_MS) else normalDelay
    }

    private suspend fun fetchOnce() {
        isLoading = true
        if (telemetry == null) invalidate()

        runCatching { repository.fetchTelemetry() }
            .onSuccess {
                telemetry = it
                errorMessage = null
                needsSignIn = false
            }
            .onFailure {
                if (it is NotSignedInException) {
                    needsSignIn = true
                    telemetry = null
                }
                errorMessage = it.message ?: "Fetch error"
            }

        isLoading = false
        invalidate()
    }

    private fun manualRefresh() {
        scope.launch { fetchOnce() }
    }

    private fun openChart(metric: MetricType) {
        screenManager.push(DailyChartScreen(carContext, repository, metric))
    }

    private fun openSmartLoads() {
        screenManager.push(SmartLoadsScreen(carContext, repository))
    }

    private fun carIcon(@DrawableRes resId: Int, accent: Int? = null): CarIcon {
        val builder = CarIcon.Builder(IconCompat.createWithResource(carContext, resId))
        if (accent != null) {
            builder.setTint(CarColor.createCustom(accent, accent))
        }
        return builder.build()
    }

    private enum class HealthLevel { LIVE, STALE, OFFLINE, FAULT, RETRYING, CONNECTING }

    private data class HealthStatus(
        val level: HealthLevel,
        val detail: String? = null,
        /** Overrides the per-tile accent colour when the data should not be trusted. */
        val tint: Int? = null
    )

    /**
     * Decides how trustworthy the current sample is: freshness first, then the station
     * health SigenCloud reports. Anything older than [STALE_AFTER_MS] is flagged, and
     * anything older than [OFFLINE_AFTER_MS] is treated as offline even if the API still
     * answers with the last known sample.
     */
    private fun healthOf(data: SigenergyTelemetry?): HealthStatus {
        if (data == null) {
            return if (errorMessage != null) {
                HealthStatus(HealthLevel.OFFLINE, "No connection", accentMuted)
            } else {
                HealthStatus(HealthLevel.CONNECTING)
            }
        }

        val sampleMs = data.dataTimestampMs ?: data.fetchedAtMs
        val ageMs = (System.currentTimeMillis() - sampleMs).coerceAtLeast(0L)

        return when {
            data.condition == SystemCondition.FAULT -> HealthStatus(
                HealthLevel.FAULT,
                data.conditionDetail?.take(48),
                accentFault
            )
            data.condition == SystemCondition.OFFLINE || ageMs >= OFFLINE_AFTER_MS -> HealthStatus(
                HealthLevel.OFFLINE,
                describeAge(ageMs),
                accentMuted
            )
            ageMs >= STALE_AFTER_MS -> HealthStatus(
                HealthLevel.STALE,
                describeAge(ageMs),
                accentMuted
            )
            errorMessage != null -> HealthStatus(HealthLevel.RETRYING, "Retrying", accentMuted)
            else -> HealthStatus(HealthLevel.LIVE)
        }
    }

    private fun suffixFor(health: HealthStatus): String = when (health.level) {
        HealthLevel.LIVE -> " • Live"
        HealthLevel.STALE -> " • Stale • ${health.detail ?: "old data"}"
        HealthLevel.OFFLINE -> " • Offline" + (health.detail?.let { " • $it" } ?: "")
        HealthLevel.FAULT -> " • Fault" + (health.detail?.let { " • $it" } ?: "")
        HealthLevel.RETRYING -> " • ${health.detail ?: "Retrying"}"
        HealthLevel.CONNECTING -> ""
    }

    private fun describeAge(ageMs: Long): String {
        val minutes = ageMs / 60_000L
        return when {
            minutes < 1L -> "just now"
            minutes < 60L -> "${minutes}m ago"
            else -> "${minutes / 60L}h ${minutes % 60L}m ago"
        }
    }

    override fun onGetTemplate(): Template {
        if (needsSignIn && !isLoading) {
            return MessageTemplate.Builder(
                "Open Sigenergy Auto on your phone and sign in with your SigenCloud email and password."
            )
                .setTitle("Sigenergy • Sign In Required")
                .setHeaderAction(Action.APP_ICON)
                .setIcon(carIcon(R.drawable.ic_solar))
                .addAction(
                    Action.Builder()
                        .setTitle("Retry")
                        .setOnClickListener { manualRefresh() }
                        .build()
                )
                .build()
        }

        val data = telemetry
        val health = healthOf(data)
        val statusSuffix = suffixFor(health)

        if (isLoading && data == null) {
            return GridTemplate.Builder()
                .setTitle("Sigenergy$statusSuffix")
                .setLoading(true)
                .setHeaderAction(Action.APP_ICON)
                .build()
        }

        val batterySubtitle = when {
            data == null -> "Battery"
            data.batteryKw > 0.05 -> String.format(Locale.US, "Charge %.1f kW", data.batteryKw)
            data.batteryKw < -0.05 -> String.format(Locale.US, "Disch. %.1f kW", abs(data.batteryKw))
            else -> "Idle"
        }

        val gridTitle = when {
            data == null -> "--"
            data.gridDirection == GridFlowDirection.BALANCED -> "0.0 kW"
            else -> String.format(Locale.US, "%.1f kW", data.gridKw)
        }

        val gridSubtitle = when (data?.gridDirection) {
            GridFlowDirection.EXPORTING -> "Exporting"
            GridFlowDirection.IMPORTING -> "Importing"
            GridFlowDirection.BALANCED -> "Balanced"
            null -> "Grid"
        }

        val itemList = ItemList.Builder()
            .addItem(
                GridItem.Builder()
                    .setTitle(data?.let {
                        if (it.batteryCapacityKwh > 0.0) {
                            val stored = it.batteryCapacityKwh * it.batteryPercent / 100.0
                            "${it.batteryPercent}% (%.1f kWh)".format(Locale.US, stored)
                        } else {
                            "${it.batteryPercent}%"
                        }
                    } ?: "--")
                    .setText(batterySubtitle)
                    .setImage(carIcon(R.drawable.ic_battery, health.tint ?: accentBattery))
                    .setOnClickListener { openChart(MetricType.BATTERY) }
                    .build()
            )
            .addItem(
                GridItem.Builder()
                    .setTitle(data?.let { String.format(Locale.US, "%.1f kW", it.solarKw) } ?: "--")
                    .setText("Generating")
                    .setImage(carIcon(R.drawable.ic_solar, health.tint ?: accentSolar))
                    .setOnClickListener { openChart(MetricType.SOLAR) }
                    .build()
            )
            .addItem(
                GridItem.Builder()
                    .setTitle(data?.let { String.format(Locale.US, "%.1f kW", it.houseLoadKw) } ?: "--")
                    .setText("House Load")
                    .setImage(carIcon(R.drawable.ic_home, health.tint ?: accentLoad))
                    .setOnClickListener { openChart(MetricType.LOAD) }
                    .build()
            )
            .addItem(
                GridItem.Builder()
                    .setTitle(gridTitle)
                    .setText(gridSubtitle)
                    .setImage(carIcon(R.drawable.ic_grid, health.tint ?: accentGrid))
                    .setOnClickListener { openChart(MetricType.GRID) }
                    .build()
            )
            .build()

        val refreshAction = Action.Builder()
            .setIcon(carIcon(R.drawable.ic_refresh, accentBattery))
            .setOnClickListener { manualRefresh() }
            .build()

        val smartLoadsAction = Action.Builder()
            .setTitle("Smart Loads")
            .setIcon(carIcon(R.drawable.ic_smart_load, accentBattery))
            .setOnClickListener { openSmartLoads() }
            .build()

        val dashboardBuilder = GridTemplate.Builder()
            .setTitle("Sigenergy$statusSuffix")
            .setLoading(false)
            .setSingleList(itemList)
            .setHeaderAction(Action.APP_ICON)
            .setActionStrip(
                ActionStrip.Builder()
                    .addAction(smartLoadsAction)
                    .addAction(refreshAction)
                    .build()
            )

        // Leave item sizing at the GridTemplate default. Larger items did not reduce
        // columns on this host and made the icons dominate the four metrics.
        return dashboardBuilder.build()
    }

    private companion object {
        /** Older than this and the numbers are called out as stale. */
        const val STALE_AFTER_MS = 2 * 60 * 1000L

        /** Older than this and the station is treated as offline. */
        const val OFFLINE_AFTER_MS = 10 * 60 * 1000L

        /** Retry every minute while the station/API is offline, unless the user chose slower. */
        const val OFFLINE_RETRY_MS = 60 * 1000L
    }
}
