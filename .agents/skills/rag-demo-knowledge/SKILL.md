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
- Chat：`spring.ai.dashscope.chat.options.{model,temperature,max-tokens,...}`
- Embedding：`spring.ai.dashscope.embedding.options.{model,dimensions,text-type}`，默认模型 `text-embedding-v3`
- **text-embedding-v3 单次最多 10 条文本**，批量入库要按 10 分批（IngestService.EMBED_BATCH_SIZE）

## 多语料解析（M3-A）

- `rag.docs-location` 现为 `file:./docs/**`（**语料外置在项目根目录 docs/，不进 jar**）；按扩展名分发 `service/parser/` 解析器：md/txt → `MarkdownDocumentParser`，xlsx/xls → `ExcelDocumentParser`（Apache POI），docx/pdf/html → `TikaDocumentParser`。`.gz`、图片自动跳过。
- **打包检查**：执行 `jar tf target/rag-demo-*.jar | grep docs` 结果应为空；`src/main/resources/` 只放 `application.yml` 和 `static/`。
- **POI 超链接 ERROR 噪声**：工单 Excel 里粘贴的语雀/TAPD 链接不是合法 URI，POI 加载超链接关系时逐个降级为 dummy-URI 并打 ERROR 堆栈，**解析本身不失败**；已在 yml 关闭 `org.apache.poi.openxml4j.opc.PackageRelationshipCollection` 日志。真正的解析失败看 `IngestService` 的「解析失败，已跳过」。
- **向量化进度**：`IngestService` 每 10 批输出 `向量化进度：x/y（%），批次 a/b，已用 ns，预计剩余 ms`；`SimpleVectorStore` 逐文档的 `Calling EmbeddingModel...` 已降为 WARN，避免刷屏。
- **不要用 Tika 读工单 xlsx**：它把整表拍平成文本，列语义丢失。POI 逐行读，“列名：值”拼正文，metadata 带 `type=excel`、`sheet`、`row`。
- POI 由 Tika 传递引入，但 pom 显式声明 `poi-ooxml:5.5.1`，避免 Tika 升级顶掉直接调用的 API。
- **TOC 坑**：`erpx.md` 的 `[TOC]` 后面跟的是 NBSP（`\u00a0`），`trim()/strip()` 去不掉；解析前先把 `\u00a0` 替换为普通空格。
- **source 相对路径**：`classpath*:` 下 Resource description 是 URL，用 `resource.getURL().getPath()` 截取 `/docs/` 之后并用 `UriUtils.decode` 还原中文；否则只剩文件名、重名文件分不清。
- 实测全量语料（2026-12-24）：raw 18,377 篇 → 19,712 切片；其中 `Y客户问题记录.xlsx` 13,682 行 → 14,116 片、`研发工单.xlsx` 4,595 行 → 4,617 片、业务文档约 890 片。**全量建库会触发大量 Embedding 调用，首次调试先缩小 `docs-location` 范围（如 `classpath*:docs/业务文档/**`）**。

## 调参优先级

回答不对时，先看 `citations` 里有没有正确片段：
- 没有 → 调 `top-k` 上调、`similarity-threshold` 下调、`chunk-size` 调整
- 有但答错 → 改 `system-prompt` 约束

不要一上来就换模型。
