package io.github.csharphuang2024.bgeargaandroid.data

import android.content.Context
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.util.Log
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import java.io.File
import java.io.InputStream
import java.util.Collections
import java.util.zip.ZipFile

/**
 * 各格式的文本抽取（用于向量化检索）：
 * - TXT/MD：直接读取（最多 5 MB）
 * - PDF：PDFBox-Android（最多 200 页）
 * - DOCX/XLSX/PPTX：解包读取 OOXML 文本（不依赖 Apache POI）
 * - 图片/视频/音频：没有 OCR/语音识别，用文件名 + 尺寸/时长等元数据生成可检索文本
 */
object TextExtractor {

    private const val TAG = "TextExtractor"
    private const val MAX_TEXT_CHARS = 200_000
    private const val MAX_XML_BYTES = 12 * 1024 * 1024
    private const val MAX_ROWS = 3000
    private const val MAX_SLIDES = 100

    @Volatile private var pdfReady = false

    fun extract(context: Context, file: File, kind: DocumentKind, displayName: String): String {
        return runCatching {
            when (kind) {
                DocumentKind.TEXT -> readText(file)
                DocumentKind.PDF -> pdfText(context, file)
                DocumentKind.WORD -> docxText(file)
                DocumentKind.EXCEL -> xlsxText(file)
                DocumentKind.PPT -> pptxText(file)
                DocumentKind.IMAGE -> imageStub(file, displayName)
                DocumentKind.VIDEO -> videoStub(file, displayName)
                DocumentKind.AUDIO -> audioStub(file, displayName)
                DocumentKind.OTHER -> "$displayName\n（${kind.label}文件，${file.length() / 1024} KB）"
            }.trim().take(MAX_TEXT_CHARS)
        }.getOrElse {
            Log.w(TAG, "抽取失败：$displayName", it)
            "$displayName\n（${kind.label}文件，未能提取文本：${it.message}）"
        }
    }

    private fun readText(file: File): String =
        file.inputStream().use { readLimited(it, 5 * 1024 * 1024) }.removePrefix("\uFEFF")

    private fun pdfText(context: Context, file: File): String {
        if (!pdfReady) {
            PDFBoxResourceLoader.init(context.applicationContext)
            pdfReady = true
        }
        PDDocument.load(file).use { document ->
            val stripper = PDFTextStripper()
            stripper.startPage = 1
            stripper.endPage = minOf(document.numberOfPages, 200)
            return stripper.getText(document)
        }
    }

    private fun docxText(file: File): String = ZipFile(file).use { zip ->
        val entry = zip.getEntry("word/document.xml") ?: error("不是有效的 docx：缺少 word/document.xml")
        val xml = zip.getInputStream(entry).use { readLimited(it, MAX_XML_BYTES) }
        val withBreaks = xml.replace("</w:p>", "\n").replace("<w:tab/>", "\t").replace("<w:br/>", "\n")
        stripTags(withBreaks)
    }

    private fun pptxText(file: File): String = ZipFile(file).use { zip ->
        val slides = Collections.list(zip.entries())
            .filter { it.name.matches(Regex("ppt/slides/slide\\d+\\.xml")) }
            .sortedBy { it.name.filter { ch -> ch.isDigit() }.toIntOrNull() ?: 0 }
            .take(MAX_SLIDES)
        slides.joinToString("\n\n") { entry ->
            val xml = zip.getInputStream(entry).use { readLimited(it, MAX_XML_BYTES) }
            Regex("<a:t>(.*?)</a:t>", RegexOption.DOT_MATCHES_ALL)
                .findAll(xml)
                .joinToString("\n") { unescape(it.groupValues[1]) }
        }
    }

    private fun xlsxText(file: File): String = ZipFile(file).use { zip ->
        val sharedEntry = zip.getEntry("xl/sharedStrings.xml")
        val shared = if (sharedEntry == null) {
            emptyList()
        } else {
            val xml = zip.getInputStream(sharedEntry).use { readLimited(it, MAX_XML_BYTES) }
            Regex("<si>(.*?)</si>", RegexOption.DOT_MATCHES_ALL).findAll(xml).map { match ->
                Regex("<t[^>]*>(.*?)</t>", RegexOption.DOT_MATCHES_ALL)
                    .findAll(match.groupValues[1])
                    .joinToString("") { unescape(it.groupValues[1]) }
            }.toList()
        }
        val sheets = Collections.list(zip.entries())
            .filter { it.name.matches(Regex("xl/worksheets/sheet\\d+\\.xml")) }
            .sortedBy { it.name }
            .take(20)
        val builder = StringBuilder()
        var rows = 0
        for (entry in sheets) {
            if (rows >= MAX_ROWS) break
            val xml = zip.getInputStream(entry).use { readLimited(it, MAX_XML_BYTES) }
            for (row in Regex("<row[^>]*>(.*?)</row>", RegexOption.DOT_MATCHES_ALL).findAll(xml)) {
                if (rows >= MAX_ROWS) break
                rows++
                val cells = Regex("<c([^>]*)>(.*?)</c>", RegexOption.DOT_MATCHES_ALL)
                    .findAll(row.groupValues[1])
                    .map { cell ->
                        val attrs = cell.groupValues[1]
                        val inner = cell.groupValues[2]
                        val type = Regex("t=\"([^\"]+)\"").find(attrs)?.groupValues?.get(1)
                        when (type) {
                            "s" -> Regex("<v>(\\d+)</v>").find(inner)
                                ?.groupValues?.get(1)?.toIntOrNull()?.let { shared.getOrNull(it) }.orEmpty()
                            "inlineStr" -> Regex("<t[^>]*>(.*?)</t>", RegexOption.DOT_MATCHES_ALL)
                                .findAll(inner).joinToString("") { unescape(it.groupValues[1]) }
                            else -> Regex("<v>(.*?)</v>", RegexOption.DOT_MATCHES_ALL)
                                .find(inner)?.groupValues?.get(1)?.let { unescape(it) }.orEmpty()
                        }
                    }
                    .filter { it.isNotBlank() }
                    .toList()
                val line = cells.joinToString("\t")
                if (line.isNotBlank()) builder.append(line).append('\n')
            }
        }
        builder.toString()
    }

    private fun imageStub(file: File, name: String): String {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, options)
        val size = if (options.outWidth > 0) "，${options.outWidth}×${options.outHeight}" else ""
        return "$name\n（图片$size，${file.length() / 1024} KB）"
    }

    private fun videoStub(file: File, name: String): String {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(file.absolutePath)
            val duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull()?.let { it / 1000 } ?: 0
            val width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
            val height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
            val size = if (width != null && height != null) "，${width}×${height}" else ""
            "$name\n（视频，${duration} 秒$size，${file.length() / 1024} KB）"
        } catch (t: Throwable) {
            "$name\n（视频，${file.length() / 1024} KB）"
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun audioStub(file: File, name: String): String {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(file.absolutePath)
            val duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull()?.let { it / 1000 } ?: 0
            "$name\n（音频，${duration} 秒，${file.length() / 1024} KB）"
        } catch (t: Throwable) {
            "$name\n（音频，${file.length() / 1024} KB）"
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun readLimited(input: InputStream, maxBytes: Int): String {
        val bytes = ByteArray(maxBytes)
        var total = 0
        while (total < maxBytes) {
            val count = input.read(bytes, total, maxBytes - total)
            if (count <= 0) break
            total += count
        }
        return String(bytes, 0, total, Charsets.UTF_8)
    }

    private fun stripTags(xml: String): String {
        val text = unescape(xml.replace(Regex("<[^>]+>"), " "))
        return text.replace(Regex("[ \\t]+"), " ").replace(Regex(" *\\n *"), "\n").trim()
    }

    private fun unescape(text: String): String = text
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&apos;", "'")
        .replace("&amp;", "&")
}
