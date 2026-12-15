package com.roadwatch.app.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface IncidentDao {

    @Query("SELECT * FROM incidents ORDER BY timestampMillis DESC")
    fun observeAll(): Flow<List<IncidentEntity>>

    @Query("SELECT * FROM incidents WHERE id = :id LIMIT 1")
    fun observeById(id: Long): Flow<IncidentEntity?>

    @Query("SELECT * FROM incidents WHERE id = :id LIMIT 1")
    suspend fun getById(id: Long): IncidentEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(entity: IncidentEntity): Long

    @Update
    suspend fun update(entity: IncidentEntity)

    @Query("DELETE FROM incidents WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("SELECT * FROM incidents WHERE timestampMillis < :cutoffMillis AND isProtected = 0")
    suspend fun getOlderThan(cutoffMillis: Long): List<IncidentEntity>

    @Query("DELETE FROM incidents WHERE timestampMillis < :cutoffMillis AND isProtected = 0")
    suspend fun deleteOlderThan(cutoffMillis: Long): Int

    @Query("SELECT videoClipPath FROM incidents")
    suspend fun getAllVideoPaths(): List<String>

    @Query("SELECT EXISTS(SELECT 1 FROM incidents WHERE videoClipPath = :path)")
    suspend fun existsByVideoPath(path: String): Boolean

    @Query("UPDATE incidents SET isProtected = :isProtected WHERE id = :id")
    suspend fun setProtected(id: Long, isProtected: Boolean)
}
