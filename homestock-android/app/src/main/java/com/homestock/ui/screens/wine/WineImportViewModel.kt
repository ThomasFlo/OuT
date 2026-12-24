package com.homestock.ui.screens.wine

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.homestock.data.local.EmplacementEntity
import com.homestock.data.local.ObjetEntity
import com.homestock.data.local.ZoneEntity
import com.homestock.data.remote.WINE_TIER_STANDARD
import com.homestock.data.remote.apiErrorMessage
import com.homestock.data.remote.dto.ScannedBottleDto
import com.homestock.data.repository.HomeStockRepository
import com.homestock.data.repository.ObjetNotSyncedException
import com.homestock.data.repository.SettingsRepository
import com.homestock.domain.model.Categories
import com.homestock.domain.model.Sites
import com.homestock.ui.components.relativePhotoPath
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject

/** Steps of the photo import. */
enum class ImportStep { PICK, SCANNING, REVIEW, SAVING }

/**
 * One bottle read on the photo, as edited by the user before saving.
 * Handwritten notes are deliberately absent: the owner's old notes on the
 * bottles are obsolete and must never reach the cellar.
 */
data class ImportBottle(
    val key: Int,
    val selected: Boolean = true,
    val nom: String = "",
    val domaine: String = "",
    val appellation: String = "",
    val classement: String = "",
    /** Digits only ("2009"), blank when unknown. */
    val millesime: String = "",
    /** One of WineTypes.ALL, blank when unknown. */
    val type: String = "",
    /** Price sticker as read ("21,90 €"), blank when none. */
    val prix: String = "",
    val quantite: Int = 1,
    /** "haute" / "moyenne" / "faible" (model's confidence). */
    val confiance: String? = null,
    /** Same wine already in the cellar (local row), if the NAS found one. */
    val existing: ObjetEntity? = null,
    /** With [existing]: create a separate fiche instead of adding to it. */
    val createNew: Boolean = false,
) {
    /** "+N bouteilles" on the existing fiche rather than a new one. */
    val addsToExisting: Boolean get() = existing != null && !createNew

    /** Title of the card / name of the new fiche. */
    val title: String get() = WineImportLogic.ficheName(nom, appellation, millesime.toIntOrNull())
}

data class WineImportState(
    val step: ImportStep = ImportStep.PICK,
    val bottles: List<ImportBottle> = emptyList(),
    /** Scan photo, relative ("/photos/x.jpg"): photo of every new fiche. */
    val photoUrl: String? = null,
    /** 1min.ai credits spent reading the photo. */
    val scanCredits: Int? = null,
    val modelLabel: String? = null,
    val zoneId: Long? = null,
    val emplacementId: Long? = null,
    val newEmplacementNom: String = "",
    val autoEnrich: Boolean = true,
    val enrichCreditsPerWine: Int = WineImportLogic.DEFAULT_ENRICH_CREDITS,
    /** Why the automatic analysis is unavailable (no key…), null when fine. */
    val enrichUnavailable: String? = null,
    val creatingZone: Boolean = false,
    val error: String? = null,
) {
    val selectedBottles: List<ImportBottle> get() = bottles.filter { it.selected }

    /** Bottles added in total (sum of the selected quantities). */
    val bottleCount: Int get() = selectedBottles.sumOf { it.quantite }

    /** New fiches to create (each one analysed if [autoEnrich]). */
    val newFicheCount: Int get() = selectedBottles.count { !it.addsToExisting }
}

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class WineImportViewModel @Inject constructor(
    private val repository: HomeStockRepository,
    private val settingsRepository: SettingsRepository,
    savedStateHandle: SavedStateHandle,
) : ViewModel() {

    private val _state = MutableStateFlow(WineImportState())
    val state: StateFlow<WineImportState> = _state.asStateFlow()

    val zones: StateFlow<List<ZoneEntity>> = repository.observeZones()
        .map { it.filter(ZoneEntity::actif) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val knownSites: StateFlow<List<String>> = repository.observeZones()
        .map { zones -> Sites.others(zones.map { it.site }) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val selectedZone = MutableStateFlow<Long?>(null)
    val emplacements: StateFlow<List<EmplacementEntity>> = selectedZone
        .flatMapLatest { zoneId ->
            if (zoneId == null) flowOf(emptyList()) else repository.observeEmplacements(zoneId)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    /** "camera" / "gallery" from the route, consumed once (survives rotation). */
    private var autoSource: String? = savedStateHandle.get<String>("source")
    private var currentUser: String = "Utilisateur 1"
    private val saveInFlight = AtomicBoolean(false)
    private var nextKey = 0

    init {
        viewModelScope.launch {
            settingsRepository.settings.collect { currentUser = it.currentUser }
        }
        // Same place as the last bottles added (often the same shelf).
        viewModelScope.launch {
            val lastEmp = runCatching { settingsRepository.settings.first().lastWineEmplacementId }
                .getOrNull() ?: return@launch
            val emp = repository.getEmplacement(lastEmp) ?: return@launch
            val zone = repository.getZone(emp.zoneId)
            if (zone == null || !zone.actif) return@launch
            if (_state.value.zoneId != null) return@launch // already chosen by hand
            selectedZone.value = emp.zoneId
            _state.update { it.copy(zoneId = emp.zoneId, emplacementId = emp.id) }
        }
        // Estimate of the automatic analysis (standard tier).
        viewModelScope.launch {
            val info = repository.wineEnrichInfo() ?: return@launch
            val standard = info.tiers?.firstOrNull { it.tier == WINE_TIER_STANDARD }
            _state.update {
                it.copy(
                    enrichCreditsPerWine = standard?.estimatedCredits
                        ?.takeIf { c -> c > 0 } ?: it.enrichCreditsPerWine,
                    enrichUnavailable = if (standard?.available == false) {
                        standard.note ?: "Analyse indisponible sur le NAS."
                    } else {
                        null
                    },
                    autoEnrich = it.autoEnrich && standard?.available != false,
                )
            }
        }
    }

    /** The source asked by the list ("camera"/"gallery"), only the first time. */
    fun consumeAutoSource(): String? = autoSource.also { autoSource = null }

    fun clearError() = _state.update { it.copy(error = null) }

    /** Drops the reading and goes back to the photo choice ("Reprendre la photo"). */
    fun restart() {
        if (_state.value.step == ImportStep.SAVING) return
        _state.update {
            it.copy(
                step = ImportStep.PICK,
                bottles = emptyList(),
                photoUrl = null,
                scanCredits = null,
                modelLabel = null,
                error = null,
            )
        }
    }

    /** Sends the (already compressed) photo to the NAS, which reads the labels. */
    fun scan(jpeg: ByteArray) {
        if (_state.value.step == ImportStep.SCANNING || _state.value.step == ImportStep.SAVING) return
        _state.update { it.copy(step = ImportStep.SCANNING, error = null) }
        viewModelScope.launch {
            try {
                val result = repository.scanWines(jpeg)
                val bottles = result.bouteilles.orEmpty().map { dto -> dto.toImportBottle() }
                if (bottles.isEmpty()) {
                    _state.update {
                        it.copy(
                            step = ImportStep.PICK,
                            error = "Aucune bouteille reconnue sur la photo. " +
                                "Reprenez-la plus près, étiquettes bien visibles.",
                        )
                    }
                    return@launch
                }
                _state.update {
                    it.copy(
                        step = ImportStep.REVIEW,
                        bottles = bottles,
                        photoUrl = result.photoUrl?.takeIf { url -> url.isNotBlank() }
                            ?.let(::relativePhotoPath),
                        scanCredits = result.credits,
                        modelLabel = result.modelLabel ?: result.model,
                        error = null,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update {
                    it.copy(
                        step = ImportStep.PICK,
                        error = apiErrorMessage(e, repository.nasAddress())
                            ?: "Lecture de la photo impossible.",
                    )
                }
            }
        }
    }

    private suspend fun ScannedBottleDto.toImportBottle(): ImportBottle {
        // The NAS matched an existing wine: find its row on this phone.
        val existing = existingObjetId
            ?.let { id -> runCatching { repository.getObjetByServerId(id) }.getOrNull() }
            ?.takeIf { it.categorie == Categories.WINE }
        return ImportBottle(
            key = nextKey++,
            nom = nom.orEmpty(),
            domaine = domaine.orEmpty(),
            appellation = appellation.orEmpty(),
            classement = classement.orEmpty(),
            millesime = millesime?.toString().orEmpty(),
            type = type.orEmpty(),
            prix = prixEtiquette.orEmpty(),
            quantite = (quantite ?: 1).coerceIn(1, WineImportLogic.MAX_QUANTITY),
            confiance = confiance,
            existing = existing,
        )
    }

    fun updateBottle(key: Int, transform: (ImportBottle) -> ImportBottle) =
        _state.update { s ->
            s.copy(bottles = s.bottles.map { if (it.key == key) transform(it) else it })
        }

    fun toggleSelected(key: Int) = updateBottle(key) { it.copy(selected = !it.selected) }

    fun changeQuantity(key: Int, delta: Int) = updateBottle(key) {
        it.copy(quantite = (it.quantite + delta).coerceIn(1, WineImportLogic.MAX_QUANTITY))
    }

    fun setCreateNew(key: Int, createNew: Boolean) = updateBottle(key) { it.copy(createNew = createNew) }

    fun setAutoEnrich(on: Boolean) = _state.update { it.copy(autoEnrich = on) }

    fun selectZone(zoneId: Long) {
        selectedZone.value = zoneId
        _state.update { it.copy(zoneId = zoneId, emplacementId = null, error = null) }
    }

    fun selectEmplacement(empId: Long?) = _state.update { it.copy(emplacementId = empId, error = null) }

    fun setNewEmplacementNom(nom: String) = _state.update { it.copy(newEmplacementNom = nom) }

    /** Creates a zone (e.g. "Cave des parents") and selects it; needs the NAS. */
    fun createZone(nom: String, site: String?, onCreated: () -> Unit) {
        if (nom.isBlank() || _state.value.creatingZone) return
        _state.update { it.copy(creatingZone = true, error = null) }
        viewModelScope.launch {
            runCatching {
                repository.createZone(nom.trim(), "cellar", "#8E24AA", Sites.normalize(site))
            }.onSuccess { id ->
                _state.update { it.copy(creatingZone = false) }
                selectZone(id)
            }.onFailure { e ->
                _state.update {
                    it.copy(
                        creatingZone = false,
                        error = "Création de la zone impossible : " +
                            (apiErrorMessage(e, repository.nasAddress()) ?: "erreur inconnue"),
                    )
                }
            }
            onCreated()
        }
    }

    fun photoUrl(relative: String?): String? = repository.absolutePhotoUrl(relative)

    /**
     * Adds the selected bottles: new fiches through [HomeStockRepository.saveObjet]
     * (stored on the phone first, so nothing is lost offline), "+N" on the
     * existing ones, then asks the NAS to analyse the new fiches. [onDone]
     * gets the message for the list ("4 bouteilles ajoutées").
     */
    fun save(onDone: (String) -> Unit) {
        val s = _state.value
        val chosen = s.selectedBottles
        if (chosen.isEmpty()) {
            _state.update { it.copy(error = "Sélectionnez au moins une bouteille.") }
            return
        }
        val needsPlace = chosen.any { !it.addsToExisting }
        if (needsPlace && (s.zoneId == null || (s.emplacementId == null && s.newEmplacementNom.isBlank()))) {
            _state.update { it.copy(error = "Choisissez où ranger les bouteilles (zone et emplacement).") }
            return
        }
        if (!saveInFlight.compareAndSet(false, true)) return
        _state.update { it.copy(step = ImportStep.SAVING, error = null) }
        viewModelScope.launch {
            try {
                val empId: Long? = if (!needsPlace) {
                    null
                } else {
                    s.emplacementId ?: repository.createEmplacement(
                        zoneId = requireNotNull(s.zoneId),
                        nom = s.newEmplacementNom.trim(),
                        description = null,
                        photoUrl = null,
                    ).id
                }
                if (empId != null) {
                    // The new emplacement is now an existing one (no duplicate on retry).
                    _state.update { it.copy(emplacementId = empId, newEmplacementNom = "") }
                    runCatching { settingsRepository.setLastWineEmplacement(empId) }
                }

                var added = 0
                var pending = 0
                var failed = 0
                val newServerIds = mutableListOf<Long>()
                val now = System.currentTimeMillis()

                suspend fun saveOne(entity: ObjetEntity, bottles: Int, isNew: Boolean) {
                    try {
                        val localId = repository.saveObjet(entity)
                        added += bottles
                        if (isNew) repository.getObjet(localId)?.serverId?.let(newServerIds::add)
                    } catch (e: ObjetNotSyncedException) {
                        // On the phone, queued: sent on the next sync.
                        added += bottles
                        pending++
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        failed++
                    }
                }

                // New fiches. Identical ones (same wine read twice) are merged
                // first: two equal drafts would share one offline queue row.
                val drafts = LinkedHashMap<ObjetEntity, ObjetEntity>()
                for (b in chosen) {
                    val existing = if (b.addsToExisting) b.existing?.let { repository.getObjet(it.localId) } else null
                    if (existing != null && !existing.pendingDelete) {
                        val count = (existing.vinNombreBouteilles ?: existing.quantite ?: 0) + b.quantite
                        saveOne(
                            existing.copy(
                                quantite = (existing.quantite ?: 0) + b.quantite,
                                vinNombreBouteilles = count,
                                photoUrl = existing.photoUrl ?: s.photoUrl,
                                vinPrixAchat = existing.vinPrixAchat ?: WineImportLogic.parsePrice(b.prix),
                            ),
                            b.quantite,
                            isNew = false,
                        )
                        continue
                    }
                    // Matched fiche gone meanwhile: create it instead.
                    val place = empId ?: b.existing?.emplacementId ?: continue
                    val entity = buildEntity(b, place, s.photoUrl, now)
                    val key = entity.copy(quantite = 0, vinNombreBouteilles = 0)
                    val previous = drafts[key]
                    drafts[key] = if (previous == null) {
                        entity
                    } else {
                        previous.copy(
                            quantite = (previous.quantite ?: 0) + (entity.quantite ?: 0),
                            vinNombreBouteilles = (previous.vinNombreBouteilles ?: 0) +
                                (entity.vinNombreBouteilles ?: 0),
                        )
                    }
                }
                for (entity in drafts.values) {
                    saveOne(entity, entity.quantite ?: 0, isNew = true)
                }

                if (added == 0) {
                    _state.update {
                        it.copy(step = ImportStep.REVIEW, error = "Aucune bouteille n'a pu être enregistrée.")
                    }
                    return@launch
                }

                // Analyse the new fiches on the NAS, one after the other, in
                // the background: each fiche updates itself when done.
                var enrichLaunched = false
                if (s.autoEnrich && s.enrichUnavailable == null && newServerIds.isNotEmpty()) {
                    enrichLaunched = runCatching { repository.enrichBatch(newServerIds) }.isSuccess
                }
                _state.update { it.copy(step = ImportStep.REVIEW) }
                onDone(WineImportLogic.resultMessage(added, enrichLaunched, pending, failed))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Only the emplacement creation gets here (needs the NAS).
                _state.update {
                    it.copy(
                        step = ImportStep.REVIEW,
                        error = "Création de l'emplacement impossible : " +
                            (apiErrorMessage(e, repository.nasAddress()) ?: "NAS injoignable"),
                    )
                }
            } finally {
                saveInFlight.set(false)
            }
        }
    }

    private fun buildEntity(b: ImportBottle, empId: Long, photoUrl: String?, now: Long): ObjetEntity {
        val appellation = WineImportLogic.appellationWithClassement(b.appellation, b.classement)
        val millesime = b.millesime.toIntOrNull()
        return ObjetEntity(
            localId = 0,
            serverId = null,
            dateAjout = now,
            // Fixed (not "now at construction"): identical drafts must be equal.
            dateModification = now,
            nom = WineImportLogic.ficheName(b.nom, appellation, millesime),
            emplacementId = empId,
            categorie = Categories.WINE,
            sousCategorie = null,
            quantite = b.quantite,
            unite = "bouteille",
            etat = null,
            dateExpiration = null,
            photoUrl = photoUrl,
            // Price sticker only: the handwritten notes are never imported.
            notes = WineImportLogic.priceNote(b.prix),
            ajoutePar = currentUser,
            vinAppellation = appellation.ifBlank { null },
            vinDomaine = b.domaine.trim().ifBlank { null },
            vinMillesime = millesime,
            vinType = b.type.ifBlank { null },
            vinNombreBouteilles = b.quantite,
            vinEmplacementRangee = null,
            vinNotesDegustation = null,
            vinPrixAchat = WineImportLogic.parsePrice(b.prix),
            vinABoirePartir = null,
        )
    }
}
