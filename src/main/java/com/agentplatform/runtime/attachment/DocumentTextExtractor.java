package com.agentplatform.runtime.attachment;

import com.agentplatform.common.BizErrorCode;
import com.agentplatform.common.BizException;
import com.agentplatform.persistence.entity.AttachmentEntity;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.poi.hssf.usermodel.HSSFWorkbook;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 把上传的文件抽成模型能读的纯文本。
 *
 * <p>框架本身不做文档解析（AgentScope 只负责把内容块发给模型），所以这一层必须自建。
 * 设计口径：
 * <ul>
 *   <li><b>能抽就抽</b>：txt/md/csv/json/log、pdf、docx、xls/xlsx；</li>
 *   <li><b>图片不抽</b>：保留二进制，交给多模态模型走 {@code DataBlock}，
 *       所以图片的 parseStatus 是 UNSUPPORTED 但并不算失败；</li>
 *   <li><b>抽不动就明确告知</b>：抛 {@link BizErrorCode#ATTACHMENT_FORMAT_UNSUPPORTED}
 *       而不是塞一段乱码进上下文——垃圾进垃圾出，模型会拿乱码编答案。</li>
 * </ul>
 *
 * <p>截断策略：超过上限直接截并打标 {@code textTruncated}，由对话层在 prompt 里如实说明被截断，
 * 避免模型以为自己看到了全文。
 */
@Component
public class DocumentTextExtractor {

    private static final Logger log = LoggerFactory.getLogger(DocumentTextExtractor.class);
    private static final int MAX_ERROR_MESSAGE_CHARS = 500;

    /** 抽取结果 */
    public record Extracted(String text, String parseStatus, boolean truncated) {
    }

    /**
     * 抽取文本。
     *
     * @param fileName     原始文件名（按后缀判定类型，contentType 常常被浏览器填成 octet-stream）
     * @param contentType  MIME
     * @param bytes        文件字节
     * @param maxChars     注入上下文的字符上限
     */
    public Extracted extract(String fileName, String contentType, byte[] bytes, int maxChars) {
        String ext = extension(fileName, contentType);
        if (isImage(ext, contentType)) {
            // 图片走多模态通道，这里不抽文本
            return new Extracted(null, AttachmentEntity.PARSE_UNSUPPORTED, false);
        }
        String raw = switch (ext) {
            case "txt", "md", "markdown", "csv", "tsv", "json", "log", "yaml", "yml", "sql", "xml" ->
                    readPlain(bytes);
            case "pdf" -> readPdf(bytes);
            case "docx" -> readDocx(bytes);
            case "xlsx" -> readExcel(bytes, true);
            case "xls" -> readExcel(bytes, false);
            default -> throw new BizException(
                    BizErrorCode.ATTACHMENT_FORMAT_UNSUPPORTED,
                    "暂不支持解析 ." + ext + " 文件，可改为上传 txt / md / pdf / docx / xlsx，或直接把内容粘贴到输入框");
        };
        if (raw == null || raw.isBlank()) {
            return new Extracted("", AttachmentEntity.PARSE_FAILED, false);
        }
        boolean truncated = raw.length() > maxChars;
        return new Extracted(truncated ? raw.substring(0, maxChars) : raw, AttachmentEntity.PARSE_PARSED, truncated);
    }

    /** 后缀判定：优先看文件名，其次看 MIME，都认不出来就归为 bin */
    public String extension(String fileName, String contentType) {
        if (fileName != null) {
            int dot = fileName.lastIndexOf('.');
            if (dot >= 0 && dot < fileName.length() - 1) {
                return fileName.substring(dot + 1).toLowerCase(Locale.ROOT);
            }
        }
        if (contentType != null) {
            String ct = contentType.toLowerCase(Locale.ROOT);
            if (ct.contains("pdf")) {
                return "pdf";
            }
            if (ct.contains("officedocument.wordprocessingml")) {
                return "docx";
            }
            if (ct.contains("spreadsheetml")) {
                return "xlsx";
            }
            if (ct.contains("msword")) {
                return "docx";
            }
            if (ct.startsWith("image/")) {
                return ct.substring("image/".length());
            }
        }
        return "bin";
    }

    public boolean isImage(String ext, String contentType) {
        if (contentType != null && contentType.toLowerCase(Locale.ROOT).startsWith("image/")) {
            return true;
        }
        return switch (ext) {
            case "png", "jpg", "jpeg", "gif", "webp", "bmp" -> true;
            default -> false;
        };
    }

    /** 图片要交给多模态模型时的 MIME，认不出来就退回 octet-stream（此时对话层会跳过它） */
    public String imageMediaType(String fileName, String contentType) {
        String ext = extension(fileName, contentType);
        return switch (ext) {
            case "jpg", "jpeg" -> "image/jpeg";
            case "png" -> "image/png";
            case "gif" -> "image/gif";
            case "webp" -> "image/webp";
            case "bmp" -> "image/bmp";
            default -> contentType != null && contentType.toLowerCase(Locale.ROOT).startsWith("image/")
                    ? contentType
                    : null;
        };
    }

    private String readPlain(byte[] bytes) {
        // 先按 UTF-8 试；出现替换字符说明大概率是 GBK（国内运营同学导出的 CSV 很常见），再回退一次
        String utf8 = new String(bytes, StandardCharsets.UTF_8);
        if (utf8.codePoints().noneMatch(cp -> cp == 0xFFFD)) {
            return utf8;
        }
        try {
            return new String(bytes, Charset.forName("GBK"));
        } catch (Exception e) {
            return utf8;
        }
    }

    private String readPdf(byte[] bytes) {
        try (PDDocument doc = Loader.loadPDF(bytes)) {
            PDFTextStripper stripper = new PDFTextStripper();
            // 按排序输出，避免多栏 PDF 的行序乱掉
            stripper.setSortByPosition(true);
            return stripper.getText(doc);
        } catch (Exception e) {
            log.warn("PDF 解析失败: {}", brief(e));
            throw new BizException(
                    BizErrorCode.ATTACHMENT_FORMAT_UNSUPPORTED, "PDF 解析失败：" + brief(e));
        }
    }

    private String readDocx(byte[] bytes) {
        try (InputStream in = new ByteArrayInputStream(bytes);
                XWPFDocument doc = new XWPFDocument(in)) {
            // XWPFWordExtractor 在 poi-ooxml 里，正文+表格都能拿到
            try (var extractor = new org.apache.poi.xwpf.extractor.XWPFWordExtractor(doc)) {
                return extractor.getText();
            }
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            log.warn("DOCX 解析失败: {}", brief(e));
            throw new BizException(
                    BizErrorCode.ATTACHMENT_FORMAT_UNSUPPORTED, "Word 文档解析失败（仅支持 .docx，老式 .doc 请先另存为）：" + brief(e));
        }
    }

    private String readExcel(byte[] bytes, boolean xlsx) {
        try (InputStream in = new ByteArrayInputStream(bytes);
                Workbook wb = xlsx ? new XSSFWorkbook(in) : new HSSFWorkbook(in)) {
            DataFormatter formatter = new DataFormatter();
            StringBuilder sb = new StringBuilder();
            for (int s = 0; s < wb.getNumberOfSheets(); s++) {
                Sheet sheet = wb.getSheetAt(s);
                sb.append("### 工作表：").append(sheet.getSheetName()).append('\n');
                int rows = 0;
                for (Row row : sheet) {
                    if (rows++ >= 500) {
                        sb.append("...（该表行数超过 500，已截断）\n");
                        break;
                    }
                    StringBuilder line = new StringBuilder();
                    for (Cell cell : row) {
                        if (line.length() > 0) {
                            line.append(" | ");
                        }
                        line.append(formatter.formatCellValue(cell));
                    }
                    if (line.length() > 0) {
                        sb.append(line).append('\n');
                    }
                }
            }
            return sb.toString();
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            log.warn("Excel 解析失败: {}", brief(e));
            throw new BizException(BizErrorCode.ATTACHMENT_FORMAT_UNSUPPORTED, "Excel 解析失败：" + brief(e));
        }
    }

    private static String brief(Exception e) {
        String msg = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
        return msg.length() > MAX_ERROR_MESSAGE_CHARS ? msg.substring(0, MAX_ERROR_MESSAGE_CHARS) + "..." : msg;
    }
}
