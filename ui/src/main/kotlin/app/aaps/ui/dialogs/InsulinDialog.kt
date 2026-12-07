package app.aaps.ui.dialogs

import android.content.Context
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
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

    private var queryingProtection = false
    private val disposable = CompositeDisposable()
    private var _binding: DialogTreatmentBinding? = null
    private val binding get() = _binding!!

    private var regularPicker: NumberPicker? = null
    private var basalPicker: NumberPicker? = null
    private var basalTypeBtn: Button? = null
    private var minutesAgoPicker: NumberPicker? = null
    private var isTresiba = false

    private val prefsName = "mdi_custom_insulin_prefs"
    private val keyIsTresiba = "basal_is_tresiba"

    private val textWatcher: TextWatcher = object : TextWatcher {
        override fun afterTextChanged(s: Editable) {
            _binding?.let {
                if (s.isEmpty()) s.append("0.0")
                validateInputs()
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
    }

    override fun onSaveInstanceState(savedInstanceState: Bundle) {
        super.onSaveInstanceState(savedInstanceState)
        savedInstanceState.putDouble("ultraAmount", binding.insulin.value)
        savedInstanceState.putDouble("rapidAmount", binding.carbs.value)
        savedInstanceState.putDouble("regularAmount", regularPicker?.value ?: 0.0)
        savedInstanceState.putDouble("basalAmount", basalPicker?.value ?: 0.0)
        savedInstanceState.putDouble("minutesAgo", minutesAgoPicker?.value ?: 0.0)
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        onCreateViewGeneral()
        _binding = DialogTreatmentBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        val maxInsulin = constraintChecker.getMaxBolusAllowed().value()
        val mdiStep = 0.5
        val sp = requireContext().getSharedPreferences(prefsName, Context.MODE_PRIVATE)
        isTresiba = sp.getBoolean(keyIsTresiba, false)

        binding.insulinLabel.text = "Ultra-Rapid"
        binding.carbsLabel.text = "Rapid"

        val initUltra = savedInstanceState?.getDouble("ultraAmount") ?: 0.0
        val initRapid = savedInstanceState?.getDouble("rapidAmount") ?: 0.0
        val initRegular = savedInstanceState?.getDouble("regularAmount") ?: 0.0
        val initBasal = savedInstanceState?.getDouble("basalAmount") ?: 0.0

        binding.insulin.setParams(initUltra, 0.0, maxInsulin, mdiStep, DecimalFormat("0.0"), false, binding.okcancel.ok, textWatcher)
        binding.carbs.setParams(initRapid, 0.0, maxInsulin, mdiStep, DecimalFormat("0.0"), false, binding.okcancel.ok, textWatcher)
        binding.insulin.value = initUltra
        binding.carbs.value = initRapid

        val labelTextColor = binding.insulinLabel.currentTextColor.let {
            if (it == android.graphics.Color.BLACK || it == 0) android.graphics.Color.WHITE else it
        }
        binding.insulinLabel.setTextColor(labelTextColor)
        binding.carbsLabel.setTextColor(labelTextColor)

        fun fixPickerEditText(picker: NumberPicker, pickerView: ViewGroup, defaultStr: String = "0.0") {
            for (i in 0 until pickerView.childCount) {
                val c = pickerView.getChildAt(i)
                if (c is EditText) {
                    c.setPadding(0, c.paddingTop, 0, c.paddingBottom)
                    c.setTextColor(labelTextColor)
                    c.setSelectAllOnFocus(true)
                    c.setOnFocusChangeListener { v, hasFocus ->
                        if (hasFocus && v is EditText) v.post { v.selectAll() }
                    }
                    c.setOnClickListener { v ->
                        if (v is EditText) v.selectAll()
                    }
                    c.addTextChangedListener(object : TextWatcher {
                        override fun afterTextChanged(s: Editable) {
                            val raw = s.toString().trim()
                            if (raw.isEmpty() || raw == "-" || raw == "." || raw == "-.") return
                            val typed = SafeParse.stringToDouble(raw)
                            if (c.hasFocus()) {
                                picker.currentValue = typed
                            } else if (abs(picker.value - typed) > 0.001) {
                                picker.value = typed
                            }
                        }
                        override fun beforeTextChanged(s: CharSequence, start: Int, count: Int, after: Int) {}
                        override fun onTextChanged(s: CharSequence, start: Int, before: Int, count: Int) {}
                    })
                    if (c.text.isNullOrBlank()) c.setText(defaultStr)
                } else if (c is ViewGroup) {
                    fixPickerEditText(picker, c, defaultStr)
                }
            }
        }

        fixPickerEditText(binding.insulin, binding.insulin)
        fixPickerEditText(binding.carbs, binding.carbs)

        val carbsRow = binding.carbs.parent as? ViewGroup
        carbsRow?.let { row ->
            for (i in 0 until row.childCount) {
                val v = row.getChildAt(i)
                if (v is TextView && v.id != binding.carbsLabel.id && v.text?.toString()?.trim() == "g") {
                    v.text = "U"
                }
            }
        }

        val rowsParent = carbsRow?.parent as? ViewGroup
        if (rowsParent != null && carbsRow != null) {
            val insertIdx = rowsParent.indexOfChild(carbsRow) + 1
            val labelWidthPx = rh.dpToPx(120)
            val pickerWidthPx = rh.dpToPx(130)
            val pickerHeightPx = rh.dpToPx(40)
            val unitMinWidthPx = rh.dpToPx(45)
            val pad10 = rh.dpToPx(10)
            val pad5 = rh.dpToPx(5)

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

            fun createXmlMatchedRow(labelView: View, picker: NumberPicker, unitStr: String): LinearLayout {
                return LinearLayout(requireContext()).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = rh.dpToPx(2) }

                    addView(labelView, LinearLayout.LayoutParams(labelWidthPx, ViewGroup.LayoutParams.WRAP_CONTENT))
                    addView(picker, LinearLayout.LayoutParams(pickerWidthPx, pickerHeightPx))
                    val unitTv = TextView(requireContext()).apply {
                        text = unitStr
                        setTextColor(labelTextColor)
                        setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, refUnitTextSizePx)
                        minWidth = unitMinWidthPx
                        gravity = Gravity.START or Gravity.CENTER_VERTICAL
                        setPadding(pad5, 0, pad5, 0)
                    }
                    addView(unitTv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                }
            }

            // 3行目：Regular（ヒューマリンR）
            val regLabel = TextView(requireContext()).apply {
                text = "Regular"
                setTextColor(labelTextColor)
                setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, refLabelTextSizePx)
                typeface = refLabelTypeface
                setPadding(pad10, pad10, pad10, pad10)
            }
            val regP = NumberPicker(requireContext()).apply {
                setParams(initRegular, 0.0, maxInsulin, mdiStep, DecimalFormat("0.0"), false, binding.okcancel.ok, textWatcher)
                value = initRegular
            }
            fixPickerEditText(regP, regP)
            regularPicker = regP
            rowsParent.addView(createXmlMatchedRow(regLabel, regP, "U"), insertIdx)

            // 4行目：Basal（Lantus 24h / Tresiba 42h 固定切替ボタン付き）
            val basalContainer = LinearLayout(requireContext()).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(pad10, rh.dpToPx(4), pad10, rh.dpToPx(4))
            }
            val basalTitle = TextView(requireContext()).apply {
                text = "Basal"
                setTextColor(labelTextColor)
                setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, refLabelTextSizePx)
                typeface = refLabelTypeface
            }
            val typeBtn = Button(requireContext()).apply {
                text = if (isTresiba) "Tresiba (42h)" else "Lantus (24h)"
                textSize = 11f
                minHeight = 0
                minimumHeight = 0
                setPadding(rh.dpToPx(6), rh.dpToPx(2), rh.dpToPx(6), rh.dpToPx(2))
                setOnClickListener {
                    isTresiba = !isTresiba
                    sp.edit().putBoolean(keyIsTresiba, isTresiba).apply()
                    text = if (isTresiba) "Tresiba (42h)" else "Lantus (24h)"
                }
            }
            basalTypeBtn = typeBtn
            basalContainer.addView(basalTitle)
            basalContainer.addView(typeBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))

            val basP = NumberPicker(requireContext()).apply {
                setParams(initBasal, 0.0, 100.0, mdiStep, DecimalFormat("0.0"), false, binding.okcancel.ok, textWatcher)
                value = initBasal
            }
            fixPickerEditText(basP, basP)
            basalPicker = basP
            rowsParent.addView(createXmlMatchedRow(basalContainer, basP, "U"), insertIdx + 1)

            // 5行目：Time Offset（-360〜+360 min・5分刻み・時計アイコン付き）
            val initMinsOffset = savedInstanceState?.getDouble("minutesAgo") ?: 0.0
            val minsLabel = TextView(requireContext()).apply {
                text = "Time Offset"
                setTextColor(labelTextColor)
                setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, refLabelTextSizePx)
                typeface = refLabelTypeface
                setPadding(pad10, pad10, pad10, pad10)
                val clockDrawable = androidx.core.content.ContextCompat.getDrawable(requireContext(), android.R.drawable.ic_lock_idle_alarm)?.mutate()
                clockDrawable?.setTint(labelTextColor)
                clockDrawable?.setBounds(0, 0, rh.dpToPx(18), rh.dpToPx(18))
                setCompoundDrawables(null, null, clockDrawable, null)
                compoundDrawablePadding = rh.dpToPx(4)
            }
            val minsP = NumberPicker(requireContext()).apply {
                setParams(initMinsOffset, -360.0, 360.0, 5.0, DecimalFormat("0"), false, binding.okcancel.ok, textWatcher)
                setOnValueChangedListener { timeOffset: Double ->
                    val newTime = eventTimeOriginal + timeOffset.toLong() * 1000 * 60
                    updateDateTime(newTime)
                }
            }
            fixPickerEditText(minsP, minsP, "0")
            minutesAgoPicker = minsP
            rowsParent.addView(createXmlMatchedRow(minsLabel, minsP, "min"), insertIdx + 2)
        }

        binding.recordOnly.isChecked = true
        binding.recordOnlyLayout.visibility = View.GONE
        binding.insulinLabel.labelFor = binding.insulin.editTextId
        binding.carbsLabel.labelFor = binding.carbs.editTextId
    }

    override fun onDestroyView() {
        super.onDestroyView()
        disposable.clear()
        regularPicker = null
        basalPicker = null
        basalTypeBtn = null
        minutesAgoPicker = null
        _binding = null
    }

    override fun submit(): Boolean {
        if (_binding == null) return false
        val ultraRaw = SafeParse.stringToDouble(binding.insulin.text)
        val rapidRaw = SafeParse.stringToDouble(binding.carbs.text)
        val regRaw = SafeParse.stringToDouble(regularPicker?.text ?: "0.0")
        val basalRaw = SafeParse.stringToDouble(basalPicker?.text ?: "0.0")

        val ultraUnits = if (ultraRaw > 0.0) constraintChecker.applyBolusConstraints(ConstraintObject(ultraRaw, aapsLogger)).value() else 0.0
        val rapidUnits = if (rapidRaw > 0.0) constraintChecker.applyBolusConstraints(ConstraintObject(rapidRaw, aapsLogger)).value() else 0.0
        val regUnits = if (regRaw > 0.0) constraintChecker.applyBolusConstraints(ConstraintObject(regRaw, aapsLogger)).value() else 0.0
        val basalUnits = if (basalRaw > 0.0) basalRaw else 0.0

        val totalSelected = ultraUnits + rapidUnits + regUnits + basalUnits
        val actions: LinkedList<String?> = LinkedList()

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

        val timeOffset = (minutesAgoPicker?.value ?: 0.0).toInt().coerceIn(-360, 360)
        if (timeOffset > 0) {
            actions.add(rh.gs(app.aaps.core.ui.R.string.alarminxmin, timeOffset).formatColor(context, rh, app.aaps.core.ui.R.attr.infoColor))
        }
        if (eventTimeChanged || timeOffset != 0) {
            actions.add(rh.gs(app.aaps.core.ui.R.string.time) + ": " + dateUtil.dateAndTimeString(eventTime))
        }

        if (totalSelected > 0.0) {
            activity?.let { activity ->
                OKDialog.showConfirmation(activity, rh.gs(app.aaps.core.ui.R.string.bolus), HtmlHelper.fromHtml(Joiner.on("<br/>").join(actions)), {
                    if (timeOffset > 0) {
                        // 未来予定の場合はDBに自動登録せず、設定内容を記載した時計アラームのみをセット
                        try {
                            val cal = java.util.Calendar.getInstance()
                            cal.add(java.util.Calendar.MINUTE, timeOffset)
                            val hour = cal.get(java.util.Calendar.HOUR_OF_DAY)
                            val minute = cal.get(java.util.Calendar.MINUTE)
                            val parts = mutableListOf<String>()
                            if (ultraUnits > 0.0) parts.add("Ultra-Rapid ${decimalFormatter.to1Decimal(ultraUnits)}U")
                            if (rapidUnits > 0.0) parts.add("Rapid ${decimalFormatter.to1Decimal(rapidUnits)}U")
                            if (regUnits > 0.0) parts.add("Regular ${decimalFormatter.to1Decimal(regUnits)}U")
                            if (basalUnits > 0.0) parts.add("${if (isTresiba) "Tresiba" else "Lantus"} ${decimalFormatter.to1Decimal(basalUnits)}U")
                            val alarmMsg = "Insulin: ${parts.joinToString(" + ")}"
                            val intent = android.content.Intent(android.provider.AlarmClock.ACTION_SET_ALARM).apply {
                                putExtra(android.provider.AlarmClock.EXTRA_HOUR, hour)
                                putExtra(android.provider.AlarmClock.EXTRA_MINUTES, minute)
                                putExtra(android.provider.AlarmClock.EXTRA_MESSAGE, alarmMsg)
                                putExtra(android.provider.AlarmClock.EXTRA_SKIP_UI, true)
                            }
                            activity.startActivity(intent)
                            ToastUtils.okToast(ctx, "Alarm set: ${String.format("%02d:%02d", hour, minute)} ($alarmMsg)")
                        } catch (e: Exception) {
                            aapsLogger.error(LTag.APS, "Failed to set insulin alarm", e)
                        }
                        return@showConfirmation
                    }

                    // 確認ダイアログのOKを押した瞬間の1分前（-60,000ms）を基準時刻に統一
                    val time = if (eventTimeChanged) {
                        eventTime - 60_000L
                    } else {
                        System.currentTimeMillis() - 60_000L + timeOffset * 60_000L
                    }
                    val saveList = mutableListOf<Completable>()
                    if (ultraUnits > 0.0) {
                        val bolusUltra = DetailedBolusInfo().apply {
                            eventType = TE.Type.CORRECTION_BOLUS
                            insulin = ultraUnits
                            context = this@InsulinDialog.context
                            notes = "Ultra-Rapid (MDI)"
                            timestamp = time
                        }.createBolus().apply {
                            icfg = app.aaps.core.data.model.ICfg("Ultra-Rapid", 5 * 3600_000L, 45 * 60_000L)
                        }
                        saveList.add(persistenceLayer.insertOrUpdateBolus(bolusUltra, Action.BOLUS, Sources.InsulinDialog, "Ultra-Rapid ${decimalFormatter.to1Decimal(ultraUnits)}U").ignoreElement())
                    }
                    if (rapidUnits > 0.0) {
                        val bolusRapid = DetailedBolusInfo().apply {
                            eventType = TE.Type.CORRECTION_BOLUS
                            insulin = rapidUnits
                            context = this@InsulinDialog.context
                            notes = "Rapid (MDI)"
                            timestamp = time
                        }.createBolus().apply {
                            icfg = app.aaps.core.data.model.ICfg("Rapid", 5 * 3600_000L, 75 * 60_000L)
                        }
                        saveList.add(persistenceLayer.insertOrUpdateBolus(bolusRapid, Action.BOLUS, Sources.InsulinDialog, "Rapid ${decimalFormatter.to1Decimal(rapidUnits)}U").ignoreElement())
                    }
                    if (regUnits > 0.0) {
                        val bolusReg = DetailedBolusInfo().apply {
                            eventType = TE.Type.CORRECTION_BOLUS
                            insulin = regUnits
                            context = this@InsulinDialog.context
                            notes = "Regular (MDI)"
                            timestamp = time
                        }.createBolus().apply {
                            icfg = app.aaps.core.data.model.ICfg("Regular", 7 * 3600_000L, 120 * 60_000L)
                        }
                        saveList.add(persistenceLayer.insertOrUpdateBolus(bolusReg, Action.BOLUS, Sources.InsulinDialog, "Regular ${decimalFormatter.to1Decimal(regUnits)}U").ignoreElement())
                    }
                    if (basalUnits > 0.0) {
                        val noteTag = if (isTresiba) "Tresiba: ${decimalFormatter.to1Decimal(basalUnits)}U" else "Lantus: ${decimalFormatter.to1Decimal(basalUnits)}U"
                        val teBasal = TE(
                            timestamp = time,
                            type = TE.Type.NOTE,
                            note = noteTag,
                            glucoseUnit = profileUtil.units
                        )
                        saveList.add(persistenceLayer.insertOrUpdateTherapyEvent(teBasal).ignoreElement())
                    }
                    if (saveList.isNotEmpty()) {
                        val appSaver = CompositeDisposable()
                        appSaver += Completable.merge(saveList)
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
                    }
                })
            }
        } else {
            activity?.let { activity ->
                OKDialog.show(activity, rh.gs(app.aaps.core.ui.R.string.bolus), rh.gs(app.aaps.core.ui.R.string.no_action_selected))
            }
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
