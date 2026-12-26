package com.example.lgtmapp;

import com.example.lgtmapp.controller.SharedSnippetController;
import com.example.lgtmapp.service.AccountService;
import com.example.lgtmapp.service.SharedSnippetService;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.Mockito.*;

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
}
