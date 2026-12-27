package com.fresh4k.androidtv;

import android.content.Context;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/**
 * The one Portal client in the app. The TV's own UI (MainActivity) and the MAG's server
 * (PortalService) share it, so they share one portal login instead of logging each other out.
 */
final class Shared {
    private Shared() {}

    private static Portal portal;

    static synchronized Portal portal(Context ctx) throws Exception {
        if (portal == null) {
            portal = new Portal(new JSONObject(new String(asset(ctx, "config.json"), StandardCharsets.UTF_8)),
                new java.io.File(ctx.getApplicationContext().getFilesDir(), "portal-session.json"));
        }
        return portal;
    }

    static byte[] asset(Context ctx, String name) throws IOException {
        try (InputStream in = ctx.getApplicationContext().getAssets().open(name)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
            return out.toByteArray();
        }
    }
}
