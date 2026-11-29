package io.github.csharphuang2024.bgeargaandroid.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.csharphuang2024.bgeargaandroid.data.DocumentRecord
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

@Composable
fun LibraryScreen(controller: AppController, scope: CoroutineScope) {
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) scope.launch { controller.importUris(uris) }
    }
    var showPaste by rememberSaveable { mutableStateOf(false) }
    var pendingDelete by remember { mutableStateOf<DocumentRecord?>(null) }
    var renaming by remember { mutableStateOf<DocumentRecord?>(null) }
    var query by rememberSaveable { mutableStateOf(controller.documentQuery) }
    val page = controller.documentsPage

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item {
            ScreenCard(
                title = "导入知识",
                subtitle = "支持 TXT / Markdown / PDF / Word / Excel / PPT / 图片 / 视频 / 音频；同名且内容哈希一致才覆盖，否则追加为新文档",
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { picker.launch(arrayOf("*/*")) }, enabled = controller.ready && !controller.busy) {
                        Text("选择文件")
                    }
                    OutlinedButton(onClick = { showPaste = true }, enabled = controller.ready && !controller.busy) {
                        Text("粘贴文本")
                    }
                }
                OutlinedButton(
                    onClick = { scope.launch { controller.importSample() } },
                    enabled = controller.ready && !controller.busy,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("导入示例文档（公司制度.md）") }
                if (controller.status.isNotEmpty()) {
                    Text(
                        controller.status,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        }

        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    modifier = Modifier.weight(1f),
                    placeholder = { Text("搜索文档名称") },
                    singleLine = true,
                )
                Spacer(Modifier.width(8.dp))
                Button(onClick = { scope.launch { controller.refreshDocuments(1, query) } }) { Text("搜索") }
            }
        }

        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("知识文档", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.width(8.dp))
                Text(
                    "共 ${page.total} 个 · 第 ${page.page}/${page.pageCount} 页",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        if (page.items.isEmpty()) {
            item {
                Text(
                    "还没有文档。可以导入示例，或从手机选择各种格式的文件。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            items(page.items, key = { it.id }) { document ->
                DocumentRow(
                    document = document,
                    onPreview = { scope.launch { controller.openPreview(document.id) } },
                    onOpen = { controller.openOriginal(document.id) },
                    onRename = { renaming = document },
                    onDelete = { pendingDelete = document },
                )
            }
        }

        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(
                    onClick = { scope.launch { controller.refreshDocuments(page.page - 1, controller.documentQuery) } },
                    enabled = page.hasPrev,
                ) { Text("上一页") }
                Text("${page.page} / ${page.pageCount}", style = MaterialTheme.typography.labelMedium)
                TextButton(
                    onClick = { scope.launch { controller.refreshDocuments(page.page + 1, controller.documentQuery) } },
                    enabled = page.hasNext,
                ) { Text("下一页") }
            }
        }

        item {
            Text(
                "数据库：${controller.databasePath}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }

    if (showPaste) {
        PasteDialog(
            onDismiss = { showPaste = false },
            onConfirm = { name, text ->
                showPaste = false
                scope.launch { controller.importPasted(name, text) }
            },
        )
    }

    renaming?.let { document ->
        RenameDialog(
            document = document,
            onDismiss = { renaming = null },
            onConfirm = { name ->
                renaming = null
                scope.launch { controller.renameDocument(document.id, name) }
            },
        )
    }

    pendingDelete?.let { document ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text("删除文档") },
            text = { Text("将删除「${document.displayName}」的文本块、向量与原始文件，此操作不可撤销。") },
            confirmButton = {
                TextButton(onClick = {
                    pendingDelete = null
                    scope.launch { controller.deleteDocument(document.id) }
                }) { Text("删除") }
            },
            dismissButton = { TextButton(onClick = { pendingDelete = null }) { Text("取消") } },
        )
    }
}

@Composable
private fun DocumentRow(
    document: DocumentRecord,
    onPreview: () -> Unit,
    onOpen: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onPreview),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                KindBadge(document.kind)
                Spacer(Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        document.displayName,
                        style = MaterialTheme.typography.bodyMedium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        "${document.kind.label} · ${document.sizeText} · ${document.chunkCount} 个文本块",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
            ) {
                TextButton(onClick = onOpen) { Text("打开") }
                TextButton(onClick = onPreview) { Text("预览") }
                TextButton(onClick = onRename) { Text("改名") }
                TextButton(onClick = onDelete) { Text("删除") }
            }
        }
    }
}

@Composable
private fun PasteDialog(onDismiss: () -> Unit, onConfirm: (String, String) -> Unit) {
    var name by rememberSaveable { mutableStateOf("笔记.md") }
    var text by rememberSaveable { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("粘贴文本") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("文件名（带扩展名，如 笔记.md）") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    label = { Text("内容") },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(180.dp),
                    maxLines = 12,
                )
            }
        },
        confirmButton = { TextButton(onClick = { onConfirm(name, text) }) { Text("导入") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

@Composable
private fun RenameDialog(document: DocumentRecord, onDismiss: () -> Unit, onConfirm: (String) -> Unit) {
    var name by rememberSaveable(document.id) { mutableStateOf(document.displayName) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("重命名") },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text("显示名") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = { TextButton(onClick = { onConfirm(name.trim()) }) { Text("保存") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}
