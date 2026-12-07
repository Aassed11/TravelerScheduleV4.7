package com.traveler.schedule.data

import androidx.room.*
import kotlinx.coroutines.flow.Flow

@Dao
interface ScheduleDao {
    @Query("SELECT * FROM schedules WHERE deletedAt = 0 ORDER BY startDate, time")
    fun observeAll(): Flow<List<ScheduleEntity>>

    @Query("SELECT * FROM schedules WHERE deletedAt = 0 ORDER BY startDate, time")
    suspend fun getAllOnce(): List<ScheduleEntity>

    @Query("SELECT * FROM schedules ORDER BY startDate, time")
    suspend fun getAllIncludingDeletedOnce(): List<ScheduleEntity>

    @Query("SELECT * FROM schedules WHERE deletedAt > 0 ORDER BY deletedAt DESC")
    fun observeTrash(): Flow<List<ScheduleEntity>>

    @Query("SELECT * FROM schedules WHERE deletedAt > 0 ORDER BY deletedAt DESC")
    suspend fun getTrashOnce(): List<ScheduleEntity>

    @Query("SELECT * FROM schedules WHERE id = :id LIMIT 1")
    suspend fun getById(id: Long): ScheduleEntity?

    @Query("SELECT * FROM schedules WHERE cloudId = :cloudId LIMIT 1")
    suspend fun getByCloudId(cloudId: String): ScheduleEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(item: ScheduleEntity): Long

    @Update
    suspend fun update(item: ScheduleEntity)

    @Delete
    suspend fun delete(item: ScheduleEntity)

    @Query("DELETE FROM schedules")
    suspend fun deleteAll()

    @Query("SELECT * FROM schedules WHERE dirty = 1")
    suspend fun getDirtyOnce(): List<ScheduleEntity>

    /** 업로드한 뒤 그 사이에 다시 수정되지 않았을 때만 동기화 완료로 표시합니다. */
    @Query("UPDATE schedules SET dirty = 0 WHERE id = :id AND updatedAt = :updatedAt")
    suspend fun markClean(id: Long, updatedAt: Long)

    @Query("SELECT COUNT(*) FROM schedules WHERE dirty = 1")
    fun observeDirtyCount(): Flow<Int>
}

@Dao
interface TaskDao {
    @Query("""
        SELECT tasks.* FROM tasks
        INNER JOIN schedules ON schedules.id = tasks.scheduleId
        WHERE schedules.deletedAt = 0
        ORDER BY tasks.completed, tasks.dueDate, tasks.id
    """)
    fun observeAll(): Flow<List<TaskEntity>>

    @Query("""
        SELECT tasks.* FROM tasks
        INNER JOIN schedules ON schedules.id = tasks.scheduleId
        WHERE schedules.deletedAt = 0
        ORDER BY tasks.completed, tasks.dueDate, tasks.id
    """)
    suspend fun getAllOnce(): List<TaskEntity>

    @Query("SELECT * FROM tasks ORDER BY completed, dueDate, id")
    suspend fun getAllIncludingDeletedOnce(): List<TaskEntity>

    @Query("SELECT * FROM tasks WHERE scheduleId = :scheduleId ORDER BY completed, dueDate, id")
    fun observeForSchedule(scheduleId: Long): Flow<List<TaskEntity>>

    @Query("SELECT * FROM tasks WHERE scheduleId = :scheduleId ORDER BY completed, dueDate, id")
    suspend fun getForScheduleOnce(scheduleId: Long): List<TaskEntity>

    @Query("SELECT * FROM tasks WHERE cloudId = :cloudId LIMIT 1")
    suspend fun getByCloudId(cloudId: String): TaskEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(item: TaskEntity): Long

    @Update
    suspend fun update(item: TaskEntity)

    @Delete
    suspend fun delete(item: TaskEntity)

    @Query("DELETE FROM tasks")
    suspend fun deleteAll()

    @Query("SELECT * FROM tasks WHERE id = :id LIMIT 1")
    suspend fun getById(id: Long): TaskEntity?

    @Query("SELECT * FROM tasks WHERE dirty = 1")
    suspend fun getDirtyOnce(): List<TaskEntity>

    @Query("UPDATE tasks SET dirty = 0 WHERE id = :id AND updatedAt = :updatedAt")
    suspend fun markClean(id: Long, updatedAt: Long)

    @Query("SELECT COUNT(*) FROM tasks WHERE dirty = 1")
    fun observeDirtyCount(): Flow<Int>
}
