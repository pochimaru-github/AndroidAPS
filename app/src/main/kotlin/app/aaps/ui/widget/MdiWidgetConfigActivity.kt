package app.aaps.ui.widget

import android.app.Activity
import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.Editable
import android.text.InputFilter
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import java.util.Locale

class MdiWidgetConfigActivity : AppCompatActivity() {

    private var appWidgetId = AppWidgetManager.INVALID_APPWIDGET_ID

    private data class ColorPreset(val name: String, val rgbHex: String, val r: Int, val g: Int, val b: Int)

    private val presets = listOf(
        ColorPreset("Dark Navy", "#141920", 0x14, 0x19, 0x20),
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

        requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
        supportActionBar?.hide()
        appWidgetId = intent?.extras?.getInt(
            AppWidgetManager.EXTRA_APPWIDGET_ID,
            AppWidgetManager.INVALID_APPWIDGET_ID
        ) ?: AppWidgetManager.INVALID_APPWIDGET_ID

        val prefs = getSharedPreferences("mdi_home_widget_prefs", Context.MODE_PRIVATE)
        var selectedRgb = (prefs.getString("bg_color_rgb", "#141920") ?: "#141920").uppercase(Locale.US)
        var selectedOpacity = prefs.getInt("bg_opacity", 90).coerceIn(0, 100)
        var selectedHours = prefs.getInt("graph_hours", 6).coerceIn(2, 6)

        fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

        val outerRoot = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#12161C"))
        }
        val headerBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(10), dp(18), dp(8))
        }
        val backBtn = TextView(this).apply {
            text = "←"
            textSize = 22f
            setTypeface(null, android.graphics.Typeface.BOLD)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(dp(10), dp(4), dp(14), dp(4))
            setOnClickListener { finish() }
        }
        val titleTv = TextView(this).apply {
            text = "AAPS Graph (MDI) Settings"
            textSize = 18f
            setTypeface(null, android.graphics.Typeface.BOLD)
            setTextColor(Color.WHITE)
        }
        headerBar.addView(backBtn)
        headerBar.addView(titleTv)
        outerRoot.addView(headerBar)
        val rootScroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(14), dp(18), dp(12))
        }
        rootScroll.addView(root)

        // ライブプレビューカード
        val previewBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(14), dp(12), dp(14))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(76)).apply {
                bottomMargin = dp(14)
            }
        }
        val previewText = TextView(this).apply {
            text = "112 → (+2)   IOB: 1.50U  COB: 20g"
            textSize = 14.5f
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
                cornerRadius = dp(12).toFloat()
                setStroke(dp(1), Color.argb(borderAlpha, 0x60, 0x7D, 0x8B))
            }
            val luminance = (0.299 * Color.red(parsed) + 0.587 * Color.green(parsed) + 0.114 * Color.blue(parsed))
            previewText.setTextColor(if (luminance > 150 && selectedOpacity > 45) Color.BLACK else Color.WHITE)
        }

        root.addView(previewBox)

        // 背景色選択セクション（2列×4行）
        root.addView(TextView(this).apply {
            text = "Background Color"
            textSize = 14f
            setTypeface(null, android.graphics.Typeface.BOLD)
            setTextColor(Color.WHITE)
            setPadding(0, 0, 0, dp(8))
        })

        val colorButtons = ArrayList<Pair<String, TextView>>()
        var customBtnRef: TextView? = null
        fun refreshColorSelection() {
            val matchedPreset = presets.any { it.rgbHex.equals(selectedRgb, ignoreCase = true) }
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
            customBtnRef?.let { cBtn ->
                val isCustomSel = !matchedPreset
                val parsed = try { Color.parseColor(selectedRgb) } catch (_: Exception) { Color.parseColor("#263238") }
                val bgCol = if (isCustomSel) parsed else Color.parseColor("#1E242B")
                val lum = (0.299 * Color.red(bgCol) + 0.587 * Color.green(bgCol) + 0.114 * Color.blue(bgCol))
                cBtn.text = if (isCustomSel) "Custom ($selectedRgb)" else "Custom Color..."
                cBtn.setTextColor(if (isCustomSel && lum > 150) Color.BLACK else Color.WHITE)
                cBtn.background = GradientDrawable().apply {
                    setColor(bgCol)
                    cornerRadius = dp(8).toFloat()
                    setStroke(
                        if (isCustomSel) dp(3) else dp(1),
                        if (isCustomSel) Color.parseColor("#29B6F6") else Color.parseColor("#607D8B")
                    )
                }
            }
        }
        
        fun showCustomColorPickerDialog() {
            val initCol = try { Color.parseColor(selectedRgb) } catch (_: Exception) { Color.parseColor("#141920") }
            var curR = Color.red(initCol)
            var curG = Color.green(initCol)
            var curB = Color.blue(initCol)
            var isSyncingText = false

            val dlgBox = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(20), dp(14), dp(20), dp(8))
            }
            val swatchView = TextView(this).apply {
                gravity = Gravity.CENTER
                textSize = 13f
                setTypeface(null, android.graphics.Typeface.BOLD)
                layoutParams = LinearLayout.LayoutParams(0, dp(42), 1f).apply { marginEnd = dp(8) }
            }
            val hexInput = EditText(this).apply {
                hint = "#RRGGBB"
                textSize = 15f
                gravity = Gravity.CENTER
                isSingleLine = true
                imeOptions = EditorInfo.IME_ACTION_DONE
                filters = arrayOf(InputFilter.LengthFilter(7))
                setSelectAllOnFocus(true)
                setOnClickListener { selectAll() }
                layoutParams = LinearLayout.LayoutParams(dp(115), dp(42)).apply { marginStart = dp(10) }
            }
            val previewAndHexRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(10) }
                addView(swatchView)
                addView(hexInput)
            }
            lateinit var rSeek: SeekBar
            lateinit var gSeek: SeekBar
            lateinit var bSeek: SeekBar
            lateinit var rLabel: TextView
            lateinit var gLabel: TextView
            lateinit var bLabel: TextView

            fun syncPickerUi(updateHexField: Boolean) {
                val hex = String.format(Locale.US, "#%02X%02X%02X", curR, curG, curB)
                val col = Color.rgb(curR, curG, curB)
                val lum = (0.299 * curR + 0.587 * curG + 0.114 * curB)
                swatchView.text = hex
                swatchView.setTextColor(if (lum > 150) Color.BLACK else Color.WHITE)
                swatchView.background = GradientDrawable().apply {
                    setColor(col)
                    cornerRadius = dp(8).toFloat()
                    setStroke(dp(1), Color.parseColor("#607D8B"))
                }
                rLabel.text = "R: $curR"
                gLabel.text = "G: $curG"
                bLabel.text = "B: $curB"
                if (updateHexField) {
                    isSyncingText = true
                    hexInput.setText(hex)
                    hexInput.setSelection(hex.length)
                    isSyncingText = false
                }
            }

            fun makeChannelRow(initVal: Int, onChange: (Int) -> Unit): Pair<LinearLayout, Pair<TextView, SeekBar>> {
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) }
                }
                val lbl = TextView(this).apply {
                    textSize = 13f
                    layoutParams = LinearLayout.LayoutParams(dp(56), ViewGroup.LayoutParams.WRAP_CONTENT)
                }
                val sb = SeekBar(this).apply {
                    max = 255
                    progress = initVal
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                        override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                            if (fromUser) { onChange(p); syncPickerUi(true) }
                        }
                        override fun onStartTrackingTouch(s: SeekBar?) {}
                        override fun onStopTrackingTouch(s: SeekBar?) {}
                    })
                }
                row.addView(lbl); row.addView(sb)
                return row to (lbl to sb)
            }

            val (rRow, rPair) = makeChannelRow(curR) { curR = it }
            val (gRow, gPair) = makeChannelRow(curG) { curG = it }
            val (bRow, bPair) = makeChannelRow(curB) { curB = it }
            rLabel = rPair.first; rSeek = rPair.second
            gLabel = gPair.first; gSeek = gPair.second
            bLabel = bPair.first; bSeek = bPair.second

            hexInput.addTextChangedListener(object : TextWatcher {
                override fun afterTextChanged(s: Editable?) {
                    if (isSyncingText) return
                    val raw = s?.toString()?.trim() ?: return
                    val norm = if (raw.startsWith("#")) raw else "#$raw"
                    if (norm.length == 7) {
                        try {
                            val c = Color.parseColor(norm)
                            curR = Color.red(c); curG = Color.green(c); curB = Color.blue(c)
                            rSeek.progress = curR; gSeek.progress = curG; bSeek.progress = curB
                            syncPickerUi(false)
                        } catch (_: Exception) {}
                    }
                }
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            })

            dlgBox.addView(previewAndHexRow)
            dlgBox.addView(rRow); dlgBox.addView(gRow); dlgBox.addView(bRow)
            syncPickerUi(true)

            AlertDialog.Builder(this)
                .setTitle("Custom Background Color")
                .setView(dlgBox)
                .setPositiveButton("OK") { _, _ ->
                    selectedRgb = String.format(Locale.US, "#%02X%02X%02X", curR, curG, curB)
                    refreshColorSelection()
                    updatePreview()
                }
                .setNegativeButton("Cancel", null)
                .show()
        }

        val totalSlots = presets.size + 1
        for (rowIdx in 0 until (totalSlots + 1) / 2) {
            val gridRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(6) }
            }
            for (colIdx in 0..1) {
                val slotIdx = rowIdx * 2 + colIdx
                val cellLp = LinearLayout.LayoutParams(0, dp(40), 1f).apply {
                    if (colIdx == 0) marginEnd = dp(4) else marginStart = dp(4)
                }
                if (slotIdx < presets.size) {
                    val p = presets[slotIdx]
                    val itemBtn = TextView(this).apply {
                        text = p.name
                        textSize = 13f
                        gravity = Gravity.CENTER
                        setTypeface(null, android.graphics.Typeface.BOLD)
                        val lum = (0.299 * p.r + 0.587 * p.g + 0.114 * p.b)
                        setTextColor(if (lum > 150) Color.BLACK else Color.WHITE)
                        layoutParams = cellLp
                        setOnClickListener {
                            selectedRgb = p.rgbHex
                            refreshColorSelection()
                            updatePreview()
                        }
                    }
                    colorButtons.add(p.rgbHex to itemBtn)
                    gridRow.addView(itemBtn)
                } else {
                    val customBtn = TextView(this).apply {
                        text = "Custom Color..."
                        textSize = 13f
                        gravity = Gravity.CENTER
                        setTypeface(null, android.graphics.Typeface.BOLD)
                        layoutParams = cellLp
                        setOnClickListener { showCustomColorPickerDialog() }
                    }
                    customBtnRef = customBtn
                    gridRow.addView(customBtn)
                }
            }
            root.addView(gridRow)
        }

        // 透過度スライダー ＋ 数値直接入力欄
        root.addView(TextView(this).apply {
            text = "Background Opacity (0% = Transparent)"
            textSize = 14f
            setTypeface(null, android.graphics.Typeface.BOLD)
            setTextColor(Color.WHITE)
            setPadding(0, dp(10), 0, dp(6))
        })

        val opacityRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        var isUpdatingOpacityUi = false
        lateinit var seekBar: SeekBar
        val opacityInput = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            imeOptions = EditorInfo.IME_ACTION_DONE
            gravity = Gravity.CENTER
            textSize = 15f
            setTextColor(Color.WHITE)
            filters = arrayOf(InputFilter.LengthFilter(3))
            setText(selectedOpacity.toString())
            setSelectAllOnFocus(true)
            setOnClickListener { selectAll() }
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#1E242B"))
                cornerRadius = dp(6).toFloat()
                setStroke(dp(1), Color.parseColor("#455A64"))
            }
            setPadding(dp(6), dp(6), dp(6), dp(6))
            layoutParams = LinearLayout.LayoutParams(dp(56), ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(8) }
        }
        seekBar = SeekBar(this).apply {
            max = 100
            progress = selectedOpacity
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (isUpdatingOpacityUi) return
                    selectedOpacity = progress.coerceIn(0, 100)
                    isUpdatingOpacityUi = true
                    opacityInput.setText(selectedOpacity.toString())
                    opacityInput.setSelection(opacityInput.text.length)
                    isUpdatingOpacityUi = false
                    updatePreview()
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        }
        opacityInput.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) {
                if (isUpdatingOpacityUi) return
                val parsed = s?.toString()?.toIntOrNull() ?: return
                val clamped = parsed.coerceIn(0, 100)
                selectedOpacity = clamped
                isUpdatingOpacityUi = true
                seekBar.progress = clamped
                if (parsed != clamped) {
                    opacityInput.setText(clamped.toString())
                    opacityInput.setSelection(opacityInput.text.length)
                }
                isUpdatingOpacityUi = false
                updatePreview()
            }
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
        })
        opacityRow.addView(seekBar)
        opacityRow.addView(opacityInput)
        opacityRow.addView(TextView(this).apply {
            text = "%"
            textSize = 15f
            setTextColor(Color.WHITE)
            setPadding(dp(4), 0, 0, 0)
        })
        root.addView(opacityRow)

        // グラフ表示時間範囲（2h〜6h）選択セクション
        root.addView(TextView(this).apply {
            text = "Graph Time Range"
            textSize = 14f
            setTypeface(null, android.graphics.Typeface.BOLD)
            setTextColor(Color.WHITE)
            setPadding(0, dp(12), 0, dp(6))
        })

        val hourButtons = ArrayList<Pair<Int, TextView>>()
        fun refreshHourSelection() {
            for ((hVal, hBtn) in hourButtons) {
                val isSel = (hVal == selectedHours)
                hBtn.setTextColor(if (isSel) Color.BLACK else Color.WHITE)
                hBtn.background = GradientDrawable().apply {
                    setColor(if (isSel) Color.parseColor("#29B6F6") else Color.parseColor("#1E242B"))
                    cornerRadius = dp(8).toFloat()
                    setStroke(dp(1), if (isSel) Color.parseColor("#29B6F6") else Color.parseColor("#455A64"))
                }
            }
        }

        val hoursRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        for (hVal in 2..6) {
            val hBtn = TextView(this).apply {
                text = "${hVal}h"
                textSize = 13.5f
                setTypeface(null, android.graphics.Typeface.BOLD)
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(0, dp(38), 1f).apply {
                    if (hVal > 2) marginStart = dp(4)
                    if (hVal < 6) marginEnd = dp(4)
                }
                setOnClickListener {
                    selectedHours = hVal
                    refreshHourSelection()
                }
            }
            hourButtons.add(hVal to hBtn)
            hoursRow.addView(hBtn)
        }
        refreshHourSelection()
        root.addView(hoursRow)

        // 下部固定ボタンバー（スクロール不要で常時表示）
        val footerBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor("#181D24"))
            setPadding(dp(18), dp(10), dp(18), dp(12))
        }
        val cancelBtn = Button(this).apply {
            text = "Cancel"
            setOnClickListener { finish() }
        }
        val saveBtn = Button(this).apply {
            text = "Save"
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(12) }
            setOnClickListener {
                prefs.edit()
                    .putString("bg_color_rgb", selectedRgb)
                    .putInt("bg_opacity", selectedOpacity)
                    .putInt("graph_hours", selectedHours)
                    .apply()
                MdiHomeWidgetProvider.requestUpdate(this@MdiWidgetConfigActivity)
                if (appWidgetId != AppWidgetManager.INVALID_APPWIDGET_ID) {
                    val resultValue = Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
                    setResult(Activity.RESULT_OK, resultValue)
                }
                finish()
            }
        }
        footerBar.addView(cancelBtn)
        footerBar.addView(saveBtn)
        outerRoot.addView(rootScroll)
        outerRoot.addView(footerBar)

        refreshColorSelection()
        updatePreview()
        setContentView(outerRoot)
    }
}
