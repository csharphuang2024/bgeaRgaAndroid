package io.github.csharphuang2024.bgeargaandroid.mcp

import android.util.Base64
import android.util.Log
import fi.iki.elonen.NanoHTTPD
import io.github.csharphuang2024.bgeargaandroid.data.AppSettings
import io.github.csharphuang2024.bgeargaandroid.data.DocumentRecord
import io.github.csharphuang2024.bgeargaandroid.data.KnowledgeRepository
import io.github.csharphuang2024.bgeargaandroid.data.SearchResult
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

/**
 * 本地 MCP（Model Context Protocol）服务：HTTP + JSON-RPC 2.0，Stateless Streamable HTTP。
 *
 * 默认只监听 127.0.0.1，需要在设置里勾选「允许局域网」才会监听 0.0.0.0；
 * 所有请求需带 Authorization: Bearer <token>（或 ?token=）。
 *
 * 暴露的工具（tools/call）用于维护知识库：
 * kb_search / kb_ask / kb_list_documents / kb_get_document / kb_preview_document /
 * kb_ingest_text / kb_ingest_base64 / kb_delete_document / kb_rename_document / kb_stats
 */
class McpHttpServer(
    host: String?,
    port: Int,
    private val repository: KnowledgeRepository,
    private val token: String,
) : NanoHTTPD(host, port) {

    override fun serve(session: IHTTPSession): Response {
        if (session.method == Method.OPTIONS) {
            return withCors(newFixedLengthResponse(Response.Status.NO_CONTENT, "text/plain", ""))
        }
        val path = session.uri.substringBefore('?')
        if (path == "/health") {
            val body = JSONObject()
                .put("ok", true)
                .put("service", "bgeaRgaAndroid-mcp")
                .put("version", "1.2.0")
                .toString()
            return withCors(newFixedLengthResponse(Response.Status.OK, "application/json", body))
        }
        if (path != "/mcp") {
            return json(Response.Status.NOT_FOUND, JSONObject().put("error", "not found").toString())
        }
        if (!authorized(session)) {
            return json(Response.Status.UNAUTHORIZED, JSONObject().put("error", "invalid or missing token").toString())
        }
        if (session.method == Method.DELETE) {
            return json(Response.Status.OK, JSONObject().put("ok", true).toString())
        }
        if (session.method != Method.POST) {
            return json(Response.Status.METHOD_NOT_ALLOWED, JSONObject().put("error", "use POST /mcp").toString())
        }
        val body = readBody(session)
        if (body.isNullOrBlank()) {
            return json(Response.Status.BAD_REQUEST, JSONObject().put("error", "empty body").toString())
        }
        return try {
            val (response, notificationOnly) = handle(body)
            if (notificationOnly) {
                withCors(newFixedLengthResponse(Response.Status.ACCEPTED, "application/json", ""))
            } else {
                json(Response.Status.OK, response ?: "")
            }
        } catch (t: Throwable) {
            Log.w(TAG, "MCP 请求处理失败", t)
            json(Response.Status.OK, errorResponse(null, -32603, "internal error: ${t.message}").toString())
        }
    }

    private fun authorized(session: IHTTPSession): Boolean {
        val header = session.headers["authorization"]
        val fromHeader = if (header != null && header.startsWith("Bearer ", ignoreCase = true)) {
            header.substring(7).trim()
        } else {
            null
        }
        val provided = fromHeader ?: session.parameters["token"]?.firstOrNull() ?: return false
        return MessageDigest.isEqual(token.toByteArray(), provided.toByteArray())
    }

    private fun readBody(session: IHTTPSession): String? = runCatching {
        val length = session.headers["content-length"]?.toIntOrNull() ?: 0
        if (length <= 0 || length > MAX_BODY_BYTES) {
            null
        } else {
            val bytes = ByteArray(length)
            var read = 0
            val input = session.inputStream
            while (read < length) {
                val count = input.read(bytes, read, length - read)
                if (count <= 0) break
                read += count
            }
            String(bytes, 0, read, Charsets.UTF_8)
        }
    }.getOrNull()

    private fun handle(body: String): Pair<String?, Boolean> {
        val trimmed = body.trim()
        if (trimmed.startsWith("[")) {
            val array = JSONArray(trimmed)
            val responses = JSONArray()
            for (index in 0 until array.length()) {
                val request = array.optJSONObject(index) ?: continue
                val response = process(request)
                if (response != null) responses.put(JSONObject(response))
            }
            return if (responses.length() == 0) Pair(null, true) else Pair(responses.toString(), false)
        }
        val request = JSONObject(trimmed)
        val response = process(request)
        return if (response == null) Pair(null, true) else Pair(response, false)
    }

    private fun process(request: JSONObject): String? {
        val method = request.optString("method")
        val hasId = request.has("id")
        val id = if (hasId) request.opt("id") else null
        val params = request.optJSONObject("params") ?: JSONObject()
        if (!hasId) return null
        val result = when (method) {
            "initialize" -> JSONObject()
                .put("protocolVersion", params.optString("protocolVersion", "2024-11-05"))
                .put("capabilities", JSONObject().put("tools", JSONObject()))
                .put("serverInfo", JSONObject().put("name", "bgeaRgaAndroid").put("version", "1.2.0"))
            "ping" -> JSONObject()
            "tools/list" -> JSONObject().put("tools", tools())
            "resources/list" -> JSONObject().put("resources", JSONArray())
            "prompts/list" -> JSONObject().put("prompts", JSONArray())
            "tools/call" -> callTool(params)
            else -> return errorResponse(id, -32601, "method not found: $method").toString()
        }
        return JSONObject()
            .put("jsonrpc", "2.0")
            .put("id", id)
            .put("result", result)
            .toString()
    }

    private fun errorResponse(id: Any?, code: Int, message: String): JSONObject = JSONObject()
        .put("jsonrpc", "2.0")
        .put("id", id ?: JSONObject.NULL)
        .put("error", JSONObject().put("code", code).put("message", message))

    private fun callTool(params: JSONObject): JSONObject {
        val name = params.optString("name")
        val args = params.optJSONObject("arguments") ?: JSONObject()
        return try {
            val (text, structured) = runBlocking { dispatch(name, args) }
            JSONObject()
                .put("content", JSONArray().put(JSONObject().put("type", "text").put("text", text)))
                .put("structuredContent", structured)
                .put("isError", false)
        } catch (t: Throwable) {
            val message = t.message ?: t.javaClass.simpleName
            JSONObject()
                .put("content", JSONArray().put(JSONObject().put("type", "text").put("text", "调用失败：$message")))
                .put("isError", true)
        }
    }

    private suspend fun dispatch(name: String, args: JSONObject): Pair<String, JSONObject> {
        return when (name) {
            "kb_search", "kb_ask" -> {
                val query = args.optString(if (name == "kb_ask") "question" else "query")
                val topK = args.optInt("top_k", 3).coerceIn(1, 20)
                val results = repository.search(query, topK)
                val array = JSONArray()
                results.forEach { array.put(resultJson(it)) }
                val summary = results.mapIndexed { index, result ->
                    "[${index + 1}] ${result.source} #${result.chunkIndex} 距离=${String.format(java.util.Locale.US, "%.4f", result.distance)}\n${result.text.take(400)}"
                }.joinToString("\n\n").ifBlank { "未检索到资料" }
                Pair(
                    summary,
                    JSONObject().put("query", query).put("results", array),
                )
            }
            "kb_list_documents" -> {
                val page = args.optInt("page", 1)
                val pageSize = args.optInt("page_size", 20).coerceIn(1, 100)
                val query = args.optString("query", "")
                val paged = repository.documents(page, pageSize, query)
                val array = JSONArray()
                paged.items.forEach { array.put(documentJson(it)) }
                val summary = "共 ${paged.total} 个文档，第 ${paged.page}/${paged.pageCount} 页"
                Pair(
                    summary,
                    JSONObject()
                        .put("total", paged.total)
                        .put("page", paged.page)
                        .put("page_size", paged.pageSize)
                        .put("documents", array),
                )
            }
            "kb_get_document" -> {
                val document = repository.document(args.optLong("id"))
                if (document == null) {
                    Pair("文档不存在", JSONObject().put("found", false))
                } else {
                    Pair(documentSummary(document), JSONObject().put("document", documentJson(document)))
                }
            }
            "kb_preview_document" -> {
                val preview = repository.preview(
                    args.optLong("id"),
                    args.optInt("page", 1),
                    args.optInt("page_size", 5).coerceIn(1, 50),
                )
                if (preview == null) {
                    Pair("文档不存在", JSONObject().put("found", false))
                } else {
                    val chunks = JSONArray()
                    preview.chunks.forEach {
                        chunks.put(JSONObject().put("index", it.index).put("text", it.text))
                    }
                    Pair(
                        "第 ${preview.page}/${preview.pageCount} 页，共 ${preview.totalChunks} 块",
                        JSONObject()
                            .put("document", documentJson(preview.document))
                            .put("page", preview.page)
                            .put("page_count", preview.pageCount)
                            .put("total_chunks", preview.totalChunks)
                            .put("chunks", chunks),
                    )
                }
            }
            "kb_ingest_text" -> {
                val name = args.optString("name").ifBlank { "mcp-${System.currentTimeMillis()}.md" }
                val text = args.optString("text")
                if (text.isBlank()) error("text 不能为空")
                val outcome = repository.importText(name, text)
                Pair(
                    outcome.message,
                    JSONObject()
                        .put("document", documentJson(outcome.document))
                        .put("chunks", outcome.chunks)
                        .put("updated", outcome.updated),
                )
            }
            "kb_ingest_base64" -> {
                val name = args.optString("name").ifBlank { "mcp-${System.currentTimeMillis()}.bin" }
                val encoded = args.optString("content_base64")
                if (encoded.isBlank()) error("content_base64 不能为空")
                val bytes = Base64.decode(encoded, Base64.NO_WRAP)
                if (bytes.size > 30 * 1024 * 1024) error("文件超过 30 MB，请用 App 内导入")
                val outcome = repository.importBytes(name, bytes)
                Pair(
                    outcome.message,
                    JSONObject()
                        .put("document", documentJson(outcome.document))
                        .put("chunks", outcome.chunks)
                        .put("updated", outcome.updated),
                )
            }
            "kb_delete_document" -> {
                val id = args.optLong("id")
                val deleted = repository.deleteDocument(id)
                Pair(
                    if (deleted) "已删除文档 #$id" else "文档不存在或删除失败",
                    JSONObject().put("deleted", deleted),
                )
            }
            "kb_rename_document" -> {
                val id = args.optLong("id")
                val name = args.optString("name").trim()
                if (name.isBlank()) error("name 不能为空")
                val renamed = repository.renameDocument(id, name)
                Pair(
                    if (renamed) "已重命名为：$name" else "重命名失败",
                    JSONObject().put("renamed", renamed),
                )
            }
            "kb_stats" -> {
                val stats = repository.stats()
                val structured = JSONObject()
                for ((key, value) in stats) structured.put(key, value)
                Pair(stats.entries.joinToString("\n") { "${it.key}: ${it.value}" }, structured)
            }
            else -> error("未知工具：$name")
        }
    }

    private fun resultJson(result: SearchResult): JSONObject = JSONObject()
        .put("source", result.source)
        .put("chunk_index", result.chunkIndex)
        .put("distance", result.distance)
        .put("text", result.text)
        .put("document_id", result.documentId)
        .put("kind", result.kind)

    private fun documentJson(document: DocumentRecord): JSONObject = JSONObject()
        .put("id", document.id)
        .put("name", document.displayName)
        .put("source", document.source)
        .put("kind", document.kind.name)
        .put("label", document.kind.label)
        .put("mime", document.mime)
        .put("size", document.sizeBytes)
        .put("chunks", document.chunkCount)
        .put("created_at", document.createdAt)
        .put("hash", document.contentHash)

    private fun documentSummary(document: DocumentRecord): String =
        "#${document.id} ${document.displayName}（${document.kind.label}，${document.sizeText}，${document.chunkCount} 块）"

    private fun tools(): JSONArray {
        val array = JSONArray()
        array.put(
            tool(
                "kb_search",
                "在本地知识库中检索最相近的文本块（BGE + sqlite-vec）。",
                JSONObject()
                    .put("query", schema("string", "检索问题"))
                    .put("top_k", schema("integer", "返回条数，默认 3")),
                "query",
            ),
        )
        array.put(
            tool(
                "kb_ask",
                "同 kb_search，语义化别名（只做检索，不生成）。",
                JSONObject()
                    .put("question", schema("string", "用户问题"))
                    .put("top_k", schema("integer", "返回条数，默认 3")),
                "question",
            ),
        )
        array.put(
            tool(
                "kb_list_documents",
                "分页列出知识库文档。",
                JSONObject()
                    .put("page", schema("integer", "页码，从 1 开始"))
                    .put("page_size", schema("integer", "每页数量，默认 20"))
                    .put("query", schema("string", "按名称过滤")),
                null,
            ),
        )
        array.put(
            tool(
                "kb_get_document",
                "按 id 获取文档元数据。",
                JSONObject().put("id", schema("integer", "文档 id")),
                "id",
            ),
        )
        array.put(
            tool(
                "kb_preview_document",
                "分页读取文档的文本块（用于预览）。",
                JSONObject()
                    .put("id", schema("integer", "文档 id"))
                    .put("page", schema("integer", "页码"))
                    .put("page_size", schema("integer", "每页块数")),
                "id",
            ),
        )
        array.put(
            tool(
                "kb_ingest_text",
                "导入/更新一个文本文档。同名且内容哈希一致会重新索引，不同则追加为新文档。",
                JSONObject()
                    .put("name", schema("string", "文件名，如 制度.md"))
                    .put("text", schema("string", "UTF-8 文本内容")),
                "name,text",
            ),
        )
        array.put(
            tool(
                "kb_ingest_base64",
                "导入二进制文档（pdf/docx/xlsx/pptx/图片等），内容用 Base64 编码，上限 30 MB。",
                JSONObject()
                    .put("name", schema("string", "文件名（含扩展名）"))
                    .put("content_base64", schema("string", "Base64 内容")),
                "name,content_base64",
            ),
        )
        array.put(
            tool(
                "kb_delete_document",
                "删除文档及其所有文本块与向量。",
                JSONObject().put("id", schema("integer", "文档 id")),
                "id",
            ),
        )
        array.put(
            tool(
                "kb_rename_document",
                "重命名文档（只改显示名，不动向量）。",
                JSONObject()
                    .put("id", schema("integer", "文档 id"))
                    .put("name", schema("string", "新的显示名")),
                "id,name",
            ),
        )
        array.put(
            tool(
                "kb_stats",
                "知识库统计信息（文档数、模型、sqlite-vec、llama.cpp 版本）。",
                JSONObject(),
                null,
            ),
        )
        return array
    }

    private fun tool(name: String, description: String, properties: JSONObject, required: String?): JSONObject {
        val schema = JSONObject()
            .put("type", "object")
            .put("properties", properties)
        if (!required.isNullOrBlank()) {
            val requiredArray = JSONArray()
            required.split(",").forEach { requiredArray.put(it.trim()) }
            schema.put("required", requiredArray)
        }
        return JSONObject()
            .put("name", name)
            .put("description", description)
            .put("inputSchema", schema)
    }

    private fun schema(type: String, description: String): JSONObject =
        JSONObject().put("type", type).put("description", description)

    private fun json(status: Response.Status, body: String): Response =
        withCors(newFixedLengthResponse(status, "application/json; charset=utf-8", body))

    private fun withCors(response: Response): Response {
        response.addHeader("Access-Control-Allow-Origin", "*")
        response.addHeader("Access-Control-Allow-Headers", "Content-Type, Authorization, Mcp-Session-Id")
        response.addHeader("Access-Control-Allow-Methods", "POST, GET, DELETE, OPTIONS")
        return response
    }

    companion object {
        private const val TAG = "McpServer"
        private const val MAX_BODY_BYTES = 40 * 1024 * 1024
    }
}

/** 进程内 MCP 服务生命周期管理。 */
object McpServerManager {

    @Volatile private var server: McpHttpServer? = null

    @Volatile var status: String = "未启动"
        private set

    @Synchronized
    fun start(context: android.content.Context, repository: KnowledgeRepository, settings: AppSettings): Boolean {
        stop()
        if (!settings.mcpEnabled) {
            status = "已关闭（可在设置中开启）"
            return false
        }
        val host = if (settings.mcpLan) null else "127.0.0.1"
        return try {
            val created = McpHttpServer(host, settings.mcpPort, repository, settings.mcpToken)
            created.start(NanoHTTPD.SOCKET_READ_TIMEOUT, false)
            server = created
            status = "运行中：${host ?: "0.0.0.0"}:${settings.mcpPort}"
            true
        } catch (t: Throwable) {
            status = "启动失败：${t.message}"
            false
        }
    }

    @Synchronized
    fun stop() {
        runCatching { server?.stop() }
        server = null
        status = "已停止"
    }
}
