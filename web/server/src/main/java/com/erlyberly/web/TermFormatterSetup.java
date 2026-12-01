package com.erlyberly.web;

import erlyberly.PrefBind;
import erlyberly.format.ElixirFormatter;
import erlyberly.format.ErlangFormatter;
import erlyberly.format.LFEFormatter;
import erlyberly.format.TermFormatterRegistry;

/** Selects the core term formatter from the existing Web preference. */
final class TermFormatterSetup {

    private TermFormatterSetup() {
    }

    static void configure() {
        String format = PrefBind.getOrDefault("termFormatting", "erlang").toString();
        configure(format);
    }

    static void configure(String format) {
        TermFormatterRegistry.set(switch (format) {
            case "elixir" -> new ElixirFormatter();
            case "lfe" -> new LFEFormatter();
            default -> new ErlangFormatter();
        });
    }
}
