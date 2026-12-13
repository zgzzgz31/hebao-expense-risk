package com.hebao.notify;

import com.hebao.claim.ClaimService;
import com.hebao.common.BusinessException;
import com.hebao.user.AppUser;
import com.hebao.user.AppUserRepository;
import com.hebao.user.CurrentUser;
import com.hebao.user.Role;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

@Service
public class NotificationService {

    private static final String UNREAD_PREFIX = "notice:unread:";
    private static final Duration UNREAD_TTL = Duration.ofMinutes(5);

    private final NotificationRepository notificationRepository;
    private final AppUserRepository appUserRepository;
    private final CurrentUser currentUser;
    private final StringRedisTemplate redis;
    private final SseNotificationHub sseHub;

    public NotificationService(
            NotificationRepository notificationRepository,
            AppUserRepository appUserRepository,
            CurrentUser currentUser,
            StringRedisTemplate redis,
            SseNotificationHub sseHub
    ) {
        this.notificationRepository = notificationRepository;
        this.appUserRepository = appUserRepository;
        this.currentUser = currentUser;
        this.redis = redis;
        this.sseHub = sseHub;
    }

    public void notifyFinance(Long claimId, String title) {
        String truncated = truncateTitle(title);
        for (AppUser finance : appUserRepository.findByRole(Role.FINANCE)) {
            Notice saved = notificationRepository.save(Notice.create(finance.getId(), claimId, truncated));
            evictUnread(finance.getId());
            pushAfterCommit(finance.getId(), "NOTIFICATION", Map.of(
                    "id", saved.getId(),
                    "claimId", claimId == null ? 0L : claimId,
                    "title", truncated
            ));
        }
    }

    public void notifyUser(Long userId, Long claimId, String title) {
        if (userId != null) {
            String truncated = truncateTitle(title);
            Notice saved = notificationRepository.save(Notice.create(userId, claimId, truncated));
            evictUnread(userId);
            pushAfterCommit(userId, "NOTIFICATION", Map.of(
                    "id", saved.getId(),
                    "claimId", claimId == null ? 0L : claimId,
                    "title", truncated
            ));
        }
    }

    public void pushClaimUpdated(Long userId, Long claimId, String claimNo, String status, String message) {
        if (userId == null) {
            return;
        }
        pushAfterCommit(userId, "CLAIM_UPDATED", buildClaimUpdatedPayload(claimId, claimNo, status, message));
    }

    public void pushClaimUpdatedToUsers(Collection<Long> userIds, Long claimId, String claimNo, String status, String message) {
        if (userIds == null || userIds.isEmpty()) {
            return;
        }
        Set<Long> uniqueIds = new LinkedHashSet<>();
        for (Long uid : userIds) {
            if (uid != null) {
                uniqueIds.add(uid);
            }
        }
        if (uniqueIds.isEmpty()) {
            return;
        }
        Map<String, Object> payload = buildClaimUpdatedPayload(claimId, claimNo, status, message);
        for (Long uid : uniqueIds) {
            pushAfterCommit(uid, "CLAIM_UPDATED", payload);
        }
    }

    public void pushClaimUpdatedToFinance(Long claimId, String claimNo, String status, String message) {
        List<Long> financeIds = appUserRepository.findByRole(Role.FINANCE).stream()
                .map(AppUser::getId)
                .toList();
        pushClaimUpdatedToUsers(financeIds, claimId, claimNo, status, message);
    }

    private static Map<String, Object> buildClaimUpdatedPayload(Long claimId, String claimNo, String status, String message) {
        return Map.of(
                "claimId", claimId == null ? 0L : claimId,
                "claimNo", claimNo == null ? "" : claimNo,
                "status", status == null ? "" : status,
                "message", message == null ? "" : message
        );
    }

    public List<NoticeView> list() {
        AppUser user = currentUser.require();
        return notificationRepository.findByUserIdOrderByCreatedAtDesc(user.getId()).stream()
                .map(NotificationService::toView)
                .toList();
    }

    public ClaimService.PageResult<NoticeView> page(boolean unreadOnly, int page, int size) {
        AppUser user = currentUser.require();
        int safePage = Math.max(0, page);
        int safeSize = Math.min(100, Math.max(1, size));
        PageRequest pageable = PageRequest.of(safePage, safeSize);
        Page<Notice> result = unreadOnly
                ? notificationRepository.findByUserIdAndReadFlagFalseOrderByCreatedAtDesc(user.getId(), pageable)
                : notificationRepository.findByUserIdOrderByCreatedAtDesc(user.getId(), pageable);
        List<NoticeView> items = result.getContent().stream().map(NotificationService::toView).toList();
        return new ClaimService.PageResult<>(
                items,
                result.getTotalElements(),
                result.getTotalPages(),
                result.getNumber(),
                result.getSize()
        );
    }

    private static NoticeView toView(Notice notice) {
        return new NoticeView(
                notice.getId(),
                notice.getClaimId(),
                notice.getTitle(),
                notice.isReadFlag(),
                notice.getCreatedAt()
        );
    }

    public long unreadCount() {
        AppUser user = currentUser.require();
        String key = UNREAD_PREFIX + user.getId();
        try {
            String cached = redis.opsForValue().get(key);
            if (cached != null) {
                return Long.parseLong(cached);
            }
        } catch (RuntimeException ignored) {
        }
        long count = notificationRepository.countByUserIdAndReadFlagFalse(user.getId());
        try {
            redis.opsForValue().set(key, String.valueOf(count), UNREAD_TTL);
        } catch (RuntimeException ignored) {
        }
        return count;
    }

    @Transactional
    public void markRead(Long id) {
        AppUser user = currentUser.require();
        Notice notice = notificationRepository.findById(id)
                .orElseThrow(() -> new BusinessException(404, "通知不存在"));
        if (!notice.getUserId().equals(user.getId())) {
            throw new BusinessException(403, "无权查看该通知");
        }
        if (!notice.isReadFlag()) {
            notice.markRead();
            notificationRepository.save(notice);
            evictUnread(user.getId());
        }
    }

    @Transactional
    public void markAllRead() {
        AppUser user = currentUser.require();
        notificationRepository.markAllReadByUserId(user.getId());
        try {
            redis.opsForValue().set(UNREAD_PREFIX + user.getId(), "0", UNREAD_TTL);
        } catch (RuntimeException ignored) {
        }
    }

    private void pushAfterCommit(Long userId, String eventName, Map<String, Object> payload) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    sseHub.pushToUser(userId, eventName, payload);
                }
            });
        } else {
            sseHub.pushToUser(userId, eventName, payload);
        }
    }

    private void evictUnread(Long userId) {
        try {
            redis.delete(UNREAD_PREFIX + userId);
        } catch (RuntimeException ignored) {
        }
    }

    private static String truncateTitle(String title) {
        if (title == null) {
            return "";
        }
        return title.length() > 128 ? title.substring(0, 128) : title;
    }

    public record NoticeView(Long id, Long claimId, String title, boolean read, Instant createdAt) {
    }
}
