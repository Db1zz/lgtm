package com.example.lgtmapp.controller;

import com.example.lgtmapp.dto.CodeExecuteRequest;
import com.example.lgtmapp.dto.CodeExecuteResponse;
import com.example.lgtmapp.service.AccountService;
import com.example.lgtmapp.service.ExecutionLimitException;
import com.example.lgtmapp.service.ExecutionTelemetry;
import com.example.lgtmapp.service.ExecutionFailureException;
import com.example.lgtmapp.service.SharedSnippetService;
import com.example.lgtmapp.service.WasmRuntimeService;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.StatusCode;
import jakarta.servlet.http.HttpSession;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/code")
@RequiredArgsConstructor
@Slf4j
public class WasmController {
    private final WasmRuntimeService wasmRuntimeService;
    private final AccountService accountService;
    private final SharedSnippetService snippets;
    private final ExecutionTelemetry telemetry;

    @PostMapping("/execute")
    public ResponseEntity<Object> execute(
            @RequestBody final CodeExecuteRequest request,
            @RequestParam(name = "uploadToIpfs", defaultValue = "true") final boolean uploadToIpfs,
            final HttpSession session
    ) {
        final var account = accountService.current(session);
        if (uploadToIpfs && account == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body("Create a guest or sign in before sharing.");
        }
        try {
            if (request.langType().equalsIgnoreCase("C++")) {
                final var start = System.nanoTime();
                var success = false;
                try {
                    telemetry.identifyCode(request.body());
                    log.info("Code execution started");
                    final var output = wasmRuntimeService.execute(request.body());
                    success = true;
                    final var result = uploadToIpfs
                            ? snippets.publish(account, request.body(), output)
                            : new CodeExecuteResponse(output, null, null, null);
                    if (result.cid() != null) Span.current().setAttribute("ipfs.cid", result.cid());
                    if (result.ipfsError() != null) {
                        Span.current().setStatus(StatusCode.ERROR);
                    }
                    log.info("Code execution finished");
                    return ResponseEntity.ok(result);
                } catch (final Exception e) {
                    telemetry.failed(Span.current(), e);
                    log.warn("Code execution failed: {}", e.getClass().getSimpleName());
                    throw e;
                } finally {
                    telemetry.completed(success, start);
                }
            }
        } catch (final ExecutionFailureException e) {
            throw e;
        } catch (final Exception e) {
            return ResponseEntity.badRequest().body("Fatal error: " + e.getMessage());
        }

        return ResponseEntity.badRequest().build();
    }

    @ExceptionHandler(ExecutionLimitException.class)
    public ProblemDetail handleExecutionLimit(final ExecutionLimitException e) {
        final var problem = ProblemDetail.forStatusAndDetail(HttpStatus.UNPROCESSABLE_CONTENT, e.getMessage());
        problem.setTitle(e.getLimit().getTitle());
        problem.setProperty("code", e.getLimit().name());
        problem.setProperty("output", e.getOutput());
        problem.setProperty("stderr", e.getStderr());
        return problem;
    }

    @ExceptionHandler(ExecutionFailureException.class)
    public ProblemDetail handleExecutionFailure(final ExecutionFailureException e) {
        final var problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, e.getMessage());
        problem.setTitle("Execution failed");
        problem.setProperty("output", e.getOutput());
        problem.setProperty("stderr", e.getStderr());
        return problem;
    }
}
