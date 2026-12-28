package com.example.lgtmapp.service;

import io.opentelemetry.api.GlobalOpenTelemetry;
import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.metrics.DoubleHistogram;
import io.opentelemetry.api.metrics.LongCounter;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.api.trace.Tracer;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

@Component
public class ExecutionTelemetry {
    private static final AttributeKey<String> OUTCOME = AttributeKey.stringKey("outcome");
    private final Tracer tracer;
    private final LongCounter executions;
    private final DoubleHistogram duration;

    public ExecutionTelemetry() {
        this(GlobalOpenTelemetry.get());
    }

    public ExecutionTelemetry(final OpenTelemetry telemetry) {
        tracer = telemetry.getTracer("com.example.lgtmapp");
        final var meter = telemetry.getMeter("com.example.lgtmapp");
        executions = meter.counterBuilder("lgtm.executions").setDescription("Completed code executions").build();
        executions.add(0, Attributes.of(OUTCOME, "success"));
        executions.add(0, Attributes.of(OUTCOME, "failure"));
        duration = meter.histogramBuilder("lgtm.execution.duration")
                .setDescription("Code execution request duration").setUnit("s").build();
    }

    public Span startSpan(final String name) {
        return tracer.spanBuilder(name).startSpan();
    }

    public void completed(final boolean success, final long startNanos) {
        final var attributes = Attributes.of(OUTCOME, success ? "success" : "failure");
        executions.add(1, attributes);
        duration.record((System.nanoTime() - startNanos) / 1_000_000_000.0, attributes);
    }

    public void identifyCode(final String source) {
        try {
            final var digest = MessageDigest.getInstance("SHA-256").digest(source.getBytes(StandardCharsets.UTF_8));
            Span.current().setAttribute("lgtm.code.sha256", HexFormat.of().formatHex(digest));
            Span.current().setAttribute("lgtm.operation", "execution");
        } catch (final NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is unavailable", e);
        }
    }

    public void failed(final Span span, final Throwable error) {
        span.setStatus(StatusCode.ERROR);
        span.setAttribute("error.type", error.getClass().getSimpleName());
    }
}
