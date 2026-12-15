package star.tracto.data.enums;

/**
 * Names and folders used by the pipeline. The first six are the suffixes of the classes (and files) it generates from
 * a test class {@code <Test>}: {@code <Test>_NormalizedTest}, {@code <Test>_SplitTest} and {@code <Test>_SplitTestPrefix}
 * (before 2026-12-15 the label was {@code STAR}: {@code <Test>STARSplitTest}, ...). The main code reads them from here
 * only.
 */
public enum NamingConvention {
    NORMALIZED_TEST_CLASS("_NormalizedTest"),
    NORMALIZED_TEST_FILE("_NormalizedTest.java"),
    TEST_SPLIT_CLASS("_SplitTest"),
    TEST_SPLIT_FILE("_SplitTest.java"),
    TEST_PREFIX_SPLIT_CLASS("_SplitTestPrefix"),
    TEST_PREFIX_SPLIT_FILE("_SplitTestPrefix.java"),
    LIB_FOLDER("processed_libs"),
    SOURCE_LIB_FOLDER("processed_libs/sources"),
    JAR_LIB_FOLDER("processed_libs/jars"),
    DECOMPILED_LIB_FOLDER("processed_libs/decompiled"),
    DELOMBOK_LIB_FOLDER("processed_libs/delombok"),
    JAVA_CLASSPATHS_JSON("lib/java_classpaths.json"),;

    private final String conventionName;

    NamingConvention(String conventionName) {
        this.conventionName = conventionName;
    }

    public String getConventionName() {
        return conventionName;
    }
}
