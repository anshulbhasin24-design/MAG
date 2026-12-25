package com.fresh4k.firetv;

import android.content.Intent;
import android.media.AudioManager;
import android.os.Bundle;
import android.speech.RecognizerIntent;
import android.view.KeyEvent;
import android.view.inputmethod.InputMethodManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebView;

/**
 * MainActivity (a copy of the Android TV app's) on an Amazon Fire TV. Fire TV runs Fire OS,
 * which is Android, so this class only covers what the Fire TV remote lacks.
 *
 * - The remote has no colour keys, Info or CH+/-: its Menu key (☰) opens an options panel
 *   instead (fire-tv/firetv.js), listing the actions those keys do on the current screen.
 * - It has no number keys, and focusing a text field doesn't bring up a keyboard: OK on the
 *   search field (or an empty PIN field) opens the Fire TV keyboard. Its Next/Done key then
 *   submits the field.
 * - Alexa keeps the mic button to itself, and Fire TV usually has no Android speech
 *   recognizer, so voice search shows only where one exists. On the Fire TV keyboard you
 *   can still hold the mic button to dictate.
 * - Fast forward, Rewind, Play/Pause (and CH+/-, Info, colour keys on remotes that have them)
 *   are taken here, before the WebView. Fire OS's WebView often keeps media keys for itself,
 *   so the page's player never saw them through MainActivity.onKeyDown. Holding Fast forward
 *   or Rewind keeps seeking.
 * - Volume and Mute always change the media volume, the one the video plays on. On a TV
 *   controlled over HDMI-CEC, Fire OS passes that on to the TV or soundbar.
 */
public class FireMainActivity extends MainActivity {

    /** Key code firetv.js listens for: the Menu key (the JS ContextMenu key code). */
    private static final int JS_MENU = 93;

    /** firetv.js: fkFire.keyboard() opens the keyboard on the page's focused text field. */
    final class Fire {
        @JavascriptInterface
        public void keyboard() {
            runOnUiThread(new Runnable() { @Override public void run() { showKeyboard(); } });
        }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setVolumeControlStream(AudioManager.STREAM_MUSIC);   // volume keys: the video's volume, not the system's
    }

    @Override
    void addBridges(WebView web) {
        web.addJavascriptInterface(new Fire(), "fkFire");
    }

    @Override
    boolean hasVoice() {
        return getPackageManager().resolveActivity(new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH), 0) != null;
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (web == null) return super.dispatchKeyEvent(event);
        boolean down = event.getAction() == KeyEvent.ACTION_DOWN;
        switch (event.getKeyCode()) {
            case KeyEvent.KEYCODE_MENU:
                if (down && event.getRepeatCount() == 0) sendKey(JS_MENU);
                return true;
            case KeyEvent.KEYCODE_VOLUME_UP:
            case KeyEvent.KEYCODE_VOLUME_DOWN:
            case KeyEvent.KEYCODE_VOLUME_MUTE:
                if (down) adjustVolume(event.getKeyCode());
                return true;
            case KeyEvent.KEYCODE_MEDIA_FAST_FORWARD:
            case KeyEvent.KEYCODE_MEDIA_REWIND:
            case KeyEvent.KEYCODE_CHANNEL_UP:
            case KeyEvent.KEYCODE_CHANNEL_DOWN:
                if (down) sendKey(KEY_MAP.get(event.getKeyCode()));              // held: keeps seeking / zapping
                return true;
            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
            case KeyEvent.KEYCODE_MEDIA_PLAY:
            case KeyEvent.KEYCODE_MEDIA_PAUSE:
            case KeyEvent.KEYCODE_MEDIA_STOP:
            case KeyEvent.KEYCODE_INFO:
            case KeyEvent.KEYCODE_PROG_RED:
            case KeyEvent.KEYCODE_PROG_GREEN:
            case KeyEvent.KEYCODE_PROG_YELLOW:
            case KeyEvent.KEYCODE_PROG_BLUE:
                if (down && event.getRepeatCount() == 0) sendKey(KEY_MAP.get(event.getKeyCode()));
                return true;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_BUTTON_A:            // game controller
                // OK reaches the page as Enter either way. Marking it lets firetv.js tell the
                // remote's OK (open the keyboard) from the keyboard's own Done/Enter (submit).
                if (down) sendSelect();
                return true;
            default:
                return super.dispatchKeyEvent(event);
        }
    }

    /** Volume keys: the media stream, with Fire OS's own volume bar (and CEC to the TV where set up). */
    private void adjustVolume(int keyCode) {
        AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
        if (am == null) return;
        int dir = keyCode == KeyEvent.KEYCODE_VOLUME_UP ? AudioManager.ADJUST_RAISE
            : keyCode == KeyEvent.KEYCODE_VOLUME_DOWN ? AudioManager.ADJUST_LOWER : AudioManager.ADJUST_TOGGLE_MUTE;
        am.adjustStreamVolume(AudioManager.STREAM_MUSIC, dir, AudioManager.FLAG_SHOW_UI);
    }

    private void sendSelect() {
        web.evaluateJavascript(
            "(function(){var e=document.createEvent('Event');e.initEvent('keydown',true,true);" +
            "e.keyCode=13;e.which=13;e.fkSelect=true;document.dispatchEvent(e);})();", null);
    }

    // SHOW_FORCED: the page focused the field from script, not from a tap, and an implicit
    // request can be ignored then.
    // requestFocus() only when the WebView lacks focus: on a WebView that has it, Chromium
    // treats it as focus arriving from outside and moves the page's focus to its first
    // focusable element (the side list), away from the search field. The keyboard then has
    // no field to type into and doesn't open.
    @SuppressWarnings("deprecation")
    private void showKeyboard() {
        if (web == null) return;
        if (!web.hasFocus()) web.requestFocus();
        InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
        if (imm != null && !imm.showSoftInput(web, InputMethodManager.SHOW_FORCED)) {
            imm.toggleSoftInput(InputMethodManager.SHOW_FORCED, 0);
        }
    }
}
