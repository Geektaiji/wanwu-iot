package com.geektaiji.c3hub;

import android.os.Handler;
import android.os.Looper;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** 极简 HTTP 通道（HttpURLConnection，零依赖），回调统一回到主线程。 */
final class HttpLink {

    interface Cb {
        void onResponse(int code, String body, String error);
    }

    private static final ExecutorService POOL = Executors.newFixedThreadPool(2);
    private static final Handler UI = new Handler(Looper.getMainLooper());

    private HttpLink() {}

    static void get(String url, Cb cb) {
        req("GET", url, null, cb);
    }

    static void post(String url, String body, Cb cb) {
        req("POST", url, body, cb);
    }

    private static void req(final String method, final String url, final String body, final Cb cb) {
        POOL.execute(() -> {
            HttpURLConnection c = null;
            int code = -1;
            String resp = null;
            String err = null;
            try {
                c = (HttpURLConnection) new URL(url).openConnection();
                c.setConnectTimeout(2500);
                c.setReadTimeout(2500);
                c.setRequestMethod(method);
                c.setRequestProperty("Accept", "application/json");
                c.setRequestProperty("Connection", "close");
                if (body != null) {
                    byte[] b = body.getBytes(StandardCharsets.UTF_8);
                    c.setDoOutput(true);
                    c.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                    c.setFixedLengthStreamingMode(b.length);
                    OutputStream os = c.getOutputStream();
                    os.write(b);
                    os.flush();
                    os.close();
                }
                code = c.getResponseCode();
                InputStream is = code >= 400 ? c.getErrorStream() : c.getInputStream();
                resp = readAll(is);
            } catch (Exception e) {
                err = e.getClass().getSimpleName() + (e.getMessage() == null ? "" : ": " + e.getMessage());
            } finally {
                if (c != null) c.disconnect();
            }
            final int fc = code;
            final String fr = resp;
            final String fe = err;
            UI.post(() -> cb.onResponse(fc, fr, fe));
        });
    }

    private static String readAll(InputStream is) throws Exception {
        if (is == null) return null;
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        byte[] buf = new byte[1024];
        int n;
        while ((n = is.read(buf)) > 0) bo.write(buf, 0, n);
        is.close();
        return new String(bo.toByteArray(), StandardCharsets.UTF_8);
    }

    /** 把用户输入规整成 base url：192.168.1.50 / http://ip:8080/ 都能用。 */
    static String normalize(String input) {
        String s = input.trim();
        if (s.isEmpty()) return "";
        if (!s.startsWith("http://") && !s.startsWith("https://")) s = "http://" + s;
        while (s.endsWith("/")) s = s.substring(0, s.length() - 1);
        return s;
    }
}
