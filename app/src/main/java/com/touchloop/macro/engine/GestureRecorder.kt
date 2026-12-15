package com.touchloop.macro.engine

import android.os.SystemClock
import android.util.SparseArray
import android.view.MotionEvent
import com.touchloop.macro.model.GestureStroke
import com.touchloop.macro.model.MacroRecording
import com.touchloop.macro.model.RecordedGesture
import com.touchloop.macro.model.TouchPoint
import java.util.UUID
import kotlin.math.hypot
import kotlin.math.max

/**
 * Lightweight, allocation-conscious MotionEvent recorder.
 * Captures single-touch taps, long presses, swipes, drags, and multi-touch gestures
 * with exact screen coordinates and monotonic millisecond timing.
 */
class GestureRecorder(
    private val onGestureCompleted: (RecordedGesture) -> Unit
) {
    private class ActiveStroke(
        val pointerId: Int,
        val downTimeMs: Long,
        val points: MutableList<TouchPoint>
    ) {
        var lastX: Float = 0f
        var lastY: Float = 0f
        var lastTimeMs: Long = downTimeMs
    }

    private val activeStrokes = SparseArray<ActiveStroke>(10)
    private val finishedStrokes = ArrayList<GestureStroke>(10)
    private val recordedGestures = ArrayList<RecordedGesture>(128)

    private var sessionStartTimeMs: Long = 0L
    private var lastGestureEndTimeMs: Long = 0L
    private var currentGestureStartTimeMs: Long = 0L
    private var isRecording = false

    fun startSession() {
        activeStrokes.clear()
        finishedStrokes.clear()
        recordedGestures.clear()
        val now = SystemClock.uptimeMillis()
        sessionStartTimeMs = now
        lastGestureEndTimeMs = now
        currentGestureStartTimeMs = 0L
        isRecording = true
    }

    fun stopSession(screenWidthPx: Int, screenHeightPx: Int, name: String): MacroRecording {
        isRecording = false
        activeStrokes.clear()
        finishedStrokes.clear()
        val now = System.currentTimeMillis()
        val totalDuration = max(0L, SystemClock.uptimeMillis() - sessionStartTimeMs)
        return MacroRecording(
            id = UUID.randomUUID().toString(),
            name = name,
            createdAtMs = now,
            updatedAtMs = now,
            screenWidthPx = screenWidthPx,
            screenHeightPx = screenHeightPx,
            totalDurationMs = totalDuration,
            gestures = recordedGestures.toList()
        )
    }

    fun getCurrentActionCount(): Int = recordedGestures.size

    fun getElapsedSessionMs(): Long {
        if (!isRecording) return 0L
        return max(0L, SystemClock.uptimeMillis() - sessionStartTimeMs)
    }

    fun onMotionEvent(event: MotionEvent) {
        if (!isRecording) return

        // Exact offset converts local window coordinates into absolute screen coordinates
        // for ALL pointers in multi-touch events.
        val rawOffsetX = event.rawX - event.x
        val rawOffsetY = event.rawY - event.y
        val eventTime = event.eventTime

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                activeStrokes.clear()
                finishedStrokes.clear()
                currentGestureStartTimeMs = eventTime
                addPointerDown(event, 0, rawOffsetX, rawOffsetY, eventTime)
            }

            MotionEvent.ACTION_POINTER_DOWN -> {
                val idx = event.actionIndex
                addPointerDown(event, idx, rawOffsetX, rawOffsetY, eventTime)
            }

            MotionEvent.ACTION_MOVE -> {
                // Process historical batched samples first for smooth high-Hz swipe fidelity
                val historySize = event.historySize
                for (h in 0 until historySize) {
                    val histTime = event.getHistoricalEventTime(h)
                    for (p in 0 until event.pointerCount) {
                        val pointerId = event.getPointerId(p)
                        val stroke = activeStrokes.get(pointerId) ?: continue
                        val hx = event.getHistoricalX(p, h) + rawOffsetX
                        val hy = event.getHistoricalY(p, h) + rawOffsetY
                        appendMovePoint(stroke, hx, hy, histTime)
                    }
                }
                for (p in 0 until event.pointerCount) {
                    val pointerId = event.getPointerId(p)
                    val stroke = activeStrokes.get(pointerId) ?: continue
                    val sx = event.getX(p) + rawOffsetX
                    val sy = event.getY(p) + rawOffsetY
                    appendMovePoint(stroke, sx, sy, eventTime)
                }
            }

            MotionEvent.ACTION_POINTER_UP -> {
                val idx = event.actionIndex
                finalizePointer(event, idx, rawOffsetX, rawOffsetY, eventTime)
            }

            MotionEvent.ACTION_UP -> {
                val idx = event.actionIndex
                finalizePointer(event, idx, rawOffsetX, rawOffsetY, eventTime)
                commitCurrentGesture(eventTime)
            }

            MotionEvent.ACTION_CANCEL -> {
                for (i in 0 until activeStrokes.size()) {
                    val stroke = activeStrokes.valueAt(i)
                    val duration = max(1L, eventTime - stroke.downTimeMs)
                    val startOffset = max(0L, stroke.downTimeMs - currentGestureStartTimeMs)
                    finishedStrokes.add(
                        GestureStroke(
                            pointerId = stroke.pointerId,
                            startOffsetMs = startOffset,
                            durationMs = duration,
                            points = stroke.points.toList()
                        )
                    )
                }
                activeStrokes.clear()
                if (finishedStrokes.isNotEmpty()) {
                    commitCurrentGesture(eventTime)
                }
            }
        }
    }

    private fun addPointerDown(
        event: MotionEvent,
        pointerIndex: Int,
        rawOffsetX: Float,
        rawOffsetY: Float,
        eventTime: Long
    ) {
        val pointerId = event.getPointerId(pointerIndex)
        val x = event.getX(pointerIndex) + rawOffsetX
        val y = event.getY(pointerIndex) + rawOffsetY
        val active = ActiveStroke(
            pointerId = pointerId,
            downTimeMs = eventTime,
            points = mutableListOf(TouchPoint(x, y, 0L))
        ).apply {
            lastX = x
            lastY = y
            lastTimeMs = eventTime
        }
        activeStrokes.put(pointerId, active)
    }

    private fun appendMovePoint(
        stroke: ActiveStroke,
        x: Float,
        y: Float,
        eventTime: Long
    ) {
        val dist = hypot((x - stroke.lastX).toDouble(), (y - stroke.lastY).toDouble())
        val dt = eventTime - stroke.lastTimeMs
        // Coalesce micro-jitter to keep RAM tiny during long holds & long sessions
        if (dist < 2.5 && dt < 16L) return

        val relOffset = max(0L, eventTime - stroke.downTimeMs)
        stroke.points.add(TouchPoint(x, y, relOffset))
        stroke.lastX = x
        stroke.lastY = y
        stroke.lastTimeMs = eventTime
    }

    private fun finalizePointer(
        event: MotionEvent,
        pointerIndex: Int,
        rawOffsetX: Float,
        rawOffsetY: Float,
        eventTime: Long
    ) {
        val pointerId = event.getPointerId(pointerIndex)
        val stroke = activeStrokes.get(pointerId) ?: return
        activeStrokes.remove(pointerId)

        val x = event.getX(pointerIndex) + rawOffsetX
        val y = event.getY(pointerIndex) + rawOffsetY
        val duration = max(1L, eventTime - stroke.downTimeMs)
        val lastPt = stroke.points.lastOrNull()
        if (lastPt == null || lastPt.x != x || lastPt.y != y || lastPt.offsetMs != duration) {
            stroke.points.add(TouchPoint(x, y, duration))
        }

        val startOffset = max(0L, stroke.downTimeMs - currentGestureStartTimeMs)
        finishedStrokes.add(
            GestureStroke(
                pointerId = pointerId,
                startOffsetMs = startOffset,
                durationMs = duration,
                points = stroke.points.toList()
            )
        )
    }

    private fun commitCurrentGesture(gestureEndTimeMs: Long) {
        if (finishedStrokes.isEmpty()) return

        val delayBefore = max(0L, currentGestureStartTimeMs - lastGestureEndTimeMs)
        val totalDuration = max(1L, gestureEndTimeMs - currentGestureStartTimeMs)
        val strokesSnapshot = finishedStrokes.sortedBy { it.startOffsetMs }
        val label = classifyGesture(strokesSnapshot, totalDuration)

        val gesture = RecordedGesture(
            index = recordedGestures.size,
            delayBeforeMs = delayBefore,
            totalDurationMs = totalDuration,
            strokes = strokesSnapshot,
            actionLabel = label
        )
        recordedGestures.add(gesture)
        lastGestureEndTimeMs = gestureEndTimeMs
        finishedStrokes.clear()

        onGestureCompleted(gesture)
    }

    private fun classifyGesture(strokes: List<GestureStroke>, totalDurationMs: Long): String {
        if (strokes.size > 1) return "Multi-Touch (${strokes.size}f)"
        val primary = strokes.firstOrNull() ?: return "Touch"
        val first = primary.points.firstOrNull() ?: return "Tap"
        val last = primary.points.lastOrNull() ?: return "Tap"
        val travel = hypot((last.x - first.x).toDouble(), (last.y - first.y).toDouble())
        return when {
            travel > 28.0 && totalDurationMs >= 320L -> "Drag"
            travel > 28.0 -> "Swipe"
            totalDurationMs >= 380L -> "Long Press"
            else -> "Tap"
        }
    }
}
