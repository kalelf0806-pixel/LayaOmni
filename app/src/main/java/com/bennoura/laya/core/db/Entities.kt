package com.bennoura.laya.core.db

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.Fts5

enum class JobStatus { NEW, PDF_READY, APPLIED, ACK_RECEIVED, INTERVIEW, REJECTED, IGNORED }

@Entity(tableName = "jobs", indices = [Index("status"), Index("score")])
data class JobEntity(
    @PrimaryKey val uid: String,
    val source: String,
    val title: String,
    val company: String,
    val location: String,
    val url: String,
    val summary: String,
    val matchedKeywords: String,
    val score: Int,
    val status: JobStatus = JobStatus.NEW,
    val discoveredAt: Long = System.currentTimeMillis(),
    val appliedAt: Long? = null,
    val cvPdfPath: String? = null,
    val coverLetterPdfPath: String? = null
)

@Entity(tableName = "career_profile")
data class CareerProfileEntity(
    @PrimaryKey val id: Int = 1,
    val fullName: String,
    val contactLine: String,
    val address: String,
    val availabilityBadge: String,
    val corpusText: String,
    val updatedAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "mail_events", indices = [Index("archived"), Index("category")])
data class MailEventEntity(
    @PrimaryKey val messageId: String,
    val linkedJobUid: String?,
    val sender: String,
    val replyTo: String,
    val subject: String,
    val category: String,
    val entreprise: String,
    val poste: String,
    val summary: String,
    val draftDirect: String,
    val draftNegotiation: String,
    val draftTechnical: String,
    val tacticalAdvice: String,
    val archived: Boolean = false,
    val receivedAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "science_reports", indices = [Index("createdAt")])
data class ScienceReportEntity(
    @PrimaryKey val id: String,
    val query: String,
    val docCount: Int,
    val tokensEstimate: Int,
    val markdownPath: String,
    val pdfPath: String?,
    val preview: String,
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "saved_chats", indices = [Index("savedAt")])
data class SavedChatEntity(
    @PrimaryKey val id: String,
    val title: String,
    val markdownBody: String,
    val filePath: String,
    val savedAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "ai_quota_state")
data class AiModelStateEntity(
    @PrimaryKey val modelKey: String, // keyHash|modelId pour gerer plusieurs cles API
    val pacificDay: String,
    val dailyCount: Int = 0,
    val dailyBlocked: Boolean = false,
    val cooldownUntilMs: Long = 0L,
    val minuteCallsJson: String = "[]"
)

@Entity(tableName = "skills", indices = [Index("domain"), Index("isDynamic")])
data class SkillEntity(
    @PrimaryKey val id: String,
    val name: String,
    val domain: String,
    val description: String,
    val keywords: String,
    val defaultArg: String = "",
    val isNative: Boolean = false,
    val isDynamic: Boolean = false,
    val workflowJson: String? = null,
    val offlineCapable: Boolean = false,
    val usageCount: Int = 0
)

@Fts5(contentEntity = SkillEntity::class)
@Entity(tableName = "skills_fts")
data class SkillFtsEntity(
    @PrimaryKey
    @ColumnInfo(name = "rowid")
    val rowid: Long,
    val name: String,
    val domain: String,
    val description: String,
    val keywords: String
)
