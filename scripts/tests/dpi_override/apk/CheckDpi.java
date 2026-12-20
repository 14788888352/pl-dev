import com.android.tools.smali.dexlib2.Opcodes;
import com.android.tools.smali.dexlib2.dexbacked.DexBackedDexFile;
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction;
import com.android.tools.smali.dexlib2.iface.reference.MethodReference;
import com.android.tools.smali.dexlib2.iface.reference.StringReference;
import java.io.BufferedInputStream;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.HashSet;
import java.util.zip.ZipFile;

/** Offline APK contract check; no obfuscated class/method names are held as fixtures. */
class CheckDpi {
    private static final Set<String> MARKERS = Set.of("MicroMsg.MMDensityManager", "screenResolution_target_field");
    private static final String TAB = "Lcom/tencent/mm/ui/TabIconView;";

    public static void main(String[] args) throws Exception {
        for (var path : args) {
            var density = new ArrayList<String>();
            var icons = new ArrayList<String>();
            var fields = new ArrayList<String>();
            try (var apk = new ZipFile(path)) {
                for (var entry : apk.stream().filter(e -> e.getName().matches("classes[0-9]*\\.dex")).toList()) {
                    DexBackedDexFile dex;
                    try (var in = new BufferedInputStream(apk.getInputStream(entry))) {
                        dex = DexBackedDexFile.fromInputStream(Opcodes.getDefault(), in);
                    }
                    var markers = new HashSet<>(MARKERS);
                    for (var ref : dex.getStringReferences()) markers.remove(ref.getString());
                    for (var cls : dex.getClasses()) {
                        if (TAB.equals(cls.getType())) {
                            for (var method : cls.getMethods()) {
                                if (method.getParameterTypes().equals(List.of("I", "I", "I", "Z"))) icons.add(method.toString());
                            }
                            for (var field : cls.getInstanceFields()) {
                                if (field.getType().equals("F")) fields.add(field.toString());
                            }
                        }
                        if (!markers.isEmpty()) continue;
                        var missing = new HashSet<>(MARKERS);
                        var candidates = new ArrayList<String>();
                        for (var method : cls.getMethods()) {
                            var body = method.getImplementation();
                            if (body == null) continue;
                            boolean candidate = Modifier.isPublic(method.getAccessFlags()) &&
                                method.getReturnType().equals("Landroid/util/DisplayMetrics;") && method.getParameterTypes().isEmpty();
                            boolean invokesBoolean = false;
                            for (var insn : body.getInstructions()) {
                                if (!(insn instanceof ReferenceInstruction ref)) continue;
                                if (ref.getReference() instanceof StringReference s) missing.remove(s.getString());
                                if (candidate && insn.getOpcode().name.startsWith("invoke-") &&
                                    ref.getReference() instanceof MethodReference call && call.getReturnType().equals("Z")) {
                                    invokesBoolean = true;
                                }
                            }
                            if (invokesBoolean) candidates.add(method.toString());
                        }
                        if (missing.isEmpty()) density.addAll(candidates);
                    }
                }
            }
            System.out.println(path + " density=" + density + " tab=" + icons + " floats=" + fields);
            if (density.size() != 1 || icons.isEmpty() || fields.isEmpty()) throw new AssertionError("DPI signature mismatch");
        }
    }
}
