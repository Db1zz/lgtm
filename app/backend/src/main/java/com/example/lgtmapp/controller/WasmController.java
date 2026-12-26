package com.example.lgtmapp.controller;

import com.example.lgtmapp.dto.CodeExecuteRequest;
import com.example.lgtmapp.dto.CodeExecuteResponse;
import com.example.lgtmapp.service.AccountService;
import com.example.lgtmapp.service.ExecutionLimitException;
import com.example.lgtmapp.service.ExecutionFailureException;
import com.example.lgtmapp.service.SharedSnippetService;
import com.example.lgtmapp.service.WasmRuntimeService;
import jakarta.servlet.http.HttpSession;
import lombok.RequiredArgsConstructor;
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
public class WasmController {
    private final WasmRuntimeService wasmRuntimeService;
    private final AccountService accountService;
    private final SharedSnippetService snippets;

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
                final var output = wasmRuntimeService.execute(request.body());
                return ResponseEntity.ok(uploadToIpfs
                        ? snippets.publish(account, request.body(), output)
                        : new CodeExecuteResponse(output, null, null, null));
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
