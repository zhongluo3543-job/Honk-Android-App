package com.box.rust;

import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ApplicationInfo;
import android.os.Build;
import android.os.Looper;
import android.util.Log;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.lang.reflect.Field;
import java.net.URI;
import java.security.MessageDigest;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Collections;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Decoupled frontend client SDK injected into BoxProxy Honk (com.boxproxy.honk).
 *
 * Single managed pure-Rust backend child process:
 *   Spawns <nativeLibraryDir>/libboxproxyd.so --home <home> --listen 127.0.0.1:0
 *   --mode embedded-daemon --print-ready (Android 10-17 W^X apk_data_file compliant,
 *   ephemeral loopback port + per-session CSPRNG Bearer token via stdout BOXPROXYD_READY
 *   handshake, automatic restart failover, zero external standalone daemon or backend.json).
 *
 * Strictly top-level (zero inner/anonymous classes or lambdas) for clean javac + D8 builds.
 */
public final class RustBackendClient {
    private static final String TAG = "BoxProxyRustClient";
    private static final Object LOCK = new Object();
    private static final Object CORE_INSTALL_LOCK = new Object();

    private static volatile Context appContext;
    private static volatile String boxHomeDir;
    private static volatile String baseUrl;
    private static volatile String proxyHost;
    private static volatile int proxyPort;
    private static volatile String authToken;
    private static volatile Process managedProcess;
    private static volatile boolean keyguardReceiverRegistered;

    private RustBackendClient() {
    }

    /**
     * Called from com.box.app.AppApplication.onCreate() on the main thread.
     * Records box home directory immediately and starts managed backend warmup off the main thread.
     */
    public static void ensureStarted(Context ctx) {
        if (ctx != null) {
            Context app = ctx.getApplicationContext();
            if (app == null) {
                app = ctx;
            }
            appContext = app;
            File home = new File(app.getFilesDir(), "box");
            boxHomeDir = home.getAbsolutePath();
            registerKeyguardReceiver(app);
        }
        Thread t = new Thread(new RustBackendStarter(), "boxproxy-rust-init");
        t.setDaemon(true);
        t.start();
    }

    /** Resolve app paths from a boot receiver before installing the bundled core asset. */
    static void installBundledHonkCore(Context context) {
        if (context != null) {
            Context app = context.getApplicationContext();
            if (app == null) {
                app = context;
            }
            appContext = app;
            boxHomeDir = new File(app.getFilesDir(), "box").getAbsolutePath();
        }
        installBundledHonkCore();
    }

    /** Install the build-matched Honk core asset before the backend or boot supervisor can start it. */
    static void installBundledHonkCore() {
        synchronized (CORE_INSTALL_LOCK) {
        Context ctx = appContext;
        String home = boxHomeDir;
        if (ctx == null || home == null || home.length() == 0) {
            return;
        }
        final String asset = "boxctl/arm64-v8a/honk";
        final String digestAsset = asset + ".sha256";
        File binDir = new File(home, "bin");
        File target = new File(binDir, "honk");
        File temporary = new File(binDir, "honk.bundled.tmp");
        try {
            String expected;
            BufferedReader marker = new BufferedReader(new InputStreamReader(
                    ctx.getAssets().open(digestAsset), "UTF-8"));
            try {
                expected = marker.readLine();
            } finally {
                marker.close();
            }
            if (expected == null || expected.length() != 64) {
                Log.w(TAG, "Bundled Honk core has no valid SHA-256 marker");
                return;
            }
            if (target.isFile() && target.canExecute()
                    && expected.equals(sha256FileLocalFallback(target))) {
                return;
            }
            if (!binDir.exists() && !binDir.mkdirs()) {
                throw new IOException("Unable to create core binary directory");
            }
            if (temporary.exists() && !temporary.delete()) {
                throw new IOException("Unable to remove stale Honk core temporary file");
            }
            InputStream input = null;
            FileOutputStream output = null;
            try {
                input = ctx.getAssets().open(asset);
                output = new FileOutputStream(temporary);
                byte[] buffer = new byte[65536];
                int count;
                while ((count = input.read(buffer)) > 0) {
                    output.write(buffer, 0, count);
                }
                output.getFD().sync();
            } finally {
                try {
                    if (input != null) {
                        input.close();
                    }
                } finally {
                    if (output != null) {
                        output.close();
                    }
                }
            }
            if (!expected.equals(sha256FileLocalFallback(temporary))) {
                throw new IOException("Bundled Honk core SHA-256 mismatch");
            }
            if (!temporary.setExecutable(true, true)) {
                throw new IOException("Unable to mark bundled Honk core executable");
            }
            try {
                Files.move(temporary.toPath(), target.toPath(),
                        StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temporary.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
            }
            target.setReadable(true, true);
            target.setWritable(true, true);
            target.setExecutable(true, true);
            Log.i(TAG, "Installed bundled Honk core " + expected.substring(0, 12));
        } catch (java.io.FileNotFoundException e) {
            // Older APKs do not carry the bundled core; preserve their existing install behavior.
            Log.i(TAG, "No bundled Honk core asset in this APK");
        } catch (Throwable e) {
            if (temporary.exists()) {
                temporary.delete();
            }
            Log.e(TAG, "Unable to install bundled Honk core: " + e.getMessage());
        }
        }
    }

    private static void registerKeyguardReceiver(Context ctx) {
        synchronized (LOCK) {
            if (keyguardReceiverRegistered || ctx == null) {
                return;
            }
            try {
                IntentFilter filter = new IntentFilter(Intent.ACTION_SCREEN_OFF);
                filter.addAction(Intent.ACTION_USER_PRESENT);
                ServiceControlReceiver receiver = new ServiceControlReceiver();
                if (Build.VERSION.SDK_INT >= 33) {
                    ctx.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED);
                } else {
                    ctx.registerReceiver(receiver, filter);
                }
                keyguardReceiverRegistered = true;
                Log.i(TAG, "Service Control keyguard event bridge registered");
            } catch (Throwable e) {
                Log.w(TAG, "Unable to register Service Control keyguard bridge: " + e.getMessage());
            }
        }
    }

    /** Start or reconcile the independent supervisor without starting honk-core. */
    public static void ensureServiceControlSupervisor() {
        String home = boxHomeDir;
        if (home == null || home.length() == 0) {
            home = "/data/user/0/com.boxproxy.honk/files/box";
        }
        String command = "\"" + home + "/bin/boxctl\" --home \"" + home + "\" monitor";
        String[] result = exec(Collections.singletonList(command), 15000);
        if (result == null || result.length < 3 || parseIntOr(result[2], 1) != 0) {
            Log.w(TAG, "Unable to start Service Control supervisor"
                    + (result != null && result.length > 1 ? ": " + result[1] : ""));
        }
    }

    /** Dispatch a validated Android-originated event to the root-owned boxctl supervisor. */
    public static void dispatchServiceControlEvent(String event) {
        if (!"device-locked".equals(event) && !"device-unlocked".equals(event)) {
            return;
        }
        String home = boxHomeDir;
        if (home == null || home.length() == 0) {
            home = "/data/user/0/com.boxproxy.honk/files/box";
        }
        String command = "\"" + home + "/bin/boxctl\" --home \"" + home
                + "\" service-control event " + event;
        String[] result = exec(Collections.singletonList(command), 10000);
        if (result == null || result.length < 3 || parseIntOr(result[2], 1) != 0) {
            Log.w(TAG, "Service Control event failed: " + event
                    + (result != null && result.length > 1 ? " " + result[1] : ""));
        }
    }

    public static boolean ensureConnected() {
        if (baseUrl != null && authToken != null) {
            return true;
        }
        synchronized (LOCK) {
            if (baseUrl != null && authToken != null) {
                return true;
            }
            String home = resolveHomeDirLocked();
            if (home == null || home.length() == 0) {
                Log.e(TAG, "Unable to resolve BoxProxy home directory");
                return false;
            }
            File homeFile = new File(home);
            if (!homeFile.exists()) {
                homeFile.mkdirs();
            }
            return tryStartManagedDaemonLocked(home);
        }
    }

    private static Context resolveContextLocked() {
        Context ctx = appContext;
        if (ctx == null) {
            try {
                Class appCls = Class.forName("com.box.app.AppApplication");
                Field hField = appCls.getField("h");
                Object val = hField.get(null);
                if (val instanceof Context) {
                    ctx = (Context) val;
                    appContext = ctx;
                }
            } catch (Throwable ignored) {
            }
        }
        return ctx;
    }

    private static String resolveHomeDirLocked() {
        if (boxHomeDir != null && boxHomeDir.length() > 0) {
            return boxHomeDir;
        }
        Context ctx = resolveContextLocked();
        if (ctx != null) {
            File home = new File(ctx.getFilesDir(), "box");
            boxHomeDir = home.getAbsolutePath();
            return boxHomeDir;
        }
        return "/data/user/0/com.boxproxy.honk/files/box";
    }

    private static boolean tryStartManagedDaemonLocked(String home) {
        try {
            Context ctx = resolveContextLocked();
            if (ctx == null) {
                return false;
            }
            ApplicationInfo ai = ctx.getApplicationInfo();
            if (ai == null || ai.nativeLibraryDir == null) {
                return false;
            }
            File daemonBin = new File(ai.nativeLibraryDir, "libboxproxyd.so");
            if (!daemonBin.isFile()) {
                Log.e(TAG, "Managed Rust backend binary missing: " + daemonBin.getAbsolutePath());
                return false;
            }
            if (managedProcess != null) {
                try {
                    managedProcess.destroy();
                } catch (Throwable ignored) {
                }
                managedProcess = null;
            }
            ProcessBuilder pb = new ProcessBuilder(
                    daemonBin.getAbsolutePath(),
                    "--home", home,
                    "--listen", "127.0.0.1:0",
                    "--mode", "embedded-daemon",
                    "--print-ready"
            );
            pb.redirectErrorStream(true);
            Process proc = pb.start();
            BufferedReader reader = new BufferedReader(new InputStreamReader(proc.getInputStream(), "UTF-8"));
            String readyLine = null;
            String line;
            int linesRead = 0;
            while (linesRead < 32 && (line = reader.readLine()) != null) {
                linesRead++;
                if (line.startsWith("BOXPROXYD_READY ")) {
                    readyLine = line;
                    break;
                }
                Log.d(TAG, "boxproxyd: " + line);
            }
            if (readyLine == null) {
                try {
                    proc.destroy();
                } catch (Throwable ignored) {
                }
                Log.e(TAG, "libboxproxyd.so exited without printing BOXPROXYD_READY");
                return false;
            }
            String rest = readyLine.substring("BOXPROXYD_READY ".length()).trim();
            int sp = rest.indexOf(' ');
            if (sp <= 0 || sp >= rest.length() - 1) {
                try {
                    proc.destroy();
                } catch (Throwable ignored) {
                }
                Log.e(TAG, "Malformed BOXPROXYD_READY handshake");
                return false;
            }
            String url = rest.substring(0, sp).trim();
            String token = rest.substring(sp + 1).trim();
            while (url.endsWith("/")) {
                url = url.substring(0, url.length() - 1);
            }
            managedProcess = proc;
            Thread drainer = new Thread(new RustProcessDrainer(proc.getInputStream()), "boxproxyd-drain");
            drainer.setDaemon(true);
            drainer.start();

            applyEndpointLocked(url, token);
            Log.i(TAG, "Managed Rust backend started at " + url);
            return true;
        } catch (Throwable e) {
            Log.e(TAG, "Failed to spawn managed libboxproxyd.so", e);
            return false;
        }
    }

    private static void applyEndpointLocked(String url, String token) {
        String host = "127.0.0.1";
        int port = 0;
        try {
            URI uri = new URI(url);
            if (uri.getHost() != null && uri.getHost().length() > 0) {
                host = uri.getHost();
            }
            if (uri.getPort() > 0) {
                port = uri.getPort();
            }
        } catch (Throwable ignored) {
        }
        proxyHost = host;
        proxyPort = port;
        authToken = token;
        baseUrl = url;
    }

    private static void resetConnection() {
        synchronized (LOCK) {
            baseUrl = null;
            authToken = null;
            if (managedProcess != null) {
                try {
                    managedProcess.destroy();
                } catch (Throwable ignored) {
                }
                managedProcess = null;
            }
        }
    }

    private static RustHttpTask performHttp(
            String method,
            String url,
            String token,
            String jsonBody,
            int connectMs,
            int readMs
    ) throws IOException {
        RustHttpTask task = new RustHttpTask(method, url, token, jsonBody, connectMs, readMs);
        boolean isMain = false;
        try {
            Looper mainLooper = Looper.getMainLooper();
            isMain = (mainLooper != null && Looper.myLooper() == mainLooper);
        } catch (Throwable ignored) {
        }
        if (isMain) {
            Thread t = new Thread(task, "boxproxy-rust-http");
            t.start();
            try {
                t.join();
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                throw new IOException("interrupted waiting for rust http worker", ie);
            }
        } else {
            task.run();
        }
        if (task.error != null) {
            throw task.error;
        }
        return task;
    }

    private static RustHttpTask requestWithFailover(
            String method,
            String path,
            String jsonBody,
            int connectMs,
            int readMs
    ) throws IOException {
        if (!ensureConnected()) {
            throw new IOException("Rust backend unavailable");
        }
        try {
            return performHttp(method, baseUrl + path, authToken, jsonBody, connectMs, readMs);
        } catch (IOException firstErr) {
            resetConnection();
            if (ensureConnected()) {
                return performHttp(method, baseUrl + path, authToken, jsonBody, connectMs, readMs);
            }
            throw firstErr;
        }
    }

    /**
     * Replaces t76.v (x76.f / libsu shell execution).
     * Returns String[3]: [0] = stdout, [1] = stderr, [2] = exitCode as decimal string.
     */
    public static String[] exec(List commands, int timeoutMs) {
        int effectiveTimeout = timeoutMs > 0 ? timeoutMs : 60000;
        try {
            JSONArray arr = new JSONArray();
            if (commands != null) {
                int count = commands.size();
                for (int i = 0; i < count; i++) {
                    Object item = commands.get(i);
                    if (item != null) {
                        arr.put(item.toString());
                    }
                }
            }
            JSONObject req = new JSONObject();
            req.put("commands", arr);
            req.put("timeout_ms", effectiveTimeout);

            RustHttpTask resp = requestWithFailover(
                    "POST",
                    "/api/v1/exec",
                    req.toString(),
                    5000,
                    effectiveTimeout + 5000
            );
            if (resp.statusCode >= 200 && resp.statusCode < 300) {
                JSONObject obj = new JSONObject(resp.responseBody);
                String stdout = obj.optString("stdout", "");
                String stderr = obj.optString("stderr", "");
                int code = obj.optInt("exit_code", 1);
                return new String[] { stdout, stderr, String.valueOf(code) };
            }
            return new String[] {
                    "",
                    "rust-backend HTTP " + resp.statusCode + ": " + resp.responseBody,
                    "1"
            };
        } catch (Throwable e) {
            String msg = e.getMessage();
            if (msg == null) {
                msg = e.getClass().getName();
            }
            return new String[] { "", "rust-backend exec error: " + msg, "1" };
        }
    }

    /**
     * Replaces kv0.v (x76.i root availability check).
     */
    public static boolean isRootAvailable() {
        try {
            RustHttpTask resp = requestWithFailover("GET", "/api/v1/health", null, 3000, 5000);
            if (resp.statusCode == 200) {
                JSONObject obj = new JSONObject(resp.responseBody);
                return obj.optBoolean("root_available", false);
            }
            return false;
        } catch (Throwable e) {
            Log.w(TAG, "isRootAvailable error: " + e.getMessage());
            return false;
        }
    }

    /**
     * Replaces mt0.g default Clash API endpoint discovery.
     * Points the native BoxProxy frontend at the Rust backend's transparent Clash HTTP+WS reverse proxy.
     *
     * Returns String[6]:
     *   [0]: "1" if supported, "0" otherwise
     *   [1]: core name (non-null)
     *   [2]: proxy host (non-null)
     *   [3]: proxy port as string
     *   [4]: proxy Bearer token (nullable)
     *   [5]: error message (nullable)
     */
    public static String[] resolveClashEndpoint(String coreHint) {
        String safeCore = coreHint != null ? coreHint : "";
        try {
            RustHttpTask resp = requestWithFailover("GET", "/api/v1/clash/endpoint", null, 3000, 5000);
            if (resp.statusCode == 200) {
                JSONObject obj = new JSONObject(resp.responseBody);
                boolean supported = obj.optBoolean("supported", false);
                String core = obj.optString("core", safeCore);
                if (core == null || core.length() == 0) {
                    core = safeCore;
                }
                String host = obj.optString("proxy_host", proxyHost != null ? proxyHost : "127.0.0.1");
                if (host == null || host.length() == 0) {
                    host = "127.0.0.1";
                }
                int port = obj.optInt("proxy_port", proxyPort);
                String tok = obj.optString("proxy_token", authToken != null ? authToken : "");
                String err = obj.isNull("error") ? null : obj.optString("error", null);
                if (err != null && err.length() == 0) {
                    err = null;
                }
                return new String[] {
                        supported ? "1" : "0",
                        core,
                        host,
                        String.valueOf(port),
                        tok.length() > 0 ? tok : null,
                        err
                };
            }
            return new String[] {
                    "0",
                    safeCore,
                    "127.0.0.1",
                    "0",
                    null,
                    "rust-backend HTTP " + resp.statusCode
            };
        } catch (Throwable e) {
            String msg = e.getMessage();
            if (msg == null || msg.length() == 0) {
                msg = e.getClass().getName();
            }
            return new String[] { "0", safeCore, "127.0.0.1", "0", null, msg };
        }
    }

    public static int parseIntOr(String value, int fallback) {
        if (value == null) {
            return fallback;
        }
        try {
            return Integer.parseInt(value.trim());
        } catch (Throwable ignored) {
            return fallback;
        }
    }

    /**
     * Seam #5 (replaces na6.e): offloads YAML/JSON/JSONC parsing + recursive `<<`
     * merge expansion from Kotlin/SnakeYAML to Rust `POST /api/v1/config/parse`.
     */
    public static JSONObject parseConfigToJson(String content) {
        if (content == null || content.trim().length() == 0) {
            return null;
        }
        try {
            JSONObject req = new JSONObject();
            req.put("content", content);
            RustHttpTask resp = requestWithFailover("POST", "/api/v1/config/parse", req.toString(), 3000, 15000);
            if (resp.statusCode == 200) {
                JSONObject body = new JSONObject(resp.responseBody);
                return body.optJSONObject("json");
            }
        } catch (Throwable e) {
            Log.w(TAG, "parseConfigToJson fallback: " + e.getMessage());
            try {
                String clean = content.startsWith("\ufeff") ? content.substring(1) : content;
                return new JSONObject(clean);
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    /**
     * Seams #6 & #7 (replaces na6.c & na6.d): offloads Mihomo/Meow/Sing-box
     * rule-providers extraction (including recursive YAML merges, MD5 cache paths, `{tag}`
     * expansion, format/behavior inference) to Rust `POST /api/v1/rules/providers/parse`.
     *
     * Returns String[N][8]: [name, core, url, path, format, behavior, remote("1"/"0"), inlineContent].
     */
    public static String[][] parseRuleProvidersRaw(String core, String content) {
        if (content == null || content.trim().length() == 0) {
            return new String[0][];
        }
        try {
            JSONObject req = new JSONObject();
            req.put("core", core != null ? core : "mihomo");
            req.put("content", content);
            RustHttpTask resp = requestWithFailover(
                    "POST",
                    "/api/v1/rules/providers/parse",
                    req.toString(),
                    3000,
                    15000
            );
            if (resp.statusCode != 200) {
                return new String[0][];
            }
            JSONObject body = new JSONObject(resp.responseBody);
            JSONArray arr = body.optJSONArray("providers");
            if (arr == null || arr.length() == 0) {
                return new String[0][];
            }
            int len = arr.length();
            String[][] rows = new String[len][];
            for (int i = 0; i < len; i++) {
                JSONObject p = arr.optJSONObject(i);
                if (p == null) {
                    continue;
                }
                String name = p.optString("name", "");
                String pCore = p.optString("core", "Mihomo");
                String url = p.isNull("url") ? null : p.optString("url", null);
                String path = p.isNull("path") ? null : p.optString("path", null);
                String format = p.optString("format", "Structured");
                String behavior = p.optString("behavior", "Unknown");
                String remote = p.optBoolean("remote", false) ? "1" : "0";
                String inline = p.isNull("inline_content") ? null : p.optString("inline_content", null);
                rows[i] = new String[] { name, pCore, url, path, format, behavior, remote, inline };
            }
            return rows;
        } catch (Throwable e) {
            Log.w(TAG, "parseRuleProvidersRaw error: " + e.getMessage());
            return new String[0][];
        }
    }

    public static int mapCoreOrd(String core) {
        if ("Meow".equals(core)) {
            return 1;
        }
        if ("SingBox".equals(core)) {
            return 2;
        }
        return 0;
    }

    public static int mapFormatOrd(String fmt) {
        if ("Text".equals(fmt)) {
            return 0;
        }
        if ("Mrs".equals(fmt)) {
            return 2;
        }
        if ("Binary".equals(fmt)) {
            return 3;
        }
        return 1;
    }

    public static int mapBehaviorOrd(String beh) {
        if ("Domain".equals(beh)) {
            return 0;
        }
        if ("IpCidr".equals(beh)) {
            return 1;
        }
        if ("Classical".equals(beh)) {
            return 2;
        }
        return 3;
    }

    /**
     * Seam #8 (replaces e52.r): offloads Subscription-Userinfo parsing to Rust
     * `POST /api/v1/subscription/userinfo`. Returns long[4] {upload, download, total, expire}
     * iff valid (total > 0), otherwise null.
     */
    public static long[] parseSubscriptionUserinfo(String header) {
        if (header == null || header.trim().length() == 0) {
            return null;
        }
        try {
            JSONObject req = new JSONObject();
            req.put("header", header);
            RustHttpTask resp = requestWithFailover(
                    "POST",
                    "/api/v1/subscription/userinfo",
                    req.toString(),
                    2000,
                    5000
            );
            if (resp.statusCode == 200) {
                JSONObject obj = new JSONObject(resp.responseBody);
                if (!obj.optBoolean("valid", false)) {
                    return null;
                }
                return new long[] {
                        obj.optLong("upload_bytes", 0L),
                        obj.optLong("download_bytes", 0L),
                        obj.optLong("total_bytes", 0L),
                        obj.optLong("expire_epoch_sec", 0L)
                };
            }
        } catch (Throwable e) {
            Log.w(TAG, "parseSubscriptionUserinfo error: " + e.getMessage());
        }
        return null;
    }

    /**
     * Seam #9 (replaces lf0.t): offloads streaming file SHA-256 digest calculation
     * to Rust `POST /api/v1/files/sha256` with safe local fallback for out-of-sandbox paths.
     */
    public static String sha256File(File file) {
        if (file == null || !file.isFile() || file.length() <= 0L) {
            return "";
        }
        try {
            JSONObject req = new JSONObject();
            req.put("path", file.getAbsolutePath());
            RustHttpTask resp = requestWithFailover(
                    "POST",
                    "/api/v1/files/sha256",
                    req.toString(),
                    3000,
                    20000
            );
            if (resp.statusCode == 200) {
                JSONObject obj = new JSONObject(resp.responseBody);
                String digest = obj.optString("sha256", "");
                if (digest.length() == 64 || !obj.optBoolean("exists", true)) {
                    return digest;
                }
            }
        } catch (Throwable e) {
            Log.w(TAG, "sha256File falling back to local digest: " + e.getMessage());
        }
        return sha256FileLocalFallback(file);
    }

    private static String sha256FileLocalFallback(File file) {
        FileInputStream fis = null;
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            fis = new FileInputStream(file);
            byte[] buf = new byte[8192];
            int n;
            while ((n = fis.read(buf)) > 0) {
                md.update(buf, 0, n);
            }
            byte[] dig = md.digest();
            char[] hex = new char[dig.length * 2];
            String lut = "0123456789abcdef";
            for (int i = 0; i < dig.length; i++) {
                int v = dig[i] & 0xFF;
                hex[i * 2] = lut.charAt(v >>> 4);
                hex[i * 2 + 1] = lut.charAt(v & 0x0F);
            }
            return new String(hex);
        } catch (Throwable ignored) {
            return "";
        } finally {
            if (fis != null) {
                try {
                    fis.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    /**
     * Generic authenticated JSON helpers for `/api/v1/*` control plane APIs.
     */
    public static String apiGet(String path) {
        try {
            RustHttpTask resp = requestWithFailover("GET", path, null, 3000, 15000);
            return resp.responseBody != null ? resp.responseBody : "";
        } catch (Throwable e) {
            return "{\"ok\":false,\"code\":\"TRANSPORT_ERROR\",\"error\":\"" + e.getMessage() + "\"}";
        }
    }

    public static String apiPost(String path, String jsonBody) {
        try {
            RustHttpTask resp = requestWithFailover("POST", path, jsonBody != null ? jsonBody : "{}", 3000, 30000);
            return resp.responseBody != null ? resp.responseBody : "";
        } catch (Throwable e) {
            return "{\"ok\":false,\"code\":\"TRANSPORT_ERROR\",\"error\":\"" + e.getMessage() + "\"}";
        }
    }

    public static String apiPut(String path, String jsonBody) {
        try {
            RustHttpTask resp = requestWithFailover("PUT", path, jsonBody != null ? jsonBody : "{}", 3000, 30000);
            return resp.responseBody != null ? resp.responseBody : "";
        } catch (Throwable e) {
            return "{\"ok\":false,\"code\":\"TRANSPORT_ERROR\",\"error\":\"" + e.getMessage() + "\"}";
        }
    }
    /** Typed endpoint helpers used by the Service Control settings surface. */
    public static String getServiceControlSettings() {
        return apiGet("/api/v1/service-control/settings");
    }

    public static String putServiceControlSettings(String jsonBody) {
        return apiPut("/api/v1/service-control/settings", jsonBody);
    }

    public static String getServiceControlStatus() {
        return apiGet("/api/v1/service-control/status");
    }

    public static String postServiceControlEvent(String jsonBody) {
        return apiPost("/api/v1/service-control/event", jsonBody);
    }

}
