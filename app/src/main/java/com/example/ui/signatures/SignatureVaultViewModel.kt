package com.example.ui.signatures

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.auth.ownerUserId
import com.example.data.local.DeviceSignatureCategory
import com.example.data.local.DeviceSignatureEntity
import com.example.data.model.ThreatLevel
import com.example.data.repository.SignatureCloudSyncState
import com.example.data.repository.SignatureSyncUiState
import com.example.di.AppContainer
import com.example.util.lowercaseUs
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.UUID

data class SignatureVaultUiState(
    val allSignatures: List<DeviceSignatureEntity> = emptyList(),
    val filteredSignatures: List<DeviceSignatureEntity> = emptyList(),
    val searchQuery: String = "",
    val selectedCategory: String = "ALL",
    val masterMatchingEnabled: Boolean = true,
    val syncState: SignatureSyncUiState = SignatureCloudSyncState.LocalOnly,
    val showEditorDialog: Boolean = false,
    val editingSignature: DeviceSignatureEntity? = null,
    val pendingDeleteSignature: DeviceSignatureEntity? = null
)

@OptIn(ExperimentalCoroutinesApi::class)
class SignatureVaultViewModel(
    private val container: AppContainer
) : ViewModel() {

    private val _uiState = MutableStateFlow(SignatureVaultUiState())
    val uiState: StateFlow<SignatureVaultUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            container.preferencesRepository.aiDetectorSettingsFlow.collectLatest { ai ->
                _uiState.update { it.copy(masterMatchingEnabled = ai.enableSignatureDbMatching) }
            }
        }

        viewModelScope.launch {
            container.deviceSignatureStore.syncState.collectLatest { sync ->
                _uiState.update { it.copy(syncState = sync) }
            }
        }

        viewModelScope.launch {
            container.authSessionRepository.sessionState
                .flatMapLatest { session ->
                    container.deviceSignatureStore.observeAll(session.ownerUserId)
                }
                .collectLatest { list ->
                    _uiState.update { state ->
                        state.copy(
                            allSignatures = list,
                            filteredSignatures = filterList(list, state.selectedCategory, state.searchQuery)
                        )
                    }
                }
        }
    }

    fun onSearchQueryChanged(query: String) {
        _uiState.update { state ->
            state.copy(
                searchQuery = query,
                filteredSignatures = filterList(state.allSignatures, state.selectedCategory, query)
            )
        }
    }

    fun clearSearch() = onSearchQueryChanged("")

    fun selectCategory(categoryCode: String) {
        _uiState.update { state ->
            state.copy(
                selectedCategory = categoryCode,
                filteredSignatures = filterList(state.allSignatures, categoryCode, state.searchQuery)
            )
        }
    }

    fun setMasterMatchingEnabled(enabled: Boolean) {
        _uiState.update { it.copy(masterMatchingEnabled = enabled) }
        viewModelScope.launch {
            val current = container.preferencesRepository.aiDetectorSettingsFlow.first()
            container.preferencesRepository.saveAiDetectorSettings(
                current.copy(enableSignatureDbMatching = enabled)
            )
        }
    }

    fun toggleSignatureActive(signature: DeviceSignatureEntity) {
        val ownerId = container.authSessionRepository.sessionState.value.ownerUserId
        viewModelScope.launch {
            container.deviceSignatureStore.toggleActive(
                ownerUserId = ownerId,
                signatureId = signature.id,
                isActive = !signature.isActiveInDetector
            )
        }
    }

    fun bulkToggleCurrentCategory() {
        val state = _uiState.value
        val ownerId = container.authSessionRepository.sessionState.value.ownerUserId
        val targetCat = DeviceSignatureCategory.assignableCategories.firstOrNull { it.name == state.selectedCategory }
        val targetList = state.filteredSignatures
        if (targetList.isEmpty()) return
        val anyActive = targetList.any { it.isActiveInDetector }
        val nextActive = !anyActive

        viewModelScope.launch {
            if (targetCat != null) {
                container.deviceSignatureStore.bulkSetCategoryActive(ownerId, targetCat, nextActive)
            } else {
                DeviceSignatureCategory.assignableCategories.forEach { cat ->
                    container.deviceSignatureStore.bulkSetCategoryActive(ownerId, cat, nextActive)
                }
            }
            container.postStatusMessage(
                if (nextActive) "Enabled signatures in current view." else "Muted signatures in current view."
            )
        }
    }

    fun openAddEditor() {
        _uiState.update { it.copy(showEditorDialog = true, editingSignature = null) }
    }

    fun openEditEditor(signature: DeviceSignatureEntity) {
        _uiState.update { it.copy(showEditorDialog = true, editingSignature = signature) }
    }

    fun dismissEditor() {
        _uiState.update { it.copy(showEditorDialog = false, editingSignature = null) }
    }

    fun saveCustomSignature(
        name: String,
        category: DeviceSignatureCategory,
        threatLevel: ThreatLevel,
        cameraAppearance: String,
        wirelessHint: String,
        concealmentHosts: String
    ) {
        val cleanName = name.trim()
        if (cleanName.isEmpty()) {
            container.postStatusMessage("Signature name is required.")
            return
        }
        val ownerId = container.authSessionRepository.sessionState.value.ownerUserId
        val existing = _uiState.value.editingSignature
        val entity = (existing ?: DeviceSignatureEntity(
            id = "custom_${UUID.randomUUID().toString().replace("-", "").take(16)}",
            name = cleanName,
            category = category.name,
            threatLevel = threatLevel.name,
            cameraAppearance = cameraAppearance.trim().ifEmpty { "Custom field-logged optical profile" },
            irCameraLook = "Inspect under 850/940nm IR filter for localized pinpoint glow",
            glintCameraLook = "Inspect under differential strobe for circular lens retro-reflection",
            shapeGeometry = "COMPACT_RECT_BLOCK",
            aspectRatioMin = 0.6f,
            aspectRatioMax = 1.8f,
            hasDarkApertureCore = category in setOf(DeviceSignatureCategory.HIDDEN_CAMERA, DeviceSignatureCategory.SECURITY_CAMERA),
            emitsNearIr = category in setOf(DeviceSignatureCategory.HIDDEN_CAMERA, DeviceSignatureCategory.SECURITY_CAMERA),
            hasRetroReflectiveGlint = category in setOf(DeviceSignatureCategory.HIDDEN_CAMERA, DeviceSignatureCategory.SECURITY_CAMERA),
            expectedMagneticMinUt = 55f,
            expectedMagneticMaxUt = 180f,
            acRippleExpected = true,
            wirelessSignatureHint = wirelessHint.trim().ifEmpty { "Custom RF/BLE hardware profile" },
            commonConcealmentHosts = concealmentHosts.trim().ifEmpty { "Fixture / Trim" },
            inspectionChecklist = "Verify lens aperture, RF beacon, and localized magnetic flux.",
            isActiveInDetector = true,
            isCustomUserEntry = true,
            ownerUserId = ownerId
        )).copy(
            name = cleanName,
            category = category.name,
            threatLevel = threatLevel.name,
            cameraAppearance = cameraAppearance.trim().ifEmpty { "Custom field-logged optical profile" },
            wirelessSignatureHint = wirelessHint.trim().ifEmpty { "Custom RF/BLE hardware profile" },
            commonConcealmentHosts = concealmentHosts.trim().ifEmpty { "Fixture / Trim" },
            isCustomUserEntry = true,
            ownerUserId = ownerId
        )

        viewModelScope.launch {
            container.deviceSignatureStore.upsertCustom(ownerId, entity).fold(
                onSuccess = {
                    _uiState.update { it.copy(showEditorDialog = false, editingSignature = null) }
                    container.postStatusMessage("Saved signature \"${entity.name}\".")
                },
                onFailure = { err ->
                    container.postStatusMessage("Unable to save signature: ${err.localizedMessage ?: "Error"}")
                }
            )
        }
    }

    fun requestDeleteCustom(signature: DeviceSignatureEntity) {
        if (!signature.isCustomUserEntry) return
        _uiState.update { it.copy(pendingDeleteSignature = signature) }
    }

    fun cancelDeleteCustom() {
        _uiState.update { it.copy(pendingDeleteSignature = null) }
    }

    fun confirmDeleteCustom() {
        val target = _uiState.value.pendingDeleteSignature ?: return
        val ownerId = container.authSessionRepository.sessionState.value.ownerUserId
        _uiState.update { it.copy(pendingDeleteSignature = null) }
        viewModelScope.launch {
            container.deviceSignatureStore.deleteCustom(ownerId, target.id).onSuccess {
                container.postStatusMessage("Deleted custom signature \"${target.name}\".")
            }
        }
    }

    fun retryCloudSync() {
        val ownerId = container.authSessionRepository.sessionState.value.ownerUserId
        viewModelScope.launch {
            container.deviceSignatureStore.retrySync(ownerId)
        }
    }

    fun focusScannerOnSignature(signature: DeviceSignatureEntity) {
        container.setFocusedScanSignature(signature)
        container.postStatusMessage("Scanner focused on \"${signature.name}\".")
    }

    private fun filterList(
        source: List<DeviceSignatureEntity>,
        category: String,
        query: String
    ): List<DeviceSignatureEntity> {
        val q = query.trim().lowercaseUs()
        return source.filter { sig ->
            val catMatch = category == "ALL" || sig.category == category
            val textMatch = q.isEmpty() ||
                sig.name.lowercaseUs().contains(q) ||
                sig.cameraAppearance.lowercaseUs().contains(q) ||
                sig.wirelessSignatureHint.lowercaseUs().contains(q) ||
                sig.commonConcealmentHosts.lowercaseUs().contains(q)
            catMatch && textMatch
        }
    }
}
