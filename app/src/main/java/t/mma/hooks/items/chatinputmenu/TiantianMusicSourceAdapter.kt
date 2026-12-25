package t.mma.hooks.items.chatinputmenu

/** Host bindings and scheduling: the supplied panel and controls stay intact. */
internal object TiantianMusicSourceAdapter {
    fun prepare(source: String): String {
        var result = source.replace("\r\n", "\n")
        check(result.contains("// GM_S_MAIN_UI_V7")) { "音乐工厂原兼容补丁未应用" }
        result = replaceMethod(result, "String _0x12cec()", "String _0x12cec() { return cacheDir; }")
        result = replaceMethod(result, "String _0x12e39()", "String _0x12e39() { return __hchat_module_session.voiceDirectory(); }")
        result = replaceMethod(result, "File GM_sharedResourceDirectory(String child)", "File GM_sharedResourceDirectory(String child) { return __hchat_module_session.resourceDirectory(child); }")
        result = replaceMethod(result, "File GM_sharedResourceAlternateDirectory(String child)", "File GM_sharedResourceAlternateDirectory(String child) { return __hchat_module_session.resourceDirectory(child); }")
        result = replaceMethod(result, "File _0x7e0aLegacy()", "File _0x7e0aLegacy() { return __hchat_module_session.resourceDirectory(\"声音管理自定义\"); }")
        result = replaceMethod(result, "File _0x7e2f()", "File _0x7e2f() { return new File(__hchat_module_session.resourceDirectory(\"\"), \"card-cover.txt\"); }")
        result = replaceMethod(result, "String _0x12e5e()", "String _0x12e5e() { return __hchat_module_session.talker(); }")
        result = replaceMethod(result, "Activity _0x7b01()", "Activity _0x7b01() { return __hchat_module_session.activity(); }")
        result = replaceMethod(result, "String _0x86db()", "String _0x86db() { return __hchat_module_session.talker(); }")
        result = replaceMethod(result, "boolean _0x84b9()", "boolean _0x84b9() { return __hchat_module_session.isAllowed(); }")
        // show/unload call this on main. Cache directories can contain thousands
        // of files; never run their list/stat/delete pass on a UI frame. Reuse
        // the payload pool, keep one pass in flight, and start no new work after
        // that pool has been shut down by the original cleanup callback.
        val cacheCleanup = methodRange(result, "void _0x7d51(boolean all)")
        val cacheCleanupBody = result.substring(cacheCleanup.first, cacheCleanup.last + 1)
            .replaceFirst("void _0x7d51(boolean all)", "void GL_cleanupCacheNow(boolean all)")
        result = result.replaceRange(cacheCleanup, """
            final java.util.concurrent.atomic.AtomicBoolean GL_CACHE_CLEANUP_RUNNING = new java.util.concurrent.atomic.AtomicBoolean(false);
            void _0x7d51(final boolean all) {
                if (Looper.myLooper() != Looper.getMainLooper()) { GL_cleanupCacheNow(all); return; }
                if (GL_EXECUTOR.isShutdown() || !GL_CACHE_CLEANUP_RUNNING.compareAndSet(false, true)) return;
                try {
                    GL_EXECUTOR.execute(new Runnable() {
                        public void run() {
                            try {
                                if (__hchat_module_session.isAlive()) GL_cleanupCacheNow(all);
                            } finally { GL_CACHE_CLEANUP_RUNNING.set(false); }
                        }
                    });
                } catch (Throwable error) { GL_CACHE_CLEANUP_RUNNING.set(false); }
            }
            $cacheCleanupBody
        """.trimIndent())
        result = replaceMethod(result, "String getString(String key, String def)", "String getString(String key, String def) { return __hchat_module_session.getString(key, def); }")
        result = replaceMethod(result, "void putString(String key, String v)", "void putString(String key, String v) { __hchat_module_session.putString(key, v); }")
        result = replaceMethod(result, "public String _0x13220(String itemName, String defaultValue)", "public String _0x13220(String itemName, String defaultValue) { return __hchat_module_session.getString(itemName, defaultValue); }")
        result = replaceMethod(result, "public void _0x13504(String itemName, String value)", "public void _0x13504(String itemName, String value) { __hchat_module_session.putString(itemName, value); }")
        result = replaceMethod(result, "public void _0x134ba(String itemName, boolean value)", "public void _0x134ba(String itemName, boolean value) { __hchat_module_session.putBoolean(itemName, value); }")
        result = replaceMethod(result, "boolean _0x12871(String talker, String path, int durationSeconds, int displayDuration)",
            "boolean _0x12871(String talker, String path, int durationSeconds, int displayDuration) { return __hchat_module_session.sendVoice(talker, path, durationSeconds, displayDuration); }")
        result = replaceMethod(result, "private String _0x130f8(Request.Builder builder)", """
            private String _0x130f8(Request.Builder builder) {
                Response response = null;
                try {
                    response = _0z3e49.newCall(builder.build()).execute();
                    return response.body().string();
                } catch (IOException e) {
                    log("网络请求执行失败: " + e.getMessage());
                    return null;
                } finally {
                    try { if (response != null) response.close(); } catch (Throwable ignored) {}
                }
            }
        """.trimIndent())
        result = replaceMethod(result, "public String _0x13142(String url, Map header)", """
            public String _0x13142(String url, Map header) {
                Response response = null;
                try {
                    Request.Builder builder = new Request.Builder().url(url).get();
                    _0x12ff5(builder, header);
                    response = _0z3e49.newCall(builder.build()).execute();
                    if (!response.isSuccessful()) {
                        log("JT_get 请求失败: " + url + " code=" + response.code());
                        return null;
                    }
                    return response.body().string();
                } catch (IOException e) {
                    log("JT_get 网络请求失败: " + e.getMessage());
                    return null;
                } finally {
                    try { if (response != null) response.close(); } catch (Throwable ignored) {}
                }
            }
        """.trimIndent())
        result = replaceOne(result, "void _0x125b2(AlertDialog dialog) {", "void _0x125b2(AlertDialog dialog) {\n    if (!__hchat_module_session.track(dialog)) return;")
        result = replaceOne(result, "void _0x11e53(final AlertDialog dialog) {", "void _0x11e53(final AlertDialog dialog) {\n    if (!__hchat_module_session.track(dialog)) return;")
        result = replaceOne(result, "    GL_DIALOG = dialog;", "    GL_DIALOG = dialog;\n    __hchat_module_session.primary(dialog);")
        result = replaceOne(result, "if (GL_DIALOG == dialog) GL_DIALOG = null;\n            GM_S_mainDismiss(stop, previewClip);",
            "if (GL_DIALOG == dialog) GL_DIALOG = null;\n            GM_S_mainDismiss(stop, previewClip);\n            __hchat_module_session.primaryDismissed(dialog);")
        // The original chorus workflow deliberately dismisses the main panel while analysing.
        result = replaceOne(result, "void _0x7c29() {", "void _0x7c29() {\n    if (!__hchat_module_session.isAllowed()) return;")
        listOf("void _0xb462() {", "void _0x892b() {", "void _0x8906() {",
            "void _0x88e1(final GLMediaInfo info, GLChorusResult result) {").forEach { signature ->
            result = replaceOne(result, signature, "$signature\n    if (!__hchat_module_session.isAllowed()) return;")
        }
        result = replaceOne(result, "void _0x88e1(final GLMediaInfo info, GLChorusResult result) {",
            "void _0x88e1(final GLMediaInfo info, GLChorusResult result) {\n    __hchat_module_session.backgroundFinished();")
        val chorus = methodRange(result, "void _0x7c29()")
        val chorusSource = result.substring(chorus.first, chorus.last + 1).replace(
            "try { if (GL_DIALOG != null) GL_DIALOG.dismiss(); }",
            "__hchat_module_session.beginBackground();\n    try { if (GL_DIALOG != null) GL_DIALOG.dismiss(); }"
        )
        result = result.replaceRange(chorus, chorusSource)
        result = replaceOne(result, "void _0x8872(boolean busy) {", "void _0x8872(boolean busy) {\n    if (!busy) __hchat_module_session.backgroundFinished();")
        result = replaceOne(result, "activity.startActivityForResult(intent, 19781);",
            "__hchat_module_session.pickerState(true);\n        try { activity.startActivityForResult(intent, 19781); } catch (Throwable failure) { __hchat_module_session.pickerState(false); throw failure; }")
        result = replaceOne(result, "authorizeButton.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {",
            "authorizeButton.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {\n            __hchat_module_session.pickerState(true);")
        result = replaceOne(result, "log(\"抖音音频目录授权窗口打开失败: \" + error);",
            "__hchat_module_session.pickerState(false);\n        log(\"抖音音频目录授权窗口打开失败: \" + error);")
        val launchRange = methodRange(result, "void _0x12be9()")
        var launchSource = result.substring(launchRange.first, launchRange.last + 1)
        launchSource = replaceOne(launchSource, "toast(\"微信界面尚未就绪\"); return;",
            "__hchat_module_session.pickerState(false); toast(\"微信界面尚未就绪\"); return;")
        launchSource = replaceOne(launchSource, "toast(\"当前微信无法打开目录授权\"); return;",
            "__hchat_module_session.pickerState(false); toast(\"当前微信无法打开目录授权\"); return;")
        result = result.replaceRange(launchRange, launchSource)
        result = replaceOne(result, "void _0x12ca2(Object param) {", "void _0x12ca2(Object param) {\n    if (!__hchat_module_session.isAlive()) return;\n    if (param != null && param.args != null && param.args.length >= 3 && ((Number)param.args[0]).intValue() == 19781) __hchat_module_session.pickerState(false);")
        // Guard each explicit native Dialog.show, including delayed callbacks after cancellation.
        val visibleCode = codeMask(result)
        val displays = Regex("\\b(dialog|dlg|selDialog|songListDialog|parentDialog|settings)\\.show\\(\\);").findAll(visibleCode).toList()
        for (display in displays.asReversed()) {
            val name = display.groupValues[1]
            result = result.replaceRange(display.range, "if (__hchat_module_session.track($name)) $name.show();")
        }
        val builders = Regex("new\\s+(?:android\\.app\\.)?AlertDialog\\.Builder\\s*\\(")
            .findAll(codeMask(result)).toList()
        for (builder in builders.asReversed()) {
            result = result.replaceRange(builder.range, "__hchat_module_session.dialogBuilder(")
        }
        return withoutOverrideAnnotations(result)
    }

    internal fun replaceMethod(source: String, signature: String, replacement: String): String =
        source.replaceRange(methodRange(source, signature), replacement)

    private fun methodRange(source: String, signature: String): IntRange {
        val mask = codeMask(source)
        val start = mask.indexOf(signature)
        check(start >= 0 && mask.indexOf(signature, start + signature.length) < 0) { "音乐工厂宿主绑定定位失败：$signature" }
        val open = mask.indexOf('{', start + signature.length)
        check(open >= 0) { "音乐工厂方法缺少代码体：$signature" }
        var depth = 1
        var end = open + 1
        while (end < mask.length && depth > 0) {
            when (mask[end]) { '{' -> depth++; '}' -> depth-- }
            end++
        }
        check(depth == 0) { "音乐工厂方法代码体未闭合：$signature" }
        return start until end
    }

    private fun replaceOne(source: String, before: String, after: String): String {
        val at = source.indexOf(before)
        check(at >= 0 && source.indexOf(before, at + before.length) < 0) { "音乐工厂适配目标不唯一：$before" }
        return source.replaceRange(at, at + before.length, after)
    }

    fun withoutOverrideAnnotations(source: String): String {
        val mask = codeMask(source)
        return Regex("@Override(?![\\p{javaJavaIdentifierPart}])").findAll(mask).toList().asReversed()
            .fold(source) { text, match -> text.replaceRange(match.range, " ".repeat(match.value.length)) }
    }

    /** Preserve indexes/newlines while hiding string, character and comment contents. */
    private fun codeMask(source: String): String {
        val output = source.toCharArray()
        var state = 0
        var index = 0
        while (index < source.length) {
            val ch = source[index]
            val next = source.getOrElse(index + 1) { '\u0000' }
            if (state == 0) {
                if (ch == '/' && (next == '/' || next == '*')) {
                    state = if (next == '/') 3 else 4
                    output[index] = ' '; output[index + 1] = ' '; index += 2; continue
                }
                if (ch == '"' || ch == '\'') { state = if (ch == '"') 1 else 2; output[index] = ' ' }
            } else {
                if (ch != '\n' && ch != '\r') output[index] = ' '
                if ((state == 1 || state == 2) && ch == '\\' && index + 1 < source.length) {
                    output[index + 1] = ' '; index += 2; continue
                }
                if ((state == 1 && ch == '"') || (state == 2 && ch == '\'') || (state == 3 && ch == '\n')) state = 0
                else if (state == 4 && ch == '*' && next == '/') {
                    output[index + 1] = ' '; index += 2; state = 0; continue
                }
            }
            index++
        }
        return String(output)
    }
}
