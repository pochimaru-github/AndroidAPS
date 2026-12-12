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
    @Inject lateinit var commandQueue: app.aaps.core.interfaces.queue.CommandQueue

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
    private var singleSpeedMode = 3 // 0:Ultra-Rapid 100%, 1:Rapid 100%, 2:Regular 100%, 3:Mix
    private var singleManualEdited = false
    private var singleUltraUnits = 0.0
    private var singleRapidUnits = 0.0
    private var singleRegularUnits = 0.0
    private val mixInputOrder = mutableListOf<String>()

    private fun recordMixOrder(typeKey: String, value: Double) {
        if (value > 0.0) {
            if (!mixInputOrder.contains(typeKey)) mixInputOrder.add(typeKey)
        } else {
            mixInputOrder.remove(typeKey)
        }
    }
    private var speedMixBtn: android.widget.Button? = null
    private var threeColGrid: android.widget.LinearLayout? = null
    private var singleRapidPicker: app.aaps.core.ui.elements.NumberPicker? = null
    private var singleRegularPicker: app.aaps.core.ui.elements.NumberPicker? = null
    private var wizardCustomTimeEditText: android.widget.EditText? = null
    private var splitCount = 2
    private var splitManualUnitsEdited = false
    private var lastCalculatedTotalPen = -1.0
    private var splitUnits1 = 0.0
    private var splitUnits2 = 0.0
    private var splitUnits3 = 0.0
    private var split1Type = 0 // 0:Ultra-Rapid, 1:Rapid, 2:Regular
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
                val capturedSingleRapid = singleRapidUnits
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
                val carbTimeVal = SafeParse.stringToInt(binding.carbTimeInput.text)
                wizardCustomTimeEditText?.let { et ->
                    val d = et.text?.toString()?.filter { it.isDigit() } ?: ""
                    if (d.length == 3) {
                        et.setText("0${d[0]}:${d.substring(1)}")
                    }
                }
                val rawTimeStr = wizardCustomTimeEditText?.text?.toString()?.trim() ?: ""
                var parsedCustomPastTs: Long? = null
                var timeOffsetVal = 0
                if (rawTimeStr.isNotEmpty()) {
                    val resolved = resolvePastXdripTime(rawTimeStr, System.currentTimeMillis())
                    if (resolved == null) {
                        okClicked = false
                        ToastUtils.errorToast(ctx, "未来の時刻は入力できません（過去18時間以内の HH:MM を入力してください）")
                        return@setOnClickListener
                    }
                    parsedCustomPastTs = resolved
                    timeOffsetVal = ((resolved - System.currentTimeMillis()) / 60_000L).toInt()
                }
                val carbsToRecord = SafeParse.stringToInt(binding.carbsInput.text)
                val hasSplitAlarms = capturedSplitMode && binding.cbRegisterSplitAlarm.isChecked && scheduledSplitSteps.isNotEmpty()

                var calcLyumjev = 0.0
                var calcNovoRapid = 0.0
                var calcHumulinR = 0.0
                fun addSplitCalc(t: Int, u: Double) {
                    when (t) {
                        0 -> calcLyumjev += u
                        1 -> calcNovoRapid += u
                        2 -> calcHumulinR += u
                    }
                }
                if (!capturedSplitMode) {
                    calcLyumjev = floorToHalf(capturedSingleUltra.coerceIn(0.0, 50.0))
                    calcNovoRapid = floorToHalf(capturedSingleRapid.coerceIn(0.0, 50.0))
                    calcHumulinR = floorToHalf(capturedSingleRegular.coerceIn(0.0, 50.0))
                } else {
                    if (capturedU1 > 0.0) addSplitCalc(captured1Type, capturedU1)
                    if (capturedU2 > 0.0 && capturedT2 == 0) addSplitCalc(captured2Type, capturedU2)
                    if (capturedCount == 3 && capturedU3 > 0.0 && capturedT3 == 0) addSplitCalc(captured3Type, capturedU3)
                }

                // 確認ダイアログ表示内容（INSULIN画面と統一・推奨Totalとの差異警告付き）
                val confirmLines = mutableListOf<String>()
                if (calcLyumjev > 0.0) {
                    confirmLines.add("Ultra-Rapid : " + "${decimalFormatter.to1Decimal(calcLyumjev)} U".formatColor(context, rh, app.aaps.core.ui.R.attr.bolusColor))
                }
                if (calcNovoRapid > 0.0) {
                    confirmLines.add("Rapid : " + "${decimalFormatter.to1Decimal(calcNovoRapid)} U".formatColor(context, rh, app.aaps.core.ui.R.attr.bolusColor))
                }
                if (calcHumulinR > 0.0) {
                    confirmLines.add("Regular : " + "${decimalFormatter.to1Decimal(calcHumulinR)} U".formatColor(context, rh, app.aaps.core.ui.R.attr.bolusColor))
                }
                val actualSum = if (!capturedSplitMode) {
                    floorToHalf(calcLyumjev + calcNovoRapid + calcHumulinR)
                } else {
                    floorToHalf(capturedU1 + capturedU2 + (if (capturedCount == 3) capturedU3 else 0.0))
                }
                val diff = actualSum - capturedTotalPen
                if (abs(diff) >= 0.01) {
                    val diffLabel = if (diff > 0) {
                        "※推奨合計 (${decimalFormatter.to1Decimal(capturedTotalPen)}U) より ${decimalFormatter.to1Decimal(diff)}U 多いです"
                    } else {
                        "※推奨合計 (${decimalFormatter.to1Decimal(capturedTotalPen)}U) より ${decimalFormatter.to1Decimal(-diff)}U 少ないです"
                    }
                    confirmLines.add("<font color='#FFB74D'>$diffLabel</font>")
                }
                if (carbsToRecord > 0) {
                    confirmLines.add("Carbs : " + "${carbsToRecord} g".formatColor(context, rh, app.aaps.core.ui.R.attr.carbsColor))
                }
                val previewEventTs = parsedCustomPastTs ?: System.currentTimeMillis()
                if (parsedCustomPastTs != null) {
                    confirmLines.add(rh.gs(app.aaps.core.ui.R.string.time) + ": " + dateUtil.dateAndTimeString(previewEventTs))
                }
                if (hasSplitAlarms) {
                    val baseForAlarm = parsedCustomPastTs ?: System.currentTimeMillis()
                    scheduledSplitSteps.forEach { step ->
                        val alarmTs = baseForAlarm + step.delayMinutes * 60_000L
                        val cal = java.util.Calendar.getInstance().apply { timeInMillis = alarmTs }
                        val hhmm = String.format("%02d:%02d", cal.get(java.util.Calendar.HOUR_OF_DAY), cal.get(java.util.Calendar.MINUTE))
                        confirmLines.add("Alarm #${step.stepNumber} (${step.insulinType} ${decimalFormatter.to1Decimal(step.units)}U): $hhmm (+${step.delayMinutes}m)".formatColor(context, rh, app.aaps.core.ui.R.attr.infoColor))
                    }
                }

                val executeAfterConfirm = {
                    if (hasSplitAlarms) {
                        setSplitBolusAlarms(scheduledSplitSteps, timeOffsetVal)
                    }
                    val lyumjevNow = calcLyumjev
                    val novoRapidNow = calcNovoRapid
                    val humulinRNow = calcHumulinR

                    // 空欄時・時刻指定時ともにインスリンは基準時刻の -1分, -2分, -3分（入力順）、カーボは基準時刻そのまま
                    val baseNowMs = System.currentTimeMillis()
                    val nowTs = (parsedCustomPastTs ?: baseNowMs) - 60_000L
                    val activeTypes = mutableListOf<String>()
                    if (lyumjevNow > 0.0) activeTypes.add("Ultra-Rapid")
                    if (novoRapidNow > 0.0) activeTypes.add("Rapid")
                    if (humulinRNow > 0.0) activeTypes.add("Regular")

                    val orderedActive = mutableListOf<String>()
                    mixInputOrder.forEach { if (activeTypes.contains(it) && !orderedActive.contains(it)) orderedActive.add(it) }
                    activeTypes.forEach { if (!orderedActive.contains(it)) orderedActive.add(it) }

                    fun timeForMixType(typeKey: String): Long {
                        val idx = orderedActive.indexOf(typeKey).coerceAtLeast(0)
                        return nowTs - (idx * 60_000L)
                    }

                    val saveList = mutableListOf<io.reactivex.rxjava3.core.Completable>()
                    if (lyumjevNow > 0.0) {
                        val bsLyumjev = app.aaps.core.data.model.BS(
                            timestamp = timeForMixType("Ultra-Rapid"),
                            amount = lyumjevNow,
                            type = app.aaps.core.data.model.BS.Type.NORMAL,
                            notes = "Ultra-Rapid (MDI)",
                            icfg = app.aaps.core.data.model.ICfg(
                                insulinLabel = "Ultra-Rapid",
                                insulinEndTime = 5 * 3600_000L,
                                peak = 45 * 60_000L
                            )
                        ).apply { isValid = true }
                        saveList.add(
                            persistenceLayer.insertOrUpdateBolus(
                                bolus = bsLyumjev,
                                action = app.aaps.core.data.ue.Action.BOLUS,
                                source = app.aaps.core.data.ue.Sources.WizardDialog,
                                note = "Ultra-Rapid ${decimalFormatter.to1Decimal(lyumjevNow)}U"
                            ).ignoreElement()
                        )
                    }
                    if (novoRapidNow > 0.0) {
                        val bsNovoRapid = app.aaps.core.data.model.BS(
                            timestamp = timeForMixType("Rapid"),
                            amount = novoRapidNow,
                            type = app.aaps.core.data.model.BS.Type.NORMAL,
                            notes = "Rapid (MDI)",
                            icfg = app.aaps.core.data.model.ICfg(
                                insulinLabel = "Rapid",
                                insulinEndTime = 5 * 3600_000L,
                                peak = 75 * 60_000L
                            )
                        ).apply { isValid = true }
                        saveList.add(
                            persistenceLayer.insertOrUpdateBolus(
                                bolus = bsNovoRapid,
                                action = app.aaps.core.data.ue.Action.BOLUS,
                                source = app.aaps.core.data.ue.Sources.WizardDialog,
                                note = "Rapid ${decimalFormatter.to1Decimal(novoRapidNow)}U"
                            ).ignoreElement()
                        )
                    }
                    if (humulinRNow > 0.0) {
                        val bsHumulinR = app.aaps.core.data.model.BS(
                            timestamp = timeForMixType("Regular"),
                            amount = humulinRNow,
                            type = app.aaps.core.data.model.BS.Type.NORMAL,
                            notes = "Regular (MDI)",
                            icfg = app.aaps.core.data.model.ICfg(
                                insulinLabel = "Regular",
                                insulinEndTime = 7 * 3600_000L,
                                peak = 120 * 60_000L
                            )
                        ).apply { isValid = true }
                        saveList.add(
                            persistenceLayer.insertOrUpdateBolus(
                                bolus = bsHumulinR,
                                action = app.aaps.core.data.ue.Action.BOLUS,
                                source = app.aaps.core.data.ue.Sources.WizardDialog,
                                note = "Regular ${decimalFormatter.to1Decimal(humulinRNow)}U"
                            ).ignoreElement()
                        )
                    }

                    val saveBolusesAndDismiss = {
                        if (saveList.isNotEmpty()) {
                            val appSaver = CompositeDisposable()
                            appSaver += io.reactivex.rxjava3.core.Completable.merge(saveList)
                                .subscribeOn(aapsSchedulers.io)
                                .observeOn(aapsSchedulers.main)
                                .subscribe({
                                    appSaver.dispose()
                                    rxBus.send(app.aaps.core.interfaces.rx.events.EventNewHistoryData(nowTs, true))
                                    activePlugin.activeOverview.overviewBus.send(app.aaps.core.interfaces.rx.events.EventUpdateOverviewIobCob("WizardDialog"))
                                    rxBus.send(app.aaps.core.interfaces.rx.events.EventRefreshOverview("WizardDialog", now = true))
                                    if (isAdded) dismiss()
                                }, { e ->
                                    fabricPrivacy.logException(e)
                                    appSaver.dispose()
                                    if (isAdded) dismiss()
                                })
                        } else {
                            rxBus.send(app.aaps.core.interfaces.rx.events.EventNewHistoryData(nowTs, true))
                            activePlugin.activeOverview.overviewBus.send(app.aaps.core.interfaces.rx.events.EventUpdateOverviewIobCob("WizardDialog"))
                            rxBus.send(app.aaps.core.interfaces.rx.events.EventRefreshOverview("WizardDialog", now = true))
                            if (isAdded) dismiss()
                        }
                    }

                    if (carbsToRecord > 0) {
                        val carbTs = (parsedCustomPastTs ?: baseNowMs) + carbTimeVal * 60_000L
                        val detailedCarbInfo = app.aaps.core.interfaces.pump.DetailedBolusInfo().also {
                            it.eventType = app.aaps.core.data.model.TE.Type.CORRECTION_BOLUS
                            it.carbs = carbsToRecord.toDouble()
                            it.context = context
                            it.notes = binding.notesLayout.notes.text.toString()
                            it.carbsTimestamp = carbTs
                        }
                        commandQueue.bolus(detailedCarbInfo, object : app.aaps.core.interfaces.queue.Callback() {
                            override fun run() {
                                rxBus.send(app.aaps.core.interfaces.rx.events.EventNewHistoryData(carbTs, true))
                                saveBolusesAndDismiss()
                            }
                        })
                    } else {
                        saveBolusesAndDismiss()
                    }
                }

                val hostActivity = activity
                if (hostActivity != null && !hostActivity.isFinishing && confirmLines.isNotEmpty()) {
                    app.aaps.core.ui.dialogs.OKDialog.showConfirmation(
                        hostActivity,
                        rh.gs(app.aaps.core.ui.R.string.bolus),
                        HtmlHelper.fromHtml(com.google.common.base.Joiner.on("<br/>").join(confirmLines)),
                        { executeAfterConfirm() },
                        { okClicked = false }
                    )
                } else {
                    executeAfterConfirm()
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

        fun applyCrispInfoIcon(btn: android.widget.Button) {
            val iconColor = btn.currentTextColor
            val sizePx = rh.dpToPx(20)
            val drawable = object : android.graphics.drawable.Drawable() {
                private val strokePaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                    color = iconColor
                    style = android.graphics.Paint.Style.STROKE
                    strokeWidth = rh.dpToPx(1.5f).toFloat()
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
                override fun setColorFilter(cf: android.graphics.ColorFilter?) { strokePaint.colorFilter = cf; fillPaint.colorFilter = cf }
                @Deprecated("Deprecated in Java")
                override fun getOpacity(): Int = android.graphics.PixelFormat.TRANSLUCENT
            }.apply { setBounds(0, 0, sizePx, sizePx) }

            btn.text = ""
            btn.gravity = android.view.Gravity.CENTER
            val hPad = ((btn.layoutParams?.width?.takeIf { it > sizePx } ?: rh.dpToPx(36)) - sizePx) / 2
            btn.setPadding(hPad.coerceAtLeast(0), 0, 0, 0)
            btn.setCompoundDrawables(drawable, null, null, null)
        }

        applyCrispInfoIcon(binding.btnMdiHelp)
        applyCrispInfoIcon(binding.btnAlarmHelp)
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
                val parsed = SafeParse.stringToDouble(raw)
                singleManualEdited = true
                singleUltraUnits = floorToHalf(parsed.coerceIn(0.0, 50.0))
                recordMixOrder("Ultra-Rapid", singleUltraUnits)
                if (parsed < 0.0 || parsed > 50.0) {
                    isUpdatingPickers = true
                    binding.singleUltraPicker.value = singleUltraUnits
                    isUpdatingPickers = false
                }
                calculateInsulin()
            }
        }

        binding.modeSingleBtn.text = "Single"
        binding.modeSplitBtn.text = "Split"
        binding.speedFastBtn.text = "Ultra-Rapid"
        binding.speedNormalBtn.text = "Rapid"
        binding.speedSlowBtn.text = "Regular"
        binding.cbRegisterSplitAlarm.text = "Set Split Alarms"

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
        if (speedBtnParent != null && speedMixBtn == null) {
            val mixBtn = android.widget.Button(requireContext(), null, 0, android.R.style.Widget_Material_Button_Borderless).apply {
                text = "Mix"
                textSize = 14f
                setTextColor(binding.speedSlowBtn.currentTextColor)
                background = binding.speedSlowBtn.background?.constantState?.newDrawable()?.mutate()
                minWidth = 0
                minimumWidth = 0
                setPadding(rh.dpToPx(4), rh.dpToPx(4), rh.dpToPx(4), rh.dpToPx(4))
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
            speedBtnParent.addView(mixBtn, slowIdx + 1)
            speedMixBtn = mixBtn
        }

        // Ultra-Rapid / Rapid / Regular の3列横並びグリッドを構築
        if (threeColGrid == null) {
            (binding.singleUltraPicker.parent as? ViewGroup)?.removeView(binding.singleUltraPicker)
            binding.singleRatioControls.removeAllViews()

            val rapidPicker = app.aaps.core.ui.elements.NumberPicker(requireContext())
            val regPicker = app.aaps.core.ui.elements.NumberPicker(requireContext())

            val rapidWatcher = object : TextWatcher {
                override fun afterTextChanged(s: Editable) {}
                override fun beforeTextChanged(s: CharSequence, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence, start: Int, before: Int, count: Int) {
                    if (isUpdatingPickers) return
                    val raw = s.toString().trim()
                    if (raw.isEmpty() || raw == "." || raw == "-") return
                    val parsed = SafeParse.stringToDouble(raw)
                    singleManualEdited = true
                    singleRapidUnits = floorToHalf(parsed.coerceIn(0.0, 50.0))
                    recordMixOrder("Rapid", singleRapidUnits)
                    if (parsed < 0.0 || parsed > 50.0) {
                        isUpdatingPickers = true
                        rapidPicker.value = singleRapidUnits
                        isUpdatingPickers = false
                    }
                    calculateInsulin()
                }
            }

            val regWatcher = object : TextWatcher {
                override fun afterTextChanged(s: Editable) {}
                override fun beforeTextChanged(s: CharSequence, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence, start: Int, before: Int, count: Int) {
                    if (isUpdatingPickers) return
                    val raw = s.toString().trim()
                    if (raw.isEmpty() || raw == "." || raw == "-") return
                    val parsed = SafeParse.stringToDouble(raw)
                    singleManualEdited = true
                    singleRegularUnits = floorToHalf(parsed.coerceIn(0.0, 50.0))
                    recordMixOrder("Regular", singleRegularUnits)
                    if (parsed < 0.0 || parsed > 50.0) {
                        isUpdatingPickers = true
                        regPicker.value = singleRegularUnits
                        isUpdatingPickers = false
                    }
                    calculateInsulin()
                }
            }

            rapidPicker.setParams(0.0, 0.0, 50.0, penStep, DecimalFormat("0.0"), true, binding.okcancel.ok, rapidWatcher)
            regPicker.setParams(0.0, 0.0, 50.0, penStep, DecimalFormat("0.0"), true, binding.okcancel.ok, regWatcher)

            val grid = android.widget.LinearLayout(requireContext()).apply {
                orientation = android.widget.LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER
                layoutParams = android.widget.LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = rh.dpToPx(6) }

                fun createCol(title: String, picker: app.aaps.core.ui.elements.NumberPicker): android.widget.LinearLayout {
                    return android.widget.LinearLayout(requireContext()).apply {
                        orientation = android.widget.LinearLayout.VERTICAL
                        gravity = android.view.Gravity.CENTER_HORIZONTAL
                        layoutParams = android.widget.LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f)
                        val tv = android.widget.TextView(requireContext()).apply {
                            text = title
                            setTextColor(binding.singleResultText.currentTextColor)
                            textSize = 12f
                            gravity = android.view.Gravity.CENTER
                        }
                        addView(tv)
                        addView(picker, android.widget.LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                    }
                }
                addView(createCol("Ultra-Rapid", binding.singleUltraPicker))
                addView(createCol("Rapid", rapidPicker))
                addView(createCol("Regular", regPicker))
            }

            binding.singleRatioControls.addView(grid)
            threeColGrid = grid
            singleRapidPicker = rapidPicker
            singleRegularPicker = regPicker
        }

        binding.btnSplitTimesToggle.setOnClickListener {
            if (splitCount == 2) {
                splitCount = 3
            } else {
                splitCount = 2
                splitUnits3 = 0.0
            }
            splitManualUnitsEdited = false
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
            splitManualUnitsEdited = true
            splitUnits1 = floorToHalf(newVal.coerceIn(0.0, 50.0))
            calculateInsulin()
        }
        fun applySplitU2(newVal: Double) {
            splitManualUnitsEdited = true
            splitUnits2 = floorToHalf(newVal.coerceIn(0.0, 50.0))
            calculateInsulin()
        }
        fun applySplitU3(newVal: Double) {
            if (splitCount != 3) return
            splitManualUnitsEdited = true
            splitUnits3 = floorToHalf(newVal.coerceIn(0.0, 50.0))
            calculateInsulin()
        }

        val u1Watcher = object : TextWatcher {
            override fun afterTextChanged(s: Editable) {}
            override fun beforeTextChanged(s: CharSequence, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence, start: Int, before: Int, count: Int) {
                if (isUpdatingPickers) return
                val raw = s.toString().trim()
                if (raw.isEmpty() || raw == "." || raw == "-") return
                val parsed = SafeParse.stringToDouble(raw)
                applySplitU1(parsed)
                if (parsed < 0.0 || parsed > 50.0) {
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
                val parsed = SafeParse.stringToDouble(raw)
                applySplitU2(parsed)
                if (parsed < 0.0 || parsed > 50.0) {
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
                val parsed = SafeParse.stringToDouble(raw)
                applySplitU3(parsed)
                if (parsed < 0.0 || parsed > 50.0) {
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

        fun enableDirectInput(picker: app.aaps.core.ui.elements.NumberPicker, mixTypeKey: String? = null) {
            val editText = picker.findViewById<android.widget.EditText>(picker.editTextId)
            if (editText != null) {
                editText.imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_DONE
                editText.addTextChangedListener(object : TextWatcher {
                    override fun afterTextChanged(s: Editable) {
                        if (s.isEmpty() && !editText.hasFocus()) {
                            editText.setText("0.0")
                        }
                    }
                    override fun beforeTextChanged(s: CharSequence, start: Int, count: Int, after: Int) {}
                    override fun onTextChanged(s: CharSequence, start: Int, before: Int, count: Int) {}
                })
                if (mixTypeKey != null) {
                    editText.setOnLongClickListener {
                        singleManualEdited = true
                        isUpdatingPickers = true
                        picker.value = 0.0
                        when (mixTypeKey) {
                            "Ultra-Rapid" -> singleUltraUnits = 0.0
                            "Rapid" -> singleRapidUnits = 0.0
                            "Regular" -> singleRegularUnits = 0.0
                        }
                        recordMixOrder(mixTypeKey, 0.0)
                        isUpdatingPickers = false
                        calculateInsulin()
                        ToastUtils.okToast(ctx, "$mixTypeKey を 0.0U にリセットしました")
                        true
                    }
                }
                editText.setOnEditorActionListener { v, actionId, event ->
                    val isConfirm = actionId == android.view.inputmethod.EditorInfo.IME_ACTION_DONE ||
                        actionId == android.view.inputmethod.EditorInfo.IME_ACTION_NEXT ||
                        actionId == android.view.inputmethod.EditorInfo.IME_ACTION_UNSPECIFIED ||
                        (event != null && event.keyCode == android.view.KeyEvent.KEYCODE_ENTER && event.action == android.view.KeyEvent.ACTION_DOWN)
                    if (isConfirm && v is android.widget.EditText) {
                        val imm = v.context.getSystemService(Context.INPUT_METHOD_SERVICE) as? android.view.inputmethod.InputMethodManager
                        imm?.hideSoftInputFromWindow(v.windowToken, 0)
                        v.clearFocus()
                        true
                    } else {
                        false
                    }
                }
                val originalListener = editText.onFocusChangeListener
                editText.setOnFocusChangeListener { v, hasFocus ->
                    if (!hasFocus && v is android.widget.EditText) {
                        val parsed = SafeParse.stringToDouble(v.text.toString().trim())
                        picker.value = parsed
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
                            dialog?.currentFocus?.clearFocus()
                            if (editText.hasFocus()) editText.clearFocus()
                            false
                        }
                    }
                }
            }
        }

        // Time (HH:MM)（xDrip+形式: 1234 -> 12:34、空欄時は現在時刻扱い）行をmdiHybridPanel下部に追加
        if (wizardCustomTimeEditText == null) {
            val timeEt = android.widget.EditText(requireContext()).apply {
                hint = "Now (HH:MM)"
                setTextColor(binding.singleResultText.currentTextColor)
                setHintTextColor(android.graphics.Color.GRAY)
                textSize = 16f
                gravity = android.view.Gravity.CENTER
                inputType = android.text.InputType.TYPE_CLASS_NUMBER
                keyListener = android.text.method.DigitsKeyListener.getInstance("0123456789:")
                imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_DONE
                filters = arrayOf(android.text.InputFilter.LengthFilter(5))
                setSelectAllOnFocus(true)
                layoutParams = android.widget.LinearLayout.LayoutParams(rh.dpToPx(130), rh.dpToPx(40))
            }
            attachXdripTimeFormatter(timeEt)

            val offsetRow = android.widget.LinearLayout(requireContext()).apply {
                orientation = android.widget.LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
                layoutParams = android.widget.LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = rh.dpToPx(6) }
                val lbl = android.widget.TextView(requireContext()).apply {
                    text = "Time (HH:MM)"
                    setTextColor(binding.singleResultText.currentTextColor)
                    textSize = 15f
                    val clockDrawable = androidx.core.content.ContextCompat.getDrawable(requireContext(), android.R.drawable.ic_lock_idle_alarm)?.mutate()
                    clockDrawable?.setTint(binding.singleResultText.currentTextColor)
                    clockDrawable?.setBounds(0, 0, rh.dpToPx(18), rh.dpToPx(18))
                    setCompoundDrawables(clockDrawable, null, null, null)
                    compoundDrawablePadding = rh.dpToPx(6)
                    layoutParams = android.widget.LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f).apply {
                        marginEnd = rh.dpToPx(8)
                    }
                }
                addView(lbl)
                addView(timeEt)
            }
            binding.mdiHybridPanel.addView(offsetRow)
            wizardCustomTimeEditText = timeEt
        }

        listOfNotNull(
            binding.bgInput,
            binding.carbsInput,
            binding.correctionInput,
            binding.carbTimeInput,
            binding.splitU1Picker,
            binding.splitU2Picker,
            binding.splitU3Picker,
            binding.splitT2Picker,
            binding.splitT3Picker
        ).forEach { enableDirectInput(it) }
        enableDirectInput(binding.singleUltraPicker, "Ultra-Rapid")
        singleRapidPicker?.let { enableDirectInput(it, "Rapid") }
        singleRegularPicker?.let { enableDirectInput(it, "Regular") }

        // Splitモード内の日本語ラベルをすべて英語に統一（Delayの単位表記を省きヘルプで案内・ⓘヘルプダイアログは日本語のまま保持）
        fun localizeSplitLabelsToEnglish(v: View) {
            if (v is android.widget.TextView) {
                val txt = v.text?.toString()?.trim() ?: ""
                when {
                    txt == "種類" || txt.startsWith("種類") -> v.text = "Type"
                    txt == "単位" || txt.startsWith("単位") -> v.text = "Units"
                    txt.startsWith("時間") -> v.text = "Delay"
                    txt == "今" || txt.contains("今") || txt == "0分" -> v.text = "Now"
                }
                if (v.parent !is app.aaps.core.ui.elements.NumberPicker) {
                    v.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 14f)
                }
            }
            if (v is ViewGroup) for (i in 0 until v.childCount) localizeSplitLabelsToEnglish(v.getChildAt(i))
        }
        localizeSplitLabelsToEnglish(binding.mdiHybridPanel)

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
        speedMixBtn = null
        threeColGrid = null
        singleRapidPicker = null
        singleRegularPicker = null
        wizardCustomTimeEditText = null
        _binding = null
    }

    private fun attachXdripTimeFormatter(editText: android.widget.EditText) {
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
                        digits.length >= 3 -> "${digits.substring(0, 2)}:${digits.substring(2)}"
                        digits.length == 2 && prevDigits.length < 2 -> "$digits:"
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
        fun finalizeAndValidateTimeInput(v: android.widget.EditText) {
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
            if (!hasFocus && v is android.widget.EditText) {
                finalizeAndValidateTimeInput(v)
            } else if (hasFocus && v is android.widget.EditText) {
                v.post { v.selectAll() }
            }
        }
        editText.setOnEditorActionListener { v, actionId, event ->
            val isConfirm = actionId == android.view.inputmethod.EditorInfo.IME_ACTION_DONE ||
                actionId == android.view.inputmethod.EditorInfo.IME_ACTION_NEXT ||
                actionId == android.view.inputmethod.EditorInfo.IME_ACTION_UNSPECIFIED ||
                (event != null && event.keyCode == android.view.KeyEvent.KEYCODE_ENTER && event.action == android.view.KeyEvent.ACTION_DOWN)
            if (isConfirm && v is android.widget.EditText) {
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
            // +1分〜+6時間先は明確な未来時刻としてエラー、それ以上先（例：昼に前夜23:50入力）のみ前日扱い
            if (candidate - nowMs <= 6 * 3600_000L) return null
            cal.add(java.util.Calendar.DAY_OF_YEAR, -1)
            candidate = cal.timeInMillis
        }
        val diffMins = (nowMs - candidate) / 60_000L
        return if (diffMins in 0..1080) candidate else null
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

            singleManualEdited = false
            splitManualUnitsEdited = false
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
        val helpHtml = """
            <b>【Single（1回打ち・0.5U刻み）】</b><br/>
            ・<b>Ultra-Rapid（超々速効100%）</b>／<b>Rapid（超速効100%）</b>／<b>Regular（速効100%）</b>／<b>Mix（3種類混合配分）</b>を選択できます。<br/>
            ・Mix選択時は「−/＋」または数値タップ（<code>.5</code>入力対応）で3種類の単位を自由に配分でき、<b>入力した順番通りに -1分、-2分、-3分 と過去方向へ1分ずつずらして記録</b>されます（入力欄を<b>長押し</b>するとその項目のみ <code>0.0</code> にリセットして順番履歴から除外）。<br/><br/>
            <b>【Split（分割打ち・2〜3回分割）】</b><br/>
            ・Typeボタンをタップするごとに <b>Ultra-Rapid → Rapid → Regular</b> が切り替わります。<br/>
            ・Units（単位）・Delay（分後）は直接入力可能で、<b>Set Split Alarms</b> をONにすると確認ダイアログ確定時に2回目以降の時計アラームを登録します。<br/>
            ・食後の後打ちをしたい場合は、1回目を <code>0.0U</code> にして2回目に単位数と Delay を設定すると、食事だけ先に記録して指定時間後にアラームを鳴らせます（鳴動後は INSULIN 画面から手動で入力してください）。<br/><br/>
            <b>【Time (HH:MM)（xDrip+形式 24時間時刻入力・時計アイコン）】</b><br/>
            ・<b>空欄（Now）</b>：インスリンは確定時刻の <b>1分前（-1分）</b>、カーボは現在時刻で保存します。<br/>
            ・<b>時刻入力（例：1234 → 12:34、930 → 09:30）</b>：過去の打ち忘れ・食事を遡って記録できます（日またぎ前日入力対応・未来時刻は入力不可）。指定時刻の <b>1分前（-1分）</b> でインスリン、指定時刻でカーボを保存します。
        """.trimIndent()
        androidx.appcompat.app.AlertDialog.Builder(requireContext())
            .setTitle("インスリン配分・分割打ちガイド")
            .setMessage(HtmlHelper.fromHtml(helpHtml))
            .setPositiveButton(android.R.string.ok, null)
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
            if (!picker.hasFocus() && (editText == null || !editText.hasFocus())) {
                picker.value = v
            }
        }

        isUpdatingPickers = true
        try {
            if (!isSplitMode) {
                binding.speedFastBtn.alpha = if (singleSpeedMode == 0) 1.0f else 0.45f
                binding.speedNormalBtn.alpha = if (singleSpeedMode == 1) 1.0f else 0.45f
                binding.speedSlowBtn.alpha = if (singleSpeedMode == 2) 1.0f else 0.45f
                speedMixBtn?.alpha = if (singleSpeedMode == 3) 1.0f else 0.45f

                binding.singleRatioControls.visibility = View.VISIBLE
                val isMix = (singleSpeedMode == 3)
                listOfNotNull(binding.singleUltraPicker, singleRapidPicker, singleRegularPicker).forEach { p ->
                    p.isEnabled = isMix
                    p.alpha = if (isMix) 1.0f else 0.55f
                }

                if (totalPen <= 0.0) {
                    singleUltraUnits = 0.0
                    singleRapidUnits = 0.0
                    singleRegularUnits = 0.0
                    setPickerValueIfNotFocused(binding.singleUltraPicker, 0.0)
                    singleRapidPicker?.let { setPickerValueIfNotFocused(it, 0.0) }
                    singleRegularPicker?.let { setPickerValueIfNotFocused(it, 0.0) }
                    binding.singleResultText.text = when (singleSpeedMode) {
                        0 -> "Single: Ultra-Rapid 100%"
                        1 -> "Single: Rapid 100%"
                        2 -> "Single: Regular 100%"
                        else -> "Single: Mix (Ultra-Rapid / Rapid / Regular)"
                    }
                    scheduledSplitSteps = emptyList()
                    return
                }

                when (singleSpeedMode) {
                    0 -> {
                        singleUltraUnits = totalPen
                        singleRapidUnits = 0.0
                        singleRegularUnits = 0.0
                        setPickerValueIfNotFocused(binding.singleUltraPicker, totalPen)
                        singleRapidPicker?.let { setPickerValueIfNotFocused(it, 0.0) }
                        singleRegularPicker?.let { setPickerValueIfNotFocused(it, 0.0) }
                        binding.singleResultText.text = "Single: Ultra-Rapid ${decimalFormatter.to1Decimal(totalPen)}U"
                    }
                    1 -> {
                        singleUltraUnits = 0.0
                        singleRapidUnits = totalPen
                        singleRegularUnits = 0.0
                        setPickerValueIfNotFocused(binding.singleUltraPicker, 0.0)
                        singleRapidPicker?.let { setPickerValueIfNotFocused(it, totalPen) }
                        singleRegularPicker?.let { setPickerValueIfNotFocused(it, 0.0) }
                        binding.singleResultText.text = "Single: Rapid ${decimalFormatter.to1Decimal(totalPen)}U"
                    }
                    2 -> {
                        singleUltraUnits = 0.0
                        singleRapidUnits = 0.0
                        singleRegularUnits = totalPen
                        setPickerValueIfNotFocused(binding.singleUltraPicker, 0.0)
                        singleRapidPicker?.let { setPickerValueIfNotFocused(it, 0.0) }
                        singleRegularPicker?.let { setPickerValueIfNotFocused(it, totalPen) }
                        binding.singleResultText.text = "Single: Regular ${decimalFormatter.to1Decimal(totalPen)}U"
                    }
                    else -> {
                        if (!singleManualEdited) {
                            singleUltraUnits = floorToHalf(totalPen * 0.5).coerceIn(0.0, totalPen)
                            singleRapidUnits = floorToHalf((totalPen - singleUltraUnits).coerceAtLeast(0.0))
                            singleRegularUnits = 0.0
                            mixInputOrder.clear()
                            recordMixOrder("Ultra-Rapid", singleUltraUnits)
                            recordMixOrder("Rapid", singleRapidUnits)
                            recordMixOrder("Regular", singleRegularUnits)
                        } else {
                            singleUltraUnits = floorToHalf(singleUltraUnits.coerceIn(0.0, 50.0))
                            singleRapidUnits = floorToHalf(singleRapidUnits.coerceIn(0.0, 50.0))
                            singleRegularUnits = floorToHalf(singleRegularUnits.coerceIn(0.0, 50.0))
                            recordMixOrder("Ultra-Rapid", singleUltraUnits)
                            recordMixOrder("Rapid", singleRapidUnits)
                            recordMixOrder("Regular", singleRegularUnits)
                        }
                        val mixSum = floorToHalf(singleUltraUnits + singleRapidUnits + singleRegularUnits)
                        setPickerValueIfNotFocused(binding.singleUltraPicker, singleUltraUnits)
                        singleRapidPicker?.let { setPickerValueIfNotFocused(it, singleRapidUnits) }
                        singleRegularPicker?.let { setPickerValueIfNotFocused(it, singleRegularUnits) }
                        binding.singleResultText.text =
                            "Mix: Ultra-Rapid ${decimalFormatter.to1Decimal(singleUltraUnits)}U + Rapid ${decimalFormatter.to1Decimal(singleRapidUnits)}U + Regular ${decimalFormatter.to1Decimal(singleRegularUnits)}U = ${decimalFormatter.to1Decimal(mixSum)}U"
                    }
                }
                scheduledSplitSteps = emptyList()
            } else {
                fun typeLabel(t: Int): String = when (t) {
                    0 -> "Ultra-Rapid"
                    1 -> "Rapid"
                    else -> "Regular"
                }
                val is3 = (splitCount == 3)
                binding.btnSplitTimesToggle.text = "${splitCount}x Split"
                binding.btnSplitType1.text = "1:${typeLabel(split1Type)}"
                binding.btnSplitType2.text = "2:${typeLabel(split2Type)}"
                binding.btnSplitType3.text = if (is3) "3:${typeLabel(split3Type)}" else "3:(None)"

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
                binding.splitTotalSummary.text = "Total: ${decimalFormatter.to1Decimal(sumUnits)}U (Target: ${decimalFormatter.to1Decimal(totalPen)}U)"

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

    private fun setSplitBolusAlarms(steps: List<SplitStep>, baseOffsetMinutes: Int = 0) {
        if (steps.isEmpty()) return
        try {
            val grouped = steps.groupBy { it.delayMinutes }.toSortedMap()
            val times = mutableListOf<String>()
            val mainHandler = Handler(android.os.Looper.getMainLooper())
            var alarmIndex = 0
            grouped.forEach { (delayMins, groupSteps) ->
                val effectiveDelay = delayMins + baseOffsetMinutes
                if (effectiveDelay <= 0) return@forEach

                val cal = java.util.Calendar.getInstance()
                cal.add(java.util.Calendar.MINUTE, effectiveDelay)
                val hour = cal.get(java.util.Calendar.HOUR_OF_DAY)
                val minute = cal.get(java.util.Calendar.MINUTE)
                val label = if (groupSteps.size == 1) {
                    val s = groupSteps[0]
                    "[Split #${s.stepNumber}] ${s.insulinType} ${decimalFormatter.to1Decimal(s.units)}U"
                } else {
                    val stepNums = groupSteps.joinToString("+") { "${it.stepNumber}" }
                    val details = groupSteps.joinToString(" + ") { "${it.insulinType} ${decimalFormatter.to1Decimal(it.units)}U" }
                    val sumU = groupSteps.sumOf { it.units }
                    "[Split #${stepNums}] ${details} (Total ${decimalFormatter.to1Decimal(sumU)}U)"
                }
                times.add("${String.format("%02d:%02d", hour, minute)} (${label})")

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
                        aapsLogger.error(LTag.APS, "Failed to set split alarm for delay $effectiveDelay", e)
                    }
                }
                if (alarmIndex == 0) {
                    launchAlarm.run()
                } else {
                    mainHandler.postDelayed(launchAlarm, alarmIndex * 1200L)
                }
                alarmIndex++
            }
            if (times.isNotEmpty()) {
                ToastUtils.okToast(ctx, "Alarms set: ${times.joinToString(" / ")}")
            }
        } catch (e: Exception) {
            ToastUtils.errorToast(ctx, "Failed to set alarms: ${e.message}")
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
