package star.tracto.preprocessing.utils;

import star.tracto.data.records.SelectionConfig;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.comments.Comment;
import com.github.javaparser.ast.expr.ArrayAccessExpr;
import com.github.javaparser.ast.expr.ArrayCreationExpr;
import com.github.javaparser.ast.expr.ArrayInitializerExpr;
import com.github.javaparser.ast.expr.BinaryExpr;
import com.github.javaparser.ast.expr.BooleanLiteralExpr;
import com.github.javaparser.ast.expr.CastExpr;
import com.github.javaparser.ast.expr.CharLiteralExpr;
import com.github.javaparser.ast.expr.ClassExpr;
import com.github.javaparser.ast.expr.ConditionalExpr;
import com.github.javaparser.ast.expr.DoubleLiteralExpr;
import com.github.javaparser.ast.expr.EnclosedExpr;
import com.github.javaparser.ast.expr.Expression;
import com.github.javaparser.ast.expr.FieldAccessExpr;
import com.github.javaparser.ast.expr.InstanceOfExpr;
import com.github.javaparser.ast.expr.IntegerLiteralExpr;
import com.github.javaparser.ast.expr.LambdaExpr;
import com.github.javaparser.ast.expr.LongLiteralExpr;
import com.github.javaparser.ast.expr.MethodCallExpr;
import com.github.javaparser.ast.expr.MethodReferenceExpr;
import com.github.javaparser.ast.expr.NameExpr;
import com.github.javaparser.ast.expr.NullLiteralExpr;
import com.github.javaparser.ast.expr.ObjectCreationExpr;
import com.github.javaparser.ast.expr.StringLiteralExpr;
import com.github.javaparser.ast.expr.TextBlockLiteralExpr;
import com.github.javaparser.ast.expr.ThisExpr;
import com.github.javaparser.ast.expr.UnaryExpr;
import com.github.javaparser.ast.stmt.AssertStmt;
import com.github.javaparser.ast.stmt.Statement;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * The group and the variant of an assertion (rules {@value #RULES}). Both are read from the syntax tree of the
 * assertion only: no symbol resolution, no comments.
 *
 * <p>The group is the name of the assertion method (without its scope) followed by the kind of each argument, for
 * example {@code assertEquals(<number>, <obj>.<call>)}; a Java {@code assert c : m;} statement gives
 * {@code assert <kind of c> : <kind of m>}. A cast and a pair of parentheses are looked through. What is inside an
 * argument is not looked at, except for the length of a chain of method calls (up to three calls, then an ellipsis).
 *
 * <p>The variant is the assertion printed on one line with every literal (class literals too) replaced by its kind and
 * every name replaced by {@code <name>}; method names, constructor types and operators stay.
 */
public final class AssertionKinds {

    /** The name of the rules, written in the configuration, the statistics and the manifest. */
    static final String RULES = SelectionConfig.RULES;

    private static final int MAX_CHAIN = 3;

    private AssertionKinds() {
        throw new UnsupportedOperationException("This class cannot be instantiated.");
    }

    /**
     * The group of an assertion.
     *
     * @param assertion an expression statement whose expression is the call of the assertion, or an assert statement
     * @return the group
     */
    static String group(Statement assertion) {
        if (assertion instanceof AssertStmt assertStmt) {
            String group = "assert " + kind(assertStmt.getCheck());
            return assertStmt.getMessage().map(message -> group + " : " + kind(message)).orElse(group);
        }
        if (assertion.isExpressionStmt() && assertion.asExpressionStmt().getExpression().isMethodCallExpr()) {
            MethodCallExpr call = assertion.asExpressionStmt().getExpression().asMethodCallExpr();
            List<String> kinds = new ArrayList<>();
            call.getArguments().forEach(argument -> kinds.add(kind(argument)));
            return call.getNameAsString() + "(" + String.join(", ", kinds) + ")";
        }
        return "<other>";
    }

    /**
     * The variant of an assertion.
     *
     * @param assertion an expression statement whose expression is the call of the assertion, or an assert statement
     * @return the assertion on one line, without the final semicolon, with literals and names replaced by their kind
     */
    static String variant(Statement assertion) {
        Statement copy = assertion.clone();
        copy.getAllContainedComments().forEach(Comment::remove);
        copy.removeComment();
        abstractChildren(copy);
        String text = copy.toString().replaceAll("\\s+", " ").trim();
        return text.endsWith(";") ? text.substring(0, text.length() - 1) : text;
    }

    private static void abstractChildren(Node node) {
        for (Node child : new ArrayList<>(node.getChildNodes())) {
            Optional<String> placeholder = placeholder(child);
            if (placeholder.isPresent()) {
                child.replace(new NameExpr(placeholder.get()));
            } else {
                abstractChildren(child);
            }
        }
    }

    /** The replacement of a literal or of a name in the variant, or empty if the node stays. */
    private static Optional<String> placeholder(Node node) {
        if (node instanceof StringLiteralExpr || node instanceof TextBlockLiteralExpr) {
            return Optional.of("<string>");
        }
        if (isNumber(node)) {
            return Optional.of("<number>");
        }
        if (node instanceof CharLiteralExpr) {
            return Optional.of("<char>");
        }
        if (node instanceof BooleanLiteralExpr) {
            return Optional.of("<boolean>");
        }
        if (node instanceof ClassExpr) {
            return Optional.of("<classLiteral>");
        }
        if (isName(node)) {
            return Optional.of("<name>");
        }
        return Optional.empty();
    }

    private static boolean isNumber(Node node) {
        return node instanceof IntegerLiteralExpr || node instanceof LongLiteralExpr || node instanceof DoubleLiteralExpr;
    }

    /** A name, {@code this}, or a field access made only of names. */
    private static boolean isName(Node node) {
        if (node instanceof NameExpr || node instanceof ThisExpr) {
            return true;
        }
        return node instanceof FieldAccessExpr field && isName(field.getScope());
    }

    private static String kind(Expression argument) {
        Expression expression = argument;
        while (expression instanceof EnclosedExpr || expression instanceof CastExpr) {
            expression = expression instanceof EnclosedExpr enclosed ? enclosed.getInner() : ((CastExpr) expression).getExpression();
        }
        if (expression instanceof StringLiteralExpr || expression instanceof TextBlockLiteralExpr) {
            return "<string>";
        }
        if (isNumber(expression)) {
            return "<number>";
        }
        if (expression instanceof UnaryExpr unary) {
            return switch (unary.getOperator()) {
                case LOGICAL_COMPLEMENT -> "<not>";
                case PLUS, MINUS -> isNumber(unary.getExpression()) ? "<number>" : "<arithmetic>";
                default -> "<arithmetic>";
            };
        }
        if (expression instanceof CharLiteralExpr) {
            return "<char>";
        }
        if (expression instanceof BooleanLiteralExpr) {
            return "<boolean>";
        }
        if (expression instanceof NullLiteralExpr) {
            return "null";
        }
        if (expression instanceof NameExpr || expression instanceof ThisExpr || expression instanceof FieldAccessExpr) {
            return "<name>";
        }
        if (expression instanceof MethodCallExpr call) {
            return chain(call);
        }
        if (expression instanceof ObjectCreationExpr) {
            return "<new>";
        }
        if (expression instanceof ArrayCreationExpr || expression instanceof ArrayInitializerExpr) {
            return "<newArray>";
        }
        if (expression instanceof LambdaExpr) {
            return "<lambda>";
        }
        if (expression instanceof MethodReferenceExpr) {
            return "<methodRef>";
        }
        if (expression instanceof ClassExpr) {
            return "<classLiteral>";
        }
        if (expression instanceof BinaryExpr binary) {
            return binaryKind(binary);
        }
        if (expression instanceof InstanceOfExpr) {
            return "<instanceof>";
        }
        if (expression instanceof ConditionalExpr) {
            return "<conditional>";
        }
        if (expression instanceof ArrayAccessExpr) {
            return "<arrayElement>";
        }
        return "<other>";
    }

    private static String binaryKind(BinaryExpr binary) {
        return switch (binary.getOperator()) {
            case EQUALS, NOT_EQUALS, LESS, GREATER, LESS_EQUALS, GREATER_EQUALS -> "<comparison>";
            case AND, OR -> "<logical>";
            case PLUS -> hasStringOperand(binary) ? "<concatenation>" : "<arithmetic>";
            default -> "<arithmetic>";
        };
    }

    /** Whether a string literal is among the operands of a chain of {@code +}. */
    private static boolean hasStringOperand(Expression expression) {
        if (expression instanceof EnclosedExpr enclosed) {
            return hasStringOperand(enclosed.getInner());
        }
        if (expression instanceof BinaryExpr binary && binary.getOperator() == BinaryExpr.Operator.PLUS) {
            return hasStringOperand(binary.getLeft()) || hasStringOperand(binary.getRight());
        }
        return expression instanceof StringLiteralExpr || expression instanceof TextBlockLiteralExpr;
    }

    /** The kind of a method call: its length is the number of calls along the scope, at most three, then an ellipsis. */
    private static String chain(MethodCallExpr call) {
        int calls = 1;
        Expression scope = call.getScope().orElse(null);
        boolean scoped = scope != null;
        while (scope instanceof MethodCallExpr inner) {
            calls++;
            scope = inner.getScope().orElse(null);
        }
        if (!scoped) {
            return "<call>";
        }
        StringBuilder kind = new StringBuilder("<obj>");
        kind.append(".<call>".repeat(Math.min(calls, MAX_CHAIN)));
        if (calls > MAX_CHAIN) {
            kind.append('…');
        }
        return kind.toString();
    }
}
