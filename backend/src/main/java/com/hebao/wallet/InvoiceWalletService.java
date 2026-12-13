package com.hebao.wallet;

import com.hebao.claim.ExpenseClaimRepository;
import com.hebao.claim.ExpenseTypeRepository;
import com.hebao.common.BusinessException;
import com.hebao.common.DataMaskingUtil;
import com.hebao.file.FileStorageService;
import com.hebao.file.UploadedFile;
import com.hebao.file.UploadedFileRepository;
import com.hebao.recognition.InvoicePreRecognitionService;
import com.hebao.user.AppUser;
import com.hebao.user.CurrentUser;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;

import java.io.InputStream;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 个人电子票夹服务：支持内存前置 SHA-256 查重（零孤儿文件）、锁外识票、关联报销单与驳回/撤回自动释放回票夹。
 */
@Service
public class InvoiceWalletService {

    private final InvoiceWalletRepository walletRepository;
    private final UploadedFileRepository uploadedFileRepository;
    private final ExpenseTypeRepository expenseTypeRepository;
    private final ExpenseClaimRepository expenseClaimRepository;
    private final InvoicePreRecognitionService preRecognitionService;
    private final FileStorageService fileStorageService;
    private final CurrentUser currentUser;
    private final TransactionTemplate txTemplate;

    public InvoiceWalletService(
            InvoiceWalletRepository walletRepository,
            UploadedFileRepository uploadedFileRepository,
            ExpenseTypeRepository expenseTypeRepository,
            ExpenseClaimRepository expenseClaimRepository,
            InvoicePreRecognitionService preRecognitionService,
            FileStorageService fileStorageService,
            CurrentUser currentUser,
            PlatformTransactionManager transactionManager
    ) {
        this.walletRepository = walletRepository;
        this.uploadedFileRepository = uploadedFileRepository;
        this.expenseTypeRepository = expenseTypeRepository;
        this.expenseClaimRepository = expenseClaimRepository;
        this.preRecognitionService = preRecognitionService;
        this.fileStorageService = fileStorageService;
        this.currentUser = currentUser;
        this.txTemplate = new TransactionTemplate(transactionManager);
    }

    public List<WalletItemView> list(String status) {
        AppUser user = currentUser.require();
        List<InvoiceWalletItem> items = (status != null && !status.isBlank())
                ? walletRepository.findByUserIdAndStatusOrderByCreatedAtDesc(user.getId(), status.trim().toUpperCase())
                : walletRepository.findByUserIdOrderByCreatedAtDesc(user.getId());
        return toViews(items, null);
    }

    /**
     * 无外层长事务：先在内存计算 SHA-256 拦截重复上传，再在事务外执行 MinIO 上传与混合识票，最后入短事务落库。
     */
    public WalletItemView uploadToWallet(MultipartFile file) {
        AppUser user = currentUser.require();
        if (!CurrentUser.canSubmit(user)) {
            throw new BusinessException(403, "当前账号不支持使用个人票夹");
        }
        FileStorageService.PreparedUpload prepared = fileStorageService.prepareAndValidate(file);
        if (walletRepository.existsByUserIdAndFileSha256AndStatus(
                user.getId(), prepared.sha256(), InvoiceWalletItem.AVAILABLE)) {
            throw new BusinessException(400, "该发票原件已存在于您的可用票夹中，请勿重复上传");
        }
        preRecognitionService.checkAiPreRecognizeRateLimit(user.getId());

        UploadedFile uploaded = fileStorageService.storePrepared(prepared);
        InvoicePreRecognitionService.PreRecognizeView recognized;
        try {
            recognized = preRecognitionService.recognizeStoredFile(uploaded);
        } catch (RuntimeException exception) {
            fileStorageService.deleteUploadedQuietly(uploaded);
            throw exception;
        }

        InvoiceWalletItem saved;
        try {
            saved = txTemplate.execute(status -> {
                if (walletRepository.existsByUserIdAndFileSha256AndStatus(
                        user.getId(), uploaded.getSha256(), InvoiceWalletItem.AVAILABLE)) {
                    throw new BusinessException(400, "该发票原件已存在于您的可用票夹中，请勿重复上传");
                }
                return walletRepository.save(InvoiceWalletItem.create(
                        user.getId(),
                        uploaded.getId(),
                        uploaded.getObjectKey(),
                        uploaded.getSha256(),
                        uploaded.getContentType(),
                        uploaded.getOriginalName(),
                        recognized.invoiceCode(),
                        recognized.invoiceNumber(),
                        recognized.invoiceDate(),
                        recognized.sellerName(),
                        recognized.sellerTaxNo(),
                        recognized.buyerName(),
                        recognized.buyerTaxNo(),
                        recognized.amount(),
                        recognized.tax(),
                        recognized.total(),
                        recognized.tamperRiskScore(),
                        recognized.tamperNotes(),
                        recognized.suggestedExpenseTypeId(),
                        recognized.sourceMode()
                ));
            });
        } catch (RuntimeException exception) {
            fileStorageService.deleteUploadedQuietly(uploaded);
            throw exception;
        }
        return toViews(List.of(saved), recognized.duplicateWarning()).get(0);
    }

    public WalletFileStream openFile(Long id) {
        AppUser user = currentUser.require();
        InvoiceWalletItem item = walletRepository.findById(id)
                .filter(w -> w.getUserId().equals(user.getId()))
                .orElseThrow(() -> new BusinessException(404, "票夹记录不存在"));
        return new WalletFileStream(
                fileStorageService.openStream(item.getFileObjectKey()),
                item.getContentType(),
                item.getFileOriginalName()
        );
    }

    @Transactional
    public void delete(Long id) {
        AppUser user = currentUser.require();
        InvoiceWalletItem item = walletRepository.findById(id)
                .filter(w -> w.getUserId().equals(user.getId()))
                .orElseThrow(() -> new BusinessException(404, "票夹记录不存在"));
        if (!InvoiceWalletItem.AVAILABLE.equals(item.getStatus())) {
            throw new BusinessException(400, "已关联报销单的票夹记录不能删除");
        }
        walletRepository.delete(item);
    }

    @Transactional
    public void markUsedByFiles(List<Long> fileIds, Long claimId) {
        if (fileIds == null || fileIds.isEmpty()) {
            return;
        }
        List<InvoiceWalletItem> items = walletRepository.findByUploadedFileIdIn(fileIds);
        for (InvoiceWalletItem item : items) {
            item.markUsed(claimId);
        }
        if (!items.isEmpty()) {
            walletRepository.saveAll(items);
        }
    }

    @Transactional
    public void releaseForClaim(Long claimId) {
        List<InvoiceWalletItem> items = walletRepository.findByClaimId(claimId);
        if (items.isEmpty()) {
            return;
        }
        List<Long> fileIds = items.stream().map(InvoiceWalletItem::getUploadedFileId).toList();
        uploadedFileRepository.detachFromClaim(claimId, fileIds);
        items.forEach(InvoiceWalletItem::releaseToAvailable);
        walletRepository.saveAll(items);
    }

    private List<WalletItemView> toViews(List<InvoiceWalletItem> items, String duplicateWarning) {
        if (items.isEmpty()) {
            return List.of();
        }
        Map<Long, String> typeNames = new HashMap<>();
        expenseTypeRepository.findAll().forEach(t -> typeNames.put(t.getId(), t.getName()));

        List<Long> claimIds = items.stream()
                .map(InvoiceWalletItem::getClaimId)
                .filter(id -> id != null)
                .distinct()
                .toList();
        Map<Long, String> claimNos = new HashMap<>();
        if (!claimIds.isEmpty()) {
            expenseClaimRepository.findAllById(claimIds)
                    .forEach(c -> claimNos.put(c.getId(), c.getClaimNo()));
        }

        return items.stream().map(w -> new WalletItemView(
                w.getId(),
                w.getUploadedFileId(),
                w.getFileOriginalName(),
                w.getContentType(),
                w.getInvoiceCode(),
                w.getInvoiceNumber(),
                w.getInvoiceDate(),
                w.getSellerName(),
                DataMaskingUtil.maskTaxNo(w.getSellerTaxNo()),
                w.getBuyerName(),
                DataMaskingUtil.maskTaxNo(w.getBuyerTaxNo()),
                w.getAmount(),
                w.getTax(),
                w.getTotal(),
                w.getTamperRiskScore(),
                w.getTamperNotes(),
                w.getSuggestedExpenseTypeId(),
                w.getSuggestedExpenseTypeId() == null ? null : typeNames.get(w.getSuggestedExpenseTypeId()),
                w.getSourceMode(),
                w.getStatus(),
                w.getClaimId(),
                w.getClaimId() == null ? null : claimNos.get(w.getClaimId()),
                duplicateWarning,
                w.getCreatedAt()
        )).toList();
    }

    public record WalletFileStream(InputStream stream, String contentType, String originalName) {
    }

    public record WalletItemView(
            Long id,
            Long uploadedFileId,
            String originalName,
            String contentType,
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
            String sourceMode,
            String status,
            Long claimId,
            String claimNo,
            String duplicateWarning,
            Instant createdAt
    ) {
    }
}
