package com.hebao.risk;

import com.hebao.common.BusinessException;
import com.hebao.common.ConfigCacheService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.expression.EvaluationContext;
import org.springframework.expression.Expression;
import org.springframework.expression.ExpressionParser;
import org.springframework.expression.spel.SpelNode;
import org.springframework.expression.spel.ast.CompoundExpression;
import org.springframework.expression.spel.ast.Elvis;
import org.springframework.expression.spel.ast.Literal;
import org.springframework.expression.spel.ast.MethodReference;
import org.springframework.expression.spel.ast.OpAnd;
import org.springframework.expression.spel.ast.OpDivide;
import org.springframework.expression.spel.ast.OpEQ;
import org.springframework.expression.spel.ast.OpGE;
import org.springframework.expression.spel.ast.OpGT;
import org.springframework.expression.spel.ast.OpLE;
import org.springframework.expression.spel.ast.OpLT;
import org.springframework.expression.spel.ast.OpMinus;
import org.springframework.expression.spel.ast.OpModulus;
import org.springframework.expression.spel.ast.OpMultiply;
import org.springframework.expression.spel.ast.OpNE;
import org.springframework.expression.spel.ast.OpOr;
import org.springframework.expression.spel.ast.OpPlus;
import org.springframework.expression.spel.ast.OperatorBetween;
import org.springframework.expression.spel.ast.OperatorMatches;
import org.springframework.expression.spel.ast.OperatorNot;
import org.springframework.expression.spel.ast.PropertyOrFieldReference;
import org.springframework.expression.spel.ast.Ternary;
import org.springframework.expression.spel.ast.VariableReference;
import org.springframework.expression.spel.standard.SpelExpression;
import org.springframework.expression.spel.standard.SpelExpressionParser;
import org.springframework.expression.spel.support.SimpleEvaluationContext;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 基于 Spring SpEL AST 节点白名单校验 + 只读安全沙箱（SimpleEvaluationContext）+ 本地编译缓存的动态风控规则求值器。
 */
@Service
public class DynamicSpelRuleEvaluator {

    private static final Logger log = LoggerFactory.getLogger(DynamicSpelRuleEvaluator.class);
    private static final int MAX_EXPRESSION_LENGTH = 500;
    private static final int MAX_COMPILED_CACHE_SIZE = 512;
    private static final int MAX_AST_NODES = 120;
    private static final int MAX_AST_DEPTH = 20;

    private static final Set<String> ALLOWED_VARIABLES = Set.of(
            "claimAmount",
            "expenseTypeName",
            "reason",
            "invoiceCount",
            "maxInvoiceTotal",
            "sellerNames",
            "riskScore"
    );

    private static final Set<String> ALLOWED_PROPERTIES = Set.of(
            "claimAmount",
            "expenseTypeName",
            "reason",
            "invoiceCount",
            "maxInvoiceTotal",
            "sellerNames",
            "riskScore",
            "empty",
            "blank"
    );

    private static final Set<String> ALLOWED_METHODS = Set.of(
            "contains",
            "startsWith",
            "endsWith",
            "equals",
            "equalsIgnoreCase",
            "length",
            "isEmpty",
            "isBlank",
            "trim",
            "toLowerCase",
            "toUpperCase",
            "indexOf",
            "compareTo",
            "abs",
            "intValue",
            "doubleValue",
            "signum",
            "add",
            "subtract",
            "multiply"
    );

    private static final Set<Class<? extends SpelNode>> ALLOWED_OPERATOR_NODES = Set.of(
            CompoundExpression.class,
            OpAnd.class,
            OpOr.class,
            OperatorNot.class,
            Ternary.class,
            Elvis.class,
            OpEQ.class,
            OpNE.class,
            OpLT.class,
            OpLE.class,
            OpGT.class,
            OpGE.class,
            OperatorBetween.class,
            OpPlus.class,
            OpMinus.class,
            OpMultiply.class,
            OpDivide.class,
            OpModulus.class
    );

    private final CustomRiskRuleRepository customRiskRuleRepository;
    private final ConfigCacheService configCacheService;
    private final ExpressionParser parser = new SpelExpressionParser();
    private final Map<String, Expression> compiledCache = new ConcurrentHashMap<>();

    public DynamicSpelRuleEvaluator(CustomRiskRuleRepository customRiskRuleRepository) {
        this(customRiskRuleRepository, null);
    }

    @Autowired
    public DynamicSpelRuleEvaluator(
            CustomRiskRuleRepository customRiskRuleRepository,
            ConfigCacheService configCacheService
    ) {
        this.customRiskRuleRepository = customRiskRuleRepository;
        this.configCacheService = configCacheService;
    }

    public EvaluationOutcome evaluateAll(DynamicRuleFacts facts) {
        List<CustomRiskRule> rules = configCacheService != null
                ? configCacheService.getEnabledCustomRules()
                : customRiskRuleRepository.findByEnabledTrueOrderByRuleCodeAsc();
        List<RiskEngine.Hit> hits = new ArrayList<>();
        int extraScore = 0;
        for (CustomRiskRule rule : rules) {
            try {
                if (evalBoolean(rule.getExpression(), facts, true)) {
                    RiskLevel level = RiskLevel.valueOf(rule.getRiskLevel());
                    hits.add(new RiskEngine.Hit(rule.getRuleCode(), level, rule.getMessageTemplate(), null));
                    extraScore += Math.max(0, rule.getScoreWeight());
                }
            } catch (Exception exception) {
                log.warn("动态规则 {} 表达式求值失败: {}", rule.getRuleCode(), exception.getMessage());
            }
        }
        return new EvaluationOutcome(hits, extraScore);
    }

    /**
     * 试跑校验仅执行 AST 白名单编译与单次求值，不写入常驻编译缓存以防缓存污染。
     */
    public boolean dryRun(String expression, DynamicRuleFacts sample) {
        try {
            return evalBoolean(expression, sample, false);
        } catch (Exception exception) {
            throw new BusinessException(400, "SpEL 表达式不合法或不允许访问该属性: " + exception.getMessage());
        }
    }

    public void evictCompiledCache() {
        compiledCache.clear();
        if (configCacheService != null) {
            configCacheService.evictCustomRules();
        }
    }

    private boolean evalBoolean(String expressionText, DynamicRuleFacts facts, boolean useCache) {
        if (expressionText == null || expressionText.isBlank()) {
            return false;
        }
        String trimmed = expressionText.trim();
        if (trimmed.length() > MAX_EXPRESSION_LENGTH) {
            throw new IllegalArgumentException("表达式长度不能超过 " + MAX_EXPRESSION_LENGTH + " 个字符");
        }
        Expression expr = useCache ? compileOrGet(trimmed) : parseAndValidate(trimmed);
        EvaluationContext context = SimpleEvaluationContext.forReadOnlyDataBinding()
                .withInstanceMethods()
                .withRootObject(facts)
                .build();
        context.setVariable("claimAmount", facts.claimAmount());
        context.setVariable("expenseTypeName", truncateInput(facts.expenseTypeName(), 64));
        context.setVariable("reason", truncateInput(facts.reason(), 300));
        context.setVariable("invoiceCount", facts.invoiceCount());
        context.setVariable("maxInvoiceTotal", facts.maxInvoiceTotal());
        context.setVariable("sellerNames", truncateInput(facts.sellerNames(), 500));
        context.setVariable("riskScore", facts.riskScore());
        Boolean matched = expr.getValue(context, Boolean.class);
        return Boolean.TRUE.equals(matched);
    }

    private Expression compileOrGet(String expressionText) {
        Expression cached = compiledCache.get(expressionText);
        if (cached != null) {
            return cached;
        }
        Expression parsed = parseAndValidate(expressionText);
        if (compiledCache.size() >= MAX_COMPILED_CACHE_SIZE) {
            compiledCache.clear();
        }
        compiledCache.put(expressionText, parsed);
        return parsed;
    }

    private Expression parseAndValidate(String expressionText) {
        Expression parsed = parser.parseExpression(expressionText);
        if (!(parsed instanceof SpelExpression spelExpression)) {
            throw new IllegalArgumentException("安全沙箱仅允许标准 SpEL 布尔表达式");
        }
        SpelNode root = spelExpression.getAST();
        if (root == null) {
            throw new IllegalArgumentException("空表达式");
        }
        int[] nodeCounter = new int[]{0};
        validateAstNode(root, 0, nodeCounter);
        return parsed;
    }

    private static void validateAstNode(SpelNode node, int depth, int[] nodeCounter) {
        if (depth > MAX_AST_DEPTH) {
            throw new IllegalArgumentException("安全沙箱禁止嵌套深度超过 " + MAX_AST_DEPTH + " 层的表达式");
        }
        if (++nodeCounter[0] > MAX_AST_NODES) {
            throw new IllegalArgumentException("安全沙箱禁止语法节点数超过 " + MAX_AST_NODES + " 的复杂表达式");
        }
        if (node instanceof OperatorMatches) {
            throw new IllegalArgumentException("安全沙箱禁止使用 matches 正则匹配运算符以防 ReDoS 攻击");
        }
        if (node instanceof Literal) {
            // 字符串/数值/布尔字面量本身安全，不误伤包含 t( 等字符的业务关键字
            return;
        }
        if (node instanceof VariableReference varRef) {
            String raw = varRef.toStringAST();
            String varName = raw != null && raw.startsWith("#") ? raw.substring(1) : raw;
            if (!ALLOWED_VARIABLES.contains(varName)) {
                throw new IllegalArgumentException("安全沙箱禁止访问未授权变量: " + raw);
            }
            return;
        }
        if (node instanceof PropertyOrFieldReference propRef) {
            String propName = propRef.getName();
            if (!ALLOWED_PROPERTIES.contains(propName)) {
                throw new IllegalArgumentException("安全沙箱禁止访问未授权属性: " + propName);
            }
            return;
        }
        if (node instanceof MethodReference methodRef) {
            String methodName = methodRef.getName();
            if (!ALLOWED_METHODS.contains(methodName)) {
                throw new IllegalArgumentException("安全沙箱禁止调用高危或未授权方法: " + methodName);
            }
        } else if (!ALLOWED_OPERATOR_NODES.contains(node.getClass())) {
            throw new IllegalArgumentException("安全沙箱禁止使用受限语法节点: " + node.getClass().getSimpleName());
        }

        int childCount = node.getChildCount();
        for (int i = 0; i < childCount; i++) {
            validateAstNode(node.getChild(i), depth + 1, nodeCounter);
        }
    }

    private static String truncateInput(String value, int maxLen) {
        if (value == null) {
            return "";
        }
        return value.length() > maxLen ? value.substring(0, maxLen) : value;
    }

    public record DynamicRuleFacts(
            BigDecimal claimAmount,
            String expenseTypeName,
            String reason,
            int invoiceCount,
            BigDecimal maxInvoiceTotal,
            String sellerNames,
            int riskScore
    ) {
    }

    public record EvaluationOutcome(List<RiskEngine.Hit> hits, int extraScore) {
    }
}
