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

/**
 * 应用状态与业务编排：加载模型 / 向量库、导入、删除、检索与可选的 Ollama 生成。
 * 所有耗时操作都切到 IO / Default 线程，Compose 只观察这里的 state。
 */
class AppController(context: Context) {

    private val app = context.applicationContext
    private val settings: AppSettings = AppSettings(app)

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
    var useOllama by mutableStateOf(false)
    var ollamaUrl by mutableStateOf(settings.ollamaUrl)
        private set
    var ollamaModel by mutableStateOf(settings.ollamaModel)
        private set

    private var embedder: BgeEmbedder? = null
    private var store: SqliteVecStore? = null
    private var knowledgeBase: KnowledgeBase? = null

    val ready: Boolean get() = initState is InitState.Ready
    val ollamaConfigured: Boolean get() = ollamaModel.isNotBlank()
    val databasePath: String get() = FilePaths.database(app).absolutePath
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
                documents = newStore.listDocuments()
            }
            initState = InitState.Ready
        } catch (t: Throwable) {
            initState = InitState.Failed(t.message ?: t.javaClass.simpleName)
        }
    }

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

    suspend fun ask(question: String) {
        val trimmed = question.trim()
        if (trimmed.isEmpty()) return
        val kb = knowledgeBase ?: run {
            errorMessage = "模型尚未就绪"
            return
        }
        busy = true
        status = "正在检索…"
        try {
            val results = withContext(Dispatchers.Default) {
                kb.search(trimmed, DEFAULT_TOP_K, null)
            }
            var answer: String? = null
            var failure: String? = null
            if (useOllama && ollamaConfigured) {
                status = "正在调用 Ollama 生成回答…"
                try {
                    answer = withContext(Dispatchers.IO) {
                        OllamaClient.generate(ollamaUrl, ollamaModel, trimmed, results)
                    }
                } catch (t: Throwable) {
                    failure = "生成式回答失败：${t.message ?: t.javaClass.simpleName}"
                }
            }
            messages = messages + ChatMessage(trimmed, answer, results, failure)
            status = if (results.isEmpty()) "没有检索到资料：知识库为空或问题不相关" else ""
        } catch (t: Throwable) {
            messages = messages + ChatMessage(
                trimmed,
                null,
                emptyList(),
                t.message ?: t.javaClass.simpleName,
            )
            status = ""
        } finally {
            busy = false
        }
    }

    /**
     * 诊断自检：导入示例文档 → 用中文问题检索 → 输出 sqlite-vec 版本、命中与距离。
     * 结果写入 files/selftest.txt 并输出 logcat，便于在没有界面的环境里验证整条链路。
     */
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
                    report.appendLine("similarity = 年假问题·年假段落=${dot(question, leave)}  vs  年假问题·报销段落=${dot(question, expense)}")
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

    private fun dot(a: FloatArray, b: FloatArray): String {
        var sum = 0.0
        for (i in a.indices) sum += a[i].toDouble() * b[i]
        return String.format(java.util.Locale.US, "%.4f", sum)
    }

    /** 保存 Ollama 配置（同时刷新可观察状态）。 */
    fun saveOllamaConfig(url: String, model: String) {
        settings.ollamaUrl = url
        settings.ollamaModel = model
        ollamaUrl = settings.ollamaUrl
        ollamaModel = settings.ollamaModel
        if (ollamaModel.isBlank()) useOllama = false
    }

    fun clearError() {
        errorMessage = null
    }

    // ------------------------------------------------------------------
    // 内部工具
    // ------------------------------------------------------------------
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

    private object FilePaths {
        fun database(context: Context) = SqliteVecStore.databasePathOf(context.filesDir)
    }

    companion object {
        private const val MAX_TEXT_BYTES = 2 * 1024 * 1024
    }
}
