package com.hebao.admin;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.hebao.claim.ExpenseClaim;
import com.hebao.claim.ExpenseClaimRepository;
import com.hebao.claim.ExpenseTypeRepository;
import com.hebao.claim.InvoiceRecordRepository;
import com.hebao.claim.RiskHitRepository;
import com.hebao.common.BusinessException;
import com.hebao.user.AppUser;
import com.hebao.user.AppUserRepository;
import com.hebao.user.CurrentUser;
import com.hebao.user.Role;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 企业费用与风控驾驶舱聚合服务：全链路 SQL 聚合下推（零 findAll 全表加载）+ 按角色部门视野隔离 + Redis 15s 短缓存。
 */
@Service
public class DashboardService {

    private static final Logger log = LoggerFactory.getLogger(DashboardService.class);
    private static final ZoneId SHANGHAI = ZoneId.of("Asia/Shanghai");
    private static final Duration CACHE_TTL = Duration.ofSeconds(15);
    private static final String DASH_CACHE_PREFIX = "cache:dashboard:v5:";
    private static final String GRAPH_CACHE_PREFIX = "cache:risk_graph:v5:";

    private final ExpenseClaimRepository claimRepository;
    private final ExpenseTypeRepository expenseTypeRepository;
    private final InvoiceRecordRepository invoiceRepository;
    private final RiskHitRepository riskHitRepository;
    private final DepartmentRepository departmentRepository;
    private final DepartmentBudgetRepository budgetRepository;
    private final DepartmentBudgetService departmentBudgetService;
    private final AppUserRepository userRepository;
    private final CurrentUser currentUser;
    private final StringRedisTemplate redis;
    private final ObjectMapper objectMapper;

    public DashboardService(
            ExpenseClaimRepository claimRepository,
            ExpenseTypeRepository expenseTypeRepository,
            InvoiceRecordRepository invoiceRepository,
            RiskHitRepository riskHitRepository,
            DepartmentRepository departmentRepository,
            DepartmentBudgetRepository budgetRepository,
            DepartmentBudgetService departmentBudgetService,
            AppUserRepository userRepository,
            CurrentUser currentUser,
            StringRedisTemplate redis,
            ObjectMapper objectMapper
    ) {
        this.claimRepository = claimRepository;
        this.expenseTypeRepository = expenseTypeRepository;
        this.invoiceRepository = invoiceRepository;
        this.riskHitRepository = riskHitRepository;
        this.departmentRepository = departmentRepository;
        this.budgetRepository = budgetRepository;
        this.departmentBudgetService = departmentBudgetService;
        this.userRepository = userRepository;
        this.currentUser = currentUser;
        this.redis = redis;
        this.objectMapper = objectMapper;
    }

    public DashboardView dashboard() {
        Long scopeDeptId = resolveDashboardDepartmentScope();
        String cacheKey = DASH_CACHE_PREFIX + (scopeDeptId == null ? "ALL" : "DEPT_" + scopeDeptId);
        try {
            String cached = redis.opsForValue().get(cacheKey);
            if (cached != null && !cached.isBlank()) {
                return objectMapper.readValue(cached, DashboardView.class);
            }
        } catch (Exception exception) {
            log.debug("读取驾驶舱短缓存降级: {}", exception.getMessage());
        }

        DashboardView fresh = computeDashboardSql(scopeDeptId);
        try {
            redis.opsForValue().set(cacheKey, objectMapper.writeValueAsString(fresh), CACHE_TTL);
        } catch (Exception exception) {
            log.debug("写入驾驶舱短缓存降级: {}", exception.getMessage());
        }
        return fresh;
    }

    public RiskGraphView riskGraph() {
        Long scopeDeptId = resolveDashboardDepartmentScope();
        return getOrComputeRiskGraph(scopeDeptId, null, null);
    }

    private RiskGraphView getOrComputeRiskGraph(
            Long scopeDeptId,
            Map<Long, String> preloadedTypeNames,
            Map<Long, BigDecimal> preloadedTypeLimits
    ) {
        String cacheKey = GRAPH_CACHE_PREFIX + (scopeDeptId == null ? "ALL" : "DEPT_" + scopeDeptId);
        try {
            String cached = redis.opsForValue().get(cacheKey);
            if (cached != null && !cached.isBlank()) {
                return objectMapper.readValue(cached, RiskGraphView.class);
            }
        } catch (Exception exception) {
            log.debug("读取反舞弊图谱短缓存降级: {}", exception.getMessage());
        }

        Map<Long, String> typeNames = preloadedTypeNames;
        Map<Long, BigDecimal> typeLimits = preloadedTypeLimits;
        if (typeNames == null || typeLimits == null) {
            typeNames = new HashMap<>();
            typeLimits = new HashMap<>();
            Map<Long, String> finalNames = typeNames;
            Map<Long, BigDecimal> finalLimits = typeLimits;
            expenseTypeRepository.findAll().forEach(t -> {
                finalNames.put(t.getId(), t.getName());
                finalLimits.put(t.getId(), t.getLimitAmount());
            });
        }
        RiskGraphView fresh = buildRiskGraphSql(scopeDeptId, typeNames, typeLimits);
        try {
            redis.opsForValue().set(cacheKey, objectMapper.writeValueAsString(fresh), CACHE_TTL);
        } catch (Exception exception) {
            log.debug("写入反舞弊图谱短缓存降级: {}", exception.getMessage());
        }
        return fresh;
    }

    public void evictDashboardCache() {
        try {
            redis.delete(DASH_CACHE_PREFIX + "ALL");
            redis.delete(GRAPH_CACHE_PREFIX + "ALL");
            departmentRepository.findAll().forEach(d -> {
                redis.delete(DASH_CACHE_PREFIX + "DEPT_" + d.getId());
                redis.delete(GRAPH_CACHE_PREFIX + "DEPT_" + d.getId());
            });
        } catch (RuntimeException ignored) {
        }
    }

    private DashboardView computeDashboardSql(Long scopeDeptId) {
        Map<Long, String> typeNames = new HashMap<>();
        Map<Long, BigDecimal> typeLimits = new HashMap<>();
        expenseTypeRepository.findAll().forEach(t -> {
            typeNames.put(t.getId(), t.getName());
            typeLimits.put(t.getId(), t.getLimitAmount());
        });

        long totalClaims = 0L;
        long manualCount = 0L;
        long rejectedCount = 0L;
        long approvedCount = 0L;
        long paidCount = 0L;
        long autoPassCount = 0L;
        BigDecimal totalApprovedAmount = BigDecimal.ZERO;
        BigDecimal paidAmount = BigDecimal.ZERO;
        Map<String, Long> byStatus = new LinkedHashMap<>();

        for (Object[] row : claimRepository.aggregateStatusFunnelScoped(scopeDeptId)) {
            String status = String.valueOf(row[0]);
            long cnt = toLong(row[1]);
            BigDecimal amt = toBigDecimal(row[2]);
            long manual = toLong(row[3]);
            long autoPass = toLong(row[4]);

            byStatus.put(status, cnt);
            totalClaims += cnt;
            manualCount += manual;
            autoPassCount += autoPass;

            if (ExpenseClaim.APPROVED.equals(status)) {
                approvedCount += cnt;
                totalApprovedAmount = totalApprovedAmount.add(amt);
            } else if (ExpenseClaim.PAID.equals(status)) {
                paidCount += cnt;
                paidAmount = paidAmount.add(amt);
                totalApprovedAmount = totalApprovedAmount.add(amt);
            } else if (ExpenseClaim.REJECTED.equals(status)) {
                rejectedCount += cnt;
            }
        }

        Map<String, BigDecimal> byExpenseType = new LinkedHashMap<>();
        for (Object[] row : claimRepository.sumApprovedAmountByCategoryScoped(scopeDeptId)) {
            Long typeId = toLong(row[0]);
            BigDecimal amt = toBigDecimal(row[1]);
            String tName = typeNames.getOrDefault(typeId, "其他");
            byExpenseType.merge(tName, amt, BigDecimal::add);
        }

        YearMonth nowMonth = YearMonth.now(SHANGHAI);
        Map<String, MonthlyTrendPoint> monthMap = new LinkedHashMap<>();
        for (int i = 5; i >= 0; i--) {
            String m = nowMonth.minusMonths(i).toString();
            monthMap.put(m, new MonthlyTrendPoint(m, 0L, BigDecimal.ZERO, BigDecimal.ZERO));
        }
        Instant sixMonthsStart = nowMonth.minusMonths(5).atDay(1).atStartOfDay(SHANGHAI).toInstant();
        for (Object[] row : claimRepository.aggregateMonthlyTrendScoped(sixMonthsStart, scopeDeptId)) {
            String ym = String.valueOf(row[0]);
            if (monthMap.containsKey(ym)) {
                monthMap.put(ym, new MonthlyTrendPoint(
                        ym,
                        toLong(row[1]),
                        toBigDecimal(row[2]),
                        toBigDecimal(row[3])
                ));
            }
        }
        List<MonthlyTrendPoint> monthlyTrend = List.copyOf(monthMap.values());

        Map<String, Long> byRule = new LinkedHashMap<>();
        for (Object[] row : riskHitRepository.countByRuleCodeScoped(scopeDeptId)) {
            byRule.put(String.valueOf(row[0]), toLong(row[1]));
        }

        String currentMonth = nowMonth.toString();
        departmentBudgetService.ensureAllDepartmentsInitialized(currentMonth);
        Map<Long, DepartmentBudget> budgetByDept = new HashMap<>();
        budgetRepository.findByBudgetMonthOrderByDepartmentIdAsc(currentMonth)
                .forEach(b -> budgetByDept.put(b.getDepartmentId(), b));
        List<AdminService.BudgetView> deptBudgets = departmentRepository.findAll().stream()
                .filter(dept -> scopeDeptId == null || scopeDeptId.equals(dept.getId()))
                .map(dept -> {
                    DepartmentBudget b = budgetByDept.get(dept.getId());
                    BigDecimal limit = b == null ? BigDecimal.ZERO : b.getMonthlyLimit();
                    BigDecimal frozen = b == null ? BigDecimal.ZERO : b.getFrozenAmount();
                    BigDecimal spent = b == null ? BigDecimal.ZERO : b.getSpentAmount();
                    BigDecimal available = limit.subtract(frozen).subtract(spent);
                    double usage = limit.compareTo(BigDecimal.ZERO) > 0
                            ? frozen.add(spent).divide(limit, 4, RoundingMode.HALF_UP)
                            .multiply(new BigDecimal("100")).doubleValue()
                            : 0.0;
                    return new AdminService.BudgetView(dept.getId(), dept.getName(), currentMonth, limit, frozen, spent, available, usage);
                })
                .toList();

        long recognizingCount = byStatus.getOrDefault(ExpenseClaim.RECOGNIZING, 0L);
        long evaluatedClaims = Math.max(0L, totalClaims - recognizingCount);
        double autoPassRate = evaluatedClaims > 0
                ? BigDecimal.valueOf(autoPassCount * 100.0 / evaluatedClaims).setScale(1, RoundingMode.HALF_UP).doubleValue()
                : 0.0;
        double avgBudgetUsage = deptBudgets.isEmpty()
                ? 0.0
                : BigDecimal.valueOf(deptBudgets.stream().mapToDouble(AdminService.BudgetView::usagePercent).average().orElse(0.0))
                .setScale(1, RoundingMode.HALF_UP).doubleValue();

        RiskFunnel funnel = new RiskFunnel(
                totalClaims,
                autoPassCount,
                manualCount,
                approvedCount + paidCount,
                paidCount,
                rejectedCount
        );

        RiskGraphView graph = getOrComputeRiskGraph(scopeDeptId, typeNames, typeLimits);

        return new DashboardView(
                totalClaims,
                totalApprovedAmount,
                paidAmount,
                paidCount,
                autoPassRate,
                manualCount + rejectedCount,
                avgBudgetUsage,
                byStatus,
                byExpenseType,
                byRule,
                deptBudgets,
                monthlyTrend,
                funnel,
                graph
        );
    }

    private RiskGraphView buildRiskGraphSql(
            Long scopeDeptId,
            Map<Long, String> typeNames,
            Map<Long, BigDecimal> typeLimits
    ) {
        List<Object[]> edgeRows = invoiceRepository.aggregateEmployeeSellerEdges(scopeDeptId);
        Map<Long, String> depts = new HashMap<>();
        departmentRepository.findAll().forEach(d -> depts.put(d.getId(), d.getName()));

        Set<Long> involvedUserIds = new LinkedHashSet<>();
        edgeRows.forEach(r -> involvedUserIds.add(toLong(r[0])));

        Instant recentCutoff = Instant.now().minus(14, ChronoUnit.DAYS);
        List<Object[]> splitRows = claimRepository.findSplitClaimClustersScoped(recentCutoff, scopeDeptId);
        splitRows.forEach(r -> involvedUserIds.add(toLong(r[0])));

        Map<Long, AppUser> users = new HashMap<>();
        if (!involvedUserIds.isEmpty()) {
            userRepository.findAllById(involvedUserIds).forEach(u -> users.put(u.getId(), u));
        }

        Map<String, Set<Long>> sellerToEmployees = new LinkedHashMap<>();
        Map<String, BigDecimal> sellerAmount = new HashMap<>();
        Map<String, Integer> sellerCount = new HashMap<>();
        Map<String, Integer> sellerMaxTamper = new HashMap<>();
        Map<Long, BigDecimal> empAmount = new LinkedHashMap<>();
        Map<Long, Integer> empCount = new LinkedHashMap<>();
        List<EdgeRecord> edges = new ArrayList<>(edgeRows.size());

        for (Object[] row : edgeRows) {
            Long uid = toLong(row[0]);
            String seller = String.valueOf(row[1]);
            int invCnt = (int) toLong(row[2]);
            BigDecimal amt = toBigDecimal(row[3]);
            int maxTamper = (int) toLong(row[4]);
            int maxClaimRisk = (int) toLong(row[5]);

            sellerToEmployees.computeIfAbsent(seller, k -> new LinkedHashSet<>()).add(uid);
            sellerAmount.merge(seller, amt, BigDecimal::add);
            sellerCount.merge(seller, invCnt, Integer::sum);
            sellerMaxTamper.merge(seller, maxTamper, Math::max);
            empAmount.merge(uid, amt, BigDecimal::add);
            empCount.merge(uid, invCnt, Integer::sum);
            edges.add(new EdgeRecord(uid, seller, invCnt, amt, maxTamper >= 50 || maxClaimRisk >= 30));
        }

        List<SuspiciousInsight> insights = new ArrayList<>();
        for (Object[] alert : invoiceRepository.findHighTamperAlertsScoped(scopeDeptId)) {
            String claimNo = String.valueOf(alert[0]);
            String seller = String.valueOf(alert[1]);
            int score = (int) toLong(alert[2]);
            String notes = alert[3] == null ? null : String.valueOf(alert[3]);
            insights.add(new SuspiciousInsight(
                    "TAMPER",
                    "票面视觉防伪异常：" + claimNo,
                    "销方「" + seller + "」票据视觉篡改风险分达 " + score + " 分" + (notes != null && !notes.isBlank() ? "（" + notes + "）" : ""),
                    score >= 80 ? "HIGH" : "MEDIUM"
            ));
        }

        List<GraphNode> nodes = new ArrayList<>();
        Set<String> addedNodeIds = new LinkedHashSet<>();

        for (Map.Entry<Long, Integer> entry : empCount.entrySet()) {
            Long uid = entry.getKey();
            AppUser u = users.get(uid);
            String empName = u == null ? "员工#" + uid : u.getDisplayName();
            String deptName = u == null ? "" : depts.getOrDefault(u.getDepartmentId(), "");
            String nodeId = "emp_" + uid;
            if (addedNodeIds.add(nodeId)) {
                int size = Math.min(54, 26 + entry.getValue() * 5);
                BigDecimal total = empAmount.getOrDefault(uid, BigDecimal.ZERO);
                nodes.add(new GraphNode(
                        nodeId,
                        empName,
                        0,
                        size,
                        total,
                        deptName + " · 累计 " + entry.getValue() + " 张发票 · ¥" + total.setScale(2, RoundingMode.HALF_UP)
                ));
            }
        }

        for (Map.Entry<String, Set<Long>> entry : sellerToEmployees.entrySet()) {
            String seller = entry.getKey();
            int distinctEmps = entry.getValue().size();
            int count = sellerCount.getOrDefault(seller, 0);
            BigDecimal total = sellerAmount.getOrDefault(seller, BigDecimal.ZERO);
            int maxTamper = sellerMaxTamper.getOrDefault(seller, 0);
            boolean highRiskSeller = (distinctEmps >= 2 && count >= 3) || maxTamper >= 50;
            String nodeId = "seller_" + seller;
            if (addedNodeIds.add(nodeId)) {
                int size = Math.min(62, 24 + count * 6);
                nodes.add(new GraphNode(
                        nodeId,
                        seller,
                        highRiskSeller ? 2 : 1,
                        size,
                        total,
                        "关联 " + distinctEmps + " 名员工 · " + count + " 张发票 · 合计 ¥" + total.setScale(2, RoundingMode.HALF_UP)
                ));
            }
            if (distinctEmps >= 2 && count >= 3) {
                insights.add(new SuspiciousInsight(
                        "SHARED_SELLER",
                        "高频共用销方聚集：「" + seller + "」",
                        "共有 " + distinctEmps + " 名不同员工在该销方累计开票 " + count + " 次，合计 ¥"
                                + total.setScale(2, RoundingMode.HALF_UP) + "，建议核查是否存在集中虚开或关联交易",
                        distinctEmps >= 3 ? "HIGH" : "MEDIUM"
                ));
            }
        }

        List<GraphLink> links = edges.stream()
                .map(ea -> {
                    boolean shared = sellerToEmployees.getOrDefault(ea.seller(), Set.of()).size() >= 2
                            && sellerCount.getOrDefault(ea.seller(), 0) >= 3;
                    return new GraphLink(
                            "emp_" + ea.userId(),
                            "seller_" + ea.seller(),
                            ea.total(),
                            ea.count(),
                            ea.suspicious() || shared
                    );
                })
                .toList();

        for (Object[] split : splitRows) {
            Long uid = toLong(split[0]);
            Long typeId = toLong(split[1]);
            long cnt = toLong(split[2]);
            BigDecimal sum = toBigDecimal(split[3]);
            AppUser u = users.get(uid);
            String name = u == null ? "员工#" + uid : u.getDisplayName();
            String tName = typeNames.getOrDefault(typeId, "报销");
            BigDecimal limit = typeLimits.getOrDefault(typeId, BigDecimal.ZERO);
            insights.add(new SuspiciousInsight(
                    "SPLIT_CLAIM",
                    "疑似拆单避限：" + name + "（" + tName + "）",
                    "近 14 天内分 " + cnt + " 笔提交均低于单笔限额（¥" + limit + "），累计达 ¥"
                            + sum.setScale(2, RoundingMode.HALF_UP) + "，触发 R013 拆单预警特征",
                    "HIGH"
            ));
        }

        insights.sort(Comparator.comparingInt(i -> "HIGH".equals(i.severity()) ? 0 : 1));
        return new RiskGraphView(nodes, links, insights.stream().limit(12).toList());
    }

    /**
     * 管理员、财务与顶级总监（managerId == null）查看全公司视野；基层部门主管仅查看本部门视野，防止跨部门数据越权泄露。
     */
    private Long resolveDashboardDepartmentScope() {
        AppUser user = currentUser.require();
        if (user.getRole() == Role.ADMIN || user.getRole() == Role.FINANCE) {
            return null;
        }
        if (user.getRole() == Role.MANAGER) {
            return user.getManagerId() == null ? null : user.getDepartmentId();
        }
        throw new BusinessException(403, "仅管理员、财务或主管可查看企业经营与风控驾驶舱");
    }

    private static long toLong(Object val) {
        if (val == null) {
            return 0L;
        }
        if (val instanceof Number n) {
            return n.longValue();
        }
        return Long.parseLong(String.valueOf(val));
    }

    private static BigDecimal toBigDecimal(Object val) {
        if (val == null) {
            return BigDecimal.ZERO;
        }
        if (val instanceof BigDecimal bd) {
            return bd;
        }
        return new BigDecimal(String.valueOf(val));
    }

    private record EdgeRecord(Long userId, String seller, int count, BigDecimal total, boolean suspicious) {
    }

    public record MonthlyTrendPoint(String month, long count, BigDecimal amount, BigDecimal approvedAmount) {
    }

    public record RiskFunnel(
            long total,
            long autoPass,
            long manualReview,
            long approved,
            long paid,
            long rejected
    ) {
    }

    public record GraphNode(
            String id,
            String name,
            int category,
            int symbolSize,
            BigDecimal value,
            String detail
    ) {
    }

    public record GraphLink(
            String source,
            String target,
            BigDecimal value,
            int invoiceCount,
            boolean suspicious
    ) {
    }

    public record SuspiciousInsight(String type, String title, String detail, String severity) {
    }

    public record RiskGraphView(
            List<GraphNode> nodes,
            List<GraphLink> links,
            List<SuspiciousInsight> suspiciousClusters
    ) {
    }

    public record DashboardView(
            long totalClaims,
            BigDecimal totalApprovedAmount,
            BigDecimal paidAmount,
            long paidCount,
            double autoPassRate,
            long interceptedCount,
            double avgBudgetUsagePercent,
            Map<String, Long> byStatus,
            Map<String, BigDecimal> byExpenseType,
            Map<String, Long> byRule,
            List<AdminService.BudgetView> departmentBudgets,
            List<MonthlyTrendPoint> monthlyTrend,
            RiskFunnel riskFunnel,
            RiskGraphView riskGraph
    ) {
    }
}
