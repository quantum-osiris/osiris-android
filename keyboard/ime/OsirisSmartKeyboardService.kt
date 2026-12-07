package org.osiris.android.keyboard.ime

import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.hardware.display.DisplayManager
import android.inputmethodservice.InputMethodService
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.view.Display
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import org.osiris.android.execution.NexusDispatchCoordinator
import org.osiris.android.governance.AstFirewallSys025
import org.osiris.android.governance.CapabilityGovernanceEngine
import org.osiris.android.governance.ClaimsFirewallSys024
import org.osiris.android.governance.ProvenanceClass
import org.osiris.android.keyboard.consumer.GlideGestureDecoder
import org.osiris.android.keyboard.consumer.KeyCenter
import org.osiris.android.keyboard.consumer.KeyboardLocaleSubtype
import org.osiris.android.keyboard.consumer.KeyboardThemeId
import org.osiris.android.keyboard.consumer.OfflineLexiconPredictor
import org.osiris.android.keyboard.consumer.SafeClipboardBuffer
import org.osiris.android.keyboard.consumer.TouchPoint
import org.osiris.android.keyboard.decks.AgentDeckAction
import org.osiris.android.keyboard.decks.DeckId
import org.osiris.android.keyboard.decks.DeckKeySpec
import org.osiris.android.keyboard.decks.LiteralIdentifierGuard
import org.osiris.android.keyboard.decks.ModifierKind
import org.osiris.android.keyboard.devdeck.DeveloperDeck
import org.osiris.android.keyboard.devdeck.IntentPreviewCardState
import org.osiris.android.keyboard.layout.FoldAdaptiveLayoutEngine
import org.osiris.android.keyboard.layout.FoldDisplayContext
import org.osiris.android.keyboard.layout.KeyboardGeometrySpec
import org.osiris.android.keyboard.layout.OneHandedDock
import org.osiris.android.keyboard.privacy.EditorFieldMetadata
import org.osiris.android.keyboard.privacy.PrivacyAssessment
import org.osiris.android.keyboard.privacy.PrivacyInputFilter
import org.osiris.android.keyboard.ui.NexusKeyboardSurface
import org.osiris.android.keyboard.voice.VoiceCompositionEngine
import org.osiris.android.sdk.DispatchLifecyclePhase
import org.osiris.android.sdk.DualNodeProbeSnapshot
import org.osiris.android.sdk.ExecutionAdapterType
import org.osiris.android.sdk.ImeRuntimeGateway
import java.security.SecureRandom
import java.util.concurrent.Executors

/**
 * Pure Kotlin + HostConnection-backed IME Composition Controller (AT-IME-01..07, AT-PERF-03, Reqs 1-5, 9, 10).
 *
 * Guarantees:
 * - Ordinary keyboard operation works 100% offline with zero network imports in `:keyboard`.
 * - Never persists raw keystrokes (`telemetryEvents` is permanently `emptyList()`).
 * - Never captures password/PIN/OTP/incognito fields or polls ClipboardManager in the background.
 * - Literal engineering tokens bypass autocorrect, normalization, smart-quotes, and auto-submit.
 */
class ImeCompositionSession(
    val developerDeck: DeveloperDeck = DeveloperDeck(),
    val voiceEngine: VoiceCompositionEngine = VoiceCompositionEngine(),
    val predictor: OfflineLexiconPredictor = OfflineLexiconPredictor(),
    val clipboardBuffer: SafeClipboardBuffer = SafeClipboardBuffer(),
    val governanceEngine: CapabilityGovernanceEngine = CapabilityGovernanceEngine(),
    private var hostConnection: ImeHostConnection? = null,
    var runtimeGateway: ImeRuntimeGateway? = null
) {
    private val textBuffer = StringBuilder()
    private var composingStart: Int = -1
    private var composingEnd: Int = -1
    private val sessionAckHmacKey = ByteArray(32).also { SecureRandom().nextBytes(it) }

    var cursorPosition: Int = 0
        private set

    var activeDeck: DeckId = DeckId.CONSUMER
        private set
    var activeLocale: KeyboardLocaleSubtype = KeyboardLocaleSubtype.EN_US
        private set
    var activeTheme: KeyboardThemeId = KeyboardThemeId.OSIRIS_OBSIDIAN
        private set
    var isShiftLatched: Boolean = false
        private set
    var isCapsLock: Boolean = false
        private set
    var stickyCtrlLatched: Boolean = false
        private set
    var stickyAltLatched: Boolean = false
        private set
    var preferredAdapterTarget: ExecutionAdapterType = ExecutionAdapterType.REMOTE_CLOUD_WORKER
        private set
    var lastNodeProbe: DualNodeProbeSnapshot = DualNodeProbeSnapshot()
        private set

    var activeFieldMetadata: EditorFieldMetadata = EditorFieldMetadata(
        hostPackageName = "org.osiris.android",
        inputTypeFlags = PrivacyInputFilter.TYPE_CLASS_TEXT,
        isPasswordOrPinVariation = false
    )
        private set

    var currentPrivacyAssessment: PrivacyAssessment = PrivacyInputFilter.evaluateField(activeFieldMetadata)
        private set

    // Immutable empty list: keystroke & input-event logging is permanently disabled.
    val telemetryEvents: List<String> = emptyList()

    val isOfflineTypingSupported: Boolean = true

    fun bindHostConnection(connection: ImeHostConnection?) {
        hostConnection = connection
    }

    fun selectDeck(deck: DeckId) {
        if (deck != activeDeck) {
            finishComposingSpan()
            activeDeck = deck
            stickyCtrlLatched = false
            stickyAltLatched = false
        }
    }

    fun selectLocale(locale: KeyboardLocaleSubtype) {
        finishComposingSpan()
        activeLocale = locale
    }

    fun selectTheme(theme: KeyboardThemeId) {
        activeTheme = theme
    }

    fun toggleShift(doubleTapCaps: Boolean = false) {
        if (doubleTapCaps) {
            isCapsLock = !isCapsLock
            isShiftLatched = isCapsLock
        } else if (isCapsLock) {
            isCapsLock = false
            isShiftLatched = false
        } else {
            isShiftLatched = !isShiftLatched
        }
    }

    fun toggleStickyModifier(kind: ModifierKind) {
        when (kind) {
            ModifierKind.CTRL -> stickyCtrlLatched = !stickyCtrlLatched
            ModifierKind.ALT -> stickyAltLatched = !stickyAltLatched
        }
    }

    fun toggleSubstrateTarget(): ExecutionAdapterType {
        preferredAdapterTarget = if (preferredAdapterTarget == ExecutionAdapterType.LOCAL_TERMUX) {
            ExecutionAdapterType.REMOTE_CLOUD_WORKER
        } else {
            ExecutionAdapterType.LOCAL_TERMUX
        }
        return preferredAdapterTarget
    }

    fun submitSelectedTextForProcessing(
        selectedText: String,
        explicitUserTap: Boolean
    ): String {
        PrivacyInputFilter.assertIntentConversionPermitted(activeFieldMetadata, explicitUserTap)
        val trimmed = selectedText.trim()
        require(trimmed.isNotEmpty()) { "Explicit non-empty text selection is required." }
        ClaimsFirewallSys024.requireClean(trimmed, ProvenanceClass.SIMULATED)
        AstFirewallSys025.requireSafeCodePayload(trimmed, enforceZeroStubs = false)
        return trimmed
    }

    /**
     * Stages an OSIRIS CLI slash command (`/status`, `/enhance`, `/ask`, `/diff`, `/ledger`, `/sync`)
     * into [DeveloperDeck] (`PREVIEW_STAGED`) — NEVER auto-executing until explicit Confirm tap!
     */
    fun stageCliSlashIntent(
        slashCommand: String,
        requiresSelectionOrDraft: Boolean
    ): IntentPreviewCardState? {
        if (currentPrivacyAssessment.isRedactedSensitiveField) return null
        val contextSnippet = hostConnection?.getExplicitSelection()?.takeIf { it.isNotBlank() }
            ?: getCurrentText().takeIf { it.isNotBlank() }
        val composedPrompt = if (requiresSelectionOrDraft) {
            val body = contextSnippet ?: return null
            "$slashCommand ${body.trim()}"
        } else if (!contextSnippet.isNullOrBlank() && slashCommand in setOf("/ask", "/enhance")) {
            "$slashCommand ${contextSnippet.trim()}"
        } else {
            slashCommand.trim()
        }
        val clean = submitSelectedTextForProcessing(composedPrompt, explicitUserTap = true)
        return developerDeck.openIntentPreview(
            draftText = clean,
            fieldMetadata = activeFieldMetadata,
            explicitUserTap = true,
            adapterTarget = preferredAdapterTarget
        )
    }

    /**
     * Confirms the active preview and, when [runtimeGateway] is bound, executes the governed
     * dispatch through full cryptographic [VerifiedRuntimeAck] verification.
     */
    fun confirmAndExecuteStagedIntent(): IntentPreviewCardState? {
        val cur = developerDeck.getActivePreview() ?: return null
        val confirmed = if (cur.lifecyclePhase == DispatchLifecyclePhase.PREVIEW_STAGED) {
            developerDeck.confirmIntentPreview()
        } else {
            cur
        }
        val gw = runtimeGateway ?: return confirmed
        val outcome = gw.dispatchConfirmedIntent(
            intent = confirmed.previewIntent,
            intentDigestSha256 = confirmed.intentDigestSha256,
            hmacKey = sessionAckHmacKey
        )
        return developerDeck.applyDispatchOutcome(outcome, sessionAckHmacKey)
    }

    fun probeDualNodes(): DualNodeProbeSnapshot {
        val snap = runtimeGateway?.probeDualNodeStatus() ?: DualNodeProbeSnapshot(checkedAtEpochMs = System.currentTimeMillis())
        lastNodeProbe = snap
        return snap
    }

    fun cancelStagedOrRunningIntent(): IntentPreviewCardState? {
        val cur = developerDeck.getActivePreview() ?: return null
        runtimeGateway?.cancelInFlight(cur.previewIntent.taskId)
        return developerDeck.dismissPreview()
    }

    fun insertExplicitlySelectedResult(
        resultText: String,
        explicitUserTap: Boolean
    ): Long {
        PrivacyInputFilter.assertIntentConversionPermitted(activeFieldMetadata, explicitUserTap)
        val safeNoNewline = LiteralIdentifierGuard.sanitizeNoAutoNewline(resultText)
        return commitLiteralToken(safeNoNewline)
    }

    fun onStartInputField(metadata: EditorFieldMetadata): PrivacyAssessment {
        activeFieldMetadata = metadata
        currentPrivacyAssessment = PrivacyInputFilter.evaluateField(metadata)
        if (currentPrivacyAssessment.isRedactedSensitiveField) {
            clearBuffer()
            developerDeck.dismissPreview()
        }
        return currentPrivacyAssessment
    }

    fun onSelectionUpdated(newSelStart: Int, newSelEnd: Int, candidatesStart: Int, candidatesEnd: Int) {
        if (!currentPrivacyAssessment.isRedactedSensitiveField) {
            cursorPosition = newSelEnd.coerceIn(0, textBuffer.length)
            composingStart = candidatesStart
            composingEnd = candidatesEnd
        }
    }

    fun commitLiteralToken(rawToken: String, newCursorPosition: Int = 1): Long {
        val startNs = System.nanoTime()
        finishComposingSpan()
        hostConnection?.commitLiteral(rawToken, newCursorPosition)
        if (!currentPrivacyAssessment.isRedactedSensitiveField) {
            val safePos = cursorPosition.coerceIn(0, textBuffer.length)
            textBuffer.insert(safePos, rawToken)
            cursorPosition = if (newCursorPosition > 0) {
                (safePos + rawToken.length).coerceIn(0, textBuffer.length)
            } else {
                safePos
            }
        }
        if (!isCapsLock) isShiftLatched = false
        return System.nanoTime() - startNs
    }

    fun commitText(text: String, newCursorPosition: Int = 1): Long {
        val startNs = System.nanoTime()
        hostConnection?.commitLiteral(text, newCursorPosition)
        if (!currentPrivacyAssessment.isRedactedSensitiveField) {
            if (composingStart >= 0 && composingEnd >= composingStart && composingEnd <= textBuffer.length) {
                textBuffer.replace(composingStart, composingEnd, text)
                cursorPosition = composingStart + text.length
                composingStart = -1
                composingEnd = -1
            } else {
                val safePos = cursorPosition.coerceIn(0, textBuffer.length)
                textBuffer.insert(safePos, text)
                cursorPosition = (safePos + text.length).coerceIn(0, textBuffer.length)
            }
            if (newCursorPosition <= 0) {
                cursorPosition = (cursorPosition - text.length).coerceAtLeast(0)
            }
        }
        if (!isCapsLock) isShiftLatched = false
        return System.nanoTime() - startNs
    }

    fun setComposingText(text: String): Long {
        val startNs = System.nanoTime()
        if (currentPrivacyAssessment.isRedactedSensitiveField || activeDeck.bypassAutocorrect) {
            return commitLiteralToken(text, 1)
        }
        hostConnection?.setComposing(text, 1)
        if (composingStart < 0) {
            composingStart = cursorPosition.coerceIn(0, textBuffer.length)
            composingEnd = composingStart
        }
        val safeEnd = composingEnd.coerceAtMost(textBuffer.length)
        textBuffer.replace(composingStart.coerceAtMost(safeEnd), safeEnd, text)
        composingEnd = composingStart + text.length
        cursorPosition = composingEnd
        return System.nanoTime() - startNs
    }

    fun finishComposingSpan() {
        hostConnection?.finishComposing()
        composingStart = -1
        composingEnd = -1
    }

    fun handleConsumerCharacterKey(rawChar: String): Long {
        if ((stickyCtrlLatched || stickyAltLatched) && rawChar.length == 1) {
            val upper = rawChar[0].uppercaseChar()
            if (upper in 'A'..'Z') {
                val keyCode = KeyEvent.KEYCODE_A + (upper - 'A')
                var meta = 0
                if (stickyCtrlLatched) meta = meta or KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON
                if (stickyAltLatched) meta = meta or KeyEvent.META_ALT_ON or KeyEvent.META_ALT_LEFT_ON
                hostConnection?.sendHardwareKey(keyCode, meta)
                stickyCtrlLatched = false
                stickyAltLatched = false
                return 0L
            }
        }
        val cased = if (isShiftLatched || isCapsLock) rawChar.uppercase() else rawChar
        if (currentPrivacyAssessment.isRedactedSensitiveField || activeDeck.bypassAutocorrect) {
            return commitLiteralToken(cased, 1)
        }
        if (cased.length == 1 && cased[0].isLetter()) {
            val currentComp = activeComposingWord()
            return setComposingText(currentComp + cased)
        }
        finishComposingSpan()
        return commitLiteralToken(cased, 1)
    }

    fun handleDeckKey(spec: DeckKeySpec): IntentPreviewCardState? {
        return when (spec) {
            is DeckKeySpec.LiteralToken -> {
                commitLiteralToken(spec.rawText, 1)
                null
            }
            is DeckKeySpec.SymmetricPair -> {
                finishComposingSpan()
                val ok = hostConnection?.insertSymmetricPair(spec.open, spec.close) ?: false
                if (!ok && !currentPrivacyAssessment.isRedactedSensitiveField) {
                    val safePos = cursorPosition.coerceIn(0, textBuffer.length)
                    textBuffer.insert(safePos, spec.open + spec.close)
                    cursorPosition = safePos + spec.open.length
                } else if (!currentPrivacyAssessment.isRedactedSensitiveField) {
                    textBuffer.clear()
                    if (hostConnection is InMemoryHostConnection) {
                        textBuffer.append((hostConnection as InMemoryHostConnection).text())
                        cursorPosition = (hostConnection as InMemoryHostConnection).selectionEnd
                    }
                }
                null
            }
            is DeckKeySpec.HardwareKeyChord -> {
                finishComposingSpan()
                var meta = spec.metaState()
                if (stickyCtrlLatched) meta = meta or KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON
                if (stickyAltLatched) meta = meta or KeyEvent.META_ALT_ON or KeyEvent.META_ALT_LEFT_ON
                hostConnection?.sendHardwareKey(spec.keyCode, meta)
                stickyCtrlLatched = false
                stickyAltLatched = false
                null
            }
            is DeckKeySpec.StickyModifier -> {
                toggleStickyModifier(spec.modifier)
                null
            }
            is DeckKeySpec.StageCliSlashCommand -> {
                stageCliSlashIntent(spec.slashCommand, spec.requiresSelectionOrDraft)
            }
            is DeckKeySpec.GovernedControlAction -> {
                when (spec.actionId) {
                    AgentDeckAction.STAGE_SELECTION_AS_INTENT -> {
                        val selected = hostConnection?.getExplicitSelection()?.takeIf { it.isNotBlank() }
                            ?: getCurrentText().takeIf { it.isNotBlank() }
                            ?: return null
                        val clean = submitSelectedTextForProcessing(selected, explicitUserTap = true)
                        developerDeck.openIntentPreview(
                            draftText = clean,
                            fieldMetadata = activeFieldMetadata,
                            explicitUserTap = true,
                            adapterTarget = preferredAdapterTarget
                        )
                    }
                    AgentDeckAction.CONFIRM_STAGED_INTENT -> confirmAndExecuteStagedIntent()
                    AgentDeckAction.DISMISS_STAGED_INTENT -> developerDeck.dismissPreview()
                    AgentDeckAction.TOGGLE_SUBSTRATE_TARGET -> {
                        toggleSubstrateTarget()
                        developerDeck.getActivePreview()
                    }
                    AgentDeckAction.PROBE_SANDBOX_AND_MODELS -> {
                        probeDualNodes()
                        developerDeck.getActivePreview()
                    }
                    AgentDeckAction.INSERT_VERIFIED_RESULT -> {
                        val out = developerDeck.getActivePreview()?.lastOutputText
                        if (!out.isNullOrBlank()) {
                            insertExplicitlySelectedResult(out, explicitUserTap = true)
                            developerDeck.dismissPreview()
                        } else {
                            developerDeck.getActivePreview()
                        }
                    }
                    AgentDeckAction.EMERGENCY_REVOKE_ALL_GRANTS -> {
                        cancelStagedOrRunningIntent()
                    }
                }
            }
        }
    }

    fun currentPredictions(limit: Int = 3): List<String> {
        if (currentPrivacyAssessment.isRedactedSensitiveField ||
            !currentPrivacyAssessment.predictionsEnabled ||
            activeDeck.bypassAutocorrect
        ) {
            return emptyList()
        }
        val comp = activeComposingWord()
        return predictor.suggest(
            currentPrefix = comp,
            previousWord = previousWordBeforeCursor(),
            predictionsAllowed = true,
            limit = limit
        )
    }

    fun acceptPrediction(word: String) {
        if (currentPrivacyAssessment.isRedactedSensitiveField) return
        commitText("$word ", 1)
    }

    fun handleGlideTrail(trail: List<TouchPoint>, keyCenters: List<KeyCenter>): String? {
        if (currentPrivacyAssessment.isRedactedSensitiveField || activeDeck.bypassAutocorrect) {
            return null
        }
        val decoded = GlideGestureDecoder.decodeGesture(
            trail = trail,
            keyCenters = keyCenters,
            gestureAllowed = currentPrivacyAssessment.predictionsEnabled
        ).firstOrNull() ?: return null
        finishComposingSpan()
        commitText("$decoded ", 1)
        return decoded
    }

    fun deleteSurroundingText(beforeLength: Int, afterLength: Int) {
        hostConnection?.deleteSurrounding(beforeLength, afterLength)
        if (!currentPrivacyAssessment.isRedactedSensitiveField) {
            val startDelete = (cursorPosition - beforeLength).coerceAtLeast(0)
            val endDelete = (cursorPosition + afterLength).coerceAtMost(textBuffer.length)
            if (endDelete > startDelete) {
                textBuffer.delete(startDelete, endDelete)
                cursorPosition = startDelete
            }
        }
        composingStart = -1
        composingEnd = -1
    }

    fun moveCursor(delta: Int): Int {
        hostConnection?.moveCursorBy(delta)
        cursorPosition = (cursorPosition + delta).coerceIn(0, textBuffer.length)
        return cursorPosition
    }

    fun performExplicitEnterAction(imeOptions: Int) {
        finishComposingSpan()
        val action = imeOptions and EditorInfo.IME_MASK_ACTION
        val noEnterAction = (imeOptions and EditorInfo.IME_FLAG_NO_ENTER_ACTION) != 0
        if (!noEnterAction && action in listOf(
                EditorInfo.IME_ACTION_GO,
                EditorInfo.IME_ACTION_SEARCH,
                EditorInfo.IME_ACTION_SEND,
                EditorInfo.IME_ACTION_NEXT,
                EditorInfo.IME_ACTION_DONE
            )
        ) {
            hostConnection?.performEditorAction(action)
        } else {
            commitLiteralToken("\n", 1)
        }
    }

    fun getCurrentText(): String = textBuffer.toString()

    fun clearBuffer() {
        textBuffer.clear()
        composingStart = -1
        composingEnd = -1
        cursorPosition = 0
    }

    private fun activeComposingWord(): String {
        if (composingStart >= 0 && composingEnd > composingStart && composingEnd <= textBuffer.length) {
            return textBuffer.substring(composingStart, composingEnd)
        }
        return ""
    }

    private fun previousWordBeforeCursor(): String? {
        val end = if (composingStart >= 0) composingStart else cursorPosition.coerceAtMost(textBuffer.length)
        if (end <= 0) return null
        val prefix = textBuffer.substring(0, end).trimEnd()
        val lastSpace = prefix.lastIndexOfAny(charArrayOf(' ', '\n', '\t'))
        return if (lastSpace >= 0) prefix.substring(lastSpace + 1) else prefix.ifEmpty { null }
    }
}

/**
 * Production Android InputMethodService for OSIRIS NEXUS IME (Requirements 1-5, 9, 10).
 *
 * Key upgrades over prototype:
 * - Persistent [NexusKeyboardSurface] with in-place dynamic refresh (zero view-tree rebuild on typing).
 * - Zero passive ClipboardManager listeners (eliminates Android 12–17 background toast spam).
 * - Non-blocking background dispatch to [NexusDispatchCoordinator] (`@beta` RTX 5070 Ti & `@alpha` Edge).
 */
class OsirisSmartKeyboardService : InputMethodService() {

    val session = ImeCompositionSession()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val dispatchExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "osiris-nexus-ime-dispatch").apply { isDaemon = true }
    }

    private var surface: NexusKeyboardSurface? = null
    private var speechRecognizer: SpeechRecognizer? = null
    private var currentGeometry: KeyboardGeometrySpec? = null
    private var userOneHanded: OneHandedDock = OneHandedDock.NONE
    private var userFloating: Boolean = false

    override fun onCreate() {
        super.onCreate()
        session.bindHostConnection(AndroidInputConnectionAdapter { currentInputConnection })
        session.runtimeGateway = NexusDispatchCoordinator(governanceEngine = session.governanceEngine)
        triggerDualNodeProbeAsync()
    }

    override fun onCreateInputView(): View {
        val geom = FoldAdaptiveLayoutEngine.computeGeometry(buildFoldDisplayContext(resources.configuration))
        currentGeometry = geom
        val view = NexusKeyboardSurface(
            context = this,
            session = session,
            onRequestStructureRebuild = { rebindSurfaceStructure() },
            onCycleOneHanded = { cycleOneHandedPosture() },
            onToggleVoiceMic = {
                if (session.voiceEngine.isMicrophoneActive) stopVoiceDictation() else startExplicitVoiceDictation()
            },
            onConfirmDispatchAsync = { triggerConfirmedDispatchAsync() },
            onProbeDualNodesAsync = { triggerDualNodeProbeAsync() },
            onCancelDispatchAsync = {
                session.cancelStagedOrRunningIntent()
                surface?.refreshDynamicStateInPlace()
            },
            getEditorImeOptions = { currentInputEditorInfo?.imeOptions ?: 0 },
            getOneHandedDock = { userOneHanded }
        )
        view.bindOrUpdate(geom)
        surface = view
        return view
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        val geom = FoldAdaptiveLayoutEngine.computeGeometry(buildFoldDisplayContext(newConfig))
        currentGeometry = geom
        surface?.bindOrUpdate(geom)
    }

    override fun onStartInput(attribute: EditorInfo?, restarting: Boolean) {
        super.onStartInput(attribute, restarting)
        session.bindHostConnection(AndroidInputConnectionAdapter { currentInputConnection })
        val pkg = attribute?.packageName ?: "unknown"
        val inputType = attribute?.inputType ?: PrivacyInputFilter.TYPE_CLASS_TEXT
        val imeOptions = attribute?.imeOptions ?: 0
        val noPersonalizedLearning =
            (imeOptions and PrivacyInputFilter.IME_FLAG_NO_PERSONALIZED_LEARNING) != 0
        session.onStartInputField(
            EditorFieldMetadata(
                hostPackageName = pkg,
                inputTypeFlags = inputType,
                isPasswordOrPinVariation = PrivacyInputFilter.isSensitiveInputType(inputType),
                isNoPersonalizedLearning = noPersonalizedLearning,
                imeOptionsFlags = imeOptions
            )
        )
        surface?.refreshDynamicStateInPlace()
    }

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        triggerDualNodeProbeAsync()
        surface?.refreshDynamicStateInPlace()
    }

    override fun onUpdateSelection(
        oldSelStart: Int,
        oldSelEnd: Int,
        newSelStart: Int,
        newSelEnd: Int,
        candidatesStart: Int,
        candidatesEnd: Int
    ) {
        super.onUpdateSelection(oldSelStart, oldSelEnd, newSelStart, newSelEnd, candidatesStart, candidatesEnd)
        session.onSelectionUpdated(newSelStart, newSelEnd, candidatesStart, candidatesEnd)
    }

    override fun onFinishInput() {
        session.finishComposingSpan()
        if (session.currentPrivacyAssessment.isRedactedSensitiveField) {
            session.clearBuffer()
            session.clipboardBuffer.clearAll()
        }
        stopVoiceDictation()
        super.onFinishInput()
    }

    override fun onDestroy() {
        stopVoiceDictation()
        dispatchExecutor.shutdownNow()
        super.onDestroy()
    }

    private fun rebindSurfaceStructure() {
        val geom = currentGeometry ?: FoldAdaptiveLayoutEngine.computeGeometry(buildFoldDisplayContext(resources.configuration))
        surface?.bindOrUpdate(geom)
    }

    private fun cycleOneHandedPosture() {
        userOneHanded = when (userOneHanded) {
            OneHandedDock.NONE -> OneHandedDock.RIGHT
            OneHandedDock.RIGHT -> OneHandedDock.LEFT
            OneHandedDock.LEFT -> OneHandedDock.NONE
        }
        val geom = FoldAdaptiveLayoutEngine.computeGeometry(buildFoldDisplayContext(resources.configuration))
        currentGeometry = geom
        surface?.bindOrUpdate(geom)
    }

    private fun triggerDualNodeProbeAsync() {
        dispatchExecutor.execute {
            runCatching { session.probeDualNodes() }
            mainHandler.post { surface?.refreshDynamicStateInPlace() }
        }
    }

    private fun triggerConfirmedDispatchAsync() {
        val preview = session.developerDeck.getActivePreview() ?: return
        if (preview.lifecyclePhase == DispatchLifecyclePhase.PREVIEW_STAGED) {
            session.developerDeck.confirmIntentPreview()
            surface?.refreshDynamicStateInPlace()
        }
        dispatchExecutor.execute {
            runCatching { session.confirmAndExecuteStagedIntent() }
            mainHandler.post { surface?.refreshDynamicStateInPlace() }
        }
    }

    private fun buildFoldDisplayContext(config: Configuration): FoldDisplayContext {
        val dm = resources.displayMetrics
        val widthDp = config.screenWidthDp.takeIf { it > 0 } ?: (dm.widthPixels / dm.density).toInt()
        val heightDp = config.screenHeightDp.takeIf { it > 0 } ?: (dm.heightPixels / dm.density).toInt()
        val displayMgr = getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
        val activeDisplayId = if (android.os.Build.VERSION.SDK_INT >= 30) {
            runCatching { display?.displayId ?: Display.DEFAULT_DISPLAY }.getOrDefault(Display.DEFAULT_DISPLAY)
        } else {
            Display.DEFAULT_DISPLAY
        }
        val isExternal = activeDisplayId != Display.DEFAULT_DISPLAY &&
            (displayMgr?.getDisplay(activeDisplayId) != null)
        // Detect Fold 8 tabletop/flex landscape crease heuristic (wide inner width >= 600dp with shortened height)
        val isTabletopAspect = widthDp >= 600 && heightDp in 260..510
        return FoldDisplayContext(
            widthDp = widthDp,
            heightDp = heightDp,
            densityDpi = dm.densityDpi,
            isHalfOpenedHingeHorizontal = isTabletopAspect,
            isLandscape = config.orientation == Configuration.ORIENTATION_LANDSCAPE,
            isExternalDisplay = isExternal,
            userFloatingOverride = userFloating,
            oneHandedDock = userOneHanded
        ).also {
            session.developerDeck.updatePosture(
                isInnerDisplayUnfolded = widthDp >= 600,
                screenWidthDp = widthDp,
                isHalfOpenedTabletop = isTabletopAspect,
                isLandscape = config.orientation == Configuration.ORIENTATION_LANDSCAPE,
                isFloating = userFloating,
                oneHandedSide = when (userOneHanded) {
                    OneHandedDock.LEFT -> "LEFT"
                    OneHandedDock.RIGHT -> "RIGHT"
                    OneHandedDock.NONE -> null
                },
                isExternalDisplay = isExternal
            )
        }
    }

    private fun startExplicitVoiceDictation() {
        if (session.currentPrivacyAssessment.isRedactedSensitiveField) return
        if (!SpeechRecognizer.isRecognitionAvailable(this)) return
        session.voiceEngine.startExplicitVoiceSession()
        val recognizer = SpeechRecognizer.createSpeechRecognizer(this)
        speechRecognizer = recognizer
        recognizer.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) = Unit
            override fun onBeginningOfSpeech() = Unit
            override fun onRmsChanged(rmsdB: Float) = Unit
            override fun onBufferReceived(buffer: ByteArray?) = Unit
            override fun onEndOfSpeech() {
                session.voiceEngine.stopVoiceSession()
                mainHandler.post { surface?.refreshDynamicStateInPlace() }
            }
            override fun onError(error: Int) {
                session.voiceEngine.stopVoiceSession()
                mainHandler.post { surface?.refreshDynamicStateInPlace() }
            }
            override fun onResults(results: Bundle?) {
                val spoken = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                if (!spoken.isNullOrBlank()) {
                    val tempBuf = StringBuilder()
                    val res = session.voiceEngine.processDictationSegment(spoken, tempBuf)
                    if (res.explicitActivationConfirmed && res.transcriptText.isNotEmpty()) {
                        session.commitLiteralToken(LiteralIdentifierGuard.sanitizeNoAutoNewline(res.transcriptText), 1)
                    }
                }
                session.voiceEngine.stopVoiceSession()
                mainHandler.post { surface?.refreshDynamicStateInPlace() }
            }
            override fun onPartialResults(partialResults: Bundle?) = Unit
            override fun onEvent(eventType: Int, params: Bundle?) = Unit
        })
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
        }
        recognizer.startListening(intent)
    }

    private fun stopVoiceDictation() {
        session.voiceEngine.stopVoiceSession()
        runCatching {
            speechRecognizer?.stopListening()
            speechRecognizer?.destroy()
        }
        speechRecognizer = null
    }
}
