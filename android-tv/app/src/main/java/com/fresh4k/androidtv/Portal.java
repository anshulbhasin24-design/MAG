package com.fresh4k.androidtv;

import org.json.JSONArray;
import org.json.JSONObject;
import org.json.JSONTokener;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Port of tv/app/service/services.js (the LG TV's Node service), which is itself a port of
 * server.py's Stalker client. Same paths, same params, same JSON shapes for the page.
 *
 * Every method here is blocking and runs on a background thread (see MainActivity).
 */
final class Portal {

    static final class PortalError extends Exception {
        final long retryMs;                      // > 0: the portal is limiting logins; worth asking again then
        PortalError(String message) { this(message, 0); }
        PortalError(String message, long retryMs) { super(message); this.retryMs = retryMs; }
    }

    private static final String AUTH = "AUTH";
    private static final long VOD_TTL_MS = 24L * 3600 * 1000;
    private static final int CACHE_MAX = 300, SUB_CACHE_MAX = 40, VOD_LIST_PAGES_CACHED = 5;
    private static final Pattern ADULT_TITLE = Pattern.compile("adult|restrict|18\\+|xxx|porn", Pattern.CASE_INSENSITIVE);
    private static final Pattern PREDVD = Pattern.compile("PRE\\s*DVD", Pattern.CASE_INSENSITIVE);

    private final JSONObject cfg;
    private final String base, endpoint;
    private volatile String token;
    private boolean adultUnlocked;
    private long adultUnlockedAt;
    /** Restricted content locks itself again this long after the PIN was entered. */
    static final long ADULT_UNLOCK_MS = 2L * 3600 * 1000;

    // Caches, as in services.js. Everything is emptied every 24h or by the red button.
    private final LinkedHashMap<String, Object[]> vodCache = new LinkedHashMap<>();   // key -> {Long expires, Object data}
    private long cacheStarted = System.currentTimeMillis();
    private Map<String, Boolean> lockedCache, adultCache;
    final Subtitles subtitles;
    final WikiInfo wiki;
    final Weather weather;

    /** sessionFile keeps the login between app starts, so starting the app is not a new login. */
    Portal(JSONObject cfg, java.io.File sessionFile) {
        this.cfg = cfg;
        this.sessionFile = sessionFile;
        String portal = cfg.optString("portal", "http://fresh4k.cc");
        this.base = portal.replaceAll("/+$", "");
        this.endpoint = base + cfg.optString("api_path", "/stalker_portal/server/load.php");
        this.subtitles = new Subtitles(cfg.optString("user_agent", ""));
        this.wiki = new WikiInfo();
        this.weather = new Weather(cfg.optJSONObject("weather"));
        this.token = loadToken();
    }

    // ------------------------------------------------------------- transport
    /** One request to the portal. Mirrors server.py Stalker._request(). */
    private Object request(Map<String, String> params) throws PortalError {
        Map<String, String> p = new java.util.LinkedHashMap<>(params);
        p.put("JsHttpRequest", "1-xml");
        Map<String, String> headers = new HashMap<>();
        headers.put("User-Agent", cfg.optString("user_agent", ""));
        headers.put("X-User-Agent", "Model: " + cfg.optString("model", "") + "; Link: " + cfg.optString("link", ""));
        headers.put("Referer", base + "/stalker_portal/c/");
        headers.put("Accept", "*/*");
        headers.put("Cookie", "mac=" + enc(cfg.optString("mac", "")) + "; stb_lang=en; timezone="
            + enc(cfg.optString("timezone", "")));
        if (token != null) headers.put("Authorization", "Bearer " + token);
        Http.Reply reply;
        try {
            reply = Http.get(endpoint + "?" + Http.query(p), headers, 20000);
        } catch (IOException e) {
            throw new PortalError(String.valueOf(e.getMessage()));
        }
        if (reply.code != 200) throw new PortalError("portal HTTP " + reply.code);
        if (reply.body.contains("Authorization failed")) throw new PortalError(AUTH);
        Object data;
        try {
            data = new JSONTokener(reply.body).nextValue();
        } catch (org.json.JSONException e) {
            throw new PortalError("portal returned non-JSON");
        }
        if (data instanceof JSONObject && ((JSONObject) data).has("js")) return ((JSONObject) data).opt("js");
        return data;
    }

    private static String enc(String s) {
        try { return java.net.URLEncoder.encode(s, "UTF-8"); } catch (java.io.UnsupportedEncodingException e) { return s; }
    }

    // The portal rate-limits handshakes (HTTP 429, or a handshake with no token). The TV's UI and
    // the MAG share this client, so after a failed login wait before asking again, instead of
    // every request starting its own handshake and keeping the limit going. The wait doubles
    // while the portal keeps answering 429.
    private static final long LOGIN_RETRY_MS = 30000, LOGIN_RETRY_MAX_MS = 120000;
    private static final String LIMITED = "portal HTTP 429";
    private long loginFailedAt, loginWaitMs = LOGIN_RETRY_MS;
    private String loginError;
    private final java.io.File sessionFile;

    /** Whose login the saved one is: a changed config.json must not reuse it. */
    private String sessionKey() {
        return endpoint + "|" + cfg.optString("mac", "") + "|" + cfg.optString("device_id", "");
    }

    private String loadToken() {
        try (java.io.DataInputStream in = new java.io.DataInputStream(new java.io.FileInputStream(sessionFile))) {
            return sessionKey().equals(in.readUTF()) ? in.readUTF() : null;
        } catch (IOException e) {
            return null;                         // none saved yet: log in
        }
    }

    private void saveToken() {
        try (java.io.DataOutputStream out = new java.io.DataOutputStream(new java.io.FileOutputStream(sessionFile))) {
            out.writeUTF(sessionKey());
            out.writeUTF(token);
        } catch (IOException e) { /* the next start logs in */ }
    }

    private static String loginMessage(String error, long waitMs) {
        long s = waitMs / 1000 + 1;
        return LIMITED.equals(error) ? "The provider is limiting logins. Try again in " + s + " s"
            : error + " (retrying in " + s + " s)";
    }

    private synchronized void login() throws PortalError {
        long since = System.currentTimeMillis() - loginFailedAt;
        if (loginError != null && since >= 0 && since < loginWaitMs) {
            throw new PortalError(loginMessage(loginError, loginWaitMs - since),
                LIMITED.equals(loginError) ? loginWaitMs - since : 0);
        }
        try {
            loginOnce();
            saveToken();
            loginError = null;
            loginWaitMs = LOGIN_RETRY_MS;
        } catch (PortalError e) {
            token = null;                        // a half-done login must not be used
            boolean limited = LIMITED.equals(e.getMessage());
            loginWaitMs = limited && LIMITED.equals(loginError) ? Math.min(LOGIN_RETRY_MAX_MS, loginWaitMs * 2) : LOGIN_RETRY_MS;
            loginError = e.getMessage();
            loginFailedAt = System.currentTimeMillis();
            throw limited ? new PortalError(loginMessage(loginError, loginWaitMs - 1), loginWaitMs) : e;
        }
    }

    /** Handshake + get_profile, like server.py Stalker.login(). */
    private void loginOnce() throws PortalError {
        JSONObject po = session();
        Object st = po.opt("status");
        String status = st == null ? "0" : String.valueOf(st);
        if (!"0".equals(status)) throw new PortalError(refusedMessage(po));
    }

    /** Why get_profile said no, in words the TV can show. */
    static String refusedMessage(JSONObject po) {
        int[] end = expiry(po, null);
        long days = daysLeft(end);
        if (days != Long.MIN_VALUE && days <= 0) {
            return "Your IPTV subscription expired on " + isoDate(end) + ". Renew it with your provider.";
        }
        return "login refused, status " + po.opt("status") + ": " + po.optString("msg", "");
    }

    /** Handshake + get_profile; returns the profile without judging it. */
    private JSONObject session() throws PortalError {
        token = null;
        Object hs = request(map("type", "stb", "action", "handshake", "token", "", "prehash", "false"));
        String t = hs instanceof JSONObject ? ((JSONObject) hs).optString("token", "") : "";
        if (t.isEmpty()) {
            // Show what came back instead: there is no token in it, and it tells a refusal from a broken reply.
            String got = String.valueOf(hs);
            if ("[]".equals(got)) throw new PortalError(LIMITED);   // the other way it limits logins
            throw new PortalError("handshake returned no token: " + (got.length() > 200 ? got.substring(0, 200) : got));
        }
        token = t;
        return profile();
    }

    /** get_profile with the login we have. */
    private JSONObject profile() throws PortalError {
        Map<String, String> p = map("type", "stb", "action", "get_profile", "stb_type", cfg.optString("model", ""),
            "device_id", cfg.optString("device_id", ""), "device_id2", cfg.optString("device_id2", ""));
        for (String k : new String[] { "sn", "hw_version", "hw_version_2", "signature" }) {
            if (!cfg.optString(k, "").isEmpty()) p.put(k, cfg.optString(k, ""));
        }
        Object profile = request(p);
        lastProfile = profile instanceof JSONObject ? (JSONObject) profile : new JSONObject();
        lastProfileAt = System.currentTimeMillis();
        return lastProfile;
    }

    // ------------------------------------------------- subscription days left
    // server.py account(): the header's "N days left" badge, beside the weather. The portal
    // gives the end date in get_profile ("expire_billing_date": "2026-12-12 00:00:00") and in
    // account_info get_main_info ("end_date": "12.12.2026 (-1 days)"). Asked once an hour.
    private static final long ACCOUNT_TTL_MS = 3600L * 1000;
    private static final Pattern ISO_DATE = Pattern.compile("^(\\d{4})-(\\d{2})-(\\d{2})");
    private static final Pattern DOT_DATE = Pattern.compile("^(\\d{2})\\.(\\d{2})\\.(\\d{4})");
    private JSONObject account, lastProfile;
    private long accountAt, lastProfileAt;

    /** The subscription's last day as {year, month, day}, or null if the portal gave none. */
    static int[] expiry(JSONObject profile, JSONObject info) {
        String[] vals = {
            profile == null ? "" : profile.optString("expire_billing_date", ""),
            profile == null ? "" : profile.optString("end_date", ""),
            info == null ? "" : info.optString("end_date", "") };
        for (String v : vals) {
            if (v == null || "null".equals(v)) continue;
            Matcher m = ISO_DATE.matcher(v);
            if (m.find()) return new int[] { Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2)), Integer.parseInt(m.group(3)) };
            m = DOT_DATE.matcher(v);
            if (m.find()) return new int[] { Integer.parseInt(m.group(3)), Integer.parseInt(m.group(2)), Integer.parseInt(m.group(1)) };
        }
        return null;
    }

    /** Days from today to the end date (0 = ends today, so expired); MIN_VALUE if unknown. */
    static long daysLeft(int[] ymd) {
        if (ymd == null) return Long.MIN_VALUE;
        java.util.Calendar today = java.util.Calendar.getInstance();
        java.util.Calendar end = (java.util.Calendar) today.clone();
        end.clear();
        end.set(ymd[0], ymd[1] - 1, ymd[2]);
        java.util.Calendar t = (java.util.Calendar) today.clone();
        t.clear();
        t.set(today.get(java.util.Calendar.YEAR), today.get(java.util.Calendar.MONTH), today.get(java.util.Calendar.DAY_OF_MONTH));
        return Math.round((end.getTimeInMillis() - t.getTimeInMillis()) / 86400000.0);   // round: DST days are 23/25 h
    }

    static String isoDate(int[] ymd) {
        return ymd == null ? "" : String.format(java.util.Locale.US, "%04d-%02d-%02d", ymd[0], ymd[1], ymd[2]);
    }

    /** {expires: "YYYY-MM-DD", days: n, active: bool}; {} if the portal says nothing. Works when expired. */
    synchronized JSONObject account() throws PortalError {
        if (account != null && System.currentTimeMillis() - accountAt < ACCOUNT_TTL_MS) return account;
        // The last login's profile, if recent, so the badge adds no login of its own: the
        // portal rate-limits them. Otherwise log in now (the same session the catalog then uses).
        JSONObject po = lastProfile;
        if (po == null || System.currentTimeMillis() - lastProfileAt >= ACCOUNT_TTL_MS) {
            po = null;
            if (token != null) {                             // the login we have will do
                try { po = profile(); } catch (PortalError e) { if (!AUTH.equals(e.getMessage())) throw e; }
            }
            if (po == null) {
                long asked = System.currentTimeMillis();
                try {
                    login();
                } catch (PortalError e) {                    // refused, e.g. expired: its profile has the date
                    if (lastProfile == null || lastProfileAt < asked) throw e;
                }
                po = lastProfile;
            }
        }
        Object st = po.opt("status");
        boolean active = st == null || "0".equals(String.valueOf(st));
        if (!active && token != null) {
            token = null;
            loginError = refusedMessage(po);                 // login() waits LOGIN_RETRY_MS before asking again
            loginFailedAt = System.currentTimeMillis();
            loginWaitMs = LOGIN_RETRY_MS;
        }
        JSONObject info = null;
        if (expiry(po, null) == null && token != null) {     // older portals: date only in get_main_info
            try {
                Object js = request(map("type", "account_info", "action", "get_main_info"));
                if (js instanceof JSONObject) info = (JSONObject) js;
            } catch (PortalError e) { /* no date then */ }
        }
        int[] end = expiry(po, info);
        JSONObject out = Json.obj();
        if (end != null) {
            Json.put(out, "expires", isoDate(end));
            Json.put(out, "days", daysLeft(end));
            Json.put(out, "active", active);
        } else if (!active) {
            Json.put(out, "active", false);
        }
        account = out;
        accountAt = System.currentTimeMillis();
        return out;
    }

    /** Logged-in call: log in on first use, and once more if the token expired. */
    private Object call(Map<String, String> params) throws PortalError {
        String used;
        synchronized (this) {                    // one login for requests that arrive together
            if (token == null) login();
            used = token;
        }
        try {
            return request(params);
        } catch (PortalError e) {
            if (!AUTH.equals(e.getMessage())) throw e;
            synchronized (this) { if (token == null || token.equals(used)) login(); }   // unless another request just did
            return request(params);
        }
    }

    // --------------------------------------------------------------- helpers
    static Map<String, String> map(String... kv) {
        Map<String, String> m = new LinkedHashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) m.put(kv[i], kv[i + 1]);
        return m;
    }

    /** server.py clean_cmd(): drop the "ffmpeg " style prefix. */
    static String cleanCmd(String cmd) {
        return String.valueOf(cmd == null ? "" : cmd).trim().replaceFirst("^(ffmpeg|ffrt\\d?|auto)\\s+", "");
    }

    String absUrl(String uri) {
        if (!Json.truthy(uri)) return "";
        if (uri.startsWith("http")) return uri;
        return base + (uri.startsWith("/") ? "" : "/") + uri;
    }

    /** server.py logo_url(): a bare logo file name lives in /stalker_portal/misc/logos/320/. */
    String logoUrl(String uri) {
        if (Json.truthy(uri) && uri.indexOf('/') < 0) return base + "/stalker_portal/misc/logos/320/" + uri;
        return absUrl(uri);
    }

    /** server.py _vod_item(): the shape app.js expects. */
    JSONObject vodItem(JSONObject x) {
        String name = Json.str(x, "name");
        if (name.isEmpty()) name = Json.str(x, "o_name");
        JSONObject o = Json.obj();
        Json.put(o, "id", Json.raw(x, "id"));
        Json.put(o, "category_id", Json.str(x, "category_id"));
        Json.put(o, "warn", PREDVD.matcher(name).find() ? "PREDVD" : "");
        Json.put(o, "name", name);
        Json.put(o, "year", Json.str(x, "year"));
        String rating = Json.str(x, "rating_imdb");
        if (rating.isEmpty()) rating = Json.str(x, "rating_kinopoisk");
        Json.put(o, "rating", rating);
        Json.put(o, "genres", Json.str(x, "genres_str"));
        Json.put(o, "director", Json.str(x, "director"));
        Json.put(o, "actors", Json.str(x, "actors"));
        Json.put(o, "time", Json.str(x, "time"));
        Json.put(o, "description", Json.str(x, "description"));
        Json.put(o, "poster", absUrl(Json.str(x, "screenshot_uri")));
        Json.put(o, "cmd", Json.str(x, "cmd"));
        Object isSeries = x.opt("is_series");
        Json.put(o, "is_series", (isSeries == null ? "0" : String.valueOf(isSeries)).equals("1"));
        Json.put(o, "is_season", Json.truthy(x.opt("is_season")));
        Json.put(o, "is_episode", Json.truthy(x.opt("is_episode")));
        Json.put(o, "is_file", Json.truthy(x.opt("is_file")));
        Json.put(o, "series_number", Json.str(x, "series_number"));
        JSONArray series = x.optJSONArray("series");
        Json.put(o, "series", series != null ? series : Json.arr());
        return o;
    }

    /** server.py _page(): one page of results, with a mapper per item. */
    JSONObject pageOf(Object js, boolean rawMap, String kind) {
        JSONObject j = js instanceof JSONObject ? (JSONObject) js : new JSONObject();
        JSONArray data = j.optJSONArray("data");
        JSONArray items = Json.arr();
        if (data != null) {
            for (int i = 0; i < data.length(); i++) {
                JSONObject x = data.optJSONObject(i);
                if (x == null) continue;
                items.put(kind == null ? vodItem(x) : mapLiveChannel(x));
            }
        }
        JSONObject out = Json.obj();
        Json.put(out, "total", Json.intOr(j.opt("total_items"), 0));
        Json.put(out, "per_page", Json.intOr(j.opt("max_page_items"), 14));
        Json.put(out, "items", items);
        return out;
    }

    // herotv now and then answers a channel page with every name blank: keep the last name
    // seen for each channel and use it then.
    private final Map<String, String> liveNames = new java.util.concurrent.ConcurrentHashMap<>();

    private JSONObject mapLiveChannel(JSONObject x) {
        JSONObject o = Json.obj();
        String id = Json.raw(x, "id"), number = Json.str(x, "number"), name = Json.str(x, "name").trim();
        if (!name.isEmpty()) liveNames.put(id, name);
        else name = liveNames.containsKey(id) ? liveNames.get(id) : (number.isEmpty() ? "Channel" : "Channel " + number);
        Json.put(o, "id", id);
        Json.put(o, "number", number);
        Json.put(o, "name", name);
        Json.put(o, "logo", logoUrl(Json.str(x, "logo")));
        Json.put(o, "cmd", Json.str(x, "cmd"));
        return o;
    }

    // ---------------------------------------------------------------- caches
    private void expireIfDue() {
        if (System.currentTimeMillis() - cacheStarted >= VOD_TTL_MS) resetVodCache();
    }

    private synchronized Object cacheGet(String key) {
        Object[] hit = vodCache.get(key);
        if (hit != null && (Long) hit[0] > System.currentTimeMillis()) return hit[1];
        return null;
    }

    private synchronized void cachePut(String key, Object data) {
        if (vodCache.size() >= CACHE_MAX) {                  // full: drop what has expired first
            long now = System.currentTimeMillis();
            java.util.Iterator<Object[]> it = vodCache.values().iterator();
            while (it.hasNext()) if ((Long) it.next()[0] <= now) it.remove();
        }
        vodCache.remove(key);
        vodCache.put(key, new Object[] { System.currentTimeMillis() + VOD_TTL_MS, data });
        while (vodCache.size() > CACHE_MAX) {
            String first = vodCache.keySet().iterator().next();
            vodCache.remove(first);
        }
    }

    private static String vodKey(Map<String, String> params) {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> e : new TreeMap<>(params).entrySet()) {
            if (sb.length() > 0) sb.append('&');
            sb.append(e.getKey()).append('=').append(e.getValue());
        }
        return sb.toString();
    }

    private Object callVod(Map<String, String> params) throws PortalError {
        expireIfDue();
        String key = vodKey(params);
        Object hit = cacheGet(key);
        if (hit != null) return hit;
        Object js = call(params);
        cachePut(key, js);
        return js;
    }

    /** Empties every cache: catalog, lock and adult lists, and subtitles. */
    synchronized void resetVodCache() {
        vodCache.clear();
        subtitles.clear();
        lockedCache = null;
        adultCache = null;
        cacheStarted = System.currentTimeMillis();
    }

    JSONObject clearCache() {
        resetVodCache();
        return Json.put(Json.obj(), "ok", true);
    }

    // --------------------------------------------------------------- adult
    private synchronized boolean lockActive() {
        Object v = cfg.opt("adult_lock");
        boolean enabled = !Boolean.FALSE.equals(v);
        return enabled && !unlockedNow();
    }

    /** Whether the PIN is in force; locks again once ADULT_UNLOCK_MS has passed. */
    private synchronized boolean unlockedNow() {
        if (adultUnlocked && System.currentTimeMillis() - adultUnlockedAt >= ADULT_UNLOCK_MS) setAdult(false);
        return adultUnlocked;
    }

    /** A category or genre to lock: its title says so, or the portal flags it "censored". */
    private static boolean isAdult(JSONObject c) {
        String censored = Json.str(c, "censored");
        return ADULT_TITLE.matcher(Json.str(c, "title")).find() || "1".equals(censored) || "true".equals(censored);
    }

    /** Menu row to unlock or lock adult content; null unless adult_pin is set. */
    private JSONObject adultRow() {
        if (!Json.truthy(cfg.opt("adult_pin"))) return null;
        synchronized (this) {
            if (unlockedNow()) return Json.put(Json.put(Json.put(Json.obj(), "id", "adult-lock"), "title", "Lock adult content"), "adult", "lock");
        }
        return Json.put(Json.put(Json.put(Json.obj(), "id", "adult-unlock"), "title", "Adult content (PIN)"), "adult", "unlock");
    }

    private Map<String, Boolean> lockedFrom(JSONArray categories) {
        Map<String, Boolean> set = new HashMap<>();
        JSONArray extra = cfg.optJSONArray("locked_categories");
        if (extra != null) for (int i = 0; i < extra.length(); i++) set.put(String.valueOf(extra.opt(i)), true);
        if (categories != null) {
            for (int i = 0; i < categories.length(); i++) {
                JSONObject c = categories.optJSONObject(i);
                if (c == null) continue;
                if (isAdult(c)) set.put(Json.raw(c, "id"), true);
            }
        }
        return set;
    }

    private Map<String, Boolean> lockedSet() throws PortalError {
        if (!lockActive()) return new HashMap<>();
        synchronized (this) { if (lockedCache != null) return lockedCache; }
        Object js = callVod(map("type", "vod", "action", "get_categories"));
        Map<String, Boolean> set = lockedFrom(js instanceof JSONArray ? (JSONArray) js : null);
        synchronized (this) { lockedCache = set; }
        return set;
    }

    private Map<String, Boolean> adultIds() throws PortalError {
        if (Boolean.FALSE.equals(cfg.opt("adult_lock"))) return new HashMap<>();
        synchronized (this) { if (adultCache != null) return adultCache; }
        Object js = callVod(map("type", "vod", "action", "get_categories"));
        Map<String, Boolean> set = lockedFrom(js instanceof JSONArray ? (JSONArray) js : null);
        synchronized (this) { adultCache = set; }
        return set;
    }

    private synchronized void setAdult(boolean unlocked) {
        adultUnlocked = unlocked;
        adultUnlockedAt = unlocked ? System.currentTimeMillis() : 0;
        lockedCache = null;
    }

    // ------------------------------------------------------------------ VOD
    /**
     * server.py lang_rank(): a category's or group's place in config "language_order" (English,
     * then Hindi, by default), or after them all. Mirrored in tv/app/service/services.js.
     */
    private static final String[][] LANGUAGE_ORDER = { { "ENGLISH", "HOLLYWOOD" }, { "HINDI", "BOLLYWOOD" } };

    int langRank(String title) {
        String prefix = (title == null ? "" : title).split("\\|", -1)[0].trim().toUpperCase();
        JSONArray order = cfg.optJSONArray("language_order");
        int n = order != null ? order.length() : LANGUAGE_ORDER.length;
        for (int i = 0; i < n; i++) {
            JSONArray names = order != null ? order.optJSONArray(i) : null;
            int m = order != null ? (names == null ? 0 : names.length()) : LANGUAGE_ORDER[i].length;
            for (int j = 0; j < m; j++) {
                String name = order != null ? names.optString(j, "") : LANGUAGE_ORDER[i][j];
                if (prefix.equals(name.trim().toUpperCase())) return i;
            }
        }
        return n;
    }

    private JSONArray vodCategoryList() throws PortalError {
        Object js = callVod(map("type", "vod", "action", "get_categories"));
        JSONArray cats = js instanceof JSONArray ? (JSONArray) js : new JSONArray();
        Map<String, Boolean> locked = lockActive() ? lockedFrom(cats) : new HashMap<>();
        synchronized (this) { lockedCache = locked; }
        Map<String, JSONObject> byId = new HashMap<>();
        JSONArray list = Json.arr();
        for (int i = 0; i < cats.length(); i++) {
            JSONObject c = cats.optJSONObject(i);
            if (c == null) continue;
            String id = Json.raw(c, "id");
            if ("*".equals(id) || Boolean.TRUE.equals(locked.get(id))) continue;
            JSONObject item = Json.put(Json.put(Json.obj(), "id", id), "title", c.optString("title", ""));
            list.put(item);
            byId.put(id, item);
        }
        // server.py vod_categories(): group under section headers, in config order.
        JSONArray groups = cfg.optJSONArray("vod_groups");
        if (groups != null && groups.length() > 0) {
            JSONArray out = Json.arr();
            for (int g = 0; g < groups.length(); g++) {
                JSONObject grp = groups.optJSONObject(g);
                if (grp == null) continue;
                JSONArray ids = grp.optJSONArray("ids");
                JSONArray members = Json.arr();
                if (ids != null) for (int i = 0; i < ids.length(); i++) {
                    JSONObject m = byId.get(String.valueOf(ids.opt(i)));
                    if (m != null) members.put(m);
                }
                if (members.length() == 0) continue;
                out.put(Json.put(Json.obj(), "header", grp.optString("title", "")));
                for (int i = 0; i < members.length(); i++) out.put(members.opt(i));
            }
            return out;
        }
        JSONArray wanted = cfg.optJSONArray("vod_categories");
        if (wanted != null && wanted.length() > 0) {
            JSONArray out = Json.arr();
            for (int i = 0; i < wanted.length(); i++) {
                JSONObject m = byId.get(String.valueOf(wanted.opt(i)));
                if (m != null) out.put(m);
            }
            return out;
        }
        List<JSONObject> sorted = new ArrayList<>();
        for (int i = 0; i < list.length(); i++) sorted.add(list.optJSONObject(i));
        // Stable sort: English and Hindi first, the provider's order within each.
        Collections.sort(sorted, (a, b) -> langRank(a.optString("title", "")) - langRank(b.optString("title", "")));
        JSONArray out = Json.arr();
        for (JSONObject c : sorted) out.put(c);
        return out;
    }

    JSONArray vodCategories() throws PortalError {
        JSONArray list = vodCategoryList();
        JSONObject row = adultRow();
        if (row != null) {                       // ids: app.js clears titles saved before their category was locked
            JSONArray ids = Json.arr();
            for (String id : adultIds().keySet()) ids.put(id);
            list.put(Json.put(row, "ids", ids));
        }
        return list;
    }

    JSONObject vodList(String category, int page, String search) throws PortalError {
        Map<String, String> p = map("type", "vod", "action", "get_ordered_list",
            "category", category == null || category.isEmpty() ? "*" : category, "genre", "*",
            "p", String.valueOf(page <= 0 ? 1 : page), "sortby", "added", "fav", "0");
        if (search != null && !search.isEmpty()) p.put("search", search);
        // Only the first pages are cached; deeper pages always go to the portal.
        Object js = page > VOD_LIST_PAGES_CACHED ? call(p) : callVod(p);
        JSONObject res = pageOf(js, false, null);
        Map<String, Boolean> locked = lockedSet();
        Map<String, Boolean> adult = adultIds();
        JSONArray kept = Json.arr();
        JSONArray items = res.optJSONArray("items");
        if (items == null) items = Json.arr();
        for (int i = 0; i < items.length(); i++) {
            JSONObject x = items.optJSONObject(i);
            if (x == null) continue;
            String cat = x.optString("category_id", "");
            if (Boolean.TRUE.equals(locked.get(cat))) continue;
            Json.put(x, "adult", Boolean.TRUE.equals(adult.get(cat)));
            kept.put(x);
        }
        Json.put(res, "items", kept);
        return res;
    }

    /** server.py vod_children(): seasons, episodes or files. Returns every page. */
    JSONObject vodChildren(String movieId, String seasonId, String episodeId) throws PortalError {
        JSONArray items = Json.arr();
        int page = 1, total = 1;
        while (true) {
            if (items.length() >= total || page > 20) return childrenResult(items);
            Map<String, String> p = map("type", "vod", "action", "get_ordered_list", "category", "*",
                "movie_id", movieId, "season_id", seasonId == null || seasonId.isEmpty() ? "0" : seasonId,
                "episode_id", episodeId == null || episodeId.isEmpty() ? "0" : episodeId,
                "fav", "0", "sortby", "added", "hd", "0", "not_ended", "0", "p", String.valueOf(page));
            JSONObject res = pageOf(callVod(p), false, null);
            JSONArray got = res.optJSONArray("items");
            if (got == null || got.length() == 0) return childrenResult(items);
            for (int i = 0; i < got.length(); i++) items.put(got.opt(i));
            total = res.optInt("total", 0);
            page++;
        }
    }

    private static JSONObject childrenResult(JSONArray items) {
        JSONObject o = Json.obj();
        Json.put(o, "total", items.length());
        Json.put(o, "per_page", items.length());
        Json.put(o, "items", items);
        return o;
    }

    /** server.py vod_play(): title -> playable file -> stream link. */
    JSONObject vodPlay(String movieId, String seasonId, String episodeId, String series) throws PortalError {
        JSONArray items = vodChildren(movieId, seasonId, episodeId).optJSONArray("items");
        if (items == null) items = Json.arr();
        String fileId = null;
        for (int i = 0; i < items.length() && fileId == null; i++) {
            JSONObject f = items.optJSONObject(i);
            if (f != null && Json.truthy(f.opt("is_file"))) fileId = f.optString("id", null);
        }
        if (fileId == null) throw new PortalError("no playable file for this title");
        Object link = call(map("type", "vod", "action", "create_link", "cmd", "/media/file_" + fileId + ".mpg",
            "series", series == null ? "" : series, "forced_storage", "", "disable_ad", "0", "download", "0",
            "force_ch_link_check", "0"));
        String raw = link instanceof JSONObject ? Json.str((JSONObject) link, "cmd") : "";
        String url = cleanCmd(raw);
        if (url.isEmpty()) throw new PortalError("portal returned no stream URL");
        return Json.put(Json.put(Json.obj(), "url", url), "cmd", raw);
    }

    JSONObject adultUnlock(String pin) throws PortalError {
        String want = Json.str(cfg, "adult_pin");
        if (want.isEmpty()) throw new PortalError("no adult PIN set in config.json");
        if (!String.valueOf(pin).equals(want)) throw new PortalError("wrong PIN");
        setAdult(true);
        return Json.put(Json.obj(), "ok", true);
    }

    JSONObject adultLock() {
        setAdult(false);
        return Json.put(Json.obj(), "ok", true);
    }

    JSONObject vodRelease(String url) {
        try {
            call(map("type", "vod", "action", "del_link", "item", url == null ? "" : url));
        } catch (PortalError e) {
            // The stream slot is freed on the portal when it can be; the app goes on either way.
        }
        return Json.put(Json.obj(), "ok", true);
    }

    // ------------------------------------------------------------- Live TV
    JSONArray liveGenres(String group) throws PortalError {
        Object js = call(map("type", "itv", "action", "get_genres"));
        JSONArray genres = js instanceof JSONArray ? (JSONArray) js : new JSONArray();
        List<JSONObject> list = new ArrayList<>();
        List<JSONObject> adult = new ArrayList<>();      // unlocked: listed on their own, not inside a group
        for (int i = 0; i < genres.length(); i++) {
            JSONObject g = genres.optJSONObject(i);
            if (g == null) continue;
            String title = Json.str(g, "title");
            if (isAdult(g)) {
                if (lockActive()) continue;
                String[] parts = title.split("\\|");
                adult.add(Json.put(Json.put(Json.obj(), "id", Json.raw(g, "id")), "title", parts[parts.length - 1].trim()));
                continue;
            }
            list.add(Json.put(Json.put(Json.obj(), "id", Json.raw(g, "id")), "title", g.optString("title", "")));
        }
        GroupedLive grouped = groupLive(list);
        if (group == null || group.isEmpty()) {
            JSONArray top = grouped.top;
            for (JSONObject g : adult) top.put(g);
            JSONObject row = adultRow();
            if (row != null) top.put(row);
            return top;
        }
        JSONArray out = Json.arr();
        out.put(Json.put(Json.put(Json.put(Json.obj(), "id", "back"), "title", "< All groups"), "back", true));
        JSONArray subs = grouped.subs.get(group);
        if (subs != null) for (int i = 0; i < subs.length(); i++) out.put(subs.opt(i));
        return out;
    }

    /** Live TV: these come first, in this order, in the list of groups and inside each group. */
    private static final Pattern[] LIVE_FIRST = { word("HINDI"), word("ENGLISH"), word("NEWS"), word("SPORTS?"), word("CRICKET") };

    private static Pattern word(String w) { return Pattern.compile("\\b" + w + "\\b", Pattern.CASE_INSENSITIVE); }

    private static int liveRank(String title) {
        for (int i = 0; i < LIVE_FIRST.length; i++) if (LIVE_FIRST[i].matcher(title == null ? "" : title).find()) return i;
        return LIVE_FIRST.length;
    }

    private static final class GroupedLive {
        final JSONArray top;
        final Map<String, JSONArray> subs;
        GroupedLive(JSONArray top, Map<String, JSONArray> subs) { this.top = top; this.subs = subs; }
    }

    /**
     * Same rule as server.py group_live(): All, then one row per group (from the first '|'
     * part). A group with one genre goes under OTHER, or gets its own row if it is in LIVE_FIRST.
     */
    private GroupedLive groupLive(List<JSONObject> genres) {
        JSONArray top = Json.arr();
        Map<String, List<Object[]>> groups = new LinkedHashMap<>();
        List<JSONObject> others = new ArrayList<>(), rows = new ArrayList<>();
        Map<String, JSONArray> subs = new HashMap<>();
        for (JSONObject g : genres) {
            if ("*".equals(g.optString("id"))) { top.put(g); continue; }
            String[] parts = g.optString("title", "").split("\\|", -1);
            String key = parts[0].trim().toUpperCase();
            if (key.isEmpty()) key = "OTHER";
            List<Object[]> bucket = groups.get(key);
            if (bucket == null) { bucket = new ArrayList<>(); groups.put(key, bucket); }
            bucket.add(new Object[] { g, parts });
        }
        List<String> sortedKeys = new ArrayList<>(groups.keySet());
        Collections.sort(sortedKeys);                                  // by name...
        Collections.sort(sortedKeys, (a, b) -> langRank(a) - langRank(b));   // ...after the languages (LIVE_FIRST go above these at the end)
        for (String key : sortedKeys) {
            List<Object[]> items = groups.get(key);
            if (items.size() >= 2) {
                JSONArray arr = Json.arr();
                for (Object[] it : items) {
                    JSONObject g = (JSONObject) it[0];
                    String[] parts = (String[]) it[1];
                    StringBuilder rest = new StringBuilder();
                    for (int i = 1; i < parts.length; i++) {
                        if (i > 1) rest.append(" | ");
                        rest.append(parts[i].trim());
                    }
                    String title = rest.toString().trim();
                    arr.put(Json.put(Json.put(Json.obj(), "id", g.optString("id")), "title", title.isEmpty() ? key : title));
                }
                subs.put(key, arr);
            } else {
                for (Object[] it : items) {
                    JSONObject g = (JSONObject) it[0];
                    (liveRank(g.optString("title", "")) < LIVE_FIRST.length ? rows : others).add(g);
                }
            }
        }
        if (!others.isEmpty()) {
            JSONArray arr = subs.containsKey("OTHER") ? subs.get("OTHER") : Json.arr();
            for (JSONObject g : others) arr.put(g);
            subs.put("OTHER", arr);
        }
        for (JSONArray arr : subs.values()) sortByTitle(arr);
        List<String> keys = new ArrayList<>(sortedKeys);
        keys.add("OTHER");
        for (String key : keys) {
            JSONArray arr = subs.get(key);
            if (arr == null) continue;
            boolean present = false;
            for (JSONObject r : rows) if (key.equals(r.optString("group", null))) present = true;
            if (!present) {
                JSONObject row = Json.obj();
                Json.put(row, "id", "grp:" + key);
                Json.put(row, "title", key + " (" + arr.length() + ")  >");
                Json.put(row, "group", key);
                rows.add(row);
            }
        }
        Collections.sort(rows, (a, b) -> rowRank(a) - rowRank(b));
        for (JSONObject r : rows) top.put(r);
        return new GroupedLive(top, subs);
    }

    private static int rowRank(JSONObject row) {      // on a tie, groups go before single genres
        return row.has("group") ? 2 * liveRank(row.optString("group", "")) : 2 * liveRank(row.optString("title", "")) + 1;
    }

    private static void sortByTitle(JSONArray arr) {
        List<JSONObject> list = new ArrayList<>();
        for (int i = 0; i < arr.length(); i++) list.add(arr.optJSONObject(i));
        Collections.sort(list, (a, b) -> {
            String x = a.optString("title", "").toUpperCase(), y = b.optString("title", "").toUpperCase();
            int d = liveRank(x) - liveRank(y);
            return d != 0 ? d : x.compareTo(y);
        });
        while (arr.length() > 0) arr.remove(arr.length() - 1);
        for (JSONObject o : list) arr.put(o);
    }

    JSONObject liveChannels(String genre, int page) throws PortalError {
        Map<String, String> p = map("type", "itv", "action", "get_ordered_list", "genre", genre == null || genre.isEmpty() ? "*" : genre,
            "p", String.valueOf(page <= 0 ? 1 : page), "sortby", "number", "fav", "0");
        JSONObject out = pageOf(call(p), false, "live");
        JSONArray items = out.optJSONArray("items");
        // herotv now and then answers with an empty page: ask once more.
        if (items == null || items.length() == 0) out = pageOf(call(p), false, "live");
        return out;
    }

    /** server.py live_link(): channel -> stream URL. */
    JSONObject liveLink(String cmd) throws PortalError {
        Object js = call(map("type", "itv", "action", "create_link", "cmd", cmd == null ? "" : cmd,
            "forced_storage", "undefined", "disable_ad", "0"));
        String raw = js instanceof JSONObject ? Json.str((JSONObject) js, "cmd") : "";
        String url = cleanCmd(raw);
        if (url.isEmpty()) throw new PortalError("channel has no stream URL");
        return Json.put(Json.put(Json.obj(), "url", url), "cmd", raw);
    }

    // ----------------------------------------------------------- dispatcher
    /**
     * route() for the TV's own page: when the portal is limiting logins, waits and asks once more
     * instead of failing. The provider allows one login per MAC, so switching between two devices
     * with the same MAC means a new login, which it may refuse for a few seconds.
     */
    Object routeWaiting(String path, JSONObject q) throws PortalError {
        try {
            return route(path, q);
        } catch (PortalError e) {
            if (e.retryMs <= 0 || e.retryMs > LOGIN_RETRY_MS) throw e;
            try { Thread.sleep(e.retryMs + 200); } catch (InterruptedException i) { throw e; }
            return route(path, q);
        }
    }

    /** Routes the page's /api/... paths. Returns a JSON value or throws PortalError. */
    Object route(String path, JSONObject q) throws PortalError {
        if (q == null) q = new JSONObject();
        switch (path == null ? "" : path) {
            case "/api/vod/categories": return vodCategories();
            case "/api/vod/list":
                return vodList(str(q, "category", "*"), Json.intOr(q.opt("page"), 1), str(q, "search", ""));
            case "/api/vod/children":
                return vodChildren(str(q, "movie_id", ""), str(q, "season_id", "0"), str(q, "episode_id", "0"));
            case "/api/vod/play":
                return vodPlay(str(q, "movie_id", ""), str(q, "season_id", "0"), str(q, "episode_id", "0"), str(q, "series", ""));
            case "/api/vod/subs": return subtitles.subs(str(q, "url", ""));
            case "/api/vod/subtitle":
                return subtitles.subtitle(str(q, "url", ""), str(q, "track", ""), parseShift(q.opt("shift")));
            case "/api/adult/unlock": return adultUnlock(str(q, "pin", ""));
            case "/api/adult/lock": return adultLock();
            case "/api/cache/clear": return clearCache();
            case "/api/vod/info":
                return vodInfo(str(q, "name", ""), str(q, "year", ""));
            case "/api/vod/release": return vodRelease(str(q, "url", ""));
            case "/api/live/genres":
                return liveGenres(q.has("group") ? str(q, "group", "") : null);
            case "/api/live/channels":
                return liveChannels(str(q, "genre", "*"), Json.intOr(q.opt("page"), 1));
            case "/api/live/link": return liveLink(str(q, "cmd", ""));
            case "/api/weather": return weather.get();
            case "/api/account": return account();
            default: throw new PortalError("unknown path: " + path);
        }
    }

    private static String str(JSONObject q, String k, String fallback) {
        Object v = q.opt(k);
        return Json.truthy(v) ? String.valueOf(v) : fallback;
    }

    private static double parseShift(Object v) {
        try { return v == null ? 0 : Double.parseDouble(String.valueOf(v)); } catch (NumberFormatException e) { return 0; }
    }

    /** server.py vod_info(): wiki details for the fields the portal left empty. Never fails. */
    JSONObject vodInfo(String name, String year) {
        expireIfDue();
        String key = "info|" + WikiInfo.cleanTitle(name) + "|" + (year == null ? "" : year);
        Object hit = cacheGet(key);
        if (hit != null) return (JSONObject) hit;
        try {
            JSONObject info = wiki.lookup(name, year);
            cachePut(key, info);
            return info;
        } catch (Exception e) {
            return Json.obj();      // not cached: tried again next time
        }
    }
}
