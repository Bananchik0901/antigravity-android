package com.agy.proxy;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/**
 * Official AI Unlocker PAID gateway client (ported from confeden/Antigravity src/paid.rs).
 * Supports 8-digit PIN device linking via nova.gratis/store/api/device/connect,
 * license status checks via /v1/device/status, and authenticated HTTPS CONNECT tunnels
 * over dedicated EU gateways + RU relay (preserving EU gateway SNI).
 */
public final class PaidGatewayClient {

    private static final String TAG = "PaidGateway";
    private static final String PREF_NAME = "antigravity_proxy_prefs";
    private static final String KEY_PAID_CACHED_STATUS = "paid_cached_status";
    private static final String KEY_PAID_ELIGIBLE = "paid_eligible";
    private static final String DEVICE_FILE = "paid-device.json";

    private static final String CODE_ALPHABET = "0123456789ABCDEFGHJKMNPQRSTVWXYZ";
    private static final String STOREFRONT_BASE_URL = "https://nova.gratis/store/";
    private static final String STOREFRONT_CONNECT_URL = "https://nova.gratis/store/api/device/connect";

    private static final String[] DEFAULT_NODES = new String[] {
            "eu1-aiu.nova-app.eu",
            "eu2-aiu.nova-app.eu",
            "eu3-aiu.nova-app.eu",
            "eu4-aiu.nova-app.eu",
            "eu5-aiu.nova-app.eu",
            "eu6-aiu.nova-app.eu",
            "eu7-aiu.nova-app.eu",
            "eu8-aiu.nova-app.eu",
            "eu9-aiu.nova-app.eu",
            "eu10-aiu.nova-app.eu",
            "eu12-aiu.nova-app.eu"
    };
    private static final String DEFAULT_RELAY = "ru1.relay-aiu.nova-app.eu";
    private static final int[] PORTS = new int[] { 443, 8443 };

    private static final SecureRandom RANDOM = new SecureRandom();
    private static volatile Hop lastGoodHop = null;

    private PaidGatewayClient() {}

    public static final class Device {
        public final String code;
        public final String proof;

        public Device(String code, String proof) {
            this.code = code;
            this.proof = proof;
        }
    }

    private static final class Hop {
        final String connectHost;
        final int port;
        final String sniHost;
        final String label;

        Hop(String connectHost, int port, String sniHost, String label) {
            this.connectHost = connectHost;
            this.port = port;
            this.sniHost = sniHost;
            this.label = label;
        }
    }

    public static synchronized Device loadOrCreateDevice(Context context) throws IOException {
        File file = new File(context.getFilesDir(), DEVICE_FILE);
        if (file.isFile()) {
            try (FileInputStream fis = new FileInputStream(file)) {
                byte[] buf = new byte[(int) Math.min(file.length(), 4096)];
                int n = fis.read(buf);
                if (n > 0) {
                    JSONObject obj = new JSONObject(new String(buf, 0, n, StandardCharsets.UTF_8));
                    String code = obj.optString("code", "").trim();
                    String proof = obj.optString("proof", "").trim();
                    if (isValidDevice(code, proof)) {
                        return new Device(code, proof);
                    }
                }
            } catch (Exception e) {
                Log.w(TAG, "Corrupted paid-device.json, regenerating: " + e.getMessage());
            }
        }

        byte[] bytes = new byte[44];
        RANDOM.nextBytes(bytes);
        StringBuilder codeSb = new StringBuilder(12);
        for (int i = 0; i < 12; i++) {
            codeSb.append(CODE_ALPHABET.charAt(bytes[i] & 31));
        }
        StringBuilder proofSb = new StringBuilder(64);
        for (int i = 12; i < 44; i++) {
            proofSb.append(String.format(Locale.US, "%02x", bytes[i] & 0xff));
        }
        Device dev = new Device(codeSb.toString(), proofSb.toString());
        try {
            JSONObject obj = new JSONObject();
            obj.put("code", dev.code);
            obj.put("proof", dev.proof);
            try (FileOutputStream fos = new FileOutputStream(file)) {
                fos.write(obj.toString().getBytes(StandardCharsets.UTF_8));
                fos.flush();
            }
        } catch (Exception e) {
            throw new IOException("Не удалось сохранить paid-device.json: " + e.getMessage(), e);
        }
        return dev;
    }

    public static String getDeviceCodeSafe(Context context) {
        try {
            return loadOrCreateDevice(context).code;
        } catch (Exception e) {
            return "—";
        }
    }

    private static boolean isValidDevice(String code, String proof) {
        if (code == null || code.length() != 12) return false;
        for (int i = 0; i < code.length(); i++) {
            if (CODE_ALPHABET.indexOf(code.charAt(i)) < 0) return false;
        }
        if (proof == null || proof.length() != 64) return false;
        for (int i = 0; i < proof.length(); i++) {
            char c = proof.charAt(i);
            if (!((c >= '0' && c <= '9') || (c >= 'a' && c <= 'f'))) return false;
        }
        return true;
    }

    public static String getCachedStatus(Context context) {
        if (context == null) return "";
        return context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
                .getString(KEY_PAID_CACHED_STATUS, "");
    }

    public static boolean isCachedEligible(Context context) {
        if (context == null) return false;
        return context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
                .getBoolean(KEY_PAID_ELIGIBLE, false);
    }

    private static void saveCachedStatus(Context context, boolean eligible, String summary) {
        if (context == null) return;
        SharedPreferences.Editor ed = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE).edit();
        ed.putBoolean(KEY_PAID_ELIGIBLE, eligible);
        ed.putString(KEY_PAID_CACHED_STATUS, summary);
        ed.apply();
    }

    public static String normalizePin(String raw) {
        if (raw == null) throw new IllegalArgumentException("Введите 8-значный PIN-код");
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (!Character.isWhitespace(c) && c != '-') {
                sb.append(c);
            }
        }
        String digits = sb.toString();
        if (digits.length() != 8) {
            throw new IllegalArgumentException("Код не найден, проверьте корректность (8 цифр)");
        }
        for (int i = 0; i < 8; i++) {
            if (digits.charAt(i) < '0' || digits.charAt(i) > '9') {
                throw new IllegalArgumentException("Код не найден, проверьте корректность (8 цифр)");
            }
        }
        return digits;
    }

    /** Links this Android device to an existing PAID subscription using an 8-digit PIN from Storefront/PC. */
    public static String connectWithPin(Context context, String rawPin) throws Exception {
        String pin = normalizePin(rawPin);
        Device dev = loadOrCreateDevice(context);

        JSONObject payload = new JSONObject();
        payload.put("pin", pin);
        payload.put("code", dev.code);
        payload.put("proof", dev.proof);
        byte[] bodyBytes = payload.toString().getBytes(StandardCharsets.UTF_8);

        HttpURLConnection conn = (HttpURLConnection) new URL(STOREFRONT_CONNECT_URL).openConnection();
        conn.setRequestMethod("POST");
        conn.setConnectTimeout(10000);
        conn.setReadTimeout(15000);
        conn.setDoOutput(true);
        conn.setRequestProperty("Content-Type", "application/json");
        conn.setRequestProperty("Accept", "application/json");
        try (OutputStream os = conn.getOutputStream()) {
            os.write(bodyBytes);
            os.flush();
        }

        int status = conn.getResponseCode();
        InputStream is = status >= 400 ? conn.getErrorStream() : conn.getInputStream();
        String respBody = is != null ? readAllUtf8(is) : "";
        conn.disconnect();

        JSONObject data = null;
        try {
            if (!respBody.trim().isEmpty()) {
                data = new JSONObject(respBody);
            }
        } catch (Exception ignored) {}

        if (status == 200 && data != null) {
            return parseAndStoreLicense(context, data);
        } else if (status == 400 || status == 404) {
            throw new IllegalArgumentException("Код не найден, проверьте корректность (8 цифр)");
        } else {
            String err = data != null ? data.optString("error", "") : "";
            if (err.isEmpty()) err = "Не удалось подключить устройство (HTTP " + status + ")";
            throw new IOException(err);
        }
    }

    /** Registers this device on PAID gateways (/v1/device/register) and returns the official Storefront URL (#code=...). */
    public static String registerAndGetStorefrontUrl(Context context) throws Exception {
        Device dev = loadOrCreateDevice(context);
        callDeviceApi(dev, "register");
        return STOREFRONT_BASE_URL + "#code=" + dev.code;
    }

    /** Checks PAID license status directly against PAID gateways (/v1/device/status). */
    public static String checkStatus(Context context) throws Exception {
        Device dev = loadOrCreateDevice(context);
        JSONObject data = callDeviceApi(dev, "status");
        return parseAndStoreLicense(context, data);
    }

    private static JSONObject callDeviceApi(Device dev, String action) throws Exception {
        JSONObject payload = new JSONObject();
        payload.put("code", dev.code);
        payload.put("proof", dev.proof);
        byte[] bodyBytes = payload.toString().getBytes(StandardCharsets.UTF_8);

        String connId = nextConnId();
        String head = "POST /v1/device/" + action + " HTTP/1.1\r\n"
                + "Host: " + DEFAULT_NODES[0] + "\r\n"
                + "X-AIU-Conn-Id: " + connId + "\r\n"
                + "Content-Type: application/json\r\n"
                + "Content-Length: " + bodyBytes.length + "\r\n"
                + "Connection: close\r\n\r\n";
        byte[] headBytes = head.getBytes(StandardCharsets.UTF_8);
        byte[] req = new byte[headBytes.length + bodyBytes.length];
        System.arraycopy(headBytes, 0, req, 0, headBytes.length);
        System.arraycopy(bodyBytes, 0, req, headBytes.length, bodyBytes.length);

        IOException lastErr = null;
        for (Hop hop : buildRoutePlan()) {
            SSLSocket ssl = null;
            try {
                ssl = openGatewayTls(hop, 4000, 15000);
                OutputStream out = ssl.getOutputStream();
                out.write(req);
                out.flush();

                InputStream in = ssl.getInputStream();
                String statusLine = readLine(in);
                if (statusLine == null || !statusLine.startsWith("HTTP/1.1 ")) {
                    throw new IOException("Некорректный ответ шлюза");
                }
                int httpCode = parseHttpStatus(statusLine);
                int contentLength = -1;
                String line;
                while ((line = readLine(in)) != null && !line.isEmpty()) {
                    int colon = line.indexOf(':');
                    if (colon > 0) {
                        String k = line.substring(0, colon).trim();
                        String v = line.substring(colon + 1).trim();
                        if ("Content-Length".equalsIgnoreCase(k)) {
                            try { contentLength = Integer.parseInt(v); } catch (NumberFormatException ignored) {}
                        }
                    }
                }
                String respStr;
                if (contentLength >= 0 && contentLength <= 16384) {
                    byte[] body = new byte[contentLength];
                    readFully(in, body);
                    respStr = new String(body, StandardCharsets.UTF_8);
                } else {
                    respStr = readAllUtf8(in);
                }
                lastGoodHop = hop;
                JSONObject data = respStr.trim().isEmpty() ? new JSONObject() : new JSONObject(respStr);
                if (httpCode == 200) {
                    return data;
                } else {
                    String err = data.optString("error", "Шлюз PAID отклонил запрос (HTTP " + httpCode + ")");
                    throw new IOException(err);
                }
            } catch (IOException e) {
                lastErr = e;
            } finally {
                closeQuietly(ssl);
            }
        }
        throw lastErr != null ? lastErr : new IOException("Нет связи со шлюзами PAID");
    }

    /** Opens an authenticated PAID CONNECT tunnel to targetHost:targetPort. Returns null if unreachable or refused. */
    public static Socket openTunnel(Context context, String targetHost, int targetPort) {
        Device dev;
        try {
            dev = loadOrCreateDevice(context);
        } catch (Exception e) {
            Log.w(TAG, "Failed to load paid-device.json: " + e.getMessage());
            return null;
        }

        String connId = nextConnId();
        String req = "CONNECT " + targetHost + ":" + targetPort + " HTTP/1.1\r\n"
                + "Host: " + targetHost + ":" + targetPort + "\r\n"
                + "X-AIU-Conn-Id: " + connId + "\r\n"
                + "Proxy-Authorization: Device " + dev.code + "." + dev.proof + "\r\n\r\n";
        byte[] reqBytes = req.getBytes(StandardCharsets.UTF_8);

        for (Hop hop : buildRoutePlan()) {
            SSLSocket ssl = null;
            try {
                ssl = openGatewayTls(hop, 4000, 20000);
                OutputStream out = ssl.getOutputStream();
                out.write(reqBytes);
                out.flush();

                InputStream in = ssl.getInputStream();
                String statusLine = readLine(in);
                int status = parseHttpStatus(statusLine);
                int contentLength = 0;
                String line;
                while ((line = readLine(in)) != null && !line.isEmpty()) {
                    int colon = line.indexOf(':');
                    if (colon > 0 && "Content-Length".equalsIgnoreCase(line.substring(0, colon).trim())) {
                        try { contentLength = Integer.parseInt(line.substring(colon + 1).trim()); } catch (NumberFormatException ignored) {}
                    }
                }
                if (status == 200) {
                    lastGoodHop = hop;
                    Log.i(TAG, "PAID tunnel established via " + hop.label + " -> " + targetHost + ":" + targetPort + " [conn=" + connId + "]");
                    return ssl;
                } else {
                    String errBody = "";
                    if (contentLength > 0 && contentLength <= 2048) {
                        byte[] b = new byte[contentLength];
                        try { readFully(in, b); errBody = new String(b, StandardCharsets.UTF_8); } catch (Exception ignored) {}
                    }
                    Log.w(TAG, "PAID gateway " + hop.label + " refused CONNECT (" + status + "): " + errBody);
                    closeQuietly(ssl);
                    // Auth / license refusal (401/402/403) won't succeed on another node
                    if (status == 401 || status == 402 || status == 403) {
                        saveCachedStatus(context, false, "🔴 Отказ PAID (HTTP " + status + ")");
                        return null;
                    }
                }
            } catch (Exception e) {
                Log.w(TAG, "PAID hop " + hop.label + " failed: " + e.getMessage());
                closeQuietly(ssl);
                if (hop == lastGoodHop) {
                    lastGoodHop = null;
                }
            }
        }
        return null;
    }

    private static List<Hop> buildRoutePlan() {
        List<Hop> list = new ArrayList<>();
        Hop sticky = lastGoodHop;
        if (sticky != null) {
            list.add(sticky);
        }
        // Try RU relay first with eu1 SNI (reliable from RU ISPs without VPN), then direct EU nodes
        for (int port : PORTS) {
            addHopIfAbsent(list, new Hop(DEFAULT_RELAY, port, DEFAULT_NODES[0], DEFAULT_RELAY + ":" + port + " (SNI " + DEFAULT_NODES[0] + ")"));
        }
        for (String node : DEFAULT_NODES) {
            addHopIfAbsent(list, new Hop(node, 443, node, node + ":443"));
        }
        for (String node : DEFAULT_NODES) {
            addHopIfAbsent(list, new Hop(node, 8443, node, node + ":8443"));
        }
        return list;
    }

    private static void addHopIfAbsent(List<Hop> list, Hop candidate) {
        for (Hop h : list) {
            if (h.connectHost.equals(candidate.connectHost) && h.port == candidate.port && h.sniHost.equals(candidate.sniHost)) {
                return;
            }
        }
        list.add(candidate);
    }

    private static SSLSocket openGatewayTls(Hop hop, int connectTimeoutMs, int readTimeoutMs) throws IOException {
        Socket raw = new Socket();
        raw.connect(new InetSocketAddress(hop.connectHost, hop.port), connectTimeoutMs);
        raw.setSoTimeout(readTimeoutMs);
        try {
            SSLContext ctx = SSLContext.getInstance("TLS");
            ctx.init(null, null, null);
            SSLSocketFactory factory = ctx.getSocketFactory();
            SSLSocket ssl = (SSLSocket) factory.createSocket(raw, hop.sniHost, hop.port, true);
            ssl.setSoTimeout(readTimeoutMs);
            ssl.startHandshake();
            return ssl;
        } catch (IOException e) {
            closeQuietly(raw);
            throw e;
        } catch (Exception e) {
            closeQuietly(raw);
            throw new IOException("TLS init failed: " + e.getMessage(), e);
        }
    }

    private static String parseAndStoreLicense(Context context, JSONObject data) {
        boolean eligible = data.optBoolean("eligible", false);
        long expiresAt = data.optLong("expires_at", 0L);
        String reason = data.optString("reason", "");
        JSONObject usage = data.optJSONObject("device_usage");

        StringBuilder sb = new StringBuilder();
        if (eligible) {
            sb.append("🟢 PAID активен");
            if (expiresAt > 0) {
                sb.append(" до ").append(formatMsk(expiresAt));
            }
            if (usage != null) {
                sb.append(" (устройств: ")
                        .append(usage.optInt("active_devices", 0))
                        .append("/")
                        .append(usage.optInt("device_capacity", 0))
                        .append(")");
            }
        } else {
            sb.append("🔴 PAID неактивен");
            String msg = mapReason(reason);
            if (!msg.isEmpty()) {
                sb.append(": ").append(msg);
            }
        }
        String summary = sb.toString();
        saveCachedStatus(context, eligible, summary);
        return summary;
    }

    private static String mapReason(String reason) {
        if ("device_limit".equals(reason)) {
            return "Все слоты лицензии заняты. Отключите одно из устройств в Витрине.";
        } else if ("expired".equals(reason)) {
            return "Срок действия лицензии PAID закончился.";
        } else if ("revoked".equals(reason)) {
            return "Лицензия PAID отозвана.";
        } else if ("authorization_required".equals(reason)) {
            return "Откройте Витрину, чтобы обновить авторизацию.";
        }
        return reason == null ? "" : reason;
    }

    private static String formatMsk(long unixSecs) {
        SimpleDateFormat sdf = new SimpleDateFormat("dd.MM.yyyy HH:mm 'МСК'", Locale.US);
        sdf.setTimeZone(TimeZone.getTimeZone("GMT+3"));
        return sdf.format(new Date(unixSecs * 1000L));
    }

    private static String nextConnId() {
        byte[] b = new byte[6];
        RANDOM.nextBytes(b);
        StringBuilder sb = new StringBuilder(12);
        for (byte x : b) {
            sb.append(String.format(Locale.US, "%02x", x & 0xff));
        }
        return sb.toString();
    }

    private static int parseHttpStatus(String statusLine) {
        if (statusLine == null) return 0;
        String[] parts = statusLine.trim().split("\\s+");
        if (parts.length < 2) return 0;
        try {
            return Integer.parseInt(parts[1]);
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        int b;
        while ((b = in.read()) != -1) {
            if (b == '\n') break;
            if (b != '\r') baos.write(b);
        }
        if (b == -1 && baos.size() == 0) return null;
        return baos.toString("UTF-8");
    }

    private static void readFully(InputStream in, byte[] buf) throws IOException {
        int off = 0;
        while (off < buf.length) {
            int n = in.read(buf, off, buf.length - off);
            if (n == -1) throw new IOException("Unexpected EOF");
            off += n;
        }
    }

    private static String readAllUtf8(InputStream in) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while ((n = in.read(buf)) != -1) {
            baos.write(buf, 0, n);
            if (baos.size() > 32768) break;
        }
        return baos.toString("UTF-8");
    }

    private static void closeQuietly(Socket s) {
        try {
            if (s != null && !s.isClosed()) s.close();
        } catch (IOException ignored) {}
    }
}
