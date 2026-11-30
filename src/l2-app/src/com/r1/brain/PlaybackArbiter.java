package com.r1.brain;

import android.util.Log;

import org.json.JSONObject;

import java.util.HashMap;
import java.util.Map;

/**
 * 喇叭仲裁器：STREAM_MUSIC 上同一时刻只允许一个声源出声。
 *
 * <p>以前每个播放器各自记一份「被唤醒暂停、结束后恢复」的状态：DLNA 开始前会让本地音乐停，
 * 本地音乐开始时却不知道 DLNA 还在放，两条流一起走同一个喇叭；网页播报、闹钟也会压在
 * 音乐/投屏上。现在「谁在出声、谁被临时挂起、谁该恢复」只有这一处状态：
 *
 * <pre>
 *   active    当前发声者（none / music / cast / speech）
 *   suspended 被临时挂起、等语音轮或播报结束后恢复的发声者
 *   voiceActive 麦克风是否开着（语音轮未结束时不恢复 suspended）
 * </pre>
 *
 * <p>两类切换严格区分：
 * <ul>
 *   <li>显式抢占（{@link #takeover}）：用户点播放 / 手机发起投屏，对手被彻底停掉，
 *       语音轮结束时也不会把它恢复出来；</li>
 *   <li>临时让路（{@link #yieldForVoice} / {@link #beginSpeech}）：只暂停，
 *       结束后由 {@link #endVoice()} / {@link #endSpeech} 恢复原来的声源。</li>
 * </ul>
 *
 * <p>原厂播放器（蓝牙 A2DP / AirPlay）不走 L2 的 MediaPlayer，仲裁器管不到；
 * {@link VoiceSession} 只在没有 L2 声源要恢复时才让 L1 恢复原厂播放，避免两边一起响。
 *
 * @author xudong.hua,claude
 * @since 2026-11-30 16:20 星期一
 */
public final class PlaybackArbiter {

    public static final String NONE = "none";
    public static final String MUSIC = "music";
    public static final String CAST = "cast";
    public static final String SPEECH = "speech";

    /** 声源适配器：真正的暂停/停止/恢复由各播放器实现，仲裁器只做决策。 */
    public interface Owner {
        String name();

        /** 临时让路：暂停，但不丢曲目/播放地址。 */
        void pause();

        /** 显式让位：停掉并清空，语音轮结束后不再恢复。 */
        void stop();

        /** 临时让路结束：恢复播放。@return true 表示确实恢复出声了 */
        boolean resume();
    }

    private static final PlaybackArbiter INSTANCE = new PlaybackArbiter();

    private final Map<String, Owner> owners = new HashMap<String, Owner>();
    /** 当前发声者。 */
    private volatile String active = NONE;
    /** 被临时挂起、等语音轮/播报结束恢复的发声者。 */
    private volatile String suspended = NONE;
    /** 麦克风是否开着（一轮语音从 WAKE 到 end 之间）。 */
    private volatile boolean voiceActive;
    /** 播报代次：播报被新的一轮打断后，迟到的回调不能把新声源释放掉。 */
    private volatile long speechToken;

    private PlaybackArbiter() {
    }

    public static PlaybackArbiter get() {
        return INSTANCE;
    }

    public void register(String name, Owner owner) {
        if (name == null || owner == null) return;
        synchronized (this) {
            owners.put(name, owner);
        }
    }

    /**
     * 显式抢占：用户点本机播放、或手机发起投屏。其它声源彻底停掉，语音轮结束也不恢复。
     *
     * @param who    抢占者
     * @param reason 日志原因
     * @return 是否真的切换了
     */
    public synchronized boolean takeover(String who, String reason) {
        if (who == null || NONE.equals(who)) return false;
        // 抢占会让播报被打断，旧播报的迟回调不能再把别的声源恢复出来
        speechToken++;
        for (Map.Entry<String, Owner> e : owners.entrySet()) {
            if (who.equals(e.getKey())) continue;
            stopQuietly(e.getValue(), who + " 抢占，停掉 " + e.getKey() + "（" + reason + "）");
        }
        if (!who.equals(suspended)) suspended = NONE;
        if (!who.equals(active)) {
            active = who;
            Log.i(Brain.TAG, "喇叭切换 → " + who + "（" + reason + "）");
        }
        return true;
    }

    /**
     * 唤醒/开麦让路：暂停当前发声者，记下来等这一轮结束后恢复。幂等。
     *
     * @param reason 日志原因
     * @return true 表示这次确实暂停了一个正在出声的声源
     */
    public synchronized boolean yieldForVoice(String reason) {
        voiceActive = true;
        // 新一轮打断旧播报：旧播报的迟回调不能再去动仲裁状态
        speechToken++;
        if (NONE.equals(active)) return false;
        String who = active;
        pauseQuietly(owners.get(who), "唤醒让路，暂停 " + who + "（" + reason + "）");
        // 语音轮里播报可能已经接过 active，此时 suspended 里是更早的本机音乐/投屏，别覆盖
        if (NONE.equals(suspended)) suspended = who;
        active = NONE;
        return true;
    }

    /**
     * 播报要出声：临时暂停当前声源（语音轮里音乐/投屏已被挂起，这里不动 suspended）。
     *
     * @param reason 日志原因
     * @return 本轮播报的代次，播完时传给 {@link #endSpeech(long)}
     */
    public synchronized long beginSpeech(String reason) {
        speechToken++;
        long token = speechToken;
        if (NONE.equals(active) || SPEECH.equals(active)) return token;
        String who = active;
        pauseQuietly(owners.get(who), "播报让路，暂停 " + who + "（" + reason + "）");
        if (NONE.equals(suspended)) suspended = who;
        active = SPEECH;
        return token;
    }

    /** 播报结束：没人抢走喇叭、也不在语音轮里，就恢复被暂停的声源。 */
    public synchronized boolean endSpeech(long token) {
        if (token != speechToken || !SPEECH.equals(active)) return false;
        active = NONE;
        if (voiceActive) return false;
        return resumeSuspendedLocked("播报结束");
    }

    /** 一轮语音结束：恢复被唤醒挂起的声源。 */
    public synchronized boolean endVoice() {
        voiceActive = false;
        // 轮内用户点了播放/开始投屏：新声源说了算，不再恢复旧的
        if (!NONE.equals(active)) return false;
        return resumeSuspendedLocked("语音轮结束");
    }

    /** 用户显式暂停/停止：清掉恢复登记，语音轮结束也不会自作主张续播。 */
    public synchronized void onUserPause(String who) {
        if (who == null) return;
        if (who.equals(active)) active = NONE;
        if (who.equals(suspended)) suspended = NONE;
    }

    /** 当前是不是被临时挂起（语音轮里说「暂停」要认这个状态）。 */
    public synchronized boolean isSuspended(String who) {
        return who != null && who.equals(suspended);
    }

    public synchronized String owner() {
        return active;
    }

    public synchronized boolean voiceActive() {
        return voiceActive;
    }

    /** 喇叭现在是否被 L2 声源占着（轮内用户点了播放也算）。 */
    public synchronized boolean hasOwner() {
        return !NONE.equals(active);
    }

    public synchronized String statusJson() {
        JSONObject o = new JSONObject();
        try {
            o.put("ok", true);
            o.put("owner", active);
            o.put("suspended", suspended);
            o.put("voiceActive", voiceActive);
            o.put("sounding", !NONE.equals(active));
        } catch (Throwable t) {
            Log.w(Brain.TAG, "仲裁状态序列化失败: " + t);
        }
        return o.toString();
    }

    private boolean resumeSuspendedLocked(String reason) {
        if (NONE.equals(suspended)) return false;
        String who = suspended;
        suspended = NONE;
        Owner o = owners.get(who);
        if (o == null) return false;
        boolean ok = false;
        try {
            ok = o.resume();
        } catch (Throwable t) {
            Log.w(Brain.TAG, "恢复 " + who + " 失败: " + t);
        }
        if (ok) {
            active = who;
            Log.i(Brain.TAG, "喇叭恢复 → " + who + "（" + reason + "）");
        }
        return ok;
    }

    private void pauseQuietly(Owner o, String msg) {
        if (o == null) return;
        try {
            o.pause();
            Log.i(Brain.TAG, msg);
        } catch (Throwable t) {
            Log.w(Brain.TAG, msg + " 失败: " + t);
        }
    }

    private void stopQuietly(Owner o, String msg) {
        if (o == null) return;
        try {
            o.stop();
            Log.i(Brain.TAG, msg);
        } catch (Throwable t) {
            Log.w(Brain.TAG, msg + " 失败: " + t);
        }
    }
}
