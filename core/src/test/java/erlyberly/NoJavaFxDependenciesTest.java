package erlyberly;

import org.junit.Test;

import static org.junit.Assert.assertThrows;

public class NoJavaFxDependenciesTest {

    @Test
    public void javaFxIsNotOnCoreClasspath() {
        assertThrows(ClassNotFoundException.class,
                () -> Class.forName("javafx.application.Platform"));
    }
}
