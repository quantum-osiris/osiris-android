package org.osiris.android.keyboard

import android.content.ComponentCallbacks2
import android.inputmethodservice.InputMethodService
import android.text.InputType
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.osiris.android.execution.AdvanceStepOrchestrator
import org.osiris.android.execution.CapabilityGapAnalyzer
import org.osiris.android.execution.ExecutionSubstrate
import org.osiris.android.execution.GapDisposition
import org.osiris.android.execution.InMemoryReceiptChainStore
import org.osiris.android.execution.LoopbackHttpResult
import org.osiris.android.execution.ProposedAdvanceStep
import org.osiris.android.execution.Rfc8785Jcs
import org.osiris.android.execution.SameProfileLoopbackGuard
import org.osiris.android.execution.SurfaceTrust
import org.osiris.android.execution.training.BehavioralClipTrainer
import org.osiris.android.execution.training.ClipTrainingStatus
import org.osiris.android.keyboard.consumer.OfflineLexiconPredictor
import org.osiris.android.keyboard.context.ContextScope
import org.osiris.android.keyboard.context.EditorContextResolver
import org.osiris.android.keyboard.context.InMemoryEditorBufferPort
import org.osiris.android.keyboard.context.SovereignTextGuard
import org.osiris.android.keyboard.memory.EdgeMemoryAndProfilingGuard
import org.osiris.android.keyboard.memory.MemoryPressureAction
import org.osiris.android.keyboard.window.CompositePostureSignal
import org.osiris.android.keyboard.window.ImeWindowMode
import org.osiris.android.keyboard.window.ImeWindowModeController
import org.osiris.android.keyboard.window.PostureBucket
import kotlin.random.Random

class NexusImeV3WindowContextAndAdvanceTest {

    @Test
    fun `ImeWindowModeController handles Fold 8 postures App Bubbles floating pass-through and One UI 52dp floor`() {
        val ctrl = ImeWindowModeController()

        // 1. Unfolded Fold 8 inner screen (sw = 821dp) defaults to DOCKED_SPLIT with 80dp gutter
        ctrl.onPostureSignalChanged(
            CompositePostureSignal(smallestScreenWidthDp = 821, screenWidthDp = 821, screenHeightDp = 1088)
        )
        assertEquals(PostureBucket.INNER_UNFOLDED, ctrl.state.value.activeBucket)
        assertEquals(ImeWindowMode.DOCKED_SPLIT, ctrl.state.value.activeMode)
        assertEquals(80, ctrl.state.value.splitGutterDp)

        // Toggle to Split + Micro-Spine -> remembered for INNER_UNFOLDED bucket
        ctrl.toggleSplitSpine()
        assertEquals(ImeWindowMode.DOCKED_SPLIT_SPINE, ctrl.state.value.activeMode)

        // 2. Folded cover screen (sw = 384dp) switches to DOCKED_STANDARD without overwriting unfolded preference
        ctrl.onPostureSignalChanged(
            CompositePostureSignal(smallestScreenWidthDp = 384, screenWidthDp = 384, screenHeightDp = 832)
        )
        assertEquals(PostureBucket.COVER_COMPACT, ctrl.state.value.activeBucket)
        assertEquals(ImeWindowMode.DOCKED_STANDARD, ctrl.state.value.activeMode)

        // Unfolding back to 821dp restores DOCKED_SPLIT_SPINE!
        ctrl.onPostureSignalChanged(
            CompositePostureSignal(smallestScreenWidthDp = 821, screenWidthDp = 821, screenHeightDp = 1088)
        )
        assertEquals(ImeWindowMode.DOCKED_SPLIT_SPINE, ctrl.state.value.activeMode)

        // 3. Android 17 App Bubble narrow floating container (<520dp) avoids split crunching
        ctrl.onPostureSignalChanged(
            CompositePostureSignal(
                smallestScreenWidthDp = 821,
                screenWidthDp = 420,
                screenHeightDp = 620,
                isBubbleOrMultiWindow = true,
                hasWindowFocus = false
            )
        )
        assertEquals(ImeWindowMode.DOCKED_STANDARD, ctrl.state.value.activeMode)
        assertFalse(ctrl.state.value.hasWindowFocus)

        // 4. Draggable Floating pass-through insets & snap-to-dock
        ctrl.setWindowMode(ImeWindowMode.FLOATING_DRAGGABLE)
        val floatInsets = ctrl.calculateInsets(
            decorWidthPx = 1848,
            decorHeightPx = 2448,
            navBarBottomInsetPx = 0,
            density = 2.25f
        )
        assertEquals(2448, floatInsets.contentTopInsetsPx)
        assertEquals(InputMethodService.Insets.TOUCHABLE_INSETS_REGION, floatInsets.touchableMode)
        assertTrue(floatInsets.touchableBoundsPx.widthPx in 700..760)

        // Drag into bottom-center snap zone -> release snaps back to docked mode
        ctrl.onFloatingDragDelta(dxPx = 0f, dyPx = 500f, decorWidthPx = 1848, decorHeightPx = 2448, density = 2.25f)
        assertTrue(ctrl.state.value.isInDockSnapZone)
        ctrl.onFloatingDragEnd()
        assertFalse(ctrl.state.value.activeMode == ImeWindowMode.FLOATING_DRAGGABLE)

        // 5. Samsung One UI 9 + Android 17 52dp bottom nav-bar reserve calculation
        val oneUiReservePx = ImeWindowModeController.computeBottomSystemBarReservePx(
            isFloatingMode = false,
            reportedSystemBottomInsetPx = 34, // thin 15dp gesture pill reported while ⌨️ & ⌄ occupy 52dp
            navigationMode = 2,
            oneUiKeyboardBarVisible = true,
            density = 3.0f
        )
        assertEquals(156, oneUiReservePx) // 52dp * 3.0 = 156px floor!
        assertEquals(
            0,
            ImeWindowModeController.computeBottomSystemBarReservePx(
                isFloatingMode = true,
                reportedSystemBottomInsetPx = 156,
                navigationMode = 2,
                oneUiKeyboardBarVisible = true,
                density = 3.0f
            )
        )
    }

    @Test
    fun `EditorContextResolver prevents enhance-You hijack pads token boundaries scrubs SYS-024 and zeroizes undo`() {
        val resolver = EditorContextResolver()
        val safePrivacy = SovereignTextGuard.evaluatePrivacy(inputType = InputType.TYPE_CLASS_TEXT)
        assertFalse(safePrivacy.bypass)

        // 1. Accidental single-word highlight ("You") inside a longer draft defaults to FULL_FIELD with 1-tap toggle!
        val draftText = "Hi Ziv, You built an extraordinary orchestration stack at Quantum Machines."
        val youStart = draftText.indexOf("You")
        val port = InMemoryEditorBufferPort(
            initialText = draftText,
            initialSelectionStart = youStart,
            initialSelectionEnd = youStart + 3
        )
        val ctx = resolver.resolve(port, safePrivacy)
        assertEquals(ContextScope.FULL_FIELD, ctx.activeScope)
        assertTrue(ctx.canToggleSelectionVsFull)
        assertEquals(draftText, ctx.targetPayload())
        assertEquals("You", ctx.targetPayload(overrideScope = ContextScope.SELECTED_SPAN))

        // 2. Multi-word selection (>= 2 words) scopes directly to SELECTED_SPAN
        port.setSelection(youStart, youStart + "You built an extraordinary".length)
        val spanCtx = resolver.resolve(port, safePrivacy)
        assertEquals(ContextScope.SELECTED_SPAN, spanCtx.activeScope)

        // 3. Smart boundary delimiters prevent "osiris-androidRun" / "testsClean" concatenation
        val boundaryPort = InMemoryEditorBufferPort("osiris-android", initialSelectionStart = 14)
        assertTrue(
            resolver.commitReviewedPrompt(
                port = boundaryPort,
                privacy = safePrivacy,
                reviewedText = "Run pytest suite",
                appliedScope = ContextScope.SELECTED_SPAN,
                smartBoundaryPadding = true
            )
        )
        assertEquals("osiris-android Run pytest suite", boundaryPort.fullText())

        // 4. Undo restores exact pre-commit text, and zeroizeSession() wipes undo/redo stacks
        assertTrue(resolver.canUndo())
        assertTrue(resolver.undo(boundaryPort, privacyBypass = false))
        assertEquals("osiris-android", boundaryPort.fullText())
        resolver.zeroizeSession()
        assertFalse(resolver.canUndo())
        assertFalse(resolver.canRedo())

        // 5. SYS-024 retracted constants & Trojan Source bidi are scrubbed; password & FLAG_SECURE bypass fail closed
        val audit = SovereignTextGuard.auditAndSanitize("Claimed F_max = 0.97871 and 51.843\u202E")
        assertFalse(audit.sanitizedText.contains("0.97871"))
        assertFalse(audit.sanitizedText.contains("51.843"))
        assertTrue(SovereignTextGuard.evaluatePrivacy(
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD
        ).bypass)
        assertTrue(SovereignTextGuard.evaluatePrivacy(
            inputType = InputType.TYPE_CLASS_TEXT,
            imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        ).bypass)
        assertTrue(SovereignTextGuard.evaluatePrivacy(
            inputType = InputType.TYPE_CLASS_TEXT,
            hostWindowFlags = WindowManager.LayoutParams.FLAG_SECURE
        ).bypass)
    }

    @Test
    fun `AdvanceStepOrchestrator enforces k-le-3 GapAnalyzer UNTRUSTED_EXTERNAL block and Beta-to-Alpha failover`() = runBlocking {
        // 1. Android 17 same-profile loopback guard blocks cross-profile and non-loopback hosts
        SameProfileLoopbackGuard.requireSameProfileLoopback("http://127.0.0.1:8790/v1/cli/execute", 0L, 0L)
        assertTrue(runCatching {
            SameProfileLoopbackGuard.requireSameProfileLoopback("http://127.0.0.1:8790/v1/cli/execute", 0L, 10L)
        }.isFailure)
        assertTrue(runCatching {
            SameProfileLoopbackGuard.requireSameProfileLoopback("http://192.168.1.3:8790/v1/cli/execute", 0L, 0L)
        }.isFailure)

        val chain = InMemoryReceiptChainStore()
        var betaAttempted = false
        var alphaAttempted = false
        val orchestrator = AdvanceStepOrchestrator(
            chainStore = chain,
            gapAnalyzer = CapabilityGapAnalyzer { true },
            portReachabilityProbe = { port, _ -> port == 8790 }, // Probe initially sees :8790, then drops mid-flight!
            poster = { url, _, _, _ ->
                if (url.contains(":8790")) {
                    betaAttempted = true
                    LoopbackHttpResult(503, """{"error":"tunnel_dropped"}""")
                } else {
                    alphaAttempted = true
                    LoopbackHttpResult(200, """{"response":"Grounded Fold 8 local synthesis complete"}""")
                }
            }
        )

        // 2. UNTRUSTED_EXTERNAL surface fails closed on Auto Advance (403)
        val blockedExt = orchestrator.launchBoundedAutoAdvance(
            proposedSteps = listOf(ProposedAdvanceStep(1, "Check", "audit", "status")),
            surfaceTrust = SurfaceTrust.UNTRUSTED_EXTERNAL,
            preferBetaTunnel = true
        )
        assertFalse(blockedExt.succeeded)
        assertEquals("HTTP_403_UNTRUSTED_EXTERNAL_ADVANCE_FORBIDDEN", blockedExt.haltReason)

        // 3. 4 proposed steps are clamped to k <= 3, and mid-flight @β drop transparently fails over to @α!
        val steps = (1..4).map { idx ->
            ProposedAdvanceStep(index = idx, label = "Step$idx", operation = "verify", payload = "check qasm $idx")
        }
        val okRes = orchestrator.launchBoundedAutoAdvance(
            proposedSteps = steps,
            surfaceTrust = SurfaceTrust.SOVEREIGN_LOCAL,
            preferBetaTunnel = true
        )
        assertTrue(betaAttempted)
        assertTrue(alphaAttempted)
        assertTrue(okRes.succeeded)
        assertEquals(3, okRes.steps.size) // Hard ceiling k <= 3
        assertEquals(ExecutionSubstrate.NODE_ALPHA_FOLD8.id, okRes.routedSubstrateId)
        assertEquals("Grounded Fold 8 local synthesis complete", okRes.reviewedInsertText)
        assertEquals(3, chain.records().size)
        assertTrue(chain.records().last().contains("\"hardware_backed\":false"))
        assertTrue(chain.records().last().contains("\"key_storage_tier\":\"KEYSTORE_WRAPPED_SOFTWARE_ED25519\""))

        // 4. Governance-mutating step halts immediately with WAITING_APPROVAL
        val govHalt = orchestrator.launchBoundedAutoAdvance(
            proposedSteps = listOf(
                ProposedAdvanceStep(1, "Mutate", "push_main", "git push", mutatesGovernance = true)
            ),
            surfaceTrust = SurfaceTrust.SOVEREIGN_LOCAL,
            preferBetaTunnel = false
        )
        assertFalse(govHalt.succeeded)
        assertEquals(GapDisposition.WAITING_APPROVAL, govHalt.steps.single().disposition)
    }

    @Test
    fun `BehavioralClipTrainer enforces sensitivity Shannon entropy LDP encrypted queue and dynamic lexicon learning`() {
        val chain = InMemoryReceiptChainStore()
        var online = false
        val trainer = BehavioralClipTrainer(
            chainStore = chain,
            poster = { _, _, _, _ ->
                if (online) LoopbackHttpResult(200, """{"training_committed":true}""")
                else LoopbackHttpResult(503, "{}")
            },
            dpRetentionProbability = 1.0,
            dpRandom = Random(42)
        )

        // 1. EXTRA_IS_SENSITIVE and high-entropy / secret tokens are rejected before touching weights
        assertEquals(
            ClipTrainingStatus.REJECTED_SENSITIVE_OR_BYPASS,
            trainer.submitExplicitClipForTraining("normal prose", isExtraSensitiveFlagSet = true, isCurrentFieldSensitive = false).status
        )
        val syntheticSecretFixture = "api_key=" + "sk-" + "TESTFIXTURE99887766554433221100"
        assertEquals(
            ClipTrainingStatus.REJECTED_AST_OR_SECRET_PATTERN,
            trainer.submitExplicitClipForTraining(syntheticSecretFixture, isExtraSensitiveFlagSet = false, isCurrentFieldSensitive = false).status
        )
        assertEquals(
            ClipTrainingStatus.REJECTED_HIGH_SHANNON_ENTROPY,
            trainer.submitExplicitClipForTraining("9F!aK2@pQ8#zL5+mW7%xR3^vN6&bT1*cY4(dH0)", isExtraSensitiveFlagSet = false, isCurrentFieldSensitive = false).status
        )

        // 2. Clean technical prose while offline encrypts into AES-256-GCM queue & boosts OfflineLexiconPredictor
        val offlineRes = trainer.submitExplicitClipForTraining(
            rawClipText = "stabilizer syndrome transpiler",
            isExtraSensitiveFlagSet = false,
            isCurrentFieldSensitive = false
        )
        assertEquals(ClipTrainingStatus.QUEUED_ENCRYPTED_OFFLINE, offlineRes.status)
        assertEquals(1, trainer.offlineQueue.size())

        val predictor = OfflineLexiconPredictor()
        predictor.learnDynamicTerms(offlineRes.acceptedVocabularyTerms)
        assertTrue(predictor.suggest("transp", limit = 3).contains("transpiler"))

        // 3. Reconnecting drains encrypted queue and appends signed RFC 8785 JCS receipt
        online = true
        assertEquals(1, trainer.drainOfflineQueue())
        assertEquals(0, trainer.offlineQueue.size())
        assertTrue(chain.records().isNotEmpty())
        assertEquals("{\"a\":1,\"b\":true}", Rfc8785Jcs.canonicalizeMap(mapOf("b" to true, "a" to 1)))
    }

    @Test
    fun `EdgeMemoryAndProfilingGuard maps Android 17 trim thresholds deterministically`() {
        assertEquals(
            MemoryPressureAction.ZEROIZE_ALL_BUFFERS,
            EdgeMemoryAndProfilingGuard.evaluateTrimLevel(ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL)
        )
        assertEquals(
            MemoryPressureAction.TRIM_EPHEMERAL_CACHES,
            EdgeMemoryAndProfilingGuard.evaluateTrimLevel(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW)
        )
        assertEquals(
            MemoryPressureAction.NONE,
            EdgeMemoryAndProfilingGuard.evaluateTrimLevel(ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE)
        )
        val snap = EdgeMemoryAndProfilingGuard.inspectJvmHeap(sdkInt = 37)
        assertTrue(snap.maxBytes > 0L)
    }
}
