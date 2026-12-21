package com.example.ragdemo.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.vectorstore.SimpleVectorStore;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.io.File;
import java.io.IOException;

/**
 * RAG 的两块基础设施：向量库 与 ChatClient。
 */
@Configuration
public class RagConfig {

    private static final Logger log = LoggerFactory.getLogger(RagConfig.class);

    /**
     * SimpleVectorStore 是内存向量库，适合 demo。
     * 这里额外做了一件事：启动时如果本地已有向量文件，直接 load，
     * 避免每次重启都重新调用 Embedding 接口（既慢又费钱）。
     */
    @Bean
    public SimpleVectorStore vectorStore(EmbeddingModel embeddingModel, RagProperties props) throws IOException {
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
    public ChatClient chatClient(ChatClient.Builder builder) {
        return builder.build();
    }
}
