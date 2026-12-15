
package com.sharafzai.keyboard

import android.annotation.SuppressLint
import android.content.Intent
import android.content.ClipData
import android.content.BroadcastReceiver
import android.content.IntentFilter
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.inputmethodservice.InputMethodService
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.EditText
import android.app.AlertDialog
import android.widget.Toast
import android.widget.PopupWindow
import android.widget.ScrollView
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import java.util.Locale
import android.provider.Settings
import android.net.Uri
import android.util.Log
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject

class KeyboardService : InputMethodService() {

    private var language = 0
    private var shifted = false
    private var caps = false
    private var lastShiftTapAt = 0L
    private var themeIndex = 0
    private var keySizeLevel = 1
    private var lastInputType: Int? = null
    private var suggestionContainer: LinearLayout? = null
    private val predictionWordCache = mutableMapOf<Int, List<String>>()
    private var emojiPanelVisible = false
    private var quickActionsVisible = false
    private var symbolsPanelVisible = false
    private var settingsPanelVisible = false
    private var phrasePanelVisible = false
    private var phraseDialog: AlertDialog? = null
    private var phraseCategory = 0
    private var phraseIndex = 0
    private var savedTextsPanelVisible = false
    private var emojiCategory = 0
    private var emojiPage = 0
    private var symbolsCategory = 0
    private var fontStyleIndex = 0
    private var numberRowEnabled = true
    private var nativeDigitsEnabled = true
    private var autoTextEnabled = true
    private var hapticEnabled = true
    private var soundEnabled = false
    private var keyPreviewEnabled = true
    private var keySpeechEnabled = false
    private var keySpeechTts: TextToSpeech? = null
    private var keySpeechReady = false
    private var keySpeechInitialized = false
    private var keySpeechLanguage = -1
    private val pendingKeySpeech = mutableListOf<String>()
    private var lastUnsupportedSpeechLanguage = -1
    private var pendingVoiceText = ""
    private var restoreKeyboardPending = false
    private var clipboardHistoryRegistered = false
    private val clipboardHistoryListener =
        ClipboardManager.OnPrimaryClipChangedListener { captureClipboardHistory() }
    private val dhikrSettingsReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            stopDhikrOverlay()
            if (isInputViewShown) refreshKeyboard()
        }
    }
    private val settingsRestoredReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val prefs = getSharedPreferences("SharafzaiSettings", MODE_PRIVATE)
            language = prefs.getInt("language", 0).coerceIn(0, 3)
            themeIndex = prefs.getInt("themeIndex", 0).coerceIn(0, themes.size - 1)
            keySizeLevel = prefs.getInt("keySizeLevel", 2).coerceIn(0, 4)
            fontStyleIndex = prefs.getInt("fontStyleIndex", 0).coerceIn(0, 2)
            numberRowEnabled = prefs.getBoolean("numberRowEnabled", false)
            nativeDigitsEnabled = prefs.getBoolean("nativeDigitsEnabled", true)
            autoTextEnabled = prefs.getBoolean("autoTextEnabled", true)
            hapticEnabled = prefs.getBoolean("hapticEnabled", true)
            soundEnabled = prefs.getBoolean("soundEnabled", false)
            keyPreviewEnabled = prefs.getBoolean("keyPreviewEnabled", true)
            keySpeechEnabled = prefs.getBoolean("keySpeechEnabled", false)
            if (keySpeechEnabled) ensureKeySpeechEngine() else {
                keySpeechTts?.stop()
                pendingKeySpeech.clear()
            }
            syncClipboardHistoryListener()
            stopDhikrOverlay()
            if (isInputViewShown) refreshKeyboard()
        }
    }
    private val restoreKeyboardReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            Log.e("SUNDUS_IME_LIFECYCLE", "Standalone editor closed; restoring keyboard")
            restoreKeyboardPending = true
            quickActionsVisible = false
            emojiPanelVisible = false
            savedTextsPanelVisible = false
            symbolsPanelVisible = false
            settingsPanelVisible = false
            phrasePanelVisible = false
            val mainHandler = Handler(Looper.getMainLooper())
            mainHandler.postDelayed({
                // The editor Activity may have been the focused window while the
                // IME was attached to its EditText. On return, explicitly re-show
                // the IME window as well as requesting it from InputMethodManager.
                requestShowSelf(android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
                showWindow(true)
                window?.window?.decorView?.visibility = View.VISIBLE
                window?.window?.decorView?.requestLayout()
                updateSuggestions()
                Log.e("SUNDUS_IME_LIFECYCLE", "Keyboard restore attempt 1; shown=$isInputViewShown windowShowing=${window?.isShowing} decorVisible=${window?.window?.decorView?.visibility} decorAttached=${window?.window?.decorView?.isAttachedToWindow}")
            }, 500L)
            mainHandler.postDelayed({
                requestShowSelf(android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
                showWindow(true)
                window?.window?.decorView?.visibility = View.VISIBLE
                window?.window?.decorView?.requestLayout()
                updateSuggestions()
                Log.e("SUNDUS_IME_LIFECYCLE", "Keyboard restore attempt 2; shown=$isInputViewShown windowShowing=${window?.isShowing} decorVisible=${window?.window?.decorView?.visibility} decorAttached=${window?.window?.decorView?.isAttachedToWindow}")
            }, 1200L)
        }
    }

    private val voiceReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val recognizedText = intent
                ?.getStringExtra(VoiceInputActivity.EXTRA_RECOGNIZED_TEXT)
                .orEmpty()
            if (recognizedText.isBlank() || isRestrictedEditorField()) return

            // The recognizer activity returns while the IME connection is usually still active.
            // Commit immediately when possible; retain the text only as a lifecycle fallback.
            val connection = currentInputConnection
            val committed = connection != null &&
                runCatching { connection.commitText(recognizedText, 1) }.getOrDefault(false)
            if (committed) {
                pendingVoiceText = ""
                updateSuggestions()
            } else {
                pendingVoiceText = recognizedText
            }
        }
    }
    private data class GlideKey(val view: View, val value: String)
    private val glideKeys = mutableListOf<GlideKey>()

    private data class KeyboardTheme(
        val background: Int,
        val keyColors: List<Int>,
        val special: Int,
        val suggestion: Int,
        val accent: Int,
        val border: Int
    )

    // Forty-eight lightweight, fully offline color themes with high-contrast text.
    private val themes = (listOf(
        // SUNDUS signature theme: deep navy, turquoise glow, pearl keys and gold-ready accents.
        KeyboardTheme(Color.rgb(3, 19, 46),
            listOf(Color.rgb(242, 246, 255), Color.rgb(225, 236, 252), Color.rgb(250, 249, 255)),
            Color.rgb(7, 45, 103), Color.rgb(4, 31, 70),
            Color.rgb(34, 218, 235), Color.rgb(38, 190, 229)),
        KeyboardTheme(Color.rgb(20, 25, 35),
            listOf(Color.rgb(48, 57, 72), Color.rgb(41, 50, 65), Color.rgb(34, 42, 56)),
            Color.rgb(57, 68, 86), Color.rgb(29, 36, 49),
            Color.rgb(90, 165, 240), Color.rgb(73, 86, 108)),
        KeyboardTheme(Color.rgb(224, 240, 248),
            listOf(Color.rgb(255, 255, 255), Color.rgb(246, 251, 255), Color.rgb(229, 242, 250)),
            Color.rgb(194, 221, 239), Color.rgb(244, 250, 254),
            Color.rgb(20, 116, 157), Color.rgb(181, 211, 228)),
        KeyboardTheme(Color.rgb(231, 245, 238),
            listOf(Color.rgb(255, 255, 255), Color.rgb(247, 253, 249), Color.rgb(231, 243, 236)),
            Color.rgb(208, 232, 218), Color.rgb(248, 253, 249),
            Color.rgb(39, 128, 95), Color.rgb(188, 218, 199)),
        KeyboardTheme(Color.rgb(242, 238, 250),
            listOf(Color.rgb(255, 255, 255), Color.rgb(250, 247, 255), Color.rgb(238, 232, 247)),
            Color.rgb(225, 217, 241), Color.rgb(251, 249, 255),
            Color.rgb(115, 84, 160), Color.rgb(211, 199, 230)),
        KeyboardTheme(Color.rgb(250, 239, 242),
            listOf(Color.rgb(255, 255, 255), Color.rgb(255, 249, 251), Color.rgb(246, 230, 236)),
            Color.rgb(241, 220, 228), Color.rgb(255, 249, 251),
            Color.rgb(173, 75, 105), Color.rgb(230, 199, 211))
    ) + List(42) { index ->
        val hue = (index * 29f + 18f) % 360f
        val colors = FloatArray(3)
        android.graphics.Color.colorToHSV(Color.HSVToColor(floatArrayOf(hue, 0.22f, 0.96f)), colors)
        val base = Color.HSVToColor(floatArrayOf(hue, 0.22f, 0.96f))
        val key = Color.HSVToColor(floatArrayOf(hue, 0.12f, 1.0f))
        val special = Color.HSVToColor(floatArrayOf(hue, 0.25f, 0.88f))
        val suggestion = Color.HSVToColor(floatArrayOf(hue, 0.10f, 0.99f))
        val accent = Color.HSVToColor(floatArrayOf(hue, 0.72f, 0.58f))
        val border = Color.HSVToColor(floatArrayOf(hue, 0.18f, 0.82f))
        KeyboardTheme(base, listOf(key, Color.WHITE, special), special, suggestion, accent, border)
    })

    private val theme: KeyboardTheme
        get() = themes[themeIndex]

    @SuppressLint("UnspecifiedRegisterReceiverFlag")
    override fun onCreate() {
        Log.e("SUNDUS_IME_LIFECYCLE", "KeyboardService onCreate started")
        super.onCreate()

        val prefs = getSharedPreferences(
            "SharafzaiSettings",
            MODE_PRIVATE
        )

        // Remove obsolete legacy keys. New clipboard history is opt-in and stored locally.
        prefs.edit().apply {
            (0 until 8).forEach { remove("clipboardHistory_$it") }
        }.apply()

        language = prefs.getInt("language", 0).coerceIn(0, 3)
        themeIndex = prefs.getInt("themeIndex", 0)
            .coerceIn(0, themes.size - 1)
        keySizeLevel = prefs.getInt("keySizeLevel", 2).coerceIn(0, 4)
        fontStyleIndex = prefs.getInt("fontStyleIndex", 0).coerceIn(0, 2)
        if (!prefs.getBoolean("compactLayoutApplied", false)) {
            prefs.edit()
                .putBoolean("numberRowEnabled", false)
                .putBoolean("compactLayoutApplied", true)
                .apply()
        }
        numberRowEnabled = prefs.getBoolean("numberRowEnabled", false)
        nativeDigitsEnabled = prefs.getBoolean("nativeDigitsEnabled", true)
        autoTextEnabled = prefs.getBoolean("autoTextEnabled", true)
        hapticEnabled = prefs.getBoolean("hapticEnabled", true)
        soundEnabled = prefs.getBoolean("soundEnabled", false)
        keyPreviewEnabled = prefs.getBoolean("keyPreviewEnabled", true)
        keySpeechEnabled = prefs.getBoolean("keySpeechEnabled", false)
        if (keySpeechEnabled) ensureKeySpeechEngine()
        syncClipboardHistoryListener()
        val voiceFilter = IntentFilter(VoiceInputActivity.ACTION_VOICE_TEXT)
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(voiceReceiver, voiceFilter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(voiceReceiver, voiceFilter)
        }
        val restoreFilter = IntentFilter("com.sharafzai.keyboard.ACTION_RESTORE_IME")
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(restoreKeyboardReceiver, restoreFilter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(restoreKeyboardReceiver, restoreFilter)
        }
        val dhikrFilter = IntentFilter("com.sharafzai.keyboard.ACTION_DHIKR_SETTINGS_CHANGED")
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(dhikrSettingsReceiver, dhikrFilter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(dhikrSettingsReceiver, dhikrFilter)
        }
        val restoredSettingsFilter = IntentFilter("com.sharafzai.keyboard.ACTION_SETTINGS_RESTORED")
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(settingsRestoredReceiver, restoredSettingsFilter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(settingsRestoredReceiver, restoredSettingsFilter)
        }
        // Upgrade the earlier short rotation interval to the requested ten-second default.
        if (prefs.getInt("dhikrIntervalMs", 10000) == 4300) {
            prefs.edit().putInt("dhikrIntervalMs", 10000).apply()
        }
        startDhikrOverlayIfAllowed()
        Log.e("SUNDUS_IME_LIFECYCLE", "KeyboardService onCreate completed")
    }

    override fun onDestroy() {
        Log.e("SUNDUS_IME_LIFECYCLE", "KeyboardService onDestroy")
        handler.removeCallbacksAndMessages(null)
        dateTimeHandler.removeCallbacksAndMessages(null)
        stopDhikrOverlay()
        runCatching { unregisterReceiver(voiceReceiver) }
        runCatching { unregisterReceiver(dhikrSettingsReceiver) }
        runCatching { unregisterReceiver(settingsRestoredReceiver) }
        runCatching { unregisterReceiver(restoreKeyboardReceiver) }
        unregisterClipboardHistoryListener()
        keySpeechTts?.stop()
        keySpeechTts?.shutdown()
        keySpeechTts = null
        keySpeechReady = false
        keySpeechInitialized = false
        pendingKeySpeech.clear()
        super.onDestroy()
    }

    private data class KeySpec(
        val normal: String,
        val shifted: String = "",
        val longPress: String = "",
        val display: String = ""
    )

    private fun k(
        a: String,
        b: String = "",
        c: String = "",
        display: String = ""
    ) = KeySpec(a, b, c, display)

    // Small bundled starter vocabulary. Personal words are stored locally per language.
    private val offlineWords = mapOf(
        0 to listOf(
            "الله","محمد","اسلام","قرآن","کتاب","ښوونځی","پوهنتون","پښتو","ژبه","علم","استاد","ملګری",
            "ورور","خور","کور","کار","ژوند","ښه","مننه","سلام","ورځ","شپه","زه","ته","تاسو","هغه",
            "هغوی","موږ","زما","زموږ","ستاسو","څنګه","ولې","کله","چېرته","څه","څوک","ډېر","ډېره",
            "کوم","کومه","دا","دغه","هلته","دلته","نن","سبا","پرون","سهار","ماښام","اونۍ","میاشت",
            "کال","وخت","موبایل","کورنۍ","ماشوم","ښوونکی","زده","مدرسه","پوهه","لیک","پیغام","خبر",
            "پیسې","بازار","روغ","بښنه","مینه","خوښ","خوشحاله","بریا","بریالی","ستړی","مهرباني"
        ),
        1 to listOf(
            "الله","محمد","الإسلام","القرآن","كتاب","مدرسة","جامعة","لغة","العربية","علم","أستاذ","طالب",
            "صديق","بيت","عمل","حياة","شكرا","مرحبا","السلام","أنا","أنت","أنتم","نحن","هو","هي","هم",
            "هذا","هذه","ذلك","كيف","ماذا","متى","أين","لماذا","نعم","لا","من","فضلك","عفوا","صباح",
            "مساء","يوم","أسبوع","شهر","سنة","وقت","رسالة","هاتف","عائلة","مسجد","قلم","جميل","جيد",
            "ممتاز","صحيح","ممكن","إن","شاء","ما","الحمد","لله","بارك","جزاك","خيرا","مع","السلام"
        ),
        2 to listOf(
            "the","this","that","there","their","they","these","those","hello","help","have","here","how",
            "good","great","go","get","keyboard","language","computer","school","student","thank","thanks",
            "you","your","yours","we","our","they","them","he","she","his","her","what","when","where",
            "why","who","which","yes","no","please","sorry","welcome","morning","evening","night","day",
            "week","month","year","time","today","tomorrow","yesterday","message","phone","friend",
            "family","book","write","read","work","home","love","happy","beautiful","wonderful","Allah",
            "Islam","Quran","peace","kind","kindness","correct","right","wrong","world","people","name"
        ),
        3 to listOf(
            "الله","محمد","اسلام","قرآن","کتاب","مکتب","پوهنتون","دري","زبان","علم","استاد","شاگرد","دوست",
            "برادر","خواهر","خانه","کار","زندگی","خوب","تشکر","سلام","روز","شب","من","تو","شما","او","ما",
            "آنها","این","آن","چی","چه","کجا","چرا","چگونه","بلی","نخیر","لطفا","معذرت","خدا","صبح","شام",
            "هفته","ماه","سال","وقت","پیام","موبایل","خانواده","دانشگاه","مسجد","قلم","زیبا","موفق",
            "امروز","فردا","دیروز","دوست","مهربانی","محبت","سلامت","درست","اشتباه","آسان","سخت","بسیار",
            "خوش","خوشحال","انشاءالله","الحمدلله"
        ),
    )

    // Expanded offline vocabulary for the four supported languages.
    // All entries are bundled locally; no network access or typing-history collection is used.
    private val extendedOfflineWords = mapOf(
        0 to listOf(
            "افغانستان","کابل","جلال","ننګرهار","لغمان","کونړ","کندهار","هرات","بلخ","پکتیا",
            "پکتیکا","خوست","فراه","بادغیس","بامیان","دایکندی","غزني","وردګ","لوګر","پنجشېر",
            "اسلامي","فقه","حدیث","تفسیر","عقیده","شریعت","حلال","حرام","عبادت","لمونځ",
            "روژه","زکات","حج","عمره","مسجد","مدرسه","علما","عالمان","طالب","زده‌کوونکی",
            "ښوونه","روزنه","تعلیم","تحصیل","څېړنه","مقاله","رساله","کتابتون","لیکوال","ژباړه",
            "اقتصاد","بانک","معامله","تجارت","بازرګاني","پانګه","پانګونه","ګټه","تاوان","قرارداد",
            "اجاره","مرابحه","مشارکت","مضاربت","استصناع","سلم","وکالت","کفالت","ضمانت","ملکیت",
            "قانون","حقوق","عدالت","محکمه","قاضي","فتوا","مفتي","فقهي","حنفي","مذهب",
            "پوهه","فکر","کلتور","ټولنه","کورنۍ","ملګرتیا","درناوی","باور","رښتیا","مسؤولیت",
            "پرمختګ","بریالیتوب","هڅه","زحمت","خدمت","مرسته","همکاري","اتحاد","سوله","امنیت",
            "روغتیا","درملنه","ډاکټر","روغتون","ښوونځی","پوهنتون","ټکنالوژي","کمپیوټر","انټرنېټ","معلومات"
        ),
        1 to listOf(
            "أفغانستان","كابل","جلال آباد","قندهار","هرات","مزار","ننګرهار","إسلام","فقه","حديث",
            "تفسير","عقيدة","شريعة","حلال","حرام","عبادة","صلاة","صوم","زكاة","حج",
            "عمرة","مسجد","مدرسة","جامعة","علماء","طالب","تعليم","تعلم","بحث","دراسة",
            "رسالة","مقالة","مكتبة","كاتب","ترجمة","اقتصاد","مصرف","بنك","معاملة","تجارة",
            "استثمار","رأس","مال","ربح","خسارة","عقد","إجارة","مرابحة","مشاركة","مضاربة",
            "استصناع","سلم","وكالة","كفالة","ضمان","ملكية","قانون","حقوق","عدالة","محكمة",
            "قاضي","فتوى","مفتي","حنفي","مذهب","لغة","كلمة","جملة","كتابة","قراءة",
            "مدير","موظف","عمل","وظيفة","خبرة","مهارة","مشروع","إدارة","تنمية","تطوير",
            "صحة","طبيب","مستشفى","عائلة","أسرة","أب","أم","أخ","أخت","صباح",
            "مساء","اليوم","غدا","أمس","الآن","دائما","أحيانا","مساعدة","تعاون","احترام",
            "مسؤولية","نجاح","توفيق","سلام","أمن","وطن","شعب","مجتمع","ثقافة","تقنية"
        ),
        2 to listOf(
            "about","above","across","action","activity","actually","address","advice","afghanistan","after",
            "again","against","agreement","already","always","answer","application","area","around","article",
            "available","beautiful","because","before","between","business","calendar","change","children","clear",
            "college","community","complete","computer","continue","correct","country","create","culture","customer",
            "database","decision","different","dictionary","development","education","email","employee","english",
            "enough","environment","especially","example","excellent","experience","family","finance","financial",
            "follow","friendship","future","general","government","graduate","greatest","guidance","history","however",
            "important","improve","information","international","Islamic","keyboard","knowledge","language","learning",
            "library","management","meaning","message","mobile","modern","money","morning","necessary","network",
            "office","opportunity","organization","original","people","personal","phone","please","practice","prepare",
            "problem","professional","project","quality","question","research","respect","responsibility","right",
            "school","science","security","sentence","service","simple","solution","special","student","success",
            "support","system","technology","thanks","together","training","translation","university","useful","voice",
            "welcome","wonderful","working","writing","yesterday","tomorrow"
        ),
        3 to listOf(
            "افغانستان","کابل","جلال‌آباد","قندهار","هرات","مزارشریف","ننگرهار","اسلام","فقه","حدیث",
            "تفسیر","عقیده","شریعت","حلال","حرام","عبادت","نماز","روزه","زکات","حج",
            "عمره","مسجد","مدرسه","دانشگاه","عالمان","طالب","آموزش","تعلیم","یادگیری","پژوهش",
            "تحقیق","رساله","مقاله","کتابخانه","نویسنده","ترجمه","اقتصاد","بانک","معامله","تجارت",
            "سرمایه","سرمایه‌گذاری","سود","زیان","قرارداد","اجاره","مرابحه","مشارکت","مضاربت","استصناع",
            "سلم","وکالت","کفالت","ضمانت","مالکیت","قانون","حقوق","عدالت","محکمه","قاضی",
            "فتوا","مفتی","حنفی","مذهب","زبان","واژه","جمله","نوشتن","خواندن","مدیر",
            "کارمند","کار","وظیفه","تجربه","مهارت","پروژه","مدیریت","توسعه","پیشرفت","سلامتی",
            "پزشک","بیمارستان","خانواده","پدر","مادر","برادر","خواهر","صبح","شام","امروز",
            "فردا","دیروز","اکنون","همیشه","گاهی","کمک","همکاری","احترام","مسؤولیت","موفقیت",
            "آرامش","صلح","امنیت","وطن","مردم","جامعه","فرهنگ","فناوری","کمپیوتر","معلومات"
        )
    )

    private fun offlineWordsFor(languageId: Int): List<String> =
        (offlineWords[languageId].orEmpty() + extendedOfflineWords[languageId].orEmpty())
            .distinct()

    // Microsoft Windows Pashto (Afghanistan), KLID 00000463.
    // Rows follow the physical QWERTY positions; shifted characters match Windows.
    private val pashtoRows = listOf(
        listOf(
            k("ض", "ْ"), k("ص", "ٌ"), k("ث", "ٍ"),
            k("ق", "ً"), k("ف", "ُ"), k("غ", "ِ"),
            k("ع", "َ"), k("ه", "ّ"), k("خ", "ځ"),
            k("ح", "څ"), k("ج", "]"), k("چ", "["),
            k("\\", "*")
        ),
        listOf(
            k("ش", "ښ"), k("س", "ۍ"), k("ی", "ي"),
            k("ب", "پ"), k("ل"), k("ا", "آ"),
            k("ت", "ټ"), k("ن", "ڼ"), k("م", "ة"),
            k("ک", "أ"), k("ګ", "إ")
        ),
        listOf(
            k("ظ", "ئ"), k("ط", "ې"), k("ز", "ژ"),
            k("ر", "ء"), k("ذ", "‌"), k("د", "ډ"),
            k("ړ", "", "ؤ"), k("و", "ږ"), k("/", "؟")
        )
    )

    // Arabic 101-style QWERTY layout; diacritics remain available on Shift and in the tashkeel panel.
    private val arabicRows = listOf(
        listOf(
            k("ض", "ْ"), k("ص", "ٌ"), k("ث", "ٍ"),
            k("ق", "ً"), k("ف", "ُ"), k("غ", "ِ"),
            k("ع", "َ"), k("ه", "ّ"), k("خ", "أ"),
            k("ح", "آ"), k("ج", "ئ"), k("د", "ء"),
            k("ذ", "ؤ")
        ),
        listOf(
            k("ش", "ْ"), k("س", "ٌ"), k("ي", "ٍ"),
            k("ب", "ً"), k("ل", "ُ"), k("ا", "ِ"),
            k("ت", "َ"), k("ن", "ّ"), k("م", "أ"),
            k("ك", "آ"), k("ط", "ئ")
        ),
        listOf(
            k("ئ", "ً"), k("ء", "ٍ"), k("ؤ", "ُ"),
            k("ر", "ِ"), k("لا", "َ"), k("ى", "ّ"),
            k("ة", "ْ"), k("و", "ٌ"), k("ز", "َ"),
            k("ظ", "ّ")
        )
    )

    // Dari/Persian QWERTY layout with Afghanistan-specific letters.
    private val dariRows = listOf(
        listOf(
            k("ض", "ْ"), k("ص", "ٌ"), k("ث", "ٍ"),
            k("ق", "ً"), k("ف", "ُ"), k("غ", "ِ"),
            k("ع", "َ"), k("ه", "ّ"), k("خ", "أ"),
            k("ح", "آ"), k("ج", "ئ"), k("چ", "ء")
        ),
        listOf(
            k("ش", "ښ"), k("س", "ث"), k("ی", "ي"),
            k("ب", "پ"), k("ل"), k("ا", "آ"),
            k("ت", "ټ"), k("ن", "ڼ"), k("م", "ة"),
            k("ک", "ك"), k("گ", "ګ")
        ),
        listOf(
            k("ظ"), k("ط"), k("ز"), k("ر"),
            k("ذ"), k("د"), k("پ"), k("و"), k("ژ")
        )
    )


    private val englishRows = listOf(
        listOf(
            k("q", "Q", "1"), k("w", "W", "2"),
            k("e", "E", "3"), k("r", "R", "4"),
            k("t", "T", "5"), k("y", "Y", "6"),
            k("u", "U", "7"), k("i", "I", "8"),
            k("o", "O", "9"), k("p", "P", "0"),
            k("[", "{"), k("]", "}")
        ),
        listOf(
            k("a", "A"), k("s", "S"), k("d", "D"),
            k("f", "F"), k("g", "G"), k("h", "H"),
            k("j", "J"), k("k", "K"), k("l", "L"),
            k(";", ":"), k("'", "\"")
        ),
        listOf(
            k("z", "Z"), k("x", "X"), k("c", "C"),
            k("v", "V"), k("b", "B"), k("n", "N"),
            k("m", "M"), k(",", "<"), k(".", ">"),
            k("/", "?")
        )
    )

    // Windows Pashto (Afghanistan) number row: base, Shift, and AltGr layers.
    private val pashtoNumbers = listOf(
        k("\u200C", "ٔ", "€", "ـ"),
        k("۱", "!", "ٱ"), k("۲", "٬", "ى"),
        k("۳", "٫", "\u200E"), k("۴", "؋", "\u200F"),
        k("۵", "٪", "ٓ"), k("۶", "×", "ٙ"),
        k("۷", "»", "ٰ"), k("۸", "«", "'"),
        k("۹", ")", "\""), k("۰", "(", "}"),
        k("-", "ـ", "{"), k("=", "+", "|")
    )

    private val arabicNumbers = listOf(
        k("١", "!", "1"), k("٢", "@", "2"),
        k("٣", "#", "3"), k("٤", "$", "4"),
        k("٥", "%", "5"), k("٦", "^", "6"),
        k("٧", "&", "7"), k("٨", "*", "8"),
        k("٩", "(", "9"), k("٠", ")", "0"),
        k("-", "_"), k("=", "+")
    )

    private val dariNumbers = listOf(
        k("۱", "!"), k("۲", "@"), k("۳", "#"),
        k("۴", "$"), k("۵", "%"), k("۶", "^"),
        k("۷", "&"), k("۸", "*"), k("۹", "("),
        k("۰", ")"), k("-", "_"), k("=", "+")
    )

    private val englishNumbers = listOf(
        k("1", "!"), k("2", "@"), k("3", "#"),
        k("4", "$"), k("5", "%"), k("6", "^"),
        k("7", "&"), k("8", "*"), k("9", "("),
        k("0", ")"), k("-", "_"), k("=", "+")
    )

    override fun onCreateInputView(): View {
        Log.e("SUNDUS_IME_LIFECYCLE", "onCreateInputView started")
        val view = buildKeyboard()
        Log.e("SUNDUS_IME_LIFECYCLE", "onCreateInputView completed")
        return view
    }

    override fun onWindowShown() {
        super.onWindowShown()
        Log.e("SUNDUS_IME_LIFECYCLE", "onWindowShown; shown=$isInputViewShown windowShowing=${window?.isShowing} decorVisible=${window?.window?.decorView?.visibility}")
        if (restoreKeyboardPending) {
            quickActionsVisible = false
            emojiPanelVisible = false
            savedTextsPanelVisible = false
            symbolsPanelVisible = false
            settingsPanelVisible = false
            phrasePanelVisible = false
            refreshKeyboard()
            restoreKeyboardPending = false
        }
    }

    // Keep the IME docked above the app content, including landscape mode.
    override fun onEvaluateFullscreenMode(): Boolean = false

    override fun onWindowHidden() {
        Log.e("SUNDUS_IME_LIFECYCLE", "onWindowHidden; shown=$isInputViewShown windowShowing=${window?.isShowing}")
        super.onWindowHidden()
    }

    override fun onStartInputView(
        info: EditorInfo,
        restarting: Boolean
    ) {
        Log.e("SUNDUS_IME_LIFECYCLE", "onStartInputView restarting=$restarting inputType=${info.inputType}")
        super.onStartInputView(info, restarting)
        if (restoreKeyboardPending) {
            quickActionsVisible = false
            emojiPanelVisible = false
            savedTextsPanelVisible = false
            symbolsPanelVisible = false
            settingsPanelVisible = false
            phrasePanelVisible = false
            refreshKeyboard()
            restoreKeyboardPending = false
        }
        startDhikrOverlayIfAllowed()
        // Rebuild only when Android changes the editor type (for example, from
        // ordinary text to a bank PIN field). This keeps the normal keyboard UI intact.
        if (lastInputType != info.inputType) {
            lastInputType = info.inputType
            refreshKeyboard()
        }
        if (pendingVoiceText.isNotBlank()) {
            if (isRestrictedEditorField()) {
                pendingVoiceText = ""
            } else {
                val connection = currentInputConnection
                if (connection != null &&
                    runCatching { connection.commitText(pendingVoiceText, 1) }.getOrDefault(false)
                ) {
                    pendingVoiceText = ""
                }
            }
        }
        updateSuggestions()
    }

    override fun onUpdateSelection(
        oldSelStart: Int,
        oldSelEnd: Int,
        newSelStart: Int,
        newSelEnd: Int,
        candidatesStart: Int,
        candidatesEnd: Int
    ) {
        super.onUpdateSelection(
            oldSelStart,
            oldSelEnd,
            newSelStart,
            newSelEnd,
            candidatesStart,
            candidatesEnd
        )
        updateSuggestions()
    }

    private val adhkar = listOf(
        "سُبْحَانَ اللَّهِ", "الْحَمْدُ لِلَّهِ", "اللَّهُ أَكْبَرُ", "لَا إِلَٰهَ إِلَّا اللَّهُ",
        "أَسْتَغْفِرُ اللَّهَ وَأَتُوبُ إِلَيْهِ", "اللَّهُمَّ صَلِّ وَسَلِّمْ عَلَى نَبِيِّنَا مُحَمَّدٍ",
        "سُبْحَانَ اللَّهِ وَبِحَمْدِهِ", "سُبْحَانَ اللَّهِ الْعَظِيمِ",
        "لَا حَوْلَ وَلَا قُوَّةَ إِلَّا بِاللَّهِ", "حَسْبِيَ اللَّهُ وَنِعْمَ الْوَكِيلُ",
        "لَا إِلَٰهَ إِلَّا أَنْتَ سُبْحَانَكَ إِنِّي كُنْتُ مِنَ الظَّالِمِينَ",
        "رَبِّ اغْفِرْ لِي وَتُبْ عَلَيَّ إِنَّكَ أَنْتَ التَّوَّابُ الرَّحِيمُ",
        "اللَّهُمَّ أَعِنِّي عَلَى ذِكْرِكَ وَشُكْرِكَ وَحُسْنِ عِبَادَتِكَ",
        "اللَّهُمَّ إِنَّكَ عَفُوٌّ تُحِبُّ الْعَفْوَ فَاعْفُ عَنِّي",
        "رَضِيتُ بِاللَّهِ رَبًّا وَبِالْإِسْلَامِ دِينًا وَبِمُحَمَّدٍ نَبِيًّا",
        "اللَّهُمَّ اغْفِرْ لِي وَارْحَمْنِي وَاهْدِنِي وَعَافِنِي وَارْزُقْنِي",
        "يَا حَيُّ يَا قَيُّومُ بِرَحْمَتِكَ أَسْتَغِيثُ",
        "اللَّهُمَّ إِنِّي أَسْأَلُكَ الْعَفْوَ وَالْعَافِيَةَ",
        "اللَّهُمَّ قِنِي عَذَابَكَ يَوْمَ تَبْعَثُ عِبَادَكَ",
        "بِسْمِ اللَّهِ الَّذِي لَا يَضُرُّ مَعَ اسْمِهِ شَيْءٌ",
        "أَعُوذُ بِكَلِمَاتِ اللَّهِ التَّامَّاتِ مِنْ شَرِّ مَا خَلَقَ",
        "اللَّهُمَّ إِنِّي أَسْأَلُكَ الْجَنَّةَ وَأَعُوذُ بِكَ مِنَ النَّارِ",
        "اللَّهُمَّ صَلِّ عَلَى مُحَمَّدٍ وَعَلَى آلِ مُحَمَّدٍ",
        "سُبْحَانَ اللَّهِ وَالْحَمْدُ لِلَّهِ وَلَا إِلَٰهَ إِلَّا اللَّهُ وَاللَّهُ أَكْبَرُ",
        "اللَّهُمَّ اهْدِنِي وَسَدِّدْنِي", "رَبِّ زِدْنِي عِلْمًا",
        "اللَّهُمَّ بَارِكْ لَنَا فِيمَا رَزَقْتَنَا",
        "اللَّهُمَّ تَقَبَّلْ مِنَّا إِنَّكَ أَنْتَ السَّمِيعُ الْعَلِيمُ",
        "أَصْبَحْنَا وَأَصْبَحَ الْمُلْكُ لِلَّهِ", "أَمْسَيْنَا وَأَمْسَى الْمُلْكُ لِلَّهِ",
        "اللَّهُمَّ إِنِّي أَعُوذُ بِكَ مِنَ الْهَمِّ وَالْحَزَنِ",
        "اللَّهُمَّ اكْفِنِي بِحَلَالِكَ عَنْ حَرَامِكَ",
        "يَا مُقَلِّبَ الْقُلُوبِ ثَبِّتْ قَلْبِي عَلَى دِينِكَ",
        "اللَّهُمَّ إِنِّي أَسْأَلُكَ عِلْمًا نَافِعًا وَرِزْقًا طَيِّبًا",
        "الْحَمْدُ لِلَّهِ عَلَى كُلِّ حَالٍ",
        "اللَّهُمَّ أَجِرْنِي مِنَ النَّارِ",
        "أَسْتَغْفِرُ اللَّهَ الْعَظِيمَ الَّذِي لَا إِلَٰهَ إِلَّا هُوَ الْحَيُّ الْقَيُّومُ وَأَتُوبُ إِلَيْهِ"
    )
    private var floatingDhikrView: TextView? = null
    private var floatingDhikrIndex = 0
    private val floatingDhikrHandler = Handler(Looper.getMainLooper())
    private val floatingDhikrFonts = listOf(
        "serif", "sans-serif", "casual", "cursive", "serif-monospace", "sans-serif-condensed"
    )
    private val floatingDhikrTicker = object : Runnable {
        override fun run() {
            val view = floatingDhikrView
            if (view == null || !view.isAttachedToWindow) return
            if (!dhikrPreferences().getBoolean("dhikrEnabled", true)) {
                stopDhikrOverlay()
                return
            }
            view.textSize = dhikrFontSize()
            val next = (floatingDhikrIndex + 1) % adhkar.size
            val direction = if (next % 2 == 0) -1f else 1f
            view.animate().cancel()
            view.animate()
                .alpha(0f)
                .translationX(direction * dp(90))
                .rotationY(direction * 18f)
                .setDuration(420L)
                .withEndAction {
                    floatingDhikrIndex = next
                    view.text = adhkar[floatingDhikrIndex]
                    view.typeface = Typeface.create("serif", Typeface.BOLD)
                    view.setTextColor(Color.rgb(255, 246, 218))
                    view.setShadowLayer(dp(2).toFloat(), 0f, dp(1).toFloat(), Color.BLACK)
                    view.textSize = dhikrFontSize().coerceAtMost(24f)
                    view.translationX = -direction * dp(90).toFloat()
                    view.rotationY = -direction * 18f
                    view.scaleX = 0.96f
                    view.alpha = 0f
                    view.animate()
                        .alpha(1f)
                        .translationX(0f)
                        .rotationY(0f)
                        .scaleX(1f)
                        .setDuration(620L)
                        .start()
                }
                .start()
            floatingDhikrHandler.postDelayed(this, dhikrIntervalMs())
        }
    }

    private fun dhikrPreferences() = getSharedPreferences("SharafzaiSettings", MODE_PRIVATE)

    private fun dhikrIntervalMs(): Long = 5_000L

    private fun dhikrFontSize(): Float =
        dhikrPreferences().getInt("dhikrFontSize", 18).coerceIn(16, 32).toFloat()

    private fun dhikrYOffset(): Int {
        val extra = when (dhikrPreferences().getInt("dhikrPosition", 0).coerceIn(0, 2)) {
            1 -> dp(42)
            2 -> dp(82)
            else -> dp(5)
        }
        return statusBarHeight() + extra
    }

    private fun startDhikrOverlayIfAllowed() {
        // Adhkar are rendered inside the keyboard itself; never draw over other apps.
        runCatching { stopService(Intent(this, DhikrOverlayService::class.java)) }
    }

    private fun statusBarHeight(): Int {
        val id = resources.getIdentifier("status_bar_height", "dimen", "android")
        return if (id > 0) resources.getDimensionPixelSize(id) else dp(24)
    }

    private fun stopDhikrOverlay() {
        floatingDhikrHandler.removeCallbacksAndMessages(null)
        floatingDhikrView?.animate()?.cancel()
        floatingDhikrView = null
        runCatching { stopService(Intent(this, DhikrOverlayService::class.java)) }
    }

    private val dhikrColors = listOf(
        Color.rgb(255, 226, 125), Color.rgb(142, 232, 255),
        Color.rgb(177, 255, 190), Color.rgb(255, 174, 210),
        Color.rgb(211, 190, 255), Color.rgb(255, 195, 139)
    )
    private var dateTimeView: TextView? = null
    private val dateTimeHandler = Handler(Looper.getMainLooper())
    private val dateTimeTicker = object : Runnable {
        override fun run() {
            dateTimeView?.text = buildDateTimeParts()
            rootClockView?.invalidate()
            dateTimeHandler.postDelayed(this, 1_000L)
        }
    }
    private var rootClockView: ClassicClockView? = null

    private inner class ClassicClockView(context: Context) : View(context) {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        private val tz = java.util.TimeZone.getTimeZone("Asia/Kabul")
        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val side = minOf(width, height).toFloat()
            if (side <= 0f) return
            val cx = width / 2f
            val cy = height / 2f
            val radius = side * 0.46f
            p.style = Paint.Style.FILL
            p.color = Color.rgb(5, 31, 61)
            canvas.drawCircle(cx, cy, radius, p)
            p.style = Paint.Style.STROKE
            p.strokeWidth = dp(2).toFloat()
            p.color = Color.rgb(226, 181, 67)
            canvas.drawCircle(cx, cy, radius, p)
            for (i in 0 until 60) {
                val angle = Math.PI * i / 30.0 - Math.PI / 2.0
                val major = i % 5 == 0
                val outer = radius * 0.86f
                val inner = radius * if (major) 0.69f else 0.78f
                p.strokeWidth = dp(if (major) 2 else 1).toFloat()
                p.color = if (major) Color.rgb(255, 225, 151) else Color.rgb(190, 207, 220)
                canvas.drawLine(
                    cx + (inner * kotlin.math.cos(angle)).toFloat(),
                    cy + (inner * kotlin.math.sin(angle)).toFloat(),
                    cx + (outer * kotlin.math.cos(angle)).toFloat(),
                    cy + (outer * kotlin.math.sin(angle)).toFloat(), p
                )
            }
            val cal = java.util.Calendar.getInstance(tz)
            val minute = cal.get(java.util.Calendar.MINUTE)
            val hour = cal.get(java.util.Calendar.HOUR)
            val second = cal.get(java.util.Calendar.SECOND)
            fun hand(value: Float, length: Float, color: Int, stroke: Float) {
                val angle = Math.PI * value / 30.0 - Math.PI / 2.0
                p.color = color
                p.strokeWidth = stroke * resources.displayMetrics.density
                p.strokeCap = Paint.Cap.ROUND
                canvas.drawLine(cx, cy,
                    cx + (length * kotlin.math.cos(angle)).toFloat(),
                    cy + (length * kotlin.math.sin(angle)).toFloat(), p)
            }
            hand(hour * 5f + minute / 12f, radius * 0.48f, Color.rgb(255, 226, 158), 2.8f)
            hand(minute.toFloat(), radius * 0.69f, Color.WHITE, 1.8f)
            hand(second.toFloat(), radius * 0.76f, Color.rgb(67, 220, 207), 0.9f)
            p.style = Paint.Style.FILL
            p.color = Color.rgb(226, 181, 67)
            canvas.drawCircle(cx, cy, dp(2).toFloat(), p)
        }
    }

    @Suppress("DEPRECATION")
    private fun buildDateTimeParts(): String {
        val tz = java.util.TimeZone.getTimeZone("Asia/Kabul")
        val now = java.util.Date()
        val gregorian = java.text.SimpleDateFormat("dd/MM/yyyy", java.util.Locale.US).apply {
            timeZone = tz
        }.format(now)
        if (Build.VERSION.SDK_INT >= 24) {
            val millis = now.time
            val persian = android.icu.util.Calendar.getInstance(
                android.icu.util.ULocale("en_US@calendar=persian")
            ).apply {
                timeZone = android.icu.util.TimeZone.getTimeZone("Asia/Kabul")
                timeInMillis = millis
            }
            val hijri = android.icu.util.Calendar.getInstance(
                android.icu.util.ULocale("en_US@calendar=islamic-umalqura")
            ).apply {
                timeZone = android.icu.util.TimeZone.getTimeZone("Asia/Kabul")
                timeInMillis = millis
            }
            fun dateOf(calendar: android.icu.util.Calendar): String =
                "%02d/%02d/%04d".format(
                    java.util.Locale.US,
                    calendar.get(android.icu.util.Calendar.DATE),
                    calendar.get(android.icu.util.Calendar.MONTH) + 1,
                    calendar.get(android.icu.util.Calendar.YEAR)
                )
            return "قمري " + dateOf(hijri) + "  •  شمسي " + dateOf(persian) + "  •  میلادي " + gregorian
        }
        return "قمري —  •  شمسي —  •  میلادي " + gregorian
    }

    private fun buildKeyboard(): View {
        glideKeys.clear()
        // Keep a true 44dp bottom separation on every screen size. The keyboard's
        // compact sizing scale must not shrink this navigation safety gap.
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 0, 0, rawDp(44))
            setBackgroundColor(Color.rgb(18, 36, 58))
            clipToPadding = true
            setOnApplyWindowInsetsListener { view, insets ->
                val navigationInset = if (Build.VERSION.SDK_INT >= 30) {
                    insets.getInsetsIgnoringVisibility(
                        android.view.WindowInsets.Type.navigationBars()
                    ).bottom
                } else {
                    @Suppress("DEPRECATION")
                    insets.systemWindowInsetBottom
                }
                val safeBottom = maxOf(rawDp(44), navigationInset + rawDp(16))
                view.setPadding(0, 0, 0, safeBottom)
                Log.e("SUNDUS_IME_INSETS", "navigationInset=$navigationInset safeBottom=$safeBottom")
                insets
            }
            if (Build.VERSION.SDK_INT >= 23) {
                rootWindowInsets?.let { existingInsets ->
                    val navigationInset = if (Build.VERSION.SDK_INT >= 30) {
                        existingInsets.getInsetsIgnoringVisibility(
                            android.view.WindowInsets.Type.navigationBars()
                        ).bottom
                    } else {
                        @Suppress("DEPRECATION")
                        existingInsets.systemWindowInsetBottom
                    }
                    setPadding(0, 0, 0, maxOf(rawDp(44), navigationInset + rawDp(16)))
                }
            }
        }
        // Keyboard rows are placed on an inner surface. The outer root's bottom
        // padding therefore stays a visible gap instead of showing keyboard art.
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(3), dp(4), dp(3), 0)
            background = FloralPatternDrawable(theme.background)
            clipChildren = false
            clipToPadding = false
        }
        root.addView(
            content,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )

        val dhikrView = TextView(this).apply {
            text = adhkar[floatingDhikrIndex % adhkar.size]
            textSize = dhikrFontSize().coerceAtMost(20f)
            gravity = Gravity.CENTER
            maxLines = 2
            includeFontPadding = false
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(dp(7), dp(3), dp(7), dp(3))
            typeface = Typeface.create("serif", Typeface.BOLD)
            setTextColor(Color.rgb(255, 246, 218))
            setShadowLayer(dp(2).toFloat(), 0f, dp(1).toFloat(), Color.BLACK)
            background = GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(Color.rgb(3, 24, 55), Color.rgb(5, 67, 92), Color.rgb(3, 24, 55))
            ).apply {
                cornerRadius = dp(13).toFloat()
                setStroke(dp(1), Color.rgb(220, 178, 82))
            }
            elevation = dp(3).toFloat()
        }
        dhikrView.contentDescription = "اذکار"
        dhikrView.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        floatingDhikrView = if (dhikrPreferences().getBoolean("dhikrEnabled", true)) dhikrView else null
        if (dhikrPreferences().getBoolean("dhikrEnabled", true)) {
            floatingDhikrHandler.removeCallbacks(floatingDhikrTicker)
            floatingDhikrHandler.postDelayed(floatingDhikrTicker, dhikrIntervalMs())
        } else {
            floatingDhikrHandler.removeCallbacks(floatingDhikrTicker)
        }

        val brandRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), 0, dp(4), 0)
        }
        val brandLogo = TextView(this).apply {
            text = "سندس\nSUNDUS"
            textSize = 9.5f
            gravity = Gravity.CENTER
            maxLines = 2
            includeFontPadding = false
            setTextColor(Color.rgb(255, 222, 145))
            typeface = Typeface.create("serif", Typeface.BOLD)
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(Color.rgb(8, 76, 99), Color.rgb(3, 24, 55))
            ).apply {
                shape = GradientDrawable.OVAL
                setStroke(dp(2), Color.rgb(226, 181, 67))
            }
            contentDescription = "SUNDUS – سندس"
        }
        val brandLogoFrame = FrameLayout(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.rgb(5, 34, 72))
                setStroke(dp(2), Color.rgb(226, 181, 67))
            }
            clipToOutline = true
        }
        brandLogoFrame.addView(brandLogo, FrameLayout.LayoutParams(-1, -1))
        brandRow.addView(brandLogoFrame, LinearLayout.LayoutParams(dp(42), dp(42)).apply {
            setMargins(0, dp(1), dp(7), dp(1))
        })
        if (dhikrPreferences().getBoolean("dhikrEnabled", true)) {
            brandRow.addView(dhikrView, LinearLayout.LayoutParams(0, dp(42), 1f).apply {
                setMargins(dp(3), 0, dp(3), 0)
            })
        } else {
            brandRow.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        }
        val analogClock = ClassicClockView(this).apply {
            contentDescription = "کلاسیک ساعت"
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        }
        rootClockView = analogClock
        brandRow.addView(analogClock, LinearLayout.LayoutParams(dp(50), dp(50)).apply {
            setMargins(dp(3), dp(1), dp(1), dp(1))
        })
        content.addView(brandRow, rowParams(54))

        val datesView = TextView(this).apply {
            text = buildDateTimeParts()
            textSize = 10.5f
            gravity = Gravity.CENTER
            maxLines = 1
            isSingleLine = true
            ellipsize = android.text.TextUtils.TruncateAt.END
            setTextColor(if (themeIndex == 0 || themeIndex == 1) Color.WHITE else Color.rgb(38, 45, 55))
            typeface = Typeface.create("sans-serif-black", Typeface.BOLD)
            setShadowLayer(dp(1).toFloat(), 0f, 0f, Color.WHITE)
        }
        dateTimeView = datesView
        content.addView(datesView, rowParams(22))
        dateTimeHandler.removeCallbacks(dateTimeTicker)
        dateTimeHandler.postDelayed(dateTimeTicker, 1_000L)

        val languageStrip = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        listOf(0 to "پښتو", 3 to "دري", 1 to "عربي", 2 to "English").forEach { (id, label) ->
            val tab = Button(this).apply {
                text = label
                textSize = 13f
                isAllCaps = false
                minimumWidth = 0
                minimumHeight = 0
                setPadding(0, 0, 0, 0)
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(Color.WHITE)
                background = roundedBackground(
                    if (language == id) Color.rgb(0, 178, 174) else Color.rgb(5, 37, 70),
                    dp(12)
                )
                setOnClickListener {
                    language = id
                    shifted = false
                    caps = false
                    saveSettings()
                    refreshKeyboard()
                }
            }
            languageStrip.addView(tab, LinearLayout.LayoutParams(0, dp(28), 1f).apply {
                setMargins(dp(2), 0, dp(2), 0)
            })
        }


        suggestionContainer = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setBackgroundColor(theme.suggestion)
        }

        content.addView(languageStrip, rowParams(30))

        content.addView(suggestionContainer, rowParams(34))

        // Secondary tools stay out of the typing surface; use the main app for settings.

        if (!emojiPanelVisible && !savedTextsPanelVisible && !symbolsPanelVisible && !settingsPanelVisible && !phrasePanelVisible && !quickActionsVisible) {
            if (isNumericEditorField()) {
                // Numeric PIN/OTP fields get a dedicated, always-visible keypad.
                // Use ASCII digits for banking and verification codes regardless of
                // the selected language or the optional native-digit preference.
                addNumericEditorPad(content)
            } else {
                val nativeNumberRow = when (language) {
                    0 -> pashtoNumbers
                    1 -> arabicNumbers
                    2 -> englishNumbers
                    3 -> dariNumbers
                    else -> dariNumbers
                }
                val westernDigits = listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0")
                val numberRow = if (nativeDigitsEnabled || language == 2) nativeNumberRow else {
                    nativeNumberRow.mapIndexed { index, spec ->
                        if (index < 10) spec.copy(normal = westernDigits[index]) else spec
                    }
                }

                if (numberRowEnabled) addKeyRow(content, numberRow, 37)

                val rows = when (language) {
                    0 -> pashtoRows
                    1 -> arabicRows
                    2 -> englishRows
                    3 -> dariRows
                    else -> dariRows
                }

                rows.forEach { row ->
                    addKeyRow(content, row, 42)
                }
            }
        }



        if (symbolsPanelVisible) {
            addSymbolsPanel(content)
        }

        if (emojiPanelVisible) {
            addEmojiPanel(content)
        }

        if (savedTextsPanelVisible) {
            addSavedTextsPanel(content)
        }

        if (phrasePanelVisible) {
            addPhrasePanel(content)
        }

        if (settingsPanelVisible) {
            addSettingsPanel(content)
        }

        if (quickActionsVisible) {
            addQuickActionsPanel(content)
        }

        // Balanced bottom row: compact Space, usable punctuation and a dedicated Backspace.
        val bottom = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }

        val leftZone = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        addSpecial(leftZone, "⇧", 1.0f, 44) {
            val now = SystemClock.uptimeMillis()
            if (lastShiftTapAt != 0L && now - lastShiftTapAt <= 450L) {
                caps = !caps
                shifted = caps
                lastShiftTapAt = 0L
            } else {
                shifted = !shifted
                caps = false
                lastShiftTapAt = now
            }
            refreshKeyboard()
        }
        addSpecial(leftZone, if (symbolsPanelVisible) "ABC" else "123", 0.95f, 44) {
            symbolsPanelVisible = !symbolsPanelVisible
            if (symbolsPanelVisible) {
                quickActionsVisible = false
                emojiPanelVisible = false
                savedTextsPanelVisible = false
                settingsPanelVisible = false
                phrasePanelVisible = false
                symbolsCategory = 0
            }
            refreshKeyboard()
        }
        addSpecial(leftZone, "⋯", 0.90f, 44) {
            quickActionsVisible = !quickActionsVisible
            emojiPanelVisible = false
            symbolsPanelVisible = false
            savedTextsPanelVisible = false
            settingsPanelVisible = false
            phrasePanelVisible = false
            refreshKeyboard()
        }
        // Keep the elongation key beside the left-side controls, not beside Space.
        if (language != 2) {
            addSpecial(leftZone, "کش", 0.70f, 44) { elongateSelectedOrPreviousLetter() }
        }

        val centerZone = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        // A single, truly centered spacebar.
        addSpecial(centerZone, "SUNDUS", 1f, 44) {
            val inserted = runCatching { currentInputConnection?.commitText(" ", 1) ?: false }
                .getOrDefault(false)
            if (inserted) updateSuggestions()
        }

        val rightZone = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        addSpecial(rightZone, if (language == 2) "," else "،", 0.8f, 44) {
            currentInputConnection?.commitText(if (language == 2) "," else "،", 1)
            updateSuggestions()
        }
        addSpecial(rightZone, ".", 0.8f, 44) {
            currentInputConnection?.commitText(".", 1)
            updateSuggestions()
        }
        addSpecial(rightZone, "⌫", 1.65f, 44) { deletePreviousCharacter() }
        addSpecial(rightZone, "↵", 1.0f, 44) { performEnterAction() }

        // Equal side zones keep the center of the spacebar aligned with the screen center.
        bottom.addView(leftZone, LinearLayout.LayoutParams(0, dp(46), 1.9f))
        bottom.addView(centerZone, LinearLayout.LayoutParams(0, dp(46), 1.1f))
        bottom.addView(rightZone, LinearLayout.LayoutParams(0, dp(46), 1.9f))
        content.addView(bottom, rowParams(46))

        return root
    }

    // Attach every toolbar dialog to the actual IME window. Prefer the token stored
    // in the IME Window attributes; decorView.windowToken can be null during early
    // view creation on some Android builds, which previously left dialogs detached.
    private fun attachDialogToIme(dialog: AlertDialog): AlertDialog {
        val dialogWindow = dialog.window ?: return dialog
        val imeWindow = this@KeyboardService.window?.window
        val imeToken = imeWindow?.decorView?.windowToken
            ?: imeWindow?.attributes?.token
        val params = dialogWindow.attributes
        if (imeToken != null) {
            params.type = android.view.WindowManager.LayoutParams.TYPE_APPLICATION_ATTACHED_DIALOG
            params.token = imeToken
        } else {
            // Keep Android's default application-dialog type rather than forcing an
            // attached-dialog window with a null token (which cannot be displayed).
            Log.e("SundusIME", "IME window token is unavailable while preparing a tool dialog")
        }
        dialogWindow.attributes = params
        dialogWindow.setSoftInputMode(
            android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_UNCHANGED or
                android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
        )
        return dialog
    }

    private inner class ImeDialogBuilder : AlertDialog.Builder(this@KeyboardService) {
        override fun create(): AlertDialog = attachDialogToIme(super.create())
    }

    private fun showThemePicker() {
        val names = listOf(
            "سندس اصلي", "شپه", "سمندري", "زرغون", "بنفش", "ګلابي", "طلایي", "یاقوتي",
            "فیروزه", "لاجوردي", "زمردي", "سپوږمۍ", "لمر", "آسماني", "باراني", "ځنګل",
            "ګلستان", "مرجاني", "ارغواني", "نقره", "برونزي", "شفق", "یخ", "اور",
            "شګه", "کاکاو", "نعنا", "لیمو", "انګور", "ګلاب", "مرجان", "دود",
            "شاهي", "مخمل", "کریستال", "سپین زر", "تور الماس", "زمرد شپه", "طلایي شفق",
            "سندس ځانګړی", "لاجوردي شپه", "شنه زمرد", "ګلابي سپوږمۍ", "شاهي ارغواني",
            "د صحرا لمر", "یخي آبي", "مروارید", "تور شفق"
        )

        // A visual 4-column palette. The dialog stays open so users can compare
        // colors and switch repeatedly; each tap applies and saves immediately.
        val palette = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8), dp(8), dp(8), dp(8))
        }
        val swatches = mutableListOf<TextView>()

        fun updatePaletteSelection() {
            swatches.forEachIndexed { index, swatch ->
                val selected = index == themeIndex
                val selectedTheme = themes[index]
                swatch.text = if (selected) "✓" else ""
                swatch.setTextColor(if (index <= 1) Color.WHITE else Color.DKGRAY)
                swatch.background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = dp(9).toFloat()
                    setColor(selectedTheme.background)
                    setStroke(
                        dp(if (selected) 3 else 1),
                        if (selected) selectedTheme.accent else selectedTheme.border
                    )
                }
            }
        }

        themes.indices.chunked(4).forEach { indices ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
            }
            indices.forEach { index ->
                val item = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER
                    setPadding(dp(3), dp(4), dp(3), dp(4))
                    isClickable = true
                    isFocusable = true
                }
                val swatch = TextView(this).apply {
                    gravity = Gravity.CENTER
                    textSize = 18f
                    typeface = Typeface.DEFAULT_BOLD
                    contentDescription = names[index]
                    layoutParams = LinearLayout.LayoutParams(-1, dp(42))
                }
                val label = TextView(this).apply {
                    text = names[index]
                    textSize = 10.5f
                    gravity = Gravity.CENTER
                    maxLines = 1
                    setTextColor(Color.DKGRAY)
                    setPadding(0, dp(3), 0, 0)
                }
                item.addView(swatch)
                item.addView(label, LinearLayout.LayoutParams(-1, dp(22)))
                item.layoutParams = LinearLayout.LayoutParams(0, dp(72), 1f).apply {
                    setMargins(dp(2), dp(2), dp(2), dp(2))
                }
                item.setOnClickListener {
                    themeIndex = index
                    saveSettings()
                    refreshKeyboard()
                    updatePaletteSelection()
                }
                swatches.add(swatch)
                row.addView(item)
            }
            palette.addView(row, LinearLayout.LayoutParams(-1, dp(76)))
        }

        val scroll = ScrollView(this).apply {
            isFillViewport = true
            addView(palette, FrameLayout.LayoutParams(-1, -2))
        }
        updatePaletteSelection()

        ImeDialogBuilder()
            .setTitle("د سندس رنګونه")
            .setView(scroll)
            .setNegativeButton("بند", null)
            .show()
    }

    private fun addSettingsPanel(parent: LinearLayout) {
        val title = TextView(this).apply {
            text = "د سندس کیبورډ تنظیمات"
            textSize = 14f
            gravity = Gravity.CENTER
            setTextColor(if (themeIndex == 0 || themeIndex == 1) Color.WHITE else Color.rgb(38, 45, 55))
            typeface = Typeface.DEFAULT_BOLD
        }
        parent.addView(title, rowParams(30))

        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        addSpecial(row, "اندازه: ${listOf("ډېره وړه", "وړه", "منځنۍ", "لویه", "ډېره لویه")[keySizeLevel]}", 1.4f, 40) {
            keySizeLevel = (keySizeLevel + 1) % 5
            saveSettings()
            refreshKeyboard()
        }
        addSpecial(row, "ژبه: ${listOf("پښتو", "عربي", "English", "دري")[language.coerceIn(0, 3)]}", 1.5f, 40) {
            language = (language + 1) % 4
            shifted = false
            caps = false
            lastShiftTapAt = 0L
            saveSettings()
            refreshKeyboard()
        }
        parent.addView(row, rowParams(44))

        val fontRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val fontNames = listOf("معیاري", "نسخي", "مونو")
        addSpecial(fontRow, "فونټ: ${fontNames[fontStyleIndex]}", 1.8f, 38) {
            fontStyleIndex = (fontStyleIndex + 1) % fontNames.size
            saveSettings()
            refreshKeyboard()
        }
        parent.addView(fontRow, rowParams(41))

        val themeRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val themeNames = listOf("سندس اصلي", "شپه", "سمندري", "زرغون", "بنفش", "ګلابي", "طلایي", "یاقوتي", "فیروزه", "لاجوردي", "زمردي", "سپوږمۍ", "لمر", "آسماني", "باراني", "ځنګل", "ګلستان", "مرجاني", "ارغواني", "نقره", "برونزي", "شفق", "یخ", "اور", "شګه", "کاکاو", "نعنا", "لیمو", "انګور", "ګلاب", "مرجان", "دود", "شاهي", "مخمل", "کریستال", "سپین زر", "تور الماس", "زمرد شپه", "طلایي شفق", "سندس ځانګړی", "لاجوردي شپه", "شنه زمرد", "ګلابي سپوږمۍ", "شاهي ارغواني", "د صحرا لمر", "یخي آبي", "مروارید", "تور شفق")
        addSpecial(themeRow, "رنګ: ${themeNames[themeIndex]}", 1.8f, 38) {
            showThemePicker()
        }
        parent.addView(themeRow, rowParams(41))

        val typingRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        addSpecial(typingRow, if (numberRowEnabled) "شمېرې: ښکاره" else "شمېرې: پټې", 1.2f, 38) {
            numberRowEnabled = !numberRowEnabled
            saveSettings()
            refreshKeyboard()
        }
        addSpecial(typingRow, if (autoTextEnabled) "AutoText پراخول: فعال" else "AutoText پراخول: بند", 1.25f, 38) {
            autoTextEnabled = !autoTextEnabled
            saveSettings()
            Toast.makeText(
                this,
                if (autoTextEnabled) "د AutoText لنډیزونه فعال شول؛ د فاصلې تڼۍ په وهلو به بشپړه جمله راشي."
                else "د AutoText لنډیزونه موقتاً بند شول.",
                Toast.LENGTH_LONG
            ).show()
            refreshKeyboard()
        }
        addSpecial(typingRow, if (nativeDigitsEnabled) "ملي شمېرې" else "انګلیسي شمېرې", 1.15f, 38) {
            nativeDigitsEnabled = !nativeDigitsEnabled
            saveSettings()
            refreshKeyboard()
        }
        addSpecial(typingRow, if (hapticEnabled) "رپ: فعال" else "رپ: بند", 1.0f, 38) {
            hapticEnabled = !hapticEnabled
            saveSettings()
            refreshKeyboard()
        }
        addSpecial(typingRow, "AutoText تنظیم", 1.2f, 38) { showAutoTextEditor() }
        parent.addView(typingRow, rowParams(41))
        val soundRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        addSpecial(soundRow, if (soundEnabled) "د تڼیو غږ: فعال" else "د تڼیو غږ: بند", 1f, 38) {
            soundEnabled = !soundEnabled
            saveSettings()
            refreshKeyboard()
        }
        addSpecial(soundRow, if (keyPreviewEnabled) "مخکتنه: ښکاره" else "مخکتنه: پټه", 1.25f, 38) {
            keyPreviewEnabled = !keyPreviewEnabled
            saveSettings()
            refreshKeyboard()
        }
        parent.addView(soundRow, rowParams(41))

        val speechRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        addSpecial(
            speechRow,
            if (keySpeechEnabled) "د تورو غږیز لوستل: فعال" else "د تورو غږیز لوستل: بند",
            1f,
            38
        ) { setKeySpeechEnabled(!keySpeechEnabled) }
        addSpecial(speechRow, "د غږ لوستلو ازموینه", 1f, 38) {
            if (keySpeechEnabled) speakKeyCharacter(if (language == 2) "A" else if (language == 1) "ب" else "ب")
            else Toast.makeText(this, "لومړی د تورو غږیز لوستل فعال کړئ", Toast.LENGTH_SHORT).show()
        }
        parent.addView(speechRow, rowParams(41))

        // The personal dictionary uses the same standalone text-entry Activity
        // and IME-restore lifecycle already used by AutoText and Email settings.
        val dictionaryRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        addSpecial(dictionaryRow, "شخصي قاموس", 1.0f, 38) { showPersonalDictionaryEditor() }
        addSpecial(dictionaryRow, "کلمه اضافه", 1.0f, 38) { addCurrentWordToDictionary() }
        parent.addView(dictionaryRow, rowParams(41))

        val emailRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        addSpecial(emailRow, "ایمیل تنظیم", 1.0f, 38) { showEmailSetup() }
        parent.addView(emailRow, rowParams(41))

        // One shared close control for the entire settings panel.
        val closeRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        addSpecial(closeRow, "تنظیمات بندول", 1f, 36) {
            settingsPanelVisible = false
            refreshKeyboard()
        }
        parent.addView(closeRow, rowParams(38))
    }

    private fun builtInDictionaryEntries(languageId: Int): List<Pair<String, String>> {
        return try {
            assets.open("dictionary_seed.tsv").bufferedReader(Charsets.UTF_8).useLines { lines ->
                lines.mapNotNull { row ->
                    val parts = row.split("|", limit = 5)
                    if (parts.size == 5 && languageId in 0..3 && parts[languageId].isNotBlank()) {
                        parts[languageId].trim() to parts[4].trim()
                    } else null
                }.toList()
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun dictionaryEntries(languageId: Int = language): List<Pair<String, String>> {
        val prefs = getSharedPreferences("SharafzaiSettings", MODE_PRIVATE)
        val hidden = prefs.getStringSet("dictionaryHidden_$languageId", emptySet()).orEmpty()
        val builtIn = builtInDictionaryEntries(languageId).filterNot { it.first in hidden }
        val personal = prefs.getStringSet("dictionaryEntries_$languageId", emptySet()).orEmpty()
            .mapNotNull { row ->
                val parts = row.split("|||", limit = 2)
                if (parts.size == 2 && parts[0].isNotBlank()) parts[0] to parts[1] else null
            }
        return (builtIn + personal).associateBy { it.first }.values
            .sortedBy { it.first.lowercase() }
    }

    private fun showDictionaryHome() {
        val prefs = getSharedPreferences("SharafzaiSettings", MODE_PRIVATE)
        val autoLearn = prefs.getBoolean("autoLearnWords", true)
        ImeDialogBuilder()
            .setTitle("قاموس او لټون")
            .setMessage("اتومات زده کړه یوازې بشپړې کلمې په همدې موبایل کې ساتي؛ بشپړ متن نه ذخیره کوي. اوسنی حالت: ${if (autoLearn) "فعاله" else "بنده"}")
            .setItems(arrayOf(if (autoLearn) "اتومات زده کړه بنده کړئ" else "اتومات زده کړه فعاله کړئ")) { _, _ ->
                val enabled = !prefs.getBoolean("autoLearnWords", true)
                prefs.edit().putBoolean("autoLearnWords", enabled).commit()
                Toast.makeText(this, if (enabled) "اتومات زده کړه فعاله شوه" else "اتومات زده کړه بنده شوه", Toast.LENGTH_SHORT).show()
                showDictionaryHome()
            }
            .setNegativeButton("بند", null)
            .show()
    }

    // Search is local-only and covers vocabulary and user-saved material.
    private fun showUniversalSearchDialog() {
        val input = EditText(this).apply {
            hint = "کلمه، جمله، ژباړه یا لنډیز ولټوئ"
            setSingleLine(true)
        }
        ImeDialogBuilder()
            .setTitle("د سندس آفلاین لټون")
            .setMessage("په قاموس، شخصي جملو، ژباړو، AutoText او خوندي شوو متنونو کې لټون")
            .setView(input)
            .setNegativeButton("بند", null)
            .setPositiveButton("لټون") { _, _ ->
                val query = normalizeSuggestionText(input.text.toString().trim())
                if (query.isBlank()) return@setPositiveButton
                val results = mutableListOf<Triple<String, String, String>>()
                val prefs = getSharedPreferences("SharafzaiSettings", MODE_PRIVATE)
                val meanings = dictionaryEntries().toMap()
                (offlineWordsFor(language) + prefs.getStringSet("personalWords_$language", emptySet()).orEmpty() + meanings.keys)
                    .distinct().forEach { word ->
                        val meaning = meanings[word].orEmpty()
                        if (normalizeSuggestionText(word).contains(query) ||
                            normalizeSuggestionText(meaning).contains(query)) {
                            results.add(Triple("قاموس", if (meaning.isBlank()) word else "$word — $meaning", word))
                        }
                    }
                prefs.getStringSet("savedPhrases", emptySet()).orEmpty().forEach { phrase ->
                    if (normalizeSuggestionText(phrase).contains(query)) results.add(Triple("جمله", phrase, phrase))
                }
                (0..3).filter { it != language }.forEach { target ->
                    prefs.getStringSet("translationPairs_${language}_${target}", emptySet()).orEmpty().forEach { pair ->
                        val parts = pair.split("|||", limit = 2)
                        if (parts.size == 2 && (normalizeSuggestionText(parts[0]).contains(query) ||
                            normalizeSuggestionText(parts[1]).contains(query))) {
                            results.add(Triple("ژباړه", "${parts[0]} → ${parts[1]}", parts[1]))
                        }
                    }
                }
                prefs.getStringSet("autoText_$language", emptySet()).orEmpty().forEach { row ->
                    val parts = row.split("|||", limit = 2)
                    if (parts.size == 2 && (normalizeSuggestionText(parts[0]).contains(query) ||
                        normalizeSuggestionText(parts[1]).contains(query))) {
                        results.add(Triple("AutoText", "${parts[0]} → ${parts[1]}", parts[1]))
                    }
                }
                prefs.getStringSet("clipboardFavorites", emptySet()).orEmpty().forEach { saved ->
                    if (normalizeSuggestionText(saved).contains(query)) results.add(Triple("خوندي شوی متن", saved, saved))
                }
                val unique = results.distinctBy { it.second }.take(100)
                if (unique.isEmpty()) {
                    Toast.makeText(this, "د لټون پایله ونه موندل شوه.", Toast.LENGTH_LONG).show()
                } else {
                    ImeDialogBuilder()
                        .setTitle("د لټون پایلې: ${unique.size}")
                        .setItems(unique.map { "${it.first}: ${it.second}" }.toTypedArray()) { _, index ->
                            val insert = unique[index].third
                            currentInputConnection?.commitText(insert + " ", 1)
                            updateSuggestions()
                        }
                        .setNegativeButton("بند", null)
                        .show()
                }
            }
            .show()
    }

    private fun showAddDictionaryEntryDialog(term: String = "", meaning: String = "") {
        openKeyboardSettingsTextActivity(
            KeyboardSettingsTextActivity.MODE_DICTIONARY_EDITOR,
            term,
            meaning
        )
    }

    private fun showPersonalDictionaryEditor() {
        openKeyboardSettingsTextActivity(KeyboardSettingsTextActivity.MODE_DICTIONARY_MANAGER)
    }

    private fun showDictionarySearchDialog() {
        // The dictionary Activity provides a real focused search field and the active IME.
        openKeyboardSettingsTextActivity(KeyboardSettingsTextActivity.MODE_DICTIONARY_MANAGER)
    }

    private fun showOfflineTranslationPicker() {
        val names = arrayOf("پښتو", "عربي", "English", "دري")
        val ids = intArrayOf(0, 1, 2, 3)
        val targets = ids.filter { it != language }.toIntArray()
        val labels = targets.map { names[it] }.toTypedArray()
        ImeDialogBuilder()
            .setTitle("د ژباړې هدف ژبه وټاکئ")
            .setItems(labels) { _, which -> showOfflineTranslationEditor(targets[which]) }
            .setNegativeButton("بند", null)
            .show()
    }

    // Personal translation memory works fully offline; it does not pretend to be machine translation.
    private fun showOfflineTranslationEditor(targetLanguage: Int) {
        val languageNames = listOf("پښتو", "عربي", "English", "دري")
        val source = EditText(this).apply {
            hint = "متن یا جمله ولیکئ"
            minLines = 2
            setSingleLine(false)
        }
        val key = "translationPairs_${language}_$targetLanguage"
        val prefs = getSharedPreferences("SharafzaiSettings", MODE_PRIVATE)
        fun savedPairs(): MutableSet<String> =
            prefs.getStringSet(key, emptySet())?.toMutableSet() ?: mutableSetOf()

        val dialog = ImeDialogBuilder()
            .setTitle("آفلاین شخصي ژباړن: ${languageNames[language]} ← ${languageNames[targetLanguage]}")
            .setMessage("خپلې ژباړې ثبت او وروسته یې ولټوئ. دا برخه اتومات ماشیني ژباړه نه ده.")
            .setView(source)
            .setPositiveButton("ژباړه ولټوه", null)
            .setNeutralButton("＋ نوې ژباړه", null)
            .setNegativeButton("ژباړې اداره", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val query = source.text.toString().trim()
                if (query.isEmpty()) {
                    Toast.makeText(this, "لومړی متن ولیکئ", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                val match = savedPairs().mapNotNull { entry ->
                    val parts = entry.split("|||", limit = 2)
                    if (parts.size == 2 && normalizeSuggestionText(parts[0]) == normalizeSuggestionText(query)) parts[1] else null
                }.firstOrNull()
                dialog.dismiss()
                if (match != null) {
                    ImeDialogBuilder().setTitle("ژباړه").setMessage(match)
                        .setPositiveButton("سمه ده", null).show()
                } else {
                    Toast.makeText(this, "دا متن لا نه دی ثبت شوی؛ نوې ژباړه یې اضافه کړئ.", Toast.LENGTH_LONG).show()
                }
            }
            dialog.getButton(android.app.AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                val original = source.text.toString().trim()
                if (original.isEmpty()) {
                    Toast.makeText(this, "لومړی اصلي متن ولیکئ", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                dialog.dismiss()
                val translated = EditText(this).apply {
                    hint = "ژباړل شوی متن په ${languageNames[targetLanguage]} ولیکئ"
                    minLines = 2
                    setSingleLine(false)
                }
                val addDialog = ImeDialogBuilder()
                    .setTitle("نوې ژباړه خوندي کړئ")
                    .setView(translated)
                    .setNegativeButton("بند", null)
                    .setPositiveButton("ذخیره", null)
                    .create()
                addDialog.setOnShowListener {
                    addDialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                        val value = translated.text.toString().trim()
                        if (value.isEmpty()) {
                            Toast.makeText(this, "ژباړه هم ولیکئ", Toast.LENGTH_SHORT).show()
                            return@setOnClickListener
                        }
                        val pairs = savedPairs()
                        pairs.removeAll { it.substringBefore("|||") == original }
                        pairs.add("$original|||$value")
                        if (prefs.edit().putStringSet(key, HashSet(pairs)).commit()) {
                            addDialog.dismiss()
                            Toast.makeText(this, "ژباړه خوندي شوه", Toast.LENGTH_SHORT).show()
                        } else {
                            Toast.makeText(this, "ژباړه خوندي نه شوه؛ بیا هڅه وکړئ", Toast.LENGTH_LONG).show()
                        }
                    }
                }
                attachDialogToIme(addDialog)
                addDialog.show()
            }
            dialog.getButton(android.app.AlertDialog.BUTTON_NEGATIVE).setOnClickListener {
                dialog.dismiss()
                showSavedTranslationsManager(targetLanguage)
            }
        }
        attachDialogToIme(dialog)
        dialog.show()
    }

    private fun showSavedTranslationsManager(targetLanguage: Int) {
        val key = "translationPairs_${language}_$targetLanguage"
        val prefs = getSharedPreferences("SharafzaiSettings", MODE_PRIVATE)
        fun readPairs(): List<Pair<String, String>> =
            prefs.getStringSet(key, emptySet()).orEmpty().mapNotNull { row ->
                val parts = row.split("|||", limit = 2)
                if (parts.size == 2) parts[0] to parts[1] else null
            }.sortedBy { it.first.lowercase() }
        fun showList() {
            val pairs = readPairs()
            ImeDialogBuilder()
                .setTitle("خوندي شوې ژباړې: ${pairs.size}")
                .setItems(pairs.map { "${it.first}  →  ${it.second}" }.toTypedArray()) { _, which ->
                    val pair = pairs[which]
                    ImeDialogBuilder()
                        .setTitle(pair.first)
                        .setMessage(pair.second)
                        .setPositiveButton("ژباړه ولیکئ") { _, _ ->
                            currentInputConnection?.commitText(pair.second + " ", 1)
                            updateSuggestions()
                        }
                        .setNeutralButton("سمون") { _, _ ->
                            showEditTranslationDialog(targetLanguage, pair.first, pair.second)
                        }
                        .setNegativeButton("حذف") { _, _ ->
                            ImeDialogBuilder()
                                .setTitle("ژباړه حذف کړئ؟")
                                .setMessage("دا ثبت شوې ژباړه حذف شي؟")
                                .setNegativeButton("نه", null)
                                .setPositiveButton("هو، حذف") { _, _ ->
                                    val updated = prefs.getStringSet(key, emptySet())?.toMutableSet() ?: mutableSetOf()
                                    updated.remove("${pair.first}|||${pair.second}")
                                    prefs.edit().putStringSet(key, HashSet(updated)).commit()
                                    showList()
                                }.show()
                        }
                        .show()
                }
                .setPositiveButton("بند", null)
                .show()
        }
        showList()
    }

    private fun showEditTranslationDialog(targetLanguage: Int, oldText: String, oldTranslation: String) {
        val key = "translationPairs_${language}_$targetLanguage"
        val names = listOf("پښتو", "عربي", "English", "دري")
        val content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(8), dp(16), dp(4)) }
        val source = EditText(this).apply { hint = "اصلي متن"; setText(oldText); minLines = 2 }
        val translated = EditText(this).apply { hint = "ژباړل شوی متن (${names[targetLanguage]})"; setText(oldTranslation); minLines = 2 }
        content.addView(source)
        content.addView(translated)
        ImeDialogBuilder()
            .setTitle("د ژباړې اصلاح")
            .setView(content)
            .setNegativeButton("بند", null)
            .setPositiveButton("ذخیره") { _, _ ->
                val original = source.text.toString().trim()
                val result = translated.text.toString().trim()
                if (original.isNotEmpty() && result.isNotEmpty()) {
                    val prefs = getSharedPreferences("SharafzaiSettings", MODE_PRIVATE)
                    val updated = prefs.getStringSet(key, emptySet())?.toMutableSet() ?: mutableSetOf()
                    updated.remove("${oldText}|||${oldTranslation}")
                    updated.removeAll { it.substringBefore("|||") == original }
                    updated.add("$original|||${result}")
                    prefs.edit().putStringSet(key, HashSet(updated)).commit()
                    Toast.makeText(this, "ژباړه اصلاح او خوندي شوه", Toast.LENGTH_SHORT).show()
                }
            }
            .show()
    }

    private fun showAutoTextEditor() {
        // AutoText fields must live in a normal Activity. EditTexts inside an
        // IME-owned dialog cannot reliably receive the active input method.
        prepareKeyboardForTextEntry()
        startActivity(
            Intent(this@KeyboardService, AutoTextActivity::class.java)
                .putExtra(AutoTextActivity.EXTRA_LANGUAGE, language)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }

    private fun expandAutoTextAndSpace() {
        val connection = currentInputConnection ?: return
        // Never inspect words or expand shortcuts in protected/private editor fields.
        if (isRestrictedEditorField()) {
            connection.commitText(" ", 1)
            updateSuggestions()
            return
        }
        if (!autoTextEnabled) {
            connection.commitText(" ", 1)
            updateSuggestions()
            return
        }
        val before = connection.getTextBeforeCursor(100, 0)?.toString().orEmpty()
        val word = getCurrentWord(before)
        learnCompletedWord(word)
        val entries = getSharedPreferences("SharafzaiSettings", MODE_PRIVATE)
            .getStringSet("autoText_$language", emptySet()).orEmpty()
        // Ignore Arabic-script diacritics and common letter variants when matching,
        // but preserve the exact expansion saved by the user.
        val normalizedWord = normalizeSuggestionText(word)
        val expansion = entries.mapNotNull { entry ->
            val parts = entry.split("|||", limit = 2)
            if (parts.size == 2 && normalizeSuggestionText(parts[0]) == normalizedWord) parts[1] else null
        }.firstOrNull()
        if (expansion != null && word.isNotEmpty()) {
            connection.deleteSurroundingText(word.length, 0)
            connection.commitText("$expansion ", 1)
        } else {
            connection.commitText(" ", 1)
        }
        updateSuggestions()
    }

    private fun isNumericEditorField(info: EditorInfo? = currentInputEditorInfo): Boolean {
        val type = info?.inputType ?: return false
        val inputClass = type and android.text.InputType.TYPE_MASK_CLASS
        return inputClass == android.text.InputType.TYPE_CLASS_NUMBER ||
            inputClass == android.text.InputType.TYPE_CLASS_PHONE ||
            inputClass == android.text.InputType.TYPE_CLASS_DATETIME
    }

    private fun addNumericEditorPad(parent: LinearLayout) {
        listOf(
            listOf("1", "2", "3"),
            listOf("4", "5", "6"),
            listOf("7", "8", "9")
        ).forEach { row ->
            addKeyRow(parent, row.map { k(it) }, 43)
        }
        val bottomRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        val type = currentInputEditorInfo?.inputType ?: 0
        val flags = type and android.text.InputType.TYPE_MASK_FLAGS
        val decimalAllowed = (flags and android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL) != 0
        val signedAllowed = (flags and android.text.InputType.TYPE_NUMBER_FLAG_SIGNED) != 0
        addSpecial(bottomRow, if (decimalAllowed) "." else "", 1f, 43) {
            if (decimalAllowed) currentInputConnection?.commitText(".", 1)
        }
        addSpecial(bottomRow, "0", 1f, 43) {
            currentInputConnection?.commitText("0", 1)
            updateSuggestions()
        }
        addSpecial(bottomRow, if (signedAllowed) "−" else "", 1f, 43) {
            if (signedAllowed) currentInputConnection?.commitText("-", 1)
        }
        parent.addView(bottomRow, rowParams(44))
    }

    private fun addSymbolsPanel(parent: LinearLayout) {
        // The 123 key opens a real numeric-and-symbol layer. Respect the
        // selected language and the native/English digit setting here too.
        val nativeNumberRow = when (language) {
            0 -> pashtoNumbers
            1 -> arabicNumbers
            2 -> englishNumbers
            3 -> dariNumbers
            else -> dariNumbers
        }
        val westernDigits = listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0")
        val numberRow = if (nativeDigitsEnabled || language == 2) nativeNumberRow else {
            nativeNumberRow.mapIndexed { index, spec ->
                if (index < 10) spec.copy(normal = westernDigits[index]) else spec
            }
        }
        addKeyRow(parent, numberRow, 35)

        val tabs = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        listOf("نښې", "اعراب", "اسلامي").forEachIndexed { index, label ->
            addSpecial(tabs, label, 1f, 34) {
                symbolsCategory = index
                refreshKeyboard()
            }
        }
        parent.addView(tabs, rowParams(36))

        val keys = when (symbolsCategory) {
            1 -> listOf(
                "َ", "ً", "ُ", "ٌ", "ِ", "ٍ", "ْ", "ّ",
                "ٰ", "ٓ", "ٔ", "ٖ", "ٗ", "٘", "ٙ", "ٚ",
                "ٛ", "ٜ", "ٝ", "ٞ", "ٟ", "ـ", "ٕ", "ٖ"
            )
            2 -> listOf(
                // Common Islamic honorific glyphs are first for quick one-tap access.
                "ﷺ", "ؓ", "ؒ", "ؑ", "ؐ", "؈", "؉", "﷽",
                "ﷻ", "ﷲ", "ﷳ", "ﷴ", "ﷵ", "ﷶ", "ﷷ", "ﷸ",
                "ﷹ", "☪", "۞", "۩", "ٱ", "۝", "ۖ", "ۗ",
                "ۚ", "ۙ", "ۛ", "ۜ", "﴿", "﴾", "۟", "۠",
                "ۡ", "ۢ", "ۣ", "ۤ", "ۥ", "ۦ", "ۧ", "ۨ",
                "۪", "۫", "۬", "ۭ", "ۮ", "ۯ", "☾", "☽", "٭",
                "ۘ", "۞", "۩", "۝", "۟", "۠", "ۡ", "ۢ",
                "ۣ", "ۤ", "ۥ", "ۦ", "ۧ", "ۨ", "۪", "۫",
                "۬", "ۭ", "ٱ", "﷽", "ﷺ", "ﷻ", "ﷲ", "ؓ",
                "ؒ", "ؑ", "ؐ", "؈", "؉", "﴿", "﴾", "٭"
            )
            else -> listOf(
                "@", "#", "$", "%", "&", "*", "+", "=",
                "/", "\\", "(", ")", "[", "]", "{", "}",
                "<", ">", "!", "?", ":", ";", "~", "_",
                "-", "—", "…", "•", "©", "®", "™", "٪"
            )
        }
        keys.chunked(8).forEach { row -> addKeyRow(parent, row.map { k(it) }, 34) }
    }

    private fun addEmojiPanel(parent: LinearLayout) {
        val groups = listOf(
            "مخونه" to listOf("😀","😃","😄","😁","😆","😅","😂","🤣","😊","😇","🙂","🙃","😉","😍","🥰","😘","😗","😙","😚","😋","😛","😜","🤪","😎","🤓","🧐","🤔","🤗","🤭","🤫","😴","😭","🥹","😌","😏","😔","😢","😤","😡","🤯","🥳","🤩","😬","🫠","🫣","🫡","🤠","🥱","🥲","😶","😐","😑","🙄","😮","😯","😲","😳","🥺","😦","😧","😨","😰","😥","😓","🤤","😪","😵","🤐","🥴","🤢","🤮","🤧","😷","🤒","🤕","🤑","😈","👿","👻","💀","☠️","👽","🤖","🎃","😺","😸","😹","😻","😼","😽","🙀","😿","😾"),
            "اسلامي" to listOf("🤲","🙏","🕌","🕋","📿","☪️","🌙","⭐","✨","❤️","💚","🤍","🕊️","🌹","🌸","📖","📚","🧎","🧕","🧔","☝️","🤝","💐","🌿","🪷","🫶","🛐","📜","🕯️","🪔","🤲🏻","🙏🏻","🧎‍♂️","🧎‍♀️","🧕🏻","🧔🏻","🤲🏼","🤲🏽","🤲🏾","🤲🏿","🌛","🌜","🌝","🌚","🌟","💫","🌠","🖋️","✒️","🪶","🧭","🌅","🌄","🌃","🌾","🌴","🌳","🌺","🌼","🪻","🕊","🩵","🩷","💞","💕","💖","💗","💓","💝","🌷","🍃","☝🏻","☝🏼","☝🏽","☝🏾","☝🏿","🤝🏻","🧎🏻","🧎🏼","🧎🏽","🧎🏾","🧎🏿"),
            "زړه" to listOf("❤️","🧡","💛","💚","💙","💜","🖤","🤍","🤎","💔","❤️‍🩹","💕","💞","💓","💗","💖","💘","💝","💟","❣️","💌","💋","💐","🌹","🩷","🩵","🩶","💏","💑","💍","💒","❤️‍🔥","♥️","♡","ღ","❥"),
            "لاسونه" to listOf("👍","👎","👏","🙌","👐","🤝","🙏","🤲","✍️","💪","👋","🤚","✋","👌","🤌","🤏","✌️","🤞","🫰","🤟","🤘","🤙","☝️","👇","👆","🖐️","🫱","🫲","🫳","🫴","🫶","🤜","🤛","✊","👊","🫵","🖖","👈","👉","💅","🦾","🦿"),
            "طبیعت" to listOf("🌞","🌙","⭐","🌟","⚡","🔥","🌈","☁️","🌧️","❄️","🌊","🌳","🌴","🌵","🌷","🌸","🌺","🌻","🍀","🍃","🌿","🦋","🐦","🕊️","🌍","🌎","🌏","🌅","🌄","🌠","🌌","🌪️","🌫️","☀️","🌤️","⛅","🌥️","🌦️","🌨️","⛈️","🌩️","🌬️","🌱","🪴","🌲","🌾","🍁","🍂","🍄","🌼","🪻","🪷","💮","🏵️","🥀","🎋","🎍","☘️","💧","💦","☔","☃️","⛄"),
            "نښې" to listOf("✅","❌","❗","❓","⚠️","💯","♻️","🔔","🔕","📌","📍","🎉","🎊","🎁","🏆","⭐","🔒","🔑","📱","💬","📩","➡️","⬅️","🔝","🆗","🆕","🆙","🆒","🆓","🆔","🔴","🟠","🟡","🟢","🔵","🟣","⚫","⚪","🟤","🔺","🔻","➕","➖","✖️","➗","💠","🔰","✔️","☑️","✳️","✴️","❇️","‼️","⁉️","➰","➿","🔱","⚜️","♾️","©️","®️","™️","🛑","⛔","🚫","🔞","🚭","🚯","🚱","🚷","🚸","❎","🟰"),
            "حیوانات" to listOf("🐱","🐈","🐶","🐕","🐼","🐻","🦁","🐯","🐸","🐵","🐧","🐦","🦅","🦉","🦋","🐝","🐞","🐢","🐬","🐳","🐟","🦈","🐎","🐪","🐫","🐄","🐑","🐐","🐓","🦚","🦜","🕊️","🐘","🦒","🦓","🦌","🦬","🐂","🐃","🐖","🐗","🐏","🦙","🦘","🦥","🦦","🦨","🦡","🐁","🐀","🐇","🐿️","🦔","🦇","🐻‍❄️","🐨","🐮","🐷","🐔","🐣","🐤","🐥","🦆","🦢","🦩","🦊","🦝","🐴","🦄","🪲","🦗","🪳","🕷️","🦂","🐌","🐛","🪱","🦠","🐙","🦑","🦐","🦞","🦀","🐡","🦭","🐊","🦎","🐍"),
            "خوراک" to listOf("🍎","🍏","🍐","🍊","🍋","🍌","🍉","🍇","🍓","🫐","🍒","🍑","🥭","🍍","🥥","🥑","🍅","🥕","🌽","🥒","🥬","🥦","🍞","🥐","🧀","🥚","🍚","🍲","🍵","☕","🥛","🍯","🍈","🥝","🫒","🥔","🍠","🥜","🌰","🫘","🫛","🍄","🫑","🌶️","🥗","🫚","🧄","🧅","🥖","🥨","🧇","🥞","🧈","🥯","🥪","🌮","🌯","🫔","🥙","🧆","🍳","🥘","🍝","🍜","🍛","🍣","🍱","🥟","🍤","🍙","🍘","🍥","🥠","🥮","🍢","🍡","🍧","🍨","🍦","🥧","🧁","🍰","🎂","🍮","🍭","🍬","🍫","🍿","🍩","🍪","🍼","🫖","🧃","🥤","🧋","🫗","🍶"),
            "سفر" to listOf("🚗","🚕","🚌","🚎","🏎️","🚓","🚑","🚒","🚲","🛵","🏍️","✈️","🛫","🛬","🚀","🚁","🚢","⛵","🚉","🚆","🚇","🗺️","🧭","🏔️","⛰️","🏕️","🏖️","🏝️","🏙️","🏠","🏫","🏥","🚙","🚐","🚚","🚛","🚜","🛻","🚔","🚍","🚘","🚖","🚃","🚋","🚞","🚟","🚠","🚡","🚄","🚅","🚈","🚝","🚂","🚊","🛩️","🛸","🛰️","🚤","🛥️","🛳️","⛴️","⚓","⛽","🚧","🛣️","🛤️","🗽","🗼","🏰","🏯","🏟️","🎡","🎢","🎠","⛲","⛺","🏜️","🏞️","🌋","🗻","🌆","🌇","🌉","🏘️","🏡","🏢","🏬","🏣","🏤","🏦","🏨","🏪","🏛️","⛪","🕌","🛕","🕍","⛩️","🕋")
        )
        val tabs = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        groups.forEachIndexed { index, _ ->
            addSpecial(tabs, listOf("😊","☪️","❤️","👍","🌿","🔣","🐾","🍎","🚗")[index], 1f, 34) {
                emojiCategory = index
                emojiPage = 0
                refreshKeyboard()
            }
        }
        parent.addView(tabs, rowParams(37))
        val selected = groups[emojiCategory.coerceIn(0, groups.lastIndex)].second.distinct()
        val pageSize = 48
        val pageCount = ((selected.size + pageSize - 1) / pageSize).coerceAtLeast(1)
        emojiPage = emojiPage.coerceIn(0, pageCount - 1)

        // Keep the emoji grid inside a bounded viewport. On short screens and
        // landscape layouts users can scroll the grid instead of losing the
        // bottom controls below the visible IME window.
        val emojiScroll = ScrollView(this).apply {
            isFillViewport = false
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            clipToPadding = false
            setPadding(0, dp(2), 0, dp(2))
        }
        val emojiRows = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
        }
        selected.drop(emojiPage * pageSize).take(pageSize).chunked(8).forEach { row ->
            addKeyRow(emojiRows, row.map { k(it) }, 31)
        }
        emojiScroll.addView(emojiRows)
        val screenHeightDp = resources.displayMetrics.heightPixels / resources.displayMetrics.density
        val emojiViewportDp = (screenHeightDp * 0.22f).toInt().coerceIn(105, 170)
        parent.addView(
            emojiScroll,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(emojiViewportDp)
            )
        )

        val pageNav = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        addSpecial(pageNav, "❮", 0.7f, 30) {
            emojiPage = if (emojiPage <= 0) pageCount - 1 else emojiPage - 1
            refreshKeyboard()
        }
        addSpecial(pageNav, " ${emojiPage + 1} / $pageCount ", 1f, 30) {
            emojiPage = (emojiPage + 1) % pageCount
            refreshKeyboard()
        }
        addSpecial(pageNav, "❯", 0.7f, 30) {
            emojiPage = (emojiPage + 1) % pageCount
            refreshKeyboard()
        }
        addSpecial(pageNav, "د ایموجي بندول", 0.8f, 30) {
            emojiPanelVisible = false
            refreshKeyboard()
        }
        parent.addView(pageNav, rowParams(34))
    }

    private fun readClipboardHistory(): List<String> {
        val raw = getSharedPreferences("SharafzaiSettings", MODE_PRIVATE)
            .getString("clipboardHistoryV2", "[]").orEmpty()
        return runCatching {
            val array = JSONArray(raw)
            (0 until array.length()).mapNotNull { index ->
                array.optString(index).takeIf { it.isNotBlank() }
            }.distinct().take(30)
        }.getOrDefault(emptyList())
    }

    private fun writeClipboardHistory(items: List<String>): Boolean {
        val array = JSONArray()
        items.take(30).forEach { array.put(it) }
        return getSharedPreferences("SharafzaiSettings", MODE_PRIVATE)
            .edit().putString("clipboardHistoryV2", array.toString()).commit()
    }

    private fun syncClipboardHistoryListener() {
        val enabled = getSharedPreferences("SharafzaiSettings", MODE_PRIVATE)
            .getBoolean("clipboardHistoryEnabled", false)
        val manager = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
        if (enabled && !clipboardHistoryRegistered) {
            runCatching {
                manager.addPrimaryClipChangedListener(clipboardHistoryListener)
                clipboardHistoryRegistered = true
            }.onFailure { Log.w("SUNDUS_CLIPBOARD", "Clipboard history listener could not be registered", it) }
        } else if (!enabled) {
            unregisterClipboardHistoryListener()
        }
    }

    private fun unregisterClipboardHistoryListener() {
        if (!clipboardHistoryRegistered) return
        runCatching {
            (getSystemService(CLIPBOARD_SERVICE) as ClipboardManager)
                .removePrimaryClipChangedListener(clipboardHistoryListener)
        }
        clipboardHistoryRegistered = false
    }

    // Honor Android's sensitive-clipboard marker and reject non-text clips.
    // The label check is a conservative fallback for apps that identify password clips by name.
    private fun isSensitiveClipboardClip(clip: ClipData): Boolean {
        val description = clip.description
        if (!description.hasMimeType("text/plain")) return true
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            val markedSensitive = runCatching {
                description.extras?.getBoolean("android.content.extra.IS_SENSITIVE", false) == true
            }.getOrDefault(false)
            if (markedSensitive) return true
        }
        val label = description.label?.toString()?.lowercase(Locale.ROOT).orEmpty()
        return listOf("password", "passcode", "one-time code", "otp", "پټنوم", "رمز")
            .any { marker -> label.contains(marker) }
    }

    private fun captureClipboardHistory() {
        val prefs = getSharedPreferences("SharafzaiSettings", MODE_PRIVATE)
        if (!prefs.getBoolean("clipboardHistoryEnabled", false) || isRestrictedEditorField()) return
        val clip = runCatching {
            (getSystemService(CLIPBOARD_SERVICE) as ClipboardManager).primaryClip
        }.getOrNull() ?: return
        if (clip.itemCount == 0) return
        if (isSensitiveClipboardClip(clip)) return
        val copied = runCatching { clip.getItemAt(0).coerceToText(this).toString().trim() }
            .getOrDefault("")
        if (copied.isBlank() || copied.length > 5000) return
        val updated = readClipboardHistory().toMutableList()
        updated.remove(copied)
        updated.add(0, copied)
        if (!writeClipboardHistory(updated)) {
            Log.w("SUNDUS_CLIPBOARD", "Clipboard history could not be saved")
        }
    }

    private fun setClipboardHistoryEnabled(enabled: Boolean) {
        val saved = getSharedPreferences("SharafzaiSettings", MODE_PRIVATE)
            .edit().putBoolean("clipboardHistoryEnabled", enabled).commit()
        if (!saved) {
            Toast.makeText(this, "د کلیپ‌بورډ تنظیم خوندي نه شو", Toast.LENGTH_LONG).show()
            return
        }
        syncClipboardHistoryListener()
        Toast.makeText(
            this,
            if (enabled) "د کاپي تاریخچه فعاله شوه؛ متنونه یوازې په همدې موبایل کې ساتل کېږي."
            else "د کاپي تاریخچه بنده شوه؛ پخواني خوندي متنونه نه حذف کېږي.",
            Toast.LENGTH_LONG
        ).show()
        refreshKeyboard()
    }

    private fun openClipboardHistory() {
        val items = readClipboardHistory()
        if (items.isEmpty()) {
            Toast.makeText(this, "د کاپي تاریخچه تشه ده.", Toast.LENGTH_SHORT).show()
            return
        }
        ImeDialogBuilder().setTitle("د کاپي شوو متنونو تاریخچه")
            .setItems(items.toTypedArray()) { _, index ->
                val selected = items[index]
                ImeDialogBuilder().setTitle("کاپي شوی متن").setMessage(selected)
                    .setPositiveButton("داخلول") { _, _ ->
                        currentInputConnection?.commitText(selected, 1)
                        updateSuggestions()
                    }
                    .setNeutralButton("حذف") { _, _ ->
                        val updated = readClipboardHistory().filterNot { it == selected }
                        if (writeClipboardHistory(updated)) refreshKeyboard()
                        else Toast.makeText(this, "متن له تاریخچې حذف نه شو", Toast.LENGTH_SHORT).show()
                    }
                    .setNegativeButton("بند", null)
                    .show()
            }
            .setNegativeButton("بند", null)
            .show()
    }

    private fun addSavedTextsPanel(parent: LinearLayout) {
        val prefs = getSharedPreferences("SharafzaiSettings", MODE_PRIVATE)
        val favorites = prefs.getStringSet("clipboardFavorites", emptySet()).orEmpty()

        val actionRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        addSpecial(actionRow, "انتخاب شوی متن خوندي کول", 1.35f, 36) {
            if (isRestrictedEditorField()) {
                Toast.makeText(this, "په پټنوم او ځانګړو خانو کې د متن خوندي کول بند دي.", Toast.LENGTH_LONG).show()
                return@addSpecial
            }
            val selected = currentInputConnection?.getSelectedText(0)?.toString().orEmpty().trim()
            if (selected.isEmpty()) {
                Toast.makeText(this, "لومړی متن انتخاب کړئ", Toast.LENGTH_SHORT).show()
            } else {
                val updated = prefs.getStringSet("clipboardFavorites", emptySet())
                    ?.toMutableSet() ?: mutableSetOf()
                updated.add(selected)
                val saved = prefs.edit().putStringSet("clipboardFavorites", HashSet(updated)).commit()
                Toast.makeText(
                    this,
                    if (saved) "متن خوندي شو" else "متن خوندي نه شو؛ بیا هڅه وکړئ",
                    Toast.LENGTH_SHORT
                ).show()
                if (saved) refreshKeyboard()
            }
        }
        addSpecial(actionRow, "جمله ساتل", 0.8f, 36) { showAddPhraseDialog() }
        addSpecial(actionRow, "نوټس", 0.7f, 36) { showNotesWindow() }
        parent.addView(actionRow, rowParams(39))

        val clipboardEnabled = prefs.getBoolean("clipboardHistoryEnabled", false)
        val clipboardHistory = readClipboardHistory()
        val clipboardRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        addSpecial(
            clipboardRow,
            if (clipboardEnabled) "کاپي تاریخچه: فعاله" else "کاپي تاریخچه: بنده",
            1f,
            35
        ) { setClipboardHistoryEnabled(!clipboardEnabled) }
        addSpecial(clipboardRow, "کاپي شوي متنونه: ${clipboardHistory.size}", 1f, 35) {
            openClipboardHistory()
        }
        parent.addView(clipboardRow, rowParams(37))

        val clipboardClearRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        addSpecial(clipboardClearRow, "د کاپي تاریخچه پاکول", 1f, 32) {
            if (readClipboardHistory().isEmpty()) {
                Toast.makeText(this, "د پاکولو لپاره تاریخچه نشته", Toast.LENGTH_SHORT).show()
            } else {
                ImeDialogBuilder()
                    .setTitle("د کاپي تاریخچه پاکه شي؟")
                    .setMessage("ټول خوندي شوي کاپي متنونه به له دې موبایل څخه حذف شي.")
                    .setNegativeButton("نه", null)
                    .setPositiveButton("هو، پاکول") { _, _ ->
                        if (writeClipboardHistory(emptyList())) refreshKeyboard()
                        else Toast.makeText(this, "تاریخچه پاکه نه شوه", Toast.LENGTH_SHORT).show()
                    }
                    .show()
            }
        }
        parent.addView(clipboardClearRow, rowParams(34))

        val savedRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        addSpecial(savedRow, "خوندي شوي متنونه: ${favorites.size}", 1f, 34) {
            if (favorites.isEmpty()) {
                Toast.makeText(this, "تر اوسه مو کوم متن نه دی خوندي کړی.", Toast.LENGTH_LONG).show()
            } else {
                val savedItems = favorites.toList()
                ImeDialogBuilder().setTitle("ستاسو خوندي شوي متنونه")
                    .setItems(savedItems.toTypedArray()) { _, which ->
                        val selected = savedItems[which]
                        ImeDialogBuilder()
                            .setTitle("خوندي شوی متن")
                            .setMessage(selected)
                            .setPositiveButton("داخلول") { _, _ ->
                                currentInputConnection?.commitText(selected, 1)
                                updateSuggestions()
                            }
                            .setNegativeButton("حذف") { _, _ ->
                                val updated = prefs.getStringSet("clipboardFavorites", emptySet())
                                    ?.toMutableSet() ?: mutableSetOf()
                                updated.remove(selected)
                                prefs.edit().putStringSet("clipboardFavorites", HashSet(updated)).commit()
                                refreshKeyboard()
                            }
                            .show()
                    }.show()
            }
        }
        parent.addView(savedRow, rowParams(36))

        favorites.toList().sorted().forEach { item ->
            val favoriteRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            addSpecial(favoriteRow, "📌 " + item.replace("\n", " ").take(18), 1.45f, 36) {
                currentInputConnection?.commitText(item, 1)
                updateSuggestions()
            }
            favoriteRow.getChildAt(favoriteRow.childCount - 1)?.setOnLongClickListener {
                val updated = prefs.getStringSet("clipboardFavorites", emptySet())
                    ?.toMutableSet() ?: mutableSetOf()
                updated.remove(item)
                val saved = prefs.edit().putStringSet("clipboardFavorites", HashSet(updated)).commit()
                Toast.makeText(
                    this,
                    if (saved) "له خوندي شويو متنونو حذف شو" else "حذف ترسره نه شو",
                    Toast.LENGTH_SHORT
                ).show()
                if (saved) refreshKeyboard()
                true
            }
            parent.addView(favoriteRow, rowParams(39))
        }

        val close = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        addSpecial(close, "خوندي شوي متنونه پاکول", 1.3f, 32) {
            if (favorites.isEmpty()) {
                Toast.makeText(this, "د پاکولو لپاره خوندي متن نشته", Toast.LENGTH_SHORT).show()
            } else {
                ImeDialogBuilder()
                    .setTitle("ټول خوندي متنونه پاکول؟")
                    .setMessage("دا کار به ټول خوندي شوي متنونه حذف کړي. بېرته نه راګرځي.")
                    .setNegativeButton("نه", null)
                    .setPositiveButton("هو، پاک یې کړه") { _, _ ->
                        val cleared = prefs.edit().remove("clipboardFavorites").commit()
                        Toast.makeText(
                            this,
                            if (cleared) "ټول خوندي شوي متنونه پاک شول" else "پاکول ترسره نه شول",
                            Toast.LENGTH_SHORT
                        ).show()
                        if (cleared) refreshKeyboard()
                    }
                    .show()
            }
        }
        addSpecial(close, "بندول", 0.8f, 32) {
            savedTextsPanelVisible = false
            refreshKeyboard()
        }
        parent.addView(close, rowParams(35))
    }

    // Notes are stored as atomic private files, not in the SharedPreferences XML.
    // This avoids the Binder/1 MB SharedPreferences limits for long documents and many notes.
    private data class KeyboardNote(
        val id: Long,
        val title: String,
        val body: String,
        val updatedAt: Long = System.currentTimeMillis(),
        val pinned: Boolean = false
    )

    private val notesFile: AtomicFile by lazy {
        AtomicFile(java.io.File(filesDir, "sundus_notes_v2.json"))
    }
    private val notesBackupFile: AtomicFile by lazy {
        AtomicFile(java.io.File(filesDir, "sundus_notes_v2.backup"))
    }
    private var notesStorageUnreadable = false
    private val maxNoteBodyChars = 100_000 // comfortably accommodates ten A4 pages of ordinary text

    private fun parseKeyboardNotes(raw: String): MutableList<KeyboardNote> {
        val array = JSONArray(raw)
        return MutableList(array.length()) { index ->
            val item = array.getJSONObject(index)
            KeyboardNote(
                id = item.optLong("id"),
                title = item.optString("title"),
                body = item.optString("body"),
                updatedAt = item.optLong("updatedAt", item.optLong("id")),
                pinned = item.optBoolean("pinned", false)
            )
        }.filter { it.title.isNotBlank() || it.body.isNotBlank() }.toMutableList()
    }

    private fun readAtomicNotes(file: AtomicFile): MutableList<KeyboardNote>? {
        return runCatching {
            file.openRead().bufferedReader(Charsets.UTF_8).use { parseKeyboardNotes(it.readText()) }
        }.getOrNull()
    }

    private fun readKeyboardNotes(): MutableList<KeyboardNote> {
        notesStorageUnreadable = false
        if (notesFile.baseFile.exists() || java.io.File(notesFile.baseFile.path + ".bak").exists()) {
            readAtomicNotes(notesFile)?.let { return it }
            // A previous complete generation is kept separately before every replacement.
            readAtomicNotes(notesBackupFile)?.let { recovered ->
                Log.w("SUNDUS_NOTES", "Recovered notes from the previous backup")
                writeAtomicNotes(notesFile, encodeKeyboardNotes(recovered))
                return recovered
            }
            notesStorageUnreadable = true
            Log.e("SUNDUS_NOTES", "Main and backup note stores are unreadable; refusing to overwrite them")
            return mutableListOf()
        }

        // One-time migration from the earlier SharedPreferences-based notes store.
        val legacy = getSharedPreferences("SharafzaiSettings", MODE_PRIVATE)
            .getString("keyboardNotesV1", null) ?: return mutableListOf()
        return runCatching {
            val migrated = parseKeyboardNotes(legacy)
            if (writeKeyboardNotes(migrated)) {
                getSharedPreferences("SharafzaiSettings", MODE_PRIVATE).edit()
                    .remove("keyboardNotesV1").commit()
            }
            migrated
        }.getOrElse {
            notesStorageUnreadable = true
            Log.e("SUNDUS_NOTES", "Legacy notes could not be parsed; original data was retained", it)
            mutableListOf()
        }
    }

    private fun encodeKeyboardNotes(notes: List<KeyboardNote>): ByteArray {
        val array = JSONArray()
        notes.forEach { note ->
            array.put(
                JSONObject()
                    .put("id", note.id)
                    .put("title", note.title)
                    .put("body", note.body)
                    .put("updatedAt", note.updatedAt)
                    .put("pinned", note.pinned)
            )
        }
        return array.toString().toByteArray(Charsets.UTF_8)
    }

    private fun writeAtomicNotes(file: AtomicFile, bytes: ByteArray): Boolean {
        var output: java.io.FileOutputStream? = null
        return try {
            output = file.startWrite()
            output.write(bytes)
            file.finishWrite(output)
            true
        } catch (error: Exception) {
            if (output != null) file.failWrite(output)
            Log.e("SUNDUS_NOTES", "Atomic note write failed", error)
            false
        }
    }

    private fun writeKeyboardNotes(notes: List<KeyboardNote>): Boolean {
        if (notesStorageUnreadable) {
            Log.e("SUNDUS_NOTES", "Write blocked to protect unreadable note data")
            return false
        }
        return runCatching {
            val next = encodeKeyboardNotes(notes)
            // Keep the last known-good complete file as a recovery point.
            if (notesFile.baseFile.exists()) {
                val previous = notesFile.openRead().use { it.readBytes() }
                if (!writeAtomicNotes(notesBackupFile, previous)) return false
            }
            writeAtomicNotes(notesFile, next)
        }.getOrElse {
            Log.e("SUNDUS_NOTES", "Could not persist notes", it)
            false
        }
    }

    // Any text-entry dialog opened from a toolbar panel must first restore the
    // actual letter keyboard. Otherwise the saved-text/emoji/settings panel remains
    // the active IME view and users have no letter keys for search or note entry.
    private fun prepareKeyboardForTextEntry() {
        quickActionsVisible = false
        emojiPanelVisible = false
        savedTextsPanelVisible = false
        symbolsPanelVisible = false
        settingsPanelVisible = false
        phrasePanelVisible = false
        refreshKeyboard()
    }

    private fun showNotesWindow() {
        // Text input cannot reliably target an EditText inside the IME's own
        // attached dialog. Open a normal Activity so Android connects the
        // SUNDUS letter keyboard to the search and note fields.
        prepareKeyboardForTextEntry()
        startActivity(
            Intent(this@KeyboardService, NotesActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }

    private fun showNoteEditor(existing: KeyboardNote?) {
        prepareKeyboardForTextEntry()
        val form = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(6), dp(4), dp(6), dp(4))
        }
        val titleInput = EditText(this).apply {
            hint = "د نوټ سرلیک"
            setSingleLine(true)
            setText(existing?.title.orEmpty())
        }
        val bodyInput = EditText(this).apply {
            hint = "د موضوع بشپړ متن دلته ولیکئ (تر ۱۰۰ زره تورو پورې)"
            inputType = android.text.InputType.TYPE_CLASS_TEXT or
                android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            setSingleLine(false)
            minLines = 8
            maxLines = 10000
            gravity = Gravity.TOP or Gravity.START
            setVerticalScrollBarEnabled(true)
            setText(existing?.body.orEmpty())
        }
        val count = TextView(this).apply {
            textSize = 12f
            setTextColor(if (themeIndex == 1) Color.LTGRAY else Color.DKGRAY)
            text = "${bodyInput.text.length} / $maxNoteBodyChars"
        }
        bodyInput.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, countBefore: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, countAfter: Int) {
                count.text = "${s?.length ?: 0} / $maxNoteBodyChars"
            }
            override fun afterTextChanged(s: android.text.Editable?) = Unit
        })
        form.addView(titleInput, LinearLayout.LayoutParams(-1, dp(48)))
        form.addView(bodyInput, LinearLayout.LayoutParams(-1, dp(300)))
        form.addView(count, LinearLayout.LayoutParams(-1, dp(24)))
        val dialog = ImeDialogBuilder()
            .setTitle(if (existing == null) "نوی نوټ جوړول" else "نوټ اصلاح کول")
            .setView(form)
            .setNegativeButton("بندول", null)
            .setPositiveButton(if (existing == null) "خوندي کول" else "بدلون خوندي کول", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val title = titleInput.text.toString().trim()
                val body = bodyInput.text.toString()
                if (title.isBlank() || body.isBlank()) {
                    Toast.makeText(this, "د نوټ سرلیک او متن دواړه ولیکئ", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                if (body.length > maxNoteBodyChars) {
                    Toast.makeText(this, "د نوټ متن له ۱۰۰ زره تورو زیات نه شي کېدای", Toast.LENGTH_LONG).show()
                    return@setOnClickListener
                }
                val notes = readKeyboardNotes()
                if (notesStorageUnreadable) {
                    Toast.makeText(this, "د زړې زېرمې لوستل ستونزمن دي؛ د معلوماتو د ساتنې لپاره نوی بدلون ونه ساتل شو.", Toast.LENGTH_LONG).show()
                    return@setOnClickListener
                }
                val note = KeyboardNote(
                    id = existing?.id ?: System.currentTimeMillis(),
                    title = title,
                    body = body,
                    updatedAt = System.currentTimeMillis(),
                    pinned = existing?.pinned ?: false
                )
                if (existing == null) notes.add(note) else {
                    val index = notes.indexOfFirst { it.id == existing.id }
                    if (index >= 0) notes[index] = note else notes.add(note)
                }
                if (writeKeyboardNotes(notes)) {
                    dialog.dismiss()
                    Toast.makeText(this, "نوټ په خوندي زېرمه کې ثبت شو", Toast.LENGTH_SHORT).show()
                    showNotesWindow()
                } else {
                    Toast.makeText(this, "نوټ خوندي نه شو؛ پخواني نوټونه مو خوندي پاتې دي. بیا هڅه وکړئ.", Toast.LENGTH_LONG).show()
                }
            }
        }
        attachDialogToIme(dialog)
        dialog.setOnDismissListener { refreshKeyboard() }
        dialog.show()
        dialog.window?.setSoftInputMode(
            android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE or
                android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
        )
        titleInput.requestFocus()
    }

    private fun showNoteDetails(note: KeyboardNote) {
        ImeDialogBuilder()
            .setTitle(note.title)
            .setMessage(note.body)
            .setPositiveButton("سمول") { _, _ -> showNoteEditor(note) }
            .setNegativeButton("نور") { _, _ ->
                ImeDialogBuilder()
                    .setTitle("د نوټ نورې چارې")
                    .setItems(arrayOf("له نورو سره شریکول", if (note.pinned) "له مهمو نوټونو ایستل" else "مهم نوټ نښه کول", "نوټ حذفول")) { _, which ->
                        when (which) {
                            0 -> {
                                val shareIntent = Intent(Intent.ACTION_SEND).apply {
                                    type = "text/plain"
                                    putExtra(Intent.EXTRA_SUBJECT, note.title)
                                    putExtra(Intent.EXTRA_TEXT, "${note.title}\n\n${note.body}")
                                }
                                startActivity(Intent.createChooser(shareIntent, "نوټ له چا سره شریک کړئ").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                            }
                            1 -> {
                                val notes = readKeyboardNotes()
                                val index = notes.indexOfFirst { it.id == note.id }
                                if (index >= 0) {
                                    notes[index] = notes[index].copy(pinned = !notes[index].pinned, updatedAt = System.currentTimeMillis())
                                    val saved = writeKeyboardNotes(notes)
                                    Toast.makeText(this, if (saved) "د نوټ نښه بدله شوه" else "بدلون خوندي نه شو", Toast.LENGTH_SHORT).show()
                                    if (saved) showNotesWindow()
                                }
                            }
                            2 -> confirmDeleteNote(note)
                        }
                    }
                    .show()
            }
            .show()
    }

    private fun confirmDeleteNote(note: KeyboardNote) {
        ImeDialogBuilder()
            .setTitle("نوټ حذفول؟")
            .setMessage("«${note.title}» به د موبایل له خوندي شويو نوټونو حذف شي.")
            .setNegativeButton("نه", null)
            .setPositiveButton("هو، حذف یې کړه") { _, _ ->
                val notes = readKeyboardNotes().filterNot { it.id == note.id }
                val deleted = writeKeyboardNotes(notes)
                Toast.makeText(this, if (deleted) "نوټ حذف شو" else "نوټ حذف نه شو؛ زېرمه خوندي پاتې ده", Toast.LENGTH_SHORT).show()
                if (deleted) showNotesWindow()
            }
            .show()
    }

    private fun saveCurrentTextAsPhrase() {
        if (isRestrictedEditorField()) {
            Toast.makeText(this, "په پټنوم او ځانګړو خانو کې د متن خوندي کول بند دي.", Toast.LENGTH_LONG).show()
            return
        }
        val selected = currentInputConnection?.getSelectedText(0)?.toString().orEmpty()
        val clipboard = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
        val clipboardClip = if (clipboard.hasPrimaryClip()) clipboard.primaryClip else null
        val clipboardText = clipboardClip
            ?.takeIf { it.itemCount > 0 && !isSensitiveClipboardClip(it) }
            ?.let { clip ->
                runCatching { clip.getItemAt(0).coerceToText(this).toString() }.getOrDefault("")
            }.orEmpty()
        val phrase = selected.ifBlank { clipboardText }.trim()
        if (phrase.isBlank()) {
            Toast.makeText(this, "لومړی متن انتخاب یا کاپي کړئ", Toast.LENGTH_SHORT).show()
            return
        }
        val prefs = getSharedPreferences("SharafzaiSettings", MODE_PRIVATE)
        val saved = prefs.getStringSet("savedPhrases", emptySet())?.toMutableSet() ?: mutableSetOf()
        saved.add(phrase)
        prefs.edit().putStringSet("savedPhrases", HashSet(saved)).commit()
        Toast.makeText(this, "جمله په شخصي جملو کې وساتل شوه", Toast.LENGTH_SHORT).show()
    }

    // Show phrases inside the keyboard itself; do not open a separate dialog/window.
    private fun showPhraseWindow() {
        quickActionsVisible = false
        emojiPanelVisible = false
        savedTextsPanelVisible = false
        symbolsPanelVisible = false
        settingsPanelVisible = false
        phrasePanelVisible = true
        refreshKeyboard()
    }

    // One discreet overflow key groups phrases, emoji and everyday insertions.
    private fun addQuickActionsPanel(parent: LinearLayout) {
        val heading = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val title = TextView(this).apply {
            text = "د ورځنیو اسانتیاوو پینل"
            textSize = 13f
            gravity = Gravity.CENTER
            setTextColor(Color.rgb(255, 222, 145))
            typeface = Typeface.DEFAULT_BOLD
        }
        heading.addView(title, LinearLayout.LayoutParams(0, dp(30), 1f))
        addSpecial(heading, "×", 0.65f, 30) {
            quickActionsVisible = false
            refreshKeyboard()
        }
        parent.addView(heading, rowParams(32))

        val primary = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        addSpecial(primary, "جملې", 1f, 36) {
            phraseCategory = when (language) { 0 -> 1; 1 -> 2; 2 -> 3; else -> 4 }
            phraseIndex = 0
            quickActionsVisible = false
            phrasePanelVisible = true
            refreshKeyboard()
        }
        addSpecial(primary, "اسلامي", 1f, 36) {
            phraseCategory = 0
            phraseIndex = 0
            quickActionsVisible = false
            phrasePanelVisible = true
            refreshKeyboard()
        }
        addSpecial(primary, "ایموجي", 1f, 36) {
            quickActionsVisible = false
            emojiPanelVisible = true
            emojiCategory = 0
            emojiPage = 0
            refreshKeyboard()
        }
        addSpecial(primary, "نښې", 1f, 36) {
            quickActionsVisible = false
            symbolsPanelVisible = true
            symbolsCategory = 0
            refreshKeyboard()
        }
        parent.addView(primary, rowParams(38))

        fun insertQuickText(value: String) {
            val inserted = runCatching { currentInputConnection?.commitText(value, 1) ?: false }
                .getOrDefault(false)
            if (inserted) {
                quickActionsVisible = false
                refreshKeyboard()
                updateSuggestions()
            }
        }
        val secondary = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        addSpecial(secondary, "📅 نېټه", 1f, 36) {
            val date = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).apply {
                timeZone = java.util.TimeZone.getTimeZone("Asia/Kabul")
            }.format(java.util.Date())
            insertQuickText("📅 $date")
        }
        addSpecial(secondary, "🕒 وخت", 1f, 36) {
            val time = java.text.SimpleDateFormat("HH:mm", java.util.Locale.US).apply {
                timeZone = java.util.TimeZone.getTimeZone("Asia/Kabul")
            }.format(java.util.Date())
            insertQuickText("🕒 $time")
        }
        addSpecial(secondary, "سلام", 1f, 36) {
            insertQuickText(when (language) {
                0 -> "السلام علیکم ورحمة الله وبرکاته"
                1 -> "السَّلَامُ عَلَيْكُمْ وَرَحْمَةُ اللَّهِ وَبَرَكَاتُهُ"
                2 -> "Hello! How are you?"
                else -> "سلام و احترام"
            })
        }
        addSpecial(secondary, "مننه", 1f, 36) {
            insertQuickText(when (language) {
                0 -> "ډېره مننه"
                1 -> "شُكْرًا جَزِيلًا"
                2 -> "Thank you very much"
                else -> "بسیار تشکر"
            })
        }
        parent.addView(secondary, rowParams(38))

        // Extra everyday text helpers, kept inside the same ellipsis menu.
        val tertiary = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        addSpecial(tertiary, "✉️ ایمیل", 1f, 36) {
            val savedEmail = getSharedPreferences("SharafzaiSettings", MODE_PRIVATE)
                .getString("preferredEmail", "").orEmpty()
            insertQuickText(if (savedEmail.isBlank()) "✉️ " else "✉️ $savedEmail")
        }
        addSpecial(tertiary, "📞 ټیلیفون", 1f, 36) { insertQuickText("📞 ") }
        addSpecial(tertiary, "پته", 1f, 36) { insertQuickText("پته: ") }
        addSpecial(tertiary, "نېټه/وخت", 1f, 36) {
            val stamp = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.US).apply {
                timeZone = java.util.TimeZone.getTimeZone("Asia/Kabul")
            }.format(java.util.Date())
            insertQuickText("📅 $stamp")
        }
        parent.addView(tertiary, rowParams(38))

        val settingsRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        addSpecial(settingsRow, "⚙ تنظیمات", 1f, 36) {
            quickActionsVisible = false
            settingsPanelVisible = true
            refreshKeyboard()
        }
        parent.addView(settingsRow, rowParams(38))
    }

    private fun showAddPhraseDialog() {
        val selected = runCatching { currentInputConnection?.getSelectedText(0)?.toString().orEmpty() }.getOrDefault("")
        openKeyboardSettingsTextActivity(
            KeyboardSettingsTextActivity.MODE_PHRASE,
            selected
        )
    }

    private fun showEditPhraseDialog(existingPhrase: String) {
        openKeyboardSettingsTextActivity(
            KeyboardSettingsTextActivity.MODE_PHRASE_EDIT,
            existingPhrase
        )
    }

    // Commit a selected phrase as a completed editor update. Some editors defer
    // repainting text inserted from an IME panel until the next focus/window change.
    // Batch the insertion, finish any composing text, then request an immediate
    // cursor update so the editor can refresh while the keyboard remains open.
    private fun commitSelectedPhrase(phrase: String): Boolean {
        if (isRestrictedEditorField()) return false
        val connection = currentInputConnection ?: return false
        var batchStarted = false
        val committed = try {
            batchStarted = runCatching { connection.beginBatchEdit() }.getOrDefault(false)
            runCatching { connection.commitText(phrase + " ", 1) }.getOrDefault(false)
        } finally {
            if (batchStarted) {
                runCatching { connection.endBatchEdit() }
            }
        }
        if (committed) {
            runCatching { connection.finishComposingText() }
            runCatching {
                connection.requestCursorUpdates(
                    android.view.inputmethod.InputConnection.CURSOR_UPDATE_IMMEDIATE
                )
            }
        }
        return committed
    }

    private fun addPhrasePanel(parent: LinearLayout) {
        val categories = listOf("اسلامي", "پښتو", "عربي", "English", "دري")
        val categoryRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        categories.forEachIndexed { index, label ->
            addSpecial(categoryRow, label, 1f, 28) {
                phraseCategory = index
                phraseIndex = 0
                refreshKeyboard()
            }
        }
        addSpecial(categoryRow, "×", 0.55f, 28) {
            phrasePanelVisible = false
            refreshKeyboard()
        }
        parent.addView(categoryRow, rowParams(30))

        val basePhraseGroups = listOf(
            listOf(
                "بِسْمِ اللَّهِ الرَّحْمَٰنِ الرَّحِيمِ",
                "الْحَمْدُ لِلَّهِ رَبِّ الْعَالَمِينَ",
                "السَّلَامُ عَلَيْكُمْ وَرَحْمَةُ اللَّهِ وَبَرَكَاتُهُ",
                "وَعَلَيْكُمُ السَّلَامُ وَرَحْمَةُ اللَّهِ وَبَرَكَاتُهُ",
                "جَزَاكَ اللَّهُ خَيْرًا وَبَارَكَ اللَّهُ فِيكَ",
                "سُبْحَانَ اللَّهِ وَبِحَمْدِهِ، سُبْحَانَ اللَّهِ الْعَظِيمِ",
                "أَسْتَغْفِرُ اللَّهَ الْعَظِيمَ وَأَتُوبُ إِلَيْهِ",
                "لَا حَوْلَ وَلَا قُوَّةَ إِلَّا بِاللَّهِ الْعَلِيِّ الْعَظِيمِ",
                "اللَّهُمَّ صَلِّ وَسَلِّمْ عَلَى نَبِيِّنَا مُحَمَّدٍ",
                "رَبِّ زِدْنِي عِلْمًا وَارْزُقْنِي فَهْمًا",
                "اللَّهُمَّ اغْفِرْ لِي وَلِوَالِدَيَّ وَلِلْمُؤْمِنِينَ",
                "اللَّهُمَّ اهْدِنَا وَوَفِّقْنَا لِمَا تُحِبُّ وَتَرْضَى",
                "حَسْبُنَا اللَّهُ وَنِعْمَ الْوَكِيلُ",
                "إِنَّ مَعَ الْعُسْرِ يُسْرًا",
                "مَا شَاءَ اللَّهُ، لَا قُوَّةَ إِلَّا بِاللَّهِ",
                "اللَّهُمَّ ارْزُقْنَا عِلْمًا نَافِعًا وَعَمَلًا صَالِحًا",
                "رَبَّنَا تَقَبَّلْ مِنَّا إِنَّكَ أَنْتَ السَّمِيعُ الْعَلِيمُ",
                "اللَّهُمَّ أَعِنِّي عَلَى ذِكْرِكَ وَشُكْرِكَ وَحُسْنِ عِبَادَتِكَ",
                "اللَّهُمَّ إِنِّي أَسْأَلُكَ الْهُدَى وَالتُّقَى وَالْعَفَافَ وَالْغِنَى",
                "اللَّهُمَّ اغْفِرْ لِي ذَنْبِي كُلَّهُ دِقَّهُ وَجِلَّهُ",
                "رَبَّنَا ظَلَمْنَا أَنْفُسَنَا وَإِنْ لَمْ تَغْفِرْ لَنَا وَتَرْحَمْنَا لَنَكُونَنَّ مِنَ الْخَاسِرِينَ",
                "رَبِّ اشْرَحْ لِي صَدْرِي وَيَسِّرْ لِي أَمْرِي",
                "اللَّهُمَّ ارْحَمْنِي وَاهْدِنِي وَارْزُقْنِي",
                "اللَّهُمَّ إِنِّي أَعُوذُ بِكَ مِنْ شَرِّ مَا عَمِلْتُ وَمِنْ شَرِّ مَا لَمْ أَعْمَلْ",
                "اللَّهُمَّ إِنِّي أَعُوذُ بِكَ مِنَ الْكَسَلِ وَالْهَرَمِ وَالْمَأْثَمِ وَالْمَغْرَمِ",
                "اللَّهُمَّ إِنِّي أَسْأَلُكَ رِضَاكَ وَالْجَنَّةَ",
                "اللَّهُمَّ اجْعَلْنِي مِنَ التَّوَّابِينَ وَاجْعَلْنِي مِنَ الْمُتَطَهِّرِينَ",
                "اللَّهُمَّ ثَبِّتْ قَلْبِي عَلَى دِينِكَ",
                "اللَّهُمَّ أَحْسِنْ عَاقِبَتَنَا فِي الْأُمُورِ كُلِّهَا",
                "اللَّهُمَّ إِنِّي أَعُوذُ بِكَ مِنْ زَوَالِ نِعْمَتِكَ",
                "اللَّهُمَّ اجْعَلْ خَيْرَ عُمُرِي آخِرَهُ وَخَيْرَ عَمَلِي خَوَاتِيمَهُ",
                "اللَّهُمَّ بَارِكْ لَنَا فِي أَوْقَاتِنَا وَأَعْمَالِنَا",
                "اللَّهُمَّ أَصْلِحْ لِي دِينِي وَدُنْيَايَ وَآخِرَتِي",
                "اللَّهُمَّ إِنِّي أَسْأَلُكَ قَلْبًا سَلِيمًا وَلِسَانًا صَادِقًا",
                "اللَّهُمَّ اجْعَلْنَا مِنْ أَهْلِ الْقُرْآنِ وَالْعَمَلِ بِهِ",
                "اللَّهُمَّ ارْزُقْنَا حُبَّكَ وَحُبَّ مَنْ يُحِبُّكَ",
                "اللَّهُمَّ اغْفِرْ لِلْمُسْلِمِينَ وَالْمُسْلِمَاتِ",
                "اللَّهُمَّ أَنْتَ السَّلَامُ وَمِنْكَ السَّلَامُ",
                "سُبْحَانَكَ اللَّهُمَّ وَبِحَمْدِكَ، أَشْهَدُ أَنْ لَا إِلَٰهَ إِلَّا أَنْتَ، أَسْتَغْفِرُكَ وَأَتُوبُ إِلَيْكَ",
                "اللَّهُمَّ صَلِّ وَسَلِّمْ وَبَارِكْ عَلَى سَيِّدِنَا مُحَمَّدٍ",
                "اللَّهُمَّ اجْعَلْنَا مِنَ الشَّاكِرِينَ الذَّاكِرِينَ",
                "رَبَّنَا هَبْ لَنَا مِنْ أَزْوَاجِنَا وَذُرِّيَّاتِنَا قُرَّةَ أَعْيُنٍ",
                "اللَّهُمَّ أَدْخِلْنَا الْجَنَّةَ وَأَجِرْنَا مِنَ النَّارِ",
                "اللَّهُمَّ إِنِّي أَسْأَلُكَ الْبِرَّ وَالتَّقْوَى وَمِنَ الْعَمَلِ مَا تَرْضَى",
                "رَبَّنَا لَا تُزِغْ قُلُوبَنَا بَعْدَ إِذْ هَدَيْتَنَا",
                "اللَّهُمَّ اجْعَلْ هَذَا الْبَلَدَ آمِنًا مُطْمَئِنًّا",
                "اللَّهُمَّ احْفَظْ أَهْلَنَا وَأَوْطَانَنَا وَجَمِيعَ الْمُسْلِمِينَ",
                "﴿رَبَّنَا آتِنَا فِي الدُّنْيَا حَسَنَةً وَفِي الْآخِرَةِ حَسَنَةً وَقِنَا عَذَابَ النَّارِ﴾",
                "﴿رَبِّ اغْفِرْ وَارْحَمْ وَأَنْتَ خَيْرُ الرَّاحِمِينَ﴾",
                "﴿رَبَّنَا أَفْرِغْ عَلَيْنَا صَبْرًا وَتَوَفَّنَا مُسْلِمِينَ﴾",
                "﴿رَبِّ هَبْ لِي مِنَ الصَّالِحِينَ﴾",
                "﴿رَبِّ إِنِّي لِمَا أَنْزَلْتَ إِلَيَّ مِنْ خَيْرٍ فَقِيرٌ﴾",
                "﴿رَبَّنَا لَا تُؤَاخِذْنَا إِنْ نَسِينَا أَوْ أَخْطَأْنَا﴾",
                "﴿رَبَّنَا وَلَا تَحْمِلْ عَلَيْنَا إِصْرًا كَمَا حَمَلْتَهُ عَلَى الَّذِينَ مِنْ قَبْلِنَا﴾",
                "﴿رَبَّنَا وَلَا تُحَمِّلْنَا مَا لَا طَاقَةَ لَنَا بِهِ﴾",
                "﴿وَاعْفُ عَنَّا وَاغْفِرْ لَنَا وَارْحَمْنَا﴾",
                "﴿رَبَّنَا تَقَبَّلْ دُعَاءِ﴾",
                "﴿رَبَّنَا اغْفِرْ لِي وَلِوَالِدَيَّ وَلِلْمُؤْمِنِينَ يَوْمَ يَقُومُ الْحِسَابُ﴾",
                "﴿رَبِّ زِدْنِي عِلْمًا﴾",
                "﴿رَبَّنَا هَبْ لَنَا مِنْ لَدُنْكَ رَحْمَةً وَهَيِّئْ لَنَا مِنْ أَمْرِنَا رَشَدًا﴾",
                "﴿رَبَّنَا اصْرِفْ عَنَّا عَذَابَ جَهَنَّمَ﴾",
                "﴿رَبَّنَا آمَنَّا فَاغْفِرْ لَنَا وَارْحَمْنَا وَأَنْتَ خَيْرُ الرَّاحِمِينَ﴾",
                "﴿رَبَّنَا أَتْمِمْ لَنَا نُورَنَا وَاغْفِرْ لَنَا﴾",
                "﴿رَبَّنَا عَلَيْكَ تَوَكَّلْنَا وَإِلَيْكَ أَنَبْنَا وَإِلَيْكَ الْمَصِيرُ﴾",
                "﴿رَبِّ نَجِّنِي مِنَ الْقَوْمِ الظَّالِمِينَ﴾",
                "﴿رَبِّ أَعُوذُ بِكَ مِنْ هَمَزَاتِ الشَّيَاطِينِ﴾",
                "﴿رَبِّ أَعُوذُ بِكَ أَنْ يَحْضُرُونِ﴾",
                "اللَّهُمَّ إِنَّكَ عَفُوٌّ تُحِبُّ الْعَفْوَ فَاعْفُ عَنِّي",
                "اللَّهُمَّ إِنِّي أَسْأَلُكَ الْعَفْوَ وَالْعَافِيَةَ فِي الدُّنْيَا وَالْآخِرَةِ",
                "اللَّهُمَّ اهْدِنِي وَسَدِّدْنِي",
                "اللَّهُمَّ إِنِّي أَسْأَلُكَ الْهُدَى وَالسَّدَادَ",
                "اللَّهُمَّ مُصَرِّفَ الْقُلُوبِ صَرِّفْ قُلُوبَنَا عَلَى طَاعَتِكَ",
                "يَا مُقَلِّبَ الْقُلُوبِ ثَبِّتْ قَلْبِي عَلَى دِينِكَ",
                "اللَّهُمَّ أَصْلِحْ لِي شَأْنِي كُلَّهُ وَلَا تَكِلْنِي إِلَى نَفْسِي طَرْفَةَ عَيْنٍ",
                "اللَّهُمَّ إِنِّي أَعُوذُ بِكَ مِنَ الْهَمِّ وَالْحَزَنِ",
                "اللَّهُمَّ إِنِّي أَعُوذُ بِكَ مِنَ الْعَجْزِ وَالْكَسَلِ",
                "اللَّهُمَّ إِنِّي أَعُوذُ بِكَ مِنَ الْجُبْنِ وَالْبُخْلِ",
                "اللَّهُمَّ إِنِّي أَعُوذُ بِكَ مِنْ غَلَبَةِ الدَّيْنِ وَقَهْرِ الرِّجَالِ",
                "اللَّهُمَّ اكْفِنِي بِحَلَالِكَ عَنْ حَرَامِكَ وَأَغْنِنِي بِفَضْلِكَ عَمَّنْ سِوَاكَ",
                "اللَّهُمَّ بَارِكْ لَنَا فِيمَا رَزَقْتَنَا وَقِنَا عَذَابَ النَّارِ",
                "اللَّهُمَّ إِنِّي أَسْأَلُكَ عِلْمًا نَافِعًا وَرِزْقًا طَيِّبًا وَعَمَلًا مُتَقَبَّلًا",
                "اللَّهُمَّ اجْعَلْنِي لَكَ ذَاكِرًا لَكَ شَاكِرًا لَكَ مُطِيعًا",
                "اللَّهُمَّ أَحْيِنِي مَا كَانَتِ الْحَيَاةُ خَيْرًا لِي وَتَوَفَّنِي إِذَا كَانَتِ الْوَفَاةُ خَيْرًا لِي",
                "اللَّهُمَّ حَاسِبْنِي حِسَابًا يَسِيرًا",
                "اللَّهُمَّ اسْتُرْ عَوْرَاتِنَا وَآمِنْ رَوْعَاتِنَا",
                "اللَّهُمَّ احْفَظْنَا مِنْ بَيْنِ أَيْدِينَا وَمِنْ خَلْفِنَا",
                "اللَّهُمَّ أَجِرْنَا مِنَ النَّارِ",
                "اللَّهُمَّ ارْزُقْنَا حُسْنَ الْخَاتِمَةِ",
                "اللَّهُمَّ اجْعَلْ آخِرَ كَلَامِنَا مِنَ الدُّنْيَا لَا إِلَهَ إِلَّا اللَّهُ",
                "اللَّهُمَّ اغْفِرْ لَنَا وَلِإِخْوَانِنَا الَّذِينَ سَبَقُونَا بِالْإِيمَانِ",
                "اللَّهُمَّ أَلِّفْ بَيْنَ قُلُوبِنَا وَأَصْلِحْ ذَاتَ بَيْنِنَا",
                "اللَّهُمَّ انْصُرِ الْمُسْتَضْعَفِينَ مِنَ الْمُؤْمِنِينَ",
                "اللَّهُمَّ احْفَظْ أَهْلَ الْإِسْلَامِ فِي كُلِّ مَكَانٍ",
                "اللَّهُمَّ أَنْزِلِ السَّكِينَةَ فِي قُلُوبِنَا",
                "اللَّهُمَّ اجْعَلْنَا مِمَّنْ يَسْتَمِعُونَ الْقَوْلَ فَيَتَّبِعُونَ أَحْسَنَهُ",
                "اللَّهُمَّ طَهِّرْ قُلُوبَنَا وَأَصْلِحْ أَعْمَالَنَا",
                "اللَّهُمَّ زَيِّنَّا بِزِينَةِ الْإِيمَانِ",
                "اللَّهُمَّ اجْعَلْنَا هُدَاةً مُهْتَدِينَ",
                "اللَّهُمَّ اجْعَلْنَا مِنْ عِبَادِكَ الصَّالِحِينَ",
                "اللَّهُمَّ ارْزُقْنَا صِدْقَ التَّوَكُّلِ عَلَيْكَ",
                "اللَّهُمَّ لَا تَجْعَلِ الدُّنْيَا أَكْبَرَ هَمِّنَا",
                "اللَّهُمَّ بَلِّغْنَا رَمَضَانَ وَأَعِنَّا فِيهِ عَلَى الصِّيَامِ وَالْقِيَامِ",
                "اللَّهُمَّ تَقَبَّلْ مِنَّا الصِّيَامَ وَالْقِيَامَ وَصَالِحَ الْأَعْمَالِ",
                "اللَّهُمَّ اجْعَلْنَا مِنْ عُتَقَائِكَ مِنَ النَّارِ",
                "اللَّهُمَّ صَلِّ عَلَى مُحَمَّدٍ وَعَلَى آلِ مُحَمَّدٍ",
                "صَلَّى اللَّهُ عَلَيْهِ وَسَلَّمَ",
                "عَلَيْهِ الصَّلَاةُ وَالسَّلَامُ",
                "رَضِيَ اللَّهُ عَنْهُ وَرَحِمَهُ",
                "رَضِيَ اللَّهُ عَنْهُ",
                "رَضِيَ اللَّهُ عَنْهَا",
                "رَضِيَ اللَّهُ عَنْهُمَا",
                "رَضِيَ اللَّهُ عَنْهُمْ",
                "رَضِيَ اللَّهُ عَنْهُنَّ",
                "رَحِمَهُ اللَّهُ",
                "رَحِمَهَا اللَّهُ",
                "رَحِمَهُمَا اللَّهُ",
                "رَحِمَهُمُ اللَّهُ",
                "رَحِمَهُنَّ اللَّهُ",
                "❀ رَضِيَ اللَّهُ عَنْهُ ❀",
                "❀ رَحِمَهُ اللَّهُ ❀",
                "بَارَكَ اللَّهُ فِيكُمْ وَنَفَعَ بِكُمْ",
                "جَعَلَنَا اللَّهُ وَإِيَّاكُمْ مِنْ أَهْلِ الْقُرْآنِ",
                "تَقَبَّلَ اللَّهُ مِنَّا وَمِنْكُمْ صَالِحَ الْأَعْمَالِ",
            ),
            listOf(
                "السلام علیکم، څنګه یاست؟ هیله ده روغ او جوړ به یاست.",
                "وعلیکم السلام ورحمة الله، الحمدلله ښه یم، ستاسو مهرباني ده.",
                "ستاسو له پیغام او نېکو هیلو څخه ډېره مننه.",
                "مننه، خیر اوسی 🌹",
                "تل هسک اوسی 🌟",
                "له مینې او مننې مو پور وړی یم ❤️",
                "زما مطابق څه خدمت وي؟ 🤝",
                "په ډېر درنښت او احترام 🌷",
                "ستاسو له مینې او مهربانۍ څخه د زړه له کومې مننه 💐",
                "الله تعالی دې ستاسو په علم، عمر او روزۍ کې برکت واچوي.",
                "هیله ده دا ورځ مو له خوښیو او بریاوو ډکه تېره شي.",
                "زه به ستاسو غوښتنه په غور وڅېړم او ژر به ځواب درکړم.",
                "ستاسو له ارزښتناکې همکارۍ او مرستې څخه د زړه له کومې مننه.",
                "که مهرباني وکړئ، د موضوع په اړه نور معلومات هم راولېږئ.",
                "الله دې تل روغ، خوشحاله او په خپلو چارو کې بریالی لره.",
                "ستاسو خبرې مې ترلاسه کړې؛ په مناسب وخت کې به یې ځواب کړم.",
                "په درنښت او نېکو هیلو، ستاسو د بریا په هیله.",
                "بښنه غواړم چې ځواب مې لږ وځنډېد؛ له زغم څخه مو مننه.",
                "ان شاء الله، هڅه به وکړو چې دا کار په ښه او منظم ډول بشپړ کړو.",
                "ستاسو د وخت، پاملرنې او همکارۍ قدر کوم.",
                "که کومه بله پوښتنه لرئ، په خوښۍ سره یې ځوابوم.",
                "الله مو مل شه، په امان او د بریاوو په هیله."
            ),
            listOf(
                "Hello! I hope you are doing well and staying healthy.",
                "Thank you very much for your message and kind wishes.",
                "Thank you — I am truly grateful for your kindness. 🌹",
                "With sincere respect and appreciation. 🤝",
                "Always wishing you success and happiness. 🌟",
                "How may I be of service to you? 💐",
                "May Allah bless you with success, good health, and happiness.",
                "I have received your message and will reply as soon as possible.",
                "Please let me know if you need any further information.",
                "I sincerely appreciate your time, support, and cooperation.",
                "I hope everything is going well for you and your family.",
                "May your day be filled with peace, kindness, and success.",
                "I will review the matter carefully and get back to you soon.",
                "Thank you for your patience and understanding.",
                "Please accept my sincere apologies for the delayed response.",
                "I wish you continued success in your studies and professional work.",
                "It was a pleasure communicating with you. Best wishes!",
                "If you have any questions, please feel free to contact me.",
                "May Allah guide us to what is right and beneficial.",
                "Kind regards, and wishing you all the best."
            ),
            listOf(
                "سلام، امیدوارم صحت‌مند و خوشحال باشید.",
                "از پیام و مهربانی شما بسیار سپاسگزارم.",
                "از محبت و مهربانی شما صمیمانه سپاسگزارم. 🌹",
                "همیشه سربلند و موفق باشید. 🌟",
                "با عشق و سپاس، خود را مدیون محبت شما می‌دانم. ❤️",
                "اگر خدمتی از من ساخته است، بفرمایید. 🤝",
                "با نهایت احترام و ارادت. 🌷",
                "خداوند به علم، عمر و روزی شما برکت نصیب کند.",
                "پیام شما را دریافت کردم و به زودی پاسخ خواهم داد.",
                "لطفاً اگر معلومات بیشتری لازم است، برایم ارسال کنید.",
                "از همکاری و پشتیبانی ارزشمند شما صمیمانه تشکر می‌کنم.",
                "امیدوارم روز خوبی داشته باشید و کارهایتان به خوبی پیش برود.",
                "خداوند شما و خانواده‌تان را همیشه سلامت و کامیاب نگهدارد.",
                "موضوع را با دقت بررسی می‌کنم و نتیجه را با شما شریک می‌سازم.",
                "از صبر، حوصله و درک شما بسیار ممنونم.",
                "اگر پرسش دیگری دارید، با خوشحالی پاسخ می‌دهم.",
                "با احترام و آرزوی موفقیت‌های بیشتر برای شما.",
                "ببخشید که پاسخ من کمی به تأخیر افتاد.",
                "امیدوارم همکاری ما سودمند و نتیجه‌بخش باشد.",
                "در پناه خداوند باشید و روزگار خوشی داشته باشید.",
                "برای شما سلامتی، آرامش و موفقیت آرزو می‌کنم."
            )
        )
        val phraseGroups = listOf(
            basePhraseGroups[0],
            basePhraseGroups[1] + listOf(
                "السلام علیکم ورحمة الله وبرکاته، هیله ده روغ او جوړ یاست.",
                "وعلیکم السلام ورحمة الله وبرکاته، الحمدلله ښه یم.",
                "ستاسو له پیغام څخه ډېره مننه.",
                "مهرباني وکړئ، لږ نور وضاحت راکړئ.",
                "ستاسو ځواب ته په تمه یم.",
                "زه به موضوع په دقت وڅېړم.",
                "ستاسو خبره مې ترلاسه کړه.",
                "اوس مهال بوخت یم، وروسته به ځواب درکړم.",
                "مهرباني وکړئ دا سند راته راولېږئ.",
                "دا فایل مې ترلاسه کړ، مننه.",
                "ستاسو له همکارۍ څخه مننه.",
                "هیله ده ورځ مو په خیر تېره شي.",
                "الله تعالی مو مل شه.",
                "که اړتیا وي، زه حاضر یم مرسته وکړم.",
                "مهرباني وکړئ زما اړیکه خوندي کړئ.",
                "زه به ژر بېرته اړیکه ونیسم.",
                "ستاسو غوښتنه ومنل شوه.",
                "دا موضوع لا تر څېړنې لاندې ده.",
                "مهرباني وکړئ لږ انتظار وکړئ.",
                "ستاسو د وخت او پاملرنې مننه.",
                "زه له تاسو سره موافق یم.",
                "په دې اړه به وروسته خبرې وکړو.",
                "دا معلومات ډېر ګټور وو.",
                "مهرباني وکړئ خپل نظر شریک کړئ.",
                "ستاسو د بریا په هیله.",
                "الله تعالی دې چارې اسانه کړي.",
                "زه اوس په لاره کې یم.",
                "مهرباني وکړئ ځای او وخت راته وښایئ.",
                "زه به د غونډې وخت درته تایید کړم.",
                "ستاسو پیغام مې اړوند کس ته ولېږه.",
                "که کومه پوښتنه لرئ، راته ولیکئ.",
                "بښنه غواړم، ځواب مې وځنډېد.",
                "له صبر او زغم څخه مو مننه.",
                "په درنښت او نېکو هیلو."
            ),
            listOf(
                "السَّلَامُ عَلَيْكُمْ، كَيْفَ حَالُكُمْ؟",
                "وَعَلَيْكُمُ السَّلَامُ وَرَحْمَةُ اللَّهِ وَبَرَكَاتُهُ.",
                "أَنَا بِخَيْرٍ، وَالْحَمْدُ لِلَّهِ.",
                "شُكْرًا جَزِيلًا لَكُمْ عَلَى رِسَالَتِكُمْ.",
                "أَرْجُو إِرْسَالَ مَزِيدٍ مِنَ التَّفَاصِيلِ.",
                "سَأُرَاجِعُ الْمَوْضُوعَ بِعِنَايَةٍ.",
                "وَصَلَتْنِي رِسَالَتُكُمْ، شُكْرًا.",
                "أَنَا مَشْغُولٌ حَالِيًّا، وَسَأَرُدُّ عَلَيْكُمْ لَاحِقًا.",
                "مِنْ فَضْلِكُمْ، أَرْسِلُوا الْمِلَفَّ.",
                "تَمَّ اسْتِلَامُ الْمِلَفِّ، شُكْرًا.",
                "أُقَدِّرُ تَعَاوُنَكُمْ وَدَعْمَكُمْ.",
                "أَتَمَنَّى لَكُمْ يَوْمًا سَعِيدًا.",
                "فِي أَمَانِ اللَّهِ وَحِفْظِهِ.",
                "يَسُرُّنِي أَنْ أُسَاعِدَكُمْ عِنْدَ الْحَاجَةِ.",
                "يُرْجَى حِفْظُ رَقْمِ التَّوَاصُلِ.",
                "سَأَتَوَاصَلُ مَعَكُمْ قَرِيبًا.",
                "تَمَّ قَبُولُ طَلَبِكُمْ.",
                "الْمَوْضُوعُ مَا زَالَ قَيْدَ الْمُرَاجَعَةِ.",
                "يُرْجَى الِانْتِظَارُ قَلِيلًا.",
                "شُكْرًا لَوَقْتِكُمْ وَاهْتِمَامِكُمْ.",
                "أُوَافِقُكُمْ فِي هَذَا الرَّأْيِ.",
                "سَنُنَاقِشُ هَذَا الْأَمْرَ لَاحِقًا.",
                "هَذِهِ الْمَعْلُومَاتُ مُفِيدَةٌ جِدًّا.",
                "يُرْجَى مُشَارَكَةُ رَأْيِكُمْ.",
                "مَعَ أَطْيَبِ التَّمَنِّيَاتِ بِالنَّجَاحِ.",
                "بَارَكَ اللَّهُ فِي أَعْمَالِكُمْ.",
                "أَنَا فِي الطَّرِيقِ الْآنَ.",
                "مِنْ فَضْلِكُمْ، حَدِّدُوا الْمَكَانَ وَالزَّمَانَ.",
                "سَأُؤَكِّدُ لَكُمْ مَوْعِدَ الِاجْتِمَاعِ.",
                "أَرْسَلْتُ رِسَالَتَكُمْ إِلَى الشَّخْصِ الْمَعْنِيِّ.",
                "إِنْ كَانَ لَدَيْكُمْ أَيُّ سُؤَالٍ فَأَرْسِلُوهُ.",
                "أَعْتَذِرُ عَنْ تَأَخُّرِ الرَّدِّ.",
                "شُكْرًا لَكُمْ عَلَى صَبْرِكُمْ.",
                "أَتَمَنَّى لَكُمُ الصِّحَّةَ وَالسَّلَامَةَ.",
                "يَسْعَدُنِي التَّعَاوُنُ مَعَكُمْ.",
                "سَأُرْسِلُ الْمَعْلُومَاتِ فِي أَقْرَبِ وَقْتٍ.",
                "هَلْ يُنَاسِبُكُمُ هَذَا الْمَوْعِدُ؟",
                "نَعَمْ، هَذَا الْوَقْتُ مُنَاسِبٌ.",
                "عَفْوًا، لَمْ أَفْهَمِ النُّقْطَةَ الْأَخِيرَةَ.",
                "هَلْ يُمْكِنُكُمْ إِعَادَةُ إِرْسَالِ الرِّسَالَةِ؟",
                "أَرْجُو تَأْكِيدَ الِاسْتِلَامِ.",
                "تَمَّ إِنْجَازُ الْمَهَمَّةِ بِحَمْدِ اللَّهِ.",
                "سَأُوَافِيكُمْ بِالنَّتِيجَةِ بَعْدَ الْمُرَاجَعَةِ.",
                "الْأَمْرُ وَاضِحٌ، شُكْرًا لِلتَّوْضِيحِ.",
                "لَا مُشْكِلَةَ، تَفَضَّلُوا.",
                "أَرْجُو لَكُمُ التَّوْفِيقَ وَالسَّدَادَ.",
                "مَعَ خَالِصِ الِاحْتِرَامِ وَالتَّقْدِيرِ.",
                "إِلَى اللِّقَاءِ، فِي أَمَانِ اللَّهِ.",
                "أَرْجُو إِفَادَتِي بِالْوَقْتِ الْمُنَاسِبِ.",
                "شَكَرَ اللَّهُ سَعْيَكُمْ وَبَارَكَ فِيكُمْ."
            ),
            basePhraseGroups[2] + listOf(
                "Hello! I hope you are doing well.",
                "Thank you very much for your message.",
                "Could you please provide more details?",
                "I will review this matter carefully.",
                "I have received your message.",
                "I am busy at the moment and will reply later.",
                "Please send me the document.",
                "I have received the file. Thank you.",
                "I appreciate your cooperation and support.",
                "Have a wonderful day.",
                "May God bless you and your family.",
                "I am happy to help whenever needed.",
                "Please save my contact information.",
                "I will get back to you shortly.",
                "Your request has been received.",
                "This matter is still under review.",
                "Please wait a moment.",
                "Thank you for your time and attention.",
                "I agree with your point.",
                "We can discuss this matter later.",
                "This information is very helpful.",
                "Please share your opinion.",
                "Wishing you success and happiness.",
                "I am on my way now.",
                "Please let me know the location and time.",
                "I will confirm the meeting time.",
                "I have forwarded your message.",
                "Feel free to contact me if you have questions.",
                "Sorry for the delayed response.",
                "Thank you for your patience.",
                "That sounds good to me.",
                "Could you please call me when available?",
                "I will send the details as soon as possible.",
                "Best regards and sincere wishes."
            ),
            basePhraseGroups[3] + listOf(
                "سلام، امیدوارم صحت‌مند و خوشحال باشید.",
                "از پیام شما بسیار تشکر.",
                "لطفاً معلومات بیشتری ارائه کنید.",
                "این موضوع را با دقت بررسی می‌کنم.",
                "پیام شما را دریافت کردم.",
                "فعلاً مصروف هستم، بعداً پاسخ می‌دهم.",
                "لطفاً سند را برایم بفرستید.",
                "فایل را دریافت کردم، تشکر.",
                "از همکاری و پشتیبانی شما سپاسگزارم.",
                "روز خوش و پربرکتی داشته باشید.",
                "خداوند شما و خانواده‌تان را حفظ کند.",
                "در صورت نیاز، خوشحال می‌شوم کمک کنم.",
                "لطفاً شماره تماس مرا ذخیره کنید.",
                "به زودی دوباره تماس می‌گیرم.",
                "درخواست شما دریافت شد.",
                "این موضوع هنوز زیر بررسی است.",
                "لطفاً کمی انتظار کنید.",
                "از وقت و توجه شما تشکر.",
                "با نظر شما موافق هستم.",
                "در این مورد بعداً صحبت می‌کنیم.",
                "این معلومات بسیار مفید است.",
                "لطفاً نظر خود را شریک سازید.",
                "برای شما موفقیت آرزو می‌کنم.",
                "من اکنون در راه هستم.",
                "لطفاً مکان و زمان را برایم مشخص کنید.",
                "زمان جلسه را برای شما تأیید می‌کنم.",
                "پیام شما را به شخص مربوط فرستادم.",
                "اگر پرسشی دارید، لطفاً بنویسید.",
                "ببخشید که پاسخ من به تأخیر افتاد.",
                "از صبر و حوصله شما تشکر.",
                "این پیشنهاد برایم مناسب است.",
                "لطفاً در فرصت مناسب با من تماس بگیرید.",
                "جزئیات را هرچه زودتر می‌فرستم.",
                "با احترام و آرزوی بهترین‌ها."
            )
        )
        val phrases = phraseGroups[phraseCategory.coerceIn(0, 4)]

        val scroll = ScrollView(this).apply {
            isFillViewport = true
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
        }
        val phraseList = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(3), 0, dp(4))
        }
        if (phrases.isEmpty()) {
            val empty = TextView(this).apply {
                text = "تر اوسه په دې برخه کې جمله نشته."
                textSize = 12f
                gravity = Gravity.CENTER
                setTextColor(Color.BLACK)
                setPadding(dp(8), dp(12), dp(8), dp(12))
            }
            phraseList.addView(empty, rowParams(48))
        } else {
            phrases.forEachIndexed { index, phrase ->
                val item = TextView(this).apply {
                    text = phrase
                    contentDescription = phrase
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
                    textSize = 13f
                    gravity = Gravity.CENTER_VERTICAL
                    maxLines = 3
                    ellipsize = android.text.TextUtils.TruncateAt.END
                    setPadding(dp(10), dp(7), dp(10), dp(7))
                    setTextColor(Color.BLACK)
                    // Bright phrase cards keep black text readable across every keyboard theme.
                    background = roundedBackground(
                        if (index % 2 == 0) Color.WHITE else Color.rgb(248, 250, 252),
                        dp(7)
                    )
                    setOnClickListener {
                        val inserted = commitSelectedPhrase(phrase)
                        if (inserted) {
                            phrasePanelVisible = false
                            // Let the host editor process the committed text before
                            // replacing the IME panel; rebuilding the input view in
                            // the same click callback can delay the editor repaint.
                            handler.post {
                                refreshKeyboard()
                                updateSuggestions()
                            }
                        } else {
                            Toast.makeText(this@KeyboardService, "جمله داخل متن کې نه شوه زیاتېدای", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
                val itemParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = dp(4)
                }
                phraseList.addView(item, itemParams)
            }
        }
        scroll.addView(phraseList)
        parent.addView(
            scroll,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        )
    }

    private val handler = Handler(Looper.getMainLooper())

    private fun commitKeyTap(spec: KeySpec, frame: View) {
        val inputType = currentInputEditorInfo?.inputType
            ?: android.text.InputType.TYPE_CLASS_TEXT
        val inputClass = inputType and android.text.InputType.TYPE_MASK_CLASS
        val variation = inputType and android.text.InputType.TYPE_MASK_VARIATION
        val isSensitiveOrAddressField = inputClass == android.text.InputType.TYPE_CLASS_TEXT &&
            variation in setOf(
                android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD,
                android.text.InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
                android.text.InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD,
                android.text.InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
                android.text.InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS,
                android.text.InputType.TYPE_TEXT_VARIATION_URI
            )
        val shouldAutoCapitalize = language == 2 &&
            inputClass == android.text.InputType.TYPE_CLASS_TEXT &&
            !isSensitiveOrAddressField &&
            !isRestrictedEditorField()
        // Read nearby editor text only when English sentence capitalization actually needs it.
        val sentenceStart = if (shouldAutoCapitalize && !caps && !shifted) {
            val before = currentInputConnection?.getTextBeforeCursor(30, 0)?.toString().orEmpty()
            val previous = before.trimEnd().lastOrNull()
            before.isBlank() || previous == null ||
                previous in listOf('.', '?', '!', '؟', '\n')
        } else false
        val output = when {
            shifted && spec.shifted.isNotEmpty() -> spec.shifted
            shouldAutoCapitalize && (caps || shifted || sentenceStart) -> spec.normal.uppercase()
            else -> spec.normal
        }
        // Replacing the IME input view after a language switch can briefly leave
        // Android's InputConnection unavailable on some devices. Retry only when
        // the immediate commit was not accepted, so characters are never duplicated.
        val connection = currentInputConnection
        val committed = connection != null &&
            runCatching { connection.commitText(output, 1) }.getOrDefault(false)
        if (!committed) {
            handler.postDelayed({
                val retryConnection = currentInputConnection
                if (retryConnection != null) {
                    runCatching { retryConnection.commitText(output, 1) }
                    updateSuggestions()
                }
            }, 80L)
        }
        if (hapticEnabled) frame.performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP)
        if (keySpeechEnabled && output.any { it.isLetter() } && !isSensitiveOrAddressField && !isRestrictedEditorField()) {
            speakKeyCharacter(output)
        }
        if (soundEnabled) {
            (getSystemService(Context.AUDIO_SERVICE) as android.media.AudioManager)
                .playSoundEffect(android.media.AudioManager.FX_KEYPRESS_STANDARD)
        }
        if (shifted && !caps) {
            shifted = false
            lastShiftTapAt = 0L
            refreshKeyboard()
        }
        updateSuggestions()
    }

    private var alternatePopupWindow: PopupWindow? = null

    private fun dismissAlternatePopup() {
        alternatePopupWindow?.dismiss()
        alternatePopupWindow = null
    }

    private fun showAlternatePopup(anchor: View, alternate: String) {
        dismissAlternatePopup()
        val preview = TextView(this).apply {
            text = alternate
            textSize = 27f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setTextColor(Color.BLACK)
            setPadding(dp(5), dp(3), dp(5), dp(3))
            background = GradientDrawable().apply {
                setColor(Color.WHITE)
                cornerRadius = dp(12).toFloat()
                setStroke(dp(2), Color.rgb(35, 45, 60))
            }
            elevation = dp(8).toFloat()
        }
        val popup = PopupWindow(preview, dp(50), dp(50), false).apply {
            isOutsideTouchable = false
            elevation = dp(8).toFloat()
        }
        alternatePopupWindow = popup
        popup.setOnDismissListener {
            if (alternatePopupWindow === popup) alternatePopupWindow = null
        }
        // PopupWindow.showAtLocation expects coordinates in the IME window,
        // not absolute screen coordinates. Using getLocationOnScreen here adds
        // the IME window's vertical offset a second time on some Vivo devices,
        // which makes the selected-key preview appear below the pressed key.
        // Use window-relative coordinates and place the preview above the key.
        val location = IntArray(2)
        anchor.getLocationInWindow(location)
        val popupSize = dp(42)
        val x = (location[0] + (anchor.width - popupSize) / 2).coerceAtLeast(0)
        val y = (location[1] - popupSize - dp(6)).coerceAtLeast(dp(4))
        popup.showAtLocation(anchor, Gravity.TOP or Gravity.START, x, y)
    }

    private fun addGlidePath(path: MutableList<String>, value: String) {
        if (path.lastOrNull() != value) path.add(value)
    }

    private fun findGlideKey(rawX: Float, rawY: Float): GlideKey? {
        val location = IntArray(2)
        var nearest: GlideKey? = null
        var nearestDistance = Double.MAX_VALUE
        glideKeys.forEach { key ->
            if (key.view.width <= 0 || key.view.height <= 0) return@forEach
            key.view.getLocationOnScreen(location)
            val centerX = location[0] + key.view.width / 2f
            val centerY = location[1] + key.view.height / 2f
            val distance = kotlin.math.hypot(
                (rawX - centerX).toDouble(),
                (rawY - centerY).toDouble()
            )
            if (distance < nearestDistance) {
                nearestDistance = distance
                nearest = key
            }
        }
        return nearest?.takeIf {
            val hitRadius = maxOf(
                dp(48).toDouble(),
                maxOf(it.view.width, it.view.height) * 0.72
            )
            nearestDistance <= hitRadius
        }
    }

    // Sample points between motion events so a quick swipe does not skip
    // intermediate keys when Android coalesces touch movement callbacks.
    private fun addGlideSegment(
        path: MutableList<String>,
        fromX: Float,
        fromY: Float,
        toX: Float,
        toY: Float
    ) {
        val distance = kotlin.math.hypot(
            (toX - fromX).toDouble(),
            (toY - fromY).toDouble()
        )
        val stepSize = dp(18).coerceAtLeast(1)
        val steps = kotlin.math.ceil(distance / stepSize).toInt().coerceIn(1, 24)
        for (step in 1..steps) {
            val fraction = step.toFloat() / steps
            val x = fromX + (toX - fromX) * fraction
            val y = fromY + (toY - fromY) * fraction
            findGlideKey(x, y)?.let { addGlidePath(path, it.value) }
        }
    }

    private fun predictGlideWord(path: List<String>): String? {
        val typedPath = path.joinToString("").lowercase()
        if (typedPath.length < 3) return null
        val personalWords = getSharedPreferences("SharafzaiSettings", MODE_PRIVATE)
            .getStringSet("personalWords_$language", emptySet()).orEmpty()
        val candidates = (offlineWordsFor(language) + personalWords)
            .distinct()
            .filter { it.length >= 3 }
        val ranked = candidates.map { word ->
            word to glideEditDistance(typedPath, word.lowercase())
        }.sortedWith(compareBy<Pair<String, Int>> { it.second }.thenBy { kotlin.math.abs(it.first.length - typedPath.length) })
        val best = ranked.firstOrNull() ?: return null
        val maxDistance = maxOf(1, typedPath.length / 5)
        if (best.second > maxDistance) return null
        if (ranked.size > 1 && ranked[1].second == best.second &&
            kotlin.math.abs(ranked[1].first.length - typedPath.length) ==
            kotlin.math.abs(best.first.length - typedPath.length)) return null
        return best.first
    }

    private fun glideEditDistance(a: String, b: String): Int {
        var previous = IntArray(b.length + 1) { it }
        for (i in a.indices) {
            val current = IntArray(b.length + 1)
            current[0] = i + 1
            for (j in b.indices) {
                val cost = if (a[i] == b[j]) 0 else 1
                current[j + 1] = minOf(
                    current[j] + 1,
                    previous[j + 1] + 1,
                    previous[j] + cost
                )
            }
            previous = current
        }
        return previous[b.length]
    }

    private fun animateKeyPress(view: View, pressed: Boolean) {
        // Keys remain completely stationary; the separate preview popup provides
        // the visual feedback above the pressed key without a ripple or key movement.
        view.animate().cancel()
        view.stateListAnimator = null
        view.translationY = 0f
        view.translationZ = 0f
        view.scaleX = 1f
        view.scaleY = 1f
        view.elevation = dp(3).toFloat()
    }

    private fun addKeyRow(
        parent: LinearLayout,
        keys: List<KeySpec>,
        height: Int
    ) {
        val actualHeight = (height * listOf(0.78f, 0.90f, 1.0f, 1.10f, 1.22f)[keySizeLevel]).toInt()
        // Allow pressed keys to rise above the row instead of being clipped at its top.
        parent.clipChildren = false
        parent.clipToPadding = false
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            clipChildren = false
            clipToPadding = false
        }

        keys.forEachIndexed { index, spec ->

            val frame = FrameLayout(this).apply {
                // Use only the explicit lift animation; disable Android's default pressed animator.
                stateListAnimator = null
            }

            val value = when {
                shifted && spec.shifted.isNotEmpty() ->
                    spec.shifted

                language == 2 && (caps || shifted) ->
                    spec.normal.uppercase()

                else -> spec.normal
            }

            val mainText = TextView(this).apply {
                text = if (value == spec.normal && spec.display.isNotEmpty()) spec.display else value
                textSize = if (keys.size >= 12) 17f else 20f
                typeface = when (fontStyleIndex) {
                    1 -> Typeface.create("serif", Typeface.BOLD)
                    2 -> Typeface.create("monospace", Typeface.BOLD)
                    else -> Typeface.DEFAULT_BOLD
                }
                setTextColor(if (themeIndex == 1) Color.WHITE else Color.rgb(35, 42, 52))
                gravity = Gravity.CENTER
            }

            frame.addView(
                mainText,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                )
            )

            val longPressOutput = when {
                spec.longPress.isNotEmpty() -> spec.longPress
                spec.shifted.isNotEmpty() -> spec.shifted
                language == 2 && spec.normal.any { it.isLetter() } -> spec.normal.uppercase()
                else -> ""
            }

            if (longPressOutput.isNotEmpty()) {
                val hint = TextView(this).apply {
                    text = longPressOutput
                    textSize = 9f
                    setTextColor(Color.BLACK)
                    typeface = Typeface.DEFAULT_BOLD
                    setShadowLayer(dp(1).toFloat(), 0f, dp(1).toFloat(), Color.WHITE)
                    gravity = Gravity.CENTER
                    setPadding(0, 0, 0, 0)
                    // Alternate glyph is a clean, transparent hint above the key.
                    background = null
                }

                frame.addView(
                    hint,
                    FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.WRAP_CONTENT,
                        FrameLayout.LayoutParams.WRAP_CONTENT,
                        Gravity.TOP or Gravity.END
                    ).apply {
                        topMargin = dp(3)
                        rightMargin = dp(4)
                    }
                )
            }

            frame.background = roundedBackground(
                theme.keyColors[index % theme.keyColors.size],
                dp(13)
            )
            frame.elevation = dp(3).toFloat()

            if (spec.normal.length == 1 && spec.normal[0].isLetter()) {
                // Expose every letter as a real TalkBack-focusable/clickable key.
                // Accessibility activation uses the same safe insertion and optional
                // spoken-letter path as a normal finger tap.
                frame.contentDescription = if (language == 2) {
                    "Letter $value"
                } else {
                    "حرف $value"
                }
                frame.isFocusable = true
                frame.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
                frame.setOnClickListener { commitKeyTap(spec, frame) }
                glideKeys.add(GlideKey(frame, spec.normal))
                var downRawX = 0f
                var downRawY = 0f
                var lastPathRawX = 0f
                var lastPathRawY = 0f
                var glideStarted = false
                var longPressHandled = false
                var pendingLongPressOutput = ""
                val path = mutableListOf<String>()
                val longPressTask = Runnable {
                    if (!glideStarted && longPressOutput.isNotEmpty()) {
                        // Preview the alternate while held; insert it only when the finger is released.
                        pendingLongPressOutput = longPressOutput
                        if (keyPreviewEnabled) showAlternatePopup(frame, longPressOutput)
                        longPressHandled = true
                    }
                }

                frame.setOnTouchListener { pressedView, event ->
                    when (event.actionMasked) {
                        MotionEvent.ACTION_DOWN -> {
                            animateKeyPress(pressedView, true)
                            downRawX = event.rawX
                            downRawY = event.rawY
                            lastPathRawX = event.rawX
                            lastPathRawY = event.rawY
                            if (keyPreviewEnabled) showAlternatePopup(frame, value)
                            glideStarted = false
                            longPressHandled = false
                            pendingLongPressOutput = ""
                            path.clear()
                            path.add(spec.normal)
                            handler.postDelayed(longPressTask, android.view.ViewConfiguration.getLongPressTimeout().toLong())
                            true
                        }
                        MotionEvent.ACTION_MOVE -> {
                            val moved = kotlin.math.hypot(
                                (event.rawX - downRawX).toDouble(),
                                (event.rawY - downRawY).toDouble()
                            )
                            if (moved > dp(10)) {
                                handler.removeCallbacks(longPressTask)
                                dismissAlternatePopup()
                            }
                            if (moved > dp(17)) glideStarted = true
                            if (glideStarted && !longPressHandled) {
                                addGlideSegment(
                                    path,
                                    lastPathRawX,
                                    lastPathRawY,
                                    event.rawX,
                                    event.rawY
                                )
                                lastPathRawX = event.rawX
                                lastPathRawY = event.rawY
                            }
                            true
                        }
                        MotionEvent.ACTION_UP -> {
                            animateKeyPress(pressedView, false)
                            handler.removeCallbacks(longPressTask)
                            dismissAlternatePopup()
                            if (longPressHandled) {
                                if (pendingLongPressOutput.isNotEmpty()) {
                                    currentInputConnection?.commitText(pendingLongPressOutput, 1)
                                    pendingLongPressOutput = ""
                                    updateSuggestions()
                                }
                                true
                            } else if (glideStarted && path.size >= 2) {
                                addGlideSegment(
                                    path,
                                    lastPathRawX,
                                    lastPathRawY,
                                    event.rawX,
                                    event.rawY
                                )
                                val candidate = predictGlideWord(path)
                                val output = candidate ?: path.joinToString("")
                                currentInputConnection?.commitText(output, 1)
                                updateSuggestions()
                                true
                            } else {
                                // Route touch activation through performClick so Android
                                // emits the same accessibility click event used by TalkBack.
                                pressedView.performClick()
                                true
                            }
                        }
                        MotionEvent.ACTION_CANCEL -> {
                            animateKeyPress(pressedView, false)
                            handler.removeCallbacks(longPressTask)
                            dismissAlternatePopup()
                            true
                        }
                        else -> true
                    }
                }
            } else {
                var alternatePending = ""
                var alternateLongPress = false
                val alternateTask = Runnable {
                    if (longPressOutput.isNotEmpty()) {
                        alternatePending = longPressOutput
                        alternateLongPress = true
                        if (keyPreviewEnabled) showAlternatePopup(frame, longPressOutput)
                    }
                }
                var alternateDownX = 0f
                var alternateDownY = 0f
                frame.setOnTouchListener { pressedView, event ->
                    when (event.actionMasked) {
                        MotionEvent.ACTION_DOWN -> {
                            animateKeyPress(pressedView, true)
                            alternateDownX = event.rawX
                            alternateDownY = event.rawY
                            if (keyPreviewEnabled) showAlternatePopup(frame, value)
                            alternatePending = ""
                            alternateLongPress = false
                            handler.postDelayed(
                                alternateTask,
                                android.view.ViewConfiguration.getLongPressTimeout().toLong()
                            )
                            true
                        }
                        MotionEvent.ACTION_MOVE -> {
                            val moved = kotlin.math.hypot(
                                (event.rawX - alternateDownX).toDouble(),
                                (event.rawY - alternateDownY).toDouble()
                            )
                            if (moved > dp(12)) handler.removeCallbacks(alternateTask)
                            true
                        }
                        MotionEvent.ACTION_UP -> {
                            animateKeyPress(pressedView, false)
                            handler.removeCallbacks(alternateTask)
                            dismissAlternatePopup()
                            if (alternateLongPress && alternatePending.isNotEmpty()) {
                                currentInputConnection?.commitText(alternatePending, 1)
                                if (keySpeechEnabled && alternatePending.any { it.isLetter() } && !isRestrictedEditorField()) {
                                    speakKeyCharacter(alternatePending)
                                }
                                updateSuggestions()
                            } else {
                                commitKeyTap(spec, frame)
                            }
                            alternatePending = ""
                            true
                        }
                        MotionEvent.ACTION_CANCEL -> {
                            animateKeyPress(pressedView, false)
                            handler.removeCallbacks(alternateTask)
                            dismissAlternatePopup()
                            alternatePending = ""
                            alternateLongPress = false
                            true
                        }
                        else -> true
                    }
                }
            }

            val params = LinearLayout.LayoutParams(
                0,
                dp(actualHeight),
                1f
            )

            params.setMargins(
                dp(1),
                dp(2),
                dp(1),
                dp(2)
            )

            row.addView(frame, params)
        }

        parent.addView(row, rowParams(actualHeight + 3))
    }

    private fun performKeyFeedback(view: View) {
        if (hapticEnabled) view.performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP)
        if (soundEnabled) {
            (getSystemService(Context.AUDIO_SERVICE) as android.media.AudioManager)
                .playSoundEffect(android.media.AudioManager.FX_KEYPRESS_STANDARD)
        }
    }

    private fun addSpecial(
        parent: LinearLayout,
        label: String,
        weight: Float,
        height: Int,
        action: () -> Unit
    ) {
        val keyHeightScale = listOf(0.78f, 0.90f, 1.0f, 1.10f, 1.22f)[keySizeLevel]
        // Special keys follow the same vertical size preference as letter keys.
        parent.clipChildren = false
        parent.clipToPadding = false
        var clippingAncestor = parent.parent
        while (clippingAncestor is android.view.ViewGroup) {
            clippingAncestor.clipChildren = false
            clippingAncestor.clipToPadding = false
            clippingAncestor = clippingAncestor.parent
        }
        val button = Button(this).apply {
            scaleY = keyHeightScale
            stateListAnimator = null
            text = label
            // Keep compact symbol/harakat tabs discoverable to screen readers and UI tests.
            contentDescription = label
            if (label == "123") contentDescription = "Numbers, harakat and symbols"
            if (label == "😀") contentDescription = "Emoji and Islamic emoji"
            if (label == "فاصله" || label == "SUNDUS") contentDescription = "Space"
            if (label == "ABC") contentDescription = "Return to letters"
            if (label == "کش") contentDescription = "Insert tatweel — کشیده توری زیاتول"
            textSize = if (label == "⌫") 18f else 12f
            if (label == "⌫") {
                contentDescription = "Backspace - د مخکني توري پاکول"
                typeface = Typeface.DEFAULT_BOLD
            }
            isAllCaps = false
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(if (themeIndex == 0 || themeIndex == 1) Color.WHITE else Color.rgb(45, 52, 62))
            minimumWidth = 0
            minimumHeight = 0
            setPadding(0, 0, 0, 0)
            background = if (label.contains("SUNDUS") || label == "سندس") {
                GradientDrawable(
                    GradientDrawable.Orientation.LEFT_RIGHT,
                    intArrayOf(Color.rgb(3, 47, 91), Color.rgb(2, 101, 132), Color.rgb(3, 47, 91))
                ).apply {
                    cornerRadius = dp(12).toFloat()
                    setStroke(dp(2), Color.rgb(226, 181, 67))
                }
            } else roundedBackground(theme.special, dp(12))
            if (label.contains("SUNDUS") || label == "سندس") {
                setTextColor(Color.rgb(255, 226, 145))
                textSize = 19f
                typeface = Typeface.create("serif", Typeface.BOLD)
            }
            elevation = dp(4).toFloat()
            letterSpacing = 0.01f
        }

        if (label == "Space" || label == "فاصله" || label.contains("SUNDUS") || label == "سندس") {
            var downX = 0f
            button.setOnTouchListener { view, event ->
                when (event.action) {
                    MotionEvent.ACTION_DOWN -> {
                        animateKeyPress(view, true)
                        if (keyPreviewEnabled) showAlternatePopup(view, label)
                        downX = event.x
                        true
                    }
                    MotionEvent.ACTION_UP -> {
                        animateKeyPress(view, false)
                        dismissAlternatePopup()
                        val delta = event.x - downX
                        if (kotlin.math.abs(delta) > dp(18)) {
                            val steps = (kotlin.math.abs(delta) / dp(12)).toInt().coerceAtLeast(1)
                            repeat(steps) { sendKey(if (delta < 0) KeyEvent.KEYCODE_DPAD_LEFT else KeyEvent.KEYCODE_DPAD_RIGHT) }
                        } else {
                            performKeyFeedback(view)
                            action()
                        }
                        true
                    }
                    MotionEvent.ACTION_CANCEL -> { animateKeyPress(view, false); true }
                    else -> true
                }
            }
        } else if (label == "⌫") {
            val handler = Handler(Looper.getMainLooper())
            var repeatTask: Runnable? = null
            var wordTask: Runnable? = null
            var wordDeleteMode = false
            var swipeDeleteTriggered = false
            var touchStartX = 0f

            button.setOnTouchListener { _, event ->
                when (event.action) {
                    MotionEvent.ACTION_DOWN -> {
                        animateKeyPress(button, true)
                        if (keyPreviewEnabled) showAlternatePopup(button, label)
                        touchStartX = event.x
                        swipeDeleteTriggered = false
                        wordDeleteMode = false
                        performKeyFeedback(button)
                        action()
                        val characterRepeat = object : Runnable {
                            override fun run() {
                                if (!wordDeleteMode) {
                                    action()
                                    handler.postDelayed(this, 65)
                                }
                            }
                        }
                        repeatTask = characterRepeat
                        handler.postDelayed(characterRepeat, 400)
                        val switchToWords = Runnable {
                            wordDeleteMode = true
                            repeatTask?.let { handler.removeCallbacks(it) }
                            deletePreviousWord()
                            val wordRepeat = object : Runnable {
                                override fun run() {
                                    if (wordDeleteMode) {
                                        deletePreviousWord()
                                        handler.postDelayed(this, 420)
                                    }
                                }
                            }
                            repeatTask = wordRepeat
                            handler.postDelayed(wordRepeat, 420)
                        }
                        wordTask = switchToWords
                        handler.postDelayed(switchToWords, 650)
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        if (!swipeDeleteTriggered && touchStartX - event.x > dp(32)) {
                            swipeDeleteTriggered = true
                            wordDeleteMode = true
                            wordTask?.let { handler.removeCallbacks(it) }
                            repeatTask?.let { handler.removeCallbacks(it) }
                            wordTask = null
                            repeatTask = null
                            // SwiftKey-style left swipe on Backspace removes the rest of the current word.
                            deletePreviousWord()
                        }
                        true
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        animateKeyPress(button, false)
                        dismissAlternatePopup()
                        wordTask?.let { handler.removeCallbacks(it) }
                        repeatTask?.let { handler.removeCallbacks(it) }
                        wordTask = null
                        repeatTask = null
                        wordDeleteMode = false
                        swipeDeleteTriggered = false
                        true
                    }
                    else -> true
                }
            }
        } else {
            button.setOnTouchListener { pressedView, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        animateKeyPress(pressedView, true)
                        if (keyPreviewEnabled) showAlternatePopup(pressedView, label)
                        true
                    }
                    MotionEvent.ACTION_UP -> {
                        animateKeyPress(pressedView, false)
                        dismissAlternatePopup()
                        performKeyFeedback(pressedView)
                        if (label in setOf("لټون", "ژباړه", "قاموس", "🎨 رنګونه")) {
                            Log.i("SUNDUS_TOOL", "Toolbar action tapped: $label")
                        }
                        runCatching { action() }.onFailure { error ->
                            Log.e("SUNDUS_TOOL", "Toolbar action failed: $label", error)
                            Toast.makeText(this, "د «$label» برخه پرانیستل نه شوه؛ بیا هڅه وکړئ.", Toast.LENGTH_LONG).show()
                        }
                        true
                    }
                    MotionEvent.ACTION_CANCEL -> {
                        animateKeyPress(pressedView, false)
                        dismissAlternatePopup()
                        true
                    }
                    else -> true
                }
            }
        }

        val params = LinearLayout.LayoutParams(
            0,
            dp(height),
            weight
        )

        params.setMargins(
            dp(2),
            dp(2),
            dp(2),
            dp(2)
        )

        parent.addView(button, params)
    }

    private fun elongateSelectedOrPreviousLetter() {
        val connection = currentInputConnection ?: return
        val tatweel = "\u0640"
        val selected = runCatching { connection.getSelectedText(0)?.toString().orEmpty() }
            .getOrDefault("")
        val inserted = if (selected.isNotEmpty() && selected.last().isLetter()) {
            runCatching { connection.commitText(selected + tatweel, 1) }.getOrDefault(false)
        } else {
            val previous = runCatching { connection.getTextBeforeCursor(2, 0)?.toString().orEmpty() }
                .getOrDefault("")
            if (previous.lastOrNull()?.isLetter() == true) {
                runCatching { connection.commitText(tatweel, 1) }.getOrDefault(false)
            } else false
        }
        if (inserted) updateSuggestions()
        else Toast.makeText(this, "لومړی یو توری وټاکئ یا کرسر د توري تر شا کېږدئ.", Toast.LENGTH_SHORT).show()
    }

    private fun isWordCharacter(char: Char): Boolean {
        val type = Character.getType(char)

        return char.isLetterOrDigit() ||
            // Keep Arabic tatweel inside a word so suggestions and cursor word logic
            // continue to recognize the full word after elongation.
            char == '\u0640' ||
            // Keep the Persian/Dari/Pashto zero-width non-joiner inside compound words.
            char == '\u200C' ||
            type == Character.NON_SPACING_MARK.toInt() ||
            type == Character.COMBINING_SPACING_MARK.toInt() ||
            type == Character.ENCLOSING_MARK.toInt()
    }

    private fun getCurrentWord(text: String): String {
        return text.takeLastWhile {
            isWordCharacter(it)
        }
    }

    // Normalize Arabic-script variants for matching without changing inserted spelling.
    private fun normalizeSuggestionText(value: String): String {
        return value.lowercase()
            .filterNot {
                val type = Character.getType(it)
                type == Character.NON_SPACING_MARK.toInt() ||
                    type == Character.COMBINING_SPACING_MARK.toInt() ||
                    type == Character.ENCLOSING_MARK.toInt() ||
                    it == '\u0640'
            }
            .replace('ك', 'ک')
            .replace('ي', 'ی')
            .replace('ى', 'ی')
            .replace('أ', 'ا')
            .replace('إ', 'ا')
            .replace('آ', 'ا')
    }

    private fun getOfflineSuggestions(): List<String> {
        val before = currentInputConnection
            ?.getTextBeforeCursor(60, 0)
            ?.toString().orEmpty()

        val currentWord = getCurrentWord(before)

        if (currentWord.isEmpty()) {
            return emptyList()
        }

        val personalWords = getSharedPreferences(
            "SharafzaiSettings",
            MODE_PRIVATE
        ).getStringSet("personalWords_$language", emptySet()).orEmpty()

        val builtInCandidates = predictionWordCache.getOrPut(language) {
            (offlineWordsFor(language) + builtInDictionaryEntries(language).map { it.first }).distinct()
        }
        val hiddenDictionaryWords = getSharedPreferences("SharafzaiSettings", MODE_PRIVATE)
            .getStringSet("dictionaryHidden_$language", emptySet()).orEmpty()
        val personalDictionaryWords = getSharedPreferences("SharafzaiSettings", MODE_PRIVATE)
            .getStringSet("dictionaryEntries_$language", emptySet()).orEmpty()
            .mapNotNull { it.substringBefore("|||").takeIf(String::isNotBlank) }
        val candidates = (
            builtInCandidates.filterNot { it in hiddenDictionaryWords } +
                personalWords + personalDictionaryWords
            ).distinct()
        val normalizedCurrent = normalizeSuggestionText(currentWord)
        val prefixMatches = candidates.filter { word ->
            val normalizedWord = normalizeSuggestionText(word)
            normalizedWord.startsWith(normalizedCurrent) && normalizedWord != normalizedCurrent
        }.sortedWith(
            compareBy<String> {
                kotlin.math.abs(normalizeSuggestionText(it).length - normalizedCurrent.length)
            }.thenBy { normalizeSuggestionText(it).length }
        )
        if (prefixMatches.isNotEmpty()) return prefixMatches.take(3)

        if (normalizedCurrent.length < 4) return emptyList()
        return candidates
            .map { word ->
                val normalizedWord = normalizeSuggestionText(word)
                Triple(
                    word,
                    editDistanceAtMostOne(normalizedCurrent, normalizedWord),
                    normalizedWord.commonPrefixWith(normalizedCurrent).length
                )
            }
            .filter { it.second == 1 }
            .sortedWith(
                compareBy<Triple<String, Int, Int>> { kotlin.math.abs(it.first.length - currentWord.length) }
                    .thenByDescending { it.third }
                    .thenBy { it.first.length }
            )
            .map { it.first }
            .take(3)
    }

    private fun editDistanceAtMostOne(a: String, b: String): Int {
        if (kotlin.math.abs(a.length - b.length) > 1) return 2
        var i = 0
        var j = 0
        var edits = 0
        while (i < a.length && j < b.length) {
            if (a[i] == b[j]) {
                i++; j++
            } else {
                // Treat a neighboring-letter transposition as one common typing error.
                if (edits == 0 && a.length == b.length &&
                    i + 1 < a.length && j + 1 < b.length &&
                    a[i] == b[j + 1] && a[i + 1] == b[j]
                ) {
                    edits++
                    i += 2
                    j += 2
                    continue
                }
                edits++
                if (edits > 1) return edits
                if (a.length > b.length) i++
                else if (b.length > a.length) j++
                else { i++; j++ }
            }
        }
        if (i < a.length || j < b.length) edits++
        return edits
    }

    // Respect Android's explicit request not to personalize or inspect this editor.
    // Saved email chips are also hidden in fields that disable personalized learning.
    private fun isRestrictedEditorField(info: EditorInfo? = currentInputEditorInfo): Boolean {
        val editor = info ?: return true
        val editorType = editor.inputType
        val inputClass = editorType and android.text.InputType.TYPE_MASK_CLASS
        val variation = editorType and android.text.InputType.TYPE_MASK_VARIATION
        val privateImeField = Build.VERSION.SDK_INT >= 26 &&
            (editor.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING) != 0
        return inputClass != android.text.InputType.TYPE_CLASS_TEXT ||
            variation in setOf(
                android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD,
                android.text.InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
                android.text.InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD,
                android.text.InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
                android.text.InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS,
                android.text.InputType.TYPE_TEXT_VARIATION_URI
            ) ||
            (editorType and android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS) != 0 ||
            privateImeField
    }

    // Learn only a completed single word after the user types a space.
    // This is local-only, user-controllable, and never runs in restricted editor fields.
    private fun learnCompletedWord(candidate: String) {
        val prefs = getSharedPreferences("SharafzaiSettings", MODE_PRIVATE)
        if (!prefs.getBoolean("autoLearnWords", true)) return
        if (isRestrictedEditorField()) return

        val word = candidate.trim()
        if (word.length !in 2..40 || !word.any { it.isLetter() } ||
            word.any { !isWordCharacter(it) }
        ) return

        val key = "personalWords_$language"
        val words = prefs.getStringSet(key, emptySet())?.toMutableSet() ?: mutableSetOf()
        if (word in words || offlineWordsFor(language).any {
                normalizeSuggestionText(it) == normalizeSuggestionText(word)
            }
        ) return

        // Keep the on-device personal vocabulary bounded.
        if (words.size >= 3000) return
        words.add(word)
        prefs.edit().putStringSet(key, HashSet(words)).apply()
    }

    private fun addCurrentWordToDictionary() {
        if (isRestrictedEditorField()) {
            Toast.makeText(this, "لومړی په عادي لیکنیزه خانه کې کلمه ولیکئ، بیا یې قاموس ته اضافه کړئ.", Toast.LENGTH_LONG).show()
            return
        }
        val connection = currentInputConnection
        val selected = runCatching { connection?.getSelectedText(0)?.toString().orEmpty() }.getOrDefault("")
        val before = runCatching { connection?.getTextBeforeCursor(160, 0)?.toString().orEmpty() }.getOrDefault("")
        val after = runCatching { connection?.getTextAfterCursor(80, 0)?.toString().orEmpty() }.getOrDefault("")
        // Trim spaces/punctuation before extracting; previously a trailing space
        // made the current word appear empty and the Add Word action did nothing.
        val word = when {
            selected.isNotBlank() -> getCurrentWord(selected.trim()).trim()
            getCurrentWord(before.trimEnd()).isNotBlank() -> getCurrentWord(before.trimEnd()).trim()
            else -> after.trimStart().takeWhile { isWordCharacter(it) }.trim()
        }
        if (word.length < 2) {
            Toast.makeText(this, "لومړی یوه کلمه ولیکئ او کرسر یې د کلمې ترڅنګ کېږدئ.", Toast.LENGTH_LONG).show()
            return
        }
        openKeyboardSettingsTextActivity(
            KeyboardSettingsTextActivity.MODE_DICTIONARY_EDITOR,
            word,
            dictionaryEntries().firstOrNull { it.first == word }?.second.orEmpty()
        )
    }

    private fun addCursorNavigationControl(
        parent: LinearLayout,
        symbol: String,
        description: String,
        keyCode: Int
    ) {
        val control = TextView(this).apply {
            text = symbol
            contentDescription = description
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            textSize = 17f
            gravity = Gravity.CENTER
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(if (themeIndex == 1) Color.WHITE else Color.rgb(38, 45, 55))
            background = roundedBackground(theme.keyColors[0], dp(7))
            setOnClickListener {
                if (currentInputConnection == null) return@setOnClickListener
                sendKey(keyCode)
                updateSuggestions()
            }
        }
        parent.addView(control, LinearLayout.LayoutParams(dp(34), dp(34)).apply {
            setMargins(dp(2), 0, dp(2), 0)
        })
    }

    private fun updateSuggestions() {
        val container = suggestionContainer ?: return

        container.removeAllViews()
        addCursorNavigationControl(container, "←", "کرسر یو ځای چپ لوري ته انتقال", KeyEvent.KEYCODE_DPAD_LEFT)
        val suggestionContent = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        container.addView(suggestionContent, LinearLayout.LayoutParams(0, dp(34), 1f))
        val editorType = currentInputEditorInfo?.inputType ?: 0
        val inputClass = editorType and android.text.InputType.TYPE_MASK_CLASS
        val variation = editorType and android.text.InputType.TYPE_MASK_VARIATION
        val isTextPassword = inputClass == android.text.InputType.TYPE_CLASS_TEXT &&
            variation in setOf(
                android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD,
                android.text.InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
                android.text.InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD
            )
        val isNumericPassword = inputClass == android.text.InputType.TYPE_CLASS_NUMBER &&
            variation == android.text.InputType.TYPE_NUMBER_VARIATION_PASSWORD
        val isUriField = inputClass == android.text.InputType.TYPE_CLASS_TEXT &&
            variation == android.text.InputType.TYPE_TEXT_VARIATION_URI
        val suppressSuggestions = (editorType and android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS) != 0
        val noPersonalizedLearning = Build.VERSION.SDK_INT >= 26 &&
            ((currentInputEditorInfo?.imeOptions ?: 0) and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING) != 0
        // Never inspect surrounding text or show personalized content in protected editors.
        if (isTextPassword || isNumericPassword || isUriField || suppressSuggestions ||
            noPersonalizedLearning || inputClass != android.text.InputType.TYPE_CLASS_TEXT
        ) {
            addCursorNavigationControl(container, "→", "کرسر یو ځای ښي لوري ته انتقال", KeyEvent.KEYCODE_DPAD_RIGHT)
            return
        }

        val savedEmail = getSharedPreferences("SharafzaiSettings", MODE_PRIVATE).getString("preferredEmail", "").orEmpty()
        val isEmailField = variation in setOf(
            android.text.InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
            android.text.InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS
        )
        if (isEmailField) {
            if (savedEmail.isNotBlank()) {
                val emailChip = TextView(this).apply {
                text = "✉ $savedEmail"; textSize = 14f; gravity = Gravity.CENTER
                setTextColor(if (themeIndex == 1) Color.WHITE else Color.rgb(38,45,55))
                setPadding(dp(10), dp(3), dp(10), dp(3)); background = roundedBackground(theme.keyColors[0], dp(8))
                setOnClickListener { currentInputConnection?.commitText(savedEmail, 1); updateSuggestions() }
            }
                suggestionContent.addView(emailChip, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(30)))
            }
            addCursorNavigationControl(container, "→", "کرسر یو ځای ښي لوري ته انتقال", KeyEvent.KEYCODE_DPAD_RIGHT)
            return
        }
        // Clipboard content is accessed only after the user opens the clipboard panel.
        val suggestions = getOfflineSuggestions()

        suggestions.forEach { word ->

            val suggestion = TextView(this).apply {
                text = word
                textSize = 15f
                gravity = Gravity.CENTER
                setTextColor(if (themeIndex == 1) Color.WHITE else Color.rgb(38, 45, 55))
                setPadding(
                    dp(10),
                    dp(3),
                    dp(10),
                    dp(3)
                )
                background = roundedBackground(theme.keyColors[0], dp(8))
                elevation = dp(1).toFloat()

                setOnClickListener {
                    val before = currentInputConnection
                        ?.getTextBeforeCursor(60, 0)
                        ?.toString().orEmpty()

                    val currentWord = getCurrentWord(before)

                    if (currentWord.isNotEmpty()) {
                        currentInputConnection
                            ?.deleteSurroundingText(
                                currentWord.length,
                                0
                            )
                    }

                    currentInputConnection?.commitText(
                        word,
                        1
                    )

                    updateSuggestions()
                }
            }

            val params = LinearLayout.LayoutParams(
                0,
                dp(30),
                1f
            )

            suggestionContent.addView(suggestion, params)
        }
        addCursorNavigationControl(container, "→", "کرسر یو ځای ښي لوري ته انتقال", KeyEvent.KEYCODE_DPAD_RIGHT)
    }

    private fun deletePreviousWord() {
        val connection = currentInputConnection ?: return
        val before = connection.getTextBeforeCursor(120, 0)?.toString().orEmpty()
        if (before.isEmpty()) return
        val trimmed = before.trimEnd()
        val word = getCurrentWord(trimmed)
        val count = before.length - (trimmed.length - word.length)
        if (count > 0) connection.deleteSurroundingText(count, 0) else deletePreviousCharacter()
        updateSuggestions()
    }

    private fun deletePreviousCharacter() {
        val connection = currentInputConnection ?: return
        // Backspace must remove the entire selected range before deleting a character.
        val selected = connection.getSelectedText(0)
        if (!selected.isNullOrEmpty()) {
            // Replace the selected range first; send DEL as a compatibility fallback
            // for editors whose InputConnection does not implement commitText reliably.
            val replaced = runCatching { connection.commitText("", 1) }.getOrDefault(false)
            if (!replaced) sendKey(KeyEvent.KEYCODE_DEL)
            updateSuggestions()
            return
        }
        val extracted = runCatching {
            connection.getExtractedText(android.view.inputmethod.ExtractedTextRequest(), 0)
        }.getOrNull()
        if (extracted != null && extracted.selectionStart >= 0 &&
            extracted.selectionEnd >= 0 && extracted.selectionStart != extracted.selectionEnd) {
            sendKey(KeyEvent.KEYCODE_DEL)
            updateSuggestions()
            return
        }
        val before = connection.getTextBeforeCursor(16, 0)?.toString().orEmpty()
        if (before.isEmpty()) return

        fun previousCodePointStart(index: Int): Int =
            Character.offsetByCodePoints(before, index, -1)

        fun isGraphemeExtend(codePoint: Int): Boolean {
            val type = Character.getType(codePoint)
            return type == Character.NON_SPACING_MARK.toInt() ||
                type == Character.COMBINING_SPACING_MARK.toInt() ||
                type == Character.ENCLOSING_MARK.toInt() ||
                codePoint in 0xFE00..0xFE0F ||
                codePoint in 0xE0100..0xE01EF ||
                codePoint in 0x1F3FB..0x1F3FF ||
                codePoint == 0x20E3
        }

        var start = previousCodePointStart(before.length)
        var codePoint = Character.codePointAt(before, start)

        // Include combining marks, variation selectors and skin-tone modifiers.
        while (isGraphemeExtend(codePoint) && start > 0) {
            start = previousCodePointStart(start)
            codePoint = Character.codePointAt(before, start)
        }

        // Delete a complete emoji joined with ZWJ, such as a family emoji.
        while (start > 0) {
            val possibleJoinerStart = previousCodePointStart(start)
            if (Character.codePointAt(before, possibleJoinerStart) != 0x200D) break
            start = possibleJoinerStart
            if (start == 0) break
            start = previousCodePointStart(start)
            codePoint = Character.codePointAt(before, start)
            while (isGraphemeExtend(codePoint) && start > 0) {
                start = previousCodePointStart(start)
                codePoint = Character.codePointAt(before, start)
            }
        }

        // Regional-indicator flags are made from pairs of code points.
        if (codePoint in 0x1F1E6..0x1F1FF && start > 0) {
            val previousStart = previousCodePointStart(start)
            val previousCodePoint = Character.codePointAt(before, previousStart)
            if (previousCodePoint in 0x1F1E6..0x1F1FF) start = previousStart
        }

        connection.deleteSurroundingText(before.length - start, 0)
    }

    private fun performEnterAction() {
        val connection = currentInputConnection ?: return
        val info = currentInputEditorInfo

        if (info == null) {
            sendKey(KeyEvent.KEYCODE_ENTER)
            return
        }

        val action = info.imeOptions and EditorInfo.IME_MASK_ACTION
        val noEnterAction =
            (info.imeOptions and EditorInfo.IME_FLAG_NO_ENTER_ACTION) != 0

        val supportsEditorAction =
            action == EditorInfo.IME_ACTION_GO ||
            action == EditorInfo.IME_ACTION_SEARCH ||
            action == EditorInfo.IME_ACTION_SEND ||
            action == EditorInfo.IME_ACTION_NEXT ||
            action == EditorInfo.IME_ACTION_DONE ||
            action == EditorInfo.IME_ACTION_PREVIOUS

        if (!noEnterAction && supportsEditorAction) {
            val handled = connection.performEditorAction(action)

            if (!handled) {
                sendKey(KeyEvent.KEYCODE_ENTER)
            }
        } else {
            sendKey(KeyEvent.KEYCODE_ENTER)
        }
    }

    private fun roundedBackground(
        color: Int,
        radius: Int
    ): GradientDrawable {
        fun shade(factor: Float): Int {
            val hsv = FloatArray(3)
            Color.colorToHSV(color, hsv)
            hsv[2] = (hsv[2] * factor).coerceIn(0f, 1f)
            return Color.HSVToColor(Color.alpha(color), hsv)
        }
        return GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(shade(1.10f), color, shade(0.90f))
        ).apply {
            cornerRadius = radius.toFloat()
            setStroke(dp(1), theme.border)
        }
    }

    private fun sendKey(code: Int) {
        currentInputConnection?.sendKeyEvent(
            KeyEvent(KeyEvent.ACTION_DOWN, code)
        )

        currentInputConnection?.sendKeyEvent(
            KeyEvent(KeyEvent.ACTION_UP, code)
        )
    }

    private fun refreshKeyboard() {
        setInputView(buildKeyboard())
    }

    private fun rowParams(
        height: Int
    ): LinearLayout.LayoutParams {
        return LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            dp(height)
        )
    }

    // Unscaled density conversion for system/navigation safety dimensions.
    private fun rawDp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()

    private fun dp(value: Int): Int {
        val density = resources.displayMetrics.density
        val screenHeightDp = resources.displayMetrics.heightPixels / density
        val compactScale = (screenHeightDp / 780f).coerceIn(0.82f, 1f)
        return (value * density * compactScale).toInt()
    }


    private fun showEmailSetup() {
        openKeyboardSettingsTextActivity(KeyboardSettingsTextActivity.MODE_EMAIL)
    }

    private fun openKeyboardSettingsTextActivity(mode: String, term: String = "", meaning: String = "") {
        // Text fields opened from IME settings must be hosted by a normal Activity.
        // EditTexts in an attached IME dialog cannot reliably summon this keyboard.
        prepareKeyboardForTextEntry()
        startActivity(
            Intent(this@KeyboardService, KeyboardSettingsTextActivity::class.java)
                .putExtra(KeyboardSettingsTextActivity.EXTRA_MODE, mode)
                .putExtra(KeyboardSettingsTextActivity.EXTRA_LANGUAGE, language)
                .putExtra(KeyboardSettingsTextActivity.EXTRA_TERM, term)
                .putExtra(KeyboardSettingsTextActivity.EXTRA_MEANING, meaning)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }

    private fun setKeySpeechEnabled(enabled: Boolean) {
        keySpeechEnabled = enabled
        val saved = getSharedPreferences("SharafzaiSettings", MODE_PRIVATE)
            .edit().putBoolean("keySpeechEnabled", enabled).commit()
        if (!saved) {
            keySpeechEnabled = !enabled
            Toast.makeText(this, "د غږیز لوستلو تنظیم خوندي نه شو", Toast.LENGTH_LONG).show()
            refreshKeyboard()
            return
        }
        if (enabled) {
            keySpeechLanguage = -1
            ensureKeySpeechEngine()
            if (keySpeechInitialized && configureKeySpeechLanguage()) flushPendingKeySpeech()
            Toast.makeText(
                this,
                "د تورو غږیز لوستل فعال شول. د موبایل د غږ کچه هم وګورئ.",
                Toast.LENGTH_LONG
            ).show()
        } else {
            keySpeechTts?.stop()
            keySpeechLanguage = -1
            pendingKeySpeech.clear()
            Toast.makeText(this, "د تورو غږیز لوستل بند شول", Toast.LENGTH_SHORT).show()
        }
        refreshKeyboard()
    }

    private fun speechLocaleForKeyboard(): Locale = when (language) {
        1 -> Locale("ar")
        2 -> Locale.US
        3 -> Locale("fa", "AF")
        else -> Locale("ps", "AF")
    }

    private fun ensureKeySpeechEngine() {
        if (!keySpeechEnabled || keySpeechTts != null) return
        try {
            keySpeechTts = TextToSpeech(applicationContext) { status ->
                if (status != TextToSpeech.SUCCESS) {
                    keySpeechReady = false
                    keySpeechInitialized = false
                    pendingKeySpeech.clear()
                    keySpeechEnabled = false
                    keySpeechTts?.shutdown()
                    keySpeechTts = null
                    getSharedPreferences("SharafzaiSettings", MODE_PRIVATE)
                        .edit().putBoolean("keySpeechEnabled", false).apply()
                    Toast.makeText(
                        this,
                        "د موبایل غږیز انجن فعال نه شو؛ کیبورډ عادي کار کوي.",
                        Toast.LENGTH_LONG
                    ).show()
                    refreshKeyboard()
                    return@TextToSpeech
                }
                keySpeechInitialized = true
                keySpeechTts?.setSpeechRate(1.0f)
                if (configureKeySpeechLanguage()) flushPendingKeySpeech()
                else pendingKeySpeech.clear()
            }
        } catch (error: Exception) {
            keySpeechReady = false
            keySpeechInitialized = false
            pendingKeySpeech.clear()
            keySpeechEnabled = false
            keySpeechTts?.shutdown()
            keySpeechTts = null
            getSharedPreferences("SharafzaiSettings", MODE_PRIVATE)
                .edit().putBoolean("keySpeechEnabled", false).apply()
            Log.w("SUNDUS_TTS", "Text-to-speech engine could not be created", error)
            Toast.makeText(this, "د غږیز لوستلو انجن شتون نه لري؛ کیبورډ عادي کار کوي.", Toast.LENGTH_LONG).show()
            refreshKeyboard()
        }
    }

    private fun configureKeySpeechLanguage(): Boolean {
        if (!keySpeechInitialized) return false
        val engine = keySpeechTts ?: return false
        val locale = speechLocaleForKeyboard()
        val availability = runCatching { engine.isLanguageAvailable(locale) }
            .getOrDefault(TextToSpeech.LANG_NOT_SUPPORTED)
        val selectedLocale = if (availability < TextToSpeech.LANG_AVAILABLE && language == 3) {
            val persianFallback = Locale("fa")
            if (runCatching { engine.isLanguageAvailable(persianFallback) }.getOrDefault(TextToSpeech.LANG_NOT_SUPPORTED) >= TextToSpeech.LANG_AVAILABLE) {
                persianFallback
            } else locale
        } else locale
        val selectedAvailability = runCatching { engine.isLanguageAvailable(selectedLocale) }
            .getOrDefault(TextToSpeech.LANG_NOT_SUPPORTED)
        if (selectedAvailability < TextToSpeech.LANG_AVAILABLE) {
            keySpeechReady = false
            keySpeechLanguage = language
            if (lastUnsupportedSpeechLanguage != language) {
                lastUnsupportedSpeechLanguage = language
                val languageName = when (language) {
                    1 -> "عربي"
                    2 -> "انګلیسي"
                    3 -> "دري"
                    else -> "پښتو"
                }
                Toast.makeText(
                    this,
                    "د موبایل غږیز انجن د $languageName ژبې ملاتړ نه لري. د انجن ژبنۍ بستې نصب/فعالې کړئ.",
                    Toast.LENGTH_LONG
                ).show()
            }
            return false
        }
        val result = runCatching { engine.setLanguage(selectedLocale) }
            .getOrDefault(TextToSpeech.LANG_NOT_SUPPORTED)
        keySpeechReady = result >= TextToSpeech.LANG_AVAILABLE
        keySpeechLanguage = language
        if (!keySpeechReady && lastUnsupportedSpeechLanguage != language) {
            lastUnsupportedSpeechLanguage = language
            Toast.makeText(this, "د ټاکل شوې ژبې غږیز ملاتړ شتون نه لري.", Toast.LENGTH_LONG).show()
        }
        return keySpeechReady
    }

    private fun speakKeyCharacter(character: String) {
        if (!keySpeechEnabled || character.isBlank()) return
        ensureKeySpeechEngine()
        if (!keySpeechInitialized) {
            if (pendingKeySpeech.size < 12) pendingKeySpeech.add(character)
            return
        }
        if (keySpeechLanguage != language) {
            if (!configureKeySpeechLanguage()) return
        } else if (!keySpeechReady) {
            return
        }
        speakKeyCharacterNow(character)
    }

    private fun flushPendingKeySpeech() {
        if (!keySpeechEnabled || !keySpeechReady || pendingKeySpeech.isEmpty()) return
        val queued = pendingKeySpeech.toList()
        pendingKeySpeech.clear()
        queued.forEach { speakKeyCharacterNow(it) }
    }

    private fun speakKeyCharacterNow(character: String) {
        val engine = keySpeechTts ?: return
        runCatching {
            engine.speak(
                character,
                TextToSpeech.QUEUE_ADD,
                null,
                "sundus_key_${SystemClock.uptimeMillis()}"
            )
        }.onFailure { Log.w("SUNDUS_TTS", "Key pronunciation failed", it) }
    }

    private fun saveSettings() {
        getSharedPreferences(
            "SharafzaiSettings",
            MODE_PRIVATE
        ).edit()
            .putInt("language", language)
            .putInt("themeIndex", themeIndex)
            .putInt("keySizeLevel", keySizeLevel)
            .putInt("fontStyleIndex", fontStyleIndex)
            .putBoolean("numberRowEnabled", numberRowEnabled)
            .putBoolean("nativeDigitsEnabled", nativeDigitsEnabled)
            .putBoolean("autoTextEnabled", autoTextEnabled)
            .putBoolean("hapticEnabled", hapticEnabled)
            .putBoolean("soundEnabled", soundEnabled)
            .putBoolean("keyPreviewEnabled", keyPreviewEnabled)
            .putBoolean("keySpeechEnabled", keySpeechEnabled)
            .apply()
    }
}


/** A lightweight, offline floral wallpaper drawn behind the keyboard keys. */
private class FloralPatternDrawable(private val baseColor: Int) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun draw(canvas: Canvas) {
        val save = canvas.save()
        val b = bounds
        val w = b.width().toFloat()
        val h = b.height().toFloat()
        paint.shader = android.graphics.LinearGradient(
            0f, 0f, 0f, h,
            intArrayOf(baseColor, Color.rgb(3, 42, 72), Color.rgb(1, 17, 43)),
            null,
            android.graphics.Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, w, h, paint)
        paint.shader = null

        fun flower(cx: Float, cy: Float, radius: Float, tint: Int) {
            paint.color = tint
            paint.alpha = 92
            for (i in 0 until 8) {
                val angle = Math.PI * i / 4.0
                val px = cx + kotlin.math.cos(angle).toFloat() * radius * 0.52f
                val py = cy + kotlin.math.sin(angle).toFloat() * radius * 0.52f
                canvas.drawCircle(px, py, radius * 0.31f, paint)
            }
            paint.color = Color.argb(175, 255, 214, 105)
            canvas.drawCircle(cx, cy, radius * 0.20f, paint)
        }

        fun leaf(cx: Float, cy: Float, width: Float, height: Float, tint: Int, angle: Float) {
            canvas.save()
            canvas.rotate(angle, cx, cy)
            paint.color = tint
            paint.alpha = 66
            canvas.drawOval(
                cx - width / 2f, cy - height / 2f,
                cx + width / 2f, cy + height / 2f, paint
            )
            canvas.restore()
        }

        val radius = (h * 0.075f).coerceIn(24f, 48f)
        flower(w * 0.025f, h * 0.10f, radius, Color.rgb(255, 104, 170))
        flower(w * 0.975f, h * 0.17f, radius * 1.05f, Color.rgb(255, 183, 77))
        flower(w * 0.035f, h * 0.91f, radius * 0.92f, Color.rgb(169, 133, 255))
        flower(w * 0.965f, h * 0.88f, radius, Color.rgb(255, 112, 153))
        flower(w * 0.50f, h * 0.04f, radius * 0.48f, Color.rgb(95, 220, 205))
        leaf(w * 0.13f, h * 0.20f, radius * 1.3f, radius * 0.42f, Color.rgb(61, 177, 128), -28f)
        leaf(w * 0.86f, h * 0.29f, radius * 1.35f, radius * 0.43f, Color.rgb(61, 177, 128), 32f)
        leaf(w * 0.15f, h * 0.80f, radius * 1.25f, radius * 0.40f, Color.rgb(61, 177, 128), 25f)
        leaf(w * 0.85f, h * 0.78f, radius * 1.25f, radius * 0.40f, Color.rgb(61, 177, 128), -30f)

        paint.color = Color.argb(58, 20, 221, 245)
        paint.strokeWidth = (h * 0.003f).coerceAtLeast(1f)
        canvas.drawLine(0f, h * 0.19f, w, h * 0.19f, paint)
        canvas.drawLine(0f, h * 0.985f, w, h * 0.985f, paint)
        canvas.restoreToCount(save)
    }

        override fun setAlpha(alpha: Int) { paint.alpha = alpha }
    override fun setColorFilter(colorFilter: android.graphics.ColorFilter?) { paint.colorFilter = colorFilter }
    @Deprecated("Deprecated by Android")
    override fun getOpacity(): Int = PixelFormat.OPAQUE
}
