package io.github.csharphuang2024.bgeargaandroid.data

import android.webkit.MimeTypeMap
import java.io.File
import java.util.Locale

/** 文档类型：决定展示方式与文本抽取方式。 */
enum class DocumentKind(val label: String, val badge: String) {
    TEXT("文本", "文"),
    PDF("PDF", "PDF"),
    WORD("Word", "W"),
    EXCEL("Excel", "X"),
    PPT("PPT", "P"),
    IMAGE("图片", "图"),
    VIDEO("视频", "影"),
    AUDIO("音频", "音"),
    OTHER("其他", "?");

    val textLike: Boolean
        get() = this == TEXT || this == PDF || this == WORD || this == EXCEL || this == PPT

    companion object {
        fun fromName(name: String): DocumentKind {
            val ext = name.substringAfterLast('.', "").lowercase(Locale.US)
            return when (ext) {
                "txt", "md", "markdown", "csv", "json", "xml", "html", "htm", "log", "ini", "cfg" -> TEXT
                "pdf" -> PDF
                "doc", "docx" -> WORD
                "xls", "xlsx" -> EXCEL
                "ppt", "pptx" -> PPT
                "jpg", "jpeg", "png", "gif", "webp", "bmp", "heic", "heif" -> IMAGE
                "mp4", "mkv", "mov", "avi", "webm", "3gp", "m4v" -> VIDEO
                "mp3", "wav", "m4a", "aac", "flac", "ogg", "amr", "opus" -> AUDIO
                else -> OTHER
            }
        }

        fun fromRaw(raw: String?): DocumentKind =
            runCatching { valueOf(raw.orEmpty()) }.getOrDefault(OTHER)
    }
}

data class DocumentRecord(
    val id: Long,
    val source: String,
    val displayName: String,
    val kind: DocumentKind,
    val mime: String,
    val filePath: String?,
    val contentHash: String,
    val sizeBytes: Long,
    val chunkCount: Int,
    val createdAt: Long,
) {
    val sizeText: String
        get() = when {
            sizeBytes >= 1024L * 1024L -> String.format(Locale.US, "%.1f MB", sizeBytes / 1024.0 / 1024.0)
            sizeBytes >= 1024L -> String.format(Locale.US, "%.0f KB", sizeBytes / 1024.0)
            else -> "$sizeBytes B"
        }

    fun file(): File? = filePath?.let { File(it) }
}

data class PagedDocuments(
    val items: List<DocumentRecord>,
    val total: Int,
    val page: Int,
    val pageSize: Int,
) {
    val pageCount: Int get() = if (total <= 0) 1 else (total + pageSize - 1) / pageSize
    val hasPrev: Boolean get() = page > 1
    val hasNext: Boolean get() = page < pageCount
}

data class ChunkRecord(val index: Int, val text: String)

data class DocumentPreview(
    val document: DocumentRecord,
    val chunks: List<ChunkRecord>,
    val page: Int,
    val pageSize: Int,
    val totalChunks: Int,
) {
    val pageCount: Int get() = if (totalChunks <= 0) 1 else (totalChunks + pageSize - 1) / pageSize
    val hasPrev: Boolean get() = page > 1
    val hasNext: Boolean get() = page < pageCount
}

/** 一次导入的结果。 */
data class ImportOutcome(
    val document: DocumentRecord,
    val chunks: Int,
    val updated: Boolean,
    val message: String,
)

data class ConversationSummary(
    val id: Long,
    val title: String,
    val messageCount: Int,
    val updatedAt: Long,
)

fun mimeOf(name: String, fallbackKind: DocumentKind = DocumentKind.fromName(name)): String {
    val ext = name.substringAfterLast('.', "").lowercase(Locale.US)
    val fromMap = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
    if (fromMap != null) return fromMap
    return when (fallbackKind) {
        DocumentKind.PDF -> "application/pdf"
        DocumentKind.WORD -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
        DocumentKind.EXCEL -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
        DocumentKind.PPT -> "application/vnd.openxmlformats-officedocument.presentationml.presentation"
        DocumentKind.IMAGE -> "image/*"
        DocumentKind.VIDEO -> "video/*"
        DocumentKind.AUDIO -> "audio/*"
        DocumentKind.TEXT -> "text/plain"
        else -> "application/octet-stream"
    }
}
