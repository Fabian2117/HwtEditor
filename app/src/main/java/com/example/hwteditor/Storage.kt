package com.example.hwteditor

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.LinkedHashMap
import java.util.Locale
import java.util.UUID
import java.util.zip.ZipInputStream

data class SavedThemeInfo(
    val file: File,
    val title: String,
    val sysColor: String?,
    val clockColor: String?,
    val dateColor: String?,
    val modified: Long
)

data class FolderThemeItem(val name: String, val uri: Uri, val size: Long)

data class ManifestData(
    val name: String,
    val author: String,
    val version: String,
    val emui: String,
    val size: Int,
    val style: String
)

data class IconPack(
    val id: String,
    val name: String,
    val author: String,
    val version: String,
    val emui: String,
    val iconSize: Int,
    val style: String,
    val iconCount: Int,
    val packDir: File,
    val importedAt: Long
)

data class IconEntry(val packageName: String, val iconFile: File, val label: String)

data class InjectResult(
    val iconsInjected: Int,
    val iconsResized: Int,
    val iconsSkipped: Int,
    val targetInfo: String,
    val errors: List<String>
)

object ThemesFolderManager {
    private const val PREFS = "hwt_editor_prefs"
    private const val KEY_TREE = "themes_tree_uri"

    fun saveTreeUri(ctx: Context, uri: Uri) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY_TREE, uri.toString()).apply()
        try {
            ctx.contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )
        } catch (_: SecurityException) {}
    }

    fun getTreeUri(ctx: Context): Uri? {
        val s = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_TREE, null)
        if (s == null) return null
        return Uri.parse(s)
    }

    fun queryDisplayName(ctx: Context, uri: Uri): String? {
        return try {
            ctx.contentResolver.query(
                uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null
            )?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
        } catch (_: Exception) {
            null
        }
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
                    if (mime != DocumentsContract.Document.MIME_TYPE_DIR &&
                        name.lowercase().endsWith(".hwt")
                    ) {
                        result.add(
                            FolderThemeItem(
                                name,
                                DocumentsContract.buildDocumentUriUsingTree(treeUri, docId),
                                size
                            )
                        )
                    }
                }
            }
        } catch (_: Exception) {}
        return result.sortedBy { it.name.lowercase() }
    }

    fun copyToCache(ctx: Context, docUri: Uri, outFile: File): Boolean {
        return try {
            ctx.contentResolver.openInputStream(docUri)?.use { input ->
                outFile.outputStream().use { output -> input.copyTo(output) }
            }
            outFile.exists() && outFile.length() > 0
        } catch (_: Exception) {
            false
        }
    }

    fun overwriteDocument(ctx: Context, docUri: Uri, sourceFile: File): Boolean {
        return try {
            val out = ctx.contentResolver.openOutputStream(docUri, "wt")
                ?: ctx.contentResolver.openOutputStream(docUri, "rwt")
                ?: ctx.contentResolver.openOutputStream(docUri, "w")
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

    fun backupOriginal(ctx: Context, docUri: Uri, name: String): File? {
        return try {
            val dir = File(ctx.getExternalFilesDir(null) ?: ctx.filesDir, "backups")
                .apply { mkdirs() }
            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            val backup = File(dir, "${name.removeSuffix(".hwt")}_$stamp.hwt")
            copyToCache(ctx, docUri, backup)
            backup
        } catch (_: Exception) {
            null
        }
    }
}

object ThemeRepository {
    private const val PREFS = "hwt_editor_prefs"

    fun themesDir(ctx: Context): File =
        File(ctx.getExternalFilesDir(null) ?: ctx.filesDir, "saved_themes")
            .apply { mkdirs() }

    private fun prefs(ctx: Context) =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun sysKey(f: String) = "sys_$f"
    private fun clockKey(f: String) = "clock_$f"
    private fun dateKey(f: String) = "date_$f"
    private fun titleKey(f: String) = "title_$f"

    fun saveTheme(
        ctx: Context,
        hwtFile: File,
        title: String,
        sysColor: String?,
        clockColor: String?,
        dateColor: String?,
        preferredFileName: String? = null
    ): File {
        val base = preferredFileName
            ?.takeIf { it.endsWith(".hwt", true) }
            ?.removeSuffix(".hwt")?.removeSuffix(".HWT")
            ?.takeIf { it.isNotBlank() }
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

    fun updateMeta(
        ctx: Context,
        hwtFile: File,
        sysColor: String?,
        clockColor: String?,
        dateColor: String?
    ) {
        prefs(ctx).edit()
            .putString(sysKey(hwtFile.name), sysColor)
            .putString(clockKey(hwtFile.name), clockColor)
            .putString(dateKey(hwtFile.name), dateColor)
            .apply()
    }

    fun listThemes(ctx: Context): List<SavedThemeInfo> {
        val p = prefs(ctx)
        return themesDir(ctx)
            .listFiles { f -> f.isFile && f.extension.equals("hwt", true) }
            ?.map { f ->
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
        val match = themesDir(ctx)
            .listFiles { f -> f.isFile && f.extension.equals("hwt", true) }
            ?.firstOrNull { f ->
                p.getString(titleKey(f.name), null)?.equals(title, true) == true
            }
        if (match == null) return null
        return Triple(
            p.getString(sysKey(match.name), null),
            p.getString(clockKey(match.name), null),
            p.getString(dateKey(match.name), null)
        )
    }

    fun deleteTheme(ctx: Context, file: File) {
        file.delete()
        prefs(ctx).edit()
            .remove(sysKey(file.name))
            .remove(clockKey(file.name))
            .remove(dateKey(file.name))
            .remove(titleKey(file.name))
            .apply()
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
        } catch (e: Exception) {
            Log.e(LOG_TAG, "parseManifest: ${e.message}")
            null
        }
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
        } catch (e: Exception) {
            Log.e(LOG_TAG, "parseMapping: ${e.message}")
            emptyMap()
        }
    }

    fun destinationFileName(pkg: String): String {
        val clean = pkg.trim().replace('/', '_').replace('\\', '_')
        return if (clean.lowercase().endsWith(".png")) clean else "$clean.png"
    }
}

object IconPackRepository {
    private const val PREFS = "hwt_icon_packs_prefs"
    private const val KEY_PACKS = "packs_json"

    fun packsRootDir(ctx: Context): File =
        File(ctx.cacheDir, "icon_packs").apply { mkdirs() }

    private fun prefs(ctx: Context) =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun listPacks(ctx: Context): List<IconPack> {
        val raw = prefs(ctx).getString(KEY_PACKS, "[]") ?: "[]"
        val out = mutableListOf<IconPack>()
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val dir = File(o.optString("path", ""))
                if (dir.isDirectory) {
                    out.add(
                        IconPack(
                            o.optString("id"),
                            o.optString("name"),
                            o.optString("author"),
                            o.optString("version"),
                            o.optString("emui"),
                            o.optInt("iconSize", 512),
                            o.optString("style"),
                            o.optInt("iconCount", 0),
                            dir,
                            o.optLong("importedAt", 0L)
                        )
                    )
                }
            }
        } catch (e: Exception) {
            Log.e(LOG_TAG, "listPacks: ${e.message}")
        }
        return out.sortedByDescending { it.importedAt }
    }

    private fun savePacks(ctx: Context, packs: List<IconPack>) {
        val arr = JSONArray()
        for (p in packs) {
            arr.put(JSONObject().apply {
                put("id", p.id)
                put("name", p.name)
                put("author", p.author)
                put("version", p.version)
                put("emui", p.emui)
                put("iconSize", p.iconSize)
                put("style", p.style)
                put("iconCount", p.iconCount)
                put("path", p.packDir.absolutePath)
                put("importedAt", p.importedAt)
            })
        }
        prefs(ctx).edit().putString(KEY_PACKS, arr.toString()).apply()
    }

    fun importZip(ctx: Context, uri: Uri): Result<IconPack> {
        return try {
            val tmp = File(ctx.cacheDir, "tmp_pack_${UUID.randomUUID()}")
                .apply { if (exists()) deleteRecursively(); mkdirs() }
            ctx.contentResolver.openInputStream(uri)?.use { input ->
                ZipInputStream(input).use { zis ->
                    var e = zis.nextEntry
                    while (e != null) {
                        val out = File(tmp, e.name)
                        if (!out.canonicalPath.startsWith(tmp.canonicalPath)) {
                            zis.closeEntry(); e = zis.nextEntry; continue
                        }
                        if (e.isDirectory) out.mkdirs()
                        else {
                            out.parentFile?.mkdirs()
                            FileOutputStream(out).use { fos -> zis.copyTo(fos) }
                        }
                        zis.closeEntry()
                        e = zis.nextEntry
                    }
                }
            } ?: return Result.failure(Exception("No se pudo abrir el ZIP"))

            val mf = File(tmp, "manifest.json")
            val mapf = File(tmp, "mapping.json")
            val iconsDir = File(tmp, "icons")
            if (!mf.exists()) return Result.failure(Exception("Falta manifest.json en la raíz"))
            if (!mapf.exists()) return Result.failure(Exception("Falta mapping.json en la raíz"))
            if (!iconsDir.isDirectory) return Result.failure(Exception("Falta carpeta icons/"))

            val man = IconPackParser.parseManifest(mf.readText(Charsets.UTF_8))
                ?: return Result.failure(Exception("manifest.json inválido"))
            val map = IconPackParser.parseMapping(mapf.readText(Charsets.UTF_8))
            if (map.isEmpty()) return Result.failure(Exception("mapping.json vacío"))

            var count = 0
            for ((_, rel) in map) {
                if (File(tmp, rel).isFile) count++
            }
            if (count == 0) return Result.failure(Exception("Ningún icono del mapping existe"))

            val packId = "${man.name.replace(Regex("[^a-zA-Z0-9_\\-]"), "_").take(20)}_${System.currentTimeMillis()}"
            val finalDir = File(packsRootDir(ctx), packId)
            if (finalDir.exists()) finalDir.deleteRecursively()
            if (!tmp.renameTo(finalDir)) {
                tmp.copyRecursively(finalDir, overwrite = true)
                tmp.deleteRecursively()
            }

            val pack = IconPack(
                packId, man.name, man.author, man.version, man.emui,
                man.size, man.style, count, finalDir, System.currentTimeMillis()
            )
            val cur = listPacks(ctx).toMutableList()
            cur.add(0, pack)
            savePacks(ctx, cur)
            Log.d(LOG_TAG, "Pack importado: ${pack.name} ($count iconos)")
            Result.success(pack)
        } catch (e: Exception) {
            Log.e(LOG_TAG, "importZip: ${e.message}")
            Result.failure(e)
        }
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
                val label = try {
                    pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
                } catch (_: Exception) { pkg }
                out.add(IconEntry(pkg, f, label))
            }
        }
        return out
    }
}

object DownloadsHelper {
    fun saveBytes(
        ctx: Context,
        subDir: String,
        fileName: String,
        mime: String,
        data: ByteArray
    ): Uri? {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val resolver = ctx.contentResolver
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                    put(MediaStore.Downloads.MIME_TYPE, mime)
                    put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/$subDir")
                    put(MediaStore.Downloads.IS_PENDING, 1)
                }
                val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    ?: return null
                resolver.openOutputStream(uri)?.use { it.write(data) }
                values.clear()
                values.put(MediaStore.Downloads.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
                uri
            } else {
                val dir = File(
                    Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                    subDir
                ).apply { mkdirs() }
                val f = File(dir, fileName)
                f.writeBytes(data)
                Uri.fromFile(f)
            }
        } catch (e: Exception) {
            Log.e(LOG_TAG, "saveBytes: ${e.message}")
            try {
                val dir = File(
                    ctx.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS),
                    subDir
                ).apply { mkdirs() }
                val f = File(dir, fileName)
                f.writeBytes(data)
                Uri.fromFile(f)
            } catch (_: Exception) {
                null
            }
        }
    }
}

object InstalledAppsExporter {
    data class AppInfo(
        val label: String,
        val packageName: String,
        val activity: String,
        val version: String
    )

    fun getLauncherApps(ctx: Context): List<AppInfo> {
        val pm = ctx.packageManager
        val intent = Intent(Intent.ACTION_MAIN, null)
            .addCategory(Intent.CATEGORY_LAUNCHER)
        val infos = pm.queryIntentActivities(intent, 0)
        val map = LinkedHashMap<String, AppInfo>()
        for (ri in infos) {
            val pkg = ri.activityInfo.packageName ?: continue
            if (map.containsKey(pkg)) continue
            val label = try { ri.loadLabel(pm).toString() } catch (_: Exception) { pkg }
            val version = try {
                pm.getPackageInfo(pkg, 0).versionName ?: ""
            } catch (_: Exception) { "" }
            map[pkg] = AppInfo(label, pkg, ri.activityInfo.name ?: "", version)
        }
        return map.values.sortedBy { it.label.lowercase() }
    }

    fun exportJson(ctx: Context): Pair<Int, String?> {
        val apps = getLauncherApps(ctx)
        val arr = JSONArray()
        for (a in apps) {
            arr.put(JSONObject().apply {
                put("label", a.label)
                put("package", a.packageName)
                put("activity", a.activity)
                put("version", a.version)
            })
        }
        val uri = DownloadsHelper.saveBytes(
            ctx,
            "HwtEditor",
            "apps-export.json",
            "application/json",
            arr.toString(2).toByteArray(Charsets.UTF_8)
        )
        Log.d(LOG_TAG, "Exportadas ${apps.size} apps -> $uri")
        return apps.size to uri?.toString()
    }
}

object IconInjector {
    private const val MAX_BYTES = 300 * 1024L
    private const val RESIZE_DIM = 256

    fun injectIcons(hwtDir: File, packDir: File): InjectResult {
        val mapf = File(packDir, "mapping.json")
        if (!mapf.exists()) {
            return InjectResult(0, 0, 0, "", listOf("No existe mapping.json en el pack"))
        }
        val mapping = IconPackParser.parseMapping(mapf.readText(Charsets.UTF_8))
        if (mapping.isEmpty()) {
            return InjectResult(0, 0, 0, "", listOf("mapping.json vacío"))
        }

        var injected = 0
        var resized = 0
        var skipped = 0
        val errors = mutableListOf<String>()

        val iconsPath = File(hwtDir, "icons")
        var nestedTemp: File? = null
        val targetDir: File
        val info: String

        when {
            iconsPath.isDirectory -> {
                targetDir = iconsPath
                info = "Carpeta icons/ existente"
                Log.d(LOG_TAG, "injectIcons: usando icons/ existente")
            }
            iconsPath.isFile && HwtManager.isZipFile(iconsPath) -> {
                nestedTemp = File(
                    hwtDir.parentFile ?: hwtDir,
                    "tmp_icons_${System.currentTimeMillis()}"
                ).apply { if (exists()) deleteRecursively(); mkdirs() }
                HwtManager.extract(iconsPath, nestedTemp)
                targetDir = nestedTemp
                info = "Archivo icons (ZIP) interno extraído y reempaquetado"
                Log.d(LOG_TAG, "injectIcons: icons es ZIP interno")
            }
            else -> {
                iconsPath.mkdirs()
                targetDir = iconsPath
                info = "Carpeta icons/ creada desde cero"
                Log.d(LOG_TAG, "injectIcons: creando icons/ nueva")
            }
        }

        for ((pkg, rel) in mapping) {
            try {
                val src = File(packDir, rel)
                if (!src.isFile) {
                    skipped++
                    errors.add("Falta icono para $pkg ($rel)")
                    continue
                }
                val dest = File(targetDir, IconPackParser.destinationFileName(pkg))
                if (src.length() > MAX_BYTES) {
                    val bmp = BitmapFactory.decodeFile(src.absolutePath)
                    if (bmp != null) {
                        val sc = Bitmap.createScaledBitmap(bmp, RESIZE_DIM, RESIZE_DIM, true)
                        FileOutputStream(dest).use {
                            sc.compress(Bitmap.CompressFormat.PNG, 100, it)
                        }
                        if (sc != bmp) bmp.recycle()
                        sc.recycle()
                        resized++
                        injected++
                        Log.d(LOG_TAG, "Icono reescalado (>300KB): $pkg")
                    } else {
                        src.copyTo(dest, overwrite = true)
                        injected++
                    }
                } else {
                    src.copyTo(dest, overwrite = true)
                    injected++
                }
            } catch (e: Exception) {
                skipped++
                errors.add("Error con $pkg: ${e.message}")
                Log.e(LOG_TAG, "injectIcons $pkg: ${e.message}")
            }
        }

        if (nestedTemp != null) {
            try {
                HwtManager.repack(nestedTemp, iconsPath)
            } catch (e: Exception) {
                errors.add("No se pudo reempaquetar icons: ${e.message}")
            } finally {
                nestedTemp.deleteRecursively()
            }
        }

        Log.d(LOG_TAG, "injectIcons: injected=$injected resized=$resized skipped=$skipped target=$info")
        return InjectResult(injected, resized, skipped, info, errors)
    }
}
