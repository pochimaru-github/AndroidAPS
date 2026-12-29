package app.aaps.ui.dialogs

import android.content.Context
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import app.aaps.core.data.model.TE
import app.aaps.core.data.ue.Action
import app.aaps.core.data.ue.Sources
import app.aaps.core.interfaces.aps.Loop
import app.aaps.core.interfaces.automation.Automation
import app.aaps.core.interfaces.configuration.Config
import app.aaps.core.interfaces.constraints.ConstraintsChecker
import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.logging.UserEntryLogger
import app.aaps.core.interfaces.plugin.ActivePlugin
import app.aaps.core.interfaces.profile.ProfileFunction
import app.aaps.core.interfaces.profile.ProfileUtil
import app.aaps.core.interfaces.protection.ProtectionCheck
import app.aaps.core.interfaces.pump.DetailedBolusInfo
import app.aaps.core.interfaces.queue.CommandQueue
import app.aaps.core.interfaces.resources.ResourceHelper
import app.aaps.core.interfaces.rx.bus.RxBus
import app.aaps.core.interfaces.rx.events.EventRefreshOverview
import app.aaps.core.interfaces.ui.UiInteraction
import app.aaps.core.interfaces.utils.DecimalFormatter
import app.aaps.core.interfaces.utils.SafeParse
import app.aaps.core.objects.constraints.ConstraintObject
import app.aaps.core.objects.extensions.formatColor
import app.aaps.core.ui.dialogs.OKDialog
import app.aaps.core.ui.elements.NumberPicker
import app.aaps.core.ui.toast.ToastUtils
import app.aaps.core.utils.HtmlHelper
import app.aaps.ui.R
import app.aaps.ui.databinding.DialogTreatmentBinding
import com.google.common.base.Joiner
import io.reactivex.rxjava3.core.Completable
import io.reactivex.rxjava3.disposables.CompositeDisposable
import io.reactivex.rxjava3.kotlin.plusAssign
import java.text.DecimalFormat
import java.util.LinkedList
import javax.inject.Inject
import kotlin.math.abs

class InsulinDialog : DialogFragmentWithDate() {

    @Inject lateinit var constraintChecker: ConstraintsChecker
    @Inject lateinit var rh: ResourceHelper
    @Inject lateinit var profileFunction: ProfileFunction
    @Inject lateinit var profileUtil: ProfileUtil
    @Inject lateinit var commandQueue: CommandQueue
    @Inject lateinit var activePlugin: ActivePlugin
    @Inject lateinit var ctx: Context
    @Inject lateinit var config: Config
    @Inject lateinit var automation: Automation
    @Inject lateinit var uel: UserEntryLogger
    @Inject lateinit var protectionCheck: ProtectionCheck
    @Inject lateinit var uiInteraction: UiInteraction
    @Inject lateinit var persistenceLayer: PersistenceLayer
    @Inject lateinit var decimalFormatter: DecimalFormatter
    @Inject lateinit var loop: Loop
    @Inject lateinit var rxBus: RxBus
    @Inject lateinit var aapsSchedulers: app.aaps.core.interfaces.rx.AapsSchedulers
    @Inject lateinit var quickWizard: app.aaps.core.objects.wizard.QuickWizard

    private var queryingProtection = false
    private val disposable = CompositeDisposable()
    private var _binding: DialogTreatmentBinding? = null
    private val binding get() = _binding!!

    private var regularPicker: NumberPicker? = null
    private var basalPicker: NumberPicker? = null
    private var carbsAmountPicker: NumberPicker? = null
    private var noteEditText: EditText? = null
    private var basalTypeBtn: Button? = null
    private var customTimeEditText: EditText? = null
    private var isTresiba = false
    private var selectedBolusSite: String = ""
    private var selectedBasalSite: String = ""
    private var updateSitePanelFn: (() -> Unit)? = null

    private val inputOrderList = mutableListOf<String>()

    private val prefsName = "mdi_custom_insulin_prefs"
    private val keyIsTresiba = "basal_is_tresiba"

    private fun updateInputOrder(typeKey: String, amount: Double) {
        if (amount > 0.001) {
            if (!inputOrderList.contains(typeKey)) {
                inputOrderList.add(typeKey)
            }
        } else {
            inputOrderList.remove(typeKey)
        }
    }

    private fun syncAllInputOrders() {
        if (_binding == null) return
        updateInputOrder("Ultra-Rapid", SafeParse.stringToDouble(binding.insulin.text))
        updateInputOrder("Rapid", SafeParse.stringToDouble(binding.carbs.text))
        updateInputOrder("Regular", SafeParse.stringToDouble(regularPicker?.text ?: "0.0"))
        updateInputOrder("Basal", SafeParse.stringToDouble(basalPicker?.text ?: "0.0"))
    }

    private val textWatcher: TextWatcher = object : TextWatcher {
        override fun afterTextChanged(s: Editable) {
            _binding?.let {
                if (s.isEmpty()) return
                validateInputs()
                syncAllInputOrders()
            }
        }
        override fun beforeTextChanged(s: CharSequence, start: Int, count: Int, after: Int) {}
        override fun onTextChanged(s: CharSequence, start: Int, before: Int, count: Int) {}
    }

    private fun validateInputs() {
        val maxInsulin = constraintChecker.getMaxBolusAllowed().value()
        if (SafeParse.stringToDouble(binding.insulin.text) > maxInsulin) {
            binding.insulin.value = 0.0
            ToastUtils.warnToast(context, R.string.bolus_constraint_applied)
        }
        if (SafeParse.stringToDouble(binding.carbs.text) > maxInsulin) {
            binding.carbs.value = 0.0
            ToastUtils.warnToast(context, R.string.bolus_constraint_applied)
        }
        regularPicker?.let { rp ->
            if (SafeParse.stringToDouble(rp.text) > maxInsulin) {
                rp.value = 0.0
                ToastUtils.warnToast(context, R.string.bolus_constraint_applied)
            }
        }
        basalPicker?.let { bp ->
            if (SafeParse.stringToDouble(bp.text) > 100.0) {
                bp.value = 0.0
            }
        }
        val maxCarbs = constraintChecker.getMaxCarbsAllowed().value().toDouble()
        carbsAmountPicker?.let { cp ->
            if (SafeParse.stringToDouble(cp.text) > maxCarbs) {
                cp.value = 0.0
                ToastUtils.warnToast(context, R.string.carbs_constraint_applied)
            }
        }
    }

    override fun onSaveInstanceState(savedInstanceState: Bundle) {
        super.onSaveInstanceState(savedInstanceState)
        savedInstanceState.putDouble("ultraAmount", binding.insulin.value)
        savedInstanceState.putDouble("rapidAmount", binding.carbs.value)
        savedInstanceState.putDouble("regularAmount", regularPicker?.value ?: 0.0)
        savedInstanceState.putDouble("basalAmount", basalPicker?.value ?: 0.0)
        savedInstanceState.putDouble("carbsAmount", carbsAmountPicker?.value ?: 0.0)
        savedInstanceState.putString("customNoteStr", noteEditText?.text?.toString() ?: "")
        savedInstanceState.putString("customTimeStr", customTimeEditText?.text?.toString() ?: "")
        savedInstanceState.putStringArrayList("inputOrderList", ArrayList(inputOrderList))
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        onCreateViewGeneral()
        _binding = DialogTreatmentBinding.inflate(inflater, container, false)
        return binding.root
    }

    private fun createCrispInfoIconDrawable(color: Int): Drawable {
        return object : Drawable() {
            private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                this.color = color
                style = Paint.Style.STROKE
                strokeWidth = rh.dpToPx(1.5f).toFloat()
            }
            private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                this.color = color
                style = Paint.Style.FILL
                strokeCap = Paint.Cap.ROUND
            }

            override fun draw(canvas: Canvas) {
                val b = bounds
                val cx = b.exactCenterX()
                val cy = b.exactCenterY()
                val r = (minOf(b.width(), b.height()) / 2f) - strokePaint.strokeWidth
                if (r <= 0f) return
                canvas.drawCircle(cx, cy, r, strokePaint)
                // 小文字「i」の上の点（ドット）
                val dotRadius = r * 0.13f
                canvas.drawCircle(cx, cy - r * 0.42f, dotRadius, fillPaint)
                // 小文字「i」の縦棒（ドットとの間に十分な余白を確保）
                val barWidth = r * 0.22f
                canvas.drawRect(
                    cx - barWidth / 2f,
                    cy - r * 0.12f,
                    cx + barWidth / 2f,
                    cy + r * 0.52f,
                    fillPaint
                )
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

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        val maxInsulin = constraintChecker.getMaxBolusAllowed().value()
        val mdiStep = 0.5
        val sp = requireContext().getSharedPreferences(prefsName, Context.MODE_PRIVATE)
        isTresiba = sp.getBoolean(keyIsTresiba, false)

        inputOrderList.clear()
        savedInstanceState?.getStringArrayList("inputOrderList")?.let {
            inputOrderList.addAll(it)
        }

        binding.insulinLabel.text = "Ultra-Rapid"
        binding.carbsLabel.text = "Rapid"

        val maxCarbs = constraintChecker.getMaxCarbsAllowed().value().toDouble()
        val initUltra = savedInstanceState?.getDouble("ultraAmount") ?: 0.0
        val initRapid = savedInstanceState?.getDouble("rapidAmount") ?: 0.0
        val initRegular = savedInstanceState?.getDouble("regularAmount") ?: 0.0
        val initBasal = savedInstanceState?.getDouble("basalAmount") ?: 0.0
        val initCarbs = savedInstanceState?.getDouble("carbsAmount") ?: 0.0
        val initNoteStr = savedInstanceState?.getString("customNoteStr") ?: ""

        binding.insulin.setParams(initUltra, 0.0, maxInsulin, mdiStep, DecimalFormat("0.0"), false, binding.okcancel.ok, textWatcher)
        binding.carbs.setParams(initRapid, 0.0, maxInsulin, mdiStep, DecimalFormat("0.0"), false, binding.okcancel.ok, textWatcher)
        binding.insulin.value = initUltra
        binding.carbs.value = initRapid

        val labelTextColor = binding.insulinLabel.currentTextColor.let {
            if (it == android.graphics.Color.BLACK || it == 0) android.graphics.Color.WHITE else it
        }
        binding.insulinLabel.setTextColor(labelTextColor)
        binding.carbsLabel.setTextColor(labelTextColor)

        fun formatOneDecimalOnConfirm(picker: NumberPicker, editText: EditText, typeKey: String?, isInteger: Boolean = false) {
            val raw = editText.text.toString().trim()
            val parsedRaw = if (raw.isEmpty() || raw == "-" || raw == "." || raw == "-.") 0.0 else SafeParse.stringToDouble(raw)
            val parsed = if (isInteger) kotlin.math.floor(parsedRaw + 0.5) else parsedRaw
            val formatted = if (isInteger) parsed.toInt().toString() else String.format(java.util.Locale.US, "%.1f", parsed)
            picker.currentValue = parsed
            if (abs(picker.value - parsed) > 0.001) {
                picker.value = parsed
            }
            if (editText.text.toString() != formatted) {
                editText.setText(formatted)
            }
            if (typeKey != null) {
                updateInputOrder(typeKey, parsed)
            }
        }

        fun fixPickerEditText(picker: NumberPicker, pickerView: ViewGroup, typeKey: String?, defaultStr: String = "0.0", isInteger: Boolean = false) {
            for (i in 0 until pickerView.childCount) {
                val c = pickerView.getChildAt(i)
                if (c is EditText) {
                    c.setPadding(0, c.paddingTop, 0, c.paddingBottom)
                    c.setTextColor(labelTextColor)
                    c.setSelectAllOnFocus(true)
                    c.imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_DONE
                    c.setOnEditorActionListener { v, actionId, event ->
                        val isConfirm = actionId == android.view.inputmethod.EditorInfo.IME_ACTION_DONE ||
                            actionId == android.view.inputmethod.EditorInfo.IME_ACTION_NEXT ||
                            actionId == android.view.inputmethod.EditorInfo.IME_ACTION_UNSPECIFIED ||
                            (event != null && event.keyCode == android.view.KeyEvent.KEYCODE_ENTER && event.action == android.view.KeyEvent.ACTION_DOWN)
                        if (isConfirm && v is EditText) {
                            formatOneDecimalOnConfirm(picker, v, typeKey, isInteger)
                            val imm = v.context.getSystemService(Context.INPUT_METHOD_SERVICE) as? android.view.inputmethod.InputMethodManager
                            imm?.hideSoftInputFromWindow(v.windowToken, 0)
                            v.clearFocus()
                            true
                        } else {
                            false
                        }
                    }
                    c.setOnFocusChangeListener { v, hasFocus ->
                        if (v is EditText) {
                            if (hasFocus) {
                                v.post { v.selectAll() }
                            } else {
                                formatOneDecimalOnConfirm(picker, v, typeKey, isInteger)
                            }
                        }
                    }
                    c.setOnClickListener { v ->
                        if (v is EditText) {
                            v.selectAll()
                        }
                    }
                    c.setOnLongClickListener { v ->
                        if (v is EditText) {
                            if (typeKey != null) {
                                inputOrderList.remove(typeKey)
                            }
                            picker.currentValue = 0.0
                            picker.value = 0.0
                            if (v.text.toString() != defaultStr) {
                                v.setText(defaultStr)
                            }
                            v.post { v.selectAll() }
                            if (typeKey != null) {
                                ToastUtils.okToast(ctx, "Reset $typeKey to 0.0U")
                            } else if (isInteger) {
                                ToastUtils.okToast(ctx, "Reset Carbs to 0g")
                            }
                            true
                        } else {
                            false
                        }
                    }
                    c.addTextChangedListener(object : TextWatcher {
                        override fun afterTextChanged(s: Editable) {
                            val raw = s.toString().trim()
                            if (raw.isEmpty()) {
                                if (!c.hasFocus()) {
                                    c.setText(defaultStr)
                                    if (typeKey != null) {
                                        updateInputOrder(typeKey, 0.0)
                                    }
                                }
                                return
                            }
                            if (raw == "-" || raw == "." || raw == "-.") return
                            val typed = SafeParse.stringToDouble(raw)
                            if (c.hasFocus()) {
                                picker.currentValue = typed
                                if (typeKey != null) {
                                    updateInputOrder(typeKey, typed)
                                }
                            } else {
                                if (abs(picker.value - typed) > 0.001) {
                                    picker.value = typed
                                }
                                syncAllInputOrders()
                            }
                        }
                        override fun beforeTextChanged(s: CharSequence, start: Int, count: Int, after: Int) {}
                        override fun onTextChanged(s: CharSequence, start: Int, before: Int, count: Int) {}
                    })
                    if (c.text.isNullOrBlank()) c.setText(defaultStr)
                } else if (c is ViewGroup) {
                    fixPickerEditText(picker, c, typeKey, defaultStr, isInteger)
                }
            }
        }

        fixPickerEditText(binding.insulin, binding.insulin, "Ultra-Rapid")
        fixPickerEditText(binding.carbs, binding.carbs, "Rapid")

        val labelWidthPx = rh.dpToPx(120)
        val pickerWidthPx = rh.dpToPx(130)
        val pickerHeightPx = rh.dpToPx(40)
        val unitMinWidthPx = rh.dpToPx(45)
        val pad10 = rh.dpToPx(10)
        val pad5 = rh.dpToPx(5)
        val rowTopMarginPx = rh.dpToPx(2)

        val insulinRow = binding.insulin.parent as? LinearLayout
        insulinRow?.apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, 0)
            (layoutParams as? LinearLayout.LayoutParams)?.topMargin = rowTopMarginPx
        }
        (binding.insulinLabel.layoutParams as? LinearLayout.LayoutParams)?.apply {
            width = labelWidthPx
            height = ViewGroup.LayoutParams.WRAP_CONTENT
            gravity = Gravity.CENTER_VERTICAL
        }
        (binding.insulin.layoutParams as? LinearLayout.LayoutParams)?.apply {
            width = pickerWidthPx
            height = pickerHeightPx
            bottomMargin = 0
        }

        val carbsRow = binding.carbs.parent as? LinearLayout
        carbsRow?.apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, 0)
            (layoutParams as? LinearLayout.LayoutParams)?.topMargin = rowTopMarginPx
            for (i in 0 until childCount) {
                val v = getChildAt(i)
                if (v is TextView && v.id != binding.carbsLabel.id && v.text?.toString()?.trim() == "g") {
                    v.text = "U"
                }
            }
        }
        (binding.carbsLabel.layoutParams as? LinearLayout.LayoutParams)?.apply {
            width = labelWidthPx
            height = ViewGroup.LayoutParams.WRAP_CONTENT
            gravity = Gravity.CENTER_VERTICAL
        }
        (binding.carbs.layoutParams as? LinearLayout.LayoutParams)?.apply {
            width = pickerWidthPx
            height = pickerHeightPx
            bottomMargin = 0
        }

        val rowsParent = carbsRow?.parent as? ViewGroup
        if (rowsParent != null && carbsRow != null) {
            val insertIdx = rowsParent.indexOfChild(carbsRow) + 1

            val refLabelTextSizePx = binding.insulinLabel.textSize
            val refLabelTypeface = binding.insulinLabel.typeface
            var refUnitTextSizePx = refLabelTextSizePx
            for (i in 0 until carbsRow.childCount) {
                val v = carbsRow.getChildAt(i)
                if (v is TextView && v.id != binding.carbsLabel.id) {
                    refUnitTextSizePx = v.textSize
                    break
                }
            }

            fun createXmlMatchedRow(labelView: View, centerView: View, rightView: View): LinearLayout {
                return LinearLayout(requireContext()).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = rowTopMarginPx }

                    addView(labelView, LinearLayout.LayoutParams(labelWidthPx, ViewGroup.LayoutParams.WRAP_CONTENT))
                    addView(centerView, LinearLayout.LayoutParams(pickerWidthPx, pickerHeightPx))
                    addView(rightView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                }
            }

            fun createUnitTextView(unitStr: String): TextView {
                return TextView(requireContext()).apply {
                    text = unitStr
                    setTextColor(labelTextColor)
                    setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, refUnitTextSizePx)
                    minWidth = unitMinWidthPx
                    gravity = Gravity.START or Gravity.CENTER_VERTICAL
                    setPadding(pad5, 0, pad5, 0)
                }
            }

            // 3行目：Regular（速効）
            val regLabel = TextView(requireContext()).apply {
                text = "Regular"
                setTextColor(labelTextColor)
                setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, refLabelTextSizePx)
                typeface = refLabelTypeface
                maxLines = 1
                setPadding(pad10, pad10, pad10, pad10)
            }
            val regP = NumberPicker(requireContext()).apply {
                setParams(initRegular, 0.0, maxInsulin, mdiStep, DecimalFormat("0.0"), false, binding.okcancel.ok, textWatcher)
                value = initRegular
            }
            fixPickerEditText(regP, regP, "Regular")
            regularPicker = regP
            rowsParent.addView(createXmlMatchedRow(regLabel, regP, createUnitTextView("U")), insertIdx)

            // 4行目：Basal（Lantus 24h / Tresiba 42h 固定切替ボタン付き）
            val basalContainer = LinearLayout(requireContext()).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(pad10, pad10, rh.dpToPx(4), pad10)
            }
            val basalTitle = TextView(requireContext()).apply {
                text = "Basal"
                setTextColor(labelTextColor)
                setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, refLabelTextSizePx)
                typeface = refLabelTypeface
                maxLines = 1
            }
            val typeBtn = Button(requireContext()).apply {
                text = if (isTresiba) "Tresiba" else "Lantus"
                textSize = 12f
                maxLines = 1
                minHeight = 0
                minimumHeight = 0
                minWidth = 0
                minimumWidth = 0
                setPadding(rh.dpToPx(4), rh.dpToPx(3), rh.dpToPx(4), rh.dpToPx(3))
                setOnClickListener {
                    isTresiba = !isTresiba
                    sp.edit().putBoolean(keyIsTresiba, isTresiba).apply()
                    text = if (isTresiba) "Tresiba" else "Lantus"
                }
            }
            basalTypeBtn = typeBtn
            basalContainer.addView(basalTitle)
            basalContainer.addView(
                typeBtn,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    marginStart = rh.dpToPx(4)
                }
            )

            val basP = NumberPicker(requireContext()).apply {
                setParams(initBasal, 0.0, 100.0, mdiStep, DecimalFormat("0.0"), false, binding.okcancel.ok, textWatcher)
                value = initBasal
            }
            fixPickerEditText(basP, basP, "Basal")
            basalPicker = basP
            rowsParent.addView(createXmlMatchedRow(basalContainer, basP, createUnitTextView("U")), insertIdx + 1)

            // 5行目：Carbs (5.0g刻み) ＋ QW（QuickWizard呼び出し）ボタン
            val carbsContainer = LinearLayout(requireContext()).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(pad10, pad10, rh.dpToPx(4), pad10)
            }
            val carbsTitle = TextView(requireContext()).apply {
                text = "Carbs"
                setTextColor(labelTextColor)
                setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, refLabelTextSizePx)
                typeface = refLabelTypeface
                maxLines = 1
            }
            val carbsP = NumberPicker(requireContext()).apply {
                setParams(initCarbs, 0.0, maxCarbs, 5.0, DecimalFormat("0"), false, binding.okcancel.ok, textWatcher)
                value = initCarbs
            }
            fixPickerEditText(carbsP, carbsP, null, defaultStr = "0", isInteger = true)
            carbsAmountPicker = carbsP

            val qwBtn = Button(requireContext()).apply {
                text = "QW"
                textSize = 12f
                maxLines = 1
                minHeight = 0
                minimumHeight = 0
                minWidth = 0
                minimumWidth = 0
                setPadding(rh.dpToPx(6), rh.dpToPx(3), rh.dpToPx(6), rh.dpToPx(3))
                setOnClickListener {
                    showQuickWizardPickerForInsulin { totalCarbs, notesStr ->
                        carbsP.currentValue = totalCarbs.toDouble()
                        carbsP.value = totalCarbs.toDouble()
                        for (i in 0 until carbsP.childCount) {
                            val child = carbsP.getChildAt(i)
                            if (child is EditText) {
                                child.setText(totalCarbs.toString())
                                break
                            }
                        }
                        if (notesStr.isNotBlank()) {
                            noteEditText?.setText(notesStr)
                        }
                    }
                }
            }
            carbsContainer.addView(carbsTitle)
            carbsContainer.addView(
                qwBtn,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    marginStart = rh.dpToPx(6)
                }
            )
            rowsParent.addView(createXmlMatchedRow(carbsContainer, carbsP, createUnitTextView("g")), insertIdx + 2)

            // 6行目：Note（任意メモ入力欄）
            val noteLabel = TextView(requireContext()).apply {
                text = "Note"
                setTextColor(labelTextColor)
                setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, refLabelTextSizePx)
                typeface = refLabelTypeface
                maxLines = 1
                setPadding(pad10, pad10, pad10, pad10)
            }
            val noteEt = EditText(requireContext()).apply {
                hint = "Optional note"
                setTextColor(labelTextColor)
                setHintTextColor(android.graphics.Color.GRAY)
                textSize = 14f
                maxLines = 3
                inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE
                if (initNoteStr.isNotEmpty()) setText(initNoteStr)
            }
            noteEditText = noteEt
            val noteRow = LinearLayout(requireContext()).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = rowTopMarginPx }
                addView(noteLabel, LinearLayout.LayoutParams(labelWidthPx, ViewGroup.LayoutParams.WRAP_CONTENT))
                addView(
                    noteEt,
                    LinearLayout.LayoutParams(rh.dpToPx(175), ViewGroup.LayoutParams.WRAP_CONTENT)
                )
            }
            rowsParent.addView(noteRow, insertIdx + 3)

            // 7行目：Time (HH:MM) ＋ 右端に潰れないくっきり丸囲み「i」アイコン配置
            val initTimeStr = savedInstanceState?.getString("customTimeStr") ?: ""
            val minsLabel = TextView(requireContext()).apply {
                text = "Time (HH:MM)"
                setTextColor(labelTextColor)
                setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, refLabelTextSizePx)
                typeface = refLabelTypeface
                maxLines = 1
                setPadding(pad10, pad10, rh.dpToPx(4), pad10)
                val clockDrawable = androidx.core.content.ContextCompat.getDrawable(requireContext(), android.R.drawable.ic_lock_idle_alarm)?.mutate()
                clockDrawable?.setTint(labelTextColor)
                clockDrawable?.setBounds(0, 0, rh.dpToPx(16), rh.dpToPx(16))
                setCompoundDrawables(null, null, clockDrawable, null)
                compoundDrawablePadding = rh.dpToPx(2)
            }
            val timeEt = EditText(requireContext()).apply {
                hint = "Now (HH:MM)"
                setTextColor(labelTextColor)
                setHintTextColor(android.graphics.Color.GRAY)
                textSize = 16f
                gravity = Gravity.CENTER
                inputType = android.text.InputType.TYPE_CLASS_NUMBER
                keyListener = android.text.method.DigitsKeyListener.getInstance("0123456789:")
                imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_DONE
                filters = arrayOf(android.text.InputFilter.LengthFilter(5))
                setSelectAllOnFocus(true)
                if (initTimeStr.isNotEmpty()) setText(initTimeStr)
            }
            attachXdripTimeFormatter(timeEt)
            customTimeEditText = timeEt

            val infoContainer = LinearLayout(requireContext()).apply {
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
                minimumWidth = unitMinWidthPx
                minimumHeight = rh.dpToPx(36)
                setPadding(pad5, 0, pad5, 0)
                contentDescription = "Info"
                isClickable = true
                isFocusable = true
                setOnClickListener { showInsulinHelpDialog() }
            }
            val iconSizePx = rh.dpToPx(20)
            val infoIconView = ImageView(requireContext()).apply {
                setImageDrawable(createCrispInfoIconDrawable(labelTextColor))
                scaleType = ImageView.ScaleType.FIT_CENTER
            }
            infoContainer.addView(infoIconView, LinearLayout.LayoutParams(iconSizePx, iconSizePx))

            rowsParent.addView(createXmlMatchedRow(minsLabel, timeEt, infoContainer), insertIdx + 4)

            // 8行目：注射部位（Site Rotation）自動提案＆ワンタップ選択パネル
            val bolusCycle = listOf("Abdomen UL", "Abdomen LL", "Abdomen UR", "Abdomen LR", "Arm L", "Arm R")
            val basalCycle = listOf("Buttock L", "Buttock R", "Flank L", "Flank R", "Thigh L", "Thigh R")
            val allSites = listOf(
                "None",
                "Abdomen UL", "Abdomen LL", "Abdomen UR", "Abdomen LR",
                "Arm L", "Arm R",
                "Buttock L", "Buttock R",
                "Flank L", "Flank R",
                "Thigh L", "Thigh R"
            )
            val sitePrefs = ctx.getSharedPreferences("mdi_site_rotation_prefs", Context.MODE_PRIVATE)
            val lastBolusSite = sitePrefs.getString("bolus_last_site", "") ?: ""
            val lastBolusTs = sitePrefs.getLong("bolus_last_ts", 0L)
            val nextBolusRec = if (lastBolusSite.isBlank()) bolusCycle.first()
            else bolusCycle[(bolusCycle.indexOf(lastBolusSite).let { if (it >= 0) it + 1 else 0 }) % bolusCycle.size]

            val lastBasalSite = sitePrefs.getString("basal_last_site", "") ?: ""
            val lastBasalTs = sitePrefs.getLong("basal_last_ts", 0L)
            val nextBasalRec = if (lastBasalSite.isBlank()) basalCycle.first()
            else basalCycle[(basalCycle.indexOf(lastBasalSite).let { if (it >= 0) it + 1 else 0 }) % basalCycle.size]

            selectedBolusSite = nextBolusRec
            selectedBasalSite = nextBasalRec

            fun formatElapsedShort(ts: Long): String {
                if (ts <= 0L) return ""
                val diffMins = ((System.currentTimeMillis() - ts) / 60_000L).coerceAtLeast(0L)
                return when {
                    diffMins < 60L -> "${diffMins}m ago"
                    diffMins < 1440L -> "${diffMins / 60L}h ago"
                    else -> "${diffMins / 1440L}d ago"
                }
            }

            val siteSection = LinearLayout(requireContext()).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(pad10, rh.dpToPx(6), pad10, rh.dpToPx(4))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = rowTopMarginPx }
            }
            val bolusLastStr = if (lastBolusSite.isNotBlank()) "$lastBolusSite (${formatElapsedShort(lastBolusTs)})" else "None"
            val basalLastStr = if (lastBasalSite.isNotBlank()) "$lastBasalSite (${formatElapsedShort(lastBasalTs)})" else "None"
            val siteHeaderTv = TextView(requireContext()).apply {
                text = "Bolus Site: $bolusLastStr → ★$nextBolusRec\nBasal Site: $basalLastStr → ★$nextBasalRec"
                setTextColor(labelTextColor)
                textSize = 14f
                setLineSpacing(rh.dpToPx(6).toFloat(), 1.0f)
                setTypeface(null, android.graphics.Typeface.BOLD)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = rh.dpToPx(10) }
            }
            val chipsContainer = LinearLayout(requireContext()).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            }
            val customSiteEt = EditText(requireContext()).apply {
                hint = "Custom..."
                setTextColor(android.graphics.Color.WHITE)
                setHintTextColor(android.graphics.Color.parseColor("#8899A6"))
                textSize = 12.5f
                isSingleLine = true
                imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_DONE
                setPadding(rh.dpToPx(10), rh.dpToPx(4), rh.dpToPx(10), rh.dpToPx(4))
                layoutParams = LinearLayout.LayoutParams(rh.dpToPx(120), ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    marginEnd = rh.dpToPx(6)
                }
            }
            val chipMap = LinkedHashMap<String, TextView>()
            var isUpdatingSiteUi = false
            fun refreshSiteChips() {
                val activeSel = selectedBolusSite
                val customTxt = customSiteEt.text?.toString()?.trim() ?: ""
                val isCustomActive = customTxt.isNotEmpty() && activeSel == customTxt
                for ((siteKey, tv) in chipMap) {
                    val actualKey = if (siteKey == "None") "" else siteKey
                    val isSel = if (siteKey == "None") {
                        activeSel.isEmpty() && !isCustomActive
                    } else {
                        !isCustomActive && (activeSel == actualKey)
                    }
                    val isRec = (siteKey == nextBolusRec || siteKey == nextBasalRec)
                    tv.setTextColor(if (isSel) android.graphics.Color.BLACK else android.graphics.Color.WHITE)
                    tv.background = android.graphics.drawable.GradientDrawable().apply {
                        setColor(if (isSel) android.graphics.Color.parseColor("#29B6F6") else android.graphics.Color.parseColor("#1E242B"))
                        setStroke(
                            rh.dpToPx(if (isRec && !isSel) 2 else 1),
                            if (isSel || isRec) android.graphics.Color.parseColor("#29B6F6") else android.graphics.Color.parseColor("#38444D")
                        )
                        cornerRadius = rh.dpToPx(14).toFloat()
                    }
                }
                customSiteEt.background = android.graphics.drawable.GradientDrawable().apply {
                    setColor(if (isCustomActive) android.graphics.Color.argb(55, 41, 182, 246) else android.graphics.Color.parseColor("#1E242B"))
                    setStroke(
                        rh.dpToPx(if (isCustomActive) 2 else 1),
                        if (isCustomActive) android.graphics.Color.parseColor("#29B6F6") else android.graphics.Color.parseColor("#38444D")
                    )
                    cornerRadius = rh.dpToPx(14).toFloat()
                }
            }

            customSiteEt.addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    if (isUpdatingSiteUi) return
                    val typed = s?.toString()?.trim() ?: ""
                    if (typed.isNotEmpty()) {
                        selectedBolusSite = typed
                        selectedBasalSite = typed
                    } else if (selectedBolusSite !in allSites) {
                        selectedBolusSite = ""
                        selectedBasalSite = ""
                    }
                    refreshSiteChips()
                }
            })

            val allChipWidgets = ArrayList<View>()
            for (siteName in allSites) {
                val prefix = when (siteName) {
                    nextBolusRec, nextBasalRec -> "★"
                    else -> ""
                }
                val chip = TextView(requireContext()).apply {
                    text = "$prefix$siteName"
                    textSize = 12f
                    setTypeface(null, android.graphics.Typeface.BOLD)
                    gravity = Gravity.CENTER
                    setPadding(rh.dpToPx(10), rh.dpToPx(6), rh.dpToPx(10), rh.dpToPx(6))
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        marginEnd = rh.dpToPx(6)
                    }
                    setOnClickListener {
                        isUpdatingSiteUi = true
                        customSiteEt.setText("")
                        isUpdatingSiteUi = false
                        val valToSet = if (siteName == "None") "" else siteName
                        selectedBolusSite = valToSet
                        selectedBasalSite = valToSet
                        refreshSiteChips()
                    }
                }
                chipMap[siteName] = chip
                allChipWidgets.add(chip)
                if (siteName == "None") {
                    allChipWidgets.add(customSiteEt)
                }
            }

            fun layoutWrappedChips(availWidthPx: Int) {
                chipsContainer.removeAllViews()
                val maxW = if (availWidthPx > rh.dpToPx(100)) availWidthPx else (resources.displayMetrics.widthPixels - rh.dpToPx(48))
                var curRow = LinearLayout(requireContext()).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = rh.dpToPx(6) }
                }
                var curRowW = 0
                for (w in allChipWidgets) {
                    (w.parent as? ViewGroup)?.removeView(w)
                    w.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
                    val itemW = w.measuredWidth + rh.dpToPx(6)
                    if (curRow.childCount > 0 && curRowW + itemW > maxW) {
                        chipsContainer.addView(curRow)
                        curRow = LinearLayout(requireContext()).apply {
                            orientation = LinearLayout.HORIZONTAL
                            gravity = Gravity.CENTER_VERTICAL
                            layoutParams = LinearLayout.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.WRAP_CONTENT
                            ).apply { bottomMargin = rh.dpToPx(6) }
                        }
                        curRowW = 0
                    }
                    curRow.addView(w)
                    curRowW += itemW
                }
                if (curRow.childCount > 0) {
                    chipsContainer.addView(curRow)
                }
            }

            refreshSiteChips()
            layoutWrappedChips(0)
            updateSitePanelFn = { refreshSiteChips() }
            siteSection.addView(siteHeaderTv)
            siteSection.addView(chipsContainer)
            siteSection.viewTreeObserver.addOnGlobalLayoutListener(object : android.view.ViewTreeObserver.OnGlobalLayoutListener {
                override fun onGlobalLayout() {
                    if (siteSection.width > 0) {
                        siteSection.viewTreeObserver.removeOnGlobalLayoutListener(this)
                        layoutWrappedChips(siteSection.width - siteSection.paddingLeft - siteSection.paddingRight)
                    }
                }
            })
            rowsParent.addView(siteSection, insertIdx + 5)
        }

        syncAllInputOrders()
        binding.recordOnly.isChecked = true
        binding.recordOnlyLayout.visibility = View.GONE
        binding.insulinLabel.labelFor = binding.insulin.editTextId
        binding.carbsLabel.labelFor = binding.carbs.editTextId
    }

    private fun showInsulinHelpDialog() {
        val act = activity ?: return
        val helpHtml = """
            <b>【インスリン種別と薬物動態設定】</b><br/>
            ・<b>Ultra-Rapid（超々速効）</b>：ルムジェブ / フィアスプ等<br/>
            　作用時間 5時間 / ピーク 45分（xDrip+：<code>Fiasp</code>）<br/>
            ・<b>Rapid（超速効）</b>：ノボラピッド / ヒューマログ等<br/>
            　作用時間 5時間 / ピーク 75分（xDrip+：<code>Novorapid</code>）<br/>
            ・<b>Regular（速効）</b>：ヒューマリンR等<br/>
            　作用時間 7時間 / ピーク 120分（xDrip+：<code>Actrapid</code>）<br/>
            ・<b>Basal（持効型）</b>：IOB合算なし・独立カーブ描画<br/>
            　横のボタンで <b>Lantus（24時間）</b> ／ <b>Tresiba（42時間）</b> を切替<br/><br/>
            <b>【数値入力と入力順（AAPS / xDrip+ 共通）】</b><br/>
            ・各項目は「−/＋」または数値タップ（<code>.5</code>入力対応・整数確定時は自動で <code>.0</code> 表示）で調整できます。<br/>
            ・複数種別を同時入力した場合、<b>数値を入力した順番通りに</b> AAPS・xDrip+ ともに基準時刻の <b>-1分、-2分、-3分…</b> と過去方向へ1分ずつずらした接種時刻で登録されます。<br/>
            ・通常タップで順番を保ったまま単位のみ修正でき、入力欄を <b>長押し</b>（または <code>0.0</code> に変更）すると<b>その項目のみ</b> <code>0.0</code> にリセットされ順番履歴から除外されます（他の項目の数値や順番は維持されます）。<br/><br/>
            <b>【Time (HH:MM)（xDrip+形式 24時間時刻入力・時計アイコン）】</b><br/>
            ・<b>空欄（Now）</b>：インスリンは確定時刻の <b>1分前（-1分）</b> で保存します。<br/>
            ・<b>Carbs (g) ＆ QW / Note（任意）</b>：過去の食事＋インスリンを一括記録できます（<code>5.0g</code> 刻み＋直接入力）。横の <b>QW</b> ボタンから QuickWizard（個別倍率対応）を呼び出すと合計糖質量と食事名メモが自動入力されます（糖質のみの記録も可能）。<br/><br/>
            ・<b>時刻入力（例：1234 → 12:34、930 → 09:30）</b>：過去の打ち忘れ・食べ忘れを遡って記録できます（過去18時間以内・日またぎ前日入力対応・未来時刻は入力不可）。指定時刻の <b>1分前（-1分）</b> でインスリン、<b>指定時刻そのまま</b> でカーボを保存します。
        """.trimIndent()
        AlertDialog.Builder(act)
            .setTitle("インスリン手動入力ガイド")
            .setMessage(HtmlHelper.fromHtml(helpHtml))
            .setPositiveButton("Close", null)
            .show()
    }

    private fun showQuickWizardPickerForInsulin(onSelected: (totalCarbs: Int, combinedNotes: String) -> Unit) {
        val act = activity ?: return
        var qwList = quickWizard.list().toList()
        var checkedItems = BooleanArray(qwList.size)
        var itemMultipliers = DoubleArray(qwList.size) { 1.0 }
        val visibleIndices = ArrayList<Int>(qwList.indices.toList())

        fun formatMult(m: Double): String {
            val rounded = kotlin.math.round(m * 100.0) / 100.0
            return when {
                kotlin.math.abs(rounded - rounded.toInt()) < 0.001 -> "×${rounded.toInt()}.0"
                kotlin.math.abs(rounded * 10.0 - kotlin.math.round(rounded * 10.0)) < 0.01 ->
                    String.format(java.util.Locale.US, "×%.1f", rounded)
                else -> String.format(java.util.Locale.US, "×%.2f", rounded)
            }
        }

        fun scaledCarbs(idx: Int): Int {
            val mult = itemMultipliers.getOrElse(idx) { 1.0 }
            return kotlin.math.floor(qwList[idx].carbs() * mult + 0.5).toInt()
        }

        fun scaledECarbs(idx: Int): Int {
            if (qwList[idx].useEcarbs() != 0) return 0
            val mult = itemMultipliers.getOrElse(idx) { 1.0 }
            return kotlin.math.floor(qwList[idx].carbs2() * mult + 0.5).toInt()
        }

        val container = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(rh.dpToPx(18), rh.dpToPx(12), rh.dpToPx(18), rh.dpToPx(4))
        }
        val searchBar = LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(android.graphics.Color.parseColor("#1E242B"))
                cornerRadius = rh.dpToPx(8).toFloat()
                setStroke(rh.dpToPx(1), android.graphics.Color.parseColor("#38444D"))
            }
            setPadding(rh.dpToPx(12), 0, rh.dpToPx(6), 0)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, rh.dpToPx(40)).apply {
                bottomMargin = rh.dpToPx(10)
            }
        }
        val searchIcon = ImageView(act).apply {
            setImageResource(android.R.drawable.ic_menu_search)
            setColorFilter(android.graphics.Color.parseColor("#8899A6"))
            layoutParams = LinearLayout.LayoutParams(rh.dpToPx(18), rh.dpToPx(18)).apply { marginEnd = rh.dpToPx(8) }
        }
        val searchBox = EditText(act).apply {
            hint = "Search templates..."
            setHintTextColor(android.graphics.Color.parseColor("#8899A6"))
            setTextColor(android.graphics.Color.WHITE)
            textSize = 15f
            isSingleLine = true
            background = null
            setPadding(0, rh.dpToPx(6), 0, rh.dpToPx(6))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val clearBtn = TextView(act).apply {
            text = "✕"
            setTextColor(android.graphics.Color.parseColor("#B0BEC5"))
            textSize = 15f
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(rh.dpToPx(34), rh.dpToPx(34))
            visibility = View.GONE
            setOnClickListener { searchBox.setText("") }
        }
        searchBar.layoutParams = LinearLayout.LayoutParams(0, rh.dpToPx(40), 1f)
        searchBar.addView(searchIcon)
        searchBar.addView(searchBox)
        searchBar.addView(clearBtn)

        fun qwStableKey(idx: Int): String {
            val e = qwList[idx]
            return "${e.buttonText().trim()}|${e.carbs()}|${e.useEcarbs()}|${e.carbs2()}"
        }

        val historyPrefs = act.getSharedPreferences("mdi_qw_history_prefs", Context.MODE_PRIVATE)
        fun loadQwHistory(): org.json.JSONArray {
            return try {
                org.json.JSONArray(historyPrefs.getString("qw_selection_history_v2", "[]") ?: "[]")
            } catch (_: Exception) {
                org.json.JSONArray()
            }
        }
        fun saveQwHistoryEntry(indices: List<Int>) {
            if (indices.isEmpty()) return
            val itemsArr = org.json.JSONArray()
            val sigParts = ArrayList<String>()
            for (idx in indices.sorted()) {
                val key = qwStableKey(idx)
                val mult = kotlin.math.round(itemMultipliers.getOrElse(idx) { 1.0 } * 100.0) / 100.0
                val obj = org.json.JSONObject().apply {
                    put("key", key)
                    put("mult", mult)
                }
                itemsArr.put(obj)
                sigParts.add("$key@${String.format(java.util.Locale.US, "%.2f", mult)}")
            }
            val newSignature = sigParts.joinToString(";;")
            val oldArr = loadQwHistory()
            val merged = org.json.JSONArray()
            merged.put(org.json.JSONObject().apply {
                put("ts", System.currentTimeMillis())
                put("sig", newSignature)
                put("items", itemsArr)
            })
            for (i in 0 until oldArr.length()) {
                if (merged.length() >= 10) break
                val entry = oldArr.optJSONObject(i) ?: continue
                val prevSig = entry.optString("sig", "")
                if (prevSig != newSignature) {
                    merged.put(entry)
                }
            }
            historyPrefs.edit().putString("qw_selection_history_v2", merged.toString()).apply()
        }

        val topRow = LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = rh.dpToPx(10)
            }
        }
        val historyBtn = TextView(act).apply {
            text = "HISTORY"
            textSize = 11.5f
            setTypeface(null, android.graphics.Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(rh.dpToPx(10), 0, rh.dpToPx(10), 0)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, rh.dpToPx(34)).apply {
                marginStart = rh.dpToPx(6)
            }
        }
        fun updateHistoryBtnStyle() {
            val hasHist = loadQwHistory().length() > 0
            historyBtn.isEnabled = hasHist
            historyBtn.setTextColor(if (hasHist) android.graphics.Color.WHITE else android.graphics.Color.parseColor("#607D8B"))
            historyBtn.background = android.graphics.drawable.GradientDrawable().apply {
                setColor(if (hasHist) android.graphics.Color.argb(65, 41, 182, 246) else android.graphics.Color.parseColor("#1E242B"))
                setStroke(rh.dpToPx(1), if (hasHist) android.graphics.Color.parseColor("#29B6F6") else android.graphics.Color.parseColor("#38444D"))
                cornerRadius = rh.dpToPx(6).toFloat()
            }
        }
        updateHistoryBtnStyle()
        topRow.addView(searchBar)
        topRow.addView(historyBtn)

        val listView = android.widget.ListView(act).apply {
            choiceMode = android.widget.ListView.CHOICE_MODE_MULTIPLE
            divider = android.graphics.drawable.ColorDrawable(android.graphics.Color.parseColor("#2A323D"))
            dividerHeight = rh.dpToPx(1)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, rh.dpToPx(200))
        }

        val totalCard = LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(android.graphics.Color.parseColor("#18222D"))
                cornerRadius = rh.dpToPx(8).toFloat()
                setStroke(rh.dpToPx(1), android.graphics.Color.argb(120, 41, 182, 246))
            }
            setPadding(rh.dpToPx(14), 0, rh.dpToPx(14), 0)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, rh.dpToPx(46)).apply {
                topMargin = rh.dpToPx(10)
            }
        }
        val totalLabelTv = TextView(act).apply {
            text = "Total"
            textSize = 16f
            setTypeface(null, android.graphics.Typeface.BOLD)
            setTextColor(android.graphics.Color.parseColor("#B0BEC5"))
        }
        val totalSummaryTv = TextView(act).apply {
            text = "0g"
            textSize = 20f
            setTypeface(null, android.graphics.Typeface.BOLD)
            setTextColor(android.graphics.Color.parseColor("#29B6F6"))
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        totalCard.addView(totalLabelTv)
        totalCard.addView(totalSummaryTv)
        container.addView(topRow)
        container.addView(listView)
        container.addView(totalCard)

        fun updateTotalSummary() {
            val totalCarbs = qwList.indices.filter { checkedItems.getOrElse(it) { false } }.sumOf { scaledCarbs(it) }
            val totalECarbs = qwList.indices.filter { checkedItems.getOrElse(it) { false } }.sumOf { scaledECarbs(it) }
            val grandTotal = totalCarbs + totalECarbs
            totalSummaryTv.text = if (totalECarbs > 0) "${grandTotal}g (Carbs ${totalCarbs}g + eCarbs ${totalECarbs}g)" else "${totalCarbs}g"
        }

        fun showMultiplierDialog(origIdx: Int, onApplied: () -> Unit) {
            val titleName = qwList.getOrNull(origIdx)?.buttonText()?.ifBlank { "Template" } ?: "Template"
            val curMult = itemMultipliers.getOrElse(origIdx) { 1.0 }
            val inputEt = EditText(act).apply {
                inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL
                imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_DONE
                gravity = Gravity.CENTER
                textSize = 18f
                setText(
                    if (kotlin.math.abs(curMult - curMult.toInt()) < 0.001) "${curMult.toInt()}.0"
                    else String.format(java.util.Locale.US, "%.2f", curMult).trimEnd('0').trimEnd('.')
                )
                setSelectAllOnFocus(true)
                setOnClickListener { selectAll() }

                fun normalize(warnOnInvalid: Boolean) {
                    val raw = text.toString().trim()
                    val norm = if (raw.startsWith(".")) "0$raw" else raw
                    val parsed = norm.toDoubleOrNull()
                    if (parsed == null || parsed !in 0.1..10.0) {
                        if (warnOnInvalid) {
                            ToastUtils.warnToast(ctx, "Enter a multiplier between 0.1 and 10.0")
                            requestFocus()
                            selectAll()
                        }
                        return
                    }
                    val rounded = kotlin.math.round(parsed * 100.0) / 100.0
                    val formatted = when {
                        kotlin.math.abs(rounded - rounded.toInt()) < 0.001 -> "${rounded.toInt()}.0"
                        kotlin.math.abs(rounded * 10.0 - kotlin.math.round(rounded * 10.0)) < 0.01 ->
                            String.format(java.util.Locale.US, "%.1f", rounded)
                        else -> String.format(java.util.Locale.US, "%.2f", rounded)
                    }
                    if (text.toString() != formatted) {
                        setText(formatted)
                        setSelection(formatted.length)
                    }
                }
                setOnEditorActionListener { _, actionId, _ ->
                    if (actionId == android.view.inputmethod.EditorInfo.IME_ACTION_DONE) {
                        normalize(true)
                        true
                    } else false
                }
                setOnFocusChangeListener { _, hasFocus -> if (!hasFocus) normalize(false) }
            }
            val box = LinearLayout(act).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                setPadding(rh.dpToPx(24), rh.dpToPx(16), rh.dpToPx(24), rh.dpToPx(8))
                addView(TextView(act).apply {
                    text = "× "
                    textSize = 18f
                    setTypeface(null, android.graphics.Typeface.BOLD)
                })
                addView(inputEt, LinearLayout.LayoutParams(rh.dpToPx(110), ViewGroup.LayoutParams.WRAP_CONTENT))
            }
            val dlg = AlertDialog.Builder(act)
                .setTitle("Multiplier: $titleName")
                .setView(box)
                .setPositiveButton("OK", null)
                .setNegativeButton("Cancel", null)
                .create()
            dlg.setCanceledOnTouchOutside(false)
            dlg.show()
            dlg.getButton(AlertDialog.BUTTON_POSITIVE)?.setOnClickListener {
                val raw = inputEt.text.toString().trim()
                val norm = if (raw.startsWith(".")) "0$raw" else raw
                val parsed = norm.toDoubleOrNull()
                if (parsed != null && parsed in 0.1..10.0) {
                    itemMultipliers[origIdx] = kotlin.math.round(parsed * 100.0) / 100.0
                    dlg.dismiss()
                    onApplied()
                } else {
                    ToastUtils.warnToast(ctx, "Enter a multiplier between 0.1 and 10.0")
                    inputEt.requestFocus()
                    inputEt.selectAll()
                }
            }
        }

        fun refreshList(query: String) {
            val q = query.trim().lowercase()
            visibleIndices.clear()
            val labels = ArrayList<String>()
            for (i in qwList.indices) {
                val title = qwList[i].buttonText().ifBlank { "(Unnamed)" }
                val isChecked = checkedItems.getOrElse(i) { false }
                val mult = itemMultipliers.getOrElse(i) { 1.0 }
                val c = if (isChecked && kotlin.math.abs(mult - 1.0) > 0.001) scaledCarbs(i) else qwList[i].carbs()
                val ec = if (qwList[i].useEcarbs() == 0) {
                    if (isChecked && kotlin.math.abs(mult - 1.0) > 0.001) scaledECarbs(i) else qwList[i].carbs2()
                } else 0
                val carbPart = when {
                    c > 0 && ec > 0 -> "${c}g + e:${ec}g"
                    c > 0 -> "${c}g"
                    ec > 0 -> "e:${ec}g"
                    else -> ""
                }
                val label = if (carbPart.isNotEmpty()) "$title  ($carbPart)" else title
                if (q.isEmpty() || title.lowercase().contains(q) || label.lowercase().contains(q)) {
                    visibleIndices.add(i)
                    labels.add(label)
                }
            }
            listView.adapter = object : android.widget.ArrayAdapter<String>(
                act,
                android.R.layout.simple_list_item_multiple_choice,
                labels
            ) {
                override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                    val origIdx = visibleIndices.getOrNull(position) ?: return super.getView(position, null, parent)
                    val isChecked = checkedItems.getOrElse(origIdx) { false }
                    val row = LinearLayout(act).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        minimumHeight = rh.dpToPx(40)
                        setPadding(rh.dpToPx(8), 0, rh.dpToPx(6), 0)
                    }
                    val cb = android.widget.CheckBox(act).apply {
                        this.isChecked = isChecked
                        isFocusable = false
                        isClickable = false
                    }
                    val labelTv = TextView(act).apply {
                        text = labels.getOrElse(position) { "" }
                        textSize = 14f
                        setTextColor(android.graphics.Color.WHITE)
                        setPadding(rh.dpToPx(6), 0, rh.dpToPx(4), 0)
                        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    }
                    row.addView(cb)
                    row.addView(labelTv)

                    if (isChecked) {
                        val mult = itemMultipliers.getOrElse(origIdx) { 1.0 }
                        val isModified = kotlin.math.abs(mult - 1.0) > 0.001
                        fun makeStepBtn(symbol: String): TextView = TextView(act).apply {
                            text = symbol
                            textSize = 17f
                            setTypeface(null, android.graphics.Typeface.BOLD)
                            gravity = Gravity.CENTER
                            setTextColor(android.graphics.Color.parseColor("#29B6F6"))
                            background = android.graphics.drawable.GradientDrawable().apply {
                                setColor(android.graphics.Color.parseColor("#1E242B"))
                                setStroke(rh.dpToPx(1), android.graphics.Color.parseColor("#38444D"))
                                cornerRadius = rh.dpToPx(6).toFloat()
                            }
                            layoutParams = LinearLayout.LayoutParams(rh.dpToPx(36), rh.dpToPx(36))
                            isFocusable = false
                        }
                        val minusBtn = makeStepBtn("-").apply {
                            setOnClickListener {
                                itemMultipliers[origIdx] = (kotlin.math.round((mult - 0.25) * 100.0) / 100.0).coerceAtLeast(0.25)
                                refreshList(searchBox.text?.toString() ?: "")
                                updateTotalSummary()
                            }
                        }
                        val multBadge = TextView(act).apply {
                            text = formatMult(mult)
                            textSize = 13.5f
                            setTypeface(null, android.graphics.Typeface.BOLD)
                            gravity = Gravity.CENTER
                            minWidth = rh.dpToPx(52)
                            setTextColor(if (isModified) android.graphics.Color.BLACK else android.graphics.Color.WHITE)
                            background = android.graphics.drawable.GradientDrawable().apply {
                                setColor(if (isModified) android.graphics.Color.parseColor("#29B6F6") else android.graphics.Color.parseColor("#263238"))
                                setStroke(rh.dpToPx(1), android.graphics.Color.parseColor("#29B6F6"))
                                cornerRadius = rh.dpToPx(6).toFloat()
                            }
                            setPadding(rh.dpToPx(8), 0, rh.dpToPx(8), 0)
                            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, rh.dpToPx(36)).apply {
                                marginStart = rh.dpToPx(4)
                                marginEnd = rh.dpToPx(4)
                            }
                            isFocusable = false
                            setOnClickListener {
                                showMultiplierDialog(origIdx) {
                                    refreshList(searchBox.text?.toString() ?: "")
                                    updateTotalSummary()
                                }
                            }
                        }
                        val plusBtn = makeStepBtn("+").apply {
                            setOnClickListener {
                                itemMultipliers[origIdx] = (kotlin.math.round((mult + 0.25) * 100.0) / 100.0).coerceAtMost(10.0)
                                refreshList(searchBox.text?.toString() ?: "")
                                updateTotalSummary()
                            }
                        }
                        row.addView(minusBtn)
                        row.addView(multBadge)
                        row.addView(plusBtn)
                    }
                    return row
                }
            }
        }

        listView.setOnItemClickListener { _, _, pos, _ ->
            val origIdx = visibleIndices.getOrNull(pos) ?: return@setOnItemClickListener
            if (origIdx in checkedItems.indices) {
                val next = !checkedItems[origIdx]
                checkedItems[origIdx] = next
                if (!next) itemMultipliers[origIdx] = 1.0
            }
            refreshList(searchBox.text?.toString() ?: "")
            updateTotalSummary()
        }

        searchBox.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) {
                val q = s?.toString() ?: ""
                clearBtn.visibility = if (q.isEmpty()) View.GONE else View.VISIBLE
                refreshList(q)
            }
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
        })

        historyBtn.setOnClickListener {
            val histArr = loadQwHistory()
            if (histArr.length() == 0) {
                ToastUtils.infoToast(ctx, "No selection history")
                return@setOnClickListener
            }
            val keyIndexMap = qwList.indices.associateBy { qwStableKey(it) }
            val displayRows = ArrayList<String>()
            val validEntries = ArrayList<org.json.JSONArray>()
            for (i in 0 until histArr.length()) {
                val entry = histArr.optJSONObject(i) ?: continue
                val items = entry.optJSONArray("items") ?: continue
                val parts = ArrayList<String>()
                var sumG = 0
                for (j in 0 until items.length()) {
                    val obj = items.optJSONObject(j) ?: continue
                    val stKey = obj.optString("key", "")
                    val mult = obj.optDouble("mult", 1.0)
                    val idx = keyIndexMap[stKey]
                    if (idx != null) {
                        val name = qwList[idx].buttonText().ifBlank { "(Unnamed)" }
                        val c = kotlin.math.floor(qwList[idx].carbs() * mult + 0.5).toInt()
                        val ec = if (qwList[idx].useEcarbs() == 0) kotlin.math.floor(qwList[idx].carbs2() * mult + 0.5).toInt() else 0
                        sumG += (c + ec)
                        parts.add(if (kotlin.math.abs(mult - 1.0) > 0.001) "$name(${formatMult(mult)})" else name)
                    } else {
                        val fallbackName = stKey.substringBefore("|").ifBlank { "(Deleted)" }
                        parts.add("$fallbackName(Deleted)")
                    }
                }
                if (parts.isNotEmpty()) {
                    displayRows.add("${parts.joinToString(" + ")}  [${sumG}g]")
                    validEntries.add(items)
                }
            }
            if (displayRows.isEmpty()) {
                ToastUtils.warnToast(ctx, "No valid history items found")
                return@setOnClickListener
            }
                    val validSigs = ArrayList<String>()
                    for (i in 0 until histArr.length()) {
                        val entry = histArr.optJSONObject(i) ?: continue
                        if (entry.optJSONArray("items") != null) {
                            validSigs.add(entry.optString("sig", ""))
                        }
                    }
                    val selectedHistFlags = BooleanArray(displayRows.size)
                    val histListView = android.widget.ListView(act).apply {
                        choiceMode = android.widget.ListView.CHOICE_MODE_MULTIPLE
                        divider = android.graphics.drawable.ColorDrawable(android.graphics.Color.parseColor("#2A323D"))
                        dividerHeight = rh.dpToPx(1)
                        setPadding(rh.dpToPx(12), rh.dpToPx(6), rh.dpToPx(12), rh.dpToPx(6))
                    }
                    histListView.adapter = object : android.widget.ArrayAdapter<String>(
                        act,
                        android.R.layout.simple_list_item_multiple_choice,
                        displayRows
                    ) {
                        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                            val v = super.getView(position, convertView, parent)
                            (v as? android.widget.CheckedTextView)?.apply {
                                textSize = 14f
                                setTextColor(android.graphics.Color.WHITE)
                                minHeight = rh.dpToPx(40)
                                setPadding(rh.dpToPx(8), rh.dpToPx(4), rh.dpToPx(8), rh.dpToPx(4))
                            }
                            return v
                        }
                    }
                    histListView.setOnItemClickListener { _, _, pos, _ ->
                        if (pos in selectedHistFlags.indices) {
                            selectedHistFlags[pos] = histListView.isItemChecked(pos)
                        }
                    }

                    val histDlg = AlertDialog.Builder(act)
                        .setTitle("Selection History")
                        .setView(histListView)
                        .setPositiveButton("OK") { _, _ ->
                            val chosenIndices = selectedHistFlags.indices.filter { selectedHistFlags[it] }
                            if (chosenIndices.isEmpty()) return@setPositiveButton
                            checkedItems = BooleanArray(qwList.size)
                            itemMultipliers = DoubleArray(qwList.size) { 1.0 }
                            var restoredCount = 0
                            var missingCount = 0
                            for (hIdx in chosenIndices.asReversed()) {
                                val chosenItems = validEntries.getOrNull(hIdx) ?: continue
                                for (j in 0 until chosenItems.length()) {
                                    val obj = chosenItems.optJSONObject(j) ?: continue
                                    val stKey = obj.optString("key", "")
                                    val mult = obj.optDouble("mult", 1.0).coerceIn(0.1, 10.0)
                                    val idx = keyIndexMap[stKey]
                                    if (idx != null) {
                                        if (!checkedItems[idx]) restoredCount++
                                        checkedItems[idx] = true
                                        itemMultipliers[idx] = mult
                                    } else {
                                        missingCount++
                                    }
                                }
                            }
                            refreshList(searchBox.text?.toString() ?: "")
                            updateTotalSummary()
                            if (missingCount > 0) {
                                ToastUtils.warnToast(ctx, "Restored $restoredCount item(s) ($missingCount deleted)")
                            } else {
                                ToastUtils.okToast(ctx, "Restored $restoredCount item(s)")
                            }
                        }
                        .setNegativeButton("Delete", null)
                        .setNeutralButton("Cancel", null)
                        .create()
                    histDlg.setCanceledOnTouchOutside(false)
                    histDlg.show()
                    val btnAccent = rh.gac(act, android.R.attr.colorAccent)
                    histDlg.getButton(AlertDialog.BUTTON_POSITIVE)?.setTextColor(btnAccent)
                    histDlg.getButton(AlertDialog.BUTTON_NEUTRAL)?.setTextColor(btnAccent)
                    histDlg.getButton(AlertDialog.BUTTON_NEGATIVE)?.apply {
                        setTextColor(btnAccent)
                        setOnClickListener {
                            val delIndices = selectedHistFlags.indices.filter { selectedHistFlags[it] }
                            if (delIndices.isEmpty()) {
                                ToastUtils.warnToast(ctx, "Select history items to delete")
                                return@setOnClickListener
                            }
                            val delSigs = delIndices.mapNotNull { validSigs.getOrNull(it) }.toSet()
                            val curArr = loadQwHistory()
                            val keptArr = org.json.JSONArray()
                            for (i in 0 until curArr.length()) {
                                val entry = curArr.optJSONObject(i) ?: continue
                                if (entry.optString("sig", "") !in delSigs) {
                                    keptArr.put(entry)
                                }
                            }
                            historyPrefs.edit().putString("qw_selection_history_v2", keptArr.toString()).apply()
                            updateHistoryBtnStyle()
                            ToastUtils.okToast(ctx, "Deleted ${delIndices.size} history item(s)")
                            histDlg.dismiss()
                        }
                    }
        }

        refreshList("")
        val qwDlg = AlertDialog.Builder(act)
            .setTitle("QuickWizard")
            .setView(container)
            .setPositiveButton("OK") { _, _ ->
                val selectedIndices = qwList.indices.filter { checkedItems.getOrElse(it) { false } }
                if (selectedIndices.isEmpty()) return@setPositiveButton
                saveQwHistoryEntry(selectedIndices)
                val selCarbs = selectedIndices.sumOf { scaledCarbs(it) }
                val selECarbs = selectedIndices.sumOf { scaledECarbs(it) }
                val totalCarbs = selCarbs + selECarbs
                val namesPart = selectedIndices.mapNotNull { idx ->
                    val baseName = qwList[idx].buttonText().trim()
                    if (baseName.isEmpty()) return@mapNotNull null
                    val mult = itemMultipliers.getOrElse(idx) { 1.0 }
                    if (kotlin.math.abs(mult - 1.0) > 0.001) "$baseName(${formatMult(mult)})" else baseName
                }.joinToString(" + ")
                val notesStr = if (selECarbs > 0) {
                    val bd = "(Carbs${selCarbs}g+eCarbs${selECarbs}g)"
                    if (namesPart.isNotEmpty()) "$namesPart$bd" else bd
                } else namesPart
                onSelected(totalCarbs, notesStr)
            }
            .setNegativeButton("Cancel", null)
            .create()
        qwDlg.setCanceledOnTouchOutside(false)
        qwDlg.show()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        disposable.clear()
        regularPicker = null
        basalPicker = null
        carbsAmountPicker = null
        noteEditText = null
        basalTypeBtn = null
        customTimeEditText = null
        updateSitePanelFn = null
        _binding = null
    }

    private fun attachXdripTimeFormatter(editText: EditText) {
        editText.addTextChangedListener(object : TextWatcher {
            private var isFormatting = false
            private var prevDigits = ""
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {
                if (!isFormatting) prevDigits = s?.toString()?.filter { it.isDigit() } ?: ""
            }
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                if (isFormatting || s == null) return
                isFormatting = true
                try {
                    val digits = s.toString().filter { it.isDigit() }.take(4)
                    val formatted = when {
                        digits.length == 3 -> "${digits.substring(0, 1)}:${digits.substring(1)}"
                        digits.length >= 4 -> "${digits.substring(0, 2)}:${digits.substring(2)}"
                        else -> digits
                    }
                    if (s.toString() != formatted) {
                        s.replace(0, s.length, formatted)
                    }
                } finally {
                    isFormatting = false
                }
            }
        })
        fun finalizeAndValidateTimeInput(v: EditText) {
            val raw = v.text.toString().trim()
            if (raw.isEmpty()) return
            val digits = raw.filter { it.isDigit() }
            if (digits.length == 3) {
                v.setText("0${digits[0]}:${digits.substring(1)}")
                v.setSelection(v.text.length)
            }
            if (resolvePastXdripTime(v.text.toString(), System.currentTimeMillis()) == null) {
                ToastUtils.errorToast(ctx, "未来の時刻は入力できません（過去18時間以内の HH:MM を入力してください）")
            }
        }

        editText.setOnFocusChangeListener { v, hasFocus ->
            if (!hasFocus && v is EditText) {
                finalizeAndValidateTimeInput(v)
            } else if (hasFocus && v is EditText) {
                v.post { v.selectAll() }
            }
        }
        editText.setOnEditorActionListener { v, actionId, event ->
            val isConfirm = actionId == android.view.inputmethod.EditorInfo.IME_ACTION_DONE ||
                actionId == android.view.inputmethod.EditorInfo.IME_ACTION_NEXT ||
                actionId == android.view.inputmethod.EditorInfo.IME_ACTION_UNSPECIFIED ||
                (event != null && event.keyCode == android.view.KeyEvent.KEYCODE_ENTER && event.action == android.view.KeyEvent.ACTION_DOWN)
            if (isConfirm && v is EditText) {
                finalizeAndValidateTimeInput(v)
                val imm = v.context.getSystemService(Context.INPUT_METHOD_SERVICE) as? android.view.inputmethod.InputMethodManager
                imm?.hideSoftInputFromWindow(v.windowToken, 0)
                v.clearFocus()
                true
            } else {
                false
            }
        }
    }

    private fun resolvePastXdripTime(rawInput: String, nowMs: Long): Long? {
        val digits = rawInput.filter { it.isDigit() }
        val (hour, minute) = when (digits.length) {
            3 -> (digits.substring(0, 1).toIntOrNull() ?: return null) to (digits.substring(1, 3).toIntOrNull() ?: return null)
            4 -> (digits.substring(0, 2).toIntOrNull() ?: return null) to (digits.substring(2, 4).toIntOrNull() ?: return null)
            else -> return null
        }
        if (hour !in 0..23 || minute !in 0..59) return null
        val cal = java.util.Calendar.getInstance().apply {
            timeInMillis = nowMs
            set(java.util.Calendar.HOUR_OF_DAY, hour)
            set(java.util.Calendar.MINUTE, minute)
            set(java.util.Calendar.SECOND, 0)
            set(java.util.Calendar.MILLISECOND, 0)
        }
        var candidate = cal.timeInMillis
        if (candidate > nowMs + 60_000L) {
            if (candidate - nowMs <= 6 * 3600_000L) return null
            cal.add(java.util.Calendar.DAY_OF_YEAR, -1)
            candidate = cal.timeInMillis
        }
        val diffMins = (nowMs - candidate) / 60_000L
        return if (diffMins in 0..1080) candidate else null
    }

    override fun submit(): Boolean {
        if (_binding == null) return false
        syncAllInputOrders()
        val ultraRaw = SafeParse.stringToDouble(binding.insulin.text)
        val rapidRaw = SafeParse.stringToDouble(binding.carbs.text)
        val regRaw = SafeParse.stringToDouble(regularPicker?.text ?: "0.0")
        val basalRaw = SafeParse.stringToDouble(basalPicker?.text ?: "0.0")
        val carbsRaw = kotlin.math.floor(SafeParse.stringToDouble(carbsAmountPicker?.text ?: "0") + 0.5).toInt()
        val noteRaw = noteEditText?.text?.toString()?.trim() ?: ""

        val ultraUnits = if (ultraRaw > 0.0) constraintChecker.applyBolusConstraints(ConstraintObject(ultraRaw, aapsLogger)).value() else 0.0
        val rapidUnits = if (rapidRaw > 0.0) constraintChecker.applyBolusConstraints(ConstraintObject(rapidRaw, aapsLogger)).value() else 0.0
        val regUnits = if (regRaw > 0.0) constraintChecker.applyBolusConstraints(ConstraintObject(regRaw, aapsLogger)).value() else 0.0
        val basalUnits = if (basalRaw > 0.0) basalRaw else 0.0
        val carbsGrams = if (carbsRaw > 0) constraintChecker.applyCarbsConstraints(ConstraintObject(carbsRaw, aapsLogger)).value() else 0

        val totalSelected = ultraUnits + rapidUnits + regUnits + basalUnits + carbsGrams.toDouble()
        val actions: LinkedList<String?> = LinkedList()

        val activeOrderedTypes = inputOrderList.filter { type ->
            when (type) {
                "Ultra-Rapid" -> ultraUnits > 0.0
                "Rapid" -> rapidUnits > 0.0
                "Regular" -> regUnits > 0.0
                "Basal" -> basalUnits > 0.0
                else -> false
            }
        }

        if (ultraUnits > 0.0) {
            actions.add("Ultra-Rapid : " + "${decimalFormatter.to1Decimal(ultraUnits)} U".formatColor(context, rh, app.aaps.core.ui.R.attr.bolusColor))
        }
        if (rapidUnits > 0.0) {
            actions.add("Rapid : " + "${decimalFormatter.to1Decimal(rapidUnits)} U".formatColor(context, rh, app.aaps.core.ui.R.attr.bolusColor))
        }
        if (regUnits > 0.0) {
            actions.add("Regular : " + "${decimalFormatter.to1Decimal(regUnits)} U".formatColor(context, rh, app.aaps.core.ui.R.attr.bolusColor))
        }
        if (basalUnits > 0.0) {
            val basalName = if (isTresiba) "Basal (Tresiba 42h)" else "Basal (Lantus 24h)"
            actions.add("$basalName : " + "${decimalFormatter.to1Decimal(basalUnits)} U".formatColor(context, rh, app.aaps.core.ui.R.attr.bolusColor))
        }
        val hasBolusDose = (ultraUnits + rapidUnits + regUnits) > 0.0
        val hasBasalDose = basalUnits > 0.0
        val capturedBolusSite = if (hasBolusDose) selectedBolusSite else ""
        val capturedBasalSite = if (hasBasalDose) selectedBasalSite else ""
        val displaySite = capturedBolusSite.ifBlank { capturedBasalSite }
        if (displaySite.isNotBlank()) {
            actions.add("Site : " + displaySite.formatColor(context, rh, app.aaps.core.ui.R.attr.infoColor))
        }
        if (carbsGrams > 0) {
            val prefix = if (actions.isNotEmpty()) "<br/>" else ""
            actions.add("${prefix}Carbs : " + "${carbsGrams} g".formatColor(context, rh, app.aaps.core.ui.R.attr.carbsColor))
        }
        if (noteRaw.isNotEmpty()) {
            val prefix = if (carbsGrams == 0 && actions.isNotEmpty()) "<br/>" else ""
            actions.add("${prefix}Note : $noteRaw")
        }

        val rawTimeStr = customTimeEditText?.text?.toString()?.trim() ?: ""
        var parsedCustomPastTs: Long? = null
        if (rawTimeStr.isNotEmpty()) {
            val resolved = resolvePastXdripTime(rawTimeStr, System.currentTimeMillis())
            if (resolved == null) {
                ToastUtils.errorToast(ctx, "未来の時刻は入力できません（過去18時間以内の HH:MM を入力してください）")
                return false
            }
            parsedCustomPastTs = resolved
        }

        val displayTs = parsedCustomPastTs ?: (if (eventTimeChanged) eventTime else System.currentTimeMillis())
        actions.add("<br/><font color='#B0BEC5'>Logged at : ${dateUtil.timeString(displayTs)}</font>")

        if (totalSelected > 0.0) {
            activity?.let { activity ->
                OKDialog.showConfirmation(
                    activity,
                    rh.gs(app.aaps.core.ui.R.string.bolus),
                    HtmlHelper.fromHtml(Joiner.on("<br/>").join(actions)),
                    Runnable {
                    val baseTime = when {
                        parsedCustomPastTs != null -> parsedCustomPastTs - 60_000L
                        eventTimeChanged -> eventTime - 60_000L
                        else -> System.currentTimeMillis() - 60_000L
                    }
                    fun timeForType(typeKey: String): Long {
                        val orderIdx = activeOrderedTypes.indexOf(typeKey).coerceAtLeast(0)
                        return baseTime - (orderIdx * 60_000L)
                    }

                    val sitePrefs = ctx.getSharedPreferences("mdi_site_rotation_prefs", Context.MODE_PRIVATE)
                    if (capturedBolusSite.isNotBlank()) {
                        val prevBolusTs = sitePrefs.getLong("bolus_last_ts", 0L)
                        if (displayTs >= prevBolusTs) {
                            sitePrefs.edit()
                                .putString("bolus_last_site", capturedBolusSite)
                                .putLong("bolus_last_ts", displayTs)
                                .apply()
                        }
                    }
                    if (capturedBasalSite.isNotBlank()) {
                        val prevBasalTs = sitePrefs.getLong("basal_last_ts", 0L)
                        if (displayTs >= prevBasalTs) {
                            sitePrefs.edit()
                                .putString("basal_last_site", capturedBasalSite)
                                .putLong("basal_last_ts", displayTs)
                                .apply()
                        }
                    }

                    val activeBolusCount = listOf(ultraUnits, rapidUnits, regUnits).count { it > 0.0 }
                    val mixGroupTag = if (activeBolusCount >= 2) " #mix_$baseTime" else ""
                    val userNoteSuffix = if (noteRaw.isNotEmpty()) " - $noteRaw" else ""
                    val bolusSiteTag = if (capturedBolusSite.isNotBlank()) " [Site: $capturedBolusSite]" else ""
                    val basalSiteTag = if (capturedBasalSite.isNotBlank()) " [Site: $capturedBasalSite]" else ""
                    val saveList = mutableListOf<Completable>()
                    if (ultraUnits > 0.0) {
                        val bolusUltra = DetailedBolusInfo().apply {
                            eventType = TE.Type.CORRECTION_BOLUS
                            insulin = ultraUnits
                            context = this@InsulinDialog.context
                            notes = "Ultra-Rapid (MDI)$mixGroupTag$userNoteSuffix$bolusSiteTag"
                            timestamp = timeForType("Ultra-Rapid")
                        }.createBolus().apply {
                            icfg = app.aaps.core.data.model.ICfg("Ultra-Rapid", 5 * 3600_000L, 45 * 60_000L)
                        }
                        saveList.add(persistenceLayer.insertOrUpdateBolus(bolusUltra, Action.BOLUS, Sources.InsulinDialog, "Ultra-Rapid ${decimalFormatter.to1Decimal(ultraUnits)}U$userNoteSuffix$bolusSiteTag").ignoreElement())
                    }
                    if (rapidUnits > 0.0) {
                        val bolusRapid = DetailedBolusInfo().apply {
                            eventType = TE.Type.CORRECTION_BOLUS
                            insulin = rapidUnits
                            context = this@InsulinDialog.context
                            notes = "Rapid (MDI)$mixGroupTag$userNoteSuffix$bolusSiteTag"
                            timestamp = timeForType("Rapid")
                        }.createBolus().apply {
                            icfg = app.aaps.core.data.model.ICfg("Rapid", 5 * 3600_000L, 75 * 60_000L)
                        }
                        saveList.add(persistenceLayer.insertOrUpdateBolus(bolusRapid, Action.BOLUS, Sources.InsulinDialog, "Rapid ${decimalFormatter.to1Decimal(rapidUnits)}U$userNoteSuffix$bolusSiteTag").ignoreElement())
                    }
                    if (regUnits > 0.0) {
                        val bolusReg = DetailedBolusInfo().apply {
                            eventType = TE.Type.CORRECTION_BOLUS
                            insulin = regUnits
                            context = this@InsulinDialog.context
                            notes = "Regular (MDI)$mixGroupTag$userNoteSuffix$bolusSiteTag"
                            timestamp = timeForType("Regular")
                        }.createBolus().apply {
                            icfg = app.aaps.core.data.model.ICfg("Regular", 7 * 3600_000L, 120 * 60_000L)
                        }
                        saveList.add(persistenceLayer.insertOrUpdateBolus(bolusReg, Action.BOLUS, Sources.InsulinDialog, "Regular ${decimalFormatter.to1Decimal(regUnits)}U$userNoteSuffix$bolusSiteTag").ignoreElement())
                    }
                    if (basalUnits > 0.0) {
                        val basalTs = timeForType("Basal")
                        val basalName = if (isTresiba) "Tresiba" else "Lantus"
                        val noteTag = "$basalName: ${decimalFormatter.to1Decimal(basalUnits)}U$userNoteSuffix$basalSiteTag"
                        val teBasal = TE(
                            timestamp = basalTs,
                            type = TE.Type.NOTE,
                            note = noteTag,
                            glucoseUnit = profileUtil.units
                        )
                        saveList.add(persistenceLayer.insertOrUpdateTherapyEvent(teBasal).ignoreElement())
                    }

                    val finalizeInsulinAndRefresh = {
                        if (saveList.isNotEmpty()) {
                            val appSaver = CompositeDisposable()
                            appSaver += Completable.concat(saveList)
                                .subscribeOn(aapsSchedulers.io)
                                .observeOn(aapsSchedulers.main)
                                .subscribe({
                                    appSaver.dispose()
                                    automation.removeAutomationEventBolusReminder()
                                    rxBus.send(EventRefreshOverview("InsulinDialog", now = true))
                                }, { e ->
                                    aapsLogger.error(LTag.APS, "Error saving insulin", e)
                                    appSaver.dispose()
                                })
                        } else {
                            rxBus.send(EventRefreshOverview("InsulinDialog", now = true))
                        }
                    }

                    if (carbsGrams > 0) {
                        val detailedCarbInfo = DetailedBolusInfo().also {
                            it.eventType = TE.Type.CORRECTION_BOLUS
                            it.carbs = carbsGrams.toDouble()
                            it.context = context
                            it.notes = noteRaw
                            it.carbsTimestamp = displayTs
                        }
                        commandQueue.bolus(detailedCarbInfo, object : app.aaps.core.interfaces.queue.Callback() {
                            override fun run() {
                                rxBus.send(app.aaps.core.interfaces.rx.events.EventNewHistoryData(displayTs, true))
                                finalizeInsulinAndRefresh()
                            }
                        })
                    } else {
                        finalizeInsulinAndRefresh()
                    }
                })
            }
        } else {
            ToastUtils.warnToast(ctx, "No dose or carbs entered")
            return false
        }
        return true
    }

    override fun onResume() {
        super.onResume()
        if (!queryingProtection) {
            queryingProtection = true
            activity?.let { activity ->
                val cancelFail = {
                    queryingProtection = false
                    aapsLogger.debug(LTag.APS, "Dialog canceled on resume protection: ${this.javaClass.simpleName}")
                    ToastUtils.warnToast(ctx, R.string.dialog_canceled)
                    dismiss()
                }
                protectionCheck.queryProtection(activity, ProtectionCheck.Protection.BOLUS, { queryingProtection = false }, cancelFail, cancelFail)
            }
        }
    }
}
