# 从 bgeRga（Python）到 bgeaRgaAndroid 的移植说明

## 1. 逐项对照

| Python | Android（Kotlin） | 说明 |
| --- | --- | --- |
| `Embedder` 协议 | `data/Embedder.kt` | `identity` / `dimensions` / `embed_documents` / `embed_query` 同名同义 |
| `BgeEmbedder`（FastEmbed） | `data/BgeEmbedder.kt` | ONNX Runtime Android 直接跑 bge-small-zh-v1.5 int8；查询拼前缀，CLS 池化 + L2 归一化 |
| `split_text` | `data/TextSplitter.kt` | 逐字符切块、`strip()`、重叠逻辑与 Python 完全一致 |
| `SearchResult` | `data/Models.kt` | 相同字段：source / chunk_index / text / distance |
| `VectorStore` 协议 | `data/VectorStore.kt` | 增加 `deleteDocument`（Android 端需要可维护） |
| `SqliteVecStore` | `data/SqliteVecStore.kt` | 相同 metadata 校验、`chunks` 表、`vec0` 虚拟表、KNN 查询 |
| `KnowledgeBase` | `data/KnowledgeBase.kt` | `ingest` / `search` 行为一致，异常文案保持一致 |
| `generate_with_ollama` | `data/OllamaClient.kt` | 相同 prompt、`/api/generate`、`stream=false` |
| `web_app.py` + `web/` | `ui/`（Compose） | 用原生界面替代本地网页；导入、文档列表、问答、Ollama 选择都在应用内 |
| `--db/--chunk-size/--overlap` | 固定默认值 | 数据库中路径为应用私有目录；分块固定 300/50，与网页版一致 |

## 2. 为什么 sqlite-vec 在 Android 上要额外处理

1. Android 系统自带的 `android.database.sqlite` **编译时没有开启扩展加载**，
   `load_extension()` 不可用；即使把 `vec0.so` 放进 APK 也加载不了。
2. 因此引入 [requery/sqlite-android](https://github.com/requery/sqlite-android)
   （JitPack `com.github.requery:sqlite-android:3.45.0`），它自带 `libsqlite3x.so`，
   通过 `SQLiteDatabaseConfiguration.customExtensions` 在每条连接上调用
   `sqlite3_load_extension(path, entryPoint)`。
3. `sqlite-vec` 官方发布 Android 预编译包（`sqlite-vec-0.1.6-loadable-android-aarch64`），
   解压得到的 `vec0.so` 重命名为 `libsqlitevec.so` 放进 `jniLibs/arm64-v8a/`，
   入口点是 `sqlite3_vec_init`。
4. 为了让 `dlopen` 能按路径找到它，`packaging.jniLibs.useLegacyPackaging = true`
   让 `.so` 解压到 `nativeLibraryDir`；代码里用
   `File(applicationInfo.nativeLibraryDir, "libsqlitevec.so")` 得到路径。

初始化成功后会执行 `SELECT vec_version()` 做自检（当前 0.1.6）。如果扩展加载失败，
界面会直接显示「无法打开数据库或加载 sqlite-vec 扩展」，不会静默降级成纯文本检索。

### 一个实现细节：KNN 查询参数

requery 的 `rawQuery` 只接受 `String[] selectionArgs`，无法直接绑定 blob。
所以检索时把归一化后的 float32 向量编码成 SQL blob 字面量：

```sql
SELECT c.source, c.chunk_index, c.text, v.distance
FROM (SELECT rowid, distance FROM chunk_vectors WHERE embedding MATCH X'...' AND k = 3) AS v
JOIN chunks AS c ON c.id = v.rowid
ORDER BY v.distance, c.id
```

写入时用 `SQLiteStatement.bindBlob`，与 Python 的 `serialize_float32` 一样是小端 float32。

## 3. 模型与分词

- 模型：`bge-small-zh-v1.5`（4 层、hidden 512、vocab 21128），使用
  `Xenova/bge-small-zh-v1.5` 的 `model_quantized.onnx`（约 24 MB，动态 int8），
  放在 `assets/model/`，首启释放到 `filesDir` 后创建 `OrtSession`。
- 输入：`input_ids` / `attention_mask` / `token_type_ids`（若模型有该输入才喂）。
- 输出：`last_hidden_state`，取第 0 个 token（`[CLS]`）的 512 维向量，再做 L2 归一化。
- 查询前缀：`为这个句子生成表示以用于检索相关文章：`（与 Python 版一致）。

分词器 `data/BertTokenizer.kt` 对齐 HuggingFace `tokenizers` 的 BERT 配置
（`do_lower_case=false`、`handle_chinese_chars=true`）：

- normalizer：去控制符 / 替换空白 / 汉字两侧补空格；
- pre-tokenizer：按空白、Unicode P 类标点、汉字切分；
- WordPiece：`##` 续接、最长匹配、超过 100 字符记 `[UNK]`；
- 后处理：`[CLS]` + tokens + `[SEP]`，超长截断到 512（保留首尾特殊 token）。

单元测试用仓库内真实的 `vocab.txt` 行号核对：

- `年假怎么申请？` → `[CLS] 年 假 怎 么 申 请 ？ [SEP]`（id 2399/969/2582/720/4509/6435/8043）
- `制度` → 两个 token（vocab 中没有整词）
- `hello` → 单词表 token 8701

运行：`cd android && gradle testDebugUnitTest`。

## 4. 数据库约定（与 Python 版一致）

```sql
CREATE TABLE metadata (key TEXT PRIMARY KEY, value TEXT NOT NULL);
-- model = "BAAI/bge-small-zh-v1.5", dimensions = "512"
CREATE TABLE chunks (
  id INTEGER PRIMARY KEY,
  source TEXT NOT NULL,
  chunk_index INTEGER NOT NULL,
  text TEXT NOT NULL,
  UNIQUE(source, chunk_index)
);
CREATE VIRTUAL TABLE chunk_vectors USING vec0(embedding float[512]);
```

- 打开数据库时校验 metadata；不一致直接报错，避免混用不同向量空间；
- 导入按 source 原子替换：先删旧向量与文本块，再逐块写入并复制 rowid；
- 网页版「同名文件替换」在 Android 上对应「导入：<文件名>」来源。

## 5. 功能差异 / 新增

| 项 | Python 网页版 | Android |
| --- | --- | --- |
| 界面 | 127.0.0.1 网页 + token 鉴权 | 原生 Compose，无网络服务、无 token |
| 导入方式 | 浏览器上传 | SAF 多选文件 / 粘贴文本 / 内置示例 |
| 删除 | 无 | 文档行「删除」，二次确认 |
| Ollama 模型列表 | 下拉选择 | 设置里填写地址与模型名，可「测试连接」看可用模型 |
| 阈值 | CLI 支持 `--max-distance` | 默认不设阈值（与网页一致） |
| ABI | - | 仅 arm64-v8a |

## 7. 本地生成（llama.cpp）

为了让「生成式回答」不依赖电脑上的 Ollama，Android 版把 [llama.cpp](https://github.com/ggml-org/llama.cpp)
静态链接进 APK：

- CI 下载 llama.cpp `v1.1.0`，用 NDK 27 交叉编译出 arm64 静态库；
- `app/src/main/cpp/llama_jni.cpp` 只暴露最小接口：加载模型 / 生成（流式回调）/ 取消 / 释放；
- 生成的进程内 CPU 推理，n_gpu_layers=0，n_ctx=2048，线程数取 CPU 核数（2–4）；
- 提示词用 Qwen ChatML（`<|im_start|>` … `<|im_end|>`），资料来自 sqlite-vec 的 Top-3 检索结果，
  与 Python 版「仅根据参考资料回答、资料不足就说不知道」的要求一致；
- 输出按 token 流式回调到 Compose（「生成中…」气泡），可随时停止。

模型管理（`llm/`）：

| 类 | 职责 |
| --- | --- |
| `ModelRepository` | 扫描 `files/llm_models/*.gguf`，记录显示名与当前选中模型 |
| `ModelDownloader` | 默认模型下载：断点续传（`.part` + Range）、SHA-256 校验、完成后改名 |
| `LocalGenerator` | 加载 llama.cpp 会话、生成、取消、释放 |
| `LocalPrompt` | 构造 Qwen ChatML 提示词，限制资料长度 |
| `LlamaBridge` | JNI 声明（`libllamabge.so`） |

默认模型：`Qwen2.5-0.5B-Instruct Q4_K_M`（Apache-2.0，约 469 MB），作为 `models-v1` release 资产托管，
App 内点击「下载默认模型」即可拉取并校验；也支持通过 SAF 导入任意 `.gguf` 并切换。

注意：只打包 arm64-v8a；生成是单机 CPU 推理，速度取决于手机，长回答需要数秒到数十秒。

## 8. 验证清单

- [x] CI：`gradle testDebugUnitTest`（分词器 token id、切块行为）
- [x] CI：`gradle assembleDebug` 产出 APK
- [x] 设备：`--ez selftest true` → sqlite-vec v0.1.6、512 维、相似度 0.6134 vs 0.4480（写入 `files/selftest.txt`）
- [x] 设备：`--ez gentest true` → llama.cpp 1.1.0-dev 加载 468 MB 模型，检索命中后生成回答（`files/gentest.txt`）
- [x] 设备：`--ez dlmodel true` → App 内下载 491400032 字节模型，SHA-256 校验通过并注册（`files/dltest.txt`）

设备实测建议：导入示例后提问「年假怎么申请？」，Top-1 应为 `示例：公司制度.md` 的第 0 块
（内容含「年假」段落），距离通常明显小于其他块；再问「报销要多久内提交？」验证排序稳定性。

## 9. 多格式文档库与富媒体回答（v1.2.0）

新增 `documents` 表保存文档元数据：

```sql
CREATE TABLE documents (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  source TEXT NOT NULL UNIQUE,     -- chunks.source 外键语义（本地：文件名）
  display_name TEXT NOT NULL,      -- 同名可重复
  kind TEXT NOT NULL,              -- TEXT/PDF/WORD/EXCEL/PPT/IMAGE/VIDEO/AUDIO/OTHER
  mime TEXT NOT NULL,
  file_path TEXT,                  -- 原始文件在 files/documents/ 下
  content_hash TEXT NOT NULL,      -- 文件 SHA-256，用于「同名同内容」判定
  size_bytes INTEGER NOT NULL,
  chunk_count INTEGER NOT NULL,
  created_at INTEGER NOT NULL
);
```

导入流程（`KnowledgeRepository.importFile`）：

1. 复制来源到临时文件并计算 SHA-256；
2. 同名且哈希一致 → 复用原文档（重新抽文本/切块/向量化，`updated=true`）；
3. 同名但哈希不同 → 生成唯一 source（`本地：名称（2）`…）**追加**为新文档；
4. 按扩展名识别类型并抽取文本：TXT/MD 直接读；PDF 用 PDFBox-Android；
   DOCX/XLSX/PPTX 解包读 OOXML；图片/音视频用尺寸、时长等元数据生成可检索文本；
5. 切块（300/50，最多 500 块）→ BGE 向量化 → 写入 chunks/chunk_vectors；
6. 原始文件保存在 `files/documents/`，通过 `FileProvider` 打开/分享。

检索结果（`SearchResult`）新增 `documentId` 与 `kind`：界面据此渲染附件卡片——
图片内联预览，文档/PDF 打开，视频/音频播放，统一提供分享。MCP 的检索结果也包含这两个字段。

## 10. 对话历史

`conversations(id, title, messages_json, created_at, updated_at)`；
消息（含问答、检索结果、错误）由 `ChatJson` 序列化为 JSON 存储。
`AppController` 首次提问时自动建会话，之后追加消息；问答页可新建、切换、删除会话。

## 11. MCP 服务

- 实现：NanoHTTPD + JSON-RPC 2.0（`POST /mcp`），Stateless；`initialize` / `tools/list` /
  `tools/call` / `ping`；
- 鉴权：`Authorization: Bearer <token>`，token 由 `AppSettings` 生成并持久化；
- 绑定：默认 `127.0.0.1`，设置里可切换 `0.0.0.0`（局域网）；
- 保活：`McpService` 前台服务（specialUse）在启动时打开知识库并启动 MCP；
- 工具：`kb_search`、`kb_ask`、`kb_list_documents`、`kb_get_document`、`kb_preview_document`、
  `kb_ingest_text`、`kb_ingest_base64`、`kb_delete_document`、`kb_rename_document`、`kb_stats`；
- 二进制导入：Base64 字符串放在 `content_base64`（≤ 30 MB），`name` 需带扩展名。

> 注意：请求体必须按 UTF-8 原始字节读取（不能用 NanoHTTPD 默认表单解析），否则中文会乱码。

## 12. 验证记录（v1.2.0，真机）

- `selftest`：sqlite-vec v0.1.6、512 维；相似度 0.5674（年假）vs 0.4354（报销）；
  对话历史写入并读回 1 条。
- `gentest`：llama.cpp 1.1.0-dev、468 MB 模型、7.71 秒、流式回调 17 次。
- MCP：`initialize`/`tools/list`/`kb_stats`/`kb_list_documents` 正常；401 鉴权生效。
- 多格式：通过 MCP 导入自制 DOCX / XLSX / PDF，分别识别为 WORD / EXCEL / PDF，
  文本抽取正确；查询「年会什么时候举行？」命中 DOCX（0.9522）、
  「杭州住宿报销上限多少？」命中 XLSX（0.6747）、英文查询命中 PDF（0.6771）。
- 导入规则：同名同内容再导入 → `updated=true` 且 id 不变；同名不同内容 → 新文档 id。
- 对话与文档删除、重命名、预览接口均验证通过。
