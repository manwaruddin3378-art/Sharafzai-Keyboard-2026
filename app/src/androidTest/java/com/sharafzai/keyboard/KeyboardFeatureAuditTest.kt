package com.sharafzai.keyboard

import android.Manifest
import android.app.Instrumentation
import android.content.Intent
import android.content.ClipData
import android.content.ClipboardManager
import android.os.Bundle
import android.content.pm.PackageManager
import android.widget.EditText
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import java.util.regex.Pattern
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class KeyboardFeatureAuditTest {
    private val packageName = "com.sharafzai.keyboard"

    private fun launchEditor(
        instrumentation: Instrumentation,
        device: UiDevice,
        privateEditor: Boolean = false
    ): EditText {
        device.wakeUp()
        runCatching { device.executeShellCommand("wm dismiss-keyguard") }
        runCatching { device.executeShellCommand("input keyevent 82") }
        val launchIntent = Intent(instrumentation.targetContext, KeyboardTestActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .putExtra("privateEditor", privateEditor)

        // startActivitySync returns the actual host Activity. Read its EditText directly
        // instead of searching the Android system window by framework resource ID;
        // UIAutomator can report the IME/system window as the current package on API 34.
        val activity = instrumentation.startActivitySync(launchIntent) as KeyboardTestActivity
        var editor: EditText? = null
        instrumentation.runOnMainSync {
            editor = activity.findViewById(android.R.id.edit)
            editor?.requestFocus()
            editor?.performClick()
        }
        assertNotNull("Keyboard test editor view was not created", editor)
        val activeEditor = editor!!
        // Re-select after the test Activity is focused; an earlier ime set while the
        // launcher owns focus may update settings without binding the new service.
        val focusedSetResult = device.executeShellCommand("ime set $packageName/.KeyboardService")
        Log.e("SUNDUS_IME_DIAG", "post-focus ime set=[" + focusedSetResult + "] default=[" + device.executeShellCommand("settings get secure default_input_method") + "]")
        val keyboardAppeared = device.wait(Until.hasObject(By.text("✦ SUNDUS | سندس ✦")), 30_000)
        if (!keyboardAppeared) {
            Log.e("SUNDUS_IME_DIAG", "input_method=[" + device.executeShellCommand("dumpsys input_method | grep -E 'mCurMethodId|mCurId|mInputShown|mShowRequested|mCurFocusedWindow|mImeWindowVis'") + "]")
            Log.e("SUNDUS_IME_DIAG", "window=[" + device.executeShellCommand("dumpsys window | grep -E 'mCurrentFocus|mFocusedApp'") + "]")
        }
        assertTrue("SUNDUS keyboard did not appear", keyboardAppeared)
        return activeEditor
    }

    private fun tap(device: UiDevice, text: String, timeout: Long = 3_000): UiObject2 {
        val item = device.wait(Until.findObject(By.text(text)), timeout)
        assertNotNull("Keyboard control not found: $text", item)
        item!!.click()
        return item
    }

    @Test
    fun keyboardPanelsLanguagesAndCoreActionsAreReachable() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val device = UiDevice.getInstance(instrumentation)
        val packageInfo = instrumentation.targetContext.packageManager.getPackageInfo(
            packageName,
            PackageManager.GET_PERMISSIONS
        )
        assertFalse(
            "SUNDUS must not request INTERNET permission",
            packageInfo.requestedPermissions.orEmpty().contains(Manifest.permission.INTERNET)
        )
        assertFalse(
            "Private keyboard data must not be included in Android backups",
            instrumentation.targetContext.applicationInfo.allowBackup
        )
        val enableResult = device.executeShellCommand("ime enable $packageName/.KeyboardService")
        val setResult = device.executeShellCommand("ime set $packageName/.KeyboardService")
        Log.e("SUNDUS_IME_DIAG", "enable=[" + enableResult + "] set=[" + setResult + "] list=[" + device.executeShellCommand("ime list -s") + "] default=[" + device.executeShellCommand("settings get secure default_input_method") + "]")
        val editor = launchEditor(instrumentation, device)

        // Each letter must be reachable by TalkBack as a named, activatable key.
        val accessibleLetters = device.findObjects(
            By.desc(Pattern.compile("^(حرف|Letter) .+"))
        )
        assertTrue("Letter keys are not exposed to Android screen readers", accessibleLetters.isNotEmpty())
        val textBeforeAccessibleTap = editor.text.toString()
        accessibleLetters.first().click()
        assertTrue(
            "Activating a letter through accessibility did not type it",
            editor.text.toString().length > textBeforeAccessibleTap.length
        )

        // All four language layouts insert their expected characters.
        tap(device, "پښتو")
        tap(device, "ض")
        tap(device, "دري")
        tap(device, "گ")
        tap(device, "عربي")
        tap(device, "ذ")
        tap(device, "English")
        tap(device, "q")
        assertTrue("One or more language layouts failed", editor.text.contains("ضگذq"))

        // Long press previews and commits the configured alternate without a second tap.
        val qKey = device.wait(Until.findObject(By.text("q")), 3_000)
        assertNotNull("English q key not found for long-press test", qKey)
        qKey!!.longClick()
        assertTrue("Long-press alternate was not inserted", editor.text.endsWith("1"))

        // Symbols: general panel, Arabic diacritics, and Islamic characters.
        tap(device, "123")
        assertTrue("Symbols categories missing", device.wait(Until.hasObject(By.text("اعراب")), 3_000))
        tap(device, "اسلامي")
        tap(device, "ﷺ")
        tap(device, "ؓ")
        tap(device, "ؒ")
        tap(device, "ؑ")
        tap(device, "ؐ")
        assertTrue("Islamic honorific glyphs did not insert", editor.text.contains("ﷺ") &&
            editor.text.contains("ؓ") && editor.text.contains("ؒ") &&
            editor.text.contains("ؑ") && editor.text.contains("ؐ"))
        tap(device, "ABC")

        // Emoji panel and its Islamic category.
        tap(device, "😊")
        tap(device, "اسلامي")
        tap(device, "🤲")
        assertTrue("Islamic emoji did not insert", editor.text.contains("🤲"))
        tap(device, "د ایموجي بندول")

        // Theme picker.
        tap(device, "🎨")
        assertTrue("Theme picker did not open", device.wait(Until.hasObject(By.text("د سندس رنګونه")), 3_000))
        tap(device, "بند")

        // Settings panel and its number-row switch.
        tap(device, "⚙")
        assertTrue("Settings panel did not open", device.wait(Until.hasObject(By.text("د سندس کیبورډ تنظیمات")), 3_000))
        val speechEnabled = device.findObject(By.text("د تورو غږیز لوستل: فعال"))
        val speechDisabled = device.findObject(By.text("د تورو غږیز لوستل: بند"))
        assertTrue("Spoken-letter accessibility toggle is missing", speechEnabled != null || speechDisabled != null)
        assertNotNull("Spoken-letter test action is missing", device.findObject(By.text("د غږ لوستلو ازموینه")))
        val visibleNumbers = device.findObject(By.text("شمېرې: ښکاره"))
        val hiddenNumbers = device.findObject(By.text("شمېرې: پټې"))
        assertTrue("Number-row setting missing", visibleNumbers != null || hiddenNumbers != null)
        (visibleNumbers ?: hiddenNumbers)!!.click()
        tap(device, "⚙")

        // Clipboard, quick phrases, AutoText, offline translation, search, and dictionary.
        tap(device, "📋")
        assertTrue("Clipboard actions did not open", device.wait(Until.hasObject(By.text("کاپي")), 3_000))
        val historyToggle = device.wait(Until.findObject(By.text("کاپي تاریخچه: بنده")), 3_000)
        assertNotNull("Clipboard history should be opt-in and initially disabled", historyToggle)
        historyToggle!!.click()
        assertNotNull("Clipboard history did not enable", device.wait(Until.findObject(By.text("کاپي تاریخچه: فعاله")), 3_000))
        val clipboard = instrumentation.targetContext.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("SUNDUS test", "SUNDUS clipboard history test"))
        assertTrue("Copied text was not added to local clipboard history", device.wait(
            Until.hasObject(By.text("کاپي شوي متنونه: 1")), 3_000
        ))

        // Android's sensitive-clipboard marker must prevent password-like text from
        // being copied into SUNDUS's opt-in local history.
        val sensitiveClip = ClipData.newPlainText("SUNDUS password", "SUNDUS private clipboard value")
        sensitiveClip.description.extras = Bundle().apply {
            putBoolean("android.content.extra.IS_SENSITIVE", true)
        }
        clipboard.setPrimaryClip(sensitiveClip)
        device.waitForIdle()
        val savedClipboardHistory = instrumentation.targetContext
            .getSharedPreferences("SharafzaiSettings", 0)
            .getString("clipboardHistoryV2", "[]").orEmpty()
        assertFalse(
            "Sensitive clipboard content was saved to local history",
            savedClipboardHistory.contains("SUNDUS private clipboard value")
        )
        tap(device, "کاپي شوي متنونه: 1")
        assertTrue("Clipboard history item was not displayed", device.wait(
            Until.hasObject(By.text("SUNDUS clipboard history test")), 3_000
        ))
        tap(device, "بند")
        val disableHistory = device.wait(Until.findObject(By.text("کاپي تاریخچه: فعاله")), 3_000)
        assertNotNull("Clipboard history toggle disappeared", disableHistory)
        disableHistory!!.click()
        tap(device, "بندول")

        val phraseButton = device.wait(Until.findObject(By.textContains("جملې")), 3_000)
        assertNotNull("Quick phrases button missing", phraseButton)
        phraseButton!!.click()
        assertTrue("Quick phrases dialog did not open", device.wait(Until.hasObject(By.text("د سندس چټکې جملې")), 3_000))
        tap(device, "بند")

        tap(device, "⭐ متن")
        assertTrue("AutoText editor did not open", device.wait(Until.hasObject(By.text("شخصي AutoText لنډیزونه")), 3_000))
        tap(device, "بند")

        val globeButtons = device.findObjects(By.text("🌐"))
        assertTrue("Language and translation toolbar buttons missing", globeButtons.size >= 2)
        globeButtons[1].click()
        assertTrue("Offline translation picker did not open", device.wait(Until.hasObject(By.text("د ژباړې هدف ژبه وټاکئ")), 3_000))
        tap(device, "بند")

        tap(device, "🔎")
        assertTrue("Offline search dialog did not open", device.wait(Until.hasObject(By.text("د سندس آفلاین لټون")), 3_000))
        tap(device, "بند")

        tap(device, "📖")
        assertTrue("Dictionary home did not open", device.wait(Until.hasObject(By.text("قاموس او لټون")), 3_000))
        tap(device, "بند")

        // Voice entry remains present, while the SUNDUS package itself requests no microphone permission.
        assertNotNull("Voice typing control missing", device.findObject(By.text("🎙")))
        val info = instrumentation.targetContext.packageManager.getPackageInfo(
            packageName,
            PackageManager.GET_PERMISSIONS
        )
        val requested = info.requestedPermissions.orEmpty().toSet()
        assertFalse("SUNDUS must not request RECORD_AUDIO", Manifest.permission.RECORD_AUDIO in requested)

        // Exercise the recognizer-result handoff into the active editor without requiring
        // a microphone or a cloud speech service in the CI emulator.
        instrumentation.targetContext.sendBroadcast(
            Intent(VoiceInputActivity.ACTION_VOICE_TEXT)
                .setPackage(packageName)
                .putExtra(VoiceInputActivity.EXTRA_RECOGNIZED_TEXT, "غږیز ازمایښت")
        )
        assertTrue(
            "Recognized speech was not committed into the active editor",
            device.wait(Until.hasObject(By.textContains("غږیز ازمایښت")), 3_000) ||
                editor.text.contains("غږیز ازمایښت")
        )
    }

    @Test
    fun cursorControlsAndOfflinePredictionsWorkAcrossAllLanguages() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val device = UiDevice.getInstance(instrumentation)
        device.executeShellCommand("ime enable $packageName/.KeyboardService")
        device.executeShellCommand("ime set $packageName/.KeyboardService")
        val editor = launchEditor(instrumentation, device)

        // Visible cursor controls must move the insertion point without changing text.
        tap(device, "English")
        instrumentation.runOnMainSync {
            editor.setText("ab")
            editor.setSelection(editor.text.length)
        }
        val cursorLeft = device.wait(
            Until.findObject(By.desc("کرسر یو ځای چپ لوري ته انتقال")),
            3_000
        )
        assertNotNull("Visible left cursor control is missing", cursorLeft)
        cursorLeft!!.click()
        tap(device, "q")
        assertTrue(
            "Left cursor control did not move the insertion point",
            editor.text.toString() == "aqb"
        )

        fun resetEditor() {
            instrumentation.runOnMainSync {
                editor.setText("")
                editor.setSelection(0)
            }
            device.waitForIdle()
        }

        // Predictions must use the offline dictionary for Pashto, Dari, Arabic and English.
        resetEditor()
        tap(device, "پښتو")
        "پوه".forEach { tap(device, it.toString()) }
        assertTrue(
            "Pashto offline dictionary suggestion was not shown",
            device.wait(Until.hasObject(By.text("پوهنتون")), 3_000)
        )

        resetEditor()
        tap(device, "دري")
        "دانش".forEach { tap(device, it.toString()) }
        assertTrue(
            "Dari offline dictionary suggestion was not shown",
            device.wait(Until.hasObject(By.text("دانشگاه")), 3_000)
        )

        resetEditor()
        tap(device, "عربي")
        "القر".forEach { tap(device, it.toString()) }
        assertTrue(
            "Arabic offline dictionary suggestion was not shown",
            device.wait(Until.hasObject(By.text("القرآن")), 3_000)
        )

        resetEditor()
        tap(device, "English")
        "key".forEach { tap(device, it.toString()) }
        assertTrue(
            "English offline dictionary suggestion was not shown",
            device.wait(Until.hasObject(By.text("keyboard")), 3_000)
        )
    }

    @Test
    fun completedWordLearningHonorsNoPersonalizedLearningFlag() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val device = UiDevice.getInstance(instrumentation)
        val context = instrumentation.targetContext
        val prefs = context.getSharedPreferences("SharafzaiSettings", 0)
        prefs.edit()
            .putBoolean("autoLearnWords", true)
            .remove("personalWords_2")
            .commit()

        device.executeShellCommand("ime enable $packageName/.KeyboardService")
        device.executeShellCommand("ime set $packageName/.KeyboardService")

        // Ordinary text fields may learn one completed word locally.
        launchEditor(instrumentation, device)
        tap(device, "English")
        "qzxvbn".forEach { tap(device, it.toString()) }
        tap(device, "✦ SUNDUS | سندس ✦")
        assertTrue(
            "Completed word was not learned in a normal text field",
            prefs.getStringSet("personalWords_2", emptySet()).orEmpty().contains("qzxvbn")
        )

        // The Android private-editor flag must prevent learning in the same keyboard.
        prefs.edit().remove("personalWords_2").commit()
        val privateEditor = launchEditor(instrumentation, device, privateEditor = true)
        tap(device, "English")
        "plmokn".forEach { tap(device, it.toString()) }
        tap(device, "✦ SUNDUS | سندس ✦")
        assertFalse(
            "Keyboard learned a word from an editor that forbids personalized learning",
            prefs.getStringSet("personalWords_2", emptySet()).orEmpty().contains("plmokn")
        )
        val micButton = device.wait(Until.findObject(By.text("🎙")), 3_000)
        assertNotNull("Voice control should remain visible", micButton)
        micButton!!.click()
        assertTrue(
            "Voice entry was not blocked in a private editor",
            device.wait(Until.hasObject(By.text("په پټنوم او ځانګړو خانو کې غږیز لیکل بند دي.")), 3_000)
        )
        assertNotNull(privateEditor)
    }
    @Test
    fun numericPinEditorShowsWorkingDigitPadWithoutLetterKeys() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val device = UiDevice.getInstance(instrumentation)
        device.executeShellCommand("ime enable $packageName/.KeyboardService")
        device.wakeUp()
        runCatching { device.executeShellCommand("wm dismiss-keyguard") }
        val intent = Intent(instrumentation.targetContext, KeyboardTestActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            .putExtra("numericEditor", true)
        val activity = instrumentation.startActivitySync(intent) as KeyboardTestActivity
        var editor: EditText? = null
        instrumentation.runOnMainSync {
            editor = activity.findViewById(android.R.id.edit)
            editor?.requestFocus()
            editor?.performClick()
        }
        assertNotNull("Numeric PIN test editor was not created", editor)
        val activeEditor = editor!!
        device.executeShellCommand("ime set $packageName/.KeyboardService")
        instrumentation.runOnMainSync { activity.requestKeyboardForTest() }
        assertTrue("SUNDUS keyboard did not appear for the numeric PIN field",
            device.wait(Until.hasObject(By.textContains("SUNDUS")), 30_000))
        listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0").forEach { digit ->
            assertNotNull("Numeric keypad digit is missing: $digit",
                device.wait(Until.findObject(By.text(digit)), 3_000))
        }
        assertTrue("Letter keys should be hidden in a numeric PIN field",
            device.findObject(By.desc("Letter a")) == null &&
                device.findObject(By.text("q")) == null)
        listOf("1", "2", "3", "4").forEach { digit ->
            val key = device.findObject(By.text(digit))
            assertNotNull("Could not find PIN digit $digit", key)
            key!!.click()
            instrumentation.waitForIdleSync()
        }
        assertTrue("Numeric keypad did not enter the PIN digits",
            activeEditor.text.toString().contains("1234"))
    }

}
