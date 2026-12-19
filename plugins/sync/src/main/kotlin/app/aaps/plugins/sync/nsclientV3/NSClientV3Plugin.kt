package app.aaps.plugins.sync.nsclientV3

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.SystemClock
import androidx.annotation.VisibleForTesting
import androidx.preference.PreferenceCategory
import androidx.preference.PreferenceManager
import androidx.preference.PreferenceScreen
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequest
import androidx.work.WorkInfo
import androidx.work.WorkManager
import app.aaps.core.data.configuration.Constants
import app.aaps.core.data.model.HasIDs
import app.aaps.core.data.plugin.PluginType
import app.aaps.core.data.time.T
import app.aaps.core.interfaces.configuration.Config
import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.L
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.nsclient.NSAlarm
import app.aaps.core.interfaces.nsclient.StoreDataForDb
import app.aaps.core.interfaces.plugin.PluginBaseWithPreferences
import app.aaps.core.interfaces.plugin.PluginDescription
import app.aaps.core.interfaces.profile.Profile
import app.aaps.core.interfaces.resources.ResourceHelper
import app.aaps.core.interfaces.rx.AapsSchedulers
import app.aaps.core.interfaces.rx.bus.RxBus
import app.aaps.core.interfaces.rx.events.EventAppExit
import app.aaps.core.interfaces.rx.events.EventDeviceStatusChange
import app.aaps.core.interfaces.rx.events.EventNSClientNewLog
import app.aaps.core.interfaces.rx.events.EventNewHistoryData
import app.aaps.core.interfaces.rx.events.EventPreferenceChange
import app.aaps.core.interfaces.rx.events.EventProfileStoreChanged
import app.aaps.core.interfaces.rx.events.EventProfileSwitchChanged
import app.aaps.core.interfaces.rx.events.EventRunningModeChange
import app.aaps.core.interfaces.rx.events.EventSWSyncStatus
import app.aaps.core.interfaces.rx.events.EventTempTargetChange
import app.aaps.core.interfaces.rx.events.EventTherapyEventChange
import app.aaps.core.interfaces.source.NSClientSource
import app.aaps.core.interfaces.sync.DataSyncSelector
import app.aaps.core.interfaces.sync.NsClient
import app.aaps.core.interfaces.sync.Sync
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.core.interfaces.utils.DecimalFormatter
import app.aaps.core.interfaces.utils.fabric.FabricPrivacy
import app.aaps.core.keys.BooleanKey
import app.aaps.core.keys.BooleanNonKey
import app.aaps.core.keys.IntKey
import app.aaps.core.keys.LongNonKey
import app.aaps.core.keys.StringKey
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.core.nssdk.NSAndroidClientImpl
import app.aaps.core.nssdk.interfaces.NSAndroidClient
import app.aaps.core.nssdk.remotemodel.LastModified
import app.aaps.core.validators.DefaultEditTextValidator
import app.aaps.core.validators.EditTextValidator
import app.aaps.core.validators.preferences.AdaptiveIntPreference
import app.aaps.core.validators.preferences.AdaptiveStringPreference
import app.aaps.core.validators.preferences.AdaptiveSwitchPreference
import app.aaps.plugins.sync.R
import app.aaps.plugins.sync.nsShared.NSClientFragment
import app.aaps.plugins.sync.nsShared.events.EventConnectivityOptionChanged
import app.aaps.plugins.sync.nsShared.events.EventNSClientUpdateGuiData
import app.aaps.plugins.sync.nsShared.events.EventNSClientUpdateGuiStatus
import app.aaps.plugins.sync.nsclient.ReceiverDelegate
import app.aaps.plugins.sync.nsclientV3.extensions.toNSBolus
import app.aaps.plugins.sync.nsclientV3.extensions.toNSBolusWizard
import app.aaps.plugins.sync.nsclientV3.extensions.toNSCarbs
import app.aaps.plugins.sync.nsclientV3.extensions.toNSDeviceStatus
import app.aaps.plugins.sync.nsclientV3.extensions.toNSEffectiveProfileSwitch
import app.aaps.plugins.sync.nsclientV3.extensions.toNSExtendedBolus
import app.aaps.plugins.sync.nsclientV3.extensions.toNSFood
import app.aaps.plugins.sync.nsclientV3.extensions.toNSOfflineEvent
import app.aaps.plugins.sync.nsclientV3.extensions.toNSProfileSwitch
import app.aaps.plugins.sync.nsclientV3.extensions.toNSSvgV3
import app.aaps.plugins.sync.nsclientV3.extensions.toNSTemporaryBasal
import app.aaps.plugins.sync.nsclientV3.extensions.toNSTemporaryTarget
import app.aaps.plugins.sync.nsclientV3.extensions.toNSTherapyEvent
import app.aaps.plugins.sync.nsclientV3.keys.NsclientBooleanKey
import app.aaps.plugins.sync.nsclientV3.keys.NsclientLongKey
import app.aaps.plugins.sync.nsclientV3.keys.NsclientStringKey
import app.aaps.plugins.sync.nsclientV3.services.NSClientV3Service
import app.aaps.plugins.sync.nsclientV3.workers.DataSyncWorker
import app.aaps.plugins.sync.nsclientV3.workers.LoadBgWorker
import app.aaps.plugins.sync.nsclientV3.workers.LoadDeviceStatusWorker
import app.aaps.plugins.sync.nsclientV3.workers.LoadFoodsWorker
import app.aaps.plugins.sync.nsclientV3.workers.LoadLastModificationWorker
import app.aaps.plugins.sync.nsclientV3.workers.LoadProfileStoreWorker
import app.aaps.plugins.sync.nsclientV3.workers.LoadStatusWorker
import app.aaps.plugins.sync.nsclientV3.workers.LoadTreatmentsWorker
import com.google.gson.Gson
import com.google.gson.GsonBuilder
import io.reactivex.rxjava3.disposables.CompositeDisposable
import io.reactivex.rxjava3.kotlin.plusAssign
import kotlinx.serialization.json.Json
import java.security.InvalidParameterException
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class NSClientV3Plugin @Inject constructor(
    aapsLogger: AAPSLogger,
    rh: ResourceHelper,
    preferences: Preferences,
    private val aapsSchedulers: AapsSchedulers,
    private val rxBus: RxBus,
    private val context: Context,
    private val fabricPrivacy: FabricPrivacy,
    private val receiverDelegate: ReceiverDelegate,
    private val config: Config,
    private val dateUtil: DateUtil,
    private val dataSyncSelectorV3: DataSyncSelectorV3,
    private val persistenceLayer: PersistenceLayer,
    private val nsClientSource: NSClientSource,
    private val storeDataForDb: StoreDataForDb,
    private val decimalFormatter: DecimalFormatter,
    private val l: L
) : NsClient, Sync, PluginBaseWithPreferences(
    PluginDescription()
        .mainType(PluginType.SYNC)
        .fragmentClass(NSClientFragment::class.java.name)
        .pluginIcon(app.aaps.core.ui.R.drawable.ic_nightscout_syncs)
        .pluginName(R.string.ns_client_v3_title)
        .shortName(R.string.ns_client_v3_short_name)
        .preferencesId(PluginDescription.PREFERENCE_SCREEN)
        .description(R.string.description_ns_client_v3),
    ownPreferences = listOf(NsclientBooleanKey::class.java, NsclientStringKey::class.java, NsclientLongKey::class.java),
    aapsLogger, rh, preferences
) {

    @Suppress("PrivatePropertyName")
    private val JOB_NAME: String = this::class.java.simpleName

    companion object {

        const val RECORDS_TO_LOAD = 500
    }

    private val disposable = CompositeDisposable()
    private lateinit var runLoop: Runnable
    private var handler: Handler? = null
    override val listLog: MutableList<EventNSClientNewLog> = ArrayList()
    override val dataSyncSelector: DataSyncSelector get() = dataSyncSelectorV3
    override val status
        get() =
            when {
                preferences.get(NsclientBooleanKey.NsPaused)                                          -> rh.gs(app.aaps.core.ui.R.string.paused)
                isAllowed.not()                                                                       -> blockingReason
                preferences.get(BooleanKey.NsClient3UseWs) && nsClientV3Service?.wsConnected == true  -> "WS: " + rh.gs(app.aaps.core.interfaces.R.string.connected)
                preferences.get(BooleanKey.NsClient3UseWs) && nsClientV3Service?.wsConnected == false -> "WS: " + rh.gs(R.string.not_connected)
                lastOperationError != null                                                            -> rh.gs(app.aaps.core.ui.R.string.error)
                nsAndroidClient?.lastStatus == null                                                   -> rh.gs(R.string.not_connected)
                workIsRunning()                                                                       -> rh.gs(R.string.working)
                nsAndroidClient?.lastStatus?.apiPermissions?.isFull() == true                         -> rh.gs(app.aaps.core.interfaces.R.string.authorized)
                nsAndroidClient?.lastStatus?.apiPermissions?.isRead() == true                         -> rh.gs(R.string.read_only)
                else                                                                                  -> rh.gs(app.aaps.core.ui.R.string.unknown)
            }
    var lastOperationError: String? = null

    internal var nsAndroidClient: NSAndroidClient? = null
    internal var nsClientV3Service: NSClientV3Service? = null

    internal val isAllowed get() = receiverDelegate.allowed
    internal val blockingReason get() = receiverDelegate.blockingReason

    val maxAge = T.days(100).msecs()
    internal var newestDataOnServer: LastModified? = null // timestamp of last modification for every collection provided by server
    internal var lastLoadedSrvModified = LastModified(LastModified.Collections()) // max srvLastModified timestamp of last fetched data for every collection
    internal var firstLoadContinueTimestamp = LastModified(LastModified.Collections()) // timestamp of last fetched data for every collection during initial load
    internal var initialLoadFinished = false

    private val fullSyncSemaphore = Object()

    /**
     * Set to true if full sync is requested from fragment.
     * In this case we must enable accepting all data from NS even when disabled in preferences
     */
    @VisibleForTesting var fullSyncRequested: Boolean = false

    /**
     * Full sync is performed right now
     */
    var doingFullSync = false
        @VisibleForTesting set

    private val serviceConnection: ServiceConnection = object : ServiceConnection {
        override fun onServiceDisconnected(name: ComponentName) {
            aapsLogger.debug(LTag.NSCLIENT, "Service is disconnected")
            nsClientV3Service = null
        }

        override fun onServiceConnected(name: ComponentName, service: IBinder) {
            aapsLogger.debug(LTag.NSCLIENT, "Service is connected")
            val localBinder = service as NSClientV3Service.LocalBinder
            nsClientV3Service = localBinder.serviceInstance
        }
    }

    override fun onStart() {
        super.onStart()
        handler = Handler(HandlerThread(this::class.simpleName + "Handler").also { it.start() }.looper)

        // 型引数 <LastModified> を明示します
        lastLoadedSrvModified = Json.decodeFromString<LastModified>(preferences.get(NsclientStringKey.V3LastModified))
        setClient()

        receiverDelegate.grabReceiversState()
        disposable += rxBus
            .toObservable(EventAppExit::class.java)
            .observeOn(aapsSchedulers.io)
            .subscribe({
                           stopService()
                           WorkManager.getInstance(context).cancelUniqueWork(JOB_NAME)
                       }, fabricPrivacy::logException)
        disposable += rxBus
            .toObservable(EventConnectivityOptionChanged::class.java)
            .observeOn(aapsSchedulers.io)
            .subscribe({ ev ->
                           rxBus.send(EventNSClientNewLog("● CONNECTIVITY", ev.blockingReason))
                           if (ev.connected && isAllowed) {
                               val service = nsClientV3Service
                               if (service == null || service.storageSocket == null)
                                   setClient() // (re)create client and WS; WS_CONNECT callback will trigger executeLoop
                               executeLoop("CONNECTIVITY", forceNew = false)
                               // Trigger upload of data that accumulated while offline.
                               // executeLoop may skip when WS is enabled and initial load is done,
                               // but pending outbound data still needs to be pushed.
                               executeUpload("CONNECTIVITY", forceNew = false)
                           } else if (ev.connected && !isAllowed) {
                               nsClientV3Service?.let { service ->
                                   if (service.storageSocket != null) stopService()
                               }
                           }
                           rxBus.send(EventNSClientUpdateGuiStatus())
                       }, fabricPrivacy::logException)
        disposable += rxBus
            .toObservable(EventPreferenceChange::class.java)
            .observeOn(aapsSchedulers.io)
            .subscribe({ ev ->
                           if (ev.isChanged(StringKey.NsClientAccessToken.key) ||
                               ev.isChanged(StringKey.NsClientUrl.key) ||
                               ev.isChanged(BooleanKey.NsClient3UseWs.key) ||
                               ev.isChanged(NsclientBooleanKey.NsPaused.key) ||
                               ev.isChanged(BooleanKey.NsClientNotificationsFromAlarms.key) ||
                               ev.isChanged(BooleanKey.NsClientNotificationsFromAnnouncements.key)
                           ) {
                               stopService()
                               nsAndroidClient = null
                               setClient()
                           }
                           if (ev.isChanged(LongNonKey.LocalProfileLastChange.key))
                               executeUpload("PROFILE_CHANGE", forceNew = true)

                       }, fabricPrivacy::logException)
        disposable += rxBus
            .toObservable(EventNSClientNewLog::class.java)
            .observeOn(aapsSchedulers.io)
            .subscribe({ event ->
                           addToLog(event)
                           aapsLogger.debug(LTag.NSCLIENT, event.action + " " + event.logText)
                       }, fabricPrivacy::logException)
        disposable += rxBus
            .toObservable(EventNewHistoryData::class.java)
            .observeOn(aapsSchedulers.io)
            .subscribe({ executeUpload("NEW_DATA", forceNew = false) }, fabricPrivacy::logException)
        disposable += rxBus
            .toObservable(EventTempTargetChange::class.java)
            .observeOn(aapsSchedulers.io)
            .subscribe({ executeUpload("EventTempTargetChange", forceNew = false) }, fabricPrivacy::logException)
        disposable += rxBus
            .toObservable(EventProfileSwitchChanged::class.java)
            .observeOn(aapsSchedulers.io)
            .subscribe({ executeUpload("EventProfileSwitchChanged", forceNew = false) }, fabricPrivacy::logException)
        disposable += rxBus
            .toObservable(EventDeviceStatusChange::class.java)
            .observeOn(aapsSchedulers.io)
            .subscribe({ executeUpload("EventDeviceStatusChange", forceNew = false) }, fabricPrivacy::logException)
        disposable += rxBus
            .toObservable(EventTherapyEventChange::class.java)
            .observeOn(aapsSchedulers.io)
            .subscribe({ executeUpload("EventTherapyEventChange", forceNew = false) }, fabricPrivacy::logException)
        disposable += rxBus
            .toObservable(EventRunningModeChange::class.java)
            .observeOn(aapsSchedulers.io)
            .subscribe({ executeUpload("EventRunningModeChange", forceNew = false) }, fabricPrivacy::logException)
        disposable += rxBus
            .toObservable(EventProfileStoreChanged::class.java)
            .observeOn(aapsSchedulers.io)
            .subscribe({ executeUpload("EventProfileStoreChanged", forceNew = false) }, fabricPrivacy::logException)

        runLoop = Runnable {
            var refreshInterval = T.mins(5).msecs()
            if (nsClientSource.isEnabled())
                persistenceLayer.getLastGlucoseValue()?.let {
                    // if last value is older than 5 min or there is no bg
                    if (it.timestamp < dateUtil.now() - T.mins(5).plus(T.secs(20)).msecs()) {
                        refreshInterval = T.mins(1).msecs()
                    }
                }
            if (!preferences.get(BooleanKey.NsClient3UseWs))
                executeLoop("MAIN_LOOP", forceNew = true)
            else
                rxBus.send(EventNSClientNewLog("● TICK", ""))
            handler?.postDelayed(runLoop, refreshInterval)
        }
        handler?.postDelayed(runLoop, T.mins(2).msecs())
    }

    fun scheduleIrregularExecution(refreshToken: Boolean = false) {
        if (refreshToken) {
            handler?.post { executeLoop("REFRESH TOKEN", forceNew = true) }
            return
        }
        if (config.AAPSCLIENT || nsClientSource.isEnabled()) {
            var origin = "5_MIN_AFTER_BG"
            var forceNew = true
            var toTime = lastLoadedSrvModified.collections.entries + T.mins(5).plus(T.secs(10)).msecs()
            if (toTime < dateUtil.now()) {
                toTime = dateUtil.now() + T.mins(1).plus(T.secs(0)).msecs()
                origin = "1_MIN_OLD_DATA"
                forceNew = false
            }
            handler?.postDelayed({ executeLoop(origin, forceNew = forceNew) }, toTime - dateUtil.now())
            rxBus.send(EventNSClientNewLog("● NEXT", dateUtil.dateAndTimeAndSecondsString(toTime)))
        }
    }

    override fun onStop() {
        handler?.removeCallbacksAndMessages(null)
        handler?.looper?.quit()
        handler = null
        disposable.clear()
        stopService()
        super.onStop()
    }

    override val hasWritePermission: Boolean get() = nsAndroidClient?.lastStatus?.apiPermissions?.isFull() == true
    override val connected: Boolean get() = nsAndroidClient?.lastStatus != null
    private fun addToLog(ev: EventNSClientNewLog) {
        synchronized(listLog) {
            listLog.add(0, ev)
            // remove the first line if log is too large
            if (listLog.size >= Constants.MAX_LOG_LINES) {
                listLog.removeAt(listLog.size - 1)
            }
            rxBus.send(EventNSClientUpdateGuiData())
        }
    }

    private fun setClient() {
        if (nsAndroidClient == null)
            nsAndroidClient = NSAndroidClientImpl(
                baseUrl = preferences.get(StringKey.NsClientUrl).lowercase().replace("https://", "").replace(Regex("/$"), ""),
                accessToken = preferences.get(StringKey.NsClientAccessToken),
                context = context,
                logging = l.findByName(LTag.NSCLIENT.tag).enabled && (config.isEngineeringMode() || config.isDev()),
                logger = { msg -> aapsLogger.debug(LTag.HTTP, msg) }
            )
        SystemClock.sleep(2000)
        if (preferences.get(BooleanKey.NsClient3UseWs)) {
            if (nsClientV3Service == null) startService()
            else nsClientV3Service?.initializeWebSockets("setClient")
        }
        rxBus.send(EventSWSyncStatus(status))
    }

    private fun startService() {
        if (preferences.get(BooleanKey.NsClient3UseWs)) {
            context.bindService(Intent(context, NSClientV3Service::class.java), serviceConnection, Context.BIND_AUTO_CREATE)
        }
    }

    private fun stopService() {
        try {
            if (nsClientV3Service != null) context.unbindService(serviceConnection)
        } catch (_: Exception) {
        }
        nsClientV3Service = null
    }

    override fun resend(reason: String) {
        // If WS is enabled, download is triggered by changes in NS. Thus uploadOnly
        // Exception is after reset to full sync (initialLoadFinished == false), where
        // older data must be loaded directly and then continue over WS
        if (preferences.get(BooleanKey.NsClient3UseWs) && initialLoadFinished)
            executeUpload("START $reason", forceNew = true)
        else
            executeLoop("START $reason", forceNew = true)
    }

    override fun pause(newState: Boolean) {
        preferences.put(NsclientBooleanKey.NsPaused, newState)
        rxBus.send(EventPreferenceChange(NsclientBooleanKey.NsPaused.key))
    }

    override fun detectedNsVersion(): String? = nsAndroidClient?.lastStatus?.version

    override val address: String get() = preferences.get(StringKey.NsClientUrl)

    override fun isFirstLoad(collection: NsClient.Collection) =
        when (collection) {
            NsClient.Collection.ENTRIES    -> lastLoadedSrvModified.collections.entries == 0L
            NsClient.Collection.TREATMENTS -> lastLoadedSrvModified.collections.treatments == 0L
            NsClient.Collection.FOODS      -> lastLoadedSrvModified.collections.foods == 0L
            NsClient.Collection.PROFILE    -> lastLoadedSrvModified.collections.profile == 0L
        }

    override fun updateLatestBgReceivedIfNewer(latestReceived: Long) {
        if (isFirstLoad(NsClient.Collection.ENTRIES)) firstLoadContinueTimestamp.collections.entries = latestReceived
    }

    override fun updateLatestTreatmentReceivedIfNewer(latestReceived: Long) {
        if (isFirstLoad(NsClient.Collection.TREATMENTS)) firstLoadContinueTimestamp.collections.treatments = latestReceived
    }

    override fun resetToFullSync() {
        firstLoadContinueTimestamp = LastModified(LastModified.Collections())
        lastLoadedSrvModified = LastModified(LastModified.Collections())
        initialLoadFinished = false
        storeLastLoadedSrvModified()
        dataSyncSelectorV3.resetToNextFullSync()
        synchronized(fullSyncSemaphore) {
            fullSyncRequested = true
        }
    }

    override fun handleClearAlarm(originalAlarm: NSAlarm, silenceTimeInMilliseconds: Long) {
        if (!isEnabled()) return
        if (!preferences.get(BooleanKey.NsClientUploadData)) {
            aapsLogger.debug(LTag.NSCLIENT, "Upload disabled. Message dropped")
            return
        }
        nsClientV3Service?.handleClearAlarm(originalAlarm, silenceTimeInMilliseconds)
    }

    override suspend fun nsAdd(collection: String, dataPair: DataSyncSelector.DataPair, progress: String, profile: Profile?): Boolean =
        dbOperation(collection, dataPair, progress, Operation.CREATE, profile)

    override suspend fun nsUpdate(collection: String, dataPair: DataSyncSelector.DataPair, progress: String, profile: Profile?): Boolean =
        dbOperation(collection, dataPair, progress, Operation.UPDATE, profile)

    enum class Operation { CREATE, UPDATE }

    private val gson: Gson = GsonBuilder().create()

    private fun slowDown() {
        if (preferences.get(BooleanKey.NsClientSlowSync)) SystemClock.sleep(250)
        else SystemClock.sleep(10)
    }

    private suspend fun dbOperationProfileStore(collection: String = "profile", dataPair: DataSyncSelector.DataPair, progress: String): Boolean {
        val data = (dataPair as DataSyncSelector.PairProfileStore).value
        try {
            rxBus.send(EventNSClientNewLog("► ADD $collection", "Sent ${dataPair.javaClass.simpleName} <i>$data</i> $progress"))
            nsAndroidClient?.createProfileStore(data)?.let { result ->
                when (result.response) {
                    200  -> rxBus.send(EventNSClientNewLog("◄ UPDATED", "OK ProfileStore"))
                    201  -> rxBus.send(EventNSClientNewLog("◄ ADDED", "OK ProfileStore"))
                    404  -> rxBus.send(EventNSClientNewLog("◄ NOT_FOUND", "${dataPair.value.javaClass.simpleName} ${result.errorResponse}"))

                    else -> {
                        rxBus.send(EventNSClientNewLog("◄ ERROR", "${result.errorResponse}"))
                        return config.ignoreNightscoutV3Errors()
                    }
                }
                slowDown()
                return true
            }
        } catch (e: Exception) {
            aapsLogger.error(LTag.NSCLIENT, "Upload exception", e)
            return false
        }
        return false
    }

    private suspend fun dbOperationDeviceStatus(collection: String = "devicestatus", dataPair: DataSyncSelector.PairDeviceStatus, progress: String): Boolean {
        try {
            val data = dataPair.value.toNSDeviceStatus()
            rxBus.send(EventNSClientNewLog("► ADD $collection", "Sent ${dataPair.javaClass.simpleName} <i>${gson.toJson(data)}</i> $progress"))
            nsAndroidClient?.createDeviceStatus(data)?.let { result ->
                when (result.response) {
                    200  -> rxBus.send(EventNSClientNewLog("◄ UPDATED", "OK ${dataPair.value.javaClass.simpleName}"))
                    201  -> rxBus.send(EventNSClientNewLog("◄ ADDED", "OK ${dataPair.value.javaClass.simpleName} ${result.identifier}"))
                    404  -> rxBus.send(EventNSClientNewLog("◄ NOT_FOUND", "${dataPair.value.javaClass.simpleName} ${result.errorResponse}"))

                    else -> {
                        rxBus.send(EventNSClientNewLog("◄ ERROR", "${result.errorResponse} "))
                        return config.ignoreNightscoutV3Errors()
                    }
                }
                result.identifier?.let {
                    dataPair.value.ids.nightscoutId = it
                    storeDataForDb.addToNsIdDeviceStatuses(dataPair.value)
                    preferences.put(BooleanNonKey.ObjectivesPumpStatusIsAvailableInNS, true)
                }
                slowDown()
                return true
            }
        } catch (e: Exception) {
            aapsLogger.error(LTag.NSCLIENT, "Upload exception", e)
            return false
        }
        return false
    }

    private suspend fun dbOperationEntries(
        collection: String = "entries",
        dataPair: DataSyncSelector.PairGlucoseValue,
        progress: String,
        operation: Operation
    ): Boolean {
        val client = nsAndroidClient ?: return false
        try {
            val data = dataPair.value.toNSSvgV3()
            val id = dataPair.value.ids.nightscoutId
            rxBus.send(
                EventNSClientNewLog(
                    when (operation) {
                        Operation.CREATE -> "► ADD $collection"
                        Operation.UPDATE -> "► UPDATE $collection"
                    },
                    when (operation) {
                        Operation.CREATE -> "Sent ${dataPair.javaClass.simpleName} <i>${gson.toJson(data)}</i> $progress"
                        Operation.UPDATE -> "Sent ${dataPair.javaClass.simpleName} $id <i>${gson.toJson(data)}</i> $progress"
                    }
                )
            )
            val result = when (operation) {
                Operation.CREATE -> client.createSgv(data)
                Operation.UPDATE -> client.updateSvg(data)
            }
            when (result.response) {
                200  -> rxBus.send(EventNSClientNewLog("◄ UPDATED", "OK ${dataPair.value.javaClass.simpleName}"))
                201  -> rxBus.send(EventNSClientNewLog("◄ ADDED", "OK ${dataPair.value.javaClass.simpleName}"))
                400  -> rxBus.send(EventNSClientNewLog("◄ FAIL", "${dataPair.value.javaClass.simpleName} ${result.errorResponse}"))
                404  -> rxBus.send(EventNSClientNewLog("◄ NOT_FOUND", "${dataPair.value.javaClass.simpleName} ${result.errorResponse}"))
                else -> {
                    rxBus.send(EventNSClientNewLog("◄ ERROR", "${result.errorResponse} "))
                    return config.ignoreNightscoutV3Errors()
                }
            }
            result.identifier?.let {
                dataPair.value.ids.nightscoutId = it
                storeDataForDb.addToNsIdGlucoseValues(dataPair.value)
            }
            slowDown()
            return true
        } catch (e: Exception) {
            aapsLogger.error(LTag.NSCLIENT, "Upload exception", e)
            return false
        }
    }

    private suspend fun dbOperationFood(
        collection: String = "food",
        dataPair: DataSyncSelector.PairFood,
        progress: String,
        operation: Operation
    ): Boolean {
        val client = nsAndroidClient ?: return false
        try {
            val data = dataPair.value.toNSFood()
            val id = dataPair.value.ids.nightscoutId
            rxBus.send(
                EventNSClientNewLog(
                    when (operation) {
                        Operation.CREATE -> "► ADD $collection"
                        Operation.UPDATE -> "► UPDATE $collection"
                    },
                    when (operation) {
                        Operation.CREATE -> "Sent ${dataPair.javaClass.simpleName} <i>${gson.toJson(data)}</i> $progress"
                        Operation.UPDATE -> "Sent ${dataPair.javaClass.simpleName} $id <i>${gson.toJson(data)}</i> $progress"
                    }
                )
            )
            val result = when (operation) {
                Operation.CREATE -> client.createFood(data)
                Operation.UPDATE -> client.updateFood(data)
            }
            when (result.response) {
                200  -> rxBus.send(EventNSClientNewLog("◄ UPDATED", "OK ${dataPair.value.javaClass.simpleName}"))
                201  -> rxBus.send(EventNSClientNewLog("◄ ADDED", "OK ${dataPair.value.javaClass.simpleName}"))
                400  -> rxBus.send(EventNSClientNewLog("◄ FAIL", "${dataPair.value.javaClass.simpleName} ${result.errorResponse}"))
                404  -> rxBus.send(EventNSClientNewLog("◄ NOT_FOUND", "${dataPair.value.javaClass.simpleName} ${result.errorResponse}"))
                else -> {
                    rxBus.send(EventNSClientNewLog("◄ ERROR", "${result.errorResponse} "))
                    return config.ignoreNightscoutV3Errors()
                }
            }
            result.identifier?.let {
                dataPair.value.ids.nightscoutId = it
                storeDataForDb.addToNsIdFoods(dataPair.value)
            }
            slowDown()
            return true
        } catch (e: Exception) {
            aapsLogger.error(LTag.NSCLIENT, "Upload exception", e)
            return false
        }
    }

    private suspend fun dbOperationTreatments(
        collection: String = "treatments",
        dataPair: DataSyncSelector.DataPair,
        progress: String,
        operation: Operation,
        profile: Profile?
    ): Boolean {
        val client = nsAndroidClient ?: return false

        val data = try {
            when (dataPair) {
                is DataSyncSelector.PairBolus                  -> {
                    val baseNsBolus = try {
                        val bolusForNs = if ((dataPair.value.notes ?: "").contains("(MDI)")) {
                            dataPair.value.copy(icfg = null)
                        } else {
                            dataPair.value
                        }
                        bolusForNs.toNSBolus()
                    } catch (e: Exception) {
                        aapsLogger.warn(LTag.NSCLIENT, "toNSBolus fallback used for MDI bolus: ${e.message}")
                        dataPair.value.copy(icfg = null).toNSBolus()
                    }
                    try {
                        val jsonObj = gson.toJsonTree(baseNsBolus).asJsonObject
                        if (!jsonObj.has("eventType") || jsonObj.get("eventType").isJsonNull || jsonObj.get("eventType").asString.isBlank()) {
                            jsonObj.addProperty("eventType", "Correction Bolus")
                        }
                        jsonObj.addProperty("insulin", dataPair.value.amount)
                        gson.fromJson(jsonObj, baseNsBolus.javaClass)
                    } catch (_: Exception) {
                        baseNsBolus
                    }
                }
                is DataSyncSelector.PairCarbs                  -> dataPair.value.toNSCarbs().let { nsCarb ->
                    try {
                        val jsonObj = gson.toJsonTree(nsCarb).asJsonObject
                        jsonObj.addProperty("eventType", "Carb Correction")
                        gson.fromJson(jsonObj, nsCarb.javaClass)
                    } catch (e: Exception) {
                        aapsLogger.warn(LTag.NSCLIENT, "Failed to set Carb Correction eventType: ${e.message}")
                        nsCarb
                    }
                }
                is DataSyncSelector.PairBolusCalculatorResult  -> dataPair.value.toNSBolusWizard()
              is DataSyncSelector.PairTemporaryTarget        -> dataPair.value.toNSTemporaryTarget()
              is DataSyncSelector.PairTherapyEvent           -> {
                  val rawNote = dataPair.value.note ?: ""
                  val teForNs = if (rawNote.contains("Lantus", ignoreCase = true) || rawNote.contains("Tresiba", ignoreCase = true)) {
                      dataPair.value.copy(note = rawNote.replace(Regex("""\s*[:：]\s*"""), " ").trim())
                  } else {
                      dataPair.value
                  }
                  teForNs.toNSTherapyEvent().let { nsTe ->
                      try {
                          val jsonObj = gson.toJsonTree(nsTe).asJsonObject
                          if (!jsonObj.has("eventType") || jsonObj.get("eventType").isJsonNull || jsonObj.get("eventType").asString.isBlank()) {
                              jsonObj.addProperty("eventType", "Note")
                          }
                          gson.fromJson(jsonObj, nsTe.javaClass)
                      } catch (_: Exception) {
                          nsTe
                      }
                  }
              }
                is DataSyncSelector.PairTemporaryBasal         -> profile?.let { dataPair.value.toNSTemporaryBasal(it) } ?: return true
                is DataSyncSelector.PairExtendedBolus          -> profile?.let { dataPair.value.toNSExtendedBolus(it) } ?: return true
                is DataSyncSelector.PairProfileSwitch          -> dataPair.value.toNSProfileSwitch(dateUtil, decimalFormatter)
                is DataSyncSelector.PairEffectiveProfileSwitch -> dataPair.value.toNSEffectiveProfileSwitch(dateUtil)
                is DataSyncSelector.PairRunningMode            -> dataPair.value.toNSOfflineEvent()
                else                                           -> null
            }
        } catch (e: Exception) {
            rxBus.send(EventNSClientNewLog("◄ ERROR", "Serialize error (${dataPair.javaClass.simpleName}): ${e.message}"))
            aapsLogger.error(LTag.NSCLIENT, "Serialize error", e)
            null
        } ?: return false

    try {
        // 合算送信済みの個別MDIボーラス（有効かつnotesが "(MDI)" で終わるもの）による上書きUPDATEのみ抑止し、削除(isValid=false)は通す
        if (operation == Operation.UPDATE && dataPair is DataSyncSelector.PairBolus && dataPair.value.isValid) {
            val bolusNotes = dataPair.value.notes ?: ""
            if (bolusNotes.endsWith("(MDI)")) {
                return true
            }
        }
        // AAPS側で既に論理削除(isValid=false)されたレコードの新規CREATE送信を遮断（復活防止）
        if (operation == Operation.CREATE) {
            when (dataPair) {
                is DataSyncSelector.PairBolus -> if (!dataPair.value.isValid) return true
                is DataSyncSelector.PairTherapyEvent -> if (!dataPair.value.isValid) return true
                is DataSyncSelector.PairCarbs -> if (!dataPair.value.isValid) return true
            }
        }

          val id = if (dataPair.value is HasIDs) (dataPair.value as HasIDs).ids.nightscoutId else ""
          rxBus.send(
                EventNSClientNewLog(
                    when (operation) {
                        Operation.CREATE -> "► ADD $collection"
                        Operation.UPDATE -> "► UPDATE $collection"
                    },
                    when (operation) {
                        Operation.CREATE -> "Sent ${dataPair.javaClass.simpleName} <i>${gson.toJson(data)}</i> $progress"
                        Operation.UPDATE -> "Sent ${dataPair.javaClass.simpleName} $id <i>${gson.toJson(data)}</i> $progress"
                    }
                )
            )

            val result = when (operation) {
                Operation.CREATE -> client.createTreatment(data)
                Operation.UPDATE -> client.updateTreatment(data)
            }

            when (result.response) {
                200  -> rxBus.send(EventNSClientNewLog("◄ UPDATED", "OK ${dataPair.value.javaClass.simpleName}"))
                201  -> rxBus.send(EventNSClientNewLog("◄ ADDED", "OK ${dataPair.value.javaClass.simpleName}"))
                400  -> rxBus.send(EventNSClientNewLog("◄ FAIL", "${dataPair.value.javaClass.simpleName} ${result.errorResponse}"))
                404  -> rxBus.send(EventNSClientNewLog("◄ NOT_FOUND", "${dataPair.value.javaClass.simpleName} ${result.errorResponse}"))
                else -> {
                    rxBus.send(EventNSClientNewLog("◄ ERROR", "${result.errorResponse} "))
                    return config.ignoreNightscoutV3Errors()
                }
            }

          result.identifier?.let {
              when (dataPair) {
                  is DataSyncSelector.PairBolus                  -> {
                      dataPair.value.ids.nightscoutId = it
                      storeDataForDb.addToNsIdBoluses(dataPair.value)
                  }
                    is DataSyncSelector.PairCarbs                  -> {
                        dataPair.value.ids.nightscoutId = it
                        storeDataForDb.addToNsIdCarbs(dataPair.value)
                    }
                    is DataSyncSelector.PairBolusCalculatorResult  -> {
                        dataPair.value.ids.nightscoutId = it
                        storeDataForDb.addToNsIdBolusCalculatorResults(dataPair.value)
                    }
                  is DataSyncSelector.PairTemporaryTarget        -> {
                      dataPair.value.ids.nightscoutId = it
                      storeDataForDb.addToNsIdTemporaryTargets(dataPair.value)
                  }
                  is DataSyncSelector.PairTherapyEvent           -> {
                      dataPair.value.ids.nightscoutId = it
                      storeDataForDb.addToNsIdTherapyEvents(dataPair.value)
                  }
                  is DataSyncSelector.PairTemporaryBasal         -> {
                      dataPair.value.ids.nightscoutId = it
                      storeDataForDb.addToNsIdTemporaryBasals(dataPair.value)
                  }
                    is DataSyncSelector.PairExtendedBolus          -> {
                        dataPair.value.ids.nightscoutId = it
                        storeDataForDb.addToNsIdExtendedBoluses(dataPair.value)
                    }
                    is DataSyncSelector.PairProfileSwitch          -> {
                        dataPair.value.ids.nightscoutId = it
                        storeDataForDb.addToNsIdProfileSwitches(dataPair.value)
                    }
                    is DataSyncSelector.PairEffectiveProfileSwitch -> {
                        dataPair.value.ids.nightscoutId = it
                        storeDataForDb.addToNsIdEffectiveProfileSwitches(dataPair.value)
                    }
                    is DataSyncSelector.PairRunningMode            -> {
                        dataPair.value.ids.nightscoutId = it
                        storeDataForDb.addToNsIdRunningModes(dataPair.value)
                    }
                    else                                           -> {
                        throw InvalidParameterException()
                    }
                }
            }

            slowDown()
            return true
        } catch (e: Exception) {
            rxBus.send(EventNSClientNewLog("◄ ERROR", e.localizedMessage))
            aapsLogger.error(LTag.NSCLIENT, "Upload exception", e)
            return false
        }
    }

    private suspend fun dbOperation(collection: String, dataPair: DataSyncSelector.DataPair, progress: String, operation: Operation, profile: Profile?): Boolean =
        when (collection) {
            "profile"      -> dbOperationProfileStore(dataPair = dataPair, progress = progress)
            "devicestatus" -> dbOperationDeviceStatus(dataPair = dataPair as DataSyncSelector.PairDeviceStatus, progress = progress)
            "entries"      -> dbOperationEntries(dataPair = dataPair as DataSyncSelector.PairGlucoseValue, progress = progress, operation = operation)
            "food"         -> dbOperationFood(dataPair = dataPair as DataSyncSelector.PairFood, progress = progress, operation = operation)
            "treatments"   -> dbOperationTreatments(dataPair = dataPair, progress = progress, operation = operation, profile = profile)

            else           -> false
        }

    fun storeLastLoadedSrvModified() {
        preferences.put(NsclientStringKey.V3LastModified, Json.encodeToString(LastModified.serializer(), lastLoadedSrvModified))
    }

    internal fun executeLoop(origin: String, forceNew: Boolean) {
        if (preferences.get(BooleanKey.NsClient3UseWs) && initialLoadFinished) return
        if (preferences.get(NsclientBooleanKey.NsPaused)) {
            rxBus.send(EventNSClientNewLog("● RUN", "paused  $origin"))
            return
        }
        if (!isAllowed) {
            rxBus.send(EventNSClientNewLog("● RUN", "$blockingReason $origin"))
            return
        }
        if (workIsRunning()) {
            rxBus.send(EventNSClientNewLog("● RUN", "Already running $origin"))
            if (!forceNew) return
            // Wait for end and start new cycle
            while (workIsRunning()) Thread.sleep(5000)
        }
        
        rxBus.send(EventNSClientNewLog("● RUN", "Starting next round $origin"))
        synchronized(fullSyncSemaphore) {
            if (fullSyncRequested) {
                fullSyncRequested = false
                doingFullSync = true
                rxBus.send(EventNSClientNewLog("● RUN", "Full sync is requested"))
            }
        }
        rxBus.send(EventNSClientUpdateGuiStatus())
        val wm = WorkManager.getInstance(context)
        wm.pruneWork()
        wm.beginUniqueWork(
            JOB_NAME,
            ExistingWorkPolicy.REPLACE,
            OneTimeWorkRequest.Builder(LoadStatusWorker::class.java).build()
        )
            .then(OneTimeWorkRequest.Builder(LoadLastModificationWorker::class.java).build())
            .then(OneTimeWorkRequest.Builder(LoadBgWorker::class.java).build())
            .then(OneTimeWorkRequest.Builder(LoadTreatmentsWorker::class.java).build())
            .then(OneTimeWorkRequest.Builder(LoadFoodsWorker::class.java).build())
            .then(OneTimeWorkRequest.Builder(LoadProfileStoreWorker::class.java).build())
            .then(OneTimeWorkRequest.Builder(LoadDeviceStatusWorker::class.java).build())
            .then(OneTimeWorkRequest.Builder(DataSyncWorker::class.java).build())
            .enqueue()

        Thread {
            try {
                val client = nsAndroidClient
                if (client == null) {
                    rxBus.send(EventNSClientNewLog("◄ ERROR", "nsAndroidClient is null"))
                } else {
                    val statusResult = kotlinx.coroutines.runBlocking { client.getStatus() }
                    rxBus.send(EventNSClientUpdateGuiStatus())
                    rxBus.send(EventNSClientNewLog("◄ STATUS", "Connected: ${statusResult != null}"))
                }
            } catch (e: Exception) {
                rxBus.send(EventNSClientNewLog("◄ ERROR", "Status check failed: ${e.message}"))
            }
        }.start()
    }

    fun endFullSync() {
        synchronized(fullSyncSemaphore) {
            doingFullSync = false
        }
    }

    @Volatile
    private var isUploadingDirect = false

    @Volatile
    private var pendingUploadReRun = false

    private fun executeUpload(origin: String, forceNew: Boolean) {
        if (preferences.get(NsclientBooleanKey.NsPaused)) {
            rxBus.send(EventNSClientNewLog("● RUN", "paused"))
            return
        }
        if (!isAllowed) {
            rxBus.send(EventNSClientNewLog("● RUN", blockingReason))
            return
        }
        if (isUploadingDirect) {
            pendingUploadReRun = true
            rxBus.send(EventNSClientNewLog("● RUN", "Queued re-upload $origin"))
            return
        }
        isUploadingDirect = true
        rxBus.send(EventNSClientNewLog("● RUN", "Starting upload $origin"))
        Thread {
            try {
                var currentOrigin = origin
                while (true) {
                    pendingUploadReRun = false
                    if (currentOrigin == "NEW_DATA" || currentOrigin == "EventTherapyEventChange") {
                        Thread.sleep(400L)
                    }
                    kotlinx.coroutines.runBlocking {
                        val client = nsAndroidClient
                        if (client != null && client.lastStatus == null) {
                            client.getStatus()
                            rxBus.send(EventNSClientUpdateGuiStatus())
                        }
                        if (hasWritePermission || nsClientV3Service?.wsConnected == true) {
                            rxBus.send(EventNSClientNewLog("► UPL", "Start"))
                            dataSyncSelectorV3.doUpload()
                            rxBus.send(EventNSClientNewLog("► UPL", "End"))
                        } else {
                            rxBus.send(EventNSClientNewLog("► ERROR", "No write permission / Not connected"))
                        }
                    }
                    if (!pendingUploadReRun) break
                    currentOrigin = "QUEUED_RETRY"
                }
            } catch (e: Exception) {
                rxBus.send(EventNSClientNewLog("► ERROR", "Upload exception: ${e.message}"))
                aapsLogger.error(LTag.NSCLIENT, "Direct upload exception", e)
            } finally {
                isUploadingDirect = false
            }
        }.start()
    }

    private fun workIsRunning(workName: String = JOB_NAME): Boolean {
        for (workInfo in WorkManager.getInstance(context).getWorkInfosForUniqueWork(workName).get())
            if (workInfo.state == WorkInfo.State.BLOCKED || workInfo.state == WorkInfo.State.ENQUEUED || workInfo.state == WorkInfo.State.RUNNING)
                return true
        return false
    }

    override fun addPreferenceScreen(preferenceManager: PreferenceManager, parent: PreferenceScreen, context: Context, requiredKey: String?) {
        if (requiredKey != null && requiredKey != "ns_client_synchronization" && requiredKey != "ns_client_alarm_options" && requiredKey != "ns_client_connection_options" && requiredKey != "ns_client_advanced") return
        val category = PreferenceCategory(context)
        parent.addPreference(category)
        category.apply {
            key = "ns_client_settings"
            title = rh.gs(R.string.ns_client_v3_title)
            initialExpandedChildrenCount = 0
            addPreference(
                AdaptiveStringPreference(
                    ctx = context, stringKey = StringKey.NsClientUrl, dialogMessage = R.string.ns_client_url_dialog_message, title = R.string.ns_client_url_title,
                    validatorParams = DefaultEditTextValidator.Parameters(testType = EditTextValidator.TEST_HTTPS_URL)
                )
            )
            addPreference(
                AdaptiveStringPreference(
                    ctx = context, stringKey = StringKey.NsClientAccessToken, dialogMessage = R.string.nsclient_token_dialog_message, title = R.string.nsclient_token_title,
                    validatorParams = DefaultEditTextValidator.Parameters(testType = EditTextValidator.TEST_MIN_LENGTH, minLength = 17)
                )
            )
            addPreference(AdaptiveSwitchPreference(ctx = context, booleanKey = BooleanKey.NsClient3UseWs, summary = R.string.ns_use_ws_summary, title = R.string.ns_use_ws_title))
            addPreference(preferenceManager.createPreferenceScreen(context).apply {
                key = "ns_client_synchronization"
                title = rh.gs(R.string.ns_sync_options)
                addPreference(AdaptiveSwitchPreference(ctx = context, booleanKey = BooleanKey.NsClientUploadData, summary = R.string.ns_upload_summary, title = R.string.ns_upload))
                addPreference(AdaptiveSwitchPreference(ctx = context, booleanKey = BooleanKey.BgSourceUploadToNs, title = app.aaps.core.ui.R.string.do_ns_upload_title))
                addPreference(AdaptiveSwitchPreference(ctx = context, booleanKey = BooleanKey.NsClientAcceptCgmData, summary = R.string.ns_receive_cgm_summary, title = R.string.ns_receive_cgm))
                addPreference(AdaptiveSwitchPreference(ctx = context, booleanKey = BooleanKey.NsClientAcceptProfileStore, summary = R.string.ns_receive_profile_store_summary, title = R.string.ns_receive_profile_store))
                addPreference(AdaptiveSwitchPreference(ctx = context, booleanKey = BooleanKey.NsClientAcceptTempTarget, summary = R.string.ns_receive_temp_target_summary, title = R.string.ns_receive_temp_target))
                addPreference(AdaptiveSwitchPreference(ctx = context, booleanKey = BooleanKey.NsClientAcceptProfileSwitch, summary = R.string.ns_receive_profile_switch_summary, title = R.string.ns_receive_profile_switch))
                addPreference(AdaptiveSwitchPreference(ctx = context, booleanKey = BooleanKey.NsClientAcceptInsulin, summary = R.string.ns_receive_insulin_summary, title = R.string.ns_receive_insulin))
                addPreference(AdaptiveSwitchPreference(ctx = context, booleanKey = BooleanKey.NsClientAcceptCarbs, summary = R.string.ns_receive_carbs_summary, title = R.string.ns_receive_carbs))
                addPreference(AdaptiveSwitchPreference(ctx = context, booleanKey = BooleanKey.NsClientAcceptTherapyEvent, summary = R.string.ns_receive_therapy_events_summary, title = R.string.ns_receive_therapy_events))
                addPreference(AdaptiveSwitchPreference(ctx = context, booleanKey = BooleanKey.NsClientAcceptRunningMode, summary = R.string.ns_receive_running_mode_summary, title = R.string.ns_receive_running_mode))
                addPreference(AdaptiveSwitchPreference(ctx = context, booleanKey = BooleanKey.NsClientAcceptTbrEb, summary = R.string.ns_receive_tbr_eb_summary, title = R.string.ns_receive_tbr_eb))
            })
            addPreference(preferenceManager.createPreferenceScreen(context).apply {
                key = "ns_client_alarm_options"
                title = rh.gs(R.string.ns_alarm_options)
                addPreference(AdaptiveSwitchPreference(ctx = context, booleanKey = BooleanKey.NsClientNotificationsFromAlarms, title = R.string.ns_alarms))
                addPreference(AdaptiveSwitchPreference(ctx = context, booleanKey = BooleanKey.NsClientNotificationsFromAnnouncements, title = R.string.ns_announcements))
                addPreference(AdaptiveIntPreference(ctx = context, intKey = IntKey.NsClientAlarmStaleData, title = R.string.ns_alarm_stale_data_value_label))
                addPreference(AdaptiveIntPreference(ctx = context, intKey = IntKey.NsClientUrgentAlarmStaleData, title = R.string.ns_alarm_urgent_stale_data_value_label))
            })
            addPreference(preferenceManager.createPreferenceScreen(context).apply {
                key = "ns_client_connection_options"
                title = rh.gs(R.string.connection_settings_title)
                addPreference(AdaptiveSwitchPreference(ctx = context, booleanKey = BooleanKey.NsClientUseCellular, title = R.string.ns_cellular))
                addPreference(AdaptiveSwitchPreference(ctx = context, booleanKey = BooleanKey.NsClientUseRoaming, title = R.string.ns_allow_roaming))
                addPreference(AdaptiveSwitchPreference(ctx = context, booleanKey = BooleanKey.NsClientUseWifi, title = R.string.ns_wifi))
                addPreference(
                    AdaptiveStringPreference(
                        ctx = context, stringKey = StringKey.NsClientWifiSsids, dialogMessage = R.string.ns_wifi_allowed_ssids, title = R.string.ns_wifi_ssids,
                        validatorParams = DefaultEditTextValidator.Parameters(emptyAllowed = true)
                    )
                )
                addPreference(AdaptiveSwitchPreference(ctx = context, booleanKey = BooleanKey.NsClientUseOnBattery, title = R.string.ns_battery))
                addPreference(AdaptiveSwitchPreference(ctx = context, booleanKey = BooleanKey.NsClientUseOnCharging, title = R.string.ns_charging))
            })
            addPreference(preferenceManager.createPreferenceScreen(context).apply {
                key = "ns_client_advanced"
                title = rh.gs(app.aaps.core.ui.R.string.advanced_settings_title)
                addPreference(AdaptiveSwitchPreference(ctx = context, booleanKey = BooleanKey.NsClientLogAppStart, title = R.string.ns_log_app_started_event))
                addPreference(
                    AdaptiveSwitchPreference(
                        ctx = context,
                        booleanKey = BooleanKey.NsClientCreateAnnouncementsFromErrors,
                        summary = R.string.ns_create_announcements_from_errors_summary,
                        title = R.string.ns_create_announcements_from_errors_title
                    )
                )
                addPreference(
                    AdaptiveSwitchPreference(
                        ctx = context,
                        booleanKey = BooleanKey.NsClientCreateAnnouncementsFromCarbsReq,
                        summary = R.string.ns_create_announcements_from_carbs_req_summary,
                        title = R.string.ns_create_announcements_from_carbs_req_title
                    )
                )
                addPreference(AdaptiveSwitchPreference(ctx = context, booleanKey = BooleanKey.NsClientSlowSync, title = R.string.ns_sync_slow))
            })
        }
    }
}
