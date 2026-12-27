package com.example.ragdemo.eval;

import com.example.ragdemo.config.RagProperties;
import org.junit.jupiter.api.Test;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.ai.vectorstore.filter.Filter;
import org.springframework.ai.vectorstore.filter.FilterExpressionBuilder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * M5 元数据过滤 + 按 source 删除的最小验证（<b>仅验证，不接问答主链路</b>）。
 *
 * <p>项目定位是内部工单问答、没有权限隔离需求，业务模块之间又互相交叉（订单/面单/商品常同时出现），
 * 所以主链路不做元数据过滤；这里只手写一个验证：
 * 1) 不过滤 vs 按 source 过滤 vs 按 type 过滤的检索结果；
 * 2) 不存在的 source 过滤应返回空（证明过滤真的生效）；
 * 3) 按 source 删除只删这一个来源、其它来源行数不变、删除后检索不到。</p>
 *
 * <p>类名故意不以 Test 结尾：默认 mvn test 不会执行（会调用 embedding 接口产生费用）。
 * 手动运行：mvn -B test -Dtest=VectorStoreFilterRunner</p>
 *
 * <p>写操作安全性：测试方法加了 {@code @Transactional}，方法内的 JdbcTemplate 删除与查询都在同一个
 * 事务里，测试结束自动回滚，向量的 1674 条数据不会被真正删掉。</p>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
class VectorStoreFilterRunner {

    /** 写死的验证来源：值班手册（与其他文档内容区分度高） */
    private static final String TARGET_SOURCE = "docs/oncall-runbook.md";
    /** 对照来源：按 source 删除时不应受影响 */
    private static final String OTHER_SOURCE = "docs/employee-handbook.md";
    /** 用目标来源里能命中的问题做检索 */
    private static final String QUERY = "值班怎么交接";
    /** 按 type=excel 过滤时用的验证问题（取自 Y客户问题记录.xlsx 的一行） */
    private static final String EXCEL_QUERY = "库存明细的库存占用量不对";

    @Autowired
    private VectorStore vectorStore;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private RagProperties props;

    @Test
    @Transactional
    void verifyFilterAndDeleteBySource() {
        int totalBefore = countAll();
        int targetBefore = countBySource(TARGET_SOURCE);
        int otherBefore = countBySource(OTHER_SOURCE);
        System.out.printf("[初始化] 全库 %d 片；%s=%d 片；%s=%d 片%n",
                totalBefore, TARGET_SOURCE, targetBefore, OTHER_SOURCE, otherBefore);
        assertTrue(targetBefore > 0, "目标 source 在向量库里不存在：" + TARGET_SOURCE);
        assertTrue(otherBefore > 0, "对照 source 在向量库里不存在：" + OTHER_SOURCE);

        FilterExpressionBuilder fb = new FilterExpressionBuilder();

        // 1) 不过滤：全库检索
        List<Document> plain = similarity(QUERY, null);
        printHits("① 不过滤：" + QUERY, plain);

        // 2) 按 source 过滤：命中的 source 必须全部等于目标来源
        List<Document> bySource = similarity(QUERY, fb.eq("source", TARGET_SOURCE).build());
        printHits("② 过滤 source = " + TARGET_SOURCE, bySource);
        assertTrue(!bySource.isEmpty(), "source 过滤后应有命中（问题就在该文档里）");
        for (Document d : bySource) {
            assertEquals(TARGET_SOURCE, d.getMetadata().get("source"), "source 过滤返回了其他来源的切片");
        }

        // 3) 按 type 过滤：只返回 excel 切片
        List<Document> byType = similarity(EXCEL_QUERY, fb.eq("type", "excel").build());
        printHits("③ 过滤 type = excel：" + EXCEL_QUERY, byType);
        for (Document d : byType) {
            assertEquals("excel", d.getMetadata().get("type"), "type 过滤返回了非 excel 切片");
        }

        // 4) 不存在的 source：应返回空，证明过滤不是摆设
        List<Document> none = similarity(QUERY, fb.eq("source", "docs/__not_exists__.md").build());
        printHits("④ 过滤 source = docs/__not_exists__.md（应为空）", none);
        assertTrue(none.isEmpty(), "不存在的 source 过滤结果应为空");

        // 5) 按 source 删除：只删这一个来源，其它来源不动
        vectorStore.delete(fb.eq("source", TARGET_SOURCE).build());
        int totalAfter = countAll();
        int targetAfter = countBySource(TARGET_SOURCE);
        int otherAfter = countBySource(OTHER_SOURCE);
        System.out.printf("[删除后] 全库 %d 片（减少 %d）；%s=%d 片；%s=%d 片%n",
                totalAfter, totalBefore - totalAfter, TARGET_SOURCE, targetAfter, OTHER_SOURCE, otherAfter);
        assertEquals(totalBefore - targetBefore, totalAfter, "删除后总数应只减少目标来源的切片数");
        assertEquals(0, targetAfter, "目标 source 应被删空");
        assertEquals(otherBefore, otherAfter, "其它 source 不应受影响");

        List<Document> afterDelete = similarity(QUERY, null);
        printHits("⑤ 按 source 删除后、不过滤再检索（不应再出现目标来源）", afterDelete);
        for (Document d : afterDelete) {
            assertNotEquals(TARGET_SOURCE, d.getMetadata().get("source"), "删除后仍检索到了已删来源");
        }

        System.out.println("[完成] 元数据过滤 + 按 source 删除验证通过；测试事务回滚，数据保持原样");
    }

    private List<Document> similarity(String query, Filter.Expression filter) {
        SearchRequest.Builder builder = SearchRequest.builder()
                .query(query)
                .topK(props.topK())
                .similarityThreshold(props.similarityThreshold());
        if (filter != null) {
            builder.filterExpression(filter);
        }
        return vectorStore.similaritySearch(builder.build());
    }

    private static void printHits(String title, List<Document> hits) {
        System.out.printf("---- %s：命中 %d 片%n", title, hits.size());
        int i = 1;
        for (Document d : hits) {
            Double score = d.getScore();
            System.out.printf(Locale.ROOT, "  [%d] %s#%s score=%.4f%n", i++,
                    d.getMetadata().get("source"), d.getMetadata().get("chunk_index"),
                    score == null ? 0.0 : score);
        }
    }

    private int countAll() {
        Integer n = jdbcTemplate.queryForObject("SELECT count(*) FROM vector_store", Integer.class);
        return n == null ? 0 : n;
    }

    private int countBySource(String source) {
        Integer n = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM vector_store WHERE metadata->>'source' = ?", Integer.class, source);
        return n == null ? 0 : n;
    }
}
