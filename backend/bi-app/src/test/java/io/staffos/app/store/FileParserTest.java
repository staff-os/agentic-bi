package io.staffos.app.store;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.staffos.common.BiException;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.function.Consumer;
import org.apache.poi.ss.usermodel.SheetVisibility;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;

class FileParserTest {
    private static final String CSV = "日期,设备,流量\n2026-12-10,路由器,23";

    private static MockMultipartFile csv(byte[] data) {
        return new MockMultipartFile("file", "data.csv", "text/csv", data);
    }

    private static MockMultipartFile book(Consumer<XSSFWorkbook> fill) throws IOException {
        try (var book = new XSSFWorkbook();
                var out = new ByteArrayOutputStream()) {
            fill.accept(book);
            book.write(out);
            return new MockMultipartFile(
                    "file", "data.xlsx", "application/octet-stream", out.toByteArray());
        }
    }

    @Test
    void readsUtf8AndChineseEncodings() {
        var plain = FileSources.parse(csv(CSV.getBytes(StandardCharsets.UTF_8)));
        assertThat(plain.labels()).containsExactly("日期", "设备", "流量");
        assertThat(FileSources.parse(csv(("\uFEFF" + CSV).getBytes(StandardCharsets.UTF_8))))
                .isEqualTo(plain);
        assertThat(FileSources.parse(csv(CSV.getBytes(Charset.forName("GBK"))))).isEqualTo(plain);
        assertThat(FileSources.parse(csv(("设备\n㐂").getBytes(Charset.forName("GB18030")))).rows())
                .hasSize(1);
        assertThatThrownBy(() -> FileSources.parse(csv(new byte[] {'a', '\n', (byte) 0xff, '\n'})))
                .isInstanceOf(BiException.class)
                .hasMessageContaining("无法识别文件编码");
    }

    @Test
    void listsVisibleSheetsAndReadsTheChosenOne() throws Exception {
        var file =
                book(b -> {
                    b.createSheet("说明").createRow(0).createCell(0).setCellValue("仅供参考");
                    var data = b.createSheet("明细");
                    data.createRow(0).createCell(0).setCellValue("设备");
                    data.createRow(1).createCell(0).setCellValue("交换机");
                    b.createSheet("空表");
                    b.createSheet("隐藏").createRow(0).createCell(0).setCellValue("x");
                    b.setSheetVisibility(3, SheetVisibility.HIDDEN);
                });
        assertThat(FileParser.sheets(file))
                .containsExactly(
                        new FileParser.SheetOption("说明", 1), new FileParser.SheetOption("明细", 2));
        assertThat(FileParser.sheets(csv(CSV.getBytes(StandardCharsets.UTF_8)))).isEmpty();
        assertThat(FileSources.parse(file, "明细").rows().getFirst()).containsExactly("交换机");
        assertThatThrownBy(() -> FileSources.parse(file, "不存在")).hasMessageContaining("没有工作表「不存在」");
        var single =
                book(b -> {
                    var s = b.createSheet("改名后");
                    s.createRow(0).createCell(0).setCellValue("设备");
                    s.createRow(1).createCell(0).setCellValue("路由器");
                });
        assertThat(FileSources.parse(single, "原名").rows()).hasSize(1);
    }

    @Test
    void readsSavedFormulaResults() throws Exception {
        var file =
                book(b -> {
                    var s = b.createSheet();
                    var head = s.createRow(0);
                    var row = s.createRow(1);
                    var labels = new String[] {"合计", "名称", "日期", "达标", "时间"};
                    var formulas =
                            new String[] {
                                "0.1+0.2",
                                "\"交换\"&\"机\"",
                                "DATE(2026,12,10)",
                                "1=1",
                                "DATE(2026,12,10)+TIME(10,30,0)"
                            };
                    for (int i = 0; i < labels.length; i++) {
                        head.createCell(i).setCellValue(labels[i]);
                        row.createCell(i).setCellFormula(formulas[i]);
                    }
                    var date = b.createCellStyle();
                    date.setDataFormat(b.createDataFormat().getFormat("yyyy-mm-dd"));
                    row.getCell(2).setCellStyle(date);
                    row.getCell(4).setCellStyle(date);
                    b.getCreationHelper().createFormulaEvaluator().evaluateAll();
                });
        assertThat(FileSources.parse(file).rows().getFirst())
                .containsExactly(
                        "0.3",
                        "交换机",
                        LocalDate.of(2026, 12, 10).toString(),
                        "TRUE",
                        "2026-12-10 10:30:00");
    }

    @Test
    void emptyNumericFormulaCacheIsNotZeroButSavedZeroAndEmptyTextAreValid() throws Exception {
        var empty =
                book(b -> {
                    var s = b.createSheet();
                    s.createRow(0).createCell(0).setCellValue("销售额");
                    var cell = s.createRow(1).createCell(0);
                    cell.setCellFormula("10+20");
                    cell.getCTCell().setV("");
                });
        assertThatThrownBy(() -> FileSources.questionSheet(empty, ""))
                .isInstanceOf(BiException.class)
                .hasMessageContaining("A2")
                .hasMessageContaining("没有保存计算结果");
        var saved =
                book(b -> {
                    var s = b.createSheet();
                    var head = s.createRow(0);
                    head.createCell(0).setCellValue("销售额");
                    head.createCell(1).setCellValue("备注");
                    var row = s.createRow(1);
                    row.createCell(0).setCellFormula("10-10");
                    row.createCell(1).setCellFormula("IF(1=1,\"\",\"有值\")");
                    b.getCreationHelper().createFormulaEvaluator().evaluateAll();
                });
        assertThat(FileSources.parse(saved).rows().getFirst()).containsExactly("0", "");
    }

    @Test
    void namesTheCellThatCannotBeRead() throws Exception {
        var unsaved =
                book(b -> {
                    var s = b.createSheet();
                    s.createRow(0).createCell(0).setCellValue("合计");
                    s.createRow(1).createCell(0).setCellFormula("1+1");
                });
        assertThatThrownBy(() -> FileSources.parse(unsaved)).hasMessageContaining("A2", "没有保存计算结果");
        var broken =
                book(b -> {
                    var s = b.createSheet();
                    s.createRow(0).createCell(0).setCellValue("合计");
                    s.createRow(1).createCell(0).setCellFormula("1/0");
                    b.getCreationHelper().createFormulaEvaluator().evaluateAll();
                });
        assertThatThrownBy(() -> FileSources.parse(broken))
                .hasMessageContaining("A2")
                .hasMessageContaining("#DIV/0!");
    }
}
