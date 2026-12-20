package org.osiris.android.ime

import android.app.ActivityManager
import android.content.Context
import android.view.inputmethod.EditorInfo
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.osiris.android.app.broker.BrokerAiRuntime
import org.osiris.android.ime.ai.AiBackendRouter
import org.osiris.android.ime.ai.ActiveAccelerator
import org.osiris.android.ime.bridge.LoopbackSubstrateDispatcher
import org.osiris.android.ime.bridge.signedBetaPoster
import org.osiris.android.ime.cloud.CloudFrontierClient
import org.osiris.android.ime.cloud.CloudProvider
import org.osiris.android.ime.cloud.SovereignApiKeyVault
import org.osiris.android.ime.context.KeyboardContextClassifier
import org.osiris.android.ime.context.KeyboardContextKind
import org.osiris.android.ime.governance.GovernancePolicyException
import org.osiris.android.ime.governance.SovereignEd25519Vault
import org.osiris.android.ime.governance.Sys021ReceiptLedger
import org.osiris.android.ime.prefs.AiBackendMode
import org.osiris.android.ime.prefs.ImeConfigCodec
import org.osiris.android.ime.prefs.ImePreferencesRepository
import org.osiris.android.ime.prefs.KeyHeightScale
import org.osiris.android.ime.prefs.SplitLayoutMode
import org.osiris.android.ime.privacy.BypassReason
import org.osiris.android.ime.privacy.PrivacyInputFilter
import org.osiris.android.ime.privacy.SurfaceTrust
import org.osiris.android.ime.ui.KeyboardLayoutModel
import org.osiris.android.ime.ui.EffectiveLayout
import java.util.UUID

/**
 * ACT-02/03/06 on-device qualification. Every assertion here runs on the physical
 * Fold 8 (SM-F971U1) inside `connectedDebugAndroidTest`; network assertions go
 * through the allowlisted reverse tunnels to the governed Node Beta worker.
 */
@RunWith(AndroidJUnit4::class)
class ImeQualificationDeviceTest {

    private val ctx: Context get() = ApplicationProvider.getApplicationContext()

    // ---------------------------------------------------------------
    // ACT-02: preference persistence (survives process death when the
    // suite is re-run in a fresh instrumentation process; survives reboot
    // when re-run after `adb reboot`).
    // ---------------------------------------------------------------

    @Test
    fun prefsPersistAcrossInstancesAndProcesses() {
        val marker = "act02-${UUID.randomUUID()}"
        val repo = ImePreferencesRepository(ctx)
        repo.setSplitLayoutMode(SplitLayoutMode.ALWAYS_SPLIT)
        repo.setKeyHeightScale(KeyHeightScale.TALL)
        repo.setLongPressDelayMs(333)
        // fresh instance (new listener, fresh StateFlow) must see the writes
        val repo2 = ImePreferencesRepository(ctx)
        val cfg = repo2.configFlow.value
        assertEquals(SplitLayoutMode.ALWAYS_SPLIT, cfg.splitLayoutMode)
        assertEquals(KeyHeightScale.TALL, cfg.keyHeightScale)
        assertEquals(333, cfg.longPressDelayMs)
        // stash a marker through the raw codec path for the re-run check
        val sp = ctx.getSharedPreferences("osiris_nexus_ime_prefs_v2", Context.MODE_PRIVATE)
        sp.edit().putString("act02_marker", marker).apply()
        assertEquals(marker, sp.getString("act02_marker", null))
        println("ACT02 prefs marker=$marker split=${cfg.splitLayoutMode} scale=${cfg.keyHeightScale}")
    }

    @Test
    fun prefsMarkerSurvivesFreshProcess() {
        // Second run (fresh instrumentation process): marker written by the
        // previous run must still be there — proves on-disk persistence.
        val sp = ctx.getSharedPreferences("osiris_nexus_ime_prefs_v2", Context.MODE_PRIVATE)
        val marker = sp.getString("act02_marker", null)
        println("ACT02 marker after fresh process: $marker")
        assertNotNull("marker must persist across instrumentation processes", marker)
        assertTrue(marker!!.startsWith("act02-"))
    }

    // ---------------------------------------------------------------
    // ACT-02/05: real EditorInfo classification on device
    // ---------------------------------------------------------------

    @Test
    fun devicePrivacyFilter_passwordAndTermuxMasks() {
        fun eval(inputType: Int, pkg: String, verifiedTermux: Boolean = false) =
            PrivacyInputFilter.evaluateRaw(
                hasEditorInfo = true,
                packageName = pkg,
                inputType = inputType,
                imeOptions = 0,
                isVerifiedSovereignTerminalHost = verifiedTermux
            )

        // 0x81 / 0x91 / 0xE1 / 0x12 fail closed on a real EditorInfo path
        for (mask in intArrayOf(0x81, 0x91, 0xE1, 0x12)) {
            val d = eval(mask, "com.example.app")
            assertTrue("mask ${mask.toString(16)} must bypass", d.bypass)
            assertFalse(d.aiAndLoopbackAllowed)
        }
        // verified Termux TYPE_NULL (0) is the sovereign terminal
        val t = eval(0, "com.termux", verifiedTermux = true)
        assertFalse(t.bypass)
        assertEquals(SurfaceTrust.SOVEREIGN_LOCAL_TERMINAL, t.surfaceTrust)
        assertTrue(t.aiAndLoopbackAllowed)
        // unverified TYPE_NULL fails closed
        assertEquals(BypassReason.UNTRUSTED_ZERO_INPUT_TYPE, eval(0, "com.evil.app").reason)

        // context classification drives the ribbon
        assertEquals(KeyboardContextKind.TERMINAL, KeyboardContextClassifier.classify("com.termux"))
        assertEquals(KeyboardContextKind.PROSE, KeyboardContextClassifier.classify("com.whatsapp"))
    }

    @Test
    fun deviceLayoutModelInvariants() {
        KeyboardLayoutModel.unifiedRows(true, false).forEach { row ->
            assertEquals(10.0f, row.sumOf { it.weight.toDouble() }.toFloat(), 0.0001f)
        }
        val (l, r) = KeyboardLayoutModel.splitPanes(true, true)
        (l + r).forEach { row ->
            assertEquals(5.0f, row.sumOf { it.weight.toDouble() }.toFloat(), 0.0001f)
        }
        assertEquals(EffectiveLayout.UNIFIED, KeyboardLayoutModel.effectiveLayout(SplitLayoutMode.ALWAYS_SPLIT, true, true, 821))
        assertEquals(EffectiveLayout.SPLIT, KeyboardLayoutModel.effectiveLayout(SplitLayoutMode.AUTO_POSTURE, true, false, 821))
    }

    // ---------------------------------------------------------------
    // ACT-03: backend qualification — real sockets through the reverse
    // tunnels + fail-closed checks for unconfigured backends.
    // ---------------------------------------------------------------

    @Test
    fun deviceBackendHealthProbe_realSockets() = runBlocking {
        val t0 = System.nanoTime()
        val health = LoopbackSubstrateDispatcher().probeHealth()
        val rttMs = (System.nanoTime() - t0) / 1_000_000
        println("ACT03 probeHealth rtt=${rttMs}ms health=$health")
        // 8790 governed worker must be reachable through the reverse tunnel
        assertTrue("β:8790 worker must be reachable via reverse tunnel", health.betaWorker8790Reachable)
        // 8765 is a prohibited port: must NOT be listening
        assertFalse("prohibited :8765 must not listen", health.alphaHud8765Listening)
    }

    @Test
    fun deviceBeta8790_realGovernedEnhance() = runBlocking {
        val vault = SovereignEd25519Vault(ctx)
        val ledger = Sys021ReceiptLedger(ctx, vault)
        val dispatcher = LoopbackSubstrateDispatcher(betaPoster = signedBetaPoster(ctx))
        val receipt = ledger.mintReceipt(
            surfaceTrust = SurfaceTrust.SOVEREIGN_LOCAL,
            targetPackage = "org.osiris.android.test",
            selectionStart = 0,
            selectionEnd = 0,
            mode = "advance",
            sanitizedPayloadText = "Reply with exactly: OSIRIS-OK"
        )
        assertTrue(receipt.eventHash.isNotBlank())
        assertTrue(receipt.signatureEd25519Hex.isNotBlank())

        val t0 = System.nanoTime()
        val steps = dispatcher.dispatchBeta8790BoundedAdvance(
            seedPrompt = "Reply with exactly: OSIRIS-OK",
            requestedSteps = 1
        ) { stepText ->
            ledger.mintReceipt(
                surfaceTrust = SurfaceTrust.SOVEREIGN_LOCAL,
                targetPackage = "org.osiris.android.test",
                selectionStart = 0,
                selectionEnd = 0,
                mode = "advance",
                sanitizedPayloadText = stepText
            )
        }
        val rttMs = (System.nanoTime() - t0) / 1_000_000
        println("ACT03 β:8790 advance rtt=${rttMs}ms steps=$steps")
        assertTrue("worker must return at least one step", steps.isNotEmpty())
        val step = steps.last()
        assertTrue("step must carry a SYS-021 fingerprint", step.actionFingerprint.isNotBlank())
        println("ACT03 disposition=${step.disposition} proposed=${step.proposedText.take(120)}")
    }

    @Test
    fun deviceBackends_failClosedWhenUnconfigured() = runBlocking {
        // LiteRT-LM: no .litertlm staged -> router must not claim a local model
        val staged = BrokerAiRuntime.discoverLitertLmModels(ctx)
        println("ACT03 staged litertlm models: ${staged.map { it.name }}")
        val routing = AiBackendRouter.route(
            mode = AiBackendMode.LITERT_LM_ON_DEVICE,
            litertlmReady = false,
            accelerator = ActiveAccelerator.UNAVAILABLE,
            allowLocalLoopbackFallback = false,
            loopbackReachable = true,
            cloudKeySealed = false
        )
        assertEquals(AiBackendRouter.CONFIGURE_BADGE, routing.provenanceBadge)

        // Cloud BYOK: no key sealed -> 401 GovernancePolicyException, never silent cloud fallback
        val vault = SovereignEd25519Vault(ctx)
        val ledger = Sys021ReceiptLedger(ctx, vault)
        val receipt = ledger.mintReceipt(
            surfaceTrust = SurfaceTrust.STANDARD_APP,
            targetPackage = "org.osiris.android.test",
            selectionStart = 0,
            selectionEnd = 0,
            mode = "enhance",
            sanitizedPayloadText = "hello"
        )
        val apiVault = SovereignApiKeyVault(ctx)
        apiVault.clearApiKey(CloudProvider.GEMINI)
        val client = CloudFrontierClient(apiVault)
        try {
            client.enhanceOverHttps(
                provider = CloudProvider.GEMINI,
                cleanPrompt = "hello",
                intent = org.osiris.android.ime.ai.EnhanceIntent.POLISH_PROMPT,
                receipt = receipt
            )
            fail("cloud dispatch without BYOK key must fail closed with 401")
        } catch (e: GovernancePolicyException) {
            assertEquals(401, e.httpStatus)
        }
        // cleartext URL rejected before any socket opens
        try {
            client.assertHttpsOnly("http://generativelanguage.googleapis.com/v1beta/models/x:generateContent")
            fail("cleartext must be rejected")
        } catch (e: GovernancePolicyException) {
            assertEquals(400, e.httpStatus)
        }
    }

    // ---------------------------------------------------------------
    // ACT-06: measured performance numbers (device, this build)
    // ---------------------------------------------------------------

    @Test
    fun devicePerfMeasurements() = runBlocking {
        val repo = ImePreferencesRepository(ctx)
        // warm
        repeat(100) { ImeConfigCodec.decode { k -> ctx.getSharedPreferences("osiris_nexus_ime_prefs_v2", Context.MODE_PRIVATE).all[k] } }
        val t0 = System.nanoTime()
        repeat(10_000) { ImeConfigCodec.decode { k -> ctx.getSharedPreferences("osiris_nexus_ime_prefs_v2", Context.MODE_PRIVATE).all[k] } }
        val decodeUs = (System.nanoTime() - t0) / 10_000 / 1_000
        println("ACT06 prefs decode: ${decodeUs}us/op")

        val t1 = System.nanoTime()
        repeat(1_000) { KeyboardLayoutModel.unifiedRows(true, true); KeyboardLayoutModel.splitPanes(true, true) }
        val layoutUs = (System.nanoTime() - t1) / 1_000 / 1_000
        println("ACT06 layout model build: ${layoutUs}us/op (unified+split)")

        val t2 = System.nanoTime()
        val health = LoopbackSubstrateDispatcher().probeHealth()
        val probeMs = (System.nanoTime() - t2) / 1_000_000
        println("ACT06 probeHealth RTT: ${probeMs}ms ($health)")

        val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val mi = ActivityManager.MemoryInfo()
        am.getMemoryInfo(mi)
        val rt = Runtime.getRuntime()
        println("ACT06 memory: availMem=${mi.availMem / 1048576}MB totalMem=${mi.totalMem / 1048576}MB appHeapUsed=${(rt.totalMemory() - rt.freeMemory()) / 1048576}MB")
    }
}
