package app.aaps.ui.dialogs

import android.content.Context
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.text.format.DateFormat
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import app.aaps.core.data.time.T
import app.aaps.core.interfaces.constraints.ConstraintsChecker
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.rx.bus.RxBus
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.core.interfaces.utils.SafeParse
import app.aaps.core.keys.BooleanKey
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.core.objects.wizard.QuickWizard
import app.aaps.core.objects.wizard.QuickWizardEntry
import app.aaps.core.ui.toast.ToastUtils
import app.aaps.ui.R
import app.aaps.ui.databinding.DialogEditQuickwizardBinding
import app.aaps.ui.events.EventQuickWizardChange
import com.google.android.material.timepicker.MaterialTimePicker
import com.google.android.material.timepicker.TimeFormat
import dagger.android.support.DaggerDialogFragment
import org.json.JSONException
import java.text.DecimalFormat
import javax.inject.Inject

class EditQuickWizardDialog : DaggerDialogFragment(), View.OnClickListener {

    @Inject lateinit var rxBus: RxBus
    @Inject lateinit var aapsLogger: AAPSLogger
    @Inject lateinit var quickWizard: QuickWizard
    @Inject lateinit var dateUtil: DateUtil
    @Inject lateinit var constraintChecker: ConstraintsChecker
    @Inject lateinit var ctx: Context
    @Inject lateinit var preferences: Preferences
    @Inject lateinit var rh: app.aaps.core.interfaces.resources.ResourceHelper
    @Inject lateinit var fabricPrivacy: app.aaps.core.interfaces.utils.fabric.FabricPrivacy

    var position = -1
    private var fromSeconds: Int = 0
    private var toSeconds: Int = 0

    companion object {

        const val MIN_PERCENTAGE: Double = 10.0
        const val MAX_PERCENTAGE: Double = 200.0
        const val DEFAULT_PERCENTAGE: Double = 100.0
    }

    private var _binding: DialogEditQuickwizardBinding? = null

    // This property is only valid between onCreateView and onDestroyView.
    private val binding get() = _binding!!

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        dialog?.window?.requestFeature(Window.FEATURE_NO_TITLE)
        dialog?.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN)
        isCancelable = true
        dialog?.setCanceledOnTouchOutside(false)
        _binding = DialogEditQuickwizardBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        (arguments ?: savedInstanceState)?.let { bundle ->
            position = bundle.getInt("position", -1)
        }
        var entry = if (position == -1) quickWizard.newEmptyItem() else quickWizard[position]

        (view as? ViewGroup)?.let { rootVg ->
            fun findTitleTextView(vg: ViewGroup): android.widget.TextView? {
                for (i in 0 until vg.childCount) {
                    val child = vg.getChildAt(i)
                    if (child is android.widget.TextView && child.text?.toString()?.contains("QuickWizard", ignoreCase = true) == true) {
                        return child
                    }
                    if (child is ViewGroup) {
                        findTitleTextView(child)?.let { return it }
                    }
                }
                return null
            }
            val titleTv = findTitleTextView(rootVg)
            val headerRow = titleTv?.parent as? ViewGroup
            if (titleTv != null && headerRow != null && headerRow.findViewWithTag<View>("qw_settings_info_btn") == null) {
                val iconColor = titleTv.currentTextColor
                val density = resources.displayMetrics.density
                val iconSizePx = (20 * density).toInt()
                val infoDrawable = object : android.graphics.drawable.Drawable() {
                    private val strokePaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                        color = iconColor
                        style = android.graphics.Paint.Style.STROKE
                        strokeWidth = 1.5f * density
                    }
                    private val fillPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                        color = iconColor
                        style = android.graphics.Paint.Style.FILL
                    }
                    override fun draw(canvas: android.graphics.Canvas) {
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
                    override fun setAlpha(alpha: Int) { strokePaint.alpha = alpha; fillPaint.alpha = alpha }
                    override fun setColorFilter(colorFilter: android.graphics.ColorFilter?) { strokePaint.colorFilter = colorFilter; fillPaint.colorFilter = colorFilter }
                    @Deprecated("Deprecated in Java")
                    override fun getOpacity(): Int = android.graphics.PixelFormat.TRANSLUCENT
                }
                val infoBtn = android.widget.LinearLayout(requireContext()).apply {
                    tag = "qw_settings_info_btn"
                    gravity = android.view.Gravity.CENTER
                    setPadding((8 * density).toInt(), (6 * density).toInt(), (16 * density).toInt(), (6 * density).toInt())
                    contentDescription = "QuickWizard Settings Help"
                    isClickable = true
                    isFocusable = true
                    addView(
                        android.widget.ImageView(requireContext()).apply {
                            setImageDrawable(infoDrawable)
                            scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
                        },
                        android.widget.LinearLayout.LayoutParams(iconSizePx, iconSizePx)
                    )
                    setOnClickListener {
                        val helpHtml = """
                            <b>【QuickWizard テンプレート編集ガイド】</b><br/><br/>
                            ・<b>基本入力</b>：テンプレート名・糖質量（Carbs）・補正割合（Corr：10〜200%、範囲外確定時は100%へ自動補正）を設定できます。各入力欄はタップで全選択されます。<br/>
                            ・<b>☆ / ★（お気に入り登録）</b>：テンプレート名右横の星アイコンをタップして黄色（★）にすると、QuickWizard 一覧の最上部に優先表示されます。<br/>
                            ・<b>QW（既存テンプレート合算）</b>：Carbs 横の QW ボタンから登録済みの複数メニュー（ご飯＋味噌汁＋納豆など）を選択した順番どおりに合算し、合計糖質量とテンプレート名を自動入力できます。<br/>
                            ・<b>Add eCarbs（遅延糖質）</b>：脂質・タンパク質が多い食事向けに、遅れて吸収される糖質と開始オフセット（分単位表示固定）を設定できます。<br/>
                            ・<b>DUPLICATE（複製）</b>：既存テンプレート編集時、現在の設定を引き継いだまま新規作成モード（末尾に Copy 付与）へ切り替えます。<br/>
                            ・<b>DELETE（削除）</b>：既存テンプレート編集時、確認ダイアログを経てテンプレートを削除します。
                        """.trimIndent()
                        androidx.appcompat.app.AlertDialog.Builder(requireContext())
                            .setTitle("テンプレート設定 ガイド")
                            .setMessage(androidx.core.text.HtmlCompat.fromHtml(helpHtml, androidx.core.text.HtmlCompat.FROM_HTML_MODE_LEGACY))
                            .setPositiveButton("Close", null)
                            .show()
                    }
                }
                val lp = when (headerRow) {
                    is androidx.constraintlayout.widget.ConstraintLayout -> androidx.constraintlayout.widget.ConstraintLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply {
                        topToTop = titleTv.id
                        bottomToBottom = titleTv.id
                        endToEnd = androidx.constraintlayout.widget.ConstraintLayout.LayoutParams.PARENT_ID
                    }
                    is android.widget.RelativeLayout -> android.widget.RelativeLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply {
                        addRule(android.widget.RelativeLayout.ALIGN_PARENT_END)
                        addRule(android.widget.RelativeLayout.CENTER_VERTICAL)
                    }
                    else -> android.widget.FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply {
                        gravity = android.view.Gravity.END or android.view.Gravity.CENTER_VERTICAL
                    }
                }
                headerRow.addView(infoBtn, lp)
                infoBtn.bringToFront()
            }
        }

        if (preferences.get(BooleanKey.WearControl)) {
            binding.devicePhoneCheckbox.visibility = View.VISIBLE
            binding.deviceWatchCheckbox.visibility = View.VISIBLE
            binding.devicePhoneImage.visibility = View.VISIBLE
            binding.deviceWatchImage.visibility = View.VISIBLE
        } else {
            binding.devicePhoneCheckbox.visibility = View.GONE
            binding.deviceWatchCheckbox.visibility = View.GONE
            binding.devicePhoneImage.visibility = View.GONE
            binding.deviceWatchImage.visibility = View.GONE
        }

        if (preferences.get(BooleanKey.OverviewUseSuperBolus)) {
            binding.useSuperBolus.visibility = View.VISIBLE
        } else {
            binding.useSuperBolus.visibility = View.GONE
        }

        fun validateButtonText(allowEmpty: Boolean = false): Boolean {
            val buttonText = binding.buttonEdit.text.toString().trim()
            if (buttonText.isEmpty()) {
                if (!allowEmpty) {
                    ToastUtils.warnToast(activity ?: context ?: ctx, R.string.change_your_input)
                    binding.buttonEdit.requestFocus()
                    binding.buttonEdit.post { binding.buttonEdit.selectAll() }
                }
                return false
            }
            val isDuplicateName = quickWizard.list().indices.any { idx ->
                idx != position && quickWizard[idx].buttonText().trim().equals(buttonText, ignoreCase = true)
            }
            if (isDuplicateName) {
                ToastUtils.warnToast(activity ?: context ?: ctx, "A template with the same name already exists")
                binding.buttonEdit.requestFocus()
                binding.buttonEdit.post { binding.buttonEdit.selectAll() }
                return false
            }
            return true
        }

        fun makeQwStableKey(name: String, c: Int, useEc: Int, c2: Int): String =
            "${name.trim()}|$c|$useEc|$c2"

        val favPrefs = requireContext().getSharedPreferences("mdi_qw_history_prefs", Context.MODE_PRIVATE)
        val initialFavSet = (favPrefs.getStringSet("qw_favorite_keys_v1", emptySet()) ?: emptySet()).toMutableSet()
        val oldEntryKey = if (position in 0 until quickWizard.size()) {
            makeQwStableKey(entry.buttonText(), entry.carbs(), entry.useEcarbs(), entry.carbs2())
        } else {
            ""
        }

        var isFavoriteChecked = oldEntryKey.isNotEmpty() && oldEntryKey in initialFavSet
        var isDuplicatedEntry = false

        val favStarBtn = android.widget.TextView(requireContext()).apply {
            textSize = 26f
            gravity = android.view.Gravity.CENTER
            isClickable = true
            isFocusable = true
            setPadding(rh.dpToPx(10), rh.dpToPx(4), rh.dpToPx(6), rh.dpToPx(4))
        }
        fun refreshFavStarUi() {
            favStarBtn.text = if (isFavoriteChecked) "★" else "☆"
            favStarBtn.setTextColor(
                if (isFavoriteChecked) android.graphics.Color.parseColor("#FFD54F")
                else android.graphics.Color.parseColor("#8899A6")
            )
        }
        refreshFavStarUi()
        favStarBtn.setOnClickListener {
            isFavoriteChecked = !isFavoriteChecked
            refreshFavStarUi()
        }

        // TextInputLayout を少し短くし、その右横に星アイコンのみ配置
        val tilView = (binding.buttonEdit.parent?.parent as? View) ?: (binding.buttonEdit.parent as? View)
        val outerFormContainer = tilView?.parent as? ViewGroup
        if (outerFormContainer != null && tilView != null) {
            val tilIdx = outerFormContainer.indexOfChild(tilView)
            val origTilLp = tilView.layoutParams
            val leftBalanceSpacer = View(requireContext()).apply {
                layoutParams = android.widget.LinearLayout.LayoutParams(rh.dpToPx(38), 1)
            }
            val nameWithStarRow = android.widget.LinearLayout(requireContext()).apply {
                orientation = android.widget.LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
                layoutParams = origTilLp
            }
            outerFormContainer.removeView(tilView)
            tilView.layoutParams = android.widget.LinearLayout.LayoutParams(
                0,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                1f
            )
            nameWithStarRow.addView(leftBalanceSpacer)
            nameWithStarRow.addView(tilView)
            nameWithStarRow.addView(favStarBtn)

            if (tilIdx >= 0) {
                outerFormContainer.addView(nameWithStarRow, tilIdx)
            } else {
                outerFormContainer.addView(nameWithStarRow)
            }
        }

        // WizardDialog / InsulinDialog と完全統一：Carbs ラベルのすぐ右隣に Button 型の QW ボタンを配置
        fun findCarbsLabelTv(vg: ViewGroup): android.widget.TextView? {
            for (i in 0 until vg.childCount) {
                val ch = vg.getChildAt(i)
                if (ch is android.widget.TextView && ch !is android.widget.Button &&
                    ch.text?.toString()?.contains("Carb", ignoreCase = true) == true
                ) {
                    return ch
                }
                if (ch is ViewGroup) {
                    findCarbsLabelTv(ch)?.let { return it }
                }
            }
            return null
        }
        val carbsLabelTv = (binding.carbsInput.parent as? ViewGroup)?.let { findCarbsLabelTv(it) }
            ?: (binding.root as? ViewGroup)?.let { findCarbsLabelTv(it) }
        val carbsLabelParent = carbsLabelTv?.parent as? ViewGroup
        if (carbsLabelTv != null && carbsLabelParent != null && carbsLabelParent.findViewWithTag<View>("edit_qw_btn") == null) {
            val labelIdx = carbsLabelParent.indexOfChild(carbsLabelTv)
            val origMarginLp = carbsLabelTv.layoutParams as? ViewGroup.MarginLayoutParams
            val rowLp = android.widget.LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                gravity = android.view.Gravity.CENTER_VERTICAL
                if (origMarginLp != null) {
                    setMargins(origMarginLp.leftMargin, origMarginLp.topMargin, origMarginLp.rightMargin, origMarginLp.bottomMargin)
                    marginStart = origMarginLp.marginStart
                }
            }
            val carbsLabelRow = android.widget.LinearLayout(requireContext()).apply {
                orientation = android.widget.LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
                layoutParams = rowLp
            }
            carbsLabelParent.removeView(carbsLabelTv)
            carbsLabelTv.minWidth = 0
            carbsLabelTv.minimumWidth = 0
            carbsLabelTv.layoutParams = android.widget.LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            val qwAddBtn = android.widget.Button(requireContext()).apply {
                tag = "edit_qw_btn"
                text = "QW"
                textSize = 12f
                maxLines = 1
                minHeight = 0
                minimumHeight = 0
                minWidth = 0
                minimumWidth = 0
                setPadding(rh.dpToPx(6), rh.dpToPx(3), rh.dpToPx(6), rh.dpToPx(3))
                layoutParams = android.widget.LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    marginStart = rh.dpToPx(6)
                    gravity = android.view.Gravity.CENTER_VERTICAL
                }
                setOnClickListener {
                    QuickWizardPickerHelper.show(
                        ctx = requireContext(),
                        childFragmentManager = childFragmentManager,
                        quickWizard = quickWizard,
                        rh = rh,
                        fabricPrivacy = fabricPrivacy,
                        managementOnly = false
                    ) { result ->
                        if (result.totalCarbs > 0) {
                            val maxC = constraintChecker.getMaxCarbsAllowed().value().toDouble()
                            val clamped = result.totalCarbs.toDouble().coerceIn(0.0, maxC)
                            binding.carbsInput.currentValue = clamped
                            binding.carbsInput.value = clamped
                            fun setCarbsText(vg: ViewGroup) {
                                for (i in 0 until vg.childCount) {
                                    val ch = vg.getChildAt(i)
                                    if (ch is android.widget.EditText) {
                                        ch.setText(clamped.toInt().toString())
                                        return
                                    } else if (ch is ViewGroup) {
                                        setCarbsText(ch)
                                    }
                                }
                            }
                            setCarbsText(binding.carbsInput)
                        }
                        if (result.combinedNotes.isNotBlank()) {
                            binding.buttonEdit.setText(result.combinedNotes)
                        }
                    }
                }
            }
            carbsLabelRow.addView(carbsLabelTv)
            carbsLabelRow.addView(qwAddBtn)
            if (labelIdx >= 0) {
                carbsLabelParent.addView(carbsLabelRow, labelIdx)
            } else {
                carbsLabelParent.addView(carbsLabelRow)
            }
        }

        binding.buttonEdit.setSelectAllOnFocus(true)
        var skipNextButtonBlurCheck = false
        binding.buttonEdit.setOnFocusChangeListener { v, hasFocus ->
            if (hasFocus && v is android.widget.EditText) {
                v.post { v.selectAll() }
            } else if (!hasFocus && v is android.widget.EditText) {
                if (skipNextButtonBlurCheck) {
                    skipNextButtonBlurCheck = false
                } else {
                    validateButtonText(allowEmpty = true)
                }
            }
        }

        binding.buttonEdit.setOnClickListener { v ->
            if (v is android.widget.EditText) {
                v.selectAll()
            }
        }

        val confirmButtonEdit: (android.widget.EditText) -> Boolean = { et ->
            skipNextButtonBlurCheck = true
            val isValid = validateButtonText(allowEmpty = false)
            if (isValid) {
                val imm = androidx.core.content.ContextCompat.getSystemService(et.context, android.view.inputmethod.InputMethodManager::class.java)
                imm?.hideSoftInputFromWindow(et.windowToken, 0)
                et.clearFocus()
            }
            true
        }

        binding.buttonEdit.setOnEditorActionListener { v, actionId, event ->
            val isEnterKey = event != null && (event.keyCode == android.view.KeyEvent.KEYCODE_ENTER || event.keyCode == android.view.KeyEvent.KEYCODE_NUMPAD_ENTER)
            val isConfirmAction = actionId == android.view.inputmethod.EditorInfo.IME_ACTION_DONE ||
                actionId == android.view.inputmethod.EditorInfo.IME_ACTION_NEXT ||
                actionId == android.view.inputmethod.EditorInfo.IME_ACTION_GO ||
                actionId == android.view.inputmethod.EditorInfo.IME_ACTION_SEND ||
                actionId == android.view.inputmethod.EditorInfo.IME_ACTION_UNSPECIFIED
            if ((isConfirmAction || isEnterKey) && v is android.widget.EditText) {
                confirmButtonEdit(v)
            } else {
                false
            }
        }

        binding.buttonEdit.setOnKeyListener { v, keyCode, event ->
            if ((keyCode == android.view.KeyEvent.KEYCODE_ENTER || keyCode == android.view.KeyEvent.KEYCODE_NUMPAD_ENTER) &&
                v is android.widget.EditText
            ) {
                if (event.action == android.view.KeyEvent.ACTION_UP) {
                    confirmButtonEdit(v)
                }
                true
            } else {
                false
            }
        }

        binding.okcancel.ok.setOnClickListener {
            if (!validateButtonText(allowEmpty = false)) return@setOnClickListener
            val buttonText = binding.buttonEdit.text.toString().trim()

            fun getPickerValue(picker: ViewGroup, fallback: Double): Double {
                fun findEditText(vg: ViewGroup): android.widget.EditText? {
                    for (i in 0 until vg.childCount) {
                        val c = vg.getChildAt(i)
                        if (c is android.widget.EditText) return c
                        if (c is ViewGroup) findEditText(c)?.let { return it }
                    }
                    return null
                }
                val editText = findEditText(picker)
                val text = editText?.text?.toString()?.trim()
                editText?.clearFocus()
                if (picker === binding.time) {
                    if (!text.isNullOrEmpty() && text != "-" && text != "." && text.toDoubleOrNull() != null) {
                        val directVal = SafeParse.stringToDouble(text)
                        binding.time.value = directVal
                        return directVal
                    }
                    return binding.time.value
                }
                return if (!text.isNullOrEmpty() && text != "-" && text != ".") SafeParse.stringToDouble(text) else fallback
            }
            val carbs = getPickerValue(binding.carbsInput, binding.carbsInput.value).toInt()
            val carbs2 = getPickerValue(binding.carbs2, binding.carbs2.value).toInt()
            val carbTime = getPickerValue(binding.carbTimeInput, binding.carbTimeInput.value).toInt()
            val rawPercentage = getPickerValue(binding.correctionInput, binding.correctionInput.value)
            if (rawPercentage < MIN_PERCENTAGE || rawPercentage > MAX_PERCENTAGE) {
                binding.correctionInput.currentValue = DEFAULT_PERCENTAGE
                binding.correctionInput.value = DEFAULT_PERCENTAGE
                fun resetCorrText(vg: ViewGroup) {
                    for (i in 0 until vg.childCount) {
                        val ch = vg.getChildAt(i)
                        if (ch is android.widget.EditText) {
                            ch.setText(DEFAULT_PERCENTAGE.toInt().toString())
                            return
                        } else if (ch is ViewGroup) resetCorrText(ch)
                    }
                }
                resetCorrText(binding.correctionInput)
                ToastUtils.warnToast(activity ?: context ?: ctx, "Correction must be between 10% and 200% (reset to 100%)")
                return@setOnClickListener
            }
            val percentage = rawPercentage
            val timeVal = getPickerValue(binding.time, binding.time.value).toInt()
            val durationVal = getPickerValue(binding.duration, binding.duration.value).toInt()
            val useECarbs = binding.useEcarbs.isChecked

            if (carbs > 0 || (useECarbs && carbs2 > 0)) {
                try {
                    entry.storage.put("buttonText", buttonText)
                    entry.storage.put("carbs", carbs)
                    entry.storage.put("carbTime", carbTime)
                    entry.storage.put("useAlarm", checkBoxToRadioNumbers(binding.alarm.isChecked))
                    entry.storage.put("validFrom", fromSeconds)
                    entry.storage.put("validTo", toSeconds)
                    entry.storage.put("useBG", checkBoxToRadioNumbers(binding.useBg.isChecked))
                    entry.storage.put("useCOB", checkBoxToRadioNumbers(binding.useCob.isChecked))
                    entry.storage.put("useIob", checkBoxToRadioNumbers(binding.useIob.isChecked))
                    entry.storage.put("usePositiveIobOnly", checkBoxToRadioNumbers(binding.usePositiveIobOnly.isChecked))
                    entry.storage.put("useTrend", useTrendToInt())
                    entry.storage.put("useSuperBolus", checkBoxToRadioNumbers(binding.useSuperBolus.isChecked))
                    entry.storage.put("useTempTarget", checkBoxToRadioNumbers(binding.useTempTarget.isChecked))
                    entry.storage.put("percentage", percentage)
                    if (binding.devicePhoneCheckbox.isChecked && binding.deviceWatchCheckbox.isChecked) {
                        entry.storage.put("device", QuickWizardEntry.DEVICE_ALL)
                    } else if (binding.devicePhoneCheckbox.isChecked) {
                        entry.storage.put("device", QuickWizardEntry.DEVICE_PHONE)
                    } else if (binding.deviceWatchCheckbox.isChecked) {
                        entry.storage.put("device", QuickWizardEntry.DEVICE_WATCH)
                    }
                    entry.storage.put("useEcarbs", checkBoxToRadioNumbers(useECarbs))
                    entry.storage.put("time", timeVal)
                    entry.storage.put("duration", durationVal)
                    entry.storage.put("carbs2", carbs2)
                } catch (e: JSONException) {
                    aapsLogger.error("Unhandled exception", e)
                }

                val updatedFavSet = (favPrefs.getStringSet("qw_favorite_keys_v1", emptySet()) ?: emptySet()).toMutableSet()
                if (oldEntryKey.isNotEmpty() && !isDuplicatedEntry) {
                    updatedFavSet.remove(oldEntryKey)
                }
                val newEntryKey = makeQwStableKey(
                    buttonText,
                    carbs,
                    checkBoxToRadioNumbers(useECarbs),
                    carbs2
                )
                if (isFavoriteChecked) {
                    updatedFavSet.add(newEntryKey)
                } else {
                    updatedFavSet.remove(newEntryKey)
                }
                favPrefs.edit().putStringSet("qw_favorite_keys_v1", updatedFavSet).apply()

                quickWizard.addOrUpdate(entry)
                rxBus.send(EventQuickWizardChange())
                dismiss()

            } else {
                ToastUtils.warnToast(context, R.string.change_your_input)
            }
        }
        binding.okcancel.cancel.setOnClickListener { dismiss() }

        if (position in 0 until quickWizard.size()) {
            val btnRow = binding.okcancel.cancel.parent as? ViewGroup
            if (btnRow != null) {
                val leftPad = (16 * resources.displayMetrics.density).toInt()
                btnRow.setPadding(leftPad, btnRow.paddingTop, btnRow.paddingRight, btnRow.paddingBottom)
                val spacer = View(requireContext()).apply {
                    layoutParams = android.widget.LinearLayout.LayoutParams(0, 0, 1f)
                }
                var duplicateBtnRef: View? = null
                val deleteBtn = com.google.android.material.button.MaterialButton(
                    requireContext(),
                    null,
                    com.google.android.material.R.attr.materialButtonOutlinedStyle
                ).apply {
                    text = "DELETE"
                    setTextColor(binding.okcancel.cancel.currentTextColor)
                    strokeWidth = 0
                    val lp = android.widget.LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply {
                        marginEnd = (4 * resources.displayMetrics.density).toInt()
                    }
                    layoutParams = lp
                    setOnClickListener {
                        val act = activity ?: return@setOnClickListener
                        val targetName = entry.buttonText().ifEmpty { binding.buttonEdit.text.toString().trim() }
                        app.aaps.core.ui.dialogs.OKDialog.showConfirmation(
                            act,
                            "DELETE",
                            "Delete template \"$targetName\"?",
                            Runnable {
                                if (position in 0 until quickWizard.size()) {
                                    if (oldEntryKey.isNotEmpty()) {
                                        val afterDelFav = (favPrefs.getStringSet("qw_favorite_keys_v1", emptySet()) ?: emptySet()).toMutableSet()
                                        afterDelFav.remove(oldEntryKey)
                                        favPrefs.edit().putStringSet("qw_favorite_keys_v1", afterDelFav).apply()
                                    }
                                    quickWizard.remove(position)
                                    rxBus.send(EventQuickWizardChange())
                                    ToastUtils.okToast(ctx, "Deleted $targetName")
                                }
                                dismiss()
                            }
                        )
                    }
                }
                val duplicateBtn = com.google.android.material.button.MaterialButton(
                    requireContext(),
                    null,
                    com.google.android.material.R.attr.materialButtonOutlinedStyle
                ).apply {
                    text = "DUPLICATE"
                    setTextColor(binding.okcancel.cancel.currentTextColor)
                    strokeWidth = 0
                    val lp = android.widget.LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply {
                        marginEnd = (4 * resources.displayMetrics.density).toInt()
                    }
                    layoutParams = lp
                    setOnClickListener {
                        isDuplicatedEntry = true
                        position = -1
                        entry = quickWizard.newEmptyItem()
                        val curName = binding.buttonEdit.text.toString().trim()
                        val copyName = if (curName.isNotEmpty()) "$curName Copy" else "Copy"
                        binding.buttonEdit.setText(copyName)
                        binding.buttonEdit.requestFocus()
                        binding.buttonEdit.post { binding.buttonEdit.selectAll() }
                        deleteBtn.visibility = View.GONE
                        duplicateBtnRef?.visibility = View.GONE
                        ToastUtils.okToast(ctx, "Duplicated template")
                    }
                }
                duplicateBtnRef = duplicateBtn
                val okIdx = btnRow.indexOfChild(binding.okcancel.ok)
                if (okIdx >= 0) {
                    btnRow.addView(spacer, okIdx)
                    btnRow.addView(duplicateBtn, okIdx + 1)
                    btnRow.addView(deleteBtn, okIdx + 2)
                } else {
                    btnRow.addView(spacer)
                    btnRow.addView(duplicateBtn)
                    btnRow.addView(deleteBtn)
                }
            }
        }

        binding.from.setOnClickListener {
            val clockFormat = if (DateFormat.is24HourFormat(context)) TimeFormat.CLOCK_24H else TimeFormat.CLOCK_12H
            val timePicker = MaterialTimePicker.Builder()
                .setTimeFormat(clockFormat)
                .setHour(T.secs(fromSeconds.toLong()).hours().toInt())
                .setMinute(T.secs((fromSeconds % 3600).toLong()).mins().toInt())
                .build()
            timePicker.addOnPositiveButtonClickListener {
                fromSeconds = (T.hours(timePicker.hour.toLong()).secs() + T.mins(timePicker.minute.toLong()).secs()).toInt()
                binding.from.text = dateUtil.timeString(dateUtil.secondsOfTheDayToMillisecondsOfHoursAndMinutes(fromSeconds))
            }
            timePicker.show(parentFragmentManager, "event_time_time_picker")
        }

        fromSeconds = entry.validFrom()
        binding.from.text = dateUtil.timeString(dateUtil.secondsOfTheDayToMillisecondsOfHoursAndMinutes(fromSeconds))

        binding.to.setOnClickListener {
            val clockFormat = if (DateFormat.is24HourFormat(context)) TimeFormat.CLOCK_24H else TimeFormat.CLOCK_12H
            val timePicker = MaterialTimePicker.Builder()
                .setTimeFormat(clockFormat)
                .setHour(T.secs(toSeconds.toLong()).hours().toInt())
                .setMinute(T.secs((toSeconds % 3600).toLong()).mins().toInt())
                .build()
            timePicker.addOnPositiveButtonClickListener {
                toSeconds = (T.hours(timePicker.hour.toLong()).secs() + T.mins(timePicker.minute.toLong()).secs()).toInt()
                binding.to.text = dateUtil.timeString(dateUtil.secondsOfTheDayToMillisecondsOfHoursAndMinutes(toSeconds))
            }
            timePicker.show(parentFragmentManager, "event_time_time_picker")
        }

        fun useECarbs(yes: Boolean) {
            if (yes) {
                binding.timeLabel.visibility = View.VISIBLE
                binding.time.visibility = View.VISIBLE
                binding.durationLabel.visibility = View.VISIBLE
                binding.duration.visibility = View.VISIBLE
                binding.carbs2Label.visibility = View.VISIBLE
                binding.carbs2.visibility = View.VISIBLE
                binding.minLabel.visibility = View.VISIBLE
                binding.hLabel.visibility = View.VISIBLE
                binding.gLabel.visibility = View.VISIBLE
            } else {
                binding.timeLabel.visibility = View.GONE
                binding.time.visibility = View.GONE
                binding.durationLabel.visibility = View.GONE
                binding.duration.visibility = View.GONE
                binding.carbs2Label.visibility = View.GONE
                binding.carbs2.visibility = View.GONE
                binding.minLabel.visibility = View.GONE
                binding.hLabel.visibility = View.GONE
                binding.gLabel.visibility = View.GONE
            }
        }

        binding.useEcarbs.setOnCheckedChangeListener { _, checkedId ->
            useECarbs(checkedId)
        }

        binding.useIob.setOnCheckedChangeListener { _, _ -> processIOB() }

        val maxCarbs = constraintChecker.getMaxCarbsAllowed().value().toDouble()

        binding.correctionInput.setParams(
            savedInstanceState?.getDouble("percentage")
                ?: DEFAULT_PERCENTAGE, -9999.0, 9999.0, 5.0, DecimalFormat("0"), false, null, null
        )

        binding.time.displayMinutesOnly = true
        binding.time.setParams(
            savedInstanceState?.getDouble("time")
                ?: 0.0, -7 * 24 * 60.0, 12 * 60.0, 5.0, DecimalFormat("0"), false, binding.okcancel.ok, null
        )

        binding.duration.setParams(
            savedInstanceState?.getDouble("duration")
                ?: 0.0, 0.0, 10.0, 1.0, DecimalFormat("0"), false, binding.okcancel.ok, null
        )

        binding.carbs2.setParams(
            savedInstanceState?.getDouble("carbs2")
                ?: 0.0, 0.0, maxCarbs, 1.0, DecimalFormat("0"), false, binding.okcancel.ok, null
        )

        binding.carbsInput.setParams(
            savedInstanceState?.getDouble("carbs")
                ?: 0.0, 0.0, maxCarbs, 1.0, DecimalFormat("0"), false, binding.okcancel.ok, null
        )

        binding.carbTimeInput.setParams(
            savedInstanceState?.getDouble("carb_time_input")
                ?: 0.0, -60.0, 60.0, 5.0, DecimalFormat("0"), false, binding.okcancel.ok, timeTextWatcher
        )

        fun formatMinutesDisplay(editText: android.widget.EditText) {
            val v = binding.time.currentValue
            val text = if (v == 0.0 && !binding.time.allowZero) "" else DecimalFormat("0").format(v)
            if (editText.text?.toString() != text) {
                editText.setText(text)
            }
        }

        fun clearInputLayoutError(vg: ViewGroup) {
            for (i in 0 until vg.childCount) {
                val ch = vg.getChildAt(i)
                if (ch is com.google.android.material.textfield.TextInputLayout) {
                    ch.error = null
                    ch.isErrorEnabled = false
                } else if (ch is ViewGroup) {
                    clearInputLayoutError(ch)
                }
            }
        }

        fun applySelectAllOnTap(pickerView: ViewGroup) {
            for (i in 0 until pickerView.childCount) {
                val c = pickerView.getChildAt(i)
                if (c is android.widget.EditText) {
                    c.setSelectAllOnFocus(true)
                    var skipNextBlurCommit = false
                    if (pickerView === binding.correctionInput) {
                        clearInputLayoutError(binding.correctionInput)
                        c.addTextChangedListener(object : TextWatcher {
                            override fun afterTextChanged(s: Editable?) {
                                val raw = s?.toString()?.trim() ?: ""
                                clearInputLayoutError(binding.correctionInput)
                                binding.okcancel.ok.visibility = View.VISIBLE
                                if (raw.isEmpty() || raw == "-" || raw == ".") return
                                val typed = SafeParse.stringToDouble(raw)
                                if (typed in MIN_PERCENTAGE..MAX_PERCENTAGE) {
                                    binding.correctionInput.currentValue = typed
                                }
                            }
                            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                        })
                    }
                    if (pickerView === binding.time) {
                        binding.time.setOnValueChangedListener {
                            if (!c.hasFocus()) {
                                c.post { formatMinutesDisplay(c) }
                            }
                        }
                    }
                    val existingListener = c.onFocusChangeListener
                    c.setOnFocusChangeListener { v, hasFocus ->
                        if (pickerView !== binding.correctionInput && pickerView !== binding.time) {
                            existingListener?.onFocusChange(v, hasFocus)
                        }
                        if (hasFocus && v is android.widget.EditText) {
                            v.post { v.selectAll() }
                        } else if (!hasFocus && v is android.widget.EditText) {
                            if (skipNextBlurCommit) {
                                skipNextBlurCommit = false
                            } else {
                                commitPickerInput(v, pickerView)
                            }
                        }
                    }

                    if (pickerView === binding.correctionInput || pickerView === binding.time) {
                        c.imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_DONE
                        val handleConfirm: (android.widget.EditText) -> Boolean = { editText ->
                            skipNextBlurCommit = true
                            commitPickerInput(editText, pickerView)
                            val imm = androidx.core.content.ContextCompat.getSystemService(editText.context, android.view.inputmethod.InputMethodManager::class.java)
                            imm?.hideSoftInputFromWindow(editText.windowToken, 0)
                            editText.clearFocus()
                            true
                        }
                        c.setOnEditorActionListener { v, actionId, event ->
                            val isEnterKey = event != null && (event.keyCode == android.view.KeyEvent.KEYCODE_ENTER || event.keyCode == android.view.KeyEvent.KEYCODE_NUMPAD_ENTER)
                            val isConfirmAction = actionId == android.view.inputmethod.EditorInfo.IME_ACTION_DONE ||
                                actionId == android.view.inputmethod.EditorInfo.IME_ACTION_NEXT ||
                                actionId == android.view.inputmethod.EditorInfo.IME_ACTION_GO ||
                                actionId == android.view.inputmethod.EditorInfo.IME_ACTION_SEND ||
                                actionId == android.view.inputmethod.EditorInfo.IME_ACTION_UNSPECIFIED
                            if ((isConfirmAction || isEnterKey) && v is android.widget.EditText) {
                                handleConfirm(v)
                            } else {
                                false
                            }
                        }
                        c.setOnKeyListener { v, keyCode, event ->
                            if ((keyCode == android.view.KeyEvent.KEYCODE_ENTER || keyCode == android.view.KeyEvent.KEYCODE_NUMPAD_ENTER) &&
                                v is android.widget.EditText
                            ) {
                                if (event.action == android.view.KeyEvent.ACTION_UP) {
                                    handleConfirm(v)
                                }
                                true
                            } else {
                                false
                            }
                        }
                    }

                    c.setOnClickListener { v ->
                        if (v is android.widget.EditText) {
                            v.selectAll()
                        }
                    }
                } else if (c is ViewGroup) {
                    applySelectAllOnTap(c)
                }
            }
        }

        binding.correctionInput.value = entry.percentage().toDouble()
        binding.correctionInput.setOnValueChangedListener {
            var innerEt: android.widget.EditText? = null
            fun findEt(vg: ViewGroup) {
                for (i in 0 until vg.childCount) {
                    val ch = vg.getChildAt(i)
                    if (ch is android.widget.EditText) { innerEt = ch; return }
                    else if (ch is ViewGroup) findEt(ch)
                }
            }
            findEt(binding.correctionInput)
            if (innerEt?.hasFocus() != true) {
                val cur = binding.correctionInput.value
                if (cur > MAX_PERCENTAGE) {
                    binding.correctionInput.value = MAX_PERCENTAGE
                } else if (cur < MIN_PERCENTAGE) {
                    binding.correctionInput.value = MIN_PERCENTAGE
                }
            }
        }

        applySelectAllOnTap(binding.carbsInput)
        applySelectAllOnTap(binding.carbs2)
        applySelectAllOnTap(binding.carbTimeInput)
        applySelectAllOnTap(binding.correctionInput)
        applySelectAllOnTap(binding.time)
        applySelectAllOnTap(binding.duration)

        toSeconds = entry.validTo()
        binding.to.text = dateUtil.timeString(dateUtil.secondsOfTheDayToMillisecondsOfHoursAndMinutes(toSeconds))

        binding.buttonEdit.setText(entry.buttonText())
        when (entry.device()) {
            QuickWizardEntry.DEVICE_ALL   -> {
                binding.devicePhoneCheckbox.isChecked = true
                binding.deviceWatchCheckbox.isChecked = true
            }

            QuickWizardEntry.DEVICE_PHONE -> {
                binding.devicePhoneCheckbox.isChecked = true
                binding.deviceWatchCheckbox.isChecked = false
            }

            QuickWizardEntry.DEVICE_WATCH -> {
                binding.devicePhoneCheckbox.isChecked = false
                binding.deviceWatchCheckbox.isChecked = true
            }
        }
        binding.carbsInput.value = SafeParse.stringToDouble(entry.carbs().toString())
        binding.carbTimeInput.value = SafeParse.stringToDouble(entry.carbTime().toString())
        binding.alarm.isChecked = radioNumbersToCheckBox(entry.useAlarm())

        binding.useBg.isChecked = radioNumbersToCheckBox(entry.useBG())
        binding.useCob.isChecked = radioNumbersToCheckBox(entry.useCOB())
        binding.useIob.isChecked = radioNumbersToCheckBox(entry.useIOB())
        binding.usePositiveIobOnly.isChecked = radioNumbersToCheckBox(entry.usePositiveIOBOnly())
        processIntToTrendSelection(entry.useTrend())
        binding.useSuperBolus.isChecked = radioNumbersToCheckBox(entry.useSuperBolus())
        binding.useTempTarget.isChecked = radioNumbersToCheckBox(entry.useTempTarget())

        binding.useEcarbs.isChecked = radioNumbersToCheckBox(entry.useEcarbs())
        binding.carbs2.value = SafeParse.stringToDouble(entry.carbs2().toString())
        val initialTime = SafeParse.stringToDouble(entry.time().toString())
        binding.time.value = initialTime
        binding.time.post {
            val display = if (initialTime == 0.0) "" else DecimalFormat("0").format(initialTime)
            fun setTimeEditText(vg: ViewGroup) {
                for (i in 0 until vg.childCount) {
                    val child = vg.getChildAt(i)
                    if (child is android.widget.EditText) {
                        child.setText(display)
                        return
                    } else if (child is ViewGroup) {
                        setTimeEditText(child)
                    }
                }
            }
            setTimeEditText(binding.time)
        }
        binding.duration.value = SafeParse.stringToDouble(entry.duration().toString())
        useECarbs(radioNumbersToCheckBox(entry.useEcarbs()))

        binding.useCob.setOnCheckedChangeListener { _, _ -> processCob() }

        binding.useTrendCheckbox.setOnCheckedChangeListener { _, _ -> processTrend() }

        processCob()
        processIOB()

        binding.correctionInput.post {
            fun rebindCorrectionEditText(vg: ViewGroup) {
                for (i in 0 until vg.childCount) {
                    val c = vg.getChildAt(i)
                    if (c is android.widget.EditText) {
                        var skipBlur = false
                        c.imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_DONE
                        c.setOnFocusChangeListener { v, hasFocus ->
                            if (hasFocus && v is android.widget.EditText) {
                                v.post { v.selectAll() }
                            } else if (!hasFocus && v is android.widget.EditText) {
                                if (skipBlur) {
                                    skipBlur = false
                                } else {
                                    commitPickerInput(v, binding.correctionInput)
                                }
                            }
                        }
                        val confirmAction: (android.widget.EditText) -> Boolean = { et ->
                            skipBlur = true
                            commitPickerInput(et, binding.correctionInput)
                            val imm = androidx.core.content.ContextCompat.getSystemService(et.context, android.view.inputmethod.InputMethodManager::class.java)
                            imm?.hideSoftInputFromWindow(et.windowToken, 0)
                            et.clearFocus()
                            true
                        }
                        c.setOnEditorActionListener { v, actionId, event ->
                            val isEnter = event != null && (event.keyCode == android.view.KeyEvent.KEYCODE_ENTER || event.keyCode == android.view.KeyEvent.KEYCODE_NUMPAD_ENTER)
                            val isImeDone = actionId == android.view.inputmethod.EditorInfo.IME_ACTION_DONE ||
                                actionId == android.view.inputmethod.EditorInfo.IME_ACTION_NEXT ||
                                actionId == android.view.inputmethod.EditorInfo.IME_ACTION_GO ||
                                actionId == android.view.inputmethod.EditorInfo.IME_ACTION_SEND ||
                                actionId == android.view.inputmethod.EditorInfo.IME_ACTION_UNSPECIFIED
                            if ((isImeDone || isEnter) && v is android.widget.EditText) {
                                confirmAction(v)
                            } else {
                                false
                            }
                        }
                        c.setOnKeyListener { v, keyCode, event ->
                            if ((keyCode == android.view.KeyEvent.KEYCODE_ENTER || keyCode == android.view.KeyEvent.KEYCODE_NUMPAD_ENTER) &&
                                v is android.widget.EditText
                            ) {
                                if (event.action == android.view.KeyEvent.ACTION_UP) {
                                    confirmAction(v)
                                }
                                true
                            } else {
                                false
                            }
                        }
                        return
                    } else if (c is ViewGroup) {
                        rebindCorrectionEditText(c)
                    }
                }
            }
            rebindCorrectionEditText(binding.correctionInput)
        }
    }

    override fun onClick(v: View?) {
        //
    }

    override fun onResume() {
        super.onResume()
        dialog?.window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt("position", position)
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    private fun commitPickerInput(v: android.widget.EditText, pickerView: ViewGroup) {
        val raw = v.text?.toString()?.trim() ?: ""
        if (pickerView === binding.correctionInput) {
            val typed = if (raw.isEmpty() || raw == "-" || raw == ".") 0.0 else SafeParse.stringToDouble(raw)
            if (typed > MAX_PERCENTAGE || typed < MIN_PERCENTAGE) {
                val defaultStr = DEFAULT_PERCENTAGE.toInt().toString()
                fun applyReset100All(vg: ViewGroup) {
                    for (i in 0 until vg.childCount) {
                        val ch = vg.getChildAt(i)
                        if (ch is android.widget.EditText) {
                            ch.setText(defaultStr)
                            ch.setSelection(defaultStr.length)
                        } else if (ch is ViewGroup) {
                            applyReset100All(ch)
                        }
                    }
                }
                binding.correctionInput.currentValue = DEFAULT_PERCENTAGE
                binding.correctionInput.value = DEFAULT_PERCENTAGE
                applyReset100All(binding.correctionInput)
                binding.correctionInput.post {
                    binding.correctionInput.currentValue = DEFAULT_PERCENTAGE
                    binding.correctionInput.value = DEFAULT_PERCENTAGE
                    applyReset100All(binding.correctionInput)
                    binding.okcancel.ok.visibility = View.VISIBLE
                }
                val toastCtx = activity ?: context ?: ctx
                ToastUtils.warnToast(toastCtx, "Correction must be between 10% and 200% (reset to 100%)")
            } else {
                binding.correctionInput.currentValue = typed
                binding.correctionInput.value = typed
                val validStr = typed.toInt().toString()
                v.setText(validStr)
                v.setSelection(validStr.length)
                binding.okcancel.ok.visibility = View.VISIBLE
            }
        } else if (pickerView === binding.time) {
            val typed = if (raw.isEmpty() || raw == "-" || raw == ".") 0.0 else SafeParse.stringToDouble(raw)
            if (typed > 12 * 60.0 || typed < -7 * 24 * 60.0) {
                binding.time.currentValue = 0.0
                binding.time.value = 0.0
                v.setText("")
                v.post { v.setText("") }
                ToastUtils.warnToast(activity ?: context ?: ctx, app.aaps.core.ui.R.string.constraint_applied)
            } else {
                binding.time.currentValue = typed
                binding.time.value = typed
                val display = if (typed == 0.0) "" else typed.toInt().toString()
                v.setText(display)
                if (display.isNotEmpty()) v.setSelection(display.length)
                v.post { v.setText(display) }
            }
        } else if (pickerView is app.aaps.core.ui.elements.NumberPicker) {
            if (raw.isNotEmpty() && raw != "-" && raw != ".") {
                val typed = SafeParse.stringToDouble(raw)
                val clamped = typed.coerceIn(pickerView.minValue, pickerView.maxValue)
                pickerView.currentValue = clamped
                pickerView.value = clamped
                v.setText(if (clamped == 0.0) "" else clamped.toInt().toString())
            }
        }
        validateInputs()
    }

    private fun processCob() {
        if (binding.useCob.isChecked) {
            binding.useIob.isChecked = true
        }
    }

    private fun processIOB() {
        if (!binding.useIob.isChecked) {
            binding.useCob.isChecked = false
            binding.usePositiveIobOnly.isChecked = false
            binding.usePositiveIobOnly.visibility = View.GONE
        } else {
            binding.usePositiveIobOnly.visibility = View.VISIBLE
        }
    }

    private fun processTrend() {
        if (binding.useTrendCheckbox.isChecked) {
            binding.useTrend.setSelection(0)
            binding.useTrend.visibility = View.VISIBLE
            binding.useTrendSubline.visibility = View.VISIBLE
        } else {
            binding.useTrend.visibility = View.GONE
            binding.useTrendSubline.visibility = View.GONE
        }
    }

    private fun validateInputs() {
        val maxCarbs = constraintChecker.getMaxCarbsAllowed().value().toDouble()
        val time = binding.time.value.toInt()
        if (time > 12 * 60 || time < -7 * 24 * 60) {
            binding.time.value = 0.0
            ToastUtils.warnToast(ctx, app.aaps.core.ui.R.string.constraint_applied)
        }
        if (binding.duration.value > 10) {
            binding.duration.value = 0.0
            ToastUtils.warnToast(ctx, app.aaps.core.ui.R.string.constraint_applied)
        }
        if (binding.carbs2.value.toInt() > maxCarbs) {
            binding.carbs2.value = 0.0
            ToastUtils.warnToast(ctx, R.string.carbs_constraint_applied)
        }

        //validate input for normal carbs
        if (binding.carbsInput.value.toInt() > maxCarbs) {
            binding.carbsInput.value = 0.0
            ToastUtils.warnToast(ctx, R.string.carbs_constraint_applied)
        }

        //validate input for percentage
        val pct = binding.correctionInput.value
        if (pct > MAX_PERCENTAGE) {
            binding.correctionInput.currentValue = DEFAULT_PERCENTAGE
            binding.correctionInput.value = DEFAULT_PERCENTAGE
            ToastUtils.warnToast(ctx, "Correction must be between 10% and 200% (reset to 100%)")
        }
    }

    private val textWatcher: TextWatcher = object : TextWatcher {
        override fun afterTextChanged(s: Editable) {
            _binding?.let {
                validateInputs()
            }
        }

        override fun beforeTextChanged(s: CharSequence, start: Int, count: Int, after: Int) {}
        override fun onTextChanged(s: CharSequence, start: Int, before: Int, count: Int) {}
    }

    private val timeTextWatcher = object : TextWatcher {
        override fun afterTextChanged(s: Editable) {
            _binding?.let { binding ->
                binding.alarm.isChecked = binding.carbTimeInput.value > 0
            }
        }

        override fun beforeTextChanged(s: CharSequence, start: Int, count: Int, after: Int) {}
        override fun onTextChanged(s: CharSequence, start: Int, before: Int, count: Int) {

        }
    }

    //Radio Group to CheckBox transition - backward JSON compatibility
    private fun checkBoxToRadioNumbers(bool: Boolean): Int {
        return if (bool) 0 else 1
    }

    //Radio Group to CheckBox transition - backward JSON compatibility
    private fun radioNumbersToCheckBox(theInt: Int): Boolean {
        return theInt == 0
    }

    private fun useTrendToInt(): Int {
        if (binding.useTrendCheckbox.isChecked) {
            when (binding.useTrend.selectedItemPosition) {
                0 -> return QuickWizardEntry.YES
                1 -> return QuickWizardEntry.POSITIVE_ONLY
                2 -> return QuickWizardEntry.NEGATIVE_ONLY
            }
        } else {
            return QuickWizardEntry.NO
        }
        return QuickWizardEntry.NO
    }

    private fun processIntToTrendSelection(theInt: Int) {
        when (theInt) {
            QuickWizardEntry.YES           -> {
                binding.useTrendCheckbox.isChecked = true
                processTrend()
            }

            QuickWizardEntry.NO            -> {
                binding.useTrendCheckbox.isChecked = false
                processTrend()
            }

            QuickWizardEntry.POSITIVE_ONLY -> {
                binding.useTrendCheckbox.isChecked = true
                processTrend()
                binding.useTrend.setSelection(1)
            }

            QuickWizardEntry.NEGATIVE_ONLY -> {
                binding.useTrendCheckbox.isChecked = true
                processTrend()
                binding.useTrend.setSelection(2)
            }
        }
    }

}
