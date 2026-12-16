package com.idm.test.engine.result;

import com.idm.test.engine.spi.FunctionEvidence;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("Function evidence in the report")
class EvidenceHtmlTest {

    private static final RunInfo RUN = new RunInfo("Test", Instant.parse("2026-09-30T00:19:00Z"), List.of("dev"),
            null, Map.of());

    private static String render(boolean success, FunctionEvidence evidence) {
        StepResult step = new StepResult(0, "function.call", Map.of(), success, 120, null, null, null, null, evidence,
                null, null);
        return HtmlReportWriter.render(RUN,
                List.of(new ScenarioResult("S", "s.yaml", success, 1_000, List.of(step), List.of(), null, null)),
                Instant.parse("2026-09-30T00:20:00Z"));
    }

    @Test
    @DisplayName("It shows the function, its file, arguments, result, log, duration and location")
    void showsTheCall() {
        FunctionEvidence evidence = FunctionEvidence.called("nextId", "hr/ids.js", List.of("prefix", "password"),
                List.of("HR", "s3cret"), Map.of("id", "HR-1"), "line one\n", 84, false,
                "failed: <oops>", "functions/hr/ids.js:3", "abc123");

        String html = render(false, evidence);

        assertThat(html).contains("Function · nextId · 84 ms · failed")
                .contains("from hr/ids.js")
                .contains("&quot;HR&quot;").contains("&quot;***&quot;").doesNotContain("s3cret")
                .contains("&quot;id&quot; : &quot;HR-1&quot;")
                .contains("console output").contains("line one")
                .contains("failed: &lt;oops&gt;").contains("at functions/hr/ids.js:3");
    }

    @Test
    @DisplayName("A field evaluation shows the field and the expression as written")
    void showsTheField() {
        FunctionEvidence evidence = new FunctionEvidence("nextId", "hr/ids.js", "dn", "js:{ nextId('HR') }", List.of(),
                "HR-1", "", 5, false, null, null, "abc123");

        String html = render(true, evidence);

        assertThat(html).contains("Function · nextId · dn · 5 ms").contains("dn ← ")
                .contains("js:{ nextId(");
    }

    @Test
    @DisplayName("A timeout is named in the summary")
    void showsTimeout() {
        FunctionEvidence evidence = new FunctionEvidence("spin", "a.js", null, null, List.of(), null, "", 1_000, true,
                "timed out", null, "abc123");

        assertThat(render(false, evidence)).contains("Function · spin · timed out after");
    }

    @Test
    @DisplayName("Calls from a step's fields show under the step, each as field ← expression, beside its own evidence")
    void showsFieldCallsUnderTheStep() {
        FunctionEvidence call = FunctionEvidence.called("nextId", "hr/ids.js", List.of("prefix"), List.of("HR"),
                "HR-1", "", 5, false, null, null, "abc123").inField("dn", "js:{ 'cn=' + nextId('HR') }");
        StepResult step = new StepResult(0, "ldap.create", Map.of(), true, 120, null, null, null, null, null, null,
                null, null, null, null, null, List.of(call));

        String html = HtmlReportWriter.render(RUN,
                List.of(new ScenarioResult("S", "s.yaml", true, 1_000, List.of(step), List.of(), null, null)),
                Instant.parse("2026-09-30T00:20:00Z"));

        assertThat(html).contains("Function · nextId · dn · 5 ms").contains("dn ← ")
                .contains("js:{ &#39;cn=&#39; + nextId(&#39;HR&#39;) }");
    }

    @Test
    @DisplayName("Calls from a cleanup entry's fields show under the entry")
    void showsFieldCallsUnderCleanup() {
        FunctionEvidence call = FunctionEvidence.called("nextId", "hr/ids.js", List.of("prefix"), List.of("HR"),
                "HR-1", "", 5, false, null, null, "abc123").inField("dn", "js:{ nextId('HR') }");
        CleanupResult entry = new CleanupResult(0, "ldap.delete", Map.of(), CleanupStatus.SUCCEEDED, 10, "ok", null,
                null, null, null, List.of(call));

        String html = HtmlReportWriter.render(RUN,
                List.of(new ScenarioResult("S", "s.yaml", true, 1_000, List.of(), List.of(entry), null, null)),
                Instant.parse("2026-09-30T00:20:00Z"));

        assertThat(html).contains("Function · nextId · dn · 5 ms").contains("dn ← ");
    }
}
