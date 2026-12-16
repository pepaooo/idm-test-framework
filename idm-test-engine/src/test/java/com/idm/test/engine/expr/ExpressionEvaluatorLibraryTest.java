package com.idm.test.engine.expr;

import com.idm.test.engine.expr.ExpressionEvaluator.ExpressionException;
import com.idm.test.engine.functions.FunctionLibrary;
import com.idm.test.engine.functions.FunctionSource;
import com.idm.test.engine.result.SecretValues;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("ExpressionEvaluator with a function library")
class ExpressionEvaluatorLibraryTest {

    private static FunctionSource source(String name, String text) {
        return new FunctionSource(name, text.getBytes(StandardCharsets.UTF_8));
    }

    private static ExpressionEvaluator evaluatorOf(FunctionSource... sources) {
        return new ExpressionEvaluator(EncryptionKeys.empty(), new SecretValues(),
                FunctionLibrary.load(List.of(sources)));
    }

    @Test
    void callsLibraryFunction() {
        ExpressionEvaluator evaluator = evaluatorOf(source("hr/ids.js",
                "function samAccountName(first, last) { return (first[0] + last).replace(/\\s+/g, '').toLowerCase(); }"));

        assertThat(evaluator.evaluate("samAccountName('Ann','O Neil')", Map.of())).isEqualTo("aoneil");
    }

    @Test
    void topLevelConstSharedAcrossFiles() {
        ExpressionEvaluator evaluator = evaluatorOf(
                source("a.js", "const DOMAIN = 'example.org';"),
                source("b.js", "function mail(n) { return n + '@' + DOMAIN; }"));

        assertThat(evaluator.evaluate("mail('ann')", Map.of())).isEqualTo("ann@example.org");
    }

    @Test
    void noStateBetweenEvaluations() {
        ExpressionEvaluator evaluator = evaluatorOf(source("a.js", "var n = 0; function inc(){ return ++n; }"));

        assertThat(evaluator.evaluate("inc()", Map.of())).isEqualTo(1.0);
        assertThat(evaluator.evaluate("inc()", Map.of())).isEqualTo(1.0);
    }

    @Test
    void libraryTopLevelCountsInBudget() {
        ExpressionEvaluator evaluator = evaluatorOf(source("a.js",
                "var s = 0; for (var i = 0; i < 1000000; i++) { s += i; }"));

        assertThatThrownBy(() -> evaluator.evaluate("1", Map.of()))
                .isInstanceOf(ExpressionException.class)
                .satisfies(e -> assertThat(((ExpressionException) e).detail().key()).isEqualTo("engine.expr.tooLong"));
    }

    @Test
    void javaUseNamesFunction() {
        ExpressionEvaluator evaluator = evaluatorOf(source("a.js",
                "function f(){ return new java.io.File('x'); }"));

        assertThatThrownBy(() -> evaluator.evaluate("f()", Map.of()))
                .isInstanceOf(ExpressionException.class)
                .satisfies(e -> {
                    var detail = ((ExpressionException) e).detail();
                    assertThat(detail.key()).isEqualTo("engine.expr.functionNeedsTrusted");
                    assertThat(detail.args()).containsExactly("f", "Java");
                });
    }

    @Test
    void settingsUseNamesFunction() {
        ExpressionEvaluator evaluator = evaluatorOf(source("a.js",
                "function f(){ return settings.get('x'); }"));

        assertThatThrownBy(() -> evaluator.evaluate("f()", Map.of()))
                .isInstanceOf(ExpressionException.class)
                .satisfies(e -> {
                    var detail = ((ExpressionException) e).detail();
                    assertThat(detail.key()).isEqualTo("engine.expr.functionNeedsTrusted");
                    assertThat(detail.args()).containsExactly("f", "settings");
                });
    }

    @Test
    void settingsInPlainExpressionKeepsOldMessage() {
        assertThatThrownBy(() -> evaluatorOf().evaluate("settings.x", Map.of()))
                .isInstanceOf(ExpressionException.class)
                .satisfies(e -> assertThat(((ExpressionException) e).detail().key()).isEqualTo("engine.expr.failed"));
    }

    @Test
    void consoleLogIsDiscarded() {
        assertThat(new ExpressionEvaluator().evaluate("console.log('x'); 1", Map.of())).isEqualTo(1.0);
    }
}
