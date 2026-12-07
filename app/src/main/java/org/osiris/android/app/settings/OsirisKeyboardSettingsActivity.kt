package org.osiris.android.app.settings

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.osiris.android.app.theme.OSIRISAndroidTheme
import org.osiris.android.keyboard.consumer.KeyboardThemeId
import org.osiris.android.keyboard.settings.KeyboardPreferencesStore
import org.osiris.android.keyboard.settings.OperatingMode
import org.osiris.android.keyboard.settings.SubstrateRouteMode
import org.osiris.android.keyboard.window.ImeWindowMode
import kotlin.math.roundToInt

class OsirisKeyboardSettingsActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        KeyboardPreferencesStore.ensureLoaded(applicationContext)
        setContent {
            OSIRISAndroidTheme {
                OsirisKeyboardSettingsScreen(onClose = { finish() })
            }
        }
    }
}

private val ObsidianBg = Color(0xFF0B0F15)
private val CardBg = Color(0xFF151D28)
private val CyanAccent = Color(0xFF19C6D1)
private val TextMain = Color(0xFFEAF1F8)
private val TextSub = Color(0xFF8FA1B5)

@Composable
fun OsirisKeyboardSettingsScreen(onClose: () -> Unit) {
    val ctx = LocalContext.current
    val prefs by KeyboardPreferencesStore.state.collectAsState()

    Surface(
        modifier = Modifier
            .fillMaxSize()
            .background(ObsidianBg)
            .systemBarsPadding(),
        color = ObsidianBg
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text(
                        text = "OSIRIS NEXUS Keyboard v3",
                        color = TextMain,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "Fold 8 (Android 17 / SDK 37) • Sovereign Zero-Network IME",
                        color = CyanAccent,
                        fontSize = 12.sp
                    )
                }
                SettingsChip(label = "Done", selected = true, onClick = onClose)
            }

            SettingsSectionCard("1. Sovereign Operating Mode & Substrate Routing") {
                OperatingMode.entries.forEach { mode ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(if (prefs.operatingMode == mode) CyanAccent.copy(alpha = 0.16f) else Color.Transparent)
                            .border(
                                1.dp,
                                if (prefs.operatingMode == mode) CyanAccent else Color(0xFF263345),
                                RoundedCornerShape(10.dp)
                            )
                            .clickable {
                                KeyboardPreferencesStore.update(ctx) { it.copy(operatingMode = mode) }
                            }
                            .padding(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(mode.displayTitle, color = TextMain, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                            Text(mode.subtitle, color = TextSub, fontSize = 11.sp)
                        }
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                }

                Text("Default AI Substrate Route", color = TextSub, fontSize = 12.sp)
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    SubstrateRouteMode.entries.forEach { route ->
                        SettingsChip(
                            label = route.badge,
                            selected = prefs.substrateRouteMode == route,
                            onClick = {
                                KeyboardPreferencesStore.update(ctx) { it.copy(substrateRouteMode = route) }
                            }
                        )
                    }
                }
            }

            SettingsSectionCard("2. Fold 8 Per-Posture Windowing & Split Geometry") {
                Text("Unfolded 7.6-inch Inner Display Default (sw >= 600dp)", color = TextSub, fontSize = 12.sp)
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    listOf(
                        ImeWindowMode.DOCKED_SPLIT to "Clean Split (80dp)",
                        ImeWindowMode.DOCKED_SPLIT_SPINE to "Split + Micro-Spine",
                        ImeWindowMode.ONE_HANDED_RIGHT to "One-Handed Right",
                        ImeWindowMode.FLOATING_DRAGGABLE to "Floating Card",
                        ImeWindowMode.DOCKED_STANDARD to "Full Standard"
                    ).forEach { (mode, label) ->
                        SettingsChip(
                            label = label,
                            selected = prefs.unfoldedDefaultMode == mode,
                            onClick = {
                                KeyboardPreferencesStore.update(ctx) { it.copy(unfoldedDefaultMode = mode) }
                            }
                        )
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = "Keyboard Height Scale: ${(prefs.heightScale * 100).roundToInt()}%",
                    color = TextMain,
                    fontSize = 13.sp
                )
                Slider(
                    value = prefs.heightScale,
                    onValueChange = { v -> KeyboardPreferencesStore.update(ctx) { it.copy(heightScale = v) } },
                    valueRange = 0.85f..1.20f
                )

                Text(
                    text = "Split Thumb Gutter Width: ${prefs.splitGutterDp} dp",
                    color = TextMain,
                    fontSize = 13.sp
                )
                Slider(
                    value = prefs.splitGutterDp.toFloat(),
                    onValueChange = { v ->
                        KeyboardPreferencesStore.update(ctx) { it.copy(splitGutterDp = v.roundToInt()) }
                    },
                    valueRange = 48f..112f
                )

                SettingsToggleRow(
                    title = "Dual Split Spacebars",
                    subtitle = "Separate left & right spacebars across the unfolded thumb gutter",
                    checked = prefs.dualSpacebars,
                    onCheckedChange = { v -> KeyboardPreferencesStore.update(ctx) { it.copy(dualSpacebars = v) } }
                )
                SettingsToggleRow(
                    title = "Dedicated Number Row",
                    subtitle = "Keep 1–0 visible above top alpha row",
                    checked = prefs.showNumberRow,
                    onCheckedChange = { v -> KeyboardPreferencesStore.update(ctx) { it.copy(showNumberRow = v) } }
                )
            }

            SettingsSectionCard("3. Precision Typing, Boundary Guard & Zero-Toast Clip Learning") {
                SettingsToggleRow(
                    title = "Smart Boundary Delimiter Guard",
                    subtitle = "Auto-pad missing spaces on chip/paste/Auto Enhance insert (fixes androidRun concatenation)",
                    checked = prefs.smartBoundaryPadding,
                    onCheckedChange = { v -> KeyboardPreferencesStore.update(ctx) { it.copy(smartBoundaryPadding = v) } }
                )
                SettingsToggleRow(
                    title = "Double-Space Period",
                    subtitle = "Double-tap spacebar after a word to insert '. '",
                    checked = prefs.doubleSpacePeriod,
                    onCheckedChange = { v -> KeyboardPreferencesStore.update(ctx) { it.copy(doubleSpacePeriod = v) } }
                )
                SettingsToggleRow(
                    title = "Opt-In Explicit Clip Vocabulary Learning",
                    subtitle = "Learn non-sensitive terms on explicit Safe Paste / Learn Clip (Entropy < 4.35 + LDP, zero background polling)",
                    checked = prefs.explicitClipTrainingEnabled,
                    onCheckedChange = { v -> KeyboardPreferencesStore.update(ctx) { it.copy(explicitClipTrainingEnabled = v) } }
                )
            }

            SettingsSectionCard("4. Visual Theme Profile") {
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    listOf(
                        KeyboardThemeId.OSIRIS_OBSIDIAN to "Obsidian Cyan",
                        KeyboardThemeId.OLED_PURE_BLACK to "AMOLED Pitch Black",
                        KeyboardThemeId.DAYLIGHT_PAPER to "Daylight Paper",
                        KeyboardThemeId.HIGH_CONTRAST_AMBER to "Solar High-Contrast"
                    ).forEach { (theme, label) ->
                        SettingsChip(
                            label = label,
                            selected = prefs.theme == theme,
                            onClick = { KeyboardPreferencesStore.update(ctx) { it.copy(theme = theme) } }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsSectionCard(title: String, content: @Composable () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(CardBg)
            .border(1.dp, Color(0xFF263345), RoundedCornerShape(14.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(title, color = CyanAccent, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        content()
    }
}

@Composable
private fun SettingsToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, color = TextMain, fontSize = 13.5.sp, fontWeight = FontWeight.Medium)
            Text(subtitle, color = TextSub, fontSize = 11.sp)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun SettingsChip(label: String, selected: Boolean, onClick: () -> Unit) {
    Text(
        text = label,
        color = if (selected) ObsidianBg else TextMain,
        fontSize = 12.5.sp,
        fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
        modifier = Modifier
            .clip(RoundedCornerShape(14.dp))
            .background(if (selected) CyanAccent else Color(0xFF202B3A))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 7.dp)
    )
}
