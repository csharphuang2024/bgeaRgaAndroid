package io.github.csharphuang2024.bgeargaandroid.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.csharphuang2024.bgeargaandroid.data.OllamaClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun SettingsDialog(controller: AppController, onDismiss: () -> Unit) {
    var url by remember { mutableStateOf(controller.ollamaUrl) }
    var model by remember { mutableStateOf(controller.ollamaModel) }
    var testStatus by remember { mutableStateOf("") }
    var testing by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("设置") },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 420.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text("可选的 Ollama 生成式问答", style = MaterialTheme.typography.titleSmall)
                Text(
                    "不填模型名时完全离线，只返回检索到的原文。手机一般没有本机 Ollama，可填局域网地址。",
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
                                    val models = withContext(Dispatchers.IO) {
                                        OllamaClient.listModels(url)
                                    }
                                    testStatus = if (models.isEmpty()) {
                                        "连接成功，但服务里没有模型"
                                    } else {
                                        "可用模型：" + models.joinToString("、")
                                    }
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
                HorizontalDivider()
                Text("本地信息", style = MaterialTheme.typography.titleSmall)
                InfoLine("嵌入模型", controller.embeddingInfo)
                InfoLine("向量库", controller.storeInfo)
                InfoLine("数据库", controller.databasePath)
                InfoLine("分块", "300 字符 / 50 重叠")
                InfoLine("检索", "Top-3 · 归一化 L2")
                Text(
                    "提示：测试与生成会把问题及检索到的资料发送到上面填写的地址。",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = {
                controller.saveOllamaConfig(url, model)
                onDismiss()
            }) { Text("保存") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
    )
}
