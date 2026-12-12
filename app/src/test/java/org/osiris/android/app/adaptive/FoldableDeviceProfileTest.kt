package org.osiris.android.app.adaptive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FoldableDeviceProfileTest {

    @Test
    fun `SM-F971U1 is identified as the Galaxy Z Fold 8`() {
        val profile = FoldableDeviceProfile.fromBuild(model = "SM-F971U1", manufacturer = "samsung")
        assertEquals(FoldableFamily.GALAXY_Z_FOLD_8, profile.family)
        assertEquals("Galaxy Z Fold 8", profile.displayName)
        assertTrue(profile.isFoldable)
    }

    @Test
    fun `model matching is exact so a truncated string cannot impersonate Node Alpha`() {
        val profile = FoldableDeviceProfile.fromBuild(model = "SM-F971U", manufacturer = "samsung")
        assertEquals(FoldableFamily.OTHER_FOLDABLE, profile.family)
    }

    @Test
    fun `a non foldable device is classified as such`() {
        val profile = FoldableDeviceProfile.fromBuild(model = "Pixel 9", manufacturer = "Google")
        assertEquals(FoldableFamily.NON_FOLDABLE, profile.family)
        assertFalse(profile.isFoldable)
    }

    @Test
    fun `missing build fields do not crash the classifier`() {
        val profile = FoldableDeviceProfile.fromBuild(model = null, manufacturer = null)
        assertEquals(FoldableFamily.NON_FOLDABLE, profile.family)
    }

    @Test
    fun `posture and layout transitions may not submit a command or imply consent`() {
        for (event in listOf(
            FoldInteractionEvent.POSTURE_CHANGED,
            FoldInteractionEvent.LAYOUT_APPLIED,
            FoldInteractionEvent.CONFIGURATION_CHANGED
        )) {
            val decision = FoldInteractionPolicy.evaluate(event)
            assertFalse("$event must not submit", decision.maySubmitCommand)
            assertFalse("$event must not consent", decision.constitutesConsent)
            assertTrue("$event must preserve the draft", decision.mustPreserveDraft)
        }
    }

    @Test
    fun `focus and keyboard transitions are neither command nor consent`() {
        for (event in listOf(
            FoldInteractionEvent.INPUT_FOCUS_GAINED,
            FoldInteractionEvent.INPUT_FOCUS_LOST,
            FoldInteractionEvent.KEYBOARD_SHOWN,
            FoldInteractionEvent.KEYBOARD_HIDDEN
        )) {
            val decision = FoldInteractionPolicy.evaluate(event)
            assertFalse(decision.maySubmitCommand)
            assertFalse(decision.constitutesConsent)
        }
    }

    @Test
    fun `only an explicit user command or consent carries authority`() {
        assertTrue(FoldInteractionPolicy.evaluate(FoldInteractionEvent.EXPLICIT_USER_COMMAND).maySubmitCommand)
        assertTrue(FoldInteractionPolicy.evaluate(FoldInteractionEvent.EXPLICIT_USER_CONSENT).constitutesConsent)
    }

    @Test(expected = IllegalStateException::class)
    fun `dispatching from a posture change is refused`() {
        FoldInteractionPolicy.requireCommandAuthority(FoldInteractionEvent.POSTURE_CHANGED)
    }
}
