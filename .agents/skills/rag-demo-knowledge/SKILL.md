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
```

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
