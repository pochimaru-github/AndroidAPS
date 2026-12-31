package app.aaps.plugins.main.general.overview

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import android.text.SpannableString
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.Menu
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.CompoundButton
import android.widget.HorizontalScrollView
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.ScrollView
import android.widget.TextView
import androidx.annotation.AttrRes
import androidx.annotation.StringRes
import androidx.appcompat.widget.PopupMenu
import androidx.core.graphics.drawable.toDrawable
import androidx.gridlayout.widget.GridLayout
import app.aaps.core.interfaces.aps.Loop
import app.aaps.core.interfaces.configuration.Config
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.overview.OverviewMenus
import app.aaps.core.interfaces.resources.ResourceHelper
import app.aaps.core.interfaces.rx.bus.RxBus
import app.aaps.core.interfaces.rx.events.EventRefreshOverview
import app.aaps.core.interfaces.rx.events.EventScale
import app.aaps.core.keys.BooleanKey
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.core.utils.HtmlHelper
import app.aaps.plugins.main.R
import app.aaps.plugins.main.general.overview.keys.OverviewStringKey
import com.google.gson.Gson
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class OverviewMenusImpl @Inject constructor(
    private val aapsLogger: AAPSLogger,
    private val rh: ResourceHelper,
    private val preferences: Preferences,
    private val rxBus: RxBus,
    private val config: Config,
    private val loop: Loop
) : OverviewMenus {

    enum class CharTypeData(
        @StringRes val nameId: Int,
        @AttrRes val attrId: Int,
        @AttrRes val attrTextId: Int,
        val primary: Boolean,
        val secondary: Boolean,
        @StringRes val shortnameId: Int,
        val enabledByDefault: Boolean = false,
        var visibility: () -> Boolean = { true }
    ) {

        PRE(R.string.overview_show_predictions, app.aaps.core.ui.R.attr.predictionColor, app.aaps.core.ui.R.attr.menuTextColor, primary = true, secondary = false, shortnameId = R.string.prediction_shortname, enabledByDefault = true),
        TREAT(R.string.overview_show_treatments, app.aaps.core.ui.R.attr.cobColor, app.aaps.core.ui.R.attr.menuTextColor, primary = true, secondary = false, shortnameId = R.string.treatments_shortname, enabledByDefault = true),
        BAS(R.string.overview_show_basals, app.aaps.core.ui.R.attr.basal, app.aaps.core.ui.R.attr.menuTextColor, primary = true, secondary = false, shortnameId = R.string.basal_shortname, enabledByDefault = true),
        IOB(R.string.overview_show_iob, app.aaps.core.ui.R.attr.iobColor, app.aaps.core.ui.R.attr.menuTextColor, primary = true, secondary = false, shortnameId = app.aaps.core.ui.R.string.iob, enabledByDefault = true),
        ACT(R.string.overview_show_activity, app.aaps.core.ui.R.attr.activityColor, app.aaps.core.ui.R.attr.menuTextColor, primary = true, secondary = false, shortnameId = R.string.activity_shortname, enabledByDefault = true),
        ABS(R.string.overview_show_abs_insulin, app.aaps.core.ui.R.attr.iobColor, app.aaps.core.ui.R.attr.menuTextColor, primary = false, secondary = true, shortnameId = R.string.abs_insulin_shortname),
        COB(R.string.overview_show_cob, app.aaps.core.ui.R.attr.cobColor, app.aaps.core.ui.R.attr.menuTextColor, primary = false, secondary = true, shortnameId = app.aaps.core.ui.R.string.cob),
        DEV(R.string.overview_show_deviations, app.aaps.core.ui.R.attr.bgiColor, app.aaps.core.ui.R.attr.menuTextColor, primary = false, secondary = true, shortnameId = R.string.deviation_shortname),
        BGI(R.string.overview_show_bgi, app.aaps.core.ui.R.attr.bgiColor, app.aaps.core.ui.R.attr.menuTextColor, primary = false, secondary = true, shortnameId = R.string.bgi_shortname),
        SEN(R.string.overview_show_sensitivity, app.aaps.core.ui.R.attr.ratioColor, app.aaps.core.ui.R.attr.menuTextColorInverse, primary = false, secondary = true, shortnameId = R.string.sensitivity_shortname),
        VAR_SENS(R.string.overview_show_variable_sens, app.aaps.core.ui.R.attr.ratioColor, app.aaps.core.ui.R.attr.menuTextColorInverse, primary = false, secondary = true, shortnameId = R.string.variable_sensitivity_shortname),
        DEVSLOPE(R.string.overview_show_deviation_slope, app.aaps.core.ui.R.attr.devSlopePosColor, app.aaps.core.ui.R.attr.menuTextColor, primary = false, secondary = true, shortnameId = R.string.devslope_shortname),
        HR(R.string.overview_show_heartRate, app.aaps.core.ui.R.attr.heartRateColor, app.aaps.core.ui.R.attr.menuTextColor, primary = false, secondary = true, shortnameId = R.string.heartRate_shortname),
        STEPS(R.string.overview_show_steps, app.aaps.core.ui.R.attr.stepsColor, app.aaps.core.ui.R.attr.menuTextColor, primary = false, secondary = true, shortnameId = R.string.steps_shortname),
    }

    init {
        CharTypeData.PRE.visibility = { true }
        CharTypeData.DEVSLOPE.visibility = { config.isDev() }
        CharTypeData.VAR_SENS.visibility = { preferences.get(BooleanKey.ApsUseDynamicSensitivity) || (preferences.get(BooleanKey.ApsUseAutoIsfWeights) && config.isDev()) }
        loadGraphConfig()
    }

    companion object {

        const val MAX_GRAPHS = 5 // including main

        fun createCrispInfoIconDrawable(color: Int, strokeWidthPx: Float): Drawable {
            return object : Drawable() {
                private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    this.color = color
                    style = Paint.Style.STROKE
                    strokeWidth = strokeWidthPx
                }
                private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    this.color = color
                    style = Paint.Style.FILL
                }

                override fun draw(canvas: Canvas) {
                    val b = bounds
                    val cx = b.exactCenterX()
                    val cy = b.exactCenterY()
                    val r = (minOf(b.width(), b.height()) / 2f) - strokePaint.strokeWidth
                    if (r <= 0f) return
                    canvas.drawCircle(cx, cy, r, strokePaint)
                    canvas.drawCircle(cx, cy - r * 0.42f, r * 0.13f, fillPaint)
                    val bw = r * 0.22f
                    canvas.drawRect(cx - bw / 2f, cy - r * 0.12f, cx + bw / 2f, cy + r * 0.52f, fillPaint)
                }

                override fun setAlpha(alpha: Int) {
                    strokePaint.alpha = alpha
                    fillPaint.alpha = alpha
                }

                override fun setColorFilter(colorFilter: ColorFilter?) {
                    strokePaint.colorFilter = colorFilter
                    fillPaint.colorFilter = colorFilter
                }

                @Deprecated("Deprecated in Java")
                override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
            }
        }
    }

    override fun enabledTypes(graph: Int): String {
        val r = StringBuilder()
        for (type in CharTypeData.entries)
            if (setting[graph][type.ordinal]) {
                r.append(rh.gs(type.shortnameId))
                r.append(" ")
            }
        return r.toString()
    }

    private var _setting: MutableList<Array<Boolean>> = ArrayList()
        get() = field.also {
            while (it.size < MAX_GRAPHS)
                it.add(Array(CharTypeData.entries.size) { false })
        }

    override val setting: List<Array<Boolean>>
        @Synchronized get() =
            if (!preferences.simpleMode) // implicitly does a list copy and update according to number of graphs
                _setting.toMutableList().also {
                    for (i in it.size - 1 downTo 1) {
                        if (!it[i].any { it })
                            it.removeAt(i)
                    }
                }
            else
                listOf(
                    arrayOf(
                        _setting[0][0],
                        _setting[0][1],
                        _setting[0][2],
                        _setting[0][3],
                        _setting[0][4],
                        false, false, false, false, false, false, false, false, false
                    ),
                    arrayOf(false, false, false, false, false, false, false, false, false, false, false, false, false, false),
                    arrayOf(false, false, false, false, false, true, false, false, false, false, false, false, false, false)
                )

    @Synchronized
    private fun storeGraphConfig() {
        val sts = Gson().toJson(_setting)
        preferences.put(OverviewStringKey.GraphConfig, sts)
        aapsLogger.debug(sts)
    }

    @Synchronized
    override fun loadGraphConfig() {
        assert(CharTypeData.entries.size == OverviewMenus.CharType.entries.size)
        val sts = preferences.get(OverviewStringKey.GraphConfig)
        if (sts.isNotEmpty()) {
            _setting = Gson().fromJson(sts, Array<Array<Boolean>>::class.java).toMutableList()
            // reset when new CharType added
            for (s in _setting)
                if (s.size != OverviewMenus.CharType.entries.size) {
                    _setting = ArrayList<Array<Boolean>>().also { it.add(Array(OverviewMenus.CharType.entries.size) { CharTypeData.entries[it].enabledByDefault }) }
                }
        } else {
            _setting = ArrayList<Array<Boolean>>().also { it.add(Array(OverviewMenus.CharType.entries.size) { CharTypeData.entries[it].enabledByDefault }) }
            if (_setting.isNotEmpty() && _setting[0].size > CharTypeData.ACT.ordinal) {
                _setting[0][CharTypeData.IOB.ordinal] = true
                _setting[0][CharTypeData.ACT.ordinal] = true
            }
        }
    }

    @SuppressLint("SetTextI18n")
    override fun setupChartMenu(chartButton: ImageButton, scaleButton: Button) {
        chartButton.setColorFilter(rh.gac(chartButton.context, app.aaps.core.ui.R.attr.defaultTextColor))
        scaleButton.setCompoundDrawablesWithIntrinsicBounds(
            null,
            null,
            rh.gd(R.drawable.ic_arrow_drop_down_white_24dp)?.also { it.setTint(rh.gac(scaleButton.context, app.aaps.core.ui.R.attr.defaultTextColor)) },
            null
        )
        chartButton.setOnClickListener { v: View ->
            var itemRow = 0
            val popup = PopupWindow(v.context)
            popup.setBackgroundDrawable(rh.gac(chartButton.context, app.aaps.core.ui.R.attr.popupWindowBackground).toDrawable())
            val scrollView = ScrollView(v.context)                        // required to be able to scroll menu on low res screen
            val horizontalScrollView = HorizontalScrollView(v.context)    // Workaround because I was not able to manage first column width for long labels
            horizontalScrollView.addView(scrollView)

            val layout = GridLayout(v.context)
            layout.layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)  // not sure it works

            scrollView.addView(layout)
            layout.columnCount = MAX_GRAPHS

            // insert primary items
            CharTypeData.entries.forEach { m ->
                if (m.visibility.invoke() && m.primary) {
                    createCustomMenuItemView(v.context, m, itemRow, layout, true)
                    itemRow++
                }
            }

            // insert header row + くっきり丸囲み「i」ヘルプボタン（表示項目・サブグラフ説明を復旧）
            var layoutParamsLabel = GridLayout.LayoutParams(GridLayout.spec(itemRow, 1), GridLayout.spec(0, 1))
            val headerRowLayout = LinearLayout(v.context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                val titleTv = TextView(v.context).also {
                    it.text = " ${rh.gs(R.string.graph_menu_divider_header)} "
                    it.maxLines = 3
                }
                val iconColor = titleTv.currentTextColor
                val iconSizePx = rh.dpToPx(18)
                val helpContainer = LinearLayout(v.context).apply {
                    gravity = Gravity.CENTER
                    setPadding(rh.dpToPx(6), rh.dpToPx(4), rh.dpToPx(6), rh.dpToPx(4))
                    contentDescription = "Graph Help"
                    isClickable = true
                    isFocusable = true
                    val iconView = ImageView(v.context).apply {
                        setImageDrawable(createCrispInfoIconDrawable(iconColor, rh.dpToPx(1.5f).toFloat()))
                        scaleType = ImageView.ScaleType.FIT_CENTER
                    }
                    addView(iconView, LinearLayout.LayoutParams(iconSizePx, iconSizePx))
                    setOnClickListener {
                        val helpHtml = "<b>【上段：メイングラフ表示項目（チェックONで表示）】</b><br/>" +
                            "・<b>Predictions</b>（緑/紫点線）：血糖値予測ライン（※血糖値データ・APS演算有効時に表示）<br/>" +
                            "・<b>Treatments</b>（青三角・橙丸）：ボーラス投与量と食事（炭水化物）の記録・数値ラベル<br/>" +
                            "・<b>Long-Acting Basal</b>（濃青帯）：持効型インスリン（Lantus 24h / Tresiba 42h）の基礎レート推移<br/>" +
                            "・<b>Active Insulin Curve (MDI)</b>（白色線）：インスリン活性（効きの強さ・ピーク時間）カーブ<br/><br/>" +
                            "<b>【下段 Graph 1〜4：サブグラフ追加表示】</b><br/>" +
                            "・メイングラフの下に最大4段まで追加グラフを表示できます（1〜4の列にチェックを入れると該当段に表示）。<br/>" +
                            "・<b>Absolute insulin</b>：総インスリン量推移<br/>" +
                            "・<b>COB</b>：残存炭水化物（未吸収糖質）の推移<br/>" +
                            "・<b>Deviations / BGI</b>：血糖変動の偏差・インスリン血糖影響度<br/>" +
                            "・<b>Sensitivity</b>：インスリン感受性（ISF）の変化推移<br/>" +
                            "・<b>Heart rate / Steps</b>：心拍数・歩数データ（連携時）"
                        androidx.appcompat.app.AlertDialog.Builder(v.context)
                            .setTitle("グラフ表示項目ガイド")
                            .setMessage(HtmlHelper.fromHtml(helpHtml))
                            .setPositiveButton("Close", null)
                            .show()
                    }
                }
                addView(titleTv)
                addView(helpContainer)
            }
            layout.addView(headerRowLayout, layoutParamsLabel)

            for (i in 1..(MAX_GRAPHS - 1)) {
                val item = TextView(v.context).also {
                    it.gravity = Gravity.CENTER
                    it.text = "$i"
                }
                layoutParamsLabel = GridLayout.LayoutParams(GridLayout.spec(itemRow, 1), GridLayout.spec(i, 1)).apply {
                    setGravity(Gravity.CENTER)
                }
                layout.addView(item, layoutParamsLabel)
            }
            itemRow++

            // insert secondary items
            CharTypeData.entries.forEach { m ->
                if (m.visibility.invoke() && m.secondary) {
                    createCustomMenuItemView(v.context, m, itemRow, layout, false)
                    itemRow++
                }
            }

            // ウィジェット背景透過設定ボタン（mdi_home_widget_prefs の bg_opacity: 0〜100%）
            val widgetSettingsBtn = Button(v.context).apply {
                text = "Widget Transparency (0–100%)"
                isAllCaps = false
                textSize = 13f
                setPadding(rh.dpToPx(12), rh.dpToPx(6), rh.dpToPx(12), rh.dpToPx(6))
                setOnClickListener {
                    popup.dismiss()
                    showWidgetTransparencyDialog(v.context)
                }
            }
            val widgetBtnParams = GridLayout.LayoutParams(
                GridLayout.spec(itemRow, 1),
                GridLayout.spec(0, MAX_GRAPHS)
            ).apply {
                topMargin = rh.dpToPx(8)
                bottomMargin = rh.dpToPx(4)
                setGravity(Gravity.FILL_HORIZONTAL)
            }
            layout.addView(widgetSettingsBtn, widgetBtnParams)
            itemRow++

            popup.contentView = horizontalScrollView
            // Permettre la fermeture de la PopupWindow en touchant en dehors
            popup.isOutsideTouchable = true
            popup.isFocusable = true
            popup.setOnDismissListener {    // remove empty graphs
                chartButton.setImageResource(R.drawable.ic_arrow_drop_down_white_24dp)
                _setting.let {
                    for (i in it.size - 1 downTo 1) {
                        if (!isSecondary(it[i]))
                            it.removeAt(i)
                    }
                }
                storeGraphConfig()
                rxBus.send(EventRefreshOverview("OnMenuItemClickListener", now = true))
            }
            chartButton.setImageResource(R.drawable.ic_arrow_drop_up_white_24dp)
            popup.showAsDropDown(v)
        }

        scaleButton.setOnClickListener { v: View ->
            val popup = PopupMenu(v.context, v)
            popup.menu.add(Menu.NONE, 6, Menu.NONE, rh.gs(R.string.graph_long_scale_6h))
            popup.menu.add(Menu.NONE, 12, Menu.NONE, rh.gs(R.string.graph_long_scale_12h))
            popup.menu.add(Menu.NONE, 18, Menu.NONE, rh.gs(R.string.graph_long_scale_18h))
            popup.menu.add(Menu.NONE, 24, Menu.NONE, rh.gs(R.string.graph_long_scale_24h))
            popup.setOnMenuItemClickListener {
                // id == Range to display ...
                rxBus.send(EventScale(it.itemId))
                return@setOnMenuItemClickListener true
            }
            scaleButton.setCompoundDrawablesWithIntrinsicBounds(
                null,
                null,
                rh.gd(R.drawable.ic_arrow_drop_up_white_24dp)?.also { it.setTint(rh.gac(v.context, app.aaps.core.ui.R.attr.defaultTextColor)) },
                null
            )
            popup.setOnDismissListener {
                scaleButton.setCompoundDrawablesWithIntrinsicBounds(
                    null,
                    null,
                    rh.gd(R.drawable.ic_arrow_drop_down_white_24dp)?.also { it.setTint(rh.gac(v.context, app.aaps.core.ui.R.attr.defaultTextColor)) },
                    null
                )
            }
            popup.show()
            false
        }
    }

    fun isSecondary(graphArray: Array<Boolean>): Boolean = graphArray.filterIndexed { index, _ -> CharTypeData.entries[index].secondary }.reduce { acc, b -> acc || b }

    private fun createCustomMenuItemView(context: Context, m: CharTypeData, rowIndex: Int, layout: GridLayout, primary: Boolean) {
        var layoutParamsLabel = GridLayout.LayoutParams(GridLayout.spec(rowIndex, 1), GridLayout.spec(0, 1))
        val textView = TextView(context).also {
            it.text = formatedText(m)
            it.maxLines = 3                                                     // don't works currently
        }
        layout.addView(textView, layoutParamsLabel)

        val checkBoxes = mutableListOf<CheckBox>()

        // Create one or 4 checkbox
        for (i in 1..(MAX_GRAPHS - 1)) {
            val item = if (!primary || i == (MAX_GRAPHS - 1)) CheckBox(context) else TextView(context)
            item.id = i
            if (item is CheckBox) {
                if (primary)
                    item.isChecked = _setting[0][m.ordinal]
                else
                    item.isChecked = _setting[i][m.ordinal]
                checkBoxes.add(item)
            }
            layoutParamsLabel = GridLayout.LayoutParams(GridLayout.spec(rowIndex, 1), GridLayout.spec(i, 1))
            layout.addView(item, layoutParamsLabel)
        }

        val checkBoxListener = CompoundButton.OnCheckedChangeListener { buttonView, isChecked ->
            // Update other Checkboxes on same row to allow a curve to only one subgraph
            if (isChecked) {
                checkBoxes.forEach { checkBox ->
                    if (checkBox != buttonView) {
                        checkBox.isChecked = false
                    }
                }
            }
            if (m.primary)
                _setting[0][m.ordinal] = checkBoxes[0].isChecked
            else {
                checkBoxes.forEach { checkBox ->
                    _setting[checkBox.id][m.ordinal] = checkBox.isChecked
                }
            }
            storeGraphConfig()
            rxBus.send(EventRefreshOverview("OnMenuItemClickListener", now = true))
        }

        checkBoxes.forEach { checkBox ->
            checkBox.setOnCheckedChangeListener(checkBoxListener)
        }
    }

    private fun formatedText(m: CharTypeData): SpannableString {
        val (customLabel, customBg, customFg) = when (m) {
            CharTypeData.BAS -> Triple(
                " Long-Acting Basal (Lantus 24h / Tresiba 42h) ",
                android.graphics.Color.parseColor("#1565C0"),
                android.graphics.Color.WHITE
            )
            CharTypeData.IOB -> Triple(
                " Predicted IOB Decay (MDI) ",
                android.graphics.Color.parseColor("#29B6F6"),
                android.graphics.Color.BLACK
            )
            CharTypeData.ACT -> Triple(
                " Active Insulin Curve (MDI) ",
                android.graphics.Color.WHITE,
                android.graphics.Color.BLACK
            )
            else -> Triple(
                " ${rh.gs(m.nameId)} ",
                rh.gac(m.attrId),
                rh.gac(m.attrTextId)
            )
        }
        return SpannableString(customLabel).also {
            it.setSpan(ForegroundColorSpan(customFg), 0, it.length, 0)
            it.setSpan(BackgroundColorSpan(customBg), 0, it.length, 0)
        }
    }

    override fun isEnabledIn(type: OverviewMenus.CharType): Int {
        val settingsCopy = setting
        val numOfGraphs = settingsCopy.size // 1 main + x secondary
        for (g in 0 until numOfGraphs) if (settingsCopy[g][type.ordinal]) return g
        return -1
    }

    override fun scaleString(rangeToDisplay: Int): String = when (rangeToDisplay) {
        6    -> rh.gs(R.string.graph_scale_6h)
        12   -> rh.gs(R.string.graph_scale_12h)
        18   -> rh.gs(R.string.graph_scale_18h)
        24   -> rh.gs(R.string.graph_scale_24h)
        else -> ""
    }

    private fun showWidgetTransparencyDialog(context: Context) {
        val prefs = context.getSharedPreferences("mdi_home_widget_prefs", Context.MODE_PRIVATE)
        val currentOpacity = prefs.getInt("bg_opacity", 90).coerceIn(0, 100)

        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(rh.dpToPx(24), rh.dpToPx(16), rh.dpToPx(24), rh.dpToPx(8))
        }
        val valueLabel = TextView(context).apply {
            text = "Background Opacity: $currentOpacity% (0% = Transparent)"
            textSize = 15f
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(0, 0, 0, rh.dpToPx(12))
        }
        val seekBar = android.widget.SeekBar(context).apply {
            max = 100
            progress = currentOpacity
            setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: android.widget.SeekBar?, progress: Int, fromUser: Boolean) {
                    valueLabel.text = "Background Opacity: $progress% (0% = Transparent)"
                }
                override fun onStartTrackingTouch(sb: android.widget.SeekBar?) {}
                override fun onStopTrackingTouch(sb: android.widget.SeekBar?) {}
            })
        }
        container.addView(valueLabel)
        container.addView(seekBar)

        androidx.appcompat.app.AlertDialog.Builder(context)
            .setTitle("AAPS MDI Widget Background")
            .setView(container)
            .setPositiveButton("OK") { _, _ ->
                prefs.edit().putInt("bg_opacity", seekBar.progress).apply()
                val updateIntent = android.content.Intent("app.aaps.ACTION_UPDATE_MDI_WIDGET").apply {
                    setPackage(context.packageName)
                }
                context.sendBroadcast(updateIntent)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

}

