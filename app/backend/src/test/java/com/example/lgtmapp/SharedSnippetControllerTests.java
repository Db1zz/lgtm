package com.example.lgtmapp;

import com.example.lgtmapp.controller.SharedSnippetController;
import com.example.lgtmapp.service.AccountService;
import com.example.lgtmapp.service.SharedSnippetService;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.Instant;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class SharedSnippetControllerTests {
    @Test
    void anonymousHistoryDoesNotCreateASession() {
        final var accounts = mock(AccountService.class);
        final var snippets = mock(SharedSnippetService.class);
        final var request = new MockHttpServletRequest();

        new SharedSnippetController(accounts, snippets).list(request, "mine", 0, 10, "newest",
                null, null, null);

        assertNull(request.getSession(false));
        verify(accounts).current(null);
    }

    @Test
    void deletingRequiresAnAccountAndAnOwnedEntry() throws Exception {
        final var accounts = mock(AccountService.class);
        final var snippets = mock(SharedSnippetService.class);
        final var mvc = MockMvcBuilders.standaloneSetup(new SharedSnippetController(accounts, snippets)).build();
        final var session = new MockHttpSession();
        final var owner = new AccountService.Account(UUID.randomUUID(), "Guest", null, Instant.now(), null);
        final var id = UUID.randomUUID();

        mvc.perform(delete("/api/code/shares/{id}", id)).andExpect(status().isUnauthorized());
        when(accounts.current(session)).thenReturn(owner);
        mvc.perform(delete("/api/code/shares/{id}", id).session(session)).andExpect(status().isNotFound());
        when(snippets.delete(owner, id)).thenReturn(true);
        mvc.perform(delete("/api/code/shares/{id}", id).session(session)).andExpect(status().isNoContent());
        when(snippets.delete(owner, id)).thenThrow(new IllegalStateException("IPFS unavailable"));
        mvc.perform(delete("/api/code/shares/{id}", id).session(session)).andExpect(status().isBadGateway());
    }
}
