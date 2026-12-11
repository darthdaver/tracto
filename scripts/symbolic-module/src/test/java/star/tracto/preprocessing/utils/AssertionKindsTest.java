package star.tracto.preprocessing.utils;

import com.github.javaparser.StaticJavaParser;
import com.github.javaparser.ast.stmt.Statement;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The group and the variant of an assertion (rules kinds-v1): the kind of each argument read from the syntax tree.
 */
class AssertionKindsTest {

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "assertEquals(ZKPaths.makePath(null, \"/\"), \"/\");|assertEquals(<obj>.<call>, <string>)",
            "assertTrue(startLatch.await(3, TimeUnit.SECONDS));|assertTrue(<obj>.<call>)",
            "assertThrows(IOException.class, () -> reader.read());|assertThrows(<classLiteral>, <lambda>)",
            "Assert.assertEquals(-1, x);|assertEquals(<number>, <name>)",
            "assertEquals(1L, helper(x));|assertEquals(<number>, <call>)",
            "assertEquals(3, a.b().c());|assertEquals(<number>, <obj>.<call>.<call>)",
            "assertEquals(3, a.b().c().d().e());|assertEquals(<number>, <obj>.<call>.<call>.<call>…)",
            "assertEquals(new A(1).b(), this.x);|assertEquals(<obj>.<call>, <name>)",
            "assertEquals(Constants.MAX, new A(1));|assertEquals(<name>, <new>)",
            "assertThat(x, is(y));|assertThat(<name>, <call>)",
            "assertTrue(a > b);|assertTrue(<comparison>)",
            "assertTrue(x instanceof A);|assertTrue(<instanceof>)",
            "assertTrue(a && b);|assertTrue(<logical>)",
            "assertTrue(!x);|assertTrue(<not>)",
            "assertEquals(\"a\" + b, c);|assertEquals(<concatenation>, <name>)",
            "assertEquals(a + b, c);|assertEquals(<arithmetic>, <name>)",
            "assertEquals((String) x, (y));|assertEquals(<name>, <name>)",
            "assertArrayEquals(new int[] { 1 }, a);|assertArrayEquals(<newArray>, <name>)",
            "assertEquals(a[0], 'c');|assertEquals(<arrayElement>, <char>)",
            "assertEquals(c ? a : b, null);|assertEquals(<conditional>, null)",
            "assertSame(A::b, true);|assertSame(<methodRef>, <boolean>)",
            "assertEquals(x = 1, y);|assertEquals(<other>, <name>)",
            "fail();|fail()",
            "assert x > 0 : \"m\";|assert <comparison> : <string>",
            "assert ok;|assert <name>",
            "assertEquals(-x, y);|assertEquals(<arithmetic>, <name>)",
            "assertEquals(+x, y);|assertEquals(<arithmetic>, <name>)",
            "assertEquals(~x, y);|assertEquals(<arithmetic>, <name>)",
            "assertEquals(++x, y);|assertEquals(<arithmetic>, <name>)",
            "assertEquals(x++, y);|assertEquals(<arithmetic>, <name>)",
            "assertEquals(i++, y);|assertEquals(<arithmetic>, <name>)",
            "assertEquals(--i, -1);|assertEquals(<arithmetic>, <number>)",
            "assertEquals(x--, y);|assertEquals(<arithmetic>, <name>)"
    })
    void theGroupOfAnAssertion(String statement, String expected) {
        assertEquals(expected, AssertionKinds.group(StaticJavaParser.parseStatement(statement)));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "assertEquals(3, list.size());|assertEquals(<number>, <name>.size())",
            "assertEquals(ZKPaths.makePath(null, \"/\"), \"/\");|assertEquals(<name>.makePath(null, <string>), <string>)",
            "assertEquals(new Foo(a, 1).bar(), x.y);|assertEquals(new Foo(<name>, <number>).bar(), <name>)",
            "assertThrows(IOException.class, () -> reader.read());|assertThrows(<classLiteral>, () -> <name>.read())",
            "assert a.b() > 0;|assert <name>.b() > <number>"
    })
    void theVariantOfAnAssertion(String statement, String expected) {
        assertEquals(expected, AssertionKinds.variant(StaticJavaParser.parseStatement(statement)));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "// why\nassertEquals(1, x);",
            "assertEquals(1, x); // tail",
            "assertEquals(1, /* c */ x);",
            "/* a */ assertEquals(1, /* b */ x); // c"
    })
    void commentsChangeNeitherTheGroupNorTheVariantNorTheStatement(String commented) {
        Statement statement = StaticJavaParser.parseStatement(commented);
        Statement plain = StaticJavaParser.parseStatement("assertEquals(1, x);");
        int comments = statement.getAllContainedComments().size() + (statement.getComment().isPresent() ? 1 : 0);

        assertEquals(AssertionKinds.group(plain), AssertionKinds.group(statement));
        assertEquals(AssertionKinds.variant(plain), AssertionKinds.variant(statement));
        assertEquals(comments, statement.getAllContainedComments().size() + (statement.getComment().isPresent() ? 1 : 0));
    }
}
