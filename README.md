# RAG Demo（从零搭建）

一个能跑起来的最小可用 RAG（检索增强生成）项目：Spring Boot 4 + Spring AI 2.1 + 阿里云百炼（DashScope）。

## 它做了什么

```
建库（离线，只跑一次）
  外部 docs/ → 多语料解析（md/Excel/Tika）→ 按标题/行/token 切片 → Embedding 向量化 → 存入向量库（pgvector 表 vector_store，默认；可切回 SimpleVectorStore + JSON）

问答（在线，每次请求）
  问题 → VectorStoreDocumentRetriever 检索 TopK
       → RetrievalAugmentationAdvisor 拼参考资料提示词
       → ChatClient 调用大模型 → 带引用出处返回
```

问答链路现在由 Spring AI 的 `RetrievalAugmentationAdvisor` 编排：`RagConfig` 提供 advisor Bean，`RagService` 只调用 `ChatClient`，并从 `ChatClientResponse.context()` 读取本次命中的文档生成引用。

## 目录结构

```
src/main/java/com/example/ragdemo/
├── RagDemoApplication.java        启动类
├── config/
│   ├── RagConfig.java             向量库（pgvector / simple 条件装配）/ RAG Advisor / ChatClient Bean
│   └── RagProperties.java         绑定 application.yml 的 rag.* 配置
├── service/
│   ├── IngestService.java         建库：全量重建 reindex() + 增量 incrementalIndex()（解析 → 切片 → 向量化）
│   ├── IndexManifestStore.java    增量 manifest 读写（source → SHA-256/chunkCount + 配置签名）
│   ├── IndexReport.java           增量结果统计（新增/更新/删除/未变/重复/失败/写入切片数）
│   ├── parser/                    多语料解析：DocumentParser + Markdown / Excel(POI) / Tika
│   ├── chunk/                     分块策略（M3-B）：ChunkStrategyRouter + Token / Heading / Row 三种切法
│   ├── RagService.java            问答：同步 ask + 流式 streamAsk
│   └── EmptyRetrievalException.java 空召回信号：直接拒答，不调用模型
└── api/
    ├── RagController.java         POST /api/index、GET /api/status、GET /api/ask、GET /api/ask/stream
    ├── GlobalExceptionHandler.java 把 Key 错误翻译成人话
    └── dto/                       AskResponse、Citation、RagStreamEvent
docs/                              外置知识库语料（不进 jar；支持 md/xlsx/docx/pdf/html，图片与 .gz 跳过）
eval/questions.json                评测题库（28 题：20 事实 + 2 综合 + 6 拒答负例）
test-result.md                     评测汇总表（每跑一次追加一行：参数 + 指标）
test-result-detail.md              最近一次评测的逐题明细（自动覆盖）
src/test/java/com/example/ragdemo/eval/RagEvalRunner.java  评测入口（默认 mvn test 不跑）
src/main/resources/
├── application.yml                配置（模型、TopK、阈值、切片大小、流式超时…）
└── static/stream.html             SSE 流式演示页 + 调试信息面板（模型/分片数/参数 + 手动重建索引按钮）
http/                              IDEA HTTP Client 调试文件（见 http/README.md）
├── index.http                     建库 / 重建索引
├── ask.http                       8 个同步问答用例（含拒答验证、参数校验）
├── ask-stream.http                4 个 SSE 流式用例
└── http-client.env.json           环境变量（dev / docker）
```

## 版本矩阵（勿随意升级）

| 组件 | 版本 | 说明 |
|---|---|---|
| Spring Boot | 4.2.0 | Spring AI Alibaba 2.1.0.1 官方对齐版本 |
| Spring AI | 2.1.0 | ChatClient / VectorStore / Document |
| Spring AI Alibaba | 2.1.0.1 | DashScope 适配 |
| JDK | 21+ | 本机 25 可跑 |
| PostgreSQL + pgvector | 17 + 1.0.0 | Docker 容器 `rag-pgvector`（`pgvector/pgvector:pg17`），M5 持久化向量库 |

**踩坑记录（必读）**：Spring AI 的 starter 不传递 optional 依赖，编译能过但打 jar 缺类。以下三个必须显式声明，否则启动就报错：

| 缺失的依赖 | 报错现象 |
|---|---|
| `spring-ai-client-chat` | `NoClassDefFoundError: ChatClient$Builder` |
| `spring-ai-rag` | 找不到 `RetrievalAugmentationAdvisor` |
| `spring-ai-alibaba-dashscope` | `required a bean of type 'EmbeddingModel'` |

## 运行前准备

1. **JDK 21+**（本机是 25，可用）
2. **阿里云百炼 API Key**：登录 <https://bailian.console.aliyun.com/> → 右上角「API-KEY」→ 创建。
   当前选用百炼低价模型：对话 `qwen3.7-flash`、向量 `qwen3.7-text-embedding-flash`（新账号免费额度、单价以百炼控制台为准）。
3. **设置环境变量**（不要写进代码，也不要提交到 Git）：

```powershell
# PowerShell（当前窗口有效）
$env:DASHSCOPE_API_KEY="sk-你的key"

# 永久生效
setx DASHSCOPE_API_KEY "sk-你的key"
```

> 设置用户级环境变量后，必须**重新打开终端 / 完全重启 IDEA**（不是只点 Rerun），新启动的进程才能读到；已经运行的 IDEA 会继续使用旧环境。

4. **本地 PostgreSQL + pgvector（M5，默认向量库）**：Docker Desktop 需先启动，再运行容器（首次会自动拉镜像）：

```powershell
docker run -d --name rag-pgvector `
  -e POSTGRES_USER=rag -e POSTGRES_PASSWORD=ragdemo_local -e POSTGRES_DB=ragdemo `
  -p 5432:5432 -v rag_pgvector_data:/var/lib/postgresql/data `
  pgvector/pgvector:pg17
```

> 应用启动时会自动执行 `CREATE EXTENSION vector` 并建表 `vector_store`（`id uuid / content text / metadata json / embedding vector(1024)`）+ HNSW 余弦索引。
> 容器没起时 `pgvector` 模式会启动失败——要么先 `docker start rag-pgvector`，要么临时把 `application.yml` 的 `rag.vector-store` 改成 `simple`（旧 JSON 模式，不需要数据库）。

## 跑起来

```powershell
# 编译（使用全局 Maven 配置与 ~/.m2 本地仓库）
mvn -B clean package -DskipTests

# 启动（无需额外启动参数；语料目录配置在 application.yml 的 rag.docs-location）
java -jar target/rag-demo-0.0.1-SNAPSHOT.jar
```

> 语料已外置到项目根目录 `docs/`，**不会打进 jar**；jar 只包含代码、`application.yml` 与演示页。
> 要更换语料目录，直接改 `application.yml`：
>
> ```yaml
> rag:
>   docs-location: file:./docs/**            # 相对启动目录
>   # docs-location: file:D:/data/rag-docs/**  # 绝对路径
> ```

### 1) 建库

```powershell
curl -X POST http://localhost:8080/api/index
# {"chunks":9}
```

这一步会真正调用 Embedding 接口（会产生少量费用）。`rag.vector-store=pgvector`（默认）时写入 PostgreSQL 表 `vector_store`，写入即持久化；切到 `simple` 时保存在 `./data/vector-store.json`。
**之后重启不会重复调用**，除非你改了文档、想重建（重建会先 `TRUNCATE` 清空再写入）。全量重建结束后会重写 `data/index-manifest.json`（每个文件的 SHA-256 + 切片数 + 配置签名），作为增量索引的依据。

### 1.5) 增量索引（M5：只处理变化的文件）

```powershell
curl -X POST http://localhost:8080/api/index/incremental
# {"addedFiles":0,"updatedFiles":0,"deletedFiles":0,"unchangedFiles":16,"duplicateFiles":0,"failedFiles":0,"writtenChunks":0}
```

- **必须先跑过一次全量重建**生成 `data/index-manifest.json`；没有 manifest（或 manifest 与向量库不一致）时增量会直接报错并提示先全量重建。
- 规则：
  - 文件 SHA-256 与 manifest 一致 → **未变，跳过**（不解析、不调用 Embedding）；
  - manifest 没有的新文件 → 解析 → 切片 → embedding → 入库（`addedFiles`）；
  - 内容变了 → 按 `source` 删掉旧切片 → 重新解析/embedding（`updatedFiles`）；
  - `docs/` 里删掉的文件 → 按 `source` 删掉它的全部切片（`deletedFiles`）；
  - 新文件内容与其它已入库文件完全相同 → **重复，跳过不重复向量化**（`duplicateFiles`；若原本入库过的文件被改成与另一文件相同，会先删旧切片再去重）；
  - 改了分块策略/大小/重叠、embedding 模型或向量库 → 配置签名变化，增量拒绝执行，请全量重建。
- 增量操作在 `http/index.http` 里有对应请求；必测场景和预期见 `.workbuddy/memory/2026-12-27.md` 与对话记录。

### 2) 提问

```powershell
curl "http://localhost:8080/api/ask?q=年假有几天"
```

> 命令行直接敲中文会 400（shell 没做 URL 编码），要用 `%E5%B9%B4%E5%81%87...` 这种编码形式。
> **推荐改用 [http/](http/README.md) 下的 `.http` 文件**，IDEA 会自动编码，还能跑断言脚本。

返回：

```json
{
  "answer": "根据资料，正式员工入职满12个月后享有带薪年假：工龄1-3年每年5天，3-5年7天，5-10年10天，10年以上15天 [1]。",
  "citations": [
    { "index": 1, "source": "employee-handbook.md", "chunkIndex": 1, "score": 0.82, "text": "..." }
  ],
  "hitCount": 1
}
```

### 3) 问答链路由谁编排

- `RagConfig#retrievalAugmentationAdvisor` 把 `VectorStoreDocumentRetriever`（使用 `rag.top-k` 与 `rag.similarity-threshold`）、`ContextualQueryAugmenter` 和自定义 `QueryAugmenter` 串成一条 Advisor 链，再挂到 `ChatClient` 的默认 advisor 上。
- `RagService` 不再自己调用向量库、也不手拼参考资料，只执行 `chatClient.prompt().system(...).user(question).call().chatClientResponse()`。
- Spring AI 内置的 `ContextualQueryAugmenter.allowEmptyContext(false)` 在空召回时仍会调用模型（只是换成拒答提示词）。本项目要求「空召回不调模型」，所以自定义 `QueryAugmenter` 在召回为空时抛 `EmptyRetrievalException`，由 `RagService` 捕获并返回 `hitCount=0`。
- 命中文档直接从 `ChatClientResponse.context().get(RetrievalAugmentationAdvisor.DOCUMENT_CONTEXT)` 取，按顺序生成 `citations`，不再二次检索，避免两次结果不一致。

### 4) 流式问答（SSE）

```powershell
# -N 关闭 curl 缓冲，才能看到逐条到达的事件
curl -N "http://localhost:8080/api/ask/stream?q=%E5%B9%B4%E5%81%87%E6%9C%89%E5%87%A0%E5%A4%A9"
```

事件契约固定为 `citations → delta* → done`，异常分支为单独的 `refusal` 或 `failed`：

```
event:citations
data: {"citations":[{"index":1,"source":"employee-handbook.md",...}],"hitCount":1}

event:delta
data: {"content":"年假天数"}

event:delta
data: {"content":"根据工龄确定……"}

event:done
data: {"answer":"拼接后的完整回答……"}
```

- 空召回只发 `refusal`（`{"answer":"资料中未找到相关信息。"}`），仍然不调用模型。
- 检索/模型/超时异常统一转成 `failed`（`{"error":"..."}`），不再向 SSE 连接抛异常。
- `rag.stream-timeout` 控制相邻两个事件的最大等待时间，超时后发 `failed` 收尾。
- 实现上复用同一个 `RetrievalAugmentationAdvisor`：`ChatClient...stream().chatClientResponse()` 的每个 chunk 都带着本次召回的 context，第一个 chunk 到达时先发 `citations`，后续文本作为 `delta` 推送。
- 响应头显式带 `Content-Type: text/event-stream;charset=UTF-8`（`RagController` 里 `response.setCharacterEncoding("UTF-8")`），否则 IDEA HTTP Client 等客户端会按 ISO-8859-1 解码中文导致乱码。
- 想直观看到逐字输出效果：启动后打开 <http://localhost:8080/>（自动跳到 `/stream.html`，也可直接访问 `/stream.html`，页面文件 `src/main/resources/static/stream.html`），页面用 `fetch` + `ReadableStream` 解析 SSE 并实时渲染，同时显示每个事件的到达时间线。
- 页面顶部「调试信息」卡片调用 `GET /api/status`，展示：对话模型 / 向量模型（维度）、向量库类型（pgvector / simple）、当前向量库切片数、`top-k`、`similarity-threshold`、`chunk-size`、`chunk-overlap`、分块策略、建库状态、`docs-location`、`store-path`；「手动重建索引」按钮等价于 `POST /api/index`（会调用 Embedding、消耗额度，点击前有确认弹窗；建库中按钮禁用，完成后自动刷新切片数）。
  - 命令行查看：`curl http://localhost:8080/api/status`

### 5) 验证「会拒答」

```powershell
curl "http://localhost:8080/api/ask?q=公司的股票代码是多少"
# {"answer":"资料中未找到相关信息。","citations":[],"hitCount":0}
```

**能拒答，比能回答更重要。** 这是判断 RAG 是否可信的第一道门槛。

## 关键参数怎么调

全在 `application.yml` 的 `rag.*` 下：

| 参数 | 含义 | 调大的效果 |
|---|---|---|
| `top-k` | 每次召回几个片段 | 召回更全，但提示词变长、更贵、更易跑题 |
| `similarity-threshold` | 低于此分数的片段丢弃 | 更严格，减少无关内容，但可能该答的也拒答 |
| `chunk-size` | 切片大小（token） | 片段更完整，但检索精度下降 |
| `chunk-overlap` | 相邻切片重叠量 | 减少「一句话被切断」的损失，代价是冗余 |
| `chunk-strategy` | 分块策略：`structured`（默认，md 按标题 / Excel 一行一片 / 其他 token）、`token`（旧基线）、`heading`、`row` | 改策略比改数字影响更大，必须重建索引 |

调参口诀：**先看召回对不对，再看回答好不好。** 回答错了，九成是召回没捞到正确片段。

### 文本重排（M3-D）

当前默认开启，同步问答和 SSE 共用同一条检索链路。跑纯向量基线时，启动前设置 `RAG_RERANK_ENABLED=false`。已有索引可直接使用。

- `rag.rerank.candidate-top-k` 默认 20，向量召回仍使用 `rag.similarity-threshold`。百炼 `qwen3.7-text-rerank` 重排后取 `rag.top-k` 个片段，默认 4。
- 继续使用 `DASHSCOPE_API_KEY`。如需使用百炼工作空间专属域名，将 `RAG_RERANK_BASE_URL` 设为对应的 API Host，例如 `https://<业务空间ID>.cn-beijing.maas.aliyuncs.com`，不带 `/api/v1`。未指定时沿用配置的 DashScope 域名，默认 `https://dashscope.aliyuncs.com`。
- 在 `stream.html` 调试面板确认开关和候选上限。检查日志中的 `重排完成`、耗时、`totalTokens`，以及 `重排调用失败` 或 `重排结果无效`。回退时使用向量排序前 `top-k` 个片段。引用里的 `score` 是向量相似度，重排分数另见 DEBUG 日志。
- 用同一索引和题库分别关闭、开启重排跑 `RagEvalRunner`。通过 `-Deval.note` 记录两次设置，在评测汇总中比较命中、答对、误拒、延迟，并按运行日志记录重排次数和 token 成本。

## 评测（M4：题库 + 自动跑分）

- 题库：`eval/questions.json`，当前 28 题（20 个单点事实 + 2 个跨段综合 `hard` + 4 个近邻负例 + 2 个远距负例），每题带 `expectedSources` 与 `mustInclude` 事实关键词组。
- 跑一次（真实调用 LLM，会产生费用；在项目根目录执行）：

```powershell
mvn -B test -Dtest=RagEvalRunner
# 可选：给本次实验加备注，写进 test-result.md 的备注列
mvn -B test -Dtest=RagEvalRunner -Deval.note="topk4 thr0.45 chunk400"
```

- 调参对比步骤：改 `application.yml` 的 `rag.top-k` / `rag.similarity-threshold` → 重跑上面的命令；`test-result.md` 会自动追加一行「参数 + 指标」，`test-result-detail.md` 保留最近一次逐题明细（哪一个题没命中、回答摘要都能看到）。
- 改动 `chunk-size` / `chunk-overlap` / `chunk-strategy` / embedding 模型后：**先重建索引**（启动应用执行 `POST /api/index`，或重启后调一次），再跑评测；否则向量库还是旧的。评测表的「分块策略」列会记录本行用的是哪种切法。
- 指标口径（完整定义见 `test-result.md`）：检索命中率、要点覆盖率、答对率、引用支撑率、拒答正确率、误拒率、平均耗时。
- 说明：28 题规模只能发现明显退化，不能用来宣称「提升了 5%」这种小差异（20 题级样本的置信区间约 ±13%）；后续从真实工单问法里往题库里加题。

## 换模型时的坑

- **Embedding 配置没有 `options` 这一层**：正确写法是 `spring.ai.dashscope.embedding.model` / `.dimensions`。写成 `embedding.options.model` 不会报错但不会绑定，实际一直在用默认 `text-embedding-v3`（2026-12-24 发现并修正）。
- 当前 `qwen3.7-flash` 已在 `DashScopeChatEndpoints.MULTIMODAL_MODELS` 白名单里，自动走 `multimodal-generation` 端点，**不需要** `multi-model: true`。此前的 `qwen4-35b-a3b` 不在白名单，才需要 `spring.ai.dashscope.chat.options.multi-model: true` 强制路由（否则报 `400 InvalidParameter: url error`）。
- 换 embedding 模型后必须重建索引：`POST /api/index` 会先清空旧向量再写入，避免新旧模型向量混在一起或重复引用；同时旧阈值（如 0.45）不一定适用于新模型的分数分布，要重新扫。
- 模型名写错、余额不足、免费额度用尽等都会返回 HTTP 400/403，日志里现在会带出 DashScope 的响应体，先看 `request_id` 和 `message`。

## 已知限制（这是 demo，不是生产）

- 向量库默认已换为 PostgreSQL + pgvector（持久化、可按 `source` 删除）；仍保留 `simple`（内存 + JSON，无并发写入保护）仅作对照 → 生产可再评估 **Milvus / Elasticsearch**
- 当前使用 pgvector 向量召回和文本重排。混合检索方案已讨论，暂缓开发与验证。
- 切片按固定 token 数，不看文档结构 → 可改为按标题层级切
- 没有多轮对话、没有鉴权
- 增量索引以**文件**为粒度（SHA-256）：文件改了会整文件重新切片/embedding，不做行级或块级 diff；内容重复的文件只保留排序在前的一份，副本不入库；改分块/embedding/向量库配置后必须全量重建（增量会拒绝执行）
- 评测 v1 是「关键词组 + 拒答话术」自动判分，没有引入 LLM 裁判；开放题/同义表达覆盖有限，也没有人工抽检一致率数据

## 学习进度（2026-12-24）

| 阶段 | 状态 | 说明 |
|---|---|---|
| M1 基础框架与调用链路 | 已完成 | DashScope Chat / Embedding 调通，400 参数校验与异常中文化 |
| M2 基础 RAG 链路 | 已完成 | 建库、检索、引用、空召回拒答、SSE 流式 |
| M3-A 多语料解析 | **已完成** | md/Excel(POI)/docx/pdf/html(Tika) 三解析器；外置 `docs/` 16 文件 1.07MB（终版语料）；单测 + 实机验证 |
| M3-B 分块策略对比 | **已完成** | `structured` 默认（md 按标题+面包屑、Excel 行级、其余 token）；16:40 收尾评测：可答 22/22 全过、平均 1227ms；F15 由 PDF 清噪修复、F14 由题库补同义词修复；N03 判分口径待定 |
| M3-C TopK / 阈值调参 | **已完成** | 扫 topK {2,4}×阈值 {0.42,0.45,0.47,0.50}，五组检索命中率恒 95.5%；4/0.45 可复现（两次完全一致）；保留 4/0.45 基线，结论见 `test-result.md`「M3-C 实验结论」 |
| M3-D 重排 | **已实测，达到验收口径** | 28 题对照中，答对率 95.5%→100%，误拒率 4.5%→0%，平均耗时增加 221 ms。详见 `test-result.md` |
| M4 最小评测集 | **基础设施已完成** | 28 题题库 + `RagEvalRunner` + `test-result.md` 汇总表；**基线待用户重建索引后手动跑** |
| M5 增强检索与工程化 | **pgvector 和增量去重已验证** | 元数据过滤仅作能力验证；混合检索已讨论，暂缓开发与验证；多轮对话已了解原理，暂缓开发与验证 |

## 下一步练习（建议顺序，与 `.agents/PROJECT_PLAN.md` 的 M 路线对齐）

- **混合检索（M5，暂缓）**：候选方案为进程内 Lucene BM25 + pgvector → RRF → 现有重排。两路索引复用切片 ID 和溯源字段，现有规模下可直接用本地 Lucene 索引。详见[项目计划 §6.5](.agents/PROJECT_PLAN.md#65-混合检索m5已讨论暂缓实现与验证)。
- **多轮对话（M5，暂缓）**：已讨论按会话读取历史、在召回前补全追问，以及后续轮次调用改写模型的额外成本。暂缓开发与验证。
