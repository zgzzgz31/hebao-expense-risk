package com.hebao.recognition;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "hebao.recognition")
public record RecognitionProperties(String apiKey, String baseUrl, String model) {

    public boolean live() {
        return apiKey != null && !apiKey.isBlank();
    }
}
