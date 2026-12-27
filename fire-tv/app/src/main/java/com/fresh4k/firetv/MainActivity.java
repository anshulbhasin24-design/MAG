package com.fresh4k.firetv;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.speech.RecognizerIntent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.KeyEvent;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.widget.TextView;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * The fresh4k UI (web/, staged into assets by stage.py) running on the TV itself. The portal
 * client is Portal.java, a port of the LG build's Node service. The page talks to it through
 * the fkNative bridge in tv/app/transport.js, the same way the LG build does.
 */
public class MainActivity extends Activity {

    WebView web;                 // package-private: FireMainActivity extends this class
    private Portal portal;
    private final ExecutorService work = Executors.newCachedThreadPool();
    private final Handler ui = new Handler(Looper.getMainLooper());
    private static final int REQ_VOICE = 7;

    // Android remote key -> the code the TV remote sends (see fkKeyMap in tv/app/transport.js).
    // The page maps those codes itself, so this file sends the TV codes, not the K.* values.
    static final Map<Integer, Integer> KEY_MAP = new HashMap<>();   // FireMainActivity uses it too
    static {
        KEY_MAP.put(KeyEvent.KEYCODE_BACK, 413);               // Back acts as the TV's Stop (closes a screen)
        KEY_MAP.put(KeyEvent.KEYCODE_MEDIA_STOP, 413);
        KEY_MAP.put(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, 415);   // Play (the page toggles pause)
        KEY_MAP.put(KeyEvent.KEYCODE_MEDIA_PLAY, 415);
        KEY_MAP.put(KeyEvent.KEYCODE_MEDIA_PAUSE, 415);
        KEY_MAP.put(KeyEvent.KEYCODE_MEDIA_REWIND, 412);
        KEY_MAP.put(KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, 417);
        KEY_MAP.put(KeyEvent.KEYCODE_CHANNEL_UP, 33);          // sent as PageUp; the page maps it to next channel
        KEY_MAP.put(KeyEvent.KEYCODE_CHANNEL_DOWN, 34);        // sent as PageDown; previous channel
        KEY_MAP.put(KeyEvent.KEYCODE_INFO, 457);
        KEY_MAP.put(KeyEvent.KEYCODE_PROG_RED, 403);
        KEY_MAP.put(KeyEvent.KEYCODE_PROG_GREEN, 404);
        KEY_MAP.put(KeyEvent.KEYCODE_PROG_YELLOW, 405);
        KEY_MAP.put(KeyEvent.KEYCODE_PROG_BLUE, 406);
    }

    /** The page's only call into native code: fkNative.call(id, "api", '{"path":..,"params":..}'). */
    final class Native {
        @JavascriptInterface
        public void call(final int id, final String method, final String json) {
            work.execute(new Runnable() {
                @Override public void run() {
                    JSONObject reply = new JSONObject();
                    try {
                        JSONObject req = new JSONObject(json);
                        Object data = portal.routeWaiting(req.optString("path", ""), req.optJSONObject("params"));
                        reply.put("ok", true);
                        reply.put("data", data);
                    } catch (Portal.PortalError e) {
                        putError(reply, e.getMessage());
                    } catch (Exception e) {
                        putError(reply, String.valueOf(e.getMessage()));
                    }
                    final String text = reply.toString();
                    ui.post(new Runnable() {
                        @Override public void run() {
                            web.evaluateJavascript("window.fkResolve(" + id + "," + JSONObject.quote(text) + ");", null);
                        }
                    });
                }
            });
        }
    }

    /** Voice search: the page asks for it (Search tab, green button); the remote's mic key does too. */
    final class Voice {
        @JavascriptInterface
        public void start() {
            ui.post(new Runnable() { @Override public void run() { startVoice(); } });
        }
    }

    private void startVoice() {
        if (web == null) return;
        Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        i.putExtra(RecognizerIntent.EXTRA_PROMPT, "Search movies & series");
        i.putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1);
        try {
            startActivityForResult(i, REQ_VOICE);
        } catch (ActivityNotFoundException e) {
            voiceReply(null, "Voice search isn't available on this TV");
        }
    }

    /** Hands the spoken words (or an error) to app.js: window.fkVoice(text, error). */
    private void voiceReply(String text, String error) {
        if (web == null) return;
        web.evaluateJavascript("window.fkVoice&&window.fkVoice(" + (text == null ? "null" : JSONObject.quote(text)) + ","
            + (error == null ? "null" : JSONObject.quote(error)) + ");", null);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_VOICE || resultCode != RESULT_OK || data == null) return;
        ArrayList<String> said = data.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS);
        if (said != null && !said.isEmpty() && said.get(0) != null) voiceReply(said.get(0), null);
    }

    /** The remote's mic / search key, when the TV hands it to the app. */
    private static boolean isVoiceKey(int code) {
        return code == KeyEvent.KEYCODE_SEARCH || code == KeyEvent.KEYCODE_VOICE_ASSIST || code == KeyEvent.KEYCODE_ASSIST;
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (web != null && isVoiceKey(event.getKeyCode())) {
            if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) startVoice();
            return true;
        }
        return super.dispatchKeyEvent(event);
    }

    @Override
    public boolean onSearchRequested() {
        if (web == null) return super.onSearchRequested();
        startVoice();
        return true;
    }

    private static void putError(JSONObject reply, String message) {
        try {
            reply.put("ok", false);
            reply.put("error", message);
        } catch (org.json.JSONException e) {
            throw new IllegalStateException(e);
        }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        PortalService.start(this);                  // in case it isn't running yet (first run after install)

        try {
            portal = Shared.portal(this);           // the same login the MAG's portal (PortalService) uses
        } catch (Exception e) {
            TextView msg = new TextView(this);
            msg.setTextSize(20);
            msg.setPadding(60, 60, 60, 60);
            msg.setText("config.json is missing or invalid in the app. Run fire-tv/stage.py and rebuild.\n\n"
                + e.getMessage());
            setContentView(msg);
            return;
        }

        // The page is one fixed screen: never let the view scroll (D-pad keys would, otherwise).
        web = new WebView(this) {
            @Override public void scrollTo(int x, int y) { super.scrollTo(0, 0); }
        };
        web.setVerticalScrollBarEnabled(false);
        web.setHorizontalScrollBarEnabled(false);
        web.setBackgroundColor(0xFF141414);
        setContentView(web);

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);                  // My List, resume points and settings live in localStorage
        s.setAllowFileAccess(true);                    // the UI is in the app's assets
        s.setMediaPlaybackRequiresUserGesture(false);  // start playback without a tap
        s.setSupportZoom(false);
        s.setBuiltInZoomControls(false);
        // The page sizes itself to window.innerWidth (app.js scale()). Use the real screen width,
        // not Android's default 980 px layout, so the UI fills the TV.
        s.setUseWideViewPort(false);
        s.setLoadWithOverviewMode(false);

        web.setWebChromeClient(new WebChromeClient());
        web.addJavascriptInterface(new Native(), "fkNative");
        if (hasVoice()) web.addJavascriptInterface(new Voice(), "fkVoiceNative");
        addBridges(web);
        web.loadUrl("file:///android_asset/web/index.html");
    }

    /** Whether the page offers voice search. FireMainActivity turns it off where no recognizer exists. */
    boolean hasVoice() { return true; }

    /** More fkNative-style bridges for a subclass, added before the page loads. */
    void addBridges(WebView web) {}

    private String readAsset(String name) throws java.io.IOException {
        StringBuilder sb = new StringBuilder();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(getAssets().open(name), StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) sb.append(line).append('\n');
        }
        return sb.toString();
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        Integer mapped = KEY_MAP.get(keyCode);
        if (mapped != null && web != null) {
            sendKey(mapped);
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    /** Fires a keydown with the given code into the page, as the TV's remote would. */
    void sendKey(int code) {
        web.evaluateJavascript(
            "(function(){var e=document.createEvent('Event');e.initEvent('keydown',true,true);" +
            "e.keyCode=" + code + ";e.which=" + code + ";document.dispatchEvent(e);})();", null);
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (web != null) web.onPause();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (web != null) web.onResume();
    }

    @Override
    protected void onDestroy() {
        work.shutdownNow();
        if (web != null) web.destroy();
        super.onDestroy();
    }
}
