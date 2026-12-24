package com.example.ragdemo.service.parser;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.ai.document.Document;
import org.springframework.core.io.FileSystemResource;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class TikaDocumentParserTest {

    private final TikaDocumentParser parser = new TikaDocumentParser();

    @Test
    void parsesHtmlIntoTextWithSourceMetadata(@TempDir Path tempDir) throws Exception {
        // 临时文件带 .html 后缀，Tika 按扩展名选择解析器
        Path html = tempDir.resolve("页面换快递流程.html");
        // 语法说明：三个双引号是 JDK 15 文本块，直接写多行 HTML 字符串
        Files.writeString(html, """
                <html><head><title>换快递</title><script>alert('x')</script></head>
                <body><h1>页面换快递流程</h1><p>第一步：选择新快递公司。</p>
                <p>第二步：重新获取面单。</p></body></html>
                """, StandardCharsets.UTF_8);

        List<Document> documents = parser.parse(new FileSystemResource(html), "docs/业务文档/页面换快递流程.html");

        assertThat(documents).hasSize(1);
        Document doc = documents.get(0);
        assertThat(doc.getMetadata())
                .containsEntry("source", "docs/业务文档/页面换快递流程.html")
                .containsEntry("type", "html");
        assertThat(doc.getText())
                .contains("页面换快递流程")
                .contains("第一步：选择新快递公司")
                .doesNotContain("alert('x')");
    }
}
