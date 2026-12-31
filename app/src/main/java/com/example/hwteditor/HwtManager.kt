package com.example.hwteditor

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.net.Uri
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlin.math.abs

const val LOG_TAG = "HwtEditor"

object HwtManager {
    private val IMAGE_EXTS = setOf("png", "jpg", "jpeg", "webp", "bmp")
    private val COMPONENT_NAMES = setOf(
        "com.android.systemui", "com.android.settings", "framework-res",
        "framework-res-hwext", "com.huawei.android.launcher",
        "com.android.mms", "ohos.global.systemres"
    )
    private val KNOWN_BLUES = listOf(
        "FF007DFF", "FF007AFF", "FF0A59F7", "FF2196F3", "FF1E88E5",
        "FF2962FF", "FF3B82F6", "FF0066FF", "FF0080FF", "FF007FFF",
        "FF1890FF", "FF1A73E8", "FF4285F4", "FF007AFA", "FF0D6EFD",
        "FF007BFF", "FF2563EB", "FF4F7FFF", "FF3D7EFF", "FF007DFE",
        "FF007CFD", "FF007BFE", "FF047DFF", "FF0A7DFF", "FF1880FF",
        "FF297AFF", "FF0072FF", "FF006EFF"
    )

    data class ChangeResult(
        val textChanges: Int,
        val imageChanges: Int,
        val changedFiles: List<String>
    )

    data class AodResult(
        val changedFiles: List<String>,
        val usedSource: String
    )

    fun extract(zipFile: File, destDir: File) {
        if (destDir.exists()) destDir.deleteRecursively()
        destDir.mkdirs()
        ZipInputStream(FileInputStream(zipFile)).use { zis ->
            var e = zis.nextEntry
            while (e != null) {
                val out = File(destDir, e.name)
                if (!out.canonicalPath.startsWith(destDir.canonicalPath)) {
                    zis.closeEntry()
                    e = zis.nextEntry
                    continue
                }
                if (e.isDirectory) {
                    out.mkdirs()
                } else {
                    out.parentFile?.mkdirs()
                    FileOutputStream(out).use { fos -> zis.copyTo(fos) }
                }
                zis.closeEntry()
                e = zis.nextEntry
            }
        }
    }

    fun repack(sourceDir: File, outZip: File) {
        outZip.parentFile?.mkdirs()
        ZipOutputStream(FileOutputStream(outZip)).use { zos ->
            zipDir(sourceDir, sourceDir, zos)
        }
    }

    private fun zipDir(root: File, cur: File, zos: ZipOutputStream) {
        cur.listFiles()?.sortedBy { it.name }?.forEach { f ->
            val rel = f.relativeTo(root).path.replace('\\', '/')
            if (f.isDirectory) {
                zos.putNextEntry(ZipEntry("$rel/"))
                zos.closeEntry()
                zipDir(root, f, zos)
            } else {
                zos.putNextEntry(ZipEntry(rel))
                FileInputStream(f).use { it.copyTo(zos) }
                zos.closeEntry()
            }
        }
    }

    fun isZipFile(file: File): Boolean {
        if (!file.exists() || file.length() < 4) return false
        return try {
            FileInputStream(file).use { fis ->
                val b = ByteArray(4)
                fis.read(b) == 4 &&
                    b[0] == 0x50.toByte() && b[1] == 0x4B.toByte() &&
                    b[2] == 0x03.toByte() && b[3] == 0x04.toByte()
            }
        } catch (e: Exception) {
            false
        }
    }

    fun listImages(dir: File): List<File> {
        return dir.walkTopDown()
            .filter { it.isFile && it.extension.lowercase() in IMAGE_EXTS }
            .sortedBy { it.relativeTo(dir).path }
            .toList()
    }

    fun findDescriptionXml(dir: File): File? {
        val direct = File(dir, "description.xml")
        if (direct.exists()) return direct
        return dir.walkTopDown().firstOrNull {
            it.isFile && it.name.equals("description.xml", true)
        }
    }

    fun readTitle(dir: File): String? {
        return try {
            val f = findDescriptionXml(dir) ?: return null
            Regex("<title>(.*?)</title>", RegexOption.IGNORE_CASE)
                .find(f.readText(Charsets.UTF_8))?.groupValues?.get(1)?.trim()
        } catch (e: Exception) {
            null
        }
    }

    fun replaceImage(original: File, uri: Uri, ctx: Context) {
        val bo = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(original.absolutePath, bo)
        val tw = bo.outWidth.takeIf { it > 0 } ?: 512
        val th = bo.outHeight.takeIf { it > 0 } ?: 512

        val nb = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        ctx.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, nb)
        }
        var s = 1
        while ((nb.outWidth / s) > tw * 2 || (nb.outHeight / s) > th * 2) s *= 2

        val opts = BitmapFactory.Options().apply { inSampleSize = s }
        val bmp = ctx.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, opts)
        } ?: return
        val scaled = Bitmap.createScaledBitmap(bmp, tw, th, true)
        if (scaled != bmp) bmp.recycle()

        val fmt = when (original.extension.lowercase()) {
            "jpg", "jpeg" -> Bitmap.CompressFormat.JPEG
            "webp" -> Bitmap.CompressFormat.WEBP
            else -> Bitmap.CompressFormat.PNG
        }
        FileOutputStream(original).use { scaled.compress(fmt, 100, it) }
        scaled.recycle()
    }

    fun parseHexColor(hex: String): Int? {
        val c = hex.trim().removePrefix("#")
        return try {
            when (c.length) {
                6 -> (0xFF000000.toInt()) or c.toLong(16).toInt()
                8 -> c.toLong(16).toInt()
                else -> null
            }
        } catch (e: Exception) {
            null
        }
    }

    private fun toHexRgb(c: Int): String =
        String.format(Locale.US, "%06X", c and 0xFFFFFF)

    private fun argbLe(c: Int): ByteArray = byteArrayOf(
        (c and 0xFF).toByte(),
        ((c ushr 8) and 0xFF).toByte(),
        ((c ushr 16) and 0xFF).toByte(),
        ((c ushr 24) and 0xFF).toByte()
    )

    private fun isBlueCode(hex: String): Boolean {
        val u = hex.uppercase()
        if (u in KNOWN_BLUES) return true
        val rgb = u.takeLast(6)
        val r = rgb.substring(0, 2).toInt(16)
        val g = rgb.substring(2, 4).toInt(16)
        val b = rgb.substring(4, 6).toInt(16)
        return b > 180 && r < 90 && (b - r) > 110 && g < 190
    }

    private fun isWhiteOrLight(hex: String): Boolean {
        val rgb = hex.uppercase().takeLast(6)
        val r = rgb.substring(0, 2).toInt(16)
        val g = rgb.substring(2, 4).toInt(16)
        val b = rgb.substring(4, 6).toInt(16)
        return minOf(r, g, b) >= 175 && (maxOf(r, g, b) - minOf(r, g, b)) <= 45
    }

    private fun replaceTextColors(text: String, newRgb: String, prevRgb: String?): Pair<String, Int> {
        var count = 0
        val out = Regex("#([0-9A-Fa-f]{6,8})").replace(text) { m ->
            val raw = m.groupValues[1]
            val rp = raw.takeLast(6).uppercase()
            if (isBlueCode(raw) || (prevRgb != null && rp.equals(prevRgb, true))) {
                count++
                if (raw.length == 8) "#${raw.substring(0, 2)}$newRgb" else "#$newRgb"
            } else {
                m.value
            }
        }
        return out to count
    }

    private fun replaceInTextFile(f: File, newRgb: String, prevRgb: String?): Int {
        return try {
            val (t, c) = replaceTextColors(f.readText(Charsets.UTF_8), newRgb, prevRgb)
            if (c > 0) f.writeText(t, Charsets.UTF_8)
            c
        } catch (e: Exception) {
            0
        }
    }

    private fun replaceInBinaryFile(f: File, newColor: Int, prevColor: Int?): Int {
        return try {
            val bytes = f.readBytes()
            var count = 0
            val nb = argbLe(newColor)
            val targets = mutableListOf<Int>()
            for (b in KNOWN_BLUES) targets.add(b.toLong(16).toInt())
            if (prevColor != null) targets.add(prevColor)
            for (ti in targets.distinct()) {
                val t = argbLe(ti)
                var i = 0
                while (i <= bytes.size - 4) {
                    if (bytes[i] == t[0] && bytes[i + 1] == t[1] &&
                        bytes[i + 2] == t[2] && bytes[i + 3] == t[3]
                    ) {
                        bytes[i] = nb[0]
                        bytes[i + 1] = nb[1]
                        bytes[i + 2] = nb[2]
                        bytes[i + 3] = nb[3]
                        count++
                        i += 4
                    } else {
                        i++
                    }
                }
            }
            if (count > 0) f.writeBytes(bytes)
            count
        } catch (e: Exception) {
            0
        }
    }

    private fun processDirColors(
        dir: File, newRgb: String, prevRgb: String?,
        newColor: Int, prevColor: Int?
    ): Int {
        var total = 0
        dir.walkTopDown().forEach { f ->
            if (f.isFile) {
                val ext = f.extension.lowercase()
                val name = f.name.lowercase()
                if (ext in setOf("xml", "json", "txt")) {
                    total += replaceInTextFile(f, newRgb, prevRgb)
                } else if (name == "resources.arsc" || name.endsWith(".arsc")) {
                    total += replaceInBinaryFile(f, newColor, prevColor)
                }
            }
        }
        return total
    }

    private fun processNestedZip(
        zip: File, tmpRoot: File, newRgb: String, prevRgb: String?,
        newColor: Int, prevColor: Int?
    ): Int {
        var total = 0
        val work = File(tmpRoot, "n_${zip.name.hashCode()}").apply {
            if (exists()) deleteRecursively()
            mkdirs()
        }
        try {
            extract(zip, work)
            total += processDirColors(work, newRgb, prevRgb, newColor, prevColor)
            if (total > 0) repack(work, zip)
        } catch (e: Exception) {
            total += replaceInBinaryFile(zip, newColor, prevColor)
        } finally {
            work.deleteRecursively()
        }
        return total
    }

    fun replaceAccentColor(themeDir: File, tempDir: File, newHex: String, prevHex: String? = null): Int {
        val parsed = parseHexColor(newHex) ?: return 0
        val newRgb = toHexRgb(parsed)
        val prevParsed = prevHex?.let { parseHexColor(it) }
        val prevRgb = prevParsed?.let { toHexRgb(it) }
        if (tempDir.exists()) tempDir.deleteRecursively()
        tempDir.mkdirs()
        var total = 0
        themeDir.walkTopDown().forEach { f ->
            if (f.isFile) {
                val name = f.name
                val ext = f.extension.lowercase()
                if (name in COMPONENT_NAMES ||
                    (f.length() < 15_000_000 && isZipFile(f) && ext !in IMAGE_EXTS)
                ) {
                    if (isZipFile(f)) {
                        total += processNestedZip(f, tempDir, newRgb, prevRgb, parsed, prevParsed)
                    } else if (name in COMPONENT_NAMES) {
                        total += replaceInBinaryFile(f, parsed, prevParsed)
                    }
                } else if (ext in setOf("xml", "json", "txt") && name != "description.xml") {
                    total += replaceInTextFile(f, newRgb, prevRgb)
                }
            }
        }
        tempDir.deleteRecursively()
        return total
    }

    private fun recolorSprite(f: File, target: Int, prev: Int?, dateMode: Boolean): Boolean {
        try {
            val bo = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(f.absolutePath, bo)
            if (bo.outWidth <= 0 || bo.outHeight <= 0) return false
            var s = 1
            while ((bo.outWidth / s) > 1600 || (bo.outHeight / s) > 1600) s *= 2
            val opts = BitmapFactory.Options().apply {
                inSampleSize = s
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val bmp = BitmapFactory.decodeFile(f.absolutePath, opts) ?: return false
            val w = bmp.width
            val h = bmp.height
            val px = IntArray(w * h)
            bmp.getPixels(px, 0, w, 0, 0, w, h)

            var trans = 0
            var opaque = 0
            var light = 0
            var color = 0
            var prevM = 0
            val pr = if (prev != null) (prev ushr 16) and 0xFF else 0
            val pg = if (prev != null) (prev ushr 8) and 0xFF else 0
            val pb = if (prev != null) prev and 0xFF else 0

            for (p in px) {
                val a = (p ushr 24) and 0xFF
                if (a < 16) {
                    trans++
                } else {
                    opaque++
                    val r = (p ushr 16) and 0xFF
                    val g = (p ushr 8) and 0xFF
                    val b = p and 0xFF
                    val mx = maxOf(r, g, b)
                    val mn = minOf(r, g, b)
                    if (mn >= 150 && mx - mn <= 45) light++
                    if (mx - mn > 60) color++
                    if (prev != null && abs(r - pr) <= 85 && abs(g - pg) <= 85 && abs(b - pb) <= 85) {
                        prevM++
                    }
                }
            }
            if (opaque == 0) {
                bmp.recycle()
                return false
            }
            val tr = trans.toFloat() / (w * h)
            val lr = light.toFloat() / opaque
            val cr = color.toFloat() / opaque
            val prRatio = prevM.toFloat() / opaque
            val minT = if (dateMode) 0.08f else 0.18f
            val minL = if (dateMode) 0.30f else 0.45f
            val maxC = if (dateMode) 0.18f else 0.12f
            val okDefault = tr >= minT && lr >= minL && cr <= maxC
            val okPrev = prev != null && tr >= 0.08f && prRatio >= 0.12f
            if (!okDefault && !okPrev) {
                bmp.recycle()
                return false
            }

            val tR = (target ushr 16) and 0xFF
            val tG = (target ushr 8) and 0xFF
            val tB = target and 0xFF
            val prevLum = if (prev != null) {
                0.299f * pr + 0.587f * pg + 0.114f * pb
            } else {
                255f
            }
            var changed = 0
            for (i in px.indices) {
                val p = px[i]
                val a = (p ushr 24) and 0xFF
                if (a < 16) continue
                val r = (p ushr 16) and 0xFF
                val g = (p ushr 8) and 0xFF
                val b = p and 0xFF
                val lum = 0.299f * r + 0.587f * g + 0.114f * b
                val sat = maxOf(r, g, b) - minOf(r, g, b)
                val matchPrev = prev != null &&
                    abs(r - pr) <= 95 && abs(g - pg) <= 95 && abs(b - pb) <= 95
                if (sat <= 60 || matchPrev) {
                    if (lum < 25f) continue
                    val denom = if (matchPrev && prevLum > 20f) prevLum else 255f
                    val k = (lum / denom).coerceIn(0f, 1.2f)
                    val nr = (tR * k).toInt().coerceIn(0, 255)
                    val ng = (tG * k).toInt().coerceIn(0, 255)
                    val nb = (tB * k).toInt().coerceIn(0, 255)
                    px[i] = (a shl 24) or (nr shl 16) or (ng shl 8) or nb
                    if (nr != r || ng != g || nb != b) changed++
                }
            }
            if (changed == 0) {
                bmp.recycle()
                return false
            }
            val out = Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
            bmp.recycle()
            val fmt = when (f.extension.lowercase()) {
                "jpg", "jpeg" -> Bitmap.CompressFormat.JPEG
                "webp" -> Bitmap.CompressFormat.WEBP
                else -> Bitmap.CompressFormat.PNG
            }
            FileOutputStream(f).use { out.compress(fmt, 100, it) }
            out.recycle()
            return true
        } catch (e: Exception) {
            return false
        }
    }

    private fun isExcludedUnlock(n: String): Boolean {
        val s = n.lowercase()
        val bad = listOf(
            "wall", "bg", "background", "back", "fore", "frame", "char",
            "overlay", "cover", "preview", "banner", "pic", "photo", "image",
            "girl", "body", "person", "miku", "mask", "shadow", "flash",
            "camera", "torch", "light", "shortcut", "btn", "button", "icon",
            "widget", "step", "health", "heart", "music", "weather", "date_bg",
            "lock_bg", "unlock_bg", "screen", "shot"
        )
        return bad.any { s.contains(it) }
    }

    private fun isClockDigit(n: String): Boolean {
        val s = n.lowercase()
        if (isExcludedUnlock(s)) return false
        if (s.contains("clock") || s.contains("time") || s.contains("hour") ||
            s.contains("minute") || s.contains("colon") || s.contains("digit") ||
            s.contains("number") || s.startsWith("num") || s.startsWith("am") ||
            s.startsWith("pm") || s.contains("_am") || s.contains("_pm")
        ) return true
        if (Regex("^[0-9]{1,2}\\.(png|webp)$").matches(s)) return true
        return s == "colon.png" || s == "colon.webp" || s == "dot.png" || s == "dot.webp"
    }

    private fun isDateImage(n: String): Boolean {
        val s = n.lowercase()
        if (isExcludedUnlock(s)) return false
        return s.contains("date") || s.contains("week") || s.contains("month") ||
            s.contains("day") || s.contains("calendar") || s.contains("weekday") ||
            s.contains("lunar") || s.contains("solar")
    }

    private fun replaceClockText(text: String, newRgb: String, prevRgb: String?): Pair<String, Int> {
        var count = 0
        val tag = Regex(
            "(<color[^>]*name\\s*=\\s*\"[^\"]*(clock|time|hour|minute|keyguard|unlock)[^\"]*\"[^>]*>\\s*#)([0-9A-Fa-f]{6,8})(\\s*</color>)",
            RegexOption.IGNORE_CASE
        )
        var res = tag.replace(text) { m ->
            val raw = m.groupValues[3]
            val rp = raw.takeLast(6).uppercase()
            if (rp == "FFFFFF" || (prevRgb != null && rp.equals(prevRgb, true)) || isBlueCode(raw)) {
                count++
                if (raw.length == 8) {
                    "${m.groupValues[1]}${raw.substring(0, 2)}$newRgb${m.groupValues[4]}"
                } else {
                    "${m.groupValues[1]}$newRgb${m.groupValues[4]}"
                }
            } else {
                m.value
            }
        }
        if (prevRgb != null) {
            res = Regex("#([0-9A-Fa-f]{6,8})").replace(res) { m ->
                val raw = m.groupValues[1]
                if (raw.takeLast(6).equals(prevRgb, true)) {
                    count++
                    if (raw.length == 8) "#${raw.substring(0, 2)}$newRgb" else "#$newRgb"
                } else {
                    m.value
                }
            }
        }
        return res to count
    }

    private fun replaceDateText(text: String, newRgb: String, prevRgb: String?): Pair<String, Int> {
        var count = 0
        fun replHexInLine(line: String): String {
            val low = line.lowercase()
            if (low.contains("background") || low.contains("wallpaper") || low.contains("bg_")) {
                return line
            }
            return Regex("#([0-9A-Fa-f]{6,8})").replace(line) { m ->
                val raw = m.groupValues[1]
                val rp = raw.takeLast(6).uppercase()
                if (isWhiteOrLight(raw) || isBlueCode(raw) ||
                    (prevRgb != null && rp.equals(prevRgb, true))
                ) {
                    count++
                    if (raw.length == 8) "#${raw.substring(0, 2)}$newRgb" else "#$newRgb"
                } else {
                    m.value
                }
            }
        }
        val attr = Regex(
            "(<[^>]*(?:date|week|month|day|calendar|weekday|lunar|solar)[^>]*?(?:color|textColor|fillColor|foreground)\\s*=\\s*\"#)([0-9A-Fa-f]{6,8})(\")",
            RegexOption.IGNORE_CASE
        )
        var res = attr.replace(text) { m ->
            val raw = m.groupValues[2]
            val rp = raw.takeLast(6).uppercase()
            if (isWhiteOrLight(raw) || isBlueCode(raw) ||
                (prevRgb != null && rp.equals(prevRgb, true))
            ) {
                count++
                if (raw.length == 8) {
                    "${m.groupValues[1]}${raw.substring(0, 2)}$newRgb${m.groupValues[3]}"
                } else {
                    "${m.groupValues[1]}$newRgb${m.groupValues[3]}"
                }
            } else {
                m.value
            }
        }
        val tag = Regex(
            "(<color[^>]*name\\s*=\\s*\"[^\"]*(date|week|month|day|calendar|weekday|lunar|solar)[^\"]*\"[^>]*>\\s*#)([0-9A-Fa-f]{6,8})(\\s*</color>)",
            RegexOption.IGNORE_CASE
        )
        res = tag.replace(res) { m ->
            val raw = m.groupValues[3]
            val rp = raw.takeLast(6).uppercase()
            if (isWhiteOrLight(raw) || isBlueCode(raw) ||
                (prevRgb != null && rp.equals(prevRgb, true))
            ) {
                count++
                if (raw.length == 8) {
                    "${m.groupValues[1]}${raw.substring(0, 2)}$newRgb${m.groupValues[4]}"
                } else {
                    "${m.groupValues[1]}$newRgb${m.groupValues[4]}"
                }
            } else {
                m.value
            }
        }
        val lines = res.split("\n").map { line ->
            val low = line.lowercase()
            val has = low.contains("date") || low.contains("week") ||
                low.contains("month") || low.contains("day") ||
                low.contains("calendar") || low.contains("weekday") ||
                low.contains("lunar") || low.contains("solar")
            if (has) replHexInLine(line) else line
        }
        return lines.joinToString("\n") to count
    }

    private fun processClockTextFile(f: File, newRgb: String, prevRgb: String?): Int {
        val nl = f.name.lowercase()
        val pl = f.path.lowercase()
        if (!(nl.contains("clock") || nl.contains("time") || nl.contains("keyguard") ||
                nl.contains("unlock") || pl.contains("/unlock/"))
        ) return 0
        return try {
            val (t, c) = replaceClockText(f.readText(Charsets.UTF_8), newRgb, prevRgb)
            if (c > 0) f.writeText(t, Charsets.UTF_8)
            c
        } catch (e: Exception) {
            0
        }
    }

    private fun processDateTextFile(f: File, newRgb: String, prevRgb: String?, force: Boolean): Int {
        val nl = f.name.lowercase()
        val pl = f.path.lowercase()
        val isDate = force || nl.contains("date") || nl.contains("week") ||
            nl.contains("month") || nl.contains("day") ||
            nl.contains("calendar") || nl.contains("unlock") ||
            pl.contains("/unlock/")
        if (!isDate) return 0
        return try {
            val (t, c) = replaceDateText(f.readText(Charsets.UTF_8), newRgb, prevRgb)
            if (c > 0) f.writeText(t, Charsets.UTF_8)
            c
        } catch (e: Exception) {
            0
        }
    }

    private fun processClockDir(
        dir: File, newRgb: String, prevRgb: String?,
        newColor: Int, prevColor: Int?, changed: MutableList<String>
    ): ChangeResult {
        var tc = 0
        var ic = 0
        dir.walkTopDown().forEach { f ->
            if (!f.isFile) return@forEach
            val ext = f.extension.lowercase()
            val n = f.name.lowercase()
            if (ext in setOf("xml", "json", "txt")) {
                val c = processClockTextFile(f, newRgb, prevRgb)
                if (c > 0) {
                    tc += c
                    changed.add(f.name)
                }
            } else if (ext in IMAGE_EXTS) {
                if (isClockDigit(n) && recolorSprite(f, newColor, prevColor, false)) {
                    ic++
                    changed.add(f.name)
                }
            }
        }
        return ChangeResult(tc, ic, changed)
    }

    private fun processDateDir(
        dir: File, newRgb: String, prevRgb: String?,
        newColor: Int, prevColor: Int?, changed: MutableList<String>
    ): ChangeResult {
        var tc = 0
        var ic = 0
        dir.walkTopDown().forEach { f ->
            if (!f.isFile) return@forEach
            val ext = f.extension.lowercase()
            val n = f.name.lowercase()
            if (ext in setOf("xml", "json", "txt", "lua", "js", "conf", "ini")) {
                val c = processDateTextFile(f, newRgb, prevRgb, dir.name.contains("date"))
                if (c > 0) {
                    tc += c
                    changed.add(f.name)
                }
            } else if (ext in IMAGE_EXTS) {
                if (isDateImage(n) && recolorSprite(f, newColor, prevColor, true)) {
                    ic++
                    changed.add(f.name)
                }
            }
        }
        return ChangeResult(tc, ic, changed)
    }

    private fun processNestedZipFor(
        zip: File, tmpRoot: File, newRgb: String, prevRgb: String?,
        newColor: Int, prevColor: Int?, isDate: Boolean, changed: MutableList<String>
    ): ChangeResult {
        var tc = 0
        var ic = 0
        val work = File(tmpRoot, "c_${zip.name.hashCode()}").apply {
            if (exists()) deleteRecursively()
            mkdirs()
        }
        try {
            extract(zip, work)
            val r = if (isDate) {
                processDateDir(work, newRgb, prevRgb, newColor, prevColor, changed)
            } else {
                processClockDir(work, newRgb, prevRgb, newColor, prevColor, changed)
            }
            tc += r.textChanges
            ic += r.imageChanges
            if (tc > 0 || ic > 0) repack(work, zip)
        } catch (e: Exception) {
            // ignorar
        } finally {
            work.deleteRecursively()
        }
        return ChangeResult(tc, ic, changed)
    }

    private fun replaceUnlockOrDateColor(
        themeDir: File, tempDir: File, newHex: String, prevHex: String?, isDate: Boolean
    ): ChangeResult {
        val parsed = parseHexColor(newHex) ?: return ChangeResult(0, 0, emptyList())
        val newRgb = toHexRgb(parsed)
        val prevParsed = prevHex?.let { parseHexColor(it) }
        val prevRgb = prevParsed?.let { toHexRgb(it) }
        if (tempDir.exists()) tempDir.deleteRecursively()
        tempDir.mkdirs()

        var tc = 0
        var ic = 0
        val changed = mutableListOf<String>()

        val unlockDir = File(themeDir, "unlock")
        if (unlockDir.exists()) {
            if (unlockDir.isDirectory) {
                val r = if (isDate) {
                    processDateDir(unlockDir, newRgb, prevRgb, parsed, prevParsed, changed)
                } else {
                    processClockDir(unlockDir, newRgb, prevRgb, parsed, prevParsed, changed)
                }
                tc += r.textChanges
                ic += r.imageChanges
            } else if (isZipFile(unlockDir)) {
                val r = processNestedZipFor(unlockDir, tempDir, newRgb, prevRgb, parsed, prevParsed, isDate, changed)
                tc += r.textChanges
                ic += r.imageChanges
            }
        }

        themeDir.listFiles()?.forEach { f ->
            if (f.isFile && f.name in COMPONENT_NAMES && isZipFile(f)) {
                val r = processNestedZipFor(f, tempDir, newRgb, prevRgb, parsed, prevParsed, isDate, changed)
                tc += r.textChanges
                ic += r.imageChanges
            }
        }

        themeDir.walkTopDown().forEach { f ->
            if (f.isFile &&
                f.extension.lowercase() in setOf("xml", "json", "txt", "lua", "js", "conf", "ini") &&
                f.name != "description.xml" &&
                !f.path.contains("/unlock/")
            ) {
                val c = if (isDate) {
                    processDateTextFile(f, newRgb, prevRgb, false)
                } else {
                    processClockTextFile(f, newRgb, prevRgb)
                }
                if (c > 0) {
                    tc += c
                    changed.add(f.name)
                }
            }
        }

        if (isDate) {
            themeDir.walkTopDown().forEach { f ->
                if (f.isFile && f.extension.lowercase() in IMAGE_EXTS &&
                    !f.path.contains("/unlock/") && isDateImage(f.name)
                ) {
                    if (recolorSprite(f, parsed, prevParsed, true)) {
                        ic++
                        changed.add(f.name)
                    }
                }
            }
        }

        tempDir.deleteRecursively()
        return ChangeResult(tc, ic, changed.distinct())
    }

    fun replaceClockColor(
        themeDir: File,
        tempDir: File,
        newHex: String,
        prevHex: String? = null
    ): ChangeResult {
        return replaceUnlockOrDateColor(themeDir, tempDir, newHex, prevHex, false)
    }

    fun replaceDateColor(
        themeDir: File,
        tempDir: File,
        newHex: String,
        prevHex: String? = null
    ): ChangeResult {
        return replaceUnlockOrDateColor(themeDir, tempDir, newHex, prevHex, true)
    }

    // ==================== AOD ====================

    private fun decodeBounds(f: File): Pair<Int, Int>? {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.absolutePath, o)
        return if (o.outWidth > 0 && o.outHeight > 0) o.outWidth to o.outHeight else null
    }

    private fun decodeFileSampled(f: File, max: Int = 2048): Bitmap? {
        val b = decodeBounds(f) ?: return null
        var s = 1
        while ((b.first / s) > max || (b.second / s) > max) s *= 2
        val o = BitmapFactory.Options().apply {
            inSampleSize = s
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        return BitmapFactory.decodeFile(f.absolutePath, o)
    }

    private fun decodeUriSampled(uri: Uri, ctx: Context, max: Int = 2048): Bitmap? {
        val bo = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        ctx.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, bo)
        }
        if (bo.outWidth <= 0 || bo.outHeight <= 0) return null
        var s = 1
        while ((bo.outWidth / s) > max || (bo.outHeight / s) > max) s *= 2
        val o = BitmapFactory.Options().apply {
            inSampleSize = s
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        return ctx.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, o)
        }
    }

    fun findWallpaperImage(dir: File): File? {
        val list = dir.walkTopDown()
            .filter { it.isFile && it.extension.lowercase() in IMAGE_EXTS }
            .filter { f ->
                val p = f.path.lowercase()
                val n = f.name.lowercase()
                val isWall = p.contains("/wallpaper/") || n.contains("wallpaper") ||
                    n.contains("home_wall") || n.contains("lock_wall") ||
                    n.contains("unlock_wall") || n == "home.jpg" || n == "home.png" ||
                    n == "lock.jpg" || n == "lock.png"
                val bad = n.contains("preview") || n.contains("banner") ||
                    n.contains("thumb") || n.contains("aod") || p.contains("/icons/")
                isWall && !bad
            }.toList()
        if (list.isEmpty()) return null
        return list.maxByOrNull { f ->
            val b = decodeBounds(f)
            if (b != null) b.first.toLong() * b.second else f.length()
        }
    }

    private fun circularAod(src: Bitmap, w: Int, h: Int): Bitmap {
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val cv = Canvas(out)
        cv.drawColor(Color.TRANSPARENT)
        val sz = minOf(w, h).toFloat()
        val rad = (sz / 2f) * 0.96f
        val cx = w / 2f
        val cy = h / 2f
        val sw = src.width.toFloat()
        val sh = src.height.toFloat()
        val ms = minOf(sw, sh)
        val sx = (sw - ms) / 2f
        val sy = (sh - ms) / 2f
        val sRect = RectF(sx, sy, sx + ms, sy + ms)
        val dRect = RectF(cx - rad, cy - rad, cx + rad, cy + rad)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        paint.shader = BitmapShader(src, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        val m = Matrix()
        m.setRectToRect(sRect, dRect, Matrix.ScaleToFit.CENTER)
        paint.shader.setLocalMatrix(m)
        cv.drawCircle(cx, cy, rad, paint)
        return out
    }

    private fun aodScore(f: File): Int {
        if (f.extension.lowercase() !in IMAGE_EXTS) return 0
        val n = f.name.lowercase()
        val p = f.path.lowercase()
        val c = "$p/$n"
        if (!(c.contains("aod") || c.contains("alwayson") || c.contains("always_on"))) return 0
        val bad = listOf(
            "icon", "battery", "charge", "charging", "digit", "num_",
            "button", "btn", "switch", "preview", "thumb", "small",
            "notification", "step"
        )
        if (bad.any { n.contains(it) }) return 0
        val b = decodeBounds(f) ?: return 0
        if (b.first < 120 || b.second < 120) return 0
        var sc = 10
        val good = listOf(
            "bg", "pic", "image", "cover", "wall", "custom", "main",
            "frame", "mask", "aod_pic", "aod_bg", "aod_image", "alwayson"
        )
        for (g in good) if (n.contains(g) || p.contains("/$g")) sc += 10
        sc += minOf(b.first, b.second) / 100
        return sc
    }

    private fun processAodDir(dir: File, src: Bitmap, changed: MutableList<String>): Int {
        val cands = dir.walkTopDown().filter { it.isFile && aodScore(it) > 0 }.toList()
        if (cands.isEmpty()) return 0
        val best = cands.maxByOrNull { aodScore(it) } ?: return 0
        val b = decodeBounds(best) ?: return 0
        val circ = circularAod(src, b.first, b.second)
        val fmt = if (best.extension.lowercase() == "webp") {
            Bitmap.CompressFormat.WEBP
        } else {
            Bitmap.CompressFormat.PNG
        }
        FileOutputStream(best).use { circ.compress(fmt, 100, it) }
        circ.recycle()
        changed.add(best.name)
        return 1
    }

    private fun processAodNested(zip: File, tmpRoot: File, src: Bitmap, changed: MutableList<String>): Int {
        val work = File(tmpRoot, "a_${zip.name.hashCode()}").apply {
            if (exists()) deleteRecursively()
            mkdirs()
        }
        var c = 0
        try {
            extract(zip, work)
            if (work.walkTopDown().none { it.isFile && aodScore(it) > 0 }) return 0
            c = processAodDir(work, src, changed)
            if (c > 0) repack(work, zip)
        } catch (e: Exception) {
            // ignorar
        } finally {
            work.deleteRecursively()
        }
        return c
    }

    fun replaceAodCircular(themeDir: File, tempDir: File, srcUri: Uri?, ctx: Context): AodResult {
        if (tempDir.exists()) tempDir.deleteRecursively()
        tempDir.mkdirs()
        var srcBmp: Bitmap? = null
        var used = ""
        if (srcUri != null) {
            srcBmp = decodeUriSampled(srcUri, ctx)
            used = "imagen seleccionada"
        } else {
            val w = findWallpaperImage(themeDir)
            if (w != null) {
                srcBmp = decodeFileSampled(w)
                used = "fondo del tema (${w.name})"
            }
        }
        if (srcBmp == null) {
            tempDir.deleteRecursively()
            return AodResult(emptyList(), "")
        }
        val changed = mutableListOf<String>()
        var total = 0
        val cands = themeDir.walkTopDown().filter { it.isFile && aodScore(it) > 0 }.toList()
        if (cands.isNotEmpty()) {
            val best = cands.maxByOrNull { aodScore(it) }
            if (best != null) {
                val b = decodeBounds(best)
                if (b != null) {
                    val circ = circularAod(srcBmp, b.first, b.second)
                    val fmt = if (best.extension.lowercase() == "webp") {
                        Bitmap.CompressFormat.WEBP
                    } else {
                        Bitmap.CompressFormat.PNG
                    }
                    FileOutputStream(best).use { circ.compress(fmt, 100, it) }
                    circ.recycle()
                    changed.add(best.name)
                    total++
                }
            }
        }
        themeDir.listFiles()?.forEach { f ->
            if (f.isFile && isZipFile(f) &&
                (f.name in COMPONENT_NAMES || f.name.lowercase().contains("systemui"))
            ) {
                total += processAodNested(f, tempDir, srcBmp, changed)
            }
        }
        if (!srcBmp.isRecycled) srcBmp.recycle()
        tempDir.deleteRecursively()
        return AodResult(changed.distinct(), used)
    }
}
