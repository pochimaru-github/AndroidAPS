package app.aaps.plugins.sync.wear.wearintegration

import android.content.Context
import android.graphics.Color
import app.aaps.core.data.model.BS
import app.aaps.core.data.model.GlucoseUnit
import app.aaps.core.data.plugin.PluginType
import app.aaps.core.interfaces.aps.Loop
import app.aaps.core.interfaces.configuration.Config
import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.core.interfaces.iob.IobCobCalculator
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.plugin.ActivePlugin
import app.aaps.core.interfaces.plugin.PluginBase
import app.aaps.core.interfaces.plugin.PluginDescription
import app.aaps.core.interfaces.profile.ProfileFunction
import app.aaps.core.interfaces.resources.ResourceHelper
import app.aaps.core.interfaces.rx.bus.RxBus
import app.aaps.core.interfaces.rx.events.EventMobileToWear
import app.aaps.core.interfaces.rx.weardata.EventData
import app.aaps.core.interfaces.sharedPreferences.SP
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.core.interfaces.utils.DecimalFormatter
import io.reactivex.rxjava3.core.Single
import io.reactivex.rxjava3.disposables.CompositeDisposable
import io.reactivex.rxjava3.schedulers.Schedulers
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min

@Singleton
class DataHandlerMobile @Inject constructor(
    private val context: Context,
    private val rxBus: RxBus,
    private val persistenceLayer: PersistenceLayer,
    private val iobCobCalculator: IobCobCalculator,
    private val profileFunction: ProfileFunction,
    private val activePlugin: ActivePlugin,
    private val loop: Loop,
    private val config: Config,
    private val sp: SP,
    private val dateUtil: DateUtil,
    private val decimalFormatter: DecimalFormatter,
    rh: ResourceHelper,
    aapsLogger: AAPSLogger
) : PluginBase(
    PluginDescription()
        .mainType(PluginType.SYNC),
    aapsLogger,
    rh
) {

    private val disposable = CompositeDisposable()
    private var lastSendTime = 0L

    fun resendData() {
        val now = System.currentTimeMillis()
        if (now - lastSendTime < 3000) return
        lastSendTime = now
        sendStatus()
    }

    private fun sendToWear(eventData: EventData) {
        rxBus.send(EventMobileToWear(eventData))
        try {
            val rxPath = context.getString(app.aaps.core.interfaces.R.string.path_rx_bridge)
            val payloadBytes = eventData.serialize().toByteArray()
            val nodes = com.google.android.gms.tasks.Tasks.await(
                com.google.android.gms.wearable.Wearable.getNodeClient(context).connectedNodes
            )
            for (node in nodes) {
                com.google.android.gms.wearable.Wearable.getMessageClient(context)
                    .sendMessage(node.id, rxPath, payloadBytes)
            }
        } catch (e: Exception) {
            aapsLogger.warn(LTag.WEAR, "Direct sendToWear failed: ${e.message}")
        }
    }

    private fun sendGlucoDataBroadcast(
        timestamp: Long,
        bgMgdl: Double,
        deltaMgdl: Double,
        directionName: String,
        totalIob: Double,
        bolusIob: Double,
        basalIob: Double,
        cob: Double
    ) {
        try {
            val statusJson = org.json.JSONObject().apply {
                put("timestamp", timestamp)
                put("bg", bgMgdl)
                put("delta", deltaMgdl)
                put("direction", directionName)
                put("iob", totalIob)
                put("bolusIob", bolusIob)
                put("basalIob", basalIob)
                put("cob", cob)
                put("source", "AndroidAPS-MDI")
            }.toString()

            val aapsIntent = android.content.Intent(
                "info.nightscout.androidaps.status"
            ).apply {
                putExtra("status", statusJson)
                putExtra("iob", totalIob)
                putExtra("cob", cob)
                putExtra("bg", bgMgdl)
                putExtra("delta", deltaMgdl)
                putExtra("direction", directionName)
                putExtra("timestamp", timestamp)
                addFlags(android.content.Intent.FLAG_INCLUDE_STOPPED_PACKAGES)
            }
            context.sendBroadcast(aapsIntent)
            context.sendBroadcast(
                android.content.Intent(aapsIntent)
                    .setPackage("de.michelinside.glucodatahandler")
            )

            val xdripIntent = android.content.Intent(
                "com.eveningoutpost.dexdrip.BgEstimate"
            ).apply {
                putExtra("com.eveningoutpost.dexdrip.Extras.BgEstimate", bgMgdl)
                putExtra(
                    "com.eveningoutpost.dexdrip.Extras.BgSlopeName",
                    directionName
                )
                putExtra("com.eveningoutpost.dexdrip.Extras.Time", timestamp)
                addFlags(android.content.Intent.FLAG_INCLUDE_STOPPED_PACKAGES)
            }
            context.sendBroadcast(xdripIntent)
            context.sendBroadcast(
                android.content.Intent(xdripIntent)
                    .setPackage("de.michelinside.glucodatahandler")
            )
        } catch (e: Exception) {
            aapsLogger.warn(
                LTag.WEAR,
                "GlucoDataHandler broadcast failed: ${e.message}"
            )
        }
    }

    fun sendStatus() {
        aapsLogger.debug(LTag.WEAR, "DataHandlerMobile: sendStatus called")
        disposable.add(
            Single.fromCallable {
                val now = System.currentTimeMillis()
                val units = profileFunction.getUnits()
                val isMgdl = (units == GlucoseUnit.MGDL)
                val mgdlToMmoll = 0.0555
                val mmollToMgdl = 18.0182

                val graphPrefs = context.getSharedPreferences("mdi_graph_prefs", Context.MODE_PRIVATE)
                val highMgdl: Double = graphPrefs.getFloat("tir_high_mgdl", 180f).toDouble().coerceIn(100.0, 350.0)
                val lowMgdl: Double = graphPrefs.getFloat("tir_low_mgdl", 70f).toDouble().coerceIn(40.0, 140.0)
                val highDisp: Double = if (isMgdl) highMgdl else highMgdl * mgdlToMmoll
                val lowDisp: Double = if (isMgdl) lowMgdl else lowMgdl * mgdlToMmoll

                // 1. Preferences 送信
                sendToWear(
                    EventData.Preferences(
                        timeStamp = now,
                        wearControl = true,
                        unitsMgdl = isMgdl,
                        bolusPercentage = 100,
                        maxCarbs = 150,
                        maxBolus = 20.0,
                        insulinButtonIncrement1 = 0.5,
                        insulinButtonIncrement2 = 1.0,
                        carbsButtonIncrement1 = 5,
                        carbsButtonIncrement2 = 10
                    )
                )

                // 2. 直近6時間の血糖値（GraphData & SingleBg）
                val from6h = now - 6 * 3600_000L
                val bgList = persistenceLayer.getBgReadingsDataFromTimeToTime(from6h, now, false)
                    .filter { it.value > 0.0 }
                    .sortedBy { it.timestamp }

                val graphEntries = ArrayList<EventData.SingleBg>()
                for (i in bgList.indices) {
                    val r = bgList[i]
                    val prev = if (i > 0) bgList[i - 1] else null
                    val mgdl: Double = if (isMgdl) r.value else r.value * mmollToMgdl
                    val dispVal: Double = r.value
                    val sgvStr = if (isMgdl) String.format(Locale.US, "%.0f", dispVal) else String.format(Locale.US, "%.1f", dispVal)
                    val deltaMg: Double? = if (prev != null) {
                        val pMg: Double = if (isMgdl) prev.value else prev.value * mmollToMgdl
                        mgdl - pMg
                    } else null
                    val deltaStr = if (deltaMg != null) {
                        val dDisp: Double = if (isMgdl) deltaMg else deltaMg * mgdlToMmoll
                        val sign = if (dDisp >= 0.0) "+" else ""
                        if (isMgdl) String.format(Locale.US, "%s%.0f", sign, dDisp) else String.format(Locale.US, "%s%.1f", sign, dDisp)
                    } else "--"
                    val col = when {
                        mgdl > highMgdl -> Color.parseColor("#FF9800")
                        mgdl < lowMgdl  -> Color.parseColor("#F44336")
                        else            -> Color.parseColor("#FFFFFF")
                    }
                    val arrowIcon = when (r.trendArrow.name) {
                        "TRIPLE_UP", "DOUBLE_UP" -> "⇈"
                        "SINGLE_UP"              -> "↑"
                        "FORTY_FIVE_UP"          -> "↗"
                        "FORTY_FIVE_DOWN"        -> "↘"
                        "SINGLE_DOWN"            -> "↓"
                        "DOUBLE_DOWN", "TRIPLE_DOWN" -> "⇊"
                        else                     -> "→"
                    }
                    graphEntries.add(
                        EventData.SingleBg(
                            dataset = 1,
                            timeStamp = r.timestamp,
                            sgvString = sgvStr,
                            glucoseUnits = if (isMgdl) "mg/dL" else "mmol/L",
                            slopeArrow = arrowIcon,
                            delta = deltaStr,
                            deltaDetailed = deltaStr,
                            avgDelta = deltaStr,
                            avgDeltaDetailed = deltaStr,
                            sgvLevel = when {
                                mgdl > highMgdl -> 1L
                                mgdl < lowMgdl  -> -1L
                                else            -> 0L
                            },
                            sgv = dispVal,
                            high = highDisp,
                            low = lowDisp,
                            color = col,
                            deltaMgdl = deltaMg,
                            avgDeltaMgdl = deltaMg,
                            id = (r.timestamp / 1000L).toInt()
                        )
                    )
                }
                if (graphEntries.isNotEmpty()) {
                    sendToWear(EventData.GraphData(graphEntries))
                    sendToWear(graphEntries.last())
                }

                // 3. MDI IOB（追加型・持効型）＆ COB ＆ Status 送信
                val from48h = now - 48 * 3600_000L
                val rawBoluses: Any? = persistenceLayer.getBolusesFromTimeToTime(from48h, now, true)
                val boluses: List<BS> = when (rawBoluses) {
                    is List<*> -> rawBoluses.filterIsInstance<BS>()
                    is Single<*> -> (rawBoluses.blockingGet() as? List<*>)?.filterIsInstance<BS>() ?: emptyList()
                    else -> emptyList()
                }
                val carbs = persistenceLayer.getCarbsFromTimeToTimeExpanded(from48h, now, true)
                fun calcInsulinIob(dose: Double, elapsedMin: Double, diaMin: Double, peakMin: Double): Double {
                    if (elapsedMin < 0.0 || elapsedMin >= diaMin || dose <= 0.0) return 0.0
                    val tau = peakMin * (1.0 - peakMin / diaMin) / (1.0 - 2.0 * peakMin / diaMin)
                    val a = 2.0 * tau / diaMin
                    val s = 1.0 / (1.0 - a + (1.0 + a) * exp(-diaMin / tau))
                    val iobFrac = 1.0 - s * (1.0 - a) * ((elapsedMin * elapsedMin / (tau * diaMin * (1.0 - a)) - elapsedMin / tau - 1.0) * exp(-elapsedMin / tau) + 1.0)
                    return dose * max(0.0, min(1.0, iobFrac))
                }

                var bolusIob = 0.0
                var basalIob = 0.0
                for (b in boluses) {
                    if (!b.isValid || b.amount <= 0.0) continue
                    val elapsedMin = (now - b.timestamp) / 60_000.0
                    val notes = b.notes ?: ""
                    when {
                        notes.contains("Lantus", ignoreCase = true) -> {
                            val remain = max(0.0, 1.0 - elapsedMin / (24.0 * 60.0))
                            basalIob += b.amount * remain
                        }
                        notes.contains("Tresiba", ignoreCase = true) -> {
                            val remain = max(0.0, 1.0 - elapsedMin / (42.0 * 60.0))
                            basalIob += b.amount * remain
                        }
                        notes.contains("Regular", ignoreCase = true) || notes.contains("Humulin", ignoreCase = true) -> {
                            bolusIob += calcInsulinIob(b.amount, elapsedMin, 360.0, 120.0)
                        }
                        notes.contains("Rapid", ignoreCase = true) && !notes.contains("Ultra", ignoreCase = true) -> {
                            bolusIob += calcInsulinIob(b.amount, elapsedMin, 240.0, 75.0)
                        }
                        else -> {
                            bolusIob += calcInsulinIob(b.amount, elapsedMin, 210.0, 55.0)
                        }
                    }
                }
                val totalIob = bolusIob + basalIob
                val cobInfo = iobCobCalculator.getCobInfo("DataHandlerMobile")
                val cobVal = cobInfo.displayCob ?: 0.0
                val profile = profileFunction.getProfile()
                val curBasal = profile?.getBasal() ?: 0.0

                val iobSumStr = "${decimalFormatter.to2Decimal(totalIob)}U"
                val iobDetailStr = "(B:${decimalFormatter.to1Decimal(bolusIob)} / Ba:${decimalFormatter.to1Decimal(basalIob)})"
                val cobStr = "${decimalFormatter.to0Decimal(cobVal)}g"
                val basalStr = "${decimalFormatter.to2Decimal(curBasal)}U/h"

                sendToWear(
                    EventData.Status(
                        dataset = 1,
                        externalStatus = "MDI Mode",
                        iobSum = iobSumStr,
                        iobDetail = iobDetailStr,
                        cob = cobStr,
                        currentBasal = basalStr,
                        battery = "--",
                        rigBattery = "--",
                        openApsStatus = -1L,
                        bgi = "--",
                        batteryLevel = 100,
                        patientName = "",
                        tempTarget = "",
                        tempTargetLevel = 0,
                        reservoirString = "MDI",
                        reservoir = 0.0,
                        reservoirLevel = 100
                    )
                )

                // 4. 直近6時間の TreatmentData（ボーラス・カーボ）送信
                val treatList = ArrayList<EventData.TreatmentData.Treatment>()
                for (b in boluses) {
                    if (!b.isValid || b.timestamp < from6h || b.amount <= 0.0) continue
                    val notes = b.notes ?: ""
                    val isBasal = notes.contains("Lantus", ignoreCase = true) || notes.contains("Tresiba", ignoreCase = true)
                    if (!isBasal) {
                        treatList.add(
                            EventData.TreatmentData.Treatment(
                                date = b.timestamp,
                                bolus = b.amount,
                                carbs = 0.0,
                                isSMB = false,
                                isValid = true
                            )
                        )
                    }
                }
                for (cItem in carbs) {
                    if (!cItem.isValid || cItem.timestamp < from6h || cItem.amount <= 0.0) continue
                    treatList.add(
                        EventData.TreatmentData.Treatment(
                            date = cItem.timestamp,
                            bolus = 0.0,
                            carbs = cItem.amount,
                            isSMB = false,
                            isValid = true
                        )
                    )
                }
                sendToWear(
                    EventData.TreatmentData(
                        temps = ArrayList(),
                        basals = ArrayList(),
                        boluses = treatList,
                        predictions = ArrayList()
                    )
                )

                // 5. GlucoDataHandler へ最新血糖値・MDI IOB・COB を直接送信
                val latestEntry = graphEntries.lastOrNull()
                val latestRaw = bgList.lastOrNull()
                if (latestEntry != null && latestRaw != null) {
                    val latestMgdl = if (isMgdl) {
                        latestRaw.value
                    } else {
                        latestRaw.value * mmollToMgdl
                    }
                    sendGlucoDataBroadcast(
                        timestamp = latestRaw.timestamp,
                        bgMgdl = latestMgdl,
                        deltaMgdl = latestEntry.deltaMgdl ?: 0.0,
                        directionName = latestRaw.trendArrow.name,
                        totalIob = totalIob,
                        bolusIob = bolusIob,
                        basalIob = basalIob,
                        cob = cobVal
                    )
                }

                // 6. スマホホーム画面ウィジェット用スナップショット保存＆即時更新
                saveWidgetSnapshotAndNotify(
                    now = now,
                    latest = latestEntry,
                    iobSum = iobSumStr,
                    iobDetail = iobDetailStr,
                    cob = cobStr,
                    highVal = highDisp,
                    lowVal = lowDisp,
                    points = graphEntries,
                    treatments = treatList
                )
            }
            .subscribeOn(Schedulers.io())
            .subscribe(
                { aapsLogger.debug(LTag.WEAR, "DataHandlerMobile: sent MDI status & treatments to Wear") },
                { e -> aapsLogger.warn(LTag.WEAR, "DataHandlerMobile error: ${e.message}") }
            )
        )
    }

    private fun saveWidgetSnapshotAndNotify(
        now: Long,
        latest: EventData.SingleBg?,
        iobSum: String,
        iobDetail: String,
        cob: String,
        highVal: Double,
        lowVal: Double,
        points: List<EventData.SingleBg>,
        treatments: List<EventData.TreatmentData.Treatment>
    ) {
        try {
            val ptsArr = org.json.JSONArray()
            for (p in points) {
                ptsArr.put(org.json.JSONObject().apply {
                    put("t", p.timeStamp)
                    put("v", p.sgv)
                    put("c", p.color)
                })
            }
            val trArr = org.json.JSONArray()
            for (t in treatments) {
                trArr.put(org.json.JSONObject().apply {
                    put("t", t.date)
                    put("b", t.bolus)
                    put("c", t.carbs)
                })
            }
            context.getSharedPreferences("mdi_home_widget_prefs", Context.MODE_PRIVATE)
                .edit()
                .putLong("updated_at", now)
                .putString("sgv", latest?.sgvString ?: "---")
                .putString("arrow", latest?.slopeArrow ?: "→")
                .putString("delta", latest?.delta ?: "--")
                .putInt("color", latest?.color ?: Color.WHITE)
                .putLong("bg_ts", latest?.timeStamp ?: 0L)
                .putString("iob_sum", iobSum)
                .putString("iob_detail", iobDetail)
                .putString("cob", cob)
                .putFloat("high", highVal.toFloat())
                .putFloat("low", lowVal.toFloat())
                .putString("points_json", ptsArr.toString())
                .putString("treats_json", trArr.toString())
                .apply()

            val intent = android.content.Intent("app.aaps.ACTION_UPDATE_MDI_WIDGET").apply {
                setPackage(context.packageName)
            }
            context.sendBroadcast(intent)
        } catch (e: Exception) {
            aapsLogger.warn(LTag.WEAR, "saveWidgetSnapshotAndNotify failed: ${e.message}")
        }
    }

    fun sendTreatments() {
        resendData()
    }

    fun onCleanUp() {
        disposable.clear()
    }
}
