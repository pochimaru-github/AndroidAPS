package app.aaps.plugins.main.general.overview.graphData

import android.content.Context
import android.graphics.DashPathEffect
import android.graphics.Paint
import app.aaps.core.data.model.GlucoseUnit
import app.aaps.core.graph.data.AreaGraphSeries
import app.aaps.core.graph.data.BarGraphSeries
import app.aaps.core.graph.data.BolusDataPoint
import app.aaps.core.graph.data.DataPointWithLabelInterface
import app.aaps.core.graph.data.DeviationDataPoint
import app.aaps.core.graph.data.DoubleDataPoint
import app.aaps.core.graph.data.EffectiveProfileSwitchDataPoint
import app.aaps.core.graph.data.FixedLineGraphSeries
import app.aaps.core.graph.data.GlucoseValueDataPoint
import app.aaps.core.graph.data.LineGraphSeries
import app.aaps.core.graph.data.PointsWithLabelGraphSeries
import app.aaps.core.graph.data.ScaledDataPoint
import app.aaps.core.graph.data.TimeAsXAxisLabelFormatter
import app.aaps.core.interfaces.overview.OverviewData
import app.aaps.core.interfaces.profile.ProfileFunction
import app.aaps.core.interfaces.resources.ResourceHelper
import app.aaps.core.interfaces.utils.Round
import app.aaps.core.keys.UnitDoubleKey
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.core.ui.toast.ToastUtils
import com.jjoe64.graphview.GraphView
import com.jjoe64.graphview.series.DataPoint
import com.jjoe64.graphview.series.Series
import javax.inject.Inject
import kotlin.math.abs
import kotlin.math.max

@Suppress("UNCHECKED_CAST")
class GraphData @Inject constructor(
    private val profileFunction: ProfileFunction,
    private val preferences: Preferences,
    private val rh: ResourceHelper,
    private val persistenceLayer: app.aaps.core.interfaces.db.PersistenceLayer
) {

    private var maxY = Double.MIN_VALUE
    private var minY = Double.MAX_VALUE
    private val units: GlucoseUnit get() = profileFunction.getUnits()
    private val series: MutableList<Series<*>> = ArrayList()

    private lateinit var graph: GraphView
    private lateinit var overviewData: OverviewData

    fun with(graph: GraphView, overviewData: OverviewData): GraphData = this.also {
        it.graph = graph
        it.overviewData = overviewData
    }

    fun addBucketedData() {
        addSeries(overviewData.bucketedGraphSeries as PointsWithLabelGraphSeries<DataPointWithLabelInterface>)
    }

    private fun getConfiguredMaxY(): Double {
        val sp = graph.context.getSharedPreferences("mdi_graph_prefs", Context.MODE_PRIVATE)
        val savedMgdl = sp.getFloat("y_axis_max_mgdl", 280f).toDouble().coerceIn(160.0, 600.0)
        return if (units == GlucoseUnit.MGDL) savedMgdl else savedMgdl * app.aaps.core.data.configuration.Constants.MGDL_TO_MMOLL
    }

    fun addBgReadings(addPredictions: Boolean, context: Context?) {
        maxY = getConfiguredMaxY()
        minY = 0.0
        var drewDirect = false
        try {
            val fromT = overviewData.fromTime
            val endT = overviewData.endTime
            if (endT > fromT && fromT > 0L) {
                val isMgdl = (units == GlucoseUnit.MGDL)
                val rawBgs = persistenceLayer.getBgReadingsDataFromTimeToTime(fromT, endT, false)
                val sortedBgs = rawBgs.filter { it.value > 0.0 }.sortedBy { it.timestamp }
                if (sortedBgs.isNotEmpty()) {
                    val pts = sortedBgs.map { r ->
                        val yVal = if (isMgdl) r.value else r.value * app.aaps.core.data.configuration.Constants.MGDL_TO_MMOLL
                        DataPoint(r.timestamp.toDouble(), yVal)
                    }.toTypedArray()
                    val directBgSeries = com.jjoe64.graphview.series.PointsGraphSeries(pts).apply {
                        color = android.graphics.Color.WHITE
                        size = 7f
                    }
                    addSeries(directBgSeries)
                    drewDirect = true
                }
            }
        } catch (_: Exception) {}

        if (!drewDirect) {
            val existingSeries = overviewData.bgReadingGraphSeries as PointsWithLabelGraphSeries<DataPointWithLabelInterface>
            if (!existingSeries.isEmpty) {
                addSeries(existingSeries)
                existingSeries.setOnDataPointTapListener { _, dataPoint ->
                    if (dataPoint is GlucoseValueDataPoint) ToastUtils.infoToast(context, dataPoint.label)
                }
            }
        }
        if (addPredictions) addSeries(overviewData.predictionsGraphSeries as PointsWithLabelGraphSeries<DataPointWithLabelInterface>)
    }

    fun addInRangeArea(fromTime: Long, toTime: Long, lowLine: Double, highLine: Double) {
        val sp = graph.context.getSharedPreferences("mdi_graph_prefs", Context.MODE_PRIVATE)
        val isMgdl = (units == GlucoseUnit.MGDL)
        val curYMax = getConfiguredMaxY()
        val rawLowMgdl = sp.getFloat("tir_low_mgdl", 70f).toDouble()
        val rawHighMgdl = sp.getFloat("tir_high_mgdl", 180f).toDouble()
        val rawLow = if (isMgdl) rawLowMgdl else rawLowMgdl * app.aaps.core.data.configuration.Constants.MGDL_TO_MMOLL
        val rawHigh = if (isMgdl) rawHighMgdl else rawHighMgdl * app.aaps.core.data.configuration.Constants.MGDL_TO_MMOLL
        val effectiveLow = rawLow.coerceAtMost((curYMax - 10.0).coerceAtLeast(1.0))
        val effectiveHigh = rawHigh.coerceIn(effectiveLow + 1.0, curYMax)

        val inRangeAreaDataPoints = arrayOf(
            DoubleDataPoint(fromTime.toDouble(), effectiveLow, effectiveHigh),
            DoubleDataPoint(toTime.toDouble(), effectiveLow, effectiveHigh)
        )
        addSeries(AreaGraphSeries(inRangeAreaDataPoints).also {
            it.color = 0
            it.isDrawBackground = true
            it.backgroundColor = rh.gac(graph.context, app.aaps.core.ui.R.attr.inRangeBackground)
        })
    }

    fun addBasals() {
        overviewData.basalScale.multiplier = 1.0
        maxY = max(maxY, getConfiguredMaxY())
    }

    fun addTargetLine() {
        addSeries(overviewData.temporaryTargetSeries as LineGraphSeries<DataPoint>)
    }

    fun addRunningModes() {
        addSeries(overviewData.runningModesSeries as PointsWithLabelGraphSeries<DataPointWithLabelInterface>)
    }

    fun addTreatments(context: Context?) {
        maxY = maxOf(maxY, getConfiguredMaxY())
        val tsSeries = overviewData.treatmentsSeries as PointsWithLabelGraphSeries<DataPointWithLabelInterface>
        val origValues = tsSeries.getValues(0.0, Double.MAX_VALUE)
        val newList = ArrayList<DataPointWithLabelInterface>()
        data class TreatmentToastEntry(val x: Double, val isBolus: Boolean, val sortKey: Int, val text: String)
        val treatmentInfoMap = ArrayList<TreatmentToastEntry>()
        val timeFmt = java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault()).apply {
            timeZone = java.util.TimeZone.getDefault()
        }

        fun unwrapPoint(pt: DataPointWithLabelInterface): DataPointWithLabelInterface {
            var cur: Any = pt
            while (cur !is BolusDataPoint) {
                val delegateField = cur.javaClass.declaredFields.firstOrNull { it.name.contains("delegate") } ?: break
                delegateField.isAccessible = true
                cur = delegateField.get(cur) ?: break
            }
            return (cur as? DataPointWithLabelInterface) ?: pt
        }

        fun buildToastEntry(pt: DataPointWithLabelInterface): TreatmentToastEntry {
            val realPt = unwrapPoint(pt)
            val orig = realPt.label
            val timeStr = timeFmt.format(java.util.Date(realPt.x.toLong()))
            val isBolus = (realPt is BolusDataPoint)
            if (!isBolus) {
                val carbText = if (orig.contains("g", ignoreCase = true)) orig else "${orig}g"
                return TreatmentToastEntry(realPt.x, false, 10, "[$timeStr] Carbs: $carbText")
            }
            val (category, order) = try {
                val dataField = realPt.javaClass.getDeclaredField("data").apply { isAccessible = true }
                val bolusObj = dataField.get(realPt)
                val icfgField = bolusObj?.javaClass?.getDeclaredField("icfg")?.apply { isAccessible = true }
                val icfgObj = icfgField?.get(bolusObj)
                val peakField = icfgObj?.javaClass?.getDeclaredField("peak")?.apply { isAccessible = true }
                val peakMs = (peakField?.get(icfgObj) as? Long) ?: 0L
                val notesField = bolusObj?.javaClass?.getDeclaredField("notes")?.apply { isAccessible = true }
                val notesStr = (notesField?.get(bolusObj) as? String) ?: ""
                when {
                    peakMs in 1L..(55 * 60_000L) || notesStr.contains("Ultra-Rapid", true) || notesStr.contains("Lyumjev", true) || notesStr.contains("Fiasp", true) -> Pair("Ultra-Rapid", 0)
                    peakMs >= 100 * 60_000L || notesStr.contains("Regular", true) || notesStr.contains("Humulin", true) || notesStr.contains("Novolin", true) -> Pair("Regular", 2)
                    peakMs > 0L || notesStr.contains("Rapid", true) || notesStr.contains("NovoRapid", true) || notesStr.contains("Humalog", true) -> Pair("Rapid", 1)
                    else -> Pair("Bolus", 3)
                }
            } catch (_: Exception) {
                Pair("Bolus", 3)
            }
            val unitStr = if (orig.endsWith("U", ignoreCase = true)) orig else "${orig}U"
            val labelPart = if (orig.contains(category)) orig else "$category: $unitStr"
            return TreatmentToastEntry(realPt.x, true, order, "[$timeStr] $labelPart")
        }

        var prevBolusX = -1.0
        var baseStackY = 0.0
        var stack = 0
        val stepY = maxY * 0.088
        while (origValues.hasNext()) {
            val rawP = origValues.next()
            val p = unwrapPoint(rawP)
            val isBolus = (p is BolusDataPoint)
            treatmentInfoMap.add(buildToastEntry(p))
            val targetY = if (isBolus) {
                if (prevBolusX > 0.0 && abs(p.x - prevBolusX) <= 15 * 60_000.0) {
                    stack++
                    (baseStackY + stack * stepY).coerceAtMost(maxY - stepY)
                } else {
                    stack = 0
                    baseStackY = p.y
                    p.y
                }.also { prevBolusX = p.x }
            } else {
                maxOf(45.0, p.y - maxY * 0.09)
            }
            val silentPoint = object : DataPointWithLabelInterface by p {
                override fun getY(): Double = targetY
                override val label: String = ""
            }
            newList.add(silentPoint)
        }

        // 大小▲の2重表示を防ぐため、元の小さな▲シリーズ（displaySeries）の描画を停止（新オーバーレイの大きめ▲に一本化）
        if (context?.javaClass?.simpleName == "HistoryBrowseActivity") {
            try {
                val bolusEntries = treatmentInfoMap.filter { it.isBolus }.sortedWith(compareBy({ it.x }, { it.sortKey }))
                if (bolusEntries.isNotEmpty()) {
                    var prevBX = -1.0
                    var bStack = 0
                    val bolusPts = bolusEntries.map { entry ->
                        if (prevBX > 0.0 && abs(entry.x - prevBX) <= 15 * 60_000.0) {
                            bStack++
                        } else {
                            bStack = 0
                        }
                        prevBX = entry.x
                        val yRatio = (0.86 - bStack * 0.13).coerceAtLeast(0.35)
                        DataPoint(entry.x, maxY * yRatio)
                    }.toTypedArray()
                    val bolusSeries = com.jjoe64.graphview.series.PointsGraphSeries(bolusPts).apply {
                        color = android.graphics.Color.parseColor("#29B6F6")
                        shape = com.jjoe64.graphview.series.PointsGraphSeries.Shape.TRIANGLE
                        size = 12f
                        setCustomShape { canvas, paint, x, y, dataPoint ->
                            val r = 12f
                            val path = android.graphics.Path().apply {
                                moveTo(x, y - r)
                                lineTo(x - r, y + r)
                                lineTo(x + r, y + r)
                                close()
                            }
                            canvas.drawPath(path, paint)
                            val idx = bolusPts.indexOfFirst { abs(it.x - dataPoint.x) < 1.0 && abs(it.y - dataPoint.y) < 0.01 }
                            val entry = if (idx >= 0) bolusEntries[idx] else bolusEntries.minByOrNull { abs(it.x - dataPoint.x) }
                            val numLbl = entry?.text?.substringAfterLast(":")?.replace(" ", "")?.trim() ?: ""
                            if (numLbl.isNotEmpty()) {
                                val txtPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                                    color = android.graphics.Color.parseColor("#4FC3F7")
                                    textSize = 26f
                                    isFakeBoldText = true
                                    textAlign = when {
                                        x > graph.width - 80f -> Paint.Align.RIGHT
                                        x < 110f -> Paint.Align.LEFT
                                        else -> Paint.Align.CENTER
                                    }
                                }
                                canvas.drawText(numLbl, x, y + r + 24f, txtPaint)
                            }
                        }
                    }
                    bolusSeries.setOnDataPointTapListener { _, dp ->
                        val nearLines = bolusEntries.filter { abs(it.x - dp.x) <= 15 * 60_000.0 }
                            .sortedBy { it.sortKey }
                            .joinToString("\n") { it.text }
                        if (nearLines.isNotEmpty()) ToastUtils.infoToast(context, nearLines)
                    }
                    addSeries(bolusSeries)
                }
                val carbEntries = treatmentInfoMap.filter { !it.isBolus }.sortedBy { it.x }
                if (carbEntries.isNotEmpty()) {
                    var prevCX = -1.0
                    var cStack = 0
                    val carbPts = carbEntries.map { entry ->
                        if (prevCX > 0.0 && abs(entry.x - prevCX) <= 15 * 60_000.0) {
                            cStack++
                        } else {
                            cStack = 0
                        }
                        prevCX = entry.x
                        val yRatio = (0.14 + cStack * 0.11).coerceAtMost(0.45)
                        DataPoint(entry.x, maxY * yRatio)
                    }.toTypedArray()
                    val carbSeries = com.jjoe64.graphview.series.PointsGraphSeries(carbPts).apply {
                        color = android.graphics.Color.parseColor("#FFA726")
                        shape = com.jjoe64.graphview.series.PointsGraphSeries.Shape.TRIANGLE
                        size = 12f
                        setCustomShape { canvas, paint, x, y, dataPoint ->
                            val r = 12f
                            val path = android.graphics.Path().apply {
                                moveTo(x, y - r)
                                lineTo(x - r, y + r)
                                lineTo(x + r, y + r)
                                close()
                            }
                            canvas.drawPath(path, paint)
                            val idx = carbPts.indexOfFirst { abs(it.x - dataPoint.x) < 1.0 && abs(it.y - dataPoint.y) < 0.01 }
                            val entry = if (idx >= 0) carbEntries[idx] else carbEntries.minByOrNull { abs(it.x - dataPoint.x) }
                            val numLbl = entry?.text?.substringAfterLast(":")?.replace(" ", "")?.trim() ?: ""
                            if (numLbl.isNotEmpty()) {
                                val txtPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                                    color = android.graphics.Color.parseColor("#FFA726")
                                    textSize = 26f
                                    isFakeBoldText = true
                                    textAlign = when {
                                        x > graph.width - 80f -> Paint.Align.RIGHT
                                        x < 110f -> Paint.Align.LEFT
                                        else -> Paint.Align.CENTER
                                    }
                                }
                                canvas.drawText(numLbl, x, y + r + 24f, txtPaint)
                            }
                        }
                    }
                    carbSeries.setOnDataPointTapListener { _, dp ->
                        val nearLines = carbEntries.filter { abs(it.x - dp.x) <= 15 * 60_000.0 }
                            .joinToString("\n") { it.text }
                        if (nearLines.isNotEmpty()) ToastUtils.infoToast(context, nearLines)
                    }
                    addSeries(carbSeries)
                }
            } catch (_: Exception) {}
        }
    }

    fun addEps(context: Context?, scale: Double) {
        addSeries(overviewData.epsSeries as PointsWithLabelGraphSeries<DataPointWithLabelInterface>)
        (overviewData.epsSeries as PointsWithLabelGraphSeries<DataPointWithLabelInterface>).setOnDataPointTapListener { _, dataPoint ->
            if (dataPoint is EffectiveProfileSwitchDataPoint) ToastUtils.infoToast(context, dataPoint.data.originalCustomizedName)
        }
        overviewData.epsScale.multiplier = maxY * scale / overviewData.maxEpsValue
    }

    fun addTherapyEvents() {
        maxY = maxOf(maxY, getConfiguredMaxY())
        addSeries(overviewData.therapyEventSeries as PointsWithLabelGraphSeries<DataPointWithLabelInterface>)
    }

    fun addActivity(scale: Double) {
        addSeries(overviewData.activitySeries as FixedLineGraphSeries<ScaledDataPoint>)
        addSeries(overviewData.activityPredictionSeries as FixedLineGraphSeries<ScaledDataPoint>)
        overviewData.actScale.multiplier = maxY * scale / overviewData.maxIAValue
    }

    //Function below show -BGI to be able to compare curves with deviations
    fun addMinusBGI(useForScale: Boolean, scale: Double) {
        if (useForScale) {
            maxY = overviewData.maxBGIValue
            minY = -overviewData.maxBGIValue
        }
        overviewData.bgiScale.multiplier = maxY * scale / overviewData.maxBGIValue
        addSeries(overviewData.minusBgiSeries as FixedLineGraphSeries<ScaledDataPoint>)
        addSeries(overviewData.minusBgiHistSeries as FixedLineGraphSeries<ScaledDataPoint>)
    }

    // scale in % of vertical size (like 0.3)
    fun addIob(useForScale: Boolean, scale: Double) {
        if (useForScale) {
            maxY = overviewData.maxIobValueFound
            minY = -overviewData.maxIobValueFound
        }
        overviewData.iobScale.multiplier = maxY * scale / overviewData.maxIobValueFound
        val iobS = overviewData.iobSeries as FixedLineGraphSeries<ScaledDataPoint>
        iobS.color = android.graphics.Color.parseColor("#FFB300")
        iobS.isDrawBackground = true
        iobS.backgroundColor = android.graphics.Color.argb(95, 255, 179, 0)
        addSeries(iobS)
        val iobPred1 = overviewData.iobPredictions1Series as PointsWithLabelGraphSeries<DataPointWithLabelInterface>
        iobPred1.color = android.graphics.Color.parseColor("#FFB300")
        addSeries(iobPred1)
        //addSeries(overviewData.iobPredictions2Series)
    }

    // scale in % of vertical size (like 0.3)
    fun addAbsIob(useForScale: Boolean, scale: Double) {
        if (useForScale) {
            maxY = overviewData.maxIobValueFound
            minY = -overviewData.maxIobValueFound
        }
        overviewData.iobScale.multiplier = maxY * scale / overviewData.maxIobValueFound
        addSeries(overviewData.absIobSeries as FixedLineGraphSeries<ScaledDataPoint>)
    }

    // scale in % of vertical size (like 0.3)
    fun addCob(useForScale: Boolean, scale: Double) {
        if (useForScale) {
            maxY = overviewData.maxCobValueFound
            minY = -overviewData.maxCobValueFound
        }
        overviewData.cobScale.multiplier = maxY * scale / overviewData.maxCobValueFound
        addSeries(overviewData.cobSeries as FixedLineGraphSeries<ScaledDataPoint>)
        addSeries(overviewData.cobMinFailOverSeries as PointsWithLabelGraphSeries<DataPointWithLabelInterface>)
    }

    // scale in % of vertical size (like 0.3)
    fun addDeviations(useForScale: Boolean, scale: Double) {
        if (useForScale) {
            maxY = overviewData.maxDevValueFound
            minY = -maxY
        }
        overviewData.devScale.multiplier = maxY * scale / overviewData.maxDevValueFound
        addSeries(overviewData.deviationsSeries as BarGraphSeries<DeviationDataPoint>)
    }

    // scale in % of vertical size (like 0.3)
    fun addRatio(useForScale: Boolean, scale: Double) {
        if (useForScale) {
            maxY = 100.0 + max(overviewData.maxRatioValueFound, abs(overviewData.minRatioValueFound))
            minY = 100.0 - max(overviewData.maxRatioValueFound, abs(overviewData.minRatioValueFound))
            overviewData.ratioScale.multiplier = 1.0
            overviewData.ratioScale.shift = 100.0
        } else {
            overviewData.ratioScale.multiplier = maxY * scale / max(overviewData.maxRatioValueFound, abs(overviewData.minRatioValueFound))
            overviewData.ratioScale.shift = 0.0
        }
        addSeries(overviewData.ratioSeries as LineGraphSeries<ScaledDataPoint>)
    }

    // scale in % of vertical size (like 0.3)
    fun addDeviationSlope(useForScale: Boolean, scale: Double, isRatioScale: Boolean = false) {
        if (useForScale) {
            maxY = max(overviewData.maxFromMaxValueFound, overviewData.maxFromMinValueFound)
            minY = -maxY
        }
        var graphMaxY = maxY
        if (isRatioScale) {
            graphMaxY = maxY - 100.0
            overviewData.dsMinScale.shift = 100.0
            overviewData.dsMaxScale.shift = 100.0
        } else {
            overviewData.dsMinScale.shift = 0.0
            overviewData.dsMaxScale.shift = 0.0
        }
        overviewData.dsMaxScale.multiplier = graphMaxY * scale / overviewData.maxFromMaxValueFound
        overviewData.dsMinScale.multiplier = graphMaxY * scale / overviewData.maxFromMinValueFound
        addSeries(overviewData.dsMaxSeries as LineGraphSeries<ScaledDataPoint>)
        addSeries(overviewData.dsMinSeries as LineGraphSeries<ScaledDataPoint>)
    }

    // scale in % of vertical size (like 0.3)
    fun addNowLine(now: Long) {
        val nowPoints = arrayOf(
            DataPoint(now.toDouble(), 0.0),
            DataPoint(now.toDouble(), maxY)
        )
        addSeries(LineGraphSeries(nowPoints).also {
            it.isDrawDataPoints = false
            // custom paint to make a dotted line
            it.setCustomPaint(Paint().also { paint ->
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = 2f
                paint.pathEffect = DashPathEffect(floatArrayOf(10f, 20f), 0f)
                paint.color = rh.gac(graph.context, app.aaps.core.ui.R.attr.dotLineColor)
            })
        })
    }

    // scale in % of vertical size (like 0.3)
    fun addVarSens(useForScale: Boolean, scale: Double) {
        if (useForScale) {
            maxY = overviewData.maxVarSensValueFound
            minY = overviewData.minVarSensValueFound
        }
        overviewData.varSensScale.multiplier = maxY * scale / overviewData.maxVarSensValueFound
        addSeries(overviewData.varSensSeries as LineGraphSeries<ScaledDataPoint>)
    }

    fun setNumVerticalLabels() {
        graph.gridLabelRenderer.numVerticalLabels = max(3, if (units == GlucoseUnit.MGDL) (maxY / 40 + 1).toInt() else (maxY / 2 + 1).toInt())
    }

    fun formatAxis(fromTime: Long, endTime: Long) {
        graph.viewport.setMaxX(endTime.toDouble())
        graph.viewport.setMinX(fromTime.toDouble())
        graph.viewport.isXAxisBoundsManual = true
        graph.gridLabelRenderer.isHorizontalLabelsVisible = false
        graph.gridLabelRenderer.gridStyle = com.jjoe64.graphview.GridLabelRenderer.GridStyle.HORIZONTAL

        val hourMs = 3600_000L
        val spanHours = ((endTime - fromTime) / hourMs).toInt().coerceAtLeast(1)
        val stepHours = when {
            spanHours <= 6  -> 1
            spanHours <= 12 -> 2
            spanHours <= 18 -> 3
            else            -> 4
        }
        val stepMs = stepHours * hourMs
        val cal = java.util.Calendar.getInstance().apply {
            timeInMillis = fromTime
            set(java.util.Calendar.MINUTE, 0)
            set(java.util.Calendar.SECOND, 0)
            set(java.util.Calendar.MILLISECOND, 0)
        }
        var tickMs = cal.timeInMillis
        while (tickMs < fromTime) {
            tickMs += hourMs
        }
        if (stepHours > 1) {
            while (tickMs <= endTime) {
                val h = java.util.Calendar.getInstance().apply { timeInMillis = tickMs }.get(java.util.Calendar.HOUR_OF_DAY)
                if (h % stepHours == 0) break
                tickMs += hourMs
            }
        }

        val lineColor = android.graphics.Color.argb(90, 180, 180, 180)
        val topY = getConfiguredMaxY()
        var cur = tickMs
        while (cur <= endTime) {
            val vLine = LineGraphSeries(
                arrayOf(
                    DataPoint(cur.toDouble(), 0.0),
                    DataPoint(cur.toDouble(), topY)
                )
            ).apply {
                isDrawDataPoints = false
                color = lineColor
                thickness = 2
            }
            addSeries(vLine)
            cur += stepMs
        }

        graph.gridLabelRenderer.isHorizontalLabelsVisible = true
        graph.gridLabelRenderer.horizontalLabelsColor = android.graphics.Color.TRANSPARENT
        graph.gridLabelRenderer.numHorizontalLabels = 2
    }

    private fun addSeries(s: Series<*>) = series.add(s)

    fun performUpdate() {
        // clear old data - use removeAllSeries() to properly detach GraphView from series
        graph.removeAllSeries()

        // add pre calculated series
        for (s in series) {
            if (!s.isEmpty) {
                s.onGraphViewAttached(graph)
                graph.series.add(s)
            }
        }
        var step = 1.0
        if (maxY < 1) step = 0.1
        graph.viewport.setMaxY(Round.ceilTo(maxY, step))
        graph.viewport.setMinY(Round.floorTo(minY, step))
        graph.viewport.isYAxisBoundsManual = true

        // draw it
        graph.onDataChanged(false, false)
        series.clear()
    }

    fun addHeartRate(useForScale: Boolean, scale: Double) {
        val maxHR = (overviewData.heartRateGraphSeries as PointsWithLabelGraphSeries<DataPointWithLabelInterface>).highestValueY
        if (useForScale) {
            minY = 30.0
            maxY = maxHR
        }
        addSeries(overviewData.heartRateGraphSeries as PointsWithLabelGraphSeries<DataPointWithLabelInterface>)
        overviewData.heartRateScale.multiplier = maxY * scale / maxHR
    }

    fun addSteps(useForScale: Boolean, scale: Double) {
        val maxSteps = (overviewData.stepsCountGraphSeries as PointsWithLabelGraphSeries<DataPointWithLabelInterface>).highestValueY
        if (useForScale) {
            minY = 0.0
            maxY = maxSteps
        }
        addSeries(overviewData.stepsCountGraphSeries as PointsWithLabelGraphSeries<DataPointWithLabelInterface>)
        overviewData.stepsForScale.multiplier = maxY * scale / maxSteps
    }
}
