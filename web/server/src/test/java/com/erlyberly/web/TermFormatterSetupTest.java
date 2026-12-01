package com.erlyberly.web;

import erlyberly.format.ElixirFormatter;
import erlyberly.format.ErlangFormatter;
import erlyberly.format.LFEFormatter;
import erlyberly.format.TermFormatter;
import erlyberly.format.TermFormatterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertInstanceOf;

class TermFormatterSetupTest {

    private TermFormatter previousFormatter;

    @BeforeEach
    void rememberRegistryValue() {
        previousFormatter = TermFormatterRegistry.get();
    }

    @AfterEach
    void restoreRegistryValue() {
        TermFormatterRegistry.set(previousFormatter);
    }

    @Test
    void selectsElixirFormatterForElixirPreference() {
        TermFormatterSetup.configure("elixir");
        assertInstanceOf(ElixirFormatter.class, TermFormatterRegistry.get());
    }

    @Test
    void selectsLfeFormatterForLfePreference() {
        TermFormatterSetup.configure("lfe");
        assertInstanceOf(LFEFormatter.class, TermFormatterRegistry.get());
    }

    @ParameterizedTest
    @ValueSource(strings = {"erlang", "unknown-format"})
    void defaultsToErlangFormatter(String preference) {
        TermFormatterSetup.configure(preference);
        assertInstanceOf(ErlangFormatter.class, TermFormatterRegistry.get());
    }
}
