package com.example.ragdemo.service.chunk;

import org.junit.jupiter.api.Test;
import org.springframework.ai.document.Document;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * M3-B 分块策略单测：纯本地，不调用 Embedding / LLM。
 */
class ChunkStrategyTest {

    private final HeadingChunkStrategy heading = new HeadingChunkStrategy(400, 50);
    private final RowChunkStrategy row = new RowChunkStrategy(400, 50);

    @Test
    void headingSplitsByHeadingAndPrefixesBreadcrumb() {
        // 语法说明：""" 是 JDK 15 文本块，写多行 Markdown 测试内容更直观
        String md = """
                # 微信代发总则
                总则正文。

                ## 下单流程
                下单流程正文。

                ### 拆单规则
                拆单正文。

                ## 发货流程
                发货流程正文。
                """;
        List<Document> chunks = heading.split(doc(md, "markdown"));

        assertThat(chunks).hasSize(4);
        assertThat(chunks.get(0).getText()).startsWith("【标题】微信代发总则\n总则正文。");
        assertThat(chunks.get(2).getText()).startsWith("【标题】微信代发总则 > 下单流程 > 拆单规则\n拆单正文。");
        assertThat(chunks.get(3).getText()).startsWith("【标题】微信代发总则 > 发货流程\n发货流程正文。");
        // 每个切片都带 heading_path，方便引用时展示所属小节
        assertThat(chunks.get(2).getMetadata().get("heading_path"))
                .isEqualTo("微信代发总则 > 下单流程 > 拆单规则");
        assertThat(chunks.get(2).getMetadata().get("type")).isEqualTo("markdown");
    }

    @Test
    void headingDropsEmptyContainerHeading() {
        List<Document> chunks = heading.split(doc("# A\n## B\n正文内容。\n", "markdown"));

        assertThat(chunks).hasSize(1);
        assertThat(chunks.get(0).getText()).isEqualTo("【标题】A > B\n正文内容。");
    }

    @Test
    void headingKeepsPreambleWithoutHeading() {
        List<Document> chunks = heading.split(doc("前言没有标题。\n\n# 第一节\n第一节正文。\n", "markdown"));

        assertThat(chunks).hasSize(2);
        assertThat(chunks.get(0).getText()).isEqualTo("前言没有标题。");
        assertThat(chunks.get(0).getMetadata()).doesNotContainKey("heading_path");
    }

    @Test
    void headingSplitsOverlongSectionAndRepeatsBreadcrumb() {
        // 构造超过 400 token 的小节正文（中文 1200 字远超 400 token）
        String body = "这是一条很长的业务规则说明，用来测试超长小节会被继续切成多个子片。".repeat(80);
        List<Document> chunks = heading.split(doc("# 规则\n## 详细说明\n" + body + "\n", "markdown"));

        assertThat(chunks.size()).isGreaterThan(1);
        for (Document chunk : chunks) {
            assertThat(chunk.getText()).startsWith("【标题】规则 > 详细说明\n");
            assertThat(chunk.getMetadata().get("heading_path")).isEqualTo("规则 > 详细说明");
        }
    }

    @Test
    void rowKeepsOneRowAsOneChunk() {
        Document raw = doc("【工作表】平台同步物流特性表\n平台：淘宝\n拆分发货：支持\n", "excel");
        List<Document> chunks = row.split(raw);

        assertThat(chunks).hasSize(1);
        assertThat(chunks.get(0).getText()).isEqualTo(raw.getText());
        assertThat(chunks.get(0).getMetadata().get("sheet")).isEqualTo("Sheet1");
    }

    @Test
    void rowFallsBackToTokenSplitWhenOverlong() {
        String overlong = "异常很长的工单描述。".repeat(400); // 4000 字符 > MAX_ROW_CHARS
        List<Document> chunks = row.split(doc(overlong, "excel"));

        assertThat(chunks.size()).isGreaterThan(1);
    }

    @Test
    void routerSelectsStrategyByTypeInStructuredMode() {
        ChunkStrategyRouter router = new ChunkStrategyRouter("structured", 400, 50);

        assertThat(router.strategyNameFor(doc("x", "markdown"))).isEqualTo("heading");
        assertThat(router.strategyNameFor(doc("x", "excel"))).isEqualTo("row");
        assertThat(router.strategyNameFor(doc("x", "pdf"))).isEqualTo("token");
        assertThat(router.strategyNameFor(doc("x", "docx"))).isEqualTo("token");
    }

    @Test
    void routerTokenModeUsesTokenForEverything() {
        ChunkStrategyRouter router = new ChunkStrategyRouter("token", 400, 50);

        assertThat(router.strategyNameFor(doc("x", "markdown"))).isEqualTo("token");
        assertThat(router.strategyNameFor(doc("x", "excel"))).isEqualTo("token");
    }

    @Test
    void routerRejectsUnknownMode() {
        assertThatThrownBy(() -> new ChunkStrategyRouter("semantic", 400, 50))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("chunk-strategy");
    }

    private static Document doc(String text, String type) {
        Map<String, Object> meta = new LinkedHashMap<>();
        meta.put("type", type);
        meta.put("source", "docs/test." + type);
        meta.put("sheet", "Sheet1");
        return Document.builder().text(text).metadata(meta).build();
    }
}
