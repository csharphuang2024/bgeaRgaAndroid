# bgeaRgaAndroid · 本地中文知识库（Android）

[![Build bgeaRgaAndroid APK](https://github.com/csharphuang2024/bgeaRgaAndroid/actions/workflows/build.yml/badge.svg)](https://github.com/csharphuang2024/bgeaRgaAndroid/actions/workflows/build.yml)

把 [bgeRga](https://github.com/csharphuang2024/bgeRga)（Python 桌面原型）完整搬到 Android：
**BGE small 中文向量模型（bge-small-zh-v1.5，512 维）+ sqlite-vec 向量库 + 本机 llama.cpp 小模型生成**，
文档导入、向量化、检索、生成式回答全部在手机本地完成，不需要电脑、不需要 Ollama、不需要联网（下载模型除外）。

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
| **本地生成** | 内置 llama.cpp + 默认 Qwen2.5-0.5B-Instruct（Q4_K_M，约 469 MB）在手机 CPU 上生成回答，流式显示 |
| **本地模型管理** | 一键下载默认模型，或从手机导入任意 `.gguf` 模型，随时切换；不依赖电脑和网络 |
| 生成式问答（可选） | 也可以配置局域网 Ollama，用与 Python 版相同的提示词生成带 [1][2] 标注的回答 |
| 内置示例 | 一键导入 `公司制度.md`，装好就能问「年假怎么申请？」 |

## 技术栈

- Kotlin + Jetpack Compose（Material 3），minSdk 26 / targetSdk 34
- ONNX Runtime Android 1.20.0 推理 `bge-small-zh-v1.5` 的 int8 量化 ONNX 模型
- 自研 Bert WordPiece 分词器（对齐 HuggingFace `tokenizers` 的 BERT 配置，`do_lower_case=false`）
- sqlite-vec 0.1.6 官方 Android aarch64 扩展（`libsqlitevec.so`，入口 `sqlite3_vec_init`）
- requery/sqlite-android 3.45.0：支持 `load_extension()` 的 SQLite（系统 SQLite 不允许加载扩展）
- **llama.cpp 1.1.0（静态链接进 `libllamabge.so`）**：GGUF 模型、Qwen ChatML 提示词、CPU 多线程推理
- 模型下载：断点续传 + SHA-256 校验；导入：SAF 任意 `.gguf`，复制到应用私有目录

## 下载安装

- 最新调试包：[bgeaRgaAndroid v1.1.0](https://github.com/csharphuang2024/bgeaRgaAndroid/releases/latest)
  （arm64-v8a，debug 签名；也可在 Actions 的 `bgeargaandroid-debug-apk` artifact 下载）
- 本地生成模型：[models-v1 · Qwen2.5-0.5B-Instruct Q4_K_M](https://github.com/csharphuang2024/bgeaRgaAndroid/releases/tag/models-v1)
  （约 469 MB；应用内可一键下载，也可导入自己的 GGUF）
- 安装后首次打开会释放内置的 24 MB BGE 量化模型；选择「本地模型」时再下载/导入生成模型。

## 使用

1. 「知识文档」页导入示例或自己的 TXT / Markdown，等待向量化完成。
2. 「知识问答」页选择回答方式：
   - **仅检索**：返回最相近的原文片段（默认，完全离线）；
   - **本地模型**：先检索，再把资料交给手机上的小模型生成回答（流式显示，可停止）；
   - **Ollama**（可选）：使用局域网 Ollama 服务生成。
3. 「设置」→「本地生成模型」：下载默认模型、导入 `.gguf`、切换或删除模型。

## 诊断自检（无需界面）

```bash
# BGE + sqlite-vec 链路（导入示例 → 中文检索 → 相似度对照），写入 files/selftest.txt
adb shell am start -n io.github.csharphuang2024.bgeargaandroid/.ui.MainActivity --ez selftest true

# 检索 + 本地生成链路（缺模型时会自动下载），写入 files/gentest.txt
adb shell am start -n io.github.csharphuang2024.bgeargaandroid/.ui.MainActivity --ez gentest true

# 应用内下载默认模型并把结果写入 files/dltest.txt
adb shell am start -n io.github.csharphuang2024.bgeargaandroid/.ui.MainActivity --ez dlmodel true
```

本机实测（Pixel/荣耀 arm64 手机）：

```text
# selftest
sqlite-vec = v0.1.6
model = BAAI/bge-small-zh-v1.5 / 512 维 / ready=true
similarity = 年假问题·年假段落=0.6134  vs  年假问题·报销段落=0.4480

# gentest
llama.cpp = 1.1.0-dev / available=true
model = Qwen2.5-0.5B-Instruct Q4_K_M（默认） / 468 MB
rag = 1 个文本块，检索命中 3 条
hit = 示例：公司制度.md #0 距离=0.8554
seconds = 7.71
streamUpdates = 17
answer = 员工入职满一年后，每年享有五天带薪年假。请至少提前三个工作日向直属主管提交申请，审批通过后方可休假。

# dlmodel
status = 默认模型已就绪：Qwen2.5-0.5B-Instruct Q4_K_M（默认）
file = .../files/llm_models/qwen2.5-0.5b-instruct-q4_k_m.gguf size=491400032
```

## 构建

CI：推送到 `main` 或手动触发 `.github/workflows/build.yml`，产物在 Actions 的
`bgeargaandroid-debug-apk` artifact 中（arm64-v8a，debug 签名）。

CI 会下载 llama.cpp v1.1.0、用 NDK 27 为 arm64 静态编译，并编译 `app/src/main/cpp/llama_jni.cpp`
生成 `libllamabge.so`（约 7 MB，已 strip），然后 Gradle 打包 APK。

本地构建（需 JDK 17 + Android SDK 34 + NDK 27 + CMake）：

```bash
cd android
gradle testDebugUnitTest   # 分词器 / 切块单元测试
gradle assembleDebug       # 需要先按 CI 的步骤生成 jniLibs/arm64-v8a/libllamabge.so
```

## 目录

```
android/                        Android 工程（单模块 app）
  app/src/main/assets/model/    bge-small-zh-v1.5 int8 ONNX + vocab.txt
  app/src/main/assets/samples/  示例文档
  app/src/main/jniLibs/arm64-v8a/libsqlitevec.so   sqlite-vec 扩展
  app/src/main/cpp/llama_jni.cpp                   llama.cpp JNI 封装
  app/src/main/java/.../data/   Embedder / VectorStore / KnowledgeBase / OllamaClient
  app/src/main/java/.../llm/    LlamaBridge / 模型仓库 / 下载器 / 本地生成
  app/src/main/java/.../ui/     Compose 界面与状态
  app/src/test/                 分词器与切块单元测试（CI 运行）
reference/python/              上游 Python 实现（仅作对照，不参与构建）
docs/PORTING.md                移植说明：逐项对照、坑与验证方法
.github/workflows/build.yml    GitHub Actions 构建（含 llama.cpp 交叉编译）
```

## 已知限制

- 仅打包 `arm64-v8a`（体积与 CI 时间考虑）；`llama.cpp` 与 ONNX Runtime 都只带这一个 ABI。
- 默认 0.5B 模型适合口语化问答和资料复述，复杂推理能力有限；可在「设置」里导入 1.5B/3B 的 GGUF
  （下载与运行速度取决于手机）。
- 生成速度为手机 CPU 单机推理，长回答需要数秒到数十秒；生成中可随时「停止」。
- 检索式问答不设相关性阈值，可能返回不相关片段；生成式回答依赖模型能力，请核对来源。
- 图标、界面是本仓库新增的 Android 部分；核心算法与数据结构与上游保持一致。

## 致谢

- [BAAI/bge-small-zh-v1.5](https://huggingface.co/BAAI/bge-small-zh-v1.5) 中文嵌入模型
- [Xenova/bge-small-zh-v1.5](https://huggingface.co/Xenova/bge-small-zh-v1.5) 的 ONNX int8 导出
- [asg017/sqlite-vec](https://github.com/asg017/sqlite-vec) 向量检索扩展
- [requery/sqlite-android](https://github.com/requery/sqlite-android) 支持扩展加载的 SQLite
- [ggml-org/llama.cpp](https://github.com/ggml-org/llama.cpp) 本地 GGUF 推理
- [Qwen2.5-0.5B-Instruct](https://huggingface.co/Qwen/Qwen2.5-0.5B-Instruct-GGUF)（Apache-2.0）默认生成模型
- [microsoft/onnxruntime](https://github.com/microsoft/onnxruntime) 与 HuggingFace tokenizers
