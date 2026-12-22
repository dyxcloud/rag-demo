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

## 调参优先级

回答不对时，先看 `citations` 里有没有正确片段：
- 没有 → 调 `top-k` 上调、`similarity-threshold` 下调、`chunk-size` 调整
- 有但答错 → 改 `system-prompt` 约束

不要一上来就换模型。
