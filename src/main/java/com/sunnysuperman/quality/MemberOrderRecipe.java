package com.sunnysuperman.quality;

import java.util.ArrayList;
import java.util.List;

import org.openrewrite.ExecutionContext;
import org.openrewrite.Recipe;
import org.openrewrite.TreeVisitor;
import org.openrewrite.java.JavaIsoVisitor;
import org.openrewrite.java.tree.J;
import org.openrewrite.java.tree.JavaType;
import org.openrewrite.java.tree.Statement;

/** Applies the same member ranks as {@link MemberOrderCheck}. */
public class MemberOrderRecipe extends Recipe {
    @Override
    public String getDisplayName() {
        return "Order class members";
    }

    @Override
    public String getDescription() {
        return "Order fields, initializer blocks, constructors, methods, and nested types according to MemberOrderCheck.";
    }

    @Override
    public TreeVisitor<?, ExecutionContext> getVisitor() {
        return new JavaIsoVisitor<ExecutionContext>() {
            @Override
            public J.ClassDeclaration visitClassDeclaration(J.ClassDeclaration classDecl, ExecutionContext ctx) {
                J.ClassDeclaration visited = super.visitClassDeclaration(classDecl, ctx);
                List<Statement> original = visited.getBody().getStatements();
                if (original.size() < 2
                        || original.stream().anyMatch(statement -> rank(statement) == Integer.MAX_VALUE)) {
                    return visited;
                }

                boolean implicitPublic = visited.getKind() == J.ClassDeclaration.Kind.Type.Interface
                        || visited.getKind() == J.ClassDeclaration.Kind.Type.Annotation;
                boolean annotationType = visited.getKind() == J.ClassDeclaration.Kind.Type.Annotation;
                List<Statement> ordered = new ArrayList<>(original);
                ordered.sort(java.util.Comparator.comparingInt(MemberOrderRecipe::rank)
                        .thenComparingInt(statement -> visibility(statement, implicitPublic))
                        .thenComparingInt(statement -> annotationType ? 0 : accessorOrder(statement)));
                if (ordered.equals(original)
                        || (initializationOrderChanged(original, ordered) && !safeToMoveFields(original))) {
                    return visited;
                }
                return visited.withBody(visited.getBody().withStatements(ordered));
            }
        };
    }

    private static int rank(Statement statement) {
        if (statement instanceof J.EnumValueSet) {
            return 0;
        }
        if (statement instanceof J.VariableDeclarations field) {
            return fieldRank(field);
        }
        if (statement instanceof J.Block block) {
            return block.isStatic() ? 3 : 4;
        }
        if (statement instanceof J.MethodDeclaration method) {
            return methodRank(method);
        }
        return statement instanceof J.ClassDeclaration ? 8 : Integer.MAX_VALUE;
    }

    private static int fieldRank(J.VariableDeclarations field) {
        if (!field.hasModifier(J.Modifier.Type.Static)) {
            return 2;
        }
        return field.hasModifier(J.Modifier.Type.Final) ? 0 : 1;
    }

    private static int methodRank(J.MethodDeclaration method) {
        if (method.isConstructor()) {
            return 5;
        }
        return hasAnnotation(method, "PostConstruct") || hasAnnotation(method, "PreDestroy") ? 6 : 7;
    }

    private static int visibility(Statement statement, boolean implicitPublic) {
        if (statement instanceof J.EnumValueSet) {
            return 0;
        }
        if (statement instanceof J.VariableDeclarations field) {
            return visibility(field.getModifiers(), implicitPublic);
        }
        if (statement instanceof J.MethodDeclaration method) {
            return visibility(method.getModifiers(), implicitPublic);
        }
        if (statement instanceof J.ClassDeclaration nested) {
            return visibility(nested.getModifiers(), implicitPublic);
        }
        return 2;
    }

    private static int visibility(List<J.Modifier> modifiers, boolean implicitPublic) {
        if (J.Modifier.hasModifier(modifiers, J.Modifier.Type.Public)) {
            return 0;
        }
        if (J.Modifier.hasModifier(modifiers, J.Modifier.Type.Protected)) {
            return 1;
        }
        if (J.Modifier.hasModifier(modifiers, J.Modifier.Type.Private)) {
            return 3;
        }
        return implicitPublic ? 0 : 2;
    }

    private static int accessorOrder(Statement statement) {
        if (!(statement instanceof J.MethodDeclaration method) || method.isConstructor()) {
            return 0;
        }
        String name = method.getSimpleName();
        long parameterCount = method.getParameters().stream().filter(parameter -> !(parameter instanceof J.Empty))
                .count();
        boolean returnsVoid = method.getReturnTypeExpression() instanceof J.Primitive primitive
                && primitive.getType() == JavaType.Primitive.Void;
        if (parameterCount == 0 && !returnsVoid && ((name.startsWith("get") && uppercaseSuffix(name, 3))
                || (name.startsWith("is") && uppercaseSuffix(name, 2)))) {
            return 1;
        }
        return parameterCount == 1 && returnsVoid && name.startsWith("set") && uppercaseSuffix(name, 3) ? 1 : 0;
    }

    private static boolean uppercaseSuffix(String name, int length) {
        return name.length() > length && Character.isUpperCase(name.charAt(length));
    }

    private static boolean hasAnnotation(J.MethodDeclaration method, String name) {
        return method.getLeadingAnnotations().stream().anyMatch(annotation -> name.equals(annotation.getSimpleName()));
    }

    private static boolean initializationOrderChanged(List<Statement> original, List<Statement> ordered) {
        return !initializers(original).equals(initializers(ordered));
    }

    private static List<Statement> initializers(List<Statement> statements) {
        return statements.stream().filter(statement -> statement instanceof J.VariableDeclarations
                || statement instanceof J.Block || statement instanceof J.EnumValueSet).toList();
    }

    private static boolean safeToMoveFields(List<Statement> statements) {
        for (Statement statement : statements) {
            if (statement instanceof J.Block) {
                return false;
            }
            if (statement instanceof J.VariableDeclarations field
                    && field.getVariables().stream().anyMatch(variable -> variable.getInitializer() != null
                            && !(variable.getInitializer() instanceof J.Literal))) {
                return false;
            }
        }
        return true;
    }
}
