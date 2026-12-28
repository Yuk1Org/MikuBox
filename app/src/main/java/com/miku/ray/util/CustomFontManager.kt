package com.miku.ray.util

import android.content.Context
import android.graphics.Typeface
import android.graphics.fonts.Font
import android.net.Uri
import android.os.Build
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import com.miku.ray.AppConfig
import com.miku.ray.handler.MmkvManager
import java.io.File

object CustomFontManager {

    private const val TAG = "CustomFontManager"
    private const val FONT_DIR = "custom_font"
    internal val SUPPORTED_EXTENSIONS = setOf("ttf", "otf", "ttc")

    @Volatile
    private var cachedTypeface: Typeface? = null

    @Volatile
    private var cachedPath: String? = null

    private var originalDefault: Typeface? = null
    private var originalDefaultBold: Typeface? = null
    private var originalSansSerif: Typeface? = null
    private var originalSystemFontMap: Map<String, Typeface>? = null
    private var isOriginalCached = false

    private fun cacheOriginalFonts() {
        if (isOriginalCached) return
        isOriginalCached = true
        originalDefault = Typeface.DEFAULT
        originalDefaultBold = Typeface.DEFAULT_BOLD
        originalSansSerif = Typeface.SANS_SERIF
        try {
            val field = Typeface::class.java.getDeclaredField("sSystemFontMap")
            field.isAccessible = true
            @Suppress("UNCHECKED_CAST")
            val map = field.get(null) as? Map<String, Typeface>
            if (map != null) {
                originalSystemFontMap = HashMap(map)
            }
        } catch (e: Exception) {
        }
    }

    @Synchronized
    fun saveFontFile(context: Context, uri: Uri, displayName: String?): File? {
        val ext = displayName?.substringAfterLast('.', "")?.lowercase()
            ?.takeIf { it in SUPPORTED_EXTENSIONS } ?: "ttf"
        var staged: File? = null
        var destination: File? = null
        val moved = mutableListOf<Pair<File, File>>()
        return try {
            val dir = File(context.filesDir, FONT_DIR).apply { mkdirs() }
            staged = File(dir, ".font_pick_${System.nanoTime()}.$ext")
            context.contentResolver.openInputStream(uri)?.use { input ->
                staged.outputStream().use { output ->
                    ManagedAssetFiles.copyBounded(
                        input,
                        output,
                        ManagedAssetFiles.MAX_FONT_BYTES,
                        "Font",
                    )
                }
            } ?: return null
            val typeface = try {
                if (!isValidFontFile(staged)) null else Typeface.createFromFile(staged)
            } catch (_: Exception) {
                null
            }
            if (typeface == null || typeface == Typeface.DEFAULT) {
                staged.delete()
                return null
            }

            dir.listFiles()
                ?.filter { it.isFile && it != staged && !it.name.startsWith(".") }
                ?.forEachIndexed { index, old ->
                    val backup = File(dir, ".font_pick_backup_${System.nanoTime()}_$index")
                    check(old.renameTo(backup)) { "Unable to move existing font" }
                    moved += old to backup
                }

            val destFile = File(dir, "font.$ext")
            check(staged.renameTo(destFile)) { "Unable to install selected font" }
            destination = destFile
            moved.forEach { it.second.delete() }

            MmkvManager.encodeSettings(AppConfig.PREF_APP_FONT_CUSTOM_NAME, displayName ?: destFile.name)
            cachedTypeface = typeface
            cachedPath = destFile.absolutePath
            destFile
        } catch (_: Exception) {
            destination?.delete()
            moved.asReversed().forEach { (old, backup) ->
                if (backup.exists()) {
                    old.delete()
                    backup.renameTo(old)
                }
            }
            staged?.delete()
            null
        }
    }

    internal fun isValidFontFile(file: File): Boolean {
        if (!file.isFile || file.extension.lowercase() !in SUPPORTED_EXTENSIONS) return false
        return try {
            val header = ByteArray(4)
            file.inputStream().use { input ->
                if (input.read(header) != header.size) return false
            }
            val magic = header.joinToString("") { "%02x".format(it) }
            val knownHeader = magic in setOf("00010000", "4f54544f", "74746366", "74727565")
            if (!knownHeader) return false
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                Font.Builder(file).build()
            } else {
                val typeface = Typeface.createFromFile(file)
                if (typeface == null || typeface == Typeface.DEFAULT) return false
            }
            true
        } catch (_: Exception) {
            false
        }
    }

    @Synchronized
    fun restoreFontFile(context: Context, srcFile: File, displayName: String?): File? {
        if (!srcFile.isFile || srcFile.length() > ManagedAssetFiles.MAX_FONT_BYTES) return null
        val ext = srcFile.extension.lowercase()
        if (ext !in SUPPORTED_EXTENSIONS) return null

        var staged: File? = null
        var installed: File? = null
        val moved = mutableListOf<Pair<File, File>>()
        return try {
            val dir = File(context.filesDir, FONT_DIR).apply { mkdirs() }
            staged = File(dir, ".font_restore_${System.nanoTime()}.$ext")
            srcFile.copyTo(staged, overwrite = true)

            val typeface = try {
                if (!isValidFontFile(staged)) null else Typeface.createFromFile(staged)
            } catch (_: Exception) {
                null
            }
            if (typeface == null || typeface == Typeface.DEFAULT) {
                staged.delete()
                return null
            }

            dir.listFiles()
                ?.filter { it.isFile && it != staged && !it.name.startsWith(".") }
                ?.forEachIndexed { index, old ->
                    val backup = File(dir, ".font_backup_${System.nanoTime()}_$index")
                    check(old.renameTo(backup)) { "Unable to move existing font" }
                    moved += old to backup
                }

            val destFile = File(dir, "font.$ext")
            check(staged.renameTo(destFile)) { "Unable to install restored font" }
            installed = destFile
            moved.forEach { it.second.delete() }

            MmkvManager.encodeSettings(AppConfig.PREF_APP_FONT_CUSTOM_NAME, displayName ?: destFile.name)

            cachedTypeface = typeface
            cachedPath = destFile.absolutePath
            destFile
        } catch (_: Exception) {
            installed?.delete()
            moved.asReversed().forEach { (old, backup) ->
                if (backup.exists()) {
                    old.delete()
                    backup.renameTo(old)
                }
            }
            staged?.delete()
            null
        }
    }

    @Synchronized
    fun getFontFile(context: Context): File? {
        val dir = File(context.filesDir, FONT_DIR)
        val file = dir.listFiles()?.firstOrNull { it.isFile && !it.name.startsWith(".") }
        return file?.takeIf { it.exists() }
    }

    @Synchronized
    fun clearFont(context: Context) {
        File(context.filesDir, FONT_DIR).listFiles()?.forEach { it.delete() }
        MmkvManager.encodeSettings(AppConfig.PREF_APP_FONT_CUSTOM_NAME, "")
        cachedTypeface = null
        cachedPath = null
        restoreGlobalOverride()
    }

    fun getFontDisplayName(): String? =
    MmkvManager.decodeSettingsString(AppConfig.PREF_APP_FONT_CUSTOM_NAME)?.takeIf { it.isNotEmpty() }

    @Synchronized
    fun getTypeface(context: Context): Typeface? {
        val file = getFontFile(context) ?: return null

        cachedTypeface?.let { if (cachedPath == file.absolutePath) return it }

        return try {
            val typeface = Typeface.createFromFile(file)
            cachedTypeface = typeface
            cachedPath = file.absolutePath
            typeface
        } catch (e: Exception) {
            null
        }
    }

    fun applyGlobalOverride(context: Context) {
        getTypeface(context)?.let { applyGlobalOverride(it) }
    }

    fun applyGlobalOverride(typeface: Typeface) {
        cacheOriginalFonts()
        replaceStaticField("DEFAULT", typeface)
        replaceStaticField(
            "DEFAULT_BOLD",
            GoogleSansFlexManager.getBoldTypeface() ?: Typeface.create(typeface, Typeface.BOLD)
        )
        replaceStaticField("SANS_SERIF", typeface)
        replaceSystemFontMapEntries(typeface)
    }

    fun applyToViewTree(context: Context, root: View) {
        getTypeface(context)?.let { applyToViewTree(it, root) }
    }

    fun applyToViewTree(typeface: Typeface, root: View) {
        fun apply(view: View) {
            if (view is TextView) {
                val style = view.typeface?.style ?: Typeface.NORMAL
                view.typeface = Typeface.create(typeface, style)
            }
            if (view is ViewGroup) {
                for (index in 0 until view.childCount) {
                    apply(view.getChildAt(index))
                }
            }
        }

        apply(root)
    }

    fun restoreGlobalOverride() {
        if (!isOriginalCached) return
        originalDefault?.let { replaceStaticField("DEFAULT", it) }
        originalDefaultBold?.let { replaceStaticField("DEFAULT_BOLD", it) }
        originalSansSerif?.let { replaceStaticField("SANS_SERIF", it) }
        originalSystemFontMap?.let { originalMap ->
            try {
                val field = Typeface::class.java.getDeclaredField("sSystemFontMap")
                field.isAccessible = true
                field.set(null, originalMap)
            } catch (e: Exception) {
            }
        }
    }

    private fun replaceStaticField(fieldName: String, typeface: Typeface) {
        try {
            val field = Typeface::class.java.getDeclaredField(fieldName)
            field.isAccessible = true
            field.set(null, typeface)
        } catch (e: Exception) {
        }
    }

    private fun replaceSystemFontMapEntries(typeface: Typeface) {
        try {
            val field = Typeface::class.java.getDeclaredField("sSystemFontMap")
            field.isAccessible = true
            @Suppress("UNCHECKED_CAST")
            val map = field.get(null) as? Map<String, Typeface> ?: return
            val mutableMap = HashMap(map)
            listOf(
                "sans-serif", "sans-serif-medium", "sans-serif-light",
                "sans-serif-thin", "sans-serif-black", "sans-serif-condensed",
                "normal", "default"
            ).forEach { mutableMap[it] = typeface }
            field.set(null, mutableMap)
        } catch (e: Exception) {
        }
    }
}
