package com.idm.test.engine.result;

import com.idm.test.engine.spi.JsonMappers;
import com.idm.test.engine.spi.CommandEvidence;
import com.idm.test.engine.spi.Evidence;
import com.idm.test.engine.spi.FileEvidence;
import com.idm.test.engine.spi.FunctionEvidence;
import com.idm.test.engine.spi.HttpEvidence;
import com.idm.test.engine.spi.LdapEvidence;
import com.idm.test.engine.spi.SqlEvidence;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

import java.net.URI;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import static com.idm.test.engine.result.HtmlReportWriter.duration;
import static com.idm.test.engine.result.HtmlReportWriter.esc;
import static com.idm.test.engine.result.HtmlReportWriter.label;

/** Renders a step's evidence into its slot in the report; the evidence is already masked and cut. */
final class EvidenceHtml {

    private static final JsonMapper PRETTY = JsonMappers.builder().enable(SerializationFeature.INDENT_OUTPUT).build();
    private static final JsonMapper COMPACT = JsonMappers.builder().build();

    private EvidenceHtml() {
    }

    static void append(StringBuilder html, StepResult step, Locale locale) {
        Evidence evidence = step.evidence();
        if (evidence == null && step.functionCalls().isEmpty()) {
            html.append("<div class=\"evidence\"></div>\n");
            return;
        }
        // The calls its fields made come first: they ran before the step's own action (ITF-97).
        appendCalls(html, step.functionCalls(), step.success(), locale);
        if (evidence != null) {
            appendOne(html, evidence, step.success(), step.attempts() != null && step.attempts() > 1, locale);
        }
    }

    /** The calls a step's or cleanup entry's fields made, each as its own evidence block, open when it failed. */
    static void appendCalls(StringBuilder html, List<FunctionEvidence> calls, boolean success, Locale locale) {
        for (FunctionEvidence call : calls) {
            appendOne(html, call, success && call.error() == null, false, locale);
        }
    }

    private static void appendOne(StringBuilder html, Evidence evidence, boolean closed, boolean lastAttempt,
                                  Locale locale) {
        html.append("<details class=\"evidence\"").append(closed ? "" : " open")
                .append("><summary>")
                .append(label("evidence.title", locale)).append(" <span class=\"muted\">")
                .append(esc(summary(evidence, locale)));
        if (lastAttempt) {
            html.append(" ").append(label("evidence.lastAttempt", locale));
        }
        html.append("</span></summary>\n");
        switch (evidence) {
            case HttpEvidence http -> appendHttp(html, http, locale);
            case SqlEvidence sql -> appendSql(html, sql, locale);
            case LdapEvidence ldap -> appendLdap(html, ldap, locale);
            case FileEvidence file -> appendFile(html, file, locale);
            case CommandEvidence command -> appendCommand(html, command, locale);
            case FunctionEvidence call -> appendFunction(html, call, locale);
        }
        html.append("</details>\n");
    }

    static String summary(Evidence evidence, Locale locale) {
        return switch (evidence) {
            case HttpEvidence http -> http.method() + " " + path(http.url()) + " → "
                    + (http.status() == null ? label("evidence.noResponse", locale)
                    : http.status() + " · " + duration(http.durationMillis(), locale));
            case SqlEvidence sql -> "SQL · "
                    + count(sql.params().size(), "evidence.parameters.one", "evidence.parameters.other", locale) + " · "
                    + (sql.updateCount() != null
                    ? label("evidence.updated", locale,
                            count(sql.updateCount(), "evidence.rows.one", "evidence.rows.other", locale))
                    : sql.totalRows() != null
                    ? count(sql.totalRows(), "evidence.rows.one", "evidence.rows.other", locale)
                    : label("evidence.noResult", locale));
            case LdapEvidence ldap -> ldapSummary(ldap, locale);
            case FileEvidence file -> fileSummary(file, locale);
            case CommandEvidence command -> commandSummary(command, locale);
            case FunctionEvidence call -> functionSummary(call, locale);
        };
    }

    private static String ldapSummary(LdapEvidence ldap, Locale locale) {
        String head = ldap.operation() + " " + (ldap.dn() != null ? ldap.dn() : "")
                + (ldap.find() != null ? (ldap.dn() != null ? " · " : "") + label("evidence.foundBy", locale, ldap.find()) : "");
        if (Boolean.FALSE.equals(ldap.present())) {
            return head + " · " + label("evidence.noEntry", locale);
        }
        if ("exists".equals(ldap.operation())) {
            return head + " · " + label("evidence.present", locale);
        }
        if ("delete".equals(ldap.operation())) {
            return head;
        }
        return head + " · " + count(ldap.attributes().size(), "evidence.attributes.one", "evidence.attributes.other", locale);
    }

    private static void appendHttp(StringBuilder html, HttpEvidence http, Locale locale) {
        html.append("<div class=\"http\"><div class=\"req\"><div class=\"label\">")
                .append(label("evidence.request", locale)).append("</div><pre>")
                .append(esc(http.method() + " " + http.url())).append('\n');
        appendHeaders(html, http.requestHeaders());
        appendBody(html, http.requestBody());
        html.append("</pre></div><div class=\"res\"><div class=\"label\">")
                .append(label("evidence.response", locale)).append("</div><pre>");
        if (http.status() == null) {
            html.append(esc(label("evidence.noResponseError", locale, http.error())));
        } else {
            html.append(esc(http.status() + " · " + duration(http.durationMillis(), locale))).append('\n');
            appendHeaders(html, http.responseHeaders());
            appendBody(html, http.responseBody());
        }
        html.append("</pre></div></div>\n");
    }

    private static void appendHeaders(StringBuilder html, Map<String, List<String>> headers) {
        if (headers == null) {
            return;
        }
        headers.forEach((name, values) -> html.append(esc(name + ": " + String.join(", ", values == null ? List.<String>of() : values))).append('\n'));
    }

    private static void appendBody(StringBuilder html, Object body) {
        if (body == null || body instanceof String text && text.isEmpty()) {
            return;
        }
        html.append('\n').append(esc(pretty(body)));
    }

    /** JSON pretty-printed; any other text as it is. */
    static String pretty(Object body) {
        try {
            if (body instanceof String text) {
                String trimmed = text.strip();
                if (!trimmed.startsWith("{") && !trimmed.startsWith("[")) {
                    return text;
                }
                return PRETTY.writeValueAsString(PRETTY.readValue(trimmed, Object.class));
            }
            return PRETTY.writeValueAsString(body);
        } catch (JacksonException notJson) {
            return String.valueOf(body);
        }
    }

    private static void appendSql(StringBuilder html, SqlEvidence sql, Locale locale) {
        html.append("<pre>").append(esc(sql.sql())).append("</pre>\n");
        if (!sql.params().isEmpty()) {
            html.append("<div class=\"sql-params\">")
                    .append(esc(label("evidence.params", locale, compact(sql.params())))).append("</div>\n");
        }
        if (sql.updateCount() != null) {
            html.append("<div>").append(esc(label("evidence.updated", locale,
                    count(sql.updateCount(), "evidence.rows.one", "evidence.rows.other", locale)))).append("</div>\n");
            return;
        }
        if (sql.rows() == null) {
            return;
        }
        if (sql.rows().isEmpty()) {
            html.append("<div>").append(label("evidence.noRows", locale)).append("</div>\n");
            return;
        }
        Set<String> columns = new LinkedHashSet<>();
        sql.rows().forEach(row -> columns.addAll(row.keySet()));
        html.append("<table class=\"rows\"><tr>");
        columns.forEach(column -> html.append("<th>").append(esc(column)).append("</th>"));
        html.append("</tr>\n");
        for (Map<String, Object> row : sql.rows()) {
            html.append("<tr>");
            for (String column : columns) {
                html.append("<td>").append(row.containsKey(column) ? esc(String.valueOf(row.get(column))) : "")
                        .append("</td>");
            }
            html.append("</tr>\n");
        }
        html.append("</table>\n");
        int total = sql.totalRows() != null ? sql.totalRows() : sql.rows().size();
        int more = total - sql.rows().size();
        if (more > 0) {
            html.append("<div class=\"more\">").append(esc(label("evidence.moreRows", locale, more)))
                    .append("</div>\n");
        }
    }

    private static String commandSummary(CommandEvidence command, Locale locale) {
        String summary = label("evidence.command", locale) + " · " + command.command() + " · ";
        if (command.host() != null) {
            summary += label("evidence.command.onHost", locale, command.host()) + " · ";
        }
        if (command.exitCode() == null) {
            return summary + label("evidence.command.notStarted", locale);
        }
        if (Boolean.TRUE.equals(command.timedOut())) {
            return summary + label("evidence.command.timedOut", locale,
                    duration(command.durationMillis() == null ? 0 : command.durationMillis(), locale));
        }
        return summary + label("evidence.command.exit", locale, String.valueOf(command.exitCode())) + " · "
                + duration(command.durationMillis() == null ? 0 : command.durationMillis(), locale);
    }

    private static String functionSummary(FunctionEvidence call, Locale locale) {
        String summary = label("evidence.function", locale) + " · " + call.function();
        if (call.field() != null) {
            summary += " · " + call.field();
        }
        if (call.timedOut()) {
            return summary + " · " + label("evidence.function.timedOut", locale, duration(call.durationMillis(), locale));
        }
        return summary + " · " + duration(call.durationMillis(), locale)
                + (call.error() != null ? " · " + label("evidence.function.failed", locale) : "");
    }

    private static void appendFunction(StringBuilder html, FunctionEvidence call, Locale locale) {
        html.append("<div class=\"dn\">").append(esc(call.function()));
        if (call.file() != null) {
            html.append(" · ").append(esc(label("evidence.function.file", locale, call.file())));
        }
        html.append(" · ").append(esc(duration(call.durationMillis(), locale))).append("</div>\n");
        if (call.field() != null) {
            html.append("<div class=\"more\">").append(esc(call.field())).append(" ← </div><pre>")
                    .append(esc(call.expression() == null ? "" : call.expression())).append("</pre>\n");
        }
        if (!call.args().isEmpty()) {
            html.append("<div class=\"more\">").append(esc(label("evidence.function.args", locale)))
                    .append("</div><pre>").append(esc(pretty(call.args()))).append("</pre>\n");
        }
        if (call.result() != null) {
            html.append("<div class=\"more\">").append(esc(label("evidence.function.result", locale)))
                    .append("</div><pre>").append(esc(pretty(call.result()))).append("</pre>\n");
        }
        appendStream(html, label("evidence.function.log", locale), call.log());
        if (call.error() != null) {
            appendStream(html, label("evidence.function.error", locale), call.error()
                    + (call.location() != null ? "\n" + label("evidence.function.location", locale, call.location()) : ""));
        }
    }

    private static void appendCommand(StringBuilder html, CommandEvidence command, Locale locale) {
        if (command.argv().isEmpty()) {
            return;
        }
        html.append("<pre>").append(esc(commandLine(command))).append("</pre>\n");
        appendStream(html, label("evidence.command.stdout", locale), command.stdout());
        appendStream(html, label("evidence.command.stderr", locale), command.stderr());
    }

    /** The argv on one line, an argument with spaces (or none) in quotes. */
    static String commandLine(CommandEvidence command) {
        return String.join(" ", command.argv().stream()
                .map(arg -> arg.isEmpty() || arg.chars().anyMatch(Character::isWhitespace) ? "\"" + arg + "\"" : arg)
                .toList());
    }

    private static void appendStream(StringBuilder html, String name, String text) {
        if (text == null || text.isEmpty()) {
            return;
        }
        html.append("<div class=\"more\">").append(esc(name)).append("</div><pre>").append(esc(text))
                .append("</pre>\n");
    }

    private static String fileSummary(FileEvidence file, Locale locale) {
        String summary = label("evidence.file", locale) + " · " + label(operationKey(file), locale) + " · "
                + file.file();
        if (Boolean.FALSE.equals(file.present())) {
            return summary + " · " + label(FileEvidence.DELETE.equals(file.operation())
                    ? "evidence.file.alreadyAbsent" : "evidence.file.notFound", locale);
        }
        if (file.totalRows() != null) {
            summary += " · " + count(file.totalRows(), "evidence.rows.one", "evidence.rows.other", locale);
        }
        if (file.selectedRows() != null) {
            summary += " · " + label("evidence.file.selected", locale, file.selectedRows());
        }
        return summary;
    }

    private static String operationKey(FileEvidence file) {
        return switch (String.valueOf(file.operation())) {
            case FileEvidence.WRITE -> "evidence.file.write";
            case FileEvidence.DELETE -> "evidence.file.delete";
            default -> "evidence.file.read";
        };
    }

    private static void appendFile(StringBuilder html, FileEvidence file, Locale locale) {
        html.append("<div class=\"dn\">").append(esc(file.file()))
                .append(" · ").append(esc(label("evidence.file.folder", locale, file.folder())));
        if (file.size() != null) {
            html.append(" · ").append(esc(label("evidence.file.size", locale, file.size())));
        }
        html.append("</div>\n");
        if (file.header().isEmpty()) {
            return;
        }
        if (file.rows().isEmpty()) {
            html.append("<div>").append(label("evidence.noRows", locale)).append("</div>\n");
        } else {
            html.append("<table class=\"rows\"><tr><th>#</th>");
            file.header().forEach(column -> html.append("<th>").append(esc(column)).append("</th>"));
            html.append("</tr>\n");
            for (FileEvidence.Row row : file.rows()) {
                html.append(row.selected() ? "<tr class=\"selected\">" : "<tr>")
                        .append("<td>").append(row.number()).append("</td>");
                for (String column : file.header()) {
                    Object value = row.values().get(column);
                    html.append("<td>").append(value == null ? "" : esc(String.valueOf(value))).append("</td>");
                }
                html.append("</tr>\n");
            }
            html.append("</table>\n");
        }
        int total = file.totalRows() != null ? file.totalRows() : file.rows().size();
        int more = total - file.rows().size();
        if (more > 0) {
            html.append("<div class=\"more\">").append(esc(label("evidence.moreRows", locale, more)))
                    .append("</div>\n");
        }
    }

    private static void appendLdap(StringBuilder html, LdapEvidence ldap, Locale locale) {
        html.append("<div class=\"dn\">");
        if (ldap.dn() != null) {
            html.append(esc(ldap.dn())).append(" · ");
        }
        html.append(esc(ldap.operation()));
        if (ldap.find() != null) {
            html.append(" · ").append(esc(label("evidence.foundBy", locale, ldap.find())));
        }
        if (ldap.directory() != null) {
            html.append(" · ").append(esc(label("evidence.directory", locale, ldap.directory())));
        }
        if (ldap.present() != null) {
            html.append(" · ").append(label(ldap.present() ? "evidence.present" : "evidence.absent", locale));
        }
        html.append("</div>\n");
        if (ldap.attributes().isEmpty()) {
            return;
        }
        html.append("<table class=\"rows\">\n");
        ldap.attributes().forEach((name, value) -> {
            html.append("<tr><th>").append(esc(name)).append("</th><td>");
            if (value instanceof Collection<?> values) {
                html.append(String.join("<br>", values.stream().map(v -> esc(String.valueOf(v))).toList()));
            } else {
                html.append(esc(String.valueOf(value)));
            }
            html.append("</td></tr>\n");
        });
        html.append("</table>\n");
    }

    static String path(String url) {
        try {
            URI uri = URI.create(url);
            if (uri.getRawPath() == null || uri.getRawPath().isEmpty()) {
                return url;
            }
            return uri.getRawPath() + (uri.getRawQuery() == null ? "" : "?" + uri.getRawQuery());
        } catch (IllegalArgumentException | NullPointerException e) {
            return String.valueOf(url);
        }
    }

    static String count(int n, String oneKey, String otherKey, Locale locale) {
        return label(n == 1 ? oneKey : otherKey, locale, n);
    }

    static String compact(Object value) {
        try {
            return COMPACT.writeValueAsString(value);
        } catch (JacksonException e) {
            return String.valueOf(value);
        }
    }
}
