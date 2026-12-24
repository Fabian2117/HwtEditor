package com.example.hwteditor

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color as AndroidColor
import android.net.Uri
import android.os.Bundle
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlin.math.abs

data class SavedThemeInfo(
    val file: File,
    val title: String,
    val sysColor: String?,
    val clockColor: String?,
    val dateColor: String?,
    val modified: Long
)

data class FolderThemeItem(
    val name: String,
    val uri: Uri,
    val size: Long
)

object ThemesFolderManager {
    private const val PREFS = "hwt_editor_prefs"
    private const val KEY_TREE = "themes_tree_uri"

    fun saveTreeUri(context: Context, uri: Uri) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY_TREE, uri.toString()).apply()
        try {
            context.contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )
        } catch (_: SecurityException) {}
    }

    fun getTreeUri(context: Context): Uri? {
        val s = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_TREE, null) ?: return null
        return Uri.parse(s)
    }

    fun queryDisplayName(context: Context, uri: Uri): String? {
        return try {
            context.contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME),
                null, null, null
            )?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        } catch (_: Exception) {
            null
        }
    }

    fun listHwt(context: Context, treeUri: Uri): List<FolderThemeItem> {
        val result = mutableListOf<FolderThemeItem>()
        try {
            val treeDocId = DocumentsContract.getTreeDocumentId(treeUri)
            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, treeDocId)
            val projection = arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE,
                DocumentsContract.Document.COLUMN_SIZE
            )
            context.contentResolver.query(childrenUri, projection, null, null, null)?.use { c ->
                while (c.moveToNext()) {
                    val docId = c.getString(0)
                    val name = c.getString(1) ?: continue
                    val mime = c.getString(2)
                    val size = if (c.isNull(3)) 0L else c.getLong(3)
                    if (mime != DocumentsContract.Document.MIME_TYPE_DIR &&
                        name.lowercase().endsWith(".hwt")
                    ) {
                        val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
                        result.add(FolderThemeItem(name, docUri, size))
                    }
                }
            }
        } catch (_: Exception) {}
        return result.sortedBy { it.name.lowercase() }
    }

    fun copyToCache(context: Context, docUri: Uri, outFile: File): Boolean {
        return try {
            context.contentResolver.openInputStream(docUri)?.use { input ->
                outFile.outputStream().use { output -> input.copyTo(output) }
            }
            outFile.exists() && outFile.length() > 0
        } catch (_: Exception) {
            false
        }
    }

    fun overwriteDocument(context: Context, docUri: Uri, sourceFile: File): Boolean {
        return try {
            val out = context.contentResolver.openOutputStream(docUri, "wt")
                ?: context.contentResolver.openOutputStream(docUri, "rwt")
                ?: context.contentResolver.openOutputStream(docUri, "w")
                ?: return false
            out.use { o ->
                sourceFile.inputStream().use { it.copyTo(o) }
                o.flush()
            }
            true
        } catch (_: Exception) {
            false
        }
    }

    fun backupOriginal(context: Context, docUri: Uri, name: String): File? {
        return try {
            val dir = File(context.getExternalFilesDir(null) ?: context.filesDir, "backups").apply { mkdirs() }
            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            val backup = File(dir, "${name.removeSuffix(".hwt")}_$stamp.hwt")
            copyToCache(context, docUri, backup)
            backup
        } catch (_: Exception) {
            null
        }
    }
}

object ThemeRepository {
    private const val PREFS = "hwt_editor_prefs"

    fun themesDir(context: Context): File =
        File(context.getExternalFilesDir(null) ?: context.filesDir, "saved_themes").apply { mkdirs() }

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private fun sysKey(fileName: String) = "sys_$fileName"
    private fun clockKey(fileName: String) = "clock_$fileName"
    private fun dateKey(fileName: String) = "date_$fileName"
    private fun titleKey(fileName: String) = "title_$fileName"

    fun saveTheme(
        context: Context,
        hwtFile: File,
        title: String,
        sysColor: String?,
        clockColor: String?,
        dateColor: String?,
        preferredFileName: String? = null
    ): File {
        val base = preferredFileName
            ?.takeIf { it.endsWith(".hwt", ignoreCase = true) }
            ?.removeSuffix(".hwt")
            ?.removeSuffix(".HWT")
            ?.takeIf { it.isNotBlank() }
            ?: title.replace(Regex("[^a-zA-Z0-9_\\- ]"), "_").trim().ifEmpty { "tema" }
        val dest = File(themesDir(context), "$base.hwt")
        hwtFile.copyTo(dest, overwrite = true)
        val p = prefs(context)
        p.edit()
            .putString(titleKey(dest.name), title)
            .putString(sysKey(dest.name), sysColor)
            .putString(clockKey(dest.name), clockColor)
            .putString(dateKey(dest.name), dateColor)
            .apply()
        return dest
    }

    fun updateMeta(
        context: Context,
        hwtFile: File,
        sysColor: String?,
        clockColor: String?,
        dateColor: String?
    ) {
        val p = prefs(context)
        p.edit()
            .putString(sysKey(hwtFile.name), sysColor)
            .putString(clockKey(hwtFile.name), clockColor)
            .putString(dateKey(hwtFile.name), dateColor)
            .apply()
    }

    fun listThemes(context: Context): List<SavedThemeInfo> {
        val p = prefs(context)
        val dir = themesDir(context)
        return dir.listFiles { f -> f.isFile && f.extension.equals("hwt", true) }
            ?.map { f ->
                SavedThemeInfo(
                    file = f,
                    title = p.getString(titleKey(f.name), null) ?: f.nameWithoutExtension,
                    sysColor = p.getString(sysKey(f.name), null),
                    clockColor = p.getString(clockKey(f.name), null),
                    dateColor = p.getString(dateKey(f.name), null),
                    modified = f.lastModified()
                )
            }
            ?.sortedByDescending { it.modified }
            ?: emptyList()
    }

    fun findMetaByTitle(context: Context, title: String): Triple<String?, String?, String?>? {
        val p = prefs(context)
        val dir = themesDir(context)
        val match = dir.listFiles { f -> f.isFile && f.extension.equals("hwt", true) }
            ?.firstOrNull { f ->
                p.getString(titleKey(f.name), null)?.equals(title, ignoreCase = true) == true
            } ?: return null
        return Triple(
            p.getString(sysKey(match.name), null),
            p.getString(clockKey(match.name), null),
            p.getString(dateKey(match.name), null)
        )
    }

    fun deleteTheme(context: Context, file: File) {
        file.delete()
        prefs(context).edit()
            .remove(sysKey(file.name))
            .remove(clockKey(file.name))
            .remove(dateKey(file.name))
            .remove(titleKey(file.name))
            .apply()
    }
}

object HwtManager {
    private val IMAGE_EXTS = setOf("png", "jpg", "jpeg", "webp", "bmp")

    private val COMPONENT_NAMES = setOf(
        "com.android.systemui",
        "com.android.settings",
        "framework-res",
        "framework-res-hwext",
        "com.huawei.android.launcher",
        "com.android.mms",
        "ohos.global.systemres"
    )

    private val KNOWN_BLUES = listOf(
        "FF007DFF", "FF007AFF", "FF0A59F7", "FF2196F3", "FF1E88E5",
        "FF2962FF", "FF3B82F6", "FF0066FF", "FF0080FF", "FF007FFF",
        "FF1890FF", "FF1A73E8", "FF4285F4", "FF007AFA", "FF0D6EFD",
        "FF007BFF", "FF2563EB", "FF4F7FFF", "FF3D7EFF", "FF007DFE",
        "FF007CFD", "FF007BFE", "FF047DFF", "FF0A7DFF", "FF1880FF",
        "FF297AFF", "FF0072FF", "FF006EFF"
    )

    data class ClockChangeResult(
        val textChanges: Int,
        val imageChanges: Int,
        val changedFiles: List<String>
    )

    fun extract(hwtFile: File, destDir: File) {
        if (destDir.exists()) destDir.deleteRecursively()
        destDir.mkdirs()
        ZipInputStream(FileInputStream(hwtFile)).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                val outFile = File(destDir, entry.name)
                if (!outFile.canonicalPath.startsWith(destDir.canonicalPath)) {
                    zis.closeEntry(); entry = zis.nextEntry; continue
                }
                if (entry.isDirectory) outFile.mkdirs()
                else {
                    outFile.parentFile?.mkdirs()
                    FileOutputStream(outFile).use { fos -> zis.copyTo(fos) }
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
    }

    fun repack(sourceDir: File, hwtFile: File) {
        hwtFile.parentFile?.mkdirs()
        ZipOutputStream(FileOutputStream(hwtFile)).use { zos ->
            zipDir(sourceDir, sourceDir, zos)
        }
    }

    private fun zipDir(root: File, current: File, zos: ZipOutputStream) {
        current.listFiles()?.sortedBy { it.name }?.forEach { file ->
            val rel = file.relativeTo(root).path.replace('\\', '/')
            if (file.isDirectory) {
                zos.putNextEntry(ZipEntry("$rel/"))
                zos.closeEntry()
                zipDir(root, file, zos)
            } else {
                zos.putNextEntry(ZipEntry(rel))
                FileInputStream(file).use { it.copyTo(zos) }
                zos.closeEntry()
            }
        }
    }

    fun listImages(dir: File): List<File> =
        dir.walkTopDown()
            .filter { it.isFile && it.extension.lowercase() in IMAGE_EXTS }
            .sortedBy { it.relativeTo(dir).path }
            .toList()

    fun findDescriptionXml(dir: File): File? =
        File(dir, "description.xml").takeIf { it.exists() }
            ?: dir.walkTopDown().firstOrNull {
                it.isFile && it.name.equals("description.xml", ignoreCase = true)
            }

    fun readThemeTitle(dir: File): String? {
        val f = findDescriptionXml(dir) ?: return null
        return try {
            val text = f.readText(Charsets.UTF_8)
            Regex("<title>(.*?)</title>", RegexOption.IGNORE_CASE)
                .find(text)?.groupValues?.get(1)?.trim()
        } catch (e: Exception) {
            null
        }
    }

    fun replaceImage(originalFile: File, newImageUri: Uri, context: Context) {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(originalFile.absolutePath, opts)
        val targetW = opts.outWidth.takeIf { it > 0 } ?: 512
        val targetH = opts.outHeight.takeIf { it > 0 } ?: 512

        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(newImageUri)?.use {
            BitmapFactory.decodeStream(it, null, bounds)
        }
        var sample = 1
        while ((bounds.outWidth / sample) > targetW * 2 ||
               (bounds.outHeight / sample) > targetH * 2) sample *= 2

        val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sample }
        val newBitmap = context.contentResolver.openInputStream(newImageUri)?.use {
            BitmapFactory.decodeStream(it, null, decodeOpts)
        } ?: return

        val scaled = Bitmap.createScaledBitmap(newBitmap, targetW, targetH, true)
        if (scaled != newBitmap) newBitmap.recycle()

        val format = when (originalFile.extension.lowercase()) {
            "jpg", "jpeg" -> Bitmap.CompressFormat.JPEG
            "webp" -> Bitmap.CompressFormat.WEBP
            else -> Bitmap.CompressFormat.PNG
        }
        FileOutputStream(originalFile).use { fos ->
            scaled.compress(format, 100, fos)
        }
        scaled.recycle()
    }

    fun parseHexColor(hex: String): Int? {
        val clean = hex.trim().removePrefix("#")
        return try {
            when (clean.length) {
                6 -> (0xFF000000.toInt()) or clean.toLong(16).toInt()
                8 -> clean.toLong(16).toInt()
                else -> null
            }
        } catch (e: Exception) {
            null
        }
    }

    private fun toHexRgb(color: Int): String =
        String.format(Locale.US, "%06X", color and 0xFFFFFF)

    private fun argbToLeBytes(color: Int): ByteArray {
        val a = (color ushr 24) and 0xFF
        val r = (color ushr 16) and 0xFF
        val g = (color ushr 8) and 0xFF
        val b = color and 0xFF
        return byteArrayOf(b.toByte(), g.toByte(), r.toByte(), a.toByte())
    }

    private fun isBlueCode(hex: String): Boolean {
        val u = hex.uppercase()
        if (u in KNOWN_BLUES) return true
        val rgb = u.takeLast(6)
        val r = rgb.substring(0, 2).toInt(16)
        val g = rgb.substring(2, 4).toInt(16)
        val b = rgb.substring(4, 6).toInt(16)
        return b > 180 && r < 90 && (b - r) > 110 && g < 190
    }

    private fun isWhiteOrLightCode(hex: String): Boolean {
        val rgb = hex.uppercase().takeLast(6)
        val r = rgb.substring(0, 2).toInt(16)
        val g = rgb.substring(2, 4).toInt(16)
        val b = rgb.substring(4, 6).toInt(16)
        val min = minOf(r, g, b)
        val max = maxOf(r, g, b)
        return min >= 175 && (max - min) <= 45
    }

    private fun isZipFile(file: File): Boolean {
        if (!file.exists() || file.length() < 4) return false
        return try {
            FileInputStream(file).use { fis ->
                val b = ByteArray(4)
                fis.read(b) == 4 &&
                    b[0] == 0x50.toByte() &&
                    b[1] == 0x4B.toByte() &&
                    b[2] == 0x03.toByte() &&
                    b[3] == 0x04.toByte()
            }
        } catch (e: Exception) {
            false
        }
    }

    private fun replaceTextColors(text: String, newRgb: String, prevRgb: String?): Pair<String, Int> {
        var count = 0
        val regex = Regex("#([0-9A-Fa-f]{6,8})")
        val replaced = regex.replace(text) { m ->
            val raw = m.groupValues[1]
            val rgbPart = raw.takeLast(6).uppercase()
            val matchesPrev = prevRgb != null && rgbPart.equals(prevRgb, ignoreCase = true)
            if (isBlueCode(raw) || matchesPrev) {
                count++
                if (raw.length == 8) {
                    val alpha = raw.substring(0, 2)
                    "#$alpha$newRgb"
                } else {
                    "#$newRgb"
                }
            } else m.value
        }
        return replaced to count
    }

    private fun replaceInTextFile(file: File, newRgb: String, prevRgb: String?): Int {
        return try {
            val original = file.readText(Charsets.UTF_8)
            val (updated, count) = replaceTextColors(original, newRgb, prevRgb)
            if (count > 0) file.writeText(updated, Charsets.UTF_8)
            count
        } catch (e: Exception) {
            0
        }
    }

    private fun replaceInBinaryFile(file: File, newColor: Int, prevColor: Int?): Int {
        return try {
            val bytes = file.readBytes()
            var count = 0
            val newBytes = argbToLeBytes(newColor)
            val targets = mutableListOf<Int>()
            for (blueHex in KNOWN_BLUES) targets.add(blueHex.toLong(16).toInt())
            if (prevColor != null) targets.add(prevColor)

            for (targetInt in targets.distinct()) {
                val target = argbToLeBytes(targetInt)
                var i = 0
                while (i <= bytes.size - 4) {
                    if (bytes[i] == target[0] && bytes[i + 1] == target[1] &&
                        bytes[i + 2] == target[2] && bytes[i + 3] == target[3]
                    ) {
                        bytes[i] = newBytes[0]; bytes[i + 1] = newBytes[1]
                        bytes[i + 2] = newBytes[2]; bytes[i + 3] = newBytes[3]
                        count++; i += 4
                    } else i++
                }
            }
            if (count > 0) file.writeBytes(bytes)
            count
        } catch (e: Exception) {
            0
        }
    }

    private fun processDirColors(dir: File, newRgb: String, prevRgb: String?, newColor: Int, prevColor: Int?): Int {
        var total = 0
        dir.walkTopDown().forEach { f ->
            if (f.isFile) {
                val ext = f.extension.lowercase()
                val name = f.name.lowercase()
                if (ext in setOf("xml", "json", "txt")) total += replaceInTextFile(f, newRgb, prevRgb)
                else if (name == "resources.arsc" || name.endsWith(".arsc")) total += replaceInBinaryFile(f, newColor, prevColor)
            }
        }
        return total
    }

    private fun processNestedZip(
        zipFile: File,
        tempRoot: File,
        newRgb: String,
        prevRgb: String?,
        newColor: Int,
        prevColor: Int?
    ): Int {
        var total = 0
        val work = File(tempRoot, "nested_" + zipFile.name.hashCode()).apply {
            if (exists()) deleteRecursively()
            mkdirs()
        }
        try {
            ZipInputStream(FileInputStream(zipFile)).use { zis ->
                var entry = zis.nextEntry
                while (entry != null) {
                    val outFile = File(work, entry.name)
                    if (!outFile.canonicalPath.startsWith(work.canonicalPath)) {
                        zis.closeEntry(); entry = zis.nextEntry; continue
                    }
                    if (entry.isDirectory) outFile.mkdirs()
                    else {
                        outFile.parentFile?.mkdirs()
                        FileOutputStream(outFile).use { fos -> zis.copyTo(fos) }
                    }
                    zis.closeEntry(); entry = zis.nextEntry
                }
            }
            total += processDirColors(work, newRgb, prevRgb, newColor, prevColor)
            if (total > 0) ZipOutputStream(FileOutputStream(zipFile)).use { zos -> zipDir(work, work, zos) }
        } catch (e: Exception) {
            total += replaceInBinaryFile(zipFile, newColor, prevColor)
        } finally {
            work.deleteRecursively()
        }
        return total
    }

    fun replaceAccentColor(
        themeDir: File,
        tempDir: File,
        newColorHex: String,
        previousColorHex: String? = null
    ): Int {
        val parsed = parseHexColor(newColorHex) ?: return 0
        val newRgb = toHexRgb(parsed)
        val prevParsed = previousColorHex?.let { parseHexColor(it) }
        val prevRgb = prevParsed?.let { toHexRgb(it) }

        if (tempDir.exists()) tempDir.deleteRecursively()
        tempDir.mkdirs()

        var total = 0
        themeDir.walkTopDown().forEach { file ->
            if (file.isFile) {
                val name = file.name
                val ext = file.extension.lowercase()
                if (name in COMPONENT_NAMES || (file.length() < 15_000_000 && isZipFile(file) && ext !in IMAGE_EXTS)) {
                    if (isZipFile(file)) total += processNestedZip(file, tempDir, newRgb, prevRgb, parsed, prevParsed)
                    else if (name in COMPONENT_NAMES) total += replaceInBinaryFile(file, parsed, prevParsed)
                } else if (ext in setOf("xml", "json", "txt") && name != "description.xml") {
                    total += replaceInTextFile(file, newRgb, prevRgb)
                }
            }
        }
        tempDir.deleteRecursively()
        return total
    }

    // ================= RELOJ =================

    private fun replaceClockTextColors(text: String, newRgb: String, prevRgb: String?): Pair<String, Int> {
        var count = 0
        val tagRegex = Regex(
            "(<color[^>]*name\\s*=\\s*\"[^\"]*(clock|time|hour|minute|keyguard|unlock)[^\"]*\"[^>]*>\\s*#)([0-9A-Fa-f]{6,8})(\\s*</color>)",
            RegexOption.IGNORE_CASE
        )
        var result = tagRegex.replace(text) { m ->
            val raw = m.groupValues[3]
            val rgbPart = raw.takeLast(6).uppercase()
            val matchesPrev = prevRgb != null && rgbPart.equals(prevRgb, ignoreCase = true)
            val isWhite = rgbPart == "FFFFFF"
            if (isWhite || matchesPrev || isBlueCode(raw)) {
                count++
                val prefix = m.groupValues[1]
                val suffix = m.groupValues[4]
                if (raw.length == 8) {
                    val alpha = raw.substring(0, 2)
                    "$prefix$alpha$newRgb$suffix"
                } else "$prefix$newRgb$suffix"
            } else m.value
        }

        if (prevRgb != null) {
            val hexRegex = Regex("#([0-9A-Fa-f]{6,8})")
            result = hexRegex.replace(result) { m ->
                val raw = m.groupValues[1]
                val rgbPart = raw.takeLast(6).uppercase()
                if (rgbPart.equals(prevRgb, ignoreCase = true)) {
                    count++
                    if (raw.length == 8) {
                        val alpha = raw.substring(0, 2)
                        "#$alpha$newRgb"
                    } else "#$newRgb"
                } else m.value
            }
        }
        return result to count
    }

    private fun processClockTextFile(file: File, newRgb: String, prevRgb: String?): Int {
        return try {
            val nameLower = file.name.lowercase()
            val pathLower = file.path.lowercase()
            val isClockFile = nameLower.contains("clock") ||
                nameLower.contains("time") ||
                nameLower.contains("keyguard") ||
                nameLower.contains("unlock") ||
                pathLower.contains("/unlock/")
            if (!isClockFile) return 0

            val original = file.readText(Charsets.UTF_8)
            val (updated, count) = replaceClockTextColors(original, newRgb, prevRgb)
            if (count > 0) file.writeText(updated, Charsets.UTF_8)
            count
        } catch (e: Exception) {
            0
        }
    }

    private fun isExcludedUnlockImage(name: String): Boolean {
        val n = name.lowercase()
        val bad = listOf(
            "wall", "bg", "background", "back", "fore", "frame", "char",
            "overlay", "cover", "preview", "banner", "pic", "photo", "image",
            "girl", "body", "person", "miku", "mask", "shadow", "flash",
            "camera", "torch", "light", "shortcut", "btn", "button", "icon",
            "widget", "step", "health", "heart", "music", "weather", "date_bg",
            "lock_bg", "unlock_bg", "screen", "shot"
        )
        return bad.any { n.contains(it) }
    }

    private fun isClockDigitFilename(name: String): Boolean {
        val n = name.lowercase()
        if (isExcludedUnlockImage(n)) return false
        if (n.contains("clock") || n.contains("time") || n.contains("hour") ||
            n.contains("minute") || n.contains("colon") || n.contains("digit") ||
            n.contains("number") || n.startsWith("num") || n.startsWith("am") ||
            n.startsWith("pm") || n.contains("_am") || n.contains("_pm") ||
            n.contains("zero") || n.contains("one") || n.contains("two") ||
            n.contains("three") || n.contains("four") || n.contains("five") ||
            n.contains("six") || n.contains("seven") || n.contains("eight") ||
            n.contains("nine")
        ) return true
        if (Regex("^[0-9]{1,2}\\.(png|webp)$").matches(n)) return true
        if (n == "colon.png" || n == "colon.webp" || n == "dot.png" || n == "dot.webp") return true
        return false
    }

    private fun recolorMonochromeSprite(
        file: File,
        targetColor: Int,
        prevColor: Int?,
        dateMode: Boolean
    ): Boolean {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return false

            var sample = 1
            while ((bounds.outWidth / sample) > 1600 || (bounds.outHeight / sample) > 1600) sample *= 2
            val opts = BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val bmp = BitmapFactory.decodeFile(file.absolutePath, opts) ?: return false

            val w = bmp.width
            val h = bmp.height
            val pixels = IntArray(w * h)
            bmp.getPixels(pixels, 0, w, 0, 0, w, h)

            var transparent = 0
            var opaque = 0
            var lightGray = 0
            var colorful = 0
            var prevMatches = 0

            val pr = if (prevColor != null) (prevColor ushr 16) and 0xFF else 0
            val pg = if (prevColor != null) (prevColor ushr 8) and 0xFF else 0
            val pb = if (prevColor != null) prevColor and 0xFF else 0

            for (px in pixels) {
                val a = (px ushr 24) and 0xFF
                if (a < 16) {
                    transparent++
                } else {
                    opaque++
                    val r = (px ushr 16) and 0xFF
                    val g = (px ushr 8) and 0xFF
                    val b = px and 0xFF
                    val max = maxOf(r, g, b)
                    val min = minOf(r, g, b)
                    if (min >= 150 && (max - min) <= 45) lightGray++
                    if ((max - min) > 60) colorful++
                    if (prevColor != null &&
                        abs(r - pr) <= 85 && abs(g - pg) <= 85 && abs(b - pb) <= 85
                    ) {
                        prevMatches++
                    }
                }
            }

            if (opaque == 0) { bmp.recycle(); return false }

            val transparentRatio = transparent.toFloat() / (w * h)
            val lightRatio = lightGray.toFloat() / opaque
            val colorfulRatio = colorful.toFloat() / opaque
            val prevRatio = if (opaque > 0) prevMatches.toFloat() / opaque else 0f

            val minTrans = if (dateMode) 0.08f else 0.18f
            val minLight = if (dateMode) 0.30f else 0.45f
            val maxColorful = if (dateMode) 0.18f else 0.12f

            val isDefaultSprite = transparentRatio >= minTrans && lightRatio >= minLight && colorfulRatio <= maxColorful
            val isPrevSprite = prevColor != null && transparentRatio >= 0.08f && prevRatio >= 0.12f

            if (!isDefaultSprite && !isPrevSprite) {
                bmp.recycle()
                return false
            }

            val tr = (targetColor ushr 16) and 0xFF
            val tg = (targetColor ushr 8) and 0xFF
            val tb = targetColor and 0xFF
            val prevLum = if (prevColor != null) {
                0.299f * pr + 0.587f * pg + 0.114f * pb
            } else 255f

            var changed = 0
            for (i in pixels.indices) {
                val px = pixels[i]
                val a = (px ushr 24) and 0xFF
                if (a < 16) continue

                val r = (px ushr 16) and 0xFF
                val g = (px ushr 8) and 0xFF
                val b = px and 0xFF
                val lum = 0.299f * r + 0.587f * g + 0.114f * b
                val max = maxOf(r, g, b)
                val min = minOf(r, g, b)
                val sat = max - min

                val matchesPrev = prevColor != null &&
                    abs(r - pr) <= 95 && abs(g - pg) <= 95 && abs(b - pb) <= 95

                if (sat <= 60 || matchesPrev) {
                    if (lum < 25f) continue
                    val denom = if (matchesPrev && prevLum > 20f) prevLum else 255f
                    val factor = (lum / denom).coerceIn(0f, 1.2f)
                    val nr = (tr * factor).toInt().coerceIn(0, 255)
                    val ng = (tg * factor).toInt().coerceIn(0, 255)
                    val nb = (tb * factor).toInt().coerceIn(0, 255)
                    pixels[i] = (a shl 24) or (nr shl 16) or (ng shl 8) or nb
                    if (nr != r || ng != g || nb != b) changed++
                }
            }

            if (changed == 0) { bmp.recycle(); return false }

            val outBitmap = Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888)
            bmp.recycle()

            val format = when (file.extension.lowercase()) {
                "jpg", "jpeg" -> Bitmap.CompressFormat.JPEG
                "webp" -> Bitmap.CompressFormat.WEBP
                else -> Bitmap.CompressFormat.PNG
            }
            FileOutputStream(file).use { fos -> outBitmap.compress(format, 100, fos) }
            outBitmap.recycle()
            true
        } catch (e: Exception) {
            false
        }
    }

    private fun processClockDir(
        dir: File,
        newRgb: String,
        prevRgb: String?,
        newColor: Int,
        prevColor: Int?,
        changedFiles: MutableList<String>
    ): ClockChangeResult {
        var textChanges = 0
        var imageChanges = 0

        dir.walkTopDown().forEach { f ->
            if (!f.isFile) return@forEach
            val ext = f.extension.lowercase()
            val name = f.name.lowercase()

            when {
                ext in setOf("xml", "json", "txt") -> {
                    val c = processClockTextFile(f, newRgb, prevRgb)
                    if (c > 0) {
                        textChanges += c
                        changedFiles.add(f.name)
                    }
                }
                ext in IMAGE_EXTS -> {
                    if (isClockDigitFilename(name)) {
                        if (recolorMonochromeSprite(f, newColor, prevColor, dateMode = false)) {
                            imageChanges++
                            changedFiles.add(f.name)
                        }
                    }
                }
            }
        }
        return ClockChangeResult(textChanges, imageChanges, changedFiles)
    }

    private fun processClockNestedZip(
        zipFile: File,
        tempRoot: File,
        newRgb: String,
        prevRgb: String?,
        newColor: Int,
        prevColor: Int?,
        changedFiles: MutableList<String>
    ): ClockChangeResult {
        var textChanges = 0
        var imageChanges = 0
        val work = File(tempRoot, "clock_" + zipFile.name.hashCode()).apply {
            if (exists()) deleteRecursively()
            mkdirs()
        }
        try {
            ZipInputStream(FileInputStream(zipFile)).use { zis ->
                var entry = zis.nextEntry
                while (entry != null) {
                    val outFile = File(work, entry.name)
                    if (!outFile.canonicalPath.startsWith(work.canonicalPath)) {
                        zis.closeEntry(); entry = zis.nextEntry; continue
                    }
                    if (entry.isDirectory) outFile.mkdirs()
                    else {
                        outFile.parentFile?.mkdirs()
                        FileOutputStream(outFile).use { fos -> zis.copyTo(fos) }
                    }
                    zis.closeEntry(); entry = zis.nextEntry
                }
            }

            val res = processClockDir(work, newRgb, prevRgb, newColor, prevColor, changedFiles)
            textChanges += res.textChanges
            imageChanges += res.imageChanges

            if (res.textChanges > 0 || res.imageChanges > 0) {
                ZipOutputStream(FileOutputStream(zipFile)).use { zos -> zipDir(work, work, zos) }
            }
        } catch (e: Exception) {
            // ignorar
        } finally {
            work.deleteRecursively()
        }
        return ClockChangeResult(textChanges, imageChanges, changedFiles)
    }

    fun replaceClockColor(
        themeDir: File,
        tempDir: File,
        newColorHex: String,
        previousColorHex: String? = null
    ): ClockChangeResult {
        val parsed = parseHexColor(newColorHex) ?: return ClockChangeResult(0, 0, emptyList())
        val newRgb = toHexRgb(parsed)
        val prevParsed = previousColorHex?.let { parseHexColor(it) }
        val prevRgb = prevParsed?.let { toHexRgb(it) }

        if (tempDir.exists()) tempDir.deleteRecursively()
        tempDir.mkdirs()

        var totalText = 0
        var totalImages = 0
        val changed = mutableListOf<String>()

        val unlockDir = File(themeDir, "unlock")
        if (unlockDir.exists()) {
            if (unlockDir.isDirectory) {
                val r = processClockDir(unlockDir, newRgb, prevRgb, parsed, prevParsed, changed)
                totalText += r.textChanges
                totalImages += r.imageChanges
            } else if (isZipFile(unlockDir)) {
                val r = processClockNestedZip(unlockDir, tempDir, newRgb, prevRgb, parsed, prevParsed, changed)
                totalText += r.textChanges
                totalImages += r.imageChanges
            }
        }

        themeDir.listFiles()?.forEach { file ->
            if (file.isFile && file.name in COMPONENT_NAMES) {
                if (isZipFile(file)) {
                    val r = processClockNestedZip(file, tempDir, newRgb, prevRgb, parsed, prevParsed, changed)
                    totalText += r.textChanges
                    totalImages += r.imageChanges
                }
            }
        }

        themeDir.walkTopDown().forEach { f ->
            if (f.isFile && f.extension.lowercase() in setOf("xml", "json", "txt") &&
                f.name != "description.xml" &&
                !f.path.contains("/unlock/")
            ) {
                val c = processClockTextFile(f, newRgb, prevRgb)
                if (c > 0) {
                    totalText += c
                    changed.add(f.name)
                }
            }
        }

        tempDir.deleteRecursively()
        return ClockChangeResult(totalText, totalImages, changed.distinct())
    }

    // ================= FECHA =================

    private fun isExcludedDateImage(name: String): Boolean {
        val n = name.lowercase()
        val bad = listOf(
            "wall", "background", "back", "fore", "frame", "char",
            "overlay", "cover", "preview", "banner", "pic", "photo", "image",
            "girl", "body", "person", "miku", "mask", "shadow", "flash",
            "camera", "torch", "light", "shortcut", "btn", "button", "icon",
            "widget", "step", "health", "heart", "music", "weather", "screen", "shot"
        )
        if (n.contains("bg") || n.contains("wall") || n.contains("background")) return true
        return bad.any { n.contains(it) }
    }

    private fun isDateImageFilename(name: String): Boolean {
        val n = name.lowercase()
        if (isExcludedDateImage(n)) return false
        return n.contains("date") || n.contains("week") || n.contains("month") ||
            n.contains("day") || n.contains("calendar") || n.contains("weekday") ||
            n.contains("lunar") || n.contains("solar")
    }

    private fun replaceDateHexInLine(line: String, newRgb: String, prevRgb: String?): Pair<String, Int> {
        var count = 0
        val lower = line.lowercase()
        if (lower.contains("background") || lower.contains("wallpaper") || lower.contains("bg_")) {
            return line to 0
        }
        val regex = Regex("#([0-9A-Fa-f]{6,8})")
        val replaced = regex.replace(line) { m ->
            val raw = m.groupValues[1]
            val rgbPart = raw.takeLast(6).uppercase()
            val matchesPrev = prevRgb != null && rgbPart.equals(prevRgb, ignoreCase = true)
            if (isWhiteOrLightCode(raw) || isBlueCode(raw) || matchesPrev) {
                count++
                if (raw.length == 8) {
                    val alpha = raw.substring(0, 2)
                    "#$alpha$newRgb"
                } else "#$newRgb"
            } else m.value
        }
        return replaced to count
    }

    private fun replaceDateTextColors(text: String, newRgb: String, prevRgb: String?): Pair<String, Int> {
        var count = 0

        // 1) Etiquetas/atributos de elementos con date/week/month/day/calendar y color/textColor/fillColor
        val attrRegex = Regex(
            "(<[^>]*(?:date|week|month|day|calendar|weekday|lunar|solar)[^>]*?(?:color|textColor|fillColor|foreground)\\s*=\\s*\"#)([0-9A-Fa-f]{6,8})(\")",
            RegexOption.IGNORE_CASE
        )
        var result = attrRegex.replace(text) { m ->
            val raw = m.groupValues[2]
            val rgbPart = raw.takeLast(6).uppercase()
            val matchesPrev = prevRgb != null && rgbPart.equals(prevRgb, ignoreCase = true)
            if (isWhiteOrLightCode(raw) || isBlueCode(raw) || matchesPrev) {
                count++
                val prefix = m.groupValues[1]
                val suffix = m.groupValues[3]
                if (raw.length == 8) {
                    val alpha = raw.substring(0, 2)
                    "$prefix$alpha$newRgb$suffix"
                } else "$prefix$newRgb$suffix"
            } else m.value
        }

        // 2) Etiquetas <color name="...date...">#...</color>
        val tagRegex = Regex(
            "(<color[^>]*name\\s*=\\s*\"[^\"]*(date|week|month|day|calendar|weekday|lunar|solar)[^\"]*\"[^>]*>\\s*#)([0-9A-Fa-f]{6,8})(\\s*</color>)",
            RegexOption.IGNORE_CASE
        )
        result = tagRegex.replace(result) { m ->
            val raw = m.groupValues[3]
            val rgbPart = raw.takeLast(6).uppercase()
            val matchesPrev = prevRgb != null && rgbPart.equals(prevRgb, ignoreCase = true)
            if (isWhiteOrLightCode(raw) || isBlueCode(raw) || matchesPrev) {
                count++
                val prefix = m.groupValues[1]
                val suffix = m.groupValues[4]
                if (raw.length == 8) {
                    val alpha = raw.substring(0, 2)
                    "$prefix$alpha$newRgb$suffix"
                } else "$prefix$newRgb$suffix"
            } else m.value
        }

        // 3) Líneas que contengan date/week/month/day/calendar (para Lua/JS/JSON/XML multilinea)
        val lines = result.split("\n")
        val outLines = lines.map { line ->
            val lower = line.lowercase()
            val hasDateWord = lower.contains("date") || lower.contains("week") ||
                lower.contains("month") || lower.contains("day") ||
                lower.contains("calendar") || lower.contains("weekday") ||
                lower.contains("lunar") || lower.contains("solar")
            if (hasDateWord) {
                val (newLine, c) = replaceDateHexInLine(line, newRgb, prevRgb)
                count += c
                newLine
            } else line
        }
        result = outLines.joinToString("\n")

        return result to count
    }

    private fun processDateTextFile(file: File, newRgb: String, prevRgb: String?, forceDateFile: Boolean): Int {
        return try {
            val nameLower = file.name.lowercase()
            val pathLower = file.path.lowercase()
            val isDateFile = forceDateFile ||
                nameLower.contains("date") ||
                nameLower.contains("week") ||
                nameLower.contains("month") ||
                nameLower.contains("day") ||
                nameLower.contains("calendar") ||
                nameLower.contains("unlock") ||
                pathLower.contains("/unlock/")
            if (!isDateFile) return 0

            val original = file.readText(Charsets.UTF_8)
            val (updated, count) = replaceDateTextColors(original, newRgb, prevRgb)
            if (count > 0) file.writeText(updated, Charsets.UTF_8)
            count
        } catch (e: Exception) {
            0
        }
    }

    private fun processDateDir(
        dir: File,
        newRgb: String,
        prevRgb: String?,
        newColor: Int,
        prevColor: Int?,
        changedFiles: MutableList<String>
    ): ClockChangeResult {
        var textChanges = 0
        var imageChanges = 0

        dir.walkTopDown().forEach { f ->
            if (!f.isFile) return@forEach
            val ext = f.extension.lowercase()
            val name = f.name.lowercase()

            when {
                ext in setOf("xml", "json", "txt", "lua", "js", "conf", "ini") -> {
                    val c = processDateTextFile(f, newRgb, prevRgb, forceDateFile = dir.name.contains("date"))
                    if (c > 0) {
                        textChanges += c
                        changedFiles.add(f.name)
                    }
                }
                ext in IMAGE_EXTS -> {
                    if (isDateImageFilename(name)) {
                        if (recolorMonochromeSprite(f, newColor, prevColor, dateMode = true)) {
                            imageChanges++
                            changedFiles.add(f.name)
                        }
                    }
                }
            }
        }
        return ClockChangeResult(textChanges, imageChanges, changedFiles)
    }

    private fun processDateNestedZip(
        zipFile: File,
        tempRoot: File,
        newRgb: String,
        prevRgb: String?,
        newColor: Int,
        prevColor: Int?,
        changedFiles: MutableList<String>
    ): ClockChangeResult {
        var textChanges = 0
        var imageChanges = 0
        val work = File(tempRoot, "date_" + zipFile.name.hashCode()).apply {
            if (exists()) deleteRecursively()
            mkdirs()
        }
        try {
            ZipInputStream(FileInputStream(zipFile)).use { zis ->
                var entry = zis.nextEntry
                while (entry != null) {
                    val outFile = File(work, entry.name)
                    if (!outFile.canonicalPath.startsWith(work.canonicalPath)) {
                        zis.closeEntry(); entry = zis.nextEntry; continue
                    }
                    if (entry.isDirectory) outFile.mkdirs()
                    else {
                        outFile.parentFile?.mkdirs()
                        FileOutputStream(outFile).use { fos -> zis.copyTo(fos) }
                    }
                    zis.closeEntry(); entry = zis.nextEntry
                }
            }

            val res = processDateDir(work, newRgb, prevRgb, newColor, prevColor, changedFiles)
            textChanges += res.textChanges
            imageChanges += res.imageChanges

            if (res.textChanges > 0 || res.imageChanges > 0) {
                ZipOutputStream(FileOutputStream(zipFile)).use { zos -> zipDir(work, work, zos) }
            }
        } catch (e: Exception) {
            // ignorar
        } finally {
            work.deleteRecursively()
        }
        return ClockChangeResult(textChanges, imageChanges, changedFiles)
    }

    fun replaceDateColor(
        themeDir: File,
        tempDir: File,
        newColorHex: String,
        previousColorHex: String? = null
    ): ClockChangeResult {
        val parsed = parseHexColor(newColorHex) ?: return ClockChangeResult(0, 0, emptyList())
        val newRgb = toHexRgb(parsed)
        val prevParsed = previousColorHex?.let { parseHexColor(it) }
        val prevRgb = prevParsed?.let { toHexRgb(it) }

        if (tempDir.exists()) tempDir.deleteRecursively()
        tempDir.mkdirs()

        var totalText = 0
        var totalImages = 0
        val changed = mutableListOf<String>()

        // 1) Carpeta unlock
        val unlockDir = File(themeDir, "unlock")
        if (unlockDir.exists()) {
            if (unlockDir.isDirectory) {
                val r = processDateDir(unlockDir, newRgb, prevRgb, parsed, prevParsed, changed)
                totalText += r.textChanges
                totalImages += r.imageChanges
            } else if (isZipFile(unlockDir)) {
                val r = processDateNestedZip(unlockDir, tempDir, newRgb, prevRgb, parsed, prevParsed, changed)
                totalText += r.textChanges
                totalImages += r.imageChanges
            }
        }

        // 2) Componentes del sistema que pueden contener la fecha del bloqueo
        themeDir.listFiles()?.forEach { file ->
            if (file.isFile && file.name in COMPONENT_NAMES) {
                if (isZipFile(file)) {
                    val r = processDateNestedZip(file, tempDir, newRgb, prevRgb, parsed, prevParsed, changed)
                    totalText += r.textChanges
                    totalImages += r.imageChanges
                }
            }
        }

        // 3) Archivos de texto sueltos del tema con referencias a fecha
        themeDir.walkTopDown().forEach { f ->
            if (f.isFile && f.extension.lowercase() in setOf("xml", "json", "txt", "lua", "js", "conf", "ini") &&
                f.name != "description.xml" &&
                !f.path.contains("/unlock/")
            ) {
                val c = processDateTextFile(f, newRgb, prevRgb, forceDateFile = false)
                if (c > 0) {
                    totalText += c
                    changed.add(f.name)
                }
            }
        }

        // 4) Imágenes con nombre de fecha fuera de unlock
        themeDir.walkTopDown().forEach { f ->
            if (f.isFile && f.extension.lowercase() in IMAGE_EXTS && !f.path.contains("/unlock/")) {
                if (isDateImageFilename(f.name)) {
                    if (recolorMonochromeSprite(f, parsed, prevParsed, dateMode = true)) {
                        totalImages++
                        changed.add(f.name)
                    }
                }
            }
        }

        tempDir.deleteRecursively()
        return ClockChangeResult(totalText, totalImages, changed.distinct())
    }
}

private fun parseComposeColor(hex: String): Color? {
    val clean = hex.trim().removePrefix("#")
    return try {
        when (clean.length) {
            6 -> Color((0xFF000000L or clean.toLong(16)).toInt())
            8 -> Color(clean.toLong(16).toInt())
            else -> null
        }
    } catch (e: Exception) {
        null
    }
}

private fun hsvToComposeColor(h: Float, s: Float, v: Float): Color {
    val argb = AndroidColor.HSVToColor(floatArrayOf(h.coerceIn(0f, 360f), s.coerceIn(0f, 1f), v.coerceIn(0f, 1f)))
    return Color(argb)
}

private fun argbToHexString(argb: Int): String =
    String.format(Locale.US, "#%08X", argb)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { MaterialTheme { EditorScreen(this) } }
    }
}

@Composable
fun HsvColorPickerDialog(
    title: String,
    description: String,
    confirmLabel: String,
    initialHex: String? = null,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit
) {
    val startArgb = initialHex?.let { HwtManager.parseHexColor(it) } ?: 0xFFE91E63.toInt()
    val startHsv = remember {
        FloatArray(3).also { AndroidColor.colorToHSV(startArgb, it) }
    }

    var hue by remember { mutableFloatStateOf(startHsv[0]) }
    var sat by remember { mutableFloatStateOf(startHsv[1]) }
    var value by remember { mutableFloatStateOf(startHsv[2]) }
    var hexText by remember {
        mutableStateOf(argbToHexString(0xFF000000.toInt() or (startArgb and 0xFFFFFF)))
    }

    val currentColor = hsvToComposeColor(hue, sat, value)
    val currentArgb = currentColor.toArgb()
    val r = (currentArgb ushr 16) and 0xFF
    val g = (currentArgb ushr 8) and 0xFF
    val b = currentArgb and 0xFF

    fun applyFromArgb(argb: Int) {
        val hsv = FloatArray(3)
        AndroidColor.colorToHSV(argb, hsv)
        hue = hsv[0]
        sat = hsv[1]
        value = hsv[2]
        val opaque = 0xFF000000.toInt() or (argb and 0xFFFFFF)
        hexText = argbToHexString(opaque)
    }

    val basicColors = listOf(
        0xFFFFFFFF.toInt(), 0xFF000000.toInt(), 0xFFF44336.toInt(), 0xFFE91E63.toInt(),
        0xFF9C27B0.toInt(), 0xFF673AB7.toInt(), 0xFF3F51B5.toInt(), 0xFF2196F3.toInt(),
        0xFF03A9F4.toInt(), 0xFF00BCD4.toInt(), 0xFF009688.toInt(), 0xFF4CAF50.toInt(),
        0xFF8BC34A.toInt(), 0xFFCDDC39.toInt(), 0xFFFFEB3B.toInt(), 0xFFFFC107.toInt(),
        0xFFFF9800.toInt(), 0xFFFF5722.toInt(), 0xFF795548.toInt(), 0xFF607D8B.toInt()
    )

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            shape = RoundedCornerShape(16.dp),
            tonalElevation = 6.dp
        ) {
            Column(
                modifier = Modifier
                    .padding(14.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                Text(title, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(4.dp))
                Text(description, fontSize = 11.sp)
                Spacer(Modifier.height(10.dp))

                var svSize by remember { mutableStateOf(IntSize.Zero) }
                val pureHue = hsvToComposeColor(hue, 1f, 1f)

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(170.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .border(1.dp, Color.Gray, RoundedCornerShape(10.dp))
                        .onSizeChanged { svSize = it }
                        .pointerInput(Unit) {
                            detectTapGestures { offset ->
                                if (svSize.width > 0 && svSize.height > 0) {
                                    sat = (offset.x / svSize.width).coerceIn(0f, 1f)
                                    value = 1f - (offset.y / svSize.height).coerceIn(0f, 1f)
                                    val argb = AndroidColor.HSVToColor(floatArrayOf(hue, sat, value))
                                    hexText = argbToHexString(0xFF000000.toInt() or (argb and 0xFFFFFF))
                                }
                            }
                        }
                        .pointerInput(Unit) {
                            detectDragGestures { change, _ ->
                                change.consume()
                                if (svSize.width > 0 && svSize.height > 0) {
                                    val pos = change.position
                                    sat = (pos.x / svSize.width).coerceIn(0f, 1f)
                                    value = 1f - (pos.y / svSize.height).coerceIn(0f, 1f)
                                    val argb = AndroidColor.HSVToColor(floatArrayOf(hue, sat, value))
                                    hexText = argbToHexString(0xFF000000.toInt() or (argb and 0xFFFFFF))
                                }
                            }
                        }
                ) {
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        drawRect(
                            brush = Brush.horizontalGradient(
                                colors = listOf(Color.White, pureHue)
                            ),
                            size = size
                        )
                        drawRect(
                            brush = Brush.verticalGradient(
                                colors = listOf(Color.Transparent, Color.Black)
                            ),
                            size = size
                        )
                        val cx = sat * size.width
                        val cy = (1f - value) * size.height
                        drawCircle(
                            color = Color.White,
                            radius = 9f,
                            center = Offset(cx, cy),
                            style = androidx.compose.ui.graphics.drawscope.Stroke(width = 4f)
                        )
                        drawCircle(
                            color = Color.Black,
                            radius = 10f,
                            center = Offset(cx, cy),
                            style = androidx.compose.ui.graphics.drawscope.Stroke(width = 2f)
                        )
                    }
                }

                Spacer(Modifier.height(10.dp))

                var hueWidth by remember { mutableFloatStateOf(1f) }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(28.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .border(1.dp, Color.Gray, RoundedCornerShape(14.dp))
                        .onSizeChanged { hueWidth = it.width.toFloat().coerceAtLeast(1f) }
                        .pointerInput(Unit) {
                            detectTapGestures { offset ->
                                hue = (offset.x / hueWidth).coerceIn(0f, 1f) * 360f
                                val argb = AndroidColor.HSVToColor(floatArrayOf(hue, sat, value))
                                hexText = argbToHexString(0xFF000000.toInt() or (argb and 0xFFFFFF))
                            }
                        }
                        .pointerInput(Unit) {
                            detectDragGestures { change, _ ->
                                change.consume()
                                hue = (change.position.x / hueWidth).coerceIn(0f, 1f) * 360f
                                val argb = AndroidColor.HSVToColor(floatArrayOf(hue, sat, value))
                                hexText = argbToHexString(0xFF000000.toInt() or (argb and 0xFFFFFF))
                            }
                        }
                ) {
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        drawRect(
                            brush = Brush.horizontalGradient(
                                colors = listOf(
                                    Color.Red, Color.Yellow, Color.Green,
                                    Color.Cyan, Color.Blue, Color.Magenta, Color.Red
                                )
                            ),
                            size = size
                        )
                        val hx = (hue / 360f) * size.width
                        drawCircle(
                            color = Color.White,
                            radius = 11f,
                            center = Offset(hx, size.height / 2f),
                            style = androidx.compose.ui.graphics.drawscope.Stroke(width = 4f)
                        )
                        drawCircle(
                            color = Color.Black,
                            radius = 12f,
                            center = Offset(hx, size.height / 2f),
                            style = androidx.compose.ui.graphics.drawscope.Stroke(width = 2f)
                        )
                    }
                }

                Spacer(Modifier.height(10.dp))

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Box(
                        modifier = Modifier
                            .size(54.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(currentColor)
                            .border(1.dp, Color.Gray, RoundedCornerShape(10.dp))
                    )
                    Spacer(Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = hexText.uppercase(),
                            fontWeight = FontWeight.Bold,
                            fontSize = 14.sp,
                            fontFamily = FontFamily.Monospace
                        )
                        Text(
                            text = "Hue: ${hue.toInt()}   Sat: ${(sat * 100).toInt()}%   Val: ${(value * 100).toInt()}%",
                            fontSize = 11.sp
                        )
                        Text(
                            text = "Red: $r   Green: $g   Blue: $b",
                            fontSize = 11.sp
                        )
                    }
                }

                Spacer(Modifier.height(10.dp))
                Text("Colores básicos", fontSize = 12.sp, fontWeight = FontWeight.Medium)
                Spacer(Modifier.height(4.dp))

                basicColors.chunked(10).forEach { rowColors ->
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        rowColors.forEach { argb ->
                            val c = Color(argb)
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(26.dp)
                                    .clip(RoundedCornerShape(4.dp))
                                    .background(c)
                                    .border(1.dp, Color.Gray, RoundedCornerShape(4.dp))
                                    .clickable { applyFromArgb(argb) }
                            )
                        }
                    }
                    Spacer(Modifier.height(4.dp))
                }

                Spacer(Modifier.height(6.dp))
                OutlinedTextField(
                    value = hexText,
                    onValueChange = { input ->
                        hexText = input
                        val parsed = HwtManager.parseHexColor(input)
                        if (parsed != null) applyFromArgb(parsed)
                    },
                    label = { Text("Código hex (#FFRRGGBB)") },
                    singleLine = true,
                    textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 13.sp),
                    modifier = Modifier.fillMaxWidth()
                )

                Spacer(Modifier.height(10.dp))
                Row(
                    horizontalArrangement = Arrangement.End,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    TextButton(onClick = onDismiss) { Text("Cancelar") }
                    Spacer(Modifier.width(8.dp))
                    Button(onClick = {
                        val finalHex = argbToHexString(0xFF000000.toInt() or (currentArgb and 0xFFFFFF))
                        onConfirm(finalHex)
                    }) {
                        Text(confirmLabel)
                    }
                }
            }
        }
    }
}

@Composable
fun SavedThemesDialog(
    themes: List<SavedThemeInfo>,
    onOpen: (SavedThemeInfo) -> Unit,
    onDelete: (SavedThemeInfo) -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Temas guardados en app (${themes.size})") },
        text = {
            if (themes.isEmpty()) {
                Text("Aún no has guardado temas en la biblioteca de la app.")
            } else {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    themes.forEach { info ->
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            tonalElevation = 2.dp,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 4.dp)
                        ) {
                            Column(modifier = Modifier.padding(10.dp)) {
                                Text(info.title, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                                Text(
                                    "${info.file.name} • ${info.file.length() / 1024} KB",
                                    fontSize = 10.sp
                                )
                                Spacer(Modifier.height(4.dp))
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    val sysColor = info.sysColor?.let { parseComposeColor(it) } ?: Color.LightGray
                                    val clockColor = info.clockColor?.let { parseComposeColor(it) } ?: Color.LightGray
                                    val dateColor = info.dateColor?.let { parseComposeColor(it) } ?: Color.LightGray
                                    Box(
                                        modifier = Modifier
                                            .size(14.dp)
                                            .clip(CircleShape)
                                            .background(sysColor)
                                            .border(1.dp, Color.Gray, CircleShape)
                                    )
                                    Spacer(Modifier.width(3.dp))
                                    Text("Sist", fontSize = 10.sp)
                                    Spacer(Modifier.width(6.dp))
                                    Box(
                                        modifier = Modifier
                                            .size(14.dp)
                                            .clip(CircleShape)
                                            .background(clockColor)
                                            .border(1.dp, Color.Gray, CircleShape)
                                    )
                                    Spacer(Modifier.width(3.dp))
                                    Text("Reloj", fontSize = 10.sp)
                                    Spacer(Modifier.width(6.dp))
                                    Box(
                                        modifier = Modifier
                                            .size(14.dp)
                                            .clip(CircleShape)
                                            .background(dateColor)
                                            .border(1.dp, Color.Gray, CircleShape)
                                    )
                                    Spacer(Modifier.width(3.dp))
                                    Text("Fecha", fontSize = 10.sp)
                                }
                                Spacer(Modifier.height(6.dp))
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Button(
                                        onClick = { onOpen(info) },
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                                    ) { Text("Abrir", fontSize = 12.sp) }
                                    OutlinedButton(
                                        onClick = { onDelete(info) },
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                                    ) { Text("Borrar", fontSize = 12.sp) }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Cerrar") }
        }
    )
}

@Composable
fun FolderThemesDialog(
    folderName: String,
    themes: List<FolderThemeItem>,
    onOpen: (FolderThemeItem) -> Unit,
    onChangeFolder: () -> Unit,
    onRefresh: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Temas en $folderName (${themes.size})") },
        text = {
            Column {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(
                        onClick = { onRefresh() },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                    ) { Text("Recargar", fontSize = 11.sp) }
                    OutlinedButton(
                        onClick = { onChangeFolder() },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                    ) { Text("Cambiar carpeta", fontSize = 11.sp) }
                }
                Spacer(Modifier.height(8.dp))
                if (themes.isEmpty()) {
                    Text("No se encontraron archivos .hwt en esta carpeta.")
                } else {
                    Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                        themes.forEach { item ->
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                tonalElevation = 2.dp,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 3.dp)
                                    .clickable { onOpen(item) }
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.padding(10.dp)
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(item.name, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                                        Text("${item.size / 1024} KB", fontSize = 10.sp)
                                    }
                                    Text("Abrir", fontSize = 11.sp, color = MaterialTheme.colorScheme.primary)
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Cerrar") }
        }
    )
}

@Composable
fun EditorScreen(activity: ComponentActivity) {
    val scope = rememberCoroutineScope()
    var extractedDir by remember { mutableStateOf<File?>(null) }
    var descFile by remember { mutableStateOf<File?>(null) }
    var images by remember { mutableStateOf<List<File>>(emptyList()) }
    var pendingTarget by remember { mutableStateOf<File?>(null) }
    var status by remember { mutableStateOf("Abre un .hwt o elige la carpeta Huawei/Themes") }
    var busy by remember { mutableStateOf(false) }
    var refreshKey by remember { mutableIntStateOf(0) }

    var activeThemeFile by remember { mutableStateOf<File?>(null) }
    var activeFolderDocUri by remember { mutableStateOf<Uri?>(null) }
    var activeFolderName by remember { mutableStateOf<String?>(null) }
    var activeSourceDocUri by remember { mutableStateOf<Uri?>(null) }
    var originalFileName by remember { mutableStateOf("mytheme.hwt") }

    var currentTitle by remember { mutableStateOf("mytheme") }
    var currentSysColor by remember { mutableStateOf<String?>(null) }
    var currentClockColor by remember { mutableStateOf<String?>(null) }
    var currentDateColor by remember { mutableStateOf<String?>(null) }

    var savedThemes by remember { mutableStateOf<List<SavedThemeInfo>>(emptyList()) }
    var showSavedDialog by remember { mutableStateOf(false) }

    var treeUri by remember { mutableStateOf<Uri?>(null) }
    var folderThemes by remember { mutableStateOf<List<FolderThemeItem>>(emptyList()) }
    var showFolderDialog by remember { mutableStateOf(false) }

    var showXmlDialog by remember { mutableStateOf(false) }
    var xmlContent by remember { mutableStateOf("") }
    var showSystemColorDialog by remember { mutableStateOf(false) }
    var showClockColorDialog by remember { mutableStateOf(false) }
    var showDateColorDialog by remember { mutableStateOf(false) }

    fun reloadSavedThemes() {
        savedThemes = ThemeRepository.listThemes(activity)
    }

    fun reloadFolderThemes() {
        val uri = treeUri
        folderThemes = if (uri != null) ThemesFolderManager.listHwt(activity, uri) else emptyList()
    }

    LaunchedEffect(Unit) {
        reloadSavedThemes()
        treeUri = ThemesFolderManager.getTreeUri(activity)
        reloadFolderThemes()
    }

    fun loadExtractedTheme(
        dest: File,
        internalFile: File?,
        folderDocUri: Uri?,
        folderDocName: String?,
        sourceDocUri: Uri?,
        originalName: String,
        fallbackTitle: String,
        sysColor: String?,
        clockColor: String?,
        dateColor: String?
    ) {
        extractedDir = dest
        descFile = HwtManager.findDescriptionXml(dest)
        images = HwtManager.listImages(dest)
        activeThemeFile = internalFile
        activeFolderDocUri = folderDocUri
        activeFolderName = folderDocName
        activeSourceDocUri = sourceDocUri
        originalFileName = originalName
        currentTitle = HwtManager.readThemeTitle(dest) ?: fallbackTitle
        currentSysColor = sysColor
        currentClockColor = clockColor
        currentDateColor = dateColor
        refreshKey++
        val source = when {
            folderDocName != null -> "Huawei/Themes: $folderDocName"
            sourceDocUri != null -> "Archivo: $originalName"
            internalFile != null -> "App: ${internalFile.name}"
            else -> "Archivo externo"
        }
        status = "${images.size} imágenes • $source"
    }

    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        ThemesFolderManager.saveTreeUri(activity, uri)
        treeUri = uri
        reloadFolderThemes()
        status = "Carpeta Themes vinculada (${folderThemes.size} temas)"
        showFolderDialog = true
    }

    fun openFolderTheme(item: FolderThemeItem) {
        scope.launch {
            busy = true
            status = "Abriendo ${item.name} desde Huawei/Themes..."
            try {
                val work = File(activity.cacheDir, "work").apply { mkdirs() }
                val tempHwt = File(work, "from_folder.hwt")
                val dest = File(work, "extracted")
                val ok = withContext(Dispatchers.IO) {
                    ThemesFolderManager.copyToCache(activity, item.uri, tempHwt)
                }
                if (!ok) {
                    status = "No se pudo leer ${item.name}"
                    return@launch
                }
                withContext(Dispatchers.IO) { HwtManager.extract(tempHwt, dest) }
                val detectedTitle = withContext(Dispatchers.IO) { HwtManager.readThemeTitle(dest) }
                    ?: item.name.removeSuffix(".hwt")
                val savedMeta = ThemeRepository.findMetaByTitle(activity, detectedTitle)
                loadExtractedTheme(
                    dest = dest,
                    internalFile = null,
                    folderDocUri = item.uri,
                    folderDocName = item.name,
                    sourceDocUri = null,
                    originalName = item.name,
                    fallbackTitle = detectedTitle,
                    sysColor = savedMeta?.first,
                    clockColor = savedMeta?.second,
                    dateColor = savedMeta?.third
                )
                showFolderDialog = false
            } catch (e: Exception) {
                status = "Error al abrir de Themes: ${e.message}"
            } finally {
                busy = false
            }
        }
    }

    fun openSavedTheme(info: SavedThemeInfo) {
        scope.launch {
            busy = true
            status = "Abriendo ${info.title}..."
            try {
                val work = File(activity.cacheDir, "work").apply { mkdirs() }
                val dest = File(work, "extracted")
                withContext(Dispatchers.IO) { HwtManager.extract(info.file, dest) }
                loadExtractedTheme(
                    dest = dest,
                    internalFile = info.file,
                    folderDocUri = null,
                    folderDocName = null,
                    sourceDocUri = null,
                    originalName = info.file.name,
                    fallbackTitle = info.title,
                    sysColor = info.sysColor,
                    clockColor = info.clockColor,
                    dateColor = info.dateColor
                )
                showSavedDialog = false
            } catch (e: Exception) {
                status = "Error al abrir tema guardado: ${e.message}"
            } finally {
                busy = false
            }
        }
    }

    val pickHwt = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode != Activity.RESULT_OK) return@rememberLauncherForActivityResult
        val uri = result.data?.data ?: return@rememberLauncherForActivityResult
        try {
            activity.contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )
        } catch (_: Exception) {}
        busy = true
        status = "Extrayendo tema..."
        scope.launch {
            try {
                val work = File(activity.cacheDir, "work").apply { mkdirs() }
                val hwt = File(work, "theme.hwt")
                val dest = File(work, "extracted")
                withContext(Dispatchers.IO) {
                    activity.contentResolver.openInputStream(uri)?.use { input ->
                        hwt.outputStream().use { input.copyTo(it) }
                    }
                    HwtManager.extract(hwt, dest)
                }
                val detectedTitle = withContext(Dispatchers.IO) { HwtManager.readThemeTitle(dest) } ?: "mytheme"
                val savedMeta = ThemeRepository.findMetaByTitle(activity, detectedTitle)
                val displayName = ThemesFolderManager.queryDisplayName(activity, uri)
                    ?: "${detectedTitle}.hwt"
                loadExtractedTheme(
                    dest = dest,
                    internalFile = null,
                    folderDocUri = null,
                    folderDocName = null,
                    sourceDocUri = uri,
                    originalName = displayName,
                    fallbackTitle = detectedTitle,
                    sysColor = savedMeta?.first,
                    clockColor = savedMeta?.second,
                    dateColor = savedMeta?.third
                )
            } catch (e: Exception) {
                status = "Error: ${e.message}"
            } finally {
                busy = false
            }
        }
    }

    fun launchOpenHwt() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            addFlags(
                Intent.FLAG_GRANT_READ_URI_PERMISSION or
                Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
            )
        }
        pickHwt.launch(intent)
    }

    val pickImage = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        val target = pendingTarget ?: return@rememberLauncherForActivityResult
        busy = true
        status = "Reemplazando ${target.name}..."
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    HwtManager.replaceImage(target, uri, activity.applicationContext)
                }
                refreshKey++
                status = "Reemplazada: ${target.name}"
            } catch (e: Exception) {
                status = "Error: ${e.message}"
            } finally {
                busy = false
            }
        }
    }

    val saveHwt = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        val dir = extractedDir ?: return@rememberLauncherForActivityResult
        busy = true
        status = "Exportando copia .hwt..."
        scope.launch {
            try {
                val outHwt = File(activity.cacheDir, "work/theme_out.hwt")
                val titleForSave = HwtManager.readThemeTitle(dir) ?: currentTitle
                withContext(Dispatchers.IO) {
                    HwtManager.repack(dir, outHwt)
                    activity.contentResolver.openOutputStream(uri)?.use { out ->
                        outHwt.inputStream().use { it.copyTo(out) }
                    }
                    val internal = ThemeRepository.saveTheme(
                        activity,
                        outHwt,
                        titleForSave,
                        currentSysColor,
                        currentClockColor,
                        currentDateColor,
                        preferredFileName = originalFileName
                    )
                    activeThemeFile = internal
                    currentTitle = titleForSave
                }
                reloadSavedThemes()
                status = "Copia exportada y guardada en app ✅ ($titleForSave)"
            } catch (e: Exception) {
                status = "Error al exportar: ${e.message}"
            } finally {
                busy = false
            }
        }
    }

    fun saveToAppOnly() {
        val dir = extractedDir ?: return
        scope.launch {
            busy = true
            status = "Guardando en biblioteca de la app..."
            try {
                val outHwt = File(activity.cacheDir, "work/theme_app.hwt")
                val titleNow = HwtManager.readThemeTitle(dir) ?: currentTitle
                withContext(Dispatchers.IO) {
                    HwtManager.repack(dir, outHwt)
                    val saved = ThemeRepository.saveTheme(
                        activity,
                        outHwt,
                        titleNow,
                        currentSysColor,
                        currentClockColor,
                        currentDateColor,
                        preferredFileName = originalFileName
                    )
                    activeThemeFile = saved
                }
                currentTitle = titleNow
                reloadSavedThemes()
                status = "Guardado en app ✅ (${activeThemeFile?.name})"
            } catch (e: Exception) {
                status = "Error al guardar en app: ${e.message}"
            } finally {
                busy = false
            }
        }
    }

    fun overwriteTheme() {
        val dir = extractedDir ?: return
        scope.launch {
            busy = true
            status = "Sobrescribiendo tema..."
            try {
                val outHwt = File(activity.cacheDir, "work/theme_overwrite.hwt")
                val titleNow = HwtManager.readThemeTitle(dir) ?: currentTitle
                withContext(Dispatchers.IO) { HwtManager.repack(dir, outHwt) }

                var overwrittenTarget: String? = null
                var backupName: String? = null

                val directUri = activeFolderDocUri ?: activeSourceDocUri
                val directName = activeFolderName ?: originalFileName

                if (directUri != null) {
                    val ok = withContext(Dispatchers.IO) {
                        val b = ThemesFolderManager.backupOriginal(activity, directUri, directName)
                        backupName = b?.name
                        ThemesFolderManager.overwriteDocument(activity, directUri, outHwt)
                    }
                    if (ok) overwrittenTarget = directName
                }

                if (overwrittenTarget == null && treeUri != null) {
                    val match = withContext(Dispatchers.IO) {
                        ThemesFolderManager.listHwt(activity, treeUri!!)
                            .firstOrNull { it.name.equals(originalFileName, ignoreCase = true) }
                    }
                    if (match != null) {
                        val ok = withContext(Dispatchers.IO) {
                            val b = ThemesFolderManager.backupOriginal(activity, match.uri, match.name)
                            backupName = b?.name
                            ThemesFolderManager.overwriteDocument(activity, match.uri, outHwt)
                        }
                        if (ok) {
                            overwrittenTarget = match.name
                            activeFolderDocUri = match.uri
                            activeFolderName = match.name
                        }
                    }
                }

                if (overwrittenTarget == null) {
                    val internalTarget = activeThemeFile
                        ?: File(ThemeRepository.themesDir(activity), originalFileName)
                            .takeIf { it.exists() }
                    if (internalTarget != null && internalTarget.exists()) {
                        withContext(Dispatchers.IO) {
                            outHwt.copyTo(internalTarget, overwrite = true)
                            ThemeRepository.updateMeta(
                                activity,
                                internalTarget,
                                currentSysColor,
                                currentClockColor,
                                currentDateColor
                            )
                        }
                        activeThemeFile = internalTarget
                        overwrittenTarget = internalTarget.name
                    }
                }

                val internalFile = withContext(Dispatchers.IO) {
                    val f = ThemeRepository.saveTheme(
                        activity,
                        outHwt,
                        titleNow,
                        currentSysColor,
                        currentClockColor,
                        currentDateColor,
                        preferredFileName = originalFileName
                    )
                    activeThemeFile = f
                    f
                }

                currentTitle = titleNow
                reloadSavedThemes()
                reloadFolderThemes()

                status = if (overwrittenTarget != null) {
                    val b = backupName?.let { " • Backup: $it" } ?: ""
                    "Sobrescrito: $overwrittenTarget ✅$b"
                } else {
                    "Guardado en app (${internalFile.name}) ✅ Vincula Huawei/Themes para sobrescribir ahí"
                }
            } catch (e: Exception) {
                status = "Error al sobrescribir: ${e.message}"
            } finally {
                busy = false
            }
        }
    }

    if (showSavedDialog) {
        SavedThemesDialog(
            themes = savedThemes,
            onOpen = { openSavedTheme(it) },
            onDelete = { info ->
                ThemeRepository.deleteTheme(activity, info.file)
                if (activeThemeFile == info.file) activeThemeFile = null
                reloadSavedThemes()
            },
            onDismiss = { showSavedDialog = false }
        )
    }

    if (showFolderDialog) {
        FolderThemesDialog(
            folderName = "Huawei/Themes",
            themes = folderThemes,
            onOpen = { openFolderTheme(it) },
            onChangeFolder = { pickFolder.launch(null) },
            onRefresh = { reloadFolderThemes() },
            onDismiss = { showFolderDialog = false }
        )
    }

    if (showXmlDialog) {
        AlertDialog(
            onDismissRequest = { showXmlDialog = false },
            title = { Text("Editar description.xml") },
            text = {
                Column {
                    Text(
                        "Cambia <title> y <title-cn> por un nombre único si quieres que aparezca distinto en la app de Temas.",
                        fontSize = 11.sp,
                        modifier = Modifier.padding(bottom = 6.dp)
                    )
                    OutlinedTextField(
                        value = xmlContent,
                        onValueChange = { xmlContent = it },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 180.dp, max = 360.dp)
                            .verticalScroll(rememberScrollState()),
                        textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 12.sp)
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val f = descFile ?: return@TextButton
                    busy = true
                    status = "Guardando description.xml..."
                    showXmlDialog = false
                    scope.launch {
                        try {
                            withContext(Dispatchers.IO) { f.writeText(xmlContent, Charsets.UTF_8) }
                            currentTitle = HwtManager.readThemeTitle(extractedDir!!) ?: currentTitle
                            status = "description.xml actualizado ✅ ($currentTitle)"
                        } catch (e: Exception) {
                            status = "Error al guardar XML: ${e.message}"
                        } finally { busy = false }
                    }
                }) { Text("Guardar XML") }
            },
            dismissButton = { TextButton(onClick = { showXmlDialog = false }) { Text("Cancelar") } }
        )
    }

    if (showSystemColorDialog) {
        HsvColorPickerDialog(
            title = "Color de acento del sistema",
            description = "Cambia SystemUI/Ajustes (Panel de control, interruptores, anillo de pasos, etc.).",
            confirmLabel = "Aplicar",
            initialHex = currentSysColor,
            onDismiss = { showSystemColorDialog = false },
            onConfirm = { hex ->
                val dir = extractedDir
                if (dir == null) return@HsvColorPickerDialog
                showSystemColorDialog = false
                busy = true
                status = "Cambiando color del sistema..."
                val prev = currentSysColor
                scope.launch {
                    try {
                        val changes = withContext(Dispatchers.IO) {
                            HwtManager.replaceAccentColor(dir, File(activity.cacheDir, "tmp_color"), hex, prev)
                        }
                        currentSysColor = hex
                        status = if (changes > 0)
                            "Sistema actualizado ($changes cambios) ✅"
                        else
                            "No se encontraron colores anteriores para reemplazar"
                    } catch (e: Exception) {
                        status = "Error al cambiar color: ${e.message}"
                    } finally { busy = false }
                }
            }
        )
    }

    if (showClockColorDialog) {
        HsvColorPickerDialog(
            title = "Color de los números del reloj",
            description = "Cambia solo los dígitos/sprites del reloj de bloqueo. No toca el fondo.",
            confirmLabel = "Aplicar",
            initialHex = currentClockColor,
            onDismiss = { showClockColorDialog = false },
            onConfirm = { hex ->
                val dir = extractedDir
                if (dir == null) return@HsvColorPickerDialog
                showClockColorDialog = false
                busy = true
                status = "Cambiando color del reloj..."
                val prev = currentClockColor
                scope.launch {
                    try {
                        val res = withContext(Dispatchers.IO) {
                            HwtManager.replaceClockColor(dir, File(activity.cacheDir, "tmp_clock"), hex, prev)
                        }
                        currentClockColor = hex
                        refreshKey++
                        status = if (res.textChanges > 0 || res.imageChanges > 0) {
                            val files = res.changedFiles.take(4).joinToString(", ")
                            "Reloj actualizado: ${res.imageChanges} img, ${res.textChanges} XML ($files) ✅"
                        } else {
                            "No se encontraron dígitos o XML del reloj para cambiar"
                        }
                    } catch (e: Exception) {
                        status = "Error al cambiar reloj: ${e.message}"
                    } finally { busy = false }
                }
            }
        )
    }

    if (showDateColorDialog) {
        HsvColorPickerDialog(
            title = "Color de la fecha en bloqueo",
            description = "Cambia el texto/imagen de la fecha (día, semana, mes) en la pantalla de bloqueo. No toca el fondo.",
            confirmLabel = "Aplicar",
            initialHex = currentDateColor,
            onDismiss = { showDateColorDialog = false },
            onConfirm = { hex ->
                val dir = extractedDir
                if (dir == null) return@HsvColorPickerDialog
                showDateColorDialog = false
                busy = true
                status = "Cambiando color de la fecha..."
                val prev = currentDateColor
                scope.launch {
                    try {
                        val res = withContext(Dispatchers.IO) {
                            HwtManager.replaceDateColor(dir, File(activity.cacheDir, "tmp_date"), hex, prev)
                        }
                        currentDateColor = hex
                        refreshKey++
                        status = if (res.textChanges > 0 || res.imageChanges > 0) {
                            val files = res.changedFiles.take(4).joinToString(", ")
                            "Fecha actualizada: ${res.imageChanges} img, ${res.textChanges} XML ($files) ✅"
                        } else {
                            "No se encontraron colores/imágenes de fecha para cambiar"
                        }
                    } catch (e: Exception) {
                        status = "Error al cambiar fecha: ${e.message}"
                    } finally { busy = false }
                }
            }
        )
    }

    Column(modifier = Modifier.fillMaxSize().padding(10.dp)) {
        Text(status, fontSize = 12.sp, modifier = Modifier.padding(bottom = 6.dp))

        if (extractedDir != null) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(bottom = 6.dp)
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Tema: $currentTitle",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium
                    )
                    Text(
                        text = "Archivo: $originalFileName" +
                            if (activeFolderDocUri != null) " (Huawei/Themes)" else "",
                        fontSize = 10.sp
                    )
                }
                val sysC = currentSysColor?.let { parseComposeColor(it) } ?: Color.LightGray
                val clkC = currentClockColor?.let { parseComposeColor(it) } ?: Color.LightGray
                val dtC = currentDateColor?.let { parseComposeColor(it) } ?: Color.LightGray
                Box(
                    modifier = Modifier
                        .size(14.dp)
                        .clip(CircleShape)
                        .background(sysC)
                        .border(1.dp, Color.Gray, CircleShape)
                )
                Spacer(Modifier.width(3.dp))
                Text("Sist", fontSize = 10.sp)
                Spacer(Modifier.width(6.dp))
                Box(
                    modifier = Modifier
                        .size(14.dp)
                        .clip(CircleShape)
                        .background(clkC)
                        .border(1.dp, Color.Gray, CircleShape)
                )
                Spacer(Modifier.width(3.dp))
                Text("Reloj", fontSize = 10.sp)
                Spacer(Modifier.width(6.dp))
                Box(
                    modifier = Modifier
                        .size(14.dp)
                        .clip(CircleShape)
                        .background(dtC)
                        .border(1.dp, Color.Gray, CircleShape)
                )
                Spacer(Modifier.width(3.dp))
                Text("Fecha", fontSize = 10.sp)
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
            Button(
                onClick = {
                    if (treeUri == null) pickFolder.launch(null)
                    else {
                        reloadFolderThemes()
                        showFolderDialog = true
                    }
                },
                enabled = !busy,
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 6.dp)
            ) { Text("Huawei/Themes", fontSize = 11.sp) }

            OutlinedButton(
                onClick = {
                    reloadSavedThemes()
                    showSavedDialog = true
                },
                enabled = !busy,
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 6.dp)
            ) { Text("Guardados (${savedThemes.size})", fontSize = 11.sp) }
        }

        Spacer(modifier = Modifier.height(6.dp))

        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
            Button(
                onClick = { launchOpenHwt() },
                enabled = !busy,
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 6.dp)
            ) { Text("Abrir .hwt", fontSize = 11.sp) }

            OutlinedButton(
                onClick = {
                    val f = descFile
                    if (f != null && f.exists()) {
                        scope.launch {
                            xmlContent = withContext(Dispatchers.IO) { f.readText(Charsets.UTF_8) }
                            showXmlDialog = true
                        }
                    } else status = "No se encontró description.xml"
                },
                enabled = !busy && descFile != null,
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 6.dp)
            ) { Text("Editar XML", fontSize = 11.sp) }
        }

        Spacer(modifier = Modifier.height(6.dp))

        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
            OutlinedButton(
                onClick = { showSystemColorDialog = true },
                enabled = !busy && extractedDir != null,
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 6.dp)
            ) { Text("Color sistema", fontSize = 11.sp) }

            OutlinedButton(
                onClick = { showClockColorDialog = true },
                enabled = !busy && extractedDir != null,
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 6.dp)
            ) { Text("Color reloj", fontSize = 11.sp) }

            OutlinedButton(
                onClick = { showDateColorDialog = true },
                enabled = !busy && extractedDir != null,
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 6.dp)
            ) { Text("Color fecha", fontSize = 11.sp) }
        }

        Spacer(modifier = Modifier.height(6.dp))

        Button(
            onClick = { overwriteTheme() },
            enabled = !busy && extractedDir != null,
            modifier = Modifier.fillMaxWidth(),
            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary)
        ) {
            Text(
                if (activeFolderDocUri != null || activeSourceDocUri != null)
                    "Sobrescribir tema original ($originalFileName)"
                else "Sobrescribir tema",
                fontSize = 12.sp
            )
        }

        Spacer(modifier = Modifier.height(6.dp))

        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
            OutlinedButton(
                onClick = { saveToAppOnly() },
                enabled = !busy && extractedDir != null,
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 6.dp)
            ) { Text("Guardar en app", fontSize = 11.sp) }

            OutlinedButton(
                onClick = { saveHwt.launch(originalFileName) },
                enabled = !busy && extractedDir != null,
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 6.dp)
            ) { Text("Exportar copia", fontSize = 11.sp) }
        }

        if (busy) LinearProgressIndicator(modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp))

        if (images.isEmpty() && !busy) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("Sin imágenes cargadas", textAlign = TextAlign.Center)
            }
        } else {
            LazyVerticalGrid(
                columns = GridCells.Fixed(3),
                modifier = Modifier.fillMaxSize().padding(top = 8.dp),
                contentPadding = PaddingValues(4.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                items(images) { file ->
                    val bmp by produceState<Bitmap?>(
                        initialValue = null,
                        key1 = file.absolutePath,
                        key2 = file.lastModified(),
                        key3 = refreshKey
                    ) {
                        value = withContext(Dispatchers.IO) {
                            val o = BitmapFactory.Options().apply { inSampleSize = 4 }
                            BitmapFactory.decodeFile(file.absolutePath, o)
                        }
                    }
                    Column(
                        modifier = Modifier.clickable(enabled = !busy) {
                            pendingTarget = file
                            pickImage.launch("image/*")
                        }
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(80.dp)
                                .background(Color(0xFFEEEEEE)),
                            contentAlignment = Alignment.Center
                        ) {
                            if (bmp != null) {
                                Image(
                                    bitmap = bmp!!.asImageBitmap(),
                                    contentDescription = file.name,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize()
                                )
                            }
                        }
                        Text(text = file.name, fontSize = 10.sp, maxLines = 1)
                    }
                }
            }
        }
    }
}
