package com.bennoura.laya.core.db

import androidx.room.*
import kotlinx.coroutines.flow.Flow

@Dao
interface ScienceReportDao {
    @Query("SELECT * FROM science_reports ORDER BY createdAt DESC LIMIT 30")
    fun observeReports(): Flow<List<ScienceReportEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(report: ScienceReportEntity)

    @Query("DELETE FROM science_reports WHERE id = :id")
    suspend fun deleteById(id: String)
}

@Dao
interface SavedChatDao {
    @Query("SELECT * FROM saved_chats ORDER BY savedAt DESC LIMIT 40")
    fun observeAll(): Flow<List<SavedChatEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(chat: SavedChatEntity)

    @Query("SELECT * FROM saved_chats ORDER BY savedAt DESC LIMIT 40")
    suspend fun getAllSnapshot(): List<SavedChatEntity>

    @Query("SELECT * FROM saved_chats WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): SavedChatEntity?

    @Query("DELETE FROM saved_chats WHERE id = :id")
    suspend fun deleteById(id: String)
}

@Dao
interface AiQuotaDao {
    @Query("SELECT * FROM ai_quota_state")
    suspend fun getAllStates(): List<AiModelStateEntity>

    @Query("SELECT * FROM ai_quota_state WHERE modelKey = :modelKey")
    suspend fun getState(modelKey: String): AiModelStateEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(state: AiModelStateEntity)

    @Query("DELETE FROM ai_quota_state WHERE pacificDay != :todayPt")
    suspend fun purgeStaleDays(todayPt: String)
}

@Dao
interface SkillDao {
    @Query("SELECT * FROM skills ORDER BY isNative DESC, isDynamic DESC, usageCount DESC, domain ASC, name ASC")
    fun observeAllSkills(): Flow<List<SkillEntity>>

    @Query("SELECT * FROM skills ORDER BY isNative DESC, usageCount DESC")
    suspend fun getAllSnapshot(): List<SkillEntity>

    @Query("SELECT * FROM skills WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): SkillEntity?

    @Query("SELECT COUNT(*) FROM skills")
    suspend fun count(): Int

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnore(items: List<SkillEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(item: SkillEntity)

    @Query("UPDATE skills SET usageCount = usageCount + 1 WHERE id = :id")
    suspend fun incrementUsage(id: String)

    @Query("DELETE FROM skills WHERE id = :id AND isDynamic = 1")
    suspend fun deleteDynamicSkill(id: String)
}
