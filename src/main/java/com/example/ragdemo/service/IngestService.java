package com.example.ragdemo.service;

import com.example.ragdemo.config.RagProperties;
import com.example.ragdemo.service.chunk.ChunkStrategyRouter;
import com.example.ragdemo.service.parser.DocumentParser;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.SimpleVectorStore;
import org.springframework.ai.vectorstore.filter.FilterExpressionBuilder;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.stereotype.Service;
import org.springframework.web.util.UriUtils;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 建库（离线阶段）：读取多语料文档 → 按扩展名分发解析器 → 切片 → 向量化 → 存入向量库。
 *
 * <p>这是 RAG 的 Indexing 阶段，只在文档变化时执行，不参与每次问答。</p>
 *
 * <p>M3-A：解析逻辑拆到 {@link DocumentParser} 实现里（md / Excel / Tika 通用），
 * 本类只负责编排：选解析器、汇总 Document、切片、向量化、落盘。</p>
 */
@Service
public class IngestService {

    private static final Logger log = LoggerFactory.getLogger(IngestService.class);

    /** qwen3.7-text-embedding-flash 单次请求最多 20 条文本；按 10 条分批更稳妥，也方便进度输出 */
    private static final int EMBED_BATCH_SIZE = 10;

    private final SimpleVectorStore vectorStore;
    private final RagProperties props;
    private final List<DocumentParser> parsers;
    /** 分块策略路由（M3-B）：按 rag.chunk-strategy 与文档类型选 token / heading / row */
    private final ChunkStrategyRouter chunker;
    /** 当前是否正在重建索引：供 /api/status 展示、前端禁用按钮，避免重复触发 */
    private final AtomicBoolean indexing = new AtomicBoolean(false);

    public IngestService(SimpleVectorStore vectorStore,
                         RagProperties props,
                         List<DocumentParser> parsers) {
        this.vectorStore = vectorStore;
        this.props = props;
        this.parsers = parsers;
        this.chunker = ChunkStrategyRouter.from(props);
    }

    /**
     * 全量重建索引。
     *
     * @return 本次写入的切片数量
     */
    public synchronized int reindex() throws IOException {
        indexing.set(true);
        try {
            return doReindex();
        } finally {
            indexing.set(false);
        }
    }

    public boolean isIndexing() {
        return indexing.get();
    }

    /**
     * 当前向量库里的切片条数：SimpleVectorStore 的 JSON 顶层就是 id -> 内容 的 map。
     * 页面调试面板和评测会把这条数量和参数放在一起看，确认索引与配置是否对应。
     */
    public int currentChunkCount() {
        File file = new File(props.storePath());
        if (!file.exists() || file.length() == 0) {
            return 0;
        }
        try {
            JsonNode root = new ObjectMapper().readTree(file);
            return root != null && root.isObject() ? root.size() : 0;
        } catch (IOException ex) {
            log.warn("统计向量库切片数失败：{}", ex.getMessage());
            return 0;
        }
    }

    private int doReindex() throws IOException {
        List<Resource> resources = resolveDocs();
        if (resources.isEmpty()) {
            throw new IllegalStateException("没有找到任何文档，请检查 rag.docs-location 配置：" + props.docsLocation());
        }

        // 1) 分块策略：由 ChunkStrategyRouter 按 rag.chunk-strategy 配置和文档类型选择
        //    （token 固定切片 / heading 按标题 / row 工单行级 / structured 按类型自动选）
        List<Document> chunks = new ArrayList<>();
        int parsedFiles = 0;
        int rawDocCount = 0;
        int skippedUnsupported = 0;
        int skippedEmpty = 0;
        int failedFiles = 0;

        for (Resource resource : resources) {
            String source = sourceOf(resource);
            String extension = extensionOf(source);
            DocumentParser parser = parserFor(extension);
            if (parser == null) {
                // .gz（关闭 md 源文件的 gz 备份）、图片等一律跳过
                skippedUnsupported++;
                log.debug("跳过不支持的语料：{}", source);
                continue;
            }

            try {
                // 2) 解析：由具体解析器把文件转成统一的 Document（text + metadata）
                List<Document> raw = parser.parse(resource, source);
                if (raw.isEmpty()) {
                    skippedEmpty++;
                    log.warn("解析结果为空，已跳过：{}", source);
                    continue;
                }

                int before = chunks.size();
                String strategyName = "";
                for (Document rawDoc : raw) {
                    // 3) 切片：逐个原始 Document 单独切，避免不同工单混到一个切片里
                    //    具体怎么切由策略决定（token / 按标题 / 行级）
                    strategyName = chunker.strategyNameFor(rawDoc);
                    List<Document> split = chunker.chunk(rawDoc);
                    for (Document d : split) {
                        // 4) 打上来源元数据：source + chunk_index，后面回答时才能引用出处；
                        //    parser 写入的 type / sheet / row 等元数据保留下来
                        Map<String, Object> meta = new LinkedHashMap<>(d.getMetadata());
                        meta.put("source", source);
                        meta.put("chunk_index", chunks.size() - before);
                        chunks.add(Document.builder()
                                .id(d.getId())
                                .text(d.getText())
                                .metadata(meta)
                                .build());
                    }
                }
                parsedFiles++;
                rawDocCount += raw.size();
                log.info("已解析 {} -> {} 篇原始文档 -> {} 个切片（类型：{}，策略：{}）",
                        source, raw.size(), chunks.size() - before, extension, strategyName);
            } catch (Exception ex) {
                // 单个文件解析失败不阻断整次建库，记录错误后继续处理其他语料
                failedFiles++;
                log.error("解析失败，已跳过：{}，原因：{}", source, ex.getMessage(), ex);
            }
        }

        if (chunks.isEmpty()) {
            throw new IllegalStateException("没有解析出任何可用切片，请检查 docs 目录与解析日志");
        }

        // 5) 重建索引前先清空旧向量：SimpleVectorStore.add 是追加而不是覆盖，
        //    不清空会导致重复切片；更换 embedding 模型后旧向量还会与新向量混在一起。
        //    SimpleVectorStore 没有 clear()，用 NIN 空列表构造全匹配条件删除全部文档。
        vectorStore.delete(new FilterExpressionBuilder().nin("source", List.<Object>of()).build());

        // 6) 写入向量库（内部会调用 Embedding 模型），分批避免超出接口限制。
        //    全量语料可能有上万个切片，必须输出批次进度，防止长时间无输出时误判死循环/重复烧钱。
        int totalChunks = chunks.size();
        int batchCount = (totalChunks + EMBED_BATCH_SIZE - 1) / EMBED_BATCH_SIZE;
        log.info("开始向量化：{} 个切片，每批 {} 条，共 {} 批", totalChunks, EMBED_BATCH_SIZE, batchCount);
        long embedStart = System.currentTimeMillis();
        int batchNo = 0;
        for (int i = 0; i < totalChunks; i += EMBED_BATCH_SIZE) {
            int end = Math.min(i + EMBED_BATCH_SIZE, totalChunks);
            batchNo++;
            try {
                vectorStore.add(chunks.subList(i, end));
            } catch (RuntimeException ex) {
                log.error("向量化失败：批次 {}/{}（切片 {}~{}），已处理 {}/{}，原因：{}",
                        batchNo, batchCount, i + 1, end, i, totalChunks, ex.getMessage());
                throw ex;
            }
            int processed = end;
            // 第 1 批、每 10 批、以及最后一批输出进度（含百分比、用时、预计剩余时间）
            if (batchNo == 1 || batchNo % 10 == 0 || processed == totalChunks) {
                long elapsedMs = System.currentTimeMillis() - embedStart;
                long elapsedSec = elapsedMs / 1000;
                long etaSec = processed > 0 ? elapsedMs * (totalChunks - processed) / processed / 1000 : 0;
                log.info("向量化进度：{}/{}（{}%），批次 {}/{}，已用 {}s，预计剩余 {}s",
                        processed, totalChunks, String.format(Locale.ROOT, "%.1f", processed * 100.0 / totalChunks),
                        batchNo, batchCount, elapsedSec, etaSec);
            }
        }

        // 7) 落盘，下次启动直接复用
        File file = new File(props.storePath());
        File parent = file.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs()) {
            throw new IOException("无法创建向量库目录：" + parent.getAbsolutePath());
        }
        vectorStore.save(file);

        log.info("建库完成（分块策略：{}）：解析文件 {} 个（原始文档 {} 篇），切片 {} 个，跳过不支持 {} 个 / 空内容 {} 个 / 解析失败 {} 个，已保存到 {}",
                chunker.mode(), parsedFiles, rawDocCount, chunks.size(), skippedUnsupported, skippedEmpty, failedFiles,
                file.getAbsolutePath());
        return chunks.size();
    }

    private List<Resource> resolveDocs() throws IOException {
        PathMatchingResourcePatternResolver resolver = new PathMatchingResourcePatternResolver();
        Resource[] found = resolver.getResources(props.docsLocation());
        List<Resource> list = new ArrayList<>();
        for (Resource r : found) {
            String filename = r.getFilename();
            // 过滤目录（如 file:./docs/** 会匹配到子目录，目录名没有扩展名）与不可读资源
            if (r.exists() && r.isReadable() && filename != null && !extensionOf(filename).isEmpty()) {
                list.add(r);
            }
        }
        // 按路径排序，保证每次建库日志与切片顺序稳定、可复现
        list.sort(Comparator.comparing(Resource::getDescription));
        return list;
    }

    private DocumentParser parserFor(String extension) {
        for (DocumentParser parser : parsers) {
            if (parser.extensions().contains(extension)) {
                return parser;
            }
        }
        return null;
    }

    private static String extensionOf(String source) {
        int dot = source.lastIndexOf('.');
        return dot < 0 ? "" : source.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    /**
     * 取相对 docs 的路径，例如：
     * 外置目录URL是 file:/D:/work/rag-demo/docs/业务文档/erpx.md
     * -> "docs/业务文档/erpx.md"
     * 这样引用里能看到目录与文件名，重名文件也能区分。
     */
    private static String sourceOf(Resource resource) {
        try {
            // URL.getPath() 可能仍是 %E4%B8%AD 这种百分号编码，先 decode 成中文
            String path = UriUtils.decode(resource.getURL().getPath(), StandardCharsets.UTF_8);
            String relative = docsRelativePath(path);
            if (relative != null) {
                return relative;
            }
        } catch (IOException ignored) {
            // URL 取不到时退回 description / 文件名兜底
        }
        String desc = resource.getDescription();
        String relative = docsRelativePath(desc);
        if (relative != null) {
            return relative;
        }
        String filename = resource.getFilename();
        return filename != null ? filename : desc;
    }

    /** 从任意路径/描述里截出 docs/ 开头的相对路径；没有则返回 null */
    private static String docsRelativePath(String raw) {
        if (raw == null) {
            return null;
        }
        String normalized = raw.replace('\\', '/');
        int idx = normalized.indexOf("/docs/");
        if (idx >= 0) {
            return normalized.substring(idx + 1);
        }
        idx = normalized.indexOf("docs/");
        if (idx >= 0) {
            return normalized.substring(idx);
        }
        return null;
    }
}
