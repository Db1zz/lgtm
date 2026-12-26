package com.example.lgtmapp;

import com.example.lgtmapp.properties.AuthProperties;
import com.example.lgtmapp.properties.IpfsProperties;
import com.example.lgtmapp.properties.WasmProperties;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.boot.web.server.autoconfigure.ServerProperties;
import org.springframework.core.io.ClassPathResource;

import java.io.IOException;

import static org.junit.jupiter.api.Assertions.*;

class ApplicationYamlTests {

    @Test
    void yamlValuesMatchTheDefaults() throws IOException {
        final var binder = new Binder(ConfigurationPropertySources.from(
                new YamlPropertySourceLoader().load("application", new ClassPathResource("application.yaml"))));
        final var wasm = new WasmProperties();
        final var ipfs = new IpfsProperties();
        final var auth = new AuthProperties();
        final var server = new ServerProperties();

        binder.bind("wasm", Bindable.ofInstance(wasm));
        binder.bind("ipfs", Bindable.ofInstance(ipfs));
        binder.bind("auth", Bindable.ofInstance(auth));
        binder.bind("server", Bindable.ofInstance(server));

        final var ipfsDefaults = new IpfsProperties();
        assertEquals(ipfsDefaults.getApiUrl(), ipfs.getApiUrl());
        assertEquals(ipfsDefaults.getApiTimeout(), ipfs.getApiTimeout());
        assertEquals(ipfsDefaults.getGatewayUrl(), ipfs.getGatewayUrl());
        assertTrue(auth.isCookieSecure());
        final var defaults = new WasmProperties();
        assertEquals(defaults.getEmxx(), wasm.getEmxx());
        assertEquals(defaults.getCompilationTimeout(), wasm.getCompilationTimeout());
        assertEquals(defaults.getExecutionTimeout(), wasm.getExecutionTimeout());
        assertEquals(defaults.getMemoryLimit(), wasm.getMemoryLimit());
        assertEquals(defaults.getOutputLimit(), wasm.getOutputLimit());
        assertEquals(8080, server.getPort());
        assertTrue(server.getAddress().isAnyLocalAddress());
    }
}
