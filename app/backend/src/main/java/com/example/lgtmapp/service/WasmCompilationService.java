package com.example.lgtmapp.service;

import com.example.lgtmapp.properties.WasmProperties;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.channels.FileChannel;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.concurrent.TimeUnit;

@Service
@RequiredArgsConstructor
public class WasmCompilationService {
    private static final Object COMPILER_LOCK = new Object();
    private static final tools.jackson.databind.json.JsonMapper JSON =
            tools.jackson.databind.json.JsonMapper.builder().build();
    private final WasmProperties wasmProperties;

    public Path compile(final String sourceCode, final Path outputFile) throws Exception {
        if ("container".equals(wasmProperties.getCompilerMode())) {
            return compileInContainer(sourceCode, outputFile);
        }
        if ("native".equals(wasmProperties.getCompilerMode())) {
            return compileNatively(sourceCode, outputFile);
        }
        throw new IllegalStateException("Unknown compiler sandbox mode.");
    }

    private Path compileInContainer(final String sourceCode, final Path outputFile) throws Exception {
        if (wasmProperties.getCompilerJobDirectory().isBlank()) {
            throw new IllegalStateException("The isolated compiler job directory is not configured.");
        }
        final var root = Path.of(wasmProperties.getCompilerJobDirectory()).toRealPath();
        if (!Files.isDirectory(root)) {
            throw new IllegalStateException("The isolated compiler job directory is unavailable.");
        }
        synchronized (COMPILER_LOCK) {
            try (final var channel = FileChannel.open(root.resolve(".lock"),
                    StandardOpenOption.CREATE, StandardOpenOption.WRITE);
                 final var lock = channel.lock()) {
                if (!lock.isValid() || lock.isShared()) {
                    throw new IllegalStateException("The compiler job lock is not held exclusively.");
                }
                final var job = Files.createTempDirectory(root, "job-");
                try {
                    Files.writeString(job.resolve("input.cpp"), sourceCode, StandardCharsets.UTF_8);
                    final var timeout = wasmProperties.getCompilationTimeout();
                    if (timeout.toMillis() < 1) {
                        throw new IllegalArgumentException("wasm.compilation-timeout must be at least 1ms");
                    }
                    Files.writeString(job.resolve("request.json"),
                            JSON.writeValueAsString(Map.of("memoryPages", wasmProperties.memoryLimitPages(),
                                    "timeoutMillis", timeout.toMillis())),
                            StandardCharsets.UTF_8);
                    Files.createFile(job.resolve("ready"));
                    final var responsePath = job.resolve("response.json");
                    final var deadline = System.nanoTime()
                            + timeout.plusSeconds(30).toNanos();
                    while (!Files.exists(responsePath)) {
                        if (System.nanoTime() >= deadline) {
                            throw new IllegalStateException("The isolated compiler did not respond.");
                        }
                        Thread.sleep(100);
                    }
                    final var response = JSON.readTree(Files.readString(responsePath, StandardCharsets.UTF_8));
                    final var status = response.path("status").asString("");
                    final var stdout = response.path("stdout").asString("");
                    final var stderr = response.path("stderr").asString("");
                    if ("timeout".equals(status)) {
                        throw new ExecutionFailureException("Compilation timed out", stdout, stderr);
                    }
                    if (!"ok".equals(status)) {
                        if (stderr.contains("wasm-ld: error: initial memory too small")) {
                            final var limit = WasmRuntimeService.memoryLimitExceeded(wasmProperties);
                            throw new ExecutionLimitException(limit.getLimit(), limit.getMessage(), stdout, stderr);
                        }
                        throw new ExecutionFailureException(
                                "worker-error".equals(status) ? "Compiler sandbox failed." : "Compilation failed.",
                                stdout, stderr);
                    }
                    Files.copy(job.resolve("result.wasm"), outputFile);
                    return outputFile;
                } finally {
                    for (final var name : new String[]{"ready", "input.cpp", "request.json", "stdout", "stderr",
                            "response.tmp", "response.json", "result.wasm"}) {
                        Files.deleteIfExists(job.resolve(name));
                    }
                    Files.deleteIfExists(job);
                }
            }
        }
    }

    private Path compileNatively(final String sourceCode, final Path outputFile) throws Exception {
        if (!System.getProperty("os.name").startsWith("Mac")) {
            throw new IllegalStateException("Native compiler sandboxing is available only on macOS.");
        }
        final var timeoutMillis = wasmProperties.getCompilationTimeout().toMillis();
        if (timeoutMillis < 1) {
            throw new IllegalArgumentException("wasm.compilation-timeout must be at least 1ms");
        }

        final var tempDir = Files.createTempDirectory(outputFile.toAbsolutePath().getParent(), "wasm-compile-");
        final var input = tempDir.resolve("input.cpp");
        final var stdout = tempDir.resolve("stdout");
        final var stderr = tempDir.resolve("stderr");
        final var result = tempDir.resolve("result.wasm");
        try {
            Files.writeString(input, sourceCode, StandardCharsets.UTF_8);
            final var compiler = executable(wasmProperties.getEmxx());
            final var python = executable("python3");
            final var node = executable("node");
            final var roots = new ArrayList<Path>();
            for (final var executable : new Path[]{compiler, python, node}) {
                roots.add(executable.toRealPath().getParent().getParent());
            }
            roots.add(tempDir.toRealPath());
            final var paths = roots.stream().distinct()
                    .map(path -> "(subpath \"" + path.toString().replace("\\", "\\\\").replace("\"", "\\\"") + "\")")
                    .collect(Collectors.joining(" "));
            final var profile = """
                    (version 1)
                    (deny default)
                    (allow process*)
                    (allow sysctl-read)
                    (allow mach-lookup)
                    (allow file-read-metadata)
                    (allow file-read* (literal "/") (subpath "/usr") (subpath "/bin") (subpath "/sbin")
                      (subpath "/System") (subpath "/Library/Apple") (subpath "/opt/homebrew/bin")
                      (subpath "/opt/homebrew/opt") (literal "/private/var/select/sh")
                      (literal "/dev/null") (literal "/dev/urandom")
                      (regex #"^/opt/homebrew/Cellar/[^/]+/[^/]+/.*[.]dylib$") %s)
                    (allow file-write* (literal "/dev/null") (subpath "%s"))
                    """.formatted(paths, tempDir.toRealPath().toString().replace("\\", "\\\\").replace("\"", "\\\""));
            final var builder = new ProcessBuilder(
                    "/bin/sh", "-c", "ulimit -f 65536 || exit 1; exec \"$@\"", "compiler",
                    "/usr/bin/sandbox-exec", "-p", profile, compiler.toString(),
                    "-O2",
                    "-sSTANDALONE_WASM=1",
                    // Growth is enabled so that the runtime sees (and refuses) requests for more memory.
                    "-sINITIAL_MEMORY=" + wasmProperties.memoryLimitPages() * 65536L,
                    "-sALLOW_MEMORY_GROWTH=1",
                    "-x",
                    "c++",
                    "-o",
                    result.toAbsolutePath().toString(),
                    "-"
            );
            builder.environment().clear();
            builder.environment().put("PATH", "/opt/homebrew/bin:/usr/local/bin:/usr/bin:/bin");
            builder.environment().put("HOME", tempDir.toString());
            builder.environment().put("TMPDIR", tempDir.toString());
            builder.environment().put("EM_CACHE", tempDir.resolve("cache").toString());
            builder.environment().put("OPENSSL_CONF", "/dev/null");
            builder.directory(tempDir.toFile());
            builder.redirectInput(input.toFile());
            builder.redirectOutput(stdout.toFile());
            builder.redirectError(stderr.toFile());

            final var exitCode = runCompiler(builder, timeoutMillis);
            if (exitCode != 0) {
                final var output = readDiagnostic(stdout);
                final var diagnostic = readDiagnostic(stderr);
                if (exitCode == -1) {
                    throw new ExecutionFailureException("Compilation timed out", output, diagnostic);
                }
                // Static data alone does not fit within the memory limit.
                if (diagnostic.contains("wasm-ld: error: initial memory too small")) {
                    final var limit = WasmRuntimeService.memoryLimitExceeded(wasmProperties);
                    throw new ExecutionLimitException(limit.getLimit(), limit.getMessage(), output, diagnostic);
                }
                throw new ExecutionFailureException("Compilation failed (exit " + exitCode + ").", output, diagnostic);
            }
            Files.copy(result, outputFile);
            return outputFile;
        } finally {
            Files.deleteIfExists(input);
            Files.deleteIfExists(stdout);
            Files.deleteIfExists(stderr);
            Files.deleteIfExists(result);
            try (final var files = Files.walk(tempDir)) {
                for (final var path : files.sorted(java.util.Comparator.reverseOrder()).toList()) {
                    Files.delete(path);
                }
            }
        }
    }

    private Path executable(final String name) throws IOException {
        final var path = Path.of(name);
        if (path.isAbsolute() || name.contains("/")) {
            if (Files.isExecutable(path)) return path.toRealPath();
        } else {
            for (final var directory : System.getenv().getOrDefault("PATH", "").split(":")) {
                final var candidate = Path.of(directory).resolve(name);
                if (Files.isExecutable(candidate)) return candidate.toRealPath();
            }
        }
        throw new IOException("Required native compiler executable not found: " + name);
    }

    private String readDiagnostic(final Path path) throws IOException {
        try (final var input = Files.newInputStream(path)) {
            final var content = input.readNBytes(1024 * 1024 + 1);
            final var size = Math.min(content.length, 1024 * 1024);
            return new String(content, 0, size, StandardCharsets.UTF_8)
                    + (content.length > size ? "\n[Compiler output truncated.]" : "");
        }
    }

    private int runCompiler(final ProcessBuilder builder, final long timeoutMillis)
            throws IOException, InterruptedException {
        final var process = builder.start();
        try {
            if (!process.waitFor(timeoutMillis, TimeUnit.MILLISECONDS)) {
                return -1;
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
