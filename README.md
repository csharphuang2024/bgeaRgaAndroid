# bgeaRgaAndroid · 本地中文知识库（Android）

[![Build bgeaRgaAndroid APK](https://github.com/csharphuang2024/bgeaRgaAndroid/actions/workflows/build.yml/badge.svg)](https://github.com/csharphuang2024/bgeaRgaAndroid/actions/workflows/build.yml)

把 [bgeRga](https://github.com/csharphuang2024/bgeRga)（Python 桌面原型）完整搬到 Android：
**BGE small 中文向量模型（512 维）+ sqlite-vec + 本机 llama.cpp 生成**，支持
TXT/Markdown/PDF/Word/Excel/PPT/图片/音视频的本地知识库维护与问答，并内置
**MCP（HTTP JSON-RPC）服务**供其他程序自动维护知识库。

- 检索、向量化、生成全部在手机本地完成；不需要电脑、不需要 Ollama；
- 分层与 Python 版一致：`Embedder` / `VectorStore` / `KnowledgeBase`，表结构、
  查询前缀、CLS 池化、L2 归一化、300/50 切块全部对齐；
- 原生 Compose 界面 + 前台 MCP 服务；仅打包 arm64-v8a。

## 功能

| 功能 | 说明 |
| --- | --- |
| 多格式导入 | TXT / Markdown / PDF / Word(docx) / Excel(xlsx) / PPT(pptx) / 图片 / 视频 / 音频 / 其他 |
| 去重与追加 | **同名且内容 SHA-256 一致才重新索引**；同名但内容不同则追加为新文档（允许同名） |
| 文档维护 | 分页列表、名称搜索、预览（文本分块分页 / 图片预览）、打开原文件、重命名、删除 |
| 富媒体回答 | 检索结果附带原始文件：图片内联预览，文档/PDF 可打开，视频/音频可播放，全部可分享 |
| 问答 | 仅检索 / 本地模型生成（llama.cpp，流式、可停止）/ 可选 Ollama |
| 对话历史 | 会话列表、切换、新建对话、删除会话；消息与附件关系持久化 |
| 本地生成模型 | 默认 Qwen2.5-0.5B-Instruct Q4_K_M（约 469 MB，应用内下载+SHA 校验），可导入任意 `.gguf` 并切换 |
| MCP 服务 | `POST /mcp` JSON-RPC：检索、导入文本/Base64 文件、删除、重命名、列表、预览、统计；默认仅 127.0.0.1，可开局域网 |

## 技术栈

- Kotlin + Jetpack Compose（Material 3），minSdk 26 / targetSdk 34
- ONNX Runtime Android 1.20：bge-small-zh-v1.5 int8 嵌入；自研 BERT WordPiece 分词器
- sqlite-vec 0.1.6（vec0）+ requery/sqlite-android 3.45.0（支持 `load_extension`）
- llama.cpp 1.1.0（NDK 静态编译进 `libllamabge.so`）：GGUF、Qwen ChatML、流式回调
- PDFBox-Android 抽取 PDF 文本；DOCX/XLSX/PPTX 直接解析 OOXML；图片/音视频用元数据生成可检索文本
- NanoHTTPD 实现本地 MCP 服务 + 前台服务保活；FileProvider 打开/分享原始文件

## 下载安装

- **v1.2.0 APK**：[bgeaRgaAndroid v1.2.0](https://github.com/csharphuang2024/bgeaRgaAndroid/releases/tag/v1.2.0)（arm64，debug 签名）
- 本地生成模型：[models-v1](https://github.com/csharphuang2024/bgeaRgaAndroid/releases/tag/models-v1)
  （约 469 MB；应用内「设置 → 下载默认模型」可断点续传 + SHA 校验，**不会自动下载**）

## 使用

1. **知识文档**：导入文件或粘贴文本；列表可搜索、分页、预览、改名、删除。
   - 预览：文本/PDF/Office 逐块分页查看；图片直接显示；音视频用系统应用播放。
   - 同名文件内容一致 → 重新索引；内容不同 → 追加为新文档。
2. **知识问答**：选择「仅检索 / 本地模型 / Ollama」提问；回答下方列出参考资料与附件卡片
   （打开 / 播放 / 分享），图片会内联显示。
3. **对话历史**：问答页右上角「历史」切换旧会话，「新建对话」开始新会话。
4. **设置**：本地生成模型管理、Ollama、MCP 服务（端口/Token/局域网/状态）、数据信息。

## MCP（自动化维护知识库）

- 地址：`http://127.0.0.1:8765/mcp`（默认）；在设置里可改为监听 `0.0.0.0` 供局域网访问。
- 鉴权：`Authorization: Bearer <token>`（设置页可复制/重置）。
- 协议：JSON-RPC 2.0，支持 `initialize` / `tools/list` / `tools/call` / `ping`。

工具列表：`kb_search`、`kb_ask`、`kb_list_documents`、`kb_get_document`、`kb_preview_document`、
`kb_ingest_text`、`kb_ingest_base64`、`kb_delete_document`、`kb_rename_document`、`kb_stats`。

示例（导入一段文本）：

```bash
curl -s http://127.0.0.1:8765/mcp \
  -H "Authorization: Bearer $TOKEN" -H "Content-Type: application/json" \
  -d '{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{
        "name":"kb_ingest_text",
        "arguments":{"name":"制度.md","text":"员工每年享有五天年假……"}}}'
```

二进制文件（PDF/Office/图片等）用 `kb_ingest_base64`：把文件内容转成 Base64 字符串，
填到 `arguments.content_base64`（单次 ≤ 30 MB），`name` 带上原始扩展名以便正确识别类型。

> 后台保活：应用使用前台服务维持 MCP；部分系统（如荣耀/EMUI）仍会冻结后台。请点设置里的
> 「电池优化白名单」，并在系统设置中允许自启动/后台活动。

## 诊断自检（无需界面）

```bash
# BGE + sqlite-vec + 对话历史（写入 files/selftest.txt）
adb shell am start -n io.github.csharphuang2024.bgeargaandroid/.ui.MainActivity --ez selftest true
# 检索 + 本地生成（写入 files/gentest.txt）
adb shell am start -n io.github.csharphuang2024.bgeargaandroid/.ui.MainActivity --ez gentest true
# 应用内下载默认模型（写入 files/dltest.txt）
adb shell am start -n io.github.csharphuang2024.bgeargaandroid/.ui.MainActivity --ez dlmodel true
```

本机实测（arm64 手机）：

```text
selftest: sqlite-vec v0.1.6 · 512 维 · similarity 0.5674 vs 0.4354 · documents 10 · chat 1 条
gentest: llama.cpp 1.1.0-dev · 468 MB 模型 · 7.71s · streamUpdates 17
mcp:     initialize/tools/list/kb_stats 正常；DOCX/XLSX/PDF 文本抽取与检索命中正确
```

## 构建

推送到 `main` 或手动触发 `.github/workflows/build.yml`；CI 会下载 llama.cpp v1.1.0、
用 NDK 27 交叉编译，再跑单元测试并打包 APK（artifact：`bgeargaandroid-debug-apk`）。

本地构建：JDK 17 + Android SDK 34 + NDK 27 + CMake；先按 CI 的步骤生成
`app/src/main/jniLibs/arm64-v8a/libllamabge.so`，再 `gradle assembleDebug`。

## 目录

```
android/app/src/main/assets/           BGE ONNX 模型 + vocab + 示例文档
android/app/src/main/jniLibs/          sqlite-vec 扩展
android/app/src/main/cpp/              llama.cpp JNI
android/app/src/main/java/.../data/    Embedder/VectorStore/KnowledgeRepository/TextExtractor
android/app/src/main/java/.../llm/     llama.cpp 本地生成与模型管理
android/app/src/main/java/.../mcp/     MCP HTTP 服务
android/app/src/main/java/.../service/ MCP 前台服务
android/app/src/main/java/.../ui/      Compose 界面与状态
reference/python/                      上游 Python 实现（对照用）
docs/PORTING.md                        移植与验证说明
```

## 已知限制

- 仅 arm64-v8a；生成模型 0.5B 能力有限，可导入 1.5B/3B GGUF（速度取决于手机）。
- 图片/音视频没有 OCR/语音识别，只按文件名、尺寸、时长等元数据建立可检索文本；
  检索到时会原样展示/播放/分享文件。
- Office 文本抽取是轻量实现（docx 正文、xlsx 前 3000 行、pptx 前 100 页），复杂排版可能丢失。
- 单文档最多索引 500 块（超出部分不索引并提示）；单文件上限 200 MB，MCP Base64 单次 ≤ 30 MB。
- 后台 MCP 受系统省电策略影响，建议加入电池优化白名单并允许自启动。

## 致谢

- [BAAI/bge-small-zh-v1.5](https://huggingface.co/BAAI/bge-small-zh-v1.5)、[Xenova ONNX 导出](https://huggingface.co/Xenova/bge-small-zh-v1.5)
- [asg017/sqlite-vec](https://github.com/asg017/sqlite-vec)、[requery/sqlite-android](https://github.com/requery/sqlite-android)
- [ggml-org/llama.cpp](https://github.com/ggml-org/llama.cpp)、[Qwen2.5-0.5B-Instruct](https://huggingface.co/Qwen/Qwen2.5-0.5B-Instruct-GGUF)（Apache-2.0）
- [PDFBox-Android](https://github.com/TomRoush/PdfBox-Android)、[NanoHTTPD](https://github.com/NanoHttpd/nanohttpd)
- [microsoft/onnxruntime](https://github.com/microsoft/onnxruntime)
