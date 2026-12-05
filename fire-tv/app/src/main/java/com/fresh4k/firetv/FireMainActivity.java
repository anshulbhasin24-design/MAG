package com.fresh4k.firetv;

import android.content.Intent;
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

    private void sendSelect() {
        web.evaluateJavascript(
            "(function(){var e=document.createEvent('Event');e.initEvent('keydown',true,true);" +
            "e.keyCode=13;e.which=13;e.fkSelect=true;document.dispatchEvent(e);})();", null);
    }

    // SHOW_FORCED: the page focused the field from script, not from a tap, and an implicit
    // request can be ignored then.
    @SuppressWarnings("deprecation")
    private void showKeyboard() {
        if (web == null) return;
        web.requestFocus();
        InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
        if (imm != null && !imm.showSoftInput(web, InputMethodManager.SHOW_FORCED)) {
            imm.toggleSoftInput(InputMethodManager.SHOW_FORCED, 0);
        }
    }
}
