package star.tracto.data.enums;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Tests the JUnit assertions ({@link JUnitAssertionType}), given by their names.
 */
class JUnitAssertionTypeTest {

    /**
     * The message of the exception that {@link JUnitAssertionType#fromString} throws for a name that is no JUnit assertion
     * is the text of {@link JUnitAssertionType#noConstantMessage}, which the check of the tokens stage also writes after
     * "Assertion do not start with JUnit api" (design item 26): the two cannot drift apart. The text is the one of before
     * (the messages of the datasets stay the same).
     */
    @Test
    void fromStringThrowsTheMessageOfANameThatIsNoAssertion() {
        for (String name : List.of("assert", "this", "assertequals", "Assert", "")) {
            IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> JUnitAssertionType.fromString(name));
            assertEquals(JUnitAssertionType.noConstantMessage(name), e.getMessage(), "\"" + name + "\"");
        }
        assertEquals("No constant with assertionMethodName assert found", JUnitAssertionType.noConstantMessage("assert"));
        assertEquals("No constant with assertionMethodName  found", JUnitAssertionType.noConstantMessage(""));
    }
}
