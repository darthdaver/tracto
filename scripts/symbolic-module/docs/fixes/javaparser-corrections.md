# The two corrected JavaParser classes (part 3 of the second run)

2026-12-17. Design: `docs/superpowers/specs/2026-12-14-javaparser-corrections-design.md`. This note says what the
module carries, how the copies are kept honest, and holds the two texts written for the JavaParser project. **The
texts are not posted by anything in this repository: whether, where and from which account they are posted is the
author's decision.**

## What the module carries

JavaParser 3.28.2 is the newest release. Two of its defects reach the datasets; neither is corrected upstream. The
module holds a copy of each class, taken from the released sources, under the same package and name, with the
correction:

| Class | Defect | Effect on the datasets | Correction |
|---|---|---|---|
| `com.github.javaparser.resolution.types.ResolvedReferenceType` | `compareConsideringVariableTypeParameters` and `compareConsideringTypeParameters` call each other without end for a type variable whose bound has the erasure of the type compared (upstream issue 3433, open since 2021) | a `StackOverflowError` while a call is resolved: the oracles of the test case are lost (3 in apache/druid; 5 test cases of membrane/api-gateway and 1 of vespa-engine/vespa in full runs; before the module caught the error, the whole project stopped) | the comparison of a type with a bound that is already in progress on the thread answers "no" instead of starting again (about 25 lines) |
| `com.github.javaparser.resolution.logic.FunctionalInterfaceLogic` | `getFunctionalMethod` puts the abstract methods in a hash set of objects without `hashCode`, takes the first and compares it with the others: the answer, or an exception from a case that is not implemented, depends on the order of the set | an oracle is generated in one run and lost in another | the methods are compared in a fixed order; every method is tried as the candidate; among several that qualify, the one declared nearest to the interface is returned |

The module's own form of the first correction keeps the comparisons in progress in a chain (each entry links to the
one before it) instead of the list shown in Text 1, so that leaving a comparison only assigns the previous entry back
and cannot fail, not even when the stack overflows again at that moment (design item A5).

How the copies are kept honest:

- Each copy is the 3.28.2 source with a line under the licence header and blocks that start with `// TRACTO:`; a
  diff against the released source shows nothing else.
- `JavaParserVersionTest` fails when the JavaParser version of the module is no longer 3.28.2: the copies must then
  be made again from the new sources, or removed if the defect is corrected upstream.
- The assembled jar must hold the module's classes, not JavaParser's. Maven's built-in `jar-with-dependencies`
  kept JavaParser's (found on 2026-12-17 by the check below, while the tests, which run on `target/classes`, were
  green). The module's own descriptor, `src/assembly/jar-with-dependencies.xml`, puts the module's classes first
  and leaves the two original class files out. `tools/gen/jar_copies_check.py <jar>` checks every build that is
  used for a run.
- Tests: `RecursiveBoundResolutionTest` (the shapes of the recursion, with the method `javac` chooses, and the case
  the method was written for), `FunctionalMethodTest` (one answer for every order of the methods; the answers of
  3.28.2 on the 272 public interfaces of `java.base`; the choice among several qualifying methods; the known
  limits).

Known limits of the second correction (each pinned by a test named `knownLimit…`, with the answer of `javac`):
JavaParser has no implementation of return-type-substitutability for reference types, and the copy does not add
one. So an interface that redeclares an inherited method with a more specific return type next to an unrelated
parent declaring it with `Object` is answered "not functional" (it is functional); two generic parents with
differently bounded `f(T)` are answered "functional" (they are not); where two unrelated parents declare the same
method at the same distance, the one returned is chosen by name. In all these cases 3.28.2 gave an answer that
depended on the order, or an exception; the copy gives one answer on every run. One dependence on the identity hash
remains outside the copy: `getAllMethods` can keep either of two methods that it takes for equal (the example of
JLS 9.8, `Baz extends Foo<Integer, Integer>`); the runs use the constant identity hash, under which it is fixed.

## Text 1: a comment for JavaParser issue 3433

> **Still present in 3.28.2; a smaller reproduction, the two lines of the cycle, and a possible correction**
>
> The overflow of this issue is still there in 3.28.2 (and the two methods involved are textually the same on
> `master`). It does not need a wildcard. Two shapes trigger it:
>
> ```java
> import java.util.Collection;
> import java.util.List;
>
> class Sample {
>     static <T extends Collection<String>> void m(Collection<T> c) { }
>
>     void test(List<List<String>> lists) {
>         m(lists);            // resolve() of this call: StackOverflowError
>     }
> }
> ```
>
> ```java
> class SampleFBound<T extends Comparable<T>> {
>     static void n(Comparable<String> c) { }
>     static void n(Object o) { }
>
>     void test(T t) {
>         n(t);                // resolve() of this call: StackOverflowError (javac chooses n(Object))
>     }
> }
> ```
>
> With `new JavaSymbolSolver(new ReflectionTypeSolver())`, resolving the marked call ends in a `StackOverflowError`
> whose stack alternates between two frames of `ResolvedReferenceType`:
>
> ```
> compareConsideringTypeParameters(ResolvedReferenceType.java:525)
> compareConsideringVariableTypeParameters(ResolvedReferenceType.java:551)
> ```
>
> The cause is in `compareConsideringVariableTypeParameters`:
>
> ```java
> return hasTypeParameter
>         ? compareConsideringTypeParameters(boundType.asReferenceType())
>         : boundType.isAssignableBy(referenceType);
> ```
>
> When the bound has type parameters, `this` is compared with the bound and the argument `referenceType` is not
> used. For `Collection<T>` with `T extends Collection<String>`, compared with `Collection<List<String>>`: the type
> arguments `T` and `List<String>` differ, so line 525 asks about the variable; the bound `Collection<String>` has
> a type argument, so line 551 compares `Collection<T>` with `Collection<String>`; `T` against `String` goes to
> line 525 again, with the same arguments, without end. The example of the method's own comment
> (`EnumSet.noneOf(TimeUnit.class)`) ends normally. The behaviour does not depend on the order of any collection.
>
> A correction that we use: remember, per thread, the comparisons (this type, bound) that are in progress in this
> method, and answer `false` when the same one is asked again inside itself. A comparison that ends never meets
> the same pair again within itself, so its result is unchanged; on 32,476 resolved calls of 308 test files of
> apache/druid only the three calls that overflowed changed, and the two samples above then resolve to the methods
> javac chooses (`m(Collection<T>)`, `n(Object)`).
>
> ```java
> if (!hasTypeParameter) {
>     return boundType.isAssignableBy(referenceType);
> }
> ResolvedReferenceType bound = boundType.asReferenceType();
> List<ResolvedReferenceType[]> inProgress = BOUND_COMPARISONS_IN_PROGRESS.get();
> for (ResolvedReferenceType[] pair : inProgress) {
>     if (pair[0] == this && pair[1].equals(bound)) {
>         return false;
>     }
> }
> inProgress.add(new ResolvedReferenceType[] {this, bound});
> try {
>     return compareConsideringTypeParameters(bound);
> } finally {
>     inProgress.remove(inProgress.size() - 1);
> }
> ```
>
> with `private static final ThreadLocal<List<ResolvedReferenceType[]>> BOUND_COMPARISONS_IN_PROGRESS =
> ThreadLocal.withInitial(ArrayList::new);`. It stops the recursion; it does not make the method use
> `referenceType`, which is probably what the line was meant to do.

## Text 2: a new issue for JavaParser

> **`FunctionalInterfaceLogic.getFunctionalMethod` depends on the iteration order of a `HashSet` of `MethodUsage`:
> different answers, or an `UnsupportedOperationException`, from run to run**
>
> Version 3.28.2.
>
> `getFunctionalMethod(ResolvedReferenceTypeDeclaration)` collects the abstract methods of the interface with
> `getAllMethods()` into a `Set<MethodUsage>`, takes the first element and compares it with the others (same
> signature, then `isReturnTypeSubstituable`). `MethodUsage` defines no `hashCode`, so the order of the set is the
> order of identity hashes, which differs between runs and JVM settings. Two things then depend on the order:
>
> 1. **An exception.** When the first two elements have the same signature and return types that are not
>    identical (a covariant return type, or type variables with different names), `isReturnTypeSubstituable`
>    reaches `throw new UnsupportedOperationException("Return-Type-Substituable must be implemented on reference
>    type.")`. For `java.util.List`, `Iterable.iterator()` (returning `Iterator<T>`) can come first and be
>    compared with `List.iterator()` (returning `Iterator<E>`): asking 2,000 times in one JVM gave 2 exceptions,
>    and "not functional" the other times. Working out every order of the abstract methods: the exception can be
>    reached for 31 of the 272 public interfaces of `java.base` (JDK 21), `List`, `Collection`, `Deque`,
>    `SortedSet`, `BlockingQueue` among them. With `-XX:+UnlockExperimentalVMOptions -XX:hashCode=2` (every
>    identity hash equal) none of them throws in most runs; the order then follows `Class.getDeclaredMethods()`,
>    which is not fixed either.
> 2. **The answer itself.** For
>    ```java
>    interface Text extends java.util.function.Supplier<String> { String get(); }
>    ```
>    200 questions in one JVM gave "functional" 107 times and "not functional" 93 times. For
>    ```java
>    interface UnaryOp<T> extends java.util.function.Function<T, T> { T apply(T t); }
>    ```
>    the method returned was the overridden `Function.apply(T) : R` 53 times and `UnaryOp.apply(T) : T` 47 times
>    in 100 questions. The type variables of the two have other names; when the overridden method is the one
>    returned, we saw a lambda (`s -> s.trim()`) passed where `UnaryOp<String>` is expected fail to resolve
>    (`UnsolvedSymbolException`).
>
> What we use instead: the abstract methods in a fixed order (by the qualified signature of the declaration, then
> the declaring type); every method tried as the candidate (JLS 9.8 asks whether there EXISTS a method whose
> signature is a subsignature of all the others and whose return type is substitutable for theirs); the signatures
> of all the others checked before any return type is compared; among several candidates that qualify, the one
> declared nearest to the interface (the longest chain of direct supertypes, so that an overriding method comes
> before the one it overrides). On the 272 public interfaces of `java.base` this gives, for every order of the
> input, the one answer that 3.28.2 gives in the orders where it does not throw (105 functional, 167 not).
>
> It does not implement the missing case of `isReturnTypeSubstituable`. With it, an interface such as
> `C extends A<String>, B { String get(); }` (where `B` declares `Object get()`) would be recognised as functional,
> as javac does.
>
> A related observation: `getAllMethods()` itself can keep either of two inherited methods that it takes for equal
> (the example of JLS 9.8, `interface Baz extends Foo<Integer, Integer>` with `Foo<T, N extends Number>` declaring
> `void m(T arg)` and `void m(N arg)`): which one reaches `getFunctionalMethod` depends on the identity hash too.
