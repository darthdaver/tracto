package star.tracto.javaparser;

import com.github.javaparser.JavaParserBuild;
import com.github.javaparser.resolution.types.ResolvedReferenceType;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JavaParserVersionTest {

    @Test
    void theCopiesBelongToThisVersion() {
        assertEquals("3.28.2", JavaParserBuild.PROJECT_VERSION,
                "JavaParser is no longer 3.28.2: the copies under src/main/java/com/github/javaparser must be made "
                        + "again from the sources of the new version (and their TRACTO corrections checked) "
                        + "before this test is changed.");
    }

    @Test
    void theCopyOfResolvedReferenceTypeIsTheClassUnderTest() throws Exception {
        Path location = Paths.get(ResolvedReferenceType.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        assertTrue(location.endsWith(Paths.get("target", "classes")),
                "ResolvedReferenceType is loaded from " + location + ", not from the module's own classes");
    }
}
