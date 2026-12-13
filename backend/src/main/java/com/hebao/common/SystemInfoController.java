package com.hebao.common;

import com.hebao.claim.SystemSetting;
import com.hebao.recognition.RecognitionProperties;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/system")
public class SystemInfoController {

    private final RecognitionProperties recognitionProperties;
    private final ConfigCacheService configCacheService;

    public SystemInfoController(RecognitionProperties recognitionProperties, ConfigCacheService configCacheService) {
        this.recognitionProperties = recognitionProperties;
        this.configCacheService = configCacheService;
    }

    @GetMapping("/info")
    public ApiResponse<SystemInfo> info() {
        SystemSetting setting = configCacheService.getSystemSetting();
        String companyName = setting != null ? setting.getCompanyName() : "星澜科技";
        return ApiResponse.ok(new SystemInfo(
                recognitionProperties.live() ? "live" : "mock",
                recognitionProperties.live() ? recognitionProperties.model() : "mock-extractor",
                companyName
        ));
    }

    public record SystemInfo(String recognitionMode, String recognitionModel, String companyName) {
    }
}
