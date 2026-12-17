# The two corrected JavaParser classes (part 3 of the second run)

2026-12-17. Design: `docs/superpowers/specs/2026-12-14-javaparser-corrections-design.md`. This note says what the
module carries, how the copies are kept honest, which other defects of JavaParser were met and left, and holds the
two texts written for the JavaParser project. **The
texts are not posted by anything in this repository: whether, where and from which account they are posted is the
author's decision.**

## What the module carries

JavaParser 3.28.2 was the newest release when the corrections were designed (2026-12-14); 3.29.0 came out on
2026-12-15 and is not adopted (see "JavaParser 3.29.0" below). Two defects of 3.28.2 are corrected here; neither is
corrected upstream, in 3.29.0 either as far as the first is concerned (its samples still overflow there). The
module holds a copy of each class, taken from the released sources, under the same package and name, with the
correction:

| Class | Defect | Effect on the datasets | Correction |
|---|---|---|---|
| `com.github.javaparser.resolution.types.ResolvedReferenceType` | `compareConsideringVariableTypeParameters` and `compareConsideringTypeParameters` call each other without end for a type variable whose bound has the erasure of the type compared (upstream issue 3433, open since 2021) | a `StackOverflowError` while a call is resolved: the oracles of the test case are lost (3 selected oracles of apache/druid, `ProcessingBuffersSetTest`: with the correction every one of druid's 2,900 selected oracles has its datapoint). The overflows of membrane/api-gateway and vespa-engine/vespa are other defects: see "Other defects met, described and not corrected" | the comparison of a type with a bound that is already in progress on the thread answers "no" instead of starting again (55 added lines, comments included) |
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
- The program checks itself at its start (`StartupChecks.requireAll()`, the first statement of
  `SymbolicModule.main`, for every command): the two classes it loaded declare the fields that only the copies have,
  JavaParser is 3.28.2 as read at run time, and the line separator is `\n`. Otherwise it writes one sentence per
  problem and stops. Started with JavaParser's original jar first on the class path, it stops at once.
- `tools/gen/two_hash_check.sh` runs a project under the constant identity hash and under one that changes at each
  start (`-XX:hashCode=0`; the JVM's default hash is the same at every start) and compares every output file.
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

Theoretical limit of the first correction, not observed: the comparison in progress is recognised by `this` and by
the bound compared with `equals`, and `ResolvedTypeVariable.equals` looks only at the name of the variable and at
whether a type or a method declares it. Two different variables named `T` could count as the same comparison. No
case was found or built in which this changes an answer.

## Other defects met, described and not corrected

Found by the checks of 2026-12-17 on real projects; each reproduced outside the pipeline with a minimal sample
(investigation records: `soe2-REPORT.md` and `hash-drools-REPORT.md` of the working folder of part 3, not
versioned; the samples are repeated here). None goes through the two corrected classes.

**Three other stack overflows.** No frame of the corrected method is on the stack; none depends on the identity
hash; each sample overflows on 3.28.2 with a `ReflectionTypeSolver` (for M and for the first form of W, run in a
`CombinedTypeSolver` with a `JavaParserTypeSolver` on the folder of the sample; each sample in its own file) and
compiles with `javac`.

- **M, static imports that go round** (membrane/api-gateway, `URLParamUtilTest`: 3 selected oracles, 5 test cases in
  a full run; 45 of the 71,111 method calls of membrane's 1,039 test files). A file has a static `.*` import of a
  class that does not declare the name, before a static `.*` import of its own nested enum. A class name used as
  the scope of a static call is first searched as a value; the search goes `CompilationUnitContext.solveSymbol` →
  `SymbolSolver.solveSymbolInType` → `JavaParserEnumDeclaration.solveSymbol` → the enum's context → the class's
  context → `CompilationUnitContext.solveSymbol` again. JavaParser has a guard, but a nested search that ends
  unsolved clears its history. Upstream issue 5106, corrected in 3.29.0.

  ```java
  package p;                                  // p/Other.java:  package p; public class Other { }

  import static p.Other.*;
  import static p.SampleStaticImport.Kind.*;

  public class SampleStaticImport {
      enum Kind { A }
      static SampleStaticImport make() { return new SampleStaticImport(); }
      void test() {
          SampleStaticImport.make();          // resolve(): StackOverflowError
      }
  }
  ```

- **V, a `var` loop variable named like a field** (vespa-engine/vespa, `RoutingStatusApiHandlerTest`: 1 test case
  in a full run; 3 of 10,641 calls of 134 test files). In `for (var x : List.of(x, y))`, where `x` is also a
  field, `ForEachStatementContext.solveSymbol` takes the `x` inside the iterable for the loop variable itself, whose
  type is the element type of the iterable (`JavaParserVariableDeclaration.getType` → `VarType.convertToUsage` → the
  type of the iterable → the type of the name → again). No upstream issue found.

  ```java
  import java.util.List;

  class SampleForEachVar {
      String name = "a";
      void test() {
          for (var name : List.of(name)) {    // resolve() of List.of(name): StackOverflowError
              name.length();
          }
      }
  }
  ```

- **W, two variables bounded by `Comparable<? super itself>`** (a source file of apache/druid,
  `QueryableIndexIndexableAdapter.java:207`; no test case of the corpus). `compareConsideringTypeParameters` →
  `ResolvedWildcard.isAssignableBy` → `ResolvedTypeVariable.isAssignableBy` → `ReferenceTypeImpl.isAssignableBy` →
  again. No upstream issue found; on 3.29.0 the first form resolves, the second still overflows.

  ```java
  interface Column<A extends Comparable<? super A>> { int lookupId(A name); }

  class SampleSuperBoundMember {
      <T extends Comparable<? super T>> int test(Column<T> column, T value) {
          return column.lookupId(value);      // resolve(): StackOverflowError
      }
  }

  class SampleSuperBoundOverload<A extends Comparable<? super A>> {
      void put(A a) { }
      void put(Object o) { }
      <B extends Comparable<? super B>> void test(B b) {
          put(b);                             // resolve(): StackOverflowError (javac chooses put(Object))
      }
  }
  ```

Cost today: 3 of about 9,900 selected oracles on the 42 projects (all in membrane), 6 test cases of 22,139
datapoints in the full runs of membrane and vespa. Since the module catches the error per test case, an overflow
costs that test case, not the project; it is logged (`Error processing split test case …:
java.lang.StackOverflowError`) and counted in the statistics (`selectedWithoutDatapoint`). One guard per cycle,
in the style of the first correction, was tried outside the pipeline (W: 30 lines in the copy that exists; M: a
copy of `CompilationUnitContext`; V: a copy of `JavaParserVariableDeclaration`): the lost test cases are processed
and no other answer changes on the 114,333 calls swept (membrane 71,111, vespa 10,641, druid 32,581). They are not
adopted: two more copied classes, one on the path of every name the module resolves, for under 0.05% of the oracles;
and upstream removed M another way.

**Overloads taken for duplicates (the answer can depend on the identity hash).**
`JavaParserTypeAdapter.getDeclaredMethods()` (symbol-solver-core, line 210) returns the methods of a type in a
`HashSet` of objects without `hashCode`; `MethodResolutionLogic.findMostApplicable` (javaparser-core, line 1010)
removes "duplicates" by `getQualifiedSignature()`; and `isApplicable` (lines 199-202) accepts a method whose
parameter is a type variable without looking at its bound. AssertJ's `Assertions.assertThat` has four overloads
that print as `assertThat(T)`: `<T>`, `<T extends Throwable>`, `<T extends Comparable<? super T>>`,
`<T extends AssertDelegateTarget>`. Only the first in the order of the set is kept. Under the constant identity
hash of the runs it is the first declared, on every run: right for a plain object; wrong for an exception or a
comparable value (`assertThat(e).hasMessage(…)`: the call after `assertThat` is not resolved), for
`BDDAssertions.then(e)`, and for every generic chain in a class that implements `WithAssertions`. Under a hash
that changes, the call after `assertThat(x)` failed 6 to 13 times of 40 in one JVM. Effect on the datasets: the
description of the unresolved call is missing from the methods called by a test prefix; no oracle is lost on the
corpus. On the 38 projects only apache/incubator-kie-drools has such calls exposed (10, all right under the
constant hash; under the changing hash 4 of its 129 datapoints differ, and that is the whole difference between
the two settings on the 38 projects). A `LinkedHashSet` at line 210 would remove the dependence on the hash, not
the wrong choice; the right choice needs three coordinated changes in `MethodResolutionLogic`. Neither is made.

## JavaParser 3.29.0

Released on Maven Central on 2026-12-15, the day after the design of the corrections. Tried on the standalone
samples only: the samples of issue 3433 (Text 1) still overflow, so does V and the second form of W; M and the first
form of W resolve. It removes M by a change of behaviour: a name is no longer found through another file's static
imports. The module stays on 3.28.2 for the final run: an upgrade changes how names are resolved in every project
and needs its own comparison on the corpus, and the two copies made again from the new sources.
`JavaParserVersionTest` and the check at the start fail on purpose when the version moves.

## Text 1: a comment for JavaParser issue 3433

> **Still present in 3.28.2 and 3.29.0; a smaller reproduction, the two lines of the cycle, and a possible correction**
>
> The overflow of this issue is still there in 3.28.2 and in 3.29.0 (the line numbers below are those of 3.28.2).
> It does not need a wildcard. Two shapes trigger it:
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
