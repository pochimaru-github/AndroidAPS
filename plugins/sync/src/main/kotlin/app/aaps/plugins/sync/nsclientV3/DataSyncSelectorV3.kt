package app.aaps.plugins.sync.nsclientV3

import androidx.annotation.OpenForTesting
import app.aaps.core.interfaces.configuration.Config
import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.nsclient.StoreDataForDb
import app.aaps.core.interfaces.plugin.ActivePlugin
import app.aaps.core.interfaces.profile.ProfileFunction
import app.aaps.core.interfaces.rx.bus.RxBus
import app.aaps.core.interfaces.source.NSClientSource
import app.aaps.core.interfaces.sync.DataSyncSelector
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.core.keys.BooleanKey
import app.aaps.core.keys.LongNonKey
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.core.utils.JsonHelper
import app.aaps.plugins.sync.nsShared.events.EventNSClientUpdateGuiQueue
import app.aaps.plugins.sync.nsShared.events.EventNSClientUpdateGuiStatus
import app.aaps.plugins.sync.nsShared.extensions.onlyNsIdAdded
import app.aaps.plugins.sync.nsclientV3.keys.NsclientBooleanKey
import app.aaps.plugins.sync.nsclientV3.keys.NsclientLongKey
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class DataSyncSelectorV3 @Inject constructor(
    private val preferences: Preferences,
    private val aapsLogger: AAPSLogger,
    private val dateUtil: DateUtil,
    private val profileFunction: ProfileFunction,
    private val activePlugin: ActivePlugin,
    private val persistenceLayer: PersistenceLayer,
    private val rxBus: RxBus,
    private val storeDataForDb: StoreDataForDb,
    private val config: Config
) : DataSyncSelector {

    data class QueueCounter(
        var bolusesRemaining: Long = -1L,
        var carbsRemaining: Long = -1L,
        var bcrRemaining: Long = -1L,
        var ttsRemaining: Long = -1L,
// NSCv3 doesn't support food update
//        var foodsRemaining: Long = -1L,
        var gvsRemaining: Long = -1L,
        var tesRemaining: Long = -1L,
        var dssRemaining: Long = -1L,
        var tbrsRemaining: Long = -1L,
        var ebsRemaining: Long = -1L,
        var pssRemaining: Long = -1L,
        var epssRemaining: Long = -1L,
        var rmsRemaining: Long = -1L
    ) {

        fun size(): Long =
            bolusesRemaining +
                carbsRemaining +
                bcrRemaining +
                ttsRemaining +
// NSCv3 doesn't support food update
//                foodsRemaining +
                gvsRemaining +
                tesRemaining +
                dssRemaining +
                tbrsRemaining +
                ebsRemaining +
                pssRemaining +
                epssRemaining +
                rmsRemaining
    }

private val queueCounter = QueueCounter()
private val bolusSyncMutex = kotlinx.coroutines.sync.Mutex()
    private val uploadedMixTags = java.util.Collections.synchronizedSet(HashSet<String>())
    private val mixNsIdMap = java.util.concurrent.ConcurrentHashMap<String, String>()
    private val deletedBolusIds = java.util.Collections.synchronizedSet(HashSet<Long>())
    private val deletedTherapyEventIds = java.util.Collections.synchronizedSet(HashSet<Long>())
    private val isPaused get() = preferences.get(NsclientBooleanKey.NsPaused)

    private fun mdiPrefsNode(): java.util.prefs.Preferences =
        java.util.prefs.Preferences.userRoot().node("aaps_mdi_ns_sync")

    private fun isBolusDeletedPersisted(id: Long): Boolean {
        if (deletedBolusIds.contains(id)) return true
        val saved = mdiPrefsNode().get("del_bolus_ids", "").split(",").filter { it.isNotEmpty() }
        if (saved.contains(id.toString())) {
            deletedBolusIds.add(id)
            return true
        }
        return false
    }

    private fun markBolusDeletedPersisted(id: Long) {
        deletedBolusIds.add(id)
        val node = mdiPrefsNode()
        val next = node.get("del_bolus_ids", "").split(",").filter { it.isNotEmpty() }.toMutableSet()
        next.add(id.toString())
        node.put("del_bolus_ids", next.toList().takeLast(200).joinToString(","))
        try { node.flush() } catch (_: Exception) {}
    }

    private fun buildTeSignature(te: app.aaps.core.data.model.TE): String {
        val minBucket = te.timestamp / 60_000L
        val cleanNote = (te.note ?: "").replace(Regex("""\s*[:：]\s*"""), " ").trim().lowercase()
        return "${minBucket}_$cleanNote"
    }

    private fun isTherapyEventDeletedPersisted(id: Long, te: app.aaps.core.data.model.TE? = null): Boolean {
        if (deletedTherapyEventIds.contains(id)) return true
        val node = mdiPrefsNode()
        val saved = node.get("del_te_ids", "").split(",").filter { it.isNotEmpty() }
        if (saved.contains(id.toString())) {
            deletedTherapyEventIds.add(id)
            return true
        }
        if (te != null) {
            val sig = buildTeSignature(te)
            val savedSigs = node.get("del_te_sigs", "").split("|").filter { it.isNotEmpty() }
            if (savedSigs.contains(sig)) {
                deletedTherapyEventIds.add(id)
                return true
            }
        }
        return false
    }

    private fun markTherapyEventDeletedPersisted(id: Long, te: app.aaps.core.data.model.TE? = null) {
        deletedTherapyEventIds.add(id)
        val node = mdiPrefsNode()
        val next = node.get("del_te_ids", "").split(",").filter { it.isNotEmpty() }.toMutableSet()
        next.add(id.toString())
        node.put("del_te_ids", next.toList().takeLast(200).joinToString(","))
        if (te != null) {
            val nextSigs = node.get("del_te_sigs", "").split("|").filter { it.isNotEmpty() }.toMutableSet()
            nextSigs.add(buildTeSignature(te))
            node.put("del_te_sigs", nextSigs.toList().takeLast(200).joinToString("|"))
        }
        try { node.flush() } catch (_: Exception) {}
    }

  override fun queueSize(): Long = queueCounter.size()

    val bgUploadEnabled @OpenForTesting get() = preferences.get(BooleanKey.BgSourceUploadToNs) && activePlugin.activeBgSource !is NSClientSource

    override suspend fun doUpload() {
        rxBus.send(EventNSClientUpdateGuiStatus())
        if (!isPaused) {
            queueCounter.bolusesRemaining = (persistenceLayer.getLastBolusId() ?: 0L) - preferences.get(NsclientLongKey.BolusLastSyncedId)
            queueCounter.carbsRemaining = (persistenceLayer.getLastCarbsId() ?: 0L) - preferences.get(NsclientLongKey.CarbsLastSyncedId)
            queueCounter.bcrRemaining = (persistenceLayer.getLastBolusCalculatorResultId() ?: 0L) - preferences.get(NsclientLongKey.BolusCalculatorLastSyncedId)
            queueCounter.ttsRemaining = (persistenceLayer.getLastTemporaryTargetId() ?: 0L) - preferences.get(NsclientLongKey.TemporaryTargetLastSyncedId)
// NSCv3 doesn't support food update
//            queueCounter.foodsRemaining = (persistenceLayer.getLastFoodId() ?: 0L) - preferences.get(NsclientLongKey.FoodLastSyncedId)
            queueCounter.gvsRemaining = (persistenceLayer.getLastGlucoseValueId() ?: 0L) - preferences.get(NsclientLongKey.GlucoseValueLastSyncedId)
            queueCounter.tesRemaining = (persistenceLayer.getLastTherapyEventId() ?: 0L) - preferences.get(NsclientLongKey.TherapyEventLastSyncedId)
            queueCounter.dssRemaining = (persistenceLayer.getLastDeviceStatusId() ?: 0L) - preferences.get(NsclientLongKey.DeviceStatusLastSyncedId)
            queueCounter.tbrsRemaining = (persistenceLayer.getLastTemporaryBasalId() ?: 0L) - preferences.get(NsclientLongKey.TemporaryBasalLastSyncedId)
            queueCounter.ebsRemaining = (persistenceLayer.getLastExtendedBolusId() ?: 0L) - preferences.get(NsclientLongKey.ExtendedBolusLastSyncedId)
            queueCounter.pssRemaining = (persistenceLayer.getLastProfileSwitchId() ?: 0L) - preferences.get(NsclientLongKey.ProfileSwitchLastSyncedId)
            queueCounter.epssRemaining = (persistenceLayer.getLastEffectiveProfileSwitchId() ?: 0L) - preferences.get(NsclientLongKey.EffectiveProfileSwitchLastSyncedId)
            queueCounter.rmsRemaining = (persistenceLayer.getLastRunningModeId() ?: 0L) - preferences.get(NsclientLongKey.RunningModeLastSyncedId)
            rxBus.send(EventNSClientUpdateGuiQueue())
            processChangedGlucoseValues()
            processChangedBoluses()
            processChangedCarbs()
            processChangedBolusCalculatorResults()
            processChangedTemporaryBasals()
            processChangedExtendedBoluses()
            processChangedProfileSwitches()
            processChangedEffectiveProfileSwitches()
            processChangedTempTargets()
// NSCv3 doesn't support food update
//            processChangedFoods()
            processChangedTherapyEvents()
            processChangedDeviceStatuses()
            processChangedRunningModes()
            processChangedProfileStore()
            storeDataForDb.updateNsIds()
            aapsLogger.debug(LTag.NSCLIENT, "Remaining: $queueCounter")
        }
        rxBus.send(EventNSClientUpdateGuiStatus())
    }

    override fun resetToNextFullSync() {
        preferences.remove(NsclientLongKey.GlucoseValueLastSyncedId)
        preferences.remove(NsclientLongKey.TemporaryBasalLastSyncedId)
        preferences.remove(NsclientLongKey.TemporaryTargetLastSyncedId)
        preferences.remove(NsclientLongKey.ExtendedBolusLastSyncedId)
        preferences.remove(NsclientLongKey.FoodLastSyncedId)
        preferences.remove(NsclientLongKey.BolusLastSyncedId)
        preferences.remove(NsclientLongKey.CarbsLastSyncedId)
        preferences.remove(NsclientLongKey.BolusCalculatorLastSyncedId)
        preferences.remove(NsclientLongKey.TherapyEventLastSyncedId)
        preferences.remove(NsclientLongKey.ProfileSwitchLastSyncedId)
        preferences.remove(NsclientLongKey.EffectiveProfileSwitchLastSyncedId)
        preferences.remove(NsclientLongKey.RunningModeLastSyncedId)
        preferences.remove(NsclientLongKey.ProfileStoreLastSyncedId)

        val lastDeviceStatusDbId = persistenceLayer.getLastDeviceStatusId()
        if (lastDeviceStatusDbId != null) preferences.put(NsclientLongKey.DeviceStatusLastSyncedId, lastDeviceStatusDbId)
        else preferences.remove(NsclientLongKey.DeviceStatusLastSyncedId)
    }

    @OpenForTesting
    fun confirmLastBolusIdIfGreater(lastSynced: Long) {
        if (lastSynced > preferences.get(NsclientLongKey.BolusLastSyncedId)) {
            preferences.put(NsclientLongKey.BolusLastSyncedId, lastSynced)
        }
    }

  @OpenForTesting
  suspend fun processChangedBoluses() {
      if (isPaused) return
      bolusSyncMutex.lock()
      try {
          if (isPaused) return
          val lastDbId = persistenceLayer.getLastBolusId() ?: 0L
          var startId = preferences.get(NsclientLongKey.BolusLastSyncedId)
          if (startId > lastDbId) {
              aapsLogger.info(LTag.NSCLIENT, "Resetting startId: $startId lastDbId: $lastDbId")
              preferences.put(NsclientLongKey.BolusLastSyncedId, 0)
              startId = 0
          }
          queueCounter.bolusesRemaining = lastDbId - startId
          rxBus.send(EventNSClientUpdateGuiQueue())

          val preCheck = persistenceLayer.getNextSyncElementBolus(startId).blockingGet()
          if (preCheck != null && preCheck.first.ids.nightscoutId == null) {
              val preNotes = preCheck.first.notes ?: ""
              if (preNotes.contains("#mix_")) {
                  kotlinx.coroutines.delay(3_000L)
              }
          }

          val pendingList = ArrayList<Pair<app.aaps.core.data.model.BS, Long>>()
          var scanId = startId
          while (true) {
              if (isPaused) return
              val nextPair = persistenceLayer.getNextSyncElementBolus(scanId).blockingGet() ?: break
              pendingList.add(Pair(nextPair.first, nextPair.second.id))
              scanId = nextPair.second.id
          }

          val toCreate = ArrayList<Pair<app.aaps.core.data.model.BS, Long>>()
          val seenIds = HashSet<Long>()
          for (item in pendingList) {
              val b = item.first
              val maxId = item.second
              seenIds.add(b.id)
              val bolusNotes = b.notes ?: ""
                    when {
                        !b.isValid -> {
                            markBolusDeletedPersisted(b.id)
                            if (bolusNotes.contains("(MDI)")) {
                          val mixTag = Regex("""#mix_\d+""").find(bolusNotes)?.value
                          if (mixTag != null) {
                              val dbAllMixMembers = persistenceLayer.getBolusesFromTimeToTime(b.timestamp - 600_000L, b.timestamp + 600_000L, false)
                                  .filter { (it.notes ?: "").contains(mixTag) }
                              val allMembers = (dbAllMixMembers + b).distinctBy { it.id }
                              val membersWithNs = allMembers.filter { it.ids.nightscoutId != null }
                              val foundNsId = membersWithNs.firstOrNull()?.ids?.nightscoutId ?: mixNsIdMap[mixTag]
                              if (foundNsId != null) {
                                  mixNsIdMap[mixTag] = foundNsId
                                  val resolvedIds = (membersWithNs.firstOrNull()?.ids ?: b.ids.copy()).apply { nightscoutId = foundNsId }
                                  val primaryNsMember = membersWithNs.firstOrNull() ?: b
                                  for (extra in membersWithNs.filter { it.ids.nightscoutId != foundNsId }) {
                                      val extraDel = extra.copy(isValid = false, icfg = null, ids = extra.ids).apply { isValid = false }
                                      activePlugin.activeNsClient?.nsUpdate("treatments", DataSyncSelector.PairBolus(extraDel, maxId), "$startId/$lastDbId")
                                  }
                                  val activeSiblings = allMembers.filter { it.isValid && it.id != b.id }
                                  if (activeSiblings.isEmpty()) {
                                      val delBolus = primaryNsMember.copy(isValid = false, icfg = null, ids = resolvedIds).apply { isValid = false }
                                      val updated = activePlugin.activeNsClient?.nsUpdate("treatments", DataSyncSelector.PairBolus(delBolus, maxId), "$startId/$lastDbId") == true
                                      if (updated) {
                                          mixNsIdMap.remove(mixTag)
                                          storeDataForDb.updateNsIds()
                                          confirmLastBolusIdIfGreater(maxId)
                                      } else return
                                  } else {
                                        val orderedSibs = activeSiblings.sortedBy { sib ->
                                            val lbl = sib.icfg?.insulinLabel ?: (sib.notes ?: "")
                                            when {
                                                lbl.contains("Ultra-Rapid", ignoreCase = true) -> 0
                                                lbl.contains("Regular", ignoreCase = true)     -> 2
                                                lbl.contains("Rapid", ignoreCase = true)       -> 1
                                                else                                           -> 3
                                            }
                                        }
                                        val repSib = orderedSibs.first()
                                        val remAmt = orderedSibs.sumOf { it.amount }
                                        val firstTs = activeSiblings.maxOf { it.timestamp }
                                        val remDetail = orderedSibs.joinToString(" + ") { sib ->
                                            val clean = (sib.notes ?: "Bolus").replace(Regex("""#mix_\d+"""), "").removeSuffix(" (MDI)").trim()
                                            val lbl = sib.icfg?.insulinLabel ?: clean
                                            "$lbl ${String.format(java.util.Locale.US, "%.1f", sib.amount)}U"
                                        }
                                        val updBolus = repSib.copy(
                                            id = primaryNsMember.id,
                                            timestamp = firstTs,
                                            amount = remAmt,
                                            notes = remDetail,
                                            icfg = null,
                                            ids = resolvedIds
                                        ).apply { isValid = true }
                                        val updated = activePlugin.activeNsClient?.nsUpdate("treatments", DataSyncSelector.PairBolus(updBolus, maxId), "$startId/$lastDbId") == true
                                        if (updated) {
                                            storeDataForDb.updateNsIds()
                                            confirmLastBolusIdIfGreater(maxId)
                                        } else return
                                    }
                                } else {
                                    confirmLastBolusIdIfGreater(maxId)
                                }
                            } else if (b.ids.nightscoutId != null) {
                                val delBolus = b.copy(isValid = false, icfg = null).apply { isValid = false }
                                val updated = activePlugin.activeNsClient?.nsUpdate("treatments", DataSyncSelector.PairBolus(delBolus, maxId), "$startId/$lastDbId") == true
                                if (updated) {
                                    storeDataForDb.updateNsIds()
                                    confirmLastBolusIdIfGreater(maxId)
                                } else return
                            } else {
                                confirmLastBolusIdIfGreater(maxId)
                            }
                        } else if (b.ids.nightscoutId != null) {
                            val delBolus = b.copy(isValid = false, icfg = null).apply { isValid = false }
                            val updated = activePlugin.activeNsClient?.nsUpdate("treatments", DataSyncSelector.PairBolus(delBolus, maxId), "$startId/$lastDbId") == true
                            if (updated) {
                                storeDataForDb.updateNsIds()
                                confirmLastBolusIdIfGreater(maxId)
                            } else return
                        } else {
                            confirmLastBolusIdIfGreater(maxId)
                        }
                  }
                  b.id == maxId && b.ids.nightscoutId != null -> {
                      aapsLogger.info(LTag.NSCLIENT, "Ignoring Bolus. Loaded from NS: $maxId")
                      confirmLastBolusIdIfGreater(maxId)
                  }
                  b.id != maxId -> {
                      if (bolusNotes.contains("(MDI)")) {
                          val mixTag = Regex("""#mix_\d+""").find(bolusNotes)?.value
                          if (mixTag != null) {
                              val siblings = persistenceLayer.getBolusesFromTimeToTime(b.timestamp - 600_000L, b.timestamp + 600_000L, false)
                                  .filter { it.isValid && (it.notes ?: "").contains(mixTag) }
                              val primaryNsMember = siblings.firstOrNull { it.ids.nightscoutId != null }
                              val foundNsId = primaryNsMember?.ids?.nightscoutId ?: mixNsIdMap[mixTag]
                              if (foundNsId != null && siblings.isNotEmpty()) {
                                  val ordered = siblings.sortedBy { s ->
                                      val l = s.icfg?.insulinLabel ?: (s.notes ?: "")
                                      when { l.contains("Ultra-Rapid", true) -> 0; l.contains("Regular", true) -> 2; l.contains("Rapid", true) -> 1; else -> 3 }
                                  }
                                  val remDetail = ordered.joinToString(" + ") { s ->
                                      val clean = (s.notes ?: "Bolus").replace(Regex("""#mix_\d+"""), "").removeSuffix(" (MDI)").trim()
                                      "${s.icfg?.insulinLabel ?: clean} ${String.format(java.util.Locale.US, "%.1f", s.amount)}U"
                                  }
                                  val resolvedIds = (primaryNsMember?.ids ?: b.ids.copy()).apply { nightscoutId = foundNsId }
                                  val upd = ordered.first().copy(id = primaryNsMember?.id ?: b.id, timestamp = siblings.maxOf { it.timestamp }, amount = siblings.sumOf { it.amount }, notes = remDetail, icfg = null, ids = resolvedIds).apply { isValid = true }
                                  if (activePlugin.activeNsClient?.nsUpdate("treatments", DataSyncSelector.PairBolus(upd, maxId), "$startId/$lastDbId") == true) confirmLastBolusIdIfGreater(maxId) else return
                              } else confirmLastBolusIdIfGreater(maxId)
                          } else if (b.ids.nightscoutId != null) {
                              val cleanNote = bolusNotes.removeSuffix(" (MDI)").trim()
                              val lbl = b.icfg?.insulinLabel ?: cleanNote
                              val detail = if (lbl.isNotBlank()) "$lbl ${String.format(java.util.Locale.US, "%.1f", b.amount)}U" else ""
                              val upd = b.copy(notes = detail, icfg = null).apply { isValid = true }
                              if (activePlugin.activeNsClient?.nsUpdate("treatments", DataSyncSelector.PairBolus(upd, maxId), "$startId/$lastDbId") == true) confirmLastBolusIdIfGreater(maxId) else return
                          } else confirmLastBolusIdIfGreater(maxId)
                      } else if (b.ids.nightscoutId != null) {
                          val updated = activePlugin.activeNsClient?.nsUpdate("treatments", DataSyncSelector.PairBolus(b, maxId), "$startId/$lastDbId") == true
                          if (updated) confirmLastBolusIdIfGreater(maxId) else return
                      } else {
                          confirmLastBolusIdIfGreater(maxId)
                      }
                  }
                  b.ids.nightscoutId == null -> {
                      toCreate.add(item)
                  }
                  else -> {
                      confirmLastBolusIdIfGreater(maxId)
                  }
              }
          }

          val recentBoluses = persistenceLayer.getBolusesFromTimeToTime(dateUtil.now() - 86_400_000L, dateUtil.now() + 60_000L, false)
                for (b in recentBoluses) {
                    if (b.isValid && b.ids.nightscoutId == null && !seenIds.contains(b.id) && !isBolusDeletedPersisted(b.id) && b.id > startId) {
                        toCreate.add(Pair(b, b.id))
                        seenIds.add(b.id)
                    }
                }

          val sortedCreate = toCreate.sortedBy { it.first.timestamp }
          val grouped = ArrayList<MutableList<Pair<app.aaps.core.data.model.BS, Long>>>()
          val mixTagRegex = Regex("""#mix_\d+""")
          fun extractMixTag(note: String?): String? = mixTagRegex.find(note ?: "")?.value

          for (item in sortedCreate) {
              val itemTag = extractMixTag(item.first.notes)
              val existingGroup = if (itemTag != null) {
                  grouped.firstOrNull { grp -> extractMixTag(grp.first().first.notes) == itemTag }
              } else null

              if (existingGroup != null) {
                  existingGroup.add(item)
              } else {
                  grouped.add(mutableListOf(item))
              }
          }

          fun insulinCategoryOrder(b: app.aaps.core.data.model.BS): Int {
              val lbl = b.icfg?.insulinLabel ?: (b.notes ?: "")
              return when {
                  lbl.contains("Ultra-Rapid", ignoreCase = true) -> 0
                  lbl.contains("Regular", ignoreCase = true)     -> 2
                  lbl.contains("Rapid", ignoreCase = true)       -> 1
                  else                                           -> 3
              }
          }

          for (group in grouped) {
              if (isPaused) return
              val repRaw = group.first().first
              val groupMixTag = extractMixTag(repRaw.notes)

              val dbGroupMembers: List<app.aaps.core.data.model.BS> = if (groupMixTag != null) {
                  persistenceLayer.getBolusesFromTimeToTime(repRaw.timestamp - 600_000L, repRaw.timestamp + 600_000L, false)
                      .filter { it.isValid && (it.notes ?: "").contains(groupMixTag) }
              } else {
                  group.map { it.first }
              }
              if (dbGroupMembers.isEmpty()) {
                  group.forEach { confirmLastBolusIdIfGreater(it.second) }
                  continue
              }

              val orderedGroup = dbGroupMembers.sortedBy { insulinCategoryOrder(it) }
              val rep = orderedGroup.first()
              val totalAmt = orderedGroup.sumOf { it.amount }
              val firstTs = orderedGroup.maxOf { it.timestamp }
              val detailStr = if (orderedGroup.size >= 2) {
                  orderedGroup.joinToString(" + ") { b ->
                      val cleanNote = (b.notes ?: "Bolus").replace(mixTagRegex, "").removeSuffix(" (MDI)").trim()
                      val lbl = b.icfg?.insulinLabel ?: cleanNote
                      "$lbl ${String.format(java.util.Locale.US, "%.1f", b.amount)}U"
                  }
              } else {
                  val cleanNote = (rep.notes ?: "").replace(mixTagRegex, "").removeSuffix(" (MDI)").trim()
                  val lbl = rep.icfg?.insulinLabel ?: cleanNote
                  if (lbl.isNotBlank()) "$lbl ${String.format(java.util.Locale.US, "%.1f", rep.amount)}U" else ""
              }

              val existingNsMembers = orderedGroup.filter { it.ids.nightscoutId != null }
              val maxIdInGroup = maxOf(group.maxOf { it.second }, orderedGroup.maxOf { it.id })

              if (groupMixTag != null && uploadedMixTags.contains(groupMixTag) && existingNsMembers.isEmpty()) {
                  // 既にNSへ送信完了しID確定待ちの#mix_グループは二重送信をスキップ
                  group.forEach { confirmLastBolusIdIfGreater(it.second) }
                  continue
              }

              if (existingNsMembers.isNotEmpty()) {
                  val primaryNsMember = existingNsMembers.first()
                  val primaryNsIds = primaryNsMember.ids
                  for (extra in existingNsMembers.drop(1)) {
                      val extraDel = extra.copy(isValid = false, ids = extra.ids).apply { isValid = false }
                      activePlugin.activeNsClient?.nsUpdate("treatments", DataSyncSelector.PairBolus(extraDel, maxIdInGroup), "$startId/$lastDbId")
                  }
                  val combinedBs = rep.copy(
                      id = primaryNsMember.id,
                      timestamp = firstTs,
                      amount = totalAmt,
                      notes = detailStr,
                      icfg = null,
                      ids = primaryNsIds
                  ).apply { isValid = true }
                  val updated = activePlugin.activeNsClient?.nsUpdate("treatments", DataSyncSelector.PairBolus(combinedBs, maxIdInGroup), "$startId/$lastDbId") == true
                  if (updated) {
                      if (groupMixTag != null) uploadedMixTags.add(groupMixTag)
                      storeDataForDb.updateNsIds()
                      group.forEach { confirmLastBolusIdIfGreater(it.second) }
                  } else {
                      aapsLogger.warn(LTag.NSCLIENT, "BOLUS GROUP UPDATE FAIL: id=$maxIdInGroup amt=$totalAmt")
                      return
                  }
              } else {
                  val combinedBs = rep.copy(
                      timestamp = firstTs,
                      amount = totalAmt,
                      notes = detailStr,
                      icfg = null
                  )
                    val added = activePlugin.activeNsClient?.nsAdd("treatments", DataSyncSelector.PairBolus(combinedBs, maxIdInGroup), " $startId/$lastDbId") == true
                    if (added) {
                        if (groupMixTag != null) {
                            uploadedMixTags.add(groupMixTag)
                            combinedBs.ids.nightscoutId?.let { nsId -> mixNsIdMap[groupMixTag] = nsId }
                        }
                        storeDataForDb.updateNsIds()
                        group.forEach { confirmLastBolusIdIfGreater(it.second) }
                    } else {
                      aapsLogger.warn(LTag.NSCLIENT, "BOLUS GROUP FAIL: id=$maxIdInGroup amt=$totalAmt")
                      return
                  }
              }
          }
      } finally {
          bolusSyncMutex.unlock()
      }
  }

    @OpenForTesting
    fun confirmLastCarbsIdIfGreater(lastSynced: Long) {
        if (lastSynced > preferences.get(NsclientLongKey.CarbsLastSyncedId)) {
            preferences.put(NsclientLongKey.CarbsLastSyncedId, lastSynced)
        }
    }

    @OpenForTesting
    suspend fun processChangedCarbs() {
        var cont = true
        while (cont) {
            if (isPaused) return
            val lastDbId = persistenceLayer.getLastCarbsId() ?: 0L
            var startId = preferences.get(NsclientLongKey.CarbsLastSyncedId)
            if (startId > lastDbId) {
                aapsLogger.info(LTag.NSCLIENT, "Resetting startId: $startId lastDbId: $lastDbId")
                preferences.put(NsclientLongKey.CarbsLastSyncedId, 0)
                startId = 0
            }
            queueCounter.carbsRemaining = lastDbId - startId
            rxBus.send(EventNSClientUpdateGuiQueue())
            persistenceLayer.getNextSyncElementCarbs(startId).blockingGet()?.let { carb ->
                when {
                    // new record with existing NS id => must be coming from NS => ignore
                    carb.first.id == carb.second.id && carb.first.ids.nightscoutId != null ->
                        aapsLogger.info(LTag.NSCLIENT, "Ignoring Carbs. Loaded from NS: ${carb.second.id} ")
                    // only NsId changed, no need to upload
                    carb.first.onlyNsIdAdded(carb.second)                                  ->
                        aapsLogger.info(LTag.NSCLIENT, "Ignoring Carbs. Only NS id changed ID: ${carb.second.id} ")
                    // without nsId = create new
                    carb.first.ids.nightscoutId == null                                    -> {
                        val carbsForNs = carb.first.copy(
                            notes = (carb.first.notes ?: "").let { if (it.isBlank()) "Carb Correction" else it }
                        )
                        cont = activePlugin.activeNsClient?.nsAdd("treatments", DataSyncSelector.PairCarbs(carbsForNs, carb.second.id), "$startId/$lastDbId") == true
                    }
                    // with nsId = update if it's modified record
                    carb.first.ids.nightscoutId != null && carb.first.id != carb.second.id ->
                        cont = activePlugin.activeNsClient?.nsUpdate("treatments", DataSyncSelector.PairCarbs(carb.first, carb.second.id), "$startId/$lastDbId") == true
                }
                if (cont) confirmLastCarbsIdIfGreater(carb.second.id)
            } ?: run {
                cont = false
            }
        }
    }

    @OpenForTesting
    fun confirmLastBolusCalculatorResultsIdIfGreater(lastSynced: Long) {
        if (lastSynced > preferences.get(NsclientLongKey.BolusCalculatorLastSyncedId)) {
            preferences.put(NsclientLongKey.BolusCalculatorLastSyncedId, lastSynced)
        }
    }

    @OpenForTesting
    suspend fun processChangedBolusCalculatorResults() {
        var cont = true
        while (cont) {
            if (isPaused) return
            val lastDbId = persistenceLayer.getLastBolusCalculatorResultId() ?: 0L
            var startId = preferences.get(NsclientLongKey.BolusCalculatorLastSyncedId)
            if (startId > lastDbId) {
                aapsLogger.info(LTag.NSCLIENT, "Resetting startId: $startId lastDbId: $lastDbId")
                preferences.put(NsclientLongKey.BolusCalculatorLastSyncedId, 0)
                startId = 0
            }
            queueCounter.bcrRemaining = lastDbId - startId
            rxBus.send(EventNSClientUpdateGuiQueue())
            persistenceLayer.getNextSyncElementBolusCalculatorResult(startId).blockingGet()?.let { bolusCalculatorResult ->
                when {
                    // new record with existing NS id => must be coming from NS => ignore
                    bolusCalculatorResult.first.id == bolusCalculatorResult.second.id && bolusCalculatorResult.first.ids.nightscoutId != null ->
                        aapsLogger.info(LTag.NSCLIENT, "Ignoring BolusCalculatorResult. Loaded from NS: ${bolusCalculatorResult.second.id} ")
                    // only NsId changed, no need to upload
                    bolusCalculatorResult.first.onlyNsIdAdded(bolusCalculatorResult.second)                                                   ->
                        aapsLogger.info(LTag.NSCLIENT, "Ignoring BolusCalculatorResult. Only NS id changed ID: ${bolusCalculatorResult.second.id} ")
                    // without nsId = create new
                    bolusCalculatorResult.first.ids.nightscoutId == null                                                                      ->
                        cont = activePlugin.activeNsClient?.nsAdd(
                            "treatments",
                            DataSyncSelector.PairBolusCalculatorResult(bolusCalculatorResult.first, bolusCalculatorResult.second.id),
                            "$startId/$lastDbId"
                        ) == true
                    // with nsId = update if it's modified record
                    bolusCalculatorResult.first.ids.nightscoutId != null && bolusCalculatorResult.first.id != bolusCalculatorResult.second.id ->
                        cont = activePlugin.activeNsClient?.nsUpdate(
                            "treatments",
                            DataSyncSelector.PairBolusCalculatorResult(bolusCalculatorResult.first, bolusCalculatorResult.second.id),
                            "$startId/$lastDbId"
                        ) == true
                }
                if (cont) confirmLastBolusCalculatorResultsIdIfGreater(bolusCalculatorResult.second.id)
            } ?: run {
                cont = false
            }
        }
    }

    @OpenForTesting
    fun confirmLastTempTargetsIdIfGreater(lastSynced: Long) {
        if (lastSynced > preferences.get(NsclientLongKey.TemporaryTargetLastSyncedId)) {
            preferences.put(NsclientLongKey.TemporaryTargetLastSyncedId, lastSynced)
        }
    }

    @OpenForTesting
    suspend fun processChangedTempTargets() {
        var cont = true
        while (cont) {
            if (isPaused) return
            val lastDbId = persistenceLayer.getLastTemporaryTargetId() ?: 0L
            var startId = preferences.get(NsclientLongKey.TemporaryTargetLastSyncedId)
            if (startId > lastDbId) {
                aapsLogger.info(LTag.NSCLIENT, "Resetting startId: $startId lastDbId: $lastDbId")
                preferences.put(NsclientLongKey.TemporaryTargetLastSyncedId, 0)
                startId = 0
            }
            queueCounter.ttsRemaining = lastDbId - startId
            rxBus.send(EventNSClientUpdateGuiQueue())
            persistenceLayer.getNextSyncElementTemporaryTarget(startId).blockingGet()?.let { tt ->
                when {
                    // new record with existing NS id => must be coming from NS => ignore
                    tt.first.id == tt.second.id && tt.first.ids.nightscoutId != null ->
                        aapsLogger.info(LTag.NSCLIENT, "Ignoring TemporaryTarget. Loaded from NS: ${tt.second.id} ")
                    // only NsId changed, no need to upload
                    tt.first.onlyNsIdAdded(tt.second)                                ->
                        aapsLogger.info(LTag.NSCLIENT, "Ignoring TemporaryTarget. Only NS id changed ID: ${tt.second.id} ")
                    // without nsId = create new
                    tt.first.ids.nightscoutId == null                                ->
                        cont = activePlugin.activeNsClient?.nsAdd("treatments", DataSyncSelector.PairTemporaryTarget(tt.first, tt.second.id), "$startId/$lastDbId") == true
                    // existing with nsId = update
                    tt.first.ids.nightscoutId != null                                ->
                        cont = activePlugin.activeNsClient?.nsUpdate("treatments", DataSyncSelector.PairTemporaryTarget(tt.first, tt.second.id), "$startId/$lastDbId") == true
                }
                if (cont) confirmLastTempTargetsIdIfGreater(tt.second.id)
            } ?: run {
                cont = false
            }
        }
    }
/*
    @OpenForTesting
    fun confirmLastFoodIdIfGreater(lastSynced: Long) {
        if (lastSynced > preferences.get(NsclientLongKey.FoodLastSyncedId)) {
            preferences.put(NsclientLongKey.FoodLastSyncedId, lastSynced)
        }
    }

    @OpenForTesting
    suspend fun processChangedFoods() {
        var cont = true
        while (cont) {
            if (isPaused) return
            val lastDbId = persistenceLayer.getLastFoodId() ?: 0L
            var startId = preferences.get(NsclientLongKey.FoodLastSyncedId)
            if (startId > lastDbId) {
                aapsLogger.info(LTag.NSCLIENT, "Resetting startId: $startId lastDbId: $lastDbId")
                preferences.put(NsclientLongKey.FoodLastSyncedId, 0)
                startId = 0
            }
            queueCounter.foodsRemaining = lastDbId - startId
            rxBus.send(EventNSClientUpdateGuiQueue())
            persistenceLayer.getNextSyncElementFood(startId).blockingGet()?.let { food ->
                when {
                    // new record with existing NS id => must be coming from NS => ignore
                    food.first.id == food.second.id && food.first.ids.nightscoutId != null ->
                        aapsLogger.info(LTag.NSCLIENT, "Ignoring Food. Loaded from NS: ${food.second.id} ")
                    // only NsId changed, no need to upload
                    food.first.onlyNsIdAdded(food.second)                                  ->
                        aapsLogger.info(LTag.NSCLIENT, "Ignoring Food. Only NS id changed ID: ${food.second.id} ")
                    // without nsId = create new
                    food.first.ids.nightscoutId == null                                    ->
                        cont = activePlugin.activeNsClient?.nsAdd("food", DataSyncSelector.PairFood(food.first, food.second.id), "$startId/$lastDbId") == true
                    // with nsId = update
                    food.first.ids.nightscoutId != null                                    ->
                        cont = activePlugin.activeNsClient?.nsUpdate("food", DataSyncSelector.PairFood(food.first, food.second.id), "$startId/$lastDbId") == true
                }
                if (cont) confirmLastFoodIdIfGreater(food.second.id)
            } ?: run {
                cont = false
            }
        }
    }
*/
    @OpenForTesting
    fun confirmLastGlucoseValueIdIfGreater(lastSynced: Long) {
        if (lastSynced > preferences.get(NsclientLongKey.GlucoseValueLastSyncedId)) {
            preferences.put(NsclientLongKey.GlucoseValueLastSyncedId, lastSynced)
        }
    }

    @OpenForTesting
    suspend fun processChangedGlucoseValues() {
        var cont = true
        while (cont) {
            if (isPaused) return
            val lastDbId = persistenceLayer.getLastGlucoseValueId() ?: 0L
            var startId = preferences.get(NsclientLongKey.GlucoseValueLastSyncedId)
            if (startId > lastDbId) {
                aapsLogger.info(LTag.NSCLIENT, "Resetting startId: $startId lastDbId: $lastDbId")
                preferences.put(NsclientLongKey.GlucoseValueLastSyncedId, 0)
                startId = 0
            }
            queueCounter.gvsRemaining = lastDbId - startId
            rxBus.send(EventNSClientUpdateGuiQueue())
            persistenceLayer.getNextSyncElementGlucoseValue(startId).blockingGet()?.let { gv ->
                if (bgUploadEnabled) {
                    when {
                        // new record with existing NS id => must be coming from NS => ignore
                        gv.first.id == gv.second.id && gv.first.ids.nightscoutId != null ->
                            aapsLogger.info(LTag.NSCLIENT, "Ignoring GlucoseValue. Loaded from NS: ${gv.second.id} ")
                        // only NsId changed, no need to upload
                        gv.first.onlyNsIdAdded(gv.second)                                ->
                            aapsLogger.info(LTag.NSCLIENT, "Ignoring GlucoseValue. Only NS id changed ID: ${gv.second.id} ")
                        // without nsId = create new
                        gv.first.ids.nightscoutId == null                                ->
                            cont = activePlugin.activeNsClient?.nsAdd("entries", DataSyncSelector.PairGlucoseValue(gv.first, gv.second.id), "$startId/$lastDbId") == true
                        // with nsId = update
                        else                                                             ->  //  gv.first.interfaceIDs.nightscoutId != null
                            cont = activePlugin.activeNsClient?.nsUpdate("entries", DataSyncSelector.PairGlucoseValue(gv.first, gv.second.id), "$startId/$lastDbId") == true
                    }
                }
                if (cont) confirmLastGlucoseValueIdIfGreater(gv.second.id)
            } ?: run {
                cont = false
            }
        }
    }

    @OpenForTesting
    fun confirmLastTherapyEventIdIfGreater(lastSynced: Long) {
        if (lastSynced > preferences.get(NsclientLongKey.TherapyEventLastSyncedId)) {
            preferences.put(NsclientLongKey.TherapyEventLastSyncedId, lastSynced)
        }
    }

    @OpenForTesting
    suspend fun processChangedTherapyEvents() {
        var cont = true
        while (cont) {
            if (isPaused) return
            val lastDbId = persistenceLayer.getLastTherapyEventId() ?: 0L
            var startId = preferences.get(NsclientLongKey.TherapyEventLastSyncedId)
            if (startId > lastDbId) {
                aapsLogger.info(LTag.NSCLIENT, "Resetting startId: $startId lastDbId: $lastDbId")
                preferences.put(NsclientLongKey.TherapyEventLastSyncedId, 0)
                startId = 0
            }
            queueCounter.tesRemaining = lastDbId - startId
            rxBus.send(EventNSClientUpdateGuiQueue())
            persistenceLayer.getNextSyncElementTherapyEvent(startId).blockingGet()?.let { te ->
                when {
                    // new record with existing NS id => must be coming from NS => ignore
                    te.first.id == te.second.id && te.first.ids.nightscoutId != null ->
                        aapsLogger.info(LTag.NSCLIENT, "Ignoring TherapyEvent. Loaded from NS: ${te.second.id} ")
                    // only NsId changed, no need to upload
                    te.first.onlyNsIdAdded(te.second)                                ->
                        aapsLogger.info(LTag.NSCLIENT, "Ignoring TherapyEvent. Only NS id changed ID: ${te.second.id} ")
                    // deleted in AAPS
                    !te.first.isValid                                                -> {
                        if (te.first.ids.nightscoutId != null && !isTherapyEventDeletedPersisted(te.first.id, te.first)) {
                            cont = activePlugin.activeNsClient?.nsUpdate("treatments", DataSyncSelector.PairTherapyEvent(te.first, te.second.id), "$startId/$lastDbId") == true
                            if (cont) markTherapyEventDeletedPersisted(te.first.id, te.first)
                        } else {
                            markTherapyEventDeletedPersisted(te.first.id, te.first)
                            cont = true
                        }
                    }
                    // without nsId = create new (block if same timestamp+note was already deleted)
                    te.first.ids.nightscoutId == null -> {
                        if (isTherapyEventDeletedPersisted(te.first.id, te.first)) {
                            aapsLogger.info(LTag.NSCLIENT, "Blocking resurrected TherapyEvent: ${te.first.id} (${te.first.note})")
                            cont = true
                        } else {
                            cont = activePlugin.activeNsClient?.nsAdd("treatments", DataSyncSelector.PairTherapyEvent(te.first, te.second.id), "$startId/$lastDbId") == true
                        }
                    }
                    // nsId = update
                    te.first.ids.nightscoutId != null && !isTherapyEventDeletedPersisted(te.first.id, te.first) ->
                        cont = activePlugin.activeNsClient?.nsUpdate("treatments", DataSyncSelector.PairTherapyEvent(te.first, te.second.id), "$startId/$lastDbId") == true
                }
                if (cont) confirmLastTherapyEventIdIfGreater(te.second.id)
            } ?: run {
                cont = false
            }
        }
    }

    @OpenForTesting
    fun confirmLastDeviceStatusIdIfGreater(lastSynced: Long) {
        if (lastSynced > preferences.get(NsclientLongKey.DeviceStatusLastSyncedId)) {
            preferences.put(NsclientLongKey.DeviceStatusLastSyncedId, lastSynced)
        }
    }

    @OpenForTesting
    suspend fun processChangedDeviceStatuses() {
        var cont = true
        while (cont) {
            if (isPaused) return
            val lastDbId = persistenceLayer.getLastDeviceStatusId() ?: 0L
            var startId = preferences.get(NsclientLongKey.DeviceStatusLastSyncedId)
            if (startId > lastDbId) {
                aapsLogger.info(LTag.NSCLIENT, "Resetting startId: $startId lastDbId: $lastDbId")
                preferences.put(NsclientLongKey.DeviceStatusLastSyncedId, 0)
                startId = 0
            }
            queueCounter.dssRemaining = lastDbId - startId
            rxBus.send(EventNSClientUpdateGuiQueue())
            persistenceLayer.getNextSyncElementDeviceStatus(startId).blockingGet()?.let { deviceStatus ->
                cont = activePlugin.activeNsClient?.nsAdd("devicestatus", DataSyncSelector.PairDeviceStatus(deviceStatus, lastDbId), "$startId/$lastDbId") == true
                if (cont) confirmLastDeviceStatusIdIfGreater(deviceStatus.id)
                // with nsId = ignore
            } ?: run {
                cont = false
            }
        }
    }

    @OpenForTesting
    fun confirmLastTemporaryBasalIdIfGreater(lastSynced: Long) {
        if (lastSynced > preferences.get(NsclientLongKey.TemporaryBasalLastSyncedId)) {
            preferences.put(NsclientLongKey.TemporaryBasalLastSyncedId, lastSynced)
        }
    }

    @OpenForTesting
    suspend fun processChangedTemporaryBasals() {
        var cont = true
        while (cont) {
            if (isPaused) return
            val lastDbId = persistenceLayer.getLastTemporaryBasalId() ?: 0L
            var startId = preferences.get(NsclientLongKey.TemporaryBasalLastSyncedId)
            if (startId > lastDbId) {
                aapsLogger.info(LTag.NSCLIENT, "Resetting startId: $startId lastDbId: $lastDbId")
                preferences.put(NsclientLongKey.TemporaryBasalLastSyncedId, 0)
                startId = 0
            }
            queueCounter.tbrsRemaining = lastDbId - startId
            rxBus.send(EventNSClientUpdateGuiQueue())
            persistenceLayer.getNextSyncElementTemporaryBasal(startId).blockingGet()?.let { tb ->
                val profile = profileFunction.getProfile(tb.first.timestamp)
                when {
                    // new record with existing NS id => must be coming from NS => ignore
                    tb.first.id == tb.second.id && tb.first.ids.nightscoutId != null ->
                        aapsLogger.info(LTag.NSCLIENT, "Ignoring TemporaryBasal. Loaded from NS: ${tb.second.id} ")
                    // only NsId changed, no need to upload
                    tb.first.onlyNsIdAdded(tb.second)                                ->
                        aapsLogger.info(LTag.NSCLIENT, "Ignoring TemporaryBasal. Only NS id changed ID: ${tb.second.id} ")
                    // without nsId = create new
                    tb.first.ids.nightscoutId == null                                ->
                        cont = activePlugin.activeNsClient?.nsAdd("treatments", DataSyncSelector.PairTemporaryBasal(tb.first, tb.second.id), "$startId/$lastDbId", profile) == true
                    // with nsId = update
                    tb.first.ids.nightscoutId != null                                ->
                        cont = activePlugin.activeNsClient?.nsUpdate("treatments", DataSyncSelector.PairTemporaryBasal(tb.first, tb.second.id), "$startId/$lastDbId", profile) == true
                }
                if (cont) confirmLastTemporaryBasalIdIfGreater(tb.second.id)
            } ?: run {
                cont = false
            }
        }
    }

    @OpenForTesting
    fun confirmLastExtendedBolusIdIfGreater(lastSynced: Long) {
        if (lastSynced > preferences.get(NsclientLongKey.ExtendedBolusLastSyncedId)) {
            preferences.put(NsclientLongKey.ExtendedBolusLastSyncedId, lastSynced)
        }
    }

    @OpenForTesting
    suspend fun processChangedExtendedBoluses() {
        var cont = true
        while (cont) {
            if (isPaused) return
            val lastDbId = persistenceLayer.getLastExtendedBolusId() ?: 0L
            var startId = preferences.get(NsclientLongKey.ExtendedBolusLastSyncedId)
            if (startId > lastDbId) {
                aapsLogger.info(LTag.NSCLIENT, "Resetting startId: $startId lastDbId: $lastDbId")
                preferences.put(NsclientLongKey.ExtendedBolusLastSyncedId, 0)
                startId = 0
            }
            queueCounter.ebsRemaining = lastDbId - startId
            rxBus.send(EventNSClientUpdateGuiQueue())
            persistenceLayer.getNextSyncElementExtendedBolus(startId).blockingGet()?.let { eb ->
                val profile = profileFunction.getProfile(eb.first.timestamp)
                if (profile != null) {
                    when {
                        // new record with existing NS id => must be coming from NS => ignore
                        eb.first.id == eb.second.id && eb.first.ids.nightscoutId != null ->
                            aapsLogger.info(LTag.NSCLIENT, "Ignoring ExtendedBolus. Loaded from NS: ${eb.second.id} ")
                        // only NsId changed, no need to upload
                        eb.first.onlyNsIdAdded(eb.second)                                ->
                            aapsLogger.info(LTag.NSCLIENT, "Ignoring ExtendedBolus. Only NS id changed ID: ${eb.second.id} ")
                        // without nsId = create new
                        eb.first.ids.nightscoutId == null                                ->
                            cont = activePlugin.activeNsClient?.nsAdd("treatments", DataSyncSelector.PairExtendedBolus(eb.first, eb.second.id), "$startId/$lastDbId", profile) == true
                        // with nsId = update
                        eb.first.ids.nightscoutId != null                                ->
                            cont = activePlugin.activeNsClient?.nsUpdate("treatments", DataSyncSelector.PairExtendedBolus(eb.first, eb.second.id), "$startId/$lastDbId", profile) == true
                    }
                } else aapsLogger.info(LTag.NSCLIENT, "Ignoring ExtendedBolus. No profile: ${eb.second.id} ")
                if (cont) confirmLastExtendedBolusIdIfGreater(eb.second.id)
            } ?: run {
                cont = false
            }
        }
    }

    private var lastUploadedPsTimestamp: Long = 0L
    private var lastUploadedPsSignature: String = ""

    @OpenForTesting
    fun confirmLastProfileSwitchIdIfGreater(lastSynced: Long) {
        if (lastSynced > preferences.get(NsclientLongKey.ProfileSwitchLastSyncedId)) {
            preferences.put(NsclientLongKey.ProfileSwitchLastSyncedId, lastSynced)
        }
    }

    @OpenForTesting
    suspend fun processChangedProfileSwitches() {
        var cont = true
        while (cont) {
            if (isPaused) return
            val lastDbId = persistenceLayer.getLastProfileSwitchId() ?: 0L
            var startId = preferences.get(NsclientLongKey.ProfileSwitchLastSyncedId)
            if (startId > lastDbId) {
                aapsLogger.info(LTag.NSCLIENT, "Resetting startId: $startId lastDbId: $lastDbId")
                preferences.put(NsclientLongKey.ProfileSwitchLastSyncedId, 0)
                startId = 0
            }
            queueCounter.pssRemaining = lastDbId - startId
            rxBus.send(EventNSClientUpdateGuiQueue())
            persistenceLayer.getNextSyncElementProfileSwitch(startId).blockingGet()?.let { ps ->
                val sig = "${ps.first.profileName}_${ps.first.percentage}_${ps.first.timeshift}"
                val isDuplicateRecent = sig == lastUploadedPsSignature && kotlin.math.abs(ps.first.timestamp - lastUploadedPsTimestamp) <= 30_000L
                when {
                    // new record with existing NS id => must be coming from NS => ignore
                    ps.first.id == ps.second.id && ps.first.ids.nightscoutId != null ->
                        aapsLogger.info(LTag.NSCLIENT, "Ignoring ProfileSwitch. Loaded from NS: ${ps.second.id} ")
                    // only NsId changed, no need to upload
                    ps.first.onlyNsIdAdded(ps.second)                                ->
                        aapsLogger.info(LTag.NSCLIENT, "Ignoring ProfileSwitch. Only NS id changed ID: ${ps.second.id} ")
                    // skip duplicate ProfileSwitch generated within 30s
                    ps.first.ids.nightscoutId == null && isDuplicateRecent           -> {
                        aapsLogger.info(LTag.NSCLIENT, "Skipping duplicate ProfileSwitch within 30s: ${ps.second.id}")
                        cont = true
                    }
                    // without nsId = create new
                    ps.first.ids.nightscoutId == null                                -> {
                        val added = activePlugin.activeNsClient?.nsAdd("treatments", DataSyncSelector.PairProfileSwitch(ps.first, ps.second.id), "$startId/$lastDbId") == true
                        if (added) {
                            lastUploadedPsTimestamp = ps.first.timestamp
                            lastUploadedPsSignature = sig
                        }
                        cont = added
                    }
                    // with nsId = update
                    ps.first.ids.nightscoutId != null                                ->
                        cont = activePlugin.activeNsClient?.nsUpdate("treatments", DataSyncSelector.PairProfileSwitch(ps.first, ps.second.id), "$startId/$lastDbId") == true
                }
                if (cont) confirmLastProfileSwitchIdIfGreater(ps.second.id)
            } ?: run {
                cont = false
            }
        }
    }

    @OpenForTesting
    fun confirmLastEffectiveProfileSwitchIdIfGreater(lastSynced: Long) {
        if (lastSynced > preferences.get(NsclientLongKey.EffectiveProfileSwitchLastSyncedId)) {
            preferences.put(NsclientLongKey.EffectiveProfileSwitchLastSyncedId, lastSynced)
        }
    }

    @OpenForTesting
    suspend fun processChangedEffectiveProfileSwitches() {
        var cont = true
        while (cont) {
            if (isPaused) return
            val lastDbId = persistenceLayer.getLastEffectiveProfileSwitchId() ?: 0L
            var startId = preferences.get(NsclientLongKey.EffectiveProfileSwitchLastSyncedId)
            if (startId > lastDbId) {
                aapsLogger.info(LTag.NSCLIENT, "Resetting startId: $startId lastDbId: $lastDbId")
                preferences.put(NsclientLongKey.EffectiveProfileSwitchLastSyncedId, 0)
                startId = 0
            }
            queueCounter.epssRemaining = lastDbId - startId
            rxBus.send(EventNSClientUpdateGuiQueue())
            persistenceLayer.getNextSyncElementEffectiveProfileSwitch(startId).blockingGet()?.let { ps ->
                when {
                    // new record with existing NS id => must be coming from NS => ignore
                    ps.first.id == ps.second.id && ps.first.ids.nightscoutId != null ->
                        aapsLogger.info(LTag.NSCLIENT, "Ignoring EffectiveProfileSwitch. Loaded from NS: ${ps.second.id} ")
                    // only NsId changed, no need to upload
                    ps.first.onlyNsIdAdded(ps.second)                                ->
                        aapsLogger.info(LTag.NSCLIENT, "Ignoring EffectiveProfileSwitch. Only NS id changed ID: ${ps.second.id} ")
                    // without nsId = skip duplicate upload in MDI mode (ProfileSwitch already sent)
                    ps.first.ids.nightscoutId == null                                ->
                        cont = true
                    // with nsId = skip duplicate update in MDI mode
                    ps.first.ids.nightscoutId != null                                ->
                        cont = true
                }
                if (cont) confirmLastEffectiveProfileSwitchIdIfGreater(ps.second.id)
            } ?: run {
                cont = false
            }
        }
    }

    @OpenForTesting
    fun confirmLastRunningModeIdIfGreater(lastSynced: Long) {
        if (lastSynced > preferences.get(NsclientLongKey.RunningModeLastSyncedId)) {
            preferences.put(NsclientLongKey.RunningModeLastSyncedId, lastSynced)
        }
    }

    @OpenForTesting
    suspend fun processChangedRunningModes() {
        var cont = true
        while (cont) {
            if (isPaused) return
            val lastDbId = persistenceLayer.getLastRunningModeId() ?: 0L
            var startId = preferences.get(NsclientLongKey.RunningModeLastSyncedId)
            if (startId > lastDbId) {
                aapsLogger.info(LTag.NSCLIENT, "Resetting startId: $startId lastDbId: $lastDbId")
                preferences.put(NsclientLongKey.RunningModeLastSyncedId, 0)
                startId = 0
            }
            queueCounter.rmsRemaining = lastDbId - startId
            rxBus.send(EventNSClientUpdateGuiQueue())
            persistenceLayer.getNextSyncElementRunningMode(startId).blockingGet()?.let { rm ->
                when {
                    // new record with existing NS id => must be coming from NS => ignore
                    rm.first.id == rm.second.id && rm.first.ids.nightscoutId != null ->
                        aapsLogger.info(LTag.NSCLIENT, "Ignoring RunningMode. Loaded from NS: ${rm.second.id} ")
                    // only NsId changed, no need to upload
                    rm.first.onlyNsIdAdded(rm.second)                                ->
                        aapsLogger.info(LTag.NSCLIENT, "Ignoring RunningMode. Only NS id changed ID: ${rm.second.id} ")
                    // without nsId = create new
                    rm.first.ids.nightscoutId == null                                ->
                        cont = activePlugin.activeNsClient?.nsAdd("treatments", DataSyncSelector.PairRunningMode(rm.first, rm.second.id), "$startId/$lastDbId") == true
                    // existing with nsId = update
                    rm.first.ids.nightscoutId != null                                ->
                        cont = activePlugin.activeNsClient?.nsUpdate("treatments", DataSyncSelector.PairRunningMode(rm.first, rm.second.id), "$startId/$lastDbId") == true
                }
                if (cont) confirmLastRunningModeIdIfGreater(rm.second.id)
            } ?: run {
                cont = false
            }
        }
    }

    @OpenForTesting
    fun confirmLastProfileStore(lastSynced: Long) {
        preferences.put(NsclientLongKey.ProfileStoreLastSyncedId, lastSynced)
    }

    override fun profileReceived(timestamp: Long) {
        preferences.put(NsclientLongKey.ProfileStoreLastSyncedId, timestamp)
    }

    @OpenForTesting
    suspend fun processChangedProfileStore() {
        if (isPaused) return
        val lastSync = preferences.get(NsclientLongKey.ProfileStoreLastSyncedId)
        val lastChange = preferences.get(LongNonKey.LocalProfileLastChange)
        if (lastChange == 0L) return
        if (lastChange > lastSync) {
            if (activePlugin.activeProfileSource.profile?.allProfilesValid != true) return
            val profileStore = activePlugin.activeProfileSource.profile
            val profileJson = profileStore?.getData() ?: return
            // add for v3
            if (JsonHelper.safeGetLongAllowNull(profileJson, "date") == null)
                profileJson.put("date", profileStore.getStartDate())
            val now = dateUtil.now()
            if (activePlugin.activeNsClient?.nsAdd("profile", DataSyncSelector.PairProfileStore(profileJson, now), "") == true)
                confirmLastProfileStore(now)
        }
    }
}
