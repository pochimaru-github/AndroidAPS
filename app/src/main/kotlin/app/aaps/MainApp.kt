package app.aaps

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import androidx.lifecycle.ProcessLifecycleOwner
import app.aaps.core.data.configuration.Constants
import app.aaps.core.data.model.GlucoseUnit
import app.aaps.core.data.model.RM
import app.aaps.core.data.model.TE
import app.aaps.core.data.ue.Action
import app.aaps.core.data.ue.Sources
import app.aaps.core.data.ue.ValueWithUnit
import app.aaps.core.interfaces.alerts.LocalAlertUtils
import app.aaps.core.interfaces.aps.Loop
import app.aaps.core.interfaces.configuration.Config
import app.aaps.core.interfaces.configuration.ConfigBuilder
import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.plugin.PluginBase
import app.aaps.core.interfaces.profile.ProfileFunction
import app.aaps.core.interfaces.resources.ResourceHelper
import app.aaps.core.interfaces.sharedPreferences.SP
import app.aaps.core.interfaces.ui.UiInteraction
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.core.interfaces.utils.SafeParse
import app.aaps.core.interfaces.utils.fabric.FabricPrivacy
import app.aaps.core.interfaces.versionChecker.VersionCheckerUtils
import app.aaps.core.keys.BooleanKey
import app.aaps.core.keys.IntKey
import app.aaps.core.keys.LongComposedKey
import app.aaps.core.keys.StringKey
import app.aaps.core.keys.UnitDoubleKey
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.core.ui.extensions.runOnUiThread
import app.aaps.core.ui.locale.LocaleHelper
import app.aaps.core.utils.JsonHelper
import app.aaps.database.persistence.CompatDBHelper
import app.aaps.di.AppComponent
import app.aaps.di.DaggerAppComponent
import app.aaps.implementation.lifecycle.ProcessLifecycleListener
import app.aaps.implementation.plugin.PluginStore
import app.aaps.implementation.receivers.NetworkChangeReceiver
import app.aaps.plugins.configuration.keys.ConfigurationBooleanComposedKey
import app.aaps.plugins.constraints.objectives.keys.ObjectivesLongComposedKey
import app.aaps.plugins.main.general.themes.ThemeSwitcherPlugin
import app.aaps.plugins.main.profile.keys.ProfileComposedBooleanKey
import app.aaps.plugins.main.profile.keys.ProfileComposedDoubleKey
import app.aaps.plugins.main.profile.keys.ProfileComposedStringKey
import app.aaps.receivers.BTReceiver
import app.aaps.receivers.ChargingStateReceiver
import app.aaps.receivers.KeepAliveWorker
import app.aaps.receivers.TimeDateOrTZChangeReceiver
import app.aaps.ui.activityMonitor.ActivityMonitor
import app.aaps.ui.widget.MdiHomeWidgetProvider
import app.aaps.ui.widget.Widget
import app.aaps.utils.configureLeakCanary
import com.google.firebase.Firebase
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.remoteconfig.FirebaseRemoteConfigSettings
import com.google.firebase.remoteconfig.remoteConfig
import dagger.android.AndroidInjector
import dagger.android.DaggerApplication
import io.reactivex.rxjava3.disposables.CompositeDisposable
import io.reactivex.rxjava3.exceptions.UndeliverableException
import io.reactivex.rxjava3.kotlin.plusAssign
import io.reactivex.rxjava3.plugins.RxJavaPlugins
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.json.JSONObject
import rxdogtag2.RxDogTag
import java.io.IOException
import javax.inject.Inject
import javax.inject.Provider
import kotlin.reflect.KMutableProperty
import kotlin.reflect.full.declaredMemberProperties

class MainApp : DaggerApplication() {

    private val disposable = CompositeDisposable()

    @Inject lateinit var pluginStore: PluginStore
    @Inject lateinit var aapsLogger: AAPSLogger
    @Inject lateinit var activityMonitor: ActivityMonitor
    @Inject lateinit var versionCheckersUtils: VersionCheckerUtils
    @Inject lateinit var sp: SP
    @Inject lateinit var preferences: Preferences
    @Inject lateinit var config: Config
    @Inject lateinit var configBuilder: ConfigBuilder
    @Inject lateinit var plugins: List<@JvmSuppressWildcards PluginBase>
    @Inject lateinit var compatDBHelper: CompatDBHelper
    @Inject lateinit var persistenceLayer: PersistenceLayer
    @Inject lateinit var dateUtil: DateUtil
    @Inject lateinit var uiInteraction: UiInteraction
    @Inject lateinit var processLifecycleListener: Provider<ProcessLifecycleListener>
    @Inject lateinit var themeSwitcherPlugin: ThemeSwitcherPlugin
    @Inject lateinit var localAlertUtils: LocalAlertUtils
    @Inject lateinit var loop: Loop
    @Inject lateinit var profileFunction: ProfileFunction
    @Inject lateinit var fabricPrivacy: FabricPrivacy
    @Inject lateinit var rxBus: app.aaps.core.interfaces.rx.bus.RxBus
    @Inject lateinit var iobCobCalculator: app.aaps.core.interfaces.iob.IobCobCalculator
    @Inject lateinit var decimalFormatter: app.aaps.core.interfaces.utils.DecimalFormatter
    @Inject lateinit var rh: Provider<ResourceHelper>
    lateinit var appComponent: AppComponent

    private var handler = Handler(HandlerThread(this::class.simpleName + "Handler").also { it.start() }.looper)
    private lateinit var refreshWidget: Runnable
    private val scope = CoroutineScope(Dispatchers.Default + Job())
    @Volatile private var topActivity: android.app.Activity? = null

    private fun installCrashTrap() {
        val existing = Thread.getDefaultUncaughtExceptionHandler()
        if (existing != null && existing.javaClass.name.contains("MainApp")) return
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            try {
                val sw = java.io.StringWriter()
                throwable.printStackTrace(java.io.PrintWriter(sw))
                val traceText = sw.toString().take(4000)
                getSharedPreferences("mdi_crash_trap", MODE_PRIVATE).edit()
                    .putString("last_crash_trace", traceText)
                    .putLong("last_crash_ts", System.currentTimeMillis())
                    .commit()
                // WearPlugin が原因の起動ループを防ぐため全関連キーを自動無効化
                val defaultSp = androidx.preference.PreferenceManager.getDefaultSharedPreferences(this)
                val edit = defaultSp.edit()
                for (k in defaultSp.all.keys) {
                    if (k.contains("Wear", ignoreCase = true)) {
                        edit.putBoolean(k, false)
                    }
                }
                edit.commit()
            } catch (_: Throwable) {
            }
            existing?.uncaughtException(thread, throwable)
        }
    }

    override fun onCreate() {
        installCrashTrap()

        // Dagger による依存注入 (super.onCreate) より前に FirebaseApp を直接ダミーオプションで確定初期化
        if (FirebaseApp.getApps(this).isEmpty()) {
            try {
                val dummyOptions = FirebaseOptions.Builder()
                    .setApplicationId("1:100000000000:android:0000000000000000000000")
                    .setApiKey("AIzaSyDummyApiKeyForAAPSInitialization00")
                    .setProjectId("aaps-dummy-project")
                    .setGcmSenderId("100000000000")
                    .build()
                FirebaseApp.initializeApp(this, dummyOptions)
            } catch (_: Exception) {
                // すでに初期化済み等の例外保護
            }
        }
    
        super.onCreate()

        // Here should be everything injected
        aapsLogger.debug("onCreate")
        ProcessLifecycleOwner.get().lifecycle.addObserver(processLifecycleListener.get())
        // Configure LeakCanary with Firebase reporting
        // Memory leaks will be uploaded to Firebase Crashlytics via FabricPrivacy.logException
        configureLeakCanary(
            isEnabled = !config.disableLeakCanary(),
            fabricPrivacy = fabricPrivacy
        )

        // Do necessary migrations
        doMigrations()

        // Register and initialize plugins
        pluginStore.plugins = plugins
        configBuilder.initialize()

        // Do initializations in another thread
        scope.launch { doInit() }
    }

    private fun doInit() {
        aapsLogger.debug("doInit")
        RxDogTag.install()
        setRxErrorHandler()
        LocaleHelper.update(this@MainApp)

        var gitRemote: String? = config.REMOTE
        var commitHash: String? = BuildConfig.HEAD
        if (gitRemote?.contains("NoGitSystemAvailable") == true) {
            gitRemote = null
            commitHash = null
        }
        disposable += compatDBHelper.dbChangeDisposable()
        registerActivityLifecycleCallbacks(activityMonitor)
        registerActivityLifecycleCallbacks(object : android.app.Application.ActivityLifecycleCallbacks {
            override fun onActivityCreated(a: android.app.Activity, b: android.os.Bundle?) { topActivity = a }
            override fun onActivityStarted(a: android.app.Activity) { topActivity = a }
            override fun onActivityResumed(a: android.app.Activity) { topActivity = a }
            override fun onActivityPaused(a: android.app.Activity) {}
            override fun onActivityStopped(a: android.app.Activity) {}
            override fun onActivitySaveInstanceState(a: android.app.Activity, b: android.os.Bundle) {}
            override fun onActivityDestroyed(a: android.app.Activity) { if (topActivity === a) topActivity = null }
        })
        runOnUiThread {
            themeSwitcherPlugin.setThemeMode()
            val crashPrefs = getSharedPreferences("mdi_crash_trap", MODE_PRIVATE)
            val savedTrace = crashPrefs.getString("last_crash_trace", null)
            if (!savedTrace.isNullOrBlank()) {
                crashPrefs.edit().remove("last_crash_trace").commit()
                handler.postDelayed({
                    runOnUiThread {
                        val act = topActivity
                        if (act != null && !act.isFinishing) {
                            androidx.appcompat.app.AlertDialog.Builder(act)
                                .setTitle("Crash Report (Auto-Recovered)")
                                .setMessage(savedTrace)
                                .setPositiveButton("Copy") { _, _ ->
                                    val cm = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
                                    cm.setPrimaryClip(android.content.ClipData.newPlainText("AAPS Crash", savedTrace))
                                }
                                .setNegativeButton("Close", null)
                                .show()
                        }
                    }
                }, 2000)
            }
        }
        aapsLogger.debug("Version: " + config.VERSION_NAME)
        aapsLogger.debug("BuildVersion: " + config.BUILD_VERSION)
        aapsLogger.debug("Remote: " + config.REMOTE)
        aapsLogger.debug("Phone: " + Build.MANUFACTURER + " " + Build.MODEL)
        registerLocalBroadcastReceiver()
        setupRemoteConfig()

        // trigger here to see the new version on app start after an update
        handler.postDelayed({ versionCheckersUtils.triggerCheckVersion() }, 30000)

        // delayed actions to make rh context updated for translations
        handler.postDelayed(
            {
                // log version
                disposable += persistenceLayer.insertVersionChangeIfChanged(config.VERSION_NAME, BuildConfig.VERSION_CODE, gitRemote, commitHash).subscribe()
                // log app start
                if (preferences.get(BooleanKey.NsClientLogAppStart))
                    disposable += persistenceLayer.insertPumpTherapyEventIfNewByTimestamp(
                        therapyEvent = TE(
                            timestamp = dateUtil.now(),
                            type = TE.Type.NOTE,
                            note = rh.get().gs(app.aaps.core.ui.R.string.androidaps_start) + " - " + Build.MANUFACTURER + " " + Build.MODEL,
                            glucoseUnit = GlucoseUnit.MGDL
                        ),
                        action = Action.START_AAPS,
                        source = Sources.Aaps, note = "", listValues = listOf()
                    ).subscribe()
            }, 10000
        )
        KeepAliveWorker.schedule(this@MainApp)
        localAlertUtils.shortenSnoozeInterval()
        localAlertUtils.preSnoozeAlarms()

        //  schedule widget update
        refreshWidget = Runnable {
            handler.postDelayed(refreshWidget, 60000)
            Widget.updateWidget(this@MainApp, "ScheduleEveryMin")
            updateMdiHomeWidgetSnapshot()
        }
        handler.post(refreshWidget)
        disposable += rxBus.toObservable(app.aaps.core.interfaces.rx.events.EventNewBG::class.java)
            .subscribe({ handler.post { updateMdiHomeWidgetSnapshot() } }, {})
        disposable += rxBus.toObservable(app.aaps.core.interfaces.rx.events.EventTreatmentChange::class.java)
            .subscribe({ handler.post { updateMdiHomeWidgetSnapshot() } }, {})
        installCrashTrap()
        config.appInitialized = true
        aapsLogger.debug("doInit end")
    }

    private fun setRxErrorHandler() {
        RxJavaPlugins.setErrorHandler { t: Throwable ->
            var e = t
            if (e is UndeliverableException) {
                e = e.cause!!
            }
            if (e is IOException) {
                // fine, irrelevant network problem or API that throws on cancellation
                return@setErrorHandler
            }
            if (e is InterruptedException) {
                // fine, some blocking code was interrupted by a dispose call
                return@setErrorHandler
            }
            if (e is NullPointerException || e is IllegalArgumentException) {
                // that's likely a bug in the application
                Thread.currentThread().uncaughtExceptionHandler?.uncaughtException(Thread.currentThread(), e)
                return@setErrorHandler
            }
            if (e is IllegalStateException) {
                // that's a bug in RxJava or in a custom operator
                Thread.currentThread().uncaughtExceptionHandler?.uncaughtException(Thread.currentThread(), e)
                return@setErrorHandler
            }
            aapsLogger.warn(LTag.CORE, "Undeliverable exception received, not sure what to do", e.localizedMessage)
        }
    }

    private fun doMigrations() {
        // set values for different builds
        // 3.3
        if (preferences.get(IntKey.OverviewEatingSoonDuration) == 0) preferences.remove(IntKey.OverviewEatingSoonDuration)
        if (preferences.get(UnitDoubleKey.OverviewEatingSoonTarget) == 0.0) preferences.remove(UnitDoubleKey.OverviewEatingSoonTarget)
        if (preferences.get(IntKey.OverviewActivityDuration) == 0) preferences.remove(IntKey.OverviewActivityDuration)
        if (preferences.get(UnitDoubleKey.OverviewActivityTarget) == 0.0) preferences.remove(UnitDoubleKey.OverviewActivityTarget)
        if (preferences.get(IntKey.OverviewHypoDuration) == 0) preferences.remove(IntKey.OverviewHypoDuration)
        if (preferences.get(UnitDoubleKey.OverviewHypoTarget) == 0.0) preferences.remove(UnitDoubleKey.OverviewHypoTarget)
        if (preferences.get(UnitDoubleKey.OverviewLowMark) == 0.0) preferences.remove(UnitDoubleKey.OverviewLowMark)
        if (preferences.get(UnitDoubleKey.OverviewHighMark) == 0.0) preferences.remove(UnitDoubleKey.OverviewHighMark)
        if (preferences.getIfExists(BooleanKey.GeneralSimpleMode) == null)
            preferences.put(BooleanKey.GeneralSimpleMode, !preferences.get(BooleanKey.GeneralSetupWizardProcessed))
        // Migrate from OpenAPSSMBDynamicISFPlugin
        if (sp.getBoolean("ConfigBuilder_APS_OpenAPSSMBDynamicISFPlugin_Enabled", false)) {
            sp.remove("ConfigBuilder_APS_OpenAPSSMBDynamicISFPlugin_Enabled")
            sp.remove("ConfigBuilder_APS_OpenAPSSMBDynamicISFPlugin_Visible")
            sp.putBoolean("ConfigBuilder_APS_OpenAPSSMB_Enabled", true)
            preferences.put(BooleanKey.ApsUseDynamicSensitivity, true)
        }
        // convert Double to Int
        try {
            val dynIsf = sp.getDouble("DynISFAdjust", 0.0)
            if (dynIsf != 0.0 && dynIsf.toInt() != preferences.get(IntKey.ApsDynIsfAdjustmentFactor))
                preferences.put(IntKey.ApsDynIsfAdjustmentFactor, dynIsf.toInt())
        } catch (_: Exception) { /* ignore */
        }
        // Clear SmsOtpPassword if wrongly replaced
        if (preferences.get(StringKey.SmsOtpPassword).length > 10) preferences.put(StringKey.SmsOtpPassword, "")

        val keys: Map<String, *> = sp.getAll()
        // Migrate ActivityMonitor
        for ((key, value) in keys) {
            if (key.startsWith("Monitor") && key.endsWith("total")) {
                val activity = key.split("_")[1]
                if (value is String)
                    preferences.put(LongComposedKey.ActivityMonitorTotal, activity, value = SafeParse.stringToLong(value))
                else
                    preferences.put(LongComposedKey.ActivityMonitorTotal, activity, value = value as Long)
                sp.remove(key)
            }
            if (key.startsWith("Monitor") && key.endsWith("resumed")) {
                val activity = key.split("_")[1]
                if (value is String)
                    preferences.put(LongComposedKey.ActivityMonitorResumed, activity, value = SafeParse.stringToLong(value))
                else
                    preferences.put(LongComposedKey.ActivityMonitorResumed, activity, value = value as Long)
                sp.remove(key)
            }
            if (key.startsWith("Monitor") && key.endsWith("start")) {
                val activity = key.split("_")[1]
                if (value is String)
                    preferences.put(LongComposedKey.ActivityMonitorStart, activity, value = SafeParse.stringToLong(value))
                else
                    preferences.put(LongComposedKey.ActivityMonitorStart, activity, value = value as Long)
                sp.remove(key)
            }
        }
        // Migrate Objectives
        for ((key, value) in keys) {
            if (key.startsWith("Objectives_") && key.endsWith("_started")) {
                val objective = key.split("_")[1]
                if (value is String)
                    preferences.put(ObjectivesLongComposedKey.Started, objective, value = SafeParse.stringToLong(value))
                else
                    preferences.put(ObjectivesLongComposedKey.Started, objective, value = value as Long)
                sp.remove(key)
            }
            if (key.startsWith("Objectives_") && key.endsWith("_accomplished")) {
                val objective = key.split("_")[1]
                if (value is String)
                    preferences.put(ObjectivesLongComposedKey.Accomplished, objective, value = SafeParse.stringToLong(value))
                else
                    preferences.put(ObjectivesLongComposedKey.Accomplished, objective, value = value as Long)
                sp.remove(key)
            }
        }
        // Migrate ConfigBuilder
        for ((key, value) in keys) {
            if (key.startsWith("ConfigBuilder_") && key.endsWith("_Enabled")) {
                val plugin = key.split("_")[1] + "_" + key.split("_")[2]
                preferences.put(ConfigurationBooleanComposedKey.ConfigBuilderEnabled, plugin, value = value as Boolean)
                sp.remove(key)
            }
            if (key.startsWith("ConfigBuilder_") && key.endsWith("_Visible")) {
                val plugin = key.split("_")[1] + "_" + key.split("_")[2]
                preferences.put(ConfigurationBooleanComposedKey.ConfigBuilderVisible, plugin, value = value as Boolean)
                sp.remove(key)
            }
        }
        // Migrate Profile
        for ((key, value) in keys) {
            if (key.startsWith(Constants.LOCAL_PROFILE + "_") && key.endsWith("_mgdl")) {
                val number = key.split("_")[1]
                preferences.put(ProfileComposedBooleanKey.LocalProfileNumberedMgdl, SafeParse.stringToInt(number), value = value as Boolean)
                sp.remove(key)
            }
            if (key.startsWith(Constants.LOCAL_PROFILE + "_") && key.endsWith("_isf")) {
                val number = key.split("_")[1]
                preferences.put(ProfileComposedStringKey.LocalProfileNumberedIsf, SafeParse.stringToInt(number), value = value as String)
                sp.remove(key)
            }
            if (key.startsWith(Constants.LOCAL_PROFILE + "_") && key.endsWith("_ic")) {
                val number = key.split("_")[1]
                preferences.put(ProfileComposedStringKey.LocalProfileNumberedIc, SafeParse.stringToInt(number), value = value as String)
                sp.remove(key)
            }
            if (key.startsWith(Constants.LOCAL_PROFILE + "_") && key.endsWith("_ic")) {
                val number = key.split("_")[1]
                preferences.put(ProfileComposedStringKey.LocalProfileNumberedIc, SafeParse.stringToInt(number), value = value as String)
                sp.remove(key)
            }
            if (key.startsWith(Constants.LOCAL_PROFILE + "_") && key.endsWith("_basal")) {
                val number = key.split("_")[1]
                preferences.put(ProfileComposedStringKey.LocalProfileNumberedBasal, SafeParse.stringToInt(number), value = value as String)
                sp.remove(key)
            }
            if (key.startsWith(Constants.LOCAL_PROFILE + "_") && key.endsWith("_targetlow")) {
                val number = key.split("_")[1]
                preferences.put(ProfileComposedStringKey.LocalProfileNumberedTargetLow, SafeParse.stringToInt(number), value = value as String)
                sp.remove(key)
            }
            if (key.startsWith(Constants.LOCAL_PROFILE + "_") && key.endsWith("_targethigh")) {
                val number = key.split("_")[1]
                preferences.put(ProfileComposedStringKey.LocalProfileNumberedTargetHigh, SafeParse.stringToInt(number), value = value as String)
                sp.remove(key)
            }
            if (key.startsWith(Constants.LOCAL_PROFILE + "_") && key.endsWith("_name")) {
                val number = key.split("_")[1]
                preferences.put(ProfileComposedStringKey.LocalProfileNumberedName, SafeParse.stringToInt(number), value = value as String)
                sp.remove(key)
            }
            if (key.startsWith(Constants.LOCAL_PROFILE + "_") && key.endsWith("_dia")) {
                val number = key.split("_")[1]
                if (value is String)
                    preferences.put(ProfileComposedDoubleKey.LocalProfileNumberedDia, SafeParse.stringToInt(number), value = SafeParse.stringToDouble(value))
                else if (value is Float)
                    preferences.put(ProfileComposedDoubleKey.LocalProfileNumberedDia, SafeParse.stringToInt(number), value = value.toDouble())
                else
                    preferences.put(ProfileComposedDoubleKey.LocalProfileNumberedDia, SafeParse.stringToInt(number), value = value as Double)
                sp.remove(key)
            }
        }

        // Migrate Tidepool from username/password to OAuth2
        if (sp.contains("tidepool_username") || sp.contains("tidepool_password")) {
            sp.remove("tidepool_username")
            sp.remove("tidepool_password")
            sp.remove("tidepool_test_login")
            // Clear OAuth2 state to force re-authentication
            sp.remove("tidepool_auth_state")
            sp.remove("tidepool_service_configuration")
            sp.remove("tidepool_subscription_id")
        }

        // Migrate loop mode
        if (config.APS && sp.contains("aps_mode")) {
            val mode = when (sp.getString("aps_mode", "CLOSED")) {
                "OPEN"   -> RM.Mode.OPEN_LOOP
                "CLOSED" -> RM.Mode.CLOSED_LOOP
                "LGS"    -> RM.Mode.CLOSED_LOOP_LGS
                else     -> RM.Mode.CLOSED_LOOP
            }
            @SuppressLint("CheckResult")
            val unused = persistenceLayer.insertOrUpdateRunningMode(
                runningMode = RM(
                    timestamp = dateUtil.now(),
                    mode = mode,
                    autoForced = false,
                    duration = 0
                ),
                action = Action.CLOSED_LOOP_MODE,
                source = Sources.Aaps,
                listValues = listOf(ValueWithUnit.SimpleString("Migration"))
            ).blockingGet()
            sp.remove("aps_mode")
        }
    }

    override fun applicationInjector(): AndroidInjector<out DaggerApplication> {
        appComponent = DaggerAppComponent
            .builder()
            .application(this)
            .build()
        return appComponent
    }

    private val timeDateReceiver = TimeDateOrTZChangeReceiver()
    private val networkReceiver = NetworkChangeReceiver()
    private val chargingReceiver = ChargingStateReceiver()
    private val btReceiver = BTReceiver()

    private fun registerLocalBroadcastReceiver() {
        var filter = IntentFilter()
        filter.addAction(Intent.ACTION_TIME_CHANGED)
        filter.addAction(Intent.ACTION_TIMEZONE_CHANGED)
        registerReceiver(timeDateReceiver, filter)
        filter = IntentFilter()
        @Suppress("DEPRECATION")
        filter.addAction(ConnectivityManager.CONNECTIVITY_ACTION)
        filter.addAction(WifiManager.NETWORK_STATE_CHANGED_ACTION)
        filter.addAction(WifiManager.WIFI_STATE_CHANGED_ACTION)
        registerReceiver(networkReceiver, filter)
        filter = IntentFilter()
        filter.addAction(Intent.ACTION_POWER_CONNECTED)
        filter.addAction(Intent.ACTION_POWER_DISCONNECTED)
        filter.addAction(Intent.ACTION_BATTERY_CHANGED)
        registerReceiver(chargingReceiver, filter)
        filter = IntentFilter()
        filter.addAction(BluetoothDevice.ACTION_ACL_CONNECTED)
        filter.addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
        registerReceiver(btReceiver, filter)
    }

    private fun unregisterReceivers() {
        super.onTerminate()
        unregisterReceiver(timeDateReceiver)
        unregisterReceiver(networkReceiver)
        unregisterReceiver(chargingReceiver)
        unregisterReceiver(btReceiver)
    }

    private fun setupRemoteConfig() {
        try {
            if (FirebaseApp.getApps(this).isNotEmpty()) {
                Firebase.remoteConfig.also { firebaseRemoteConfig ->

                    firebaseRemoteConfig.setConfigSettingsAsync(
                        FirebaseRemoteConfigSettings
                            .Builder()
                            .setMinimumFetchIntervalInSeconds(3600)
                            .build()
                    )
                    firebaseRemoteConfig
                        .fetchAndActivate()
                        .addOnCompleteListener { task ->
                            if (task.isSuccessful) {
                                aapsLogger.debug("RemoteConfig received successfully")
                                @Suppress("UNCHECKED_CAST")
                                (versionCheckersUtils::class.declaredMemberProperties.find { it.name == "definition" } as KMutableProperty<Any>?)
                                    ?.let {
                                        val merged = JsonHelper.merge(it.getter.call(versionCheckersUtils) as JSONObject, JSONObject(firebaseRemoteConfig.getString("defs")))
                                        it.setter.call(versionCheckersUtils, merged)
                                    }
                            } else aapsLogger.error("RemoteConfig fetch failed")
                        }
                }
            }
        } catch (e: Exception) {
            aapsLogger.error("setupRemoteConfig error bypassed", e)
        }
    }

    private fun updateMdiHomeWidgetSnapshot() {
        try {
            val now = System.currentTimeMillis()
            val units = profileFunction.getUnits()
            val isMgdl = (units == GlucoseUnit.MGDL)
            val mgdlToMmoll = 0.0555
            val mmollToMgdl = 18.0182

            val graphPrefs = getSharedPreferences("mdi_graph_prefs", MODE_PRIVATE)
            val highMgdl = graphPrefs.getFloat("tir_high_mgdl", 180f).toDouble().coerceIn(100.0, 350.0)
            val lowMgdl = graphPrefs.getFloat("tir_low_mgdl", 70f).toDouble().coerceIn(40.0, 140.0)
            val highDisp = if (isMgdl) highMgdl else highMgdl * mgdlToMmoll
            val lowDisp = if (isMgdl) lowMgdl else lowMgdl * mgdlToMmoll

            val from6h = now - 6 * 3600_000L
            val bgList = persistenceLayer.getBgReadingsDataFromTimeToTime(from6h, now, false)
                .filter { it.value > 0.0 }
                .sortedBy { it.timestamp }

            val ptsArr = org.json.JSONArray()
            var latestSgv = "---"
            var latestArrow = "→"
            var latestDelta = "--"
            var latestColor = android.graphics.Color.WHITE
            var latestTs = 0L

            for (i in bgList.indices) {
                val r = bgList[i]
                val prev = if (i > 0) bgList[i - 1] else null
                val mgdl = if (isMgdl) r.value else r.value * mmollToMgdl
                val col = when {
                    mgdl > highMgdl -> android.graphics.Color.parseColor("#FF9800")
                    mgdl < lowMgdl  -> android.graphics.Color.parseColor("#F44336")
                    else            -> android.graphics.Color.WHITE
                }
                ptsArr.put(JSONObject().apply {
                    put("t", r.timestamp)
                    put("v", r.value)
                    put("c", col)
                })
                if (i == bgList.lastIndex) {
                    latestTs = r.timestamp
                    latestColor = col
                    latestSgv = if (isMgdl) String.format(java.util.Locale.US, "%.0f", r.value) else String.format(java.util.Locale.US, "%.1f", r.value)
                    latestArrow = when (r.trendArrow.name) {
                        "TRIPLE_UP", "DOUBLE_UP" -> "⇈"
                        "SINGLE_UP"              -> "↑"
                        "FORTY_FIVE_UP"          -> "↗"
                        "FORTY_FIVE_DOWN"        -> "↘"
                        "SINGLE_DOWN"            -> "↓"
                        "DOUBLE_DOWN", "TRIPLE_DOWN" -> "⇊"
                        else                     -> "→"
                    }
                    latestDelta = if (prev != null) {
                        val pMg = if (isMgdl) prev.value else prev.value * mmollToMgdl
                        val dDisp = if (isMgdl) (mgdl - pMg) else (mgdl - pMg) * mgdlToMmoll
                        val sign = if (dDisp >= 0.0) "+" else ""
                        if (isMgdl) String.format(java.util.Locale.US, "%s%.0f", sign, dDisp) else String.format(java.util.Locale.US, "%s%.1f", sign, dDisp)
                    } else "--"
                }
            }

            val from48h = now - 48 * 3600_000L
            val rawBoluses: Any? = persistenceLayer.getBolusesFromTimeToTime(from48h, now, true)
            val boluses: List<app.aaps.core.data.model.BS> = when (rawBoluses) {
                is List<*> -> rawBoluses.filterIsInstance<app.aaps.core.data.model.BS>()
                is io.reactivex.rxjava3.core.Single<*> -> (rawBoluses.blockingGet() as? List<*>)?.filterIsInstance<app.aaps.core.data.model.BS>() ?: emptyList()
                else -> emptyList()
            }
            val carbs = persistenceLayer.getCarbsFromTimeToTimeExpanded(from48h, now, true)

            fun calcInsulinIob(dose: Double, elapsedMin: Double, diaMin: Double, peakMin: Double): Double {
                if (elapsedMin < 0.0 || elapsedMin >= diaMin || dose <= 0.0) return 0.0
                val tau = peakMin * (1.0 - peakMin / diaMin) / (1.0 - 2.0 * peakMin / diaMin)
                val a = 2.0 * tau / diaMin
                val s = 1.0 / (1.0 - a + (1.0 + a) * kotlin.math.exp(-diaMin / tau))
                val iobFrac = 1.0 - s * (1.0 - a) * ((elapsedMin * elapsedMin / (tau * diaMin * (1.0 - a)) - elapsedMin / tau - 1.0) * kotlin.math.exp(-elapsedMin / tau) + 1.0)
                return dose * kotlin.math.max(0.0, kotlin.math.min(1.0, iobFrac))
            }

            var bolusIob = 0.0
            var basalIob = 0.0
            val trArr = org.json.JSONArray()
            for (b in boluses) {
                if (!b.isValid || b.amount <= 0.0) continue
                val elapsedMin = (now - b.timestamp) / 60_000.0
                val notes = b.notes ?: ""
                val isBasal = notes.contains("Lantus", ignoreCase = true) || notes.contains("Tresiba", ignoreCase = true)
                when {
                    notes.contains("Lantus", ignoreCase = true) -> basalIob += b.amount * kotlin.math.max(0.0, 1.0 - elapsedMin / (24.0 * 60.0))
                    notes.contains("Tresiba", ignoreCase = true) -> basalIob += b.amount * kotlin.math.max(0.0, 1.0 - elapsedMin / (42.0 * 60.0))
                    notes.contains("Regular", ignoreCase = true) || notes.contains("Humulin", ignoreCase = true) -> bolusIob += calcInsulinIob(b.amount, elapsedMin, 360.0, 120.0)
                    notes.contains("Rapid", ignoreCase = true) && !notes.contains("Ultra", ignoreCase = true) -> bolusIob += calcInsulinIob(b.amount, elapsedMin, 240.0, 75.0)
                    else -> bolusIob += calcInsulinIob(b.amount, elapsedMin, 210.0, 55.0)
                }
                if (!isBasal && b.timestamp >= from6h) {
                    trArr.put(JSONObject().apply {
                        put("t", b.timestamp)
                        put("b", b.amount)
                        put("c", 0.0)
                    })
                }
            }
            for (cItem in carbs) {
                if (!cItem.isValid || cItem.timestamp < from6h || cItem.amount <= 0.0) continue
                trArr.put(JSONObject().apply {
                    put("t", cItem.timestamp)
                    put("b", 0.0)
                    put("c", cItem.amount)
                })
            }

            val totalIob = bolusIob + basalIob
            val cobVal = iobCobCalculator.getCobInfo("MainAppWidget").displayCob ?: 0.0

            getSharedPreferences("mdi_home_widget_prefs", MODE_PRIVATE)
                .edit()
                .putLong("updated_at", now)
                .putString("sgv", latestSgv)
                .putString("arrow", latestArrow)
                .putString("delta", latestDelta)
                .putInt("color", latestColor)
                .putLong("bg_ts", latestTs)
                .putString("iob_sum", "${decimalFormatter.to2Decimal(totalIob)}U")
                .putString("iob_detail", "(B:${decimalFormatter.to1Decimal(bolusIob)} / Ba:${decimalFormatter.to1Decimal(basalIob)})")
                .putString("cob", "${decimalFormatter.to0Decimal(cobVal)}g")
                .putFloat("high", highDisp.toFloat())
                .putFloat("low", lowDisp.toFloat())
                .putString("points_json", ptsArr.toString())
                .putString("treats_json", trArr.toString())
                .apply()

            MdiHomeWidgetProvider.requestUpdate(this)
        } catch (e: Exception) {
            aapsLogger.warn(LTag.CORE, "updateMdiHomeWidgetSnapshot failed: ${e.message}")
        }
    }

    override fun onTerminate() {
        aapsLogger.debug(LTag.CORE, "onTerminate")
        handler.removeCallbacksAndMessages(null)
        handler.looper.quitSafely()
        unregisterReceivers()
        unregisterActivityLifecycleCallbacks(activityMonitor)
        uiInteraction.stopAlarm("onTerminate")
        super.onTerminate()
    }
}
