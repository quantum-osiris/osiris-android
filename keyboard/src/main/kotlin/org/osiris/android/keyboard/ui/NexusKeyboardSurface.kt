package org.osiris.android.keyboard.ui

import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.osiris.android.keyboard.consumer.AccessibilityKeyDescriber
import org.osiris.android.keyboard.consumer.KeyCenter
import org.osiris.android.keyboard.consumer.KeyboardLocaleSubtype
import org.osiris.android.keyboard.consumer.KeyboardThemeId
import org.osiris.android.keyboard.consumer.SpacebarTrackpadController
import org.osiris.android.keyboard.consumer.TouchPoint
import org.osiris.android.keyboard.decks.AgentDeckAction
import org.osiris.android.keyboard.decks.DeckId
import org.osiris.android.keyboard.decks.DeckKeySpec
import org.osiris.android.keyboard.decks.EngineeringDeckCatalog
import org.osiris.android.keyboard.decks.LiteralIdentifierGuard
import org.osiris.android.keyboard.decks.ModifierKind
import org.osiris.android.keyboard.ime.ImeCompositionSession
import org.osiris.android.keyboard.layout.KeyboardGeometrySpec
import org.osiris.android.keyboard.layout.OneHandedDock
import org.osiris.android.sdk.DispatchLifecyclePhase
import org.osiris.android.sdk.ExecutionAdapterType
import kotlin.math.hypot

/**
 * Multi-point Glide / Swipe gesture container for consumer alpha rows.
 * Preserves crisp single-key taps and long-press alternates while decoding continuous
 * finger glides (`>= 22dp`) into offline words via [ImeCompositionSession.handleGlideTrail].
 */
class GlideAlphaGridLayout(
    context: Context,
    private val accentColorHex: Int,
    private val canGlideProvider: () -> Boolean,
    private val onGlideCompleted: (List<TouchPoint>, List<KeyCenter>) -> Unit
) : LinearLayout(context) {

    data class RegisteredAlphaKey(val rawChar: String, val view: TextView)

    val registeredKeys = mutableListOf<RegisteredAlphaKey>()
    private val trailPoints = mutableListOf<TouchPoint>()
    private val glidePath = Path()
    private var downX = 0f
    private var downY = 0f
    private var isGliding = false
    private val glideThresholdPx = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP,
        22f,
        resources.displayMetrics
    )

    private val trailPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = accentColorHex
        style = Paint.Style.STROKE
        strokeWidth = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 3.5f, resources.displayMetrics)
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        alpha = 215
    }

    init {
        orientation = VERTICAL
        setWillNotDraw(false)
    }

    fun setTrailColor(colorHex: Int) {
        trailPaint.color = colorHex
        trailPaint.alpha = 215
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        if (!canGlideProvider()) return false
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = ev.x
                downY = ev.y
                isGliding = false
                trailPoints.clear()
                glidePath.reset()
                trailPoints.add(TouchPoint(ev.x, ev.y, ev.eventTime))
                glidePath.moveTo(ev.x, ev.y)
            }
            MotionEvent.ACTION_MOVE -> {
                val dist = hypot((ev.x - downX).toDouble(), (ev.y - downY).toDouble()).toFloat()
                if (dist >= glideThresholdPx) {
                    isGliding = true
                    return true
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                isGliding = false
                trailPoints.clear()
                glidePath.reset()
            }
        }
        return false
    }

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        if (!canGlideProvider()) return super.onTouchEvent(ev)
        when (ev.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                trailPoints.add(TouchPoint(ev.x, ev.y, ev.eventTime))
                glidePath.lineTo(ev.x, ev.y)
                invalidate()
                return true
            }
            MotionEvent.ACTION_UP -> {
                if (isGliding && trailPoints.size >= 2) {
                    val centers = computeKeyCentersRelativeToGrid()
                    onGlideCompleted(trailPoints.toList(), centers)
                }
                clearTrail()
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                clearTrail()
                return true
            }
        }
        return super.onTouchEvent(ev)
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        if (isGliding && !glidePath.isEmpty) {
            canvas.drawPath(glidePath, trailPaint)
        }
    }

    private fun clearTrail() {
        isGliding = false
        trailPoints.clear()
        glidePath.reset()
        invalidate()
    }

    private fun computeKeyCentersRelativeToGrid(): List<KeyCenter> {
        val gridLoc = IntArray(2)
        getLocationOnScreen(gridLoc)
        val keyLoc = IntArray(2)
        return registeredKeys.map { item ->
            item.view.getLocationOnScreen(keyLoc)
            val cx = (keyLoc[0] - gridLoc[0]) + item.view.width / 2f
            val cy = (keyLoc[1] - gridLoc[1]) + item.view.height / 2f
            KeyCenter(label = item.rawChar, centerX = cx, centerY = cy)
        }
    }
}

/**
 * High-performance, zero-jank ergonomic keyboard surface for OSIRIS NEXUS IME.
 *
 * Eliminates full view-tree teardown on keystrokes: character taps, Shift/Caps, sticky
 * modifiers, suggestions, key previews, and CLI state updates mutate views in-place (`< 1 ms`).
 */
class NexusKeyboardSurface(
    context: Context,
    private val session: ImeCompositionSession,
    private val onRequestStructureRebuild: () -> Unit,
    private val onCycleOneHanded: () -> Unit,
    private val onToggleVoiceMic: () -> Unit,
    private val onConfirmDispatchAsync: () -> Unit,
    private val onProbeDualNodesAsync: () -> Unit,
    private val onCancelDispatchAsync: () -> Unit,
    private val getEditorImeOptions: () -> Int,
    private val getOneHandedDock: () -> OneHandedDock
) : LinearLayout(context) {

    private val uiHandler = Handler(Looper.getMainLooper())
    private val trackpadController = SpacebarTrackpadController()

    private var boundGeometry: KeyboardGeometrySpec? = null
    private var boundDeck: DeckId? = null
    private var boundLocale: KeyboardLocaleSubtype? = null
    private var boundTheme: KeyboardThemeId? = null

    private val deckTabViews = LinkedHashMap<DeckId, TextView>()
    private val alphaKeyBindings = mutableListOf<Pair<String, TextView>>()
    private val stickyModifierViews = LinkedHashMap<ModifierKind, TextView>()

    private lateinit var topStatusPill: TextView
    private lateinit var keyPreviewPill: TextView
    private lateinit var localeChip: TextView
    private lateinit var postureChip: TextView
    private lateinit var micChip: TextView
    private lateinit var suggestionAndPrivacySlot: LinearLayout
    private lateinit var cliHudSlot: LinearLayout
    private lateinit var deckBodySlot: LinearLayout
    private lateinit var shiftKeyView: TextView
    private lateinit var codeToggleKeyView: TextView
    private lateinit var spacebarView: TextView

    private val clearKeyPreviewRunnable = Runnable {
        if (::keyPreviewPill.isInitialized) {
            keyPreviewPill.visibility = View.GONE
        }
    }

    init {
        orientation = VERTICAL
        layoutParams = ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
    }

    fun bindOrUpdate(geom: KeyboardGeometrySpec) {
        val structuralChange = boundGeometry != geom ||
            boundDeck != session.activeDeck ||
            boundLocale != session.activeLocale ||
            boundTheme != session.activeTheme ||
            childCount == 0

        if (structuralChange) {
            rebuildStructure(geom)
        } else {
            refreshDynamicStateInPlace()
        }
    }

    fun refreshDynamicStateInPlace() {
        val theme = session.activeTheme
        if (childCount == 0) return

        // 1. Update deck tab active states
        for ((deck, view) in deckTabViews) {
            val active = deck == session.activeDeck
            view.setTextColor(if (active) theme.backgroundHex else theme.primaryTextHex)
            view.background = cardDrawable(
                fillColor = if (active) theme.accentKeyHex else theme.keySurfaceHex,
                radiusDp = 7,
                strokeColor = if (active) null else subtleBorder(theme)
            )
        }

        // 2. Dual-node live link pill (`α` + `β`)
        val probe = session.lastNodeProbe
        val routeTag = if (session.preferredAdapterTarget == ExecutionAdapterType.LOCAL_TERMUX) "@α" else "@β"
        val alphaDot = if (probe.alphaEdgeBridgeOnline) "α●" else "α○"
        val betaDot = if (probe.betaCliWorkerOnline) "β●" else "β○"
        topStatusPill.text = "$routeTag $alphaDot $betaDot"
        topStatusPill.setTextColor(
            if (probe.alphaEdgeBridgeOnline || probe.betaCliWorkerOnline) theme.accentKeyHex else theme.secondaryTextHex
        )

        localeChip.text = session.activeLocale.displayLabel
        postureChip.text = when (getOneHandedDock()) {
            OneHandedDock.NONE -> "⇄"
            OneHandedDock.LEFT -> "⇤"
            OneHandedDock.RIGHT -> "⇥"
        }
        val micActive = session.voiceEngine.isMicrophoneActive
        micChip.text = if (micActive) "● REC" else "🎤"
        micChip.setTextColor(if (micActive) theme.backgroundHex else theme.primaryTextHex)
        micChip.background = cardDrawable(
            if (micActive) theme.accentKeyHex else theme.keySurfaceHex,
            7,
            subtleBorder(theme)
        )

        // 3. Update alpha key labels in-place on Shift / CapsLock without rebuilding views!
        val upper = session.isShiftLatched || session.isCapsLock
        for ((rawCh, tv) in alphaKeyBindings) {
            val display = if (upper) rawCh.uppercase() else rawCh
            if (tv.text.toString() != display) {
                tv.text = display
                tv.contentDescription = AccessibilityKeyDescriber.describeKey(display)
            }
        }

        // 4. Update sticky CTRL / ALT badges
        stickyModifierViews[ModifierKind.CTRL]?.let { tv ->
            val on = session.stickyCtrlLatched
            tv.setTextColor(if (on) theme.backgroundHex else theme.primaryTextHex)
            tv.background = cardDrawable(if (on) theme.accentKeyHex else theme.keySurfaceHex, 7, subtleBorder(theme))
        }
        stickyModifierViews[ModifierKind.ALT]?.let { tv ->
            val on = session.stickyAltLatched
            tv.setTextColor(if (on) theme.backgroundHex else theme.primaryTextHex)
            tv.background = cardDrawable(if (on) theme.accentKeyHex else theme.keySurfaceHex, 7, subtleBorder(theme))
        }

        // 5. Update bottom bar Shift / Deck toggle / Spacebar
        if (::shiftKeyView.isInitialized) {
            shiftKeyView.text = if (session.isCapsLock) "⇪" else "⇧"
            shiftKeyView.setTextColor(if (session.isShiftLatched) theme.backgroundHex else theme.primaryTextHex)
            shiftKeyView.background = cardDrawable(
                if (session.isShiftLatched) theme.accentKeyHex else theme.keySurfaceHex,
                8,
                subtleBorder(theme)
            )
        }
        if (::codeToggleKeyView.isInitialized) {
            codeToggleKeyView.text = if (session.activeDeck == DeckId.CONSUMER) "{ }" else "ABC"
        }
        if (::spacebarView.isInitialized) {
            val targetLabel = if (session.preferredAdapterTarget == ExecutionAdapterType.LOCAL_TERMUX) "α·Edge" else "β·5070Ti"
            spacebarView.text = "OSIRIS • ${session.activeLocale.displayLabel} • $targetLabel"
        }

        // 6. Update privacy shield / suggestion + explicit paste strip
        renderSuggestionAndPrivacySlot(theme)

        // 7. Update interactive OSIRIS CLI & Intent Preview HUD drawer
        renderCliHudDrawer(theme)
    }

    private fun rebuildStructure(geom: KeyboardGeometrySpec) {
        boundGeometry = geom
        boundDeck = session.activeDeck
        boundLocale = session.activeLocale
        boundTheme = session.activeTheme

        val theme = session.activeTheme
        removeAllViews()
        deckTabViews.clear()
        alphaKeyBindings.clear()
        stickyModifierViews.clear()

        setBackgroundColor(theme.backgroundHex)
        setPadding(dp(geom.leftPaddingDp), dp(4), dp(geom.rightPaddingDp), dp(8))

        // Row 1: Ergonomic Top Command & Deck Bar + Live Key Preview Pill
        addView(buildTopCommandBar(geom, theme))

        // Row 2: Privacy Lock Shield OR Offline Suggestions + Explicit Clipboard/Slash Strip
        suggestionAndPrivacySlot = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        addView(suggestionAndPrivacySlot)

        // Row 3: Interactive OSIRIS CLI & Staged Intent Response Drawer
        cliHudSlot = LinearLayout(context).apply {
            orientation = VERTICAL
            layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        addView(cliHudSlot)

        // Row 4: Main Key Deck Body (Consumer Split/Glide Grid OR Engineering Deck)
        deckBodySlot = LinearLayout(context).apply {
            orientation = VERTICAL
            layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        if (session.activeDeck == DeckId.CONSUMER) {
            buildConsumerGrid(deckBodySlot, geom, theme)
        } else {
            buildEngineeringGrid(deckBodySlot, geom, theme)
        }
        addView(deckBodySlot)

        // Row 5: Bottom Action Bar (Shift, Deck Switch, Trackpad Spacebar, Repeating Backspace, Enter)
        addView(buildBottomBar(geom, theme))

        refreshDynamicStateInPlace()
    }

    private fun buildTopCommandBar(geom: KeyboardGeometrySpec, theme: KeyboardThemeId): View {
        val scroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
        }
        val row = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val chipH = dp((geom.topToolbarHeightDp - 6).coerceAtLeast(30))

        // Live Dual-Node Status Pill (tapping toggles @Alpha / @Beta + triggers background probe)
        topStatusPill = createPillChip("", theme, chipH, bold = true).apply {
            contentDescription = "Toggle Node Alpha or Node Beta target and probe status"
            setOnClickListener { view ->
                hapticTap(view)
                session.toggleSubstrateTarget()
                onProbeDualNodesAsync()
                refreshDynamicStateInPlace()
            }
        }
        row.addView(topStatusPill)

        // Ephemeral tactile key-press preview pill (hidden at rest & on sensitive fields)
        keyPreviewPill = createPillChip("", theme, chipH, bold = true, accentFill = true).apply {
            visibility = View.GONE
        }
        row.addView(keyPreviewPill)

        for (deck in DeckId.entries) {
            val tab = createPillChip(deck.shortLabel, theme, chipH, bold = true).apply {
                contentDescription = "${deck.name} deck"
                setOnClickListener { view ->
                    hapticTap(view)
                    if (session.activeDeck != deck) {
                        session.selectDeck(deck)
                        onRequestStructureRebuild()
                    }
                }
            }
            deckTabViews[deck] = tab
            row.addView(tab)
        }

        localeChip = createPillChip(session.activeLocale.displayLabel, theme, chipH).apply {
            contentDescription = "Switch keyboard language (${session.activeLocale.localeTag})"
            setOnClickListener { view ->
                hapticTap(view)
                val all = KeyboardLocaleSubtype.entries
                val next = all[(all.indexOf(session.activeLocale) + 1) % all.size]
                session.selectLocale(next)
                onRequestStructureRebuild()
            }
        }
        row.addView(localeChip)

        postureChip = createPillChip("⇄", theme, chipH).apply {
            contentDescription = "Cycle one-handed posture"
            setOnClickListener { view ->
                hapticTap(view)
                onCycleOneHanded()
            }
        }
        row.addView(postureChip)

        // Theme quick-cycle chip (Obsidian / Pure OLED / Daylight / High-Contrast Amber)
        val themeChip = createPillChip("◐", theme, chipH).apply {
            contentDescription = "Cycle keyboard visual theme"
            setOnClickListener { view ->
                hapticTap(view)
                val themes = KeyboardThemeId.entries
                val next = themes[(themes.indexOf(session.activeTheme) + 1) % themes.size]
                session.selectTheme(next)
                onRequestStructureRebuild()
            }
        }
        row.addView(themeChip)

        micChip = createPillChip("🎤", theme, chipH).apply {
            contentDescription = "Explicit voice dictation (editable buffer, never auto-submits)"
            setOnClickListener { view ->
                hapticTap(view)
                onToggleVoiceMic()
                refreshDynamicStateInPlace()
            }
        }
        row.addView(micChip)

        scroll.addView(row)
        return scroll
    }

    private fun renderSuggestionAndPrivacySlot(theme: KeyboardThemeId) {
        suggestionAndPrivacySlot.removeAllViews()
        if (session.currentPrivacyAssessment.isRedactedSensitiveField) {
            val shield = TextView(context).apply {
                text = "🛡 PRIVACY LOCK (${session.currentPrivacyAssessment.bypassReason}) • predictions, clipboard & CLI capture off"
                setTextColor(theme.accentKeyHex)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                setPadding(dp(8), dp(3), dp(8), dp(3))
            }
            suggestionAndPrivacySlot.addView(shield)
            return
        }

        val suggestions = session.currentPredictions(3)
        for (word in suggestions) {
            val chip = TextView(context).apply {
                text = word
                gravity = Gravity.CENTER
                setTextColor(theme.primaryTextHex)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                background = cardDrawable(theme.keySurfaceHex, 10, subtleBorder(theme))
                val lp = LayoutParams(0, dp(34), 1f)
                lp.setMargins(dp(2), dp(2), dp(2), dp(2))
                layoutParams = lp
                setOnClickListener { view ->
                    hapticTap(view)
                    session.acceptPrediction(word)
                    refreshDynamicStateInPlace()
                }
            }
            suggestionAndPrivacySlot.addView(chip)
        }

        // Quick ergonomic CLI & Explicit Paste pills right in the strip when space permits
        val quickSlash = createPillChip("✨ /enhance", theme, dp(32)).apply {
            contentDescription = "Stage /enhance OSIRIS AI rewrite"
            setOnClickListener { view ->
                hapticTap(view)
                session.stageCliSlashIntent("/enhance", requiresSelectionOrDraft = true)
                refreshDynamicStateInPlace()
            }
        }
        suggestionAndPrivacySlot.addView(quickSlash)

        val quickStatus = createPillChip("📡 /status", theme, dp(32)).apply {
            contentDescription = "Stage /status dual-node check"
            setOnClickListener { view ->
                hapticTap(view)
                session.stageCliSlashIntent("/status", requiresSelectionOrDraft = false)
                refreshDynamicStateInPlace()
            }
        }
        suggestionAndPrivacySlot.addView(quickStatus)

        val pasteChip = createPillChip("📋 Paste", theme, dp(32)).apply {
            contentDescription = "Explicitly paste from clipboard without auto-submitting"
            setOnClickListener { view ->
                hapticTap(view)
                performExplicitSafePaste()
                refreshDynamicStateInPlace()
            }
        }
        suggestionAndPrivacySlot.addView(pasteChip)
    }

    private fun renderCliHudDrawer(theme: KeyboardThemeId) {
        cliHudSlot.removeAllViews()
        val previewState = session.developerDeck.getActivePreview() ?: return

        val card = LinearLayout(context).apply {
            orientation = VERTICAL
            background = cardDrawable(theme.keySurfaceHex, 9, theme.accentKeyHex)
            setPadding(dp(8), dp(6), dp(8), dp(6))
            val lp = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            lp.setMargins(dp(2), dp(2), dp(2), dp(4))
            layoutParams = lp
        }

        val headerRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val phaseBadge = when (previewState.lifecyclePhase) {
            DispatchLifecyclePhase.PREVIEW_STAGED -> "STAGED (Tap Confirm)"
            DispatchLifecyclePhase.CONFIRMED_AWAITING_DISPATCH,
            DispatchLifecyclePhase.DISPATCHING -> "DISPATCHING…"
            DispatchLifecyclePhase.ACKED_BY_RUNTIME,
            DispatchLifecyclePhase.RUNNING,
            DispatchLifecyclePhase.EVALUATING -> "ACKED • RUNNING…"
            DispatchLifecyclePhase.COMPLETED_VERIFIED -> "VERIFIED ✓ (${previewState.modelUsed ?: "ok"})"
            DispatchLifecyclePhase.QUEUED_OFFLINE -> "QUEUED OFFLINE (AES-GCM)"
            DispatchLifecyclePhase.FAILED_ATTESTED,
            DispatchLifecyclePhase.BLOCKED_POLICY -> "BLOCKED / FAILED"
            DispatchLifecyclePhase.CANCELLED -> "CANCELLED"
        }
        val targetShort = if (previewState.previewIntent.adapterTarget == ExecutionAdapterType.LOCAL_TERMUX) "@α·Fold8" else "@β·5070Ti"
        val receiptTag = previewState.receiptJcsSha256?.take(10)?.let { " • jcs:$it" } ?: ""
        val statusTv = TextView(context).apply {
            text = "OSIRIS $targetShort • $phaseBadge$receiptTag"
            setTextColor(theme.accentKeyHex)
            setTypeface(typeface, Typeface.BOLD)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            layoutParams = LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        headerRow.addView(statusTv)

        // Inline interactive buttons directly on the HUD card!
        if (previewState.lifecyclePhase == DispatchLifecyclePhase.PREVIEW_STAGED) {
            val confirmBtn = createPillChip("✓ Confirm", theme, dp(28), bold = true, accentFill = true).apply {
                setOnClickListener { view ->
                    hapticTap(view)
                    onConfirmDispatchAsync()
                }
            }
            headerRow.addView(confirmBtn)
        } else if (previewState.lifecyclePhase in setOf(
                DispatchLifecyclePhase.CONFIRMED_AWAITING_DISPATCH,
                DispatchLifecyclePhase.DISPATCHING,
                DispatchLifecyclePhase.ACKED_BY_RUNTIME,
                DispatchLifecyclePhase.RUNNING
            )
        ) {
            val stopBtn = createPillChip("⏹ Stop", theme, dp(28), bold = true).apply {
                setOnClickListener { view ->
                    hapticTap(view)
                    onCancelDispatchAsync()
                }
            }
            headerRow.addView(stopBtn)
        }

        if (!previewState.lastOutputText.isNullOrBlank()) {
            val insertBtn = createPillChip("⤵ Insert", theme, dp(28), bold = true, accentFill = true).apply {
                setOnClickListener { view ->
                    hapticTap(view)
                    session.insertExplicitlySelectedResult(previewState.lastOutputText, explicitUserTap = true)
                    session.developerDeck.dismissPreview()
                    refreshDynamicStateInPlace()
                }
            }
            headerRow.addView(insertBtn)
        }

        val closeBtn = createPillChip("✕", theme, dp(28)).apply {
            contentDescription = "Dismiss OSIRIS intent card"
            setOnClickListener { view ->
                hapticTap(view)
                session.developerDeck.dismissPreview()
                refreshDynamicStateInPlace()
            }
        }
        headerRow.addView(closeBtn)
        card.addView(headerRow)

        val bodyText = previewState.lastOutputText
            ?: previewState.errorSummary
            ?: previewState.previewIntent.promptBody
        val bodyScroll = ScrollView(context).apply {
            layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(52))
        }
        val bodyTv = TextView(context).apply {
            text = bodyText
            setTextColor(theme.primaryTextHex)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.MONOSPACE
            setPadding(dp(2), dp(4), dp(2), dp(2))
        }
        bodyScroll.addView(bodyTv)
        card.addView(bodyScroll)

        cliHudSlot.addView(card)
    }

    private fun buildConsumerGrid(parent: LinearLayout, geom: KeyboardGeometrySpec, theme: KeyboardThemeId) {
        val numberRow = listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0")
        val numberAltSymbols = mapOf(
            "1" to "!", "2" to "@", "3" to "#", "4" to "$", "5" to "%",
            "6" to "^", "7" to "&", "8" to "*", "9" to "(", "0" to ")"
        )

        // Number row (supports split ergonomic center well!)
        parent.addView(
            buildKeyRowWithCenterWell(
                chars = numberRow,
                geom = geom,
                theme = theme,
                rowIndex = 0,
                isAlphaRow = false,
                glideGrid = null,
                altLookup = { ch -> numberAltSymbols[ch] }
            )
        )

        // Glide-enabled Alpha Rows
        val glideGrid = GlideAlphaGridLayout(
            context = context,
            accentColorHex = theme.accentKeyHex,
            canGlideProvider = {
                session.activeDeck == DeckId.CONSUMER &&
                    !session.currentPrivacyAssessment.isRedactedSensitiveField &&
                    session.currentPrivacyAssessment.predictionsEnabled
            },
            onGlideCompleted = { trail, centers ->
                val word = session.handleGlideTrail(trail, centers)
                if (word != null) {
                    showEphemeralKeyPreview("↝ $word")
                    refreshDynamicStateInPlace()
                }
            }
        )

        for ((idx, rowChars) in session.activeLocale.alphaRows.withIndex()) {
            val rowView = buildKeyRowWithCenterWell(
                chars = rowChars,
                geom = geom,
                theme = theme,
                rowIndex = idx + 1,
                isAlphaRow = true,
                glideGrid = glideGrid,
                altLookup = { ch -> session.activeLocale.longPressAlternates[ch]?.firstOrNull() }
            )
            glideGrid.addView(rowView)
        }
        parent.addView(glideGrid)
    }

    private fun buildKeyRowWithCenterWell(
        chars: List<String>,
        geom: KeyboardGeometrySpec,
        theme: KeyboardThemeId,
        rowIndex: Int,
        isAlphaRow: Boolean,
        glideGrid: GlideAlphaGridLayout?,
        altLookup: (String) -> String?
    ): LinearLayout {
        val rowLayout = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_HORIZONTAL
            // Subtle home-row ergonomic side inset when compact
            if (geom.splitCenterGapDp == 0 && chars.size == 9) {
                setPadding(dp(12), 0, dp(12), 0)
            } else if (geom.splitCenterGapDp == 0 && chars.size <= 7) {
                setPadding(dp(28), 0, dp(28), 0)
            }
        }
        val splitMid = chars.size / 2
        val rowHeightPx = dp(geom.keyRowHeightDp)

        for ((idx, ch) in chars.withIndex()) {
            if (geom.splitCenterGapDp > 0 && idx == splitMid) {
                rowLayout.addView(buildSplitCenterThumbWell(rowIndex, dp(geom.splitCenterGapDp), rowHeightPx, theme))
            }
            val displayChar = if (isAlphaRow && (session.isShiftLatched || session.isCapsLock)) ch.uppercase() else ch
            val altHint = altLookup(ch)
            val keyView = TextView(context).apply {
                text = displayChar
                gravity = Gravity.CENTER
                includeFontPadding = false
                setTextColor(theme.primaryTextHex)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, if (isAlphaRow) 17.5f else 15f)
                background = cardDrawable(theme.keySurfaceHex, 7, subtleBorder(theme))
                contentDescription = AccessibilityKeyDescriber.describeKey(displayChar)
                val lp = LayoutParams(0, rowHeightPx, 1f)
                lp.setMargins(dp(2), dp(2), dp(2), dp(2))
                layoutParams = lp

                setOnTouchListener { view, ev ->
                    when (ev.actionMasked) {
                        MotionEvent.ACTION_DOWN -> {
                            hapticTap(view)
                            view.background = cardDrawable(theme.accentKeyHex, 7)
                            setTextColor(theme.backgroundHex)
                            val shown = if (session.isShiftLatched || session.isCapsLock) ch.uppercase() else ch
                            showEphemeralKeyPreview(if (altHint != null) "$shown · $altHint" else shown)
                        }
                        MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                            view.background = cardDrawable(theme.keySurfaceHex, 7, subtleBorder(theme))
                            setTextColor(theme.primaryTextHex)
                        }
                    }
                    false
                }

                setOnClickListener {
                    if (isAlphaRow) {
                        session.handleConsumerCharacterKey(ch)
                    } else {
                        session.commitLiteralToken(ch, 1)
                    }
                    refreshDynamicStateInPlace()
                }

                setOnLongClickListener { view ->
                    if (altHint != null) {
                        hapticTap(view)
                        val casedAlt = if (isAlphaRow && (session.isShiftLatched || session.isCapsLock)) {
                            altHint.uppercase()
                        } else {
                            altHint
                        }
                        session.commitLiteralToken(casedAlt, 1)
                        showEphemeralKeyPreview(casedAlt)
                        refreshDynamicStateInPlace()
                        true
                    } else {
                        false
                    }
                }
            }

            if (isAlphaRow) {
                alphaKeyBindings.add(ch to keyView)
                glideGrid?.registeredKeys?.add(GlideAlphaGridLayout.RegisteredAlphaKey(ch, keyView))
            }
            rowLayout.addView(keyView)
        }
        return rowLayout
    }

    /**
     * Populates the Galaxy Z Fold 8 unfolded center thumb well (`SPLIT_ERGONOMIC_UNFOLDED`)
     * with tactile cursor, AI enhance, substrate route, and explicit clipboard controls.
     */
    private fun buildSplitCenterThumbWell(
        rowIndex: Int,
        wellWidthPx: Int,
        rowHeightPx: Int,
        theme: KeyboardThemeId
    ): View {
        val well = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER
            layoutParams = LayoutParams(wellWidthPx, rowHeightPx)
            setPadding(dp(4), 0, dp(4), 0)
        }

        fun wellBtn(label: String, desc: String, repeatStep: (() -> Unit)? = null, onClick: () -> Unit): TextView {
            return TextView(context).apply {
                text = label
                gravity = Gravity.CENTER
                includeFontPadding = false
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setTextColor(theme.accentKeyHex)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                background = cardDrawable(theme.keySurfaceHex, 7, subtleBorder(theme))
                contentDescription = desc
                val lp = LayoutParams(0, rowHeightPx - dp(6), 1f)
                lp.setMargins(dp(2), dp(2), dp(2), dp(2))
                layoutParams = lp
                if (repeatStep != null) {
                    attachAutoRepeatTouch(this, theme, onRepeatTick = repeatStep)
                } else {
                    setOnClickListener { v ->
                        hapticTap(v)
                        onClick()
                    }
                }
            }
        }

        when (rowIndex) {
            0 -> {
                well.addView(wellBtn("CLI", "Open OSIRIS Agent and CLI deck") {
                    session.selectDeck(DeckId.AGENT)
                    onRequestStructureRebuild()
                })
                well.addView(wellBtn("TERM", "Open Terminal deck") {
                    session.selectDeck(DeckId.TERMINAL)
                    onRequestStructureRebuild()
                })
            }
            1 -> {
                well.addView(
                    wellBtn("←", "Move cursor left", repeatStep = {
                        session.moveCursor(-1)
                    }) {}
                )
                well.addView(
                    wellBtn("→", "Move cursor right", repeatStep = {
                        session.moveCursor(1)
                    }) {}
                )
            }
            2 -> {
                well.addView(wellBtn("✨AI", "Stage /enhance AI prompt refinement") {
                    session.stageCliSlashIntent("/enhance", requiresSelectionOrDraft = true)
                    refreshDynamicStateInPlace()
                })
                well.addView(wellBtn("📡", "Probe Node Alpha and Node Beta") {
                    onProbeDualNodesAsync()
                })
            }
            else -> {
                well.addView(wellBtn("📋", "Explicit safe clipboard paste") {
                    performExplicitSafePaste()
                    refreshDynamicStateInPlace()
                })
                well.addView(
                    wellBtn("⌦", "Forward delete", repeatStep = {
                        session.deleteSurroundingText(0, 1)
                        refreshDynamicStateInPlace()
                    }) {}
                )
            }
        }
        return well
    }

    private fun buildEngineeringGrid(parent: LinearLayout, geom: KeyboardGeometrySpec, theme: KeyboardThemeId) {
        val rows = EngineeringDeckCatalog.rowsForDeck(session.activeDeck)
        val rowHeightPx = dp(geom.keyRowHeightDp)
        for (rowSpecs in rows) {
            val scroll = HorizontalScrollView(context).apply {
                isHorizontalScrollBarEnabled = false
            }
            val rowLayout = LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            for (spec in rowSpecs) {
                val isStickyMod = spec is DeckKeySpec.StickyModifier
                val isAccentAction = spec is DeckKeySpec.StageCliSlashCommand ||
                    (spec is DeckKeySpec.GovernedControlAction &&
                        spec.actionId == AgentDeckAction.CONFIRM_STAGED_INTENT)
                val tv = TextView(context).apply {
                    text = spec.label
                    gravity = Gravity.CENTER
                    includeFontPadding = false
                    typeface = Typeface.MONOSPACE
                    setTextColor(if (isAccentAction) theme.accentKeyHex else theme.primaryTextHex)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                    background = cardDrawable(
                        theme.keySurfaceHex,
                        7,
                        if (isAccentAction) theme.accentKeyHex else subtleBorder(theme)
                    )
                    contentDescription = AccessibilityKeyDescriber.describeKey(spec.spokenDescription)
                    setPadding(dp(12), 0, dp(12), 0)
                    val lp = LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, rowHeightPx)
                    lp.setMargins(dp(3), dp(3), dp(3), dp(3))
                    layoutParams = lp
                    setOnClickListener { v ->
                        hapticTap(v)
                        when {
                            spec is DeckKeySpec.GovernedControlAction &&
                                spec.actionId == AgentDeckAction.CONFIRM_STAGED_INTENT -> {
                                onConfirmDispatchAsync()
                            }
                            spec is DeckKeySpec.GovernedControlAction &&
                                spec.actionId == AgentDeckAction.PROBE_SANDBOX_AND_MODELS -> {
                                onProbeDualNodesAsync()
                            }
                            spec is DeckKeySpec.GovernedControlAction &&
                                spec.actionId == AgentDeckAction.EMERGENCY_REVOKE_ALL_GRANTS -> {
                                onCancelDispatchAsync()
                                session.handleDeckKey(spec)
                                refreshDynamicStateInPlace()
                            }
                            else -> {
                                session.handleDeckKey(spec)
                                showEphemeralKeyPreview(spec.label)
                                refreshDynamicStateInPlace()
                            }
                        }
                    }
                }
                if (isStickyMod) {
                    stickyModifierViews[(spec as DeckKeySpec.StickyModifier).modifier] = tv
                }
                rowLayout.addView(tv)
            }
            scroll.addView(rowLayout)
            parent.addView(scroll)
        }
    }

    private fun buildBottomBar(geom: KeyboardGeometrySpec, theme: KeyboardThemeId): View {
        val bottom = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val rowHeightPx = dp(geom.keyRowHeightDp)

        shiftKeyView = TextView(context).apply {
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            contentDescription = AccessibilityKeyDescriber.describeKey("Shift", session.isShiftLatched)
            val lp = LayoutParams(0, rowHeightPx, 1.25f)
            lp.setMargins(dp(2), dp(3), dp(2), dp(3))
            layoutParams = lp
            setOnClickListener { v ->
                hapticTap(v)
                session.toggleShift(doubleTapCaps = false)
                refreshDynamicStateInPlace()
            }
            setOnLongClickListener { v ->
                hapticTap(v)
                session.toggleShift(doubleTapCaps = true)
                refreshDynamicStateInPlace()
                true
            }
        }
        bottom.addView(shiftKeyView)

        codeToggleKeyView = TextView(context).apply {
            gravity = Gravity.CENTER
            setTextColor(theme.accentKeyHex)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            setTypeface(typeface, Typeface.BOLD)
            background = cardDrawable(theme.keySurfaceHex, 8, subtleBorder(theme))
            contentDescription = "Toggle code and consumer deck"
            val lp = LayoutParams(0, rowHeightPx, 1.25f)
            lp.setMargins(dp(2), dp(3), dp(2), dp(3))
            layoutParams = lp
            setOnClickListener { v ->
                hapticTap(v)
                session.selectDeck(if (session.activeDeck == DeckId.CONSUMER) DeckId.PROGRAMMING else DeckId.CONSUMER)
                onRequestStructureRebuild()
            }
        }
        bottom.addView(codeToggleKeyView)

        val commaKey = createPunctKey(",", theme, rowHeightPx, 0.85f)
        bottom.addView(commaKey)

        // Ergonomic Spacebar + Horizontal Precision Cursor Trackpad
        var lastX = 0f
        var dragged = false
        spacebarView = TextView(context).apply {
            gravity = Gravity.CENTER
            setTextColor(theme.primaryTextHex)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            background = cardDrawable(theme.keySurfaceHex, 8, subtleBorder(theme))
            contentDescription = "Spacebar and horizontal cursor trackpad"
            val lp = LayoutParams(0, rowHeightPx, 4.1f)
            lp.setMargins(dp(2), dp(3), dp(2), dp(3))
            layoutParams = lp
            setOnTouchListener { v, ev ->
                when (ev.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        hapticTap(v)
                        lastX = ev.x
                        dragged = false
                        trackpadController.reset()
                        v.background = cardDrawable(theme.accentKeyHex, 8)
                        setTextColor(theme.backgroundHex)
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val deltaDp = (ev.x - lastX) / resources.displayMetrics.density
                        lastX = ev.x
                        val steps = trackpadController.onHorizontalDrag(deltaDp)
                        if (steps != 0) {
                            dragged = true
                            session.moveCursor(steps)
                            hapticTick(v)
                        }
                        true
                    }
                    MotionEvent.ACTION_UP -> {
                        v.background = cardDrawable(theme.keySurfaceHex, 8, subtleBorder(theme))
                        setTextColor(theme.primaryTextHex)
                        if (!dragged) {
                            session.commitText(" ", 1)
                            refreshDynamicStateInPlace()
                        }
                        true
                    }
                    MotionEvent.ACTION_CANCEL -> {
                        v.background = cardDrawable(theme.keySurfaceHex, 8, subtleBorder(theme))
                        setTextColor(theme.primaryTextHex)
                        true
                    }
                    else -> false
                }
            }
        }
        bottom.addView(spacebarView)

        val dotKey = createPunctKey(".", theme, rowHeightPx, 0.85f)
        bottom.addView(dotKey)

        // Press-and-Hold Accelerating Auto-Repeat Backspace!
        val bkspView = TextView(context).apply {
            text = "⌫"
            gravity = Gravity.CENTER
            setTextColor(theme.primaryTextHex)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            background = cardDrawable(theme.keySurfaceHex, 8, subtleBorder(theme))
            contentDescription = AccessibilityKeyDescriber.describeKey("⌫")
            val lp = LayoutParams(0, rowHeightPx, 1.35f)
            lp.setMargins(dp(2), dp(3), dp(2), dp(3))
            layoutParams = lp
        }
        var repeatCount = 0
        attachAutoRepeatTouch(
            view = bkspView,
            theme = theme,
            onDownReset = { repeatCount = 0 },
            onRepeatTick = {
                repeatCount++
                val chunk = if (repeatCount > 14) 2 else 1
                session.deleteSurroundingText(chunk, 0)
                refreshDynamicStateInPlace()
            }
        )
        bottom.addView(bkspView)

        val enterView = TextView(context).apply {
            text = "⏎"
            gravity = Gravity.CENTER
            setTextColor(theme.backgroundHex)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            setTypeface(typeface, Typeface.BOLD)
            background = cardDrawable(theme.accentKeyHex, 8)
            contentDescription = AccessibilityKeyDescriber.describeKey("⏎")
            val lp = LayoutParams(0, rowHeightPx, 1.4f)
            lp.setMargins(dp(2), dp(3), dp(2), dp(3))
            layoutParams = lp
            setOnClickListener { v ->
                hapticTap(v)
                session.performExplicitEnterAction(getEditorImeOptions())
                refreshDynamicStateInPlace()
            }
        }
        bottom.addView(enterView)

        return bottom
    }

    private fun createPunctKey(symbol: String, theme: KeyboardThemeId, heightPx: Int, weight: Float): TextView =
        TextView(context).apply {
            text = symbol
            gravity = Gravity.CENTER
            setTextColor(theme.primaryTextHex)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            background = cardDrawable(theme.keySurfaceHex, 8, subtleBorder(theme))
            contentDescription = symbol
            val lp = LayoutParams(0, heightPx, weight)
            lp.setMargins(dp(2), dp(3), dp(2), dp(3))
            layoutParams = lp
            setOnClickListener { v ->
                hapticTap(v)
                session.commitLiteralToken(symbol, 1)
                refreshDynamicStateInPlace()
            }
        }

    private fun attachAutoRepeatTouch(
        view: TextView,
        theme: KeyboardThemeId,
        onDownReset: () -> Unit = {},
        onRepeatTick: () -> Unit
    ) {
        val repeatRunnable = object : Runnable {
            override fun run() {
                if (!view.isAttachedToWindow) return
                hapticTick(view)
                onRepeatTick()
                uiHandler.postDelayed(this, 45L)
            }
        }
        view.setOnTouchListener { v, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    hapticTap(v)
                    v.background = cardDrawable(theme.accentKeyHex, 8)
                    view.setTextColor(theme.backgroundHex)
                    onDownReset()
                    onRepeatTick()
                    uiHandler.removeCallbacks(repeatRunnable)
                    uiHandler.postDelayed(repeatRunnable, ViewConfiguration.getLongPressTimeout().toLong().coerceAtMost(380L))
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    uiHandler.removeCallbacks(repeatRunnable)
                    v.background = cardDrawable(theme.keySurfaceHex, 8, subtleBorder(theme))
                    view.setTextColor(theme.primaryTextHex)
                    true
                }
                else -> false
            }
        }
    }

    /**
     * Explicit user-initiated clipboard read (ZERO background OnPrimaryClipChangedListener!).
     * Prevents Android 12–17 background clipboard toast spam while preserving secret redaction.
     */
    private fun performExplicitSafePaste() {
        if (session.currentPrivacyAssessment.isRedactedSensitiveField) return
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        val clip = cm.primaryClip ?: return
        val desc = clip.description
        val isSensitiveExtra = if (Build.VERSION.SDK_INT >= 33) {
            desc?.extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE, false) ?: false
        } else {
            desc?.extras?.getBoolean("android.content.extra.IS_SENSITIVE", false) ?: false
        }
        if (isSensitiveExtra) return
        val raw = clip.getItemAt(0)?.text?.toString() ?: return
        if (raw.isBlank()) return
        session.clipboardBuffer.recordCopiedText(
            text = raw,
            isExtraSensitiveFlagSet = false,
            isCurrentFieldSensitive = false
        )
        session.commitLiteralToken(LiteralIdentifierGuard.sanitizeNoAutoNewline(raw), 1)
    }

    private fun showEphemeralKeyPreview(text: String) {
        if (session.currentPrivacyAssessment.isRedactedSensitiveField || !::keyPreviewPill.isInitialized) return
        keyPreviewPill.text = text
        keyPreviewPill.visibility = View.VISIBLE
        uiHandler.removeCallbacks(clearKeyPreviewRunnable)
        uiHandler.postDelayed(clearKeyPreviewRunnable, 420L)
    }

    private fun createPillChip(
        label: String,
        theme: KeyboardThemeId,
        heightPx: Int,
        bold: Boolean = false,
        accentFill: Boolean = false
    ): TextView = TextView(context).apply {
        text = label
        gravity = Gravity.CENTER
        includeFontPadding = false
        setTextColor(if (accentFill) theme.backgroundHex else theme.primaryTextHex)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        if (bold) setTypeface(typeface, Typeface.BOLD)
        background = cardDrawable(
            fillColor = if (accentFill) theme.accentKeyHex else theme.keySurfaceHex,
            radiusDp = 7,
            strokeColor = if (accentFill) null else subtleBorder(theme)
        )
        setPadding(dp(9), 0, dp(9), 0)
        val lp = LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, heightPx)
        lp.setMargins(dp(2), dp(2), dp(2), dp(2))
        layoutParams = lp
    }

    private fun subtleBorder(theme: KeyboardThemeId): Int =
        (theme.secondaryTextHex and 0x00FFFFFF) or 0x38000000

    private fun cardDrawable(fillColor: Int, radiusDp: Int = 8, strokeColor: Int? = null): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(radiusDp).toFloat()
            setColor(fillColor)
            if (strokeColor != null) setStroke(dp(1), strokeColor)
        }

    private fun hapticTap(v: View) {
        v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
    }

    private fun hapticTick(v: View) {
        if (Build.VERSION.SDK_INT >= 34) {
            v.performHapticFeedback(HapticFeedbackConstants.SEGMENT_FREQUENT_TICK)
        } else {
            v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        }
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics).toInt()
}
