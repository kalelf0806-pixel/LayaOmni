package com.bennoura.laya.core.db

import android.content.Context
import android.os.Build
import android.os.Environment
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.bennoura.laya.core.storage.StorageGuard
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Database(
    entities = [
        ScienceReportEntity::class,
        SavedChatEntity::class,
        AiModelStateEntity::class,
        SkillEntity::class
    ],
    version = 6,
    exportSchema = true
)
abstract class LayaDatabase : RoomDatabase() {
    abstract fun scienceReportDao(): ScienceReportDao
    abstract fun savedChatDao(): SavedChatDao
    abstract fun aiQuotaDao(): AiQuotaDao
    abstract fun skillDao(): SkillDao

    companion object {
        private const val DB_NAME = "laya_unified.db"
        private const val MAX_BACKUPS = 5

        /**
         * ÉTAPE 4 — Vraies migrations Room. `fallbackToDestructiveMigration()`
         * est SUPPRIMÉ : aucune base n'est plus jamais effacée pour changer
         * de version.
         *
         * Historique : le schéma des entités n'a pas changé entre les
         * versions 1, 2, 3 et 4 de ce code (aucun fichier de schéma livré,
         * aucune migration écrite jusque-là) — les migrations sont donc des
         * transitions de version sans modification de structure. Room
         * vérifie le schéma résultant après chaque migration : si une base
         * ancienne ne correspond pas au schéma attendu, l'ouverture échoue
         * proprement AU LIEU de détruire les données, et la sauvegarde
         * préalable (voir [backupDbFile]) permet de restaurer manuellement.
         * Toute future évolution de schéma devra ajouter ici une migration
         * avec ses `ALTER TABLE` / `CREATE TABLE` explicites.
         */
        val MIGRATION_1_2: Migration = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // Schéma inchangé (voir commentaire ci-dessus).
            }
        }
        val MIGRATION_2_3: Migration = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // Schéma inchangé (voir commentaire ci-dessus).
            }
        }
        val MIGRATION_3_4: Migration = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // Schéma inchangé ; le passage en v4 établit la chaîne de
                // migrations et la sauvegarde préalable.
            }
        }
        /**
         * Extraction du module Emploi / Carrière / Outlook IMAP (2026-12-09) :
         * suppression propre des tables `jobs`, `career_profile` et
         * `mail_events` (DROP TABLE, qui supprime aussi leurs index) et
         * des compétences natives/seedées du module dans `skills`.
         * Les autres tables (science_reports, saved_chats, ai_quota_state,
         * skills) ne sont jamais touchées, et aucune base n'est effacée.
         */
        val MIGRATION_4_5: Migration = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("DROP TABLE IF EXISTS jobs")
                db.execSQL("DROP TABLE IF EXISTS career_profile")
                db.execSQL("DROP TABLE IF EXISTS mail_events")
                db.execSQL(
                    "DELETE FROM skills WHERE id IN " +
                        "('job_radar', 'imap_sync', 'voice_briefing', " +
                        "'cv_ats_diff', 'recruiter_reply', 'interview_coach', 'linkedin_opt')"
                )
            }
        }
        /**
         * ZÉRO mot-clé (2026-12-09) : la colonne `keywords` de `skills`
         * est supprimée — la décision sémantique ne lit que le nom et la
         * description en langage naturel. `DROP COLUMN` est supporté par
         * le SQLite livré (BundledSQLiteDriver, SQLite >= 3.35). Les
         * autres colonnes et tables ne sont pas touchées.
         */
        val MIGRATION_5_6: Migration = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE skills DROP COLUMN keywords")
            }
        }

        fun resolveExternalDbFile(context: Context): File {
            val hasAllFiles = Build.VERSION.SDK_INT < Build.VERSION_CODES.R || Environment.isExternalStorageManager()
            if (!hasAllFiles) {
                return context.applicationContext.getDatabasePath(DB_NAME)
            }
            val memDir = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                "LayaOmni/Memoire"
            ).apply { mkdirs() }
            val extDb = File(memDir, DB_NAME)

            // Migration automatique sans perte depuis /data/data/.../databases/laya_unified.db
            val internalDb = context.applicationContext.getDatabasePath(DB_NAME)
            if (internalDb.exists() && !extDb.exists()) {
                runCatching {
                    internalDb.copyTo(extDb, overwrite = false)
                    listOf("-wal", "-shm").forEach { suffix ->
                        val sidecar = File(internalDb.parentFile, DB_NAME + suffix)
                        if (sidecar.exists()) sidecar.copyTo(File(memDir, DB_NAME + suffix), overwrite = false)
                    }
                    internalDb.delete()
                    listOf("-wal", "-shm").forEach { File(internalDb.parentFile, DB_NAME + it).delete() }
                }
            }
            return extDb
        }

        /** Version `user_version` lue dans l'en-tête SQLite, sans modifier le fichier. */
        private fun readDbVersion(dbFile: File): Long {
            if (!dbFile.exists()) return 0L
            return runCatching {
                BundledSQLiteDriver().open(dbFile.absolutePath).use { conn ->
                    conn.prepare("PRAGMA user_version").use { st ->
                        if (st.step()) st.getLong(0) else 0L
                    }
                }
            }.getOrDefault(0L)
        }

        /**
         * Sauvegarde préalable de la base (fichier + journaux -wal/-shm)
         * dans `Download/LayaOmni/Memoire/backups/`, AVANT toute ouverture
         * par Room. Seules les [MAX_BACKUPS] plus récentes sont conservées.
         */
        private fun backupDbFile(dbFile: File, storageGuard: StorageGuard): File? {
            if (!dbFile.exists()) return null
            return runCatching {
                val oldVersion = readDbVersion(dbFile)
                val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
                val backupsDir = File(storageGuard.memoireDir, "backups").apply { mkdirs() }
                val backup = File(backupsDir, "laya_unified_v${oldVersion}_$stamp.db")
                dbFile.copyTo(backup, overwrite = false)
                listOf("-wal", "-shm").forEach { suffix ->
                    val sidecar = File(dbFile.parentFile, DB_NAME + suffix)
                    if (sidecar.exists()) {
                        sidecar.copyTo(File(backupsDir, "laya_unified_v${oldVersion}_$stamp.db$suffix"), overwrite = false)
                    }
                }
                // Rétention : garder les plus récentes.
                backupsDir.listFiles { f -> f.name.startsWith("laya_unified_v") && f.name.endsWith(".db") }
                    ?.sortedByDescending { it.lastModified() }
                    ?.drop(MAX_BACKUPS)
                    ?.forEach { old ->
                        old.delete()
                        listOf("-wal", "-shm").forEach { s -> File(old.parentFile, old.name + s).delete() }
                    }
                backup
            }.getOrNull()
        }

        fun build(context: Context): LayaDatabase = build(context, StorageGuard(context.applicationContext))

        fun build(context: Context, storageGuard: StorageGuard): LayaDatabase {
            val appContext = context.applicationContext
            // ZÉRO Android/data/ : sans MANAGE_EXTERNAL_STORAGE, la base
            // vit uniquement en RAM (aucune écriture en attendant).
            if (!storageGuard.isStorageReady) {
                return Room.inMemoryDatabaseBuilder(appContext, LayaDatabase::class.java)
                    .setDriver(BundledSQLiteDriver())
                    .addCallback(object : Callback() {
                        override fun onOpen(db: SupportSQLiteDatabase) {
                            db.execSQL("PRAGMA cache_size = -4000;")
                            db.execSQL("PRAGMA temp_store = MEMORY;")
                            db.execSQL("PRAGMA auto_vacuum = INCREMENTAL;")
                        }
                    })
                    .build()
            }
            val dbFile = resolveExternalDbFile(appContext)
            backupDbFile(dbFile, storageGuard)
            return Room.databaseBuilder(appContext, LayaDatabase::class.java, dbFile.absolutePath)
                .setDriver(BundledSQLiteDriver())
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6)
                .addCallback(object : Callback() {
                    override fun onOpen(db: SupportSQLiteDatabase) {
                        db.execSQL("PRAGMA cache_size = -4000;")
                        db.execSQL("PRAGMA temp_store = MEMORY;")
                        db.execSQL("PRAGMA auto_vacuum = INCREMENTAL;")
                    }
                })
                .build()
        }
    }
}
