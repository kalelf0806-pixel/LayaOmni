package com.bennoura.laya.core.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.driver.bundled.BundledSQLiteDriver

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
    version = 2,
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
        fun build(context: Context): LayaDatabase =
            Room.databaseBuilder(context.applicationContext, LayaDatabase::class.java, "laya_unified.db")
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
