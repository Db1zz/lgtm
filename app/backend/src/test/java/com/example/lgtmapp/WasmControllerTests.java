package com.example.lgtmapp;

import com.example.lgtmapp.controller.WasmController;
import com.example.lgtmapp.dto.CodeExecuteRequest;
import com.example.lgtmapp.dto.CodeExecuteResponse;
import com.example.lgtmapp.service.AccountService;
import com.example.lgtmapp.service.ExecutionFailureException;
import com.example.lgtmapp.service.ExecutionLimitException;
import com.example.lgtmapp.service.ExecutionTelemetry;
import com.example.lgtmapp.service.SharedSnippetService;
import com.example.lgtmapp.service.WasmRuntimeService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.Instant;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;

class WasmControllerTests {
    private final WasmRuntimeService runtime = mock(WasmRuntimeService.class);
    private final AccountService accounts = mock(AccountService.class);
    private final SharedSnippetService snippets = mock(SharedSnippetService.class);
    private final WasmController controller = new WasmController(runtime, accounts, snippets, new ExecutionTelemetry());
    private final MockHttpSession session = new MockHttpSession();
    private final AccountService.Account guest =
            new AccountService.Account(UUID.randomUUID(), "Guest", null, Instant.now(), null);

    @BeforeEach
    void setUp() {
        when(accounts.current(any())).thenReturn(guest);
    }

    @Test
    void returnsOutputAndLink() throws Exception {
        when(runtime.execute("code")).thenReturn("output");
        when(snippets.publish(guest, "code", "output"))
                .thenReturn(new CodeExecuteResponse("output", "cid", "http://gateway.test/ipfs/cid", null));

        final var response = controller.execute(new CodeExecuteRequest("C++", "code"), true, session);

        assertEquals(new CodeExecuteResponse("output", "cid", "http://gateway.test/ipfs/cid", null),
                response.getBody());
        verify(snippets).publish(guest, "code", "output");
    }

    @Test
    void stillReturnsOutputWhenIpfsFails() throws Exception {
        when(runtime.execute("code")).thenReturn("output");
        when(snippets.publish(guest, "code", "output"))
                .thenReturn(new CodeExecuteResponse("output", null, null, "Could not upload the execution to IPFS."));

        final var response = controller.execute(new CodeExecuteRequest("C++", "code"), true, session);

        assertEquals(200, response.getStatusCode().value());
        assertEquals(new CodeExecuteResponse("output", null, null, "Could not upload the execution to IPFS."),
                response.getBody());
    }

    @Test
    void skipsPublicationWhenDisabled() throws Exception {
        when(runtime.execute("code")).thenReturn("output");

        final var response = controller.execute(new CodeExecuteRequest("C++", "code"), false, session);

        assertEquals(new CodeExecuteResponse("output", null, null, null), response.getBody());
        verify(snippets, never()).publish(any(), any(), any());
    }

    @Test
    void bindsUploadQueryParameterAndDefaultsToEnabled() throws Exception {
        when(runtime.execute("code")).thenReturn("output");
        when(snippets.publish(guest, "code", "output"))
                .thenReturn(new CodeExecuteResponse("output", "cid", "http://gateway.test/ipfs/cid", null));
        final var mvc = MockMvcBuilders.standaloneSetup(controller).build();
        final var body = "{\"langType\":\"C++\",\"body\":\"code\"}";

        mvc.perform(post("/api/code/execute").session(session).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk());
        mvc.perform(post("/api/code/execute").session(session).param("uploadToIpfs", "false")
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk());
        mvc.perform(post("/api/code/execute").param("uploadToIpfs", "invalid")
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isBadRequest());

        verify(snippets, times(1)).publish(guest, "code", "output");
        verify(runtime, times(2)).execute("code");
    }

    @Test
    void publishesNothingWhenExecutionFails() throws Exception {
        when(runtime.execute("code")).thenThrow(new RuntimeException("boom"));

        final var response = controller.execute(new CodeExecuteRequest("C++", "code"), true, session);

        assertEquals(400, response.getStatusCode().value());
        verify(snippets, never()).publish(any(), any(), any());
    }

    @Test
    void missingLanguageStillReturnsBadRequest() {
        final var response = controller.execute(new CodeExecuteRequest(null, "code"), false, session);

        assertEquals(400, response.getStatusCode().value());
        assertTrue(response.getBody().toString().startsWith("Fatal error: "));
    }

    @Test
    void includesCapturedStreamsInExecutionFailures() throws Exception {
        when(runtime.execute("code")).thenThrow(
                new ExecutionFailureException("WASM process exited with code 3", "partial output", "diagnostic"));
        final var mvc = MockMvcBuilders.standaloneSetup(controller).build();

        mvc.perform(post("/api/code/execute").session(session).param("uploadToIpfs", "false")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"langType\":\"C++\",\"body\":\"code\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value("WASM process exited with code 3"))
                .andExpect(jsonPath("$.output").value("partial output"))
                .andExpect(jsonPath("$.stderr").value("diagnostic"));
        verify(snippets, never()).publish(any(), any(), any());
    }

    @Test
    void includesCapturedStreamsInLimitFailures() throws Exception {
        when(runtime.execute("code")).thenThrow(new ExecutionLimitException(
                ExecutionLimitException.Limit.TIME_LIMIT_EXCEEDED, "Time limit exceeded", "partial", "diagnostic"));
        final var mvc = MockMvcBuilders.standaloneSetup(controller).build();

        mvc.perform(post("/api/code/execute").session(session).param("uploadToIpfs", "false")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"langType\":\"C++\",\"body\":\"code\"}"))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("TIME_LIMIT_EXCEEDED"))
                .andExpect(jsonPath("$.output").value("partial"))
                .andExpect(jsonPath("$.stderr").value("diagnostic"));
    }

    @Test
    void reportsWhenACompletedUploadCannotBeRecorded() throws Exception {
        when(runtime.execute("code")).thenReturn("output");
        when(snippets.publish(guest, "code", "output")).thenReturn(new CodeExecuteResponse(
                "output", "cid", "http://gateway.test/ipfs/cid",
                "The code was published, but could not be saved to your history."));

        final var response = controller.execute(new CodeExecuteRequest("C++", "code"), true, session);

        assertEquals(new CodeExecuteResponse("output", "cid", "http://gateway.test/ipfs/cid",
                "The code was published, but could not be saved to your history."), response.getBody());
    }

    @Test
    void requiresAnAccountOnlyForSharing() throws Exception {
        when(accounts.current(session)).thenReturn(null);
        when(runtime.execute("code")).thenReturn("output");

        assertEquals(401, controller.execute(new CodeExecuteRequest("C++", "code"), true, session)
                .getStatusCode().value());
        assertEquals(200, controller.execute(new CodeExecuteRequest("C++", "code"), false, session)
                .getStatusCode().value());
        verify(snippets, never()).publish(any(), any(), any());
    }
}
