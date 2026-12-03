package com.example.data.repository

import com.example.base.FirestoreEmulatorTestBase
import com.example.data.model.DetectionType
import com.example.data.model.ScanLog
import com.example.data.model.ThreatLevel
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class ScanLogRepositoryRuleTest : FirestoreEmulatorTestBase() {

    private fun sampleScanLog() = ScanLog.create(
        title = "Hidden IR Emitter in Smoke Detector",
        detectionType = DetectionType.OPTICAL_IR,
        threatLevel = ThreatLevel.HIGH,
        roomLocation = "Hotel Suite 402",
        sensorSummary = "97% IR peak reflectance",
        aiAnalysis = "Suspicious pinhole aperture detected inside smoke alarm casing.",
        confidenceScore = 94,
        peakMagnitudeUt = null,
        signalStrengthDbm = null,
        macOrBssid = null,
        notes = "Verified with lens reflection strobe."
    )

    @Test
    fun createScanLog_validPayloadWithNullTelemetry_createsDocumentAndReturnsId() = runBlocking {
        val aliceUid = signInTestUser(ALICE_EMAIL)
        val repository = ScanLogRepository(firestore, auth)

        val createResult = withTimeout(DEFAULT_TIMEOUT_MS) {
            repository.createScanLog(sampleScanLog())
        }
        assertTrue("Expected createScanLog success, got ${createResult.exceptionOrNull()}", createResult.isSuccess)
        val logId = createResult.getOrThrow()
        assertTrue(logId.isNotEmpty())

        val fetched = withTimeout(DEFAULT_TIMEOUT_MS) {
            repository.getScanLogById(aliceUid, logId)
        }.getOrThrow()
        assertNotNull(fetched)
        assertNull("Unmeasured magnetic telemetry must stay null", fetched!!.resolvedPeakMagnitudeUt)
        assertNull("Unmeasured RF telemetry must stay null", fetched.resolvedSignalStrengthDbm)
        assertNull("Unmeasured MAC must stay null", fetched.resolvedMacOrBssid)
    }

    @Test
    fun observeScanLogs_authenticatedOwner_emitsRealtimeUpdates() = runBlocking {
        val aliceUid = signInTestUser(ALICE_EMAIL)
        val repository = ScanLogRepository(firestore, auth)
        val logId = withTimeout(DEFAULT_TIMEOUT_MS) {
            repository.createScanLog(sampleScanLog()).getOrThrow()
        }

        val emittedLogs = withTimeout(FLOW_TIMEOUT_MS) {
            repository.observeScanLogs(aliceUid).first { list -> list.any { it.id == logId } }
        }
        assertTrue(emittedLogs.any { it.id == logId })
    }

    @Test
    fun getScanLogById_crossUserAccess_returnsFailureWithPermissionDenied() = runBlocking {
        val aliceUid = signInTestUser(ALICE_EMAIL)
        val aliceRepo = ScanLogRepository(firestore, auth)
        val logId = withTimeout(DEFAULT_TIMEOUT_MS) {
            aliceRepo.createScanLog(sampleScanLog()).getOrThrow()
        }

        signInTestUser(BOB_EMAIL)
        val bobRepo = ScanLogRepository(firestore, auth)
        val result = withTimeout(DEFAULT_TIMEOUT_MS) {
            bobRepo.getScanLogById(aliceUid, logId)
        }
        assertTrue("Expected Result.failure on cross-user access", result.isFailure)
        val firestoreEx = result.exceptionOrNull()?.unwrapFirestoreException()
        assertNotNull("Expected nested FirebaseFirestoreException, got ${result.exceptionOrNull()}", firestoreEx)
        assertEquals(FirebaseFirestoreException.Code.PERMISSION_DENIED, firestoreEx?.code)
    }

    @Test
    fun observeScanLogs_unauthenticatedUser_failsWithPermissionDenied() = runBlocking {
        val aliceUid = signInTestUser(ALICE_EMAIL)
        auth.signOut()
        val repository = ScanLogRepository(firestore, auth)

        try {
            withTimeout(FLOW_TIMEOUT_MS) {
                repository.observeScanLogs(aliceUid).first()
            }
            fail("Expected PERMISSION_DENIED when unauthenticated")
        } catch (e: Exception) {
            val firestoreEx = e.unwrapFirestoreException()
            assertNotNull("Expected nested FirebaseFirestoreException, got $e", firestoreEx)
            assertEquals(FirebaseFirestoreException.Code.PERMISSION_DENIED, firestoreEx?.code)
        }
    }

    private companion object {
        const val ALICE_EMAIL = "alice@camerascout.test"
        const val BOB_EMAIL = "bob@camerascout.test"
        const val DEFAULT_TIMEOUT_MS = 5000L
        const val FLOW_TIMEOUT_MS = 3000L
    }
}
