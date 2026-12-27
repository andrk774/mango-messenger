import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.ZipFile;
import org.objectweb.asm.*;
import static org.objectweb.asm.Opcodes.*;

/**
 * Narrow adapter for the pinned server binary. Keep topic/TTL logic and all other route bodies.
 * assemble.py verifies both source archives before calling this adapter.
 */
public final class ExtendRoutes {
    private static final String PKG = "com/mango/backend/messaging/";
    private static final String ROUTE = "Lio/ktor/server/routing/Route;";
    private static final String SERVICE = "L" + PKG + "ConversationService;";
    private static final String DTO = PKG + "ConversationDto";
    private static final String CTOR =
        "(Ljava/util/UUID;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;ILjava/lang/String;JJI" +
        "Ljava/time/Instant;L" + PKG + "MessageDto;Ljava/time/Instant;Ljava/time/Instant;ZZ)V";
    private int routeCalls, selects, columns, constructors;

    private Object addColumn(Object value, boolean constant) {
        String anchor = "cm.muted_until, cm.is_favourite,";
        if (value instanceof String sql && sql.contains(anchor)) {
            if (constant) columns++;
            else selects++;
            return sql.replace(anchor, anchor + " cm.return_later,");
        }
        return value;
    }

    private byte[] extend(byte[] original, boolean routes) {
        ClassReader reader = new ClassReader(original);
        ClassWriter writer = new ClassWriter(reader, ClassWriter.COMPUTE_MAXS);
        reader.accept(new ClassVisitor(ASM9, writer) {
            @Override public FieldVisitor visitField(int flags, String name, String desc, String sig, Object value) {
                if (!routes && name.equals("CONVERSATION_SELECT")) value = addColumn(value, true);
                return super.visitField(flags, name, desc, sig, value);
            }

            @Override public MethodVisitor visitMethod(int flags, String name, String desc, String sig, String[] exceptions) {
                MethodVisitor original = super.visitMethod(flags, name, desc, sig, exceptions);
                boolean setup = routes && name.equals("messagingRoutes")
                    && desc.equals("(" + ROUTE + SERVICE + "L" + PKG + "MessageService;)V");
                boolean map = !routes && name.equals("mapConversation")
                    && desc.equals("(Ljava/sql/ResultSet;)L" + DTO + ";");
                if (routes && !setup) return original;
                return new MethodVisitor(ASM9, original) {
                    @Override public void visitInsn(int op) {
                        if (setup && op == RETURN) {
                            routeCalls++;
                            super.visitVarInsn(ALOAD, 0); // Route
                            super.visitVarInsn(ALOAD, 1); // ConversationService
                            super.visitMethodInsn(INVOKESTATIC, PKG + "ReminderRouteKt", "registerReturnLater",
                                "(" + ROUTE + SERVICE + ")V", false);
                        }
                        super.visitInsn(op);
                    }

                    @Override public void visitLdcInsn(Object value) {
                        super.visitLdcInsn(routes ? value : addColumn(value, false));
                    }

                    @Override public void visitMethodInsn(int op, String owner, String method, String descriptor, boolean itf) {
                        if (map && op == INVOKESPECIAL && owner.equals(DTO) && method.equals("<init>") && descriptor.equals(CTOR)) {
                            constructors++;
                            super.visitVarInsn(ALOAD, 1); // ResultSet
                            super.visitLdcInsn("return_later");
                            super.visitMethodInsn(INVOKEINTERFACE, "java/sql/ResultSet", "getBoolean", "(Ljava/lang/String;)Z", true);
                            super.visitInsn(SWAP); // isFavourite, returnLater, e2eeRequired
                            descriptor = CTOR.replace(";ZZ)V", ";ZZZ)V");
                        }
                        super.visitMethodInsn(op, owner, method, descriptor, itf);
                    }
                };
            }
        }, 0);
        return writer.toByteArray();
    }

    public static void main(String[] args) throws Exception {
        ExtendRoutes adapter = new ExtendRoutes();
        try (ZipFile jar = new ZipFile(args[0])) {
            for (String name : new String[]{"MessagingRepository", "MessagingRoutesKt"}) {
                String entry = PKG + name + ".class";
                byte[] original = jar.getInputStream(jar.getEntry(entry)).readAllBytes();
                Path file = Path.of(args[1]).resolve(entry);
                Files.createDirectories(file.getParent());
                Files.write(file, adapter.extend(original, name.equals("MessagingRoutesKt")));
            }
        }
        if (adapter.routeCalls != 1 || adapter.constructors != 1 || adapter.columns != 1 || adapter.selects != 2)
            throw new IllegalStateException("The installed messaging code does not match the reviewed layout");
    }
}
