package star.tracto.preprocessing;

import static star.tracto.PrefixConstants.CURSOR;
import static star.tracto.PrefixConstants.CYCLE_ASSERTION;
import static star.tracto.PrefixConstants.CYCLE_MASK;
import static star.tracto.PrefixConstants.ELSE;
import static star.tracto.PrefixConstants.PREFIX_MASK;

import com.github.javaparser.StaticJavaParser;
import com.github.javaparser.printer.configuration.DefaultConfigurationOption;
import com.github.javaparser.printer.configuration.DefaultPrinterConfiguration;
import com.github.javaparser.printer.configuration.DefaultPrinterConfiguration.ConfigOption;
import com.github.javaparser.printer.configuration.PrinterConfiguration;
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
import java.util.Optional;
import java.util.regex.Pattern;

/** Walks the statement boundaries of a test in source order. */
public final class OracleCycleCursor {

    private OracleCycleCursor() {}

    /**
     * The markers of the cycle protocol, which must not occur in the test itself: a literal {@code "<mask>"} would be
     * taken for the mask when the reply is compared with its input, a literal {@code "<assertion>"} for a request of
     * an oracle.
     */
    private static final List<String> RESERVED_MARKERS = List.of(CURSOR, CYCLE_MASK, CYCLE_ASSERTION, PREFIX_MASK);

    /** Prints a node without its comments: a reply is compared with its input whatever comments the model kept. */
    private static final PrinterConfiguration WITHOUT_COMMENTS = new DefaultPrinterConfiguration()
            .removeOption(new DefaultConfigurationOption(ConfigOption.PRINT_COMMENTS));

    public static String masked(MethodDeclaration method, int index) {
        var copy = method.clone();
        String printed = copy.toString();
        for (String marker : RESERVED_MARKERS) {
            if (printed.contains(marker)) {
                throw new IllegalArgumentException("The test contains " + marker
                        + ", a reserved marker of the prefix/oracle cycle");
            }
        }
        var slot = slots(copy.getBody().orElseThrow()).get(index);
        slot.block().getStatements().add(slot.position(), StaticJavaParser.parseStatement(CURSOR));
        return lines(copy.toString().replace(CURSOR, CYCLE_MASK));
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
        if (reply.contains(CYCLE_MASK) || reply.contains(PREFIX_MASK) || reply.contains(CURSOR)) {
            throw new IllegalArgumentException("Return the full method with the mask filled or removed");
        }
        int assertions = reply.split(Pattern.quote(CYCLE_ASSERTION), -1).length - 1;
        if (assertions > 1) throw new IllegalArgumentException("Request only one assertion at a time");
        boolean oracle = assertions == 1;
        // The oracle position becomes the placeholder of OracleInsertion: a statement or the value of a local
        String source = oracle ? OracleInsertion.parseable(reply.replace(CYCLE_ASSERTION, PREFIX_MASK)) : reply;
        var method = StaticJavaParser.parseMethodDeclaration(source);
        String addition = addedAtMask(withoutComments(input), lines(method.toString(WITHOUT_COMMENTS)));
        BlockStmt body = method.getBody().orElseThrow(() -> new IllegalArgumentException("Expected a method body"));
        if (oracle && !addition.equals(OracleInsertion.position(body).toString(WITHOUT_COMMENTS))) {
            throw new IllegalArgumentException("Request an assertion at the mask in a separate reply");
        }
        boolean attachedElse = ELSE.matcher(addition).find();
        if (!oracle) checkAddition(addition, attachedElse, singleLine);
        // Nothing added and no oracle: the reply only removed the mask (comments dropped or added do not count)
        return new Edit(body, oracle, attachedElse, !oracle && addition.isEmpty());
    }

    /**
     * The input of a step printed without its comments, the mask kept: a reply that drops a comment of the test (a
     * {@code // given}) still keeps the existing method. The mask is parsed as the cursor statement it was printed from.
     */
    private static String withoutComments(String input) {
        var method = StaticJavaParser.parseMethodDeclaration(input.replace(CYCLE_MASK, CURSOR));
        return lines(method.toString(WITHOUT_COMMENTS)).replace(CURSOR, CYCLE_MASK);
    }

    private static String addedAtMask(String input, String canonical) {
        int mask = input.indexOf(CYCLE_MASK);
        String before = input.substring(0, mask).stripTrailing();
        String after = input.substring(mask + CYCLE_MASK.length()).stripLeading();
        if (!canonical.startsWith(before) || !canonical.endsWith(after)
                || canonical.length() < before.length() + after.length()) {
            throw new IllegalArgumentException("Keep the existing method and edit only at the mask");
        }
        return canonical.substring(before.length(), canonical.length() - after.length()).strip();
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
     * The block that the mask would leave empty when the reply only removes it: an if, else, loop, try or finally
     * still without statements. Leaving it is rejected while the mask can still fill it.
     */
    public static Optional<String> leftEmptyBlock(BlockStmt body, int cursor) {
        Slot slot = slots(body).get(cursor);
        return slot.block() instanceof BlockStmt block && mustHaveContent(block)
                ? Optional.of(describe(block)) : Optional.empty();
    }

    /**
     * The first block of an if, else, loop, try or finally that is still empty, outside the assertions: a test is not
     * complete with one. An empty catch is a usual way to expect an exception, and stays allowed.
     */
    public static Optional<String> emptyBlock(BlockStmt body) {
        return body.findFirst(BlockStmt.class, OracleCycleCursor::mustHaveContent).map(OracleCycleCursor::describe);
    }

    private static boolean mustHaveContent(BlockStmt block) {
        return block.getStatements().isEmpty()
                && block.getParentNode().filter(parent -> parent instanceof IfStmt || parent instanceof ForStmt
                        || parent instanceof ForEachStmt || parent instanceof WhileStmt
                        || parent instanceof DoStmt || parent instanceof TryStmt).isPresent()
                && block.findAncestor(Statement.class, JavaParserUtils::isAssertionStatement).isEmpty();
    }

    private static String describe(BlockStmt block) {
        Node parent = block.getParentNode().orElseThrow();
        if (parent instanceof IfStmt conditional && conditional.getThenStmt() != block) {
            return "the else of if (" + conditional.getCondition() + ")";
        }
        if (parent instanceof TryStmt statement && statement.getTryBlock() != block) return "a finally";
        return parent.toString().lines().findFirst().orElse("").replaceAll("\\s*\\{$", "");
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

    /**
     * A reply read at the mask. {@code maskRemoved}: the reply added no code and requested no oracle, it only removed
     * the mask (the body may still differ from the previous one in its comments).
     */
    public record Edit(BlockStmt body, boolean oracle, boolean attachedElse, boolean maskRemoved) {}
}
