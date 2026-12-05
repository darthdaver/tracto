package star.tracto.preprocessing;

import static star.tracto.PrefixConstants.PREFIX_MASK;

import com.github.javaparser.StaticJavaParser;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.nodeTypes.NodeWithStatements;
import com.github.javaparser.ast.expr.MethodCallExpr;
import com.github.javaparser.ast.expr.VariableDeclarationExpr;
import com.github.javaparser.ast.stmt.BlockStmt;
import com.github.javaparser.ast.stmt.EmptyStmt;
import com.github.javaparser.ast.stmt.ExpressionStmt;
import com.github.javaparser.ast.stmt.SwitchEntry;
import star.tracto.preprocessing.components.Assignment;

import java.util.ArrayList;
import java.util.List;

/** Represents the active oracle placeholder as a statement for syntactic scope analysis. */
public final class OracleInsertion {
    private static final String NAME = "__tracto_oracle__";
    private static final String MARKER = NAME + "()";
    /** A printed marker statement, with the declaration that may receive its value, on its own line. */
    private static final java.util.regex.Pattern MARKER_STATEMENT = java.util.regex.Pattern.compile(
            "(?m)^([ \\t]*)[^\\n;{}]*?\\b" + NAME + "\\(\\);[ \\t]*$");

    private OracleInsertion() {}

    public static String parseable(String source) {
        int index = source.indexOf(PREFIX_MASK);
        if (index < 0 || source.indexOf(PREFIX_MASK, index + PREFIX_MASK.length()) >= 0 || source.contains(NAME)) {
            throw new IllegalArgumentException("Expected exactly one oracle placeholder");
        }
        String suffix = source.substring(index + PREFIX_MASK.length());
        return source.replace(PREFIX_MASK, suffix.stripLeading().startsWith(";") ? MARKER : MARKER + ";");
    }

    public static ExpressionStmt position(BlockStmt body) {
        List<MethodCallExpr> markers = body.findAll(MethodCallExpr.class,
                call -> call.getNameAsString().equals(NAME));
        if (markers.size() != 1) {
            throw new IllegalArgumentException("Expected exactly one oracle placeholder in the body");
        }
        MethodCallExpr marker = markers.getFirst();
        ExpressionStmt statement = marker.findAncestor(ExpressionStmt.class).orElseThrow(
                () -> new IllegalArgumentException("Oracle placeholder must be an assertion or a local initializer"));
        var expression = statement.getExpression();
        if (expression != marker && !(expression instanceof VariableDeclarationExpr declaration
                && declaration.getVariables().size() == 1
                && declaration.getVariable(0).getInitializer().orElse(null) == marker)) {
            throw new IllegalArgumentException("Oracle placeholder must be an assertion or a local initializer");
        }
        if (statement.getParentNode().filter(parent -> parent instanceof BlockStmt || parent instanceof SwitchEntry).isEmpty()) {
            throw new IllegalArgumentException("Oracle placeholder must be inside a block or switch entry");
        }
        return statement;
    }

    public static Assignment assignment(ExpressionStmt position) {
        var expression = position.getExpression();
        if (!(expression instanceof VariableDeclarationExpr declaration)) return null;
        var variable = declaration.getVariable(0);
        List<String> modifiers = new ArrayList<>();
        declaration.getAnnotations().forEach(annotation -> modifiers.add(annotation.toString()));
        declaration.getModifiers().forEach(modifier -> modifiers.add(modifier.getKeyword().asString()));
        return new Assignment(modifiers, variable.getType().toString(), variable.getNameAsString());
    }

    /**
     * Writes the placeholder as the oracles dataset does: the whole target statement, including the declaration of
     * a local receiving the assertion result, becomes the bare mask comment. The assignment travels separately.
     */
    public static String masked(String source) {
        return MARKER_STATEMENT.matcher(source).replaceAll("$1" + java.util.regex.Matcher.quoteReplacement(PREFIX_MASK));
    }

    /**
     * The body shown to the oracle model: as in the dataset ({@code keep-statements-after-last-assertion: false}),
     * the statements after the placeholder are removed from each enclosing statement list.
     */
    public static BlockStmt promptBody(BlockStmt body) {
        BlockStmt copy = body.clone();
        Node current = position(copy);
        while (current != copy) {
            Node parent = current.getParentNode().orElseThrow();
            if (parent instanceof NodeWithStatements<?> container) {
                var statements = container.getStatements();
                for (int index = 0; index < statements.size(); index++) {
                    if (statements.get(index) == current) {
                        while (statements.size() > index + 1) statements.remove(index + 1);
                        break;
                    }
                }
            }
            current = parent;
        }
        return copy;
    }

    public static void insert(ExpressionStmt position, String oracle) {
        if (!position.replace(StaticJavaParser.parseStatement(oracle))) {
            throw new IllegalStateException("Could not insert the generated oracle");
        }
    }

    static BlockStmt withoutOracle(BlockStmt proposed) {
        BlockStmt body = proposed.clone();
        ExpressionStmt placeholder = position(body);
        if (placeholder.getExpression() instanceof VariableDeclarationExpr declaration) {
            var variable = declaration.getVariable(0);
            var type = variable.getType();
            if (type.isVarType()) {
                throw new IllegalArgumentException("Use an explicit type for a local receiving the oracle result");
            }
            String value = !type.isPrimitiveType() ? "null" : type.asString().equals("boolean") ? "false" : "0";
            variable.setInitializer(StaticJavaParser.parseExpression(value));
        } else {
            placeholder.replace(new EmptyStmt());
        }
        return body;
    }

    public static String contents(BlockStmt body) {
        String source = body.toString();
        return source.substring(1, source.length() - 1).strip();
    }
}
