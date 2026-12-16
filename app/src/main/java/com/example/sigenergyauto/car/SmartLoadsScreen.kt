package com.example.sigenergyauto.car

import android.annotation.SuppressLint
import android.graphics.Color
import androidx.annotation.DrawableRes
import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.ActionStrip
import androidx.car.app.model.CarColor
import androidx.car.app.model.CarIcon
import androidx.car.app.model.MessageTemplate
import androidx.car.app.model.Pane
import androidx.car.app.model.PaneTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.Template
import androidx.core.graphics.drawable.IconCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.example.sigenergyauto.R
import com.example.sigenergyauto.data.EnergyRepository
import com.example.sigenergyauto.data.NotSignedInException
import com.example.sigenergyauto.data.SmartLoad
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * Read-only view of the station's smart loads: what is running, how much power it is drawing
 * and how much it has used today. Tapping a row does nothing, so the screen is safe to use
 * while driving.
 */
class SmartLoadsScreen(
    carContext: CarContext,
    private val repository: EnergyRepository
) : Screen(carContext), DefaultLifecycleObserver {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var loads: List<SmartLoad>? = null
    private var pageIndex = 0
    private var errorMessage: String? = null
    private var isLoading = true

    private val accentOn = Color.rgb(46, 230, 197)
    private val accentOff = Color.rgb(122, 135, 152)

    init {
        lifecycle.addObserver(this)
    }

    override fun onStart(owner: LifecycleOwner) {
        load()
    }

    override fun onDestroy(owner: LifecycleOwner) {
        scope.cancel()
    }

    private fun load() {
        isLoading = true
        invalidate()
        scope.launch {
            runCatching { repository.fetchSmartLoads() }
                .onSuccess {
                    loads = it
                    pageIndex = 0
                    errorMessage = null
                }
                .onFailure {
                    val raw = it.message?.trim().orEmpty()
                    errorMessage = when {
                        it is NotSignedInException ->
                            "Open Sigenergy Auto on your phone and sign in with your SigenCloud account."
                        raw.startsWith("HTTP") -> "SigenCloud didn't return smart loads ($raw)."
                        raw.isNotBlank() -> raw
                        else -> "Unable to read smart loads"
                    }
                }
            isLoading = false
            invalidate()
        }
    }

    private fun carIcon(@DrawableRes resId: Int, accent: Int): CarIcon {
        return CarIcon.Builder(IconCompat.createWithResource(carContext, resId))
            .setTint(CarColor.createCustom(accent, accent))
            .build()
    }

    @SuppressLint("UnsafeOptInUsageError")
    override fun onGetTemplate(): Template {
        val current = loads
        val running = current?.count { it.isOn } ?: 0
        val pageCount = current?.let { (it.size + MAX_ROWS_PER_PAGE - 1) / MAX_ROWS_PER_PAGE } ?: 1
        val title = buildString {
            append(if (current.isNullOrEmpty()) "Smart Loads" else "Smart Loads • $running running")
            if (pageCount > 1) append(" • ${pageIndex + 1}/$pageCount")
        }

        if (isLoading && current == null) {
            return PaneTemplate.Builder(Pane.Builder().setLoading(true).build())
                .setTitle("Smart Loads")
                .setHeaderAction(Action.BACK)
                .build()
        }

        val problem = when {
            current == null -> errorMessage ?: "Unable to read smart loads"
            current.isEmpty() ->
                "No smart loads are set up on this station. Add one in the mySigen app and it will appear here."
            else -> null
        }

        if (problem != null) {
            return MessageTemplate.Builder(problem)
                .setTitle("Smart Loads")
                .setHeaderAction(Action.BACK)
                .setIcon(carIcon(R.drawable.ic_smart_load, accentOff))
                .addAction(
                    Action.Builder()
                        .setTitle("Retry")
                        .setOnClickListener { load() }
                        .build()
                )
                .build()
        }

        val pane = Pane.Builder()
        current.orEmpty()
            .drop(pageIndex * MAX_ROWS_PER_PAGE)
            .take(MAX_ROWS_PER_PAGE)
            .forEach { load ->
            val row = Row.Builder()
                .setTitle(load.name)
                .addText(statusLine(load))
            load.todayKwh?.takeIf { it > 0.0 }?.let {
                row.addText(String.format(Locale.US, "%.1f kWh today", it))
            }
            if (carContext.carAppApiLevel >= 2) {
                row.setImage(carIcon(R.drawable.ic_smart_load, if (load.isOn) accentOn else accentOff))
            }
            pane.addRow(row.build())
        }

        val refreshAction = Action.Builder()
            .setIcon(carIcon(R.drawable.ic_refresh, accentOn))
            .setOnClickListener { load() }
            .build()

        val actionStrip = ActionStrip.Builder()
        if (pageCount > 1) {
            actionStrip.addAction(
                Action.Builder()
                    .setTitle("Next Page")
                    .setOnClickListener {
                        pageIndex = (pageIndex + 1) % pageCount
                        invalidate()
                    }
                    .build()
            )
        }
        actionStrip.addAction(refreshAction)

        return PaneTemplate.Builder(pane.build())
            .setTitle(title)
            .setHeaderAction(Action.BACK)
            .setActionStrip(actionStrip.build())
            .build()
    }

    private companion object {
        const val MAX_ROWS_PER_PAGE = 4
    }

    private fun statusLine(load: SmartLoad): String {
        val state = if (load.isOn) "Running" else "Idle"
        val power = load.powerLabel?.takeIf { it.isNotBlank() }
        return if (load.isOn && power != null) "$state • $power" else state
    }
}
