package star.tracto.preprocessing.utils;

import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/** Tests the rule of the oracles that name their own test class. */
class OwnTestClassTest {

    @Test
    void theFormsOfAName() {
        Set<String> forms = Set.of("CalcTest", "CalcTest_NormalizedTest", "CalcTest_SplitTest",
                "CalcTest_SplitTestPrefix");
        for (String name : forms) {
            assertEquals(forms, OwnTestClass.forms(name), name);
            assertEquals("CalcTest", OwnTestClass.original(name), name);
        }
    }

    @Test
    void namedInCode() {
        for (String text : new String[]{"assertEquals(3, CalcTest_SplitTest.three());", "new CalcTest_SplitTest()",
                "CalcTest_SplitTest::three", "(CalcTest_SplitTest) x", "List<CalcTest_SplitTest>",
                "CalcTest_SplitTest.class", "com.acme.CalcTest.three()", "Consumer<CalcTest>",
                "f(CalcTest_NormalizedTest.x, \"a\")", "g(CalcTest_SplitTestPrefix.y)",
                "assertEquals(\"a\", CalcTest.s(\"b\")); // c", "h(\"\"\"\n x\n\"\"\", CalcTest.z)"}) {
            assertTrue(OwnTestClass.namedIn(text, "CalcTest_NormalizedTest"), text);
        }
    }

    @Test
    void notNamedInCode() {
        for (String text : new String[]{"assertEquals(\"CalcTest_SplitTest.json\", name)",
                "assertTrue(s.contains(\"CalcTest\"))", "OtherCalcTest.three()", "CalcTest_SplitTestHelper.x()",
                "calcTest.three()", "assertTrue(x /* CalcTest */)", "assertTrue(x); // CalcTest",
                "f('\"', \"CalcTest\")", "h(\"\"\"\n CalcTest \"\"\"\", y)"}) {
            assertFalse(OwnTestClass.namedIn(text, "CalcTest_NormalizedTest"), text);
        }
    }
}
