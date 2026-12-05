package com.bennoura.laya.core.db

import android.content.Context
import android.os.Build
import android.os.Environment
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import java.io.File

@Database(
    entities = [
        JobEntity::class,
        CareerProfileEntity::class,
        MailEventEntity::class,
        ScienceReportEntity::class,
        SavedChatEntity::class,
        AiModelStateEntity::class,
        SkillEntity::class
    ],
    version = 3,
    exportSchema = true
)
abstract class LayaDatabase : RoomDatabase() {
    abstract fun jobDao(): JobDao
    abstract fun careerProfileDao(): CareerProfileDao
    abstract fun mailEventDao(): MailEventDao
    abstract fun scienceReportDao(): ScienceReportDao
    abstract fun savedChatDao(): SavedChatDao
    abstract fun aiQuotaDao(): AiQuotaDao
    abstract fun skillDao(): SkillDao

    companion object {
        private const val DB_NAME = "laya_unified.db"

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

        fun build(context: Context): LayaDatabase {
            val dbFile = resolveExternalDbFile(context)
            return Room.databaseBuilder(context.applicationContext, LayaDatabase::class.java, dbFile.absolutePath)
                .setDriver(BundledSQLiteDriver())
                .fallbackToDestructiveMigration()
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
