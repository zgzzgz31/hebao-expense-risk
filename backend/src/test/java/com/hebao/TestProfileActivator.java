package com.hebao;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.env.EnvironmentPostProcessor;
import org.springframework.core.Ordered;
import org.springframework.core.env.ConfigurableEnvironment;

/**
 * 在未显式指定 Profile（如 IDE 直接运行单个测试类）时自动激活 test Profile，
 * 同时不遮蔽 src/main/resources/application.yml 主配置。
 */
public class TestProfileActivator implements EnvironmentPostProcessor, Ordered {

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        if (environment.getActiveProfiles().length == 0
                && environment.getProperty("spring.profiles.active") == null) {
            environment.addActiveProfile("test");
        }
    }

    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE + 5;
    }
}
