package com.example.ragdemo.service.chunk;

import org.springframework.ai.document.Document;
import org.springframework.ai.transformer.splitter.TokenTextSplitter;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 结构感知策略：Markdown 按标题层级切分（M3-B）。
 *
 * <p>规则：</p>
 * <ol>
 *   <li>遇到 {@code #}~{@code ######} 标题就开一个新切片，切片正文到下一个标题为止；</li>
 *   <li>每个切片开头加上标题路径（面包屑），例如「【标题】微信代发 &gt; 下单流程」，
 *       否则只带「### 下单流程」的片段单独看根本不知道属于哪篇业务；</li>
 *   <li>小节本身仍然过长（超过 chunkSize 个 token）时，退回 token 切分，且每个子片都重复标题路径；</li>
 *   <li>正文为空的标题（仅作为容器的父标题）不单独产出切片，避免一堆只有标题的垃圾片段。</li>
 * </ol>
 *
 * <p>metadata 会额外写入 {@code heading_path}，回答引用时能显示片段所属小节。</p>
 */
public class HeadingChunkStrategy implements ChunkStrategy {

    /** ATX 标题：行首 1~6 个 # 加空格，后面是标题文字；### 这种没有文字的既不是标题 */
    private static final Pattern HEADING = Pattern.compile("^(#{1,6})\\s+(.+)$");

    private final TokenTextSplitter splitter;

    public HeadingChunkStrategy(int chunkSize, int chunkOverlap) {
        this.splitter = TokenTextSplitter.builder()
                .withChunkSize(chunkSize)
                .withChunkOverlap(chunkOverlap)
                .withMinChunkSizeChars(30)
                .withMinChunkLengthToEmbed(5)
                .withMaxNumChunks(10_000)
                .withKeepSeparator(true)
                .build();
    }

    @Override
    public String name() {
        return "heading";
    }

    @Override
    public List<Document> split(Document rawDoc) {
        String text = rawDoc.getText() == null ? "" : rawDoc.getText();
        List<Section> sections = parseSections(text);

        List<Document> result = new ArrayList<>();
        for (Section section : sections) {
            String body = section.body.toString().trim();
            if (body.isEmpty()) {
                continue; // 纯容器标题（下面直接跟子标题），没有正文，不产出切片
            }
            // 先把正文交给 token 切分器：不超过 chunkSize 时原样返回一片，超了才拆
            List<Document> pieces = splitBody(body);
            for (Document piece : pieces) {
                String pieceText = piece.getText() == null ? "" : piece.getText().trim();
                if (pieceText.isEmpty()) {
                    continue;
                }
                String finalText = section.path.isEmpty()
                        ? pieceText
                        : "【标题】" + section.path + "\n" + pieceText;

                Map<String, Object> meta = new LinkedHashMap<>(rawDoc.getMetadata());
                if (!section.path.isEmpty()) {
                    meta.put("heading_path", section.path);
                }
                result.add(Document.builder()
                        .text(finalText)
                        .metadata(meta)
                        .build());
            }
        }
        return result;
    }

    /** 正文太长时按 token 切；切分器对极短文本可能返回空，这里兜底保留原文，避免丢内容 */
    private List<Document> splitBody(String body) {
        List<Document> pieces = splitter.apply(List.of(Document.builder().text(body).build()));
        if (!pieces.isEmpty()) {
            return pieces;
        }
        return List.of(Document.builder().text(body).build());
    }

    /**
     * 按标题把整篇文本解析成若干小节。
     *
     * <p>标题栈用来维护层级：出现同级或更高级标题时先把更深的标题弹掉，
     * 这样「# A → ## B → ### C」里 C 的路径是「A > B > C」，
     * 而遇到下一个 ## 时路径退回「A > 新标题」。</p>
     */
    private static List<Section> parseSections(String text) {
        List<Section> sections = new ArrayList<>();
        // 两个平行列表记录标题栈：层级 + 标题文字，下标 0 是最高层
        List<Integer> levels = new ArrayList<>();
        List<String> titles = new ArrayList<>();

        Section current = new Section("", new StringBuilder());

        // 语法说明：增强 for 遍历 split 出来的数组，适合按行处理的文本解析
        for (String line : text.split("\n", -1)) {
            Matcher matcher = HEADING.matcher(line);
            if (matcher.matches()) {
                // 收尾上一小节：正文为空且没有标题路径的（例如开头只有空行）直接丢弃
                if (!current.path.isEmpty() || current.body.length() > 0) {
                    sections.add(current);
                }
                int level = matcher.group(1).length();
                String title = matcher.group(2).trim();
                // 语法说明：while 条件里直接调用 remove(int) 会返回被移除元素，这里不用返回值，
                // 只是把层级 >= 当前标题的更深的标题从栈里弹掉
                while (!levels.isEmpty() && levels.get(levels.size() - 1) >= level) {
                    levels.remove(levels.size() - 1);
                    titles.remove(titles.size() - 1);
                }
                levels.add(level);
                titles.add(title);
                current = new Section(String.join(" > ", titles), new StringBuilder());
            } else {
                current.body.append(line).append('\n');
            }
        }
        if (!current.path.isEmpty() || current.body.length() > 0) {
            sections.add(current);
        }
        return sections;
    }

    /** 一个标题小节：path 是标题路径（无标题的文档前言为空串），body 是正文 */
    private static final class Section {
        final String path;
        final StringBuilder body;

        Section(String path, StringBuilder body) {
            this.path = path;
            this.body = body;
        }
    }
}
