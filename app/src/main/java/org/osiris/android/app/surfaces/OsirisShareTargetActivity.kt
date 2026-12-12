package org.osiris.android.app.surfaces

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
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
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import org.osiris.android.keyboard.layers.FailClosedQasm3Linter
import org.osiris.android.sdk.BrokerEnhanceRequest

/**
 * Wave 2 Share Target (`ACTION_SEND`, `text/plain`, "Send to OSIRIS"):
 * Accepts shared OpenQASM 3 circuits, `dna::}{::lang` organisms, or outreach drafts into the
 * OSIRIS Broker — offering fail-closed QASM linting, Edge Bridge Bell self-test, opt-in QAL
 * simulator execution (with on-phone `osiris.evidence-receipt.v2` verification), or Grounded Enhance.
 */
class OsirisShareTargetActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val sharedText = if (intent?.action == Intent.ACTION_SEND) {
            intent.getStringExtra(Intent.EXTRA_TEXT).orEmpty()
        } else {
            ""
        }
        val broker = OsirisBrokerRuntime.getOrCreate(applicationContext)
        val looksLikeQasm = sharedText.contains("OPENQASM", ignoreCase = true) ||
            sharedText.contains("qubit[") || sharedText.contains("qreg ")

        setContent {
            OSIRISAndroidTheme {
                val scope = rememberCoroutineScope()
                val qasmLint = remember(sharedText) {
                    if (looksLikeQasm) FailClosedQasm3Linter.lint(sharedText) else null
                }
                val claimsScan = remember(sharedText) { ClaimsLensSys024.scanLiveDraft(sharedText) }
                var outputSummary by remember { mutableStateOf("") }
                var busy by remember { mutableStateOf(false) }

                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    shape = RoundedCornerShape(16.dp),
                    color = Color(0xFF0E1420)
                ) {
                    Column(
                        modifier = Modifier
                            .padding(16.dp)
                            .verticalScroll(rememberScrollState())
                    ) {
                        Text(
                            text = if (looksLikeQasm) "Send to OSIRIS · OpenQASM 3" else "Send to OSIRIS · Broker",
                            color = Color(0xFF38BDF8),
                            fontWeight = FontWeight.Bold,
                            fontSize = 16.sp
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = sharedText.take(600).ifBlank { "(empty shared text)" },
                            color = Color(0xFFCBD5E1),
                            fontFamily = if (looksLikeQasm) FontFamily.Monospace else FontFamily.Default,
                            fontSize = 12.sp,
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(Color(0xFF161F30), RoundedCornerShape(8.dp))
                                .padding(10.dp)
                        )
                        Spacer(modifier = Modifier.height(8.dp))

                        if (qasmLint != null) {
                            Text(
                                text = qasmLint.summaryBadge(),
                                color = if (qasmLint.ok) Color(0xFF34D399) else Color(0xFFFBBF24),
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        } else {
                            Text(
                                text = claimsScan.ribbonSummaryOrNull() ?: "✓ SYS-024 Claims Lens clean",
                                color = if (claimsScan.isClean) Color(0xFF34D399) else Color(0xFFFBBF24),
                                fontSize = 12.5.sp
                            )
                        }

                        if (outputSummary.isNotBlank()) {
                            Spacer(modifier = Modifier.height(10.dp))
                            Text(
                                text = outputSummary,
                                color = Color(0xFFF1F5F9),
                                fontFamily = FontFamily.Monospace,
                                fontSize = 12.sp,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(Color(0xFF161F30), RoundedCornerShape(8.dp))
                                    .padding(10.dp)
                            )
                        }

                        Spacer(modifier = Modifier.height(12.dp))

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedButton(onClick = { finish() }) {
                                Text("Close")
                            }
                            if (looksLikeQasm) {
                                Button(
                                    enabled = !busy && qasmLint?.ok == true,
                                    onClick = {
                                        scope.launch {
                                            busy = true
                                            val sim = broker.runQasmOnQalSimulator(
                                                qasmSource = sharedText,
                                                shots = 1024,
                                                seed = 42,
                                                explicitUserTap = true,
                                                isRedactedSensitiveField = false
                                            )
                                            outputSummary = if (sim.ok) {
                                                sim.formatInsertableSummary()
                                            } else {
                                                "Refused (${sim.errorCode ?: "ERROR"}): ${sim.errorSummary}"
                                            }
                                            busy = false
                                        }
                                    }
                                ) {
                                    Text(if (busy) "Simulating…" else "Run QAL Simulator (HTTPS)")
                                }
                            } else {
                                Button(
                                    enabled = !busy && sharedText.isNotBlank(),
                                    onClick = {
                                        scope.launch {
                                            busy = true
                                            val enh = broker.enhance(
                                                BrokerEnhanceRequest(
                                                    rawDraftOrPrompt = sharedText,
                                                    presetWireId = EnhancePreset.OUTREACH_EXEC.wireId,
                                                    isForegroundActivity = true,
                                                    targetPackage = packageName,
                                                    cursorSelection = "ACTION_SEND"
                                                )
                                            )
                                            outputSummary = "${enh.nonEmptyStatusOrOutput()}\n[${enh.provenanceBadge()} · rcpt:${enh.receiptSha256.take(10)}]"
                                            busy = false
                                        }
                                    }
                                ) {
                                    Text(if (busy) "Enhancing…" else "Grounded Enhance")
                                }
                            }
                            if (outputSummary.isNotBlank()) {
                                OutlinedButton(
                                    onClick = {
                                        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                        cm?.setPrimaryClip(ClipData.newPlainText("OSIRIS Output", outputSummary))
                                    }
                                ) {
                                    Text("Copy")
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
