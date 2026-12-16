package com.idm.test.engine.functions;

import com.idm.test.engine.ValidationException;
import com.idm.test.engine.expr.ExpressionEvaluator;
import com.idm.test.engine.spi.Message;
import org.mozilla.javascript.CompilerEnvirons;
import org.mozilla.javascript.Context;
import org.mozilla.javascript.EvaluatorException;
import org.mozilla.javascript.Parser;
import org.mozilla.javascript.Script;
import org.mozilla.javascript.Scriptable;
import org.mozilla.javascript.ast.AstNode;
import org.mozilla.javascript.ast.AstRoot;
import org.mozilla.javascript.ast.FunctionNode;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;

/**
 * The user's JavaScript functions: the files under {@code functions/}, parsed and compiled once.
 * <p>
 * Loading never runs a file; it only parses and compiles it. A function is a top-level
 * {@code function name(...) {}} declaration; nested functions, arrow functions and variables are
 * not exported. {@link #defineIn} is the only place a file's top level runs.
 * <p>
 * A library is immutable and the compiled scripts are reusable across Contexts and threads.
 */
public final class FunctionLibrary {

    private static final FunctionLibrary EMPTY =
            new FunctionLibrary(List.of(), Map.of(), Map.of(), List.of());

    /** Names a user function may not take: the built-in helpers and the variables a trusted call sees. */
    private static final Set<String> RESERVED;

    static {
        Set<String> reserved = new HashSet<>(ExpressionEvaluator.HELPERS);
        reserved.add("settings");
        reserved.add("console");
        RESERVED = Set.copyOf(reserved);
    }

    private final List<FunctionSource> sources;
    private final Map<String, String> fileOf;
    private final Map<String, List<String>> parameters;
    private final List<Script> scripts;

    private FunctionLibrary(List<FunctionSource> sources, Map<String, String> fileOf,
                            Map<String, List<String>> parameters, List<Script> scripts) {
        this.sources = sources;
        this.fileOf = fileOf;
        this.parameters = parameters;
        this.scripts = scripts;
    }

    public static FunctionLibrary empty() {
        return EMPTY;
    }

    /** @throws ValidationException for a file that is not UTF-8, does not compile, or names a function badly */
    public static FunctionLibrary load(List<FunctionSource> sources) {
        List<FunctionSource> sorted = new ArrayList<>(sources);
        sorted.sort(Comparator.comparing(FunctionSource::name));
        Map<String, String> fileOf = new LinkedHashMap<>();
        Map<String, List<String>> parameters = new LinkedHashMap<>();
        List<Script> scripts = new ArrayList<>();

        Context cx = Context.enter();
        try {
            cx.setLanguageVersion(Context.VERSION_ES6);
            cx.setOptimizationLevel(-1);
            for (FunctionSource source : sorted) {
                String text = decode(source);
                String sourceName = "functions/" + source.name();
                scripts.add(compile(cx, text, source.name(), sourceName));
                for (FunctionNode function : topLevelFunctions(cx, text, sourceName)) {
                    String name = function.getName();
                    if (RESERVED.contains(name)) {
                        throw problem(source.name(), "validation.functions.reserved", name, source.name());
                    }
                    String other = fileOf.get(name);
                    if (other != null && !other.equals(source.name())) {
                        throw problem(source.name(), "validation.functions.duplicate", name, other, source.name());
                    }
                    fileOf.put(name, source.name());
                    List<String> names = new ArrayList<>();
                    for (AstNode param : function.getParams()) {
                        names.add(param.toSource());
                    }
                    parameters.put(name, List.copyOf(names));
                }
            }
        } finally {
            Context.exit();
        }
        return new FunctionLibrary(List.copyOf(sorted), fileOf, parameters, List.copyOf(scripts));
    }

    /** The names of the library's functions, sorted. */
    public Set<String> functionNames() {
        return new TreeSet<>(fileOf.keySet());
    }

    /** The file that declares {@code function}, for example {@code hr/ids.js}. */
    public Optional<String> fileOf(String function) {
        return Optional.ofNullable(fileOf.get(function));
    }

    /** The declared parameter names of {@code function}, in order; empty for an unknown function. */
    public List<String> parameterNames(String function) {
        return parameters.getOrDefault(function, List.of());
    }

    /** The files of the library, sorted by name. */
    public List<FunctionSource> sources() {
        return sources;
    }

    /**
     * Runs every file's top level in {@code scope}, which defines the functions there. The caller has
     * entered {@code cx}, in interpreted mode.
     */
    public void defineIn(Context cx, Scriptable scope) {
        for (Script script : scripts) {
            script.exec(cx, scope);
        }
    }

    private static String decode(FunctionSource source) {
        try {
            String text = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(source.bytes()))
                    .toString();
            return text.startsWith("﻿") ? text.substring(1) : text;
        } catch (CharacterCodingException e) {
            throw problem(source.name(), "validation.functions.encoding", source.name());
        }
    }

    private static Script compile(Context cx, String text, String file, String sourceName) {
        try {
            return cx.compileString(text, sourceName, 1, null);
        } catch (EvaluatorException e) {
            throw problem(file, "validation.functions.syntax", file, e.lineNumber(), e.details());
        }
    }

    private static List<FunctionNode> topLevelFunctions(Context cx, String text, String sourceName) {
        CompilerEnvirons env = new CompilerEnvirons();
        env.initFromContext(cx);
        AstRoot root = new Parser(env).parse(text, sourceName, 1);
        List<FunctionNode> functions = new ArrayList<>();
        for (org.mozilla.javascript.Node child : root) {
            if (child instanceof FunctionNode function
                    && function.getFunctionType() == FunctionNode.FUNCTION_STATEMENT) {
                functions.add(function);
            }
        }
        return functions;
    }

    private static ValidationException problem(String file, String key, Object... args) {
        return new ValidationException("functions/" + file, Message.of(key, args));
    }
}
