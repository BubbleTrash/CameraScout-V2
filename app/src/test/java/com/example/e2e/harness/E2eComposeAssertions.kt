package com.example.e2e.harness

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import com.example.MainActivity
import com.example.ui.UiTestTags
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue

/**
 * Layout, accessibility, and adaptive navigation oracles for Compose UI E2E tests.
 */
object E2eComposeAssertions {

    fun dismissOnboardingIfPresent(rule: AndroidComposeTestRule<*, MainActivity>) {
        rule.waitForIdle()
        val sheets = rule.onAllNodesWithTag(UiTestTags.ONBOARDING_SHEET).fetchSemanticsNodes()
        if (sheets.isNotEmpty()) {
            rule.onNodeWithTag(UiTestTags.ONBOARDING_SKIP_BTN).performClick()
            rule.waitUntil(timeoutMillis = 5_000L) {
                rule.onAllNodesWithTag(UiTestTags.ONBOARDING_SHEET).fetchSemanticsNodes().isEmpty()
            }
        }
    }

    fun assertZeroClippingInRoot(
        rule: AndroidComposeTestRule<*, MainActivity>,
        tag: String,
        toleranceDp: Float = 2f
    ) {
        val rootBounds = rule.onRoot().getUnclippedBoundsInRoot()
        val node = rule.onNodeWithTag(tag).assertIsDisplayed()
        val bounds = node.getUnclippedBoundsInRoot()
        assertTrue(
            "Node '$tag' clipped on left: left=${bounds.left}, rootLeft=${rootBounds.left}",
            bounds.left.value >= rootBounds.left.value - toleranceDp
        )
        assertTrue(
            "Node '$tag' clipped on right: right=${bounds.right}, rootRight=${rootBounds.right}",
            bounds.right.value <= rootBounds.right.value + toleranceDp
        )
        assertTrue(
            "Node '$tag' has non-positive width (${bounds.width}) or height (${bounds.height})",
            bounds.width.value > 0f && bounds.height.value > 0f
        )
    }

    fun assertNonOverlapping(
        rule: AndroidComposeTestRule<*, MainActivity>,
        tagA: String,
        tagB: String,
        toleranceDp: Float = 1f
    ) {
        val a = rule.onNodeWithTag(tagA).getUnclippedBoundsInRoot()
        val b = rule.onNodeWithTag(tagB).getUnclippedBoundsInRoot()
        val horizontalOverlap = a.left.value < b.right.value - toleranceDp && b.left.value < a.right.value - toleranceDp
        val verticalOverlap = a.top.value < b.bottom.value - toleranceDp && b.top.value < a.bottom.value - toleranceDp
        assertFalse(
            "Nodes '$tagA' ($a) and '$tagB' ($b) must not overlap",
            horizontalOverlap && verticalOverlap
        )
    }

    fun assertMinTouchTarget48dp(
        node: SemanticsNodeInteraction,
        minDp: Dp = 48.dp
    ) {
        node.assertHeightIsAtLeast(minDp)
        node.assertWidthIsAtLeast(minDp)
    }

    fun assertMinTouchHeight48dp(
        node: SemanticsNodeInteraction,
        minDp: Dp = 48.dp
    ) {
        node.assertHeightIsAtLeast(minDp)
    }

    fun assertHasRoleOrDescription(
        rule: AndroidComposeTestRule<*, MainActivity>,
        tag: String
    ) {
        val sem = rule.onNodeWithTag(tag).fetchSemanticsNode()
        val hasRole = SemanticsProperties.Role in sem.config
        val hasDesc = SemanticsProperties.ContentDescription in sem.config
        val hasText = SemanticsProperties.Text in sem.config
        assertTrue(
            "Node '$tag' must declare accessibility Role, ContentDescription, or Text",
            hasRole || hasDesc || hasText
        )
    }

    fun assertBottomNavigationBar(rule: AndroidComposeTestRule<*, MainActivity>) {
        val scan = rule.onNodeWithTag(UiTestTags.NAV_TAB_SCAN).assertIsDisplayed().getUnclippedBoundsInRoot()
        val sensors = rule.onNodeWithTag(UiTestTags.NAV_TAB_SENSORS).assertIsDisplayed().getUnclippedBoundsInRoot()
        val root = rule.onRoot().getUnclippedBoundsInRoot()
        assertTrue(
            "Expected horizontal bottom NavigationBar (sensors.left=${sensors.left} > scan.left=${scan.left})",
            sensors.left > scan.left
        )
        assertTrue(
            "Expected bottom placement (scan.top=${scan.top} > root.height/2=${root.height / 2})",
            scan.top > root.height / 2
        )
    }

    fun assertLeadingNavigationRail(rule: AndroidComposeTestRule<*, MainActivity>) {
        val scan = rule.onNodeWithTag(UiTestTags.NAV_TAB_SCAN).assertIsDisplayed().getUnclippedBoundsInRoot()
        val sensors = rule.onNodeWithTag(UiTestTags.NAV_TAB_SENSORS).assertIsDisplayed().getUnclippedBoundsInRoot()
        assertTrue(
            "Expected vertical leading NavigationRail (sensors.top=${sensors.top} > scan.top=${scan.top})",
            sensors.top > scan.top
        )
        assertTrue(
            "Expected leading left placement (scan.left=${scan.left} < 120dp)",
            scan.left.value < 120f
        )
    }
}
