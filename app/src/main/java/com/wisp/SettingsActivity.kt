package com.wisp

import android.content.res.ColorStateList
import android.os.Bundle
import android.view.View
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import com.google.android.material.slider.Slider
import com.wisp.repository.ConfigRepository
import com.wisp.update.ForegroundUpdateManager
import com.wisp.utils.ThemeManager

class SettingsActivity : AppCompatActivity() {
    private val themeManager by lazy { ThemeManager(this) }
    private val configRepository by lazy { ConfigRepository(this) }
    private val updateManager by lazy {
        ForegroundUpdateManager(
            context = this,
            owner = "MrCECECE",
            repo = "Wisp",
            currentVersionName = BuildConfig.VERSION_NAME
        )
    }

    /** Варианты частоты автообновления конфигов. */
    private val configIntervalOptions = listOf(
        15L * 60 * 1000,
        30L * 60 * 1000,
        60L * 60 * 1000,
        3L * 60 * 60 * 1000,
        6L * 60 * 60 * 1000,
        12L * 60 * 60 * 1000,
        24L * 60 * 60 * 1000
    )

    /** Варианты частоты автопроверки обновлений приложения. */
    private val intervalOptions = listOf(
        60L * 60 * 1000,
        3L * 60 * 60 * 1000,
        6L * 60 * 60 * 1000,
        12L * 60 * 60 * 1000,
        24L * 60 * 60 * 1000,
        3L * 24 * 60 * 60 * 1000,
        7L * 24 * 60 * 60 * 1000
    )

    private lateinit var sliderConfigInterval: Slider
    private lateinit var tvConfigIntervalValue: TextView
    private lateinit var sliderUpdateInterval: Slider
    private lateinit var tvUpdateIntervalValue: TextView
    private lateinit var btnCheckUpdates: View
    private lateinit var tvCheckUpdates: TextView
    private lateinit var tvInstallPermissionStatus: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)
        setupEdgeToEdge()

        findViewById<TextView>(R.id.tvVersionValue).text =
            "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})"
        findViewById<View>(R.id.btnBack).setOnClickListener { finish() }
        setupThemeSwitch()
        setupUpdateSection()
    }

    private fun setupEdgeToEdge() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val root = findViewById<View>(R.id.root)
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
    }

    private fun setupThemeSwitch() {
        val buttons = listOf(
            findViewById<ImageButton>(R.id.btnThemeLight) to AppCompatDelegate.MODE_NIGHT_NO,
            findViewById<ImageButton>(R.id.btnThemeSystem) to AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM,
            findViewById<ImageButton>(R.id.btnThemeDark) to AppCompatDelegate.MODE_NIGHT_YES
        )
        val activeColor = ContextCompat.getColor(this, R.color.accent)
        val idleColor = ContextCompat.getColor(this, R.color.text_tertiary)
        val currentMode = themeManager.getSavedTheme()

        buttons.forEach { (button, mode) ->
            val selected = currentMode == mode
            button.setBackgroundResource(if (selected) R.drawable.bg_segment_thumb else 0)
            button.imageTintList = ColorStateList.valueOf(if (selected) activeColor else idleColor)
            button.setOnClickListener {
                themeManager.applyTheme(mode)
                updateThemeSelection(buttons, mode, activeColor, idleColor)
            }
        }
    }

    private fun updateThemeSelection(
        buttons: List<Pair<ImageButton, Int>>,
        mode: Int,
        activeColor: Int,
        idleColor: Int
    ) {
        buttons.forEach { (button, buttonMode) ->
            val selected = mode == buttonMode
            button.setBackgroundResource(if (selected) R.drawable.bg_segment_thumb else 0)
            button.imageTintList = ColorStateList.valueOf(if (selected) activeColor else idleColor)
        }
    }

    private fun setupUpdateSection() {
        sliderConfigInterval = findViewById(R.id.sliderConfigInterval)
        tvConfigIntervalValue = findViewById(R.id.tvConfigIntervalValue)
        sliderUpdateInterval = findViewById(R.id.sliderUpdateInterval)
        tvUpdateIntervalValue = findViewById(R.id.tvUpdateIntervalValue)
        btnCheckUpdates = findViewById(R.id.btnCheckUpdates)
        tvCheckUpdates = findViewById(R.id.tvCheckUpdates)
        tvInstallPermissionStatus = findViewById(R.id.tvInstallPermissionStatus)

        val savedConfigInterval = configRepository.getAutoRefreshIntervalMs()
        val savedConfigIndex = closestIndex(configIntervalOptions, savedConfigInterval)
        sliderConfigInterval.value = savedConfigIndex.toFloat()
        tvConfigIntervalValue.text = configIntervalLabel(savedConfigIndex)
        sliderConfigInterval.addOnChangeListener { _, value, fromUser ->
            val index = value.toInt().coerceIn(0, configIntervalOptions.lastIndex)
            tvConfigIntervalValue.text = configIntervalLabel(index)
            if (fromUser) {
                configRepository.setAutoRefreshIntervalMs(configIntervalOptions[index])
            }
        }

        val savedInterval = ForegroundUpdateManager.getCheckIntervalMs(this)
        val savedIndex = closestIndex(intervalOptions, savedInterval)
        sliderUpdateInterval.value = savedIndex.toFloat()
        tvUpdateIntervalValue.text = intervalLabel(savedIndex)

        sliderUpdateInterval.addOnChangeListener { _, value, fromUser ->
            val index = value.toInt().coerceIn(0, intervalOptions.lastIndex)
            tvUpdateIntervalValue.text = intervalLabel(index)
            if (fromUser) {
                ForegroundUpdateManager.setCheckIntervalMs(this, intervalOptions[index])
            }
        }

        btnCheckUpdates.setOnClickListener { checkForUpdatesManually() }
        findViewById<View>(R.id.rowInstallPermission).setOnClickListener {
            ForegroundUpdateManager.openInstallPermissionSettings(this)
        }
    }

    private fun closestIndex(options: List<Long>, intervalMs: Long): Int {
        val exact = options.indexOfFirst { it == intervalMs }
        if (exact >= 0) return exact
        return options.indices.minByOrNull { kotlin.math.abs(options[it] - intervalMs) } ?: 0
    }

    private fun configIntervalLabel(index: Int): String = when (index) {
        0 -> "каждые 15 минут"
        1 -> "каждые 30 минут"
        2 -> "каждый час"
        3 -> "каждые 3 часа"
        4 -> "каждые 6 часов"
        5 -> "каждые 12 часов"
        else -> "раз в сутки"
    }

    private fun intervalLabel(index: Int): String = when (index) {
        0 -> "каждый час"
        1 -> "каждые 3 часа"
        2 -> "каждые 6 часов"
        3 -> "каждые 12 часов"
        4 -> "раз в сутки"
        5 -> "раз в 3 дня"
        else -> "раз в неделю"
    }

    private fun checkForUpdatesManually() {
        if (!btnCheckUpdates.isEnabled) return
        btnCheckUpdates.isEnabled = false
        tvCheckUpdates.text = "Проверяем…"

        updateManager.checkForUpdate(
            scope = lifecycleScope,
            force = true,
            onDone = { found ->
                if (isFinishing || isDestroyed) return@checkForUpdate
                resetCheckButton()
                if (!found) {
                    Toast.makeText(this, "У вас последняя версия", Toast.LENGTH_SHORT).show()
                }
            },
            onResult = { tag, url, changelog ->
                if (isFinishing || isDestroyed) return@checkForUpdate
                resetCheckButton()
                showUpdateDialog(tag, url, changelog)
            }
        )
    }

    private fun resetCheckButton() {
        btnCheckUpdates.isEnabled = true
        tvCheckUpdates.text = "Проверить обновления"
    }

    private fun showUpdateDialog(tag: String, url: String, changelog: String) {
        AlertDialog.Builder(this)
            .setTitle("Доступно обновление: $tag")
            .setMessage(changelog.ifBlank { "Исправления и улучшения" })
            .setPositiveButton("Скачать") { _, _ -> downloadAndInstall(url) }
            .setNegativeButton("Позже", null)
            .show()
    }

    private fun downloadAndInstall(url: String) {
        val progressText = TextView(this).apply {
            text = "Загрузка…"
            setPadding(48, 32, 48, 8)
        }
        val progressBar = ProgressBar(
            this,
            null,
            android.R.attr.progressBarStyleHorizontal
        ).apply {
            max = 100
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(48, 0, 48, 32) }
        }
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(progressText)
            addView(progressBar)
        }
        val dialog = AlertDialog.Builder(this)
            .setView(layout)
            .setCancelable(false)
            .create()
        dialog.show()

        updateManager.downloadApk(
            url = url,
            onProgress = { percent ->
                if (percent >= 0) {
                    progressBar.progress = percent
                    progressText.text = "Загрузка: $percent%"
                }
            },
            onSuccess = { file ->
                dialog.dismiss()
                if (isFinishing || isDestroyed) return@downloadApk
                if (!updateManager.installApk(file)) {
                    Toast.makeText(
                        this,
                        "Разрешите установку из неизвестных источников",
                        Toast.LENGTH_LONG
                    ).show()
                }
            },
            onError = { e ->
                dialog.dismiss()
                if (isFinishing || isDestroyed) return@downloadApk
                Toast.makeText(
                    this,
                    "Ошибка загрузки: ${e.message}",
                    Toast.LENGTH_LONG
                ).show()
            },
            scope = lifecycleScope
        )
    }

    private fun updateInstallPermissionStatus() {
        val allowed = ForegroundUpdateManager.canInstallPackages(this)
        tvInstallPermissionStatus.text = if (allowed) "Разрешено" else "Запрещено"
        tvInstallPermissionStatus.setTextColor(
            ContextCompat.getColor(this, if (allowed) R.color.accent else R.color.danger)
        )
    }

    override fun onResume() {
        super.onResume()
        updateInstallPermissionStatus()
    }

    override fun onDestroy() {
        updateManager.onDestroy()
        super.onDestroy()
    }
}
