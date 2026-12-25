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

    @Test
    void cleansPdfNoiseLikeUrlsAnnotationsAndPageNumbers() {
        // 模拟「跨境取号.pdf」经 Tika 抽取后的真实噪声形态
        String raw = """
                1/3

                跨境取号种类

                有些平台强制要求用平台物流取号: temu, tiktok, shopee等

                跨境对接

                af://n24
                https://zsxj.yuque.com/g/dy3gxl/wlxhmu/xf8bpy79zfri4vr1/collaborator/join?token=abc

                2/3

                temu /logistic/getLogisticsWaybill
                独立

                取号重试的流程

                temu: 接口响应有明确的取号中状态, 需要用第一次返回的物流单号重试取号接口,

                hty66fkprs7i

                /dy3gxl/ui0f5n/gco69b?singleDoc#

                参考资料 https://zsxj.yuque.com/dy3gxl/wlxhmu/fwmohty66fkprs7i 见上文
                第 3 页
                """;

        String cleaned = TikaDocumentParser.cleanPdfText(raw);

        assertThat(cleaned)
                .contains("跨境取号种类")
                .contains("temu /logistic/getLogisticsWaybill")
                .contains("接口响应有明确的取号中状态")
                .contains("参考资料 见上文")   // 行内 URL 去掉、文字保留
                .doesNotContain("https://")
                .doesNotContain("af://")
                .doesNotContain("singleDoc")
                .doesNotContain("hty66fkprs7i")
                .doesNotContain("1/3")
                .doesNotContain("2/3")
                .doesNotContain("第 3 页");
        // 连续空行最多保留一个
        assertThat(cleaned).doesNotContain("\n\n\n");
    }
}
