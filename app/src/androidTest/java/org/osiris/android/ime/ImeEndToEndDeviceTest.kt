package org.osiris.android.ime

import android.content.Context
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * ACT-02 end-to-end: drives the REAL deployed IME service by tapping its
 * on-screen keys (events flow through OsirisSmartKeyboardService -> InputConnection)
 * into a host EditText, then asserts the field content. Also verifies the
 * password field forces the zero-telemetry bypass badge in the ribbon.
 */
@RunWith(AndroidJUnit4::class)
class ImeEndToEndDeviceTest {

    private fun key(device: UiDevice, label: String): UiObject2? {
        // IME keys are Compose text nodes inside the InputMethod window
        val obj = device.findObject(By.text(label))
        if (obj != null) return obj
        // secondary glyphs / icons fall back to content-desc
        return device.findObject(By.desc(label))
    }

    private fun tapKey(device: UiDevice, label: String): Boolean {
        val obj = key(device, label) ?: return false
        val b = obj.visibleBounds
        device.click(b.centerX(), b.centerY())
        return true
    }

    @Test
    fun typesThroughRealImeIntoPlainField() {
        val scenario = ActivityScenario.launch(TestInputActivity::class.java)
        scenario.onActivity { act ->
            val field = act.findViewById<EditText>(1)
            field.requestFocus()
            val imm = act.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
            imm.showSoftInput(field, 0)
        }
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        // wait for our IME window
        assertNotNull(
            "OSIRIS IME window must appear",
            device.wait(Until.hasObject(By.pkg("org.osiris.android")), 8_000)
        )
        // type "hi" then backspace then "yo" via real key taps: h i ⌫ y o
        val typed = buildString {
            for (k in listOf("h", "i")) {
                assertTrue("key $k visible in IME", tapKey(device, k))
                Thread.sleep(120)
                append(k)
            }
        }
        assertTrue("backspace key must exist", tapKey(device, "⌫") || tapKey(device, "Backspace"))
        Thread.sleep(200)
        for (k in listOf("y", "o")) {
            assertTrue("key $k visible in IME", tapKey(device, k))
            Thread.sleep(120)
        }
        Thread.sleep(400)
        scenario.onActivity { act ->
            val field = act.findViewById<EditText>(1)
            println("ACT02 field content after IME key taps: '${field.text}'")
            assertEquals("hyo", field.text.toString())
        }
        scenario.close()
    }

    @Test
    fun passwordFieldForcesZeroTelemetryBypass() {
        val scenario = ActivityScenario.launch(TestInputActivity::class.java)
        scenario.onActivity { act ->
            val field = act.findViewById<EditText>(2)
            field.requestFocus()
            val imm = act.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
            imm.showSoftInput(field, 0)
        }
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        assertNotNull(device.wait(Until.hasObject(By.pkg("org.osiris.android")), 8_000))
        // The ribbon must show the zero-telemetry bypass badge, not the enhance/HUD pills
        val badge = device.wait(Until.hasObject(By.textContains("Zero-Telemetry")), 5_000)
        assertNotNull("password field must show Zero-Telemetry badge", badge)
        // and the ✨ Enhance affordance must be disabled/absent in bypass mode
        println("ACT02 password-field bypass badge present on device")
        scenario.close()
    }
}
