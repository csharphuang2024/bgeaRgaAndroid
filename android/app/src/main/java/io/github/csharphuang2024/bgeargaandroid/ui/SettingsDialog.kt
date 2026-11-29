package io.github.csharphuang2024.bgeargaandroid.ui

import android.content.ClipData
import android.content.Intent
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.csharphuang2024.bgeargaandroid.data.OllamaClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun SettingsDialog(controller: AppController, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var url by remember { mutableStateOf(controller.ollamaUrl) }
    var model by remember { mutableStateOf(controller.ollamaModel) }
    var testStatus by remember { mutableStateOf("") }
    var testing by remember { mutableStateOf(false) }
    var mcpEnabled by remember { mutableStateOf(controller.mcpEnabled) }
    var mcpLan by remember { mutableStateOf(controller.mcpLan) }
    var mcpPort by remember { mutableStateOf(controller.mcpPort.toString()) }
    var token by remember { mutableStateOf(controller.mcpToken) }
    val modelPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch { controller.importModel(uri) }
    }

    LaunchedEffect(Unit) {
        while (true) {
            controller.refreshMcpStatus()
            delay(2000)
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("设置") },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 480.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                // ---------------- 本地生成模型 ----------------
                Text("本地生成模型（离线，不需要电脑）", style = MaterialTheme.typography.titleSmall)
                Text(
                    "在手机 CPU 上直接运行 GGUF 模型：默认模型可一键下载，也可以导入任意 .gguf 并切换到它。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (controller.modelDownloading) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    Text(
                        "${(controller.modelProgress * 100).toInt()}% · ${controller.modelStatus}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else if (controller.modelStatus.isNotEmpty()) {
                    Text(
                        controller.modelStatus,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (controller.models.isEmpty()) {
                    Text(
                        "还没有本地模型。点击下方「下载默认模型」，或导入手机里的 .gguf 文件。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    controller.models.forEach { item ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(
                                selected = item.id == controller.selectedModelId,
                                onClick = { scope.launch { controller.selectModel(item.id) } },
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    item.displayName,
                                    style = MaterialTheme.typography.bodySmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    "${item.sizeMb} MB" + if (item.builtin) " · 默认模型" else " · 导入",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            TextButton(
                                onClick = { scope.launch { controller.deleteModel(item.id) } },
                                enabled = !controller.busy,
                            ) { Text("删除") }
                        }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = { scope.launch { controller.downloadBuiltinModel() } },
                        enabled = !controller.modelDownloading && !controller.busy,
                    ) { Text(if (controller.modelDownloading) "下载中…" else "下载默认模型") }
                    OutlinedButton(
                        onClick = { modelPicker.launch(arrayOf("*/*")) },
                        enabled = !controller.modelImporting && !controller.busy,
                    ) { Text("导入 .gguf") }
                }
                Text(
                    "llama.cpp：${controller.llamaVersion} · 当前：${controller.selectedModel?.displayName ?: "未选择"}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                // ---------------- MCP ----------------
                HorizontalDivider()
                Text("MCP 服务（知识库自动化）", style = MaterialTheme.typography.titleSmall)
                Text(
                    "其他应用/电脑可通过 HTTP JSON-RPC（MCP）调用：检索、导入、删除、重命名、列表、统计。" +
                        "默认只监听 127.0.0.1；勾选局域网后监听 0.0.0.0，必须带 Token。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("启用 MCP", modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                    Switch(checked = mcpEnabled, onCheckedChange = { mcpEnabled = it })
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("允许局域网访问", modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                    Switch(checked = mcpLan, onCheckedChange = { mcpLan = it })
                }
                OutlinedTextField(
                    value = mcpPort,
                    onValueChange = { mcpPort = it },
                    label = { Text("端口（默认 8765）") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = token,
                    onValueChange = { token = it },
                    label = { Text("访问 Token（Authorization: Bearer …）") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = {
                            val port = mcpPort.toIntOrNull() ?: 8765
                            scope.launch { controller.restartMcp(mcpEnabled, mcpLan, port) }
                        },
                    ) { Text("应用 / 重启 MCP") }
                    OutlinedButton(onClick = { copyToClipboard(context, controller.mcpToken) }) { Text("复制 Token") }
                    OutlinedButton(
                        onClick = {
                            token = controller.resetMcpToken()
                        },
                    ) { Text("重置 Token") }
                }
                Text(
                    "状态：${controller.mcpStatus}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = {
                        runCatching {
                            context.startActivity(
                                Intent(
                                    Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                                    Uri.parse("package:" + context.packageName),
                                ),
                            )
                        }
                    }) { Text("电池优化白名单") }
                    Text(
                        "后台被系统冻结会导致 MCP 暂时不可用；建议加入白名单并允许自启动。",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                }

                // ---------------- Ollama ----------------
                HorizontalDivider()
                Text("Ollama（可选，外部服务）", style = MaterialTheme.typography.titleSmall)
                Text(
                    "局域网里有 Ollama 时可以额外使用；不填则完全离线。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = url,
                    onValueChange = { url = it },
                    label = { Text("服务地址") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = model,
                    onValueChange = { model = it },
                    label = { Text("模型名（如 qwen2.5:3b）") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedButton(
                        onClick = {
                            scope.launch {
                                testing = true
                                testStatus = ""
                                try {
                                    val models = withContext(Dispatchers.IO) { OllamaClient.listModels(url) }
                                    testStatus = if (models.isEmpty()) "连接成功，但没有模型"
                                    else "可用模型：" + models.joinToString("、")
                                } catch (t: Throwable) {
                                    testStatus = "连接失败：${t.message ?: t.javaClass.simpleName}"
                                } finally {
                                    testing = false
                                }
                            }
                        },
                        enabled = !testing,
                    ) { Text(if (testing) "测试中…" else "测试连接") }
                }
                if (testStatus.isNotEmpty()) {
                    Text(
                        testStatus,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                // ---------------- 本地信息 ----------------
                HorizontalDivider()
                Text("本地信息", style = MaterialTheme.typography.titleSmall)
                InfoLine("嵌入模型", controller.embeddingInfo)
                InfoLine("向量库", controller.storeInfo)
                InfoLine("生成引擎", "llama.cpp ${controller.llamaVersion}")
                InfoLine("数据库", controller.databasePath)
                InfoLine("分块", "300 字符 / 50 重叠 · 单文档最多 500 块")
                InfoLine("检索", "Top-3 · 归一化 L2")
            }
        },
        confirmButton = {
            TextButton(onClick = {
                controller.saveOllamaConfig(url, model)
                val port = mcpPort.toIntOrNull() ?: 8765
                scope.launch { controller.restartMcp(mcpEnabled, mcpLan, port) }
                onDismiss()
            }) { Text("保存") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("关闭") } },
    )
}

private fun copyToClipboard(context: Context, text: String) {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    clipboard.setPrimaryClip(ClipData.newPlainText("MCP token", text))
}
