package com.r1.brain.dlna;

import android.content.Context;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.util.Log;

import com.r1.brain.PlaybackArbiter;

import org.json.JSONObject;

/**
 * 投屏用的播放器：一个 MediaPlayer，由 AVTransport / RenderingControl 动作驱动。
 *
 * <p>移植自 MIT 许可的 mokso/uvp-dlna-renderer。和原版的两点差别：
 * <ul>
 *   <li>开始播放前先经 {@link PlaybackArbiter} 抢占喇叭（同一个喇叭，两条流一起出声只会互相打架）；</li>
 *   <li>音量为 0 时不再调 {@code setStreamMute}（这台机器上它会把媒体音量栈压坏，
 *       原版注释里也提到了 4.4 的同一个坑）。</li>
 * </ul>
 *
 * @author xudong.hua,claude
 * @since 2026-11-08 14:10 星期日
 */
public final class CastPlayer implements MediaPlayer.OnPreparedListener, MediaPlayer.OnCompletionListener,
        MediaPlayer.OnErrorListener, AudioManager.OnAudioFocusChangeListener {

    private static final String TAG = "R1BRAIN-DLNA";

    static final class Snapshot {
        String state;
        String uri;
        String meta;
        String nextUri;
        long durationMs;
        long positionMs;

        String actions() {
            if (state.equals("PLAYING")) return "Pause,Stop,Seek";
            if (state.equals("NO_MEDIA_PRESENT")) return "";
            return "Play,Stop,Seek";
        }
    }

    private final AudioManager audio;
    private final Runnable onChange;
    private MediaPlayer mp;
    private boolean prepared;
    private boolean playWhenReady;
    private boolean muted;
    private String state = "NO_MEDIA_PRESENT";
    private String uri = "";
    private String meta = "";
    private String nextUri = "";
    private String nextMeta = "";
    private long durationMs;
    /** 最近一次失败原因（给 /api/v1/cast 与日志用；成功播放后清空）。 */
    private String lastError = "";

    CastPlayer(Context ctx, Runnable onChange) {
        this.audio = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
        this.onChange = onChange;
    }

    synchronized Snapshot snapshot() {
        Snapshot s = new Snapshot();
        s.state = state;
        s.uri = uri;
        s.meta = meta;
        s.nextUri = nextUri;
        s.durationMs = durationMs;
        s.positionMs = prepared && mp != null ? mp.getCurrentPosition() : 0;
        return s;
    }

    /** 给统一播放状态接口用：手机推了什么、放到哪了、最近一次错误。 */
    synchronized String playbackJson() {
        JSONObject o = new JSONObject();
        try {
            Snapshot s = snapshot();
            o.put("state", s.state);
            o.put("uri", s.uri);
            o.put("meta", s.meta);
            o.put("nextUri", s.nextUri);
            o.put("durationMs", s.durationMs);
            o.put("positionMs", s.positionMs);
            o.put("volume", volume());
            o.put("muted", muted());
            o.put("error", lastError);
        } catch (Throwable t) {
            Log.w(TAG, "投屏状态序列化失败: " + t);
        }
        return o.toString();
    }

    synchronized void setUri(String newUri, String newMeta) {
        release();
        uri = newUri == null ? "" : newUri;
        meta = newMeta == null ? "" : newMeta;
        state = uri.isEmpty() ? "NO_MEDIA_PRESENT" : "STOPPED";
        onChange.run();
    }

    synchronized void setNextUri(String newUri, String newMeta) {
        nextUri = newUri == null ? "" : newUri;
        nextMeta = newMeta == null ? "" : newMeta;
        onChange.run();
    }

    /** AVTransport Play：手机端显式发起，抢占喇叭。 */
    synchronized void play() {
        if (uri.isEmpty()) return;
        PlaybackArbiter.get().takeover(PlaybackArbiter.CAST, "投屏播放");
        playWhenReady = true;
        if (mp == null) open();
        if (prepared) {
            startNow();
        } else {
            state = "TRANSITIONING";
        }
        onChange.run();
    }

    /** 手机端显式暂停。 */
    synchronized void pause() {
        pauseInternal();
        PlaybackArbiter.get().onUserPause(PlaybackArbiter.CAST);
    }

    /** 仲裁器临时让路用：只暂停出声，不动仲裁状态。 */
    synchronized void pauseInternal() {
        playWhenReady = false;
        if (prepared && mp != null && mp.isPlaying()) {
            mp.pause();
            state = "PAUSED_PLAYBACK";
            onChange.run();
        }
    }

    /** 仲裁器恢复用：接着放，不再抢占（恢复的是原来的声源）。 */
    synchronized boolean resume() {
        if (mp == null || !prepared) return false;
        if (!mp.isPlaying()) {
            startNow();
            return true;
        }
        return false;
    }

    /** AVTransport Stop：显式停止，不再恢复。 */
    synchronized void stop() {
        release();
        state = uri.isEmpty() ? "NO_MEDIA_PRESENT" : "STOPPED";
        onChange.run();
        PlaybackArbiter.get().onUserPause(PlaybackArbiter.CAST);
    }

    synchronized void seek(long ms) {
        if (prepared && mp != null && ms >= 0) {
            try {
                mp.seekTo((int) ms);
            } catch (Throwable ignored) {
            }
        }
    }

    int volume() {
        int max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
        return Math.round(audio.getStreamVolume(AudioManager.STREAM_MUSIC) * 100f / max);
    }

    void setVolume(int percent) {
        int max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
        int v = Math.max(0, Math.min(100, percent));
        audio.setStreamVolume(AudioManager.STREAM_MUSIC, Math.round(v * max / 100f), 0);
        onChange.run();
    }

    /** 最近一次失败原因（空串表示没出错）。 */
    synchronized String lastError() {
        return lastError;
    }

    synchronized boolean muted() {
        return muted;
    }

    synchronized void setMuted(boolean m) {
        if (m == muted) return;
        muted = m;
        try {
            audio.setStreamMute(AudioManager.STREAM_MUSIC, m);
        } catch (Throwable t) {
            Log.w(TAG, "静音设置失败: " + t);
        }
        onChange.run();
    }


    /** 彻底收摊（关闭投屏时调用）。 */
    synchronized void shutdown() {
        PlaybackArbiter.get().onUserPause(PlaybackArbiter.CAST);
        release();
        if (muted) {
            try {
                audio.setStreamMute(AudioManager.STREAM_MUSIC, false);
            } catch (Throwable ignored) {
            }
        }
        state = "NO_MEDIA_PRESENT";
        uri = "";
    }

    // 调用方持有锁
    private void open() {
        mp = new MediaPlayer();
        mp.setAudioStreamType(AudioManager.STREAM_MUSIC);
        mp.setOnPreparedListener(this);
        mp.setOnCompletionListener(this);
        mp.setOnErrorListener(this);
        prepared = false;
        durationMs = 0;
        try {
            mp.setDataSource(uri);
            mp.prepareAsync();
        } catch (Throwable e) {
            Log.w(TAG, "投屏地址打不开: " + uri + " " + e);
            lastError = "打不开地址: " + e;
            release();
            state = "STOPPED";
        }
    }

    private void startNow() {
        try {
            audio.requestAudioFocus(this, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN);
        } catch (Throwable ignored) {
        }
        mp.start();
        lastError = "";
        state = "PLAYING";
    }

    private void release() {
        if (mp != null) {
            try {
                mp.reset();
            } catch (Throwable ignored) {
            }
            try {
                mp.release();
            } catch (Throwable ignored) {
            }
            mp = null;
        }
        prepared = false;
        playWhenReady = false;
        durationMs = 0;
        try {
            audio.abandonAudioFocus(this);
        } catch (Throwable ignored) {
        }
    }

    @Override
    public synchronized void onPrepared(MediaPlayer p) {
        if (p != mp) return;
        prepared = true;
        durationMs = Math.max(0, p.getDuration());
        if (playWhenReady) startNow();
        onChange.run();
    }

    @Override
    public synchronized void onCompletion(MediaPlayer p) {
        if (p != mp) return;
        release();
        if (!nextUri.isEmpty()) {
            uri = nextUri;
            meta = nextMeta;
            nextUri = "";
            nextMeta = "";
            play();
            return;
        }
        state = "STOPPED";
        onChange.run();
        PlaybackArbiter.get().onUserPause(PlaybackArbiter.CAST);
    }

    @Override
    public synchronized boolean onError(MediaPlayer p, int what, int extra) {
        if (p != mp) return true;
        Log.w(TAG, "投屏播放出错 " + what + "/" + extra + " : " + uri);
        lastError = "播放出错 " + what + "/" + extra;
        release();
        state = "STOPPED";
        onChange.run();
        PlaybackArbiter.get().onUserPause(PlaybackArbiter.CAST);
        return true;
    }

    @Override
    public void onAudioFocusChange(int change) {
        // 有别的应用（来电、闹钟）要声音：先让出来
        if (change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
            pause();
        }
    }
}
