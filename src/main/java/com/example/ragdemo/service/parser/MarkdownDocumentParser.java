package com.example.ragdemo.service.parser;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.document.Document;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Markdown / 纯文本解析器（M3-A）。
 *
 * <p>只做“读取 + 轻量清洗”，不负责按标题切块（那是 M3-B 分块策略的实验内容，
 * 这里先保持一篇文档一个 Document，交给 TokenTextSplitter 做基线切片）。</p>
 *
 * <p>清洗内容：
 * 1. 去掉 [TOC] 占位行；
 * 2. 把图片语法 {@code ![alt](path)} 替换成「（图片：alt）」，避免本地图片路径污染检索；
 * 3. 统一换行、压缩连续空行。</p>
 */
@Component
public class MarkdownDocumentParser implements DocumentParser {

    private static final Logger log = LoggerFactory.getLogger(MarkdownDocumentParser.class);

    /** Markdown 图片语法：![alt](path) */
    private static final Pattern IMAGE_PATTERN = Pattern.compile("!\\[([^\\]]*)]\\(([^)]+)\\)");

    @Override
    public Set<String> extensions() {
        return Set.of("md", "markdown", "txt");
    }

    @Override
    public List<Document> parse(Resource resource, String source) throws IOException {
        // getContentAsString 默认按 UTF-8 读，避免中文在 Windows 上乱码
        String raw = resource.getContentAsString(StandardCharsets.UTF_8);
        String cleaned = clean(raw);
        if (cleaned.isBlank()) {
            log.warn("Markdown 解析结果为空：{}", source);
            return List.of();
        }
        return List.of(toDocument(cleaned, source, "markdown"));
    }

    static String clean(String raw) {
        if (raw == null) {
            return "";
        }
        // 去 UTF-8 BOM，统一 \r\n 为 \n；把不换行空格（NBSP）换成普通空格，
        // 否则 "[TOC]\u00a0\u00a0" 这种行 trim 不掉
        String text = raw.replace("\uFEFF", "")
                .replace('\u00A0', ' ')
                .replace("\r\n", "\n")
                .replace('\r', '\n');

        // 1) 图片语法替换成文字占位（不读图片内容，OCR 不在 MVP 范围）
        Matcher matcher = IMAGE_PATTERN.matcher(text);
        StringBuffer sb = new StringBuffer();
        while (matcher.find()) {
            String alt = matcher.group(1) == null ? "" : matcher.group(1).trim();
            String replacement = alt.isEmpty() ? "（图片）" : "（图片：" + alt + "）";
            // appendReplacement 会把 $ 和 \ 当特殊符号，必须用 quoteReplacement 转义
            matcher.appendReplacement(sb, Matcher.quoteReplacement(replacement));
        }
        matcher.appendTail(sb);
        text = sb.toString();

        // 2) 去掉 [TOC] 行；图片替换后的行保留
        List<String> lines = new ArrayList<>();
        for (String line : text.split("\n", -1)) {
            if ("[TOC]".equalsIgnoreCase(line.trim())) {
                continue;
            }
            lines.add(line.stripTrailing());
        }
        text = String.join("\n", lines);

        // 3) 压缩连续 3 个以上空行为 2 个空行，去掉首尾空白
        text = text.replaceAll("\\n{3,}", "\n\n").trim();
        return text;
    }
}
