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
            setupTreatmentSearchPanel()
        } catch (t: Throwable) {
            showHistoryErrorDialog("onCreate", t)
        }
    }

    private fun setupTreatmentSearchPanel() {
        val rootVg = binding.root as? ViewGroup ?: return
        if (rootVg.findViewWithTag<android.view.View>("mdi_history_search_panel") != null) return

        data class HistEntry(val ts: Long, val type: String, val title: String, val detail: String)
        var selectedFilter = "All"
        val allEntries = ArrayList<HistEntry>()

        val panel = LinearLayout(this).apply {
            tag = "mdi_history_search_panel"
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(android.graphics.Color.parseColor("#141920"))
            setPadding(rh.dpToPx(12), rh.dpToPx(14), rh.dpToPx(12), rh.dpToPx(14))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        val searchRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(android.graphics.Color.parseColor("#1E242B"))
                cornerRadius = rh.dpToPx(8).toFloat()
                setStroke(rh.dpToPx(1), android.graphics.Color.parseColor("#38444D"))
            }
            setPadding(rh.dpToPx(10), 0, rh.dpToPx(6), 0)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, rh.dpToPx(38))
        }
        val searchEt = android.widget.EditText(this).apply {
            hint = "Search notes, site, carbs, insulin... (Tap item → Graph)"
            setHintTextColor(android.graphics.Color.parseColor("#8899A6"))
            setTextColor(android.graphics.Color.WHITE)
            textSize = 13.5f
            isSingleLine = true
            background = null
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val clearBtn = TextView(this).apply {
            text = "✕"
            textSize = 15f
            setTextColor(android.graphics.Color.parseColor("#B0BEC5"))
            gravity = android.view.Gravity.CENTER
            visibility = android.view.View.GONE
            layoutParams = LinearLayout.LayoutParams(rh.dpToPx(32), rh.dpToPx(32))
            setOnClickListener { searchEt.setText("") }
        }
        searchRow.addView(searchEt)
        searchRow.addView(clearBtn)

        val chipRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = rh.dpToPx(6) }
        }
        val countTv = TextView(this).apply {
            textSize = 12f
            setTextColor(android.graphics.Color.parseColor("#B0BEC5"))
            gravity = android.view.Gravity.END
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val chipButtons = LinkedHashMap<String, TextView>()
        val filterTypes = listOf("All", "Bolus", "Basal", "Carbs")

        val resultListView = android.widget.ListView(this).apply {
            divider = android.graphics.drawable.ColorDrawable(android.graphics.Color.parseColor("#2A323D"))
            dividerHeight = rh.dpToPx(1)
            visibility = android.view.View.GONE
            isNestedScrollingEnabled = true
            isFastScrollEnabled = true
            isFastScrollAlwaysVisible = true
            setOnTouchListener { v, event ->
                when (event.action) {
                    android.view.MotionEvent.ACTION_DOWN,
                    android.view.MotionEvent.ACTION_MOVE -> v.parent?.requestDisallowInterceptTouchEvent(true)
                    android.view.MotionEvent.ACTION_UP,
                    android.view.MotionEvent.ACTION_CANCEL -> v.parent?.requestDisallowInterceptTouchEvent(false)
                }
                false
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                rh.dpToPx(230)
            ).apply { topMargin = rh.dpToPx(8) }
        }

        val dtFmt = java.text.SimpleDateFormat("MM/dd HH:mm", Locale.getDefault())
        var filteredItems: List<HistEntry> = emptyList()

        fun refreshSearchResults() {
            val q = searchEt.text?.toString()?.trim()?.lowercase(Locale.getDefault()) ?: ""
            clearBtn.visibility = if (q.isEmpty()) android.view.View.GONE else android.view.View.VISIBLE

            for ((typeKey, tv) in chipButtons) {
                val isSel = (typeKey == selectedFilter)
                tv.setTextColor(if (isSel) android.graphics.Color.BLACK else android.graphics.Color.WHITE)
                tv.background = android.graphics.drawable.GradientDrawable().apply {
                    setColor(if (isSel) android.graphics.Color.parseColor("#29B6F6") else android.graphics.Color.parseColor("#1E242B"))
                    setStroke(rh.dpToPx(1), android.graphics.Color.parseColor("#29B6F6"))
                    cornerRadius = rh.dpToPx(14).toFloat()
                }
            }

            if (q.isEmpty() && selectedFilter == "All") {
                resultListView.visibility = android.view.View.GONE
                countTv.text = "Filter or search (${allEntries.size})"
                return
            }

            filteredItems = allEntries.filter { item ->
                val matchType = (selectedFilter == "All" || item.type == selectedFilter)
                val matchQuery = q.isEmpty() ||
                    item.title.lowercase(Locale.getDefault()).contains(q) ||
                    item.detail.lowercase(Locale.getDefault()).contains(q)
                matchType && matchQuery
            }
            countTv.text = "${filteredItems.size} item(s)"
            resultListView.visibility = if (filteredItems.isEmpty()) android.view.View.GONE else android.view.View.VISIBLE

            val labels = filteredItems.map { item ->
                "${dtFmt.format(java.util.Date(item.ts))}  [${item.type}] ${item.title}  ${item.detail}".trim()
            }
            resultListView.adapter = object : android.widget.ArrayAdapter<String>(this, android.R.layout.simple_list_item_1, labels) {
                override fun getView(position: Int, convertView: android.view.View?, parent: ViewGroup): android.view.View {
                    val v = super.getView(position, convertView, parent)
                    (v as? TextView)?.apply {
                        textSize = 13f
                        setTextColor(android.graphics.Color.WHITE)
                        setPadding(rh.dpToPx(6), rh.dpToPx(6), rh.dpToPx(6), rh.dpToPx(6))
                    }
                    return v
                }
            }
        }
        for (fType in filterTypes) {
            val chip = TextView(this).apply {
                text = fType
                textSize = 12f
                setTypeface(null, android.graphics.Typeface.BOLD)
                gravity = android.view.Gravity.CENTER
                setPadding(rh.dpToPx(10), rh.dpToPx(4), rh.dpToPx(10), rh.dpToPx(4))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = rh.dpToPx(6) }
                setOnClickListener {
                    selectedFilter = fType
                    refreshSearchResults()
                }
            }
            chipButtons[fType] = chip
            chipRow.addView(chip)
        }
        chipRow.addView(countTv)

        resultListView.setOnItemClickListener { _, _, pos, _ ->
            val target = filteredItems.getOrNull(pos) ?: return@setOnItemClickListener
            getSharedPreferences("mdi_graph_prefs", android.content.Context.MODE_PRIVATE)
                .edit()
                .putLong("mdi_jump_to_ts", target.ts)
                .apply()
            finish()
        }

        searchEt.addTextChangedListener(object : android.text.TextWatcher {
            override fun afterTextChanged(s: android.text.Editable?) { refreshSearchResults() }
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
        })

        panel.addView(searchRow)
        panel.addView(chipRow)
        panel.addView(resultListView)
        (rootVg.getChildAt(0) as? ViewGroup)?.addView(panel, 0) ?: rootVg.addView(panel, 0)

        Thread {
            try {
                val nowMs = dateUtil.now()
                val fromMs = nowMs - 90L * 24L * 3600_000L
                val loaded = ArrayList<HistEntry>()

                val rawB: Any? = persistenceLayer.getBolusesFromTimeToTime(fromMs, nowMs, true)
                val bList = when (rawB) {
                    is List<*> -> rawB.filterIsInstance<app.aaps.core.data.model.BS>()
                    is io.reactivex.rxjava3.core.Single<*> -> (rawB.blockingGet() as? List<*>)?.filterIsInstance<app.aaps.core.data.model.BS>() ?: emptyList()
                    else -> emptyList()
                }
                for (b in bList) {
                    if (b.amount > 0.0) {
                        val lbl = b.icfg?.insulinLabel?.takeIf { it.isNotBlank() } ?: "Bolus"
                        val noteClean = (b.notes ?: "").replace(Regex("""#mix_\d+"""), "").replace("(MDI)", "").trim()
                        loaded.add(HistEntry(b.timestamp, "Bolus", "$lbl ${String.format(Locale.US, "%.1f", b.amount)}U", noteClean))
                    }
                }

                val cList = persistenceLayer.getCarbsFromTimeToTimeExpanded(fromMs, nowMs, true)
                for (c in cList) {
                    if (c.amount > 0.0) {
                        loaded.add(HistEntry(c.timestamp, "Carbs", "${c.amount.toInt()}g", (c.notes ?: "").trim()))
                    }
                }

                for (m in persistenceLayer.javaClass.methods) {
                    val pTypes = m.parameterTypes
                    val isLong0 = pTypes.isNotEmpty() && (pTypes[0] == Long::class.javaPrimitiveType || pTypes[0] == java.lang.Long::class.java)
                    val isLong1 = pTypes.size >= 2 && (pTypes[1] == Long::class.javaPrimitiveType || pTypes[1] == java.lang.Long::class.java)
                    if (m.name.contains("TherapyEvent", ignoreCase = true) && isLong0 && isLong1) {
                        val rawRes = when (pTypes.size) {
                            2 -> m.invoke(persistenceLayer, fromMs, nowMs)
                            3 -> if (pTypes[2] == Boolean::class.javaPrimitiveType || pTypes[2] == java.lang.Boolean::class.java) m.invoke(persistenceLayer, fromMs, nowMs, false) else null
                            else -> null
                        }
                        val listRes = when (rawRes) {
                            is List<*> -> rawRes
                            is io.reactivex.rxjava3.core.Single<*> -> rawRes.blockingGet() as? List<*>
                            is io.reactivex.rxjava3.core.Maybe<*> -> rawRes.blockingGet() as? List<*>
                            else -> null
                        }
                        if (!listRes.isNullOrEmpty()) {
                            for (ev in listRes.filterIsInstance<app.aaps.core.data.model.TE>()) {
                                val noteStr = ev.note ?: continue
                                if (noteStr.startsWith("Lantus:", true) || noteStr.startsWith("Tresiba:", true)) {
                                    loaded.add(HistEntry(ev.timestamp, "Basal", noteStr.substringBefore("|").trim(), noteStr.substringAfter("|", "").trim()))
                                }
                            }
                            break
                        }
                    }
                }

                loaded.sortByDescending { it.ts }
                runOnUiThread {
                    if (!isFinishing && !destroyed) {
                        allEntries.clear()
                        allEntries.addAll(loaded)
                        refreshSearchResults()
                    }
                }
            } catch (_: Exception) {}
        }.start()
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

        // set manual x bounds to have nice steps
        graphData.setNumVerticalLabels()
        graphData.formatAxis(historyBrowserData.overviewData.fromTime, historyBrowserData.overviewData.endTime)

        graphData.performUpdate()

        // 持効型（Lantus / Tresiba）専用オレンジ三角マーカー＋ラベル描画（performUpdate後にオーバーレイ描画）
        addMdiBasalMarkersToHistoryGraph(
            historyBrowserData.overviewData.fromTime,
            historyBrowserData.overviewData.endTime
        )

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
            val events = ArrayList<app.aaps.core.data.model.TE>()
            for (m in persistenceLayer.javaClass.methods) {
                val pTypes = m.parameterTypes
                val isLong0 = pTypes.isNotEmpty() && (pTypes[0] == Long::class.javaPrimitiveType || pTypes[0] == java.lang.Long::class.java)
                val isLong1 = pTypes.size >= 2 && (pTypes[1] == Long::class.javaPrimitiveType || pTypes[1] == java.lang.Long::class.java)
                if (m.name.contains("TherapyEvent", ignoreCase = true) && isLong0 && isLong1) {
                    try {
                        val rawRes = when (pTypes.size) {
                            2 -> m.invoke(persistenceLayer, fromTime, toTime)
                            3 -> if (pTypes[2] == Boolean::class.javaPrimitiveType || pTypes[2] == java.lang.Boolean::class.java)
                                m.invoke(persistenceLayer, fromTime, toTime, false)
                            else null
                            else -> null
                        }
                        val listRes = when (rawRes) {
                            is List<*> -> rawRes
                            is io.reactivex.rxjava3.core.Single<*> -> rawRes.blockingGet() as? List<*>
                            is io.reactivex.rxjava3.core.Maybe<*> -> rawRes.blockingGet() as? List<*>
                            is io.reactivex.rxjava3.core.Flowable<*> -> rawRes.blockingFirst() as? List<*>
                            is io.reactivex.rxjava3.core.Observable<*> -> rawRes.blockingFirst() as? List<*>
                            else -> null
                        }
                        if (!listRes.isNullOrEmpty()) {
                            events.addAll(listRes.filterIsInstance<app.aaps.core.data.model.TE>())
                            break
                        }
                    } catch (_: Exception) {}
                }
            }

            val basalItems = events.mapNotNull { ev ->
                val noteStr = ev.note ?: return@mapNotNull null
                val isLantus = noteStr.startsWith("Lantus:", ignoreCase = true)
                val isTresiba = noteStr.startsWith("Tresiba:", ignoreCase = true)
                if (!isLantus && !isTresiba) return@mapNotNull null
                val afterColon = noteStr.substringAfter(":").trim()
                val units = Regex("""[0-9]+(\.[0-9]+)?""").find(afterColon)?.value?.toDoubleOrNull() ?: 0.0
                if (units <= 0.0) return@mapNotNull null
                Triple(ev.timestamp, if (isTresiba) "Tre" else "Lan", units)
            }.sortedBy { it.first }

            binding.bgGraph.post {
                if (!::binding.isInitialized || destroyed) return@post
                val parent = binding.bgGraph.parent as? ViewGroup ?: return@post
                parent.findViewWithTag<android.view.View>("mdi_history_basal_overlay")?.let { parent.removeView(it) }
                if (basalItems.isEmpty()) return@post

                val vMinX = binding.bgGraph.viewport.getMinX(false)
                val vMaxX = binding.bgGraph.viewport.getMaxX(false)
                val spanX = (vMaxX - vMinX).coerceAtLeast(1.0)
                val contentLeft = binding.bgGraph.left + binding.bgGraph.graphContentLeft
                val contentWidth = binding.bgGraph.graphContentWidth.toFloat()
                val contentBottom = binding.bgGraph.top + binding.bgGraph.graphContentTop + binding.bgGraph.graphContentHeight
                if (contentWidth <= 0f) return@post

                val overlay = object : android.view.View(this) {
                    private val basalColor = android.graphics.Color.parseColor("#29B6F6")
                    private val triPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                        color = basalColor
                        style = android.graphics.Paint.Style.FILL
                    }
                    private val txtPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                        color = basalColor
                        textSize = rh.dpToPx(11).toFloat()
                        isFakeBoldText = true
                        textAlign = android.graphics.Paint.Align.CENTER
                    }

                    override fun onDraw(canvas: android.graphics.Canvas) {
                        super.onDraw(canvas)
                        val r = rh.dpToPx(5.5f).toFloat()
                        val yTri = contentBottom - rh.dpToPx(18).toFloat()
                        val yTxt = contentBottom - rh.dpToPx(4).toFloat()
                        for ((ts, prefix, units) in basalItems) {
                            if (ts.toDouble() !in vMinX..vMaxX) continue
                            val ratio = ((ts.toDouble() - vMinX) / spanX).toFloat()
                            val px = contentLeft + ratio * contentWidth
                            val path = android.graphics.Path().apply {
                                moveTo(px, yTri - r)
                                lineTo(px - r, yTri + r * 0.8f)
                                lineTo(px + r, yTri + r * 0.8f)
                                close()
                            }
                            canvas.drawPath(path, triPaint)
                            val amtStr = if (units % 1.0 == 0.0) {
                                String.format(Locale.US, "%.0f", units)
                            } else {
                                String.format(Locale.US, "%.1f", units)
                            }
                            canvas.drawText("$prefix:${amtStr}U", px, yTxt, txtPaint)
                        }
                    }
                }.apply {
                    tag = "mdi_history_basal_overlay"
                    isClickable = false
                    isFocusable = false
                }
                parent.addView(
                    overlay,
                    ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                )
            }
        } catch (e: Exception) {
            aapsLogger.warn(LTag.UI, "addMdiBasalMarkersToHistoryGraph error: ${e.message}")
        }
    }
}
