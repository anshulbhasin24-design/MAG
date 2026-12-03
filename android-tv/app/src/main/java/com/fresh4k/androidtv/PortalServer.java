package com.fresh4k.androidtv;

import android.content.Context;
import android.util.Log;

import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Iterator;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * server.py's job for the MAG, run on the TV: serves the MAG's copy of the UI (assets/mag/,
 * staged by stage.py), the /api/* routes through the shared Portal, My List and resume points
 * (/api/state, kept in mag_state.json in the app's files), and raw SRT subtitles for the MAG's
 * player. Plain HTTP/1.0-style: one request per connection.
 */
final class PortalServer {
    static final String TAG = "fresh4k-server";
    static final int PORT = 8080;
    private static final int MAX_BODY = 1 << 20;     // /api/state posts are a few KB

    private final Context ctx;
    private final File stateFile;
    private final Object stateLock = new Object();
    private final ExecutorService pool = Executors.newCachedThreadPool();
    private volatile ServerSocket socket;

    PortalServer(Context ctx) {
        this.ctx = ctx.getApplicationContext();
        this.stateFile = new File(this.ctx.getFilesDir(), "mag_state.json");
    }

    /** Binds the port and starts accepting on a background thread. */
    void start() throws IOException {
        ServerSocket s = new ServerSocket();
        s.setReuseAddress(true);
        s.bind(new InetSocketAddress(PORT));
        socket = s;
        Thread t = new Thread(new Runnable() {
            @Override public void run() { acceptLoop(); }
        }, "fresh4k-accept");
        t.setDaemon(true);
        t.start();
        Log.i(TAG, "listening on port " + PORT);
    }

    void stop() {
        try { if (socket != null) socket.close(); } catch (IOException e) { /* closing anyway */ }
        pool.shutdownNow();
    }

    private void acceptLoop() {
        ServerSocket s = socket;
        while (s != null && !s.isClosed()) {
            try {
                final Socket c = s.accept();
                pool.execute(new Runnable() {
                    @Override public void run() { handle(c); }
                });
            } catch (IOException e) {
                if (!s.isClosed()) Log.w(TAG, "accept: " + e.getMessage());
            }
        }
    }

    // ------------------------------------------------------------ one request
    private void handle(Socket c) {
        try {
            c.setSoTimeout(60000);
            InputStream in = new BufferedInputStream(c.getInputStream());
            OutputStream out = c.getOutputStream();
            String requestLine = readLine(in);
            if (requestLine == null || requestLine.isEmpty()) return;
            String[] parts = requestLine.split(" ");
            if (parts.length < 2) { send(out, 400, "text/plain", bytes("bad request")); return; }
            String method = parts[0].toUpperCase(Locale.US);
            int length = 0;
            String line;
            while ((line = readLine(in)) != null && !line.isEmpty()) {
                int colon = line.indexOf(':');
                if (colon > 0 && line.substring(0, colon).trim().equalsIgnoreCase("Content-Length")) {
                    try { length = Integer.parseInt(line.substring(colon + 1).trim()); } catch (NumberFormatException e) { length = 0; }
                }
            }
            String target = parts[1];
            int qmark = target.indexOf('?');
            String path = decode(qmark < 0 ? target : target.substring(0, qmark));
            JSONObject query = parseQuery(qmark < 0 ? "" : target.substring(qmark + 1));

            if (method.equals("POST")) {
                if (!path.equals("/api/state") || length < 0 || length > MAX_BODY) { send(out, 404, "text/plain", bytes("not found")); return; }
                byte[] body = readN(in, length);
                saveState(body);
                send(out, 204, null, null);
            } else if (method.equals("GET") || method.equals("HEAD")) {
                get(out, path, query, method.equals("HEAD"));
            } else {
                send(out, 405, "text/plain", bytes("method not allowed"));
            }
        } catch (Exception e) {
            Log.w(TAG, "request failed: " + e);
        } finally {
            try { c.close(); } catch (IOException e) { /* gone */ }
        }
    }

    private void get(OutputStream out, String path, JSONObject q, boolean head) throws IOException {
        if (path.equals("/api/state")) {
            send(out, 200, "application/json; charset=utf-8", head ? null : loadState());
            return;
        }
        if (path.equals("/api/vod/subtitle") || path.equals("/api/vod/subtitle.srt")) {
            try {
                double shift = 0;
                try { shift = Double.parseDouble(q.optString("shift", "0")); } catch (NumberFormatException e) { shift = 0; }
                String srt = Shared.portal(ctx).subtitles.srt(q.optString("url", ""), q.optString("track", ""), shift);
                send(out, srt.isEmpty() ? 404 : 200, "application/x-subrip; charset=utf-8", head ? null : bytes(srt));
            } catch (Exception e) {
                send(out, 502, "text/plain", bytes(String.valueOf(e.getMessage())));
            }
            return;
        }
        if (path.startsWith("/api/")) {
            byte[] body;
            int status;
            try {
                Object data = Shared.portal(ctx).route(path, q);
                body = bytes(String.valueOf(data instanceof JSONObject || data instanceof org.json.JSONArray
                    ? data : JSONObject.wrap(data)));
                status = 200;
            } catch (Exception e) {
                body = bytes(Json.put(Json.obj(), "error", String.valueOf(e.getMessage())).toString());
                status = 502;
            }
            send(out, status, "application/json; charset=utf-8", head ? null : body);
            return;
        }
        // The UI's files. "/" is index.html; nothing outside assets/mag/ is reachable.
        String name = path.equals("/") ? "index.html" : path.substring(1);
        if (name.contains("..") || name.isEmpty()) { send(out, 404, "text/plain", bytes("not found")); return; }
        byte[] file;
        try {
            file = Shared.asset(ctx, "mag/" + name);
        } catch (IOException e) {
            send(out, 404, "text/plain", bytes("not found"));
            return;
        }
        send(out, 200, contentType(name), head ? null : file);
    }

    // ----------------------------------------------------------------- state
    /** server.py read_state(): the whole state object, or {} if there is none yet. */
    private byte[] loadState() {
        synchronized (stateLock) {
            try {
                if (stateFile.exists()) return readFile(stateFile);
            } catch (IOException e) {
                Log.w(TAG, "read state: " + e.getMessage());
            }
            return bytes("{}");
        }
    }

    /** server.py POST /api/state: merge the posted keys into the saved state, atomically. */
    private void saveState(byte[] body) throws Exception {
        JSONObject update = new JSONObject(new String(body, StandardCharsets.UTF_8));
        synchronized (stateLock) {
            JSONObject state;
            try {
                state = stateFile.exists()
                    ? new JSONObject(new String(readFile(stateFile), StandardCharsets.UTF_8))
                    : new JSONObject();
            } catch (Exception e) {
                state = new JSONObject();
            }
            for (Iterator<String> it = update.keys(); it.hasNext(); ) {
                String k = it.next();
                state.put(k, update.get(k));
            }
            File tmp = new File(stateFile.getPath() + ".tmp");
            try (FileOutputStream f = new FileOutputStream(tmp)) {
                f.write(bytes(state.toString()));
                f.getFD().sync();
            }
            if (!tmp.renameTo(stateFile)) throw new IOException("could not save state");
        }
    }

    // ------------------------------------------------------------- plumbing
    private static void send(OutputStream out, int status, String type, byte[] body) throws IOException {
        StringBuilder h = new StringBuilder();
        h.append("HTTP/1.1 ").append(status).append(' ').append(reason(status)).append("\r\n");
        if (type != null) h.append("Content-Type: ").append(type).append("\r\n");
        h.append("Content-Length: ").append(body == null ? 0 : body.length).append("\r\n");
        h.append("Cache-Control: no-cache\r\n");
        h.append("Connection: close\r\n\r\n");
        out.write(bytes(h.toString()));
        if (body != null) out.write(body);
        out.flush();
    }

    private static String reason(int status) {
        switch (status) {
            case 200: return "OK";
            case 204: return "No Content";
            case 400: return "Bad Request";
            case 404: return "Not Found";
            case 405: return "Method Not Allowed";
            default: return "Bad Gateway";
        }
    }

    private static String contentType(String name) {
        String n = name.toLowerCase(Locale.US);
        if (n.endsWith(".html")) return "text/html; charset=utf-8";
        if (n.endsWith(".css")) return "text/css; charset=utf-8";
        if (n.endsWith(".js")) return "application/javascript; charset=utf-8";
        if (n.endsWith(".json")) return "application/json; charset=utf-8";
        if (n.endsWith(".png")) return "image/png";
        if (n.endsWith(".jpg") || n.endsWith(".jpeg")) return "image/jpeg";
        if (n.endsWith(".svg")) return "image/svg+xml";
        if (n.endsWith(".ico")) return "image/x-icon";
        return "application/octet-stream";
    }

    private static JSONObject parseQuery(String qs) {
        JSONObject q = new JSONObject();
        if (qs.isEmpty()) return q;
        for (String pair : qs.split("&")) {
            if (pair.isEmpty()) continue;
            int eq = pair.indexOf('=');
            String k = decode(eq < 0 ? pair : pair.substring(0, eq));
            String v = eq < 0 ? "" : decode(pair.substring(eq + 1));
            try { q.put(k, v); } catch (org.json.JSONException e) { /* skip a bad key */ }
        }
        return q;
    }

    private static String decode(String s) {
        try { return URLDecoder.decode(s, "UTF-8"); } catch (Exception e) { return s; }
    }

    private static String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        int ch;
        while ((ch = in.read()) != -1) {
            if (ch == '\n') break;
            if (ch != '\r') b.write(ch);
            if (b.size() > 16384) throw new IOException("header line too long");
        }
        if (ch == -1 && b.size() == 0) return null;
        return new String(b.toByteArray(), StandardCharsets.ISO_8859_1);
    }

    private static byte[] readN(InputStream in, int n) throws IOException {
        byte[] buf = new byte[n];
        int off = 0;
        while (off < n) {
            int r = in.read(buf, off, n - off);
            if (r < 0) throw new IOException("body cut short");
            off += r;
        }
        return buf;
    }

    private static byte[] readFile(File f) throws IOException {
        try (InputStream in = new FileInputStream(f)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
            return out.toByteArray();
        }
    }

    private static byte[] bytes(String s) { return s.getBytes(StandardCharsets.UTF_8); }
}
