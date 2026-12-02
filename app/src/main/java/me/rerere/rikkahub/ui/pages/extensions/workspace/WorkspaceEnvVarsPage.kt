package me.rerere.rikkahub.ui.pages.extensions.workspace

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.model.WorkspaceEnvVar
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.theme.CustomColors
import org.koin.compose.koinInject

/**
 * 工作区全局环境变量。
 *
 * 结构对齐 Kelivo 的 EnvironmentVariablesPage：顶部隐私模式开关 + 变量列表 + 添加按钮。
 * 变量是全局一套，所有工作区共用，改完下一条命令生效。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WorkspaceEnvVarsPage() {
    val settingsStore = koinInject<SettingsStore>()
    val settings by settingsStore.settingsFlow.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var editing by remember { mutableStateOf<WorkspaceEnvVar?>(null) }
    var creating by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.workspace_env_title)) },
                navigationIcon = { BackButton() },
                colors = CustomColors.topBarColors,
            )
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                Card {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.workspace_env_privacy_title),
                                style = MaterialTheme.typography.titleMedium,
                            )
                            Text(
                                text = stringResource(R.string.workspace_env_privacy_desc),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(
                            checked = settings.workspaceEnvPrivacyMode,
                            onCheckedChange = { enabled ->
                                scope.launch {
                                    settingsStore.update { it.copy(workspaceEnvPrivacyMode = enabled) }
                                }
                            },
                        )
                    }
                }
            }

            item {
                Text(
                    text = stringResource(R.string.workspace_env_list_title),
                    style = MaterialTheme.typography.titleMedium,
                )
            }

            if (settings.workspaceEnvVars.isEmpty()) {
                item {
                    Text(
                        text = stringResource(R.string.workspace_env_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            items(settings.workspaceEnvVars, key = { it.name }) { variable ->
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    onClick = { editing = variable },
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text = variable.name,
                            style = MaterialTheme.typography.titleSmall,
                            fontFamily = FontFamily.Monospace,
                        )
                        Text(
                            text = if (settings.workspaceEnvPrivacyMode) {
                                WorkspaceEnvVar.MASKED_VALUE
                            } else {
                                variable.value
                            },
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (variable.note.isNotBlank()) {
                            Text(
                                text = variable.note,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }

            item {
                OutlinedButton(
                    onClick = { creating = true },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(stringResource(R.string.workspace_env_add))
                }
            }

            item {
                Text(
                    text = stringResource(R.string.workspace_env_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }

    val dialogTarget = editing
    if (creating || dialogTarget != null) {
        EnvVarEditorDialog(
            initial = dialogTarget,
            existing = settings.workspaceEnvVars,
            onDismiss = {
                creating = false
                editing = null
            },
            onDelete = { target ->
                scope.launch {
                    settingsStore.update { current ->
                        current.copy(
                            workspaceEnvVars = current.workspaceEnvVars.filterNot { it.name == target.name }
                        )
                    }
                }
                creating = false
                editing = null
            },
            onSave = { saved ->
                scope.launch {
                    settingsStore.update { current ->
                        val previousName = dialogTarget?.name
                        val next = if (previousName == null) {
                            current.workspaceEnvVars + saved
                        } else {
                            current.workspaceEnvVars.map { if (it.name == previousName) saved else it }
                        }
                        current.copy(workspaceEnvVars = next)
                    }
                }
                creating = false
                editing = null
            },
        )
    }
}

@Composable
private fun EnvVarEditorDialog(
    initial: WorkspaceEnvVar?,
    existing: List<WorkspaceEnvVar>,
    onDismiss: () -> Unit,
    onSave: (WorkspaceEnvVar) -> Unit,
    onDelete: (WorkspaceEnvVar) -> Unit,
) {
    var name by remember(initial) { mutableStateOf(initial?.name.orEmpty()) }
    var value by remember(initial) { mutableStateOf(initial?.value.orEmpty()) }
    var note by remember(initial) { mutableStateOf(initial?.note.orEmpty()) }
    var error by remember(initial) { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                stringResource(
                    if (initial == null) R.string.workspace_env_add else R.string.workspace_env_edit
                )
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text(stringResource(R.string.workspace_env_field_name)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = value,
                    onValueChange = { value = it },
                    label = { Text(stringResource(R.string.workspace_env_field_value)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = note,
                    onValueChange = { note = it },
                    label = { Text(stringResource(R.string.workspace_env_field_note)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                error?.let {
                    Text(text = it, color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                if (initial != null) {
                    TextButton(
                        onClick = { onDelete(initial) },
                    ) {
                        Text(
                            text = stringResource(R.string.workspace_env_delete),
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            TextButton(
                onClick = {
                    val problem = WorkspaceEnvVar.validate(
                        name = name,
                        value = value,
                        existing = existing,
                        previousName = initial?.name,
                    )
                    if (problem != null) {
                        error = problem
                    } else {
                        onSave(
                            WorkspaceEnvVar(
                                name = name.trim(),
                                value = value,
                                note = note.trim(),
                            )
                        )
                    }
                }
            ) {
                Text(stringResource(R.string.workspace_env_save))
            }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.workspace_env_cancel))
            }
        },
    )
}