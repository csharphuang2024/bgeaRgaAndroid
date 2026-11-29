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
 * 基于 SQLite + [sqlite-vec](https://github.com/asg017/sqlite-vec) 的向量库，表结构与 Python 版完全一致：
 *
 * ```sql
 * CREATE TABLE metadata (key TEXT PRIMARY KEY, value TEXT NOT NULL);
 * CREATE TABLE chunks (id INTEGER PRIMARY KEY, source TEXT NOT NULL, chunk_index INTEGER NOT NULL,
 *                      text TEXT NOT NULL, UNIQUE(source, chunk_index));
 * CREATE VIRTUAL TABLE chunk_vectors USING vec0(embedding float[512]);
 * ```
 *
 * 系统自带的 Android SQLite 不允许 `load_extension()`，所以这里使用打包的
 * requery/sqlite-android（libsqlite3x.so）以及 sqlite-vec 官方 Android aarch64 扩展
 * （libsqlitevec.so，入口 `sqlite3_vec_init`）。
 */
class SqliteVecStore(
    private val databasePath: String,
    private val modelIdentity: String,
    private val dimensions: Int,
    private val nativeLibraryDir: String,
) : VectorStore {

    /** sqlite-vec 版本号（来自 `vec_version()`）。 */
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
            throw IllegalStateException(
                "无法打开数据库或加载 sqlite-vec 扩展：${t.message}",
                t,
            )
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
                "CREATE TABLE IF NOT EXISTS chunks (id INTEGER PRIMARY KEY, source TEXT NOT NULL, " +
                    "chunk_index INTEGER NOT NULL, text TEXT NOT NULL, UNIQUE(source, chunk_index))",
            )
            opened.execSQL(
                "CREATE VIRTUAL TABLE IF NOT EXISTS chunk_vectors USING vec0(embedding float[$dimensions])",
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
        Log.i(TAG, "已写入 $source：${chunks.size} 个文本块")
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
        val sql = "SELECT c.source, c.chunk_index, c.text, v.distance " +
            "FROM (SELECT rowid, distance FROM chunk_vectors WHERE embedding MATCH $literal AND k = $limit) AS v " +
            "JOIN chunks AS c ON c.id = v.rowid ORDER BY v.distance, c.id"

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
                        ),
                    )
                }
            }
        }
        return results
    }

    override fun close() {
        runCatching { db.close() }
    }

    // ------------------------------------------------------------------
    // 向量工具
    // ------------------------------------------------------------------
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

    /** float32 小端 blob，对应 Python 的 `sqlite_vec.serialize_float32`。 */
    private fun toBlob(vector: FloatArray): ByteArray {
        val buffer = ByteBuffer.allocate(vector.size * Float.SIZE_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        for (value in vector) buffer.putFloat(value)
        return buffer.array()
    }

    /** 直接把向量写成 SQL blob 字面量，避免 rawQuery 只能绑定字符串的问题。 */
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
