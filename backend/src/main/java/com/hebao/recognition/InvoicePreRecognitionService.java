package com.hebao.recognition;

import com.hebao.claim.ExpenseType;
import com.hebao.claim.ExpenseTypeRepository;
import com.hebao.claim.InvoiceRecordRepository;
import com.hebao.common.BusinessException;
import com.hebao.common.RedisRateLimiter;
import com.hebao.file.FileStorageService;
import com.hebao.file.UploadedFile;
import com.hebao.file.UploadedFileRepository;
import com.hebao.user.AppUser;
import com.hebao.user.CurrentUser;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

/**
 * 发票上传前即时预识别服务：调用混合识票引擎并写入 SHA-256 缓存，自动推荐费用类型、金额和报销事由，并前置验重。
 */
@Service
public class InvoicePreRecognitionService {

    private final FileStorageService fileStorageService;
    private final UploadedFileRepository uploadedFileRepository;
    private final HybridInvoiceExtractor hybridExtractor;
    private final RecognitionCacheService cacheService;
    private final ExpenseTypeRepository expenseTypeRepository;
    private final InvoiceRecordRepository invoiceRecordRepository;
    private final CurrentUser currentUser;
    private final RedisRateLimiter rateLimiter;

    public InvoicePreRecognitionService(
            FileStorageService fileStorageService,
            UploadedFileRepository uploadedFileRepository,
            HybridInvoiceExtractor hybridExtractor,
            RecognitionCacheService cacheService,
            ExpenseTypeRepository expenseTypeRepository,
            InvoiceRecordRepository invoiceRecordRepository,
            CurrentUser currentUser,
            RedisRateLimiter rateLimiter
    ) {
        this.fileStorageService = fileStorageService;
        this.uploadedFileRepository = uploadedFileRepository;
        this.hybridExtractor = hybridExtractor;
        this.cacheService = cacheService;
        this.expenseTypeRepository = expenseTypeRepository;
        this.invoiceRecordRepository = invoiceRecordRepository;
        this.currentUser = currentUser;
        this.rateLimiter = rateLimiter;
    }

    public void checkAiPreRecognizeRateLimit(Long userId) {
        if (userId != null) {
            rateLimiter.checkLimit("rate:ai:pre-recognize:" + userId, 15, 60);
        }
    }

    public PreRecognizeView uploadAndRecognize(MultipartFile file) {
        AppUser user = currentUser.require();
        checkAiPreRecognizeRateLimit(user.getId());
        FileStorageService.UploadedFileView stored = fileStorageService.store(file);
        UploadedFile uploaded = uploadedFileRepository.findById(stored.id())
                .orElseThrow(() -> new BusinessException(500, "上传文件读取失败"));
        return recognizeStoredFile(uploaded);
    }

    public PreRecognizeView recognizeByFileId(Long fileId) {
        AppUser user = currentUser.require();
        checkAiPreRecognizeRateLimit(user.getId());
        UploadedFile uploaded = uploadedFileRepository.findById(fileId)
                .filter(f -> f.getUploaderId().equals(user.getId()))
                .orElseThrow(() -> new BusinessException(404, "文件不存在或无权访问"));
        return recognizeStoredFile(uploaded);
    }

    public PreRecognizeView recognizeStoredFile(UploadedFile uploaded) {
        boolean fromCache = false;
        InvoiceExtraction extraction;
        String sourceMode;

        Optional<RecognitionCacheService.CachedResult> cached = cacheService.get(uploaded.getSha256());
        if (cached.isPresent()) {
            extraction = cached.get().extraction();
            sourceMode = cached.get().sourceMode();
            fromCache = true;
        } else {
            byte[] bytes = fileStorageService.read(uploaded.getObjectKey());
            HybridInvoiceExtractor.ExtractionResult result = hybridExtractor.extractWithSource(bytes, uploaded.getContentType());
            extraction = result.extraction();
            sourceMode = result.sourceMode();
            cacheService.put(uploaded.getSha256(), extraction, sourceMode);
        }

        String normalizedNo = normalized(extraction, uploaded.getSha256());
        String duplicateWarning = checkDuplicateWarning(normalizedNo, uploaded.getSha256());
        ExpenseType suggestedType = inferExpenseType(extraction);
        String suggestedReason = buildSuggestedReason(extraction, suggestedType);

        return new PreRecognizeView(
                uploaded.getId(),
                uploaded.getOriginalName(),
                uploaded.getContentType(),
                uploaded.getSizeBytes(),
                uploaded.getSha256(),
                sourceMode,
                fromCache,
                duplicateWarning,
                extraction.invoiceCode(),
                extraction.invoiceNumber(),
                extraction.invoiceDate(),
                extraction.sellerName(),
                extraction.sellerTaxNo(),
                extraction.buyerName(),
                extraction.buyerTaxNo(),
                extraction.amount(),
                extraction.tax(),
                extraction.total(),
                extraction.tamperRiskScore(),
                extraction.tamperNotes(),
                suggestedType == null ? null : suggestedType.getId(),
                suggestedType == null ? null : suggestedType.getName(),
                suggestedReason
        );
    }

    private String checkDuplicateWarning(String normalizedNo, String sha256) {
        if (!invoiceRecordRepository.findOccupiedByNormalizedNoIn(List.of(normalizedNo), -1L).isEmpty()) {
            return "预警：该发票号码已在历史报销单中占用，提交可能会触发 R001 重复报销拦截";
        }
        if (sha256 != null && !invoiceRecordRepository.findOccupiedByFileSha256In(List.of(sha256), -1L).isEmpty()) {
            return "预警：该发票原件文件已提交过报销，可能触发 R001 重复报销拦截";
        }
        return null;
    }

    private ExpenseType inferExpenseType(InvoiceExtraction ext) {
        List<ExpenseType> types = expenseTypeRepository.findByEnabledTrueOrderByIdAsc();
        if (types.isEmpty()) {
            return null;
        }
        String text = ((ext.sellerName() == null ? "" : ext.sellerName()) + " "
                + (ext.rawResponse() == null ? "" : ext.rawResponse())).toLowerCase();
        String keyword = null;
        if (containsAny(text, "酒店", "宾馆", "旅馆", "民宿", "住宿", "如家", "全季", "亚朵", "希尔顿", "万豪")) {
            keyword = "住宿";
        } else if (containsAny(text, "铁路", "航空", "客运", "滴滴", "出行", "出租", "打车", "高铁", "加油", "停车", "通行费", "交通")) {
            keyword = "交通";
        } else if (containsAny(text, "餐饮", "饭店", "酒楼", "餐厅", "咖啡", "食堂", "火锅", "面馆", "麦当劳", "星巴克", "美团")) {
            keyword = "餐饮";
        } else if (containsAny(text, "办公", "文具", "耗材", "数码", "电脑", "电子", "科技", "京东", "得力", "打印")) {
            keyword = "办公";
        }
        if (keyword != null) {
            final String target = keyword;
            Optional<ExpenseType> matched = types.stream()
                    .filter(t -> t.getName() != null && t.getName().contains(target))
                    .findFirst();
            if (matched.isPresent()) {
                return matched.get();
            }
        }
        return types.get(0);
    }

    private static boolean containsAny(String source, String... keywords) {
        for (String kw : keywords) {
            if (source.contains(kw)) {
                return true;
            }
        }
        return false;
    }

    private static String buildSuggestedReason(InvoiceExtraction ext, ExpenseType type) {
        StringBuilder sb = new StringBuilder();
        if (ext.invoiceDate() != null) {
            sb.append(ext.invoiceDate()).append(" ");
        }
        if (ext.sellerName() != null && !ext.sellerName().isBlank()) {
            sb.append("在「").append(ext.sellerName()).append("」");
        } else {
            sb.append("因业务开展");
        }
        String typeName = type == null ? "公务" : type.getName();
        sb.append("发生").append(typeName).append("费用");
        if (ext.total() != null) {
            sb.append(" ¥").append(ext.total().toPlainString());
        }
        sb.append("，用于项目及日常工作报销。");
        return sb.toString();
    }

    private static String normalized(InvoiceExtraction ext, String sha256) {
        if (ext.invoiceNumber() != null && !ext.invoiceNumber().isBlank()) {
            String code = ext.invoiceCode() == null ? "" : ext.invoiceCode().trim();
            return code + "#" + ext.invoiceNumber().trim();
        }
        return "hash:" + sha256;
    }

    public record PreRecognizeView(
            Long fileId,
            String originalName,
            String contentType,
            long sizeBytes,
            String sha256,
            String sourceMode,
            boolean cached,
            String duplicateWarning,
            String invoiceCode,
            String invoiceNumber,
            LocalDate invoiceDate,
            String sellerName,
            String sellerTaxNo,
            String buyerName,
            String buyerTaxNo,
            BigDecimal amount,
            BigDecimal tax,
            BigDecimal total,
            int tamperRiskScore,
            String tamperNotes,
            Long suggestedExpenseTypeId,
            String suggestedExpenseTypeName,
            String suggestedReason
    ) {
    }
}
