package com.example.ragdemo.eval;

import com.example.ragdemo.api.dto.AskResponse;
import com.example.ragdemo.api.dto.Citation;
import com.example.ragdemo.config.RagProperties;
import com.example.ragdemo.service.IngestService;
import com.example.ragdemo.service.RagService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.env.Environment;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * M4 评测入口：读取 eval/questions.json，逐题调用 RagService.ask 并计算指标，
 * 汇总追加到 test-result.md，逐题明细覆盖写入 test-result-detail.md。
 *
 * <p>类名故意不以 Test 结尾：默认 mvn test 不会执行，避免每次构建都消耗 API 额度。
 * 手动运行：mvn -B test -Dtest=RagEvalRunner</p>
 *
 * <p>调参方式：直接改 application.yml 的 rag.top-k / rag.similarity-threshold 后重跑；
 * 改 chunk-size / chunk-overlap / embedding 模型后必须先重建索引（POST /api/index）。</p>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
class RagEvalRunner {

    /** 语法说明：Path.of 是 JDK 11 新 API，替代 Paths.get("eval", "questions.json") */
    private static final Path QUESTIONS_FILE = Path.of("eval", "questions.json");
    private static final Path RESULT_FILE = Path.of("test-result.md");
    private static final Path DETAIL_FILE = Path.of("test-result-detail.md");
    private static final DateTimeFormatter TIME_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    /**
     * 模型拒答时的常见话术：系统提示词要求输出“资料中未找到相关信息。”，
     * 但模型也可能换个说法表达“资料里没有”，一并识别。
     * 语法说明：List.of 是 JDK 9 的不可变列表工厂方法。
     */
    private static final List<String> REFUSAL_MARKERS = List.of(
            "资料中未找到相关信息", "未找到", "未提及", "没有提到", "没有提及", "未包含", "没有包含",
            "未说明", "未提供", "无法回答", "无法确认", "无法确定", "没有相关信息", "不足以回答", "资料不足");

    @Autowired
    private RagService ragService;

    @Autowired
    private IngestService ingestService;

    @Autowired
    private RagProperties props;

    @Autowired
    private Environment env;

    @Test
    void runEvaluation() throws Exception {
        if (!Files.exists(QUESTIONS_FILE)) {
            throw new IllegalStateException("找不到题库文件：" + QUESTIONS_FILE.toAbsolutePath());
        }
        // 语法说明：isBlank() 是 JDK 11 新 API，等价于 trim().isEmpty()
        String apiKey = env.getProperty("spring.ai.dashscope.api-key");
        if (apiKey == null || apiKey.isBlank()) {
            throw new IllegalStateException("未读取到 DASHSCOPE_API_KEY，请先在终端 / IDEA 运行环境配置后再评测");
        }
        // 向量库可能是 pgvector（查表）或 simple（读 JSON 文件），统一用 currentChunkCount 判断是否已建库
        if (ingestService.currentChunkCount() == 0) {
            throw new IllegalStateException("向量库为空（当前实现：" + props.vectorStore()
                    + "）。请先启动应用并执行 POST /api/index 建库");
        }

        ObjectMapper mapper = new ObjectMapper();
        JsonNode root = mapper.readTree(QUESTIONS_FILE.toFile());
        String corpusVersion = root.path("corpusVersion").asText("-");
        JsonNode array = root.isArray() ? root : root.path("questions");
        if (!array.isArray() || array.isEmpty()) {
            throw new IllegalStateException("题库为空：" + QUESTIONS_FILE.toAbsolutePath());
        }

        String embeddingModel = env.getProperty("spring.ai.dashscope.embedding.model", "?");
        String chatModel = env.getProperty("spring.ai.dashscope.chat.options.model", "?");
        String timeText = LocalDateTime.now().format(TIME_FMT);

        System.out.println("========== RAG 评测开始 ==========");
        System.out.printf(Locale.ROOT, "题库 %d 题 | 语料 %s | topK=%d threshold=%s | chunkSize=%d overlap=%d strategy=%s%n",
                array.size(), corpusVersion, props.topK(), props.similarityThreshold(),
                props.chunkSize(), props.chunkOverlap(), props.chunkStrategy());
        System.out.printf(Locale.ROOT, "嵌入模型=%s | LLM=%s%n", embeddingModel, chatModel);

        List<Result> results = new ArrayList<>();
        int index = 0;
        for (JsonNode node : array) {
            index++;
            Question q = Question.from(node);
            Result r = new Result(q);
            long begin = System.currentTimeMillis();
            AskResponse response = null;
            try {
                response = ragService.ask(q.question);
            } catch (Exception ex) {
                r.error = ex.getClass().getSimpleName() + ": " + ex.getMessage();
            }
            r.costMs = System.currentTimeMillis() - begin;
            evaluate(q, response, r);
            results.add(r);
            printOne(index, array.size(), r);
        }

        Summary s = summarize(results);
        printSummary(s);
        writeDetail(timeText, corpusVersion, embeddingModel, chatModel, s, results);
        String note = System.getProperty("eval.note", System.getenv().getOrDefault("EVAL_NOTE", "—"));
        appendResultRow(timeText, corpusVersion, embeddingModel, chatModel, s, note);
        System.out.println("汇总已追加到 " + RESULT_FILE.toAbsolutePath());
        System.out.println("逐题明细已写入 " + DETAIL_FILE.toAbsolutePath());
        System.out.println("========== RAG 评测结束 ==========");
    }

    private static void evaluate(Question q, AskResponse response, Result r) {
        if (response == null) {
            r.correct = false;
            return;
        }
        r.answer = response.answer() == null ? "" : response.answer();
        r.hitCount = response.hitCount();
        List<Citation> citations = response.citations() == null ? List.of() : response.citations();

        Set<String> expected = new LinkedHashSet<>(q.expectedSources);
        int expectedCited = 0;
        double topScore = 0.0;
        boolean hit = false;
        for (Citation c : citations) {
            if (c.score() > topScore) {
                topScore = c.score();
            }
            if (expected.contains(c.source())) {
                expectedCited++;
                hit = true;
            }
        }
        r.topScore = topScore;

        String answer = normalize(r.answer);
        r.refused = r.hitCount == 0 || containsAny(answer, REFUSAL_MARKERS);

        if (q.answerable) {
            r.hit = hit;
            r.support = citations.isEmpty() ? 0.0 : (double) expectedCited / citations.size();
            int groups = q.mustInclude.size();
            int covered = 0;
            for (List<String> group : q.mustInclude) {
                if (containsAny(answer, group)) {
                    covered++;
                }
            }
            r.coverage = groups == 0 ? 1.0 : (double) covered / groups;
            r.correct = !r.refused && r.coverage >= 1.0;
        } else {
            r.hit = false;
            r.support = 0.0;
            r.coverage = 0.0;
            r.correct = r.refused;
        }
    }

    private static Summary summarize(List<Result> results) {
        Summary s = new Summary();
        s.total = results.size();
        double sumCoverage = 0.0;
        double sumSupport = 0.0;
        long sumMs = 0;
        for (Result r : results) {
            sumMs += r.costMs;
            if (r.q.answerable) {
                s.answerable++;
                if (r.hit) {
                    s.hits++;
                }
                if (r.correct) {
                    s.correctAnswerable++;
                }
                if (r.refused) {
                    s.refusedAnswerable++;
                }
                sumCoverage += r.coverage;
                sumSupport += r.support;
            } else {
                s.negative++;
                if (r.refused) {
                    s.refusedNegative++;
                }
            }
        }
        s.avgCoverage = s.answerable == 0 ? 0.0 : sumCoverage / s.answerable;
        s.avgSupport = s.answerable == 0 ? 0.0 : sumSupport / s.answerable;
        s.avgCostMs = s.total == 0 ? 0L : sumMs / s.total;
        return s;
    }

    private static void printOne(int index, int total, Result r) {
        System.out.printf(Locale.ROOT,
                "[%d/%d] %-4s %-13s 命中=%s 拒答=%s 覆盖=%s 支撑=%s 判定=%s %dms | %s%s%n",
                index, total, r.q.id, r.q.type,
                r.q.answerable ? (r.hit ? "Y" : "N") : "-",
                r.refused ? "Y" : "N",
                r.q.answerable ? pct(r.coverage) : "-",
                r.q.answerable ? pct(r.support) : "-",
                r.correct ? "通过" : "不通过",
                r.costMs, shorten(r.q.question, 28),
                r.error.isEmpty() ? "" : " | 异常: " + r.error);
    }

    private static void printSummary(Summary s) {
        System.out.println("---------- 汇总 ----------");
        System.out.printf(Locale.ROOT, "题量：%d（可答 %d / 不可答 %d）%n", s.total, s.answerable, s.negative);
        System.out.printf(Locale.ROOT, "检索命中率：%s（可答题命中期望来源的比例）%n", pct(s.hitRate()));
        System.out.printf(Locale.ROOT, "要点覆盖率：%s（mustInclude 分组的平均命中比例）%n", pct(s.avgCoverage));
        System.out.printf(Locale.ROOT, "答对率：%s（未拒答且要点全部命中）%n", pct(s.correctRate()));
        System.out.printf(Locale.ROOT, "引用支撑率：%s（返回引用里来自期望来源的比例）%n", pct(s.avgSupport));
        System.out.printf(Locale.ROOT, "拒答正确率：%s（不可答题被正确拒答）%n", pct(s.refusalCorrectRate()));
        System.out.printf(Locale.ROOT, "误拒率：%s（可答题被误拒）%n", pct(s.falseRefusalRate()));
        System.out.printf(Locale.ROOT, "平均耗时：%d ms%n", s.avgCostMs);
    }

    private void writeDetail(String timeText, String corpusVersion, String embeddingModel, String chatModel,
                             Summary s, List<Result> results) throws IOException {
        StringBuilder sb = new StringBuilder();
        sb.append("# RAG 评测明细（最近一次运行）\n\n");
        sb.append("> 本文件由 `RagEvalRunner` 每次运行覆盖写入；多次运行的汇总追加在 `test-result.md`。\n\n");
        sb.append("- 运行时间：").append(timeText).append('\n');
        sb.append("- 语料版本：").append(corpusVersion).append('\n');
        sb.append(String.format(Locale.ROOT,
                "- 参数：`top-k`=%d，`similarity-threshold`=%s，`chunk-size`=%d，`chunk-overlap`=%d，`chunk-strategy`=%s%n",
                props.topK(), props.similarityThreshold(), props.chunkSize(), props.chunkOverlap(),
                props.chunkStrategy()));
        sb.append("- 模型：embedding=").append(embeddingModel).append("，chat=").append(chatModel).append('\n');
        sb.append(String.format(Locale.ROOT,
                "- 汇总（可答 %d / 不可答 %d）：检索命中率 %s｜要点覆盖率 %s｜答对率 %s｜引用支撑率 %s｜拒答正确率 %s｜误拒率 %s｜平均耗时 %d ms%n%n",
                s.answerable, s.negative, pct(s.hitRate()), pct(s.avgCoverage), pct(s.correctRate()),
                pct(s.avgSupport), pct(s.refusalCorrectRate()), pct(s.falseRefusalRate()), s.avgCostMs));
        sb.append("| 题号 | 类型 | 问题 | 检索命中 | hitCount | topScore | 拒答 | 要点覆盖 | 引用支撑 | 判定 | 耗时ms | 回答摘要 |\n");
        sb.append("|---|---|---|---|---|---|---|---|---|---|---|---|\n");
        for (Result r : results) {
            String verdict = !r.error.isEmpty() ? "异常" : (r.correct ? "通过" : "不通过");
            String summary = r.error.isEmpty() ? shorten(r.answer, 70) : "[" + r.error + "]";
            sb.append("| ").append(r.q.id)
                    .append(" | ").append(r.q.type)
                    .append(" | ").append(cell(r.q.question))
                    .append(" | ").append(r.q.answerable ? (r.hit ? "Y" : "N") : "—")
                    .append(" | ").append(r.q.answerable ? r.hitCount : "—")
                    .append(" | ").append(r.q.answerable ? String.format(Locale.ROOT, "%.4f", r.topScore) : "—")
                    .append(" | ").append(r.refused ? "Y" : "N")
                    .append(" | ").append(r.q.answerable ? pct(r.coverage) : "—")
                    .append(" | ").append(r.q.answerable ? pct(r.support) : "—")
                    .append(" | ").append(verdict)
                    .append(" | ").append(r.costMs)
                    .append(" | ").append(cell(summary))
                    .append(" |\n");
        }
        // 语法说明：Files.writeString 是 JDK 11 新 API，一次写入字符串并默认按 CREATE + TRUNCATE 覆盖
        Files.writeString(DETAIL_FILE, sb.toString(), StandardCharsets.UTF_8);
    }

    private void appendResultRow(String timeText, String corpusVersion, String embeddingModel, String chatModel,
                                 Summary s, String note) throws IOException {
        if (!Files.exists(RESULT_FILE)) {
            throw new IllegalStateException("缺少汇总文件：" + RESULT_FILE.toAbsolutePath()
                    + "（应是仓库内的模板文件，不会被删除）");
        }
        String row = "| " + String.join(" | ",
                timeText,
                corpusVersion,
                String.valueOf(props.topK()),
                String.valueOf(props.similarityThreshold()),
                String.valueOf(props.chunkSize()),
                String.valueOf(props.chunkOverlap()),
                props.chunkStrategy(),
                embeddingModel,
                chatModel,
                s.total + "（可答" + s.answerable + "/不可答" + s.negative + "）",
                pct(s.hitRate()),
                pct(s.avgCoverage),
                pct(s.correctRate()),
                pct(s.avgSupport),
                pct(s.refusalCorrectRate()),
                pct(s.falseRefusalRate()),
                String.valueOf(s.avgCostMs),
                cell(note == null || note.isBlank() ? "—" : note)) + " |\n";

        // 语法说明：Files.readString（JDK 11）直接读成字符串，省去 BufferedReader 样板代码
        String content = Files.readString(RESULT_FILE, StandardCharsets.UTF_8);
        if (!content.endsWith("\n")) {
            content = content + "\n";
        }
        Files.writeString(RESULT_FILE, content + row, StandardCharsets.UTF_8);
    }

    private static String cell(String text) {
        if (text == null) {
            return "";
        }
        return text.replace("|", "\\|").replace("\r", " ").replace("\n", " ").trim();
    }

    private static String shorten(String text, int max) {
        if (text == null) {
            return "";
        }
        String oneLine = text.replace("\r", " ").replace("\n", " ").trim();
        return oneLine.length() <= max ? oneLine : oneLine.substring(0, max) + "…";
    }

    private static String pct(double rate) {
        return String.format(Locale.ROOT, "%.1f%%", rate * 100.0);
    }

    private static boolean containsAny(String normalizedText, List<String> keywords) {
        for (String keyword : keywords) {
            String k = normalize(keyword);
            if (!k.isEmpty() && normalizedText.contains(k)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 归一化后再做关键词匹配，避免标点/空格/全半角/Markdown 格式导致误判：
     * 去掉空白与 Markdown 修饰符，全角数字字母转半角，全角标点转半角，各种破折号统一成 '-'。
     */
    private static String normalize(String text) {
        if (text == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (Character.isWhitespace(c)) {
                continue;
            }
            if (c == '*' || c == '`' || c == '_' || c == '>') {
                continue;
            }
            if (c >= '０' && c <= '９') {
                c = (char) (c - '０' + '0');
            } else if (c >= 'Ａ' && c <= 'Ｚ') {
                c = (char) (c - 'Ａ' + 'A');
            } else if (c >= 'ａ' && c <= 'ｚ') {
                c = (char) (c - 'ａ' + 'a');
            } else if (c == '–' || c == '—' || c == '－' || c == '−' || c == '~') {
                c = '-';
            } else if (c == '％') {
                c = '%';
            }
            sb.append(Character.toLowerCase(c));
        }
        return sb.toString();
    }

    private static final class Question {
        String id = "";
        String type = "";
        String question = "";
        boolean answerable;
        List<String> expectedSources = new ArrayList<>();
        List<List<String>> mustInclude = new ArrayList<>();

        static Question from(JsonNode node) {
            Question q = new Question();
            q.id = node.path("id").asText("");
            q.type = node.path("type").asText("");
            q.question = node.path("question").asText("");
            q.answerable = node.path("answerable").asBoolean(false);
            for (JsonNode s : node.path("expectedSources")) {
                q.expectedSources.add(s.asText());
            }
            for (JsonNode group : node.path("mustInclude")) {
                List<String> words = new ArrayList<>();
                for (JsonNode w : group) {
                    words.add(w.asText());
                }
                q.mustInclude.add(words);
            }
            return q;
        }
    }

    private static final class Result {
        final Question q;
        String answer = "";
        String error = "";
        boolean hit;
        boolean refused;
        boolean correct;
        int hitCount;
        double coverage;
        double support;
        double topScore;
        long costMs;

        Result(Question q) {
            this.q = q;
        }
    }

    private static final class Summary {
        int total;
        int answerable;
        int negative;
        int hits;
        int correctAnswerable;
        int refusedAnswerable;
        int refusedNegative;
        double avgCoverage;
        double avgSupport;
        long avgCostMs;

        double hitRate() {
            return answerable == 0 ? 0.0 : (double) hits / answerable;
        }

        double correctRate() {
            return answerable == 0 ? 0.0 : (double) correctAnswerable / answerable;
        }

        double falseRefusalRate() {
            return answerable == 0 ? 0.0 : (double) refusedAnswerable / answerable;
        }

        double refusalCorrectRate() {
            return negative == 0 ? 0.0 : (double) refusedNegative / negative;
        }
    }
}
