package com.example.lgtmapp;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
public class LgtmAppApplication {

    public static void main(final String[] args) {
        SpringApplication.run(LgtmAppApplication.class, args);
    }

}
