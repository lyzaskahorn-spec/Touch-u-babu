package com.touchloop.macro.service

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.widget.Toast
import com.touchloop.macro.R
import com.touchloop.macro.data.MacroRepository
import com.touchloop.macro.engine.GestureRecorder
import com.touchloop.macro.engine.GestureReplayer
import com.touchloop.macro.model.EngineState
import com.touchloop.macro.model.EngineStatus
import com.touchloop.macro.model.MacroRecording
import com.touchloop.macro.model.RecordedGesture
import com.touchloop.macro.model.ReplayConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MacroAccessibilityService : AccessibilityService(), FloatingPanelController.Callbacks {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private lateinit var repository: MacroRepository
    private lateinit var recorder: GestureRecorder
    private lateinit var replayer: GestureReplayer
    private lateinit var panelController: FloatingPanelController

    private var activeMacro: MacroRecording? = null
    private var recordingTickerJob: Job? = null

    private val _status = MutableStateFlow(EngineStatus())
    val status: StateFlow<EngineStatus> = _status.asStateFlow()

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this

        repository = MacroRepository(this)
        replayer = GestureReplayer(this, mainHandler)
        recorder = GestureRecorder { gesture ->
            onGestureCapturedDuringRecording(gesture)
        }

        val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        panelController = FloatingPanelController(this, wm, repository, this)

        val savedConfig = repository.loadReplayConfig()
        val lastMacro = repository.loadLastMacro()
        activeMacro = lastMacro

        _status.value = EngineStatus(
            state = EngineState.IDLE,
            activeMacroId = lastMacro?.id,
            activeMacroName = lastMacro?.name ?: getString(R.string.no_macro_loaded),
            actionCount = lastMacro?.actionCount ?: 0,
            durationMs = lastMacro?.totalDurationMs ?: 0L,
            config = savedConfig
        )
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Intentionally minimal: no window hierarchy scraping for maximum FPS & minimal CPU.
    }

    override fun onInterrupt() {
        stopAllFromNotification()
    }

    override fun onDestroy() {
        super.onDestroy()
        serviceScope.cancel()
        if (::panelController.isInitialized) {
            panelController.hidePanel()
        }
        MacroForegroundService.stop(this)
        if (instance === this) instance = null
    }

    fun showFloatingPanel() {
        panelController.showPanel()
        updateStatus { it.copy(isPanelVisible = true) }
        panelController.renderStatus(_status.value)
        MacroForegroundService.startOrUpdate(this, getString(R.string.notification_idle_text))
    }

    fun hideFloatingPanel() {
        stopAllInternal()
        panelController.hidePanel()
        updateStatus { it.copy(isPanelVisible = false) }
        MacroForegroundService.stop(this)
    }

    fun loadMacroById(macroId: String) {
        onLoadMacro(macroId)
    }

    fun getActiveMacro(): MacroRecording? = activeMacro

    fun stopAllFromNotification() {
        mainHandler.post {
            stopAllInternal()
            if (::panelController.isInitialized && panelController.isPanelShown()) {
                panelController.renderStatus(_status.value)
            }
        }
    }

    private fun stopAllInternal() {
        recordingTickerJob?.cancel()
        if (_status.value.state == EngineState.RECORDING) {
            onStopRecording()
        }
        if (_status.value.state == EngineState.REPLAYING || _status.value.state == EngineState.COUNTDOWN) {
            onStopReplay()
        }
    }

    override fun onStartRecording() {
        if (_status.value.state != EngineState.IDLE) return

        recorder.startSession()
        panelController.showCaptureOverlay()

        updateStatus {
            it.copy(
                state = EngineState.RECORDING,
                activeMacroId = null,
                activeMacroName = getString(R.string.recording_unsaved_name),
                actionCount = 0,
                durationMs = 0L,
                loopIteration = 0
            )
        }
        MacroForegroundService.startOrUpdate(this, getString(R.string.notification_recording_text))

        recordingTickerJob?.cancel()
        recordingTickerJob = serviceScope.launch {
            while (_status.value.state == EngineState.RECORDING) {
                updateStatus {
                    it.copy(
                        actionCount = recorder.getCurrentActionCount(),
                        durationMs = recorder.getElapsedSessionMs()
                    )
                }
                delay(150L)
            }
        }
    }

    override fun onStopRecording() {
        if (_status.value.state != EngineState.RECORDING) return
        recordingTickerJob?.cancel()
        panelController.hideCaptureOverlay()

        val (w, h) = panelController.getDisplayMetrics()
        val stamp = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
        val recorded = recorder.stopSession(w, h, "Gameplay $stamp")
        activeMacro = recorded

        updateStatus {
            it.copy(
                state = EngineState.IDLE,
                activeMacroId = null,
                activeMacroName = recorded.name,
                actionCount = recorded.actionCount,
                durationMs = recorded.totalDurationMs
            )
        }
        MacroForegroundService.startOrUpdate(this, getString(R.string.notification_idle_text))
    }

    override fun onPlay() {
        val macro = activeMacro
        if (macro == null || macro.gestures.isEmpty()) {
            Toast.makeText(this, R.string.record_before_play, Toast.LENGTH_SHORT).show()
            return
        }
        if (_status.value.state != EngineState.IDLE) return

        val (w, h) = panelController.getDisplayMetrics()
        val cfg = _status.value.config

        updateStatus {
            it.copy(
                state = if (cfg.startDelaySec > 0) EngineState.COUNTDOWN else EngineState.REPLAYING,
                countdownRemainingSec = cfg.startDelaySec,
                loopIteration = 0
            )
        }

        replayer.startReplay(
            macro = macro,
            config = cfg,
            screenWidthPx = w,
            screenHeightPx = h,
            onCountdownTick = { remaining ->
                mainHandler.post {
                    updateStatus {
                        it.copy(
                            state = if (remaining > 0) EngineState.COUNTDOWN else EngineState.REPLAYING,
                            countdownRemainingSec = remaining
                        )
                    }
                }
            },
            onLoopIteration = { iteration ->
                mainHandler.post {
                    updateStatus {
                        it.copy(
                            state = EngineState.REPLAYING,
                            loopIteration = iteration
                        )
                    }
                    MacroForegroundService.startOrUpdate(
                        this,
                        getString(R.string.notification_replaying_text, iteration)
                    )
                }
            },
            onFinished = {
                mainHandler.post {
                    updateStatus {
                        it.copy(
                            state = EngineState.IDLE,
                            countdownRemainingSec = 0
                        )
                    }
                    MacroForegroundService.startOrUpdate(this, getString(R.string.notification_idle_text))
                }
            }
        )
    }

    override fun onStopReplay() {
        serviceScope.launch {
            replayer.stopReplay()
            updateStatus {
                it.copy(
                    state = EngineState.IDLE,
                    countdownRemainingSec = 0
                )
            }
            MacroForegroundService.startOrUpdate(
                this@MacroAccessibilityService,
                getString(R.string.notification_idle_text)
            )
        }
    }

    override fun onToggleInfiniteLoop() {
        val next = _status.value.config.copy(infiniteLoop = !_status.value.config.infiniteLoop)
        repository.saveReplayConfig(next)
        updateStatus { it.copy(config = next) }
    }

    override fun onCycleSpeed() {
        val current = _status.value.config.speedMultiplier
        val nextSpeed = when {
            current < 0.8f -> 1.0f
            current < 1.5f -> 2.0f
            else -> 0.5f
        }
        val next = _status.value.config.copy(speedMultiplier = nextSpeed)
        repository.saveReplayConfig(next)
        updateStatus { it.copy(config = next) }
    }

    override fun onCycleStartDelay() {
        val current = _status.value.config.startDelaySec
        val nextDelay = when (current) {
            0 -> 3
            3 -> 5
            5 -> 10
            else -> 0
        }
        val next = _status.value.config.copy(startDelaySec = nextDelay)
        repository.saveReplayConfig(next)
        updateStatus { it.copy(config = next) }
    }

    override fun onSaveMacro(customName: String?) {
        val current = activeMacro
        if (current == null || current.gestures.isEmpty()) {
            Toast.makeText(this, R.string.nothing_to_save, Toast.LENGTH_SHORT).show()
            return
        }
        val toSave = if (!customName.isNullOrBlank()) current.copy(name = customName) else current
        val saved = repository.saveMacro(toSave)
        activeMacro = saved
        updateStatus {
            it.copy(
                activeMacroId = saved.id,
                activeMacroName = saved.name,
                actionCount = saved.actionCount,
                durationMs = saved.totalDurationMs
            )
        }
        Toast.makeText(this, getString(R.string.macro_saved_toast, saved.name), Toast.LENGTH_SHORT).show()
    }

    override fun onLoadMacro(macroId: String) {
        val loaded = repository.loadMacro(macroId) ?: return
        activeMacro = loaded
        repository.setLastMacroId(loaded.id)
        updateStatus {
            it.copy(
                activeMacroId = loaded.id,
                activeMacroName = loaded.name,
                actionCount = loaded.actionCount,
                durationMs = loaded.totalDurationMs
            )
        }
        Toast.makeText(this, getString(R.string.macro_loaded_toast, loaded.name), Toast.LENGTH_SHORT).show()
    }

    override fun onRawCaptureMotionEvent(event: MotionEvent) {
        recorder.onMotionEvent(event)
    }

    override fun onClosePanel() {
        hideFloatingPanel()
    }

    /**
     * Forwards the just-recorded gesture to the underlying game window by temporarily
     * marking the capture overlay untouchable during dispatchGesture, then restoring capture.
     */
    private fun onGestureCapturedDuringRecording(gesture: RecordedGesture) {
        updateStatus {
            it.copy(
                actionCount = recorder.getCurrentActionCount(),
                durationMs = recorder.getElapsedSessionMs()
            )
        }

        val (w, h) = panelController.getDisplayMetrics()
        val description = replayer.buildGestureDescription(
            gesture = gesture,
            speedMultiplier = 1.0f,
            targetWidthPx = w,
            targetHeightPx = h,
            sourceWidthPx = w,
            sourceHeightPx = h
        ) ?: return

        panelController.setCaptureOverlayTouchable(false)
        val callback = object : GestureResultCallback() {
            override fun onCompleted(gestureDescription: android.accessibilityservice.GestureDescription?) {
                if (_status.value.state == EngineState.RECORDING) {
                    panelController.setCaptureOverlayTouchable(true)
                }
            }

            override fun onCancelled(gestureDescription: android.accessibilityservice.GestureDescription?) {
                if (_status.value.state == EngineState.RECORDING) {
                    panelController.setCaptureOverlayTouchable(true)
                }
            }
        }
        val ok = dispatchGesture(description, callback, mainHandler)
        if (!ok && _status.value.state == EngineState.RECORDING) {
            panelController.setCaptureOverlayTouchable(true)
        }
    }

    private inline fun updateStatus(transform: (EngineStatus) -> EngineStatus) {
        val next = transform(_status.value)
        _status.value = next
        if (::panelController.isInitialized && panelController.isPanelShown()) {
            panelController.renderStatus(next)
        }
    }

    companion object {
        @Volatile
        var instance: MacroAccessibilityService? = null
            private set
    }
}
