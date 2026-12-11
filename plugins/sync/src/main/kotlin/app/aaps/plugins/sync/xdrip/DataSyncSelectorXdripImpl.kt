package app.aaps.plugins.source.xdrip

import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.sharedPreferences.SP
import app.aaps.core.interfaces.sync.DataSyncSelector
import app.aaps.core.interfaces.sync.Xdrip
import app.aaps.core.interfaces.utils.T
import app.aaps.core.main.extensions.fromConstant
import app.aaps.plugins.source.R
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class DataSyncSelectorXdripImpl @Inject constructor(
    private val aapsLogger: AAPSLogger,
    private val sp: SP,
    private val xdripPlugin: Xdrip
) : DataSyncSelectorXdrip {

    private var bolusLastId: Long = 0
    private var carbsLastId: Long = 0
    private var temporaryBasalLastId: Long = 0

    private var bolusQueue = mutableListOf<DataSyncSelector.PairBolus>()
    private var carbsQueue = mutableListOf<DataSyncSelector.PairCarbs>()
    private var temporaryBasalQueue = mutableListOf<DataSyncSelector.PairTemporaryBasal>()

    override fun resetToNextFullSync() {
        bolusLastId = 0
        carbsLastId = 0
        temporaryBasalLastId = 0
    }

    override suspend fun doUpload() {
        if (!xdripPlugin.isxdripInstalled()) {
            aapsLogger.debug(LTag.XDRIP, "doUpload xDrip+ not installed -> skip")
            return
        }

        val uploadStart = System.currentTimeMillis() - T.hours(24).msecs()
        val boluses = bolusQueue.filter { it.value.timestamp >= uploadStart }
        val carbs = carbsQueue.filter { it.value.timestamp >= uploadStart }
        val tempBasals = temporaryBasalQueue.filter { it.value.timestamp >= uploadStart }

        if (boluses.isNotEmpty() || carbs.isNotEmpty() || tempBasals.isNotEmpty()) {
            aapsLogger.debug(LTag.XDRIP, "doUpload sending boluses=${boluses.size}, carbs=${carbs.size}, tempBasals=${tempBasals.size}")
            if (xdripPlugin.sendTreatments(boluses, carbs, tempBasals)) {
                bolusQueue.clear()
                carbsQueue.clear()
                temporaryBasalQueue.clear()
            }
        }
    }

    override fun addToQueue(bolus: DataSyncSelector.PairBolus) {
        if (!sp.getBoolean(R.string.key_xdrip_send_treatments, true)) return
        bolusQueue.removeAll { it.value.id == bolus.value.id }
        bolusQueue.add(bolus)
        if (bolus.id > bolusLastId) bolusLastId = bolus.id
    }

    override fun addToQueue(carbs: DataSyncSelector.PairCarbs) {
        if (!sp.getBoolean(R.string.key_xdrip_send_treatments, true)) return
        carbsQueue.removeAll { it.value.id == carbs.value.id }
        carbsQueue.add(carbs)
        if (carbs.id > carbsLastId) carbsLastId = carbs.id
    }

    override fun addToQueue(temporaryBasal: DataSyncSelector.PairTemporaryBasal) {
        if (!sp.getBoolean(R.string.key_xdrip_send_treatments, true)) return
        temporaryBasalQueue.removeAll { it.value.id == temporaryBasal.value.id }
        temporaryBasalQueue.add(temporaryBasal)
        if (temporaryBasal.id > temporaryBasalLastId) temporaryBasalLastId = temporaryBasal.id
    }

    override fun bolusLastId(): Long = bolusLastId
    override fun carbsLastId(): Long = carbsLastId
    override fun temporaryBasalLastId(): Long = temporaryBasalLastId
}
