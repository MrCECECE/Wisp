package com.wisp.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.wisp.network.HttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream

class ForegroundUpdateManager(
    private val context: Context,
    private val owner: String,
    private val repo: String,
    currentVersionName: String
) {
    /** Текущая версия в виде сравнимого числа: major*1_000_000 + minor*1_000 + patch */
    private val currentVersion: Long = parseVersion(currentVersionName)

    companion object {
        private const val KEY_LAST_SUCCESS = "last_success_time"
        private const val KEY_HAS_PENDING = "has_pending_update"
        private const val KEY_TAG = "update_tag"
        private const val KEY_URL = "update_url"
        private const val KEY_CHANGELOG = "update_changelog"
        private const val KEY_CHECK_INTERVAL = "check_interval_ms"

        // Новый ключ с Long-значением. Старый ключ "pending_version_code" хранил Int —
        // чтение Long под тем же именем вызвало бы ClassCastException у обновившихся пользователей.
        private const val KEY_PENDING_VERSION = "pending_version_long"
        private const val LEGACY_KEY_PENDING_VERSION_CODE = "pending_version_code"

        private const val MIN_CHECK_INTERVAL_MS = 15L * 60 * 1000

        /** По умолчанию проверяем обновления приложения раз в сутки. */
        const val DEFAULT_CHECK_INTERVAL_MS: Long = 24L * 60 * 60 * 1000

        fun getCheckIntervalMs(context: Context): Long =
            context.getSharedPreferences("update_prefs", Context.MODE_PRIVATE)
                .getLong(KEY_CHECK_INTERVAL, DEFAULT_CHECK_INTERVAL_MS)
                .coerceAtLeast(MIN_CHECK_INTERVAL_MS)

        fun setCheckIntervalMs(context: Context, intervalMs: Long) {
            context.getSharedPreferences("update_prefs", Context.MODE_PRIVATE)
                .edit()
                .putLong(KEY_CHECK_INTERVAL, intervalMs.coerceAtLeast(MIN_CHECK_INTERVAL_MS))
                .apply()
        }

        /** Разрешена ли установка APK из неизвестных источников. */
        fun canInstallPackages(context: Context): Boolean =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.packageManager.canRequestPackageInstalls()
            } else {
                @Suppress("DEPRECATION")
                Settings.Secure.getInt(
                    context.contentResolver,
                    Settings.Secure.INSTALL_NON_MARKET_APPS,
                    0
                ) == 1
            }

        /** Открывает системный экран разрешения установки для этого приложения. */
        fun openInstallPermissionSettings(context: Context) {
            val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:${context.packageName}")
                )
            } else {
                Intent(Settings.ACTION_SECURITY_SETTINGS)
            }
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
        }
    }

    private val client = HttpClient.client
    private val prefs = context.getSharedPreferences("update_prefs", Context.MODE_PRIVATE)
    private var downloadJob: Job? = null

    fun checkForUpdate(
        scope: CoroutineScope,
        force: Boolean = false,
        onDone: ((updateFound: Boolean) -> Unit)? = null,
        onResult: (tag: String, url: String, changelog: String) -> Unit
    ) {
        if (prefs.getBoolean(KEY_HAS_PENDING, false)) {
            val tag = prefs.getString(KEY_TAG, "") ?: ""
            val url = prefs.getString(KEY_URL, "") ?: ""
            val changelog = prefs.getString(KEY_CHANGELOG, "") ?: ""
            val pendingVersion = prefs.getLong(KEY_PENDING_VERSION, 0L)
            if (tag.isNotEmpty() && url.isNotEmpty() && pendingVersion > currentVersion) {
                onResult(tag, url, changelog)
                onDone?.invoke(true)
                return
            }
            // Невалидный pending — чистим и всё равно проверяем сеть ниже
            clearPending()
        }

        val lastCheck = prefs.getLong(KEY_LAST_SUCCESS, 0L)
        if (!force && System.currentTimeMillis() - lastCheck < getCheckIntervalMs(context)) return

        scope.launch(Dispatchers.IO) {
            var updateFound = false
            try {
                val request = Request.Builder()
                    .url("https://api.github.com/repos/$owner/$repo/releases/latest")
                    .addHeader("Accept", "application/vnd.github.v3+json")
                    .build()
                client.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) return@use
                    val bodyString = response.body?.string().orEmpty()
                    if (bodyString.isEmpty()) return@use
                    val json = JSONObject(bodyString)
                    val tagName = json.optString("tag_name", "")
                    val downloadUrl = findApkAsset(json.optJSONArray("assets"))
                    if (tagName.isEmpty() || downloadUrl == null) return@use

                    val changelog = json.optString("body", "").ifBlank { "Исправления и улучшения" }
                    val newVersion = parseVersion(tagName)

                    prefs.edit().putLong(KEY_LAST_SUCCESS, System.currentTimeMillis()).apply()

                    if (newVersion > currentVersion) {
                        prefs.edit()
                            .putBoolean(KEY_HAS_PENDING, true)
                            .putString(KEY_TAG, tagName)
                            .putString(KEY_URL, downloadUrl)
                            .putString(KEY_CHANGELOG, changelog)
                            .putLong(KEY_PENDING_VERSION, newVersion)
                            .apply()
                        updateFound = true
                        withContext(Dispatchers.Main) {
                            onResult(tagName, downloadUrl, changelog)
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                e.printStackTrace()
            } finally {
                if (!updateFound && onDone != null && isActive) {
                    withContext(Dispatchers.Main) { onDone(false) }
                }
            }
        }
    }

    /** Возвращает URL первого asset'а с расширением .apk либо null */
    private fun findApkAsset(assets: org.json.JSONArray?): String? {
        if (assets == null) return null
        for (i in 0 until assets.length()) {
            val asset = assets.optJSONObject(i) ?: continue
            val name = asset.optString("name", "")
            val url = asset.optString("browser_download_url", "")
            if (name.endsWith(".apk", ignoreCase = true) && url.isNotEmpty()) return url
        }
        return null
    }

    /**
     * "v4.2.1" -> 4_002_001. Поддерживает теги с суффиксами (v4.0-beta).
     * Сравнивается с текущей версией, вычисленной из versionName.
     */
    private fun parseVersion(version: String): Long {
        val clean = version.trim().trimStart('v', 'V').substringBefore('-').substringBefore('+')
        val parts = clean.split('.')
        fun part(i: Int): Long = parts.getOrNull(i)?.trim()?.toLongOrNull()?.coerceIn(0, 999) ?: 0L
        return part(0) * 1_000_000L + part(1) * 1_000L + part(2)
    }

    fun downloadApk(
        url: String,
        onProgress: (Int) -> Unit,
        onSuccess: (File) -> Unit,
        onError: (Exception) -> Unit,
        scope: CoroutineScope
    ) {
        downloadJob?.cancel()
        downloadJob = scope.launch(Dispatchers.IO) {
            try {
                val request = Request.Builder().url(url).build()
                client.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) throw Exception("HTTP ${response.code}")
                    val body = response.body ?: throw Exception("Empty body")
                    val contentLength = body.contentLength()
                    val file = File(context.filesDir, "update.apk")

                    FileOutputStream(file).use { output ->
                        body.byteStream().use { input ->
                            val buffer = ByteArray(8192)
                            var downloaded = 0L
                            var lastPercent = Int.MIN_VALUE
                            var read: Int
                            while (input.read(buffer).also { read = it } != -1) {
                                ensureActive()
                                output.write(buffer, 0, read)
                                downloaded += read
                                val percent =
                                    if (contentLength > 0) (downloaded * 100 / contentLength).toInt() else -1
                                // Колбэк в UI только когда процент реально изменился
                                if (percent != lastPercent) {
                                    lastPercent = percent
                                    withContext(Dispatchers.Main) { onProgress(percent) }
                                }
                            }
                        }
                    }
                    withContext(Dispatchers.Main) { onSuccess(file) }
                }
            } catch (e: CancellationException) {
                // Загрузка отменена; диалог прогресса закрывает вызывающая сторона
            } catch (e: Exception) {
                if (isActive) {
                    withContext(Dispatchers.Main) { onError(e) }
                }
            }
        }
    }

    /**
     * @return true, если интент установки запущен; false, если требуется разрешение
     * "установка из неизвестных источников" (открыт экран настроек)
     */
    fun installApk(file: File): Boolean {
        if (!canInstallPackages(context)) {
            openInstallPermissionSettings(context)
            return false
        }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.provider", file)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK
        }
        context.startActivity(intent)
        return true
    }

    fun cancelDownload() {
        downloadJob?.cancel()
        downloadJob = null
    }

    /**
     * Удаляет APK прошлой загрузки. Безопасно вызывать только при старте приложения,
     * когда установщик гарантированно не держит файл открытым.
     */
    fun cleanupOldApk() {
        File(context.filesDir, "update.apk").delete()
    }

    fun clearPending() {
        prefs.edit()
            .putBoolean(KEY_HAS_PENDING, false)
            .remove(KEY_TAG)
            .remove(KEY_URL)
            .remove(KEY_CHANGELOG)
            .remove(KEY_PENDING_VERSION)
            .remove(LEGACY_KEY_PENDING_VERSION_CODE)
            .apply()
    }

    fun onDestroy() {
        cancelDownload()
    }
}
