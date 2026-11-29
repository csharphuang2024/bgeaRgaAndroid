package io.github.csharphuang2024.bgeargaandroid.data

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest
import java.util.Locale

/**
 * 知识库核心（不依赖 Compose）：BGE 向量化、sqlite-vec 检索、文档 CRUD、对话历史。
 * UI（AppController）和 MCP 服务共用同一实例，保证只有一个数据库连接与一份嵌入模型。
 */
class KnowledgeRepository(private val app: Context) {

    var embedder: BgeEmbedder? = null
        private set
    var store: SqliteVecStore? = null
        private set
    private var knowledgeBase: KnowledgeBase? = null

    private val openMutex = Mutex()

    val isReady: Boolean get() = knowledgeBase != null && embedder?.isReady == true

    var documentsDir: File = File(app.filesDir, "documents").apply { mkdirs() }
        private set

    suspend fun open(onStatus: (String) -> Unit = {}) {
        openMutex.withLock {
            if (knowledgeBase != null && embedder?.isReady == true) return@withLock
            withContext(Dispatchers.IO) {
                val bge = embedder ?: BgeEmbedder(app).also { embedder = it }
                val database = store ?: SqliteVecStore(
                    databasePath = SqliteVecStore.databasePathOf(app.filesDir).absolutePath,
                    modelIdentity = MODEL_NAME,
                    dimensions = DIMENSIONS,
                    nativeLibraryDir = app.applicationInfo.nativeLibraryDir,
                ).also { store = it }
                if (knowledgeBase == null) knowledgeBase = KnowledgeBase(bge, database)
                onStatus("正在加载 BGE 中文向量模型…")
                bge.ensureLoaded { message -> onStatus(message) }
            }
        }
    }

    // ------------------------------------------------------------------
    // 导入
    // ------------------------------------------------------------------
    suspend fun importFromUri(uri: Uri, onProgress: (String) -> Unit = {}): ImportOutcome =
        withContext(Dispatchers.IO) {
            open(onProgress)
            val name = displayName(uri)
            if (name.isBlank()) throw IllegalArgumentException("无法获取文件名")
            val temp = File(app.cacheDir, "import-${System.currentTimeMillis()}.tmp")
            try {
                var size = 0L
                app.contentResolver.openInputStream(uri)?.use { input ->
                    temp.outputStream().use { output ->
                        val buffer = ByteArray(256 * 1024)
                        while (true) {
                            val count = input.read(buffer)
                            if (count <= 0) break
                            size += count
                            if (size > MAX_FILE_BYTES) {
                                throw IllegalArgumentException("文件超过 200 MB：$name")
                            }
                            output.write(buffer, 0, count)
                        }
                    }
                } ?: throw IllegalStateException("无法读取文件：$name")
                importFile(temp, name, size, onProgress)
            } finally {
                runCatching { temp.delete() }
            }
        }

    suspend fun importBytes(name: String, bytes: ByteArray, onProgress: (String) -> Unit = {}): ImportOutcome =
        withContext(Dispatchers.IO) {
            open(onProgress)
            if (bytes.size > MAX_FILE_BYTES) throw IllegalArgumentException("文件超过 200 MB")
            val temp = File(app.cacheDir, "bytes-" + System.currentTimeMillis() + ".tmp")
            try {
                temp.writeBytes(bytes)
                importFile(temp, name, bytes.size.toLong(), onProgress)
            } finally {
                runCatching { temp.delete() }
            }
        }
    suspend fun importText(name: String, text: String, onProgress: (String) -> Unit = {}): ImportOutcome =
        withContext(Dispatchers.IO) {
            open(onProgress)
            val cleaned = text.removePrefix("\uFEFF")
            val bytes = cleaned.toByteArray(Charsets.UTF_8)
            if (bytes.size > MAX_TEXT_BYTES) throw IllegalArgumentException("文本超过 2 MiB 限制")
            val temp = File(app.cacheDir, "paste-${System.currentTimeMillis()}.txt")
            try {
                temp.writeBytes(bytes)
                importFile(temp, name, bytes.size.toLong(), onProgress)
            } finally {
                runCatching { temp.delete() }
            }
        }

    private suspend fun importFile(
        temp: File,
        displayName: String,
        size: Long,
        onProgress: (String) -> Unit,
    ): ImportOutcome {
        val database = store ?: error("数据库未就绪")
        val bge = embedder ?: error("嵌入模型未就绪")
        val kind = DocumentKind.fromName(displayName)
        val mime = mimeOf(displayName, kind)
        val hash = sha256(temp)

        val sameName = database.documentsByName(displayName)
        val identical = sameName.firstOrNull { it.contentHash.isNotEmpty() && it.contentHash == hash }
        val duplicateName = identical == null && sameName.isNotEmpty()

        val source = identical?.source ?: uniqueSource(displayName, database)
        val target = identical?.file() ?: File(documentsDir, storageName(displayName))
        target.parentFile?.mkdirs()
        temp.copyTo(target, overwrite = true)

        onProgress("正在提取文本：$displayName")
        val extracted = TextExtractor.extract(app, target, kind, displayName)
        val text = extracted.ifBlank { "$displayName（${kind.label}）" }
        val allChunks = TextSplitter.split(text, DEFAULT_CHUNK_SIZE, DEFAULT_OVERLAP)
        val chunks = (if (allChunks.isEmpty()) listOf("$displayName（${kind.label}，空内容）") else allChunks)
            .take(MAX_CHUNKS)
        onProgress("正在向量化：$displayName（${chunks.size} 块）")
        val vectors = bge.embedDocuments(chunks)
        database.replaceDocument(source, chunks, vectors)

        val record: DocumentRecord
        if (identical != null) {
            database.updateDocumentContent(identical.id, hash, size, target.absolutePath, chunks.size, kind, mime)
            record = database.documentById(identical.id) ?: error("更新文档失败")
        } else {
            val id = database.insertDocument(
                DocumentRecord(
                    id = 0,
                    source = source,
                    displayName = displayName,
                    kind = kind,
                    mime = mime,
                    filePath = target.absolutePath,
                    contentHash = hash,
                    sizeBytes = size,
                    chunkCount = chunks.size,
                    createdAt = System.currentTimeMillis(),
                ),
            )
            record = database.documentById(id) ?: error("写入文档失败")
        }
        val truncated = allChunks.size > MAX_CHUNKS
        val message = when {
            identical != null -> "内容与同名文档一致，已重新索引：$displayName"
            duplicateName -> "同名文件内容不同，已追加为新文档：$displayName"
            else -> "已导入：$displayName"
        } + if (truncated) "（超过 $MAX_CHUNKS 块，仅索引前 $MAX_CHUNKS 块）" else ""
        return ImportOutcome(record, chunks.size, identical != null, message)
    }

    // ------------------------------------------------------------------
    // 查询与维护
    // ------------------------------------------------------------------
    suspend fun search(question: String, topK: Int = DEFAULT_TOP_K): List<SearchResult> {
        open()
        val trimmed = question.trim()
        if (trimmed.isEmpty()) throw IllegalArgumentException("问题不能为空")
        return withContext(Dispatchers.Default) {
            val kb = knowledgeBase ?: error("知识库未就绪")
            kb.search(trimmed, topK, null)
        }
    }

    suspend fun documents(page: Int, pageSize: Int, query: String): PagedDocuments = withContext(Dispatchers.IO) {
        open()
        (store ?: error("数据库未就绪")).documents(page, pageSize, query)
    }

    suspend fun allDocuments(): List<DocumentRecord> = withContext(Dispatchers.IO) {
        open()
        (store ?: error("数据库未就绪")).allDocuments()
    }

    suspend fun document(id: Long): DocumentRecord? = withContext(Dispatchers.IO) {
        open()
        store?.documentById(id)
    }

    suspend fun preview(id: Long, page: Int, pageSize: Int = 3): DocumentPreview? = withContext(Dispatchers.IO) {
        open()
        val database = store ?: error("数据库未就绪")
        val document = database.documentById(id) ?: return@withContext null
        val total = database.chunkCountOf(id)
        val pageCount = if (total <= 0) 1 else (total + pageSize - 1) / pageSize
        val safePage = page.coerceIn(1, pageCount)
        DocumentPreview(document, database.chunksOf(id, safePage, pageSize), safePage, pageSize, total)
    }

    suspend fun deleteDocument(id: Long): Boolean = withContext(Dispatchers.IO) {
        open()
        val database = store ?: error("数据库未就绪")
        val document = database.deleteDocumentRecord(id) ?: return@withContext false
        document.file()?.let { runCatching { it.delete() } }
        Log.i("KnowledgeRepository", "已删除文档 ${document.displayName}")
        true
    }

    suspend fun renameDocument(id: Long, name: String): Boolean = withContext(Dispatchers.IO) {
        open()
        val clean = name.trim()
        if (clean.isBlank()) return@withContext false
        store?.renameDocument(id, clean.take(255))
        true
    }

    suspend fun stats(): Map<String, Any> = withContext(Dispatchers.IO) {
        open()
        val database = store ?: error("数据库未就绪")
        mapOf(
            "documents" to database.documents(1, 1, "").total,
            "model" to MODEL_NAME,
            "dimensions" to DIMENSIONS,
            "sqliteVec" to database.vecVersion,
            "llama" to io.github.csharphuang2024.bgeargaandroid.llm.LlamaBridge.version(),
        )
    }

    // ------------------------------------------------------------------
    // 对话历史
    // ------------------------------------------------------------------
    suspend fun conversations(): List<ConversationSummary> = withContext(Dispatchers.IO) {
        open()
        store?.conversations().orEmpty()
    }

    suspend fun createConversation(title: String = "新对话"): Long = withContext(Dispatchers.IO) {
        open()
        store?.createConversation(title) ?: 0L
    }

    suspend fun conversationMessages(id: Long): List<ChatMessage> = withContext(Dispatchers.IO) {
        open()
        store?.conversationMessages(id).orEmpty()
    }

    suspend fun appendMessage(conversationId: Long, message: ChatMessage) = withContext(Dispatchers.IO) {
        if (conversationId <= 0) return@withContext
        store?.appendMessage(conversationId, message)
    }

    suspend fun deleteConversation(id: Long) = withContext(Dispatchers.IO) {
        store?.deleteConversation(id)
    }

    // ------------------------------------------------------------------
    // 工具
    // ------------------------------------------------------------------
    private fun uniqueSource(displayName: String, database: SqliteVecStore): String {
        val base = "本地：$displayName"
        var candidate = base
        var index = 2
        while (database.documentBySource(candidate) != null && index < 10_000) {
            candidate = "$base（$index）"
            index++
        }
        return candidate
    }

    private fun storageName(displayName: String): String {
        val ext = displayName.substringAfterLast('.', "")
        val base = if (ext.isEmpty()) displayName else displayName.removeSuffix(".$ext")
        val safe = base.replace(Regex("[^A-Za-z0-9\\u4e00-\\u9fa5._-]"), "_").take(40).ifBlank { "file" }
        val suffix = if (ext.isEmpty()) "" else "." + ext.lowercase(Locale.US)
        return "${System.currentTimeMillis()}-$safe$suffix"
    }

    private fun displayName(uri: Uri): String {
        var name = uri.lastPathSegment?.substringAfterLast('/') ?: ""
        runCatching {
            app.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val value = cursor.getString(0)
                        if (!value.isNullOrBlank()) name = value
                    }
                }
        }
        return name.trim()
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(256 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count <= 0) break
                digest.update(buffer, 0, count)
            }
        }
        val bytes = digest.digest()
        val builder = StringBuilder(bytes.size * 2)
        for (byte in bytes) builder.append(String.format(Locale.US, "%02x", byte.toInt() and 0xFF))
        return builder.toString()
    }

    companion object {
        private const val MAX_FILE_BYTES = 200L * 1024 * 1024
        private const val MAX_TEXT_BYTES = 2 * 1024 * 1024
        private const val MAX_CHUNKS = 500
    }
}
