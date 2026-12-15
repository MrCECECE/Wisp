package com.wisp.repository

import android.content.Context
import com.wisp.R
import com.wisp.model.ConfigItem
import com.wisp.update.AutoRefreshPolicy
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

class ConfigRepository(private val context: Context) {
    private val prefs = context.getSharedPreferences("wisp_prefs", Context.MODE_PRIVATE)
    private val CONFIG_PREFIX = "cfg_"

    private val rawDir: File
        get() = File(context.filesDir, "configs").apply { if (!exists()) mkdirs() }

    companion object {
        private const val KEY_AUTO_REFRESH_INTERVAL = "auto_refresh_interval_ms"
        private const val KEY_DEFAULTS_VERSION = "defaults_version"

        /**
         * Версия набора предустановленных источников.
         * Поднимать при каждом изменении res/raw/default_configs.json, чтобы
         * у уже установленного приложения новые источники добавились сами.
         */
        private const val DEFAULTS_VERSION = 3

        /** Стандартные URL, которые удалены из набора в версии 3. Удаляются только у пользователя, если он их не менял. */
        private val REMOVED_DEFAULT_URLS = setOf(
            "https://raw.githubusercontent.com/morpheusadam/v2ray-config/main/subs/bundles/vless.txt",
            "https://raw.githubusercontent.com/morpheusadam/v2ray-config/main/subs/bundles/reality.txt",
            "https://raw.githubusercontent.com/yitong2333/proxy-minging/refs/heads/main/v2ray.txt",
            "https://raw.githubusercontent.com/MrRabbitson/RabbitProxyZ-proxy-list/refs/heads/main/sub.txt",
            "https://cdn.jsdelivr.net/gh/xiaoji235/airport-free/v2ray.txt",
            "https://raw.githubusercontent.com/EEvanescence/4Diana/main/AllConfigsSub.txt",
            "https://raw.githubusercontent.com/kort0881/vpn-vless-configs-russia/main/output/vless.txt",
            "https://raw.githubusercontent.com/sakha1370/OpenRay/refs/heads/main/output/all_valid_proxies.txt",
            "https://raw.githubusercontent.com/aneek0/goida-vpn-configs/refs/heads/main/githubmirror/26.txt"
        )
    }

    fun saveConfigs(configs: List<ConfigItem>) {
        val previousCount = prefs.getInt("count", 0)
        prefs.edit().apply {
            putInt("count", configs.size)
            configs.forEachIndexed { i, c ->
                putString("${CONFIG_PREFIX}${i}_name", c.name)
                putString("${CONFIG_PREFIX}${i}_url", c.url)
                putLong("${CONFIG_PREFIX}${i}_date", c.lastUpdate?.time ?: -1L)
                // Содержимое подписки храним в файле, а не в SharedPreferences:
                // при полусотне источников это десятки мегабайт, которые
                // SharedPreferences целиком держит в памяти.
                remove("${CONFIG_PREFIX}${i}_raw")
                c.rawContent?.let { writeRaw(c.url, it) }
            }
            // Удаляем ключи конфигов, которых больше нет
            for (i in configs.size until previousCount) {
                remove("${CONFIG_PREFIX}${i}_name")
                remove("${CONFIG_PREFIX}${i}_url")
                remove("${CONFIG_PREFIX}${i}_date")
                remove("${CONFIG_PREFIX}${i}_raw")
            }
            apply()
        }
        // Чистим файловый кэш удалённых конфигов
        val keep = configs.mapTo(HashSet()) { rawFile(it.url).name }
        rawDir.listFiles()?.forEach { if (it.name !in keep) it.delete() }
    }

    fun loadConfigs(): List<ConfigItem> {
        val count = prefs.getInt("count", 0)
        return (0 until count).mapNotNull { i ->
            val name = prefs.getString("${CONFIG_PREFIX}${i}_name", "") ?: return@mapNotNull null
            val url = prefs.getString("${CONFIG_PREFIX}${i}_url", "") ?: return@mapNotNull null
            val dateVal = prefs.getLong("${CONFIG_PREFIX}${i}_date", -1L)
            val lastUpdate = if (dateVal != -1L) java.util.Date(dateVal) else null
            // rawContent подгружается с диска по требованию — при старте
            // не читаем десятки мегабайт и не тормозим запуск.
            ConfigItem(name, url, lastUpdate, rawContent = null)
        }
    }

    /** Содержимое подписки читается с диска только когда реально нужно (копирование). */
    fun getRawContent(url: String): String? = try {
        rawFile(url).takeIf { it.exists() }?.readText()
    } catch (_: Exception) {
        null
    }

    private fun writeRaw(url: String, content: String) {
        try {
            rawFile(url).writeText(content)
        } catch (_: Exception) {
            // Нет места или файл занят — кэш не критичен, дата обновления сохранится.
        }
    }

    private fun rawFile(url: String): File = File(rawDir, sha1(url) + ".txt")

    private fun sha1(value: String): String =
        MessageDigest.getInstance("SHA-1")
            .digest(value.toByteArray())
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }

    fun getLastAutoRefresh(): Long = prefs.getLong("last_auto_refresh", 0L)

    fun setLastAutoRefresh(timestampMs: Long) {
        prefs.edit().putLong("last_auto_refresh", timestampMs).apply()
    }

    /** Частота автообновления конфигов, выбранная пользователем. */
    fun getAutoRefreshIntervalMs(): Long =
        prefs.getLong(KEY_AUTO_REFRESH_INTERVAL, AutoRefreshPolicy.MIN_INTERVAL_MS)
            .coerceAtLeast(AutoRefreshPolicy.MIN_INTERVAL_MS)

    fun setAutoRefreshIntervalMs(intervalMs: Long) {
        prefs.edit()
            .putLong(
                KEY_AUTO_REFRESH_INTERVAL,
                intervalMs.coerceAtLeast(AutoRefreshPolicy.MIN_INTERVAL_MS)
            )
            .apply()
    }

    /**
     * Загружает предустановленные источники из res/raw/default_configs.json.
     *
     *  - первый запуск: сохраняет весь список;
     *  - обновление приложения: добавляет только новые источники (по URL),
     *    не трогая пользовательские конфиги и не создавая дубликатов.
     */
    fun loadDefaultsIfNeeded(): Boolean {
        migrateRawCache()

        val defaults = readDefaults()
        if (defaults.isEmpty()) return false

        val current = loadConfigs()
        if (current.isEmpty()) {
            saveConfigs(defaults)
            prefs.edit().putInt(KEY_DEFAULTS_VERSION, DEFAULTS_VERSION).apply()
            return true
        }

        if (prefs.getInt(KEY_DEFAULTS_VERSION, 0) >= DEFAULTS_VERSION) return false

        val existingUrls = current.mapTo(HashSet()) { it.url }
        val missing = defaults.filter { it.url !in existingUrls }
        val cleaned = current.filter { it.url !in REMOVED_DEFAULT_URLS }
        if (missing.isNotEmpty() || cleaned.size != current.size) saveConfigs(cleaned + missing)
        prefs.edit().putInt(KEY_DEFAULTS_VERSION, DEFAULTS_VERSION).apply()
        return missing.isNotEmpty() || cleaned.size != current.size
    }

    fun hasLegacyRawInPrefs(): Boolean {
        val count = prefs.getInt("count", 0)
        return (0 until count).any { i -> prefs.contains("${CONFIG_PREFIX}${i}_raw") }
    }

    /** Переносит кэш подписок из старого формата (prefs) в файлы. */
    private fun migrateRawCache() {
        val count = prefs.getInt("count", 0)
        if (count == 0) return
        val editor = prefs.edit()
        for (i in 0 until count) {
            val url = prefs.getString("${CONFIG_PREFIX}${i}_url", null) ?: continue
            val raw = prefs.getString("${CONFIG_PREFIX}${i}_raw", null) ?: continue
            val file = rawFile(url)
            if (!file.exists()) writeRaw(url, raw)
            editor.remove("${CONFIG_PREFIX}${i}_raw")
        }
        editor.apply()
    }

    private fun readDefaults(): List<ConfigItem> {
        return try {
            val json = context.resources.openRawResource(R.raw.default_configs)
                .bufferedReader().use { it.readText() }
            parseDefaultsJson(json)
        } catch (e: Exception) {
            emptyList()
        }
    }

    /**
     * Поддерживаются форматы:
     * {"defaults": [{"name": "...", "url": "..."}]} и [{"name": ..., "url": ...}]
     */
    private fun parseDefaultsJson(json: String): List<ConfigItem> {
        val configs = mutableListOf<ConfigItem>()
        try {
            val root = try {
                JSONObject(json).optJSONArray("defaults")
            } catch (_: Exception) {
                null // это не объект, возможно top-level массив
            } ?: JSONArray(json)
            for (i in 0 until root.length()) {
                val item = root.optJSONObject(i) ?: continue
                val name = item.optString("name").trim()
                val url = item.optString("url").trim()
                if (name.isNotEmpty() && url.isNotEmpty()) {
                    configs.add(ConfigItem(name, url, lastUpdate = null, rawContent = null))
                }
            }
        } catch (_: Exception) {
            // Невалидный JSON -> пустой список дефолтов
        }
        return configs
    }
}
