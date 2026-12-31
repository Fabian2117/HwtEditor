package com.example.hwteditor

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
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
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.ui.platform.LocalContext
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
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import java.util.zip.ZipInputStream

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { MaterialTheme { EditorScreen(this) } }
    }
}

private object ThemeIconCleaner {
    fun wipeIconsModuleCompletely(extractedDir: File): Int {
        var deleted = 0

        // 1. Borrar carpetas completas de íconos y módulos de launcher/iconos
        extractedDir.walkTopDown()
            .filter { dir ->
                dir != extractedDir && dir.isDirectory && (
                    dir.name.equals("icons", ignoreCase = true) ||
                        dir.name.contains("icon", ignoreCase = true) ||
                        dir.name.equals("com.huawei.android.launcher", ignoreCase = true) ||
                        dir.name.startsWith("drawable", ignoreCase = true)
                    )
            }
            .sortedByDescending { it.absolutePath.length }
            .forEach { dir ->
                if (dir.exists() && dir.deleteRecursively()) deleted++
            }

        // 2. Borrar sub-ZIPs o archivos sueltos de íconos / appfilter / máscaras
        extractedDir.walkTopDown()
            .filter { file ->
                file.isFile &&
                    !file.path.contains("wallpaper", ignoreCase = true) &&
                    !file.path.contains("lockscreen", ignoreCase = true) &&
                    !file.path.contains("aod", ignoreCase = true) &&
                    !file.name.equals("description.xml", ignoreCase = true) &&
                    (
                        file.name.contains("icon", ignoreCase = true) ||
                            file.name.equals("appfilter.xml", ignoreCase = true) ||
                            (file.extension.equals("zip", ignoreCase = true) &&
                                file.name.contains("launcher", ignoreCase = true))
                        )
            }
            .forEach { file ->
                if (file.delete()) deleted++
            }

        // 3. Recrear carpeta icons vacía para inyectar desde cero
        File(extractedDir, "icons").mkdirs()
        return deleted
    }
}

private object LocalIconXmlGenerator {
    private fun drawableName(pkg: String): String =
        pkg.trim().lowercase(Locale.US).replace(Regex("[^a-z0-9_]"), "_")

    private fun escapeXml(raw: String): String = raw
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&apos;")

    fun generateOrUpdateAppFilter(
        apps: List<InstalledAppsExporter.AppInfo>,
        existingXmlFile: File,
        outXmlFile: File
    ): Int {
        val existingComponents = LinkedHashSet<String>()
        val existingItems = ArrayList<String>()

        if (existingXmlFile.isFile) {
            val content = existingXmlFile.readText(Charsets.UTF_8)
            val pattern = Regex("<item\\b[^>]*component=\"([^\"]+)\"[^>]*/?>")
            pattern.findAll(content).forEach { match ->
                val comp = match.groupValues[1]
                if (existingComponents.add(comp)) {
                    existingItems.add(match.value)
                }
            }
        }

        var added = 0
        for (app in apps) {
            val activityName = app.activity.ifBlank { "MainActivity" }
            val key = "ComponentInfo{${app.packageName}/$activityName}"
            if (key in existingComponents) continue

            val drawable = drawableName(app.packageName)
            existingComponents.add(key)
            existingItems.add(
                "    <item component=\"${escapeXml(key)}\" drawable=\"${escapeXml(drawable)}\" label=\"${escapeXml(app.label)}\" />"
            )
            added++
        }

        val sb = StringBuilder()
        sb.appendLine("<?xml version=\"1.0\" encoding=\"utf-8\"?>")
        sb.appendLine("<resources>")
        existingItems.forEach { sb.appendLine(it) }
        sb.appendLine("</resources>")

        outXmlFile.parentFile?.mkdirs()
        outXmlFile.writeText(sb.toString(), Charsets.UTF_8)
        return added
    }
}

private fun syncPackXmlAndExportSafe(ctx: Context, pack: IconPack?): Pair<Int, String?> {
    val apps = InstalledAppsExporter.getLauncherApps(ctx)
    val baseDir = pack?.packDir ?: File(ctx.filesDir, "custom_pack").apply { mkdirs() }
    val existingXml = File(baseDir, "appfilter.xml")
    val stagedXml = File(ctx.cacheDir, "work/appfilter_latest.xml")
    val added = LocalIconXmlGenerator.generateOrUpdateAppFilter(
        apps = apps,
        existingXmlFile = existingXml,
        outXmlFile = stagedXml
    )
    existingXml.parentFile?.mkdirs()
    stagedXml.copyTo(existingXml, overwrite = true)
    val uri = DownloadsHelper.saveBytes(
        ctx,
        "HwtEditor",
        "appfilter.xml",
        "application/xml",
        stagedXml.readBytes()
    )
    return added to uri?.toString()
}

private object FlexiblePackImporter {
    fun importZipWithoutManifest(ctx: Context, uri: Uri): Result<IconPack> {
        return try {
            val rawName = ThemesFolderManager.queryDisplayName(ctx, uri)
                ?.removeSuffix(".zip")?.removeSuffix(".ZIP")
                ?.ifBlank { "pack_externo" } ?: "pack_externo"
            val safeSlug = rawName.replace(Regex("[^A-Za-z0-9_-]"), "_").take(20)
            val packId = "ext_${safeSlug}_${System.currentTimeMillis()}"
            val rootDir = File(IconPackRepository.packsRootDir(ctx), packId)
            val tempExtract = File(ctx.cacheDir, "pack_ext_${System.currentTimeMillis()}").apply { mkdirs() }

            ctx.contentResolver.openInputStream(uri)?.use { input ->
                ZipInputStream(input.buffered()).use { zip ->
                    var entry = zip.nextEntry
                    while (entry != null) {
                        val safeName = entry.name.replace('\\', '/').removePrefix("/")
                        if (safeName.isNotBlank() && !safeName.contains("..")) {
                            val out = File(tempExtract, safeName)
                            if (entry.isDirectory) {
                                out.mkdirs()
                            } else {
                                out.parentFile?.mkdirs()
                                FileOutputStream(out).use { fos -> zip.copyTo(fos) }
                            }
                        }
                        zip.closeEntry()
                        entry = zip.nextEntry
                    }
                }
            } ?: return Result.failure(Exception("No se pudo abrir el ZIP"))

            val iconsDest = File(rootDir, "icons").apply { mkdirs() }
            val supportedExts = setOf("png", "webp", "jpg", "jpeg")
            val imageFiles = tempExtract.walkTopDown().filter { file ->
                file.isFile && file.extension.lowercase(Locale.US) in supportedExts
            }.toList()

            if (imageFiles.isEmpty()) {
                tempExtract.deleteRecursively()
                return Result.failure(Exception("El ZIP no contiene imágenes de iconos"))
            }

            val mappingJson = JSONObject()
            for (img in imageFiles) {
                val baseName = img.nameWithoutExtension
                val destPng = File(iconsDest, "$baseName.png")
                if (img.extension.equals("png", true)) {
                    img.copyTo(destPng, overwrite = true)
                } else {
                    val bmp = BitmapFactory.decodeFile(img.absolutePath)
                    if (bmp != null) {
                        FileOutputStream(destPng).use { fos -> bmp.compress(Bitmap.CompressFormat.PNG, 100, fos) }
                        bmp.recycle()
                    }
                }
                val pkgKey = if (baseName.contains('.')) baseName else baseName.replace('_', '.')
                mappingJson.put(pkgKey, "icons/$baseName.png")
            }

            val existingMappingFile = tempExtract.walkTopDown().firstOrNull { it.isFile && it.name.equals("mapping.json", true) }
            if (existingMappingFile != null) {
                try {
                    val importedMap = JSONObject(existingMappingFile.readText(Charsets.UTF_8))
                    val keys = importedMap.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        val rel = importedMap.optString(k)
                        if (rel.isNotBlank()) mappingJson.put(k, rel)
                    }
                } catch (_: Exception) {}
            }

            val existingAppFilter = tempExtract.walkTopDown().firstOrNull { it.isFile && it.name.equals("appfilter.xml", true) }
            if (existingAppFilter != null) {
                existingAppFilter.copyTo(File(rootDir, "appfilter.xml"), overwrite = true)
            }

            val manifestFile = File(rootDir, "manifest.json")
            val importedManifest = tempExtract.walkTopDown().firstOrNull { it.isFile && it.name.equals("manifest.json", true) }
            if (importedManifest != null) {
                importedManifest.copyTo(manifestFile, overwrite = true)
            } else {
                manifestFile.writeText(
                    JSONObject().apply {
                        put("name", rawName)
                        put("author", "Externo")
                        put("version", "1.0")
                        put("emui", "14.0")
                        put("size", 256)
                        put("style", "external")
                    }.toString(2),
                    Charsets.UTF_8
                )
            }

            File(rootDir, "mapping.json").writeText(mappingJson.toString(2), Charsets.UTF_8)
            tempExtract.deleteRecursively()

            val pack = IconPack(
                id = packId,
                name = rawName,
                author = "Externo",
                version = "1.0",
                emui = "14.0",
                iconSize = 256,
                style = "external",
                iconCount = mappingJson.length(),
                packDir = rootDir,
                importedAt = System.currentTimeMillis()
            )

            val prefs = ctx.getSharedPreferences("hwt_icon_packs_prefs", Context.MODE_PRIVATE)
            val list = IconPackRepository.listPacks(ctx).filterNot { it.id == packId }.toMutableList().apply { add(0, pack) }
            val arr = JSONArray()
            for (pk in list) {
                arr.put(JSONObject().apply {
                    put("id", pk.id); put("name", pk.name); put("author", pk.author)
                    put("version", pk.version); put("emui", pk.emui); put("iconSize", pk.iconSize)
                    put("style", pk.style); put("iconCount", pk.iconCount)
                    put("path", pk.packDir.absolutePath); put("importedAt", pk.importedAt)
                })
            }
            prefs.edit().putString("packs_json", arr.toString()).apply()

            Result.success(pack)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }
}

private object ThemeAiPromptBuilder {
    data class AppContextReport(
        val totalApps: Int,
        val newApps: List<InstalledAppsExporter.AppInfo>,
        val dataFilePath: String,
        val promptText: String,
        val promptFilePath: String
    )

    fun detectAndBuild(
        ctx: Context,
        themeTitle: String,
        fileName: String,
        sysColor: String?,
        clockColor: String?,
        dateColor: String?
    ): AppContextReport {
        val apps = InstalledAppsExporter.getLauncherApps(ctx)
        val snapshotFile = File(ctx.filesDir, "known_apps_snapshot.json")
        val previousPkgs = LinkedHashSet<String>()
        if (snapshotFile.isFile) {
            try {
                val arr = JSONArray(snapshotFile.readText(Charsets.UTF_8))
                for (i in 0 until arr.length()) previousPkgs.add(arr.optString(i))
            } catch (_: Exception) {}
        }

        val newApps = if (previousPkgs.isEmpty()) emptyList() else apps.filter { it.packageName !in previousPkgs }

        val snapArr = JSONArray()
        apps.forEach { snapArr.put(it.packageName) }
        snapshotFile.writeText(snapArr.toString(), Charsets.UTF_8)

        val payload = JSONObject().apply {
            put("themeTitle", themeTitle)
            put("themeFile", fileName)
            put("colors", JSONObject().apply {
                put("system", sysColor ?: "")
                put("clock", clockColor ?: "")
                put("date", dateColor ?: "")
            })
            put("totalApps", apps.size)
            put("newAppsCount", newApps.size)
            put("newApps", JSONArray().apply {
                newApps.forEach { a ->
                    put(JSONObject().apply {
                        put("label", a.label)
                        put("package", a.packageName)
                        put("activity", a.activity)
                        put("version", a.version)
                    })
                }
            })
            put("apps", JSONArray().apply {
                apps.forEach { a ->
                    put(JSONObject().apply {
                        put("label", a.label)
                        put("package", a.packageName)
                        put("activity", a.activity)
                        put("version", a.version)
                    })
                }
            })
        }

        val dataName = "apps-context.json"
        DownloadsHelper.saveBytes(ctx, "HwtEditor", dataName, "application/json", payload.toString(2).toByteArray(Charsets.UTF_8))

        val focusList = (if (newApps.isNotEmpty()) newApps else apps.take(40))
            .joinToString("\n") { "- ${it.label} | ${it.packageName} | ${it.activity}" }

        val prompt = listOf(
            "Actúa como diseñador de temas para EMUI/HarmonyOS (.hwt) y generador de packs de íconos.",
            "Adapta el estilo visual del tema \"$themeTitle\" (archivo: $fileName) a las aplicaciones detectadas en el dispositivo.",
            "",
            "Colores actuales del tema:",
            "- Sistema: ${sysColor ?: "no definido"}",
            "- Reloj: ${clockColor ?: "no definido"}",
            "- Fecha: ${dateColor ?: "no definido"}",
            "",
            "Resumen de apps:",
            "- Total detectadas: ${apps.size}",
            "- Apps nuevas desde la última revisión: ${newApps.size}",
            "- Archivo de datos generado: Download/HwtEditor/$dataName",
            "",
            "Apps prioritarias para alinear al tema \"$themeTitle\":",
            focusList,
            "",
            "Entrega:",
            "1. Un mapping.json válido (\"packageName\": \"icons/packageName.png\") para las apps prioritarias.",
            "2. Un appfilter.xml compatible con los componentes listados.",
            "3. Si generas SVG/HTML para rasterizar a PNG (256x256 o 512x512), mantén coherencia con el nombre \"$themeTitle\" y sus colores."
        ).joinToString("\n")

        val slug = themeTitle.replace(Regex("[^A-Za-z0-9_-]"), "_").ifBlank { "tema" }.take(20)
        val promptName = "ai_theme_prompt_${slug}.txt"
        DownloadsHelper.saveBytes(ctx, "HwtEditor", promptName, "text/plain", prompt.toByteArray(Charsets.UTF_8))

        return AppContextReport(
            totalApps = apps.size,
            newApps = newApps,
            dataFilePath = "Download/HwtEditor/$dataName",
            promptText = prompt,
            promptFilePath = "Download/HwtEditor/$promptName"
        )
    }
}

private fun hsvColor(h: Float, s: Float, v: Float): Color =
    Color(AndroidColor.HSVToColor(floatArrayOf(h.coerceIn(0f, 360f), s.coerceIn(0f, 1f), v.coerceIn(0f, 1f))))

private fun argbHex(argb: Int): String = String.format(Locale.US, "#%08X", argb)

@Composable
fun HsvColorPickerDialog(
    title: String, description: String, confirmLabel: String,
    initialHex: String? = null, onDismiss: () -> Unit, onConfirm: (String) -> Unit
) {
    val startArgb = initialHex?.let { HwtManager.parseHexColor(it) } ?: 0xFFE91E63.toInt()
    val startHsv = remember { FloatArray(3).also { AndroidColor.colorToHSV(startArgb, it) } }
    var hue by remember { mutableFloatStateOf(startHsv[0]) }
    var sat by remember { mutableFloatStateOf(startHsv[1]) }
    var value by remember { mutableFloatStateOf(startHsv[2]) }
    var hexText by remember { mutableStateOf(argbHex(0xFF000000.toInt() or (startArgb and 0xFFFFFF))) }

    val current = hsvColor(hue, sat, value)
    val currentArgb = current.toArgb()
    val r = (currentArgb ushr 16) and 0xFF
    val g = (currentArgb ushr 8) and 0xFF
    val b = currentArgb and 0xFF

    fun setFromArgb(argb: Int) {
        val hsv = FloatArray(3); AndroidColor.colorToHSV(argb, hsv)
        hue = hsv[0]; sat = hsv[1]; value = hsv[2]
        hexText = argbHex(0xFF000000.toInt() or (argb and 0xFFFFFF))
    }

    val basics = listOf(
        0xFFFFFFFF.toInt(), 0xFF000000.toInt(), 0xFFF44336.toInt(), 0xFFE91E63.toInt(),
        0xFF9C27B0.toInt(), 0xFF673AB7.toInt(), 0xFF3F51B5.toInt(), 0xFF2196F3.toInt(),
        0xFF03A9F4.toInt(), 0xFF00BCD4.toInt(), 0xFF009688.toInt(), 0xFF4CAF50.toInt(),
        0xFF8BC34A.toInt(), 0xFFCDDC39.toInt(), 0xFFFFEB3B.toInt(), 0xFFFFC107.toInt(),
        0xFFFF9800.toInt(), 0xFFFF5722.toInt(), 0xFF795548.toInt(), 0xFF607D8B.toInt()
    )

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(modifier = Modifier.fillMaxWidth().padding(12.dp), shape = RoundedCornerShape(16.dp), tonalElevation = 6.dp) {
            Column(modifier = Modifier.padding(14.dp).verticalScroll(rememberScrollState())) {
                Text(title, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(4.dp))
                Text(description, fontSize = 11.sp)
                Spacer(Modifier.height(10.dp))

                var svSize by remember { mutableStateOf(IntSize.Zero) }
                val pure = hsvColor(hue, 1f, 1f)
                Box(
                    modifier = Modifier.fillMaxWidth().height(160.dp).clip(RoundedCornerShape(10.dp)).border(1.dp, Color.Gray, RoundedCornerShape(10.dp))
                        .onSizeChanged { svSize = it }
                        .pointerInput(Unit) {
                            detectTapGestures { o ->
                                if (svSize.width > 0 && svSize.height > 0) {
                                    sat = (o.x / svSize.width).coerceIn(0f, 1f)
                                    value = 1f - (o.y / svSize.height).coerceIn(0f, 1f)
                                    val argb = AndroidColor.HSVToColor(floatArrayOf(hue, sat, value))
                                    hexText = argbHex(0xFF000000.toInt() or (argb and 0xFFFFFF))
                                }
                            }
                        }
                        .pointerInput(Unit) {
                            detectDragGestures { ch, _ ->
                                ch.consume()
                                if (svSize.width > 0 && svSize.height > 0) {
                                    sat = (ch.position.x / svSize.width).coerceIn(0f, 1f)
                                    value = 1f - (ch.position.y / svSize.height).coerceIn(0f, 1f)
                                    val argb = AndroidColor.HSVToColor(floatArrayOf(hue, sat, value))
                                    hexText = argbHex(0xFF000000.toInt() or (argb and 0xFFFFFF))
                                }
                            }
                        }
                ) {
                    Canvas(Modifier.fillMaxSize()) {
                        drawRect(Brush.horizontalGradient(listOf(Color.White, pure)), size = size)
                        drawRect(Brush.verticalGradient(listOf(Color.Transparent, Color.Black)), size = size)
                        val cx = sat * size.width; val cy = (1f - value) * size.height
                        drawCircle(Color.White, 9f, Offset(cx, cy), style = androidx.compose.ui.graphics.drawscope.Stroke(4f))
                        drawCircle(Color.Black, 10f, Offset(cx, cy), style = androidx.compose.ui.graphics.drawscope.Stroke(2f))
                    }
                }
                Spacer(Modifier.height(10.dp))

                var hueW by remember { mutableFloatStateOf(1f) }
                Box(
                    modifier = Modifier.fillMaxWidth().height(26.dp).clip(RoundedCornerShape(13.dp)).border(1.dp, Color.Gray, RoundedCornerShape(13.dp))
                        .onSizeChanged { hueW = it.width.toFloat().coerceAtLeast(1f) }
                        .pointerInput(Unit) {
                            detectTapGestures { o ->
                                hue = (o.x / hueW).coerceIn(0f, 1f) * 360f
                                val argb = AndroidColor.HSVToColor(floatArrayOf(hue, sat, value))
                                hexText = argbHex(0xFF000000.toInt() or (argb and 0xFFFFFF))
                            }
                        }
                        .pointerInput(Unit) {
                            detectDragGestures { ch, _ ->
                                ch.consume()
                                hue = (ch.position.x / hueW).coerceIn(0f, 1f) * 360f
                                val argb = AndroidColor.HSVToColor(floatArrayOf(hue, sat, value))
                                hexText = argbHex(0xFF000000.toInt() or (argb and 0xFFFFFF))
                            }
                        }
                ) {
                    Canvas(Modifier.fillMaxSize()) {
                        drawRect(Brush.horizontalGradient(listOf(Color.Red, Color.Yellow, Color.Green, Color.Cyan, Color.Blue, Color.Magenta, Color.Red)), size = size)
                        val hx = (hue / 360f) * size.width
                        drawCircle(Color.White, 10f, Offset(hx, size.height / 2f), style = androidx.compose.ui.graphics.drawscope.Stroke(4f))
                        drawCircle(Color.Black, 11f, Offset(hx, size.height / 2f), style = androidx.compose.ui.graphics.drawscope.Stroke(2f))
                    }
                }
                Spacer(Modifier.height(10.dp))

                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Box(Modifier.size(50.dp).clip(RoundedCornerShape(10.dp)).background(current).border(1.dp, Color.Gray, RoundedCornerShape(10.dp)))
                    Spacer(Modifier.width(10.dp))
                    Column {
                        Text(hexText.uppercase(), fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, fontSize = 13.sp)
                        Text("H:${hue.toInt()} S:${(sat * 100).toInt()}% V:${(value * 100).toInt()}%", fontSize = 11.sp)
                        Text("RGB: $r, $g, $b", fontSize = 11.sp)
                    }
                }
                Spacer(Modifier.height(8.dp))

                basics.chunked(10).forEach { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.fillMaxWidth()) {
                        row.forEach { argb ->
                            Box(
                                Modifier.weight(1f).height(24.dp).clip(RoundedCornerShape(4.dp)).background(Color(argb))
                                    .border(1.dp, Color.Gray, RoundedCornerShape(4.dp)).clickable { setFromArgb(argb) }
                            )
                        }
                    }
                    Spacer(Modifier.height(4.dp))
                }

                Spacer(Modifier.height(6.dp))
                OutlinedTextField(
                    value = hexText, onValueChange = { hexText = it; HwtManager.parseHexColor(it)?.let { a -> setFromArgb(a) } },
                    label = { Text("Código hex (#FFRRGGBB)") }, singleLine = true,
                    textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 13.sp),
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
                    TextButton(onClick = onDismiss) { Text("Cancelar") }
                    Spacer(Modifier.width(8.dp))
                    Button(onClick = { onConfirm(argbHex(0xFF000000.toInt() or (currentArgb and 0xFFFFFF))) }) { Text(confirmLabel) }
                }
            }
        }
    }
}

@Composable
fun IconPackPreviewDialog(pack: IconPack, entries: List<IconEntry>, onDismiss: () -> Unit) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxWidth().fillMaxHeight(0.85f).padding(12.dp), shape = RoundedCornerShape(16.dp)) {
            Column(Modifier.padding(12.dp)) {
                Text("${pack.name} • ${entries.size} iconos", fontWeight = FontWeight.Bold, fontSize = 16.sp)
                Text("Autor: ${pack.author} • v${pack.version} • EMUI ${pack.emui}", fontSize = 11.sp)
                Spacer(Modifier.height(8.dp))
                LazyVerticalGrid(columns = GridCells.Fixed(4), modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    gridItems(entries) { entry ->
                        val bmp by produceState<Bitmap?>(null, entry.iconFile.absolutePath) {
                            value = withContext(Dispatchers.IO) {
                                BitmapFactory.decodeFile(entry.iconFile.absolutePath, BitmapFactory.Options().apply { inSampleSize = 2 })
                            }
                        }
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Box(Modifier.size(56.dp).background(Color(0xFFF0F0F0), RoundedCornerShape(8.dp)), contentAlignment = Alignment.Center) {
                                if (bmp != null) Image(bmp!!.asImageBitmap(), entry.label, Modifier.fillMaxSize().clip(RoundedCornerShape(8.dp)), contentScale = ContentScale.Crop)
                            }
                            Text(entry.label, fontSize = 9.sp, maxLines = 1, textAlign = TextAlign.Center)
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
                Button(onClick = onDismiss, modifier = Modifier.fillMaxWidth()) { Text("Cerrar") }
            }
        }
    }
}

@Composable
fun EditorScreen(activity: ComponentActivity) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var status by remember { mutableStateOf("Abre un .hwt o elige la carpeta Huawei/Themes") }
    var busy by remember { mutableStateOf(false) }

    var extractedDir by remember { mutableStateOf<File?>(null) }
    var descFile by remember { mutableStateOf<File?>(null) }
    var images by remember { mutableStateOf<List<File>>(emptyList()) }
    var pendingTarget by remember { mutableStateOf<File?>(null) }
    var refreshKey by remember { mutableIntStateOf(0) }
    var activeThemeFile by remember { mutableStateOf<File?>(null) }
    var activeFolderDocUri by remember { mutableStateOf<Uri?>(null) }
    var activeFolderName by remember { mutableStateOf<String?>(null) }
    var activeSourceDocUri by remember { mutableStateOf<Uri?>(null) }
    var originalFileName by remember { mutableStateOf("mytheme.hwt") }
    var currentTitle by remember { mutableStateOf("mytheme") }
    var sysColor by remember { mutableStateOf<String?>(null) }
    var clockColor by remember { mutableStateOf<String?>(null) }
    var dateColor by remember { mutableStateOf<String?>(null) }

    var savedThemes by remember { mutableStateOf<List<SavedThemeInfo>>(emptyList()) }
    var showSavedDialog by remember { mutableStateOf(false) }
    var treeUri by remember { mutableStateOf<Uri?>(null) }
    var folderThemes by remember { mutableStateOf<List<FolderThemeItem>>(emptyList()) }
    var showFolderDialog by remember { mutableStateOf(false) }
    var showXmlDialog by remember { mutableStateOf(false) }
    var xmlContent by remember { mutableStateOf("") }
    var showSysColor by remember { mutableStateOf(false) }
    var showClockColor by remember { mutableStateOf(false) }
    var showDateColor by remember { mutableStateOf(false) }
    var showAodDialog by remember { mutableStateOf(false) }

    var packs by remember { mutableStateOf<List<IconPack>>(emptyList()) }
    var selectedPack by remember { mutableStateOf<IconPack?>(null) }
    var previewPack by remember { mutableStateOf<IconPack?>(null) }
    var previewEntries by remember { mutableStateOf<List<IconEntry>>(emptyList()) }
    var lastExportedHwtUri by remember { mutableStateOf<Uri?>(null) }
    var lastExportedHwtPath by remember { mutableStateOf<String?>(null) }

    var showAiPromptDialog by remember { mutableStateOf(false) }
    var aiPromptText by remember { mutableStateOf("") }
    var aiPromptFilePath by remember { mutableStateOf("") }

    fun copyToClipboard(text: String) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        cm?.setPrimaryClip(ClipData.newPlainText("HwtEditor AI Prompt", text))
    }

    fun reloadSaved() { savedThemes = ThemeRepository.listThemes(context) }
    fun reloadFolder() {
        val u = treeUri
        folderThemes = if (u != null) ThemesFolderManager.listHwt(context, u) else emptyList()
    }
    fun reloadPacks() {
        packs = IconPackRepository.listPacks(context)
        if (selectedPack == null && packs.isNotEmpty()) selectedPack = packs.first()
    }

    fun autoSyncAppFilter(targetPack: IconPack?, notifyStatus: Boolean = false) {
        scope.launch {
            try {
                val (added, uri) = withContext(Dispatchers.IO) {
                    syncPackXmlAndExportSafe(context, targetPack)
                }
                if (notifyStatus) {
                    status = if (added > 0) {
                        "XML actualizado (+$added apps nuevas) -> ${uri ?: "Download/HwtEditor/appfilter.xml"}"
                    } else {
                        "XML al día (sin apps nuevas)"
                    }
                }
            } catch (_: Exception) {
                if (notifyStatus) status = "No se pudo actualizar appfilter.xml"
            }
        }
    }

    fun buildAiPrompt(openDialog: Boolean) {
        scope.launch {
            busy = true; status = "Detectando apps y preparando prompt IA..."
            try {
                val report = withContext(Dispatchers.IO) {
                    ThemeAiPromptBuilder.detectAndBuild(
                        ctx = context,
                        themeTitle = currentTitle,
                        fileName = originalFileName,
                        sysColor = sysColor,
                        clockColor = clockColor,
                        dateColor = dateColor
                    )
                }
                aiPromptText = report.promptText
                aiPromptFilePath = report.promptFilePath
                copyToClipboard(report.promptText)
                if (openDialog) showAiPromptDialog = true
                status = "Apps: ${report.totalApps} (nuevas: ${report.newApps.size}) • Prompt copiado"
            } catch (e: Exception) { status = "Error prompt IA: ${e.message}" } finally { busy = false }
        }
    }

    LaunchedEffect(Unit) {
        reloadSaved()
        treeUri = ThemesFolderManager.getTreeUri(context)
        reloadFolder()
        reloadPacks()
        autoSyncAppFilter(selectedPack, notifyStatus = false)
        buildAiPrompt(openDialog = false)
    }

    fun loadTheme(
        dest: File, internalFile: File?, folderDocUri: Uri?, folderName: String?,
        sourceDocUri: Uri?, originalName: String, fallbackTitle: String,
        sys: String?, clk: String?, dt: String?
    ) {
        extractedDir = dest
        descFile = HwtManager.findDescriptionXml(dest)
        images = HwtManager.listImages(dest)
        activeThemeFile = internalFile
        activeFolderDocUri = folderDocUri
        activeFolderName = folderName
        activeSourceDocUri = sourceDocUri
        originalFileName = originalName
        currentTitle = HwtManager.readTitle(dest) ?: fallbackTitle
        sysColor = sys; clockColor = clk; dateColor = dt
        refreshKey++
        status = "${images.size} imágenes • Tema: $currentTitle"
    }

    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        ThemesFolderManager.saveTreeUri(context, uri)
        treeUri = uri; reloadFolder()
        status = "Huawei/Themes vinculada (${folderThemes.size} temas)"
        showFolderDialog = true
    }

    fun openFolderTheme(item: FolderThemeItem) {
        scope.launch {
            busy = true; status = "Abriendo ${item.name}..."
            try {
                val work = File(context.cacheDir, "work").apply { mkdirs() }
                val tmp = File(work, "from_folder.hwt"); val dest = File(work, "extracted")
                val ok = withContext(Dispatchers.IO) { ThemesFolderManager.copyToCache(context, item.uri, tmp) }
                if (!ok) { status = "No se pudo leer ${item.name}"; return@launch }
                withContext(Dispatchers.IO) { HwtManager.extract(tmp, dest) }
                val title = withContext(Dispatchers.IO) { HwtManager.readTitle(dest) } ?: item.name.removeSuffix(".hwt")
                val meta = ThemeRepository.findMetaByTitle(context, title)
                loadTheme(dest, null, item.uri, item.name, null, item.name, title, meta?.first, meta?.second, meta?.third)
                showFolderDialog = false
            } catch (e: Exception) { status = "Error: ${e.message}" } finally { busy = false }
        }
    }

    fun openSaved(info: SavedThemeInfo) {
        scope.launch {
            busy = true; status = "Abriendo ${info.title}..."
            try {
                val dest = File(File(context.cacheDir, "work").apply { mkdirs() }, "extracted")
                withContext(Dispatchers.IO) { HwtManager.extract(info.file, dest) }
                loadTheme(dest, info.file, null, null, null, info.file.name, info.title, info.sysColor, info.clockColor, info.dateColor)
                showSavedDialog = false
            } catch (e: Exception) { status = "Error: ${e.message}" } finally { busy = false }
        }
    }

    val pickHwt = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        if (res.resultCode != Activity.RESULT_OK) return@rememberLauncherForActivityResult
        val uri = res.data?.data ?: return@rememberLauncherForActivityResult
        try { context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) } catch (_: Exception) {}
        scope.launch {
            busy = true; status = "Extrayendo tema..."
            try {
                val work = File(context.cacheDir, "work").apply { mkdirs() }
                val tmp = File(work, "theme.hwt"); val dest = File(work, "extracted")
                withContext(Dispatchers.IO) {
                    context.contentResolver.openInputStream(uri)?.use { i -> tmp.outputStream().use { i.copyTo(it) } }
                    HwtManager.extract(tmp, dest)
                }
                val title = withContext(Dispatchers.IO) { HwtManager.readTitle(dest) } ?: "mytheme"
                val meta = ThemeRepository.findMetaByTitle(context, title)
                val name = ThemesFolderManager.queryDisplayName(context, uri) ?: "$title.hwt"
                loadTheme(dest, null, null, null, uri, name, title, meta?.first, meta?.second, meta?.third)
            } catch (e: Exception) { status = "Error: ${e.message}" } finally { busy = false }
        }
    }

    fun launchOpenHwt() {
        pickHwt.launch(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE); type = "*/*"
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        })
    }

    val pickImage = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        val target = pendingTarget ?: return@rememberLauncherForActivityResult
        scope.launch {
            busy = true; status = "Reemplazando ${target.name}..."
            try {
                withContext(Dispatchers.IO) { HwtManager.replaceImage(target, uri, context) }
                refreshKey++; status = "Reemplazada: ${target.name}"
            } catch (e: Exception) { status = "Error: ${e.message}" } finally { busy = false }
        }
    }

    val saveHwt = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        val dir = extractedDir ?: return@rememberLauncherForActivityResult
        scope.launch {
            busy = true; status = "Exportando .hwt..."
            try {
                val out = File(context.cacheDir, "work/theme_out.hwt")
                val t = HwtManager.readTitle(dir) ?: currentTitle
                withContext(Dispatchers.IO) {
                    HwtManager.repack(dir, out)
                    context.contentResolver.openOutputStream(uri)?.use { o -> out.inputStream().use { it.copyTo(o) } }
                    activeThemeFile = ThemeRepository.saveTheme(context, out, t, sysColor, clockColor, dateColor, originalFileName)
                }
                currentTitle = t; reloadSaved(); status = "Exportado ($t)"
            } catch (e: Exception) { status = "Error: ${e.message}" } finally { busy = false }
        }
    }

    fun saveToApp() {
        val dir = extractedDir ?: return
        scope.launch {
            busy = true; status = "Guardando en app..."
            try {
                val out = File(context.cacheDir, "work/theme_app.hwt")
                val t = HwtManager.readTitle(dir) ?: currentTitle
                withContext(Dispatchers.IO) {
                    HwtManager.repack(dir, out)
                    activeThemeFile = ThemeRepository.saveTheme(context, out, t, sysColor, clockColor, dateColor, originalFileName)
                }
                currentTitle = t; reloadSaved(); status = "Guardado en app"
            } catch (e: Exception) { status = "Error: ${e.message}" } finally { busy = false }
        }
    }

    fun overwriteTheme() {
        val dir = extractedDir ?: return
        scope.launch {
            busy = true; status = "Sobrescribiendo tema..."
            try {
                val out = File(context.cacheDir, "work/theme_ov.hwt")
                val t = HwtManager.readTitle(dir) ?: currentTitle
                withContext(Dispatchers.IO) { HwtManager.repack(dir, out) }
                var target: String? = null; var backup: String? = null
                val directUri = activeFolderDocUri ?: activeSourceDocUri
                val directName = activeFolderName ?: originalFileName
                if (directUri != null) {
                    val ok = withContext(Dispatchers.IO) {
                        backup = ThemesFolderManager.backupOriginal(context, directUri, directName)?.name
                        ThemesFolderManager.overwriteDocument(context, directUri, out)
                    }
                    if (ok) target = directName
                }
                if (target == null && treeUri != null) {
                    val m = withContext(Dispatchers.IO) { ThemesFolderManager.listHwt(context, treeUri!!).firstOrNull { it.name.equals(originalFileName, true) } }
                    if (m != null) {
                        val ok = withContext(Dispatchers.IO) {
                            backup = ThemesFolderManager.backupOriginal(context, m.uri, m.name)?.name
                            ThemesFolderManager.overwriteDocument(context, m.uri, out)
                        }
                        if (ok) { target = m.name; activeFolderDocUri = m.uri; activeFolderName = m.name }
                    }
                }
                if (target == null && activeThemeFile != null && activeThemeFile!!.exists()) {
                    withContext(Dispatchers.IO) {
                        out.copyTo(activeThemeFile!!, overwrite = true)
                        ThemeRepository.updateMeta(context, activeThemeFile!!, sysColor, clockColor, dateColor)
                    }
                    target = activeThemeFile!!.name
                }
                if (target == null) {
                    withContext(Dispatchers.IO) { activeThemeFile = ThemeRepository.saveTheme(context, out, t, sysColor, clockColor, dateColor, originalFileName) }
                    target = activeThemeFile?.name
                }
                currentTitle = t; reloadSaved(); reloadFolder()
                status = "Sobrescrito: $target" + (backup?.let { " • Backup: $it" } ?: "")
            } catch (e: Exception) { status = "Error: ${e.message}" } finally { busy = false }
        }
    }

    val pickPackZip = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        scope.launch {
            busy = true; status = "Importando pack de iconos..."
            try {
                val res = withContext(Dispatchers.IO) { IconPackRepository.importZip(context, uri) }
                if (res.isSuccess) {
                    val p = res.getOrThrow()
                    selectedPack = p; reloadPacks()
                    autoSyncAppFilter(p, notifyStatus = false)
                    status = "Pack importado: ${p.name} (${p.iconCount} iconos)"
                } else {
                    val fallback = withContext(Dispatchers.IO) { FlexiblePackImporter.importZipWithoutManifest(context, uri) }
                    if (fallback.isSuccess) {
                        val p = fallback.getOrThrow()
                        selectedPack = p; reloadPacks()
                        autoSyncAppFilter(p, notifyStatus = false)
                        status = "Pack externo importado sin manifest: ${p.name} (${p.iconCount} iconos)"
                    } else {
                        status = "Error pack: ${fallback.exceptionOrNull()?.message ?: res.exceptionOrNull()?.message}"
                    }
                }
            } catch (e: Exception) { status = "Error: ${e.message}" } finally { busy = false }
        }
    }

    fun exportApps() {
        scope.launch {
            busy = true; status = "Exportando apps instaladas..."
            try {
                val (count, uri) = withContext(Dispatchers.IO) { InstalledAppsExporter.exportJson(context) }
                val (added, xmlUri) = withContext(Dispatchers.IO) { syncPackXmlAndExportSafe(context, selectedPack) }
                buildAiPrompt(openDialog = false)
                status = "Exportadas $count apps (+$added XML) -> ${xmlUri ?: uri ?: "Download/HwtEditor/"}"
            } catch (e: Exception) { status = "Error: ${e.message}" } finally { busy = false }
        }
    }

    fun applyPackToOpenedTheme(pack: IconPack) {
        val dir = extractedDir ?: return
        scope.launch {
            busy = true; status = "Borrando iconos anteriores y aplicando ${pack.name}..."
            try {
                val (cleared, injectRes) = withContext(Dispatchers.IO) {
                    val c = ThemeIconCleaner.wipeIconsModuleCompletely(dir)
                    val r = IconInjector.injectIcons(dir, pack.packDir)
                    c to r
                }
                images = HwtManager.listImages(dir)
                refreshKey++
                val errMsg = if (injectRes.errors.isNotEmpty()) " • ${injectRes.errors.first()}" else ""
                status = "Borrado total: $cleared • Iconos: ${injectRes.iconsInjected} (reescalados ${injectRes.iconsResized})$errMsg"
            } catch (e: Exception) { status = "Error al aplicar iconos: ${e.message}" } finally { busy = false }
        }
    }

    val pickHwtForPack = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        val pack = selectedPack ?: return@rememberLauncherForActivityResult
        scope.launch {
            busy = true; status = "Borrando iconos anteriores y aplicando ${pack.name}..."
            try {
                val work = File(context.cacheDir, "pack_work_${System.currentTimeMillis()}").apply { mkdirs() }
                val tmpHwt = File(work, "input.hwt"); val extracted = File(work, "extracted")
                val origName = ThemesFolderManager.queryDisplayName(context, uri) ?: "tema.hwt"
                val (cleared, injectRes) = withContext(Dispatchers.IO) {
                    context.contentResolver.openInputStream(uri)?.use { i -> tmpHwt.outputStream().use { i.copyTo(it) } }
                    HwtManager.extract(tmpHwt, extracted)
                    val c = ThemeIconCleaner.wipeIconsModuleCompletely(extracted)
                    val r = IconInjector.injectIcons(extracted, pack.packDir)
                    c to r
                }
                val outHwt = File(work, "out.hwt")
                withContext(Dispatchers.IO) { HwtManager.repack(extracted, outHwt) }
                val suffix = pack.name.replace(Regex("[^A-Za-z0-9_-]"), "_").take(12)
                val finalName = origName.removeSuffix(".hwt").removeSuffix(".HWT") + "_${suffix}.hwt"
                val savedUri = withContext(Dispatchers.IO) {
                    DownloadsHelper.saveBytes(context, "HwtEditor", finalName, "application/octet-stream", outHwt.readBytes())
                }
                lastExportedHwtUri = savedUri
                lastExportedHwtPath = "Download/HwtEditor/$finalName"
                work.deleteRecursively()
                val errMsg = if (injectRes.errors.isNotEmpty()) " • ${injectRes.errors.first()}" else ""
                status = "Borrado total: $cleared • Iconos: ${injectRes.iconsInjected} -> $finalName$errMsg"
            } catch (e: Exception) { status = "Error al aplicar iconos: ${e.message}" } finally { busy = false }
        }
    }

    val pickAodImage = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        val dir = extractedDir ?: return@rememberLauncherForActivityResult
        scope.launch {
            busy = true; status = "Aplicando AOD circular..."
            try {
                val r = withContext(Dispatchers.IO) { HwtManager.replaceAodCircular(dir, File(context.cacheDir, "tmp_aod"), uri, context) }
                refreshKey++
                status = if (r.changedFiles.isNotEmpty()) "AOD aplicado (${r.changedFiles.joinToString()})" else "No se encontró imagen AOD"
            } catch (e: Exception) { status = "Error AOD: ${e.message}" } finally { busy = false }
        }
    }

    if (showAiPromptDialog) {
        AlertDialog(
            onDismissRequest = { showAiPromptDialog = false },
            title = { Text("Prompt IA para $currentTitle") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text("Guardado en: $aiPromptFilePath", fontSize = 11.sp)
                    Spacer(Modifier.height(6.dp))
                    OutlinedTextField(
                        value = aiPromptText,
                        onValueChange = { aiPromptText = it },
                        modifier = Modifier.fillMaxWidth().heightIn(200.dp, 360.dp),
                        textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 11.sp)
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    copyToClipboard(aiPromptText)
                    showAiPromptDialog = false
                    status = "Prompt IA copiado al portapapeles"
                }) { Text("Copiar") }
            },
            dismissButton = { TextButton(onClick = { showAiPromptDialog = false }) { Text("Cerrar") } }
        )
    }

    if (showSavedDialog) {
        AlertDialog(
            onDismissRequest = { showSavedDialog = false },
            title = { Text("Guardados (${savedThemes.size})") },
            text = {
                if (savedThemes.isEmpty()) Text("Sin temas en la app.")
                else Column(Modifier.verticalScroll(rememberScrollState())) {
                    savedThemes.forEach { info ->
                        Surface(shape = RoundedCornerShape(8.dp), tonalElevation = 2.dp, modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
                            Column(Modifier.padding(8.dp)) {
                                Text(info.title, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                                Text(info.file.name, fontSize = 10.sp)
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Button(onClick = { openSaved(info) }, contentPadding = PaddingValues(8.dp, 4.dp)) { Text("Abrir", fontSize = 11.sp) }
                                    OutlinedButton(onClick = { ThemeRepository.deleteTheme(context, info.file); if (activeThemeFile == info.file) activeThemeFile = null; reloadSaved() }, contentPadding = PaddingValues(8.dp, 4.dp)) { Text("Borrar", fontSize = 11.sp) }
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showSavedDialog = false }) { Text("Cerrar") } }
        )
    }

    if (showFolderDialog) {
        AlertDialog(
            onDismissRequest = { showFolderDialog = false },
            title = { Text("Huawei/Themes (${folderThemes.size})") },
            text = {
                Column {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        OutlinedButton(onClick = { reloadFolder() }, contentPadding = PaddingValues(8.dp, 2.dp)) { Text("Recargar", fontSize = 11.sp) }
                        OutlinedButton(onClick = { pickFolder.launch(null) }, contentPadding = PaddingValues(8.dp, 2.dp)) { Text("Cambiar carpeta", fontSize = 11.sp) }
                    }
                    Spacer(Modifier.height(6.dp))
                    if (folderThemes.isEmpty()) Text("No hay .hwt en esta carpeta.")
                    else Column(Modifier.verticalScroll(rememberScrollState())) {
                        folderThemes.forEach { item ->
                            Surface(Modifier.fillMaxWidth().padding(vertical = 2.dp).clickable { openFolderTheme(item) }, shape = RoundedCornerShape(8.dp), tonalElevation = 2.dp) {
                                Row(Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Text(item.name, Modifier.weight(1f), fontSize = 12.sp)
                                    Text("Abrir", fontSize = 11.sp, color = MaterialTheme.colorScheme.primary)
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showFolderDialog = false }) { Text("Cerrar") } }
        )
    }

    if (showXmlDialog) {
        AlertDialog(
            onDismissRequest = { showXmlDialog = false },
            title = { Text("Editar description.xml") },
            text = {
                OutlinedTextField(value = xmlContent, onValueChange = { xmlContent = it }, modifier = Modifier.fillMaxWidth().heightIn(180.dp, 340.dp).verticalScroll(rememberScrollState()), textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 12.sp))
            },
            confirmButton = {
                TextButton(onClick = {
                    val f = descFile ?: return@TextButton
                    showXmlDialog = false
                    scope.launch {
                        busy = true
                        try {
                            withContext(Dispatchers.IO) { f.writeText(xmlContent, Charsets.UTF_8) }
                            currentTitle = HwtManager.readTitle(extractedDir!!) ?: currentTitle
                            status = "XML actualizado ($currentTitle)"
                        } catch (e: Exception) { status = "Error XML: ${e.message}" } finally { busy = false }
                    }
                }) { Text("Guardar") }
            },
            dismissButton = { TextButton(onClick = { showXmlDialog = false }) { Text("Cancelar") } }
        )
    }

    if (showSysColor) HsvColorPickerDialog("Color sistema", "Acento de SystemUI/Ajustes", "Aplicar", sysColor, { showSysColor = false }) { hex ->
        val dir = extractedDir ?: return@HsvColorPickerDialog
        showSysColor = false
        scope.launch {
            busy = true; status = "Cambiando color sistema..."
            try {
                val prev = sysColor
                val c = withContext(Dispatchers.IO) { HwtManager.replaceAccentColor(dir, File(context.cacheDir, "tmp_c"), hex, prev) }
                sysColor = hex; status = if (c > 0) "Sistema actualizado ($c cambios)" else "Sin colores azules previos"
            } catch (e: Exception) { status = "Error: ${e.message}" } finally { busy = false }
        }
    }

    if (showClockColor) HsvColorPickerDialog("Color reloj", "Dígitos del reloj de bloqueo", "Aplicar", clockColor, { showClockColor = false }) { hex ->
        val dir = extractedDir ?: return@HsvColorPickerDialog
        showClockColor = false
        scope.launch {
            busy = true; status = "Cambiando color reloj..."
            try {
                val prev = clockColor
                val r = withContext(Dispatchers.IO) { HwtManager.replaceClockColor(dir, File(context.cacheDir, "tmp_clk"), hex, prev) }
                clockColor = hex; refreshKey++
                status = "Reloj: ${r.imageChanges} img, ${r.textChanges} XML"
            } catch (e: Exception) { status = "Error: ${e.message}" } finally { busy = false }
        }
    }

    if (showDateColor) HsvColorPickerDialog("Color fecha", "Texto fecha del bloqueo", "Aplicar", dateColor, { showDateColor = false }) { hex ->
        val dir = extractedDir ?: return@HsvColorPickerDialog
        showDateColor = false
        scope.launch {
            busy = true; status = "Cambiando color fecha..."
            try {
                val prev = dateColor
                val r = withContext(Dispatchers.IO) { HwtManager.replaceDateColor(dir, File(context.cacheDir, "tmp_dt"), hex, prev) }
                dateColor = hex; refreshKey++
                status = "Fecha: ${r.imageChanges} img, ${r.textChanges} XML"
            } catch (e: Exception) { status = "Error: ${e.message}" } finally { busy = false }
        }
    }

    if (showAodDialog) {
        AlertDialog(
            onDismissRequest = { showAodDialog = false },
            title = { Text("AOD circular") },
            text = { Text("Usa el fondo del tema o elige una imagen para recortarla en círculo con fondo transparente en el AOD.") },
            confirmButton = {
                TextButton(onClick = {
                    showAodDialog = false
                    val dir = extractedDir ?: return@TextButton
                    scope.launch {
                        busy = true; status = "Aplicando AOD desde fondo..."
                        try {
                            val r = withContext(Dispatchers.IO) { HwtManager.replaceAodCircular(dir, File(context.cacheDir, "tmp_aod2"), null, context) }
                            refreshKey++
                            status = if (r.changedFiles.isNotEmpty()) "AOD aplicado con ${r.usedSource}" else "No se encontró AOD/fondo"
                        } catch (e: Exception) { status = "Error AOD: ${e.message}" } finally { busy = false }
                    }
                }) { Text("Usar fondo") }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = { showAodDialog = false }) { Text("Cancelar") }
                    TextButton(onClick = { showAodDialog = false; pickAodImage.launch("image/*") }) { Text("Elegir imagen") }
                }
            }
        )
    }

    if (previewPack != null) {
        IconPackPreviewDialog(previewPack!!, previewEntries) { previewPack = null }
    }

    Column(Modifier.fillMaxSize().padding(10.dp)) {
        Text(status, fontSize = 12.sp, modifier = Modifier.padding(bottom = 4.dp))
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 4.dp))

        LazyVerticalGrid(
            columns = GridCells.Fixed(3),
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Column(Modifier.fillMaxWidth()) {
                    if (extractedDir != null) {
                        Text("Tema: $currentTitle • $originalFileName", fontSize = 12.sp, fontWeight = FontWeight.Medium)
                        Spacer(Modifier.height(4.dp))
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                        Button(onClick = { if (treeUri == null) pickFolder.launch(null) else { reloadFolder(); showFolderDialog = true } }, enabled = !busy, modifier = Modifier.weight(1f), contentPadding = PaddingValues(4.dp)) { Text("Huawei/Themes", fontSize = 11.sp) }
                        OutlinedButton(onClick = { reloadSaved(); showSavedDialog = true }, enabled = !busy, modifier = Modifier.weight(1f), contentPadding = PaddingValues(4.dp)) { Text("Guardados (${savedThemes.size})", fontSize = 11.sp) }
                    }
                    Spacer(Modifier.height(6.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                        Button(onClick = { launchOpenHwt() }, enabled = !busy, modifier = Modifier.weight(1f), contentPadding = PaddingValues(4.dp)) { Text("Abrir .hwt", fontSize = 11.sp) }
                        OutlinedButton(onClick = {
                            val f = descFile
                            if (f != null && f.exists()) scope.launch { xmlContent = withContext(Dispatchers.IO) { f.readText() }; showXmlDialog = true } else status = "Sin description.xml"
                        }, enabled = !busy && descFile != null, modifier = Modifier.weight(1f), contentPadding = PaddingValues(4.dp)) { Text("Editar XML", fontSize = 11.sp) }
                    }
                    Spacer(Modifier.height(6.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                        OutlinedButton(onClick = { showSysColor = true }, enabled = !busy && extractedDir != null, modifier = Modifier.weight(1f), contentPadding = PaddingValues(4.dp)) { Text("Color sistema", fontSize = 11.sp) }
                        OutlinedButton(onClick = { showClockColor = true }, enabled = !busy && extractedDir != null, modifier = Modifier.weight(1f), contentPadding = PaddingValues(4.dp)) { Text("Color reloj", fontSize = 11.sp) }
                        OutlinedButton(onClick = { showDateColor = true }, enabled = !busy && extractedDir != null, modifier = Modifier.weight(1f), contentPadding = PaddingValues(4.dp)) { Text("Color fecha", fontSize = 11.sp) }
                    }
                    Spacer(Modifier.height(6.dp))
                    OutlinedButton(onClick = { showAodDialog = true }, enabled = !busy && extractedDir != null, modifier = Modifier.fillMaxWidth()) { Text("AOD circular (fondo / imagen)", fontSize = 11.sp) }

                    Spacer(Modifier.height(10.dp))
                    HorizontalDivider()
                    Spacer(Modifier.height(8.dp))
                    Text("Packs de iconos (${packs.size})", fontSize = 13.sp, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(4.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                        Button(onClick = { pickPackZip.launch("application/zip") }, enabled = !busy, modifier = Modifier.weight(1f), contentPadding = PaddingValues(4.dp)) { Text("Importar pack (.zip)", fontSize = 11.sp) }
                        OutlinedButton(onClick = { exportApps() }, enabled = !busy, modifier = Modifier.weight(1f), contentPadding = PaddingValues(4.dp)) { Text("Exportar apps", fontSize = 11.sp) }
                    }
                    Spacer(Modifier.height(6.dp))
                    OutlinedButton(
                        onClick = { buildAiPrompt(openDialog = true) },
                        enabled = !busy,
                        modifier = Modifier.fillMaxWidth(),
                        contentPadding = PaddingValues(4.dp)
                    ) { Text("Prompt IA", fontSize = 11.sp) }
                    Spacer(Modifier.height(6.dp))

                    if (packs.isEmpty()) {
                        Text("Sin packs importados (acepta .zip con o sin manifest.json).", fontSize = 11.sp)
                    } else {
                        packs.forEach { pack ->
                            val isSelected = selectedPack?.id == pack.id
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                tonalElevation = if (isSelected) 6.dp else 2.dp,
                                modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp).clickable { selectedPack = pack }
                            ) {
                                Column(Modifier.padding(8.dp)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Column(Modifier.weight(1f)) {
                                            Text(pack.name, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                                            Text("Por ${pack.author} • v${pack.version} • ${pack.iconCount} iconos", fontSize = 10.sp)
                                        }
                                        if (isSelected) Text("ACTIVO", fontSize = 9.sp, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
                                    }
                                    Spacer(Modifier.height(6.dp))
                                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        OutlinedButton(onClick = {
                                            previewPack = pack
                                            scope.launch { previewEntries = withContext(Dispatchers.IO) { IconPackRepository.loadIconEntries(context, pack) } }
                                        }, contentPadding = PaddingValues(8.dp, 2.dp)) { Text("Ver", fontSize = 10.sp) }
                                        Button(
                                            onClick = { selectedPack = pack; applyPackToOpenedTheme(pack) },
                                            enabled = !busy && extractedDir != null,
                                            contentPadding = PaddingValues(8.dp, 2.dp)
                                        ) { Text("Aplicar al tema", fontSize = 10.sp) }
                                        OutlinedButton(
                                            onClick = { selectedPack = pack; pickHwtForPack.launch("*/*") },
                                            enabled = !busy,
                                            contentPadding = PaddingValues(8.dp, 2.dp)
                                        ) { Text("Otro .hwt", fontSize = 10.sp) }
                                        OutlinedButton(
                                            onClick = { IconPackRepository.deletePack(context, pack); if (selectedPack?.id == pack.id) selectedPack = null; reloadPacks() },
                                            contentPadding = PaddingValues(8.dp, 2.dp)
                                        ) { Text("Borrar", fontSize = 10.sp) }
                                    }
                                }
                            }
                        }
                    }

                    if (lastExportedHwtPath != null) {
                        Spacer(Modifier.height(6.dp))
                        Surface(shape = RoundedCornerShape(8.dp), tonalElevation = 2.dp, modifier = Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(8.dp)) {
                                Text("Tema generado: $lastExportedHwtPath", fontSize = 11.sp)
                                Spacer(Modifier.height(4.dp))
                                Button(onClick = {
                                    val uri = lastExportedHwtUri ?: return@Button
                                    try {
                                        val i = Intent(Intent.ACTION_VIEW).apply {
                                            setDataAndType(uri, "application/octet-stream")
                                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                                        }
                                        context.startActivity(i)
                                    } catch (_: Exception) {
                                        status = "No se pudo abrir con Temas. Ruta: $lastExportedHwtPath"
                                    }
                                }) { Text("Abrir con Temas", fontSize = 11.sp) }
                            }
                        }
                    }

                    Spacer(Modifier.height(10.dp))
                    HorizontalDivider()
                    Spacer(Modifier.height(8.dp))
                    Button(onClick = { overwriteTheme() }, enabled = !busy && extractedDir != null, modifier = Modifier.fillMaxWidth()) { Text("Sobrescribir tema ($originalFileName)", fontSize = 12.sp) }
                    Spacer(Modifier.height(6.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                        OutlinedButton(onClick = { saveToApp() }, enabled = !busy && extractedDir != null, modifier = Modifier.weight(1f), contentPadding = PaddingValues(4.dp)) { Text("Guardar en app", fontSize = 11.sp) }
                        OutlinedButton(onClick = { saveHwt.launch(originalFileName) }, enabled = !busy && extractedDir != null, modifier = Modifier.weight(1f), contentPadding = PaddingValues(4.dp)) { Text("Exportar copia", fontSize = 11.sp) }
                    }
                    Spacer(Modifier.height(8.dp))
                    if (images.isNotEmpty()) {
                        Text("Imágenes (${images.size}) - toca para reemplazar", fontSize = 11.sp)
                        Spacer(Modifier.height(4.dp))
                    }
                }
            }
            gridItems(images) { file ->
                val bmp by produceState<Bitmap?>(null, file.absolutePath, file.lastModified(), refreshKey) {
                    value = withContext(Dispatchers.IO) { BitmapFactory.decodeFile(file.absolutePath, BitmapFactory.Options().apply { inSampleSize = 4 }) }
                }
                Column(Modifier.clickable(enabled = !busy) { pendingTarget = file; pickImage.launch("image/*") }) {
                    Box(Modifier.fillMaxWidth().height(78.dp).background(Color(0xFFEEEEEE)), contentAlignment = Alignment.Center) {
                        if (bmp != null) Image(bmp!!.asImageBitmap(), file.name, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                    }
                    Text(file.name, fontSize = 9.sp, maxLines = 1)
                }
            }
        }
    }
}
