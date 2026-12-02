package com.example.util

import com.example.core.clock.MonotonicClock
import com.example.core.clock.SystemMonotonicClock
import com.example.core.covert.CovertEffectivePolicy
import com.example.data.ai.OpticalFrame
import com.example.data.model.OpticalAnomalyPoint
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Hardware torch command abstraction so production binds CameraX `CameraControl.enableTorch(on)`
 * (awaiting the `ListenableFuture` completion) while tests inject deterministic HAL torch latency.
 */
fun interface TorchCommandController {
    suspend fun setTorchEnabled(enabled: Boolean): Boolean
}

enum class StrobePhase {
    IDLE,
    DISCARDING_OFF_SETTLE,
    CAPTURING_OFF,
    DISCARDING_ON_SETTLE,
    CAPTURING_ON
}

enum class StrobeRejectionReason {
    NONE,
    FRONT_CAMERA_UNSUPPORTED,
    COVERT_INTERLOCK_BLOCKED,
    TORCH_HARDWARE_UNAVAILABLE
}

data class StrobeSessionState(
    val isActive: Boolean = false,
    val phase: StrobePhase = StrobePhase.IDLE,
    val torchCommandedOn: Boolean = false,
    val settledPairsEvaluated: Int = 0,
    val lastRejectionReason: StrobeRejectionReason = StrobeRejectionReason.NONE
)

sealed interface StrobeFrameOutcome {
    /** Frame ignored (strobe idle, front camera, or HAL torch settle frame discarded). */
    data object Discarded : StrobeFrameOutcome

    /** Settled torch-OFF baseline captured; awaiting torch-ON settle + capture. */
    data object BaselineCaptured : StrobeFrameOutcome

    /** Paired settled OFF + ON max-pooled comparison completed. */
    data class PairEvaluated(val points: List<OpticalAnomalyPoint>) : StrobeFrameOutcome
}

/**
 * Hardware-synchronized differential torch-strobe state machine (M4).
 *
 * Solves legacy Camera2 HAL phase-lag corruption by:
 * 1. Enforcing front-camera and [CovertEffectivePolicy] emission-interlock guards before firing.
 * 2. Awaiting [TorchCommandController.setTorchEnabled] completion on every OFF <-> ON transition.
 * 3. Discarding `settleFramesToDiscard` (`2..4`) HAL-lagged frames after each torch toggle before
 *    capturing the OFF baseline or ON comparison frame.
 * 4. Feeding paired settled frames into a `160×120` max-pooled [DifferentialStrobeGlintAnalyzer].
 */
class StrobeSessionController(
    private val torchController: TorchCommandController,
    private val clock: MonotonicClock = SystemMonotonicClock,
    private val analyzer: DifferentialStrobeGlintAnalyzer = DifferentialStrobeGlintAnalyzer(
        gridWidth = DifferentialStrobeGlintAnalyzer.DEFAULT_GRID_WIDTH,
        gridHeight = DifferentialStrobeGlintAnalyzer.DEFAULT_GRID_HEIGHT
    ),
    settleFramesToDiscard: Int = DEFAULT_SETTLE_FRAMES
) {
    private val settleFrames: Int = settleFramesToDiscard.coerceIn(MIN_SETTLE_FRAMES, MAX_SETTLE_FRAMES)

    private val _state = MutableStateFlow(StrobeSessionState())
    val state: StateFlow<StrobeSessionState> = _state.asStateFlow()

    private var remainingSettleFrames: Int = 0
    private var pairsCount: Int = 0

    /**
     * Attempts to arm differential torch-strobe pulsing. Returns `true` if armed, or `false` if
     * blocked by front-camera lens, [covertPolicy] interlock, or missing torch hardware.
     */
    suspend fun start(
        isFrontCamera: Boolean,
        covertPolicy: CovertEffectivePolicy? = null
    ): Boolean {
        if (isFrontCamera) {
            stopInternal(StrobeRejectionReason.FRONT_CAMERA_UNSUPPORTED)
            return false
        }
        if (covertPolicy != null && !covertPolicy.torchAndStrobeAllowed) {
            stopInternal(StrobeRejectionReason.COVERT_INTERLOCK_BLOCKED)
            return false
        }

        analyzer.reset()
        val offConfirmed = runCatching { torchController.setTorchEnabled(false) }.getOrDefault(false)
        if (!offConfirmed) {
            stopInternal(StrobeRejectionReason.TORCH_HARDWARE_UNAVAILABLE)
            return false
        }

        remainingSettleFrames = settleFrames
        _state.value = StrobeSessionState(
            isActive = true,
            phase = StrobePhase.DISCARDING_OFF_SETTLE,
            torchCommandedOn = false,
            settledPairsEvaluated = pairsCount,
            lastRejectionReason = StrobeRejectionReason.NONE
        )
        return true
    }

    /**
     * Stops strobe pulsing immediately and guarantees rear torch is commanded OFF.
     */
    suspend fun stop() {
        stopInternal(StrobeRejectionReason.NONE)
    }

    /**
     * Enforces covert policy or lens switches mid-session; immediately disarms and turns torch OFF
     * whenever the rear lens or covert policy no longer permits strobe emission.
     */
    suspend fun enforcePolicy(
        isFrontCamera: Boolean,
        covertPolicy: CovertEffectivePolicy?
    ) {
        if (!_state.value.isActive) return
        if (isFrontCamera) {
            stopInternal(StrobeRejectionReason.FRONT_CAMERA_UNSUPPORTED)
        } else if (covertPolicy != null && !covertPolicy.torchAndStrobeAllowed) {
            stopInternal(StrobeRejectionReason.COVERT_INTERLOCK_BLOCKED)
        }
    }

    /**
     * Processes one live [OpticalFrame] through the settle-discard -> OFF -> settle-discard -> ON
     * state machine.
     */
    suspend fun onFrame(
        frame: OpticalFrame,
        sensitivity: Float,
        viewportAspectRatio: Float = 0f,
        covertPolicy: CovertEffectivePolicy? = null
    ): StrobeFrameOutcome {
        val current = _state.value
        if (!current.isActive) return StrobeFrameOutcome.Discarded

        if (frame.isFrontCamera) {
            stopInternal(StrobeRejectionReason.FRONT_CAMERA_UNSUPPORTED)
            return StrobeFrameOutcome.Discarded
        }
        if (covertPolicy != null && !covertPolicy.torchAndStrobeAllowed) {
            stopInternal(StrobeRejectionReason.COVERT_INTERLOCK_BLOCKED)
            return StrobeFrameOutcome.Discarded
        }

        val nowMs = clock.uptimeMs()

        return when (current.phase) {
            StrobePhase.IDLE -> StrobeFrameOutcome.Discarded

            StrobePhase.DISCARDING_OFF_SETTLE -> {
                if (remainingSettleFrames > 0) {
                    remainingSettleFrames--
                    if (remainingSettleFrames == 0) {
                        _state.value = current.copy(phase = StrobePhase.CAPTURING_OFF)
                    }
                    StrobeFrameOutcome.Discarded
                } else {
                    _state.value = current.copy(phase = StrobePhase.CAPTURING_OFF)
                    StrobeFrameOutcome.Discarded
                }
            }

            StrobePhase.CAPTURING_OFF -> {
                analyzer.processOpticalFrame(
                    frame = frame,
                    isTorchOn = false,
                    sensitivity = sensitivity,
                    viewportAspectRatio = viewportAspectRatio,
                    timestampMs = nowMs
                )
                val onConfirmed = runCatching { torchController.setTorchEnabled(true) }.getOrDefault(false)
                if (!onConfirmed) {
                    stopInternal(StrobeRejectionReason.TORCH_HARDWARE_UNAVAILABLE)
                    return StrobeFrameOutcome.Discarded
                }
                remainingSettleFrames = settleFrames
                _state.value = current.copy(
                    phase = StrobePhase.DISCARDING_ON_SETTLE,
                    torchCommandedOn = true
                )
                StrobeFrameOutcome.BaselineCaptured
            }

            StrobePhase.DISCARDING_ON_SETTLE -> {
                if (remainingSettleFrames > 0) {
                    remainingSettleFrames--
                    if (remainingSettleFrames == 0) {
                        _state.value = current.copy(phase = StrobePhase.CAPTURING_ON)
                    }
                    StrobeFrameOutcome.Discarded
                } else {
                    _state.value = current.copy(phase = StrobePhase.CAPTURING_ON)
                    StrobeFrameOutcome.Discarded
                }
            }

            StrobePhase.CAPTURING_ON -> {
                val points = analyzer.processOpticalFrame(
                    frame = frame,
                    isTorchOn = true,
                    sensitivity = sensitivity,
                    viewportAspectRatio = viewportAspectRatio,
                    timestampMs = nowMs
                ).orEmpty()
                pairsCount++
                val offConfirmed = runCatching { torchController.setTorchEnabled(false) }.getOrDefault(false)
                if (!offConfirmed) {
                    stopInternal(StrobeRejectionReason.TORCH_HARDWARE_UNAVAILABLE)
                } else {
                    remainingSettleFrames = settleFrames
                    _state.value = current.copy(
                        phase = StrobePhase.DISCARDING_OFF_SETTLE,
                        torchCommandedOn = false,
                        settledPairsEvaluated = pairsCount
                    )
                }
                StrobeFrameOutcome.PairEvaluated(points)
            }
        }
    }

    private suspend fun stopInternal(reason: StrobeRejectionReason) {
        runCatching { torchController.setTorchEnabled(false) }
        analyzer.reset()
        remainingSettleFrames = 0
        _state.value = StrobeSessionState(
            isActive = false,
            phase = StrobePhase.IDLE,
            torchCommandedOn = false,
            settledPairsEvaluated = pairsCount,
            lastRejectionReason = reason
        )
    }

    companion object {
        const val MIN_SETTLE_FRAMES = 2
        const val DEFAULT_SETTLE_FRAMES = 2
        const val MAX_SETTLE_FRAMES = 4
    }
}
