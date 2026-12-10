package com.agy.updater;

import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Extracts the embedded Web UI ZIP from a downloaded language_server binary
 * and applies the Android WebView compatibility patches to main.js on-device.
 */
public final class WebUiExtractorAndPatcher {

    private static final String TAG = "WebUiPatcher";
    private static final int CHUNK_SIZE = 1024 * 1024;
    private static final int OVERLAP = 64;
    private static final byte[] MAIN_JS_CD_SIG =
            new byte[]{'m', 'a', 'i', 'n', '.', 'j', 's', 'P', 'K', 0x01, 0x02};
    private static final byte[] EOCD_SIG = new byte[]{'P', 'K', 0x05, 0x06};
    private static final byte[] LFH_SIG = new byte[]{'P', 'K', 0x03, 0x04};

    public interface ProgressCallback {
        void onProgress(String step);
    }

    public static final class WebUiAssets {
        public final byte[] mainJsBytes;
        public final byte[] tailwindCssBytes;
        public final byte[] jetboxCssBytes;

        public WebUiAssets(byte[] mainJsBytes, byte[] tailwindCssBytes, byte[] jetboxCssBytes) {
            this.mainJsBytes = mainJsBytes;
            this.tailwindCssBytes = tailwindCssBytes;
            this.jetboxCssBytes = jetboxCssBytes;
        }
    }

    private WebUiExtractorAndPatcher() {}

    public static WebUiAssets extractAndPatch(File languageServerFile, File workDir, ProgressCallback cb) {
        File tmpZip = new File(workDir, "webui_embedded.zip");
        try {
            if (cb != null) cb.onProgress("Извлечение встроенного Web UI из ядра...");
            if (!extractEmbeddedZip(languageServerFile, tmpZip)) {
                Log.w(TAG, "Embedded Web UI ZIP not found inside language_server");
                return null;
            }

            byte[] rawMainJs;
            byte[] tailwindCss;
            byte[] jetboxCss;
            try (ZipFile zf = new ZipFile(tmpZip)) {
                rawMainJs = readEntry(zf, "main.js");
                if (rawMainJs == null) {
                    Log.w(TAG, "main.js entry missing in embedded Web UI ZIP");
                    return null;
                }
                tailwindCss = readEntry(zf, "compiled_tailwind.css");
                jetboxCss = readEntry(zf, "jetbox.css");
            }

            if (cb != null) cb.onProgress("Патчинг Web UI (main.js)...");
            String content = new String(rawMainJs, StandardCharsets.UTF_8);
            rawMainJs = null; // allow GC before regex replacements
            String patched = applyMainJsPatches(content);
            byte[] patchedBytes = patched.getBytes(StandardCharsets.UTF_8);

            Log.i(TAG, "Extracted & patched Web UI: main.js=" + patchedBytes.length
                    + " bytes, tailwind=" + (tailwindCss != null ? tailwindCss.length : 0)
                    + ", jetbox=" + (jetboxCss != null ? jetboxCss.length : 0));
            return new WebUiAssets(patchedBytes, tailwindCss, jetboxCss);
        } catch (Throwable t) {
            Log.w(TAG, "Web UI extract/patch failed, keeping existing Web UI: " + t.getMessage(), t);
            return null;
        } finally {
            if (tmpZip.exists()) {
                //noinspection ResultOfMethodCallIgnored
                tmpZip.delete();
            }
        }
    }

    private static boolean extractEmbeddedZip(File lsFile, File outZip) throws IOException {
        long fileLen = lsFile.length();
        long sigPos = -1;

        try (RandomAccessFile raf = new RandomAccessFile(lsFile, "r")) {
            byte[] buf = new byte[CHUNK_SIZE + OVERLAP];
            long offset = 0;
            while (offset < fileLen) {
                int toRead = (int) Math.min(buf.length, fileLen - offset);
                raf.seek(offset);
                raf.readFully(buf, 0, toRead);
                int scanLimit = (offset + toRead < fileLen) ? (toRead - OVERLAP) : toRead;
                int hit = indexOf(buf, 0, scanLimit, MAIN_JS_CD_SIG);
                if (hit >= 0) {
                    sigPos = offset + hit;
                    break;
                }
                if (offset + toRead >= fileLen) break;
                offset += CHUNK_SIZE;
            }
            if (sigPos < 0) return false;

            // EOCD is shortly after main.js central directory header
            int tailMax = (int) Math.min(2 * 1024 * 1024L, fileLen - sigPos);
            byte[] tail = new byte[tailMax];
            raf.seek(sigPos);
            raf.readFully(tail);
            int eocdRel = indexOf(tail, 0, tail.length, EOCD_SIG);
            if (eocdRel < 0 || eocdRel + 22 > tail.length) return false;

            long eocdPos = sigPos + eocdRel;
            ByteBuffer bb = ByteBuffer.wrap(tail, eocdRel, 22).slice().order(ByteOrder.LITTLE_ENDIAN);
            long cdSize = bb.getInt(12) & 0xFFFFFFFFL;
            long cdOff = bb.getInt(16) & 0xFFFFFFFFL;
            int commentLen = bb.getShort(20) & 0xFFFF;

            long cdStart = eocdPos - cdSize;
            long zipStart = cdStart - cdOff;
            long zipEnd = eocdPos + 22 + commentLen;
            if (zipStart < 0 || zipEnd > fileLen || zipEnd <= zipStart) return false;

            byte[] magic = new byte[4];
            raf.seek(zipStart);
            raf.readFully(magic);
            if (magic[0] != LFH_SIG[0] || magic[1] != LFH_SIG[1]
                    || magic[2] != LFH_SIG[2] || magic[3] != LFH_SIG[3]) {
                return false;
            }

            raf.seek(zipStart);
            long remaining = zipEnd - zipStart;
            byte[] copyBuf = new byte[256 * 1024];
            try (FileOutputStream fos = new FileOutputStream(outZip)) {
                while (remaining > 0) {
                    int n = raf.read(copyBuf, 0, (int) Math.min(copyBuf.length, remaining));
                    if (n <= 0) break;
                    fos.write(copyBuf, 0, n);
                    remaining -= n;
                }
            }
            return remaining == 0;
        }
    }

    static String applyMainJsPatches(String content) {
        content = safePatch("DesktopMode", content, WebUiExtractorAndPatcher::patchDesktopMode);
        content = safePatch("AppSettings", content, WebUiExtractorAndPatcher::patchAppSettings);
        content = safePatch("PluginAuth", content, WebUiExtractorAndPatcher::patchPluginAuth);
        content = safePatch("ContextUsage", content, WebUiExtractorAndPatcher::patchContextUsageIndicator);
        return content;
    }

    private interface PatchStep {
        String apply(String s);
    }

    private static String safePatch(String name, String content, PatchStep step) {
        try {
            return step.apply(content);
        } catch (Throwable t) {
            Log.w(TAG, "Patch step '" + name + "' skipped: " + t.getMessage());
            return content;
        }
    }

    private static String patchDesktopMode(String content) {
        if (content.contains("Desktop Mode") || content.contains("ag_desktop_mode")) {
            return content;
        }

        Matcher hookMatch = Pattern.compile(
                "(var\\s+[A-Za-z0-9_$]+=[A-Za-z0-9_$]+!==3,\\s*[A-Za-z0-9_$]+=[A-Za-z0-9_$]+!==2,\\s*[A-Za-z0-9_$]+=[A-Za-z0-9_$]+=>\\s*[A-Za-z0-9_$]+=>\\{.*?\\};)"
        ).matcher(content);
        if (!hookMatch.find()) {
            hookMatch = Pattern.compile(
                    "([A-Za-z0-9_$]+=[A-Za-z0-9_$]+!==3;\\s*var\\s+[A-Za-z0-9_$]+=[A-Za-z0-9_$]+!==2;)"
            ).matcher(content);
            if (!hookMatch.find()) {
                Log.w(TAG, "DesktopMode hook anchor not found");
                return content;
            }
        }
        int hookStart = hookMatch.start(1);
        int hookEnd = hookMatch.end(1);
        String origHook = hookMatch.group(1);

        int themeIdx = content.indexOf("{label:\"Theme\"");
        if (themeIdx < 0) {
            Log.w(TAG, "DesktopMode theme anchor not found");
            return content;
        }
        int winStart = Math.max(0, themeIdx - 100);
        int winEnd = Math.min(content.length(), themeIdx + 500);
        String winText = content.substring(winStart, winEnd);
        Matcher themeMatch = Pattern.compile(
                "([A-Za-z0-9_$]+)\\.createElement\\(([A-Za-z0-9_$]+),\\{label:\"Theme\",.*?onSelect:[A-Za-z0-9_$]+\\}\\)",
                Pattern.DOTALL
        ).matcher(winText);
        if (!themeMatch.find()) {
            Log.w(TAG, "DesktopMode theme element not found");
            return content;
        }

        String reactId = themeMatch.group(1);
        String origTheme = themeMatch.group(0);
        int themeAbsStart = winStart + themeMatch.start();
        int themeAbsEnd = winStart + themeMatch.end();

        String itemComp = "v3";
        String switchComp = "dX";
        Pattern itemPat = Pattern.compile(
                "([A-Za-z0-9_$]+)\\.createElement\\(([A-Za-z0-9_$]+),\\{label:[^,]+,(?:labelId:[^,]+,)?description:[^,]+,(?:descriptionId:[^,]+,)?rightElement:"
        );
        Pattern swPat = Pattern.compile(
                "rightElement:[A-Za-z0-9_$]+\\.createElement\\(([A-Za-z0-9_$]+),\\{checked:"
        );
        int searchPos = 0;
        while (true) {
            int reIdx = content.indexOf("rightElement:", searchPos);
            if (reIdx < 0) break;
            String reWin = content.substring(
                    Math.max(0, reIdx - 150),
                    Math.min(content.length(), reIdx + 150)
            );
            Matcher im = itemPat.matcher(reWin);
            Matcher sm = swPat.matcher(reWin);
            if (im.find() && sm.find()) {
                itemComp = im.group(2);
                switchComp = sm.group(1);
                break;
            }
            searchPos = reIdx + 13;
        }

        String injectedHook =
                "var [isDesktop,setIsDesktop]=(0," + reactId + ".useState)(()=>{"
                        + "try{if(window.Android&&typeof window.Android.isDesktopMode==='function')return window.Android.isDesktopMode();"
                        + "var s=localStorage.getItem('ag_desktop_mode');return s===null?!1:s==='true'}catch(_){return !1}});"
                        + "var onDesktopToggle=(0," + reactId + ".useCallback)(v=>{"
                        + "setIsDesktop(v);try{localStorage.setItem('ag_desktop_mode',String(v));"
                        + "if(window.Android&&typeof window.Android.setDesktopMode==='function')window.Android.setDesktopMode(v)}catch(_){}},[]);"
                        + origHook;

        String injectedTheme =
                origTheme
                        + "," + reactId + ".createElement(" + itemComp + ",{label:\"Desktop Mode\",description:\"Use desktop viewport and user agent for the workspace\","
                        + "rightElement:" + reactId + ".createElement(" + switchComp + ",{checked:isDesktop,onCheckedChange:onDesktopToggle})})";

        // Apply in reverse index order to preserve offsets
        if (hookStart < themeAbsStart) {
            content = replaceRange(content, themeAbsStart, themeAbsEnd, injectedTheme);
            content = replaceRange(content, hookStart, hookEnd, injectedHook);
        } else {
            content = replaceRange(content, hookStart, hookEnd, injectedHook);
            content = replaceRange(content, themeAbsStart, themeAbsEnd, injectedTheme);
        }
        return content;
    }

    private static String patchAppSettings(String content) {
        // 1. Unhide Application ("App") screen on WebView/mobile hosts
        Matcher appGate = Pattern.compile(
                "App:\\{feature:\\{visible:!1\\},applyFirst:\\[\\{runtimeGating:\\{host:\\[[^\\]]+\\]\\},feature:\\{visible:!0\\}\\}\\]"
                        + "(,important:\\[[^\\]]+\\])?\\}"
        ).matcher(content);
        if (appGate.find()) {
            String imp = appGate.group(1) != null ? appGate.group(1) : "";
            content = replaceRange(content, appGate.start(), appGate.end(),
                    "App:{feature:{visible:!0}" + imp + "}");
        }

        // 2. Version card prefers window.__APP_CONFIG__?.appVersion
        if (!content.contains("/*ag-app-ver*/")) {
            Matcher verM = Pattern.compile(
                    "(function\\s+[A-Za-z0-9_$]+\\(\\)\\{var\\s+\\{currentVersion:([A-Za-z0-9_$]+)\\}=[A-Za-z0-9_$]+\\(\\),"
                            + "(?:\\{electronNativeFeature:([A-Za-z0-9_$]+)\\}=\\(0,[A-Za-z0-9_$]+\\.useContext\\)\\([A-Za-z0-9_$]+\\)"
                            + "|([A-Za-z0-9_$]+)=[A-Za-z0-9_$]+\\(\\)\\.get\\(\"electronNativeFeature\"\\));"
                            + "return\\(\\2=\\2\\|\\|(?:\\3|\\4)\\?\\.appVersion\\)\\?)"
            ).matcher(content);
            if (verM.find()) {
                String cv = verM.group(2);
                String enf = verM.group(3) != null ? verM.group(3) : verM.group(4);
                String oldFrag = "return(" + cv + "=" + cv + "||" + enf + "?.appVersion)?";
                String newFrag = "return(" + cv + "=window.__APP_CONFIG__?.appVersion||" + cv + "||" + enf + "?.appVersion/*ag-app-ver*/)?";
                int idx = content.indexOf(oldFrag, verM.start());
                if (idx >= 0) {
                    content = replaceRange(content, idx, idx + oldFrag.length(), newFrag);
                }
            }
        }
        return content;
    }

    private static String patchPluginAuth(String content) {
        // 1. Always enable pluginAuth feature flag
        Matcher pa = Pattern.compile(
                "pluginAuth:\\{feature:!1,applyAll:\\[\\{runtimeGating:\\{customFlag:\"enable-plugin-auth\"\\},feature:!0\\}\\]\\}"
        ).matcher(content);
        if (pa.find()) {
            content = replaceRange(content, pa.start(), pa.end(), "pluginAuth:{feature:!0}");
        }

        // 2. Loopback auto-callback (mode 1) on Android local WebView
        Matcher rnb = Pattern.compile(
                "function ([A-Za-z0-9_$]+)\\(a\\)\\{a=a\\?\\.host;return a!==void 0&&\\([A-Za-z0-9_$]+\\([A-Za-z0-9_$]+\\.Web,a\\)\\|\\|[A-Za-z0-9_$]+\\([A-Za-z0-9_$]+\\.Extension\\.Cider,a\\)\\)\\?2:1\\}"
        ).matcher(content);
        if (rnb.find() && !rnb.group(0).contains("location.hostname===")) {
            String fn = rnb.group(1);
            String header = "function " + fn + "(a){";
            String patchedHeader = header
                    + "if(typeof window!==\"undefined\"&&(window.Android||location.hostname===\"127.0.0.1\"||location.hostname===\"localhost\"))return 1;";
            int idx = content.indexOf(header, rnb.start());
            if (idx >= 0) {
                content = replaceRange(content, idx, idx + header.length(), patchedHeader);
            }
        }
        return content;
    }

    private static String patchContextUsageIndicator(String content) {
        // 1. Remove cli-hosted-session suppression on contextUsageIndicator feature flag
        Matcher flagM = Pattern.compile(
                "(contextUsageIndicator:\\{feature:!0,.*?applyAll:\\[\\{runtimeGating:\\{customFlag:\"cli-hosted-session\"\\},feature:)!1(\\}\\]\\})",
                Pattern.DOTALL
        ).matcher(content);
        if (flagM.find()) {
            String repl = flagM.group(1) + "!0" + flagM.group(2);
            content = replaceRange(content, flagM.start(), flagM.end(), repl);
        }

        // 2. Default contextUsageIndicatorEnabled to true when unset
        Matcher prefM = Pattern.compile(
                "(case \"contextUsageIndicatorEnabled\":return [^\\n;]+?\\?\\?\\s*[A-Za-z0-9_$]+\\?\\.get\\(\"contextUsageIndicatorEnabled\"\\))===\"true\""
        ).matcher(content);
        if (prefM.find()) {
            String repl = prefM.group(1) + "!==\"false\"";
            content = replaceRange(content, prefM.start(), prefM.end(), repl);
        }
        return content;
    }

    private static String replaceRange(String src, int start, int end, String replacement) {
        return new StringBuilder(src.length() - (end - start) + replacement.length())
                .append(src, 0, start)
                .append(replacement)
                .append(src, end, src.length())
                .toString();
    }

    private static byte[] readEntry(ZipFile zf, String name) throws IOException {
        ZipEntry e = zf.getEntry(name);
        if (e == null) return null;
        try (InputStream is = zf.getInputStream(e);
             ByteArrayOutputStream bos = new ByteArrayOutputStream((int) Math.max(4096, e.getSize()))) {
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = is.read(buf)) != -1) {
                bos.write(buf, 0, n);
            }
            return bos.toByteArray();
        }
    }

    private static int indexOf(byte[] hay, int from, int limit, byte[] needle) {
        int max = Math.min(limit, hay.length) - needle.length;
        outer:
        for (int i = from; i <= max; i++) {
            for (int j = 0; j < needle.length; j++) {
                if (hay[i + j] != needle[j]) continue outer;
            }
            return i;
        }
        return -1;
    }
}
