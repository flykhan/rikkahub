package me.rerere.rikkahub.desktop

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.ProviderSetting
import me.rerere.rikkahub.data.datastore.Settings
import kotlin.uuid.Uuid

/**
 * 设置屏（P4.5）。
 *
 * 只覆盖"让桌面端能真正发消息"所必需的三件事：提供商、模型、默认模型。
 * 没有照搬安卓那三个页面（provider 740 行 / detail 1654 行 / theme 733 行）——那些绑 ViewModel、
 * Koin、导航和 i18n，属于 P7 原地搬的范围。
 */
@Composable
internal fun SettingsPane(data: DesktopData) {
    val scope = rememberCoroutineScope()
    var settings by remember { mutableStateOf<Settings?>(null) }
    var editingId by remember { mutableStateOf<Uuid?>(null) }
    var saveError by remember { mutableStateOf<String?>(null) }
    var savedHint by remember { mutableStateOf<String?>(null) }
    var showBuiltIn by remember { mutableStateOf(false) }

    suspend fun persist(next: Settings) {
        runCatching { data.saveSettings(next) }
            .onSuccess {
                settings = next
                savedHint = "已保存"
                saveError = null
            }
            .onFailure { saveError = it.message ?: it.toString() }
    }

    LaunchedEffect(Unit) { settings = data.currentSettings() }

    val current = settings
    if (current == null) {
        Text("读取设置…", modifier = Modifier.padding(24.dp))
        return
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("设置", style = MaterialTheme.typography.headlineSmall)
        Text(
            "桌面端目前只做「能发消息」所必需的部分。API Key 存在本地 datastore 里，" +
                "和手机一样是明文 Preferences——备份时请自己注意。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        HorizontalDivider()

        Text("默认聊天模型", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        val models = current.providers.flatMap { provider -> provider.models.map { provider to it } }
        if (models.isEmpty()) {
            Text(
                "还没有模型——先在上面的提供商里点「编辑」，加一个模型 ID。",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            models.forEach { (provider, model) ->
                val selected = current.chatModelId == model.id
                Row(verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(
                        selected = selected,
                        onClick = {
                            val next = current.copy(
                                chatModelId = model.id,
                                // 助手各自也存一份模型；不同步的话，多助手场景下点发送还会用旧模型
                                assistants = current.assistants.map { it.copy(chatModelId = model.id) },
                            )
                            scope.launch { persist(next) }
                        },
                    )
                    Text(
                        text = "${provider.name} · ${model.displayName.ifBlank { model.modelId }}",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    if (model.displayName.isNotBlank() && model.displayName != model.modelId) {
                        Spacer(Modifier.width(6.dp))
                        Text(
                            model.modelId,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }

        HorizontalDivider()

        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("提供商", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.width(12.dp))
            Text(
                "${current.providers.size} 个",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        // 一张卡片至少得"有点东西"才展开：配了 Key，或者加了模型。
        // 剩下那些只有默认 baseUrl 的模板（内置的和推荐的都有）收进折叠区，否则一开屏就是二十几行。
        val configured = current.providers.filter { provider ->
            provider.models.isNotEmpty() || (provider as? ProviderSetting.ApiKey)?.apiKey?.isNotBlank() == true
        }
        val builtIns = current.providers.filterNot { it in configured }

        if (current.providers.isEmpty()) {
            Text(
                "还没有提供商。加一个，填上 API Key，再给它加个模型，上面就能选默认模型了。",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        configured.forEach { provider -> ProviderCard(provider, editingId, { editingId = it }, current, scope, ::persist) }

        if (builtIns.isNotEmpty()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "还有 ${builtIns.size} 个内置/推荐提供商没配置",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.width(8.dp))
                OutlinedButton(onClick = { showBuiltIn = !showBuiltIn }) {
                    Text(if (showBuiltIn) "收起" else "显示")
                }
            }
            if (showBuiltIn) {
                builtIns.forEach { provider ->
                    ProviderCard(provider, editingId, { editingId = it }, current, scope, ::persist)
                }
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(
                "OpenAI 兼容" to ProviderSetting.OpenAI(name = "OpenAI 兼容"),
                "Claude" to ProviderSetting.Claude(),
                "Google" to ProviderSetting.Google(name = "Google"),
            ).forEach { (label, template) ->
                OutlinedButton(onClick = {
                    val created = template.copyProvider(builtIn = false)
                    val next = current.copy(providers = current.providers + created)
                    scope.launch { persist(next) }
                    editingId = created.id
                }) { Text("+ $label") }
            }
        }

        if (savedHint != null || saveError != null) {
            Text(
                text = saveError?.let { "保存失败：$it" } ?: savedHint.orEmpty(),
                style = MaterialTheme.typography.bodySmall,
                color = if (saveError != null) MaterialTheme.colorScheme.error
                else MaterialTheme.colorScheme.primary,
            )
        }
    }
}

/** 一个提供商卡片：收起时一行状态，「编辑」展开表单。 */
@Composable
private fun ProviderCard(
    provider: ProviderSetting,
    editingId: Uuid?,
    onEditingChange: (Uuid?) -> Unit,
    current: Settings,
    scope: kotlinx.coroutines.CoroutineScope,
    persist: suspend (Settings) -> Unit,
) {
    ProviderRow(
        provider = provider,
        editing = editingId == provider.id,
        onEdit = { onEditingChange(if (editingId == provider.id) null else provider.id) },
        onCommit = { updated ->
            val next = current.copy(
                providers = current.providers.map { if (it.id == updated.id) updated else it }
            )
            scope.launch { persist(next) }
            onEditingChange(null)
        },
        onDelete = {
            val next = current.copy(providers = current.providers.filterNot { it.id == provider.id })
            scope.launch { persist(next) }
            if (editingId == provider.id) onEditingChange(null)
        },
    )
}

@Composable
private fun ProviderRow(
    provider: ProviderSetting,
    editing: Boolean,
    onEdit: () -> Unit,
    onCommit: (ProviderSetting) -> Unit,
    onDelete: () -> Unit,
) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(provider.name.ifBlank { "未命名提供商" }, style = MaterialTheme.typography.titleSmall)
                Spacer(Modifier.width(8.dp))
                Text(
                    text = providerSummary(provider),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.weight(1f))
                OutlinedButton(onClick = onEdit) { Text(if (editing) "收起" else "编辑") }
                Spacer(Modifier.width(8.dp))
                OutlinedButton(onClick = onDelete) { Text("删除") }
            }
            if (editing) {
                ProviderEditor(provider = provider, onCancel = onEdit, onCommit = onCommit)
            }
        }
    }
}

@Composable
private fun ProviderEditor(
    provider: ProviderSetting,
    onCancel: () -> Unit,
    onCommit: (ProviderSetting) -> Unit,
) {
    // 草稿按 provider.id 记忆：换一个提供商编辑，输入框不会带着上一条的内容。
    // 模型列表也先落在草稿上——加模型不该把刚填的 Key 丢掉，只有「保存」才落库。
    var draft by remember(provider.id) { mutableStateOf(provider) }
    var name by remember(provider.id) { mutableStateOf(provider.name) }
    var apiKey by remember(provider.id) { mutableStateOf((provider as? ProviderSetting.ApiKey)?.apiKey.orEmpty()) }
    var baseUrl by remember(provider.id) { mutableStateOf((provider as? ProviderSetting.ApiKey)?.baseUrl.orEmpty()) }
    var newModelId by remember(provider.id) { mutableStateOf("") }
    var newModelName by remember(provider.id) { mutableStateOf("") }

    val apiKeyProvider = provider as? ProviderSetting.ApiKey

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            value = name,
            onValueChange = { name = it },
            label = { Text("名称") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        if (apiKeyProvider != null) {
            OutlinedTextField(
                value = apiKey,
                onValueChange = { apiKey = it },
                label = { Text("API Key") },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = baseUrl,
                onValueChange = { baseUrl = it },
                label = { Text("Base URL") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        } else {
            Text(
                "这类提供商要账号登录拿 token，桌面端暂时不支持——请改用 OpenAI 兼容 / Claude / Google + API Key。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }

        Text("模型", style = MaterialTheme.typography.labelLarge)
        draft.models.forEach { model ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = model.displayName.ifBlank { model.modelId },
                    style = MaterialTheme.typography.bodyMedium,
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    model.modelId,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.weight(1f))
                OutlinedButton(onClick = { draft = draft.delModel(model) }) { Text("移除") }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = newModelId,
                onValueChange = { newModelId = it },
                label = { Text("模型 ID，如 gpt-4o") },
                singleLine = true,
                modifier = Modifier.weight(1f),
            )
            OutlinedTextField(
                value = newModelName,
                onValueChange = { newModelName = it },
                label = { Text("显示名（可空）") },
                singleLine = true,
                modifier = Modifier.weight(1f),
            )
            OutlinedButton(
                enabled = newModelId.isNotBlank(),
                onClick = {
                    draft = draft.addModel(
                        Model(modelId = newModelId.trim(), displayName = newModelName.trim())
                    )
                    newModelId = ""
                    newModelName = ""
                },
            ) { Text("添加") }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = {
                    val updated = if (apiKeyProvider != null) {
                        draft.withCredentials(name = name, apiKey = apiKey, baseUrl = baseUrl)
                    } else {
                        draft.copyProvider(name = name)
                    }
                    onCommit(updated)
                },
            ) { Text("保存") }
            OutlinedButton(onClick = onCancel) { Text("取消") }
        }
    }
}

/** 一行说清这个提供商的状态：类型 · Key 有没有 · 几个模型。 */
private fun providerSummary(provider: ProviderSetting): String {
    val keyState = when (val setting = provider as? ProviderSetting.ApiKey) {
        null -> "账号登录"
        else -> if (setting.apiKey.isBlank()) "未填 Key" else "Key 已配"
    }
    return "${providerTypeLabel(provider)} · $keyState · ${provider.models.size} 个模型"
}

private fun providerTypeLabel(provider: ProviderSetting): String = when (provider) {
    is ProviderSetting.OpenAI -> if (provider.useResponseApi) "OpenAI（Responses）" else "OpenAI 兼容"
    is ProviderSetting.Claude -> "Claude"
    is ProviderSetting.Google -> "Google"
    is ProviderSetting.Account -> "账号登录"
}

/** 改名字和凭据——类型不同，字段在各自的 data class 上，只能逐个 copy。 */
private fun ProviderSetting.withCredentials(name: String, apiKey: String, baseUrl: String): ProviderSetting =
    when (this) {
        is ProviderSetting.OpenAI -> copy(name = name, apiKey = apiKey, baseUrl = baseUrl)
        is ProviderSetting.Claude -> copy(name = name, apiKey = apiKey, baseUrl = baseUrl)
        is ProviderSetting.Google -> copy(name = name, apiKey = apiKey, baseUrl = baseUrl)
        is ProviderSetting.Account -> this
    }