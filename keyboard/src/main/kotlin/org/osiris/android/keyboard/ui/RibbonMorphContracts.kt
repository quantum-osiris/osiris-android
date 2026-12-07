package org.osiris.android.keyboard.ui

import org.osiris.android.execution.GapDisposition
import org.osiris.android.keyboard.context.ContextScope
import org.osiris.android.keyboard.context.EnhancePreset

enum class RibbonMorphState {
    TYPING_DEFAULT,
    LAUNCHER_GRID,
    AUTO_ENHANCE_INLINE,
    AUTO_ADVANCE_INLINE,
    TEXT_EDITING_DECK
}

data class AdvanceStepPill(
    val index: Int,
    val label: String,
    val disposition: GapDisposition,
    val completed: Boolean
)

data class MorphPreviewState(
    val isStreaming: Boolean = false,
    val activeScope: ContextScope = ContextScope.FULL_FIELD,
    val canToggleScope: Boolean = false,
    val activePreset: EnhancePreset = EnhancePreset.GROUNDED_SYS024,
    val draftInstruction: String = "",
    val previewText: String = "",
    val sys024Clean: Boolean = true,
    val actionFingerprintShort: String = "",
    val routedSubstrateBadge: String = "",
    val advanceSteps: List<AdvanceStepPill> = emptyList(),
    val remainingSeconds: Int = 120,
    val statusHint: String = ""
)
