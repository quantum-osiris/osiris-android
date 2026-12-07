package org.osiris.android.keyboard.consumer

import kotlinx.serialization.Serializable
import kotlin.math.hypot
import kotlin.math.roundToInt

// ---------------------------------------------------------------------------
// 1. Multilingual Subtypes & Character Layouts (Requirement 3)
// ---------------------------------------------------------------------------

@Serializable
enum class KeyboardLocaleSubtype(
    val localeTag: String,
    val displayLabel: String,
    val alphaRows: List<List<String>>,
    val longPressAlternates: Map<String, List<String>>
) {
    EN_US(
        localeTag = "en_US",
        displayLabel = "EN",
        alphaRows = listOf(
            listOf("q", "w", "e", "r", "t", "y", "u", "i", "o", "p"),
            listOf("a", "s", "d", "f", "g", "h", "j", "k", "l"),
            listOf("z", "x", "c", "v", "b", "n", "m")
        ),
        longPressAlternates = mapOf(
            "a" to listOf("à", "á", "â", "ä", "æ"),
            "e" to listOf("è", "é", "ê", "ë"),
            "i" to listOf("ì", "í", "î", "ï"),
            "o" to listOf("ò", "ó", "ô", "ö", "œ"),
            "u" to listOf("ù", "ú", "û", "ü"),
            "c" to listOf("ç"),
            "n" to listOf("ñ")
        )
    ),
    ES_ES(
        localeTag = "es_ES",
        displayLabel = "ES",
        alphaRows = listOf(
            listOf("q", "w", "e", "r", "t", "y", "u", "i", "o", "p"),
            listOf("a", "s", "d", "f", "g", "h", "j", "k", "l", "ñ"),
            listOf("z", "x", "c", "v", "b", "n", "m")
        ),
        longPressAlternates = mapOf(
            "a" to listOf("á"),
            "e" to listOf("é"),
            "i" to listOf("í"),
            "o" to listOf("ó"),
            "u" to listOf("ú", "ü"),
            "?" to listOf("¿"),
            "!" to listOf("¡")
        )
    ),
    FR_FR(
        localeTag = "fr_FR",
        displayLabel = "FR",
        alphaRows = listOf(
            listOf("a", "z", "e", "r", "t", "y", "u", "i", "o", "p"),
            listOf("q", "s", "d", "f", "g", "h", "j", "k", "l", "m"),
            listOf("w", "x", "c", "v", "b", "n")
        ),
        longPressAlternates = mapOf(
            "a" to listOf("à", "â", "æ"),
            "e" to listOf("é", "è", "ê", "ë"),
            "i" to listOf("î", "ï"),
            "o" to listOf("ô", "œ"),
            "u" to listOf("ù", "û", "ü"),
            "c" to listOf("ç")
        )
    ),
    DE_DE(
        localeTag = "de_DE",
        displayLabel = "DE",
        alphaRows = listOf(
            listOf("q", "w", "e", "r", "t", "z", "u", "i", "o", "p", "ü"),
            listOf("a", "s", "d", "f", "g", "h", "j", "k", "l", "ö", "ä"),
            listOf("y", "x", "c", "v", "b", "n", "m")
        ),
        longPressAlternates = mapOf(
            "s" to listOf("ß"),
            "a" to listOf("ä"),
            "o" to listOf("ö"),
            "u" to listOf("ü")
        )
    )
}

// ---------------------------------------------------------------------------
// 2. Offline Prefix-Trie + Bigram Predictor (Zero Network, Zero Persistence)
// ---------------------------------------------------------------------------

class OfflineLexiconPredictor(
    seedVocabulary: Map<String, Int> = DEFAULT_VOCABULARY,
    seedBigrams: Map<String, List<String>> = DEFAULT_BIGRAMS
) {
    private val frequencies: MutableMap<String, Int> = LinkedHashMap(seedVocabulary)

    @Synchronized
    fun learnDynamicTerms(terms: List<String>, weightBoost: Int = 650) {
        for (raw in terms) {
            val clean = raw.trim().lowercase()
            if (clean.length in 2..24 && clean.any { it.isLetter() }) {
                val current = frequencies[clean] ?: weightBoost
                frequencies[clean] = (current + 25).coerceAtMost(940)
            }
        }
    }

    @Synchronized
    fun vocabularySnapshot(): Set<String> = frequencies.keys.toSet()
    private val bigrams: Map<String, List<String>> = seedBigrams

    fun suggest(
        currentPrefix: String,
        previousWord: String? = null,
        predictionsAllowed: Boolean = true,
        limit: Int = 3
    ): List<String> {
        if (!predictionsAllowed || limit <= 0) return emptyList()
        val prefix = currentPrefix.trim().lowercase()
        if (prefix.isEmpty()) {
            val prev = previousWord?.trim()?.lowercase()
            return if (prev != null) bigrams[prev].orEmpty().take(limit) else emptyList()
        }

        val exactAndPrefix = frequencies.entries
            .asSequence()
            .filter { (word, _) -> word.startsWith(prefix) }
            .sortedByDescending { it.value }
            .map { it.key }
            .toMutableList()

        if (exactAndPrefix.size < limit && prefix.length >= 3) {
            val fuzzy = frequencies.entries
                .asSequence()
                .filter { (word, _) ->
                    kotlin.math.abs(word.length - prefix.length) <= 1 &&
                        word !in exactAndPrefix &&
                        isEditDistanceAtMostOne(prefix, word)
                }
                .sortedByDescending { it.value }
                .map { it.key }
            for (cand in fuzzy) {
                exactAndPrefix.add(cand)
                if (exactAndPrefix.size >= limit) break
            }
        }

        return exactAndPrefix.take(limit)
    }

    private fun isEditDistanceAtMostOne(a: String, b: String): Boolean {
        if (a == b) return true
        val la = a.length
        val lb = b.length
        if (kotlin.math.abs(la - lb) > 1) return false
        var i = 0
        var j = 0
        var edits = 0
        while (i < la && j < lb) {
            if (a[i] == b[j]) {
                i++
                j++
            } else {
                edits++
                if (edits > 1) return false
                // Check adjacent transposition
                if (la == lb && i + 1 < la && a[i] == b[j + 1] && a[i + 1] == b[j]) {
                    i += 2
                    j += 2
                } else if (la > lb) {
                    i++
                } else if (lb > la) {
                    j++
                } else {
                    i++
                    j++
                }
            }
        }
        if (i < la || j < lb) edits++
        return edits <= 1
    }

    companion object {
        val DEFAULT_VOCABULARY: Map<String, Int> = mapOf(
            "the" to 1000, "and" to 950, "for" to 900, "with" to 880, "that" to 860,
            "this" to 850, "from" to 830, "have" to 810, "verify" to 790, "quantum" to 785,
            "circuit" to 780, "organism" to 775, "genome" to 770, "gene" to 765, "syndrome" to 760,
            "qubit" to 755, "qubits" to 750, "statevector" to 745, "ledger" to 740, "receipt" to 735,
            "governance" to 730, "capability" to 725, "sandbox" to 720, "terminal" to 715,
            "kotlin" to 710, "python" to 705, "function" to 700, "return" to 695, "import" to 690,
            "osiris" to 920, "alpha" to 680, "beta" to 675, "deploy" to 670, "test" to 665,
            "hola" to 600, "gracias" to 590, "bonjour" to 600, "merci" to 590, "danke" to 590
        )

        val DEFAULT_BIGRAMS: Map<String, List<String>> = mapOf(
            "quantum" to listOf("circuit", "statevector", "syndrome"),
            "verify" to listOf("ledger", "receipt", "circuit"),
            "node" to listOf("alpha", "beta"),
            "osiris" to listOf("ledger", "governance", "sandbox")
        )
    }
}

// ---------------------------------------------------------------------------
// 3. Offline Glide / Swipe Path Gesture Decoder (Requirement 3)
// ---------------------------------------------------------------------------

@Serializable
data class TouchPoint(val x: Float, val y: Float, val timeMs: Long = 0L)

@Serializable
data class KeyCenter(val label: String, val centerX: Float, val centerY: Float)

object GlideGestureDecoder {

    fun decodeGesture(
        trail: List<TouchPoint>,
        keyCenters: List<KeyCenter>,
        dictionary: Set<String> = OfflineLexiconPredictor.DEFAULT_VOCABULARY.keys,
        gestureAllowed: Boolean = true
    ): List<String> {
        if (!gestureAllowed || trail.size < 2 || keyCenters.isEmpty() || dictionary.isEmpty()) {
            return emptyList()
        }
        val centerMap = keyCenters.associateBy { it.label.lowercase() }
        val startKey = nearestKey(trail.first(), keyCenters)?.lowercase() ?: return emptyList()
        val endKey = nearestKey(trail.last(), keyCenters)?.lowercase() ?: return emptyList()

        val candidates = dictionary.filter { word ->
            word.length >= 2 &&
                word.first().toString() == startKey &&
                word.last().toString() == endKey &&
                word.all { ch -> centerMap.containsKey(ch.toString()) }
        }
        if (candidates.isEmpty()) return emptyList()

        return candidates
            .map { word -> word to pathScore(trail, word, centerMap) }
            .sortedBy { it.second }
            .map { it.first }
            .take(3)
    }

    private fun nearestKey(pt: TouchPoint, keys: List<KeyCenter>): String? =
        keys.minByOrNull { hypot((pt.x - it.centerX).toDouble(), (pt.y - it.centerY).toDouble()) }?.label

    private fun pathScore(trail: List<TouchPoint>, word: String, centerMap: Map<String, KeyCenter>): Double {
        val idealPoints = word.mapNotNull { centerMap[it.toString()] }
        if (idealPoints.isEmpty()) return Double.MAX_VALUE
        var totalDist = 0.0
        for ((idx, keyPt) in idealPoints.withIndex()) {
            val tIdx = ((idx.toDouble() / (idealPoints.size - 1).coerceAtLeast(1)) * (trail.size - 1)).roundToInt()
                .coerceIn(0, trail.lastIndex)
            val sample = trail[tIdx]
            totalDist += hypot((sample.x - keyPt.centerX).toDouble(), (sample.y - keyPt.centerY).toDouble())
        }
        return totalDist / idealPoints.size
    }
}

// ---------------------------------------------------------------------------
// 4. Ephemeral TTL Safe Clipboard Buffer (Zero Secret / Password Capture)
// ---------------------------------------------------------------------------

@Serializable
data class SafeClipboardEntry(
    val entryId: String,
    val text: String,
    val capturedAtEpochMs: Long,
    val pinned: Boolean = false
)

class SafeClipboardBuffer(
    private val maxItems: Int = 12,
    private val ttlMillis: Long = 15 * 60 * 1000L
) {
    private val items = ArrayDeque<SafeClipboardEntry>()

    private val SECRET_VALUE_PATTERNS = listOf(
        Regex("""\bsk-[A-Za-z0-9_-]{16,}"""),
        Regex("""\bgh[pousr]_[A-Za-z0-9]{20,}"""),
        Regex("""\beyJ[A-Za-z0-9_-]{10,}\.[A-Za-z0-9_-]{10,}"""),
        Regex("""-----BEGIN [A-Z0-9 ]*PRIVATE KEY-----"""),
        Regex("""\bsbp_[A-Za-z0-9]{20,}""")
    )

    @Synchronized
    fun recordCopiedText(
        text: String,
        isExtraSensitiveFlagSet: Boolean,
        isCurrentFieldSensitive: Boolean,
        nowEpochMs: Long = System.currentTimeMillis()
    ): Boolean {
        pruneExpired(nowEpochMs)
        if (isExtraSensitiveFlagSet || isCurrentFieldSensitive) return false
        if (text.isBlank() || text.length > 16_384) return false
        if (SECRET_VALUE_PATTERNS.any { it.containsMatchIn(text) }) return false

        items.removeAll { it.text == text && !it.pinned }
        while (items.size >= maxItems) {
            val removable = items.firstOrNull { !it.pinned } ?: items.first()
            items.remove(removable)
        }
        items.addLast(
            SafeClipboardEntry(
                entryId = "clip-$nowEpochMs-${items.size}",
                text = text,
                capturedAtEpochMs = nowEpochMs
            )
        )
        return true
    }

    @Synchronized
    fun listActive(nowEpochMs: Long = System.currentTimeMillis()): List<SafeClipboardEntry> {
        pruneExpired(nowEpochMs)
        return items.reversed()
    }

    @Synchronized
    fun clearAll() {
        items.clear()
    }

    private fun pruneExpired(nowEpochMs: Long) {
        items.removeAll { !it.pinned && (nowEpochMs - it.capturedAtEpochMs) > ttlMillis }
    }
}

// ---------------------------------------------------------------------------
// 5. Themes, Accessibility Spokesperson & Spacebar Cursor Trackpad (Req 3)
// ---------------------------------------------------------------------------

@Serializable
enum class KeyboardThemeId(
    val backgroundHex: Int,
    val keySurfaceHex: Int,
    val accentKeyHex: Int,
    val primaryTextHex: Int,
    val secondaryTextHex: Int
) {
    OSIRIS_OBSIDIAN(0xFF0A0E17.toInt(), 0xFF161E2E.toInt(), 0xFF00B8D4.toInt(), 0xFFF1F5F9.toInt(), 0xFF94A3B8.toInt()),
    OLED_PURE_BLACK(0xFF000000.toInt(), 0xFF121212.toInt(), 0xFF00E5FF.toInt(), 0xFFFFFFFF.toInt(), 0xFFB0BEC5.toInt()),
    DAYLIGHT_PAPER(0xFFE2E8F0.toInt(), 0xFFFFFFFF.toInt(), 0xFF0284C7.toInt(), 0xFF0F172A.toInt(), 0xFF475569.toInt()),
    HIGH_CONTRAST_AMBER(0xFF000000.toInt(), 0xFF1A1A00.toInt(), 0xFFFFB300.toInt(), 0xFFFFEA00.toInt(), 0xFFFFD54F.toInt())
}

object AccessibilityKeyDescriber {
    private val SPOKEN_NAMES: Map<String, String> = mapOf(
        "{" to "Left curly brace",
        "}" to "Right curly brace",
        "[" to "Left square bracket",
        "]" to "Right square bracket",
        "(" to "Left parenthesis",
        ")" to "Right parenthesis",
        "|" to "Pipe operator",
        "::}{::" to "DNA-Lang namespace operator",
        "dna::}{::lang" to "DNA-Lang literal identifier",
        "->" to "Right arrow operator",
        "=>" to "Fat arrow operator",
        "|0⟩" to "Ket zero state",
        "|1⟩" to "Ket one state",
        "|ψ⟩" to "Ket psi quantum state",
        "⊗" to "Tensor product",
        "†" to "Hermitian adjoint dagger",
        "ESC" to "Escape key",
        "TAB" to "Tab key",
        "CTRL" to "Control modifier",
        "ALT" to "Alt modifier",
        "⌫" to "Backspace",
        "⏎" to "Enter action"
    )

    fun describeKey(label: String, isLatchedModifier: Boolean = false): String {
        val base = SPOKEN_NAMES[label] ?: label
        return if (isLatchedModifier) "$base latched" else base
    }
}

class SpacebarTrackpadController(
    private val dpPerCursorStep: Float = 14f
) {
    private var accumulatedDp: Float = 0f

    fun onHorizontalDrag(deltaDp: Float): Int {
        accumulatedDp += deltaDp
        val steps = (accumulatedDp / dpPerCursorStep).toInt()
        if (steps != 0) {
            accumulatedDp -= steps * dpPerCursorStep
        }
        return steps
    }

    fun reset() {
        accumulatedDp = 0f
    }
}
