package org.futo.inputmethod.fork.emojifont

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.fonts.Font
import android.graphics.fonts.FontFamily
import android.icu.lang.UCharacter
import android.icu.lang.UProperty
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily as ComposeFontFamily
import androidx.core.content.edit
import org.futo.inputmethod.latin.uix.isDirectBootUnlocked
import org.futo.inputmethod.latin.uix.theme.KeyDrawingConfiguration
import org.futo.inputmethod.latin.uix.withCustomFont
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * The user-supplied emoji font. Upstream code reaches this object only through the hooks declared
 * in fork/hooks.gradle.
 *
 * With no font enabled, every function here returns its input (or null/false), which leaves the
 * upstream behaviour in place.
 */
object EmojiFont {
    private const val TAG = "EmojiFont"
    private const val PREFS = "fork_emoji_font"
    private const val PREF_FILE = "file"
    private const val PREF_NAME = "name"
    private const val PREF_ENABLED = "enabled"

    private const val VS16 = "\uFE0F"
    private const val ZWJ = 0x200D
    private const val KEYCAP = 0x20E3
    private const val PROBE_EMOJI = "\uD83D\uDE00"

    class InvalidFontException(message: String) : Exception(message)

    private class Loaded(val typeface: Typeface, val coverage: FontCoverage) {
        private val paint = Paint().apply {
            typeface = this@Loaded.typeface
            textSize = 64f
        }
        private val resolved = ConcurrentHashMap<String, String>()

        /** The spelling of [text] that this font draws as one glyph, or null if it has none. */
        fun resolve(text: String): String? =
            resolved.getOrPut(text) { findDrawable(text) ?: "" }.ifEmpty { null }

        // Android prefers the system emoji font for "<emoji> U+FE0F" unless the custom font has a
        // variation sequence table, so the spelling without U+FE0F has to be tried first.
        private fun findDrawable(text: String): String? {
            val codePoints = text.codePoints().toArray()
            if (codePoints.none { it >= 0xA9 }) return null
            if (!codePoints.all { it == 0xFE0F || it == ZWJ || coverage.contains(it) }) return null

            return synchronized(paint) {
                listOf(text.replace(VS16, ""), text).firstOrNull {
                    it.isNotEmpty() && paint.hasGlyph(it)
                }
            }
        }
    }

    /** Changes whenever the font in use changes. Compose state, so reading it subscribes. */
    var revision by mutableIntStateOf(0)
        private set

    @Volatile private var initialized = false
    @Volatile private var loaded: Loaded? = null

    private fun Context.fontPrefs() =
        applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun Context.fontDir() = File(applicationContext.filesDir, "fork_emoji_font")

    private fun Context.fontFile(): File? =
        fontPrefs().getString(PREF_FILE, null)?.let { File(fontDir(), it) }?.takeIf { it.isFile }

    fun fontName(context: Context): String? =
        if (context.fontFile() == null) null else context.fontPrefs().getString(PREF_NAME, null)

    fun isEnabled(context: Context): Boolean =
        context.fontFile() != null && context.fontPrefs().getBoolean(PREF_ENABLED, true)

    private fun current(context: Context): Loaded? {
        if (initialized) return loaded
        // Credential-encrypted storage is unreadable before first unlock; try again later.
        if (!context.isDirectBootUnlocked) return null

        synchronized(this) {
            if (!initialized) {
                reload(context)
                // Callers may be composing, so notify from a fresh message.
                if (loaded != null) Handler(Looper.getMainLooper()).post { revision++ }
            }
        }
        return loaded
    }

    @Synchronized
    private fun reload(context: Context) {
        loaded = if (isEnabled(context)) {
            try {
                load(context, context.fontFile()!!)
            } catch (e: Exception) {
                Log.e(TAG, "Could not load the custom emoji font", e)
                null
            }
        } else {
            null
        }
        initialized = true
    }

    private fun load(context: Context, file: File): Loaded =
        Loaded(createTypeface(context, file), FontCoverage.read(file))

    private fun createTypeface(context: Context, file: File): Typeface {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return Typeface.createFromFile(file)

        val builder = Typeface.CustomFallbackBuilder(
            FontFamily.Builder(Font.Builder(file).build()).build()
        )
        // Upstream's bundled font, for emoji which neither the custom nor the system font has
        try {
            builder.addCustomFallback(
                FontFamily.Builder(
                    Font.Builder(context.assets, "fonts/NotoColorEmoji_api24.ttf").build()
                ).build()
            )
        } catch (e: Exception) {
            Log.w(TAG, "Bundled emoji font is unavailable", e)
        }
        return builder.setSystemFallback("sans-serif").build()
    }

    /**
     * Copies the font at [uri] into app storage and switches to it. Call off the main thread, then
     * call [notifyChanged] on it.
     */
    fun importFont(context: Context, uri: Uri) {
        val dir = context.fontDir().apply { mkdirs() }
        // A new name every time: the previous file may still be memory-mapped by live typefaces.
        val file = File(dir, "${System.currentTimeMillis()}.ttf")
        try {
            val input = context.contentResolver.openInputStream(uri)
                ?: throw InvalidFontException("Could not open the file")
            input.use { source -> file.outputStream().use { source.copyTo(it) } }
            validate(context, file)
        } catch (e: Exception) {
            file.delete()
            throw e
        }

        context.fontPrefs().edit(commit = true) {
            putString(PREF_FILE, file.name)
            putString(PREF_NAME, displayName(context, uri) ?: file.name)
            putBoolean(PREF_ENABLED, true)
        }
        dir.listFiles()?.filter { it != file }?.forEach { it.delete() }
        reload(context)
    }

    private fun validate(context: Context, file: File) {
        val font = load(context, file)
        val emoji = font.resolve(PROBE_EMOJI)
            ?: throw InvalidFontException("The font does not contain emoji")

        // Formats Android cannot rasterise (e.g. SVG-in-OpenType) load fine but draw nothing.
        val bitmap = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888)
        Canvas(bitmap).drawText(emoji, 8f, 72f, Paint().apply {
            typeface = font.typeface
            textSize = 64f
        })
        val pixels = IntArray(96 * 96)
        bitmap.getPixels(pixels, 0, 96, 0, 0, 96, 96)
        bitmap.recycle()
        if (pixels.all { it == 0 }) {
            throw InvalidFontException("Android cannot draw this font's emoji format")
        }
    }

    private fun displayName(context: Context, uri: Uri): String? = try {
        context.contentResolver
            .query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null }
    } catch (e: Exception) {
        null
    }

    fun setEnabled(context: Context, enabled: Boolean) {
        context.fontPrefs().edit(commit = true) { putBoolean(PREF_ENABLED, enabled) }
        reload(context)
    }

    fun remove(context: Context) {
        context.fontPrefs().edit(commit = true) { clear() }
        context.fontDir().deleteRecursively()
        reload(context)
    }

    /** Main thread only. */
    fun notifyChanged() {
        revision++
    }

    // Hook entry points

    /** The custom typeface, or null when upstream's own should be used. */
    @JvmStatic
    fun typeface(context: Context): Typeface? = current(context)?.typeface

    @JvmStatic
    fun covers(emoji: String): Boolean = loaded?.resolve(emoji) != null

    /** The spelling to draw. For display only: text sent to the editor keeps its original form. */
    @JvmStatic
    fun display(emoji: String): String = loaded?.resolve(emoji) ?: emoji

    @JvmStatic
    fun keyLabel(context: Context, label: String?): String? =
        if (usedOnKey(context, label)) display(label!!) else label

    @JvmStatic
    fun keyTypeface(context: Context, label: String?, original: Typeface): Typeface =
        if (usedOnKey(context, label)) typeface(context) ?: original else original

    @JvmStatic
    fun applyToKey(context: Context, key: KeyDrawingConfiguration): KeyDrawingConfiguration {
        val label = usedOnKey(context, key.label)
        val hint = usedOnKey(context, key.hintLabel)
        if (!label && !hint) return key

        return key.copy(
            label = keyLabel(context, key.label),
            textTypeface = keyTypeface(context, key.label, key.textTypeface),
            hintLabel = keyLabel(context, key.hintLabel),
            hintTypeface = keyTypeface(context, key.hintLabel, key.hintTypeface),
        )
    }

    // Emoji fonts also contain plain symbols such as ™ and ♥, which must stay text on symbol keys.
    private fun usedOnKey(context: Context, label: String?): Boolean {
        if (label.isNullOrEmpty() || label.all { it.code < 0xA9 }) return false
        if (current(context) == null || !looksLikeEmoji(label)) return false
        return covers(label)
    }

    private fun looksLikeEmoji(text: String): Boolean = text.codePoints().anyMatch {
        it == 0xFE0F || it == KEYCAP || it in 0x1F000..0x1FAFF ||
            (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
                UCharacter.hasBinaryProperty(it, UProperty.EMOJI_PRESENTATION))
    }
}

/** Upstream lets the theme's font win over [family]; a custom emoji font has to win over both. */
@Composable
fun suggestionStyle(style: TextStyle, word: String?, family: ComposeFontFamily?): TextStyle =
    if (family != null && word != null && EmojiFont.covers(word)) {
        style.copy(fontFamily = family)
    } else {
        style.withCustomFont(family)
    }
