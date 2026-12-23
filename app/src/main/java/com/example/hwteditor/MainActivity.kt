package com.example.hwteditor

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color as AndroidColor
import android.net.Uri
import android.os.Bundle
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
import androidx.compose.ui.geometry.Size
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
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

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

    private fun replaceTextColors(text: String, newRgb: String): Pair<String, Int> {
        var count = 0
        val regex = Regex("#([0-9A-Fa-f]{6,8})")
        val replaced = regex.replace(text) { m ->
            val raw = m.groupValues[1]
            if (isBlueCode(raw)) {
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

    private fun replaceInTextFile(file: File, newRgb: String): Int {
        return try {
            val original = file.readText(Charsets.UTF_8)
            val (updated, count) = replaceTextColors(original, newRgb)
            if (count > 0) file.writeText(updated, Charsets.UTF_8)
            count
        } catch (e: Exception) {
            0
        }
    }

    private fun replaceInBinaryFile(file: File, newColor: Int): Int {
        return try {
            val bytes = file.readBytes()
            var count = 0
            val newBytes = argbToLeBytes(newColor)
            for (blueHex in KNOWN_BLUES) {
                val target = argbToLeBytes(blueHex.toLong(16).toInt())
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

    private fun processDirColors(dir: File, newRgb: String, newColor: Int): Int {
        var total = 0
        dir.walkTopDown().forEach { f ->
            if (f.isFile) {
                val ext = f.extension.lowercase()
                val name = f.name.lowercase()
                if (ext in setOf("xml", "json", "txt")) total += replaceInTextFile(f, newRgb)
                else if (name == "resources.arsc" || name.endsWith(".arsc")) total += replaceInBinaryFile(f, newColor)
            }
        }
        return total
    }

    private fun processNestedZip(zipFile: File, tempRoot: File, newRgb: String, newColor: Int): Int {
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
            total += processDirColors(work, newRgb, newColor)
            if (total > 0) ZipOutputStream(FileOutputStream(zipFile)).use { zos -> zipDir(work, work, zos) }
        } catch (e: Exception) {
            total += replaceInBinaryFile(zipFile, newColor)
        } finally {
            work.deleteRecursively()
        }
        return total
    }

    fun replaceAccentColor(themeDir: File, tempDir: File, newColorHex: String): Int {
        val parsed = parseHexColor(newColorHex) ?: return 0
        val newRgb = toHexRgb(parsed)
        if (tempDir.exists()) tempDir.deleteRecursively()
        tempDir.mkdirs()

        var total = 0
        themeDir.walkTopDown().forEach { file ->
            if (file.isFile) {
                val name = file.name
                val ext = file.extension.lowercase()
                if (name in COMPONENT_NAMES || (file.length() < 15_000_000 && isZipFile(file) && ext !in IMAGE_EXTS)) {
                    if (isZipFile(file)) total += processNestedZip(file, tempDir, newRgb, parsed)
                    else if (name in COMPONENT_NAMES) total += replaceInBinaryFile(file, parsed)
                } else if (ext in setOf("xml", "json", "txt") && name != "description.xml") {
                    total += replaceInTextFile(file, newRgb)
                }
            }
        }
        tempDir.deleteRecursively()
        return total
    }

    // ================= RELOJ: SOLO DÍGITOS / TEXTOS DEL RELOJ =================

    private fun replaceClockTextColors(text: String, newRgb: String): Pair<String, Int> {
        var count = 0
        val tagRegex = Regex(
            "(<color[^>]*name\\s*=\\s*\"[^\"]*(clock|time|hour|minute|date|keyguard|unlock)[^\"]*\"[^>]*>\\s*#)([0-9A-Fa-f]{6,8})(\\s*</color>)",
            RegexOption.IGNORE_CASE
        )
        val result = tagRegex.replace(text) { m ->
            val raw = m.groupValues[3]
            count++
            val prefix = m.groupValues[1]
            val suffix = m.groupValues[4]
            if (raw.length == 8) {
                val alpha = raw.substring(0, 2)
                "$prefix$alpha$newRgb$suffix"
            } else "$prefix$newRgb$suffix"
        }
        return result to count
    }

    private fun processClockTextFile(file: File, newRgb: String): Int {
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
            val (updated, count) = replaceClockTextColors(original, newRgb)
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

    private fun recolorClockSprite(file: File, targetColor: Int): Boolean {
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
                    if (min >= 150 && (max - min) <= 40) lightGray++
                    if ((max - min) > 60) colorful++
                }
            }

            if (opaque == 0) { bmp.recycle(); return false }

            val transparentRatio = transparent.toFloat() / (w * h)
            val lightRatio = lightGray.toFloat() / opaque
            val colorfulRatio = colorful.toFloat() / opaque

            if (transparentRatio < 0.18f || lightRatio < 0.45f || colorfulRatio > 0.12f) {
                bmp.recycle()
                return false
            }

            val tr = (targetColor ushr 16) and 0xFF
            val tg = (targetColor ushr 8) and 0xFF
            val tb = targetColor and 0xFF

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

                if (sat <= 55) {
                    val nr: Int
                    val ng: Int
                    val nb: Int
                    if (lum < 35f) {
                        nr = r; ng = g; nb = b
                    } else {
                        val factor = (lum / 255f).coerceIn(0f, 1f)
                        nr = (tr * factor).toInt().coerceIn(0, 255)
                        ng = (tg * factor).toInt().coerceIn(0, 255)
                        nb = (tb * factor).toInt().coerceIn(0, 255)
                    }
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
        newColor: Int,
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
                    val c = processClockTextFile(f, newRgb)
                    if (c > 0) {
                        textChanges += c
                        changedFiles.add(f.name)
                    }
                }
                ext in IMAGE_EXTS -> {
                    if (isClockDigitFilename(name)) {
                        if (recolorClockSprite(f, newColor)) {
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
        newColor: Int,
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

            val res = processClockDir(work, newRgb, newColor, changedFiles)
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

    fun replaceClockColor(themeDir: File, tempDir: File, newColorHex: String): ClockChangeResult {
        val parsed = parseHexColor(newColorHex) ?: return ClockChangeResult(0, 0, emptyList())
        val newRgb = toHexRgb(parsed)
        if (tempDir.exists()) tempDir.deleteRecursively()
        tempDir.mkdirs()

        var totalText = 0
        var totalImages = 0
        val changed = mutableListOf<String>()

        val unlockDir = File(themeDir, "unlock")
        if (unlockDir.exists()) {
            if (unlockDir.isDirectory) {
                val r = processClockDir(unlockDir, newRgb, parsed, changed)
                totalText += r.textChanges
                totalImages += r.imageChanges
            } else if (isZipFile(unlockDir)) {
                val r = processClockNestedZip(unlockDir, tempDir, newRgb, parsed, changed)
                totalText += r.textChanges
                totalImages += r.imageChanges
            }
        }

        themeDir.listFiles()?.forEach { file ->
            if (file.isFile && file.name in COMPONENT_NAMES) {
                if (isZipFile(file)) {
                    val r = processClockNestedZip(file, tempDir, newRgb, parsed, changed)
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
                val c = processClockTextFile(f, newRgb)
                if (c > 0) {
                    totalText += c
                    changed.add(f.name)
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

private fun isDarkColor(color: Color): Boolean {
    val luminance = 0.299 * color.red + 0.587 * color.green + 0.114 * color.blue
    return luminance < 0.55
}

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
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit
) {
    var hue by remember { mutableFloatStateOf(330f) }
    var sat by remember { mutableFloatStateOf(0.85f) }
    var value by remember { mutableFloatStateOf(0.90f) }
    var hexText by remember { mutableStateOf("#FFE91E63") }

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

                // Recuadro 2D: Saturación (X) / Brillo (Y)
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
                        // Gradiente horizontal: blanco -> tono puro
                        drawRect(
                            brush = Brush.horizontalGradient(
                                colors = listOf(Color.White, pureHue)
                            ),
                            size = size
                        )
                        // Gradiente vertical: transparente -> negro
                        drawRect(
                            brush = Brush.verticalGradient(
                                colors = listOf(Color.Transparent, Color.Black)
                            ),
                            size = size
                        )
                        // Indicador de selección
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

                // Barra de Tono (Hue)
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

                // Vista previa + valores Hue/Sat/Val + RGB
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
                        if (parsed != null) {
                            applyFromArgb(parsed)
                        }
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
fun EditorScreen(activity: ComponentActivity) {
    val scope = rememberCoroutineScope()
    var extractedDir by remember { mutableStateOf<File?>(null) }
    var descFile by remember { mutableStateOf<File?>(null) }
    var images by remember { mutableStateOf<List<File>>(emptyList()) }
    var pendingTarget by remember { mutableStateOf<File?>(null) }
    var status by remember { mutableStateOf("Abre un archivo .hwt para empezar") }
    var busy by remember { mutableStateOf(false) }
    var refreshKey by remember { mutableIntStateOf(0) }

    var showXmlDialog by remember { mutableStateOf(false) }
    var xmlContent by remember { mutableStateOf("") }
    var showSystemColorDialog by remember { mutableStateOf(false) }
    var showClockColorDialog by remember { mutableStateOf(false) }

    val pickHwt = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri ?: return@rememberLauncherForActivityResult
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
                val list = withContext(Dispatchers.IO) { HwtManager.listImages(dest) }
                val desc = withContext(Dispatchers.IO) { HwtManager.findDescriptionXml(dest) }
                extractedDir = dest
                descFile = desc
                images = list
                refreshKey++
                status = "${list.size} imágenes encontradas. Toca una para reemplazarla."
            } catch (e: Exception) {
                status = "Error: ${e.message}"
            } finally { busy = false }
        }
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
            } finally { busy = false }
        }
    }

    val saveHwt = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        val dir = extractedDir ?: return@rememberLauncherForActivityResult
        busy = true
        status = "Guardando .hwt..."
        scope.launch {
            try {
                val outHwt = File(activity.cacheDir, "work/theme_out.hwt")
                withContext(Dispatchers.IO) {
                    HwtManager.repack(dir, outHwt)
                    activity.contentResolver.openOutputStream(uri)?.use { out ->
                        outHwt.inputStream().use { it.copyTo(out) }
                    }
                }
                status = "Tema guardado correctamente ✅"
            } catch (e: Exception) {
                status = "Error al guardar: ${e.message}"
            } finally { busy = false }
        }
    }

    if (showXmlDialog) {
        AlertDialog(
            onDismissRequest = { showXmlDialog = false },
            title = { Text("Editar description.xml") },
            text = {
                Column {
                    Text(
                        "Cambia <title> y <title-cn> por un nombre único (ej. Reze3 Mod).",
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
                            status = "description.xml actualizado ✅ Ahora toca Guardar .hwt"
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
            description = "Elige cualquier color en el espectro. Reemplaza los tonos azules de SystemUI/Ajustes.",
            confirmLabel = "Aplicar",
            onDismiss = { showSystemColorDialog = false },
            onConfirm = { hex ->
                val dir = extractedDir
                if (dir == null) return@HsvColorPickerDialog
                showSystemColorDialog = false
                busy = true
                status = "Cambiando color del sistema..."
                scope.launch {
                    try {
                        val changes = withContext(Dispatchers.IO) {
                            HwtManager.replaceAccentColor(dir, File(activity.cacheDir, "tmp_color"), hex)
                        }
                        status = if (changes > 0)
                            "Color sistema actualizado ($changes cambios) ✅ Ahora toca Guardar .hwt"
                        else "No se encontraron códigos azules para cambiar"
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
            description = "Elige el color exacto para los dígitos del reloj. No toca el fondo de pantalla ni personajes.",
            confirmLabel = "Aplicar",
            onDismiss = { showClockColorDialog = false },
            onConfirm = { hex ->
                val dir = extractedDir
                if (dir == null) return@HsvColorPickerDialog
                showClockColorDialog = false
                busy = true
                status = "Cambiando color del reloj..."
                scope.launch {
                    try {
                        val res = withContext(Dispatchers.IO) {
                            HwtManager.replaceClockColor(dir, File(activity.cacheDir, "tmp_clock"), hex)
                        }
                        refreshKey++
                        status = if (res.textChanges > 0 || res.imageChanges > 0) {
                            val files = res.changedFiles.take(4).joinToString(", ")
                            "Reloj actualizado: ${res.imageChanges} img, ${res.textChanges} XML ($files) ✅ Guarda .hwt"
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

    Column(modifier = Modifier.fillMaxSize().padding(12.dp)) {
        Text(status, fontSize = 13.sp, modifier = Modifier.padding(bottom = 8.dp))

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            Button(
                onClick = { pickHwt.launch(arrayOf("*/*")) },
                enabled = !busy,
                modifier = Modifier.weight(1f)
            ) { Text("Abrir .hwt", fontSize = 13.sp) }
            Button(
                onClick = { saveHwt.launch("mytheme.hwt") },
                enabled = !busy && extractedDir != null,
                modifier = Modifier.weight(1f)
            ) { Text("Guardar .hwt", fontSize = 13.sp) }
        }

        Spacer(modifier = Modifier.height(6.dp))

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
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
                modifier = Modifier.weight(1f)
            ) { Text("Editar XML", fontSize = 12.sp) }

            OutlinedButton(
                onClick = { showSystemColorDialog = true },
                enabled = !busy && extractedDir != null,
                modifier = Modifier.weight(1f)
            ) { Text("Color sistema", fontSize = 12.sp) }
        }

        Spacer(modifier = Modifier.height(6.dp))

        OutlinedButton(
            onClick = { showClockColorDialog = true },
            enabled = !busy && extractedDir != null,
            modifier = Modifier.fillMaxWidth()
        ) { Text("Color reloj (selector libre)", fontSize = 12.sp) }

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
                                .height(90.dp)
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
