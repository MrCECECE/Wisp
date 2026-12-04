package com.wisp

import android.app.Dialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Bundle
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.wisp.model.ConfigItem
import com.wisp.network.HttpClient
import com.wisp.network.InternetChecker
import com.wisp.network.SubscriptionFetcher
import com.wisp.repository.ConfigRepository
import com.wisp.update.AutoRefreshPolicy
import com.wisp.update.ForegroundUpdateManager
import com.wisp.utils.DateUtils
import com.wisp.utils.HtmlParser
import com.wisp.utils.ThemeManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : AppCompatActivity() {
    private lateinit var webView: WebView
    private lateinit var btnDone: View
    private lateinit var btnClose: View
    private lateinit var btnThemeLight: ImageButton
    private lateinit var btnThemeSystem: ImageButton
    private lateinit var btnThemeDark: ImageButton
    private lateinit var listContainer: LinearLayout
    private lateinit var listScroll: View
    private lateinit var emptyState: View
    private lateinit var contentArea: View
    private lateinit var btnAdd: View
    private lateinit var webViewButtons: LinearLayout
    private lateinit var wvTopBar: View
    private lateinit var tvWvUrl: TextView
    private lateinit var btnWvTopClose: View
    private lateinit var btnWvRefresh: View
    private lateinit var btnSettings: View
    private lateinit var bannerOldVersion: TextView

    companion object {
        /** Пакеты предыдущих версий приложения (до переименования пакета) */
        private val LEGACY_PACKAGES = arrayOf("com.example.wisp", "com.example.wisp.debug")

        /**
         * Забирает текст страницы из WebView. Кроме <pre>/<code>/<textarea>
         * (туда Chrome кладёт text/plain) используется body.innerText —
         * он покрывает HTML-страницы, отрисованные скриптами.
         */
        private const val EXTRACT_PAGE_JS =
            "(function(){var p=[];document.querySelectorAll('pre,code,textarea').forEach(function(e){p.push(e.value!==undefined?e.value:e.textContent);});if(p.length===0&&document.body){p.push(document.body.innerText);}return p.join('\\n');})()"

        /**
         * При полусотне источников качать все каждые 15 минут — это десятки
         * мегабайт трафика. За цикл обновляем порцию самых старых подписок,
         * поэтому каждая всё равно обновляется, но без перегрузки сети.
         */
        private const val REFRESH_BATCH = 6
        private const val REFRESH_CONCURRENCY = 3
    }

    private lateinit var updateManager: ForegroundUpdateManager
    private val themeManager by lazy { ThemeManager(this) }
    private val configRepository by lazy { ConfigRepository(this) }
    private val configs = mutableListOf<ConfigItem>()
    private var currentConfig: ConfigItem? = null
    private var currentConfigView: View? = null
    private var downloadDialog: AlertDialog? = null
    private val internetChecker by lazy { InternetChecker(HttpClient.client) }
    private val subscriptionFetcher by lazy { SubscriptionFetcher(HttpClient.client) }
    private var autoRefreshJob: Job? = null
    private var autoRefreshLoop: Job? = null
    private var isForeground = false
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    private val webViewBackCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            exitWebView()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        setupEdgeToEdge()

        initViews()
        setupThemeButtons()
        setupAddButton()
        setupSettingsButton()
        checkLegacyInstall()
        setupWebView()
        onBackPressedDispatcher.addCallback(this, webViewBackCallback)

        updateManager = ForegroundUpdateManager(
            context = this,
            owner = "MrCECECE",
            repo = "Wisp",
            currentVersionName = BuildConfig.VERSION_NAME
        )

        // APK прошлой установки мог остаться — чистим до новой проверки обновлений
        updateManager.cleanupOldApk()

        configRepository.loadDefaultsIfNeeded()
        loadConfigs()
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

    private fun initViews() {
        webView = findViewById(R.id.webView)
        btnDone = findViewById(R.id.btnDone)
        btnClose = findViewById(R.id.btnClose)
        btnThemeLight = findViewById(R.id.btnThemeLight)
        btnThemeSystem = findViewById(R.id.btnThemeSystem)
        btnThemeDark = findViewById(R.id.btnThemeDark)
        listContainer = findViewById(R.id.listContainer)
        listScroll = findViewById(R.id.listScroll)
        emptyState = findViewById(R.id.emptyState)
        contentArea = findViewById(R.id.contentArea)
        btnAdd = findViewById(R.id.btnAdd)
        webViewButtons = findViewById(R.id.webViewButtons)
        wvTopBar = findViewById(R.id.wvTopBar)
        tvWvUrl = findViewById(R.id.tvWvUrl)
        btnWvTopClose = findViewById(R.id.btnWvTopClose)
        btnWvRefresh = findViewById(R.id.btnWvRefresh)
        btnSettings = findViewById(R.id.btnSettings)
        bannerOldVersion = findViewById(R.id.bannerOldVersion)
    }

    private fun setupThemeButtons() {
        val currentMode = themeManager.getSavedTheme()
        updateThemeButtons(currentMode)
        btnThemeLight.setOnClickListener { applyAppTheme(AppCompatDelegate.MODE_NIGHT_NO) }
        btnThemeSystem.setOnClickListener { applyAppTheme(AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM) }
        btnThemeDark.setOnClickListener { applyAppTheme(AppCompatDelegate.MODE_NIGHT_YES) }
    }

    private fun updateThemeButtons(mode: Int) {
        val buttons = listOf(
            btnThemeLight to AppCompatDelegate.MODE_NIGHT_NO,
            btnThemeSystem to AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM,
            btnThemeDark to AppCompatDelegate.MODE_NIGHT_YES
        )
        val activeColor = ContextCompat.getColor(this, R.color.accent)
        val idleColor = ContextCompat.getColor(this, R.color.text_tertiary)
        buttons.forEach { (button, buttonMode) ->
            val selected = mode == buttonMode
            button.setBackgroundResource(if (selected) R.drawable.bg_segment_thumb else 0)
            button.imageTintList =
                ColorStateList.valueOf(if (selected) activeColor else idleColor)
        }
    }

    private fun applyAppTheme(mode: Int) {
        themeManager.applyTheme(mode)
        updateThemeButtons(mode)
    }

    private fun setupAddButton() {
        btnAdd.setOnClickListener { showAddDialog() }
    }

    private fun setupSettingsButton() {
        btnSettings.setOnClickListener {
            startActivity(android.content.Intent(this, SettingsActivity::class.java))
        }
    }

    /**
     * Показывает баннер, если на устройстве ещё стоит старая версия.
     * Проверяются оба варианта старого пакета: release (com.example.wisp)
     * и debug (com.example.wisp.debug) — у debug-сборок был суффикс .debug
     */
    private fun checkLegacyInstall() {
        val legacyInstalled = LEGACY_PACKAGES.any { pkg ->
            try {
                @Suppress("DEPRECATION")
                packageManager.getPackageInfo(pkg, 0)
                true
            } catch (_: PackageManager.NameNotFoundException) {
                false
            }
        }
        if (legacyInstalled) bannerOldVersion.visibility = View.VISIBLE
    }

    private fun showAddDialog() {
        val dialog = Dialog(this, R.style.Theme_Wisp_Dialog)
        val dialogView = LayoutInflater.from(this).inflate(R.layout.dialog_form, null)
        dialog.setContentView(dialogView)

        dialogView.findViewById<TextView>(R.id.tvDialogTitle).text = "Новая конфигурация"
        dialogView.findViewById<TextView>(R.id.btnConfirm).text = "Добавить"
        val etName = dialogView.findViewById<EditText>(R.id.editTextName)
        val etUrl = dialogView.findViewById<EditText>(R.id.editTextUrl)

        dialogView.findViewById<View>(R.id.btnCancel).setOnClickListener { dialog.dismiss() }
        dialogView.findViewById<View>(R.id.btnConfirm).setOnClickListener {
            val url = etUrl.text.toString().trim()
            var name = etName.text.toString().trim()
            if (url.isEmpty()) {
                Toast.makeText(this, "Введите ссылку", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            if (name.isEmpty()) name = generateConfigName()
            addConfig(name, url)
            dialog.dismiss()
        }

        dialog.show()
        dialog.window?.setLayout(
            (resources.displayMetrics.widthPixels * 0.92f).toInt(),
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
        etUrl.requestFocus()
    }

    private fun addConfig(name: String, url: String) {
        val config = ConfigItem(name, url, null, null)
        configs.add(config)
        configRepository.saveConfigs(configs)
        renderConfig(config)
        updateEmptyState()
    }

    private fun generateConfigName(): String {
        var n = configs.size + 1
        while (configs.any { it.name == "Конфигурация #$n" }) n++
        return "Конфигурация #$n"
    }

    private fun renderConfig(config: ConfigItem) {
        val view = LayoutInflater.from(this).inflate(R.layout.item_config, listContainer, false)
        val relative = config.lastUpdate?.let { DateUtils.getRelativeTime(it) }.orEmpty()
        view.findViewById<TextView>(R.id.tvName).text = config.name
        view.findViewById<TextView>(R.id.tvDate).text =
            config.lastUpdate?.let { DateUtils.formatDate(it) } ?: "Не обновлено"
        view.findViewById<TextView>(R.id.tvRelativeTime).text = relative
        view.findViewById<TextView>(R.id.tvRelativeTime).visibility =
            if (relative.isBlank()) View.GONE else View.VISIBLE
        view.tag = config
        view.findViewById<ImageButton>(R.id.btnRefreshDirect).setOnClickListener { openInWebView(config, view, false) }
        view.findViewById<ImageButton>(R.id.btnRefreshProxy).setOnClickListener { openInWebView(config, view, true) }
        view.findViewById<ImageButton>(R.id.btnCopyUrls).setOnClickListener { copyUrlsToClipboard(config) }
        view.findViewById<ImageButton>(R.id.btnMenu).setOnClickListener { showConfigMenu(config, view) }
        listContainer.addView(view)
    }

    private fun copyUrlsToClipboard(config: ConfigItem) {
        // После перезапуска rawContent не держим в памяти — читаем файл-кэш.
        val raw = config.rawContent ?: configRepository.getRawContent(config.url)
        if (!raw.isNullOrBlank()) {
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("vpn_urls", raw))
            Toast.makeText(this, "Ссылки скопированы", Toast.LENGTH_SHORT).show()
        } else {
            Toast.makeText(this, "Ссылки не найдены. Сначала обновите конфиг.", Toast.LENGTH_SHORT).show()
        }
    }

    private fun buildUrl(rawUrl: String, useProxy: Boolean): String {
        val normalized = SubscriptionFetcher.normalizeUrl(rawUrl)
        if (!useProxy) {
            return normalized
        }
        if (normalized.contains("translate.yandex.ru")) return normalized
        val encodedUrl = Uri.encode(normalized)
        return "https://translate.yandex.ru/translate?url=$encodedUrl&lang=en-ru"
    }

    private fun openInWebView(config: ConfigItem, rowView: View, useProxy: Boolean) {
        currentConfig = config
        currentConfigView = rowView
        val url = buildUrl(config.url, useProxy)
        webView.loadUrl(url)
        webView.visibility = View.VISIBLE
        webViewButtons.visibility = View.VISIBLE
        wvTopBar.visibility = View.VISIBLE
        contentArea.visibility = View.GONE
        btnAdd.visibility = View.GONE
        webViewBackCallback.isEnabled = true
    }

    private fun setupWebView() {
        // 🔒 БЕЗОПАСНОСТЬ: Отключаем доступ к файловой системе и контенту
        webView.settings.javaScriptEnabled = true
        webView.settings.domStorageEnabled = true
        webView.settings.allowFileAccess = false
        webView.settings.allowContentAccess = false
        webView.settings.cacheMode = android.webkit.WebSettings.LOAD_DEFAULT
        webView.settings.userAgentString =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"

        // ⚡ ПРОИЗВОДИТЕЛЬНОСТЬ
        webView.setLayerType(View.LAYER_TYPE_HARDWARE, null)

        webView.webViewClient = object : WebViewClient() {
            override fun onReceivedError(view: WebView?, request: android.webkit.WebResourceRequest?, error: android.webkit.WebResourceError?) {
                super.onReceivedError(view, request, error)
                Log.d("Wisp", "WebView Error: ${error?.description}")
                // Сообщаем об ошибке только если не загрузился главный фрейм,
                // а не отдельные ресурсы (иконки, картинки и т.п.)
                if (request?.isForMainFrame == true) {
                    Toast.makeText(this@MainActivity, "Ошибка загрузки страницы", Toast.LENGTH_LONG).show()
                }
            }

            @Suppress("DEPRECATION")
            override fun onReceivedError(view: WebView?, errorCode: Int, description: String?, failingUrl: String?) {
                super.onReceivedError(view, errorCode, description, failingUrl)
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                tvWvUrl.text = url.orEmpty()
                // Фиксируем конфиг на момент загрузки: колбэк может прийти позже,
                // чем пользователь переключится на другой конфиг
                val loadedConfig = currentConfig ?: return
                view?.evaluateJavascript(EXTRACT_PAGE_JS) { html ->
                    if (currentConfig !== loadedConfig) return@evaluateJavascript
                    val content = HtmlParser.unescapeHtml(html ?: "")
                    // Для text/plain-страниц WebView не исполняет JS и возвращает null,
                    // поэтому пустой результат просто игнорируем — текст скачается при сохранении.
                    if (HtmlParser.extractVpnUrls(content).isNotEmpty()) {
                        loadedConfig.rawContent = content
                    }
                }
            }
        }

        btnDone.setOnClickListener { saveAndCopyPage() }
        btnClose.setOnClickListener { exitWebView() }
        btnWvTopClose.setOnClickListener { exitWebView() }
        btnWvRefresh.setOnClickListener { webView.reload() }
    }

    private fun saveAndCopyPage() {
        val config = currentConfig ?: run {
            Toast.makeText(this, "Ошибка: страница не загружена. Проверьте интернет.", Toast.LENGTH_LONG).show()
            return
        }
        btnDone.isEnabled = false
        // Сначала пробуем DOM: для обычных HTML-страниц (в том числе через Яндекс) этого достаточно.
        webView.evaluateJavascript(EXTRACT_PAGE_JS) { html ->
            if (currentConfig !== config) {
                btnDone.isEnabled = true
                return@evaluateJavascript
            }
            val fromPage = HtmlParser.unescapeHtml(html ?: "")
            if (HtmlParser.extractVpnUrls(fromPage).isNotEmpty()) {
                btnDone.isEnabled = true
                lifecycleScope.launch { savePageUrls(config, fromPage) }
            } else {
                // text/plain-страницы WebView показывает встроенным просмотрщиком:
                // JS там запрещён, evaluateJavascript возвращает null, DOM пуст.
                // Поэтому тот же адрес скачиваем напрямую и парсим как обычный текст.
                fetchAndSave(config, webView.url)
            }
        }
    }

    private fun fetchAndSave(config: ConfigItem, pageUrl: String?) {
        lifecycleScope.launch {
            // Сначала исходная ссылка конфига: она отдаёт файл напрямую.
            // Прокси-страница Яндекса (turbopages) не принимает запросы
            // от не-браузера (403) и годится только как последний вариант.
            val candidates = listOfNotNull(
                config.url,
                pageUrl?.takeIf { it.startsWith("http", ignoreCase = true) && it != config.url }
            )
            for (target in candidates) {
                val body = subscriptionFetcher.fetchDirect(target).getOrNull() ?: continue
                // Разбор большого файла (до 16 МБ) не должен блокировать UI-поток.
                val urls = withContext(Dispatchers.Default) { HtmlParser.extractVpnUrls(body) }
                if (urls.isNotEmpty()) {
                    btnDone.isEnabled = true
                    savePageUrls(config, body)
                    return@launch
                }
            }
            btnDone.isEnabled = true
            if (currentConfig === config) {
                Toast.makeText(this@MainActivity, "VPN ссылки не найдены", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private suspend fun savePageUrls(config: ConfigItem, freshContent: String) {
        var content = freshContent
        var urls = withContext(Dispatchers.Default) { HtmlParser.extractVpnUrls(content) }
        if (urls.isEmpty()) {
            content = config.rawContent ?: ""
            urls = withContext(Dispatchers.Default) { HtmlParser.extractVpnUrls(content) }
        }
        if (urls.isEmpty()) {
            Toast.makeText(this, "VPN ссылки не найдены", Toast.LENGTH_SHORT).show()
            return
        }

        val result = urls.joinToString("\n")
        config.rawContent = result
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("vpn_urls", result))
        val now = java.util.Date()
        config.lastUpdate = now
        configRepository.saveConfigs(configs)
        currentConfigView?.findViewById<TextView>(R.id.tvDate)?.text = DateUtils.formatDate(now)
        currentConfigView?.findViewById<TextView>(R.id.tvRelativeTime)?.apply {
            text = DateUtils.getRelativeTime(now)
            visibility = View.VISIBLE
        }
        exitWebView()
        Toast.makeText(this, "Извлечено ссылок: ${urls.size}", Toast.LENGTH_SHORT).show()
    }

    private fun exitWebView() {
        webView.stopLoading()
        webView.visibility = View.GONE
        webViewButtons.visibility = View.GONE
        wvTopBar.visibility = View.GONE
        tvWvUrl.text = ""
        contentArea.visibility = View.VISIBLE
        btnAdd.visibility = View.VISIBLE
        webViewBackCallback.isEnabled = false
    }

    private fun showEditDialog(config: ConfigItem, parentView: View) {
        val dialog = Dialog(this, R.style.Theme_Wisp_Dialog)
        val dialogView = LayoutInflater.from(this).inflate(R.layout.dialog_form, null)
        dialog.setContentView(dialogView)

        dialogView.findViewById<TextView>(R.id.tvDialogTitle).text = "Редактировать"
        dialogView.findViewById<TextView>(R.id.btnConfirm).text = "Сохранить"
        val etName = dialogView.findViewById<EditText>(R.id.editTextName)
        val etUrl = dialogView.findViewById<EditText>(R.id.editTextUrl)
        etName.setText(config.name)
        etUrl.setText(config.url)

        dialogView.findViewById<View>(R.id.btnCancel).setOnClickListener { dialog.dismiss() }
        dialogView.findViewById<View>(R.id.btnConfirm).setOnClickListener {
            val newName = etName.text.toString().trim()
            val newUrl = etUrl.text.toString().trim()
            if (newName.isEmpty() || newUrl.isEmpty()) {
                Toast.makeText(this, "Заполните все поля", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            config.name = newName
            config.url = newUrl
            parentView.findViewById<TextView>(R.id.tvName).text = newName
            configRepository.saveConfigs(configs)
            dialog.dismiss()
            Toast.makeText(this, "Сохранено", Toast.LENGTH_SHORT).show()
        }

        dialog.show()
        dialog.window?.setLayout(
            (resources.displayMetrics.widthPixels * 0.92f).toInt(),
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
    }

    private fun showConfigMenu(config: ConfigItem, parentView: View) {
        val sheet = BottomSheetDialog(this)
        val sheetView = LayoutInflater.from(this).inflate(R.layout.sheet_config_menu, null)
        sheetView.findViewById<TextView>(R.id.tvSheetTitle).text = config.name

        sheetView.findViewById<View>(R.id.itemEdit).setOnClickListener {
            sheet.dismiss()
            showEditDialog(config, parentView)
        }
        sheetView.findViewById<View>(R.id.itemCopy).setOnClickListener {
            sheet.dismiss()
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("config_url", config.url))
            Toast.makeText(this, "Ссылка скопирована", Toast.LENGTH_SHORT).show()
        }
        sheetView.findViewById<View>(R.id.itemDelete).setOnClickListener {
            sheet.dismiss()
            configs.remove(config)
            listContainer.removeView(parentView)
            configRepository.saveConfigs(configs)
            updateEmptyState()
            Toast.makeText(this, "Удалено", Toast.LENGTH_SHORT).show()
        }

        sheet.setContentView(sheetView)
        sheet.show()
    }

    private fun loadConfigs() {
        val loaded = configRepository.loadConfigs()
        configs.clear()
        listContainer.removeAllViews()
        configs.addAll(loaded)
        configs.forEach { renderConfig(it) }
        updateEmptyState()
    }

    private fun updateEmptyState() {
        val empty = configs.isEmpty()
        emptyState.visibility = if (empty) View.VISIBLE else View.GONE
        listScroll.visibility = if (empty) View.GONE else View.VISIBLE
    }



    private fun showUpdateDialog(tag: String, url: String, changelog: String) {
        // ✅ Диалог не показывается, если активность уходит в фон или уничтожается
        if (isFinishing || isDestroyed) return

        val message = if (changelog.isNotBlank()) changelog else "Исправления и улучшения"
        AlertDialog.Builder(this)
            .setTitle("Доступно обновление: $tag")
            .setMessage(message)
            .setPositiveButton("Обновить") { _, _ ->
                val progressText = TextView(this).apply {
                    text = "Загрузка..."
                    setPadding(48, 32, 48, 16)
                }
                val progressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { setMargins(48, 0, 48, 32) }
                }
                val progressLayout = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(progressText)
                    addView(progressBar)
                }
                val downloadDialog = AlertDialog.Builder(this)
                    .setView(progressLayout)
                    .setCancelable(false)
                    .create()
                this@MainActivity.downloadDialog = downloadDialog
                downloadDialog.show()

                updateManager.downloadApk(
                    url = url,
                    onProgress = { percent ->
                        progressText.text = if (percent >= 0) "Загрузка: $percent%" else "Загрузка..."
                    },
                    onSuccess = { file ->
                        if (isFinishing || isDestroyed) return@downloadApk
                        downloadDialog.dismiss()
                        this@MainActivity.downloadDialog = null
                        AlertDialog.Builder(this)
                            .setTitle("Загрузка завершена")
                            .setMessage("Нажмите «Установить» для обновления.")
                            .setPositiveButton("Установить") { _, _ ->
                                // Pending чистим только если установка реально запущена;
                                // при запросе разрешения она остаётся отложенной
                                if (updateManager.installApk(file)) {
                                    updateManager.clearPending()
                                    // Файл НЕ удаляем: установщик читает его асинхронно через
                                    // FileProvider, удаление здесь — гонка и «Не удалось разобрать
                                    // пакет». APK удалится при следующем запуске (cleanupOldApk)
                                } else {
                                    Toast.makeText(
                                        this,
                                        "Разрешите установку и нажмите «Обновить» снова",
                                        Toast.LENGTH_LONG
                                    ).show()
                                }
                            }
                            .setNegativeButton("Отмена") { _, _ -> file.delete() }
                            .show()
                    },
                    onError = { e ->
                        if (isFinishing || isDestroyed) return@downloadApk
                        downloadDialog.dismiss()
                        this@MainActivity.downloadDialog = null
                        Toast.makeText(this, "Ошибка: ${e.message}. Попробуйте позже или скачайте вручную с GitHub", Toast.LENGTH_LONG).show()
                    },
                    scope = lifecycleScope
                )
            }
            .setNegativeButton("Позже") { dialog, _ -> dialog.dismiss() }
            .show()
    }

    override fun onStart() {
        super.onStart()
        isForeground = true
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                runOnUiThread { scheduleAutoRefresh(1500L) }
            }

            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                runOnUiThread { scheduleAutoRefresh(1500L) }
            }
        }
        networkCallback = callback
        cm.registerDefaultNetworkCallback(callback)
        startAutoRefreshLoop()
        // При открытии приложения сразу проверяем, не прошло ли 15 минут
        scheduleAutoRefresh()
    }

    override fun onStop() {
        isForeground = false
        // Таймер автообновления НЕ отменяем: подписки обновляются и когда
        // приложение просто висит в списке недавних. Он живёт, пока жив процесс,
        // и умирает вместе с активностью, когда приложение закрывают полностью.
        networkCallback?.let {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            cm.unregisterNetworkCallback(it)
        }
        networkCallback = null
        super.onStop()
    }

    private fun scheduleAutoRefresh(delayMs: Long = 0L) {
        autoRefreshJob?.cancel()
        autoRefreshJob = lifecycleScope.launch {
            if (delayMs > 0) delay(delayMs)
            runAutoRefresh()
        }
    }

    /** Раз в 15 минут, пока приложение живо — на экране или в списке недавних. */
    private fun startAutoRefreshLoop() {
        if (autoRefreshLoop?.isActive == true) return
        autoRefreshLoop = lifecycleScope.launch {
            while (isActive) {
                delay(AutoRefreshPolicy.MIN_INTERVAL_MS)
                runAutoRefresh()
            }
        }
    }

    private suspend fun runAutoRefresh() {
        if (isForeground) {
            updateManager.checkForUpdate(lifecycleScope) { tag, url, changelog ->
                showUpdateDialog(tag, url, changelog)
            }
        }
        val interval = configRepository.getAutoRefreshIntervalMs()
        if (!AutoRefreshPolicy.isDue(
                configRepository.getLastAutoRefresh(),
                System.currentTimeMillis(),
                interval
            )
        ) {
            return
        }
        // Сеть проверяем только когда конфиги действительно пора обновлять —
        // при большом интервале не дёргаем её каждые 15 минут.
        // Обновляем при любом интернете — Wi-Fi или мобильном.
        // Но сначала проверяем ссылкой, что сеть реально работает:
        // «сеть есть» и «интернет доступен» — не одно и то же.
        if (!internetChecker.isAvailable()) {
            Log.d("WispAuto", "skip: probe failed")
            return
        }
        autoRefreshAllConfigs()
        configRepository.setLastAutoRefresh(System.currentTimeMillis())
    }

    private suspend fun autoRefreshAllConfigs() {
        // Порция самых старых (или ещё ни разу не обновлявшихся) источников.
        val batch = configs
            .filter { it !== currentConfig }
            .sortedBy { it.lastUpdate?.time ?: 0L }
            .take(REFRESH_BATCH)

        var updated = 0
        for (chunk in batch.chunked(REFRESH_CONCURRENCY)) {
            val results = coroutineScope {
                chunk.map { config ->
                    async {
                        val fetched = subscriptionFetcher.fetchDirect(config.url)
                        // Разбор до 16 МБ текста — только вне UI-потока.
                        val urls = fetched.getOrNull()?.let { body ->
                            withContext(Dispatchers.Default) { HtmlParser.extractVpnUrls(body) }
                        } ?: emptyList()
                        Triple(config, fetched.exceptionOrNull(), urls)
                    }
                }.awaitAll()
            }
            for ((config, error, urls) in results) {
                if (error != null) {
                    Log.d("WispAuto", "fetch failed: ${config.name}: ${error.message}")
                    continue
                }
                if (configs.none { it === config }) continue
                if (urls.isNotEmpty()) {
                    config.rawContent = urls.joinToString("\n")
                    config.lastUpdate = java.util.Date()
                    updated++
                }
            }
        }
        if (updated > 0) {
            configRepository.saveConfigs(configs)
            loadConfigs()
        }
        Log.d("WispAuto", "updated $updated of ${batch.size} (batch)")
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        // Отменяем загрузку и закрываем диалог прогресса,
        // иначе он останется висеть в состоянии "Загрузка..."
        updateManager.cancelDownload()
        downloadDialog?.takeIf { it.isShowing }?.dismiss()
        downloadDialog = null
    }

    override fun onDestroy() {
        super.onDestroy()
        updateManager.onDestroy()
    }
}