package com.example.ragdemo.service;

import com.example.ragdemo.config.RagProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.document.Document;
import org.springframework.ai.reader.tika.TikaDocumentReader;
import org.springframework.ai.transformer.splitter.TokenTextSplitter;
import org.springframework.ai.vectorstore.SimpleVectorStore;
import org.springframework.ai.vectorstore.filter.FilterExpressionBuilder;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.stereotype.Service;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 建库（离线阶段）：读取文档 → 切片 → 向量化 → 存入向量库。
 *
 * <p>这是 RAG 的 Indexing 阶段，只在文档变化时执行，不参与每次问答。</p>
 */
@Service
public class IngestService {

    private static final Logger log = LoggerFactory.getLogger(IngestService.class);

    /** DashScope text-embedding-v3 单次请求最多 10 条文本，分批提交更稳妥 */
    private static final int EMBED_BATCH_SIZE = 10;

    private final SimpleVectorStore vectorStore;
    private final RagProperties props;

    public IngestService(SimpleVectorStore vectorStore, RagProperties props) {
        this.vectorStore = vectorStore;
        this.props = props;
    }

    /**
     * 全量重建索引。
     *
     * @return 本次写入的切片数量
     */
    public synchronized int reindex() throws IOException {
        List<Resource> resources = resolveDocs();
        if (resources.isEmpty()) {
            throw new IllegalStateException("没有找到任何文档，请检查 rag.docs-location 配置：" + props.docsLocation());
        }

        // 1) 切片器：按 token 切，保留重叠，避免一句话被切断后语义丢失
        TokenTextSplitter splitter = TokenTextSplitter.builder()
                .withChunkSize(props.chunkSize())
                .withChunkOverlap(props.chunkOverlap())
                .withMinChunkSizeChars(30)
                .withMinChunkLengthToEmbed(5)
                .withMaxNumChunks(10_000)
                .withKeepSeparator(true)
                .build();

        List<Document> chunks = new ArrayList<>();
        for (Resource resource : resources) {
            // 2) 读取器：Tika 能吃 md / txt / pdf / docx / html
            List<Document> raw = new TikaDocumentReader(resource).get();
            String source = resource.getFilename() == null ? resource.getDescription() : resource.getFilename();

            List<Document> split = splitter.apply(raw);
            for (int i = 0; i < split.size(); i++) {
                Document d = split.get(i);
                // 3) 给每个切片打上来源信息，后面回答时才能引用出处
                Map<String, Object> meta = new LinkedHashMap<>(d.getMetadata());
                meta.put("source", source);
                meta.put("chunk_index", i);
                chunks.add(Document.builder()
                        .id(d.getId())
                        .text(d.getText())
                        .metadata(meta)
                        .build());
            }
            log.info("已切片 {} -> {} 片", source, split.size());
        }

        // 4) 重建索引前先清空旧向量：SimpleVectorStore.add 是追加而不是覆盖，
        //    不清空会导致重复切片；更换 embedding 模型后旧向量还会与新向量混在一起。
        //    SimpleVectorStore 没有 clear()，用 NIN 空列表构造全匹配条件删除全部文档。
        vectorStore.delete(new FilterExpressionBuilder().nin("source", List.<Object>of()).build());

        // 5) 写入向量库（内部会调用 Embedding 模型），分批避免超出接口限制
        for (int i = 0; i < chunks.size(); i += EMBED_BATCH_SIZE) {
            int end = Math.min(i + EMBED_BATCH_SIZE, chunks.size());
            vectorStore.add(chunks.subList(i, end));
        }

        // 6) 落盘，下次启动直接复用
        File file = new File(props.storePath());
        File parent = file.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs()) {
            throw new IOException("无法创建向量库目录：" + parent.getAbsolutePath());
        }
        vectorStore.save(file);

        log.info("建库完成：{} 篇文档，{} 个切片，已保存到 {}", resources.size(), chunks.size(), file.getAbsolutePath());
        return chunks.size();
    }

    private List<Resource> resolveDocs() throws IOException {
        PathMatchingResourcePatternResolver resolver = new PathMatchingResourcePatternResolver();
        Resource[] found = resolver.getResources(props.docsLocation());
        List<Resource> list = new ArrayList<>();
        for (Resource r : found) {
            if (r.exists() && r.isReadable()) {
                list.add(r);
            }
        }
        return list;
    }
}
