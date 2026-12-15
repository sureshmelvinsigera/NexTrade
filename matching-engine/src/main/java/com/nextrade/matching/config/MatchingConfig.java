package com.nextrade.matching.config;

import com.nextrade.matching.MatchingService;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class MatchingConfig {

    @Bean
    public MatchingService matchingService() {
        return new MatchingService();
    }
}
