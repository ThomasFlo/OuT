package com.homestock.ui.screens.settings

import com.homestock.data.remote.apiErrorMessage
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.google.gson.Gson
import com.homestock.data.local.ZoneEntity
import com.homestock.data.remote.NasAddress
import com.homestock.data.remote.dto.CategoryDto
import com.homestock.data.repository.AppSettings
import com.homestock.data.repository.HomeStockRepository
import com.homestock.data.repository.SettingsRepository
import com.homestock.domain.model.Sites
import com.homestock.domain.model.ThemeMode
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject

@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val repository: HomeStockRepository,
    private val settingsRepository: SettingsRepository,
    private val gson: Gson,
) : ViewModel() {

    // The version / update part lives in the activity-scoped UpdateViewModel
    // (shared with the Paramètres tab badge).

    init {
        viewModelScope.launch { runCatching { repository.refreshCategories() } }
    }

    val settings: StateFlow<AppSettings?> = settingsRepository.settings
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    val zones: StateFlow<List<ZoneEntity>> = repository.observeZones()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val categories: StateFlow<List<CategoryDto>> = repository.categoriesDetailed
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _testResult = MutableStateFlow<Boolean?>(null)
    val testResult: StateFlow<Boolean?> = _testResult.asStateFlow()

    private val _testing = MutableStateFlow(false)
    val testing: StateFlow<Boolean> = _testing.asStateFlow()

    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()

    /**
     * Validates and normalises the address (accepts "192.168.1.3",
     * "192.168.1.3:8080", "http://192.168.1.3:8080/"…) BEFORE persisting it;
     * an invalid one is reported through [message] and nothing is saved.
     */
    fun saveNas(host: String, port: Int) {
        val address = NasAddress.parse(host, port)
        if (address == null) {
            _message.value = NasAddress.INVALID_MESSAGE
            return
        }
        _testResult.value = null
        viewModelScope.launch {
            settingsRepository.setNas(address.host, address.port)
            repository.updateNas(address.host, address.port)
            _message.value = "Adresse du NAS enregistrée : $address"
        }
    }

    fun testConnection() {
        if (_testing.value) return
        viewModelScope.launch {
            _testing.value = true
            _testResult.value = null
            try {
                // Bounded: the HTTP client's own timeouts are long.
                _testResult.value = withTimeoutOrNull(NAS_TEST_TIMEOUT_MS) {
                    repository.testConnection()
                } ?: false
            } finally {
                _testing.value = false
            }
        }
    }

    fun nasAddress(): String = repository.nasAddress()

    fun setThemeMode(mode: ThemeMode) {
        viewModelScope.launch { settingsRepository.setThemeMode(mode) }
    }

    fun setDynamicColor(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setDynamicColor(enabled) }
    }

    fun setCurrentUser(name: String) {
        viewModelScope.launch { settingsRepository.setCurrentUser(name) }
    }

    fun setVoiceLanguage(lang: String) {
        viewModelScope.launch { settingsRepository.setVoiceLanguage(lang) }
    }

    fun setNotificationsEnabled(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setNotificationsEnabled(enabled) }
    }

    fun setDebugMode(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setDebugMode(enabled) }
    }

    /** Creates a zone; [site] null = home ("Chez nous"). */
    fun addZone(nom: String, site: String? = null) {
        viewModelScope.launch {
            runCatching { repository.createZone(nom.trim(), "home", "#4A90D9", Sites.normalize(site)) }
                .onFailure { _message.value = "Échec : ${apiErrorMessage(it, repository.nasAddress()) ?: it.message}" }
        }
    }

    fun renameZone(zone: ZoneEntity, newNom: String) {
        viewModelScope.launch {
            runCatching { repository.updateZone(zone.copy(nom = newNom)) }
                .onFailure { _message.value = "Échec : ${apiErrorMessage(it, repository.nasAddress()) ?: it.message}" }
        }
    }

    /** Update a zone's name, icon, colour and site in one shot (from the edit dialog). */
    fun updateZoneDetails(
        zone: ZoneEntity,
        nom: String,
        icone: String,
        couleur: String,
        site: String? = zone.site,
    ) {
        val trimmed = nom.trim().ifBlank { zone.nom }
        viewModelScope.launch {
            runCatching {
                repository.updateZone(
                    zone.copy(nom = trimmed, icone = icone, couleur = couleur, site = Sites.normalize(site)),
                )
            }.onFailure { _message.value = "Échec : ${apiErrorMessage(it, repository.nasAddress()) ?: it.message}" }
        }
    }

    fun toggleZone(zone: ZoneEntity) {
        viewModelScope.launch {
            runCatching { repository.updateZone(zone.copy(actif = !zone.actif)) }
                .onFailure { _message.value = "Échec : ${apiErrorMessage(it, repository.nasAddress()) ?: it.message}" }
        }
    }

    fun deleteZone(zone: ZoneEntity) {
        viewModelScope.launch {
            runCatching { repository.deleteZone(zone.id) }
                .onSuccess { _message.value = "Zone supprimée" }
                .onFailure { _message.value = "Suppression refusée : ${apiErrorMessage(it, repository.nasAddress()) ?: it.message}" }
        }
    }

    /** Count of emplacements still attached to [zoneId] in the local cache. */
    suspend fun emplacementsCount(zoneId: Long): Int = repository.countEmplacements(zoneId)

    /**
     * Moves the source zone's emplacements onto [targetZoneId] then deletes
     * the source in one server-side transaction.
     */
    fun migrateAndDeleteZone(source: ZoneEntity, targetZoneId: Long) {
        viewModelScope.launch {
            runCatching { repository.migrateZone(source.id, targetZoneId, deleteSource = true) }
                .onSuccess { _message.value = "Zone supprimée, contenu transféré" }
                .onFailure { _message.value = "Migration échouée : ${apiErrorMessage(it, repository.nasAddress()) ?: it.message}" }
        }
    }

    fun reorderZones(orderedIds: List<Long>) {
        viewModelScope.launch {
            runCatching { repository.reorderZones(orderedIds) }
                .onFailure { _message.value = "Réordonnancement échoué : ${apiErrorMessage(it, repository.nasAddress()) ?: it.message}" }
        }
    }

    // ----- Category management -----

    fun addCategory(nom: String) {
        if (nom.isBlank()) return
        viewModelScope.launch {
            runCatching { repository.createCategory(nom.trim()) }
                .onSuccess { _message.value = "Catégorie créée" }
                .onFailure { _message.value = "Échec : ${apiErrorMessage(it, repository.nasAddress()) ?: it.message}" }
        }
    }

    fun renameCategory(category: CategoryDto, newNom: String) {
        val trimmed = newNom.trim()
        if (trimmed.isBlank() || trimmed == category.nom) return
        viewModelScope.launch {
            runCatching { repository.renameCategory(category.id, trimmed) }
                .onFailure { _message.value = "Échec : ${apiErrorMessage(it, repository.nasAddress()) ?: it.message}" }
        }
    }

    fun deleteCategory(category: CategoryDto) {
        viewModelScope.launch {
            runCatching { repository.deleteCategory(category.id) }
                .onSuccess { _message.value = "Catégorie supprimée" }
                .onFailure { _message.value = "Suppression refusée : ${apiErrorMessage(it, repository.nasAddress()) ?: it.message}" }
        }
    }

    fun migrateAndDeleteCategory(source: CategoryDto, targetCategoryId: Long) {
        viewModelScope.launch {
            runCatching {
                repository.migrateCategory(source.id, targetCategoryId, deleteSource = true)
            }
                .onSuccess { _message.value = "Catégorie supprimée, objets réaffectés" }
                .onFailure { _message.value = "Migration échouée : ${apiErrorMessage(it, repository.nasAddress()) ?: it.message}" }
        }
    }

    fun reorderCategories(orderedIds: List<Long>) {
        viewModelScope.launch {
            runCatching { repository.reorderCategories(orderedIds) }
                .onFailure { _message.value = "Réordonnancement échoué : ${apiErrorMessage(it, repository.nasAddress()) ?: it.message}" }
        }
    }

    suspend fun exportJson(): String = gson.toJson(repository.export())

    fun importJson(json: String) {
        viewModelScope.launch {
            runCatching {
                @Suppress("UNCHECKED_CAST")
                val map = gson.fromJson(json, Map::class.java) as Map<String, Any>
                repository.importData(map)
            }
                .onSuccess { _message.value = "Import réussi" }
                .onFailure { _message.value = "Échec de l'import : ${apiErrorMessage(it, repository.nasAddress()) ?: it.message}" }
        }
    }

    fun clearMessage() { _message.value = null }

    private companion object {
        const val NAS_TEST_TIMEOUT_MS = 10_000L
    }
}
