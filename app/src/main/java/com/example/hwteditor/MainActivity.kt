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
            Regex("""<item\b[^>]*component="([^"]+)"[^>]*/?>""").findAll(content).forEach { match ->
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
                """    <item component="${escapeXml(key)}" drawable="${escapeXml(drawable)}" label="${escapeXml(app.label)}" />"""
            )
            added++
        }

        val sb = StringBuilder()
        sb.appendLine("""<?xml version="1.0" encoding="utf-8"?>""")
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
            val displayName = ThemesFolderManager.queryDisplayName(ctx, uri)
                ?.removeSuffix(".zip")?.removeSuffix(".ZIP")
                ?.ifBlank { "pack_externo" } ?: "pack_externo"
            val packId = "ext_${displayName.replace(Regex("[^a-zA-Z0-9_\\-]"), "_").take(20)}_${System.currentTimeMillis()}"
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
            val imageFiles = tempExtract.walkTopDown().filter { file ->
                file.isFile && file.extension.lowercase(Locale.US) in setOf("png", "webp", "jpg", "jpeg")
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

            // Si ya venía mapping.json o appfilter.xml en el ZIP, conservarlos o fusionar claves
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

            // Manifest opcional: solo se crea internamente para el repositorio de la app si no venía en el ZIP
            val manifestFile = File(rootDir, "manifest.json")
            val importedManifest = tempExtract.walkTopDown().firstOrNull { it.isFile && it.name.equals("manifest.json", true) }
            if (importedManifest != null) {
                importedManifest.copyTo(manifestFile, overwrite = true)
            } else {
                manifestFile.writeText(
                    JSONObject().apply {
                        put("name", displayName)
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
                name = displayName,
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
            .joinToString("\n") { "- ${it.label} | ${it.packageName} \vert{}${it.activity}" }

        val prompt = """
Actúa como diseñador de temas para EMUI/HarmonyOS (.hwt) y generador de packs de íconos.
Adapta el estilo visual del tema "$themeTitle" (archivo: $fileName) a las aplicaciones detectadas en el dispositivo.

Colores actuales del tema:
- Sistema: ${sysColor ?: "no definido"}
- Reloj: ${clockColor ?: "no definido"}
- Fecha: ${dateColor ?: "no definido"}

Resumen de apps:
- Total detectadas: ${apps.size}
- Apps nuevas desde la última revisión: ${newApps.size}
- Archivo de datos generado: Download/HwtEditor/$dataName

Apps prioritarias para alinear al tema "$themeTitle":
$focusList

Entrega:
1. Un `mapping.json` válido (`"packageName": "icons/packageName.png"`) para las apps prioritarias.
2. Un `appfilter.xml` compatible con los componentes listados.
3. Si generas SVG/HTML para rasterizar a PNG (256x256 o 512x512), mantén coherencia con el nombre "$themeTitle" y sus colores.
        """.trimIndent()

        val slug = themeTitle.replace(Regex("[^a-zA-Z0-9_\\-]"), "_").ifBlank { "tema" }.take(20)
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
        0xFFFFFFFF.toInt(),0xFF000000.toInt(),0xFFF44336.toInt(),0xFFE91E63.toInt(),
        0xFF9C27B0.toInt(),0xFF673AB7.toInt(),0xFF3F51B5.toInt(),0xFF2196F3.toInt(),
        0xFF03A9F4.toInt(),0xFF00BCD4.toInt(),0xFF009688.toInt(),0xFF4CAF50.toInt(),
        0xFF8BC34A.toInt(),0xFFCDDC39.toInt(),0xFFFFEB3B.toInt(),0xFFFFC107.toInt(),
        0xFFFF9800.toInt(),0xFFFF5722.toInt(),0xFF795548.toInt(),0xFF607D8B.toInt()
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
                Box(modifier = Modifier.fillMaxWidth().height(160.dp).clip(RoundedCornerShape(10.dp)).border(1.dp, Color.Gray, RoundedCornerShape(10.dp))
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
                Box(modifier = Modifier.fillMaxWidth().height(26.dp).clip(RoundedCornerShape(13.dp)).border(1.dp, Color.Gray, RoundedCornerShape(13.dp))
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
                        Text("H:${hue.toInt()} S:${(sat*100).toInt()}\% V:${(value*100).toInt()}%", fontSize = 11.sp)
                        Text("RGB: $r, $g,$b", fontSize = 11.sp)
                    }
                }
                Spacer(Modifier.height(8.dp))

                basics.chunked(10).forEach { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.fillMaxWidth()) {
                        row.forEach { argb ->
                            Box(Modifier.weight(1f).height(24.dp).clip(RoundedCornerShape(4.dp)).background(Color(argb))
                                .border(1.dp, Color.Gray, RoundedCornerShape(4.dp)).clickable { setFromArgb(argb) })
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
                Text("${pack.name} •${entries.size} iconos", fontWeight = FontWeight.Bold, fontSize = 16.sp)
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
                        "XML actualizado (+$added apps nuevas) ->${uri ?: "Download/HwtEditor/appfilter.xml"}"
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
                status = "Apps: ${report.totalApps} (nuevas:${report.new
