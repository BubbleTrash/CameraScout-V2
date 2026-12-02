package com.example.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.example.ui.UiTestTags
import com.example.ui.theme.CovertCrimsonDeep

/**
 * Full-screen OLED `#000000` covert blackout veil.
 *
 * - Absorbs all single-tap and touch pass-through events so background controls cannot be triggered.
 * - Wakes ONLY on an explicit double-tap gesture.
 * - Uses ultra-dim deep crimson indicator text (zero blue/green/white light emission).
 */
@Composable
fun CovertBlackoutVeil(
    onWake: () -> Unit,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Black)
            .pointerInput(Unit) {
                detectTapGestures(
                    onTap = { /* Consume single taps silently to block accidental wake or touch pass-through */ },
                    onDoubleTap = { onWake() }
                )
            }
            .semantics {
                contentDescription = "Covert Blackout Veil active. Double-tap anywhere to wake display."
            }
            .testTag(UiTestTags.COVERT_BLACKOUT_VEIL),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.padding(24.dp)
        ) {
            Text(
                text = "COVERT BLACKOUT ACTIVE",
                style = MaterialTheme.typography.labelLarge,
                color = CovertCrimsonDeep.copy(alpha = 0.65f),
                textAlign = TextAlign.Center
            )
            Text(
                text = "Double-tap anywhere to wake display • Sensors continue silently",
                style = MaterialTheme.typography.labelSmall,
                color = CovertCrimsonDeep.copy(alpha = 0.45f),
                textAlign = TextAlign.Center
            )
        }
    }
}
