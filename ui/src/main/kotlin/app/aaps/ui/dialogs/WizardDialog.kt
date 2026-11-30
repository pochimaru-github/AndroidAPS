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
    private var isSplitMode = false // false: 1回打ち, true: 分割打ち
    private var singleSpeedMode = 1 // 0: 早い(超々100%), 1: 普通(混合), 2: 遅い(超速100%)
    private var singleUltraRatioPart = 5 // 1〜9（超々速効の割合、超速効は 10 - singleUltraRatioPart）
    private var splitCount = 2 // 2 または 3（最大3回）
    private var splitFirstPercent = 50 // 1回目の割合（10%〜90%）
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
                context?.let { context ->
                    wizard?.confirmAndExecute(context)
                }
                aapsLogger.debug(LTag.APS, "Dialog ok pressed: ${this.javaClass.simpleName}")
            }
            dismiss()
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

        binding.modeSingleBtn.setOnClickListener {
            isSplitMode = false
            calculateInsulin()
        }
        binding.modeSplitBtn.setOnClickListener {
            isSplitMode = true
            calculateInsulin()
        }
        binding.speedFastBtn.setOnClickListener {
            singleSpeedMode = 0
            calculateInsulin()
        }
        binding.speedNormalBtn.setOnClickListener {
            singleSpeedMode = 1
            calculateInsulin()
        }
        binding.speedSlowBtn.setOnClickListener {
            singleSpeedMode = 2
            calculateInsulin()
        }
        binding.btnSingleRatioMinus.setOnClickListener {
            singleUltraRatioPart = (singleUltraRatioPart - 1).coerceIn(1, 9)
            calculateInsulin()
        }
        binding.btnSingleRatioPlus.setOnClickListener {
            singleUltraRatioPart = (singleUltraRatioPart + 1).coerceIn(1, 9)
            calculateInsulin()
        }
        binding.btnSplitTimesToggle.setOnClickListener {
            splitCount = if (splitCount == 2) 3 else 2
            calculateInsulin()
        }
        binding.btnSplitFirstMinus.setOnClickListener {
            splitFirstPercent = (splitFirstPercent - 10).coerceIn(10, 80)
            calculateInsulin()
        }
        binding.btnSplitFirstPlus.setOnClickListener {
            splitFirstPercent = (splitFirstPercent + 10).coerceIn(10, 80)
            calculateInsulin()
        }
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
        binding.btnT2Minus.setOnClickListener {
            split2DelayMinutes = (split2DelayMinutes - 30).coerceIn(30, 240)
            calculateInsulin()
        }
        binding.btnT2Plus.setOnClickListener {
            split2DelayMinutes = (split2DelayMinutes + 30).coerceIn(30, 240)
            calculateInsulin()
        }
        binding.btnT3Minus.setOnClickListener {
            split3DelayMinutes = (split3DelayMinutes - 30).coerceIn(30, 300)
            calculateInsulin()
        }
        binding.btnT3Plus.setOnClickListener {
            split3DelayMinutes = (split3DelayMinutes + 30).coerceIn(30, 300)
            calculateInsulin()
        }
        binding.btnSetSplitAlarm.setOnClickListener {
            setSplitBolusAlarms(scheduledSplitSteps)
        }

        binding.profileList.onItemClickListener = AdapterView.OnItemClickListener { _, _, _, _ -> calculateInsulin() }

        disposable += rxBus
            .toObservable(EventAutosensCalculationFinished::class.java)
            .observeOn(aapsSchedulers.main)
            .subscribe({ calculateInsulin() }, fabricPrivacy::logException)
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

    @SuppressLint("SetTextI18n")
    private fun updateMdiHybridRecommendation(totalInsulin: Double) {
        binding.mdiHybridPanel.visibility = View.VISIBLE

        // 大分類ボタンの強調とコンテナ切替
        binding.modeSingleBtn.alpha = if (!isSplitMode) 1.0f else 0.45f
        binding.modeSplitBtn.alpha = if (isSplitMode) 1.0f else 0.45f
        binding.singleModeContainer.visibility = if (!isSplitMode) View.VISIBLE else View.GONE
        binding.splitModeContainer.visibility = if (isSplitMode) View.VISIBLE else View.GONE

        val step = if (bolusStep > 0.0) bolusStep else 0.5

        if (!isSplitMode) {
            // === 1回打ちモード ===
            binding.speedFastBtn.alpha = if (singleSpeedMode == 0) 1.0f else 0.45f
            binding.speedNormalBtn.alpha = if (singleSpeedMode == 1) 1.0f else 0.45f
            binding.speedSlowBtn.alpha = if (singleSpeedMode == 2) 1.0f else 0.45f

            binding.singleRatioControls.visibility = if (singleSpeedMode == 1) View.VISIBLE else View.GONE
            val rapidRatioPart = 10 - singleUltraRatioPart
            binding.singleRatioLabel.text = "超々 $singleUltraRatioPart : $rapidRatioPart 超速"

            if (totalInsulin <= 0.0) {
                binding.singleResultText.text = when (singleSpeedMode) {
                    0 -> "目安：超々速効 100%"
                    1 -> "目安：超々速効 ${singleUltraRatioPart}0% ＋ 超速効 ${rapidRatioPart}0%"
                    else -> "目安：超速効 100%"
                }
                return
            }

            when (singleSpeedMode) {
                0 -> {
                    binding.singleResultText.text = "【1回打ち・早い】超々速効 ${decimalFormatter.to1Decimal(totalInsulin)}U"
                }
                1 -> {
                    val ultraU = Round.roundTo(totalInsulin * (singleUltraRatioPart / 10.0), step).coerceIn(0.0, totalInsulin)
                    val rapidU = Round.roundTo(totalInsulin - ultraU, step).coerceAtLeast(0.0)
                    binding.singleResultText.text =
                        "【1回打ち・普通($singleUltraRatioPart:$rapidRatioPart)】超々速効 ${decimalFormatter.to1Decimal(ultraU)}U ＋ 超速効 ${decimalFormatter.to1Decimal(rapidU)}U"
                }
                else -> {
                    binding.singleResultText.text = "【1回打ち・遅い】超速効 ${decimalFormatter.to1Decimal(totalInsulin)}U"
                }
            }
            scheduledSplitSteps = emptyList()
        } else {
            // === 分割打ちモード（マトリクス表 ＋ 個別時間） ===
            binding.btnSplitTimesToggle.text = "回数: ${splitCount}回分割"
            binding.colHeader1.text = "1回目(今)"
            binding.colHeader2.text = "2回目(+${split2DelayMinutes}分)"
            binding.colHeader3.text = if (splitCount == 3) "3回目(+${split3DelayMinutes}分)" else "3回目(なし)"
            binding.colHeader3.alpha = if (splitCount == 3) 1.0f else 0.35f
            binding.btnT3Minus.isEnabled = (splitCount == 3)
            binding.btnT3Plus.isEnabled = (splitCount == 3)
            binding.btnT3Minus.alpha = if (splitCount == 3) 1.0f else 0.35f
            binding.btnT3Plus.alpha = if (splitCount == 3) 1.0f else 0.35f

            val u1: Double
            val u2: Double
            val u3: Double

            if (totalInsulin <= 0.0) {
                u1 = 0.0
                u2 = 0.0
                u3 = 0.0
            } else if (splitCount == 2) {
                u1 = Round.roundTo(totalInsulin * (splitFirstPercent / 100.0), step).coerceIn(0.0, totalInsulin)
                u2 = Round.roundTo(totalInsulin - u1, step).coerceAtLeast(0.0)
                u3 = 0.0
            } else {
                u1 = Round.roundTo(totalInsulin * (splitFirstPercent / 100.0), step).coerceIn(0.0, totalInsulin)
                val rem = (totalInsulin - u1).coerceAtLeast(0.0)
                u2 = Round.roundTo(rem * 0.50, step).coerceAtLeast(0.0)
                u3 = Round.roundTo(rem - u2, step).coerceAtLeast(0.0)
            }

            val label1 = if (totalInsulin > 0.0) "${decimalFormatter.to1Decimal(u1)}U" else "${splitFirstPercent}%"
            val label2 = if (totalInsulin > 0.0) "${decimalFormatter.to1Decimal(u2)}U" else "${if (splitCount == 2) 100 - splitFirstPercent else (100 - splitFirstPercent) / 2}%"
            val label3 = if (splitCount == 3) {
                if (totalInsulin > 0.0) "${decimalFormatter.to1Decimal(u3)}U" else "${100 - splitFirstPercent - (100 - splitFirstPercent) / 2}%"
            } else {
                "-"
            }

            // マトリクス表への配置（超々速効行 / 超速効行）
            binding.cellUltra1.text = if (split1IsUltra) label1 else "-"
            binding.cellRapid1.text = if (!split1IsUltra) label1 else "-"

            binding.cellUltra2.text = if (split2IsUltra) label2 else "-"
            binding.cellRapid2.text = if (!split2IsUltra) label2 else "-"

            if (splitCount == 3) {
                binding.cellUltra3.text = if (split3IsUltra) label3 else "-"
                binding.cellRapid3.text = if (!split3IsUltra) label3 else "-"
            } else {
                binding.cellUltra3.text = "-"
                binding.cellRapid3.text = "-"
            }

            val futureSteps = mutableListOf<SplitStep>()
            if (totalInsulin > 0.0) {
                if (u2 > 0.0) {
                    futureSteps.add(SplitStep(2, split2DelayMinutes, if (split2IsUltra) "超々速効" else "超速効", u2))
                }
                if (splitCount == 3 && u3 > 0.0) {
                    futureSteps.add(SplitStep(3, split3DelayMinutes, if (split3IsUltra) "超々速効" else "超速効", u3))
                }
            }
            scheduledSplitSteps = futureSteps

            if (futureSteps.isNotEmpty()) {
                binding.btnSetSplitAlarm.visibility = View.VISIBLE
                binding.btnSetSplitAlarm.text = if (futureSteps.size == 1) {
                    val s = futureSteps[0]
                    "⏰ ${s.delayMinutes}分後【${s.stepNumber}回目】${s.insulinType} ${decimalFormatter.to1Decimal(s.units)}U アラームセット"
                } else {
                    "⏰ 分割アラーム（2回目・3回目）を一括セット"
                }
            } else {
                binding.btnSetSplitAlarm.visibility = View.GONE
            }
        }
    }

    private fun setSplitBolusAlarms(steps: List<SplitStep>) {
        if (steps.isEmpty()) return
        try {
            val times = mutableListOf<String>()
            for (s in steps) {
                val cal = java.util.Calendar.getInstance()
                cal.add(java.util.Calendar.MINUTE, s.delayMinutes)
                val hour = cal.get(java.util.Calendar.HOUR_OF_DAY)
                val minute = cal.get(java.util.Calendar.MINUTE)
                val label = "【${s.stepNumber}回目】${s.insulinType} ${decimalFormatter.to1Decimal(s.units)}U"

                val intent = android.content.Intent(android.provider.AlarmClock.ACTION_SET_ALARM).apply {
                    putExtra(android.provider.AlarmClock.EXTRA_HOUR, hour)
                    putExtra(android.provider.AlarmClock.EXTRA_MINUTES, minute)
                    putExtra(android.provider.AlarmClock.EXTRA_MESSAGE, label)
                    putExtra(android.provider.AlarmClock.EXTRA_SKIP_UI, true)
                }
                startActivity(intent)
                times.add("${String.format("%02d:%02d", hour, minute)}(${label})")
            }
            ToastUtils.okToast(ctx, "アラーム設定完了: ${times.joinToString(" / ")}")
        } catch (e: Exception) {
            ToastUtils.errorToast(ctx, "アラーム設定に失敗しました: ${e.message}")
        }
    }

        totalInsulin: Double,
        carbs: Double,
        currentBg: Double,
        trend5m: Double,
        currentIob: Double
    ) {
        binding.mdiHybridPanel.visibility = View.VISIBLE

        // 手動選択されていない場合、カーボ70g以上なら自動的に「丼・カレー(3回分割)」を提案
        if (!manualMealTypeSelected) {
            selectedMealType = if (carbs >= 70.0) 2 else 1
        }

        // 選択中ボタンの強調表示
        binding.mealTypeFast.alpha = if (selectedMealType == 0) 1.0f else 0.45f
        binding.mealTypeNormal.alpha = if (selectedMealType == 1) 1.0f else 0.45f
        binding.mealTypeDonburi.alpha = if (selectedMealType == 2) 1.0f else 0.45f
        binding.mealTypeYakiniku.alpha = if (selectedMealType == 3) 1.0f else 0.45f
        binding.mealTypeCustom.alpha = if (selectedMealType == 4) 1.0f else 0.45f

        // カスタム調整バーの表示とラベル更新
        binding.mdiCustomControls.visibility = if (selectedMealType == 4) View.VISIBLE else View.GONE
        binding.btnFirstTypeToggle.text = if (customFirstIsUltra) "1回目:超々速効" else "1回目:超速効"
        binding.btnNextTypeToggle.text = if (customNextIsUltra) "追加回:超々速効" else "追加回:超速効"
        binding.btnSplitCountToggle.text = if (customSplitCount == 1) "分割:一括" else "分割:${customSplitCount}回"

        // 残存インスリン(IOB)判定（1.0U以上ある場合は重複ピーク防止のため超速効優先）
        val hasHighIob = currentIob >= 1.0

        // 時間帯補正（朝・昼・晩）
        val hour = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)
        val timeTag = when (hour) {
            in 5..10 -> "朝"
            in 11..16 -> "昼"
            else -> "夜"
        }
        val statusTag = if (hasHighIob) "$timeTag・IOBあり超速効優先" else timeTag

        if (totalInsulin <= 0.0) {
            val preview = when (selectedMealType) {
                0 -> if (hasHighIob) "①今すぐ:超速効100%" else "①今すぐ:超々速効70%＋超速効30%"
                1 -> if (hasHighIob) "①今すぐ:超速効100%" else "①今すぐ:超々速効50%＋超速効50%"
                2 -> "①今すぐ:超々速効40% → ②60分後:超速効30% → ③120分後:超速効30%"
                3 -> "①今すぐ:超速効30% → ②90分後(〆):超々速効70%"
                else -> "初回${customFirstPercent}% / ${customSplitCount}回 / ${customIntervalMinutes}分間隔"
            }
            binding.mdiRecommendationText.text = "【目安($statusTag)】$preview"
            binding.btnSetSplitAlarm.visibility = View.GONE
            scheduledSplitSteps = emptyList()
            return
        }

        val step = if (bolusStep > 0.0) bolusStep else 0.5
        val lines = mutableListOf<String>()
        val futureSteps = mutableListOf<SplitStep>()

        when (selectedMealType) {
            0 -> { // 甘い物/うどん（一括：40g以下なら超々速効100%でサッと抜けさせる）
                var ultraRatio = when {
                    hasHighIob -> 0.20
                    carbs <= 40.0 -> 1.00
                    else -> 0.70
                }
                if (hour in 5..10 && !hasHighIob) ultraRatio += 0.10
                ultraRatio = ultraRatio.coerceIn(0.0, 1.0)
                val ultraU = Round.roundTo(totalInsulin * ultraRatio, step).coerceIn(0.0, totalInsulin)
                val rapidU = Round.roundTo(totalInsulin - ultraU, step).coerceAtLeast(0.0)
                if (ultraU > 0.0) lines.add("① 今すぐ：超々速効 ${decimalFormatter.to1Decimal(ultraU)}U")
                if (rapidU > 0.0) lines.add("${if (ultraU > 0.0) "　 同時　：" else "① 今すぐ："}超速効 ${decimalFormatter.to1Decimal(rapidU)}U")
            }
            1 -> { // 普通食（一括）
                var ultraRatio = if (hasHighIob) 0.0 else 0.50
                if (hour in 5..10 && !hasHighIob) ultraRatio += 0.10
                if (hour !in 5..16) ultraRatio -= 0.05
                ultraRatio = ultraRatio.coerceIn(0.0, 1.0)
                val ultraU = Round.roundTo(totalInsulin * ultraRatio, step).coerceIn(0.0, totalInsulin)
                val rapidU = Round.roundTo(totalInsulin - ultraU, step).coerceAtLeast(0.0)
                if (ultraU > 0.0) lines.add("① 今すぐ：超々速効 ${decimalFormatter.to1Decimal(ultraU)}U")
                if (rapidU > 0.0) lines.add("${if (ultraU > 0.0) "　 同時　：" else "① 今すぐ："}超速効 ${decimalFormatter.to1Decimal(rapidU)}U")
            }
            2 -> { // 丼・カレー（3回分割：初期スパイク＋後半持続対策）
                val firstType = if (hasHighIob) "超速効" else "超々速効"
                val firstU = Round.roundTo(totalInsulin * 0.40, step).coerceIn(0.0, totalInsulin)
                val remU = (totalInsulin - firstU).coerceAtLeast(0.0)
                val secondU = Round.roundTo(remU * 0.50, step).coerceAtLeast(0.0)
                val thirdU = Round.roundTo(remU - secondU, step).coerceAtLeast(0.0)

                lines.add("① 今すぐ　：$firstType ${decimalFormatter.to1Decimal(firstU)}U")
                if (secondU > 0.0) {
                    lines.add("② 60分後　：超速効 ${decimalFormatter.to1Decimal(secondU)}U")
                    futureSteps.add(SplitStep(60, "超速効", secondU))
                }
                if (thirdU > 0.0) {
                    lines.add("③ 120分後 ：超速効 ${decimalFormatter.to1Decimal(thirdU)}U")
                    futureSteps.add(SplitStep(120, "超速効", thirdU))
                }
            }
            3 -> { // 焼肉・鍋(〆)（1回目：超速効控えめ → 2回目：超々速効で〆対応）
                val firstU = Round.roundTo(totalInsulin * 0.30, step).coerceIn(0.0, totalInsulin)
                val secondU = Round.roundTo(totalInsulin - firstU, step).coerceAtLeast(0.0)
                val secondType = if (hasHighIob) "超速効" else "超々速効"

                lines.add("① 今すぐ　：超速効 ${decimalFormatter.to1Decimal(firstU)}U")
                if (secondU > 0.0) {
                    lines.add("② 90分後(〆)：$secondType ${decimalFormatter.to1Decimal(secondU)}U")
                    futureSteps.add(SplitStep(90, secondType, secondU))
                }
            }
            else -> { // カスタム自由設定
                val firstType = if (customFirstIsUltra) "超々速効" else "超速効"
                val nextType = if (customNextIsUltra) "超々速効" else "超速効"

                if (customSplitCount == 1) {
                    lines.add("① 今すぐ　：$firstType ${decimalFormatter.to1Decimal(totalInsulin)}U")
                } else if (customSplitCount == 2) {
                    val firstU = Round.roundTo(totalInsulin * (customFirstPercent / 100.0), step).coerceIn(0.0, totalInsulin)
                    val secondU = Round.roundTo(totalInsulin - firstU, step).coerceAtLeast(0.0)
                    lines.add("① 今すぐ　：$firstType ${decimalFormatter.to1Decimal(firstU)}U")
                    if (secondU > 0.0) {
                        lines.add("② ${customIntervalMinutes}分後　：$nextType ${decimalFormatter.to1Decimal(secondU)}U")
                        futureSteps.add(SplitStep(customIntervalMinutes, nextType, secondU))
                    }
                } else {
                    val firstU = Round.roundTo(totalInsulin * (customFirstPercent / 100.0), step).coerceIn(0.0, totalInsulin)
                    val remU = (totalInsulin - firstU).coerceAtLeast(0.0)
                    val secondU = Round.roundTo(remU * 0.50, step).coerceAtLeast(0.0)
                    val thirdU = Round.roundTo(remU - secondU, step).coerceAtLeast(0.0)
                    val t1 = customIntervalMinutes
                    val t2 = customIntervalMinutes * 2

                    lines.add("① 今すぐ　：$firstType ${decimalFormatter.to1Decimal(firstU)}U")
                    if (secondU > 0.0) {
                        lines.add("② ${t1}分後　：$nextType ${decimalFormatter.to1Decimal(secondU)}U")
                        futureSteps.add(SplitStep(t1, nextType, secondU))
                    }
                    if (thirdU > 0.0) {
                        lines.add("③ ${t2}分後 ：$nextType ${decimalFormatter.to1Decimal(thirdU)}U")
                        futureSteps.add(SplitStep(t2, nextType, thirdU))
                    }
                }
            }
        }

        scheduledSplitSteps = futureSteps
        binding.mdiRecommendationText.text = "【プラン($statusTag)】\n" + lines.joinToString("\n")

        if (futureSteps.isNotEmpty()) {
            binding.btnSetSplitAlarm.visibility = View.VISIBLE
            binding.btnSetSplitAlarm.text = if (futureSteps.size == 1) {
                val s = futureSteps[0]
                "⏰ ${s.delayMinutes}分後に「${s.insulinType} ${decimalFormatter.to1Decimal(s.units)}U」アラームセット"
            } else {
                "⏰ 分割アラーム（${futureSteps.size}回分）を一括セット"
            }
        } else {
            binding.btnSetSplitAlarm.visibility = View.GONE
        }
    }

    private fun setSplitBolusAlarms(steps: List<SplitStep>) {
        if (steps.isEmpty()) return
        try {
            val times = mutableListOf<String>()
            for (s in steps) {
                val cal = java.util.Calendar.getInstance()
                cal.add(java.util.Calendar.MINUTE, s.delayMinutes)
                val hour = cal.get(java.util.Calendar.HOUR_OF_DAY)
                val minute = cal.get(java.util.Calendar.MINUTE)
                val label = "分割インスリン：${s.insulinType} ${decimalFormatter.to1Decimal(s.units)}U"

                val intent = android.content.Intent(android.provider.AlarmClock.ACTION_SET_ALARM).apply {
                    putExtra(android.provider.AlarmClock.EXTRA_HOUR, hour)
                    putExtra(android.provider.AlarmClock.EXTRA_MINUTES, minute)
                    putExtra(android.provider.AlarmClock.EXTRA_MESSAGE, label)
                    putExtra(android.provider.AlarmClock.EXTRA_SKIP_UI, true)
                }
                startActivity(intent)
                times.add(String.format("%02d:%02d", hour, minute))
            }
            ToastUtils.okToast(ctx, "${times.joinToString(" と ")} に分割アラームをセットしました")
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
