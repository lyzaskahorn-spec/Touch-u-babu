package com.touchloop.macro.engine

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.os.Handler
import android.os.Looper
import com.touchloop.macro.model.MacroRecording
import com.touchloop.macro.model.RecordedGesture
import com.touchloop.macro.model.ReplayConfig
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.max
import kotlin.math.roundToLong

class GestureReplayer(
    private val service: AccessibilityService,
    private val mainHandler: Handler = Handler(Looper.getMainLooper())
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var replayJob: Job? = null

    fun isRunning(): Boolean = replayJob?.isActive == true

    fun startReplay(
        macro: MacroRecording,
        config: ReplayConfig,
        screenWidthPx: Int,
        screenHeightPx: Int,
        onCountdownTick: (Int) -> Unit,
        onLoopIteration: (Int) -> Unit,
        onFinished: () -> Unit
    ) {
        if (macro.gestures.isEmpty()) {
            onFinished()
            return
        }

        val previous = replayJob
        replayJob = scope.launch {
            previous?.cancelAndJoin()

            val delaySeconds = config.startDelaySec.coerceAtLeast(0)
            for (sec in delaySeconds downTo 1) {
                if (!isActive) return@launch
                onCountdownTick(sec)
                delay(1000L)
            }
            onCountdownTick(0)

            val speed = config.speedMultiplier.coerceIn(0.25f, 4.0f)
            var iteration = 0

            do {
                iteration++
                onLoopIteration(iteration)

                for (gesture in macro.gestures) {
                    if (!isActive) return@launch

                    val scaledDelay = (gesture.delayBeforeMs / speed).roundToLong().coerceAtLeast(0L)
                    if (scaledDelay > 0L) {
                        delay(scaledDelay)
                    }
                    if (!isActive) return@launch

                    val description = buildGestureDescription(
                        gesture = gesture,
                        speedMultiplier = speed,
                        targetWidthPx = screenWidthPx,
                        targetHeightPx = screenHeightPx,
                        sourceWidthPx = macro.screenWidthPx,
                        sourceHeightPx = macro.screenHeightPx
                    )
                    if (description != null) {
                        dispatchAndAwait(description)
                    }
                }
            } while (isActive && config.infiniteLoop)

            onFinished()
        }
    }

    suspend fun stopReplay() {
        val job = replayJob
        replayJob = null
        job?.cancelAndJoin()
    }

    fun buildGestureDescription(
        gesture: RecordedGesture,
        speedMultiplier: Float,
        targetWidthPx: Int,
        targetHeightPx: Int,
        sourceWidthPx: Int,
        sourceHeightPx: Int
    ): GestureDescription? {
        if (gesture.strokes.isEmpty()) return null

        val scaleX = if (sourceWidthPx > 0 && targetWidthPx > 0) {
            targetWidthPx.toFloat() / sourceWidthPx.toFloat()
        } else 1f
        val scaleY = if (sourceHeightPx > 0 && targetHeightPx > 0) {
            targetHeightPx.toFloat() / sourceHeightPx.toFloat()
        } else 1f

        val maxStrokes = GestureDescription.getMaxStrokeCount().coerceAtLeast(1)
        val maxDuration = GestureDescription.getMaxGestureDuration().coerceAtLeast(1000L)
        val builder = GestureDescription.Builder()

        var addedStrokes = 0
        for (stroke in gesture.strokes.take(maxStrokes)) {
            if (stroke.points.isEmpty()) continue

            val path = Path()
            val first = stroke.points.first()
            val startX = (first.x * scaleX).coerceIn(0f, max(1f, targetWidthPx.toFloat() - 1f))
            val startY = (first.y * scaleY).coerceIn(0f, max(1f, targetHeightPx.toFloat() - 1f))
            path.moveTo(startX, startY)

            for (i in 1 until stroke.points.size) {
                val pt = stroke.points[i]
                val px = (pt.x * scaleX).coerceIn(0f, max(1f, targetWidthPx.toFloat() - 1f))
                val py = (pt.y * scaleY).coerceIn(0f, max(1f, targetHeightPx.toFloat() - 1f))
                path.lineTo(px, py)
            }

            val startOffset = (stroke.startOffsetMs / speedMultiplier)
                .roundToLong()
                .coerceIn(0L, maxDuration - 1L)
            val duration = (stroke.durationMs / speedMultiplier)
                .roundToLong()
                .coerceIn(1L, maxDuration - startOffset)

            builder.addStroke(
                GestureDescription.StrokeDescription(path, startOffset, duration)
            )
            addedStrokes++
        }

        return if (addedStrokes > 0) builder.build() else null
    }

    suspend fun dispatchAndAwait(description: GestureDescription): Boolean {
        val deferred = CompletableDeferred<Boolean>()
        val callback = object : AccessibilityService.GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) {
                if (!deferred.isCompleted) deferred.complete(true)
            }

            override fun onCancelled(gestureDescription: GestureDescription?) {
                if (!deferred.isCompleted) deferred.complete(false)
            }
        }
        mainHandler.post {
            val dispatched = service.dispatchGesture(description, callback, mainHandler)
            if (!dispatched && !deferred.isCompleted) {
                deferred.complete(false)
            }
        }
        return deferred.await()
    }
}
