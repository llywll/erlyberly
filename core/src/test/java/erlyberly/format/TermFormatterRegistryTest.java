package erlyberly.format;

import erlyberly.ModFunc;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class TermFormatterRegistryTest {

    @Test
    public void defaultsToErlangFormatter() {
        assertTrue(TermFormatterRegistry.get() instanceof ErlangFormatter);
    }

    @Test
    public void canReplaceFormatter() {
        TermFormatter previous = TermFormatterRegistry.get();
        ElixirFormatter elixir = new ElixirFormatter();
        try {
            TermFormatterRegistry.set(elixir);
            assertSame(elixir, TermFormatterRegistry.get());
        } finally {
            TermFormatterRegistry.set(previous);
        }
    }

    @Test
    public void rejectsNullWithoutReplacingFormatter() {
        TermFormatter previous = TermFormatterRegistry.get();
        try {
            TermFormatterRegistry.set(null);
            fail("Expected null formatter to be rejected");
        } catch (IllegalArgumentException expected) {
            assertSame(previous, TermFormatterRegistry.get());
        } finally {
            TermFormatterRegistry.set(previous);
        }
    }

    @Test
    public void registrySelectionControlsModFuncFormatting() {
        TermFormatter previous = TermFormatterRegistry.get();
        ModFunc function = new ModFunc("my_module", "run", 2, true, false);
        ModFunc module = new ModFunc("Elixir.MyModule", null, 0, false, false);
        try {
            TermFormatterRegistry.set(new ElixirFormatter());
            assertEquals(":my_module.run/2", function.toFullString());
            assertEquals("MyModule", module.toString());

            TermFormatterRegistry.set(new ErlangFormatter());
            assertEquals("my_module:run/2", function.toFullString());
            assertEquals("Elixir.MyModule", module.toString());
        } finally {
            TermFormatterRegistry.set(previous);
        }
    }
}
