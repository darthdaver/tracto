package star.tracto.data.enums;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Tests the kinds of the JUnit annotations ({@link JUnitAnnotationType}), given by their simple names.
 */
class JUnitAnnotationTypeTest {

    /**
     * The life-cycle annotations of JUnit 4 and 5 (design item 28: a method with one of them and no test annotation is a
     * set-up or tear-down method, never a test case) are exactly the eight; a test annotation, another JUnit annotation
     * and {@code @Override} are not.
     */
    @Test
    void theLifecycleAnnotationsAreExactlyTheEight() {
        for (String name : List.of("Before", "After", "BeforeClass", "AfterClass", "BeforeEach", "AfterEach", "BeforeAll", "AfterAll")) {
            assertTrue(JUnitAnnotationType.isLifecycleAnnotation(name), name);
        }
        for (String name : List.of("Test", "Tag", "DisplayName", "Disabled", "Ignore", "Timeout", "Override")) {
            assertFalse(JUnitAnnotationType.isLifecycleAnnotation(name), name);
        }
    }
}
