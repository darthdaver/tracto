package star.tracto.preprocessing.utils;

import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.Modifier;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.body.CallableDeclaration;
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration;
import com.github.javaparser.ast.body.FieldDeclaration;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.body.TypeDeclaration;
import com.github.javaparser.ast.body.VariableDeclarator;
import com.github.javaparser.ast.expr.MethodCallExpr;
import com.github.javaparser.ast.nodeTypes.NodeWithModifiers;
import com.github.javaparser.ast.stmt.AssertStmt;
import com.github.javaparser.resolution.MethodUsage;
import com.github.javaparser.ast.AccessSpecifier;
import com.github.javaparser.resolution.declarations.ResolvedMethodLikeDeclaration;
import com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration;
import com.github.javaparser.resolution.types.ResolvedReferenceType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import star.tracto.data.enums.JUnitAssertionType;
import star.tracto.data.enums.NamingConvention;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The members visible within a test class (Step 22): its fields and methods, whatever their access modifier, and the
 * members it inherits from its superclasses and interfaces, following the access rules of Java (the private members of
 * an ancestor are not inherited, its package-private members only within the same package). Also which methods of the
 * test class of a datapoint are its test methods ({@link #isTestMethodOfTestClass}, design item 15) and which records of
 * its methods the datasets write without body ({@link #bodyIsHidden}, {@link #isOfTestClass}, design item 25).
 *
 * <p>The members of the ancestors are read from their declarations (the classes of the project and the JDK sources);
 * an ancestor that cannot be resolved (for example a class of a dependency missing from the classpath) is skipped,
 * with the ones above it.</p>
 */
final class TestClassScope {

    private static final Logger logger = LoggerFactory.getLogger(TestClassScope.class);

    /**
     * A method visible within the test class.
     *
     * @param name the name of the method
     * @param usage the method resolved, or empty if its signature cannot be resolved (for example a type of a dependency
     *              missing from the classpath): the method is still callable within the test class
     */
    record Method(String name, Optional<MethodUsage> usage) {}

    private TestClassScope() {
        throw new UnsupportedOperationException("This class cannot be instantiated.");
    }

    /**
     * The fields inherited by the test class from its ancestors, the closest ancestors first (the fields declared in
     * the test class itself are not included).
     *
     * @param testClass the test class
     * @return the variables of the fields of the ancestors visible within the test class
     */
    static List<VariableDeclarator> inheritedFields(TypeDeclaration<?> testClass) {
        List<VariableDeclarator> fields = new ArrayList<>();
        String testPackage = packageOf(testClass);
        for (TypeDeclaration<?> ancestor : ancestors(testClass).declared()) {
            boolean samePackage = packageOf(ancestor).equals(testPackage);
            for (FieldDeclaration field : ancestor.getFields()) {
                if (isInherited(field, ancestor, samePackage)) {
                    fields.addAll(field.getVariables());
                }
            }
        }
        return fields;
    }

    /**
     * The methods callable within the test class without a receiver, collected one by one: the methods declared in the
     * test class, then the ones inherited from its ancestors. The test methods are excluded (for the methods of the test
     * class, the test class of the datapoints: {@link #isTestMethodOfTestClass}). Used when the test class cannot be
     * resolved as a whole (the signature of one of its methods or of an inherited method cannot be resolved): one method
     * that cannot be resolved does not hide the others.
     *
     * @param testClass the test class
     * @param datapointMethod the method of the datapoint processed (rule (e) of {@link #isTestMethodOfTestClass}), or
     *                        empty
     * @return the methods callable within the test class
     */
    static List<Method> methodsOneByOne(TypeDeclaration<?> testClass, Optional<DatapointMethod> datapointMethod) {
        List<Method> methods = new ArrayList<>();
        addMethods(methods, testClass, true, true, datapointMethod);
        String testPackage = packageOf(testClass);
        Ancestors ancestors = ancestors(testClass);
        for (TypeDeclaration<?> ancestor : ancestors.declared()) {
            addMethods(methods, ancestor, false, packageOf(ancestor).equals(testPackage), Optional.empty());
        }
        // An ancestor without a declaration (a class of a library on the classpath) gives its methods and the inherited
        // ones (its ancestors are not visited)
        for (ResolvedReferenceTypeDeclaration ancestor : ancestors.withoutDeclaration()) {
            try {
                for (MethodUsage usage : TypeParameterValues.inFixedOrder(ancestor.getAllMethods())) {
                    if (usage.getDeclaration().accessSpecifier() != AccessSpecifier.PRIVATE) {
                        methods.add(new Method(usage.getName(), Optional.of(usage)));
                    }
                }
            } catch (Exception | StackOverflowError e) {
                logger.warn("Methods of {} not resolved - {}", ancestor.getQualifiedName(), e.getMessage());
            }
        }
        return methods;
    }

    /**
     * The annotations that make a method a test method of JUnit (Step 46): before, only {@code @Test} by its simple name,
     * so that the parameterized tests (jsoup {@code TokenQueueTest}), the repeated tests, the test factories and
     * templates, the theories of JUnit 4 and the qualified {@code @org.junit.Test} were offered as candidates.
     */
    private static final Set<String> TEST_ANNOTATIONS = Set.of("Test", "ParameterizedTest", "RepeatedTest", "TestFactory",
            "TestTemplate", "Theory");

    /** Whether a method is a test method (annotated with an annotation of {@link #TEST_ANNOTATIONS}, simple or qualified). */
    static boolean isTestMethod(MethodDeclaration method) {
        return method.getAnnotations().stream().anyMatch(annotation -> TEST_ANNOTATIONS.contains(annotation.getName().getIdentifier()));
    }

    /**
     * The method a datapoint is made from (rule (e) of {@link #isTestMethodOfTestClass}): the name and the parameter types
     * of its test prefix. For a split test the rule adds nothing (its copies have a split name, rule (c)); the datapoint
     * of a method the split leaves whole ({@link TestCaseSplitter.Treatment#LEFT_WHOLE}) is made from that method, which
     * the other tests of the class call as a helper.
     *
     * @param name the name of the method
     * @param signature the name and the parameter types, as JavaParser gives the signature of a method (without type
     *                  arguments, a varargs parameter as an array), every form of the test class in it written with the
     *                  original name of the class, so that the declaration of the method in any form of the class has the
     *                  same signature (a parameter of the class itself names the prefix class in the prefix class, the
     *                  original class in the original class)
     */
    record DatapointMethod(String name, String signature) {

        /** The method of the datapoint whose test prefix is the given method (declared in a form of the test class). */
        static DatapointMethod of(MethodDeclaration testPrefix) {
            return new DatapointMethod(testPrefix.getNameAsString(), signatureInAnyForm(testPrefix));
        }

        /** Whether a method declared in a form of the test class is the method of the datapoint. */
        boolean isDeclaredBy(MethodDeclaration method) {
            return method.getNameAsString().equals(name) && signatureInAnyForm(method).equals(signature);
        }

        private static final Pattern IDENTIFIER = Pattern.compile("\\p{javaJavaIdentifierStart}\\p{javaJavaIdentifierPart}*");

        /** The signature of a method, the forms of the class that declares it written with its original name. */
        private static String signatureInAnyForm(MethodDeclaration method) {
            String signature = method.getSignature().asString();
            Optional<String> declaringClass = declaringType(method).map(TypeDeclaration::getNameAsString);
            if (declaringClass.isEmpty()) {
                return signature;
            }
            Set<String> forms = OwnTestClass.forms(declaringClass.get());
            String original = OwnTestClass.original(declaringClass.get());
            return IDENTIFIER.matcher(signature).replaceAll(identifier -> Matcher.quoteReplacement(
                    forms.contains(identifier.group()) ? original : identifier.group()));
        }
    }

    /**
     * Whether a method declared in a form of the test class of a datapoint (its original class, its normalized, split or
     * prefix class) is one of its test methods, which the tokens stage never offers nor describes to the datapoint
     * (Step 56). Before, only {@link #isTestMethod}: the copies of a test case that overrides a test case of the
     * superclass with {@code @Override} only (no test annotation, the only mark the split keeps) were offered and
     * described with their bodies, and a later prefix holds the earlier targets. Any of:
     * <ol>
     *   <li>a test annotation ({@link #isTestMethod});</li>
     *   <li>a test case for the oracles stage ({@link TestUtils#isTestCase}: also {@code @Override} with a body and a
     *       name that holds {@code test} or an assertion, but never a method with one of the eight life-cycle
     *       annotations, {@code @BeforeEach}, {@code @AfterEach}, …, design item 28) that the split does not leave whole
     *       ({@link TestCaseSplitter#treatmentOf} is not {@link TestCaseSplitter.Treatment#LEFT_WHOLE}). A method left
     *       whole ({@code @Override} only, not {@code void} or with parameters) is a helper that the tests of the class
     *       call: before (Step 56 as first built), it was hidden from every datapoint of the class, and an oracle that
     *       calls it could not be written token by token;</li>
     *   <li>in the split or the prefix class, a split name ({@link TestCaseSplitter#isSplitName}): the prefix copy of an
     *       overriding test case may hold no assertion yet and have no {@code test} in its name;</li>
     *   <li>in the split or the prefix class, the stub the split leaves with the name of an overriding test case
     *       ({@code @Override}, body {@code System.out.println("Method Overriding!")}, {@code TestUtils.splitTest}): a
     *       method that is the stub by what it is ({@link TestCaseSplitter#isOverrideStub}: {@code @Override} and the
     *       one statement of the split as its body), or a method annotated with {@code @Override} whose name has split
     *       test cases in the class. Before fix wave 2, only the second: the split keeps the stub of a test case without
     *       split point, or with a selection that selects none of its split points, and makes no copy of it, so that stub
     *       was listed and described when its name holds no {@code test} (and only in the selected run, for a test case
     *       left out by the selection);</li>
     *   <li>the method the datapoint is made from ({@link DatapointMethod}): the datapoint of a method left whole never
     *       meets that method, whose body holds its target (before Step 56 it was shown with its whole body).</li>
     * </ol>
     * Rules (a) to (d) depend on the class only, rule (e) on the datapoint. Rules (b) to (e) concern the members of the
     * primary type of a form, the methods the oracles stage reads ({@link TestUtils#distributeMethods}) and the split
     * copies or leaves as stubs: a method of a type nested in the class, or of a local or anonymous class inside it, is
     * never split, and is a test method by its test annotation only (rule (a): a {@code @Test} of a {@code @Nested}
     * class); otherwise it is a helper of the class (controller's ruling A on Task 22).
     *
     * @param method a method declared in a form of the test class, or in a type inside one
     * @param datapointMethod the method of the datapoint, or empty for the test methods of the class alone (rules (a) to
     *                        (d))
     * @return whether it is a test method of the test class
     */
    static boolean isTestMethodOfTestClass(MethodDeclaration method, Optional<DatapointMethod> datapointMethod) {
        if (declaringType(method).filter(TypeDeclaration::isTopLevelType).isEmpty()) {
            return isTestMethod(method);
        }
        if (datapointMethod.isPresent() && datapointMethod.get().isDeclaredBy(method)) {
            return true;
        }
        if (isTestMethod(method)
                || (TestUtils.isTestCase(method) && TestCaseSplitter.treatmentOf(method) != TestCaseSplitter.Treatment.LEFT_WHOLE)) {
            return true;
        }
        Optional<TypeDeclaration<?>> type = declaringType(method);
        if (type.isEmpty() || !isSplitOrPrefixClassName(type.get().getNameAsString())) {
            return false;
        }
        String name = method.getNameAsString();
        return TestCaseSplitter.isSplitName(name) || TestCaseSplitter.isOverrideStub(method) || (TestCaseSplitter.isOverride(method)
                && type.get().getMethods().stream().anyMatch(other -> TestCaseSplitter.isSplitNameOf(other.getNameAsString(), name)));
    }

    /**
     * Whether a method or constructor holds an assertion (design item 25): a call whose name is the name of a JUnit
     * assertion ({@link JUnitAssertionType#isJUnitAssertion}, {@code fail} included) or an {@code assert} statement,
     * anywhere inside the declaration, in a lambda or an anonymous class included. A text in a comment or in a string is
     * not an assertion.
     *
     * @param callable a method or constructor
     * @return whether it holds an assertion
     */
    static boolean holdsAssertion(CallableDeclaration<?> callable) {
        return !callable.findAll(AssertStmt.class).isEmpty() || callable.findAll(MethodCallExpr.class).stream()
                .anyMatch(call -> JUnitAssertionType.isJUnitAssertion(call.getNameAsString()));
    }

    /**
     * Whether the datasets write the record of a method or constructor of the test class of a datapoint without its body
     * and without its Javadoc (design item 25): a test method of the class ({@link #isTestMethodOfTestClass} without a
     * datapoint: its test cases, their split copies and the stub the split leaves in a split or prefix class; in a type
     * nested in the class, an annotated test method), or a method or constructor that holds an assertion
     * ({@link #holdsAssertion}: a helper, a set-up method, a test whose test annotation is commented out, a hook left
     * whole). The caller decides that the callable is declared in the test class or in a type nested in it
     * ({@link #isOfTestClass}); the predicate does not look at the class.
     *
     * @param callableOfTheTestClass a method or constructor declared in a form of the test class, or in a type nested in
     *                               it
     * @return whether its body is hidden
     */
    static boolean bodyIsHidden(CallableDeclaration<?> callableOfTheTestClass) {
        if (callableOfTheTestClass instanceof MethodDeclaration method && isTestMethodOfTestClass(method, Optional.empty())) {
            return true;
        }
        return holdsAssertion(callableOfTheTestClass);
    }

    /**
     * Whether a declaration belongs to the test class of a datapoint (design item 25): the outermost type declaration
     * that contains it is in the package of the test class and has the name of a form of the test class
     * ({@link OwnTestClass#forms}: the original, normalized, split or prefix class). So a member of the test class, of a
     * type nested in it at any depth, of an anonymous or local class declared inside it. A declaration outside a type
     * (the default constructor the module builds when the class declares none) belongs to no class.
     *
     * @param declaration   a declaration of a parsed file
     * @param testClassName the name of a form of the test class (for example the name of the split class)
     * @param testPackage   the package of the test class, {@code ""} for the default package
     * @return whether the declaration belongs to the test class
     */
    static boolean isOfTestClass(Node declaration, String testClassName, String testPackage) {
        return isOfTestClass(declaration, OwnTestClass.forms(testClassName), testPackage);
    }

    /**
     * Whether a declaration belongs to the test class of a datapoint ({@link #isOfTestClass(Node, String, String)}),
     * given the names of the forms of the test class ({@link OwnTestClass#forms}): for the tokens stage, which decides
     * it for many declarations of the datapoints of one test class, with the forms computed once.
     *
     * @param declaration    a declaration of a parsed file
     * @param testClassForms the names of the forms of the test class
     * @param testPackage    the package of the test class, {@code ""} for the default package
     * @return whether the declaration belongs to the test class
     */
    static boolean isOfTestClass(Node declaration, Set<String> testClassForms, String testPackage) {
        TypeDeclaration<?> outermost = null;
        for (Node current = declaration; current != null; current = current.getParentNode().orElse(null)) {
            if (current instanceof TypeDeclaration<?> type) {
                outermost = type;
            }
        }
        return outermost != null && testClassForms.contains(outermost.getNameAsString())
                && packageOf(outermost).equals(testPackage);
    }

    /**
     * Whether a declaration belongs to the test class of a datapoint ({@link #isOfTestClass(Node, String, String)}),
     * given by the declaration of a form of the test class: its name and its package (read as the other functions of
     * this class read it, {@code ""} for the default package).
     *
     * @param declaration a declaration of a parsed file
     * @param testClass   the declaration of a form of the test class (for example the split class)
     * @return whether the declaration belongs to the test class
     */
    static boolean isOfTestClass(Node declaration, TypeDeclaration<?> testClass) {
        return isOfTestClass(declaration, testClass.getNameAsString(), packageOf(testClass));
    }

    /**
     * The declaration of a resolved method or constructor in a parsed file, if it has one: none for a callable read from
     * a jar or by reflection, for the default constructor of a class, for the implicit accessor of a record (whose node
     * is the record). The records of the contextual information of a token step are built from it, and it decides
     * whether a callable is declared in the test class of a datapoint by its enclosing types (design items 15 and 25):
     * one function, so that the two never disagree.
     *
     * @param callable a resolved method or constructor
     * @return its declaration, if it has one in a parsed file
     */
    static Optional<CallableDeclaration<?>> declarationOf(ResolvedMethodLikeDeclaration callable) {
        return callable.toAst().filter(CallableDeclaration.class::isInstance).map(node -> (CallableDeclaration<?>) node);
    }

    /** The type that declares a method, if it is a member of a type declaration. */
    static Optional<TypeDeclaration<?>> declaringType(MethodDeclaration method) {
        return method.getParentNode()
                .filter(TypeDeclaration.class::isInstance)
                .map(parent -> (TypeDeclaration<?>) parent);
    }

    /** Whether a class name is the name of a split class or of a prefix class. */
    private static boolean isSplitOrPrefixClassName(String name) {
        return name.endsWith(NamingConvention.TEST_SPLIT_CLASS.getConventionName())
                || name.endsWith(NamingConvention.TEST_PREFIX_SPLIT_CLASS.getConventionName());
    }

    /**
     * Adds the methods of a type visible within the test class (all of them if the type is the test class itself), but
     * the test methods ({@link #isTestMethodOfTestClass} for the methods of the test class, with the method of the
     * datapoint, {@link #isTestMethod} for those of an ancestor).
     */
    private static void addMethods(List<Method> methods, TypeDeclaration<?> type, boolean testClass, boolean samePackage,
                                   Optional<DatapointMethod> datapointMethod) {
        for (MethodDeclaration method : type.getMethods()) {
            if (testClass ? isTestMethodOfTestClass(method, datapointMethod) : isTestMethod(method)) {
                continue;
            }
            if (!testClass && !isInherited(method, type, samePackage)) {
                continue;
            }
            Optional<MethodUsage> usage;
            try {
                usage = Optional.of(new MethodUsage(method.resolve()));
            } catch (Exception | StackOverflowError e) {
                logger.warn("Method {} of {} not resolved: offered without its signature - {}", method.getNameAsString(),
                        type.getNameAsString(), e.getMessage());
                usage = Optional.empty();
            }
            methods.add(new Method(method.getNameAsString(), usage));
        }
    }

    /**
     * Whether a member of an ancestor is inherited by the test class: not private, and package-private only within the
     * same package (the members of an interface are public unless declared private).
     */
    private static boolean isInherited(NodeWithModifiers<?> member, TypeDeclaration<?> ancestor, boolean samePackage) {
        if (member.hasModifier(Modifier.Keyword.PRIVATE)) {
            return false;
        }
        boolean isInterface = ancestor instanceof ClassOrInterfaceDeclaration declaration && declaration.isInterface();
        if (isInterface || member.hasModifier(Modifier.Keyword.PUBLIC) || member.hasModifier(Modifier.Keyword.PROTECTED)) {
            return true;
        }
        return samePackage;
    }

    /**
     * The ancestors of a type.
     *
     * @param declared the ancestors with a declaration (the classes of the project and of the JDK sources), the
     *                 closest first, each once (an interface implemented twice, {@code Object})
     * @param withoutDeclaration the ancestors resolved without a declaration (the classes of the libraries): their own
     *                           ancestors are not visited
     */
    private record Ancestors(List<TypeDeclaration<?>> declared, List<ResolvedReferenceTypeDeclaration> withoutDeclaration) {}

    /** The ancestors of a type; the ancestors that cannot be resolved are skipped with their own ancestors. */
    private static Ancestors ancestors(TypeDeclaration<?> type) {
        List<TypeDeclaration<?>> declared = new ArrayList<>();
        List<ResolvedReferenceTypeDeclaration> withoutDeclaration = new ArrayList<>();
        Set<Node> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        Set<String> visitedWithoutDeclaration = new HashSet<>();
        visited.add(type);
        List<TypeDeclaration<?>> toVisit = new ArrayList<>(List.of(type));
        for (int i = 0; i < toVisit.size(); i++) {
            for (ResolvedReferenceTypeDeclaration ancestor : directAncestors(toVisit.get(i))) {
                Optional<TypeDeclaration<?>> ast = ancestor.toAst()
                        .filter(TypeDeclaration.class::isInstance)
                        .map(node -> (TypeDeclaration<?>) node);
                if (ast.isPresent()) {
                    if (visited.add(ast.get())) {
                        declared.add(ast.get());
                        toVisit.add(ast.get());
                    }
                } else if (visitedWithoutDeclaration.add(ancestor.getQualifiedName())) {
                    withoutDeclaration.add(ancestor);
                }
            }
        }
        return new Ancestors(declared, withoutDeclaration);
    }

    private static List<ResolvedReferenceTypeDeclaration> directAncestors(TypeDeclaration<?> type) {
        List<ResolvedReferenceTypeDeclaration> ancestors = new ArrayList<>();
        try {
            // Accept an incomplete list: the ancestors that cannot be resolved are skipped
            for (ResolvedReferenceType ancestor : type.resolve().getAncestors(true)) {
                ancestor.getTypeDeclaration().ifPresent(ancestors::add);
            }
        } catch (Exception | StackOverflowError e) {
            logger.warn("Ancestors of {} not resolved - {}", type.getNameAsString(), e.getMessage());
        }
        return ancestors;
    }

    private static String packageOf(TypeDeclaration<?> type) {
        return type.findCompilationUnit()
                .flatMap(CompilationUnit::getPackageDeclaration)
                .map(p -> p.getNameAsString())
                .orElse("");
    }
}
