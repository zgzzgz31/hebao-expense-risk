package com.hebao.claim;

import com.hebao.common.ApiResponse;
import com.hebao.common.ConfigCacheService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.util.List;

@RestController
@RequestMapping("/api/expense-types")
public class ExpenseTypeController {

    private final ConfigCacheService configCacheService;

    public ExpenseTypeController(ConfigCacheService configCacheService) {
        this.configCacheService = configCacheService;
    }

    @GetMapping
    public ApiResponse<List<ExpenseTypeView>> list() {
        List<ExpenseTypeView> types = configCacheService.getEnabledExpenseTypes().stream()
                .map(type -> new ExpenseTypeView(type.getId(), type.getName(), type.getLimitAmount()))
                .toList();
        return ApiResponse.ok(types);
    }

    public record ExpenseTypeView(Long id, String name, BigDecimal limitAmount) {
    }
}
