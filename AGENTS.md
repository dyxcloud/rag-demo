# AGENTS.md — rag-demo 项目约定

> 本文件是跨 agent 入口：记录项目的技术决策、踩坑结论与规则文档索引。新会话开始前请先读本文件。

## 〇、文档入口（先读这里）

| 文档 | 内容 | 说明 |
|---|---|---|
| `.agents/PROJECT_PLAN.md` | 项目背景、动机、M1–M6 学习路线、M3 实验清单、简历目标 | 长期规划 |
| `.agents/MEMORY.md` | 跨 agent 规则记忆：文档分工、M1–M6 分级、技术点标注规则、协作约定 | **项目规则类记忆优先写这里** |
| `.agents/skills/rag-demo-knowledge/SKILL.md` | Spring AI / DashScope 踩坑速查 | 改代码/排障前查 |
| `TASK_STATE.md` | 交接快照：当前真实进度、阻塞、下一步 | **仅切换agent时读写，方便同步上下文** |

约定：
- 提到要学习/验证的技术点，必须标注「深度 = M几」+「重要程度 = 业界使用广泛度（高/中/低 + 理由）」。
- 新的项目规则/偏好写进 `.agents/MEMORY.md`（或对应 `.agents/` 文档），并在本文件入口区关联；`.workbuddy/memory/` 只做会话日志。
- **编码规则**：用户不熟悉 JDK 11+ 语法，代码中用到新关键字/新语法（`record`、`sealed/permits`、文本块 `"""`、`instanceof` 模式匹配、`switch` 表达式、`var` 等）必须就地写注释说明作用，细则见 `.agents/MEMORY.md §5`。
- **范围红线**：项目核心目的是 Java 后端学经典 RAG 最小 MVP + 面试能讲；任何新知识点先判定「加主线 / 只了解 / 不展开」，不要自动扩进学习计划，细则见 `.agents/MEMORY.md §0` 与 `.agents/PROJECT_PLAN.md §2.4`。
- 进度判断以 `TASK_STATE.md` 和实机验证为准，不要轻信历史对话里的“已完成”。

## 一、技术栈与版本（锁死，勿随意升级）

| 组件 | 版本 | 说明 |
|---|---|---|
| Spring Boot | **4.2.0** | Spring AI Alibaba 2.1.0.1 官方对齐版本，不要升到 4.2.x 其它补丁 |
| Spring AI | **2.1.0** | 核心：ChatClient / VectorStore / Document |
| Spring AI Alibaba | **2.1.0.1** | DashScope 适配 |
| JDK | 21+（本机 25） | `java.version=21`，编译目标 21 |

三个 BOM 必须全部 import，且 `spring-ai-bom` **放最后**（后导入者优先）：
`spring-ai-alibaba-bom` → `spring-ai-alibaba-extensions-bom` → `spring-ai-bom`。

## 二、Optional 依赖坑（本项目最贵的教训）

Spring AI 的 starter **不会传递** optional 依赖，编译能过、打 jar 就缺类。以下三个必须**显式声明**：

```xml
org.springframework.ai:spring-ai-client-chat     <!-- ChatClient，否则 NoClassDefFoundError -->
org.springframework.ai:spring-ai-rag             <!-- RetrievalAugmentationAdvisor -->
com.alibaba.cloud.ai:spring-ai-alibaba-dashscope <!-- DashScopeApi，否则 EmbeddingModel Bean 不创建 -->
```

排查手法：`mvn dependency:tree | findstr optional` 看到 `(optional)` 就说明没传递进来；
启动报 `@ConditionalOnClass did not find required class` 就是这一类问题。

## 三、本机构建约定

- **Maven 直接使用全局配置**：全局 `~/.m2/settings.xml` 已配置国内镜像仓库，本地仓库使用默认的 `~/.m2/repository`。项目内不再保留 `mvn-settings.xml`，运行 `mvn` 时不要加 `-s`，也不要修改 `localRepository` 或代理配置。
- **pwsh 里不要用 `Start-Process` 起 java**：环境变量里同时存在 `NO_PROXY`/`no_proxy` 等大小写重复键，PowerShell 会抛 `已添加了具有相同键的项`。改用后台任务 `java -jar ... | Tee-Object`。
- **`Invoke-WebRequest`/`curl.exe` 出网失败**（schannel SEC_E_NO_CREDENTIALS），但 Java 侧走代理正常。需要下载时用 Java 或 Maven。

## 四、代码结构约定

```
config/   RagConfig(VectorStore / RetrievalAugmentationAdvisor / ChatClient Bean) + RagProperties(record 绑定 rag.*)
service/  IngestService(建库编排) / RagService(问答) / EmptyRetrievalException
service/parser/  DocumentParser 接口 + MarkdownDocumentParser(md/txt) + ExcelDocumentParser(xlsx/xls, POI 行→Document) + TikaDocumentParser(docx/pdf/html，**PDF 额外清噪**：去 http 链接、af:// 注解占位、页码 1/3 与「第 N 页」、URL 换行残片、独立 URL ID 残片)
service/chunk/   ChunkStrategy 接口 + TokenChunkStrategy(固定 token 基线) + HeadingChunkStrategy(md 按标题 + 【标题】面包屑 + heading_path metadata) + RowChunkStrategy(Excel 一行一片，超 2000 字符回退 token) + ChunkStrategyRouter(按 rag.chunk-strategy 与 type 选策略)
api/      RagController + GlobalExceptionHandler + dto/
eval/     评测：eval/questions.json(题库) + src/test/.../eval/RagEvalRunner(跑分，默认不执行) + test-result.md(汇总表) + test-result-detail.md(最近一次明细)
```

- 配置一律走 `rag.*`，绑定在 `RagProperties` record，不要在代码里写死数字。
- **API Key 只能来自环境变量 `DASHSCOPE_API_KEY`**，yml 里写 `${DASHSCOPE_API_KEY:}`，禁止硬编码。
- 检索结果必须带 `source` + `chunk_index` 元数据，回答必须能溯源；多语料解析（M3-A）后还保留 `type`（markdown/excel/pdf/docx/html）、Excel 的 `sheet`/`row` 元数据。
- 多语料入库：语料放在**项目根目录 `docs/`**（外置，**禁止**放回 `src/main/resources/`，jar 只包含代码和配置），`rag.docs-location` 用 `file:./docs/**` 递归扫描，按扩展名分发 `service/parser/` 下解析器；`.gz` 和图片自动跳过；单文件解析失败只记日志不阻断整次建库；Excel 一行数据 → 一个 Document，保留“列名：值”语义。
- 分块策略（M3-B）：`rag.chunk-strategy` 四选一——`structured`（默认，md→heading / excel→row / 其余→token）、`token`（旧基线，做对比用）、`heading`、`row`；`ChunkStrategyRouter` 按文档 metadata.type 路由。heading 策略会给每个切片加 `【标题】A > B > C` 前缀和 `heading_path` 元数据、空正文的容器标题不产出切片、超长小节回退 token 切分；row 策略一行一片、超过 2000 字符回退 token。改 chunk-* 任一项都必须 `POST /api/index` 重建索引。
- 向量化进度：`IngestService` 每 10 批（第 1 批和最后一批也打）输出 `向量化进度：已处理/总数（百分比），已用 x s，预计剩余 y s`；单批失败会打批次与切片范围。`SimpleVectorStore`/`TextSplitter` 的逐文档 INFO 日志已在 yml 降为 WARN。
- **向量库（M5，2026-12-26）**：`rag.vector-store` 二选一——`pgvector`（默认，PostgreSQL，容器 `rag-pgvector`，镜像 `pgvector/pgvector:pg17`，端口 5432）+ `simple`（JSON 文件旧实现，作对照）。切库必须 `POST /api/index` 重建。`RagConfig` 用 `@ConditionalOnProperty` 装配 `PgVectorStore` / `SimpleVectorStore`；`IngestService` 只依赖 `VectorStore` 接口。文件结构：`config/RagConfig` + `rag.vector-store` + `spring.datasource.*`（`application.yml`，库 `ragdemo` 用户 `rag`）；`IngestService` 按 `instanceof PgVectorStore` 分叉。
- pgvector 实现要点（Spring AI 2.1.0）：`PgVectorStore.builder(jdbcTemplate, embeddingModel).dimensions(1024).distanceType(COSINE_DISTANCE).indexType(HNSW).initializeSchema(true)`——`initializeSchema` 默认是 `false`，不显式打开不会建表；启动会 `CREATE EXTENSION vector/hstore/uuid-ossp` 并建表 `id uuid / content text / metadata json / embedding vector(1024)` + HNSW 索引 `spring_ai_vector_index (embedding vector_cosine_ops)`。`metadata` 列类型是 `json`（官方默认，不是 jsonb），过滤查询用 `metadata::jsonb @@ '...'::jsonpath`。**全量清空不能沿用 simple 的 `nin("source", 空列表)`**（JSONPath 会翻译成非法 `!( )`），改为 `TRUNCATE TABLE vector_store`；`currentChunkCount()` 改 `SELECT count(*)`；`simple` 才需要 `save(json)` 落盘。检索相似度口径与 simple 一致（`score = 1 - cosine_distance`，阈值转 `distance < 1 - threshold`）。
- **增量索引（M5，2026-12-27）**：`POST /api/index/incremental`（`IngestService.incrementalIndex()`）返回 `IndexReport{addedFiles, updatedFiles, deletedFiles, unchangedFiles, duplicateFiles, failedFiles, writtenChunks}`；`POST /api/index` 仍为全量重建（清空重来 + 重写 manifest，内容重复文件按路径序只入第一份）。manifest 在 `rag.manifest-path`（默认 `./data/index-manifest.json`，`IndexManifestStore`），结构 `{configSignature, files:{source:{sha256, chunkCount}}}`。增量判断：先删（manifest 有、docs 没有 → 按 source 删切片）；当前文件 hash 未变 → unchanged 跳过（不 embed）；hash 与其他已入库文件相同 → duplicate 跳过（原本入库过则先删旧切片并移除记录）；否则解析（修改先删旧）→ embed → 写 manifest。解析失败保留旧索引；embed 失败清该 source 残留并移除 manifest 记录。**guard**：manifest 空但库非空 / manifest 非空但库空 / `configSignature` 不一致（chunkStrategy|chunkSize|chunkOverlap|vectorStore|embedding.model|embedding.dimensions）→ 抛 `IllegalStateException` 要求先全量重建。**首次用增量前必须先跑一次全量重建生成 manifest**（旧的 pgvector 数据没有 manifest，直接调增量会报上面第一条 guard）。SHA-256（JDK17 `HexFormat`）；离线单测 `IngestServiceIncrementalTest`（8 例，SimpleVectorStore + 桩 EmbeddingModel，不起 Spring 不连 DB）。
- 调试报文日志：`RagConfig` 检索器外层打印 `向量检索输入：query=[...]` 与命中片段来源/得分；`LlmLoggingAdvisor`（order=100，位于 `RetrievalAugmentationAdvisor` 之后）打印 `LLM 调用输入报文`（system + 增强后的 user 全文）与 `LLM 调用输出（同步/流式最终结果）`。
- **元数据过滤定位（2026-12-27 定）**：本项目定位内部工单问答，无权限隔离需求，业务模块（供分销/订单/面单/商品）互相交叉、硬过滤会切小召回池 → **主链路不启用 metadata filter**；只保留 `src/test/.../eval/VectorStoreFilterRunner` 手动验证（写死 `TARGET_SOURCE=docs/oncall-runbook.md`，验证 `source` / `type` 过滤、不存在的 source 返回空、按 `source` 删除只影响该来源；测试方法 `@Transactional` 回滚，不真正删数据）。`Y客户问题记录.xlsx` 有「所属模块」列，但暂不提进 metadata 用于过滤。**按 `source` 删除是增量入库的前置，仍需保留**。`VectorStoreFilterRunner` 跑法：`mvn -B test -Dtest=VectorStoreFilterRunner`（先启动 Docker Desktop + `rag-pgvector`）。
- 召回为空时**直接拒答**，不调用模型（省钱且防幻觉）。
- **问答主链路统一走 `RetrievalAugmentationAdvisor`**（2026-12-22 起）：`RagConfig` 组装 `VectorStoreDocumentRetriever`（`topK` / `similarityThreshold` 取 `RagProperties`）+ `ContextualQueryAugmenter` + 自定义 fail-fast `QueryAugmenter`；`RagService` 只依赖 `ChatClient`，不要重新手写「检索 → 拼提示词」。
- **空召回拒答必须用自定义 `QueryAugmenter` 抛 `EmptyRetrievalException`**：内置 `ContextualQueryAugmenter.allowEmptyContext(false)` 在空文档时仍会调用模型（只是换一段拒答提示词），满足不了本项目的「不调模型」约束。
- 引用不再二次检索：从 `ChatClientRes ponse.context().get(RetrievalAugmentationAdvisor.DOCUMENT_CONTEXT)` 取本次召回的 `List<Document>`，按顺序生成 `Citation`；`ChatClientResponse` 由 `chatClient.prompt()...call().chatClientResponse()` 获取。
- **流式问答（`GET /api/ask/stream`，SSE）**：事件契约为 `citations → delta* → done / refusal / failed`，事件体定义在 `RagStreamEvent`。复用同一个 Advisor，`RagService#streamAsk` 用 `Flux.defer` 包链路，从首个 `ChatClientResponse` 的 context 生成 `citations` 后转发 `delta`；空召回异常被 `BaseAdvisor.adviseStream` 包成 `IllegalStateException`，必须沿 cause 链识别 `EmptyRetrievalException` 再发 `refusal`；其余异常统一转 `failed`，不向 SSE 连接抛。超时看 `rag.stream-timeout`，参数校验（空参/缺参）仍在进入流之前返回 400 JSON。

## 五、接口调试约定

- 接口调试统一用 `http/` 目录下的 IDEA HTTP Client 文件（`.http`），**不要用 curl 敲中文**：命令行不做 URL 编码，Tomcat 会直接返回 400 HTML 页。
- `http/http-client.env.json` 定义 `dev` / `docker` 两套 `host` 变量；新增接口时同步补到对应 `.http` 文件并加 `client.test` 断言。
- 参数校验必须返回 **400**：缺参走 `MissingServletRequestParameterException`，空值走 `IllegalArgumentException`，两者都在 `GlobalExceptionHandler` 里单独处理，不要落到兜底 500。

## 六、模型与评测约定（2026-12-24）

- 当前模型（价格最低档）：LLM `qwen3.7-flash`（`spring.ai.dashscope.chat.options.model`）、Embedding `qwen3.7-text-embedding-flash` 1024 维（`spring.ai.dashscope.embedding.model`）。
- **Embedding 配置没有 `options` 这一层**：`spring.ai.dashscope.embedding.model` / `.dimensions`；写成 `embedding.options.model` 不会绑定、会悄悄用默认 `text-embedding-v3`（历史踩坑，已修）。
- `qwen3.7-flash` 已在 `DashScopeChatEndpoints.MULTIMODAL_MODELS` 白名单，自动走 multimodal-generation 端点，**不要再写 `multi-model: true`**；只有白名单未收录的模型（如 `qwen4-35b-a3b`）才需要强制。
- **qwen3.7-flash 默认开启深度思考**（隐藏 thinking tokens）：实测同题首 token 从 12.2s 降到 1.4s、整答从 13.8s 降到 2.5s（仅靠 `spring.ai.dashscope.chat.options.enable-thinking: false`）。本项目的知识库事实问答已默认关闭；若要做推理题对比，改 `true` 后重跑 `RagEvalRunner`。历史评测基线是思考开启时跑的。
- 换 embedding 模型或改 chunk 参数后必须 `POST /api/index` 重建向量库，否则评判结果不可信。
- `GET /api/status`：返回 `chatModel` / `embeddingModel` / `embeddingDimensions` / `vectorStore`（`pgvector` 或 `simple`）/ `chunkCount`（pgvector 查表 count，simple 读 `vector-store.json` 顶层 key 数）/ `indexing` / `topK` / `similarityThreshold` / `chunkSize` / `chunkOverlap` / `chunkStrategy` / `docsLocation` / `storePath`（pgvector 模式下仅作参考、不再写入）；`stream.html` 顶部调试信息卡片消费此接口，并提供「手动重建索引」按钮（`POST /api/index`，带确认弹窗、建库中禁用）。`IngestService` 提供 `isIndexing()` / `currentChunkCount()`。
- **建库 embedding 限流（2026-12-27）**：百炼返回 `HTTP 429 {"code":"Throttling.AllocationQuota","message":"Allocated quota exceeded..."}` 是 **TPM（每分钟 token）限流**，不是累计额度用尽（官方 FAQ：`Allocated quota exceeded` = 触发 TPM；额度用尽是 `insufficient_quota`；TPM/RPM 一般一分钟内恢复）。全量 1600+ 切片无间隔连打会撞限流。`IngestService`：批间按 `rag.embed-batch-interval`（默认 `300ms`）休眠节流；单批遇 429 按 `rag.embed-max-retries`（默认 5）指数退避 5s→10s→20s→40s→60s 重试；`reindex()` 失败会 `clearVectorStore()` 清掉半截数据，避免不完整索引被检索/评测误用（`/api/status` chunkCount 归 0）。
- 评测命令：`mvn -B test -Dtest=RagEvalRunner`（可加 `-Deval.note="..."`）。评测类名不带 Test 后缀，默认 `mvn test` 不执行；每次运行在 `test-result.md` 追加一行汇总、覆盖 `test-result-detail.md`。改 `application.yml` 的 `rag.top-k` / `rag.similarity-threshold` 直接重跑即可对比。
- `stream.html` 调试面板的「增量索引」按钮调用 `POST /api/index/incremental`，展示 `IndexReport` 统计及后端报错。索引运行时两个入口一起禁用，结束后刷新 `/api/status`。
- **文本重排（M3-D）**：模型选 `qwen3.7-text-rerank`，当前默认开启。开启后按 `rag.rerank.candidate-top-k`（默认 20）召回，`RagConfig` 在 `RetrievalAugmentationAdvisor.documentPostProcessors` 接入精排，避开默认 `DocumentJoiner` 按向量分数重新排序的问题，按 `rag.top-k`（默认 4）输出。复用 DashScope 原生 API，按返回下标选出原 `Document`，引用 `score` 仍表示向量相似度。0 或 1 个候选跳过重排，调用失败或结果无效时回退向量顺序。用日志统计调用、耗时和百炼返回的 token 数，切换重排无需重建索引。启动和评测方法见 README。

## 七、当前状态与下一步

- 已完成：M1/M2 基础链路、SSE、Advisor 主链路、M3-A 多语料解析、日志、M4 评测基础设施（28 题题库 + `RagEvalRunner` + `test-result.md` 汇总表 + 明细）、评测基线（4/0.45，答对率 90.9%，可复现）、M3-C TopK/阈值实验（结论在 `test-result.md`）、**M3-B 分块策略代码**（`structured` 为默认，待重建索引后跑对照）、**M5 pgvector 持久化**（`rag.vector-store=pgvector`；`vector_store` 1674 切片 / 24MB，1024 维 + HNSW 余弦索引；2026-12-27 重建后评测与 JSON 基线主要指标一致：命中 95.5% / 覆盖 93.2% / 答对 90.9% / 拒答 100% / 误拒 4.5% / 1254ms；引用支撑率 68.2%→61.0%，按既定结论不作对比指标）。
- 下一步：其余 M5 按需。评测集不再扩题。详见 `.agents/PROJECT_PLAN.md`。
- 2026-12-27 已实跑通过 `VectorStoreFilterRunner`：source / type 过滤生效、不存在的 source 返回 0 片、按 source 删除只删该来源（1674→1671，-3）、`@Transactional` 回滚后仍 1674；仅作能力验证，不接主链路。
- 2026-12-27 已实现增量去重（`POST /api/index/incremental`、`IndexManifestStore`、`IndexReport`、`IngestService` 重构、`IngestServiceIncrementalTest` 8 例全过、`mvn test` 共 28 例全过）；**尚未在真实 pgvector 上实跑过增量**（需先全量重建生成 manifest）。
- 2026-12-27 记录：首次 pgvector 全量重建在约 970/1674 切片处触发百炼 429 `Throttling.AllocationQuota`（TPM 限流）中断；已加批间节流 `rag.embed-batch-interval: 300ms` + 429 指数退避重试 `rag.embed-max-retries: 5` + 失败清空半截索引；重启重建成功。
- 已知网络现象（2026-12-27）：重建后首次 `/api/ask` 耗时 ~23.8s，日志出现 `HttpClientConnect ... SocketException: Connection reset`（直连 `dashscope.aliyuncs.com/8.140.217.18:443`），随后 **自动重试成功**；连续 3 次 `/api/ask` 1498~1636ms 稳定。属空闲 keep-alive 连接被 reset 的一次性网络事件，非 pgvector 问题；若高频出现再做连接池空闲回收（如 `maxIdleTime`）。
- 2026-12-28 用户确认增量索引功能测试通过。M3-D 重排通过 31 例离线测试、打包与真实接口验证，28 题开关对照达到验收口径：关闭→开启，检索命中率 81.8%→86.4%，答对率 95.5%→100%，误拒率 4.5%→0%，拒答正确率均为 100%，平均耗时 1300→1521 ms。以当日关闭重排的运行作基线，详见 `test-result.md`。
