package org.osiris.android.ime.hud

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.osiris.android.ime.bridge.LoopbackSubstrateDispatcher
import org.osiris.android.ime.governance.Sys021ReceiptLedger
import org.osiris.android.ime.privacy.SurfaceTrust

/**
 * ACT-10: connects the keyboard HUD to the HORUS/engineering task lifecycle on
 * Node Beta via the governed, signed 8790 worker. The operator sees every
 * state (Draft → Awaiting authorization → Queued → Assigned → Executing →
 * Verifying → Verified / Failed / Blocked / Cancelled). Submitting an
 * engineering task requires an EXPLICIT authorization tap — it is never
 * implied by text insertion.
 */
class HorusTaskController(
    private val scope: CoroutineScope,
    private val dispatcher: LoopbackSubstrateDispatcher,
    private val receiptLedger: Sys021ReceiptLedger
) {
    private val _task = MutableStateFlow(HorusTaskSnapshot())
    val task: StateFlow<HorusTaskSnapshot> = _task.asStateFlow()

    private var job: Job? = null

    private fun move(to: HorusTaskState, detail: String = "", taskId: String? = null,
                     executionId: String? = null, receiptSha256: String? = null) {
        _task.update { cur ->
            val next = HorusTaskLifecycle.transition(cur.state, to)
            cur.copy(
                state = next, detail = detail,
                taskId = taskId ?: cur.taskId,
                executionId = executionId ?: cur.executionId,
                receiptSha256 = receiptSha256 ?: cur.receiptSha256
            )
        }
    }

    /** Draft entered → awaiting explicit authorization. Never auto-queues. */
    fun beginTask(draft: String) {
        job?.cancel()
        _task.value = HorusTaskSnapshot(
            state = HorusTaskLifecycle.transition(HorusTaskState.DRAFT, HorusTaskState.AWAITING_AUTHORIZATION),
            draft = draft
        )
    }

    /**
     * Explicit operator authorization: the ONLY path into QUEUED, and from
     * there the signed worker submission. Throws if the task is not awaiting
     * authorization.
     */
    fun authorizeAndSubmit(surfaceTrust: SurfaceTrust, targetPackage: String) {
        val cur = _task.value
        check(cur.state == HorusTaskState.AWAITING_AUTHORIZATION) {
            "HORUS task must be AWAITING_AUTHORIZATION to submit (was ${cur.state})"
        }
        move(HorusTaskState.QUEUED)
        job = scope.launch {
            try {
                val receipt = receiptLedger.mintReceipt(
                    surfaceTrust = surfaceTrust,
                    targetPackage = targetPackage,
                    selectionStart = 0,
                    selectionEnd = 0,
                    mode = "horus_task",
                    sanitizedPayloadText = cur.draft
                )
                move(HorusTaskState.ASSIGNED, taskId = "pending")
                move(HorusTaskState.EXECUTING, detail = "submitted to β:8790")
                val resp = dispatcher.dispatchBeta8790TaskExecute(cur.draft, receipt)
                move(
                    HorusTaskState.VERIFYING,
                    taskId = resp.task_id, executionId = resp.execution_id,
                    detail = resp.output_text?.take(120) ?: ""
                )
                if (resp.ok && !resp.receipt_jcs_sha256.isNullOrBlank()) {
                    move(HorusTaskState.VERIFIED, receiptSha256 = resp.receipt_jcs_sha256,
                        detail = "receipt ${resp.receipt_jcs_sha256.take(12)}…")
                } else {
                    move(HorusTaskState.FAILED, detail = resp.error ?: "worker refused")
                }
            } catch (e: org.osiris.android.ime.governance.GovernancePolicyException) {
                move(HorusTaskState.BLOCKED, detail = "HTTP ${e.httpStatus}: ${e.message?.take(120)}")
            } catch (e: Throwable) {
                move(HorusTaskState.FAILED, detail = e.message?.take(120) ?: "error")
            }
        }
    }

    fun cancel() {
        job?.cancel()
        runCatching { move(HorusTaskState.CANCELLED, detail = "operator cancelled") }
    }
}
