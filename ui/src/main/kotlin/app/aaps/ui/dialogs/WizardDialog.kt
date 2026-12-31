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
    @Inject lateinit var quickWizard: app.aaps.core.objects.wizard.QuickWizard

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
    private var selectedBolusSite: String = ""
    private var siteSectionContainer: android.widget.LinearLayout? = null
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

        // [QW] QuickWizard 呼び出しボタンを OK/Cancel 行の左端に配置
        val okCancelRow = binding.okcancel.cancel.parent as? ViewGroup
        if (okCancelRow != null && okCancelRow.findViewWithTag<View>("wizard_qw_btn") == null) {
            val qwBtn = com.google.android.material.button.MaterialButton(
                requireContext(),
                null,
                com.google.android.material.R.attr.materialButtonOutlinedStyle
            ).apply {
                tag = "wizard_qw_btn"
                text = "QW"
                setTextColor(binding.okcancel.ok.currentTextColor)
                strokeWidth = 0
                setPadding(rh.dpToPx(12), 0, rh.dpToPx(12), 0)
                setOnClickListener {
                    showQuickWizardPickerDialog()
                }
            }
            val spacer = View(requireContext()).apply {
                layoutParams = android.widget.LinearLayout.LayoutParams(0, 0, 1f)
            }
            okCancelRow.addView(qwBtn, 0)
            okCancelRow.addView(spacer, 1)
        }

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
                val parsedCustomPastTs: Long? = null
                val timeOffsetVal = 0
                val carbsToRecord = SafeParse.stringToInt(binding.carbsInput.text)
                val singleFollowupCb = binding.singleModeContainer.findViewWithTag<android.widget.CheckBox>("single_followup_alarm_cb")
                val singleFollowupMins = SafeParse.stringToInt(wizardCustomTimeEditText?.text?.toString() ?: "60").coerceIn(5, 480)
                val hasSingleFollowupAlarm = !capturedSplitMode && (singleFollowupCb?.isChecked == true) && singleFollowupMins > 0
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

                // 確認ダイアログ表示内容（ブロック別に整理して視認性向上）
                val insulinLines = mutableListOf<String>()
                if (calcLyumjev > 0.0) {
                    insulinLines.add("Ultra-Rapid : " + "${decimalFormatter.to1Decimal(calcLyumjev)} U".formatColor(context, rh, app.aaps.core.ui.R.attr.bolusColor))
                }
                if (calcNovoRapid > 0.0) {
                    insulinLines.add("Rapid : " + "${decimalFormatter.to1Decimal(calcNovoRapid)} U".formatColor(context, rh, app.aaps.core.ui.R.attr.bolusColor))
                }
                if (calcHumulinR > 0.0) {
                    insulinLines.add("Regular : " + "${decimalFormatter.to1Decimal(calcHumulinR)} U".formatColor(context, rh, app.aaps.core.ui.R.attr.bolusColor))
                }

                val capturedSite = selectedBolusSite
                val hasImmediateInsulin = (calcLyumjev + calcNovoRapid + calcHumulinR) > 0.0
                val effectiveSiteTag = if (hasImmediateInsulin && capturedSite.isNotBlank()) " [Site: $capturedSite]" else ""
                if (hasImmediateInsulin && capturedSite.isNotBlank()) {
                    insulinLines.add("Site : " + capturedSite.formatColor(context, rh, app.aaps.core.ui.R.attr.infoColor))
                }

                val extraLines = mutableListOf<String>()
                if (carbsToRecord > 0) {
                    extraLines.add("Carbs : " + "${carbsToRecord} g".formatColor(context, rh, app.aaps.core.ui.R.attr.carbsColor))
                }
                val previewEventTs = parsedCustomPastTs ?: System.currentTimeMillis()
                if (parsedCustomPastTs != null) {
                    extraLines.add(rh.gs(app.aaps.core.ui.R.string.time) + " : " + dateUtil.dateAndTimeString(previewEventTs))
                }
                if (hasSingleFollowupAlarm) {
                    val alarmTs = System.currentTimeMillis() + singleFollowupMins * 60_000L
                    val cal = java.util.Calendar.getInstance().apply { timeInMillis = alarmTs }
                    val hhmm = String.format("%02d:%02d", cal.get(java.util.Calendar.HOUR_OF_DAY), cal.get(java.util.Calendar.MINUTE))
                    extraLines.add("Alarm : $hhmm (+${singleFollowupMins}m)".formatColor(context, rh, app.aaps.core.ui.R.attr.infoColor))
                }
                if (hasSplitAlarms) {
                    val baseForAlarm = System.currentTimeMillis()
                    scheduledSplitSteps.forEach { step ->
                        val alarmTs = baseForAlarm + step.delayMinutes * 60_000L
                        val cal = java.util.Calendar.getInstance().apply { timeInMillis = alarmTs }
                        val hhmm = String.format("%02d:%02d", cal.get(java.util.Calendar.HOUR_OF_DAY), cal.get(java.util.Calendar.MINUTE))
                        extraLines.add("Alarm #${step.stepNumber} (${step.insulinType} ${decimalFormatter.to1Decimal(step.units)}U) : $hhmm (+${step.delayMinutes}m)".formatColor(context, rh, app.aaps.core.ui.R.attr.infoColor))
                    }
                }

                val actualSum = if (!capturedSplitMode) {
                    floorToHalf(calcLyumjev + calcNovoRapid + calcHumulinR)
                } else {
                    floorToHalf(capturedU1 + capturedU2 + (if (capturedCount == 3) capturedU3 else 0.0))
                }
                val diff = actualSum - capturedTotalPen
                val warnLine = if (abs(diff) >= 0.01) {
                    val diffLabel = if (diff > 0) {
                        "Exceeds target (${decimalFormatter.to1Decimal(capturedTotalPen)}U) by ${decimalFormatter.to1Decimal(diff)}U"
                    } else {
                        "Below target (${decimalFormatter.to1Decimal(capturedTotalPen)}U) by ${decimalFormatter.to1Decimal(-diff)}U"
                    }
                    "<font color='#FFB74D'>$diffLabel</font>"
                } else null

                val confirmBlocks = mutableListOf<String>()
                if (insulinLines.isNotEmpty()) confirmBlocks.add(insulinLines.joinToString("<br/>"))
                if (extraLines.isNotEmpty()) confirmBlocks.add(extraLines.joinToString("<br/>"))
                if (warnLine != null) confirmBlocks.add(warnLine)
                val confirmLines = if (confirmBlocks.isNotEmpty()) listOf(confirmBlocks.joinToString("<br/><br/>")) else emptyList()

                val executeAfterConfirm = {
                    if (hasSingleFollowupAlarm) {
                        setSplitBolusAlarms(listOf(SplitStep(2, singleFollowupMins, "Follow-up Bolus", 0.0)), 0)
                    }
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

                  if (hasImmediateInsulin && capturedSite.isNotBlank()) {
                      val sitePrefs = ctx.getSharedPreferences("mdi_site_rotation_prefs", Context.MODE_PRIVATE)
                      val prevTs = sitePrefs.getLong("bolus_last_ts", 0L)
                      if (baseNowMs >= prevTs) {
                          sitePrefs.edit()
                              .putString("bolus_last_site", capturedSite)
                              .putLong("bolus_last_ts", baseNowMs)
                              .apply()
                      }
                  }

                  val mixGroupTag = if (orderedActive.size >= 2) " #mix_$baseNowMs" else ""
                  val saveList = mutableListOf<io.reactivex.rxjava3.core.Completable>()
                  for (typeKey in orderedActive) {
                      when (typeKey) {
                          "Ultra-Rapid" -> if (lyumjevNow > 0.0) {
                              val bsLyumjev = app.aaps.core.interfaces.pump.DetailedBolusInfo().apply {
                                  eventType = app.aaps.core.data.model.TE.Type.CORRECTION_BOLUS
                                  insulin = lyumjevNow
                                  context = this@WizardDialog.context
                                  notes = "Ultra-Rapid (MDI)$mixGroupTag$effectiveSiteTag"
                                  timestamp = timeForMixType("Ultra-Rapid")
                              }.createBolus().apply {
                                  icfg = app.aaps.core.data.model.ICfg(
                                      insulinLabel = "Ultra-Rapid",
                                      insulinEndTime = 5 * 3600_000L,
                                      peak = 45 * 60_000L
                                  )
                              }
                              saveList.add(
                                  persistenceLayer.insertOrUpdateBolus(
                                      bolus = bsLyumjev,
                                      action = app.aaps.core.data.ue.Action.BOLUS,
                                      source = app.aaps.core.data.ue.Sources.WizardDialog,
                                      note = "Ultra-Rapid ${decimalFormatter.to1Decimal(lyumjevNow)}U$effectiveSiteTag"
                                  ).ignoreElement()
                              )
                          }
                          "Rapid" -> if (novoRapidNow > 0.0) {
                              val bsNovoRapid = app.aaps.core.interfaces.pump.DetailedBolusInfo().apply {
                                  eventType = app.aaps.core.data.model.TE.Type.CORRECTION_BOLUS
                                  insulin = novoRapidNow
                                  context = this@WizardDialog.context
                                  notes = "Rapid (MDI)$mixGroupTag$effectiveSiteTag"
                                  timestamp = timeForMixType("Rapid")
                              }.createBolus().apply {
                                  icfg = app.aaps.core.data.model.ICfg(
                                      insulinLabel = "Rapid",
                                      insulinEndTime = 5 * 3600_000L,
                                      peak = 75 * 60_000L
                                  )
                              }
                              saveList.add(
                                  persistenceLayer.insertOrUpdateBolus(
                                      bolus = bsNovoRapid,
                                      action = app.aaps.core.data.ue.Action.BOLUS,
                                      source = app.aaps.core.data.ue.Sources.WizardDialog,
                                      note = "Rapid ${decimalFormatter.to1Decimal(novoRapidNow)}U$effectiveSiteTag"
                                  ).ignoreElement()
                              )
                          }
                          "Regular" -> if (humulinRNow > 0.0) {
                              val bsHumulinR = app.aaps.core.interfaces.pump.DetailedBolusInfo().apply {
                                  eventType = app.aaps.core.data.model.TE.Type.CORRECTION_BOLUS
                                  insulin = humulinRNow
                                  context = this@WizardDialog.context
                                  notes = "Regular (MDI)$mixGroupTag$effectiveSiteTag"
                                  timestamp = timeForMixType("Regular")
                              }.createBolus().apply {
                                  icfg = app.aaps.core.data.model.ICfg(
                                      insulinLabel = "Regular",
                                      insulinEndTime = 7 * 3600_000L,
                                      peak = 120 * 60_000L
                                  )
                              }
                              saveList.add(
                                  persistenceLayer.insertOrUpdateBolus(
                                      bolus = bsHumulinR,
                                      action = app.aaps.core.data.ue.Action.BOLUS,
                                      source = app.aaps.core.data.ue.Sources.WizardDialog,
                                      note = "Regular ${decimalFormatter.to1Decimal(humulinRNow)}U$effectiveSiteTag"
                                  ).ignoreElement()
                              )
                          }
                      }
                  }

                    val saveBolusesAndDismiss = {
                        if (saveList.isNotEmpty()) {
                            val appSaver = CompositeDisposable()
                            appSaver += io.reactivex.rxjava3.core.Completable.concat(saveList)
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
                        Runnable { executeAfterConfirm() },
                        Runnable { okClicked = false }
                    )
                } else {
                    okClicked = false
                    ToastUtils.warnToast(ctx, "No dose or carbs entered")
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
        binding.cbRegisterSplitAlarm.text = "Set Split Alarms"
        singleSpeedMode = 3

        // Singleモードは3種類自由入力（1種類のみ入力で単剤、複数入力でMix）に一本化するため速度切替ボタン行を非表示
        (binding.speedSlowBtn.parent as? ViewGroup)?.visibility = View.GONE
        binding.speedFastBtn.visibility = View.GONE
        binding.speedNormalBtn.visibility = View.GONE
        binding.speedSlowBtn.visibility = View.GONE
        binding.singleUltraPicker.setParams(0.0, 0.0, 50.0, penStep, DecimalFormat("0.0"), true, binding.okcancel.ok, singleUltraWatcher)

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
                          textSize = 13f
                          gravity = android.view.Gravity.CENTER
                          setPadding(rh.dpToPx(6), rh.dpToPx(6), rh.dpToPx(6), rh.dpToPx(6))
                          setOnClickListener {
                              dialog?.currentFocus?.clearFocus()
                              val pickerEt = picker.findViewById<android.widget.EditText>(picker.editTextId)
                              pickerEt?.clearFocus()

                              val targetTotal = floorToHalf(wizard?.calculatedTotalInsulin ?: 0.0)
                              val currentUltra = floorToHalf(binding.singleUltraPicker.value)
                              val currentRapid = floorToHalf(singleRapidPicker?.value ?: singleRapidUnits)
                              val currentRegular = floorToHalf(singleRegularPicker?.value ?: singleRegularUnits)
                              val otherSum = when (title) {
                                  "Ultra-Rapid" -> currentRapid + currentRegular
                                  "Rapid" -> currentUltra + currentRegular
                                  else -> currentUltra + currentRapid
                              }
                              val remaining = floorToHalf((targetTotal - otherSum).coerceIn(0.0, 50.0))
                              if (remaining <= 0.0) {
                                  ToastUtils.warnToast(ctx, "No remaining recommended insulin")
                                  return@setOnClickListener
                              }
                              singleManualEdited = true
                              isUpdatingPickers = true
                              when (title) {
                                  "Ultra-Rapid" -> singleUltraUnits = remaining
                                  "Rapid" -> singleRapidUnits = remaining
                                  else -> singleRegularUnits = remaining
                              }
                              picker.value = remaining
                              pickerEt?.setText(decimalFormatter.to1Decimal(remaining))
                              recordMixOrder(title, remaining)
                              isUpdatingPickers = false
                              calculateInsulin()
                              ToastUtils.okToast(ctx, "Set remaining ${decimalFormatter.to1Decimal(remaining)}U to $title")
                          }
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
            val alarmHelpHtml = "<b>Set Split Alarms</b> をONにした状態で【OK】を押すと、1回目の単位数のみ注入処理し、2回目・3回目の設定時刻のアラームを時計アプリへ自動登録します。<br/><br/>※低血糖時などで「今は打たずに先に食べる」場合は、1回目を <code>0.0U</code> にして【OK】を押すと注入せずアラームのみ登録できます。"
            androidx.appcompat.app.AlertDialog.Builder(requireContext())
                .setTitle("アラーム登録について")
                .setMessage(HtmlHelper.fromHtml(alarmHelpHtml))
                .setPositiveButton("Close", null)
                .show()
        }

        binding.profileList.onItemClickListener = AdapterView.OnItemClickListener { _, _, _, _ -> calculateInsulin() }

        disposable += rxBus
            .toObservable(EventAutosensCalculationFinished::class.java)
            .observeOn(aapsSchedulers.main)
            .subscribe({ calculateInsulin() }, fabricPrivacy::logException)

        fun enableDirectInput(picker: app.aaps.core.ui.elements.NumberPicker, mixTypeKey: String? = null, isUnitPicker: Boolean = (mixTypeKey != null)) {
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
                        ToastUtils.okToast(ctx, "Reset $mixTypeKey to 0.0U")
                        true

                    }
                }
                editText.setOnEditorActionListener { v, actionId, event ->
                    val isConfirm = actionId == android.view.inputmethod.EditorInfo.IME_ACTION_DONE ||
                        actionId == android.view.inputmethod.EditorInfo.IME_ACTION_NEXT ||
                        actionId == android.view.inputmethod.EditorInfo.IME_ACTION_UNSPECIFIED ||
                        (event != null && event.keyCode == android.view.KeyEvent.KEYCODE_ENTER && event.action == android.view.KeyEvent.ACTION_DOWN)
                    if (isConfirm && v is android.widget.EditText) {
                        if (isUnitPicker) {
                            val parsed = floorToHalf(SafeParse.stringToDouble(v.text.toString().trim()).coerceIn(0.0, 50.0))
                            val formatted = String.format(java.util.Locale.US, "%.1f", parsed)
                            if (v.text.toString() != formatted) v.setText(formatted)
                        }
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
                        if (isUnitPicker) {
                            val clamped = floorToHalf(parsed.coerceIn(0.0, 50.0))
                            val formatted = String.format(java.util.Locale.US, "%.1f", clamped)
                            if (v.text.toString() != formatted) v.setText(formatted)
                        }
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

      // Singleモード用：1回目投与後の「後打ちアラーム（未来の打ち忘れ予防）」行＋展開式プリセット行を追加
      if (wizardCustomTimeEditText == null) {
          val delayEt = android.widget.EditText(requireContext()).apply {
              hint = "45"
              setText("45")
              setTextColor(binding.singleResultText.currentTextColor)
              setHintTextColor(android.graphics.Color.GRAY)
              textSize = 15f
              gravity = android.view.Gravity.CENTER
              inputType = android.text.InputType.TYPE_CLASS_NUMBER
              imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_DONE
              filters = arrayOf(android.text.InputFilter.LengthFilter(3))
              setSelectAllOnFocus(true)
              isEnabled = false
              alpha = 0.5f
              layoutParams = android.widget.LinearLayout.LayoutParams(rh.dpToPx(64), rh.dpToPx(38))
              setOnFocusChangeListener { v, hasFocus ->
                  if (hasFocus && v is android.widget.EditText) {
                      v.post { v.selectAll() }
                  }
              }
              setOnTouchListener { v, event ->
                  if (event.action == android.view.MotionEvent.ACTION_UP && v is android.widget.EditText) {
                      v.post { v.selectAll() }
                  }
                  false
              }
          }
          val presetRow = android.widget.LinearLayout(requireContext()).apply {
              orientation = android.widget.LinearLayout.HORIZONTAL
              gravity = android.view.Gravity.CENTER
              visibility = View.GONE
              layoutParams = android.widget.LinearLayout.LayoutParams(
                  ViewGroup.LayoutParams.MATCH_PARENT,
                  ViewGroup.LayoutParams.WRAP_CONTENT
              ).apply { topMargin = rh.dpToPx(4) }

              listOf(60, 90, 120, 150).forEachIndexed { idx, mins ->
                  val btn = android.widget.Button(requireContext(), null, 0, android.R.style.Widget_Material_Button_Borderless).apply {
                      text = "+${mins}m"
                      textSize = 12f
                      setTextColor(binding.singleResultText.currentTextColor)
                      background = binding.modeSingleBtn.background?.constantState?.newDrawable()?.mutate()
                      minWidth = 0
                      minimumWidth = 0
                      minHeight = 0
                      minimumHeight = rh.dpToPx(32)
                      setPadding(rh.dpToPx(4), rh.dpToPx(2), rh.dpToPx(4), rh.dpToPx(2))
                      layoutParams = android.widget.LinearLayout.LayoutParams(
                          0,
                          ViewGroup.LayoutParams.WRAP_CONTENT,
                          1.0f
                      ).apply { if (idx > 0) marginStart = rh.dpToPx(6) }
                      setOnClickListener {
                          delayEt.setText(mins.toString())
                          delayEt.setSelection(delayEt.text.length)
                      }
                  }
                  addView(btn)
              }
          }
          val alarmCb = android.widget.CheckBox(requireContext()).apply {
              text = "Follow-up Alarm (min)"
              setTextColor(binding.singleResultText.currentTextColor)
              textSize = 14f
              tag = "single_followup_alarm_cb"
              layoutParams = android.widget.LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f)
              setOnCheckedChangeListener { _, isChecked ->
                  delayEt.isEnabled = isChecked
                  delayEt.alpha = if (isChecked) 1.0f else 0.5f
                  presetRow.visibility = if (isChecked) View.VISIBLE else View.GONE
                  if (isChecked) {
                      delayEt.post {
                          delayEt.requestFocus()
                          delayEt.selectAll()
                      }
                  }
                  calculateInsulin()
              }
          }
          val alarmRow = android.widget.LinearLayout(requireContext()).apply {
              orientation = android.widget.LinearLayout.HORIZONTAL
              gravity = android.view.Gravity.CENTER_VERTICAL
              layoutParams = android.widget.LinearLayout.LayoutParams(
                  ViewGroup.LayoutParams.MATCH_PARENT,
                  ViewGroup.LayoutParams.WRAP_CONTENT
              ).apply { topMargin = rh.dpToPx(6) }
              addView(alarmCb)
              addView(delayEt)
          }
          binding.singleModeContainer.addView(alarmRow)
          binding.singleModeContainer.addView(presetRow)
          wizardCustomTimeEditText = delayEt
      }

        listOfNotNull(
            binding.bgInput,
            binding.carbsInput,
            binding.correctionInput,
            binding.carbTimeInput,
            binding.splitT2Picker,
            binding.splitT3Picker
        ).forEach { enableDirectInput(it) }
        listOf(binding.splitU1Picker, binding.splitU2Picker, binding.splitU3Picker)
            .forEach { enableDirectInput(it, isUnitPicker = true) }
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

        // 注射部位（Site Rotation）自動提案＆ワンタップ選択パネルの構築
        if (siteSectionContainer == null) {
            val bolusCycle = listOf("Abdomen UL", "Abdomen LL", "Abdomen UR", "Abdomen LR", "Arm L", "Arm R")
            val allSites = listOf(
                "None",
                "Abdomen UL", "Abdomen LL", "Abdomen UR", "Abdomen LR",
                "Arm L", "Arm R",
                "Buttock L", "Buttock R",
                "Flank L", "Flank R",
                "Thigh L", "Thigh R"
            )
            val sitePrefs = ctx.getSharedPreferences("mdi_site_rotation_prefs", Context.MODE_PRIVATE)
            val lastSite = sitePrefs.getString("bolus_last_site", "") ?: ""
            val lastTs = sitePrefs.getLong("bolus_last_ts", 0L)
            val nextRecommended = if (lastSite.isBlank()) {
                bolusCycle.first()
            } else {
                val idx = bolusCycle.indexOf(lastSite)
                if (idx >= 0) bolusCycle[(idx + 1) % bolusCycle.size] else bolusCycle.first()
            }
            selectedBolusSite = nextRecommended

            fun formatElapsedShort(ts: Long): String {
                if (ts <= 0L) return ""
                val diffMins = ((System.currentTimeMillis() - ts) / 60_000L).coerceAtLeast(0L)
                return when {
                    diffMins < 60L -> "${diffMins}m ago"
                    diffMins < 1440L -> "${diffMins / 60L}h ago"
                    else -> "${diffMins / 1440L}d ago"
                }
            }

            val section = android.widget.LinearLayout(requireContext()).apply {
                orientation = android.widget.LinearLayout.VERTICAL
                setPadding(rh.dpToPx(6), rh.dpToPx(8), rh.dpToPx(6), rh.dpToPx(4))
                layoutParams = android.widget.LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = rh.dpToPx(6) }
            }
            val lastPart = if (lastSite.isNotBlank()) "$lastSite (${formatElapsedShort(lastTs)})" else "None"
            val infoTv = android.widget.TextView(requireContext()).apply {
                text = "Site | Last: $lastPart  →  Next: $nextRecommended"
                setTextColor(binding.singleResultText.currentTextColor)
                textSize = 12.5f
                setTypeface(null, android.graphics.Typeface.BOLD)
                layoutParams = android.widget.LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = rh.dpToPx(4) }
            }
            val chipsContainer = android.widget.LinearLayout(requireContext()).apply {
                orientation = android.widget.LinearLayout.VERTICAL
                layoutParams = android.widget.LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            }
            val customSiteEt = android.widget.EditText(requireContext()).apply {
                hint = "Custom..."
                setTextColor(android.graphics.Color.WHITE)
                setHintTextColor(android.graphics.Color.parseColor("#8899A6"))
                textSize = 12.5f
                isSingleLine = true
                maxLines = 1
                imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_DONE
                setPadding(rh.dpToPx(10), rh.dpToPx(5), rh.dpToPx(10), rh.dpToPx(5))
                layoutParams = android.widget.LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            val chipViews = LinkedHashMap<String, android.widget.TextView>()
            var isUpdatingSiteUi = false
            fun updateChipStyles() {
                val customTxt = customSiteEt.text?.toString()?.trim() ?: ""
                val isCustomActive = customTxt.isNotEmpty() && selectedBolusSite == customTxt
                for ((siteKey, tv) in chipViews) {
                    val actualKey = if (siteKey == "None") "" else siteKey
                    val isSel = if (siteKey == "None") {
                        selectedBolusSite.isEmpty() && !isCustomActive
                    } else {
                        !isCustomActive && (selectedBolusSite == actualKey)
                    }
                    val isRec = (siteKey == nextRecommended)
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
                    } else if (selectedBolusSite !in allSites) {
                        selectedBolusSite = ""
                    }
                    updateChipStyles()
                }
            })

            fun buildSiteChip(siteName: String, isGridCell: Boolean): android.widget.TextView {
                return android.widget.TextView(requireContext()).apply {
                    text = if (siteName == nextRecommended) "★$siteName" else siteName
                    textSize = 11.5f
                    isSingleLine = true
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                    setTypeface(null, android.graphics.Typeface.BOLD)
                    gravity = android.view.Gravity.CENTER
                    setPadding(rh.dpToPx(4), rh.dpToPx(6), rh.dpToPx(4), rh.dpToPx(6))
                    layoutParams = if (isGridCell) {
                        android.widget.LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    } else {
                        android.widget.LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                            setPadding(rh.dpToPx(14), rh.dpToPx(6), rh.dpToPx(14), rh.dpToPx(6))
                            marginEnd = rh.dpToPx(6)
                        }
                    }
                    setOnClickListener {
                        isUpdatingSiteUi = true
                        customSiteEt.setText("")
                        isUpdatingSiteUi = false
                        selectedBolusSite = if (siteName == "None") "" else siteName
                        updateChipStyles()
                    }
                }.also { chipViews[siteName] = it }
            }

            val gridRows = listOf(
                listOf("Abdomen UL", "Abdomen LL", "Abdomen UR", "Abdomen LR"),
                listOf("Arm L", "Arm R", "Buttock L", "Buttock R"),
                listOf("Flank L", "Flank R", "Thigh L", "Thigh R")
            )
            for (rowSites in gridRows) {
                val rowLl = android.widget.LinearLayout(requireContext()).apply {
                    orientation = android.widget.LinearLayout.HORIZONTAL
                    gravity = android.view.Gravity.CENTER_VERTICAL
                    layoutParams = android.widget.LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = rh.dpToPx(5) }
                }
                rowSites.forEachIndexed { colIdx, siteName ->
                    val chip = buildSiteChip(siteName, isGridCell = true)
                    if (colIdx < rowSites.lastIndex) {
                        (chip.layoutParams as android.widget.LinearLayout.LayoutParams).marginEnd = rh.dpToPx(5)
                    }
                    rowLl.addView(chip)
                }
                chipsContainer.addView(rowLl)
            }

            val bottomRow = android.widget.LinearLayout(requireContext()).apply {
                orientation = android.widget.LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
                layoutParams = android.widget.LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = rh.dpToPx(4) }
                addView(buildSiteChip("None", isGridCell = false))
                addView(customSiteEt)
            }
            chipsContainer.addView(bottomRow)

            updateChipStyles()
            section.addView(infoTv)
            section.addView(chipsContainer)
            binding.mdiHybridPanel.addView(section)
            siteSectionContainer = section
        }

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
        siteSectionContainer = null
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

          val manualInsulinSum = if (!isSplitMode) {
              floorToHalf(singleUltraUnits + singleRapidUnits + singleRegularUnits)
          } else {
              floorToHalf(splitUnits1 + splitUnits2 + (if (splitCount == 3) splitUnits3 else 0.0))
          }
          val singleAlarmChecked = binding.singleModeContainer.findViewWithTag<android.widget.CheckBox>("single_followup_alarm_cb")?.isChecked == true
          val hasAnyAction = wizard.calculatedTotalInsulin > 0.0 || carbsAfterConstraint > 0.0 || manualInsulinSum > 0.0 || singleAlarmChecked || binding.cbRegisterSplitAlarm.isChecked

          if (hasAnyAction) {
              val displayInsulin = if (wizard.calculatedTotalInsulin > 0.0) wizard.calculatedTotalInsulin else manualInsulinSum
              val insulinText =
                  if (displayInsulin > 0.0) rh.gs(app.aaps.core.ui.R.string.format_insulin_units, displayInsulin)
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
          <b>【画面の使い分け】</b><br/>
          ・<b>CALCULATE画面（本画面）</b>：これからの食事・追加打ちの計算と、<b>未来の打ち忘れ予防アラーム（Follow-up Alarm / Set Split Alarms）</b>の登録用です。<br/>
          ・<b>INSULIN画面</b>：過去の打ち忘れ（マイナス時間指定）や持効型（Lantus / Tresiba）の記録用です。<br/><br/>
          <b>【Single（1回打ち・0.5U刻み）】</b><br/>
          ・3種類（<b>Ultra-Rapid</b>／<b>Rapid</b>／<b>Regular</b>）すべて <code>0.0U</code> からスタートし、1種類の単剤打ちから複数種類の混合（Mix）打ちまで自由に配分できます（<code>.5</code>入力対応・整数確定時は自動で <code>.0</code> 表示）。<br/>
          ・各インスリン名の<b>ラベルをタップ</b>すると<b>残りの推奨インスリン量を一括セット</b>できます。入力欄を<b>長押し</b>するとその項目のみ <code>0.0U</code> にリセットし、保存順（-1分・-2分・-3分）の順番リストから外れます。<br/>
          ・1回目に複数種類を打ったあと2回目の打ち忘れを防ぎたい場合は、下部の<b>「Follow-up Alarm (min)」</b>にチェックを入れ、分数を直接入力またはプリセット（<code>+60m</code>〜<code>+150m</code>）で選ぶと時計アラームを同時登録できます。<br/><br/>
          <b>【Split（分割打ち・2〜3回分割）】</b><br/>
          ・3回分すべて <code>0.0U</code> からスタートし、Typeボタンをタップするごとに <b>Ultra-Rapid → Rapid → Regular</b> が切り替わります。<br/>
          ・<b>Set Split Alarms</b> をONにして確定すると、1回目の単位数のみ記録し、2回目・3回目の時計アラームを自動登録します（鳴動後に打ったら INSULIN 画面から記録してください）。
      """.trimIndent()
        androidx.appcompat.app.AlertDialog.Builder(requireContext())
            .setTitle("インスリン配分・分割打ちガイド")
            .setMessage(HtmlHelper.fromHtml(helpHtml))
            .setPositiveButton("Close", null)
            .show()
    }

    @SuppressLint("SetTextI18n")
    private fun updateMdiHybridRecommendation(totalInsulin: Double) {
        binding.modeSingleBtn.alpha = if (!isSplitMode) 1.0f else 0.45f
        binding.modeSplitBtn.alpha = if (isSplitMode) 1.0f else 0.45f
        binding.singleModeContainer.visibility = if (!isSplitMode) View.VISIBLE else View.GONE
        binding.splitModeContainer.visibility = if (isSplitMode) View.VISIBLE else View.GONE

      val totalPen = floorToHalf(totalInsulin)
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
              singleSpeedMode = 3
              binding.singleRatioControls.visibility = View.VISIBLE
              listOfNotNull(binding.singleUltraPicker, singleRapidPicker, singleRegularPicker).forEach { p ->
                  p.isEnabled = true
                  p.alpha = 1.0f
              }

              if (!singleManualEdited) {
                  singleUltraUnits = 0.0
                  singleRapidUnits = 0.0
                  singleRegularUnits = 0.0
                  mixInputOrder.clear()
              } else {
                  singleUltraUnits = floorToHalf(singleUltraUnits.coerceIn(0.0, 50.0))
                  singleRapidUnits = floorToHalf(singleRapidUnits.coerceIn(0.0, 50.0))
                  singleRegularUnits = floorToHalf(singleRegularUnits.coerceIn(0.0, 50.0))
                  if (singleUltraUnits <= 0.0) mixInputOrder.remove("Ultra-Rapid")
                  if (singleRapidUnits <= 0.0) mixInputOrder.remove("Rapid")
                  if (singleRegularUnits <= 0.0) mixInputOrder.remove("Regular")
              }

              val mixSum = floorToHalf(singleUltraUnits + singleRapidUnits + singleRegularUnits)
              setPickerValueIfNotFocused(binding.singleUltraPicker, singleUltraUnits)
              singleRapidPicker?.let { setPickerValueIfNotFocused(it, singleRapidUnits) }
              singleRegularPicker?.let { setPickerValueIfNotFocused(it, singleRegularUnits) }

              val recStr = decimalFormatter.to1Decimal(totalPen)
              val sumStr = decimalFormatter.to1Decimal(mixSum)
              val diff = mixSum - totalPen
              binding.singleResultText.text = when {
                  totalPen <= 0.0 && mixSum <= 0.0 -> "Target: 0.0U | Total: 0.0U"
                  abs(diff) < 0.01 -> "Target: ${recStr}U | Total: ${sumStr}U (Match)"
                  diff < 0 -> "Target: ${recStr}U | Total: ${sumStr}U (-${decimalFormatter.to1Decimal(-diff)}U)"
                  else -> "Target: ${recStr}U | Total: ${sumStr}U (+${decimalFormatter.to1Decimal(diff)}U)"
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
                    splitUnits1 = 0.0
                    splitUnits2 = 0.0
                    splitUnits3 = 0.0
                }

                setPickerValueIfNotFocused(binding.splitU1Picker, splitUnits1)
                setPickerValueIfNotFocused(binding.splitU2Picker, splitUnits2)
                setPickerValueIfNotFocused(binding.splitU3Picker, if (is3) splitUnits3 else 0.0)

                setPickerValueIfNotFocused(binding.splitT2Picker, split2DelayMinutes.toDouble())
                setPickerValueIfNotFocused(binding.splitT3Picker, split3DelayMinutes.toDouble())

                val sumUnits = floorToHalf(splitUnits1 + splitUnits2 + (if (is3) splitUnits3 else 0.0))
                binding.splitTotalSummary.text = "Total: ${decimalFormatter.to1Decimal(sumUnits)}U | Target: ${decimalFormatter.to1Decimal(totalPen)}U"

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
                    "[Split #${stepNums}] ${details} ( Total ${decimalFormatter.to1Decimal(sumU)}U )"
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

    private fun showQuickWizardPickerDialog() {
        val count = quickWizard.size()
        if (count <= 0) {
            ToastUtils.warnToast(ctx, "No QuickWizard items registered")
            return
        }
        val items = (0 until count).map { idx ->
            val e = quickWizard[idx]
            val name = e.buttonText().ifBlank { "Item ${idx + 1}" }
            val carbs = e.carbs()
            val pct = e.percentage()
            if (pct != 100) "$name  (${carbs}g / ${pct}%)" else "$name  (${carbs}g)"
        }.toTypedArray()

        androidx.appcompat.app.AlertDialog.Builder(requireContext())
            .setTitle("QuickWizard")
            .setItems(items) { _, which ->
                val selected = quickWizard[which]
                val carbsVal = selected.carbs().toDouble()
                val carbTimeVal = selected.carbTime().toDouble()
                val pctVal = selected.percentage()
                val titleText = selected.buttonText()

                binding.carbsInput.value = carbsVal
                binding.carbTimeInput.value = carbTimeVal
                if (titleText.isNotBlank()) {
                    binding.notesLayout.notes.setText(titleText)
                }
                if (pctVal != 100) {
                    binding.correctionPercent.isChecked = true
                    binding.correctionInput.value = pctVal.toDouble()
                }
                calculateInsulin()
                ToastUtils.okToast(ctx, "Applied: $titleText (${selected.carbs()}g)")
            }
            .setNegativeButton("Cancel", null)
            .show()
    }
}

