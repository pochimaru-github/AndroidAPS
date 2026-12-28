package app.aaps.plugins.main.general.overview

import android.annotation.SuppressLint
import android.graphics.Color
import android.graphics.drawable.AnimationDrawable
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.view.LayoutInflater
import android.view.View
import android.view.View.OnLongClickListener
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import app.aaps.core.data.configuration.Constants
import app.aaps.core.interfaces.aps.Loop
import app.aaps.core.interfaces.automation.Automation
import app.aaps.core.interfaces.bgQualityCheck.BgQualityCheck
import app.aaps.core.interfaces.configuration.Config
import app.aaps.core.interfaces.constraints.ConstraintsChecker
import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.core.interfaces.iob.GlucoseStatusProvider
import app.aaps.core.interfaces.iob.IobCobCalculator
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.UserEntryLogger
import app.aaps.core.interfaces.nsclient.NSSettingsStatus
import app.aaps.core.interfaces.nsclient.ProcessedDeviceStatusData
import app.aaps.core.interfaces.overview.LastBgData
import app.aaps.core.interfaces.overview.Overview
import app.aaps.core.interfaces.overview.OverviewData
import app.aaps.core.interfaces.overview.OverviewMenus
import app.aaps.core.interfaces.plugin.ActivePlugin
import app.aaps.core.interfaces.profile.ProfileFunction
import app.aaps.core.interfaces.profile.ProfileUtil
import app.aaps.core.interfaces.protection.ProtectionCheck
import app.aaps.core.interfaces.queue.CommandQueue
import app.aaps.core.interfaces.resources.ResourceHelper
import app.aaps.core.interfaces.rx.AapsSchedulers
import app.aaps.core.interfaces.rx.bus.RxBus
import app.aaps.core.interfaces.rx.events.EventAcceptOpenLoopChange
import app.aaps.core.interfaces.rx.events.EventNewBG
import app.aaps.core.interfaces.rx.events.EventBucketedDataCreated
import app.aaps.core.interfaces.rx.events.EventDismissNotification
import app.aaps.core.interfaces.rx.events.EventEffectiveProfileSwitchChanged
import app.aaps.core.interfaces.rx.events.EventExtendedBolusChange
import app.aaps.core.interfaces.rx.events.EventInitializationChanged
import app.aaps.core.interfaces.rx.events.EventNewNotification
import app.aaps.core.interfaces.rx.events.EventNewOpenLoopNotification
import app.aaps.core.interfaces.rx.events.EventPreferenceChange
import app.aaps.core.interfaces.rx.events.EventPumpStatusChanged
import app.aaps.core.interfaces.rx.events.EventRefreshOverview
import app.aaps.core.interfaces.rx.events.EventRunningModeChange
import app.aaps.core.interfaces.rx.events.EventScale
import app.aaps.core.interfaces.rx.events.EventTempBasalChange
import app.aaps.core.interfaces.rx.events.EventTempTargetChange
import app.aaps.core.interfaces.rx.events.EventUpdateOverviewCalcProgress
import app.aaps.core.interfaces.rx.events.EventUpdateOverviewGraph
import app.aaps.core.interfaces.rx.events.EventUpdateOverviewIobCob
import app.aaps.core.interfaces.rx.events.EventUpdateOverviewSensitivity
import app.aaps.core.interfaces.source.DexcomBoyda
import app.aaps.core.interfaces.source.XDripSource
import app.aaps.core.interfaces.ui.UiInteraction
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.core.interfaces.utils.DecimalFormatter
import app.aaps.core.interfaces.utils.TrendCalculator
import app.aaps.core.interfaces.utils.fabric.FabricPrivacy
import app.aaps.core.keys.BooleanKey
import app.aaps.core.keys.BooleanNonKey
import app.aaps.core.keys.IntNonKey
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.core.objects.wizard.QuickWizard
import app.aaps.core.ui.extensions.runOnUiThread
import app.aaps.core.ui.extensions.toVisibility
import app.aaps.core.ui.toast.ToastUtils
import app.aaps.plugins.main.databinding.OverviewFragmentBinding
import app.aaps.plugins.main.general.overview.graphData.GraphData
import app.aaps.plugins.main.general.overview.notifications.NotificationStore
import app.aaps.plugins.main.general.overview.ui.StatusLightHandler
import app.aaps.plugins.main.skins.SkinProvider
import com.jjoe64.graphview.GraphView
import dagger.android.support.DaggerFragment
import io.reactivex.rxjava3.disposables.CompositeDisposable
import io.reactivex.rxjava3.kotlin.plusAssign
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Provider

class OverviewFragment : DaggerFragment(), View.OnClickListener, OnLongClickListener {

    @Inject lateinit var aapsLogger: AAPSLogger
    @Inject lateinit var aapsSchedulers: AapsSchedulers
    @Inject lateinit var preferences: Preferences
    @Inject lateinit var rxBus: RxBus
    @Inject lateinit var rh: ResourceHelper
    @Inject lateinit var profileFunction: ProfileFunction
    @Inject lateinit var profileUtil: ProfileUtil
    @Inject lateinit var constraintChecker: ConstraintsChecker
    @Inject lateinit var statusLightHandler: StatusLightHandler
    @Inject lateinit var processedDeviceStatusData: ProcessedDeviceStatusData
    @Inject lateinit var nsSettingsStatus: NSSettingsStatus
    @Inject lateinit var loop: Loop
    @Inject lateinit var activePlugin: ActivePlugin
    @Inject lateinit var iobCobCalculator: IobCobCalculator
    @Inject lateinit var dexcomBoyda: DexcomBoyda
    @Inject lateinit var xDripSource: XDripSource
    @Inject lateinit var notificationStore: NotificationStore
    @Inject lateinit var quickWizard: QuickWizard
    @Inject lateinit var config: Config
    @Inject lateinit var protectionCheck: ProtectionCheck
    @Inject lateinit var fabricPrivacy: FabricPrivacy
    @Inject lateinit var overviewMenus: OverviewMenus
    @Inject lateinit var skinProvider: SkinProvider
    @Inject lateinit var trendCalculator: TrendCalculator
    @Inject lateinit var dateUtil: DateUtil
    @Inject lateinit var uel: UserEntryLogger
    @Inject lateinit var persistenceLayer: PersistenceLayer
    @Inject lateinit var glucoseStatusProvider: GlucoseStatusProvider
    @Inject lateinit var overviewData: OverviewData
    @Inject lateinit var overview: Overview
    @Inject lateinit var lastBgData: LastBgData
    @Inject lateinit var automation: Automation
    @Inject lateinit var bgQualityCheck: BgQualityCheck
    @Inject lateinit var uiInteraction: UiInteraction
    @Inject lateinit var decimalFormatter: DecimalFormatter
    @Inject lateinit var graphDataProvider: Provider<GraphData>
    @Inject lateinit var commandQueue: CommandQueue

    private val disposable = CompositeDisposable()

    private var smallWidth = false
    private var smallHeight = false
    private var axisWidth: Int = 0
    private lateinit var refreshLoop: Runnable
    private var handler = Handler(HandlerThread(this::class.simpleName + "Handler").also { it.start() }.looper)

    private val secondaryGraphs = ArrayList<GraphView>()
    private val secondaryGraphsLabel = ArrayList<TextView>()

    private var carbAnimation: AnimationDrawable? = null
    private var lastUserAction = ""
    @Volatile private var currentMdiBasalRate: Double = 0.0
    private var isTreatmentDialogOpen: Boolean = false
    private var statsSpanDays: Int = 1
    private var statsPageIdx: Int = 0
    private var statsDateOffsetDays: Int = 0
    private data class SavedTreatmentDialog(
        val step: Int,
        val isBolus: Boolean,
        val itemId: Long,
        val itemTs: Long,
        val itemAmt: Double,
        val detailHtml: String,
        val detailPlain: String,
        val editNewAmt: Double = 0.0
    )
    private var pendingDialogState: SavedTreatmentDialog? = null
    private var _binding: OverviewFragmentBinding? = null
    private val binding get() = _binding!!
    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        OverviewFragmentBinding.inflate(inflater, container, false).also {
            _binding = it
        }.root

    @SuppressLint("SetTextI18n")
    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        val wm = requireActivity().windowManager.currentWindowMetrics
        val screenWidth = wm.bounds.width()
        val screenHeight = wm.bounds.height()
        smallWidth = screenWidth <= Constants.SMALL_WIDTH
        smallHeight = screenHeight <= Constants.SMALL_HEIGHT
        val landscape = screenHeight < screenWidth

        if (config.AAPSCLIENT1)
            binding.nsclientCard.setBackgroundColor(Color.argb(80, 0xE8, 0xC5, 0x0C))
        if (config.AAPSCLIENT2)
            binding.nsclientCard.setBackgroundColor(Color.argb(80, 0x0F, 0xBB, 0xE0))

        overview.setVersionView(binding.infoLayout.version)

        val infoRoot = (binding.infoLayout.root as? ViewGroup) ?: (binding.infoLayout.version.parent as? ViewGroup)
        infoRoot?.let { rootHost ->
            if (rootHost.findViewWithTag<View>("mdi_header_info_btn") == null) {
                val infoBtn = android.widget.LinearLayout(requireContext()).apply {
                    tag = "mdi_header_info_btn"
                    gravity = android.view.Gravity.CENTER
                    setPadding(rh.dpToPx(6), rh.dpToPx(2), rh.dpToPx(4), rh.dpToPx(2))
                    contentDescription = "Header Status Help"
                    isClickable = true
                    isFocusable = true
                    addView(
                        android.widget.ImageView(requireContext()).apply {
                            setImageDrawable(OverviewMenusImpl.createCrispInfoIconDrawable(Color.WHITE, rh.dpToPx(1.5f).toFloat()))
                            scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
                        },
                        android.widget.LinearLayout.LayoutParams(rh.dpToPx(18), rh.dpToPx(18))
                    )
                    setOnClickListener {
                        val ctxSafe = context ?: return@setOnClickListener
                        val helpHtml = """
                            <b>【メイン画面ヘッダー表示ガイド】</b><br/><br/>
                            ・<b>注射器アイコン（IOB）</b>：現在体内に残っている追加型インスリン量（U）です。<b>「→ HH:mm」</b>は現在有効なインスリンがすべて効き終わる最長予定時刻を示します。<br/>
                            ・<b>麦アイコン（COB）</b>：現在体内に残っている未吸収の炭水化物量（g）です。<br/>
                            ・<b>横棒アイコン（U/h）</b>：現在有効な持効型インスリン（Lantus / Tresiba）の1時間あたり基礎レートです。<br/>
                            ・<b>時計アイコン</b>：直近のボーラス・食事からの経過時間（またはリマインダー残り時間）を示します。<br/>
                            ・<b>上下矢印アイコン</b>：現在のAPS動作モード（Open Loop 等）を示します（※MDI構成ではポンプ非接続のため固定表示です）。
                        """.trimIndent()
                        androidx.appcompat.app.AlertDialog.Builder(ctxSafe)
                            .setTitle("ヘッダー表示ガイド")
                            .setMessage(app.aaps.core.utils.HtmlHelper.fromHtml(helpHtml))
                            .setPositiveButton("Close", null)
                            .show()
                    }
                }
                rootHost.post {
                    if (!isAdded || _binding == null || infoBtn.parent != null) return@post
                    val vView = binding.infoLayout.version
                    val bView = binding.infoLayout.sensitivityIcon
                    val vLoc = IntArray(2)
                    val bLoc = IntArray(2)
                    val rLoc = IntArray(2)
                    vView.getLocationInWindow(vLoc)
                    bView.getLocationInWindow(bLoc)
                    rootHost.getLocationInWindow(rLoc)
                
                    // 縦位置（Y座標）：↑↓アイコンのすぐ上（バージョン表記とは重ならない位置）
                    val versionBottom = (vLoc[1] - rLoc[1]) + vView.height
                    val iconTop = bLoc[1] - rLoc[1]
                    val btnH = rh.dpToPx(22)
                    val targetTop = if (iconTop > versionBottom + btnH) {
                        (iconTop - btnH - rh.dpToPx(4)).coerceAtLeast(versionBottom + rh.dpToPx(2))
                    } else {
                        versionBottom + rh.dpToPx(2)
                    }
                
                    // 横位置（X座標）：↑↓アイコン（sensitivityIcon）の右端より右に配置
                    val rootRight = rLoc[0] + rootHost.width
                    val iconRight = bLoc[0] + bView.width
                    val targetX = iconRight + rh.dpToPx(13) // 6 → 13 に変更して気持ち右へ移動
                    val btnHalfW = rh.dpToPx(11)
                    val dynamicEndMargin = (rootRight - targetX - btnHalfW).coerceAtLeast(rh.dpToPx(4))
                
                    val overlay = android.widget.FrameLayout(requireContext()).apply {
                        layoutParams = ViewGroup.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT
                        )
                        isClickable = false
                        isFocusable = false
                    }
                    val lp = android.widget.FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply {
                        gravity = android.view.Gravity.END or android.view.Gravity.TOP
                        topMargin = targetTop.coerceAtLeast(0)
                        marginEnd = dynamicEndMargin
                    }
                
                    overlay.addView(infoBtn, lp)
                    rootHost.addView(overlay)
                    overlay.bringToFront()
                }
            }
        }

        skinProvider.activeSkin().preProcessLandscapeOverviewLayout(binding, landscape, rh.gb(app.aaps.core.ui.R.bool.isTablet), smallHeight)
        binding.nsclientCard.visibility = config.AAPSCLIENT.toVisibility()

        binding.notifications.setHasFixedSize(false)
        binding.notifications.layoutManager = LinearLayoutManager(view.context)
        axisWidth = when {
            resources.displayMetrics.densityDpi <= 120 -> 3
            resources.displayMetrics.densityDpi <= 160 -> 10
            resources.displayMetrics.densityDpi <= 320 -> 35
            resources.displayMetrics.densityDpi <= 420 -> 50
            resources.displayMetrics.densityDpi <= 560 -> 70
            else                                       -> 80
        }
        binding.graphsLayout.bgGraph.gridLabelRenderer?.gridColor = rh.gac(context, app.aaps.core.ui.R.attr.graphGrid)
        binding.graphsLayout.bgGraph.gridLabelRenderer?.reloadStyles()
        binding.graphsLayout.bgGraph.gridLabelRenderer?.labelVerticalWidth = axisWidth

        carbAnimation = binding.infoLayout.carbsIcon.background as AnimationDrawable?
        carbAnimation?.setEnterFadeDuration(1200)
        carbAnimation?.setExitFadeDuration(1200)

    binding.graphsLayout.bgGraph.addOnLayoutChangeListener { _, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
        val newW = right - left
        val newH = bottom - top
        val oldW = oldRight - oldLeft
        val oldH = oldBottom - oldTop
        if (newW > 0 && newH > 0 && (newW != oldW || newH != oldH)) {
            binding.graphsLayout.bgGraph.post {
                if (isAdded && _binding != null && config.appInitialized) {
                    updateGraph()
                }
            }
        }
    }

      binding.graphsLayout.bgGraph.setOnLongClickListener {
          overviewData.rangeToDisplay += 6
          overviewData.rangeToDisplay = if (overviewData.rangeToDisplay > 24) 6 else overviewData.rangeToDisplay
          preferences.put(IntNonKey.RangeToDisplay, overviewData.rangeToDisplay)
          rxBus.send(EventPreferenceChange(IntNonKey.RangeToDisplay.key))
          preferences.put(BooleanNonKey.ObjectivesScaleUsed, true)
          false
      }
        prepareGraphsIfNeeded(overviewMenus.setting.size)
        overviewMenus.setupChartMenu(binding.graphsLayout.chartMenuButton, binding.graphsLayout.scaleButton)
        binding.graphsLayout.scaleButton.text = overviewMenus.scaleString(overviewData.rangeToDisplay)

        binding.graphsLayout.chartMenuButton.visibility = preferences.simpleMode.not().toVisibility()
        binding.graphsLayout.chartMenuButton.setOnLongClickListener {
            showYAxisMaxDialog()
            true
        }
        binding.graphsLayout.scaleButton.setOnLongClickListener {
            showYAxisMaxDialog()
            true
        }

        binding.activeProfile.setOnClickListener(this)
        binding.activeProfile.setOnLongClickListener(this)
        binding.tempTarget.setOnClickListener(this)
        binding.tempTarget.setOnLongClickListener(this)
        binding.pumpStatusLayout.setOnClickListener(this)
        binding.buttonsLayout.acceptTempButton.setOnClickListener(this)
        binding.buttonsLayout.treatmentButton.setOnClickListener(this)
        binding.buttonsLayout.wizardButton.setOnClickListener(this)
        binding.buttonsLayout.calibrationButton.setOnClickListener(this)
        binding.buttonsLayout.cgmButton.setOnClickListener(this)
        binding.buttonsLayout.insulinButton.setOnClickListener(this)
        binding.buttonsLayout.carbsButton.setOnClickListener(this)
        binding.buttonsLayout.quickWizardButton.setOnClickListener(this)
        binding.buttonsLayout.quickWizardButton.setOnLongClickListener(this)
        binding.infoLayout.apsMode.setOnClickListener(this)
        binding.infoLayout.apsMode.setOnLongClickListener(this)

        if (savedInstanceState != null && savedInstanceState.getBoolean("has_mdi_dlg", false)) {
            val restored = SavedTreatmentDialog(
                step = savedInstanceState.getInt("mdi_dlg_step", 1),
                isBolus = savedInstanceState.getBoolean("mdi_dlg_is_bolus", true),
                itemId = savedInstanceState.getLong("mdi_dlg_id", -1L),
                itemTs = savedInstanceState.getLong("mdi_dlg_ts", 0L),
                itemAmt = savedInstanceState.getDouble("mdi_dlg_amt", 0.0),
                detailHtml = savedInstanceState.getString("mdi_dlg_html", ""),
                detailPlain = savedInstanceState.getString("mdi_dlg_plain", ""),
                editNewAmt = savedInstanceState.getDouble("mdi_dlg_new_amt", 0.0)
            )
            pendingDialogState = restored
            view.post { if (isAdded) showUniformTreatmentDialog(restored) }
        }
        updateMdiStatsDashboard()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        val s = pendingDialogState
        if (s != null && isTreatmentDialogOpen) {
            outState.putBoolean("has_mdi_dlg", true)
            outState.putInt("mdi_dlg_step", s.step)
            outState.putBoolean("mdi_dlg_is_bolus", s.isBolus)
            outState.putLong("mdi_dlg_id", s.itemId)
            outState.putLong("mdi_dlg_ts", s.itemTs)
            outState.putDouble("mdi_dlg_amt", s.itemAmt)
            outState.putString("mdi_dlg_html", s.detailHtml)
            outState.putString("mdi_dlg_plain", s.detailPlain)
            outState.putDouble("mdi_dlg_new_amt", s.editNewAmt)
        }
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        if (!isAdded || _binding == null) return
        val landscape = newConfig.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
        skinProvider.activeSkin().preProcessLandscapeOverviewLayout(binding, landscape, rh.gb(app.aaps.core.ui.R.bool.isTablet), smallHeight)
        binding.graphsLayout.bgGraph.postDelayed({
            if (isAdded && _binding != null && config.appInitialized) {
                val parent = binding.graphsLayout.bgGraph.parent as? ViewGroup
                parent?.findViewWithTag<View>("mdi_hourly_x_axis_overlay")?.let { parent.removeView(it) }
                parent?.findViewWithTag<View>("mdi_y_axis_overlay")?.let { parent.removeView(it) }
                parent?.findViewWithTag<View>("mdi_treatment_label_overlay")?.let { parent.removeView(it) }
                drawGraphOnUi()
                updateGraph()
            }
        }, 80L)
    }

    override fun onPause() {
        super.onPause()
        disposable.clear()
        handler.removeCallbacksAndMessages(null)
    }

    override fun onResume() {
        super.onResume()
        disposable += activePlugin.activeOverview.overviewBus
            .toObservable(EventUpdateOverviewCalcProgress::class.java)
            .observeOn(aapsSchedulers.main)
            .subscribe({ updateCalcProgress() }, fabricPrivacy::logException)
        disposable += activePlugin.activeOverview.overviewBus
            .toObservable(EventUpdateOverviewIobCob::class.java)
            .debounce(1L, TimeUnit.SECONDS)
            .observeOn(aapsSchedulers.io)
            .subscribe({ updateIobCob() }, fabricPrivacy::logException)
        disposable += rxBus
            .toObservable(EventNewBG::class.java)
            .observeOn(aapsSchedulers.main)
            .subscribe({ updateBg() }, fabricPrivacy::logException)
        disposable += activePlugin.activeOverview.overviewBus
            .toObservable(EventUpdateOverviewSensitivity::class.java)
            .debounce(1L, TimeUnit.SECONDS)
            .observeOn(aapsSchedulers.main)
            .subscribe({ updateSensitivity() }, fabricPrivacy::logException)
        disposable += activePlugin.activeOverview.overviewBus
            .toObservable(EventUpdateOverviewGraph::class.java)
            .observeOn(aapsSchedulers.main)
            .subscribe({ updateGraph() }, fabricPrivacy::logException)
        disposable += rxBus
            .toObservable(EventNewNotification::class.java)
            .observeOn(aapsSchedulers.main)
            .subscribe({ updateNotification() }, fabricPrivacy::logException)
        disposable += rxBus
            .toObservable(EventDismissNotification::class.java)
            .observeOn(aapsSchedulers.main)
            .subscribe({ updateNotification() }, fabricPrivacy::logException)
        disposable += rxBus
            .toObservable(EventScale::class.java)
            .observeOn(aapsSchedulers.main)
            .subscribe({
                           overviewData.rangeToDisplay = it.hours
                           val nowMs = dateUtil.now()
                           val halfSpanMs = (it.hours * 3600_000L) / 2L
                           overviewData.fromTime = nowMs - halfSpanMs
                           overviewData.endTime = nowMs + halfSpanMs
                           preferences.put(IntNonKey.RangeToDisplay, it.hours)
                           _binding?.graphsLayout?.scaleButton?.text = overviewMenus.scaleString(it.hours)
                           rxBus.send(EventPreferenceChange(IntNonKey.RangeToDisplay.key))
                           preferences.put(BooleanNonKey.ObjectivesScaleUsed, true)
                           refreshAll()
                       }, fabricPrivacy::logException)
        disposable += rxBus
            .toObservable(EventBucketedDataCreated::class.java)
            .debounce(1L, TimeUnit.SECONDS)
            .observeOn(aapsSchedulers.io)
            .subscribe({ updateBg() }, fabricPrivacy::logException)
        disposable += rxBus
            .toObservable(EventRefreshOverview::class.java)
            .observeOn(aapsSchedulers.io)
            .subscribe({
                           if (it.now) {
                               rxBus.send(EventPreferenceChange(IntNonKey.RangeToDisplay.key))
                               refreshAll()
                               handler.postDelayed({
                                   runOnUiThread { updateGraph() }
                               }, 300L)
                           } else scheduleUpdateGUI()
                       }, fabricPrivacy::logException)
        disposable += rxBus
            .toObservable(EventAcceptOpenLoopChange::class.java)
            .observeOn(aapsSchedulers.io)
            .subscribe({ scheduleUpdateGUI() }, fabricPrivacy::logException)
        disposable += rxBus
            .toObservable(EventPreferenceChange::class.java)
            .observeOn(aapsSchedulers.io)
            .subscribe({ scheduleUpdateGUI() }, fabricPrivacy::logException)
        disposable += rxBus
            .toObservable(EventNewOpenLoopNotification::class.java)
            .observeOn(aapsSchedulers.io)
            .subscribe({ scheduleUpdateGUI() }, fabricPrivacy::logException)
        disposable += rxBus
            .toObservable(EventPumpStatusChanged::class.java)
            .observeOn(aapsSchedulers.main)
            .delay(30, TimeUnit.MILLISECONDS, aapsSchedulers.main)
            .subscribe({
                           context?.let { ctx ->
                               overviewData.pumpStatus = it.getStatus(ctx)
                               updatePumpStatus()
                           }
                       }, fabricPrivacy::logException)
        disposable += rxBus
            .toObservable(EventInitializationChanged::class.java)
            .observeOn(aapsSchedulers.main)
            .subscribe({
                processButtonsVisibility()
                updateGraph()
            }, fabricPrivacy::logException)
        disposable += rxBus
            .toObservable(EventEffectiveProfileSwitchChanged::class.java)
            .observeOn(aapsSchedulers.io)
            .subscribe({ scheduleUpdateGUI() }, fabricPrivacy::logException)
        disposable += rxBus
            .toObservable(EventTempTargetChange::class.java)
            .observeOn(aapsSchedulers.io)
            .subscribe({
                updateTemporaryTarget()
                binding.graphsLayout.bgGraph.postDelayed({
                    if (isAdded) updateGraph()
                }, 500L)
            }, fabricPrivacy::logException)
        disposable += rxBus
            .toObservable(EventExtendedBolusChange::class.java)
            .observeOn(aapsSchedulers.io)
            .subscribe({ updateExtendedBolus() }, fabricPrivacy::logException)
        disposable += rxBus
            .toObservable(EventTempBasalChange::class.java)
            .observeOn(aapsSchedulers.io)
            .subscribe({ updateTemporaryBasal() }, fabricPrivacy::logException)
        disposable += rxBus
            .toObservable(EventRunningModeChange::class.java)
            .observeOn(aapsSchedulers.io)
            .subscribe({ processAps() }, fabricPrivacy::logException)

        if (!handler.looper.thread.isAlive) {
            handler = Handler(HandlerThread(this::class.simpleName + "Handler").also { it.start() }.looper)
        }
        handler.removeCallbacksAndMessages(null)
        refreshLoop = Runnable {
            refreshAll()
            handler.postDelayed(refreshLoop, 60 * 1000L)
        }
        handler.postDelayed(refreshLoop, 60 * 1000L)

        refreshAll()
        updatePumpStatus()
        updateCalcProgress()

        popupBolusDialogIfRunning(onClick = false)
    }

    fun refreshAll() {
        if (!config.appInitialized || !isAdded || _binding == null) return
        runOnUiThread {
            _binding ?: return@runOnUiThread
            updateTime()
            updateSensitivity()
            updateGraph()
            updateNotification()
        }
        updateBg()
        updateTemporaryBasal()
        updateExtendedBolus()
        updateIobCob()
        processButtonsVisibility()
        processAps()
        updateProfile()
        updateTemporaryTarget()
        updateMdiStatsDashboard()
    }

    @Synchronized
    override fun onDestroyView() {
        super.onDestroyView()
        disposable.clear()
        handler.removeCallbacksAndMessages(null)
        overviewData.reset()
        _binding?.graphsLayout?.bgGraph?.let { graph ->
            graph.setOnLongClickListener(null)
            graph.removeAllSeries()
            graph.gridLabelRenderer?.reloadStyles()
        }
        for (graph in secondaryGraphs) {
            graph.setOnLongClickListener(null)
            graph.removeAllSeries()
        }
        _binding = null
        carbAnimation?.stop()
        carbAnimation = null
        secondaryGraphs.clear()
        secondaryGraphsLabel.clear()
    }

    override fun onDestroy() {
        super.onDestroy()
        handler.removeCallbacksAndMessages(null)
        try {
            handler.looper.quitSafely()
        } catch (ignored: Exception) { }
    }

    override fun onClick(v: View) {
        val b = _binding ?: return
        when (v.id) {
            b.activeProfile.id -> uiInteraction.runProfileSwitchDialog(childFragmentManager)
            b.tempTarget.id -> uiInteraction.runTempTargetDialog(childFragmentManager)
            b.buttonsLayout.treatmentButton.id -> uiInteraction.runTreatmentDialog(childFragmentManager)
            b.buttonsLayout.calibrationButton.id -> uiInteraction.runCalibrationDialog(childFragmentManager)
            b.buttonsLayout.cgmButton.id -> uiInteraction.runCareDialog(childFragmentManager, UiInteraction.EventType.SENSOR_INSERT, app.aaps.core.ui.R.string.cgm_sensor_insert)
            b.buttonsLayout.insulinButton.id -> uiInteraction.runInsulinDialog(childFragmentManager)
            b.buttonsLayout.carbsButton.id -> uiInteraction.runCarbsDialog(childFragmentManager)
            b.buttonsLayout.wizardButton.id -> uiInteraction.runWizardDialog(childFragmentManager)
            b.buttonsLayout.quickWizardButton.id -> {
                val ctx = context ?: return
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

                val container = android.widget.LinearLayout(ctx).apply {
                    orientation = android.widget.LinearLayout.VERTICAL
                    setPadding(rh.dpToPx(18), rh.dpToPx(12), rh.dpToPx(18), rh.dpToPx(4))
                }
                val topRow = android.widget.LinearLayout(ctx).apply {
                    orientation = android.widget.LinearLayout.HORIZONTAL
                    gravity = android.view.Gravity.CENTER_VERTICAL
                    layoutParams = android.widget.LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = rh.dpToPx(10) }
                }
                val searchBar = android.widget.LinearLayout(ctx).apply {
                    orientation = android.widget.LinearLayout.HORIZONTAL
                    gravity = android.view.Gravity.CENTER_VERTICAL
                    background = android.graphics.drawable.GradientDrawable().apply {
                        setColor(android.graphics.Color.parseColor("#1E242B"))
                        cornerRadius = rh.dpToPx(8).toFloat()
                        setStroke(rh.dpToPx(1), android.graphics.Color.parseColor("#38444D"))
                    }
                    setPadding(rh.dpToPx(12), 0, rh.dpToPx(6), 0)
                    layoutParams = android.widget.LinearLayout.LayoutParams(0, rh.dpToPx(40), 1f)
                }
                val searchIcon = android.widget.ImageView(ctx).apply {
                    setImageResource(android.R.drawable.ic_menu_search)
                    setColorFilter(android.graphics.Color.parseColor("#8899A6"))
                    layoutParams = android.widget.LinearLayout.LayoutParams(rh.dpToPx(18), rh.dpToPx(18)).apply {
                        marginEnd = rh.dpToPx(8)
                    }
                }
                val searchBox = android.widget.EditText(ctx).apply {
                    hint = "Search templates..."
                    setHintTextColor(android.graphics.Color.parseColor("#8899A6"))
                    setTextColor(android.graphics.Color.WHITE)
                    textSize = 15f
                    isSingleLine = true
                    background = null
                    setPadding(0, rh.dpToPx(6), 0, rh.dpToPx(6))
                    layoutParams = android.widget.LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                }
                val clearBtn = android.widget.TextView(ctx).apply {
                    text = "✕"
                    setTextColor(android.graphics.Color.parseColor("#B0BEC5"))
                    textSize = 15f
                    gravity = android.view.Gravity.CENTER
                    layoutParams = android.widget.LinearLayout.LayoutParams(rh.dpToPx(34), rh.dpToPx(34))
                    visibility = View.GONE
                    setOnClickListener { searchBox.setText("") }
                }
                searchBar.addView(searchIcon)
                searchBar.addView(searchBox)
                searchBar.addView(clearBtn)

                fun qwStableKey(idx: Int): String {
                    val e = qwList[idx]
                    return "${e.buttonText().trim()}|${e.carbs()}|${e.useEcarbs()}|${e.carbs2()}"
                }

                val historyPrefs = ctx.getSharedPreferences("mdi_qw_history_prefs", android.content.Context.MODE_PRIVATE)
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

                var isSortMode = false
                var sortBtnRef: TextView? = null
                var refreshListRef: ((String) -> Unit)? = null
                val actionBtnWidthPx = rh.dpToPx(54)

                val historyBtn = TextView(ctx).apply {
                    text = "HIST"
                    textSize = 11.5f
                    setTypeface(null, android.graphics.Typeface.BOLD)
                    gravity = android.view.Gravity.CENTER
                    setPadding(rh.dpToPx(4), 0, rh.dpToPx(4), 0)
                    layoutParams = android.widget.LinearLayout.LayoutParams(
                        actionBtnWidthPx,
                        rh.dpToPx(34)
                    ).apply { marginStart = rh.dpToPx(5) }
                }
                fun updateHistoryBtnStyle() {
                    val hasHist = loadQwHistory().length() > 0
                    historyBtn.isEnabled = hasHist && !isSortMode
                    historyBtn.setTextColor(if (historyBtn.isEnabled) Color.WHITE else Color.parseColor("#607D8B"))
                    historyBtn.background = android.graphics.drawable.GradientDrawable().apply {
                        setColor(if (historyBtn.isEnabled) Color.argb(65, 41, 182, 246) else Color.parseColor("#1E242B"))
                        setStroke(rh.dpToPx(1), if (historyBtn.isEnabled) Color.parseColor("#29B6F6") else Color.parseColor("#38444D"))
                        cornerRadius = rh.dpToPx(6).toFloat()
                    }
                }
                updateHistoryBtnStyle()

                val sortBtn = TextView(ctx).apply {
                    text = "SORT"
                    setTextColor(Color.WHITE)
                    textSize = 11.5f
                    setTypeface(null, android.graphics.Typeface.BOLD)
                    gravity = android.view.Gravity.CENTER
                    background = android.graphics.drawable.GradientDrawable().apply {
                        setColor(Color.argb(65, 41, 182, 246))
                        setStroke(rh.dpToPx(1), Color.parseColor("#29B6F6"))
                        cornerRadius = rh.dpToPx(6).toFloat()
                    }
                    setPadding(rh.dpToPx(4), 0, rh.dpToPx(4), 0)
                    layoutParams = android.widget.LinearLayout.LayoutParams(
                        actionBtnWidthPx,
                        rh.dpToPx(34)
                    ).apply { marginStart = rh.dpToPx(5) }
                }
                sortBtnRef = sortBtn

                val newBtn = TextView(ctx).apply {
                    text = "+NEW"
                    setTextColor(Color.WHITE)
                    textSize = 11.5f
                    setTypeface(null, android.graphics.Typeface.BOLD)
                    gravity = android.view.Gravity.CENTER
                    background = android.graphics.drawable.GradientDrawable().apply {
                        setColor(Color.argb(65, 41, 182, 246))
                        setStroke(rh.dpToPx(1), Color.parseColor("#29B6F6"))
                        cornerRadius = rh.dpToPx(6).toFloat()
                    }
                    setPadding(rh.dpToPx(4), 0, rh.dpToPx(4), 0)
                    layoutParams = android.widget.LinearLayout.LayoutParams(
                        actionBtnWidthPx,
                        rh.dpToPx(34)
                    ).apply { marginStart = rh.dpToPx(5) }
                    setOnClickListener {
                        try {
                            val dlg = Class.forName("app.aaps.ui.dialogs.EditQuickWizardDialog")
                                .getDeclaredConstructor()
                                .newInstance() as androidx.fragment.app.DialogFragment
                            dlg.show(childFragmentManager, "EditQuickWizardDialog")
                        } catch (e: Exception) {
                            fabricPrivacy.logException(e)
                        }
                    }
                }
                topRow.addView(searchBar)
                topRow.addView(historyBtn)
                topRow.addView(sortBtn)
                topRow.addView(newBtn)

                val listView = android.widget.ListView(ctx).apply {
                    choiceMode = android.widget.ListView.CHOICE_MODE_MULTIPLE
                    divider = android.graphics.drawable.ColorDrawable(Color.parseColor("#2A323D"))
                    dividerHeight = rh.dpToPx(1)
                    layoutParams = android.widget.LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        rh.dpToPx(180)
                    )
                }

                val totalCard = android.widget.LinearLayout(ctx).apply {
                    orientation = android.widget.LinearLayout.HORIZONTAL
                    gravity = android.view.Gravity.CENTER_VERTICAL
                    background = android.graphics.drawable.GradientDrawable().apply {
                        setColor(Color.parseColor("#18222D"))
                        cornerRadius = rh.dpToPx(8).toFloat()
                        setStroke(rh.dpToPx(1), Color.argb(120, 41, 182, 246))
                    }
                    setPadding(rh.dpToPx(14), 0, rh.dpToPx(14), 0)
                    layoutParams = android.widget.LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        rh.dpToPx(48)
                    ).apply { topMargin = rh.dpToPx(12) }
                }
                val totalLabelTv = TextView(ctx).apply {
                    text = "Total"
                    textSize = 16f
                    setTypeface(null, android.graphics.Typeface.BOLD)
                    setTextColor(Color.parseColor("#B0BEC5"))
                    layoutParams = android.widget.LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { marginEnd = rh.dpToPx(8) }
                }
                val totalSummaryTv = TextView(ctx).apply {
                    text = "0g"
                    textSize = 22f
                    setTypeface(null, android.graphics.Typeface.BOLD)
                    setTextColor(Color.parseColor("#29B6F6"))
                    gravity = android.view.Gravity.END or android.view.Gravity.CENTER_VERTICAL
                    maxLines = 1
                    layoutParams = android.widget.LinearLayout.LayoutParams(
                        0,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        1f
                    ).apply {
                        marginStart = rh.dpToPx(8)
                    }
                }
                androidx.core.widget.TextViewCompat.setAutoSizeTextTypeUniformWithConfiguration(
                    totalSummaryTv,
                    12,
                    22,
                    1,
                    android.util.TypedValue.COMPLEX_UNIT_SP
                )

                totalCard.addView(totalLabelTv)
                totalCard.addView(totalSummaryTv)

                container.addView(topRow)
                container.addView(listView)
                container.addView(totalCard)

                fun updateDialogTitle() {
                    val totalCarbs = qwList.indices
                        .filter { checkedItems.getOrElse(it) { false } }
                        .sumOf { scaledCarbs(it) }
                    val totalECarbs = qwList.indices
                        .filter { checkedItems.getOrElse(it) { false } }
                        .sumOf { scaledECarbs(it) }
                    val grandTotal = totalCarbs + totalECarbs
                    if (totalECarbs > 0) {
                        val mainPart = "${grandTotal}g"
                        val detailPart = "（Carbs${totalCarbs}g+eCarbs${totalECarbs}g）"
                        val span = android.text.SpannableStringBuilder(mainPart + detailPart).apply {
                            setSpan(
                                android.text.style.RelativeSizeSpan(0.75f),
                                mainPart.length,
                                length,
                                android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                            )
                            setSpan(
                                android.text.style.StyleSpan(android.graphics.Typeface.NORMAL),
                                mainPart.length,
                                length,
                                android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                            )
                            setSpan(
                                android.text.style.ForegroundColorSpan(Color.parseColor("#B0BEC5")),
                                mainPart.length,
                                length,
                                android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                            )
                        }
                        totalSummaryTv.text = span
                    } else {
                        totalSummaryTv.text = "${totalCarbs}g"
                    }
                }

                fun showMultiplierInputDialog(origIdx: Int, onApplied: () -> Unit) {
                    val titleName = qwList.getOrNull(origIdx)?.buttonText()?.ifBlank { "Template" } ?: "Template"
                    val curMult = itemMultipliers.getOrElse(origIdx) { 1.0 }
                    val inputEt = android.widget.EditText(ctx).apply {
                        inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL
                        imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_DONE
                        gravity = android.view.Gravity.CENTER
                        textSize = 18f
                        setText(
                            if (kotlin.math.abs(curMult - curMult.toInt()) < 0.001) "${curMult.toInt()}.0"
                            else String.format(java.util.Locale.US, "%.2f", curMult).trimEnd('0').trimEnd('.')
                        )
                        setSelectAllOnFocus(true)
                        setOnClickListener { selectAll() }

                        fun normalizeInputText(warnAndSelectOnInvalid: Boolean = false) {
                            val raw = text.toString().trim()
                            if (raw.isEmpty()) {
                                if (warnAndSelectOnInvalid) {
                                    ToastUtils.warnToast(ctx, "Enter a multiplier between 0.1 and 10.0")
                                    requestFocus()
                                    selectAll()
                                }
                                return
                            }
                            val normalizedRaw = if (raw.startsWith(".")) "0$raw" else raw
                            val parsed = normalizedRaw.toDoubleOrNull()
                            if (parsed == null || parsed !in 0.1..10.0) {
                                if (warnAndSelectOnInvalid) {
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
                                normalizeInputText(warnAndSelectOnInvalid = true)
                                true
                            } else {
                                false
                            }
                        }
                        setOnFocusChangeListener { _, hasFocus ->
                            if (!hasFocus) {
                                normalizeInputText(warnAndSelectOnInvalid = false)
                            }
                        }
                    }
                    val box = android.widget.LinearLayout(ctx).apply {
                        orientation = android.widget.LinearLayout.HORIZONTAL
                        gravity = android.view.Gravity.CENTER
                        setPadding(rh.dpToPx(24), rh.dpToPx(16), rh.dpToPx(24), rh.dpToPx(8))
                        addView(TextView(ctx).apply {
                            text = "× "
                            textSize = 18f
                            setTypeface(null, android.graphics.Typeface.BOLD)
                        })
                        addView(inputEt, android.widget.LinearLayout.LayoutParams(rh.dpToPx(110), ViewGroup.LayoutParams.WRAP_CONTENT))
                    }
                    val multDlg = androidx.appcompat.app.AlertDialog.Builder(ctx)
                        .setTitle("Multiplier: $titleName")
                        .setView(box)
                        .setPositiveButton("OK", null)
                        .setNegativeButton("Cancel", null)
                        .create()
                    multDlg.setCanceledOnTouchOutside(false)
                    multDlg.show()
                    multDlg.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE)?.setOnClickListener {
                        val raw = inputEt.text.toString().trim()
                        val normalizedRaw = if (raw.startsWith(".")) "0$raw" else raw
                        val parsed = normalizedRaw.toDoubleOrNull()
                        if (parsed != null && parsed in 0.1..10.0) {
                            val rounded = kotlin.math.round(parsed * 100.0) / 100.0
                            if (origIdx in itemMultipliers.indices) {
                                itemMultipliers[origIdx] = rounded
                            }
                            multDlg.dismiss()
                            onApplied()
                        } else {
                            ToastUtils.warnToast(ctx, "Enter a multiplier between 0.1 and 10.0")
                            inputEt.requestFocus()
                            inputEt.selectAll()
                        }
                    }
                }

                fun refreshFilteredList(query: String) {
                    val q = query.trim().lowercase()
                    visibleIndices.clear()
                    val displayLabels = ArrayList<String>()
                    for (i in qwList.indices) {
                        val title = qwList[i].buttonText().ifBlank { "(Unnamed)" }
                        val isChecked = checkedItems.getOrElse(i) { false }
                        val mult = itemMultipliers.getOrElse(i) { 1.0 }
                        val carbs = if (isChecked && kotlin.math.abs(mult - 1.0) > 0.001) scaledCarbs(i) else qwList[i].carbs()
                        val eCarbs = if (qwList[i].useEcarbs() == 0) {
                            if (isChecked && kotlin.math.abs(mult - 1.0) > 0.001) scaledECarbs(i) else qwList[i].carbs2()
                        } else 0
                        val carbPart = when {
                            carbs > 0 && eCarbs > 0 -> "${carbs}g + e:${eCarbs}g"
                            carbs > 0 -> "${carbs}g"
                            eCarbs > 0 -> "e:${eCarbs}g"
                            else -> ""
                        }
                        val label = if (carbPart.isNotEmpty()) "$title  ($carbPart)" else title
                        if (q.isEmpty() || title.lowercase().contains(q) || label.lowercase().contains(q)) {
                            visibleIndices.add(i)
                            displayLabels.add(label)
                        }
                    }
                    fun performMove(fromIdx: Int, toIdx: Int, toastMsg: String? = null) {
                        if (fromIdx !in qwList.indices || toIdx !in qwList.indices || fromIdx == toIdx) return
                        val checkedMap = qwList.indices
                            .filter { checkedItems.getOrElse(it) { false } }
                            .associate { qwList[it].storage.toString() to itemMultipliers.getOrElse(it) { 1.0 } }
                        quickWizard.move(fromIdx, toIdx)
                        qwList = quickWizard.list().toList()
                        checkedItems = BooleanArray(qwList.size) { idx ->
                            qwList[idx].storage.toString() in checkedMap
                        }
                        itemMultipliers = DoubleArray(qwList.size) { idx ->
                            checkedMap[qwList[idx].storage.toString()] ?: 1.0
                        }
                        refreshFilteredList(if (isSortMode) "" else (searchBox.text?.toString() ?: ""))
                        if (toastMsg != null) {
                            ToastUtils.okToast(ctx, toastMsg)
                        }
                    }

                    listView.adapter = object : android.widget.ArrayAdapter<String>(
                        ctx,
                        android.R.layout.simple_list_item_multiple_choice,
                        displayLabels
                    ) {
                        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                            val baseView = super.getView(position, null, parent)
                            (baseView as? android.widget.CheckedTextView)?.apply {
                                textSize = 14f
                                minHeight = rh.dpToPx(38)
                                setPadding(rh.dpToPx(8), 0, rh.dpToPx(8), 0)
                            }
                            val origIdx = visibleIndices.getOrNull(position) ?: return baseView
                            if (!isSortMode) {
                                val isChecked = checkedItems.getOrElse(origIdx) { false }
                                val row = android.widget.LinearLayout(ctx).apply {
                                    orientation = android.widget.LinearLayout.HORIZONTAL
                                    gravity = android.view.Gravity.CENTER_VERTICAL
                                    minimumHeight = rh.dpToPx(40)
                                    setPadding(rh.dpToPx(8), 0, rh.dpToPx(6), 0)
                                }
                                val cb = android.widget.CheckBox(ctx).apply {
                                    this.isChecked = isChecked
                                    isFocusable = false
                                    isClickable = false
                                }
                                val labelTv = TextView(ctx).apply {
                                    text = displayLabels.getOrElse(position) { "" }
                                    textSize = 14f
                                    setTextColor(Color.WHITE)
                                    setPadding(rh.dpToPx(6), 0, rh.dpToPx(4), 0)
                                    layoutParams = android.widget.LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                                }
                                row.addView(cb)
                                row.addView(labelTv)

                                if (isChecked) {
                                    val mult = itemMultipliers.getOrElse(origIdx) { 1.0 }
                                    val isModified = kotlin.math.abs(mult - 1.0) > 0.001

                                    fun makeStepBtn(symbol: String): TextView = TextView(ctx).apply {
                                        text = symbol
                                        textSize = 17f
                                        setTypeface(null, android.graphics.Typeface.BOLD)
                                        gravity = android.view.Gravity.CENTER
                                        setTextColor(Color.parseColor("#29B6F6"))
                                        background = android.graphics.drawable.GradientDrawable().apply {
                                            setColor(Color.parseColor("#1E242B"))
                                            setStroke(rh.dpToPx(1), Color.parseColor("#38444D"))
                                            cornerRadius = rh.dpToPx(6).toFloat()
                                        }
                                        layoutParams = android.widget.LinearLayout.LayoutParams(rh.dpToPx(36), rh.dpToPx(36))
                                        isFocusable = false
                                    }

                                    val minusBtn = makeStepBtn("-").apply {
                                        setOnClickListener {
                                            val next = (kotlin.math.round((mult - 0.25) * 100.0) / 100.0).coerceAtLeast(0.25)
                                            itemMultipliers[origIdx] = next
                                            refreshFilteredList(searchBox.text?.toString() ?: "")
                                            updateDialogTitle()
                                        }
                                    }
                                    val multBadge = TextView(ctx).apply {
                                        text = formatMult(mult)
                                        textSize = 13.5f
                                        setTypeface(null, android.graphics.Typeface.BOLD)
                                        gravity = android.view.Gravity.CENTER
                                        minWidth = rh.dpToPx(52)
                                        setTextColor(if (isModified) Color.BLACK else Color.WHITE)
                                        background = android.graphics.drawable.GradientDrawable().apply {
                                            setColor(if (isModified) Color.parseColor("#29B6F6") else Color.parseColor("#263238"))
                                            setStroke(rh.dpToPx(1), Color.parseColor("#29B6F6"))
                                            cornerRadius = rh.dpToPx(6).toFloat()
                                        }
                                        setPadding(rh.dpToPx(8), 0, rh.dpToPx(8), 0)
                                        layoutParams = android.widget.LinearLayout.LayoutParams(
                                            ViewGroup.LayoutParams.WRAP_CONTENT,
                                            rh.dpToPx(36)
                                        ).apply {
                                            marginStart = rh.dpToPx(4)
                                            marginEnd = rh.dpToPx(4)
                                        }
                                        isFocusable = false
                                        setOnClickListener {
                                            showMultiplierInputDialog(origIdx) {
                                                refreshFilteredList(searchBox.text?.toString() ?: "")
                                                updateDialogTitle()
                                            }
                                        }
                                    }
                                    val plusBtn = makeStepBtn("+").apply {
                                        setOnClickListener {
                                            val next = (kotlin.math.round((mult + 0.25) * 100.0) / 100.0).coerceAtMost(10.0)
                                            itemMultipliers[origIdx] = next
                                            refreshFilteredList(searchBox.text?.toString() ?: "")
                                            updateDialogTitle()
                                        }
                                    }
                                    row.addView(minusBtn)
                                    row.addView(multBadge)
                                    row.addView(plusBtn)
                                }
                                return row
                            }

                            val row = android.widget.LinearLayout(ctx).apply {
                                orientation = android.widget.LinearLayout.HORIZONTAL
                                gravity = android.view.Gravity.CENTER_VERTICAL
                                minimumHeight = rh.dpToPx(40)
                            }
                            (baseView as? android.widget.CheckedTextView)?.apply {
                                checkMarkDrawable = null
                                layoutParams = android.widget.LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                            }
                            row.addView(baseView)

                            fun makeMoveBtn(label: String, enabled: Boolean): TextView = TextView(ctx).apply {
                                text = label
                                textSize = 15f
                                setTypeface(null, android.graphics.Typeface.BOLD)
                                gravity = android.view.Gravity.CENTER
                                setTextColor(if (enabled) Color.parseColor("#29B6F6") else Color.parseColor("#455A64"))
                                background = android.graphics.drawable.GradientDrawable().apply {
                                    setColor(Color.parseColor("#1E242B"))
                                    setStroke(rh.dpToPx(1), if (enabled) Color.parseColor("#38444D") else Color.parseColor("#263238"))
                                    cornerRadius = rh.dpToPx(6).toFloat()
                                }
                                layoutParams = android.widget.LinearLayout.LayoutParams(rh.dpToPx(36), rh.dpToPx(32)).apply {
                                    marginStart = rh.dpToPx(6)
                                }
                                isEnabled = enabled
                            }

                            val canUp = origIdx > 0
                            val upBtn = makeMoveBtn("↑", canUp).apply {
                                if (canUp) {
                                    setOnClickListener { performMove(origIdx, origIdx - 1) }
                                    setOnLongClickListener {
                                        val name = qwList[origIdx].buttonText().ifBlank { "Item" }
                                        performMove(origIdx, 0, "Moved \"$name\" to top")
                                        true
                                    }
                                }
                            }
                            val canDown = origIdx < qwList.lastIndex
                            val downBtn = makeMoveBtn("↓", canDown).apply {
                                if (canDown) {
                                    setOnClickListener { performMove(origIdx, origIdx + 1) }
                                    setOnLongClickListener {
                                        val name = qwList[origIdx].buttonText().ifBlank { "Item" }
                                        performMove(origIdx, qwList.lastIndex, "Moved \"$name\" to bottom")
                                        true
                                    }
                                }
                            }
                            row.addView(upBtn)
                            row.addView(downBtn)
                            return row
                        }
                    }
                    for (pos in visibleIndices.indices) {
                        listView.setItemChecked(pos, checkedItems.getOrElse(visibleIndices[pos]) { false })
                    }
                }
                refreshListRef = { q -> refreshFilteredList(q) }

                sortBtnRef?.setOnClickListener {
                    isSortMode = !isSortMode
                    if (isSortMode) {
                        searchBox.setText("")
                        searchBox.isEnabled = false
                        searchBox.hint = "Sorting mode..."
                        sortBtnRef?.text = "DONE"
                        sortBtnRef?.background = android.graphics.drawable.GradientDrawable().apply {
                            setColor(Color.parseColor("#29B6F6"))
                            setStroke(rh.dpToPx(1), Color.parseColor("#29B6F6"))
                            cornerRadius = rh.dpToPx(6).toFloat()
                        }
                        sortBtnRef?.setTextColor(Color.BLACK)
                    } else {
                        searchBox.isEnabled = true
                        searchBox.hint = "Search templates..."
                        sortBtnRef?.text = "SORT"
                        sortBtnRef?.background = android.graphics.drawable.GradientDrawable().apply {
                            setColor(Color.argb(65, 41, 182, 246))
                            setStroke(rh.dpToPx(1), Color.parseColor("#29B6F6"))
                            cornerRadius = rh.dpToPx(6).toFloat()
                        }
                        sortBtnRef?.setTextColor(Color.WHITE)
                    }
                    updateHistoryBtnStyle()
                    refreshListRef?.invoke(if (isSortMode) "" else (searchBox.text?.toString() ?: ""))
                }

                historyBtn.setOnClickListener {
                    if (isSortMode) return@setOnClickListener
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
                    val histListView = android.widget.ListView(ctx).apply {
                        choiceMode = android.widget.ListView.CHOICE_MODE_MULTIPLE
                        divider = android.graphics.drawable.ColorDrawable(Color.parseColor("#2A323D"))
                        dividerHeight = rh.dpToPx(1)
                        setPadding(rh.dpToPx(12), rh.dpToPx(6), rh.dpToPx(12), rh.dpToPx(6))
                    }
                    fun rebuildHistAdapter() {
                        histListView.adapter = object : android.widget.ArrayAdapter<String>(
                            ctx,
                            android.R.layout.simple_list_item_multiple_choice,
                            displayRows
                        ) {
                            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                                val v = super.getView(position, convertView, parent)
                                (v as? android.widget.CheckedTextView)?.apply {
                                    textSize = 14f
                                    setTextColor(Color.WHITE)
                                    minHeight = rh.dpToPx(40)
                                    setPadding(rh.dpToPx(8), rh.dpToPx(4), rh.dpToPx(8), rh.dpToPx(4))
                                }
                                return v
                            }
                        }
                        for (idx in selectedHistFlags.indices) {
                            histListView.setItemChecked(idx, selectedHistFlags[idx])
                        }
                    }
                    rebuildHistAdapter()
                    histListView.setOnItemClickListener { _, _, pos, _ ->
                        if (pos in selectedHistFlags.indices) {
                            selectedHistFlags[pos] = histListView.isItemChecked(pos)
                        }
                    }

                    val histDlg = androidx.appcompat.app.AlertDialog.Builder(ctx)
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
                            refreshFilteredList(searchBox.text?.toString() ?: "")
                            updateDialogTitle()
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
                    val btnAccent = rh.gac(ctx, android.R.attr.colorAccent)
                    histDlg.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE)?.setTextColor(btnAccent)
                    histDlg.getButton(androidx.appcompat.app.AlertDialog.BUTTON_NEUTRAL)?.setTextColor(btnAccent)
                    histDlg.getButton(androidx.appcompat.app.AlertDialog.BUTTON_NEGATIVE)?.apply {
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

                listView.setOnItemClickListener { _, _, pos, _ ->
                    if (isSortMode) return@setOnItemClickListener
                    val origIdx = visibleIndices.getOrNull(pos) ?: return@setOnItemClickListener
                    if (origIdx in checkedItems.indices) {
                        val nextChecked = !checkedItems[origIdx]
                        checkedItems[origIdx] = nextChecked
                        if (!nextChecked && origIdx in itemMultipliers.indices) {
                            itemMultipliers[origIdx] = 1.0
                        }
                    }
                    refreshFilteredList(searchBox.text?.toString() ?: "")
                    updateDialogTitle()
                }

                var editingOrigIdx = -1

                listView.setOnItemLongClickListener { _, _, pos, _ ->
                    val origIdx = visibleIndices.getOrNull(pos) ?: return@setOnItemLongClickListener true
                    if (origIdx !in qwList.indices) return@setOnItemLongClickListener true
                    editingOrigIdx = origIdx
                    try {
                        val dlgClass = Class.forName("app.aaps.ui.dialogs.EditQuickWizardDialog")
                        val dlg = dlgClass.getDeclaredConstructor().newInstance() as androidx.fragment.app.DialogFragment
                        dlg.arguments = (dlg.arguments ?: Bundle()).apply {
                            putInt("position", origIdx)
                            putInt("index", origIdx)
                        }
                        dlg.show(childFragmentManager, "EditQuickWizardDialog")
                    } catch (e: Exception) {
                        fabricPrivacy.logException(e)
                    }
                    true
                }

                searchBox.addTextChangedListener(object : android.text.TextWatcher {
                    override fun afterTextChanged(s: android.text.Editable?) {
                        val q = s?.toString() ?: ""
                        clearBtn.visibility = if (q.isEmpty()) View.GONE else View.VISIBLE
                        refreshFilteredList(q)
                    }
                    override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                    override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                })

                fun reloadTemplatesIfChanged(force: Boolean = false) {
                    val latestList = quickWizard.list().toList()
                    val isChanged = force || latestList.size != qwList.size || latestList.indices.any { idx ->
                        val oldE = qwList[idx]
                        val newE = latestList[idx]
                        oldE.storage.toString() != newE.storage.toString()
                    }
                    if (isChanged) {
                        val checkedMap = qwList.indices
                            .filter { checkedItems.getOrElse(it) { false } }
                            .associate { qwList[it].storage.toString() to itemMultipliers.getOrElse(it) { 1.0 } }
                            .toMutableMap()
                        if (latestList.size == qwList.size && editingOrigIdx in qwList.indices) {
                            val wasEditingChecked = checkedItems.getOrElse(editingOrigIdx) { false }
                            if (wasEditingChecked) {
                                checkedMap[latestList[editingOrigIdx].storage.toString()] =
                                    itemMultipliers.getOrElse(editingOrigIdx) { 1.0 }
                            }
                        }
                        editingOrigIdx = -1
                        qwList = latestList
                        checkedItems = BooleanArray(qwList.size) { idx ->
                            qwList[idx].storage.toString() in checkedMap
                        }
                        itemMultipliers = DoubleArray(qwList.size) { idx ->
                            checkedMap[qwList[idx].storage.toString()] ?: 1.0
                        }
                        refreshFilteredList(searchBox.text?.toString() ?: "")
                        updateDialogTitle()
                    }
                }

                refreshFilteredList("")

                val fmLifecycleCb = object : androidx.fragment.app.FragmentManager.FragmentLifecycleCallbacks() {
                    override fun onFragmentDestroyed(fm: androidx.fragment.app.FragmentManager, f: androidx.fragment.app.Fragment) {
                        if (f.javaClass.simpleName == "EditQuickWizardDialog") {
                            reloadTemplatesIfChanged(force = true)
                        }
                    }
                }
                childFragmentManager.registerFragmentLifecycleCallbacks(fmLifecycleCb, false)

                val qwTitleRow = android.widget.LinearLayout(ctx).apply {
                    orientation = android.widget.LinearLayout.HORIZONTAL
                    gravity = android.view.Gravity.CENTER_VERTICAL
                    setPadding(rh.dpToPx(24), rh.dpToPx(18), rh.dpToPx(18), rh.dpToPx(4))
                    val titleTv = TextView(ctx).apply {
                        text = "QuickWizard"
                        textSize = 20f
                        setTypeface(null, android.graphics.Typeface.BOLD)
                        layoutParams = android.widget.LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    }
                    val infoBtn = android.widget.LinearLayout(ctx).apply {
                        gravity = android.view.Gravity.CENTER
                        setPadding(rh.dpToPx(8), rh.dpToPx(6), rh.dpToPx(8), rh.dpToPx(6))
                        contentDescription = "QuickWizard Help"
                        isClickable = true
                        isFocusable = true
                        addView(
                            android.widget.ImageView(ctx).apply {
                                setImageDrawable(OverviewMenusImpl.createCrispInfoIconDrawable(titleTv.currentTextColor, rh.dpToPx(1.5f).toFloat()))
                                scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
                            },
                            android.widget.LinearLayout.LayoutParams(rh.dpToPx(20), rh.dpToPx(20))
                        )
                        setOnClickListener {
                            val helpHtml = """
                                <b>【QuickWizard 一覧の使い方】</b><br/><br/>
                                ・<b>検索バー</b>：テンプレート名や糖質量で素早く絞り込めます。<br/>
                                ・<b>HIST（直近履歴復元）</b>：直近10件までの選択セット（複数メニュー＋個別倍率）から選択して <b>OK</b> で一括復元できます（復元後の追加・解除・倍率微調整も可能）。<br/>
                                ・<b>SORT（並び替え）</b>：並び替えモードになり、各行の <b>↑</b> / <b>↓</b> ボタンで順序を変更できます（<b>短押し</b>で1つ移動、<b>長押し</b>で先頭・末尾へ一発移動。完了時は <b>DONE</b> を押します）。<br/>
                                ・<b>+NEW（追加）</b>：新しい食事テンプレートを新規登録します。<br/><br/>
                                ・<b>タップ（選択）＆ 個別倍率（- / ×1.0 / +）</b>：項目をタップしてチェックを入れると右側に倍率ボタンが表示されます。<b>- / +</b> で0.25刻みの調整、中央の <b>×1.0</b> タップで任意の倍率（0.1〜10.0）を直接入力でき、各項目ごとに比例計算された糖質量が下部の <b>Total</b> に自動合算されます。<br/>
                                ・<b>長押し（編集・複製・削除）</b>：登録済みテンプレートを長押しすると編集画面が開き、数値の変更・<b>DUPLICATE</b>（複製）・<b>DELETE</b>（削除）が行えます。
                            """.trimIndent()
                            androidx.appcompat.app.AlertDialog.Builder(ctx)
                                .setTitle("QuickWizard ガイド")
                                .setMessage(app.aaps.core.utils.HtmlHelper.fromHtml(helpHtml))
                                .setPositiveButton("Close", null)
                                .show()
                        }
                    }
                    addView(titleTv)
                    addView(infoBtn)
                }

                val dialog = androidx.appcompat.app.AlertDialog.Builder(ctx)
                    .setCustomTitle(qwTitleRow)
                    .setView(container)
                    .setPositiveButton("OK") { _, _ ->
                        val selectedIndices = qwList.indices.filter { checkedItems.getOrElse(it) { false } }
                        if (selectedIndices.isEmpty()) return@setPositiveButton
                        saveQwHistoryEntry(selectedIndices)

                        val selCarbs = selectedIndices.sumOf { scaledCarbs(it) }
                        val selECarbs = selectedIndices.sumOf { scaledECarbs(it) }
                        val totalCarbs = selCarbs + selECarbs
                        val namesPart = selectedIndices
                            .mapNotNull { idx ->
                                val baseName = qwList[idx].buttonText().trim()
                                if (baseName.isEmpty()) return@mapNotNull null
                                val mult = itemMultipliers.getOrElse(idx) { 1.0 }
                                if (kotlin.math.abs(mult - 1.0) > 0.001) "$baseName(${formatMult(mult)})" else baseName
                            }
                            .joinToString(" + ")
                        val combinedNotes = if (selECarbs > 0) {
                            val breakdown = "（Carbs${selCarbs}g+eCarbs${selECarbs}g）"
                            if (namesPart.isNotEmpty()) "$namesPart$breakdown" else breakdown
                        } else {
                            namesPart
                        }

                        uiInteraction.runWizardDialog(childFragmentManager, totalCarbs, combinedNotes)
                    }
                    .setNegativeButton("Cancel", null)
                    .create()
                dialog.setCanceledOnTouchOutside(false)
                dialog.setOnDismissListener {
                    childFragmentManager.unregisterFragmentLifecycleCallbacks(fmLifecycleCb)
                }
                dialog.show()
                dialog.window?.decorView?.viewTreeObserver?.addOnWindowFocusChangeListener { hasFocus ->
                    if (hasFocus) {
                        reloadTemplatesIfChanged()
                    }
                }
            }
        }
    }

    override fun onLongClick(v: View?): Boolean {
        return false
    }

    private fun scheduleUpdateGUI() {
        if (!isAdded) return
        handler.post { refreshAll() }
    }

    private fun updateTime() {
        runOnUiThread {
            _binding?.let { b ->
                b.infoLayout.time.text = dateUtil.timeString(System.currentTimeMillis())
            }
        }
    }

    private fun updateSensitivity() {
    }

    @Volatile private var cachedGraphBoluses: List<app.aaps.core.data.model.BS> = emptyList()
    @Volatile private var cachedGraphCarbs: List<Pair<Long, Double>> = emptyList()

    private fun updateGraph() {
        if (!isAdded || _binding == null || isTreatmentDialogOpen) return
        handler.post {
            try {
                val nowBg = dateUtil.now()
                val hBg = overviewData.rangeToDisplay.coerceIn(1, 24)
                val halfBg = (hBg * 3600_000L) / 2L
                val rawBoluses: Any? = persistenceLayer.getBolusesFromTimeToTime(nowBg - halfBg - 7 * 3600_000L, nowBg + halfBg, true)
                cachedGraphBoluses = when (rawBoluses) {
                    is List<*> -> rawBoluses.filterIsInstance<app.aaps.core.data.model.BS>()
                    is io.reactivex.rxjava3.core.Single<*> -> (rawBoluses.blockingGet() as? List<*>)?.filterIsInstance<app.aaps.core.data.model.BS>() ?: emptyList()
                    else -> emptyList()
                }
                val rawCarbs = persistenceLayer.getCarbsFromTimeToTimeExpanded(nowBg - halfBg - 4 * 3600_000L, nowBg + halfBg, true)
                cachedGraphCarbs = rawCarbs.mapNotNull { c ->
                    if (c.amount > 0.0) Pair(c.timestamp, c.amount) else null
                }
            } catch (_: Exception) {}
            runOnUiThread {
                drawGraphOnUi()
            }
        }
    }

    private fun drawGraphOnUi() {
        if (!isAdded || _binding == null) return
        try {
            val hours = overviewData.rangeToDisplay.coerceIn(1, 24)
            val nowForRange = dateUtil.now()
            val halfSpanMs = (hours * 3600_000L) / 2L
            overviewData.fromTime = nowForRange - halfSpanMs
            overviewData.endTime = nowForRange + halfSpanMs
            val displayEndTime = overviewData.endTime
            binding.graphsLayout.scaleButton.text = overviewMenus.scaleString(hours)

            val graphData = graphDataProvider.get().with(binding.graphsLayout.bgGraph, overviewData)
            graphData.formatAxis(overviewData.fromTime, displayEndTime)
            ensureHourlyAxisLabelOverlay(binding.graphsLayout.bgGraph)
            
            try {
                val ctxSafe = context
                if (ctxSafe != null) {
                    val spTir = ctxSafe.getSharedPreferences("mdi_graph_prefs", android.content.Context.MODE_PRIVATE)
                    val curYMax = spTir.getFloat("y_axis_max_mgdl", 280f).toDouble().coerceIn(150.0, 450.0)
                    val rawLow = spTir.getFloat("tir_low_mgdl", 70f).toDouble()
                    val rawHigh = spTir.getFloat("tir_high_mgdl", 180f).toDouble()
                    val effectiveLow = rawLow.coerceAtMost((curYMax - 10.0).coerceAtLeast(40.0))
                    val effectiveHigh = rawHigh.coerceIn(effectiveLow + 5.0, curYMax)
                    graphData.addInRangeArea(overviewData.fromTime, displayEndTime, effectiveLow, effectiveHigh)
                }
            } catch (_: Exception) {}
            if (overviewMenus.setting.isEmpty() || overviewMenus.setting[0].none { it }) {
                overviewMenus.loadGraphConfig()
            }
            val mainGraphFlags = overviewMenus.setting.firstOrNull()
            val showPredictions = mainGraphFlags?.getOrNull(0) ?: (overviewMenus.isEnabledIn(OverviewMenus.CharType.PRE) >= 0)
            val showTreatments = mainGraphFlags?.getOrNull(1) ?: (overviewMenus.isEnabledIn(OverviewMenus.CharType.TREAT) >= 0)
            val showLongActingBasal = mainGraphFlags?.getOrNull(2) ?: (overviewMenus.isEnabledIn(OverviewMenus.CharType.BAS) >= 0)
            val showPredictedIob = mainGraphFlags?.getOrNull(3) ?: true
            val showActiveInsulin = mainGraphFlags?.getOrNull(4) ?: true

            graphData.addBgReadings(showPredictions, context)
            if (showTreatments) {
                graphData.addTreatments(context)
            }
            graphData.addNowLine(dateUtil.now())
            graphData.setNumVerticalLabels()
            
            binding.graphsLayout.bgGraph.layoutParams?.height = rh.dpToPx(320)
            binding.graphsLayout.bgGraph.requestLayout()

            graphData.performUpdate()

            val spGraph = requireContext().getSharedPreferences("mdi_graph_prefs", android.content.Context.MODE_PRIVATE)
            val savedMaxMgdl = spGraph.getFloat("y_axis_max_mgdl", 280f).toDouble().coerceIn(150.0, 450.0)
            val configuredMaxY = if (profileFunction.getUnits() == app.aaps.core.data.model.GlucoseUnit.MGDL) savedMaxMgdl else savedMaxMgdl * Constants.MGDL_TO_MMOLL
            val viewport = binding.graphsLayout.bgGraph.viewport
            viewport.isYAxisBoundsManual = true
            viewport.setMinY(0.0)
            viewport.setMaxY(configuredMaxY)
                val baseMinY = 40.0
                val baseMaxY = configuredMaxY
                val bandHeight = (baseMaxY * 0.85 - baseMinY).coerceAtLeast(10.0)

            // 1. 持効型インスリン（Lantus 24h / Tresiba 42h）の薬物動態カーブを動的に計算しグラフ完全右端まで描画
            try {
                val rightEdgeMs = displayEndTime
                val maxDurMs = 42 * 3600_000L

                val events = ArrayList<app.aaps.core.data.model.TE>()
                for (m in persistenceLayer.javaClass.methods) {
                    val pTypes = m.parameterTypes
                    val isLong0 = pTypes.isNotEmpty() && (pTypes[0] == Long::class.javaPrimitiveType || pTypes[0] == java.lang.Long::class.java)
                    val isLong1 = pTypes.size >= 2 && (pTypes[1] == Long::class.javaPrimitiveType || pTypes[1] == java.lang.Long::class.java)
                    if (m.name.contains("TherapyEvent", ignoreCase = true) && isLong0 && isLong1) {
                        try {
                            val rawRes = when (pTypes.size) {
                                2 -> m.invoke(persistenceLayer, overviewData.fromTime - maxDurMs, rightEdgeMs + maxDurMs)
                                3 -> if (pTypes[2] == Boolean::class.javaPrimitiveType || pTypes[2] == java.lang.Boolean::class.java)
                                    m.invoke(persistenceLayer, overviewData.fromTime - maxDurMs, rightEdgeMs + maxDurMs, false)
                                else null
                                else -> null
                            }
                          val listRes = when (rawRes) {
                              is List<*> -> rawRes
                              is io.reactivex.rxjava3.core.Single<*> -> rawRes.blockingGet() as? List<*>
                              is io.reactivex.rxjava3.core.Maybe<*> -> rawRes.blockingGet() as? List<*>
                              is io.reactivex.rxjava3.core.Flowable<*> -> rawRes.blockingFirst() as? List<*>
                              is io.reactivex.rxjava3.core.Observable<*> -> rawRes.blockingFirst() as? List<*>
                              else -> null
                          }
                          if (!listRes.isNullOrEmpty()) {
                              events.addAll(listRes.filterIsInstance<app.aaps.core.data.model.TE>())
                              break
                          }
                      } catch (_: Exception) {}
                  }
              }

              data class LongActingDose(val startMs: Long, val units: Double, val durHours: Double, val peakHours: Double)
              val doses = ArrayList<LongActingDose>()
              for (ev in events) {
                  val noteStr = ev.note ?: continue
                  val isLantus = noteStr.startsWith("Lantus:", ignoreCase = true)
                  val isTresiba = noteStr.startsWith("Tresiba:", ignoreCase = true)
                  if (isLantus || isTresiba) {
                      val afterColon = noteStr.substringAfter(":").trim()
                      val numStr = Regex("""[0-9]+(\.[0-9]+)?""").find(afterColon)?.value ?: ""
                      val units = numStr.toDoubleOrNull() ?: 0.0
                      if (units > 0.0) {
                          if (isTresiba) {
                              doses.add(LongActingDose(ev.timestamp, units, 42.0, 12.0))
                          } else {
                              doses.add(LongActingDose(ev.timestamp, units, 24.0, 8.0))
                          }
                      }
                  }
              }

              // 投与直後 0.0 からピーク時間（Lantus 8h / Tresiba 12h）で頂点 1.0 をとり作用終了時に 0.0 へ戻る山なり形状関数
              fun calcLongActingShape(d: LongActingDose, elapsedHours: Double): Double {
                  if (elapsedHours <= 0.0 || elapsedHours >= d.durHours) return 0.0
                  return if (elapsedHours <= d.peakHours) {
                      val r = elapsedHours / d.peakHours
                      kotlin.math.sin(r * Math.PI / 2.0)
                  } else {
                      val r = (elapsedHours - d.peakHours) / (d.durHours - d.peakHours)
                      kotlin.math.cos(r * Math.PI / 2.0).coerceAtLeast(0.0)
                  }
              }

              // ヘッダー表示用の現在基礎レート（面積＝units）
              fun calcLongActingRate(d: LongActingDose, elapsedHours: Double): Double {
                  val shape = calcLongActingShape(d, elapsedHours)
                  if (shape <= 0.0) return 0.0
                  val avgFactor = 2.0 / Math.PI
                  return (d.units / (d.durHours * avgFactor)) * shape
              }

              val nowMs = dateUtil.now()
              var nowSumRate = 0.0
              for (d in doses) {
                  nowSumRate += calcLongActingRate(d, (nowMs - d.startMs) / 3600_000.0)
              }
              currentMdiBasalRate = nowSumRate
              binding.infoLayout.baseBasal.text = "${decimalFormatter.to2Decimal(nowSumRate)} U/h"

              if (showLongActingBasal && doses.isNotEmpty()) {
                  val firstStartMs = doses.minOf { it.startMs }
                  val plotStartMs = maxOf(overviewData.fromTime, firstStartMs)
                  if (plotStartMs < rightEdgeMs) {
                      val stepMs = 15 * 60 * 1000L
                      val timePoints = ArrayList<Long>()
                      var curT = plotStartMs
                      while (curT < rightEdgeMs) {
                          timePoints.add(curT)
                          curT += stepMs
                      }
                      timePoints.add(rightEdgeMs)

                      // ボーラス（IOB曲線）と同じ「単位数(U)基準＋超過時オートスケール（40の85%＝34.0へ縮尺）」
                      val unitCurveList = ArrayList<Pair<Long, Double>>()
                      for (ts in timePoints) {
                          var sumEffectiveUnits = 0.0
                          for (d in doses) {
                              sumEffectiveUnits += d.units * calcLongActingShape(d, (ts - d.startMs) / 3600_000.0)
                          }
                          unitCurveList.add(Pair(ts, sumEffectiveUnits))
                      }

                      val maxEffectiveUnits = unitCurveList.maxOfOrNull { it.second } ?: 0.0
                      val refUnitScale = maxOf(10.0, maxEffectiveUnits)
                      val maxBasalHeight = if (profileFunction.getUnits() == app.aaps.core.data.model.GlucoseUnit.MGDL) 34.0 else 34.0 * Constants.MGDL_TO_MMOLL
                      val basalPoints = ArrayList<com.jjoe64.graphview.series.DataPoint>()
                      if (firstStartMs >= overviewData.fromTime) {
                          basalPoints.add(com.jjoe64.graphview.series.DataPoint(firstStartMs.toDouble(), 0.0))
                      }
                      for ((ts, effU) in unitCurveList) {
                          if (ts == firstStartMs && firstStartMs >= overviewData.fromTime) continue
                          val ratio = (effU / refUnitScale).coerceAtLeast(0.0)
                          val yVal = if (effU <= 0.0) 0.0 else ratio * maxBasalHeight
                          basalPoints.add(com.jjoe64.graphview.series.DataPoint(ts.toDouble(), yVal))
                      }
                      if (basalPoints.size >= 2) {
                          val longBasalSeries = com.jjoe64.graphview.series.LineGraphSeries(basalPoints.toTypedArray()).apply {
                              color = android.graphics.Color.parseColor("#1976D2")
                              thickness = 3
                              isDrawBackground = true
                              backgroundColor = android.graphics.Color.argb(145, 21, 101, 192)
                          }
                          binding.graphsLayout.bgGraph.addSeries(longBasalSeries)
                      }
                  }
              }
            } catch (_: Exception) {}

            // 2. 目標血糖値ライン（黄緑線）を右端まで延長
            try {
                val profile = profileFunction.getProfile()
                if (profile != null) {
                    val activeTT = persistenceLayer.getTemporaryTargetActiveAt(dateUtil.now())
                    val targetBg = if (activeTT != null) {
                        (activeTT.lowTarget + activeTT.highTarget) / 2.0
                    } else {
                        (profile.getTargetLowMgdl() + profile.getTargetHighMgdl()) / 2.0
                    }
                    val targetLinePoints = arrayOf(
                        com.jjoe64.graphview.series.DataPoint(overviewData.fromTime.toDouble(), targetBg),
                        com.jjoe64.graphview.series.DataPoint(displayEndTime.toDouble(), targetBg)
                    )
                    val fullTargetSeries = com.jjoe64.graphview.series.LineGraphSeries(targetLinePoints).apply {
                        color = android.graphics.Color.parseColor("#76FF03")
                        thickness = 3
                    }
                    binding.graphsLayout.bgGraph.addSeries(fullTargetSeries)
                }
            } catch (_: Exception) {}

            // 3. カーボ（糖質）消化カーブをカーボ数値と同じ赤オレンジ色で描画（BGなし時の未吸収Carbsフォールバック対応）
            if (showTreatments) try {
                val nowMs = dateUtil.now()
                val cobPoints = ArrayList<com.jjoe64.graphview.series.DataPoint>()
                val stepMs = 5 * 60 * 1000L
                val cobVal = iobCobCalculator.getCobInfo("OverviewFragment").displayCob ?: 0.0

                data class CarbEntry(val ts: Long, val amt: Double, val durMs: Long)
                val activeCarbs = ArrayList<CarbEntry>()
                try {
                    for ((cTs, cAmt) in cachedGraphCarbs) {
                        if (cAmt > 0.0) {
                            val durMs = (cAmt * 4.5 * 60_000.0).toLong().coerceIn(60 * 60_000L, 4 * 3600_000L)
                            activeCarbs.add(CarbEntry(cTs, cAmt, durMs))
                        }
                    }
                } catch (_: Exception) {}

                if (activeCarbs.isNotEmpty()) {
                    val startCobTs = maxOf(overviewData.fromTime, activeCarbs.minOf { it.ts })
                    val endCobTs = minOf(displayEndTime, activeCarbs.maxOf { it.ts + it.durMs })
                    val maxCarbScale = maxOf(60.0, activeCarbs.sumOf { it.amt })
                    var tCob = startCobTs
                    while (tCob <= endCobTs) {
                        var remAtT = 0.0
                        for (c in activeCarbs) {
                            val elapsed = tCob - c.ts
                            if (elapsed in 0L..c.durMs) {
                                remAtT += c.amt * (1.0 - elapsed.toDouble() / c.durMs.toDouble())
                            }
                        }
                        val scaledCobY = baseMinY + (remAtT / maxCarbScale) * (bandHeight * 0.85)
                        cobPoints.add(com.jjoe64.graphview.series.DataPoint(tCob.toDouble(), scaledCobY.coerceAtLeast(baseMinY)))
                        tCob += stepMs
                    }
                    // 最後の着地点（40ライン）を追加
                    if (endCobTs < displayEndTime) {
                        cobPoints.add(com.jjoe64.graphview.series.DataPoint((endCobTs + stepMs).toDouble(), baseMinY))
                    }
                } else if (cobVal > 0.0) {
                    val cobDurationMs = (cobVal * 4.5 * 60_000.0).toLong().coerceIn(60 * 60_000L, 4 * 3600_000L)
                    var tCob = nowMs
                    while (tCob <= nowMs + cobDurationMs) {
                        val ratio = 1.0 - ((tCob - nowMs).toDouble() / cobDurationMs.toDouble()).coerceIn(0.0, 1.0)
                        val scaledCobY = baseMinY + ratio * (bandHeight * 0.85)
                        cobPoints.add(com.jjoe64.graphview.series.DataPoint(tCob.toDouble(), scaledCobY.coerceAtLeast(baseMinY)))
                        tCob += stepMs
                    }
                }

                if (cobPoints.size >= 2) {
                    val cobSeries = com.jjoe64.graphview.series.LineGraphSeries(cobPoints.toTypedArray()).apply {
                        color = android.graphics.Color.parseColor("#FF7043")
                        thickness = 4
                        isDrawBackground = true
                        backgroundColor = android.graphics.Color.argb(65, 255, 112, 67)
                    }
                    binding.graphsLayout.bgGraph.addSeries(cobSeries)
                }
            } catch (_: Exception) {}

            // 4. 未来IOB減衰カーブ（水色・5h/7h個別DIA合算）＋ インスリン活性カーブ（白色ピーク山）
            try {
                val nowMs = dateUtil.now()
                val boluses: List<app.aaps.core.data.model.BS> = run {
                    val directList = try {
                        val res: Any? = persistenceLayer.getBolusesFromTimeToTime(overviewData.fromTime - 7 * 3600_000L, displayEndTime, true)
                        when (res) {
                            is List<*> -> res.filterIsInstance<app.aaps.core.data.model.BS>()
                            is io.reactivex.rxjava3.core.Single<*> -> (res.blockingGet() as? List<*>)?.filterIsInstance<app.aaps.core.data.model.BS>() ?: emptyList()
                            else -> emptyList()
                        }
                    } catch (_: Exception) {
                        emptyList()
                    }
                    if (directList.isNotEmpty()) {
                        directList
                    } else {
                        val fromSeries = ArrayList<app.aaps.core.data.model.BS>()
                        try {
                            val getValuesM = overviewData.treatmentsSeries.javaClass.getMethod("getValues", Double::class.javaPrimitiveType, Double::class.javaPrimitiveType)
                            val it = getValuesM.invoke(overviewData.treatmentsSeries, overviewData.fromTime.toDouble(), displayEndTime.toDouble()) as java.util.Iterator<*>
                            while (it.hasNext()) {
                                val item = it.next() ?: continue
                                if (item is app.aaps.core.data.model.BS && item.amount > 0.0) {
                                    fromSeries.add(item)
                                } else {
                                    var cls: Class<*>? = item.javaClass
                                    while (cls != null) {
                                        for (f in cls.declaredFields) {
                                            try {
                                                f.isAccessible = true
                                                val v = f.get(item)
                                                if (v is app.aaps.core.data.model.BS && v.amount > 0.0) {
                                                    fromSeries.add(v)
                                                }
                                            } catch (_: Exception) {}
                                        }
                                        cls = cls.superclass
                                    }
                                }
                            }
                        } catch (_: Exception) {}
                        fromSeries
                    }
                }


                fun calcOrefIob(bolusAmount: Double, minsSince: Double, peakMins: Double, endMins: Double): Double {
                    if (minsSince < 0.0 || bolusAmount <= 0.0) return 0.0
                    if (minsSince >= endMins) return 0.0
                    val tau = peakMins * (1.0 - peakMins / endMins) / (1.0 - 2.0 * peakMins / endMins)
                    val a = 2.0 * tau / endMins
                    val s = 1.0 / (1.0 - a + (1.0 + a) * kotlin.math.exp(-endMins / tau))
                    val iobFrac = 1.0 - s * (1.0 - a) * ((minsSince * minsSince / (tau * endMins * (1.0 - a)) - minsSince / tau - 1.0) * kotlin.math.exp(-minsSince / tau) + 1.0)
                    return bolusAmount * iobFrac.coerceIn(0.0, 1.0)
                }

                val baseIob = boluses.sumOf { b ->
                    val mins = (nowMs - b.timestamp) / 60_000.0
                    val peakM = ((b.icfg?.peak ?: (75 * 60_000L)) / 60_000.0).coerceIn(20.0, 180.0)
                    val endM = ((b.icfg?.insulinEndTime ?: (5 * 3600_000L)) / 60_000.0).coerceIn(120.0, 480.0)
                    calcOrefIob(b.amount, mins, peakM, endM)
                }.let { if (it > 0.0) it else iobCobCalculator.calculateIobFromBolus().iob }

                val futurePoints = ArrayList<com.jjoe64.graphview.series.DataPoint>()
                val stepMs = 5 * 60 * 1000L
                val maxIobScale = maxOf(8.0, baseIob, overviewData.maxIobValueFound)
                var peakIobVal = 0.0
                val iobStartTs = if (boluses.isNotEmpty()) {
                    maxOf(overviewData.fromTime, boluses.minOfOrNull { it.timestamp } ?: nowMs)
                } else {
                    nowMs
                }
                var t = iobStartTs
                while (t <= displayEndTime) {
                    val iobAtT = if (boluses.isNotEmpty()) {
                        boluses.sumOf { b ->
                            val mins = (t - b.timestamp) / 60_000.0
                            val peakM = ((b.icfg?.peak ?: (75 * 60_000L)) / 60_000.0).coerceIn(20.0, 180.0)
                            val endM = ((b.icfg?.insulinEndTime ?: (5 * 3600_000L)) / 60_000.0).coerceIn(120.0, 480.0)
                            calcOrefIob(b.amount, mins, peakM, endM)
                        }
                    } else {
                        val elapsedRatio = ((t - nowMs).toDouble() / (5.0 * 3600_000.0)).coerceIn(0.0, 1.0)
                        baseIob * (1.0 - elapsedRatio) * (1.0 - elapsedRatio)
                    }
                  if (iobAtT > peakIobVal) peakIobVal = iobAtT
                  val scaledY = baseMinY + (iobAtT / maxIobScale) * bandHeight
                  futurePoints.add(com.jjoe64.graphview.series.DataPoint(t.toDouble(), scaledY.coerceAtLeast(baseMinY)))
                  t += stepMs
              }

              if (showPredictedIob && futurePoints.size >= 2 && futurePoints.any { it.y > baseMinY + 0.1 }) {
                  val iobSeries = com.jjoe64.graphview.series.LineGraphSeries(futurePoints.toTypedArray()).apply {
                      color = android.graphics.Color.parseColor("#29B6F6")
                      thickness = 4
                      isDrawBackground = true
                      backgroundColor = android.graphics.Color.argb(65, 41, 182, 246)
                  }
                  binding.graphsLayout.bgGraph.addSeries(iobSeries)
              }

              if (showActiveInsulin && (boluses.isNotEmpty() || baseIob > 0.0)) {
                    fun calcOrefActivity(bolusAmount: Double, minsSince: Double, peakMins: Double, endMins: Double): Double {
                        if (minsSince <= 0.0 || minsSince >= endMins || bolusAmount <= 0.0) return 0.0
                        val tau = peakMins * (1.0 - peakMins / endMins) / (1.0 - 2.0 * peakMins / endMins)
                        val a = 2.0 * tau / endMins
                        val s = 1.0 / (1.0 - a + (1.0 + a) * kotlin.math.exp(-endMins / tau))
                        return bolusAmount * (s / (tau * tau)) * minsSince * (1.0 - minsSince / endMins) * kotlin.math.exp(-minsSince / tau)
                    }

                    val actStepMs = 5 * 60 * 1000L
                    val rawActList = ArrayList<Pair<Long, Double>>()
                    var maxAct = 0.0001
                    var curT = overviewData.fromTime
                    while (curT <= displayEndTime) {
                        var sumAct = 0.0
                        if (boluses.isNotEmpty()) {
                            for (b in boluses) {
                                val mins = (curT - b.timestamp) / 60_000.0
                                if (mins > 0.0) {
                                    val peakM = ((b.icfg?.peak ?: (75 * 60_000L)) / 60_000.0).coerceIn(20.0, 180.0)
                                    val endM = ((b.icfg?.insulinEndTime ?: (5 * 3600_000L)) / 60_000.0).coerceIn(120.0, 480.0)
                                    sumAct += calcOrefActivity(b.amount, mins, peakM, endM)
                                }
                            }
                        } else {
                            val mins = (curT - (nowMs - 60_000L)) / 60_000.0
                            if (mins > 0.0) {
                                sumAct += calcOrefActivity(baseIob, mins, 75.0, 300.0)
                            }
                        }
                        rawActList.add(Pair(curT, sumAct))
                        if (sumAct > maxAct) maxAct = sumAct
                        curT += actStepMs
                    }
                    val maxActScale = if (peakIobVal > 0.0 && maxAct > 0.0) {
                        maxAct * (maxIobScale / peakIobVal)
                    } else {
                        maxOf(0.001, maxAct)
                    }
                    val firstBolusTs = boluses.minOfOrNull { it.timestamp } ?: (nowMs - 60_000L)
                    val actPoints = ArrayList<com.jjoe64.graphview.series.DataPoint>()
                    if (firstBolusTs >= overviewData.fromTime) {
                        actPoints.add(com.jjoe64.graphview.series.DataPoint(firstBolusTs.toDouble(), baseMinY))
                    }
                    for ((ts, actVal) in rawActList) {
                        if (ts > firstBolusTs) {
                            val scaledActY = baseMinY + (actVal / maxActScale) * bandHeight
                            actPoints.add(com.jjoe64.graphview.series.DataPoint(ts.toDouble(), scaledActY.coerceAtLeast(baseMinY)))
                        }
                    }
                    if (actPoints.size >= 2) {
                        val activitySeries = com.jjoe64.graphview.series.LineGraphSeries(actPoints.toTypedArray()).apply {
                            color = android.graphics.Color.WHITE
                            thickness = 6
                        }
                        binding.graphsLayout.bgGraph.addSeries(activitySeries)
                    }
                }

                val spFinal = requireContext().getSharedPreferences("mdi_graph_prefs", android.content.Context.MODE_PRIVATE)
                val finalMaxMgdl = spFinal.getFloat("y_axis_max_mgdl", 280f).toDouble().coerceIn(150.0, 450.0)
                val isMgdl = profileFunction.getUnits() == app.aaps.core.data.model.GlucoseUnit.MGDL
                val finalMaxY = if (isMgdl) finalMaxMgdl else finalMaxMgdl * Constants.MGDL_TO_MMOLL

                // 5. MDI専用・血糖値予測線（紫色の点線：現在BG + トレンド減衰 - 未来IOB吸収×ISF + 未来COB吸収×ISF/IC）
                if (showPredictions) {
                    try {
                        val latestBg = lastBgData.lastBg()
                        val activeProfile = profileFunction.getProfile()
                        if (latestBg != null && activeProfile != null && (nowMs - latestBg.timestamp) <= 30 * 60_000L) {
                            val startBgTs = latestBg.timestamp
                            val startBgVal = latestBg.value
                            val isfVal = if (isMgdl) activeProfile.getIsfMgdl("OverviewFragment") else activeProfile.getIsfMgdl("OverviewFragment") * Constants.MGDL_TO_MMOLL
                            val icVal = activeProfile.getIc().coerceAtLeast(1.0)
                            val csfVal = isfVal / icVal

                            // 直近の血糖変化率（mg/dL または mmol/L / 分）を算出
                            val recentBgs = try {
                                persistenceLayer.getBgReadingsDataFromTimeToTime(startBgTs - 25 * 60_000L, startBgTs, false)
                            } catch (_: Exception) {
                                emptyList()
                            }
                            val sortedRecentBgs = recentBgs.sortedByDescending { it.timestamp }
                            val slopePerMin = if (sortedRecentBgs.size >= 2) {
                                val dtMins = ((sortedRecentBgs[0].timestamp - sortedRecentBgs[1].timestamp) / 60_000.0).coerceAtLeast(1.0)
                                ((sortedRecentBgs[0].value - sortedRecentBgs[1].value) / dtMins).coerceIn(
                                    if (isMgdl) -4.0 else -4.0 * Constants.MGDL_TO_MMOLL,
                                    if (isMgdl) 4.0 else 4.0 * Constants.MGDL_TO_MMOLL
                                )
                            } else 0.0

                            // 各ボーラスについて「現在時刻(nowMs)以降に吸収されるインスリン単位数」を正確に算出
                            fun calcInsulinAbsorbedBetween(fromMs: Long, toMs: Long): Double {
                                if (toMs <= fromMs) return 0.0
                                return if (boluses.isNotEmpty()) {
                                    boluses.sumOf { b ->
                                        val peakM = ((b.icfg?.peak ?: (75 * 60_000L)) / 60_000.0).coerceIn(20.0, 180.0)
                                        val endM = ((b.icfg?.insulinEndTime ?: (5 * 3600_000L)) / 60_000.0).coerceIn(120.0, 480.0)
                                        val minsFrom = ((fromMs - b.timestamp) / 60_000.0).coerceAtLeast(0.0)
                                        val minsTo = ((toMs - b.timestamp) / 60_000.0).coerceAtLeast(0.0)
                                        val iobFrom = calcOrefIob(b.amount, minsFrom, peakM, endM)
                                        val iobTo = calcOrefIob(b.amount, minsTo, peakM, endM)
                                        (iobFrom - iobTo).coerceAtLeast(0.0)
                                    }
                                } else {
                                    val elapsedRatio = ((toMs - fromMs).toDouble() / (5.0 * 3600_000.0)).coerceIn(0.0, 1.0)
                                    val remAtTo = baseIob * (1.0 - elapsedRatio) * (1.0 - elapsedRatio)
                                    (baseIob - remAtTo).coerceAtLeast(0.0)
                                }
                            }

                            // 各カーボについて「現在時刻(nowMs)以降に吸収される糖質量(g)」を正確に算出
                            fun calcCarbAbsorbedBetween(fromMs: Long, toMs: Long): Double {
                                if (toMs <= fromMs) return 0.0
                                var absorbed = 0.0
                                for ((cTs, cAmt) in cachedGraphCarbs) {
                                    if (cAmt > 0.0) {
                                        val durMs = (cAmt * 4.5 * 60_000.0).toLong().coerceIn(60 * 60_000L, 4 * 3600_000L)
                                        fun remAt(t: Long): Double {
                                            val e = t - cTs
                                            return when {
                                                e <= 0L -> cAmt
                                                e >= durMs -> 0.0
                                                else -> cAmt * (1.0 - e.toDouble() / durMs.toDouble())
                                            }
                                        }
                                        absorbed += (remAt(fromMs) - remAt(toMs)).coerceAtLeast(0.0)
                                    }
                                }
                                return absorbed
                            }

                            val predPoints = ArrayList<com.jjoe64.graphview.series.DataPoint>()
                            val predStepMs = 10 * 60_000L
                            val predStartMs = nowMs
                            val predEndMs = minOf(displayEndTime, predStartMs + 4 * 3600_000L)
                            val minClampY = if (isMgdl) 40.0 else 40.0 * Constants.MGDL_TO_MMOLL

                            var tPred = predStartMs
                            while (tPred <= predEndMs) {
                                val minsAhead = (tPred - predStartMs) / 60_000.0
                                val momentumEffect = slopePerMin * 15.0 * (1.0 - kotlin.math.exp(-minsAhead / 15.0))
                                val insulinDrop = calcInsulinAbsorbedBetween(predStartMs, tPred) * isfVal
                                val carbRise = calcCarbAbsorbedBetween(predStartMs, tPred) * csfVal
                                val predictedY = (startBgVal + momentumEffect - insulinDrop + carbRise).coerceIn(minClampY, finalMaxY)
                                predPoints.add(com.jjoe64.graphview.series.DataPoint(tPred.toDouble(), predictedY))
                                tPred += predStepMs
                            }

                            if (predPoints.size >= 2) {
                                val predSeries = com.jjoe64.graphview.series.PointsGraphSeries(predPoints.toTypedArray()).apply {
                                    color = android.graphics.Color.parseColor("#E040FB")
                                    size = 7f
                                }
                                binding.graphsLayout.bgGraph.addSeries(predSeries)
                            }
                        }
                    } catch (_: Exception) {}
                }

                val stepUnit = if (isMgdl) 40.0 else 40.0 * Constants.MGDL_TO_MMOLL
                binding.graphsLayout.bgGraph.viewport.isYAxisBoundsManual = true
                binding.graphsLayout.bgGraph.viewport.setMinY(0.0)
                binding.graphsLayout.bgGraph.viewport.setMaxY(finalMaxY)
                binding.graphsLayout.bgGraph.gridLabelRenderer.isVerticalLabelsVisible = false
                binding.graphsLayout.bgGraph.gridLabelRenderer.gridStyle = com.jjoe64.graphview.GridLabelRenderer.GridStyle.NONE

                val startX = binding.graphsLayout.bgGraph.viewport.getMinX(false)
                val endX = binding.graphsLayout.bgGraph.viewport.getMaxX(false)
                var gridY = 0.0
                while (gridY <= finalMaxY + 0.001) {
                    val gridSeries = com.jjoe64.graphview.series.LineGraphSeries(
                        arrayOf(
                            com.jjoe64.graphview.series.DataPoint(startX, gridY),
                            com.jjoe64.graphview.series.DataPoint(endX, gridY)
                        )
                    )
                    gridSeries.color = Color.argb(120, 220, 220, 220)
                    gridSeries.thickness = 2
                    binding.graphsLayout.bgGraph.addSeries(gridSeries)
                    gridY += stepUnit
                }

                binding.graphsLayout.bgGraph.onDataChanged(false, false)
                binding.graphsLayout.bgGraph.post {
                    if (!isAdded || _binding == null) return@post
                    val parent = binding.graphsLayout.bgGraph.parent as? ViewGroup ?: return@post
                    parent.findViewWithTag<View>("mdi_y_axis_overlay")?.let { parent.removeView(it) }
                    val gLeft = binding.graphsLayout.bgGraph.left
                    val gTop = binding.graphsLayout.bgGraph.top
                    val gHeight = binding.graphsLayout.bgGraph.height
                    val contentTop = gTop + binding.graphsLayout.bgGraph.gridLabelRenderer.padding
                    val contentBottom = gTop + gHeight - binding.graphsLayout.bgGraph.gridLabelRenderer.padding - binding.graphsLayout.bgGraph.gridLabelRenderer.labelHorizontalHeight
                    val contentHeight = (contentBottom - contentTop).toFloat()
                    if (contentHeight <= 0f) return@post

                    val overlay = android.widget.FrameLayout(requireContext()).apply {
                        tag = "mdi_y_axis_overlay"
                        layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                        isClickable = false
                        isFocusable = false
                    }
                    var labelY = 0.0
                    while (labelY <= finalMaxY + 0.001) {
                        val ratio = (labelY / finalMaxY).toFloat()
                        val py = contentBottom - (contentHeight * ratio)
                        val textStr = if (isMgdl) labelY.toInt().toString() else String.format(java.util.Locale.US, "%.1f", labelY)
                        val tv = TextView(requireContext()).apply {
                            text = textStr
                            textSize = 12f
                            setTypeface(null, android.graphics.Typeface.BOLD)
                            setTextColor(Color.WHITE)
                            gravity = android.view.Gravity.END or android.view.Gravity.CENTER_VERTICAL
                        }
                        val lp = android.widget.FrameLayout.LayoutParams(
                            (gLeft + binding.graphsLayout.bgGraph.gridLabelRenderer.labelVerticalWidth).coerceAtLeast(80),
                            40
                        ).apply {
                            leftMargin = 4
                            topMargin = (py - 20f).toInt().coerceAtLeast(0)
                        }
                        overlay.addView(tv, lp)
                        labelY += stepUnit
                    }
                    parent.addView(overlay)

                    // DB直結のボーラス・カーボ数値ラベル描画（回転時・CALCULATE登録直後でも消失しない）
                    parent.findViewWithTag<View>("mdi_treatment_label_overlay")?.let { parent.removeView(it) }
                    if (showTreatments) {
                        val minX = binding.graphsLayout.bgGraph.viewport.getMinX(false)
                        val maxX = binding.graphsLayout.bgGraph.viewport.getMaxX(false)
                        val contentLeft = gLeft + binding.graphsLayout.bgGraph.paddingLeft + binding.graphsLayout.bgGraph.gridLabelRenderer.labelVerticalWidth + binding.graphsLayout.bgGraph.gridLabelRenderer.padding
                        val contentRight = binding.graphsLayout.bgGraph.right - binding.graphsLayout.bgGraph.paddingRight - binding.graphsLayout.bgGraph.gridLabelRenderer.padding
                        val contentWidth = (contentRight - contentLeft).toFloat()

                        if (maxX > minX && contentWidth > 0f) {
                            val treatOverlay = object : android.widget.FrameLayout(requireContext()) {
                                override fun dispatchTouchEvent(ev: android.view.MotionEvent): Boolean {
                                    parent?.requestDisallowInterceptTouchEvent(true)
                                    return super.dispatchTouchEvent(ev)
                                }
                            }.apply {
                                tag = "mdi_treatment_label_overlay"
                                layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                                isClickable = false
                                isFocusable = false
                            }

                            val visibleBoluses = cachedGraphBoluses
                                .filter { it.amount > 0.0 && it.timestamp.toDouble() in minX..maxX }
                                .sortedBy { it.timestamp }
                            var prevBolusTs = -1L
                            var stackIdx = 0
                            for (b in visibleBoluses) {
                                if (prevBolusTs > 0L && kotlin.math.abs(b.timestamp - prevBolusTs) <= 15 * 60_000L) {
                                    stackIdx++
                                } else {
                                    stackIdx = 0
                                }
                                prevBolusTs = b.timestamp
                                val ratioX = ((b.timestamp.toDouble() - minX) / (maxX - minX)).toFloat()
                                val px = contentLeft + ratioX * contentWidth
                                val baseYVal = (finalMaxY * 0.78 - stackIdx * (finalMaxY * 0.11)).coerceAtLeast(baseMinY + 20.0)
                                val ratioY = (baseYVal / finalMaxY).toFloat()
                                val py = contentBottom - (contentHeight * ratioY)

                                val bolusTop = (py - rh.dpToPx(10)).toInt().coerceAtLeast(contentTop)
                                val hitW = rh.dpToPx(52)
                                val hitH = rh.dpToPx(44)
                                val hitBoxB = android.widget.LinearLayout(requireContext()).apply {
                                    orientation = android.widget.LinearLayout.VERTICAL
                                    gravity = android.view.Gravity.CENTER_HORIZONTAL
                                    isClickable = true
                                    isFocusable = true
                                }
                                val tvBolus = TextView(requireContext()).apply {
                                    text = "${decimalFormatter.to2Decimal(b.amount)}U"
                                    textSize = 11f
                                    gravity = android.view.Gravity.CENTER
                                    setTypeface(null, android.graphics.Typeface.BOLD)
                                    setTextColor(Color.parseColor("#4FC3F7"))
                                    setShadowLayer(3f, 1f, 1f, Color.BLACK)
                                }
                                val triSize = rh.dpToPx(14)
                                val triBolus = object : View(requireContext()) {
                                    private val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                                        color = Color.parseColor("#4FC3F7")
                                        style = android.graphics.Paint.Style.FILL
                                    }
                                    override fun onDraw(c: android.graphics.Canvas) {
                                        val w = width.toFloat()
                                        val h = height.toFloat()
                                        val path = android.graphics.Path().apply {
                                            moveTo(w / 2f, 0f)
                                            lineTo(0f, h)
                                            lineTo(w, h)
                                            close()
                                        }
                                        c.drawPath(path, p)
                                    }
                                }
                                hitBoxB.addView(tvBolus, android.widget.LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                                hitBoxB.addView(triBolus, android.widget.LinearLayout.LayoutParams(triSize, triSize).apply { topMargin = rh.dpToPx(2) })
                                val lpHitB = android.widget.FrameLayout.LayoutParams(hitW, hitH).apply {
                                    leftMargin = (px - hitW / 2f).toInt().coerceIn(contentLeft, (contentRight - hitW).coerceAtLeast(contentLeft))
                                    topMargin = bolusTop.coerceAtMost((contentBottom - hitH).toInt().coerceAtLeast(contentTop))
                                }
                                val timeStrB = dateUtil.timeString(b.timestamp)
                                val lblB = b.icfg?.insulinLabel?.takeIf { it.isNotBlank() }
                                    ?: (b.notes ?: "Bolus").replace(Regex("""#mix_\d+"""), "").replace("(MDI)", "").trim().ifBlank { "Bolus" }
                                val siteNameB = Regex("""\[Site:\s*([^\]]+)\]""").find(b.notes ?: "")?.groupValues?.getOrNull(1)?.trim() ?: ""
                                val noteHtmlLineB = if (siteNameB.isNotEmpty()) {
                                    "<br/><font color='#B0BEC5'>Site: ${android.text.TextUtils.htmlEncode(siteNameB)}</font>"
                                } else ""
                                val amtStrB = "${decimalFormatter.to2Decimal(b.amount)} U"
                                val detailB = "$timeStrB  $lblB: ${decimalFormatter.to2Decimal(b.amount)}U"
                                val bolusHex = String.format("#%06X", 0xFFFFFF and rh.gac(requireContext(), app.aaps.core.ui.R.attr.bolusColor))
                                val htmlB = "$lblB : <font color='$bolusHex'>$amtStrB</font>$noteHtmlLineB<br/><br/><font color='#B0BEC5'>Logged at : $timeStrB</font>"
                                hitBoxB.setOnClickListener {
                                    showUniformTreatmentDialog(SavedTreatmentDialog(1, true, b.id, b.timestamp, b.amount, htmlB, detailB))
                                }
                                treatOverlay.addView(hitBoxB, lpHitB)
                            }

                            val visibleCarbs = cachedGraphCarbs
                                .filter { it.second > 0.0 && it.first.toDouble() in minX..maxX }
                                .sortedBy { it.first }
                            var prevCarbTs = -1L
                            var carbStack = 0
                            for ((cTs, cAmt) in visibleCarbs) {
                                if (prevCarbTs > 0L && kotlin.math.abs(cTs - prevCarbTs) <= 15 * 60_000L) {
                                    carbStack++
                                } else {
                                    carbStack = 0
                                }
                                prevCarbTs = cTs
                                val ratioX = ((cTs.toDouble() - minX) / (maxX - minX)).toFloat()
                                val px = contentLeft + ratioX * contentWidth
                                val carbYVal = (baseMinY + finalMaxY * 0.16 + carbStack * (finalMaxY * 0.10)).coerceAtMost(finalMaxY * 0.55)
                                val ratioY = (carbYVal / finalMaxY).toFloat()
                                val py = contentBottom - (contentHeight * ratioY)

                                val carbTop = (py - rh.dpToPx(10)).toInt().coerceAtLeast(contentTop)
                                val hitWC = rh.dpToPx(52)
                                val hitHC = rh.dpToPx(44)
                                val hitBoxC = android.widget.LinearLayout(requireContext()).apply {
                                    orientation = android.widget.LinearLayout.VERTICAL
                                    gravity = android.view.Gravity.CENTER_HORIZONTAL
                                    isClickable = true
                                    isFocusable = true
                                }
                                val tvCarb = TextView(requireContext()).apply {
                                    text = "${cAmt.toInt()}g"
                                    textSize = 11f
                                    gravity = android.view.Gravity.CENTER
                                    setTypeface(null, android.graphics.Typeface.BOLD)
                                    setTextColor(Color.parseColor("#FF7043"))
                                    setShadowLayer(3f, 1f, 1f, Color.BLACK)
                                }
                                val triSizeC = rh.dpToPx(14)
                                val triCarb = object : View(requireContext()) {
                                    private val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                                        color = Color.parseColor("#FF7043")
                                        style = android.graphics.Paint.Style.FILL
                                    }
                                    override fun onDraw(c: android.graphics.Canvas) {
                                        val w = width.toFloat()
                                        val h = height.toFloat()
                                        val path = android.graphics.Path().apply {
                                            moveTo(w / 2f, 0f)
                                            lineTo(0f, h)
                                            lineTo(w, h)
                                            close()
                                        }
                                        c.drawPath(path, p)
                                    }
                                }
                                hitBoxC.addView(tvCarb, android.widget.LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                                hitBoxC.addView(triCarb, android.widget.LinearLayout.LayoutParams(triSizeC, triSizeC).apply { topMargin = rh.dpToPx(2) })
                                val lpHitC = android.widget.FrameLayout.LayoutParams(hitWC, hitHC).apply {
                                    leftMargin = (px - hitWC / 2f).toInt().coerceIn(contentLeft, (contentRight - hitWC).coerceAtLeast(contentLeft))
                                    topMargin = carbTop.coerceAtMost((contentBottom - hitHC).toInt().coerceAtLeast(contentTop))
                                }
                                val timeStrC = dateUtil.timeString(cTs)
                                val amtStrC = "${cAmt.toInt()} g"
                                val detailC = "$timeStrC  Carbs: ${cAmt.toInt()}g"
                                val carbsHex = String.format("#%06X", 0xFFFFFF and rh.gac(requireContext(), app.aaps.core.ui.R.attr.carbsColor))
                                hitBoxC.setOnClickListener {
                                    handler.post {
                                        val carbNoteStr = try {
                                            persistenceLayer.getCarbsFromTimeToTimeExpanded(cTs - 60_000L, cTs + 60_000L, true)
                                                .firstOrNull { kotlin.math.abs(it.timestamp - cTs) <= 1000L && kotlin.math.abs(it.amount - cAmt) < 0.1 }
                                                ?.notes?.trim() ?: ""
                                        } catch (_: Exception) {
                                            ""
                                        }
                                        val noteHtmlLineC = if (carbNoteStr.isNotEmpty()) {
                                            "<br/><font color='#B0BEC5'>${android.text.TextUtils.htmlEncode(carbNoteStr)}</font>"
                                        } else ""
                                        val htmlC = "Carbs : <font color='$carbsHex'>$amtStrC</font>$noteHtmlLineC<br/><br/><font color='#B0BEC5'>Logged at : $timeStrC</font>"
                                        runOnUiThread {
                                            showUniformTreatmentDialog(SavedTreatmentDialog(1, false, -1L, cTs, cAmt, htmlC, detailC))
                                        }
                                    }
                                }
                                treatOverlay.addView(hitBoxC, lpHitC)
                            }
                            parent.addView(treatOverlay)
                            treatOverlay.bringToFront()
                        }
                    }
                }
            } catch (_: Exception) {}
        } catch (e: Exception) {
            fabricPrivacy.logException(e)
        }
    }

    private fun executeSavedTreatmentDelete(state: SavedTreatmentDialog) {
        if (state.isBolus) {
            disposable += persistenceLayer.invalidateBolus(
                state.itemId,
                action = app.aaps.core.data.ue.Action.BOLUS_REMOVED,
                source = app.aaps.core.data.ue.Sources.Overview,
                listValues = listOf(
                    app.aaps.core.data.ue.ValueWithUnit.Timestamp(state.itemTs),
                    app.aaps.core.data.ue.ValueWithUnit.Insulin(state.itemAmt)
                )
            ).observeOn(aapsSchedulers.main).subscribe({
                rxBus.send(EventRefreshOverview(from = "OverviewFragment", now = true))
                context?.let { c -> ToastUtils.okToast(c, "Deleted ${state.detailPlain}") }
                updateGraph()
            }, fabricPrivacy::logException)
        } else {
            handler.post {
                val targetC = persistenceLayer.getCarbsFromTimeToTimeExpanded(state.itemTs - 60_000L, state.itemTs + 60_000L, true)
                    .firstOrNull { kotlin.math.abs(it.timestamp - state.itemTs) <= 1000L && kotlin.math.abs(it.amount - state.itemAmt) < 0.1 }
                if (targetC != null) {
                    runOnUiThread {
                        disposable += persistenceLayer.invalidateCarbs(
                            targetC.id,
                            action = app.aaps.core.data.ue.Action.CARBS_REMOVED,
                            source = app.aaps.core.data.ue.Sources.Overview,
                            listValues = listOf(
                                app.aaps.core.data.ue.ValueWithUnit.Timestamp(targetC.timestamp),
                                app.aaps.core.data.ue.ValueWithUnit.Gram(targetC.amount.toInt())
                            )
                        ).observeOn(aapsSchedulers.main).subscribe({
                            rxBus.send(EventRefreshOverview(from = "OverviewFragment", now = true))
                            context?.let { c -> ToastUtils.okToast(c, "Deleted ${state.detailPlain}") }
                            updateGraph()
                        }, fabricPrivacy::logException)
                    }
                }
            }
        }
    }

    private fun persistEditedRecord(record: Any) {
        val m = persistenceLayer.javaClass.methods.firstOrNull {
            (it.name == "insertOrUpdate" || it.name == "insert") &&
                it.parameterTypes.size == 1 &&
                it.parameterTypes[0].isAssignableFrom(record.javaClass)
        } ?: return
        val res = m.invoke(persistenceLayer, record)
        when (res) {
            is io.reactivex.rxjava3.core.Completable -> res.blockingAwait()
            is io.reactivex.rxjava3.core.Single<*> -> res.blockingGet()
            is io.reactivex.rxjava3.core.Maybe<*> -> res.blockingGet()
        }
    }

    private fun executeSavedTreatmentEdit(state: SavedTreatmentDialog) {
        val newVal = state.editNewAmt
        if (newVal <= 0.0) return
        if (state.isBolus) {
            val origB = cachedGraphBoluses.firstOrNull { it.id == state.itemId } ?: return
            val updatedBs = origB.copy(amount = newVal, timestamp = state.itemTs).apply { isValid = true }
            val mixTag = Regex("""#mix_\d+""").find(origB.notes ?: "")?.value
            val companionBoluses = if (mixTag != null) {
                cachedGraphBoluses.filter { it.id != origB.id && it.isValid && (it.notes ?: "").contains(mixTag) }
            } else {
                emptyList()
            }
            var chain = persistenceLayer.insertOrUpdateBolus(
                updatedBs,
                app.aaps.core.data.ue.Action.BOLUS,
                app.aaps.core.data.ue.Sources.Overview,
                "${decimalFormatter.to1Decimal(newVal)}U"
            )
            for (comp in companionBoluses) {
                val touchedComp = comp.copy(amount = comp.amount, timestamp = comp.timestamp).apply { isValid = true }
                chain = chain.flatMap {
                    persistenceLayer.insertOrUpdateBolus(
                        touchedComp,
                        app.aaps.core.data.ue.Action.BOLUS,
                        app.aaps.core.data.ue.Sources.Overview,
                        "${decimalFormatter.to1Decimal(comp.amount)}U"
                    )
                }
            }
            disposable += chain.observeOn(aapsSchedulers.main)
                .subscribe({
                    rxBus.send(EventRefreshOverview(from = "OverviewFragment", now = true))
                    context?.let { c -> ToastUtils.okToast(c, "Updated: ${decimalFormatter.to2Decimal(newVal)} U") }
                    updateGraph()
                }, fabricPrivacy::logException)
        } else {
            handler.post {
                val targetC = persistenceLayer.getCarbsFromTimeToTimeExpanded(state.itemTs - 60_000L, state.itemTs + 60_000L, true)
                    .firstOrNull { kotlin.math.abs(it.timestamp - state.itemTs) <= 1000L && kotlin.math.abs(it.amount - state.itemAmt) < 0.1 }
                if (targetC != null) {
                    val updatedCarb = targetC.copy(amount = newVal).apply { isValid = true }
                    runOnUiThread {
                        disposable += persistenceLayer.insertOrUpdateCarbs(
                            updatedCarb,
                            app.aaps.core.data.ue.Action.CARBS,
                            app.aaps.core.data.ue.Sources.Overview,
                            "${newVal.toInt()}g"
                        ).observeOn(aapsSchedulers.main)
                            .subscribe({
                                rxBus.send(EventRefreshOverview(from = "OverviewFragment", now = true))
                                context?.let { c -> ToastUtils.okToast(c, "Updated: ${newVal.toInt()} g") }
                                updateGraph()
                            }, fabricPrivacy::logException)
                    }
                }
            }
        }
    }

    private fun showUniformTreatmentDialog(state: SavedTreatmentDialog) {
        val act = activity ?: return
        isTreatmentDialogOpen = true
        pendingDialogState = state
        val insulinTypePrefix = if (state.isBolus) {
            state.detailHtml.substringBefore(":").replace(Regex("<[^>]*>"), "").trim().takeIf { it.isNotBlank() }
        } else null
        val titleBase = if (state.isBolus) {
            if (insulinTypePrefix != null && !insulinTypePrefix.equals("Bolus", ignoreCase = true)) {
                "$insulinTypePrefix ${rh.gs(app.aaps.core.ui.R.string.bolus)}"
            } else {
                rh.gs(app.aaps.core.ui.R.string.bolus)
            }
        } else {
            rh.gs(app.aaps.core.ui.R.string.carbs)
        }

        when (state.step) {
            1 -> {
                val dlg = androidx.appcompat.app.AlertDialog.Builder(act)
                    .setTitle(titleBase)
                    .setMessage(app.aaps.core.utils.HtmlHelper.fromHtml(state.detailHtml))
                    .setPositiveButton("EDIT") { _, _ ->
                        showUniformTreatmentDialog(state.copy(step = 2, editNewAmt = state.itemAmt))
                    }
                    .setNegativeButton("DELETE") { _, _ ->
                        isTreatmentDialogOpen = false
                        pendingDialogState = null
                        executeSavedTreatmentDelete(state)
                    }
                    .setNeutralButton("CANCEL") { _, _ ->
                        isTreatmentDialogOpen = false
                        pendingDialogState = null
                    }
                    .setOnCancelListener {
                        isTreatmentDialogOpen = false
                        pendingDialogState = null
                    }
                    .create()
                dlg.show()
                val accent = rh.gac(act, android.R.attr.colorAccent)
                dlg.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE)?.setTextColor(accent)
                dlg.getButton(androidx.appcompat.app.AlertDialog.BUTTON_NEGATIVE)?.setTextColor(accent)
                dlg.getButton(androidx.appcompat.app.AlertDialog.BUTTON_NEUTRAL)?.setTextColor(accent)
            }
            2 -> {
                val maxVal = if (state.isBolus) constraintChecker.getMaxBolusAllowed().value() else 300.0
                val minVal = if (state.isBolus) 0.5 else 1.0
                val stepVal = if (state.isBolus) 0.5 else 1.0
                val initVal = state.editNewAmt.coerceIn(minVal, maxVal)
                val fmt = if (state.isBolus) java.text.DecimalFormat("0.0") else java.text.DecimalFormat("0")
                val defaultStr = if (state.isBolus) String.format(java.util.Locale.US, "%.1f", initVal) else initVal.toInt().toString()

                val editDlg = androidx.appcompat.app.AlertDialog.Builder(act)
                    .setTitle("Edit $titleBase")
                    .setPositiveButton("OK", null)
                    .setNegativeButton("CANCEL") { _, _ ->
                        isTreatmentDialogOpen = false
                        pendingDialogState = null
                    }
                    .setOnCancelListener {
                        isTreatmentDialogOpen = false
                        pendingDialogState = null
                    }
                    .create()

                val box = android.widget.LinearLayout(act).apply {
                    orientation = android.widget.LinearLayout.HORIZONTAL
                    gravity = android.view.Gravity.CENTER
                    setPadding(rh.dpToPx(20), rh.dpToPx(20), rh.dpToPx(20), rh.dpToPx(12))
                }
                val picker = app.aaps.core.ui.elements.NumberPicker(act).apply {
                    layoutParams = android.widget.LinearLayout.LayoutParams(rh.dpToPx(140), rh.dpToPx(44))
                }
                val unitTv = TextView(act).apply {
                    text = if (state.isBolus) "U" else "g"
                    textSize = 18f
                    setTypeface(null, android.graphics.Typeface.BOLD)
                    setTextColor(Color.WHITE)
                    setPadding(rh.dpToPx(8), 0, 0, 0)
                }
                box.addView(picker)
                box.addView(unitTv)
                editDlg.setView(box)
                editDlg.show()

                val okBtn = editDlg.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE)
                val accent = rh.gac(act, android.R.attr.colorAccent)
                okBtn?.setTextColor(accent)
                editDlg.getButton(androidx.appcompat.app.AlertDialog.BUTTON_NEGATIVE)?.setTextColor(accent)

                val pickerWatcher = object : android.text.TextWatcher {
                    override fun afterTextChanged(s: android.text.Editable) {
                        if (s.isEmpty()) return
                        val typed = app.aaps.core.interfaces.utils.SafeParse.stringToDouble(s.toString())
                        if (typed > maxVal) {
                            picker.value = initVal
                            ToastUtils.warnToast(act, if (state.isBolus) "Enter ${minVal}U - ${maxVal}U" else "Enter 1g - 300g")
                        }
                    }
                    override fun beforeTextChanged(s: CharSequence, start: Int, count: Int, after: Int) {}
                    override fun onTextChanged(s: CharSequence, start: Int, before: Int, count: Int) {}
                }

                picker.setParams(initVal, minVal, maxVal, stepVal, fmt, false, null, pickerWatcher)
                picker.value = initVal

                fun formatAndValidateOnConfirm(editText: android.widget.EditText?): Double? {
                    val raw = editText?.text?.toString()?.trim() ?: ""
                    val parsed = if (raw.isEmpty() || raw == "-" || raw == "." || raw == "-.") {
                        picker.value
                    } else {
                        app.aaps.core.interfaces.utils.SafeParse.stringToDouble(raw)
                    }
                    if (parsed <= 0.0 || parsed < minVal || parsed > maxVal) {
                        ToastUtils.warnToast(act, if (state.isBolus) "Enter ${minVal}U - ${maxVal}U (use DELETE to remove)" else "Enter 1g - 300g (use DELETE to remove)")
                        return null
                    }
                    val validVal = if (state.isBolus) {
                        val rem = kotlin.math.abs((parsed * 2.0) - kotlin.math.round(parsed * 2.0))
                        if (rem > 0.01) {
                            ToastUtils.warnToast(act, "Please enter in 0.5U increments")
                            return null
                        }
                        kotlin.math.round(parsed * 2.0) / 2.0
                    } else {
                        kotlin.math.round(parsed)
                    }
                    val formatted = if (state.isBolus) String.format(java.util.Locale.US, "%.1f", validVal) else validVal.toInt().toString()
                    picker.currentValue = validVal
                    if (kotlin.math.abs(picker.value - validVal) > 0.001) {
                        picker.value = validVal
                    }
                    if (editText != null && editText.text.toString() != formatted) {
                        editText.setText(formatted)
                    }
                    return validVal
                }

                var innerEditTextRef: android.widget.EditText? = null
                fun bindPickerInnerEdit(vg: ViewGroup) {
                    for (i in 0 until vg.childCount) {
                        val c = vg.getChildAt(i)
                        if (c is android.widget.EditText) {
                            innerEditTextRef = c
                            c.setPadding(0, c.paddingTop, 0, c.paddingBottom)
                            c.setTextColor(Color.WHITE)
                            c.setSelectAllOnFocus(true)
                            c.imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_DONE
                            c.setOnClickListener { c.selectAll() }
                            c.setOnLongClickListener {
                                picker.currentValue = initVal
                                picker.value = initVal
                                if (c.text.toString() != defaultStr) {
                                    c.setText(defaultStr)
                                }
                                c.post { c.selectAll() }
                                ToastUtils.okToast(act, "Reset to $defaultStr${if (state.isBolus) "U" else "g"}")
                                true
                            }
                            c.setOnFocusChangeListener { _, hasFocus ->
                                if (hasFocus) {
                                    c.post { c.selectAll() }
                                } else {
                                    formatAndValidateOnConfirm(c)
                                }
                            }
                            c.setOnEditorActionListener { v, actionId, event ->
                                val isConfirm = actionId == android.view.inputmethod.EditorInfo.IME_ACTION_DONE ||
                                    actionId == android.view.inputmethod.EditorInfo.IME_ACTION_NEXT ||
                                    actionId == android.view.inputmethod.EditorInfo.IME_ACTION_UNSPECIFIED ||
                                    (event != null && event.keyCode == android.view.KeyEvent.KEYCODE_ENTER && event.action == android.view.KeyEvent.ACTION_DOWN)
                                if (isConfirm && v is android.widget.EditText) {
                                    formatAndValidateOnConfirm(v)
                                    val imm = androidx.core.content.ContextCompat.getSystemService(v.context, android.view.inputmethod.InputMethodManager::class.java)
                                    imm?.hideSoftInputFromWindow(v.windowToken, 0)
                                    v.clearFocus()
                                    true
                                } else false
                            }
                            c.addTextChangedListener(object : android.text.TextWatcher {
                                override fun afterTextChanged(s: android.text.Editable) {
                                    val raw = s.toString().trim()
                                    if (raw.isEmpty()) {
                                        if (!c.hasFocus()) c.setText(defaultStr)
                                        return
                                    }
                                    if (raw == "-" || raw == "." || raw == "-.") return
                                    val typed = app.aaps.core.interfaces.utils.SafeParse.stringToDouble(raw)
                                    if (c.hasFocus()) {
                                        picker.currentValue = typed
                                    } else if (kotlin.math.abs(picker.value - typed) > 0.001) {
                                        picker.value = typed
                                    }
                                }
                                override fun beforeTextChanged(s: CharSequence, start: Int, count: Int, after: Int) {}
                                override fun onTextChanged(s: CharSequence, start: Int, before: Int, count: Int) {}
                            })
                            if (c.text.isNullOrBlank()) c.setText(defaultStr)
                        } else if (c is ViewGroup) {
                            bindPickerInnerEdit(c)
                        }
                    }
                }
                bindPickerInnerEdit(picker)

                okBtn?.setOnClickListener {
                    val finalVal = formatAndValidateOnConfirm(innerEditTextRef) ?: return@setOnClickListener
                    editDlg.dismiss()
                    showUniformTreatmentDialog(state.copy(step = 3, editNewAmt = finalVal))
                }
            }

            else -> {
                val timeStr = dateUtil.timeString(state.itemTs)
                val oldStr = if (state.isBolus) "${decimalFormatter.to2Decimal(state.itemAmt)} U" else "${state.itemAmt.toInt()} g"
                val newStr = if (state.isBolus) "${decimalFormatter.to2Decimal(state.editNewAmt)} U" else "${state.editNewAmt.toInt()} g"
                val hexCol = String.format("#%06X", 0xFFFFFF and rh.gac(act, if (state.isBolus) app.aaps.core.ui.R.attr.bolusColor else app.aaps.core.ui.R.attr.carbsColor))
                val confirmHtml = "$titleBase : $oldStr → <font color='$hexCol'><b>$newStr</b></font><br/><br/><font color='#B0BEC5'>Logged at : $timeStr</font>"
                app.aaps.core.ui.dialogs.OKDialog.showConfirmation(
                    act,
                    titleBase,
                    app.aaps.core.utils.HtmlHelper.fromHtml(confirmHtml),
                    Runnable {
                        isTreatmentDialogOpen = false
                        pendingDialogState = null
                        executeSavedTreatmentEdit(state)
                    },
                    Runnable {
                        isTreatmentDialogOpen = false
                        pendingDialogState = null
                    }
                )
            }
        }
    }

    private fun ensureHourlyAxisLabelOverlay(graph: GraphView) {
        val parent = graph.parent as? ViewGroup ?: return
        val overlayTag = "mdi_hourly_x_axis_overlay"
        var existing: View? = null
        for (i in 0 until parent.childCount) {
            val child = parent.getChildAt(i)
            if (child.tag == overlayTag) {
                existing = child
                break
            }
        }
        if (existing != null) {
            existing.invalidate()
            return
        }
        val overlay = object : View(graph.context) {
            private val textPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                color = graph.gridLabelRenderer.verticalLabelsColor
                textSize = graph.gridLabelRenderer.textSize
                textAlign = android.graphics.Paint.Align.CENTER
            }
            private val gridLinePaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(70, 255, 255, 255)
                strokeWidth = 1f * resources.displayMetrics.density
            }
            private val nowLinePaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(210, 255, 255, 255)
                strokeWidth = 1.5f * resources.displayMetrics.density
                style = android.graphics.Paint.Style.STROKE
                pathEffect = android.graphics.DashPathEffect(
                    floatArrayOf(3f * resources.displayMetrics.density, 2f * resources.displayMetrics.density),
                    0f
                )
            }
            private val timeFmt = java.text.SimpleDateFormat("HH:00", java.util.Locale.getDefault()).apply {
                timeZone = java.util.TimeZone.getDefault()
            }

            override fun onDraw(canvas: android.graphics.Canvas) {
                super.onDraw(canvas)
                val minX = graph.viewport.getMinX(false)
                val maxX = graph.viewport.getMaxX(false)
                if (minX.isNaN() || maxX.isNaN() || maxX <= minX) return

                val contentLeft = graph.left + graph.paddingLeft + graph.gridLabelRenderer.labelVerticalWidth + graph.gridLabelRenderer.padding
                val contentRight = graph.right - graph.paddingRight - graph.gridLabelRenderer.padding
                val contentWidth = (contentRight - contentLeft).toFloat()
                if (contentWidth <= 0f) return

                val labelY = (graph.bottom - graph.paddingBottom - 4f * resources.displayMetrics.density)
                val lineTop = (graph.top + graph.paddingTop + graph.gridLabelRenderer.padding).toFloat()
                val lineBottom = (labelY - textPaint.textSize - 4f * resources.displayMetrics.density).coerceAtLeast(lineTop)
                val hourMs = 3600_000L
                val spanHours = ((maxX - minX) / hourMs).toInt().coerceAtLeast(1)
                val stepHours = when {
                    spanHours <= 6  -> 1
                    spanHours <= 12 -> 2
                    spanHours <= 18 -> 3
                    else            -> 4
                }
                val stepMs = stepHours * hourMs
                val cal = java.util.Calendar.getInstance().apply {
                    timeInMillis = minX.toLong()
                    set(java.util.Calendar.MINUTE, 0)
                    set(java.util.Calendar.SECOND, 0)
                    set(java.util.Calendar.MILLISECOND, 0)
                }
                var tickMs = cal.timeInMillis
                while (tickMs < minX.toLong()) {
                    tickMs += hourMs
                }
                if (stepHours > 1) {
                    while (tickMs <= maxX.toLong()) {
                        val h = java.util.Calendar.getInstance().apply { timeInMillis = tickMs }.get(java.util.Calendar.HOUR_OF_DAY)
                        if (h % stepHours == 0) break
                        tickMs += hourMs
                    }
                }

                val halfTextW = textPaint.measureText("00:00") * 0.5f
                var cur = tickMs
                while (cur <= maxX.toLong()) {
                    val ratio = ((cur.toDouble() - minX) / (maxX - minX)).toFloat()
                    val xPx = contentLeft + ratio * contentWidth
                    if (xPx >= contentLeft && xPx <= contentRight) {
                        canvas.drawLine(xPx, lineTop, xPx, lineBottom, gridLinePaint)
                    }
                    if (xPx - halfTextW >= contentLeft && xPx + halfTextW <= contentRight) {
                        canvas.drawText(timeFmt.format(java.util.Date(cur)), xPx, labelY, textPaint)
                    }
                    cur += stepMs
                }
                val nowMs = dateUtil.now()
                if (nowMs.toDouble() in minX..maxX) {
                    val nowRatio = ((nowMs.toDouble() - minX) / (maxX - minX)).toFloat()
                    val nowXPx = contentLeft + nowRatio * contentWidth
                    if (nowXPx >= contentLeft && nowXPx <= contentRight) {
                        canvas.drawLine(nowXPx, lineTop, nowXPx, lineBottom, nowLinePaint)
                    }
                }
            }
        }.apply {
            tag = overlayTag
            isClickable = false
            isFocusable = false
        }
        parent.clipChildren = false
        parent.clipToPadding = false
        val lp = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        parent.addView(overlay, lp)
    }

    private fun showYAxisMaxDialog() {
        val ctxSafe = context ?: return
        val sp = ctxSafe.getSharedPreferences("mdi_graph_prefs", android.content.Context.MODE_PRIVATE)
        val curMax = sp.getFloat("y_axis_max_mgdl", 280f).toInt()
        val isYCustomSaved = sp.getBoolean("y_axis_is_custom", false)
        val isTirCustomSaved = sp.getBoolean("tir_is_custom", false)
        val curTirLow = sp.getFloat("tir_low_mgdl", 70f).toInt()
        val curTirHigh = sp.getFloat("tir_high_mgdl", 180f).toInt()
        val container = android.widget.LinearLayout(ctxSafe).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(rh.dpToPx(20), rh.dpToPx(18), rh.dpToPx(20), rh.dpToPx(8))
        }

        fun clampWithToast(et: android.widget.EditText, minVal: Int, maxVal: Int, label: String, defaultVal: Int): Int {
            val raw = et.text.toString().toIntOrNull() ?: defaultVal
            val clamped = raw.coerceIn(minVal, maxVal)
            if (raw != clamped) {
                et.setText(clamped.toString())
                ToastUtils.warnToast(ctxSafe, "$label は ${minVal}〜${maxVal} mg/dL の範囲で指定してください（${clamped} に補正しました）")
            }
            return clamped
        }

        fun setupNumberBox(et: android.widget.EditText, onValidate: (() -> Unit)? = null) {
            et.setSelectAllOnFocus(true)
            et.imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_DONE
            et.setOnFocusChangeListener { v, hasFocus ->
                if (hasFocus && v is android.widget.EditText) {
                    v.post { v.selectAll() }
                } else if (!hasFocus) {
                    onValidate?.invoke()
                }
            }
            et.setOnTouchListener { v, event ->
                if (event.action == android.view.MotionEvent.ACTION_UP && v is android.widget.EditText) {
                    v.post { v.selectAll() }
                }
                false
            }
            et.setOnEditorActionListener { v, actionId, event ->
                val isConfirm = actionId == android.view.inputmethod.EditorInfo.IME_ACTION_DONE ||
                    actionId == android.view.inputmethod.EditorInfo.IME_ACTION_NEXT ||
                    actionId == android.view.inputmethod.EditorInfo.IME_ACTION_UNSPECIFIED ||
                    (event != null && event.keyCode == android.view.KeyEvent.KEYCODE_ENTER && event.action == android.view.KeyEvent.ACTION_DOWN)
                if (isConfirm && v is android.widget.EditText) {
                    onValidate?.invoke()
                    val imm = v.context.getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as? android.view.inputmethod.InputMethodManager
                    imm?.hideSoftInputFromWindow(v.windowToken, 0)
                    v.clearFocus()
                    true
                } else {
                    false
                }
            }
        }

        val yLabel = TextView(ctxSafe).apply {
            text = " ▶ Y-Axis Max (mg/dL)"
            textSize = 17f
            setTypeface(null, android.graphics.Typeface.BOLD)
            layoutParams = android.widget.LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = rh.dpToPx(4) }
        }
        val ySpinner = android.widget.Spinner(ctxSafe)
        val yValues: List<Float> = listOf(180f, 200f, 240f, 280f, 320f, 360f, 400f, -1f)
        val yLabels: List<String> = yValues.map {
            when (it.toInt()) {
                280 -> "280 mg/dL (Default)"
                400 -> "400 mg/dL (Libre Max)"
                -1  -> "Custom (数値を直接入力)"
                else -> "${it.toInt()} mg/dL"
            }
        }
        ySpinner.adapter = android.widget.ArrayAdapter<String>(ctxSafe, android.R.layout.simple_spinner_dropdown_item, yLabels)
        val presetIdx = if (isYCustomSaved) -1 else yValues.indexOf(curMax.toFloat())
        ySpinner.setSelection(if (presetIdx >= 0) presetIdx else yValues.lastIndex)

        val customYEt = android.widget.EditText(ctxSafe).apply {
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            gravity = android.view.Gravity.CENTER
            textSize = 17f
            hint = "150 - 450"
            setText(curMax.coerceIn(150, 450).toString())
            visibility = if (presetIdx >= 0) View.GONE else View.VISIBLE
            layoutParams = android.widget.LinearLayout.LayoutParams(rh.dpToPx(120), ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                gravity = android.view.Gravity.CENTER_HORIZONTAL
                topMargin = rh.dpToPx(4)
            }
        }
        setupNumberBox(customYEt) {
            if (customYEt.visibility == View.VISIBLE) {
                clampWithToast(customYEt, 150, 450, "Y-Axis Max", 280)
            }
        }

        ySpinner.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, pos: Int, id: Long) {
                if (yValues[pos] < 0f) {
                    customYEt.visibility = View.VISIBLE
                } else {
                    customYEt.visibility = View.GONE
                    customYEt.setText(yValues[pos].toInt().toString())
                }
            }
            override fun onNothingSelected(parent: android.widget.AdapterView<*>?) {}
        }

        val tirLabel = TextView(ctxSafe).apply {
            text = " ▶ Time In Range (mg/dL)"
            textSize = 17f
            setTypeface(null, android.graphics.Typeface.BOLD)
            layoutParams = android.widget.LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = rh.dpToPx(18)
                bottomMargin = rh.dpToPx(4)
            }
        }
        val tirPresetSpinner = android.widget.Spinner(ctxSafe)
        val tirPresets = arrayOf("70 - 180 mg/dL (Standard)", "70 - 140 mg/dL (Tight)", "Custom (下限・上限を手動指定)")
        tirPresetSpinner.adapter = android.widget.ArrayAdapter(ctxSafe, android.R.layout.simple_spinner_dropdown_item, tirPresets)
        val initPresetIdx = when {
            isTirCustomSaved -> 2
            curTirLow == 70 && curTirHigh == 180 -> 0
            curTirLow == 70 && curTirHigh == 140 -> 1
            else -> 2
        }
        tirPresetSpinner.setSelection(initPresetIdx)

        val customRow = android.widget.LinearLayout(ctxSafe).apply {
            orientation = android.widget.LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER
            visibility = if (initPresetIdx == 2) View.VISIBLE else View.GONE
            setPadding(0, rh.dpToPx(8), 0, 0)
        }
        val lowEt = android.widget.EditText(ctxSafe).apply {
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            gravity = android.view.Gravity.CENTER
            textSize = 17f
            hint = "70"
            setText(curTirLow.toString())
            layoutParams = android.widget.LinearLayout.LayoutParams(rh.dpToPx(84), ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        val dashTv = TextView(ctxSafe).apply {
            text = "  -  "
            textSize = 17f
        }
        val highEt = android.widget.EditText(ctxSafe).apply {
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            gravity = android.view.Gravity.CENTER
            textSize = 17f
            hint = "180"
            setText(curTirHigh.toString())
            layoutParams = android.widget.LinearLayout.LayoutParams(rh.dpToPx(84), ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        setupNumberBox(lowEt) {
            if (customRow.visibility == View.VISIBLE) {
                clampWithToast(lowEt, 70, 170, "TIR 下限", 70)
            }
        }
        setupNumberBox(highEt) {
            if (customRow.visibility == View.VISIBLE) {
                val curLowVal = (lowEt.text.toString().toIntOrNull() ?: 70).coerceIn(70, 170)
                clampWithToast(highEt, curLowVal + 10, 180, "TIR 上限", 180)
            }
        }
        customRow.addView(lowEt)
        customRow.addView(dashTv)
        customRow.addView(highEt)

        tirPresetSpinner.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, pos: Int, id: Long) {
                when (pos) {
                    0 -> {
                        customRow.visibility = View.GONE
                        lowEt.setText("70")
                        highEt.setText("180")
                    }
                    1 -> {
                        customRow.visibility = View.GONE
                        lowEt.setText("70")
                        highEt.setText("140")
                    }
                    else -> {
                        customRow.visibility = View.VISIBLE
                    }
                }
            }
            override fun onNothingSelected(parent: android.widget.AdapterView<*>?) {}
        }

        container.addView(yLabel)
        container.addView(ySpinner)
        container.addView(customYEt)
        container.addView(tirLabel)
        container.addView(tirPresetSpinner)
        container.addView(customRow)

        val customTitleView = android.widget.LinearLayout(ctxSafe).apply {
            orientation = android.widget.LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding(rh.dpToPx(24), rh.dpToPx(18), rh.dpToPx(18), rh.dpToPx(4))
            val titleText = TextView(ctxSafe).apply {
                text = "Graph Y-Axis & Time In Range"
                textSize = 19f
                setTypeface(null, android.graphics.Typeface.BOLD)
                layoutParams = android.widget.LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f)
            }
            val iconColor = titleText.currentTextColor
            val iconSizePx = rh.dpToPx(20)
            val infoBtn = android.widget.LinearLayout(ctxSafe).apply {
                gravity = android.view.Gravity.CENTER
                setPadding(rh.dpToPx(8), rh.dpToPx(6), rh.dpToPx(8), rh.dpToPx(6))
                contentDescription = "Graph Y-Axis & TIR Help"
                isClickable = true
                isFocusable = true
                val iconView = android.widget.ImageView(ctxSafe).apply {
                    setImageDrawable(OverviewMenusImpl.createCrispInfoIconDrawable(iconColor, rh.dpToPx(1.5f).toFloat()))
                    scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
                }
                addView(iconView, android.widget.LinearLayout.LayoutParams(iconSizePx, iconSizePx))
                setOnClickListener {
                    val helpHtml = """
                        <b>【Y-Axis Max（グラフ縦軸上限）】</b><br/>
                        ・FreeStyle Libre の測定上限（400 mg/dL）に合わせて 180〜400 mg/dL から選択できます。<br/>
                        ・「Custom」を選ぶと入力欄が表示され、150〜450 mg/dL の範囲で任意の値を直接指定できます。<br/><br/>
                        <b>【Time In Range（目標血糖範囲の緑帯）】</b><br/>
                        ・Standard（70–180）、Tight（70–140）、「Custom」から選択できます。<br/>
                        ・「Custom」を選ぶと入力欄が表示され、70〜180 mg/dL の範囲内で下限・上限を指定できます。<br/>
                        ・70 未満や 180 超などの範囲外の値を入力した場合は警告表示のうえ自動で有効範囲内に補正されます。<br/>
                        ・TIR の上限値が Y-Axis Max より大きい場合も、グラフ上限に合わせて緑帯が自動調整され途切れずに表示されます。
                    """.trimIndent()
                    androidx.appcompat.app.AlertDialog.Builder(ctxSafe)
                        .setTitle("グラフ縦軸・TIR ガイド")
                        .setMessage(androidx.core.text.HtmlCompat.fromHtml(helpHtml, androidx.core.text.HtmlCompat.FROM_HTML_MODE_LEGACY))
                        .setPositiveButton("Close", null)
                        .show()
                }
            }
            addView(titleText)
            addView(infoBtn)
        }

        androidx.appcompat.app.AlertDialog.Builder(ctxSafe)
            .setCustomTitle(customTitleView)
            .setView(container)
            .setPositiveButton("OK") { dialog, _ ->
                val selectedVal = yValues[ySpinner.selectedItemPosition]
                val isCustomY = selectedVal < 0f
                val finalMaxMgdl = if (isCustomY) {
                    clampWithToast(customYEt, 150, 450, "Y-Axis Max", 280).toFloat()
                } else {
                    selectedVal
                }
                val isCustomTir = tirPresetSpinner.selectedItemPosition == 2
                val newLow = if (isCustomTir) {
                    clampWithToast(lowEt, 70, 170, "TIR 下限", 70)
                } else {
                    (lowEt.text.toString().toIntOrNull() ?: 70).coerceIn(70, 170)
                }
                val newHigh = if (isCustomTir) {
                    clampWithToast(highEt, newLow + 10, 180, "TIR 上限", 180)
                } else {
                    (highEt.text.toString().toIntOrNull() ?: 180).coerceIn(newLow + 10, 180)
                }
                sp.edit()
                    .putFloat("y_axis_max_mgdl", finalMaxMgdl)
                    .putBoolean("y_axis_is_custom", isCustomY)
                    .putBoolean("tir_is_custom", isCustomTir)
                    .putFloat("tir_low_mgdl", newLow.toFloat())
                    .putFloat("tir_high_mgdl", newHigh.toFloat())
                    .apply()
                dialog.dismiss()
                updateGraph()
                updateMdiStatsDashboard()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun updateNotification() {
    }

    private fun updateBg() {
        val lastBg = lastBgData.lastBg()
        val now = lastBg?.timestamp ?: dateUtil.now()
        var deltaVal: Double? = null
        var delta15Val: Double? = null
        var delta40Val: Double? = null

        if (lastBg != null) {
            val dbReadings = try {
                persistenceLayer.getBgReadingsDataFromTimeToTime(now - 60 * 60 * 1000L, now, false)
            } catch (_: Exception) {
                emptyList()
            }
            val readings = (if (dbReadings.isNotEmpty()) dbReadings else overviewData.bgReadingsArray)
                .sortedByDescending { it.timestamp }

            if (readings.size >= 2) {
                deltaVal = readings[0].value - readings[1].value
            }

            for (reading in readings) {
                val diffMins = (now - reading.timestamp) / (1000.0 * 60.0)
                if (delta15Val == null && diffMins in 12.0..25.0) {
                    delta15Val = lastBg.value - reading.value
                }
                if (delta40Val == null && diffMins in 35.0..55.0) {
                    delta40Val = lastBg.value - reading.value
                }
            }
        }

        runOnUiThread {
            _binding?.let { b ->
                if (lastBg != null) {
                    b.infoLayout.bg.text = decimalFormatter.to1Decimal(lastBg.value)
                    b.infoLayout.delta.text = decimalFormatter.to1Decimal(deltaVal ?: 0.0)
                    b.infoLayout.timeAgo.text = dateUtil.minAgo(rh, lastBg.timestamp)

                    b.infoLayout.arrow.text = getTrendSymbol(lastBg)
                    b.infoLayout.arrow.visibility = View.VISIBLE

                    b.infoLayout.avgDelta.text = delta15Val?.let { decimalFormatter.to1Decimal(it) } ?: "---"
                    b.infoLayout.longAvgDelta.text = delta40Val?.let { decimalFormatter.to1Decimal(it) } ?: "---"
                }
            }
        }
    }

    private fun updateTemporaryBasal() {
        runOnUiThread {
            _binding?.let { b ->
                b.infoLayout.baseBasal.text = "${decimalFormatter.to2Decimal(currentMdiBasalRate)} U/h"
            }
        }
    }

    private fun updateExtendedBolus() {
        runOnUiThread {
            _binding?.let { b ->
                b.infoLayout.extendedBolus.text = overviewData.extendedBolusText()
            }
        }
    }

    private fun updateIobCob() {
        val iob = iobCobCalculator.calculateIobFromBolus()
        val nowMs = dateUtil.now()
        var iobEndTs = 0L
        if (iob.iob > 0.005) {
            try {
                val res: Any? = persistenceLayer.getBolusesFromTimeToTime(nowMs - 8 * 3600_000L, nowMs, true)
                val activeBoluses = when (res) {
                    is List<*> -> res.filterIsInstance<app.aaps.core.data.model.BS>()
                    is io.reactivex.rxjava3.core.Single<*> -> (res.blockingGet() as? List<*>)?.filterIsInstance<app.aaps.core.data.model.BS>() ?: emptyList()
                    else -> emptyList()
                }
                for (b in activeBoluses) {
                    if (b.amount > 0.0) {
                        val endMs = b.timestamp + (b.icfg?.insulinEndTime ?: (5 * 3600_000L))
                        if (endMs > nowMs && endMs > iobEndTs) {
                            iobEndTs = endMs
                        }
                    }
                }
            } catch (_: Exception) {}
        }
        val iobText = if (iob.iob > 0.005 && iobEndTs > nowMs) {
            "${decimalFormatter.to2Decimal(iob.iob)} → ${dateUtil.timeString(iobEndTs)}"
        } else {
            decimalFormatter.to2Decimal(iob.iob)
        }
        val cobInfo = iobCobCalculator.getCobInfo("OverviewFragment")
        var cobVal = cobInfo.displayCob ?: 0.0
        if (cobVal <= 0.0) {
            try {
                val carbsList = persistenceLayer.getCarbsFromTimeToTimeExpanded(nowMs - 4 * 3600_000L, nowMs + 60 * 60_000L, true)
                var fallbackCob = 0.0
                for (item in carbsList) {
                    val elapsedMins = (nowMs - item.timestamp) / 60_000.0
                    val durMins = (item.amount * 4.5).coerceIn(60.0, 240.0)
                    if (elapsedMins in -60.0..durMins && item.amount > 0.0) {
                        val remain = if (elapsedMins <= 0.0) item.amount else item.amount * (1.0 - elapsedMins / durMins)
                        fallbackCob += remain.coerceAtLeast(0.0)
                    }
                }
                if (fallbackCob > 0.0) cobVal = fallbackCob
            } catch (_: Exception) {}
        }
        val finalCobVal = cobVal
        runOnUiThread {
            _binding?.let { b ->
                b.infoLayout.iob.text = iobText
                b.infoLayout.cob.text = decimalFormatter.to1Decimal(finalCobVal)
            }
        }
    }

    private fun processButtonsVisibility() {
        runOnUiThread {
            _binding?.let { b ->
                val isInit = config.appInitialized
                b.buttonsLayout.treatmentButton.visibility = (isInit && preferences.get(BooleanKey.OverviewShowTreatmentButton)).toVisibility()
                b.buttonsLayout.wizardButton.visibility = (isInit && preferences.get(BooleanKey.OverviewShowWizardButton)).toVisibility()
                b.buttonsLayout.cgmButton.visibility = (isInit && preferences.get(BooleanKey.OverviewShowCgmButton)).toVisibility()
                b.buttonsLayout.calibrationButton.visibility = (isInit && preferences.get(BooleanKey.OverviewShowCalibrationButton)).toVisibility()
                val applyStaticDisabledStyle: (TextView, Int) -> Unit = { btn, extraDarkenAlpha ->
                    btn.isEnabled = false
                    btn.isClickable = false
                    btn.alpha = 1.0f
                    val rawBg = b.buttonsLayout.insulinButton.background?.constantState?.newDrawable()?.mutate()
                    rawBg?.state = intArrayOf(android.R.attr.state_pressed, android.R.attr.state_enabled)
                    val staticBg = rawBg?.current?.constantState?.newDrawable()?.mutate() ?: rawBg
                    staticBg?.colorFilter = android.graphics.PorterDuffColorFilter(
                        android.graphics.Color.argb(110, 0, 0, 0),
                        android.graphics.PorterDuff.Mode.SRC_ATOP
                    )
                    btn.background = staticBg
                    btn.backgroundTintList = null
                    btn.setTextColor(android.graphics.Color.parseColor("#757575"))
                    val iconTint = if (extraDarkenAlpha > 110) "#5A5A5A" else "#757575"
                    androidx.core.widget.TextViewCompat.setCompoundDrawableTintList(
                        btn,
                        android.content.res.ColorStateList.valueOf(android.graphics.Color.parseColor(iconTint))
                    )
                    val drawables = btn.compoundDrawablesRelative
                    val mutated = drawables.map { d ->
                        d?.constantState?.newDrawable()?.mutate()?.apply {
                            colorFilter = android.graphics.PorterDuffColorFilter(
                                android.graphics.Color.argb(extraDarkenAlpha, 0, 0, 0),
                                android.graphics.PorterDuff.Mode.SRC_ATOP
                            )
                        }
                    }
                    btn.setCompoundDrawablesRelativeWithIntrinsicBounds(mutated[0], mutated[1], mutated[2], mutated[3])
                }
                applyStaticDisabledStyle(b.buttonsLayout.treatmentButton, 110)
                applyStaticDisabledStyle(b.buttonsLayout.calibrationButton, 150)
            }
        }
    }

    private fun processAps() {

        val mode = loop.runningMode
        runOnUiThread {
            _binding?.let { b ->
                b.infoLayout.apsModeText.text = mode.toString()
            }
        }
    }

    private fun updateProfile() {
        runOnUiThread {
            _binding?.let { b ->
                b.activeProfile.text = profileFunction.getProfileName()
            }
        }
    }

    private fun updateTemporaryTarget() {
        val activeTT = persistenceLayer.getTemporaryTargetActiveAt(dateUtil.now())
        runOnUiThread {
            _binding?.let { b ->
                if (activeTT != null) {
                    val unitStr = profileFunction.getUnits().toString()
                    val targetText = if (activeTT.lowTarget == activeTT.highTarget) {
                        "${decimalFormatter.to1Decimal(activeTT.lowTarget)} $unitStr"
                    } else {
                        "${decimalFormatter.to1Decimal(activeTT.lowTarget)} - ${decimalFormatter.to1Decimal(activeTT.highTarget)} $unitStr"
                    }
                    b.tempTarget.text = targetText
                } else {
                    val profile = profileFunction.getProfile()
                    if (profile != null) {
                        val targetVal = decimalFormatter.to1Decimal(profile.getTargetMgdl())
                        val unitStr = profileFunction.getUnits().toString()
                        b.tempTarget.text = "$targetVal $unitStr"
                    } else {
                        b.tempTarget.text = rh.gs(app.aaps.core.ui.R.string.value_unavailable_short)
                    }
                }
            }
        }
    }

    private fun updatePumpStatus() {
        runOnUiThread {
            _binding?.let { b ->
                b.pumpStatus.text = overviewData.pumpStatus
            }
        }
    }

    private fun updateCalcProgress() {
        runOnUiThread {
            _binding?.let { b ->
                b.progressBar.progress = overviewData.calcProgressPct
                b.progressBar.visibility = (overviewData.calcProgressPct < 100).toVisibility()
            }
        }
    }

    private fun prepareGraphsIfNeeded(size: Int) {
    }

    private fun popupBolusDialogIfRunning(onClick: Boolean) {
    }

    private fun getTrendSymbol(bgObj: Any): String {
        return try {
            val cls = bgObj.javaClass
            var directionStr = ""
            var directionInt: Int? = null
            for (fieldName in arrayOf("trendArrow", "direction", "trend", "slope", "arrow", "rawTrend")) {
                try {
                    val field = cls.getDeclaredField(fieldName)
                    field.isAccessible = true
                    val value = field.get(bgObj)
                    if (value != null) {
                        if (value is Number) {
                            directionInt = value.toInt()
                        } else {
                            directionStr = value.toString()
                        }
                        break
                    }
                } catch (_: Exception) {}
            }
            if (directionStr.isEmpty() && directionInt == null) {
                for (methodName in arrayOf("getTrendArrow", "getDirection")) {
                    try {
                        val method = cls.getMethod(methodName)
                        val res = method.invoke(bgObj)
                        if (res is Number) directionInt = res.toInt()
                        else if (res != null) directionStr = res.toString()
                        if (directionStr.isNotEmpty() || directionInt != null) break
                    } catch (_: Exception) {}
                }
            }

            if (directionInt != null) {
                return when (directionInt) {
                    1 -> "⇈"
                    2 -> "↑"
                    3 -> "↗"
                    4 -> "→"
                    5 -> "↘"
                    6 -> "↓"
                    7 -> "⇊"
                    else -> "→"
                }
            }

            val normalized = directionStr.uppercase().replace("_", "")
            when (normalized) {
                "TRIPLEUP", "⇈", "1" -> "⇈"
                "DOUBLEUP", "UPUP", "2" -> "⇈"
                "SINGLEUP", "UP", "3" -> "↑"
                "FORTYFIVEUP", "SINGLEUP45", "45UP", "4" -> "↗"
                "FLAT", "NONE", "5", "0" -> "→"
                "FORTYFIVEDOWN", "SINGLEDOWN45", "45DOWN", "6" -> "↘"
                "SINGLEDOWN", "DOWN", "7" -> "↓"
                "DOUBLEDOWN", "DOWNDOWN", "8" -> "⇊"
                "TRIPLEDOWN" -> "⇊"
                else -> {
                    when {
                        normalized.contains("DOUBLEUP") || normalized.contains("UPUP") || normalized.contains("⇈") -> "⇈"
                        normalized.contains("45UP") || normalized.contains("FORTYFIVEUP") || normalized.contains("↗") -> "↗"
                        normalized.contains("UP") || normalized.contains("↑") -> "↑"
                        normalized.contains("45DOWN") || normalized.contains("FORTYFIVEDOWN") || normalized.contains("↘") -> "↘"
                        normalized.contains("DOUBLEDOWN") || normalized.contains("DOWNDOWN") || normalized.contains("⇊") -> "⇊"
                        normalized.contains("DOWN") || normalized.contains("↓") -> "↓"
                        else -> "→"
                    }
                }
            }
        } catch (_: Exception) {
            "→"
        }
    }

    @SuppressLint("SetTextI18n")
    private fun updateMdiStatsDashboard() {
        val ctx = context ?: return
        if (!isAdded || _binding == null || !config.appInitialized) return
        val spanOptions = listOf(1, 7, 14, 30, 90)
        val days = statsSpanDays.coerceIn(1, 90)
        val spanMs = days * 24 * 3600_000L
        val offsetDays = statsDateOffsetDays.coerceAtLeast(0)
        val endMs = java.util.Calendar.getInstance().apply {
            timeInMillis = dateUtil.now()
            add(java.util.Calendar.DAY_OF_YEAR, -offsetDays)
            set(java.util.Calendar.HOUR_OF_DAY, 23)
            set(java.util.Calendar.MINUTE, 59)
            set(java.util.Calendar.SECOND, 59)
            set(java.util.Calendar.MILLISECOND, 999)
        }.timeInMillis
        val startMs = endMs - spanMs + 1L

        handler.post {
            try {
                val isMgdl = profileFunction.getUnits() == app.aaps.core.data.model.GlucoseUnit.MGDL
                val readings = try { persistenceLayer.getBgReadingsDataFromTimeToTime(startMs, endMs, false) } catch (_: Exception) { emptyList() }
                val sp = ctx.getSharedPreferences("mdi_graph_prefs", android.content.Context.MODE_PRIVATE)
                val tirLowMgdl = sp.getFloat("tir_low_mgdl", 70f).toDouble()
                val tirHighMgdl = sp.getFloat("tir_high_mgdl", 180f).toDouble()

                val mgList = ArrayList<Double>(readings.size)
                var sumMgdl = 0.0; var inTir = 0; var highCnt = 0; var lowCnt = 0; var vLowCnt = 0; var vHighCnt = 0
                for (r in readings) {
                    val mg = if (isMgdl) r.value else r.value * Constants.MMOLL_TO_MGDL
                    if (mg <= 0.0) continue
                    mgList.add(mg); sumMgdl += mg
                    if (mg < 54.0) vLowCnt++
                    if (mg < tirLowMgdl) lowCnt++ else if (mg > tirHighMgdl) highCnt++ else inTir++
                    if (mg > 250.0) vHighCnt++
                }
                val count = mgList.size
                val avgMgdl = if (count > 0) sumMgdl / count else 0.0
                val sdMgdl = if (count > 1) kotlin.math.sqrt(mgList.sumOf { (it - avgMgdl) * (it - avgMgdl) } / count) else 0.0
                val cvPct = if (avgMgdl > 0.0 && count > 1) (sdMgdl / avgMgdl) * 100.0 else 0.0
                val avgDisplay = if (count > 0) (if (isMgdl) avgMgdl.toInt().toString() else String.format(java.util.Locale.US, "%.1f", avgMgdl * Constants.MGDL_TO_MMOLL)) else "--"
                val sdDisplay = if (count > 1) (if (isMgdl) "SD ${sdMgdl.toInt()} mg/dL" else "SD ${String.format(java.util.Locale.US, "%.1f", sdMgdl * Constants.MGDL_TO_MMOLL)}") else "SD --"
                val tirPct = if (count > 0) ((inTir * 100.0) / count).toInt() else 0
                val highPct = if (count > 0) ((highCnt * 100.0) / count).toInt() else 0
                val lowPct = if (count > 0) (100 - tirPct - highPct).coerceAtLeast(0) else 0
                val gmiVal = if (count > 0) 3.31 + 0.02392 * avgMgdl else 0.0
                val griVal = if (count > 0) {
                    val vLowP = (vLowCnt * 100.0) / count; val lowP = ((lowCnt - vLowCnt).coerceAtLeast(0) * 100.0) / count
                    val vHighP = (vHighCnt * 100.0) / count; val highP = ((highCnt - vHighCnt).coerceAtLeast(0) * 100.0) / count
                    ((3.0 * vLowP) + (2.4 * lowP) + (1.6 * vHighP) + (0.8 * highP)).toInt().coerceIn(0, 100)
                } else 0
                val sortedAsc = readings.sortedBy { it.timestamp }
                val effectiveEndMs = minOf(endMs, dateUtil.now())
                var streakMins = 0
                var prevTs = effectiveEndMs
                for (i in sortedAsc.indices.reversed()) {
                    val r = sortedAsc[i]
                    if (r.timestamp > effectiveEndMs) continue
                    val gapMins = (prevTs - r.timestamp) / 60_000L
                    if (gapMins > 20L) break
                    val mg = if (isMgdl) r.value else r.value * Constants.MMOLL_TO_MGDL
                    if (mg in tirLowMgdl..tirHighMgdl) {
                        streakMins = ((effectiveEndMs - r.timestamp) / 60_000L).toInt().coerceAtLeast(0)
                        prevTs = r.timestamp
                    } else {
                        break
                    }
                }
                val streakStr = when {
                    streakMins >= 1440 -> "${streakMins / 1440}d ${(streakMins % 1440) / 60}h"
                    streakMins >= 60   -> "${streakMins / 60}h ${streakMins % 60}m"
                    else               -> "${streakMins}m"
                }
                val rawBoluses: Any? = persistenceLayer.getBolusesFromTimeToTime(startMs, endMs, true)
                val bolusList = when (rawBoluses) {
                    is List<*> -> rawBoluses.filterIsInstance<app.aaps.core.data.model.BS>()
                    is io.reactivex.rxjava3.core.Single<*> -> (rawBoluses.blockingGet() as? List<*>)?.filterIsInstance<app.aaps.core.data.model.BS>() ?: emptyList()
                    else -> emptyList()
                }
                var ultraSum = 0.0; var rapidSum = 0.0; var regularSum = 0.0
                for (b in bolusList) {
                    val lbl = (b.icfg?.insulinLabel ?: b.notes ?: "").lowercase()
                    when {
                        lbl.contains("ultra") || lbl.contains("fiasp") || lbl.contains("lyumjev") -> ultraSum += b.amount
                        lbl.contains("regular") || lbl.contains("actrapid") -> regularSum += b.amount
                        else -> rapidSum += b.amount
                    }
                }
                val carbsListStats = persistenceLayer.getCarbsFromTimeToTimeExpanded(startMs, endMs, true)
                val totCarbs = carbsListStats.sumOf { it.amount }
                val longActingStats = ArrayList<Triple<Long, String, Double>>()
                try {
                    for (m in persistenceLayer.javaClass.methods) {
                        val pTypes = m.parameterTypes
                        val isLong0 = pTypes.isNotEmpty() && (pTypes[0] == Long::class.javaPrimitiveType || pTypes[0] == java.lang.Long::class.java)
                        val isLong1 = pTypes.size >= 2 && (pTypes[1] == Long::class.javaPrimitiveType || pTypes[1] == java.lang.Long::class.java)
                        if (m.name.contains("TherapyEvent", ignoreCase = true) && isLong0 && isLong1) {
                            val rawRes = when (pTypes.size) {
                                2 -> m.invoke(persistenceLayer, startMs, endMs)
                                3 -> if (pTypes[2] == Boolean::class.javaPrimitiveType || pTypes[2] == java.lang.Boolean::class.java) m.invoke(persistenceLayer, startMs, endMs, false) else null
                                else -> null
                            }
                            val listRes = when (rawRes) {
                                is List<*> -> rawRes
                                is io.reactivex.rxjava3.core.Single<*> -> rawRes.blockingGet() as? List<*>
                                is io.reactivex.rxjava3.core.Maybe<*> -> rawRes.blockingGet() as? List<*>
                                else -> null
                            }
                            if (!listRes.isNullOrEmpty()) {
                                for (ev in listRes.filterIsInstance<app.aaps.core.data.model.TE>()) {
                                    val noteStr = ev.note ?: continue
                                    if (noteStr.startsWith("Lantus:", true) || noteStr.startsWith("Tresiba:", true)) {
                                        val name = noteStr.substringBefore(":").trim()
                                        val afterColon = noteStr.substringAfter(":").trim()
                                        val u = Regex("""[0-9]+(\.[0-9]+)?""").find(afterColon)?.value?.toDoubleOrNull() ?: 0.0
                                        if (u > 0.0) longActingStats.add(Triple(ev.timestamp, name, u))
                                    }
                                }
                                break
                            }
                        }
                    }
                } catch (_: Exception) {}
                val calDay = java.util.Calendar.getInstance()
                val activeDayKeys = HashSet<Int>()
                for (r in sortedAsc) {
                    calDay.timeInMillis = r.timestamp
                    activeDayKeys.add(calDay.get(java.util.Calendar.YEAR) * 1000 + calDay.get(java.util.Calendar.DAY_OF_YEAR))
                }
                for (cb in carbsListStats) {
                    if (cb.amount > 0.0) {
                        calDay.timeInMillis = cb.timestamp
                        activeDayKeys.add(calDay.get(java.util.Calendar.YEAR) * 1000 + calDay.get(java.util.Calendar.DAY_OF_YEAR))
                    }
                }
                for (b in bolusList) {
                    if (b.amount > 0.0) {
                        calDay.timeInMillis = b.timestamp
                        activeDayKeys.add(calDay.get(java.util.Calendar.YEAR) * 1000 + calDay.get(java.util.Calendar.DAY_OF_YEAR))
                    }
                }
                val activeDaysCount = if (days == 1) 1 else activeDayKeys.size.coerceIn(1, days)
                val dVal = activeDaysCount.toDouble()
                val activeDaysBadge = if (days > 1 && activeDaysCount < days) " (${activeDaysCount}d/${days}d)" else ""
                val avgBolusDay = (ultraSum + rapidSum + regularSum) / dVal; val avgCarbsDay = totCarbs / dVal
                val avgUltraDay = ultraSum / dVal; val avgRapidDay = rapidSum / dVal; val avgRegularDay = regularSum / dVal

                // 時間帯別（朝食 05-10時 / 昼食 11-15時 / 夕食 16-22時）食後血糖傾向の集計
                data class MealPostStats(val count: Int, val avgRiseMgdl: Int?, val postTirPct: Int?)
                val sortedBgAsc = sortedAsc.mapNotNull { r ->
                    val mg = if (isMgdl) r.value else r.value * Constants.MMOLL_TO_MGDL
                    if (mg > 0.0) Pair(r.timestamp, mg) else null
                }
                val allSortedCarbs = carbsListStats.filter { it.amount > 0.0 }.sortedBy { it.timestamp }
                val primaryMeals = allSortedCarbs.toMutableList().apply { clear() }
                for (cb in allSortedCarbs) {
                    val prev = primaryMeals.lastOrNull()
                    if (prev == null || (cb.timestamp - prev.timestamp) > 30 * 60_000L) {
                        primaryMeals.add(cb)
                    }
                }
                fun calcMealWindowStats(startHour: Int, endHour: Int): MealPostStats {
                    val calM = java.util.Calendar.getInstance()
                    val mealsInSlot = primaryMeals.filter { cb ->
                        calM.timeInMillis = cb.timestamp
                        val h = calM.get(java.util.Calendar.HOUR_OF_DAY)
                        h in startHour..endHour
                    }
                    if (mealsInSlot.isEmpty()) return MealPostStats(0, null, null)
                    val rises = ArrayList<Double>()
                    var postInTir = 0
                    var postTotal = 0
                    for (meal in mealsInSlot) {
                        val mTs = meal.timestamp
                        val nextMealTs = primaryMeals.firstOrNull { it.timestamp > mTs }?.timestamp
                        val windowEndTs = if (nextMealTs != null) {
                            minOf(mTs + 180 * 60_000L, nextMealTs - 5 * 60_000L)
                        } else {
                            mTs + 180 * 60_000L
                        }
                        if (windowEndTs <= mTs + 30 * 60_000L) continue
                        val preBg = sortedBgAsc
                            .filter { kotlin.math.abs(it.first - mTs) <= 20 * 60_000L }
                            .minByOrNull { kotlin.math.abs(it.first - mTs) }?.second
                        val postReadings = sortedBgAsc.filter { it.first in (mTs + 30 * 60_000L)..windowEndTs }
                        if (postReadings.isNotEmpty()) {
                            for ((_, pMg) in postReadings) {
                                postTotal++
                                if (pMg in tirLowMgdl..tirHighMgdl) postInTir++
                            }
                            if (preBg != null) {
                                val peakPost = postReadings.maxOf { it.second }
                                rises.add(peakPost - preBg)
                            }
                        }
                    }
                    val avgRise = if (rises.isNotEmpty()) kotlin.math.floor(rises.average() + 0.5).toInt() else null
                    val postTir = if (postTotal > 0) ((postInTir * 100.0) / postTotal).toInt() else null
                    return MealPostStats(mealsInSlot.size, avgRise, postTir)
                }
                val breakfastStats = calcMealWindowStats(5, 10)
                val lunchStats = calcMealWindowStats(11, 15)
                val dinnerStats = calcMealWindowStats(16, 22)

                runOnUiThread {
                    val container = _binding?.mdiStatsDashboard ?: return@runOnUiThread
                    val c = context ?: return@runOnUiThread
                    container.removeAllViews()
                    val cardBg = Color.parseColor("#1E242B"); val subTxt = Color.parseColor("#B0BEC5")
                    val greenCol = Color.parseColor("#00C853"); val orangeCol = Color.parseColor("#FF9800")
                    val redCol = Color.parseColor("#FF5252"); val blueCol = Color.parseColor("#29B6F6")
                    val navBar = android.widget.LinearLayout(c).apply {
                        orientation = android.widget.LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL
                        setPadding(rh.dpToPx(4), rh.dpToPx(4), rh.dpToPx(4), rh.dpToPx(4)); setBackgroundColor(cardBg)
                        layoutParams = android.widget.LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = rh.dpToPx(4) }
                    }
                    for (d in spanOptions) {
                        val isSel = (d == statsSpanDays)
                        navBar.addView(TextView(c).apply {
                            text = if (d == 1) "24h" else "${d}d"
                            textSize = 15f; setTypeface(null, android.graphics.Typeface.BOLD)
                            setTextColor(if (isSel) blueCol else Color.WHITE)
                            gravity = android.view.Gravity.CENTER
                            setPadding(0, rh.dpToPx(4), 0, rh.dpToPx(4))
                            layoutParams = android.widget.LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                            setOnClickListener { if (statsSpanDays != d) { statsSpanDays = d; updateMdiStatsDashboard() } }
                        })
                    }
                    val infoBtn = android.widget.LinearLayout(c).apply {
                        gravity = android.view.Gravity.CENTER; setPadding(rh.dpToPx(8), rh.dpToPx(4), rh.dpToPx(8), rh.dpToPx(4))
                        addView(android.widget.ImageView(c).apply { setImageDrawable(OverviewMenusImpl.createCrispInfoIconDrawable(Color.WHITE, rh.dpToPx(1.5f).toFloat())); scaleType = android.widget.ImageView.ScaleType.FIT_CENTER }, android.widget.LinearLayout.LayoutParams(rh.dpToPx(18), rh.dpToPx(18)))
                        setOnClickListener {
                            val hHtml = "<b>【統計ダッシュボード ガイド】</b><br/><br/>" +
                                "<b>■ 1ページ目（血糖コントロール）</b><br/>" +
                                "・<b>Avg BG</b>：選択期間の平均血糖値と測定回数<br/>" +
                                "・<b>TIR</b>：設定目標範囲内の達成率（%）と高値・低値割合<br/>" +
                                "・<b>CV / SD</b>：血糖変動係数（36%以下目安）と標準偏差<br/>" +
                                "・<b>GMI / GRI</b>：推定HbA1c（%）と低高血糖リスク指標（0〜100）<br/><br/>" +
                                "<b>■ 2ページ目（インスリン・食事・達成記録）</b><br/>" +
                                "・<b>Insulin Mix</b>：Ultra-Rapid / Rapid / Regular の1日平均内訳（U/d）<br/>" +
                                "・<b>Avg Carb / Bolus</b>：1日平均糖質（g/d）と追加インスリン（U/d）<br/>" +
                                "・<b>Highs / Lows</b>：目標上限超え・下限未満の測定回数<br/>" +
                                "・<b>TIR Streak</b>：現在の目標範囲の連続達成時間<br/><br/>" +
                                "<b>■ 3ページ目（時間帯別・食後血糖傾向）</b><br/>" +
                                "・<b>Breakfast（05–10時）/ Lunch（11–15時）/ Dinner（16–22時）</b>ごとの食後30〜180分の平均血糖上昇幅（+○○ mg/dL）と食後TIR（%）を比較表示（糖質比 IC の微調整目安に活用）<br/><br/>" +
                                "<b>■ 4ページ目（日内パターン / AGP）</b><br/>" +
                                "・<b>24h 選択時</b>：対象日の血糖推移＋ボーラス（水色▲）・カーボ（橙▲）・持効型を表示（▲付近をタップすると前後20分以内のインスリン・糖質内訳をトーストで一括表示）<br/>" +
                                "・<b>7d〜90d 選択時</b>：時間帯別の AGP パーセンタイルを表示<br/>" +
                                "　- <b>白太線（50% 中央値）</b>：各時間帯の真ん中（平均的な傾向）。緑帯内に水平に近いほど安定<br/>" +
                                "　- <b>水色帯（25-75% 日常幅）</b>：データの真ん中50%。幅が狭いほど日ごとのバラつきが少なめ<br/>" +
                                "　- <b>ゴールド帯（5-95% 全体幅）</b>：まれな急上昇・低血糖を含む全体90%の変動幅<br/><br/>" +
                                "<b>■ 操作方法</b><br/>" +
                                "・上部の <b>24h / 7d / 14d / 30d / 90d</b> で集計期間を切替<br/>" +
                                "・<b>◀ 日付 ▶</b> で基準日を移動（日付タップで今日へ復帰）<br/>" +
                                "・下部の <b>●   ○   ○   ○</b> タップまたは横スワイプで4ページ切替"

                            androidx.appcompat.app.AlertDialog.Builder(c).setTitle("統計ダッシュボード ガイド").setMessage(app.aaps.core.utils.HtmlHelper.fromHtml(hHtml)).setPositiveButton("Close", null).show()
                        }
                    }
                    navBar.addView(infoBtn); container.addView(navBar)

                    val dateFmt = java.text.SimpleDateFormat("MM/dd (E)", java.util.Locale.US)
                    val shortFmt = java.text.SimpleDateFormat("MM/dd", java.util.Locale.US)
                    val dateLabelStr = if (days == 1) {
                        dateFmt.format(java.util.Date(endMs))
                    } else {
                        "${shortFmt.format(java.util.Date(startMs))} - ${shortFmt.format(java.util.Date(endMs))}"
                    }
                    val dateNavBar = android.widget.RelativeLayout(c).apply {
                        setPadding(rh.dpToPx(8), rh.dpToPx(3), rh.dpToPx(8), rh.dpToPx(3))
                        setBackgroundColor(cardBg)
                        layoutParams = android.widget.LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = rh.dpToPx(4) }
                    }
                    val centerGroup = android.widget.LinearLayout(c).apply {
                        orientation = android.widget.LinearLayout.HORIZONTAL
                        gravity = android.view.Gravity.CENTER
                        layoutParams = android.widget.RelativeLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                            addRule(android.widget.RelativeLayout.CENTER_IN_PARENT)
                        }
                    }
                    val prevDayBtn = TextView(c).apply {
                        text = "◀"
                        textSize = 15f
                        setTypeface(null, android.graphics.Typeface.BOLD)
                        setTextColor(blueCol)
                        setPadding(rh.dpToPx(14), rh.dpToPx(2), rh.dpToPx(14), rh.dpToPx(2))
                        setOnClickListener {
                            statsDateOffsetDays += 1
                            updateMdiStatsDashboard()
                        }
                    }
                    val dateCenterTv = TextView(c).apply {
                        text = dateLabelStr
                        textSize = 13.5f
                        setTypeface(null, android.graphics.Typeface.BOLD)
                        setTextColor(Color.WHITE)
                        setPadding(rh.dpToPx(6), rh.dpToPx(2), rh.dpToPx(6), rh.dpToPx(2))
                    }
                    val nextDayBtn = TextView(c).apply {
                        text = "▶"
                        textSize = 15f
                        setTypeface(null, android.graphics.Typeface.BOLD)
                        setTextColor(if (offsetDays > 0) blueCol else Color.parseColor("#546E7A"))
                        setPadding(rh.dpToPx(14), rh.dpToPx(2), rh.dpToPx(14), rh.dpToPx(2))
                        isEnabled = offsetDays > 0
                        setOnClickListener {
                            if (statsDateOffsetDays > 0) {
                                statsDateOffsetDays = (statsDateOffsetDays - 1).coerceAtLeast(0)
                                updateMdiStatsDashboard()
                            }
                        }
                    }
                    centerGroup.addView(prevDayBtn)
                    centerGroup.addView(dateCenterTv)
                    centerGroup.addView(nextDayBtn)
                    dateNavBar.addView(centerGroup)

                    if (offsetDays > 0) {
                        val todayJumpBtn = TextView(c).apply {
                            text = "Today"
                            textSize = 14f
                            setTypeface(null, android.graphics.Typeface.BOLD)
                            setTextColor(Color.WHITE)
                            background = android.graphics.drawable.GradientDrawable().apply {
                                setColor(Color.argb(65, 41, 182, 246))
                                setStroke(rh.dpToPx(1), blueCol)
                                cornerRadius = rh.dpToPx(6).toFloat()
                            }
                            setPadding(rh.dpToPx(12), rh.dpToPx(4), rh.dpToPx(12), rh.dpToPx(4))
                            layoutParams = android.widget.RelativeLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                                addRule(android.widget.RelativeLayout.ALIGN_PARENT_END)
                                addRule(android.widget.RelativeLayout.CENTER_VERTICAL)
                            }
                            setOnClickListener {
                                statsDateOffsetDays = 0
                                updateMdiStatsDashboard()
                            }
                        }
                        dateNavBar.addView(todayJumpBtn)
                    }
                    container.addView(dateNavBar)

                    fun makeCard(title: String, leftText: String, leftColor: Int, leftSize: Float, rightLines: List<Pair<String, Int>>) = android.widget.LinearLayout(c).apply {
                        orientation = android.widget.LinearLayout.VERTICAL; setBackgroundColor(cardBg); setPadding(rh.dpToPx(8), rh.dpToPx(5), rh.dpToPx(8), rh.dpToPx(5))
                        layoutParams = android.widget.LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply { marginStart = rh.dpToPx(2); marginEnd = rh.dpToPx(2) }
                        addView(TextView(c).apply { text = title; textSize = 14f; setTypeface(null, android.graphics.Typeface.BOLD); setTextColor(Color.WHITE) })
                        val body = android.widget.LinearLayout(c).apply { orientation = android.widget.LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL; setPadding(0, rh.dpToPx(2), 0, 0) }
                        body.addView(TextView(c).apply { text = leftText; textSize = leftSize; setTypeface(null, android.graphics.Typeface.BOLD); setTextColor(leftColor); layoutParams = android.widget.LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f) })
                        val rightCol = android.widget.LinearLayout(c).apply { orientation = android.widget.LinearLayout.VERTICAL; gravity = android.view.Gravity.END; layoutParams = android.widget.LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.15f) }
                        for ((rTxt, rCol) in rightLines) rightCol.addView(TextView(c).apply { text = rTxt; textSize = 13.5f; setTypeface(null, android.graphics.Typeface.BOLD); setTextColor(rCol); gravity = android.view.Gravity.END })
                        body.addView(rightCol); addView(body)
                    }
                    val pageW = container.width.takeIf { it > 0 } ?: (resources.displayMetrics.widthPixels - rh.dpToPx(8))
                    statsPageIdx = statsPageIdx.coerceIn(0, 3)
                    fun dotsText(idx: Int) = when (idx) {
                        0 -> "●   ○   ○   ○"
                        1 -> "○   ●   ○   ○"
                        2 -> "○   ○   ●   ○"
                        else -> "○   ○   ○   ●"
                    }
                    var dotsRef: TextView? = null
                    val pager = object : android.widget.HorizontalScrollView(c) {
                        var downX = 0f
                        override fun dispatchTouchEvent(ev: android.view.MotionEvent): Boolean { parent?.requestDisallowInterceptTouchEvent(true); return super.dispatchTouchEvent(ev) }
                        override fun onInterceptTouchEvent(ev: android.view.MotionEvent): Boolean { if (ev.action == android.view.MotionEvent.ACTION_DOWN) downX = ev.x; return super.onInterceptTouchEvent(ev) }
                        override fun onTouchEvent(ev: android.view.MotionEvent): Boolean {
                            if (ev.action == android.view.MotionEvent.ACTION_UP) {
                                val dx = ev.x - downX
                                if (kotlin.math.abs(dx) > rh.dpToPx(35)) {
                                    statsPageIdx = if (dx < 0) (statsPageIdx + 1) % 4 else (statsPageIdx + 3) % 4
                                }
                                smoothScrollTo(pageW * statsPageIdx, 0)
                                dotsRef?.text = dotsText(statsPageIdx); return true
                            }
                            return super.onTouchEvent(ev)
                        }
                    }.apply { isHorizontalScrollBarEnabled = false }
                    val dotsBar = object : TextView(c) {
                        var downX = 0f
                        override fun onTouchEvent(ev: android.view.MotionEvent): Boolean {
                            parent?.requestDisallowInterceptTouchEvent(true)
                            when (ev.action) {
                                android.view.MotionEvent.ACTION_DOWN -> downX = ev.x
                                android.view.MotionEvent.ACTION_UP -> {
                                    val dx = ev.x - downX
                                    if (kotlin.math.abs(dx) > rh.dpToPx(25)) {
                                        statsPageIdx = if (dx < 0) (statsPageIdx + 1) % 4 else (statsPageIdx + 3) % 4
                                        pager.smoothScrollTo(pageW * statsPageIdx, 0)
                                        text = dotsText(statsPageIdx)
                                    } else {
                                        performClick()
                                    }
                                }
                            }
                            return true
                        }
                    }.apply {
                        text = dotsText(statsPageIdx)
                        textSize = 15f; setTypeface(null, android.graphics.Typeface.BOLD); setTextColor(blueCol); gravity = android.view.Gravity.CENTER
                        setBackgroundColor(cardBg); setPadding(0, rh.dpToPx(5), 0, rh.dpToPx(5))
                        layoutParams = android.widget.LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = rh.dpToPx(4) }
                    }
                    dotsRef = dotsBar
                    dotsBar.setOnClickListener {
                        statsPageIdx = (statsPageIdx + 1) % 4
                        pager.smoothScrollTo(pageW * statsPageIdx, 0)
                        dotsBar.text = dotsText(statsPageIdx)
                    }
                    fun buildPage(r1c1: View, r1c2: View, r2c1: View, r2c2: View) = android.widget.LinearLayout(c).apply {
                        orientation = android.widget.LinearLayout.VERTICAL; layoutParams = android.widget.LinearLayout.LayoutParams(pageW, ViewGroup.LayoutParams.WRAP_CONTENT)
                        addView(android.widget.LinearLayout(c).apply { orientation = android.widget.LinearLayout.HORIZONTAL; layoutParams = android.widget.LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = rh.dpToPx(4) }; addView(r1c1); addView(r1c2) })
                        addView(android.widget.LinearLayout(c).apply { orientation = android.widget.LinearLayout.HORIZONTAL; addView(r2c1); addView(r2c2) })
                    }
                    val page1 = buildPage(
                        makeCard("Avg BG", avgDisplay, greenCol, 22f, listOf((if (isMgdl) "mg/dL" else "mmol/L") to subTxt, "($count)$activeDaysBadge" to subTxt)),
                        makeCard("TIR (${tirLowMgdl.toInt()}-${tirHighMgdl.toInt()})", "${tirPct}%", greenCol, 22f, listOf("High ${highPct}%" to orangeCol, "Low ${lowPct}%" to redCol)),
                        makeCard("CV / SD", if (count > 1) String.format(java.util.Locale.US, "%.1f%%", cvPct) else "--", if (cvPct <= 36.0) greenCol else orangeCol, 21f, listOf(sdDisplay to subTxt, "Target ≤36%" to subTxt)),
                        makeCard("GMI / GRI", if (count > 0) String.format(java.util.Locale.US, "%.1f%%", gmiVal) else "--", Color.WHITE, 21f, listOf("Est. HbA1c" to subTxt, "GRI: $griVal" to (if (griVal <= 20) greenCol else orangeCol)))
                    )
                        val mixCard = android.widget.LinearLayout(c).apply {
                            orientation = android.widget.LinearLayout.VERTICAL; setBackgroundColor(cardBg); setPadding(rh.dpToPx(8), rh.dpToPx(5), rh.dpToPx(8), rh.dpToPx(5))
                            layoutParams = android.widget.LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply { marginStart = rh.dpToPx(2); marginEnd = rh.dpToPx(2) }
                            addView(TextView(c).apply { text = "Insulin Mix (U/d)$activeDaysBadge"; textSize = 13.5f; setTypeface(null, android.graphics.Typeface.BOLD); setTextColor(Color.WHITE) })
                            for ((mName, mVal, mCol) in listOf(
                                Triple("Ultra-Rapid", avgUltraDay, Color.parseColor("#4FC3F7")),
                                Triple("Rapid", avgRapidDay, Color.parseColor("#81D4FA")),
                                Triple("Regular", avgRegularDay, Color.parseColor("#B3E5FC"))
                            )) {
                                val r = android.widget.LinearLayout(c).apply { orientation = android.widget.LinearLayout.HORIZONTAL }
                                r.addView(TextView(c).apply { text = mName; textSize = 12.5f; setTypeface(null, android.graphics.Typeface.BOLD); setTextColor(mCol); layoutParams = android.widget.LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f) })
                                r.addView(TextView(c).apply { text = "${decimalFormatter.to1Decimal(mVal)}U"; textSize = 12.5f; setTypeface(null, android.graphics.Typeface.BOLD); setTextColor(Color.WHITE); gravity = android.view.Gravity.END })
                                addView(r)
                            }
                        }
                        val page2 = buildPage(
                            mixCard,
                            makeCard("Avg Carb / Bolus", "${avgCarbsDay.toInt()}g", Color.parseColor("#FF7043"), 21f, listOf("per day$activeDaysBadge" to subTxt, "💉 ${decimalFormatter.to1Decimal(avgBolusDay)} U/d" to blueCol)),
                            makeCard("Highs / Lows", "${highCnt + lowCnt}", orangeCol, 22f, listOf("High: $highCnt" to orangeCol, "Low: $lowCnt" to redCol)),
                            makeCard("TIR Streak", streakStr, greenCol, 21f, listOf("In Range" to subTxt, "Continuous" to subTxt))
                        )
                    // 新3ページ目：時間帯別・食後血糖傾向（Breakfast / Lunch / Dinner）
                    fun makeMealSlotCard(title: String, timeRange: String, st: MealPostStats): android.widget.LinearLayout {
                        val riseStr = if (st.avgRiseMgdl != null) {
                            val sign = if (st.avgRiseMgdl >= 0) "+" else ""
                            if (isMgdl) "$sign${st.avgRiseMgdl}" else "$sign${String.format(java.util.Locale.US, "%.1f", st.avgRiseMgdl * Constants.MGDL_TO_MMOLL)}"
                        } else "--"
                        val riseCol = when {
                            st.avgRiseMgdl == null -> subTxt
                            st.avgRiseMgdl <= 50 -> greenCol
                            st.avgRiseMgdl <= 80 -> orangeCol
                            else -> redCol
                        }
                        val tirStr = if (st.postTirPct != null) "TIR ${st.postTirPct}%" else "TIR --"
                        val tirCol = when {
                            st.postTirPct == null -> subTxt
                            st.postTirPct >= 70 -> greenCol
                            st.postTirPct >= 50 -> orangeCol
                            else -> redCol
                        }
                        return android.widget.LinearLayout(c).apply {
                            orientation = android.widget.LinearLayout.VERTICAL
                            setBackgroundColor(cardBg)
                            setPadding(rh.dpToPx(8), rh.dpToPx(6), rh.dpToPx(8), rh.dpToPx(6))
                            layoutParams = android.widget.LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply {
                                marginStart = rh.dpToPx(2)
                                marginEnd = rh.dpToPx(2)
                            }
                            addView(TextView(c).apply {
                                text = title
                                textSize = 14f
                                setTypeface(null, android.graphics.Typeface.BOLD)
                                setTextColor(Color.WHITE)
                            })
                            addView(TextView(c).apply {
                                text = "$timeRange (${st.count})"
                                textSize = 11.5f
                                setTextColor(subTxt)
                                setPadding(0, rh.dpToPx(1), 0, rh.dpToPx(4))
                            })
                            addView(TextView(c).apply {
                                text = riseStr
                                textSize = 21f
                                setTypeface(null, android.graphics.Typeface.BOLD)
                                setTextColor(riseCol)
                            })
                            addView(TextView(c).apply {
                                text = if (isMgdl) "Peak rise (mg/dL)" else "Peak rise (mmol/L)"
                                textSize = 11f
                                setTextColor(subTxt)
                                setPadding(0, 0, 0, rh.dpToPx(4))
                            })
                            addView(TextView(c).apply {
                                text = tirStr
                                textSize = 13.5f
                                setTypeface(null, android.graphics.Typeface.BOLD)
                                setTextColor(tirCol)
                            })
                        }
                    }

                    val page3 = android.widget.LinearLayout(c).apply {
                        orientation = android.widget.LinearLayout.HORIZONTAL
                        layoutParams = android.widget.LinearLayout.LayoutParams(pageW, ViewGroup.LayoutParams.MATCH_PARENT)
                        addView(makeMealSlotCard("Breakfast", "05-10h", breakfastStats))
                        addView(makeMealSlotCard("Lunch", "11-15h", lunchStats))
                        addView(makeMealSlotCard("Dinner", "16-22h", dinnerStats))
                    }

                    // 4ページ目：日内パターン / AGP パーセンタイルチャート
                    val yMaxChartMgdl = sp.getFloat("y_axis_max_mgdl", 280f).toDouble().coerceIn(150.0, 450.0)
                    val page4 = android.widget.LinearLayout(c).apply {
                        orientation = android.widget.LinearLayout.VERTICAL
                        setBackgroundColor(cardBg)
                        setPadding(rh.dpToPx(8), rh.dpToPx(6), rh.dpToPx(8), rh.dpToPx(6))
                        layoutParams = android.widget.LinearLayout.LayoutParams(pageW, ViewGroup.LayoutParams.MATCH_PARENT)
                    }
                    val p4Header = android.widget.LinearLayout(c).apply {
                        orientation = android.widget.LinearLayout.HORIZONTAL
                        gravity = android.view.Gravity.CENTER_VERTICAL
                    }
                    p4Header.addView(TextView(c).apply {
                        text = if (days == 1) "Daily Pattern & Treatments (24h)" else "AGP Percentile Profile (${days}d)"
                        textSize = 13.5f; setTypeface(null, android.graphics.Typeface.BOLD); setTextColor(Color.WHITE)
                        layoutParams = android.widget.LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    })
                    if (days > 1) {
                        p4Header.addView(TextView(c).apply {
                            text = app.aaps.core.utils.HtmlHelper.fromHtml(
                                "<font color='#FFE082'>■ 5-95%</font>  <font color='#29B6F6'><b>■ 25-75%</b></font>  <font color='#FFFFFF'><b>━ 50%</b></font>"
                            )
                            textSize = 11f
                        })
                    }
                    page4.addView(p4Header)

                    val chartView = object : View(c) {
                        override fun onDraw(canvas: android.graphics.Canvas) {
                            super.onDraw(canvas)
                            val w = width.toFloat(); val h = height.toFloat()
                            if (w <= 0f || h <= 0f) return
                            val padL = rh.dpToPx(30).toFloat(); val padR = rh.dpToPx(16).toFloat()
                            val padT = rh.dpToPx(6).toFloat(); val padB = rh.dpToPx(16).toFloat()
                            val cw = (w - padL - padR).coerceAtLeast(10f)
                            val ch = (h - padT - padB).coerceAtLeast(10f)
                            fun yOf(mg: Double) = padT + ch * (1f - (mg.coerceIn(0.0, yMaxChartMgdl) / yMaxChartMgdl).toFloat())

                            val tirHighY = yOf(tirHighMgdl)
                            val tirLowY = yOf(tirLowMgdl)
                            if (days == 1) {
                                val tirBandPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                                    color = Color.argb(38, 0, 230, 118)
                                    style = android.graphics.Paint.Style.FILL
                                }
                                canvas.drawRect(padL, tirHighY, padL + cw, tirLowY, tirBandPaint)
                            } else {
                                val tirLinePaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                                    color = Color.argb(115, 0, 230, 118)
                                    strokeWidth = rh.dpToPx(1.0f).toFloat()
                                    style = android.graphics.Paint.Style.STROKE
                                }
                                canvas.drawLine(padL, tirHighY, padL + cw, tirHighY, tirLinePaint)
                                canvas.drawLine(padL, tirLowY, padL + cw, tirLowY, tirLinePaint)
                            }

                            val gridPaint = android.graphics.Paint().apply { color = Color.argb(55, 255, 255, 255); strokeWidth = 1f }
                            val lblPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = rh.dpToPx(10).toFloat() }
                            var gy = 0.0
                            while (gy <= yMaxChartMgdl + 0.1) {
                                val py = yOf(gy)
                                canvas.drawLine(padL, py, padL + cw, py, gridPaint)
                                lblPaint.textAlign = android.graphics.Paint.Align.RIGHT
                                val yStr = if (isMgdl) gy.toInt().toString() else String.format(java.util.Locale.US, "%.0f", gy * Constants.MGDL_TO_MMOLL)
                                canvas.drawText(yStr, padL - rh.dpToPx(3), py + rh.dpToPx(3), lblPaint)
                                gy += 80.0
                            }
                            lblPaint.textAlign = android.graphics.Paint.Align.CENTER
                            for (stepIdx in 0..4) {
                                val ratio = stepIdx / 4f
                                val px = padL + cw * ratio
                                canvas.drawLine(px, padT, px, padT + ch, gridPaint)
                                val labelTxt = String.format(java.util.Locale.US, "%02d:00", stepIdx * 6)
                                canvas.drawText(labelTxt, px, h - rh.dpToPx(4), lblPaint)
                            }

                            val activeDaysCount = readings.map {
                                val cCal = java.util.Calendar.getInstance().apply { timeInMillis = it.timestamp }
                                cCal.get(java.util.Calendar.YEAR) * 1000 + cCal.get(java.util.Calendar.DAY_OF_YEAR)
                            }.distinct().size

                            if (readings.isEmpty()) {
                                val emptyPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                                    color = subTxt; textSize = rh.dpToPx(12).toFloat(); textAlign = android.graphics.Paint.Align.CENTER
                                }
                                val midTirY = yOf((tirHighMgdl + tirLowMgdl) / 2.0)
                                val centerY = midTirY - (emptyPaint.ascent() + emptyPaint.descent()) / 2f
                                canvas.drawText("No CGM data for this period", padL + cw / 2f, centerY, emptyPaint)
                            } else if (days > 1 && activeDaysCount < days) {
                                val warnPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                                    color = orangeCol; textSize = rh.dpToPx(9.5f).toFloat(); textAlign = android.graphics.Paint.Align.RIGHT; isFakeBoldText = true
                                }
                                canvas.drawText("Partial data (${activeDaysCount}d / ${days}d)", w - rh.dpToPx(2), padT + rh.dpToPx(11), warnPaint)
                            }

                            if (days == 1) {
                                val spanSafe = (endMs - startMs).coerceAtLeast(1L).toFloat()
                                fun xOfTs(ts: Long) = padL + cw * (((ts - startMs).coerceIn(0L, endMs - startMs)) / spanSafe)
                                val linePaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = rh.dpToPx(2).toFloat(); style = android.graphics.Paint.Style.STROKE }
                                var prevX = -1f; var prevY = -1f
                                for (r in sortedAsc) {
                                    val mg = if (isMgdl) r.value else r.value * Constants.MMOLL_TO_MGDL
                                    if (mg <= 0.0) continue
                                    val px = xOfTs(r.timestamp); val py = yOf(mg)
                                    linePaint.color = when { mg < tirLowMgdl -> redCol; mg > tirHighMgdl -> orangeCol; else -> Color.WHITE }
                                    if (prevX >= 0f && (px - prevX) < cw * 0.12f) canvas.drawLine(prevX, prevY, px, py, linePaint)
                                    prevX = px; prevY = py
                                }
                                val markPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { style = android.graphics.Paint.Style.FILL }
                                val markTxt = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { textSize = rh.dpToPx(8.5f).toFloat(); textAlign = android.graphics.Paint.Align.CENTER; isFakeBoldText = true }
                                val triR = rh.dpToPx(4).toFloat()
                                for (b in bolusList.filter { it.amount > 0.0 }) {
                                    val px = xOfTs(b.timestamp); val py = padT + ch * 0.16f
                                    markPaint.color = blueCol
                                    val path = android.graphics.Path().apply { moveTo(px, py - triR); lineTo(px - triR, py + triR); lineTo(px + triR, py + triR); close() }
                                    canvas.drawPath(path, markPaint)
                                }
                                for (cb in carbsListStats.filter { it.amount > 0.0 }) {
                                    val px = xOfTs(cb.timestamp); val py = padT + ch * 0.86f
                                    markPaint.color = Color.parseColor("#FF7043")
                                    val path = android.graphics.Path().apply { moveTo(px, py - triR); lineTo(px - triR, py + triR); lineTo(px + triR, py + triR); close() }
                                    canvas.drawPath(path, markPaint)
                                }
                                for ((laTs, laName, laU) in longActingStats) {
                                    val px = xOfTs(laTs); val py = padT + ch * 0.96f
                                    markTxt.color = Color.parseColor("#64B5F6")
                                    canvas.drawText("${laName.take(3)}:${laU.toInt()}U", px, py, markTxt)
                                }
                            } else {
                                val buckets = Array(48) { ArrayList<Double>() }
                                val cal = java.util.Calendar.getInstance()
                                for (r in readings) {
                                    val mg = if (isMgdl) r.value else r.value * Constants.MMOLL_TO_MGDL
                                    if (mg <= 0.0) continue
                                    cal.timeInMillis = r.timestamp
                                    val slot = ((cal.get(java.util.Calendar.HOUR_OF_DAY) * 60 + cal.get(java.util.Calendar.MINUTE)) / 30).coerceIn(0, 47)
                                    buckets[slot].add(mg)
                                }
                                fun pctVal(sorted: List<Double>, p: Double): Double {
                                    val idx = ((sorted.size - 1) * p).toInt().coerceIn(0, sorted.lastIndex)
                                    return sorted[idx]
                                }
                                data class AgpSlot(val slot: Int, val x: Float, val y5: Float, val y25: Float, val y50: Float, val y75: Float, val y95: Float)
                                val segments = ArrayList<ArrayList<AgpSlot>>()
                                var curSeg = ArrayList<AgpSlot>()
                                for (s in 0 until 48) {
                                    if (buckets[s].isEmpty()) {
                                        if (curSeg.isNotEmpty()) { segments.add(curSeg); curSeg = ArrayList() }
                                        continue
                                    }
                                    val srt = buckets[s].sorted()
                                    curSeg.add(AgpSlot(
                                        s, padL + cw * ((s + 0.5f) / 48f),
                                        yOf(pctVal(srt, 0.05)), yOf(pctVal(srt, 0.25)),
                                        yOf(pctVal(srt, 0.50)), yOf(pctVal(srt, 0.75)), yOf(pctVal(srt, 0.95))
                                    ))
                                }
                                if (curSeg.isNotEmpty()) segments.add(curSeg)
                                val band95Paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(115, 255, 224, 130); style = android.graphics.Paint.Style.FILL }
                                val band75Paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(215, 2, 136, 209); style = android.graphics.Paint.Style.FILL }
                                val medPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; strokeWidth = rh.dpToPx(2.5f).toFloat(); style = android.graphics.Paint.Style.STROKE }
                                for (seg in segments) {
                                    if (seg.size >= 2) {
                                        val p95Path = android.graphics.Path().apply {
                                            moveTo(seg[0].x, seg[0].y95)
                                            for (i in 1 until seg.size) lineTo(seg[i].x, seg[i].y95)
                                            for (i in seg.indices.reversed()) lineTo(seg[i].x, seg[i].y5)
                                            close()
                                        }
                                        val p75Path = android.graphics.Path().apply {
                                            moveTo(seg[0].x, seg[0].y75)
                                            for (i in 1 until seg.size) lineTo(seg[i].x, seg[i].y75)
                                            for (i in seg.indices.reversed()) lineTo(seg[i].x, seg[i].y25)
                                            close()
                                        }
                                        val medPath = android.graphics.Path().apply {
                                            moveTo(seg[0].x, seg[0].y50)
                                            for (i in 1 until seg.size) lineTo(seg[i].x, seg[i].y50)
                                        }
                                        canvas.drawPath(p95Path, band95Paint)
                                        canvas.drawPath(p75Path, band75Paint)
                                        canvas.drawPath(medPath, medPaint)
                                    } else if (seg.size == 1) {
                                        canvas.drawCircle(seg[0].x, seg[0].y50, rh.dpToPx(2.5f).toFloat(), medPaint)
                                    }
                                }
                            }
                        }
                    }.apply {
                        layoutParams = android.widget.LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, rh.dpToPx(102))
                        if (days == 1) {
                            setOnTouchListener { v, ev ->
                                if (ev.action == android.view.MotionEvent.ACTION_UP && v.width > 0) {
                                    val padL = rh.dpToPx(30).toFloat()
                                    val padR = rh.dpToPx(16).toFloat()
                                    val cw = (v.width - padL - padR).coerceAtLeast(10f)
                                    val ratio = ((ev.x - padL) / cw).coerceIn(0f, 1f)
                                    val tapTs = startMs + ((endMs - startMs) * ratio).toLong()
                                    val windowMs = 20 * 60_000L
                                    val tFmt = java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault())
                                    val lines = ArrayList<String>()
                                    for (b in bolusList.filter { it.amount > 0.0 && kotlin.math.abs(it.timestamp - tapTs) <= windowMs }.sortedBy { it.timestamp }) {
                                        val lbl = (b.icfg?.insulinLabel ?: b.notes ?: "Bolus").replace(Regex("""#mix_\d+"""), "").replace("(MDI)", "").trim().ifBlank { "Bolus" }
                                        lines.add("[${tFmt.format(java.util.Date(b.timestamp))}] $lbl: ${decimalFormatter.to2Decimal(b.amount)}U")
                                    }
                                    for (cb in carbsListStats.filter { it.amount > 0.0 && kotlin.math.abs(it.timestamp - tapTs) <= windowMs }.sortedBy { it.timestamp }) {
                                        lines.add("[${tFmt.format(java.util.Date(cb.timestamp))}] Carbs: ${cb.amount.toInt()}g")
                                    }
                                    if (lines.isNotEmpty()) {
                                        ToastUtils.infoToast(c, lines.joinToString("\n"))
                                    }
                                }
                                true
                            }
                        }
                    }
                    page4.addView(chartView)

                    val pagesRow = android.widget.LinearLayout(c).apply {
                        orientation = android.widget.LinearLayout.HORIZONTAL
                        addView(page1)
                        addView(page2)
                        addView(page3)
                        addView(page4)
                    }
                    pager.addView(pagesRow); container.addView(pager); container.addView(dotsBar)

                    if (statsPageIdx > 0) {
                        val targetScrollX = pageW * statsPageIdx
                        pager.viewTreeObserver.addOnPreDrawListener(object : android.view.ViewTreeObserver.OnPreDrawListener {
                            override fun onPreDraw(): Boolean {
                                pager.viewTreeObserver.removeOnPreDrawListener(this)
                                pager.scrollTo(targetScrollX, 0)
                                return true
                            }
                        })
                    }
                }
            } catch (_: Exception) {}
        }
    }
}
