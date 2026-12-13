package com.hebao.risk;

import com.hebao.common.BusinessException;
import com.hebao.common.ConfigCacheService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.expression.EvaluationContext;
import org.springframework.expression.Expression;
import org.springframework.expression.ExpressionParser;
import org.springframework.expression.spel.standard.SpelExpressionParser;
import org.springframework.expression.spel.support.SimpleEvaluationContext;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 基于 Spring SpEL 只读安全沙箱（SimpleEvaluationContext）+ AST 本地编译缓存的动态风控规则求值器。
 */
@Service
public class DynamicSpelRuleEvaluator {

    private static final Logger log = LoggerFactory.getLogger(DynamicSpelRuleEvaluator.class);
    private static final int MAX_EXPRESSION_LENGTH = 500;
    private static final int MAX_COMPILED_CACHE_SIZE = 512;
    private static final List<String> FORBIDDEN_TOKENS = List.of(
            "getclass", "class.", "t(", "new ", "runtime", "processbuilder",
            "system.", "thread", "classloader", "forname",
            "repeat(", "replaceall(", "replacefirst(", "matches(", "split(",
            "format(", "formatted(", "indent(", "transform(", "getbytes(", "chars(", "codepoints("
    );
    private static final Pattern FORBIDDEN_CALL_PATTERN = Pattern.compile(
            "(?i)\\b(getclass|forname|repeat|replaceall|replacefirst|matches|split|format|formatted|indent|transform|getbytes|chars|codepoints)\\s*\\("
    );
    private static final Pattern FORBIDDEN_SYNTAX_PATTERN = Pattern.compile(
            "(?i)(?:\\bt\\s*\\(|\\bnew\\s+|\\bclass\\s*\\.|\\bruntime\\b|\\bprocessbuilder\\b|\\bsystem\\s*\\.|\\bthread\\b|\\bclassloader\\b)"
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
                if (evalBoolean(rule.getExpression(), facts)) {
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

    public boolean dryRun(String expression, DynamicRuleFacts sample) {
        try {
            return evalBoolean(expression, sample);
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

    private boolean evalBoolean(String expressionText, DynamicRuleFacts facts) {
        if (expressionText == null || expressionText.isBlank()) {
            return false;
        }
        String trimmed = expressionText.trim();
        if (trimmed.length() > MAX_EXPRESSION_LENGTH) {
            throw new IllegalArgumentException("表达式长度不能超过 " + MAX_EXPRESSION_LENGTH + " 个字符");
        }
        String lower = trimmed.toLowerCase(Locale.ROOT);
        String compact = lower.replaceAll("\\s+", "");
        for (String token : FORBIDDEN_TOKENS) {
            String compactToken = token.replaceAll("\\s+", "");
            if (lower.contains(token) || (!"new".equals(compactToken) && compact.contains(compactToken))) {
                throw new IllegalArgumentException("安全沙箱禁止调用高危类型或字符串放大方法: " + token);
            }
        }
        Matcher callMatcher = FORBIDDEN_CALL_PATTERN.matcher(trimmed);
        if (callMatcher.find()) {
            throw new IllegalArgumentException("安全沙箱禁止调用高危类型或字符串放大方法: " + callMatcher.group(1));
        }
        Matcher syntaxMatcher = FORBIDDEN_SYNTAX_PATTERN.matcher(trimmed);
        if (syntaxMatcher.find()) {
            throw new IllegalArgumentException("安全沙箱禁止访问受限语法或系统类型: " + syntaxMatcher.group().trim());
        }
        Expression expr = compileOrGet(trimmed);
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
        Expression parsed = parser.parseExpression(expressionText);
        if (compiledCache.size() >= MAX_COMPILED_CACHE_SIZE) {
            compiledCache.clear();
        }
        compiledCache.put(expressionText, parsed);
        return parsed;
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
