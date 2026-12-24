package com.example.ragdemo.service.parser;

import org.springframework.ai.document.Document;
import org.springframework.core.io.Resource;

import java.io.IOException;
import java.util.List;
import java.util.Set;

/**
 * 单个语料文件的解析器：把不同格式的文件统一转成 Spring AI 的 Document（text + metadata）。
 *
 * <p>M3-A 多语料解析的统一入口：调用方只按扩展名挑解析器，不关心内部用 Tika 还是 POI。</p>
 */
public interface DocumentParser {

    /**
     * 支持的扩展名（小写，不带点），例如 xlsx、md。
     * 语法说明：Set.of(...) 是 JDK 9 引入的不可变集合工厂方法，这里用来声明只读的扩展名集合。
     */
    Set<String> extensions();

    /**
     * 解析单个文件。
     *
     * @param resource 原始文件
     * @param source   相对 docs 目录的路径，会写入 metadata.source，用于引用溯源
     * @return 解析出的原始文档（还没切片）；文件无有效内容时返回空列表
     */
    List<Document> parse(Resource resource, String source) throws IOException;

    /**
     * 统一构造 Document：文本 + source + type 元数据。
     */
    default Document toDocument(String text, String source, String type) {
        java.util.Map<String, Object> meta = new java.util.LinkedHashMap<>();
        meta.put("source", source);
        meta.put("type", type);
        return Document.builder()
                .text(text)
                .metadata(meta)
                .build();
    }
}
