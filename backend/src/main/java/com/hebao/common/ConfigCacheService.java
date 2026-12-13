package com.hebao.common;

import com.fasterxml.jackson.annotation.JsonAutoDetect;
import com.fasterxml.jackson.annotation.PropertyAccessor;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hebao.claim.ExpenseType;
import com.hebao.claim.ExpenseTypeRepository;
import com.hebao.claim.RuleSetting;
import com.hebao.claim.RuleSettingRepository;
import com.hebao.claim.SystemSetting;
import com.hebao.claim.SystemSettingRepository;
import com.hebao.risk.CustomRiskRule;
import com.hebao.risk.CustomRiskRuleRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 热点配置 Redis 缓存服务，异常时静默降级回源 MySQL。
 */
@Service
public class ConfigCacheService {

    private static final Logger log = LoggerFactory.getLogger(ConfigCacheService.class);
    private static final Duration TTL = Duration.ofMinutes(10);
    private static final String KEY_EXPENSE_TYPES = "cache:expense_types:enabled";
    private static final String KEY_SYSTEM_SETTING = "cache:system_setting:1";
    private static final String KEY_RULE_SETTINGS = "cache:rule_settings:all";
    private static final String KEY_CUSTOM_RULES = "cache:custom_rules:enabled";

    private final StringRedisTemplate redis;
    private final ObjectMapper objectMapper;
    private final ExpenseTypeRepository expenseTypeRepository;
    private final SystemSettingRepository systemSettingRepository;
    private final RuleSettingRepository ruleSettingRepository;
    private final CustomRiskRuleRepository customRiskRuleRepository;

    public ConfigCacheService(
            StringRedisTemplate redis,
            ObjectMapper objectMapper,
            ExpenseTypeRepository expenseTypeRepository,
            SystemSettingRepository systemSettingRepository,
            RuleSettingRepository ruleSettingRepository,
            CustomRiskRuleRepository customRiskRuleRepository
    ) {
        this.redis = redis;
        this.objectMapper = objectMapper.copy()
                .setVisibility(PropertyAccessor.FIELD, JsonAutoDetect.Visibility.ANY);
        this.expenseTypeRepository = expenseTypeRepository;
        this.systemSettingRepository = systemSettingRepository;
        this.ruleSettingRepository = ruleSettingRepository;
        this.customRiskRuleRepository = customRiskRuleRepository;
    }

    public List<ExpenseType> getEnabledExpenseTypes() {
        try {
            String cached = redis.opsForValue().get(KEY_EXPENSE_TYPES);
            if (cached != null && !cached.isBlank()) {
                return objectMapper.readValue(cached, new TypeReference<>() {});
            }
        } catch (Exception exception) {
            log.debug("读取费用类型缓存降级: {}", exception.getMessage());
        }
        List<ExpenseType> fresh = expenseTypeRepository.findByEnabledTrueOrderByIdAsc();
        writeQuietly(KEY_EXPENSE_TYPES, fresh);
        return fresh;
    }

    public SystemSetting getSystemSetting() {
        try {
            String cached = redis.opsForValue().get(KEY_SYSTEM_SETTING);
            if (cached != null && !cached.isBlank()) {
                return objectMapper.readValue(cached, SystemSetting.class);
            }
        } catch (Exception exception) {
            log.debug("读取公司抬头缓存降级: {}", exception.getMessage());
        }
        SystemSetting fresh = systemSettingRepository.findById(1).orElse(null);
        if (fresh != null) {
            writeQuietly(KEY_SYSTEM_SETTING, fresh);
        }
        return fresh;
    }

    public Map<String, RuleSetting> getRuleSettingsMap() {
        try {
            String cached = redis.opsForValue().get(KEY_RULE_SETTINGS);
            if (cached != null && !cached.isBlank()) {
                List<RuleSetting> list = objectMapper.readValue(cached, new TypeReference<>() {});
                return toMap(list);
            }
        } catch (Exception exception) {
            log.debug("读取规则配置缓存降级: {}", exception.getMessage());
        }
        List<RuleSetting> fresh = ruleSettingRepository.findAll();
        writeQuietly(KEY_RULE_SETTINGS, fresh);
        return toMap(fresh);
    }

    public List<CustomRiskRule> getEnabledCustomRules() {
        try {
            String cached = redis.opsForValue().get(KEY_CUSTOM_RULES);
            if (cached != null && !cached.isBlank()) {
                return objectMapper.readValue(cached, new TypeReference<>() {});
            }
        } catch (Exception exception) {
            log.debug("读取动态风控规则缓存降级: {}", exception.getMessage());
        }
        List<CustomRiskRule> fresh = customRiskRuleRepository.findByEnabledTrueOrderByRuleCodeAsc();
        writeQuietly(KEY_CUSTOM_RULES, fresh);
        return fresh;
    }

    public void evictExpenseTypes() {
        deleteQuietly(KEY_EXPENSE_TYPES);
    }

    public void evictSystemSetting() {
        deleteQuietly(KEY_SYSTEM_SETTING);
    }

    public void evictRuleSettings() {
        deleteQuietly(KEY_RULE_SETTINGS);
    }

    public void evictCustomRules() {
        deleteQuietly(KEY_CUSTOM_RULES);
    }

    private void writeQuietly(String key, Object value) {
        try {
            redis.opsForValue().set(key, objectMapper.writeValueAsString(value), TTL);
        } catch (Exception exception) {
            log.debug("写入配置缓存失败 key={}: {}", key, exception.getMessage());
        }
    }

    private void deleteQuietly(String key) {
        try {
            redis.delete(key);
        } catch (Exception exception) {
            log.debug("删除配置缓存失败 key={}: {}", key, exception.getMessage());
        }
    }

    private static Map<String, RuleSetting> toMap(List<RuleSetting> list) {
        Map<String, RuleSetting> map = new HashMap<>();
        for (RuleSetting rule : list) {
            map.put(rule.getRuleCode(), rule);
        }
        return map;
    }
}
