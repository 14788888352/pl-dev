import com.android.tools.smali.dexlib2.DexFileFactory;
import com.android.tools.smali.dexlib2.Opcodes;
import com.android.tools.smali.dexlib2.iface.ClassDef;
import com.android.tools.smali.dexlib2.iface.Method;
import com.android.tools.smali.dexlib2.iface.MethodImplementation;
import com.android.tools.smali.dexlib2.iface.MultiDexContainer;
import com.android.tools.smali.dexlib2.iface.instruction.Instruction;
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction;
import com.android.tools.smali.dexlib2.iface.instruction.NarrowLiteralInstruction;
import com.android.tools.smali.dexlib2.iface.reference.MethodReference;
import com.android.tools.smali.dexlib2.iface.reference.Reference;
import com.android.tools.smali.dexlib2.iface.reference.StringReference;
import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Static WeChat APK evidence; this does not exercise a WeChat process. */
public final class GroupMuteDexEvidence {
    private static final String ANCHOR = "ChatroomMuteRefine OpModChatRoomNotify roomId = %s, notifyMsg = %d, defaultNeedPushFlag=%d";

    private static String descriptor(MethodReference method) {
        StringBuilder result = new StringBuilder(method.getDefiningClass())
                .append("->").append(method.getName()).append('(');
        for (CharSequence type : method.getParameterTypes()) result.append(type);
        return result.append(')').append(method.getReturnType()).toString();
    }

    private static boolean objectParam(CharSequence type) {
        return type.length() > 1 && !type.equals("Ljava/lang/String;");
    }

    private static boolean syncSignature(Method method) {
        List<? extends CharSequence> p = method.getParameterTypes();
        return method.getReturnType().equals("Z") && (p.size() == 10 || p.size() == 11) &&
                p.get(0).equals("Ljava/lang/String;") && p.get(1).equals("Ljava/lang/String;") &&
                objectParam(p.get(2)) && p.get(3).equals("I") && p.get(4).equals("I") &&
                p.get(5).equals("I") && p.get(6).equals("Ljava/lang/String;") && objectParam(p.get(7)) &&
                p.get(8).equals("Z") && p.get(9).equals("Z") && (p.size() == 10 || p.get(10).equals("I"));
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 1) throw new IllegalArgumentException("expected APK path");
        MultiDexContainer<?> container = DexFileFactory.loadDexContainer(new File(args[0]), Opcodes.getDefault());
        List<Method> entries = new ArrayList<>();
        List<String> sync = new ArrayList<>();
        boolean hasVersion = false;
        boolean hasMembers = false;
        Map<String, Method> nativeMethods = new LinkedHashMap<>();
        for (String dexName : container.getDexEntryNames()) {
            for (ClassDef type : container.getEntry(dexName).getDexFile().getClasses()) {
                for (Method method : type.getMethods()) {
                    if (type.getType().startsWith("Lcom/tencent/mm/roomsdk/model/")) {
                        nativeMethods.put(descriptor(method), method);
                    }
                    MethodImplementation implementation = method.getImplementation();
                    if (implementation == null) continue;
                    boolean tag = false;
                    boolean operation = false;
                    for (Instruction instruction : implementation.getInstructions()) {
                        if (!instruction.getOpcode().name.startsWith("const-string")) continue;
                        String value = ((StringReference) ((ReferenceInstruction) instruction).getReference()).getString();
                        tag |= value.contains("MicroMsg.ChatroomMembersLogic");
                        operation |= value.contains("SyncAddChatroomMember");
                        hasVersion |= value.equals("chatroomVersion");
                        hasMembers |= value.equals("memberlist");
                        if (ANCHOR.equals(value)) {
                            entries.add(method);
                            System.out.println("ENTRY " + dexName + " " + descriptor(method));
                        }
                    }
                    if (tag && operation && syncSignature(method)) sync.add(dexName + " " + descriptor(method));
                }
            }
        }
        if (sync.size() != 1) throw new AssertionError("ambiguous or missing member sync: " + sync);
        System.out.println("SYNC " + sync.get(0));
        if (!hasMembers || !hasVersion) throw new AssertionError("missing memberlist/chatroomVersion constants");
        if (entries.isEmpty()) throw new AssertionError("native group mute anchor absent");
        int closed = 0;
        for (Method entry : entries) {
            List<MethodReference> invokes = new ArrayList<>();
            for (Instruction instruction : entry.getImplementation().getInstructions()) {
                if (!(instruction instanceof ReferenceInstruction)) continue;
                Reference reference = ((ReferenceInstruction) instruction).getReference();
                if (reference instanceof MethodReference && instruction.getOpcode().name.startsWith("invoke-")) {
                    invokes.add((MethodReference) reference);
                }
            }
            for (MethodReference build : invokes) {
                List<? extends CharSequence> p = build.getParameterTypes();
                if (!build.getReturnType().startsWith("Lcom/tencent/mm/roomsdk/model/factory/") ||
                        p.size() < 2 || p.size() > 3 || !p.get(0).equals("Ljava/lang/String;") ||
                        !p.get(1).equals("I") || (p.size() == 3 && !p.get(2).equals("I"))) continue;
                MethodReference getter = null;
                MethodReference submit = null;
                for (MethodReference invoked : invokes) {
                    if (invoked.getParameterTypes().size() == 1 &&
                            invoked.getParameterTypes().get(0).equals("Ljava/lang/String;") &&
                            invoked.getReturnType().equals(build.getDefiningClass())) getter = invoked;
                    if (invoked.getDefiningClass().equals(build.getReturnType()) &&
                            invoked.getParameterTypes().isEmpty() && invoked.getReturnType().equals("V")) submit = invoked;
                }
                if (getter == null || submit == null) continue;
                closed++;
                System.out.println("GETTER " + descriptor(getter));
                System.out.println("BUILD " + descriptor(build));
                System.out.println("SUBMIT " + descriptor(submit));
                Method implementation = nativeMethods.get(descriptor(build));
                if (implementation != null && implementation.getImplementation() != null) {
                    for (Instruction instruction : implementation.getImplementation().getInstructions()) {
                        if (instruction instanceof ReferenceInstruction) {
                            System.out.println("BUILD_REF " + instruction.getOpcode().name + " " +
                                    ((ReferenceInstruction) instruction).getReference());
                        } else if (instruction instanceof NarrowLiteralInstruction) {
                            System.out.println("BUILD_CONST " + instruction.getOpcode().name + " " +
                                    ((NarrowLiteralInstruction) instruction).getNarrowLiteral());
                        }
                    }
                }
            }
        }
        if (closed == 0) throw new AssertionError("native getter/build/submit chain did not close");
        System.out.println("PASS native RoomSDK getter/build/submit chains=" + closed);
    }
}
