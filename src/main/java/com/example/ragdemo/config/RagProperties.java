package com.example.ragdemo.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 对应 application.yml 中的 rag.* 配置。
 *
 * <p>用 record + 构造器绑定，字段名采用 kebab-case 与 yml 对应（topK <-> top-k）。</p>
 */
@ConfigurationProperties(prefix = "rag")
public record RagProperties(
        int topK,
        double similarityThreshold,
        int chunkSize,
        int chunkOverlap,
        String docsLocation,
        String storePath,
        String systemPrompt) {
}
