package io.github.csharphuang2024.bgeargaandroid.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.csharphuang2024.bgeargaandroid.data.ChatMessage
import io.github.csharphuang2024.bgeargaandroid.data.SearchResult
import io.github.csharphuang2024.bgeargaandroid.data.formatDistance
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

@Composable
fun AskScreen(controller: AppController, scope: CoroutineScope) {
    var question by rememberSaveable { mutableStateOf("") }
    val listState = rememberLazyListState()
    LaunchedEffect(controller.messages.size) {
        if (controller.messages.isNotEmpty()) {
            listState.animateScrollToItem(controller.messages.lastIndex)
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("回答方式", style = MaterialTheme.typography.labelLarge)
            Spacer(Modifier.width(8.dp))
            FilterChip(
                selected = !controller.useOllama,
                onClick = { controller.useOllama = false },
                label = { Text("仅检索资料") },
            )
            Spacer(Modifier.width(8.dp))
            FilterChip(
                selected = controller.useOllama,
                onClick = { controller.useOllama = true },
                enabled = controller.ollamaConfigured,
                label = { Text("Ollama 生成") },
            )
        }
        if (!controller.ollamaConfigured) {
            Text(
                "未配置 Ollama 模型：默认只返回最相近的原文。可在「设置」里填写服务地址与模型名。",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 12.dp),
            )
        }

        LazyColumn(
            state = listState,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (controller.messages.isEmpty()) {
                item {
                    Text(
                        "输入问题，用 BGE 中文向量在本机检索最相近的原文片段。\n" +
                            "例如：年假怎么申请？ / 差旅报销有什么时限？",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            items(controller.messages.size) { index ->
                MessageItem(controller.messages[index])
            }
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
                    val asked = question
                    question = ""
                    scope.launch { controller.ask(asked) }
                },
                enabled = controller.ready && !controller.busy && question.isNotBlank(),
            ) { Text("提问") }
        }
    }
}

@Composable
private fun MessageItem(message: ChatMessage) {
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
                if (message.answer == null) "检索结果（未调用生成模型）" else "参考资料",
                style = MaterialTheme.typography.labelLarge,
            )
            message.results.forEach { result -> SourceCard(result) }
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
private fun SourceCard(result: SearchResult) {
    var expanded by remember(result) { mutableStateOf(false) }
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { expanded = !expanded },
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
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
                "块 ${result.chunkIndex}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                result.text,
                style = MaterialTheme.typography.bodySmall,
                maxLines = if (expanded) Int.MAX_VALUE else 3,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                if (expanded) "收起原文" else "展开原文",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
            )
        }
    }
}
