package com.box.rust;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * Top-level HTTP worker avoiding anonymous inner classes (for strict javac 21 + d8 8.2 compatibility)
 * and safely offloading loopback requests if ever invoked from the Android main thread.
 */
public final class RustHttpTask implements Runnable {
    public final String method;
    public final String url;
    public final String authToken;
    public final String jsonBody;
    public final int connectTimeoutMs;
    public final int readTimeoutMs;

    public int statusCode;
    public String responseBody;
    public IOException error;

    public RustHttpTask(
            String method,
            String url,
            String authToken,
            String jsonBody,
            int connectTimeoutMs,
            int readTimeoutMs
    ) {
        this.method = method;
        this.url = url;
        this.authToken = authToken;
        this.jsonBody = jsonBody;
        this.connectTimeoutMs = connectTimeoutMs;
        this.readTimeoutMs = readTimeoutMs;
        this.statusCode = -1;
        this.responseBody = "";
        this.error = null;
    }

    @Override
    public void run() {
        HttpURLConnection conn = null;
        try {
            URL target = new URL(this.url);
            conn = (HttpURLConnection) target.openConnection();
            conn.setRequestMethod(this.method);
            conn.setConnectTimeout(this.connectTimeoutMs);
            conn.setReadTimeout(this.readTimeoutMs);
            conn.setUseCaches(false);
            if (this.authToken != null && this.authToken.length() > 0) {
                conn.setRequestProperty("Authorization", "Bearer " + this.authToken);
            }
            if (this.jsonBody != null) {
                byte[] payload = this.jsonBody.getBytes("UTF-8");
                conn.setDoOutput(true);
                conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                conn.setFixedLengthStreamingMode(payload.length);
                OutputStream os = conn.getOutputStream();
                try {
                    os.write(payload);
                    os.flush();
                } finally {
                    os.close();
                }
            }
            int code = conn.getResponseCode();
            this.statusCode = code;
            InputStream is = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
            if (is != null) {
                try {
                    ByteArrayOutputStream baos = new ByteArrayOutputStream();
                    byte[] buf = new byte[4096];
                    int n;
                    while ((n = is.read(buf)) != -1) {
                        baos.write(buf, 0, n);
                    }
                    this.responseBody = new String(baos.toByteArray(), "UTF-8");
                } finally {
                    is.close();
                }
            } else {
                this.responseBody = "";
            }
        } catch (IOException e) {
            this.error = e;
        } catch (Throwable t) {
            this.error = new IOException("rust http transport failure: " + t.getMessage(), t);
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }
}
