# IP TV on Amazon Fire TV

The Android TV app (`android-tv/`) for Fire TV Stick, Fire TV Cube and Fire TV Edition
TVs. This is a separate project with its own copy of the code: changing `android-tv/` or
`tv/` doesn't affect it, and changing it doesn't affect them. It reads only the shared UI
(`web/`) and your `config.json` from the rest of the repo.

- `app/src/main/java/com/fresh4k/firetv/`: a copy of the Android TV app's Java (package
  `com.fresh4k.firetv`), plus `FireMainActivity.java` for the remote's Menu key and the
  on-screen keyboard for search and the PIN.
- `firetv.js`: loaded into the page on Fire TV only. It hides the key hints this remote
  can't press and puts those actions behind the **☰ Menu** key.
- `transport.js`: a copy of `tv/app/transport.js`, the page's bridge to the app.
- `stage.py`: copies `web/`, the two scripts and `config.json` into the app's assets.
- `app/src/main/AndroidManifest.xml`: leanback and touchscreen not required, as Amazon asks.

A fix to the shared Java code (in `android-tv/`) has to be copied here by hand.

The app ID is `com.fresh4k.firetv`, so it doesn't clash with the Android TV app. Like that
app, it also serves the MAG portal on port 8080 (see the main README, Step 7).

## Connecting the Fire TV Stick to the computer

Two things that often catch people out:

- **HDMI**: a computer's HDMI port is an *output*, so a Fire TV Stick plugged into it
  shows nothing. Plug the stick into a TV or monitor. To see it on the computer, you need
  an HDMI capture card.
- **USB**: the Fire TV Stick's USB port only powers it. Installing apps (ADB) works over
  **Wi-Fi**. The computer and the stick must be on the same network. (A Fire TV Cube can
  also use ADB over USB.)

## What to install first (on the computer)

The same as for the Android TV app (see `android-tv/README.md`): Android Studio (SDK
Platform 34 and Build-Tools 34), Python 3, and `config.json` in the repo root.

`adb` comes with Android Studio, in the SDK's `platform-tools` folder:

- Windows: `%LOCALAPPDATA%\Android\Sdk\platform-tools\adb.exe`
- Mac: `~/Library/Android/sdk/platform-tools/adb`

Android Studio's **Terminal** tab already has it on the path.

## On the Fire TV

1. **Settings → My Fire TV → About**: highlight the device name (e.g. *Fire TV Stick 4K*)
   and press **OK** seven times, until it says you are a developer. (On older Fire OS
   versions, Developer options are already there.)
2. **Settings → My Fire TV → Developer options**: turn on **ADB debugging**.
3. **Settings → My Fire TV → About → Network**: note the IP address (e.g. `192.168.1.40`).

## Build and install

```
adb connect FIRE_IP:5555
```

The first time, the Fire TV asks **Allow USB debugging?**. Tick *Always allow from this
computer* and choose **OK**. Then run `adb connect` again. `adb devices` should list the
stick as `device`, not `unauthorized`.

Then, from the `fire-tv` folder:

```
gradlew.bat installDebug        # Mac/Linux: ./gradlew installDebug
adb shell am start -n com.fresh4k.firetv/.FireMainActivity
```

Or in Android Studio: **Open** the `fire-tv` folder, pick the Fire TV in the device list
and press **▶ Run**.

**IP TV** then appears under **Your Apps & Channels** (or the **⋯** apps tile on the home
screen). To put it on the home row: highlight it, press **☰**, choose **Move to front**.

To update later, edit `config.json` or `web/`, then `adb connect` and `installDebug`
again. Your lists are kept.

## The Fire TV remote

| Button | Does |
|---|---|
| D-pad, OK | Move, open |
| Back | Back one screen; during playback, stop |
| ☰ Menu | **Options**: the actions other remotes have colour keys for on this screen: My List, Remove from Continue watching, Details, Next/Previous page, Reload, Subtitles. Choose one with OK |
| ⏯ Play/Pause | Play the selected title now; pause while playing |
| ⏪ ⏩ | Rewind, fast forward (2 min) |
| Home | Leave the app |

The key hints at the bottom of the screen show **☰ More** when the options panel has
something for that screen.

**Typing.** Select the search field (or the PIN prompt) and press **OK** to open the Fire
TV keyboard. Results appear as you type, and **Next** on the keyboard shows them. To type by
voice, hold the remote's mic button while the keyboard is open.

**Voice search.** The mic button belongs to Alexa: it doesn't reach apps. The app's own
voice search (the 🎤 in the search field) appears only on a Fire TV that has a speech
recognizer, which most don't. Use dictation on the keyboard instead.

## Not tested yet: check these on the Fire TV first

Installed and opened on a Fire TV Stick 4K Max (Fire OS 7): it logs in and shows the Home
screen. `firetv.js` was tested in a browser with simulated key presses. Not yet checked on
the stick:

- **Keyboard**: OK on the search field opens the Fire TV keyboard, typing updates the
  results, and **Next** shows them.
- **Menu key**: ☰ opens the options panel and not Fire OS's own menu.
- **Video**: the streams are HLS (`.m3u8`), played by the Fire TV's WebView. If playback
  fails, the fix is the same as on Android TV: add hls.js to `web/`.
- **The MAG portal at boot**: Fire OS can be strict about background apps. If the MAG
  can't reach `http://FIRE_IP:8080/` after a restart, open IP TV once.
