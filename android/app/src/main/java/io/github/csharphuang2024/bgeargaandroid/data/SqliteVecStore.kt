package io.github.csharphuang2024.bgeargaandroid.data

import android.util.Log
import io.requery.android.database.sqlite.SQLiteCustomExtension
import io.requery.android.database.sqlite.SQLiteDatabase
import io.requery.android.database.sqlite.SQLiteDatabaseConfiguration
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sqrt

/**
 * SQLite + sqlite-vec 向量库，同时承担文档元数据与对话历史的持久化。
 *
 * 表结构与 Python 版保持一致（metadata / chunks / chunk_vectors），
 * 另外新增 documents（文档元数据，含文件路径、哈希、类型）与 conversations（对话历史）。
 */
class SqliteVecStore(
    private val databasePath: String,
    private val modelIdentity: String,
    private val dimensions: Int,
    private val nativeLibraryDir: String,
) : VectorStore {

    var vecVersion: String = "unknown"
        private set

    private val db: SQLiteDatabase = openDatabase()

    private fun openDatabase(): SQLiteDatabase {
        require(dimensions > 0 && modelIdentity.isNotBlank()) { "模型标识和向量维度不能为空" }
        val extensionFile = File(nativeLibraryDir, EXTENSION_LIBRARY)
        if (!extensionFile.isFile) {
            error("找不到 sqlite-vec 扩展：${extensionFile.absolutePath}")
        }

        val configuration = SQLiteDatabaseConfiguration(
            databasePath,
            SQLiteDatabase.CREATE_IF_NECESSARY or SQLiteDatabase.ENABLE_WRITE_AHEAD_LOGGING,
        )
        configuration.customExtensions.add(
            SQLiteCustomExtension(extensionFile.absolutePath, EXTENSION_ENTRY_POINT),
        )

        val opened = try {
            SQLiteDatabase.openDatabase(configuration, null, null)
        } catch (t: Throwable) {
            throw IllegalStateException("无法打开数据库或加载 sqlite-vec 扩展：${t.message}", t)
        }

        try {
            opened.execSQL("PRAGMA foreign_keys = ON")
            opened.execSQL(
                "CREATE TABLE IF NOT EXISTS metadata (key TEXT PRIMARY KEY, value TEXT NOT NULL)",
            )
            val metadata = LinkedHashMap<String, String>()
            opened.rawQuery("SELECT key, value FROM metadata", null).use { cursor ->
                while (cursor.moveToNext()) metadata[cursor.getString(0)] = cursor.getString(1)
            }
            val expected = linkedMapOf("model" to modelIdentity, "dimensions" to dimensions.toString())
            if (metadata.isNotEmpty() && metadata != expected) {
                throw IllegalStateException(
                    "数据库模型配置不匹配：已有 $metadata，当前 $expected；请使用新数据库或重建索引",
                )
            }
            if (metadata.isEmpty()) {
                opened.beginTransaction()
                try {
                    for ((key, value) in expected) {
                        opened.execSQL("INSERT INTO metadata(key, value) VALUES (?, ?)", arrayOf<Any?>(key, value))
                    }
                    opened.setTransactionSuccessful()
                } finally {
                    opened.endTransaction()
                }
            }

            opened.execSQL(
                "CREATE TABLE IF NOT EXISTS documents (" +
                    "id INTEGER PRIMARY KEY AUTOINCREMENT, " +
                    "source TEXT NOT NULL UNIQUE, " +
                    "display_name TEXT NOT NULL, " +
                    "kind TEXT NOT NULL, " +
                    "mime TEXT NOT NULL, " +
                    "file_path TEXT, " +
                    "content_hash TEXT NOT NULL DEFAULT '', " +
                    "size_bytes INTEGER NOT NULL DEFAULT 0, " +
                    "chunk_count INTEGER NOT NULL DEFAULT 0, " +
                    "created_at INTEGER NOT NULL)",
            )
            opened.execSQL("CREATE INDEX IF NOT EXISTS idx_documents_name ON documents(display_name)")
            opened.execSQL(
                "CREATE TABLE IF NOT EXISTS conversations (" +
                    "id INTEGER PRIMARY KEY AUTOINCREMENT, " +
                    "title TEXT NOT NULL, " +
                    "messages_json TEXT NOT NULL DEFAULT '[]', " +
                    "created_at INTEGER NOT NULL, " +
                    "updated_at INTEGER NOT NULL)",
            )
            opened.execSQL(
                "CREATE TABLE IF NOT EXISTS chunks (id INTEGER PRIMARY KEY, source TEXT NOT NULL, " +
                    "chunk_index INTEGER NOT NULL, text TEXT NOT NULL, UNIQUE(source, chunk_index))",
            )
            opened.execSQL(
                "CREATE VIRTUAL TABLE IF NOT EXISTS chunk_vectors USING vec0(embedding float[$dimensions])",
            )
            // 为旧版本数据库里已有的来源补一条文档记录
            opened.execSQL(
                "INSERT OR IGNORE INTO documents(source, display_name, kind, mime, content_hash, size_bytes, chunk_count, created_at) " +
                    "SELECT source, source, 'TEXT', 'text/plain', '', 0, COUNT(*), CAST(strftime('%s','now') AS INTEGER) * 1000 " +
                    "FROM chunks GROUP BY source",
            )

            opened.rawQuery("SELECT vec_version()", null).use { cursor ->
                if (cursor.moveToFirst()) vecVersion = cursor.getString(0)
            }
            opened.rawQuery("SELECT count(*) FROM chunk_vectors", null).use { cursor ->
                if (!cursor.moveToFirst()) error("sqlite-vec 自检失败：无法查询 chunk_vectors")
            }
            return opened
        } catch (t: Throwable) {
            runCatching { opened.close() }
            throw if (t is IllegalStateException) t else IllegalStateException(
                "sqlite-vec 初始化失败：${t.message}",
                t,
            )
        }
    }

    // ------------------------------------------------------------------
    // 文档与向量
    // ------------------------------------------------------------------
    override fun listDocuments(): List<DocumentInfo> {
        val documents = ArrayList<DocumentInfo>()
        db.rawQuery(
            "SELECT source, COUNT(*) FROM chunks GROUP BY source ORDER BY source",
            null,
        ).use { cursor ->
            while (cursor.moveToNext()) {
                documents.add(DocumentInfo(cursor.getString(0), cursor.getInt(1)))
            }
        }
        return documents
    }

    override fun replaceDocument(source: String, chunks: List<String>, vectors: List<FloatArray>) {
        require(source.isNotBlank() && chunks.isNotEmpty() && chunks.size == vectors.size) {
            "来源、文本块和等数量的向量不能为空"
        }
        require(chunks.none { it.isBlank() }) { "文本块不能为空" }
        val blobs = vectors.map { toBlob(normalize(it)) }

        db.beginTransaction()
        try {
            db.execSQL(
                "DELETE FROM chunk_vectors WHERE rowid IN (SELECT id FROM chunks WHERE source = ?)",
                arrayOf<Any?>(source),
            )
            db.execSQL("DELETE FROM chunks WHERE source = ?", arrayOf<Any?>(source))

            val insertChunk = db.compileStatement(
                "INSERT INTO chunks(source, chunk_index, text) VALUES (?, ?, ?)",
            )
            val insertVector = db.compileStatement(
                "INSERT INTO chunk_vectors(rowid, embedding) VALUES (?, ?)",
            )
            try {
                chunks.forEachIndexed { index, chunk ->
                    insertChunk.clearBindings()
                    insertChunk.bindString(1, source)
                    insertChunk.bindLong(2, index.toLong())
                    insertChunk.bindString(3, chunk)
                    val rowId = insertChunk.executeInsert()
                    if (rowId < 0) error("写入文本块失败：$source #$index")

                    insertVector.clearBindings()
                    insertVector.bindLong(1, rowId)
                    insertVector.bindBlob(2, blobs[index])
                    insertVector.execute()
                }
            } finally {
                runCatching { insertChunk.close() }
                runCatching { insertVector.close() }
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    override fun deleteDocument(source: String) {
        db.beginTransaction()
        try {
            db.execSQL(
                "DELETE FROM chunk_vectors WHERE rowid IN (SELECT id FROM chunks WHERE source = ?)",
                arrayOf<Any?>(source),
            )
            db.execSQL("DELETE FROM chunks WHERE source = ?", arrayOf<Any?>(source))
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    override fun search(vector: FloatArray, limit: Int, maxDistance: Double?): List<SearchResult> {
        require(limit > 0) { "检索数量必须大于 0" }
        if (maxDistance != null) {
            require(maxDistance.isFinite() && maxDistance >= 0) { "距离阈值必须为非负有限数值" }
        }
        val literal = blobLiteral(normalize(vector))
        val sql = "SELECT c.source, c.chunk_index, c.text, v.distance, " +
            "COALESCE(d.id, 0) AS doc_id, COALESCE(d.kind, 'OTHER') AS kind " +
            "FROM (SELECT rowid, distance FROM chunk_vectors WHERE embedding MATCH $literal AND k = $limit) AS v " +
            "JOIN chunks AS c ON c.id = v.rowid " +
            "LEFT JOIN documents AS d ON d.source = c.source " +
            "ORDER BY v.distance, c.id"

        val results = ArrayList<SearchResult>()
        db.rawQuery(sql, null).use { cursor ->
            while (cursor.moveToNext()) {
                val distance = cursor.getDouble(3)
                if (maxDistance == null || distance <= maxDistance) {
                    results.add(
                        SearchResult(
                            source = cursor.getString(0),
                            chunkIndex = cursor.getInt(1),
                            text = cursor.getString(2),
                            distance = distance,
                            documentId = cursor.getLong(4),
                            kind = cursor.getString(5),
                        ),
                    )
                }
            }
        }
        return results
    }

    // ------------------------------------------------------------------
    // 文档元数据（CRUD）
    // ------------------------------------------------------------------
    fun documents(page: Int, pageSize: Int, query: String): PagedDocuments {
        val safeSize = pageSize.coerceIn(1, 100)
        val where: String
        val args: MutableList<String> = ArrayList()
        if (query.isNotBlank()) {
            where = " WHERE display_name LIKE ?"
            args.add("%${query.trim()}%")
        } else {
            where = ""
        }
        val total = db.rawQuery("SELECT COUNT(*) FROM documents$where", args.toTypedArray()).use { cursor ->
            if (cursor.moveToFirst()) cursor.getInt(0) else 0
        }
        val pageCount = if (total <= 0) 1 else (total + safeSize - 1) / safeSize
        val safePage = page.coerceIn(1, pageCount)
        val offset = (safePage - 1) * safeSize
        val rows = ArrayList<DocumentRecord>()
        val queryArgs = args.toMutableList()
        queryArgs.add(safeSize.toString())
        queryArgs.add(offset.toString())
        db.rawQuery(
            "SELECT id, source, display_name, kind, mime, file_path, content_hash, size_bytes, chunk_count, created_at " +
                "FROM documents$where ORDER BY created_at DESC, id DESC LIMIT ? OFFSET ?",
            queryArgs.toTypedArray(),
        ).use { cursor ->
            while (cursor.moveToNext()) rows.add(readDocument(cursor))
        }
        return PagedDocuments(rows, total, safePage, safeSize)
    }

    fun allDocuments(): List<DocumentRecord> {
        val rows = ArrayList<DocumentRecord>()
        db.rawQuery(
            "SELECT id, source, display_name, kind, mime, file_path, content_hash, size_bytes, chunk_count, created_at " +
                "FROM documents ORDER BY created_at DESC, id DESC",
            null,
        ).use { cursor ->
            while (cursor.moveToNext()) rows.add(readDocument(cursor))
        }
        return rows
    }

    fun documentById(id: Long): DocumentRecord? = db.rawQuery(
        "SELECT id, source, display_name, kind, mime, file_path, content_hash, size_bytes, chunk_count, created_at " +
            "FROM documents WHERE id = ?",
        arrayOf(id.toString()),
    ).use { cursor -> if (cursor.moveToFirst()) readDocument(cursor) else null }

    fun documentBySource(source: String): DocumentRecord? = db.rawQuery(
        "SELECT id, source, display_name, kind, mime, file_path, content_hash, size_bytes, chunk_count, created_at " +
            "FROM documents WHERE source = ?",
        arrayOf(source),
    ).use { cursor -> if (cursor.moveToFirst()) readDocument(cursor) else null }

    fun documentsByName(displayName: String): List<DocumentRecord> {
        val rows = ArrayList<DocumentRecord>()
        db.rawQuery(
            "SELECT id, source, display_name, kind, mime, file_path, content_hash, size_bytes, chunk_count, created_at " +
                "FROM documents WHERE display_name = ? ORDER BY created_at DESC",
            arrayOf(displayName),
        ).use { cursor ->
            while (cursor.moveToNext()) rows.add(readDocument(cursor))
        }
        return rows
    }

    fun insertDocument(document: DocumentRecord): Long {
        val statement = db.compileStatement(
            "INSERT INTO documents(source, display_name, kind, mime, file_path, content_hash, size_bytes, chunk_count, created_at) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
        )
        return try {
            statement.bindString(1, document.source)
            statement.bindString(2, document.displayName)
            statement.bindString(3, document.kind.name)
            statement.bindString(4, document.mime)
            if (document.filePath != null) statement.bindString(5, document.filePath) else statement.bindNull(5)
            statement.bindString(6, document.contentHash)
            statement.bindLong(7, document.sizeBytes)
            statement.bindLong(8, document.chunkCount.toLong())
            statement.bindLong(9, document.createdAt)
            statement.executeInsert()
        } finally {
            runCatching { statement.close() }
        }
    }

    fun updateDocumentContent(
        id: Long,
        contentHash: String,
        sizeBytes: Long,
        filePath: String?,
        chunkCount: Int,
        kind: DocumentKind,
        mime: String,
    ) {
        val statement = db.compileStatement(
            "UPDATE documents SET content_hash = ?, size_bytes = ?, file_path = ?, chunk_count = ?, kind = ?, mime = ? WHERE id = ?",
        )
        try {
            statement.bindString(1, contentHash)
            statement.bindLong(2, sizeBytes)
            if (filePath != null) statement.bindString(3, filePath) else statement.bindNull(3)
            statement.bindLong(4, chunkCount.toLong())
            statement.bindString(5, kind.name)
            statement.bindString(6, mime)
            statement.bindLong(7, id)
            statement.execute()
        } finally {
            runCatching { statement.close() }
        }
    }

    fun renameDocument(id: Long, displayName: String) {
        db.execSQL(
            "UPDATE documents SET display_name = ? WHERE id = ?",
            arrayOf<Any?>(displayName, id),
        )
    }

    fun deleteDocumentRecord(id: Long): DocumentRecord? {
        val document = documentById(id) ?: return null
        db.beginTransaction()
        try {
            db.execSQL(
                "DELETE FROM chunk_vectors WHERE rowid IN (SELECT id FROM chunks WHERE source = ?)",
                arrayOf<Any?>(document.source),
            )
            db.execSQL("DELETE FROM chunks WHERE source = ?", arrayOf<Any?>(document.source))
            db.execSQL("DELETE FROM documents WHERE id = ?", arrayOf<Any?>(id))
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        return document
    }

    fun chunksOf(documentId: Long, page: Int, pageSize: Int): List<ChunkRecord> {
        val safeSize = pageSize.coerceIn(1, 100)
        val offset = ((page - 1).coerceAtLeast(0)) * safeSize
        val rows = ArrayList<ChunkRecord>()
        db.rawQuery(
            "SELECT chunk_index, text FROM chunks WHERE source = (SELECT source FROM documents WHERE id = ?) " +
                "ORDER BY chunk_index LIMIT ? OFFSET ?",
            arrayOf(documentId.toString(), safeSize.toString(), offset.toString()),
        ).use { cursor ->
            while (cursor.moveToNext()) rows.add(ChunkRecord(cursor.getInt(0), cursor.getString(1)))
        }
        return rows
    }

    fun chunkCountOf(documentId: Long): Int = db.rawQuery(
        "SELECT COUNT(*) FROM chunks WHERE source = (SELECT source FROM documents WHERE id = ?)",
        arrayOf(documentId.toString()),
    ).use { cursor -> if (cursor.moveToFirst()) cursor.getInt(0) else 0 }

    // ------------------------------------------------------------------
    // 对话历史
    // ------------------------------------------------------------------
    fun conversations(): List<ConversationSummary> {
        val rows = ArrayList<ConversationSummary>()
        db.rawQuery(
            "SELECT id, title, messages_json, updated_at FROM conversations ORDER BY updated_at DESC",
            null,
        ).use { cursor ->
            while (cursor.moveToNext()) {
                val messages = ChatJson.decode(cursor.getString(2))
                rows.add(
                    ConversationSummary(
                        id = cursor.getLong(0),
                        title = cursor.getString(1),
                        messageCount = messages.size,
                        updatedAt = cursor.getLong(3),
                    ),
                )
            }
        }
        return rows
    }

    fun createConversation(title: String): Long {
        val now = System.currentTimeMillis()
        val statement = db.compileStatement(
            "INSERT INTO conversations(title, messages_json, created_at, updated_at) VALUES (?, '[]', ?, ?)",
        )
        return try {
            statement.bindString(1, title.ifBlank { "新对话" })
            statement.bindLong(2, now)
            statement.bindLong(3, now)
            statement.executeInsert()
        } finally {
            runCatching { statement.close() }
        }
    }

    fun conversationMessages(id: Long): List<ChatMessage> = db.rawQuery(
        "SELECT messages_json FROM conversations WHERE id = ?",
        arrayOf(id.toString()),
    ).use { cursor -> if (cursor.moveToFirst()) ChatJson.decode(cursor.getString(0)) else emptyList() }

    fun appendMessage(conversationId: Long, message: ChatMessage) {
        db.beginTransaction()
        try {
            val existing = conversationMessages(conversationId).toMutableList()
            existing.add(message)
            val title = if (existing.size == 1) ChatJson.previewTitle(existing) else conversationTitle(conversationId)
            val now = System.currentTimeMillis()
            val statement = db.compileStatement(
                "UPDATE conversations SET messages_json = ?, title = ?, updated_at = ? WHERE id = ?",
            )
            try {
                statement.bindString(1, ChatJson.encode(existing))
                statement.bindString(2, title)
                statement.bindLong(3, now)
                statement.bindLong(4, conversationId)
                statement.execute()
            } finally {
                runCatching { statement.close() }
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun renameConversation(id: Long, title: String) {
        db.execSQL(
            "UPDATE conversations SET title = ? WHERE id = ?",
            arrayOf<Any?>(title, id),
        )
    }

    fun deleteConversation(id: Long) {
        db.execSQL("DELETE FROM conversations WHERE id = ?", arrayOf<Any?>(id))
    }

    private fun conversationTitle(id: Long): String = db.rawQuery(
        "SELECT title FROM conversations WHERE id = ?",
        arrayOf(id.toString()),
    ).use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else "新对话" }

    override fun close() {
        runCatching { db.close() }
    }

    // ------------------------------------------------------------------
    // 工具
    // ------------------------------------------------------------------
    private fun readDocument(cursor: android.database.Cursor): DocumentRecord = DocumentRecord(
        id = cursor.getLong(0),
        source = cursor.getString(1),
        displayName = cursor.getString(2),
        kind = DocumentKind.fromRaw(cursor.getString(3)),
        mime = cursor.getString(4),
        filePath = if (cursor.isNull(5)) null else cursor.getString(5),
        contentHash = cursor.getString(6),
        sizeBytes = cursor.getLong(7),
        chunkCount = cursor.getInt(8),
        createdAt = cursor.getLong(9),
    )

    private fun normalize(vector: FloatArray): FloatArray {
        require(vector.size == dimensions) {
            "向量维度不匹配：期望 $dimensions，实际 ${vector.size}"
        }
        var sum = 0.0
        for (value in vector) {
            require(value.isFinite()) { "向量包含非有限数值" }
            sum += value.toDouble() * value
        }
        val norm = sqrt(sum)
        require(norm.isFinite() && norm != 0.0) { "向量的模必须是非零有限数值" }
        val normalized = FloatArray(vector.size)
        for (index in vector.indices) normalized[index] = (vector[index] / norm).toFloat()
        return normalized
    }

    private fun toBlob(vector: FloatArray): ByteArray {
        val buffer = ByteBuffer.allocate(vector.size * Float.SIZE_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        for (value in vector) buffer.putFloat(value)
        return buffer.array()
    }

    private fun blobLiteral(vector: FloatArray): String {
        val blob = toBlob(vector)
        val hex = CharArray(blob.size * 2)
        val digits = HEX
        for (index in blob.indices) {
            val value = blob[index].toInt() and 0xFF
            hex[index * 2] = digits[value ushr 4]
            hex[index * 2 + 1] = digits[value and 0x0F]
        }
        return "X'${String(hex)}'"
    }

    companion object {
        private const val TAG = "SqliteVecStore"
        private const val EXTENSION_LIBRARY = "libsqlitevec.so"
        private const val EXTENSION_ENTRY_POINT = "sqlite3_vec_init"
        private const val HEX = "0123456789abcdef"
        const val SQLITE_VEC_VERSION = "0.1.6"

        fun databasePathOf(filesDir: File): File = File(filesDir, "knowledge.db")
    }
}
