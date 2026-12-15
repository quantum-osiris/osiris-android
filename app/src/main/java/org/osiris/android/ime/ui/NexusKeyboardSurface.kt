package org.osiris.android.ime.ui

import android.view.inputmethod.InputConnection
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Backspace
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.KeyboardReturn
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withTimeoutOrNull
import org.osiris.android.ime.clipboard.EncryptedClipboardRepository
import org.osiris.android.ime.clipboard.NexusClipboardDrawer
import org.osiris.android.ime.hud.DualSubstrateHudController
import org.osiris.android.ime.hud.DualSubstrateTerminalHudStrip
import org.osiris.android.ime.prefs.ImeConfig
import org.osiris.android.ime.prefs.ImeLayoutMode
import org.osiris.android.ime.prefs.ImeThemePalette
import org.osiris.android.ime.prefs.resolveImeThemePalette
import org.osiris.android.ime.privacy.PrivacyDecision
import org.osiris.android.ime.privacy.SurfaceTrust
import kotlin.math.abs
import kotlin.math.roundToInt

enum class ShiftState {
    LOWER,
    SHIFTED,
    CAPS_LOCK
}

enum class KeyPage {
    ALPHA,
    SYMBOLS_PRIMARY,
    SYMBOLS_SECONDARY
}

enum class KeyRole {
    ALPHA,
    NUMBER,
    SHIFT,
    BACKSPACE,
    PAGE_SWITCH,
    SPACE,
    ENTER,
    PUNCTUATION
}

data class KeySpec(
    val primary: String,
    val secondary: String? = null,
    val weight: Float = 1f,
    val role: KeyRole = KeyRole.ALPHA
)

interface KeyboardActionListener {
    fun onCommitText(text: String)
    fun onBackspaceChar()
    fun onSwipeDeleteWords(wordCount: Int, finalized: Boolean)
    fun onCancelSwipeDelete()
    fun onMoveCursor(deltaChars: Int, extendSelection: Boolean)
    fun onEnterAction()
    fun onSwitchVoiceIme()
    fun onOpenImeSettings()
    fun onCycleActiveLayoutMode()
    fun onSwapOneHandedSide(toRight: Boolean)
    fun onToggleManualBypassShield()
    fun onHapticTick(strong: Boolean = false)
}

private object SamsungFoldKeyMaps {

    val numberLeft = listOf(
        KeySpec("1", "!", role = KeyRole.NUMBER),
        KeySpec("2", "@", role = KeyRole.NUMBER),
        KeySpec("3", "#", role = KeyRole.NUMBER),
        KeySpec("4", "$", role = KeyRole.NUMBER),
        KeySpec("5", "%", role = KeyRole.NUMBER)
    )
    val numberRight = listOf(
        KeySpec("6", "^", role = KeyRole.NUMBER),
        KeySpec("7", "&", role = KeyRole.NUMBER),
        KeySpec("8", "*", role = KeyRole.NUMBER),
        KeySpec("9", "(", role = KeyRole.NUMBER),
        KeySpec("0", ")", role = KeyRole.NUMBER)
    )

    val alphaRow2Left = listOf(
        KeySpec("q", "%"), KeySpec("w", "\\"), KeySpec("e", "|"),
        KeySpec("r", "="), KeySpec("t", "[")
    )
    val alphaRow2Right = listOf(
        KeySpec("y", "]"), KeySpec("u", "<"), KeySpec("i", ">"),
        KeySpec("o", "{"), KeySpec("p", "}")
    )

    // Asymmetric clean home-row split: NO duplicate 'g'
    val alphaRow3Left = listOf(
        KeySpec("a", "@"), KeySpec("s", "#"), KeySpec("d", "$"),
        KeySpec("f", "_"), KeySpec("g", "&")
    )
    val alphaRow3Right = listOf(
        KeySpec("h", "-"), KeySpec("j", "+"),
        KeySpec("k", "("), KeySpec("l", ")")
    )

    // Row 4 Shift Left & Backspace Right: NO duplicate 'v'
    val alphaRow4Left = listOf(
        KeySpec("⇧", weight = 1.28f, role = KeyRole.SHIFT),
        KeySpec("z", "*"), KeySpec("x", "\""),
        KeySpec("c", "'"), KeySpec("v", ":")
    )
    val alphaRow4Right = listOf(
        KeySpec("b", ";"), KeySpec("n", "!"), KeySpec("m", "?"),
        KeySpec("⌫", weight = 1.28f, role = KeyRole.BACKSPACE)
    )

    val sym1Row2Left = listOf(
        KeySpec("+"), KeySpec("×"), KeySpec("÷"), KeySpec("="), KeySpec("/")
    )
    val sym1Row2Right = listOf(
        KeySpec("_"), KeySpec("<"), KeySpec(">"), KeySpec("["), KeySpec("]")
    )
    val sym1Row3Left = listOf(
        KeySpec("!"), KeySpec("@"), KeySpec("#"), KeySpec("$"), KeySpec("%")
    )
    val sym1Row3Right = listOf(
        KeySpec("^"), KeySpec("&"), KeySpec("*"), KeySpec("("), KeySpec(")")
    )
    val sym1Row4Left = listOf(
        KeySpec("1/2", weight = 1.28f, role = KeyRole.PAGE_SWITCH),
        KeySpec("-"), KeySpec("'"), KeySpec("\""), KeySpec(":")
    )
    val sym1Row4Right = listOf(
        KeySpec(";"), KeySpec(","), KeySpec("?"),
        KeySpec("⌫", weight = 1.28f, role = KeyRole.BACKSPACE)
    )

    val sym2Row2Left = listOf(
        KeySpec("`"), KeySpec("~"), KeySpec("\\"), KeySpec("|"), KeySpec("{")
    )
    val sym2Row2Right = listOf(
        KeySpec("}"), KeySpec("€"), KeySpec("£"), KeySpec("¥"), KeySpec("₩")
    )
    val sym2Row3Left = listOf(
        KeySpec("°"), KeySpec("•"), KeySpec("○"), KeySpec("●"), KeySpec("□")
    )
    val sym2Row3Right = listOf(
        KeySpec("■"), KeySpec("♤"), KeySpec("♡"), KeySpec("♢"), KeySpec("♧")
    )
    val sym2Row4Left = listOf(
        KeySpec("2/2", weight = 1.28f, role = KeyRole.PAGE_SWITCH),
        KeySpec("☆"), KeySpec("▪"), KeySpec("¤"), KeySpec("《")
    )
    val sym2Row4Right = listOf(
        KeySpec("》"), KeySpec("¡"), KeySpec("¿"),
        KeySpec("⌫", weight = 1.28f, role = KeyRole.BACKSPACE)
    )
}

@Composable
fun NexusKeyboardSurface(
    config: ImeConfig,
    isUnfoldedWidePosture: Boolean,
    privacyDecision: PrivacyDecision,
    hudController: DualSubstrateHudController,
    clipboardRepository: EncryptedClipboardRepository,
    listener: KeyboardActionListener,
    inputConnectionProvider: () -> InputConnection?
) {
    val palette = resolveImeThemePalette(config.themePreset)
    val activeMode = if (isUnfoldedWidePosture) {
        config.unfoldedLayoutMode
    } else {
        config.foldedLayoutMode
    }

    var shiftState by remember { mutableStateOf(ShiftState.LOWER) }
    var keyPage by remember { mutableStateOf(KeyPage.ALPHA) }
    var lastShiftTapMs by remember { mutableStateOf(0L) }
    var showToolDrawer by remember { mutableStateOf(false) }
    var showClipboardDrawer by remember { mutableStateOf(false) }

    LaunchedEffect(privacyDecision.bypass) {
        if (privacyDecision.bypass && showClipboardDrawer) {
            showClipboardDrawer = false
        }
    }

    val isTermuxHost = privacyDecision.surfaceTrust == SurfaceTrust.SOVEREIGN_LOCAL_TERMINAL ||
        privacyDecision.targetPackage == "com.termux"
    var manualHudToggle by remember(isTermuxHost) {
        mutableStateOf(isTermuxHost && config.showTerminalHudInTermux)
    }

    var floatOffsetX by remember { mutableFloatStateOf(0f) }
    var floatOffsetY by remember { mutableFloatStateOf(0f) }

    val rowsCount = if (config.showNumberRow) 5 else 4
    val matrixHeightDp = ((config.keyHeightDp * rowsCount) + (rowsCount * 5) + 12).dp

    val handleKeyTap: (KeySpec, Boolean) -> Unit = { spec, isLongPress ->
        when (spec.role) {
            KeyRole.SHIFT -> {
                listener.onHapticTick()
                val now = System.currentTimeMillis()
                shiftState = when {
                    isLongPress -> ShiftState.CAPS_LOCK
                    shiftState == ShiftState.SHIFTED && (now - lastShiftTapMs) < 380L ->
                        ShiftState.CAPS_LOCK
                    shiftState == ShiftState.LOWER -> ShiftState.SHIFTED
                    else -> ShiftState.LOWER
                }
                lastShiftTapMs = now
            }

            KeyRole.PAGE_SWITCH -> {
                listener.onHapticTick()
                keyPage = when (spec.primary) {
                    "!#1" -> KeyPage.SYMBOLS_PRIMARY
                    "1/2" -> KeyPage.SYMBOLS_SECONDARY
                    "2/2" -> KeyPage.SYMBOLS_PRIMARY
                    else -> KeyPage.ALPHA
                }
            }

            KeyRole.ENTER -> {
                listener.onHapticTick(strong = true)
                listener.onEnterAction()
            }

            KeyRole.SPACE -> {
                listener.onHapticTick()
                listener.onCommitText(" ")
            }

            KeyRole.BACKSPACE -> {
                listener.onHapticTick()
                listener.onBackspaceChar()
            }

            KeyRole.ALPHA, KeyRole.NUMBER, KeyRole.PUNCTUATION -> {
                listener.onHapticTick(strong = isLongPress)
                val out = if (isLongPress && spec.secondary != null) {
                    spec.secondary
                } else if (keyPage == KeyPage.ALPHA && shiftState != ShiftState.LOWER) {
                    spec.primary.uppercase()
                } else {
                    spec.primary
                }
                listener.onCommitText(out)
                if (shiftState == ShiftState.SHIFTED && keyPage == KeyPage.ALPHA) {
                    shiftState = ShiftState.LOWER
                }
            }
        }
    }

    val rootModifier = if (activeMode == ImeLayoutMode.FLOATING) {
        Modifier
            .offset { IntOffset(floatOffsetX.roundToInt(), floatOffsetY.roundToInt()) }
            .padding(horizontal = 24.dp, vertical = 8.dp)
            .width(if (isUnfoldedWidePosture) 460.dp else 340.dp)
            .clip(RoundedCornerShape(18.dp))
            .border(1.dp, palette.keyBorder, RoundedCornerShape(18.dp))
            .background(palette.keyboardBackground)
    } else {
        Modifier
            .fillMaxWidth()
            .background(palette.keyboardBackground)
            .windowInsetsPadding(WindowInsets.navigationBars)
    }

    Column(modifier = rootModifier) {
        if (activeMode == ImeLayoutMode.FLOATING) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(22.dp)
                    .background(palette.ribbonBackground)
                    .pointerInput(Unit) {
                        detectDragGestures { change, dragAmount ->
                            change.consume()
                            floatOffsetX += dragAmount.x
                            floatOffsetY = (floatOffsetY + dragAmount.y).coerceAtMost(0f)
                        }
                    },
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Default.DragHandle,
                    contentDescription = "Drag Floating Keyboard",
                    tint = palette.keyLabelSecondary,
                    modifier = Modifier.size(18.dp)
                )
            }
        }

        GboardQuickRibbonHeader(
            palette = palette,
            activeMode = activeMode,
            privacyDecision = privacyDecision,
            manualShieldOn = config.forceManualBypassMask,
            hudExpanded = manualHudToggle,
            clipboardOpen = showClipboardDrawer,
            onToggleToolDrawer = {
                listener.onHapticTick()
                showToolDrawer = !showToolDrawer
            },
            onToggleClipboardDrawer = {
                if (!privacyDecision.bypass) {
                    listener.onHapticTick()
                    val opening = !showClipboardDrawer
                    showClipboardDrawer = opening
                    if (opening) {
                        clipboardRepository.captureCurrentSystemClipExplicit(privacyDecision)
                    }
                }
            },
            onCycleLayoutMode = {
                listener.onHapticTick()
                showClipboardDrawer = false
                listener.onCycleActiveLayoutMode()
            },
            onTriggerAutoEnhance = {
                listener.onHapticTick(strong = true)
                showClipboardDrawer = false
                manualHudToggle = true
                hudController.submitSelectedTextForProcessing(
                    ic = inputConnectionProvider(),
                    privacyDecision = privacyDecision,
                    mode = "enhance"
                )
            },
            onToggleTerminalHud = {
                listener.onHapticTick()
                manualHudToggle = !manualHudToggle
            },
            onToggleManualShield = {
                listener.onHapticTick(strong = true)
                listener.onToggleManualBypassShield()
            },
            onOpenSettings = {
                listener.onHapticTick()
                listener.onOpenImeSettings()
            },
            onSwitchVoice = {
                listener.onHapticTick()
                listener.onSwitchVoiceIme()
            }
        )

        AnimatedVisibility(visible = showToolDrawer) {
            QuickSymbolUtilityDrawer(
                palette = palette,
                onInsertToken = { token ->
                    listener.onHapticTick()
                    listener.onCommitText(token)
                }
            )
        }

        AnimatedVisibility(visible = manualHudToggle && !privacyDecision.bypass) {
            DualSubstrateTerminalHudStrip(
                controller = hudController,
                privacyDecision = privacyDecision,
                showTerminalMacros = isTermuxHost || manualHudToggle,
                palette = palette,
                inputConnectionProvider = inputConnectionProvider
            )
        }

        if (showClipboardDrawer && !privacyDecision.bypass) {
            NexusClipboardDrawer(
                repository = clipboardRepository,
                privacyDecision = privacyDecision,
                palette = palette,
                drawerHeight = matrixHeightDp,
                isWideUnfolded = isUnfoldedWidePosture,
                onInsertSnippet = { snippet ->
                    listener.onHapticTick()
                    listener.onCommitText(snippet)
                },
                onPinCurrentSelectionFromEditor = {
                    inputConnectionProvider()?.getSelectedText(0)?.toString()
                },
                onCloseDrawer = {
                    listener.onHapticTick()
                    showClipboardDrawer = false
                }
            )
        } else {
            when (activeMode) {
                ImeLayoutMode.SPLIT -> {
                    SamsungSplitKeyMatrix(
                        config = config,
                        palette = palette,
                        shiftState = shiftState,
                        keyPage = keyPage,
                        onKeyTap = handleKeyTap,
                        listener = listener
                    )
                }

                ImeLayoutMode.ONE_HANDED_LEFT, ImeLayoutMode.ONE_HANDED_RIGHT -> {
                    val dockedRight = activeMode == ImeLayoutMode.ONE_HANDED_RIGHT
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (dockedRight) {
                            OneHandedDockSwapRail(
                                palette = palette,
                                pointRight = false,
                                heightDp = (config.keyHeightDp * 4.8f).dp,
                                onSwap = { listener.onSwapOneHandedSide(toRight = false) }
                            )
                        }
                        Box(modifier = Modifier.weight(1f)) {
                            StandardStaggeredKeyMatrix(
                                config = config,
                                palette = palette,
                                shiftState = shiftState,
                                keyPage = keyPage,
                                onKeyTap = handleKeyTap,
                                listener = listener
                            )
                        }
                        if (!dockedRight) {
                            OneHandedDockSwapRail(
                                palette = palette,
                                pointRight = true,
                                heightDp = (config.keyHeightDp * 4.8f).dp,
                                onSwap = { listener.onSwapOneHandedSide(toRight = true) }
                            )
                        }
                    }
                }

                ImeLayoutMode.STANDARD, ImeLayoutMode.FLOATING -> {
                    StandardStaggeredKeyMatrix(
                        config = config,
                        palette = palette,
                        shiftState = shiftState,
                        keyPage = keyPage,
                        onKeyTap = handleKeyTap,
                        listener = listener
                    )
                }
            }
        }
    }
}

@Composable
private fun GboardQuickRibbonHeader(
    palette: ImeThemePalette,
    activeMode: ImeLayoutMode,
    privacyDecision: PrivacyDecision,
    manualShieldOn: Boolean,
    hudExpanded: Boolean,
    clipboardOpen: Boolean,
    onToggleToolDrawer: () -> Unit,
    onToggleClipboardDrawer: () -> Unit,
    onCycleLayoutMode: () -> Unit,
    onTriggerAutoEnhance: () -> Unit,
    onToggleTerminalHud: () -> Unit,
    onToggleManualShield: () -> Unit,
    onOpenSettings: () -> Unit,
    onSwitchVoice: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(42.dp)
            .background(palette.ribbonBackground)
            .padding(horizontal = 6.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            RibbonIconBtn(Icons.Default.Apps, "Tools", palette.keyLabelPrimary, onClick = onToggleToolDrawer)
            RibbonIconBtn(
                icon = Icons.Default.ContentPaste,
                contentDesc = "Governed Clipboard",
                tint = when {
                    privacyDecision.bypass -> palette.keyLabelSecondary.copy(alpha = 0.4f)
                    clipboardOpen -> Color(0xFF38BDF8)
                    else -> palette.keyLabelPrimary
                },
                enabled = !privacyDecision.bypass,
                onClick = onToggleClipboardDrawer
            )
            RibbonIconBtn(
                icon = Icons.Default.Keyboard,
                contentDesc = "Layout: ${activeMode.label}",
                tint = palette.keyLabelPrimary,
                onClick = onCycleLayoutMode
            )
        }

        if (privacyDecision.bypass) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = palette.bypassBadgeTint.copy(alpha = 0.16f),
                border = BorderStroke(1.dp, palette.bypassBadgeTint.copy(alpha = 0.5f)),
                modifier = Modifier.clickable(onClick = onToggleManualShield)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Default.Lock,
                        contentDescription = null,
                        tint = palette.bypassBadgeTint,
                        modifier = Modifier.size(12.dp)
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = if (manualShieldOn) "Shield ON (Tap to lift)" else "Zero-Telemetry",
                        color = palette.bypassBadgeTint,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }

        Row(verticalAlignment = Alignment.CenterVertically) {
            RibbonIconBtn(
                icon = Icons.Default.AutoAwesome,
                contentDesc = "Auto Enhance",
                tint = if (privacyDecision.bypass) palette.keyLabelSecondary.copy(alpha = 0.35f)
                else Color(0xFF38BDF8),
                enabled = !privacyDecision.bypass,
                onClick = onTriggerAutoEnhance
            )
            RibbonIconBtn(
                icon = Icons.Default.Terminal,
                contentDesc = "Dual-Substrate HUD",
                tint = when {
                    privacyDecision.bypass -> palette.keyLabelSecondary.copy(alpha = 0.35f)
                    hudExpanded -> Color(0xFF34D399)
                    else -> palette.keyLabelPrimary
                },
                enabled = !privacyDecision.bypass,
                onClick = onToggleTerminalHud
            )
            RibbonIconBtn(
                icon = if (manualShieldOn || privacyDecision.bypass) Icons.Default.Lock
                else Icons.Default.LockOpen,
                contentDesc = "Privacy Shield",
                tint = if (manualShieldOn) palette.bypassBadgeTint else palette.keyLabelSecondary,
                onClick = onToggleManualShield
            )
            RibbonIconBtn(
                icon = Icons.Default.Settings,
                contentDesc = "OSIRIS IME Settings",
                tint = palette.keyLabelPrimary,
                onClick = onOpenSettings
            )
            RibbonIconBtn(
                icon = Icons.Default.Mic,
                contentDesc = "Voice Input",
                tint = palette.keyLabelPrimary,
                onClick = onSwitchVoice
            )
        }
    }
}

@Composable
private fun RibbonIconBtn(
    icon: ImageVector,
    contentDesc: String,
    tint: Color,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    IconButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.size(36.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDesc,
            tint = tint,
            modifier = Modifier.size(19.dp)
        )
    }
}

@Composable
private fun QuickSymbolUtilityDrawer(
    palette: ImeThemePalette,
    onInsertToken: (String) -> Unit
) {
    val tokens = listOf(
        "dna::}{::lang", "|", "&&", "||", "->", "::", "~/src/", "127.0.0.1", "`", "\"\""
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(palette.ribbonBackground)
            .padding(horizontal = 8.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        tokens.forEach { tok ->
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = palette.modifierKeyContainer,
                border = BorderStroke(1.dp, palette.keyBorder),
                modifier = Modifier.clickable { onInsertToken(tok) }
            ) {
                Text(
                    text = tok,
                    color = palette.keyLabelPrimary,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                )
            }
        }
    }
}

@Composable
private fun SamsungSplitKeyMatrix(
    config: ImeConfig,
    palette: ImeThemePalette,
    shiftState: ShiftState,
    keyPage: KeyPage,
    onKeyTap: (KeySpec, Boolean) -> Unit,
    listener: KeyboardActionListener
) {
    val rowHeight = config.keyHeightDp.dp
    val gutterWidth = config.splitGutterWidthDp.dp

    val (r2L, r2R) = when (keyPage) {
        KeyPage.ALPHA -> SamsungFoldKeyMaps.alphaRow2Left to SamsungFoldKeyMaps.alphaRow2Right
        KeyPage.SYMBOLS_PRIMARY -> SamsungFoldKeyMaps.sym1Row2Left to SamsungFoldKeyMaps.sym1Row2Right
        KeyPage.SYMBOLS_SECONDARY -> SamsungFoldKeyMaps.sym2Row2Left to SamsungFoldKeyMaps.sym2Row2Right
    }
    val (r3L, r3R) = when (keyPage) {
        KeyPage.ALPHA -> SamsungFoldKeyMaps.alphaRow3Left to SamsungFoldKeyMaps.alphaRow3Right
        KeyPage.SYMBOLS_PRIMARY -> SamsungFoldKeyMaps.sym1Row3Left to SamsungFoldKeyMaps.sym1Row3Right
        KeyPage.SYMBOLS_SECONDARY -> SamsungFoldKeyMaps.sym2Row3Left to SamsungFoldKeyMaps.sym2Row3Right
    }
    val (r4L, r4R) = when (keyPage) {
        KeyPage.ALPHA -> SamsungFoldKeyMaps.alphaRow4Left to SamsungFoldKeyMaps.alphaRow4Right
        KeyPage.SYMBOLS_PRIMARY -> SamsungFoldKeyMaps.sym1Row4Left to SamsungFoldKeyMaps.sym1Row4Right
        KeyPage.SYMBOLS_SECONDARY -> SamsungFoldKeyMaps.sym2Row4Left to SamsungFoldKeyMaps.sym2Row4Right
    }

    val pageSwitchLabel = if (keyPage == KeyPage.ALPHA) "!#1" else "ABC"
    val row5Left = listOf(
        KeySpec(pageSwitchLabel, weight = 1.15f, role = KeyRole.PAGE_SWITCH),
        KeySpec(",", "/", weight = 0.95f, role = KeyRole.PUNCTUATION),
        KeySpec("EN(US)", weight = 2.90f, role = KeyRole.SPACE)
    )
    val row5Right = listOf(
        KeySpec("EN(US)", weight = 2.90f, role = KeyRole.SPACE),
        KeySpec(".", "?", weight = 0.95f, role = KeyRole.PUNCTUATION),
        KeySpec("↵", weight = 1.35f, role = KeyRole.ENTER)
    )

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 6.dp, vertical = 5.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        if (config.showNumberRow) {
            SplitRowContainer(gutterWidth = gutterWidth, leftContent = {
                RenderKeyGroup(
                    keys = SamsungFoldKeyMaps.numberLeft,
                    rowHeight = (rowHeight * 0.88f),
                    config = config,
                    palette = palette,
                    shiftState = shiftState,
                    keyPage = keyPage,
                    onKeyTap = onKeyTap,
                    listener = listener
                )
            }, rightContent = {
                RenderKeyGroup(
                    keys = SamsungFoldKeyMaps.numberRight,
                    rowHeight = (rowHeight * 0.88f),
                    config = config,
                    palette = palette,
                    shiftState = shiftState,
                    keyPage = keyPage,
                    onKeyTap = onKeyTap,
                    listener = listener
                )
            })
        }

        SplitRowContainer(gutterWidth = gutterWidth, leftContent = {
            RenderKeyGroup(r2L, rowHeight, config, palette, shiftState, keyPage, onKeyTap, listener)
        }, rightContent = {
            RenderKeyGroup(r2R, rowHeight, config, palette, shiftState, keyPage, onKeyTap, listener)
        })

        val applyAlphaStagger = keyPage == KeyPage.ALPHA
        SplitRowContainer(gutterWidth = gutterWidth, leftContent = {
            if (applyAlphaStagger) {
                Spacer(Modifier.weight(0.45f))
            }
            RenderKeyGroup(r3L, rowHeight, config, palette, shiftState, keyPage, onKeyTap, listener)
        }, rightContent = {
            RenderKeyGroup(r3R, rowHeight, config, palette, shiftState, keyPage, onKeyTap, listener)
            if (applyAlphaStagger) {
                Spacer(Modifier.weight(0.55f))
            }
        })

        SplitRowContainer(gutterWidth = gutterWidth, leftContent = {
            RenderKeyGroup(r4L, rowHeight, config, palette, shiftState, keyPage, onKeyTap, listener)
        }, rightContent = {
            RenderKeyGroup(r4R, rowHeight, config, palette, shiftState, keyPage, onKeyTap, listener)
        })

        SplitRowContainer(gutterWidth = gutterWidth, leftContent = {
            RenderKeyGroup(row5Left, rowHeight, config, palette, shiftState, keyPage, onKeyTap, listener)
        }, rightContent = {
            RenderKeyGroup(row5Right, rowHeight, config, palette, shiftState, keyPage, onKeyTap, listener)
        })
    }
}

@Composable
private fun StandardStaggeredKeyMatrix(
    config: ImeConfig,
    palette: ImeThemePalette,
    shiftState: ShiftState,
    keyPage: KeyPage,
    onKeyTap: (KeySpec, Boolean) -> Unit,
    listener: KeyboardActionListener
) {
    val rowHeight = config.keyHeightDp.dp
    val r2 = when (keyPage) {
        KeyPage.ALPHA -> SamsungFoldKeyMaps.alphaRow2Left + SamsungFoldKeyMaps.alphaRow2Right
        KeyPage.SYMBOLS_PRIMARY -> SamsungFoldKeyMaps.sym1Row2Left + SamsungFoldKeyMaps.sym1Row2Right
        KeyPage.SYMBOLS_SECONDARY -> SamsungFoldKeyMaps.sym2Row2Left + SamsungFoldKeyMaps.sym2Row2Right
    }
    val r3 = when (keyPage) {
        KeyPage.ALPHA -> SamsungFoldKeyMaps.alphaRow3Left + SamsungFoldKeyMaps.alphaRow3Right
        KeyPage.SYMBOLS_PRIMARY -> SamsungFoldKeyMaps.sym1Row3Left + SamsungFoldKeyMaps.sym1Row3Right
        KeyPage.SYMBOLS_SECONDARY -> SamsungFoldKeyMaps.sym2Row3Left + SamsungFoldKeyMaps.sym2Row3Right
    }
    val r4 = when (keyPage) {
        KeyPage.ALPHA -> SamsungFoldKeyMaps.alphaRow4Left + SamsungFoldKeyMaps.alphaRow4Right
        KeyPage.SYMBOLS_PRIMARY -> SamsungFoldKeyMaps.sym1Row4Left + SamsungFoldKeyMaps.sym1Row4Right
        KeyPage.SYMBOLS_SECONDARY -> SamsungFoldKeyMaps.sym2Row4Left + SamsungFoldKeyMaps.sym2Row4Right
    }
    val pageSwitchLabel = if (keyPage == KeyPage.ALPHA) "!#1" else "ABC"
    val r5 = listOf(
        KeySpec(pageSwitchLabel, weight = 1.35f, role = KeyRole.PAGE_SWITCH),
        KeySpec(",", "/", weight = 1.0f, role = KeyRole.PUNCTUATION),
        KeySpec("OSIRIS • EN(US)", weight = 4.9f, role = KeyRole.SPACE),
        KeySpec(".", "?", weight = 1.0f, role = KeyRole.PUNCTUATION),
        KeySpec("↵", weight = 1.45f, role = KeyRole.ENTER)
    )

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 4.dp, vertical = 5.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        if (config.showNumberRow) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                RenderKeyGroup(
                    keys = SamsungFoldKeyMaps.numberLeft + SamsungFoldKeyMaps.numberRight,
                    rowHeight = (rowHeight * 0.86f),
                    config = config,
                    palette = palette,
                    shiftState = shiftState,
                    keyPage = keyPage,
                    onKeyTap = onKeyTap,
                    listener = listener
                )
            }
        }

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            RenderKeyGroup(r2, rowHeight, config, palette, shiftState, keyPage, onKeyTap, listener)
        }

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            if (keyPage == KeyPage.ALPHA) Spacer(Modifier.weight(0.5f))
            RenderKeyGroup(r3, rowHeight, config, palette, shiftState, keyPage, onKeyTap, listener)
            if (keyPage == KeyPage.ALPHA) Spacer(Modifier.weight(0.5f))
        }

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            RenderKeyGroup(r4, rowHeight, config, palette, shiftState, keyPage, onKeyTap, listener)
        }

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            RenderKeyGroup(r5, rowHeight, config, palette, shiftState, keyPage, onKeyTap, listener)
        }
    }
}

@Composable
private fun SplitRowContainer(
    gutterWidth: Dp,
    leftContent: @Composable RowScope.() -> Unit,
    rightContent: @Composable RowScope.() -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            modifier = Modifier.weight(1f),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
            content = leftContent
        )
        Spacer(modifier = Modifier.width(gutterWidth))
        Row(
            modifier = Modifier.weight(1f),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
            content = rightContent
        )
    }
}

@Composable
private fun RowScope.RenderKeyGroup(
    keys: List<KeySpec>,
    rowHeight: Dp,
    config: ImeConfig,
    palette: ImeThemePalette,
    shiftState: ShiftState,
    keyPage: KeyPage,
    onKeyTap: (KeySpec, Boolean) -> Unit,
    listener: KeyboardActionListener
) {
    keys.forEach { spec ->
        val modifier = Modifier
            .weight(spec.weight)
            .height(rowHeight)

        when (spec.role) {
            KeyRole.SPACE -> SpacebarTrackpadKey(
                spec = spec,
                modifier = modifier,
                config = config,
                palette = palette,
                extendSelection = shiftState != ShiftState.LOWER,
                onTapSpace = { onKeyTap(spec, false) },
                onMoveCursor = { delta, extend -> listener.onMoveCursor(delta, extend) },
                onHapticTick = { listener.onHapticTick() }
            )

            KeyRole.BACKSPACE -> BackspaceSwipeRepeatKey(
                modifier = modifier,
                config = config,
                palette = palette,
                onBackspaceChar = {
                    listener.onHapticTick()
                    listener.onBackspaceChar()
                },
                onSwipeDeleteWords = { words, finalized ->
                    listener.onSwipeDeleteWords(words, finalized)
                },
                onCancelSwipe = { listener.onCancelSwipeDelete() },
                onHapticTick = { listener.onHapticTick() }
            )

            else -> StandardTactileKey(
                spec = spec,
                modifier = modifier,
                config = config,
                palette = palette,
                shiftState = shiftState,
                keyPage = keyPage,
                onKeyTap = onKeyTap
            )
        }
    }
}

@Composable
private fun StandardTactileKey(
    spec: KeySpec,
    modifier: Modifier,
    config: ImeConfig,
    palette: ImeThemePalette,
    shiftState: ShiftState,
    keyPage: KeyPage,
    onKeyTap: (KeySpec, Boolean) -> Unit
) {
    val currentOnKeyTap by rememberUpdatedState(onKeyTap)
    var isPressed by remember { mutableStateOf(false) }

    val baseContainer = when (spec.role) {
        KeyRole.NUMBER -> palette.numberKeyContainer
        KeyRole.ENTER -> palette.actionKeyContainer
        KeyRole.SHIFT -> if (shiftState != ShiftState.LOWER) {
            palette.actionKeyContainer.copy(alpha = 0.78f)
        } else {
            palette.modifierKeyContainer
        }
        KeyRole.PAGE_SWITCH, KeyRole.PUNCTUATION -> palette.modifierKeyContainer
        else -> palette.alphaKeyContainer
    }
    val bgColor = if (isPressed) palette.actionKeyContainer.copy(alpha = 0.55f) else baseContainer
    val borderColor = if (config.showKeyBorders) palette.keyBorder else Color.Transparent
    val shape = RoundedCornerShape(7.dp)

    Box(
        modifier = modifier
            .clip(shape)
            .background(bgColor)
            .border(1.dp, borderColor, shape)
            .pointerInput(spec.primary, config.longPressDelayMs) {
                detectTapGestures(
                    onPress = {
                        isPressed = true
                        var longTriggered = false
                        val releasedBeforeTimeout = withTimeoutOrNull(
                            config.longPressDelayMs.toLong()
                        ) {
                            tryAwaitRelease()
                        }
                        if (releasedBeforeTimeout == null) {
                            longTriggered = true
                            currentOnKeyTap(spec, true)
                            tryAwaitRelease()
                        } else if (releasedBeforeTimeout && !longTriggered) {
                            currentOnKeyTap(spec, false)
                        }
                        isPressed = false
                    }
                )
            },
        contentAlignment = Alignment.Center
    ) {
        when (spec.role) {
            KeyRole.ENTER -> {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.KeyboardReturn,
                    contentDescription = "Enter",
                    tint = palette.actionKeyLabel,
                    modifier = Modifier.size(20.dp)
                )
            }

            KeyRole.SHIFT -> {
                val shiftLabel = when (shiftState) {
                    ShiftState.LOWER -> "⇧"
                    ShiftState.SHIFTED -> "⬆"
                    ShiftState.CAPS_LOCK -> "⇪"
                }
                Text(
                    text = shiftLabel,
                    color = palette.keyLabelPrimary,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold
                )
            }

            else -> {
                val displayPrimary = if (keyPage == KeyPage.ALPHA &&
                    spec.role == KeyRole.ALPHA &&
                    shiftState != ShiftState.LOWER
                ) {
                    spec.primary.uppercase()
                } else {
                    spec.primary
                }

                Text(
                    text = displayPrimary,
                    color = palette.keyLabelPrimary,
                    fontSize = if (displayPrimary.length > 1) 12.sp else 17.sp,
                    fontWeight = FontWeight.Medium
                )

                if (config.showSecondaryHints && spec.secondary != null) {
                    Text(
                        text = spec.secondary,
                        color = palette.keyLabelSecondary,
                        fontSize = 9.sp,
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(top = 2.dp, end = 4.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun SpacebarTrackpadKey(
    spec: KeySpec,
    modifier: Modifier,
    config: ImeConfig,
    palette: ImeThemePalette,
    extendSelection: Boolean,
    onTapSpace: () -> Unit,
    onMoveCursor: (Int, Boolean) -> Unit,
    onHapticTick: () -> Unit
) {
    val density = LocalDensity.current
    val stepPx = with(density) { 14.dp.toPx() }
    val currentOnMove by rememberUpdatedState(onMoveCursor)
    val currentOnTap by rememberUpdatedState(onTapSpace)
    val currentExtend by rememberUpdatedState(extendSelection)

    var isTracking by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(7.dp)
    val borderColor = if (config.showKeyBorders) palette.keyBorder else Color.Transparent

    Box(
        modifier = modifier
            .clip(shape)
            .background(
                if (isTracking) palette.actionKeyContainer.copy(alpha = 0.40f)
                else palette.alphaKeyContainer
            )
            .border(1.dp, borderColor, shape)
            .pointerInput(Unit) {
                detectTapGestures(onTap = { currentOnTap() })
            }
            .then(
                if (config.spacebarTrackpadEnabled) {
                    Modifier.pointerInput(stepPx) {
                        var accumPx = 0f
                        detectHorizontalDragGestures(
                            onDragStart = {
                                accumPx = 0f
                                isTracking = true
                            },
                            onDragEnd = {
                                accumPx = 0f
                                isTracking = false
                            },
                            onDragCancel = {
                                accumPx = 0f
                                isTracking = false
                            },
                            onHorizontalDrag = { change, dragAmount ->
                                change.consume()
                                accumPx += dragAmount
                                val steps = (accumPx / stepPx).toInt()
                                if (steps != 0) {
                                    accumPx -= steps * stepPx
                                    onHapticTick()
                                    currentOnMove(steps, currentExtend)
                                }
                            }
                        )
                    }
                } else {
                    Modifier
                }
            ),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = if (isTracking) "◄  Trackpad  ►" else spec.primary,
            color = palette.keyLabelSecondary,
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium
        )
    }
}

@Composable
private fun BackspaceSwipeRepeatKey(
    modifier: Modifier,
    config: ImeConfig,
    palette: ImeThemePalette,
    onBackspaceChar: () -> Unit,
    onSwipeDeleteWords: (wordCount: Int, finalized: Boolean) -> Unit,
    onCancelSwipe: () -> Unit,
    onHapticTick: () -> Unit
) {
    val density = LocalDensity.current
    val wordStepPx = with(density) { 26.dp.toPx() }

    val currentOnBackspace by rememberUpdatedState(onBackspaceChar)
    val currentOnSwipeWords by rememberUpdatedState(onSwipeDeleteWords)
    val currentOnCancel by rememberUpdatedState(onCancelSwipe)

    var isPressedForRepeat by remember { mutableStateOf(false) }
    var isSwipingLeft by remember { mutableStateOf(false) }
    var activeWordCount by remember { mutableIntStateOf(0) }

    LaunchedEffect(isPressedForRepeat, isSwipingLeft) {
        if (isPressedForRepeat && !isSwipingLeft) {
            delay(360L)
            while (isActive && isPressedForRepeat && !isSwipingLeft) {
                currentOnBackspace()
                delay(55L)
            }
        }
    }

    val shape = RoundedCornerShape(7.dp)
    val borderColor = if (config.showKeyBorders) palette.keyBorder else Color.Transparent

    Box(
        modifier = modifier
            .clip(shape)
            .background(
                if (isPressedForRepeat || isSwipingLeft) {
                    Color(0xFF7F1D1D)
                } else {
                    palette.modifierKeyContainer
                }
            )
            .border(1.dp, borderColor, shape)
            .pointerInput(Unit) {
                detectTapGestures(
                    onPress = {
                        isPressedForRepeat = true
                        currentOnBackspace()
                        tryAwaitRelease()
                        isPressedForRepeat = false
                    }
                )
            }
            .then(
                if (config.backspaceSwipeDeleteEnabled) {
                    Modifier.pointerInput(wordStepPx) {
                        var totalDx = 0f
                        detectHorizontalDragGestures(
                            onDragStart = {
                                totalDx = 0f
                                activeWordCount = 0
                            },
                            onDragEnd = {
                                if (isSwipingLeft && activeWordCount > 0) {
                                    currentOnSwipeWords(activeWordCount, true)
                                }
                                isSwipingLeft = false
                                isPressedForRepeat = false
                                activeWordCount = 0
                            },
                            onDragCancel = {
                                if (isSwipingLeft) currentOnCancel()
                                isSwipingLeft = false
                                isPressedForRepeat = false
                                activeWordCount = 0
                            },
                            onHorizontalDrag = { change, dragAmount ->
                                totalDx += dragAmount
                                if (totalDx < -wordStepPx * 0.65f) {
                                    change.consume()
                                    isSwipingLeft = true
                                    isPressedForRepeat = false
                                    val words = (abs(totalDx) / wordStepPx).toInt().coerceAtLeast(1)
                                    if (words != activeWordCount) {
                                        activeWordCount = words
                                        onHapticTick()
                                        currentOnSwipeWords(words, false)
                                    }
                                }
                            }
                        )
                    }
                } else {
                    Modifier
                }
            ),
        contentAlignment = Alignment.Center
    ) {
        if (isSwipingLeft && activeWordCount > 0) {
            Text(
                text = "-${activeWordCount}w",
                color = Color(0xFFFECACA),
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold
            )
        } else {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.Backspace,
                contentDescription = "Backspace",
                tint = palette.keyLabelPrimary,
                modifier = Modifier.size(19.dp)
            )
        }
    }
}

@Composable
private fun OneHandedDockSwapRail(
    palette: ImeThemePalette,
    pointRight: Boolean,
    heightDp: Dp,
    onSwap: () -> Unit
) {
    Box(
        modifier = Modifier
            .width(44.dp)
            .height(heightDp)
            .background(palette.ribbonBackground)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onSwap
            ),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = if (pointRight) {
                Icons.AutoMirrored.Filled.KeyboardArrowRight
            } else {
                Icons.AutoMirrored.Filled.KeyboardArrowLeft
            },
            contentDescription = "Swap One-Handed Side",
            tint = palette.keyLabelPrimary,
            modifier = Modifier.size(26.dp)
        )
    }
}
