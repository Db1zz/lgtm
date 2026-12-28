
package com.example.lgtmapp.service;

import com.dylibso.chicory.runtime.HostFunction;
import com.dylibso.chicory.runtime.Instance;
import com.dylibso.chicory.runtime.Store;
import com.dylibso.chicory.wasi.WasiOptions;
import com.dylibso.chicory.wasi.WasiExitException;
import com.dylibso.chicory.wasi.WasiPreview1;
import com.dylibso.chicory.wasm.Parser;
import com.dylibso.chicory.wasm.WasmModule;
import com.dylibso.chicory.wasm.types.FunctionType;
import com.dylibso.chicory.wasm.types.MemoryLimits;
import com.dylibso.chicory.wasm.types.OpCode;
import com.dylibso.chicory.wasm.types.ValType;
import com.example.lgtmapp.properties.WasmProperties;
import com.example.lgtmapp.service.ExecutionLimitException.Limit;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;

@Service
@RequiredArgsConstructor
@Slf4j
public class WasmRuntimeService {

    private final WasmCompilationService wasmCompilationService;
    private final WasmProperties wasmProperties;
    private final ExecutionTelemetry telemetry;

    public String execute(final String rawCode) throws Exception {

        final var outputDir = Path.of(
                System.getProperty("java.io.tmpdir"),
                "wasmExecutables"
        );

        Files.createDirectories(outputDir);

        final var execPath = outputDir.resolve(
                UUID.randomUUID() + ".wasm"
        );

        try {
            final var compilation = telemetry.startSpan("code.compile");
            final var compilationScope = compilation.makeCurrent();
            try (compilationScope) {
                log.info("Compilation started");
                try {
                    wasmCompilationService.compile(rawCode, execPath);
                    log.info("Compilation finished");
                } catch (final Exception e) {
                    telemetry.failed(compilation, e);
                    log.warn("Compilation failed: {}", e.getClass().getSimpleName());
                    throw e;
                }
            } finally {
                compilation.end();
            }

            final var execution = telemetry.startSpan("code.execute");
            final var executionScope = execution.makeCurrent();
            try (executionScope) {
                log.info("WASM execution started");
                try {
                    final var output = run(Parser.parse(execPath));
                    log.info("WASM execution finished");
                    return output;
                } catch (final Exception e) {
                    telemetry.failed(execution, e);
                    log.warn("WASM execution failed: {}", e.getClass().getSimpleName());
                    throw e;
                }
            } finally {
                execution.end();
            }

        } finally {
            Files.deleteIfExists(execPath);
        }
    }

    private String run(final WasmModule module) throws Exception {
        final var timeout = wasmProperties.getExecutionTimeout();
        final var outputLimit = wasmProperties.getOutputLimit();
        final var memoryPages = wasmProperties.memoryLimitPages();

        // The limit covers stdout and stderr separately from each other.
        final var stdout = new LimitedOutputStream(outputLimit.toBytes());
        final var stderr = new LimitedOutputStream(outputLimit.toBytes());
        final var cancelled = new AtomicBoolean();
        final var memoryRefused = new AtomicBoolean();

        final var options = WasiOptions.builder()
                .withStdout(stdout)
                .withStderr(stderr)
                .build();

        final var wasi = WasiPreview1.builder()
                .withOptions(options)
                .build();

        final var store = new Store()
                .addFunction(wasi.toHostFunctions())
                // Imported by Emscripten modules that may grow their memory.
                .addFunction(new HostFunction(
                        "env",
                        "emscripten_notify_memory_growth",
                        FunctionType.of(List.of(ValType.I32), List.of()),
                        (instance, args) -> null));

        final var task = new FutureTask<Void>(() -> {
            store.instantiate("user-program", imports -> Instance.builder(module)
                    .withImportValues(imports)
                    .withMemoryLimits(new MemoryLimits(memoryPages, memoryPages))
                    .withUnsafeExecutionListener((instruction, stack) -> {
                        if (cancelled.get()) {
                            throw new IllegalStateException("Execution cancelled");
                        }
                        // Memory starts at its maximum, so every request to grow it is refused.
                        if (instruction.opcode() == OpCode.MEMORY_GROW && stack.peek() != 0) {
                            memoryRefused.set(true);
                        }
                    })
                    .build());
            return null;
        });

        final var thread = new Thread(task, "wasm-execution");
        thread.setDaemon(true);
        thread.start();

        final Throwable failure;
        try {
            failure = awaitFailure(task, thread, cancelled, timeout);
        } catch (final ExecutionLimitException e) {
            throw new ExecutionLimitException(e.getLimit(), e.getMessage(), stdout.content(), stderr.content());
        }

        if (stdout.isExceeded() || stderr.isExceeded()) {
            throw new ExecutionLimitException(Limit.OUTPUT_LIMIT_EXCEEDED,
                    "Output limit exceeded: the program printed more than " + outputLimit.toBytes() + " bytes.",
                    stdout.content(), stderr.content());
        }

        if (failure != null
                && !(failure instanceof final WasiExitException exit && exit.exitCode() == 0)) {
            if (memoryRefused.get()) {
                final var limit = memoryLimitExceeded(wasmProperties);
                throw new ExecutionLimitException(limit.getLimit(), limit.getMessage(), stdout.content(), stderr.content());
            }
            if (failure instanceof final WasiExitException exit) {
                throw new ExecutionFailureException("WASM process exited with code " + exit.exitCode(),
                        stdout.content(), stderr.content(), failure);
            }
            throw new ExecutionFailureException("WASM execution failed: " + failure.getMessage(),
                    stdout.content(), stderr.content(), failure);
        }

        return stdout.content();
    }

    /** Waits for the program and returns what it failed with, or null. Stops it once the time limit has passed. */
    private Throwable awaitFailure(
            final FutureTask<Void> task,
            final Thread thread,
            final AtomicBoolean cancelled,
            final Duration timeout
    ) throws InterruptedException {
        try {
            task.get(timeout.toNanos(), TimeUnit.NANOSECONDS);
            return null;
        } catch (final TimeoutException e) {
            throw new ExecutionLimitException(Limit.TIME_LIMIT_EXCEEDED,
                    "Time limit exceeded: execution took longer than " + timeout.toMillis() + " ms.");
        } catch (final ExecutionException e) {
            return e.getCause();
        } finally {
            if (thread.isAlive()) {
                cancelled.set(true);
                thread.interrupt();
                thread.join();
            }
        }
    }

    static ExecutionLimitException memoryLimitExceeded(final WasmProperties properties) {
        return new ExecutionLimitException(Limit.MEMORY_LIMIT_EXCEEDED,
                "Memory limit exceeded: the program needs more than "
                        + properties.getMemoryLimit().toBytes() + " bytes.");
    }
}
