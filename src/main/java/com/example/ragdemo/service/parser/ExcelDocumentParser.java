package com.example.ragdemo.service.parser;

import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.FormulaEvaluator;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.usermodel.WorkbookFactory;
import org.apache.poi.ss.util.CellReference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.document.Document;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Excel 工单解析器（M3-A 核心）：一行数据 → 一个 Document。
 *
 * <p>为什么不能直接用 Tika 读 xlsx：Tika 会把整张表拍平成一段文本，
 * “哪一列是问题描述、哪一列是解决方案”的表格语义就丢了。工单问答恰恰依赖这些列名，
 * 所以这里用 Apache POI 逐行读取，把“列名：值”拼成可检索的文本，并把
 * sheet / 行号写进 metadata 方便溯源。</p>
 */
@Component
public class ExcelDocumentParser implements DocumentParser {

    private static final Logger log = LoggerFactory.getLogger(ExcelDocumentParser.class);

    /** 表头超过这个长度就认为不是正常列名（样例里出现过把内容写在表头单元格的情况） */
    private static final int MAX_HEADER_LENGTH = 40;

    @Override
    public Set<String> extensions() {
        return Set.of("xlsx", "xls");
    }

    @Override
    public List<Document> parse(Resource resource, String source) throws IOException {
        List<Document> documents = new ArrayList<>();
        DataFormatter formatter = new DataFormatter();

        // try-with-resources 会自动关闭 workbook，避免大 Excel 占内存不释放
        try (Workbook workbook = WorkbookFactory.create(resource.getInputStream())) {
            FormulaEvaluator evaluator = workbook.getCreationHelper().createFormulaEvaluator();

            for (int sheetIndex = 0; sheetIndex < workbook.getNumberOfSheets(); sheetIndex++) {
                Sheet sheet = workbook.getSheetAt(sheetIndex);
                Row headerRow = findHeaderRow(sheet, formatter, evaluator);
                if (headerRow == null) {
                    log.debug("跳过空工作表：{} / {}", source, sheet.getSheetName());
                    continue;
                }

                int lastColumn = headerRow.getLastCellNum();
                if (lastColumn <= 0) {
                    continue;
                }
                List<String> headers = new ArrayList<>(lastColumn);
                for (int col = 0; col < lastColumn; col++) {
                    String header = cellText(headerRow, col, formatter, evaluator);
                    // 空白表头或明显不是列名的长文本，用 Excel 列字母兜底（如 列A）
                    if (header.isBlank() || header.length() > MAX_HEADER_LENGTH || header.contains("\n")) {
                        header = "列" + CellReference.convertNumToColString(col);
                    }
                    headers.add(header);
                }

                for (int rowIndex = headerRow.getRowNum() + 1; rowIndex <= sheet.getLastRowNum(); rowIndex++) {
                    Row row = sheet.getRow(rowIndex);
                    if (row == null) {
                        continue;
                    }

                    // 实际列数可能比表头多，动态补兜底列名（如 列M）
                    int rowLastColumn = Math.max(row.getLastCellNum(), headers.size());
                    Map<String, String> fields = new LinkedHashMap<>();
                    for (int col = 0; col < rowLastColumn; col++) {
                        String value = cellText(row, col, formatter, evaluator);
                        if (value.isBlank()) {
                            continue;
                        }
                        String header = col < headers.size()
                                ? headers.get(col)
                                : "列" + CellReference.convertNumToColString(col);
                        fields.put(header, value);
                    }
                    if (fields.isEmpty()) {
                        continue; // 空行
                    }

                    StringBuilder text = new StringBuilder();
                    text.append("【工作表】").append(sheet.getSheetName()).append('\n');
                    for (Map.Entry<String, String> entry : fields.entrySet()) {
                        text.append(entry.getKey()).append("：").append(entry.getValue()).append('\n');
                    }

                    Map<String, Object> meta = new LinkedHashMap<>();
                    meta.put("source", source);
                    meta.put("type", "excel");
                    meta.put("sheet", sheet.getSheetName());
                    // Excel 行号按人习惯从 1 开始，rowIndex 是 0 基
                    meta.put("row", rowIndex + 1);
                    documents.add(Document.builder()
                            .text(text.toString().trim())
                            .metadata(meta)
                            .build());
                }
            }
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            // POI 对损坏/加密文件会抛运行时异常，包成 IOException 让调用方统一按文件失败处理
            throw new IOException("Excel 解析失败：" + e.getMessage(), e);
        }

        return documents;
    }

    /** 找到第一条非空行作为表头行 */
    private Row findHeaderRow(Sheet sheet, DataFormatter formatter, FormulaEvaluator evaluator) {
        for (int rowIndex = sheet.getFirstRowNum(); rowIndex <= sheet.getLastRowNum(); rowIndex++) {
            Row row = sheet.getRow(rowIndex);
            if (row == null) {
                continue;
            }
            int last = row.getLastCellNum();
            for (int col = 0; col < last; col++) {
                if (!cellText(row, col, formatter, evaluator).isBlank()) {
                    return row;
                }
            }
        }
        return null;
    }

    private String cellText(Row row, int col, DataFormatter formatter, FormulaEvaluator evaluator) {
        Cell cell = row.getCell(col, Row.MissingCellPolicy.RETURN_BLANK_AS_NULL);
        if (cell == null) {
            return "";
        }
        // DataFormatter 按单元格显示格式取值（日期、数字不会变成一串小数），公式用 evaluator 求值
        String value = formatter.formatCellValue(cell, evaluator);
        return value == null ? "" : value.trim();
    }
}
