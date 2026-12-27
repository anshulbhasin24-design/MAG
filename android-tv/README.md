# IP TV on Android TV

A standalone Android TV app. The UI and the portal client both run on the TV, the same
way the LG webOS build works (`tv/`). `server.py` is **not** needed.

- `app/src/main/java/.../Portal.java`: port of the LG build's Node service
  (`tv/app/service/services.js`), with `Subtitles.java` and `WikiInfo.java` for the
  subtitle and details lookups.
- `app/src/main/java/.../MainActivity.java`: a full-screen WebView that loads the UI
  from the app's assets, and the `fkNative` bridge the page calls into.
- `androidtv.js`: the remote's options panel, key hints and on-screen keyboard.
- `theme.css`: the look, a copy of the Fire TV app's.
- `stage.py`: copies `web/`, `tv/app/transport.js` and the two files above into the app's assets, with your
  `config.json` (the same file the LG and MAG builds use). Gradle runs it on every build.

## What to install first (on the build PC)

| Need | Why | Get it |
|---|---|---|
| **Android Studio** (Ladybug 2024.2 or newer) | builds and installs the APK; includes JDK 17 and Gradle | https://developer.android.com/studio |
| **Android SDK Platform 34** and **Build-Tools 34** | the project compiles against API 34 | Studio → Settings → Languages & Frameworks → Android SDK |
| **Python 3** (`python3`, or `py` on Windows) | `stage.py` runs on every build | https://www.python.org/ |
| `config.json` in the repo root | your MAC and device IDs (see the main README) | already set up for the MAG and the LG |

No libraries beyond the Android framework are needed.

## On the TV

1. Settings → Device Preferences → About → press **OK** on *Build* seven times.
2. Settings → Device Preferences → Developer options → turn on **USB debugging** and
   **ADB / network debugging**.
3. Note the TV's IP address (Settings → Network).

## Build and install

1. Check `config.json` in the repo root has your MAC, `device_id` and `device_id2`.
2. In Android Studio, open the `android-tv/` folder and let Gradle sync. Studio runs
   `stage.py` as part of the build.
3. Connect to the TV over ADB: `adb connect TV_IP:5555`, accept the prompt on the TV,
   pick the TV in Studio's device list and press **Run**.
   Or from the terminal: `./gradlew installDebug`.

To update the UI or the config later, rebuild and run again; `stage.py` copies the
latest `web/`, `tv/app/transport.js` and `config.json` every time.

## Remote keys

| Remote | Does |
|---|---|
| D-pad, OK | navigate and select |
| Menu, or **hold OK** | options: the screen's extra actions (My List, Details, Subtitles, Next episode...), for remotes without the keys below |
| Back | back one screen; during playback, stop. At the home screen it does nothing: press **Home** to leave |
| Play / Pause | play the selected title now; pause while playing |
| Fast forward / Rewind | 2 min forward / back, hold to keep going. In the menus: next / previous page |
| Next | next episode, or next channel in Live TV. In the menus: next page |
| Previous | start again; in the first 10 seconds, the previous episode. Live TV: previous channel. In the menus: previous page |
| Stop | close the player |
| Channel up / down | next / previous channel in Live TV; page through lists |
| Red / Green / Yellow / Blue, Info | the page's colour-key actions and details, if the remote has them |

The key hints at the bottom of the screen leave out keys the remote doesn't have and show
**HOLD OK More** instead. `androidtv.js` does this, `MainActivity.java` catches the keys.

OK on the search field or the PIN prompt opens the TV's keyboard. Number keys work for the PIN too.

## Tested

On a Sony BRAVIA 4K (Android 9): the keys above, the PIN lock, VOD and Live TV playback, search.
