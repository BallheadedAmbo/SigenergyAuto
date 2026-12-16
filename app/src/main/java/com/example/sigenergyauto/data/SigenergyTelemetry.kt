package com.example.sigenergyauto.data

import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin

enum class GridFlowDirection {
    IMPORTING,
    EXPORTING,
    BALANCED
}

/** Health of the station as reported by SigenCloud, not derived from the phone's connectivity. */
enum class SystemCondition {
    /** Data is arriving normally. */
    OK,

    /** SigenCloud says the station/inverter is not connected. */
    OFFLINE,

    /** SigenCloud reports an active fault, alarm or warning on the station. */
    FAULT
}

enum class MetricType(val title: String) {
    BATTERY("Battery"),
    SOLAR("Solar"),
    LOAD("House Load"),
    GRID("Grid")
}

data class ChartPoint(
    val timeLabel: String,
    val value: Double
)

/** One appliance managed by the station's smart-load controller. */
data class SmartLoad(
    val name: String,
    val path: String,
    val isOn: Boolean,
    val powerLabel: String? = null,
    /** Parsed numeric power in kW, used for ordering the list. */
    val powerKw: Double? = null,
    val todayKwh: Double? = null
)

data class DailyMetricChart(
    val metric: MetricType,
    val title: String,
    val unit: String,
    val primaryLabel: String,
    val primaryPoints: List<ChartPoint>,
    val secondaryLabel: String? = null,
    val secondaryPoints: List<ChartPoint> = emptyList(),
    val summaryRows: List<Pair<String, String>> = emptyList(),
    val isBidirectionalGrid: Boolean = false
)

enum class SigenRegion(
    val id: String,
    val displayName: String,
    val apiBaseUrl: String,
    val appOrigin: String,
    val clientServer: String
) {
    AUS(
        id = "aus",
        displayName = "Australia / NZ (app-aus.sigencloud.com)",
        apiBaseUrl = "https://api-aus.sigencloud.com/",
        appOrigin = "https://app-aus.sigencloud.com",
        clientServer = "aus"
    ),
    APAC(
        id = "apac",
        displayName = "Asia-Pacific (app-apac.sigencloud.com)",
        apiBaseUrl = "https://api-apac.sigencloud.com/",
        appOrigin = "https://app-apac.sigencloud.com",
        clientServer = "aus"
    ),
    EU(
        id = "eu",
        displayName = "Europe / MEA (app-eu.sigencloud.com)",
        apiBaseUrl = "https://api-eu.sigencloud.com/",
        appOrigin = "https://app-eu.sigencloud.com",
        clientServer = "eu"
    ),
    US(
        id = "us",
        displayName = "United States (app-us.sigencloud.com)",
        apiBaseUrl = "https://api-us.sigencloud.com/",
        appOrigin = "https://app-us.sigencloud.com",
        clientServer = "us"
    ),
    CN(
        id = "cn",
        displayName = "China (app-cn.sigencloud.com)",
        apiBaseUrl = "https://api-cn.sigencloud.com/",
        appOrigin = "https://app-cn.sigencloud.com",
        clientServer = "cn"
    );

    companion object {
        fun fromId(id: String): SigenRegion {
            return entries.firstOrNull { it.id.equals(id, ignoreCase = true) } ?: AUS
        }
    }
}

data class SigenergyTelemetry(
    val batteryPercent: Int,
    val batteryKw: Double,
    val solarKw: Double,
    val houseLoadKw: Double,
    val gridKw: Double,
    val gridDirection: GridFlowDirection,
    val stationName: String,
    /** Usable battery capacity in kWh, if SigenCloud supplied or the user configured it. */
    val batteryCapacityKwh: Double = 0.0,
    val statusLabel: String,
    /** Wall-clock time when this sample was successfully fetched from SigenCloud. */
    val fetchedAtMs: Long = System.currentTimeMillis(),
    /** Timestamp SigenCloud reports for the sample itself, when the feed provides one. */
    val dataTimestampMs: Long? = null,
    /** Station health reported by SigenCloud. */
    val condition: SystemCondition = SystemCondition.OK,
    /** Short human-readable fault/offline reason, when available. */
    val conditionDetail: String? = null
)

class NotSignedInException :
    IllegalStateException("Open Sigenergy Auto on your phone to sign in.")

interface EnergyRepository {
    suspend fun fetchTelemetry(): SigenergyTelemetry
    suspend fun fetchDailyChart(metric: MetricType): DailyMetricChart
    suspend fun fetchSmartLoads(): List<SmartLoad>
}

/**
 * Authenticates against the regional SigenCloud web API and fetches live and daily station data.
 */
class SigenCloudRepository(
    private val prefs: EndpointPrefs
) : EnergyRepository {

    private class AuthExpiredException(message: String) : IllegalStateException(message)

    private data class DailyEnergySummary(
        val pvKwh: Double?,
        val loadKwh: Double?,
        val gridImportKwh: Double?,
        val gridExportKwh: Double?,
        val batteryChargeKwh: Double?,
        val batteryDischargeKwh: Double?
    )

    private val sessionId = UUID.randomUUID().toString()

    override suspend fun fetchTelemetry(): SigenergyTelemetry = withContext(Dispatchers.IO) {
        val timestamp = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())

        if (prefs.useDemoMode) {
            return@withContext SigenergyTelemetry(
                batteryPercent = 82,
                batteryKw = 1.8,
                solarKw = 5.4,
                houseLoadKw = 1.8,
                gridKw = 1.8,
                gridDirection = GridFlowDirection.EXPORTING,
                stationName = "Demo System",
                statusLabel = "Demo ($timestamp)",
                fetchedAtMs = System.currentTimeMillis(),
                batteryCapacityKwh = prefs.batteryCapacityKwh
            )
        }

        val data = executeWithAuth { region, token, stationId ->
            fetchEnergyFlow(region, token, stationId)
        }

        val batteryPercent = data.optDouble("batterySoc", 0.0).roundToInt().coerceIn(0, 100)
        val batteryKw = data.optDouble("batteryPower", 0.0)
        val solarKw = data.optDouble("pvPower", 0.0)
        val houseLoadKw = data.optDouble("loadPower", 0.0)
        val buySellPower = data.optDouble("buySellPower", 0.0)

        val direction = when {
            buySellPower > 0.02 -> GridFlowDirection.EXPORTING
            buySellPower < -0.02 -> GridFlowDirection.IMPORTING
            else -> GridFlowDirection.BALANCED
        }

        val condition = detectCondition(data)

        SigenergyTelemetry(
            batteryPercent = batteryPercent,
            batteryKw = batteryKw,
            solarKw = solarKw,
            houseLoadKw = houseLoadKw,
            gridKw = abs(buySellPower),
            gridDirection = direction,
            stationName = prefs.stationName,
            batteryCapacityKwh = prefs.batteryCapacityKwh,
            statusLabel = "Live ($timestamp)",
            fetchedAtMs = System.currentTimeMillis(),
            dataTimestampMs = parseReportedTimestamp(data),
            condition = condition.first,
            conditionDetail = condition.second
        )
    }

    override suspend fun fetchDailyChart(metric: MetricType): DailyMetricChart =
        withContext(Dispatchers.IO) {
            if (prefs.useDemoMode) {
                return@withContext buildDemoChart(metric)
            }

            executeWithAuth { region, token, stationId ->
                val today = SimpleDateFormat("yyyyMMdd", Locale.US).format(Date())
                val encodedId = URLEncoder.encode(stationId, "UTF-8")

                when (metric) {
                    MetricType.BATTERY -> fetchBatteryDailyChart(region, token, encodedId, today)
                    MetricType.SOLAR,
                    MetricType.LOAD,
                    MetricType.GRID -> fetchPowerMetricChart(metric, region, token, encodedId, today)
                }
            }
        }

    override suspend fun fetchSmartLoads(): List<SmartLoad> = withContext(Dispatchers.IO) {
        if (prefs.useDemoMode) {
            return@withContext demoSmartLoads()
        }

        executeWithAuth { region, token, stationId ->
            val encodedId = URLEncoder.encode(stationId, "UTF-8")
            val json = executeRequest(
                region = region,
                pathWithQuery = "device/system/device/systemDevice/card?stationId=$encodedId&showNewGenerator=true",
                method = "GET",
                contentType = "application/json",
                authHeader = "Bearer $token"
            )
            val nested = json.optJSONObject("data")
            val array = json.optJSONArray("data")
                ?: nested?.optJSONArray("list")
                ?: nested?.optJSONArray("records")
                ?: nested?.optJSONArray("smartLoads")
                ?: nested?.optJSONArray("smartLoadList")
                ?: nested?.optJSONArray("loads")
                ?: JSONArray()

            val loads = mutableListOf<SmartLoad>()
            for (i in 0 until minOf(array.length(), MAX_SMART_LOADS)) {
                val item = array.optJSONObject(i) ?: continue
                val path = item.optString("path", "").trim()
                    .ifBlank { item.optString("loadPath", "").trim() }
                if (path.isBlank() || path.equals("null", true)) continue

                val name = SMART_LOAD_NAME_KEYS.firstNotNullOfOrNull { key ->
                    item.optString(key, "").trim().takeIf { it.isNotBlank() && !it.equals("null", true) }
                } ?: "Smart Load $path"

                val powerLabel = item.optString("valueWithUnit", "").trim()
                    .takeIf { it.isNotBlank() && !it.equals("null", true) }
                    ?: item.optDouble("power", Double.NaN)
                        .takeIf { !it.isNaN() }
                        ?.let { String.format(Locale.US, "%.2f kW", it) }
                val powerKw = powerLabel?.let(::parsePowerKw)

                // Scheduled loads can report manualSwitch = 0 while still drawing power,
                // so treat either signal as "running".
                val reportedOn = parseSwitchState(item)
                val isOn = reportedOn || (powerKw ?: 0.0) > 0.02
                val todayKwh = item.optString("todayConsumption", "")
                    .takeIf { it.isNotBlank() && !it.equals("null", true) }
                    ?.let(::parseKwh)

                loads += SmartLoad(
                    name = name,
                    path = path,
                    isOn = isOn,
                    powerLabel = powerLabel,
                    powerKw = powerKw,
                    todayKwh = todayKwh
                )
            }

            // Running loads first, strongest first, so the useful rows sit at the top.
            loads.sortedWith(
                compareByDescending<SmartLoad> { it.isOn }
                    .thenByDescending { it.powerKw ?: 0.0 }
                    .thenBy { it.name.lowercase(Locale.US) }
            )
        }
    }

    private fun parseSwitchState(item: JSONObject): Boolean {
        for (key in SMART_LOAD_SWITCH_KEYS) {
            when (val raw = item.opt(key)) {
                null, JSONObject.NULL -> continue
                is Boolean -> return raw
                is Number -> return raw.toInt() != 0
                else -> {
                    val text = raw.toString().trim()
                    text.toIntOrNull()?.let { return it != 0 }
                    if (text.equals("true", true) || text.equals("on", true)) return true
                    if (text.equals("false", true) || text.equals("off", true)) return false
                }
            }
        }
        return false
    }

    /** Reads the first number out of strings such as "4.79 kWh". */
    private fun parseKwh(raw: String): Double? {
        val match = NUMBER_PATTERN.find(raw) ?: return null
        return match.value.toDoubleOrNull()
    }

    /** Converts a display value such as "850 W" or "0.85 kW" into kW. */
    private fun parsePowerKw(raw: String): Double? {
        val number = parseKwh(raw) ?: return null
        return if (raw.contains("kW", ignoreCase = true)) number else number / 1000.0
    }

    private fun demoSmartLoads(): List<SmartLoad> = listOf(
        SmartLoad("Immersion Heater", "1", true, "1.80 kW", 1.8, 4.8),
        SmartLoad("Hot Tub", "2", true, "0.60 kW", 0.6, 1.9),
        SmartLoad("EV Charger", "3", false, "0.00 kW", 0.0, 0.0)
    )

    /**
     * Builds the plain-text report copied/shared from the phone settings screen. It never
     * includes the password, access token or refresh token.
     */
    suspend fun buildDiagnosticReport(appVersion: String): String = withContext(Dispatchers.IO) {
        val report = StringBuilder()
        report.appendLine("Sigenergy Auto $appVersion")
        report.appendLine("Region: ${SigenRegion.fromId(prefs.region).displayName}")
        report.appendLine("Demo mode: ${prefs.useDemoMode}")
        report.appendLine("Station configured: ${prefs.stationName.isNotBlank()}")
        report.appendLine("Polling: ${prefs.refreshIntervalSec}s, back off offline: ${prefs.backOffWhenOffline}")
        report.appendLine()

        report.appendLine("== Telemetry ==")
        runCatching { fetchTelemetry() }.fold(
            onSuccess = { data ->
                report.appendLine("Battery: ${data.batteryPercent}%")
                report.appendLine(
                    String.format(
                        Locale.US,
                        "Solar: %.2f kW | House Load: %.2f kW | Grid: %.2f kW (%s)",
                        data.solarKw,
                        data.houseLoadKw,
                        data.gridKw,
                        data.gridDirection.name.lowercase(Locale.US)
                    )
                )
                report.appendLine(
                    "Condition: ${data.condition.name.lowercase(Locale.US)}" +
                        (data.conditionDetail?.takeIf { it.isNotBlank() }?.let { " ($it)" } ?: "")
                )
                val ageSec = (
                    (System.currentTimeMillis() - (data.dataTimestampMs ?: data.fetchedAtMs))
                        .coerceAtLeast(0L) / 1000L
                    )
                report.appendLine("Sample age: ${ageSec}s")
            },
            onFailure = { report.appendLine("ERROR: ${it.message}") }
        )

        report.appendLine()
        report.appendLine("== Smart loads ==")
        if (prefs.useDemoMode) {
            demoSmartLoads().forEach { report.appendLine(describeSmartLoad(it)) }
        } else {
            runCatching {
                executeWithAuth { region, token, stationId ->
                    val encodedId = URLEncoder.encode(stationId, "UTF-8")
                    val raw = executeRequest(
                        region = region,
                        pathWithQuery = "device/system/device/systemDevice/card" +
                            "?stationId=$encodedId&showNewGenerator=true",
                        method = "GET",
                        contentType = "application/json",
                        authHeader = "Bearer $token"
                    )
                    report.appendLine(
                        "systemDevice/card: code=${raw.optInt("code")} msg=${raw.optString("msg")}"
                    )
                    val pretty = (redactDiagnosticJson(raw) as JSONObject).toString(2)
                    report.appendLine(
                        if (pretty.length > MAX_DIAGNOSTIC_CHARS) {
                            pretty.take(MAX_DIAGNOSTIC_CHARS) + "\n... (truncated)"
                        } else {
                            pretty
                        }
                    )
                }
            }.onFailure { report.appendLine("Raw card ERROR: ${it.message}") }

            report.appendLine()
            report.appendLine("Parsed list:")
            runCatching { fetchSmartLoads() }.fold(
                onSuccess = { loads ->
                    if (loads.isEmpty()) report.appendLine("(none)")
                    loads.forEach { report.appendLine(describeSmartLoad(it)) }
                },
                onFailure = { report.appendLine("ERROR: ${it.message}") }
            )
        }

        report.toString()
    }

    private fun redactDiagnosticJson(value: Any?): Any? = when (value) {
        is JSONObject -> {
            val safe = JSONObject()
            val keys = value.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                if (DIAGNOSTIC_REDACT_KEYS.any { key.contains(it, ignoreCase = true) }) {
                    safe.put(key, "<redacted>")
                } else {
                    safe.put(key, redactDiagnosticJson(value.opt(key)))
                }
            }
            safe
        }
        is JSONArray -> JSONArray().also { safe ->
            for (index in 0 until value.length()) safe.put(redactDiagnosticJson(value.opt(index)))
        }
        else -> value
    }

    private fun describeSmartLoad(load: SmartLoad): String {
        val state = if (load.isOn) "on" else "off"
        val power = load.powerLabel?.takeIf { it.isNotBlank() } ?: "-"
        val today = load.todayKwh?.let { String.format(Locale.US, "%.2f", it) } ?: "-"
        return "- ${load.name} [path ${load.path}] $state | $power | ${today} kWh today"
    }

    private fun fetchBatteryDailyChart(
        region: SigenRegion,
        token: String,
        encodedStationId: String,
        today: String
    ): DailyMetricChart {
        val socJson = runCatching {
            executeRequest(
                region = region,
                pathWithQuery = "data-process/sigen/station/statistics/v1/soc/day?stationId=$encodedStationId&dt=$today",
                method = "GET",
                contentType = "application/json",
                authHeader = "Bearer $token"
            )
        }.getOrElse { err ->
            if (err is AuthExpiredException) throw err
            executeRequest(
                region = region,
                pathWithQuery = "data-process/sigen/station/statistics/v1/soc/history?stationId=$encodedStationId&dt=$today",
                method = "GET",
                contentType = "application/json",
                authHeader = "Bearer $token"
            )
        }

        val dataObj = socJson.optJSONObject("data")
        val series = parseDataSeries(dataObj?.optJSONArray("dataSeries"))
        val socEntry = series.entries.firstOrNull { (id, pts) ->
            pts.isNotEmpty() && (id.contains("SOC", true) || id.contains("BATTERY", true))
        } ?: series.entries.firstOrNull { it.value.isNotEmpty() }

        val points = socEntry?.value ?: emptyList()
        if (points.isEmpty()) {
            throw IllegalStateException("No battery SOC data for today yet")
        }

        val minVal = points.minOf { it.value }
        val maxVal = points.maxOf { it.value }
        val latest = points.last()

        val summary = mutableListOf(
            "Current" to "${latest.value.roundToInt()}% (at ${latest.timeLabel})",
            "Today Range" to "${minVal.roundToInt()}% – ${maxVal.roundToInt()}%"
        )

        val energySummary = fetchDailyEnergySummary(region, token, encodedStationId, today)
        val chargeKwh = energySummary?.batteryChargeKwh
        val dischargeKwh = energySummary?.batteryDischargeKwh
        if (chargeKwh != null || dischargeKwh != null) {
            summary.add(
                "Charged / Used" to String.format(
                    Locale.US,
                    "+%.1f / -%.1f kWh",
                    chargeKwh ?: 0.0,
                    dischargeKwh ?: 0.0
                )
            )
        }

        return DailyMetricChart(
            metric = MetricType.BATTERY,
            title = "Battery Level Today",
            unit = "%",
            primaryLabel = "Battery SOC",
            primaryPoints = points,
            summaryRows = summary
        )
    }

    private fun fetchPowerMetricChart(
        metric: MetricType,
        region: SigenRegion,
        token: String,
        encodedStationId: String,
        today: String
    ): DailyMetricChart {
        val powerCurveJson = runCatching {
            executeRequest(
                region = region,
                pathWithQuery = "data-process/sigen/station/statistics/detail/power-curve?stationId=$encodedStationId&dateFlag=1&startDate=$today&endDate=$today",
                method = "GET",
                contentType = "application/json",
                authHeader = "Bearer $token"
            )
        }.onFailure { if (it is AuthExpiredException) throw it }.getOrNull()

        val powerDataObj = powerCurveJson?.optJSONObject("data")
        val powerUnit = powerDataObj?.optString("unit", "kW")?.ifBlank { "kW" } ?: "kW"
        val powerSeries = parseDataSeries(powerDataObj?.optJSONArray("dataSeries"))

        val usePowerCurve = powerSeries.values.any { it.isNotEmpty() }
        val energySeries = if (usePowerCurve) {
            emptyMap()
        } else {
            val energyTodayObj = runCatching {
                executeRequest(
                    region = region,
                    pathWithQuery = "data-process/sigen/station/statistics/v1/energy/today?stationId=$encodedStationId&dateFlag=1",
                    method = "GET",
                    contentType = "application/json",
                    authHeader = "Bearer $token"
                )
            }.onFailure { if (it is AuthExpiredException) throw it }.getOrNull()?.optJSONObject("data")
            parseDataSeries(
                energyTodayObj?.optJSONObject("chartData")?.optJSONArray("dataSeries")
            )
        }
        val energySummary = fetchDailyEnergySummary(region, token, encodedStationId, today)

        val activeSeries = if (usePowerCurve) powerSeries else energySeries
        val unit = if (usePowerCurve) powerUnit else "kWh"

        return when (metric) {
            MetricType.SOLAR -> buildSingleMetricChart(
                metric = MetricType.SOLAR,
                title = "Solar Production Today",
                label = "Solar",
                unit = unit,
                points = findSeries(
                    activeSeries,
                    preferredIds = listOf("FROM_SOLAR", "PV", "PV_POWER", "SOLAR", "ENERGY_FROM_SOLAR"),
                    includeKeywords = listOf("SOLAR", "PV"),
                    excludeKeywords = listOf("THIRD_PARTY", "PREDICT", "FORECAST", "CLIPPING")
                ),
                todayTotalKwh = energySummary?.pvKwh,
                totalLabel = "Produced Today"
            )

            MetricType.LOAD -> buildSingleMetricChart(
                metric = MetricType.LOAD,
                title = "House Load Today",
                label = "House Load",
                unit = unit,
                // SigenCloud reports load power as negative (consumption below zero).
                // Show it as a positive magnitude, matching the main screen and app.
                points = findSeries(
                    activeSeries,
                    preferredIds = listOf("TO_LOAD", "LOAD_TOTAL", "LOAD", "LOAD_POWER", "ENERGY_TO_LOAD"),
                    includeKeywords = listOf("LOAD"),
                    excludeKeywords = listOf("SMART_LOAD", "EV", "PREDICT", "FORECAST")
                ).map { ChartPoint(it.timeLabel, abs(it.value)) },
                todayTotalKwh = energySummary?.loadKwh,
                totalLabel = "Used Today"
            )

            MetricType.GRID -> buildGridChart(
                series = activeSeries,
                unit = unit,
                exportTotalKwh = energySummary?.gridExportKwh,
                importTotalKwh = energySummary?.gridImportKwh
            )

            MetricType.BATTERY -> throw IllegalStateException("Handled separately")
        }
    }

    private fun buildSingleMetricChart(
        metric: MetricType,
        title: String,
        label: String,
        unit: String,
        points: List<ChartPoint>,
        todayTotalKwh: Double?,
        totalLabel: String
    ): DailyMetricChart {
        if (points.isEmpty()) {
            throw IllegalStateException("No $label chart data for today yet")
        }
        val latest = points.last()
        val peak = points.maxBy { it.value }
        val summary = mutableListOf<Pair<String, String>>()
        if (todayTotalKwh != null) {
            summary.add(totalLabel to String.format(Locale.US, "%.1f kWh", todayTotalKwh))
        }
        summary.add("Latest" to String.format(Locale.US, "%.2f %s (%s)", latest.value, unit, latest.timeLabel))
        summary.add("Peak Today" to String.format(Locale.US, "%.2f %s @ %s", peak.value, unit, peak.timeLabel))

        return DailyMetricChart(
            metric = metric,
            title = title,
            unit = unit,
            primaryLabel = label,
            primaryPoints = points,
            summaryRows = summary
        )
    }

    private fun buildGridChart(
        series: Map<String, List<ChartPoint>>,
        unit: String,
        exportTotalKwh: Double?,
        importTotalKwh: Double?
    ): DailyMetricChart {
        var exportPts = findSeries(
            series,
            preferredIds = listOf("GRID_SELL", "GRID_EXPORT", "GRID_EXPORTED", "TO_GRID", "DAY_ENERGY_TO_GRID"),
            includeKeywords = listOf("EXPORT", "SELL", "TO_GRID"),
            excludeKeywords = listOf("PREDICT", "FORECAST", "TARIFF", "EVDC", "BATTERY_TO_GRID")
        )
        var importPts = findSeries(
            series,
            preferredIds = listOf("FROM_GRID", "GRID_BUY", "GRID_IMPORT", "GRID_IMPORTED", "DAY_ENERGY_FROM_GRID"),
            includeKeywords = listOf("FROM_GRID", "IMPORT", "BUY"),
            excludeKeywords = listOf("PREDICT", "FORECAST", "TARIFF", "GRID_TO_")
        )

        // Fallback if API returned a single signed buy/sell grid power series (positive = export, negative = import).
        if (exportPts.isEmpty() && importPts.isEmpty()) {
            val signed = findSeries(
                series,
                preferredIds = listOf("BUY_SELL_POWER", "GRID_POWER", "GRID"),
                includeKeywords = listOf("GRID", "BUY_SELL"),
                excludeKeywords = listOf("PREDICT", "FORECAST", "TARIFF")
            )
            if (signed.isNotEmpty()) {
                exportPts = signed.map { ChartPoint(it.timeLabel, max(0.0, it.value)) }
                importPts = signed.map { ChartPoint(it.timeLabel, max(0.0, -it.value)) }
            }
        }

        if (exportPts.isEmpty() && importPts.isEmpty()) {
            throw IllegalStateException("No grid import/export data for today yet")
        }

        // SigenCloud can return signed or separate grid series, and the power-curve
        // sign convention is not always the same as the live energy-flow feed.
        // Use the daily energy totals to keep import/export on the correct side.
        if (exportTotalKwh != null && importTotalKwh != null) {
            val exportMagnitude = exportPts.sumOf { abs(it.value) }
            val importMagnitude = importPts.sumOf { abs(it.value) }
            val exportLargerByEnergy = exportTotalKwh > importTotalKwh
            val exportLargerByPower = exportMagnitude > importMagnitude
            if (exportLargerByEnergy != exportLargerByPower) {
                val swap = exportPts
                exportPts = importPts
                importPts = swap
            }
        }

        val summary = mutableListOf<Pair<String, String>>()
        if (exportTotalKwh != null || importTotalKwh != null) {
            summary.add(
                "Today Energy" to String.format(
                    Locale.US,
                    "Export %.1f • Import %.1f kWh",
                    exportTotalKwh ?: 0.0,
                    importTotalKwh ?: 0.0
                )
            )
        }
        val peakExport = exportPts.maxOfOrNull { it.value } ?: 0.0
        val peakImport = importPts.maxOfOrNull { it.value } ?: 0.0
        summary.add(
            "Peak Power" to String.format(
                Locale.US,
                "Export %.1f • Import %.1f %s",
                peakExport,
                peakImport,
                unit
            )
        )

        val latestExport = exportPts.lastOrNull()?.value ?: 0.0
        val latestImport = importPts.lastOrNull()?.value ?: 0.0
        val latestStatus = when {
            latestExport > 0.02 -> String.format(Locale.US, "Exporting %.2f %s", latestExport, unit)
            latestImport > 0.02 -> String.format(Locale.US, "Importing %.2f %s", latestImport, unit)
            else -> "Balanced (0.0 $unit)"
        }
        summary.add("Latest" to latestStatus)

        return DailyMetricChart(
            metric = MetricType.GRID,
            title = "Grid Export / Import Today",
            unit = unit,
            primaryLabel = "Export",
            primaryPoints = exportPts,
            secondaryLabel = "Import",
            secondaryPoints = importPts,
            summaryRows = summary,
            isBidirectionalGrid = true
        )
    }

    private fun fetchDailyEnergySummary(
        region: SigenRegion,
        token: String,
        encodedStationId: String,
        today: String
    ): DailyEnergySummary? {
        val data = runCatching {
            executeRequest(
                region = region,
                pathWithQuery = "data-process/sigen/station/statistics/energy?stationId=$encodedStationId&dateFlag=1&startDate=$today&endDate=$today&fulfill=false",
                method = "GET",
                contentType = "application/json",
                authHeader = "Bearer $token"
            )
        }.onFailure { if (it is AuthExpiredException) throw it }.getOrNull()
            ?.optJSONObject("data")
            ?: return null

        fun value(vararg keys: String): Double? {
            for (key in keys) {
                if (!data.has(key) || data.isNull(key)) continue
                val parsed = data.optDouble(key, Double.NaN)
                if (!parsed.isNaN()) return parsed
            }
            return null
        }

        return DailyEnergySummary(
            pvKwh = value("powerGeneration", "pvGeneration", "powerPv"),
            loadKwh = value("powerUse", "loadConsumption", "powerConsumption"),
            gridImportKwh = value("powerFromGrid", "gridImport"),
            gridExportKwh = value("powerToGrid", "gridExport"),
            batteryChargeKwh = value("esCharging", "batteryCharge"),
            batteryDischargeKwh = value("esDischarging", "batteryDischarge")
        )
    }

    private fun parseDataSeries(array: JSONArray?): Map<String, List<ChartPoint>> {
        if (array == null) return emptyMap()
        val result = linkedMapOf<String, List<ChartPoint>>()
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            val id = item.optString("id", "series_$i")
            val pointsArr = item.optJSONArray("points") ?: continue
            val points = mutableListOf<ChartPoint>()
            for (j in 0 until pointsArr.length()) {
                val pt = pointsArr.optJSONObject(j) ?: continue
                if (pt.isNull("value")) continue
                val value = pt.optDouble("value", Double.NaN)
                if (value.isNaN()) continue
                val rawTime = pt.optString("time", "")
                points.add(ChartPoint(formatShortTime(rawTime), value))
            }
            if (points.isNotEmpty()) {
                result[id] = points
            }
        }
        return result
    }

    private fun findSeries(
        series: Map<String, List<ChartPoint>>,
        preferredIds: List<String>,
        includeKeywords: List<String>,
        excludeKeywords: List<String>
    ): List<ChartPoint> {
        for (pref in preferredIds) {
            val match = series.entries.firstOrNull { (id, pts) ->
                pts.isNotEmpty() && id.equals(pref, ignoreCase = true)
            }
            if (match != null) return match.value
        }
        val fallback = series.entries.firstOrNull { (id, pts) ->
            if (pts.isEmpty()) return@firstOrNull false
            val upper = id.uppercase(Locale.US)
            includeKeywords.any { upper.contains(it) } &&
                excludeKeywords.none { upper.contains(it) }
        }
        return fallback?.value ?: emptyList()
    }

    private fun formatShortTime(raw: String): String {
        val trimmed = raw.trim()
        // Examples: "20261214 08:40", "2026-12-14 08:40:00", "08:40", "202612140840"
        val colonIdx = trimmed.indexOf(':')
        if (colonIdx >= 2) {
            val start = (colonIdx - 2).coerceAtLeast(0)
            val end = (colonIdx + 3).coerceAtMost(trimmed.length)
            return trimmed.substring(start, end)
        }
        if (trimmed.length == 12 && trimmed.all { it.isDigit() }) {
            return "${trimmed.substring(8, 10)}:${trimmed.substring(10, 12)}"
        }
        return trimmed.ifBlank { "--:--" }
    }

    private fun <T> executeWithAuth(
        block: (region: SigenRegion, token: String, stationId: String) -> T
    ): T {
        if (!prefs.hasCredentials()) {
            throw NotSignedInException()
        }
        val region = SigenRegion.fromId(prefs.region)
        return try {
            val token = ensureAccessToken(region)
            val stationId = ensureStationId(region, token)
            block(region, token, stationId)
        } catch (_: AuthExpiredException) {
            // Token or cached station expired on the server; clear auth state and retry once.
            prefs.clearAuthCache()
            val freshToken = loginWithPassword(region)
            val stationId = ensureStationId(region, freshToken)
            block(region, freshToken, stationId)
        }
    }

    private fun buildDemoChart(metric: MetricType): DailyMetricChart {
        val nowHour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY).coerceAtLeast(10)
        val times = (0..nowHour).map { h -> String.format(Locale.US, "%02d:00", h) }
        return when (metric) {
            MetricType.SOLAR -> {
                val pts = times.mapIndexed { idx, t ->
                    val solar = if (idx in 6..19) {
                        max(0.0, 5.8 * sin(((idx - 6) / 13.0) * Math.PI))
                    } else 0.0
                    ChartPoint(t, (solar * 100.0).roundToInt() / 100.0)
                }
                buildSingleMetricChart(
                    metric = MetricType.SOLAR,
                    title = "Solar Production Today",
                    label = "Solar",
                    unit = "kW",
                    points = pts,
                    todayTotalKwh = pts.sumOf { it.value },
                    totalLabel = "Produced Today"
                )
            }
            MetricType.LOAD -> {
                val pts = times.mapIndexed { idx, t ->
                    val load = when (idx) {
                        in 0..5 -> 0.5
                        in 6..9 -> 1.6
                        in 10..16 -> 1.1
                        else -> 2.4
                    }
                    ChartPoint(t, load)
                }
                buildSingleMetricChart(
                    metric = MetricType.LOAD,
                    title = "House Load Today",
                    label = "House Load",
                    unit = "kW",
                    points = pts,
                    todayTotalKwh = pts.sumOf { it.value },
                    totalLabel = "Used Today"
                )
            }
            MetricType.BATTERY -> {
                val pts = times.mapIndexed { idx, t ->
                    val soc = when {
                        idx < 6 -> 35.0 - idx * 2.0
                        idx <= 15 -> (25.0 + (idx - 6) * 8.0).coerceAtMost(98.0)
                        else -> (98.0 - (idx - 15) * 6.0).coerceAtLeast(25.0)
                    }
                    ChartPoint(t, soc)
                }
                DailyMetricChart(
                    metric = MetricType.BATTERY,
                    title = "Battery Level Today",
                    unit = "%",
                    primaryLabel = "Battery SOC",
                    primaryPoints = pts,
                    summaryRows = listOf(
                        "Current" to "${pts.last().value.roundToInt()}% (Demo)",
                        "Today Range" to "${pts.minOf { it.value }.roundToInt()}% – ${pts.maxOf { it.value }.roundToInt()}%"
                    )
                )
            }
            MetricType.GRID -> {
                val exportPts = times.mapIndexed { idx, t ->
                    val v = if (idx in 10..15) 2.2 + (idx % 3) * 0.6 else 0.0
                    ChartPoint(t, v)
                }
                val importPts = times.mapIndexed { idx, t ->
                    val v = if (idx < 7 || idx > 18) 0.7 else 0.0
                    ChartPoint(t, v)
                }
                DailyMetricChart(
                    metric = MetricType.GRID,
                    title = "Grid Export / Import Today",
                    unit = "kW",
                    primaryLabel = "Export",
                    primaryPoints = exportPts,
                    secondaryLabel = "Import",
                    secondaryPoints = importPts,
                    summaryRows = listOf(
                        "Today Energy" to String.format(
                            Locale.US,
                            "Export %.1f • Import %.1f kWh",
                            exportPts.sumOf { it.value },
                            importPts.sumOf { it.value }
                        ),
                        "Latest" to "Demo Grid Flow"
                    ),
                    isBidirectionalGrid = true
                )
            }
        }
    }

    private fun ensureAccessToken(region: SigenRegion): String {
        val cached = prefs.accessToken
        if (cached.isNotBlank() && System.currentTimeMillis() < prefs.tokenExpiresAtMs - 60_000L) {
            return cached
        }

        val refresh = prefs.refreshToken
        if (refresh.isNotBlank()) {
            val refreshed = runCatching { refreshAccessToken(region, refresh) }.getOrNull()
            if (!refreshed.isNullOrBlank()) {
                return refreshed
            }
        }

        return loginWithPassword(region)
    }

    private fun loginWithPassword(region: SigenRegion): String {
        val encryptedPassword = encryptPassword(prefs.password)
        val body = buildFormBody(
            mapOf(
                "scope" to "server",
                "grant_type" to "password",
                "userDeviceId" to prefs.userDeviceId,
                "username" to prefs.email,
                "password" to encryptedPassword
            )
        )
        return requestOAuthToken(region, "auth/oauth/token", body)
    }

    private fun refreshAccessToken(region: SigenRegion, refreshToken: String): String {
        val body = buildFormBody(
            mapOf(
                "scope" to "server",
                "grant_type" to "refresh_token",
                "refresh_token" to refreshToken,
                "userDeviceId" to prefs.userDeviceId
            )
        )
        return requestOAuthToken(region, "auth/oauth/token", body)
    }

    private fun requestOAuthToken(region: SigenRegion, path: String, formBody: String): String {
        val json = executeRequest(
            region = region,
            pathWithQuery = path,
            method = "POST",
            contentType = "application/x-www-form-urlencoded",
            authHeader = "Basic $BASIC_CLIENT_AUTH",
            body = formBody
        )
        val data = json.optJSONObject("data")
            ?: throw IllegalStateException("Authentication response missing token data")
        val accessToken = data.optString("access_token", "")
        if (accessToken.isBlank()) {
            throw IllegalStateException("Authentication response missing access token")
        }
        val refreshToken = data.optString("refresh_token", "")
        val expiresInSec = data.optLong("expires_in", 43_200L).coerceAtLeast(120L)

        prefs.accessToken = accessToken
        if (refreshToken.isNotBlank()) {
            prefs.refreshToken = refreshToken
        }
        prefs.tokenExpiresAtMs = System.currentTimeMillis() + (expiresInSec * 1000L)
        return accessToken
    }

    private fun ensureStationId(region: SigenRegion, accessToken: String): String {
        val cached = prefs.stationId
        if (cached.isNotBlank()) return cached

        val json = executeRequest(
            region = region,
            pathWithQuery = "device/owner/station/home",
            method = "GET",
            contentType = "application/json",
            authHeader = "Bearer $accessToken"
        )
        val data = json.optJSONObject("data")
            ?: throw IllegalStateException("Station lookup returned no station data")
        val stationId = data.optString("stationId", "")
        if (stationId.isBlank() || stationId == "null") {
            throw IllegalStateException("No Sigenergy station found for this account")
        }
        prefs.stationId = stationId
        prefs.stationName = data.optString("stationName", "")
        val batteryCapacity = data.optDouble(
            "batteryCapacity",
            data.optDouble("battery_capacity", data.optDouble("usableBatteryCapacity", 0.0))
        )
        if (batteryCapacity > 0.0) {
            prefs.batteryCapacityKwh = batteryCapacity
        }
        return stationId
    }

    private fun fetchEnergyFlow(
        region: SigenRegion,
        accessToken: String,
        stationId: String
    ): JSONObject {
        val encodedId = URLEncoder.encode(stationId, "UTF-8")
        val json = executeRequest(
            region = region,
            pathWithQuery = "device/sigen/station/energyflow?id=$encodedId",
            method = "GET",
            contentType = "application/json",
            authHeader = "Bearer $accessToken"
        )
        return json.optJSONObject("data")
            ?: throw IllegalStateException("Energy flow response missing data")
    }

    /**
     * Reads the station health that SigenCloud reports for the live energy-flow payload.
     *
     * The payload is not formally documented for every region, so this looks at the field
     * names used across SigenCloud builds and only acts on recognisable text such as
     * "OFFLINE" or "FAULT". Unknown or purely numeric values are treated as healthy so a
     * schema change can never make the dashboard cry wolf.
     */
    private fun detectCondition(data: JSONObject): Pair<SystemCondition, String?> {
        val statusKeys = listOf(
            "stationStatus", "systemStatus", "deviceStatus", "onlineStatus",
            "connectStatus", "runningStatus", "workStatus", "status"
        )
        for (key in statusKeys) {
            val text = data.opt(key)?.toString()?.trim().orEmpty()
            if (text.isEmpty() || text.equals("null", true)) continue
            if (text.toDoubleOrNull() != null) continue

            val upper = text.uppercase(Locale.US)
            if (OFFLINE_TOKENS.any { upper.contains(it) }) {
                return SystemCondition.OFFLINE to text
            }
            if (FAULT_TOKENS.any { upper.contains(it) }) {
                return SystemCondition.FAULT to text
            }
        }

        // Alarm/fault flags and counters.
        val alarmKeys = listOf("alarmStatus", "faultStatus", "hasAlarm", "hasFault", "alarmCount", "faultCount")
        for (key in alarmKeys) {
            val raw = data.opt(key) ?: continue
            val active = when (raw) {
                is Boolean -> raw
                is Number -> raw.toDouble() > 0.0
                else -> {
                    val text = raw.toString().trim()
                    val number = text.toDoubleOrNull()
                    if (number != null) {
                        number > 0.0
                    } else {
                        val upper = text.uppercase(Locale.US)
                        FAULT_TOKENS.any { upper.contains(it) }
                    }
                }
            }
            if (active) {
                val message = data.optString("alarmMessage").takeIf { it.isNotBlank() }
                    ?: "Station alarm"
                return SystemCondition.FAULT to message
            }
        }

        return SystemCondition.OK to null
    }

    /** Parses the timestamp SigenCloud attaches to the live sample, if the region sends one. */
    private fun parseReportedTimestamp(data: JSONObject): Long? {
        val now = System.currentTimeMillis()
        for (key in TIMESTAMP_KEYS) {
            val value = data.opt(key) ?: continue
            val millis = parseTimestampValue(value) ?: continue
            // Ignore values that cannot plausibly be "this sample": wrong units, a date-only
            // field, or a timezone mix-up. Falling back to the fetch time is safer than
            // permanently reporting the station as offline.
            if (abs(millis - now) <= PLAUSIBLE_SAMPLE_WINDOW_MS) {
                return millis
            }
        }
        return null
    }

    private fun parseTimestampValue(raw: Any): Long? {
        val epoch = when (raw) {
            is Number -> raw.toLong()
            is String -> {
                val text = raw.trim()
                if (text.isEmpty() || text.equals("null", true)) return null
                text.toLongOrNull() ?: TIMESTAMP_PATTERNS.firstNotNullOfOrNull { pattern ->
                    runCatching { SimpleDateFormat(pattern, Locale.US).parse(text)?.time }.getOrNull()
                } ?: return null
            }
            else -> return null
        }
        return when {
            epoch <= 0L -> null
            // SigenCloud uses seconds in some regions and milliseconds in others.
            epoch < 100_000_000_000L -> epoch * 1000L
            else -> epoch
        }
    }

    private fun executeRequest(
        region: SigenRegion,
        pathWithQuery: String,
        method: String,
        contentType: String,
        authHeader: String,
        body: String? = null
    ): JSONObject {
        val url = URL("${region.apiBaseUrl}$pathWithQuery")
        val pathOnly = pathWithQuery.substringBefore('?')
        val timestampUs = (System.currentTimeMillis() * 1000L).toString()
        val logId = UUID.nameUUIDFromBytes("$pathOnly$timestampUs".toByteArray(Charsets.UTF_8)).toString()

        val connection = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 10_000
            readTimeout = 15_000
            setRequestProperty("Accept", "application/json, text/plain, */*")
            setRequestProperty("Accept-Language", "en-US,en;q=0.9")
            setRequestProperty("User-Agent", WEB_APP_USER_AGENT)
            setRequestProperty("Content-Type", contentType)
            setRequestProperty("Authorization", authHeader)
            setRequestProperty("Origin", region.appOrigin)
            setRequestProperty("Referer", "${region.appOrigin}/")
            setRequestProperty("lang", "en_US")
            setRequestProperty("client-server", region.clientServer)
            setRequestProperty("AUTH-CLIENT-ID", "sigen")
            setRequestProperty("VERSION", "RELEASE")
            setRequestProperty("sg-v", WEB_APP_VERSION)
            setRequestProperty("sg-bui", WEB_APP_BUILD)
            setRequestProperty("sg-env", "1")
            setRequestProperty("sg-platform", "web")
            setRequestProperty("sg-pkg", WEB_APP_PACKAGE)
            setRequestProperty("sg-ts", timestampUs)
            setRequestProperty("sg-log-id", logId)
            setRequestProperty("sg-session", sessionId)
        }

        try {
            if (body != null) {
                connection.doOutput = true
                connection.outputStream.bufferedWriter(Charsets.UTF_8).use { it.write(body) }
            }

            val statusCode = connection.responseCode
            val stream = if (statusCode in 200..299) connection.inputStream else connection.errorStream
            val responseText = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()

            if (statusCode == 401) {
                throw AuthExpiredException("HTTP 401 Unauthorized")
            }
            if (statusCode !in 200..299) {
                throw IllegalStateException("HTTP $statusCode")
            }
            if (responseText.isBlank()) {
                throw IllegalStateException("Empty response from SigenCloud")
            }

            val json = JSONObject(responseText)
            val apiCode = json.optInt("code", -1)
            if (apiCode == 401) {
                throw AuthExpiredException(json.optString("msg", "Session expired"))
            }
            if (apiCode != 0) {
                val msg = json.optString("msg", "API error").ifBlank { "API error" }
                throw IllegalStateException("$msg (code $apiCode)")
            }
            return json
        } finally {
            connection.disconnect()
        }
    }

    private fun buildFormBody(params: Map<String, String>): String {
        return params.entries.joinToString("&") { (key, value) ->
            "${URLEncoder.encode(key, "UTF-8")}=${URLEncoder.encode(value, "UTF-8")}"
        }
    }

    private fun encryptPassword(plainPassword: String): String {
        val keyBytes = PASSWORD_AES_KEY.toByteArray(Charsets.UTF_8)
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(
            Cipher.ENCRYPT_MODE,
            SecretKeySpec(keyBytes, "AES"),
            IvParameterSpec(keyBytes)
        )
        val encrypted = cipher.doFinal(plainPassword.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(encrypted, Base64.NO_WRAP)
    }

    companion object {
        // Public OAuth client identifier ("sigen:sigen") and AES-128-CBC key used by SigenCloud web app.
        private const val BASIC_CLIENT_AUTH = "c2lnZW46c2lnZW4="
        private const val PASSWORD_AES_KEY = "sigensigensigenp"
        private const val WEB_APP_VERSION = "3.5.2"
        private const val WEB_APP_BUILD = "1"
        private const val WEB_APP_PACKAGE = "sigen_app"
        private const val WEB_APP_USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"

        // Status text fragments that indicate the station is not currently reporting.
        private val OFFLINE_TOKENS = listOf(
            "OFFLINE", "OFF-LINE", "DISCONNECT", "UNREACHABLE", "NOT ONLINE", "NO CONNECTION"
        )

        // Status text fragments that indicate an active fault, alarm or protection event.
        private val FAULT_TOKENS = listOf(
            "FAULT", "ALARM", "ERROR", "FAIL", "ABNORMAL", "WARNING", "PROTECT", "TRIP"
        )

        /** SigenCloud stations support up to 24 smart loads; the endpoint returns them together. */
        private const val MAX_SMART_LOADS = 24

        private val SMART_LOAD_NAME_KEYS = listOf("name", "title", "deviceName", "loadName")

        private val SMART_LOAD_SWITCH_KEYS = listOf("manualSwitch", "switchState", "onOff", "switchOn")

        private val NUMBER_PATTERN = Regex("[-+]?\\d+(?:\\.\\d+)?")
        private val DIAGNOSTIC_REDACT_KEYS = listOf(
            "password", "token", "serial", "deviceSn", "connectDeviceSn", "stationId",
            "email", "phone", "account", "userId", "macAddress", "smartLoadId"
        )

        /** Keeps the copied diagnostic short enough for clipboard/share targets. */
        private const val MAX_DIAGNOSTIC_CHARS = 12_000

        private val TIMESTAMP_KEYS = listOf(
            "lastUpdateTime", "updateTime", "lastReportTime", "reportTime",
            "collectTime", "dataTime", "timestamp", "time", "lastUpdate"
        )

        private val TIMESTAMP_PATTERNS = listOf(
            "yyyy-MM-dd HH:mm:ss",
            "yyyy-MM-dd HH:mm",
            "yyyy-MM-dd'T'HH:mm:ss",
            "yyyy-MM-dd'T'HH:mm:ss.SSS",
            "yyyy/MM/dd HH:mm:ss"
        )

        /** How far a reported sample timestamp may sit from "now" before it is treated as unreliable. */
        private const val PLAUSIBLE_SAMPLE_WINDOW_MS = 24L * 60L * 60L * 1000L
    }
}
