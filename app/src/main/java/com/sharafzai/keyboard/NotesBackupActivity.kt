package com.sharafzai.keyboard

import android.app.Activity
import android.os.Bundle
import android.util.AtomicFile
import android.widget.Toast
import android.content.Intent
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream

/**
 * SAF-based export/import for SUNDUS notes and personal keyboard data.
 * Export creates a portable JSON file. Import validates the complete file before
 * replacing data and preserves the current notes and settings for recovery.
 */
class NotesBackupActivity : Activity() {

    companion object {
        const val EXTRA_MODE = "notes_backup_mode"
        const val MODE_EXPORT = "export"
        const val MODE_IMPORT = "import"
        private const val REQUEST_CREATE = 7101
        private const val REQUEST_OPEN = 7102
        private const val MAX_BACKUP_BYTES = 20 * 1024 * 1024
        private const val MAX_NOTE_CHARS = 100_000
    }

    private val notesFile by lazy { AtomicFile(File(filesDir, "sundus_notes_v2.json")) }
    private val backupFile by lazy { AtomicFile(File(filesDir, "sundus_notes_v2.backup")) }
    private var mode: String = MODE_EXPORT

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        mode = intent.getStringExtra(EXTRA_MODE) ?: MODE_EXPORT
        when (mode) {
            MODE_EXPORT -> createExportFile()
            MODE_IMPORT -> openBackupFile()
            else -> finishWithMessage("د بیک‌اپ غوښتنه ناسمه ده")
        }
    }

    private fun createExportFile() {
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "application/json"
            putExtra(Intent.EXTRA_TITLE, "SUNDUS-Full-Backup.json")
        }
        startActivityForResult(intent, REQUEST_CREATE)
    }

    private fun openBackupFile() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("application/json", "text/json", "text/plain"))
        }
        startActivityForResult(intent, REQUEST_OPEN)
    }

    @Deprecated("Uses the platform document picker result for compatibility with minSdk 21")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK || data?.data == null) {
            finish()
            return
        }
        val uri = data.data!!
        when (requestCode) {
            REQUEST_CREATE -> exportTo(uri)
            REQUEST_OPEN -> importFrom(uri)
            else -> finish()
        }
    }

    private fun exportTo(uri: android.net.Uri) {
        try {
            val notes = readCurrentNotes()
            val root = JSONObject()
                .put("format", "SUNDUS_FULL_BACKUP")
                .put("version", 2)
                .put("exportedAt", System.currentTimeMillis())
                .put("preferences", encodePreferences())
                .put("notes", notes)
            contentResolver.openOutputStream(uri, "wt")?.use { output ->
                output.write(root.toString(2).toByteArray(Charsets.UTF_8))
                output.flush()
            } ?: throw IllegalStateException("د ټاکل شوي فایل لیکل ممکن نه شول")
            finishWithMessage("بشپړ بیک‌اپ په بریالیتوب صادر شو")
        } catch (error: Exception) {
            finishWithMessage("بیک‌اپ صادر نه شو: ${error.message ?: "نامعلومه ستونزه"}")
        }
    }

    private fun importFrom(uri: android.net.Uri) {
        try {
            val bytes = contentResolver.openInputStream(uri)?.use { input ->
                val output = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                var total = 0
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    total += count
                    require(total <= MAX_BACKUP_BYTES) { "د بیک‌اپ فایل له ۲۰ MB څخه لوی دی" }
                    output.write(buffer, 0, count)
                }
                output.toByteArray()
            } ?: throw IllegalStateException("فایل لوستل کېدای نه شي")

            // Fully parse and validate before touching the current notes.
            val root = JSONObject(String(bytes, Charsets.UTF_8))
            val format = root.optString("format")
            val version = root.optInt("version")
            val isFullBackup = format == "SUNDUS_FULL_BACKUP" && version == 2
            val isLegacyNotesBackup = format == "SUNDUS_NOTES_BACKUP" && version == 1
            require(isFullBackup || isLegacyNotesBackup) { "د SUNDUS د بیک‌اپ بڼه یا نسخه نه پېژندل کېږي" }
            // Parse and validate all personal settings before changing any stored data.
            val incomingPreferences = if (isFullBackup) {
                decodePreferences(root.getJSONObject("preferences"))
            } else null
            val array = root.getJSONArray("notes")
            require(array.length() <= 10_000) { "په فایل کې د نوټونو شمېر له ټاکلي حد زیات دی" }
            val ids = HashSet<Long>()
            for (i in 0 until array.length()) {
                val note = array.getJSONObject(i)
                val id = note.getLong("id")
                val title = note.getString("title")
                val body = note.getString("body")
                require(ids.add(id)) { "په بیک‌اپ کې تکراري پېژندشمېره شته" }
                require(title.isNotBlank()) { "د یوه نوټ سرلیک تش دی" }
                require(body.isNotBlank() && body.length <= MAX_NOTE_CHARS) { "د یوه نوټ متن تش یا له ۱۰۰ زره تورو زیات دی" }
            }

            // Keep a byte-for-byte recovery copy of the current notes before replacement.
            val previousNotes = if (notesFile.baseFile.exists()) {
                notesFile.openRead().use { it.readBytes() }
            } else null
            if (previousNotes != null) writeAtomic(backupFile, previousNotes)

            val incoming = array.toString().toByteArray(Charsets.UTF_8)
            writeAtomic(notesFile, incoming)

            if (incomingPreferences != null) {
                val preferences = getSharedPreferences("SharafzaiSettings", MODE_PRIVATE)
                val previousPreferences: Map<String, Any> = preferences.all
                    .filterKeys { isBackupPreferenceKey(it) }
                    .mapNotNull { (key, value) -> value?.let { key to it } }
                    .toMap()
                if (!replaceBackupPreferences(incomingPreferences)) {
                    if (previousNotes != null) writeAtomic(notesFile, previousNotes) else notesFile.delete()
                    replaceBackupPreferences(previousPreferences)
                    throw IllegalStateException("شخصي تنظیمات خوندي نه شوې؛ پخواني معلومات بېرته وساتل شول")
                }
                sendBroadcast(Intent("com.sharafzai.keyboard.ACTION_SETTINGS_RESTORED").setPackage(packageName))
            }

            val restoredDetails = if (incomingPreferences == null) {
                "${array.length()} نوټونه"
            } else {
                "${array.length()} نوټونه او ${incomingPreferences.size} شخصي تنظیمات/ډاټا"
            }
            finishWithMessage("بیک‌اپ وارد شو؛ $restoredDetails بېرته خوندي شول")
        } catch (error: Exception) {
            finishWithMessage("بیک‌اپ وارد نه شو؛ د اوسنیو معلوماتو د ساتنې هڅه وشوه. ${error.message ?: ""}")
        }
    }

    private fun isBackupPreferenceKey(key: String): Boolean {
        val exactKeys = setOf(
            "language", "themeIndex", "keySizeLevel", "fontStyleIndex",
            "compactLayoutApplied", "numberRowEnabled", "nativeDigitsEnabled",
            "autoTextEnabled", "hapticEnabled", "soundEnabled", "keyPreviewEnabled",
            "autoLearnWords", "dhikrEnabled", "dhikrFontSize", "dhikrIntervalMs",
            "dhikrPosition", "preferredEmail", "savedPhrases", "clipboardFavorites",
            "clipboardHistoryEnabled", "clipboardHistoryV2", "keyboardNotesV1", "keySpeechEnabled"
        )
        return key in exactKeys ||
            Regex("(personalWords|dictionaryEntries|dictionaryHidden|autoText)_\\d+").matches(key) ||
            Regex("translationPairs_\\d+_\\d+").matches(key) ||
            Regex("notesDraft(Title|Body)_.+").matches(key)
    }

    private fun encodePreferences(): JSONObject {
        val encoded = JSONObject()
        val all = getSharedPreferences("SharafzaiSettings", MODE_PRIVATE).all
        all.forEach { (key, value) ->
            if (!isBackupPreferenceKey(key)) return@forEach
            val entry = JSONObject()
            when (value) {
                is String -> entry.put("type", "string").put("value", value)
                is Boolean -> entry.put("type", "boolean").put("value", value)
                is Int -> entry.put("type", "int").put("value", value)
                is Long -> entry.put("type", "long").put("value", value)
                is Float -> entry.put("type", "float").put("value", value.toDouble())
                is Set<*> -> {
                    val values = value.filterIsInstance<String>()
                    if (values.size != value.size) return@forEach
                    val array = JSONArray()
                    values.forEach { array.put(it) }
                    entry.put("type", "stringSet").put("value", array)
                }
                else -> return@forEach
            }
            encoded.put(key, entry)
        }
        return encoded
    }

    private fun decodePreferences(encoded: JSONObject): Map<String, Any> {
        require(encoded.length() <= 500) { "په بیک‌اپ کې د تنظیماتو شمېر له ټاکلي حد زیات دی" }
        val decoded = linkedMapOf<String, Any>()
        val keys = encoded.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            require(isBackupPreferenceKey(key)) { "په بیک‌اپ کې نامعتبر تنظیم وموندل شو" }
            val entry = encoded.getJSONObject(key)
            val value = entry.get("value")
            decoded[key] = when (entry.getString("type")) {
                "string" -> (value as? String)?.also {
                    require(it.length <= 1_000_000) { "په بیک‌اپ کې یو متن له ټاکلي حد زیات دی" }
                } ?: throw IllegalArgumentException("د تنظیم متن ناسمه بڼه لري")
                "boolean" -> value as? Boolean
                    ?: throw IllegalArgumentException("د تنظیم Boolean بڼه ناسمه ده")
                "int" -> entry.getInt("value")
                "long" -> entry.getLong("value")
                "float" -> entry.getDouble("value").toFloat()
                "stringSet" -> {
                    val array = entry.getJSONArray("value")
                    require(array.length() <= 10_000) { "په بیک‌اپ کې د کلمو شمېر له ټاکلي حد زیات دی" }
                    val values = HashSet<String>()
                    for (i in 0 until array.length()) {
                        val item = array.getString(i)
                        require(item.length <= 10_000) { "په بیک‌اپ کې یو ثبت شوی متن ډېر اوږد دی" }
                        values.add(item)
                    }
                    values
                }
                else -> throw IllegalArgumentException("د تنظیم ډول نه پېژندل کېږي")
            }
        }
        return decoded
    }

    private fun replaceBackupPreferences(values: Map<String, Any>): Boolean {
        val preferences = getSharedPreferences("SharafzaiSettings", MODE_PRIVATE)
        val editor = preferences.edit()
        preferences.all.keys.filter { isBackupPreferenceKey(it) }.forEach { editor.remove(it) }
        values.forEach { (key, value) ->
            if (!isBackupPreferenceKey(key)) return@forEach
            when (value) {
                is String -> editor.putString(key, value)
                is Boolean -> editor.putBoolean(key, value)
                is Int -> editor.putInt(key, value)
                is Long -> editor.putLong(key, value)
                is Float -> editor.putFloat(key, value)
                is Set<*> -> editor.putStringSet(key, value.filterIsInstance<String>().toMutableSet())
            }
        }
        return editor.commit()
    }

    private fun readCurrentNotes(): JSONArray {
        if (!notesFile.baseFile.exists()) return JSONArray()
        val raw = notesFile.openRead().bufferedReader(Charsets.UTF_8).use { it.readText() }
        return JSONArray(raw)
    }

    private fun writeAtomic(file: AtomicFile, bytes: ByteArray) {
        var stream: FileOutputStream? = null
        try {
            stream = file.startWrite()
            stream.write(bytes)
            file.finishWrite(stream)
        } catch (error: Exception) {
            if (stream != null) file.failWrite(stream)
            throw error
        }
    }

    private fun finishWithMessage(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
        finish()
    }
}
