package com.homestock.data.local

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [ZoneEntity::class, EmplacementEntity::class, ObjetEntity::class],
    version = 2,
    // Schema JSON goes to app/schemas (see room.schemaLocation in
    // build.gradle.kts). Commit it: any future version bump MUST ship a
    // Migration written against it — there is no destructive fallback, so
    // local-only (pendingSync / pendingDelete) rows are never wiped.
    exportSchema = true,
)
abstract class HomeStockDatabase : RoomDatabase() {
    abstract fun zoneDao(): ZoneDao
    abstract fun emplacementDao(): EmplacementDao
    abstract fun objetDao(): ObjetDao

    companion object {
        /**
         * v1 → v2: ZoneEntity.site (String?, no @ColumnInfo default), i.e. a
         * nullable TEXT column without default. Additive only: every existing
         * row (including objets not yet pushed to the NAS) is kept; zones get
         * site = NULL ("Chez nous") until the next sync fills it.
         */
        val MIGRATION_1_2: Migration = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE zones ADD COLUMN site TEXT")
            }
        }

        /** Every migration, in order; registered in AppModule.provideDatabase. */
        val MIGRATIONS: Array<Migration> = arrayOf(MIGRATION_1_2)
    }
}
