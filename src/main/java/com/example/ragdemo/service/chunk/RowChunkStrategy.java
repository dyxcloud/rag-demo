package com.example.ragdemo.service.chunk;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.document.Document;

import java.util.List;

/**
 * 记录型语料策略：Excel 一行 = 一个切片，不再切（M3-B）。
 *
 * <p>工单、问题记录、特性表这类语料，一行本来就是一条完整记录（问题 + 解决方案），
 * 按 token 硬切会把同一条工单拆成两半，问题在前半、答案在后半，检索到哪个都不完整。
 * 所以这里直接原样返回，保留行列名语义。</p>
 *
 * <p>兜底：单行超过 {@link #MAX_ROW_CHARS} 字符时仍回退 token 切分，
 * 避免个别超长工单把单个切片撑得过大（超出 embedding 输入限制、挤占上下文）。</p>
 */
public class RowChunkStrategy implements ChunkStrategy {

    private static final Logger log = LoggerFactory.getLogger(RowChunkStrategy.class);

    /** 单行工单允许的最大字符数，超过就回退 token 切分 */
    static final int MAX_ROW_CHARS = 2000;

    private final TokenChunkStrategy fallback;

    public RowChunkStrategy(int chunkSize, int chunkOverlap) {
        this.fallback = new TokenChunkStrategy(chunkSize, chunkOverlap);
    }

    @Override
    public String name() {
        return "row";
    }

    @Override
    public List<Document> split(Document rawDoc) {
        String text = rawDoc.getText() == null ? "" : rawDoc.getText();
        if (text.length() <= MAX_ROW_CHARS) {
            return List.of(rawDoc);
        }
        log.debug("工单行过长（{} 字符，超过 {}），回退 token 切分：source={}",
                text.length(), MAX_ROW_CHARS, rawDoc.getMetadata().get("source"));
        return fallback.split(rawDoc);
    }
}
