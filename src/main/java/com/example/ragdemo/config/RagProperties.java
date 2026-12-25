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
        int topK,
        double similarityThreshold,
        int chunkSize,
        int chunkOverlap,
        String chunkStrategy,
        String docsLocation,
        String storePath,
        String systemPrompt,
        Duration streamTimeout) {
}
