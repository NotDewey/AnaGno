package com.comicreader.app.data.preferences

import android.content.Context
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.comicreader.app.ui.reader.ReadingDirection
import com.comicreader.app.ui.reader.ReadingMode
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import javax.inject.Inject
import javax.inject.Singleton

private val Context.readerPreferencesDataStore by preferencesDataStore(
    name = "reader_preferences"
)

enum class PageNavigation { SWIPE, TAP_EDGES }
enum class ZoomGesture { PINCH, DOUBLE_TAP }
enum class ReaderExperience { STANDARD, PAGE_TURN_3D, BUBBLE_ZOOM }

/** Global reader preferences. One selected option per category. */
data class GlobalReaderSettings(
    val pageNavigation: PageNavigation = PageNavigation.SWIPE,
    val zoomGesture: ZoomGesture = ZoomGesture.DOUBLE_TAP,
    val readingDirection: ReadingDirection = ReadingDirection.LEFT_TO_RIGHT,
    val experience: ReaderExperience = ReaderExperience.PAGE_TURN_3D
)

/** 3D Page Turn never accepts pinch; normalize old settings and new edits. */
internal fun GlobalReaderSettings.withCompatibleZoom(): GlobalReaderSettings =
    if (experience == ReaderExperience.PAGE_TURN_3D && zoomGesture != ZoomGesture.DOUBLE_TAP) {
        copy(zoomGesture = ZoomGesture.DOUBLE_TAP)
    } else {
        this
    }

private val globalPageNavigationKey = stringPreferencesKey("global_page_navigation")
private val globalZoomGestureKey = stringPreferencesKey("global_zoom_gesture")
private val globalDirectionKey = stringPreferencesKey("global_reading_direction")
private val globalExperienceKey = stringPreferencesKey("global_reader_experience")

private inline fun <reified T : Enum<T>> Preferences.enumValue(
    key: Preferences.Key<String>,
    fallback: T
): T = enumValues<T>().firstOrNull { it.name == this[key] } ?: fallback

private fun Preferences.toGlobalReaderSettings() = GlobalReaderSettings(
    pageNavigation = enumValue(globalPageNavigationKey, PageNavigation.SWIPE),
    zoomGesture = enumValue(globalZoomGestureKey, ZoomGesture.PINCH),
    readingDirection = enumValue(globalDirectionKey, ReadingDirection.LEFT_TO_RIGHT),
    experience = enumValue(globalExperienceKey, ReaderExperience.PAGE_TURN_3D)
).withCompatibleZoom()

@Singleton
class ReaderPreferences @Inject constructor(
    @ApplicationContext private val context: Context
) {
    val globalSettings: Flow<GlobalReaderSettings> =
        context.readerPreferencesDataStore.data
            .map { it.toGlobalReaderSettings() }
            .distinctUntilChanged()

    suspend fun saveGlobalSettings(settings: GlobalReaderSettings) {
        // Mode and its required zoom gesture are committed together.
        // Retain all legacy per-comic layout keys.
        val compatible = settings.withCompatibleZoom()
        context.readerPreferencesDataStore.edit { preferences ->
            preferences[globalPageNavigationKey] = compatible.pageNavigation.name
            preferences[globalZoomGestureKey] = compatible.zoomGesture.name
            preferences[globalDirectionKey] = compatible.readingDirection.name
            preferences[globalExperienceKey] = compatible.experience.name
        }
    }

    fun readingMode(comicId: Long): Flow<ReadingMode> =
        context.readerPreferencesDataStore.data.map { preferences ->
            preferences[readingModeKey(comicId)]
                ?.let { stored -> ReadingMode.entries.firstOrNull { it.name == stored } }
                ?: ReadingMode.HORIZONTAL_PAGES
        }

    fun readingDirection(comicId: Long): Flow<ReadingDirection> =
        context.readerPreferencesDataStore.data.map { preferences ->
            preferences[readingDirectionKey(comicId)]
                ?.let { stored -> ReadingDirection.entries.firstOrNull { it.name == stored } }
                ?: ReadingDirection.LEFT_TO_RIGHT
        }

    suspend fun saveReadingMode(comicId: Long, mode: ReadingMode) {
        context.readerPreferencesDataStore.edit { preferences ->
            preferences[readingModeKey(comicId)] = mode.name
        }
    }

    suspend fun saveReadingDirection(comicId: Long, direction: ReadingDirection) {
        context.readerPreferencesDataStore.edit { preferences ->
            preferences[readingDirectionKey(comicId)] = direction.name
        }
    }

    private fun readingModeKey(comicId: Long) =
        stringPreferencesKey("reading_mode_$comicId")

    private fun readingDirectionKey(comicId: Long) =
        stringPreferencesKey("reading_direction_$comicId")
}
