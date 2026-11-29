# bgeaRgaAndroid · 本地中文知识库（Android）

[![Build bgeaRgaAndroid APK](https://github.com/csharphuang2024/bgeaRgaAndroid/actions/workflows/build.yml/badge.svg)](https://github.com/csharphuang2024/bgeaRgaAndroid/actions/workflows/build.yml)

把 [bgeRga](https://github.com/csharphuang2024/bgeRga)（Python 桌面原型）完整搬到 Android：
**BGE small 中文向量模型（bge-small-zh-v1.5，512 维）+ sqlite-vec 向量库**，在本机完成
文档导入、向量化、检索与（可选的）Ollama 生成式问答，全程离线。

- 相同架构：`Embedder` / `VectorStore` / `KnowledgeBase` 分层与 Python 版一一对应；
- 相同数据约定：`metadata` / `chunks` / `chunk_vectors` 表结构、模型标识与维度校验、
  查询指令前缀「为这个句子生成表示以用于检索相关文章：」、CLS 池化 + L2 归一化；
- 相同切块与检索：300 字符 / 50 重叠，Top-3，归一化向量的 L2 距离；
- 原生 Compose 界面：导入文件 / 粘贴文本 / 一键导入示例、文档列表与删除、问答与参考资料展开。

## 功能

| 功能 | 说明 |
| --- | --- |
| 导入知识 | SAF 选择多个 UTF-8 `.txt` / `.md`（单文件 ≤ 2 MiB），或直接粘贴文本；同名来源原子替换 |
| 文档管理 | 列出每个来源的文本块数量；可删除某个来源的全部文本块与向量 |
| 知识问答 | 问题 → BGE 查询向量 → sqlite-vec KNN（k=3）→ 展示原文、来源、块号、距离 |
| 生成式问答（可选） | 配置 Ollama 地址 + 模型名后，用与 Python 版相同的提示词生成带 [1][2] 标注的回答 |
| 内置示例 | 一键导入 `公司制度.md`，装好就能问「年假怎么申请？」 |
| 完全离线 | 模型与向量库都打包进 APK；只有配置 Ollama 时才会联网 |

## 技术栈

- Kotlin + Jetpack Compose（Material 3），minSdk 26 / targetSdk 34
- ONNX Runtime Android 1.20.0 推理 `bge-small-zh-v1.5` 的 int8 量化 ONNX 模型
- 自研 Bert WordPiece 分词器（对齐 HuggingFace `tokenizers` 的 BERT 配置，`do_lower_case=false`）
- sqlite-vec 0.1.6 官方 Android aarch64 扩展（`libsqlitevec.so`，入口 `sqlite3_vec_init`）
- requery/sqlite-android 3.45.0：支持 `load_extension()` 的 SQLite（系统 SQLite 不允许加载扩展）
- Android 自带 `SQLiteDatabase` 不可用自定义扩展，因此向量表使用 `vec0(embedding float[512])`

## 下载安装

- 最新调试包：[bgeaRgaAndroid v1.0.0](https://github.com/csharphuang2024/bgeaRgaAndroid/releases/latest)
  （arm64-v8a，debug 签名；也可在 Actions 的 `bgeargaandroid-debug-apk` artifact 下载）
- 安装后首次打开会释放内置的 24 MB 量化模型，随后即可导入文档并提问。

## 诊断自检

没有界面或想确认整条链路时，可用 adb 触发内置自检（导入示例 → 中文检索 → 相似度对照），
结果同时写入应用私有目录 `files/selftest.txt`，并显示在应用「知识文档」页底部：

```bash
adb shell am start -n io.github.csharphuang2024.bgeargaandroid/.ui.MainActivity --ez selftest true
```

本机实测输出：

```text
sqlite-vec = v0.1.6
model = BAAI/bge-small-zh-v1.5 / 512 维 / ready=true
ingest = 示例：公司制度.md，1 个文本块
search = 年假怎么申请？，1 条结果
  [1] 示例：公司制度.md #0 距离=0.8554 文本=# 示例公司制度  ## 年假 员工入职满一年后，每年享有五
similarity = 年假问题·年假段落=0.6134  vs  年假问题·报销段落=0.4480
```

## 构建

CI：推送到 `main` 或手动触发 `.github/workflows/build.yml`，产物在 Actions 的
`bgeargaandroid-debug-apk` artifact 中（arm64-v8a，debug 签名）。

本地（需 JDK 17 + Android SDK 34）：

```bash
cd android
gradle testDebugUnitTest   # 分词器 / 切块单元测试
gradle assembleDebug       # APK: app/build/outputs/apk/debug/
```

## 首次运行

1. 安装 APK，打开应用：先在 `filesDir/models/bge-small-zh-v1.5/` 释放约 24 MB 的量化模型
   （仅第一次），然后创建 ONNX 会话；界面顶部会显示进度。
2. 在「知识文档」页导入示例或自己的 `TXT` / `Markdown`，等待向量化完成。
3. 在「知识问答」页提问，默认只返回最相近的原文；如已配置 Ollama 可切换为生成式回答。

数据库位于应用私有目录 `files/knowledge.db`，与 Python 版同名同结构（但不建议跨端直接拷贝，
向量由同一模型空间产生，理论上兼容，未做兼容性承诺）。

## 目录

```
android/                        Android 工程（单模块 app）
  app/src/main/assets/model/    bge-small-zh-v1.5 int8 ONNX + vocab.txt
  app/src/main/assets/samples/  示例文档
  app/src/main/jniLibs/arm64-v8a/libsqlitevec.so   sqlite-vec 扩展
  app/src/main/java/.../data/   Embedder / VectorStore / KnowledgeBase / OllamaClient
  app/src/main/java/.../ui/     Compose 界面与状态
  app/src/test/                 分词器与切块单元测试
reference/python/              上游 Python 实现（仅作对照，不参与构建）
docs/PORTING.md                移植说明：逐项对照、坑与验证方法
.github/workflows/build.yml    GitHub Actions 构建
```

## 已知限制

- 仅打包 `arm64-v8a`（体积与 CI 时间考虑）；需要其他 ABI 可在 `app/build.gradle.kts` 调整。
- 检索式问答不设相关性阈值，可能返回不相关片段；生成式回答依赖外部 Ollama，可能产生幻觉。
- 图标、界面是本仓库新增的 Android 部分；核心算法与数据结构与上游保持一致。

## 致谢

- [BAAI/bge-small-zh-v1.5](https://huggingface.co/BAAI/bge-small-zh-v1.5) 中文嵌入模型
- [Xenova/bge-small-zh-v1.5](https://huggingface.co/Xenova/bge-small-zh-v1.5) 的 ONNX int8 导出
- [asg017/sqlite-vec](https://github.com/asg017/sqlite-vec) 向量检索扩展
- [requery/sqlite-android](https://github.com/requery/sqlite-android) 支持扩展加载的 SQLite
- [microsoft/onnxruntime](https://github.com/microsoft/onnxruntime) 与 HuggingFace tokenizers
