package io.staffos.dashboard;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.math.BigDecimal;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

class XlsxWriterTest {

    @Test
    void sheetNamesAreCleanedShortenedAndUnique() {
        assertThat(
                        XlsxWriter.names(
                                List.of(
                                        "说明",
                                        "GMV [周]/环比?",
                                        "",
                                        "history",
                                        "'引号'",
                                        "一二三四五六七八九十一二三四五六七八九十一二三四五六七八九十一二",
                                        "一二三四五六七八九十一二三四五六七八九十一二三四五六七八九十一二",
                                        "说明")))
                .containsExactly(
                        "说明",
                        "GMV  周  环比",
                        "Sheet3",
                        "Sheet4",
                        "引号",
                        "一二三四五六七八九十一二三四五六七八九十一二三四五六七八九十一",
                        "一二三四五六七八九十一二三四五六七八九十一二三四五六七 (2)",
                        "说明 (2)");
    }

    @Test
    void columnLetters() {
        assertThat(XlsxWriter.column(0)).isEqualTo("A");
        assertThat(XlsxWriter.column(25)).isEqualTo("Z");
        assertThat(XlsxWriter.column(26)).isEqualTo("AA");
        assertThat(XlsxWriter.column(701)).isEqualTo("ZZ");
        assertThat(XlsxWriter.column(702)).isEqualTo("AAA");
    }

    @Test
    void textIsEscapedAndForbiddenCharactersDropped() {
        assertThat(XlsxWriter.escape("a<b>&\"c'\u0001d\t😀"))
                .isEqualTo("a&lt;b&gt;&amp;&quot;c&apos;d\t😀");
    }

    @Test
    void cellsKeepNumbersAsNumbers() throws IOException {
        byte[] bytes =
                XlsxWriter.write(
                        List.of(
                                new XlsxWriter.Sheet(
                                        "数据",
                                        List.of(
                                                row("大区", "GMV"),
                                                row("华东", new BigDecimal("1234.50")),
                                                row("华南", 12L),
                                                row("华北", 0.25d),
                                                row(null, Double.NaN),
                                                row("合计", 1.5f),
                                                row("x", Float.POSITIVE_INFINITY),
                                                row()))));
        Map<String, String> zip = DashboardEnhancementsTest.unzip(bytes);
        String sheet = zip.get("xl/worksheets/sheet1.xml");
        assertThat(sheet)
                .contains("<c r=\"B2\"><v>1234.50</v></c>")
                .contains("<c r=\"B3\"><v>12</v></c>")
                .contains("<c r=\"B4\"><v>0.25</v></c>")
                .contains(
                        "<c r=\"B5\" t=\"inlineStr\"><is><t"
                                + " xml:space=\"preserve\">NaN</t></is></c>")
                .contains("<c r=\"B6\"><v>1.5</v></c>")
                .contains(
                        "<c r=\"B7\" t=\"inlineStr\"><is><t"
                                + " xml:space=\"preserve\">Infinity</t></is></c>")
                .doesNotContain("r=\"A5\"")
                .contains("<row r=\"8\"></row>")
                .contains("<col min=\"1\" max=\"2\"");
        assertThat(zip.get("[Content_Types].xml")).contains("/xl/worksheets/sheet1.xml");
    }

    private static List<@Nullable Object> row(@Nullable Object... cells) {
        return Arrays.asList(cells);
    }

    @Test
    void aWorkbookNeedsASheet() {
        assertThatThrownBy(() -> XlsxWriter.write(List.of()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(XlsxWriter.write(List.of(new XlsxWriter.Sheet("空", List.of())))).isNotEmpty();
    }
}
