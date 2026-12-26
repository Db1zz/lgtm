package com.example.lgtmapp.controller;

import com.example.lgtmapp.dto.CodeExecuteRequest;
import com.example.lgtmapp.service.ExecutionLimitException;
import com.example.lgtmapp.service.WasmRuntimeService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/code")
@RequiredArgsConstructor
public class WasmController {
    private final WasmRuntimeService wasmRuntimeService;

    @PostMapping("/execute")
    public ResponseEntity<String> execute(@RequestBody final CodeExecuteRequest request) {
        try {
            if (request.langType().equalsIgnoreCase("C++")) {
                final var response = wasmRuntimeService.execute(request.body());
                return ResponseEntity.ok(response);
            }
        } catch (final ExecutionLimitException e) {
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
        return problem;
    }
}
