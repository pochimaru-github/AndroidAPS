package app.aaps.plugins.source

import android.annotation.SuppressLint
import android.content.Intent
import androidx.work.Data
import androidx.work.workDataOf
import app.aaps.core.database.entities.GV
import app.aaps.core.database.entities.TE
import app.aaps.core.database.entities.Sources
import app.aaps.core.database.entities.SourceSensor
import app.aaps.core.database.enums.TrendArrow
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.receivers.Intents
import java.util.UUID
import kotlin.math.abs
import kotlin.math.round

// （中略：クラス定義および既存のプロパティ・メソッド）

        @SuppressLint("CheckResult")
        override suspend fun doWorkAndLog(): Result {
            var ret = Result.success()

            val bundle = dataWorkerStorage.pickupBundle(inputData.getLong(DataWorkerStorage.STORE_KEY, -1))
            if (bundle == null) {
                return Result.failure(workDataOf("Error" to "missing input data"))
            }

            val rawSlope = bundle.getString(Intents.EXTRA_BG_SLOPE_NAME)
                ?: bundle.getString("slopeName")
                ?: bundle.getString("direction")
                ?: bundle.getString("slope")
                ?: bundle.get(Intents.EXTRA_BG_SLOPE_NAME)?.toString()
                ?: ""

            val trendArrow = when (rawSlope.lowercase().trim()) {
                "flat", "rightarrow", "→", "stable" -> TrendArrow.FLAT
                "singleup", "uparrow", "↑", "rising" -> TrendArrow.SINGLE_UP
                "doubleup", "uparrowuparrow", "↑↑", "fastrising" -> TrendArrow.DOUBLE_UP
                "fortyfiveup", "sentryup", "↗", "slightrise" -> TrendArrow.FORTY_FIVE_UP
                "singledown", "downarrow", "↓", "falling" -> TrendArrow.SINGLE_DOWN
                "doubledown", "downarrowdownarrow", "↓↓", "fastfalling" -> TrendArrow.DOUBLE_DOWN
                "fortyfivedown", "sentrydown", "↘", "slightfall" -> TrendArrow.FORTY_FIVE_DOWN
                else -> TrendArrow.fromString(rawSlope)
            }

            val correctedTimestamp = dateUtil.now()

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
                    timestamp = correctedTimestamp,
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
                        savedValues.all().forEach { saved ->
                            xdripSourcePlugin.detectSource(saved)
                        }
                    }

                // プラグイン側の最新値キャッシュやステータスを直接更新して即時反映を強制する
                try {
                    glucoseValues.firstOrNull()?.let { latest ->
                        xdripSourcePlugin.lastBg = latest
                        xdripSourcePlugin.lastTrend = latest.trendArrow
                        xdripSourcePlugin.lastTimestamp = latest.timestamp
                    }
                } catch (e: Exception) {
                    // ignore
                }

            } else {
                return Result.failure(workDataOf("Error" to "missing glucoseValue"))
            }

            xdripSourcePlugin.sensorBatteryLevel = bundle.getInt(Intents.EXTRA_SENSOR_BATTERY, -1)
            return ret
        }
