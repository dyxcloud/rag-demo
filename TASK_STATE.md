# TASK_STATE.md — rag-demo 交接快照

> 更新时间：2026-12-28 14:02（Asia/Shanghai）
> 仓库：`C:\WorkSpace\Projects\rag-demo`；分支 `master`；HEAD `5cc62ed 增量索引`
> 接手顺序：先读 `AGENTS.md` → `.agents/PROJECT_PLAN.md` → `.agents/MEMORY.md` → `.agents/skills/rag-demo-knowledge/SKILL.md` → 本文件。
> 约定：本文件是切换 agent 时的读写交接快照；规则/约定以 `AGENTS.md` 与 `.agents/` 为准。进度以本文件和实机验证为准，别轻信历史对话里的“已完成”。

## 0. 先看结论（2026-12-28 14:02 实况）

1. **代码可编译、单测全过**：`mvn -B test` 28 例全过（2026-12-27 最后一次运行；新增 8 例增量单测）。工作区干净，只有 3 个未跟踪日志：`eval-filter.log`、`eval-pgvector.log`、`run-pgvector.log`（可删，未提交）。
2. **当前没有服务在跑**：8080 空闲；**Docker Desktop 当前未启动**（docker daemon pipe 不可达），`rag-pgvector` 容器需先启动 Docker Desktop 才可用。上次实测数据库为 **1674 行 / 24MB**（2026-12-27）。
3. **`data/index-manifest.json` 还不存在**：增量去重代码已完成并通过离线单测，但**还没在真实 pgvector 上跑过**。必须先启动应用 → `POST /api/index` 全量重建一次生成 manifest，才能测增量（详见 §6）。
4. **本次最新完成**：M5 增量索引/去重（commit `5cc62ed`）；上一个已完成是 pgvector 持久化（`3ffe896`）+ 元数据过滤能力验证 runner（`5c13b63`）。
5. **下一步主线**：① 真实 pgvector 上验证增量去重 → ② **M3-D 重排**（已定为主线必做，定位「实践验证 + 原理讲解」，验收只要求基准不下降，不要求涨分）。
6. **固定决策（别推翻重做）**：
   - 元数据过滤**不接问答主链路**（内部工单问答无权限隔离，业务模块交叉，硬过滤会降召回），只保留 `VectorStoreFilterRunner` 做能力验证；但按 `source` 删除仍保留（增量前置）。
   - 评测集**冻结**（28 题，不再扩题/调优）；N03「年假折现」口径不再动。
   - 学习范围红线：只做经典 RAG 最小 MVP + 面试能讲；任何新知识点先判「加主线 / 只了解 / 不展开」（`.agents/PROJECT_PLAN.md §2.4`）。

## 1. 项目定位与硬约束

- **定位**：Java 后端（求职方向 Java 后端 + AI 应用工程化）的个人学习项目，场景是 **ERP 售后工单知识库问答助手**；不是算法岗，不转行。
- **核心目的只有四条**：Java 后端学 RAG 基础；简历/面试能讲清；代码实现经典 RAG 最小 MVP；了解业界常用知识点流程与原理。
- **技术栈（锁死，勿升级）**：JDK 21+（本机 25）、Spring Boot **4.2.0**、Spring AI **2.1.0**、Spring AI Alibaba **2.1.0.1**、阿里云百炼 DashScope（LLM `qwen3.7-flash`，Embedding `qwen3.7-text-embedding-flash` 1024 维）、PostgreSQL 17 + pgvector（Docker 容器 `rag-pgvector`，Spring AI `PgVectorStore`）。
- **硬约束**：只能用脱敏样例/公开资料，不上传公司涉密内容；个人 demo 不写成生产上线；简历只写实际跑过、能当场解释、最好能演示的组件和指标。
- **回答风格要求**：讨论技术点必须标注「深度 = M几」+「重要程度 = 业界使用广泛度（高/中/低 + 理由）」；代码中用到 JDK 11+ 新语法（`record` / `sealed` / 文本块 / `instanceof` 模式匹配 / `switch` 表达式 / `var` 等）必须就地写注释说明（用户不熟悉这些语法）。
- **素材**：项目根目录 `docs/`（外置，16 个文件，约 1.07MB：2 篇示例 md + 业务文档 md/docx/pdf/html + 3 个工单 xlsx；`docs.7z` 是备份归档）。`doc-noimg/` 是历史全量语料目录，当前不用。

## 2. 学习路线与当前进度

| 级别 | 内容 | 状态（2026-12-28） |
|---|---|---|
| **M1** 基础框架与调用链路 | Spring Boot + Spring AI Alibaba + DashScope API、配置、异常中文化、400 校验、http 调试 | 已完成 |
| **M2** 基础 RAG 链路 | 解析 → 切片 → 向量化 → 检索 → Prompt 注入 → 回答 + 引用 + 空召回拒答；SSE 流式 `/api/ask/stream` | 已完成（Advisor 主链路 + SSE + 引用 + 拒答均实机验证） |
| **M3** 关键环节深挖 | A 多语料解析 / B 分块策略 / C TopK 阈值 / D 重排 | A 完成（3 解析器 + PDF 清噪）；B 完成（`structured` 默认，md 按标题、Excel 一行一片、其余 token）；C 完成（0.42~0.50 命中率恒 95.5%，保留 4/0.45）；**D 未开始（主线必做）** |
| **M4** 评测闭环 | 28 题题库（20 fact + 2 hard + 4 近邻负例 + 2 远距负例）、`RagEvalRunner`、`test-result.md` 汇总 + `test-result-detail.md` 明细 | 基础设施完成并跑过多次；评测集冻结 |
| **M5** 增强检索与工程化 | pgvector 持久化、元数据过滤能力验证、按 source 删除、增量/去重、限流重试、SSE | pgvector 完成并对照评测；过滤 runner 实跑通过；**增量/去重代码完成、离线单测通过、真实 pgvector 上未实跑**；混合检索/多轮对话/Redis/Token 统计等未开始（按需） |
| **M6** 有界 Agentic RAG | 检索封装 Tool、查询改写、最多 2 轮、与固定基线对比 | 未开始，加分项，不投入主线 |

**M3-D 重排的既定口径**（`.agents/PROJECT_PLAN.md §6.4`）：大召回（topK 15～20）→ 百炼 rerank 模型（gte-rerank 系列）→ 取 topN 3～5；接入点优先 `VectorStoreDocumentRetriever` 的 `documentPostProcessor`（不要改 RagService 手写检索）；记录重排前后 topN 命中/答对率、延迟增量、rerank 调用次数与成本到 `test-result.md`；能讲清 bi-encoder vs cross-encoder、什么情况值得上重排。

## 3. 已落地能力索引（代码在哪、关键决策）

```
config/   RagConfig(VectorStore 二选一 / RetrievalAugmentationAdvisor / ChatClient / 检索日志包装)
          RagProperties(record 绑定 rag.*) + LlmLoggingAdvisor(order=100，打 LLM 输入与最终输出)
service/  IngestService(全量重建 + 增量索引编排) / RagService(同步 + 流式问答)
          EmptyRetrievalException / IndexManifestStore / IndexReport
service/parser/  MarkdownDocumentParser(md/txt) / ExcelDocumentParser(POI 一行一 Document) / TikaDocumentParser(docx/pdf/html，PDF 清噪)
service/chunk/   Token / Heading(【标题】面包屑 + heading_path) / Row(Excel 一行一片，>2000 字符回退 token) / ChunkStrategyRouter
api/      RagController(POST /api/index、POST /api/index/incremental、GET /api/ask、GET /api/ask/stream、GET /api/status)
          + GlobalExceptionHandler + dto/(AskResponse/Citation/RagStreamEvent)
static/   stream.html(SSE 演示页 + 调试信息卡片 + 手动重建按钮) / index.html(跳转)
eval/     eval/questions.json(28 题) + src/test/.../eval/RagEvalRunner(手动跑分) + VectorStoreFilterRunner(手动验证过滤/删除)
```

关键决策（细节在 `AGENTS.md §四/§六`，改代码前必读）：
- 问答主链路统一走 `RetrievalAugmentationAdvisor`；空召回用自定义 fail-fast `QueryAugmenter` 抛 `EmptyRetrievalException`，**不调模型**；引用从 `ChatClientResponse.context()` 取本次召回文档，不二次检索。
- 向量库 `rag.vector-store` 二选一：`pgvector`（默认）/ `simple`（JSON 对照）。`PgVectorStore` 用 `.dimensions(1024).distanceType(COSINE_DISTANCE).indexType(HNSW).initializeSchema(true)`；表 `vector_store(id uuid, content text, metadata json, embedding vector(1024))`，HNSW 索引 `spring_ai_vector_index (embedding vector_cosine_ops)`。
- pgvector 全量清空必须 `TRUNCATE TABLE vector_store`；**不能**沿用 simple 的 `nin("source", 空列表)`（JSONPath 翻译成非法 `!( )`）。
- Embedding 配置**没有 `options` 层**（`spring.ai.dashscope.embedding.model/dimensions`）；`qwen3.7-flash` 不走 `multi-model: true`；`enable-thinking: false` 是实测决策（首字 12.2s→1.4s，整答 13.8s→2.5s）。
- 建库限流防护：`rag.embed-batch-interval: 300ms` 批间休眠；`rag.embed-max-retries: 5` 对 429/Throttling 指数退避 5s→10s→20s→40s→60s；全量重建失败 `clearVectorStore()` 清掉半截数据。
- 元数据过滤：主链路不启用；`VectorStoreFilterRunner` 用写死的 `TARGET_SOURCE=docs/oncall-runbook.md`、`OTHER_SOURCE=docs/employee-handbook.md` 验证 `source`/`type` 过滤、不存在 source 返回 0、按 source 删除只删该来源（`@Transactional` 回滚，不真删数据）。

## 4. 最近一步：增量索引 / 去重（commit `5cc62ed`，代码完成、待实机验证）

新增/改动：
- `service/IndexManifestStore.java`：读写 `data/index-manifest.json`，结构 `{configSignature, files:{source:{sha256, chunkCount}}}`；路径 `rag.manifest-path`。
- `service/IndexReport.java`：`record` 统计 `addedFiles / updatedFiles / deletedFiles / unchangedFiles / duplicateFiles / failedFiles / writtenChunks`。
- `service/IngestService.java`：拆出 `parseAndChunk / embedChunks / deleteBySource / flushSimpleStore / sha256 / configSignature` 等；`reindex()` 全量重建并重写 manifest（内容重复文件按路径序只入第一份）；新增 `incrementalIndex()`。
- `api/RagController.java`：新增 `POST /api/index/incremental`，返回 `IndexReport`；`POST /api/index` 仍是全量重建。
- `http/index.http`：增量请求 + 断言；`README.md §1.5` 有示例输出。
- `src/test/.../IngestServiceIncrementalTest.java`：8 例离线测试（SimpleVectorStore + 桩 EmbeddingModel + 临时 docs 目录，不起 Spring 不连 DB 不调 API）：新增 / 未变不 embed / 新增重复 / 修改 / 改成与其他文件重复 / 删除 / manifest 丢失 fail-fast / 配置签名变化 fail-fast。

增量规则：先删（manifest 有、docs 已无 → 按 source 删全部切片）；逐文件：SHA-256 未变 → unchanged 跳过不 embed；hash 与其他已入库文件相同 → duplicate 跳过（若该 source 原来入库过则先删旧切片并移出 manifest）；manifest 没有 → 解析→embed→入库（added）；有但 hash 变了 → 先按 source 删旧→重解析→embed（updated）。解析失败保留旧索引；某文件 embed 失败只清该 source 残留并移出 manifest。**guard**：manifest 空但库非空 / manifest 非空但库空 / `configSignature`（`chunkStrategy|chunkSize|chunkOverlap|vectorStore|embedding.model|embedding.dimensions`）不一致 → 抛 `IllegalStateException`，要求先 `POST /api/index` 全量重建。

**尚未做**：真实 pgvector 上的增量实测（缺 manifest）；重启后全量重建 + 按场景跑一遍是下一任第一件事。

## 5. 当前环境与实机事实

- **Docker**：安装目录 `%LOCALAPPDATA%\Programs\DockerDesktop`（`resources\bin` 未进当前 shell PATH，需 `$env:Path += ";$env:LOCALAPPDATA\Programs\DockerDesktop\resources\bin"`）；Docker Desktop 当前**未运行**。容器名 `rag-pgvector`，镜像 `pgvector/pgvector:pg17`，`-p 5432:5432`，数据卷 `rag_pgvector_data`，`POSTGRES_USER=rag`、`POSTGRES_PASSWORD=ragdemo_local`、`POSTGRES_DB=ragdemo`。启动 Docker Desktop 后若容器没自动起：`docker start rag-pgvector`。Docker Desktop 无官方中文界面；自动登出是网页会话过期，不影响本地使用。
- **pgvector 库**：扩展 `vector 1.0.0`；`vector_store` 表最近实测 **1674 行 / 24MB**（structured，1024 维）；`SELECT count(*) FROM vector_store;` 可验证。
- **本地文件**：`data/vector-store.json`（24.7MB，2026-12-25，simple 后端旧产物，当前 pgvector 不用它）；**`data/index-manifest.json` 不存在**。
- **应用**：8080 当前空闲，没有后台服务。用户通常在 IDEA 里启动（需环境变量 `DASHSCOPE_API_KEY`）。`mvn spring-boot:run` 也可以（后台启动 + `Tee-Object`，不要用 PowerShell `Start-Process` 起 java，会因大小写重复环境变量报错）。
- **评测结果（`test-result.md` 关键行）**：
  - 2026-12-25 16:40 structured（JSON/simple，当时最新）：命中 100% / 覆盖 100% / 答对 100% / 支撑 69.3% / 拒答正确 83.3%（N03 未过）/ 误拒 0% / 1227ms。
  - 2026-12-27 15:17 structured（pgvector，1674 切片）：命中 95.5% / 覆盖 93.2% / 答对 90.9% / 支撑 61.0% / 拒答 100% / 误拒 4.5% / 1254ms（F15 检索未命中被拒答、F16 部分要点未覆盖）。
  - 与 JSON 基线（2026-12-25 16:21 structured：95.5/93.2/90.9/68.2/100/4.5/1156ms）主要指标一致；但**未复现 16:40 的 100% 行**，差异原因未归因（候选：pgvector HNSW 是近似检索、topK=4 边界命中不同；或当时语料/代码细微差别）。做重排前后对比前，建议先重跑一次当前基线确认。
  - 引用支撑率按既定结论**不作对比指标**（受 topK/并列命中影响）。
- **已知网络/限流现象**：
  - 百炼 `429 Throttling.AllocationQuota / Allocated quota exceeded` 是 TPM 限流，不是额度用尽；已用节流 + 重试处理，别把 `embed-batch-interval`/`embed-max-retries` 去掉。
  - 空闲后首次 `/api/ask` 曾出现 `SocketException: Connection reset`（直连 dashscope）并耗时 ~23.8s，之后 Spring AI 自动重试成功；连测 3 次 1498~1636ms 稳定。属一次性 keep-alive 回收，不是 pgvector 问题；仅高频出现再做连接池 `maxIdleTime`。

## 6. 下一步接手顺序（按优先级）

### 第 1 步：真实 pgvector 上验证增量/去重（当前最优先）
1. 启动 Docker Desktop，确认 `rag-pgvector` Up（必要时 `docker start rag-pgvector`）。
2. 启动应用（IDEA 或 `mvn spring-boot:run`），确认 `GET /api/status` 返回 `vectorStore=pgvector`、`chunkCount=1674`。
3. 调一次 `POST /api/index` **全量重建**：清空 → 重解析 → 重新 embedding 1674 片 → 写 `data/index-manifest.json`。约 2–3 分钟（300ms 批间节流 + 可能 429 重试），有少量费用。完成后确认 manifest 文件存在、`/api/status` `chunkCount=1674`。
4. 按场景测增量（`POST /api/index/incremental`，中文调试用 `http/index.http`，别用 curl 敲中文）：
   - 未变化：`unchangedFiles=16`，其余 0，`writtenChunks=0`，不调 embedding。
   - 新增 `docs/xxx.md`：`addedFiles=1`、切片数增加、可命中。
   - 复制现有文件为副本：`duplicateFiles=1`、`addedFiles=0`、切片数不变、manifest 不含副本、不调 embedding。
   - 修改新增文件：`updatedFiles=1`，旧文本搜不到、新文本可搜到。
   - 删除新增文件：`deletedFiles=1`，切片数回落，检索不再出现该 source。
   - 重命名：`deletedFiles=1 + addedFiles=1`（除非内容与别的文件重复）。
   - 改成与别的文件相同：`duplicateFiles=1`，旧切片删除、manifest 移除。
   - 损坏 xlsx / 空 md：`failedFiles=1` 或仅日志跳过，不影响其他文件，不写 manifest。
   - 改 `rag.chunk-size` 后调增量：应报「索引配置已变化…请先执行全量重建」；改回来。
   - 删 `data/index-manifest.json` 后调增量：应报「向量库里有 N 个切片但没有 manifest…」。
5. 测完清理测试文件，确认 `chunkCount` 回到 1674、manifest 干净；同步文档（`AGENTS.md §七`、`README.md`、`.workbuddy/memory/2026-12-28.md`）。可选：重跑 `RagEvalRunner` 确认指标未变。

### 第 2 步：M3-D 重排（主线必做，"实践验证 + 原理讲解"）
- 按 `.agents/PROJECT_PLAN.md §6.4` 执行：候选 topK 15～20 → 百炼 rerank（gte-rerank 系列）→ topN 3～5；对接 `VectorStoreDocumentRetriever` 的 `documentPostProcessor`（可能需要确认 2.1.0 API 是否支持/如何扩展；不支持则在检索器外包一层自定义 `DocumentRetriever`，但不要改回 `RagService` 手写检索）。
- 验收：同参数重跑 `RagEvalRunner` 与当前基线对照，**可答命中/答对不下降、误拒不增加**即通过；把重排前后 topN 命中、答对率、延迟增量、rerank 调用成本记进 `test-result.md`（备注或新增列）。
- 原理要能口述：bi-encoder（向量检索，独立编码、快、可预建索引）vs cross-encoder（query+doc 拼接打分、准、慢、不能预建索引）→ 召回用向量 + 精排用重排；以及「候选多/正确片段排得靠后」才值得上重排，否则只加延迟。

### 第 3 步及以后（按需，不自动扩主线）
- M5 其余：BM25 + 向量混合检索（RRF）、多轮对话 `ChatMemory`（指代消解）、Token 统计、异步入库等——先判定「加主线 / 只了解 / 不展开」再动手。
- M6 Agentic RAG：只了解概念，不做。
- 简历素材准备：从已真实验证的能力与指标里挑 2～3 条；未实跑过的别写。

## 7. 常用命令与调试入口

```powershell
# 单测（28 例，离线，不连 DB / 不调 API）
mvn -B test

# 过滤 + 按 source 删除验证（需 Docker Desktop + rag-pgvector 在运行）
mvn -B test -Dtest=VectorStoreFilterRunner

# 评测跑分（需应用已启动且向量库已建好；写 test-result.md 汇总 + 覆盖 detail）
mvn -B test -Dtest=RagEvalRunner -Deval.note="说明文字"

# 查 pgvector 行数（docker 需先在 PATH 里）
docker exec rag-pgvector psql -U rag -d ragdemo -c "SELECT count(*) FROM vector_store;"
```

- 接口：`POST /api/index`（全量重建）、`POST /api/index/incremental`（增量）、`GET /api/ask?q=...`、`GET /api/ask/stream`（SSE）、`GET /api/status`；`http/*.http` 为 IDEA HTTP Client 调试文件（中文参数走 `.http`，curl 直接敲中文会被 Tomcat 400）。
- 页面：<http://localhost:8080/stream.html>（SSE 演示 + 调试面板 + 手动重建按钮）。
- 编译：`mvn -B -q -DskipTests compile`。写 Java 文件注意**不要写 UTF-8 BOM**（之前出现过 BOM 导致编译报非法字符）；PowerShell `Set-Content -Encoding UTF8` 默认会带 BOM，用 `[System.IO.File]::WriteAllText(..., New-Object System.Text.UTF8Encoding($false))` 或直接用编辑工具。
- 文档同步规则：规则/约定写 `.agents/MEMORY.md` 并在 `AGENTS.md` 入口关联；踩坑写 `.agents/skills/rag-demo-knowledge/SKILL.md`；日常日志追加 `.workbuddy/memory/YYYY-MM-DD.md`；`AGENTS.md §七` 与 `README.md` 的状态/进度在每次里程碑后同步；`TASK_STATE.md` 只在切换 agent 时更新。

## 8. 关键文档索引

| 文档 | 内容 |
|---|---|
| `AGENTS.md` | 项目约定入口：技术栈/版本、optional 依赖坑、构建约定、代码结构、接口调试、模型与评测、当前状态与下一步 |
| `.agents/PROJECT_PLAN.md` | 背景/动机/范围红线、M1–M6 路线、M3 四类实验清单（含重排口径）、评测计划、简历目标 |
| `.agents/MEMORY.md` | 规则记忆：文档分工、M 分级、技术点标注规则、协作约定 |
| `.agents/skills/rag-demo-knowledge/SKILL.md` | Spring AI / DashScope / pgvector / 限流 / 增量 踩坑速查 |
| `README.md` | 运行说明、目录结构、建库/增量/问答示例、评测方式、已知限制、学习进度 |
| `test-result.md` / `test-result-detail.md` | 评测汇总表（每次一行）/ 最近一次逐题明细 |
| `eval/questions.json` | 28 题题库（含 expectedSources、mustInclude 同义词组） |
| `http/` | `index.http`、`ask.http`、`ask-stream.http`、`http-client.env.json`、`README.md` |
| `.workbuddy/memory/2026-12-2x.md` | 每日会话日志（12-27 记录了 pgvector 限流、过滤 runner、增量实现） |
