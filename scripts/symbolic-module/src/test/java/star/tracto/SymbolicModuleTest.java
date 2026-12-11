package star.tracto;

import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Tests the reading of the optional arguments of the {@code oracles} command: the repository track and
 * {@code --new-tests=<file>}, after the configuration, in any order.
 */
class SymbolicModuleTest {

    private static final String[] FIXED = {"oracles", "7", "/repo", "/out", "/base", "auto", "/config.json"};

    private static String[] args(String... optional) {
        String[] args = new String[FIXED.length + optional.length];
        System.arraycopy(FIXED, 0, args, 0, FIXED.length);
        System.arraycopy(optional, 0, args, FIXED.length, optional.length);
        return args;
    }

    @Test
    void withoutOptionalArgumentsThereIsNeitherATrackNorNewTests() {
        SymbolicModule.OraclesArguments arguments = SymbolicModule.oraclesArguments(args());

        assertEquals(Optional.empty(), arguments.repoTrackPath());
        assertEquals(Optional.empty(), arguments.newTestsPath());
    }

    @Test
    void theTwoOptionalArgumentsAreReadInBothOrders() {
        SymbolicModule.OraclesArguments trackFirst = SymbolicModule.oraclesArguments(args("/track.json", "--new-tests=/new.txt"));
        SymbolicModule.OraclesArguments newTestsFirst = SymbolicModule.oraclesArguments(args("--new-tests=/new.txt", "/track.json"));

        for (SymbolicModule.OraclesArguments arguments : new SymbolicModule.OraclesArguments[]{trackFirst, newTestsFirst}) {
            assertEquals(Optional.of(Path.of("/track.json")), arguments.repoTrackPath());
            assertEquals(Optional.of(Path.of("/new.txt")), arguments.newTestsPath());
        }
    }

    @Test
    void eachOptionalArgumentAlone() {
        assertEquals(new SymbolicModule.OraclesArguments(Optional.of(Path.of("/track.json")), Optional.empty()),
                SymbolicModule.oraclesArguments(args("/track.json")));
        assertEquals(new SymbolicModule.OraclesArguments(Optional.empty(), Optional.of(Path.of("/new.txt"))),
                SymbolicModule.oraclesArguments(args("--new-tests=/new.txt")));
    }

    @Test
    void newTestsGivenTwiceAreRefused() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> SymbolicModule.oraclesArguments(args("--new-tests=/a.txt", "/track.json", "--new-tests=/b.txt")));

        assertTrue(e.getMessage().contains("--new-tests="), e.getMessage());
        assertTrue(e.getMessage().contains("twice"), e.getMessage());
    }
}
