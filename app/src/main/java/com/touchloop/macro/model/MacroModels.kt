package com.touchloop.macro.model

enum class EngineState {
    IDLE,
    COUNTDOWN,
    RECORDING,
    REPLAYING
}

data class TouchPoint(
    val x: Float,
    val y: Float,
    val offsetMs: Long
)

data class GestureStroke(
    val pointerId: Int,
    val startOffsetMs: Long,
    val durationMs: Long,
    val points: List<TouchPoint>
)

data class RecordedGesture(
    val index: Int,
    val delayBeforeMs: Long,
    val totalDurationMs: Long,
    val strokes: List<GestureStroke>,
    val actionLabel: String
)

data class MacroRecording(
    val id: String,
    val name: String,
    val createdAtMs: Long,
    val updatedAtMs: Long,
    val screenWidthPx: Int,
    val screenHeightPx: Int,
    val totalDurationMs: Long,
    val gestures: List<RecordedGesture>
) {
    val actionCount: Int
        get() = gestures.size
}

data class ReplayConfig(
    val infiniteLoop: Boolean = true,
    val speedMultiplier: Float = 1.0f,
    val startDelaySec: Int = 0
)

data class EngineStatus(
    val state: EngineState = EngineState.IDLE,
    val activeMacroId: String? = null,
    val activeMacroName: String = "Unsaved Recording",
    val actionCount: Int = 0,
    val durationMs: Long = 0L,
    val loopIteration: Int = 0,
    val countdownRemainingSec: Int = 0,
    val isPanelVisible: Boolean = false,
    val config: ReplayConfig = ReplayConfig()
)
