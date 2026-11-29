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

## 6. 验证清单

- [x] CI：`gradle testDebugUnitTest`（分词器 token id、切块行为）
- [x] CI：`gradle assembleDebug` 产出 APK
- [x] 设备：`adb shell am start -n io.github.csharphuang2024.bgeargaandroid/.ui.MainActivity --ez selftest true`
  会导入示例、检索「年假怎么申请？」并把 sqlite-vec 版本 / 命中 / 距离写入 `files/selftest.txt`（应用内也会显示「诊断自检结果」）

设备实测建议：导入示例后提问「年假怎么申请？」，Top-1 应为 `示例：公司制度.md` 的第 0 块
（内容含「年假」段落），距离通常明显小于其他块；再问「报销要多久内提交？」验证排序稳定性。
