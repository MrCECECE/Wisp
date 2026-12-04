package com.wisp

import android.app.Application
import com.wisp.utils.ThemeManager

/**
 * Тема применяется до создания любой активности.
 *
 * Если делать это в MainActivity.onCreate, базовый контекст активности уже создан
 * со светлой конфигурацией: окно получает тёмную тему, а Resources остаются светлыми,
 * из-за чего карточки конфигов рисуются белыми на тёмном фоне.
 */
class WispApp : Application() {
    override fun onCreate() {
        super.onCreate()
        ThemeManager(this).applySavedTheme()
    }
}
