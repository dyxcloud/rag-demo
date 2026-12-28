package com.example.ragdemo.service;

import com.example.ragdemo.config.RagProperties;
import com.example.ragdemo.service.IndexManifestStore.FileRecord;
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
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.util.UriUtils;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 建库（离线阶段）：读取多语料文档 → 按扩展名分发解析器 → 切片 → 向量化 → 存入向量库。
 *
 * <p>这是 RAG 的 Indexing 阶段，只在文档变化时执行，不参与每次问答。</p>
 *
 * <p>M3-A：解析逻辑拆到 {@link DocumentParser} 实现里（md / Excel / Tika 通用），
 * 本类只负责编排：选解析器、汇总 Document、切片、向量化、落盘。</p>
 *
 * <p>M5 增量：{@link #reindex()} 全量重建；{@link #incrementalIndex()} 按
 * {@link IndexManifestStore}（source → SHA-256）只处理新增 / 修改 / 删除的文件，
 * 未变文件直接跳过，不调用 Embedding；内容与其它已入库文件完全相同的文件视为重复，跳过入库。</p>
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
    /** 增量索引 manifest：记录每个 source 上次成功入库的 SHA-256 和切片数 */
    private final IndexManifestStore manifestStore;
    /** 读取 spring.ai.dashscope.embedding.* 拼配置签名（单测环境为 null，签名里用 "?" 占位） */
    private final Environment environment;
    /** 分块策略路由（M3-B）：按 rag.chunk-strategy 与文档类型选 token / heading / row */
    private final ChunkStrategyRouter chunker;
    /** 当前是否正在建库：供 /api/status 展示、前端禁用按钮，避免重复触发 */
    private final AtomicBoolean indexing = new AtomicBoolean(false);

    public IngestService(VectorStore vectorStore,
                         JdbcTemplate jdbcTemplate,
                         RagProperties props,
                         List<DocumentParser> parsers,
                         IndexManifestStore manifestStore,
                         Environment environment) {
        this.vectorStore = vectorStore;
        this.jdbcTemplate = jdbcTemplate;
        this.props = props;
        this.parsers = parsers;
        this.manifestStore = manifestStore;
        this.environment = environment;
        this.chunker = ChunkStrategyRouter.from(props);
    }

    // =====================================================================================
    // 对外入口
    // =====================================================================================

    /**
     * 全量重建索引：清空向量库后把 docs 下所有支持的语料重新解析、切片、向量化，并重写 manifest。
     * 内容重复的文件只入库第一份（按路径顺序）。
     *
     * @return 本次写入的切片数量
     */
    public synchronized int reindex() throws IOException {
        indexing.set(true);
        try {
            return doFullRebuild();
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

    /**
     * 增量索引：对比 docs 当前文件与 manifest（source → SHA-256）：
     * <ul>
     *   <li>未变（hash 相同）→ 跳过，不解析、不调用 Embedding；</li>
     *   <li>新增（manifest 没有）→ 解析 → 切片 → embedding → 入库；</li>
     *   <li>修改（hash 变了）→ 按 source 删旧切片 → 重新解析 → 切片 → embedding；</li>
     *   <li>删除（manifest 有、docs 没有）→ 按 source 删除全部切片；</li>
     *   <li>内容与其它已入库文件相同的 hash → 视为重复，跳过不重复向量化（若是从修改而来，会先删旧切片）。</li>
     * </ul>
     *
     * <p>要求 manifest 与向量库状态一致：manifest 为空但向量库非空、或 manifest 非空但向量库为空时直接报错，
     * 提示先全量重建，避免"全当新增"造成重复切片或"全当未变"造成索引实际为空。</p>
     */
    public synchronized IndexReport incrementalIndex() throws IOException {
        indexing.set(true);
        try {
            return doIncremental();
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

    // =====================================================================================
    // 全量重建
    // =====================================================================================

    private int doFullRebuild() throws IOException {
        List<SourceFile> files = resolveSourceFiles();
        if (files.isEmpty()) {
            throw new IllegalStateException("没有找到任何文档，请检查 rag.docs-location 配置：" + props.docsLocation());
        }

        clearVectorStore();

        IndexManifestStore.Manifest manifest = new IndexManifestStore.Manifest();
        manifest.configSignature = configSignature();
        Map<String, FileRecord> indexedFiles = manifest.files;
        Set<String> seenHashes = new HashSet<>();
        int parsedFiles = 0;
        int rawDocCount = 0;
        int skippedUnsupported = 0;
        int skippedEmpty = 0;
        int failedFiles = 0;
        int duplicateFiles = 0;
        int writtenChunks = 0;

        for (SourceFile sf : files) {
            DocumentParser parser = parserFor(sf.extension());
            if (parser == null) {
                // .gz（关闭 md 源文件的 gz 备份）、图片等一律跳过
                skippedUnsupported++;
                log.debug("跳过不支持的语料：{}", sf.source());
                continue;
            }

            String hash;
            try {
                hash = sha256(sf.resource());
            } catch (IOException ex) {
                failedFiles++;
                log.error("读取失败，已跳过：{}，原因：{}", sf.source(), ex.getMessage(), ex);
                continue;
            }
            if (!seenHashes.add(hash)) {
                duplicateFiles++;
                log.info("内容重复跳过：{}（与本批已有文件 SHA-256 相同）", sf.source());
                continue;
            }

            ChunkResult parsed;
            try {
                parsed = parseAndChunk(sf, parser);
            } catch (Exception ex) {
                // 单个文件解析失败不阻断整次建库，记录错误后继续处理其他语料
                failedFiles++;
                seenHashes.remove(hash);
                log.error("解析失败，已跳过：{}，原因：{}", sf.source(), ex.getMessage(), ex);
                continue;
            }
            if (parsed.chunks().isEmpty()) {
                skippedEmpty++;
                seenHashes.remove(hash);
                log.warn("解析结果为空，已跳过：{}", sf.source());
                continue;
            }

            // embedding 失败会抛到 reindex() 的 catch，清空整个库（全量重建按“要么完整要么没有”处理）
            embedChunks(sf.source(), parsed.chunks());

            indexedFiles.put(sf.source(), new FileRecord(hash, parsed.chunks().size()));
            parsedFiles++;
            rawDocCount += parsed.rawDocCount();
            writtenChunks += parsed.chunks().size();
        }

        flushSimpleStore();
        manifestStore.save(manifest);

        log.info("全量重建完成（分块策略：{}，向量库：{}）：解析文件 {} 个（原始文档 {} 篇），写入切片 {} 个，"
                        + "跳过不支持 {} / 空内容 {} / 解析失败 {} / 内容重复 {}，manifest 记录 {} 个文件",
                chunker.mode(), backendName(), parsedFiles, rawDocCount, writtenChunks,
                skippedUnsupported, skippedEmpty, failedFiles, duplicateFiles, manifest.files.size());
        return writtenChunks;
    }

    // =====================================================================================
    // 增量索引
    // =====================================================================================

    private IndexReport doIncremental() throws IOException {
        List<SourceFile> files = resolveSourceFiles();
        if (files.isEmpty()) {
            throw new IllegalStateException("没有找到任何文档，请检查 rag.docs-location 配置：" + props.docsLocation());
        }

        IndexManifestStore.Manifest manifest = manifestStore.load();
        Map<String, FileRecord> indexedFiles = manifest.files;
        int chunkTotal = currentChunkCount();
        if (indexedFiles.isEmpty() && chunkTotal > 0) {
            throw new IllegalStateException("向量库里有 " + chunkTotal + " 个切片但没有 manifest，无法判断哪些文件已入库；"
                    + "请先执行一次全量重建 POST /api/index 生成 manifest");
        }
        if (!indexedFiles.isEmpty() && chunkTotal == 0) {
            throw new IllegalStateException("manifest 有 " + indexedFiles.size() + " 个文件记录但向量库为空（换过后端或被清空）；"
                    + "请先执行一次全量重建 POST /api/index");
        }
        if (!indexedFiles.isEmpty() && !configSignature().equals(manifest.configSignature)) {
            // 文件内容没变，但分块策略/参数、向量库或 embedding 模型变了：旧切片不能复用，必须全量重建
            throw new IllegalStateException("索引配置已变化（manifest: " + manifest.configSignature
                    + "，当前: " + configSignature() + "），增量无法判断旧切片是否有效；请先执行一次全量重建 POST /api/index");
        }
        // 首次（空库 + 空 manifest）走增量时，把当前配置签名写进 manifest（之后与全量重建生成的 manifest 行为一致）
        manifest.configSignature = configSignature();

        Map<String, SourceFile> current = new LinkedHashMap<>();
        for (SourceFile sf : files) {
            current.put(sf.source(), sf);
        }

        int deletedFiles = 0;
        int addedFiles = 0;
        int updatedFiles = 0;
        int unchangedFiles = 0;
        int duplicateFiles = 0;
        int failedFiles = 0;
        int writtenChunks = 0;
        boolean changed = false;

        // 1) 删除：manifest 里有、docs 里已经没有的 source → 删掉它的全部切片
        List<String> removedSources = new ArrayList<>();
        for (String source : new ArrayList<>(indexedFiles.keySet())) {
            if (!current.containsKey(source)) {
                removedSources.add(source);
            }
        }
        for (String source : removedSources) {
            deleteBySource(source);
            indexedFiles.remove(source);
            deletedFiles++;
            changed = true;
            log.info("增量：删除来源 {}（docs 中已不存在，已删除其全部切片）", source);
        }

        // 2) 逐个当前文件判断：未变 / 重复 / 新增 / 修改
        for (SourceFile sf : files) {
            DocumentParser parser = parserFor(sf.extension());
            if (parser == null) {
                log.debug("跳过不支持的语料：{}", sf.source());
                continue;
            }

            FileRecord old = indexedFiles.get(sf.source());

            String hash;
            try {
                hash = sha256(sf.resource());
            } catch (IOException ex) {
                failedFiles++;
                log.error("增量：读取失败，已跳过：{}，原因：{}", sf.source(), ex.getMessage(), ex);
                continue;
            }

            // 2.1 未变化：hash 与上次入库一致 → 跳过（不解析、不 embedding，这是增量省钱的来源）
            if (old != null && old.sha256 != null && old.sha256.equals(hash)) {
                unchangedFiles++;
                continue;
            }

            // 2.2 内容去重：hash 与其它已入库文件相同 → 重复，不重复向量化
            String duplicateOf = findSameHashSource(indexedFiles, sf.source(), hash);
            if (duplicateOf != null) {
                if (old != null) {
                    // 原来入库过，但内容改成了与另一文件相同：把旧切片删掉，之后统一引用保留的那一份
                    deleteBySource(sf.source());
                    indexedFiles.remove(sf.source());
                    changed = true;
                }
                duplicateFiles++;
                log.info("增量：{} 内容与 {} 完全相同，作为重复文件跳过（不重复向量化）", sf.source(), duplicateOf);
                continue;
            }

            // 2.3 解析（先解析后删旧：解析失败时旧向量和旧 manifest 记录都保留，下次还会重试）
            ChunkResult parsed;
            try {
                parsed = parseAndChunk(sf, parser);
            } catch (Exception ex) {
                failedFiles++;
                log.error("增量：解析失败，保留旧索引并跳过：{}，原因：{}", sf.source(), ex.getMessage(), ex);
                continue;
            }
            if (parsed.chunks().isEmpty()) {
                log.warn("增量：解析结果为空，已跳过：{}", sf.source());
                continue;
            }

            // 2.4 修改或新增：修改时先按 source 删除旧切片，再写入新切片
            if (old != null) {
                deleteBySource(sf.source());
            }
            try {
                embedChunks(sf.source(), parsed.chunks());
            } catch (RuntimeException ex) {
                // 该文件 embedding 失败（429 重试耗尽或网络异常）：清掉可能写了一半的新切片，删掉 manifest 记录，
                // 不影响本次其它文件；下次增量时该 source 没有记录，会按新增重新尝试。
                log.error("增量：向量化失败，清理该文件已写入的切片并跳过：{}，原因：{}", sf.source(), ex.getMessage());
                safeDeleteBySource(sf.source());
                indexedFiles.remove(sf.source());
                failedFiles++;
                changed = true;
                continue;
            }

            indexedFiles.put(sf.source(), new FileRecord(hash, parsed.chunks().size()));
            writtenChunks += parsed.chunks().size();
            changed = true;
            if (old != null) {
                updatedFiles++;
                log.info("增量：更新 {}（{} 个切片）", sf.source(), parsed.chunks().size());
            } else {
                addedFiles++;
                log.info("增量：新增 {}（{} 个切片）", sf.source(), parsed.chunks().size());
            }
        }

        if (changed) {
            flushSimpleStore();
        }
        manifestStore.save(manifest);

        IndexReport report = new IndexReport(addedFiles, updatedFiles, deletedFiles, unchangedFiles,
                duplicateFiles, failedFiles, writtenChunks);
        log.info("增量完成（分块策略：{}，向量库：{}）：{}", chunker.mode(), backendName(), report);
        return report;
    }

    /** 在 manifest 里找 source 之外、SHA-256 相同的来源；没有返回 null */
    private static String findSameHashSource(Map<String, FileRecord> manifest, String selfSource, String hash) {
        for (Map.Entry<String, FileRecord> e : manifest.entrySet()) {
            if (!e.getKey().equals(selfSource) && e.getValue().sha256 != null && e.getValue().sha256.equals(hash)) {
                return e.getKey();
            }
        }
        return null;
    }

    // =====================================================================================
    // 公共工具
    // =====================================================================================

    /** 文件内容 SHA-256（十六进制字符串），作为增量与去重判断依据 */
    private static String sha256(Resource resource) throws IOException {
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("JDK 不支持 SHA-256", ex);
        }
        try (InputStream in = resource.getInputStream()) {
            byte[] buffer = new byte[8192];
            int read;
            while ((read = in.read(buffer)) != -1) {
                digest.update(buffer, 0, read);
            }
        }
        // 语法说明：HexFormat 是 JDK 17 引入的工具类，of().formatHex(byte[]) 把字节数组转成小写十六进制字符串
        return HexFormat.of().formatHex(digest.digest());
    }

    /** 解析单个文件并切片：返回切片（已带 source + chunk_index 元数据）与原始文档篇数 */
    private ChunkResult parseAndChunk(SourceFile sf, DocumentParser parser) throws IOException {
        List<Document> raw = parser.parse(sf.resource(), sf.source());
        if (raw.isEmpty()) {
            return new ChunkResult(List.of(), 0);
        }
        List<Document> chunks = new ArrayList<>();
        String strategyName = "";
        for (Document rawDoc : raw) {
            // 逐个原始 Document 单独切，避免不同工单混到一个切片里；具体怎么切由策略决定
            strategyName = chunker.strategyNameFor(rawDoc);
            List<Document> split = chunker.chunk(rawDoc);
            for (Document d : split) {
                // 打上来源元数据：source + chunk_index，后面回答时才能引用出处；parser 写入的 type / sheet / row 等元数据保留
                Map<String, Object> meta = new LinkedHashMap<>(d.getMetadata());
                meta.put("source", sf.source());
                meta.put("chunk_index", chunks.size());
                chunks.add(Document.builder()
                        .id(d.getId())
                        .text(d.getText())
                        .metadata(meta)
                        .build());
            }
        }
        log.info("已解析 {} -> {} 篇原始文档 -> {} 个切片（类型：{}，策略：{}）",
                sf.source(), raw.size(), chunks.size(), sf.extension(), strategyName);
        return new ChunkResult(chunks, raw.size());
    }

    /**
     * 把一组切片分批写入向量库（内部会调用 Embedding 模型）：
     * 每批 10 条、批间按 rag.embed-batch-interval 节流、遇到 429 按 rag.embed-max-retries 指数退避重试，
     * 并输出批次进度（防止长时间无输出时误判死循环 / 重复烧钱）。
     */
    private void embedChunks(String label, List<Document> chunks) {
        int total = chunks.size();
        if (total == 0) {
            return;
        }
        int batchCount = (total + EMBED_BATCH_SIZE - 1) / EMBED_BATCH_SIZE;
        log.info("开始向量化 [{}]：{} 个切片，每批 {} 条，共 {} 批", label, total, EMBED_BATCH_SIZE, batchCount);
        long embedStart = System.currentTimeMillis();
        int batchNo = 0;
        for (int i = 0; i < total; i += EMBED_BATCH_SIZE) {
            int end = Math.min(i + EMBED_BATCH_SIZE, total);
            batchNo++;
            addBatchWithRetry(chunks.subList(i, end), batchNo, batchCount, i, end, total);
            int processed = end;
            // 第 1 批、每 10 批、以及最后一批输出进度（含百分比、用时、预计剩余时间）
            if (batchNo == 1 || batchNo % 10 == 0 || processed == total) {
                long elapsedMs = System.currentTimeMillis() - embedStart;
                long elapsedSec = elapsedMs / 1000;
                long etaSec = processed > 0 ? elapsedMs * (total - processed) / processed / 1000 : 0;
                log.info("向量化进度 [{}]：{}/{}（{}%），批次 {}/{}，已用 {}s，预计剩余 {}s",
                        label, processed, total, String.format(Locale.ROOT, "%.1f", processed * 100.0 / total),
                        batchNo, batchCount, elapsedSec, etaSec);
            }
            // 批间节流：连续无间隔请求容易撞百炼 TPM 限流（429 Throttling.AllocationQuota），
            // 间隔由 rag.embed-batch-interval 控制，最后一批后面不用等
            if (processed < total) {
                sleepMs(props.embedBatchInterval().toMillis());
            }
        }
    }

    /** 按 source 删除该来源的全部切片（pgvector 和 SimpleVectorStore 都支持过滤删除） */
    private void deleteBySource(String source) {
        vectorStore.delete(new FilterExpressionBuilder().eq("source", source).build());
    }

    private void safeDeleteBySource(String source) {
        try {
            deleteBySource(source);
        } catch (Exception ex) {
            log.error("清理 source 切片失败：{}，原因：{}", source, ex.getMessage());
        }
    }

    /**
     * 清空向量库：pgvector 直接 TRUNCATE，SimpleVectorStore 用 NIN 空列表全量删除。
     * 两条路径都用于「全量重建前清空」和「重建中途失败时清理半截数据」。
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

    /** SimpleVectorStore 需要手动落盘（JSON 文件）；pgvector 写入即持久化，不用处理 */
    private void flushSimpleStore() throws IOException {
        if (vectorStore instanceof SimpleVectorStore simple) {
            // 语法说明：`instanceof SimpleVectorStore simple` 是 JDK 16 模式匹配，
            // 判断为真时直接把对象绑定成变量 simple，省去再写一次 (SimpleVectorStore) 强转
            File file = new File(props.storePath());
            File parent = file.getParentFile();
            if (parent != null && !parent.exists() && !parent.mkdirs()) {
                throw new IOException("无法创建向量库目录：" + parent.getAbsolutePath());
            }
            simple.save(file);
            log.info("SimpleVectorStore 已保存到 {}", file.getAbsolutePath());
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

    /**
     * 当前索引配置签名：分块策略/大小/重叠 + 向量库后端 + embedding 模型/维度。
     * 写进 manifest；下次增量时如果对不上，说明切片方式或向量空间变了，必须全量重建（单看文件 SHA-256 判断不出来）。
     */
    private String configSignature() {
        String embeddingModel = "?";
        String embeddingDimensions = "?";
        if (environment != null) {
            embeddingModel = environment.getProperty("spring.ai.dashscope.embedding.model", "?");
            embeddingDimensions = environment.getProperty("spring.ai.dashscope.embedding.dimensions", "?");
        }
        return String.join("|",
                String.valueOf(props.chunkStrategy()),
                String.valueOf(props.chunkSize()),
                String.valueOf(props.chunkOverlap()),
                String.valueOf(props.vectorStore()),
                embeddingModel,
                embeddingDimensions);
    }

    private String backendName() {
        return vectorStore instanceof PgVectorStore ? "pgvector" : "simple";
    }

    private List<SourceFile> resolveSourceFiles() throws IOException {
        List<SourceFile> result = new ArrayList<>();
        for (Resource resource : resolveDocs()) {
            String source = sourceOf(resource);
            result.add(new SourceFile(source, extensionOf(source), resource));
        }
        return result;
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

    /** 一个待处理的语料文件：相对路径（source）、扩展名、资源对象 */
    private record SourceFile(String source, String extension, Resource resource) {
    }

    /** 单个文件解析 + 切片的结果：切片列表 + 原始文档篇数（用于日志统计） */
    private record ChunkResult(List<Document> chunks, int rawDocCount) {
    }
}
