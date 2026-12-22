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
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

object HwtManager {
    private val IMAGE_EXTS = setOf("png", "jpg", "jpeg", "webp", "bmp")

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
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { MaterialTheme { EditorScreen(this) } }
    }
}

@Composable
fun EditorScreen(activity: ComponentActivity) {
    val scope = rememberCoroutineScope()
    var extractedDir by remember { mutableStateOf<File?>(null) }
    var images by remember { mutableStateOf<List<File>>(emptyList()) }
    var pendingTarget by remember { mutableStateOf<File?>(null) }
    var status by remember { mutableStateOf("Abre un archivo .hwt para empezar") }
    var busy by remember { mutableStateOf(false) }
    var refreshKey by remember { mutableIntStateOf(0) }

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
                extractedDir = dest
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

    Column(modifier = Modifier.fillMaxSize().padding(12.dp)) {
        Text(status, fontSize = 13.sp, modifier = Modifier.padding(bottom = 8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { pickHwt.launch(arrayOf("*/*")) }, enabled = !busy) {
                Text("Abrir .hwt")
            }
            Button(
                onClick = { saveHwt.launch("mytheme.hwt") },
                enabled = !busy && extractedDir != null
            ) {
                Text("Guardar .hwt")
            }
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
