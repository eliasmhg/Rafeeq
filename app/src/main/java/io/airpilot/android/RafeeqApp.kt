// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 Rafeeq Personal Assistant (derived from AirPilot: https://github.com/0PeterAdel/airpilot)

package io.airpilot.android

import android.app.Application
import android.content.Context
import android.content.res.Configuration
import java.util.Locale

/**
 * Forces 100% Arabic (`ar`) RTL resources across Rafeeq regardless of device OS language.
 */
object ArabicLocale {
    private val ARABIC = Locale.forLanguageTag("ar")

    fun applyDefault() {
        Locale.setDefault(ARABIC)
    }

    fun wrap(base: Context): Context {
        applyDefault()
        val config = Configuration(base.resources.configuration)
        config.setLocale(ARABIC)
        config.setLayoutDirection(ARABIC)
        return base.createConfigurationContext(config)
    }
}

class RafeeqApp : Application() {
    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(ArabicLocale.wrap(base))
    }

    override fun onCreate() {
        super.onCreate()
        ArabicLocale.applyDefault()
    }
}
