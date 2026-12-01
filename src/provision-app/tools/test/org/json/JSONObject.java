package org.json;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** 测试用最小 JSONObject：只实现升级链路用到的只读方法。 */
public final class JSONObject {

    private final Map<String, Object> map;

    @SuppressWarnings("unchecked")
    public JSONObject(String text) {
        Object o = Json.parse(text);
        if (!(o instanceof Map)) throw new IllegalArgumentException("not a JSON object");
        this.map = (Map<String, Object>) o;
    }

    JSONObject(Map<String, Object> map) {
        this.map = map;
    }

    public String optString(String key, String fallback) {
        Object v = map.get(key);
        if (v == null) return fallback;
        return String.valueOf(v);
    }

    public String optString(String key) {
        return optString(key, "");
    }

    @SuppressWarnings("unchecked")
    public JSONObject optJSONObject(String key) {
        Object v = map.get(key);
        return v instanceof Map ? new JSONObject((Map<String, Object>) v) : null;
    }

    @SuppressWarnings("unchecked")
    public JSONArray optJSONArray(String key) {
        Object v = map.get(key);
        return v instanceof List ? new JSONArray((List<Object>) v) : null;
    }

    public boolean optBoolean(String key, boolean fallback) {
        Object v = map.get(key);
        return v instanceof Boolean ? (Boolean) v : fallback;
    }

    public long optLong(String key, long fallback) {
        Object v = map.get(key);
        if (v instanceof Number) return ((Number) v).longValue();
        if (v instanceof String) {
            try {
                return Long.parseLong(((String) v).trim());
            } catch (NumberFormatException ignored) {
                return fallback;
            }
        }
        return fallback;
    }
}
