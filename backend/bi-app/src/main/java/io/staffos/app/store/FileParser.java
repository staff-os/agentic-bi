package io.staffos.app.store;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import java.io.IOException;
import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.FormulaError;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.usermodel.WorkbookFactory;
import org.apache.poi.xssf.usermodel.XSSFCell;
import org.jspecify.annotations.Nullable;
import org.springframework.web.multipart.MultipartFile;

/** 上传文件的编码识别、工作表选择和单元格取值。 */
public final class FileParser {
    /** 兼容 GBK 和 GB2312。 */
    private static final Charset CHINESE = Charset.forName("GB18030");

    private static final MathContext EXCEL_PRECISION = new MathContext(15, RoundingMode.HALF_UP);
    private static final int MAX_SCALE = 12;

    private FileParser() {}

    /**
     * 可导入的工作表。
     *
     * @param name 名称
     * @param rows 有内容的行数，含表头
     */
    public record SheetOption(String name, int rows) {}

    /** 工作簿中可见且有内容的工作表，CSV 返回空列表。 */
    public static List<SheetOption> sheets(MultipartFile file) {
        FileSources.checkUpload(file);
        String name = String.valueOf(file.getOriginalFilename()).toLowerCase(Locale.ROOT);
        if (!name.endsWith(".xlsx") && !name.endsWith(".xls")) {
            return List.of();
        }
        try {
            FileSources.checkArchive(file);
            try (var in = file.getInputStream();
                    var book = WorkbookFactory.create(in)) {
                var result = new ArrayList<SheetOption>();
                for (int i = 0; i < book.getNumberOfSheets(); i++) {
                    int rows = book.getSheetAt(i).getPhysicalNumberOfRows();
                    if (rows > 0 && !book.isSheetHidden(i) && !book.isSheetVeryHidden(i)) {
                        result.add(new SheetOption(book.getSheetName(i), rows));
                    }
                }
                return result;
            }
        } catch (BiException ex) {
            throw ex;
        } catch (IOException | RuntimeException ex) {
            throw invalid("文件读取失败，请检查文件格式和密码保护");
        }
    }

    /** 未指定时取首个工作表。指定的工作表不存在时，仅当工作簿只有一个工作表才改用它。 */
    static Sheet pick(Workbook book, @Nullable String wanted) {
        if (wanted == null || wanted.isBlank()) {
            return book.getSheetAt(0);
        }
        Sheet found = book.getSheet(wanted);
        if (found != null) {
            return found;
        }
        if (book.getNumberOfSheets() == 1) {
            return book.getSheetAt(0);
        }
        throw invalid("文件中没有工作表「" + wanted + "」，请重新选择工作表");
    }

    /** 先按 UTF-8 严格解码，失败后按 GB18030 严格解码，两者都不符合时拒绝，不用替换字符掩盖乱码。 */
    static String decode(byte[] data) {
        for (Charset charset : List.of(StandardCharsets.UTF_8, CHINESE)) {
            try {
                return charset.newDecoder().decode(ByteBuffer.wrap(data)).toString();
            } catch (CharacterCodingException ex) {
                // 尝试下一种编码
            }
        }
        throw invalid("无法识别文件编码，请另存为 UTF-8 或 GBK 编码的 CSV");
    }

    /** 单元格的值类型。公式按上次保存的计算结果取值，不在服务端重新计算。 */
    static CellType kind(@Nullable Cell cell) {
        if (cell == null) {
            return CellType.BLANK;
        }
        CellType kind = cell.getCellType();
        if (kind == CellType.FORMULA) {
            kind = cell.getCachedFormulaResultType();
            if (cell instanceof XSSFCell x) {
                // 没有计算过的公式可能带空的 v 节点，POI 会把它当成数值零。文本公式允许返回空串。
                String cached = x.getRawValue();
                if (cached == null || (kind != CellType.STRING && cached.isBlank())) {
                    throw invalid("单元格 " + position(cell) + " 的公式没有保存计算结果，请用 Excel 打开并保存后重新上传");
                }
            }
        }
        if (kind == CellType.ERROR) {
            throw invalid(
                    "单元格 "
                            + position(cell)
                            + " 的值为 "
                            + error(cell.getErrorCellValue())
                            + "，请修正或清空后重新上传");
        }
        return kind;
    }

    /** 公式计算出的小数按 Excel 的 15 位有效数字取值，并保留最多 12 位小数，避免浮点误差使整列变成文本。 */
    static String number(Cell cell) {
        BigDecimal value = BigDecimal.valueOf(cell.getNumericCellValue());
        if (cell.getCellType() == CellType.FORMULA) {
            value = value.round(EXCEL_PRECISION);
            if (value.scale() > MAX_SCALE) {
                value = value.setScale(MAX_SCALE, RoundingMode.HALF_UP);
            }
        }
        return value.stripTrailingZeros().toPlainString();
    }

    static String text(@Nullable Cell cell, DataFormatter format) {
        if (cell == null || cell.getCellType() != CellType.FORMULA) {
            return format.formatCellValue(cell).strip();
        }
        return cell.getCachedFormulaResultType() == CellType.BOOLEAN
                ? String.valueOf(cell.getBooleanCellValue()).toUpperCase(Locale.ROOT)
                : cell.getStringCellValue().strip();
    }

    private static String position(Cell cell) {
        return cell.getAddress().formatAsString();
    }

    private static String error(byte code) {
        return FormulaError.isValidCode(code) ? FormulaError.forInt(code).getString() : "错误值";
    }

    private static BiException invalid(String text) {
        return new BiException(ErrorCode.INVALID_REQUEST, text);
    }
}
