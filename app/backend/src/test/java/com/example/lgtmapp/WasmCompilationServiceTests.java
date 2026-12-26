package com.example.lgtmapp;

import com.example.lgtmapp.properties.WasmProperties;
import com.example.lgtmapp.service.WasmCompilationService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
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
    void usesConfiguredCompiler() throws Exception {
        final var properties = new WasmProperties();
        properties.setEmxx(script("while [ \"$1\" != \"-o\" ]; do shift; done; cat > \"$2\""));
        final var output = tempDir.resolve("result.wasm");

        new WasmCompilationService(properties).compile("test source", output);

        assertEquals("test source", Files.readString(output));
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "WASM_TEST_EMXX", matches = ".+")
    void compilesWithEmscripten() throws Exception {
        final var properties = new WasmProperties();
        properties.setEmxx(System.getenv("WASM_TEST_EMXX"));
        final var output = tempDir.resolve("result.wasm");

        new WasmCompilationService(properties).compile("int main() { return 0; }", output);

        assertTrue(Files.size(output) > 0);
    }

    @Test
    void reportsCompilerDiagnostics() throws Exception {
        final var properties = new WasmProperties();
        properties.setEmxx(script("echo 'bad source' >&2; exit 1"));

        final var error = assertThrows(RuntimeException.class,
                () -> new WasmCompilationService(properties).compile("source", tempDir.resolve("result.wasm")));

        assertTrue(error.getMessage().contains("bad source"));
    }

    @Test
    void enforcesConfiguredTimeout() throws Exception {
        final var properties = new WasmProperties();
        final var childPid = tempDir.resolve("child.pid");
        properties.setEmxx(script("sleep 5 &\necho $! > '" + childPid + "'\nwait"));
        properties.setCompilationTimeout(Duration.ofMillis(300));

        final var error = assertThrows(RuntimeException.class,
                () -> new WasmCompilationService(properties).compile("source", tempDir.resolve("result.wasm")));

        assertEquals("Compilation timed out", error.getMessage());
        final var pid = Long.parseLong(Files.readString(childPid).trim());
        assertTrue(ProcessHandle.of(pid).map(handle -> !handle.isAlive()).orElse(true));
        try (final var files = Files.list(tempDir)) {
            assertFalse(files.anyMatch(path -> path.getFileName().toString().startsWith("wasm-compile-")));
        }
    }

    private String script(final String body) throws Exception {
        final var script = tempDir.resolve("compiler.sh");
        Files.writeString(script, "#!/bin/sh\n" + body + "\n");
        assertTrue(script.toFile().setExecutable(true));
        return script.toString();
    }
}
