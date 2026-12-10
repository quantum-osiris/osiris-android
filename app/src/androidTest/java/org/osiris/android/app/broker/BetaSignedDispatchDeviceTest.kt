package org.osiris.android.app.broker

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.osiris.android.sdk.ExecutionAdapterType
import org.osiris.android.sdk.OsirisTaskIntent
import java.security.SecureRandom

/**
 * Sends one real signed `/status` from this device to the Node Beta worker, using the app's own client key.
 * Needs `adb reverse tcp:8790 tcp:8790`, a running worker, and this device's key pinned in `trusted_clients.json`.
 */
@RunWith(AndroidJUnit4::class)
class BetaSignedDispatchDeviceTest {
    @Test
    fun signedStatusReachesNodeBeta() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val intent = OsirisTaskIntent(
            taskId = "device-signed-${System.currentTimeMillis()}",
            createdAtEpochMs = System.currentTimeMillis(),
            title = "signed dispatch check",
            promptBody = "/status",
            adapterTarget = ExecutionAdapterType.NODE_BETA_REMOTE
        )
        val outcome = OsirisBrokerRuntime.getOrCreate(context)
            .dispatchConfirmedIntent(intent, "ab".repeat(32), ByteArray(32).also { SecureRandom().nextBytes(it) })
        assertTrue("Dispatch failed: ${outcome.errorSummary}", outcome.ok)
        assertTrue("Answered by ${outcome.responderNode}", outcome.responderNode.startsWith("node_beta"))
    }
}
