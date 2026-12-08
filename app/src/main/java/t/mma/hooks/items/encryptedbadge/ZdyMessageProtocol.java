package t.mma.hooks.items.encryptedbadge;

import java.io.IOException;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Base64;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.xml.sax.InputSource;
import org.xml.sax.helpers.DefaultHandler;

/** Read-only recognition of the existing ZDY 1.0.46 transport, independent of Android. */
public final class ZdyMessageProtocol {
    private ZdyMessageProtocol() {}
    public static final long LIMIT = 4L * 1024 * 1024 * 1024;
    private static final String START = "\u2063\u2063\u2060\u2063";
    private static final String END = "\u2063\u2060\u2063\u2063";
    private static final byte[] COMPACT = ascii("HCBIN1\n");
    private static final byte[] PASSWORD = ascii("HCPWD1\n");
    private static final byte[] COVER = ascii("WMKCOVER1\0");
    private static final byte[] COVER_END = ascii("HCHATCOVER2");
    private static final byte[] VOICE_END = ascii("HCHATVOICE1");
    private static final Pattern TOKEN = Pattern.compile("\\.hce1_([A-Za-z0-9_-]{87})");
    private static final Pattern NAME_TOKEN = Pattern.compile("\\.hce1_([A-Za-z0-9_-]{87})(?=\\.[A-Za-z0-9]+$)");
    private static final int ENCODED_CIPHER_LIMIT = 8 * 1024 * 1024;

    public interface Bytes extends AutoCloseable {
        long length() throws IOException;
        /** Return exactly count bytes, or throw for missing/partial data. */
        byte[] read(long offset, int count) throws IOException;
        void close() throws IOException;
    }

    public static final class Attachment {
        public final boolean file;
        public final String token, title, attachId;
        public final long size;
        private Attachment(boolean file, String token, String title, String attachId, long size) {
            this.file = file; this.token = token; this.title = title; this.attachId = attachId; this.size = size;
        }
    }
    private static final Attachment NOT_FILE = new Attachment(false, null, "", "", 0);

    /** Only a current type-1 message is eligible; callers must not pass quoted XML as text. */
    public static boolean text(String body) {
        if (encodedCiphertext(body)) return true;
        if (body == null || body.length() > 19000) return false;
        int start = body.indexOf(START);
        if (start <= 0 || start > 1000) return false;
        int bitsStart = start + START.length(), end = body.indexOf(END, bitsStart);
        if (end < 0 || end + END.length() != body.length()) return false;
        int count = end - bitsStart;
        if (count < 73 * 8 || count > 2120 * 8 || count % 8 != 0) return false;
        byte[] decoded = new byte[count / 8];
        for (int i = 0; i < count; i++) {
            char c = body.charAt(bitsStart + i);
            if (c != '\u200B' && c != '\u200C') return false;
            decoded[i / 8] = (byte) ((decoded[i / 8] << 1) | (c == '\u200C' ? 1 : 0));
        }
        return compact(decoded, decoded.length) && decoded[7] == 0;
    }

    public static boolean token(String value) {
        if (value == null) return false;
        Matcher match = TOKEN.matcher(value);
        if (!match.matches()) return false;
        try {
            byte[] meta = Base64.getUrlDecoder().decode(match.group(1));
            return meta.length == 65 && (meta[0] == 0 || meta[0] == 1) &&
                Base64.getUrlEncoder().withoutPadding().encodeToString(meta).equals(match.group(1));
        } catch (IllegalArgumentException ignored) { return false; }
    }

    public static final class Quote {
        public final int type;
        public final String content, title;
        public final long serverId;
        private Quote(int type, String content, String title, long serverId) {
            this.type = type; this.content = content; this.title = title; this.serverId = serverId;
        }
    }

    /** A quote is a separate preview, not encryption metadata for the reply itself. */
    public static Quote quoted(String raw) {
        try {
            Element root = parse(raw), app = app(root);
            if (app == null || !text(child(app, "type")).equals("57")) return null;
            Element refer = child(app, "refermsg");
            if (refer == null) return null;
            int type = Integer.parseInt(text(child(refer, "type")));
            String content = text(child(refer, "content"));
            long serverId = 0;
            String id = text(child(refer, "svrid"));
            if (!id.isEmpty()) serverId = Long.parseLong(id);
            return new Quote(type, content, text(child(app, "title")), Math.max(0, serverId));
        } catch (Exception ignored) { return null; }
    }

    private static Element parse(String raw) throws Exception {
        if (raw == null || raw.length() > 2 * 1024 * 1024) return null;
        int first = raw.indexOf('<');
        if (first < 0) return null;
        String preamble = raw.substring(0, first).trim();
        if (!preamble.isEmpty() && !preamble.matches("[A-Za-z0-9_@.:+\\-]+:")) return null;
        String xml = raw.substring(first);
        String upper = xml.toUpperCase(java.util.Locale.ROOT);
        if (upper.contains("<!DOCTYPE") || upper.contains("<!ENTITY")) return null;
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setExpandEntityReferences(false);
        factory.setNamespaceAware(false);
        try { factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true); } catch (Exception ignored) {}
        try { factory.setFeature("http://xml.org/sax/features/external-general-entities", false); } catch (Exception ignored) {}
        try { factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false); } catch (Exception ignored) {}
        javax.xml.parsers.DocumentBuilder parser = factory.newDocumentBuilder();
        parser.setEntityResolver((a, b) -> { throw new org.xml.sax.SAXException("External entity disabled"); });
        parser.setErrorHandler(new DefaultHandler() {
            public void error(org.xml.sax.SAXParseException e) throws org.xml.sax.SAXException { throw e; }
            public void fatalError(org.xml.sax.SAXParseException e) throws org.xml.sax.SAXException { throw e; }
        });
        return parser.parse(new InputSource(new StringReader(xml))).getDocumentElement();
    }

    private static Element app(Element root) throws IOException {
        if (root == null) return null;
        return root.getTagName().equals("msg") ? child(root, "appmsg") :
            root.getTagName().equals("appmsg") ? root : null;
    }

    /** Current msg/appmsg direct fields only: never inspect description, refermsg, or recorditem. */
    public static Attachment attachment(String raw) {
        try {
            Element root = parse(raw), app = app(root);
            if (app == null) return NOT_FILE;
            String type = text(child(app, "type"));
            Element attach = child(app, "appattach");
            if ((!type.isEmpty() && !type.equals("6")) || (type.isEmpty() && attach == null)) return NOT_FILE;
            String title = text(child(app, "title"));
            String filename = text(child(app, "filename"));
            String selected = null;
            for (String name : new String[]{title, filename}) {
                Matcher m = NAME_TOKEN.matcher(name);
                if (m.find()) selected = merge(selected, m.group());
                else if (name.contains(".hce1_")) return NOT_FILE;
            }
            for (Element parent : new Element[]{app, root == app ? null : root}) {
                if (parent == null) continue;
                String value = text(child(parent, "messageext"));
                if (value.startsWith(".hce1_")) selected = merge(selected, value);
            }
            String attachId = attach == null ? "" : text(child(attach, "attachid"));
            long size = 0;
            if (attach != null) {
                try { size = Long.parseLong(text(child(attach, "totallen"))); } catch (NumberFormatException ignored) {}
            }
            return new Attachment(true, selected, filename.isEmpty() ? title : filename, attachId, size);
        } catch (Exception ignored) { return NOT_FILE; }
    }

    private static String merge(String current, String next) throws IOException {
        if (!token(next) || current != null && !current.equals(next)) throw new IOException("Conflicting metadata");
        return next;
    }
    private static Element child(Element parent, String name) throws IOException {
        Element found = null;
        for (Node n = parent.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (n instanceof Element && n.getNodeName().equals(name)) {
                if (found != null) throw new IOException("Duplicate field");
                found = (Element) n;
            }
        }
        return found;
    }
    private static String text(Element field) throws IOException {
        if (field == null) return "";
        for (Node n = field.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (n instanceof Element) throw new IOException("Nested field");
        }
        return field.getTextContent().trim();
    }

    /** Full binary headers, a length-delimited media cover, or a validated escaped ciphertext envelope. */
    public static boolean file(Bytes input) throws IOException {
        long size = input.length();
        if (size < 1 || size > LIMIT) return false;
        byte[] head = input.read(0, (int) Math.min(72L, size));
        if (compact(head, size) || password(head, size)) return true;
        if (encodedCiphertext(input)) return true;
        if (!media(head) || size < 19 + COVER.length + 73) return false;
        byte[] tail = input.read(size - 19, 19);
        if (!at(tail, 8, COVER_END)) return false;
        long count = longAt(tail, 0);
        long start = size - 19 - count;
        if (count < 73 || count > LIMIT || start < COVER.length + 4) return false;
        if (!Arrays.equals(input.read(start - COVER.length, COVER.length), COVER)) return false;
        byte[] payload = input.read(start, (int) Math.min(count, 72));
        return compact(payload, count) || password(payload, count);
    }

    public static boolean voice(Bytes input) throws IOException {
        long size = input.length();
        if (size < 12 + 73 + 19 || size > 64L * 1024 * 1024) return false;
        byte[] head = input.read(0, (int) Math.min(12L, size));
        boolean audio = at(head, 0, ascii("#!SILK_V3")) || at(head, 1, ascii("#!SILK_V3")) ||
            at(head, 0, ascii("#!AMR\n")) || at(head, 0, ascii("#!AMR-WB\n"));
        if (!audio) return false;
        byte[] tail = input.read(size - 19, 19);
        if (!at(tail, 8, VOICE_END)) return false;
        long count = longAt(tail, 0), start = size - 19 - count;
        if (count < 73 || count > 32L * 1024 * 1024 + 4096 || start < 12) return false;
        byte[] separator = input.read(start - 2, 2);
        return separator[0] == (byte) 255 && separator[1] == (byte) 255 &&
            compact(input.read(start, 72), count);
    }

    /**
     * Structural recognition of the user-supplied escaped-Base64 ciphertext transport.
     * It has no cryptographic magic: require the complete escaped, canonical block envelope,
     * reject ordinary decoded file formats, and keep all file reads bounded to 4 KiB.
     */
    private static boolean encodedCiphertext(Bytes input) throws IOException {
        long size = input.length();
        if (size < 344 || size > ENCODED_CIPHER_LIMIT) return false;
        CipherEnvelope envelope = new CipherEnvelope();
        for (long offset = 0; offset < size; ) {
            int count = (int) Math.min(4096, size - offset);
            byte[] chunk = input.read(offset, count);
            if (chunk.length != count) throw new IOException("Partial cipher envelope");
            for (byte b : chunk) if (!envelope.accept(b & 255)) return false;
            offset += count;
        }
        return envelope.finish();
    }

    private static boolean encodedCiphertext(String value) {
        if (value == null || value.length() < 344 || value.length() > ENCODED_CIPHER_LIMIT) return false;
        CipherEnvelope envelope = new CipherEnvelope();
        for (int i = 0; i < value.length(); i++) if (!envelope.accept(value.charAt(i))) return false;
        return envelope.finish();
    }

    /** Small streaming validator; neither materializes the ciphertext nor uses entropy as its sole signal. */
    private static final class CipherEnvelope {
        private final int[] quartet = new int[4];
        private final byte[] prefix = new byte[256];
        private final int[] frequency = new int[256];
        private int escape, digits, decoded, escapedPlus, escapedPadding, slash, rawSpecial;
        private boolean padded;

        boolean accept(int c) {
            if (escape == 1) {
                if (c != '2' && c != '3') return false;
                escape = c;
                return true;
            }
            if (escape == '2' || escape == '3') {
                int h = escape;
                escape = 0;
                if (h == '2' && (c == 'B' || c == 'b')) { escapedPlus++; return symbol('+'); }
                if (h == '3' && (c == 'D' || c == 'd')) { escapedPadding++; return symbol('='); }
                return false;
            }
            if (c == '%') { escape = 1; return true; }
            if (c == '+' || c == '=') rawSpecial++;
            if (c == '/') slash++;
            return symbol(c);
        }

        private boolean symbol(int c) {
            if (padded) return false;
            int value = c >= 'A' && c <= 'Z' ? c - 'A' :
                c >= 'a' && c <= 'z' ? c - 'a' + 26 :
                c >= '0' && c <= '9' ? c - '0' + 52 : c == '+' ? 62 : c == '/' ? 63 : c == '=' ? -1 : -2;
            if (value == -2) return false;
            quartet[digits++] = value;
            if (digits != 4) return true;
            digits = 0;
            int a = quartet[0], b = quartet[1], d = quartet[2], e = quartet[3];
            if (a < 0 || b < 0) return false;
            emit((a << 2) | (b >> 4));
            if (d < 0) {
                if (e >= 0 || (b & 15) != 0) return false;
                padded = true;
            } else {
                emit((b << 4) | (d >> 2));
                if (e < 0) {
                    if ((d & 3) != 0) return false;
                    padded = true;
                } else emit((d << 6) | e);
            }
            return true;
        }

        private void emit(int value) {
            if (decoded < prefix.length) {
                prefix[decoded] = (byte) value;
                frequency[value & 255]++;
            }
            decoded++;
        }

        boolean finish() {
            if (escape != 0 || digits != 0 || rawSpecial != 0 || escapedPlus < 2 || slash == 0 ||
                decoded < 256 || (decoded & 15) != 0 || escapedPadding > 2) return false;
            // Random-looking transport is supporting evidence only; common Base64-wrapped files stay ordinary.
            if (media(prefix) || at(prefix, 0, ascii("RIFF")) || at(prefix, 0, ascii("PK")) || at(prefix, 0, ascii("%PDF")) ||
                at(prefix, 0, ascii("BSHS")) || at(prefix, 0, ascii("dex\n")) ||
                at(prefix, 0, new byte[]{31, (byte)139}) || at(prefix, 0, new byte[]{(byte)172, (byte)237}) ||
                at(prefix, 0, COMPACT) || at(prefix, 0, PASSWORD)) return false;
            int distinct = 0, printable = 0, maxFrequency = 0;
            for (int i = 0; i < frequency.length; i++) {
                if (frequency[i] > 0) distinct++;
                maxFrequency = Math.max(maxFrequency, frequency[i]);
                if (i >= 32 && i <= 126 || i == 9 || i == 10 || i == 13) printable += frequency[i];
            }
            return distinct >= 128 && printable < 192 && maxFrequency <= 8;
        }
    }

    private static boolean compact(byte[] head, long size) {
        return size > 72 && at(head, 0, COMPACT) && head.length >= 72 && (head[7] == 0 || head[7] == 1);
    }
    private static boolean password(byte[] head, long size) { return size >= 52 && at(head, 0, PASSWORD); }
    private static boolean media(byte[] head) {
        return at(head, 0, new byte[]{(byte)255, (byte)216, (byte)255}) ||
            at(head, 0, new byte[]{(byte)137, 80, 78, 71, 13, 10, 26, 10}) ||
            at(head, 0, ascii("GIF87a")) || at(head, 0, ascii("GIF89a")) ||
            at(head, 0, ascii("RIFF")) && at(head, 8, ascii("WEBP")) ||
            at(head, 0, ascii("BM")) || at(head, 4, ascii("ftyp"));
    }
    private static boolean at(byte[] data, int offset, byte[] value) {
        if (offset < 0 || data.length - offset < value.length) return false;
        for (int i = 0; i < value.length; i++) if (data[offset + i] != value[i]) return false;
        return true;
    }
    private static long longAt(byte[] bytes, int offset) {
        long n = 0;
        for (int i = 0; i < 8; i++) n = (n << 8) | (bytes[offset + i] & 255L);
        return n;
    }
    private static byte[] ascii(String value) { return value.getBytes(StandardCharsets.US_ASCII); }
}
