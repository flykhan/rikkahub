package me.rerere.rikkahub.ui.pages.setting

import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.model.SubagentKind
import me.rerere.rikkahub.data.model.SubagentSettings
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.theme.CustomColors
import org.koin.compose.koinInject
import java.io.File
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SubagentSettingsPage() {
    val settingsStore = koinInject<SettingsStore>()
    val settings by settingsStore.settingsFlow.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val subagent = settings.subagent
    var runs by remember { mutableStateOf<List<File>>(emptyList()) }
    var viewing by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        runs = runCatching {
            File(context.filesDir, "subagent_runs")
                .listFiles()
                ?.sortedByDescending { it.lastModified() }
                ?.take(20)
                .orEmpty()
        }.getOrDefault(emptyList())
    }

    fun update(block: (SubagentSettings) -> SubagentSettings) {
        scope.launch {
            settingsStore.update { it.copy(subagent = block(it.subagent)) }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.subagent_page_title)) },
                navigationIcon = { BackButton() },
                colors = CustomColors.topBarColors,
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Card(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.subagent_enabled),
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Text(
                            text = stringResource(R.string.subagent_enabled_desc),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = subagent.enabled,
                        onCheckedChange = { enabled -> update { it.copy(enabled = enabled) } },
                    )
                }
            }

            Card(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.subagent_sandbox_only),
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Text(
                            text = stringResource(R.string.subagent_sandbox_only_desc),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = subagent.sandboxOnly,
                        onCheckedChange = { value -> update { it.copy(sandboxOnly = value) } },
                    )
                }
            }

            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = stringResource(R.string.subagent_concurrency, subagent.maxConcurrency),
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Slider(
                        value = subagent.maxConcurrency.toFloat(),
                        onValueChange = { value ->
                            update { it.copy(maxConcurrency = value.roundToInt().coerceIn(1, 8)) }
                        },
                        valueRange = 1f..8f,
                        steps = 6,
                    )
                }
            }

            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = stringResource(R.string.subagent_turn_limit, subagent.hardTurnLimit),
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Slider(
                        value = subagent.hardTurnLimit.toFloat(),
                        onValueChange = { value ->
                            update { it.copy(hardTurnLimit = value.roundToInt().coerceIn(5, 60)) }
                        },
                        valueRange = 5f..60f,
                        steps = 54,
                    )
                    Text(
                        text = stringResource(R.string.subagent_turn_limit_desc),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = stringResource(R.string.subagent_runs_title, runs.size),
                        style = MaterialTheme.typography.titleMedium,
                    )
                    if (runs.isEmpty()) {
                        Text(
                            text = stringResource(R.string.subagent_runs_empty),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else {
                        runs.forEach { file ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        viewing = runCatching { file.readText().take(20_000) }.getOrDefault("读取失败")
                                    }
                                    .padding(vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = file.nameWithoutExtension.take(8),
                                    style = MaterialTheme.typography.bodySmall,
                                    modifier = Modifier.weight(1f),
                                )
                                Text(
                                    text = "${file.length() / 1024} KB",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }

            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = stringResource(R.string.subagent_default_kind),
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        SubagentKind.entries.forEach { kind ->
                            FilterChip(
                                selected = subagent.defaultKind == kind,
                                onClick = { update { it.copy(defaultKind = kind) } },
                                label = { Text(kindLabel(kind)) },
                            )
                        }
                    }
                    Text(
                        text = stringResource(R.string.subagent_kind_desc),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }

    viewing?.let { content ->
        AlertDialog(
            onDismissRequest = { viewing = null },
            title = { Text(stringResource(R.string.subagent_runs_view)) },
            text = {
                Text(
                    text = content,
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 40,
                )
            },
            confirmButton = {
                TextButton(onClick = { viewing = null }) {
                    Text(stringResource(R.string.common_cancel))
                }
            },
        )
    }
}

@Composable
private fun kindLabel(kind: SubagentKind): String = when (kind) {
    SubagentKind.EXPLORE -> stringResource(R.string.subagent_kind_explore)
    SubagentKind.PLAN -> stringResource(R.string.subagent_kind_plan)
    SubagentKind.WORKER -> stringResource(R.string.subagent_kind_worker)
    SubagentKind.GENERAL -> stringResource(R.string.subagent_kind_general)
}