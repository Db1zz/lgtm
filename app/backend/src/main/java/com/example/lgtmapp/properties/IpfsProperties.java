package com.example.lgtmapp.properties;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.time.Duration;

@Getter
@Setter
@Component
@ConfigurationProperties(prefix = "ipfs")
public class IpfsProperties {
    private String apiUrl = "http://127.0.0.1:5001";
    private Duration apiTimeout = Duration.ofSeconds(10);
    private String gatewayUrl = "http://localhost:8081";
}
