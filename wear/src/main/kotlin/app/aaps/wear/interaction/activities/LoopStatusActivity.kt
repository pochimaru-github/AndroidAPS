package app.aaps.wear.interaction.activities

import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.rx.bus.RxBus
import app.aaps.core.interfaces.rx.events.EventWearToMobile
import app.aaps.core.interfaces.rx.weardata.EventData
import app.aaps.wear.interaction.menus.MainMenuActivity
import dagger.android.AndroidInjection
import io.reactivex.rxjava3.disposables.CompositeDisposable
import io.reactivex.rxjava3.kotlin.plusAssign
import java.util.Locale
import javax.inject.Inject

class LoopStatusActivity : AppCompatActivity() {

    @Inject lateinit var rxBus: RxBus
    @Inject lateinit var aapsLogger: AAPSLogger

    private val disposable = CompositeDisposable()

    private lateinit var bgTv: TextView
    private lateinit var ageTv: TextView
    private lateinit var iobTv: TextView
    private lateinit var iobSubTv: TextView
    private lateinit var cobTv: TextView
    private lateinit var graphView: MdiWearGraphView

    companion object {
        var cachedSingleBg: EventData.SingleBg? = null
        var cachedStatus: EventData.Status? = null
        var cachedGraph: List<EventData.SingleBg> = emptyList()
        var cachedTreatments: List<EventData.TreatmentData.Treatment> = emptyList()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        AndroidInjection.inject(this)
        super.onCreate(savedInstanceState)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.BLACK)
            setPadding(16, 14, 16, 14)
            gravity = Gravity.CENTER_HORIZONTAL
        }

        bgTv = TextView(this).apply {
            text = "--- →"
            textSize = 24f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
        }
        ageTv = TextView(this).apply {
            text = "Waiting for phone..."
            textSize = 11f
            setTextColor(Color.parseColor("#8899A6"))
            gravity = Gravity.CENTER
        }

        val metricsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = 4; bottomMargin = 4 }
        }

        val iobBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                0,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                1f
            )
        }
        iobTv = TextView(this).apply {
            text = "IOB: --"
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#29B6F6"))
            gravity = Gravity.CENTER
        }
        iobSubTv = TextView(this).apply {
            text = ""
            textSize = 9.5f
            setTextColor(Color.parseColor("#8899A6"))
            gravity = Gravity.CENTER
        }
        iobBox.addView(iobTv)
        iobBox.addView(iobSubTv)

        cobTv = TextView(this).apply {
            text = "COB: --"
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#FFA726"))
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                0,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                1f
            )
        }
        metricsRow.addView(iobBox)
        metricsRow.addView(cobTv)

        graphView = MdiWearGraphView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f
            ).apply { topMargin = 2; bottomMargin = 4 }
            setOnClickListener {
                cycleSpanHours()
            }
        }

        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                marginStart = 36
                marginEnd = 36
                bottomMargin = 6
            }
        }
        val btnBg = {
            android.graphics.drawable.GradientDrawable().apply {
                setColor(Color.parseColor("#263238"))
                cornerRadius = 20f
                setStroke(1, Color.parseColor("#455A64"))
            }
        }
        val syncBtn = Button(this).apply {
            text = "SYNC"
            textSize = 9.5f
            setTextColor(Color.WHITE)
            background = btnBg()
            setPadding(2, 0, 2, 0)
            minHeight = 0
            minimumHeight = 0
            layoutParams = LinearLayout.LayoutParams(0, 34, 1f).apply {
                marginEnd = 4
            }
            setOnClickListener {
                ageTv.text = "Syncing..."
                rxBus.send(
                    EventWearToMobile(
                        EventData.ActionResendData("WearGraphSync")
                    )
                )
            }
        }
        val shotBtn = Button(this).apply {
            text = "SHOT"
            textSize = 9.5f
            setTextColor(Color.parseColor("#81D4FA"))
            background = btnBg()
            setPadding(2, 0, 2, 0)
            minHeight = 0
            minimumHeight = 0
            layoutParams = LinearLayout.LayoutParams(0, 34, 1f).apply {
                marginStart = 2
                marginEnd = 2
            }
            setOnClickListener {
                captureAndSendScreenshot(root)
            }
        }
        val menuBtn = Button(this).apply {
            text = "MENU"
            textSize = 9.5f
            setTextColor(Color.WHITE)
            background = btnBg()
            setPadding(2, 0, 2, 0)
            minHeight = 0
            minimumHeight = 0
            layoutParams = LinearLayout.LayoutParams(0, 34, 1f).apply {
                marginStart = 4
            }
            setOnClickListener {
                startActivity(
                    Intent(this@LoopStatusActivity, MainMenuActivity::class.java)
                )
            }
        }

        btnRow.addView(syncBtn)
        btnRow.addView(shotBtn)
        btnRow.addView(menuBtn)

        root.addView(bgTv)
        root.addView(ageTv)
        root.addView(metricsRow)
        root.addView(graphView)
        root.addView(btnRow)
        setContentView(root)
        disposable += rxBus.toObservable(EventData.SingleBg::class.java).subscribe {
            cachedSingleBg = it
            runOnUiThread { refreshUi() }
        }
        disposable += rxBus.toObservable(EventData.Status::class.java).subscribe {
            cachedStatus = it
            runOnUiThread { refreshUi() }
        }
        disposable += rxBus.toObservable(EventData.GraphData::class.java).subscribe {
            cachedGraph = it.entries
            runOnUiThread { refreshUi() }
        }
        disposable += rxBus.toObservable(EventData.TreatmentData::class.java).subscribe {
            cachedTreatments = it.boluses
            runOnUiThread { refreshUi() }
        }
    }

    override fun onResume() {
        super.onResume()
        refreshUi()
        rxBus.send(
            EventWearToMobile(EventData.ActionResendData("WearGraphOpen"))
        )
    }

    override fun onDestroy() {
        super.onDestroy()
        disposable.clear()
    }

    private fun captureAndSendScreenshot(targetView: View) {
        try {
            if (targetView.width <= 0 || targetView.height <= 0) return
            val bmp = android.graphics.Bitmap.createBitmap(
                targetView.width,
                targetView.height,
                android.graphics.Bitmap.Config.ARGB_8888
            )
            val canvas = Canvas(bmp)
            targetView.draw(canvas)
            val baos = java.io.ByteArrayOutputStream()
            bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 95, baos)
            val pngBytes = baos.toByteArray()
            bmp.recycle()

            ageTv.text = "Sending shot..."
            Thread {
                try {
                    val nodes = com.google.android.gms.tasks.Tasks.await(
                        com.google.android.gms.wearable.Wearable.getNodeClient(this).connectedNodes
                    )
                    for (node in nodes) {
                        com.google.android.gms.wearable.Wearable.getMessageClient(this)
                            .sendMessage(node.id, "/aaps_wear_screenshot", pngBytes)
                    }
                    runOnUiThread {
                        ageTv.text = "Shot sent!"
                    }
                } catch (e: Exception) {
                    runOnUiThread {
                        ageTv.text = "Shot failed"
                    }
                }
            }.start()
        } catch (e: Exception) {
            ageTv.text = "Shot error"
        }
    }

    private fun refreshUi() {
        cachedSingleBg?.let { bg ->
            bgTv.text = "${bg.sgvString} ${bg.slopeArrow} (${bg.delta})"
            bgTv.setTextColor(bg.color)
            val diffMs = System.currentTimeMillis() - bg.timeStamp
            val mins = (diffMs / 60_000L).coerceAtLeast(0L)
            ageTv.text = "${mins}m ago"
        }
        cachedStatus?.let { st ->
            iobTv.text = "IOB: ${st.iobSum}"
            iobSubTv.text = st.iobDetail
            cobTv.text = "COB: ${st.cob}"
        }
        graphView.updateData(cachedGraph, cachedTreatments)
    }

    private class MdiWearGraphView(context: Context) : View(context) {
        private var points: List<EventData.SingleBg> = emptyList()
        private var treatments: List<EventData.TreatmentData.Treatment> = emptyList()
        private var spanHours: Int = 6

        fun cycleSpanHours() {
            spanHours = when (spanHours) {
                6 -> 3
                3 -> 1
                else -> 6
            }
            invalidate()
        }

        private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#4FC3F7")
            strokeWidth = 3f
            style = Paint.Style.STROKE
        }
        private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }
        private val rangePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#38444D")
            strokeWidth = 1.5f
            style = Paint.Style.STROKE
            pathEffect = DashPathEffect(floatArrayOf(6f, 6f), 0f)
        }
        private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#8899A6")
            textSize = 18f
        }

        fun updateData(
            pts: List<EventData.SingleBg>,
            treats: List<EventData.TreatmentData.Treatment>
        ) {
            points = pts
            treatments = treats
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 20f || h <= 20f) return

            val padL = 46f
            val padR = 14f
            val padT = 10f
            val padB = 14f
            val plotW = w - padL - padR
            val plotH = h - padT - padB

            val now = System.currentTimeMillis()
            val spanMs = spanHours * 3600_000L
            val startT = now - spanMs

            val visiblePoints = points.filter { it.timeStamp >= startT }
            val visibleTreatments = treatments.filter { it.date >= startT }

            val sample = points.firstOrNull()
            val highVal = sample?.high ?: 180.0
            val lowVal = sample?.low ?: 70.0
            val maxPt = visiblePoints.maxOfOrNull { it.sgv } ?: 220.0
            val minPt = visiblePoints.minOfOrNull { it.sgv } ?: 50.0
            val maxY = maxOf(highVal * 1.25, maxPt)
            val minY = minOf(lowVal * 0.7, minPt)
            val spanY = (maxY - minY).coerceAtLeast(10.0)

            fun toX(ts: Long): Float {
                val ratio = ((ts - startT).toFloat() / spanMs.toFloat())
                    .coerceIn(0f, 1f)
                return padL + ratio * plotW
            }

            fun toY(v: Double): Float {
                val ratio = ((v - minY) / spanY).toFloat().coerceIn(0f, 1f)
                return padT + (1f - ratio) * plotH
            }

            val yHigh = toY(highVal)
            val yLow = toY(lowVal)
            canvas.drawLine(padL, yHigh, w - padR, yHigh, rangePaint)
            canvas.drawLine(padL, yLow, w - padR, yLow, rangePaint)
            canvas.drawText(
                String.format(Locale.US, "%.0f", highVal),
                12f,
                yHigh + 6f,
                labelPaint
            )
            canvas.drawText(
                String.format(Locale.US, "%.0f", lowVal),
                12f,
                yLow + 6f,
                labelPaint
            )

            // 右上に現在の表示時間バッジ（6h / 3h / 1h）を描画
            labelPaint.textAlign = Paint.Align.RIGHT
            canvas.drawText("${spanHours}h", w - padR - 4f, padT + 14f, labelPaint)
            labelPaint.textAlign = Paint.Align.LEFT

            if (visiblePoints.isEmpty()) {
                labelPaint.textAlign = Paint.Align.CENTER
                val centerX = padL + plotW / 2f
                val centerY = (yHigh + yLow) / 2f + 6f
                canvas.drawText(
                    "No graph data",
                    centerX,
                    centerY,
                    labelPaint
                )
                labelPaint.textAlign = Paint.Align.LEFT
                return
            }

            val path = Path()
            visiblePoints.forEachIndexed { idx, p ->
                val x = toX(p.timeStamp)
                val y = toY(p.sgv)
                if (idx == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            canvas.drawPath(path, linePaint)

            for (p in visiblePoints) {
                dotPaint.color = p.color
                canvas.drawCircle(toX(p.timeStamp), toY(p.sgv), 3.5f, dotPaint)
            }

            for (t in visibleTreatments) {
                val tx = toX(t.date)
                if (t.bolus > 0.0) {
                    dotPaint.color = Color.parseColor("#29B6F6")
                    canvas.drawCircle(tx, h - 6f, 4.5f, dotPaint)
                }
                if (t.carbs > 0.0) {
                    dotPaint.color = Color.parseColor("#66BB6A")
                    canvas.drawCircle(tx, padT + 4f, 4.5f, dotPaint)
                }
            }
        }
    }
}
