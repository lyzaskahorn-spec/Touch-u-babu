package com.touchloop.macro.service

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.PixelFormat
import android.os.Build
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import com.touchloop.macro.R
import com.touchloop.macro.data.MacroRepository
import com.touchloop.macro.model.EngineState
import com.touchloop.macro.model.EngineStatus
import com.touchloop.macro.model.MacroRecording
import java.util.Locale
import kotlin.math.abs

class FloatingPanelController(
    private val context: Context,
    private val windowManager: WindowManager,
    private val repository: MacroRepository,
    private val callbacks: Callbacks
) {
    interface Callbacks {
        fun onStartRecording()
        fun onStopRecording()
        fun onPlay()
        fun onStopReplay()
        fun onToggleInfiniteLoop()
        fun onCycleSpeed()
        fun onCycleStartDelay()
        fun onSaveMacro(customName: String?)
        fun onLoadMacro(macroId: String)
        fun onRawCaptureMotionEvent(event: MotionEvent)
        fun onClosePanel()
    }

    private var captureView: View? = null
    private var captureParams: WindowManager.LayoutParams? = null

    private var panelView: View? = null
    private var panelParams: WindowManager.LayoutParams? = null
    private var pickerView: View? = null

    private var isExpanded = true
    private var isCaptureTouchable = false

    private val windowType: Int
        get() = WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY

    fun getDisplayMetrics(): Pair<Int, Int> {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = windowManager.currentWindowMetrics.bounds
            bounds.width() to bounds.height()
        } else {
            @Suppress("DEPRECATION")
            val dm = DisplayMetrics().also { windowManager.defaultDisplay.getRealMetrics(it) }
            dm.widthPixels to dm.heightPixels
        }
    }

    @SuppressLint("ClickableViewAccessibility", "InflateParams")
    fun showPanel() {
        if (panelView != null) return

        val (screenW, screenH) = getDisplayMetrics()
        val (savedX, savedY) = repository.getPanelPosition(24, (screenH * 0.22f).toInt())

        val view = LayoutInflater.from(context).inflate(R.layout.floating_control_panel, null)
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            windowType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = savedX.coerceIn(0, (screenW - 200).coerceAtLeast(0))
            y = savedY.coerceIn(0, (screenH - 200).coerceAtLeast(0))
        }

        wirePanelControls(view, params)
        windowManager.addView(view, params)
        panelView = view
        panelParams = params
    }

    fun hidePanel() {
        hideCaptureOverlay()
        hidePickerOverlay()
        panelView?.let {
            runCatching { windowManager.removeView(it) }
        }
        panelView = null
        panelParams = null
    }

    fun isPanelShown(): Boolean = panelView != null

    @SuppressLint("ClickableViewAccessibility")
    fun showCaptureOverlay() {
        if (captureView != null) {
            setCaptureOverlayTouchable(true)
            return
        }

        val overlay = View(context).apply {
            setBackgroundColor(0x0A000000) // Subtle 4% scrim signals active touch capture
            setOnTouchListener { _, event ->
                callbacks.onRawCaptureMotionEvent(event)
                true
            }
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            windowType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }

        // Add capture overlay BEFORE re-ordering floating panel above it
        windowManager.addView(overlay, params)
        captureView = overlay
        captureParams = params
        isCaptureTouchable = true

        // Re-add floating panel on top so Stop Recording remains clickable!
        val currentPanel = panelView
        val currentPanelParams = panelParams
        if (currentPanel != null && currentPanelParams != null) {
            runCatching {
                windowManager.removeViewImmediate(currentPanel)
                windowManager.addView(currentPanel, currentPanelParams)
            }
        }
    }

    fun setCaptureOverlayTouchable(touchable: Boolean) {
        val view = captureView ?: return
        val params = captureParams ?: return
        if (isCaptureTouchable == touchable) return
        isCaptureTouchable = touchable
        params.flags = if (touchable) {
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
        } else {
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
        }
        runCatching { windowManager.updateViewLayout(view, params) }
    }

    fun hideCaptureOverlay() {
        captureView?.let { runCatching { windowManager.removeView(it) } }
        captureView = null
        captureParams = null
        isCaptureTouchable = false
    }

    fun renderStatus(status: EngineStatus) {
        val view = panelView ?: return

        val tvState = view.findViewById<TextView>(R.id.tvPanelState)
        val tvMetrics = view.findViewById<TextView>(R.id.tvPanelMetrics)
        val tvMacroName = view.findViewById<TextView>(R.id.tvPanelMacroName)

        val btnStartRec = view.findViewById<Button>(R.id.btnStartRecording)
        val btnStopRec = view.findViewById<Button>(R.id.btnStopRecording)
        val btnPlay = view.findViewById<Button>(R.id.btnPlay)
        val btnStopPlay = view.findViewById<Button>(R.id.btnStopReplay)
        val btnLoop = view.findViewById<Button>(R.id.btnLoopToggle)
        val btnSpeed = view.findViewById<Button>(R.id.btnSpeedCycle)
        val btnDelay = view.findViewById<Button>(R.id.btnDelayCycle)
        val btnSave = view.findViewById<Button>(R.id.btnSaveMacro)
        val btnLoad = view.findViewById<Button>(R.id.btnLoadMacro)

        tvMacroName.text = status.activeMacroName
        tvState.text = when (status.state) {
            EngineState.IDLE -> "IDLE"
            EngineState.COUNTDOWN -> "START IN ${status.countdownRemainingSec}s"
            EngineState.RECORDING -> "RECORDING"
            EngineState.REPLAYING -> if (status.config.infiniteLoop) {
                "REPLAY LOOP #${status.loopIteration}"
            } else {
                "REPLAYING"
            }
        }

        val durationText = formatDuration(status.durationMs)
        tvMetrics.text = String.format(
            Locale.US,
            "%d actions · %s",
            status.actionCount,
            durationText
        )

        val isIdle = status.state == EngineState.IDLE
        val isRec = status.state == EngineState.RECORDING
        val isPlaying = status.state == EngineState.REPLAYING || status.state == EngineState.COUNTDOWN

        btnStartRec.isEnabled = isIdle
        btnStopRec.isEnabled = isRec
        btnPlay.isEnabled = isIdle && status.actionCount > 0
        btnStopPlay.isEnabled = isPlaying
        btnSave.isEnabled = isIdle && status.actionCount > 0
        btnLoad.isEnabled = isIdle

        btnLoop.text = if (status.config.infiniteLoop) "Loop: ON" else "Loop: OFF"
        btnSpeed.text = "${formatSpeed(status.config.speedMultiplier)}x"
        btnDelay.text = "Delay: ${status.config.startDelaySec}s"
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun wirePanelControls(view: View, params: WindowManager.LayoutParams) {
        val dragHandle = view.findViewById<View>(R.id.panelDragHandle)
        val bodyContainer = view.findViewById<LinearLayout>(R.id.panelBody)
        val btnCollapse = view.findViewById<ImageButton>(R.id.btnToggleCollapse)
        val btnClose = view.findViewById<ImageButton>(R.id.btnClosePanel)

        dragHandle.setOnTouchListener(object : View.OnTouchListener {
            private var startX = 0
            private var startY = 0
            private var touchStartX = 0f
            private var touchStartY = 0f
            private var moved = false

            override fun onTouch(v: View, event: MotionEvent): Boolean {
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        startX = params.x
                        startY = params.y
                        touchStartX = event.rawX
                        touchStartY = event.rawY
                        moved = false
                        return true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = (event.rawX - touchStartX).toInt()
                        val dy = (event.rawY - touchStartY).toInt()
                        if (abs(dx) > 6 || abs(dy) > 6) moved = true
                        val (screenW, screenH) = getDisplayMetrics()
                        params.x = (startX + dx).coerceIn(0, (screenW - view.width).coerceAtLeast(0))
                        params.y = (startY + dy).coerceIn(0, (screenH - view.height).coerceAtLeast(0))
                        windowManager.updateViewLayout(view, params)
                        return true
                    }
                    MotionEvent.ACTION_UP -> {
                        if (moved) {
                            repository.savePanelPosition(params.x, params.y)
                        }
                        return true
                    }
                }
                return false
            }
        })

        btnCollapse.setOnClickListener {
            isExpanded = !isExpanded
            bodyContainer.visibility = if (isExpanded) View.VISIBLE else View.GONE
            btnCollapse.setImageResource(
                if (isExpanded) R.drawable.ic_collapse else R.drawable.ic_expand
            )
        }

        btnClose.setOnClickListener { callbacks.onClosePanel() }

        view.findViewById<Button>(R.id.btnStartRecording).setOnClickListener {
            callbacks.onStartRecording()
        }
        view.findViewById<Button>(R.id.btnStopRecording).setOnClickListener {
            callbacks.onStopRecording()
        }
        view.findViewById<Button>(R.id.btnPlay).setOnClickListener {
            callbacks.onPlay()
        }
        view.findViewById<Button>(R.id.btnStopReplay).setOnClickListener {
            callbacks.onStopReplay()
        }
        view.findViewById<Button>(R.id.btnLoopToggle).setOnClickListener {
            callbacks.onToggleInfiniteLoop()
        }
        view.findViewById<Button>(R.id.btnSpeedCycle).setOnClickListener {
            callbacks.onCycleSpeed()
        }
        view.findViewById<Button>(R.id.btnDelayCycle).setOnClickListener {
            callbacks.onCycleStartDelay()
        }
        view.findViewById<Button>(R.id.btnSaveMacro).setOnClickListener {
            showSavePromptOverlay()
        }
        view.findViewById<Button>(R.id.btnLoadMacro).setOnClickListener {
            showMacroPickerOverlay(repository.listMacros())
        }
    }

    @SuppressLint("InflateParams")
    private fun showSavePromptOverlay() {
        hidePickerOverlay()
        val dialogView = LayoutInflater.from(context).inflate(R.layout.dialog_macro_picker, null)
        val tvTitle = dialogView.findViewById<TextView>(R.id.tvPickerTitle)
        val inputName = dialogView.findViewById<EditText>(R.id.etMacroName)
        val listView = dialogView.findViewById<ListView>(R.id.lvSavedMacros)
        val btnConfirm = dialogView.findViewById<Button>(R.id.btnPickerPrimary)
        val btnCancel = dialogView.findViewById<Button>(R.id.btnPickerCancel)

        tvTitle.text = context.getString(R.string.save_macro_title)
        inputName.visibility = View.VISIBLE
        listView.visibility = View.GONE
        btnConfirm.visibility = View.VISIBLE
        btnConfirm.text = context.getString(R.string.action_save)

        btnConfirm.setOnClickListener {
            val entered = inputName.text?.toString()?.trim()
            callbacks.onSaveMacro(entered?.ifEmpty { null })
            hidePickerOverlay()
        }
        btnCancel.setOnClickListener { hidePickerOverlay() }

        addFocusableOverlay(dialogView)
    }

    @SuppressLint("InflateParams")
    private fun showMacroPickerOverlay(macros: List<MacroRecording>) {
        hidePickerOverlay()
        if (macros.isEmpty()) {
            Toast.makeText(context, R.string.no_saved_macros, Toast.LENGTH_SHORT).show()
            return
        }

        val dialogView = LayoutInflater.from(context).inflate(R.layout.dialog_macro_picker, null)
        val tvTitle = dialogView.findViewById<TextView>(R.id.tvPickerTitle)
        val inputName = dialogView.findViewById<EditText>(R.id.etMacroName)
        val listView = dialogView.findViewById<ListView>(R.id.lvSavedMacros)
        val btnConfirm = dialogView.findViewById<Button>(R.id.btnPickerPrimary)
        val btnCancel = dialogView.findViewById<Button>(R.id.btnPickerCancel)

        tvTitle.text = context.getString(R.string.load_macro_title)
        inputName.visibility = View.GONE
        listView.visibility = View.VISIBLE
        btnConfirm.visibility = View.GONE

        val labels = macros.map { m ->
            "${m.name} (${m.actionCount} actions · ${formatDuration(m.totalDurationMs)})"
        }
        listView.adapter = ArrayAdapter(context, android.R.layout.simple_list_item_1, labels)
        listView.setOnItemClickListener { _, _, position, _ ->
            callbacks.onLoadMacro(macros[position].id)
            hidePickerOverlay()
        }
        btnCancel.setOnClickListener { hidePickerOverlay() }

        addFocusableOverlay(dialogView)
    }

    private fun addFocusableOverlay(view: View) {
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            windowType,
            WindowManager.LayoutParams.FLAG_DIM_BEHIND,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.CENTER
            dimAmount = 0.45f
        }
        windowManager.addView(view, params)
        pickerView = view
    }

    private fun hidePickerOverlay() {
        pickerView?.let { runCatching { windowManager.removeView(it) } }
        pickerView = null
    }

    private fun formatDuration(ms: Long): String {
        val totalSeconds = ms / 1000
        val mins = totalSeconds / 60
        val secs = totalSeconds % 60
        val tenths = (ms % 1000) / 100
        return String.format(Locale.US, "%02d:%02d.%d", mins, secs, tenths)
    }

    private fun formatSpeed(speed: Float): String {
        return if (speed == speed.toInt().toFloat()) {
            speed.toInt().toString()
        } else {
            String.format(Locale.US, "%.1f", speed)
        }
    }
}
