package com.bennoura.laya.core.db

import androidx.room.*
import kotlinx.coroutines.flow.Flow

@Dao
interface JobDao {
    @Query("DELETE FROM jobs")
    suspend fun clearAll()

    @Query("SELECT * FROM jobs WHERE status IN ('NEW', 'PDF_READY') ORDER BY score DESC, discoveredAt DESC LIMIT 120")
    fun observeActiveJobs(): Flow<List<JobEntity>>

    @Query("SELECT * FROM jobs WHERE status IN ('APPLIED', 'ACK_RECEIVED', 'INTERVIEW', 'REJECTED') ORDER BY appliedAt DESC LIMIT 100")
    fun observeHistoryJobs(): Flow<List<JobEntity>>

    @Query("SELECT * FROM jobs")
    suspend fun getAllJobsSnapshot(): List<JobEntity>

    @Query("SELECT uid FROM jobs")
    suspend fun getAllKnownUids(): List<String>

    @Query("SELECT * FROM jobs WHERE uid = :uid LIMIT 1")
    suspend fun getById(uid: String): JobEntity?

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertNewJobs(jobs: List<JobEntity>)

    @Query("UPDATE jobs SET status = :status, cvPdfPath = :cvPath, coverLetterPdfPath = :clPath WHERE uid = :uid")
    suspend fun updateArtifacts(uid: String, status: JobStatus, cvPath: String?, clPath: String?)

    @Query("UPDATE jobs SET status = :status WHERE uid = :uid")
    suspend fun updateStatusOnly(uid: String, status: JobStatus)

    @Query("UPDATE jobs SET status = :status, appliedAt = :appliedAt, cvPdfPath = NULL, coverLetterPdfPath = NULL WHERE uid = :uid")
    suspend fun markFinalizedAndClearPaths(uid: String, status: JobStatus, appliedAt: Long?)

    @Query("DELETE FROM jobs WHERE status = 'IGNORED' AND discoveredAt < :cutoffMs")
    suspend fun purgeOldIgnored(cutoffMs: Long): Int
}

@Dao
interface CareerProfileDao {
    @Query("SELECT * FROM career_profile WHERE id = 1")
    fun observeProfile(): Flow<CareerProfileEntity?>

    @Query("SELECT * FROM career_profile WHERE id = 1")
    suspend fun getProfile(): CareerProfileEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveProfile(profile: CareerProfileEntity)
}

@Dao
interface MailEventDao {
    @Query("SELECT * FROM mail_events WHERE archived = 0 ORDER BY receivedAt DESC LIMIT 50")
    fun observePendingDrafts(): Flow<List<MailEventEntity>>

    @Query("SELECT messageId FROM mail_events")
    suspend fun getKnownMessageIds(): List<String>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAll(events: List<MailEventEntity>)

    @Query("UPDATE mail_events SET archived = 1 WHERE messageId = :id")
    suspend fun archive(id: String)
}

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

    @Query("SELECT s.* FROM skills s JOIN skills_fts fts ON s.rowid = fts.rowid WHERE skills_fts MATCH :ftsQuery ORDER BY s.isNative DESC, s.usageCount DESC LIMIT :limit")
    suspend fun searchFts(ftsQuery: String, limit: Int = 20): List<SkillEntity>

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
