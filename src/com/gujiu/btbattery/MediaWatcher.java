package com.gujiu.btbattery;

import android.content.ComponentName;
import android.graphics.Bitmap;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.service.notification.NotificationListenerService;

import java.util.List;

/**
 * 媒体会话监听。
 *
 * 借 SmartIsland 的做法：NotificationListenerService + MediaSessionManager.getActiveSessions()，
 * 拿到 MediaController 后注册 Callback，实时更新标题/歌手/封面/进度/播放状态。
 *
 * 为什么不直接用 MediaSessionManager.getActiveSessions(null)：那样需要 MEDIA_CONTENT_CONTROL
 * 签名权限；挂在通知监听服务上就只需要用户授予「通知使用权」。
 */
public class MediaWatcher extends NotificationListenerService {

    /** 当前媒体状态，Pill 直接读这个 */
    public static final Info INFO = new Info();
    /** 状态变化回调，由 Pill 注册 */
    public static volatile Runnable onChange;
    /** 当前活跃的控制器，供控制按钮使用 */
    private static volatile MediaController ACTIVE;

    private MediaSessionManager mgr;
    private MediaController ctl;
    private MediaController.Callback cb;

    public static final class Info {
        public String title = "";
        public String artist = "";
        public String album = "";
        public Bitmap art;
        public String artKey = "";
        public boolean playing;
        public long position;
        public long duration;
        /** 上次取到 position 的墙钟时间，用于按时间推进 */
        public long posAt;
        public String pkg = "";

        public boolean has() {
            return title != null && !title.isEmpty();
        }
    }

    private final MediaSessionManager.OnActiveSessionsChangedListener sessionsListener =
            new MediaSessionManager.OnActiveSessionsChangedListener() {
                @Override
                public void onActiveSessionsChanged(List<MediaController> controllers) {
                    pick(controllers);
                }
            };

    @Override
    public void onListenerConnected() {
        super.onListenerConnected();
        if (AppState.isStopped(this)) {
            stopSelf();
            return;
        }
        if (AppState.isStopped(this)) {
            stopSelf();
            return;
        }
        try {
            mgr = (MediaSessionManager) getSystemService(MEDIA_SESSION_SERVICE);
            ComponentName me = new ComponentName(this, MediaWatcher.class);
            mgr.addOnActiveSessionsChangedListener(sessionsListener, me);
            pick(mgr.getActiveSessions(me));
        } catch (Throwable ignored) {
        }
    }

    @Override
    public void onDestroy() {
        detach();
        super.onDestroy();
    }

    private void pick(List<MediaController> controllers) {
        if (controllers == null || controllers.isEmpty()) {
            detach();
            clear();
            return;
        }
        // 优先选正在播放的
        MediaController chosen = null;
        for (MediaController c : controllers) {
            PlaybackState ps = c.getPlaybackState();
            if (ps != null && ps.getState() == PlaybackState.STATE_PLAYING) {
                chosen = c;
                break;
            }
        }
        if (chosen == null) {
            chosen = controllers.get(0);
        }
        if (ctl != null && ctl.getSessionToken().equals(chosen.getSessionToken())) {
            read(chosen);
            return;
        }
        detach();
        ctl = chosen;
        ACTIVE = chosen;
        cb = new MediaController.Callback() {
            @Override
            public void onMetadataChanged(MediaMetadata metadata) {
                read(ctl);
            }

            @Override
            public void onPlaybackStateChanged(PlaybackState state) {
                read(ctl);
            }

            @Override
            public void onSessionDestroyed() {
                clear();
            }
        };
        ctl.registerCallback(cb);
        read(ctl);
    }

    private void read(MediaController c) {
        if (c == null) {
            return;
        }
        try {
            MediaMetadata md = c.getMetadata();
            PlaybackState ps = c.getPlaybackState();
            Info i = INFO;
            i.pkg = c.getPackageName();
            if (md != null) {
                String t = str(md, MediaMetadata.METADATA_KEY_TITLE);
                String a = str(md, MediaMetadata.METADATA_KEY_ARTIST);
                if (a.isEmpty()) {
                    a = str(md, MediaMetadata.METADATA_KEY_ALBUM_ARTIST);
                }
                i.title = t;
                i.artist = a;
                i.album = str(md, MediaMetadata.METADATA_KEY_ALBUM);
                i.duration = md.getLong(MediaMetadata.METADATA_KEY_DURATION);
                String key = t + "|" + a + "|" + i.album;
                if (!key.equals(i.artKey)) {
                    Bitmap bmp = md.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART);
                    if (bmp == null) {
                        bmp = md.getBitmap(MediaMetadata.METADATA_KEY_ART);
                    }
                    i.art = bmp;
                    i.artKey = key;
                }
            }
            if (ps != null) {
                i.playing = ps.getState() == PlaybackState.STATE_PLAYING;
                i.position = ps.getPosition();
                i.posAt = System.currentTimeMillis();
            }
        } catch (Throwable ignored) {
        }
        notifyChange();
    }

    private void clear() {
        INFO.title = "";
        INFO.artist = "";
        INFO.art = null;
        INFO.artKey = "";
        INFO.playing = false;
        INFO.position = 0;
        INFO.duration = 0;
        notifyChange();
    }

    private void detach() {
        try {
            if (ctl != null && cb != null) {
                ctl.unregisterCallback(cb);
            }
        } catch (Throwable ignored) {
        }
        ctl = null;
        cb = null;
        ACTIVE = null;
    }

    private static String str(MediaMetadata md, String key) {
        CharSequence cs = md.getText(key);
        return cs == null ? "" : cs.toString();
    }

    private static void notifyChange() {
        Runnable r = onChange;
        if (r != null) {
            try {
                r.run();
            } catch (Throwable ignored) {
            }
        }
    }

    /** 供 Pill 调用的控制入口 */
    static void send(int action) {
        MediaController c = instance();
        if (c == null) {
            return;
        }
        try {
            switch (action) {
                case 0:
                    c.getTransportControls().skipToPrevious();
                    break;
                case 1: {
                    PlaybackState ps = c.getPlaybackState();
                    if (ps != null && ps.getState() == PlaybackState.STATE_PLAYING) {
                        c.getTransportControls().pause();
                    } else {
                        c.getTransportControls().play();
                    }
                    break;
                }
                case 2:
                    c.getTransportControls().skipToNext();
                    break;
                default:
                    break;
            }
        } catch (Throwable ignored) {
        }
    }

    /** 供外部按秒刷新进度用 */
    public static void refresh() {
        MediaController c = ACTIVE;
        if (c != null) {
            try {
                PlaybackState ps = c.getPlaybackState();
                if (ps != null) {
                    INFO.playing = ps.getState() == PlaybackState.STATE_PLAYING;
                    INFO.position = positionOf(ps);
                }
            } catch (Throwable ignored) {
            }
        }
    }

    /** 按 speed 和时间差把播放进度推进到「现在」，否则歌词不会走 */
    private static long positionOf(PlaybackState ps) {
        long base = ps.getPosition();
        if (ps.getState() != PlaybackState.STATE_PLAYING) {
            return base;
        }
        long since = ps.getLastPositionUpdateTime();
        if (since <= 0) {
            return base;
        }
        long delta = System.currentTimeMillis() - since;
        if (delta < 0 || delta > 24 * 3600_000L) {
            return base;
        }
        float speed = ps.getPlaybackSpeed();
        if (speed <= 0f) {
            speed = 1f;
        }
        return base + (long) (delta * speed);
    }

    private static MediaController instance() {
        return ACTIVE;
    }
}
