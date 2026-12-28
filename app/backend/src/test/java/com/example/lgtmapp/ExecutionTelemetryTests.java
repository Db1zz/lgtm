package com.example.lgtmapp;

import com.example.lgtmapp.controller.WasmController;
import com.example.lgtmapp.dto.CodeExecuteRequest;
import com.example.lgtmapp.dto.CodeExecuteResponse;
import com.example.lgtmapp.properties.WasmProperties;
import com.example.lgtmapp.service.AccountService;
import com.example.lgtmapp.service.ExecutionFailureException;
import com.example.lgtmapp.service.ExecutionTelemetry;
import com.example.lgtmapp.service.SharedSnippetService;
import com.example.lgtmapp.service.WasmCompilationService;
import com.example.lgtmapp.service.WasmRuntimeService;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.sdk.OpenTelemetrySdk;
import io.opentelemetry.sdk.metrics.SdkMeterProvider;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.testing.exporter.InMemoryMetricReader;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpSession;

import java.time.Instant;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class ExecutionTelemetryTests {
    @Test
    void recordsOutcomesAndMarksAnIpfsFailureWithoutFailingTheExecution() throws Exception {
        final var reader = InMemoryMetricReader.create();
        final var exporter = InMemorySpanExporter.create();
        try (final var meters = SdkMeterProvider.builder().registerMetricReader(reader).build();
             final var traces = SdkTracerProvider.builder().addSpanProcessor(SimpleSpanProcessor.create(exporter)).build()) {
            final var telemetry = new ExecutionTelemetry(OpenTelemetrySdk.builder()
                    .setMeterProvider(meters).setTracerProvider(traces).build());
            final var runtime = mock(WasmRuntimeService.class);
            final var accounts = mock(AccountService.class);
            final var snippets = mock(SharedSnippetService.class);
            final var controller = new WasmController(runtime, accounts, snippets, telemetry);
            final var account = new AccountService.Account(UUID.randomUUID(), "Guest", null, Instant.now(), null);
            when(accounts.current(any())).thenReturn(account);
            when(runtime.execute("code")).thenReturn("output")
                    .thenThrow(new ExecutionFailureException("failure", "", ""))
                    .thenReturn("output");
            when(snippets.publish(account, "code", "output"))
                    .thenReturn(new CodeExecuteResponse("output", null, null, "IPFS unavailable"));

            for (var i = 0; i < 3; i++) {
                final var root = telemetry.startSpan("request");
                final var scope = root.makeCurrent();
                try (scope) {
                    if (i == 1) {
                        assertThrows(ExecutionFailureException.class,
                                () -> controller.execute(new CodeExecuteRequest("C++", "code"), false,
                                        new MockHttpSession()));
                    } else {
                        assertEquals(200, controller.execute(new CodeExecuteRequest("C++", "code"), i == 2,
                                new MockHttpSession()).getStatusCode().value());
                    }
                } finally {
                    root.end();
                }
            }

            final var spans = exporter.getFinishedSpanItems();
            assertEquals(3, spans.size());
            assertEquals(StatusCode.UNSET, spans.get(0).getStatus().getStatusCode());
            assertEquals(StatusCode.ERROR, spans.get(1).getStatus().getStatusCode());
            assertEquals(StatusCode.ERROR, spans.get(2).getStatus().getStatusCode());
            assertEquals("execution", spans.get(0).getAttributes().get(AttributeKey.stringKey("lgtm.operation")));
            assertEquals("5694d08a2e53ffcae0c3103e5ad6f6076abd960eb1f8a56577040bc1028f702b",
                    spans.get(0).getAttributes().get(AttributeKey.stringKey("lgtm.code.sha256")));
            final var metrics = reader.collectAllMetrics();
            final var counter = metrics.stream().filter(m -> m.getName().equals("lgtm.executions"))
                    .findFirst().orElseThrow().getLongSumData();
            assertEquals(2, counter.getPoints().stream()
                    .filter(p -> "success".equals(p.getAttributes().get(AttributeKey.stringKey("outcome"))))
                    .findFirst().orElseThrow().getValue());
            assertEquals(1, counter.getPoints().stream()
                    .filter(p -> "failure".equals(p.getAttributes().get(AttributeKey.stringKey("outcome"))))
                    .findFirst().orElseThrow().getValue());
            assertEquals(3, metrics.stream().filter(m -> m.getName().equals("lgtm.execution.duration"))
                    .findFirst().orElseThrow().getHistogramData().getPoints().stream().mapToLong(p -> p.getCount()).sum());
        }
    }

    @Test
    void compilationFailureCreatesAnErrorSpanWithoutLeakingDiagnostics() throws Exception {
        final var exporter = InMemorySpanExporter.create();
        try (final var traces = SdkTracerProvider.builder().addSpanProcessor(SimpleSpanProcessor.create(exporter)).build()) {
            final var telemetry = new ExecutionTelemetry(OpenTelemetrySdk.builder().setTracerProvider(traces).build());
            final var compiler = mock(WasmCompilationService.class);
            doThrow(new ExecutionFailureException("compilation failed", "private output", "private source"))
                    .when(compiler).compile(any(), any());
            final var runtime = new WasmRuntimeService(compiler, new WasmProperties(), telemetry);

            assertThrows(ExecutionFailureException.class, () -> runtime.execute("private source"));

            final var span = exporter.getFinishedSpanItems().getFirst();
            assertEquals("code.compile", span.getName());
            assertEquals(StatusCode.ERROR, span.getStatus().getStatusCode());
            assertEquals("ExecutionFailureException", span.getAttributes().get(AttributeKey.stringKey("error.type")));
            assertFalse(span.toString().contains("private source"));
            assertTrue(span.getEvents().isEmpty());
        }
    }
}
