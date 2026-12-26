package com.example.lgtmapp.service;

import com.example.lgtmapp.properties.WasmProperties;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

@Service
@RequiredArgsConstructor
public class WasmCompilationService {
    private final WasmProperties wasmProperties;

    public Path compile(final String sourceCode, final Path outputFile) throws Exception {
        final var timeoutMillis = wasmProperties.getCompilationTimeout().toMillis();
        if (timeoutMillis < 1) {
            throw new IllegalArgumentException("wasm.compilation-timeout must be at least 1ms");
        }

        final var tempDir = Files.createTempDirectory(outputFile.toAbsolutePath().getParent(), "wasm-compile-");
        final var input = tempDir.resolve("input.cpp");
        final var log = tempDir.resolve("compiler.log");
        try {
            Files.writeString(input, sourceCode, StandardCharsets.UTF_8);
            final var builder = new ProcessBuilder(
                    wasmProperties.getEmxx(),
                    "-O2",
                    "-sSTANDALONE_WASM=1",
                    // Growth is enabled so that the runtime sees (and refuses) requests for more memory.
                    "-sINITIAL_MEMORY=" + wasmProperties.memoryLimitPages() * 65536L,
                    "-sALLOW_MEMORY_GROWTH=1",
                    "-x",
                    "c++",
                    "-o",
                    outputFile.toAbsolutePath().toString(),
                    "-"
            );
            builder.redirectInput(input.toFile());
            builder.redirectErrorStream(true);
            builder.redirectOutput(log.toFile());

            if (runCompiler(builder, timeoutMillis) != 0) {
                final var output = Files.readString(log, StandardCharsets.UTF_8);
                // Static data alone does not fit within the memory limit.
                if (output.contains("wasm-ld: error: initial memory too small")) {
                    throw WasmRuntimeService.memoryLimitExceeded(wasmProperties);
                }
                throw new RuntimeException("Compilation failed:\n" + output);
            }
            return outputFile;
        } finally {
            Files.deleteIfExists(input);
            Files.deleteIfExists(log);
            Files.deleteIfExists(tempDir);
        }
    }

    private int runCompiler(final ProcessBuilder builder, final long timeoutMillis)
            throws IOException, InterruptedException {
        final var process = builder.start();
        try {
            if (!process.waitFor(timeoutMillis, TimeUnit.MILLISECONDS)) {
                throw new RuntimeException("Compilation timed out");
            }
            return process.exitValue();
        } finally {
            if (process.isAlive()) {
                stopProcess(process);
            }
        }
    }

    private void stopProcess(final Process process) throws InterruptedException {
        process.descendants().toList().reversed().forEach(descendant -> descendant.destroyForcibly());
        process.destroyForcibly();
        process.waitFor();
    }
}
