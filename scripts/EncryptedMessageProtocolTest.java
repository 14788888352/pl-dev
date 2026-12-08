import t.mma.hooks.items.encryptedbadge.ZdyMessageProtocol;
import java.io.*;
import java.nio.file.*;
import java.util.*;

/** Host protocol fixtures and ordinary-message counterexamples; no Android stubs required. */
public class EncryptedMessageProtocolTest {
    private static int assertions;
    private static void check(boolean value, String why) { assertions++; if (!value) throw new AssertionError(why); }
    private static byte[] ascii(String text) throws Exception { return text.getBytes("US-ASCII"); }
    private static byte[] cat(byte[]... blocks) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] bytes : blocks) out.write(bytes);
        return out.toByteArray();
    }
    private static byte[] longBytes(long value) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        new DataOutputStream(out).writeLong(value); return out.toByteArray();
    }
    private static byte[] compact(boolean password, int size) throws Exception {
        byte[] body = new byte[size]; new Random(99).nextBytes(body);
        System.arraycopy(ascii("HCBIN1\n"), 0, body, 0, 7); body[7] = (byte)(password ? 1 : 0); return body;
    }
    private static byte[] cover(byte[] picture, byte[] encrypted) throws Exception {
        return cat(picture, ascii("WMKCOVER1\0"), encrypted, longBytes(encrypted.length), ascii("HCHATCOVER2"));
    }
    private static boolean file(byte[] bytes) throws Exception { return ZdyMessageProtocol.file(source(bytes)); }
    private static boolean voice(byte[] bytes) throws Exception { return ZdyMessageProtocol.voice(source(bytes)); }
    private static ZdyMessageProtocol.Bytes source(byte[] bytes) {
        return new ZdyMessageProtocol.Bytes() {
            public long length() { return bytes.length; }
            public byte[] read(long start, int size) throws IOException {
                if (size > 4096) throw new AssertionError("unbounded media read: " + size);
                if (start < 0 || start + size > bytes.length) throw new EOFException();
                return Arrays.copyOfRange(bytes, (int)start, (int)start + size);
            }
            public void close() {}
        };
    }
    private static String text(byte[] bytes) {
        StringBuilder out = new StringBuilder("普通显示内容\u2063\u2063\u2060\u2063");
        for (byte b : bytes) for (int bit = 7; bit >= 0; bit--) out.append(((b >>> bit) & 1) == 0 ? '\u200B' : '\u200C');
        return out.append("\u2063\u2060\u2063\u2063").toString();
    }
    private static String token(boolean password) {
        byte[] meta = new byte[65]; new Random(44).nextBytes(meta); meta[0] = (byte)(password ? 1 : 0);
        return ".hce1_" + Base64.getUrlEncoder().withoutPadding().encodeToString(meta);
    }
    private static String escapedCipher(byte[] bytes) {
        return Base64.getEncoder().encodeToString(bytes).replace("+", "%2B").replace("=", "%3D");
    }
    private static String xml(String title, String metadata) {
        return "<msg><appmsg><title><![CDATA[" + title + "]]></title><type>6</type><appattach><totallen>300</totallen><attachid>selected-file</attachid></appattach>" + metadata + "</appmsg></msg>";
    }
    public static void main(String[] args) throws Exception {
        for (boolean password : new boolean[]{false, true}) {
            String token = token(password);
            check(ZdyMessageProtocol.token(token), "canonical token");
            check(token.equals(ZdyMessageProtocol.attachment(xml("附件.png", "<messageext>" + token + "</messageext>")).token), "messageExt");
            check(token.equals(ZdyMessageProtocol.attachment(xml("附件" + token + ".mp4", "")).token), "title token");
            check(token.equals(ZdyMessageProtocol.attachment("sender:\n" + xml("附件.png", "<messageext><![CDATA[" + token + "]]></messageext>")).token), "group/CDATAs");
            check(token.equals(ZdyMessageProtocol.attachment(xml("附件.png", "").replace("</msg>", "<messageext>" + token + "</messageext></msg>")).token), "msg-level token");
            check(!ZdyMessageProtocol.attachment(xml("附件" + token + ".jpg", "<messageext>" + token(!password) + "</messageext>")).file, "conflicting metadata");
            byte[] compact = compact(password, 219);
            check(file(compact), "compact variant");
            check(file(cover(new byte[]{(byte)255,(byte)216,(byte)255,(byte)217}, compact)), "JPEG cover");
            check(file(cover(new byte[]{(byte)137,80,78,71,13,10,26,10}, compact)), "PNG cover");
            check(file(cover(ascii("GIF89a"), compact)), "GIF cover");
            check(file(cover(cat(new byte[]{0,0,0,20}, ascii("ftypisom")), compact)), "video cover");
        }
        byte[] compact = compact(false, 180);
        check(ZdyMessageProtocol.text(text(compact)), "text bit stream");
        byte[] opaque = new byte[512];
        Random opaqueRandom = new Random(777);
        String escaped = "";
        while (!escaped.contains("%2B") && !escaped.contains("%3D")) {
            opaqueRandom.nextBytes(opaque);
            escaped = escapedCipher(opaque);
        }
        check(ZdyMessageProtocol.text(escaped), "percent-escaped Base64 ciphertext text");
        check(file(escaped.getBytes("US-ASCII")), "percent-escaped Base64 ciphertext file");
        check(!ZdyMessageProtocol.text(Base64.getEncoder().encodeToString(opaque)), "ordinary Base64 is not encrypted");
        check(!file(Base64.getEncoder().encodeToString(opaque).getBytes("US-ASCII")), "ordinary Base64 file is not encrypted");
        check(ZdyMessageProtocol.text(escaped.replace("%2B", "%2b").replace("%3D", "%3d")), "lowercase percent digits");
        check(!ZdyMessageProtocol.text(escaped + "suffix"), "trailing data is outside cipher envelope");
        check(!ZdyMessageProtocol.text(escaped.substring(0, escaped.length() - 1)), "truncated cipher envelope");
        check(!ZdyMessageProtocol.text(escaped.replaceFirst("%2B", "%2F")), "unrecognized URL escape");
        check(!ZdyMessageProtocol.text(escaped.replaceFirst("%2B", "+")), "mixed raw and escaped plus rejected");
        check(!ZdyMessageProtocol.text("https://example.test/?data=" + escaped), "URL is not a cipher message");
        check(!ZdyMessageProtocol.text(escapedCipher(new byte[512])), "encoded zeros rejected");
        byte[] readable = new byte[512]; Arrays.fill(readable, (byte)'a');
        check(!ZdyMessageProtocol.text(escapedCipher(readable)), "encoded ordinary text rejected");
        byte[] unaligned = new byte[513]; new Random(777).nextBytes(unaligned);
        check(!ZdyMessageProtocol.text(escapedCipher(unaligned)), "cipher block length rejected");
        for (byte[] magic : new byte[][] { ascii("PK"), ascii("%PDF"), ascii("BSHS"), ascii("dex\n"),
                new byte[]{31,(byte)139}, new byte[]{(byte)172,(byte)237},
                new byte[]{(byte)255,(byte)216,(byte)255}, new byte[]{(byte)137,80,78,71,13,10,26,10},
                ascii("GIF89a"), ascii("RIFFxxxxWEBP"), ascii("RIFFxxxxWAVE"), ascii("RIFFxxxxAVI "),
                ascii("BM"), ascii("HCBIN1\n"), ascii("HCPWD1\n") }) {
            byte[] ordinary = opaque.clone(); System.arraycopy(magic, 0, ordinary, 0, magic.length);
            check(!ZdyMessageProtocol.text(escapedCipher(ordinary)), "encoded ordinary file header rejected");
        }
        // Force both possible '%' escape splits at the 4 KiB read boundary.
        byte[] big = new byte[30000]; Random boundaryRandom = new Random(77);
        for (int split : new int[]{4094, 4095}) {
            String boundary = "";
            for (int attempt = 0; attempt < 4096; attempt++) {
                boundaryRandom.nextBytes(big); boundary = escapedCipher(big);
                if (boundary.charAt(split) == '%') break;
            }
            check(boundary.charAt(split) == '%', "fixture forces percent escape across chunk boundary");
            check(file(boundary.getBytes("US-ASCII")), "cipher envelope spans bounded file reads");
            check(!file((boundary.substring(0, boundary.length() - 1) + "!").getBytes("US-ASCII")),
                "invalid last byte rejects large envelope");
        }
        byte[] minimum = Arrays.copyOf(opaque, 256);
        check(ZdyMessageProtocol.text(escapedCipher(minimum)), "minimum 256 decoded bytes");
        check(!ZdyMessageProtocol.text(escapedCipher(Arrays.copyOf(opaque, 255))), "255 decoded bytes rejected");
        String canonicalMinimum = Base64.getEncoder().encodeToString(minimum);
        int padBitsIndex = canonicalMinimum.length() - 3;
        String alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
        int last = alphabet.indexOf(canonicalMinimum.charAt(padBitsIndex));
        String badPadBits = canonicalMinimum.substring(0, padBitsIndex) + alphabet.charAt(last | 1) + "==";
        check(!ZdyMessageProtocol.text(badPadBits.replace("+", "%2B").replace("=", "%3D")), "nonzero padding bits rejected");
        check(!ZdyMessageProtocol.file(new ZdyMessageProtocol.Bytes() {
            public long length() { return 8L * 1024 * 1024 + 1; }
            public byte[] read(long offset, int count) {
                check(offset == 0 && count <= 72, "oversized cipher envelope is not scanned");
                return new byte[count];
            }
            public void close() {}
        }), "over-limit envelope rejected without allocation");
        check(!ZdyMessageProtocol.text("ordinary message"), "ordinary text");
        check(!ZdyMessageProtocol.text("marker\u2063\u2063\u2060\u2063"), "start string alone");
        check(!ZdyMessageProtocol.text(text(compact).replaceFirst("\u200B", "x")), "invalid bit alphabet");
        check(!ZdyMessageProtocol.text(text(compact) + "extra"), "suffix outside envelope");
        byte[] invalid = compact.clone(); invalid[7] = 3;
        check(!ZdyMessageProtocol.text(text(invalid)) && !file(invalid), "invalid compact flag");
        check(!ZdyMessageProtocol.text(text(new byte[180])), "bits without actual header");
        check(!file(new byte[]{1,0,0,1}) && !file(new byte[]{2,0,0,2}), "ordinary first-byte 1/2");
        check(!file(ascii("HCBIN1\n")) && !file(ascii("HCPWD1\n")), "short header alone");
        byte[] pass = cat(ascii("HCPWD1\n"), new byte[45]);
        check(file(pass), "password header with minimum layout");
        byte[] picture = new byte[]{(byte)255,(byte)216,(byte)255,(byte)217};
        check(!file(picture), "ordinary image");
        check(!file(cat(picture, ascii("WMKCOVER1\0"))), "cover marker alone");
        check(!file(cat(picture, ascii("HCHATCOVER2"))), "cover footer alone");
        byte[] wrapped = cover(picture, compact);
        wrapped[wrapped.length - 19] = 127;
        check(!file(wrapped), "invalid cover payload length");
        check(!file(cover(picture, new byte[180])), "cover containing plain data");
        byte[] coverVoice = cat(new byte[]{2}, ascii("#!SILK_V3"), new byte[30]);
        byte[] voice = cat(coverVoice, new byte[]{(byte)255,(byte)255}, compact,
            longBytes(compact.length), ascii("HCHATVOICE1"));
        check(voice(voice), "voice envelope");
        check(!voice(coverVoice), "ordinary voice");
        check(!voice(cat(coverVoice, ascii("HCHATVOICE1"))), "voice string alone");
        byte[] broken = voice.clone(); broken[coverVoice.length] = 0;
        check(!voice(broken), "voice separator");
        broken = voice.clone(); broken[broken.length - 19] = 127;
        check(!voice(broken), "voice length bounds");
        String token = token(false);
        check(ZdyMessageProtocol.attachment(xml("正常文件.png", "")).token == null, "plain attachment XML");
        check(ZdyMessageProtocol.attachment(xml("正常.png", "<refermsg><messageext>"+token+"</messageext></refermsg>")).token == null, "quoted metadata excluded");
        check(ZdyMessageProtocol.attachment(xml("正常.png", "<des><![CDATA[<messageext>"+token+"</messageext>]]></des>")).token == null, "XML inside description excluded");
        check(!ZdyMessageProtocol.attachment(xml("引用", "<messageext>"+token+"</messageext>").replace("<type>6", "<type>57")).file, "quote type 57");
        check(!ZdyMessageProtocol.attachment("ordinary text " + xml("image.png", "<messageext>"+token+"</messageext>")).file, "literal XML in text");
        check(!ZdyMessageProtocol.attachment("<!DOCTYPE msg [<!ENTITY x SYSTEM 'file:///etc/passwd'>]>"+xml("file.png", "")).file, "external entity excluded");
        check(!ZdyMessageProtocol.token(".hce1_" + String.join("", Collections.nCopies(87,"Z"))), "token flag/canonical validation");
        String encryptedText = text(compact);
        String quoteXml = "<msg><appmsg><title><![CDATA[普通回复]]></title><type>57</type><refermsg>" +
            "<type>1</type><svrid>98765</svrid><content><![CDATA[" + encryptedText + "]]></content>" +
            "</refermsg></appmsg></msg>";
        ZdyMessageProtocol.Quote quote = ZdyMessageProtocol.quoted(quoteXml);
        check(quote != null && quote.type == 1 && quote.serverId == 98765 && quote.title.equals("普通回复") &&
            ZdyMessageProtocol.text(quote.content), "encrypted quoted text stays in preview");
        check(!ZdyMessageProtocol.text(quoteXml) && !ZdyMessageProtocol.attachment(quoteXml).file,
            "ordinary quote reply is not encrypted");
        String cipherQuote = quoteXml.replace(encryptedText, escaped);
        quote = ZdyMessageProtocol.quoted(cipherQuote);
        check(quote != null && ZdyMessageProtocol.text(quote.content), "escaped cipher quote detected in preview");
        check(!ZdyMessageProtocol.text(cipherQuote), "escaped cipher quote does not mark ordinary reply");
        String quotedFile = xml("加密.png", "<messageext>" + token + "</messageext>");
        String fileQuote = quoteXml.replace("<type>1</type>", "<type>49</type>")
            .replace(encryptedText, quotedFile.replace("]]>", "]]]]><![CDATA[>"));
        quote = ZdyMessageProtocol.quoted(fileQuote);
        check(quote != null && token.equals(ZdyMessageProtocol.attachment(quote.content).token), "quoted encrypted file metadata");
        check(!ZdyMessageProtocol.attachment(fileQuote).file, "file preview metadata never leaks to reply");
        String escapedFileQuote = quoteXml.replace("<type>1</type>", "<type>49</type>")
            .replace("<content><![CDATA[" + encryptedText + "]]></content>", "<content>" +
                quotedFile.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;") + "</content>");
        quote = ZdyMessageProtocol.quoted(escapedFileQuote);
        check(quote != null && token.equals(ZdyMessageProtocol.attachment(quote.content).token), "escaped quoted file XML");
        check(ZdyMessageProtocol.quoted(quoteXml.replace("<type>57</type>", "<type>5</type>")) == null, "link with refermsg is not quote");
        check(ZdyMessageProtocol.quoted(quoteXml.replace("</refermsg>", "<content>duplicate</content></refermsg>")) == null, "duplicate quote content");
        check(ZdyMessageProtocol.quoted(quoteXml.replace("<content><![CDATA[" + encryptedText + "]]></content>",
            "<content><title>nested</title></content>")) == null, "nested quote field");
        check(ZdyMessageProtocol.quoted("ordinary text " + quoteXml) == null, "literal quote XML in text");
        if (args.length > 0) {
            Path fixture = Paths.get(args[0]);
            if (Files.isRegularFile(fixture)) {
                byte[] supplied = Files.readAllBytes(fixture);
                check(file(supplied), "supplied encrypted file envelope");
                check(ZdyMessageProtocol.text(new String(supplied, "US-ASCII")), "supplied encrypted text envelope");
            } else for (File file : fixture.toFile().listFiles()) {
                if (file.getName().endsWith(".text")) check(ZdyMessageProtocol.text(new String(Files.readAllBytes(file.toPath()), "UTF-8")), "original plugin text");
                else if (file.getName().endsWith(".voice")) check(voice(Files.readAllBytes(file.toPath())), "original plugin voice");
                else if (file.getName().endsWith(".cover")) check(file(Files.readAllBytes(file.toPath())), "original plugin cover");
                else if (file.getName().contains(".hce1_")) check(ZdyMessageProtocol.attachment(xml(file.getName(), "")).token != null, "original plugin exact");
            }
        }
        System.out.println("PASS " + assertions + " protocol, original-format and ordinary-message counterexamples");
    }
}
