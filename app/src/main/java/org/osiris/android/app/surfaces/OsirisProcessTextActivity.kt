package org.osiris.android.app.surfaces

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import org.osiris.android.app.broker.OsirisBrokerRuntime
import org.osiris.android.app.theme.OSIRISAndroidTheme
import org.osiris.android.keyboard.context.EnhancePreset
import org.osiris.android.keyboard.layers.ClaimsLensSys024
import org.osiris.android.keyboard.settings.KeyboardPreferencesStore
import org.osiris.android.keyboard.settings.SubstrateRouteMode
import org.osiris.android.sdk.BrokerEnhanceRequest
import org.osiris.android.sdk.BrokerEnhanceResult

/**
 * Wave 2 (`N-05`, "OSIRIS Enhance everywhere"):
 * Foreground `android.intent.action.PROCESS_TEXT` Activity that surfaces **"OSIRIS Enhance"**
 * and **"OSIRIS Check Claims"** directly in the Android floating text-selection toolbar inside
 * Samsung Keyboard, Gboard, LinkedIn, Perplexity, Gemini, and Chrome!
 *
 * Also sidesteps ML Kit GenAI `BACKGROUND_USE_BLOCKED` because this runs as a visible foreground Activity.
 */
class OsirisProcessTextActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val sourceText = intent?.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)?.toString().orEmpty()
        val isReadOnly = intent?.getBooleanExtra(Intent.EXTRA_PROCESS_TEXT_READONLY, false) ?: true
        val launchedAsClaimsCheck = intent?.component?.className?.endsWith("CheckClaimsAlias") == true

        val broker = OsirisBrokerRuntime.getOrCreate(applicationContext)
        val prefs = KeyboardPreferencesStore.ensureLoaded(applicationContext)

        setContent {
            OSIRISAndroidTheme {
                ProcessTextReviewSheet(
                    initialText = sourceText,
                    isReadOnly = isReadOnly,
                    claimsCheckOnlyDefault = launchedAsClaimsCheck,
                    onRunEnhance = { preset ->
                        val preferBeta = prefs.substrateRouteMode == SubstrateRouteMode.BETA_5070TI &&
                            prefs.betaPinnedPubkeyEd25519B64.isNotBlank()
                        broker.enhance(
                            BrokerEnhanceRequest(
                                rawDraftOrPrompt = sourceText,
                                presetWireId = preset.wireId,
                                scopeWireId = "selected_span",
                                preferBetaTunnel = preferBeta,
                                forceAlphaOnly = prefs.substrateRouteMode == SubstrateRouteMode.ALPHA_LOCAL,
                                allowUnpinnedBetaPerRequest = prefs.allowUnpinnedBetaPerRequest,
                                isForegroundActivity = true,
                                targetPackage = callingPackage ?: packageName,
                                cursorSelection = "ACTION_PROCESS_TEXT",
                                isRedactedSensitiveField = false
                            )
                        )
                    },
                    onReplaceSelection = { reviewed ->
                        if (!isReadOnly && reviewed.isNotBlank()) {
                            val reply = Intent().putExtra(Intent.EXTRA_PROCESS_TEXT, reviewed)
                            setResult(Activity.RESULT_OK, reply)
                            finish()
                        }
                    },
                    onCopyText = { textToCopy ->
                        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        cm?.setPrimaryClip(ClipData.newPlainText("OSIRIS Grounded Text", textToCopy))
                    },
                    onDismiss = {
                        setResult(Activity.RESULT_CANCELED)
                        finish()
                    }
                )
            }
        }
    }
}

@Composable
private fun ProcessTextReviewSheet(
    initialText: String,
    isReadOnly: Boolean,
    claimsCheckOnlyDefault: Boolean,
    onRunEnhance: suspend (EnhancePreset) -> BrokerEnhanceResult,
    onReplaceSelection: (String) -> Unit,
    onCopyText: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val claimsScan = remember(initialText) { ClaimsLensSys024.scanLiveDraft(initialText) }
    var selectedPreset by remember { mutableStateOf(EnhancePreset.OUTREACH_EXEC) }
    var isRunning by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<BrokerEnhanceResult?>(null) }

    LaunchedEffect(initialText, claimsCheckOnlyDefault) {
        if (!claimsCheckOnlyDefault && initialText.isNotBlank()) {
            isRunning = true
            result = onRunEnhance(selectedPreset)
            isRunning = false
        }
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(16.dp),
        shape = RoundedCornerShape(16.dp),
        color = Color(0xFF0E1420),
        tonalElevation = 8.dp
    ) {
        Column(
            modifier = Modifier
                .padding(16.dp)
                .verticalScroll(rememberScrollState())
        ) {
            Text(
                text = if (claimsCheckOnlyDefault) "OSIRIS Claims Lens (SYS-024)" else "OSIRIS Grounded Enhance",
                color = Color(0xFF38BDF8),
                fontWeight = FontWeight.Bold,
                fontSize = 16.sp
            )
            Spacer(modifier = Modifier.height(6.dp))

            // Offline SYS-024 Claims Lens report on selection
            val lensBg = if (claimsScan.isClean) Color(0xFF06281E) else Color(0xFF332106)
            val lensFg = if (claimsScan.isClean) Color(0xFF34D399) else Color(0xFFFBBF24)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(lensBg, RoundedCornerShape(8.dp))
                    .padding(10.dp)
            ) {
                Text(
                    text = if (claimsScan.isClean) {
                        "✓ SYS-024 Claims Lens: No refuted constants or unbacked advantage claims detected"
                    } else {
                        "⚠ SYS-024 Claims Lens flagged ${claimsScan.warnings.size} item(s):"
                    },
                    color = lensFg,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold
                )
                for (w in claimsScan.warnings) {
                    Text(
                        text = "• ${w.message}",
                        color = lensFg,
                        fontSize = 11.5.sp
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                for (preset in EnhancePreset.entries) {
                    FilterChip(
                        selected = selectedPreset == preset,
                        onClick = {
                            selectedPreset = preset
                            if (initialText.isNotBlank()) {
                                scope.launch {
                                    isRunning = true
                                    result = onRunEnhance(preset)
                                    isRunning = false
                                }
                            }
                        },
                        label = { Text(preset.label, fontSize = 12.sp) }
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            val cur = result
            if (isRunning) {
                Text(
                    text = "Routing via OSIRIS Broker (${selectedPreset.label})…",
                    color = Color(0xFF94A3B8),
                    fontSize = 13.sp
                )
            } else if (cur != null) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color(0xFF161F30), RoundedCornerShape(10.dp))
                        .padding(12.dp)
                ) {
                    Text(
                        text = cur.nonEmptyStatusOrOutput(),
                        color = if (cur.succeeded) Color(0xFFF1F5F9) else Color(0xFFFBBF24),
                        fontSize = 13.5.sp
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = "${cur.provenanceBadge()} · hardware=${cur.hardware} · signer=${cur.signerLabel} · rcpt:${cur.receiptSha256.take(12)}",
                        color = Color(0xFF94A3B8),
                        fontFamily = FontFamily.Monospace,
                        fontSize = 10.5.sp
                    )
                    if (cur.droppedClaims.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = "Dropped ungrounded claim(s): ${cur.droppedClaims.joinToString(" | ")}",
                            color = Color(0xFFFBBF24),
                            fontSize = 11.sp
                        )
                    }
                    cur.warningBanner?.let { warn ->
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(text = warn, color = Color(0xFFFBBF24), fontSize = 11.sp)
                    }
                }
            } else if (claimsCheckOnlyDefault) {
                val (scrubbed, dropped) = remember(initialText) { ClaimsLensSys024.filterGroundedSentences(initialText) }
                Text(
                    text = if (dropped.isEmpty()) "Selection passes offline grounding checks." else "Grounded scrubbed preview:\n$scrubbed",
                    color = Color(0xFFE2E8F0),
                    fontSize = 13.sp
                )
            }

            Spacer(modifier = Modifier.height(14.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(onClick = onDismiss) {
                    Text("Close")
                }
                val candidateOut = result?.takeIf { it.succeeded }?.reviewedInsertText
                    ?: ClaimsLensSys024.filterGroundedSentences(initialText).first.takeIf { !claimsScan.isClean && it.isNotBlank() }
                if (!candidateOut.isNullOrBlank()) {
                    OutlinedButton(onClick = { onCopyText(candidateOut) }) {
                        Text("Copy")
                    }
                    if (!isReadOnly) {
                        Button(onClick = { onReplaceSelection(candidateOut) }) {
                            Text("Replace Selection")
                        }
                    }
                }
            }
        }
    }
}
