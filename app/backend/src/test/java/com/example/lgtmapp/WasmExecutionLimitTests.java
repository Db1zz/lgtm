package com.example.lgtmapp;

import com.example.lgtmapp.properties.WasmProperties;
import com.example.lgtmapp.service.ExecutionLimitException;
import com.example.lgtmapp.service.ExecutionLimitException.Limit;
import com.example.lgtmapp.service.ExecutionTelemetry;
import com.example.lgtmapp.service.WasmCompilationService;
import com.example.lgtmapp.service.WasmRuntimeService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.*;

@EnabledIfEnvironmentVariable(named = "WASM_TEST_EMXX", matches = ".+")
class WasmExecutionLimitTests {
    private final WasmRuntimeService runtime;

    WasmExecutionLimitTests() {
        final var properties = new WasmProperties();
        properties.setEmxx(System.getenv("WASM_TEST_EMXX"));
        final var jobs = System.getenv("WASM_TEST_COMPILER_JOBS");
        if (jobs == null || jobs.isBlank()) {
            properties.setCompilerMode("native");
        } else {
            properties.setCompilerJobDirectory(jobs);
        }
        properties.setExecutionTimeout(Duration.ofSeconds(2));
        runtime = new WasmRuntimeService(new WasmCompilationService(properties), properties,
                new ExecutionTelemetry());
    }

    @Test
    void runsProgramWithinLimits() throws Exception {
        final var output = runtime.execute("""
                #include <iostream>
                #include <vector>
                int main() {
                    std::vector<char> data(5 * 1024 * 1024, 1);
                    std::cout << data.size() << std::endl;
                }
                """);

        assertEquals("5242880\n", output);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "int main() { volatile int i = 0; while (true) { i = i + 1; } }",
            "#include <unistd.h>\nint main() { while (true) { sleep(1); } }",
            "#include <unistd.h>\nint main() { sleep(3600); }",
    })
    void stopsProgramsThatRunTooLong(final String code) {
        assertTimeoutPreemptively(Duration.ofSeconds(60), () -> assertLimit(Limit.TIME_LIMIT_EXCEEDED, code));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            // The volatile pointer stops the compiler from removing the allocation altogether.
            "#include <vector>\n#include <cstdio>\nint main() { std::vector<char> v(20 << 20, 1); char* volatile p = v.data(); printf(\"%d\", p[100]); }",
            "#include <vector>\nint main() { std::vector<int*> v; while (true) { v.push_back(new int[100000]()); } }",
            "#include <cstdio>\nstatic char data[20 << 20];\nint main(int argc, char**) { data[argc] = 1; printf(\"%d\", data[1]); }",
    })
    void rejectsProgramsThatUseTooMuchMemory(final String code) {
        assertLimit(Limit.MEMORY_LIMIT_EXCEEDED, code);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "#include <cstdio>\nint main() { while (true) { puts(\"spam\"); } }",
            "#include <iostream>\n#include <string>\nint main() { std::cout << std::string(10241, 'a'); }",
            "#include <cstdio>\nint main() { while (true) { fputs(\"spam\", stderr); } }",
    })
    void stopsProgramsThatPrintTooMuch(final String code) {
        assertLimit(Limit.OUTPUT_LIMIT_EXCEEDED, code);
    }

    @Test
    void reportsOrdinaryFailuresSeparately() {
        final var error = assertThrows(RuntimeException.class,
                () -> runtime.execute("int main() { return 3; }"));

        assertFalse(error instanceof ExecutionLimitException);
        assertEquals("WASM process exited with code 3", error.getMessage());
    }

    @Test
    void retainsOutputAndStderrOnFailure() {
        final var error = assertThrows(com.example.lgtmapp.service.ExecutionFailureException.class,
                () -> runtime.execute("""
                        #include <cstdio>
                        int main() {
                            std::puts("partial output");
                            std::fputs("diagnostic", stderr);
                            return 3;
                        }
                        """));

        assertEquals("partial output\n", error.getOutput());
        assertEquals("diagnostic", error.getStderr());
    }

    private void assertLimit(final Limit expected, final String code) {
        final var error = assertThrows(ExecutionLimitException.class, () -> runtime.execute(code));
        assertEquals(expected, error.getLimit());
    }
}
