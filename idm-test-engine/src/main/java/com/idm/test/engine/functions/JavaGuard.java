package com.idm.test.engine.functions;

import com.idm.test.engine.spi.Message;
import org.mozilla.javascript.BaseFunction;
import org.mozilla.javascript.ClassShutter;
import org.mozilla.javascript.Context;
import org.mozilla.javascript.EvaluatorException;
import org.mozilla.javascript.Function;
import org.mozilla.javascript.NativeJavaArray;
import org.mozilla.javascript.NativeJavaClass;
import org.mozilla.javascript.NativeJavaList;
import org.mozilla.javascript.NativeJavaMap;
import org.mozilla.javascript.NativeJavaObject;
import org.mozilla.javascript.RhinoException;
import org.mozilla.javascript.ScriptRuntime;
import org.mozilla.javascript.ScriptStackElement;
import org.mozilla.javascript.Scriptable;
import org.mozilla.javascript.ScriptableObject;
import org.mozilla.javascript.Symbol;
import org.mozilla.javascript.Undefined;
import org.mozilla.javascript.WrapFactory;

import java.lang.reflect.Modifier;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Decides what Java one trusted call's scripts may reach, and who may reach it.
 * <p>
 * <strong>Which classes:</strong> the allow-list and every class the run's JARs define. Naming another
 * existing class through a package path fails at once with its name ({@code engine.function.classNotAllowed}),
 * instead of Rhino's silent fallback to a package object.
 * <p>
 * <strong>Which code:</strong> only library code, that is code whose innermost script frame comes from a
 * library file ({@code functions/…}). The expression of a {@code js:{ }} value is scenario code, which the
 * approval does not cover, so its own frames (and the callbacks it passes to a library function) are refused
 * Java and {@code settings} as in pure mode ({@code engine.function.expressionUsesJava}). The check sits on
 * every way in: a package lookup, every member access on a Java object, class, list, map or array, and every
 * Java value Rhino wraps for a script. The first refusal is kept, so a script's {@code finally} cannot hide it.
 * <p>
 * One call runs on one thread, so this class needs no locking.
 */
final class JavaGuard implements ClassShutter {

    private static final String LIBRARY_PREFIX = "functions/";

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
        return new GuardedWrapFactory(this);
    }

    /** The global functions that reach Java by themselves; only library code may call them. */
    private static final List<String> JAVA_GLOBALS = List.of("JavaAdapter", "JavaImporter", "getClass");

    /** Puts the frame check in front of {@link #JAVA_GLOBALS} in {@code scope}. */
    void guardGlobals(Scriptable scope) {
        for (String name : JAVA_GLOBALS) {
            if (ScriptableObject.getProperty(scope, name) instanceof Function target) {
                GuardedFunction guarded = new GuardedFunction(this, target, name);
                ScriptRuntime.setFunctionProtoAndParent(guarded, Context.getCurrentContext(), scope);
                ScriptableObject.defineProperty(scope, name, guarded, ScriptableObject.DONTENUM);
            }
        }
    }

    /** The first refusal of this call, even if the script went on past it; null when there was none. */
    Refused refused() {
        return refused;
    }

    /** Refuses unless the innermost script frame is library code; Java code with no script frame passes. */
    void requireLibraryFrame() {
        String frame = expressionFrame();
        if (frame != null) {
            throw refuse(new Refused(Message.of("engine.function.expressionUsesJava"), frame));
        }
    }

    /** The innermost script frame as {@code file:line} when it is not library code; null when it is, or none. */
    private static String expressionFrame() {
        ScriptStackElement[] stack = new EvaluatorException("").getScriptStack();
        if (stack.length > 0 && (stack[0].fileName == null || !stack[0].fileName.startsWith(LIBRARY_PREFIX))) {
            return frame(stack[0]);
        }
        return null;
    }

    private Refused refuse(Refused refusal) {
        if (refused == null) {
            refused = refusal;
        }
        return refusal;
    }

    @Override
    public boolean visibleToScripts(String name) {
        if (wrapping) {
            // Inside GuardedWrapFactory: a refusal makes Rhino reflect the visible type instead.
            if (allows(name)) {
                return true;
            }
            throw new SecurityException(name + " is not in idm.test.functions.java-classes");
        }
        boolean lookup = fromPackageLookup();
        if (lookup) {
            requireLibraryFrame();
        } else if (expressionFrame() != null) {
            // Rhino builds a catch scope in expression code: expose no Java exception there.
            return false;
        }
        if (allows(name)) {
            return true;
        }
        if (lookup && exists(name)) {
            throw refuse(new Refused(Message.of("engine.function.classNotAllowed", name),
                    location(new EvaluatorException(""))));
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
     * reflects a class and when it builds a {@code catch} scope.
     */
    private static boolean fromPackageLookup() {
        return StackWalker.getInstance().walk(frames -> frames.limit(4)
                .anyMatch(frame -> frame.getClassName().equals("org.mozilla.javascript.NativeJavaPackage")));
    }

    /** The innermost library frame, as {@code functions/<file>:<line>}; else the innermost frame; else null. */
    static String location(RhinoException e) {
        ScriptStackElement[] stack = e.getScriptStack();
        for (ScriptStackElement frame : stack) {
            if (frame.fileName != null && frame.fileName.startsWith(LIBRARY_PREFIX)) {
                return frame(frame);
            }
        }
        return stack.length == 0 ? null : frame(stack[0]);
    }

    private static String frame(ScriptStackElement frame) {
        return frame.fileName + ":" + frame.lineNumber;
    }

    /**
     * A refused use of Java or {@code settings}. Not a Rhino exception, so a script's {@code catch} cannot
     * swallow it.
     */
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
     * Wraps Java values for scripts: refuses them to expression code, and wraps a Java object whose own class
     * is not visible as its nearest visible public type (the method's declared type when that is visible,
     * else the first visible superclass or interface). So {@code java.util.List.of(1, 2)}, an
     * {@code ImmutableCollections$ListN}, is usable as a {@code List}. Rhino's own {@code List} and {@code Map}
     * wrappers name the concrete class as their type, which would defeat the fallback, so such an object is
     * wrapped as a plain Java object of the visible type.
     */
    private static final class GuardedWrapFactory extends WrapFactory {

        private final JavaGuard guard;

        private GuardedWrapFactory(JavaGuard guard) {
            this.guard = guard;
            // A String, number, boolean or char a Java method returns becomes the JS primitive, whatever the
            // allow-list says: it is a value, not an object to call methods on.
            setJavaPrimitiveWrap(false);
        }

        @Override
        public Object wrap(Context cx, Scriptable scope, Object obj, Class<?> staticType) {
            if (obj != null && obj != Undefined.instance && !(obj instanceof Scriptable)) {
                guard.requireLibraryFrame();
                if (obj.getClass().isArray()) {
                    return new GuardedArray(guard, scope, obj);
                }
            }
            return super.wrap(cx, scope, obj, staticType);
        }

        @Override
        public Scriptable wrapNewObject(Context cx, Scriptable scope, Object obj) {
            if (!(obj instanceof Scriptable)) {
                guard.requireLibraryFrame();
                if (obj.getClass().isArray()) {
                    return new GuardedArray(guard, scope, obj);
                }
            }
            return super.wrapNewObject(cx, scope, obj);
        }

        @Override
        public Scriptable wrapJavaClass(Context cx, Scriptable scope, Class<?> javaClass) {
            guard.requireLibraryFrame();
            return new GuardedClass(guard, scope, javaClass);
        }

        @Override
        public Scriptable wrapAsJavaObject(Context cx, Scriptable scope, Object javaObject, Class<?> staticType) {
            guard.requireLibraryFrame();
            Class<?> type = javaObject.getClass();
            if (guard.allows(type.getName())) {
                if (javaObject instanceof List) {
                    return new GuardedList(guard, scope, javaObject);
                }
                if (javaObject instanceof Map) {
                    return new GuardedMap(guard, scope, javaObject);
                }
                return new GuardedObject(guard, scope, javaObject, staticType);
            }
            Class<?> view = staticType != null && staticType.isInstance(javaObject) && guard.visible(staticType)
                    ? staticType : guard.nearestVisible(type);
            if (view == null) {
                throw classNotAllowed(type);
            }
            guard.wrapping = true;
            try {
                return new GuardedObject(guard, scope, javaObject, view);
            } catch (SecurityException e) {
                throw classNotAllowed(type);
            } finally {
                guard.wrapping = false;
            }
        }

        private Refused classNotAllowed(Class<?> type) {
            return guard.refuse(new Refused(Message.of("engine.function.classNotAllowed", type.getName()),
                    location(new EvaluatorException(""))));
        }
    }

    private static final class GuardedFunction extends BaseFunction {
        private final transient JavaGuard guard;
        private final transient Function target;
        private final String name;

        GuardedFunction(JavaGuard guard, Function target, String name) {
            this.guard = guard;
            this.target = target;
            this.name = name;
        }

        @Override
        public Object call(Context cx, Scriptable scope, Scriptable thisObj, Object[] args) {
            guard.requireLibraryFrame();
            return target.call(cx, scope, thisObj, args);
        }

        @Override
        public Scriptable construct(Context cx, Scriptable scope, Object[] args) {
            guard.requireLibraryFrame();
            return target.construct(cx, scope, args);
        }

        @Override
        public String getFunctionName() {
            return name;
        }
    }

    // The wrappers below check the frame on every read, write and conversion, so a Java value a library
    // function hands to expression code cannot be used there.

    private static final class GuardedObject extends NativeJavaObject {
        private final transient JavaGuard guard;

        GuardedObject(JavaGuard guard, Scriptable scope, Object object, Class<?> type) {
            super(scope, object, type);
            this.guard = guard;
        }

        @Override
        public Object get(String name, Scriptable start) {
            guard.requireLibraryFrame();
            return super.get(name, start);
        }

        @Override
        public Object get(int index, Scriptable start) {
            guard.requireLibraryFrame();
            return super.get(index, start);
        }

        @Override
        public Object get(Symbol key, Scriptable start) {
            guard.requireLibraryFrame();
            return super.get(key, start);
        }

        @Override
        public void put(String name, Scriptable start, Object value) {
            guard.requireLibraryFrame();
            super.put(name, start, value);
        }

        @Override
        public void put(int index, Scriptable start, Object value) {
            guard.requireLibraryFrame();
            super.put(index, start, value);
        }

        @Override
        public Object getDefaultValue(Class<?> hint) {
            guard.requireLibraryFrame();
            return super.getDefaultValue(hint);
        }
    }

    private static final class GuardedClass extends NativeJavaClass {
        private final transient JavaGuard guard;

        GuardedClass(JavaGuard guard, Scriptable scope, Class<?> type) {
            super(scope, type);
            this.guard = guard;
        }

        @Override
        public Object get(String name, Scriptable start) {
            guard.requireLibraryFrame();
            return super.get(name, start);
        }

        @Override
        public void put(String name, Scriptable start, Object value) {
            guard.requireLibraryFrame();
            super.put(name, start, value);
        }

        @Override
        public Object getDefaultValue(Class<?> hint) {
            guard.requireLibraryFrame();
            return super.getDefaultValue(hint);
        }

        @Override
        public Object call(Context cx, Scriptable scope, Scriptable thisObj, Object[] args) {
            guard.requireLibraryFrame();
            return super.call(cx, scope, thisObj, args);
        }

        @Override
        public Scriptable construct(Context cx, Scriptable scope, Object[] args) {
            guard.requireLibraryFrame();
            return super.construct(cx, scope, args);
        }
    }

    private static final class GuardedList extends NativeJavaList {
        private final transient JavaGuard guard;

        GuardedList(JavaGuard guard, Scriptable scope, Object list) {
            super(scope, list);
            this.guard = guard;
        }

        @Override
        public Object get(String name, Scriptable start) {
            guard.requireLibraryFrame();
            return super.get(name, start);
        }

        @Override
        public Object get(int index, Scriptable start) {
            guard.requireLibraryFrame();
            return super.get(index, start);
        }

        @Override
        public Object get(Symbol key, Scriptable start) {
            guard.requireLibraryFrame();
            return super.get(key, start);
        }

        @Override
        public void put(String name, Scriptable start, Object value) {
            guard.requireLibraryFrame();
            super.put(name, start, value);
        }

        @Override
        public void put(int index, Scriptable start, Object value) {
            guard.requireLibraryFrame();
            super.put(index, start, value);
        }

        @Override
        public Object getDefaultValue(Class<?> hint) {
            guard.requireLibraryFrame();
            return super.getDefaultValue(hint);
        }
    }

    private static final class GuardedMap extends NativeJavaMap {
        private final transient JavaGuard guard;

        GuardedMap(JavaGuard guard, Scriptable scope, Object map) {
            super(scope, map);
            this.guard = guard;
        }

        @Override
        public Object get(String name, Scriptable start) {
            guard.requireLibraryFrame();
            return super.get(name, start);
        }

        @Override
        public Object get(int index, Scriptable start) {
            guard.requireLibraryFrame();
            return super.get(index, start);
        }

        @Override
        public Object get(Symbol key, Scriptable start) {
            guard.requireLibraryFrame();
            return super.get(key, start);
        }

        @Override
        public void put(String name, Scriptable start, Object value) {
            guard.requireLibraryFrame();
            super.put(name, start, value);
        }

        @Override
        public void put(int index, Scriptable start, Object value) {
            guard.requireLibraryFrame();
            super.put(index, start, value);
        }

        @Override
        public Object getDefaultValue(Class<?> hint) {
            guard.requireLibraryFrame();
            return super.getDefaultValue(hint);
        }
    }

    private static final class GuardedArray extends NativeJavaArray {
        private final transient JavaGuard guard;

        GuardedArray(JavaGuard guard, Scriptable scope, Object array) {
            super(scope, array);
            this.guard = guard;
        }

        @Override
        public Object get(String name, Scriptable start) {
            guard.requireLibraryFrame();
            return super.get(name, start);
        }

        @Override
        public Object get(int index, Scriptable start) {
            guard.requireLibraryFrame();
            return super.get(index, start);
        }

        @Override
        public Object get(Symbol key, Scriptable start) {
            guard.requireLibraryFrame();
            return super.get(key, start);
        }

        @Override
        public void put(String name, Scriptable start, Object value) {
            guard.requireLibraryFrame();
            super.put(name, start, value);
        }

        @Override
        public void put(int index, Scriptable start, Object value) {
            guard.requireLibraryFrame();
            super.put(index, start, value);
        }

        @Override
        public Object getDefaultValue(Class<?> hint) {
            guard.requireLibraryFrame();
            return super.getDefaultValue(hint);
        }
    }
}
