package com.hebao.risk;

import com.hebao.common.BusinessException;
import com.hebao.recognition.RecognitionProperties;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DynamicSpelRuleEvaluatorTest {

    @Test
    void dryRunMatchesSafeExpressionAndBlocksDangerousClassAccess() {
        DynamicSpelRuleEvaluator evaluator = new DynamicSpelRuleEvaluator(null);
        DynamicSpelRuleEvaluator.DynamicRuleFacts sample = new DynamicSpelRuleEvaluator.DynamicRuleFacts(
                new BigDecimal("1800.00"),
                "餐饮",
                "团队聚餐包含烟酒礼盒",
                3,
                new BigDecimal("800.00"),
                "示例餐饮",
                20
        );
        assertTrue(evaluator.dryRun("#claimAmount >= 1500 && #invoiceCount >= 3", sample));
        assertTrue(evaluator.dryRun("#reason.contains('烟酒')", sample));
        assertFalse(evaluator.dryRun("#claimAmount > 5000", sample));

        assertThrows(BusinessException.class, () ->
                evaluator.dryRun("T(java.lang.Runtime).getRuntime() != null", sample));
    }

    @Test
    void semanticAnalyzerDetectsSensitiveAndMismatchedExpenses() {
        SemanticComplianceAnalyzer analyzer = new SemanticComplianceAnalyzer(
                new RecognitionProperties("", "https://api.openai.com/v1", "gpt-4o-mini")
        );
        var clean = analyzer.analyze("餐饮", "项目组加班晚餐", List.of("某餐饮有限公司"), new BigDecimal("88.00"));
        assertTrue(clean.compliant());

        var sensitive = analyzer.analyze("办公", "购买客户礼品卡", List.of("某商贸公司"), new BigDecimal("500.00"));
        assertFalse(sensitive.compliant());

        var mismatch = analyzer.analyze("交通", "部门火锅聚餐费用", List.of("某火锅店"), new BigDecimal("300.00"));
        assertFalse(mismatch.compliant());
    }
}
