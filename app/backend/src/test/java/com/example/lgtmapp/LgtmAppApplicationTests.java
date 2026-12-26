package com.example.lgtmapp;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

@EnabledIfEnvironmentVariable(named = "ACCOUNT_TEST_DATABASE_URL", matches = ".+")
@SpringBootTest(properties = {"auth.google-client-id=", "auth.google-client-secret="})
class LgtmAppApplicationTests {

    @DynamicPropertySource
    static void database(final DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> System.getenv("ACCOUNT_TEST_DATABASE_URL"));
    }

    @Test
    void contextLoads() {
    }

}
