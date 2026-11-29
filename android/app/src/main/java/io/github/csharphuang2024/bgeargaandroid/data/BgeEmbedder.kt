package io.github.csharphuang2024.bgeargaandroid.data

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import android.content.Context
import android.util.Log
import io.github.csharphuang2024.bgeargaandroid.BuildConfig
import java.io.File
import java.io.FileOutputStream
import java.nio.LongBuffer
import kotlin.math.sqrt

/**
 * 本地 BGE small 中文嵌入模型：bge-small-zh-v1.5（ONNX，int8 量化，512 维）。
 *
 * 与 Python 版一致：
 * - 文档直接编码，查询前拼接 `QUERY_PREFIX`；
 * - 取 [CLS]（首 token）隐状态作为句向量；
 * - L2 归一化后交给 sqlite-vec（归一化向量的 L2 距离 = sqrt(2 - 2cos)）。
 */
class BgeEmbedder(private val context: Context) : Embedder {

    override val identity: String = MODEL_NAME
    override val dimensions: Int = DIMENSIONS

    @Volatile private var environment: OrtEnvironment? = null
    @Volatile private var session: OrtSession? = null
    @Volatile private var tokenizer: BertTokenizer? = null
    private val loadLock = Any()

    val isReady: Boolean get() = session != null && tokenizer != null

    fun ensureLoaded(onStatus: (String) -> Unit = {}) {
        if (isReady) return
        synchronized(loadLock) {
            if (isReady) return

            val modelFile = copyModelToFiles(onStatus)

            onStatus("正在读取词表（21,128 tokens）…")
            val vocabLines = readVocabLines()
            val tk = BertTokenizer.fromLines(vocabLines)

            onStatus("正在创建 ONNX 推理会话…")
            val env = OrtEnvironment.getEnvironment()
            val options = OrtSession.SessionOptions()
            try {
                options.setIntraOpNumThreads(Runtime.getRuntime().availableProcessors().coerceIn(1, 4))
                options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
            } catch (t: Throwable) {
                Log.w(TAG, "设置推理参数失败，使用默认值", t)
            }
            val created = try {
                env.createSession(modelFile.absolutePath, options)
            } finally {
                options.close()
            }
            environment = env
            session = created
            tokenizer = tk
            onStatus("BGE 模型已就绪")
            Log.i(TAG, "模型已加载：${modelFile.length() / 1024 / 1024} MB，输入 ${created.inputNames}")
        }
    }

    override fun embedDocuments(texts: List<String>): List<FloatArray> = texts.map { embedText(it) }

    override fun embedQuery(text: String): FloatArray = embedText(QUERY_PREFIX + text)

    private fun embedText(text: String): FloatArray {
        if (!isReady) ensureLoaded()
        val tk = tokenizer ?: error("分词器尚未就绪")
        val s = session ?: error("模型尚未就绪")
        val env = environment ?: error("ONNX 运行环境尚未就绪")

        val encoded = tk.encode(text)
        val shape = longArrayOf(1, encoded.length.toLong())
        OnnxTensor.createTensor(env, LongBuffer.wrap(encoded.ids), shape).use { idsTensor ->
            OnnxTensor.createTensor(env, LongBuffer.wrap(encoded.attentionMask), shape).use { maskTensor ->
                val inputs = HashMap<String, OnnxTensor>(4)
                inputs["input_ids"] = idsTensor
                inputs["attention_mask"] = maskTensor
                val typeTensor = if ("token_type_ids" in s.inputNames) {
                    OnnxTensor.createTensor(env, LongBuffer.wrap(encoded.tokenTypeIds), shape).also {
                        inputs["token_type_ids"] = it
                    }
                } else {
                    null
                }
                try {
                    s.run(inputs).use { result ->
                        val output = result.get(0) as? OnnxTensor
                            ?: error("模型输出不是张量")
                        val info = output.info as? TensorInfo ?: error("模型输出缺少张量信息")
                        val outShape = info.shape
                        if (outShape.size != 3 || outShape[2] != dimensions.toLong()) {
                            error("模型输出维度异常：${outShape.joinToString()}，期望 [1, n, $dimensions]")
                        }
                        val buffer = output.floatBuffer.orElse(null)
                            ?: error("无法读取模型输出的 float 缓冲")
                        buffer.rewind()
                        if (buffer.remaining() < dimensions) error("模型输出数据不足")
                        val vector = FloatArray(dimensions)
                        buffer.get(vector, 0, dimensions)
                        return normalize(vector)
                    }
                } finally {
                    typeTensor?.close()
                }
            }
        }
    }

    private fun normalize(vector: FloatArray): FloatArray {
        var sum = 0.0
        for (value in vector) {
            if (!value.isFinite()) error("模型输出包含非有限数值")
            sum += value.toDouble() * value
        }
        val norm = sqrt(sum)
        if (!norm.isFinite() || norm == 0.0) error("向量的模必须是非零有限数值")
        for (index in vector.indices) {
            vector[index] = (vector[index] / norm).toFloat()
        }
        return vector
    }

    // ------------------------------------------------------------------
    // 资源释放
    // ------------------------------------------------------------------
    private fun copyModelToFiles(onStatus: (String) -> Unit): File {
        val dir = File(context.filesDir, "models/$MODEL_DIR_NAME")
        if (!dir.isDirectory && !dir.mkdirs()) error("无法创建模型目录：$dir")
        val target = File(dir, "model_quantized.onnx")
        val stamp = File(dir, "model.stamp")
        val wanted = "v${BuildConfig.VERSION_CODE}-int8"
        val stampOk = stamp.isFile && runCatching { stamp.readText() == wanted }.getOrDefault(false)
        if (target.isFile && target.length() > MIN_MODEL_BYTES && stampOk) return target

        onStatus("首次启动：正在解压 BGE 模型（约 24 MB，仅一次）…")
        context.assets.open(MODEL_ASSET).use { input ->
            FileOutputStream(target).use { output ->
                input.copyTo(output, 256 * 1024)
            }
        }
        if (target.length() <= MIN_MODEL_BYTES) error("模型文件不完整：${target.length()} 字节")
        stamp.writeText(wanted)
        return target
    }

    private fun readVocabLines(): List<String> {
        val lines = ArrayList<String>(21128)
        context.assets.open(VOCAB_ASSET).bufferedReader(Charsets.UTF_8).use { reader ->
            while (true) {
                val line = reader.readLine() ?: break
                lines.add(line.trimEnd('\r'))
            }
        }
        if (lines.size < 1000) error("词表文件异常：只有 ${lines.size} 行")
        return lines
    }

    companion object {
        private const val TAG = "BgeEmbedder"
        private const val MODEL_DIR_NAME = "bge-small-zh-v1.5"
        private const val MODEL_ASSET = "model/model_quantized.onnx"
        private const val VOCAB_ASSET = "model/vocab.txt"
        private const val MIN_MODEL_BYTES = 20_000_000L
    }
}
