package star.tracto.preprocessing;

import com.github.javaparser.StaticJavaParser;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.nodeTypes.NodeWithStatements;
import com.github.javaparser.ast.stmt.BlockStmt;
import com.github.javaparser.ast.stmt.DoStmt;
import com.github.javaparser.ast.stmt.ForEachStmt;
import com.github.javaparser.ast.stmt.ForStmt;
import com.github.javaparser.ast.stmt.IfStmt;
import com.github.javaparser.ast.stmt.Statement;
import com.github.javaparser.ast.stmt.TryStmt;
import com.github.javaparser.ast.stmt.WhileStmt;
import star.tracto.utils.javaParser.JavaParserUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/** Walks the statement boundaries of a test in source order. */
public final class OracleCycleCursor {
    public static final String MASK = "<mask>";
    public static final String ASSERTION = "<assertion>";
    private static final String CURSOR = "__tractoPrefixCursor__();";
    private static final Pattern ELSE = Pattern.compile("^else\\b");

    private OracleCycleCursor() {}

    public static String masked(MethodDeclaration method, int index) {
        var copy = method.clone();
        if (copy.toString().contains(CURSOR)) throw new IllegalArgumentException("Reserved cursor marker in test");
        var slot = slots(copy.getBody().orElseThrow()).get(index);
        slot.block().getStatements().add(slot.position(), StaticJavaParser.parseStatement(CURSOR));
        return lines(copy.toString().replace(CURSOR, MASK));
    }

    /**
     * JavaParser prints with the line separator of the source it parsed (CRLF for a test file written on Windows),
     * while a model may answer with either: the comparison of a reply with its input uses \n only.
     */
    private static String lines(String source) {
        return source.replace("\r\n", "\n").replace('\r', '\n');
    }

    /**
     * Reads the reply of the prefix model: the whole method, with the mask filled, removed, or replaced by
     * {@code <assertion>}, alone on its line or as the value of a local ({@code Exception error = <assertion>;}).
     */
    public static Edit read(String input, String reply, boolean singleLine) {
        input = lines(input);
        reply = lines(reply);
        if (reply.contains(MASK) || reply.contains(OracleInsertion.MASK) || reply.contains(CURSOR)) {
            throw new IllegalArgumentException("Return the full method with the mask filled or removed");
        }
        int assertions = reply.split(Pattern.quote(ASSERTION), -1).length - 1;
        if (assertions > 1) throw new IllegalArgumentException("Request only one assertion at a time");
        boolean oracle = assertions == 1;
        // The oracle position becomes the placeholder of OracleInsertion: a statement or the value of a local
        String source = oracle ? OracleInsertion.parseable(reply.replace(ASSERTION, OracleInsertion.MASK)) : reply;
        var method = StaticJavaParser.parseMethodDeclaration(source);
        var canonical = lines(method.toString());
        int mask = input.indexOf(MASK);
        String before = input.substring(0, mask).stripTrailing();
        String after = input.substring(mask + MASK.length()).stripLeading();
        if (!canonical.startsWith(before) || !canonical.endsWith(after)
                || canonical.length() < before.length() + after.length()) {
            throw new IllegalArgumentException("Keep the existing method and edit only at the mask");
        }
        String addition = canonical.substring(before.length(), canonical.length() - after.length()).strip();
        BlockStmt body = method.getBody().orElseThrow(() -> new IllegalArgumentException("Expected a method body"));
        if (oracle && !addition.equals(OracleInsertion.position(body).toString())) {
            throw new IllegalArgumentException("Request an assertion at the mask in a separate reply");
        }
        boolean attachedElse = ELSE.matcher(addition).find();
        if (!oracle) checkAddition(addition, attachedElse, singleLine);
        return new Edit(body, oracle, attachedElse);
    }

    /**
     * The text added at the mask must be complete statements, or a complete else: braces that close an existing block
     * and open a new one would keep the text around the mask but move the existing code into another block. In line
     * mode it must be one statement, or an else, whose blocks are all empty ({@code try {} catch (Exception e) {}}).
     */
    private static void checkAddition(String addition, boolean attachedElse, boolean singleLine) {
        BlockStmt added;
        try {
            // An else is read attached to a stand-in if, with the statements that may follow it
            added = StaticJavaParser.parseBlock("{\n" + (attachedElse ? "if (true) {} " : "") + addition + "\n}");
        } catch (RuntimeException incomplete) {
            throw new IllegalArgumentException("Keep the existing method and edit only at the mask: "
                    + "the code added at the mask must be complete Java statements");
        }
        if (!singleLine) return;
        var statements = added.getStatements();
        // The stand-in if contributes only its else: its own empty then block does not count
        Node line = attachedElse ? statements.get(0).asIfStmt().getElseStmt().orElseThrow()
                : statements.isEmpty() ? added : statements.get(0);
        if (statements.size() > 1
                || line.findAll(BlockStmt.class).stream().anyMatch(block -> !block.getStatements().isEmpty())) {
            throw new IllegalArgumentException("Add one line or an empty Java block in line mode");
        }
    }

    /**
     * The boundary after an accepted reply. The reply adds boundaries next to the mask: after the mask for a
     * statement, before it for an else attached to the if that precedes the mask. The cursor goes to the first of
     * these boundaries that ends its block: inside the first block the reply created, empty (an if, else or loop to be
     * filled) or not (after its last statement, where an assertion may be requested); otherwise after all the added
     * code. A reply that adds nothing moves the cursor to the next boundary.
     */
    public static int next(BlockStmt previous, Edit edit, int cursor) {
        List<Slot> slots = slots(edit.body());
        int added = slots.size() - slots(previous).size();
        if (added <= 0) return cursor + 1;
        int first = edit.attachedElse() ? cursor : cursor + 1;
        for (int index = first; index < first + added && index < slots.size(); index++) {
            Slot slot = slots.get(index);
            if (slot.position() == slot.block().getStatements().size()) return index;
        }
        return first + added - (edit.attachedElse() ? 0 : 1);
    }

    /**
     * The first block of an if, else, loop or try that is still empty, outside the assertions: a test is not complete
     * with one. An empty catch is a usual way to expect an exception, and stays allowed. Returns its description.
     */
    public static java.util.Optional<String> emptyBlock(BlockStmt body) {
        return body.findFirst(BlockStmt.class, block -> block.getStatements().isEmpty() && block.getParentNode()
                        .filter(parent -> parent instanceof IfStmt || parent instanceof ForStmt
                                || parent instanceof ForEachStmt || parent instanceof WhileStmt
                                || parent instanceof DoStmt || parent instanceof TryStmt).isPresent()
                        && block.findAncestor(Statement.class, JavaParserUtils::isAssertionStatement).isEmpty())
                .map(block -> {
                    Node parent = block.getParentNode().orElseThrow();
                    if (parent instanceof IfStmt conditional && conditional.getThenStmt() != block) {
                        return "the else of if (" + conditional.getCondition() + ")";
                    }
                    if (parent instanceof TryStmt statement && statement.getTryBlock() != block) return "a finally";
                    return parent.toString().lines().findFirst().orElse("").replaceAll("\\s*\\{$", "");
                });
    }

    public static int size(BlockStmt body) {
        return slots(body).size();
    }

    private static List<Slot> slots(BlockStmt root) {
        var slots = new ArrayList<Slot>();
        collect(root, slots);
        return slots;
    }

    private static void collect(Node node, List<Slot> slots) {
        if (node instanceof NodeWithStatements<?> block) {
            var statements = block.getStatements();
            for (int i = 0; i < statements.size(); i++) {
                slots.add(new Slot(block, i));
                // The blocks inside an assertion (the lambda of assertAll or assertThrows) belong to Tracto's oracle
                if (!isAssertion(statements.get(i))) collect(statements.get(i), slots);
            }
            slots.add(new Slot(block, statements.size()));
        } else {
            node.getChildNodes().forEach(child -> collect(child, slots));
        }
    }

    private static boolean isAssertion(Statement statement) {
        return JavaParserUtils.isAssertionStatement(statement);
    }

    private record Slot(NodeWithStatements<?> block, int position) {}

    public record Edit(BlockStmt body, boolean oracle, boolean attachedElse) {}
}
