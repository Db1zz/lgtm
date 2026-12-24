package com.example.lgtmapp.service;

import org.springframework.stereotype.Service;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

@Service
public class WasmCompilationService {
    private static final String EMXX = "/Users/georgiyonischenko/IdeaProjects/lgtm-app/scripts/emsdk/upstream/emscripten/em++";

    public Path compile(String sourceCode, Path outputFile) throws Exception {
        ProcessBuilder builder = new ProcessBuilder(
                EMXX,
                "-O2",
                "-sSTANDALONE_WASM=1",
                "-x",
                "c++",
                "-o",
                outputFile.toAbsolutePath().toString(),
                "-"
        );

        builder.redirectErrorStream(true);

        Process process = builder.start();

        try (var writer = new OutputStreamWriter(process.getOutputStream())) {
                writer.write(sourceCode);
        }

        String outputLog;

        try (var reader = new BufferedReader(
                new InputStreamReader(process.getInputStream()))) {
            outputLog = reader.lines().collect(Collectors.joining());
        } catch (Exception e) {
            throw new RuntimeException("fatal error: " + e);
        }

        boolean finished = process.waitFor(60, TimeUnit.SECONDS);
        if (!finished) {
            process.destroyForcibly();
            throw new RuntimeException("Compilation timed out");
        }

        if (process.exitValue() != 0) {
            throw new RuntimeException(
                    "Compilation failed:\n" + outputLog
            );
        }

        return outputFile;
    }
}
