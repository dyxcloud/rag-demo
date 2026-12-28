package com.example.ragdemo.service;

import com.example.ragdemo.config.RagProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.File;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 增量索引的 manifest 读写：记录索引配置签名，以及每个语料文件（source）上次成功入库时的 SHA-256 与切片数。
 *
 * <p>文件位置由 rag.manifest-path 决定（默认 ./data/index-manifest.json），JSON 结构：</p>
 * <pre>
 * {
 *   "configSignature": "structured|400|50|pgvector|qwen3.7-text-embedding-flash|1024",
 *   "files": {
 *     "docs/employee-handbook.md": {"sha256": "....", "chunkCount": 3},
 *     "docs/工单资料/研发工单.xlsx": {"sha256": "....", "chunkCount": 492}
 *   }
 * }
 * </pre>
 *
 * <p>增量判断逻辑（在 IngestService 里）：source 不在 manifest → 新增；在 manifest 但 SHA-256 变了 → 修改（删旧切片重建）；
 * SHA-256 相同 → 未变（跳过，不调用 Embedding）；manifest 有但 docs 里没有 → 删除。
 * 配置签名（分块策略/大小/重叠、向量库、embedding 模型/维度）变化时增量会拒绝执行，要求全量重建——
 * 文件内容没变但切片方式或向量空间已经变了，单靠 SHA-256 无法判断。</p>
 */
@Component
public class IndexManifestStore {

    private static final Logger log = LoggerFactory.getLogger(IndexManifestStore.class);

    private final RagProperties props;
    private final ObjectMapper mapper = new ObjectMapper();

    public IndexManifestStore(RagProperties props) {
        this.props = props;
    }

    /** 读取 manifest；文件不存在或损坏时返回空 manifest（调用方会按“未建库”处理并触发校验/全量重建） */
    public Manifest load() {
        File file = new File(props.manifestPath());
        if (!file.exists() || file.length() == 0) {
            return new Manifest();
        }
        try {
            Manifest data = mapper.readValue(file, Manifest.class);
            if (data == null) {
                return new Manifest();
            }
            if (data.files == null) {
                data.files = new LinkedHashMap<>();
            }
            return data;
        } catch (IOException ex) {
            log.warn("读取 manifest 失败，按空处理：{}，原因：{}", file.getAbsolutePath(), ex.getMessage());
            return new Manifest();
        }
    }

    public void save(Manifest manifest) throws IOException {
        File file = new File(props.manifestPath());
        File parent = file.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs()) {
            throw new IOException("无法创建 manifest 目录：" + parent.getAbsolutePath());
        }
        mapper.writerWithDefaultPrettyPrinter().writeValue(file, manifest);
    }

    /**
     * manifest 顶层结构。
     * <p>用普通静态类 + public 字段（不用 record）是为了让 Jackson 的读写最稳妥，不依赖 record 反序列化的细节。</p>
     */
    public static class Manifest {
        /** 生成这份 manifest 时的索引配置签名；与当前配置不一致时增量会要求全量重建 */
        public String configSignature;
        /** source -> 文件索引记录 */
        public Map<String, FileRecord> files = new LinkedHashMap<>();
    }

    /** 单个文件的索引记录 */
    public static class FileRecord {
        public String sha256;
        public int chunkCount;

        /** Jackson 反序列化需要无参构造器 */
        public FileRecord() {
        }

        public FileRecord(String sha256, int chunkCount) {
            this.sha256 = sha256;
            this.chunkCount = chunkCount;
        }
    }
}
