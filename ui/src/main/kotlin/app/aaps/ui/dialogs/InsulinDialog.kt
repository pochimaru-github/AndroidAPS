package app.aaps.ui.dialogs

import android.content.Context
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import app.aaps.core.data.model.GlucoseUnit
import app.aaps.core.data.model.TE
import app.aaps.core.data.model.TT
import app.aaps.core.data.time.T
import app.aaps.core.data.ue.Action
import app.aaps.core.data.ue.Sources
import app.aaps.core.data.ue.ValueWithUnit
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
import app.aaps.core.interfaces.pump.defs.determineCorrectBolusStepSize
import app.aaps.core.interfaces.queue.Callback
import app.aaps.core.interfaces.queue.CommandQueue
import app.aaps.core.interfaces.resources.ResourceHelper
import app.aaps.core.interfaces.ui.UiInteraction
import app.aaps.core.interfaces.utils.DecimalFormatter
import app.aaps.core.interfaces.utils.SafeParse
import app.aaps.core.keys.DoubleKey
import app.aaps.core.keys.IntKey
import app.aaps.core.keys.UnitDoubleKey
import app.aaps.core.objects.constraints.ConstraintObject
import app.aaps.core.objects.extensions.formatColor
import app.aaps.core.ui.dialogs.OKDialog
import app.aaps.core.ui.extensions.toVisibility
import app.aaps.core.ui.toast.ToastUtils
import app.aaps.core.utils.HtmlHelper
import app.aaps.ui.R
import app.aaps.ui.databinding.DialogTreatmentBinding
import app.aaps.ui.extensions.toSignedString
import com.google.common.base.Joiner
import io.reactivex.rxjava3.disposables.CompositeDisposable
import io.reactivex.rxjava3.kotlin.plusAssign
import java.text.DecimalFormat
import java.util.LinkedList
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import kotlin.math.abs
import kotlin.math.max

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
    @Inject lateinit var aapsSchedulers: app.aaps.core.interfaces.rx.AapsSchedulers

    private var queryingProtection = false
    private val disposable = CompositeDisposable()
    private var _binding: DialogTreatmentBinding? = null

    private val binding get() = _binding!!

    private val textWatcher: TextWatcher = object : TextWatcher {
        override fun afterTextChanged(s: Editable) {
            _binding?.let {
                if (s.isEmpty()) {
                    s.append("0.0")
                }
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
    }

    override fun onSaveInstanceState(savedInstanceState: Bundle) {
        super.onSaveInstanceState(savedInstanceState)
        savedInstanceState.putDouble("ultraAmount", binding.insulin.value)
        savedInstanceState.putDouble("rapidAmount", binding.carbs.value)
    }

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        onCreateViewGeneral()
        _binding = DialogTreatmentBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        val maxInsulin = constraintChecker.getMaxBolusAllowed().value()
        val mdiStep = 0.5

        binding.insulinLabel.text = "超々速効"
        binding.carbsLabel.text = "超速効"

        val initUltra = savedInstanceState?.getDouble("ultraAmount") ?: 0.0
        val initRapid = savedInstanceState?.getDouble("rapidAmount") ?: 0.0

        binding.insulin.setParams(
            initUltra,
            0.0, maxInsulin, mdiStep, DecimalFormat("0.0"),
            false, binding.okcancel.ok, textWatcher
        )
        binding.carbs.setParams(
            initRapid,
            0.0, maxInsulin, mdiStep, DecimalFormat("0.0"),
            false, binding.okcancel.ok, textWatcher
        )
        binding.insulin.value = initUltra
        binding.carbs.value = initRapid

        fun fixPickerEditText(picker: app.aaps.core.ui.elements.NumberPicker, pickerView: ViewGroup) {
            for (i in 0 until pickerView.childCount) {
                val c = pickerView.getChildAt(i)
                if (c is android.widget.EditText) {
                    c.setPadding(0, c.paddingTop, 0, c.paddingBottom)
                    c.setTextColor(binding.insulinLabel.currentTextColor)
                    c.setSelectAllOnFocus(true)
                    c.setOnFocusChangeListener { v, hasFocus ->
                        if (hasFocus && v is android.widget.EditText) {
                            v.post { v.selectAll() }
                        }
                    }
                    c.setOnClickListener { v ->
                        if (v is android.widget.EditText) {
                            v.selectAll()
                        }
                    }
                    c.addTextChangedListener(object : TextWatcher {
                        override fun afterTextChanged(s: Editable) {
                            val typed = SafeParse.stringToDouble(s.toString())
                            if (abs(picker.value - typed) > 0.001) {
                                picker.value = typed
                            }
                        }
                        override fun beforeTextChanged(s: CharSequence, start: Int, count: Int, after: Int) {}
                        override fun onTextChanged(s: CharSequence, start: Int, before: Int, count: Int) {}
                    })
                    if (c.text.isNullOrBlank()) {
                        c.setText("0.0")
                    }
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
                if (v is android.widget.TextView && v.id != binding.carbsLabel.id) {
                    if (v.text?.toString()?.trim() == "g") {
                        v.text = "U"
                    }
                }
            }
        }

        binding.recordOnly.isChecked = true
        binding.recordOnlyLayout.visibility = View.GONE
        binding.insulinLabel.labelFor = binding.insulin.editTextId
        binding.carbsLabel.labelFor = binding.carbs.editTextId
    }

    override fun onDestroyView() {
        super.onDestroyView()
        disposable.clear()
        _binding = null
    }

    override fun submit(): Boolean {
        if (_binding == null) return false
        val ultraRaw = SafeParse.stringToDouble(binding.insulin.text)
        val rapidRaw = SafeParse.stringToDouble(binding.carbs.text)
        val ultraUnits = if (ultraRaw > 0.0) constraintChecker.applyBolusConstraints(ConstraintObject(ultraRaw, aapsLogger)).value() else 0.0
        val rapidUnits = if (rapidRaw > 0.0) constraintChecker.applyBolusConstraints(ConstraintObject(rapidRaw, aapsLogger)).value() else 0.0
        val totalInsulin = ultraUnits + rapidUnits
        val actions: LinkedList<String?> = LinkedList()

        if (ultraUnits > 0.0) {
            actions.add("超々速効 : " + "${decimalFormatter.to1Decimal(ultraUnits)} U".formatColor(context, rh, app.aaps.core.ui.R.attr.bolusColor))
        }
        if (rapidUnits > 0.0) {
            actions.add("超速効 : " + "${decimalFormatter.to1Decimal(rapidUnits)} U".formatColor(context, rh, app.aaps.core.ui.R.attr.bolusColor))
        }

        val time = dateUtil.now()
        if (totalInsulin > 0.0) {
            activity?.let { activity ->
                OKDialog.showConfirmation(activity, rh.gs(app.aaps.core.ui.R.string.bolus), HtmlHelper.fromHtml(Joiner.on("<br/>").join(actions)), {
                    val saveList = mutableListOf<io.reactivex.rxjava3.core.Completable>()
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
                            timestamp = time + 1L
                        }.createBolus().apply {
                            icfg = app.aaps.core.data.model.ICfg("NovoRapid", 5 * 3600_000L, 75 * 60_000L)
                        }
                        saveList.add(persistenceLayer.insertOrUpdateBolus(bolusRapid, Action.BOLUS, Sources.InsulinDialog, "NovoRapid ${decimalFormatter.to1Decimal(rapidUnits)}U").ignoreElement())
                    }
                    if (saveList.isNotEmpty()) {
                        val appSaver = CompositeDisposable()
                        appSaver += io.reactivex.rxjava3.core.Completable.merge(saveList)
                            .subscribeOn(aapsSchedulers.io)
                            .observeOn(aapsSchedulers.main)
                            .subscribe({ appSaver.dispose(); automation.removeAutomationEventBolusReminder() }, { e -> aapsLogger.error(LTag.APS, "Error saving insulin", e); appSaver.dispose() })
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
