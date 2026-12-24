package com.example.ragdemo.service.parser;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.document.Document;
import org.springframework.ai.reader.tika.TikaDocumentReader;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 通用二进制/标记文档解析器（M3-A）：docx / doc / pdf / html 交给 Apache Tika。
 *
 * <p>Tika 负责抽取正文；这里补齐 source 与 type 元数据，并丢弃空文本结果
 * （例如扫描版 PDF 没有文字层时，解析结果为空，会被 IngestService 记为“空内容跳过”）。</p>
 */
@Component
public class TikaDocumentParser implements DocumentParser {

    private static final Logger log = LoggerFactory.getLogger(TikaDocumentParser.class);

    @Override
    public Set<String> extensions() {
        return Set.of("docx", "doc", "pdf", "html", "htm");
    }

    @Override
    public List<Document> parse(Resource resource, String source) throws IOException {
        List<Document> result = new ArrayList<>();
        List<Document> raw = new TikaDocumentReader(resource).get();
        for (Document doc : raw) {
            String text = doc.getText();
            if (text == null || text.isBlank()) {
                continue;
            }
            Map<String, Object> meta = new LinkedHashMap<>();
            // 保留 Tika 给出的元数据（标题、作者等），过滤掉 null 键值避免下游 NPE
            doc.getMetadata().forEach((key, value) -> {
                if (key != null && value != null) {
                    meta.put(key, value);
                }
            });
            meta.put("source", source);
            meta.put("type", extensionOf(source));
            result.add(Document.builder()
                    .text(text.trim())
                    .metadata(meta)
                    .build());
        }
        if (result.isEmpty()) {
            log.warn("Tika 解析结果为空（可能是扫描版 PDF / 无文字层）：{}", source);
        }
        return result;
    }

    private static String extensionOf(String source) {
        int dot = source.lastIndexOf('.');
        return dot < 0 ? "" : source.substring(dot + 1).toLowerCase();
    }
}
