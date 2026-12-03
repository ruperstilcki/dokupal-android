package com.example.dokuflow.ui.tools.pdf

import android.app.Application
import android.net.Uri
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.LockOpen
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.dokuflow.R
import com.example.dokuflow.data.SavedFile
import com.example.dokuflow.pdf.PdfToolbox
import com.example.dokuflow.pdf.ToolError
import com.example.dokuflow.ui.tools.common.SourceToolScaffold
import com.example.dokuflow.ui.tools.common.SourceToolViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

data class PasswordState(
    val password: String = "",
    val confirm: String = "",
    val allowPrinting: Boolean = true,
    val allowCopying: Boolean = false,
) {
    val tooShort: Boolean get() = password.length < MIN_PASSWORD
    val mismatch: Boolean get() = confirm.isNotEmpty() && confirm != password

    companion object {
        const val MIN_PASSWORD = 4
    }
}

/** Adds a password ([unlock] = false) or removes it ([unlock] = true). */
class PasswordViewModel(
    context: Application,
    uri: Uri,
    documentName: String,
    val unlock: Boolean,
    private val toolbox: PdfToolbox,
) : SourceToolViewModel(context, uri, documentName) {

    private val _state = MutableStateFlow(PasswordState())
    val state: StateFlow<PasswordState> = _state.asStateFlow()

    fun update(transform: (PasswordState) -> PasswordState) = _state.update(transform)

    fun run() {
        val s = _state.value
        if (!unlock && (s.tooShort || s.password != s.confirm)) return
        runTool {
            if (unlock) {
                listOf(toolbox.unlock(uri, s.password, context.getString(R.string.unlocked_output_name, baseName)))
            } else {
                listOf(
                    toolbox.protect(
                        uri, s.password, s.allowPrinting, s.allowCopying,
                        context.getString(R.string.protected_output_name, baseName),
                    ),
                )
            }
        }
    }
}

@Composable
fun PasswordScreen(
    viewModel: PasswordViewModel,
    documentName: String,
    onBack: () -> Unit,
    onOpenResult: (SavedFile) -> Unit,
) {
    val source by viewModel.source.collectAsStateWithLifecycle()
    val state by viewModel.state.collectAsStateWithLifecycle()
    val status by viewModel.status.collectAsStateWithLifecycle()
    val unlock = viewModel.unlock
    val isProtected = source.error == ToolError.PASSWORD_PROTECTED
    var visible by rememberSaveable { mutableStateOf(false) }

    val ready = if (unlock) {
        source.pageCount != null || isProtected
    } else {
        source.pageCount != null && !state.tooShort && state.confirm == state.password
    }

    SourceToolScaffold(
        title = stringResource(if (unlock) R.string.tool_unlock_title else R.string.tool_protect_title),
        documentName = documentName,
        source = source,
        status = status,
        buttonText = stringResource(if (unlock) R.string.unlock_button else R.string.protect_button),
        buttonIcon = if (unlock) Icons.Outlined.LockOpen else Icons.Outlined.Lock,
        buttonEnabled = ready,
        onRun = viewModel::run,
        onBack = onBack,
        onDismissStatus = viewModel::dismissStatus,
        onOpenResult = onOpenResult,
        // Being password protected is the expected state for "Remove password", not an error.
        sourceNote = if (unlock && isProtected) stringResource(R.string.source_password_protected) else null,
    ) {
        val transformation = if (visible) VisualTransformation.None else PasswordVisualTransformation()
        val toggle: @Composable () -> Unit = {
            IconButton(onClick = { visible = !visible }) {
                Icon(
                    if (visible) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                    contentDescription = stringResource(if (visible) R.string.password_hide else R.string.password_show),
                )
            }
        }
        OutlinedTextField(
            value = state.password,
            onValueChange = { text -> viewModel.update { it.copy(password = text.take(MAX_PASSWORD)) } },
            label = { Text(stringResource(if (unlock) R.string.unlock_password else R.string.protect_password)) },
            singleLine = true,
            visualTransformation = transformation,
            trailingIcon = toggle,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            supportingText = if (!unlock && state.password.isNotEmpty() && state.tooShort) {
                { Text(pluralStringResource(R.plurals.protect_too_short, PasswordState.MIN_PASSWORD, PasswordState.MIN_PASSWORD)) }
            } else {
                null
            },
            modifier = Modifier.fillMaxWidth(),
        )
        if (unlock) {
            Text(
                stringResource(R.string.unlock_note),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            OutlinedTextField(
                value = state.confirm,
                onValueChange = { text -> viewModel.update { it.copy(confirm = text.take(MAX_PASSWORD)) } },
                label = { Text(stringResource(R.string.protect_confirm)) },
                singleLine = true,
                visualTransformation = transformation,
                isError = state.mismatch,
                supportingText = if (state.mismatch) {
                    { Text(stringResource(R.string.protect_mismatch)) }
                } else {
                    null
                },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                modifier = Modifier.fillMaxWidth(),
            )
            SwitchRow(stringResource(R.string.protect_allow_print), state.allowPrinting) { on -> viewModel.update { it.copy(allowPrinting = on) } }
            SwitchRow(stringResource(R.string.protect_allow_copy), state.allowCopying) { on -> viewModel.update { it.copy(allowCopying = on) } }
            Text(
                stringResource(R.string.protect_note),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 8.dp),
            )
        }
    }
}

@Composable
private fun SwitchRow(text: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    ListItem(
        modifier = Modifier.toggleable(value = checked, onValueChange = onChange, role = Role.Switch),
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        headlineContent = { Text(text) },
        trailingContent = { Switch(checked = checked, onCheckedChange = null) },
    )
}

private const val MAX_PASSWORD = 128
