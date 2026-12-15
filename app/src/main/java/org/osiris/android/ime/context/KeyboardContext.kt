package org.osiris.android.ime.context

/**
 * Phase-3 context classification: terminal/code hosts get a literal shell
 * snippet strip; everything else gets the AOSP lexicon completion bar.
 * Pure Kotlin — JVM unit-testable.
 */
enum class KeyboardContextKind {
    PROSE,
    TERMINAL
}

object KeyboardContextClassifier {

    const val TERMUX_PACKAGE = "com.termux"

    fun classify(targetPackage: String?, devDeckToggle: Boolean = false): KeyboardContextKind {
        val pkg = targetPackage?.trim().orEmpty()
        return if (pkg == TERMUX_PACKAGE || devDeckToggle) {
            KeyboardContextKind.TERMINAL
        } else {
            KeyboardContextKind.PROSE
        }
    }

    /**
     * Phase-3.3 compact 1-row shell snippet strip for terminal contexts.
     * Inserted via commitText() WITHOUT any trailing newline.
     */
    val TERMINAL_SNIPPETS: List<String> = listOf(
        "pytest -q",
        "git status",
        "git diff",
        "horus ",
        ".venv/bin/python -m ",
        "cd ",
        "| grep ",
        "--help",
        "127.0.0.1:"
    )
}
