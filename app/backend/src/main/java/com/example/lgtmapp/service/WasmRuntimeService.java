
package com.example.lgtmapp.service;

import com.dylibso.chicory.runtime.Store;
import com.dylibso.chicory.wasi.WasiOptions;
import com.dylibso.chicory.wasi.WasiExitException;
import com.dylibso.chicory.wasi.WasiPreview1;
import com.dylibso.chicory.wasm.Parser;
import com.dylibso.chicory.wasm.WasmModule;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class WasmRuntimeService {

    private final WasmCompilationService wasmCompilationService;

    public String execute(String rawCode) throws Exception {

        Path outputDir = Path.of(
                System.getProperty("java.io.tmpdir"),
                "wasmExecutables"
        );

        Files.createDirectories(outputDir);

        Path execPath = outputDir.resolve(
                UUID.randomUUID() + ".wasm"
        );

        ByteArrayOutputStream stdout = new ByteArrayOutputStream();
        ByteArrayOutputStream stderr = new ByteArrayOutputStream();

        try {
            wasmCompilationService.compile(rawCode, execPath);

            WasiOptions options = WasiOptions.builder()
                    .withStdout(stdout)
                    .withStderr(stderr)
                    .build();

            WasiPreview1 wasi = WasiPreview1.builder()
                    .withOptions(options)
                    .build();

            Store store = new Store()
                    .addFunction(wasi.toHostFunctions());

            WasmModule module;

            try (InputStream input = Files.newInputStream(execPath)) {
                module = Parser.parse(input);
            }

            try {
                store.instantiate("user-program", module);
            } catch (WasiExitException e) {
                if (e.exitCode() != 0) {
                    throw new RuntimeException("WASM process exited with code " + e.exitCode(), e);
                }
            }

            return stdout.toString(StandardCharsets.UTF_8);

        } finally {
            Files.deleteIfExists(execPath);
        }
    }
}
