package com.homestock.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

/** One row of [ObjetDao.observeCountsByEmplacement] (a query result, not a table). */
data class EmplacementObjetCount(
    val emplacementId: Long,
    val nb: Int,
)

@Dao
interface ZoneDao {
    @Query("SELECT * FROM zones ORDER BY ordre, id")
    fun observeAll(): Flow<List<ZoneEntity>>

    @Query("SELECT * FROM zones WHERE id = :id")
    suspend fun getById(id: Long): ZoneEntity?

    @Query("SELECT * FROM zones")
    suspend fun getAllOnce(): List<ZoneEntity>

    @Query("SELECT id FROM zones")
    suspend fun getAllIds(): List<Long>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(zones: List<ZoneEntity>)

    /** Callers must chunk [ids] (SQLite caps bound variables at 999 on API 30). */
    @Query("DELETE FROM zones WHERE id IN (:ids)")
    suspend fun deleteByIds(ids: List<Long>)
}

@Dao
interface EmplacementDao {
    @Query("SELECT * FROM emplacements ORDER BY nomEmplacement")
    fun observeAll(): Flow<List<EmplacementEntity>>

    @Query("SELECT * FROM emplacements WHERE zoneId = :zoneId ORDER BY nomEmplacement")
    fun observeByZone(zoneId: Long): Flow<List<EmplacementEntity>>

    @Query("SELECT * FROM emplacements WHERE id = :id")
    suspend fun getById(id: Long): EmplacementEntity?

    @Query("SELECT COUNT(*) FROM emplacements WHERE zoneId = :zoneId")
    suspend fun countByZone(zoneId: Long): Int

    @Query("SELECT * FROM emplacements")
    suspend fun getAllOnce(): List<EmplacementEntity>

    @Query("SELECT id FROM emplacements")
    suspend fun getAllIds(): List<Long>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(items: List<EmplacementEntity>)

    /** Callers must chunk [ids] (SQLite caps bound variables at 999 on API 30). */
    @Query("DELETE FROM emplacements WHERE id IN (:ids)")
    suspend fun deleteByIds(ids: List<Long>)
}

@Dao
interface ObjetDao {
    @Query("SELECT * FROM objets WHERE pendingDelete = 0 ORDER BY dateModification DESC")
    fun observeAll(): Flow<List<ObjetEntity>>

    @Query(
        "SELECT * FROM objets WHERE pendingDelete = 0 ORDER BY dateAjout DESC LIMIT :limit"
    )
    fun observeRecent(limit: Int): Flow<List<ObjetEntity>>

    @Query(
        "SELECT o.* FROM objets o JOIN emplacements e ON o.emplacementId = e.id " +
            "WHERE e.zoneId = :zoneId AND o.pendingDelete = 0 ORDER BY o.nom"
    )
    fun observeByZone(zoneId: Long): Flow<List<ObjetEntity>>

    @Query(
        "SELECT * FROM objets WHERE categorie = :categorie AND pendingDelete = 0 " +
            "ORDER BY nom"
    )
    fun observeByCategorie(categorie: String): Flow<List<ObjetEntity>>

    @Query(
        "SELECT * FROM objets WHERE categorie = :categorie AND pendingDelete = 0 " +
            "ORDER BY vinDomaine, vinAppellation"
    )
    fun observeWines(categorie: String): Flow<List<ObjetEntity>>

    @Query(
        "SELECT * FROM objets WHERE dateExpiration IS NOT NULL " +
            "AND dateExpiration <= :before AND pendingDelete = 0 ORDER BY dateExpiration"
    )
    fun observeExpiringSoon(before: Long): Flow<List<ObjetEntity>>

    @Query("SELECT * FROM objets WHERE localId = :localId")
    suspend fun getByLocalId(localId: Long): ObjetEntity?

    @Query("SELECT * FROM objets WHERE localId = :localId")
    fun observeByLocalId(localId: Long): Flow<ObjetEntity?>

    /** Objets stored in one emplacement (fiche: « Aussi dans cet emplacement »). */
    @Query(
        "SELECT * FROM objets WHERE emplacementId = :emplacementId AND pendingDelete = 0 " +
            "ORDER BY nom COLLATE NOCASE"
    )
    fun observeByEmplacement(emplacementId: Long): Flow<List<ObjetEntity>>

    /** Order is not guaranteed: callers re-order by [localIds]. */
    @Query("SELECT * FROM objets WHERE localId IN (:localIds) AND pendingDelete = 0")
    fun observeByLocalIds(localIds: List<Long>): Flow<List<ObjetEntity>>

    /** Rows created/edited/deleted on this phone that the NAS has not acknowledged yet. */
    @Query("SELECT COUNT(*) FROM objets WHERE pendingSync = 1 OR pendingDelete = 1")
    fun observePendingCount(): Flow<Int>

    @Query("SELECT * FROM objets WHERE serverId = :serverId")
    suspend fun getByServerId(serverId: Long): ObjetEntity?

    @Query("SELECT COUNT(*) FROM objets WHERE emplacementId = :emplacementId AND pendingDelete = 0")
    suspend fun countByEmplacement(emplacementId: Long): Int

    /** How many objets each emplacement holds (« Maison » counts, works offline). */
    @Query(
        "SELECT emplacementId, COUNT(*) AS nb FROM objets WHERE pendingDelete = 0 " +
            "GROUP BY emplacementId"
    )
    fun observeCountsByEmplacement(): Flow<List<EmplacementObjetCount>>

    @Query("SELECT * FROM objets WHERE pendingSync = 1 OR pendingDelete = 1")
    suspend fun getPending(): List<ObjetEntity>

    @Query("SELECT * FROM objets WHERE pendingDelete = 0")
    suspend fun getAllOnce(): List<ObjetEntity>

    @Query(
        "SELECT * FROM objets WHERE dateExpiration IS NOT NULL " +
            "AND dateExpiration <= :before AND pendingDelete = 0 ORDER BY dateExpiration"
    )
    suspend fun expiringBefore(before: Long): List<ObjetEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(objet: ObjetEntity): Long

    @Update
    suspend fun update(objet: ObjetEntity)

    @Query("DELETE FROM objets WHERE localId = :localId")
    suspend fun deleteByLocalId(localId: Long)

    /** Server ids of rows fully in sync with the NAS (never the pending ones). */
    @Query(
        "SELECT serverId FROM objets WHERE serverId IS NOT NULL " +
            "AND pendingSync = 0 AND pendingDelete = 0"
    )
    suspend fun getSyncedServerIds(): List<Long>

    /**
     * Drops synced rows whose server id disappeared from the NAS. Rows with
     * local-only changes (pendingSync / pendingDelete) are never touched.
     * Callers must chunk [serverIds] (SQLite caps bound variables at 999 on API 30).
     */
    @Query(
        "DELETE FROM objets WHERE serverId IN (:serverIds) " +
            "AND pendingSync = 0 AND pendingDelete = 0"
    )
    suspend fun deleteSyncedByServerIds(serverIds: List<Long>)
}
