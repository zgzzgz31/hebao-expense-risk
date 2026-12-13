package com.hebao.file;

import com.hebao.admin.Department;
import com.hebao.admin.DepartmentRepository;
import com.hebao.claim.ClaimItem;
import com.hebao.claim.ClaimItemRepository;
import com.hebao.claim.ExpenseClaim;
import com.hebao.claim.ExpenseClaimRepository;
import com.hebao.claim.ExpenseTypeRepository;
import com.hebao.claim.InvoiceRecord;
import com.hebao.claim.InvoiceRecordRepository;
import com.hebao.claim.OperationLog;
import com.hebao.claim.OperationLogRepository;
import com.hebao.claim.RiskHitRecord;
import com.hebao.claim.RiskHitRepository;
import com.hebao.common.BusinessException;
import com.hebao.common.DataMaskingUtil;
import com.hebao.config.MinioProperties;
import com.hebao.user.AppUser;
import com.hebao.user.AppUserRepository;
import io.minio.BucketExistsArgs;
import io.minio.GetObjectArgs;
import io.minio.MakeBucketArgs;
import io.minio.MinioClient;
import io.minio.PutObjectArgs;
import org.apache.fontbox.ttf.TrueTypeCollection;
import org.apache.fontbox.ttf.TrueTypeFont;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDFont;
import org.apache.pdfbox.pdmodel.font.PDType0Font;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

/**
 * 使用 PDFBox 3 生成结构化报销电子归档凭证 PDF 并存入 MinIO（内置 CJK 字体内存缓存与非 BMP/控制字符安全过滤）。
 */
@Service
public class ArchiveVoucherService {

    private static final Logger log = LoggerFactory.getLogger(ArchiveVoucherService.class);
    private static final ZoneId SHANGHAI = ZoneId.of("Asia/Shanghai");
    private static final DateTimeFormatter TIME_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(SHANGHAI);

    private static final List<String> CANDIDATE_FONT_PATHS = List.of(
            "C:\\Windows\\Fonts\\simhei.ttf",
            "C:\\Windows\\Fonts\\msyh.ttc",
            "C:\\Windows\\Fonts\\simsun.ttc",
            "C:\\Windows\\Fonts\\simkai.ttf",
            "C:\\Windows\\Fonts\\simfang.ttf",
            "/usr/share/fonts/truetype/wqy/wqy-zenhei.ttc",
            "/usr/share/fonts/wenquanyi/wqy-zenhei/wqy-zenhei.ttc",
            "/usr/share/fonts/truetype/wqy/wqy-microhei.ttc",
            "/usr/share/fonts/wenquanyi/wqy-microhei/wqy-microhei.ttc",
            "/usr/share/fonts/truetype/arphic/uming.ttc",
            "/usr/share/fonts/truetype/droid/DroidSansFallbackFull.ttf",
            "/usr/share/fonts/truetype/noto/NotoSansCJK-Regular.ttf",
            "/usr/share/fonts/noto/NotoSansCJK-Regular.ttc",
            "/usr/share/fonts/opentype/noto/NotoSansCJK-Regular.ttc",
            "/usr/share/fonts/truetype/noto/NotoSansCJK-Regular.ttc",
            "/System/Library/Fonts/STHeiti Medium.ttc",
            "/System/Library/Fonts/Supplemental/Songti.ttc",
            "/System/Library/Fonts/PingFang.ttc"
    );

    private static volatile Boolean fontChecked = false;
    private static volatile byte[] cachedTtfBytes;
    private static volatile File cachedTtcFile;

    private final MinioClient minioClient;
    private final MinioProperties minioProperties;
    private final ExpenseClaimRepository expenseClaimRepository;
    private final AppUserRepository appUserRepository;
    private final DepartmentRepository departmentRepository;
    private final ExpenseTypeRepository expenseTypeRepository;
    private final ClaimItemRepository claimItemRepository;
    private final InvoiceRecordRepository invoiceRecordRepository;
    private final RiskHitRepository riskHitRepository;
    private final OperationLogRepository operationLogRepository;

    public ArchiveVoucherService(
            MinioClient minioClient,
            MinioProperties minioProperties,
            ExpenseClaimRepository expenseClaimRepository,
            AppUserRepository appUserRepository,
            DepartmentRepository departmentRepository,
            ExpenseTypeRepository expenseTypeRepository,
            ClaimItemRepository claimItemRepository,
            InvoiceRecordRepository invoiceRecordRepository,
            RiskHitRepository riskHitRepository,
            OperationLogRepository operationLogRepository
    ) {
        this.minioClient = minioClient;
        this.minioProperties = minioProperties;
        this.expenseClaimRepository = expenseClaimRepository;
        this.appUserRepository = appUserRepository;
        this.departmentRepository = departmentRepository;
        this.expenseTypeRepository = expenseTypeRepository;
        this.claimItemRepository = claimItemRepository;
        this.invoiceRecordRepository = invoiceRecordRepository;
        this.riskHitRepository = riskHitRepository;
        this.operationLogRepository = operationLogRepository;
    }

    public byte[] generatePdfBytes(ExpenseClaim claim) {
        return generatePdfBytes(claim, false);
    }

    public byte[] generatePdfBytes(ExpenseClaim claim, boolean maskSensitive) {
        AppUser applicant = claim.getUserId() == null ? null : appUserRepository.findById(claim.getUserId()).orElse(null);
        String applicantName = applicant == null ? "" : applicant.getDisplayName();
        String deptName = (applicant == null || applicant.getDepartmentId() == null)
                ? ""
                : departmentRepository.findById(applicant.getDepartmentId()).map(Department::getName).orElse("");
        Map<Long, String> typeNames = new HashMap<>();
        expenseTypeRepository.findAll().forEach(t -> typeNames.put(t.getId(), t.getName()));
        List<ClaimItem> items = claim.getId() == null ? List.of() : claimItemRepository.findByClaimIdOrderByIdAsc(claim.getId());
        List<InvoiceRecord> invoices = claim.getId() == null ? List.of() : invoiceRecordRepository.findByClaimId(claim.getId());
        List<RiskHitRecord> hits = claim.getId() == null ? List.of() : riskHitRepository.findByClaimId(claim.getId());
        List<OperationLog> logs = claim.getId() == null ? List.of() : operationLogRepository.findByClaimIdOrderByCreatedAtAsc(claim.getId());

        // 批量预取审批轨迹操作人，彻底消除 N+1 SQL 查询
        Set<Long> operatorIds = new LinkedHashSet<>();
        for (OperationLog opLog : logs) {
            if (opLog.getOperatorId() != null) {
                operatorIds.add(opLog.getOperatorId());
            }
        }
        Map<Long, String> operatorNames = new HashMap<>();
        if (!operatorIds.isEmpty()) {
            appUserRepository.findAllById(operatorIds).forEach(u -> operatorNames.put(u.getId(), u.getDisplayName()));
        }

        try (PDDocument doc = new PDDocument();
             FontBundle fonts = loadCjkFont(doc);
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            try (PdfPageWriter writer = new PdfPageWriter(doc, fonts, safe(claim.getClaimNo()))) {
                writer.writeLine(16, 48f, "企业智能报销电子归档凭证 / Expense Reimbursement Voucher");
                writer.advance(8f);
                writer.writeLine(10, 48f, "报销单号: " + safe(claim.getClaimNo()) + "    状态: " + safe(claim.getStatus())
                        + "    预算月: " + safe(claim.getBudgetMonth()) + " (" + safe(claim.getBudgetState()) + ")");
                writer.writeLine(10, 48f, "申请人: " + safe(applicantName) + " (" + safe(deptName) + ")    主费用类型: "
                        + safe(typeNames.getOrDefault(claim.getExpenseTypeId(), "")) + "    申报总额: CNY " + claim.getClaimAmount());
                writer.writeLine(10, 48f, "报销事由: " + safe(claim.getReason()));
                if (claim.getPaymentRef() != null) {
                    String refToPrint = maskSensitive
                            ? DataMaskingUtil.maskBankRef(claim.getPaymentRef())
                            : claim.getPaymentRef();
                    writer.writeLine(10, 48f, "打款凭证号: " + safe(refToPrint) + "    打款时间: "
                            + (claim.getPaidAt() == null ? "-" : TIME_FMT.format(claim.getPaidAt())));
                }
                if (claim.getSemanticSummary() != null) {
                    writer.writeLine(10, 48f, "AI 语义结论: " + safe(claim.getSemanticSummary()));
                }

                writer.advance(10f);
                writer.writeLine(12, 48f, "1. 费用明细 (" + items.size() + ")");
                if (items.isEmpty()) {
                    writer.writeLine(9, 56f, "无独立费用明细记录");
                } else {
                    for (int i = 0; i < items.size(); i++) {
                        ClaimItem item = items.get(i);
                        writer.writeLine(9, 56f, (i + 1) + ". [" + safe(typeNames.getOrDefault(item.getExpenseTypeId(), ""))
                                + "] CNY " + item.getAmount() + "  日期: " + (item.getOccurredDate() == null ? "-" : item.getOccurredDate())
                                + "  说明: " + safe(item.getDescription()));
                    }
                }

                writer.advance(8f);
                writer.writeLine(12, 48f, "2. 发票清单 (" + invoices.size() + ")");
                for (int i = 0; i < invoices.size(); i++) {
                    InvoiceRecord inv = invoices.get(i);
                    String shaPrefix = inv.getFileSha256() != null && inv.getFileSha256().length() >= 16
                            ? inv.getFileSha256().substring(0, 16) + "..."
                            : safe(inv.getFileSha256());
                    writer.writeLine(9, 56f, (i + 1) + ". 号码: " + safe(inv.effectiveNumber())
                            + "  购方: " + safe(inv.effectiveBuyerName())
                            + "  价税合计: CNY " + (inv.effectiveTotal() == null ? "-" : inv.effectiveTotal())
                            + "  SHA256: " + shaPrefix);
                }

                writer.advance(8f);
                writer.writeLine(12, 48f, "3. 风控命中结论 (风险评分: " + claim.getRiskScore() + ")");
                if (hits.isEmpty()) {
                    writer.writeLine(9, 56f, "未命中任何风险规则");
                } else {
                    for (RiskHitRecord hit : hits) {
                        String hitMsg = maskSensitive
                                ? DataMaskingUtil.maskEmbeddedTaxNos(hit.getMessage())
                                : hit.getMessage();
                        writer.writeLine(9, 56f, "- [" + safe(hit.getRuleCode()) + "/" + hit.getLevel() + "] " + safe(hitMsg));
                    }
                }

                writer.advance(8f);
                writer.writeLine(12, 48f, "4. 全流程审批轨迹 (" + logs.size() + ")");
                for (OperationLog opLog : logs) {
                    String operator = opLog.getOperatorId() == null
                            ? "系统"
                            : operatorNames.getOrDefault(opLog.getOperatorId(), "系统");
                    String opDetail = maskSensitive
                            ? maskVoucherOpDetail(opLog.getAction(), opLog.getDetail())
                            : opLog.getDetail();
                    writer.writeLine(9, 56f, TIME_FMT.format(opLog.getCreatedAt()) + "  " + safe(operator)
                            + "  [" + safe(opLog.getAction()) + "]  " + safe(opDetail));
                }
            }
            doc.save(out);
            return out.toByteArray();
        } catch (Exception exception) {
            throw new BusinessException(500, "生成电子归档凭证失败: " + exception.getMessage());
        }
    }

    public String generateAndStore(ExpenseClaim claim) {
        return generateAndStore(claim, false);
    }

    public String generateAndStore(ExpenseClaim claim, boolean maskSensitive) {
        byte[] pdf = generatePdfBytes(claim, maskSensitive);
        String objectKey = maskSensitive
                ? "vouchers/" + claim.getClaimNo() + "-masked.pdf"
                : "vouchers/" + claim.getClaimNo() + ".pdf";
        try {
            boolean exists = minioClient.bucketExists(BucketExistsArgs.builder().bucket(minioProperties.bucket()).build());
            if (!exists) {
                minioClient.makeBucket(MakeBucketArgs.builder().bucket(minioProperties.bucket()).build());
            }
            minioClient.putObject(PutObjectArgs.builder()
                    .bucket(minioProperties.bucket())
                    .object(objectKey)
                    .stream(new ByteArrayInputStream(pdf), pdf.length, -1)
                    .contentType("application/pdf")
                    .build());
            if (!maskSensitive) {
                claim.setVoucherObjectKey(objectKey);
            }
            return objectKey;
        } catch (Exception exception) {
            throw new BusinessException(500, "保存电子归档凭证至 MinIO 失败");
        }
    }

    /**
     * 在打款数据库行锁事务提交之后生成并上传 PDF 归档凭证，防止 PDF 渲染或 MinIO 抖动拖垮打款行锁。
     */
    public void archiveAfterCommitQuietly(Long claimId) {
        if (claimId == null) {
            return;
        }
        try {
            ExpenseClaim claim = expenseClaimRepository.findById(claimId).orElse(null);
            if (claim == null) {
                return;
            }
            String key = generateAndStore(claim);
            expenseClaimRepository.updateVoucherObjectKey(claimId, key);
        } catch (Exception exception) {
            log.warn("事务后异步生成电子归档凭证失败，将在首次下载时懒加载补生成 claimId={}: {}",
                    claimId, exception.getMessage());
        }
    }

    public InputStream openVoucherStream(ExpenseClaim claim) {
        return openVoucherStream(claim, false);
    }

    public InputStream openVoucherStream(ExpenseClaim claim, boolean maskSensitive) {
        if (maskSensitive) {
            // 脱敏凭证按需在内存中实时渲染返回，不向 MinIO 写入冗余脱敏副本
            return new ByteArrayInputStream(generatePdfBytes(claim, true));
        }
        String key = claim.getVoucherObjectKey();
        if (key == null || key.isBlank()) {
            key = generateAndStore(claim);
            if (claim.getId() != null) {
                expenseClaimRepository.updateVoucherObjectKey(claim.getId(), key);
            }
        }
        try {
            return minioClient.getObject(GetObjectArgs.builder()
                    .bucket(minioProperties.bucket())
                    .object(key)
                    .build());
        } catch (Exception exception) {
            // 若 MinIO 中历史对象缺失，自动重新渲染回填
            try {
                key = generateAndStore(claim);
                if (claim.getId() != null) {
                    expenseClaimRepository.updateVoucherObjectKey(claim.getId(), key);
                }
                return minioClient.getObject(GetObjectArgs.builder()
                        .bucket(minioProperties.bucket())
                        .object(key)
                        .build());
            } catch (Exception retryEx) {
                throw new BusinessException(500, "读取电子归档凭证失败");
            }
        }
    }

    private static String maskVoucherOpDetail(String action, String detail) {
        if (detail == null || detail.isBlank()) {
            return detail;
        }
        String masked = DataMaskingUtil.maskEmbeddedTaxNos(detail);
        if ("FINANCE_PAY".equals(action) || "FINANCE_BATCH_PAY".equals(action)) {
            int idx = masked.lastIndexOf('：');
            if (idx >= 0 && idx + 1 < masked.length()) {
                masked = masked.substring(0, idx + 1) + DataMaskingUtil.maskBankRef(masked.substring(idx + 1));
            }
        }
        return masked;
    }

    private static final class PdfPageWriter implements AutoCloseable {
        private static final float PAGE_WIDTH = PDRectangle.A4.getWidth();
        private static final float MARGIN_RIGHT = 48f;
        private static final float TOP_Y = 790f;
        private static final float BOTTOM_Y = 54f;

        private final PDDocument doc;
        private final FontBundle fonts;
        private final String claimNo;
        private PDPageContentStream cs;
        private float y;
        private int pageNo = 0;

        PdfPageWriter(PDDocument doc, FontBundle fonts, String claimNo) throws IOException {
            this.doc = doc;
            this.fonts = fonts;
            this.claimNo = claimNo;
            openNewPage();
        }

        private void openNewPage() throws IOException {
            if (cs != null) {
                cs.close();
            }
            PDPage page = new PDPage(PDRectangle.A4);
            doc.addPage(page);
            cs = new PDPageContentStream(doc, page);
            pageNo++;
            y = TOP_Y;
            if (pageNo > 1) {
                String contHeader = fonts.cjkSupported()
                        ? "报销电子归档凭证（续页 " + pageNo + "） - 单号: " + claimNo
                        : toAsciiSafe("Expense Voucher (Page " + pageNo + ") - ClaimNo: " + claimNo);
                drawRawLine(8, 48f, sanitizeForFont(fonts.font(), contHeader));
                y -= 6f;
            }
        }

        void advance(float delta) {
            y -= delta;
        }

        void writeLine(int fontSize, float x, String text) throws IOException {
            String sanitized = sanitizeForFont(fonts.font(), fonts.cjkSupported() ? safe(text) : toAsciiSafe(safe(text)));
            float maxWidth = Math.max(120f, PAGE_WIDTH - x - MARGIN_RIGHT);
            List<String> lines = wrapByFontWidth(fonts.font(), fontSize, sanitized, maxWidth);
            float lineHeight = fontSize + 6f;
            for (String line : lines) {
                if (y - lineHeight < BOTTOM_Y) {
                    openNewPage();
                }
                drawRawLine(fontSize, x, line);
            }
        }

        private void drawRawLine(int fontSize, float x, String line) throws IOException {
            cs.beginText();
            cs.setFont(fonts.font(), fontSize);
            cs.newLineAtOffset(x, y);
            cs.showText(line);
            cs.endText();
            y -= (fontSize + 6f);
        }

        private static List<String> wrapByFontWidth(PDFont font, int fontSize, String text, float maxWidth) {
            if (text == null || text.isEmpty()) {
                return List.of("");
            }
            List<String> lines = new ArrayList<>();
            StringBuilder current = new StringBuilder();
            float currentWidth = 0f;
            for (int i = 0; i < text.length(); i++) {
                char c = text.charAt(i);
                float charWidth;
                try {
                    charWidth = font.getStringWidth(String.valueOf(c)) / 1000f * fontSize;
                } catch (Exception ignored) {
                    charWidth = fontSize * 0.6f;
                }
                if (!current.isEmpty() && currentWidth + charWidth > maxWidth) {
                    lines.add(current.toString());
                    current.setLength(0);
                    currentWidth = 0f;
                }
                current.append(c);
                currentWidth += charWidth;
            }
            if (!current.isEmpty()) {
                lines.add(current.toString());
            }
            return lines;
        }

        @Override
        public void close() throws IOException {
            if (cs != null) {
                cs.close();
                cs = null;
            }
        }
    }

    private static String sanitizeForFont(PDFont font, String text) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); ) {
            int cp = text.codePointAt(i);
            i += Character.charCount(cp);
            if (cp > 0xFFFF || cp < 0x20 || cp == 0x7F || (cp >= 0xD800 && cp <= 0xDFFF)) {
                continue;
            }
            String ch = String.valueOf((char) cp);
            try {
                font.encode(ch);
                sb.append((char) cp);
            } catch (Exception ignored) {
                sb.append('?');
            }
        }
        return sb.toString();
    }

    private static String toAsciiSafe(String text) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c >= 32 && c <= 126) {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    private static String safe(String text) {
        if (text == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); ) {
            int cp = text.codePointAt(i);
            i += Character.charCount(cp);
            if (cp == '\r' || cp == '\n' || cp == '\t') {
                sb.append(' ');
            } else if (cp == '\u00A5') {
                sb.append('￥');
            } else if (cp >= 0x20 && cp <= 0xFFFF && !(cp >= 0xD800 && cp <= 0xDFFF)) {
                sb.append((char) cp);
            }
        }
        return sb.toString();
    }

    public static FontBundle loadCjkFont(PDDocument doc) {
        initFontCacheOnce();
        if (cachedTtfBytes != null) {
            try {
                PDFont font = PDType0Font.load(doc, new ByteArrayInputStream(cachedTtfBytes), true);
                return new FontBundle(font, true, null);
            } catch (Exception ignored) {
            }
        }
        if (cachedTtcFile != null) {
            TrueTypeCollection ttc = null;
            try {
                ttc = new TrueTypeCollection(cachedTtcFile);
                PDFont loaded = null;
                for (String preferred : List.of("SimSun", "MicrosoftYaHei", "WenQuanYiZenHei")) {
                    TrueTypeFont candidate = ttc.getFontByName(preferred);
                    if (candidate != null) {
                        try {
                            loaded = PDType0Font.load(doc, candidate, true);
                            break;
                        } catch (Exception ignored) {
                        }
                    }
                }
                if (loaded == null) {
                    final PDFont[] firstLoaded = new PDFont[1];
                    ttc.processAllFonts(f -> {
                        if (firstLoaded[0] != null) {
                            return;
                        }
                        try {
                            firstLoaded[0] = PDType0Font.load(doc, f, true);
                        } catch (Exception ignored) {
                        }
                    });
                    loaded = firstLoaded[0];
                }
                if (loaded != null) {
                    return new FontBundle(loaded, true, ttc);
                }
                ttc.close();
            } catch (Exception ignored) {
                if (ttc != null) {
                    try {
                        ttc.close();
                    } catch (Exception closeIgnored) {
                    }
                }
            }
        }
        return new FontBundle(new PDType1Font(Standard14Fonts.FontName.HELVETICA), false, null);
    }

    private static synchronized void initFontCacheOnce() {
        if (Boolean.TRUE.equals(fontChecked)) {
            return;
        }
        for (String path : CANDIDATE_FONT_PATHS) {
            if (tryCacheEmbeddableFont(new File(path))) {
                fontChecked = true;
                return;
            }
        }
        File linuxFontsDir = new File("/usr/share/fonts");
        if (linuxFontsDir.exists() && linuxFontsDir.isDirectory()) {
            try (Stream<Path> walk = Files.walk(linuxFontsDir.toPath(), 4)) {
                List<File> discovered = walk
                        .filter(Files::isRegularFile)
                        .map(Path::toFile)
                        .filter(f -> {
                            String n = f.getName().toLowerCase(Locale.ROOT);
                            return (n.endsWith(".ttf") || n.endsWith(".ttc"))
                                    && (n.contains("wqy") || n.contains("zenhei") || n.contains("cjk")
                                    || n.contains("hei") || n.contains("song") || n.contains("uming") || n.contains("droid"));
                        })
                        .toList();
                for (File candidate : discovered) {
                    if (tryCacheEmbeddableFont(candidate)) {
                        fontChecked = true;
                        return;
                    }
                }
            } catch (Exception ignored) {
            }
        }
        fontChecked = true;
    }

    /**
     * 预验证 PDFBox PDType0Font 是否真正支持嵌入并编码中文（自动过滤使用 OpenType CFF 轮廓而无法被 PDFBox 子集化的 TTC）。
     */
    private static boolean tryCacheEmbeddableFont(File file) {
        if (file == null || !file.exists() || !file.isFile()) {
            return false;
        }
        String lower = file.getName().toLowerCase(Locale.ROOT);
        if (lower.endsWith(".ttf")) {
            try (PDDocument probe = new PDDocument()) {
                byte[] bytes = Files.readAllBytes(file.toPath());
                PDFont font = PDType0Font.load(probe, new ByteArrayInputStream(bytes), true);
                font.encode("发票凭证");
                cachedTtfBytes = bytes;
                return true;
            } catch (Exception ignored) {
                return false;
            }
        }
        if (lower.endsWith(".ttc")) {
            try (PDDocument probe = new PDDocument();
                 TrueTypeCollection ttc = new TrueTypeCollection(file)) {
                final TrueTypeFont[] picked = new TrueTypeFont[1];
                ttc.processAllFonts(f -> {
                    if (picked[0] != null) {
                        return;
                    }
                    try {
                        PDFont loaded = PDType0Font.load(probe, f, true);
                        loaded.encode("发票凭证");
                        picked[0] = f;
                    } catch (Exception ignored) {
                    }
                });
                if (picked[0] != null) {
                    cachedTtcFile = file;
                    return true;
                }
            } catch (Exception ignored) {
                return false;
            }
        }
        return false;
    }

    public record FontBundle(PDFont font, boolean cjkSupported, TrueTypeCollection ownedTtc) implements AutoCloseable {
        @Override
        public void close() {
            if (ownedTtc != null) {
                try {
                    ownedTtc.close();
                } catch (Exception ignored) {
                }
            }
        }
    }
}
