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
import java.util.regex.Pattern;

/**
 * 通用二进制/标记文档解析器（M3-A）：docx / doc / pdf / html 交给 Apache Tika。
 *
 * <p>Tika 负责抽取正文；这里补齐 source 与 type 元数据，并对 PDF 做一层清洗，丢弃空文本结果
 * （例如扫描版 PDF 没有文字层时，解析结果为空，会被 IngestService 记为“空内容跳过”）。</p>
 *
 * <p>PDF 清洗（2026-12-25）：Tika 会把 PDF 里的超链接注解、页眉页码当正文抽出来，
 * 实测「跨境取号.pdf」的切片有一半是语雀链接、{@code af://n24} 占位符、{@code 2/3} 页码
 * 和被换行截断的 URL 残片，既稀释向量语义又挤占切片。清洗只针对 pdf，
 * docx/html 保持原样（它们的 Tika 输出本来就没有这类注解噪声）。</p>
 */
@Component
public class TikaDocumentParser implements DocumentParser {

    private static final Logger log = LoggerFactory.getLogger(TikaDocumentParser.class);

    /** http(s) 链接：整段去掉（包括查询串和锚点） */
    private static final Pattern URL = Pattern.compile("https?://\\S+");
    /** Tika 把 PDF 超链接注解转成的占位符，例如 af://n24 */
    private static final Pattern LINK_ANNOTATION = Pattern.compile("af://\\S+");
    /** 单独一行的页码：1/3、2/3、第 2 页 */
    private static final Pattern PAGE_NUMBER = Pattern.compile("^第\\s*\\d+\\s*页$|^\\d+\\s*/\\s*\\d+$");
    /** 被换行截断的 URL 路径残片：以 / 开头且带 ? 或 # 或 singleDoc，例如 /dy3gxl/ui0f5n/gco69b?singleDoc# */
    private static final Pattern URL_FRAGMENT = Pattern.compile("^/[^\\s]*(?:singleDoc|[?#])[^\\s]*$");
    /** 单独一行的 URL 随机 ID 残片：纯小写字母数字、至少 8 位且含数字，例如 hty66fkprs7i */
    private static final Pattern ORPHAN_ID = Pattern.compile("^(?=.*\\d)[a-z0-9]{8,}$");

    @Override
    public Set<String> extensions() {
        return Set.of("docx", "doc", "pdf", "html", "htm");
    }

    @Override
    public List<Document> parse(Resource resource, String source) throws IOException {
        List<Document> result = new ArrayList<>();
        List<Document> raw = new TikaDocumentReader(resource).get();
        String extension = extensionOf(source);
        for (Document doc : raw) {
            String text = doc.getText();
            if (text != null && "pdf".equals(extension)) {
                // PDF 先清洗链接 / 注解占位 / 页码，再判断是否为空
                text = cleanPdfText(text);
            }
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
            meta.put("type", extension);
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

    /**
     * 清洗 PDF 抽出的正文（包级可见，方便单测直接验证）。
     *
     * <p>只做“去噪声”，不改写内容：去掉 URL、af:// 注解占位、孤立页码、URL 残片行；
     * 行内 URL 去掉后若整行为空则丢弃；连续空行压成一个。</p>
     */
    static String cleanPdfText(String raw) {
        if (raw == null) {
            return "";
        }
        // 统一换行、把 NBSP 换成普通空格（PDF 抽取里常见）
        String normalized = raw.replace('\u00A0', ' ')
                .replace("\r\n", "\n")
                .replace('\r', '\n');
        List<String> lines = new ArrayList<>();
        for (String line : normalized.split("\n", -1)) {
            String trimmed = line.strip();
            if (trimmed.isEmpty()) {
                lines.add("");
                continue;
            }
            if (PAGE_NUMBER.matcher(trimmed).matches()
                    || LINK_ANNOTATION.matcher(trimmed).matches()
                    || URL_FRAGMENT.matcher(trimmed).matches()
                    || ORPHAN_ID.matcher(trimmed).matches()) {
                continue;
            }
            // 行内嵌 URL：去掉链接本身，保留同一行里的文字；再把去掉链接后留下的连续空格压成一个
            String withoutUrl = URL.matcher(trimmed).replaceAll("")
                    .replaceAll("[ \\t]{2,}", " ")
                    .strip();
            if (withoutUrl.isEmpty()) {
                continue;
            }
            lines.add(withoutUrl);
        }
        // 压掉连续空行（最多保留 1 个），再去首尾空白
        String joined = String.join("\n", lines).replaceAll("\\n{2,}", "\n\n").strip();
        return joined;
    }

    private static String extensionOf(String source) {
        int dot = source.lastIndexOf('.');
        return dot < 0 ? "" : source.substring(dot + 1).toLowerCase();
    }
}
