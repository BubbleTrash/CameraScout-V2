package com.example.e2e.tier4

import android.Manifest
import android.net.Uri
import android.provider.Settings
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import com.example.MainActivity
import com.example.e2e.harness.CameraScoutE2eRule
import com.example.e2e.harness.E2eHardwareShadows
import com.example.ui.UiTestTags
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * **E2E-T4-11 (Scenario K):** Permanent Camera & BLE Permission Denial & `ON_RESUME` Recovery Flow.
 *
 * Exercises F16, F18, F20, F21 end-to-end: permanently deny `CAMERA`, `ACCESS_FINE_LOCATION`,
 * `BLUETOOTH_SCAN`, `BLUETOOTH_CONNECT`, `RECORD_AUDIO` -> verify `scanner_permission_gate`,
 * `sonar_permission_gate`, and `rf_permission_gate` render gracefully (zero crash, zero prompt loop)
 * -> verify Open App Settings launches `Settings.ACTION_APPLICATION_DETAILS_SETTINGS` for the app's
 * package -> grant permissions and trigger `ON_PAUSE -> ON_RESUME` WITHOUT restarting `MainActivity`
 * -> verify both `rf_permission_gate` and `scanner_permission_gate` recover immediately.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h891dp-xxhdpi")
class ScenarioKPermissionDenialRecoveryTest {

    @get:Rule(order = 0)
    val e2eRule = CameraScoutE2eRule(
        grantAllPermissionsOnStart = false,
        completeOnboardingOnStart = true,
        useFakeSonarPort = true
    )

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Test
    fun scenarioK_permanentCameraAndBlePermissionDenialAndOnResumeRecovery() {
        val app = e2eRule.app
        var initialActivity: MainActivity? = null
        composeRule.activityRule.scenario.onActivity { act ->
            initialActivity = act
            assertFalse(
                "Permanent denial fixture expects shouldShowRequestPermissionRationale == false",
                act.shouldShowRequestPermissionRationale(Manifest.permission.CAMERA)
            )
        }
        assertNotNull(initialActivity)

        // 1. Scanner permission gate renders gracefully with Open App Settings targeting app package
        composeRule.onNodeWithTag(UiTestTags.SCANNER_PERMISSION_GATE).assertIsDisplayed()
        composeRule.onNodeWithTag(UiTestTags.SCANNER_GRANT_PERMISSION_BTN).assertIsDisplayed()
        composeRule.onNodeWithTag(UiTestTags.SCANNER_OPEN_SETTINGS_BTN).assertIsDisplayed()

        shadowOf(app).clearNextStartedActivities()
        composeRule.onNodeWithTag(UiTestTags.SCANNER_OPEN_SETTINGS_BTN).performClick()
        val settingsIntent = shadowOf(app).nextStartedActivity
        assertNotNull("Open App Settings button must launch Settings intent", settingsIntent)
        assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, settingsIntent.action)
        assertEquals(
            "Settings intent URI must target this app's package",
            Uri.fromParts("package", app.packageName, null),
            settingsIntent.data
        )

        // 2. Navigate to Sensors -> verify sonar_permission_gate & rf_permission_gate render gracefully
        composeRule.onNodeWithTag(UiTestTags.NAV_TAB_SENSORS).performClick()
        composeRule.onNodeWithTag(UiTestTags.SENSORS_TAB_PROXIMITY).performClick()
        composeRule.onNodeWithTag(UiTestTags.SONAR_PERMISSION_GATE).assertIsDisplayed()

        composeRule.onNodeWithTag(UiTestTags.SENSORS_TAB_WIRELESS).performClick()
        composeRule.onNodeWithTag(UiTestTags.RF_PERMISSION_GATE).assertIsDisplayed()

        // Tapping sweep while RF permissions denied must stay safely idle (zero SecurityException)
        composeRule.onNodeWithTag(UiTestTags.RF_SWEEP_BTN).performClick()
        assertFalse("RF sweep must stay idle when permissions are denied", e2eRule.wirelessScanner.isScanning.value)

        // 3. Grant Location, BLE & Mic permissions and trigger ON_PAUSE -> ON_RESUME WITHOUT Activity restart
        E2eHardwareShadows.grantPermissions(
            app,
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION,
            Manifest.permission.BLUETOOTH_SCAN,
            Manifest.permission.BLUETOOTH_CONNECT,
            Manifest.permission.RECORD_AUDIO
        )
        E2eHardwareShadows.dispatchPauseAndResume(composeRule.activityRule.scenario)

        // Verify same Activity instance (no Activity restart!) and rf_permission_gate recovers immediately
        composeRule.activityRule.scenario.onActivity { act ->
            assertSame("Recovery must happen via ON_RESUME without restarting Activity", initialActivity, act)
        }
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag(UiTestTags.RF_PERMISSION_GATE).fetchSemanticsNodes().isEmpty()
        }

        // Bounded RF sweep now starts cleanly
        composeRule.onNodeWithTag(UiTestTags.RF_SWEEP_BTN).performClick()
        assertTrue("Bounded RF sweep must start immediately after ON_RESUME recovery", e2eRule.wirelessScanner.isScanning.value)
        composeRule.onNodeWithTag(UiTestTags.RF_SWEEP_BTN).performClick()
        assertFalse(e2eRule.wirelessScanner.isScanning.value)

        // Sonar permission gate also cleared
        composeRule.onNodeWithTag(UiTestTags.SENSORS_TAB_PROXIMITY).performClick()
        assertTrue(
            "sonar_permission_gate must be cleared after RECORD_AUDIO grant",
            composeRule.onAllNodesWithTag(UiTestTags.SONAR_PERMISSION_GATE).fetchSemanticsNodes().isEmpty()
        )

        // 4. Return to Scanner (CAMERA still denied -> gate still visible), then grant CAMERA + ON_PAUSE -> ON_RESUME
        composeRule.onNodeWithTag(UiTestTags.NAV_TAB_SCAN).performClick()
        composeRule.onNodeWithTag(UiTestTags.SCANNER_PERMISSION_GATE).assertIsDisplayed()

        E2eHardwareShadows.grantPermissions(app, Manifest.permission.CAMERA)
        E2eHardwareShadows.dispatchPauseAndResume(composeRule.activityRule.scenario)

        composeRule.activityRule.scenario.onActivity { act ->
            assertSame("Camera recovery must happen via ON_RESUME without restarting Activity", initialActivity, act)
        }
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag(UiTestTags.SCANNER_PERMISSION_GATE).fetchSemanticsNodes().isEmpty()
        }
        composeRule.onNodeWithTag(UiTestTags.SCANNER_VIEWPORT).assertIsDisplayed()
        composeRule.onNodeWithTag(UiTestTags.SCANNER_IDENTIFY_BTN).assertIsDisplayed()
    }
}
