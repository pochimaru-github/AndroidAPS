package app.aaps.ui.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.widget.ImageView
import android.widget.RemoteViews
import app.aaps.MainActivity
import org.json.JSONArray
import java.util.Locale

class MdiHomeWidgetProvider : AppWidgetProvider() {

    companion object {
        const val ACTION_UPDATE = "app.aaps.ACTION_UPDATE_MDI_WIDGET"
        private const val ACTION_TICK = "app.aaps.ACTION_TICK_MDI_WIDGET"

        fun requestUpdate(context: Context) {
            val appCtx = context.applicationContext
            val mgr = AppWidgetManager.getInstance(appCtx)
            val ids = mgr.getAppWidgetIds(ComponentName(appCtx, MdiHomeWidgetProvider::class.java))
            if (ids.isNotEmpty()) {
                val intent = Intent(appCtx, MdiHomeWidgetProvider::class.java).apply {
                    action = AppWidgetManager.ACTION_APPWIDGET_UPDATE
                    putExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS, ids)
                }
                appCtx.sendBroadcast(intent)
            }
        }

        fun scheduleNextTick(context: Context) {
            val appCtx = context.applicationContext
            val mgr = AppWidgetManager.getInstance(appCtx)
            val ids = mgr.getAppWidgetIds(ComponentName(appCtx, MdiHomeWidgetProvider::class.java))
            val am = appCtx.getSystemService(Context.ALARM_SERVICE) as? android.app.AlarmManager ?: return
            val intent = Intent(appCtx, MdiHomeWidgetProvider::class.java).apply {
                action = ACTION_TICK
            }
            val pi = PendingIntent.getBroadcast(
                appCtx,
                9042,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            if (ids.isEmpty()) {
                am.cancel(pi)
                return
            }
            val triggerAt = System.currentTimeMillis() + 60_000L
            am.set(android.app.AlarmManager.RTC, triggerAt, pi)
        }
    }

    override fun onEnabled(context: Context) {
        super.onEnabled(context)
        requestUpdate(context)
        scheduleNextTick(context)
    }

    override fun onDisabled(context: Context) {
        super.onDisabled(context)
        scheduleNextTick(context)
    }

    override fun onAppWidgetOptionsChanged(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetId: Int,
        newOptions: android.os.Bundle
    ) {
        super.onAppWidgetOptionsChanged(context, appWidgetManager, appWidgetId, newOptions)
        onUpdate(context, appWidgetManager, intArrayOf(appWidgetId))
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        val action = intent.action
        if (action == ACTION_UPDATE ||
            action == ACTION_TICK ||
            action == AppWidgetManager.ACTION_APPWIDGET_UPDATE ||
            action == Intent.ACTION_BOOT_COMPLETED ||
            action == Intent.ACTION_LOCKED_BOOT_COMPLETED ||
            action == Intent.ACTION_TIME_CHANGED ||
            action == Intent.ACTION_TIMEZONE_CHANGED
        ) {
            val mgr = AppWidgetManager.getInstance(context)
            val ids = mgr.getAppWidgetIds(ComponentName(context, MdiHomeWidgetProvider::class.java))
            if (ids.isNotEmpty()) {
                onUpdate(context, mgr, ids)
                scheduleNextTick(context)
            }
        }
    }

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        for (appWidgetId in appWidgetIds) {
            val opts = appWidgetManager.getAppWidgetOptions(appWidgetId)
            val minW = opts.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 320).coerceAtLeast(220)
            val minH = opts.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 150).coerceAtLeast(110)
            val ratio = (minH.toFloat() / minW.toFloat()).coerceIn(0.35f, 0.85f)
            val pxW = 640
            val pxH = (pxW * ratio).toInt().coerceIn(220, 420)

            val views = RemoteViews(context.packageName, app.aaps.R.layout.mdi_home_widget_layout)
            try {
                val bmp = renderWidgetBitmap(context, pxW, pxH)
                views.setViewVisibility(app.aaps.R.id.mdi_widget_placeholder, android.view.View.GONE)
                views.setImageViewBitmap(app.aaps.R.id.mdi_widget_image, bmp)
            } catch (_: Throwable) {
                views.setViewVisibility(app.aaps.R.id.mdi_widget_placeholder, android.view.View.VISIBLE)
            }

            val launchIntent = Intent(context, MainActivity::class.java).apply {
                action = Intent.ACTION_MAIN
                addCategory(Intent.CATEGORY_LAUNCHER)
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED
            }
            val pi = PendingIntent.getActivity(
                context,
                appWidgetId,
                launchIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            views.setOnClickPendingIntent(app.aaps.R.id.mdi_widget_root, pi)
            views.setOnClickPendingIntent(app.aaps.R.id.mdi_widget_image, pi)

            val calcIntent = Intent(context, MainActivity::class.java).apply {
                action = "app.aaps.ACTION_SHORTCUT_CALCULATE"
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            val calcPi = PendingIntent.getActivity(
                context,
                appWidgetId + 10000,
                calcIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            views.setOnClickPendingIntent(app.aaps.R.id.mdi_widget_btn_calc, calcPi)

            val insulinIntent = Intent(context, MainActivity::class.java).apply {
                action = "app.aaps.ACTION_SHORTCUT_INSULIN"
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            val insulinPi = PendingIntent.getActivity(
                context,
                appWidgetId + 20000,
                insulinIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            views.setOnClickPendingIntent(app.aaps.R.id.mdi_widget_btn_insulin, insulinPi)

            appWidgetManager.updateAppWidget(appWidgetId, views)

        }
        if (appWidgetIds.isNotEmpty()) {
            scheduleNextTick(context)
        }
    }

    private fun renderWidgetBitmap(context: Context, widthPx: Int, heightPx: Int): Bitmap {
        val bmp = Bitmap.createBitmap(widthPx, heightPx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val w = widthPx.toFloat()
        val h = heightPx.toFloat()

        val prefs = context.getSharedPreferences("mdi_home_widget_prefs", Context.MODE_PRIVATE)
        val sgv = prefs.getString("sgv", "---") ?: "---"
        val arrow = prefs.getString("arrow", "→") ?: "→"
        val delta = prefs.getString("delta", "--") ?: "--"
        val bgColor = prefs.getInt("color", Color.WHITE)
        val bgTs = prefs.getLong("bg_ts", 0L)
        val iobSum = prefs.getString("iob_sum", "--") ?: "--"
        val iobDetail = prefs.getString("iob_detail", "") ?: ""
        val cob = prefs.getString("cob", "--") ?: "--"
        val highVal = prefs.getFloat("high", 180f).toDouble()
        val lowVal = prefs.getFloat("low", 70f).toDouble()
        val ptsJson = prefs.getString("points_json", "[]") ?: "[]"
        val trJson = prefs.getString("treats_json", "[]") ?: "[]"

        // カード背景（mdi_home_widget_prefs の bg_color_rgb と bg_opacity: 0〜100% で色＆透過調整可能）
        val bgRgbHex = prefs.getString("bg_color_rgb", "#141920") ?: "#141920"
        val baseRgb = try {
            Color.parseColor(bgRgbHex)
        } catch (_: Exception) {
            Color.parseColor("#141920")
        }
        val opacityPct = prefs.getInt("bg_opacity", 90).coerceIn(0, 100)
        val bgAlpha = (opacityPct * 255 / 100).coerceIn(0, 255)
        val borderAlpha = ((opacityPct * 255 / 100) * 0.85f).toInt().coerceIn(0, 255)
        if (bgAlpha > 0) {
            val cardPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(bgAlpha, Color.red(baseRgb), Color.green(baseRgb), Color.blue(baseRgb))
                style = Paint.Style.FILL
            }
            val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(borderAlpha, 0x30, 0x38, 0x46)
                strokeWidth = 2f
                style = Paint.Style.STROKE
            }
            val rect = RectF(2f, 2f, w - 2f, h - 2f)
            canvas.drawRoundRect(rect, 28f, 28f, cardPaint)
            canvas.drawRoundRect(rect, 28f, 28f, borderPaint)
        }

        val headerH = (h * 0.34f).coerceIn(58f, 110f)
        val pad = 20f

        // 左上：血糖値・矢印・デルタ・経過時間
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = bgColor
            textSize = (headerH * 0.56f).coerceIn(30f, 56f)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val bgMainText = "$sgv $arrow"
        canvas.drawText(bgMainText, pad, headerH * 0.62f, bgPaint)
        val bgMainW = bgPaint.measureText(bgMainText)

        val subPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#9AA5B1")
            textSize = (headerH * 0.27f).coerceIn(16f, 26f)
        }
        val ageText = if (bgTs > 0L) {
            val mins = ((System.currentTimeMillis() - bgTs) / 60_000L).coerceAtLeast(0L)
            "($delta)  ${mins}m"
        } else {
            "($delta)"
        }
        canvas.drawText(ageText, pad + bgMainW + 12f, headerH * 0.58f, subPaint)

        // 右上：IOB（合計＋内訳）と COB
        val iobPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#29B6F6")
            textSize = (headerH * 0.30f).coerceIn(18f, 30f)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textAlign = Paint.Align.RIGHT
        }
        val cobPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#FFA726")
            textSize = (headerH * 0.30f).coerceIn(18f, 30f)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textAlign = Paint.Align.RIGHT
        }
        val detailPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#8899A6")
            textSize = (headerH * 0.21f).coerceIn(13f, 20f)
            textAlign = Paint.Align.RIGHT
        }
        canvas.drawText("COB: $cob", w - pad, headerH * 0.44f, cobPaint)
        val cobW = cobPaint.measureText("COB: $cob")
        canvas.drawText("IOB: $iobSum", w - pad - cobW - 18f, headerH * 0.44f, iobPaint)
        if (iobDetail.isNotBlank()) {
            canvas.drawText(iobDetail, w - pad, headerH * 0.78f, detailPaint)
        }

        // 下段：設定時間範囲（2h〜6h）血糖推移グラフ
        val graphHours = prefs.getInt("graph_hours", 6).coerceIn(2, 6)
        val gLeft = 48f
        val gRight = w - 18f
        val gTop = headerH + 6f
        val gBottom = h - 18f
        val gW = (gRight - gLeft).coerceAtLeast(40f)
        val gH = (gBottom - gTop).coerceAtLeast(30f)

        val now = System.currentTimeMillis()
        val spanMs = graphHours * 3600_000L
        val startT = now - spanMs

        val ptsArr = JSONArray(ptsJson)
        var maxPt = highVal * 1.15
        var minPt = lowVal * 0.75
        var visiblePtCount = 0
        for (i in 0 until ptsArr.length()) {
            val obj = ptsArr.getJSONObject(i)
            if (obj.optLong("t") < startT) continue
            visiblePtCount++
            val v = obj.optDouble("v", 100.0)
            if (v > maxPt) maxPt = v + 10.0
            if (v < minPt) minPt = (v - 10.0).coerceAtLeast(30.0)
        }
        val spanY = (maxPt - minPt).coerceAtLeast(10.0)

        fun toX(ts: Long): Float =
            gLeft + ((ts - startT).toFloat() / spanMs.toFloat()).coerceIn(0f, 1f) * gW

        fun toY(v: Double): Float =
            gTop + (1f - ((v - minPt) / spanY).toFloat().coerceIn(0f, 1f)) * gH

        val rangePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#38444D")
            strokeWidth = 2f
            style = Paint.Style.STROKE
            pathEffect = DashPathEffect(floatArrayOf(8f, 8f), 0f)
        }
        val axisPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#788896")
            textSize = 18f
            textAlign = Paint.Align.RIGHT
        }
        val yHigh = toY(highVal)
        val yLow = toY(lowVal)
        canvas.drawLine(gLeft, yHigh, gRight, yHigh, rangePaint)
        canvas.drawLine(gLeft, yLow, gRight, yLow, rangePaint)
        canvas.drawText(String.format(Locale.US, "%.0f", highVal), gLeft - 6f, yHigh + 6f, axisPaint)
        canvas.drawText(String.format(Locale.US, "%.0f", lowVal), gLeft - 6f, yLow + 6f, axisPaint)

        // グラフ枠上部の右端に現在の表示時間範囲（2h〜6h）を大きく表示
        val spanLabelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#CFD8DC")
            textSize = 21f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textAlign = Paint.Align.RIGHT
        }
        canvas.drawText("${graphHours}h", gRight - 4f, gTop + 6f, spanLabelPaint)

        if (visiblePtCount == 0) {
            axisPaint.textAlign = Paint.Align.CENTER
            canvas.drawText("Open AAPS to sync graph (${graphHours}h)", gLeft + gW / 2f, (yHigh + yLow) / 2f + 6f, axisPaint)
            return bmp
        }

        val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#4FC3F7")
            strokeWidth = 3.5f
            style = Paint.Style.STROKE
        }
        val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }
        val path = Path()
        var started = false
        for (i in 0 until ptsArr.length()) {
            val obj = ptsArr.getJSONObject(i)
            val ts = obj.optLong("t")
            if (ts < startT) continue
            val x = toX(ts)
            val y = toY(obj.optDouble("v"))
            if (!started) {
                path.moveTo(x, y)
                started = true
            } else {
                path.lineTo(x, y)
            }
        }
        canvas.drawPath(path, linePaint)

        for (i in 0 until ptsArr.length()) {
            val obj = ptsArr.getJSONObject(i)
            val ts = obj.optLong("t")
            if (ts < startT) continue
            dotPaint.color = obj.optInt("c", Color.WHITE)
            canvas.drawCircle(toX(ts), toY(obj.optDouble("v")), 4f, dotPaint)
        }

        // ボーラス（上・水色三角▲）・カーボ（下・オレンジ三角▲）マーカー（ダッシュボード統一）
        val trArr = JSONArray(trJson)
        val triHalfW = 6.5f
        val triH = 10f
        for (i in 0 until trArr.length()) {
            val obj = trArr.getJSONObject(i)
            val ts = obj.optLong("t")
            if (ts < startT) continue
            val tx = toX(ts)
            if (obj.optDouble("b", 0.0) > 0.0) {
                dotPaint.color = Color.parseColor("#29B6F6")
                val topY = gTop + 2f
                val path = Path().apply {
                    moveTo(tx, topY)
                    lineTo(tx - triHalfW, topY + triH)
                    lineTo(tx + triHalfW, topY + triH)
                    close()
                }
                canvas.drawPath(path, dotPaint)
            }
            if (obj.optDouble("c", 0.0) > 0.0) {
                dotPaint.color = Color.parseColor("#FFA726")
                val botY = gBottom - 2f
                val path = Path().apply {
                    moveTo(tx, botY - triH)
                    lineTo(tx - triHalfW, botY)
                    lineTo(tx + triHalfW, botY)
                    close()
                }
                canvas.drawPath(path, dotPaint)
            }
        }
        return bmp
    }
}
