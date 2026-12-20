package com.enterprise.ai.runtime.sandbox;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.*;
import java.io.*;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.zip.*;

public final class OfficeReportRenderer {
    private static final int MAX_ROWS = 10_000, MAX_COLUMNS = 100, MAX_CELL_CHARS = 32_000, MAX_DOCUMENT_BYTES = 4 * 1024 * 1024;
    private static final String XML_HEADER = "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>";
    private OfficeReportRenderer() {}

    public static SkillSandboxExecutor.WorkspaceFile render(ObjectMapper mapper, String name, Object source) {
        if (mapper == null || name == null || name.isBlank() || source == null) throw new IllegalArgumentException("Mapper, file name, and source are required");
        String fileName = name.trim();
        for (int idx = 0; idx < fileName.length(); idx++) if (Character.isISOControl(fileName.charAt(idx))) throw new IllegalArgumentException("File name contains invalid control characters");
        String baseName = fileName.substring(Math.max(fileName.lastIndexOf('/'), fileName.lastIndexOf('\\')) + 1);
        int dotIdx = baseName.lastIndexOf('.');
        if (dotIdx <= 0 || dotIdx == baseName.length() - 1) throw new IllegalArgumentException("File name must include a valid extension");
        String extension = baseName.substring(dotIdx + 1).toLowerCase(Locale.ROOT);
        byte[] documentBytes = switch (extension) {
            case "txt" -> encodeUtf8(source instanceof CharSequence seq ? validateText(seq.toString()) : toValidJson(mapper, source));
            case "json" -> encodeUtf8(toValidJson(mapper, source));
            case "csv" -> renderCsv(mapper, source);
            case "xlsx" -> renderXlsx(mapper, source);
            case "docx" -> renderDocx(source instanceof CharSequence seq ? validateText(seq.toString()) : toValidJson(mapper, source));
            default -> throw new IllegalArgumentException("Unsupported report format: " + extension);
        };
        if (documentBytes.length > MAX_DOCUMENT_BYTES) throw new IllegalArgumentException("Document exceeds 4MiB limit");
        return OfficeFiles.upload(fileName, Base64.getEncoder().encodeToString(documentBytes));
    }
    private static String toValidJson(ObjectMapper mapper, Object source) {
        try {
            boolean fromText = source instanceof CharSequence;
            String jsonText = fromText ? source.toString() : mapper.writerWithDefaultPrettyPrinter().writeValueAsString(source);
            try (JsonParser parser = mapper.getFactory().createParser(jsonText)) {
                JsonNode tree = mapper.readTree(parser);
                if (tree == null || tree.isMissingNode() || parser.nextToken() != null) throw new IllegalArgumentException("Invalid JSON content");
                validateNode(tree);
                if (fromText) jsonText = mapper.writerWithDefaultPrettyPrinter().writeValueAsString(tree);
            }
            return validateText(jsonText);
        } catch (IllegalArgumentException ex) { throw ex;
        } catch (Exception ex) { throw new IllegalArgumentException("Failed to render valid JSON", ex); }
    }
    private static byte[] renderCsv(ObjectMapper mapper, Object source) {
        List<Map<?, ?>> rows = new ArrayList<>();
        List<String> columns = extractTable(mapper, source, rows);
        StringBuilder csv = new StringBuilder().append('\uFEFF');
        for (int colIdx = 0; colIdx < columns.size(); colIdx++) csv.append(colIdx > 0 ? "," : "").append(csvCell(columns.get(colIdx), false));
        if (!columns.isEmpty()) csv.append('\n');
        for (Map<?, ?> rowMap : rows) {
            for (int colIdx = 0; colIdx < columns.size(); colIdx++) {
                if (colIdx > 0) csv.append(',');
                Object val = rowMap.get(columns.get(colIdx));
                if (val != null) csv.append(csvCell(cellText(mapper, val), val instanceof Number));
            }
            if (csv.append('\n').length() > MAX_DOCUMENT_BYTES) throw new IllegalArgumentException("Document exceeds 4MiB limit");
        }
        return encodeUtf8(csv.toString());
    }
    private static byte[] renderXlsx(ObjectMapper mapper, Object source) {
        List<Map<?, ?>> rows = new ArrayList<>();
        List<String> columns = extractTable(mapper, source, rows);
        StringBuilder sheet = new StringBuilder(XML_HEADER).append("<worksheet xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\"><sheetData>");
        long contentBytes = 0;
        if (!columns.isEmpty()) {
            String[] colRefs = new String[columns.size()];
            sheet.append("<row r=\"1\">");
            for (int colIdx = 0; colIdx < columns.size(); colIdx++) {
                colRefs[colIdx] = columnLetters(colIdx);
                contentBytes += encodeUtf8(columns.get(colIdx)).length;
                sheet.append("<c r=\"").append(colRefs[colIdx]).append("1\" t=\"inlineStr\"><is>").append(xmlText("t", columns.get(colIdx))).append("</is></c>");
            }
            if (contentBytes > MAX_DOCUMENT_BYTES) throw new IllegalArgumentException("Document exceeds 4MiB limit");
            sheet.append("</row>");
            for (int rowIdx = 0; rowIdx < rows.size(); rowIdx++) {
                sheet.append("<row r=\"").append(rowIdx + 2).append("\">");
                for (int colIdx = 0; colIdx < columns.size(); colIdx++) {
                    Object val = rows.get(rowIdx).get(columns.get(colIdx));
                    if (val == null) continue;
                    String raw = cellText(mapper, val);
                    if ((contentBytes += encodeUtf8(raw).length) > MAX_DOCUMENT_BYTES) throw new IllegalArgumentException("Document exceeds 4MiB limit");
                    sheet.append("<c r=\"").append(colRefs[colIdx]).append(rowIdx + 2).append(val instanceof Number ? "\" t=\"n\"><v>" + raw + "</v></c>" : "\" t=\"inlineStr\"><is>" + xmlText("t", raw) + "</is></c>");
                }
                sheet.append("</row>");
            }
        }
        sheet.append("</sheetData></worksheet>");
        return buildZip("[Content_Types].xml", XML_HEADER + "<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\"><Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/><Default Extension=\"xml\" ContentType=\"application/xml\"/><Override PartName=\"/xl/workbook.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml\"/><Override PartName=\"/xl/worksheets/sheet1.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml\"/><Override PartName=\"/xl/styles.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.styles+xml\"/></Types>",
                "_rels/.rels", XML_HEADER + "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\"><Relationship Id=\"rId1\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument\" Target=\"xl/workbook.xml\"/></Relationships>",
                "xl/workbook.xml", XML_HEADER + "<workbook xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\" xmlns:r=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships\"><sheets><sheet name=\"Report\" sheetId=\"1\" r:id=\"rId1\"/></sheets></workbook>",
                "xl/_rels/workbook.xml.rels", XML_HEADER + "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\"><Relationship Id=\"rId1\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet\" Target=\"worksheets/sheet1.xml\"/><Relationship Id=\"rId2\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles\" Target=\"styles.xml\"/></Relationships>",
                "xl/styles.xml", XML_HEADER + "<styleSheet xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\"><fonts count=\"1\"><font><sz val=\"11\"/><name val=\"Calibri\"/></font></fonts><fills count=\"2\"><fill><patternFill patternType=\"none\"/></fill><fill><patternFill patternType=\"gray125\"/></fill></fills><borders count=\"1\"><border><left/><right/><top/><bottom/><diagonal/></border></borders><cellStyleXfs count=\"1\"><xf numFmtId=\"0\" fontId=\"0\" fillId=\"0\" borderId=\"0\"/></cellStyleXfs><cellXfs count=\"1\"><xf numFmtId=\"0\" fontId=\"0\" fillId=\"0\" borderId=\"0\" xfId=\"0\"/></cellXfs></styleSheet>",
                "xl/worksheets/sheet1.xml", sheet.toString());
    }
    private static byte[] renderDocx(String text) {
        encodeUtf8(text);
        StringBuilder doc = new StringBuilder(XML_HEADER).append("<w:document xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\"><w:body>");
        for (String line : text.split("\\r\\n|\\r|\\n", -1)) doc.append(line.isEmpty() ? "<w:p/>" : "<w:p><w:r>" + xmlText("w:t", line) + "</w:r></w:p>");
        doc.append("<w:sectPr/></w:body></w:document>");
        return buildZip("[Content_Types].xml", XML_HEADER + "<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\"><Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/><Default Extension=\"xml\" ContentType=\"application/xml\"/><Override PartName=\"/word/document.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml\"/></Types>",
                "_rels/.rels", XML_HEADER + "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\"><Relationship Id=\"rId1\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument\" Target=\"word/document.xml\"/></Relationships>",
                "word/document.xml", doc.toString());
    }
    private static List<String> extractTable(ObjectMapper mapper, Object source, List<Map<?, ?>> rows) {
        if (!(source instanceof List<?> rawList) || rawList.size() > MAX_ROWS) throw new IllegalArgumentException("Expected List<Map<String,Object>> up to " + MAX_ROWS + " rows");
        LinkedHashSet<String> columns = new LinkedHashSet<>();
        for (Object item : rawList) {
            if (!(item instanceof Map<?, ?> rowMap)) throw new IllegalArgumentException("Each row must be a Map<String,Object>");
            rows.add(rowMap);
            for (Object rawKey : rowMap.keySet()) {
                if (!(rawKey instanceof String colName) || colName.isBlank()) throw new IllegalArgumentException("Column names must be non-blank Strings");
                cellText(mapper, colName);
                if (columns.add(colName) && columns.size() > MAX_COLUMNS) throw new IllegalArgumentException("Column count exceeds maximum of " + MAX_COLUMNS);
            }
        }
        if (!rows.isEmpty() && columns.isEmpty()) throw new IllegalArgumentException("Tabular rows must define at least one column");
        return new ArrayList<>(columns);
    }
    private static String cellText(ObjectMapper mapper, Object val) {
        String text;
        if (val instanceof Number num) {
            if ((num instanceof Double dbl && !Double.isFinite(dbl)) || (num instanceof Float flt && !Float.isFinite(flt))) throw new IllegalArgumentException("Numeric cell must be finite");
            text = (num instanceof BigDecimal dec) ? dec.toPlainString() : num.toString();
        } else if (val instanceof CharSequence || val instanceof Boolean) text = val.toString();
        else try {
            JsonNode node = mapper.valueToTree(val);
            validateNode(node);
            text = node.isTextual() ? node.textValue() : mapper.writeValueAsString(node);
        } catch (IllegalArgumentException ex) { throw ex; } catch (Exception ex) { throw new IllegalArgumentException("Unsupported cell value", ex); }
        if (text.length() > MAX_CELL_CHARS) throw new IllegalArgumentException("Cell exceeds " + MAX_CELL_CHARS + " characters");
        return validateText(text);
    }
    private static String csvCell(String cell, boolean formulaSafe) {
        String trimmed = cell.stripLeading();
        String val = (!formulaSafe && !cell.isEmpty() && ("=+-@\t\r".indexOf(cell.charAt(0)) >= 0 || (!trimmed.isEmpty() && "=+-@".indexOf(trimmed.charAt(0)) >= 0))) ? "'" + cell : cell;
        return (val.indexOf(',') >= 0 || val.indexOf('"') >= 0 || val.indexOf('\n') >= 0 || val.indexOf('\r') >= 0) ? "\"" + val.replace("\"", "\"\"") + "\"" : val;
    }
    private static String xmlText(String tag, String val) {
        boolean preserve = !val.isEmpty() && (Character.isWhitespace(val.charAt(0)) || Character.isWhitespace(val.charAt(val.length() - 1)) || val.indexOf('\t') >= 0 || val.indexOf('\n') >= 0 || val.indexOf('\r') >= 0 || val.contains("  "));
        String escaped = val.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&apos;");
        return "<" + tag + (preserve ? " xml:space=\"preserve\">" : ">") + escaped + "</" + tag + ">";
    }
    private static String columnLetters(int colIndex) {
        StringBuilder letters = new StringBuilder(3);
        for (int cur = colIndex; cur >= 0; cur = (cur / 26) - 1) letters.insert(0, (char) ('A' + (cur % 26)));
        return letters.toString();
    }
    private static byte[] buildZip(String... entries) {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(buffer, StandardCharsets.UTF_8)) {
            for (int idx = 0; idx < entries.length; idx += 2) {
                zip.putNextEntry(new ZipEntry(entries[idx]));
                zip.write(entries[idx + 1].getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
                if (buffer.size() > MAX_DOCUMENT_BYTES) throw new IllegalArgumentException("Document exceeds 4MiB limit");
            }
        } catch (IOException ex) { throw new IllegalArgumentException("Failed to build Office XML package", ex); }
        return buffer.toByteArray();
    }
    private static byte[] encodeUtf8(String text) {
        byte[] bytes = text.length() <= MAX_DOCUMENT_BYTES ? text.getBytes(StandardCharsets.UTF_8) : null;
        if (bytes == null || bytes.length > MAX_DOCUMENT_BYTES) throw new IllegalArgumentException("Document exceeds 4MiB limit");
        return bytes;
    }
    private static void validateNode(JsonNode node) {
        if (node.isTextual()) validateText(node.textValue());
        else if ((node.isFloat() || node.isDouble()) && !Double.isFinite(node.doubleValue())) throw new IllegalArgumentException("Non-finite number in JSON");
        else if (node.isArray()) for (JsonNode item : node) validateNode(item);
        else if (node.isObject()) for (var names = node.fieldNames(); names.hasNext(); ) { String key = validateText(names.next()); validateNode(node.get(key)); }
    }
    private static String validateText(String val) {
        for (int off = 0; off < val.length(); ) {
            int cp = val.codePointAt(off);
            if (!(cp == '\t' || cp == '\n' || cp == '\r' || (cp >= 0x20 && cp <= 0x7E) || (cp >= 0xA0 && cp <= 0xD7FF) || (cp >= 0xE000 && cp <= 0xFFFD) || (cp >= 0x10000 && cp <= 0x10FFFF))) throw new IllegalArgumentException("Invalid control character in content");
            off += Character.charCount(cp);
        }
        return val;
    }
}
