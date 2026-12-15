package star.tracto.preprocessing.utils;

import com.github.javaparser.JavaParser;
import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.ast.body.MethodDeclaration;
import org.junit.jupiter.api.Test;
import star.tracto.preprocessing.components.Callable;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Tests the choice of the method of the prefix class that a datapoint is made from
 * ({@link TokensUtils#testPrefixMethod}): by name, and by signature when several methods have the name (final review 2,
 * item C1).
 */
class TestPrefixMethodTest {

    /**
     * A prefix class: a helper {@code check(String)}, then the method left whole {@code check(int, double)}, a method with
     * a parameter of the class itself (named as the prefix class, as in the file of a prefix class), and a method alone
     * with its name.
     */
    private static final String PREFIX_CLASS = """
            package com.acme;

            public class CalcTestSTARSplitTestPrefix extends BaseTest {

                boolean check(String label) {
                    return label.isEmpty();
                }

                @Override
                protected void check(int index, double value) {
                }

                void check(CalcTestSTARSplitTestPrefix other) {
                }

                public void testTwo_split_0() {
                }
            }
            """;

    private static List<MethodDeclaration> methods() {
        return new JavaParser(new ParserConfiguration()).parse(PREFIX_CLASS).getResult().orElseThrow().getType(0).getMethods();
    }

    private static Callable testPrefix(String identifier, String signature) {
        return new Callable(identifier, List.of(), List.of(), signature, List.of(), List.of(), null, "", "{ }", List.of());
    }

    @Test
    void aMethodAloneWithItsNameIsTakenWhateverItsSignature() {
        List<MethodDeclaration> methods = methods();

        Optional<MethodDeclaration> method = TokensUtils.testPrefixMethod(methods, testPrefix("testTwo_split_0", "public void testTwo_split_0(int other)"));

        assertSame(methods.get(3), method.orElseThrow());
    }

    @Test
    void ofSeveralMethodsWithTheNameTheOneWithTheSignatureIsTaken() {
        List<MethodDeclaration> methods = methods();

        assertSame(methods.get(1), TokensUtils.testPrefixMethod(methods, testPrefix("check", "protected void check(int index, double value)")).orElseThrow());
        assertSame(methods.get(0), TokensUtils.testPrefixMethod(methods, testPrefix("check", "boolean check(String label)")).orElseThrow());
    }

    /** The signature of the test prefix names the split class, as the split class writes it; the prefix class names itself. */
    @Test
    void theSignatureIsComparedAsTheSplitClassWritesIt() {
        List<MethodDeclaration> methods = methods();

        Optional<MethodDeclaration> method = TokensUtils.testPrefixMethod(methods, testPrefix("check", "void check(CalcTestSTARSplitTest other)"));

        assertSame(methods.get(2), method.orElseThrow());
    }

    @Test
    void ofSeveralMethodsWithTheNameNoneWithTheSignatureIsAnError() {
        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> TokensUtils.testPrefixMethod(methods(), testPrefix("check", "void check(long index)")));

        assertTrue(error.getMessage().contains("3 methods of the prefix class are named check, none with the signature void check(long index)"),
                error.getMessage());
    }

    @Test
    void noMethodWithTheName() {
        assertEquals(Optional.empty(), TokensUtils.testPrefixMethod(methods(), testPrefix("testThree_split_0", "public void testThree_split_0()")));
    }
}
