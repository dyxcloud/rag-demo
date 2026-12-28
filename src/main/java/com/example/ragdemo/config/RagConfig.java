package com.example.ragdemo.config;

import com.alibaba.cloud.ai.dashscope.api.DashScopeApi;
import com.example.ragdemo.service.DashScopeReranker;
import com.example.ragdemo.service.EmptyRetrievalException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.prompt.PromptTemplate;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.rag.advisor.RetrievalAugmentationAdvisor;
import org.springframework.ai.rag.generation.augmentation.ContextualQueryAugmenter;
import org.springframework.ai.rag.generation.augmentation.QueryAugmenter;
import org.springframework.ai.rag.retrieval.search.DocumentRetriever;
import org.springframework.ai.rag.retrieval.search.VectorStoreDocumentRetriever;
import org.springframework.ai.vectorstore.SimpleVectorStore;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.ai.vectorstore.pgvector.PgVectorStore;
import org.springframework.ai.vectorstore.pgvector.PgVectorStore.PgDistanceType;
import org.springframework.ai.vectorstore.pgvector.PgVectorStore.PgIndexType;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.util.Assert;
import org.springframework.web.client.RestClient;

import java.io.File;
import java.io.IOException;
import java.util.List;
import java.util.Optional;

/**
 * RAG 的基础设施：向量库、RetrievalAugmentationAdvisor 与装配好 Advisor 的 ChatClient。
 */
@Configuration
public class RagConfig {

    private static final Logger log = LoggerFactory.getLogger(RagConfig.class);

    /**
     * Advisor 负责改写后的用户消息模板：{context} 是带编号与来源的命中片段，{query} 是原始问题。
     * 约束模型行为的规则仍放在 rag.system-prompt 中，由 RagService 作为 system 消息传入。
     *
     * <p>语法说明：三个双引号 {@code """} 是 JDK 15 的文本块语法，用来写多行字符串，
     * 换行和缩进会自动保留，不需要写 {@code \n} 和 {@code +} 拼接。</p>
     */
    private static final String AUGMENTED_QUERY_TEMPLATE = """
            【参考资料】
            {context}

            【用户问题】
            {query}
            """;

    /**
     * 向量库 Bean（M5，按 rag.vector-store 二选一）。
     *
     * <p>pgvector：数据存在 PostgreSQL 表 vector_store 里（id uuid / content text / metadata json /
     * embedding vector(1024)），服务重启不用重新 embedding；建表与 HNSW 索引由
     * {@code initializeSchema(true)} 在启动时自动完成。距离算子用余弦（COSINE_DISTANCE，对应 {@code <=>}），
     * 与 SimpleVectorStore 的余弦相似度口径一致，方便对照检索结果。</p>
     *
     * <p>HNSW 是近似最近邻索引：建索引后召回是近似的，极端情况下排序可能和暴力检索略有差异；
     * 学习阶段需要完全精确时可把 indexType 改成 NONE（全表扫描）。</p>
     */
    @Bean
    @ConditionalOnProperty(name = "rag.vector-store", havingValue = "pgvector", matchIfMissing = true)
    public PgVectorStore pgVectorStore(JdbcTemplate jdbcTemplate,
                                       EmbeddingModel embeddingModel,
                                       @Value("${spring.ai.dashscope.embedding.dimensions:1024}") int dimensions) {
        PgVectorStore store = PgVectorStore.builder(jdbcTemplate, embeddingModel)
                .dimensions(dimensions)
                .distanceType(PgDistanceType.COSINE_DISTANCE)
                .indexType(PgIndexType.HNSW)
                .initializeSchema(true)
                .build();
        log.info("向量库：pgvector（表 {}，维度 {}，距离 COSINE，索引 HNSW）",
                PgVectorStore.DEFAULT_TABLE_NAME, dimensions);
        return store;
    }

    /**
     * SimpleVectorStore 是内存向量库，适合 demo。
     * 这里额外做了一件事：启动时如果本地已有向量文件，直接 load，
     * 避免每次重启都重新调用 Embedding 接口（既慢又费钱）。
     */
    @Bean
    @ConditionalOnProperty(name = "rag.vector-store", havingValue = "simple")
    public SimpleVectorStore simpleVectorStore(EmbeddingModel embeddingModel, RagProperties props) throws IOException {
        SimpleVectorStore store = SimpleVectorStore.builder(embeddingModel).build();
        File file = new File(props.storePath());
        if (file.exists() && file.length() > 0) {
            store.load(file);
            log.info("已从 {} 加载向量库", file.getAbsolutePath());
        } else {
            log.info("未找到本地向量库文件，等待首次建库：{}", file.getAbsolutePath());
        }
        return store;
    }

    @Bean
    @ConditionalOnProperty(name = "rag.rerank.enabled", havingValue = "true")
    public DashScopeReranker dashScopeReranker(RagProperties props,
                                              @Value("${spring.ai.dashscope.api-key}") String apiKey) {
        RagProperties.Rerank options = props.rerank();
        Assert.isTrue(options.candidateTopK() >= props.topK() && options.candidateTopK() <= 500,
                "rag.rerank.candidate-top-k 必须不小于 rag.top-k，且不超过百炼的 500 条文档上限");
        Assert.isTrue(options.timeout().isPositive(), "rag.rerank.timeout 必须大于 0");
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(options.timeout());
        requestFactory.setReadTimeout(options.timeout());
        DashScopeApi api = DashScopeApi.builder()
                .baseUrl(options.baseUrl())
                .apiKey(apiKey)
                .restClientBuilder(RestClient.builder().requestFactory(requestFactory))
                .build();
        return new DashScopeReranker(api, options.model());
    }

    /**
     * 用 RetrievalAugmentationAdvisor 承载 RAG 的在线链路：
     * 用户问题 → 向量检索 → 可选重排 → 命中片段编号/格式化 → 拼装最终用户消息 → 调用模型。
     *
     * <p>召回为空时，自定义 QueryAugmenter 会在调用模型之前抛异常，保留“空召回直接拒答、
     * 不浪费一次大模型调用”的约定；RagService 捕获异常后返回统一的拒答响应。</p>
     */
    @Bean
    public RetrievalAugmentationAdvisor retrievalAugmentationAdvisor(VectorStore vectorStore, RagProperties props,
                                                                     Optional<DashScopeReranker> reranker) {
        int candidateTopK = reranker.isPresent() ? props.rerank().candidateTopK() : props.topK();
        VectorStoreDocumentRetriever vectorRetriever = VectorStoreDocumentRetriever.builder()
                .vectorStore(vectorStore)
                .topK(candidateTopK)
                .similarityThreshold(props.similarityThreshold())
                .build();

        // 在检索器外面包一层日志：打印向量检索的输入 query，以及命中的片段来源与得分
        DocumentRetriever retriever = query -> {
            log.info("向量检索输入：query=[{}]（topK={}, similarityThreshold={}）",
                    query.text(), candidateTopK, props.similarityThreshold());
            List<Document> hits = vectorRetriever.retrieve(query);
            log.info("向量检索输出：命中 {} 个片段 -> {}", hits.size(),
                    hits.stream().map(d -> d.getMetadata().get("source") + "#"
                            + d.getMetadata().get("chunk_index") + "(score=" + d.getScore() + ")").toList());
            return hits;
        };

        QueryAugmenter contextualAugmenter = ContextualQueryAugmenter.builder()
                .promptTemplate(new PromptTemplate(AUGMENTED_QUERY_TEMPLATE))
                .documentFormatter(RagConfig::formatDocuments)
                .allowEmptyContext(false)
                .build();

        QueryAugmenter failFastOnEmpty = (query, documents) -> {
            if (documents == null || documents.isEmpty()) {
                throw new EmptyRetrievalException();
            }
            return contextualAugmenter.augment(query, documents);
        };

        RetrievalAugmentationAdvisor.Builder advisor = RetrievalAugmentationAdvisor.builder()
                .documentRetriever(retriever)
                .queryAugmenter(failFastOnEmpty);
        // Advisor 的默认 DocumentJoiner 会按向量分数排序，必须在 join 之后精排。
        reranker.ifPresent(model -> advisor.documentPostProcessors(
                (query, documents) -> model.rerank(query.text(), documents, props.topK())));
        return advisor.build();
    }

    @Bean
    public ChatClient chatClient(ChatClient.Builder builder,
                                 RetrievalAugmentationAdvisor retrievalAugmentationAdvisor,
                                 LlmLoggingAdvisor llmLoggingAdvisor) {
        return builder.defaultAdvisors(retrievalAugmentationAdvisor, llmLoggingAdvisor).build();
    }

    /**
     * 给每个命中片段加上 [1] [2] 编号与来源文件名，模型回答时才能按编号引用。
     */
    static String formatDocuments(List<Document> documents) {
        StringBuilder context = new StringBuilder();
        for (int i = 0; i < documents.size(); i++) {
            Document document = documents.get(i);
            context.append('[').append(i + 1).append("] 来源：")
                    .append(document.getMetadata().get("source"))
                    .append('\n').append(document.getText()).append("\n\n");
        }
        return context.toString();
    }
}
