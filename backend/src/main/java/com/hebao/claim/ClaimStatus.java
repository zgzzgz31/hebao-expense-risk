package com.hebao.claim;

import java.util.EnumSet;
import java.util.Set;

/**
 * 报销单状态机定义，校验合法的状态流转。
 */
public enum ClaimStatus {
    RECOGNIZING,
    PENDING_FINANCE,
    PENDING_MANAGER,
    APPROVED,
    PAID,
    REJECTED,
    CANCELLED;

    public boolean canTransitionTo(ClaimStatus next) {
        if (next == null) {
            return false;
        }
        return allowedNext().contains(next);
    }

    private Set<ClaimStatus> allowedNext() {
        return switch (this) {
            case RECOGNIZING -> EnumSet.of(PENDING_FINANCE, PENDING_MANAGER, REJECTED, CANCELLED);
            case PENDING_FINANCE -> EnumSet.of(RECOGNIZING, PENDING_MANAGER, REJECTED, CANCELLED);
            case PENDING_MANAGER -> EnumSet.of(PENDING_MANAGER, APPROVED, REJECTED, CANCELLED);
            case APPROVED -> EnumSet.of(PAID);
            case PAID, REJECTED, CANCELLED -> EnumSet.noneOf(ClaimStatus.class);
        };
    }

    public static ClaimStatus parse(String status) {
        return ClaimStatus.valueOf(status);
    }
}
