package t.mma.hooks.items.voicepreview;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.Closeable;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Locale;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Read-only decoder for the HCHATVOICE1 format in zdy-helper-1.0.49.dex.
 * No Android API, reflection, native codec or encryption/sending entry point.
 *
 * <p>Probe is a bounded structural check, NOT an authentication result. The outer
 * cover is intentionally unauthenticated by this format. Only a successful
 * decrypt authenticates the inner metadata and real audio.</p>
 *
 * <p>All expensive methods belong on a worker thread. Their unique result
 * directory must remain alive until both players release their file handles.
 * Closing a result removes only the files owned by that result.</p>
 */
public final class HchatVoiceEnvelope {
    public static final long MAX_REAL_BYTES = 32L * 1024 * 1024;
    public static final long MAX_CIPHER_BYTES = MAX_REAL_BYTES + 4096;
    // The reference has a 32 MiB real-track limit but no cover limit. This local
    // playback reader also bounds the cover to prevent unbounded cache writes.
    public static final long MAX_COVER_BYTES = 32L * 1024 * 1024;
    public static final long MAX_SOURCE_BYTES = MAX_COVER_BYTES + 2 + MAX_CIPHER_BYTES + 19;

    private static final byte[] FOOTER = ascii("HCHATVOICE1");
    private static final byte[] COMPACT_MAGIC = ascii("HCBIN1\n");
    private static final byte[] AUDIO_MAGIC = ascii("HCHAT-AUDIO-1");
    private static final byte[] DOMAIN = ascii("HCHAT-EXACT-1");
    private static final byte[] DEFAULT_KEY = ascii("h2jks3lpshii86j5");
    private static final int METADATA_BYTES = 65;
    private static final int COMPACT_HEADER_BYTES = 72;
    private static final int TRAILER_BYTES = 8 + FOOTER.length;
    private static final int BUFFER_BYTES = 64 * 1024;
    // writeUTF uses an unsigned-short length. A producer filename is a short
    // basename; the explicit cap also keeps all decrypted data within the
    // reference's real-size + 4096 envelope budget.
    private static final int AUDIO_HEADER_BYTES = 4 + AUDIO_MAGIC.length;
    private static final int MAX_NAME_UTF_BYTES = 4096 - COMPACT_HEADER_BYTES - AUDIO_HEADER_BYTES;

    private HchatVoiceEnvelope() { }

    public enum Status { PLAIN, ENCRYPTED, PASSWORD_REQUIRED, CORRUPT }

    public static final class Probe {
        public final Status status;
        public final long sourceBytes;
        public final long coverBytes;
        public final long cipherBytes;
        public final String detail;
        private final long cipherOffset;

        private Probe(Status status, long sourceBytes, long coverBytes,
                      long cipherBytes, long cipherOffset, String detail) {
            this.status = status;
            this.sourceBytes = sourceBytes;
            this.coverBytes = coverBytes;
            this.cipherBytes = cipherBytes;
            this.cipherOffset = cipherOffset;
            this.detail = detail;
        }

        /** Both known key modes have the same audio container structure. */
        public boolean isEncrypted() {
            return status == Status.ENCRYPTED || status == Status.PASSWORD_REQUIRED;
        }
    }

    public static final class FormatException extends IOException {
        public FormatException(String message) { super(message); }
        public FormatException(String message, Throwable cause) { super(message, cause); }
    }

    public static final class PasswordRequiredException extends IOException {
        public PasswordRequiredException() { super("Encrypted voice requires a password"); }
    }

    public static final class AuthenticationException extends GeneralSecurityException {
        public AuthenticationException() { super("Encrypted voice authentication failed"); }
    }

    public static final class DecodedVoice implements Closeable {
        public final File directory;
        public final File coverFile;
        public final File realFile;
        /** Sanitized basename for display; never used as an output path. */
        public final String originalFileName;
        public final long coverBytes;
        public final long realBytes;
        private boolean closed;

        private DecodedVoice(File directory, File coverFile, File realFile,
                             String originalFileName, long coverBytes, long realBytes) {
            this.directory = directory;
            this.coverFile = coverFile;
            this.realFile = realFile;
            this.originalFileName = originalFileName;
            this.coverBytes = coverBytes;
            this.realBytes = realBytes;
        }

        @Override public synchronized void close() throws IOException {
            if (closed) return;
            deleteOwned(directory, coverFile, realFile);
            closed = true;
        }
    }

    public static final class CoverVoice implements Closeable {
        public final File directory;
        public final File coverFile;
        public final long coverBytes;
        private boolean closed;

        private CoverVoice(File directory, File coverFile, long coverBytes) {
            this.directory = directory;
            this.coverFile = coverFile;
            this.coverBytes = coverBytes;
        }

        @Override public synchronized void close() throws IOException {
            if (closed) return;
            deleteOwned(directory, coverFile);
            closed = true;
        }
    }

    /**
     * O(1) reads, independent of voice length. Ordinary SILK, AMR, AAC and other
     * files stay PLAIN unless there is an exact end marker or a highly-specific
     * partially truncated trailer with matching compact header and length.
     *
     * <p>An existing HCHATVOICE1 marker with a bad length/header is CORRUPT,
     * never a request to treat all SILK files as encrypted. A file whose entire
     * trailer was stripped cannot reliably be distinguished from plain audio.</p>
     */
    public static Probe probe(File source) throws IOException {
        requireReadable(source);
        SourceStamp stamp = SourceStamp.capture(source);
        try (RandomAccessFile input = new RandomAccessFile(source, "r")) {
            Probe probe = inspect(input);
            stamp.verify(source, input);
            return probe;
        }
    }

    public static DecodedVoice decrypt(File source, File cacheRoot)
            throws IOException, GeneralSecurityException {
        return decrypt(source, cacheRoot, null);
    }

    /**
     * Authenticates a private snapshot before producing the real track. A null
     * password is accepted for the fixed-key voices produced by this reference.
     * Flag 1 uses PBKDF2-HMAC-SHA256(210000, 512 bits); no guessing or fallback.
     * Successful output retains both original track byte sequences unchanged.
     */
    public static DecodedVoice decrypt(File source, File cacheRoot, char[] password)
            throws IOException, GeneralSecurityException {
        checkCancelled();
        requireReadable(source);
        SourceStamp stamp = SourceStamp.capture(source);
        File job = null;
        File cover = null;
        File snapshot = null;
        File plain = null;
        File real = null;
        byte[] keys = null;
        boolean complete = false;
        try (RandomAccessFile input = new RandomAccessFile(source, "r")) {
            stamp.verify(source, input);
            Probe probe = inspect(input);
            requireEncrypted(probe);
            if (probe.status == Status.PASSWORD_REQUIRED && password == null) {
                throw new PasswordRequiredException();
            }
            checkCancelled();
            job = createJob(cacheRoot);
            cover = new File(job, "cover.silk");
            snapshot = new File(job, "cipher.part");
            plain = new File(job, "plain.part");
            byte[] metadata = readMetadata(input, probe);
            keys = deriveKeys(metadata, password);
            Mac mac = authenticatedMac(keys, metadata);
            input.seek(probe.cipherOffset + COMPACT_HEADER_BYTES);
            try (OutputStream output = bufferedOutput(snapshot)) {
                copy(input, output, probe.cipherBytes - COMPACT_HEADER_BYTES, mac);
            }
            ensureSourceSize(input, probe.sourceBytes);
            stamp.verify(source, input);
            if (!MessageDigest.isEqual(mac.doFinal(), Arrays.copyOfRange(metadata, 33, 65))) {
                throw new AuthenticationException();
            }
            checkCancelled();
            Cipher cipher = Cipher.getInstance("AES/CTR/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(keys, 0, 32, "AES"),
                    new IvParameterSpec(metadata, 17, 16));
            decryptSnapshot(snapshot, plain, cipher);
            if (plain.length() != probe.cipherBytes - COMPACT_HEADER_BYTES) {
                throw new FormatException("Encrypted voice plaintext length changed");
            }
            ParsedAudio parsed;
            try (DataInputStream audio = new DataInputStream(
                    new BufferedInputStream(new FileInputStream(plain)))) {
                requireAudioMagic(audio);
                int nameBytes = audio.readUnsignedShort();
                if (nameBytes > MAX_NAME_UTF_BYTES) {
                    throw new FormatException("Encrypted voice filename is too long");
                }
                // DataInputStream.readUTF deliberately reads Java modified UTF-8,
                // not ordinary UTF-8 (NUL and surrogate pairs differ).
                byte[] encodedName = new byte[nameBytes + 2];
                encodedName[0] = (byte) (nameBytes >>> 8);
                encodedName[1] = (byte) nameBytes;
                audio.readFully(encodedName, 2, nameBytes);
                String name;
                try (DataInputStream nameInput = new DataInputStream(
                        new java.io.ByteArrayInputStream(encodedName))) {
                    name = safeName(nameInput.readUTF());
                }
                long audioBytes = plain.length() - AUDIO_HEADER_BYTES - nameBytes;
                if (audioBytes <= 0 || audioBytes > MAX_REAL_BYTES) {
                    throw new FormatException("Encrypted voice real track length is invalid");
                }
                real = new File(job, "real" + safeExtension(name));
                try (OutputStream output = bufferedOutput(real)) {
                    copy(audio, output, audioBytes);
                }
                if (audio.read() != -1) {
                    throw new FormatException("Encrypted voice has unexpected plaintext bytes");
                }
                parsed = new ParsedAudio(name, audioBytes);
            } catch (EOFException malformed) {
                throw new FormatException("Encrypted voice audio header is truncated", malformed);
            }
            // Extract the exact original cover, excluding ONLY the separator
            // added by packVoice. The cover may itself already end in FF FF.
            input.seek(0);
            try (OutputStream output = bufferedOutput(cover)) {
                copy(input, output, probe.coverBytes, null);
            }
            verifyLayoutStillMatches(input, probe, metadata);
            stamp.verify(source, input);
            checkCancelled();
            Files.delete(snapshot.toPath());
            Files.delete(plain.toPath());
            DecodedVoice result = new DecodedVoice(job, cover, real,
                    parsed.name, probe.coverBytes, parsed.bytes);
            complete = true;
            return result;
        } finally {
            if (keys != null) Arrays.fill(keys, (byte) 0);
            if (!complete && job != null) {
                deleteQuietly(cover);
                deleteQuietly(snapshot);
                deleteQuietly(plain);
                deleteQuietly(real);
                deleteQuietly(job);
            }
        }
    }

    /**
     * Extracts only a structurally verified cover. Useful after a wrong password
     * or failed HMAC: the real track remains unavailable, but the original cover
     * may still be played. This does not claim that the cover is authenticated.
     */
    public static CoverVoice extractCover(File source, File cacheRoot) throws IOException {
        checkCancelled();
        requireReadable(source);
        SourceStamp stamp = SourceStamp.capture(source);
        File job = null;
        File cover = null;
        boolean complete = false;
        try (RandomAccessFile input = new RandomAccessFile(source, "r")) {
            stamp.verify(source, input);
            Probe probe = inspect(input);
            requireEncrypted(probe);
            byte[] metadata = readMetadata(input, probe);
            job = createJob(cacheRoot);
            cover = new File(job, "cover.silk");
            input.seek(0);
            try (OutputStream output = bufferedOutput(cover)) {
                copy(input, output, probe.coverBytes, null);
            }
            verifyLayoutStillMatches(input, probe, metadata);
            stamp.verify(source, input);
            checkCancelled();
            CoverVoice result = new CoverVoice(job, cover, probe.coverBytes);
            complete = true;
            return result;
        } finally {
            if (!complete && job != null) {
                deleteQuietly(cover);
                deleteQuietly(job);
            }
        }
    }

    private static Probe inspect(RandomAccessFile input) throws IOException {
        long size = input.length();
        if (!matchesAt(input, size - FOOTER.length, FOOTER)) {
            if (hasTruncatedTrailer(input, size)) {
                return bad(size, "Encrypted voice footer is truncated");
            }
            return new Probe(Status.PLAIN, size, 0, 0, 0, "No HCHATVOICE1 trailer");
        }
        if (size < TRAILER_BYTES) return bad(size, "Encrypted voice trailer is truncated");
        input.seek(size - TRAILER_BYTES);
        long cipherBytes = input.readLong();
        return inspectLayout(input, size, size - TRAILER_BYTES, cipherBytes);
    }

    private static Probe inspectLayout(RandomAccessFile input, long size,
                                       long lengthOffset, long cipherBytes) throws IOException {
        // Check all bounds before subtracting an untrusted signed 64-bit length.
        if (cipherBytes < 73 || cipherBytes > MAX_CIPHER_BYTES) {
            return bad(size, "Encrypted voice cipher length is invalid");
        }
        if (size > MAX_SOURCE_BYTES || cipherBytes > lengthOffset - 2) {
            return bad(size, "Encrypted voice source length is invalid");
        }
        long cipherOffset = lengthOffset - cipherBytes;
        long coverBytes = cipherOffset - 2;
        if (coverBytes < 9 || coverBytes > MAX_COVER_BYTES) {
            return bad(size, "Encrypted voice cover length is invalid");
        }
        input.seek(cipherOffset - 2);
        if (input.readUnsignedByte() != 255 || input.readUnsignedByte() != 255) {
            return bad(size, "Encrypted voice separator is invalid");
        }
        if (!matchesAt(input, cipherOffset, COMPACT_MAGIC)) {
            return bad(size, "Encrypted voice compact header is invalid");
        }
        input.seek(cipherOffset + COMPACT_MAGIC.length);
        int mode = input.readUnsignedByte();
        if (mode != 0 && mode != 1) {
            return bad(size, "Encrypted voice key mode is invalid");
        }
        // The producer always converts its cover to SILK. A header alone never
        // identifies encryption, but requiring it after the trailer checks
        // avoids exposing non-audio files as cover tracks.
        if (!hasSilkHeader(input)) return bad(size, "Encrypted voice cover is not SILK");
        return new Probe(mode == 0 ? Status.ENCRYPTED : Status.PASSWORD_REQUIRED,
                size, coverBytes, cipherBytes, cipherOffset,
                mode == 0 ? "HCHATVOICE1 fixed-key voice" : "HCHATVOICE1 password voice");
    }

    private static boolean hasTruncatedTrailer(RandomAccessFile input, long size)
            throws IOException {
        // A partial footer alone can occur in ordinary bytes. Require a complete
        // matching compact envelope, length and separator at the implied offset.
        for (int prefix = FOOTER.length - 1; prefix >= 4; prefix--) {
            long marker = size - prefix;
            if (marker < 8 || !matchesPrefixAt(input, marker, FOOTER, prefix)) continue;
            input.seek(marker - 8);
            long cipherBytes = input.readLong();
            Probe truncated = inspectLayout(input, size, marker - 8, cipherBytes);
            if (truncated.isEncrypted()) return true;
        }
        return false;
    }

    private static boolean hasSilkHeader(RandomAccessFile input) throws IOException {
        byte[] silk = ascii("#!SILK_V3");
        return matchesAt(input, 0, silk) || matchesAt(input, 0, new byte[] { 2 })
                && matchesAt(input, 1, silk);
    }

    private static byte[] readMetadata(RandomAccessFile input, Probe probe) throws IOException {
        byte[] metadata = new byte[METADATA_BYTES];
        input.seek(probe.cipherOffset + COMPACT_MAGIC.length);
        input.readFully(metadata);
        return metadata;
    }

    private static void verifyLayoutStillMatches(RandomAccessFile input, Probe before,
                                                 byte[] metadata) throws IOException {
        Probe after = inspect(input);
        if (!after.isEncrypted() || after.status != before.status
                || after.sourceBytes != before.sourceBytes
                || after.coverBytes != before.coverBytes || after.cipherBytes != before.cipherBytes
                || !Arrays.equals(metadata, readMetadata(input, after))) {
            throw new FormatException("Encrypted voice source changed during extraction");
        }
    }

    private static byte[] deriveKeys(byte[] metadata, char[] password)
            throws IOException, GeneralSecurityException {
        byte[] salt = Arrays.copyOfRange(metadata, 1, 17);
        if (metadata[0] == 1) {
            if (password == null) throw new PasswordRequiredException();
            PBEKeySpec spec = new PBEKeySpec(password, salt, 210000, 512);
            try {
                return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
                        .generateSecret(spec).getEncoded();
            } finally {
                spec.clearPassword();
            }
        }
        Mac hmac = Mac.getInstance("HmacSHA256");
        hmac.init(new SecretKeySpec(DEFAULT_KEY, "HmacSHA256"));
        hmac.update(DOMAIN);
        byte[] prk = hmac.doFinal(salt);
        try {
            hmac.init(new SecretKeySpec(prk, "HmacSHA256"));
            byte[] keys = new byte[64];
            hmac.update(DOMAIN);
            System.arraycopy(hmac.doFinal(new byte[] { 1 }), 0, keys, 0, 32);
            hmac.update(DOMAIN);
            System.arraycopy(hmac.doFinal(new byte[] { 2 }), 0, keys, 32, 32);
            return keys;
        } finally {
            Arrays.fill(prk, (byte) 0);
        }
    }

    private static Mac authenticatedMac(byte[] keys, byte[] metadata)
            throws GeneralSecurityException {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(keys, 32, 32, "HmacSHA256"));
        mac.update(DOMAIN);
        mac.update(metadata, 0, 33);
        return mac;
    }

    private static void decryptSnapshot(File snapshot, File plain, Cipher cipher)
            throws IOException, GeneralSecurityException {
        try (BufferedInputStream input = new BufferedInputStream(new FileInputStream(snapshot));
             OutputStream output = bufferedOutput(plain)) {
            byte[] buffer = new byte[BUFFER_BYTES];
            int count;
            while ((count = input.read(buffer)) != -1) {
                checkCancelled();
                byte[] decoded = cipher.update(buffer, 0, count);
                if (decoded != null) output.write(decoded);
            }
            checkCancelled();
            output.write(cipher.doFinal());
        }
    }

    private static void requireAudioMagic(DataInputStream input) throws IOException {
        int size = input.readUnsignedShort();
        if (size != AUDIO_MAGIC.length) {
            throw new FormatException("Encrypted voice audio header is invalid");
        }
        byte[] actual = new byte[AUDIO_MAGIC.length];
        input.readFully(actual);
        if (!Arrays.equals(actual, AUDIO_MAGIC)) {
            throw new FormatException("Encrypted voice audio header is invalid");
        }
    }

    private static void copy(RandomAccessFile input, OutputStream output, long bytes, Mac mac)
            throws IOException {
        byte[] buffer = new byte[BUFFER_BYTES];
        while (bytes > 0) {
            checkCancelled();
            int count = input.read(buffer, 0, (int) Math.min(bytes, buffer.length));
            if (count <= 0) throw new EOFException("Encrypted voice source is truncated");
            if (mac != null) mac.update(buffer, 0, count);
            output.write(buffer, 0, count);
            bytes -= count;
        }
    }

    private static void copy(DataInputStream input, OutputStream output, long bytes)
            throws IOException {
        byte[] buffer = new byte[BUFFER_BYTES];
        while (bytes > 0) {
            checkCancelled();
            int count = input.read(buffer, 0, (int) Math.min(bytes, buffer.length));
            if (count <= 0) throw new EOFException("Encrypted voice audio is truncated");
            output.write(buffer, 0, count);
            bytes -= count;
        }
    }

    private static void ensureSourceSize(RandomAccessFile input, long expected) throws IOException {
        if (input.length() != expected) {
            throw new FormatException("Encrypted voice source size changed");
        }
    }

    private static boolean matchesAt(RandomAccessFile input, long offset, byte[] expected)
            throws IOException {
        return matchesPrefixAt(input, offset, expected, expected.length);
    }

    private static boolean matchesPrefixAt(RandomAccessFile input, long offset, byte[] expected,
                                            int count) throws IOException {
        if (offset < 0 || offset > input.length() - count) return false;
        input.seek(offset);
        for (int index = 0; index < count; index++) {
            if (input.read() != (expected[index] & 255)) return false;
        }
        return true;
    }

    private static Probe bad(long size, String detail) {
        return new Probe(Status.CORRUPT, size, 0, 0, 0, detail);
    }

    private static void requireEncrypted(Probe probe) throws FormatException {
        if (!probe.isEncrypted()) throw new FormatException(probe.detail);
    }

    private static void requireReadable(File file) throws IOException {
        if (file == null || !file.isFile()) throw new IOException("Voice source is not a file");
    }

    private static File createJob(File cacheRoot) throws IOException {
        if (cacheRoot == null) throw new IOException("Voice cache directory is missing");
        Files.createDirectories(cacheRoot.toPath());
        return Files.createTempDirectory(cacheRoot.toPath(), "hchat-voice-").toFile();
    }

    private static OutputStream bufferedOutput(File file) throws IOException {
        // All paths are fixed names within a freshly created private directory.
        return new BufferedOutputStream(new FileOutputStream(file));
    }

    private static String safeName(String name) {
        int slash = Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\'));
        name = name.substring(slash + 1).replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_");
        if (name.isEmpty() || name.equals(".") || name.equals("..")) return "original.audio";
        // The original name is display metadata, not a path. Limit it separately
        // to avoid overflowing a player title or cache directory entry.
        if (name.length() > 240) name = name.substring(0, 240);
        return name;
    }

    private static String safeExtension(String name) {
        int dot = name.lastIndexOf('.');
        String extension = dot < 0 ? "" : name.substring(dot).toLowerCase(Locale.ROOT);
        if (extension.matches("\\.(silk|amr|aac|m4a|mp3|wav|ogg|opus|flac|mp4|3gp)")) {
            return extension;
        }
        return ".audio";
    }

    private static void checkCancelled() throws InterruptedIOException {
        if (Thread.currentThread().isInterrupted()) {
            throw new InterruptedIOException("Voice extraction cancelled");
        }
    }

    private static void deleteOwned(File directory, File... files) throws IOException {
        IOException failure = null;
        for (File file : files) {
            try {
                Files.deleteIfExists(file.toPath());
            } catch (IOException error) {
                if (failure == null) failure = error; else failure.addSuppressed(error);
            }
        }
        try {
            Files.deleteIfExists(directory.toPath());
        } catch (IOException error) {
            if (failure == null) failure = error; else failure.addSuppressed(error);
        }
        if (failure != null) throw failure;
    }

    private static void deleteQuietly(File file) {
        if (file != null) {
            try { Files.deleteIfExists(file.toPath()); } catch (IOException ignored) { }
        }
    }

    private static byte[] ascii(String value) {
        return value.getBytes(StandardCharsets.US_ASCII);
    }

    private static final class ParsedAudio {
        final String name;
        final long bytes;
        ParsedAudio(String name, long bytes) { this.name = name; this.bytes = bytes; }
    }

    /** Detects replacement, append/truncate and same-length ordinary writes. */
    private static final class SourceStamp {
        final String canonicalPath;
        final long bytes;
        final FileTime modified;
        final FileTime created;
        final Object fileKey;

        private SourceStamp(File source) throws IOException {
            BasicFileAttributes attrs = Files.readAttributes(source.toPath(), BasicFileAttributes.class);
            if (!attrs.isRegularFile()) throw new IOException("Voice source is not a regular file");
            canonicalPath = source.getCanonicalPath();
            bytes = attrs.size();
            modified = attrs.lastModifiedTime();
            created = attrs.creationTime();
            fileKey = attrs.fileKey();
        }

        static SourceStamp capture(File source) throws IOException { return new SourceStamp(source); }

        void verify(File source, RandomAccessFile input) throws IOException {
            SourceStamp after = capture(source);
            if (input.length() != bytes || after.bytes != bytes
                    || !modified.equals(after.modified) || !created.equals(after.created)
                    || !canonicalPath.equals(after.canonicalPath)
                    || (fileKey != null && !fileKey.equals(after.fileKey))) {
                throw new FormatException("Encrypted voice source changed during extraction");
            }
        }
    }
}
