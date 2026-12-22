package com.poker.controller;

import com.poker.service.FeatureFlagService;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
@RequestMapping("/api/config")
public class FeatureConfigController {

    private final FeatureFlagService featureFlagService;

    public FeatureConfigController(FeatureFlagService featureFlagService) {
        this.featureFlagService = featureFlagService;
    }

    @GetMapping("/features")
    public ResponseEntity<Map<String, Boolean>> features() {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(featureFlagService.snapshot());
    }
}
