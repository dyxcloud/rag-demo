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
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.ai.vectorstore.filter.FilterExpressionBuilder;
import org.springframework.ai.vectorstore.pgvector.PgVectorStore;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.jdbc.core.JdbcTemplate;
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

    /** 每批遇到限流后的首次退避等待 */
    private static final long RETRY_BASE_DELAY_MS = 5_000L;
    /** 退避等待上限 */
    private static final long RETRY_MAX_DELAY_MS = 60_000L;

    /** qwen3.7-text-embedding-flash 单次请求最多 20 条文本；按 10 条分批更稳妥，也方便进度输出 */
    private static final int EMBED_BATCH_SIZE = 10;

    /** 向量库接口：底层是 SimpleVectorStore（JSON 文件）还是 PgVectorStore（PostgreSQL），由配置决定 */
    private final VectorStore vectorStore;
    /** pgvector 模式下清空表 / 统计切片数用；SimpleVectorStore 模式只会注入但不会真正连库 */
    private final JdbcTemplate jdbcTemplate;
    private final RagProperties props;
    private final List<DocumentParser> parsers;
    /** 分块策略路由（M3-B）：按 rag.chunk-strategy 与文档类型选 token / heading / row */
    private final ChunkStrategyRouter chunker;
    /** 当前是否正在重建索引：供 /api/status 展示、前端禁用按钮，避免重复触发 */
    private final AtomicBoolean indexing = new AtomicBoolean(false);

    public IngestService(VectorStore vectorStore,
                         JdbcTemplate jdbcTemplate,
                         RagProperties props,
                         List<DocumentParser> parsers) {
        this.vectorStore = vectorStore;
        this.jdbcTemplate = jdbcTemplate;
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
        } catch (RuntimeException | IOException ex) {
            // 中途失败（限流重试耗尽 / 接口报错）时表里已有半截数据：
            // 留在库里会让 /api/status 显示非 0 的切片数、检索到不完整索引，必须清掉让状态回到「未建库」
            log.error("建库失败，清理已写入的部分切片，请排查原因后重新 POST /api/index：{}", ex.getMessage());
            try {
                clearVectorStore();
            } catch (Exception cleanupEx) {
                log.error("清理不完整的向量库失败：{}", cleanupEx.getMessage());
            }
            throw ex;
        } finally {
            indexing.set(false);
        }
    }

    public boolean isIndexing() {
        return indexing.get();
    }

    /**
     * 当前向量库里的切片条数：
     * pgvector 走 SELECT count(*)；SimpleVectorStore 读 JSON 顶层（id -> 内容 的 map）的键数。
     * 页面调试面板和评测会把这条数量和参数放在一起看，确认索引与配置是否对应。
     */
    public int currentChunkCount() {
        if (vectorStore instanceof PgVectorStore) {
            try {
                Integer count = jdbcTemplate.queryForObject(
                        "SELECT count(*) FROM " + PgVectorStore.DEFAULT_TABLE_NAME, Integer.class);
                return count == null ? 0 : count;
            } catch (Exception ex) {
                log.warn("统计 pgvector 切片数失败：{}", ex.getMessage());
                return 0;
            }
        }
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

        // 5) 重建索引前先清空旧向量：add 是追加/按 id 覆盖，不清空会留下已删除文档的旧切片；
        //    更换 embedding 模型或分块参数后旧向量还会与新向量混在一起。
        clearVectorStore();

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
            addBatchWithRetry(chunks.subList(i, end), batchNo, batchCount, i, end, totalChunks);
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
            // 批间节流：连续无间隔请求容易撞百炼 TPM 限流（429 Throttling.AllocationQuota），
            // 间隔由 rag.embed-batch-interval 控制，最后一批后面不用等
            if (processed < totalChunks) {
                sleepMs(props.embedBatchInterval().toMillis());
            }
        }

        // 7) 收尾：SimpleVectorStore 需要手动落盘（JSON 文件），pgvector 写入即持久化
        if (vectorStore instanceof SimpleVectorStore simple) {
            // 语法说明：`instanceof SimpleVectorStore simple` 是 JDK 16 模式匹配，
            // 判断为真时直接把对象绑定成变量 simple，省去再写一次 (SimpleVectorStore) 强转
            File file = new File(props.storePath());
            File parent = file.getParentFile();
            if (parent != null && !parent.exists() && !parent.mkdirs()) {
                throw new IOException("无法创建向量库目录：" + parent.getAbsolutePath());
            }
            simple.save(file);
            log.info("建库完成（分块策略：{}，向量库：simple）：解析文件 {} 个（原始文档 {} 篇），切片 {} 个，跳过不支持 {} 个 / 空内容 {} 个 / 解析失败 {} 个，已保存到 {}",
                    chunker.mode(), parsedFiles, rawDocCount, chunks.size(), skippedUnsupported, skippedEmpty, failedFiles,
                    file.getAbsolutePath());
        } else {
            log.info("建库完成（分块策略：{}，向量库：pgvector，表 {}）：解析文件 {} 个（原始文档 {} 篇），切片 {} 个，跳过不支持 {} 个 / 空内容 {} 个 / 解析失败 {} 个",
                    chunker.mode(), PgVectorStore.DEFAULT_TABLE_NAME, parsedFiles, rawDocCount, chunks.size(),
                    skippedUnsupported, skippedEmpty, failedFiles);
        }
        return chunks.size();
    }

    /**
     * 清空向量库：pgvector 直接 TRUNCATE，SimpleVectorStore 用 NIN 空列表全量删除。
     * 两条路径都用于「重建前清空」和「重建中途失败时清理半截数据」。
     */
    private void clearVectorStore() {
        if (vectorStore instanceof PgVectorStore) {
            // PgVectorStore 的过滤删除会翻译成 JSONPath，NIN 空列表会生成非法表达式 "!( )"，
            // 全量清空直接用 TRUNCATE（比 DELETE 快，HNSW 索引仍保留）
            jdbcTemplate.execute("TRUNCATE TABLE " + PgVectorStore.DEFAULT_TABLE_NAME);
            log.info("已清空 pgvector 表 {}", PgVectorStore.DEFAULT_TABLE_NAME);
        } else {
            // SimpleVectorStore 没有 clear()，用 NIN 空列表构造全匹配条件删除全部文档。
            vectorStore.delete(new FilterExpressionBuilder().nin("source", List.<Object>of()).build());
        }
    }

    /**
     * 写入一批切片：遇到百炼限流（HTTP 429 / Throttling.*）时按指数退避重试，
     * 其它异常或重试次数耗尽时记录批次与切片范围后抛出。
     */
    private void addBatchWithRetry(List<Document> batch, int batchNo, int batchCount,
                                   int from, int to, int totalChunks) {
        int maxRetries = Math.max(0, props.embedMaxRetries());
        long delayMs = RETRY_BASE_DELAY_MS;
        for (int attempt = 1; ; attempt++) {
            try {
                vectorStore.add(batch);
                return;
            } catch (RuntimeException ex) {
                if (!isRateLimitError(ex) || attempt > maxRetries) {
                    log.error("向量化失败：批次 {}/{}（切片 {}~{}），已处理 {}/{}，尝试 {} 次，原因：{}",
                            batchNo, batchCount, from + 1, to, from, totalChunks, attempt, ex.getMessage());
                    throw ex;
                }
                log.warn("向量化触发限流：批次 {}/{}（切片 {}~{}），第 {}/{} 次重试，{} ms 后重试，原因：{}",
                        batchNo, batchCount, from + 1, to, attempt, maxRetries, delayMs, ex.getMessage());
                sleepMs(delayMs);
                delayMs = Math.min(delayMs * 2, RETRY_MAX_DELAY_MS);
            }
        }
    }

    /** 沿异常 cause 链判断是否百炼限流：429 / Throttling.* / Allocated quota / rate limit */
    private static boolean isRateLimitError(Throwable error) {
        int depth = 0;
        for (Throwable cur = error; cur != null && depth < 10; cur = cur.getCause(), depth++) {
            String message = cur.getMessage();
            if (message == null) {
                continue;
            }
            String lower = message.toLowerCase(Locale.ROOT);
            if (message.contains("429") || lower.contains("throttling")
                    || lower.contains("allocated quota") || lower.contains("rate limit")
                    || lower.contains("too many requests")) {
                return true;
            }
        }
        return false;
    }

    private static void sleepMs(long millis) {
        if (millis <= 0) {
            return;
        }
        try {
            Thread.sleep(millis);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("建库被中断", ex);
        }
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
