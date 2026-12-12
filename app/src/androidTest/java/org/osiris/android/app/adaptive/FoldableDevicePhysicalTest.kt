package org.osiris.android.app.adaptive

import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Proves the Fold 8 retrofit against the physical device, not a fixture.
 *
 * Runs only on hardware; the JVM test uses synthetic Build values.
 */
@RunWith(AndroidJUnit4::class)
class FoldableDevicePhysicalTest {

    @Test
    fun physicalDeviceIsClassifiedAsGalaxyZFold8() {
        val profile = FoldableDeviceProfile.fromBuild(
            model = Build.MODEL,
            manufacturer = Build.MANUFACTURER,
            device = Build.DEVICE
        )
        assertEquals(
            "Build.MODEL=${Build.MODEL} MANUFACTURER=${Build.MANUFACTURER}",
            FoldableFamily.GALAXY_Z_FOLD_8,
            profile.family
        )
        assertEquals("Galaxy Z Fold 8", profile.displayName)
        assertTrue(profile.isFoldable)
    }

    @Test
    fun physicalDeviceReportsAndroid17Api37() {
        assertEquals(37, Build.VERSION.SDK_INT)
        assertTrue(Build.SUPPORTED_ABIS.contains("arm64-v8a"))
    }

    @Test
    fun postureTransitionOnThisDeviceCannotSubmitOrConsent() {
        val decision = FoldInteractionPolicy.evaluate(FoldInteractionEvent.POSTURE_CHANGED)
        assertFalse(decision.maySubmitCommand)
        assertFalse(decision.constitutesConsent)
        assertTrue(decision.mustPreserveDraft)
    }

    @Test(expected = IllegalStateException::class)
    fun dispatchingFromPostureChangeIsRefusedOnDevice() {
        FoldInteractionPolicy.requireCommandAuthority(FoldInteractionEvent.POSTURE_CHANGED)
    }
}
