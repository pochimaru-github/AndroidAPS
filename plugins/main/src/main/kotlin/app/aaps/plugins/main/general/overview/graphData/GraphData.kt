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
    private val rh: ResourceHelper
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
        addSeries(overviewData.bgReadingGraphSeries as PointsWithLabelGraphSeries<DataPointWithLabelInterface>)
        if (addPredictions) addSeries(overviewData.predictionsGraphSeries as PointsWithLabelGraphSeries<DataPointWithLabelInterface>)
        (overviewData.bgReadingGraphSeries as PointsWithLabelGraphSeries<DataPointWithLabelInterface>).setOnDataPointTapListener { _, dataPoint ->
            if (dataPoint is GlucoseValueDataPoint) ToastUtils.infoToast(context, dataPoint.label)
        }
    }

    fun addInRangeArea(fromTime: Long, toTime: Long, lowLine: Double, highLine: Double) {
        val inRangeAreaDataPoints = arrayOf(
            DoubleDataPoint(fromTime.toDouble(), lowLine, highLine),
            DoubleDataPoint(toTime.toDouble(), lowLine, highLine)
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
            if (isBolus) {
                if (prevBolusX > 0.0 && abs(p.x - prevBolusX) <= 15 * 60_000.0) {
                    stack++
                    val shiftedY = (baseStackY + stack * stepY).coerceAtMost(maxY - stepY)
                    val wrapped = object : DataPointWithLabelInterface by p {
                        override fun getY(): Double = shiftedY
                    }
                    newList.add(wrapped)
                } else {
                    stack = 0
                    baseStackY = p.y
                    newList.add(p)
                }
                prevBolusX = p.x
            } else {
                val loweredCarbY = maxOf(45.0, p.y - maxY * 0.09)
                val wrappedCarb = object : DataPointWithLabelInterface by p {
                    override fun getY(): Double = loweredCarbY
                }
                newList.add(wrappedCarb)
            }
        }

        val displaySeries = if (newList.isNotEmpty()) {
            PointsWithLabelGraphSeries(newList.toTypedArray()).apply {
                color = tsSeries.color
            }
        } else {
            tsSeries
        }
            addSeries(displaySeries)
            displaySeries.setOnDataPointTapListener { _, dataPoint ->
            val targetX = dataPoint.x
            val sameGroup = treatmentInfoMap
                .filter { abs(it.x - targetX) <= 15 * 60_000.0 }
                .distinctBy { it.text }
                .sortedWith(compareBy({ it.sortKey }, { it.x }))
                .map { it.text }
            if (sameGroup.isNotEmpty()) {
                ToastUtils.infoToast(context, sameGroup.joinToString("\n"))
            } else if (dataPoint is DataPointWithLabelInterface) {
                ToastUtils.infoToast(context, buildToastEntry(dataPoint).text)
            }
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

        val timeFmt = java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault()).apply {
            timeZone = java.util.TimeZone.getDefault()
        }
        val lineColor = android.graphics.Color.argb(90, 180, 180, 180)
        val labelPoints = ArrayList<DataPointWithLabelInterface>()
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

            val labelText = timeFmt.format(java.util.Date(cur))
            val xVal = cur.toDouble()
            labelPoints.add(object : DataPointWithLabelInterface {
                private var yVal: Double = 2.0
                override fun getX(): Double = xVal
                override fun getY(): Double = yVal
                override fun setY(y: Double) { yVal = y }
                override val label: String = labelText
                override val duration: Long = 0L
                override val shape: app.aaps.core.graph.data.Shape = app.aaps.core.graph.data.Shape.CIRCLE
                override val size: Float = 0f
                override val paintStyle: Paint.Style = Paint.Style.FILL
                override fun color(context: Context?): Int = android.graphics.Color.TRANSPARENT
            })
            cur += stepMs
        }
        if (labelPoints.isNotEmpty()) {
            addSeries(PointsWithLabelGraphSeries(labelPoints.toTypedArray()).apply {
                color = android.graphics.Color.TRANSPARENT
            })
        }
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
