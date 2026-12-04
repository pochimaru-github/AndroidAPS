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
    private var singleSpeedMode = 1 // 0:超々100%, 1:混合, 2:超速100%, 3:速効(R)100%
    private var singleManualEdited = false
    private var singleUltraUnits = 0.0
    private var singleRegularUnits = 0.0
    private var speedRegularBtn: android.widget.Button? = null
    private var singleRegularRow: android.widget.LinearLayout? = null
    private var singleRegularPicker: app.aaps.core.ui.elements.NumberPicker? = null
    private var wizardMinutesAgo = 0
    private var wizardMinutesAgoPicker: app.aaps.core.ui.elements.NumberPicker? = null
    private var splitCount = 2
    private var splitManualUnitsEdited = false
    private var lastCalculatedTotalPen = -1.0
    private var splitUnits1 = 0.0
    private var splitUnits2 = 0.0
    private var splitUnits3 = 0.0
    private var split1Type = 0 // 0:超々速効, 1:超速効, 2:速効(R)
    private var split2Type = 1
    private var split3Type = 1
    private var split2DelayMinutes = 60
    private var split3DelayMinutes = 120
    private data class SplitStep(val stepNumber: Int, val delayMinutes: Int, val insulinType: String, val units: Double)
    private var scheduledSplitSteps: List<SplitStep> = emptyList()
    private var isUpdatingPickers = false
    private fun floorToHalf(value: Double): Double = kotlin.math.floor(value * 2.0 + 1e-6) / 2.0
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
                dialog?.currentFocus?.clearFocus()
                split2DelayMinutes = split2DelayMinutes.coerceIn(0, 360)
                val minT3OnOk = split2DelayMinutes.coerceAtMost(480)
                if (split3DelayMinutes < minT3OnOk) {
                    split3DelayMinutes = minT3OnOk
                }
                split3DelayMinutes = split3DelayMinutes.coerceIn(minT3OnOk, 480)
                calculateInsulin()
                
                val capturedSplitMode = isSplitMode
                val capturedSingleUltra = singleUltraUnits
                val capturedSingleRegular = singleRegularUnits
                val capturedTotalPen = floorToHalf(wizard?.calculatedTotalInsulin ?: 0.0)
                val capturedU1 = splitUnits1
                val capturedU2 = splitUnits2
                val capturedU3 = splitUnits3
                val captured1Type = split1Type
                val captured2Type = split2Type
                val captured3Type = split3Type
                val capturedT2 = split2DelayMinutes
                val capturedT3 = split3DelayMinutes
                val capturedCount = splitCount
                val capturedMinsAgo = wizardMinutesAgo.coerceIn(0, 360)

                val hasAlarms = capturedSplitMode && binding.cbRegisterSplitAlarm.isChecked && scheduledSplitSteps.isNotEmpty()
                if (hasAlarms) {
                    setSplitBolusAlarms(scheduledSplitSteps)
                }
                val finishOk = {
                    var lyumjevNow = 0.0
                    var novoRapidNow = 0.0
                    var humulinRNow = 0.0
                    fun addSplitNow(t: Int, u: Double) {
                        when (t) {
                            0 -> lyumjevNow += u
                            1 -> novoRapidNow += u
                            2 -> humulinRNow += u
                        }
                    }
                    if (!capturedSplitMode) {
                        lyumjevNow = floorToHalf(capturedSingleUltra.coerceIn(0.0, capturedTotalPen))
                        val remAfterUltra = (capturedTotalPen - lyumjevNow).coerceAtLeast(0.0)
                        humulinRNow = floorToHalf(capturedSingleRegular.coerceIn(0.0, remAfterUltra))
                        novoRapidNow = floorToHalf((remAfterUltra - humulinRNow).coerceAtLeast(0.0))
                    } else {
                        if (capturedU1 > 0.0) addSplitNow(captured1Type, capturedU1)
                        if (capturedU2 > 0.0 && capturedT2 == 0) addSplitNow(captured2Type, capturedU2)
                        if (capturedCount == 3 && capturedU3 > 0.0 && capturedT3 == 0) addSplitNow(captured3Type, capturedU3)
                    }

                    val carbsToRecord = SafeParse.stringToInt(binding.carbsInput.text)
                    if (carbsToRecord > 0) {
                        val specificProfile = profileFunction.getProfile()
                        if (specificProfile != null) {
                            context?.let { ctxSafe ->
                                val ic = specificProfile.getIc()
                                val fakeCorr = if (ic > 0.0) -(carbsToRecord.toDouble() / ic) else 0.0
                                val zeroBolusCarbWizard = bolusWizardProvider.get().doCalc(
                                    specificProfile,
                                    profileFunction.getProfileName(),
                                    null,
                                    carbsToRecord,
                                    0.0,
                                    0.0,
                                    fakeCorr,
                                    100,
                                    useBg = false,
                                    useCob = false,
                                    includeBolusIOB = false,
                                    includeBasalIOB = false,
                                    useSuperBolus = false,
                                    useTT = false,
                                    useTrend = false,
                                    useAlarm = binding.alarm.isChecked,
                                    notes = binding.notesLayout.notes.text.toString(),
                                    carbTime = SafeParse.stringToInt(binding.carbTimeInput.text),
                                    usePercentage = false,
                                    totalPercentage = 100.0
                                )
                                zeroBolusCarbWizard.confirmAndExecute(ctxSafe)
                            }
                        }
                    }

                    val nowTs = System.currentTimeMillis() - capturedMinsAgo * 60_000L
                    val saveList = mutableListOf<io.reactivex.rxjava3.core.Completable>()
                    if (lyumjevNow > 0.0) {
                        val bsLyumjev = app.aaps.core.data.model.BS(
                            timestamp = nowTs,
                            amount = lyumjevNow,
                            type = app.aaps.core.data.model.BS.Type.NORMAL,
                            notes = "Lyumjev (MDI)",
                            icfg = app.aaps.core.data.model.ICfg(
                                insulinLabel = "Lyumjev",
                                insulinEndTime = 5 * 3600_000L,
                                peak = 45 * 60_000L
                            )
                        )
                        saveList.add(
                            persistenceLayer.insertOrUpdateBolus(
                                bolus = bsLyumjev,
                                action = app.aaps.core.data.ue.Action.BOLUS,
                                source = app.aaps.core.data.ue.Sources.WizardDialog,
                                note = "Lyumjev ${decimalFormatter.to1Decimal(lyumjevNow)}U"
                            ).ignoreElement()
                        )
                    }
                    if (novoRapidNow > 0.0) {
                        val bsNovoRapid = app.aaps.core.data.model.BS(
                            timestamp = nowTs - 1 * 60_000L,
                            amount = novoRapidNow,
                            type = app.aaps.core.data.model.BS.Type.NORMAL,
                            notes = "NovoRapid (MDI)",
                            icfg = app.aaps.core.data.model.ICfg(
                                insulinLabel = "NovoRapid",
                                insulinEndTime = 5 * 3600_000L,
                                peak = 75 * 60_000L
                            )
                        )
                        saveList.add(
                            persistenceLayer.insertOrUpdateBolus(
                                bolus = bsNovoRapid,
                                action = app.aaps.core.data.ue.Action.BOLUS,
                                source = app.aaps.core.data.ue.Sources.WizardDialog,
                                note = "NovoRapid ${decimalFormatter.to1Decimal(novoRapidNow)}U"
                            ).ignoreElement()
                        )
                    }
                    if (humulinRNow > 0.0) {
                        val bsHumulinR = app.aaps.core.data.model.BS(
                            timestamp = nowTs - 2 * 60_000L,
                            amount = humulinRNow,
                            type = app.aaps.core.data.model.BS.Type.NORMAL,
                            notes = "HumulinR (MDI)",
                            icfg = app.aaps.core.data.model.ICfg(
                                insulinLabel = "HumulinR",
                                insulinEndTime = 7 * 3600_000L,
                                peak = 120 * 60_000L
                            )
                        )
                        saveList.add(
                            persistenceLayer.insertOrUpdateBolus(
                                bolus = bsHumulinR,
                                action = app.aaps.core.data.ue.Action.BOLUS,
                                source = app.aaps.core.data.ue.Sources.WizardDialog,
                                note = "HumulinR ${decimalFormatter.to1Decimal(humulinRNow)}U"
                            ).ignoreElement()
                        )
                    }

                    if (saveList.isNotEmpty()) {
                        val appSaver = CompositeDisposable()
                        appSaver += io.reactivex.rxjava3.core.Completable.merge(saveList)
                            .subscribeOn(aapsSchedulers.io)
                            .observeOn(aapsSchedulers.main)
                            .subscribe({
                                appSaver.dispose()
                                aapsLogger.debug(LTag.APS, "Dialog ok pressed (MDI saved): ${this.javaClass.simpleName}")
                                dismiss()
                            }, { e ->
                                fabricPrivacy.logException(e)
                                appSaver.dispose()
                                dismiss()
                            })
                    } else {
                        aapsLogger.debug(LTag.APS, "Dialog ok pressed: ${this.javaClass.simpleName}")
                        dismiss()
                    }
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
        fun getTotalPenSafe(): Double = floorToHalf(wizard?.calculatedTotalInsulin ?: 0.0)

        val singleUltraWatcher = object : TextWatcher {
            override fun afterTextChanged(s: Editable) {}
            override fun beforeTextChanged(s: CharSequence, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence, start: Int, before: Int, count: Int) {
                if (isUpdatingPickers) return
                val raw = s.toString().trim()
                if (raw.isEmpty() || raw == "." || raw == "-") return
                val total = getTotalPenSafe()
                val parsed = SafeParse.stringToDouble(raw)
                singleManualEdited = true
                singleUltraUnits = floorToHalf(parsed.coerceIn(0.0, total))
                if (parsed > total) {
                    isUpdatingPickers = true
                    binding.singleUltraPicker.value = singleUltraUnits
                    isUpdatingPickers = false
                }
                calculateInsulin()
            }
        }

        binding.singleUltraPicker.setParams(0.0, 0.0, 50.0, penStep, DecimalFormat("0.0"), true, binding.okcancel.ok, singleUltraWatcher)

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

        val speedBtnParent = binding.speedSlowBtn.parent as? ViewGroup
        if (speedBtnParent != null && speedRegularBtn == null) {
            val regBtn = android.widget.Button(requireContext()).apply {
                text = "速効(R)"
                textSize = 13f
                minWidth = 0
                minimumWidth = 0
                setPadding(rh.dpToPx(8), rh.dpToPx(4), rh.dpToPx(8), rh.dpToPx(4))
                layoutParams = android.widget.LinearLayout.LayoutParams(
                    0,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    1.0f
                ).apply { marginStart = rh.dpToPx(4) }
                setOnClickListener {
                    singleSpeedMode = 3
                    singleManualEdited = false
                    calculateInsulin()
                }
            }
            val slowIdx = speedBtnParent.indexOfChild(binding.speedSlowBtn)
            speedBtnParent.addView(regBtn, slowIdx + 1)
            speedRegularBtn = regBtn
        }

        if (singleRegularPicker == null) {
            val regPicker = app.aaps.core.ui.elements.NumberPicker(requireContext())
            val singleRegWatcher = object : TextWatcher {
                override fun afterTextChanged(s: Editable) {}
                override fun beforeTextChanged(s: CharSequence, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence, start: Int, before: Int, count: Int) {
                    if (isUpdatingPickers) return
                    val raw = s.toString().trim()
                    if (raw.isEmpty() || raw == "." || raw == "-") return
                    val total = getTotalPenSafe()
                    val maxReg = floorToHalf((total - singleUltraUnits).coerceAtLeast(0.0))
                    val parsed = SafeParse.stringToDouble(raw)
                    singleManualEdited = true
                    singleRegularUnits = floorToHalf(parsed.coerceIn(0.0, maxReg))
                    if (parsed > maxReg) {
                        isUpdatingPickers = true
                        regPicker.value = singleRegularUnits
                        isUpdatingPickers = false
                    }
                    calculateInsulin()
                }
            }
            regPicker.setParams(0.0, 0.0, 50.0, penStep, DecimalFormat("0.0"), true, binding.okcancel.ok, singleRegWatcher)

            val rowLayout = android.widget.LinearLayout(requireContext()).apply {
                orientation = android.widget.LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
                layoutParams = android.widget.LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = rh.dpToPx(4) }
                val lbl = android.widget.TextView(requireContext()).apply {
                    text = "速効(R):"
                    setTextColor(binding.singleResultText.currentTextColor)
                    textSize = 15f
                    layoutParams = android.widget.LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f)
                }
                addView(lbl)
                addView(regPicker)
            }
            binding.singleRatioControls.addView(rowLayout)
            singleRegularRow = rowLayout
            singleRegularPicker = regPicker
        }

        binding.btnSplitTimesToggle.setOnClickListener {
            val total = getTotalPenSafe()
            if (splitCount == 2) {
                splitCount = 3
                splitUnits1 = floorToHalf(splitUnits1.coerceIn(0.0, total))
                val maxU2 = floorToHalf((total - splitUnits1).coerceAtLeast(0.0))
                splitUnits2 = floorToHalf(splitUnits2.coerceIn(0.0, maxU2))
                splitUnits3 = floorToHalf((total - splitUnits1 - splitUnits2).coerceAtLeast(0.0))
                splitManualUnitsEdited = true
            } else {
                splitCount = 2
                splitUnits1 = floorToHalf(splitUnits1.coerceIn(0.0, total))
                splitUnits2 = floorToHalf((total - splitUnits1).coerceAtLeast(0.0))
                splitUnits3 = 0.0
                splitManualUnitsEdited = true
            }
            calculateInsulin()
        }

        binding.btnSplitType1.setOnClickListener {
            split1Type = (split1Type + 1) % 3
            calculateInsulin()
        }
        binding.btnSplitType2.setOnClickListener {
            split2Type = (split2Type + 1) % 3
            calculateInsulin()
        }
        binding.btnSplitType3.setOnClickListener {
            if (splitCount == 3) {
                split3Type = (split3Type + 1) % 3
                calculateInsulin()
            }
        }
        
        fun applySplitU1(newVal: Double) {
            val total = getTotalPenSafe()
            splitManualUnitsEdited = true
            splitUnits1 = floorToHalf(newVal.coerceIn(0.0, total))
            val rem = floorToHalf((total - splitUnits1).coerceAtLeast(0.0))
            if (splitCount == 2) {
                splitUnits2 = rem
                splitUnits3 = 0.0
            } else {
                splitUnits2 = floorToHalf(splitUnits2.coerceIn(0.0, rem))
                splitUnits3 = floorToHalf((rem - splitUnits2).coerceAtLeast(0.0))
            }
            calculateInsulin()
        }
        fun applySplitU2(newVal: Double) {
            val total = getTotalPenSafe()
            splitManualUnitsEdited = true
            splitUnits2 = floorToHalf(newVal.coerceIn(0.0, total))
            val rem = floorToHalf((total - splitUnits2).coerceAtLeast(0.0))
            if (splitCount == 2) {
                splitUnits1 = rem
                splitUnits3 = 0.0
            } else {
                splitUnits1 = floorToHalf(splitUnits1.coerceIn(0.0, rem))
                splitUnits3 = floorToHalf((rem - splitUnits1).coerceAtLeast(0.0))
            }
            calculateInsulin()
        }
        fun applySplitU3(newVal: Double) {
            if (splitCount != 3) return
            val total = getTotalPenSafe()
            splitManualUnitsEdited = true
            splitUnits3 = floorToHalf(newVal.coerceIn(0.0, total))
            val rem = floorToHalf((total - splitUnits3).coerceAtLeast(0.0))
            splitUnits1 = floorToHalf(splitUnits1.coerceIn(0.0, rem))
            splitUnits2 = floorToHalf((rem - splitUnits1).coerceAtLeast(0.0))
            calculateInsulin()
        }

        val u1Watcher = object : TextWatcher {
            override fun afterTextChanged(s: Editable) {}
            override fun beforeTextChanged(s: CharSequence, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence, start: Int, before: Int, count: Int) {
                if (isUpdatingPickers) return
                val raw = s.toString().trim()
                if (raw.isEmpty() || raw == "." || raw == "-") return
                val total = getTotalPenSafe()
                val parsed = SafeParse.stringToDouble(raw)
                applySplitU1(parsed)
                if (parsed > total) {
                    isUpdatingPickers = true
                    binding.splitU1Picker.value = splitUnits1
                    isUpdatingPickers = false
                }
            }
        }
        val u2Watcher = object : TextWatcher {
            override fun afterTextChanged(s: Editable) {}
            override fun beforeTextChanged(s: CharSequence, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence, start: Int, before: Int, count: Int) {
                if (isUpdatingPickers) return
                val raw = s.toString().trim()
                if (raw.isEmpty() || raw == "." || raw == "-") return
                val total = getTotalPenSafe()
                val parsed = SafeParse.stringToDouble(raw)
                applySplitU2(parsed)
                if (parsed > total) {
                    isUpdatingPickers = true
                    binding.splitU2Picker.value = splitUnits2
                    isUpdatingPickers = false
                }
            }
        }
        val u3Watcher = object : TextWatcher {
            override fun afterTextChanged(s: Editable) {}
            override fun beforeTextChanged(s: CharSequence, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence, start: Int, before: Int, count: Int) {
                if (isUpdatingPickers) return
                val raw = s.toString().trim()
                if (raw.isEmpty() || raw == "." || raw == "-") return
                val total = getTotalPenSafe()
                val parsed = SafeParse.stringToDouble(raw)
                applySplitU3(parsed)
                if (parsed > total) {
                    isUpdatingPickers = true
                    binding.splitU3Picker.value = splitUnits3
                    isUpdatingPickers = false
                }
            }
        }
        val uiHandler = Handler(android.os.Looper.getMainLooper())
        var t3SnapRunnable: Runnable? = null

        val t2Watcher = object : TextWatcher {
            override fun afterTextChanged(s: Editable) {}
            override fun beforeTextChanged(s: CharSequence, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence, start: Int, before: Int, count: Int) {
                if (isUpdatingPickers) return
                val raw = s.toString().trim()
                if (raw.isEmpty()) return
                val parsed = SafeParse.stringToDouble(raw).toInt()
                if (parsed < 0) return
                split2DelayMinutes = parsed.coerceIn(0, 360)
                if (parsed > 360) {
                    isUpdatingPickers = true
                    binding.splitT2Picker.value = split2DelayMinutes.toDouble()
                    isUpdatingPickers = false
                }
                calculateInsulin()
            }
        }
        val t3Watcher = object : TextWatcher {
            override fun afterTextChanged(s: Editable) {}
            override fun beforeTextChanged(s: CharSequence, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence, start: Int, before: Int, count: Int) {
                if (isUpdatingPickers) return
                val raw = s.toString().trim()
                if (raw.isEmpty()) return
                val parsed = SafeParse.stringToDouble(raw).toInt()
                if (parsed < 0) return
                val minT3 = split2DelayMinutes.coerceAtMost(480)
                split3DelayMinutes = parsed.coerceIn(minT3, 480)
                t3SnapRunnable?.let { uiHandler.removeCallbacks(it) }
                if (parsed < minT3 || parsed > 480) {
                    val snapTask = Runnable {
                        _binding?.let { b ->
                            isUpdatingPickers = true
                            b.splitT3Picker.value = split3DelayMinutes.toDouble()
                            val et = b.splitT3Picker.findViewById<android.widget.EditText>(b.splitT3Picker.editTextId)
                            et?.selectAll()
                            isUpdatingPickers = false
                            calculateInsulin()
                        }
                    }
                    t3SnapRunnable = snapTask
                    uiHandler.postDelayed(snapTask, 800L)
                }
                calculateInsulin()
            }
        }

        binding.splitU1Picker.setParams(0.0, 0.0, 50.0, penStep, DecimalFormat("0.0"), true, binding.okcancel.ok, u1Watcher)
        binding.splitU2Picker.setParams(0.0, 0.0, 50.0, penStep, DecimalFormat("0.0"), true, binding.okcancel.ok, u2Watcher)
        binding.splitU3Picker.setParams(0.0, 0.0, 50.0, penStep, DecimalFormat("0.0"), true, binding.okcancel.ok, u3Watcher)
        binding.splitT2Picker.setParams(60.0, 0.0, 360.0, 15.0, DecimalFormat("0"), true, binding.okcancel.ok, t2Watcher)
        binding.splitT3Picker.setParams(120.0, 0.0, 480.0, 15.0, DecimalFormat("0"), true, binding.okcancel.ok, t3Watcher)

        binding.btnAlarmHelp.setOnClickListener {
            androidx.appcompat.app.AlertDialog.Builder(requireContext())
                .setTitle("アラーム登録について")
                .setMessage("チェックONの状態で【OK】を押すと、1回目の単位数のみ注入処理し、2回目・3回目の設定時刻のアラームを時計アプリへ自動登録します。\n\n※低血糖時などで「今は打たずに先に食べる」場合は、1回目を 0.0U にして【OK】を押すと注入せずアラームのみ登録できます。")
                .setPositiveButton("閉じる", null)
                .show()
        }

        binding.profileList.onItemClickListener = AdapterView.OnItemClickListener { _, _, _, _ -> calculateInsulin() }

        disposable += rxBus
            .toObservable(EventAutosensCalculationFinished::class.java)
            .observeOn(aapsSchedulers.main)
            .subscribe({ calculateInsulin() }, fabricPrivacy::logException)

        fun enableDirectInput(picker: app.aaps.core.ui.elements.NumberPicker) {
            val editText = picker.findViewById<android.widget.EditText>(picker.editTextId)
            if (editText != null) {
                val originalListener = editText.onFocusChangeListener
                editText.setOnFocusChangeListener { v, hasFocus ->
                    if (!hasFocus && v is android.widget.EditText) {
                        val parsed = SafeParse.stringToDouble(v.text.toString().trim())
                        isUpdatingPickers = true
                        picker.value = parsed
                        isUpdatingPickers = false
                    }
                    originalListener?.onFocusChange(v, hasFocus)
                    if (!hasFocus) {
                        calculateInsulin()
                    }
                    if (hasFocus && v is android.widget.EditText) {
                        v.post { v.selectAll() }
                    }
                }
                editText.setOnTouchListener { v, event ->
                    if (event.action == android.view.MotionEvent.ACTION_UP && v is android.widget.EditText) {
                        v.post { v.selectAll() }
                    }
                    false
                }
                for (i in 0 until picker.childCount) {
                    val child = picker.getChildAt(i)
                    if (child.id != picker.editTextId) {
                        child.setOnTouchListener { _, _ ->
                            if (editText.hasFocus()) editText.clearFocus()
                            false
                        }
                    }
                }
            }
        }

        if (wizardMinutesAgoPicker == null) {
            val minsPicker = app.aaps.core.ui.elements.NumberPicker(requireContext())
            val wizMinsWatcher = object : TextWatcher {
                override fun afterTextChanged(s: Editable) {}
                override fun beforeTextChanged(s: CharSequence, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence, start: Int, before: Int, count: Int) {
                    if (isUpdatingPickers) return
                    val raw = s.toString().trim()
                    if (raw.isEmpty()) return
                    val parsed = SafeParse.stringToDouble(raw).toInt()
                    if (parsed < 0) return
                    wizardMinutesAgo = parsed.coerceIn(0, 360)
                    if (parsed > 360) {
                        isUpdatingPickers = true
                        minsPicker.value = wizardMinutesAgo.toDouble()
                        isUpdatingPickers = false
                    }
                }
            }
            minsPicker.setParams(0.0, 0.0, 360.0, 5.0, DecimalFormat("0"), true, binding.okcancel.ok, wizMinsWatcher)

            val minsRow = android.widget.LinearLayout(requireContext()).apply {
                orientation = android.widget.LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
                layoutParams = android.widget.LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = rh.dpToPx(6) }
                val lbl = android.widget.TextView(requireContext()).apply {
                    text = "打った時間（分前）:"
                    setTextColor(binding.singleResultText.currentTextColor)
                    textSize = 16f
                    layoutParams = android.widget.LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f)
                }
                addView(lbl)
                addView(minsPicker)
            }
            binding.mdiHybridPanel.addView(minsRow)
            wizardMinutesAgoPicker = minsPicker
        }

        listOfNotNull(
            binding.singleUltraPicker,
            singleRegularPicker,
            binding.splitU1Picker,
            binding.splitU2Picker,
            binding.splitU3Picker,
            binding.splitT2Picker,
            binding.splitT3Picker,
            wizardMinutesAgoPicker
        ).forEach { enableDirectInput(it) }

        fun applyMdiTextSize(v: View) {
            if (v is android.widget.TextView && v.parent !is app.aaps.core.ui.elements.NumberPicker) {
                v.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 16f)
            }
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
        speedRegularBtn = null
        singleRegularRow = null
        singleRegularPicker = null
        wizardMinutesAgoPicker = null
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
            【1回打ち（0.5U刻み・安全切り捨て）】
            ・早い＝超々100% ／ 普通＝混合 ／ 遅い＝超速100%
            ・「－／＋」または中央の数値タップで直接入力できます。

            【分割打ち（0.5U刻み・安全切り捨て）】
            ・種類ボタン（1:超々速効 など）をタップ：超々／超速を切替
            ・単位数・時間（分）：「－／＋」または数値タップで直接入力できます（最後の回で自動調整・時間逆転防止付き）。
            ・【OK】押下時：1回目の単位数のみ注入し、チェックONなら2回目以降のアラームを自動登録します。
        """.trimIndent()
        androidx.appcompat.app.AlertDialog.Builder(requireContext())
            .setTitle("インスリン配分・分割打ちガイド")
            .setMessage(message)
            .setPositiveButton("閉じる", null)
            .show()
    }

    @SuppressLint("SetTextI18n")
    private fun updateMdiHybridRecommendation(totalInsulin: Double) {
        binding.modeSingleBtn.alpha = if (!isSplitMode) 1.0f else 0.45f
        binding.modeSplitBtn.alpha = if (isSplitMode) 1.0f else 0.45f
        binding.singleModeContainer.visibility = if (!isSplitMode) View.VISIBLE else View.GONE
        binding.splitModeContainer.visibility = if (isSplitMode) View.VISIBLE else View.GONE

        val totalPen = floorToHalf(totalInsulin)
        if (lastCalculatedTotalPen >= 0.0 && abs(totalPen - lastCalculatedTotalPen) >= 0.01) {
            singleManualEdited = false
            splitManualUnitsEdited = false
        }
        lastCalculatedTotalPen = totalPen

        fun setPickerValueIfNotFocused(picker: app.aaps.core.ui.elements.NumberPicker, v: Double) {
            val editText = picker.findViewById<android.widget.EditText>(picker.editTextId)
            if (editText == null || !editText.hasFocus()) {
                picker.value = v
            }
        }

        isUpdatingPickers = true
        try {
            if (!isSplitMode) {
                binding.speedFastBtn.alpha = if (singleSpeedMode == 0) 1.0f else 0.45f
                binding.speedNormalBtn.alpha = if (singleSpeedMode == 1) 1.0f else 0.45f
                binding.speedSlowBtn.alpha = if (singleSpeedMode == 2) 1.0f else 0.45f
                speedRegularBtn?.alpha = if (singleSpeedMode == 3) 1.0f else 0.45f

                binding.singleRatioControls.visibility = if (singleSpeedMode == 1) View.VISIBLE else View.GONE

                if (totalPen <= 0.0) {
                    singleUltraUnits = 0.0
                    singleRegularUnits = 0.0
                    setPickerValueIfNotFocused(binding.singleUltraPicker, 0.0)
                    singleRegularPicker?.let { setPickerValueIfNotFocused(it, 0.0) }
                    binding.singleResultText.text = when (singleSpeedMode) {
                        0 -> "目安：超々速効 100%"
                        1 -> "目安：混合（超々速効・超速効・速効R）"
                        2 -> "目安：超速効 100%"
                        else -> "目安：速効(R) 100%"
                    }
                    scheduledSplitSteps = emptyList()
                    return
                }

                when (singleSpeedMode) {
                    0 -> {
                        singleUltraUnits = totalPen
                        singleRegularUnits = 0.0
                        setPickerValueIfNotFocused(binding.singleUltraPicker, totalPen)
                        singleRegularPicker?.let { setPickerValueIfNotFocused(it, 0.0) }
                        binding.singleResultText.text = "【1回打ち・早い】超々速効 ${decimalFormatter.to1Decimal(totalPen)}U"
                    }
                    1 -> {
                        if (!singleManualEdited) {
                            singleUltraUnits = floorToHalf(totalPen * 0.5).coerceIn(0.0, totalPen)
                            singleRegularUnits = 0.0
                        } else {
                            singleUltraUnits = floorToHalf(singleUltraUnits.coerceIn(0.0, totalPen))
                            val maxReg = floorToHalf((totalPen - singleUltraUnits).coerceAtLeast(0.0))
                            singleRegularUnits = floorToHalf(singleRegularUnits.coerceIn(0.0, maxReg))
                        }
                        setPickerValueIfNotFocused(binding.singleUltraPicker, singleUltraUnits)
                        singleRegularPicker?.let { setPickerValueIfNotFocused(it, singleRegularUnits) }
                        val rapidU = floorToHalf((totalPen - singleUltraUnits - singleRegularUnits).coerceAtLeast(0.0))
                        val parts = mutableListOf<String>()
                        if (singleUltraUnits > 0.0) parts.add("超々 ${decimalFormatter.to1Decimal(singleUltraUnits)}U")
                        if (rapidU > 0.0) parts.add("超速 ${decimalFormatter.to1Decimal(rapidU)}U")
                        if (singleRegularUnits > 0.0) parts.add("速効R ${decimalFormatter.to1Decimal(singleRegularUnits)}U")
                        binding.singleResultText.text = "【1回打ち・混合】${if (parts.isEmpty()) "0.0U" else parts.joinToString(" ＋ ")}"
                    }
                    2 -> {
                        singleUltraUnits = 0.0
                        singleRegularUnits = 0.0
                        setPickerValueIfNotFocused(binding.singleUltraPicker, 0.0)
                        singleRegularPicker?.let { setPickerValueIfNotFocused(it, 0.0) }
                        binding.singleResultText.text = "【1回打ち・遅い】超速効 ${decimalFormatter.to1Decimal(totalPen)}U"
                    }
                    else -> {
                        singleUltraUnits = 0.0
                        singleRegularUnits = totalPen
                        setPickerValueIfNotFocused(binding.singleUltraPicker, 0.0)
                        singleRegularPicker?.let { setPickerValueIfNotFocused(it, totalPen) }
                        binding.singleResultText.text = "【1回打ち・速効R】速効(R) ${decimalFormatter.to1Decimal(totalPen)}U"
                    }
                }
                scheduledSplitSteps = emptyList()
            } else {
                fun typeLabel(t: Int): String = when (t) {
                    0 -> "超々速効"
                    1 -> "超速効"
                    else -> "速効(R)"
                }
                val is3 = (splitCount == 3)
                binding.btnSplitTimesToggle.text = "回数: ${splitCount}回分割"
                binding.btnSplitType1.text = "1:${typeLabel(split1Type)}"
                binding.btnSplitType2.text = "2:${typeLabel(split2Type)}"
                binding.btnSplitType3.text = if (is3) "3:${typeLabel(split3Type)}" else "3:(なし)"

                binding.btnSplitType3.isEnabled = is3
                binding.btnSplitType3.alpha = if (is3) 1.0f else 0.35f
                binding.splitU3Picker.isEnabled = is3
                binding.splitU3Picker.alpha = if (is3) 1.0f else 0.35f
                binding.splitT3Picker.isEnabled = is3
                binding.splitT3Picker.alpha = if (is3) 1.0f else 0.35f

                if (!splitManualUnitsEdited) {
                    if (totalPen <= 0.0) {
                        splitUnits1 = 0.0
                        splitUnits2 = 0.0
                        splitUnits3 = 0.0
                    } else if (splitCount == 2) {
                        splitUnits1 = floorToHalf(totalPen * 0.5).coerceIn(0.0, totalPen)
                        splitUnits2 = floorToHalf((totalPen - splitUnits1).coerceAtLeast(0.0))
                        splitUnits3 = 0.0
                    } else {
                        splitUnits1 = floorToHalf(totalPen / 3.0).coerceIn(0.0, totalPen)
                        val rem = floorToHalf((totalPen - splitUnits1).coerceAtLeast(0.0))
                        splitUnits2 = floorToHalf(rem * 0.5).coerceAtLeast(0.0)
                        splitUnits3 = floorToHalf((rem - splitUnits2).coerceAtLeast(0.0))
                    }
                }

                setPickerValueIfNotFocused(binding.splitU1Picker, splitUnits1)
                setPickerValueIfNotFocused(binding.splitU2Picker, splitUnits2)
                setPickerValueIfNotFocused(binding.splitU3Picker, if (is3) splitUnits3 else 0.0)

                setPickerValueIfNotFocused(binding.splitT2Picker, split2DelayMinutes.toDouble())
                setPickerValueIfNotFocused(binding.splitT3Picker, split3DelayMinutes.toDouble())

                val sumUnits = floorToHalf(splitUnits1 + splitUnits2 + (if (is3) splitUnits3 else 0.0))
                binding.splitTotalSummary.text = "合計: ${decimalFormatter.to1Decimal(sumUnits)}U (目安: ${decimalFormatter.to1Decimal(totalPen)}U)"

                val steps = mutableListOf<SplitStep>()
                if (splitUnits2 > 0.0 && split2DelayMinutes > 0) {
                    steps.add(SplitStep(2, split2DelayMinutes, typeLabel(split2Type), splitUnits2))
                }
                if (is3 && splitUnits3 > 0.0 && split3DelayMinutes > 0) {
                    steps.add(SplitStep(3, split3DelayMinutes, typeLabel(split3Type), splitUnits3))
                }
                scheduledSplitSteps = steps
            }
        } finally {
            isUpdatingPickers = false
        }
    }

    private fun setSplitBolusAlarms(steps: List<SplitStep>) {
        if (steps.isEmpty()) return
        try {
            val grouped = steps.groupBy { it.delayMinutes }.toSortedMap()
            val times = mutableListOf<String>()
            val mainHandler = Handler(android.os.Looper.getMainLooper())
            var alarmIndex = 0
            grouped.forEach { (delayMins, groupSteps) ->
                val cal = java.util.Calendar.getInstance()
                cal.add(java.util.Calendar.MINUTE, delayMins)
                val hour = cal.get(java.util.Calendar.HOUR_OF_DAY)
                val minute = cal.get(java.util.Calendar.MINUTE)
                val label = if (groupSteps.size == 1) {
                    val s = groupSteps[0]
                    "【${s.stepNumber}回目】${s.insulinType} ${decimalFormatter.to1Decimal(s.units)}U"
                } else {
                    val stepNums = groupSteps.joinToString("+") { "${it.stepNumber}" }
                    val details = groupSteps.joinToString(" + ") { "${it.insulinType}${decimalFormatter.to1Decimal(it.units)}U" }
                    val sumU = groupSteps.sumOf { it.units }
                    "【${stepNums}回目】${details}(計${decimalFormatter.to1Decimal(sumU)}U)"
                }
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
                        aapsLogger.error(LTag.APS, "Failed to set split alarm for delay $delayMins", e)
                    }
                }
                if (alarmIndex == 0) {
                    launchAlarm.run()
                } else {
                    mainHandler.postDelayed(launchAlarm, alarmIndex * 1200L)
                }
                alarmIndex++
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
