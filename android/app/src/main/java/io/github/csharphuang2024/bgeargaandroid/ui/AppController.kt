package io.github.csharphuang2024.bgeargaandroid.ui

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.csharphuang2024.bgeargaandroid.data.AppGraph
import io.github.csharphuang2024.bgeargaandroid.data.AppSettings
import io.github.csharphuang2024.bgeargaandroid.data.AttachmentOpener
import io.github.csharphuang2024.bgeargaandroid.data.ChatJson
import io.github.csharphuang2024.bgeargaandroid.data.ChatMessage
import io.github.csharphuang2024.bgeargaandroid.data.ConversationSummary
import io.github.csharphuang2024.bgeargaandroid.data.DEFAULT_TOP_K
import io.github.csharphuang2024.bgeargaandroid.data.DocumentPreview
import io.github.csharphuang2024.bgeargaandroid.data.DocumentRecord
import io.github.csharphuang2024.bgeargaandroid.data.ImportOutcome
import io.github.csharphuang2024.bgeargaandroid.data.KnowledgeRepository
import io.github.csharphuang2024.bgeargaandroid.data.MODEL_NAME
import io.github.csharphuang2024.bgeargaandroid.data.OllamaClient
import io.github.csharphuang2024.bgeargaandroid.data.PagedDocuments
import io.github.csharphuang2024.bgeargaandroid.data.SearchResult
import io.github.csharphuang2024.bgeargaandroid.data.SqliteVecStore
import io.github.csharphuang2024.bgeargaandroid.data.formatDistance
import io.github.csharphuang2024.bgeargaandroid.llm.LlamaBridge
import io.github.csharphuang2024.bgeargaandroid.llm.LocalGenerator
import io.github.csharphuang2024.bgeargaandroid.llm.LocalModel
import io.github.csharphuang2024.bgeargaandroid.llm.LocalPrompt
import io.github.csharphuang2024.bgeargaandroid.llm.ModelDownloader
import io.github.csharphuang2024.bgeargaandroid.llm.ModelRepository
import io.github.csharphuang2024.bgeargaandroid.mcp.McpServerManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import kotlinx.coroutines.delay

sealed interface InitState {
    data class Loading(val message: String) : InitState
    data object Ready : InitState
    data class Failed(val message: String) : InitState
}

data class ImportSource(
    val name: String,
    val source: String,
    val uri: Uri? = null,
    val text: String? = null,
)

enum class AnswerMode { RETRIEVAL, LOCAL, OLLAMA }

/**
 * UI 状态与业务编排。知识库读写全部委托给 [KnowledgeRepository]，
 * 与 MCP 服务共用同一份模型和数据库。
 */
class AppController(context: Context) {

    private val app = context.applicationContext
    val repository: KnowledgeRepository = AppGraph.repository(app)
    private val settings = AppSettings(app)
    private val modelRepository = ModelRepository(app)
    private val downloader = ModelDownloader(app)

    var initState by mutableStateOf<InitState>(InitState.Loading("正在准备…"))
        private set
    var busy by mutableStateOf(false)
        private set
    var status by mutableStateOf("")
        private set
    var errorMessage by mutableStateOf<String?>(null)
    var selfTestReport by mutableStateOf<String?>(null)
        private set

    var documentsPage by mutableStateOf(PagedDocuments(emptyList(), 0, 1, 10))
        private set
    var documentQuery by mutableStateOf("")
        private set
    var documentIndex by mutableStateOf<Map<Long, DocumentRecord>>(emptyMap())
        private set
    var preview by mutableStateOf<DocumentPreview?>(null)
        private set

    var conversations by mutableStateOf<List<ConversationSummary>>(emptyList())
        private set
    var currentConversationId by mutableStateOf<Long?>(null)
        private set
    var messages by mutableStateOf<List<ChatMessage>>(emptyList())
        private set

    var answerMode by mutableStateOf(AnswerMode.RETRIEVAL)
        private set
    var models by mutableStateOf<List<LocalModel>>(emptyList())
        private set
    var selectedModelId by mutableStateOf<String?>(null)
        private set
    var modelDownloading by mutableStateOf(false)
        private set
    var modelImporting by mutableStateOf(false)
        private set
    var modelProgress by mutableStateOf(0f)
        private set
    var modelStatus by mutableStateOf("")
        private set

    var generating by mutableStateOf(false)
        private set
    var streamingAnswer by mutableStateOf<String?>(null)
        private set
    var generatingQuestion by mutableStateOf<String?>(null)
        private set

    var ollamaUrl by mutableStateOf(settings.ollamaUrl)
        private set
    var ollamaModel by mutableStateOf(settings.ollamaModel)
        private set

    var mcpEnabled by mutableStateOf(settings.mcpEnabled)
        private set
    var mcpLan by mutableStateOf(settings.mcpLan)
        private set
    var mcpPort by mutableStateOf(settings.mcpPort)
        private set
    var mcpToken by mutableStateOf(settings.mcpToken)
        private set
    var mcpStatus by mutableStateOf(McpServerManager.status)
        private set

    private var generator: LocalGenerator? = null
    private var generatorPath: String? = null

    val ready: Boolean get() = initState is InitState.Ready
    val ollamaConfigured: Boolean get() = ollamaModel.isNotBlank()
    val selectedModel: LocalModel? get() = models.firstOrNull { it.id == selectedModelId }
    val llamaAvailable: Boolean get() = LlamaBridge.available
    val llamaVersion: String get() = LlamaBridge.version()
    val databasePath: String get() = SqliteVecStore.databasePathOf(app.filesDir).absolutePath
    val embeddingInfo: String get() = "bge-small-zh-v1.5 · int8 ONNX · 512 维"
    val storeInfo: String
        get() = "sqlite-vec ${repository.store?.vecVersion ?: SqliteVecStore.SQLITE_VEC_VERSION} · vec0 虚拟表 · L2 距离"

    suspend fun initialize() {
        initState = InitState.Loading("正在打开知识库…")
        try {
            repository.open { message -> initState = InitState.Loading(message) }
            withContext(Dispatchers.IO) {
                refreshModels()
                val savedMode = settings.answerMode
                answerMode = if (savedMode != null) {
                    runCatching { AnswerMode.valueOf(savedMode) }.getOrDefault(AnswerMode.RETRIEVAL)
                } else if (selectedModelId != null) {
                    AnswerMode.LOCAL
                } else {
                    AnswerMode.RETRIEVAL
                }
                if (answerMode == AnswerMode.OLLAMA && !ollamaConfigured) answerMode = AnswerMode.RETRIEVAL
                refreshDocumentsInternal(1, documentQuery)
                conversations = repository.conversations()
                refreshDocumentIndex()
            }
            initState = InitState.Ready
        } catch (t: Throwable) {
            initState = InitState.Failed(t.message ?: t.javaClass.simpleName)
        }
    }

    // ------------------------------------------------------------------
    // 文档列表 / 预览 / CRUD
    // ------------------------------------------------------------------
    suspend fun refreshDocuments(page: Int = documentsPage.page, query: String = documentQuery) {
        withContext(Dispatchers.IO) {
            documentQuery = query
            refreshDocumentsInternal(page, query)
            refreshDocumentIndex()
        }
    }

    private suspend fun refreshDocumentsInternal(page: Int, query: String) {
        documentsPage = repository.documents(page, 10, query)
    }

    private suspend fun refreshDocumentIndex() {
        documentIndex = repository.allDocuments().associateBy { it.id }
    }

    fun documentFor(id: Long): DocumentRecord? = documentIndex[id]

    suspend fun openPreview(id: Long, page: Int = 1) {
        preview = repository.preview(id, page, 3)
    }

    suspend fun previewPage(page: Int) {
        val current = preview ?: return
        preview = repository.preview(current.document.id, page, 3)
    }

    fun closePreview() {
        preview = null
    }

    suspend fun renameDocument(id: Long, name: String) {
        if (repository.renameDocument(id, name)) {
            status = "已重命名为：$name"
            refreshDocuments()
            preview = preview?.takeIf { it.document.id != id }
        }
    }

    suspend fun deleteDocument(id: Long) {
        if (repository.deleteDocument(id)) {
            status = "已删除文档"
            refreshDocuments()
            if (preview?.document?.id == id) preview = null
        } else {
            errorMessage = "删除失败"
        }
    }

    fun openOriginal(id: Long): Boolean {
        val document = documentFor(id) ?: return false
        val file = document.file() ?: return false
        val opened = AttachmentOpener.open(app, file, document.mime)
        if (!opened) errorMessage = "没有能打开 ${document.kind.label} 的应用"
        return opened
    }

    fun shareOriginal(id: Long): Boolean {
        val document = documentFor(id) ?: return false
        val file = document.file() ?: return false
        return AttachmentOpener.share(app, file, document.mime, document.displayName)
    }

    // ------------------------------------------------------------------
    // 导入
    // ------------------------------------------------------------------
    suspend fun importUris(uris: List<Uri>) {
        if (uris.isEmpty()) return
        busy = true
        val failures = ArrayList<String>()
        try {
            uris.forEachIndexed { index, uri ->
                status = "正在导入 ${index + 1}/${uris.size}…"
                try {
                    val outcome = repository.importFromUri(uri) { message -> status = message }
                    status = outcome.message
                } catch (t: Throwable) {
                    failures.add("${t.message ?: t.javaClass.simpleName}")
                }
            }
            refreshDocuments(1)
        } finally {
            busy = false
        }
        if (failures.isNotEmpty()) errorMessage = failures.joinToString("\n\n")
    }

    suspend fun importSample() {
        val text = runCatching {
            app.assets.open("samples/公司制度.md").bufferedReader(Charsets.UTF_8).use { it.readText() }
        }.getOrElse {
            errorMessage = "读取示例失败：${it.message}"
            return
        }
        importText("示例-公司制度.md", text)
    }

    suspend fun importPasted(name: String, text: String) {
        val cleanName = name.trim()
        if (cleanName.isEmpty() || cleanName.length > 255 ||
            cleanName.any { it == '/' || it == '\\' }
        ) {
            errorMessage = "文件名无效"
            return
        }
        importText(cleanName, text)
    }

    private suspend fun importText(name: String, text: String) {
        if (text.isBlank()) {
            errorMessage = "内容不能为空"
            return
        }
        busy = true
        try {
            val outcome = repository.importText(name, text) { message -> status = message }
            status = outcome.message
            refreshDocuments(1)
        } catch (t: Throwable) {
            errorMessage = "导入失败：${t.message ?: t.javaClass.simpleName}"
        } finally {
            busy = false
        }
    }

    // ------------------------------------------------------------------
    // 模型管理（本地生成）
    // ------------------------------------------------------------------
    private fun refreshModels() {
        models = modelRepository.list()
        selectedModelId = modelRepository.selected()?.id
    }

    suspend fun downloadBuiltinModel() {
        if (modelDownloading) return
        modelDownloading = true
        modelProgress = 0f
        modelStatus = "正在准备下载默认模型…"
        try {
            withContext(Dispatchers.IO) {
                val target = File(modelRepository.modelsDir, ModelRepository.BUILTIN_FILENAME)
                modelStatus = "正在下载 ${ModelRepository.BUILTIN_DISPLAY_NAME}（约 469 MB，可断点续传）…"
                downloader.download(
                    url = ModelRepository.BUILTIN_URL,
                    target = target,
                    expectedSize = ModelRepository.BUILTIN_SIZE,
                    expectedSha256 = ModelRepository.BUILTIN_SHA256,
                    onProgress = { read, total ->
                        modelProgress = if (total > 0) (read.toDouble() / total).toFloat().coerceIn(0f, 1f) else 0f
                        modelStatus = "已下载 ${read / 1024 / 1024} / ${total / 1024 / 1024} MB"
                    },
                )
                modelRepository.registerName(ModelRepository.BUILTIN_ID, ModelRepository.BUILTIN_DISPLAY_NAME)
                modelRepository.select(ModelRepository.BUILTIN_ID)
            }
            refreshModels()
            modelStatus = "默认模型已就绪：${ModelRepository.BUILTIN_DISPLAY_NAME}"
            modelProgress = 0f
            chooseAnswerMode(AnswerMode.LOCAL)
        } catch (t: Throwable) {
            modelStatus = "下载失败：${t.message ?: t.javaClass.simpleName}"
            errorMessage = modelStatus
        } finally {
            modelDownloading = false
        }
    }

    suspend fun importModel(uri: Uri) {
        if (modelImporting || busy) return
        modelImporting = true
        modelStatus = "正在导入模型…"
        try {
            withContext(Dispatchers.IO) {
                val sourceName = displayName(uri)
                if (!sourceName.endsWith(".gguf", ignoreCase = true)) {
                    throw IllegalArgumentException("只支持 .gguf 模型文件：$sourceName")
                }
                val id = "imported-${System.currentTimeMillis()}-${sanitize(sourceName.removeSuffix(".gguf"))}"
                val target = File(modelRepository.modelsDir, "$id.gguf")
                modelStatus = "正在复制 $sourceName…"
                app.contentResolver.openInputStream(uri)?.use { input ->
                    target.outputStream().use { output ->
                        val buffer = ByteArray(256 * 1024)
                        var copied = 0L
                        while (true) {
                            val count = input.read(buffer)
                            if (count <= 0) break
                            output.write(buffer, 0, count)
                            copied += count
                            if (copied % (16L * 1024 * 1024) < buffer.size) {
                                modelStatus = "已复制 ${copied / 1024 / 1024} MB…"
                            }
                        }
                    }
                } ?: throw IllegalStateException("无法读取所选模型文件")
                if (target.length() < 16L * 1024 * 1024) {
                    target.delete()
                    throw IllegalArgumentException("模型文件过小，可能不是有效的 GGUF")
                }
                modelRepository.registerName(id, sourceName.removeSuffix(".gguf"))
                modelRepository.select(id)
            }
            refreshModels()
            modelStatus = "已导入并选中新模型"
            chooseAnswerMode(AnswerMode.LOCAL)
        } catch (t: Throwable) {
            modelStatus = "导入失败：${t.message ?: t.javaClass.simpleName}"
            errorMessage = modelStatus
        } finally {
            modelImporting = false
        }
    }

    suspend fun selectModel(id: String) {
        if (busy) return
        modelRepository.select(id)
        closeGenerator()
        refreshModels()
        modelStatus = "已切换到 ${selectedModel?.displayName ?: id}"
    }

    suspend fun deleteModel(id: String) {
        if (busy) return
        withContext(Dispatchers.IO) {
            val model = models.firstOrNull { it.id == id } ?: return@withContext
            if (generatorPath == model.file.absolutePath) closeGenerator()
            modelRepository.delete(model)
            refreshModels()
            modelStatus = "已删除 ${model.displayName}"
        }
    }

    private fun closeGenerator() {
        runCatching { generator?.close() }
        generator = null
        generatorPath = null
    }

    private fun ensureGenerator(model: LocalModel): LocalGenerator {
        val existing = generator
        if (existing != null && generatorPath == model.file.absolutePath) return existing
        existing?.close()
        generator = null
        generatorPath = null
        val created = LocalGenerator(model)
        created.ensureLoaded()
        generator = created
        generatorPath = model.file.absolutePath
        return created
    }

    // ------------------------------------------------------------------
    // 对话
    // ------------------------------------------------------------------
    fun newConversation() {
        if (generating) return
        currentConversationId = null
        messages = emptyList()
        status = "已新建对话"
    }

    suspend fun openConversation(id: Long) {
        if (generating) return
        currentConversationId = id
        messages = repository.conversationMessages(id)
        status = ""
    }

    suspend fun deleteConversation(id: Long) {
        repository.deleteConversation(id)
        if (currentConversationId == id) {
            currentConversationId = null
            messages = emptyList()
        }
        conversations = repository.conversations()
    }

    suspend fun ask(question: String) {
        val trimmed = question.trim()
        if (trimmed.isEmpty()) return
        when (answerMode) {
            AnswerMode.RETRIEVAL -> askRetrieval(trimmed)
            AnswerMode.LOCAL -> askLocal(trimmed)
            AnswerMode.OLLAMA -> askOllama(trimmed)
        }
    }

    private suspend fun askRetrieval(question: String) {
        busy = true
        status = "正在检索…"
        try {
            val results = repository.search(question, DEFAULT_TOP_K)
            finishMessage(ChatMessage(question, null, results, null))
            status = if (results.isEmpty()) "没有检索到资料" else ""
        } catch (t: Throwable) {
            finishMessage(ChatMessage(question, null, emptyList(), t.message ?: t.javaClass.simpleName))
        } finally {
            busy = false
        }
    }

    private suspend fun askOllama(question: String) {
        busy = true
        status = "正在检索…"
        try {
            val results = repository.search(question, DEFAULT_TOP_K)
            var answer: String? = null
            var failure: String? = null
            if (ollamaConfigured) {
                status = "正在调用 Ollama…"
                try {
                    answer = withContext(Dispatchers.IO) {
                        OllamaClient.generate(ollamaUrl, ollamaModel, question, results)
                    }
                } catch (t: Throwable) {
                    failure = "生成失败：${t.message ?: t.javaClass.simpleName}"
                }
            } else {
                failure = "还没有配置 Ollama 模型"
            }
            finishMessage(ChatMessage(question, answer, results, failure))
            status = ""
        } catch (t: Throwable) {
            finishMessage(ChatMessage(question, null, emptyList(), t.message ?: t.javaClass.simpleName))
        } finally {
            busy = false
        }
    }

    private suspend fun askLocal(question: String) {
        val model = selectedModel
        if (model == null) {
            errorMessage = "还没有本地生成模型：可在「设置」里下载默认模型，或导入 .gguf"
            return
        }
        if (!LlamaBridge.available) {
            errorMessage = "llama.cpp 原生库不可用"
            return
        }
        busy = true
        generating = true
        generatingQuestion = question
        streamingAnswer = ""
        status = "正在检索…"
        try {
            val results = repository.search(question, DEFAULT_TOP_K)
            if (results.isEmpty()) {
                finishMessage(ChatMessage(question, null, emptyList(), null))
                status = "没有检索到资料"
                return
            }
            status = "正在加载本地模型 ${model.displayName}…"
            val answer = withContext(Dispatchers.Default) {
                val session = ensureGenerator(model)
                status = "本地模型生成中：${model.displayName}…"
                session.generate(
                    prompt = LocalPrompt.build(question, results),
                    maxTokens = 256,
                    temperature = 0.6f,
                    topP = 0.9f,
                    topK = 40,
                ) { text -> streamingAnswer = text }
            }
            finishMessage(ChatMessage(question, answer, results, null))
            status = ""
        } catch (t: Throwable) {
            finishMessage(
                ChatMessage(question, streamingAnswer, emptyList(), "本地生成失败：${t.message ?: t.javaClass.simpleName}"),
            )
        } finally {
            generating = false
            generatingQuestion = null
            streamingAnswer = null
            busy = false
        }
    }

    private suspend fun finishMessage(message: ChatMessage) {
        var conversationId = currentConversationId
        if (conversationId == null || conversationId <= 0) {
            conversationId = repository.createConversation(ChatJson.previewTitle(listOf(message)))
            currentConversationId = conversationId
        }
        repository.appendMessage(conversationId, message)
        messages = messages + message
        conversations = repository.conversations()
    }

    fun stopGeneration() {
        generator?.cancel()
        status = "正在停止生成…"
    }

    // ------------------------------------------------------------------
    // MCP 设置
    // ------------------------------------------------------------------
    suspend fun restartMcp(enabled: Boolean, lan: Boolean, port: Int): String {
        settings.mcpEnabled = enabled
        settings.mcpLan = lan
        settings.mcpPort = port
        mcpEnabled = enabled
        mcpLan = lan
        mcpPort = settings.mcpPort
        mcpStatus = withContext(Dispatchers.IO) {
            if (!enabled) {
                McpServerManager.stop()
            } else {
                repository.open()
                McpServerManager.start(app, repository, settings)
            }
            McpServerManager.status
        }
        return mcpStatus
    }

    fun resetMcpToken(): String {
        val token = settings.resetMcpToken()
        mcpToken = token
        return token
    }

    fun refreshMcpStatus() {
        mcpStatus = McpServerManager.status
    }

    fun saveOllamaConfig(url: String, model: String) {
        settings.ollamaUrl = url
        settings.ollamaModel = model
        ollamaUrl = settings.ollamaUrl
        ollamaModel = settings.ollamaModel
        if (ollamaModel.isBlank() && answerMode == AnswerMode.OLLAMA) {
            chooseAnswerMode(AnswerMode.RETRIEVAL)
        }
    }

    fun chooseAnswerMode(mode: AnswerMode) {
        answerMode = mode
        settings.answerMode = mode.name
    }

    fun clearError() {
        errorMessage = null
    }

    // ------------------------------------------------------------------
    // 自检
    // ------------------------------------------------------------------
    suspend fun runSelfTest(): String = withContext(Dispatchers.IO) {
        val report = StringBuilder()
        try {
            repository.open()
            val sample = app.assets.open("samples/公司制度.md")
                .bufferedReader(Charsets.UTF_8).use { it.readText() }
            val outcome = repository.importText("自检-公司制度.md", sample)
            val results = repository.search("年假怎么申请？", DEFAULT_TOP_K)
            report.appendLine("sqlite-vec = ${repository.store?.vecVersion}")
            report.appendLine("model = $MODEL_NAME / 512 维")
            report.appendLine("ingest = ${outcome.chunks} 块，${outcome.message}")
            report.appendLine("search = ${results.size} 条")
            results.forEachIndexed { index, result ->
                report.appendLine(
                    "  [${index + 1}] ${result.source} #${result.chunkIndex} 距离=${formatDistance(result.distance)}",
                )
            }
            val bge = repository.embedder
            if (bge != null) {
                val question = bge.embedQuery("年假怎么申请？")
                val leave = bge.embedDocuments(listOf("员工入职满一年后，每年享有五天带薪年假。")).first()
                val expense = bge.embedDocuments(listOf("员工应在费用发生后三十天内提交报销申请。")).first()
                report.appendLine("similarity = ${dot(question, leave)} vs ${dot(question, expense)}")
            }
            report.appendLine("documents = ${repository.allDocuments().size}")
            val conversationId = repository.createConversation("自检对话")
            repository.appendMessage(conversationId, ChatMessage("测试问题", "测试回答", emptyList(), null))
            val loaded = repository.conversationMessages(conversationId)
            report.appendLine("chat = ${loaded.size} 条，首条=${loaded.firstOrNull()?.question}")
            repository.deleteConversation(conversationId)
        } catch (t: Throwable) {
            report.appendLine("ERROR: ${t.javaClass.simpleName}: ${t.message}")
        }
        val text = report.toString()
        runCatching { File(app.filesDir, "selftest.txt").writeText(text) }
        Log.i("BgeRgaSelfTest", text)
        selfTestReport = text
        text
    }

    suspend fun runGenerationSelfTest(): String = withContext(Dispatchers.IO) {
        val report = StringBuilder()
        try {
            repository.open()
            refreshModels()
            var model = selectedModel
            if (model == null) {
                report.appendLine("没有本地模型，开始下载…")
                downloadBuiltinModel()
                refreshModels()
                model = selectedModel
            }
            if (model == null) error("模型不可用")
            report.appendLine("llama.cpp = ${LlamaBridge.version()} / available=${LlamaBridge.available}")
            report.appendLine("model = ${model.displayName} / ${model.sizeMb} MB")
            val sample = app.assets.open("samples/公司制度.md")
                .bufferedReader(Charsets.UTF_8).use { it.readText() }
            repository.importText("自检-公司制度.md", sample)
            val results = repository.search("年假怎么申请？", DEFAULT_TOP_K)
            report.appendLine("rag = 检索命中 ${results.size} 条")
            val started = System.currentTimeMillis()
            var updates = 0
            val answer = withContext(Dispatchers.Default) {
                val session = ensureGenerator(model)
                session.generate(
                    prompt = LocalPrompt.build("年假怎么申请？", results),
                    maxTokens = 200,
                    temperature = 0.3f,
                    topP = 0.9f,
                    topK = 40,
                ) { updates++ }
            }
            val seconds = (System.currentTimeMillis() - started) / 1000.0
            report.appendLine("seconds = ${String.format(java.util.Locale.US, "%.2f", seconds)}")
            report.appendLine("streamUpdates = $updates")
            report.appendLine("answer = $answer")
        } catch (t: Throwable) {
            report.appendLine("ERROR: ${t.javaClass.simpleName}: ${t.message}")
        }
        val text = report.toString()
        runCatching { File(app.filesDir, "gentest.txt").writeText(text) }
        Log.i("BgeRgaGenTest", text)
        text
    }

    suspend fun runDownloadSelfTest(): String = withContext(Dispatchers.IO) {
        val report = StringBuilder()
        try {
            downloadBuiltinModel()
            report.appendLine("status = $modelStatus")
            val file = File(modelRepository.modelsDir, ModelRepository.BUILTIN_FILENAME)
            report.appendLine("file = ${file.absolutePath} size=${file.length()}")
            report.appendLine("models = ${models.map { "${it.displayName}:${it.sizeMb}MB" }}")
        } catch (t: Throwable) {
            report.appendLine("ERROR: ${t.javaClass.simpleName}: ${t.message}")
        }
        val text = report.toString()
        runCatching { File(app.filesDir, "dltest.txt").writeText(text) }
        text
    }

    private fun dot(a: FloatArray, b: FloatArray): String {
        var sum = 0.0
        for (i in a.indices) sum += a[i].toDouble() * b[i]
        return String.format(java.util.Locale.US, "%.4f", sum)
    }

    private fun displayName(uri: Uri): String {
        var name = uri.lastPathSegment?.substringAfterLast('/') ?: "file"
        runCatching {
            app.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val value = cursor.getString(0)
                        if (!value.isNullOrBlank()) name = value
                    }
                }
        }
        return name
    }

    private fun sanitize(name: String): String {
        val cleaned = name.replace(Regex("[^A-Za-z0-9\\u4e00-\\u9fa5._-]"), "_").take(40)
        return cleaned.ifBlank { "model" }
    }
}
