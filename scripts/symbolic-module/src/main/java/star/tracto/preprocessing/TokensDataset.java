package star.tracto.preprocessing;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JavaType;
import com.fasterxml.jackson.databind.MappingIterator;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.javatuples.Pair;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import star.tracto.SymbolicModule;
import star.tracto.data.records.OraclesDatasetConfig;
import star.tracto.preprocessing.components.OracleDatapoint;
import star.tracto.preprocessing.components.PartialOracleDatapoint;
import star.tracto.preprocessing.components.TestClazzDatapoints;
import star.tracto.preprocessing.utils.TokensUtils;
import star.tracto.utils.FilesUtils;
import star.tracto.utils.JsonArrayWriter;
import star.tracto.utils.javaParser.JavaParserUtils;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

// antlr4 -Dlanguage=Java ./grammars/JavaLexer.g4 ./grammars/JavaParser.g4

public class TokensDataset {

    /* The logger for the class. */
    private static final Logger logger = LoggerFactory.getLogger(TokensUtils.class);

    public static void generate(Path repoRootPath, Path outputPath, String mode, String projectIdentifier, String classpath) throws IOException {
        // Update classpath with the libraries paths
        List<Path> librariesPaths = SymbolicModule.findLibrariesPaths(repoRootPath);
        for (Path libraryPath : librariesPaths) {
            classpath += ":" + libraryPath.toString();
        }

        // Individuate the input oracles dataset path referencing the project identifier
        Path inputDatasetPath = outputPath.resolve("raw-oracles-dataset-" + mode).resolve(projectIdentifier);
        // Generate directories to output path if they do not exist
        Path outputDatasetPath = outputPath.resolve("raw-tokens-dataset-" + mode).resolve(projectIdentifier);
        Path outputStatisticsPath = outputPath.resolve("statistics-tokens-dataset-" + mode);
        FilesUtils.createDirectories(outputDatasetPath);
        FilesUtils.createDirectories(outputStatisticsPath);
        // Setup the repository root path for JavaParser
        JavaParserUtils.setRepoJavaParser(repoRootPath, classpath);
        // The stage writes no source file: the files parsed to list their types are parsed once, not at every oracle
        // and every token
        JavaParserUtils.shareParsedFiles(true);
        // ObjectMapper for JSON processing
        ObjectMapper objectMapper = new ObjectMapper();
        // Define the filename pattern to match: oracles-datapoints-*.json
        Pattern filePattern = Pattern.compile(".*oracles-datapoints-.*\\.json");
        // Set up Jackson type for reading input JSON
        ObjectMapper mapper = new ObjectMapper();
        JavaType innerType = mapper.getTypeFactory().constructParametricType(TestClazzDatapoints.class, OracleDatapoint.class);

        // Walk through the directory and process files recursively
        Files.walk(inputDatasetPath)
                .filter(Files::isRegularFile) // Only process files, not directories
                .filter(path -> filePattern.matcher(path.getFileName().toString()).matches()) // Match pattern
                .forEach(filePath -> {
                    // Each test class is read, processed and written one at a time, instead of the whole file at once
                    // (Step 23): only the errors statistics (small) are kept until the end of the file
                    HashMap<String, HashMap<String, HashMap<String, List<String>>>> errorsStatistics = new HashMap<>();
                    Path datapointsOutFile = outputDatasetPath.resolve(filePath.getFileName().toString());
                    Path statsOutFile = outputStatisticsPath.resolve(filePath.getFileName().toString());
                    int datapointsProcessed;
                    try (MappingIterator<TestClazzDatapoints<OracleDatapoint>> testClazzOraclesDatapoints = FilesUtils.readJSONArray(filePath, innerType);
                         JsonArrayWriter datapointsWriter = new JsonArrayWriter(objectMapper, datapointsOutFile)) {
                        while (testClazzOraclesDatapoints.hasNextValue()) {
                            TestClazzDatapoints testClazzDatapoint = testClazzOraclesDatapoints.nextValue();
                            TestClazzDatapoints testClazzDatapoints;
                            try {
                                Pair<TestClazzDatapoints, HashMap<String, HashMap<String, List<String>>>> result = TokensUtils.generateTokenSteps(repoRootPath, testClazzDatapoint);
                                testClazzDatapoints = result.getValue0();
                                errorsStatistics.put(testClazzDatapoints.testClass().filePath(), result.getValue1());
                            } catch (IllegalStateException | StackOverflowError e) {
                                logger.error("Error while generating the tokens of test class {}: {}", testClazzDatapoint.testClass().filePath(), e.getMessage() != null ? e.getMessage() : e.toString());
                                continue;
                            }
                            datapointsWriter.write(testClazzDatapoints);
                        }
                        datapointsProcessed = datapointsWriter.written();
                    } catch (IOException e) {
                        throw new RuntimeException("Error reading or writing JSON of file " + filePath, e);
                    }

                    logger.info("Datapoints processed: {}", datapointsProcessed);

                    try {
                        objectMapper.writerWithDefaultPrettyPrinter().writeValue(statsOutFile.toFile(), errorsStatistics);
                    } catch (IOException e) {
                        throw new RuntimeException("Error writing JSON to file", e);
                    }
                });
    }
}
