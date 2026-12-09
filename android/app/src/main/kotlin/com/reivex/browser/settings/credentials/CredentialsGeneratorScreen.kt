package com.reivex.browser.settings.credentials

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Abc
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Numbers
import androidx.compose.material.icons.rounded.Straighten
import androidx.compose.material.icons.rounded.Tag
import androidx.compose.material.icons.rounded.TextFields
import androidx.compose.material.icons.rounded.VpnKey
import androidx.compose.material3.Icon
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.Spacer
import android.content.ClipData
import android.content.ClipDescription
import android.content.Context
import android.os.PersistableBundle
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.reivex.browser.settings.ReiVexSettingsStyle
import com.reivex.browser.settings.SettingsNavLayout
import com.reivex.browser.settings.SettingsSectionLabel
import com.reivex.browser.settings.SettingsToggleRow
import java.security.SecureRandom

internal enum class PasswordCharacterClass(
    val label: String,
    internal val characters: String,
) {
    LOWERCASE("Letras minúsculas", "abcdefghijklmnopqrstuvwxyz"),
    UPPERCASE("Letras maiúsculas", "ABCDEFGHIJKLMNOPQRSTUVWXYZ"),
    NUMBERS("Números", "0123456789"),
    SYMBOLS("Símbolos", "!@#$%^&*()-_=+[]{};:,.?/"),
}

internal object PasswordGenerator {
    const val MIN_LENGTH = 12
    const val MAX_LENGTH = 64

    fun generate(
        length: Int,
        classes: Set<PasswordCharacterClass>,
        random: SecureRandom = SecureRandom(),
    ): String {
        require(length in MIN_LENGTH..MAX_LENGTH) { "Escolha um tamanho entre $MIN_LENGTH e $MAX_LENGTH." }
        require(classes.isNotEmpty()) { "Selecione ao menos um tipo de caractere." }

        val selected = classes.toList()
        val alphabet = selected.joinToString(separator = "") { it.characters }
        val result = CharArray(length)

        selected.forEachIndexed { index, characterClass ->
            val chars = characterClass.characters
            result[index] = chars[random.nextInt(chars.length)]
        }
        for (index in selected.size until length) {
            result[index] = alphabet[random.nextInt(alphabet.length)]
        }

        // SecureRandom.nextInt(bound) uses rejection sampling; Fisher-Yates keeps the shuffle unbiased.
        for (index in result.lastIndex downTo 1) {
            val other = random.nextInt(index + 1)
            val value = result[index]
            result[index] = result[other]
            result[other] = value
        }
        return String(result)
    }
}

@Composable
internal fun CredentialsGeneratorScreen(onBack: () -> Unit) = ReiVexSettingsStyle {
    val context = LocalContext.current
    var lengthText by rememberSaveable { mutableStateOf("20") }
    var selectedClasses by remember { mutableStateOf(PasswordCharacterClass.entries.toSet()) }
    // Keep the generated secret out of saved instance state and persistent storage.
    var password by remember { mutableStateOf("") }
    var message by remember { mutableStateOf<String?>(null) }

    SettingsNavLayout("Gerador de senha", onBack) {
        SettingsSectionLabel("Tamanho")
        OutlinedTextField(
            value = lengthText,
            onValueChange = { input ->
                lengthText = input.filter(Char::isDigit).take(2)
                password = ""
                message = null
            },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp),
            label = { Text("Caracteres (${PasswordGenerator.MIN_LENGTH}–${PasswordGenerator.MAX_LENGTH})") },
            supportingText = { Text("Escolha o tamanho antes de gerar. Nenhuma senha é criada automaticamente.") },
            singleLine = true,
            leadingIcon = { Icon(Icons.Rounded.Straighten, contentDescription = null) },
        )

        SettingsSectionLabel("Tipos de caractere")
        PasswordCharacterClass.entries.forEach { characterClass ->
            val icon = when (characterClass) {
                PasswordCharacterClass.LOWERCASE -> Icons.Rounded.Abc
                PasswordCharacterClass.UPPERCASE -> Icons.Rounded.TextFields
                PasswordCharacterClass.NUMBERS -> Icons.Rounded.Numbers
                PasswordCharacterClass.SYMBOLS -> Icons.Rounded.Tag
            }
            SettingsToggleRow(characterClass.label, "", checked = characterClass in selectedClasses, icon = icon) { checked ->
                selectedClasses = if (checked) selectedClasses + characterClass else selectedClasses - characterClass
                password = ""
                message = null
            }
        }

        Button(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 16.dp),
            onClick = {
                val length = lengthText.toIntOrNull()
                if (length == null) {
                    password = ""
                    message = "Informe um tamanho entre ${PasswordGenerator.MIN_LENGTH} e ${PasswordGenerator.MAX_LENGTH}."
                } else {
                    runCatching { PasswordGenerator.generate(length, selectedClasses) }
                        .onSuccess {
                            password = it
                            message = null
                        }
                        .onFailure {
                            password = ""
                            message = it.message ?: "Não foi possível gerar a senha."
                        }
                }
            },
        ) {
            Icon(Icons.Rounded.VpnKey, contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Text("Gerar senha")
        }

        if (password.isNotEmpty()) {
            // No generic text-selection menu: every copy goes through the sensitive clipboard action.
            Text(
                password,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
                style = androidx.compose.material3.MaterialTheme.typography.titleLarge,
            )
            OutlinedButton(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp),
                onClick = {
                    message = runCatching {
                        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                        val clip = ClipData.newPlainText("Senha gerada", password)
                        // Official Android sensitive-clip marker; the constant is inlined for older supported APIs.
                        clip.description.extras = PersistableBundle().apply {
                            putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
                        }
                        clipboard.setPrimaryClip(clip)
                    }.fold(
                        onSuccess = { "Senha copiada. A área de transferência pode ser acessada por outros apps." },
                        onFailure = { "Não foi possível copiar a senha." },
                    )
                },
            ) {
                Icon(Icons.Rounded.ContentCopy, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text("Copiar senha")
            }
        }

        message?.let { Text(it, modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp)) }
    }
}
