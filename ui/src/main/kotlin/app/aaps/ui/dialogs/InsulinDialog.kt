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

        binding.insulinLabel.text = "超々速効"
        binding.carbsLabel.text = "超速効"

        val initUltra = savedInstanceState?.getDouble("ultraAmount") ?: 0.0
        val initRapid = savedInstanceState?.getDouble("rapidAmount") ?: 0.0
        val initRegular = savedInstanceState?.getDouble("regularAmount") ?: 0.0
        val initBasal = savedInstanceState?.getDouble("basalAmount") ?: 0.0

        binding.insulin.setParams(initUltra, 0.0, maxInsulin, mdiStep, DecimalFormat("0.0"), false, binding.okcancel.ok, textWatcher)
        binding.carbs.setParams(initRapid, 0.0, maxInsulin, mdiStep, DecimalFormat("0.0"), false, binding.okcancel.ok, textWatcher)
        binding.insulin.value = initUltra
        binding.carbs.value = initRapid

        fun fixPickerEditText(picker: NumberPicker, pickerView: ViewGroup) {
            for (i in 0 until pickerView.childCount) {
                val c = pickerView.getChildAt(i)
                if (c is EditText) {
                    c.setPadding(0, c.paddingTop, 0, c.paddingBottom)
                    c.setTextColor(binding.insulinLabel.currentTextColor)
                    c.setSelectAllOnFocus(true)
                    c.setOnFocusChangeListener { v, hasFocus ->
                        if (hasFocus && v is EditText) v.post { v.selectAll() }
                    }
                    c.setOnClickListener { v ->
                        if (v is EditText) v.selectAll()
                    }
                    c.addTextChangedListener(object : TextWatcher {
                        override fun afterTextChanged(s: Editable) {
                            val typed = SafeParse.stringToDouble(s.toString())
                            if (abs(picker.value - typed) > 0.001) picker.value = typed
                        }
                        override fun beforeTextChanged(s: CharSequence, start: Int, count: Int, after: Int) {}
                        override fun onTextChanged(s: CharSequence, start: Int, before: Int, count: Int) {}
                    })
                    if (c.text.isNullOrBlank()) c.setText("0.0")
                } else if (c is ViewGroup) {
                    fixPickerEditText(picker, c)
                }
            }
        }

        fixPickerEditText(binding.insulin, binding.insulin)
        fixPickerEditText(binding.carbs, binding.carbs)

        (binding.carbs.parent as? ViewGroup)?.let { row ->
            for (i in 0 until row.childCount) {
                val v = row.getChildAt(i)
                if (v is TextView && v.id != binding.carbsLabel.id && v.text?.toString()?.trim() == "g") {
                    v.text = "U"
                }
            }
        }

        // 速効（ヒューマリンR）と 持効型（ランタス / トレシーバ切替固定）の行を動的追加
        val carbsRow = binding.carbs.parent as? ViewGroup
        val rowsParent = carbsRow?.parent as? ViewGroup
        if (rowsParent != null) {
            val insertIdx = rowsParent.indexOfChild(carbsRow) + 1
            val textColor = binding.insulinLabel.currentTextColor

            fun createDynamicRow(labelView: View, picker: NumberPicker): LinearLayout {
                return LinearLayout(requireContext()).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = rh.dpToPx(6) }

                    addView(labelView, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f))
                    addView(picker, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                    val unitTv = TextView(requireContext()).apply {
                        text = "U"
                        setTextColor(textColor)
                        setPadding(rh.dpToPx(6), 0, 0, 0)
                    }
                    addView(unitTv)
                }
            }

            // 3行目：速効（ヒューマリンR）
            val regLabel = TextView(requireContext()).apply {
                text = "速効(R)"
                setTextColor(textColor)
                textSize = 15f
            }
            val regP = NumberPicker(requireContext()).apply {
                setParams(initRegular, 0.0, maxInsulin, mdiStep, DecimalFormat("0.0"), false, binding.okcancel.ok, textWatcher)
                value = initRegular
            }
            fixPickerEditText(regP, regP)
            regularPicker = regP
            rowsParent.addView(createDynamicRow(regLabel, regP), insertIdx)

            // 4行目：持効型（ランタス 24h / トレシーバ 42h 固定切替ボタン付き）
            val basalContainer = LinearLayout(requireContext()).apply {
                orientation = LinearLayout.VERTICAL
            }
            val basalTitle = TextView(requireContext()).apply {
                text = "持効型"
                setTextColor(textColor)
                textSize = 15f
            }
            val typeBtn = Button(requireContext()).apply {
                text = if (isTresiba) "トレシーバ(42h)" else "ランタス(24h)"
                textSize = 11f
                minHeight = 0
                minimumHeight = 0
                setPadding(rh.dpToPx(8), rh.dpToPx(2), rh.dpToPx(8), rh.dpToPx(2))
                setOnClickListener {
                    isTresiba = !isTresiba
                    sp.edit().putBoolean(keyIsTresiba, isTresiba).apply()
                    text = if (isTresiba) "トレシーバ(42h)" else "ランタス(24h)"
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
            rowsParent.addView(createDynamicRow(basalContainer, basP), insertIdx + 1)

            // 5行目：打った時間（◯分前・5分刻み・直接入力＋タップ全選択対応）
            val initMinsAgo = savedInstanceState?.getDouble("minutesAgo") ?: 0.0
            val minsLabel = TextView(requireContext()).apply {
                text = "打った時間"
                setTextColor(textColor)
                textSize = 15f
            }
            val minsWatcher = object : TextWatcher {
                override fun afterTextChanged(s: Editable) {
                    if (s.isEmpty()) s.append("0")
                }
                override fun beforeTextChanged(s: CharSequence, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence, start: Int, before: Int, count: Int) {}
            }
            val minsP = NumberPicker(requireContext()).apply {
                setParams(initMinsAgo, 0.0, 360.0, 5.0, DecimalFormat("0"), false, binding.okcancel.ok, minsWatcher)
                value = initMinsAgo
            }
            for (i in 0 until minsP.childCount) {
                val c = minsP.getChildAt(i)
                if (c is EditText) {
                    c.setPadding(0, c.paddingTop, 0, c.paddingBottom)
                    c.setTextColor(textColor)
                    c.setSelectAllOnFocus(true)
                    c.setOnFocusChangeListener { v, hasFocus ->
                        if (hasFocus && v is EditText) v.post { v.selectAll() }
                    }
                    c.setOnClickListener { v ->
                        if (v is EditText) v.selectAll()
                    }
                    c.addTextChangedListener(object : TextWatcher {
                        override fun afterTextChanged(s: Editable) {
                            val typed = SafeParse.stringToDouble(s.toString()).coerceIn(0.0, 360.0)
                            if (abs(minsP.value - typed) > 0.001) minsP.value = typed
                        }
                        override fun beforeTextChanged(s: CharSequence, start: Int, count: Int, after: Int) {}
                        override fun onTextChanged(s: CharSequence, start: Int, before: Int, count: Int) {}
                    })
                    if (c.text.isNullOrBlank()) c.setText("0")
                }
            }
            minutesAgoPicker = minsP
            val minsRow = LinearLayout(requireContext()).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = rh.dpToPx(6) }
                addView(minsLabel, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f))
                addView(minsP, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                val unitTv = TextView(requireContext()).apply {
                    text = "分前"
                    setTextColor(textColor)
                    setPadding(rh.dpToPx(6), 0, 0, 0)
                }
                addView(unitTv)
            }
            rowsParent.addView(minsRow, insertIdx + 2)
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
            actions.add("超々速効(ルムジェブ) : " + "${decimalFormatter.to1Decimal(ultraUnits)} U".formatColor(context, rh, app.aaps.core.ui.R.attr.bolusColor))
        }
        if (rapidUnits > 0.0) {
            actions.add("超速効(ノボラピッド) : " + "${decimalFormatter.to1Decimal(rapidUnits)} U".formatColor(context, rh, app.aaps.core.ui.R.attr.bolusColor))
        }
        if (regUnits > 0.0) {
            actions.add("速効(ヒューマリンR) : " + "${decimalFormatter.to1Decimal(regUnits)} U".formatColor(context, rh, app.aaps.core.ui.R.attr.bolusColor))
        }
        if (basalUnits > 0.0) {
            val basalName = if (isTresiba) "持効型(トレシーバ42h)" else "持効型(ランタス24h)"
            actions.add("$basalName : " + "${decimalFormatter.to1Decimal(basalUnits)} U".formatColor(context, rh, app.aaps.core.ui.R.attr.bolusColor))
        }

        val minsAgo = SafeParse.stringToDouble(minutesAgoPicker?.text ?: "0").toInt().coerceIn(0, 360)
        if (minsAgo > 0) {
            actions.add("打った時間 : ${minsAgo}分前")
        }

        val time = dateUtil.now() - minsAgo * 60_000L
        if (totalSelected > 0.0) {
            activity?.let { activity ->
                OKDialog.showConfirmation(activity, rh.gs(app.aaps.core.ui.R.string.bolus), HtmlHelper.fromHtml(Joiner.on("<br/>").join(actions)), {
                    val saveList = mutableListOf<Completable>()
                    if (ultraUnits > 0.0) {
                        val bolusUltra = DetailedBolusInfo().apply {
                            eventType = TE.Type.CORRECTION_BOLUS
                            insulin = ultraUnits
                            context = this@InsulinDialog.context
                            notes = "Lyumjev (MDI)"
                            timestamp = time
                        }.createBolus().apply {
                            icfg = app.aaps.core.data.model.ICfg("Lyumjev", 5 * 3600_000L, 45 * 60_000L)
                        }
                        saveList.add(persistenceLayer.insertOrUpdateBolus(bolusUltra, Action.BOLUS, Sources.InsulinDialog, "Lyumjev ${decimalFormatter.to1Decimal(ultraUnits)}U").ignoreElement())
                    }
                    if (rapidUnits > 0.0) {
                        val bolusRapid = DetailedBolusInfo().apply {
                            eventType = TE.Type.CORRECTION_BOLUS
                            insulin = rapidUnits
                            context = this@InsulinDialog.context
                            notes = "NovoRapid (MDI)"
                            timestamp = time - 1 * 60_000L
                        }.createBolus().apply {
                            icfg = app.aaps.core.data.model.ICfg("NovoRapid", 5 * 3600_000L, 75 * 60_000L)
                        }
                        saveList.add(persistenceLayer.insertOrUpdateBolus(bolusRapid, Action.BOLUS, Sources.InsulinDialog, "NovoRapid ${decimalFormatter.to1Decimal(rapidUnits)}U").ignoreElement())
                    }
                    if (regUnits > 0.0) {
                        val bolusReg = DetailedBolusInfo().apply {
                            eventType = TE.Type.CORRECTION_BOLUS
                            insulin = regUnits
                            context = this@InsulinDialog.context
                            notes = "HumulinR (MDI)"
                            timestamp = time - 2 * 60_000L
                        }.createBolus().apply {
                            icfg = app.aaps.core.data.model.ICfg("HumulinR", 7 * 3600_000L, 120 * 60_000L)
                        }
                        saveList.add(persistenceLayer.insertOrUpdateBolus(bolusReg, Action.BOLUS, Sources.InsulinDialog, "HumulinR ${decimalFormatter.to1Decimal(regUnits)}U").ignoreElement())
                    }
                    if (basalUnits > 0.0) {
                        val noteTag = if (isTresiba) "Tresiba: ${decimalFormatter.to1Decimal(basalUnits)}U" else "Lantus: ${decimalFormatter.to1Decimal(basalUnits)}U"
                        val teBasal = TE(
                            timestamp = time - 3 * 60_000L,
                            type = TE.Type.NOTE,
                            note = noteTag,
                            glucoseUnit = app.aaps.core.interfaces.db.GlucoseUnit.MGDL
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
