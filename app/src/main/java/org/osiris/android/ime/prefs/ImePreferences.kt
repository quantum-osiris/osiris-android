package org.osiris.android.ime.prefs

import android.content.Context
import android.os.Build
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import org.osiris.android.ime.cloud.CloudProvider
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import java.io.IOException

val Context.osirisImeDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "osiris_nexus_ime_prefs_v2"
)

enum class ImeLayoutMode(val label: String) {
    SPLIT("Samsung Split"),
    STANDARD("Standard Full"),
    FLOATING("Floating"),
    ONE_HANDED_LEFT("One-Handed Left"),
    ONE_HANDED_RIGHT("One-Handed Right");

    companion object {
        fun fromName(raw: String?, fallback: ImeLayoutMode): ImeLayoutMode =
            entries.firstOrNull { it.name == raw } ?: fallback
    }
}

enum class ImeThemePreset(val label: String, val subtitle: String) {
    AMOLED_PITCH_BLACK("AMOLED Pitch Black", "True #000000 background for zero OLED bleed"),
    SAMSUNG_HIGH_CONTRAST("Samsung High-Contrast", "Olive alpha keys + amber number row"),
    MATERIAL_YOU_DYNAMIC("Material You", "Follows Android dynamic system wallpaper accents"),
    OSIRIS_CYAN_SLATE("OSIRIS Sovereign", "Deep tactical slate with cyan action accents");

    companion object {
        fun fromName(raw: String?): ImeThemePreset =
            entries.firstOrNull { it.name == raw } ?: OSIRIS_CYAN_SLATE
    }
}

data class ImeThemePalette(
    val keyboardBackground: Color,
    val ribbonBackground: Color,
    val alphaKeyContainer: Color,
    val numberKeyContainer: Color,
    val modifierKeyContainer: Color,
    val actionKeyContainer: Color,
    val keyBorder: Color,
    val keyLabelPrimary: Color,
    val keyLabelSecondary: Color,
    val actionKeyLabel: Color,
    val bypassBadgeTint: Color
)

@Composable
fun resolveImeThemePalette(preset: ImeThemePreset): ImeThemePalette {
    val context = LocalContext.current
    return when (preset) {
        ImeThemePreset.AMOLED_PITCH_BLACK -> ImeThemePalette(
            keyboardBackground = Color(0xFF000000),
            ribbonBackground = Color(0xFF0A0A0A),
            alphaKeyContainer = Color(0xFF141414),
            numberKeyContainer = Color(0xFF101010),
            modifierKeyContainer = Color(0xFF1C1C1C),
            actionKeyContainer = Color(0xFF008B9E),
            keyBorder = Color(0xFF2C2C2C),
            keyLabelPrimary = Color(0xFFF5F5F5),
            keyLabelSecondary = Color(0xFF8E8E93),
            actionKeyLabel = Color(0xFFFFFFFF),
            bypassBadgeTint = Color(0xFFFFB300)
        )

        ImeThemePreset.SAMSUNG_HIGH_CONTRAST -> ImeThemePalette(
            keyboardBackground = Color(0xFF000000),
            ribbonBackground = Color(0xFF0D0D0D),
            alphaKeyContainer = Color(0xFF33390C),
            numberKeyContainer = Color(0xFF7B4F08),
            modifierKeyContainer = Color(0xFF23272A),
            actionKeyContainer = Color(0xFF2C3237),
            keyBorder = Color(0xFF4F561B),
            keyLabelPrimary = Color(0xFFFFFFFF),
            keyLabelSecondary = Color(0xFFD6DCAA),
            actionKeyLabel = Color(0xFFFFFFFF),
            bypassBadgeTint = Color(0xFFFFCA28)
        )

        ImeThemePreset.MATERIAL_YOU_DYNAMIC -> {
            val scheme = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                dynamicDarkColorScheme(context)
            } else {
                null
            }
            ImeThemePalette(
                keyboardBackground = scheme?.surfaceContainerLowest ?: Color(0xFF1B1B1F),
                ribbonBackground = scheme?.surfaceContainerLow ?: Color(0xFF212126),
                alphaKeyContainer = scheme?.surfaceContainerHigh ?: Color(0xFF2F3036),
                numberKeyContainer = scheme?.surfaceContainer ?: Color(0xFF28292E),
                modifierKeyContainer = scheme?.secondaryContainer ?: Color(0xFF3B4254),
                actionKeyContainer = scheme?.primary ?: Color(0xFFA8C7FA),
                keyBorder = scheme?.outlineVariant ?: Color(0xFF44474E),
                keyLabelPrimary = scheme?.onSurface ?: Color(0xFFE3E2E6),
                keyLabelSecondary = scheme?.onSurfaceVariant ?: Color(0xFFC4C6D0),
                actionKeyLabel = scheme?.onPrimary ?: Color(0xFF062E6F),
                bypassBadgeTint = Color(0xFFFFB74D)
            )
        }

        ImeThemePreset.OSIRIS_CYAN_SLATE -> ImeThemePalette(
            keyboardBackground = Color(0xFF090E14),
            ribbonBackground = Color(0xFF0D151F),
            alphaKeyContainer = Color(0xFF15202D),
            numberKeyContainer = Color(0xFF111A25),
            modifierKeyContainer = Color(0xFF1A2838),
            actionKeyContainer = Color(0xFF0891B2),
            keyBorder = Color(0xFF24364B),
            keyLabelPrimary = Color(0xFFEBF4FA),
            keyLabelSecondary = Color(0xFF7D97B2),
            actionKeyLabel = Color(0xFFFFFFFF),
            bypassBadgeTint = Color(0xFFF59E0B)
        )
    }
}

data class ImeConfig(
    val unfoldedLayoutMode: ImeLayoutMode = ImeLayoutMode.SPLIT,
    val foldedLayoutMode: ImeLayoutMode = ImeLayoutMode.STANDARD,
    val splitGutterWidthDp: Int = DEFAULT_SAMSUNG_SPLIT_GUTTER_DP,
    val keyHeightDp: Int = DEFAULT_KEY_HEIGHT_DP,
    val showNumberRow: Boolean = true,
    val showKeyBorders: Boolean = true,
    val showSecondaryHints: Boolean = true,
    val hapticsEnabled: Boolean = true,
    val hapticDurationMs: Int = 12,
    val longPressDelayMs: Int = 240,
    val spacebarTrackpadEnabled: Boolean = true,
    val backspaceSwipeDeleteEnabled: Boolean = true,
    val themePreset: ImeThemePreset = ImeThemePreset.OSIRIS_CYAN_SLATE,
    val allowVerifiedTermuxRawInput: Boolean = true,
    val allowTermuxNoPersonalizedFlag: Boolean = true,
    val showTerminalHudInTermux: Boolean = true,
    val forceManualBypassMask: Boolean = false,
    val activeCloudProvider: CloudProvider = CloudProvider.GEMINI
) {
    companion object {
        const val MIN_GUTTER_DP = 80
        const val MAX_GUTTER_DP = 220
        const val DEFAULT_SAMSUNG_SPLIT_GUTTER_DP = 156

        const val MIN_KEY_HEIGHT_DP = 38
        const val MAX_KEY_HEIGHT_DP = 62
        const val DEFAULT_KEY_HEIGHT_DP = 46

        const val MIN_HAPTIC_MS = 1
        const val MAX_HAPTIC_MS = 40

        const val MIN_LONG_PRESS_MS = 150
        const val MAX_LONG_PRESS_MS = 500
    }
}

class ImePreferencesRepository(private val dataStore: DataStore<Preferences>) {

    private object Keys {
        val UNFOLDED_MODE = stringPreferencesKey("unfolded_layout_mode")
        val FOLDED_MODE = stringPreferencesKey("folded_layout_mode")
        val SPLIT_GUTTER_DP = intPreferencesKey("split_gutter_width_dp")
        val KEY_HEIGHT_DP = intPreferencesKey("key_height_dp")
        val SHOW_NUMBER_ROW = booleanPreferencesKey("show_number_row")
        val SHOW_KEY_BORDERS = booleanPreferencesKey("show_key_borders")
        val SHOW_SECONDARY_HINTS = booleanPreferencesKey("show_secondary_hints")
        val HAPTICS_ENABLED = booleanPreferencesKey("haptics_enabled")
        val HAPTIC_DURATION_MS = intPreferencesKey("haptic_duration_ms")
        val LONG_PRESS_DELAY_MS = intPreferencesKey("long_press_delay_ms")
        val SPACEBAR_TRACKPAD = booleanPreferencesKey("spacebar_trackpad_enabled")
        val BACKSPACE_SWIPE_DELETE = booleanPreferencesKey("backspace_swipe_delete_enabled")
        val THEME_PRESET = stringPreferencesKey("theme_preset")
        val ALLOW_TERMUX_RAW = booleanPreferencesKey("allow_verified_termux_raw_input")
        val ALLOW_TERMUX_NO_PERSONALIZED = booleanPreferencesKey("allow_termux_no_personalized")
        val SHOW_TERMINAL_HUD = booleanPreferencesKey("show_terminal_hud_in_termux")
        val FORCE_MANUAL_BYPASS = booleanPreferencesKey("force_manual_bypass_mask")
        val ACTIVE_CLOUD_PROVIDER = stringPreferencesKey("active_cloud_provider")
    }

    val configFlow: Flow<ImeConfig> = dataStore.data
        .catch { err ->
            if (err is IOException) emit(emptyPreferences()) else throw err
        }
        .map { prefs ->
            ImeConfig(
                unfoldedLayoutMode = ImeLayoutMode.fromName(
                    prefs[Keys.UNFOLDED_MODE],
                    ImeLayoutMode.SPLIT
                ),
                foldedLayoutMode = ImeLayoutMode.fromName(
                    prefs[Keys.FOLDED_MODE],
                    ImeLayoutMode.STANDARD
                ),
                splitGutterWidthDp = (prefs[Keys.SPLIT_GUTTER_DP]
                    ?: ImeConfig.DEFAULT_SAMSUNG_SPLIT_GUTTER_DP)
                    .coerceIn(ImeConfig.MIN_GUTTER_DP, ImeConfig.MAX_GUTTER_DP),
                keyHeightDp = (prefs[Keys.KEY_HEIGHT_DP]
                    ?: ImeConfig.DEFAULT_KEY_HEIGHT_DP)
                    .coerceIn(ImeConfig.MIN_KEY_HEIGHT_DP, ImeConfig.MAX_KEY_HEIGHT_DP),
                showNumberRow = prefs[Keys.SHOW_NUMBER_ROW] ?: true,
                showKeyBorders = prefs[Keys.SHOW_KEY_BORDERS] ?: true,
                showSecondaryHints = prefs[Keys.SHOW_SECONDARY_HINTS] ?: true,
                hapticsEnabled = prefs[Keys.HAPTICS_ENABLED] ?: true,
                hapticDurationMs = (prefs[Keys.HAPTIC_DURATION_MS] ?: 12)
                    .coerceIn(ImeConfig.MIN_HAPTIC_MS, ImeConfig.MAX_HAPTIC_MS),
                longPressDelayMs = (prefs[Keys.LONG_PRESS_DELAY_MS] ?: 240)
                    .coerceIn(ImeConfig.MIN_LONG_PRESS_MS, ImeConfig.MAX_LONG_PRESS_MS),
                spacebarTrackpadEnabled = prefs[Keys.SPACEBAR_TRACKPAD] ?: true,
                backspaceSwipeDeleteEnabled = prefs[Keys.BACKSPACE_SWIPE_DELETE] ?: true,
                themePreset = ImeThemePreset.fromName(prefs[Keys.THEME_PRESET]),
                allowVerifiedTermuxRawInput = prefs[Keys.ALLOW_TERMUX_RAW] ?: true,
                allowTermuxNoPersonalizedFlag = prefs[Keys.ALLOW_TERMUX_NO_PERSONALIZED] ?: true,
                showTerminalHudInTermux = prefs[Keys.SHOW_TERMINAL_HUD] ?: true,
                forceManualBypassMask = prefs[Keys.FORCE_MANUAL_BYPASS] ?: false,
                activeCloudProvider = CloudProvider.fromName(prefs[Keys.ACTIVE_CLOUD_PROVIDER])
            )
        }

    suspend fun setUnfoldedLayoutMode(mode: ImeLayoutMode) =
        dataStore.edit { it[Keys.UNFOLDED_MODE] = mode.name }

    suspend fun setFoldedLayoutMode(mode: ImeLayoutMode) =
        dataStore.edit { it[Keys.FOLDED_MODE] = mode.name }

    suspend fun setSplitGutterWidthDp(dp: Int) = dataStore.edit {
        it[Keys.SPLIT_GUTTER_DP] = dp.coerceIn(ImeConfig.MIN_GUTTER_DP, ImeConfig.MAX_GUTTER_DP)
    }

    suspend fun setKeyHeightDp(dp: Int) = dataStore.edit {
        it[Keys.KEY_HEIGHT_DP] = dp.coerceIn(ImeConfig.MIN_KEY_HEIGHT_DP, ImeConfig.MAX_KEY_HEIGHT_DP)
    }

    suspend fun setShowNumberRow(enabled: Boolean) =
        dataStore.edit { it[Keys.SHOW_NUMBER_ROW] = enabled }

    suspend fun setShowKeyBorders(enabled: Boolean) =
        dataStore.edit { it[Keys.SHOW_KEY_BORDERS] = enabled }

    suspend fun setShowSecondaryHints(enabled: Boolean) =
        dataStore.edit { it[Keys.SHOW_SECONDARY_HINTS] = enabled }

    suspend fun setHapticsEnabled(enabled: Boolean) =
        dataStore.edit { it[Keys.HAPTICS_ENABLED] = enabled }

    suspend fun setHapticDurationMs(ms: Int) = dataStore.edit {
        it[Keys.HAPTIC_DURATION_MS] = ms.coerceIn(ImeConfig.MIN_HAPTIC_MS, ImeConfig.MAX_HAPTIC_MS)
    }

    suspend fun setLongPressDelayMs(ms: Int) = dataStore.edit {
        it[Keys.LONG_PRESS_DELAY_MS] = ms.coerceIn(ImeConfig.MIN_LONG_PRESS_MS, ImeConfig.MAX_LONG_PRESS_MS)
    }

    suspend fun setSpacebarTrackpadEnabled(enabled: Boolean) =
        dataStore.edit { it[Keys.SPACEBAR_TRACKPAD] = enabled }

    suspend fun setBackspaceSwipeDeleteEnabled(enabled: Boolean) =
        dataStore.edit { it[Keys.BACKSPACE_SWIPE_DELETE] = enabled }

    suspend fun setThemePreset(preset: ImeThemePreset) =
        dataStore.edit { it[Keys.THEME_PRESET] = preset.name }

    suspend fun setAllowVerifiedTermuxRawInput(enabled: Boolean) =
        dataStore.edit { it[Keys.ALLOW_TERMUX_RAW] = enabled }

    suspend fun setAllowTermuxNoPersonalizedFlag(enabled: Boolean) =
        dataStore.edit { it[Keys.ALLOW_TERMUX_NO_PERSONALIZED] = enabled }

    suspend fun setShowTerminalHudInTermux(enabled: Boolean) =
        dataStore.edit { it[Keys.SHOW_TERMINAL_HUD] = enabled }

    suspend fun setForceManualBypassMask(enabled: Boolean) =
        dataStore.edit { it[Keys.FORCE_MANUAL_BYPASS] = enabled }

    suspend fun setActiveCloudProvider(provider: CloudProvider) =
        dataStore.edit { it[Keys.ACTIVE_CLOUD_PROVIDER] = provider.name }

    suspend fun resetToFold8Defaults() = dataStore.edit { it.clear() }
}
