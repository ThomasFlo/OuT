package com.homestock.data.repository

import androidx.room.withTransaction
import com.google.gson.Gson
import com.google.gson.JsonParser
import com.homestock.data.local.EmplacementDao
import com.homestock.data.local.EmplacementEntity
import com.homestock.data.local.HomeStockDatabase
import com.homestock.data.local.ObjetDao
import com.homestock.data.local.ObjetEntity
import com.homestock.data.local.ZoneDao
import com.homestock.data.local.ZoneEntity
import com.homestock.data.remote.ApiService
import com.homestock.data.remote.ENRICH_STREAM_CLIENT
import com.homestock.data.remote.ENRICH_STREAM_INTERRUPTED
import com.homestock.data.remote.HostSelectionInterceptor
import com.homestock.data.remote.RealtimeClient
import com.homestock.data.remote.WINE_TIER_STANDARD
import com.homestock.data.remote.WineEnrichEvent
import com.homestock.data.remote.apiErrorMessage
import com.homestock.data.remote.dto.CategoryDto
import com.homestock.data.remote.dto.CategoryRequest
import com.homestock.data.remote.dto.EmplacementRequest
import com.homestock.data.remote.dto.EnrichBatchRequest
import com.homestock.data.remote.dto.EnrichBatchResponseDto
import com.homestock.data.remote.dto.ObjetDto
import com.homestock.data.remote.dto.SearchRequest
import com.homestock.data.remote.dto.VinDto
import com.homestock.data.remote.dto.WineEnrichInfoDto
import com.homestock.data.remote.dto.WinePriorityDto
import com.homestock.data.remote.dto.WineScanResponseDto
import com.homestock.data.remote.dto.WineStats
import com.homestock.data.remote.dto.ZoneRequest
import com.homestock.data.remote.parseWineEnrichEvent
import com.homestock.domain.model.Categories
import com.homestock.domain.model.SearchResult
import com.homestock.util.normalizeForSearch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import retrofit2.HttpException
import java.io.IOException
import javax.inject.Inject
import javax.inject.Named
import javax.inject.Singleton

/**
 * Thrown by [HomeStockRepository.saveObjet] when the objet IS saved on this
 * phone (Room row with pendingSync = true, pushed automatically on the next
 * successful sync) but the NAS write failed. [message] is user-facing French.
 * Saving the same form again is safe: it reuses the same local row.
 */
class ObjetNotSyncedException(
    val localId: Long,
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause)

@Singleton
class HomeStockRepository @Inject constructor(
    private val api: ApiService,
    private val database: HomeStockDatabase,
    private val zoneDao: ZoneDao,
    private val emplacementDao: EmplacementDao,
    private val objetDao: ObjetDao,
    private val realtime: RealtimeClient,
    private val host: HostSelectionInterceptor,
    private val gson: Gson,
    @Named(ENRICH_STREAM_CLIENT) private val streamClient: OkHttpClient,
    private val scope: CoroutineScope,
) {
    val connected: StateFlow<Boolean> get() = realtime.connected

    private val _categories = MutableStateFlow(Categories.ALL)
    val categories: StateFlow<List<String>> = _categories.asStateFlow()

    // Richer category list (id + protected flag + object count) for the
    // management screen. Categories are not cached in Room, so this is an
    // in-memory snapshot refreshed from the server.
    private val _categoriesDetailed = MutableStateFlow<List<CategoryDto>>(emptyList())
    val categoriesDetailed: StateFlow<List<CategoryDto>> = _categoriesDetailed.asStateFlow()

    /**
     * Serialises every path that writes objets to the NAS (save, delete,
     * push of the offline queue, full refresh). Without it a WebSocket-
     * triggered refresh could re-POST a row whose own POST was still in
     * flight, duplicating the objet on the server.
     *
     * Not reentrant: public entry points take it once and only call the
     * `*Locked` helpers, which never take it again.
     */
    private val syncMutex = Mutex()

    /**
     * Last brand-new objet whose NAS write failed (draft content → its local
     * row id). Lets a second tap on "Enregistrer" with the same form reuse
     * that row instead of queuing a duplicate. Guarded by [syncMutex].
     */
    private var lastUnsyncedDraft: Pair<ObjetEntity, Long>? = null

    /** Number of objets changed on this phone and not yet acknowledged by the NAS. */
    val pendingSyncCount: Flow<Int> = objetDao.observePendingCount().distinctUntilChanged()

    /**
     * Local ids of objets the user just deleted and that are waiting for the
     * end of their « Annuler » window (see UndoableActions): hidden from
     * every observed list, search and fiche, but still untouched in Room. In
     * memory only, so after a process death they are simply visible again.
     */
    private val hiddenObjets = MutableStateFlow<Set<Long>>(emptySet())

    /** See [hideObjet]; for lists kept as snapshots (search results). */
    val hiddenObjetIds: StateFlow<Set<Long>> = hiddenObjets.asStateFlow()

    fun hideObjet(localId: Long) = hiddenObjets.update { it + localId }

    fun unhideObjet(localId: Long) = hiddenObjets.update { it - localId }

    private fun Flow<List<ObjetEntity>>.withoutHidden(): Flow<List<ObjetEntity>> =
        combine(this, hiddenObjets) { rows, hidden ->
            if (hidden.isEmpty()) rows else rows.filterNot { it.localId in hidden }
        }

    private fun isHidden(localId: Long): Boolean = localId in hiddenObjets.value

    init {
        // Any server-side change triggers a local refresh. conflate(): a
        // burst of events while a refresh runs collapses into one more
        // refresh instead of a queue of identical ones.
        scope.launch {
            realtime.events.conflate().collect { runCatching { refreshAll() } }
        }
    }

    // ----- Observed flows (offline-first source of truth) -----
    fun observeZones(): Flow<List<ZoneEntity>> = zoneDao.observeAll()
    fun observeEmplacements(zoneId: Long): Flow<List<EmplacementEntity>> =
        emplacementDao.observeByZone(zoneId)
    fun observeAllEmplacements(): Flow<List<EmplacementEntity>> = emplacementDao.observeAll()
    fun observeObjetsByZone(zoneId: Long): Flow<List<ObjetEntity>> =
        objetDao.observeByZone(zoneId).withoutHidden()
    fun observeObjetsByCategorie(categorie: String): Flow<List<ObjetEntity>> =
        objetDao.observeByCategorie(categorie).withoutHidden()
    fun observeRecent(limit: Int = 5): Flow<List<ObjetEntity>> =
        objetDao.observeRecent(limit).withoutHidden()
    fun observeExpiringSoon(withinDays: Int = 7): Flow<List<ObjetEntity>> =
        objetDao.observeExpiringSoon(System.currentTimeMillis() + withinDays * 86_400_000L)
            .withoutHidden()
    fun observeWines(): Flow<List<ObjetEntity>> =
        objetDao.observeWines(Categories.WINE).withoutHidden()
    fun observeObjetsByEmplacement(emplacementId: Long): Flow<List<ObjetEntity>> =
        objetDao.observeByEmplacement(emplacementId).withoutHidden()

    /** emplacementId → number of objets stored there (local cache, works offline). */
    fun observeObjetCountsByEmplacement(): Flow<Map<Long, Int>> =
        objetDao.observeCountsByEmplacement().map { rows -> rows.associate { it.emplacementId to it.nb } }

    /**
     * The given objets in the order of [localIds] (« Consultés récemment »);
     * ids that no longer exist are skipped.
     */
    fun observeObjetsByLocalIds(localIds: List<Long>): Flow<List<ObjetEntity>> =
        objetDao.observeByLocalIds(localIds).withoutHidden().map { rows ->
            val byId = rows.associateBy { it.localId }
            localIds.mapNotNull { byId[it] }
        }

    /**
     * Live view of one objet. Emits `null` when the row does not exist, is
     * queued for deletion, or is in its « Annuler » window (deleted on this
     * phone).
     */
    fun observeObjet(localId: Long): Flow<ObjetEntity?> =
        combine(objetDao.observeByLocalId(localId), hiddenObjets) { row, hidden ->
            row?.takeUnless { it.pendingDelete || it.localId in hidden }
        }.distinctUntilChanged()

    suspend fun expiringWithin(days: Int): List<ObjetEntity> =
        objetDao.expiringBefore(System.currentTimeMillis() + days * 86_400_000L)

    suspend fun getEmplacement(id: Long): EmplacementEntity? = emplacementDao.getById(id)
    suspend fun getZone(id: Long): ZoneEntity? = zoneDao.getById(id)
    suspend fun getObjet(localId: Long): ObjetEntity? = objetDao.getByLocalId(localId)

    /** Local copy of a server objet (null if not cached or deleted on this phone). */
    suspend fun getObjetByServerId(serverId: Long): ObjetEntity? =
        objetDao.getByServerId(serverId)?.takeUnless { it.pendingDelete }

    /** Site of the zone holding [emplacementId] (null = home or unknown). */
    private suspend fun siteOfEmplacement(emplacementId: Long): String? =
        emplacementDao.getById(emplacementId)?.let { zoneDao.getById(it.zoneId)?.site }

    // ----- Realtime control -----
    fun connectRealtime() = realtime.connect(host.baseWsUrl())
    fun disconnectRealtime() = realtime.disconnect()

    // ----- Sync -----
    suspend fun refreshAll() {
        syncMutex.withLock { refreshAllLocked() }
        refreshCategoryLists()
    }

    private suspend fun refreshAllLocked() {
        pushPendingLocked()

        // Download everything first, then apply it in one transaction: a
        // network error half-way leaves the local cache untouched, and the
        // UI gets one invalidation instead of one per row.
        val zones = api.getZones().map { it.toEntity() }
        val emplacements = api.getEmplacements().map { it.toEntity() }
        val (objets, objetsComplete) = fetchAllObjets()

        database.withTransaction {
            zoneDao.upsertAll(zones)
            // Guard: if the server returns nothing (transient error or fresh
            // install), do NOT wipe the local cache.
            if (zones.isNotEmpty()) {
                val keep = zones.mapTo(HashSet()) { it.id }
                zoneDao.getAllIds().filterNot { it in keep }
                    .chunked(SQL_CHUNK).forEach { zoneDao.deleteByIds(it) }
            }

            emplacementDao.upsertAll(emplacements)
            if (emplacements.isNotEmpty()) {
                val keep = emplacements.mapTo(HashSet()) { it.id }
                emplacementDao.getAllIds().filterNot { it in keep }
                    .chunked(SQL_CHUNK).forEach { emplacementDao.deleteByIds(it) }
            }

            for (dto in objets) {
                val existing = objetDao.getByServerId(dto.id)
                // Local edits / deletions the NAS has not acknowledged yet
                // win over the server copy until they are pushed.
                if (existing != null && (existing.pendingSync || existing.pendingDelete)) continue
                val fresh = dto.toEntity(existing?.localId ?: 0)
                if (fresh != existing) objetDao.insert(fresh)
            }
            // Only prune when we are sure we saw the whole server list.
            if (objetsComplete && objets.isNotEmpty()) {
                val keep = objets.mapTo(HashSet()) { it.id }
                objetDao.getSyncedServerIds().filterNot { it in keep }
                    .chunked(SQL_CHUNK).forEach { objetDao.deleteSyncedByServerIds(it) }
            }
        }
    }

    /**
     * Pages through `GET /objets?limit=…&offset=…` (server orders by id ASC)
     * until a short page. Returns the objets and whether the list is known
     * to be complete. Stops early — incomplete, so the caller must NOT prune
     * local rows — when a page brings no id we haven't seen (old server
     * ignoring `offset`: every page identical) or after [MAX_OBJET_PAGES].
     */
    private suspend fun fetchAllObjets(): Pair<List<ObjetDto>, Boolean> {
        val all = ArrayList<ObjetDto>()
        val seen = HashSet<Long>()
        var offset = 0
        repeat(MAX_OBJET_PAGES) {
            val batch = api.getObjets(limit = OBJET_PAGE_SIZE, offset = offset)
            var added = 0
            for (dto in batch) {
                if (seen.add(dto.id)) {
                    all += dto
                    added++
                }
            }
            if (batch.size < OBJET_PAGE_SIZE) return all to true
            if (added == 0) return all to false
            offset += batch.size
        }
        return all to false
    }

    private suspend fun refreshCategoryLists() {
        runCatching {
            val cats = api.getCategoryList()
            _categoriesDetailed.value = cats
            _categories.value = cats.map { it.nom }
        }.onFailure {
            // Fall back to the legacy flat endpoint if the new one is missing.
            runCatching { _categories.value = api.getCategories() }
        }
    }

    /** Pull just the detailed category list (used by the management screen). */
    suspend fun refreshCategories() {
        runCatching {
            val cats = api.getCategoryList()
            _categoriesDetailed.value = cats
            _categories.value = cats.map { it.nom }
        }
    }

    suspend fun createCategory(nom: String) {
        api.createCategory(CategoryRequest(nom))
        refreshCategories()
    }

    suspend fun renameCategory(id: Long, nom: String) {
        api.updateCategory(id, CategoryRequest(nom))
        refreshAll()
    }

    suspend fun deleteCategory(id: Long) {
        api.deleteCategory(id)
        refreshCategories()
    }

    suspend fun migrateCategory(sourceId: Long, targetId: Long, deleteSource: Boolean) {
        api.migrateCategory(sourceId, targetId, deleteSource)
        refreshAll()
    }

    suspend fun reorderCategories(orderedIds: List<Long>) {
        api.reorderCategories(orderedIds)
        refreshCategories()
    }

    /**
     * Push locally-queued changes made while offline (last-write-wins server
     * side). Caller must hold [syncMutex].
     *
     * @throws IOException when the NAS is unreachable (everything stays
     * queued; the refresh would fail the same way, so it stops right away).
     */
    private suspend fun pushPendingLocked() {
        for (pending in objetDao.getPending()) {
            try {
                // Once a request is on the wire, finish it and record the
                // answer even if the caller goes away: a POST whose response
                // is dropped would be re-POSTed later (duplicate).
                withContext(NonCancellable) { pushOneLocked(pending) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                // NAS unreachable: the other rows would each wait for the
                // same timeout. Everything stays queued for the next sync.
                throw e
            } catch (e: Exception) {
                // Rejected by the server (HTTP error) or unreadable answer:
                // keep this row queued and try the others.
            }
        }
    }

    private suspend fun pushOneLocked(pending: ObjetEntity) {
        val serverId = pending.serverId
        when {
            pending.pendingDelete && serverId != null -> {
                deleteRemote(serverId)
                objetDao.deleteByLocalId(pending.localId)
            }
            // Never reached the NAS: the local row is the whole objet.
            pending.pendingDelete -> objetDao.deleteByLocalId(pending.localId)
            else -> writeRemoteLocked(pending)
        }
    }

    /** POST (new) or PUT (known) one row, then store the server's copy. */
    private suspend fun writeRemoteLocked(row: ObjetEntity) {
        val request = row.toRequest()
        val serverId = row.serverId
        val saved = if (serverId == null) {
            api.createObjet(request)
        } else {
            try {
                api.updateObjet(serverId, request)
            } catch (e: HttpException) {
                // Deleted from the other phone meanwhile: re-create it rather
                // than silently dropping an edit that only exists here.
                if (e.code() == 404) api.createObjet(request) else throw e
            }
        }
        objetDao.insert(saved.toEntity(row.localId))
    }

    /** DELETE on the NAS; "already gone" (404) counts as success. */
    private suspend fun deleteRemote(serverId: Long) {
        try {
            api.deleteObjet(serverId)
        } catch (e: HttpException) {
            if (e.code() != 404) throw e
        }
    }

    // ----- Objets CRUD (offline-first) -----

    /**
     * Saves [entity] in Room (queued, pendingSync = true) then writes it to
     * the NAS. Returns the local id once the NAS has it.
     *
     * @throws ObjetNotSyncedException when the NAS write failed: the objet is
     * safe on this phone and stays queued; its message explains it to the user.
     */
    suspend fun saveObjet(entity: ObjetEntity): Long =
        // NonCancellable: leaving the screen mid-save must neither lose the
        // row nor abandon a POST whose answer we need (duplicate otherwise).
        withContext(NonCancellable) {
            syncMutex.withLock { saveObjetLocked(entity) }
        }

    private suspend fun saveObjetLocked(entity: ObjetEntity): Long {
        val isNewDraft = entity.localId == 0L && entity.serverId == null
        val draftKey = entity.draftKey()
        val retryId = lastUnsyncedDraft
            ?.takeIf { isNewDraft && it.first == draftKey }
            ?.second
            ?.takeIf { objetDao.getByLocalId(it) != null }
        val localId = retryId ?: entity.localId
        val current = if (localId != 0L) objetDao.getByLocalId(localId) else null

        val queued = entity.copy(
            localId = localId,
            // The offline queue may have given this row a server id since
            // the form was opened: reuse it so we PUT instead of POSTing a
            // second copy.
            serverId = entity.serverId ?: current?.serverId,
            dateModification = System.currentTimeMillis(),
            pendingSync = true,
            pendingDelete = false,
        )
        val rowId = objetDao.insert(queued)

        try {
            writeRemoteLocked(queued.copy(localId = rowId))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (isNewDraft) lastUnsyncedDraft = draftKey to rowId
            throw ObjetNotSyncedException(rowId, notSyncedMessage(e), e)
        }
        if (lastUnsyncedDraft?.second == rowId) lastUnsyncedDraft = null
        return rowId
    }

    private fun notSyncedMessage(e: Throwable): String {
        val base = "Enregistré sur ce téléphone, mais pas encore sur le NAS"
        return if (e is HttpException) {
            val detail = apiErrorMessage(e) ?: "HTTP ${e.code()}"
            "$base : le serveur a refusé ($detail). " +
                "L'envoi sera retenté à chaque synchronisation."
        } else {
            "$base (NAS injoignable). " +
                "Il sera envoyé automatiquement dès que la connexion reviendra."
        }
    }

    /**
     * Deletes an objet. Never throws for network reasons: when the NAS is
     * unreachable the row is hidden (pendingDelete) and the deletion is
     * pushed on the next successful sync.
     */
    suspend fun deleteObjet(entity: ObjetEntity) {
        withContext(NonCancellable) {
            syncMutex.withLock { deleteObjetLocked(entity) }
        }
    }

    private suspend fun deleteObjetLocked(entity: ObjetEntity) {
        // Re-read: the offline queue may have pushed the row (and given it a
        // server id) since the caller loaded it.
        val current = objetDao.getByLocalId(entity.localId)
        val serverId = current?.serverId ?: entity.serverId
        if (lastUnsyncedDraft?.second == entity.localId) lastUnsyncedDraft = null
        if (serverId == null) {
            // Never reached the NAS: dropping the local row is the whole delete.
            objetDao.deleteByLocalId(entity.localId)
            return
        }
        if (current != null) {
            objetDao.insert(current.copy(serverId = serverId, pendingDelete = true))
        }
        try {
            deleteRemote(serverId)
            objetDao.deleteByLocalId(entity.localId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Stays pendingDelete (hidden everywhere); pushed on next sync.
        }
    }

    // ----- Zones / Emplacements (LAN, online operations + refresh) -----

    /**
     * Creates a zone; [site] null/blank = home ("Chez nous"). Returns the new
     * zone's id. The zone is in Room when this returns, even if the refresh
     * that follows fails.
     */
    suspend fun createZone(
        nom: String,
        icone: String,
        couleur: String,
        site: String? = null,
    ): Long {
        val dto = api.createZone(
            ZoneRequest(
                nom = nom,
                icone = icone,
                couleur = couleur,
                site = site?.trim()?.takeIf { it.isNotEmpty() },
            ),
        )
        zoneDao.upsertAll(listOf(dto.toEntity()))
        runCatching { refreshAll() }
        return dto.id
    }

    suspend fun updateZone(zone: ZoneEntity) {
        api.updateZone(zone.id, zone.toRequest())
        refreshAll()
    }

    /**
     * « Couleurs distinctes automatiques » (an explicit user action in
     * Maison): gives each zone of [colors] (id → hex) its new colour through
     * the same PUT /zones/{id} as [updateZone], every other field unchanged,
     * then refreshes once. A zone whose colour is no longer [onlyIfColor]
     * (changed meanwhile, e.g. on the other phone) is left alone. Returns
     * how many zones were recoloured; a failure stops there (the zones
     * already done keep their new colour) and is rethrown.
     */
    suspend fun updateZoneColors(colors: Map<Long, String>, onlyIfColor: String): Int {
        var done = 0
        try {
            for ((id, couleur) in colors) {
                val zone = zoneDao.getById(id) ?: continue
                if (!zone.couleur.equals(onlyIfColor, ignoreCase = true)) continue
                api.updateZone(id, zone.copy(couleur = couleur).toRequest())
                done++
            }
        } finally {
            if (done > 0) runCatching { refreshAll() }
        }
        return done
    }

    private fun ZoneEntity.toRequest() = ZoneRequest(
        nom = nom,
        icone = icone,
        couleur = couleur,
        actif = actif,
        ordre = ordre,
        // "" (never null, which Gson would drop) so that a zone moved
        // back home is cleared on the server.
        site = site?.trim().orEmpty(),
    )

    suspend fun deleteZone(id: Long) {
        api.deleteZone(id)
        refreshAll()
    }

    /**
     * Reassigns every emplacement of [sourceId] to [targetId], optionally
     * deleting the source zone once empty. Used by the UI when a non-empty
     * zone needs to be removed.
     */
    suspend fun migrateZone(sourceId: Long, targetId: Long, deleteSource: Boolean) {
        api.migrateZone(sourceId, targetId, deleteSource)
        refreshAll()
    }

    suspend fun reorderZones(orderedIds: List<Long>) {
        api.reorderZones(orderedIds)
        refreshAll()
    }

    /** Local count of emplacements belonging to a zone (for UI decisions). */
    suspend fun countEmplacements(zoneId: Long): Int = emplacementDao.countByZone(zoneId)

    suspend fun deleteEmplacement(id: Long) {
        api.deleteEmplacement(id)
        refreshAll()
    }

    suspend fun migrateEmplacement(sourceId: Long, targetId: Long, deleteSource: Boolean) {
        api.migrateEmplacement(sourceId, targetId, deleteSource)
        refreshAll()
    }

    suspend fun updateEmplacement(emp: EmplacementEntity) {
        api.updateEmplacement(
            emp.id,
            EmplacementRequest(
                zoneId = emp.zoneId,
                nomEmplacement = emp.nomEmplacement,
                description = emp.description,
                photoUrl = emp.photoUrl,
            ),
        )
        refreshAll()
    }

    /** Local count of objets in an emplacement (used to decide which dialog to show). */
    suspend fun countObjetsForEmplacement(emplacementId: Long): Int =
        objetDao.countByEmplacement(emplacementId)

    suspend fun createEmplacement(zoneId: Long, nom: String, description: String?, photoUrl: String?): EmplacementEntity =
        // Under the sync lock so a concurrent refresh (which downloaded the
        // emplacement list before this POST) can't prune the new row.
        syncMutex.withLock {
            val dto = api.createEmplacement(
                EmplacementRequest(zoneId = zoneId, nomEmplacement = nom, description = description, photoUrl = photoUrl),
            )
            val entity = dto.toEntity()
            emplacementDao.upsertAll(listOf(entity))
            entity
        }

    // ----- Search -----

    /**
     * Server (semantic) search when the realtime link says the NAS is up,
     * with a short timeout; local accent-insensitive search otherwise.
     */
    suspend fun search(query: String): List<SearchResult> {
        val clean = stripQuestionWords(query)
        if (!realtime.connected.value) return localSearch(clean)
        val remote = try {
            withTimeoutOrNull(SEARCH_TIMEOUT_MS) { remoteSearch(clean) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
        return remote ?: localSearch(clean)
    }

    private suspend fun remoteSearch(clean: String): List<SearchResult> =
        api.search(SearchRequest(query = clean)).mapNotNull { dto ->
            // Prefer the cached row so we have a stable localId for navigation.
            val cached = objetDao.getByServerId(dto.id)
            // Deleted on this phone, deletion not pushed yet (or still
            // undoable): hide it.
            if (cached != null && (cached.pendingDelete || isHidden(cached.localId))) {
                return@mapNotNull null
            }
            SearchResult(
                objet = cached ?: ObjetEntity(
                    serverId = dto.id, nom = dto.nom, emplacementId = dto.emplacementId,
                    categorie = dto.categorie, sousCategorie = dto.sousCategorie,
                    quantite = dto.quantite, unite = dto.unite, etat = dto.etat,
                    photoUrl = dto.photoUrl, notes = dto.notes,
                ),
                zoneNom = dto.zoneNom,
                emplacementNom = dto.emplacement?.nomEmplacement,
                score = dto.score,
                emplacementPhotoUrl = dto.emplacement?.photoUrl
                    ?: emplacementDao.getById(dto.emplacementId)?.photoUrl,
                // Older servers don't send zone_site: fall back to the cache.
                zoneSite = dto.zoneSite ?: siteOfEmplacement(dto.emplacementId),
            )
        }

    /**
     * Offline fallback: accent-insensitive substring match against the local
     * cache. Each query term scores 1 when found in the objet itself (name,
     * sub-category, notes, category, wine appellation/domaine/type/vintage/
     * rack) and 0.5 when only found in its zone or emplacement name; the
     * score is averaged over the terms (0..1, like the server's).
     */
    private suspend fun localSearch(query: String): List<SearchResult> {
        val terms = normalizeForSearch(query).split(" ").filter { it.isNotBlank() }.distinct()
        if (terms.isEmpty()) return emptyList()
        val emplacements = emplacementDao.getAllOnce().associateBy { it.id }
        val zones = zoneDao.getAllOnce().associateBy { it.id }
        val results = mutableListOf<SearchResult>()
        for (o in objetDao.getAllOnce()) {
            if (isHidden(o.localId)) continue
            val emp = emplacements[o.emplacementId]
            val zone = emp?.let { zones[it.zoneId] }
            val own = normalizeForSearch(
                listOfNotNull(
                    o.nom, o.sousCategorie, o.notes, o.categorie,
                    o.vinAppellation, o.vinDomaine, o.vinType,
                    o.vinMillesime?.toString(), o.vinEmplacementRangee,
                ).joinToString(" "),
            )
            val place = normalizeForSearch(
                listOfNotNull(zone?.nom, emp?.nomEmplacement, zone?.site).joinToString(" "),
            )
            var score = 0.0
            for (t in terms) {
                score += when {
                    own.contains(t) -> 1.0
                    place.contains(t) -> 0.5
                    else -> 0.0
                }
            }
            if (score > 0.0) {
                results += SearchResult(
                    o, zone?.nom, emp?.nomEmplacement, score / terms.size,
                    emplacementPhotoUrl = emp?.photoUrl,
                    zoneSite = zone?.site,
                )
            }
        }
        return results.sortedWith(
            compareByDescending<SearchResult> { it.score }.thenBy { it.objet.nom },
        )
    }

    // ----- Wine -----
    suspend fun wineStats(): WineStats? = runCatching { api.wineStats() }.getOrNull()

    /**
     * Opens one bottle on the NAS. Returns the bottles left according to the
     * NAS (null if it did not say), used by « Annuler » to put it back.
     */
    suspend fun openBottle(serverId: Long): Int? {
        // Writes an objet server-side (bottle count): same lock as saves.
        val updated = syncMutex.withLock { api.openBottle(serverId) }
        // The bottle is already removed server-side: a failed refresh must
        // not surface as a failure, or a retry would open a second bottle.
        runCatching { refreshAll() }
        return updated.vin?.nombreBouteilles
    }

    /**
     * Stream events from /vins/{id}/enrich/stream (NDJSON, one event per
     * line): optional [WineEnrichEvent.Queued], [WineEnrichEvent.Started],
     * growing [WineEnrichEvent.SummaryDelta]s, [WineEnrichEvent.Window], then
     * exactly one terminal [WineEnrichEvent.Done] or [WineEnrichEvent.Failed].
     * Heartbeat pings are skipped. If the connection drops before a terminal
     * event, a [WineEnrichEvent.Failed] is emitted. Throws only when the NAS
     * can't be reached at all (caller maps it with apiErrorMessage).
     *
     * [tier] is "standard" (default), "pro", "extra" (1min.ai) or "local"
     * (see [wineEnrichInfo]); an older server simply ignores it.
     *
     * Uses a dedicated OkHttpClient (no call timeout, 60 s read timeout).
     */
    fun enrichWineStream(
        objetServerId: Long,
        tier: String = WINE_TIER_STANDARD,
    ): Flow<WineEnrichEvent> = channelFlow {
        val url = "${host.baseHttpUrl()}/vins/$objetServerId/enrich/stream".toHttpUrlOrNull()
            ?.newBuilder()
            ?.addQueryParameter("tier", tier)
            ?.build()
        if (url == null) {
            send(WineEnrichEvent.Failed("Adresse du NAS invalide : vérifiez Réglages → Avancé → Serveur NAS."))
            return@channelFlow
        }
        val request = Request.Builder()
            .url(url)
            .post(ByteArray(0).toRequestBody(null))
            .build()
        val call = streamClient.newCall(request)
        // A blocking socket read ignores coroutine cancellation: abort the
        // HTTP call itself as soon as the collector goes away.
        val canceller = launch {
            try {
                awaitCancellation()
            } finally {
                call.cancel()
            }
        }
        try {
            call.execute().use { response ->
                if (!response.isSuccessful) {
                    send(WineEnrichEvent.Failed(httpErrorDetail(response)))
                    return@use
                }
                val body = response.body
                if (body == null) {
                    send(WineEnrichEvent.Failed(ENRICH_STREAM_INTERRUPTED))
                    return@use
                }
                val source = body.source()
                var terminal = false
                try {
                    while (!terminal) {
                        val line = source.readUtf8Line() ?: break
                        if (line.isBlank()) continue
                        val event = parseWineEnrichEvent(line, gson) ?: continue
                        send(event)
                        terminal = event is WineEnrichEvent.Done || event is WineEnrichEvent.Failed
                    }
                } catch (e: IOException) {
                    // Collector gone → stop quietly; otherwise the link broke
                    // (read timeout, Wi-Fi drop…): report it below.
                    ensureActive()
                }
                if (!terminal) send(WineEnrichEvent.Failed(ENRICH_STREAM_INTERRUPTED))
            }
        } finally {
            canceller.cancel()
        }
    }.flowOn(Dispatchers.IO)

    private fun httpErrorDetail(response: Response): String {
        val raw = runCatching { response.body?.string() }.getOrNull()
        val detail = raw?.takeIf { it.isNotBlank() }?.let { text ->
            runCatching { JsonParser.parseString(text).asJsonObject.get("detail")?.asString }
                .getOrNull() ?: text.take(400)
        }
        return detail ?: "HTTP ${response.code} ${response.message}"
    }

    /**
     * Analysis tiers offered by the NAS with their estimated credits, or
     * null when the NAS is unreachable or predates the tiers.
     */
    suspend fun wineEnrichInfo(): WineEnrichInfoDto? =
        runCatching { api.wineEnrichInfo() }.getOrNull()

    /** Fetch the latest server VinDto for one objet (used by the wine fiche). */
    suspend fun fetchVinDto(objetServerId: Long): VinDto? =
        runCatching { api.getObjet(objetServerId).vin }.getOrNull()

    /** Wines we should drink soon, per the server's ranking. */
    suspend fun winesPriority(): List<WinePriorityDto> =
        runCatching { api.winesPriority() }.getOrDefault(emptyList())

    /** Same as [winesPriority], but null when the NAS could not answer (offline…). */
    suspend fun winesPriorityOrNull(): List<WinePriorityDto>? =
        runCatching { api.winesPriority() }.getOrNull()

    /**
     * Sends a photo of a shelf to the NAS, which reads the bottles with
     * 1min.ai (POST /vins/scan, ~5 s). Nothing is created. Throws on any
     * failure (map it with apiErrorMessage: the server's French detail).
     */
    suspend fun scanWines(jpeg: ByteArray): WineScanResponseDto {
        val body = jpeg.toRequestBody("image/jpeg".toMediaType())
        val part = MultipartBody.Part.createFormData("file", "cave.jpg", body)
        return api.scanWines(part)
    }

    /**
     * Asks the NAS to analyse [serverIds] one after the other in the
     * background (POST /vins/enrich-batch, answers at once). Each fiche
     * updates itself through the realtime sync. Throws on failure.
     */
    suspend fun enrichBatch(
        serverIds: List<Long>,
        tier: String = WINE_TIER_STANDARD,
    ): EnrichBatchResponseDto = api.enrichBatch(EnrichBatchRequest(ids = serverIds, tier = tier))

    // ----- Photos -----
    suspend fun uploadPhoto(bytes: ByteArray, fileName: String = "photo.jpg"): String? =
        runCatching {
            val body = bytes.toRequestBody("image/jpeg".toMediaType())
            val part = MultipartBody.Part.createFormData("file", fileName, body)
            host.baseHttpUrl() + api.uploadPhoto(part).photoUrl
        }.getOrNull()

    fun absolutePhotoUrl(relative: String?): String? = relative?.let {
        if (it.startsWith("http")) it else host.baseHttpUrl() + it
    }

    // ----- Connectivity -----
    suspend fun testConnection(): Boolean = runCatching { api.health(); true }.getOrDefault(false)

    suspend fun export(): Map<String, Any> = api.export()

    suspend fun importData(payload: Map<String, Any>) {
        api.importData(payload)
        refreshAll()
    }

    /**
     * Points HTTP calls at the NAS without touching the WebSocket. Used by
     * background work (ExpirationCheckWorker) that must not keep a realtime
     * connection alive.
     */
    fun setNasAddress(hostName: String, port: Int) {
        host.update(hostName, port)
    }

    /** Points HTTP calls at the NAS and (re)connects the realtime link. */
    fun updateNas(hostName: String, port: Int) {
        host.update(hostName, port)
        connectRealtime()
    }

    fun nasAddress(): String = host.baseHttpUrl()

    private companion object {
        const val OBJET_PAGE_SIZE = 500
        /** 500 × 200 = 100 000 objets: a safety net against a looping server. */
        const val MAX_OBJET_PAGES = 200
        /** Stay well below SQLite's 999 bound-variable limit (API 30). */
        const val SQL_CHUNK = 500
        const val SEARCH_TIMEOUT_MS = 3_000L
    }
}

/** Identity of a not-yet-saved form, ignoring bookkeeping fields. */
private fun ObjetEntity.draftKey(): ObjetEntity = copy(
    localId = 0,
    serverId = null,
    dateAjout = 0,
    dateModification = 0,
    pendingSync = false,
    pendingDelete = false,
)

private fun stripQuestionWords(query: String): String {
    val stop = setOf(
        "où", "ou", "est", "sont", "mes", "mon", "ma", "le", "la", "les", "un", "une",
        "des", "se", "trouve", "trouvent", "?", "quel", "quelle", "range", "ranger",
    )
    return query.split(" ", "?")
        .map { it.trim().trimEnd('?') }
        .filter { it.isNotBlank() && it.lowercase() !in stop }
        .joinToString(" ")
        .ifBlank { query }
}
