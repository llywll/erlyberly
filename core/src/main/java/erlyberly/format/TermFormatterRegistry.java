package erlyberly.format;

public final class TermFormatterRegistry {

    private static volatile TermFormatter formatter = new ErlangFormatter();

    private TermFormatterRegistry() {
    }

    public static TermFormatter get() {
        return formatter;
    }

    public static void set(TermFormatter value) {
        if (value == null) {
            throw new IllegalArgumentException("formatter must not be null");
        }
        formatter = value;
    }
}
