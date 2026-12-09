package com.bennoura.laya.core.db

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

// Extraction du module Emploi / Carrière / Outlook IMAP (2026-12-09) :
// JobEntity, CareerProfileEntity et MailEventEntity sont supprimées.
// Leurs tables sont effacées par MIGRATION_4_5 dans LayaDatabase.kt ;
// les autres tables ne sont pas touchées.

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
    // ZÉRO mot-clé (2026-12-09) : la colonne `keywords` a été supprimée
    // par MIGRATION_5_6. La décision sémantique (Cloud ou Gemma Decision)
    // ne lit que `name` + `description` en langage naturel.
    val defaultArg: String = "",
    val isNative: Boolean = false,
    val isDynamic: Boolean = false,
    val workflowJson: String? = null,
    val offlineCapable: Boolean = false,
    val usageCount: Int = 0
)
