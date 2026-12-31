package com.example.hwteditor

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { MaterialTheme { EditorScreen(this) } }
    }
}

@Composable
fun EditorScreen(activity: ComponentActivity) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var tab by remember { mutableIntStateOf(0) }
    var status by remember { mutableStateOf("Listo") }
    var busy by remember { mutableStateOf(false) }

    // Estado Tema
    var extractedDir by remember { mutableStateOf<File?>(null) }
    var images by remember { mutableStateOf<List<File>>(emptyList()) }
    var originalFileName by remember { mutableStateOf("mytheme.hwt") }
    var pendingTarget by remember { mutableStateOf<File?>(null) }
    var refreshKey by remember { mutableIntStateOf(0) }

    // Estado Iconos
    var packs by remember { mutableStateOf<List<IconPack>>(emptyList()) }
    var selectedPack by remember { mutableStateOf<IconPack?>(null) }
    var previewPack by remember { mutableStateOf<IconPack?>(null) }
    var previewEntries by remember { mutableStateOf<List<IconEntry>>(emptyList()) }
    var lastExportedPath by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) { packs = IconPackRepository.listPacks(context) }

    fun loadTheme(uri: Uri) {
        scope.launch {
            busy = true; status = "Extrayendo tema..."
            try {
                val work = File(context.cacheDir, "work").apply { mkdirs() }
                val tmp = File(work, "theme.hwt"); val dest = File(work, "extracted")
                withContext(Dispatchers.IO) {
                    context.contentResolver.openInputStream(uri)?.use { i -> tmp.outputStream().use { i.copyTo(it) } }
                    HwtManager.extract(tmp, dest)
                }
                extractedDir = dest
                images = HwtManager.listImages(dest)
                originalFileName = ThemesFolderManager.queryDisplayName(context, uri) ?: "mytheme.hwt"
                refreshKey++
                status = "${images.size} imágenes cargadas"
            } catch (e: Exception) { status = "Error: ${e.message}" } finally { busy = false }
        }
    }

    val pickHwt = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri -> uri?.let { loadTheme(it) } }
    val pickImage = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        val target = pendingTarget ?: return@rememberLauncherForActivityResult
        scope.launch {
            busy = true; status = "Reemplazando ${target.name}..."
            try {
                withContext(Dispatchers.IO) { HwtManager.replaceImage(target, uri, context) }
                refreshKey++; status = "Reemplazada"
            } catch (e: Exception) { status = "Error: ${e.message}" } finally { busy = false }
        }
    }
    val pickPackZip = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        scope.launch {
            busy = true; status = "Importando pack..."
            try {
                val res = withContext(Dispatchers.IO) { IconPackRepository.importZip(context, uri) }
                if (res.isSuccess) { packs = IconPackRepository.listPacks(context); status = "Pack importado" }
                else status = "Error pack: ${res.exceptionOrNull()?.message}"
            } catch (e: Exception) { status = "Error: ${e.message}" } finally { busy = false }
        }
    }
    val pickHwtForPack = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        val pack = selectedPack ?: return@rememberLauncherForActivityResult
        scope.launch {
            busy = true; status = "Aplicando iconos..."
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
                lastExportedPath = "Download/HwtEditor/$finalName"
                work.deleteRecursively()
                status = "Iconos inyectados: ${injectRes.iconsInjected} -> $finalName"
            } catch (e: Exception) { status = "Error: ${e.message}" } finally { busy = false }
        }
    }

    Column(Modifier.fillMaxSize().padding(10.dp)) {
        TabRow(selectedTabIndex = tab) {
            Tab(selected = tab == 0, onClick = { tab = 0 }, text = { Text("Tema") })
            Tab(selected = tab == 1, onClick = { tab = 1 }, text = { Text("Iconos") })
        }
        Spacer(Modifier.height(6.dp))
        Text(status, fontSize = 12.sp, modifier = Modifier.padding(bottom = 4.dp))
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())

        if (tab == 0) {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                    Button(onClick = { pickHwt.launch("*/*") }, enabled = !busy, modifier = Modifier.weight(1f)) { Text("Abrir .hwt", fontSize = 11.sp) }
                }
                Spacer(Modifier.height(6.dp))
                if (images.isNotEmpty()) {
                    Text("Imágenes (${images.size}) - toca para reemplazar", fontSize = 11.sp)
                    Spacer(Modifier.height(4.dp))
                    LazyVerticalGrid(columns = GridCells.Fixed(3), modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(images) { file ->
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
        } else {
            LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                item {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Button(onClick = { pickPackZip.launch("application/zip") }, enabled = !busy, modifier = Modifier.weight(1f)) { Text("Importar pack (.zip)", fontSize = 11.sp) }
                        OutlinedButton(onClick = { scope.launch { val (c, u) = withContext(Dispatchers.IO) { InstalledAppsExporter.exportJson(context) }; status = "Exportadas $c apps" } }, enabled = !busy, modifier = Modifier.weight(1f)) { Text("Exportar apps", fontSize = 11.sp) }
                    }
                }
                if (lastExportedPath != null) {
                    item { Text("Tema generado: $lastExportedPath", fontSize = 11.sp) }
                }
                if (packs.isEmpty()) {
                    item { Text("No hay packs importados.", fontSize = 12.sp) }
                } else {
                    items(packs) { pack ->
                        val isSelected = selectedPack?.id == pack.id
                        Surface(shape = RoundedCornerShape(10.dp), tonalElevation = if (isSelected) 6.dp else 2.dp, modifier = Modifier.fillMaxWidth().clickable { selectedPack = pack }) {
                            Column(Modifier.padding(10.dp)) {
                                Text(pack.name, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                                Text("Por ${pack.author} • v${pack.version} • ${pack.iconCount} iconos", fontSize = 10.sp)
                                Spacer(Modifier.height(6.dp))
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Button(onClick = {
                                        previewPack = pack
                                        scope.launch { previewEntries = withContext(Dispatchers.IO) { IconPackRepository.loadIconEntries(context, pack) } }
                                    }, contentPadding = PaddingValues(8.dp, 4.dp)) { Text("Ver iconos", fontSize = 11.sp) }
                                    Button(onClick = { selectedPack = pack; pickHwtForPack.launch("*/*") }, contentPadding = PaddingValues(8.dp, 4.dp)) { Text("Aplicar a .hwt", fontSize = 11.sp) }
                                    OutlinedButton(onClick = { IconPackRepository.deletePack(context, pack); packs = IconPackRepository.listPacks(context) }, contentPadding = PaddingValues(8.dp, 4.dp)) { Text("Eliminar", fontSize = 11.sp) }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (previewPack != null) {
        AlertDialog(
            onDismissRequest = { previewPack = null },
            title = { Text("${previewPack!!.name} (${previewEntries.size})") },
            text = {
                LazyVerticalGrid(columns = GridCells.Fixed(4), modifier = Modifier.height(300.dp), verticalArrangement = Arrangement.spacedBy(4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    items(previewEntries) { entry ->
                        val bmp by produceState<Bitmap?>(null, entry.iconFile.absolutePath) {
                            value = withContext(Dispatchers.IO) { BitmapFactory.decodeFile(entry.iconFile.absolutePath, BitmapFactory.Options().apply { inSampleSize = 2 }) }
                        }
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Box(Modifier.size(48.dp).background(Color(0xFFF0F0F0), RoundedCornerShape(6.dp)), contentAlignment = Alignment.Center) {
                                if (bmp != null) Image(bmp!!.asImageBitmap(), entry.label, Modifier.fillMaxSize().clip(RoundedCornerShape(6.dp)), contentScale = ContentScale.Crop)
                            }
                            Text(entry.label, fontSize = 8.sp, maxLines = 1)
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { previewPack = null }) { Text("Cerrar") } }
        )
    }
}
