package com.example.ragdemo.service;

import com.example.ragdemo.config.RagProperties;
import com.example.ragdemo.service.parser.MarkdownDocumentParser;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.Embedding;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.embedding.EmbeddingRequest;
import org.springframework.ai.embedding.EmbeddingResponse;
import org.springframework.ai.vectorstore.SimpleVectorStore;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 增量索引（M5）的离线单元测试：不启 Spring、不连 PostgreSQL、不调用真实 Embedding 接口。
 *
 * <p>做法：临时 docs 目录 + 真实 SimpleVectorStore（配一个返回伪向量的 EmbeddingModel 桩）+
 * 临时 manifest 文件，直接 new IngestService 调 incrementalIndex()，覆盖：
 * 首次（新增）、再次（未变跳过）、新增重复文件（去重跳过）、修改（删旧建新）、
 * 修改成与其它文件相同（去重并删旧）、删除文件（删对应切片）、manifest 丢失保护、配置变化保护。</p>
 */
class IngestServiceIncrementalTest {

    private static final String MD_A = """
            # 员工手册

            ## 年假

            正式员工年假五天。

            ## 病假

            病假需要提供证明。
            """;
    private static final String MD_A_V2 = """
            # 员工手册

            ## 年假

            年假升级为十天。

            ## 病假

            病假需要提供证明。
            """;
    private static final String MD_B = """
            # 值班手册

            ## 交接

            值班交接需要在群里同步。
            """;

    @TempDir
    Path tempDir;

    private Path docsDir;
    private Path storeFile;
    private Path manifestFile;
    private SimpleVectorStore vectorStore;
    private IndexManifestStore manifestStore;
    private IngestService service;
    private final AtomicInteger embedCalls = new AtomicInteger();

    @BeforeEach
    void setUp() throws IOException {
        docsDir = tempDir.resolve("docs");
        Files.createDirectories(docsDir);
        storeFile = tempDir.resolve("vector-store.json");
        manifestFile = tempDir.resolve("index-manifest.json");

        String docsLocation = "file:" + docsDir.toAbsolutePath().toString().replace('\\', '/') + "/**";
        RagProperties props = new RagProperties(
                "simple", 4, 0.45, 200, 20, "structured",
                docsLocation, storeFile.toString(), manifestFile.toString(),
                "只依据参考资料回答。", Duration.ofSeconds(5), Duration.ZERO, 0, null);

        EmbeddingModel stubModel = new EmbeddingModel() {
            @Override
            public EmbeddingResponse call(EmbeddingRequest request) {
                embedCalls.incrementAndGet();
                List<Embedding> results = new ArrayList<>();
                List<String> texts = request.getInstructions();
                for (int i = 0; i < texts.size(); i++) {
                    results.add(new Embedding(vectorFor(texts.get(i)), i));
                }
                return new EmbeddingResponse(results);
            }

            @Override
            public float[] embed(Document document) {
                embedCalls.incrementAndGet();
                return vectorFor(document.getText());
            }
        };

        vectorStore = SimpleVectorStore.builder(stubModel).build();
        manifestStore = new IndexManifestStore(props);
        // 测试走 SimpleVectorStore 分支，JdbcTemplate / Environment 传 null（Environment 只有在拼配置签名时才用）
        service = new IngestService(vectorStore, null, props, List.of(new MarkdownDocumentParser()), manifestStore, null);
    }

    /** 伪向量：按文本 hash 生成固定的 8 维向量，内容相同向量就相同 */
    private static float[] vectorFor(String text) {
        int h = text == null ? 0 : text.hashCode();
        float[] v = new float[8];
        for (int i = 0; i < v.length; i++) {
            v[i] = ((h >> (i * 3)) & 7) + 1;
        }
        return v;
    }

    private void writeDoc(String name, String text) throws IOException {
        Files.writeString(docsDir.resolve(name), text, StandardCharsets.UTF_8);
    }

    private String savedStoreText() throws IOException {
        return Files.readString(storeFile, StandardCharsets.UTF_8);
    }

    @Test
    void firstRunIndexesAllFilesAsAdded() throws IOException {
        writeDoc("a.md", MD_A);
        writeDoc("b.md", MD_B);

        IndexReport report = service.incrementalIndex();

        assertEquals(2, report.addedFiles());
        assertEquals(0, report.updatedFiles());
        assertEquals(0, report.deletedFiles());
        assertEquals(0, report.unchangedFiles());
        assertEquals(0, report.duplicateFiles());
        assertTrue(report.writtenChunks() > 0);
        assertEquals(report.writtenChunks(), service.currentChunkCount());
        assertEquals(2, manifestStore.load().files.size());
        assertTrue(Files.exists(manifestFile));
        assertTrue(embedCalls.get() > 0);
    }

    @Test
    void secondRunSkipsUnchangedFilesWithoutEmbedding() throws IOException {
        writeDoc("a.md", MD_A);
        writeDoc("b.md", MD_B);
        service.incrementalIndex();
        int chunkCountAfterFirst = service.currentChunkCount();
        int callsAfterFirst = embedCalls.get();

        IndexReport report = service.incrementalIndex();

        assertEquals(0, report.addedFiles());
        assertEquals(0, report.updatedFiles());
        assertEquals(0, report.deletedFiles());
        assertEquals(2, report.unchangedFiles());
        assertEquals(0, report.writtenChunks());
        assertEquals(chunkCountAfterFirst, service.currentChunkCount());
        assertEquals(callsAfterFirst, embedCalls.get(), "未变文件不应再调用 Embedding");
    }

    @Test
    void newDuplicateFileIsSkipped() throws IOException {
        writeDoc("a.md", MD_A);
        writeDoc("b.md", MD_B);
        service.incrementalIndex();
        int chunkCountBefore = service.currentChunkCount();
        int callsBefore = embedCalls.get();

        // 内容与 a.md 完全相同的副本
        writeDoc("a-copy.md", MD_A);
        IndexReport report = service.incrementalIndex();

        assertEquals(0, report.addedFiles());
        assertEquals(1, report.duplicateFiles());
        assertEquals(2, report.unchangedFiles());
        assertEquals(0, report.writtenChunks());
        assertEquals(chunkCountBefore, service.currentChunkCount());
        assertEquals(callsBefore, embedCalls.get(), "重复文件不应调用 Embedding");
        assertFalse(manifestStore.load().files.containsKey("docs/a-copy.md"), "重复文件不应写入 manifest");
    }

    @Test
    void modifiedFileReplacesOldChunks() throws IOException {
        writeDoc("a.md", MD_A);
        writeDoc("b.md", MD_B);
        service.incrementalIndex();
        int chunkCountBefore = service.currentChunkCount();

        writeDoc("a.md", MD_A_V2);
        IndexReport report = service.incrementalIndex();

        assertEquals(1, report.updatedFiles());
        assertEquals(0, report.addedFiles());
        assertEquals(1, report.unchangedFiles());
        assertTrue(report.writtenChunks() > 0);
        assertEquals(report.writtenChunks() + (chunkCountBefore - chunkCountOfA()), service.currentChunkCount());
        String saved = savedStoreText();
        assertTrue(saved.contains("年假升级为十天"), "新内容应在新切片里");
        assertFalse(saved.contains("正式员工年假五天"), "旧切片应已删除");
    }

    @Test
    void modifiedFileMatchingAnotherFileBecomesDuplicate() throws IOException {
        writeDoc("a.md", MD_A);
        writeDoc("b.md", MD_B);
        service.incrementalIndex();
        int chunkCountBefore = service.currentChunkCount();

        // 把 a.md 改成和 b.md 完全相同：旧切片删掉，作为重复文件跳过
        writeDoc("a.md", MD_B);
        IndexReport report = service.incrementalIndex();

        assertEquals(1, report.duplicateFiles());
        assertEquals(0, report.updatedFiles());
        assertEquals(1, report.unchangedFiles());
        assertEquals(0, report.writtenChunks());
        assertEquals(chunkCountBefore - chunkCountOfA(), service.currentChunkCount());
        assertFalse(manifestStore.load().files.containsKey("docs/a.md"));
        assertFalse(savedStoreText().contains("正式员工年假五天"));
    }

    @Test
    void deletedFileRemovesItsChunks() throws IOException {
        writeDoc("a.md", MD_A);
        writeDoc("b.md", MD_B);
        service.incrementalIndex();
        int chunkCountBefore = service.currentChunkCount();

        Files.delete(docsDir.resolve("b.md"));
        IndexReport report = service.incrementalIndex();

        assertEquals(1, report.deletedFiles());
        assertEquals(1, report.unchangedFiles());
        assertEquals(0, report.writtenChunks());
        assertTrue(service.currentChunkCount() < chunkCountBefore);
        assertFalse(savedStoreText().contains("docs/b.md"), "被删文件的切片不应再残留");
        assertFalse(manifestStore.load().files.containsKey("docs/b.md"));
    }

    @Test
    void missingManifestWithNonEmptyStoreFailsFast() throws IOException {
        writeDoc("a.md", MD_A);
        service.incrementalIndex();
        Files.delete(manifestFile);

        assertThrows(IllegalStateException.class, () -> service.incrementalIndex());
    }

    @Test
    void changedConfigSignatureRequiresFullRebuild() throws IOException {
        writeDoc("a.md", MD_A);
        service.incrementalIndex();

        // 模拟配置变化：把 manifest 里的配置签名改掉
        IndexManifestStore.Manifest loaded = manifestStore.load();
        loaded.configSignature = "token|400|50|simple|?|?";
        manifestStore.save(loaded);

        assertThrows(IllegalStateException.class, () -> service.incrementalIndex());
    }

    /** a.md 用 heading 策略切成两个小节（年假、病假）→ 2 个切片；若分块策略变化这里会暴露 */
    private int chunkCountOfA() {
        return 2;
    }
}
