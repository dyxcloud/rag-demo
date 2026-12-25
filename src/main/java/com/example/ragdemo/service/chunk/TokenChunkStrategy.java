package com.example.ragdemo.service.chunk;

import org.springframework.ai.document.Document;
import org.springframework.ai.transformer.splitter.TokenTextSplitter;

import java.util.List;

/**
 * 基线策略：固定 token 切分（M3-B）。
 *
 * <p>不看文档结构，按 token 数硬切，相邻切片重叠 chunkOverlap 个 token。
 * 这是 M2 阶段一直使用的默认切法，保留它是为了做对比基线——
 * 只有和它比过，才能说“结构感知切分更好”。</p>
 */
public class TokenChunkStrategy implements ChunkStrategy {

    private final TokenTextSplitter splitter;

    public TokenChunkStrategy(int chunkSize, int chunkOverlap) {
        // 语法说明：链式 builder——每个 withXxx 返回同一个 Builder，最后 build() 才生成对象
        this.splitter = TokenTextSplitter.builder()
                .withChunkSize(chunkSize)
                .withChunkOverlap(chunkOverlap)
                .withMinChunkSizeChars(30)
                .withMinChunkLengthToEmbed(5)
                .withMaxNumChunks(10_000)
                .withKeepSeparator(true)
                .build();
    }

    @Override
    public String name() {
        return "token";
    }

    @Override
    public List<Document> split(Document rawDoc) {
        return splitter.apply(List.of(rawDoc));
    }
}
