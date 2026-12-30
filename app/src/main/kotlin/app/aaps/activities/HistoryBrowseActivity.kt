package app.aaps.activities

import android.annotation.SuppressLint
import android.os.Bundle
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.RelativeLayout
import android.widget.TextView
import app.aaps.core.data.time.T
import app.aaps.core.graph.data.GraphViewWithCleanup
import app.aaps.core.interfaces.configuration.Config
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.overview.OverviewMenus
import app.aaps.core.interfaces.plugin.ActivePlugin
import app.aaps.core.interfaces.resources.ResourceHelper
import app.aaps.core.interfaces.rx.AapsSchedulers
import app.aaps.core.interfaces.rx.bus.RxBus
import app.aaps.core.interfaces.rx.events.EventAutosensCalculationFinished
import app.aaps.core.interfaces.rx.events.EventCustomCalculationFinished
import app.aaps.core.interfaces.rx.events.EventIobCalculationProgress
import app.aaps.core.interfaces.rx.events.EventRefreshOverview
import app.aaps.core.interfaces.rx.events.EventScale
import app.aaps.core.interfaces.rx.events.EventUpdateOverviewGraph
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.core.interfaces.utils.fabric.FabricPrivacy
import app.aaps.core.interfaces.workflow.CalculationWorkflow
import app.aaps.core.keys.UnitDoubleKey
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.core.ui.activities.TranslatedDaggerAppCompatActivity
import app.aaps.core.ui.extensions.toVisibility
import app.aaps.core.ui.extensions.toVisibilityKeepSpace
import app.aaps.databinding.ActivityHistorybrowseBinding
import app.aaps.plugins.main.general.overview.graphData.GraphData
import com.google.android.material.datepicker.MaterialDatePicker
import io.reactivex.rxjava3.disposables.CompositeDisposable
import io.reactivex.rxjava3.kotlin.plusAssign
import app.aaps.core.interfaces.db.PersistenceLayer
import com.jjoe64.graphview.series.DataPoint
import com.jjoe64.graphview.series.PointsGraphSeries
import java.util.Calendar
import java.util.GregorianCalendar
import java.util.Locale
import javax.inject.Inject
import javax.inject.Provider
import kotlin.math.min

class HistoryBrowseActivity : TranslatedDaggerAppCompatActivity() {

    @Inject lateinit var historyBrowserData: HistoryBrowserData
    @Inject lateinit var aapsSchedulers: AapsSchedulers
    @Inject lateinit var preferences: Preferences
    @Inject lateinit var activePlugin: ActivePlugin
    @Inject lateinit var profileFunction: app.aaps.core.interfaces.profile.ProfileFunction
    @Inject lateinit var config: Config
    @Inject lateinit var fabricPrivacy: FabricPrivacy
    @Inject lateinit var overviewMenus: OverviewMenus
    @Inject lateinit var dateUtil: DateUtil
    @Inject lateinit var calculationWorkflow: CalculationWorkflow
    @Inject lateinit var rxBus: RxBus
    @Inject lateinit var rh: ResourceHelper
    @Inject lateinit var aapsLogger: AAPSLogger
    @Inject lateinit var graphDataProvider: Provider<GraphData>
    @Inject lateinit var persistenceLayer: PersistenceLayer

    private val disposable = CompositeDisposable()

    private val secondaryGraphs = ArrayList<GraphViewWithCleanup>()
    private val secondaryGraphsLabel = ArrayList<TextView>()

    private var axisWidth: Int = 0
    private var rangeToDisplay = 24 // for graph
//    private var start: Long = 0

    private lateinit var binding: ActivityHistorybrowseBinding
    private var destroyed = false

    private fun showHistoryErrorDialog(where: String, t: Throwable) {
        val msg = "${t.javaClass.simpleName}: ${t.message}\n\n${t.stackTraceToString().take(800)}"
        try {
            val cm = getSystemService(android.content.Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
            cm?.setPrimaryClip(android.content.ClipData.newPlainText("AAPS_History_Error", "[$where] $msg"))
        } catch (_: Exception) {}
        try {
            if (::aapsLogger.isInitialized) aapsLogger.error(LTag.UI, "HistoryBrowseActivity error at $where", t)
            if (::fabricPrivacy.isInitialized) fabricPrivacy.logException(t)
        } catch (_: Exception) {}
        if (!isFinishing && !destroyed) {
            try {
                androidx.appcompat.app.AlertDialog.Builder(this)
                    .setTitle("History Browser Error ($where)")
                    .setMessage(msg)
                    .setPositiveButton("Close") { _, _ -> finish() }
                    .show()
            } catch (_: Exception) {
                finish()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        try {
            super.onCreate(savedInstanceState)
        } catch (t: Throwable) {
            showHistoryErrorDialog("super.onCreate", t)
            return
        }
        try {
            binding = ActivityHistorybrowseBinding.inflate(layoutInflater)
            setContentView(binding.root)

        title = rh.gs(app.aaps.plugins.main.R.string.nav_history_browser)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        supportActionBar?.setDisplayShowHomeEnabled(true)

        binding.left.setOnClickListener {
            val baseFrom = (historyBrowserData.overviewData.fromTime - 1000L).coerceAtLeast(0L)
            val cal = Calendar.getInstance().apply {
                timeInMillis = baseFrom
                set(Calendar.MILLISECOND, 0)
                set(Calendar.SECOND, 0)
            }
            val hour = cal[Calendar.HOUR_OF_DAY]
            val minute = cal[Calendar.MINUTE]
            cal[Calendar.MINUTE] = 0

            val nextStart = when (rangeToDisplay) {
                18 -> {
                    when {
                        hour > 6 || (hour == 6 && minute > 0) -> cal[Calendar.HOUR_OF_DAY] = 6
                        hour > 0 || (hour == 0 && minute > 0) -> cal[Calendar.HOUR_OF_DAY] = 0
                        else -> {
                            cal.add(Calendar.DAY_OF_YEAR, -1)
                            cal[Calendar.HOUR_OF_DAY] = 6
                        }
                    }
                    cal.timeInMillis
                }
                12 -> {
                    when {
                        hour > 12 || (hour == 12 && minute > 0) -> cal[Calendar.HOUR_OF_DAY] = 12
                        hour > 0 || (hour == 0 && minute > 0) -> cal[Calendar.HOUR_OF_DAY] = 0
                        else -> {
                            cal.add(Calendar.DAY_OF_YEAR, -1)
                            cal[Calendar.HOUR_OF_DAY] = 12
                        }
                    }
                    cal.timeInMillis
                }
                6 -> {
                    val prevSlot = if (hour % 6 == 0 && minute == 0) hour - 6 else (hour / 6) * 6
                    if (prevSlot >= 0) {
                        cal[Calendar.HOUR_OF_DAY] = prevSlot
                    } else {
                        cal.add(Calendar.DAY_OF_YEAR, -1)
                        cal[Calendar.HOUR_OF_DAY] = 18
                    }
                    cal.timeInMillis
                }
                else -> baseFrom - T.hours(rangeToDisplay.toLong()).msecs()
            }
            adjustTimeRange(nextStart)
            loadAll("onClickLeft")
        }
        binding.right.setOnClickListener {
            val baseFrom = (historyBrowserData.overviewData.fromTime - 1000L).coerceAtLeast(0L)
            val cal = Calendar.getInstance().apply {
                timeInMillis = baseFrom
                set(Calendar.MILLISECOND, 0)
                set(Calendar.SECOND, 0)
            }
            val hour = cal[Calendar.HOUR_OF_DAY]
            val minute = cal[Calendar.MINUTE]
            cal[Calendar.MINUTE] = 0

            val nextStart = when (rangeToDisplay) {
                18 -> {
                    if (hour < 6 || (hour == 6 && minute == 0 && false)) {
                        cal[Calendar.HOUR_OF_DAY] = 6
                    } else if (hour != 6 || minute > 0) {
                        cal[Calendar.HOUR_OF_DAY] = 6
                    } else {
                        cal.add(Calendar.DAY_OF_YEAR, 1)
                        cal[Calendar.HOUR_OF_DAY] = 0
                    }
                    cal.timeInMillis
                }
                12 -> {
                    if (hour < 12) {
                        cal[Calendar.HOUR_OF_DAY] = 12
                    } else {
                        cal.add(Calendar.DAY_OF_YEAR, 1)
                        cal[Calendar.HOUR_OF_DAY] = 0
                    }
                    cal.timeInMillis
                }
                6 -> {
                    val nextSlot = ((hour / 6) + 1) * 6
                    if (nextSlot < 24) {
                        cal[Calendar.HOUR_OF_DAY] = nextSlot
                    } else {
                        cal.add(Calendar.DAY_OF_YEAR, 1)
                        cal[Calendar.HOUR_OF_DAY] = 0
                    }
                    cal.timeInMillis
                }
                else -> baseFrom + T.hours(rangeToDisplay.toLong()).msecs()
            }
            adjustTimeRange(nextStart)
            loadAll("onClickRight")
        }
        binding.end.setOnClickListener {
            setTime(dateUtil.now())
            loadAll("onClickEnd")
        }
        binding.zoom.setOnClickListener {
            var hours = rangeToDisplay + 6
            hours = if (hours > 24) 6 else hours
            rxBus.send(EventScale(hours))
        }
        binding.zoom.setOnLongClickListener {
            Calendar.getInstance().also { calendar ->
                calendar.timeInMillis = historyBrowserData.overviewData.fromTime
                calendar[Calendar.MILLISECOND] = 0
                calendar[Calendar.SECOND] = 0
                calendar[Calendar.MINUTE] = 0
                calendar[Calendar.HOUR_OF_DAY] = 0
                setTime(calendar.timeInMillis)
            }
            loadAll("onLongClickZoom")
            true
        }
        binding.chartMenuButton.visibility = preferences.simpleMode.not().toVisibility()

        binding.date.setOnClickListener {
            MaterialDatePicker.Builder.datePicker()
                .setSelection(dateUtil.getTimestampWithCurrentTimeOfDay(historyBrowserData.overviewData.fromTime))
                .setTheme(app.aaps.core.ui.R.style.DatePicker)
                .build()
                .apply {
                    addOnPositiveButtonClickListener { selection ->
                        setTime(dateUtil.mergeUtcDateToTimestamp(historyBrowserData.overviewData.fromTime, selection))
                        binding.date.text = dateUtil.dateAndTimeString(historyBrowserData.overviewData.fromTime)
                        loadAll("onClickDate")
                    }
                }
                .show(supportFragmentManager, "history_date_picker")
        }

        axisWidth = when {
            resources.displayMetrics.densityDpi <= 120 -> 3
            resources.displayMetrics.densityDpi <= 160 -> 10
            resources.displayMetrics.densityDpi <= 320 -> 35
            resources.displayMetrics.densityDpi <= 420 -> 50
            resources.displayMetrics.densityDpi <= 560 -> 70
            else                                       -> 80
        }
        binding.bgGraph.gridLabelRenderer?.gridColor = rh.gac(this, app.aaps.core.ui.R.attr.graphGrid)
        binding.bgGraph.gridLabelRenderer?.reloadStyles()
        binding.bgGraph.gridLabelRenderer?.labelVerticalWidth = axisWidth

        overviewMenus.setupChartMenu(binding.chartMenuButton, binding.scaleButton)
        if (overviewMenus.setting.isEmpty()) overviewMenus.loadGraphConfig()
        prepareGraphsIfNeeded(overviewMenus.setting.size)
            savedInstanceState?.let { bundle ->
                rangeToDisplay = bundle.getInt("rangeToDisplay", 24).takeIf { it > 0 } ?: 24
                historyBrowserData.overviewData.fromTime = bundle.getLong("start", 0)
                historyBrowserData.overviewData.toTime = bundle.getLong("end", 0)
            }
        } catch (t: Throwable) {
            showHistoryErrorDialog("onCreate", t)
        }
    }

    override fun onPause() {
        super.onPause()
        disposable.clear()
        calculationWorkflow.stopCalculation(CalculationWorkflow.HISTORY_CALCULATION, "onPause")
    }

    @Synchronized
    override fun onDestroy() {
        destroyed = true
        binding.left.setOnClickListener(null)
        binding.right.setOnClickListener(null)
        binding.end.setOnClickListener(null)
        binding.zoom.setOnClickListener(null)
        binding.zoom.setOnLongClickListener(null)
        binding.date.setOnClickListener(null)
        secondaryGraphs.clear()
        secondaryGraphsLabel.clear()
        historyBrowserData.onDestroy()
        super.onDestroy()
    }

    override fun onResume() {
        super.onResume()
        disposable += rxBus
            .toObservable(EventAutosensCalculationFinished::class.java)
            .observeOn(aapsSchedulers.io)
            .subscribe({
                           // catch only events from iobCobCalculator
                           if (it.cause is EventCustomCalculationFinished)
                               refreshLoop("EventAutosensCalculationFinished")
                       }, fabricPrivacy::logException)
        disposable += rxBus
            .toObservable(EventIobCalculationProgress::class.java)
            .observeOn(aapsSchedulers.main)
            .subscribe({ updateCalcProgress(it.finalPercent) }, fabricPrivacy::logException)
        disposable += rxBus
            .toObservable(EventUpdateOverviewGraph::class.java)
            .observeOn(aapsSchedulers.main)
            .subscribe({ updateGUI("EventRefreshOverview") }, fabricPrivacy::logException)
        disposable += rxBus
            .toObservable(EventRefreshOverview::class.java)
            .observeOn(aapsSchedulers.main)
            .subscribe({ updateGUI("EventRefreshOverview") }, fabricPrivacy::logException)
        disposable += rxBus
            .toObservable(EventScale::class.java)
            .observeOn(aapsSchedulers.main)
            .subscribe({
                           rangeToDisplay = it.hours
                           setTime(historyBrowserData.overviewData.fromTime)
                           loadAll("rangeChange")
                       }, fabricPrivacy::logException)
        try {
            updateCalcProgress(100)
            if (historyBrowserData.overviewData.fromTime == 0L) {
                setTime(dateUtil.now())
            }
            updateGUI("onResume_init")
            loadAll("onResume")
        } catch (t: Throwable) {
            showHistoryErrorDialog("onResume", t)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt("rangeToDisplay", rangeToDisplay)
        outState.putLong("start", historyBrowserData.overviewData.fromTime)
        outState.putLong("end", historyBrowserData.overviewData.toTime)
    }

    private fun prepareGraphsIfNeeded(numOfGraphs: Int) {
        if ((numOfGraphs - 1).coerceAtLeast(0) != secondaryGraphs.size) {
            //aapsLogger.debug("New secondary graph count ${numOfGraphs-1}")
            // rebuild needed
            secondaryGraphs.clear()
            secondaryGraphsLabel.clear()
            binding.secondaryGraphs.removeAllViews()
            (1 until numOfGraphs).forEach { i ->
                val relativeLayout = RelativeLayout(this)
                relativeLayout.layoutParams = RelativeLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)

                val graph = GraphViewWithCleanup(this)
                graph.layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, rh.dpToPx(100)).also { it.setMargins(0, rh.dpToPx(15), 0, rh.dpToPx(10)) }
                graph.gridLabelRenderer?.gridColor = rh.gac(app.aaps.core.ui.R.attr.graphGrid)
                graph.gridLabelRenderer?.reloadStyles()
                graph.gridLabelRenderer?.isHorizontalLabelsVisible = false
                graph.gridLabelRenderer?.labelVerticalWidth = axisWidth
                graph.gridLabelRenderer?.numVerticalLabels = 3
                graph.viewport.backgroundColor = rh.gac(this, app.aaps.core.ui.R.attr.viewPortBackgroundColor)
                relativeLayout.addView(graph)

                val label = TextView(this)
                val layoutParams = RelativeLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).also { it.setMargins(rh.dpToPx(30), rh.dpToPx(25), 0, 0) }
                layoutParams.addRule(RelativeLayout.ALIGN_PARENT_TOP)
                layoutParams.addRule(RelativeLayout.ALIGN_PARENT_LEFT)
                label.layoutParams = layoutParams
                relativeLayout.addView(label)
                secondaryGraphsLabel.add(label)

                binding.secondaryGraphs.addView(relativeLayout)
                secondaryGraphs.add(graph)
            }
        }
    }

    @Suppress("SameParameterValue")
    private fun loadAll(from: String) {
        updateDate()
        runCalculation(from)
    }

    private fun setTime(start: Long) {
        GregorianCalendar().also { calendar ->
            calendar.timeInMillis = start
            calendar[Calendar.MILLISECOND] = 0
            calendar[Calendar.SECOND] = 0
            calendar[Calendar.MINUTE] = 0
            if (rangeToDisplay >= 24) {
                calendar[Calendar.HOUR_OF_DAY] = 0
            } else if (rangeToDisplay == 18) {
                calendar[Calendar.HOUR_OF_DAY] = if (calendar[Calendar.HOUR_OF_DAY] >= 6) 6 else 0
            }
            adjustTimeRange(calendar.timeInMillis)
        }
    }

    private fun adjustTimeRange(start: Long) {
        historyBrowserData.overviewData.fromTime = start + 1000 // avoid wrong rounding without shifting minutes
        historyBrowserData.overviewData.toTime =
            historyBrowserData.overviewData.fromTime +
            T.hours(rangeToDisplay.toLong()).msecs()
        historyBrowserData.overviewData.endTime = historyBrowserData.overviewData.toTime
    }

    private fun runCalculation(from: String) {
        calculationWorkflow.runCalculation(
            job = CalculationWorkflow.HISTORY_CALCULATION,
            iobCobCalculator = historyBrowserData.iobCobCalculator,
            overviewData = historyBrowserData.overviewData,
            reason = from,
            end = historyBrowserData.overviewData.toTime,
            bgDataReload = true,
            cause = EventCustomCalculationFinished()
        )
    }

    @Volatile
    var runningRefresh = false

    @Suppress("SameParameterValue")
    private fun refreshLoop(from: String) {
        if (runningRefresh) return
        runningRefresh = true
        rxBus.send(EventRefreshOverview(from))
        aapsLogger.debug(LTag.UI, "refreshLoop finished")
        runningRefresh = false
    }

    private fun updateDate() {
        binding.date.text = dateUtil.dateAndTimeString(historyBrowserData.overviewData.fromTime)
        binding.zoom.text = rangeToDisplay.toString()
    }

    @SuppressLint("SetTextI18n")
    fun updateGUI(from: String) {
        if (!::binding.isInitialized || destroyed) return
        try {
            aapsLogger.debug(LTag.UI, "updateGui $from")

            updateDate()
        binding.scaleButton.text = overviewMenus.scaleString(rangeToDisplay)
        val pump = activePlugin.activePump
        val graphData = graphDataProvider.get().with(binding.bgGraph, historyBrowserData.overviewData)
        if (overviewMenus.setting.isEmpty()) overviewMenus.loadGraphConfig()
        val menuChartSettings = overviewMenus.setting
        if (menuChartSettings.isEmpty()) return
        val activeProfile = profileFunction.getProfile()
        val lowMark = activeProfile?.getTargetLowMgdl() ?: preferences.get(UnitDoubleKey.OverviewLowMark)
        val highMark = activeProfile?.getTargetHighMgdl() ?: preferences.get(UnitDoubleKey.OverviewHighMark)
        graphData.addInRangeArea(
            historyBrowserData.overviewData.fromTime, historyBrowserData.overviewData.endTime,
            lowMark,
            highMark
        )
        val mainFlags = menuChartSettings.firstOrNull()
        val showTreat = mainFlags?.getOrNull(OverviewMenus.CharType.TREAT.ordinal) ?: true
        val showAct = mainFlags?.getOrNull(OverviewMenus.CharType.ACT.ordinal) ?: false
        val showBas = mainFlags?.getOrNull(OverviewMenus.CharType.BAS.ordinal) ?: false

        graphData.addBgReadings(true, this)
        graphData.addTreatments(this)
        graphData.addEps(this, 0.95)
        if (showTreat)
            graphData.addTherapyEvents()
        if (showAct)
            graphData.addActivity(0.8)
        if (pump.pumpDescription.isTempBasalCapable && showBas)
            graphData.addBasals()
        graphData.addTargetLine()
        graphData.addNowLine(dateUtil.now())

        // 持効型（Lantus / Tresiba）専用オレンジ三角マーカー＋ラベル描画
        addMdiBasalMarkersToHistoryGraph(
            historyBrowserData.overviewData.fromTime,
            historyBrowserData.overviewData.endTime
        )

        // set manual x bounds to have nice steps
        graphData.setNumVerticalLabels()
        graphData.formatAxis(historyBrowserData.overviewData.fromTime, historyBrowserData.overviewData.endTime)

        graphData.performUpdate()

        // 2nd graphs
        prepareGraphsIfNeeded(menuChartSettings.size)
        val secondaryGraphsData: ArrayList<GraphData> = ArrayList()

        val now = System.currentTimeMillis()
        val secondaryCount = min(secondaryGraphs.size, (menuChartSettings.size - 1).coerceAtLeast(0))
        fun subFlag(g: Int, type: OverviewMenus.CharType): Boolean =
            menuChartSettings.getOrNull(g + 1)?.getOrNull(type.ordinal) ?: false

        for (g in 0 until secondaryCount) {
            val secondGraphData = graphDataProvider.get().with(secondaryGraphs[g], historyBrowserData.overviewData)
            var useABSForScale = false
            var useIobForScale = false
            var useCobForScale = false
            var useDevForScale = false
            var useRatioForScale = false
            var useVarSensForScale = false
            var useDSForScale = false
            var useBGIForScale = false
            var useHRForScale = false
            var useSTEPSForScale = false
            when {
                subFlag(g, OverviewMenus.CharType.ABS)      -> useABSForScale = true
                subFlag(g, OverviewMenus.CharType.IOB)      -> useIobForScale = true
                subFlag(g, OverviewMenus.CharType.COB)      -> useCobForScale = true
                subFlag(g, OverviewMenus.CharType.DEV)      -> useDevForScale = true
                subFlag(g, OverviewMenus.CharType.BGI)      -> useBGIForScale = true
                subFlag(g, OverviewMenus.CharType.SEN)      -> useRatioForScale = true
                subFlag(g, OverviewMenus.CharType.VAR_SEN)  -> useVarSensForScale = true
                subFlag(g, OverviewMenus.CharType.DEVSLOPE) -> useDSForScale = true
                subFlag(g, OverviewMenus.CharType.HR)       -> useHRForScale = true
                subFlag(g, OverviewMenus.CharType.STEPS)    -> useSTEPSForScale = true
            }
            val alignDevBgiScale = subFlag(g, OverviewMenus.CharType.DEV) && subFlag(g, OverviewMenus.CharType.BGI)

            if (subFlag(g, OverviewMenus.CharType.ABS)) secondGraphData.addAbsIob(useABSForScale, 1.0)
            if (subFlag(g, OverviewMenus.CharType.IOB)) secondGraphData.addIob(useIobForScale, 1.0)
            if (subFlag(g, OverviewMenus.CharType.COB)) secondGraphData.addCob(useCobForScale, if (useCobForScale) 1.0 else 0.5)
            if (subFlag(g, OverviewMenus.CharType.DEV)) secondGraphData.addDeviations(useDevForScale, 1.0)
            if (subFlag(g, OverviewMenus.CharType.BGI)) secondGraphData.addMinusBGI(useBGIForScale, if (alignDevBgiScale) 1.0 else 0.8)
            if (subFlag(g, OverviewMenus.CharType.SEN)) secondGraphData.addRatio(useRatioForScale, if (useRatioForScale) 1.0 else 0.8)
            if (subFlag(g, OverviewMenus.CharType.VAR_SEN)) secondGraphData.addVarSens(useVarSensForScale, if (useVarSensForScale) 1.0 else 0.8)
            if (subFlag(g, OverviewMenus.CharType.DEVSLOPE) && config.isDev()) secondGraphData.addDeviationSlope(useDSForScale, 1.0)
            if (subFlag(g, OverviewMenus.CharType.HR) && config.isDev()) secondGraphData.addHeartRate(useHRForScale, 1.0)
            if (subFlag(g, OverviewMenus.CharType.STEPS) && config.isDev()) secondGraphData.addSteps(useSTEPSForScale, 1.0)
            // set manual x bounds to have nice steps
            secondGraphData.formatAxis(historyBrowserData.overviewData.fromTime, historyBrowserData.overviewData.endTime)
            secondGraphData.addNowLine(now)
            secondaryGraphsData.add(secondGraphData)
        }
        for (g in 0 until secondaryCount) {
            secondaryGraphsLabel[g].text = overviewMenus.enabledTypes(g + 1)
            secondaryGraphs[g].visibility = (
                subFlag(g, OverviewMenus.CharType.ABS) ||
                    subFlag(g, OverviewMenus.CharType.IOB) ||
                    subFlag(g, OverviewMenus.CharType.COB) ||
                    subFlag(g, OverviewMenus.CharType.DEV) ||
                    subFlag(g, OverviewMenus.CharType.BGI) ||
                    subFlag(g, OverviewMenus.CharType.SEN) ||
                    subFlag(g, OverviewMenus.CharType.VAR_SEN) ||
                    subFlag(g, OverviewMenus.CharType.DEVSLOPE) ||
                    subFlag(g, OverviewMenus.CharType.HR) ||
                    subFlag(g, OverviewMenus.CharType.STEPS)
                ).toVisibility()
            secondaryGraphsData[g].performUpdate()
        }
        } catch (t: Throwable) {
            showHistoryErrorDialog("updateGUI:$from", t)
        }
    }

    private fun updateCalcProgress(percent: Int) {
        binding.progressBar.visibility = (percent != 100).toVisibilityKeepSpace()
        binding.progressBar.progress = percent
    }

    private fun addMdiBasalMarkersToHistoryGraph(fromTime: Long, toTime: Long) {
        try {
            val rawBoluses: Any? = persistenceLayer.getBolusesFromTimeToTime(fromTime, toTime, true)
            val boluses = when (rawBoluses) {
                is List<*> -> rawBoluses.filterIsInstance<app.aaps.core.data.model.BS>()
                is io.reactivex.rxjava3.core.Single<*> ->
                    (rawBoluses.blockingGet() as? List<*>)?.filterIsInstance<app.aaps.core.data.model.BS>() ?: emptyList()
                else -> emptyList()
            }
            val basalItems = boluses.filter { b ->
                val notes = b.notes ?: ""
                b.isValid && b.amount > 0.0 && (
                    notes.contains("Lantus", ignoreCase = true) ||
                        notes.contains("Tresiba", ignoreCase = true)
                    )
            }.sortedBy { it.timestamp }

            if (basalItems.isEmpty()) return

            val orangeColor = android.graphics.Color.parseColor("#FF7043")
            val pts = basalItems.map { DataPoint(it.timestamp.toDouble(), 14.0) }.toTypedArray()
            val series = PointsGraphSeries(pts).apply {
                color = orangeColor
                setCustomShape { canvas, paint, x, y, _ ->
                    val oldStyle = paint.style
                    val oldColor = paint.color
                    val oldTextSize = paint.textSize
                    paint.style = android.graphics.Paint.Style.FILL
                    paint.color = orangeColor
                    val r = rh.dpToPx(6).toFloat()
                    val path = android.graphics.Path().apply {
                        moveTo(x, y - r)
                        lineTo(x - r, y + r * 0.8f)
                        lineTo(x + r, y + r * 0.8f)
                        close()
                    }
                    canvas.drawPath(path, paint)

                    val idx = pts.indexOfFirst { kotlin.math.abs(it.x - x) < 1.0 }
                    val item = basalItems.minByOrNull { kotlin.math.abs(binding.bgGraph.viewport.minX + (it.timestamp - binding.bgGraph.viewport.minX) - it.timestamp) }
                    val matched = basalItems.getOrNull(
                        pts.indices.minByOrNull { i ->
                            val px = binding.bgGraph.graphContentLeft +
                                ((pts[i].x - binding.bgGraph.viewport.minX) /
                                    (binding.bgGraph.viewport.maxX - binding.bgGraph.viewport.minX).coerceAtLeast(1.0)) *
                                binding.bgGraph.graphContentWidth
                            kotlin.math.abs(px - x)
                        } ?: 0
                    )
                    if (matched != null) {
                        val prefix = if ((matched.notes ?: "").contains("Tresiba", ignoreCase = true)) "Tre" else "Lan"
                        val amtStr = if (matched.amount % 1.0 == 0.0) {
                            String.format(Locale.US, "%.0f", matched.amount)
                        } else {
                            String.format(Locale.US, "%.1f", matched.amount)
                        }
                        paint.textSize = rh.dpToPx(10).toFloat()
                        paint.textAlign = android.graphics.Paint.Align.RIGHT
                        canvas.drawText("$prefix:${amtStr}U", x - r - 4f, y + r * 0.5f, paint)
                        paint.textAlign = android.graphics.Paint.Align.LEFT
                    }
                    paint.style = oldStyle
                    paint.color = oldColor
                    paint.textSize = oldTextSize
                }
            }
            binding.bgGraph.addSeries(series)
        } catch (e: Exception) {
            aapsLogger.warn(LTag.UI, "addMdiBasalMarkersToHistoryGraph error: ${e.message}")
        }
    }
}
