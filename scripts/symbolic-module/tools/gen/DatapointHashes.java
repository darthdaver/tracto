import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.OutputStream;
import java.io.PrintStream;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.util.HashMap;
import java.util.Map;

/**
 * Reads a tokens or oracles dataset (a JSON array of test classes) from the standard input as a stream and prints one
 * line per datapoint: file of the test class, test prefix, its occurrence, md5 of the datapoint, token steps, target.
 * After the datapoints of each class entry it prints one line {@code #class <file> <md5 of the testClass without its
 * "testCases"> <md5 of the focalClass>} (tab-separated; the md5 of an absent focalClass is {@code -}), so that the class
 * records of two datasets can be compared without the test cases. For the comparison of datasets too large to load
 * (tools/gen/selection_check.py, tmp/gen/ab/compare-datapoints.py).
 */
public class DatapointHashes {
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
                        Map<String, Integer> seen = new HashMap<>();
                        while (p.nextToken() == JsonToken.START_OBJECT) {
                            MessageDigest md5 = MessageDigest.getInstance("MD5");
                            JsonGenerator g = factory.createGenerator(new DigestOutputStream(OutputStream.nullOutputStream(), md5));
                            g.copyCurrentEvent(p);
                            int depth = 1, steps = 0;
                            String top = null, second = null, identifier = "?", target = "";
                            while (depth > 0) {
                                JsonToken t = p.nextToken();
                                g.copyCurrentEvent(p);
                                if (t == JsonToken.START_OBJECT || t == JsonToken.START_ARRAY) {
                                    if (t == JsonToken.START_OBJECT && depth == 2 && "tokenSteps".equals(top)) steps++;
                                    depth++;
                                } else if (t == JsonToken.END_OBJECT || t == JsonToken.END_ARRAY) {
                                    depth--;
                                } else if (t == JsonToken.FIELD_NAME) {
                                    if (depth == 1) top = p.currentName();
                                    else if (depth == 2) second = p.currentName();
                                } else if (t == JsonToken.VALUE_STRING) {
                                    if (depth == 1 && "target".equals(top)) target = p.getText();
                                    else if (depth == 2 && "testPrefix".equals(top) && "identifier".equals(second)) identifier = p.getText();
                                }
                            }
                            g.close();
                            String hex = hex(md5.digest());
                            int n = seen.merge(identifier, 1, Integer::sum) - 1;
                            out.println(file + "\t" + identifier + "\t" + n + "\t" + hex + "\t" + steps + "\t"
                                    + target.replace('\t', ' ').replace('\n', ' ').replace('\r', ' '));
                        }
                    } else {
                        p.skipChildren();
                    }
                }
                out.println("#class\t" + file + "\t" + testClassMd5 + "\t" + focalClassMd5);
            }
        }
        out.flush();
    }

    private static String hex(byte[] digest) {
        StringBuilder hex = new StringBuilder();
        for (byte b : digest) hex.append(String.format("%02x", b));
        return hex.toString();
    }
}
