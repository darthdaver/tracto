package star.tracto.lsp.antlr4;

import com.github.javaparser.ast.body.TypeDeclaration;
import com.vmware.antlr4c3.CodeCompletionCore;
import org.antlr.v4.runtime.*;
import org.javatuples.Pair;
import star.tracto.data.enums.*;
import star.tracto.lsp.antlr4.antlr4Class.JavaLexer;
import star.tracto.lsp.antlr4.antlr4Class.JavaParser;
import star.tracto.lsp.antlr4.antlr4Class.JavaParserListener;
import star.tracto.lsp.antlr4.antlr4Class.JavaParserBaseListener;
import star.tracto.preprocessing.utils.TokensUtils;


import javax.swing.text.html.Option;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.*;
import java.util.stream.Collectors;

public class Antlr4Utils {

    /**
     * The contextual keywords that are keywords only in a module declaration ({@code to}, {@code with}, ...) or in a
     * declaration ({@code record}, {@code sealed}, {@code permits}) or a switch block ({@code yield}): in an assertion
     * (an expression) they can only be identifiers, the names of variables or members ({@code to.mkdirs()}, Step 44).
     * Not {@code var}: the type of the parameter of a lambda ({@code (var x) -> ...}).
     */
    private static final java.util.Set<AntlrToken> CONTEXTUAL_KEYWORDS = java.util.EnumSet.of(
            AntlrToken.MODULE, AntlrToken.OPEN, AntlrToken.REQUIRES, AntlrToken.EXPORTS, AntlrToken.OPENS, AntlrToken.TO,
            AntlrToken.USES, AntlrToken.PROVIDES, AntlrToken.WITH, AntlrToken.TRANSITIVE, AntlrToken.RECORD,
            AntlrToken.SEALED, AntlrToken.PERMITS, AntlrToken.YIELD);

    public static AntlrToken getAntlrToken(String token) {
        CharStream input = CharStreams.fromString(token);

        JavaLexer lexer = new JavaLexer(input);
        CommonTokenStream tokenStream = new CommonTokenStream(lexer);
        JavaParser parser = new JavaParser(tokenStream);
        String tokenSymbolName = parser.getVocabulary().getSymbolicName(parser.getCurrentToken().getType());

        try {
            AntlrToken antlrToken = AntlrToken.valueOf(tokenSymbolName);
            return CONTEXTUAL_KEYWORDS.contains(antlrToken) ? AntlrToken.IDENTIFIER : antlrToken;
        } catch (IllegalArgumentException e) {
            // Not a JUnit assertion
            if (Arrays.stream(JUnitAssertionType.values()).anyMatch(assertionType -> assertionType.name().equals(tokenSymbolName))) {
                return AntlrToken.IDENTIFIER;
            } else {
                throw new IllegalArgumentException("No enum constant for symbol: " + tokenSymbolName);
            }
        }
    }

    /**
     * The longest chain of {@code +} given to the grammar: a longer one is cut to its last operands
     * ({@link #reduceConcatenations}).
     */
    static final int MAX_CONCATENATION_OPERANDS = 8;

    /** The tokens that an operand of a chain of {@code +} is made of, outside its parentheses and brackets. */
    private static final java.util.Set<Integer> OPERAND_TOKENS = java.util.Set.of(
            JavaLexer.IDENTIFIER, JavaLexer.DOT, JavaLexer.THIS, JavaLexer.SUPER, JavaLexer.NEW, JavaLexer.CLASS,
            JavaLexer.STRING_LITERAL, JavaLexer.TEXT_BLOCK, JavaLexer.CHAR_LITERAL, JavaLexer.DECIMAL_LITERAL,
            JavaLexer.HEX_LITERAL, JavaLexer.OCT_LITERAL, JavaLexer.BINARY_LITERAL, JavaLexer.FLOAT_LITERAL,
            JavaLexer.HEX_FLOAT_LITERAL, JavaLexer.BOOL_LITERAL, JavaLexer.NULL_LITERAL);

    /** A chain of {@code +} being read: where it starts, where its operators are, and whether it can be cut. */
    private static final class Chain {
        final int start;
        final List<Integer> operators = new ArrayList<>();
        boolean operandsOnly = true;
        boolean emptyOperand = false;
        boolean operandStarted = false;

        Chain(int start) {
            this.start = start;
        }
    }

    /**
     * Cuts every chain of {@code +} longer than {@link #MAX_CONCATENATION_OPERANDS} operands to its last operands.
     * <p>
     * The time the grammar takes to collect the candidates after a partial oracle doubles with every operand of a chain
     * of {@code +} anywhere in it (a JSON document written as a concatenation of dozens of literals took minutes per
     * token, then the limit on the clock dropped the oracle), while the candidates do not depend on the length of the
     * chain: the tokens that may follow {@code a + b + c} are those that may follow {@code b + c}. A chain is a sequence
     * of operands separated by {@code +} within one pair of parentheses or brackets, between two commas; its operands
     * are names, literals, member accesses, calls, array accesses and casts. A chain with anything else at its level
     * (another operator, a lambda, a conditional, a unary sign) is kept as it is.
     *
     * @param snippet a partial oracle
     * @return the partial oracle with its long chains cut
     */
    static String reduceConcatenations(String snippet) {
        List<Token> tokens = new ArrayList<>();
        JavaLexer lexer = new JavaLexer(CharStreams.fromString(snippet));
        lexer.removeErrorListeners();
        Token next;
        while ((next = lexer.nextToken()).getType() != Token.EOF) {
            if (next.getChannel() == Token.DEFAULT_CHANNEL) {
                tokens.add(next);
            }
        }
        // The character ranges to remove: [from, to)
        List<int[]> cuts = new ArrayList<>();
        java.util.Deque<Chain> open = new java.util.ArrayDeque<>();
        Chain chain = new Chain(0);
        for (int i = 0; i < tokens.size(); i++) {
            int type = tokens.get(i).getType();
            if (type == JavaLexer.LPAREN || type == JavaLexer.LBRACK || type == JavaLexer.LBRACE) {
                // What is within the parentheses belongs to the operand; its own chains are read on their own
                chain.operandStarted = true;
                open.push(chain);
                chain = new Chain(i + 1);
            } else if (type == JavaLexer.RPAREN || type == JavaLexer.RBRACK || type == JavaLexer.RBRACE) {
                cut(chain, i, tokens, cuts);
                chain = open.isEmpty() ? new Chain(i + 1) : open.pop();
            } else if (type == JavaLexer.COMMA || type == JavaLexer.SEMI) {
                cut(chain, i, tokens, cuts);
                chain = new Chain(i + 1);
            } else if (type == JavaLexer.ADD) {
                if (!chain.operandStarted) {
                    chain.emptyOperand = true;
                }
                chain.operators.add(i);
                chain.operandStarted = false;
            } else {
                chain.operandStarted = true;
                if (!OPERAND_TOKENS.contains(type)) {
                    chain.operandsOnly = false;
                }
            }
        }
        // The chains still open at the end of the partial oracle, the innermost first
        cut(chain, tokens.size(), tokens, cuts);
        while (!open.isEmpty()) {
            cut(open.pop(), tokens.size(), tokens, cuts);
        }
        if (cuts.isEmpty()) {
            return snippet;
        }
        cuts.sort(java.util.Comparator.comparingInt(range -> range[0]));
        StringBuilder reduced = new StringBuilder();
        int position = 0;
        for (int[] range : cuts) {
            // A cut within an operand that an outer cut removes is already gone
            if (range[0] > position) {
                reduced.append(snippet, position, range[0]);
            }
            position = Math.max(position, range[1]);
        }
        return reduced.append(snippet, position, snippet.length()).toString();
    }

    /** Records the cut of a chain that ends before the token at the given index, if it is too long and can be cut. */
    private static void cut(Chain chain, int end, List<Token> tokens, List<int[]> cuts) {
        int operands = chain.operators.size() + 1;
        if (operands <= MAX_CONCATENATION_OPERANDS || !chain.operandsOnly || chain.emptyOperand || chain.start >= end) {
            return;
        }
        // The first operand kept starts after the operator before it
        int firstKept = chain.operators.get(operands - MAX_CONCATENATION_OPERANDS - 1) + 1;
        int from = tokens.get(chain.start).getStartIndex();
        int to = firstKept < tokens.size() ? tokens.get(firstKept).getStartIndex() : tokens.get(firstKept - 1).getStopIndex() + 1;
        cuts.add(new int[]{from, to});
    }

    /**
     * The Java tokens that may follow a partial oracle, by the grammar of its assertion. The long chains of {@code +}
     * of the partial oracle are cut first ({@link #reduceConcatenations}): the candidates are the same.
     */
    public static List<String> parseSnippet(JUnitAssertionType assertionType, String snippet, long timeoutSecs) throws Exception {
        return collectCandidates(assertionType, reduceConcatenations(snippet), timeoutSecs);
    }

    static List<String> collectCandidates(JUnitAssertionType assertionType, String snippet, long timeoutSecs) throws Exception {
        // Initialize lexer and parser
        CharStream input = CharStreams.fromString(snippet);
        JavaLexer lexer = new JavaLexer(input);
        CommonTokenStream tokenStream = new CommonTokenStream(lexer);
        JavaParser parser = new JavaParser(tokenStream);
        Optional<ParserRuleContext> ctx = Optional.empty();
        switch (assertionType) {
            case ASSERT_ALL:
                ctx = Optional.of(parser.assertAllMethodCall());
                break;
            case ASSERT_ARRAY_EQUALS:
                ctx = Optional.of(parser.assertArrayEqualsMethodCall());
                break;
            case ASSERT_EQUALS:
                ctx = Optional.of(parser.assertEqualsMethodCall());
                break;
            case ASSERT_DOES_NOT_THROW:
                ctx = Optional.of(parser.assertDoesNotThrowMethodCall());
                break;
            case ASSERT_FALSE:
                ctx = Optional.of(parser.assertFalseMethodCall());
                break;
            case ASSERT_INSTANCE_OF:
                ctx = Optional.of(parser.assertInstanceOfMethodCall());
                break;
            case ASSERT_ITERABLE_EQUALS:
                ctx = Optional.of(parser.assertIterableEqualsMethodCall());
                break;
            case ASSERT_LINES_MATCH:
                ctx = Optional.of(parser.assertLinesMatchMethodCall());
                break;
            case ASSERT_NOT_EQUALS:
                ctx = Optional.of(parser.assertNotEqualsMethodCall());
                break;
            case ASSERT_NOT_NULL:
                ctx = Optional.of(parser.assertNotNullMethodCall());
                break;
            case ASSERT_NOT_SAME:
                ctx = Optional.of(parser.assertNotSameMethodCall());
                break;
            case ASSERT_NULL:
                ctx = Optional.of(parser.assertNullMethodCall());
                break;
            case ASSERT_SAME:
                ctx = Optional.of(parser.assertSameMethodCall());
                break;
            case ASSERT_THAT:
                ctx = Optional.of(parser.assertThatMethodCall());
                break;
            case ASSERT_THROWS:
                ctx = Optional.of(parser.assertThrowsMethodCall());
                break;
            case ASSERT_THROWS_EXACTLY:
                ctx = Optional.of(parser.assertThrowsExactlyMethodCall());
                break;
            case ASSERT_TIMEOUT:
                ctx = Optional.of(parser.assertTimeoutMethodCall());
                break;
            case ASSERT_TIMEOUT_PREEMPTIVELY:
                ctx = Optional.of(parser.assertTimeoutPreemptivelyMethodCall());
                break;
            case ASSERT_TRUE:
                ctx = Optional.of(parser.assertTrueMethodCall());
                break;
            case FAIL:
                ctx = Optional.of(parser.failMethodCall());
                break;
        }
        if (ctx.isPresent()) {
            final ParserRuleContext ctxValue = ctx.get();
            CodeCompletionCore core = new CodeCompletionCore(parser, null, null);
            int caretTokenIndex = tokenStream.size() - 1;
            // Use ExecutorService to enforce timeout
            ExecutorService executor = Executors.newSingleThreadExecutor();
            Future<CodeCompletionCore.CandidatesCollection> future = executor.submit(() -> core.collectCandidates(caretTokenIndex, ctxValue));
            try {
                // Wait for the result with a timeout
                CodeCompletionCore.CandidatesCollection candidates = future.get(timeoutSecs, TimeUnit.SECONDS);
                if (candidates.tokens == null || candidates.tokens.isEmpty()) {
                    return new ArrayList<>();
                }
                // Process and return candidates
                return candidates.tokens.keySet().stream()
                        .filter(tokenType -> tokenType != Token.EOF)
                        .map(tokenType -> parser.getVocabulary().getDisplayName(tokenType).replace("'", ""))
                        .filter(name -> !name.isEmpty() && !name.equals("<EOF>"))
                        .flatMap(t -> AntlrTokenMapper.getValuesByName(t).stream())
                        .collect(Collectors.toCollection(ArrayList::new));
            } catch (TimeoutException e) {
                future.cancel(true); // Cancel the task
                throw new TimeoutException("Candidate collection timed out");
            } finally {
                executor.shutdownNow(); // Clean up the executor
            }
        }
        throw new IllegalArgumentException("Unsupported assertion type: " + assertionType);
    }


    /**
     * Returns a list of next possible tokens for a given snippet.
     *
     * @param snippet The Java snippet to analyze.
     * @return A list of next possible tokens.
     */
    public static List<String> getNextPossibleTokens(String snippet) {
        CharStream charStream = CharStreams.fromString(snippet);

        // Initialize lexer and parser
        JavaLexer lexer = new JavaLexer(charStream);
        CommonTokenStream tokenStream = new CommonTokenStream(lexer);
        JavaParser parser = new JavaParser(tokenStream);

        // Add custom error listener
        SyntaxErrorListener errorListener = new SyntaxErrorListener();
        parser.removeErrorListeners(); // Remove default error listeners
        parser.addErrorListener(errorListener);

        try {
            parser.methodCall(); // Call the entry rule
        } catch (Exception e) {
            // Ignore exceptions as they are handled by the listener
        }

        return errorListener.getNextTokens().stream()
                .flatMap(t -> AntlrTokenMapper.getValuesByName(t).stream())
                .collect(Collectors.toCollection(ArrayList::new));
    }

    /**
     * Tokenizes a Java snippet and returns a list of tokens.
     * <p>
     * Only the tokens of the language are returned: the whitespace and the comments (the hidden channel of the lexer)
     * are skipped. A target printed on several lines (a block lambda) has line breaks and indentation, and a target
     * can keep a comment: none of them is a token the model generates (Step 29).
     *
     * @param snippet The Java code snippet to tokenize.
     * @return A list of token strings.
     */
    public static List<String> tokenizeSnippet(String snippet) {
        List<String> tokens = new ArrayList<>();

        // Create a CharStream from the snippet
        CharStream charStream = CharStreams.fromString(snippet);

        // Initialize the Java lexer
        JavaLexer lexer = new JavaLexer(charStream);

        // Tokenize the snippet
        Token token;
        while ((token = lexer.nextToken()).getType() != Token.EOF) {
            if (token.getChannel() == Token.DEFAULT_CHANNEL) {
                tokens.add(token.getText());
            }
        }

        return tokens;
    }

    /** Restituisce i candidati sintattici per il corpo di un test-prefix. */
    public static List<String> parseTestPrefix(String snippet) {
        return PrefixSyntax.candidates(snippet);
    }

    /**
     * Given a literal token type, return its corresponding Java type.
     */
    public static String getLiteralType(String literalTokenType) {
        switch (literalTokenType) {
            case "DECIMAL_LITERAL":
            case "HEX_LITERAL":
            case "OCT_LITERAL":
            case "BINARY_LITERAL":
                return "int";
            case "FLOAT_LITERAL":
            case "HEX_FLOAT_LITERAL":
                return "float";
            case "BOOL_LITERAL":
                return "boolean";
            case "CHAR_LITERAL":
                return "char";
            case "STRING_LITERAL":
                return "String";
            default:
                return "Object";
        }
    }

}
