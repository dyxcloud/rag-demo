package com.example.ragdemo.service.parser;

import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.springframework.ai.document.Document;
import org.springframework.core.io.ByteArrayResource;

import java.io.ByteArrayOutputStream;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class ExcelDocumentParserTest {

    private final ExcelDocumentParser parser = new ExcelDocumentParser();

    @Test
    void parsesEachDataRowToOneDocumentWithHeaderSemantics() throws Exception {
        byte[] xlsx = buildWorkbook();

        List<Document> documents = parser.parse(new ByteArrayResource(xlsx), "docs/工单资料/售后工单.xlsx");

        // 表头 1 行 + 2 条数据 + 1 空行 = 2 个 Document
        assertThat(documents).hasSize(2);

        Document first = documents.get(0);
        assertThat(first.getMetadata())
                .containsEntry("source", "docs/工单资料/售后工单.xlsx")
                .containsEntry("type", "excel")
                .containsEntry("sheet", "2026.11")
                .containsEntry("row", 2);
        assertThat(first.getText())
                .contains("【工作表】2026.11")
                .contains("问题序号：WT001")
                .contains("问题描述：打印面单失败")
                .contains("列C：这是没有表头的列")
                .contains("原因：模板未配置");

        Document second = documents.get(1);
        assertThat(second.getMetadata()).containsEntry("row", 4);
        assertThat(second.getText())
                .contains("问题序号：WT002")
                // 数据列超出表头时，兜底列名为 列E
                .contains("列E：额外列内容");
    }

    @Test
    void skipsEmptySheets() throws Exception {
        byte[] xlsx;
        try (XSSFWorkbook workbook = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            workbook.createSheet("空表");
            workbook.write(out);
            xlsx = out.toByteArray();
        }

        List<Document> documents = parser.parse(new ByteArrayResource(xlsx), "docs/empty.xlsx");

        assertThat(documents).isEmpty();
    }

    private byte[] buildWorkbook() throws Exception {
        try (XSSFWorkbook workbook = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Sheet sheet = workbook.createSheet("2026.11");

            Row header = sheet.createRow(0);
            header.createCell(0).setCellValue("问题序号");
            header.createCell(1).setCellValue("问题描述");
            // 第 3 列表头故意留空，验证兜底列名 列C
            header.createCell(3).setCellValue("原因");

            Row row1 = sheet.createRow(1);
            row1.createCell(0).setCellValue("WT001");
            row1.createCell(1).setCellValue("打印面单失败");
            row1.createCell(2).setCellValue("这是没有表头的列");
            row1.createCell(3).setCellValue("模板未配置");

            // 第 3 行全空，应跳过
            sheet.createRow(2);

            Row row3 = sheet.createRow(3);
            row3.createCell(0).setCellValue("WT002");
            row3.createCell(1).setCellValue("物流同步报错");
            row3.createCell(4).setCellValue("额外列内容");

            workbook.write(out);
            return out.toByteArray();
        }
    }
}
