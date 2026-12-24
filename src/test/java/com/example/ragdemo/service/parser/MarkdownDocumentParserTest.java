package com.example.ragdemo.service.parser;

import org.junit.jupiter.api.Test;
import org.springframework.ai.document.Document;
import org.springframework.core.io.ByteArrayResource;

import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class MarkdownDocumentParserTest {

    private final MarkdownDocumentParser parser = new MarkdownDocumentParser();

    @Test
    void parsesMarkdownAndCleansTocAndImageSyntax() throws Exception {
        // 语法说明：三个双引号是 JDK 15 文本块，用来写多行测试字符串，省去 \n 拼接
        String raw = """
                [TOC]

                # 同步物流流程

                简介内容。

                ![平台_抖音](./平台_抖音.png)
                ![无说明图片](C:\\Users\\demo\\a.png)

                ## 小节

                结束。
                """;
        ByteArrayResource resource = new ByteArrayResource(raw.getBytes(StandardCharsets.UTF_8));

        List<Document> documents = parser.parse(resource, "docs/业务文档/同步物流/同步物流流程.md");

        assertThat(documents).hasSize(1);
        Document doc = documents.get(0);
        assertThat(doc.getMetadata())
                .containsEntry("source", "docs/业务文档/同步物流/同步物流流程.md")
                .containsEntry("type", "markdown");
        assertThat(doc.getText())
                .doesNotContain("[TOC]")
                .doesNotContain("![")
                .doesNotContain("./平台_抖音.png")
                .contains("（图片：平台_抖音）")
                .contains("（图片：无说明图片）")
                .contains("# 同步物流流程")
                .contains("结束。");
    }

    @Test
    void returnsEmptyForBlankContent() throws Exception {
        ByteArrayResource resource = new ByteArrayResource("  \n\n [TOC] \n".getBytes(StandardCharsets.UTF_8));

        List<Document> documents = parser.parse(resource, "docs/empty.md");

        assertThat(documents).isEmpty();
    }
}
