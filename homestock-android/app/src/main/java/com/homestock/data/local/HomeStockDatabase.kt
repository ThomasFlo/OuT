package com.homestock.data.local

import androidx.room.Database
import androidx.room.RoomDatabase

@Database(
    entities = [ZoneEntity::class, EmplacementEntity::class, ObjetEntity::class],
    version = 1,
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
}
