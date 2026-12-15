package com.maxrave.simpmusic.ui.screen.vault

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.haptic.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import com.maxrave.simpmusic.expect.copyToClipboard
import com.maxrave.simpmusic.expect.ui.fileSaverResult
import com.maxrave.simpmusic.expect.ui.rememberDeviceCredentialPrompt
import com.maxrave.simpmusic.expect.ui.writeTextToExportUri
import com.maxrave.simpmusic.ui.icon.ArrowBackIosNew
import com.maxrave.simpmusic.ui.icon.CheckCircle
import com.maxrave.simpmusic.ui.icon.CloudOff
import com.maxrave.simpmusic.ui.icon.ContentCopy
import com.maxrave.simpmusic.ui.icon.Error
import com.maxrave.simpmusic.ui.icon.Memory
import com.maxrave.simpmusic.ui.icon.SimpIcons
import com.maxrave.simpmusic.ui.icon.Visibility
import com.maxrave.simpmusic.ui.icon.VisibilityOff
import com.maxrave.simpmusic.ui.navigation.destination.vault.VaultGateDestination
import com.maxrave.simpmusic.ui.navigation.destination.vault.VaultWorkspaceDestination
import com.maxrave.simpmusic.ui.theme.AppWindowSizeClass
import com.maxrave.simpmusic.ui.theme.LocalAppWindowSizeClass
import com.maxrave.simpmusic.ui.theme.typo
import com.maxrave.simpmusic.viewModel.vault.PassphraseStrength
import com.maxrave.simpmusic.viewModel.vault.VaultGateViewModel
import com.streamify.vault.api.VaultAutoLockPolicy
import com.streamify.vault.api.VaultUnlockState
import kotlinx.coroutines.launch
import org.koin.compose.viewmodel.koinViewModel

private enum class GateViewMode {
    UNSUPPORTED,
    RECOVERY_CONFIRM,
    SETUP,
    LOCKED,
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun VaultGateScreen(
    navController: NavController,
    targetFolderId: String? = null,
    viewModel: VaultGateViewModel = koinViewModel(),
) {
    val unlockState by viewModel.unlockState.collectAsStateWithLifecycle()
    val hasDeviceCredential by viewModel.hasDeviceCredential.collectAsStateWithLifecycle()
    val autoLockPolicy by viewModel.autoLockPolicy.collectAsStateWithLifecycle()
    val isBusy by viewModel.isBusy.collectAsStateWithLifecycle()
    val recoveryPhrase by viewModel.recoveryPhraseToConfirm.collectAsStateWithLifecycle()
    val errorMessage by viewModel.errorMessage.collectAsStateWithLifecycle()
    val windowClass = LocalAppWindowSizeClass.current
    val snackbarHostState = remember { SnackbarHostState() }
    val hapticFeedback = LocalHapticFeedback.current

    val credentialLauncher =
        rememberDeviceCredentialPrompt(
            onAuthenticated = { viewModel.unlockWithDeviceCredential() },
            onError = { msg -> viewModel.reportError(msg) },
        )

    LaunchedEffect(Unit) {
        viewModel.refresh()
        recordVaultScreenBreadcrumb("VaultGate", windowClass, unlockState)
    }

    LaunchedEffect(unlockState) {
        if (unlockState == VaultUnlockState.UNLOCKED) {
            hapticFeedback.performHapticFeedback(HapticFeedbackType.Confirm)
        }
    }

    LaunchedEffect(errorMessage) {
        if (errorMessage != null) {
            hapticFeedback.performHapticFeedback(HapticFeedbackType.Reject)
        }
    }

    LaunchedEffect(unlockState, recoveryPhrase) {
        if (unlockState == VaultUnlockState.UNLOCKED && recoveryPhrase == null) {
            navController.navigate(VaultWorkspaceDestination(folderId = targetFolderId)) {
                launchSingleTop = true
                popUpTo<VaultGateDestination> { inclusive = true }
            }
        }
    }

    val gateMode =
        when {
            unlockState == VaultUnlockState.UNSUPPORTED -> GateViewMode.UNSUPPORTED
            recoveryPhrase != null -> GateViewMode.RECOVERY_CONFIRM
            unlockState == VaultUnlockState.NOT_INITIALIZED -> GateViewMode.SETUP
            else -> GateViewMode.LOCKED
        }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text =
                            when (gateMode) {
                                GateViewMode.SETUP -> "Set Up Streamify Vault"
                                GateViewMode.RECOVERY_CONFIRM -> "Save Your 24-Word Recovery Key"
                                GateViewMode.UNSUPPORTED -> "Streamify Vault"
                                GateViewMode.LOCKED -> "Unlock Streamify Vault"
                            },
                        style = typo().titleMedium,
                        modifier = Modifier.semantics { heading() },
                    )
                },
                navigationIcon = {
                    IconButton(onClick = { navController.popBackStack() }) {
                        Icon(SimpIcons.ArrowBackIosNew, contentDescription = "Back")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent),
            )
        },
    ) { padding ->
        Box(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 24.dp),
            contentAlignment = Alignment.Center,
        ) {
            Surface(
                modifier = Modifier.widthIn(max = 540.dp).fillMaxWidth(),
                shape = RoundedCornerShape(28.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                tonalElevation = 2.dp,
            ) {
                Column(
                    modifier = Modifier.padding(24.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    // Stable polite live region: mounted before text appears so TalkBack
                    // announces the error instead of silently inserting it (#642).
                    Box(modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
                        AnimatedVisibility(visible = errorMessage != null) {
                            errorMessage?.let { msg ->
                                VaultGateErrorBanner(
                                    message = msg,
                                    onDismiss = { viewModel.clearError() },
                                )
                            }
                        }
                    }

                    AnimatedContent(targetState = gateMode, label = "VaultGateMode") { mode ->
                        when (mode) {
                            GateViewMode.UNSUPPORTED -> {
                                UnsupportedVaultCard()
                            }
                            GateViewMode.RECOVERY_CONFIRM -> {
                                RecoveryPhraseConfirmationCard(
                                    phrase = recoveryPhrase.orEmpty(),
                                    windowClass = windowClass,
                                    onVerify = { idxA, wordA, idxB, wordB ->
                                        viewModel.verifyAndConfirmRecovery(idxA, wordA, idxB, wordB)
                                    },
                                )
                            }
                            GateViewMode.SETUP -> {
                                VaultPassphraseSetupCard(
                                    isBusy = isBusy,
                                    hasError = errorMessage != null,
                                    selectedPolicy = autoLockPolicy,
                                    onSelectPolicy = viewModel::setAutoLockPolicy,
                                    onSubmit = viewModel::setupPassphrase,
                                    onMismatch = { viewModel.reportError("Passphrases do not match") },
                                )
                            }
                            GateViewMode.LOCKED -> {
                                VaultUnlockCard(
                                    isBusy = isBusy,
                                    hasError = errorMessage != null,
                                    hasDeviceCredential = hasDeviceCredential,
                                    onBiometricUnlock = {
                                        credentialLauncher.launch(
                                            title = "Unlock Streamify Vault",
                                            subtitle = "Verify your device credential to decrypt your private drive",
                                        )
                                    },
                                    onPassphraseUnlock = viewModel::unlockWithPassphrase,
                                    onRecoveryUnlock = viewModel::unlockWithRecoveryKey,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun VaultGateErrorBanner(
    message: String,
    onDismiss: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.errorContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(
                SimpIcons.Error,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onErrorContainer,
                modifier = Modifier.size(20.dp),
            )
            Text(
                text = message,
                style = typo().bodySmall,
                color = MaterialTheme.colorScheme.onErrorContainer,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onDismiss) {
                Text("Dismiss", color = MaterialTheme.colorScheme.onErrorContainer)
            }
        }
    }
}

@Composable
private fun UnsupportedVaultCard() {
    Column(
        verticalArrangement = Arrangement.spacedBy(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
    ) {
        Box(
            modifier =
                Modifier
                    .size(56.dp)
                    .clip(RoundedCornerShape(18.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainerHighest),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                SimpIcons.CloudOff,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(28.dp),
            )
        }
        Text(
            text = "Vault V3 Unavailable Here",
            style = typo().titleMedium.copy(fontWeight = FontWeight.SemiBold),
            color = MaterialTheme.colorScheme.onSurface,
        )
        Text(
            text = "Zero-knowledge Vault V3 encryption and streaming chunk transfers are currently supported on Android and Desktop JVM.",
            style = typo().bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun VaultPassphraseSetupCard(
    isBusy: Boolean,
    hasError: Boolean,
    selectedPolicy: VaultAutoLockPolicy,
    onSelectPolicy: (VaultAutoLockPolicy) -> Unit,
    onSubmit: (String) -> Unit,
    onMismatch: () -> Unit,
) {
    // Plain remember, not rememberSaveable (#642 kmp-compose-visuals §10): passphrase state
    // must die with the composition instead of surviving process death in saved-state bundles.
    var passphrase by remember { mutableStateOf("") }
    var confirmPassphrase by remember { mutableStateOf("") }
    var showPassphrase by remember { mutableStateOf(false) }
    var showConfirmPassphrase by remember { mutableStateOf(false) }
    val strength = remember(passphrase) { VaultGateViewModel.evaluatePassphraseStrength(passphrase) }

    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                modifier =
                    Modifier
                        .size(44.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(MaterialTheme.colorScheme.primaryContainer),
                contentAlignment = Alignment.Center,
            ) {
                Icon(SimpIcons.Memory, contentDescription = null, tint = MaterialTheme.colorScheme.onPrimaryContainer)
            }
            Column {
                Text(
                    text = "Zero-Knowledge Master Key",
                    style = typo().titleSmall.copy(fontWeight = FontWeight.SemiBold),
                )
                Text(
                    text = "Only you hold the keys. Passphrases never leave your device.",
                    style = typo().bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        OutlinedTextField(
            value = passphrase,
            onValueChange = { passphrase = it },
            label = { Text("Vault Passphrase") },
            singleLine = true,
            isError = hasError && strength == PassphraseStrength.TOO_SHORT,
            visualTransformation = if (showPassphrase) VisualTransformation.None else PasswordVisualTransformation(),
            trailingIcon = {
                IconButton(onClick = { showPassphrase = !showPassphrase }) {
                    Icon(
                        imageVector = if (showPassphrase) SimpIcons.VisibilityOff else SimpIcons.Visibility,
                        contentDescription = if (showPassphrase) "Hide passphrase" else "Show passphrase",
                    )
                }
            },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Next),
            modifier = Modifier.fillMaxWidth(),
        )

        if (passphrase.isNotEmpty()) {
            Column(
                modifier =
                    Modifier.semantics(mergeDescendants = true) {
                        stateDescription = "Passphrase strength: ${strength.label}"
                    },
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                val barColor =
                    when (strength) {
                        PassphraseStrength.TOO_SHORT, PassphraseStrength.WEAK -> MaterialTheme.colorScheme.error
                        PassphraseStrength.FAIR -> MaterialTheme.colorScheme.tertiary
                        PassphraseStrength.STRONG, PassphraseStrength.VERY_STRONG -> MaterialTheme.colorScheme.primary
                    }
                LinearProgressIndicator(
                    progress = { strength.progress },
                    modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(4.dp)),
                    color = barColor,
                )
                Text(
                    text = "Strength: ${strength.label}",
                    style = typo().labelSmall,
                    color = barColor,
                )
            }
        }

        OutlinedTextField(
            value = confirmPassphrase,
            onValueChange = { confirmPassphrase = it },
            label = { Text("Confirm Passphrase") },
            singleLine = true,
            isError = hasError && passphrase.isNotEmpty() && passphrase != confirmPassphrase,
            visualTransformation = if (showConfirmPassphrase) VisualTransformation.None else PasswordVisualTransformation(),
            trailingIcon = {
                IconButton(onClick = { showConfirmPassphrase = !showConfirmPassphrase }) {
                    Icon(
                        imageVector = if (showConfirmPassphrase) SimpIcons.VisibilityOff else SimpIcons.Visibility,
                        contentDescription = if (showConfirmPassphrase) "Hide confirm passphrase" else "Show confirm passphrase",
                    )
                }
            },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
            keyboardActions =
                KeyboardActions(
                    onDone = {
                        if (passphrase == confirmPassphrase) onSubmit(passphrase) else onMismatch()
                    },
                ),
            modifier = Modifier.fillMaxWidth(),
        )

        Text(
            text = "Background Auto-Lock",
            style = typo().labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            VaultAutoLockPolicy.entries.forEach { policy ->
                FilterChip(
                    selected = selectedPolicy == policy,
                    onClick = { onSelectPolicy(policy) },
                    label = { Text(policyLabel(policy)) },
                )
            }
        }

        Button(
            onClick = {
                if (passphrase == confirmPassphrase) onSubmit(passphrase) else onMismatch()
            },
            enabled = !isBusy && passphrase.isNotEmpty() && confirmPassphrase.isNotEmpty(),
            modifier = Modifier.fillMaxWidth().height(48.dp),
            shape = RoundedCornerShape(16.dp),
        ) {
            if (isBusy) {
                CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
            } else {
                Text("Create Encrypted Vault")
            }
        }
    }
}

@Composable
private fun RecoveryPhraseConfirmationCard(
    phrase: String,
    windowClass: AppWindowSizeClass,
    onVerify: (Int, String, Int, String) -> Boolean,
) {
    val words = remember(phrase) { phrase.trim().split(Regex("\\s+")).filter { it.isNotBlank() } }
    // Randomized per phrase (#642): fixed indices (3, 18) let anyone predict the checked words.
    val checkIndices = remember(phrase) { VaultGateViewModel.pickSpotCheckIndices(words.size) }
    val checkIdxA = checkIndices.first
    val checkIdxB = checkIndices.second
    var wordA by remember { mutableStateOf("") }
    var wordB by remember { mutableStateOf("") }
    var copied by remember { mutableStateOf(false) }
    var kitStatus by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    // Recovery-kit file export is the primary backup path (#642): the phrase only reaches
    // the clipboard on explicit tap of the secondary button below.
    val kitSaver =
        fileSaverResult(
            fileName = "streamify-vault-recovery-kit.txt",
            mimeType = "text/plain",
        ) { destinationUri ->
            if (destinationUri != null) {
                scope.launch {
                    val kitText =
                        buildString {
                            appendLine("Streamify Vault — Recovery Key (keep private)")
                            appendLine()
                            words.forEachIndexed { index, word -> appendLine("${index + 1}. $word") }
                            appendLine()
                            appendLine("Anyone with this key can decrypt your Vault. Store it offline, never share it.")
                        }
                    kitStatus =
                        writeTextToExportUri(destinationUri, kitText).fold(
                            onSuccess = { "Recovery kit saved" },
                            onFailure = { "Could not save recovery kit — write the words down instead" },
                        )
                }
            }
        }

    val columns = if (windowClass == AppWindowSizeClass.Compact) 2 else 3

    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text(
            text = "Write down these 24 words in order. If you lose your passphrase, this is the only way to recover your files.",
            style = typo().bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            words.chunked(columns).forEachIndexed { rowIdx, rowWords ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    rowWords.forEachIndexed { colIdx, word ->
                        val number = rowIdx * columns + colIdx + 1
                        Surface(
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerHighest,
                        ) {
                            Text(
                                text = "$number. $word",
                                style = typo().labelMedium,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                            )
                        }
                    }
                    repeat(columns - rowWords.size) {
                        Spacer(Modifier.weight(1f))
                    }
                }
            }
        }

        Button(
            onClick = { kitSaver.launch() },
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(14.dp),
        ) {
            Text("Save recovery kit (.txt)")
        }

        kitStatus?.let { status ->
            Text(
                text = status,
                style = typo().bodySmall,
                color =
                    if (status.startsWith("Recovery kit saved")) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.error
                    },
            )
        }

        OutlinedButton(
            onClick = {
                copyToClipboard("Streamify Vault Recovery Key", phrase)
                copied = true
            },
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(14.dp),
        ) {
            Icon(
                if (copied) SimpIcons.CheckCircle else SimpIcons.ContentCopy,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.size(8.dp))
            Text(if (copied) "Copied to clipboard" else "Copy 24-word recovery key")
        }

        Text(
            text = "Apps with clipboard access can read copied text. Prefer saving the recovery kit file.",
            style = typo().labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        Text(
            text = "Quick spot-check to confirm backup:",
            style = typo().labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            OutlinedTextField(
                value = wordA,
                onValueChange = { wordA = it },
                label = { Text("Word #${checkIdxA + 1}") },
                singleLine = true,
                modifier = Modifier.weight(1f),
            )
            OutlinedTextField(
                value = wordB,
                onValueChange = { wordB = it },
                label = { Text("Word #${checkIdxB + 1}") },
                singleLine = true,
                modifier = Modifier.weight(1f),
            )
        }

        Button(
            onClick = { onVerify(checkIdxA, wordA, checkIdxB, wordB) },
            enabled = wordA.isNotBlank() && wordB.isNotBlank(),
            modifier = Modifier.fillMaxWidth().height(48.dp),
            shape = RoundedCornerShape(16.dp),
        ) {
            Text("Verify & Enter Vault")
        }
    }
}

@Composable
private fun VaultUnlockCard(
    isBusy: Boolean,
    hasError: Boolean,
    hasDeviceCredential: Boolean,
    onBiometricUnlock: () -> Unit,
    onPassphraseUnlock: (String) -> Unit,
    onRecoveryUnlock: (String) -> Unit,
) {
    // Plain remember (#642): secrets must not survive process death via saved state.
    var passphrase by remember { mutableStateOf("") }
    var showPassphrase by remember { mutableStateOf(false) }
    var recoveryInput by remember { mutableStateOf("") }
    var useRecoveryMode by remember { mutableStateOf(false) }

    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        if (hasDeviceCredential && !useRecoveryMode) {
            Button(
                onClick = onBiometricUnlock,
                enabled = !isBusy,
                modifier = Modifier.fillMaxWidth().height(48.dp),
                shape = RoundedCornerShape(16.dp),
            ) {
                Icon(SimpIcons.Memory, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.size(8.dp))
                Text("Unlock with Device Biometrics / PIN")
            }
        }

        if (!useRecoveryMode) {
            OutlinedTextField(
                value = passphrase,
                onValueChange = { passphrase = it },
                label = { Text("Vault Passphrase") },
                singleLine = true,
                isError = hasError,
                visualTransformation = if (showPassphrase) VisualTransformation.None else PasswordVisualTransformation(),
                trailingIcon = {
                    IconButton(onClick = { showPassphrase = !showPassphrase }) {
                        Icon(
                            imageVector = if (showPassphrase) SimpIcons.VisibilityOff else SimpIcons.Visibility,
                            contentDescription = if (showPassphrase) "Hide passphrase" else "Show passphrase",
                        )
                    }
                },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { onPassphraseUnlock(passphrase) }),
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedButton(
                onClick = { onPassphraseUnlock(passphrase) },
                enabled = !isBusy && passphrase.isNotBlank(),
                modifier = Modifier.fillMaxWidth().height(46.dp),
                shape = RoundedCornerShape(16.dp),
            ) {
                if (isBusy) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                } else {
                    Text("Unlock with Passphrase")
                }
            }
        } else {
            OutlinedTextField(
                value = recoveryInput,
                onValueChange = { recoveryInput = it },
                label = { Text("24-Word Recovery Key") },
                isError = hasError,
                minLines = 3,
                maxLines = 5,
                modifier = Modifier.fillMaxWidth(),
            )
            Button(
                onClick = { onRecoveryUnlock(recoveryInput) },
                enabled = !isBusy && recoveryInput.isNotBlank(),
                modifier = Modifier.fillMaxWidth().height(48.dp),
                shape = RoundedCornerShape(16.dp),
            ) {
                if (isBusy) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                } else {
                    Text("Recover & Unlock")
                }
            }
        }

        TextButton(
            onClick = { useRecoveryMode = !useRecoveryMode },
            modifier = Modifier.align(Alignment.CenterHorizontally),
        ) {
            Text(
                if (useRecoveryMode) "Use passphrase instead" else "Forgot passphrase? Use 24-word recovery key",
            )
        }
    }
}

private fun policyLabel(policy: VaultAutoLockPolicy): String =
    when (policy) {
        VaultAutoLockPolicy.IMMEDIATE -> "Immediate"
        VaultAutoLockPolicy.FIVE_MINUTES -> "5 min"
        VaultAutoLockPolicy.FIFTEEN_MINUTES -> "15 min"
        VaultAutoLockPolicy.UNTIL_APP_EXIT -> "Until exit"
    }