# TV (fresh4k)

A Netflix-style TV interface for IPTV providers that use a **Stalker / Ministra
portal** (the kind a MAG box logs in to with its MAC address). It shows your
provider's movies, series and live channels in one app, with resume points, My
List, search, a weather widget, voice search and a PIN lock for adult content.

It runs on:

- **Android TV** (tested on a Sony BRAVIA, Android 9). The TV app also serves
  the interface to a **MAG box** on your network, so the box needs no computer.
- **MAG set-top boxes** (tested on a MAG424 and MAG544w3), through the Android TV
  app above or through `server.py` on any computer.
- **LG webOS TVs**: see [tv/README.md](tv/README.md).
- **Amazon Fire TV** (Fire TV Stick, Cube, Fire TV Edition TVs): see
  [fire-tv/README.md](fire-tv/README.md). It is the Android TV app, adapted to the Fire TV
  remote.

## Screenshots

These screenshots use the built-in demo data (`MOCK=1`), so the titles and
posters are made up. With your provider you'll see real posters and channel logos.

| Home | Movies & Series |
|---|---|
| ![Home screen](docs/screenshots/home.png) | ![Movies & Series](docs/screenshots/movies.png) |
| **A title's page** | **Live TV** |
| ![A title's page](docs/screenshots/title.png) | ![Live TV](docs/screenshots/live.png) |
| **Search** | |
| ![Search](docs/screenshots/search.png) | |

## How it fits together

```
                 ┌───────────────────────────── Android TV ─────────────────────────────┐
 IPTV provider ◄─┤  TV app: logs in to the provider and plays on the TV                 │
 (Stalker portal)│  + a small built-in server on port 8080 that serves the MAG          │
                 └───────────────────────────────▲──────────────────────────────────────┘
                                                 │  http://TV_IP:8080/
                                            MAG box (Portal 1)
```

The TV and the MAG share one login to your provider. The built-in server starts
when the TV turns on, so you never have to open the app for the MAG to work.

---

## Complete setup (Android TV + MAG box)

Takes about 30–45 minutes the first time. You need:

- a Windows, Mac or Linux computer (only for the setup; it can be off afterwards)
- your IPTV provider's **portal address** (e.g. `http://example-provider.tv`)
- the **MAC address** your provider registered (on the MAG: Settings → Device
  info, starts with `00:1A:79:`)

### Step 1: Install the tools on the computer

1. **Python 3**: <https://www.python.org/downloads/>. On Windows, tick
   *Add Python to PATH* in the installer.
2. **Android Studio**: <https://developer.android.com/studio>. Open it once and
   let it finish installing the Android SDK.
3. **Git** (optional): <https://git-scm.com/>. You can also use GitHub's
   *Code → Download ZIP*.

Get the code:

```
git clone https://github.com/anshulbhasin24-design/MAG.git
cd MAG
```

### Step 2: Create your config file

Copy the example and open `config.json` in a text editor:

```
cp config.example.json config.json        # Windows: copy config.example.json config.json
```

Fill in these two lines for now:

```json
"portal": "http://your-provider-portal-address",
"mac": "00:1A:79:XX:XX:XX",
```

`config.json` holds your box's identity. It is already in `.gitignore`: never
commit it, post it or share it.

### Step 3: Copy your box's login IDs (one time)

Most providers also check device IDs that the MAG sends when it logs in. The
easiest way to get them is to let the MAG log in once through `server.py`, which
records them to `capture.log`.

1. Find your computer's IP address: Windows `ipconfig`, Mac/Linux `ifconfig`
   (e.g. `192.168.1.20`).
2. Start the server:

   ```
   python server.py              # Windows may need: py server.py
   ```

3. On the MAG: **Settings → Servers → Portals**, set **Portal 1** to
   `http://COMPUTER_IP:8080/stalker_portal/c/`, save, and reboot the box. It
   now logs in to your provider through the computer, and its usual portal
   appears.
4. On the computer, find the login line:

   ```
   grep "action=get_profile" capture.log | tail -1
   # Windows PowerShell: Select-String "action=get_profile" capture.log | Select-Object -Last 1
   ```

5. Copy these values from that line into `config.json`:
   `device_id`, `device_id2`, `sn`, `hw_version`, `hw_version_2`
   (add the keys that aren't in the file yet, e.g. `"sn": "…",`).
6. Stop the server with **Ctrl+C**. You can delete `capture.log` now.

### Step 4: Personalise the config (optional)

| Setting | What it does | Example |
|---|---|---|
| `timezone` | Your time zone | `"America/Toronto"` |
| `weather` | The weather widget beside the clock. Look up your city's latitude and longitude on a map. `unit` is `C` or `F` | `{"city": "London", "lat": 51.51, "lon": -0.13, "unit": "C"}` |
| *(automatic)* | A badge beside the weather shows the days left on your provider subscription: green, amber in the last 7 days, red **Expired** once it lapses. Nothing to set | |
| `adult_pin` | Turns on the PIN-locked adult section. Leave it empty to hide adult content completely | `"1234"` |
| `vod_groups` | Organises the Movies & Series menu into sections of your provider's category IDs. The first section fills the Home screen | see `config.example.json` |

### Step 5: Turn on developer mode on the TV

1. **Settings → Device Preferences → About**, highlight **Build** and press
   **OK** seven times. You'll see "You are now a developer".
2. **Settings → Device Preferences → Developer options**: turn on **USB
   debugging** (and **Network debugging** if it's listed).
3. Note the TV's IP address: **Settings → Network & Internet** → your network
   (e.g. `192.168.1.35`).

**Tip:** in your router's settings, reserve this IP address for the TV (often
called *DHCP reservation*). The MAG finds the TV by its address, so it must not
change.

### Step 6: Build and install the TV app

1. Open Android Studio → **Open** → choose the `android-tv` folder. Wait for
   "Gradle sync" to finish.
2. Connect to the TV. In Android Studio's **Terminal** tab:

   ```
   adb connect TV_IP:5555
   ```

   Accept the **Allow USB debugging?** prompt on the TV (tick *Always allow*).
3. Pick the TV in the device list at the top and press **▶ Run**.

The build copies `web/` and your `config.json` into the app automatically.
The app, **TV**, opens on the TV and appears among your apps.

Command-line alternative (from the `android-tv` folder):

```
./gradlew installDebug          # Windows: gradlew.bat installDebug
```

### Step 7: Point the MAG at the TV

1. On a phone or the computer, open `http://TV_IP:8080/` in a browser. You
   should see the app's interface. If you do, the TV is serving the MAG.
2. On the MAG: **Settings → Servers → Portals**, set **Portal 1** to
   `http://TV_IP:8080/` and reboot the box.

You're done. The computer is no longer needed, and you can turn **USB
debugging** off on the TV again.

### Updating later

Edit `config.json` or the files in `web/`, then repeat **Step 6** (turn USB
debugging on first). The TV app updates in place and keeps your lists. Press
**Red** on the MAG to reload its portal.

---

## Other setups

**MAG box with a computer instead of an Android TV.** Do steps 1–4, then run
`python server.py` and leave it running. Set the MAG's Portal 1 to
`http://COMPUTER_IP:8080/`. The computer must stay on while the MAG is used.

**LG webOS TV.** See [tv/README.md](tv/README.md).

**Amazon Fire TV.** Do steps 1–4, then follow [fire-tv/README.md](fire-tv/README.md).
The Fire TV can also serve the MAG, as in Step 7.

**Try it without a provider.** Demo mode needs no `config.json`:

```
MOCK=1 python server.py         # Windows PowerShell: $env:MOCK=1; python server.py
```

Then open <http://localhost:8080/> in a desktop browser. Use the arrow keys,
Enter and Esc. The demo's adult PIN is `0000`.

## Using it

**Screens**

- **Home**: Continue watching, Most viewed channels, My List, then rows from your first `vod_groups`
  section. The top half describes the title under the cursor.
- **Movies & Series** and **Live TV**: categories on the left, titles or
  channels on the right. Coming back to a category puts the cursor where it was.
- **Search**: results appear as you type. Recent searches are listed on the left.
- **My List**: titles you saved, and everything in Continue watching.
- **A title's page**: play or resume, seasons and episodes (watched episodes are
  marked), add to My List.
- **Playback**: the next episode starts after a 10-second countdown.

**Remote keys**

| Button | Action |
|---|---|
| Arrows / OK | Move / open |
| Back | Back one screen; during playback, stop |
| CH+ / CH− | Page through long lists; next/previous channel while watching live TV |
| Next / Previous | During playback: next episode; start again, or the previous episode in the first 10 seconds. Live TV: next/previous channel |
| Fast forward / Rewind | During playback: 2 min. In the menus: page through lists |
| Play | Play the selected title now, from where you left it |
| Info | Open the title's page; during playback, show or hide the progress bar |
| Blue | Add to or remove from My List |
| Yellow | Remove from Continue watching or Most viewed channels |
| Green | During playback: audio and subtitles. On the Search tab (Android TV): voice search |
| Red | Reload the portal and refresh the cached lists |
| Mic / Search key (Android TV) | Voice search |

During playback: OK or Play pauses, ◄ ► skip 30 s, Rewind/Fast-forward 2 min,
▲ ▼ 5 min. Holding a key speeds up the skipping. The bar at the bottom of
every screen lists the keys that work there. In the audio and subtitles menu,
**Delay** shifts the subtitle timing.

**Voice search** works in the Android TV app (the MAG remote has no microphone).
Press the remote's mic or search key, or Green on the Search tab, and say a title.

**Adult content** appears only after you enter `adult_pin`, choose *Adult content (PIN)* in the
menu: adult categories (such as *RESTRICTED*, and any the provider marks as censored) appear, with a *FOR ADULTS* group in Live TV. It locks again after 2 hours, whenever
the app restarts or the MAG reloads, or when you choose *Lock adult content*.
Nothing you watch or search while it's unlocked is saved: no Continue watching,
resume points, watched marks or recent searches.

**Your lists** (My List, resume points, watched episodes, recent searches) are
kept by the server, so they survive MAG reboots: on the TV in the app's own
storage, with `server.py` in `state.json`.

## Troubleshooting

| Problem | Fix |
|---|---|
| "The provider is limiting logins" (older versions: "handshake returned no token" or HTTP 429) | The app waits and tries again by itself. If it keeps coming back, leave it alone for 5–10 minutes: retrying repeatedly makes it longer |
| Two TVs or sticks keep having to log in | The provider allows one login per MAC, and every device built from the same `config.json` uses the same one. Switching between them is fine; using them at the same time makes each log the other out |
| "Device conflict" / "device_id mismatch" | Copy all five IDs again (Step 3), including `sn`, `hw_version` and `hw_version_2` |
| The TV and the MAG keep logging each other out of the provider's own portal | The provider allows one login per box. Use this app on both (they share one login), not the provider's portal on one of them |
| The MAG shows a blank or error page | Open `http://TV_IP:8080/` in a browser. If it doesn't load, check that the TV is on and its IP hasn't changed, and open the TV app on it once |
| No weather beside the clock | Check `weather` in `config.json`, rebuild (Step 6) |
| Adult content doesn't appear | `adult_pin` must be set in `config.json`. Then choose *Adult content (PIN)* in the menu |

## Project layout

```
android-tv/          Android TV app (Java): UI in a WebView, portal client, MAG server on :8080
fire-tv/             Fire TV app: a separate copy of the Android TV app, adapted to the Fire TV remote
web/                 The interface (index.html, app.css, app.js), plain ES5, no build step
server.py            The same portal client and MAG server for a computer (Python 3.7+, no dependencies)
tv/                  LG webOS build; see tv/README.md
docs/screenshots/    Images used in this README (demo data)
config.example.json  Template for config.json
```

Never commit these (they're in `.gitignore`): `config.json` (your MAC and device
IDs), `state.json`, `capture.log`, and any built `.apk` or `.ipk`, which contain
your config.
