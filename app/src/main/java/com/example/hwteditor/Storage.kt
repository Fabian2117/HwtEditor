package com.example.hwteditor

import android.content.*
import android.graphics.*
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.util.Log
import org.json.*
import java.io.*
import java.text.SimpleDateFormat
import java.util.*
import java.util.zip.*
import kotlin.math.abs

const val LOG_TAG = "HwtEditor"

data class SavedThemeInfo(val file: File, val title: String, val sysColor: String?, val clockColor: String?, val dateColor: String?, val modified: Long)
data class FolderThemeItem(val name: String, val uri: Uri, val size: Long)
data class ManifestData(val name: String, val author: String, val version: String, val emui: String, val size: Int, val style: String)
data class IconPack(val id: String, val name: String, val author: String, val version: String, val emui: String, val iconSize: Int, val style: String, val iconCount: Int, val packDir: File, val importedAt: Long)
data class IconEntry(val packageName: String, val iconFile: File, val label: String)
data class InjectResult(val iconsInjected: Int, val iconsResized: Int, val iconsSkipped: Int, val targetInfo: String, val errors: List<String>)

object ThemesFolderManager {
    private const val PREFS = "hwt_editor_prefs"
    private const val KEY_TREE = "themes_tree_uri"

    fun saveTreeUri(ctx: Context, uri: Uri) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_TREE, uri.toString()).apply()
        try {
            ctx.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        } catch (_: SecurityException) {}
    }

    fun getTreeUri(ctx: Context): Uri? {
        val s = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_TREE, null)
        if (s == null) return null
        return Uri.parse(s)
    }

    fun queryDisplayName(ctx: Context, uri: Uri): String? {
        return try {
            ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        } catch (_: Exception) { null }
    }

    fun listHwt(ctx: Context, treeUri: Uri): List<FolderThemeItem> {
        val result = mutableListOf<FolderThemeItem>()
        try {
            val treeDocId = DocumentsContract.getTreeDocumentId(treeUri)
            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, treeDocId)
            val proj = arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE,
                DocumentsContract.Document.COLUMN_SIZE
            )
            ctx.contentResolver.query(childrenUri, proj, null, null, null)?.use { c ->
                while (c.moveToNext()) {
                    val docId = c.getString(0)
                    val name = c.getString(1) ?: continue
                    val mime = c.getString(2)
                    val size = if (c.isNull(3)) 0L else c.getLong(3)
                    if (mime != DocumentsContract.Document.MIME_TYPE_DIR && name.lowercase().endsWith(".hwt")) {
                        result.add(FolderThemeItem(name, DocumentsContract.buildDocumentUriUsingTree(treeUri, docId), size))
                    }
                }
            }
        } catch (_: Exception) {}
        return result.sortedBy { it.name.lowercase() }
    }

    fun copyToCache(ctx: Context, docUri: Uri, outFile: File): Boolean {
        return try {
            ctx.contentResolver.openInputStream(docUri)?.use { input -> outFile.outputStream().use { output -> input.copyTo(output) } }
            outFile.exists() && outFile.length() > 0
        } catch (_: Exception) { false }
    }

    fun overwriteDocument(ctx: Context, docUri: Uri, sourceFile: File): Boolean {
        return try {
            val out = ctx.contentResolver.openOutputStream(docUri, "wt")
                ?: ctx.contentResolver.openOutputStream(docUri, "rwt")
                ?: ctx.contentResolver.openOutputStream(docUri, "w") ?: return false
            out.use { o -> sourceFile.inputStream().use { it.copyTo(o) }; o.flush() }
            true
        } catch (_: Exception) { false }
    }

    fun backupOriginal(ctx: Context, docUri: Uri, name: String): File? {
        return try {
            val dir = File(ctx.getExternalFilesDir(null) ?: ctx.filesDir, "backups").apply { mkdirs() }
            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            val backup = File(dir, "${name.removeSuffix(".hwt")}_$stamp.hwt")
            copyToCache(ctx, docUri, backup)
            backup
        } catch (_: Exception) { null }
    }
}

object ThemeRepository {
    private const val PREFS = "hwt_editor_prefs"

    fun themesDir(ctx: Context): File {
        return File(ctx.getExternalFilesDir(null) ?: ctx.filesDir, "saved_themes").apply { mkdirs() }
    }

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private fun sysKey(f: String) = "sys_$f"
    private fun clockKey(f: String) = "clock_$f"
    private fun dateKey(f: String) = "date_$f"
    private fun titleKey(f: String) = "title_$f"

    fun saveTheme(ctx: Context, hwtFile: File, title: String, sysColor: String?, clockColor: String?, dateColor: String?, preferredFileName: String? = null): File {
        val base = preferredFileName?.takeIf { it.endsWith(".hwt", true) }?.removeSuffix(".hwt")?.removeSuffix(".HWT")?.takeIf { it.isNotBlank() }
            ?: title.replace(Regex("[^a-zA-Z0-9_\\- ]"), "_").trim().ifEmpty { "tema" }
        val dest = File(themesDir(ctx), "$base.hwt")
        hwtFile.copyTo(dest, overwrite = true)
        prefs(ctx).edit()
            .putString(titleKey(dest.name), title)
            .putString(sysKey(dest.name), sysColor)
            .putString(clockKey(dest.name), clockColor)
            .putString(dateKey(dest.name), dateColor)
            .apply()
        return dest
    }

    fun updateMeta(ctx: Context, hwtFile: File, sysColor: String?, clockColor: String?, dateColor: String?) {
        prefs(ctx).edit()
            .putString(sysKey(hwtFile.name), sysColor)
            .putString(clockKey(hwtFile.name), clockColor)
            .putString(dateKey(hwtFile.name), dateColor)
            .apply()
    }

    fun listThemes(ctx: Context): List<SavedThemeInfo> {
        val p = prefs(ctx)
        return themesDir(ctx).listFiles { f -> f.isFile && f.extension.equals("hwt", true) }?.map { f ->
            SavedThemeInfo(
                f,
                p.getString(titleKey(f.name), null) ?: f.nameWithoutExtension,
                p.getString(sysKey(f.name), null),
                p.getString(clockKey(f.name), null),
                p.getString(dateKey(f.name), null),
                f.lastModified()
            )
        }?.sortedByDescending { it.modified } ?: emptyList()
    }

    fun findMetaByTitle(ctx: Context, title: String): Triple<String?, String?, String?>? {
        val p = prefs(ctx)
        val match = themesDir(ctx).listFiles { f -> f.isFile && f.extension.equals("hwt", true) }
            ?.firstOrNull { f -> p.getString(titleKey(f.name), null)?.equals(title, true) == true }
        if (match == null) return null
        return Triple(p.getString(sysKey(match.name), null), p.getString(clockKey(match.name), null), p.getString(dateKey(match.name), null))
    }

    fun deleteTheme(ctx: Context, file: File) {
        file.delete()
        prefs(ctx).edit().remove(sysKey(file.name)).remove(clockKey(file.name)).remove(dateKey(file.name)).remove(titleKey(file.name)).apply()
    }
}

object IconPackParser {
    fun parseManifest(json: String): ManifestData? {
        return try {
            val o = JSONObject(json)
            ManifestData(
                o.optString("name", "Sin nombre"),
                o.optString("author", "Desconocido"),
                o.optString("version", "1.0"),
                o.optString("emui", "14.0"),
                o.optInt("size", 512),
                o.optString("style", "rounded")
            )
        } catch (e: Exception) { Log.e(LOG_TAG, "parseManifest: ${e.message}"); null }
    }

    fun parseMapping(json: String): Map<String, String> {
        return try {
            val o = JSONObject(json)
            val res = LinkedHashMap<String, String>()
            val keys = o.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val v = o.optString(k, "")
                if (k.isNotBlank() && v.isNotBlank()) res[k.trim()] = v.trim()
            }
            res
        } catch (e: Exception) { Log.e(LOG_TAG, "parseMapping: ${e.message}"); emptyMap() }
    }

    fun destinationFileName(pkg: String): String {
        val clean = pkg.trim().replace('/', '_').replace('\\', '_')
        return if (clean.lowercase().endsWith(".png")) clean else "$clean.png"
    }
}

object IconPackRepository {
    private const val PREFS = "hwt_icon_packs_prefs"
    private const val KEY_PACKS = "packs_json"

    fun packsRootDir(ctx: Context): File = File(ctx.cacheDir, "icon_packs").apply { mkdirs() }
    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun listPacks(ctx: Context): List<IconPack> {
        val raw = prefs(ctx).getString(KEY_PACKS, "[]") ?: "[]"
        val out = mutableListOf<IconPack>()
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val dir = File(o.optString("path", ""))
                if (dir.isDirectory) {
                    out.add(IconPack(
                        o.optString("id"), o.optString("name"), o.optString("author"),
                        o.optString("version"), o.optString("emui"), o.optInt("iconSize", 512),
                        o.optString("style"), o.optInt("iconCount", 0), dir, o.optLong("importedAt", 0L)
                    ))
                }
            }
        } catch (e: Exception) { Log.e(LOG_TAG, "listPacks: ${e.message}") }
        return out.sortedByDescending { it.importedAt }
    }

    private fun savePacks(ctx: Context, packs: List<IconPack>) {
        val arr = JSONArray()
        for (p in packs) {
            arr.put(JSONObject().apply {
                put("id", p.id); put("name", p.name); put("author", p.author); put("version", p.version)
                put("emui", p.emui); put("iconSize", p.iconSize); put("style", p.style)
                put("iconCount", p.iconCount); put("path", p.packDir.absolutePath); put("importedAt", p.importedAt)
            })
        }
        prefs(ctx).edit().putString(KEY_PACKS, arr.toString()).apply()
    }

    fun importZip(ctx: Context, uri: Uri): Result<IconPack> {
        return try {
            val tmp = File(ctx.cacheDir, "tmp_pack_${UUID.randomUUID()}").apply { if (exists()) deleteRecursively(); mkdirs() }
            ctx.contentResolver.openInputStream(uri)?.use { input ->
                ZipInputStream(input).use { zis ->
                    var e = zis.nextEntry
                    while (e != null) {
                        val out = File(tmp, e.name)
                        if (!out.canonicalPath.startsWith(tmp.canonicalPath)) { zis.closeEntry(); e = zis.nextEntry; continue }
                        if (e.isDirectory) out.mkdirs() else { out.parentFile?.mkdirs(); FileOutputStream(out).use { fos -> zis.copyTo(fos) } }
                        zis.closeEntry(); e = zis.nextEntry
                    }
                }
            } ?: return Result.failure(Exception("No se pudo abrir el ZIP"))

            val mf = File(tmp, "manifest.json")
            val mapf = File(tmp, "mapping.json")
            val iconsDir = File(tmp, "icons")
            if (!mf.exists()) return Result.failure(Exception("Falta manifest.json en la raíz"))
            if (!mapf.exists()) return Result.failure(Exception("Falta mapping.json en la raíz"))
            if (!iconsDir.isDirectory) return Result.failure(Exception("Falta carpeta icons/"))

            val man = IconPackParser.parseManifest(mf.readText(Charsets.UTF_8)) ?: return Result.failure(Exception("manifest.json inválido"))
            val map = IconPackParser.parseMapping(mapf.readText(Charsets.UTF_8))
            if (map.isEmpty()) return Result.failure(Exception("mapping.json vacío"))

            var count = 0
            for ((_, rel) in map) { if (File(tmp, rel).isFile) count++ }
            if (count == 0) return Result.failure(Exception("Ningún icono del mapping existe"))

            val packId = "${man.name.replace(Regex("[^a-zA-Z0-9_\\-]"), "_").take(20)}_${System.currentTimeMillis()}"
            val finalDir = File(packsRootDir(ctx), packId)
            if (finalDir.exists()) finalDir.deleteRecursively()
            if (!tmp.renameTo(finalDir)) { tmp.copyRecursively(finalDir, overwrite = true); tmp.deleteRecursively() }

            val pack = IconPack(packId, man.name, man.author, man.version, man.emui, man.size, man.style, count, finalDir, System.currentTimeMillis())
            val cur = listPacks(ctx).toMutableList()
            cur.add(0, pack)
            savePacks(ctx, cur)
            Result.success(pack)
        } catch (e: Exception) { Log.e(LOG_TAG, "importZip: ${e.message}"); Result.failure(e) }
    }

    fun deletePack(ctx: Context, pack: IconPack) {
        try { pack.packDir.deleteRecursively() } catch (_: Exception) {}
        savePacks(ctx, listPacks(ctx).filter { it.id != pack.id })
    }

    fun loadIconEntries(ctx: Context, pack: IconPack): List<IconEntry> {
        val mf = File(pack.packDir, "mapping.json")
        if (!mf.exists()) return emptyList()
        val map = IconPackParser.parseMapping(mf.readText(Charsets.UTF_8))
        val pm = ctx.packageManager
        val out = mutableListOf<IconEntry>()
        for ((pkg, rel) in map) {
            val f = File(pack.packDir, rel)
            if (f.isFile) {
                val label = try { pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString() } catch (_: Exception) { pkg }
                out.add(IconEntry(pkg, f, label))
            }
        }
        return out
    }
}

object DownloadsHelper {
    fun saveBytes(ctx: Context, subDir: String, fileName: String, mime: String, data: ByteArray): Uri? {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val resolver = ctx.contentResolver
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                    put(MediaStore.Downloads.MIME_TYPE, mime)
                    put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/$subDir")
                    put(MediaStore.Downloads.IS_PENDING, 1)
                }
                val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return null
                resolver.openOutputStream(uri)?.use { it.write(data) }
                values.clear()
                values.put(MediaStore.Downloads.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
                uri
            } else {
                val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), subDir).apply { mkdirs() }
                val f = File(dir, fileName)
                f.writeBytes(data)
                Uri.fromFile(f)
            }
        } catch (e: Exception) {
            Log.e(LOG_TAG, "saveBytes: ${e.message}")
            try {
                val dir = File(ctx.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), subDir).apply { mkdirs() }
                val f = File(dir, fileName)
                f.writeBytes(data)
                Uri.fromFile(f)
            } catch (_: Exception) { null }
        }
    }
}

object InstalledAppsExporter {
    data class AppInfo(val label: String, val packageName: String, val activity: String, val version: String)

    fun getLauncherApps(ctx: Context): List<AppInfo> {
        val pm = ctx.packageManager
        val intent = Intent(Intent.ACTION_MAIN, null).addCategory(Intent.CATEGORY_LAUNCHER)
        val infos = pm.queryIntentActivities(intent, 0)
        val map = LinkedHashMap<String, AppInfo>()
        for (ri in infos) {
            val pkg = ri.activityInfo.packageName ?: continue
            if (map.containsKey(pkg)) continue
            val label = try { ri.loadLabel(pm).toString() } catch (_: Exception) { pkg }
            val version = try { pm.getPackageInfo(pkg, 0).versionName ?: "" } catch (_: Exception) { "" }
            map[pkg] = AppInfo(label, pkg, ri.activityInfo.name ?: "", version)
        }
        return map.values.sortedBy { it.label.lowercase() }
    }

    fun exportJson(ctx: Context): Pair<Int, String?> {
        val apps = getLauncherApps(ctx)
        val arr = JSONArray()
        for (a in apps) {
            arr.put(JSONObject().apply {
                put("label", a.label); put("package", a.packageName)
                put("activity", a.activity); put("version", a.version)
            })
        }
        val uri = DownloadsHelper.saveBytes(ctx, "HwtEditor", "apps-export.json", "application/json", arr.toString(2).toByteArray(Charsets.UTF_8))
        return apps.size to uri?.toString()
    }
}

object IconInjector {
    private const val MAX_BYTES = 300 * 1024L
    private const val RESIZE_DIM = 256

    fun injectIcons(hwtDir: File, packDir: File): InjectResult {
        val mapf = File(packDir, "mapping.json")
        if (!mapf.exists()) return InjectResult(0, 0, 0, "", listOf("No existe mapping.json en el pack"))
        val mapping = IconPackParser.parseMapping(mapf.readText(Charsets.UTF_8))
        if (mapping.isEmpty()) return InjectResult(0, 0, 0, "", listOf("mapping.json vacío"))

        var injected = 0; var resized = 0; var skipped = 0
        val errors = mutableListOf<String>()
        val iconsPath = File(hwtDir, "icons")
        var nestedTemp: File? = null
        val targetDir: File
        val info: String

        if (iconsPath.isDirectory) {
            targetDir = iconsPath; info = "Carpeta icons/ existente"
        } else if (iconsPath.isFile && HwtManager.isZipFile(iconsPath)) {
            nestedTemp = File(hwtDir.parentFile ?: hwtDir, "tmp_icons_${System.currentTimeMillis()}").apply { if (exists()) deleteRecursively(); mkdirs() }
            HwtManager.extract(iconsPath, nestedTemp)
            targetDir = nestedTemp; info = "Archivo icons (ZIP) interno extraído"
        } else {
            iconsPath.mkdirs(); targetDir = iconsPath; info = "Carpeta icons/ creada desde cero"
        }

        for ((pkg, rel) in mapping) {
            try {
                val src = File(packDir, rel)
                if (!src.isFile) { skipped++; errors.add("Falta icono para $pkg ($rel)"); continue }
                val dest = File(targetDir, IconPackParser.destinationFileName(pkg))
                if (src.length() > MAX_BYTES) {
                    val bmp = BitmapFactory.decodeFile(src.absolutePath)
                    if (bmp != null) {
                        val sc = Bitmap.createScaledBitmap(bmp, RESIZE_DIM, RESIZE_DIM, true)
                        FileOutputStream(dest).use { sc.compress(Bitmap.CompressFormat.PNG, 100, it) }
                        if (sc != bmp) bmp.recycle()
                        sc.recycle(); resized++; injected++
                    } else { src.copyTo(dest, overwrite = true); injected++ }
                } else { src.copyTo(dest, overwrite = true); injected++ }
            } catch (e: Exception) { skipped++; errors.add("Error con $pkg: ${e.message}") }
        }

        if (nestedTemp != null) {
            try { HwtManager.repack(nestedTemp, iconsPath) } catch (e: Exception) { errors.add("No se pudo reempaquetar icons: ${e.message}") } finally { nestedTemp.deleteRecursively() }
        }
        return InjectResult(injected, resized, skipped, info, errors)
    }
}

object HwtManager {
    private val IMAGE_EXTS = setOf("png", "jpg", "jpeg", "webp", "bmp")
    private val COMPONENT_NAMES = setOf("com.android.systemui", "com.android.settings", "framework-res", "framework-res-hwext", "com.huawei.android.launcher", "com.android.mms", "ohos.global.systemres")
    private val KNOWN_BLUES = listOf("FF007DFF", "FF007AFF", "FF0A59F7", "FF2196F3", "FF1E88E5", "FF2962FF", "FF3B82F6", "FF0066FF", "FF0080FF", "FF007FFF", "FF1890FF", "FF1A73E8", "FF4285F4", "FF007AFA", "FF0D6EFD", "FF007BFF", "FF2563EB", "FF4F7FFF", "FF3D7EFF", "FF007DFE", "FF007CFD", "FF007BFE", "FF047DFF", "FF0A7DFF", "FF1880FF", "FF297AFF", "FF0072FF", "FF006EFF")

    data class ChangeResult(val textChanges: Int, val imageChanges: Int, val changedFiles: List<String>)
    data class AodResult(val changedFiles: List<String>, val usedSource: String)

    fun extract(zipFile: File, destDir: File) {
        if (destDir.exists()) destDir.deleteRecursively()
        destDir.mkdirs()
        ZipInputStream(FileInputStream(zipFile)).use { zis ->
            var e = zis.nextEntry
            while (e != null) {
                val out = File(destDir, e.name)
                if (!out.canonicalPath.startsWith(destDir.canonicalPath)) { zis.closeEntry(); e = zis.nextEntry; continue }
                if (e.isDirectory) out.mkdirs() else { out.parentFile?.mkdirs(); FileOutputStream(out).use { fos -> zis.copyTo(fos) } }
                zis.closeEntry(); e = zis.nextEntry
            }
        }
    }

    fun repack(sourceDir: File, outZip: File) {
        outZip.parentFile?.mkdirs()
        ZipOutputStream(FileOutputStream(outZip)).use { zos -> zipDir(sourceDir, sourceDir, zos) }
    }

    private fun zipDir(root: File, cur: File, zos: ZipOutputStream) {
        cur.listFiles()?.sortedBy { it.name }?.forEach { f ->
            val rel = f.relativeTo(root).path.replace('\\', '/')
            if (f.isDirectory) { zos.putNextEntry(ZipEntry("$rel/")); zos.closeEntry(); zipDir(root, f, zos) }
            else { zos.putNextEntry(ZipEntry(rel)); FileInputStream(f).use { it.copyTo(zos) }; zos.closeEntry() }
        }
    }

    fun isZipFile(file: File): Boolean {
        if (!file.exists() || file.length() < 4) return false
        return try {
            FileInputStream(file).use { fis ->
                val b = ByteArray(4)
                fis.read(b) == 4 && b[0] == 0x50.toByte() && b[1] == 0x4B.toByte() && b[2] == 0x03.toByte() && b[3] == 0x04.toByte()
            }
        } catch (_: Exception) { false }
    }

    fun listImages(dir: File): List<File> = dir.walkTopDown().filter { it.isFile && it.extension.lowercase() in IMAGE_EXTS }.sortedBy { it.relativeTo(dir).path }.toList()

    fun findDescriptionXml(dir: File): File? {
        val direct = File(dir, "description.xml")
        if (direct.exists()) return direct
        return dir.walkTopDown().firstOrNull { it.isFile && it.name.equals("description.xml", true) }
    }

    fun readTitle(dir: File): String? {
        return try {
            val f = findDescriptionXml(dir) ?: return null
            Regex("<title>(.*?)</title>", RegexOption.IGNORE_CASE).find(f.readText(Charsets.UTF_8))?.groupValues?.get(1)?.trim()
        } catch (_: Exception) { null }
    }

    fun replaceImage(original: File, uri: Uri, ctx: Context) {
        val bo = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(original.absolutePath, bo)
        val tw = bo.outWidth.takeIf { it > 0 } ?: 512
        val th = bo.outHeight.takeIf { it > 0 } ?: 512

        val nb = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, nb) }
        var s = 1
        while ((nb.outWidth / s) > tw * 2 || (nb.outHeight / s) > th * 2) s *= 2

        val opts = BitmapFactory.Options().apply { inSampleSize = s }
        val bmp = ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) } ?: return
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
        } catch (_: Exception) { null }
    }

    private fun toHexRgb(c: Int): String = String.format(Locale.US, "%06X", c and 0xFFFFFF)
    private fun argbLe(c: Int): ByteArray = byteArrayOf((c and 0xFF).toByte(), ((c ushr 8) and 0xFF).toByte(), ((c ushr 16) and 0xFF).toByte(), ((c ushr 24) and 0xFF).toByte())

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
            } else m.value
        }
        return out to count
    }

    private fun replaceInTextFile(f: File, newRgb: String, prevRgb: String?): Int {
        return try {
            val (t, c) = replaceTextColors(f.readText(Charsets.UTF_8), newRgb, prevRgb)
            if (c > 0) f.writeText(t, Charsets.UTF_8)
            c
        } catch (_: Exception) { 0 }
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
                    if (bytes[i] == t[0] && bytes[i + 1] == t[1] && bytes[i + 2] == t[2] && bytes[i + 3] == t[3]) {
                        bytes[i] = nb[0]; bytes[i + 1] = nb[1]; bytes[i + 2] = nb[2]; bytes[i + 3] = nb[3]
                        count++; i += 4
                    } else i++
                }
            }
            if (count > 0) f.writeBytes(bytes)
            count
        } catch (_: Exception) { 0 }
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

    private fun processNestedZip(zip: File, tmpRoot: File, newRgb: String, prevRgb: String?, newColor: Int, prevColor: Int?): Int {
        var total = 0
        val work = File(tmpRoot, "n_${zip.name.hashCode()}").apply { if (exists()) deleteRecursively(); mkdirs() }
        try {
            extract(zip, work)
            total += processDirColors(work, newRgb, prevRgb, newColor, prevColor)
            if (total > 0) repack(work, zip)
        } catch (_: Exception) { total += replaceInBinaryFile(zip, newColor, prevColor) } finally { work.deleteRecursively() }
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
                if (name in COMPONENT_NAMES || (f.length() < 15_000_000 && isZipFile(f) && ext !in IMAGE_EXTS)) {
                    if (isZipFile(f)) total += processNestedZip(f, tempDir, newRgb, prevRgb, parsed, prevParsed)
                    else if (name in COMPONENT_NAMES) total += replaceInBinaryFile(f, parsed, prevParsed)
                } else if (ext in setOf("xml", "json", "txt") && name != "description.xml") total += replaceInTextFile(f, newRgb, prevRgb)
            }
        }
        tempDir.deleteRecursively()
        return total
    }

    private fun recolorSprite(f: File, target: Int, prev: Int?, dateMode: Boolean): Boolean {
        return try {
            val bo = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(f.absolutePath, bo)
            if (bo.outWidth <= 0 || bo.outHeight <= 0) return false
            var s = 1
            while ((bo.outWidth / s) > 1600 || (bo.outHeight / s) > 1600) s *= 2
            val opts = BitmapFactory.Options().apply { inSampleSize = s; inPreferredConfig = Bitmap.Config.ARGB_8888 }
            val bmp = BitmapFactory.decodeFile(f.absolutePath, opts) ?: return false
            val w = bmp.width; val h = bmp.height
            val px = IntArray(w * h)
            bmp.getPixels(px, 0, w, 0, 0, w, h)

            var trans = 0; var opaque = 0; var light = 0; var color = 0; var prevM = 0
            val pr = if (prev != null) (prev ushr 16) and 0xFF else 0
            val pg = if (prev != null) (prev ushr 8) and 0xFF else 0
            val pb = if (prev != null) prev and 0xFF else 0

            for (p in px) {
                val a = (p ushr 24) and 0xFF
                if (a < 16) trans++ else {
                    opaque++
                    val r = (p ushr 16) and 0xFF; val g = (p ushr 8) and 0xFF; val b = p and 0xFF
                    val mx = maxOf(r, g, b); val mn = minOf(r, g, b)
                    if (mn >= 150 && mx - mn <= 45) light++
                    if (mx - mn > 60) color++
                    if (prev != null && abs(r - pr) <= 85 && abs(g - pg) <= 85 && abs(b - pb) <= 85) prevM++
                }
            }
            if (opaque == 0) { bmp.recycle(); return false }
            val tr = trans.toFloat() / (w * h)
            val lr = light.toFloat() / opaque
            val cr = color.toFloat() / opaque
            val prRatio = prevM.toFloat() / opaque
            val minT = if (dateMode) 0.08f else 0.18f
            val minL = if (dateMode) 0.30f else 0.45f
            val maxC = if (dateMode) 0.18f else 0.12f
            val okDefault = tr >= minT && lr >= minL && cr <= maxC
            val okPrev = prev != null && tr >= 0.08f && prRatio >= 0.12f
            if (!okDefault && !okPrev) { bmp.recycle(); return false }

            val tR = (target ushr 16) and 0xFF; val tG = (target ushr 8) and 0xFF; val tB = target and 0xFF
            val prevLum = if (prev != null) 0.299f * pr + 0.587f * pg + 0.114f * pb else 255f
            var changed = 0
            for (i in px.indices) {
                val p = px[i]
                val a = (p ushr 24) and 0xFF
                if (a < 16) continue
                val r = (p ushr 16) and 0xFF; val g = (p ushr 8) and 0xFF; val b = p and 0xFF
                val lum = 0.299f * r + 0.587f * g + 0.114f * b
                val sat = maxOf(r, g, b) - minOf(r, g, b)
                val matchPrev = prev != null && abs(r - pr) <= 95 && abs(g - pg) <= 95 && abs(b - pb) <= 95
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
            if (changed == 0) { bmp.recycle(); return false }
            val out = Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
            bmp.recycle()
            val fmt = when (f.extension.lowercase()) {
                "jpg", "jpeg" -> Bitmap.CompressFormat.JPEG
                "webp" -> Bitmap.CompressFormat.WEBP
                else -> Bitmap.CompressFormat.PNG
            }
            FileOutputStream(f).use { out.compress(fmt, 100, it) }
            out.recycle()
            true
        } catch (_: Exception) { false }
    }

    private fun isExcludedUnlock(n: String): Boolean {
        val s = n.lowercase()
        val bad = listOf("wall", "bg", "background", "back", "fore", "frame", "char", "overlay", "cover", "preview", "banner", "pic", "photo", "image", "girl", "body", "person", "miku", "mask", "shadow", "flash", "camera", "torch", "light", "shortcut", "btn", "button", "icon", "widget", "step", "health", "heart", "music", "weather", "date_bg", "lock_bg", "unlock_bg", "screen", "shot")
        return bad.any { s.contains(it) }
    }

    private fun isClockDigit(n: String): Boolean {
        val s = n.lowercase()
        if (isExcludedUnlock(s)) return false
        if (s.contains("clock") || s.contains("time") || s.contains("hour") || s.contains("minute") || s.contains("colon") || s.contains("digit") || s.contains("number") || s.startsWith("num") || s.startsWith("am") || s.startsWith("pm") || s.contains("_am") || s.contains("_pm")) return true
        if (Regex("^[0-9]{1,2}\\.(png|webp)$").matches(s)) return true
        return s == "colon.png" || s == "colon.webp" || s == "dot.png" || s == "dot.webp"
    }

    private fun isDateImage(n: String): Boolean {
        val s = n.lowercase()
        if (isExcludedUnlock(s)) return false
        return s.contains("date") || s.contains("week") || s.contains("month") || s.contains("day") || s.contains("calendar") || s.contains("weekday") || s.contains("lunar") || s.contains("solar")
    }

    private fun replaceClockText(text: String, newRgb: String, prevRgb: String?): Pair<String, Int> {
        var count = 0
        val tag = Regex("(<color[^>]*name\\s*=\\s*\"[^\"]*(clock|time|hour|minute|keyguard|unlock)[^\"]*\"[^>]*>\\s*#)([0-9A-Fa-f]{6,8})(\\s*</color>)", RegexOption.IGNORE_CASE)
        var res = tag.replace(text) { m ->
            val raw = m.groupValues[3]
            val rp = raw.takeLast(6).uppercase()
            if (rp == "FFFFFF" || (prevRgb != null && rp.equals(prevRgb, true)) || isBlueCode(raw)) {
                count++
                if (raw.length == 8) "${m.groupValues[1]}${raw.substring(0, 2)}$newRgb${m.groupValues[4]}" else "${m.groupValues[1]}$newRgb${m.groupValues[4]}"
            } else m.value
        }
        if (prevRgb != null) {
            res = Regex("#([0-9A-Fa-f]{6,8})").replace(res) { m ->
                val raw = m.groupValues[1]
                if (raw.takeLast(6).equals(prevRgb, true)) {
                    count++
                    if (raw.length == 8) "#${raw.substring(0, 2)}$newRgb" else "#$newRgb"
                } else m.value
            }
        }
        return res to count
    }

    private fun replaceDateText(text: String, newRgb: String, prevRgb: String?): Pair<String, Int> {
        var count = 0
        fun replHexInLine(line: String): String {
            val low = line.lowercase()
            if (low.contains("background") || low.contains("wallpaper") || low.contains("bg_")) return line
            return Regex("#([0-9A-Fa-f]{6,8})").replace(line) { m ->
                val raw = m.groupValues[1]
                val rp = raw.takeLast(6).uppercase()
                if (isWhiteOrLight(raw) || isBlueCode(raw) || (prevRgb != null && rp.equals(prevRgb, true))) {
                    count++
                    if (raw.length == 8) "#${raw.substring(0, 2)}$newRgb" else "#$newRgb"
                } else m.value
            }
        }
        val attr = Regex("(<[^>]*(?:date|week|month|day|calendar|weekday|lunar|solar)[^>]*?(?:color|textColor|fillColor|foreground)\\s*=\\s*\"#)([0-9A-Fa-f]{6,8})(\")", RegexOption.IGNORE_CASE)
        var res = attr.replace(text) { m ->
            val raw = m.groupValues[2]
            val rp = raw.takeLast(6).uppercase()
            if (isWhiteOrLight(raw) || isBlueCode(raw) || (prevRgb != null && rp.equals(prevRgb, true))) {
                count++
                if (raw.length == 8) "${m.groupValues[1]}${raw.substring(0, 2)}$newRgb${m.groupValues[3]}" else "${m.groupValues[1]}$newRgb${m.groupValues[3]}"
            } else m.value
        }
        val tag = Regex("(<color[^>]*name\\s*=\\s*\"[^\"]*(date|week|month|day|calendar|weekday|lunar|solar)[^\"]*\"[^>]*>\\s*#)([0-9A-Fa-f]{6,8})(\\s*</color>)", RegexOption.IGNORE_CASE)
        res = tag.replace(res) { m ->
            val raw = m.groupValues[3]
            val rp = raw.takeLast(6).uppercase()
            if (isWhiteOrLight(raw) || isBlueCode(raw) || (prevRgb != null && rp.equals(prevRgb, true))) {
                count++
                if (raw.length == 8) "${m.groupValues[1]}${raw.substring(0, 2)}$newRgb${m.groupValues[4]}" else "${m.groupValues[1]}$newRgb${m.groupValues[4]}"
            } else m.value
        }
        val lines = res.split("\n").map { line ->
            val low = line.lowercase()
            val has = low.contains("date") || low.contains("week") || low.contains("month") || low.contains("day") || low.contains("calendar") || low.contains("weekday") || low.contains("lunar") || low.contains("solar")
            if (has) replHexInLine(line) else line
        }
        return lines.joinToString("\n") to count
    }

    private fun processClockTextFile(f: File, newRgb: String, prevRgb: String?): Int {
        val nl = f.name.lowercase(); val pl = f.path.lowercase()
        if (!(nl.contains("clock") || nl.contains("time") || nl.contains("keyguard") || nl.contains("unlock") || pl.contains("/unlock/"))) return 0
        return try {
            val (t, c) = replaceClockText(f.readText(Charsets.UTF_8), newRgb, prevRgb)
            if (c > 0) f.writeText(t, Charsets.UTF_8)
            c
        } catch (_: Exception) { 0 }
    }

    private fun processDateTextFile(f: File, newRgb: String, prevRgb: String?, force: Boolean): Int {
        val nl = f.name.lowercase(); val pl = f.path.lowercase()
        val isDate = force || nl.contains("date") || nl.contains("week") || nl.contains("month") || nl.contains("day") || nl.contains("calendar") || nl.contains("unlock") || pl.contains("/unlock/")
        if (!isDate) return 0
        return try {
            val (t, c) = replaceDateText(f.readText(Charsets.UTF_8), newRgb, prevRgb)
            if (c > 0) f.writeText(t, Charsets.UTF_8)
            c
        } catch (_: Exception) { 0 }
    }

    private fun processClockDir(dir: File, newRgb: String, prevRgb: String?, newColor: Int, prevColor: Int?, changed: MutableList<String>): ChangeResult {
        var tc = 0; var ic = 0
        dir.walkTopDown().forEach { f ->
            if (!f.isFile) return@forEach
            val ext = f.extension.lowercase(); val n = f.name.lowercase()
            if (ext in setOf("xml", "json", "txt")) {
                val c = processClockTextFile(f, newRgb, prevRgb)
                if (c > 0) { tc += c; changed.add(f.name) }
            } else if (ext in IMAGE_EXTS && isClockDigit(n) && recolorSprite(f, newColor, prevColor, false)) {
                ic++; changed.add(f.name)
            }
        }
        return ChangeResult(tc, ic, changed)
    }

    private fun processDateDir(dir: File, newRgb: String, prevRgb: String?, newColor: Int, prevColor: Int?, changed: MutableList<String>): ChangeResult {
        var tc = 0; var ic = 0
        dir.walkTopDown().forEach { f ->
            if (!f.isFile) return@forEach
            val ext = f.extension.lowercase(); val n = f.name.lowercase()
            if (ext in setOf("xml", "json", "txt", "lua", "js", "conf", "ini")) {
                val c = processDateTextFile(f, newRgb, prevRgb, dir.name.contains("date"))
                if (c > 0) { tc += c; changed.add(f.name) }
            } else if (ext in IMAGE_EXTS && isDateImage(n) && recolorSprite(f, newColor, prevColor, true)) {
                ic++; changed.add(f.name)
            }
        }
        return ChangeResult(tc, ic, changed)
    }

    private fun processNestedZipFor(zip: File, tmpRoot: File, newRgb: String, prevRgb: String?, newColor: Int, prevColor: Int?, isDate: Boolean, changed: MutableList<String>): ChangeResult {
        var tc = 0; var ic = 0
        val work = File(tmpRoot, "c_${zip.name.hashCode()}").apply { if (exists()) deleteRecursively(); mkdirs() }
        try {
            extract(zip, work)
            val r = if (isDate) processDateDir(work, newRgb, prevRgb, newColor, prevColor, changed)
                    else processClockDir(work, newRgb, prevRgb, newColor, prevColor, changed)
            tc += r.textChanges; ic += r.imageChanges
            if (tc > 0 || ic > 0) repack(work, zip)
        } catch (_: Exception) {} finally { work.deleteRecursively() }
        return ChangeResult(tc, ic, changed)
    }

    private fun replaceUnlockOrDateColor(themeDir: File, tempDir: File, newHex: String, prevHex: String?, isDate: Boolean): ChangeResult {
        val parsed = parseHexColor(newHex) ?: return ChangeResult(0, 0, emptyList())
        val newRgb = toHexRgb(parsed)
        val prevParsed = prevHex?.let { parseHexColor(it) }
        val prevRgb = prevParsed?.let { toHexRgb(it) }
        if (tempDir.exists()) tempDir.deleteRecursively()
        tempDir.mkdirs()

        var tc = 0; var ic = 0
        val changed = mutableListOf<String>()

        val unlockDir = File(themeDir, "unlock")
        if (unlockDir.exists()) {
            if (unlockDir.isDirectory) {
                val r = if (isDate) processDateDir(unlockDir, newRgb, prevRgb, parsed, prevParsed, changed)
                        else processClockDir(unlockDir, newRgb, prevRgb, parsed, prevParsed, changed)
                tc += r.textChanges; ic += r.imageChanges
            } else if (isZipFile(unlockDir)) {
                val r = processNestedZipFor(unlockDir, tempDir, newRgb, prevRgb, parsed, prevParsed, isDate, changed)
                tc += r.textChanges; ic += r.imageChanges
            }
        }

        themeDir.listFiles()?.forEach { f ->
            if (f.isFile && f.name in COMPONENT_NAMES && isZipFile(f)) {
                val r = processNestedZipFor(f, tempDir, newRgb, prevRgb, parsed, prevParsed, isDate, changed)
                tc += r.textChanges; ic += r.imageChanges
            }
        }

        themeDir.walkTopDown().forEach { f ->
            if (f.isFile && f.extension.lowercase() in setOf("xml", "json", "txt", "lua", "js", "conf", "ini") && f.name != "description.xml" && !f.path.contains("/unlock/")) {
                val c = if (isDate) processDateTextFile(f, newRgb, prevRgb, false) else processClockTextFile(f, newRgb, prevRgb)
                if (c > 0) { tc += c; changed.add(f.name) }
            }
        }

        if (isDate) {
            themeDir.walkTopDown().forEach { f ->
                if (f.isFile && f.extension.lowercase() in IMAGE_EXTS && !f.path.contains("/unlock/") && isDateImage(f.name)) {
                    if (recolorSprite(f, parsed, prevParsed, true)) { ic++; changed.add(f.name) }
                }
            }
        }
        tempDir.deleteRecursively()
        return ChangeResult(tc, ic, changed.distinct())
    }

    fun replaceClockColor(themeDir: File, tempDir: File, newHex: String, prevHex: String? = null): ChangeResult {
        return replaceUnlockOrDateColor(themeDir, tempDir, newHex, prevHex, false)
    }

    fun replaceDateColor(themeDir: File, tempDir: File, newHex: String, prevHex: String? = null): ChangeResult {
        return replaceUnlockOrDateColor(themeDir, tempDir, newHex, prevHex, true)
    }

    private fun decodeBounds(f: File): Pair<Int, Int>? {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.absolutePath, o)
        return if (o.outWidth > 0 && o.outHeight > 0) o.outWidth to o.outHeight else null
    }

    private fun decodeFileSampled(f: File, max: Int = 2048): Bitmap? {
        val b = decodeBounds(f) ?: return null
        var s = 1
        while ((b.first / s) > max || (b.second / s) > max) s *= 2
        val o = BitmapFactory.Options().apply { inSampleSize = s; inPreferredConfig = Bitmap.Config.ARGB_8888 }
        return BitmapFactory.decodeFile(f.absolutePath, o)
    }

    private fun decodeUriSampled(uri: Uri, ctx: Context, max: Int = 2048): Bitmap? {
        val bo = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bo) }
        if (bo.outWidth <= 0 || bo.outHeight <= 0) return null
        var s = 1
        while ((bo.outWidth / s) > max || (bo.outHeight / s) > max) s *= 2
        val o = BitmapFactory.Options().apply { inSampleSize = s; inPreferredConfig = Bitmap.Config.ARGB_8888 }
        return ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, o) }
    }

    fun findWallpaperImage(dir: File): File? {
        val list = dir.walkTopDown().filter { it.isFile && it.extension.lowercase() in IMAGE_EXTS }.filter { f ->
            val p = f.path.lowercase(); val n = f.name.lowercase()
            val isWall = p.contains("/wallpaper/") || n.contains("wallpaper") || n.contains("home_wall") || n.contains("lock_wall") || n.contains("unlock_wall") || n == "home.jpg" || n == "home.png" || n == "lock.jpg" || n == "lock.png"
            val bad = n.contains("preview") || n.contains("banner") || n.contains("thumb") || n.contains("aod") || p.contains("/icons/")
            isWall && !bad
        }.toList()
        if (list.isEmpty()) return null
        return list.maxByOrNull { f -> val b = decodeBounds(f); if (b != null) b.first.toLong() * b.second else f.length() }
    }

    private fun circularAod(src: Bitmap, w: Int, h: Int): Bitmap {
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val cv = Canvas(out)
        cv.drawColor(Color.TRANSPARENT)
        val sz = minOf(w, h).toFloat(); val rad = (sz / 2f) * 0.96f
        val cx = w / 2f; val cy = h / 2f
        val sw = src.width.toFloat(); val sh = src.height.toFloat(); val ms = minOf(sw, sh)
        val sx = (sw - ms) / 2f; val sy = (sh - ms) / 2f
        val sRect = RectF(sx, sy, sx + ms, sy + ms); val dRect = RectF(cx - rad, cy - rad, cx + rad, cy + rad)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        paint.shader = BitmapShader(src, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        val m = Matrix(); m.setRectToRect(sRect, dRect, Matrix.ScaleToFit.CENTER); paint.shader.setLocalMatrix(m)
        cv.drawCircle(cx, cy, rad, paint)
        return out
    }

    private fun aodScore(f: File): Int {
        if (f.extension.lowercase() !in IMAGE_EXTS) return 0
        val n = f.name.lowercase(); val p = f.path.lowercase(); val c = "$p/$n"
        if (!(c.contains("aod") || c.contains("alwayson") || c.contains("always_on"))) return 0
        val bad = listOf("icon", "battery", "charge", "charging", "digit", "num_", "button", "btn", "switch", "preview", "thumb", "small", "notification", "step")
        if (bad.any { n.contains(it) }) return 0
        val b = decodeBounds(f) ?: return 0
        if (b.first < 120 || b.second < 120) return 0
        var sc = 10
        val good = listOf("bg", "pic", "image", "cover", "wall", "custom", "main", "frame", "mask", "aod_pic", "aod_bg", "aod_image", "alwayson")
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
        val fmt = if (best.extension.lowercase() == "webp") Bitmap.CompressFormat.WEBP else Bitmap.CompressFormat.PNG
        FileOutputStream(best).use { circ.compress(fmt, 100, it) }
        circ.recycle(); changed.add(best.name); return 1
    }

    private fun processAodNested(zip: File, tmpRoot: File, src: Bitmap, changed: MutableList<String>): Int {
        val work = File(tmpRoot, "a_${zip.name.hashCode()}").apply { if (exists()) deleteRecursively(); mkdirs() }
        var c = 0
        try {
            extract(zip, work)
            if (work.walkTopDown().none { it.isFile && aodScore(it) > 0 }) return 0
            c = processAodDir(work, src, changed)
            if (c > 0) repack(work, zip)
        } catch (_: Exception) {} finally { work.deleteRecursively() }
        return c
    }

    fun replaceAodCircular(themeDir: File, tempDir: File, srcUri: Uri?, ctx: Context): AodResult {
        if (tempDir.exists()) tempDir.deleteRecursively()
        tempDir.mkdirs()
        var srcBmp: Bitmap? = null
        var used = ""
        if (srcUri != null) {
            srcBmp = decodeUriSampled(srcUri, ctx); used = "imagen seleccionada"
        } else {
            val w = findWallpaperImage(themeDir)
            if (w != null) { srcBmp = decodeFileSampled(w); used = "fondo del tema (${w.name})" }
        }
        if (srcBmp == null) { tempDir.deleteRecursively(); return AodResult(emptyList(), "") }
        val changed = mutableListOf<String>()
        var total = 0
        val cands = themeDir.walkTopDown().filter { it.isFile && aodScore(it) > 0 }.toList()
        if (cands.isNotEmpty()) {
            val best = cands.maxByOrNull { aodScore(it) }
            if (best != null) {
                val b = decodeBounds(best)
                if (b != null) {
                    val circ = circularAod(srcBmp, b.first, b.second)
                    val fmt = if (best.extension.lowercase() == "webp") Bitmap.CompressFormat.WEBP else Bitmap.CompressFormat.PNG
                    FileOutputStream(best).use { circ.compress(fmt, 100, it) }
                    circ.recycle(); changed.add(best.name); total++
                }
            }
        }
        themeDir.listFiles()?.forEach { f ->
            if (f.isFile && isZipFile(f) && (f.name in COMPONENT_NAMES || f.name.lowercase().contains("systemui"))) total += processAodNested(f, tempDir, srcBmp, changed)
        }
        if (!srcBmp.isRecycled) srcBmp.recycle()
        tempDir.deleteRecursively()
        return AodResult(changed.distinct(), used)
    }
}
