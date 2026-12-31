package com.example.hwteditor

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color as AndroidColor
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas as ComposeCanvas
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

private object ThemeHtmlIconGenerator {
    data class GeneratedPackResult(
        val pack: IconPack,
        val htmlPath: String
    )

    private fun normalizeHex(raw: String?): String? {
        val parsed = raw?.let { HwtManager.parseHexColor(it) } ?: return null
        return String.format(Locale.US, "#%06X", parsed and 0xFFFFFF)
    }

    private fun detectPalette(themeDir: File, sysHex: String?, clockHex: String?, dateHex: String?): List<String> {
        val colors = LinkedHashSet<String>()
        listOf(sysHex, clockHex, dateHex).mapNotNull(::normalizeHex).forEach { colors.add(it) }

        val wall = HwtManager.findWallpaperImage(themeDir)
        if (wall != null && wall.isFile) {
            val opts = BitmapFactory.Options().apply { inSampleSize = 16 }
            val bmp = BitmapFactory.decodeFile(wall.absolutePath, opts)
            if (bmp != null) {
                val buckets = HashMap<Int, Int>()
                for (y in 0 until bmp.height step 2) {
                    for (x in 0 until bmp.width step 2) {
                        val p = bmp.getPixel(x, y)
                        if (((p ushr 24) and 0xFF) < 128) continue
                        val q = ((p ushr 16) and 0xF0 shl 16) or ((p ushr 8) and 0xF0 shl 8) or (p and 0xF0)
                        buckets[q] = (buckets[q] ?: 0) + 1
                    }
                }
                bmp.recycle()
                buckets.entries
                    .sortedByDescending { it.value }
                    .take(3)
                    .forEach { colors.add(String.format(Locale.US, "#%06X", it.key and 0xFFFFFF)) }
            }
        }

        if (colors.isEmpty()) colors.addAll(listOf("#6750A4", "#1E1E2E", "#FFFFFF"))
        if (colors.size == 1) colors.add("#1E1E2E")
        if (colors.size == 2) colors.add("#FFFFFF")
        return colors.take(5)
    }

    private fun escapeHtml(raw: String): String = raw
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")

    private fun renderIconBitmap(
        label: String,
        primaryColor: Int,
        secondaryColor: Int,
        accentColor: Int,
        sizePx: Int
    ): Bitmap {
        val bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val rect = RectF(sizePx * 0.04f, sizePx * 0.04f, sizePx * 0.96f, sizePx * 0.96f)
        val radius = sizePx * 0.22f

        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                rect.left, rect.top, rect.right, rect.bottom,
                primaryColor, secondaryColor, Shader.TileMode.CLAMP
            )
        }
        canvas.drawRoundRect(rect, radius, radius, bgPaint)

        val orbPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = (accentColor and 0x00FFFFFF) or (0x38 shl 24)
        }
        canvas.drawCircle(sizePx * 0.76f, sizePx * 0.26f, sizePx * 0.12f, orbPaint)

        val letter = label.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "A"
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = accentColor
            textSize = sizePx * 0.42f
            textAlign = Paint.Align.CENTER
            isFakeBoldText = true
        }
        val fm = textPaint.fontMetrics
        val textY = sizePx * 0.5f - (fm.ascent + fm.descent) * 0.5f
        canvas.drawText(letter, sizePx * 0.5f, textY, textPaint)
        return bmp
    }

    fun generateHtmlAndPngPack(
        ctx: Context,
        themeDir: File,
        themeTitle: String,
        sysHex: String?,
        clockHex: String?,
        dateHex: String?,
        sizePx: Int = 256
    ): GeneratedPackResult {
        val palette = detectPalette(themeDir, sysHex, clockHex, dateHex)
        val c1 = HwtManager.parseHexColor(palette[0]) ?: 0xFF6750A4.toInt()
        val c2 = HwtManager.parseHexColor(palette[1]) ?: 0xFF1E1E2E.toInt()
        val c3 = HwtManager.parseHexColor(palette[2]) ?: 0xFFFFFFFF.toInt()

        val apps = InstalledAppsExporter.getLauncherApps(ctx).take(120)
        val safeSlug = themeTitle.replace(Regex("[^a-zA-Z0-9_\\-]"), "_").ifBlank { "tema" }.take(20)
        val packId = "html_${safeSlug}_${System.currentTimeMillis()}"
        val packDir = File(IconPackRepository.packsRootDir(ctx), packId).apply {
            File(this, "icons").mkdirs()
        }

        val mappingJson = JSONObject()
        val htmlCards = StringBuilder()
        var count = 0

        for (app in apps) {
            val fileName = IconPackParser.destinationFileName(app.packageName)
            val relPath = "icons/$fileName"
            val outPng = File(packDir, relPath)
            val bmp = renderIconBitmap(app.label, c1, c2, c3, sizePx)
            FileOutputStream(outPng).use { fos -> bmp.compress(Bitmap.CompressFormat.PNG, 100, fos) }
            bmp.recycle()
            mappingJson.put(app.packageName, relPath)
            count++

            val initial = app.label.trim().firstOrNull()?.uppercaseChar() ?: 'A'
            htmlCards.appendLine(
                """
                <div class="card">
                  <div class="icon" style="background:linear-gradient(135deg,${palette[0]},${palette[1]});color:${palette[2]};">$initial</div>
                  <div class="label">${escapeHtml(app.label)}</div>
                </div>
                """.trimIndent()
            )
        }

        File(packDir, "manifest.json").writeText(
            JSONObject().apply {
                put("name", "HTML $themeTitle")
                put("author", "HwtEditor")
                put("version", "1.0")
                put("emui", "14.0")
                put("size", sizePx)
                put("style", "html-palette")
            }.toString(2),
            Charsets.UTF_8
        )
        File(packDir, "mapping.json").writeText(mappingJson.toString(2), Charsets.UTF_8)

        val htmlDoc = """
            <!doctype html>
            <html lang="es">
            <head>
              <meta charset="utf-8">
              <title>Iconos HTML - ${escapeHtml(themeTitle)}</title>
              <style>
                body{margin:0;padding:18px;background:#111;color:#fff;font-family:sans-serif}
                .grid{display:grid;grid-template-columns:repeat(auto-fill,minmax(92px,1fr));gap:12px}
                .card{display:flex;flex-direction:column;align-items:center;gap:6px;text-align:center}
                .icon{width:72px;height:72px;border-radius:18px;display:flex;align-items:center;justify-content:center;font-size:30px;font-weight:700}
                .label{font-size:11px;word-break:break-word}
              </style>
            </head>
            <body>
              <h3>${escapeHtml(themeTitle)} • ${palette.joinToString(" / ")}</h3>
              <div class="grid">$htmlCards</div>
            </body>
            </html>
        """.trimIndent()

        val htmlName = "icons_${safeSlug}.html"
        DownloadsHelper.saveBytes(ctx, "HwtEditor", htmlName, "text/html", htmlDoc.toByteArray(Charsets.UTF_8))

        val pack = IconPack(
            id = packId,
            name = "HTML $themeTitle",
            author = "HwtEditor",
            version = "1.0",
            emui = "14.0",
            iconSize = sizePx,
            style = "html-palette",
            iconCount = count,
            packDir = packDir,
            importedAt = System.currentTimeMillis()
        )

        val prefs = ctx.getSharedPreferences("hwt_icon_packs_prefs", Context.MODE_PRIVATE)
        val cur = IconPackRepository.listPacks(ctx).filterNot { it.id == packId }.toMutableList().apply { add(0, pack) }
        val arr = JSONArray()
        for (pk in cur) {
            arr.put(JSONObject().apply {
                put("id", pk.id); put("name", pk.name); put("author", pk.author)
                put("version", pk.version); put("emui", pk.emui); put("iconSize", pk.iconSize)
                put("style", pk.style); put("iconCount", pk.iconCount)
                put("path", pk.packDir.absolutePath); put("importedAt", pk.importedAt)
            })
        }
        prefs.edit().putString("packs_json", arr.toString()).apply()

        return GeneratedPackResult(pack = pack, htmlPath = "Download/HwtEditor/$htmlName")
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
                    ComposeCanvas(Modifier.fillMaxSize()) {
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
                    ComposeCanvas(Modifier.fillMaxSize()) {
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
                        Text("H:${hue.toInt()} S:${(sat*100).toInt()}% V:${(value*100).toInt()}%", fontSize = 11.sp)
                        Text("RGB: $r, $g, $b", fontSize = 11.sp)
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

    LaunchedEffect(Unit) {
        reloadSaved()
        treeUri = ThemesFolderManager.getTreeUri(context)
        reloadFolder()
        reloadPacks()
        autoSyncAppFilter(selectedPack, notifyStatus = false)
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
                currentTitle = t; reloadSaved(); status = "Exportado ✅ ($t)"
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
                currentTitle = t; reloadSaved(); status = "Guardado en app ✅"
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
                status = "Sobrescrito: $target ✅" + (backup?.let { " • Backup: $it" } ?: "")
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
                    status = "Error pack: ${res.exceptionOrNull()?.message}"
                }
            } catch (e: Exception) { status = "Error: ${e.message}" } finally { busy = false }
        }
    }

    fun generateHtmlAndPngPack() {
        val dir = extractedDir ?: return
        scope.launch {
            busy = true; status = "Detectando colores y generando HTML + PNG..."
            try {
                val gen = withContext(Dispatchers.IO) {
                    ThemeHtmlIconGenerator.generateHtmlAndPngPack(
                        ctx = context,
                        themeDir = dir,
                        themeTitle = currentTitle,
                        sysHex = sysColor,
                        clockHex = clockColor,
                        dateHex = dateColor
                    )
                }
                selectedPack = gen.pack
                reloadPacks()
                status = "Pack ${gen.pack.name} (${gen.pack.iconCount} PNG) + ${gen.htmlPath} ✅"
            } catch (e: Exception) { status = "Error HTML/PNG: ${e.message}" } finally { busy = false }
        }
    }

    fun exportApps() {
        scope.launch {
            busy = true; status = "Exportando apps instaladas..."
            try {
                val (count, uri) = withContext(Dispatchers.IO) { InstalledAppsExporter.exportJson(context) }
                val (added, xmlUri) = withContext(Dispatchers.IO) { syncPackXmlAndExportSafe(context, selectedPack) }
                status = "Exportadas $count apps (+$added XML) -> ${xmlUri ?: uri ?: "Download/HwtEditor/"}"
            } catch (e: Exception) { status = "Error: ${e.message}" } finally { busy = false }
        }
    }

    fun applyPackToOpenedTheme(pack: IconPack) {
        val dir = extractedDir ?: return
        scope.launch {
            busy = true; status = "Aplicando ${pack.name} al tema abierto..."
            try {
                val res = withContext(Dispatchers.IO) { IconInjector.injectIcons(dir, pack.packDir) }
                refreshKey++
                val errMsg = if (res.errors.isNotEmpty()) " • ${res.errors.first()}" else ""
                status = "Iconos: ${res.iconsInjected} (reescalados ${res.iconsResized})$errMsg"
            } catch (e: Exception) { status = "Error al aplicar iconos: ${e.message}" } finally { busy = false }
        }
    }

    val pickHwtForPack = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        val pack = selectedPack ?: return@rememberLauncherForActivityResult
        scope.launch {
            busy = true; status = "Aplicando iconos de ${pack.name}..."
            try {
                val work = File(context.cacheDir, "pack_work_${System.currentTimeMillis()}").apply { mkdirs() }
                val tmpHwt = File(work, "input.hwt"); val extracted = File(work, "extracted")
                val origName = ThemesFolderManager.queryDisplayName(context, uri) ?: "tema.hwt"
                withContext(Dispatchers.IO) {
                    context.contentResolver.openInputStream(uri)?.use { i -> tmpHwt.outputStream().use { i.copyTo(it) } }
                    HwtManager.extract(tmpHwt, extracted)
                }
                val injectRes = withContext(Dispatchers.IO) { IconInjector.injectIcons(extracted, pack.packDir) }
                val outHwt = File(work, "out.hwt")
                withContext(Dispatchers.IO) { HwtManager.repack(extracted, outHwt) }
                val suffix = pack.name.replace(Regex("[^a-zA-Z0-9_\\-]"), "_").take(12)
                val finalName = origName.removeSuffix(".hwt").removeSuffix(".HWT") + "_${suffix}.hwt"
                val savedUri = withContext(Dispatchers.IO) {
                    DownloadsHelper.saveBytes(context, "HwtEditor", finalName, "application/octet-stream", outHwt.readBytes())
                }
                lastExportedHwtUri = savedUri
                lastExportedHwtPath = "Download/HwtEditor/$finalName"
                work.deleteRecursively()
                val errMsg = if (injectRes.errors.isNotEmpty()) " • ${injectRes.errors.first()}" else ""
                status = "Iconos: ${injectRes.iconsInjected} (reescalados ${injectRes.iconsResized}) -> $finalName$errMsg"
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
                status = if (r.changedFiles.isNotEmpty()) "AOD aplicado (${r.changedFiles.joinToString()}) ✅" else "No se encontró imagen AOD"
            } catch (e: Exception) { status = "Error AOD: ${e.message}" } finally { busy = false }
        }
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
                            status = "XML actualizado ✅ ($currentTitle)"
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
                sysColor = hex; status = if (c > 0) "Sistema actualizado ($c cambios) ✅" else "Sin colores azules previos"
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
                status = "Reloj: ${r.imageChanges} img, ${r.textChanges} XML ✅"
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
                status = "Fecha: ${r.imageChanges} img, ${r.textChanges} XML ✅"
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
                            status = if (r.changedFiles.isNotEmpty()) "AOD aplicado con ${r.usedSource} ✅" else "No se encontró AOD/fondo"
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
                        onClick = { generateHtmlAndPngPack() },
                        enabled = !busy && extractedDir != null,
                        modifier = Modifier.fillMaxWidth(),
                        contentPadding = PaddingValues(4.dp)
                    ) { Text("Generar HTML + pack PNG del tema", fontSize = 11.sp) }
                    Spacer(Modifier.height(6.dp))

                    if (packs.isEmpty()) {
                        Text("Sin packs importados (manifest.json + mapping.json + icons/).", fontSize = 11.sp)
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
