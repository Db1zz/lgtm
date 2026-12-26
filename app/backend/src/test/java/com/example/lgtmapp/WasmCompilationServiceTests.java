package com.example.lgtmapp;

import com.example.lgtmapp.properties.WasmProperties;
import com.example.lgtmapp.service.WasmCompilationService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.env.SystemEnvironmentPropertySource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class WasmCompilationServiceTests {
    private final Path tempDir;

    WasmCompilationServiceTests(@TempDir final Path tempDir) {
        this.tempDir = tempDir;
    }

    @Test
    void bindsCompilerSettingsFromEnvironment() {
        final var environment = new StandardEnvironment();
        environment.getPropertySources().addFirst(new SystemEnvironmentPropertySource(
                "test", Map.of("WASM_EMXX", "/custom/em++", "WASM_COMPILATION_TIMEOUT", "150ms")));
        final var properties = Binder.get(environment)
                .bind("wasm", Bindable.of(WasmProperties.class)).get();

        assertEquals("/custom/em++", properties.getEmxx());
        assertEquals(Duration.ofMillis(150), properties.getCompilationTimeout());
    }

    @Test
    void refusesToCompileWithoutTheSandboxDirectory() {
        final var properties = new WasmProperties();
        final var error = assertThrows(IllegalStateException.class,
                () -> new WasmCompilationService(properties).compile("test source", tempDir.resolve("result.wasm")));
        assertTrue(error.getMessage().contains("job directory"));
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "WASM_TEST_EMXX", matches = ".+")
    void compilesWithEmscripten() throws Exception {
        final var properties = new WasmProperties();
        properties.setCompilerMode("native");
        properties.setEmxx(System.getenv("WASM_TEST_EMXX"));
        final var output = tempDir.resolve("result.wasm");

        try {
            new WasmCompilationService(properties).compile("int main() { return 0; }", output);
        } catch (com.example.lgtmapp.service.ExecutionFailureException error) {
            fail(error.getMessage() + "\nstdout: " + error.getOutput() + "\nstderr: " + error.getStderr());
        }

        assertTrue(Files.size(output) > 0);
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "WASM_TEST_EMXX", matches = ".+")
    void nativeSandboxRejectsFilesOutsideToolchain() {
        final var properties = new WasmProperties();
        properties.setCompilerMode("native");
        properties.setEmxx(System.getenv("WASM_TEST_EMXX"));

        final var error = assertThrows(com.example.lgtmapp.service.ExecutionFailureException.class,
                () -> new WasmCompilationService(properties).compile(
                        "#include \"/etc/passwd\"\nint main() {}", tempDir.resolve("result.wasm")));

        assertTrue(error.getStderr().contains("Operation not permitted"),
                "stdout: " + error.getOutput() + "\nstderr: " + error.getStderr());
    }

    @Test
    @EnabledOnOs(OS.MAC)
    void nativeTimeoutPreservesCompilerDiagnostics() throws Exception {
        final var executable = tempDir.resolve("tool/bin/em++");
        Files.createDirectories(executable.getParent());
        Files.writeString(executable, "#!/bin/sh\nprintf 'compiler diagnostic' >&2\nsleep 10\n");
        assertTrue(executable.toFile().setExecutable(true));
        final var properties = new WasmProperties();
        properties.setCompilerMode("native");
        properties.setEmxx(executable.toString());
        properties.setCompilationTimeout(Duration.ofSeconds(2));

        final var error = assertThrows(com.example.lgtmapp.service.ExecutionFailureException.class,
                () -> new WasmCompilationService(properties).compile("int main() {}", tempDir.resolve("result.wasm")));

        assertEquals("Compilation timed out", error.getMessage());
        assertEquals("compiler diagnostic", error.getStderr());
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "WASM_TEST_COMPILER_JOBS", matches = ".+")
    void isolatedCompilerBuildsCodeAndRejectsOtherFiles() throws Exception {
        final var properties = new WasmProperties();
        properties.setCompilerJobDirectory(System.getenv("WASM_TEST_COMPILER_JOBS"));
        final var compiler = new WasmCompilationService(properties);
        final var output = tempDir.resolve("result.wasm");

        compiler.compile("#include <iostream>\nint main() { std::cout << 1; }", output);
        assertTrue(Files.size(output) > 0);

        final var error = assertThrows(com.example.lgtmapp.service.ExecutionFailureException.class,
                () -> compiler.compile("#include \"/etc/passwd\"\nint main() {}", tempDir.resolve("denied.wasm")));
        assertTrue(error.getStderr().contains("Permission denied"), error.getStderr());
    }

}
