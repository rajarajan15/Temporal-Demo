package com.occlet.issuance.api;

import com.occlet.issuance.engine.PlatformDataConverter;
import io.temporal.common.converter.DataConverter;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;

@SpringBootApplication
@EnableConfigurationProperties(IssuanceProperties.class)
public class ApiApplication {
    public static void main(String[] args) {
        SpringApplication.run(ApiApplication.class, args);
    }

    /** Shared with the other process, so either can be upgraded first (amendment A21). */
    @Bean
    DataConverter platformDataConverter() {
        return PlatformDataConverter.create();
    }
}
