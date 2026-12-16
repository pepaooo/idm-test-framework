package com.idm.test.engine.functions;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("JavaClassList")
class JavaClassListTest {

    @Test
    @DisplayName("The default list is the documented one, in order")
    void defaultPatterns() {
        assertThat(JavaClassList.DEFAULT_PATTERNS).containsExactly(
                "java.lang.String", "java.lang.Math", "java.lang.Integer", "java.lang.Long", "java.lang.Double",
                "java.lang.Boolean", "java.lang.StringBuilder", "java.util.*", "java.text.*", "java.time.*",
                "java.time.format.*", "java.math.*", "java.util.regex.*", "java.nio.charset.*",
                "java.security.MessageDigest", "javax.naming.*", "javax.naming.directory.*", "java.net.http.*");
    }

    @Test
    @DisplayName("A star matches exactly one package level")
    void starMatchesOneLevel() {
        JavaClassList list = JavaClassList.of(List.of("java.util.*"));

        assertThat(list.allows("java.util.UUID")).isTrue();
        assertThat(list.allows("java.util.Map$Entry")).isTrue();
        assertThat(list.allows("java.util.concurrent.Executors")).isFalse();
        assertThat(list.allows("java.utilx.Y")).isFalse();
    }

    @Test
    @DisplayName("Packages on the way to an allowed class are allowed, other classes are not")
    void packagesOnTheWay() {
        JavaClassList list = JavaClassList.of(JavaClassList.DEFAULT_PATTERNS);

        assertThat(list.allows("java")).isTrue();
        assertThat(list.allows("java.lang")).isTrue();
        assertThat(list.allows("java.lang.String")).isTrue();
        assertThat(list.allows("java.io.File")).isFalse();
        assertThat(list.allows("java.lang.Runtime")).isFalse();
        assertThat(list.allows("java.lang.StringBuilderX")).isFalse();
    }

    @Test
    @DisplayName("A bad pattern is refused")
    void badPatternRefused() {
        assertThatThrownBy(() -> JavaClassList.of(List.of("java.**"))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> JavaClassList.of(List.of(""))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> JavaClassList.of(List.of("*"))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> JavaClassList.of(List.of("java..util"))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> JavaClassList.of(List.of("java.*.Map"))).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("The patterns are kept as given")
    void patternsKept() {
        assertThat(JavaClassList.of(List.of("java.time.*", "java.lang.Thread")).patterns())
                .containsExactly("java.time.*", "java.lang.Thread");
    }
}
