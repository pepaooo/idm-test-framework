package com.idm.test.engine.functions;

import com.idm.test.engine.spi.Message;
import org.mozilla.javascript.ClassShutter;
import org.mozilla.javascript.Context;
import org.mozilla.javascript.EvaluatorException;
import org.mozilla.javascript.NativeJavaObject;
import org.mozilla.javascript.RhinoException;
import org.mozilla.javascript.ScriptStackElement;
import org.mozilla.javascript.Scriptable;
import org.mozilla.javascript.WrapFactory;

import java.lang.reflect.Modifier;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Which Java classes one trusted call's library code may name: the allow-list and every class the run's JARs
 * define. This is a guardrail, not a sandbox (the approval is the wall).
 * <p>
 * Naming another existing class through a package path fails at once with its name
 * ({@code engine.function.classNotAllowed}), instead of Rhino's silent fallback to a package object. The first
 * refusal is kept, so neither a script's {@code catch} nor a {@code finally} that returns can hide it.
 * <p>
 * An allowed API may return an object of a hidden class (a JDK-internal implementation): {@link #wrapFactory()}
 * wraps it as its nearest visible public type, so it stays usable through its allowed interface or superclass.
 * <p>
 * One call runs on one thread, so this class needs no locking.
 */
final class JavaGuard implements ClassShutter {

    private final JavaClassList javaClasses;
    private final ClassLoader jars;
    private boolean wrapping;
    private Refused refused;

    JavaGuard(JavaClassList javaClasses, ClassLoader jars) {
        this.javaClasses = javaClasses;
        this.jars = jars;
    }

    /** The wrap factory that goes with this guard. */
    WrapFactory wrapFactory() {
        return new VisibleTypeWrapFactory(this);
    }

    /** The first refusal of this call, even if the script went on past it; null when there was none. */
    Refused refused() {
        return refused;
    }

    private Refused classNotAllowed(String name) {
        Refused refusal = new Refused(Message.of("engine.function.classNotAllowed", name),
                location(new EvaluatorException("")));
        if (refused == null) {
            refused = refusal;
        }
        return refusal;
    }

    @Override
    public boolean visibleToScripts(String name) {
        if (allows(name)) {
            return true;
        }
        if (wrapping) {
            // Inside VisibleTypeWrapFactory: this makes Rhino reflect the visible type instead.
            throw new SecurityException(name + " is not in idm.test.functions.java-classes");
        }
        if (fromPackageLookup() && exists(name)) {
            throw classNotAllowed(name);
        }
        return false;
    }

    /** Whether {@code name} is on the allow-list or a class of the JARs. */
    private boolean allows(String name) {
        return javaClasses.allows(name) || jarDefines(name);
    }

    /** Whether {@code type} can stand in for an object of a hidden class: public and allowed. */
    private boolean visible(Class<?> type) {
        return Modifier.isPublic(type.getModifiers()) && allows(type.getName());
    }

    /** The first visible superclass or interface of {@code type}, nearest first; null when there is none. */
    private Class<?> nearestVisible(Class<?> type) {
        Deque<Class<?>> queue = new ArrayDeque<>(List.of(type));
        Set<Class<?>> seen = new HashSet<>();
        while (!queue.isEmpty()) {
            Class<?> next = queue.removeFirst();
            if (!seen.add(next)) {
                continue;
            }
            if (next != type && visible(next)) {
                return next;
            }
            if (next.getSuperclass() != null) {
                queue.addLast(next.getSuperclass());
            }
            queue.addAll(List.of(next.getInterfaces()));
        }
        return null;
    }

    private boolean jarDefines(String name) {
        if (jars == null) {
            return false;
        }
        try {
            return Class.forName(name, false, jars).getClassLoader() == jars;
        } catch (ClassNotFoundException | LinkageError e) {
            return false;
        }
    }

    private static boolean exists(String name) {
        ClassLoader loader = Context.getCurrentContext().getApplicationClassLoader();
        try {
            Class.forName(name, false, loader);
            return true;
        } catch (ClassNotFoundException | LinkageError e) {
            return false;
        }
    }

    /**
     * Whether Rhino asks while resolving a package path such as {@code java.io.File}. It also asks when it
     * reflects a class and when it builds a {@code catch} scope, where a refusal must stay a quiet {@code false}.
     */
    private static boolean fromPackageLookup() {
        return StackWalker.getInstance().walk(frames -> frames.limit(4)
                .anyMatch(frame -> frame.getClassName().equals("org.mozilla.javascript.NativeJavaPackage")));
    }

    /** The innermost library frame, as {@code functions/<file>:<line>}; else the innermost frame; else null. */
    static String location(RhinoException e) {
        ScriptStackElement[] stack = e.getScriptStack();
        for (ScriptStackElement frame : stack) {
            if (frame.fileName != null && frame.fileName.startsWith("functions/")) {
                return frame(frame);
            }
        }
        return stack.length == 0 ? null : frame(stack[0]);
    }

    private static String frame(ScriptStackElement frame) {
        return frame.fileName + ":" + frame.lineNumber;
    }

    /** A refused class. Not a Rhino exception, so a script's {@code catch} cannot swallow it. */
    static final class Refused extends RuntimeException {
        private final transient Message message;
        private final String location;

        Refused(Message message, String location) {
            super(message.key(), null, false, false);
            this.message = message;
            this.location = location;
        }

        Message message() {
            return message;
        }

        String location() {
            return location;
        }
    }

    /**
     * Wraps a Java object whose own class is not visible as its nearest visible public type: the method's
     * declared type when that is visible, else the first visible superclass or interface. So
     * {@code java.util.List.of(1, 2)}, an {@code ImmutableCollections$ListN}, is usable as a {@code List} under
     * an allow-list that names only {@code java.util.List}. Rhino's own {@code List} and {@code Map} wrappers
     * name the concrete class as their type, which would defeat the fallback, so such an object is wrapped as
     * a plain Java object of the visible type.
     */
    private static final class VisibleTypeWrapFactory extends WrapFactory {

        private final JavaGuard guard;

        private VisibleTypeWrapFactory(JavaGuard guard) {
            this.guard = guard;
            // A String, number, boolean or char a Java method returns becomes the JS primitive, whatever the
            // allow-list says: it is a value, not an object to call methods on.
            setJavaPrimitiveWrap(false);
        }

        @Override
        public Scriptable wrapAsJavaObject(Context cx, Scriptable scope, Object javaObject, Class<?> staticType) {
            Class<?> type = javaObject.getClass();
            if (guard.allows(type.getName())) {
                return super.wrapAsJavaObject(cx, scope, javaObject, staticType);
            }
            Class<?> view = staticType != null && staticType.isInstance(javaObject) && guard.visible(staticType)
                    ? staticType : guard.nearestVisible(type);
            if (view == null) {
                throw guard.classNotAllowed(type.getName());
            }
            guard.wrapping = true;
            try {
                return new NativeJavaObject(scope, javaObject, view);
            } catch (SecurityException e) {
                throw guard.classNotAllowed(type.getName());
            } finally {
                guard.wrapping = false;
            }
        }
    }
}
