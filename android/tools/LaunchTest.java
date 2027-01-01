import java.io.*;
import java.lang.reflect.*;
import java.lang.reflect.Proxy;
import org.objectweb.asm.Type;
import java.net.*;
import java.nio.file.*;
import java.util.*;
import java.util.jar.*;
import org.objectweb.asm.*;
import org.objectweb.asm.tree.*;

/**
 * Runs the app's screens on a computer, against a stand-in for Android made from android.jar, so that a
 * mistake that would close the app as it opens is caught here. Like Android, it refuses a view added twice.
 * It is not a phone: screen capture, streaming and touch are not covered.
 * Usage: java LaunchTest android.jar app-classes-directory
 */
public class LaunchTest extends ClassLoader {
    static final Map<Object, Object> PARENT = new IdentityHashMap<>();
    static int sdk;
    final JarFile android;
    final Path app;

    LaunchTest(String jar, String dir) throws IOException {
        super(LaunchTest.class.getClassLoader());
        android = new JarFile(jar);
        app = Paths.get(dir);
    }

    /* ---- called from the rewritten Android classes ---- */
    public static void add(Object group, Object child) {
        if (child == null) throw new IllegalArgumentException("Cannot add a null child view");
        if (PARENT.put(child, group) != null) throw new IllegalStateException("The specified child already has a parent: " + child.getClass().getSimpleName());
    }

    public static void clear(Object group) { PARENT.values().removeIf(p -> p == group); }

    public static Object make(Class<?> type) throws Exception {
        if (type == String.class || type == CharSequence.class) return "";
        if (type.isArray()) return Array.newInstance(type.getComponentType(), 0);
        if (type.isInterface()) return Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] { type }, (p, m, a) -> {
            Class<?> r = m.getReturnType();
            if (a != null && a.length > 1 && m.getName().startsWith("get")) return a[a.length - 1]; // a stored value's default
            if (m.getName().equals("toString")) return "";
            if (r == boolean.class) return false;
            if (r == char.class) return ' ';
            if (r.isPrimitive()) return r == void.class ? null : (Object) 0;
            return r == p.getClass() || r.isAssignableFrom(p.getClass()) ? p : r == String.class ? null : make(r);
        });
        if (Modifier.isAbstract(type.getModifiers()) || !type.getName().startsWith("android.")) return null;
        Field f = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe");
        f.setAccessible(true);
        return Class.forName("sun.misc.Unsafe").getMethod("allocateInstance", Class.class).invoke(f.get(null), type);
    }

    @Override protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
        if (!name.startsWith("android.") && !name.startsWith("app.")) return super.loadClass(name, resolve);
        Class<?> c = findLoadedClass(name);
        if (c != null) return c;
        String path = name.replace('.', '/') + ".class";
        try {
            byte[] b = name.startsWith("app.") ? Files.readAllBytes(app.resolve(path))
                    : fake(android.getInputStream(Objects.requireNonNull(android.getEntry(path), path)).readAllBytes());
            return defineClass(name, b, 0, b.length);
        } catch (Exception e) { throw new ClassNotFoundException(name, e); }
    }

    /** replace every "throw new RuntimeException("Stub!")" with a harmless return */
    static byte[] fake(byte[] in) {
        ClassNode c = new ClassNode();
        new ClassReader(in).accept(c, 0);
        for (MethodNode m : c.methods) {
            Type result = Type.getReturnType(m.desc);
            if (c.name.equals("android/view/ViewGroup") && (m.name.equals("addView") || m.name.startsWith("removeAll"))) {
                m.instructions.clear();
                m.instructions.add(new VarInsnNode(Opcodes.ALOAD, 0));
                if (m.name.equals("addView")) m.instructions.add(new VarInsnNode(Opcodes.ALOAD, 1));
                m.instructions.add(new MethodInsnNode(Opcodes.INVOKESTATIC, "LaunchTest", m.name.equals("addView") ? "add" : "clear",
                        m.name.equals("addView") ? "(Ljava/lang/Object;Ljava/lang/Object;)V" : "(Ljava/lang/Object;)V", false));
                m.instructions.add(new InsnNode(Opcodes.RETURN));
                continue;
            }
            for (AbstractInsnNode i : m.instructions.toArray()) {
                if (i.getOpcode() != Opcodes.NEW || !((TypeInsnNode) i).desc.equals("java/lang/RuntimeException")) continue;
                while (i.getNext() != null) m.instructions.remove(i.getNext());
                InsnList out = answer(result);
                m.instructions.insert(i, out);
                m.instructions.remove(i);
                break;
            }
        }
        if ((c.access & Opcodes.ACC_INTERFACE) == 0) { // e.g. PackageManager: give its abstract methods an answer too
            c.access &= ~Opcodes.ACC_ABSTRACT;
            for (MethodNode m : c.methods)
                if ((m.access & Opcodes.ACC_ABSTRACT) != 0) { m.access &= ~Opcodes.ACC_ABSTRACT; m.instructions.add(answer(Type.getReturnType(m.desc))); }
        }
        if (c.name.equals("android/os/Build$VERSION"))
            for (FieldNode f : c.fields) if (f.name.equals("SDK_INT")) f.access &= ~Opcodes.ACC_FINAL;
        ClassWriter w = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        c.accept(w);
        return w.toByteArray();
    }

    /** return "nothing": zero, false, an empty string or a fresh stand-in object */
    static InsnList answer(Type result) {
        InsnList out = new InsnList();
        switch (result.getSort()) {
            case Type.VOID: out.add(new InsnNode(Opcodes.RETURN)); break;
            case Type.LONG: out.add(new InsnNode(Opcodes.LCONST_0)); out.add(new InsnNode(Opcodes.LRETURN)); break;
            case Type.FLOAT: out.add(new InsnNode(Opcodes.FCONST_1)); out.add(new InsnNode(Opcodes.FRETURN)); break;
            case Type.DOUBLE: out.add(new InsnNode(Opcodes.DCONST_0)); out.add(new InsnNode(Opcodes.DRETURN)); break;
            case Type.OBJECT: case Type.ARRAY:
                out.add(new LdcInsnNode(result));
                out.add(new MethodInsnNode(Opcodes.INVOKESTATIC, "LaunchTest", "make", "(Ljava/lang/Class;)Ljava/lang/Object;", false));
                out.add(new TypeInsnNode(Opcodes.CHECKCAST, result.getInternalName()));
                out.add(new InsnNode(Opcodes.ARETURN)); break;
            default: out.add(new InsnNode(Opcodes.ICONST_0)); out.add(new InsnNode(Opcodes.IRETURN));
        }
        return out;
    }

    static void call(Object o, String method, Class<?> type, Object arg) throws Throwable {
        Method m = type == null ? o.getClass().getDeclaredMethod(method) : o.getClass().getDeclaredMethod(method, type);
        m.setAccessible(true);
        try { if (type == null) m.invoke(o); else m.invoke(o, arg); }
        catch (InvocationTargetException e) { throw e.getCause(); }
    }

    public static void main(String[] args) {
        int failures = 0;
        for (int version : new int[] { 24, 26, 29, 33, 34, 35 }) {
            try {
                PARENT.clear();
                LaunchTest l = new LaunchTest(args[0], args[1]);
                l.loadClass("android.os.Build$VERSION").getField("SDK_INT").setInt(null, version);
                Class<?> bundle = l.loadClass("android.os.Bundle");
                Object main = l.loadClass("app.mirrorlink.MainActivity").getConstructor().newInstance();
                call(main, "onCreate", bundle, null);
                call(main, "onResume", null, null);
                call(main, "onPause", null, null);
                // the screen an out-of-date copy shows, and coming back to it
                Field f = main.getClass().getDeclaredField("updater");
                f.setAccessible(true);
                Object updater = f.get(main);
                call(updater, "block", null, null);
                call(updater, "block", null, null);
                System.out.println("PASS update screen opens on Android API " + version);
                System.out.println("PASS app opens on Android API " + version);
                call(l.loadClass("app.mirrorlink.WebActivity").getConstructor().newInstance(), "onCreate", bundle, null);
                System.out.println("PASS connect screen opens on Android API " + version);
            } catch (Throwable e) {
                failures++;
                System.out.println("FAIL app closes on opening (API " + version + "): " + e);
                for (StackTraceElement s : e.getStackTrace()) if (s.getClassName().startsWith("app.")) { System.out.println("     at " + s); break; }
            }
        }
        System.exit(failures == 0 ? 0 : 1);
    }
}
