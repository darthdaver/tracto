package star.tracto.preprocessing.utils;

import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/** Tests the rule of the oracles that name their own test class. */
class OwnTestClassTest {

    @Test
    void theFormsOfAName() {
        Set<String> forms = Set.of("CalcTest", "CalcTestSTARNormalizedTest", "CalcTestSTARSplitTest",
                "CalcTestSTARSplitTestPrefix");
        for (String name : forms) {
            assertEquals(forms, OwnTestClass.forms(name), name);
            assertEquals("CalcTest", OwnTestClass.original(name), name);
        }
    }

    @Test
    void namedInCode() {
        for (String text : new String[]{"assertEquals(3, CalcTestSTARSplitTest.three());", "new CalcTestSTARSplitTest()",
                "CalcTestSTARSplitTest::three", "(CalcTestSTARSplitTest) x", "List<CalcTestSTARSplitTest>",
                "CalcTestSTARSplitTest.class", "com.acme.CalcTest.three()", "Consumer<CalcTest>",
                "f(CalcTestSTARNormalizedTest.x, \"a\")", "g(CalcTestSTARSplitTestPrefix.y)",
                "assertEquals(\"a\", CalcTest.s(\"b\")); // c", "h(\"\"\"\n x\n\"\"\", CalcTest.z)"}) {
            assertTrue(OwnTestClass.namedIn(text, "CalcTestSTARNormalizedTest"), text);
        }
    }

    @Test
    void notNamedInCode() {
        for (String text : new String[]{"assertEquals(\"CalcTestSTARSplitTest.json\", name)",
                "assertTrue(s.contains(\"CalcTest\"))", "OtherCalcTest.three()", "CalcTestSTARSplitTestHelper.x()",
                "calcTest.three()", "assertTrue(x /* CalcTest */)", "assertTrue(x); // CalcTest",
                "f('\"', \"CalcTest\")", "h(\"\"\"\n CalcTest \"\"\"\", y)"}) {
            assertFalse(OwnTestClass.namedIn(text, "CalcTestSTARNormalizedTest"), text);
        }
    }
}
