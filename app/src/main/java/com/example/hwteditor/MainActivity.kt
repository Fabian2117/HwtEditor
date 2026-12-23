package com.example.hwteditor

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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

    private fun isWhiteOrGrayCode(hex: String): Boolean {
        val rgb = hex.uppercase().takeLast(6)
        val r = rgb.substring(0, 2).toInt(16)
        val g = rgb.substring(2, 4).toInt(16)
        val b = rgb.substring(4, 6).toInt(16)
        val max = maxOf(r, g, b)
        val min = minOf(r, g, b)
        return min >= 180 && (max - min) <= 35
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
            } else {
                m.value
            }
        }
        return replaced to count
    }

    private fun replaceInTextFile(file: File, newRgb: String): Int {
        return try {
            val original = file.readText(Charsets.UTF_8)
            val (updated, count) = replaceTextColors(original, newRgb)
            if (count > 0) {
                file.writeText(updated, Charsets.UTF_8)
            }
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
                val blueInt = blueHex.toLong(16).toInt()
                val target = argbToLeBytes(blueInt)
                var i = 0
                while (i <= bytes.size - 4) {
                    if (bytes[i] == target[0] &&
                        bytes[i + 1] == target[1] &&
                        bytes[i + 2] == target[2] &&
                        bytes[i + 3] == target[3]
                    ) {
                        bytes[i] = newBytes[0]
                        bytes[i + 1] = newBytes[1]
                        bytes[i + 2] = newBytes[2]
                        bytes[i + 3] = newBytes[3]
                        count++
                        i += 4
                    } else {
                        i++
                    }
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
                if (ext in setOf("xml", "json", "txt")) {
                    total += replaceInTextFile(f, newRgb)
                } else if (name == "resources.arsc" || name.endsWith(".arsc")) {
                    total += replaceInBinaryFile(f, newColor)
                }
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
                    zis.closeEntry()
                    entry = zis.nextEntry
                }
            }

            total += processDirColors(work, newRgb, newColor)

            if (total > 0) {
                ZipOutputStream(FileOutputStream(zipFile)).use { zos ->
                    zipDir(work, work, zos)
                }
            }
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
                    if (isZipFile(file)) {
                        total += processNestedZip(file, tempDir, newRgb, parsed)
                    } else if (name in COMPONENT_NAMES) {
                        total += replaceInBinaryFile(file, parsed)
                    }
                } else if (ext in setOf("xml", "json", "txt") && name != "description.xml") {
                    total += replaceInTextFile(file, newRgb)
                }
            }
        }
        tempDir.deleteRecursively()
        return total
    }

    // ================= COLOR DEL RELOJ DE BLOQUEO =================

    private fun pathLooksLikeLockOrClock(path: String): Boolean {
        val p = path.lowercase()
        return p.contains("unlock") ||
            p.contains("lockscreen") ||
            p.contains("lock_screen") ||
            p.contains("keyguard") ||
            p.contains("clock") ||
            p.contains("time")
    }

    private fun replaceClockTextColors(text: String, newRgb: String, aggressiveWhite: Boolean): Pair<String, Int> {
        var count = 0
        var result = text

        // 1) Etiquetas de color cuyo nombre mencione reloj/hora/bloqueo
        val tagRegex = Regex(
            "(<color[^>]*name\\s*=\\s*\"[^\"]*(clock|time|hour|minute|unlock|lock|keyguard|date)[^\"]*\"[^>]*>\\s*#)([0-9A-Fa-f]{6,8})(\\s*</color>)",
            RegexOption.IGNORE_CASE
        )
        result = tagRegex.replace(result) { m ->
            val raw = m.groupValues[3]
            count++
            val prefix = m.groupValues[1]
            val suffix = m.groupValues[4]
            if (raw.length == 8) {
                val alpha = raw.substring(0, 2)
                "$prefix$alpha$newRgb$suffix"
            } else {
                "$prefix$newRgb$suffix"
            }
        }

        // 2) En archivos propios de bloqueo/reloj, reemplazar también blancos/grises claros
        if (aggressiveWhite) {
            val hexRegex = Regex("#([0-9A-Fa-f]{6,8})")
            result = hexRegex.replace(result) { m ->
                val raw = m.groupValues[1]
                if (isWhiteOrGrayCode(raw)) {
                    count++
                    if (raw.length == 8) {
                        val alpha = raw.substring(0, 2)
                        "#$alpha$newRgb"
                    } else {
                        "#$newRgb"
                    }
                } else {
                    m.value
                }
            }
        }

        return result to count
    }

    private fun processClockTextFile(file: File, newRgb: String, forceAggressive: Boolean): Int {
        return try {
            val original = file.readText(Charsets.UTF_8)
            val lower = original.lowercase()
            val aggressive = forceAggressive ||
                (pathLooksLikeLockOrClock(file.path) &&
                    (file.name.lowercase().contains("unlock") ||
                     file.name.lowercase().contains("lock") ||
                     file.name.lowercase().contains("clock") ||
                     file.name.lowercase().contains("keyguard")))
            if (!pathLooksLikeLockOrClock(file.path) &&
                !lower.contains("clock") &&
                !lower.contains("keyguard") &&
                !lower.contains("unlock")
            ) {
                return 0
            }
            val (updated, count) = replaceClockTextColors(original, newRgb, aggressive)
            if (count > 0) file.writeText(updated, Charsets.UTF_8)
            count
        } catch (e: Exception) {
            0
        }
    }

    private fun looksLikeClockImage(file: File): Boolean {
        val name = file.name.lowercase()
        val path = file.path.lowercase()
        val isImage = file.extension.lowercase() in IMAGE_EXTS
        if (!isImage) return false

        val named = name.contains("clock") ||
            name.contains("time") ||
            name.contains("hour") ||
            name.contains("minute") ||
            name.contains("unlock") ||
            name.contains("keyguard") ||
            name.contains("digit") ||
            name.contains("number") ||
            Regex("^[0-9]\\.(png|webp)$").matches(name) ||
            name.startsWith("num") ||
            name.startsWith("clock_") ||
            name.startsWith("time_")

        return named || (path.contains("/unlock/") && !name.contains("wallpaper") && !name.contains("bg"))
    }

    private fun recolorClockBitmap(file: File, targetColor: Int): Boolean {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return false

            var sample = 1
            while ((bounds.outWidth / sample) > 1500 || (bounds.outHeight / sample) > 1500) {
                sample *= 2
            }
            val opts = BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val bmp = BitmapFactory.decodeFile(file.absolutePath, opts) ?: return false

            val w = bmp.width
            val h = bmp.height
            val pixels = IntArray(w * h)
            bmp.getPixels(pixels, 0, w, 0, 0, w, h)

            var transparentCount = 0
            var lightGrayCount = 0
            var opaqueCount = 0

            for (px in pixels) {
                val a = (px ushr 24) and 0xFF
                if (a < 12) {
                    transparentCount++
                } else {
                    opaqueCount++
                    val r = (px ushr 16) and 0xFF
                    val g = (px ushr 8) and 0xFF
                    val b = px and 0xFF
                    val max = maxOf(r, g, b)
                    val min = minOf(r, g, b)
                    if (min >= 170 && (max - min) <= 45) {
                        lightGrayCount++
                    }
                }
            }

            val total = w * h
            val transparentRatio = transparentCount.toFloat() / total
            val lightRatio = if (opaqueCount > 0) lightGrayCount.toFloat() / opaqueCount else 0f

            // Solo recolorear si es un sprite con transparencia o una imagen casi monocroma clara
            val isSprite = transparentRatio >= 0.15f || (looksLikeClockImage(file) && transparentRatio >= 0.02f)
            val isMonochromeLight = lightRatio >= 0.55f
            if (!isSprite && !isMonochromeLight) {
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
                if (a < 12) continue
                val r = (px ushr 16) and 0xFF
                val g = (px ushr 8) and 0xFF
                val b = px and 0xFF

                val lum = (0.299f * r + 0.587f * g + 0.114f * b)
                val max = maxOf(r, g, b)
                val min = minOf(r, g, b)
                val sat = max - min

                if (sat <= 55) {
                    val nr: Int
                    val ng: Int
                    val nb: Int
                    if (lum < 35f) {
                        // Conservar sombras negras
                        nr = r; ng = g; nb = b
                    } else if (lum > 210f) {
                        nr = tr; ng = tg; nb = tb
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

            if (changed == 0) {
                bmp.recycle()
                return false
            }

            val outBitmap = Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888)
            bmp.recycle()
            val format = when (file.extension.lowercase()) {
                "jpg", "jpeg" -> Bitmap.CompressFormat.JPEG
                "webp" -> Bitmap.CompressFormat.WEBP
                else -> Bitmap.CompressFormat.PNG
            }
            FileOutputStream(file).use { fos ->
                outBitmap.compress(format, 100, fos)
            }
            outBitmap.recycle()
            true
        } catch (e: Exception) {
            false
        }
    }

    private fun processClockDir(dir: File, newRgb: String, newColor: Int): Int {
        var total = 0
        dir.walkTopDown().forEach { f ->
            if (f.isFile) {
                val ext = f.extension.lowercase()
                val name = f.name.lowercase()
                when {
                    ext in setOf("xml", "json", "txt") -> {
                        total += processClockTextFile(f, newRgb, forceAggressive = pathLooksLikeLockOrClock(f.path))
                    }
                    name == "resources.arsc" || name.endsWith(".arsc") -> {
                        // No tocar binario genérico aquí salvo si está en carpeta de bloqueo
                        if (pathLooksLikeLockOrClock(f.path)) {
                            total += replaceInBinaryFile(f, newColor)
                        }
                    }
                    ext in IMAGE_EXTS -> {
                        if (looksLikeClockImage(f)) {
                            if (recolorClockBitmap(f, newColor)) total++
                        }
                    }
                }
            }
        }
        return total
    }

    private fun processClockNestedZip(zipFile: File, tempRoot: File, newRgb: String, newColor: Int, forceLock: Boolean): Int {
        var total = 0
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
                    zis.closeEntry()
                    entry = zis.nextEntry
                }
            }

            total += processClockDir(work, newRgb, newColor)

            if (total > 0) {
                ZipOutputStream(FileOutputStream(zipFile)).use { zos ->
                    zipDir(work, work, zos)
                }
            }
        } catch (e: Exception) {
            if (forceLock) {
                total += replaceInBinaryFile(zipFile, newColor)
            }
        } finally {
            work.deleteRecursively()
        }
        return total
    }

    fun replaceClockColor(themeDir: File, tempDir: File, newColorHex: String): Int {
        val parsed = parseHexColor(newColorHex) ?: return 0
        val newRgb = toHexRgb(parsed)
        if (tempDir.exists()) tempDir.deleteRecursively()
        tempDir.mkdirs()

        var total = 0

        // 1) Carpeta unlock / archivos raíz de bloqueo
        val unlockDir = File(themeDir, "unlock")
        if (unlockDir.exists()) {
            if (unlockDir.isDirectory) {
                total += processClockDir(unlockDir, newRgb, parsed)
            } else if (isZipFile(unlockDir)) {
                total += processClockNestedZip(unlockDir, tempDir, newRgb, parsed, forceLock = true)
            } else {
                total += replaceInBinaryFile(unlockDir, parsed)
            }
        }

        // 2) Componentes que pueden contener estilos de reloj (systemui, framework-res-hwext, etc.)
        themeDir.listFiles()?.forEach { file ->
            if (file.isFile) {
                val name = file.name
                if (name in COMPONENT_NAMES) {
                    if (isZipFile(file)) {
                        total += processClockNestedZip(file, tempDir, newRgb, parsed, forceLock = false)
                    } else {
                        total += replaceInBinaryFile(file, parsed)
                    }
                } else if (file.extension.lowercase() in setOf("xml", "json", "txt") &&
                    name != "description.xml"
                ) {
                    total += processClockTextFile(file, newRgb, forceAggressive = pathLooksLikeLockOrClock(file.path))
                }
            }
        }

        // 3) Otros XML de bloqueo en subcarpetas
        themeDir.walkTopDown().forEach { f ->
            if (f.isFile) {
                val path = f.path.lowercase()
                val ext = f.extension.lowercase()
                if (ext in setOf("xml", "json", "txt") &&
                    path.contains("lock") &&
                    !path.contains("/unlock/") &&
                    f.name != "description.xml"
                ) {
                    total += processClockTextFile(f, newRgb, forceAggressive = true)
                }
            }
        }

        tempDir.deleteRecursively()
        return total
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

private fun rgbReference(hex: String): String? {
    val clean = hex.trim().removePrefix("#")
    val rgb = when (clean.length) {
        6 -> clean
        8 -> clean.substring(2)
        else -> return null
    }
    return try {
        val r = rgb.substring(0, 2).toInt(16)
        val g = rgb.substring(2, 4).toInt(16)
        val b = rgb.substring(4, 6).toInt(16)
        "RGB: $r, $g, $b"
    } catch (e: Exception) {
        null
    }
}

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
fun ColorPickerDialog(
    title: String,
    description: String,
    confirmLabel: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit
) {
    val presets = listOf(
        "Blanco" to "#FFFFFFFF",
        "Negro" to "#FF000000",
        "Rosa" to "#FFE91E63",
        "Fucsia" to "#FFD500F9",
        "Magenta" to "#FFC51162",
        "Morado" to "#FF9C27B0",
        "Violeta" to "#FF673AB7",
        "Índigo" to "#FF3F51B5",
        "Rojo" to "#FFF44336",
        "Coral" to "#FFFF5722",
        "Naranja" to "#FFFF9800",
        "Ámbar" to "#FFFFC107",
        "Amarillo" to "#FFFFEB3B",
        "Lima" to "#FFCDDC39",
        "Verde" to "#FF4CAF50",
        "Esmeralda" to "#FF009688",
        "Cian" to "#FF00BCD4",
        "Celeste" to "#FF03A9F4",
        "Azul" to "#FF2196F3",
        "Gris" to "#FF607D8B"
    )

    var customColorHex by remember { mutableStateOf("#FFFFFFFF") }
    val previewColor = parseComposeColor(customColorHex)
    val rgbText = rgbReference(customColorHex)

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    description,
                    fontSize = 11.sp,
                    modifier = Modifier.padding(bottom = 8.dp)
                )

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(previewColor ?: Color.LightGray)
                        .border(1.dp, Color.Gray, RoundedCornerShape(10.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = if (previewColor != null) customColorHex.uppercase()
                        else "Código hex no válido",
                        color = if (previewColor != null && isDarkColor(previewColor)) Color.White else Color.Black,
                        fontWeight = FontWeight.Bold,
                        fontSize = 13.sp
                    )
                }
                Text(
                    text = if (rgbText != null) rgbText else "Usa #RRGGBB o #AARRGGBB",
                    fontSize = 11.sp,
                    modifier = Modifier.padding(top = 4.dp, bottom = 8.dp),
                    textAlign = TextAlign.Center
                )

                presets.chunked(2).forEach { rowItems ->
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        rowItems.forEach { (name, hex) ->
                            val c = parseComposeColor(hex) ?: Color.Gray
                            val selected = customColorHex.trim().equals(hex, ignoreCase = true)
                            OutlinedButton(
                                onClick = { customColorHex = hex },
                                modifier = Modifier.weight(1f),
                                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp),
                                colors = ButtonDefaults.outlinedButtonColors(
                                    containerColor = if (selected) c.copy(alpha = 0.22f) else Color.Transparent
                                )
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(14.dp)
                                        .clip(CircleShape)
                                        .background(c)
                                        .border(1.dp, Color.Gray, CircleShape)
                                )
                                Spacer(Modifier.width(5.dp))
                                Text(name, fontSize = 11.sp, maxLines = 1)
                            }
                        }
                        if (rowItems.size == 1) Spacer(Modifier.weight(1f))
                    }
                    Spacer(Modifier.height(3.dp))
                }

                Spacer(Modifier.height(6.dp))
                OutlinedTextField(
                    value = customColorHex,
                    onValueChange = { customColorHex = it },
                    label = { Text("Código hex (#FFRRGGBB)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            TextButton(onClick = {
                if (HwtManager.parseHexColor(customColorHex) == null) return@TextButton
                onConfirm(customColorHex.trim())
            }) {
                Text(confirmLabel)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancelar")
            }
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
                        "Cambia <title> y <title-cn> por un nombre único (ej. Reze3 Mod) para que no choque con el original.",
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
                        textStyle = TextStyle(
                            fontFamily = FontFamily.Monospace,
                            fontSize = 12.sp
                        )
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
                            withContext(Dispatchers.IO) {
                                f.writeText(xmlContent, Charsets.UTF_8)
                            }
                            status = "description.xml actualizado ✅ Ahora toca Guardar .hwt"
                        } catch (e: Exception) {
                            status = "Error al guardar XML: ${e.message}"
                        } finally { busy = false }
                    }
                }) {
                    Text("Guardar XML")
                }
            },
            dismissButton = {
                TextButton(onClick = { showXmlDialog = false }) {
                    Text("Cancelar")
                }
            }
        )
    }

    if (showSystemColorDialog) {
        ColorPickerDialog(
            title = "Color de acento del sistema",
            description = "Reemplaza los tonos azules de SystemUI/Ajustes (botones del Panel de control, interruptores, etc.) por el color elegido.",
            confirmLabel = "Aplicar color",
            onDismiss = { showSystemColorDialog = false },
            onConfirm = { hex ->
                val dir = extractedDir
                if (dir == null) return@ColorPickerDialog
                showSystemColorDialog = false
                busy = true
                status = "Cambiando color del sistema..."
                scope.launch {
                    try {
                        val changes = withContext(Dispatchers.IO) {
                            HwtManager.replaceAccentColor(
                                dir,
                                File(activity.cacheDir, "tmp_color"),
                                hex
                            )
                        }
                        status = if (changes > 0)
                            "Color del sistema actualizado ($changes cambios) ✅ Ahora toca Guardar .hwt"
                        else
                            "No se encontraron códigos azules para cambiar"
                    } catch (e: Exception) {
                        status = "Error al cambiar color: ${e.message}"
                    } finally {
                        busy = false
                    }
                }
            }
        )
    }

    if (showClockColorDialog) {
        ColorPickerDialog(
            title = "Color de los números del reloj",
            description = "Cambia el color de los dígitos del reloj en la pantalla de bloqueo (XML de unlock/keyguard y sprites de números en la carpeta unlock).",
            confirmLabel = "Aplicar color",
            onDismiss = { showClockColorDialog = false },
            onConfirm = { hex ->
                val dir = extractedDir
                if (dir == null) return@ColorPickerDialog
                showClockColorDialog = false
                busy = true
                status = "Cambiando color del reloj..."
                scope.launch {
                    try {
                        val changes = withContext(Dispatchers.IO) {
                            HwtManager.replaceClockColor(
                                dir,
                                File(activity.cacheDir, "tmp_clock"),
                                hex
                            )
                        }
                        refreshKey++
                        status = if (changes > 0)
                            "Reloj actualizado ($changes cambios) ✅ Ahora toca Guardar .hwt"
                        else
                            "No se encontraron colores/imágenes de reloj para cambiar"
                    } catch (e: Exception) {
                        status = "Error al cambiar color del reloj: ${e.message}"
                    } finally {
                        busy = false
                    }
                }
            }
        )
    }

    Column(modifier = Modifier.fillMaxSize().padding(12.dp)) {
        Text(status, fontSize = 13.sp, modifier = Modifier.padding(bottom = 8.dp))

        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Button(
                onClick = { pickHwt.launch(arrayOf("*/*")) },
                enabled = !busy,
                modifier = Modifier.weight(1f)
            ) {
                Text("Abrir .hwt", fontSize = 13.sp)
            }
            Button(
                onClick = { saveHwt.launch("mytheme.hwt") },
                enabled = !busy && extractedDir != null,
                modifier = Modifier.weight(1f)
            ) {
                Text("Guardar .hwt", fontSize = 13.sp)
            }
        }

        Spacer(modifier = Modifier.height(6.dp))

        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            OutlinedButton(
                onClick = {
                    val f = descFile
                    if (f != null && f.exists()) {
                        scope.launch {
                            xmlContent = withContext(Dispatchers.IO) {
                                f.readText(Charsets.UTF_8)
                            }
                            showXmlDialog = true
                        }
                    } else {
                        status = "No se encontró description.xml en este tema"
                    }
                },
                enabled = !busy && descFile != null,
                modifier = Modifier.weight(1f)
            ) {
                Text("Editar XML", fontSize = 12.sp)
            }

            OutlinedButton(
                onClick = { showSystemColorDialog = true },
                enabled = !busy && extractedDir != null,
                modifier = Modifier.weight(1f)
            ) {
                Text("Color sistema", fontSize = 12.sp)
            }
        }

        Spacer(modifier = Modifier.height(6.dp))

        OutlinedButton(
            onClick = { showClockColorDialog = true },
            enabled = !busy && extractedDir != null,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("Color reloj (números de bloqueo)", fontSize = 12.sp)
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
                        Text(
                            text = file.name,
                            fontSize = 10.sp,
                            maxLines = 1
                        )
                    }
                }
            }
        }
    }
}
