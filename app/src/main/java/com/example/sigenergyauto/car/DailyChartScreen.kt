package com.example.sigenergyauto.car

import android.annotation.SuppressLint
import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.ActionStrip
import androidx.car.app.model.CarIcon
import androidx.car.app.model.MessageTemplate
import androidx.car.app.model.Pane
import androidx.car.app.model.PaneTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.Template
import androidx.core.graphics.drawable.IconCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.example.sigenergyauto.data.DailyMetricChart
import com.example.sigenergyauto.data.EnergyRepository
import com.example.sigenergyauto.data.MetricType
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Displays today's time-series chart and summary metrics for a selected Sigenergy card.
 */
class DailyChartScreen(
    carContext: CarContext,
    private val repository: EnergyRepository,
    private val metric: MetricType
) : Screen(carContext), DefaultLifecycleObserver {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var chart: DailyMetricChart? = null
    private var errorMessage: String? = null
    private var isLoading = true

    init {
        lifecycle.addObserver(this)
    }

    override fun onStart(owner: LifecycleOwner) {
        loadChart()
    }

    override fun onDestroy(owner: LifecycleOwner) {
        scope.cancel()
    }

    private fun loadChart() {
        isLoading = true
        invalidate()
        scope.launch {
            runCatching { repository.fetchDailyChart(metric) }
                .onSuccess {
                    chart = it
                    errorMessage = null
                }
                .onFailure {
                    errorMessage = it.message ?: "Unable to load ${metric.title} graph"
                }
            isLoading = false
            invalidate()
        }
    }

    @SuppressLint("UnsafeOptInUsageError")
    override fun onGetTemplate(): Template {
        val title = chart?.title ?: "${metric.title} Today"

        if (isLoading && chart == null) {
            val loadingPane = Pane.Builder()
                .setLoading(true)
                .build()
            return PaneTemplate.Builder(loadingPane)
                .setTitle(title)
                .setHeaderAction(Action.BACK)
                .build()
        }

        val currentChart = chart
        if (currentChart == null) {
            return MessageTemplate.Builder(errorMessage ?: "No data available for today.")
                .setTitle(title)
                .setHeaderAction(Action.BACK)
                .addAction(
                    Action.Builder()
                        .setTitle("Retry")
                        .setOnClickListener { loadChart() }
                        .build()
                )
                .build()
        }

        val bitmap = ChartRenderer.render(currentChart)
        val chartIcon = CarIcon.Builder(IconCompat.createWithBitmap(bitmap)).build()

        if (carContext.carAppApiLevel < 4) {
            val summaryText = currentChart.summaryRows.joinToString("\n") { "${it.first}: ${it.second}" }
            return MessageTemplate.Builder(summaryText.ifBlank { title })
                .setTitle(title)
                .setHeaderAction(Action.BACK)
                .setIcon(chartIcon)
                .addAction(
                    Action.Builder()
                        .setTitle("Refresh")
                        .setOnClickListener { loadChart() }
                        .build()
                )
                .build()
        }

        val paneBuilder = Pane.Builder()
            .setImage(chartIcon)

        val rows = currentChart.summaryRows.take(3)
        if (rows.isEmpty()) {
            paneBuilder.addRow(Row.Builder().setTitle(title).build())
        } else {
            rows.forEach { (label, value) ->
                paneBuilder.addRow(
                    Row.Builder()
                        .setTitle(label)
                        .addText(value)
                        .build()
                )
            }
        }

        val refreshAction = Action.Builder()
            .setTitle("Refresh")
            .setOnClickListener { loadChart() }
            .build()

        return PaneTemplate.Builder(paneBuilder.build())
            .setTitle(title)
            .setHeaderAction(Action.BACK)
            .setActionStrip(ActionStrip.Builder().addAction(refreshAction).build())
            .build()
    }
}
