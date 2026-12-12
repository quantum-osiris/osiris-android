package org.osiris.android.app.surfaces

import android.app.PendingIntent
import android.content.Intent
import android.service.controls.Control
import android.service.controls.ControlsProviderService
import android.service.controls.DeviceTypes
import android.service.controls.actions.ControlAction
import android.service.controls.templates.ControlButton
import android.service.controls.templates.ToggleTemplate
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.osiris.android.app.MainActivity
import org.osiris.android.app.broker.OsirisBrokerRuntime
import org.osiris.android.sdk.RouteHealthSnapshot
import java.util.concurrent.Flow
import java.util.function.Consumer

/**
 * Wave 2 Android 11+ Device Controls & One UI 9 Charging Screen Saver Provider (`BIND_CONTROLS`, S1/S15):
 * Exposes four truthful, live-sourced OSIRIS status & probe tiles (`Edge Bridge :8080`, `Alpha Local Model`,
 * `Node Beta Link`, and `IME Receipt Ledger`) without a single placeholder or fake number.
 */
class OsirisDeviceControlsService : ControlsProviderService() {

    companion object {
        const val ID_EDGE_BRIDGE = "osiris_ctrl_edge_bridge_8080"
        const val ID_ALPHA_MODEL = "osiris_ctrl_alpha_model"
        const val ID_BETA_LINK = "osiris_ctrl_beta_link_8790"
        const val ID_RECEIPT_LEDGER = "osiris_ctrl_ime_receipt_ledger"

        val ALL_CONTROL_IDS = listOf(
            ID_EDGE_BRIDGE,
            ID_ALPHA_MODEL,
            ID_BETA_LINK,
            ID_RECEIPT_LEDGER
        )
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var activeSubscriber: Flow.Subscriber<in Control>? = null

    override fun createPublisherForAllAvailable(): Flow.Publisher<Control> =
        Flow.Publisher { subscriber ->
            subscriber.onSubscribe(object : Flow.Subscription {
                override fun request(n: Long) {
                    if (n <= 0) return
                    val pi = buildMainPendingIntent()
                    for (id in ALL_CONTROL_IDS) {
                        subscriber.onNext(buildStatelessControl(id, pi))
                    }
                    subscriber.onComplete()
                }

                override fun cancel() = Unit
            })
        }

    override fun createPublisherFor(controlIds: MutableList<String>): Flow.Publisher<Control> =
        Flow.Publisher { subscriber ->
            activeSubscriber = subscriber
            subscriber.onSubscribe(object : Flow.Subscription {
                override fun request(n: Long) {
                    if (n <= 0) return
                    serviceScope.launch {
                        val health = runCatching {
                            OsirisBrokerRuntime.getOrCreate(applicationContext).probeRouteHealth(forceBetaChallenge = false)
                        }.getOrDefault(RouteHealthSnapshot())
                        val pi = buildMainPendingIntent()
                        for (id in controlIds) {
                            if (id in ALL_CONTROL_IDS) {
                                subscriber.onNext(buildStatefulControl(id, health, pi))
                            }
                        }
                    }
                }

                override fun cancel() {
                    if (activeSubscriber === subscriber) {
                        activeSubscriber = null
                    }
                }
            })
        }

    override fun performControlAction(
        controlId: String,
        action: ControlAction,
        consumer: Consumer<Int>
    ) {
        serviceScope.launch {
            val broker = OsirisBrokerRuntime.getOrCreate(applicationContext)
            val health = runCatching {
                broker.probeRouteHealth(forceBetaChallenge = controlId == ID_BETA_LINK)
            }.getOrDefault(RouteHealthSnapshot())
            consumer.accept(ControlAction.RESPONSE_OK)
            val sub = activeSubscriber
            if (sub != null && controlId in ALL_CONTROL_IDS) {
                sub.onNext(buildStatefulControl(controlId, health, buildMainPendingIntent()))
            }
        }
    }

    private fun buildMainPendingIntent(): PendingIntent {
        val launch = Intent(applicationContext, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return PendingIntent.getActivity(
            applicationContext,
            1080,
            launch,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun buildStatelessControl(id: String, pi: PendingIntent): Control {
        val (title, subtitle) = titleAndSubtitleFor(id)
        return Control.StatelessBuilder(id, pi)
            .setTitle(title)
            .setSubtitle(subtitle)
            .setStructure("dna::}{::lang")
            .setDeviceType(DeviceTypes.TYPE_GENERIC_ON_OFF)
            .build()
    }

    private fun buildStatefulControl(id: String, health: RouteHealthSnapshot, pi: PendingIntent): Control {
        val (title, subtitle) = titleAndSubtitleFor(id)
        val (isActive, statusText) = when (id) {
            ID_EDGE_BRIDGE -> {
                val txt = if (health.edgeBridgeOnline) {
                    "${health.edgeBridgeModel} · ${health.edgeBridgeLedgerRows} rows · ${health.edgeBridgeHeadHash.take(8).ifEmpty { "genesis" }}"
                } else {
                    "offline (127.0.0.1:8080)"
                }
                health.edgeBridgeOnline to txt
            }
            ID_ALPHA_MODEL -> {
                val txt = when {
                    health.aiCoreAvailable -> "Gemini Nano (AICore) + ${health.edgeBridgeModel}"
                    health.edgeBridgeModelLoaded -> "${health.edgeBridgeModel} (EDGE_MOBILE)"
                    else -> "no model loaded"
                }
                (health.aiCoreAvailable || health.edgeBridgeModelLoaded) to txt
            }
            ID_BETA_LINK -> {
                val txt = if (health.betaVerifiedOnline) {
                    "VERIFIED · ${health.betaModels.firstOrNull() ?: "GPU"}"
                } else {
                    health.betaStatusReason
                }
                health.betaVerifiedOnline to txt
            }
            else -> {
                val tip = health.lastReceiptChainTipSha256.take(10)
                val isNonGenesis = health.lastReceiptChainTipSha256.any { it != '0' }
                isNonGenesis to if (isNonGenesis) "tip $tip · SOFTWARE_ED25519" else "genesis (0 receipts)"
            }
        }

        val template = ToggleTemplate(
            "tpl_$id",
            ControlButton(isActive, "Probe")
        )
        return Control.StatefulBuilder(id, pi)
            .setTitle(title)
            .setSubtitle(subtitle)
            .setStructure("dna::}{::lang")
            .setDeviceType(DeviceTypes.TYPE_GENERIC_ON_OFF)
            .setStatus(Control.STATUS_OK)
            .setStatusText(statusText)
            .setControlTemplate(template)
            .build()
    }

    private fun titleAndSubtitleFor(id: String): Pair<String, String> = when (id) {
        ID_EDGE_BRIDGE -> "Edge Bridge :8080" to "Signed Ed25519 Ledger"
        ID_ALPHA_MODEL -> "Alpha Local Model" to "On-Device Inference"
        ID_BETA_LINK -> "Node Beta :8790" to "B10 Challenge Link"
        else -> "IME Receipt Chain" to "RFC 8785 Hash Ledger"
    }

    override fun onDestroy() {
        serviceScope.cancel()
        super.onDestroy()
    }
}
