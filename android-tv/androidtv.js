// IP TV on Android TV. Loaded after tv/app/transport.js and before web/app.js, in the
// Android TV build only (android-tv/stage.py). ES5, like the rest of the page. Based on
// fire-tv/firetv.js.
//
// Android TV remotes differ: some have colour keys, Info, CH+/- and Next/Previous, others
// only a D-pad, OK, Back and Home. So:
//  - Menu, or holding OK, opens a panel with the screen's extra actions; choosing one sends
//    the key. MainActivity sends both as MENU.
//  - The key hints at the bottom of the screen hide the keys this remote lacks and show
//    "HOLD OK More" instead.
//  - OK on the search field (or an empty PIN field) opens the on-screen keyboard
//    (MainActivity). The keyboard's Next/Done key submits, as Enter would.
(function () {
  'use strict';

  var MENU = 93;                 // MainActivity sends the Menu key, or OK held, as this
  var UP = 38, DOWN = 40, OK = 13;
  var CLOSE = { 93: 1, 413: 1, 27: 1, 461: 1, 8: 1 };   // Menu or Back closes the panel

  // Raw key codes, as the TV remote sends them (transport.js's fkKeyMap turns them into app.js keys).
  var DOTS = { red: 403, green: 404, yellow: 405, blue: 406 };
  var CH_NEXT = 33, CH_PREV = 34, INFO = 457, PLAY = 415, NEXT = 176, PREV = 177;
  // The Android key behind each hint (KeyEvent.KEYCODE_*): does the remote have it?
  var ANDROID = { red: 183, green: 184, yellow: 185, blue: 186, INFO: 165, CH: 166, PLAY: [85, 126], NEXT: 87, PREV: 88 };
  function hasKey(name) {
    var codes = [].concat(ANDROID[name] || []);
    if (!codes.length || !window.fkRemote) return true;
    for (var i = 0; i < codes.length; i++) if (fkRemote.hasKey(codes[i])) return true;
    return false;
  }

  if (window.fkLabels) fkLabels.skip = true;     // app.js: show the Next / Previous hints during an episode

  function $(id) { return document.getElementById(id); }
  function text(el) { return (el.textContent || '').replace(/\s+/g, ' ').replace(/^ | $/g, ''); }

  // Opens the on-screen keyboard on the focused field. If anything moves the page's focus off
  // the field meanwhile, it goes back, so the keyboard types into the field.
  function keyboard() {
    var a = document.activeElement;
    var field = a && (a.id === 'search' || a.id === 'find' || a.id === 'pin') ? a : null;
    if (window.fkRemote) fkRemote.keyboard();
    if (field) setTimeout(function () {
      if (document.activeElement !== field && document.body.className.indexOf('z-' + field.id) >= 0) field.focus();
    }, 150);
  }

  function sendKey(code) {
    var e = document.createEvent('Event');
    e.initEvent('keydown', true, true);
    e.keyCode = code;
    e.which = code;
    document.dispatchEvent(e);
  }

  // ------------------------------------------------------------- key hints
  // app.js writes each hint as <span><b class="k">NAME</b>Label</span> or
  // <span><b class="dot COLOUR"></b>Label</span>. These are the ones a remote may lack,
  // as menu entries: [{ label, run }].
  function entriesFor(span) {
    var b = span.getElementsByTagName('b')[0];
    if (!b) return [];
    var label = text(span).slice(text(b).length).replace(/^ /, '') || text(span);
    var m = /\bdot (red|green|yellow|blue)\b/.exec(b.className);
    if (m) return [{ label: label, run: function () { sendKey(DOTS[m[1]]); } }];
    var name = text(b);
    if (name === 'INFO') return [{ label: label, run: function () { sendKey(INFO); } }];
    if (name === 'PLAY') return [{ label: label, run: function () { sendKey(PLAY); } }];
    if (name === 'NEXT') return [{ label: label, run: function () { sendKey(NEXT); } }];
    if (name === 'PREV') return [{ label: label, run: function () { sendKey(PREV); } }];
    if (name === 'CH') return [
      { label: 'Next page', run: function () { sendKey(CH_NEXT); } },
      { label: 'Previous page', run: function () { sendKey(CH_PREV); } }
    ];
    if (name === 'MIC') return [{ label: 'Voice search', run: function () { if (window.fkVoiceNative) fkVoiceNative.start(); } }];
    return [];
  }

  function lacksKey(span) {
    var b = span.getElementsByTagName('b')[0], m = b && /\bdot (\w+)/.exec(b.className);
    return !!b && !hasKey(m ? m[1] : text(b));
  }

  var HINTS = ['hint', 'osd-hint', 'u-hint', 'pin-hint'];

  // The app's zone for each text field (body class z-search, z-find, z-pin).
  var FIELDS = { search: 1, find: 1, pin: 1 };
  function inZone(id) { return new RegExp('(^| )z-' + id + '( |$)').test(document.body.className); }

  // Typing: the focused field is the one the app is on. After the keyboard's Next the field
  // can keep the page's focus while the app has moved on to the results, so focus alone
  // isn't enough: OK there must open the title, not the keyboard again.
  function isTyping() {
    var a = document.activeElement, id = a && a.id;
    return (id === 'search' || id === 'find') && inZone(id);
  }

  // A field left focused outside its zone: let go of it, so the remote's keys and the
  // hints follow the app, and the on-screen keyboard doesn't come back on it.
  function releaseField() {
    var a = document.activeElement, id = a && a.id;
    if (FIELDS[id] && !inZone(id)) a.blur();
  }

  // Rewrites one hint bar for this remote. Setting a class doesn't fire the observer
  // (it watches children only), and the extra spans are added once, so this settles.
  function tidy(el) {
    var spans = el.children, hidden = false, i;
    for (i = 0; i < spans.length; i++) {
      var s = spans[i];
      if (s.className === 'fk-more' || s.className === 'fk-type') continue;
      if (lacksKey(s)) { s.className = 'fk-hide'; hidden = true; }
      else if (s.className === 'fk-hide') hidden = true;
    }
    var more = el.querySelector('.fk-more');
    if (hidden && !more) {
      more = document.createElement('span');
      more.className = 'fk-more';
      more.innerHTML = '<b class="k">HOLD OK</b>More';
      el.appendChild(more);
    }
    if (el.id === 'hint' && isTyping() && !el.querySelector('.fk-type')) {
      var t = document.createElement('span');
      t.className = 'fk-type';
      t.innerHTML = '<b class="k">OK</b>Keyboard';
      el.insertBefore(t, el.firstChild);
    }
  }

  function watchHints() {
    if (!window.MutationObserver) return;
    var css = document.createElement('style');
    css.textContent =
      '.fk-hide { display: none; }' +
      '#fk-menu { display: none; position: absolute; right: 40px; top: 76px; width: 380px; z-index: 205;' +
      ' background: rgba(24,24,24,.96); border-radius: 14px; padding: 12px 0 14px; box-shadow: 0 20px 60px rgba(0,0,0,.6); }' +
      '#fk-menu.on { display: block; }';
    document.getElementsByTagName('head')[0].appendChild(css);
    for (var i = 0; i < HINTS.length; i++) {
      var el = $(HINTS[i]);
      if (!el) continue;
      new MutationObserver((function (el) { return function () { tidy(el); }; })(el))
        .observe(el, { childList: true });
    }
  }

  // ---------------------------------------------------------- options panel
  var box = null, items = [], sel = 0;

  function visible(el) { return el && el.offsetWidth > 0 && el.offsetHeight > 0; }

  function collect() {
    var out = [];
    for (var i = 0; i < HINTS.length; i++) {
      var el = $(HINTS[i]);
      // During playback the bar with the hints is usually hidden; its actions still apply.
      if (!visible(el) && !(el && el.id === 'osd-hint' && inZone('player'))) continue;
      for (var j = 0; j < el.children.length; j++) out = out.concat(entriesFor(el.children[j]));
    }
    if (isTyping()) out.unshift({ label: 'Keyboard', run: keyboard });
    var seen = {}, uniq = [];                    // e.g. "MIC Speak" and "Green: Voice search"
    for (var k = 0; k < out.length; k++) {
      if (seen[out[k].label]) continue;
      seen[out[k].label] = 1;
      uniq.push(out[k]);
    }
    return uniq;
  }

  function draw() {
    var h = '<div class="pm-head">OPTIONS</div>';
    if (!items.length) h += '<div class="pm-dead">Nothing more on this screen</div>';
    for (var i = 0; i < items.length; i++) {
      h += '<div class="pm-item' + (i === sel ? ' focus' : '') + '">' +
        items[i].label.replace(/[&<>]/g, function (c) { return { '&': '&amp;', '<': '&lt;', '>': '&gt;' }[c]; }) + '</div>';
    }
    box.innerHTML = h;
  }

  function openMenu() {
    if (!box) {
      box = document.createElement('div');
      box.id = 'fk-menu';
      document.body.appendChild(box);
    }
    items = collect();
    sel = 0;
    draw();
    box.className = 'on';
  }
  function isOpen() { return box && box.className === 'on'; }
  function closeMenu() { if (box) box.className = ''; }

  function stop(e) {
    e.preventDefault();
    e.stopImmediatePropagation();
  }

  // Window capture runs before every listener on document (transport.js's Back handling
  // and app.js's keys), so the panel gets its keys first.
  window.addEventListener('keydown', function (e) {
    var k = e.keyCode;
    if (isOpen()) {
      stop(e);
      if (k === UP && sel > 0) { sel--; draw(); }
      else if (k === DOWN && sel < items.length - 1) { sel++; draw(); }
      else if (k === OK) {
        var it = items[sel];
        closeMenu();
        if (it) setTimeout(it.run, 0);        // after this key event has finished
      }
      else if (CLOSE[k]) closeMenu();
      return;
    }
    if (k === MENU) { stop(e); openMenu(); return; }
    if (k === OK && e.fkSelect) {               // the remote's OK (not the keyboard's Enter)
      var a = document.activeElement;
      if (isTyping() || (a && a.id === 'pin' && !a.value && inZone('pin'))) { stop(e); keyboard(); }
    }
  }, true);

  // After app.js has handled a key (it may have changed zone), and whenever a field gains
  // focus, drop a field the app is no longer on.
  document.addEventListener('keydown', function () { setTimeout(releaseField, 0); }, false);

  // The PIN prompt has no other way to type: open the keyboard with it.
  document.addEventListener('focusin', function (e) {
    var id = e.target && e.target.id;
    if (FIELDS[id] && !inZone(id)) { setTimeout(releaseField, 0); return; }
    if (id === 'pin') keyboard();
  }, false);

  watchHints();
})();
