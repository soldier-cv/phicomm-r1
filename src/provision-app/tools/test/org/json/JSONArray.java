package org.json;

import java.util.ArrayList;
import java.util.List;

/** 测试用最小 JSONArray：只实现升级链路用到的只读方法。 */
public final class JSONArray {

    private final List<Object> list;

    @SuppressWarnings("unchecked")
    public JSONArray(String text) {
        Object o = Json.parse(text);
        if (!(o instanceof List)) throw new IllegalArgumentException("not a JSON array");
        this.list = (List<Object>) o;
    }

    JSONArray(List<Object> list) {
        this.list = list;
    }

    public JSONArray() {
        this.list = new ArrayList<>();
    }

    public int length() {
        return list.size();
    }

    @SuppressWarnings("unchecked")
    public JSONObject optJSONObject(int index) {
        if (index < 0 || index >= list.size()) return null;
        Object v = list.get(index);
        return v instanceof java.util.Map ? new JSONObject((java.util.Map<String, Object>) v) : null;
    }

    public JSONObject getJSONObject(int index) {
        JSONObject o = optJSONObject(index);
        if (o == null) throw new IllegalArgumentException("not an object at " + index);
        return o;
    }
}
