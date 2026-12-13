package com.hebao.admin;

import com.hebao.common.ApiResponse;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/stats")
public class DashboardController {

    private final DashboardService dashboardService;

    public DashboardController(DashboardService dashboardService) {
        this.dashboardService = dashboardService;
    }

    @GetMapping("/dashboard")
    public ApiResponse<DashboardService.DashboardView> dashboard() {
        return ApiResponse.ok(dashboardService.dashboard());
    }

    @GetMapping("/risk-graph")
    public ApiResponse<DashboardService.RiskGraphView> riskGraph() {
        return ApiResponse.ok(dashboardService.riskGraph());
    }
}
