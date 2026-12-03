package com.fresh4k.androidtv;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * server.py weather(): the header's weather, from Open-Meteo (free, no signup).
 * config.json "weather": {"city": "London", "lat": 51.51, "lon": -0.13, "unit": "C"}.
 * No "weather" key = an empty reply, and the page shows no widget.
 */
final class Weather {
    private static final long TTL_MS = 10 * 60 * 1000;
    private final JSONObject conf;
    private JSONObject data;
    private long at;

    Weather(JSONObject conf) { this.conf = conf; }

    synchronized JSONObject get() throws Portal.PortalError {
        if (conf == null || !conf.has("lat") || !conf.has("lon")) return new JSONObject();
        if (data != null && System.currentTimeMillis() - at < TTL_MS) return data;
        boolean f = conf.optString("unit", "C").toUpperCase().startsWith("F");
        Map<String, String> q = new LinkedHashMap<>();
        q.put("latitude", String.valueOf(conf.optDouble("lat")));
        q.put("longitude", String.valueOf(conf.optDouble("lon")));
        q.put("timezone", "auto");
        q.put("forecast_days", "1");
        q.put("current", "temperature_2m,weather_code,is_day");
        q.put("daily", "temperature_2m_max,temperature_2m_min");
        q.put("temperature_unit", f ? "fahrenheit" : "celsius");
        try {
            Http.Reply r = Http.get("https://api.open-meteo.com/v1/forecast?" + Http.query(q), null, 10000);
            if (r.code != 200) throw new Portal.PortalError("weather: HTTP " + r.code);
            JSONObject js = new JSONObject(r.body);
            JSONObject cur = js.optJSONObject("current"), day = js.optJSONObject("daily");
            if (cur == null) throw new Portal.PortalError("weather: no current conditions");
            JSONObject out = new JSONObject();
            out.put("city", conf.optString("city", ""));
            out.put("unit", f ? "F" : "C");
            out.put("temp", Math.round(cur.optDouble("temperature_2m", 0)));
            out.put("code", cur.optInt("weather_code", 0));
            out.put("day", cur.optInt("is_day", 1));
            out.put("hi", first(day, "temperature_2m_max"));
            out.put("lo", first(day, "temperature_2m_min"));
            data = out;
            at = System.currentTimeMillis();
            return out;
        } catch (Portal.PortalError e) {
            throw e;
        } catch (Exception e) {
            throw new Portal.PortalError("weather: " + e.getMessage());
        }
    }

    private static Object first(JSONObject day, String key) {
        JSONArray a = day == null ? null : day.optJSONArray(key);
        if (a == null || a.isNull(0)) return JSONObject.NULL;
        return Math.round(a.optDouble(0));
    }
}
