package com.idm.test.engine.functions;

import com.idm.test.engine.ValidationException;
import com.idm.test.engine.spi.Message;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mozilla.javascript.Context;
import org.mozilla.javascript.Scriptable;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("FunctionLibrary")
class FunctionLibraryTest {

    private static FunctionSource source(String name, String text) {
        return new FunctionSource(name, text.getBytes(StandardCharsets.UTF_8));
    }

    private static Message problemOf(Throwable thrown) {
        return ((ValidationException) thrown).where().orElseThrow().problem();
    }

    @Test
    void exportsOnlyTopLevelFunctionDeclarations() {
        FunctionLibrary library = FunctionLibrary.load(List.of(source("a.js",
                "function a(){ function b(){} }\nconst c = () => 1;")));

        assertThat(library.functionNames()).containsExactly("a");
        assertThat(library.fileOf("a")).contains("a.js");
        assertThat(library.fileOf("b")).isEmpty();
    }

    @Test
    void parameterNamesInOrder() {
        FunctionLibrary library = FunctionLibrary.load(List.of(source("a.js", "function f(user, password){}")));

        assertThat(library.parameterNames("f")).containsExactly("user", "password");
    }

    @Test
    void syntaxErrorNamesFileAndLine() {
        assertThatThrownBy(() -> FunctionLibrary.load(List.of(source("bad.js", "\n\nfunction ("))))
                .isInstanceOf(ValidationException.class)
                .satisfies(e -> {
                    assertThat(problemOf(e).key()).isEqualTo("validation.functions.syntax");
                    assertThat(problemOf(e).args()).contains("bad.js", 3);
                });
    }

    @Test
    void duplicateAcrossFilesNamesBoth() {
        assertThatThrownBy(() -> FunctionLibrary.load(List.of(
                source("a.js", "function f(){}"), source("b/c.js", "function f(){}"))))
                .satisfies(e -> {
                    assertThat(problemOf(e).key()).isEqualTo("validation.functions.duplicate");
                    assertThat(problemOf(e).args()).contains("f", "a.js", "b/c.js");
                });
    }

    @Test
    void reservedNamesRefused() {
        for (String name : List.of("encrypt", "settings", "console")) {
            assertThatThrownBy(() -> FunctionLibrary.load(List.of(source("r.js", "function " + name + "(){}"))))
                    .satisfies(e -> {
                        assertThat(problemOf(e).key()).isEqualTo("validation.functions.reserved");
                        assertThat(problemOf(e).args()).contains(name, "r.js");
                    });
        }
    }

    @Test
    @Timeout(value = 1, unit = TimeUnit.SECONDS)
    void loadExecutesNothing() {
        FunctionLibrary library = FunctionLibrary.load(List.of(
                source("loop.js", "while(true){}"), source("throws.js", "throw 1;")));

        assertThat(library.functionNames()).isEmpty();
    }

    @Test
    void bomAndCrlfLoad() {
        byte[] body = "function f(a){\r\n return a;\r\n}\r\n".getBytes(StandardCharsets.UTF_8);
        byte[] bytes = new byte[body.length + 3];
        bytes[0] = (byte) 0xEF;
        bytes[1] = (byte) 0xBB;
        bytes[2] = (byte) 0xBF;
        System.arraycopy(body, 0, bytes, 3, body.length);

        FunctionLibrary library = FunctionLibrary.load(List.of(new FunctionSource("bom.js", bytes)));

        assertThat(library.functionNames()).containsExactly("f");
    }

    @Test
    void invalidUtf8Refused() {
        FunctionSource bad = new FunctionSource("latin.js", new byte[]{'/', '/', ' ', (byte) 0xE9, '\n'});

        assertThatThrownBy(() -> FunctionLibrary.load(List.of(bad))).satisfies(e -> {
            assertThat(problemOf(e).key()).isEqualTo("validation.functions.encoding");
            assertThat(problemOf(e).args()).contains("latin.js");
        });
    }

    @Test
    void sourcesSortedByName() {
        FunctionLibrary library = FunctionLibrary.load(List.of(
                source("z.js", "function z(){}"), source("a/b.js", "function b(){}"), source("m.js", "function m(){}")));

        assertThat(library.sources()).extracting(FunctionSource::name).containsExactly("a/b.js", "m.js", "z.js");
        assertThat(library.functionNames()).containsExactly("b", "m", "z");
    }

    @Test
    void defineInMakesFunctionsCallable() {
        FunctionLibrary library = FunctionLibrary.load(List.of(source("a.js", "function twice(x){ return x * 2; }")));
        Context cx = Context.enter();
        try {
            cx.setOptimizationLevel(-1);
            Scriptable scope = cx.initStandardObjects();
            library.defineIn(cx, scope);

            assertThat(cx.evaluateString(scope, "twice(21)", "t", 1, null)).isEqualTo(42.0);
        } finally {
            Context.exit();
        }
    }

    @Test
    void emptyLibraryHasNothing() {
        assertThat(FunctionLibrary.empty().functionNames()).isEmpty();
        assertThat(FunctionLibrary.empty().sources()).isEmpty();
    }
}
