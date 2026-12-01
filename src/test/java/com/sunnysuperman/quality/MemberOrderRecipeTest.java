package com.sunnysuperman.quality;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.openrewrite.java.Assertions.java;

import org.junit.jupiter.api.Test;
import org.openrewrite.test.RewriteTest;

class MemberOrderRecipeTest implements RewriteTest {
    @Test
    void ordersFieldsConstructorsLifecycleMethodsAndAccessors() {
        assertDoesNotThrow(() -> rewriteRun(spec -> spec.recipe(new MemberOrderRecipe()), java("""
                @interface PostConstruct {}
                class Sample {
                    private int count;
                    public int getCount() { return count; }
                    @PostConstruct private void open() {}
                    public Sample() {}
                    public void run() {}
                    public static final int LIMIT = 3;
                    public static int active;
                    private static final int INTERNAL = 2;
                    private void helper() {}
                }
                """, """
                @interface PostConstruct {}
                class Sample {
                    public static final int LIMIT = 3;
                    private static final int INTERNAL = 2;
                    public static int active;
                    private int count;
                    public Sample() {}
                    @PostConstruct private void open() {}
                    public void run() {}
                    public int getCount() { return count; }
                    private void helper() {}
                }
                """)));
    }

    @Test
    void preservesInitializationOrderWithSideEffects() {
        assertDoesNotThrow(() -> rewriteRun(spec -> spec.recipe(new MemberOrderRecipe()), java("""
                class Sample {
                    private static int first = next();
                    public static final int LIMIT = 3;
                    private static int next() { return 1; }
                }
                """)));
    }

    @Test
    void annotationElementsDoNotCountAsAccessors() {
        assertDoesNotThrow(() -> rewriteRun(spec -> spec.recipe(new MemberOrderRecipe()), java("""
                @interface Sample {
                    String getName();
                    String title();
                }
                """)));
    }
}
