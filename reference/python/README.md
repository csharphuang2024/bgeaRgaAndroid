# 本地中文知识问答 Demo

使用 Python、ONNX Runtime（通过 FastEmbed）、`BAAI/bge-small-zh-v1.5` 和 SQLite 的 `sqlite-vec` 扩展实现本地知识库。这里将需求中的“sqlite-svc”理解为 **sqlite-vec**；它是 SQLite 向量检索扩展，不是独立的数据库服务。

默认不需要大语言模型：返回最相近的原文及来源，属于**检索式问答**，不是自动总结。可选使用 Ollama 根据检索结果生成回答。嵌入模型与 SQLite 都在本地运行；首次使用需联网下载依赖和模型，之后缓存可用时无需联网。选择远程 Ollama 地址时，问题和检索到的资料会发送给该服务。

## 网页界面

在项目目录运行（需先按下方步骤安装依赖和准备模型）：

```powershell
.\.venv\Scripts\python web_app.py
```

浏览器打开 `http://127.0.0.1:8765`，选择 UTF-8 的 `.txt` 或 `.md` 文件导入，然后选择 Ollama 模型并提问；也可以选“仅检索资料”。回答下方可展开参考原文。默认读取和保存当前目录的 `knowledge.db`，与命令行使用同一个库。终端保持运行，按 Ctrl+C 停止服务。

网页导入使用文件名标识：再次上传同名文件会替换网页导入的旧内容；不同目录里的同名文件也会互相替换。网页导入和命令行按文件路径导入属于不同来源，即使文件相同也会产生两份记录。网页一次一个文件处理，单文件最多约 1.4 MB，使用 300 字符、50 字符重叠分块。文件不会被保存为原始文件，只保存文本块与向量；请保留原始文件。界面没有删除功能。当前网页每次提问独立检索，不会传入之前的对话；不设置相关性阈值，结果可能不相关。

服务仅绑定本机，不能直接供手机或局域网访问，也没有用户认证，不应作为公网服务使用。可使用 `--port 端口`、`--db 数据库路径`、`--model-dir 模型目录`、`--ollama-url 地址` 调整配置；如连接远程 Ollama，问题与参考资料会发送到远程服务。模型加载和生成需要时间，期间请求依次处理。

## 命令行快速开始（Windows PowerShell）

需要 Python 3.10–3.12、支持加载扩展的 SQLite（推荐 3.41+）以及网络连接用于安装依赖和首次下载模型。

```powershell
python -m venv .venv
.\.venv\Scripts\python -m pip install -r requirements.txt
.\.venv\Scripts\python knowledge_demo.py ingest examples\公司制度.md --chunk-size 90 --overlap 15
.\.venv\Scripts\python knowledge_demo.py ask "年假怎么申请？"
```

程序优先加载项目内 `models\bge-small-zh-v1.5` 中的 ONNX 模型；也可在子命令前用 `--model-dir` 指定 FastEmbed 兼容的本地模型目录。该目录不存在时，FastEmbed 会尝试联网下载到其缓存，`--cache-dir` 可以指定缓存位置。本机模型来自 [魔搭 Qdrant/bge-small-zh-v1.5](https://modelscope.cn/models/Qdrant/bge-small-zh-v1.5)，对应 FastEmbed 使用的上游 ONNX 版本；模型文件约 90 MiB，未纳入版本管理，迁移项目时需一并复制模型目录或重新下载。显式指定的模型目录不存在时会报错，不会自动下载。

`.txt` 和 `.md` 均按 UTF-8 读取，可一次导入多个文件；每个文件分别提交。同一路径再次导入会原子替换该文件的旧索引。文件删除或移动不会自动更新数据库，请重新导入或新建数据库。

```powershell
.\.venv\Scripts\python knowledge_demo.py --db my-knowledge.db ingest a.txt b.md --chunk-size 300 --overlap 50
.\.venv\Scripts\python knowledge_demo.py --db my-knowledge.db ask "我的问题" --top-k 3 --max-distance 0.8
```

`--db`、`--cache-dir` 和 `--model-dir` 位于子命令前。文本按照字符数和重叠长度切块，不按 token 精确计数；模型有 token 上限，超长块可能被截断。示例默认 300 字符，并不保证所有语言或文本均不截断，请针对实际文档调整。检索使用归一化向量的 L2 距离，越小越相近；阈值应根据数据集标注校准，示例的 `0.8` 并非通用阈值。默认不设置阈值，即使内容无关也可能返回最近结果；生成式回答也可能出现幻觉，请核对来源。

## 可选：Ollama 生成式问答

自行安装并启动 Ollama，并准备合适的中文生成模型，例如 `ollama pull qwen2.5:3b`，然后：

```powershell
.\.venv\Scripts\python knowledge_demo.py ask "年假怎么申请？" --ollama-model qwen2.5:3b
```

默认请求 `http://127.0.0.1:11434`；可用 `--ollama-url` 指向其他服务。答案和检索来源都会显示。检索资料是不可信输入，提示词不能保证阻止提示注入；不要在未增加权限控制和审核的情况下处理敏感或不可信资料。

## 扩展与安卓迁移

- `Embedder` 和 `VectorStore` 是接口；`KnowledgeBase` 不依赖具体实现。替换嵌入模型时必须匹配维度和查询预处理，并使用新数据库或重建索引。数据库记录模型标识和维度，防止误用不同的向量空间；如果修改了同名模型的版本、预处理或分块策略，也应重建索引。
- 文档加载目前仅支持 UTF-8 文本；可以先将 PDF、网页等转换成文本，再复用 `KnowledgeBase.ingest`，或增加独立加载器。来源目前使用文件绝对路径。
- 这是桌面 Python 原型，**不是开箱即用的 Android APK**。安卓可以考虑 Kotlin/Java + ONNX Runtime Mobile 与 sqlite-vec 的 Android 原生构建，移植切块、查询指令、向量归一化和数据库约定；需要自行处理 Android ABI、扩展加载、tokenizer、模型资源及应用生命周期。Python、FastEmbed 和 sqlite-vec 的桌面 wheel 不代表 Android 可直接安装；安卓上的兼容性与性能尚未验证。Ollama 也不随此项目部署到手机，纯离线生成需要另行集成本地生成模型运行时。
- sqlite-vec 尚未到 v1，项目固定了当前扩展版本；升级时请验证数据库及查询兼容性。

## 测试

```powershell
.\.venv\Scripts\python -m unittest discover -s tests -v
```

测试使用确定性的假嵌入和真实 sqlite-vec，不需要下载模型；实际模型及下载需要另行运行上述导入和问答命令验证。
