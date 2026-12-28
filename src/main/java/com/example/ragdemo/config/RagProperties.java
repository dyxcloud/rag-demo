package com.example.ragdemo.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * 对应 application.yml 中的 rag.* 配置。
 *
 * <p>用 record + 构造器绑定，字段名采用 kebab-case 与 yml 对应（topK <-> top-k）。</p>
 *
 * <p>语法说明：{@code record} 是 JDK 16 引入的记录类，编译器自动生成全参构造器、
 * 同名字段访问方法（如 {@code props.topK()}）、{@code equals/hashCode/toString}；
 * 这里用它声明不可变的配置对象，省去手写 getter。</p>
 */
@ConfigurationProperties(prefix = "rag")
public record RagProperties(
        String vectorStore,
        int topK,
        double similarityThreshold,
        int chunkSize,
        int chunkOverlap,
        String chunkStrategy,
        String docsLocation,
        String storePath,
        /** 增量索引的 manifest 文件路径：记录每个 source 上次入库时的 SHA-256 与切片数 */
        String manifestPath,
        String systemPrompt,
        Duration streamTimeout,
        /** 建库时每批 embedding 之间的等待间隔：连续无间隔打接口容易触发 TPM 限流（429 Throttling.AllocationQuota） */
        Duration embedBatchInterval,
        /** 单批 embedding 遇到限流（429）时的最大重试次数（指数退避 5s→10s→20s→40s→60s） */
        int embedMaxRetries,
        Rerank rerank) {

    // record 定义一组不可变的重排配置，Spring Boot 将 rag.rerank.* 绑定到这里。
    public record Rerank(boolean enabled, String model, String baseUrl, int candidateTopK, Duration timeout) {
    }
}
