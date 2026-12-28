---
name: rag-demo-knowledge
description: rag-demo 项目的 Spring AI / DashScope 踩坑速查。当需要修改本项目依赖、启动失败、或新增 RAG 能力（检索、切片、引用、流式）时使用。
---

# rag-demo 速查

## 启动报 NoClassDefFoundError / 找不到 Bean

按顺序查三件事：

1. `org.springframework.ai.chat.client.ChatClient$Builder` 缺失 → 补 `spring-ai-client-chat`
2. `EmbeddingModel` 无候选 Bean → 补 `com.alibaba.cloud.ai:spring-ai-alibaba-dashscope`
3. 想看自动配置为何不生效 → `java -jar xxx.jar --debug`，搜 `Did not match`

根因统一是：**Spring AI 的 starter 不传递 optional 依赖**。

## 已核实可用的 API 签名（2.1.0）

```java
TokenTextSplitter.builder().withChunkSize(int).withChunkOverlap(int)
    .withMinChunkSizeChars(int).withMinChunkLengthToEmbed(int)
    .withMaxNumChunks(int).withKeepSeparator(boolean).build();

SimpleVectorStore.builder(embeddingModel).build();  // save(File) / load(File) / add(List) / similaritySearch(SearchRequest)

SearchRequest.builder().query(q).topK(k).similarityThreshold(t).build();

ChatClient.create(ChatModel) / ChatClient.builder(ChatModel)
chatClient.prompt().system(s).user(u).call().content();

// 问答链路（Spring AI 2.1.0 已核实）
RetrievalAugmentationAdvisor.builder()
    .documentRetriever(VectorStoreDocumentRetriever.builder()
        .vectorStore(vectorStore).topK(k).similarityThreshold(t).build())
    .queryAugmenter(ContextualQueryAugmenter.builder()
        .allowEmptyContext(false).promptTemplate(promptTemplate).build())
    .build();
chatClient.prompt().system(s).user(question).call().chatClientResponse();
ChatClientResponse.context().get(RetrievalAugmentationAdvisor.DOCUMENT_CONTEXT);
```

## 问答链路（Advisor 版）约定

- `RagConfig` 负责建 `RetrievalAugmentationAdvisor` Bean，并在 `chatClient(...)` 里 `defaultAdvisors(advisor)`；`RagService` 不再直接依赖 `VectorStore`。TopK / 阈值仍从 `RagProperties` 注入 `VectorStoreDocumentRetriever`，不要写死。
- **`ContextualQueryAugmenter.allowEmptyContext(false)` 不等于「空召回不调模型」**：它只是把空上下文换成一段拒答提示词，仍然会发请求。本项目必须用自定义 `QueryAugmenter` 在 `documents` 为空时抛 `EmptyRetrievalException`，由 `RagService` 捕获返回 `hitCount=0`。
- 取回答：`response.chatResponse().getResult().getOutput().getText()`；取本次召回：`response.context().get(RetrievalAugmentationAdvisor.DOCUMENT_CONTEXT)`（用 `instanceof List<?>` 后强转，加 `@SuppressWarnings("unchecked")`）。引用直接从这份文档列表生成，禁止再检索一次。
- 自定义提示词模板用 `{context}` 和 `{query}` 占位符；`ContextualQueryAugmenter` 负责把 `documents` 填进 `{context}`，`QuestionAnswerAdvisor` 的占位符约定不要混用。
- **单测坑**：用 `ChatClient.builder(mockChatModel).defaultAdvisors(advisor).build()` 时，Mockito mock 的 `ChatModel#getOptions()` 默认返回 `null`，会在 `DefaultChatClientUtils.toChatClientRequest` 触发 NPE（`ChatOptions.mutate()`）。setUp 里先 `when(chatModel.getOptions()).thenReturn(ChatOptions.builder().build())`；之后不要用 `verifyNoInteractions(chatModel)`，改用 `verify(chatModel, never()).call(any(Prompt.class))` 验证空召回没调模型。
- 已实测：`/api/ask?q=年假有几天` 命中 `employee-handbook.md#0` 并带 `[1]` 引用；`公司的股票代码是多少` 返回 `hitCount=0` 且不调用 ChatModel。

## DashScope 配置键

- 全局：`spring.ai.dashscope.api-key`、`spring.ai.dashscope.base-url`
- Chat：`spring.ai.dashscope.chat.options.{model,temperature,max-tokens,...}`；当前 `qwen3.7-flash` 已在 `DashScopeChatEndpoints.MULTIMODAL_MODELS` 白名单里，会自动走 multimodal-generation 端点，**不要再写 `multi-model: true`**（只有白名单外的模型如 `qwen4-35b-a3b` 才需要）
- Embedding：`spring.ai.dashscope.embedding.{model,dimensions,text-type}` —— **没有 `options` 这一层！** 之前写成 `embedding.options.model` 不会绑定、静默使用默认 `text-embedding-v3`（2026-12-24 修正）
- **qwen3.7-flash 慢的原因**：默认开启深度思考（无 `enable_thinking=false` 时会产出隐藏 reasoning tokens，首 token 前要等 10s+）。`spring.ai.dashscope.chat.options.enable-thinking: false` 实测 12.2s→1.4s（首字）、13.8s→2.5s（整答）。DashScopeChatOptions 还支持 `thinkingBudget` / `preserveThinking` / `reasoningEffort`；开启时可用 `spring.ai.dashscope.chat.options.thinking-display: ...` 或看响应 `reasoning_content` 判断是否在思考。
- 当前 Embedding：`qwen3.7-text-embedding-flash`，支持 256/512/768/1024 维（默认 1024）；单次最多 20 条文本，项目仍按 10 条分批（`IngestService.EMBED_BATCH_SIZE`）

## 多语料解析（M3-A）

- `rag.docs-location` 现为 `file:./docs/**`（**语料外置在项目根目录 docs/，不进 jar**）；按扩展名分发 `service/parser/` 解析器：md/txt → `MarkdownDocumentParser`，xlsx/xls → `ExcelDocumentParser`（Apache POI），docx/pdf/html → `TikaDocumentParser`。`.gz`、图片自动跳过。
- **打包检查**：执行 `jar tf target/rag-demo-*.jar | grep docs` 结果应为空；`src/main/resources/` 只放 `application.yml` 和 `static/`。
- **POI 超链接 ERROR 噪声**：工单 Excel 里粘贴的语雀/TAPD 链接不是合法 URI，POI 加载超链接关系时逐个降级为 dummy-URI 并打 ERROR 堆栈，**解析本身不失败**；已在 yml 关闭 `org.apache.poi.openxml4j.opc.PackageRelationshipCollection` 日志。真正的解析失败看 `IngestService` 的「解析失败，已跳过」。
- **向量化进度**：`IngestService` 每 10 批输出 `向量化进度：x/y（%），批次 a/b，已用 ns，预计剩余 ms`；`SimpleVectorStore` 逐文档的 `Calling EmbeddingModel...` 已降为 WARN，避免刷屏。
- **PDF 噪声清洗**：Tika 会把 PDF 超链接注解/页眉页码当正文抽出，`跨境取号.pdf` 实测切片里一堆语雀 URL、`af://n24`、`2/3`、被换行截断的链接残片，导致向量语义被稀释、检索不着。`TikaDocumentParser.cleanPdfText` 对 pdf 单独清洗（去 URL/af:// 占位/页码/URL 残片/孤立 URL ID、压连续空行），实测该 PDF 由 5 片变 2 片；docx/html 不动。改解析后必须重建索引。
- **不要用 Tika 读工单 xlsx**：它把整表拍平成文本，列语义丢失。POI 逐行读，“列名：值”拼正文，metadata 带 `type=excel`、`sheet`、`row`。
- POI 由 Tika 传递引入，但 pom 显式声明 `poi-ooxml:5.5.1`，避免 Tika 升级顶掉直接调用的 API。
- **TOC 坑**：`erpx.md` 的 `[TOC]` 后面跟的是 NBSP（`\u00a0`），`trim()/strip()` 去不掉；解析前先把 `\u00a0` 替换为普通空格。
- **source 相对路径**：`classpath*:` 下 Resource description 是 URL，用 `resource.getURL().getPath()` 截取 `/docs/` 之后并用 `UriUtils.decode` 还原中文；否则只剩文件名、重名文件分不清。
- 历史实测（2026-12-24 全量 docs 未裁剪时）：raw 18,377 篇 → 19,712 切片（`Y客户问题记录.xlsx` 13,682 行、`研发工单.xlsx` 4,595 行占绝大多数）。当前终版语料已裁剪为 16 文件约 1.07MB（`Y客户问题记录.xlsx` 671 行、`研发工单.xlsx` 492 行、`平台同步物流特性表.xlsx` 88 行），切片数请以 `/api/index` 日志为准。

## 分块策略（M3-B）

- 配置 `rag.chunk-strategy`：`structured`（默认）/`token`/`heading`/`row`；`ChunkStrategyRouter` 按 `metadata.type` 路由（`markdown`→heading，`excel`→row，其余→token）。
- heading 策略：每个切片文本前缀 `【标题】父 > 子 > 当前`，metadata 加 `heading_path`；纯容器标题（正文为空）不产出切片；正文为空的前言按无标题处理；小节超 `chunk-size` 回退 token 切分且每个子片都重复前缀。
- row 策略：一行一片原样返回；单行 > 2000 字符（`RowChunkStrategy.MAX_ROW_CHARS`）回退 token 切分，防止超长切片撑爆 embedding 输入。
- `TokenTextSplitter` 的坑：文本 ≤ chunkSize token 时原样返回一片；≤ `minChunkLengthToEmbed`(5) 字符会返回**空列表**，所以 heading 策略里做了兜底保留原文。
- 实测切片数（16 文件语料，chunk 400/50）：`structured` 1677 vs `token` 1587；差异主要在 md（erpx.md 202 vs 142，因按小节切更细）和长工单行（Y客户 670 vs 700，不再被拦腰切断）。
- **改 `chunk-*` 任一参数都必须重建索引**；评测表 `test-result.md` 已加「分块策略」列。

## 评测（M4）

- 题库 `eval/questions.json`；跑分 `mvn -B test -Dtest=RagEvalRunner`（类名不带 Test，默认 `mvn test` 不执行；可加 `-Deval.note="..."`）。
- 每次运行：控制台逐题 + 汇总；追加一行到 `test-result.md`；覆盖 `test-result-detail.md`（最近一次逐题明细）。
- 改 `rag.top-k` / `rag.similarity-threshold` 直接重跑；改 `chunk-*` 或 embedding 模型必须先 `POST /api/index` 重建。
- 换 embedding 模型后旧阈值（如 0.45）作废，需重新扫描；`data/vector-store.json` 与当前模型必须一致，否则评测结果无意义。
- 判分口径：`mustInclude` 每组同义关键词命中即算该点命中；匹配前统一归一化（去空白/标点/Markdown 符号、全半角）；拒答命中「未找到/未提及/无法确认…」等话术或 `hitCount=0`。
- 演示页 `static/stream.html` 顶部调试面板调用 `GET /api/status`（模型、vectorStore、chunkCount、rag 参数、indexing），并提供手动 `POST /api/index` 按钮（确认弹窗 + 建库中禁用）；`IngestService.isIndexing()` 用 `AtomicBoolean` 维护。chunkCount 在 pgvector 模式下来自 `SELECT count(*)`，simple 模式下读 `vector-store.json` 顶层 key 数（M5 起默认 pgvector）。

## pgvector 向量库（M5，2026-12-26）

- `rag.vector-store` 二选一：`pgvector`（默认）/ `simple`；`RagConfig` 用 `@ConditionalOnProperty` 分别建 `PgVectorStore` / `SimpleVectorStore`，`IngestService` 只依赖 `VectorStore` 接口，内部按 `instanceof PgVectorStore` 分叉。
- Spring AI 2.1.0 `PgVectorStore.builder(jdbcTemplate, embeddingModel)` 必须配 `.dimensions(1024).distanceType(COSINE_DISTANCE).indexType(HNSW).initializeSchema(true)`；`initializeSchema` **默认 false**，不打开不会建表（后续报 `relation "vector_store" does not exist`）。
- 启动自动 `CREATE EXTENSION vector / hstore / "uuid-ossp"`，建表 `vector_store(id uuid primary key default uuid_generate_v4(), content text, metadata json, embedding vector(1024))`，HNSW 索引 `spring_ai_vector_index (embedding vector_cosine_ops)`。`metadata` 列官方是 `json` 不是 `jsonb`，过滤时内部转 `metadata::jsonb @@ '...'::jsonpath`。
- **清空坑**：pgvector 的过滤删除会把表达式翻译成 JSONPath，`nin("source", List.of())` 生成非法 `!( )` → 不能沿用 simple 的清空写法；pgvector 模式用 `TRUNCATE TABLE vector_store`，simple 模式保留 NIN。`currentChunkCount()`：pgvector 走 `SELECT count(*)`，simple 读 JSON 顶层 key 数。只有 simple 需要 `save(json)` 落盘。
- 相似度口径与 simple 一致：`score = 1 - cosine_distance`，阈值条件 `distance < 1 - threshold`（0.45 → 0.55），可同基线对比。
- 依赖：`spring-ai-pgvector-store`（spring-ai-bom 管版本）+ `spring-boot-starter-jdbc` + `org.postgresql:postgresql`；`application.yml` 的 `spring.datasource.*` 指向 `jdbc:postgresql://localhost:5432/ragdemo`（用户 `rag`）。simple 模式也需要这组依赖，只是不真正查询数据库。
- Docker：容器 `rag-pgvector`（镜像 `pgvector/pgvector:pg17`，`-p 5432:5432`，数据卷 `rag_pgvector_data`）；Docker Desktop 装在 `%LOCALAPPDATA%\Programs\DockerDesktop\resources\bin`，若终端找不到 `docker` 命令就把该目录加到 PATH 或写全路径。`docker exec rag-pgvector psql -U rag -d ragdemo -c "\d vector_store"` 可看表结构。
- `RagEvalRunner` 不再检查 `vector-store.json`，改用 `ingestService.currentChunkCount() == 0` 判断是否已建库（两种后端通用）。
- **建库限流（2026-12-27）**：百炼 `429 Throttling.AllocationQuota / Allocated quota exceeded` 是每分钟 token（TPM）限流，不是额度用尽；一般 1 分钟内恢复。`rag.embed-batch-interval`（默认 300ms，每批后 sleep）+ `rag.embed-max-retries`（默认 5，5s→10s→20s→40s→60s 退避，只对 429/Throttling/rate limit 重试）；`reindex()` 失败（重试耗尽或其它异常）会 `clearVectorStore()` 防止留下半截数据。判断限流看异常 message 是否含 429 / Throttling / Allocated quota / rate limit / too many requests（沿 cause 链，最多 10 层）。
- **检索连接 reset 不等于失败**：日志 `WARN ... r.netty.http.client.HttpClientConnect ... java.net.SocketException: Connection reset` + 请求很慢但最终成功，是到 `dashscope.aliyuncs.com:443` 的 TCP 连接瞬时断开（空闲 keep-alive 被回收/网络抖动，直连无代理），Spring AI 客户端内置重试兜住。2026-12-27 重建后首次 `/api/ask` 耗时 23.8s（15:15:36.821→15:16:00.580，15:15:58 reset），随后连测 3 次 1498~1636ms 正常。向量检索耗时绝大部分是 query embedding 网络调用，pgvector SQL 毫秒级。若高频复发再考虑连接池空闲回收（`maxIdleTime`）。
- **1674 切片** 是 2026-12-27 pgvector 全量重建的最终数（不是 1677）。评测结果：命中 95.5% / 覆盖 93.2% / 答对 90.9% / 拒答 100% / 误拒 4.5% / 平均 1254ms，与 JSON 基线吻合；引用支撑率 61.0% vs 68.2%（按既定结论不作对比指标，受 topK/并列命中影响）。
- **元数据过滤验证（2026-12-27）**：主链路不启用过滤（决策见 AGENTS §六）；验证用手动 runner `src/test/.../eval/VectorStoreFilterRunner`（`mvn -B test -Dtest=VectorStoreFilterRunner`，需 Docker Desktop + `rag-pgvector` 运行）。用法：`SearchRequest.builder().query(q).topK(k).similarityThreshold(t).filterExpression(filter).build()`，filter 用 `new FilterExpressionBuilder().eq("source", "...").build()`（Builder 同时支持字符串形式）；删除 `vectorStore.delete(fb.eq("source", "docs/oncall-runbook.md").build())`。runner 方法加 `@Transactional`，删除与查询走同一事务，测试结束自动回滚、不破坏 1674 条数据；写死的 source 是 `docs/oncall-runbook.md`，对照 source 是 `docs/employee-handbook.md`。
  - 已实跑（2026-12-27）：过滤 source 命中 3 片全为 oncall-runbook；type=excel 命中 4 片全为 excel；不存在的 source 命中 0；按 source 删除 1674→1671（该 source 3 片），employee-handbook 仍 3；`@Transactional` 回滚后数据库仍 1674 条。

## 增量索引 / 去重（M5，2026-12-27）

- 入口：`POST /api/index/incremental` → `IndexReport`（`addedFiles / updatedFiles / deletedFiles / unchangedFiles / duplicateFiles / failedFiles / writtenChunks`）。
- manifest：`rag.manifest-path`（默认 `./data/index-manifest.json`），`IndexManifestStore` 读写，JSON 结构 `{configSignature, files:{source:{sha256, chunkCount}}}`；SHA-256 用 JDK 17 `HexFormat`。
- 典型报错「向量库里有 N 个切片但没有 manifest」「manifest 有 N 个文件记录但向量库为空」「索引配置已变化」→ 都是先执行 `POST /api/index` 全量重建。首次使用增量前必须有 manifest（旧的 pgvector 数据也要先全量一次）。
- 规则：未变（hash 相同）跳过不 embed；新增→入库；修改→先按 source 删旧再入库；删除→按 source 删；hash 与其他已入库文件相同→重复跳过（若原本入库过的文件改成重复内容，先删旧切片并移出 manifest）；解析失败保留旧索引等下次重试；embed 失败清该 source 残留并移出 manifest（按新增重试）。`reindex()` 全量重建后重写 manifest（全量也做内容去重，按路径序保留第一份）。
- 配置签名 `chunkStrategy|chunkSize|chunkOverlap|vectorStore|embedding.model|embedding.dimensions`：改任一项增量拒绝执行，必须全量重建。
- 离线单测：`IngestServiceIncrementalTest`（8 例：新增/未变/重复新增/修改/改成重复/删除/manifest 丢失/配置签名变化），用 SimpleVectorStore + 伪 EmbeddingModel 桩 + 临时 docs，不依赖 Spring/DB/真实 API。

## 调参优先级

回答不对时，先看 `citations` 里有没有正确片段：
- 没有 → 调 `top-k` 上调、`similarity-threshold` 下调、`chunk-size` 调整
- 有但答错 → 改 `system-prompt` 约束

不要一上来就换模型。
