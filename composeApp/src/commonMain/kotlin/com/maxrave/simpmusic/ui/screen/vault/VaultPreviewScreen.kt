package com.maxrave.simpmusic.ui.screen.vault

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import coil3.compose.AsyncImage
import com.maxrave.simpmusic.expect.copyToClipboard
import com.maxrave.simpmusic.expect.ui.VaultPdfPreviewContent
import com.maxrave.simpmusic.expect.ui.exportVaultPreviewToUri
import com.maxrave.simpmusic.expect.ui.fileSaverResult
import com.maxrave.simpmusic.expect.ui.readVaultPreviewText
import com.maxrave.simpmusic.ui.icon.ArrowBackIosNew
import com.maxrave.simpmusic.ui.icon.ContentCopy
import com.maxrave.simpmusic.ui.icon.Download
import com.maxrave.simpmusic.ui.icon.SimpIcons
import com.maxrave.simpmusic.ui.theme.LocalAppWindowSizeClass
import com.maxrave.simpmusic.ui.theme.typo
import com.maxrave.simpmusic.viewModel.vault.VaultPreviewViewModel
import com.streamify.vault.api.VaultUnlockState
import kotlinx.coroutines.launch
import org.koin.compose.viewmodel.koinViewModel

internal enum class VaultPreviewKind {
    IMAGE,
    TEXT,
    PDF,
    OTHER,
}

internal fun classifyVaultPreviewKind(mimeType: String): VaultPreviewKind {
    val clean = mimeType.trim().lowercase()
    return when {
        clean.startsWith("image/") -> VaultPreviewKind.IMAGE
        clean == "application/pdf" -> VaultPreviewKind.PDF
        clean.startsWith("text/") ||
            clean == "application/json" ||
            clean == "application/xml" ||
            clean == "application/javascript" -> VaultPreviewKind.TEXT
        else -> VaultPreviewKind.OTHER
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VaultPreviewScreen(
    navController: NavController,
    fileId: String,
    viewModel: VaultPreviewViewModel = koinViewModel(),
) {
    val previewHandle by viewModel.previewHandle.collectAsStateWithLifecycle()
    val isLoading by viewModel.isLoading.collectAsStateWithLifecycle()
    val errorMessage by viewModel.errorMessage.collectAsStateWithLifecycle()
    val windowClass = LocalAppWindowSizeClass.current
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    val currentHandle = previewHandle
    var isExportingCopy by remember { mutableStateOf(false) }
    val saverLauncher =
        fileSaverResult(
            fileName = currentHandle?.fileName?.takeIf { it.isNotBlank() } ?: "vault_preview_${fileId.take(8)}",
            mimeType = currentHandle?.mimeType ?: "application/octet-stream",
        ) { destinationUri ->
            isExportingCopy = false
            val sourcePath = currentHandle?.localPreviewPath
            if (destinationUri != null && sourcePath != null) {
                scope.launch {
                    val result = exportVaultPreviewToUri(sourcePath, destinationUri)
                    snackbarHostState.showSnackbar(
                        if (result.isSuccess) "Exported preview copy" else "Export failed: ${result.exceptionOrNull()?.message}",
                    )
                }
            }
        }

    LaunchedEffect(fileId) {
        viewModel.openPreview(fileId)
        recordVaultScreenBreadcrumb("VaultPreview", windowClass, VaultUnlockState.UNLOCKED, previewLeaseActive = true)
    }

    LifecycleEventEffect(Lifecycle.Event.ON_STOP) {
        if (!isExportingCopy) {
            viewModel.closePreview(fileId)
        }
    }

    DisposableEffect(fileId) {
        onDispose {
            viewModel.closePreview(fileId)
        }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = currentHandle?.mimeType ?: "Inline Preview",
                        style = typo().titleMedium,
                        modifier = Modifier.semantics { heading() },
                    )
                },
                navigationIcon = {
                    IconButton(
                        onClick = {
                            viewModel.closePreview(fileId)
                            navController.popBackStack()
                        },
                    ) {
                        Icon(SimpIcons.ArrowBackIosNew, contentDescription = "Close preview")
                    }
                },
                actions = {
                    if (currentHandle != null) {
                        IconButton(
                            onClick = {
                                isExportingCopy = true
                                saverLauncher.launch()
                            },
                        ) {
                            Icon(SimpIcons.Download, contentDescription = "Export / Save As")
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent),
            )
        },
    ) { padding ->
        Box(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentAlignment = Alignment.Center,
        ) {
            when {
                isLoading -> {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        CircularProgressIndicator()
                        Text("Decrypting ephemeral preview…", style = typo().bodySmall)
                    }
                }
                errorMessage != null -> {
                    Text(
                        text = errorMessage.orEmpty(),
                        style = typo().bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(24.dp),
                    )
                }
                currentHandle != null -> {
                    when (classifyVaultPreviewKind(currentHandle.mimeType)) {
                        VaultPreviewKind.IMAGE -> {
                            ZoomableVaultImagePreview(currentHandle.localPreviewPath)
                        }
                        VaultPreviewKind.TEXT -> {
                            VaultTextPreview(currentHandle.localPreviewPath) {
                                scope.launch { snackbarHostState.showSnackbar("Copied text to clipboard") }
                            }
                        }
                        VaultPreviewKind.PDF -> {
                            VaultPdfPreviewContent(
                                localPath = currentHandle.localPreviewPath,
                                onExportRequested = { saverLauncher.launch() },
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                        VaultPreviewKind.OTHER -> {
                            UnsupportedInlinePreviewFallback(
                                mimeType = currentHandle.mimeType,
                                onExport = { saverLauncher.launch() },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ZoomableVaultImagePreview(localPath: String) {
    var scale by remember(localPath) { mutableFloatStateOf(1f) }
    var offset by remember(localPath) { mutableStateOf(Offset.Zero) }

    Box(
        modifier =
            Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.92f))
                .pointerInput(localPath) {
                    detectTapGestures(
                        onDoubleTap = {
                            scale = if (scale > 1.2f) 1f else 2.5f
                            offset = Offset.Zero
                        },
                    )
                }.pointerInput(localPath) {
                    detectTransformGestures { _, pan, zoom, _ ->
                        val nextScale = (scale * zoom).coerceIn(1f, 5f)
                        scale = nextScale
                        offset = if (nextScale > 1f) offset + pan else Offset.Zero
                    }
                },
        contentAlignment = Alignment.Center,
    ) {
        AsyncImage(
            model = localPath,
            contentDescription = "Encrypted preview image",
            contentScale = ContentScale.Fit,
            placeholder = ColorPainter(MaterialTheme.colorScheme.surfaceContainerHigh),
            error = ColorPainter(MaterialTheme.colorScheme.errorContainer),
            modifier =
                Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        scaleX = scale
                        scaleY = scale
                        translationX = offset.x
                        translationY = offset.y
                    },
        )
    }
}

@Composable
private fun VaultTextPreview(
    localPath: String,
    onCopied: () -> Unit,
) {
    var textContent by remember(localPath) { mutableStateOf<String?>(null) }

    LaunchedEffect(localPath) {
        textContent = readVaultPreviewText(localPath) ?: ""
    }

    val loaded = textContent
    if (loaded == null) {
        CircularProgressIndicator()
        return
    }

    Box(modifier = Modifier.fillMaxSize()) {
        SelectionContainer {
            Column(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(16.dp),
            ) {
                Text(
                    text = loaded,
                    style = typo().bodySmall.copy(fontFamily = FontFamily.Monospace),
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
        }
        IconButton(
            onClick = {
                copyToClipboard("Vault Preview Text", loaded)
                onCopied()
            },
            modifier =
                Modifier
                    .align(Alignment.TopEnd)
                    .padding(12.dp),
        ) {
            Icon(SimpIcons.ContentCopy, contentDescription = "Copy text")
        }
    }
}

@Composable
private fun UnsupportedInlinePreviewFallback(
    mimeType: String,
    onExport: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(22.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.padding(24.dp),
    ) {
        Column(
            modifier = Modifier.padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("Decrypted Preview Ready", style = typo().titleMedium)
            Text(
                text = "Inline rendering is not available for $mimeType.",
                style = typo().bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(4.dp))
            Button(onClick = onExport) {
                Icon(SimpIcons.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.size(8.dp))
                Text("Save As / Export")
            }
        }
    }
}