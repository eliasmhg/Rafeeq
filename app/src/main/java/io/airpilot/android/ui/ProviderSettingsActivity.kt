// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 Peter Adel / AirPilot Contributors
// https://github.com/0PeterAdel/airpilot

package io.airpilot.android.ui

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import io.airpilot.android.ArabicLocale
import io.airpilot.android.R
import io.airpilot.android.accessibility.ShizukuRebinder
import io.airpilot.android.providers.ModelCatalog
import io.airpilot.android.providers.OpenRouterOAuth
import io.airpilot.android.providers.ProviderConfig
import io.airpilot.android.providers.ProviderStore
import io.airpilot.android.providers.ProviderType
import io.airpilot.android.providers.SessionMode
import io.airpilot.android.providers.SmartModelSelector
import io.airpilot.android.providers.SpeedProfile
import io.airpilot.android.providers.VisionProviderFactory
import io.airpilot.android.service.KeepAliveService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Refined Dark OLED Arabic Provider & Model settings with Zero-Extra-Cost Gemini Hub:
 * - Free Google AI Studio key setup + 1-tap Google AI Pro/Ultra monthly credits claim link
 * - Optional backup Gemini API key for seamless HTTP 429 failover
 * - Encrypted storage in AndroidKeyStore
 */
class ProviderSettingsActivity : ComponentActivity() {
    companion object {
        const val EXTRA_ONBOARDING = "onboarding"
        private const val AI_STUDIO_CREDITS_URL = "https://aistudio.google.com/learn/claim-google-ai-plan-credits-in-ai-studio"
    }

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(ArabicLocale.wrap(newBase))
    }

    private val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var store: ProviderStore
    private lateinit var currentConfig: ProviderConfig
    private var selectedType: ProviderType = ProviderType.GEMINI
    private var isOnboarding = false
    private var editingKey = false

    private val oauth = OpenRouterOAuth()
    private var activeOAuth: OpenRouterOAuth.Session? = null
    private var fetchDebounceJob: Job? = null
    private var suppressWatcher = false

    private lateinit var providerListContainer: LinearLayout
    private lateinit var activeProviderRow: LinearLayout
    private lateinit var geminiZeroCostCard: LinearLayout
    private lateinit var connectionCard: LinearLayout
    private lateinit var connectHeaderIcon: ImageView
    private lateinit var connectHeaderTitle: TextView
    private lateinit var connectHeaderHint: TextView
    private lateinit var connectedBanner: LinearLayout
    private lateinit var connectedKeyLabel: TextView
    private lateinit var connectedRoleBadge: TextView
    private lateinit var keyEntrySection: LinearLayout
    private lateinit var oauthBtn: Button
    private lateinit var orDivider: TextView
    private lateinit var primaryKeyActionBtn: Button
    private lateinit var getKeyBtn: Button
    private lateinit var baseUrlContainer: LinearLayout
    private lateinit var baseUrlInput: EditText
    private lateinit var apiKeyContainer: LinearLayout
    private lateinit var apiKeyInput: EditText
    private lateinit var backupKeyContainer: LinearLayout
    private lateinit var backupGeminiKeyInput: EditText
    private lateinit var autoStatus: TextView

    private lateinit var modelsCard: LinearLayout
    private lateinit var liveModelRowContainer: LinearLayout
    private lateinit var liveModelRow: LinearLayout
    private lateinit var visionModelRow: LinearLayout
    private lateinit var thinkingModelRow: LinearLayout
    private lateinit var fallbackNote: TextView
    private lateinit var testStatus: TextView

    private lateinit var confirmSwitch: Switch
    private lateinit var speakSwitch: Switch
    private lateinit var memorySwitch: Switch
    private lateinit var answerCardSwitch: Switch
    private lateinit var stayInAppSwitch: Switch
    private lateinit var assistSpotlightSwitch: Switch
    private lateinit var zeroPromptCaptureSwitch: Switch
    private lateinit var keepAliveSwitch: Switch
    private lateinit var shizukuSwitch: Switch
    private lateinit var speedProfileRow: LinearLayout
    private lateinit var maxStepsInput: EditText

    private var currentSpeedProfile: SpeedProfile = SpeedProfile.AUTO
    private var currentVisionModel: String = ""
    private var currentThinkingModel: String = ""
    private var currentLiveModel: String = ProviderConfig.DEFAULT_GEMINI_LIVE_MODEL
    private var autoFallbacks: List<String> = emptyList()
    private var fetchedVisionModels: List<ModelCatalog.ModelItem> = emptyList()
    private var fetchedLiveModels: List<ModelCatalog.ModelItem> = emptyList()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        isOnboarding = intent.getBooleanExtra(EXTRA_ONBOARDING, false)
        store = ProviderStore(this)
        currentConfig = store.load()
        selectedType = currentConfig.providerType
        currentVisionModel = currentConfig.visionModel
        currentThinkingModel = currentConfig.thinkingModel
        currentLiveModel = currentConfig.geminiLiveModel
        currentSpeedProfile = currentConfig.speedProfile
        autoFallbacks = currentConfig.fallbackModels

        val scroll = ScrollView(this).apply {
            setBackgroundColor(UiKit.BG)
            isFillViewport = true
        }
        val content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(content, MATCH_PARENT, WRAP_CONTENT)
        UiKit.applySystemBarPadding(scroll, content, horizDp = 22, topExtraDp = 12, bottomExtraDp = 28)

        // Header
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, UiKit.dp(this@ProviderSettingsActivity, 16))
        }
        header.addView(UiKit.backButton(this) { finish() }, LinearLayout.LayoutParams(UiKit.dp(this, 42), UiKit.dp(this, 42)))
        header.addView(
            UiKit.pageTitle(this, getString(if (isOnboarding) R.string.setup_provider_title else R.string.settings_title)).apply {
                textSize = 21f
                setPadding(UiKit.dp(this@ProviderSettingsActivity, 12), 0, UiKit.dp(this@ProviderSettingsActivity, 12), 0)
            },
            LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f),
        )
        content.addView(header)

        // Active provider quick selector (styled Dark OLED sheet)
        val activeLabel = UiKit.caption(this, "المزوّد النشط").apply {
            setPadding(UiKit.dp(this@ProviderSettingsActivity, 2), 0, 0, 0)
        }
        content.addView(activeLabel)
        activeProviderRow = UiKit.selectorRow(this, selectedType.displayName) {
            showProviderPickerSheet()
        }
        content.addView(activeProviderRow)

        // Connected keys overview stack
        providerListContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, UiKit.dp(this@ProviderSettingsActivity, 2), 0, UiKit.dp(this@ProviderSettingsActivity, 8))
        }
        content.addView(providerListContainer)

        // Zero-Extra-Cost Gemini Guide Card (shown when Gemini is selected)
        geminiZeroCostCard = UiKit.card(this).apply {
            background = UiKit.roundedBg(this@ProviderSettingsActivity, 0x1410b981, 16, 0x4410b981)
        }
        geminiZeroCostCard.addView(UiKit.sectionTitle(this, getString(R.string.gemini_free_guide_title)))
        geminiZeroCostCard.addView(
            UiKit.caption(this, getString(R.string.gemini_free_guide_body)).apply {
                setTextColor(UiKit.TEXT)
                textSize = 13f
                setPadding(0, UiKit.dp(this@ProviderSettingsActivity, 4), 0, UiKit.dp(this@ProviderSettingsActivity, 10))
            },
        )
        val claimCreditsBtn = UiKit.pillButton(
            this,
            getString(R.string.gemini_claim_credits_btn),
            primary = false,
            fill = 0x222dd4bf,
            ink = UiKit.CYAN,
            strokeColor = 0x552dd4bf,
        ).apply {
            textSize = 13f
            minHeight = UiKit.dp(this@ProviderSettingsActivity, 42)
            setOnClickListener {
                runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(AI_STUDIO_CREDITS_URL))) }
            }
        }
        geminiZeroCostCard.addView(claimCreditsBtn, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        content.addView(geminiZeroCostCard)

        // Dedicated connection card for the selected provider
        connectionCard = UiKit.card(this)
        val cardHead = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        connectHeaderIcon = ImageView(this).apply {
            setImageResource(providerIconRes(selectedType))
            imageTintList = ColorStateList.valueOf(accentFor(selectedType))
            contentDescription = null
        }
        cardHead.addView(
            connectHeaderIcon,
            LinearLayout.LayoutParams(UiKit.dp(this, 22), UiKit.dp(this, 22)).apply {
                marginEnd = UiKit.dp(this@ProviderSettingsActivity, 9)
            },
        )
        connectHeaderTitle = UiKit.sectionTitle(this, "").apply { setPadding(0, 0, 0, 0) }
        cardHead.addView(connectHeaderTitle, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        connectedRoleBadge = UiKit.badge(this, "صوت مباشر", 0x262dd4bf, UiKit.CYAN).apply {
            visibility = View.GONE
        }
        cardHead.addView(connectedRoleBadge)
        connectionCard.addView(cardHead)

        connectHeaderHint = UiKit.caption(this, "").apply {
            setPadding(0, UiKit.dp(this@ProviderSettingsActivity, 4), 0, UiKit.dp(this@ProviderSettingsActivity, 10))
        }
        connectionCard.addView(connectHeaderHint)

        // Connected state banner (shown when a key is already saved & user isn't replacing it)
        connectedBanner = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = UiKit.roundedBg(this@ProviderSettingsActivity, 0x1a10b981, 14, 0x5510b981)
            setPadding(UiKit.dp(this@ProviderSettingsActivity, 14), UiKit.dp(this@ProviderSettingsActivity, 12), UiKit.dp(this@ProviderSettingsActivity, 12), UiKit.dp(this@ProviderSettingsActivity, 12))
            visibility = View.GONE
        }
        val connLeft = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        connLeft.addView(
            TextView(this).apply {
                text = "متصل وجاهز"
                setTextColor(UiKit.GREEN)
                textSize = 14f
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            },
        )
        connectedKeyLabel = UiKit.caption(this, "").apply { textSize = 12.5f }
        connLeft.addView(connectedKeyLabel)
        connectedBanner.addView(connLeft, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))

        val replaceLink = miniAction("تغيير", UiKit.TEXT) {
            editingKey = true
            renderConnectionState()
        }
        val disconnectLink = miniAction("فصل", UiKit.DANGER) {
            confirmDisconnect(selectedType)
        }
        connectedBanner.addView(replaceLink)
        connectedBanner.addView(disconnectLink)
        connectionCard.addView(connectedBanner)

        // Key / OAuth entry section
        keyEntrySection = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        oauthBtn = UiKit.pillButton(this, "تسجيل الدخول عبر OpenRouter", primary = true).apply {
            setOnClickListener { startOpenRouterOAuth() }
        }
        keyEntrySection.addView(oauthBtn, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        orDivider = UiKit.caption(this, "أو اربط بمفتاح API").apply {
            gravity = Gravity.CENTER
            textSize = 12.5f
            setPadding(0, UiKit.dp(this@ProviderSettingsActivity, 12), 0, UiKit.dp(this@ProviderSettingsActivity, 8))
        }
        keyEntrySection.addView(orDivider)

        primaryKeyActionBtn = UiKit.pillButton(this, "لصق مفتاح API من الحافظة", primary = true).apply {
            setOnClickListener { pasteKeyFromClipboard() }
        }
        keyEntrySection.addView(primaryKeyActionBtn, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        getKeyBtn = UiKit.pillButton(this, "احصل على مفتاح مجاني ↗", primary = false).apply {
            setOnClickListener { openKeyPortal() }
        }
        keyEntrySection.addView(
            getKeyBtn,
            LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                topMargin = UiKit.dp(this@ProviderSettingsActivity, 8)
            },
        )

        baseUrlContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, UiKit.dp(this@ProviderSettingsActivity, 10), 0, 0)
        }
        baseUrlContainer.addView(UiKit.caption(this, "رابط الخادم"))
        baseUrlInput = UiKit.field(this, "http://192.168.1.100:11434/v1").apply {
            setText(currentConfig.baseUrl)
        }
        baseUrlContainer.addView(baseUrlInput)
        keyEntrySection.addView(baseUrlContainer)

        apiKeyContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, UiKit.dp(this@ProviderSettingsActivity, 6), 0, 0)
        }
        apiKeyContainer.addView(UiKit.caption(this, "مفتاح API (مشفّر محلياً على جهازك)"))
        apiKeyInput = UiKit.field(this, "الصق المفتاح هنا — يتم جلب الموديلات تلقائياً", password = true).apply {
            setText(currentConfig.apiKey)
        }
        apiKeyContainer.addView(apiKeyInput)
        keyEntrySection.addView(apiKeyContainer)

        connectionCard.addView(keyEntrySection)

        // Optional Backup Gemini API Key (automatic failover if free tier hits rate limit)
        backupKeyContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, UiKit.dp(this@ProviderSettingsActivity, 8), 0, 0)
        }
        backupKeyContainer.addView(UiKit.caption(this, "مفتاح Gemini احتياطي (اختياري — للتبديل التلقائي عند امتلاء الحد المجاني)"))
        backupGeminiKeyInput = UiKit.field(this, "مفتاح AI Studio ثانٍ (اختياري)", password = true).apply {
            setText(currentConfig.geminiBackupApiKey)
        }
        backupKeyContainer.addView(backupGeminiKeyInput)
        connectionCard.addView(backupKeyContainer)

        autoStatus = UiKit.caption(this, "").apply {
            setPadding(0, UiKit.dp(this@ProviderSettingsActivity, 8), 0, 0)
        }
        connectionCard.addView(autoStatus)
        content.addView(connectionCard)

        // Models Card (all pickers use custom Dark OLED bottom sheets)
        modelsCard = UiKit.card(this)
        val modelsHead = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        modelsHead.addView(UiKit.sectionTitle(this, "الموديلات"), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        modelsHead.addView(
            miniAction("تحديث القائمة", UiKit.CYAN) { fetchModelsNow(autoPick = true) },
        )
        modelsCard.addView(modelsHead)

        liveModelRowContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        liveModelRowContainer.addView(
            UiKit.caption(this, "موديل Gemini Live الصوتي المباشر (يعمل بمفتاحك المجاني)").apply {
                setPadding(0, UiKit.dp(this@ProviderSettingsActivity, 6), 0, 0)
            },
        )
        liveModelRow = UiKit.selectorRow(this, currentLiveModel, badgeLabel = "مباشر") {
            showLiveModelSheet()
        }
        liveModelRowContainer.addView(liveModelRow)
        modelsCard.addView(liveModelRowContainer)

        modelsCard.addView(UiKit.caption(this, "موديل الرؤية السريع"))
        visionModelRow = UiKit.selectorRow(this, currentVisionModel) {
            showVisionModelSheet()
        }
        modelsCard.addView(visionModelRow)

        modelsCard.addView(UiKit.caption(this, "موديل التفكير العميق (اختياري)"))
        thinkingModelRow = UiKit.selectorRow(this, currentThinkingModel.ifBlank { "نفس موديل الرؤية" }) {
            showThinkingModelSheet()
        }
        modelsCard.addView(thinkingModelRow)

        fallbackNote = UiKit.caption(this, "").apply {
            textSize = 12.5f
            setPadding(0, UiKit.dp(this@ProviderSettingsActivity, 2), 0, UiKit.dp(this@ProviderSettingsActivity, 8))
        }
        modelsCard.addView(fallbackNote)

        testStatus = UiKit.caption(this, "").apply {
            setPadding(0, 0, 0, UiKit.dp(this@ProviderSettingsActivity, 8))
        }
        modelsCard.addView(testStatus)

        val testRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val testBtn = UiKit.pillButton(this, "اختبار الاتصال", primary = false).apply {
            setOnClickListener { runConnectionTest() }
        }
        val benchBtn = UiKit.pillButton(this, getString(R.string.speed_benchmark_btn), primary = false).apply {
            setOnClickListener { runFastestBenchmark() }
        }
        testRow.addView(
            testBtn,
            LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply {
                marginEnd = UiKit.dp(this@ProviderSettingsActivity, 8)
            },
        )
        testRow.addView(benchBtn, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        modelsCard.addView(testRow, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        content.addView(modelsCard)

        // Safety & Behavior (shown outside quick onboarding)
        if (!isOnboarding) {
            val safetyCard = UiKit.card(this)
            safetyCard.addView(UiKit.sectionTitle(this, "الأمان والسلوك"))
            confirmSwitch = Switch(this).apply {
                text = "اسألني قبل الإرسال / الحذف / الدفع / التأكيد"
                setTextColor(UiKit.TEXT)
                isChecked = currentConfig.confirmationsEnabled
                setPadding(0, UiKit.dp(this@ProviderSettingsActivity, 6), 0, UiKit.dp(this@ProviderSettingsActivity, 6))
            }
            speakSwitch = Switch(this).apply {
                text = "قراءة الردود صوتياً (في وضع الرؤية الذكية)"
                setTextColor(UiKit.TEXT)
                isChecked = currentConfig.speakReplies
                setPadding(0, UiKit.dp(this@ProviderSettingsActivity, 6), 0, UiKit.dp(this@ProviderSettingsActivity, 6))
            }
            memorySwitch = Switch(this).apply {
                text = "تفعيل الذاكرة والتعلّم المحلي على الجهاز"
                setTextColor(UiKit.TEXT)
                isChecked = currentConfig.memoryEnabled
                setPadding(0, UiKit.dp(this@ProviderSettingsActivity, 6), 0, UiKit.dp(this@ProviderSettingsActivity, 6))
            }
            answerCardSwitch = Switch(this).apply {
                text = getString(R.string.setting_answer_card)
                setTextColor(UiKit.TEXT)
                isChecked = currentConfig.useAnswerCard
                setPadding(0, UiKit.dp(this@ProviderSettingsActivity, 6), 0, UiKit.dp(this@ProviderSettingsActivity, 6))
            }
            stayInAppSwitch = Switch(this).apply {
                text = getString(R.string.setting_stay_in_app)
                setTextColor(UiKit.TEXT)
                isChecked = currentConfig.stayInCurrentApp
                setPadding(0, UiKit.dp(this@ProviderSettingsActivity, 6), 0, UiKit.dp(this@ProviderSettingsActivity, 6))
            }
            assistSpotlightSwitch = Switch(this).apply {
                text = getString(R.string.setting_assist_spotlight)
                setTextColor(UiKit.TEXT)
                isChecked = currentConfig.assistLaunchesSpotlight
                setPadding(0, UiKit.dp(this@ProviderSettingsActivity, 6), 0, UiKit.dp(this@ProviderSettingsActivity, 6))
            }
            zeroPromptCaptureSwitch = Switch(this).apply {
                text = getString(R.string.setting_zero_prompt_capture)
                setTextColor(UiKit.TEXT)
                isChecked = currentConfig.useZeroPromptCapture
                setPadding(0, UiKit.dp(this@ProviderSettingsActivity, 6), 0, UiKit.dp(this@ProviderSettingsActivity, 6))
            }
            keepAliveSwitch = Switch(this).apply {
                text = getString(R.string.setting_always_ready_keep_alive)
                setTextColor(UiKit.TEXT)
                isChecked = currentConfig.alwaysReadyKeepAlive
                setPadding(0, UiKit.dp(this@ProviderSettingsActivity, 6), 0, UiKit.dp(this@ProviderSettingsActivity, 6))
            }
            shizukuSwitch = Switch(this).apply {
                text = getString(R.string.setting_shizuku_self_heal)
                setTextColor(UiKit.TEXT)
                isChecked = currentConfig.shizukuSelfHeal
                setPadding(0, UiKit.dp(this@ProviderSettingsActivity, 6), 0, UiKit.dp(this@ProviderSettingsActivity, 8))
                setOnCheckedChangeListener { _, checked ->
                    if (checked) {
                        if (!ShizukuRebinder.isShizukuRunning()) {
                            Toast.makeText(
                                this@ProviderSettingsActivity,
                                "Shizuku is not running on this device",
                                Toast.LENGTH_SHORT,
                            ).show()
                        } else if (!ShizukuRebinder.hasPermission()) {
                            ShizukuRebinder.requestPermission()
                        }
                    }
                }
            }
            safetyCard.addView(confirmSwitch)
            safetyCard.addView(speakSwitch)
            safetyCard.addView(memorySwitch)
            safetyCard.addView(answerCardSwitch)
            safetyCard.addView(stayInAppSwitch)
            safetyCard.addView(assistSpotlightSwitch)
            safetyCard.addView(zeroPromptCaptureSwitch)
            safetyCard.addView(keepAliveSwitch)
            safetyCard.addView(shizukuSwitch)

            safetyCard.addView(
                UiKit.caption(this, getString(R.string.setting_speed_mode)).apply {
                    setPadding(0, UiKit.dp(this@ProviderSettingsActivity, 8), 0, 0)
                },
            )
            speedProfileRow = UiKit.selectorRow(this, currentSpeedProfile.label) {
                showSpeedProfileSheet()
            }
            safetyCard.addView(speedProfileRow)

            val assistantBtn = UiKit.pillButton(this, getString(R.string.setting_digital_assistant), primary = false).apply {
                setOnClickListener {
                    runCatching { startActivity(Intent(Settings.ACTION_VOICE_INPUT_SETTINGS)) }
                        .onFailure { runCatching { startActivity(Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS)) } }
                }
            }
            safetyCard.addView(
                assistantBtn,
                LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                    bottomMargin = UiKit.dp(this@ProviderSettingsActivity, 10)
                },
            )

            safetyCard.addView(UiKit.caption(this, "الحد الأقصى للخطوات التلقائية (3..40)"))
            maxStepsInput = UiKit.field(this, "15").apply {
                inputType = InputType.TYPE_CLASS_NUMBER
                setText(currentConfig.maxSteps.toString())
            }
            safetyCard.addView(maxStepsInput)
            content.addView(safetyCard)
        } else {
            confirmSwitch = Switch(this).apply { isChecked = currentConfig.confirmationsEnabled }
            speakSwitch = Switch(this).apply { isChecked = currentConfig.speakReplies }
            memorySwitch = Switch(this).apply { isChecked = currentConfig.memoryEnabled }
            answerCardSwitch = Switch(this).apply { isChecked = currentConfig.useAnswerCard }
            stayInAppSwitch = Switch(this).apply { isChecked = currentConfig.stayInCurrentApp }
            assistSpotlightSwitch = Switch(this).apply { isChecked = currentConfig.assistLaunchesSpotlight }
            zeroPromptCaptureSwitch = Switch(this).apply { isChecked = currentConfig.useZeroPromptCapture }
            keepAliveSwitch = Switch(this).apply { isChecked = currentConfig.alwaysReadyKeepAlive }
            shizukuSwitch = Switch(this).apply { isChecked = currentConfig.shizukuSelfHeal }
            speedProfileRow = LinearLayout(this)
            maxStepsInput = EditText(this).apply { setText(currentConfig.maxSteps.toString()) }
        }

        val saveBtn = UiKit.pillButton(this, if (isOnboarding) "حفظ والمتابعة" else "حفظ الإعدادات", primary = true).apply {
            setOnClickListener { saveAndExit() }
        }
        content.addView(saveBtn, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            topMargin = UiKit.dp(this@ProviderSettingsActivity, 6)
        })

        // Auto-fetch live models whenever a key is typed or pasted
        apiKeyInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                if (suppressWatcher) return
                val key = s?.toString()?.trim().orEmpty()
                if (key.length >= 16) scheduleAutoFetch()
            }
        })

        setContentView(scroll)
        renderAll()
        if (store.isConnected(selectedType) || !selectedType.requiresApiKey) {
            fetchModelsNow(autoPick = false)
        }
    }

    private fun renderAll() {
        renderActiveProviderRow()
        renderProviderCards()
        renderConnectionState()
        renderModelRows()
    }

    private fun renderActiveProviderRow() {
        activeProviderRow.findViewWithTag<TextView>("value")?.text = selectedType.displayName.substringBefore(" (")
        val badgeView = activeProviderRow.findViewWithTag<TextView>("badge")
        val isConn = store.isConnected(selectedType)
        if (badgeView != null) {
            badgeView.text = if (isConn) "متصل" else "إعداد"
            badgeView.setTextColor(if (isConn) UiKit.GREEN else UiKit.MUTED)
            badgeView.background = UiKit.roundedBg(this, if (isConn) 0x2610b981 else 0x1affffff, 999, 0)
        }
    }

    private fun renderProviderCards() {
        providerListContainer.removeAllViews()
        val connected = store.connectedProviders()
        if (connected.size < 2) return

        providerListContainer.addView(
            UiKit.caption(this, "مفاتيحك المتصلة (${connected.size}) — اضغط للتبديل").apply {
                textSize = 12.5f
                setPadding(UiKit.dp(this@ProviderSettingsActivity, 2), UiKit.dp(this@ProviderSettingsActivity, 2), 0, UiKit.dp(this@ProviderSettingsActivity, 6))
            },
        )
        connected.forEach { type ->
            val isSelected = type == selectedType
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = UiKit.roundedBg(
                    this@ProviderSettingsActivity,
                    if (isSelected) 0x2210b981 else UiKit.SURFACE,
                    14,
                    if (isSelected) 0x8810b981.toInt() else UiKit.BORDER,
                )
                setPadding(UiKit.dp(this@ProviderSettingsActivity, 12), UiKit.dp(this@ProviderSettingsActivity, 10), UiKit.dp(this@ProviderSettingsActivity, 12), UiKit.dp(this@ProviderSettingsActivity, 10))
                setOnClickListener { selectProvider(type) }
            }
            val logoWrap = LinearLayout(this).apply {
                gravity = Gravity.CENTER
                val accent = accentFor(type)
                background = UiKit.roundedBg(
                    this@ProviderSettingsActivity,
                    (accent and 0x00ffffff) or 0x22000000,
                    10,
                    (accent and 0x00ffffff) or 0x44000000,
                )
                addView(
                    ImageView(this@ProviderSettingsActivity).apply {
                        setImageResource(providerIconRes(type))
                        imageTintList = ColorStateList.valueOf(accent)
                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    },
                    LinearLayout.LayoutParams(UiKit.dp(this@ProviderSettingsActivity, 18), UiKit.dp(this@ProviderSettingsActivity, 18)),
                )
            }
            row.addView(logoWrap, LinearLayout.LayoutParams(UiKit.dp(this, 34), UiKit.dp(this, 34)).apply {
                marginEnd = UiKit.dp(this@ProviderSettingsActivity, 12)
            })

            val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            col.addView(
                TextView(this).apply {
                    text = type.displayName.substringBefore(" (")
                    setTextColor(UiKit.TEXT)
                    textSize = 14.5f
                    typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                },
            )
            val masked = store.maskedKeyFor(type).ifBlank { "خادم محلي" }
            col.addView(UiKit.caption(this, "$masked · ${store.loadModelFor(type)}").apply {
                textSize = 12f
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            })
            row.addView(col, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))

            if (isSelected) {
                row.addView(UiKit.badge(this, "نشط", 0x262dd4bf, UiKit.CYAN))
            } else if (type == ProviderType.GEMINI) {
                row.addView(UiKit.badge(this, "مباشر", 0x2610b981, UiKit.GREEN))
            }

            providerListContainer.addView(
                row,
                LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                    bottomMargin = UiKit.dp(this@ProviderSettingsActivity, 8)
                },
            )
        }
    }

    private fun renderConnectionState() {
        val isGemini = selectedType == ProviderType.GEMINI
        val isOpenRouter = selectedType == ProviderType.OPENROUTER
        val isOllama = selectedType == ProviderType.OLLAMA
        val isConn = store.isConnected(selectedType) && !editingKey

        geminiZeroCostCard.visibility = if (isGemini) View.VISIBLE else View.GONE
        backupKeyContainer.visibility = if (isGemini) View.VISIBLE else View.GONE

        connectHeaderIcon.setImageResource(providerIconRes(selectedType))
        connectHeaderIcon.imageTintList = ColorStateList.valueOf(accentFor(selectedType))
        connectHeaderTitle.text = selectedType.displayName.substringBefore(" (")
        connectedRoleBadge.visibility = if (isGemini) View.VISIBLE else View.GONE
        connectHeaderHint.text = when {
            isGemini -> "مفتاح Google AI Studio مجاني بالكامل (أو برصيد اشتراك Google AI Pro/Ultra) — يشغّل الصوت المباشر والتحكم بالشاشة."
            isOpenRouter -> "سجّل الدخول بضغطة عبر OpenRouter للوصول لموديلات رؤية مجانية (:free)."
            selectedType == ProviderType.GROQ -> "مفتاح GroqCloud مجاني لاستجابة فائقة السرعة."
            isOllama -> "اربط بخادم Ollama المحلي عبر Wi-Fi أو Tailscale — مجاني 100% وخاص بك."
            else -> selectedType.keyHint
        }

        if (isConn) {
            connectedBanner.visibility = View.VISIBLE
            connectedKeyLabel.text = if (isOllama) baseUrlInput.text.toString().trim() else store.maskedKeyFor(selectedType).ifBlank { "تم الإعداد" }
            keyEntrySection.visibility = View.GONE
        } else {
            connectedBanner.visibility = View.GONE
            keyEntrySection.visibility = View.VISIBLE
            oauthBtn.visibility = if (isOpenRouter) View.VISIBLE else View.GONE
            orDivider.visibility = if (isOpenRouter) View.VISIBLE else View.GONE
            primaryKeyActionBtn.visibility = if (selectedType.requiresApiKey) View.VISIBLE else View.GONE
            primaryKeyActionBtn.text = if (isGemini) "لصق مفتاح Google AI Studio" else "لصق مفتاح API من الحافظة"
            primaryKeyActionBtn.background = UiKit.roundedBg(
                this,
                if (isOpenRouter) UiKit.SURFACE_ALT else UiKit.CTA_FILL,
                999,
                if (isOpenRouter) UiKit.BORDER else 0,
            )
            primaryKeyActionBtn.setTextColor(if (isOpenRouter) UiKit.TEXT else UiKit.CTA_INK)

            getKeyBtn.visibility = if (selectedType.requiresApiKey) View.VISIBLE else View.GONE
            getKeyBtn.text = when {
                isGemini -> "احصل على مفتاح مجاني من AI Studio ↗"
                isOpenRouter -> "احصل على مفتاح من OpenRouter ↗"
                else -> "احصل على مفتاح مجاني من Groq ↗"
            }
            apiKeyContainer.visibility = if (isOllama) View.GONE else View.VISIBLE
            baseUrlContainer.visibility = if (isOllama || selectedType == ProviderType.OPENAI_COMPATIBLE) View.VISIBLE else View.GONE
        }
    }

    private fun renderModelRows() {
        val showLive = selectedType == ProviderType.GEMINI || store.isConnected(ProviderType.GEMINI)
        liveModelRowContainer.visibility = if (showLive) View.VISIBLE else View.GONE
        liveModelRow.findViewWithTag<TextView>("value")?.text = currentLiveModel.ifBlank { ProviderConfig.DEFAULT_GEMINI_LIVE_MODEL }
        visionModelRow.findViewWithTag<TextView>("value")?.text = currentVisionModel.ifBlank { selectedType.defaultVisionModel }
        thinkingModelRow.findViewWithTag<TextView>("value")?.text = currentThinkingModel.ifBlank { "نفس موديل الرؤية" }
        speedProfileRow.findViewWithTag<TextView>("value")?.text = currentSpeedProfile.label
        fallbackNote.text = if (autoFallbacks.isNotEmpty()) {
            "تبديل تلقائي عند الانشغال: ${autoFallbacks.joinToString("، ")}"
        } else {
            "يتم جلب الموديلات مباشرة واختيار الأسرع والأنسب تلقائياً."
        }
    }

    private fun showProviderPickerSheet() {
        val options = ProviderType.entries.map { type ->
            val connected = store.isConnected(type)
            val sub = when {
                connected && type.requiresApiKey -> "متصل · ${store.maskedKeyFor(type)}"
                connected -> "مُعدّ · ${store.loadBaseUrlFor(type)}"
                type == ProviderType.OPENROUTER -> "تسجيل بضغطة · موديلات رؤية مجانية"
                type == ProviderType.GEMINI -> "مفتاح AI Studio مجاني أو برصيد اشتراكك · صوت مباشر"
                type == ProviderType.OLLAMA -> "خادم محلي · بدون مفتاح API"
                else -> type.keyHint
            }
            DarkSheets.SheetOption(
                id = type.id,
                title = type.displayName.substringBefore(" ("),
                subtitle = sub,
                badge = when {
                    connected -> "متصل"
                    type == ProviderType.OPENROUTER -> "OAuth"
                    type == ProviderType.GEMINI -> "صوت مباشر"
                    else -> null
                },
                badgeColor = if (connected) UiKit.GREEN else UiKit.CYAN,
                badgeBg = if (connected) 0x2610b981 else 0x262dd4bf,
                iconRes = providerIconRes(type),
                iconTint = accentFor(type),
            )
        }
        DarkSheets.showPickerSheet(
            context = this,
            title = "اختر مزوّد الذكاء الاصطناعي",
            subtitle = "يمكنك ربط أكثر من مزوّد والتبديل بينها في أي لحظة.",
            options = options,
            selectedId = selectedType.id,
            searchable = false,
        ) { chosen ->
            selectProvider(ProviderType.fromId(chosen.id))
        }
    }

    private fun showVisionModelSheet() {
        val source = fetchedVisionModels.ifEmpty {
            listOf(ModelCatalog.ModelItem(currentVisionModel.ifBlank { selectedType.defaultVisionModel }))
        }
        val options = source.map { item ->
            DarkSheets.SheetOption(
                id = item.id,
                title = item.id,
                subtitle = item.displayLabel.takeIf { it != item.id && !it.startsWith("[FREE]") },
                badge = if (item.free) "مجاني" else null,
                badgeColor = UiKit.GREEN,
                badgeBg = 0x2610b981,
            )
        } + DarkSheets.SheetOption("__custom__", "إدخال اسم الموديل يدوياً…", "اكتب معرّف أي موديل مخصّص")

        DarkSheets.showPickerSheet(
            context = this,
            title = "اختر موديل الرؤية",
            subtitle = "${options.size - 1} موديل متاح من ${selectedType.displayName.substringBefore(" (")}",
            options = options,
            selectedId = currentVisionModel,
            searchable = true,
            searchHint = "ابحث عن موديل…",
        ) { chosen ->
            if (chosen.id == "__custom__") {
                promptCustomModel("معرّف موديل الرؤية", currentVisionModel) { id ->
                    currentVisionModel = id
                    renderModelRows()
                }
            } else {
                currentVisionModel = chosen.id
                renderModelRows()
            }
        }
    }

    private fun showThinkingModelSheet() {
        val baseOptions = mutableListOf(
            DarkSheets.SheetOption("", "نفس موديل الرؤية (متوقف)", "استخدام موديل الرؤية السريع لكل خطوة"),
        )
        fetchedVisionModels.forEach { item ->
            baseOptions += DarkSheets.SheetOption(
                id = item.id,
                title = item.id,
                badge = if (item.free) "مجاني" else null,
                badgeColor = UiKit.GREEN,
                badgeBg = 0x2610b981,
            )
        }
        baseOptions += DarkSheets.SheetOption("__custom__", "إدخال اسم الموديل يدوياً…")

        DarkSheets.showPickerSheet(
            context = this,
            title = "اختر موديل التفكير العميق",
            subtitle = "موديل إضافي يُستخدم فقط عند تكرار فشل خطوة.",
            options = baseOptions,
            selectedId = currentThinkingModel,
            searchable = true,
            searchHint = "ابحث عن موديل تفكير…",
        ) { chosen ->
            if (chosen.id == "__custom__") {
                promptCustomModel("معرّف موديل التفكير", currentThinkingModel) { id ->
                    currentThinkingModel = id
                    renderModelRows()
                }
            } else {
                currentThinkingModel = chosen.id
                renderModelRows()
            }
        }
    }

    private fun showLiveModelSheet() {
        val source = fetchedLiveModels.ifEmpty {
            listOf(ModelCatalog.ModelItem(ProviderConfig.DEFAULT_GEMINI_LIVE_MODEL, "Gemini Live (الافتراضي)"))
        }
        val options = source.map { item ->
            DarkSheets.SheetOption(
                id = item.id,
                title = item.id,
                subtitle = item.displayLabel.takeIf { it != item.id },
                badge = "مباشر",
                badgeColor = UiKit.CYAN,
                badgeBg = 0x262dd4bf,
            )
        } + DarkSheets.SheetOption("__custom__", "إدخال اسم الموديل يدوياً…")

        DarkSheets.showPickerSheet(
            context = this,
            title = "اختر موديل Gemini Live الصوتي",
            subtitle = "يعمل تلقائياً بمفتاح Google AI Studio الخاص بك.",
            options = options,
            selectedId = currentLiveModel,
            searchable = options.size >= 5,
            searchHint = "ابحث عن موديل مباشر…",
        ) { chosen ->
            if (chosen.id == "__custom__") {
                promptCustomModel("معرّف موديل Gemini Live", currentLiveModel) { id ->
                    currentLiveModel = id
                    renderModelRows()
                }
            } else {
                currentLiveModel = chosen.id
                renderModelRows()
            }
        }
    }

    private fun promptCustomModel(title: String, hint: String, onPick: (String) -> Unit) {
        DarkSheets.showInputSheet(this, title, hint.ifBlank { "model-id" }, "تطبيق") { value ->
            val clean = value.trim()
            if (clean.isNotEmpty()) onPick(clean)
        }
    }

    private fun selectProvider(type: ProviderType) {
        selectedType = type
        editingKey = false
        suppressWatcher = true
        baseUrlInput.setText(store.loadBaseUrlFor(type))
        apiKeyInput.setText(store.loadKeyFor(type))
        suppressWatcher = false
        currentVisionModel = store.loadModelFor(type)
        currentThinkingModel = store.loadThinkingModelFor(type)
        autoFallbacks = store.loadFallbacksFor(type)
        fetchedVisionModels = emptyList()
        testStatus.text = ""
        autoStatus.text = ""
        renderAll()
        if (store.isConnected(type) || !type.requiresApiKey) {
            fetchModelsNow(autoPick = false)
        }
    }

    private fun confirmDisconnect(type: ProviderType) {
        DarkSheets.showConfirmSheet(
            context = this,
            title = "فصل ${type.displayName.substringBefore(" (")}؟",
            message = "سيتم حذف المفتاح المشفّر من هذا الهاتف فقط.",
            confirmLabel = "فصل",
            destructive = true,
        ) {
            store.disconnect(type)
            suppressWatcher = true
            apiKeyInput.setText("")
            suppressWatcher = false
            editingKey = false
            autoStatus.text = ""
            renderAll()
        }
    }

    private fun scheduleAutoFetch() {
        fetchDebounceJob?.cancel()
        fetchDebounceJob = uiScope.launch {
            delay(550L)
            fetchModelsNow(autoPick = true)
        }
    }

    private fun startOpenRouterOAuth() {
        activeOAuth?.let { oauth.cancel(it) }
        val session = runCatching { oauth.begin() }.getOrElse { err ->
            Toast.makeText(this, "تعذّر بدء تسجيل الدخول: ${err.message}", Toast.LENGTH_LONG).show()
            return
        }
        activeOAuth = session
        autoStatus.setTextColor(UiKit.CYAN)
        autoStatus.text = "أكمل تسجيل الدخول في OpenRouter من المتصفح…"
        runCatching {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(session.authUrl)))
        }.onFailure {
            oauth.cancel(session)
            activeOAuth = null
            Toast.makeText(this, "لم يتم العثور على متصفح لفتح الصفحة", Toast.LENGTH_LONG).show()
            return
        }

        uiScope.launch {
            runCatching {
                val code = oauth.awaitCode(session)
                autoStatus.text = "جارٍ حفظ مفتاح OpenRouter بأمان…"
                oauth.exchange(code, session.pkce.verifier)
            }.onSuccess { key ->
                activeOAuth = null
                suppressWatcher = true
                apiKeyInput.setText(key)
                suppressWatcher = false
                editingKey = false
                store.save(buildFormConfig())
                autoStatus.setTextColor(UiKit.GREEN)
                autoStatus.text = "تم الربط مع OpenRouter. جارٍ اختيار أفضل الموديلات المجانية…"
                renderAll()
                fetchModelsNow(autoPick = true)
            }.onFailure { err ->
                activeOAuth = null
                autoStatus.setTextColor(UiKit.DANGER)
                autoStatus.text = err.message ?: "تم إلغاء تسجيل الدخول"
            }
        }
    }

    private fun openKeyPortal() {
        val url = when (selectedType) {
            ProviderType.GEMINI -> "https://aistudio.google.com/apikey"
            ProviderType.OPENROUTER -> "https://openrouter.ai/keys"
            ProviderType.GROQ -> "https://console.groq.com/keys"
            else -> return
        }
        runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
    }

    private fun pasteKeyFromClipboard() {
        val cm = getSystemService(ClipboardManager::class.java)
        val clip = cm?.primaryClip?.getItemAt(0)?.text?.toString()?.trim().orEmpty()
        if (clip.isEmpty()) {
            Toast.makeText(this, "الحافظة فارغة", Toast.LENGTH_SHORT).show()
            return
        }
        apiKeyInput.setText(clip)
        autoStatus.setTextColor(UiKit.CYAN)
        autoStatus.text = "تم لصق المفتاح — جارٍ فحص الموديلات المتاحة…"
        fetchModelsNow(autoPick = true)
    }

    private fun fetchModelsNow(autoPick: Boolean) {
        val draft = buildFormConfig()
        val urlErr = runCatching { ProviderConfig.validateBaseUrl(draft.baseUrl) }.exceptionOrNull()?.message
        if (urlErr != null) {
            autoStatus.setTextColor(UiKit.DANGER)
            autoStatus.text = urlErr
            return
        }
        if (draft.providerType.requiresApiKey && draft.effectiveVisionKey().isBlank()) return

        autoStatus.setTextColor(UiKit.CYAN)
        autoStatus.text = "جارٍ التحقق من الموديلات المتاحة…"

        uiScope.launch {
            val result = withContext(Dispatchers.IO) { ModelCatalog.fetch(draft) }
            result.onSuccess { catalog ->
                fetchedVisionModels = catalog.visionModels
                if (catalog.liveModels.isNotEmpty()) fetchedLiveModels = catalog.liveModels

                val picked = SmartModelSelector.select(draft.providerType, catalog)
                if (autoPick || currentVisionModel.isBlank() || catalog.visionModels.none { it.id == currentVisionModel }) {
                    picked.vision?.let { currentVisionModel = it }
                    picked.thinking?.let { currentThinkingModel = it }
                    autoFallbacks = picked.fallbacks
                } else if (autoFallbacks.isEmpty()) {
                    autoFallbacks = picked.fallbacks
                }
                if (catalog.liveModels.isNotEmpty() && (autoPick || catalog.liveModels.none { it.id == currentLiveModel })) {
                    picked.live?.let { currentLiveModel = it }
                }

                if (draft.providerType.requiresApiKey && draft.apiKey.isNotBlank()) {
                    store.save(buildFormConfig())
                    editingKey = false
                }

                autoStatus.setTextColor(UiKit.GREEN)
                val liveInfo = if (catalog.liveModels.isNotEmpty()) " · ${catalog.liveModels.size} صوت مباشر" else ""
                autoStatus.text = "جاهز — تم تحميل ${catalog.visionModels.size} موديل$liveInfo واختيار الأسرع تلقائياً."
                renderAll()
            }.onFailure { err ->
                autoStatus.setTextColor(UiKit.DANGER)
                autoStatus.text = err.message ?: "تعذّر جلب الموديلات"
            }
        }
    }

    private fun buildFormConfig(): ProviderConfig {
        val steps = maxStepsInput.text.toString().toIntOrNull()?.coerceIn(3, 40) ?: 15
        val key = apiKeyInput.text.toString().trim()
        val liveKey = if (selectedType == ProviderType.GEMINI && key.isNotBlank()) {
            key
        } else {
            store.loadKeyFor(ProviderType.GEMINI)
        }
        return currentConfig.copy(
            mode = SessionMode.GEMINI_LIVE,
            providerType = selectedType,
            baseUrl = baseUrlInput.text.toString().trim(),
            visionModel = currentVisionModel.trim().ifBlank { selectedType.defaultVisionModel },
            thinkingModel = currentThinkingModel.trim(),
            fallbackModels = autoFallbacks,
            geminiLiveModel = currentLiveModel.trim().ifBlank { ProviderConfig.DEFAULT_GEMINI_LIVE_MODEL },
            apiKey = key,
            geminiApiKey = liveKey,
            geminiBackupApiKey = backupGeminiKeyInput.text.toString().trim(),
            confirmationsEnabled = confirmSwitch.isChecked,
            speakReplies = speakSwitch.isChecked,
            memoryEnabled = memorySwitch.isChecked,
            useAnswerCard = answerCardSwitch.isChecked,
            stayInCurrentApp = stayInAppSwitch.isChecked,
            assistLaunchesSpotlight = assistSpotlightSwitch.isChecked,
            useZeroPromptCapture = zeroPromptCaptureSwitch.isChecked,
            speedProfile = currentSpeedProfile,
            alwaysReadyKeepAlive = keepAliveSwitch.isChecked,
            shizukuSelfHeal = shizukuSwitch.isChecked,
            maxSteps = steps,
        )
    }

    private fun showSpeedProfileSheet() {
        val options = SpeedProfile.entries.map { profile ->
            DarkSheets.SheetOption(
                id = profile.id,
                title = profile.label,
                subtitle = profile.subtitle,
            )
        }
        DarkSheets.showPickerSheet(
            context = this,
            title = getString(R.string.setting_speed_mode),
            subtitle = "يتحكم بجودة لقطات الشاشة وتوفير استهلاك البيانات والحصة المجانية.",
            options = options,
            selectedId = currentSpeedProfile.id,
            searchable = false,
        ) { chosen ->
            currentSpeedProfile = SpeedProfile.fromId(chosen.id)
            renderModelRows()
        }
    }

    private fun runFastestBenchmark() {
        val draft = buildFormConfig()
        val urlErr = runCatching { ProviderConfig.validateBaseUrl(draft.baseUrl) }.exceptionOrNull()?.message
        if (urlErr != null) {
            testStatus.setTextColor(UiKit.DANGER)
            testStatus.text = urlErr
            return
        }
        testStatus.setTextColor(UiKit.CYAN)
        testStatus.text = "جارٍ قياس أسرع موديل على شبكتك…"
        uiScope.launch {
            val ranked = withContext(Dispatchers.IO) {
                VisionProviderFactory.benchmarkFastest(draft, maxCandidates = 3)
            }
            if (ranked.isEmpty()) {
                testStatus.setTextColor(UiKit.DANGER)
                testStatus.text = "لم يستجب أي موديل أثناء الفحص"
                return@launch
            }
            val (bestModel, bestMs) = ranked.first()
            currentVisionModel = bestModel
            val summary = ranked.joinToString(" · ") { (m, ms) -> "${m.substringAfterLast('/')}: ${ms}ms" }
            testStatus.setTextColor(UiKit.GREEN)
            testStatus.text = "الأسرع: $bestModel (${bestMs}ms) — $summary"
            renderModelRows()
        }
    }

    private fun runConnectionTest() {
        val draft = buildFormConfig()
        val urlErr = runCatching { ProviderConfig.validateBaseUrl(draft.baseUrl) }.exceptionOrNull()?.message
        if (urlErr != null) {
            testStatus.setTextColor(UiKit.DANGER)
            testStatus.text = urlErr
            return
        }
        testStatus.setTextColor(UiKit.CYAN)
        testStatus.text = "جارٍ اختبار الاتصال مع ${draft.providerType.displayName.substringBefore(" (")}…"
        uiScope.launch {
            val result = withContext(Dispatchers.IO) {
                VisionProviderFactory.createResilient(draft).testConnection()
            }
            result.onSuccess { msg ->
                testStatus.setTextColor(UiKit.GREEN)
                testStatus.text = msg
            }.onFailure { err ->
                testStatus.setTextColor(UiKit.DANGER)
                testStatus.text = err.message ?: "فشل الاتصال"
            }
        }
    }

    private fun saveAndExit() {
        val draft = buildFormConfig()
        val urlErr = runCatching { ProviderConfig.validateBaseUrl(draft.baseUrl) }.exceptionOrNull()?.message
        if (urlErr != null) {
            Toast.makeText(this, urlErr, Toast.LENGTH_LONG).show()
            return
        }
        store.save(draft)
        KeepAliveService.sync(this)
        setResult(RESULT_OK)
        if (!isOnboarding) {
            Toast.makeText(this, "تم الحفظ (${draft.providerType.displayName.substringBefore(" (")})", Toast.LENGTH_SHORT).show()
        }
        finish()
    }

    private fun miniAction(label: String, color: Int, onClick: () -> Unit): TextView = TextView(this).apply {
        text = label
        setTextColor(color)
        textSize = 13f
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        setPadding(UiKit.dp(this@ProviderSettingsActivity, 10), UiKit.dp(this@ProviderSettingsActivity, 6), UiKit.dp(this@ProviderSettingsActivity, 4), UiKit.dp(this@ProviderSettingsActivity, 6))
        setOnClickListener { onClick() }
    }

    private fun providerIconRes(type: ProviderType): Int = when (type) {
        ProviderType.GEMINI -> R.drawable.ic_provider_gemini
        ProviderType.OPENROUTER -> R.drawable.ic_provider_openrouter
        ProviderType.GROQ -> R.drawable.ic_provider_groq
        ProviderType.OLLAMA -> R.drawable.ic_provider_ollama
        ProviderType.OPENAI_COMPATIBLE -> R.drawable.ic_provider_custom
    }

    private fun monogramFor(type: ProviderType): String = when (type) {
        ProviderType.GEMINI -> "G"
        ProviderType.OPENROUTER -> "OR"
        ProviderType.GROQ -> "Q"
        ProviderType.OLLAMA -> "O"
        ProviderType.OPENAI_COMPATIBLE -> "C"
    }

    private fun accentFor(type: ProviderType): Int = when (type) {
        ProviderType.GEMINI -> UiKit.CYAN
        ProviderType.OPENROUTER -> 0xffa78bfa.toInt()
        ProviderType.GROQ -> UiKit.AMBER
        ProviderType.OLLAMA -> UiKit.GREEN
        ProviderType.OPENAI_COMPATIBLE -> UiKit.ACCENT
    }

    override fun onDestroy() {
        activeOAuth?.let { oauth.cancel(it) }
        fetchDebounceJob?.cancel()
        uiScope.cancel()
        super.onDestroy()
    }
}
