package com.enterprise.ai.runtime.sandbox;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.Collections;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class OfficeReportRendererTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    void rendersTextJsonAndCsvFormats() throws Exception {
        SkillSandboxExecutor.WorkspaceFile textFile = OfficeReportRenderer.render(MAPPER, "notes.TXT", "Alpha\tOne\nBeta");
        assertThat(textFile.name()).isEqualToIgnoringCase("notes.TXT");
        assertThat(new String(verifyAndDecode(textFile), StandardCharsets.UTF_8)).isEqualTo("Alpha\tOne\nBeta");
        assertThat(MAPPER.readTree(verifyAndDecode(OfficeReportRenderer.render(MAPPER, "summary.txt", Map.of("team", "ReachAI"))))).isEqualTo(MAPPER.createObjectNode().put("team", "ReachAI"));
        assertThat(MAPPER.readTree(verifyAndDecode(OfficeReportRenderer.render(MAPPER, "result.JSON", Map.of("count", 2, "active", true))))).isEqualTo(MAPPER.createObjectNode().put("count", 2).put("active", true));
        byte[] csvBytes = verifyAndDecode(OfficeReportRenderer.render(MAPPER, "export.CSV",
                List.of(orderedRow("label", "a, \"b\"", "formula", "=1+1"), orderedRow("formula", "@SUM(A1)", "extra", "ok"))));
        assertThat(csvBytes).startsWith((byte) 0xEF, (byte) 0xBB, (byte) 0xBF);
        String csvText = new String(csvBytes, StandardCharsets.UTF_8);
        assertThat(csvText).startsWith("\uFEFF").contains("\"a, \"\"b\"\"\"").containsPattern("['\\t ]=1\\+1").containsPattern("['\\t ]@SUM\\(A1\\)")
                .doesNotContainPattern("(?m)(^|,)\"?=1\\+1").doesNotContainPattern("(?m)(^|,)\"?@SUM\\(A1\\)");
        assertThat(List.of(csvText.indexOf("label"), csvText.indexOf("formula"), csvText.indexOf("extra"))).doesNotContain(-1).isSorted();
    }

    @Test
    void rendersExcelAndWordOoxmlWithEscapingAndNumericCells() throws Exception {
        List<Map<String, Object>> xlsxRows = List.of(orderedRow("title", "R&D <1> \"quote\"", "amount", 42.5),
                orderedRow("amount", 99L, "note", "A & B"), orderedRow("count", 7, "note", "done"));
        Map<String, String> xlsxEntries = readOoxmlEntries(OfficeReportRenderer.render(MAPPER, "Report.XLSX", xlsxRows));
        assertThat(xlsxEntries).containsKeys("[Content_Types].xml", "_rels/.rels", "xl/workbook.xml", "xl/worksheets/sheet1.xml");
        String sheetXml = xlsxEntries.get("xl/worksheets/sheet1.xml");
        assertThat(sheetXml).contains("t=\"inlineStr\"", "<is>", "R&amp;D &lt;1&gt;", "A &amp; B", "<v>42.5</v>", "<v>99</v>", "<v>7</v>")
                .doesNotContain("R&D <1>", "A & B", ">42.5</t>", ">99</t>", ">7</t>");
        assertThat(List.of(sheetXml.indexOf("title"), sheetXml.indexOf("amount"), sheetXml.indexOf("note"), sheetXml.indexOf("count"))).doesNotContain(-1).isSorted();
        Map<String, String> textDocx = readOoxmlEntries(OfficeReportRenderer.render(MAPPER, "Brief.DOCX", "Head & <Sub>\nNext"));
        assertThat(textDocx).containsKeys("[Content_Types].xml", "_rels/.rels", "word/document.xml");
        assertThat(textDocx.get("word/document.xml")).contains("<w:document", "<w:body", "Head &amp; &lt;Sub&gt;", "Next").doesNotContain("Head & <Sub>");
        Map<String, String> structuredDocx = readOoxmlEntries(OfficeReportRenderer.render(MAPPER, "meta.docx", Map.of("owner", "Ops & <QA>", "items", List.of(3))));
        assertThat(structuredDocx.get("word/document.xml")).contains("owner", "Ops &amp; &lt;QA&gt;", "3").doesNotContain("Ops & <QA>");
    }

    @Test
    void rejectsInvalidInputsLimitsAndControlCharacters() {
        Map<String, Object> wideRow = new LinkedHashMap<>();
        for (int index = 0; index <= 100; index++) wideRow.put("col" + index, index);
        Map.<String, Object>ofEntries(
                Map.entry("unsupported.pdf", "content"), Map.entry("blank", "content"), Map.entry("invalid.csv", Map.of("col", "value")),
                Map.entry("invalid.xlsx", "not-a-list"), Map.entry("invalid-row.csv", List.of("not-a-map")), Map.entry("cols.xlsx", List.of(wideRow)),
                Map.entry("rows.csv", Collections.nCopies(10_001, Map.of("col", "val"))), Map.entry("cell.xlsx", List.of(Map.of("col", "x".repeat(32_001)))),
                Map.entry("large.txt", "x".repeat(4 * 1024 * 1024 + 1)), Map.entry("ctrl.docx", "bad\u0000char"), Map.entry("ctrl.xlsx", List.of(Map.of("col", "bad\u0007char")))
        ).forEach((fileName, source) -> assertThatThrownBy(() -> OfficeReportRenderer.render(MAPPER, fileName, source)).isInstanceOf(IllegalArgumentException.class));
    }

    private static Map<String, Object> orderedRow(String firstKey, Object firstValue, String secondKey, Object secondValue) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put(firstKey, firstValue);
        row.put(secondKey, secondValue);
        return row;
    }

    private static byte[] verifyAndDecode(SkillSandboxExecutor.WorkspaceFile workspaceFile) throws Exception {
        byte[] decodedBytes = Base64.getDecoder().decode(workspaceFile.contentBase64());
        assertThat(workspaceFile.sha256()).isEqualToIgnoringCase(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(decodedBytes)));
        return decodedBytes;
    }

    private static Map<String, String> readOoxmlEntries(SkillSandboxExecutor.WorkspaceFile workspaceFile) throws Exception {
        DocumentBuilderFactory xmlFactory = DocumentBuilderFactory.newInstance();
        xmlFactory.setNamespaceAware(true);
        Map<String, String> entries = new LinkedHashMap<>();
        try (ZipInputStream zipStream = new ZipInputStream(new ByteArrayInputStream(verifyAndDecode(workspaceFile)), StandardCharsets.UTF_8)) {
            for (ZipEntry zipEntry = zipStream.getNextEntry(); zipEntry != null; zipEntry = zipStream.getNextEntry()) {
                if (zipEntry.isDirectory()) continue;
                byte[] entryBytes = zipStream.readAllBytes();
                if (zipEntry.getName().endsWith(".xml") || zipEntry.getName().endsWith(".rels")) xmlFactory.newDocumentBuilder().parse(new ByteArrayInputStream(entryBytes));
                entries.put(zipEntry.getName(), new String(entryBytes, StandardCharsets.UTF_8));
            }
        }
        return entries;
    }
}
