package com.example.osirisandroid.ime

import android.content.Context
import android.text.Selection
import android.text.SpannableStringBuilder
import android.view.View
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.osiris.android.bridge.proot.ProotSandboxProbe
import org.osiris.android.keyboard.decks.DeckId
import org.osiris.android.keyboard.decks.DeckKeySpec
import org.osiris.android.keyboard.ime.AndroidInputConnectionAdapter
import org.osiris.android.keyboard.ime.ImeCompositionSession
import org.osiris.android.keyboard.layout.FoldAdaptiveLayoutEngine
import org.osiris.android.keyboard.layout.FoldDisplayContext
import org.osiris.android.keyboard.privacy.EditorFieldMetadata
import org.osiris.android.keyboard.privacy.PrivacyInputFilter

@RunWith(AndroidJUnit4::class)
class NexusImePhysicalDeviceTest {

    @Test
    fun registeredInputMethodServiceExposesMultilingualAsciiCapableSubtypesOnDevice() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        // Verify package's own InputMethodInfo in enabled or installed IME list
        val installedImes = imm.inputMethodList
        val osirisIme = installedImes.firstOrNull {
            it.packageName == context.packageName &&
                it.serviceName.endsWith("OsirisSmartKeyboardService")
        }
        assertNotNull("OsirisSmartKeyboardService must be registered with Android InputMethodManager", osirisIme)
        assertTrue("Expected >= 4 multilingual subtypes in method.xml", osirisIme!!.subtypeCount >= 4)
    }

    @Test
    fun realAndroidBaseInputConnectionPreservesLiteralsComposingAndPasswordIsolation() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val targetView = View(context)
        val editable = SpannableStringBuilder()
        Selection.setSelection(editable, 0)

        val realIc = object : BaseInputConnection(targetView, true) {
            override fun getEditable(): SpannableStringBuilder = editable
        }
        val adapter = AndroidInputConnectionAdapter { realIc }
        val session = ImeCompositionSession(hostConnection = adapter)

        // 1. Consumer composing -> accepted prediction on real Android Editable
        session.handleConsumerCharacterKey("q")
        session.handleConsumerCharacterKey("u")
        assertEquals("qu", editable.toString())
        val preds = session.currentPredictions()
        assertTrue(preds.contains("quantum"))
        session.acceptPrediction("quantum")
        assertEquals("quantum ", editable.toString())

        // 2. DNA-Lang literal identifier insertion with zero mutation on Android ART
        session.selectDeck(DeckId.DNALANG)
        session.handleDeckKey(DeckKeySpec.LiteralToken("dna::}{::lang"))
        session.commitLiteralToken(" \$OSIRIS_HOME |ψ⟩")
        assertEquals("quantum dna::}{::lang \$OSIRIS_HOME |ψ⟩", editable.toString())
        assertTrue(session.telemetryEvents.isEmpty())

        // 3. Password EditorInfo disables internal mirror capture and predictions
        val pwdMeta = EditorFieldMetadata(
            hostPackageName = "com.android.settings",
            inputTypeFlags = EditorInfo.TYPE_CLASS_TEXT or EditorInfo.TYPE_TEXT_VARIATION_PASSWORD,
            isPasswordOrPinVariation = true
        )
        val assessment = session.onStartInputField(pwdMeta)
        assertTrue(assessment.isRedactedSensitiveField)
        assertFalse(assessment.predictionsEnabled)
        session.commitLiteralToken("VaultPin99!")
        assertEquals("", session.getCurrentText())
        assertTrue(editable.toString().endsWith("VaultPin99!"))
    }

    @Test
    fun liveHardwareDisplayMetricsAndProotProbeRunCleanlyOnPhysicalDevice() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dm = context.resources.displayMetrics
        val wDp = (dm.widthPixels / dm.density).toInt()
        val hDp = (dm.heightPixels / dm.density).toInt()
        val geom = FoldAdaptiveLayoutEngine.computeGeometry(
            FoldDisplayContext(widthDp = wDp, heightDp = hDp, densityDpi = dm.densityDpi)
        )
        assertTrue(geom.containerWidthDp > 0)
        assertTrue(geom.keyRowHeightDp in 36..60)

        // ProotSandboxProbe executes independently of model state and never allows unsandboxed fallback
        val report = ProotSandboxProbe.diagnose()
        assertFalse(report.allowUnsandboxedFallback)
        assertTrue(report.modelAvailabilityIndependent)
    }
}
