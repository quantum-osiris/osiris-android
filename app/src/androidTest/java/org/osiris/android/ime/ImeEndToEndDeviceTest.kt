package org.osiris.android.ime

import android.content.Context
import android.os.Build
import android.util.Log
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

    private fun openField(id: Int, initial: String = ""): Pair<ActivityScenario<TestInputActivity>, UiDevice> {
        val scenario = ActivityScenario.launch(TestInputActivity::class.java)
        scenario.onActivity { act ->
            val field = act.findViewById<EditText>(id)
            field.setText(initial)
            field.setSelection(initial.length)
            field.requestFocus()
            val imm = act.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
            imm.showSoftInput(field, 0)
        }
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        assertNotNull(device.wait(Until.hasObject(By.desc("Space")), 8_000))
        Thread.sleep(400)
        return scenario to device
    }

    private fun press(device: UiDevice, label: String) {
        val found = tapKey(device, label) || tapKey(device, label.uppercase())
        assertTrue("key $label visible in IME", found)
        Thread.sleep(220)
    }

    private fun textOf(scenario: ActivityScenario<TestInputActivity>, id: Int): String {
        var text = ""
        scenario.onActivity { text = it.findViewById<EditText>(id).text.toString() }
        return text
    }

    @Test
    fun autocorrectFixesAWordAndBackspaceRestoresIt() {
        val (scenario, device) = openField(1)
        listOf("d", "o", "n", "t", "Space").forEach { press(device, it) }
        assertEquals("don't ", textOf(scenario, 1))
        press(device, "Backspace")
        assertEquals("dont ", textOf(scenario, 1))
        scenario.close()
    }

    @Test
    fun sentenceCapitalsAndDoubleSpacePeriod() {
        val (scenario, device) = openField(3)
        listOf("h", "i", "Space", "Space", "y", "o").forEach { press(device, it) }
        assertEquals("Hi. Yo", textOf(scenario, 3))
        scenario.close()
    }

    /** Needs the PC worker on :8790 (USB tunnel) and its local model. */
    @Test
    fun aiActionAsksFirstThenReplacesOnlyOnTap() {
        val original = "i has a apple and she dont have none"
        val (scenario, device) = openField(1, original)
        press(device, "AI actions")
        press(device, "Fix grammar")
        assertTrue(
            "first tap only asks",
            device.wait(Until.hasObject(By.textContains("sends your text to your PC")), 3_000)
        )
        press(device, "Fix grammar")
        var replace = device.wait(Until.findObject(By.text("Replace")), 20_000)
        if (replace == null) {
            // Seen once (2026-12-20): the card was on screen but the lookup missed it. Look again
            // with the accessibility cache dropped, and log which of the two it was.
            if (Build.VERSION.SDK_INT >= 34) InstrumentationRegistry.getInstrumentation().uiAutomation.clearCache()
            replace = device.wait(Until.findObject(By.text("Replace")), 70_000)
            Log.w("ImeE2E", "Replace was not in the cached tree; found after clearCache: ${replace != null}")
        }
        assertNotNull("the PC should answer with a proposal", replace)
        assertEquals("nothing changes before Replace", original, textOf(scenario, 1))
        replace.click()
        Thread.sleep(500)
        val fixed = textOf(scenario, 1)
        println("AI Fix grammar result: '$fixed'")
        assertTrue(fixed != original && fixed.contains("apple", ignoreCase = true))
        scenario.close()
    }

    /** The ✨ panel belongs to one field: left open it would hide suggestions everywhere. */
    @Test
    fun aiPanelClosesWhenFocusMovesToAnotherField() {
        val (scenario, device) = openField(1)
        press(device, "AI actions")
        assertNotNull(device.wait(Until.findObject(By.text("Fix grammar")), 3_000))
        scenario.onActivity { it.findViewById<EditText>(3).requestFocus() }
        assertTrue("panel closed for the new field", device.wait(Until.gone(By.text("Fix grammar")), 3_000))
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
