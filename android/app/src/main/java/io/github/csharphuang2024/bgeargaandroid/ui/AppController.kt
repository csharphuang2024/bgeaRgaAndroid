package io.github.csharphuang2024.bgeargaandroid.ui

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.csharphuang2024.bgeargaandroid.data.AppSettings
import io.github.csharphuang2024.bgeargaandroid.data.BgeEmbedder
import io.github.csharphuang2024.bgeargaandroid.data.ChatMessage
import io.github.csharphuang2024.bgeargaandroid.data.DEFAULT_TOP_K
import io.github.csharphuang2024.bgeargaandroid.data.DIMENSIONS
import io.github.csharphuang2024.bgeargaandroid.data.DocumentInfo
import io.github.csharphuang2024.bgeargaandroid.data.KnowledgeBase
import io.github.csharphuang2024.bgeargaandroid.data.MODEL_NAME
import io.github.csharphuang2024.bgeargaandroid.data.OllamaClient
import io.github.csharphuang2024.bgeargaandroid.data.SqliteVecStore
import io.github.csharphuang2024.bgeargaandroid.data.formatDistance
import io.github.csharphuang2024.bgeargaandroid.llm.LlamaBridge
import io.github.csharphuang2024.bgeargaandroid.llm.LocalGenerator
import io.github.csharphuang2024.bgeargaandroid.llm.LocalModel
import io.github.csharphuang2024.bgeargaandroid.llm.LocalPrompt
import io.github.csharphuang2024.bgeargaandroid.llm.ModelDownloader
import io.github.csharphuang2024.bgeargaandroid.llm.ModelRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

sealed interface InitState {
    data class Loading(val message: String) : InitState
    data object Ready : InitState
    data class Failed(val message: String) : InitState
}

/** 待导入的一个来源：来自 SAF 的 Uri 或粘贴的文本。 */
data class ImportSource(
    val name: String,
    val source: String,
    val uri: Uri? = null,
    val text: String? = null,
)

/** 回答方式：只检索 / 本地小模型生成 / Ollama（可选，外部服务）。 */
enum class AnswerMode { RETRIEVAL, LOCAL, OLLAMA }

/**
 * 应用状态与业务编排：加载模型 / 向量库、导入、删除、检索、本地生成与可选的 Ollama 生成。
 * 所有耗时操作都切到 IO / Default 线程，Compose 只观察这里的 state。
 */
class AppController(context: Context) {

    private val app = context.applicationContext
    private val settings = AppSettings(app)
    private val repository = ModelRepository(app)
    private val downloader = ModelDownloader(app)

    var initState by mutableStateOf<InitState>(InitState.Loading("正在准备…"))
        private set
    var documents by mutableStateOf<List<DocumentInfo>>(emptyList())
        private set
    var messages by mutableStateOf<List<ChatMessage>>(emptyList())
        private set
    var busy by mutableStateOf(false)
        private set
    var status by mutableStateOf("")
        private set
    var errorMessage by mutableStateOf<String?>(null)
    var selfTestReport by mutableStateOf<String?>(null)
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

    private var embedder: BgeEmbedder? = null
    private var store: SqliteVecStore? = null
    private var knowledgeBase: KnowledgeBase? = null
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
        get() = "sqlite-vec ${store?.vecVersion ?: SqliteVecStore.SQLITE_VEC_VERSION} · vec0 虚拟表 · L2 距离"

    suspend fun initialize() {
        initState = InitState.Loading("正在加载 sqlite-vec 向量库…")
        try {
            withContext(Dispatchers.IO) {
                val newEmbedder = BgeEmbedder(app)
                val newStore = SqliteVecStore(
                    databasePath = databasePath,
                    modelIdentity = MODEL_NAME,
                    dimensions = DIMENSIONS,
                    nativeLibraryDir = app.applicationInfo.nativeLibraryDir,
                )
                embedder = newEmbedder
                store = newStore
                knowledgeBase = KnowledgeBase(newEmbedder, newStore)

                initState = InitState.Loading("正在加载 BGE 中文向量模型…")
                newEmbedder.ensureLoaded { message -> initState = InitState.Loading(message) }

                refreshModels()
                val savedMode = settings.answerMode
                answerMode = if (savedMode != null) {
                    runCatching { AnswerMode.valueOf(savedMode) }.getOrDefault(AnswerMode.RETRIEVAL)
                } else if (selectedModelId != null) {
                    // 已有本地模型且用户没选过：默认为本地生成，开箱即用
                    AnswerMode.LOCAL
                } else {
                    AnswerMode.RETRIEVAL
                }
                if (answerMode == AnswerMode.OLLAMA && !ollamaConfigured) answerMode = AnswerMode.RETRIEVAL

                documents = newStore.listDocuments()
            }
            initState = InitState.Ready
        } catch (t: Throwable) {
            initState = InitState.Failed(t.message ?: t.javaClass.simpleName)
        }
    }

    fun chooseAnswerMode(mode: AnswerMode) {
        answerMode = mode
        settings.answerMode = mode.name
    }

    // ------------------------------------------------------------------
    // 本地生成模型管理
    // ------------------------------------------------------------------
    fun refreshModels() {
        models = repository.list()
        selectedModelId = repository.selected()?.id
    }

    suspend fun downloadBuiltinModel() {
        if (modelDownloading) return
        modelDownloading = true
        modelProgress = 0f
        modelStatus = "正在准备下载默认模型…"
        try {
            withContext(Dispatchers.IO) {
                val target = File(repository.modelsDir, ModelRepository.BUILTIN_FILENAME)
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
                repository.registerName(ModelRepository.BUILTIN_ID, ModelRepository.BUILTIN_DISPLAY_NAME)
                repository.select(ModelRepository.BUILTIN_ID)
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
                val target = File(repository.modelsDir, "$id.gguf")
                val available = repository.modelsDir.usableSpace
                if (available > 0 && available < 64L * 1024 * 1024) {
                    throw IllegalArgumentException("手机空间不足（剩余 ${available / 1024 / 1024} MB）")
                }
                modelStatus = "正在复制 $sourceName…"
                app.contentResolver.openInputStream(uri)?.use { input ->
                    target.outputStream().use { output ->
                        val buffer = ByteArray(256 * 1024)
                        var copied = 0L
                        var lastShown = 0L
                        while (true) {
                            val count = input.read(buffer)
                            if (count <= 0) break
                            output.write(buffer, 0, count)
                            copied += count
                            if (copied - lastShown > 8L * 1024 * 1024) {
                                lastShown = copied
                                modelStatus = "已复制 ${copied / 1024 / 1024} MB…"
                            }
                        }
                    }
                } ?: throw IllegalStateException("无法读取所选模型文件")
                if (target.length() < 16L * 1024 * 1024) {
                    target.delete()
                    throw IllegalArgumentException("模型文件过小，可能不是有效的 GGUF 文件")
                }
                repository.registerName(id, sourceName.removeSuffix(".gguf"))
                repository.select(id)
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
        repository.select(id)
        closeGenerator()
        refreshModels()
        modelStatus = "已切换到 ${selectedModel?.displayName ?: id}"
    }

    suspend fun deleteModel(id: String) {
        if (busy) return
        withContext(Dispatchers.IO) {
            val model = models.firstOrNull { it.id == id } ?: return@withContext
            if (generatorPath == model.file.absolutePath) closeGenerator()
            repository.delete(model)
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
    // 知识文档
    // ------------------------------------------------------------------
    suspend fun importUris(uris: List<Uri>) {
        if (uris.isEmpty()) return
        val items = ArrayList<ImportSource>()
        for (uri in uris) {
            val name = displayName(uri)
            if (!name.endsWith(".txt", true) && !name.endsWith(".md", true)) {
                errorMessage = "仅支持 .txt 和 .md 文件：$name"
                continue
            }
            items.add(ImportSource(name = name, source = "导入：$name", uri = uri))
        }
        if (items.isNotEmpty()) importAll(items)
    }

    suspend fun importSample() {
        val text = runCatching {
            app.assets.open("samples/公司制度.md").bufferedReader(Charsets.UTF_8).use { it.readText() }
        }.getOrElse {
            errorMessage = "读取示例文档失败：${it.message}"
            return
        }
        importAll(listOf(ImportSource("公司制度.md", "示例：公司制度.md", text = text)))
    }

    suspend fun importPasted(name: String, text: String) {
        val cleanName = name.trim()
        if (cleanName.isEmpty() || cleanName.length > 255 ||
            cleanName.any { it == '/' || it == '\\' } ||
            (!cleanName.endsWith(".txt", true) && !cleanName.endsWith(".md", true))
        ) {
            errorMessage = "文件名无效，仅支持 .txt 和 .md"
            return
        }
        if (text.isBlank()) {
            errorMessage = "文本内容不能为空"
            return
        }
        if (text.toByteArray(Charsets.UTF_8).size > MAX_TEXT_BYTES) {
            errorMessage = "文本超过 2 MiB 限制"
            return
        }
        importAll(listOf(ImportSource(cleanName, "导入：$cleanName", text = text)))
    }

    suspend fun deleteDocument(source: String) = withContext(Dispatchers.IO) {
        try {
            store?.deleteDocument(source)
            documents = store?.listDocuments() ?: emptyList()
            status = "已删除 $source"
        } catch (t: Throwable) {
            errorMessage = "删除失败：${t.message ?: t.javaClass.simpleName}"
        }
    }

    private suspend fun importAll(items: List<ImportSource>) = withContext(Dispatchers.IO) {
        val kb = knowledgeBase
        if (kb == null) {
            errorMessage = "模型尚未就绪"
            return@withContext
        }
        busy = true
        val failures = ArrayList<String>()
        try {
            items.forEachIndexed { index, item ->
                status = "正在向量化 ${index + 1}/${items.size}：${item.name}"
                try {
                    val text = readText(item)
                    val count = kb.ingest(item.source, text)
                    status = "已导入 ${item.source}：$count 个文本块"
                } catch (t: Throwable) {
                    failures.add("${item.name}：${t.message ?: t.javaClass.simpleName}")
                }
            }
            documents = store?.listDocuments() ?: emptyList()
        } finally {
            busy = false
        }
        if (failures.isNotEmpty()) errorMessage = failures.joinToString("\n\n")
    }

    private fun readText(item: ImportSource): String {
        val raw = when {
            item.text != null -> item.text
            item.uri != null -> {
                val bytes = app.contentResolver.openInputStream(item.uri)?.use { it.readBytes() }
                    ?: throw IllegalStateException("无法读取文件：${item.name}")
                if (bytes.size > MAX_TEXT_BYTES) throw IllegalArgumentException("文件超过 2 MiB：${item.name}")
                String(bytes, Charsets.UTF_8)
            }
            else -> throw IllegalArgumentException("没有可导入的内容")
        }
        return raw.removePrefix("\uFEFF")
    }

    // ------------------------------------------------------------------
    // 问答
    // ------------------------------------------------------------------
    suspend fun ask(question: String) {
        val trimmed = question.trim()
        if (trimmed.isEmpty()) return
        val kb = knowledgeBase ?: run {
            errorMessage = "模型尚未就绪"
            return
        }
        when (answerMode) {
            AnswerMode.RETRIEVAL -> askRetrieval(trimmed, kb)
            AnswerMode.LOCAL -> askLocal(trimmed, kb)
            AnswerMode.OLLAMA -> askOllama(trimmed, kb)
        }
    }

    private suspend fun askRetrieval(question: String, kb: KnowledgeBase) {
        busy = true
        status = "正在检索…"
        try {
            val results = withContext(Dispatchers.Default) { kb.search(question, DEFAULT_TOP_K, null) }
            messages = messages + ChatMessage(question, null, results, null)
            status = if (results.isEmpty()) "没有检索到资料：知识库为空或问题不相关" else ""
        } catch (t: Throwable) {
            messages = messages + ChatMessage(question, null, emptyList(), t.message ?: t.javaClass.simpleName)
        } finally {
            busy = false
        }
    }

    private suspend fun askOllama(question: String, kb: KnowledgeBase) {
        busy = true
        status = "正在检索…"
        try {
            val results = withContext(Dispatchers.Default) { kb.search(question, DEFAULT_TOP_K, null) }
            var answer: String? = null
            var failure: String? = null
            if (ollamaConfigured) {
                status = "正在调用 Ollama 生成回答…"
                try {
                    answer = withContext(Dispatchers.IO) {
                        OllamaClient.generate(ollamaUrl, ollamaModel, question, results)
                    }
                } catch (t: Throwable) {
                    failure = "生成式回答失败：${t.message ?: t.javaClass.simpleName}"
                }
            } else {
                failure = "还没有配置 Ollama 模型"
            }
            messages = messages + ChatMessage(question, answer, results, failure)
            status = if (results.isEmpty()) "没有检索到资料" else ""
        } catch (t: Throwable) {
            messages = messages + ChatMessage(question, null, emptyList(), t.message ?: t.javaClass.simpleName)
        } finally {
            busy = false
        }
    }

    private suspend fun askLocal(question: String, kb: KnowledgeBase) {
        val model = selectedModel
        if (model == null) {
            errorMessage = "还没有本地生成模型：可在「设置」里下载默认模型，或导入手机中的 .gguf 模型"
            return
        }
        if (!LlamaBridge.available) {
            errorMessage = "llama.cpp 原生库不可用（当前 APK 只支持 arm64-v8a）"
            return
        }
        busy = true
        generating = true
        generatingQuestion = question
        streamingAnswer = ""
        status = "正在检索…"
        try {
            val results = withContext(Dispatchers.Default) { kb.search(question, DEFAULT_TOP_K, null) }
            if (results.isEmpty()) {
                messages = messages + ChatMessage(question, null, emptyList(), null)
                status = "没有检索到资料：知识库为空或问题不相关"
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
                ) { text ->
                    streamingAnswer = text
                }
            }
            messages = messages + ChatMessage(question, answer, results, null)
            status = ""
        } catch (t: Throwable) {
            val partial = streamingAnswer
            messages = messages + ChatMessage(
                question,
                partial,
                emptyList(),
                "本地生成失败：${t.message ?: t.javaClass.simpleName}",
            )
        } finally {
            generating = false
            generatingQuestion = null
            streamingAnswer = null
            busy = false
        }
    }

    fun stopGeneration() {
        generator?.cancel()
        status = "正在停止生成…"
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

    fun clearError() {
        errorMessage = null
    }

    // ------------------------------------------------------------------
    // 诊断自检
    // ------------------------------------------------------------------
    suspend fun runSelfTest(): String = withContext(Dispatchers.IO) {
        val kb = knowledgeBase
        val report = StringBuilder()
        try {
            report.appendLine("sqlite-vec = ${store?.vecVersion ?: "未加载"}")
            report.appendLine("model = ${embedder?.identity} / ${embedder?.dimensions} 维 / ready=${embedder?.isReady}")
            if (kb == null) {
                report.appendLine("knowledgeBase = null")
            } else {
                val sample = app.assets.open("samples/公司制度.md")
                    .bufferedReader(Charsets.UTF_8).use { it.readText() }
                val chunks = kb.ingest("示例：公司制度.md", sample)
                report.appendLine("ingest = 示例：公司制度.md，$chunks 个文本块")
                val results = kb.search("年假怎么申请？", DEFAULT_TOP_K, null)
                report.appendLine("search = 年假怎么申请？，${results.size} 条结果")
                results.forEachIndexed { index, result ->
                    val preview = result.text.take(30).replace("\n", " ")
                    report.appendLine("  [${index + 1}] ${result.source} #${result.chunkIndex} 距离=${formatDistance(result.distance)} 文本=$preview")
                }
                report.appendLine("documents = ${store?.listDocuments()}")

                val model = embedder
                if (model != null) {
                    val question = model.embedQuery("年假怎么申请？")
                    val leaveText = "员工入职满一年后，每年享有五天带薪年假。请至少提前三个工作日向直属主管提交申请，审批通过后方可休假。"
                    val expenseText = "员工应在费用发生后三十天内提交报销申请，并上传有效发票。单笔超过一千元的费用需要部门负责人审批。"
                    val leave = model.embedDocuments(listOf(leaveText)).first()
                    val expense = model.embedDocuments(listOf(expenseText)).first()
                    report.appendLine(
                        "similarity = 年假问题·年假段落=${dot(question, leave)}  vs  年假问题·报销段落=${dot(question, expense)}",
                    )
                }
            }
        } catch (t: Throwable) {
            report.appendLine("ERROR: ${t.javaClass.simpleName}: ${t.message}")
        }
        val text = report.toString()
        runCatching { File(app.filesDir, "selftest.txt").writeText(text) }
        Log.i("BgeRgaSelfTest", text)
        selfTestReport = text
        text
    }

    /** 本地生成模型自检：没有模型时先下载默认模型，再用示例资料生成回答。 */
    suspend fun runGenerationSelfTest(): String = withContext(Dispatchers.IO) {
        val report = StringBuilder()
        try {
            report.appendLine("llama.cpp = ${LlamaBridge.version()} / available=${LlamaBridge.available}")
            refreshModels()
            var model = selectedModel
            if (model == null) {
                report.appendLine("没有本地模型，开始下载默认模型…")
                downloadBuiltinModel()
                refreshModels()
                model = selectedModel
            }
            if (model == null) error("模型仍不可用")
            report.appendLine("model = ${model.displayName} / ${model.sizeMb} MB / ${model.file.absolutePath}")
            var results = listOf(
                io.github.csharphuang2024.bgeargaandroid.data.SearchResult(
                    source = "示例：公司制度.md",
                    chunkIndex = 0,
                    text = "员工入职满一年后，每年享有五天带薪年假。请至少提前三个工作日向直属主管提交申请，审批通过后方可休假。",
                    distance = 0.0,
                ),
            )
            val kb = knowledgeBase
            if (kb != null) {
                val sample = app.assets.open("samples/公司制度.md")
                    .bufferedReader(Charsets.UTF_8).use { it.readText() }
                val chunks = kb.ingest("示例：公司制度.md", sample)
                results = kb.search("年假怎么申请？", DEFAULT_TOP_K, null)
                report.appendLine("rag = $chunks 个文本块，检索命中 ${results.size} 条")
                results.firstOrNull()?.let {
                    report.appendLine("hit = ${it.source} #${it.chunkIndex} 距离=${formatDistance(it.distance)}")
                }
            }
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

    /** 下载自检：触发默认模型下载并报告结果（用于验证 App 内下载链路）。 */
    suspend fun runDownloadSelfTest(): String = withContext(Dispatchers.IO) {
        val report = StringBuilder()
        try {
            downloadBuiltinModel()
            report.appendLine("status = ${modelStatus}")
            report.appendLine("progress = ${(modelProgress * 100).toInt()}%")
            val file = File(repository.modelsDir, ModelRepository.BUILTIN_FILENAME)
            report.appendLine("file = ${file.absolutePath} size=${file.length()}")
            report.appendLine("models = ${models.map { it.displayName + ":" + it.sizeMb + "MB" }}")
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

    // ------------------------------------------------------------------
    // 工具
    // ------------------------------------------------------------------
    private fun displayName(uri: Uri): String {
        var name = uri.lastPathSegment?.substringAfterLast('/') ?: "未命名.txt"
        runCatching {
            app.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val value = cursor.getString(0)
                        if (!value.isNullOrBlank()) name = value
                    }
                }
        }
        if (name.isBlank()) name = "未命名.txt"
        return name
    }

    private fun sanitize(name: String): String {
        val cleaned = name.replace(Regex("[^A-Za-z0-9\\u4e00-\\u9fa5._-]"), "_").take(40)
        return if (cleaned.isBlank()) "model" else cleaned
    }

    companion object {
        private const val MAX_TEXT_BYTES = 2 * 1024 * 1024
    }
}
