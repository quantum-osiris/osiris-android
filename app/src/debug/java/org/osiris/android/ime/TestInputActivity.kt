package org.osiris.android.ime

import android.app.Activity
import android.os.Bundle
import android.text.InputType
import android.view.ViewGroup.LayoutParams
import android.widget.EditText
import android.widget.LinearLayout

/**
 * Minimal host activity for IME end-to-end instrumentation: one ordinary text
 * field (id 1), one password field (id 2) and one sentence field (id 3).
 *
 * Lives in the debug source set, not androidTest: instrumentation runs inside the
 * app's process (org.osiris.android), and an activity declared in the test APK
 * resolves to the test package's process, so ActivityScenario cannot start it
 * ("Intent in process org.osiris.android resolved to different process
 * org.osiris.android.test"). Debug builds only; release builds do not contain it.
 */
class TestInputActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val plain = EditText(this).apply { id = 1; hint = "plain field" }
        val pwd = EditText(this).apply {
            id = 2
            hint = "password field"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        root.addView(plain, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        root.addView(pwd, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        val sentences = EditText(this).apply {
            id = 3
            hint = "sentence field"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or
                InputType.TYPE_TEXT_FLAG_MULTI_LINE
        }
        root.addView(sentences, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        setContentView(root)
    }
}
