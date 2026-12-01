package com.r1.brain;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * 语音通道（TTS / ASR）的多配置解析与选择。
 *
 * <p><b>为什么要有这一层：</b>以前 TTS/ASR 各只有一份端点参数，换一个网关就得把整组地址、
 * 密钥、模型重新填一遍，测完再换回来又要再填一次。现在配置里保存的是「配置列表」，
 * 每个配置有自己的地址与凭据，页面只需要选「自动」或某一个配置。
 *
 * <p><b>自动模式怎么选：</b>按列表顺序依次尝试，前一个失败（超时、HTTP 错误、不是音频）
 * 就换下一个，全部失败后由上层回落到原厂语音 / 原厂识别；最近一次成功的配置会被提到最前面
 * （只在内存里记，不落盘），避免每次都先撞一遍已知失效的地址。
 *
 * <p>存储格式（{@code Config.ttsProfiles} / {@code Config.asrProfiles}）：
 * <pre>
 * [{"id":"tts-1","name":"家里网关","url":"http://…/v1/audio/speech","key":"…","model":"grok-tts","voice":"default"}]
 * </pre>
 *
 * @author xudong.hua,deepseek
 * @since 2026-12-01
 */
public final class VoiceProfiles {

    /** 自动选择可用的配置。 */
    public static final String AUTO = "auto";
    /** 使用原厂语音 / 原厂识别。 */
    public static final String NATIVE = "native";

    /** 最近一次成功的配置 id（只存内存）：自动模式下提到最前，减少无效重试。 */
    private static volatile String lastGoodTtsId = "";
    private static volatile String lastGoodAsrId = "";

    private VoiceProfiles() {
    }

    /** 一个可用的 TTS 目标。 */
    public static final class TtsTarget {
        public final String id;
        public final String name;
        public final String url;
        public final String key;
        public final String model;
        public final String voice;

        TtsTarget(String id, String name, String url, String key, String model, String voice) {
            this.id = safe(id);
            this.name = safe(name);
            this.url = safe(url);
            this.key = safe(key);
            this.model = safe(model);
            this.voice = safe(voice);
        }

        /** 地址合法才可能成功，空配置只是草稿，不参与自动选择。 */
        public boolean usable() {
            return url.startsWith("http://") || url.startsWith("https://");
        }

        /** 给页面/日志用的展示名：没起名字就退回地址。 */
        public String label() {
            return name.isEmpty() ? url : name;
        }
    }

    /** 一个可用的 ASR 目标。 */
    public static final class AsrTarget {
        public final String id;
        public final String name;
        public final String url;
        public final String token;

        AsrTarget(String id, String name, String url, String token) {
            this.id = safe(id);
            this.name = safe(name);
            this.url = safe(url);
            this.token = safe(token);
        }

        /** 地址与令牌都齐了才算可用：网关没有令牌一律 401。 */
        public boolean usable() {
            return (url.startsWith("http://") || url.startsWith("https://")) && !token.isEmpty();
        }

        public String label() {
            return name.isEmpty() ? url : name;
        }
    }

    // ------------------------------------------------------------------ 解析

    private static String safe(String s) {
        return s == null ? "" : s.trim();
    }

    /** 页面上的掩码（********）不能写回配置。 */
    public static boolean masked(String s) {
        String v = safe(s);
        if (v.isEmpty()) return false;
        for (int i = 0; i < v.length(); i++) {
            char c = v.charAt(i);
            if (c != '*' && c != '•') return false;
        }
        return true;
    }

    public static JSONArray parse(String json) {
        if (json == null || json.trim().isEmpty()) return new JSONArray();
        try {
            return clean(new JSONArray(json), "voice");
        } catch (Throwable t) {
            return new JSONArray();
        }
    }

    /** 归一化：补 id、去掉多余字段、地址只保留 http(s)。 */
    private static JSONArray clean(JSONArray raw, String idPrefix) {
        JSONArray out = new JSONArray();
        if (raw == null) return out;
        java.util.HashSet<String> used = new java.util.HashSet<String>();
        for (int i = 0; i < raw.length(); i++) {
            JSONObject o = raw.optJSONObject(i);
            if (o == null) continue;
            try {
                String id = safe(o.optString("id", ""));
                if (id.isEmpty() || used.contains(id)) {
                    int n = i + 1;
                    while (used.contains(idPrefix + "-" + n)) n++;
                    id = idPrefix + "-" + n;
                }
                used.add(id);
                String url = safe(o.optString("url", ""));
                if (!url.isEmpty() && !isHttpUrl(url)) url = "";
                JSONObject n = new JSONObject();
                n.put("id", id);
                n.put("name", safe(o.optString("name", "")));
                n.put("url", url);
                n.put("key", safe(o.optString("key", "")));
                n.put("token", safe(o.optString("token", "")));
                n.put("model", safe(o.optString("model", "")));
                n.put("voice", safe(o.optString("voice", "")));
                out.put(n);
            } catch (Throwable ignored) {
            }
        }
        return out;
    }

    private static boolean isHttpUrl(String url) {
        return url.startsWith("http://") || url.startsWith("https://");
    }

    /** 页面读取/导出用的 JSON：默认不回密钥明文，只回 hasKey / hasToken。 */
    public static JSONArray toJsonArray(JSONArray arr, boolean forExport) {
        JSONArray out = new JSONArray();
        if (arr == null) return out;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            try {
                JSONObject n = new JSONObject();
                n.put("id", o.optString("id", ""));
                n.put("name", o.optString("name", ""));
                n.put("url", o.optString("url", ""));
                n.put("model", o.optString("model", ""));
                n.put("voice", o.optString("voice", ""));
                String key = safe(o.optString("key", ""));
                String token = safe(o.optString("token", ""));
                n.put("hasKey", !key.isEmpty());
                n.put("hasToken", !token.isEmpty());
                if (forExport) {
                    if (!key.isEmpty()) n.put("key", key);
                    if (!token.isEmpty()) n.put("token", token);
                }
                out.put(n);
            } catch (Throwable ignored) {
            }
        }
        return out;
    }

    /** 新提交的列表里没带密钥（页面掩码/留空）时，按 id 把旧密钥补回来。 */
    public static JSONArray mergeSecrets(JSONArray incoming, JSONArray stored) {
        JSONArray clean = clean(incoming, "voice");
        for (int i = 0; i < clean.length(); i++) {
            JSONObject o = clean.optJSONObject(i);
            if (o == null) continue;
            String id = o.optString("id", "");
            JSONObject old = find(stored, id);
            try {
                String key = o.optString("key", "");
                if ((key.isEmpty() || masked(key)) && old != null) o.put("key", old.optString("key", ""));
                String token = o.optString("token", "");
                if ((token.isEmpty() || masked(token)) && old != null) o.put("token", old.optString("token", ""));
            } catch (Throwable ignored) {
            }
        }
        return clean;
    }

    private static JSONObject find(JSONArray arr, String id) {
        if (arr == null || id == null || id.isEmpty()) return null;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o != null && id.equals(o.optString("id", ""))) return o;
        }
        return null;
    }

    /** 老版本只有一条端点参数：升级后迁移成列表里的第一条，配置不会凭空消失。 */
    public static JSONArray fromLegacyTts(Config c) {
        JSONArray a = new JSONArray();
        if (c == null || safe(c.ttsUrl).isEmpty()) return a;
        try {
            JSONObject o = new JSONObject();
            o.put("id", "tts-1");
            o.put("name", "默认配置");
            o.put("url", safe(c.ttsUrl));
            o.put("key", safe(c.ttsKey));
            o.put("model", safe(c.ttsModel));
            o.put("voice", safe(c.ttsVoice));
            a.put(o);
        } catch (Throwable ignored) {
        }
        return a;
    }

    public static JSONArray fromLegacyAsr(Config c) {
        JSONArray a = new JSONArray();
        if (c == null || safe(c.asrUrl).isEmpty()) return a;
        try {
            JSONObject o = new JSONObject();
            o.put("id", "asr-1");
            o.put("name", "默认网关");
            o.put("url", safe(c.asrUrl));
            o.put("token", safe(c.asrToken));
            a.put(o);
        } catch (Throwable ignored) {
        }
        return a;
    }

    /** active 归一化：只接受 auto / native / 已存在的配置 id。 */
    public static String normalizeActive(String active, JSONArray profiles) {
        String a = safe(active);
        if (NATIVE.equals(a)) return NATIVE;
        if (a.isEmpty() || AUTO.equals(a)) return AUTO;
        return find(profiles, a) == null ? AUTO : a;
    }

    // ------------------------------------------------------------------ 选择

    private static TtsTarget ttsOf(JSONObject o) {
        return new TtsTarget(o.optString("id", ""), o.optString("name", ""),
                o.optString("url", ""), o.optString("key", ""),
                o.optString("model", ""), o.optString("voice", ""));
    }

    private static AsrTarget asrOf(JSONObject o) {
        return new AsrTarget(o.optString("id", ""), o.optString("name", ""),
                o.optString("url", ""), o.optString("token", ""));
    }

    /** 从单个 JSON 对象（页面里还没保存的配置）解析 TTS 目标。 */
    public static TtsTarget ttsTarget(JSONObject o, JSONArray stored) {
        if (o == null) return null;
        JSONArray one = new JSONArray();
        one.put(o);
        JSONArray merged = mergeSecrets(one, stored);
        JSONObject n = merged.optJSONObject(0);
        return n == null ? null : ttsOf(n);
    }

    /** 从单个 JSON 对象（页面里还没保存的配置）解析 ASR 目标。 */
    public static AsrTarget asrTarget(JSONObject o, JSONArray stored) {
        if (o == null) return null;
        JSONArray one = new JSONArray();
        one.put(o);
        JSONArray merged = mergeSecrets(one, stored);
        JSONObject n = merged.optJSONObject(0);
        return n == null ? null : asrOf(n);
    }

    /** 当前「固定使用」的 TTS 配置；原厂或没有可用配置时返回 null。 */
    public static TtsTarget effectiveTts(Config c) {
        if (c == null || NATIVE.equals(normalizeActive(c.ttsActive, parse(c.ttsProfiles)))) return null;
        JSONArray arr = parse(c.ttsProfiles);
        JSONObject pinned = find(arr, c.ttsActive);
        if (pinned == null) pinned = arr.optJSONObject(0);
        if (pinned == null) return null;
        TtsTarget t = ttsOf(pinned);
        return t.url.isEmpty() ? null : t;
    }

    public static AsrTarget effectiveAsr(Config c) {
        if (c == null || NATIVE.equals(normalizeActive(c.asrActive, parse(c.asrProfiles)))) return null;
        JSONArray arr = parse(c.asrProfiles);
        JSONObject pinned = find(arr, c.asrActive);
        if (pinned == null) pinned = arr.optJSONObject(0);
        if (pinned == null) return null;
        AsrTarget t = asrOf(pinned);
        return t.url.isEmpty() ? null : t;
    }

    /** 播报时按顺序尝试的 TTS 目标；空列表表示走原厂语音。 */
    public static List<TtsTarget> ttsChain(Config c) {
        List<TtsTarget> out = new ArrayList<TtsTarget>();
        if (c == null) return out;
        String active = normalizeActive(c.ttsActive, parse(c.ttsProfiles));
        if (NATIVE.equals(active)) return out;
        JSONArray arr = parse(c.ttsProfiles);
        List<TtsTarget> all = new ArrayList<TtsTarget>();
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            TtsTarget t = ttsOf(o);
            if (t.usable()) all.add(t);
        }
        if (!AUTO.equals(active)) {
            // 指定了配置就只用它：失败交给上层回落原厂，不要偷偷换成别的服务商。
            for (TtsTarget t : all) {
                if (t.id.equals(active)) {
                    out.add(t);
                    return out;
                }
            }
        }
        for (TtsTarget t : all) {
            if (t.id.equals(lastGoodTtsId)) out.add(t);
        }
        for (TtsTarget t : all) {
            if (!t.id.equals(lastGoodTtsId)) out.add(t);
        }
        return out;
    }

    /** 识别时按顺序尝试的 ASR 目标；空列表表示没有可用的自建识别。 */
    public static List<AsrTarget> asrChain(Config c) {
        List<AsrTarget> out = new ArrayList<AsrTarget>();
        if (c == null) return out;
        String active = normalizeActive(c.asrActive, parse(c.asrProfiles));
        if (NATIVE.equals(active)) return out;
        JSONArray arr = parse(c.asrProfiles);
        List<AsrTarget> all = new ArrayList<AsrTarget>();
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            AsrTarget t = asrOf(o);
            if (t.usable()) all.add(t);
        }
        if (!AUTO.equals(active)) {
            for (AsrTarget t : all) {
                if (t.id.equals(active)) {
                    out.add(t);
                    return out;
                }
            }
        }
        for (AsrTarget t : all) {
            if (t.id.equals(lastGoodAsrId)) out.add(t);
        }
        for (AsrTarget t : all) {
            if (!t.id.equals(lastGoodAsrId)) out.add(t);
        }
        return out;
    }

    /** 记住这次成功的配置，下次自动模式先试它。 */
    public static void rememberTts(String id) {
        if (id != null && !id.isEmpty()) lastGoodTtsId = id;
    }

    public static void rememberAsr(String id) {
        if (id != null && !id.isEmpty()) lastGoodAsrId = id;
    }
}
