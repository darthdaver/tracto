package star.tracto.javaparser;

import com.github.javaparser.JavaParserBuild;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class JavaParserVersionTest {

    @Test
    void theCopiesBelongToThisVersion() throws Exception {
        // Read at run time: PROJECT_VERSION is a compile-time constant, javac would copy its value into this class.
        String version = (String) JavaParserBuild.class.getField("PROJECT_VERSION").get(null);
        assertEquals("3.28.2", version,
                "JavaParser is no longer 3.28.2: the copies under src/main/java/com/github/javaparser must be made "
                        + "again from the sources of the new version (and their TRACTO corrections checked) "
                        + "before this test is changed.");
    }
}
