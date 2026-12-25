package io.staffos.dashboard;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.jspecify.annotations.Nullable;

/**
 * Writes a minimal Excel workbook (SpreadsheetML) without a library: one worksheet per sheet,
 * strings as inline strings, numbers as numeric cells. Enough for Excel, WPS, LibreOffice and
 * Numbers to open; no styles or formulas.
 */
public final class XlsxWriter {
    /** Excel's limit on a sheet name. */
    public static final int MAX_NAME = 31;

    private static final String MAIN = "http://schemas.openxmlformats.org/spreadsheetml/2006/main";
    private static final String REL =
            "http://schemas.openxmlformats.org/officeDocument/2006/relationships";
    private static final String PKG =
            "http://schemas.openxmlformats.org/package/2006/relationships";
    private static final String HEADER =
            "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>\n";

    private XlsxWriter() {}

    /**
     * One worksheet.
     *
     * @param name the name wanted; cleaned and made unique when written
     * @param rows rows of cells: {@link Number} becomes a numeric cell, null an empty one, anything
     *     else its text
     */
    public record Sheet(String name, List<List<@Nullable Object>> rows) {
        public Sheet {
            rows = List.copyOf(rows);
        }
    }

    /** The workbook's bytes. */
    public static byte[] write(List<Sheet> sheets) {
        if (sheets.isEmpty()) {
            throw new IllegalArgumentException("a workbook needs at least one sheet");
        }
        List<String> names = names(sheets.stream().map(Sheet::name).toList());
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(bytes, StandardCharsets.UTF_8)) {
            put(zip, "[Content_Types].xml", contentTypes(sheets.size()));
            put(
                    zip,
                    "_rels/.rels",
                    HEADER
                            + "<Relationships xmlns=\""
                            + PKG
                            + "\"><Relationship Id=\"rId1\" Type=\""
                            + REL
                            + "/officeDocument\" Target=\"xl/workbook.xml\"/></Relationships>");
            put(zip, "xl/workbook.xml", workbook(names));
            put(zip, "xl/_rels/workbook.xml.rels", workbookRels(sheets.size()));
            for (int i = 0; i < sheets.size(); i++) {
                put(zip, "xl/worksheets/sheet" + (i + 1) + ".xml", sheet(sheets.get(i).rows()));
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return bytes.toByteArray();
    }

    /**
     * Sheet names Excel accepts: without {@code [ ] : * ? / \}, at most 31 characters, not blank,
     * unique ignoring case (a repeated name gets " (2)", " (3)" …).
     */
    public static List<String> names(List<String> wanted) {
        Set<String> taken = new HashSet<>();
        List<String> out = new ArrayList<>();
        for (String w : wanted) {
            String base = w.replaceAll("[\\[\\]:*?/\\\\]", " ").strip();
            while (base.startsWith("'")) {
                base = base.substring(1);
            }
            while (base.endsWith("'")) {
                base = base.substring(0, base.length() - 1);
            }
            base = base.strip();
            if (base.isEmpty() || base.equalsIgnoreCase("History")) {
                base = "Sheet" + (out.size() + 1);
            }
            base = cut(base, MAX_NAME);
            String name = base;
            for (int n = 2; taken.contains(name.toLowerCase(Locale.ROOT)); n++) {
                String suffix = " (" + n + ")";
                name = cut(base, MAX_NAME - suffix.length()) + suffix;
            }
            taken.add(name.toLowerCase(Locale.ROOT));
            out.add(name);
        }
        return out;
    }

    /** The column letters of a zero-based index: 0 → A, 25 → Z, 26 → AA. */
    static String column(int index) {
        StringBuilder sb = new StringBuilder();
        for (int n = index + 1; n > 0; n = (n - 1) / 26) {
            sb.insert(0, (char) ('A' + (n - 1) % 26));
        }
        return sb.toString();
    }

    private static String cut(String s, int max) {
        return s.codePointCount(0, s.length()) <= max
                ? s
                : s.substring(0, s.offsetByCodePoints(0, max)).strip();
    }

    private static String contentTypes(int count) {
        StringBuilder sb = new StringBuilder(HEADER);
        sb.append("<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\">")
                .append("<Default Extension=\"rels\" ContentType=\"")
                .append("application/vnd.openxmlformats-package.relationships+xml\"/>")
                .append("<Default Extension=\"xml\" ContentType=\"application/xml\"/>")
                .append("<Override PartName=\"/xl/workbook.xml\" ContentType=\"")
                .append(
                        "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml\"/>");
        for (int i = 1; i <= count; i++) {
            sb.append("<Override PartName=\"/xl/worksheets/sheet")
                    .append(i)
                    .append(".xml\" ContentType=\"")
                    .append(
                            "application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml\"/>");
        }
        return sb.append("</Types>").toString();
    }

    private static String workbook(List<String> names) {
        StringBuilder sb = new StringBuilder(HEADER);
        sb.append("<workbook xmlns=\"")
                .append(MAIN)
                .append("\" xmlns:r=\"")
                .append(REL)
                .append("\">");
        sb.append("<sheets>");
        for (int i = 0; i < names.size(); i++) {
            sb.append("<sheet name=\"")
                    .append(escape(names.get(i)))
                    .append("\" sheetId=\"")
                    .append(i + 1)
                    .append("\" r:id=\"rId")
                    .append(i + 1)
                    .append("\"/>");
        }
        return sb.append("</sheets></workbook>").toString();
    }

    private static String workbookRels(int count) {
        StringBuilder sb = new StringBuilder(HEADER);
        sb.append("<Relationships xmlns=\"").append(PKG).append("\">");
        for (int i = 1; i <= count; i++) {
            sb.append("<Relationship Id=\"rId")
                    .append(i)
                    .append("\" Type=\"")
                    .append(REL)
                    .append("/worksheet\" Target=\"worksheets/sheet")
                    .append(i)
                    .append(".xml\"/>");
        }
        return sb.append("</Relationships>").toString();
    }

    private static String sheet(List<List<@Nullable Object>> rows) {
        int widest = rows.stream().mapToInt(List::size).max().orElse(0);
        StringBuilder sb = new StringBuilder(HEADER);
        sb.append("<worksheet xmlns=\"").append(MAIN).append("\">");
        if (widest > 0) {
            sb.append("<cols><col min=\"1\" max=\"")
                    .append(widest)
                    .append("\" width=\"18\" customWidth=\"1\"/></cols>");
        }
        sb.append("<sheetData>");
        for (int r = 0; r < rows.size(); r++) {
            sb.append("<row r=\"").append(r + 1).append("\">");
            List<@Nullable Object> row = rows.get(r);
            for (int c = 0; c < row.size(); c++) {
                cell(sb, column(c) + (r + 1), row.get(c));
            }
            sb.append("</row>");
        }
        return sb.append("</sheetData></worksheet>").toString();
    }

    private static void cell(StringBuilder sb, String ref, @Nullable Object value) {
        if (value == null) {
            return;
        }
        String number = number(value);
        if (number != null) {
            sb.append("<c r=\"").append(ref).append("\"><v>").append(number).append("</v></c>");
            return;
        }
        sb.append("<c r=\"")
                .append(ref)
                .append("\" t=\"inlineStr\"><is><t xml:space=\"preserve\">")
                .append(escape(String.valueOf(value)))
                .append("</t></is></c>");
    }

    private static @Nullable String number(Object value) {
        if (value instanceof BigDecimal d) {
            return d.toPlainString();
        }
        if (value instanceof Double d) {
            return d.isNaN() || d.isInfinite() ? null : BigDecimal.valueOf(d).toPlainString();
        }
        if (value instanceof Float f) {
            return f.isNaN() || f.isInfinite()
                    ? null
                    : new BigDecimal(f.toString()).toPlainString();
        }
        if (value instanceof Number n) {
            return n.toString();
        }
        return null;
    }

    /** XML text with the five entities escaped and characters XML 1.0 forbids dropped. */
    static String escape(String s) {
        StringBuilder sb = new StringBuilder(s.length());
        s.codePoints()
                .forEach(cp -> {
                    switch (cp) {
                        case '&' -> sb.append("&amp;");
                        case '<' -> sb.append("&lt;");
                        case '>' -> sb.append("&gt;");
                        case '"' -> sb.append("&quot;");
                        case '\'' -> sb.append("&apos;");
                        default -> {
                            boolean allowed =
                                    cp == 0x9
                                            || cp == 0xA
                                            || cp == 0xD
                                            || (cp >= 0x20 && cp <= 0xD7FF)
                                            || (cp >= 0xE000 && cp <= 0xFFFD)
                                            || cp >= 0x10000;
                            if (allowed) {
                                sb.appendCodePoint(cp);
                            }
                        }
                    }
                });
        return sb.toString();
    }

    private static void put(ZipOutputStream zip, String name, String content) throws IOException {
        zip.putNextEntry(new ZipEntry(name));
        zip.write(content.getBytes(StandardCharsets.UTF_8));
        zip.closeEntry();
    }
}
