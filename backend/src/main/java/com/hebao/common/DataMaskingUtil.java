package com.hebao.common;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 敏感字段脱敏工具：用于税号、银行流水/账号及内嵌文本按角色展示脱敏。
 */
public final class DataMaskingUtil {

    private static final Pattern EMBEDDED_TAX_NO = Pattern.compile("(?<![0-9A-Za-z])([0-9]{2}[0-9A-Z]{13,18})(?![0-9A-Za-z])");

    private DataMaskingUtil() {
    }

    public static String maskTaxNo(String taxNo) {
        if (taxNo == null || taxNo.isBlank()) {
            return taxNo;
        }
        String trimmed = taxNo.trim();
        if (trimmed.length() <= 6) {
            return "***";
        }
        if (trimmed.length() <= 10) {
            return trimmed.substring(0, 3) + "****" + trimmed.substring(trimmed.length() - 2);
        }
        return trimmed.substring(0, 6) + "********" + trimmed.substring(trimmed.length() - 4);
    }

    public static String maskBankRef(String ref) {
        if (ref == null || ref.isBlank()) {
            return ref;
        }
        String trimmed = ref.trim();
        if (trimmed.length() <= 6) {
            return "***";
        }
        if (trimmed.length() <= 10) {
            return trimmed.substring(0, 2) + "****" + trimmed.substring(trimmed.length() - 2);
        }
        return trimmed.substring(0, 4) + "****" + trimmed.substring(trimmed.length() - 4);
    }

    public static String maskEmbeddedTaxNos(String text) {
        if (text == null || text.isBlank()) {
            return text;
        }
        Matcher matcher = EMBEDDED_TAX_NO.matcher(text);
        StringBuilder sb = new StringBuilder();
        while (matcher.find()) {
            String candidate = matcher.group(1);
            // 仅脱敏含大写字母或标准 15/18/20 位税号格式，避免误伤普通纯数字长发票号（如 20 位全数字数电票号以 24/25/26 开头）
            boolean hasUpperAlpha = false;
            for (int i = 0; i < candidate.length(); i++) {
                char ch = candidate.charAt(i);
                if (ch >= 'A' && ch <= 'Z') {
                    hasUpperAlpha = true;
                    break;
                }
            }
            String replacement = (hasUpperAlpha || candidate.length() == 18 || candidate.length() == 15)
                    ? maskTaxNo(candidate)
                    : candidate;
            matcher.appendReplacement(sb, Matcher.quoteReplacement(replacement));
        }
        matcher.appendTail(sb);
        return sb.toString();
    }
}
