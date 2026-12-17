/*
 * Copyright (C) 2015-2016 Federico Tomassetti
 * Copyright (C) 2017-2026 The JavaParser Team.
 *
 * This file is part of JavaParser.
 *
 * JavaParser can be used either under the terms of
 * a) the GNU Lesser General Public License as published by
 *     the Free Software Foundation, either version 3 of the License, or
 *     (at your option) any later version.
 * b) the terms of the Apache License
 *
 * You should have received a copy of both licenses in LICENCE.LGPL and
 * LICENCE.APACHE. Please refer to those files for details.
 *
 * JavaParser is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 */
// Copy of JavaParser 3.28.2, changed by the Tracto project on 2026-12-17: see the lines marked TRACTO
package com.github.javaparser.resolution.logic;

import com.github.javaparser.resolution.MethodUsage;
import com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration;
import com.github.javaparser.resolution.types.ResolvedType;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Parameter;
import java.util.*;
import java.util.stream.Collectors;

/**
 * @author Federico Tomassetti
 */
public final class FunctionalInterfaceLogic {

    private static String JAVA_LANG_FUNCTIONAL_INTERFACE = FunctionalInterface.class.getCanonicalName();

    private FunctionalInterfaceLogic() {
        // prevent instantiation
    }

    /**
     * Get the functional method defined by the type, if any.
     *
     * <p>Per JLS §9.8, a functional interface is always an <em>interface</em>, which is a reference
     * type. Primitive types, array types, and void can therefore never be functional interfaces.
     * Passing such a type returns {@link Optional#empty()} immediately without throwing an exception.
     *
     * <p>Note: bounded type variables ({@code <T extends Runnable>}) and intersection types
     * ({@code Runnable & Serializable}) are not handled here and also return {@link Optional#empty()}.
     * Supporting those cases is a separate, more complex enhancement (see JLS §15.27.3).
     *
     * @param type the resolved type to inspect — may be any {@link ResolvedType} subclass
     * @return the single abstract method of the functional interface, or empty if the type is not
     *     a functional interface or is not a reference type at all
     * @see <a href="https://github.com/javaparser/javaparser/issues/3625">Issue #3625</a>
     */
    public static Optional<MethodUsage> getFunctionalMethod(ResolvedType type) {
        // Guard added to fix issue #3625:
        // asReferenceType() throws UnsupportedOperationException on non-reference types
        // (e.g. ResolvedArrayType, ResolvedPrimitiveType). Since a functional interface is by
        // definition an interface — a reference type — returning empty() here is both safe
        // and semantically correct.
        if (!type.isReferenceType()) {
            return Optional.empty();
        }
        Optional<ResolvedReferenceTypeDeclaration> optionalTypeDeclaration =
                type.asReferenceType().getTypeDeclaration();
        if (!optionalTypeDeclaration.isPresent()) {
            return Optional.empty();
        }
        ResolvedReferenceTypeDeclaration typeDeclaration = optionalTypeDeclaration.get();
        if (typeDeclaration.isInterface()) {
            return getFunctionalMethod(typeDeclaration);
        }
        return Optional.empty();
    }

    /**
     * Get the functional method defined by the type, if any.
     */
    public static Optional<MethodUsage> getFunctionalMethod(ResolvedReferenceTypeDeclaration typeDeclaration) {
        // We need to find all abstract methods
        // Remove methods inherited by Object:
        // TRACTO: no upstream issue yet; reported with docs/fixes of this work (changed lines, up to the end of this
        // block: the rest of this method and the members added after it, up to the end of functionalMethod).
        // 3.28.2 collected the abstract methods in a HashSet of MethodUsage (no hashCode of its own: identity hash)
        // and compared only the first method in the order of the set with the others, in that order. So the answer
        // depended on the run: a method of the same signature could reach the case of isReturnTypeSubstituable that
        // is not implemented, and throw, before a method of another signature answered "not functional"
        // (java.util.List: Iterable.iterator(), returning Iterator<T>, against List.iterator(), returning
        // Iterator<E>); and a method that qualifies was found only when it came first. functionalMethod gives the
        // same answer for every order of the methods it is given. What it cannot change: getAllMethods
        // (AbstractTypeDeclaration, not copied) keeps one of two inherited methods with the same signature and
        // return type, and which one still follows the order of a hash set (JLS 9.8's Baz extends
        // Foo<Integer, Integer>: Foo.m(T) in some runs, Foo.m(N) in others).
        return functionalMethod(typeDeclaration, typeDeclaration.getAllMethods());
    }
    // The abstract methods in a fixed order (ABSTRACT_METHODS_ORDER), each a candidate in that order (JLS 9.8: a
    // method of the set whose signature matches every other and whose return type is substitutable for every
    // other). A comparison of return types that throws an UnsupportedOperationException leaves its candidate
    // undecided. If candidates qualify, the answer is one of them (nearest). If none does, the answer is "not
    // functional" when a comparison of some candidate failed (3.28.2 answers so in the orders that start with that
    // candidate and the method it failed against); otherwise every candidate is undecided, every order of 3.28.2
    // throws, and so does this method. So where 3.28.2 answered "functional", "not functional" or an exception in
    // every order, so does this method; where it depended on the order, the answer is one that 3.28.2 gives in an
    // order that does not throw.
    private record OrderedMethod(MethodUsage method, String qualifiedSignature, String signature, String returnType) {
        OrderedMethod(MethodUsage method) {
            this(method, method.getDeclaration().getQualifiedSignature(), method.getSignature(),
                    method.returnType().describe());
        }
    }
    // The fixed order, on keys computed once per method: the qualified signature of the declaration (its declaring
    // type and declared parameter types), then the signature and the return type of the MethodUsage.
    private static final Comparator<OrderedMethod> ABSTRACT_METHODS_ORDER = Comparator.comparing(
                    OrderedMethod::qualifiedSignature)
            .thenComparing(OrderedMethod::signature)
            .thenComparing(OrderedMethod::returnType);
    // Among several qualifying methods (a method and the methods it overrides, which getAllMethods keeps when their
    // return types are written with other type variables: UnaryOp<T> extends Function<T, T> { T apply(T t); }), the
    // one declared nearest to the type: the type itself, then its ancestors by the length of the longest chain of
    // direct supertypes that leads to them (getAllAncestors() is depth first, not by distance), so a method comes
    // before every method it overrides (JLS 9.8 takes the methods that are members of the type); then the fixed
    // order.
    private static MethodUsage nearest(ResolvedReferenceTypeDeclaration typeDeclaration, List<MethodUsage> qualified) {
        if (qualified.size() == 1) {
            return qualified.get(0);
        }
        Map<String, Integer> depths = new TreeMap<>();
        depths(typeDeclaration, 0, depths, new ArrayList<>());
        MethodUsage nearest = null;
        int nearestDepth = Integer.MAX_VALUE;
        for (MethodUsage method : qualified) {
            int depth = depths.getOrDefault(method.declaringType().getId(), Integer.MAX_VALUE);
            if (nearest == null || depth < nearestDepth) {
                nearest = method;
                nearestDepth = depth;
            }
        }
        return nearest;
    }
    // The length of the longest chain of direct supertypes from the type of the question to each of its ancestors
    // (path: the chain being followed, against a cycle in invalid code).
    private static void depths(
            ResolvedReferenceTypeDeclaration type, int depth, Map<String, Integer> depths, List<String> path) {
        String id = type.getId();
        Integer known = depths.get(id);
        if ((known != null && known >= depth) || path.contains(id)) {
            return;
        }
        depths.put(id, depth);
        path.add(id);
        for (var ancestor : type.getAncestors(true)) {
            ancestor.getTypeDeclaration().ifPresent(declaration -> depths(declaration, depth + 1, depths, path));
        }
        path.remove(path.size() - 1);
    }
    // The part of getFunctionalMethod after getAllMethods(): its answer does not depend on the order of allMethods.
    private static Optional<MethodUsage> functionalMethod(
            ResolvedReferenceTypeDeclaration typeDeclaration, Collection<MethodUsage> allMethods) {
        List<MethodUsage> // Remove methods inherited by Object:
                // Consider the case of Comparator which define equals. It would be considered a functional method.
                methods = allMethods.stream()
                        .filter(m -> m.getDeclaration().isAbstract())
                        .filter(m -> !isPublicMemberOfObject(m))
                        .map(OrderedMethod::new)
                        .sorted(ABSTRACT_METHODS_ORDER)
                        .map(OrderedMethod::method)
                        .collect(Collectors.toList());
        // TODO a functional interface can have multiple subsignature method with a return-type-substitutable
        // see https://docs.oracle.com/javase/specs/jls/se8/html/jls-9.html#jls-9.8
        if (methods.size() == 0) {
            return Optional.empty();
        }
        UnsupportedOperationException notImplemented = null;
        boolean aComparisonFailed = false;
        List<MethodUsage> qualified = new ArrayList<>();
        for (int candidate = 0; candidate < methods.size(); candidate++) {
            MethodUsage methodUsage = methods.get(candidate);
            boolean failed = false;
            // The signatures first: a method of another signature fails the candidate without comparing return types
            for (int other = 0; other < methods.size() && !failed; other++) {
                MethodUsage otherMethodUsage = methods.get(other);
                failed = other != candidate
                        && !(methodUsage.isSameSignature(otherMethodUsage)
                                || methodUsage.isSubSignature(otherMethodUsage)
                                || otherMethodUsage.isSubSignature(methodUsage));
            }
            boolean undecided = false;
            for (int other = 0; other < methods.size() && !failed; other++) {
                if (other != candidate) {
                    try {
                        failed = !methodUsage.isReturnTypeSubstituable(methods.get(other));
                    } catch (UnsupportedOperationException e) {
                        if (notImplemented == null) {
                            notImplemented = e;
                        }
                        undecided = true;
                    }
                }
            }
            if (!failed && !undecided) {
                qualified.add(methodUsage);
            }
            aComparisonFailed |= failed;
        }
        if (!qualified.isEmpty()) {
            return Optional.of(nearest(typeDeclaration, qualified));
        }
        if (aComparisonFailed) {
            return Optional.empty();
        }
        throw notImplemented;
        // TRACTO: end of the correction (the rest of getFunctionalMethod and the members after it)
    }

    public static boolean isFunctionalInterfaceType(ResolvedType type) {
        if (type.isReferenceType()) {
            Optional<ResolvedReferenceTypeDeclaration> optionalTypeDeclaration =
                    type.asReferenceType().getTypeDeclaration();
            if (optionalTypeDeclaration.isPresent()
                    && optionalTypeDeclaration.get().hasAnnotation(JAVA_LANG_FUNCTIONAL_INTERFACE)) {
                return true;
            }
        }
        return getFunctionalMethod(type).isPresent();
    }

    private static String getSignature(Method m) {
        return String.format(
                "%s(%s)",
                m.getName(),
                String.join(
                        ", ",
                        Arrays.stream(m.getParameters())
                                .map(p -> toSignature(p))
                                .collect(Collectors.toList())));
    }

    private static String toSignature(Parameter p) {
        return p.getType().getCanonicalName();
    }

    private static List<String> OBJECT_PUBLIC_METHODS_SIGNATURES = Arrays.stream(Object.class.getDeclaredMethods())
            .filter(m -> Modifier.isPublic(m.getModifiers()))
            .map(method -> getSignature(method))
            .collect(Collectors.toList());

    private static boolean isPublicMemberOfObject(MethodUsage m) {
        return OBJECT_PUBLIC_METHODS_SIGNATURES.contains(m.getDeclaration().getSignature());
    }
}
