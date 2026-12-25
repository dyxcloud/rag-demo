package com.example.ragdemo.service.chunk;

import org.springframework.ai.document.Document;

import java.util.List;

/**
 * 分块（切分）策略：把一个解析好的原始 Document 切成若干可向量化的切片（M3-B）。
 *
 * <p>解析层只负责把文件读成文本，怎么切成片段由这里决定。
 * 不同语料结构差异很大：Markdown 有标题层级，工单是一行一条记录，
 * 一份 PDF 只有连续段落——同一套切法不可能都合适，所以按策略拆分。</p>
 */
public interface ChunkStrategy {

    /** 策略名，写进日志和 /api/status，方便实验记录对齐 */
    String name();

    /**
     * 切分单个原始文档。
     *
     * @param rawDoc 解析器产出的原始文档（metadata 里带 type / source 等）
     * @return 切片列表；返回的每个 Document 都会保留 rawDoc 的 metadata（可再补充自己的）
     */
    List<Document> split(Document rawDoc);
}
