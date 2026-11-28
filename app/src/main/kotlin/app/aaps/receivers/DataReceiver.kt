package app.aaps.receivers

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.work.Data
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import app.aaps.core.data.model.GV
import app.aaps.core.data.model.SourceSensor
import app.aaps.core.data.model.TE
import app.aaps.core.data.model.TrendArrow
import app.aaps.core.data.time.T
import app.aaps.core.data.ue.Sources
import app.aaps.core.interfaces.configuration.Config
import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.plugin.ActivePlugin
import app.aaps.core.interfaces.receivers.Intents
import app.aaps.core.interfaces.source.XDripSource
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.core.keys.BooleanKey
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.core.utils.receivers.DataWorkerStorage
import app.aaps.plugins.source.DexcomPlugin
import app.aaps.plugins.source.EversensePlugin
import app.aaps.plugins.source.GlucoRxPlugin
import app.aaps.plugins.source.IntelligoPlugin
import app.aaps.plugins.source.MM640gPlugin
import app.aaps.plugins.source.PoctechPlugin
import app.aaps.plugins.source.SyaiPlugin
import app.aaps.plugins.source.TomatoPlugin
import app.aaps.plugins.source.XdripSourcePlugin
import app.aaps.plugins.sync.garmin.GarminPlugin
import app.aaps.plugins.sync.nsclientV3.NSClientV3Plugin
import app.aaps.plugins.sync.wear.WearPlugin
import dagger.android.AndroidInjection
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import javax.inject.Inject
import kotlin.math.abs
import kotlin.math.round


open class DataReceiver : DaggerBroadcastReceiver() {

    @Inject lateinit var aapsLogger: AAPSLogger
    @Inject lateinit var dataWorkerStorage: DataWorkerStorage
    @Inject lateinit var fabricPrivacy: FabricPrivacy
    @Inject lateinit var persistenceLayer: PersistenceLayer
    @Inject lateinit var preferences: Preferences
    @Inject lateinit var dateUtil: DateUtil
    @Inject lateinit var xdripSourcePlugin: XdripSourcePlugin

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    private fun resolveTrendArrow(bundle: Bundle): TrendArrow {
        val rawSlope = bundle.getString(Intents.EXTRA_BG_SLOPE_NAME)
            ?: bundle.getString("slopeName")
            ?: bundle.getString("direction")
            ?: bundle.get(Intents.EXTRA_BG_SLOPE_NAME)?.toString()
            ?: ""

        val cleaned = rawSlope.lowercase().trim()
        if (cleaned.isNotEmpty() && cleaned != "none" && cleaned != "not computable") {
            val fromName = when (cleaned) {
                "flat", "rightarrow", "→", "stable" -> TrendArrow.FLAT
                "singleup", "uparrow", "↑", "rising" -> TrendArrow.SINGLE_UP
                "doubleup", "uparrowuparrow", "↑↑", "fastrising" -> TrendArrow.DOUBLE_UP
                "fortyfiveup", "sentryup", "↗", "slightrise" -> TrendArrow.FORTY_FIVE_UP
                "singledown", "downarrow", "↓", "falling" -> TrendArrow.SINGLE_DOWN
                "doubledown", "downarrowdownarrow", "↓↓", "fastfalling" -> TrendArrow.DOUBLE_DOWN
                "fortyfivedown", "sentrydown", "↘", "slightfall" -> TrendArrow.FORTY_FIVE_DOWN
                else -> TrendArrow.fromString(rawSlope)
            }
            if (fromName != TrendArrow.NONE) {
                return fromName
            }
        }

        val slopeByMinute = when {
            bundle.containsKey(Intents.EXTRA_BG_SLOPE) -> bundle.getDouble(Intents.EXTRA_BG_SLOPE, Double.NaN)
            bundle.containsKey("slope") -> bundle.getDouble("slope", Double.NaN)
            else -> Double.NaN
        }

        if (!slopeByMinute.isNaN()) {
            return when {
                slopeByMinute <= -3.0 -> TrendArrow.DOUBLE_DOWN
                slopeByMinute <= -2.0 -> TrendArrow.SINGLE_DOWN
                slopeByMinute <= -1.0 -> TrendArrow.FORTY_FIVE_DOWN
                slopeByMinute >= 3.0 -> TrendArrow.DOUBLE_UP
                slopeByMinute >= 2.0 -> TrendArrow.SINGLE_UP
                slopeByMinute >= 1.0 -> TrendArrow.FORTY_FIVE_UP
                else -> TrendArrow.FLAT
            }
        }

        return TrendArrow.FLAT
    }

    @SuppressLint("CheckResult")
    private fun processXdripBroadcastDirectly(bundle: Bundle) {
        val trendArrow = resolveTrendArrow(bundle)
        val now = dateUtil.now()
        val rawTimestamp = bundle.getLong(Intents.EXTRA_TIMESTAMP, 0L)
        val validTimestamp = if (rawTimestamp > 0L) rawTimestamp else now

        val bgEstimate = bundle.getDouble(Intents.EXTRA_BG_ESTIMATE, 0.0)
            .takeIf { it > 0.0 } ?: bundle.getDouble("glucose", 0.0)
            .takeIf { it > 0.0 } ?: bundle.getDouble("sgv", 0.0)
            .takeIf { it > 0.0 } ?: bundle.get(Intents.EXTRA_BG_ESTIMATE)?.toString()?.toDoubleOrNull()
            ?: bundle.get("glucose")?.toString()?.toDoubleOrNull()
            ?: bundle.get("sgv")?.toString()?.toDoubleOrNull()
            ?: 0.0

        val rawValue = bundle.getDouble(Intents.EXTRA_RAW, 0.0)
            .takeIf { it > 0.0 } ?: bundle.getDouble("raw", 0.0)
            .takeIf { it > 0.0 } ?: bundle.get(Intents.EXTRA_RAW)?.toString()?.toDoubleOrNull()
            ?: bundle.get("raw")?.toString()?.toDoubleOrNull()
            ?: 0.0

        val sourceStr = bundle.getString(Intents.XDRIP_DATA_SOURCE)
            ?: bundle.getString("source")
            ?: ""

        if (bgEstimate <= 0.0) {
            aapsLogger.warn(LTag.BGSOURCE, "DataReceiver: missing or zero bgEstimate in xDrip broadcast")
            return
        }

        val glucoseValues = listOf(
            GV(
                timestamp = validTimestamp,
                value = round(bgEstimate),
                raw = round(rawValue),
                noise = null,
                trendArrow = trendArrow,
                sourceSensor = SourceSensor.fromString(sourceStr)
            )
        )

        var sensorStartTime: Long? = if (preferences.get(BooleanKey.BgSourceCreateSensorChange)) {
            bundle.getLong(Intents.EXTRA_SENSOR_STARTED_AT, 0L)
        } else {
            null
        }
        sensorStartTime?.let {
            if (abs(it - now) > T.months(1).msecs() || it > now) sensorStartTime = null
        }

        val lastTherapyEvent = persistenceLayer.getLastTherapyRecordUpToNow(TE.Type.SENSOR_CHANGE)
        val lastStoredSensorStartTime = lastTherapyEvent?.timestamp
        val finalSensorStartTime = when {
            lastStoredSensorStartTime != null && sensorStartTime != null &&
                abs(sensorStartTime!! - lastStoredSensorStartTime) <= 300_000 -> null
            lastStoredSensorStartTime != null && sensorStartTime != null &&
                sensorStartTime!! < lastStoredSensorStartTime -> null
            else -> sensorStartTime
        }

        persistenceLayer.insertCgmSourceData(Sources.Xdrip, glucoseValues, emptyList(), finalSensorStartTime)
            .doOnError { aapsLogger.error(LTag.BGSOURCE, "DataReceiver: error inserting xDrip data: $it") }
            .blockingGet()
            .also { savedValues ->
                savedValues.all().forEach {
                    xdripSourcePlugin.detectSource(it)
                }
            }

        xdripSourcePlugin.sensorBatteryLevel = bundle.getInt(Intents.EXTRA_SENSOR_BATTERY, -1)
        aapsLogger.debug(LTag.BGSOURCE, "DataReceiver: directly inserted xDrip BG=${round(bgEstimate)} at $validTimestamp")
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        processIntent(context, intent)
    }

    @VisibleForTesting
    fun processIntent(context: Context, intent: Intent) {
        val bundle = intent.extras ?: return
        aapsLogger.debug(LTag.CORE, "onReceive ${intent.action} ${BundleLogger.log(bundle)}")
        
        val action = intent.action
        when (action) {
            Intents.ACTION_NEW_BG_ESTIMATE,
            "com.eveningoutpost.dexdrip.BgEstimate",
            "com.eveningoutpost.dexdrip.Model.GlucoseUpdate",
            "com.eveningoutpost.dexdrip.action.NEW_BG_ESTIMATE" -> {
                scope.launch {
                    try {
                        processXdripBroadcastDirectly(bundle)
                    } catch (e: Exception) {
                        aapsLogger.error(LTag.BGSOURCE, "DataReceiver: exception in processXdripBroadcastDirectly", e)
                    }
                }
                null
            }


            Intents.POCTECH_BG                        ->
                OneTimeWorkRequest.Builder(PoctechPlugin.PoctechWorker::class.java)
                    .setInputData(Data.Builder().also {
                        it.copyString("data", bundle)
                    }.build()).build()

            Intents.GLIMP_BG                          ->
                OneTimeWorkRequest.Builder(GlimpPlugin.GlimpWorker::class.java)
                    .setInputData(Data.Builder().also {
                        it.copyDouble("mySGV", bundle)
                        it.copyString("myTrend", bundle)
                        it.copyLong("myTimestamp", bundle)
                    }.build()).build()

            Intents.TOMATO_BG                         ->
                OneTimeWorkRequest.Builder(TomatoPlugin.TomatoWorker::class.java)
                    .setInputData(Data.Builder().also {
                        it.copyDouble("com.fanqies.tomatofn.Extras.BgEstimate", bundle)
                        it.copyLong("com.fanqies.tomatofn.Extras.Time", bundle)
                    }.build()).build()

            Intents.NS_EMULATOR                       ->
                OneTimeWorkRequest.Builder(MM640gPlugin.MM640gWorker::class.java)
                    .setInputData(Data.Builder().also {
                        it.copyString("collection", bundle)
                        it.copyString("data", bundle)
                    }.build()).build()

            Intents.OTTAI_APP, Intents.OTTAI_APP_CN,
            Intents.SYAI_APP                          ->
                OneTimeWorkRequest.Builder(SyaiPlugin.SyaiWorker::class.java)
                    .setInputData(Data.Builder().also {
                        it.copyString("collection", bundle)
                        it.copyString("data", bundle)
                    }.build()).build()

            Intents.SI_APP                            ->
                OneTimeWorkRequest.Builder(PatchedSiAppPlugin.PatchedSiAppWorker::class.java)
                    .setInputData(Data.Builder().also {
                        it.copyString("collection", bundle)
                        it.copyString("data", bundle)
                    }.build()).build()

            Intents.SINO_APP                          ->
                OneTimeWorkRequest.Builder(PatchedSinoAppPlugin.PatchedSinoAppWorker::class.java)
                    .setInputData(Data.Builder().also {
                        it.copyString("collection", bundle)
                        it.copyString("data", bundle)
                    }.build()).build()

            Telephony.Sms.Intents.SMS_RECEIVED_ACTION ->
                OneTimeWorkRequest.Builder(SmsCommunicatorPlugin.SmsCommunicatorWorker::class.java)
                    .setInputData(dataWorkerStorage.storeInputData(bundle, intent.action)).build()

            Intents.DEXCOM_BG, Intents.DEXCOM_G7_BG   ->
                OneTimeWorkRequest.Builder(DexcomPlugin.DexcomWorker::class.java)
                    .setInputData(dataWorkerStorage.storeInputData(bundle, intent.action)).build()

            else                                      -> null
        }?.let { request -> dataWorkerStorage.enqueue(request) }

        // Verify KeepAlive is running
        // Sometimes the schedule fail
        KeepAliveWorker.scheduleIfNotRunning(context, aapsLogger, fabricPrivacy)
    }
}
