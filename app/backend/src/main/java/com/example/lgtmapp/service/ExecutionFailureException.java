package com.example.lgtmapp.service;

import lombok.Getter;

@Getter
public class ExecutionFailureException extends RuntimeException {
    private final String output;
    private final String stderr;

    public ExecutionFailureException(final String message, final String output, final String stderr) {
        super(message);
        this.output = output;
        this.stderr = stderr;
    }

    public ExecutionFailureException(final String message, final String output, final String stderr,
                                     final Throwable cause) {
        super(message, cause);
        this.output = output;
        this.stderr = stderr;
    }
}
