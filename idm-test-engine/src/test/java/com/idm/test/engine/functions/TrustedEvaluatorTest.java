package com.idm.test.engine.functions;

import com.idm.test.engine.functions.testjar.IdGen;
import com.idm.test.engine.spi.Evidence;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.MalformedURLException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("TrustedEvaluator")
class TrustedEvaluatorTest {

    private static final Duration TIMEOUT = Duration.ofSeconds(10);

    @TempDir
    Path folder;

    private URLClassLoader jars;

    @AfterEach
    void cleanUp() throws Exception {
        // Ruling 4: a test that abandons a call waits here for it to end, so no later test sees it.
        AbandonedCallsTest.awaitNoAbandonedCall();
        if (jars != null) {
            jars.close();
        }
    }

    private static FunctionLibrary library(String file, String text) {
        return FunctionLibrary.load(List.of(new FunctionSource(file, text.getBytes(StandardCharsets.UTF_8))));
    }

    private static FunctionEnvironment environment(FunctionLibrary library, JavaClassList classes, ClassLoader jars,
                                                   Map<String, String> settings) {
        return new FunctionEnvironment(library, classes, jars, settings, Duration.ofSeconds(60), "test-library",
                hash -> true, "run-1");
    }

    private static TrustedEvaluator evaluator(String file, String text) {
        return new TrustedEvaluator(environment(library(file, text), JavaClassList.of(JavaClassList.DEFAULT_PATTERNS),
                null, Map.of()));
    }

    @Test
    @DisplayName("Arguments reach the function as native JS values")
    void callConvertsArgs() {
        TrustedEvaluator evaluator = evaluator("a.js", """
                function describe(name, n, flag, user, roles, none) {
                  return [typeof name, typeof n, typeof flag, user.first, roles.length, Array.isArray(roles), none === null].join(',');
                }
                """);
        Map<String, Object> user = new LinkedHashMap<>();
        user.put("first", "Ann");

        TrustedResult result = evaluator.call("describe",
                Arrays.asList("ann", 2.0, true, user, List.of("a", "b"), null), TIMEOUT);

        assertThat(result.success()).as(String.valueOf(result.error())).isTrue();
        assertThat(result.value()).isEqualTo("string,number,boolean,Ann,2,true,true");
    }

    @Test
    @DisplayName("Plain JS values come back as plain Java values")
    void returnsPlainValues() {
        TrustedEvaluator evaluator = evaluator("a.js",
                "function f() { return { id: 'x' + 1, n: 3, ok: true, list: [1, 'two', null] }; }");

        TrustedResult result = evaluator.call("f", List.of(), TIMEOUT);

        assertThat(result.success()).as(String.valueOf(result.error())).isTrue();
        assertThat(result.returnedNothing()).isFalse();
        assertThat(result.value()).isEqualTo(Map.of("id", "x1", "n", 3.0, "ok", true,
                "list", Arrays.asList(1.0, "two", null)));
    }

    @Test
    @DisplayName("A boxed primitive, a CharSequence and a Map or List of those convert")
    void convertsBoxedCharSequenceMapList() {
        TrustedEvaluator evaluator = evaluator("a.js", """
                function f() {
                  var map = new java.util.LinkedHashMap();
                  map.put('sb', new java.lang.StringBuilder('ab').append('c'));
                  map.put('n', java.lang.Integer.valueOf(7));
                  var list = new java.util.ArrayList();
                  list.add(java.lang.Long.valueOf(5));
                  list.add(java.lang.Boolean.TRUE);
                  map.put('list', list);
                  return map;
                }
                function sb() { return new java.lang.StringBuilder('plain'); }
                """);

        TrustedResult map = evaluator.call("f", List.of(), TIMEOUT);
        TrustedResult text = evaluator.call("sb", List.of(), TIMEOUT);

        assertThat(map.success()).as(String.valueOf(map.error())).isTrue();
        assertThat(map.value()).isEqualTo(Map.of("sb", "abc", "n", 7.0, "list", List.of(5.0, true)));
        assertThat(text.value()).isEqualTo("plain");
    }

    @Test
    @DisplayName("Any other Java object is refused, by class")
    void otherJavaObjectRefused() {
        TrustedEvaluator evaluator = evaluator("a.js", "function f() { return java.time.LocalDate.of(2026, 1, 1); }");

        TrustedResult result = evaluator.call("f", List.of(), TIMEOUT);

        assertThat(result.success()).isFalse();
        assertThat(result.error().key()).isEqualTo("engine.function.javaObject");
        assertThat(result.error().args()).containsExactly("java.time.LocalDate");
    }

    @Test
    @DisplayName("undefined and null are 'returned nothing'")
    void undefinedIsReturnedNothing() {
        TrustedEvaluator evaluator = evaluator("a.js", "function f() { } function g() { return null; }");

        TrustedResult undefined = evaluator.call("f", List.of(), TIMEOUT);
        TrustedResult nothing = evaluator.call("g", List.of(), TIMEOUT);

        assertThat(undefined.success()).isTrue();
        assertThat(undefined.returnedNothing()).isTrue();
        assertThat(undefined.value()).isNull();
        assertThat(nothing.returnedNothing()).isTrue();
    }

    @Test
    @DisplayName("A class on the allow-list works")
    void allowedClassWorks() {
        TrustedEvaluator evaluator = evaluator("a.js",
                "function year() { return java.time.LocalDate.of(2026, 1, 1).getYear(); }");

        TrustedResult result = evaluator.call("year", List.of(), TIMEOUT);

        assertThat(result.success()).as(String.valueOf(result.error())).isTrue();
        assertThat(result.value()).isEqualTo(2026.0);
    }

    @Test
    @DisplayName("A class not on the allow-list is refused by name")
    void unlistedClassRefused() {
        TrustedEvaluator evaluator = evaluator("hr/files.js", """
                function f() {
                  return new java.io.File('x').getName();
                }
                """);

        TrustedResult result = evaluator.call("f", List.of(), TIMEOUT);

        assertThat(result.success()).isFalse();
        assertThat(result.error().key()).isEqualTo("engine.function.classNotAllowed");
        assertThat(result.error().args()).containsExactly("java.io.File");
        assertThat(result.location()).isEqualTo("functions/hr/files.js:2");
    }

    @Test
    @DisplayName("An allowed API returning a JDK-internal class works through its allowed interface")
    void internalImplementationUsableThroughInterface() {
        FunctionLibrary library = library("a.js", """
                function f() {
                  var list = java.util.List.of('a', 'b');
                  return list.size() + ':' + list.get(0);
                }
                """);
        TrustedEvaluator evaluator = new TrustedEvaluator(environment(library,
                JavaClassList.of(List.of("java.util.List")), null, Map.of()));

        TrustedResult result = evaluator.call("f", List.of(), TIMEOUT);

        assertThat(result.success()).as(String.valueOf(result.error())).isTrue();
        assertThat(result.value()).isEqualTo("2:a");

        // With the default list: sun.nio.cs.UTF_8 is used as java.nio.charset.Charset, and an allowed
        // internal List keeps Rhino's list view (indexing).
        TrustedEvaluator defaults = evaluator("b.js", """
                function g() {
                  return java.nio.charset.StandardCharsets.UTF_8.name() + ':' + java.util.List.of('x', 'y')[1];
                }
                """);
        TrustedResult viaDefaults = defaults.call("g", List.of(), TIMEOUT);
        assertThat(viaDefaults.success()).as(String.valueOf(viaDefaults.error())).isTrue();
        assertThat(viaDefaults.value()).isEqualTo("UTF-8:y");
    }

    @Test
    @DisplayName("A class inside a JAR is reachable")
    void jarClassReachable() throws MalformedURLException {
        TrustedEvaluator evaluator = withJar("function id(p) { return Packages.com.idm.test.engine.functions.testjar.IdGen.next(p); }");

        TrustedResult result = evaluator.call("id", List.of("HR"), TIMEOUT);

        assertThat(result.success()).as(String.valueOf(result.error())).isTrue();
        assertThat(result.value()).isEqualTo("HR-0001");
    }

    @Test
    @DisplayName("Code inside a JAR cannot see the framework's classes")
    void frameworkClassesInvisibleToJars() throws MalformedURLException {
        TrustedEvaluator evaluator = withJar(
                "function f() { return Packages.com.idm.test.engine.functions.testjar.IdGen.frameworkVisibility(); }");

        TrustedResult result = evaluator.call("f", List.of(), TIMEOUT);

        assertThat(result.success()).as(String.valueOf(result.error())).isTrue();
        assertThat(result.value()).isEqualTo("ClassNotFoundException");
    }

    private TrustedEvaluator withJar(String text) throws MalformedURLException {
        Path jar = TestJars.jarOf(folder, "idgen.jar", IdGen.class);
        jars = new URLClassLoader(new URL[]{jar.toUri().toURL()}, ClassLoader.getPlatformClassLoader());
        return new TrustedEvaluator(environment(library("a.js", text),
                JavaClassList.of(JavaClassList.DEFAULT_PATTERNS), jars, Map.of()));
    }

    @Test
    @DisplayName("settings can be read but not changed")
    void settingsReadOnly() {
        FunctionLibrary library = library("a.js", """
                function f() {
                  settings.url = 'changed';
                  settings.extra = 'added';
                  delete settings.url;
                  settings = null;
                  return settings.url + '|' + (settings.extra === undefined);
                }
                """);
        TrustedEvaluator evaluator = new TrustedEvaluator(environment(library,
                JavaClassList.of(JavaClassList.DEFAULT_PATTERNS), null, Map.of("url", "https://idgen.example.test")));

        TrustedResult result = evaluator.call("f", List.of(), TIMEOUT);

        assertThat(result.success()).as(String.valueOf(result.error())).isTrue();
        assertThat(result.value()).isEqualTo("https://idgen.example.test|true");
    }

    @Test
    @DisplayName("console.log lines are captured, cut at the evidence limit")
    void consoleLogCaptured() {
        TrustedEvaluator evaluator = evaluator("a.js", """
                function f(n) {
                  console.log('start', n, {a: 1});
                  var line = new Array(1001).join('x');
                  for (var i = 0; i < n; i++) { console.log(line); }
                  return 1;
                }
                """);

        TrustedResult small = evaluator.call("f", List.of(0.0), TIMEOUT);
        TrustedResult large = evaluator.call("f", List.of(40.0), TIMEOUT);

        assertThat(small.log()).isEqualTo("start 0 [object Object]\n");
        assertThat(large.log()).startsWith("start 40 [object Object]\nxxx");
        assertThat(large.log()).hasSize(Evidence.MAX_BODY_CHARS + "… [truncated, ".length()
                + String.valueOf(40 * 1001 + 25 - Evidence.MAX_BODY_CHARS).length() + " more characters]".length());
        assertThat(large.log()).endsWith("… [truncated, " + (40 * 1001 + 25 - Evidence.MAX_BODY_CHARS)
                + " more characters]");
    }

    @Test
    @DisplayName("A throw names the library file and line")
    void throwGivesLocation() {
        TrustedEvaluator evaluator = evaluator("hr/ids.js", """
                function nextId(prefix) {
                  var n = 1;
                  throw new Error('no ids left for ' + prefix);
                }
                """);

        TrustedResult result = evaluator.call("nextId", List.of("HR"), TIMEOUT);

        assertThat(result.success()).isFalse();
        assertThat(result.timedOut()).isFalse();
        assertThat(result.location()).isEqualTo("functions/hr/ids.js:3");
        assertThat(result.error().key()).isEqualTo("engine.function.threw");
        assertThat(result.error().args()).containsExactly("nextId", "Error: no ids left for HR", "functions/hr/ids.js:3");
    }

    @Test
    @DisplayName("A Java exception's message passes through")
    void javaExceptionMessagePassesThrough() {
        TrustedEvaluator evaluator = evaluator("a.js", "function f() { return java.lang.Integer.parseInt('x1'); }");

        TrustedResult result = evaluator.call("f", List.of(), TIMEOUT);

        assertThat(result.error().key()).isEqualTo("engine.function.threw");
        assertThat(result.error().args().get(1)).isEqualTo("For input string: \"x1\"");
        assertThat(result.location()).isEqualTo("functions/a.js:1");
    }

    @Test
    @DisplayName("Runaway JavaScript is stopped at the deadline and not abandoned")
    void runawayJsStoppedAtDeadline() {
        TrustedEvaluator evaluator = evaluator("a.js", "function spin() { while (true) { } }");

        TrustedResult result = evaluator.call("spin", List.of(), Duration.ofMillis(200));

        assertThat(result.timedOut()).isTrue();
        assertThat(result.success()).isFalse();
        assertThat(result.error().key()).isEqualTo("engine.function.timedOut");
        assertThat(result.error().args()).containsExactly("spin", "200ms");
        assertThat(AbandonedCalls.current()).isEmpty();
    }

    @Test
    @DisplayName("A blocking Java call past the deadline is abandoned, and blocks new calls until it ends")
    void blockingJavaAbandoned() throws InterruptedException {
        // Thread.sleep honours the interrupt, so the first sleep ends at the timeout; the second stands for a
        // Java call that ignores interrupts, which is the case abandonment exists for.
        FunctionLibrary library = library("a.js", """
                function nap() {
                  try { java.lang.Thread.sleep(2000); } catch (e) { java.lang.Thread.sleep(1500); }
                  return 1;
                }
                function quick() { return 2; }
                """);
        TrustedEvaluator evaluator = new TrustedEvaluator(environment(library,
                JavaClassList.of(List.of("java.lang.Thread")), null, Map.of()));

        TrustedResult result = evaluator.call("nap", List.of(), Duration.ofMillis(100));

        assertThat(result.timedOut()).isTrue();
        assertThat(result.error().key()).isEqualTo("engine.function.timedOut");
        assertThat(AbandonedCalls.current()).hasValueSatisfying(abandoned -> {
            assertThat(abandoned.function()).isEqualTo("nap");
            assertThat(abandoned.runLabel()).isEqualTo("run-1");
        });

        long start = System.nanoTime();
        TrustedResult next = evaluator.call("quick", List.of(), TIMEOUT);
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofMillis(100));
        assertThat(next.success()).isFalse();
        assertThat(next.error().key()).isEqualTo("engine.function.earlierStillRunning");
        assertThat(next.error().args()).containsExactly("nap", "run-1");
        assertThat(evaluator.evaluate("1", Map.of(), TIMEOUT).error().key())
                .isEqualTo("engine.function.earlierStillRunning");

        AbandonedCallsTest.awaitNoAbandonedCall();
        assertThat(AbandonedCalls.current()).isEmpty();
        TrustedResult after = evaluator.call("quick", List.of(), TIMEOUT);
        assertThat(after.success()).as(String.valueOf(after.error())).isTrue();
        assertThat(after.value()).isEqualTo(2.0);
    }

    @Test
    @DisplayName("An expression sees the library, the variables, settings and console")
    void evaluateSeesLibraryVariablesSettings() {
        FunctionLibrary library = library("a.js", "function mail(n) { console.log('mail', n); return n + '@' + settings.domain; }");
        TrustedEvaluator evaluator = new TrustedEvaluator(environment(library,
                JavaClassList.of(JavaClassList.DEFAULT_PATTERNS), null, Map.of("domain", "example.org")));
        Map<String, Object> user = new LinkedHashMap<>();
        user.put("login", "ann");

        TrustedResult result = evaluator.evaluate("mail(user.login) + '/' + Math.max(1, 2)",
                Map.of("user", user), TIMEOUT);

        assertThat(result.success()).as(String.valueOf(result.error())).isTrue();
        assertThat(result.value()).isEqualTo("ann@example.org/2");
        assertThat(result.log()).isEqualTo("mail ann\n");
    }

    @Test
    @DisplayName("Each call gets a fresh scope")
    void noStateBetweenCalls() {
        TrustedEvaluator evaluator = evaluator("a.js", "var n = 0; function inc() { return ++n; }");

        assertThat(evaluator.call("inc", List.of(), TIMEOUT).value()).isEqualTo(1.0);
        assertThat(evaluator.call("inc", List.of(), TIMEOUT).value()).isEqualTo(1.0);
    }

    @Test
    @DisplayName("The call runs on its own named thread")
    void runsOnNamedThread() {
        FunctionLibrary library = library("a.js", "function who() { return java.lang.Thread.currentThread().getName(); }");
        TrustedEvaluator evaluator = new TrustedEvaluator(environment(library,
                JavaClassList.of(new ArrayList<>(List.of("java.lang.Thread"))), null, Map.of()));

        TrustedResult result = evaluator.call("who", List.of(), TIMEOUT);

        assertThat(result.success()).as(String.valueOf(result.error())).isTrue();
        assertThat(result.value()).isEqualTo("idmtest-function-who");
    }

    private static TrustedEvaluator trusting(FunctionLibrary library, Map<String, String> settings) {
        return new TrustedEvaluator(environment(library, JavaClassList.of(JavaClassList.DEFAULT_PATTERNS), null,
                settings));
    }

    private static void assertExpressionRefused(TrustedResult result) {
        assertThat(result.success()).as("expected a refusal, got %s", result.value()).isFalse();
        assertThat(result.error().key()).isEqualTo("engine.function.expressionUsesJava");
        assertThat(result.location()).startsWith("expression");
    }

    @Test
    @DisplayName("An expression naming a Java class itself is refused")
    void expressionNamingJavaRefused() {
        TrustedEvaluator evaluator = trusting(library("a.js", "function f() { return 1; }"), Map.of());

        TrustedResult result = evaluator.evaluate("f() + java.time.LocalDate.of(2026, 1, 1).getYear()", Map.of(), TIMEOUT);

        assertExpressionRefused(result);
        assertThat(result.location()).isEqualTo("expression:1");
    }

    @Test
    @DisplayName("An expression cannot use a Java class or object the library already holds")
    void expressionUsingLibraryJavaValuesRefused() {
        TrustedEvaluator evaluator = trusting(library("a.js", """
                var LD = java.time.LocalDate;
                var AL = java.util.ArrayList;
                function year() { return LD.of(2026, 1, 1).getYear(); }
                function date() { return LD.of(2026, 1, 1); }
                function list() { return java.util.List.of('a'); }
                """), Map.of());

        assertExpressionRefused(evaluator.evaluate("year() + java.time.LocalDate.of(2026, 1, 1).getYear()", Map.of(), TIMEOUT));
        assertExpressionRefused(evaluator.evaluate("LD.of(2026, 1, 1)", Map.of(), TIMEOUT));
        assertExpressionRefused(evaluator.evaluate("date().getYear()", Map.of(), TIMEOUT));
        assertExpressionRefused(evaluator.evaluate("list()[0]", Map.of(), TIMEOUT));
        assertExpressionRefused(evaluator.evaluate("Packages.java.time.LocalDate.now()", Map.of(), TIMEOUT));
        assertExpressionRefused(evaluator.evaluate("new JavaAdapter(AL, {}).size()", Map.of(), TIMEOUT));
        assertExpressionRefused(evaluator.evaluate("getClass(list())", Map.of(), TIMEOUT));
        // A bare reference to a class the library holds is no Java use, but it is not a plain value either.
        assertThat(evaluator.evaluate("LD", Map.of(), TIMEOUT).success()).isFalse();
    }

    @Test
    @DisplayName("An expression reading settings itself is refused, by any route")
    void expressionReadingSettingsRefused() {
        TrustedEvaluator evaluator = trusting(library("a.js", "function f() { return 1; }"), Map.of("pw", "s3cret"));

        assertExpressionRefused(evaluator.evaluate("settings.pw", Map.of(), TIMEOUT));
        assertExpressionRefused(evaluator.evaluate("JSON.stringify(settings)", Map.of(), TIMEOUT));
        assertExpressionRefused(evaluator.evaluate("globalThis.settings['pw']", Map.of(), TIMEOUT));
        TrustedResult descriptor = evaluator.evaluate(
                "String(Object.getOwnPropertyDescriptor(settings, 'pw') && Object.getOwnPropertyDescriptor(settings, 'pw').value)",
                Map.of(), TIMEOUT);
        assertThat(String.valueOf(descriptor.value())).doesNotContain("s3cret");
    }

    @Test
    @DisplayName("An expression calling a library function that uses Java and settings works")
    void expressionCallingJavaFunctionWorks() {
        TrustedEvaluator evaluator = trusting(library("a.js", """
                function year() { return java.time.LocalDate.of(2026, 1, 1).getYear(); }
                function host() { return settings.host; }
                function parse(t) { return java.lang.Integer.parseInt(t); }
                """), Map.of("host", "idgen.example.test"));

        TrustedResult result = evaluator.evaluate("year() + '@' + host()", Map.of(), TIMEOUT);
        TrustedResult caught = evaluator.evaluate("(function () { try { return parse('x'); } catch (e) { return 'caught'; } })()",
                Map.of(), TIMEOUT);

        assertThat(result.success()).as(String.valueOf(result.error())).isTrue();
        assertThat(result.value()).isEqualTo("2026@idgen.example.test");
        assertThat(caught.value()).isEqualTo("caught");
    }

    @Test
    @DisplayName("A callback the expression passes to a library function is expression code")
    void callbackJavaRefused() {
        TrustedEvaluator evaluator = trusting(library("a.js", """
                function each(f) { return f(); }
                function mapAll(xs, f) { return xs.map(f); }
                """), Map.of("pw", "s3cret"));

        assertExpressionRefused(evaluator.evaluate(
                "each(function () { return java.time.LocalDate.of(2026, 1, 1).getYear(); })", Map.of(), TIMEOUT));
        assertExpressionRefused(evaluator.evaluate("mapAll([1], () => settings.pw)", Map.of(), TIMEOUT));
        assertThat(evaluator.evaluate("mapAll([1, 2], x => x * 2)", Map.of(), TIMEOUT).value())
                .isEqualTo(List.of(2.0, 4.0));
    }

    @Test
    @DisplayName("An unapproved library runs nothing")
    void notApprovedRefused() {
        FunctionLibrary library = library("a.js", "function f() { return 1; }");
        TrustedEvaluator evaluator = new TrustedEvaluator(new FunctionEnvironment(library,
                JavaClassList.of(JavaClassList.DEFAULT_PATTERNS), null, Map.of(), Duration.ofSeconds(60),
                "test-library", com.idm.test.engine.spi.FunctionApproval.NONE, "run-1"));

        assertThat(evaluator.call("f", List.of(), TIMEOUT).error().key()).isEqualTo("engine.function.notApproved");
        assertThat(evaluator.evaluate("1", Map.of(), TIMEOUT).error().key()).isEqualTo("engine.function.notApproved");
    }

    @Test
    @DisplayName("Neither catch nor finally in library code hides a refused class")
    void tryCatchCannotHideClassNotAllowed() {
        TrustedEvaluator evaluator = evaluator("a.js", """
                function caught() { try { return new java.io.File('x').getName(); } catch (e) { return 'caught'; } }
                function swallowed() { try { new java.io.File('x'); } finally { return 'swallowed'; } }
                """);

        TrustedResult caught = evaluator.call("caught", List.of(), TIMEOUT);
        TrustedResult swallowed = evaluator.call("swallowed", List.of(), TIMEOUT);

        assertThat(caught.error().key()).isEqualTo("engine.function.classNotAllowed");
        assertThat(caught.error().args()).containsExactly("java.io.File");
        assertThat(swallowed.error().key()).isEqualTo("engine.function.classNotAllowed");
    }
}
