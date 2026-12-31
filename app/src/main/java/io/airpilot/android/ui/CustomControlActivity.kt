// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 Rafeeq Personal Assistant (derived from AirPilot: https://github.com/0PeterAdel/airpilot)

package io.airpilot.android.ui

import android.content.Context
import android.graphics.Typeface
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import io.airpilot.android.ArabicLocale
import io.airpilot.android.R
import io.airpilot.android.agent.CustomCommandKind
import io.airpilot.android.agent.CustomControlProfile
import io.airpilot.android.agent.CustomControlStore
import io.airpilot.android.agent.CustomVoiceCommand
import io.airpilot.android.agent.DialectStyle

/**
 * Pure OLED Arabic screen ("أوامري وقواعدي الخاصة") where the user defines:
 * - Their personal name, assistant name, and preferred Arabic dialect (Libyan / MSA / Ultra-brief)
 * - Free-form standing control rules injected into Gemini at highest priority
 * - Personal 0-token voice shortcuts (say X -> open app / settings / search / custom Gemini prompt)
 */
class CustomControlActivity : ComponentActivity() {
    private lateinit var store: CustomControlStore
    private lateinit var ownerNameField: EditText
    private lateinit var assistantNameField: EditText
    private lateinit var dialectRow: LinearLayout
    private lateinit var rulesField: EditText
    private lateinit var commandsContainer: LinearLayout

    private var selectedDialect: DialectStyle = DialectStyle.LIBYAN
    private val commands = mutableListOf<CustomVoiceCommand>()

    companion object {
        private val RULE_PRESETS = listOf(
            "اسألني دائماً قبل إرسال أي رسالة أو حذف شيء",
            "نفّذ الأوامر فوراً بدون كلام زايد",
            "استخدم واتساب بزنس بدل واتساب العادي",
            "تكلم معايا باللهجة الليبية دائماً",
            "لا تفتح التطبيقات البنكية أبداً",
            "إذا قلت وضع النوم اكتم الصوت وافتح المنبه",
        )
    }

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(ArabicLocale.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = CustomControlStore(this)
        val profile = store.load()
        selectedDialect = profile.dialect
        commands.clear()
        commands.addAll(profile.commands)

        val scroll = ScrollView(this).apply {
            setBackgroundColor(UiKit.BG)
            isFillViewport = true
        }
        val content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(content, MATCH_PARENT, WRAP_CONTENT)
        UiKit.applySystemBarPadding(scroll, content, horizDp = 20, topExtraDp = 12, bottomExtraDp = 28)

        // Header
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, UiKit.dp(this@CustomControlActivity, 16))
        }
        header.addView(UiKit.backButton(this) { finish() }, LinearLayout.LayoutParams(UiKit.dp(this, 42), UiKit.dp(this, 42)))
        header.addView(
            UiKit.pageTitle(this, getString(R.string.custom_control_title)).apply {
                textSize = 21f
                setPadding(UiKit.dp(this@CustomControlActivity, 12), 0, UiKit.dp(this@CustomControlActivity, 12), 0)
            },
            LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f),
        )
        content.addView(header)

        // Card 1: Identity & Dialect
        val idCard = UiKit.card(this)
        idCard.addView(UiKit.sectionTitle(this, "هويتك واللهجة المفضّلة"))
        idCard.addView(UiKit.caption(this, "خصّص كيف يناديك المساعد وبأي لهجة يرد عليك."))

        idCard.addView(UiKit.caption(this, "اسمك الشخصي (اختياري)").apply {
            setPadding(0, UiKit.dp(this@CustomControlActivity, 10), 0, 0)
        })
        ownerNameField = UiKit.field(this, "مثال: إلياس").apply { setText(profile.ownerName) }
        idCard.addView(ownerNameField)

        idCard.addView(UiKit.caption(this, "اسم مساعدك الشخصي"))
        assistantNameField = UiKit.field(this, "رفيق").apply { setText(profile.assistantName) }
        idCard.addView(assistantNameField)

        idCard.addView(UiKit.caption(this, "أسلوب الكلام واللهجة"))
        dialectRow = UiKit.selectorRow(this, selectedDialect.labelAr) { showDialectSheet() }
        idCard.addView(dialectRow)
        content.addView(idCard)

        // Card 2: Standing Control Rules
        val rulesCard = UiKit.card(this)
        rulesCard.addView(UiKit.sectionTitle(this, "قواعدك الخاصة (يتحكم كيف ما تقول له)"))
        rulesCard.addView(UiKit.caption(this, "اكتب أي تعليمات تريد من المساعد الالتزام بها دائماً في كل محادثة وأمر. اضغط على أي قاعدة جاهزة لإضافتها:"))

        val chipScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            setPadding(0, UiKit.dp(this@CustomControlActivity, 10), 0, UiKit.dp(this@CustomControlActivity, 6))
        }
        val chipRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        RULE_PRESETS.forEach { preset ->
            val chip = TextView(this).apply {
                text = "+ $preset"
                setTextColor(UiKit.CYAN)
                textSize = 12.5f
                background = UiKit.roundedBg(this@CustomControlActivity, 0x1a2dd4bf, 999, 0x442dd4bf)
                setPadding(UiKit.dp(this@CustomControlActivity, 12), UiKit.dp(this@CustomControlActivity, 7), UiKit.dp(this@CustomControlActivity, 12), UiKit.dp(this@CustomControlActivity, 7))
                setOnClickListener {
                    val cur = rulesField.text?.toString().orEmpty().trim()
                    if (!cur.contains(preset)) {
                        val next = if (cur.isEmpty()) preset else "$cur\n$preset"
                        rulesField.setText(next)
                        rulesField.setSelection(next.length)
                    }
                }
            }
            chipRow.addView(
                chip,
                LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
                    marginEnd = UiKit.dp(this@CustomControlActivity, 8)
                },
            )
        }
        chipScroll.addView(chipRow)
        rulesCard.addView(chipScroll)

        rulesField = EditText(this).apply {
            hint = "اكتب قواعدك هنا (كل قاعدة في سطر)…"
            setHintTextColor(0xff6b7280.toInt())
            setTextColor(UiKit.TEXT)
            textSize = 14f
            gravity = Gravity.TOP or Gravity.START
            minLines = 4
            maxLines = 8
            isSingleLine = false
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            background = UiKit.roundedBg(this@CustomControlActivity, UiKit.SURFACE_ALT, 12, UiKit.BORDER)
            setPadding(UiKit.dp(this@CustomControlActivity, 14), UiKit.dp(this@CustomControlActivity, 12), UiKit.dp(this@CustomControlActivity, 14), UiKit.dp(this@CustomControlActivity, 12))
            setText(profile.customRules)
        }
        rulesCard.addView(
            rulesField,
            LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                topMargin = UiKit.dp(this@CustomControlActivity, 6)
            },
        )
        content.addView(rulesCard)

        // Card 3: Personal 0-Token Voice Shortcuts
        val cmdCard = UiKit.card(this)
        val cmdHeader = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        cmdHeader.addView(UiKit.sectionTitle(this, "اختصاراتي الصوتية الخاصة (0 توكن)"), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        val addCmdBtn = UiKit.pillButton(this, "+ إضافة", primary = false, fill = 0x1a10b981, ink = UiKit.GREEN, strokeColor = 0x4410b981).apply {
            minHeight = UiKit.dp(this@CustomControlActivity, 36)
            textSize = 12.5f
            setPadding(UiKit.dp(this@CustomControlActivity, 14), 0, UiKit.dp(this@CustomControlActivity, 14), 0)
            setOnClickListener { promptAddCommand() }
        }
        cmdHeader.addView(addCmdBtn)
        cmdCard.addView(cmdHeader)
        cmdCard.addView(UiKit.caption(this, "اربط أي عبارة تقولها بصوتك بتنفيذ مباشر فوري (فتح تطبيق، إعدادات، بحث، أو أمر مخصّص).").apply {
            setPadding(0, UiKit.dp(this@CustomControlActivity, 4), 0, UiKit.dp(this@CustomControlActivity, 10))
        })

        commandsContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        cmdCard.addView(commandsContainer)
        content.addView(cmdCard)

        // Save button
        val saveBtn = UiKit.pillButton(this, "حفظ القواعد والأوامر", primary = true).apply {
            setOnClickListener { saveAndClose() }
        }
        content.addView(saveBtn, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            topMargin = UiKit.dp(this@CustomControlActivity, 6)
        })

        setContentView(scroll)
        renderCommands()
    }

    private fun showDialectSheet() {
        val opts = DialectStyle.entries.map { d ->
            DarkSheets.SheetOption(
                id = d.id,
                title = d.labelAr,
                subtitle = when (d) {
                    DialectStyle.LIBYAN -> "يفهم ويرد باللهجة الليبية بشكل طبيعي ومختصر"
                    DialectStyle.MSA -> "لغة عربية فصحى واضحة ومباشرة"
                    DialectStyle.ULTRA_BRIEF -> "ينفّذ الأوامر فوراً بكلمة واحدة (تم / حاضر)"
                },
            )
        }
        DarkSheets.showPickerSheet(
            context = this,
            title = "اختر اللهجة وأسلوب الرد",
            options = opts,
            selectedId = selectedDialect.id,
            searchable = false,
        ) { chosen ->
            selectedDialect = DialectStyle.fromId(chosen.id)
            dialectRow.findViewWithTag<TextView>("value")?.text = selectedDialect.labelAr
        }
    }

    private fun promptAddCommand() {
        val kindOpts = CustomCommandKind.entries.map { k ->
            DarkSheets.SheetOption(
                id = k.id,
                title = k.labelAr,
                subtitle = when (k) {
                    CustomCommandKind.OPEN_APP -> "مثال: لما أقول «افتح شغلي» → افتح واتساب بزنس (0 توكن)"
                    CustomCommandKind.OPEN_SETTINGS -> "مثال: لما أقول «نت» → افتح إعدادات الواي فاي (0 توكن)"
                    CustomCommandKind.WEB_SEARCH -> "مثال: لما أقول «الطقس» → ابحث عن طقس طرابلس (0 توكن)"
                    CustomCommandKind.AI_PROMPT -> "مثال: لما أقول «جهّزلي الصبح» → ينفّذ خطة ذكية عبر Gemini"
                },
            )
        }
        DarkSheets.showPickerSheet(
            context = this,
            title = "نوع الاختصار الصوتي",
            options = kindOpts,
            selectedId = CustomCommandKind.OPEN_APP.id,
            searchable = false,
        ) { chosenKind ->
            val kind = CustomCommandKind.fromId(chosenKind.id)
            DarkSheets.showInputSheet(
                this,
                "العبارة التي ستقولها بصوتك",
                "مثال: افتح شغلي أو وضع الطوارئ",
                "التالي",
            ) { trigger ->
                val cleanTrigger = trigger.trim()
                if (cleanTrigger.isEmpty()) return@showInputSheet
                val targetHint = when (kind) {
                    CustomCommandKind.OPEN_APP -> "اسم التطبيق (مثال: واتساب أو يوتيوب)"
                    CustomCommandKind.OPEN_SETTINGS -> "القسم (wifi، bluetooth، sound، battery)"
                    CustomCommandKind.WEB_SEARCH -> "عبارة البحث (مثال: طقس طرابلس)"
                    CustomCommandKind.AI_PROMPT -> "الأمر الكامل المطلوب من Gemini تنفيذه"
                }
                DarkSheets.showInputSheet(
                    this,
                    "ماذا يفعل عند سماع «$cleanTrigger»؟",
                    targetHint,
                    "إضافة",
                ) { target ->
                    val cleanTarget = target.trim()
                    if (cleanTarget.isNotEmpty()) {
                        commands += CustomVoiceCommand(
                            triggerPhrase = cleanTrigger,
                            kind = kind,
                            target = cleanTarget,
                        )
                        renderCommands()
                    }
                }
            }
        }
    }

    private fun renderCommands() {
        commandsContainer.removeAllViews()
        if (commands.isEmpty()) {
            commandsContainer.addView(
                UiKit.caption(this, "لا توجد اختصارات صوتية بعد. اضغط «+ إضافة» لإنشاء أوامرك السريعة.").apply {
                    gravity = Gravity.CENTER
                    setPadding(0, UiKit.dp(this@CustomControlActivity, 8), 0, UiKit.dp(this@CustomControlActivity, 4))
                },
            )
            return
        }
        commands.forEach { cmd ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = UiKit.roundedBg(this@CustomControlActivity, UiKit.SURFACE_ALT, 12, UiKit.BORDER)
                setPadding(UiKit.dp(this@CustomControlActivity, 12), UiKit.dp(this@CustomControlActivity, 10), UiKit.dp(this@CustomControlActivity, 12), UiKit.dp(this@CustomControlActivity, 10))
            }
            val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            col.addView(
                TextView(this).apply {
                    text = "«${cmd.triggerPhrase}»"
                    setTextColor(UiKit.TEXT)
                    textSize = 14f
                    typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                },
            )
            col.addView(UiKit.caption(this, "${cmd.kind.labelAr}: ${cmd.target}").apply { textSize = 12.5f })
            row.addView(col, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))

            val del = TextView(this).apply {
                text = "حذف"
                setTextColor(UiKit.DANGER)
                textSize = 13f
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                setPadding(UiKit.dp(this@CustomControlActivity, 10), UiKit.dp(this@CustomControlActivity, 6), UiKit.dp(this@CustomControlActivity, 4), UiKit.dp(this@CustomControlActivity, 6))
                setOnClickListener {
                    commands.removeAll { it.id == cmd.id }
                    renderCommands()
                }
            }
            row.addView(del)
            commandsContainer.addView(
                row,
                LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                    bottomMargin = UiKit.dp(this@CustomControlActivity, 8)
                },
            )
        }
    }

    private fun saveAndClose() {
        val next = CustomControlProfile(
            ownerName = ownerNameField.text?.toString().orEmpty().trim(),
            assistantName = assistantNameField.text?.toString().orEmpty().trim()
                .ifEmpty { CustomControlProfile.DEFAULT_ASSISTANT_NAME },
            dialect = selectedDialect,
            customRules = rulesField.text?.toString().orEmpty().trim(),
            commands = commands.toList(),
        )
        store.save(next)
        Toast.makeText(this, "تم حفظ أوامرك وقواعدك بنجاح", Toast.LENGTH_SHORT).show()
        finish()
    }
}
