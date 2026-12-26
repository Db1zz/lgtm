package com.example.lgtmapp.service;

import lombok.Getter;

@Getter
public class ExecutionLimitException extends RuntimeException {
    public enum Limit {
        TIME_LIMIT_EXCEEDED("Time limit exceeded"),
        MEMORY_LIMIT_EXCEEDED("Memory limit exceeded"),
        OUTPUT_LIMIT_EXCEEDED("Output limit exceeded");

        @Getter
        private final String title;

        Limit(final String title) {
            this.title = title;
        }
    }

    private final Limit limit;

    public ExecutionLimitException(final Limit limit, final String message) {
        super(message);
        this.limit = limit;
    }
}
