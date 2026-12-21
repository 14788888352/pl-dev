import com.android.tools.smali.baksmali.Adaptors.ClassDefinition;
import com.android.tools.smali.baksmali.BaksmaliOptions;
import com.android.tools.smali.baksmali.formatter.BaksmaliWriter;
import com.android.tools.smali.dexlib2.dexbacked.DexBackedDexFile;
import com.android.tools.smali.dexlib2.iface.instruction.NarrowLiteralInstruction;
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction;
import com.android.tools.smali.dexlib2.iface.reference.StringReference;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;
import java.util.regex.Pattern;

/** Small, deterministic native evidence exporter; no device and no host modification. */
public class MonetNativeAudit {
    public static void main(String[] args) throws Exception {
        Path output = Path.of(args[1]);
        Files.createDirectories(output);
        Set<Integer> ids = new HashSet<>();
        for (int i = 2; i < args.length; i++) ids.add((int)Long.parseLong(args[i].replace("0x", ""), 16));
        List<String> index = new ArrayList<>();
        int switches = 0;
        try (ZipFile zip = new ZipFile(args[0])) {
            for (ZipEntry entry : Collections.list(zip.entries())) {
                if (!entry.getName().matches("classes[0-9]*\\.dex")) continue;
                byte[] bytes;
                try (InputStream in = zip.getInputStream(entry)) { bytes = in.readAllBytes(); }
                var dex = new DexBackedDexFile(null, bytes);
                for (var cls : dex.getClasses()) {
                    Set<String> reasons = new LinkedHashSet<>();
                    if (cls.getType().equals("Lcom/tencent/mm/ui/widget/MMSwitchBtn;")) reasons.add("native switch");
                    if (cls.getType().equals("Lcom/tencent/mm/ui/contact/CategoryTipView;")) reasons.add("native contact header");
                    if (cls.getType().startsWith("Lcom/tencent/mm/ui/contact/address/") ||
                        cls.getType().equals("Lcom/tencent/mm/ui/contact/g0;") ||
                        cls.getType().equals("Lcom/tencent/mm/ui/contact/j8;") ||
                        cls.getType().equals("Lcom/tencent/mm/ui/contact/t3;")) reasons.add("contact header and factory");
                    if (cls.getType().startsWith("Leo5/") || cls.getType().startsWith("Lfo5/") ||
                        cls.getType().startsWith("Lgo5/")) reasons.add("modern contact renderer");
                    for (var method : cls.getMethods()) {
                        if (method.getImplementation() == null) continue;
                        for (var instruction : method.getImplementation().getInstructions()) {
                            if (instruction instanceof NarrowLiteralInstruction n && ids.contains(n.getNarrowLiteral()))
                                reasons.add(method + " uses 0x" + Integer.toHexString(n.getNarrowLiteral()));
                            if (instruction instanceof ReferenceInstruction r && r.getReference() instanceof StringReference s &&
                                    (s.getString().contains("AddressAdapter") ||
                                     s.getString().contains("ContactAdapter") ||
                                     s.getString().contains("MvvmAddress") ||
                                     s.getString().contains("MicroMsg.AddressView"))) reasons.add(s.getString());
                        }
                    }
                    if (reasons.isEmpty()) continue;
                    String name = cls.getType().substring(1, cls.getType().length() - 1).replace('/', '.') + ".smali";
                    StringWriter text = new StringWriter();
                    try (var writer = new BaksmaliWriter(text)) {
                        new ClassDefinition(new BaksmaliOptions(), cls).writeTo(writer);
                    }
                    String smali = text.toString();
                    Files.writeString(output.resolve(name), smali);
                    if (cls.getType().equals("Lcom/tencent/mm/ui/widget/MMSwitchBtn;")) {
                        verifySwitch(smali);
                        switches++;
                    }
                    index.add(entry.getName() + " " + name + " " + reasons);
                }
            }
        }
        Files.write(output.resolve("index.txt"), index);
        if (switches != 1) throw new AssertionError("Expected exactly one real MMSwitchBtn, got " + switches);
        System.out.println("PASS " + args[0] + ": switch thumb/off/on resource reads, separate B/C/D states and progress alpha");
        System.out.println("NATIVE " + args[0] + ": exported " + index.size() + " classes to " + output);
    }

    private static void require(String text, String expression, String message) {
        if (!Pattern.compile(expression, Pattern.DOTALL).matcher(text).find()) throw new AssertionError(message);
    }

    private static void verifySwitch(String text) {
        // Current 8.0.78/80 samples: assert complete getColor -> field dataflow, not just constants.
        for (String[] pair : new String[][] {{"215", "u"}, {"216", "v"}, {"217", "w"}}) {
            require(text, "const [vp]\\d+, 0x7f060" + pair[0] + "\\s+invoke-virtual \\{[^}]+}, Landroid/content/res/Resources;->getColor\\(I\\)I\\s+move-result ([vp]\\d+)\\s+iput \\1, p0, Lcom/tencent/mm/ui/widget/MMSwitchBtn;->" + pair[1] + ":I",
                    "Native switch color read changed for " + pair[0]);
        }
        for (String[] pair : new String[][] {{"u", "D"}, {"v", "B"}, {"w", "C"}}) {
            require(text, "iget ([vp]\\d+), p0, Lcom/tencent/mm/ui/widget/MMSwitchBtn;->" + pair[0] + ":I\\s+iput \\1, p0, Lcom/tencent/mm/ui/widget/MMSwitchBtn;->" + pair[1] + ":I",
                    "Native switch state assignment changed for " + pair[0]);
        }
        String drawing = text.substring(text.indexOf(".method public onDraw("));
        drawing = drawing.substring(0, drawing.indexOf(".end method"));
        require(drawing, "->x:Z.*?->C:I.*?->B:I.*?->setColor\\(I\\)V", "Disabled switch no longer selects by checked state");
        require(drawing, "->B:I.*?->setColor\\(I\\)V.*?->drawRoundRect.*?->C:I.*?->setColor\\(I\\)V.*?div-float/2addr.*?->setAlpha\\(I\\)V.*?->drawRoundRect.*?->D:I",
                "Enabled switch no longer draws off/on tracks separately with progress alpha");
    }
}
