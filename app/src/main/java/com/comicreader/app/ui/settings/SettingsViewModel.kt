package com.comicreader.app.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.comicreader.app.data.preferences.GlobalReaderSettings
import com.comicreader.app.data.preferences.ReaderPreferences
import com.comicreader.app.data.preferences.withCompatibleZoom
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

data class SettingsUiState(
    val settings: GlobalReaderSettings? = null,
    val isSaving: Boolean = false,
    val error: String? = null
)

@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val preferences: ReaderPreferences
) : ViewModel() {
    private val _uiState = MutableStateFlow(SettingsUiState())
    val uiState = _uiState.asStateFlow()

    init { reload() }

    fun reload() {
        _uiState.value = SettingsUiState()
        viewModelScope.launch {
            try {
                _uiState.value = SettingsUiState(settings = preferences.globalSettings.first())
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                _uiState.value = SettingsUiState(error = "Could not load reading preferences.")
            }
        }
    }

    fun update(settings: GlobalReaderSettings) {
        val previous = _uiState.value
        val compatible = settings.withCompatibleZoom()
        if (previous.settings == null || previous.isSaving || previous.settings == compatible) return
        // Publish both selections immediately. Roll back both if saving fails.
        _uiState.value = previous.copy(settings = compatible, isSaving = true, error = null)
        viewModelScope.launch {
            try {
                preferences.saveGlobalSettings(compatible)
                _uiState.value = SettingsUiState(settings = compatible)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                _uiState.value = previous.copy(
                    isSaving = false,
                    error = "Could not save this change. Please try again."
                )
            }
        }
    }
}
