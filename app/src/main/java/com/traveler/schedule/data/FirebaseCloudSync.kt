package com.traveler.schedule.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.google.firebase.Timestamp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.SetOptions
import com.google.firebase.firestore.Source
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Date
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * Room ↔ Firestore 동기화.
 *
 * V4.7.0 변경점
 * - 증분 동기화: 변경된(dirty) 행만 업로드하고, 서버 시각(serverUpdatedAt) 기준으로 바뀐 문서만 내려받습니다.
 *   24시간에 한 번, 또는 사용자가 직접 "지금 동기화"를 누르면 전체 비교를 합니다.
 * - 오프라인 처리: 네트워크가 없으면 즉시 실패하고, 모든 서버 호출에 시간 제한을 둡니다.
 *   (Firestore의 set().await()는 오프라인에서 끝나지 않으므로 그대로 기다리지 않습니다.)
 * - 삭제 대기열: 완전 삭제는 로컬에서 바로 처리하고, 서버 삭제(tombstone)는 대기열에 넣어 연결될 때 처리합니다.
 */
class FirebaseCloudSync(
    context: Context,
    private val repository: ScheduleRepository,
    private val auth: FirebaseAuth = FirebaseAuth.getInstance(),
    private val firestore: FirebaseFirestore = FirebaseFirestore.getInstance()
) {
    data class Result(val schedules: Int, val tasks: Int, val uploaded: Int, val downloaded: Int, val full: Boolean)

    class OfflineException : Exception("인터넷에 연결되어 있지 않습니다. 연결된 뒤 다시 시도해 주세요.")

    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    companion object {
        private const val PREFS = "traveler_sync_state"
        private const val READ_TIMEOUT_MS = 20_000L
        private const val WRITE_TIMEOUT_MS = 20_000L
        private const val SINGLE_WRITE_TIMEOUT_MS = 8_000L
        private val FULL_SYNC_INTERVAL_MS = TimeUnit.HOURS.toMillis(24)
        /** 서버 시각 경계에서 누락이 없도록 마지막 수신 시각에서 조금 앞당겨 조회합니다. */
        private val PULL_SAFETY_MARGIN_MS = TimeUnit.MINUTES.toMillis(2)
        /** Firestore 배치 한도는 500건. 업무 1건 = 문서 2건(업무 + 부모 일정 갱신 표시)이라 여유 있게 잡습니다. */
        private const val BATCH_ITEM_LIMIT = 200
        private val syncMutex = Mutex()

        /** 로컬 DB를 비울 때 호출합니다. 다음 로그인 때 반드시 전체 내려받기를 하도록 기준 시각을 지웁니다. */
        fun resetPullMarkers(context: Context) {
            val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val editor = prefs.edit()
            prefs.all.keys
                .filter { it.startsWith("last_pull_") || it.startsWith("last_full_") || it.startsWith("last_success_") }
                .forEach { editor.remove(it) }
            editor.apply()
        }

        fun lastSuccessMillis(context: Context, uid: String?): Long {
            if (uid.isNullOrBlank()) return 0L
            return context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getLong("last_success_$uid", 0L)
        }
    }

    private fun uid(): String = auth.currentUser?.uid ?: error("로그인이 필요합니다.")
    private fun userRef() = firestore.collection("users").document(uid())

    fun isSignedIn(): Boolean = auth.currentUser != null

    fun isOnline(): Boolean {
        val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return true
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    // ---------------------------------------------------------------------------------------------
    // 전체 동기화
    // ---------------------------------------------------------------------------------------------

    suspend fun syncAll(forceFull: Boolean = false): Result = syncMutex.withLock {
        if (!isOnline()) throw OfflineException()
        try {
            syncAllLocked(forceFull)
        } catch (e: TimeoutCancellationException) {
            throw IllegalStateException("서버 응답이 지연되고 있습니다. 네트워크 상태를 확인한 뒤 다시 시도해 주세요.")
        }
    }

    private suspend fun syncAllLocked(forceFull: Boolean): Result {
        val uid = uid()
        val now = System.currentTimeMillis()
        val lastPull = prefs.getLong("last_pull_$uid", 0L)
        val lastFull = prefs.getLong("last_full_$uid", 0L)
        val full = forceFull || lastPull <= 0L || now - lastFull > FULL_SYNC_INTERVAL_MS
        val since = if (full) null else Timestamp(Date((lastPull - PULL_SAFETY_MARGIN_MS).coerceAtLeast(0L)))

        flushPendingDeletesLocked()
        ensureLocalCloudIds()
        applyRemoteTombstones(since)
        val (downloaded, newestServerMillis) = pullRemote(since)
        val uploaded = pushDirty()

        // 기준 시각은 기기 시계가 아니라 서버 시각으로만 갱신합니다(기기 시계 오차로 인한 누락 방지).
        val editor = prefs.edit()
        if (newestServerMillis > lastPull) editor.putLong("last_pull_$uid", newestServerMillis)
        if (full) editor.putLong("last_full_$uid", now)
        editor.putLong("last_success_$uid", now)
        editor.apply()

        return Result(
            schedules = repository.scheduleDao.getAllOnce().size,
            tasks = repository.taskDao.getAllOnce().size,
            uploaded = uploaded,
            downloaded = downloaded,
            full = full
        )
    }

    // ---------------------------------------------------------------------------------------------
    // 단건 업로드 (편집 직후 즉시 반영용). 실패하거나 오프라인이면 dirty로 남아 다음 동기화 때 올라갑니다.
    // ---------------------------------------------------------------------------------------------

    /**
     * 방금 수정한 항목만 바로 업로드합니다. 오프라인이거나 실패하면 false를 돌려주고,
     * 항목은 dirty로 남아 다음 동기화 때 올라갑니다. 화면을 막지 않도록 짧은 시간 제한을 둡니다.
     */
    suspend fun pushItemsNow(
        schedules: List<ScheduleEntity> = emptyList(),
        tasks: List<TaskEntity> = emptyList()
    ): Boolean {
        if (!isSignedIn() || !isOnline()) return false
        if (schedules.isEmpty() && tasks.isEmpty()) return true
        return runCatching {
            withTimeoutOrNull(SINGLE_WRITE_TIMEOUT_MS) {
                pushEntities(schedules.filter { it.cloudId.isNotBlank() }, tasks.filter { it.cloudId.isNotBlank() })
                true
            } ?: false
        }.getOrDefault(false)
    }

    // ---------------------------------------------------------------------------------------------
    // 삭제 대기열
    // ---------------------------------------------------------------------------------------------

    private fun pendingScheduleKey(uid: String) = "pending_schedule_deletes_$uid"
    private fun pendingTaskKey(uid: String) = "pending_task_deletes_$uid"

    /** 로컬에서 완전 삭제한 일정을 서버 삭제 대기열에 넣습니다. 로그인되어 있지 않으면 아무것도 하지 않습니다. */
    fun queueScheduleDeletion(cloudId: String) {
        val uid = auth.currentUser?.uid ?: return
        if (cloudId.isBlank()) return
        val set = prefs.getStringSet(pendingScheduleKey(uid), emptySet()).orEmpty().toMutableSet()
        set += cloudId
        prefs.edit().putStringSet(pendingScheduleKey(uid), set).apply()
    }

    fun queueTaskDeletion(taskCloudId: String, scheduleCloudId: String) {
        val uid = auth.currentUser?.uid ?: return
        if (taskCloudId.isBlank() || scheduleCloudId.isBlank()) return
        val set = prefs.getStringSet(pendingTaskKey(uid), emptySet()).orEmpty().toMutableSet()
        set += "$taskCloudId|$scheduleCloudId"
        prefs.edit().putStringSet(pendingTaskKey(uid), set).apply()
    }

    fun pendingDeleteCount(): Int {
        val uid = auth.currentUser?.uid ?: return 0
        return prefs.getStringSet(pendingScheduleKey(uid), emptySet()).orEmpty().size +
            prefs.getStringSet(pendingTaskKey(uid), emptySet()).orEmpty().size
    }

    /** 대기 중인 서버 삭제를 처리합니다. 오프라인이거나 실패하면 대기열에 그대로 남습니다. */
    suspend fun flushPendingDeletes(): Boolean = syncMutex.withLock { flushPendingDeletesLocked() }

    private suspend fun flushPendingDeletesLocked(): Boolean {
        val uid = auth.currentUser?.uid ?: return false
        if (!isOnline()) return false
        var allOk = true

        val taskSet = prefs.getStringSet(pendingTaskKey(uid), emptySet()).orEmpty().toMutableSet()
        for (entry in taskSet.toList()) {
            val taskCloudId = entry.substringBefore('|')
            val scheduleCloudId = entry.substringAfter('|', "")
            val ok = runCatching {
                withTimeout(WRITE_TIMEOUT_MS) {
                    val batch = firestore.batch()
                    batch.set(
                        userRef().collection("deletedTasks").document(taskCloudId),
                        mapOf(
                            "scheduleCloudId" to scheduleCloudId,
                            "updatedAt" to System.currentTimeMillis(),
                            "serverDeletedAt" to FieldValue.serverTimestamp()
                        )
                    )
                    if (scheduleCloudId.isNotBlank()) {
                        batch.delete(
                            userRef().collection("schedules").document(scheduleCloudId)
                                .collection("tasks").document(taskCloudId)
                        )
                    }
                    batch.commit().await()
                }
            }.isSuccess
            if (ok) taskSet.remove(entry) else allOk = false
        }
        prefs.edit().putStringSet(pendingTaskKey(uid), taskSet).apply()

        val scheduleSet = prefs.getStringSet(pendingScheduleKey(uid), emptySet()).orEmpty().toMutableSet()
        for (cloudId in scheduleSet.toList()) {
            val ok = runCatching {
                withTimeout(WRITE_TIMEOUT_MS) {
                    val ref = userRef().collection("schedules").document(cloudId)
                    val taskDocs = ref.collection("tasks").get(Source.SERVER).await()
                    taskDocs.documents.chunked(400).forEach { chunk ->
                        val batch = firestore.batch()
                        chunk.forEach { batch.delete(it.reference) }
                        batch.commit().await()
                    }
                    val batch = firestore.batch()
                    batch.set(
                        userRef().collection("deletedSchedules").document(cloudId),
                        mapOf(
                            "updatedAt" to System.currentTimeMillis(),
                            "serverDeletedAt" to FieldValue.serverTimestamp()
                        )
                    )
                    batch.delete(ref)
                    batch.commit().await()
                }
            }.isSuccess
            if (ok) scheduleSet.remove(cloudId) else allOk = false
        }
        prefs.edit().putStringSet(pendingScheduleKey(uid), scheduleSet).apply()
        return allOk
    }

    // ---------------------------------------------------------------------------------------------
    // 내부 단계
    // ---------------------------------------------------------------------------------------------

    private suspend fun applyRemoteTombstones(since: Timestamp?) {
        val scheduleQuery = userRef().collection("deletedSchedules").let {
            if (since != null) it.whereGreaterThanOrEqualTo("serverDeletedAt", since) else it
        }
        val deletedSchedules = withTimeout(READ_TIMEOUT_MS) { scheduleQuery.get(Source.SERVER).await() }
        for (doc in deletedSchedules.documents) {
            repository.scheduleDao.getByCloudId(doc.id)?.let { repository.scheduleDao.delete(it) }
        }
        val taskQuery = userRef().collection("deletedTasks").let {
            if (since != null) it.whereGreaterThanOrEqualTo("serverDeletedAt", since) else it
        }
        val deletedTasks = withTimeout(READ_TIMEOUT_MS) { taskQuery.get(Source.SERVER).await() }
        for (doc in deletedTasks.documents) {
            repository.taskDao.getByCloudId(doc.id)?.let { repository.taskDao.delete(it) }
        }
    }

    private suspend fun ensureLocalCloudIds() {
        val now = System.currentTimeMillis()
        repository.scheduleDao.getAllIncludingDeletedOnce().forEach { item ->
            if (item.cloudId.isBlank()) {
                repository.scheduleDao.update(item.copy(cloudId = UUID.randomUUID().toString(), updatedAt = now, dirty = true))
            }
        }
        repository.taskDao.getAllIncludingDeletedOnce().forEach { item ->
            if (item.cloudId.isBlank()) {
                repository.taskDao.update(item.copy(cloudId = UUID.randomUUID().toString(), updatedAt = now, dirty = true))
            }
        }
    }

    /** @return 내려받아 반영한 문서 수, 이번에 본 가장 최근 서버 시각(ms) */
    private suspend fun pullRemote(since: Timestamp?): Pair<Int, Long> {
        val query = userRef().collection("schedules").let {
            if (since != null) it.whereGreaterThanOrEqualTo("serverUpdatedAt", since) else it
        }
        val remoteSchedules = withTimeout(READ_TIMEOUT_MS) { query.get(Source.SERVER).await() }
        var applied = 0
        var newest = 0L
        // 이 기기에서 삭제했지만 아직 서버 삭제가 끝나지 않은 항목은 다시 내려받지 않습니다.
        val uid = uid()
        val pendingSchedules = prefs.getStringSet(pendingScheduleKey(uid), emptySet()).orEmpty()
        val pendingTasks = prefs.getStringSet(pendingTaskKey(uid), emptySet()).orEmpty()
            .map { it.substringBefore('|') }.toSet()

        for (doc in remoteSchedules.documents) {
            doc.getTimestamp("serverUpdatedAt")?.toDate()?.time?.let { if (it > newest) newest = it }
            // 업무 갱신 표시만 남은 불완전 문서(예: 다른 기기에서 이미 삭제된 일정)는 건너뜁니다.
            if (!doc.contains("title") || !doc.contains("startDate")) continue
            if (doc.id in pendingSchedules) continue

            val cloudId = doc.id
            val remoteUpdatedAt = doc.getLong("updatedAt") ?: 0L
            val existing = repository.scheduleDao.getByCloudId(cloudId)
            val localId = when {
                existing == null -> {
                    applied++
                    repository.scheduleDao.insert(doc.toScheduleEntity(0L, cloudId))
                }
                remoteUpdatedAt > existing.updatedAt -> {
                    applied++
                    repository.scheduleDao.update(doc.toScheduleEntity(existing.id, cloudId))
                    existing.id
                }
                else -> existing.id
            }

            val taskDocs = withTimeout(READ_TIMEOUT_MS) { doc.reference.collection("tasks").get(Source.SERVER).await() }
            for (taskDoc in taskDocs.documents) {
                val taskCloudId = taskDoc.id
                if (taskCloudId in pendingTasks) continue
                val taskUpdatedAt = taskDoc.getLong("updatedAt") ?: 0L
                val localTask = repository.taskDao.getByCloudId(taskCloudId)
                when {
                    localTask == null -> {
                        applied++
                        repository.taskDao.insert(taskDoc.toTaskEntity(0L, localId, taskCloudId))
                    }
                    taskUpdatedAt > localTask.updatedAt -> {
                        applied++
                        repository.taskDao.update(taskDoc.toTaskEntity(localTask.id, localId, taskCloudId))
                    }
                }
            }
        }
        return applied to newest
    }

    /** dirty 행만 배치로 업로드합니다. @return 업로드한 행 수 */
    private suspend fun pushDirty(): Int {
        val dirtySchedules = repository.scheduleDao.getDirtyOnce().filter { it.cloudId.isNotBlank() }
        val dirtyTasks = repository.taskDao.getDirtyOnce().filter { it.cloudId.isNotBlank() }
        if (dirtySchedules.isEmpty() && dirtyTasks.isEmpty()) return 0
        return pushEntities(dirtySchedules, dirtyTasks)
    }

    /** 일정·업무를 배치로 업로드하고, 업로드 뒤 수정되지 않은 항목만 동기화 완료로 표시합니다. */
    private suspend fun pushEntities(schedules: List<ScheduleEntity>, tasks: List<TaskEntity>): Int {
        var uploaded = 0

        for (chunk in schedules.chunked(BATCH_ITEM_LIMIT)) {
            val batch = firestore.batch()
            chunk.forEach { batch.set(userRef().collection("schedules").document(it.cloudId), it.toCloudMap()) }
            withTimeout(WRITE_TIMEOUT_MS) { batch.commit().await() }
            chunk.forEach { repository.scheduleDao.markClean(it.id, it.updatedAt) }
            uploaded += chunk.size
        }

        if (tasks.isEmpty()) return uploaded
        val scheduleCloudIds = repository.scheduleDao.getAllIncludingDeletedOnce()
            .associate { it.id to it.cloudId }
        val uploadableTasks = tasks.filter { !scheduleCloudIds[it.scheduleId].isNullOrBlank() }
        for (chunk in uploadableTasks.chunked(BATCH_ITEM_LIMIT)) {
            val batch = firestore.batch()
            val touched = mutableSetOf<String>()
            chunk.forEach { task ->
                val parentCloudId = scheduleCloudIds.getValue(task.scheduleId)
                val parentRef = userRef().collection("schedules").document(parentCloudId)
                batch.set(parentRef.collection("tasks").document(task.cloudId), task.toCloudMap())
                if (touched.add(parentCloudId)) batch.set(parentRef, touchMap(), SetOptions.merge())
            }
            withTimeout(WRITE_TIMEOUT_MS) { batch.commit().await() }
            chunk.forEach { repository.taskDao.markClean(it.id, it.updatedAt) }
            uploaded += chunk.size
        }
        return uploaded
    }

    /** 업무가 바뀌었음을 부모 일정 문서에 표시해 다른 기기의 증분 동기화가 업무를 다시 읽게 합니다. */
    private fun touchMap(): Map<String, Any> = mapOf("serverUpdatedAt" to FieldValue.serverTimestamp())

    private fun ScheduleEntity.toCloudMap(): Map<String, Any> = mapOf(
        "title" to title,
        "groupName" to groupName,
        "location" to location,
        "people" to people,
        "startDate" to startDate,
        "endDate" to endDate,
        "time" to time,
        "memo" to memo,
        "status" to status,
        "priority" to priority,
        "reminderDays" to reminderDays,
        "manager" to manager,
        "flight" to flight,
        "hotel" to hotel,
        "guide" to guide,
        "vehicle" to vehicle,
        "landCompany" to landCompany,
        "customerPhone" to customerPhone,
        "ticketDeadline" to ticketDeadline,
        "hotelCancelDeadline" to hotelCancelDeadline,
        "balanceDueDate" to balanceDueDate,
        "passportCheckDate" to passportCheckDate,
        "favorite" to favorite,
        "iconKey" to iconKey,
        "colorKey" to colorKey,
        "deletedAt" to deletedAt,
        "updatedAt" to updatedAt,
        "serverUpdatedAt" to FieldValue.serverTimestamp()
    )

    private fun TaskEntity.toCloudMap(): Map<String, Any> = mapOf(
        "title" to title,
        "completed" to completed,
        "category" to category,
        "dueDate" to dueDate,
        "updatedAt" to updatedAt,
        "serverUpdatedAt" to FieldValue.serverTimestamp()
    )

    private fun DocumentSnapshot.toScheduleEntity(id: Long, cloudId: String): ScheduleEntity =
        ScheduleEntity(
            id = id,
            title = getString("title").orEmpty(),
            groupName = getString("groupName").orEmpty(),
            location = getString("location").orEmpty(),
            people = (getLong("people") ?: 0L).toInt(),
            startDate = getString("startDate").orEmpty(),
            endDate = getString("endDate").orEmpty(),
            time = getString("time").orEmpty(),
            memo = getString("memo").orEmpty(),
            status = getString("status") ?: "견적",
            priority = getString("priority") ?: "일반",
            reminderDays = (getLong("reminderDays") ?: 1L).toInt(),
            manager = getString("manager").orEmpty(),
            flight = getString("flight").orEmpty(),
            hotel = getString("hotel").orEmpty(),
            guide = getString("guide").orEmpty(),
            vehicle = getString("vehicle").orEmpty(),
            landCompany = getString("landCompany").orEmpty(),
            customerPhone = getString("customerPhone").orEmpty(),
            ticketDeadline = getString("ticketDeadline").orEmpty(),
            hotelCancelDeadline = getString("hotelCancelDeadline").orEmpty(),
            balanceDueDate = getString("balanceDueDate").orEmpty(),
            passportCheckDate = getString("passportCheckDate").orEmpty(),
            favorite = getBoolean("favorite") ?: false,
            iconKey = getString("iconKey") ?: "flight",
            colorKey = getString("colorKey") ?: "blue",
            deletedAt = getLong("deletedAt") ?: 0L,
            cloudId = cloudId,
            updatedAt = getLong("updatedAt") ?: 0L,
            dirty = false
        )

    private fun DocumentSnapshot.toTaskEntity(id: Long, scheduleId: Long, cloudId: String): TaskEntity =
        TaskEntity(
            id = id,
            scheduleId = scheduleId,
            title = getString("title").orEmpty(),
            completed = getBoolean("completed") ?: false,
            category = getString("category") ?: "업무",
            dueDate = getString("dueDate").orEmpty(),
            cloudId = cloudId,
            updatedAt = getLong("updatedAt") ?: 0L,
            dirty = false
        )
}
