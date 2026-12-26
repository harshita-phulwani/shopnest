package com.shopnest;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * One codebase, two processes. The "api" profile serves customers, staff and signed events. The "worker"
 * profile holds the gateway key and sends refunds. Run them separately so the web-facing process never
 * has a credential that can move money.
 */
@SpringBootApplication
@ConfigurationPropertiesScan
@EnableScheduling
public class ShopnestApplication {
    public static void main(String[] args) {
        SpringApplication.run(ShopnestApplication.class, args);
    }
}
