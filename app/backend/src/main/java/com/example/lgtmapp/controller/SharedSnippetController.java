package com.example.lgtmapp.controller;

import com.example.lgtmapp.service.AccountService;
import com.example.lgtmapp.service.SharedSnippetService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.client.RestClientException;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.util.UUID;

@Slf4j
@RestController
@RequestMapping("/api/code/shares")
@RequiredArgsConstructor
public class SharedSnippetController {
    private final AccountService accounts;
    private final SharedSnippetService snippets;

    @GetMapping
    public SharedSnippetService.Page list(
            final HttpServletRequest request,
            @RequestParam(defaultValue = "public") final String view,
            @RequestParam(defaultValue = "0") final int page,
            @RequestParam(defaultValue = "10") final int pageSize,
            @RequestParam(defaultValue = "newest") final String sort,
            @RequestParam(required = false) final String cid,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) final LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) final LocalDate to
    ) {
        if (!"public".equals(view) && !"mine".equals(view)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid view.");
        }
        try {
            snippets.importExistingPins();
            return snippets.list(accounts.current(request.getSession(false)), "mine".equals(view),
                    page, pageSize, sort, cid, from, to);
        } catch (final IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage(), e);
        } catch (final RestClientException | IllegalStateException e) {
            log.warn("Could not read IPFS share history", e);
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Could not read IPFS share history.", e);
        }
    }

    @GetMapping("/{id}")
    public SharedSnippetService.Snippet get(@PathVariable final UUID id) {
        try {
            final var snippet = snippets.get(id);
            if (snippet == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Snippet not found.");
            return snippet;
        } catch (final RestClientException | IllegalStateException e) {
            log.warn("Could not read shared snippet {}", id, e);
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Could not read the shared snippet.", e);
        }
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable final UUID id, final HttpServletRequest request) {
        final var account = accounts.current(request.getSession(false));
        if (account == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Sign in before deleting a snippet.");
        }
        try {
            if (!snippets.delete(account, id)) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Snippet not found.");
            }
        } catch (final RestClientException | IllegalStateException e) {
            log.warn("Could not delete shared snippet {}", id, e);
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Could not remove the IPFS pin.", e);
        }
    }
}
