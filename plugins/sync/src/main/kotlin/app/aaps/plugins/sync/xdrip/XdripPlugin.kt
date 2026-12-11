package app.aaps.plugins.source

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import app.aaps.core.data.model.Bolus
import app.aaps.core.data.model.Carbs
import app.aaps.core.data.model.TemporaryBasal
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.plugin.PluginBase
import app.aaps.core.interfaces.plugin.PluginDescription
import app.aaps.core.interfaces.plugin.PluginType
import app.aaps.core.interfaces.resources.ResourceHelper
import app.aaps.core.interfaces.sharedPreferences.SP
import app.aaps.core.interfaces.source.BgSource
import app.aaps.core.interfaces.source.XdripSource
import app.aaps.core.interfaces.sync.DataSyncSelector
import app.aaps.core.interfaces.sync.Xdrip
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.core.interfaces.utils.T
import app.aaps.plugins.source.R
import app.aaps.plugins.source.extensions.putDoubleIfNotZero
import app.aaps.plugins.source.xdrip.XdripFragment
import dagger.android.HasAndroidInjector
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class XdripPlugin @Inject constructor(
    injector: HasAndroidInjector,
    rh: ResourceHelper,
    private val sp: SP,
    private val context: Context,
    private val dateUtil: DateUtil,
    private val dataSyncSelectorXdrip: DataSyncSelectorXdrip
) : PluginBase(
    PluginDescription()
        .mainType(PluginType.BGSOURCE)
        .fragmentClass(XdripFragment::class.java.name)
        .alwaysVisible(false)
        .alwaysEnabled(false)
        .showInList(true)
        .pluginIcon(app.aaps.core.ui.R.drawable.ic_generic_cgm)
        .pluginName(R.string.xdrip)
        .shortName(R.string.xdrip_short)
        .preferencesId(R.xml.pref_xdrip)
        .description(R.string.description_source_xdrip)
        .enableByDefault(false),
    injector, rh, sp
), BgSource, XdripSource, Xdrip {

    override val dataSyncSelector: DataSyncSelector
        get() = dataSyncSelectorXdrip

    companion object {
        const val ACTION_NEW_TREATMENT = "com.eveningoutpost.dexdrip.NewTreatment"
        const val ACTION_DELETE_TREATMENT = "com.eveningoutpost.dexdrip.DeleteTreatment"
        private const val XDRIP_PACKAGE = "com.eveningoutpost.dexdrip"
    }

    override fun isxdripInstalled(): Boolean =
        try {
            @Suppress("DEPRECATION")
            context.packageManager.getPackageInfo(XDRIP_PACKAGE, PackageManager.GET_ACTIVITIES)
            true
        } catch (_: PackageManager.NameNotFoundException) {
            false
        }

    private fun resolveXdripInsulinName(bolus: Bolus): String {
        val raw = (bolus.icfg?.insulinName ?: bolus.notes ?: "").trim()
        return when {
            raw.contains("Ultra-Rapid", ignoreCase = true) || raw.contains("Fiasp", ignoreCase = true) -> "Fiasp"
            raw.contains("Regular", ignoreCase = true) || raw.contains("Actrapid", ignoreCase = true) -> "Actrapid"
            raw.contains("Rapid", ignoreCase = true) || raw.contains("Novorapid", ignoreCase = true) -> "Novorapid"
            raw.isNotEmpty() -> raw
            else -> "Novorapid"
        }
    }

    override fun sendTreatments(
        boluses: List<DataSyncSelector.PairBolus>,
        carbs: List<DataSyncSelector.PairCarbs>,
        tempBasals: List<DataSyncSelector.PairTemporaryBasal>
    ): Boolean {
        if (boluses.isEmpty() && carbs.isEmpty() && tempBasals.isEmpty()) return true
        val array = JSONArray()

        // 同一タイムスタンプの複数インスリン種別が xDrip+ 側で重複統合されないよう 60秒(60,000ms) ずつずらして送信
        val tsOffsetMap = mutableMapOf<Long, Int>()
        for (pair in boluses) {
            val b = pair.value
            if (!b.isValid || b.amount == 0.0) continue
            val count = tsOffsetMap.getOrDefault(b.timestamp, 0)
            tsOffsetMap[b.timestamp] = count + 1
            val shiftedTs = b.timestamp + (count * 60_000L)
            val insulinLabel = resolveXdripInsulinName(b)
            val uniqueKey = "${b.id}_${insulinLabel}_$shiftedTs"

            try {
                val json = JSONObject().apply {
                    put("_id", uniqueKey)
                    put("uuid", uniqueKey)
                    put("eventType", "Correction Bolus")
                    put("timestamp", shiftedTs)
                    put("created_at", dateUtil.toISOString(shiftedTs))
                    put("insulin", b.amount)
                    put("insulinName", insulinLabel)
                    put("insulinType", insulinLabel)
                    put("notes", insulinLabel)
                    put("enteredBy", "AndroidAPS")
                }
                array.put(json)
            } catch (e: JSONException) {
                aapsLogger.error(LTag.XDRIP, "Unhandled exception building bolus JSON", e)
            }
        }

        for (pair in carbs) {
            val c = pair.value
            if (!c.isValid || c.amount == 0.0) continue
            try {
                val json = JSONObject().apply {
                    put("_id", "carbs_${c.id}_${c.timestamp}")
                    put("uuid", "carbs_${c.id}_${c.timestamp}")
                    put("eventType", "Carb Correction")
                    put("timestamp", c.timestamp)
                    put("created_at", dateUtil.toISOString(c.timestamp))
                    put("carbs", c.amount)
                    putDoubleIfNotZero("duration", c.duration.toDouble())
                    if (!c.notes.isNullOrEmpty()) put("notes", c.notes)
                    put("enteredBy", "AndroidAPS")
                }
                array.put(json)
            } catch (e: JSONException) {
                aapsLogger.error(LTag.XDRIP, "Unhandled exception building carbs JSON", e)
            }
        }

        for (pair in tempBasals) {
            val t = pair.value
            if (!t.isValid) continue
            try {
                val json = JSONObject().apply {
                    put("_id", "tbr_${t.id}_${t.timestamp}")
                    put("uuid", "tbr_${t.id}_${t.timestamp}")
                    put("eventType", "Temp Basal")
                    put("timestamp", t.timestamp)
                    put("created_at", dateUtil.toISOString(t.timestamp))
                    put("duration", T.msecs(t.duration).mins())
                    if (t.isAbsolute) {
                        put("absolute", t.rate)
                    } else {
                        put("percent", t.rate - 100)
                    }
                    put("enteredBy", "AndroidAPS")
                }
                array.put(json)
            } catch (e: JSONException) {
                aapsLogger.error(LTag.XDRIP, "Unhandled exception building tempBasal JSON", e)
            }
        }

        if (array.length() == 0) return true

        val payload = array.toString()
        aapsLogger.debug(LTag.XDRIP, "Sending ${array.length()} treatments to xDrip+: $payload")

        val bundle = Bundle().apply {
            putString("treatments", payload)
        }
        val intent = Intent(ACTION_NEW_TREATMENT).apply {
            putExtras(bundle)
            addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES)
            if (isxdripInstalled()) {
                setPackage(XDRIP_PACKAGE)
            }
        }
        context.sendBroadcast(intent)
        return true
    }

    override fun deleteTreatment(bolus: Bolus) {
        val insulinLabel = resolveXdripInsulinName(bolus)
        val json = JSONObject()
        try {
            json.put("_id", "${bolus.id}_${insulinLabel}_${bolus.timestamp}")
            json.put("timestamp", bolus.timestamp)
            json.put("created_at", dateUtil.toISOString(bolus.timestamp))
            json.put("insulin", bolus.amount)
            json.put("insulinName", insulinLabel)
            json.put("enteredBy", "AndroidAPS")
        } catch (e: JSONException) {
            aapsLogger.error(LTag.XDRIP, "Unhandled exception deleting bolus", e)
        }
        val bundle = Bundle().apply {
            putString("treatment", json.toString())
        }
        val intent = Intent(ACTION_DELETE_TREATMENT).apply {
            putExtras(bundle)
            addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES)
            if (isxdripInstalled()) {
                setPackage(XDRIP_PACKAGE)
            }
        }
        context.sendBroadcast(intent)
    }

    override fun deleteTreatment(carbs: Carbs) {
        val json = JSONObject()
        try {
            json.put("_id", "carbs_${carbs.id}_${carbs.timestamp}")
            json.put("timestamp", carbs.timestamp)
            json.put("created_at", dateUtil.toISOString(carbs.timestamp))
            json.put("carbs", carbs.amount)
            json.put("enteredBy", "AndroidAPS")
        } catch (e: JSONException) {
            aapsLogger.error(LTag.XDRIP, "Unhandled exception deleting carbs", e)
        }
        val bundle = Bundle().apply {
            putString("treatment", json.toString())
        }
        val intent = Intent(ACTION_DELETE_TREATMENT).apply {
            putExtras(bundle)
            addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES)
            if (isxdripInstalled()) {
                setPackage(XDRIP_PACKAGE)
            }
        }
        context.sendBroadcast(intent)
    }

    override fun deleteTreatment(tempBasal: TemporaryBasal) {
        val json = JSONObject()
        try {
            json.put("_id", "tbr_${tempBasal.id}_${tempBasal.timestamp}")
            json.put("timestamp", tempBasal.timestamp)
            json.put("created_at", dateUtil.toISOString(tempBasal.timestamp))
            json.put("enteredBy", "AndroidAPS")
        } catch (e: JSONException) {
            aapsLogger.error(LTag.XDRIP, "Unhandled exception deleting tempBasal", e)
        }
        val bundle = Bundle().apply {
            putString("treatment", json.toString())
        }
        val intent = Intent(ACTION_DELETE_TREATMENT).apply {
            putExtras(bundle)
            addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES)
            if (isxdripInstalled()) {
                setPackage(XDRIP_PACKAGE)
            }
        }
        context.sendBroadcast(intent)
    }
}
