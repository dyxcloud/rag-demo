package com.example.ragdemo.service.chunk;

import com.example.ragdemo.config.RagProperties;
import org.springframework.ai.document.Document;

import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 分块策略路由：按 rag.chunk-strategy 配置和原始文档的 type 元数据选择切分策略（M3-B）。
 *
 * <p>四种取值：</p>
 * <ul>
 *   <li>{@code token}：全部走固定 token 切分（旧基线，用来做对比）；</li>
 *   <li>{@code heading}：Markdown 按标题切，其余走 token；</li>
 *   <li>{@code row}：Excel 一行一片，其余走 token；</li>
 *   <li>{@code structured}（默认）：按语料类型自动选——Markdown → 标题切，Excel → 行级，其余 → token。</li>
 * </ul>
 *
 * <p>为什么默认是 structured：本项目的语料一半是带标题层级的知识文档，一半是工单表格，
 * 两者都需要结构对齐；token 基线只保留作对比实验用。</p>
 */
public class ChunkStrategyRouter {

    public static final String TOKEN = "token";
    public static final String HEADING = "heading";
    public static final String ROW = "row";
    public static final String STRUCTURED = "structured";

    /** 语法说明：Set.of(...) 是 JDK 9 的不可变集合工厂，这里用来做合法取值白名单校验 */
    private static final Set<String> MODES = Set.of(TOKEN, HEADING, ROW, STRUCTURED);

    private final String mode;
    private final TokenChunkStrategy tokenStrategy;
    private final HeadingChunkStrategy headingStrategy;
    private final RowChunkStrategy rowStrategy;

    public ChunkStrategyRouter(String mode, int chunkSize, int chunkOverlap) {
        String normalized = mode == null ? "" : mode.trim().toLowerCase(Locale.ROOT);
        if (!MODES.contains(normalized)) {
            throw new IllegalArgumentException("rag.chunk-strategy 只支持 " + MODES + "，当前值：" + mode);
        }
        this.mode = normalized;
        this.tokenStrategy = new TokenChunkStrategy(chunkSize, chunkOverlap);
        this.headingStrategy = new HeadingChunkStrategy(chunkSize, chunkOverlap);
        this.rowStrategy = new RowChunkStrategy(chunkSize, chunkOverlap);
    }

    public static ChunkStrategyRouter from(RagProperties props) {
        return new ChunkStrategyRouter(props.chunkStrategy(), props.chunkSize(), props.chunkOverlap());
    }

    public String mode() {
        return mode;
    }

    /** 按配置和文档类型选出本次使用的策略 */
    public ChunkStrategy strategyFor(Document rawDoc) {
        // 语法说明：Map.getOrDefault 是 Java 8 就有的方法，key 不存在时返回给定默认值
        Object typeValue = rawDoc.getMetadata().getOrDefault("type", "");
        String type = String.valueOf(typeValue);

        if (TOKEN.equals(mode)) {
            return tokenStrategy;
        }
        if (STRUCTURED.equals(mode)) {
            if ("markdown".equals(type)) {
                return headingStrategy;
            }
            if ("excel".equals(type)) {
                return rowStrategy;
            }
            return tokenStrategy;
        }
        if (HEADING.equals(mode)) {
            return "markdown".equals(type) ? headingStrategy : tokenStrategy;
        }
        // 只剩 ROW 一种合法取值
        return "excel".equals(type) ? rowStrategy : tokenStrategy;
    }

    public String strategyNameFor(Document rawDoc) {
        return strategyFor(rawDoc).name();
    }

    /** 切分单个原始文档 */
    public List<Document> chunk(Document rawDoc) {
        return strategyFor(rawDoc).split(rawDoc);
    }
}
