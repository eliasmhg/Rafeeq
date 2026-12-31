// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 Peter Adel / AirPilot Contributors
// https://github.com/0PeterAdel/airpilot

package io.airpilot.android.providers

import java.net.URI

enum class SessionMode(val id: String, val label: String) {
    GEMINI_LIVE("gemini_live", "Gemini Live (Real-Time Voice + Screen)"),
    SMART_VISION("smart_vision", "Smart Vision (Multi-Provider + UI Tree)"),
}

enum class SpeedProfile(val id: String, val label: String, val subtitle: String) {
    AUTO("auto", "Auto (Recommended)", "Adapts frame quality & slow-network fast path automatically"),
    TURBO("turbo", "Turbo (Lowest Latency)", "Low-res frames & fast voice endpointing for maximum speed"),
    DATA_SAVER("data_saver", "Slow Internet / Data Saver", "512p on-demand frames & UI-tree-first mode"),
    ;

    companion object {
        fun fromId(id: String?): SpeedProfile =
            entries.firstOrNull { it.id == id } ?: AUTO
    }
}

enum class ProviderType(
    val id: String,
    val displayName: String,
    val defaultBaseUrl: String,
    val defaultVisionModel: String,
    val requiresApiKey: Boolean,
    val keyHint: String,
) {
    GEMINI(
        id = "gemini",
        displayName = "Google Gemini (Free Tier)",
        defaultBaseUrl = "https://generativelanguage.googleapis.com/v1beta",
        defaultVisionModel = "gemini-3.5-flash-lite",
        requiresApiKey = true,
        keyHint = "Free key at aistudio.google.com/apikey (tap Fetch Models to list active models)",
    ),
    OPENROUTER(
        id = "openrouter",
        displayName = "OpenRouter (Free & Paid Models)",
        defaultBaseUrl = "https://openrouter.ai/api/v1",
        defaultVisionModel = "google/gemma-4-26b-a4b-it:free",
        requiresApiKey = true,
        keyHint = "Free vision models (:free) at openrouter.ai/keys",
    ),
    GROQ(
        id = "groq",
        displayName = "Groq (Fast Free Tier)",
        defaultBaseUrl = "https://api.groq.com/openai/v1",
        defaultVisionModel = "meta-llama/llama-4-scout-17b-16e-instruct",
        requiresApiKey = true,
        keyHint = "Free key at console.groq.com/keys",
    ),
    OLLAMA(
        id = "ollama",
        displayName = "Ollama / Local Server (100% Free)",
        defaultBaseUrl = "http://192.168.1.100:11434/v1",
        defaultVisionModel = "qwen2.5vl:7b",
        requiresApiKey = false,
        keyHint = "No key needed on local LAN / Tailscale",
    ),
    OPENAI_COMPATIBLE(
        id = "openai_compatible",
        displayName = "Custom OpenAI-Compatible API",
        defaultBaseUrl = "http://127.0.0.1:1234/v1",
        defaultVisionModel = "qwen2.5-vl",
        requiresApiKey = false,
        keyHint = "LM Studio, vLLM, LiteLLM, or custom gateway",
    );

    companion object {
        fun fromId(id: String?): ProviderType =
            entries.firstOrNull { it.id == id } ?: GEMINI
    }
}

data class ProviderConfig(
    val mode: SessionMode = SessionMode.GEMINI_LIVE,
    val providerType: ProviderType = ProviderType.GEMINI,
    val baseUrl: String = ProviderType.GEMINI.defaultBaseUrl,
    val visionModel: String = ProviderType.GEMINI.defaultVisionModel,
    val thinkingModel: String = "",
    val fallbackModels: List<String> = emptyList(),
    val geminiLiveModel: String = DEFAULT_GEMINI_LIVE_MODEL,
    val apiKey: String = "",
    val geminiApiKey: String = "",
    val geminiBackupApiKey: String = "",
    val confirmationsEnabled: Boolean = true,
    val speakReplies: Boolean = true,
    val maxSteps: Int = 15,
    val memoryEnabled: Boolean = true,
    val useAnswerCard: Boolean = false,
    val stayInCurrentApp: Boolean = false,
    val speedProfile: SpeedProfile = SpeedProfile.AUTO,
    val alwaysReadyKeepAlive: Boolean = false,
    val shizukuSelfHeal: Boolean = false,
    val useZeroPromptCapture: Boolean = true,
    val assistLaunchesSpotlight: Boolean = false,
) {
    companion object {
        const val DEFAULT_GEMINI_LIVE_MODEL = "gemini-live-1"

        /** Produces a safe display fingerprint without exposing the raw API key. */
        fun maskKey(raw: String): String {
            val k = raw.trim()
            if (k.isEmpty()) return ""
            if (k.length <= 8) return "••••"
            val prefix = k.take(minOf(5, k.length - 4))
            val suffix = k.takeLast(4)
            return "$prefix••••$suffix"
        }

        fun isPrivateOrLoopbackHost(host: String): Boolean {
            val h = host.trim().lowercase().removePrefix("[").removeSuffix("]")
            if (h == "localhost" || h == "127.0.0.1" || h == "::1" || h.endsWith(".local")) return true
            if (h.startsWith("10.") || h.startsWith("192.168.") || h.startsWith("100.")) return true
            if (h.startsWith("172.")) {
                val second = h.split('.').getOrNull(1)?.toIntOrNull() ?: return false
                if (second in 16..31) return true
            }
            return false
        }

        fun validateBaseUrl(rawUrl: String): String {
            val trimmed = rawUrl.trim().trimEnd('/')
            val uri = try {
                URI(trimmed)
            } catch (_: Exception) {
                throw IllegalArgumentException("رابط الخادم غير صالح")
            }
            val scheme = uri.scheme?.lowercase() ?: throw IllegalArgumentException("يجب أن يبدأ الرابط بـ https:// أو http://")
            val host = uri.host ?: throw IllegalArgumentException("الرابط يفتقد اسم النطاق")
            if (uri.userInfo != null) {
                throw IllegalArgumentException("يجب ألا يحتوي الرابط على بيانات دخول")
            }
            if (scheme !in setOf("http", "https")) {
                throw IllegalArgumentException("بروتوكول غير مدعوم: $scheme")
            }
            if (scheme == "http" && !isPrivateOrLoopbackHost(host)) {
                throw IllegalArgumentException(
                    "يُسمح بـ http:// فقط للشبكة المحلية localhost/LAN (استخدم https:// لـ $host)",
                )
            }
            return trimmed
        }
    }

    /** Primary vision model first, then distinct automatic fallbacks (max 3). */
    fun visionModelChain(): List<String> =
        (listOf(visionModel) + fallbackModels).map { it.trim() }.filter { it.isNotEmpty() }.distinct().take(4)

    fun effectiveVisionKey(): String =
        if (providerType == ProviderType.GEMINI) apiKey.ifBlank { geminiApiKey } else apiKey

    fun effectiveGeminiLiveKey(): String =
        geminiApiKey.ifBlank { if (providerType == ProviderType.GEMINI) apiKey else "" }

    fun effectiveGeminiBackupKey(): String =
        geminiBackupApiKey.trim().takeIf { it.isNotBlank() && it != effectiveGeminiLiveKey() }.orEmpty()

    fun validateForMode(targetMode: SessionMode = mode): String? {
        if (targetMode == SessionMode.GEMINI_LIVE) {
            if (effectiveGeminiLiveKey().isBlank()) {
                return "يتطلب وضع Gemini Live مفتاحاً مجانياً من Google AI Studio (aistudio.google.com/apikey)"
            }
            if (geminiLiveModel.isBlank()) return "اسم موديل Gemini Live لا يمكن أن يكون فارغاً"
            return null
        }
        val urlError = runCatching { validateBaseUrl(baseUrl) }.exceptionOrNull()?.message
        if (urlError != null) return urlError
        if (visionModel.isBlank()) return "اسم الموديل لا يمكن أن يكون فارغاً"
        if (providerType.requiresApiKey && effectiveVisionKey().isBlank()) {
            return "يتطلب ${providerType.displayName} مفتاح API"
        }
        return null
    }
}
