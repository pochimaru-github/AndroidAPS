package app.aaps.ui.widget

import android.app.Activity
import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity

class MdiWidgetConfigActivity : AppCompatActivity() {

    private var appWidgetId = AppWidgetManager.INVALID_APPWIDGET_ID

    private data class ColorPreset(val name: String, val rgbHex: String, val r: Int, val g: Int, val b: Int)

    private val presets = listOf(
        ColorPreset("Dark Navy (Default)", "#141920", 0x14, 0x19, 0x20),
        ColorPreset("Pure Black", "#000000", 0x00, 0x00, 0x00),
        ColorPreset("Midnight Blue", "#0D2137", 0x0D, 0x21, 0x37),
        ColorPreset("Charcoal Gray", "#263238", 0x26, 0x32, 0x38),
        ColorPreset("Dark Green", "#102820", 0x10, 0x28, 0x20),
        ColorPreset("Light Gray", "#E0E6ED", 0xE0, 0xE6, 0xED),
        ColorPreset("Pure White", "#FFFFFF", 0xFF, 0xFF, 0xFF)
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setResult(Activity.RESULT_CANCELED)

        appWidgetId = intent?.extras?.getInt(
            AppWidgetManager.EXTRA_APPWIDGET_ID,
            AppWidgetManager.INVALID_APPWIDGET_ID
        ) ?: AppWidgetManager.INVALID_APPWIDGET_ID

        title = "AAPS MDI Widget Settings"

        val prefs = getSharedPreferences("mdi_home_widget_prefs", Context.MODE_PRIVATE)
        var selectedRgb = prefs.getString("bg_color_rgb", "#141920") ?: "#141920"
        var selectedOpacity = prefs.getInt("bg_opacity", 90).coerceIn(0, 100)

        fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

        val rootScroll = ScrollView(this).apply {
            setBackgroundColor(Color.parseColor("#12161C"))
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(20), dp(20), dp(24))
        }
        rootScroll.addView(root)

        // ライブプレビューカード
        val previewBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(16), dp(20), dp(16), dp(20))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(96)).apply {
                bottomMargin = dp(20)
            }
        }
        val previewText = TextView(this).apply {
            text = "112 → (+2)   IOB: 1.50U  COB: 20g"
            textSize = 15f
            setTypeface(null, android.graphics.Typeface.BOLD)
            gravity = Gravity.CENTER
        }
        previewBox.addView(previewText)

        fun updatePreview() {
            val parsed = try {
                Color.parseColor(selectedRgb)
            } catch (_: Exception) {
                Color.parseColor("#141920")
            }
            val alpha = (selectedOpacity * 255 / 100).coerceIn(0, 255)
            val fillCol = Color.argb(alpha, Color.red(parsed), Color.green(parsed), Color.blue(parsed))
            val borderAlpha = (alpha * 0.85f).toInt().coerceIn(0, 255)
            previewBox.background = GradientDrawable().apply {
                setColor(fillCol)
                cornerRadius = dp(14).toFloat()
                setStroke(dp(1), Color.argb(borderAlpha, 0x60, 0x7D, 0x8B))
            }
            val luminance = (0.299 * Color.red(parsed) + 0.587 * Color.green(parsed) + 0.114 * Color.blue(parsed))
            previewText.setTextColor(if (luminance > 150 && selectedOpacity > 45) Color.BLACK else Color.WHITE)
        }

        root.addView(previewBox)

        // 背景色選択セクション
        root.addView(TextView(this).apply {
            text = "Background Color"
            textSize = 15f
            setTypeface(null, android.graphics.Typeface.BOLD)
            setTextColor(Color.WHITE)
            setPadding(0, 0, 0, dp(8))
        })

        val colorButtons = ArrayList<Pair<String, TextView>>()
        fun refreshColorSelection() {
            for ((hex, btn) in colorButtons) {
                val isSel = hex.equals(selectedRgb, ignoreCase = true)
                val baseCol = Color.parseColor(hex)
                btn.background = GradientDrawable().apply {
                    setColor(baseCol)
                    cornerRadius = dp(8).toFloat()
                    setStroke(
                        if (isSel) dp(3) else dp(1),
                        if (isSel) Color.parseColor("#29B6F6") else Color.parseColor("#455A64")
                    )
                }
            }
        }

        for (p in presets) {
            val itemBtn = TextView(this).apply {
                text = p.name
                textSize = 14f
                setTypeface(null, android.graphics.Typeface.BOLD)
                val lum = (0.299 * p.r + 0.587 * p.g + 0.114 * p.b)
                setTextColor(if (lum > 150) Color.BLACK else Color.WHITE)
                setPadding(dp(14), dp(12), dp(14), dp(12))
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = dp(8)
                }
                setOnClickListener {
                    selectedRgb = p.rgbHex
                    refreshColorSelection()
                    updatePreview()
                }
            }
            colorButtons.add(p.rgbHex to itemBtn)
            root.addView(itemBtn)
        }

        // 透過度スライダーセクション
        val opacityLabel = TextView(this).apply {
            text = "Background Opacity: $selectedOpacity% (0% = Transparent)"
            textSize = 15f
            setTypeface(null, android.graphics.Typeface.BOLD)
            setTextColor(Color.WHITE)
            setPadding(0, dp(14), 0, dp(8))
        }
        val seekBar = SeekBar(this).apply {
            max = 100
            progress = selectedOpacity
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(24)
            }
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                    selectedOpacity = progress
                    opacityLabel.text = "Background Opacity: $progress% (0% = Transparent)"
                    updatePreview()
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        }
        root.addView(opacityLabel)
        root.addView(seekBar)

        // Cancel / Save ボタン行
        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
        }
        val cancelBtn = Button(this).apply {
            text = "Cancel"
            setOnClickListener { finish() }
        }
        val saveBtn = Button(this).apply {
            text = "Save"
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginStart = dp(12)
            }
            setOnClickListener {
                prefs.edit()
                    .putString("bg_color_rgb", selectedRgb)
                    .putInt("bg_opacity", selectedOpacity)
                    .apply()

                MdiHomeWidgetProvider.requestUpdate(this@MdiWidgetConfigActivity)

                if (appWidgetId != AppWidgetManager.INVALID_APPWIDGET_ID) {
                    val resultValue = Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
                    setResult(Activity.RESULT_OK, resultValue)
                }
                finish()
            }
        }
        btnRow.addView(cancelBtn)
        btnRow.addView(saveBtn)
        root.addView(btnRow)

        refreshColorSelection()
        updatePreview()
        setContentView(rootScroll)
    }
}
