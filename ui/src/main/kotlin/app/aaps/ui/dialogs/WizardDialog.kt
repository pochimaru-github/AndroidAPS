package app.aaps.ui.dialogs

import android.annotation.SuppressLint
import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.CompoundButton
import androidx.fragment.app.FragmentManager
import app.aaps.core.data.configuration.Constants
import app.aaps.core.data.model.GlucoseUnit
import app.aaps.core.data.time.T
import app.aaps.core.interfaces.constraints.ConstraintsChecker
import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.core.interfaces.iob.IobCobCalculator
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.overview.LastBgData
import app.aaps.core.interfaces.plugin.ActivePlugin
import app.aaps.core.interfaces.profile.Profile
import app.aaps.core.interfaces.profile.ProfileFunction
import app.aaps.core.interfaces.profile.ProfileUtil
import app.aaps.core.interfaces.protection.ProtectionCheck
import app.aaps.core.interfaces.resources.ResourceHelper
import app.aaps.core.interfaces.rx.AapsSchedulers
import app.aaps.core.interfaces.rx.bus.RxBus
import app.aaps.core.interfaces.rx.events.EventAutosensCalculationFinished
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.core.interfaces.utils.DecimalFormatter
import app.aaps.core.interfaces.utils.Round
import app.aaps.core.interfaces.utils.SafeParse
import app.aaps.core.interfaces.utils.fabric.FabricPrivacy
import app.aaps.core.keys.BooleanKey
import app.aaps.core.keys.IntKey
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.core.objects.constraints.ConstraintObject
import app.aaps.core.objects.extensions.formatColor
import app.aaps.core.objects.extensions.round
import app.aaps.core.objects.extensions.valueToUnits
import app.aaps.core.objects.profile.ProfileSealed
import app.aaps.core.objects.wizard.BolusWizard
import app.aaps.core.ui.extensions.runOnUiThread
import app.aaps.core.ui.extensions.toVisibility
import app.aaps.core.ui.toast.ToastUtils
import app.aaps.core.utils.HtmlHelper
import app.aaps.ui.R
import app.aaps.ui.databinding.DialogWizardBinding
import dagger.android.support.DaggerDialogFragment
import io.reactivex.rxjava3.disposables.CompositeDisposable
import io.reactivex.rxjava3.kotlin.plusAssign
import java.text.DecimalFormat
import javax.inject.Inject
import javax.inject.Provider
import kotlin.math.abs

class WizardDialog : DaggerDialogFragment() {

    @Inject lateinit var aapsLogger: AAPSLogger
    @Inject lateinit var aapsSchedulers: AapsSchedulers
    @Inject lateinit var constraintChecker: ConstraintsChecker
    @Inject lateinit var ctx: Context
    @Inject lateinit var preferences: Preferences
    @Inject lateinit var rxBus: RxBus
    @Inject lateinit var fabricPrivacy: FabricPrivacy
    @Inject lateinit var rh: ResourceHelper
    @Inject lateinit var profileFunction: ProfileFunction
    @Inject lateinit var profileUtil: ProfileUtil
    @Inject lateinit var activePlugin: ActivePlugin
    @Inject lateinit var iobCobCalculator: IobCobCalculator
    @Inject lateinit var persistenceLayer: PersistenceLayer
    @Inject lateinit var dateUtil: DateUtil
    @Inject lateinit var protectionCheck: ProtectionCheck
    @Inject lateinit var decimalFormatter: DecimalFormatter
    @Inject lateinit var bolusWizardProvider: Provider<BolusWizard>
    @Inject lateinit var lastBgData: LastBgData

    private val handler = Handler(HandlerThread(this::class.simpleName + "Handler").also { it.start() }.looper)

    private var queryingProtection = false
    private var wizard: BolusWizard? = null
    private var calculatedPercentage = 100
    private var calculatedCorrection = 0.0
    private var usePercentage = false
    private var carbsPassedIntoWizard = 0.0
    private var notesPassedIntoWizard = ""
    private var okClicked: Boolean = false
    private var disposable: CompositeDisposable = CompositeDisposable()
    private var bolusStep = 0.0
    private var isSplitMode = false
    private var singleSpeedMode = 1
    private var singleManualEdited = false
    private var singleUltraUnits = 0.0
    private var splitCount = 2
    private var splitManualUnitsEdited = false
    private var splitUnits1 = 0.0
    private var splitUnits2 = 0.0
    private var splitUnits3 = 0.0
    private var split1IsUltra = true
    private var split2IsUltra = false
    private var split3IsUltra = false
    private var split2DelayMinutes = 60
    private var split3DelayMinutes = 120
    private data class SplitStep(val stepNumber: Int, val delayMinutes: Int, val insulinType: String, val units: Double)
    private var scheduledSplitSteps: List<SplitStep> = emptyList()
    private var _binding: DialogWizardBinding? = null

    private val binding get() = _binding!!

    private val textWatcher = object : TextWatcher {
        override fun afterTextChanged(s: Editable) {}
        override fun beforeTextChanged(s: CharSequence, start: Int, count: Int, after: Int) {}
        override fun onTextChanged(s: CharSequence, start: Int, before: Int, count: Int) {
            calculateInsulin()
        }
    }

    private val timeTextWatcher = object : TextWatcher {
        override fun afterTextChanged(s: Editable) {
            _binding?.let { binding ->
                binding.alarm.isChecked = binding.carbTimeInput.value > 0
            }
        }

        override fun beforeTextChanged(s: CharSequence, start: Int, count: Int, after: Int) {}
        override fun onTextChanged(s: CharSequence, start: Int, before: Int, count: Int) {
            calculateInsulin()
        }
    }

    override fun onStart() {
        super.onStart()
        dialog?.window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        aapsLogger.debug(LTag.APS, "Dialog opened: ${this.javaClass.simpleName}")
    }

    override fun onSaveInstanceState(savedInstanceState: Bundle) {
        super.onSaveInstanceState(savedInstanceState)
        savedInstanceState.putDouble("bg_input", binding.bgInput.value)
        savedInstanceState.putDouble("carbs_input", binding.carbsInput.value)
        savedInstanceState.putDouble("correction_input", binding.correctionInput.value)
        savedInstanceState.putDouble("carb_time_input", binding.carbTimeInput.value)
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        this.arguments?.let { bundle ->
            carbsPassedIntoWizard = bundle.getDouble("carbs_input")
            notesPassedIntoWizard = bundle.getString("notes_input") ?: ""
        }

        dialog?.window?.requestFeature(Window.FEATURE_NO_TITLE)
        dialog?.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN)
        isCancelable = true
        dialog?.setCanceledOnTouchOutside(false)

        _binding = DialogWizardBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        loadCheckedStates()
        processCobCheckBox()
        val useSuperBolus = preferences.get(BooleanKey.OverviewUseSuperBolus)
        binding.sbCheckbox.visibility = useSuperBolus.toVisibility()
        binding.superBolusRow.visibility = useSuperBolus.toVisibility()
        binding.notesLayout.root.visibility = preferences.get(BooleanKey.OverviewShowNotesInDialogs).toVisibility()

        val maxCarbs = constraintChecker.getMaxCarbsAllowed().value()
        val maxCorrection = constraintChecker.getMaxBolusAllowed().value()
        bolusStep = activePlugin.activePump.pumpDescription.bolusStep

        val units = profileFunction.getUnits()
        val initialBgVal = try {
            val bgFromState = savedInstanceState?.getDouble("bg_input") ?: 0.0
            if (bgFromState > 0.0) bgFromState
            else (iobCobCalculator.ads.actualBg() ?: lastBgData.lastBg())?.valueToUnits(units) ?: 0.0
        } catch (_: Exception) { 0.0 }

        if (units == GlucoseUnit.MGDL) {
            binding.bgInput.setParams(
                initialBgVal, 0.0, 500.0, 1.0, DecimalFormat("0"), false, binding.okcancel.ok, timeTextWatcher
            )
        } else {
            binding.bgInput.setParams(
                initialBgVal, 0.0, 30.0, 0.1, DecimalFormat("0.0"), false, binding.okcancel.ok, textWatcher
            )
        }
        binding.carbsInput.setParams(
            savedInstanceState?.getDouble("carbs_input")
                ?: 0.0, 0.0, maxCarbs.toDouble(), 1.0, DecimalFormat("0"), false, binding.okcancel.ok, textWatcher
        )

        var percentage = preferences.get(IntKey.OverviewBolusPercentage)
        val time = preferences.get(IntKey.OverviewResetBolusPercentageTime).toLong()
        persistenceLayer.getLastGlucoseValue().let {
            if (it != null) {
                if (it.timestamp < dateUtil.now() - T.mins(time).msecs())
                    percentage = 100
            } else percentage = 100
        }

        if (usePercentage) {
            calculatedPercentage = percentage
            binding.correctionInput.setParams(calculatedPercentage.toDouble(), 10.0, 200.0, 5.0, DecimalFormat("0"), false, binding.okcancel.ok, textWatcher)
            binding.correctionInput.value = calculatedPercentage.toDouble()
            binding.correctionUnit.text = "%"
        } else {
            binding.correctionInput.setParams(
                savedInstanceState?.getDouble("correction_input")
                    ?: 0.0,
                -maxCorrection,
                maxCorrection,
                bolusStep,
                decimalFormatter.pumpSupportedBolusFormat(activePlugin.activePump.pumpDescription.bolusStep),
                false,
                binding.okcancel.ok,
                textWatcher
            )
            binding.correctionUnit.text = rh.gs(app.aaps.core.ui.R.string.insulin_unit_shortname)
        }
        binding.carbTimeInput.setParams(
            savedInstanceState?.getDouble("carb_time_input")
                ?: 0.0, -60.0, 60.0, 5.0, DecimalFormat("0"), false, binding.okcancel.ok, timeTextWatcher
        )
        handler.post { initDialog() }
        calculatedPercentage = preferences.get(IntKey.OverviewBolusPercentage)
        binding.percentUsed.text = rh.gs(app.aaps.core.ui.R.string.format_percent, calculatedPercentage)
        binding.percentUsed.visibility = (calculatedPercentage != 100 || usePercentage).toVisibility()

        binding.okcancel.ok.setOnClickListener {
            if (okClicked) {
                aapsLogger.debug(LTag.UI, "guarding: ok already clicked")
            } else {
                okClicked = true
                calculateInsulin()
                val targetSplitUnits1 = splitUnits1
                val hasAlarms = isSplitMode && binding.cbRegisterSplitAlarm.isChecked && scheduledSplitSteps.isNotEmpty()
                if (hasAlarms) {
                    setSplitBolusAlarms(scheduledSplitSteps)
                }
                if (isSplitMode) {
                    val currentWizard = wizard
                    if (currentWizard != null) {
                        val diff = targetSplitUnits1 - currentWizard.calculatedTotalInsulin
                        if (abs(diff) >= 0.01) {
                            binding.correctionPercent.isChecked = false
                            val currentCorr = SafeParse.stringToDouble(binding.correctionInput.text)
                            binding.correctionInput.value = Round.roundTo(currentCorr + diff, bolusStep)
                            calculateInsulin()
                        }
                    }
                }
                val finishOk = {
                    context?.let { context ->
                        wizard?.confirmAndExecute(context)
                    }
                    aapsLogger.debug(LTag.APS, "Dialog ok pressed: ${this.javaClass.simpleName}")
                    dismiss()
                }
                if (hasAlarms && scheduledSplitSteps.size >= 2) {
                    Handler(android.os.Looper.getMainLooper()).postDelayed({ finishOk() }, 1500L)
                } else {
                    finishOk()
                }
            }
        }

        binding.bgCheckboxIcon.setOnClickListener { binding.bgCheckbox.isChecked = !binding.bgCheckbox.isChecked }
        binding.ttCheckboxIcon.setOnClickListener { binding.ttCheckbox.isChecked = !binding.ttCheckbox.isChecked }
        binding.trendCheckboxIcon.setOnClickListener { binding.bgTrendCheckbox.isChecked = !binding.bgTrendCheckbox.isChecked }
        binding.cobCheckboxIcon.setOnClickListener { binding.cobCheckbox.isChecked = !binding.cobCheckbox.isChecked; processCobCheckBox(); }
        binding.iobCheckboxIcon.setOnClickListener { binding.iobCheckbox.isChecked = !binding.iobCheckbox.isChecked; processIobCheckBox(); }

        binding.okcancel.cancel.setOnClickListener {
            aapsLogger.debug(LTag.APS, "Dialog canceled: ${this.javaClass.simpleName}")
            dismiss()
        }

        binding.bgCheckbox.setOnCheckedChangeListener(::onCheckedChanged)
        binding.ttCheckbox.setOnCheckedChangeListener(::onCheckedChanged)
        binding.cobCheckbox.setOnCheckedChangeListener(::onCheckedChanged)
        binding.iobCheckbox.setOnCheckedChangeListener(::onCheckedChanged)
        binding.bgTrendCheckbox.setOnCheckedChangeListener(::onCheckedChanged)
        binding.sbCheckbox.setOnCheckedChangeListener(::onCheckedChanged)

        val showCalc = preferences.get(BooleanKey.WizardCalculationVisible)
        binding.delimiter.visibility = showCalc.toVisibility()
        binding.result.visibility = showCalc.toVisibility()
        binding.calculationCheckbox.isChecked = showCalc
        binding.calculationCheckbox.setOnCheckedChangeListener { _, isChecked ->
            run {
                preferences.put(BooleanKey.WizardCalculationVisible, isChecked)
                binding.delimiter.visibility = isChecked.toVisibility()
                binding.result.visibility = isChecked.toVisibility()
                processEnabledIcons()
            }
        }

        processEnabledIcons()

        binding.correctionPercent.setOnCheckedChangeListener { _, isChecked ->
            run {
                preferences.put(BooleanKey.WizardCorrectionPercent, isChecked)
                binding.correctionUnit.text = if (isChecked) "%" else rh.gs(app.aaps.core.ui.R.string.insulin_unit_shortname)
                usePercentage = binding.correctionPercent.isChecked
                if (usePercentage) {
                    binding.correctionInput.setParams(calculatedPercentage.toDouble(), 10.0, 200.0, 5.0, DecimalFormat("0"), false, binding.okcancel.ok, textWatcher)
                    binding.correctionInput.customContentDescription = rh.gs(R.string.a11_correction_percentage)
                } else {
                    binding.correctionInput.setParams(
                        savedInstanceState?.getDouble("correction_input")
                            ?: 0.0, -maxCorrection, maxCorrection, bolusStep, decimalFormatter.pumpSupportedBolusFormat(activePlugin.activePump.pumpDescription.bolusStep), false, binding.okcancel.ok,
                        textWatcher
                    )
                    binding.correctionInput.customContentDescription = rh.gs(R.string.a11_correction_units)
                }
                binding.correctionInput.updateA11yDescription()
                binding.correctionInput.value = if (usePercentage) calculatedPercentage.toDouble() else Round.roundTo(calculatedCorrection, bolusStep)
            }
        }

        binding.btnMdiHelp.setOnClickListener {
            showMdiHelpDialog()
        }
        binding.modeSingleBtn.setOnClickListener {
            isSplitMode = false
            calculateInsulin()
        }
        binding.modeSplitBtn.setOnClickListener {
            isSplitMode = true
            calculateInsulin()
        }
        val penStep = 0.5
        fun getTotalPenRounded(): Double = Round.roundTo(wizard?.calculatedTotalInsulin ?: 0.0, penStep)

        binding.speedFastBtn.setOnClickListener {
            singleSpeedMode = 0
            singleManualEdited = false
            calculateInsulin()
        }
        binding.speedNormalBtn.setOnClickListener {
            singleSpeedMode = 1
            singleManualEdited = false
            calculateInsulin()
        }
        binding.speedSlowBtn.setOnClickListener {
            singleSpeedMode = 2
            singleManualEdited = false
            calculateInsulin()
        }
        binding.btnSingleRatioMinus.setOnClickListener {
            singleManualEdited = true
            singleUltraUnits = Round.roundTo((singleUltraUnits - penStep).coerceAtLeast(0.0), penStep)
            calculateInsulin()
        }
        binding.btnSingleRatioPlus.setOnClickListener {
            val total = getTotalPenRounded()
            singleManualEdited = true
            singleUltraUnits = Round.roundTo((singleUltraUnits + penStep).coerceAtMost(total), penStep)
            calculateInsulin()
        }
        val openSingleDirectInput = View.OnClickListener {
            val total = getTotalPenRounded()
            showNumberInputDialog("超々速効の単位数 (合計 ${decimalFormatter.to1Decimal(total)}U)", singleUltraUnits, true) { v ->
                singleManualEdited = true
                singleUltraUnits = Round.roundTo(v.coerceIn(0.0, total), penStep)
                calculateInsulin()
            }
        }
        binding.singleRatioLabel.setOnClickListener(openSingleDirectInput)
        binding.singleResultText.setOnClickListener(openSingleDirectInput)

        binding.btnSplitTimesToggle.setOnClickListener {
            splitCount = if (splitCount == 2) 3 else 2
            splitManualUnitsEdited = false
            calculateInsulin()
        }

        // 列見出しタップ：インスリン種類（超々／超速）の切替
        binding.colHeader1.setOnClickListener {
            split1IsUltra = !split1IsUltra
            calculateInsulin()
        }
        binding.colHeader2.setOnClickListener {
            split2IsUltra = !split2IsUltra
            calculateInsulin()
        }
        binding.colHeader3.setOnClickListener {
            if (splitCount == 3) {
                split3IsUltra = !split3IsUltra
                calculateInsulin()
            }
        }

        // 列見出し長押し：時間（分）の直接入力ダイアログ
        binding.colHeader2.setOnLongClickListener {
            showNumberInputDialog("2回目の遅延時間（分後）", split2DelayMinutes.toDouble(), false) { v ->
                split2DelayMinutes = v.toInt().coerceIn(5, 360)
                calculateInsulin()
            }
            true
        }
        binding.colHeader3.setOnLongClickListener {
            if (splitCount == 3) {
                showNumberInputDialog("3回目の遅延時間（分後）", split3DelayMinutes.toDouble(), false) { v ->
                    split3DelayMinutes = v.toInt().coerceIn(5, 480)
                    calculateInsulin()
                }
            }
            true
        }

        fun applySplitU1(newVal: Double) {
            val total = getTotalPenRounded()
            splitManualUnitsEdited = true
            val maxU1 = if (splitCount == 2) total else (total - splitUnits2).coerceAtLeast(0.0)
            splitUnits1 = Round.roundTo(newVal.coerceIn(0.0, maxU1), penStep)
            if (splitCount == 2) {
                splitUnits2 = Round.roundTo((total - splitUnits1).coerceAtLeast(0.0), penStep)
            } else {
                splitUnits3 = Round.roundTo((total - splitUnits1 - splitUnits2).coerceAtLeast(0.0), penStep)
            }
            calculateInsulin()
        }
        fun applySplitU2(newVal: Double) {
            val total = getTotalPenRounded()
            splitManualUnitsEdited = true
            val maxU2 = if (splitCount == 2) total else (total - splitUnits1).coerceAtLeast(0.0)
            splitUnits2 = Round.roundTo(newVal.coerceIn(0.0, maxU2), penStep)
            if (splitCount == 2) {
                splitUnits1 = Round.roundTo((total - splitUnits2).coerceAtLeast(0.0), penStep)
            } else {
                splitUnits3 = Round.roundTo((total - splitUnits1 - splitUnits2).coerceAtLeast(0.0), penStep)
            }
            calculateInsulin()
        }
        fun applySplitU3(newVal: Double) {
            if (splitCount != 3) return
            val total = getTotalPenRounded()
            splitManualUnitsEdited = true
            val maxU3 = (total - splitUnits1).coerceAtLeast(0.0)
            splitUnits3 = Round.roundTo(newVal.coerceIn(0.0, maxU3), penStep)
            splitUnits2 = Round.roundTo((total - splitUnits1 - splitUnits3).coerceAtLeast(0.0), penStep)
            calculateInsulin()
        }

        // 表内の単位数セルタップ：直接数値入力ダイアログ
        val editU1Listener = View.OnClickListener {
            showNumberInputDialog("1回目の単位数（0.5U刻み）", splitUnits1, true) { v -> applySplitU1(v) }
        }
        val editU2Listener = View.OnClickListener {
            showNumberInputDialog("2回目の単位数（0.5U刻み）", splitUnits2, true) { v -> applySplitU2(v) }
        }
        val editU3Listener = View.OnClickListener {
            if (splitCount == 3) {
                showNumberInputDialog("3回目の単位数（0.5U刻み）", splitUnits3, true) { v -> applySplitU3(v) }
            }
        }
        binding.cellUltra1.setOnClickListener(editU1Listener)
        binding.cellRapid1.setOnClickListener(editU1Listener)
        binding.cellUltra2.setOnClickListener(editU2Listener)
        binding.cellRapid2.setOnClickListener(editU2Listener)
        binding.cellUltra3.setOnClickListener(editU3Listener)
        binding.cellRapid3.setOnClickListener(editU3Listener)

        binding.btnU1Minus.setOnClickListener { applySplitU1(splitUnits1 - penStep) }
        binding.btnU1Plus.setOnClickListener { applySplitU1(splitUnits1 + penStep) }
        binding.btnU2Minus.setOnClickListener { applySplitU2(splitUnits2 - penStep) }
        binding.btnU2Plus.setOnClickListener { applySplitU2(splitUnits2 + penStep) }
        binding.btnU3Minus.setOnClickListener { applySplitU3(splitUnits3 - penStep) }
        binding.btnU3Plus.setOnClickListener { applySplitU3(splitUnits3 + penStep) }

        binding.btnT2Minus.setOnClickListener {
            split2DelayMinutes = (split2DelayMinutes - 15).coerceIn(15, 240)
            calculateInsulin()
        }
        binding.btnT2Plus.setOnClickListener {
            split2DelayMinutes = (split2DelayMinutes + 15).coerceIn(15, 240)
            calculateInsulin()
        }
        binding.btnT3Minus.setOnClickListener {
            split3DelayMinutes = (split3DelayMinutes - 15).coerceIn(15, 300)
            calculateInsulin()
        }
        binding.btnT3Plus.setOnClickListener {
            split3DelayMinutes = (split3DelayMinutes + 15).coerceIn(15, 300)
            calculateInsulin()
        }

        binding.profileList.onItemClickListener = AdapterView.OnItemClickListener { _, _, _, _ -> calculateInsulin() }

        disposable += rxBus
            .toObservable(EventAutosensCalculationFinished::class.java)
            .observeOn(aapsSchedulers.main)
            .subscribe({ calculateInsulin() }, fabricPrivacy::logException)

        fun applyMdiTextSize(v: View) {
            if (v is android.widget.TextView) v.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 16f)
            if (v is ViewGroup) for (i in 0 until v.childCount) applyMdiTextSize(v.getChildAt(i))
        }
        applyMdiTextSize(binding.mdiHybridPanel)


        setA11yLabels()
    }

    private fun setA11yLabels() {
        binding.bgInputLabel.labelFor = binding.bgInput.editTextId
        binding.carbsInputLabel.labelFor = binding.carbsInput.editTextId
        binding.correctionInputLabel.labelFor = binding.correctionInput.editTextId
        binding.carbTimeInputLabel.labelFor = binding.carbTimeInput.editTextId
    }

    override fun onPause() {
        super.onPause()
        handler.removeCallbacksAndMessages(null)
    }

    override fun onDestroy() {
        super.onDestroy()
        disposable.clear()
        handler.removeCallbacksAndMessages(null)
        handler.looper.quitSafely()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    private fun onCheckedChanged(buttonView: CompoundButton, @Suppress("unused") state: Boolean) {
        saveCheckedStates()
        binding.ttCheckbox.isEnabled = binding.bgCheckbox.isChecked && persistenceLayer.getTemporaryTargetActiveAt(dateUtil.now()) != null
        binding.ttCheckboxIcon.visibility = binding.ttCheckbox.isEnabled.toVisibility()
        if (buttonView.id == binding.cobCheckbox.id)
            processCobCheckBox()
        if (buttonView.id == binding.iobCheckbox.id)
            processIobCheckBox()
        processEnabledIcons()
        calculateInsulin()
    }

    private fun processCobCheckBox() {
        if (binding.cobCheckbox.isChecked) {
            binding.iobCheckbox.isChecked = true
        }
    }

    private fun processIobCheckBox() {
        if (!binding.iobCheckbox.isChecked) {
            binding.cobCheckbox.isChecked = false
        }
    }

    private fun processEnabledIcons() {
        binding.bgCheckboxIcon.isChecked = binding.bgCheckbox.isChecked
        binding.ttCheckboxIcon.isChecked = binding.ttCheckbox.isChecked
        binding.trendCheckboxIcon.isChecked = binding.bgTrendCheckbox.isChecked
        binding.iobCheckboxIcon.isChecked = binding.iobCheckbox.isChecked
        binding.cobCheckboxIcon.isChecked = binding.cobCheckbox.isChecked

        binding.bgCheckboxIcon.alpha = if (binding.bgCheckbox.isChecked) 1.0f else 0.2f
        binding.ttCheckboxIcon.alpha = if (binding.ttCheckbox.isChecked) 1.0f else 0.2f
        binding.trendCheckboxIcon.alpha = if (binding.bgTrendCheckbox.isChecked) 1.0f else 0.2f
        binding.iobCheckboxIcon.alpha = if (binding.iobCheckbox.isChecked) 1.0f else 0.2f
        binding.cobCheckboxIcon.alpha = if (binding.cobCheckbox.isChecked) 1.0f else 0.2f

        binding.bgCheckboxIcon.visibility = binding.calculationCheckbox.isChecked.not().toVisibility()
        binding.ttCheckboxIcon.visibility = (binding.calculationCheckbox.isChecked.not() && binding.ttCheckbox.isEnabled).toVisibility()
        binding.trendCheckboxIcon.visibility = binding.calculationCheckbox.isChecked.not().toVisibility()
        binding.iobCheckboxIcon.visibility = binding.calculationCheckbox.isChecked.not().toVisibility()
        binding.cobCheckboxIcon.visibility = binding.calculationCheckbox.isChecked.not().toVisibility()
        binding.checkboxRow.visibility = binding.calculationCheckbox.isChecked.not().toVisibility()
    }

    private fun saveCheckedStates() {
        preferences.put(BooleanKey.WizardIncludeCob, binding.cobCheckbox.isChecked)
        preferences.put(BooleanKey.WizardIncludeTrend, binding.bgTrendCheckbox.isChecked)
        preferences.put(BooleanKey.WizardCorrectionPercent, binding.correctionPercent.isChecked)
    }

    private fun loadCheckedStates() {
        binding.bgTrendCheckbox.isChecked = preferences.get(BooleanKey.WizardIncludeTrend)
        binding.cobCheckbox.isChecked = preferences.get(BooleanKey.WizardIncludeCob)
        usePercentage = preferences.get(BooleanKey.WizardCorrectionPercent)
        binding.correctionPercent.isChecked = usePercentage
    }

    private fun valueToUnitsToString(value: Double, units: String): String =
        if (units == GlucoseUnit.MGDL.asText) decimalFormatter.to0Decimal(value)
        else decimalFormatter.to1Decimal(value * Constants.MGDL_TO_MMOLL)

    private fun initDialog() {
        val profile = profileFunction.getProfile()
        val profileStore = activePlugin.activeProfileSource.profile
        val tempTarget = persistenceLayer.getTemporaryTargetActiveAt(dateUtil.now())

        if (profile == null || profileStore == null) {
            ToastUtils.errorToast(ctx, app.aaps.core.ui.R.string.noprofile)
            dismiss()
            return
        }

        val bolusIob = iobCobCalculator.calculateIobFromBolus().round()
        val basalIob = iobCobCalculator.calculateIobFromTempBasalsIncludingConvertedExtended().round()

        runOnUiThread {
            _binding ?: return@runOnUiThread
            if (carbsPassedIntoWizard != 0.0) {
                binding.carbsInput.value = carbsPassedIntoWizard
            }
            if (notesPassedIntoWizard.isNotBlank()) {
                binding.notesLayout.notes.setText(notesPassedIntoWizard)
            }

            val profileList: ArrayList<CharSequence> = profileStore.getProfileList()
            profileList.add(0, rh.gs(app.aaps.core.ui.R.string.active))
            context?.let { context ->
                binding.profileList.setAdapter(ArrayAdapter(context, app.aaps.core.ui.R.layout.spinner_centered, profileList))
                binding.profileList.setText(profileList[0], false)
            }

            val units = profileFunction.getUnits()
            binding.bgUnits.text = units.asText
            binding.bgInput.step = if (units == GlucoseUnit.MGDL) 1.0 else 0.1

            val currentBgVal = (iobCobCalculator.ads.actualBg() ?: lastBgData.lastBg())?.valueToUnits(units) ?: 0.0
            if (currentBgVal > 0.0) {
                binding.bgInput.value = currentBgVal
            }

            binding.ttCheckbox.isEnabled = tempTarget != null
            binding.ttCheckboxIcon.visibility = binding.ttCheckbox.isEnabled.toVisibility()
            binding.iobInsulin.text = rh.gs(app.aaps.core.ui.R.string.format_insulin_units, -bolusIob.iob - basalIob.basaliob)

            calculateInsulin()
        }
    }

    @SuppressLint("SetTextI18n")
    private fun calculateInsulin() {
        val profileStore = activePlugin.activeProfileSource.profile ?: return
        var profileName = binding.profileList.text.toString()
        val specificProfile: Profile?
        if (profileName == rh.gs(app.aaps.core.ui.R.string.active)) {
            specificProfile = profileFunction.getProfile()
            profileName = profileFunction.getProfileName()
        } else
            specificProfile = profileStore.getSpecificProfile(profileName)?.let { ProfileSealed.Pure(it, activePlugin) }

        if (specificProfile == null) return

        val usePercentage = binding.correctionPercent.isChecked
        var bg = SafeParse.stringToDouble(binding.bgInput.text)
        val carbs = SafeParse.stringToInt(binding.carbsInput.text)
        val correction = if (!usePercentage) {
            if (Round.roundTo(calculatedCorrection, bolusStep) == SafeParse.stringToDouble(binding.correctionInput.text))
                calculatedCorrection
            else
                SafeParse.stringToDouble(binding.correctionInput.text)
        } else
            0.0
        val percentageCorrection = if (usePercentage) {
            if (calculatedPercentage == SafeParse.stringToInt(binding.correctionInput.text))
                calculatedPercentage
            else
                SafeParse.stringToInt(binding.correctionInput.text)
        } else
            preferences.get(IntKey.OverviewBolusPercentage).toDouble()
        val carbsAfterConstraint = constraintChecker.applyCarbsConstraints(ConstraintObject(carbs, aapsLogger)).value()
        if (abs(carbs - carbsAfterConstraint) > 0.01) {
            binding.carbsInput.value = 0.0
            ToastUtils.warnToast(ctx, R.string.carbs_constraint_applied)
            return
        }

        bg = if (binding.bgCheckbox.isChecked) bg else 0.0
        val tempTarget = persistenceLayer.getTemporaryTargetActiveAt(dateUtil.now())

        var cob = 0.0
        if (binding.cobCheckbox.isChecked) {
            val cobInfo = iobCobCalculator.getCobInfo("Wizard COB")
            cobInfo.displayCob?.let { cob = it }
        }

        val carbTime = SafeParse.stringToInt(binding.carbTimeInput.text)

        wizard = bolusWizardProvider.get().doCalc(
            specificProfile, profileName, tempTarget, carbsAfterConstraint, cob, bg, correction, preferences.get(IntKey.OverviewBolusPercentage),
            binding.bgCheckbox.isChecked,
            binding.cobCheckbox.isChecked,
            binding.iobCheckbox.isChecked,
            binding.iobCheckbox.isChecked,
            binding.sbCheckbox.isChecked,
            binding.ttCheckbox.isChecked,
            binding.bgTrendCheckbox.isChecked,
            binding.alarm.isChecked,
            binding.notesLayout.notes.text.toString(),
            carbTime,
            usePercentage = usePercentage,
            totalPercentage = percentageCorrection.toDouble()
        )

        wizard?.let { wizard ->
            binding.bg.text = rh.gs(R.string.format_bg_isf, valueToUnitsToString(profileUtil.convertToMgdl(bg, profileFunction.getUnits()), profileFunction.getUnits().asText), wizard.sens)
            binding.bgInsulin.text = rh.gs(app.aaps.core.ui.R.string.format_insulin_units, wizard.insulinFromBG)

            binding.carbs.text = rh.gs(R.string.format_carbs_ic, carbs.toDouble(), wizard.ic)
            binding.carbsInsulin.text = rh.gs(app.aaps.core.ui.R.string.format_insulin_units, wizard.insulinFromCarbs)

            binding.iobInsulin.text = rh.gs(app.aaps.core.ui.R.string.format_insulin_units, -wizard.insulinFromBolusIOB - wizard.insulinFromBasalIOB)

            binding.correctionInsulin.text = rh.gs(app.aaps.core.ui.R.string.format_insulin_units, wizard.insulinFromCorrection)

            binding.sb.text = if (binding.sbCheckbox.isChecked) rh.gs(R.string.two_hours) else ""
            binding.sbInsulin.text = rh.gs(app.aaps.core.ui.R.string.format_insulin_units, wizard.insulinFromSuperBolus)

            if (binding.bgTrendCheckbox.isChecked && wizard.glucoseStatus != null) {
                binding.bgTrend.text = ((if (wizard.trend > 0) "+" else "")
                    + profileUtil.fromMgdlToStringInUnits(wizard.trend * 3)
                    + " " + profileFunction.getUnits())
            } else {
                binding.bgTrend.text = ""
            }
            binding.bgTrendInsulin.text = rh.gs(app.aaps.core.ui.R.string.format_insulin_units, wizard.insulinFromTrend)

            if (binding.cobCheckbox.isChecked) {
                binding.cob.text = rh.gs(R.string.format_cob_ic, cob, wizard.ic)
                binding.cobInsulin.text = rh.gs(app.aaps.core.ui.R.string.format_insulin_units, wizard.insulinFromCOB)
            } else {
                binding.cob.text = ""
                binding.cobInsulin.text = ""
            }

            if (wizard.calculatedTotalInsulin > 0.0 || carbsAfterConstraint > 0.0) {
                val insulinText =
                    if (wizard.calculatedTotalInsulin > 0.0) rh.gs(app.aaps.core.ui.R.string.format_insulin_units, wizard.calculatedTotalInsulin)
                        .formatColor(context, rh, app.aaps.core.ui.R.attr.bolusColor) else ""
                val carbsText = if (carbsAfterConstraint > 0.0) rh.gs(app.aaps.core.objects.R.string.format_carbs, carbsAfterConstraint).formatColor(
                    context, rh, app.aaps.core.ui.R.attr
                        .carbsColor
                ) else ""
                binding.total.text = HtmlHelper.fromHtml(rh.gs(R.string.result_insulin_carbs, insulinText, carbsText))
                binding.okcancel.ok.visibility = View.VISIBLE
            } else {
                binding.total.text = HtmlHelper.fromHtml(rh.gs(R.string.missing_carbs, wizard.carbsEquivalent.toInt()).formatColor(context, rh, app.aaps.core.ui.R.attr.carbsColor))
                binding.okcancel.ok.visibility = View.INVISIBLE
            }
            binding.percentUsed.text = rh.gs(app.aaps.core.ui.R.string.format_percent, wizard.percentageCorrection)
            calculatedPercentage = wizard.calculatedPercentage
            calculatedCorrection = wizard.calculatedCorrection

            updateMdiHybridRecommendation(wizard.calculatedTotalInsulin)
        }
    }

    private fun showMdiHelpDialog() {
        val message = """
            【1回打ち（0.5U刻み）】
            ・早い＝超々100% ／ 普通＝半分ずつ ／ 遅い＝超速100%
            ・「超々 -0.5/+0.5」または結果表示をタップして直接数値入力できます。

            【分割打ち（0.5U刻み）】
            ・列見出し（1回目・2回目・3回目）をタップ：超々／超速を切替
            ・列見出し（2回目・3回目）を長押し：分数を直接数値入力（例：20分後）
            ・表の単位数マスをタップ：単位数を直接数値入力（最後の回で自動調整）
            ・【OK】押下時：1回目の単位数のみ注入し、2回目以降のアラームを登録します。
        """.trimIndent()
        androidx.appcompat.app.AlertDialog.Builder(requireContext())
            .setTitle("インスリン配分・分割打ちガイド")
            .setMessage(message)
            .setPositiveButton("閉じる", null)
            .show()
    }

    private fun showNumberInputDialog(title: String, currentValue: Double, allowDecimal: Boolean, onConfirm: (Double) -> Unit) {
        val editText = android.widget.EditText(requireContext()).apply {
            inputType = if (allowDecimal) {
                android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL
            } else {
                android.text.InputType.TYPE_CLASS_NUMBER
            }
            setText(if (allowDecimal) decimalFormatter.to1Decimal(currentValue) else currentValue.toInt().toString())
            selectAll()
            textSize = 20f
            setPadding(40, 30, 40, 30)
        }
        androidx.appcompat.app.AlertDialog.Builder(requireContext())
            .setTitle(title)
            .setView(editText)
            .setPositiveButton("決定") { _, _ ->
                val parsed = SafeParse.stringToDouble(editText.text.toString())
                onConfirm(parsed)
            }
            .setNegativeButton("キャンセル", null)
            .show()
    }

    @SuppressLint("SetTextI18n")
    private fun updateMdiHybridRecommendation(totalInsulin: Double) {
        binding.mdiHybridPanel.visibility = View.VISIBLE

        binding.modeSingleBtn.alpha = if (!isSplitMode) 1.0f else 0.45f
        binding.modeSplitBtn.alpha = if (isSplitMode) 1.0f else 0.45f
        binding.singleModeContainer.visibility = if (!isSplitMode) View.VISIBLE else View.GONE
        binding.splitModeContainer.visibility = if (isSplitMode) View.VISIBLE else View.GONE

        val penStep = 0.5
        val totalPen = Round.roundTo(totalInsulin, penStep)

        if (!isSplitMode) {
            binding.speedFastBtn.alpha = if (singleSpeedMode == 0) 1.0f else 0.45f
            binding.speedNormalBtn.alpha = if (singleSpeedMode == 1) 1.0f else 0.45f
            binding.speedSlowBtn.alpha = if (singleSpeedMode == 2) 1.0f else 0.45f

            binding.singleRatioControls.visibility = if (singleSpeedMode == 1) View.VISIBLE else View.GONE
            binding.singleRatioLabel.text = "タップで数値入力"

            if (totalPen <= 0.0) {
                singleUltraUnits = 0.0
                binding.singleResultText.text = when (singleSpeedMode) {
                    0 -> "目安：超々速効 100%"
                    1 -> "目安：超々速効 ＋ 超速効（半分ずつ）"
                    else -> "目安：超速効 100%"
                }
                scheduledSplitSteps = emptyList()
                return
            }

            when (singleSpeedMode) {
                0 -> {
                    singleUltraUnits = totalPen
                    binding.singleResultText.text = "【1回打ち・早い】超々速効 ${decimalFormatter.to1Decimal(totalPen)}U"
                }
                1 -> {
                    if (!singleManualEdited) {
                        singleUltraUnits = Round.roundTo(totalPen * 0.5, penStep).coerceIn(0.0, totalPen)
                    } else {
                        singleUltraUnits = Round.roundTo(singleUltraUnits.coerceIn(0.0, totalPen), penStep)
                    }
                    val rapidU = Round.roundTo((totalPen - singleUltraUnits).coerceAtLeast(0.0), penStep)
                    binding.singleResultText.text =
                        "【1回打ち・混合】超々 ${decimalFormatter.to1Decimal(singleUltraUnits)}U ＋ 超速 ${decimalFormatter.to1Decimal(rapidU)}U"
                }
                else -> {
                    singleUltraUnits = 0.0
                    binding.singleResultText.text = "【1回打ち・遅い】超速効 ${decimalFormatter.to1Decimal(totalPen)}U"
                }
            }
            scheduledSplitSteps = emptyList()
        } else {
            binding.btnSplitTimesToggle.text = "回数: ${splitCount}回分割"
            binding.colHeader1.text = "1回目(今)"
            binding.colHeader2.text = "2回目(+${split2DelayMinutes}分)"
            binding.colHeader3.text = if (splitCount == 3) "3回目(+${split3DelayMinutes}分)" else "3回目(なし)"

            val is3 = (splitCount == 3)
            binding.colHeader3.alpha = if (is3) 1.0f else 0.35f
            binding.btnU3Minus.isEnabled = is3
            binding.btnU3Plus.isEnabled = is3
            binding.btnU3Minus.alpha = if (is3) 1.0f else 0.35f
            binding.btnU3Plus.alpha = if (is3) 1.0f else 0.35f
            binding.btnT3Minus.isEnabled = is3
            binding.btnT3Plus.isEnabled = is3
            binding.btnT3Minus.alpha = if (is3) 1.0f else 0.35f
            binding.btnT3Plus.alpha = if (is3) 1.0f else 0.35f

            if (!splitManualUnitsEdited) {
                if (totalPen <= 0.0) {
                    splitUnits1 = 0.0
                    splitUnits2 = 0.0
                    splitUnits3 = 0.0
                } else if (splitCount == 2) {
                    splitUnits1 = Round.roundTo(totalPen * 0.5, penStep).coerceIn(0.0, totalPen)
                    splitUnits2 = Round.roundTo((totalPen - splitUnits1).coerceAtLeast(0.0), penStep)
                    splitUnits3 = 0.0
                } else {
                    splitUnits1 = Round.roundTo(totalPen / 3.0, penStep).coerceIn(0.0, totalPen)
                    val rem = Round.roundTo((totalPen - splitUnits1).coerceAtLeast(0.0), penStep)
                    splitUnits2 = Round.roundTo(rem * 0.5, penStep).coerceAtLeast(0.0)
                    splitUnits3 = Round.roundTo((rem - splitUnits2).coerceAtLeast(0.0), penStep)
                }
            }

            val sumUnits = Round.roundTo(splitUnits1 + splitUnits2 + (if (is3) splitUnits3 else 0.0), penStep)
            binding.splitTotalSummary.text = "分割合計: ${decimalFormatter.to1Decimal(sumUnits)}U (目安:${decimalFormatter.to1Decimal(totalPen)}U)"

            val label1 = "${decimalFormatter.to1Decimal(splitUnits1)}U"
            val label2 = "${decimalFormatter.to1Decimal(splitUnits2)}U"
            val label3 = if (is3) "${decimalFormatter.to1Decimal(splitUnits3)}U" else "-"

            binding.cellUltra1.text = if (split1IsUltra) label1 else "-"
            binding.cellRapid1.text = if (!split1IsUltra) label1 else "-"

            binding.cellUltra2.text = if (split2IsUltra) label2 else "-"
            binding.cellRapid2.text = if (!split2IsUltra) label2 else "-"

            if (is3) {
                binding.cellUltra3.text = if (split3IsUltra) label3 else "-"
                binding.cellRapid3.text = if (!split3IsUltra) label3 else "-"
            } else {
                binding.cellUltra3.text = "-"
                binding.cellRapid3.text = "-"
            }

            val futureSteps = mutableListOf<SplitStep>()
            if (splitUnits2 > 0.0) {
                futureSteps.add(SplitStep(2, split2DelayMinutes, if (split2IsUltra) "超々速効" else "超速効", splitUnits2))
            }
            if (is3 && splitUnits3 > 0.0) {
                futureSteps.add(SplitStep(3, split3DelayMinutes, if (split3IsUltra) "超々速効" else "超速効", splitUnits3))
            }
            scheduledSplitSteps = futureSteps
        }
    }

    private fun setSplitBolusAlarms(steps: List<SplitStep>) {
        if (steps.isEmpty()) return
        try {
            val times = mutableListOf<String>()
            val mainHandler = Handler(android.os.Looper.getMainLooper())
            steps.forEachIndexed { index, s ->
                val cal = java.util.Calendar.getInstance()
                cal.add(java.util.Calendar.MINUTE, s.delayMinutes)
                val hour = cal.get(java.util.Calendar.HOUR_OF_DAY)
                val minute = cal.get(java.util.Calendar.MINUTE)
                val label = "【${s.stepNumber}回目】${s.insulinType} ${decimalFormatter.to1Decimal(s.units)}U"
                times.add("${String.format("%02d:%02d", hour, minute)}(${label})")

                val launchAlarm = Runnable {
                    try {
                        val intent = android.content.Intent(android.provider.AlarmClock.ACTION_SET_ALARM).apply {
                            putExtra(android.provider.AlarmClock.EXTRA_HOUR, hour)
                            putExtra(android.provider.AlarmClock.EXTRA_MINUTES, minute)
                            putExtra(android.provider.AlarmClock.EXTRA_MESSAGE, label)
                            putExtra(android.provider.AlarmClock.EXTRA_SKIP_UI, true)
                        }
                        val hostActivity = activity
                        if (hostActivity != null && !hostActivity.isFinishing) {
                            hostActivity.startActivity(intent)
                        } else {
                            intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                            ctx.startActivity(intent)
                        }
                    } catch (e: Exception) {
                        aapsLogger.error(LTag.APS, "Failed to set split alarm step ${s.stepNumber}", e)
                    }
                }
                if (index == 0) {
                    launchAlarm.run()
                } else {
                    mainHandler.postDelayed(launchAlarm, index * 1200L)
                }
            }
            ToastUtils.okToast(ctx, "アラーム設定完了: ${times.joinToString(" / ")}")
        } catch (e: Exception) {
            ToastUtils.errorToast(ctx, "アラーム設定に失敗しました: ${e.message}")
        }
    }

    override fun show(manager: FragmentManager, tag: String?) {
        try {
            manager.beginTransaction().let {
                it.add(this, tag)
                it.commitAllowingStateLoss()
            }
        } catch (e: IllegalStateException) {
            aapsLogger.debug(e.localizedMessage ?: "")
        }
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
