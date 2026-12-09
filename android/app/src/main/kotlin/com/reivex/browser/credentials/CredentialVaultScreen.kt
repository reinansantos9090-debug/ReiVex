package com.reivex.browser.credentials

import com.reivex.browser.ui.components.VexAlertDialog
import com.reivex.browser.ui.components.VexSectionLabel
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.CancellationSignal
import android.app.KeyguardManager
import android.view.WindowManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import com.reivex.browser.settings.SettingsNavLayout
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private sealed interface CredentialVaultOutcome {
    data class Exists(val value: Boolean) : CredentialVaultOutcome
    data class Revealed(val secret: CredentialVaultPolicy.Secret?) : CredentialVaultOutcome
    data class Saved(val value: Boolean) : CredentialVaultOutcome
    data class Removed(val value: Boolean) : CredentialVaultOutcome
}

/**
 * Opened only from the normal browser's active-profile menu. The caller supplies the already
 * selected profile ID; this screen never enumerates or lets the user select profiles.
 */
@Composable
internal fun CredentialVaultScreen(
    profileId: String,
    currentPageUrl: String?,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val activity = remember(context) { context.findActivity() }
    val lifecycleOwner = activity as? LifecycleOwner
    val store = remember(context, profileId) { AndroidCredentialVault(context.applicationContext, profileId) }
    val scope = rememberCoroutineScope()
    var site by remember(profileId, currentPageUrl) {
        mutableStateOf(currentPageUrl?.let { CredentialVaultPolicy.normalizeHttpsOrigin(it) }.orEmpty())
    }
    var username by remember(profileId) { mutableStateOf("") }
    var password by remember(profileId) { mutableStateOf("") }
    var hasCredential by remember(profileId) { mutableStateOf(false) }
    var revealed by remember(profileId) { mutableStateOf<CredentialVaultPolicy.Secret?>(null) }
    var showPassword by remember(profileId) { mutableStateOf(false) }
    var confirmRemoval by remember(profileId) { mutableStateOf(false) }
    var message by remember(profileId) { mutableStateOf<String?>(null) }
    var busy by remember(profileId) { mutableStateOf(false) }
    var foreground by remember(profileId) {
        mutableStateOf(lifecycleOwner?.lifecycle?.currentState?.isAtLeast(Lifecycle.State.RESUMED) == true)
    }
    var pendingSignal by remember(profileId) { mutableStateOf<CancellationSignal?>(null) }
    var pendingJob by remember(profileId) { mutableStateOf<Job?>(null) }
    var pendingClear by remember(profileId) { mutableStateOf<(() -> Unit)?>(null) }

    val priorSecureFlag = remember(activity) {
        activity?.window?.attributes?.flags?.and(WindowManager.LayoutParams.FLAG_SECURE) != 0
    }
    val supported = Build.VERSION.SDK_INT >= 30 &&
        (context.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager)?.isDeviceSecure == true

    fun clearSensitive() {
        pendingClear?.invoke()
        pendingClear = null
        pendingSignal?.cancel()
        pendingSignal = null
        pendingJob?.cancel()
        pendingJob = null
        username = ""
        password = ""
        revealed = null
        showPassword = false
        busy = false
    }

    DisposableEffect(activity, lifecycleOwner, profileId) {
        activity?.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> foreground = true
                Lifecycle.Event.ON_PAUSE -> {
                    foreground = false
                    clearSensitive()
                }
                else -> Unit
            }
        }
        lifecycleOwner?.lifecycle?.addObserver(observer)
        onDispose {
            lifecycleOwner?.lifecycle?.removeObserver(observer)
            clearSensitive()
            if (activity != null && priorSecureFlag != true) {
                activity.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
            }
        }
    }

    fun runAuthenticated(
        action: (AndroidCredentialVault) -> CredentialVaultOutcome,
        onComplete: (CredentialVaultOutcome) -> Unit,
        onCancel: () -> Unit = {},
    ) {
        if (!supported || activity == null || !foreground) {
            onCancel()
            message = "Este aparelho não atende aos requisitos de autenticação segura."
            return
        }
        busy = true
        pendingClear = onCancel
        revealed = null
        showPassword = false
        message = null
        val requestedProfileId = profileId
        pendingJob = scope.launch {
            val ready = try {
                withContext(Dispatchers.IO) { store.ensureReady() }
                true
            } catch (cancelled: CancellationException) {
                onCancel()
                throw cancelled
            } catch (_: Exception) {
                false
            }
            if (!foreground || profileId != requestedProfileId) {
                onCancel()
                busy = false
                return@launch
            }
            if (!ready) {
                onCancel()
                busy = false
                message = "Não foi possível preparar o Keystore deste perfil."
                return@launch
            }
            val signal = CancellationSignal()
            pendingSignal = signal
            try {
                val prompt = BiometricPrompt.Builder(activity)
                    .setTitle("Acessar credenciais")
                    .setSubtitle("Confirme com a biometria ou o bloqueio de tela do Android")
                    .setAllowedAuthenticators(
                        android.hardware.biometrics.BiometricManager.Authenticators.BIOMETRIC_STRONG or
                            android.hardware.biometrics.BiometricManager.Authenticators.DEVICE_CREDENTIAL,
                    )
                    .build()
                prompt.authenticate(
                    signal,
                    activity.mainExecutor,
                    object : BiometricPrompt.AuthenticationCallback() {
                        override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                            pendingSignal = null
                            if (!foreground || profileId != requestedProfileId) {
                                onCancel()
                                busy = false
                                return
                            }
                            pendingJob = scope.launch {
                                try {
                                    val outcome = withContext(Dispatchers.IO) { action(store) }
                                    if (foreground && profileId == requestedProfileId) onComplete(outcome)
                                } catch (_: CancellationException) {
                                    onCancel()
                                } catch (_: Exception) {
                                    onCancel()
                                    if (foreground) message = "A operação segura não foi concluída."
                                } finally {
                                    busy = false
                                    pendingJob = null
                                }
                            }
                        }

                        override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                            pendingSignal = null
                            onCancel()
                            busy = false
                            if (foreground) message = "A autenticação foi cancelada ou não pôde ser concluída."
                        }
                    },
                )
            } catch (_: Exception) {
                pendingSignal = null
                onCancel()
                busy = false
                message = "O sistema não disponibilizou autenticação segura."
            }
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnClickOutside = false,
            securePolicy = SecureFlagPolicy.SecureOn,
        ),
    ) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            color = MaterialTheme.colorScheme.background,
            shape = MaterialTheme.shapes.extraLarge,
        ) {
            SettingsNavLayout("Credenciais do perfil atual", onBack = onDismiss) {
                Column(
                    Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        "Os registros ficam criptografados neste aparelho e vinculados ao perfil normal ativo e à origem HTTPS. O preenchimento automático ainda não está integrado.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    if (!supported) Text(
                        "Requer Android 11 ou mais recente e bloqueio de tela seguro. Sem esses requisitos, o cofre permanece indisponível.",
                        color = MaterialTheme.colorScheme.error,
                    )
                    VexSectionLabel("Site e perfil")
                    OutlinedTextField(
                        value = site,
                        onValueChange = {
                            site = it.take(CredentialVaultPolicy.MAX_FIELD_BYTES)
                            username = ""
                            password = ""
                            hasCredential = false
                            revealed = null
                            message = null
                        },
                        label = { Text("Endereço HTTPS") },
                        supportingText = { Text("A busca usa somente site e porta, sem o caminho.") },
                        singleLine = true,
                        enabled = supported && !busy,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Button(
                        onClick = {
                            val origin = CredentialVaultPolicy.normalizeHttpsOrigin(site)
                            if (origin == null) {
                                message = "Informe um endereço HTTPS válido."
                            } else {
                                username = ""
                                password = ""
                                runAuthenticated(
                                    action = { vault -> CredentialVaultOutcome.Exists(vault.contains(origin)) },
                                    onComplete = { outcome ->
                                        hasCredential = (outcome as? CredentialVaultOutcome.Exists)?.value == true
                                        revealed = null
                                        message = if (hasCredential) "Há um acesso salvo para esta origem."
                                            else "Nenhum acesso foi salvo para esta origem."
                                    },
                                )
                            }
                        },
                        enabled = supported && !busy,
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text(if (busy) "Aguardando autenticação…" else "Localizar acesso") }

                    if (hasCredential) {
                        Text("O acesso encontrado permanece oculto até você solicitar a visualização.")
                        OutlinedButton(
                            onClick = {
                                val origin = CredentialVaultPolicy.normalizeHttpsOrigin(site)
                                if (origin == null) {
                                    hasCredential = false
                                    message = "Informe novamente a origem HTTPS."
                                } else runAuthenticated(
                                    action = { vault -> CredentialVaultOutcome.Revealed(vault.reveal(origin)) },
                                    onComplete = { outcome ->
                                        revealed = (outcome as? CredentialVaultOutcome.Revealed)?.secret
                                        showPassword = false
                                        message = if (revealed == null) {
                                            hasCredential = false
                                            "O acesso não pôde ser aberto para esta origem."
                                        } else "Acesso aberto após autenticação do Android."
                                    },
                                )
                            },
                            enabled = supported && !busy,
                            modifier = Modifier.fillMaxWidth(),
                        ) { Text("Desbloquear usuário e senha") }
                        revealed?.let { secret ->
                            Text("Usuário: " + secret.username)
                            OutlinedTextField(
                                value = secret.password,
                                onValueChange = {},
                                readOnly = true,
                                label = { Text("Senha") },
                                visualTransformation = if (showPassword) VisualTransformation.None
                                    else PasswordVisualTransformation(),
                                modifier = Modifier.fillMaxWidth(),
                            )
                            TextButton(
                                onClick = {
                                    if (showPassword) {
                                        revealed = null
                                        showPassword = false
                                    } else showPassword = true
                                },
                                enabled = !busy,
                            ) { Text(if (showPassword) "Ocultar senha" else "Mostrar senha") }
                        }
                        OutlinedButton(
                            onClick = { confirmRemoval = true; revealed = null; showPassword = false },
                            enabled = supported && !busy,
                            modifier = Modifier.fillMaxWidth(),
                        ) { Text("Remover acesso salvo") }
                    } else {
                        VexSectionLabel("Salvar novo acesso")
                        OutlinedTextField(
                            value = username,
                            onValueChange = { username = it.take(CredentialVaultPolicy.MAX_FIELD_BYTES) },
                            label = { Text("Usuário") },
                            singleLine = true,
                            enabled = supported && !busy,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            value = password,
                            onValueChange = { password = it.take(CredentialVaultPolicy.MAX_FIELD_BYTES) },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                            label = { Text("Senha") },
                            singleLine = true,
                            visualTransformation = PasswordVisualTransformation(),
                            enabled = supported && !busy,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Button(
                            onClick = {
                                val origin = CredentialVaultPolicy.normalizeHttpsOrigin(site)
                                if (origin == null || username.isBlank() || password.isEmpty()) {
                                    message = "Informe origem HTTPS, usuário e senha."
                                } else {
                                    val pending = CredentialVaultPendingInput(username.toCharArray(), password.toCharArray())
                                    username = ""
                                    password = ""
                                    runAuthenticated(
                                        action = { vault ->
                                            val input = pending.claim() ?: throw CancellationException()
                                            try {
                                                CredentialVaultOutcome.Saved(
                                                    vault.save(origin, input.first, input.second),
                                                )
                                            } finally {
                                                input.first.fill('\u0000')
                                                input.second.fill('\u0000')
                                            }
                                        },
                                        onComplete = { outcome ->
                                            val saved = (outcome as? CredentialVaultOutcome.Saved)?.value == true
                                            hasCredential = saved
                                            message = if (saved) "Acesso salvo neste perfil."
                                                else "Já há um acesso para esta origem. Localize-o para remover antes de salvar outro."
                                        },
                                        onCancel = pending::clear,
                                    )
                                }
                            },
                            enabled = supported && !busy,
                            modifier = Modifier.fillMaxWidth(),
                        ) { Text(if (busy) "Aguardando autenticação…" else "Salvar acesso") }
                    }
                    message?.let { Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                }
            }
        }
    }

    if (confirmRemoval) {
        VexAlertDialog(
            onDismissRequest = { confirmRemoval = false },
            title = { Text("Remover este acesso?") },
            text = {
                Text("O registro criptografado para " +
                    (CredentialVaultPolicy.normalizeHttpsOrigin(site) ?: "esta origem") +
                    " será removido deste perfil. A senha não será exibida e a remoção não pode ser desfeita.")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmRemoval = false
                        val origin = CredentialVaultPolicy.normalizeHttpsOrigin(site)
                        if (origin == null) {
                            hasCredential = false
                            message = "Informe novamente a origem HTTPS."
                        } else runAuthenticated(
                            action = { vault -> CredentialVaultOutcome.Removed(vault.remove(origin)) },
                            onComplete = { outcome ->
                                val removed = (outcome as? CredentialVaultOutcome.Removed)?.value == true
                                hasCredential = !removed
                                revealed = null
                                showPassword = false
                                message = if (removed) "Acesso removido após confirmação."
                                    else "O acesso não foi removido."
                            },
                        )
                    },
                    enabled = supported && !busy,
                ) { Text("Confirmar remoção") }
            },
            dismissButton = {
                TextButton(onClick = { confirmRemoval = false }, enabled = !busy) { Text("Cancelar") }
            },
        )
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
