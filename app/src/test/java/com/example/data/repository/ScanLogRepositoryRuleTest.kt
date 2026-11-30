package com.example.data.repository

import com.example.base.FirestoreEmulatorTestBase
import com.example.data.model.ScanLog
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class ScanLogRepositoryRuleTest : FirestoreEmulatorTestBase() {

    private fun sampleScanLog() = ScanLog(
        title = "Hidden IR Emitter in Smoke Detector",
        detectionType = "OPTICAL_IR",
        threatLevel = "HIGH",
        status = "ACTIVE",
        roomLocation = "Hotel Suite 402",
        sensorSummary = "97% IR peak reflectance",
        aiAnalysis = "Suspicious pinhole aperture detected inside smoke alarm casing.",
        confidenceScore = 94L,
        peakMagnitudeUt = 112.4,
        signalStrengthDbm = -41L,
        macOrBssid = "C8:3A:35:11:90:AA",
        notes = "Verified with lens reflection strobe."
    )

    @Test
    fun createScanLog_validPayload_createsDocumentAndReturnsId() = runBlocking {
        signInTestUser(ALICE_EMAIL)
        val repository = ScanLogRepository(firestore, auth)

        val createResult = withTimeout(DEFAULT_TIMEOUT_MS) {
            repository.createScanLog(sampleScanLog())
        }
        assertTrue(createResult.isSuccess)
        val logId = createResult.getOrThrow()
        assertTrue(logId.isNotEmpty())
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
    fun getScanLogById_crossUserAccess_failsWithPermissionDenied() = runBlocking {
        val aliceUid = signInTestUser(ALICE_EMAIL)
        val aliceRepo = ScanLogRepository(firestore, auth)
        val logId = withTimeout(DEFAULT_TIMEOUT_MS) {
            aliceRepo.createScanLog(sampleScanLog()).getOrThrow()
        }

        signInTestUser(BOB_EMAIL)
        val bobRepo = ScanLogRepository(firestore, auth)
        try {
            withTimeout(DEFAULT_TIMEOUT_MS) {
                bobRepo.getScanLogById(aliceUid, logId)
            }
            fail("Expected FirebaseFirestoreException PERMISSION_DENIED")
        } catch (e: Exception) {
            val firestoreEx = e.unwrapFirestoreException()
            assertNotNull("Expected nested FirebaseFirestoreException, got $e", firestoreEx)
            assertEquals(FirebaseFirestoreException.Code.PERMISSION_DENIED, firestoreEx?.code)
        }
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
