package io.github.csharphuang2024.bgeargaandroid.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.csharphuang2024.bgeargaandroid.data.DocumentKind
import io.github.csharphuang2024.bgeargaandroid.data.DocumentPreview
import io.github.csharphuang2024.bgeargaandroid.data.DocumentRecord
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun PreviewScreen(controller: AppController, scope: CoroutineScope, preview: DocumentPreview) {
    val document = preview.document
    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(onClick = { controller.closePreview() }) { Text("← 返回") }
            Spacer(Modifier.width(4.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    document.displayName,
                    style = MaterialTheme.typography.titleMedium,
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

        when {
            document.kind == DocumentKind.IMAGE -> ImageBody(document, Modifier.weight(1f))
            document.kind.textLike -> ChunkPager(controller, scope, preview, Modifier.weight(1f))
            else -> MediaBody(document, Modifier.weight(1f))
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Button(onClick = { controller.openOriginal(document.id) }) { Text("打开原文件") }
            OutlinedButton(onClick = { controller.shareOriginal(document.id) }) { Text("分享") }
            if (document.kind == DocumentKind.VIDEO || document.kind == DocumentKind.AUDIO) {
                OutlinedButton(onClick = { controller.openOriginal(document.id) }) { Text("播放") }
            }
        }
    }
}

@Composable
private fun ImageBody(document: DocumentRecord, modifier: Modifier = Modifier) {
    var bitmap by remember(document.id) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(document.id) {
        bitmap = withContext(Dispatchers.IO) {
            decodeSampledBitmap(document.file()?.absolutePath, 1600)
        }
    }
    Box(modifier = modifier.fillMaxWidth().padding(12.dp), contentAlignment = Alignment.Center) {
        val image = bitmap
        if (image != null) {
            Image(
                bitmap = image.asImageBitmap(),
                contentDescription = document.displayName,
                modifier = Modifier.fillMaxWidth(),
                contentScale = ContentScale.Fit,
            )
        } else {
            Text("无法预览该图片", style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun MediaBody(document: DocumentRecord, modifier: Modifier = Modifier) {
    Box(modifier = modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            KindBadge(document.kind)
            Text(
                "${document.kind.label}文件：${document.displayName}",
                style = MaterialTheme.typography.titleSmall,
            )
            Text(
                "使用下方「打开原文件」或「播放」调用系统应用查看，也可以分享。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun ChunkPager(controller: AppController, scope: CoroutineScope, preview: DocumentPreview, modifier: Modifier = Modifier) {
    Column(modifier = modifier.fillMaxWidth()) {
        LazyColumn(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(preview.chunks, key = { it.index }) { chunk ->
                Card {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            "块 ${chunk.index}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(chunk.text, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(
                onClick = { scope.launch { controller.previewPage(preview.page - 1) } },
                enabled = preview.hasPrev,
            ) { Text("上一页") }
            Text(
                "${preview.page} / ${preview.pageCount}",
                style = MaterialTheme.typography.labelMedium,
            )
            TextButton(
                onClick = { scope.launch { controller.previewPage(preview.page + 1) } },
                enabled = preview.hasNext,
            ) { Text("下一页") }
        }
    }
}
