package io.github.csharphuang2024.bgeargaandroid.ui

import android.graphics.Bitmap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.csharphuang2024.bgeargaandroid.data.ChatMessage
import io.github.csharphuang2024.bgeargaandroid.data.DocumentKind
import io.github.csharphuang2024.bgeargaandroid.data.DocumentRecord
import io.github.csharphuang2024.bgeargaandroid.data.SearchResult
import io.github.csharphuang2024.bgeargaandroid.data.formatDistance
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun AskScreen(controller: AppController, scope: CoroutineScope) {
    var question by rememberSaveable { mutableStateOf("") }
    var showHistory by rememberSaveable { mutableStateOf(false) }
    val listState = rememberLazyListState()
    val modelPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch { controller.importModel(uri) }
    }
    LaunchedEffect(controller.messages.size) {
        if (controller.messages.isNotEmpty()) listState.animateScrollToItem(controller.messages.lastIndex)
    }

    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FilterChip(
                selected = controller.answerMode == AnswerMode.RETRIEVAL,
                onClick = { controller.chooseAnswerMode(AnswerMode.RETRIEVAL) },
                label = { Text("仅检索") },
            )
            Spacer(Modifier.width(6.dp))
            FilterChip(
                selected = controller.answerMode == AnswerMode.LOCAL,
                onClick = { controller.chooseAnswerMode(AnswerMode.LOCAL) },
                label = { Text("本地模型") },
            )
            Spacer(Modifier.width(6.dp))
            FilterChip(
                selected = controller.answerMode == AnswerMode.OLLAMA,
                onClick = { controller.chooseAnswerMode(AnswerMode.OLLAMA) },
                enabled = controller.ollamaConfigured,
                label = { Text("Ollama") },
            )
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                when (controller.answerMode) {
                    AnswerMode.RETRIEVAL -> "检索式问答（不调用生成模型）"
                    AnswerMode.LOCAL -> "本地生成：${controller.selectedModel?.displayName ?: "未选择模型"}"
                    AnswerMode.OLLAMA -> "Ollama：${controller.ollamaModel}"
                },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = { controller.newConversation() }) { Text("新建对话") }
            TextButton(onClick = { showHistory = true }) { Text("历史") }
        }

        if (controller.selectedModel == null || !controller.llamaAvailable) {
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 4.dp),
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text("本地生成模型未就绪", style = MaterialTheme.typography.titleSmall)
                    Text(
                        if (!controller.llamaAvailable) {
                            "当前 APK 的 llama.cpp 原生库不可用（仅支持 arm64-v8a）。"
                        } else {
                            "下载默认模型 Qwen2.5-0.5B（约 469 MB，不会自动下载），或导入手机里的 .gguf。"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (controller.llamaAvailable) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = { scope.launch { controller.downloadBuiltinModel() } },
                                enabled = !controller.modelDownloading,
                            ) { Text(if (controller.modelDownloading) "下载中…" else "下载默认模型") }
                            OutlinedButton(
                                onClick = { modelPicker.launch(arrayOf("*/*")) },
                                enabled = !controller.modelDownloading && !controller.modelImporting,
                            ) { Text("导入 .gguf") }
                        }
                        if (controller.modelDownloading) {
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                            Text(
                                "${(controller.modelProgress * 100).toInt()}% · ${controller.modelStatus}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }

        LazyColumn(
            state = listState,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (controller.messages.isEmpty() && !controller.generating) {
                item {
                    Text(
                        "输入问题：BGE 检索资料，本地小模型生成回答；图片/视频/文档会以附件卡片返回，可直接打开、播放或分享。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            items(controller.messages.size) { index ->
                MessageItem(controller, controller.messages[index])
            }
        }

        if (controller.generating) {
            StreamingBubble(
                controller = controller,
                onStop = { controller.stopGeneration() },
            )
        }

        if (controller.status.isNotEmpty()) {
            Text(
                controller.status,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(horizontal = 12.dp),
            )
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.Bottom,
        ) {
            OutlinedTextField(
                value = question,
                onValueChange = { question = it },
                modifier = Modifier.weight(1f),
                placeholder = { Text("例如：年假怎么申请？") },
                maxLines = 3,
            )
            Spacer(Modifier.width(8.dp))
            Button(
                onClick = {
                    if (controller.generating) {
                        controller.stopGeneration()
                    } else {
                        val asked = question
                        question = ""
                        scope.launch { controller.ask(asked) }
                    }
                },
                enabled = controller.ready && (controller.generating || (!controller.busy && question.isNotBlank())),
            ) { Text(if (controller.generating) "停止" else "提问") }
        }
    }

    if (showHistory) {
        HistoryDialog(controller, scope, onDismiss = { showHistory = false })
    }
}

@Composable
private fun StreamingBubble(controller: AppController, onStop: () -> Unit) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "本地生成中 · ${controller.selectedModel?.displayName.orEmpty()}",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = onStop) { Text("停止") }
            }
            Text(
                controller.generatingQuestion.orEmpty(),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = controller.streamingAnswer?.takeIf { it.isNotEmpty() } ?: "正在加载模型并生成…",
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier
                    .heightIn(max = 180.dp)
                    .verticalScroll(rememberScrollState()),
            )
        }
    }
}

@Composable
private fun MessageItem(controller: AppController, message: ChatMessage) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
        ) {
            Surface(
                color = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
                shape = MaterialTheme.shapes.large,
            ) {
                Text(
                    message.question,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }

        if (message.answer != null) {
            Card {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text("回答", style = MaterialTheme.typography.titleSmall)
                    Text(message.answer, style = MaterialTheme.typography.bodyMedium)
                }
            }
        }

        if (message.error != null) {
            Text(
                message.error,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }

        if (message.results.isNotEmpty()) {
            Text(
                if (message.answer == null) "检索结果" else "参考资料",
                style = MaterialTheme.typography.labelLarge,
            )
            message.results.forEach { result -> ResultCard(controller, result) }
        } else if (message.error == null && message.answer == null) {
            Text(
                "知识库里没有可用的资料，请先导入文档。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun ResultCard(controller: AppController, result: SearchResult) {
    var expanded by remember(result) { mutableStateOf(false) }
    val document = controller.documentFor(result.documentId)
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    result.source,
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    "距离 ${formatDistance(result.distance)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text(
                "块 ${result.chunkIndex}" + if (document != null) " · ${document.kind.label}" else "",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                result.text,
                style = MaterialTheme.typography.bodySmall,
                maxLines = if (expanded) Int.MAX_VALUE else 4,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.clickable { expanded = !expanded },
            )
            if (document != null) {
                AttachmentRow(controller, document)
            }
        }
    }
}

@Composable
private fun AttachmentRow(controller: AppController, document: DocumentRecord) {
    if (document.kind == DocumentKind.IMAGE) {
        var bitmap by remember(document.id) { mutableStateOf<Bitmap?>(null) }
        LaunchedEffect(document.id) {
            bitmap = withContext(Dispatchers.IO) {
                decodeSampledBitmap(document.file()?.absolutePath, 720)
            }
        }
        val image = bitmap
        if (image != null) {
            Image(
                bitmap = image.asImageBitmap(),
                contentDescription = document.displayName,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 220.dp),
                contentScale = ContentScale.Fit,
            )
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        KindBadge(document.kind)
        Spacer(Modifier.width(8.dp))
        Text(
            document.displayName,
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.labelSmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        TextButton(onClick = { controller.openOriginal(document.id) }) {
            Text(
                if (document.kind == DocumentKind.VIDEO || document.kind == DocumentKind.AUDIO) "播放" else "打开",
            )
        }
        TextButton(onClick = { controller.shareOriginal(document.id) }) { Text("分享") }
    }
}

@Composable
private fun HistoryDialog(controller: AppController, scope: CoroutineScope, onDismiss: () -> Unit) {
    val formatter = remember { SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("对话历史") },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 420.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                if (controller.conversations.isEmpty()) {
                    Text("还没有历史对话", style = MaterialTheme.typography.bodySmall)
                }
                controller.conversations.forEach { conversation ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                scope.launch {
                                    controller.openConversation(conversation.id)
                                    onDismiss()
                                }
                            }
                            .padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                conversation.title,
                                style = MaterialTheme.typography.bodyMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                "${conversation.messageCount} 条 · ${formatter.format(Date(conversation.updatedAt))}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        TextButton(
                            onClick = {
                                scope.launch { controller.deleteConversation(conversation.id) }
                            },
                        ) { Text("删除") }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("关闭") } },
    )
}
