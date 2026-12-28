package com.comicreader.app.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.comicreader.app.data.preferences.GlobalReaderSettings
import com.comicreader.app.data.preferences.ReaderPreferences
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
        if (previous.settings == null || previous.isSaving || previous.settings == settings) return
        _uiState.value = previous.copy(isSaving = true, error = null)
        viewModelScope.launch {
            try {
                // Show the new selection only after DataStore has committed it.
                preferences.saveGlobalSettings(settings)
                _uiState.value = SettingsUiState(settings = settings)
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
