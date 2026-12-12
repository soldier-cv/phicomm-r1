package com.r1.brain;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 智脑业务核心：接收文本指令 → 先交给本地意图路由 {@link IntentRouter}
 * （播报打断、闹钟、播控、点歌、场景、报时天气、运维、音量、Home Assistant 开关）
 * → 未命中再路由至大模型 Chat Completions 接口。
 *
 * <p>同一时刻只处理一条指令：语音侧本来就在单线程池里串行，网页侧通过
 * {@link #request} 的公平锁与语音互斥，避免连点把 8 个 HTTP 工作线程全压在
 * 20 秒的大模型请求上。
 *
 * @author xudong.hua,gemini
 * @since 2026-10-30 17:22 星期五
 */
public class Brain {

    public static final String TAG = "R1BRAIN";

    /**
     * 异步处理结果回调接口。
     *
     * @author xudong.hua,gemini
     * @since 2026-10-30 13:52 星期五
     */
    public interface Callback {
        void onReply(String reply);
        void onError(String message);
    }

    /**
     * 一次请求的结果：回复文本 + 实际处理引擎。
     *
     * <p>为什么要带引擎：网页历史原先无条件写配置里的模型名，「现在几点了」这种
     * 本地命中的句子（耗时 1~2ms）也标成大模型，用户以为白花了 token。
     */
    public static final class Result {
        public final String text;
        /** local=本地意图；echo=回显模式；llm=真的调用了大模型。 */
        public final String engine;

        public Result(String text, String engine) {
            this.text = text;
            this.engine = engine;
        }
    }

    /** 已有一条指令在处理、且短时间拿不到执行权。 */
    public static class BusyException extends Exception {
        public BusyException(String message) {
            super(message);
        }
    }

    private static final TimeZone CN_TZ = TimeZone.getTimeZone("GMT+08:00");

    private final Context ctx;
    private final ExecutorService pool = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile boolean closed = false;
    /** 语音 / 网页共用的执行锁：保证同一时刻只有一条指令在跑。 */
    private final ReentrantLock requestLock = new ReentrantLock(true);

    /** 多轮上下文：最多带回最近 3 轮（6 条消息），每条截断，避免 Token 膨胀。 */
    private static final int HISTORY_TURNS = 3;
    private static final int HISTORY_ITEM_MAX_CHARS = 200;
    /** 输出预算上限只有一处：{@link Config#MAX_TOKENS_LIMIT}，这里不再另设。 */
    private static final int HISTORY_MAX = 50;
    /** 模型彻底答不上来时的口语化兜底。这类回复不写进历史，免得留垃圾上下文带偏下一轮。 */
    private static final String FALLBACK_REPLY = "这个问题我暂时答不上来，换个说法试试。";

    /**
     * 记录一轮对话到历史（语音与网页共用，schema 也共用）。
     *
     * @param ctx   上下文
     * @param user  用户原话
     * @param reply 助手回复
     */
    public static void recordTurn(Context ctx, String user, String reply) {
        recordTurn(ctx, user, reply, "语音", null, -1);
    }

    /**
     * 记录一轮对话到历史。
     *
     * <p>语音和网页必须写同一种结构，否则前端读历史时字段对不上：
     * user 固定 {@code id/role/source/time/text}，assistant 固定
     * {@code id/role/model/costMs/status/time/text}。
     *
     * @param ctx     上下文
     * @param user    用户原话
     * @param reply   助手回复
     * @param source  来源（语音 / Web 控制台等）
     * @param model   模型名（语音侧可不传，落库时用当前配置）
     * @param costMs  处理耗时（-1 表示未统计）
     * @return 记录时间（HH:mm:ss，北京时间）；失败返回空串
     * @author xudong.hua,deepseek
     * @since 2026-11-05 12:00 星期四
     */
    public static String recordTurn(Context ctx, String user, String reply,
                                    String source, String model, long costMs) {
        if (ctx == null || user == null || reply == null) return "";
        // 兜底/占位回复不是真实问答，写进历史只会当垃圾上下文带偏下一轮（模型看到自己
        // 老回「null」「答不上来」就学着也这么答）。这类轮次整轮不记。
        if (FALLBACK_REPLY.equals(reply.trim()) || isPlaceholderReply(reply)) return "";
        final long now = System.currentTimeMillis();
        final SimpleDateFormat sdf = new SimpleDateFormat("HH:mm:ss", Locale.CHINA);
        sdf.setTimeZone(CN_TZ);
        final String time = sdf.format(new Date(now));
        final String src = (source == null || source.trim().isEmpty()) ? "语音" : source.trim();
        synchronized (LOCK_HISTORY) {
            Config.update(ctx, new Config.Mutator() {
                @Override
                public void apply(Config c) {
                    JSONArray hist;
                    try {
                        hist = new JSONArray(c.chatHistoryJson);
                    } catch (Throwable t) {
                        hist = new JSONArray();
                    }
                    try {
                        JSONObject u = new JSONObject();
                        u.put("id", now);
                        u.put("role", "user");
                        u.put("source", src);
                        u.put("time", time);
                        u.put("text", trim(user));
                        hist.put(u);

                        JSONObject a = new JSONObject();
                        a.put("id", now + 1);
                        a.put("role", "assistant");
                        a.put("model", model == null ? c.model : model);
                        a.put("costMs", costMs);
                        a.put("status", "已执行");
                        a.put("time", time);
                        a.put("text", trim(reply));
                        hist.put(a);

                        while (hist.length() > HISTORY_MAX) {
                            JSONArray t = new JSONArray();
                            for (int i = 1; i < hist.length(); i++) t.put(hist.get(i));
                            hist = t;
                        }
                        c.chatHistoryJson = hist.toString();
                    } catch (Throwable t) {
                        Log.w(TAG, "recordTurn 构造失败: " + t);
                    }
                }
            });
        }
        return time;
    }

    /** 清空对话历史（与写入共用一把锁，避免边清边写）。 */
    public static void clearHistory(Context ctx) {
        if (ctx == null) return;
        synchronized (LOCK_HISTORY) {
            Config.update(ctx, new Config.Mutator() {
                @Override
                public void apply(Config c) {
                    c.chatHistoryJson = "[]";
                }
            });
        }
    }

    private static final Object LOCK_HISTORY = new Object();

    private static String trim(String s) {
        if (s == null) return "";
        return s.length() > HISTORY_ITEM_MAX_CHARS ? s.substring(0, HISTORY_ITEM_MAX_CHARS) : s;
    }

    public Brain(Context ctx) {
        this.ctx = ctx.getApplicationContext();
    }

    /** 服务销毁时停止线程池，避免残留请求。 */
    public void shutdown() {
        closed = true;
        pool.shutdownNow();
        Log.i(TAG, "Brain: shutdown");
    }

    public void handle(final String userText, final Callback cb) {
        final long t0 = System.currentTimeMillis();
        if (closed) {
            cb.onError("服务正在关闭");
            return;
        }
        Log.i(TAG, "handle: " + userText);

        try {
            pool.execute(new Runnable() {
                @Override
                public void run() {
                    try {
                        final Result result = request(Config.load(ctx), userText);
                        final String reply = result.text;
                        Log.i(TAG, "ok, engine=" + result.engine + ", cost=" + (System.currentTimeMillis() - t0) + "ms len=" + reply.length());
                        main.post(new Runnable() {
                            @Override
                            public void run() {
                                cb.onReply(reply);
                            }
                        });
                    } catch (Throwable t) {
                        final String msg = t.getClass().getSimpleName() + ": " + t.getMessage();
                        Log.e(TAG, "failed, cost=" + (System.currentTimeMillis() - t0) + "ms, " + msg);
                        main.post(new Runnable() {
                            @Override
                            public void run() {
                                cb.onError(msg);
                            }
                        });
                    }
                }
            });
        } catch (Throwable t) {
            Log.w(TAG, "handle rejected: " + t);
            cb.onError("服务繁忙，请稍后再试");
        }
    }

    /**
     * 同步执行指令：语音与 HTTP 接口共用，同一时刻只跑一条。
     *
     * @param cfg      配置快照
     * @param userText 用户文本
     * @return 回复文本与实际处理引擎（本地意图 / 回显 / 大模型）
     * @throws BusyException 5 秒内拿不到执行权（上一条还在处理）
     * @author xudong.hua,deepseek
     * @since 2026-11-05 12:00 星期四
     */
    public Result request(Config cfg, String userText) throws Exception {
        if (closed) throw new IllegalStateException("服务正在关闭");
        boolean locked = false;
        try {
            locked = requestLock.tryLock(5, TimeUnit.SECONDS);
            if (!locked) throw new BusyException("上一条指令还在处理，请稍后再试");
            return requestLocked(cfg, userText);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("请求被中断");
        } finally {
            if (locked) requestLock.unlock();
        }
    }

    private Result requestLocked(Config cfg, String userText) throws Exception {
        String localReply = tryLocalCommand(userText);
        if (localReply != null) {
            return new Result(localReply, "local");
        }
        if (cfg.isEchoMode()) {
            return new Result("收到指令：「" + userText + "」。（当前尚未配置大模型 API Key，处于回显验证模式；前往设置页填入 Key 即可开启真实 AI 对话）", "echo");
        }
        return new Result(callLlm(cfg, userText), "llm");
    }

    /** 本地意图路由（见 {@link IntentRouter}）：命中即返回，未命中返回 null 交给大模型。 */
    private String tryLocalCommand(String text) {
        String reply = IntentRouter.handle(ctx, text);
        if (reply == null) {
            // 留一条「没命中本地意图」的日志：日常调正确率时就靠它看这句话漏到哪儿去了
            Log.i(TAG, "本地意图未命中，转大模型: " + text);
        }
        return reply;
    }

    /** 调用 OpenAI 兼容的 /chat/completions 接口。 */
    private String callLlm(Config cfg, String userText) throws Exception {
        if (cfg.baseUrl == null || !(cfg.baseUrl.trim().startsWith("http://") || cfg.baseUrl.trim().startsWith("https://"))) {
            throw new IllegalStateException("大模型接口地址必须以 http:// 或 https:// 开头");
        }
        if (cfg.apiKey == null || cfg.apiKey.trim().isEmpty()) {
            throw new IllegalStateException("大模型 API Key 为空");
        }

        JSONObject body = new JSONObject();
        body.put("model", cfg.model);
        body.put("temperature", cfg.temperature);
        body.put("stream", false);

        // 用户配置只管人设；下面这段内置说明始终附加，用户改设置也不会把"怎么说话、能做什么"弄丢。
        String persona = (cfg.systemPrompt != null && !cfg.systemPrompt.trim().isEmpty())
                ? cfg.systemPrompt.trim()
                : "你是斐讯 R1 智能音箱的语音助手「小讯」，性格亲切自然。";
        String prompt = persona + "\n\n" + builtInConduct(cfg.llmTools);

        JSONArray messages = new JSONArray();
        JSONObject sys = new JSONObject();
        sys.put("role", "system");
        sys.put("content", prompt);
        messages.put(sys);

        // 多轮上下文：带回最近几轮，让"再讲一个""那它呢"这类追问能接上
        try {
            JSONArray hist = new JSONArray(cfg.chatHistoryJson);
            int from = Math.max(0, hist.length() - HISTORY_TURNS * 2);
            for (int i = from; i < hist.length(); i++) {
                JSONObject it = hist.optJSONObject(i);
                if (it == null) continue;
                String role = it.optString("role", "");
                String text = it.optString("text", "");
                if (text.isEmpty()) continue;
                if (!"user".equals(role) && !"assistant".equals(role)) continue;
                JSONObject m = new JSONObject();
                m.put("role", role);
                m.put("content", text);
                messages.put(m);
            }
        } catch (Throwable t) {
            Log.w(TAG, "读取对话历史失败，按单轮处理: " + t);
        }

        JSONObject user = new JSONObject();
        user.put("role", "user");
        user.put("content", userText);
        messages.put(user);
        body.put("messages", messages);

        // 模型有工具就能真的做事；上游不认 tools 时会自动去掉重发（见 requestOnce）。
        if (cfg.llmTools) {
            body.put("tools", Tools.schema());
            body.put("tool_choice", "auto");
        }

        ReasoningEffort effort = ReasoningEffort.of(cfg.reasoningEffort);
        effort.apply(body);
        // 预算只有一个来源、一个上限（Config.MAX_TOKENS_LIMIT，默认 1M）。
        // 推理模型的思考 token 和正文共用同一份 max_tokens，预算给到 1M 后
        // 思考再长也吃不光正文，不需要额外的 headroom 和"顶格重试"那套补丁。
        int budget = Config.clampMaxTokens(cfg.maxTokens);
        LlmReply reply = requestOnce(cfg, body, budget);
        // 模型决定做事：直接执行，并把工具返回的固定文案当作最终回复（不再多要一次模型请求）
        if (reply.toolCalls.length() > 0) {
            return runTools(reply);
        }
        // 第二道防线：如果 content 真的是字符串 "null"/"none" 这类占位符（不是 JSON null，
        // JSON null 已在 requestOnce 里被正确解析成空串并走重试），也绝不能原样播报——
        // 用户听到「null」会以为设备没走模型。先用较低温度重试，仍无效给口语化兜底。
        if (isPlaceholderReply(reply.content)) {
            Log.w(TAG, "模型返回占位回复 \"" + reply.content + "\"，降低温度重试一次");
            body.put("temperature", 0.2);
            // 用 body 里当前生效的预算（可能已被降额），别重置回 1M 让降额链条重跑一遍
            int budgetNow = body.has("max_tokens") ? body.optInt("max_tokens", budget) : budget;
            LlmReply retry = requestOnce(cfg, body, budgetNow);
            if (retry.toolCalls.length() > 0) {
                return runTools(retry);
            }
            if (!isPlaceholderReply(retry.content) && !retry.content.isEmpty()) {
                return retry.content;
            }
            Log.w(TAG, "重试仍是占位回复，按未听懂兜底");
            return FALLBACK_REPLY;
        }
        if (reply.content.isEmpty()) {
            // 用 body 里当前生效的预算（可能已降额），别拿 1M 误导用户「把最大输出调大」
            int budgetNow = body.has("max_tokens") ? body.optInt("max_tokens", budget) : budget;
            throw new IllegalStateException(emptyReplyMessage(reply, budgetNow));
        }
        return reply.content;
    }

    /**
     * 模型偶尔把「无回复」写成字符串 "null"/"none" 这类占位符（不是 Java null）。
     * 这类内容念出来就是「null」，用户会以为设备没走模型，必须先拦下来。
     */
    private static boolean isPlaceholderReply(String s) {
        if (s == null) return true;
        String t = s.trim().toLowerCase(Locale.ROOT);
        return "null".equals(t) || "none".equals(t) || "undefined".equals(t)
                || "nan".equals(t) || "nil".equals(t);
    }

    /**
     * 内置行为说明：跟人设拼在一起发给模型，始终附加，用户改设置也丢不掉。
     *
     * <p>写得像跟人说话，而不是罗列机器指令——模型照着这个语气回，播报出来才自然。
     * 关键是把「设备控制」和「文本能力」分开讲清楚：前者有工具就直接做，
     * 后者（聊天、讲笑话、问答）用文字正常答，绝不能说成"没有工具所以做不到"。
     * 2026-12-12 实测：旧版"工具失败就说做不到"让模型把「讲个笑话」也拒答了。
     *
     * @param withTools 是否开放了设备控制工具
     * @return 内置说明文本
     */
    private static String builtInConduct(boolean withTools) {
        String s = "你在跟一位对着音箱说话的人聊天，你说的话会被直接念出来给他听。\n"
                + "【怎么说话】像朋友聊天一样自然、口语化，别用书面腔、别念 markdown 符号，也别复述对方的话。"
                + "通常一两句说完就行；对方明确要讲故事、详细讲讲时再多说几句。\n"
                + "【你能做的事】分两类，都别客气：\n"
                + "- 控制这台音箱——调音量、放歌、切歌、设闹钟/提醒、查天气日期时间、开关灯环、投屏蓝牙这些，"
                + (withTools
                    ? "你都有对应的工具，用户一说就直接调用去做，做完简短说一句结果，不要反问、不要先解释。"
                        + "闹钟能设「N 分钟后」「某时间」和「每天/周期重复」，用户说周期提醒就用 time+daily 参数，别说做不到。"
                    : "这些音箱本地已经处理了，不用你动手；用户提这类需求时照常聊天即可，别声称自己做不到。")
                + "\n- 陪用户聊天、回答问题、讲笑话、出主意、闲聊——这些直接用自己的话正常回答就行，"
                + "不需要任何工具，也绝不要说「我做不到」或「我没有这个功能」。\n"
                + "【底线】设备控制这类事，只有真的做完了才能说「已经弄好」；没做的别说「已开启」"
                + "「已设置」。确实没法做到的，坦白说一句就好，别编；聊天问答不属于「做不到」，正常答。";
        return s;
    }

    /**
     * 执行模型选中的工具，拼出要播报的话。
     *
     * <p>为什么不再回模型一轮：工具返回的就是「已调大音量，现在 40%」这种成品文案，
     * 再让模型改写只会变慢、还可能改错；多轮也更容易编。
     *
     * @param reply 模型响应（带 tool_calls）
     * @return 要播报的文本
     * @author xudong.hua,claude
     * @since 2026-11-06 00:05 星期五
     */
    private String runTools(LlmReply reply) {
        StringBuilder out = new StringBuilder();
        boolean anyOk = false;
        for (int i = 0; i < reply.toolCalls.length(); i++) {
            JSONObject tc = reply.toolCalls.optJSONObject(i);
            JSONObject fn = tc == null ? null : tc.optJSONObject("function");
            if (fn == null) continue;
            String name = fn.optString("name", "");
            JSONObject args = parseArgs(fn.optString("arguments", "{}"));
            Tools.Result r = Tools.call(ctx, name, args);
            Log.i(TAG, "工具 " + name + " -> ok=" + r.ok + " " + r.speak);
            if (r.ok) anyOk = true;
            if (!r.speak.isEmpty()) {
                if (out.length() > 0) out.append(' ');
                out.append(r.speak);
            }
            // 语音场景一句话就够，别把多个工具的结果堆成小作文
            if (out.length() > 120 || i >= 2) break;
        }
        if (out.length() == 0) {
            return anyOk ? "好了。" : "这个我没做成。";
        }
        return out.toString();
    }

    /** 工具参数是 JSON 字符串；模型偶尔给空串或坏 JSON，按空对象处理。 */
    private static JSONObject parseArgs(String raw) {
        try {
            if (raw == null || raw.trim().isEmpty()) return new JSONObject();
            return new JSONObject(raw);
        } catch (Throwable t) {
            Log.w(TAG, "工具参数不是合法 JSON，按空处理: " + raw);
            return new JSONObject();
        }
    }

    /** 发一次 /chat/completions，把响应拆成「正文 + 结束原因 + 思考 token 数」。 */
    private LlmReply requestOnce(Config cfg, JSONObject body, int maxTokens) throws Exception {
        body.put("max_tokens", maxTokens);
        String url = LlmClient.normalizeChatUrl(cfg.baseUrl);
        Http.Response res = post(cfg, url, body);
        // 少数上游按严格 OpenAI 规范校验，认不出 reasoning_effort 会直接 400。
        // 这种情况去掉该字段重发一次，别让"思考设置"把本来能用的模型弄挂。
        if (res.code == 400 && body.has("reasoning_effort") && rejectedEffort(res.text())) {
            String why = res.text();
            Log.w(TAG, "上游拒绝 reasoning_effort，去掉后重试: "
                    + (why.length() > 120 ? why.substring(0, 120) : why));
            body.remove("reasoning_effort");
            res = post(cfg, url, body);
        }
        // 有的网关不认 tools：去掉后重发一次，退回纯对话（总比整句失败好）
        if (res.code == 400 && body.has("tools")) {
            String why = res.text();
            Log.w(TAG, "上游不支持 tools，去掉后重试: "
                    + (why.length() > 120 ? why.substring(0, 120) : why));
            body.remove("tools");
            body.remove("tool_choice");
            res = post(cfg, url, body);
        }
        // 默认预算是 1M，但有的模型上限远小于此（如智谱 GLM-4.5 上限 96K），会回 400。
        // 阶梯降额重试：这样 1M 默认值既能喂饱混元，换成低上限模型也不会整条链路瘫痪。
        // 降额只发生在 400 之后，正常模型一次都不多花请求。
        int currentMax = maxTokens;
        int[] ladder = { 98304, 8192, 2048 };
        for (int next : ladder) {
            if (res.code != 400 || currentMax <= next) continue;
            String why = res.text();
            // 只对「看起来是预算超限」的 400 降额：key 无效、模型名拼错这类 400 降额也没用，
            // 白跑 3 次每次可能读 20 秒。错误文案各家写法不同，按常见关键词宽松匹配即可。
            if (!looksLikeMaxTokensError(why)) break;
            Log.w(TAG, "上游拒绝 max_tokens=" + currentMax + "，降到 " + next + " 重试: "
                    + (why.length() > 120 ? why.substring(0, 120) : why));
            currentMax = next;
            body.put("max_tokens", currentMax);
            res = post(cfg, url, body);
        }
        String text = res.text();
        if (!res.ok()) {
            throw new IllegalStateException("HTTP " + res.code
                    + " " + (text.length() > 200 ? text.substring(0, 200) : text));
        }

        JSONObject json = new JSONObject(text);
        JSONArray choices = json.optJSONArray("choices");
        if (choices == null || choices.length() == 0) {
            throw new IllegalStateException("大模型响应无 choices 字段");
        }
        JSONObject choice = choices.optJSONObject(0);
        JSONObject msg = choice == null ? null : choice.optJSONObject("message");
        LlmReply reply = new LlmReply();
        // 推理模型把 max_tokens 全花在思考上时，正文 content 会是 JSON null（实测 workbuddy/hy4flash：
        // finish_reason=length、reasoning_tokens 吃满预算）。这里必须显式识别 JSON null：
        // 部分 org.json 实现会把 JSONObject.NULL 变成字符串 "null"，那样就绕过了下面
        // 「content 为空 → 加大预算重试」的逻辑，最终把 "null" 当成回复播报出去（用户以为没走模型）。
        Object contentVal = msg == null ? null : msg.opt("content");
        reply.content = (contentVal == null || JSONObject.NULL.equals(contentVal))
                ? "" : contentVal.toString().trim();
        JSONArray tcs = msg == null ? null : msg.optJSONArray("tool_calls");
        reply.toolCalls = tcs == null ? new JSONArray() : tcs;
        reply.finishReason = choice == null ? "" : choice.optString("finish_reason", "");
        JSONObject usage = json.optJSONObject("usage");
        JSONObject details = usage == null ? null : usage.optJSONObject("completion_tokens_details");
        reply.reasoningTokens = details == null ? 0 : details.optInt("reasoning_tokens", 0);
        return reply;
    }

    /** 统一的 POST 出口：超时 5s/20s、响应上限 2MB（这台机器内存很小）。 */
    private Http.Response post(Config cfg, String url, JSONObject body) throws Exception {
        return Http.request("POST", url, body.toString().getBytes("UTF-8"),
                "application/json; charset=utf-8",
                Http.headers("Authorization", "Bearer " + cfg.apiKey.trim()),
                5000, 20000, 2 * 1024 * 1024);
    }

    /** 400 是不是因为上游不认 reasoning_effort（其它 400 必须原样报给用户）。 */
    private static boolean rejectedEffort(String text) {
        return text != null && text.contains("reasoning_effort");
    }

    /**
     * 400 是否像是 max_tokens 超限。各家网关文案不同，宽松匹配：命中预算相关词就降额；
     * 若是 key 无效、模型不存在这类明确无关的 400，则不降额，避免白跑 3 次慢请求。
     */
    private static boolean looksLikeMaxTokensError(String text) {
        if (text == null) return false;
        String t = text.toLowerCase(Locale.ROOT);
        if (t.contains("max_tokens") || t.contains("max_completion_tokens")
                || t.contains("max output") || t.contains("too large") || t.contains("exceed")) {
            return true;
        }
        // 明确是鉴权/模型问题的，交给上层原样报错，降额无意义
        if (t.contains("api key") || t.contains("invalid_api") || t.contains("authentication")
                || t.contains("unauthorized") || t.contains("model not found") || t.contains("invalid model")) {
            return false;
        }
        // 其余不确定的 400：仍值得一试降额（总比直接失败好，最多 3 次且 400 通常很快）
        return true;
    }

    /**
     * 把"空回复"翻译成用户能下手的原因。
     *
     * <p>这段文案会进网页对话，也可能被播报，必须说清是输出额度问题；
     * 老版本统一提示"检查 API Key / 网络"，把人带到了完全错误的方向。
     */
    private String emptyReplyMessage(LlmReply reply, int budget) {
        if ("length".equals(reply.finishReason)) {
            return "大模型的正文被截断了，没来得及说完（预算 " + budget
                    + (reply.reasoningTokens > 0 ? "，其中思考占了 " + reply.reasoningTokens : "")
                    + "）。这不是 Key 或网络问题：可以把设置页的「最大输出」调大。";
        }
        return "大模型返回了空内容（finish=" + (reply.finishReason.isEmpty() ? "未知" : reply.finishReason)
                + "，预算 " + budget + "）。请确认该模型支持 /chat/completions，或换一个模型试试。";
    }

    /** 一次大模型响应的解析结果。 */
    private static final class LlmReply {
        /** 正文（已去掉首尾空白）。这是唯一允许进播报链路的文本。 */
        String content = "";
        /** 模型要求调用的工具；没有则为空数组。 */
        JSONArray toolCalls = new JSONArray();
        /** stop / length / content_filter …，空串表示响应里没带。 */
        String finishReason = "";
        /**
         * usage.completion_tokens_details.reasoning_tokens，非推理模型为 0。
         * 仅用于诊断日志（判断正文是否被思考吃光），绝不拼进 {@link #content} 或播报。
         * 网关的 reasoning_content 字段同理：整条链路从不读取，推理过程绝不出声。
         */
        int reasoningTokens;

        /** 既没有正文、也没有工具调用（截断重试用）。 */
        boolean isEmpty() {
            return content.isEmpty() && toolCalls.length() == 0;
        }
    }
}
