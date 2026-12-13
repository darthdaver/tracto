import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.OutputStream;
import java.io.PrintStream;
import java.io.StringWriter;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Reads a tokens dataset (a JSON array of test class records) from the standard input as a stream and prints one JSON
 * line per datapoint, for the comparison of the candidates of two tokens datasets (tools/gen/candidates_check.py):
 * <ul>
 *   <li>{@code file}: the file of the test class ({@code testClass.filePath});</li>
 *   <li>{@code identifier}: the test prefix identifier;</li>
 *   <li>{@code md5}: the md5 of the datapoint with the {@code nextPossibleProjectTokens} of every step replaced by an
 *       empty array;</li>
 *   <li>{@code fields}: the md5 of each field of the datapoint but {@code tokenSteps}, and {@code steps}: the md5 of each
 *       field of each token step but {@code nextPossibleProjectTokens} (they name the field of a difference);</li>
 *   <li>{@code candidates}: the {@code nextPossibleProjectTokens} of each step ({@code null} for a step without that
 *       array).</li>
 * </ul>
 * After the datapoints of each test class record it prints one line {@code {"class": <file>, "testClass": <md5 of the
 * testClass without its "testCases">, "focalClass": <md5 of the focalClass, "-" if absent>}}, as
 * {@code DatapointHashes.java} does for the class records. Only one datapoint is held in memory at a time.
 */
public class CandidateLists {

    private static final String CANDIDATES = "nextPossibleProjectTokens";

    public static void main(String[] args) throws Exception {
        JsonFactory factory = new JsonFactory();
        PrintStream out = new PrintStream(new BufferedOutputStream(System.out, 1 << 16), false, "UTF-8");
        try (JsonParser p = factory.createParser(new BufferedInputStream(System.in, 1 << 20))) {
            if (p.nextToken() != JsonToken.START_ARRAY) throw new IllegalStateException("not an array");
            while (p.nextToken() == JsonToken.START_OBJECT) {
                String file = "?";
                String testClassMd5 = "-", focalClassMd5 = "-";
                while (p.nextToken() == JsonToken.FIELD_NAME) {
                    String name = p.currentName();
                    JsonToken value = p.nextToken();
                    if (name.equals("testClass") && value == JsonToken.START_OBJECT) {
                        MessageDigest md5 = MessageDigest.getInstance("MD5");
                        JsonGenerator g = factory.createGenerator(new DigestOutputStream(OutputStream.nullOutputStream(), md5));
                        g.copyCurrentEvent(p);
                        int depth = 1;
                        String field = null;
                        while (depth > 0) {
                            JsonToken t = p.nextToken();
                            if (t == JsonToken.FIELD_NAME && depth == 1 && p.currentName().equals("testCases")) {
                                p.nextToken();
                                p.skipChildren();
                                continue;
                            }
                            g.copyCurrentEvent(p);
                            if (t == JsonToken.START_OBJECT || t == JsonToken.START_ARRAY) depth++;
                            else if (t == JsonToken.END_OBJECT || t == JsonToken.END_ARRAY) depth--;
                            else if (t == JsonToken.FIELD_NAME && depth == 1) field = p.currentName();
                            else if (t == JsonToken.VALUE_STRING && depth == 1 && "filePath".equals(field)) file = p.getText();
                        }
                        g.close();
                        testClassMd5 = hex(md5.digest());
                    } else if (name.equals("focalClass")) {
                        MessageDigest md5 = MessageDigest.getInstance("MD5");
                        JsonGenerator g = factory.createGenerator(new DigestOutputStream(OutputStream.nullOutputStream(), md5));
                        g.copyCurrentStructure(p);
                        g.close();
                        focalClassMd5 = hex(md5.digest());
                    } else if (name.equals("datapoints") && value == JsonToken.START_ARRAY) {
                        while (p.nextToken() == JsonToken.START_OBJECT) {
                            out.println(datapoint(factory, p, file));
                        }
                    } else {
                        p.skipChildren();
                    }
                }
                StringWriter line = new StringWriter();
                try (JsonGenerator w = factory.createGenerator(line)) {
                    w.writeStartObject();
                    w.writeStringField("class", file);
                    w.writeStringField("testClass", testClassMd5);
                    w.writeStringField("focalClass", focalClassMd5);
                    w.writeEndObject();
                }
                out.println(line);
            }
        }
        out.flush();
    }

    /** The line of the datapoint whose START_OBJECT is the current token of the parser (read up to its END_OBJECT). */
    private static String datapoint(JsonFactory factory, JsonParser p, String file) throws Exception {
        MessageDigest md5 = MessageDigest.getInstance("MD5");
        JsonGenerator g = factory.createGenerator(new DigestOutputStream(OutputStream.nullOutputStream(), md5));
        Map<String, String> fields = new LinkedHashMap<>();
        List<Map<String, String>> steps = new ArrayList<>();
        List<List<String>> candidates = new ArrayList<>();
        String identifier = "?";
        g.writeStartObject();
        while (p.nextToken() == JsonToken.FIELD_NAME) {
            String name = p.currentName();
            g.writeFieldName(name);
            if (p.nextToken() == JsonToken.START_ARRAY && name.equals("tokenSteps")) {
                g.writeStartArray();
                while (p.nextToken() == JsonToken.START_OBJECT) {
                    g.writeStartObject();
                    Map<String, String> step = new LinkedHashMap<>();
                    List<String> stepCandidates = null;
                    while (p.nextToken() == JsonToken.FIELD_NAME) {
                        String field = p.currentName();
                        g.writeFieldName(field);
                        if (p.nextToken() == JsonToken.START_ARRAY && field.equals(CANDIDATES)) {
                            stepCandidates = new ArrayList<>();
                            while (p.nextToken() != JsonToken.END_ARRAY) {
                                stepCandidates.add(p.getText());
                            }
                            g.writeStartArray();
                            g.writeEndArray();
                        } else {
                            step.put(field, copyValue(factory, p, g, null));
                        }
                    }
                    g.writeEndObject();
                    steps.add(step);
                    candidates.add(stepCandidates);
                }
                g.writeEndArray();
            } else {
                String[] prefixIdentifier = name.equals("testPrefix") ? new String[1] : null;
                fields.put(name, copyValue(factory, p, g, prefixIdentifier));
                if (prefixIdentifier != null && prefixIdentifier[0] != null) {
                    identifier = prefixIdentifier[0];
                }
            }
        }
        g.writeEndObject();
        g.close();
        StringWriter line = new StringWriter();
        try (JsonGenerator w = factory.createGenerator(line)) {
            w.writeStartObject();
            w.writeStringField("file", file);
            w.writeStringField("identifier", identifier);
            w.writeStringField("md5", hex(md5.digest()));
            w.writeObjectFieldStart("fields");
            for (Map.Entry<String, String> field : fields.entrySet()) {
                w.writeStringField(field.getKey(), field.getValue());
            }
            w.writeEndObject();
            w.writeArrayFieldStart("steps");
            for (Map<String, String> step : steps) {
                w.writeStartObject();
                for (Map.Entry<String, String> field : step.entrySet()) {
                    w.writeStringField(field.getKey(), field.getValue());
                }
                w.writeEndObject();
            }
            w.writeEndArray();
            w.writeArrayFieldStart("candidates");
            for (List<String> stepCandidates : candidates) {
                if (stepCandidates == null) {
                    w.writeNull();
                    continue;
                }
                w.writeStartArray();
                for (String candidate : stepCandidates) {
                    w.writeString(candidate);
                }
                w.writeEndArray();
            }
            w.writeEndArray();
            w.writeEndObject();
        }
        return line.toString();
    }

    /**
     * Copies the value whose first token is the current token of the parser to the generator of the datapoint and
     * returns its own md5; with {@code identifier}, keeps there the text of its top-level field {@code identifier}.
     */
    private static String copyValue(JsonFactory factory, JsonParser p, JsonGenerator g, String[] identifier) throws Exception {
        MessageDigest md5 = MessageDigest.getInstance("MD5");
        try (JsonGenerator value = factory.createGenerator(new DigestOutputStream(OutputStream.nullOutputStream(), md5))) {
            int depth = 0;
            String field = null;
            JsonToken t = p.currentToken();
            while (true) {
                g.copyCurrentEvent(p);
                value.copyCurrentEvent(p);
                if (t.isStructStart()) depth++;
                else if (t.isStructEnd()) depth--;
                else if (t == JsonToken.FIELD_NAME && depth == 1) field = p.currentName();
                else if (identifier != null && t == JsonToken.VALUE_STRING && depth == 1 && "identifier".equals(field)) identifier[0] = p.getText();
                if (depth == 0) break;
                t = p.nextToken();
            }
        }
        return hex(md5.digest());
    }

    private static String hex(byte[] digest) {
        StringBuilder hex = new StringBuilder();
        for (byte b : digest) hex.append(String.format("%02x", b));
        return hex.toString();
    }
}
