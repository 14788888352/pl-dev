package bsh;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Build-only declaration/token inspector, compiled with the vendored parser. */
public final class MusicProgramAst {
    private static final Pattern METHOD = Pattern.compile("([A-Za-z_$][A-Za-z0-9_$]*)\\s*\\(");

    private static String encoded(String value) {
        return Base64.getEncoder().encodeToString(value.getBytes(StandardCharsets.UTF_8));
    }

    public static void main(String[] args) throws Exception {
        String source = Files.readString(Path.of(args[0]), StandardCharsets.UTF_8);
        Parser parser = new Parser(new StringReader(source));
        try (PrintWriter writer = new PrintWriter(Files.newBufferedWriter(Path.of(args[1]), StandardCharsets.UTF_8))) {
            int index = 0;
            while (!parser.Line()) {
                SimpleNode node = parser.popNode();
                if (node == null) continue;
                List<String> names = new ArrayList<>();
                List<String> identifiers = new ArrayList<>();
                List<String> strings = new ArrayList<>();
                List<String> tokens = new ArrayList<>();
                for (Token token = node.firstToken; token != null; token = token.next) {
                    tokens.add(token.image);
                    if (token.kind == ParserConstants.IDENTIFIER) identifiers.add(token.image);
                    if (token.kind == ParserConstants.STRING_LITERAL || token.kind == ParserConstants.LONG_STRING_LITERAL) {
                        strings.add(token.image);
                    }
                    if (token == node.lastToken) break;
                }
                if (node instanceof BSHMethodDeclaration) {
                    Matcher matcher = METHOD.matcher(String.join(" ", tokens));
                    if (!matcher.find()) throw new IOException("No declared method at line " + node.firstToken.beginLine);
                    names.add(matcher.group(1));
                } else if (node instanceof BSHClassDeclaration) {
                    names.add(((BSHClassDeclaration) node).name);
                } else if (node instanceof BSHTypedVariableDeclaration) {
                    for (BSHVariableDeclarator declaration : ((BSHTypedVariableDeclaration) node).getDeclarators()) {
                        names.add(declaration.name);
                    }
                } else if (node instanceof BSHAssignment) {
                    // Top-level map.put/assignment initializers belong to their receiver global.
                    // Keeping all assignments for a selected receiver retains complete data tables.
                    names.add(tokens.get(0));
                }
                writer.println(index++ + "\t" + node.getClass().getSimpleName()
                    + "\t" + node.firstToken.beginLine + "\t" + node.firstToken.beginColumn
                    + "\t" + node.lastToken.endLine + "\t" + node.lastToken.endColumn
                    + "\t" + String.join(",", names)
                    + "\t" + encoded(String.join("\n", identifiers))
                    + "\t" + encoded(String.join("\n", strings))
                    + "\t" + encoded(String.join("\n", tokens)));
            }
        }
    }
}
