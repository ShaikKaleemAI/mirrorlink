import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.jar.*;
import org.objectweb.asm.*;
import org.objectweb.asm.tree.*;

/**
 * Rewrites Java 8 lambdas into ordinary classes. The WebRTC library uses them, and the dex tool
 * available here (dalvik-exchange) cannot translate them for Android 7.
 * Usage: java Desugar out-directory input.jar
 */
public class Desugar implements Opcodes {
    static Path out;

    public static void main(String[] args) throws Exception {
        out = Paths.get(args[0]);
        Map<String, ClassNode> classes = new LinkedHashMap<>();
        try (JarFile jar = new JarFile(args[1])) {
            for (JarEntry e : Collections.list(jar.entries())) {
                if (!e.getName().endsWith(".class")) continue;
                ClassNode c = new ClassNode();
                new ClassReader(jar.getInputStream(e)).accept(c, 0);
                classes.put(c.name, c);
            }
        }
        usePhoneAudio(classes.get("org/webrtc/audio/WebRtcAudioRecord"));
        useVideoChip(classes.get("org/webrtc/HardwareVideoEncoderFactory"));
        int total = 0;
        for (ClassNode c : classes.values()) {
            int n = 0;
            for (MethodNode m : c.methods) {
                for (AbstractInsnNode i : m.instructions.toArray()) {
                    if (!(i instanceof InvokeDynamicInsnNode)) continue;
                    InvokeDynamicInsnNode d = (InvokeDynamicInsnNode) i;
                    if (!d.bsm.getOwner().equals("java/lang/invoke/LambdaMetafactory")) throw new IllegalStateException("unsupported " + d.bsm);
                    String name = c.name + "$$Lambda" + n++;
                    Handle impl = (Handle) d.bsmArgs[1];
                    open(classes.get(impl.getOwner()), impl);
                    write(name, lambda(name, d, impl));
                    m.instructions.set(d, new MethodInsnNode(INVOKESTATIC, name, "create",
                            Type.getMethodDescriptor(Type.getReturnType(d.desc).equals(Type.VOID_TYPE) ? Type.VOID_TYPE : Type.getReturnType(d.desc), Type.getArgumentTypes(d.desc)), false));
                }
            }
            total += n;
        }
        for (ClassNode c : classes.values()) {
            ClassWriter w = new ClassWriter(0);
            c.accept(w);
            write(c.name, w.toByteArray());
        }
        System.out.println("rewrote " + total + " lambdas");
    }

    /** WebRTC only knows how to record the microphone; give it the phone's playback instead (see PhoneAudio) */
    static void usePhoneAudio(ClassNode recorder) {
        int replaced = 0;
        for (MethodNode m : recorder.methods) {
            if (!m.name.equals("createAudioRecordOnMOrHigher") && !m.name.equals("createAudioRecordOnLowerThanM")) continue;
            if (!m.desc.equals("(IIIII)Landroid/media/AudioRecord;")) throw new IllegalStateException(m.desc);
            m.instructions.clear(); m.tryCatchBlocks.clear(); m.localVariables = null;
            for (int slot = 1; slot <= 4; slot++) m.instructions.add(new VarInsnNode(ILOAD, slot)); // all but the audio source
            m.instructions.add(new MethodInsnNode(INVOKESTATIC, "app/mirrorlink/PhoneAudio", "create", "(IIII)Landroid/media/AudioRecord;", false));
            m.instructions.add(new InsnNode(ARETURN));
            m.maxStack = 4;
            replaced++;
        }
        // fail the build rather than ship an app that could open the microphone
        if (replaced != 2) throw new IllegalStateException("audio recorder has changed");
    }

    /** accept any phone's video chip (see Video.hardware), not only the few names the library knows */
    static void useVideoChip(ClassNode factory) {
        int replaced = 0;
        for (MethodNode m : factory.methods) {
            if (!m.name.equals("isHardwareSupportedInCurrentSdkVp8") && !m.name.equals("isHardwareSupportedInCurrentSdkH264")) continue;
            if (!m.desc.equals("(Landroid/media/MediaCodecInfo;)Z")) throw new IllegalStateException(m.desc);
            m.instructions.clear(); m.tryCatchBlocks.clear(); m.localVariables = null;
            m.instructions.add(new VarInsnNode(ALOAD, 1));
            m.instructions.add(new MethodInsnNode(INVOKESTATIC, "app/mirrorlink/Video", "hardware", "(Landroid/media/MediaCodecInfo;)Z", false));
            m.instructions.add(new InsnNode(IRETURN));
            m.maxStack = 1;
            replaced++;
        }
        if (replaced != 2) throw new IllegalStateException("video encoder list has changed");
    }

    static void write(String name, byte[] data) throws IOException {
        Path p = out.resolve(name + ".class");
        Files.createDirectories(p.getParent());
        Files.write(p, data);
    }

    /** the generated class sits beside the caller, so private targets must become reachable */
    static void open(ClassNode owner, Handle impl) {
        if (owner == null) return;
        for (MethodNode m : owner.methods) {
            if (!m.name.equals(impl.getName()) || !m.desc.equals(impl.getDesc()) || (m.access & ACC_PRIVATE) == 0) continue;
            m.access &= ~ACC_PRIVATE;
            if ((owner.access & ACC_INTERFACE) != 0) m.access |= ACC_PUBLIC;
            // calls to it inside the owner were "special" calls while it was private
            for (MethodNode other : owner.methods)
                for (AbstractInsnNode i : other.instructions.toArray())
                    if (i.getOpcode() == INVOKESPECIAL) {
                        MethodInsnNode call = (MethodInsnNode) i;
                        if (call.owner.equals(owner.name) && call.name.equals(m.name) && call.desc.equals(m.desc))
                            call.setOpcode((owner.access & ACC_INTERFACE) != 0 ? INVOKEINTERFACE : INVOKEVIRTUAL);
                    }
        }
    }

    static byte[] lambda(String name, InvokeDynamicInsnNode d, Handle impl) {
        Type[] captured = Type.getArgumentTypes(d.desc);
        String iface = Type.getReturnType(d.desc).getInternalName();
        ClassWriter w = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        w.visit(V1_7, ACC_FINAL | ACC_SYNTHETIC, name, null, "java/lang/Object", new String[] { iface });
        for (int i = 0; i < captured.length; i++) w.visitField(ACC_PRIVATE | ACC_FINAL, "a" + i, captured[i].getDescriptor(), null, null).visitEnd();

        String ctor = Type.getMethodDescriptor(Type.VOID_TYPE, captured);
        MethodVisitor m = w.visitMethod(0, "<init>", ctor, null, null);
        m.visitVarInsn(ALOAD, 0);
        m.visitMethodInsn(INVOKESPECIAL, "java/lang/Object", "<init>", "()V", false);
        for (int i = 0, slot = 1; i < captured.length; slot += captured[i].getSize(), i++) {
            m.visitVarInsn(ALOAD, 0);
            m.visitVarInsn(captured[i].getOpcode(ILOAD), slot);
            m.visitFieldInsn(PUTFIELD, name, "a" + i, captured[i].getDescriptor());
        }
        m.visitInsn(RETURN); m.visitMaxs(0, 0);

        m = w.visitMethod(ACC_STATIC, "create", Type.getMethodDescriptor(Type.getReturnType(d.desc), captured), null, null);
        m.visitTypeInsn(NEW, name);
        m.visitInsn(DUP);
        for (int i = 0, slot = 0; i < captured.length; slot += captured[i].getSize(), i++) m.visitVarInsn(captured[i].getOpcode(ILOAD), slot);
        m.visitMethodInsn(INVOKESPECIAL, name, "<init>", ctor, false);
        m.visitInsn(ARETURN); m.visitMaxs(0, 0);

        Type sam = (Type) d.bsmArgs[0];
        List<Type> shapes = new ArrayList<>(List.of(sam));
        if (d.bsm.getName().equals("altMetafactory")) {
            int flags = (Integer) d.bsmArgs[3], at = 4;
            if ((flags & 2) != 0) at += 1 + (Integer) d.bsmArgs[at]; // marker interfaces
            if ((flags & 4) != 0) for (int i = 0, k = (Integer) d.bsmArgs[at++]; i < k; i++) shapes.add((Type) d.bsmArgs[at++]);
        }
        boolean isStatic = impl.getTag() == H_INVOKESTATIC, isNew = impl.getTag() == H_NEWINVOKESPECIAL;
        List<Type> wanted = new ArrayList<>(List.of(Type.getArgumentTypes(impl.getDesc())));
        if (!isStatic && !isNew) wanted.add(0, Type.getObjectType(impl.getOwner()));
        Type result = isNew ? Type.getObjectType(impl.getOwner()) : Type.getReturnType(impl.getDesc());

        for (Type shape : shapes) {
            m = w.visitMethod(ACC_PUBLIC, d.name, shape.getDescriptor(), null, null);
            if (isNew) { m.visitTypeInsn(NEW, impl.getOwner()); m.visitInsn(DUP); }
            int at = 0;
            for (int i = 0; i < captured.length; i++, at++) {
                m.visitVarInsn(ALOAD, 0);
                m.visitFieldInsn(GETFIELD, name, "a" + i, captured[i].getDescriptor());
                adapt(m, captured[i], wanted.get(at));
            }
            Type[] params = shape.getArgumentTypes();
            for (int i = 0, slot = 1; i < params.length; slot += params[i].getSize(), i++, at++) {
                m.visitVarInsn(params[i].getOpcode(ILOAD), slot);
                adapt(m, params[i], wanted.get(at));
            }
            int op = isStatic ? INVOKESTATIC : impl.getTag() == H_INVOKEINTERFACE ? INVOKEINTERFACE
                    : isNew ? INVOKESPECIAL : impl.isInterface() ? INVOKEINTERFACE : INVOKEVIRTUAL;
            m.visitMethodInsn(op, impl.getOwner(), impl.getName(), impl.getDesc(), impl.isInterface());
            Type back = shape.getReturnType();
            if (back.getSort() == Type.VOID) { if (result.getSort() != Type.VOID) m.visitInsn(result.getSize() == 2 ? POP2 : POP); }
            else adapt(m, result, back);
            m.visitInsn(back.getOpcode(IRETURN)); m.visitMaxs(0, 0);
        }
        w.visitEnd();
        return w.toByteArray();
    }

    static final String[] BOX = { null, "Boolean", "Character", "Byte", "Short", "Integer", "Float", "Long", "Double" };

    static boolean object(Type t) { return t.getSort() == Type.OBJECT || t.getSort() == Type.ARRAY; }

    static void adapt(MethodVisitor m, Type from, Type to) {
        if (from.equals(to)) return;
        if (object(from) && object(to)) { if (!to.getInternalName().equals("java/lang/Object")) m.visitTypeInsn(CHECKCAST, to.getInternalName()); return; }
        if (!object(from) && object(to)) {
            String box = "java/lang/" + BOX[from.getSort()];
            m.visitMethodInsn(INVOKESTATIC, box, "valueOf", "(" + from.getDescriptor() + ")L" + box + ";", false);
            return;
        }
        if (object(from)) {
            int sort = to.getSort();
            String box = "java/lang/" + BOX[sort];
            m.visitTypeInsn(CHECKCAST, box);
            m.visitMethodInsn(INVOKEVIRTUAL, box, to.getClassName() + "Value", "()" + to.getDescriptor(), false);
            return;
        }
        if (to.getSort() == Type.LONG) m.visitInsn(I2L);
        else if (to.getSort() == Type.FLOAT) m.visitInsn(from.getSort() == Type.LONG ? L2F : I2F);
        else if (to.getSort() == Type.DOUBLE) m.visitInsn(from.getSort() == Type.LONG ? L2D : from.getSort() == Type.FLOAT ? F2D : I2D);
    }
}
