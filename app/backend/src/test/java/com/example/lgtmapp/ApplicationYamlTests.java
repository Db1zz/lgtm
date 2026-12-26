package com.example.lgtmapp;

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
        final var server = new ServerProperties();

        binder.bind("wasm", Bindable.ofInstance(wasm));
        binder.bind("server", Bindable.ofInstance(server));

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
