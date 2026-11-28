package app.aaps.plugins.source

import android.annotation.SuppressLint
import android.content.Context
import android.os.Bundle
import androidx.annotation.VisibleForTesting
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import app.aaps.core.data.model.GV
import app.aaps.core.data.model.SourceSensor
import app.aaps.core.data.model.TE
import app.aaps.core.data.model.TrendArrow
import app.aaps.core.data.plugin.PluginType
import app.aaps.core.data.time.T
import app.aaps.core.data.ue.Sources
import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.plugin.PluginDescription
import app.aaps.core.interfaces.receivers.Intents
import app.aaps.core.interfaces.resources.ResourceHelper
import app.aaps.core.interfaces.source.BgSource
import app.aaps.core.interfaces.source.XDripSource
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.core.keys.BooleanKey
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.core.objects.workflow.LoggingWorker
import app.aaps.core.utils.receivers.DataWorkerStorage
import kotlinx.coroutines.Dispatchers
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs
import kotlin.math.round

@Singleton
class XdripSourcePlugin @Inject constructor(
    rh: ResourceHelper,
    aapsLogger: AAPSLogger
) : AbstractBgSourceWithSensorInsertLogPlugin(
    PluginDescription()
        .mainType(PluginType.BGSOURCE)
        .fragmentClass(BGSourceFragment::class.java.name)
        .pluginIcon((app.aaps.core.objects.R.drawable.ic_blooddrop_48))
        .preferencesId(PluginDescription.PREFERENCE_SCREEN)
        .pluginName(R.string.source_xdrip)
        .preferencesVisibleInSimpleMode(false)
        .description(R.string.description_source_xdrip),
    aapsLogger, rh
), BgSource, XDripSource {

    @VisibleForTesting
    var advancedFiltering = false
    override var sensorBatteryLevel = -1

    override fun advancedFilteringSupported(): Boolean = advancedFiltering

    @VisibleForTesting
    fun detectSource(glucoseValue: GV) {
        advancedFiltering = arrayOf(
            SourceSensor.DEXCOM_NATIVE_UNKNOWN,
            SourceSensor.DEXCOM_G6_NATIVE,
            SourceSensor.DEXCOM_G7_NATIVE,
            SourceSensor.DEXCOM_G6_NATIVE_XDRIP,
            SourceSensor.DEXCOM_G7_NATIVE_XDRIP,
            SourceSensor.DEXCOM_G7_XDRIP,
            SourceSensor.LIBRE_2,
            SourceSensor.LIBRE_2_NATIVE,
            SourceSensor.LIBRE_3,
        ).any { it == glucoseValue.sourceSensor }
    }

    // cannot be inner class because of needed injection
    class XdripSourceWorker(
        context: Context,
        params: WorkerParameters
    ) : LoggingWorker(context, params, Dispatchers.IO) {

        @Inject lateinit var xdripSourcePlugin: XdripSourcePlugin
        @Inject lateinit var persistenceLayer: PersistenceLayer
        @Inject lateinit var preferences: Preferences
        @Inject lateinit var dateUtil: DateUtil
        @Inject lateinit var dataWorkerStorage: DataWorkerStorage

        fun getSensorStartTime(bundle: Bundle): Long? {
            val now = dateUtil.now()
            var sensorStartTime: Long? = if (preferences.get(BooleanKey.BgSourceCreateSensorChange)) {
                bundle.getLong(Intents.EXTRA_SENSOR_STARTED_AT, 0)
            } else {
                null
            }
            // check start time validity
            sensorStartTime?.let {
                if (abs(it - now) > T.months(1).msecs() || it > now) sensorStartTime = null
            }
            return sensorStartTime
        }

        private fun resolveTrendArrow(bundle: Bundle): TrendArrow {
            val rawSlope = bundle.getString(Intents.EXTRA_BG_SLOPE_NAME)
                ?: bundle.getString("com.eveningoutpost.dexdrip.Extras.BgSlopeName")
                ?: bundle.getString("com.eveningoutpost.dexdrip.Extras.Direction")
                ?: bundle.getString("slopeName")
                ?: bundle.getString("direction")
                ?: bundle.getString("trend")
                ?: bundle.get(Intents.EXTRA_BG_SLOPE_NAME)?.toString()
                ?: bundle.get("com.eveningoutpost.dexdrip.Extras.BgSlopeName")?.toString()
                ?: ""

            val cleaned = rawSlope.lowercase().trim()
            if (cleaned.isNotEmpty() && cleaned != "none" && cleaned != "not computable") {
                val fromName = when (cleaned) {
                    "flat", "rightarrow", "→", "stable", "4" -> TrendArrow.FLAT
                    "singleup", "uparrow", "↑", "rising", "2" -> TrendArrow.SINGLE_UP
                    "doubleup", "uparrowuparrow", "↑↑", "fastrising", "1" -> TrendArrow.DOUBLE_UP
                    "fortyfiveup", "sentryup", "↗", "slightrise", "3" -> TrendArrow.FORTY_FIVE_UP
                    "singledown", "downarrow", "↓", "falling", "6" -> TrendArrow.SINGLE_DOWN
                    "doubledown", "downarrowdownarrow", "↓↓", "fastfalling", "7" -> TrendArrow.DOUBLE_DOWN
                    "fortyfivedown", "sentrydown", "↘", "slightfall", "5" -> TrendArrow.FORTY_FIVE_DOWN
                    else -> TrendArrow.fromString(rawSlope)
                }
                if (fromName != TrendArrow.NONE) {
                    return fromName
                }
            }

            // 数値スロープの取得（xDrip+標準のBgSlopeは mg/dL/ms 単位のため、微小値の場合は60000倍して mg/dL/min に換算）
            val rawSlopeNum = when {
                bundle.containsKey(Intents.EXTRA_BG_SLOPE) -> bundle.get(Intents.EXTRA_BG_SLOPE)?.toString()?.toDoubleOrNull() ?: Double.NaN
                bundle.containsKey("com.eveningoutpost.dexdrip.Extras.BgSlope") -> bundle.get("com.eveningoutpost.dexdrip.Extras.BgSlope")?.toString()?.toDoubleOrNull() ?: Double.NaN
                bundle.containsKey("slope") -> bundle.get("slope")?.toString()?.toDoubleOrNull() ?: Double.NaN
                else -> Double.NaN
            }

            if (!rawSlopeNum.isNaN() && rawSlopeNum != 0.0) {
                val slopeByMinute = if (abs(rawSlopeNum) < 0.05) rawSlopeNum * 60000.0 else rawSlopeNum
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
        override suspend fun doWorkAndLog(): Result {
            var ret = Result.success()

            val bundle = dataWorkerStorage.pickupBundle(inputData.getLong(DataWorkerStorage.STORE_KEY, -1))
            if (bundle == null) {
                return Result.failure(workDataOf("Error" to "missing input data"))
            }

            val trendArrow = resolveTrendArrow(bundle)

            val rawTimestamp = bundle.getLong(Intents.EXTRA_TIMESTAMP, 0L)
            val validTimestamp = if (rawTimestamp > 0L) rawTimestamp else dateUtil.now()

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

            val glucoseValues = mutableListOf<GV>()
            if (bgEstimate > 0.0) {
                glucoseValues += GV(
                    timestamp = validTimestamp,
                    value = round(bgEstimate),
                    raw = round(rawValue),
                    noise = null,
                    trendArrow = trendArrow,
                    sourceSensor = SourceSensor.fromString(sourceStr)
                )
            }
            
            val newSensorStartTime = getSensorStartTime(bundle)
            val lastTherapyEvent = persistenceLayer.getLastTherapyRecordUpToNow(TE.Type.SENSOR_CHANGE)
            val lastStoredSensorStartTime = lastTherapyEvent?.timestamp
            val finalSensorStartTime = when {
                lastStoredSensorStartTime != null && newSensorStartTime != null &&
                    abs(newSensorStartTime - lastStoredSensorStartTime) <= 300_000 -> null
                lastStoredSensorStartTime != null && newSensorStartTime != null &&
                    newSensorStartTime < lastStoredSensorStartTime -> null
                else -> newSensorStartTime
            }

            if (glucoseValues.isNotEmpty() && glucoseValues[0].value > 0.0) {
                persistenceLayer.insertCgmSourceData(Sources.Xdrip, glucoseValues, emptyList(), finalSensorStartTime)
                    .doOnError { ret = Result.failure(workDataOf("Error" to it.toString())) }
                    .blockingGet()
                    .also { savedValues ->
                        savedValues.all().forEach { 
                            xdripSourcePlugin.detectSource(it) 
                        }
                    }
                val dump = bundle.keySet().joinToString(", ") { k -> "$k=${bundle.get(k)}" }
                persistenceLayer.insertOrUpdateTherapyEvent(
                    TE(
                        timestamp = validTimestamp,
                        type = TE.Type.NOTE,
                        note = "xDrip: $dump",
                        glucoseUnit = app.aaps.core.data.model.GlucoseUnit.MGDL
                    )
                ).blockingGet()
                
            } else {
                return Result.failure(workDataOf("Error" to "missing glucoseValue"))
            }

            xdripSourcePlugin.sensorBatteryLevel = bundle.getInt(Intents.EXTRA_SENSOR_BATTERY, -1)
            return ret
        }
    }
}
