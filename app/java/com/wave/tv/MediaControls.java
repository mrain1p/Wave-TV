package com.wave.tv;

import android.app.Activity;
import android.app.PendingIntent;
import android.content.Intent;
import android.graphics.Bitmap;
import android.media.MediaMetadata;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;

/**
 * The stream as the television's system sees it.
 *
 * The audio itself plays inside the WebView, which tells Android nothing about
 * what it is. Without a media session, Google TV and Fire TV showed no
 * now-playing card once the viewer pressed HOME, the remote's play/pause and
 * "Hey Google, stop" / "Alexa, pause" had nothing to reach, and the only way
 * to stop a stream left running was to reopen the app. This is the framework
 * MediaSession (API 21): no AndroidX, no extra permission.
 *
 * While the app is in front, MainActivity's own key handling sees media keys
 * first, exactly as before; the session receives them when it is not.
 */
final class MediaControls {

    /** What the session's buttons do. Called on the main thread. */
    interface Transport {
        void play();
        void pause();
    }

    private final MediaSession session;
    private String title = "", artist = "", album = "";
    private Bitmap art;
    private boolean released;

    @SuppressWarnings("deprecation") // the flags are implied from API 26, required below it
    MediaControls(Activity a, final Transport t) {
        session = new MediaSession(a, "WaveTV");
        session.setFlags(MediaSession.FLAG_HANDLES_MEDIA_BUTTONS
                | MediaSession.FLAG_HANDLES_TRANSPORT_CONTROLS);
        session.setCallback(new MediaSession.Callback() {
            @Override public void onPlay() { t.play(); }
            @Override public void onPause() { t.pause(); }
            // A live stream has nowhere to stop to but silence.
            @Override public void onStop() { t.pause(); }
        }, new Handler(Looper.getMainLooper()));
        // Selecting the system's now-playing card brings the app forward.
        int flags = Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0;
        session.setSessionActivity(PendingIntent.getActivity(a, 3,
                new Intent(a, MainActivity.class), flags));
        state(false);
    }

    /**
     * Mirror the stream's state. The session stays active while a station is
     * tuned, playing or paused, so the system's play button can resume it;
     * with nothing tuned it steps aside for other apps.
     */
    void playing(boolean playing, boolean tuned) {
        if (released) return;
        state(playing);
        if (session.isActive() != tuned) session.setActive(tuned);
    }

    private void state(boolean playing) {
        session.setPlaybackState(new PlaybackState.Builder()
                .setActions(PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE
                        | PlaybackState.ACTION_PLAY_PAUSE | PlaybackState.ACTION_STOP)
                .setState(playing ? PlaybackState.STATE_PLAYING : PlaybackState.STATE_PAUSED,
                        PlaybackState.PLAYBACK_POSITION_UNKNOWN, playing ? 1f : 0f)
                .build());
    }

    /** What's on: the track, or the station's name between tracks. */
    void track(String title, String artist, String album) {
        if (released) return;
        title = nz(title);
        artist = nz(artist);
        album = nz(album);
        if (title.equals(this.title) && artist.equals(this.artist) && album.equals(this.album)) return;
        this.title = title;
        this.artist = artist;
        this.album = album;
        publish();
    }

    void art(Bitmap bmp) {
        if (released || bmp == art) return;
        art = bmp;
        publish();
    }

    private void publish() {
        MediaMetadata.Builder m = new MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, title)
                .putString(MediaMetadata.METADATA_KEY_ARTIST, artist)
                .putString(MediaMetadata.METADATA_KEY_ALBUM, album)
                .putLong(MediaMetadata.METADATA_KEY_DURATION, -1); // live
        if (art != null && !art.isRecycled()) {
            m.putBitmap(MediaMetadata.METADATA_KEY_ART, art);
            m.putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, art);
        }
        session.setMetadata(m.build());
    }

    void release() {
        if (released) return;
        released = true;
        session.setActive(false);
        session.release();
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }
}
