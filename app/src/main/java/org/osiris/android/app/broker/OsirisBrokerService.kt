package org.osiris.android.app.broker

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import org.osiris.android.execution.BetaB10ChallengeClient
import org.osiris.android.execution.BetaClientRequestSigner
import org.osiris.android.execution.BrokerEd25519Crypto
import org.osiris.android.execution.EdgeBridgeSignedClient
import org.osiris.android.execution.FileBackedReceiptChainStore
import org.osiris.android.execution.HonestWrappedSoftwareEd25519Signer
import org.osiris.android.execution.NexusDispatchCoordinator
import org.osiris.android.execution.OsirisBrokerEngine
import org.osiris.android.execution.SignedBetaLoopbackPoster
import org.osiris.android.execution.training.BehavioralClipTrainer
import org.osiris.android.keyboard.broker.BrokerBinderProtocol
import org.osiris.android.keyboard.broker.LocalBrokerBinder
import org.osiris.android.keyboard.broker.ParcelAdvanceEnvelope
import org.osiris.android.keyboard.broker.ParcelCliDispatchEnvelope
import org.osiris.android.keyboard.broker.ParcelClipLearnEnvelope
import org.osiris.android.keyboard.broker.ParcelQalBenchmarksEnvelope
import org.osiris.android.keyboard.broker.ParcelQalSimEnvelope
import org.osiris.android.keyboard.settings.KeyboardPreferencesStore
import org.osiris.android.sdk.BrokerEnhanceRequest
import org.osiris.android.sdk.OsirisBrokerGateway
import java.io.File

/**
 * Process-wide singleton holder for [OsirisBrokerEngine] inside `org.osiris.android` (`:app`),
 * shared across [OsirisBrokerService], `OsirisProcessTextActivity`, `OsirisShareTargetActivity`,
 * `OsirisNodeQuickTileService`, and `OsirisDeviceControlsService`.
 */
object OsirisBrokerRuntime {
    @Volatile
    private var instance: OsirisBrokerEngine? = null

    fun getOrCreate(context: Context): OsirisBrokerEngine {
        instance?.let { return it }
        synchronized(this) {
            instance?.let { return it }
            val appCtx = context.applicationContext ?: context
            KeyboardPreferencesStore.ensureLoaded(appCtx)
            val storageCtx = appCtx.createDeviceProtectedStorageContext() ?: appCtx
            val chainStore = FileBackedReceiptChainStore(
                File(storageCtx.filesDir, "osiris_ime_receipts.jsonl")
            )
            val clientKeyPair = BrokerEd25519Crypto.loadOrCreate(
                File(storageCtx.filesDir, "keys/osiris_broker_client_ed25519.key")
            )
            val signer = HonestWrappedSoftwareEd25519Signer()
            val edgeClient = EdgeBridgeSignedClient(clientKeyPair = clientKeyPair)
            val betaRequestSigner = BetaClientRequestSigner(clientKeyPair)
            val betaClient = BetaB10ChallengeClient(requestSigner = betaRequestSigner)
            val engine = OsirisBrokerEngine(
                edgeBridgeClient = edgeClient,
                betaClient = betaClient,
                chainStore = chainStore,
                signer = signer,
                clipTrainer = BehavioralClipTrainer(
                    chainStore = chainStore,
                    signer = signer,
                    poster = SignedBetaLoopbackPoster(betaRequestSigner)
                ),
                legacyCliCoordinator = NexusDispatchCoordinator(betaRequestSigner = betaRequestSigner),
                pinnedBetaPubkeyProvider = {
                    KeyboardPreferencesStore.state.value.betaPinnedPubkeyEd25519B64
                }
            )
            instance = engine
            return engine
        }
    }
}

/**
 * Signature-permission-guarded Android Binder Broker Service (`org.osiris.android.permission.BIND_OSIRIS_BROKER`).
 *
 * Mediates every AI, Edge Bridge (`:8080`), Node Beta (`:8790`), and `quantumagentlab.com` request so
 * `:keyboard` holds zero network/socket code (NEXUS Invariant 1 & Invariant 4).
 */
class OsirisBrokerService : Service() {

    private lateinit var engine: OsirisBrokerEngine

    private val binder = object : Binder(), LocalBrokerBinder {
        override val localGateway: OsirisBrokerGateway
            get() = engine

        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code == INTERFACE_TRANSACTION) {
                reply?.writeString(BrokerBinderProtocol.DESCRIPTOR)
                return true
            }
            if (checkCallingOrSelfPermission(OsirisBrokerGateway.PERMISSION_BIND_BROKER) !=
                PackageManager.PERMISSION_GRANTED
            ) {
                throw SecurityException("Caller lacks signature permission ${OsirisBrokerGateway.PERMISSION_BIND_BROKER}")
            }

            return try {
                data.enforceInterface(BrokerBinderProtocol.DESCRIPTOR)
                val reqJson = data.readString().orEmpty()
                val json = BrokerBinderProtocol.json
                val respJson: String = when (code) {
                    BrokerBinderProtocol.TX_ENHANCE -> {
                        val req = json.decodeFromString<BrokerEnhanceRequest>(reqJson)
                        val res = runBlocking { engine.enhance(req) }
                        json.encodeToString(res)
                    }
                    BrokerBinderProtocol.TX_AUTO_ADVANCE -> {
                        val env = json.decodeFromString<ParcelAdvanceEnvelope>(reqJson)
                        val res = runBlocking {
                            engine.runBoundedAutoAdvance(
                                proposedSteps = env.proposedSteps,
                                surfaceTrust = env.surfaceTrust,
                                preferBetaTunnel = env.preferBetaTunnel,
                                allowUnpinnedBetaPerRequest = env.allowUnpinnedBetaPerRequest,
                                targetPackage = env.targetPackage
                            )
                        }
                        json.encodeToString(res)
                    }
                    BrokerBinderProtocol.TX_CLIP_LEARN -> {
                        val env = json.decodeFromString<ParcelClipLearnEnvelope>(reqJson)
                        val res = engine.submitExplicitClipForLearning(
                            rawClipText = env.rawClipText,
                            isExtraSensitiveFlagSet = env.isExtraSensitiveFlagSet,
                            isCurrentFieldSensitive = env.isCurrentFieldSensitive,
                            consentGranted = env.consentGranted,
                            targetPackage = env.targetPackage
                        )
                        json.encodeToString(res)
                    }
                    BrokerBinderProtocol.TX_ROUTE_HEALTH -> {
                        val forceBeta = reqJson.trim().equals("true", ignoreCase = true)
                        val res = runBlocking { engine.probeRouteHealth(forceBeta) }
                        json.encodeToString(res)
                    }
                    BrokerBinderProtocol.TX_BELL_SELFTEST -> {
                        val res = runBlocking { engine.runBellParitySelfTest() }
                        json.encodeToString(res)
                    }
                    BrokerBinderProtocol.TX_DISPATCH_CLI -> {
                        val env = json.decodeFromString<ParcelCliDispatchEnvelope>(reqJson)
                        val keyBytes = env.hmacKeyHex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
                        val res = engine.dispatchConfirmedIntent(env.intent, env.intentDigestSha256, keyBytes)
                        json.encodeToString(res)
                    }
                    BrokerBinderProtocol.TX_PROBE_DUAL_NODES -> {
                        json.encodeToString(engine.probeDualNodeStatus())
                    }
                    BrokerBinderProtocol.TX_CANCEL_IN_FLIGHT -> {
                        if (engine.cancelInFlight(reqJson)) "true" else "false"
                    }
                    BrokerBinderProtocol.TX_QAL_BENCHMARKS -> {
                        val env = json.decodeFromString<ParcelQalBenchmarksEnvelope>(reqJson)
                        val res = runBlocking { engine.fetchRecentQalBenchmarks(env.orgId, env.bearerJwt) }
                        json.encodeToString(res)
                    }
                    BrokerBinderProtocol.TX_QAL_SIMULATOR -> {
                        val env = json.decodeFromString<ParcelQalSimEnvelope>(reqJson)
                        val res = runBlocking {
                            engine.runQasmOnQalSimulator(
                                qasmSource = env.qasmSource,
                                shots = env.shots,
                                seed = env.seed,
                                explicitUserTap = env.explicitUserTap,
                                isRedactedSensitiveField = env.isRedactedSensitiveField
                            )
                        }
                        json.encodeToString(res)
                    }
                    else -> return super.onTransact(code, data, reply, flags)
                }
                reply?.writeNoException()
                reply?.writeString(respJson)
                true
            } catch (e: SecurityException) {
                throw e
            } catch (e: Throwable) {
                reply?.writeException(IllegalArgumentException(e.message ?: "Broker transaction error"))
                true
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        engine = OsirisBrokerRuntime.getOrCreate(applicationContext)
        // Phase-4: host the LiteRT-LM engine singleton inside the broker process
        // so the IME never loads .litertlm weights in a detached UI tree.
        BrokerAiRuntime.getOrCreate(applicationContext)
    }

    override fun onBind(intent: Intent?): IBinder {
        if (checkCallingOrSelfPermission(OsirisBrokerGateway.PERMISSION_BIND_BROKER) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            throw SecurityException("Caller lacks ${OsirisBrokerGateway.PERMISSION_BIND_BROKER}")
        }
        return binder
    }
}
