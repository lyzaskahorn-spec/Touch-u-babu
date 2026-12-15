package com.touchloop.macro.ui

import android.Manifest
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.accessibility.AccessibilityManager
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.touchloop.macro.R
import com.touchloop.macro.data.MacroRepository
import com.touchloop.macro.model.MacroRecording
import com.touchloop.macro.service.MacroAccessibilityService
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private lateinit var repository: MacroRepository
    private lateinit var macroAdapter: MacroAdapter

    private lateinit var tvAccessibilityStatus: TextView
    private lateinit var tvOverlayStatus: TextView
    private lateinit var tvNotificationStatus: TextView
    private lateinit var tvEmptyMacros: TextView
    private lateinit var btnAccessibility: Button
    private lateinit var btnOverlay: Button
    private lateinit var btnNotification: Button
    private lateinit var btnToggleFloatingPanel: Button
    private var statusObserverJob: kotlinx.coroutines.Job? = null

    private val requestNotificationLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { refreshPermissionsUi() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        repository = MacroRepository(this)
        bindViews()
        setupMacroList()
    }

    override fun onResume() {
        super.onResume()
        refreshPermissionsUi()
        observeServiceStatus()
        reloadMacroList()
    }

    private fun bindViews() {
        tvAccessibilityStatus = findViewById(R.id.tvAccessibilityStatus)
        tvOverlayStatus = findViewById(R.id.tvOverlayStatus)
        tvNotificationStatus = findViewById(R.id.tvNotificationStatus)
        tvEmptyMacros = findViewById(R.id.tvEmptyMacros)

        btnAccessibility = findViewById(R.id.btnEnableAccessibility)
        btnOverlay = findViewById(R.id.btnEnableOverlay)
        btnNotification = findViewById(R.id.btnEnableNotification)
        btnToggleFloatingPanel = findViewById(R.id.btnToggleFloatingPanel)

        btnAccessibility.setOnClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }

        btnOverlay.setOnClickListener {
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")
            )
            startActivity(intent)
        }

        btnNotification.setOnClickListener {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                requestNotificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }

        btnToggleFloatingPanel.setOnClickListener {
            val service = MacroAccessibilityService.instance
            if (service == null || !isAccessibilityEnabled()) {
                Toast.makeText(this, R.string.enable_accessibility_first, Toast.LENGTH_LONG).show()
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                return@setOnClickListener
            }

            if (service.status.value.isPanelVisible) {
                service.hideFloatingPanel()
            } else {
                service.showFloatingPanel()
                Toast.makeText(this, R.string.panel_launched_hint, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun setupMacroList() {
        macroAdapter = MacroAdapter(
            onLoad = { macro ->
                val service = MacroAccessibilityService.instance
                if (service != null) {
                    service.loadMacroById(macro.id)
                } else {
                    repository.setLastMacroId(macro.id)
                    Toast.makeText(
                        this,
                        getString(R.string.macro_loaded_toast, macro.name),
                        Toast.LENGTH_SHORT
                    ).show()
                }
                reloadMacroList()
            },
            onRename = { macro -> showRenameDialog(macro) },
            onDelete = { macro -> showDeleteDialog(macro) }
        )

        findViewById<RecyclerView>(R.id.rvMacros).apply {
            layoutManager = LinearLayoutManager(this@MainActivity)
            adapter = macroAdapter
        }
    }

    private fun observeServiceStatus() {
        val service = MacroAccessibilityService.instance ?: return
        if (statusObserverJob?.isActive == true) return
        statusObserverJob = lifecycleScope.launch {
            service.status.collect { status ->
                btnToggleFloatingPanel.text = if (status.isPanelVisible) {
                    getString(R.string.hide_floating_panel)
                } else {
                    getString(R.string.launch_floating_panel)
                }
                reloadMacroList()
            }
        }
    }

    private fun refreshPermissionsUi() {
        val a11yOk = isAccessibilityEnabled()
        tvAccessibilityStatus.text = if (a11yOk) {
            getString(R.string.status_granted)
        } else {
            getString(R.string.status_required)
        }
        btnAccessibility.isEnabled = !a11yOk

        val overlayOk = Settings.canDrawOverlays(this)
        tvOverlayStatus.text = if (overlayOk) {
            getString(R.string.status_granted)
        } else {
            getString(R.string.status_optional_recommended)
        }
        btnOverlay.isEnabled = !overlayOk

        val notifOk = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
        tvNotificationStatus.text = if (notifOk) {
            getString(R.string.status_granted)
        } else {
            getString(R.string.status_required_android13)
        }
        btnNotification.isEnabled = !notifOk

        val panelVisible = MacroAccessibilityService.instance?.status?.value?.isPanelVisible == true
        btnToggleFloatingPanel.text = if (panelVisible) {
            getString(R.string.hide_floating_panel)
        } else {
            getString(R.string.launch_floating_panel)
        }
    }

    private fun reloadMacroList() {
        val macros = repository.listMacros()
        val activeId = MacroAccessibilityService.instance?.getActiveMacro()?.id
            ?: repository.getLastMacroId()
        macroAdapter.submitList(macros, activeId)
        tvEmptyMacros.visibility = if (macros.isEmpty()) android.view.View.VISIBLE else android.view.View.GONE
    }

    private fun showRenameDialog(macro: MacroRecording) {
        val input = EditText(this).apply {
            setText(macro.name)
            setSelection(macro.name.length)
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.rename_macro_title)
            .setView(input)
            .setPositiveButton(R.string.action_save) { _, _ ->
                val newName = input.text.toString().trim()
                if (newName.isNotEmpty()) {
                    repository.renameMacro(macro.id, newName)
                    if (MacroAccessibilityService.instance?.getActiveMacro()?.id == macro.id) {
                        MacroAccessibilityService.instance?.loadMacroById(macro.id)
                    }
                    reloadMacroList()
                }
            }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    private fun showDeleteDialog(macro: MacroRecording) {
        AlertDialog.Builder(this)
            .setTitle(R.string.delete_macro_title)
            .setMessage(getString(R.string.delete_macro_confirm, macro.name))
            .setPositiveButton(R.string.action_delete) { _, _ ->
                repository.deleteMacro(macro.id)
                reloadMacroList()
            }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    private fun isAccessibilityEnabled(): Boolean {
        val am = getSystemService(Context.ACCESSIBILITY_SERVICE) as AccessibilityManager
        val enabledServices = am.getEnabledAccessibilityServiceList(
            AccessibilityServiceInfo.FEEDBACK_GENERIC
        )
        val expectedPackage = packageName
        return enabledServices.any { info ->
            info.resolveInfo?.serviceInfo?.packageName == expectedPackage
        }
    }
}
