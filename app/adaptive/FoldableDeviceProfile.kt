package org.osiris.android.app.adaptive

/**
 * Foldable identity for presentation and telemetry only.
 *
 * This type deliberately carries no display geometry. Panel size, hinge bounds and pixel
 * density are read from `WindowManager`/`WindowMetrics` at runtime, because a hard-coded
 * per-model table goes stale and silently produces wrong layouts. Identity here answers
 * "which device is this?" and nothing else.
 */
enum class FoldableFamily {
    GALAXY_Z_FOLD_8,
    PIXEL_FOLD,
    OTHER_FOLDABLE,
    NON_FOLDABLE
}

data class FoldableDeviceProfile(
    val family: FoldableFamily,
    val model: String,
    val manufacturer: String,
    val displayName: String
) {
    val isFoldable: Boolean get() = family != FoldableFamily.NON_FOLDABLE

    companion object {
        /** Samsung Galaxy Z Fold 8, the Node Alpha edge device. */
        const val Z_FOLD_8_MODEL = "SM-F971U1"

        /**
         * Pure classifier over `Build`-style values so it is testable on the JVM.
         *
         * Matching is exact on the normalised model for Z Fold 8 (so a truncated or spoofed
         * string cannot masquerade as Node Alpha) and prefix-based for Pixel Fold.
         */
        fun fromBuild(
            model: String?,
            manufacturer: String?,
            device: String? = null
        ): FoldableDeviceProfile {
            val safeModel = model.orEmpty().trim()
            val safeManufacturer = manufacturer.orEmpty().trim()
            val normalised = safeModel.uppercase()

            val family = when {
                normalised == Z_FOLD_8_MODEL ||
                    normalised == Z_FOLD_8_MODEL.replace("-", "") -> FoldableFamily.GALAXY_Z_FOLD_8

                normalised.startsWith("SM-F9") -> FoldableFamily.OTHER_FOLDABLE
                normalised.startsWith("SM-F") -> FoldableFamily.OTHER_FOLDABLE
                normalised.startsWith("PIXEL FOLD") || normalised.contains("FELIX") ->
                    FoldableFamily.PIXEL_FOLD
                device.orEmpty().contains("fold", ignoreCase = true) -> FoldableFamily.OTHER_FOLDABLE
                else -> FoldableFamily.NON_FOLDABLE
            }

            return FoldableDeviceProfile(
                family = family,
                model = safeModel,
                manufacturer = safeManufacturer,
                displayName = when (family) {
                    FoldableFamily.GALAXY_Z_FOLD_8 -> "Galaxy Z Fold 8"
                    FoldableFamily.PIXEL_FOLD -> "Pixel Fold"
                    FoldableFamily.OTHER_FOLDABLE -> if (safeModel.isBlank()) "Foldable" else safeModel
                    FoldableFamily.NON_FOLDABLE -> if (safeModel.isBlank()) "Phone" else safeModel
                }
            )
        }
    }
}

/**
 * Enforces OSIRIS-ANDROID-SPEC-001 section 15.2 for foldable interaction:
 *
 *  - a posture, layout or configuration change MUST NOT submit a command,
 *  - an input-focus or keyboard change MUST NOT constitute consent,
 *  - drafts MUST survive fold/unfold.
 *
 * The guard is deterministic: it classifies an event and returns a decision, and it refuses to
 * treat presentation transitions as authority. Nothing here calls a model.
 */
enum class FoldInteractionEvent {
    POSTURE_CHANGED,
    LAYOUT_APPLIED,
    CONFIGURATION_CHANGED,
    INPUT_FOCUS_GAINED,
    INPUT_FOCUS_LOST,
    KEYBOARD_SHOWN,
    KEYBOARD_HIDDEN,
    EXPLICIT_USER_COMMAND,
    EXPLICIT_USER_CONSENT
}

data class FoldInteractionDecision(
    val maySubmitCommand: Boolean,
    val constitutesConsent: Boolean,
    val mustPreserveDraft: Boolean,
    val reason: String
)

object FoldInteractionPolicy {

    fun evaluate(event: FoldInteractionEvent): FoldInteractionDecision = when (event) {
        FoldInteractionEvent.EXPLICIT_USER_COMMAND -> FoldInteractionDecision(
            maySubmitCommand = true,
            constitutesConsent = false,
            mustPreserveDraft = true,
            reason = "Explicit user command (section 15.2)"
        )

        FoldInteractionEvent.EXPLICIT_USER_CONSENT -> FoldInteractionDecision(
            maySubmitCommand = true,
            constitutesConsent = true,
            mustPreserveDraft = true,
            reason = "Explicit user consent (section 15.2)"
        )

        FoldInteractionEvent.POSTURE_CHANGED,
        FoldInteractionEvent.LAYOUT_APPLIED,
        FoldInteractionEvent.CONFIGURATION_CHANGED -> FoldInteractionDecision(
            maySubmitCommand = false,
            constitutesConsent = false,
            mustPreserveDraft = true,
            reason = "Presentation transition; layout changes must not submit commands or imply consent"
        )

        FoldInteractionEvent.INPUT_FOCUS_GAINED,
        FoldInteractionEvent.INPUT_FOCUS_LOST,
        FoldInteractionEvent.KEYBOARD_SHOWN,
        FoldInteractionEvent.KEYBOARD_HIDDEN -> FoldInteractionDecision(
            maySubmitCommand = false,
            constitutesConsent = false,
            mustPreserveDraft = true,
            reason = "Focus or keyboard transition; input focus is not consent"
        )
    }

    /** Refuses to dispatch anything that a presentation event appears to have triggered. */
    fun requireCommandAuthority(trigger: FoldInteractionEvent) {
        val decision = evaluate(trigger)
        if (!decision.maySubmitCommand) {
            throw IllegalStateException(
                "Refused: ${trigger.name} cannot submit a command (${decision.reason})"
            )
        }
    }
}
