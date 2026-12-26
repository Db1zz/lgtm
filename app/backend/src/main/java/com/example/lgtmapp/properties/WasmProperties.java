package com.example.lgtmapp.properties;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;
import org.springframework.util.unit.DataSize;

import java.time.Duration;

@Getter
@Setter
@Component
@ConfigurationProperties(prefix = "wasm")
public class WasmProperties {
    private String emxx = "em++";
    private String compilerMode = "container";
    private String compilerJobDirectory = "";
    private Duration compilationTimeout = Duration.ofSeconds(60);
    private Duration executionTimeout = Duration.ofSeconds(5);
    private DataSize memoryLimit = DataSize.ofMegabytes(10);
    private DataSize outputLimit = DataSize.ofKilobytes(10);

    /** WebAssembly memory is allocated in 64 KiB pages; the limit is rounded down. */
    public int memoryLimitPages() {
        final var pages = memoryLimit.toBytes() / 65536;
        if (pages < 1 || pages > 32768) {
            throw new IllegalStateException("wasm.memory-limit must be between 64KB and 2GB");
        }
        return (int) pages;
    }
}
