package com.maxrave.simpmusic.expect.ui

import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

actual suspend fun readVaultPreviewText(
    path: String,
    maxBytes: Int,
): String? =
    withContext(Dispatchers.IO) {
        runCatching {
            val file = File(path)
            if (!file.exists()) return@withContext null
            file.inputStream().use { input ->
                val buf = ByteArray(maxBytes)
                val read = input.read(buf)
                if (read <= 0) "" else buf.decodeToString(0, read)
            }
        }.getOrNull()
    }

actual suspend fun exportVaultPreviewToUri(
    sourcePath: String,
    destinationUri: String,
): Result<Unit> =
    withContext(Dispatchers.IO) {
        runCatching {
            val src = File(sourcePath)
            val dst = File(destinationUri)
            if (destinationUri.startsWith("content://")) {
                val context =
                    org.koin.mp.KoinPlatform
                        .getKoin()
                        .get<android.content.Context>()
                val uri = Uri.parse(destinationUri)
                val out =
                    context.contentResolver.openOutputStream(uri)
                        ?: error("Unable to open destination output stream")
                out.use { dstStream ->
                    src.inputStream().use { srcStream ->
                        srcStream.copyTo(dstStream)
                    }
                }
            } else {
                src.copyTo(dst, overwrite = true)
            }
            Unit
        }
    }

actual suspend fun writeTextToExportUri(
    destinationUri: String,
    text: String,
): Result<Unit> =
    withContext(Dispatchers.IO) {
        runCatching {
            if (destinationUri.startsWith("content://")) {
                val context =
                    org.koin.mp.KoinPlatform
                        .getKoin()
                        .get<android.content.Context>()
                val uri = Uri.parse(destinationUri)
                val out =
                    context.contentResolver.openOutputStream(uri)
                        ?: error("Unable to open destination output stream")
                out.use { it.write(text.toByteArray(Charsets.UTF_8)) }
            } else {
                File(destinationUri).writeText(text)
            }
            Unit
        }
    }

@Composable
actual fun VaultPdfPreviewContent(
    localPath: String,
    onExportRequested: () -> Unit,
    modifier: Modifier,
) {
    val context = LocalContext.current
    var pages by remember(localPath) { mutableStateOf<List<ImageBitmap>>(emptyList()) }
    var failed by remember(localPath) { mutableStateOf(false) }

    DisposableEffect(localPath, context) {
        var pfd: ParcelFileDescriptor? = null
        var renderer: PdfRenderer? = null
        runCatching {
            val file = File(localPath)
            pfd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            renderer = PdfRenderer(pfd!!)
            val count = renderer!!.pageCount.coerceAtMost(MAX_RENDERED_PDF_PAGES)
            val rendered = mutableListOf<ImageBitmap>()
            for (i in 0 until count) {
                renderer!!.openPage(i).use { page ->
                    val width = (page.width * 2).coerceIn(480, 1440)
                    val height = ((page.height.toFloat() / page.width.coerceAtLeast(1)) * width).toInt().coerceAtLeast(1)
                    val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                    bmp.eraseColor(android.graphics.Color.WHITE)
                    page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    rendered += bmp.asImageBitmap()
                }
            }
            pages = rendered
        }.onFailure {
            failed = true
        }
        onDispose {
            runCatching { renderer?.close() }
            runCatching { pfd?.close() }
        }
    }

    if (failed || pages.isEmpty()) {
        Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(if (failed) "Unable to render PDF inline. Use Export to open externally." else "Rendering PDF…")
        }
    } else {
        LazyColumn(
            modifier = modifier.fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            items(pages) { bmp ->
                Image(
                    bitmap = bmp,
                    contentDescription = "PDF page",
                    contentScale = ContentScale.FillWidth,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

private const val MAX_RENDERED_PDF_PAGES = 20