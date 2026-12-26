package t.mma.hooks.api.media;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.os.Build;
import android.text.TextUtils;

import t.mma.dexkit.DexFinder;
import t.mma.hooks.api.core.WeChatApis;
import t.mma.hooks.api.model.WeChatMessage;
import t.mma.hooks.core.FeatureContext;
import t.mma.hooks.core.HookRegistry;
import t.mma.utils.KavaReflector;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.StringReader;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Locale;
import java.util.Set;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.xml.sax.InputSource;
import org.xml.sax.helpers.DefaultHandler;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;

/**
 * 微信图片发送 API。
 */
public final class WeChatImageApi {
    private static final String ASYNC_DEFAULT_SOURCE = "msg_raw_img_send";
    private static final String ASYNC_EXTERNAL_SOURCE = "send_wx_media_message_helper";
    private static final long MAX_MATERIALIZED_IMAGE_BYTES = 20L * 1024L * 1024L;
    private static final String WECHAT_8080_VERSION = "8.0.80";
    private static final long WECHAT_8080_CODE = 3220L;
    private static final AtomicLong cdnRequestSequence = new AtomicLong();
    private static final AtomicBoolean imageMigrationFailureLogged = new AtomicBoolean();

    public interface Logger {
        void log(String message);
    }

    public interface DownloadCallback {
        void onSuccess(File file);

        void onError(String message);
    }

    private final Context hostContext;
    private final DexFinder dexFinder;
    private final Logger logger;
    private volatile WeChatImageDownloadApi nativeDownloads;
    private volatile OriginalPath8080 originalPath8080;
    private final Set<String> nativeDownloadLoggedFailures = ConcurrentHashMap.newKeySet();
    private static final ConcurrentMap<Class<?>, Boolean> marsHookedManagerClasses =
            new ConcurrentHashMap<>();
    private static final ConcurrentMap<Class<?>, java.lang.ref.WeakReference<Object>> marsCdnManagers =
            new ConcurrentHashMap<>();

    private static boolean marsRuntimeClosed;
    private static final java.util.Map<Class<?>, Object> marsHookIdentities = new java.util.HashMap<>();
    private static final java.util.ArrayList<XC_MethodHook.Unhook> marsUnhooks = new java.util.ArrayList<>();
    public static void openMarsRuntime() {
        synchronized (marsHookedManagerClasses) { marsRuntimeClosed = false; }
    }
    public static void closeMarsRuntime() {
        java.util.List<XC_MethodHook.Unhook> release;
        synchronized (marsHookedManagerClasses) {
            marsRuntimeClosed = true;
            marsHookedManagerClasses.clear();
            marsHookIdentities.clear();
            marsCdnManagers.clear();
            release = new java.util.ArrayList<>(marsUnhooks);
            marsUnhooks.clear();
        }
        for (XC_MethodHook.Unhook handle : release) {
            try { HookRegistry.get().unhook(handle); } catch (Throwable ignored) { }
        }
    }
    public WeChatImageApi(Context hostContext, DexFinder dexFinder, Logger logger) {
        this.hostContext = hostContext;
        this.dexFinder = dexFinder;
        this.logger = logger;
        if (dexFinder != null) {
            installMarsCdnManagerHook(dexFinder.marsCdnManagerClass, logger);
        }
    }

    public boolean isAvailable() {
        return canSendSilently();
    }

    public boolean canSendSilently() {
        return hostContext != null
                && dexFinder != null
                && (dexFinder.sendImageMethod != null || canSendAsyncAppInfo());
    }

    /** Call from a WARMUP installer under DexInstallScheduler's unified serial gate. */
    public synchronized boolean installNativeDownload(FeatureContext context) {
        if (context == null) return false;
        if (nativeDownloads == null) nativeDownloads = new WeChatImageDownloadApi(context);
        try {
            return nativeDownloads.install();
        } catch (Throwable error) {
            nativeDownloadFailure("install", error);
            return false;
        }
    }

    public boolean canDownloadForMessage() {
        WeChatImageDownloadApi downloads = nativeDownloads;
        return downloads != null && downloads.isAvailable();
    }

    /** Native original mode is the default; no Activity or gallery preview is required. */
    public boolean downloadForMessage(WeChatMessage message) {
        return downloadForMessage(message, true);
    }

    public boolean downloadForMessage(WeChatMessage message, boolean requireOriginal) {
        WeChatImageDownloadApi downloads = nativeDownloads;
        if (downloads == null || message == null) return false;
        try { return downloads.submit(message, requireOriginal); }
        catch (Throwable error) {
            nativeDownloadFailure("submit", error);
            return false;
        }
    }

    /** Explicit received-normal fallback, including when ImgInfo2 retains an HD parent. */
    public boolean downloadNormalForMessage(WeChatMessage message) {
        WeChatImageDownloadApi downloads = nativeDownloads;
        if (downloads == null || message == null) return false;
        try { return downloads.submitNormal(message); }
        catch (Throwable error) {
            nativeDownloadFailure("submit", error);
            return false;
        }
    }

    public boolean isDownloadedForMessage(WeChatMessage message) {
        return isDownloadedForMessage(message, true);
    }

    public boolean isDownloadedForMessage(WeChatMessage message, boolean requireOriginal) {
        WeChatImageDownloadApi downloads = nativeDownloads;
        if (downloads == null || message == null) return false;
        try { return downloads.isDownloaded(message, requireOriginal); }
        catch (Throwable error) {
            nativeDownloadFailure("status", error);
            return false;
        }
    }

    /** One snapshot of a message's normal row and its optional reserved1 HD parent. */
    public static final class ImageDownloadInfo {
        public final long imageId, originalId, normalOffset, normalLength, originalOffset, originalLength;
        /** Production snapshots set this only after reading a matching reserved1 parent row. */
        public final boolean originalRecordAvailable;

        public ImageDownloadInfo(long imageId, long originalId, long normalOffset, long normalLength,
                                 long originalOffset, long originalLength) {
            this(imageId, originalId, normalOffset, normalLength, originalOffset, originalLength,
                    originalId > 0L && originalId != imageId);
        }

        public ImageDownloadInfo(long imageId, long originalId, long normalOffset, long normalLength,
                                 long originalOffset, long originalLength,
                                 boolean originalRecordAvailable) {
            this.imageId = imageId;
            this.originalId = originalId;
            this.normalOffset = normalOffset;
            this.normalLength = normalLength;
            this.originalOffset = originalOffset;
            this.originalLength = originalLength;
            this.originalRecordAvailable = originalRecordAvailable
                    && originalId > 0L && originalId != imageId;
        }

        public long completeLength(boolean original) {
            if (imageId <= 0 || (original && (!originalRecordAvailable
                    || originalId <= 0 || originalId == imageId))) return 0L;
            long length = original ? originalLength : normalLength;
            long offset = original ? originalOffset : normalOffset;
            return length > 0 && offset == length ? length : 0L;
        }
    }

    /**
     * Raw source fields from one message-bound image row and its optional reserved1 HD parent.
     * A nonempty path is a path/token candidate, not evidence of readability or completed quality.
     * Use resolveReadableImagePath for an explicit absolute/VFS path. Token resolver boolean
     * branches alone do not certify HD/normal quality: always validate the selected source and
     * the corresponding ImageDownloadInfo length before using its materialized contents.
     */
    public static final class ImageSourceInfo {
        /** HD parent's bigImgPath, never the normal row or a readable thumbnail fallback. */
        public final String originalPath;
        /** Normal row's bigImgPath; completion on this row alone does not certify HD. */
        public final String normalPath;
        /** Normal row's midImgPath, retained without assigning an unverified quality meaning. */
        public final String secondaryPath;
        /** Normal row's thumbImgPath, which may be a THUMBNAIL scheme token. */
        public final String thumbPath;
        /** HD parent's raw cdnImgURL or validated reserved3 image XML. Contains secrets. */
        public final String originalMetadata;
        /** Normal row's raw cdnImgURL or validated reserved3 image XML. Contains secrets. */
        public final String normalMetadata;

        private ImageSourceInfo(String originalPath, String normalPath, String secondaryPath,
                                String thumbPath, String originalMetadata, String normalMetadata) {
            this.originalPath = originalPath;
            this.normalPath = normalPath;
            this.secondaryPath = secondaryPath;
            this.thumbPath = thumbPath;
            this.originalMetadata = originalMetadata;
            this.normalMetadata = normalMetadata;
        }
    }

    private static final class ImageRow {
        long id, originalId, offset, length;
        String big = "", mid = "", thumb = "", metadata = "";
    }

    /**
     * 8.0.78/80 getBigPicPath looks up sent images by the real local message first; their
     * server id may still be zero. On 8.0.80 the conversation predicate depends on the
     * native table migration state; unmigrated ImgInfo2 rows have an account-local id
     * but may retain an empty msgTalker. Fall back to server id only on a true miss.
     */
    private static ImageRow readImageRow(WeChatMessage message, long parentId, boolean paths,
                                        ClassLoader hostLoader) {
        var database = WeChatApis.database();
        if (database == null) return null;
        boolean profile8080 = usesWeChat8080ImageProfile();
        boolean requireLocalTalker = !profile8080 || !message.isOutgoing() || requires8080ImageTalker(hostLoader);
        boolean parent = parentId > 0;
        boolean local = message.isOutgoing() && !parent;
        while (true) {
            if (!parent && !local && message.msgSvrId <= 0) return null;
            String selector = parent ? "id=?" : local
                    ? (requireLocalTalker ? "msglocalid=? AND msgTalker=?" : "msglocalid=?") : "msgSvrId=?";
            String[] args = local ? (requireLocalTalker
                    ? new String[]{Long.toString(message.msgId), message.talker}
                    : new String[]{Long.toString(message.msgId)})
                    : new String[]{Long.toString(parent ? parentId : message.msgSvrId)};
            try (var cursor = database.rawQuery("SELECT * FROM ImgInfo2 WHERE " + selector, args)) {
                if (cursor == null) return null;
                // 8.0.80/3220's getBigPicPath() resolves a sent message through
                // ImgInfoStorage.D3, which calls moveToLast() for the local-id
                // query; multiple rows are common while normal/HD transfers are
                // being reconciled, and the first row can be the stale normal row.
                boolean found = local && profile8080
                        ? cursor.moveToLast() : cursor.moveToFirst();
                if (!found) {
                    if (!local) return null;
                    local = false;
                    continue;
                }
                ImageRow row = new ImageRow();
                int id = cursor.getColumnIndex("id");
                row.id = id >= 0 ? cursor.getLong(id) : 0L;
                if (row.id <= 0 || (parent && row.id != parentId)) return null;
                int server = cursor.getColumnIndex("msgSvrId");
                long serverId = server >= 0 ? cursor.getLong(server) : 0L;
                if (profile8080 && serverId < 0L) return null;
                boolean localIdentityMatches = false;
                if (message.isOutgoing()) {
                    int msg = cursor.getColumnIndex("msglocalid"), room = cursor.getColumnIndex("msgTalker");
                    long localId = msg >= 0 ? cursor.getLong(msg) : 0L;
                    String talker = room >= 0 ? safeString(cursor.getString(room)) : "";
                    if (server < 0 || ((local || localId != 0) && localId != message.msgId)
                            || ((local && requireLocalTalker || !talker.isEmpty())
                            && !talker.equals(message.talker))) return null;
                    localIdentityMatches = msg >= 0 && localId == message.msgId
                            && (talker.equals(message.talker) || !requireLocalTalker && talker.isEmpty());
                }
                if (server >= 0 && serverId != message.msgSvrId && !((parent || local) && serverId == 0L)
                        && !(message.isOutgoing() && message.msgSvrId <= 0 && localIdentityMatches)) return null;
                if (!parent) {
                    int link = cursor.getColumnIndex("reserved1");
                    row.originalId = link >= 0 ? cursor.getLong(link) : 0L;
                    if (row.originalId == row.id) row.originalId = 0L;
                }
                if (!paths) {
                    int offset = cursor.getColumnIndex("offset"), length = cursor.getColumnIndex("totalLen");
                    row.offset = offset >= 0 ? cursor.getLong(offset) : 0L;
                    row.length = length >= 0 ? cursor.getLong(length) : 0L;
                    return row;
                }
                int big = cursor.getColumnIndex("bigImgPath"), metadata = cursor.getColumnIndex("cdnImgURL");
                if (big >= 0) row.big = safeString(cursor.getString(big));
                if (metadata >= 0) row.metadata = safeString(cursor.getString(metadata));
                if (row.metadata.trim().isEmpty()) {
                    // Historical ImgInfo2.gJC persists this row's CDN XML in reserved3.
                    int index = cursor.getColumnIndex("reserved3");
                    row.metadata = index >= 0 ? validatedReservedImageMetadata(cursor.getString(index)) : "";
                }
                if (!parent) {
                    int mid = cursor.getColumnIndex("midImgPath"), thumb = cursor.getColumnIndex("thumbImgPath");
                    if (mid >= 0) row.mid = safeString(cursor.getString(mid));
                    if (thumb >= 0) row.thumb = safeString(cursor.getString(thumb));
                }
                return row;
            }
        }
    }

    private static boolean usesWeChat8080ImageProfile() {
        try {
            var version = WeChatApis.version();
            return version != null
                    && WECHAT_8080_VERSION.equals(version.versionName())
                    && version.versionCode() == WECHAT_8080_CODE;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** Native D3 checks this persisted flag on every lookup, including after migration/account changes. */
    private static boolean requires8080ImageTalker(ClassLoader hostLoader) {
        try {
            Class<?> owner = KavaReflector.loadClass("yx0.t", hostLoader);
            Method migrated = KavaReflector.findDeclaredMethod(owner, "B3", String.class);
            if (migrated == null || migrated.getReturnType() != boolean.class
                    || !KavaReflector.isStatic(migrated) || KavaReflector.isAbstract(migrated)) {
                throw new NoSuchMethodException("yx0.t.B3(Ljava/lang/String;)Z");
            }
            Object value = KavaReflector.invokeOrThrow(migrated, null, "ImgInfo2");
            if (!(value instanceof Boolean)) throw new IllegalStateException("Invalid image migration state");
            return (Boolean) value;
        } catch (Throwable error) {
            // Unknown layout retains the stricter selector; never try a local-only query on a miss.
            if (imageMigrationFailureLogged.compareAndSet(false, true)) {
                t.mma.utils.HLog.e("[Hchat:ImageSourceInfo] 微信8.0.80/3220 stage=migration"
                        + " target=yx0.t.B3(Ljava/lang/String;)Z", error);
            }
            return true;
        }
    }

    /** Read fresh source fields for an actual image message, never a transient quote. */
    public ImageSourceInfo imageSourceInfoForMessage(WeChatMessage message) {
        if (message == null || !message.isImage() || message.msgId <= 0
                || (!message.isOutgoing() && message.msgSvrId <= 0)
                || message.talker.trim().isEmpty()) return null;
        try {
            ClassLoader loader = imagePathClassLoader();
            ImageRow row = readImageRow(message, 0, true, loader);
            if (row == null) return null;
            ImageRow hd = null;
            if (row.originalId > 0) {
                try { hd = readImageRow(message, row.originalId, true, loader); }
                catch (Throwable error) { imageSourceFailure("parent", error); }
            }
            return new ImageSourceInfo(hd == null ? "" : hd.big, row.big, row.mid, row.thumb,
                    hd == null ? "" : hd.metadata, row.metadata);
        } catch (Throwable error) {
            imageSourceFailure("received", error);
            return null;
        }
    }

    /** Recognize only this row's explicit image CDN XML, without merging URLs/AES across nodes. */
    private static String validatedReservedImageMetadata(String raw) {
        if (raw == null || raw.trim().isEmpty() || raw.length() > 2 * 1024 * 1024) return "";
        String upper = raw.toUpperCase(Locale.ROOT);
        if (upper.contains("<!DOCTYPE") || upper.contains("<!ENTITY")) return "";
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setNamespaceAware(false);
            factory.setExpandEntityReferences(false);
            try { factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true); } catch (Exception ignored) { }
            try { factory.setFeature("http://xml.org/sax/features/external-general-entities", false); } catch (Exception ignored) { }
            try { factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false); } catch (Exception ignored) { }
            var parser = factory.newDocumentBuilder();
            parser.setEntityResolver((publicId, systemId) -> { throw new org.xml.sax.SAXException("External entity disabled"); });
            // The parser's default error handler can print raw XML/AES in diagnostics to stderr.
            parser.setErrorHandler(new DefaultHandler() {
                @Override public void error(org.xml.sax.SAXParseException error) throws org.xml.sax.SAXException { throw error; }
                @Override public void fatalError(org.xml.sax.SAXParseException error) throws org.xml.sax.SAXException { throw error; }
            });
            Document document = parser.parse(new InputSource(new StringReader(raw)));
            Element root = document.getDocumentElement(), image = null;
            if (root == null) return "";
            if ("img".equals(root.getTagName())) {
                image = root;
            } else if ("msg".equals(root.getTagName())) {
                for (var node = root.getFirstChild(); node != null; node = node.getNextSibling()) {
                    if (node instanceof Element && "img".equals(((Element) node).getTagName())) {
                        if (image != null) return ""; // Ambiguous sibling payloads are not combined.
                        image = (Element) node;
                    }
                }
            }
            if (image == null || image.getAttribute("aeskey").trim().isEmpty()) return "";
            return !image.getAttribute("cdnbigimgurl").trim().isEmpty()
                    || !image.getAttribute("cdnmidimgurl").trim().isEmpty() ? raw : "";
        } catch (Exception ignored) {
            // reserved3 is optional; arbitrary text/malformed XML is simply not image metadata.
            return "";
        }
    }

    private void imageSourceFailure(String stage, Throwable error) {
        if (nativeDownloadLoggedFailures.add("source-" + stage)) {
            // Database errors can embed cdnImgURL/XML/AES values in messages, causes or stacks.
            // Log only a fixed stage and exception type, without retaining the raw throwable.
            t.mma.utils.HLog.w("[Hchat:ImageSourceInfo] stage=" + stage
                    + " exception=" + error.getClass().getSimpleName());
        }
    }

    /** Cache status is available even before the optional native constructor has been installed. */
    public ImageDownloadInfo imageDownloadInfoForMessage(WeChatMessage message) {
        try { return readImageDownloadInfo(message, imagePathClassLoader()); }
        catch (Throwable error) { nativeDownloadFailure("length", error); return null; }
    }

    static ImageDownloadInfo readImageDownloadInfo(WeChatMessage message) {
        return readImageDownloadInfo(message, WeChatImageApi.class.getClassLoader());
    }

    static ImageDownloadInfo readImageDownloadInfo(WeChatMessage message, ClassLoader hostLoader) {
        if (message == null || !message.isImage() || message.msgId <= 0
                || (!message.isOutgoing() && message.msgSvrId <= 0)
                || message.talker.trim().isEmpty()) return null;
        if (message.isOutgoing()) {
            ImageRow row = readImageRow(message, 0, false, hostLoader);
            if (row == null) return null;
            ImageRow hd = row.originalId > 0 ? readImageRow(message, row.originalId, false, hostLoader) : null;
            return new ImageDownloadInfo(row.id, row.originalId, row.offset, row.length,
                    hd == null ? 0 : hd.offset, hd == null ? 0 : hd.length, hd != null);
        }
        var database = WeChatApis.database();
        if (database == null) return null;
        long id, originalId, offset, length;
        try (var cursor = database.rawQuery(
                "SELECT id, reserved1, offset, totalLen FROM ImgInfo2 WHERE msgSvrId=?",
                new String[]{Long.toString(message.msgSvrId)})) {
            if (cursor == null || !cursor.moveToFirst() || cursor.getLong(0) <= 0) return null;
            id = cursor.getLong(0);
            originalId = cursor.getLong(1);
            if (originalId == id) originalId = 0L; // An invalid self-link cannot certify a separate HD.
            offset = cursor.getLong(2);
            length = cursor.getLong(3);
        }
        long originalOffset = 0L, originalLength = 0L;
        boolean originalRecordAvailable = false;
        if (originalId > 0 && originalId != id) {
            try (var cursor = database.rawQuery(
                    "SELECT id, msgSvrId, offset, totalLen FROM ImgInfo2 WHERE id=?",
                    new String[]{Long.toString(originalId)})) {
                if (cursor != null && cursor.moveToFirst()) {
                    long parentId = cursor.getLong(0);
                    long parentServerId = cursor.getLong(1);
                    if (parentId == originalId
                            && (parentServerId == 0L || parentServerId == message.msgSvrId)) {
                        originalRecordAvailable = true;
                        originalOffset = cursor.getLong(2);
                        originalLength = cursor.getLong(3);
                    }
                }
            }
        }
        return new ImageDownloadInfo(id, originalId, offset, length, originalOffset, originalLength,
                originalRecordAvailable);
    }

    /** Positive only for a fully downloaded HD parent, never a completed normal image. */
    public long originalLengthForMessage(WeChatMessage message) {
        ImageDownloadInfo info = imageDownloadInfoForMessage(message);
        return info != null ? info.completeLength(true) : 0L;
    }

    private void nativeDownloadFailure(String stage, Throwable error) {
        // One original stack per stage and API lifetime, never a stack on every 250ms poll.
        if (nativeDownloadLoggedFailures.add(stage)) {
            t.mma.utils.HLog.e("[Hchat:NativeImageDownload] stage=" + stage, error);
        }
    }

    public boolean canDownloadCdn() {
        installMarsCdnManagerHook(dexFinder != null ? dexFinder.marsCdnManagerClass : null, logger);
        return dexFinder != null && dexFinder.isMarsCdnReady();
    }

    public String cdnDiagnostics() {
        installMarsCdnManagerHook(dexFinder != null ? dexFinder.marsCdnManagerClass : null, logger);
        if (dexFinder == null) return "dexFinder=null";
        return "marsReady=" + dexFinder.isMarsCdnReady()
                + " managerClass=" + (dexFinder.marsCdnManagerClass != null)
                + " requestClass=" + (dexFinder.marsCdnDownloadRequestClass != null)
                + " callbackClass=" + (dexFinder.marsCdnDownloadCallbackClass != null)
                + " startMethod=" + (dexFinder.marsCdnStartDownloadMethod != null)
                + " managerInstance="
                + (resolveMarsCdnManager(dexFinder.marsCdnManagerClass) != null);
    }

    public boolean send(String talker, String imagePath) {
        return sendInternal(talker, imagePath, "", false);
    }

    public boolean send(String talker, String imagePath, String appId) {
        return sendInternal(talker, imagePath, appId, false);
    }

    public boolean sendOriginal(String talker, String imagePath) {
        return sendInternal(talker, imagePath, "", true);
    }

    private boolean sendInternal(String talker, String imagePath, String appId, boolean original) {
        if (TextUtils.isEmpty(talker) || TextUtils.isEmpty(imagePath)) {
            log("发送图片失败: talker/imagePath为空");
            return false;
        }
        File file = new File(imagePath);
        if (!file.isFile() || !file.canRead() || file.length() == 0L) {
            log("发送图片失败: 文件不存在 " + imagePath);
            return false;
        }
        if (!canSendSilently()) {
            log("发送图片失败: API未就绪");
            return false;
        }
        try {
            if (!TextUtils.isEmpty(appId) && shouldUseAsyncAppInfo() && canSendAsyncAppInfo()) {
                if (sendAsyncAppInfo(talker, imagePath, appId)) {
                    return true;
                }
                log("新版图片appid链路失败，回退短签名");
            }
            Method method = dexFinder.sendImageMethod;
            if (method == null) {
                log("发送图片失败: 短签名API未就绪");
                return false;
            }
            Object target = targetFor(method);
            if (!KavaReflector.isStatic(method) && target == null) {
                log("发送图片失败: 无法创建 " + method.getDeclaringClass().getName());
                return false;
            }
            KavaReflector.invokeOrThrow(method, target,
                    buildSendImageArgs(method, talker, imagePath, appId, original));
            return true;
        } catch (Throwable e) {
            log("发送图片异常: " + e.getMessage());
            return false;
        }
    }

    public boolean downloadCdn(String md5, String cdnUrl, String aesKey, String savePath, int fileType) {
        return downloadCdn(md5, cdnUrl, aesKey, savePath, fileType, 0, null);
    }

    public boolean downloadCdn(
            String md5,
            String cdnUrl,
            String aesKey,
            String savePath,
            int fileType,
            DownloadCallback callback
    ) {
        return downloadCdn(md5, cdnUrl, aesKey, savePath, fileType, 0, callback);
    }

    public boolean downloadCdn(
            String md5,
            String cdnUrl,
            String aesKey,
            String savePath,
            int fileType,
            int totalLen
    ) {
        return downloadCdn(md5, cdnUrl, aesKey, savePath, fileType, totalLen, null);
    }

    public boolean downloadCdn(
            String md5,
            String cdnUrl,
            String aesKey,
            String savePath,
            int fileType,
            int totalLen,
            DownloadCallback callback
    ) {
        DownloadCallbackState callbackState = new DownloadCallbackState(callback, savePath);
        if (TextUtils.isEmpty(cdnUrl) || TextUtils.isEmpty(aesKey) || TextUtils.isEmpty(savePath)) {
            log("下载图片失败: cdnUrl/aesKey/savePath为空");
            callbackState.error("cdnUrl/aesKey/savePath为空");
            return false;
        }
        if (!canDownloadCdn()) {
            log("下载图片失败: CDN API未就绪");
            callbackState.error("CDN API未就绪");
            return false;
        }
        try {
            installMarsCdnManagerHook(dexFinder.marsCdnManagerClass, logger);
            File target = new File(savePath);
            File parent = target.getParentFile();
            if (parent != null && !parent.isDirectory()) parent.mkdirs();

            if (!dexFinder.isMarsCdnReady()) {
                log("下载图片失败: Mars CDN API未就绪");
                callbackState.error("Mars CDN API未就绪");
                return false;
            }

            boolean submitted = downloadByMarsCdn(cdnUrl, aesKey, savePath, fileType, callbackState);
            if (!submitted) callbackState.error("CDN任务提交失败");
            return submitted;
        } catch (Throwable e) {
            log("下载图片异常: " + e.getClass().getSimpleName() + ": " + e.getMessage());
            callbackState.error(e.getClass().getSimpleName() + ": " + e.getMessage());
            return false;
        }
    }

    public String resolveBestAvailablePath(Object nativeMessage) {
        Method method = dexFinder != null ? dexFinder.imageBestPathMethod : null;
        if (nativeMessage == null || method == null) return "";
        Class<?>[] params = method.getParameterTypes();
        if (params.length != 1 || !params[0].isInstance(nativeMessage)) return "";
        try {
            Object storage = KavaReflector.isStatic(method) ? null : imageStorage(method.getDeclaringClass());
            if (!KavaReflector.isStatic(method) && storage == null) return "";
            String path = (String) KavaReflector.invoke(method, storage, nativeMessage);
            if (TextUtils.isEmpty(path)) return "";
            File candidate = new File(path);
            if (!candidate.isAbsolute() && !path.contains("://")) return resolveImageStoragePath(path);
            return materializeImagePath(path, method.getDeclaringClass().getClassLoader(), true);
        } catch (Throwable e) {
            log("解析图片原图路径异常: " + e.getClass().getSimpleName());
            return "";
        }
    }

    public String resolvePathToken(String token) {
        Method method = dexFinder != null ? dexFinder.imageTokenPathMethod : null;
        if (TextUtils.isEmpty(token) || method == null) return "";
        try {
            String direct = materializeImagePath(token, method.getDeclaringClass().getClassLoader());
            if (!direct.isEmpty()) return direct;
            Object target = imageStorage(method.getDeclaringClass());
            if (target == null) return "";
            String best = "";
            for (boolean original : new boolean[]{true, false}) {
                String path = (String) KavaReflector.invoke(method, target, token, original);
                if (TextUtils.isEmpty(path)) continue;
                String readable = materializeImagePath(
                        path,
                        method.getDeclaringClass().getClassLoader());
                if (!readable.isEmpty()
                        && (best.isEmpty() || new File(readable).length() > new File(best).length())) {
                    best = readable;
                }
            }
            return best;
        } catch (Throwable e) {
            log("解析图片路径标识异常: " + e.getMessage());
            return "";
        }
    }

    /**
     * Compatibility alias for the native token resolver's true boolean branch.
     * That flag may control directory creation rather than image quality; neither this method's
     * historical name nor a readable result certifies HD. Validate parent path/length/contents.
     */
    public String resolveOriginalPathToken(String token) {
        return resolveImagePathToken(token, true);
    }

    /**
     * Invoke exactly one native token boolean branch and refresh its VFS copy, without a
     * file-size fallback. The parameter name is retained for compatibility, not a quality claim.
     */
    public String resolveImagePathToken(String token, boolean original) {
        Method method = dexFinder != null ? dexFinder.imageTokenPathMethod : null;
        if (TextUtils.isEmpty(token) || method == null) return "";
        try {
            Object target = imageStorage(method.getDeclaringClass());
            if (target == null) return "";
            String path = (String) KavaReflector.invoke(method, target, token, original);
            return materializeImagePath(path, method.getDeclaringClass().getClassLoader(), true);
        } catch (Throwable e) {
            log("解析图片路径标识异常: " + e.getMessage());
            return "";
        }
    }

    /**
     * Resolve an already selected readable image path without requiring token-path discovery.
     * THUMBNAIL schemes identify tokens rather than readable files and are deliberately rejected.
     */
    public String resolveReadableImagePath(String path) {
        if (TextUtils.isEmpty(path) || Thread.currentThread().isInterrupted()
                || path.regionMatches(true, 0, "THUMBNAIL://", 0, "THUMBNAIL://".length())
                || path.regionMatches(true, 0, "THUMBNAIL_DIRPATH://", 0, "THUMBNAIL_DIRPATH://".length())) return "";
        try {
            File direct = new File(path);
            if (!direct.isAbsolute() && !path.regionMatches(true, 0, "vfs://", 0, 6)) return "";
            String readable = materializeImagePath(path, imagePathClassLoader(), true);
            if (readable.isEmpty()) return "";
            File resolved = new File(readable);
            return resolved.isFile() && resolved.canRead() && resolved.length() > 0L
                    && resolved.length() <= MAX_MATERIALIZED_IMAGE_BYTES ? readable : "";
        } catch (Throwable error) {
            log("解析图片可读路径异常: " + error.getClass().getSimpleName());
            return "";
        }
    }

    /**
     * Expand a DB-selected bigImgPath/midImgPath through the discovered image2 storage resolver.
     * This is not a thumbnail-token resolver and never infers image quality from readability.
     * The native four-argument resolver is invoked with empty prefix/suffix and mkdir=false.
     */
    public String resolveImageStoragePath(String path) {
        if (TextUtils.isEmpty(path) || Thread.currentThread().isInterrupted()
                || path.regionMatches(true, 0, "THUMBNAIL://", 0, "THUMBNAIL://".length())
                || path.regionMatches(true, 0, "THUMBNAIL_DIRPATH://", 0, "THUMBNAIL_DIRPATH://".length())) return "";
        try {
            File direct = new File(path);
            if (direct.isAbsolute() || path.regionMatches(true, 0, "vfs://", 0, 6)) {
                String readable = resolveReadableImagePath(path);
                if (!readable.isEmpty()) return readable;
            }
            Method method = dexFinder != null ? dexFinder.imageStoragePathMethod : null;
            if (method == null || method.getReturnType() != String.class) return "";
            Class<?>[] types = method.getParameterTypes();
            if (types.length != 4 || types[0] != String.class || types[1] != String.class
                    || types[2] != String.class || types[3] != boolean.class) return "";
            Object storage = KavaReflector.isStatic(method) ? null : imageStorage(method.getDeclaringClass());
            if (!KavaReflector.isStatic(method) && storage == null) return "";
            String resolved = (String) KavaReflector.invokeOrThrow(method, storage, path, "", "", false);
            return resolveReadableImagePath(resolved);
        } catch (Throwable error) {
            imageSourceFailure("path", error);
            return "";
        }
    }

    /**
     * Resolve only the selected parent's ORIGIN_IMAGE resource using an existing native message.
     * Unlike getBigPicPath, this read-only 8.0.80 branch never falls back to MID_IMAGE.
     * The caller must still bind the parent key, independent length, exclusions and decoded bytes.
     * Other profiles deliberately return empty; the legacy storage APIs are unchanged.
     */
    public String resolveOriginalImageStoragePath(Object nativeMessage, String parentPath) {
        if (!usesWeChat8080ImageProfile() || nativeMessage == null || TextUtils.isEmpty(parentPath)
                || Thread.currentThread().isInterrupted()
                || parentPath.regionMatches(true, 0, "THUMBNAIL", 0, "THUMBNAIL".length())) return "";
        try {
            ClassLoader loader = nativeMessage.getClass().getClassLoader();
            OriginalPath8080 binding = originalPath8080;
            if (binding == null || binding.loader != loader) {
                binding = new OriginalPath8080(loader);
                originalPath8080 = binding;
            }
            if (!binding.messageClass.isInstance(nativeMessage)) return "";
            // Resolve the service afresh: cache descriptors, never an account-owned service/message.
            Object service = KavaReflector.invokeOrThrow(binding.getService, null, binding.serviceInterface);
            if (!binding.owner.isInstance(service) || Thread.currentThread().isInterrupted()) return "";
            String path = (String) KavaReflector.invokeOrThrow(binding.path, service,
                    nativeMessage, binding.originalType, parentPath, "", "", false, false);
            if (Thread.currentThread().isInterrupted() || TextUtils.isEmpty(path)) return "";
            String readable = materializeImagePath(path, loader, true);
            if (readable.isEmpty()) return "";
            File resolved = new File(readable);
            return resolved.isFile() && resolved.canRead() && resolved.length() > 0L
                    && resolved.length() <= MAX_MATERIALIZED_IMAGE_BYTES ? readable : "";
        } catch (Throwable error) {
            if (nativeDownloadLoggedFailures.add("original-path-8080")) {
                t.mma.utils.HLog.e("[Hchat:ImageOriginalPath] 微信8.0.80/3220 stage=resolve"
                        + " target=mc0.b.Nj(f9,e0,String,String,String,boolean,boolean):String", error);
            }
            return "";
        }
    }

    /** Fixed, smali-verified ABI; no speculative method scan or DexKit lookup on the worker. */
    private static final class OriginalPath8080 {
        final ClassLoader loader;
        final Class<?> messageClass, owner, serviceInterface;
        final Method getService, path;
        final Object originalType;

        OriginalPath8080(ClassLoader loader) throws Exception {
            this.loader = loader;
            messageClass = KavaReflector.loadClass("com.tencent.mm.storage.f9", loader);
            owner = KavaReflector.loadClass("mc0.b", loader);
            serviceInterface = KavaReflector.loadClass("ep3.u0", loader);
            Class<?> type = KavaReflector.loadClass("jv5.e0", loader);
            Class<?> services = KavaReflector.loadClass("fi5.n0", loader);
            Class<?> serviceBase = KavaReflector.loadClass("fi5.m", loader);
            if (messageClass == null || owner == null || serviceInterface == null || type == null
                    || services == null || serviceBase == null || !type.isEnum()
                    || !serviceInterface.isInterface() || !serviceInterface.isAssignableFrom(owner)
                    || !serviceBase.isAssignableFrom(owner)) {
                throw new ClassNotFoundException("8.0.80 original image service ABI unavailable");
            }
            // Smali declares field `g`, constructed with the enum name ORIGIN_IMAGE.
            // Validate both the obfuscated field and its semantic value before use.
            Field originField = KavaReflector.findDeclaredField(type, "g");
            if (originField == null || !KavaReflector.isStatic(originField) || originField.getType() != type) {
                throw new NoSuchFieldException("jv5.e0.g (ORIGIN_IMAGE)");
            }
            originalType = KavaReflector.readFieldOrThrow(originField, null);
            if (!(originalType instanceof Enum) || !"ORIGIN_IMAGE".equals(((Enum<?>) originalType).name())) {
                throw new NoSuchFieldException("jv5.e0.g is not ORIGIN_IMAGE");
            }
            getService = KavaReflector.findDeclaredMethod(services, "c", Class.class);
            path = KavaReflector.findDeclaredMethod(owner, "Nj", messageClass, type,
                    String.class, String.class, String.class, boolean.class, boolean.class);
            if (getService == null || !KavaReflector.isStatic(getService)
                    || KavaReflector.isAbstract(getService) || getService.getReturnType() != serviceBase
                    || path == null || KavaReflector.isStatic(path) || KavaReflector.isAbstract(path)
                    || path.getReturnType() != String.class) {
                throw new NoSuchMethodException("8.0.80 read-only original image path ABI unavailable");
            }
        }
    }

    private ClassLoader imagePathClassLoader() {
        Method[] methods = {
                dexFinder != null ? dexFinder.imageStoragePathMethod : null,
                dexFinder != null ? dexFinder.imageTokenPathMethod : null,
                dexFinder != null ? dexFinder.imageBestPathMethod : null,
                dexFinder != null ? dexFinder.imageStorageGetterMethod : null
        };
        for (Method method : methods) {
            if (method != null && method.getDeclaringClass().getClassLoader() != null) {
                return method.getDeclaringClass().getClassLoader();
            }
        }
        if (hostContext != null && hostContext.getClassLoader() != null) {
            return hostContext.getClassLoader();
        }
        return WeChatImageApi.class.getClassLoader();
    }

    private String materializeImagePath(String path, ClassLoader classLoader) {
        return materializeImagePath(path, classLoader, false);
    }

    private synchronized String materializeImagePath(String path, ClassLoader classLoader, boolean refresh) {
        if (TextUtils.isEmpty(path) || Thread.currentThread().isInterrupted()) return "";
        File direct = new File(path);
        if (direct.isFile()) return direct.getAbsolutePath();
        if (hostContext == null) return "";

        File dir = new File(hostContext.getCacheDir(), "Hchat_message_image");
        if (!dir.isDirectory() && !dir.mkdirs()) return "";
        File target = new File(dir, "image_" + Integer.toHexString(path.hashCode()) + ".jpg");
        // Original downloads may replace a partial VFS file at the same path. Never keep serving
        // its first materialized copy throughout polling; publish a fresh copy atomically.
        if (!refresh && target.isFile() && target.length() > 0L) return target.getAbsolutePath();

        InputStream input = openVfsInputStream(classLoader, path);
        if (input == null) return "";
        File pending = null;
        try (InputStream stream = input) {
            pending = File.createTempFile("image-copy-", ".tmp", dir);
            try (FileOutputStream output = new FileOutputStream(pending, false)) {
                byte[] buffer = new byte[8192];
                int read;
                long total = 0L;
                while ((read = stream.read(buffer)) != -1) {
                    if (Thread.currentThread().isInterrupted()) return "";
                    if (read == 0) continue;
                    total += read;
                    if (refresh && total > MAX_MATERIALIZED_IMAGE_BYTES) return "";
                    output.write(buffer, 0, read);
                }
            }
            if (pending.length() <= 0L || Thread.currentThread().isInterrupted()) return "";
            try {
                java.nio.file.Files.move(pending.toPath(), target.toPath(),
                        java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            } catch (java.nio.file.AtomicMoveNotSupportedException ignored) {
                java.nio.file.Files.move(pending.toPath(), target.toPath(),
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
            return target.getAbsolutePath();
        } catch (Throwable e) {
            log("读取图片VFS路径异常: " + e.getClass().getSimpleName());
            return "";
        } finally {
            if (pending != null) pending.delete();
        }
    }

    private InputStream openVfsInputStream(ClassLoader classLoader, String path) {
        if (classLoader == null || TextUtils.isEmpty(path)) return null;
        for (String className : new String[]{"com.tencent.mm.vfs.z6", "com.tencent.mm.vfs.w6", "com.tencent.mm.vfs.p6"}) {
            Class<?> clazz = KavaReflector.loadClass(className, classLoader);
            if (clazz == null) continue;
            for (String methodName : new String[]{"E", "F"}) {
                Method method = KavaReflector.findMethod(clazz, methodName, String.class);
                if (method == null || !KavaReflector.isStatic(method)
                        || !InputStream.class.isAssignableFrom(method.getReturnType())) continue;
                Object value = KavaReflector.invoke(method, null, path);
                if (value instanceof InputStream) return (InputStream) value;
            }
            for (Method method : KavaReflector.declaredMethods(clazz)) {
                if (!Modifier.isStatic(method.getModifiers())) continue;
                if (method.getReturnType() != InputStream.class) continue;
                Class<?>[] params = method.getParameterTypes();
                if (params.length != 1 || params[0] != String.class) continue;
                Object value = KavaReflector.invoke(method, null, path);
                if (value instanceof InputStream) return (InputStream) value;
            }
        }
        return null;
    }

    private Object imageStorage(Class<?> storageClass) {
        Method getter = dexFinder != null ? dexFinder.imageStorageGetterMethod : null;
        if (getter != null && KavaReflector.isStatic(getter)
                && getter.getParameterTypes().length == 0
                && getter.getReturnType() == storageClass) {
            Object storage = KavaReflector.invoke(getter, null);
            if (storageClass.isInstance(storage)) return storage;
        }
        return WeChatInternalServices.getService(dexFinder, storageClass);
    }

    private Object newInstance(Class<?> clazz) {
        if (clazz == null) return null;
        try {
            return KavaReflector.newInstance(KavaReflector.findConstructor(clazz));
        } catch (Throwable e) {
            log("创建图片发送器失败: " + clazz.getName() + " " + e.getMessage());
            return null;
        }
    }

    public static void installMarsCdnManagerHook(ClassLoader classLoader, Logger logger) {
        Class<?> clazz = KavaReflector.loadClass("com.tencent.mars.cdn.CdnManager", classLoader);
        installMarsCdnManagerHook(clazz, logger);
    }

    public static void installMarsCdnManagerHook(Class<?> managerClass, Logger logger) {
        synchronized (marsHookedManagerClasses) {
        if (marsRuntimeClosed || managerClass == null
                || (marsHookedManagerClasses.size() >= 4 && !marsHookedManagerClasses.containsKey(managerClass))
                || marsHookedManagerClasses.putIfAbsent(managerClass, Boolean.TRUE) != null) {
            return;
        }
        int firstHandle = marsUnhooks.size();
        final Object hookIdentity = new Object();
        marsHookIdentities.put(managerClass, hookIdentity);
        try {
            XC_MethodHook captureConstructedManager = new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    synchronized (marsHookedManagerClasses) {
                        if (marsHookIdentities.get(managerClass) != hookIdentity) return;
                        rememberMarsCdnManager(managerClass, param != null ? param.thisObject : null);
                    }
                }
            };
            Set<XC_MethodHook.Unhook> unhooks = XposedBridge.hookAllConstructors(
                    managerClass,
                    captureConstructedManager);
            for (XC_MethodHook.Unhook unhook : unhooks) {
                HookRegistry.get().add(unhook);
                marsUnhooks.add(unhook);
            }
            Set<XC_MethodHook.Unhook> startUnhooks = XposedBridge.hookAllMethods(
                    managerClass,
                    "startC2CDownload",
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            synchronized (marsHookedManagerClasses) {
                                if (marsHookIdentities.get(managerClass) != hookIdentity) return;
                                rememberMarsCdnManager(managerClass, param != null ? param.thisObject : null);
                            }
                        }
                    });
            for (XC_MethodHook.Unhook unhook : startUnhooks) {
                HookRegistry.get().add(unhook);
                marsUnhooks.add(unhook);
            }
        } catch (Throwable e) {
            for (int i = marsUnhooks.size() - 1; i >= firstHandle; i--) {
                XC_MethodHook.Unhook handle = marsUnhooks.remove(i);
                try { HookRegistry.get().unhook(handle); } catch (Throwable ignored) { }
            }
            marsHookedManagerClasses.remove(managerClass);
            marsHookIdentities.remove(managerClass);
            logStatic(logger, "Mars CDN实例捕获Hook安装失败: " + e.getMessage());
        }
            }
    }
    private static Object resolveMarsCdnManager(Class<?> managerClass) {
        if (managerClass == null) return null;
        java.lang.ref.WeakReference<Object> reference = marsCdnManagers.get(managerClass);
        Object cached = reference != null ? reference.get() : null;
        if (managerClass.isInstance(cached)) return cached;
        if (cached != null) marsCdnManagers.remove(managerClass, reference);

        ClassLoader classLoader = managerClass.getClassLoader();
        Object manager = managerFromStaticMarsContext(managerClass, classLoader);
        if (manager == null) {
            manager = managerFromLegacyMarsContext(managerClass, classLoader);
        }
        if (manager == null) {
            manager = KavaReflector.staticInstance(managerClass);
        }
        return rememberMarsCdnManager(managerClass, manager);
    }

    private static Object managerFromStaticMarsContext(
            Class<?> managerClass,
            ClassLoader classLoader
    ) {
        Class<?> marsContextClass = KavaReflector.loadClass(
                "com.tencent.mars.MarsContext",
                classLoader);
        Method getManager = KavaReflector.findMethod(
                marsContextClass,
                "getManager",
                Class.class);
        if (!KavaReflector.isStatic(getManager)) return null;
        Object manager = KavaReflector.invoke(getManager, null, managerClass);
        return managerClass.isInstance(manager) ? manager : null;
    }

    private static Object managerFromLegacyMarsContext(
            Class<?> managerClass,
            ClassLoader classLoader
    ) {
        Class<?> marsClass = KavaReflector.loadClass("com.tencent.mars.Mars2", classLoader);
        Method getContext = KavaReflector.findMethod(marsClass, "getContext");
        if (!KavaReflector.isStatic(getContext)) return null;
        Object context = KavaReflector.invoke(getContext, null);
        if (context == null) return null;
        Method getManager = KavaReflector.findMethod(
                context.getClass(),
                "getManager",
                Class.class);
        Object manager = KavaReflector.invoke(getManager, context, managerClass);
        return managerClass.isInstance(manager) ? manager : null;
    }

    private static Object rememberMarsCdnManager(Class<?> managerClass, Object manager) {
        if (managerClass == null || !managerClass.isInstance(manager)) return null;
        synchronized (marsHookedManagerClasses) {
            if (marsRuntimeClosed || !marsHookedManagerClasses.containsKey(managerClass)) return manager;
            marsCdnManagers.put(managerClass, new java.lang.ref.WeakReference<>(manager));
        }
        return manager;
    }

    private boolean downloadByMarsCdn(
            String cdnUrl,
            String aesKey,
            String savePath,
            int fileType,
            DownloadCallbackState callbackState
    ) {
        Object manager = resolveMarsCdnManager(dexFinder.marsCdnManagerClass);
        if (manager == null) {
            log("Mars CDN未提交: 尚未捕获CdnManager实例");
            return false;
        }
        try {
            Object request = KavaReflector.newInstance(KavaReflector.findConstructor(dexFinder.marsCdnDownloadRequestClass));
            if (request == null) {
                log("Mars CDN未提交: 无法创建C2CDownloadRequest");
                return false;
            }
            String fileKey = generateFkStyleFileKey(cdnUrl);
            callSetter(request, "setFileKey", fileKey);
            callSetter(request, "setFileid", cdnUrl);
            callSetter(request, "setAeskey", aesKey);
            callSetter(request, "setFileType", fileType > 0 ? fileType : 2);
            callSetter(request, "setSavePath2", savePath);
            callSetter(request, "setBizid", 1);
            callSetter(request, "setApptype", 1);
            Method build = KavaReflector.findMethod(request.getClass(), "build");
            if (build != null) KavaReflector.invokeOrThrow(build, request);

            Object callback = Proxy.newProxyInstance(
                    dexFinder.marsCdnDownloadCallbackClass.getClassLoader(),
                    new Class<?>[]{dexFinder.marsCdnDownloadCallbackClass},
                    marsCallbackHandler(fileKey, callbackState));
            Object result = KavaReflector.invokeOrThrow(
                    dexFinder.marsCdnStartDownloadMethod,
                    manager,
                    request,
                    callback);
            if (result instanceof Boolean) return (Boolean) result;
            if (result instanceof Number) return ((Number) result).intValue() >= 0;
            throw new IllegalStateException("Mars CDN提交未返回状态");
        } catch (Throwable e) {
            log("Mars CDN提交异常: " + e.getClass().getSimpleName() + ": " + e.getMessage());
            callbackState.error(e.getClass().getSimpleName() + ": " + e.getMessage());
            return false;
        }
    }

    private InvocationHandler marsCallbackHandler(String fileKey, DownloadCallbackState callbackState) {
        return (proxy, method, args) -> {
            String name = method != null ? method.getName() : "";
            if ("toString".equals(name)) return "HchatMarsCdnCallback(" + fileKey + ")";
            if ("hashCode".equals(name)) return System.identityHashCode(proxy);
            if ("equals".equals(name)) {
                return proxy == (args != null && args.length > 0 ? args[0] : null);
            }
            if ("onC2CDownloadCompleted".equals(name)) {
                Object result = args != null && args.length > 1 ? args[1] : null;
                Object errorValue = result != null
                        ? KavaReflector.readField(result, "errorCode") : null;
                int errorCode = errorValue instanceof Number ? ((Number) errorValue).intValue() : 0;
                if (errorCode == 0) {
                    callbackState.success();
                } else {
                    callbackState.error("CDN下载失败 errorCode=" + errorCode);
                }
            } else if ("onDownloadCanceled".equals(name) || "onCanceled".equals(name)) {
                callbackState.error("CDN下载已取消");
            }
            Class<?> returnType = method != null ? method.getReturnType() : void.class;
            if (returnType == boolean.class) return false;
            if (returnType == int.class) return 0;
            if (returnType == long.class) return 0L;
            if (returnType == float.class) return 0f;
            if (returnType == double.class) return 0d;
            return null;
        };
    }

    private static final class DownloadCallbackState {
        private final DownloadCallback callback;
        private final String savePath;
        private final AtomicBoolean delivered = new AtomicBoolean(false);

        private DownloadCallbackState(DownloadCallback callback, String savePath) {
            this.callback = callback;
            this.savePath = savePath;
        }

        private void success() {
            if (callback == null || !delivered.compareAndSet(false, true)) return;
            File file = new File(savePath != null ? savePath : "");
            if (!file.isFile() || file.length() <= 0L) {
                delivered.set(false);
                error("CDN下载完成但目标文件未落盘");
                return;
            }
            try {
                callback.onSuccess(file);
            } catch (Throwable ignored) {
            }
        }

        private void error(String message) {
            if (callback == null || !delivered.compareAndSet(false, true)) return;
            try {
                callback.onError(message != null ? message : "CDN下载失败");
            } catch (Throwable ignored) {
            }
        }
    }

    private void callSetter(Object request, String name, Object value) throws Exception {
        Method method = KavaReflector.findCompatibleMethod(request.getClass(), name, value);
        if (method == null) throw new NoSuchMethodException("C2CDownloadRequest." + name);
        KavaReflector.invokeOrThrow(method, request, value);
    }

    private Object imageCdnReceiver(Method method) {
        try {
            Method getter = dexFinder != null ? dexFinder.imageCdnServiceGetterMethod : null;
            if (getter != null && KavaReflector.isStatic(getter)) {
                Object value = KavaReflector.invoke(getter, null);
                if (value != null && method.getDeclaringClass().isInstance(value)) return value;
            }
        } catch (Throwable e) {
            log("获取图片CDN服务异常: " + e.getMessage());
        }
        Object service = WeChatInternalServices.getService(dexFinder, method.getDeclaringClass());
        if (service != null) return service;
        return null;
    }

    private String generateFileKey(String fileId) {
        if (TextUtils.isEmpty(fileId)) {
            return "hchat_cdn_empty";
        }
        try {
            MessageDigest digest = MessageDigest.getInstance("MD5");
            byte[] bytes = digest.digest(fileId.getBytes(StandardCharsets.UTF_8));
            StringBuilder builder = new StringBuilder("hchat_cdn_");
            for (byte b : bytes) {
                builder.append(String.format(Locale.US, "%02x", b & 0xff));
            }
            return builder.toString();
        } catch (Throwable ignored) {
            return "hchat_cdn_" + Integer.toHexString(fileId.hashCode()).toLowerCase(Locale.US);
        }
    }

    private String generateFkStyleFileKey(String fileId) {
        // Same fileid may be requested at multiple qualities and by concurrent image tasks.
        // Milliseconds alone collide; an API-wide atomic suffix keeps each callback route distinct.
        long hash = TextUtils.isEmpty(fileId) ? 0L : Math.abs((long) fileId.hashCode());
        return "fk_dl_" + hash + "_" + System.currentTimeMillis() + "_"
                + Long.toHexString(cdnRequestSequence.incrementAndGet());
    }

    private Object targetFor(Method method) {
        if (method == null || KavaReflector.isStatic(method)) return null;
        Object service = WeChatInternalServices.getService(dexFinder, method.getDeclaringClass());
        if (service != null) return service;
        return newInstance(method.getDeclaringClass());
    }

    private void writeTaskField(Object task, String name, Object value) {
        Field field = KavaReflector.findFieldRecursive(task.getClass(), name);
        if (field == null) return;
        Class<?> type = field.getType();
        Object finalValue = value;
        if ((type == int.class || type == Integer.class) && !(value instanceof Integer)) {
            finalValue = value instanceof Number ? ((Number) value).intValue() : 0;
        } else if ((type == long.class || type == Long.class) && !(value instanceof Long)) {
            finalValue = value instanceof Number ? ((Number) value).longValue() : 0L;
        } else if ((type == boolean.class || type == Boolean.class) && !(value instanceof Boolean)) {
            finalValue = false;
        }
        KavaReflector.writeField(field, task, finalValue);
    }

    private boolean canSendAsyncAppInfo() {
        return dexFinder != null
                && dexFinder.sendImageAsyncParamsClass != null
                && dexFinder.sendImageCrossParamsClass != null
                && dexFinder.sendImageAppInfoClass != null
                && dexFinder.sendImageAsyncSubmitMethod != null;
    }

    private boolean shouldUseAsyncAppInfo() {
        if (isWeChatAtLeast(8, 0, 66)) return true;
        long versionCode = hostVersionCode();
        return versionCode >= 2980L;
    }

    private boolean sendAsyncAppInfo(String talker, String imagePath, String appId) {
        try {
            Object crossParams = newInstance(dexFinder.sendImageCrossParamsClass);
            if (crossParams == null) {
                log("新版图片appid链路失败: crossParams创建失败");
                return false;
            }
            if (!writeIntField(crossParams, "a", 6)) {
                log("新版图片appid链路失败: crossParams类型字段写入失败");
                return false;
            }
            Object appInfo = newImageAppInfo(appId);
            if (appInfo == null) {
                log("新版图片appid链路失败: appinfo创建失败");
                return false;
            }
            if (!writeFieldByType(crossParams, dexFinder.sendImageAppInfoClass, appInfo)) {
                log("新版图片appid链路失败: appinfo字段写入失败");
                return false;
            }
            Constructor<?> ctor = findAsyncParamsCtor();
            Object params = KavaReflector.newInstance(ctor, imagePath, 0, currentSelfWxId(), talker, crossParams);
            if (params == null) {
                log("新版图片appid链路失败: params创建失败");
                return false;
            }
            if (!writeStringFieldByCurrentValue(params, ASYNC_DEFAULT_SOURCE, ASYNC_EXTERNAL_SOURCE)) {
                log("新版图片appid链路失败: 外部来源字段写入失败");
                return false;
            }
            Method submit = dexFinder.sendImageAsyncSubmitMethod;
            Object service = WeChatInternalServices.getService(dexFinder, submit.getDeclaringClass());
            if (!KavaReflector.isStatic(submit) && service == null) {
                log("新版图片appid链路失败: 服务不可用 " + submit.getDeclaringClass().getName());
                return false;
            }
            KavaReflector.invokeOrThrow(submit, KavaReflector.isStatic(submit) ? null : service, params);
            return true;
        } catch (Throwable e) {
            log("新版图片appid链路异常: " + e.getMessage());
            return false;
        }
    }

    private String currentSelfWxId() {
        try {
            return WeChatApis.account() != null ? safeString(WeChatApis.account().selfWxId()) : "";
        } catch (Throwable ignored) {
            return "";
        }
    }

    private boolean isWeChatAtLeast(int major, int minor, int patch) {
        String version = hostVersionName();
        if (TextUtils.isEmpty(version)) return false;
        String[] parts = version.split("\\.");
        int[] target = new int[]{major, minor, patch};
        for (int i = 0; i < target.length; i++) {
            int value = i < parts.length ? parseLeadingInt(parts[i]) : 0;
            if (value > target[i]) return true;
            if (value < target[i]) return false;
        }
        return true;
    }

    private int parseLeadingInt(String value) {
        if (TextUtils.isEmpty(value)) return 0;
        int end = 0;
        while (end < value.length() && Character.isDigit(value.charAt(end))) {
            end++;
        }
        if (end == 0) return 0;
        try {
            return Integer.parseInt(value.substring(0, end));
        } catch (Throwable ignored) {
            return 0;
        }
    }

    private String hostVersionName() {
        try {
            if (WeChatApis.version() != null) {
                String version = WeChatApis.version().versionName();
                if (!TextUtils.isEmpty(version)) return version;
            }
        } catch (Throwable ignored) {}
        try {
            PackageInfo info = hostContext != null
                    ? hostContext.getPackageManager().getPackageInfo(hostContext.getPackageName(), 0)
                    : null;
            return info != null && info.versionName != null ? info.versionName : "";
        } catch (Throwable ignored) {
            return "";
        }
    }

    private long hostVersionCode() {
        try {
            if (WeChatApis.version() != null) return WeChatApis.version().versionCode();
        } catch (Throwable ignored) {}
        try {
            PackageInfo info = hostContext != null
                    ? hostContext.getPackageManager().getPackageInfo(hostContext.getPackageName(), 0)
                    : null;
            if (info == null) return 0L;
            return Build.VERSION.SDK_INT >= 28 ? info.getLongVersionCode() : info.versionCode;
        } catch (Throwable ignored) {
            return 0L;
        }
    }

    private Constructor<?> findAsyncParamsCtor() {
        Class<?> paramsClass = dexFinder.sendImageAsyncParamsClass;
        Class<?> crossClass = dexFinder.sendImageCrossParamsClass;
        for (Constructor<?> ctor : KavaReflector.declaredConstructors(paramsClass)) {
            Class<?>[] types = ctor.getParameterTypes();
            if (types.length == 5
                    && types[0] == String.class
                    && (types[1] == int.class || types[1] == Integer.class)
                    && types[2] == String.class
                    && types[3] == String.class
                    && types[4] == crossClass) {
                return KavaReflector.accessible(ctor);
            }
        }
        return null;
    }

    private Object newImageAppInfo(String appId) {
        try {
            Class<?> clazz = dexFinder.sendImageAppInfoClass;
            Object appInfo = KavaReflector.newInstance(KavaReflector.findConstructor(clazz));
            if (appInfo == null) return null;
            if (writeIndexedAppInfo(appInfo, appId)) return appInfo;
            if (writeDirectAppInfoFields(appInfo, appId)) return appInfo;
            return null;
        } catch (Throwable e) {
            log("创建图片appinfo异常: " + e.getMessage());
            return null;
        }
    }

    private boolean writeIndexedAppInfo(Object appInfo, String appId) {
        Class<?> clazz = appInfo != null ? appInfo.getClass() : null;
        Field offsetField = firstIntField(clazz);
        Object offsetValue = KavaReflector.readField(offsetField, appInfo);
        if (!(offsetValue instanceof Integer)) return false;
        Method setMethod = findIndexedSetter(clazz);
        if (setMethod == null) return false;
        int offset = ((Integer) offsetValue).intValue();
        try {
            KavaReflector.invokeOrThrow(setMethod, appInfo, offset, appId != null ? appId : "");
            KavaReflector.invokeOrThrow(setMethod, appInfo, offset + 4, "");
            KavaReflector.invokeOrThrow(setMethod, appInfo, offset + 5, "");
            KavaReflector.invokeOrThrow(setMethod, appInfo, offset + 6, "");
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private boolean writeDirectAppInfoFields(Object appInfo, String appId) {
        if (appInfo == null) return false;
        Field[] stringFields = new Field[5];
        int stringCount = 0;
        for (Field field : KavaReflector.declaredFields(appInfo.getClass())) {
            if (KavaReflector.isStatic(field)) continue;
            if (field.getType() != String.class) continue;
            if (stringCount < stringFields.length) {
                stringFields[stringCount] = KavaReflector.accessible(field);
            }
            stringCount++;
        }
        if (stringCount < 5) return false;
        return KavaReflector.writeField(stringFields[0], appInfo, appId != null ? appId : "")
                && KavaReflector.writeField(stringFields[1], appInfo, "")
                && KavaReflector.writeField(stringFields[2], appInfo, "")
                && KavaReflector.writeField(stringFields[3], appInfo, "")
                && KavaReflector.writeField(stringFields[4], appInfo, "");
    }

    private Field firstIntField(Class<?> clazz) {
        for (Field field : KavaReflector.declaredFields(clazz)) {
            if (!KavaReflector.isStatic(field)
                    && (field.getType() == int.class || field.getType() == Integer.class)) {
                return KavaReflector.accessible(field);
            }
        }
        return null;
    }

    private Method findIndexedSetter(Class<?> clazz) {
        Method fallback = null;
        Class<?> current = clazz;
        while (current != null && current != Object.class) {
            for (Method method : KavaReflector.declaredMethods(current)) {
                Class<?>[] params = method.getParameterTypes();
                if (params.length == 2
                        && (params[0] == int.class || params[0] == Integer.class)
                        && params[1] == Object.class) {
                    if ("set".equals(method.getName())) {
                        return KavaReflector.accessible(method);
                    }
                    if (fallback == null) fallback = KavaReflector.accessible(method);
                }
            }
            current = current.getSuperclass();
        }
        return fallback;
    }

    private boolean writeIntField(Object target, String name, int value) {
        Field field = KavaReflector.findField(target.getClass(), name);
        if (field == null || (field.getType() != int.class && field.getType() != Integer.class)) {
            field = firstIntField(target.getClass());
        }
        return KavaReflector.writeField(field, target, value);
    }

    private boolean writeFieldByType(Object target, Class<?> type, Object value) {
        if (target == null || type == null) return false;
        for (Field field : KavaReflector.declaredFields(target.getClass())) {
            if (field.getType() == type) {
                return KavaReflector.writeField(field, target, value);
            }
        }
        return false;
    }

    private boolean writeStringFieldByCurrentValue(Object target, String currentValue, String newValue) {
        if (target == null) return false;
        Class<?> current = target.getClass();
        while (current != null && current != Object.class) {
            for (Field field : KavaReflector.declaredFields(current)) {
                if (KavaReflector.isStatic(field) || field.getType() != String.class) continue;
                Object value = KavaReflector.readField(field, target);
                if (currentValue.equals(value)) {
                    return KavaReflector.writeField(field, target, newValue);
                }
            }
            current = current.getSuperclass();
        }
        return false;
    }

    private Object[] buildSendImageArgs(Method method, String talker, String imagePath, String appId) {
        return buildSendImageArgs(method, talker, imagePath, appId, false);
    }

    private Object[] buildSendImageArgs(Method method, String talker, String imagePath, String appId, boolean original) {
        Class<?>[] params = method.getParameterTypes();
        Object[] args = new Object[params.length];
        String appInfoXml = imageAppInfoXml(appId);
        int appInfoIndex = imageAppInfoIndex(params);
        for (int i = 0; i < params.length; i++) {
            Class<?> type = params[i];
            if (i == 0 && Context.class.isAssignableFrom(type)) {
                args[i] = hostContext;
            } else if (i == 1 && type == String.class) {
                args[i] = talker;
            } else if (i == 2 && type == String.class) {
                args[i] = imagePath;
            } else if (i == appInfoIndex) {
                args[i] = appInfoXml;
            } else if (type == int.class || type == Integer.class) {
                args[i] = original && i == 3 ? 1 : 0;
            } else if (type == boolean.class || type == Boolean.class) {
                args[i] = false;
            } else if (type == String.class) {
                args[i] = "";
            } else {
                args[i] = null;
            }
        }
        return args;
    }

    private int imageAppInfoIndex(Class<?>[] params) {
        return params.length == 8 && params[5] == String.class ? 5 : -1;
    }

    private String imageAppInfoXml(String appId) {
        if (TextUtils.isEmpty(appId)) return "";
        return "<msg><appinfo><appid>" + escapeXml(appId) + "</appid></appinfo></msg>";
    }

    private String escapeXml(String value) {
        if (value == null || value.length() == 0) return "";
        StringBuilder builder = new StringBuilder(value.length());
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '&') {
                builder.append("&amp;");
            } else if (c == '<') {
                builder.append("&lt;");
            } else if (c == '>') {
                builder.append("&gt;");
            } else {
                builder.append(c);
            }
        }
        return builder.toString();
    }

    private static String safeString(String value) {
        return value != null ? value : "";
    }

    private void log(String message) {
        if (logger != null) logger.log("[WeChatImageApi] " + message);
    }

    private static void logStatic(Logger logger, String message) {
        if (logger != null) logger.log("[WeChatImageApi] " + message);
    }
}
