package com.wave.tv;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.speech.RecognizerIntent;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.InputMethodManager;
import android.webkit.JavascriptInterface;
import android.webkit.PermissionRequest;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Locale;

/**
 * Wave TV — a thin Android TV / Fire TV shell around Subwave web players.
 * Named distinctly from Subwave itself: this is an unofficial community
 * client, not an official app (see the note on the station picker).
 * Opens on a native station list (add as many stations as you like); picking
 * one loads its web player in a fullscreen WebView with D-pad navigation and
 * voice dictation layered on top. No station is baked in.
 */
public class MainActivity extends Activity {

    private static final String PREFS = "wavetv";
    private static final String KEY_SLEEP_HOURS = "sleepHours";
    private static final String KEY_THEME_MODE = "themeMode";
    /** Whether launching Wave TV starts the last station playing. */
    private static final String KEY_AUTOPLAY = "autoplay";
    /** Whether the dim clock comes up after a few minutes without a key press. */
    private static final int SLEEP_HOURS_DEFAULT = 6;
    private static final int SLEEP_HOURS_MAX = 6;
    private static final int REQ_VOICE = 61;
    private static final long BACK_WINDOW_MS = 2500;
    /**
     * CSS viewport HEIGHT the web player renders at. The skins gate their roomy
     * layout on a 760px min-height media query — below it the DJ line clamps to
     * two lines, the waveform halves, and the centre stage bottom-aligns. A
     * width-targeted 1280 viewport landed at 720px tall on a 16:9 panel and lost
     * all three. Targeting height clears the breakpoint on any aspect ratio.
     */
    private static final int TARGET_CSS_HEIGHT = 768;
    private static final long NOW_PLAYING_POLL_MS = 7000;


    private FrameLayout root;
    private WebView web;
    private LinearLayout stationsPanel;
    private ListView stationsListView;
    private StationAdapter stationsAdapter;
    private TextView nowPlayingText;
    private TextView npLabel;
    private TextView npArtist, npAlbum;
    /** The station name and "playing · <bitrate>" under the panel's transport. */
    private TextView npStation, npStatus;
    /** Show/DJ row — GONE unless the station's API actually names one. */
    private View npShowRow;
    private TextView npShowName;
    private android.widget.Button playButton;
    private android.widget.Button addChip;
    private android.widget.Button settingsChip;
    private android.widget.Button themeChip, sleepChip, showsChip;
    private ThemeGlyph themeGlyph;
    private TextView headerCaption;
    /** What an icon button says once the remote is on it. */
    private interface ChipLabel { String text(); }
    private final java.util.Map<android.widget.Button, ChipLabel> chipLabels = new java.util.HashMap<>();
    private GradientDrawable updateDot;
    /** Shown only while a newer GitHub release is known; see UpdateFlow. */
    private android.widget.Button updateChip;
    private UpdateFlow updates;
    /** The stream's system-wide now-playing card and remote/voice controls. */
    private MediaControls controls;
    /** Between onStop and onRestart: nothing of ours is on screen. */
    private boolean inBackground = false;
    private TextView titleView, noteView, footHint, footVersion;
    private View accentRule, hairRule, npRule, npCaptionRule, npFootRule;
    private GradientDrawable npBgDrawable, artBgDrawable;
    /** The first-run screen: shown in the list's place while there are no stations. */
    private LinearLayout firstRunView;
    private TextView firstRunTitle, firstRunBody, firstRunCaption, firstRunHint;
    private EditText firstRunField;

    private LinearLayout npPanel, listColumn, bodyRow;
    private LevelMeter panelMeter;
    /** Every transport button, so the glyph and focus styling reach both. */
    private final ArrayList<android.widget.Button> playButtons = new ArrayList<>();
    private final java.util.Map<android.widget.Button, GradientDrawable> playBgs =
            new java.util.HashMap<>();
    private final ArrayList<android.widget.Button> chips = new ArrayList<>();
    private final java.util.Map<android.widget.Button, GradientDrawable> chipBgs =
            new java.util.HashMap<>();
    private android.widget.ImageView npArt;
    private View onAirDot;
    private android.animation.ObjectAnimator onAirPulse;
    /** subsonic id of the artwork currently shown, so it only reloads on change. */
    private String shownCoverId = null;
    /** URLs that failed their last reachability probe — shown greyed as "offline". */
    private final java.util.Set<String> unreachable =
            java.util.Collections.synchronizedSet(new java.util.HashSet<>());

    private String helperJs;
    /**
     * Handed to the remote-control layer as it is injected into the station's
     * own page, and required on every call back through the bridge.
     * addJavascriptInterface exposes `WaveTV` to every frame, embedded
     * third-party ones included; without this, any iframe on a station's page
     * could tell the app that playback had stopped — over and over — and the
     * sleep timer would never get to run out.
     */
    private final String bridgeKey = newBridgeKey();
    private volatile boolean editableFocused = false;
    /** Which page text field currently holds focus (0 = none); see Bridge. */
    private int fieldToken = 0;
    /** True once OK has unlocked the focused field for typing. */
    private boolean fieldActivated = false;
    /** When the keyboard was last raised, to ignore the blur its resize causes. */
    private long keyboardOpenedAt = 0;
    private static final long KEYBOARD_SETTLE_MS = 1500;
    /** BACK presses, kept per screen: one shared stamp made picker→player→picker ping-pong. */
    private long lastBackInPlayer = 0, lastBackInPicker = 0;
    private boolean pageLoaded = false;
    /** Last known audio state, so the sleep timer arms on the edge — see syncPlaybackState. */
    private boolean audioLive = false;
    /** True between loadStation() and that navigation landing — see onPageFinished. */
    private boolean freshStationLoad = false;
    /** True when what's in the WebView is an error page rather than the player. */
    private boolean loadFailed = false;
    private String currentUrl = null;
    private final Handler ui = new Handler(Looper.getMainLooper());

    /**
     * One pool for every station request.
     *
     * Each of the four call sites used to start a raw Thread: one per station
     * on every probe, and another every seven seconds for now-playing. Against
     * a station that hangs rather than refuses — which is the normal failure
     * for a LAN address after the television has moved networks — each of
     * those lives for the full connect-plus-read timeout, and they were being
     * created faster than they retired. A small pool bounds that; the work is
     * all short, blocking I/O, so a handful of threads is plenty and the queue
     * absorbs the rest.
     */
    private final java.util.concurrent.ExecutorService net =
            java.util.concurrent.Executors.newFixedThreadPool(4, r -> {
                Thread t = new Thread(r, "wavetv-net");
                t.setDaemon(true); // never hold the process open on our account
                return t;
            });

    /** Run a station request off the UI thread, unless we are on the way out. */
    private void offThread(Runnable r) {
        try {
            net.execute(r);
        } catch (java.util.concurrent.RejectedExecutionException ignored) {
            // Shutting down. The result would have nowhere to land anyway.
        }
    }



    private ArrayList<Station> stations = new ArrayList<>();

    private static final String THEME_DARK = "dark";
    private static final String THEME_LIGHT = "light";
    private static final String THEME_STATION = "station";
    private Palette palette = Palette.DARK;
    private android.animation.ValueAnimator paletteAnim;

    /** Everything that survives the process: the list, the pointer, the passwords. */
    private StationStore store;

    /** The station to come back to; see StationStore for why it is a URL. */
    private String lastStationUrl() {
        return store.lastUrl(stations);
    }

    /** Where a station URL currently sits in the list, or -1 if it doesn't. */
    private int indexOfUrl(String url) {
        if (url == null) return -1;
        for (int i = 0; i < stations.size(); i++) {
            if (stations.get(i).url.equals(url)) return i;
        }
        return -1;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        // The screen is held on only while sound is playing: see applyPlayback.
        // Holding it for the whole session kept an idle picker, a paused
        // stream, or one the sleep timer had just stopped lit all night.
        // Never let the framework open or close the keyboard on its own: the
        // ALWAYS_HIDDEN mode re-hides it whenever the window regains focus,
        // which is precisely what happens as the IME opens (it flickered shut).
        // Suppression is handled explicitly instead — see openKeyboard/Bridge.
        // ADJUST_NOTHING keeps the player at full size and lets the keyboard sit
        // over it, instead of squeezing the whole page into the strip above the
        // keys — which made a song request nearly unreadable.
        getWindow().setSoftInputMode(
                android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_UNCHANGED
                        | android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING);

        updates = new UpdateFlow(this, prefs(), new UpdateFlow.Host() {
            @Override public void updateStateChanged() { refreshUpdateChip(); }
            @Override public boolean pickerShowing() { return stationsVisible(); }
            @Override public Palette palette() { return palette; }
        });

        controls = new MediaControls(this, new MediaControls.Transport() {
            @Override public void play() {
                if (audioLive || currentUrl == null || !pageLoaded) return;
                js("window.__swtvKey && __swtvKey('k')");
                ui.postDelayed(MainActivity.this::syncPlaybackState, 400);
            }
            @Override public void pause() {
                if (!audioLive) return;
                js("window.__swtvStop && __swtvStop()");
                ui.postDelayed(MainActivity.this::syncPlaybackState, 600);
            }
        });

        root = new FrameLayout(this);
        root.setBackgroundColor(Colors.BG);

        buildWebView();
        buildStationsPanel();

        setContentView(root);

        store = new StationStore(prefs());
        stations = store.load();
        showStations();
        // Launched by the installer's status callback after the old activity
        // had already gone (rare, but then this is where its answer arrives).
        boolean fromInstaller = updates.onNewIntent(getIntent());
        if (savedInstanceState == null && !fromInstaller && autoplayOn()) resumeLastStation();
    }

    /**
     * Start the last station playing behind the list, as a radio does when
     * it's switched on. The list stays on screen — this is the "play" half of
     * opening the app, not a jump into the station's player — so the viewer
     * still sees what is on and can pick something else.
     */
    private void resumeLastStation() {
        String last = lastStationUrl();
        if (last == null || indexOfUrl(last) < 0) return;
        currentUrl = last;
        loadStation(last);
        showTuning();
        refreshStationList();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        updates.onNewIntent(intent);
    }

    @Override
    protected void onResume() {
        super.onResume();
        updates.onResume();
        // A television left on the picker for days still hears of a new version.
        if (stationsVisible()) updates.autoCheck();
    }

    /* ------------------------------------------------------------------ */
    /* Views                                                               */
    /* ------------------------------------------------------------------ */

    private void buildWebView() {
        // TVs report a phone-ish density, so the player would see a cramped CSS
        // viewport and render its compact layout. Give the WebView a context
        // whose density puts the viewport just past the skins' 760px min-height
        // breakpoint — they then use their roomier desktop layout, themes
        // untouched. On 16:9 this works out to about 1366x768.
        DisplayMetrics dm = new DisplayMetrics();
        getWindowManager().getDefaultDisplay().getRealMetrics(dm);
        int wideDpi = Math.max(120, Math.round(160f * dm.heightPixels / TARGET_CSS_HEIGHT));
        Configuration cfg = new Configuration(getResources().getConfiguration());
        cfg.densityDpi = wideDpi;
        Context webCtx = createConfigurationContext(cfg);

        web = new WebView(webCtx);
        web.setBackgroundColor(Colors.BG);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE);
        s.setCacheMode(WebSettings.LOAD_DEFAULT);
        // Stations are arbitrary user-entered URLs, so treat every page as
        // untrusted: it gets no route to the device's filesystem or to other
        // apps' content providers. Nothing here needs any of that — the player
        // is pure http(s) — so switching them off costs no functionality.
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        s.setAllowFileAccessFromFileURLs(false);
        s.setAllowUniversalAccessFromFileURLs(false);
        s.setGeolocationEnabled(false);
        s.setSaveFormData(false);

        helperJs = readAsset("tvhelper.js");
        if (helperJs == null) {
            // Without it there is no D-pad navigation, no keyboard gate and
            // none of the __swtv* hooks the shell calls — a mouse-driven page
            // on a device with no mouse. It failed silently before, which is
            // an unhelpful way to present a broken build.
            Toast.makeText(this,
                    "Wave TV's remote-control layer is missing from this build — "
                            + "the D-pad won't work in the player",
                    Toast.LENGTH_LONG).show();
        }
        web.addJavascriptInterface(new Bridge(), "WaveTV");

        web.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageStarted(WebView view, String url, android.graphics.Bitmap favicon) {
                // loadFailed is reset by loadStation, not here: an HTTP error
                // (onReceivedHttpError) arrives with the response headers,
                // before this fires for the error page's commit, and clearing
                // it here took a 502 page for a working player.
                //
                // A form POST never passes shouldOverrideUrlLoading, so it is
                // the one way a page could take the main frame off the station.
                // Catch it at commit instead, before anything is injected.
                if (currentUrl != null && url != null && !url.startsWith("about:")
                        && !isStationHost(StationStore.hostOf(url))) {
                    view.stopLoading();
                    loadFailed = true;
                    showLoadError("The station's page tried to send the player to another site, so it was stopped.");
                }
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                if (currentUrl == null || (url != null && url.startsWith("about:"))) {
                    pageLoaded = false; // the blank page left behind by removing the tuned station
                    return;
                }
                pageLoaded = true;
                if (loadFailed) {
                    // This is the server's error page, not the player. Don't
                    // inject the remote layer or try to auto-tune into it.
                    return;
                }
                if (freshStationLoad) {
                    freshStationLoad = false;
                    // Tuning a station is a fresh start, not a step in a
                    // browsing session. Each Retry from the error dialog
                    // otherwise left another history entry, and BACK's
                    // canGoBack() branch then walked back through the failed
                    // attempts one at a time instead of reaching the picker.
                    // Cleared only for the station's own load, so moving
                    // around within the station still has somewhere to go back
                    // to.
                    view.clearHistory();
                }
                if (helperJs != null) {
                    js("window.__swtvBridgeKey=" + jsString(bridgeKey) + ";\n" + helperJs);
                }
                // Picking a station is the "play" gesture — dismiss the player's
                // tap-to-tune gate rather than making the viewer find it.
                js("window.__swtvAutoTuneIn && __swtvAutoTuneIn()");
                // Then pick up the resulting state so the sleep countdown starts
                // from when sound actually begins.
                ui.postDelayed(MainActivity.this::syncPlaybackState, 3500);
                // Adopt this station's colours for the picker. A per-show theme
                // override can take longer than any fixed delay to actually land
                // (it's fetched over the network and diffed against whichever
                // show is on air), so rather than guess a wait, keep re-sampling
                // in the background for as long as this station is loaded —
                // startPalettePoll reschedules itself and simply stops mattering
                // once the reading is settled.
                ui.removeCallbacks(palettePoll);
                resetPalettePoll(); // a new page is a new answer
                ui.postDelayed(palettePoll, 800);
            }

            /**
             * A network-level failure of the page itself.
             *
             * Everything arriving here is already the player's own failure
             * rather than a sub-resource's: on API 23+ the framework reaches
             * this through the WebResourceRequest overload, whose default
             * implementation forwards only when request.isForMainFrame(), and
             * below that it is only called for the main frame anyway.
             *
             * The old guard compared failingUrl against view.getUrl(), which
             * during a failed navigation is still the LAST COMMITTED page —
             * the previous station, or null on the first load of the session.
             * Whenever it didn't match, the error was dropped: loadFailed
             * stayed false, and onPageFinished then took the browser's error
             * page for a healthy player, injected the remote layer into it and
             * tried to auto-tune it. No dialog, and a station that looked live.
             */
            @Override
            public void onReceivedError(WebView view, int errorCode, String description, String failingUrl) {
                // Still worth one check, but against the station we are trying
                // to reach rather than against whatever is currently committed:
                // an error for some other host is not this station failing.
                if (failingUrl != null && currentUrl != null
                        && !isStationHost(StationStore.hostOf(failingUrl))) {
                    return;
                }
                loadFailed = true;
                showLoadError(description == null
                        ? "The station could not be reached." : description);
            }

            /**
             * A reachable server that answers with an error status — 502 while
             * the station is down behind a reverse proxy, 503, 404, and so on.
             * onReceivedError above never fires for these: the request
             * succeeded at the network level, so without this the shell would
             * treat a gateway error page as a perfectly good player.
             */
            @Override
            public void onReceivedHttpError(WebView view,
                                            android.webkit.WebResourceRequest request,
                                            android.webkit.WebResourceResponse errorResponse) {
                if (request == null || !request.isForMainFrame()) return; // ignore sub-resources
                loadFailed = true;
                int code = errorResponse != null ? errorResponse.getStatusCode() : 0;
                showLoadError(code == 502 || code == 503
                        ? "The station's server answered " + code + " — it's likely still starting up."
                        : "The station's server answered HTTP " + code + ".");
            }

            /**
             * Refuse to load anything but the tuned station in the main frame.
             *
             * Everything this shell hands the page is scoped to the station it
             * was asked to load: the WaveTV bridge, the injected remote layer,
             * autoplay without a user gesture, cleartext HTTP, and a stored
             * password. A page that walked the main frame somewhere else would
             * inherit the lot. There is nothing to browse to on a television,
             * so off-origin main-frame navigation is simply declined.
             */
            @Override
            public boolean shouldOverrideUrlLoading(WebView view,
                                                    android.webkit.WebResourceRequest request) {
                if (request == null || !request.isForMainFrame()) return false;
                return blockOffStation(request.getUrl() == null ? null
                        : request.getUrl().toString());
            }

            /** API 22-23 has no request object here; those call this instead. */
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, String url) {
                return blockOffStation(url);
            }

            /**
             * The WebView's renderer crashed or was killed for memory — common
             * on 1 GB Fire TV sticks. Returning false here, the default, takes
             * the whole app down with it. Instead: replace the WebView and go
             * back to the picker, where picking the station again recovers.
             */
            @Override
            public boolean onRenderProcessGone(WebView view,
                                               android.webkit.RenderProcessGoneDetail detail) {
                if (view != web) return true; // an old one, already replaced
                ui.post(MainActivity.this::recoverFromRendererLoss);
                return true;
            }

            @Override
            public void onReceivedHttpAuthRequest(WebView view,
                                                  android.webkit.HttpAuthHandler handler,
                                                  String host, String realm) {
                // `host` is whoever is actually challenging, which is not
                // necessarily the station: any sub-resource can raise a 401.
                // Answering one with the station's credential would hand the
                // password to a third party, and prompting for a fresh one
                // under this app's own "STATION IS LOCKED" heading would be a
                // convincing place to phish it. Anything that isn't the
                // station we tuned is refused rather than answered.
                if (!isStationHost(host)) {
                    handler.cancel();
                    return;
                }
                // Reuse a stored credential silently; otherwise ask. useHttpAuthUsernamePassword
                // is false on a retry, which means the stored one was rejected.
                String saved = currentUrl == null ? null : store.savedAuth(currentUrl);
                if (saved != null && handler.useHttpAuthUsernamePassword()) {
                    try {
                        String[] parts = new String(android.util.Base64.decode(saved,
                                android.util.Base64.NO_WRAP), StandardCharsets.UTF_8).split(":", 2);
                        if (parts.length == 2) { handler.proceed(parts[0], parts[1]); return; }
                    } catch (Exception ignored) {}
                }
                if (saved != null) store.forgetAuth(currentUrl);
                promptForCredentials(handler, currentUrl);
            }
        });

        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onPermissionRequest(PermissionRequest request) {
                request.deny();
            }
        });

        // Index 0: under the picker, also when rebuilt after a renderer loss.
        root.addView(web, 0, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
    }

    /** Fresh LayoutParams per call — header chips need their own instance, not a shared one. */
    private LinearLayout.LayoutParams headerChipLp() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.rightMargin = dp(10);
        return lp;
    }

    private void buildStationsPanel() {
        stationsPanel = new LinearLayout(this);
        stationsPanel.setOrientation(LinearLayout.VERTICAL);
        stationsPanel.setBackgroundColor(Colors.BG);
        stationsPanel.setPadding(dp(60), dp(30), dp(60), dp(22));

        // Masthead: wordmark on the left; on the right a row of icons, the
        // focused one named in words beside them.
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);

        titleView = new TextView(this);
        titleView.setText("WAVE TV");
        titleView.setTextColor(Colors.INK);
        titleView.setTextSize(29);
        titleView.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
        titleView.setLetterSpacing(0.06f);
        header.addView(titleView, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        // What the icon under the remote does, written out beside the icons.
        // The buttons themselves never change size, so nothing in the row
        // shifts as the remote moves along it.
        headerCaption = new TextView(this);
        headerCaption.setTextSize(11);
        headerCaption.setLetterSpacing(0.16f);
        headerCaption.setTypeface(Typeface.MONOSPACE);
        headerCaption.setSingleLine(true);
        headerCaption.setGravity(Gravity.END);
        LinearLayout.LayoutParams captionLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        captionLp.rightMargin = dp(16);
        header.addView(headerCaption, captionLp);

        updateChip = buildChip("UPDATE READY", v -> updates.offerKnown());
        updateDot = new GradientDrawable();
        updateDot.setShape(GradientDrawable.OVAL);
        updateDot.setSize(dp(6), dp(6));
        updateChip.setCompoundDrawablesWithIntrinsicBounds(updateDot, null, null, null);
        updateChip.setCompoundDrawablePadding(dp(8));
        updateChip.setVisibility(View.GONE);
        header.addView(updateChip, headerChipLp());

        // The masthead's controls are marks — +, a calendar, the theme's sun /
        // moon / broadcast, a clock, a gear — and the caption beside them says
        // what the one under the remote is ("SHOWS & SCHEDULE",
        // "THEME · DARK"), so nothing needs decoding. Settings carries theme
        // and sleep too, for whoever looks there first.
        addChip = buildChip("", v -> showStationDialog(null));
        iconChip(addChip, new ThemeGlyph(dp(14), ThemeGlyph.PLUS), () -> "ADD STATION");
        header.addView(addChip, headerChipLp());

        showsChip = buildChip("", v -> showShows());
        iconChip(showsChip, new ThemeGlyph(dp(14), ThemeGlyph.CALENDAR), () -> "SHOWS & SCHEDULE");
        header.addView(showsChip, headerChipLp());

        themeGlyph = new ThemeGlyph(dp(14));
        themeChip = buildChip("", v -> cycleTheme());
        iconChip(themeChip, themeGlyph, this::themeChipLabel);
        refreshThemeChip();
        header.addView(themeChip, headerChipLp());

        sleepChip = buildChip("", v -> showSleepDialog());
        iconChip(sleepChip, new ThemeGlyph(dp(14), ThemeGlyph.CLOCK), this::sleepChipLabel);
        header.addView(sleepChip, headerChipLp());

        settingsChip = buildChip("", v -> showSettings(null));
        iconChip(settingsChip, new ThemeGlyph(dp(14), ThemeGlyph.GEAR), () -> "SETTINGS");
        header.addView(settingsChip, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout.LayoutParams headerLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        headerLp.bottomMargin = dp(16);
        stationsPanel.addView(header, headerLp);
        refreshUpdateChip();

        // Masthead separator as a newspaper double rule — a heavy line, a gap,
        // then a hairline.
        accentRule = new View(this);
        accentRule.setBackgroundColor(Colors.VERMILION);
        stationsPanel.addView(accentRule, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(2)));

        hairRule = new View(this);
        LinearLayout.LayoutParams hairLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(1));
        hairLp.topMargin = dp(3);
        stationsPanel.addView(hairRule, hairLp);

        // The list and the now-playing panel side by side. The panel has more
        // of the width than it used to: most people keep one or two stations,
        // so the list never needed two thirds of the screen, and the panel is
        // where the song actually is.
        bodyRow = new LinearLayout(this);
        bodyRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams bodyLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f);
        bodyLp.topMargin = dp(16);
        stationsPanel.addView(bodyRow, bodyLp);

        listColumn = new LinearLayout(this);
        listColumn.setOrientation(LinearLayout.VERTICAL);
        bodyRow.addView(listColumn, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.MATCH_PARENT, 1.35f));

        stationsListView = new ListView(this);
        stationsListView.setBackgroundColor(Colors.BG);
        // Rows are cards with a gap between them, not lines under a rule.
        stationsListView.setDivider(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
        stationsListView.setDividerHeight(dp(8));
        // The focus ring is drawn over the row, so the tuned row's own fill
        // and accent edge still show inside it: where you are and what is
        // playing are two separate marks that can sit on the same row.
        stationsListView.setDrawSelectorOnTop(true);
        stationsListView.setPadding(dp(4), dp(4), dp(4), dp(4));
        stationsListView.setClipToPadding(false);
        stationsAdapter = new StationAdapter();
        stationsListView.setAdapter(stationsAdapter);
        stationsListView.setOnItemClickListener((parent, view, pos, id) -> openStation(pos));
        stationsListView.setOnItemLongClickListener((parent, view, pos, id) -> {
            showStationOptions(pos);
            return true;
        });

        listColumn.addView(stationsListView, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        // First run: the address field itself, rather than a line telling the
        // viewer to go and find a button that opens a dialog with the field in.
        firstRunView = buildFirstRun();
        listColumn.addView(firstRunView, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        stationsListView.setEmptyView(firstRunView);

        // --- now-playing panel (right column) -----------------------------
        npPanel = new LinearLayout(this);
        npPanel.setOrientation(LinearLayout.VERTICAL);
        npBgDrawable = new GradientDrawable();
        npBgDrawable.setColor(Color.TRANSPARENT);
        npBgDrawable.setStroke(dp(1), Color.argb(45, 243, 239, 230));
        npPanel.setBackground(npBgDrawable);
        npPanel.setPadding(dp(20), dp(18), dp(20), dp(18));
        LinearLayout.LayoutParams npPanelLp = new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.MATCH_PARENT, 1f);
        npPanelLp.leftMargin = dp(28);
        bodyRow.addView(npPanel, npPanelLp);

        // 1. Caption row: the pulsing lamp and NOW PLAYING on the left, the DJ
        //    on the right, over a hairline.
        LinearLayout labelRow = new LinearLayout(this);
        labelRow.setOrientation(LinearLayout.HORIZONTAL);
        labelRow.setGravity(Gravity.CENTER_VERTICAL);
        labelRow.setPadding(0, 0, 0, dp(10));

        onAirDot = new View(this);
        GradientDrawable dot = new GradientDrawable();
        dot.setShape(GradientDrawable.OVAL);
        dot.setColor(Colors.VERMILION);
        onAirDot.setBackground(dot);
        onAirDot.setVisibility(View.INVISIBLE);
        LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams(dp(6), dp(6));
        dotLp.rightMargin = dp(8);
        labelRow.addView(onAirDot, dotLp);

        onAirPulse = android.animation.ObjectAnimator.ofFloat(onAirDot, "alpha", 1f, 0.3f);
        onAirPulse.setDuration(1150);
        onAirPulse.setRepeatCount(android.animation.ValueAnimator.INFINITE);
        onAirPulse.setRepeatMode(android.animation.ValueAnimator.REVERSE);

        npLabel = new TextView(this);
        npLabel.setText("NOW PLAYING");
        npLabel.setTextColor(Colors.VERMILION);
        npLabel.setTextSize(11);
        npLabel.setTypeface(Typeface.MONOSPACE);
        npLabel.setLetterSpacing(0.24f);
        npLabel.setSingleLine(true);
        labelRow.addView(npLabel);

        // Show/DJ, when the station's API names one. GONE otherwise — nothing
        // here is scraped off the page to fill it in.
        npShowName = new TextView(this);
        npShowName.setTextSize(11);
        npShowName.setTypeface(Typeface.MONOSPACE);
        npShowName.setLetterSpacing(0.16f);
        npShowName.setSingleLine(true);
        npShowName.setEllipsize(android.text.TextUtils.TruncateAt.END);
        npShowName.setGravity(Gravity.END);
        npShowName.setVisibility(View.GONE);
        npShowRow = npShowName;
        LinearLayout.LayoutParams showLp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        showLp.leftMargin = dp(12);
        labelRow.addView(npShowName, showLp);

        npPanel.addView(labelRow, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        npCaptionRule = new View(this);
        npPanel.addView(npCaptionRule, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(1)));

        // 2. Cover beside the words, so the panel's extra width goes to a
        //    bigger title rather than to air either side of a centred square.
        LinearLayout artRow = new LinearLayout(this);
        artRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams artRowLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        artRowLp.topMargin = dp(16);
        npPanel.addView(artRow, artRowLp);

        npArt = new android.widget.ImageView(this);
        npArt.setScaleType(android.widget.ImageView.ScaleType.CENTER_CROP);
        artBgDrawable = new GradientDrawable();
        artBgDrawable.setColor(Color.rgb(34, 30, 27));
        artBgDrawable.setStroke(dp(1), Color.argb(38, 243, 239, 230));
        npArt.setBackground(artBgDrawable);
        npArt.setClipToOutline(true);
        artRow.addView(npArt, new LinearLayout.LayoutParams(dp(118), dp(118)));

        LinearLayout words = new LinearLayout(this);
        words.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams wordsLp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        wordsLp.leftMargin = dp(16);
        artRow.addView(words, wordsLp);

        nowPlayingText = new TextView(this);
        nowPlayingText.setText("nothing tuned yet");
        nowPlayingText.setTextColor(Colors.INK);
        nowPlayingText.setTextSize(19);
        Type.proseBold(nowPlayingText);
        nowPlayingText.setMaxLines(2);
        nowPlayingText.setEllipsize(android.text.TextUtils.TruncateAt.END);
        words.addView(nowPlayingText);

        npArtist = new TextView(this);
        npArtist.setText("pick a station to tune in");
        npArtist.setTextColor(Colors.MUTED);
        npArtist.setTextSize(15);
        Type.prose(npArtist);
        npArtist.setMaxLines(2);
        npArtist.setEllipsize(android.text.TextUtils.TruncateAt.END);
        npArtist.setPadding(0, dp(6), 0, 0);
        words.addView(npArtist);

        npAlbum = new TextView(this);
        npAlbum.setTextSize(11);
        npAlbum.setTypeface(Typeface.MONOSPACE);
        npAlbum.setMaxLines(2);
        npAlbum.setEllipsize(android.text.TextUtils.TruncateAt.END);
        npAlbum.setPadding(0, dp(6), 0, 0);
        words.addView(npAlbum);

        // 3. Everything below is pinned to the bottom of the panel.
        View spacer = new View(this);
        npPanel.addView(spacer, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        npFootRule = new View(this);
        npPanel.addView(npFootRule, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(1)));

        // 4. Foot: transport, what it is playing and for how long, the meter.
        LinearLayout footRow = new LinearLayout(this);
        footRow.setOrientation(LinearLayout.HORIZONTAL);
        footRow.setGravity(Gravity.CENTER_VERTICAL);
        footRow.setPadding(0, dp(12), 0, 0);

        playButton = buildPlayButton(dp(40), 15f);
        LinearLayout.LayoutParams pbLp = new LinearLayout.LayoutParams(dp(40), dp(40));
        pbLp.rightMargin = dp(12);
        footRow.addView(playButton, pbLp);

        LinearLayout footText = new LinearLayout(this);
        footText.setOrientation(LinearLayout.VERTICAL);

        npStation = new TextView(this);
        npStation.setTextSize(12);
        npStation.setTypeface(Typeface.MONOSPACE);
        npStation.setSingleLine(true);
        npStation.setEllipsize(android.text.TextUtils.TruncateAt.END);
        footText.addView(npStation);

        npStatus = new TextView(this);
        npStatus.setTextSize(11);
        npStatus.setTypeface(Typeface.MONOSPACE);
        npStatus.setSingleLine(true);
        npStatus.setEllipsize(android.text.TextUtils.TruncateAt.END);
        npStatus.setPadding(0, dp(2), 0, 0);
        footText.addView(npStatus);

        footRow.addView(footText, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        panelMeter = new LevelMeter(this, dp(3), dp(3));
        footRow.addView(panelMeter,
                new LinearLayout.LayoutParams(panelMeter.intrinsicWidth(), dp(24)));

        npPanel.addView(footRow, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // --- footer -------------------------------------------------------
        npRule = new View(this);
        LinearLayout.LayoutParams npRuleLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(1));
        npRuleLp.topMargin = dp(16);
        stationsPanel.addView(npRule, npRuleLp);

        LinearLayout footer = new LinearLayout(this);
        footer.setOrientation(LinearLayout.HORIZONTAL);
        footer.setGravity(Gravity.CENTER_VERTICAL);
        footer.setPadding(0, dp(9), 0, 0);

        noteView = footLabel("a community player for Subwave stations", 0f);
        footer.addView(noteView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // The legend takes the space between the two ends and centres itself
        // in it, so the note — the line that says what this is — is
        // never the part cut off. It doesn't promise MENU: the Google TV
        // Streamer's remote has none.
        footHint = footLabel("OK TUNE IN · HOLD OK FOR OPTIONS · BACK TWICE TO EXIT", 0.08f);
        footHint.setGravity(Gravity.CENTER_HORIZONTAL);
        LinearLayout.LayoutParams hintLp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        hintLp.leftMargin = dp(16);
        hintLp.rightMargin = dp(16);
        footer.addView(footHint, hintLp);

        footVersion = footLabel(appVersion(), 0f);
        footer.addView(footVersion, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        stationsPanel.addView(footer, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        stationsPanel.setVisibility(View.GONE);
        root.addView(stationsPanel, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        // Paint once up front from the saved mode. Without this a remembered
        // Dark choice would only ever match because the views happen to be
        // constructed in those colours — an accident, not a guarantee.
        if (THEME_LIGHT.equals(themeMode())) palette = Palette.LIGHT;
        applyPalette();
        applyPaletteToRows();
    }

    /* ---- first run ---------------------------------------------------- */

    private LinearLayout buildFirstRun() {
        LinearLayout v = new LinearLayout(this);
        v.setOrientation(LinearLayout.VERTICAL);
        v.setGravity(Gravity.CENTER_VERTICAL);
        v.setPadding(dp(4), 0, dp(12), dp(24));

        firstRunTitle = new TextView(this);
        firstRunTitle.setText("Add your station");
        firstRunTitle.setTextSize(28);
        Type.proseBold(firstRunTitle);
        v.addView(firstRunTitle);

        firstRunBody = new TextView(this);
        firstRunBody.setText("Type the address you open your Subwave station at. "
                + "Wave TV fills in the name for you.");
        firstRunBody.setTextSize(14);
        Type.prose(firstRunBody);
        firstRunBody.setLineSpacing(dp(3), 1f);
        firstRunBody.setPadding(0, dp(10), 0, 0);
        v.addView(firstRunBody);

        firstRunCaption = new TextView(this);
        firstRunCaption.setText("STATION ADDRESS");
        firstRunCaption.setTextSize(11);
        Type.data(firstRunCaption);
        firstRunCaption.setLetterSpacing(0.16f);
        firstRunCaption.setPadding(0, dp(20), 0, dp(8));
        v.addView(firstRunCaption);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        firstRunField = dlgField("radio.example.com  or  192.168.1.x:7700");
        firstRunField.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_GO);
        firstRunField.setOnEditorActionListener((tv, actionId, ev) -> {
            boolean go = actionId == android.view.inputmethod.EditorInfo.IME_ACTION_GO
                    || actionId == android.view.inputmethod.EditorInfo.IME_ACTION_DONE
                    || (ev != null && ev.getKeyCode() == KeyEvent.KEYCODE_ENTER
                            && ev.getAction() == KeyEvent.ACTION_DOWN);
            if (go) { tuneFirstStation(); return true; }
            return false;
        });
        row.addView(firstRunField, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        android.widget.Button tune = buildChip("TUNE IN", v2 -> tuneFirstStation());
        tune.setPadding(dp(18), dp(11), dp(18), dp(11));
        LinearLayout.LayoutParams tuneLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tuneLp.leftMargin = dp(10);
        row.addView(tune, tuneLp);
        v.addView(row);

        firstRunHint = new TextView(this);
        firstRunHint.setText("Press OK to open the keyboard. You can add more stations later "
                + "with + ADD STATION.");
        firstRunHint.setTextSize(12);
        Type.prose(firstRunHint);
        firstRunHint.setLineSpacing(dp(2), 1f);
        firstRunHint.setPadding(0, dp(12), 0, 0);
        v.addView(firstRunHint);
        return v;
    }

    /**
     * Save what was typed on the first-run screen and tune straight in.
     * A typed scheme is honoured; without one, an address that looks like
     * it's on the home network gets http (LAN stations rarely have a
     * certificate) and anything else https.
     */
    private void tuneFirstStation() {
        String typed = firstRunField.getText().toString().trim();
        boolean https;
        if (typed.regionMatches(true, 0, "https://", 0, 8)) https = true;
        else if (typed.regionMatches(true, 0, "http://", 0, 7)) https = false;
        else https = !StationStore.looksLocal(typed);
        String host = typed.replaceFirst("(?i)^https?://", "");
        String problem = StationStore.addressProblem(host);
        if (problem != null) {
            Toast.makeText(this, problem, Toast.LENGTH_SHORT).show();
            return;
        }
        hideKeyboardFrom(firstRunField);
        firstRunField.setText("");
        saveStation(null, "", host, https);
        openStation(stations.size() - 1);
    }


    /* ------------------------------------------------------------------ */
    /* Station colour scheme                                               */
    /* ------------------------------------------------------------------ */

    /**
     * A square transport button. There are two — one in the now-playing panel,
     * one in the minimal strip — and only ever one on screen, but both are
     * built up front so toggling minimal mode never has to re-parent a focused
     * view. The base glyph size rides along on the tag so the pause mark, which
     * is wider than the play mark, can step down without a table of sizes.
     */
    private android.widget.Button buildPlayButton(int sizePx, float glyphSp) {
        final android.widget.Button b = new android.widget.Button(this);
        b.setText("▶");
        b.setTextSize(glyphSp);
        b.setTag(glyphSp);
        b.setAllCaps(false);
        b.setTextColor(Colors.INK);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        b.setPadding(0, 0, 0, 0);
        b.setGravity(Gravity.CENTER);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Colors.withAlpha(Colors.VERMILION, 56));
        bg.setStroke(dp(2), Colors.VERMILION);
        b.setBackground(bg);
        b.setOnFocusChangeListener((v, has) -> stylePlayButton(b, has));
        b.setOnClickListener(v -> togglePlayFromList());
        playButtons.add(b);
        playBgs.put(b, bg);
        return b;
    }

    private void stylePlayButton(android.widget.Button b, boolean focused) {
        GradientDrawable bg = playBgs.get(b);
        if (bg == null) return;
        // The same treatment as every other control: lit only under the
        // remote. At rest it was ringed in the accent, which on the first-run
        // screen made it look selected alongside the address field.
        if (focused) {
            Sheet.focusLook(this, b, bg, palette.bg, palette);
        } else {
            bg.setColor(Colors.blend(palette.bg, palette.accent, 0.18f));
            bg.setStroke(0, Color.TRANSPARENT);
            b.setTextColor(palette.ink);
        }
    }

    private void stylePlayButtons() {
        for (android.widget.Button b : playButtons) stylePlayButton(b, b.hasFocus());
    }

    /** One of the three footer captions: small, quiet, monospace. */
    private TextView footLabel(String text, float letterSpacing) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(10);
        t.setTypeface(Typeface.MONOSPACE);
        t.setTextColor(Colors.withAlpha(Colors.MUTED, 150));
        if (letterSpacing > 0) t.setLetterSpacing(letterSpacing);
        t.setSingleLine(true);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        return t;
    }

    /** The level meter claims that sound is coming out, so it runs only while it is. */
    private void setMetersRunning(boolean running) {
        if (panelMeter != null) panelMeter.setRunning(running);
    }

    /* ---- the station list --------------------------------------------- */

    /** The views of one list row, held so a rebind doesn't rebuild them. */
    private static class Row {
        final LinearLayout view;
        final TextView num, name, detail, status;
        final View dot;
        Row(LinearLayout view, TextView num, TextView name, TextView detail,
            View dot, TextView status) {
            this.view = view;
            this.num = num;
            this.name = name;
            this.detail = detail;
            this.dot = dot;
            this.status = status;
        }
    }

    /** Everything about a row that doesn't change between stations. */
    private Row buildRow() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(16), dp(12), dp(18), dp(12));
        row.setMinimumHeight(dp(66));

        TextView num = new TextView(this);
        num.setTextSize(11);
        num.setTypeface(Typeface.MONOSPACE);
        row.addView(num, new LinearLayout.LayoutParams(dp(34),
                ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout names = new LinearLayout(this);
        names.setOrientation(LinearLayout.VERTICAL);
        row.addView(names, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView name = new TextView(this);
        name.setTextSize(18);
        name.setSingleLine(true);
        name.setEllipsize(android.text.TextUtils.TruncateAt.END);
        name.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
        names.addView(name);

        // What the row is doing, under its name: the song on the tuned
        // station, or why a station isn't answering. Nothing on a row that is
        // simply available — a line of "ready" under every name is noise.
        TextView detail = new TextView(this);
        detail.setTextSize(12);
        detail.setTypeface(Typeface.MONOSPACE);
        detail.setSingleLine(true);
        detail.setEllipsize(android.text.TextUtils.TruncateAt.END);
        detail.setPadding(0, dp(3), 0, 0);
        names.addView(detail);

        TextView status = new TextView(this);
        status.setTextSize(11);
        status.setTypeface(Typeface.MONOSPACE);
        status.setLetterSpacing(0.16f);
        status.setGravity(Gravity.END);
        status.setSingleLine(true);
        LinearLayout.LayoutParams statusLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        statusLp.leftMargin = dp(12);
        row.addView(status, statusLp);

        // The lamp: filled green for a station that answers, an empty ring
        // for one that doesn't — a difference of shape as well as colour,
        // so it reads for anyone who can't tell the colours apart.
        View dot = new View(this);
        LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams(dp(8), dp(8));
        dotLp.leftMargin = dp(10);
        row.addView(dot, dotLp);

        Row r = new Row(row, num, name, detail, dot, status);
        row.setTag(r);
        return r;
    }

    /**
     * The station list, read straight from `stations`. Rows are recycled
     * rather than rebuilt, so holding a direction on the D-pad doesn't
     * allocate a row's worth of views per step.
     */
    private class StationAdapter extends android.widget.BaseAdapter {
        @Override public int getCount() { return stations.size(); }
        @Override public Station getItem(int position) { return stations.get(position); }
        @Override public long getItemId(int position) { return position; }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            Row r = convertView != null ? (Row) convertView.getTag() : buildRow();
            Station st = stations.get(position);
            boolean tuned = st.url.equals(currentUrl);
            boolean offline = unreachable.contains(st.url);

            r.view.setBackground(tuned ? tunedRowBg() : rowBg());

            r.num.setText(String.format(Locale.US, "%02d", position + 1));
            r.num.setTextColor(tuned ? tunedInk() : Colors.withAlpha(palette.muted, 160));

            // Name, never the address: a private station's address is worth
            // keeping out of a screenshot of this screen. It stays reachable
            // via hold-OK > Edit.
            r.name.setText(st.name);
            r.name.setTextColor(offline ? palette.muted : palette.ink);

            String detail = offline ? "can't reach it right now"
                    : tuned && !tunedTrackLine.isEmpty() ? tunedTrackLine : "";
            r.detail.setText(detail);
            r.detail.setTextColor(palette.muted);
            r.detail.setVisibility(detail.isEmpty() ? View.GONE : View.VISIBLE);

            r.status.setText(offline ? "OFFLINE" : tuned ? (audioLive ? "PLAYING" : "TUNED") : "");
            r.status.setTextColor(offline ? palette.muted : palette.ink);

            GradientDrawable lamp = new GradientDrawable();
            lamp.setShape(GradientDrawable.OVAL);
            if (offline) {
                lamp.setColor(Color.TRANSPARENT);
                lamp.setStroke(dp(2), palette.muted);
            } else {
                lamp.setColor(ON_AIR_GREEN);
            }
            r.dot.setBackground(lamp);
            return r.view;
        }
    }

    /**
     * The lamp on a station that is answering. A literal green, and the only
     * one in the app: it is the single piece of colour here that means a fact
     * about the world rather than a brand, and a station's accent — which this
     * would otherwise be drawn from — is just as likely to be red.
     */
    private static final int ON_AIR_GREEN = Color.rgb(63, 174, 106);

    /**
     * The accent as it reads on the tuned row: the legible accent walked most
     * of the way to the ink, so it says "this one" without competing with the
     * station names it sits beside.
     */
    private int tunedInk() {
        return Colors.blend(palette.accentText, palette.ink, 0.6f);
    }

    /** A row at rest: a card one step off the page. */
    private android.graphics.drawable.Drawable rowBg() {
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(palette.surface);
        bg.setCornerRadius(dp(4));
        return bg;
    }

    /**
     * The tuned row: a solid accent rule down its leading edge with a tinted
     * panel beside it. This marks what is PLAYING; where the remote is gets
     * the ring (rowSelector), so the two never have to share one mark.
     *
     * Built by stacking rather than insetting from the right, because that
     * would need the row's width: the accent fills the whole bounds and the
     * opaque panel is inset from the left, so the accent only shows in the
     * strip the panel doesn't cover.
     */
    private android.graphics.drawable.Drawable tunedRowBg() {
        GradientDrawable edge = new GradientDrawable();
        edge.setColor(palette.accent);
        GradientDrawable panel = new GradientDrawable();
        panel.setColor(Colors.blend(palette.bg, palette.accent, 40 / 255f));
        float r = dp(4);
        panel.setCornerRadii(new float[]{0, 0, r, r, r, r, 0, 0});
        android.graphics.drawable.LayerDrawable sel =
                new android.graphics.drawable.LayerDrawable(
                        new android.graphics.drawable.Drawable[]{edge, panel});
        sel.setLayerInset(1, dp(4), 0, 0, 0);
        return sel;
    }

    /**
     * Where the remote is: a ring in the accent, drawn over the row — but only
     * while the list actually has the remote. A ListView draws its selector
     * whenever a row is selected, focused or not, so a plain drawable here
     * left a ring on the list while a masthead chip was lit too: two things
     * claiming to be under the remote at once. The list's own drawable state
     * reaches the selector, so a state list can tell.
     */
    private android.graphics.drawable.Drawable rowSelector() {
        GradientDrawable ring = new GradientDrawable();
        ring.setColor(Color.TRANSPARENT);
        ring.setStroke(dp(3), palette.accent);
        // Two radii in the app, by size rather than by accident: small
        // controls are dp(4), the large surfaces a viewer reads into - rows
        // and fields - are dp(6). This ring was the only dp(5).
        ring.setCornerRadius(dp(6));
        android.graphics.drawable.StateListDrawable sel =
                new android.graphics.drawable.StateListDrawable();
        sel.addState(new int[]{android.R.attr.state_focused}, ring);
        sel.addState(new int[]{}, new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
        return sel;
    }

    /**
     * "Title — Artist" for the tuned station's row, or empty. Kept apart from
     * the panel's views so the row can be rebound at any time without
     * reaching into them.
     */
    private String tunedTrackLine = "";

    private void setTunedTrackLine(String line) {
        if (line == null) line = "";
        if (line.equals(tunedTrackLine)) return;
        tunedTrackLine = line;
        if (stationsVisible()) stationsAdapter.notifyDataSetChanged();
    }

    /**
     * Paint the picker from the current palette. Called every frame of the
     * cross-fade, so it deliberately leaves the list rows alone — rebuilding
     * them at 60fps would drop the viewer's D-pad selection mid-animation.
     * applyPaletteToRows() handles those once the fade settles.
     */
    private void applyPalette() {
        stationsPanel.setBackgroundColor(palette.bg);
        stationsListView.setBackgroundColor(palette.bg);

        titleView.setTextColor(palette.ink);
        if (headerCaption != null) headerCaption.setTextColor(palette.accentText);
        accentRule.setBackgroundColor(palette.accent);
        if (firstRunTitle != null) {
            firstRunTitle.setTextColor(palette.ink);
            firstRunBody.setTextColor(palette.muted);
            firstRunCaption.setTextColor(palette.muted);
            firstRunHint.setTextColor(Colors.withAlpha(palette.muted, 170));
            firstRunField.setTextColor(palette.ink);
            firstRunField.setHintTextColor(Colors.withAlpha(palette.muted, 130));
            GradientDrawable fb = (GradientDrawable) firstRunField.getBackground();
            fb.setColor(Colors.blend(palette.bg, palette.ink, 0.06f));
            // 3dp focused, like every other control: this field was the one
            // straggler at 2dp, which read as a weaker ring on the very screen
            // a first-time viewer has to find the remote on.
            fb.setStroke(dp(firstRunField.hasFocus() ? 3 : 1), firstRunField.hasFocus()
                    ? palette.accent : Colors.withAlpha(palette.ink, 90));
        }
        if (updateDot != null) updateDot.setColor(palette.accent);

        // Every hairline on the screen comes off the ink, never a literal —
        // hardcoding the dark scheme's near-white here is what used to make the
        // light theme's rules invisible.
        int hair = Colors.withAlpha(palette.ink, 45);
        if (hairRule != null) hairRule.setBackgroundColor(hair);
        if (npRule != null) npRule.setBackgroundColor(hair);
        if (npCaptionRule != null) {
            npCaptionRule.setBackgroundColor(Colors.withAlpha(palette.ink, 35));
        }
        if (npFootRule != null) npFootRule.setBackgroundColor(Colors.withAlpha(palette.ink, 35));
        int footInk = Colors.withAlpha(palette.muted, 150);
        if (noteView != null) noteView.setTextColor(footInk);
        if (footHint != null) footHint.setTextColor(footInk);
        if (footVersion != null) footVersion.setTextColor(footInk);

        // The panel is an outline over the page, not a filled card.
        npBgDrawable.setColor(Color.TRANSPARENT);
        npBgDrawable.setStroke(dp(1), Colors.withAlpha(palette.ink, 45));
        int artFill = palette.surface;
        int artStroke = Colors.withAlpha(palette.ink, 38);
        artBgDrawable.setColor(artFill);
        artBgDrawable.setStroke(dp(1), artStroke);

        npLabel.setTextColor(palette.accentText);
        nowPlayingText.setTextColor(currentUrl == null ? palette.muted : palette.ink);
        npArtist.setTextColor(palette.muted);
        npAlbum.setTextColor(Colors.withAlpha(palette.muted, 153)); // 60%
        npStation.setTextColor(Colors.blend(palette.ink, palette.muted, 0.5f));
        npStatus.setTextColor(palette.muted);
        if (npShowName != null) npShowName.setTextColor(tunedInk());
        if (panelMeter != null) panelMeter.tint(palette.accent);
        ((GradientDrawable) onAirDot.getBackground()).setColor(palette.accent);

        stylePlayButtons();
        for (android.widget.Button c : chips) styleChip(c, c.hasFocus());
        // The settings page, if open, follows the fade too.
        if (settingsPanel != null) {
            settingsPanel.setBackgroundColor(palette.bg);
            restyleSettingButtons();
        }
    }

    /** The row-level colours, applied once rather than per animation frame. */
    private void applyPaletteToRows() {
        stationsListView.setSelector(rowSelector());
        stationsAdapter.notifyDataSetChanged();
    }

    /** Cross-fade to a new palette so the picker doesn't snap between schemes. */
    private void animateToPalette(final Palette target) {
        final Palette from = palette;
        if (from.matches(target)) return; // already wearing it
        if (!stationsVisible()) {
            // Nothing on screen to animate — this is the background poll
            // catching up. Jump straight there instead of ticking an invisible
            // 60fps fade.
            if (paletteAnim != null) paletteAnim.cancel();
            palette = target;
            applyPalette();
            applyPaletteToRows();
            if (settingsVisible()) showSettings(null); // repaint its text too
            if (showsVisible()) repaintShows();
            return;
        }
        if (paletteAnim != null) paletteAnim.cancel();
        final android.animation.ArgbEvaluator ev = new android.animation.ArgbEvaluator();
        paletteAnim = android.animation.ValueAnimator.ofFloat(0f, 1f);
        paletteAnim.setDuration(420);
        paletteAnim.addUpdateListener(a -> {
            float t = (float) a.getAnimatedValue();
            // Interpolate the derived colours too rather than re-deriving them
            // each frame. The five-argument constructor runs ensureContrast
            // twice, and each of those can walk twenty blend-and-measure steps
            // at six pow() calls apiece — a few thousand per 420ms fade, on a
            // device with none to spare. Both endpoints are legible by
            // construction and the frames between them last 16ms.
            palette = new Palette(
                    (int) ev.evaluate(t, from.bg, target.bg),
                    (int) ev.evaluate(t, from.ink, target.ink),
                    (int) ev.evaluate(t, from.muted, target.muted),
                    (int) ev.evaluate(t, from.accent, target.accent),
                    (int) ev.evaluate(t, from.surface, target.surface),
                    (int) ev.evaluate(t, from.accentText, target.accentText),
                    (int) ev.evaluate(t, from.onAccent, target.onAccent));
            applyPalette();
        });
        paletteAnim.addListener(new android.animation.AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(android.animation.Animator a) {
                palette = target;
                applyPalette();
                applyPaletteToRows();
                // Titles and rules on the settings page are drawn once; redraw
                // it in the settled colours, keeping the remote where it was.
                if (settingsVisible()) showSettings(null);
                if (showsVisible()) repaintShows();
            }
        });
        paletteAnim.start();
    }

    private String themeMode() {
        return prefs().getString(KEY_THEME_MODE, THEME_STATION);
    }

    /** Repaint for whichever scheme is selected. */
    private void refreshPalette() {
        resetPalettePoll(); // an explicit ask deserves a prompt answer
        String m = themeMode();
        if (THEME_DARK.equals(m)) { animateToPalette(Palette.DARK); return; }
        if (THEME_LIGHT.equals(m)) { animateToPalette(Palette.LIGHT); return; }
        fetchStationPalette();
    }

    private static final long PALETTE_POLL_MS = 6000;
    private static final long PALETTE_POLL_MAX_MS = 30_000;
    /**
     * How long until the next colour reading. Six seconds while the answer is
     * still moving, easing out to thirty once it has settled.
     *
     * The poll can't simply stop: a station re-themes itself when the show
     * changes, which happens on its own schedule with no signal to us. But a
     * show runs for an hour, so re-asking every six seconds for the whole of it
     * is a JavaScript round trip into the WebView six hundred times to learn
     * nothing. Backing off keeps the same worst case — a theme change is picked
     * up within half a minute — for a fraction of the work.
     */
    private long palettePollMs = PALETTE_POLL_MS;

    /** Back to a fast cadence: something happened that could change the answer. */
    private void resetPalettePoll() {
        palettePollMs = PALETTE_POLL_MS;
    }

    /**
     * Keeps re-sampling the loaded page's colours for as long as it's on
     * screen. There's no single moment a theme is guaranteed to have settled
     * (a per-show override applies after an async fetch+diff against whatever
     * show is on air), so instead of picking a delay, this just keeps
     * checking — animateToPalette's own early-return makes a correct reading
     * a no-op, so this costs nothing once the picker matches the page.
     */
    private final Runnable palettePoll = new Runnable() {
        @Override
        public void run() {
            if (pageLoaded && currentUrl != null && THEME_STATION.equals(themeMode())) {
                fetchStationPalette();
            }
            ui.postDelayed(this, palettePollMs);
        }
    };

    /**
     * Ask the loaded player for its resolved theme colours. The tokens are
     * authored in oklch()/color-mix(), which nothing here could parse — so a
     * 1x1 canvas resolves them for us: canvas fillStyle accepts any valid CSS
     * colour syntax and getImageData always reads back plain 0-255 sRGB bytes,
     * regardless of what colour function produced them.
     *
     * An earlier version asked getComputedStyle for the resolved `color` of a
     * throwaway element instead — but this WebView's Chromium reports that
     * computed value back in the SAME oklch()/etc. form it was declared in
     * rather than downgrading it to rgb(). The rgb()-only parser then read
     * oklch()'s three numbers (0-1, 0-0.4, 0-360) as if they were red/green/
     * blue bytes, which is why every hex-declared token (bg, ink) came through
     * fine while oklch()-declared accents came out as whatever that
     * misinterpretation happened to produce (a cyberpunk theme's
     * oklch(0.72 0.28 340) pink read as rgb(1,0,255) — pure blue).
     */
    private void fetchStationPalette() {
        if (!pageLoaded || currentUrl == null) {
            if (palette != Palette.DARK) animateToPalette(Palette.DARK);
            return;
        }
        String probe =
                "(function(){try{" +
                "var cs=getComputedStyle(document.documentElement);" +
                "var cv=document.createElement('canvas');cv.width=1;cv.height=1;" +
                "var ctx=cv.getContext('2d');" +
                "function r(v){if(!v)return '';try{" +
                "ctx.fillStyle='#000';ctx.fillStyle=v;ctx.fillRect(0,0,1,1);" +
                "var d=ctx.getImageData(0,0,1,1).data;" +
                "return 'rgb('+d[0]+','+d[1]+','+d[2]+')';" +
                "}catch(e){return '';}}" +
                "var k=['--bg','--ink','--muted','--accent','--surface'],o=[];" +
                "for(var i=0;i<k.length;i++)o.push(r((cs.getPropertyValue(k[i])||'').trim()));" +
                "return o.join('|');}catch(e){return '';}})()";
        js(probe, r -> {
            Palette p = Palette.fromTokens(r);
            if (p == null) return;
            // Ease off while the answer keeps coming back the same, and snap
            // back to a fast cadence the moment it doesn't.
            if (p.matches(palette)) {
                palettePollMs = Math.min(palettePollMs * 2, PALETTE_POLL_MAX_MS);
            } else {
                resetPalettePoll();
            }
            animateToPalette(p);
        });
    }


    /* ------------------------------------------------------------------ */
    /* Now-playing poller (station list footer)                            */
    /* ------------------------------------------------------------------ */

    /**
     * What one now-playing reading contains. A small carrier so the parse can
     * happen off the UI thread and the painting can happen on it, without a
     * fistful of finals crossing the boundary.
     */
    private static class NowPlaying {
        /**
         * Whether the station named a track. A station that answers with no
         * track — which is what a changeover looks like from out here — is
         * still very much on the air, and must not be reported as silent.
         */
        boolean hasTrack;
        String title, artist, album, year, coverId, show, bitrate;
        /** The name in `show` is the DJ's, not a programme's: "with Dalia". */
        boolean showIsDj;
        /** The programme on air by the station's own account, or empty. */
        String activeShow = "";
    }

    /**
     * Consecutive readings that got no answer at all. One miss is a blip and is
     * ridden out on the last good reading; it takes two in a row before the
     * panel will call a station silent.
     */
    private int npMisses = 0;
    /** The station whose track is currently on screen, so a gap can keep it. */
    private String npTrackForUrl = null;

    /**
     * How long until the next reading. Seven seconds while a station is
     * answering; doubling to a minute while it isn't.
     *
     * A station that has gone away is the case worth being careful about: it is
     * the one that costs a full connect timeout every time, and it is exactly
     * when nothing is changing. Backing off means a TV left on the picker
     * overnight against a switched-off LAN station makes about a hundred
     * requests instead of twelve thousand, and still recovers within a minute
     * of the station coming back.
     */
    private long npDelayMs = NOW_PLAYING_POLL_MS;
    private static final long NOW_PLAYING_POLL_MAX_MS = 60_000;

    private void npPollSucceeded() {
        npDelayMs = NOW_PLAYING_POLL_MS;
    }

    private void npPollFailed() {
        npDelayMs = Math.min(npDelayMs * 2, NOW_PLAYING_POLL_MAX_MS);
    }

    private final Runnable nowPlayingPoll = new Runnable() {
        @Override
        public void run() {
            if (!stationsVisible()) return;
            if (currentUrl == null) {
                showNothingTuned();
            } else {
                // Ask the page whether audio is actually rolling.
                syncPlaybackState();
                final String stationUrl = currentUrl;
                final String base = currentUrl.endsWith("/") ? currentUrl : currentUrl + "/";
                offThread(() -> {
                    NowPlaying np = readNowPlaying(base);
                    ui.post(() -> {
                        if (!stationsVisible()) return;
                        // Switched station while this was in flight: don't
                        // paint the old one's track under the new one's name.
                        if (!stationUrl.equals(currentUrl)) return;
                        if (np != null) {
                            npMisses = 0;
                            npPollSucceeded();
                            // This station just answered us, so whatever the
                            // health probe decided when the picker opened is
                            // out of date. Without this the row went on saying
                            // OFF AIR next to a panel showing the track that
                            // was playing — the probe only runs on the way in
                            // and never got a second opinion.
                            markReachable(stationUrl, true);
                            if (np.hasTrack) showNowPlaying(base, np);
                            else showBetweenTracks();
                        } else {
                            // One miss rides on the last good reading. A track
                            // change is enough to make a station miss a beat,
                            // and blanking the panel for it — then backing the
                            // poll off to half a minute — is how a two-second
                            // gap became thirty seconds of "not responding".
                            npMisses++;
                            if (npMisses >= 2) {
                                npPollFailed();
                                markReachable(stationUrl, false);
                                showStationSilent();
                            }
                        }
                    });
                });
            }
            ui.postDelayed(this, npDelayMs);
        }
    };

    /**
     * One reading from a station's public now-playing endpoint, or null if it
     * didn't answer with one.
     *
     * Every field is optional and nothing is invented: a station that doesn't
     * publish a year, a bitrate or a show simply leaves those blank and the
     * rows that would carry them stay hidden. This is also the only place the
     * show/DJ line comes from — the page is never scraped for it.
     */
    private NowPlaying readNowPlaying(String base) {
        HttpURLConnection c = null;
        try {
            c = Http.open(base, "api/now-playing", 4000, store.savedAuth(base));
            String body;
            try (InputStream in = c.getInputStream()) {
                body = Http.readTextCapped(in, Http.MAX_JSON_CHARS);
            }
            JSONObject o = new JSONObject(body);
            JSONObject track = o.optJSONObject("nowPlaying");
            NowPlaying np = new NowPlaying();
            // Answering at all is the thing being reported here. A body with no
            // track in it still proves the station is up, so it comes back as a
            // reading with hasTrack false rather than as a failure.
            if (track == null) return np;
            np.hasTrack = true;
            np.title = track.optString("title", "—");
            np.artist = track.optString("artist", "");
            np.album = track.optString("album", "");
            np.year = optText(track, "year");
            np.coverId = track.optString("subsonic_id", null);
            np.bitrate = kbps(optText(track, "bitrate"));
            if (np.bitrate.isEmpty()) np.bitrate = kbps(optText(o, "bitrate"));
            JSONObject dj = o.optJSONObject("dj");
            // Subwave publishes the programme as activeShow; "show" is what
            // this read before, which no station sends, so a programme with
            // no DJ named never appeared.
            JSONObject show = o.optJSONObject("activeShow");
            if (show == null) show = o.optJSONObject("show");
            if (show != null) np.activeShow = show.optString("name", "");
            if (dj != null) np.show = dj.optString("name", "");
            np.showIsDj = np.show != null && !np.show.isEmpty();
            if (!np.showIsDj && show != null) np.show = show.optString("name", "");
            return np;
        } catch (Exception ignored) {
            return null;
        } finally { Http.close(c); }
    }

    /**
     * A bitrate in kbps, whichever unit the station published it in. Some
     * report 320, some report 320000, and the label says "kbps" either way —
     * so the one thing not to do is print the number unread.
     */
    private static String kbps(String raw) {
        if (raw.isEmpty()) return "";
        try {
            long v = Long.parseLong(raw.replaceAll("[^0-9]", ""));
            if (v >= 1000) v /= 1000;
            return v > 0 ? String.valueOf(v) : "";
        } catch (Exception e) {
            return "";
        }
    }

    /** A JSON field as trimmed text whether the station sent it as a string or a number. */
    private static String optText(JSONObject o, String key) {
        Object v = o.opt(key);
        if (v == null || v == JSONObject.NULL) return "";
        String s = String.valueOf(v).trim();
        return "null".equals(s) ? "" : s;
    }

    /**
     * Record whether a station answered, and repaint its row if that changed.
     *
     * Two things write here: the health probe on the way into the picker, and
     * every successful now-playing reading afterwards. The probe alone was a
     * single opinion formed once and never revisited, so one slow moment on the
     * way in left a row reading OFF AIR for as long as the picker stayed open —
     * beside a panel cheerfully showing what that station was playing.
     */
    private void markReachable(String url, boolean reachable) {
        if (url == null) return;
        boolean changed = reachable ? unreachable.remove(url) : unreachable.add(url);
        if (changed && stationsVisible()) stationsAdapter.notifyDataSetChanged();
    }

    /**
     * The station answered but named no track — a changeover.
     *
     * The last track stays on screen. Replacing it with "nothing playing" for
     * the couple of seconds between songs is precisely the flicker this exists
     * to stop; only a station we have never seen playing anything gets the
     * neutral text.
     */
    private void showBetweenTracks() {
        if (currentUrl != null && currentUrl.equals(npTrackForUrl)) return;
        npLabel.setText("ON AIR");
        nowPlayingText.setText("between tracks");
        nowPlayingText.setTextColor(palette.muted);
        npArtist.setText("");
        npAlbum.setText("");
        npShowRow.setVisibility(View.GONE);
        npStation.setText(currentStationName());
        npStatus.setText(statusLine(""));
        setTunedTrackLine("between tracks");
        setCover(null);
    }

    /** Nothing picked yet: the panel says so rather than sitting blank. */
    private void showNothingTuned() {
        npMisses = 0;
        npTrackForUrl = null;
        npLabel.setText("NOT TUNED");
        nowPlayingText.setText("nothing tuned yet");
        nowPlayingText.setTextColor(palette.muted);
        npArtist.setText("pick a station to tune in");
        npAlbum.setText("");
        npShowRow.setVisibility(View.GONE);
        npStation.setText("");
        npStatus.setText("");
        setTunedTrackLine("");
        setPlayGlyph(false);
        setOnAir(false);
        setCover(null);
    }

    /**
     * A station has just been picked and hasn't answered yet. Without this the
     * panel went on saying "nothing tuned yet" for the second or two before
     * the first reading — next to the right album art, once the player's own
     * poll had fetched it.
     */
    private void showTuning() {
        npTrackForUrl = null;
        npMisses = 0;
        npLabel.setText("TUNING IN");
        nowPlayingText.setText(currentStationName());
        nowPlayingText.setTextColor(palette.muted);
        npArtist.setText("");
        npAlbum.setText("");
        npShowRow.setVisibility(View.GONE);
        npStation.setText(currentStationName());
        npStatus.setText("");
        setTunedTrackLine("");
        setCover(null);
    }

    /** Tuned, and the station answered. */
    private void showNowPlaying(String base, NowPlaying np) {
        lastActiveShow = np.activeShow == null ? "" : np.activeShow;
        controls.track(np.title, np.artist, np.album.isEmpty() ? currentStationName() : np.album);
        npTrackForUrl = currentUrl;   // a gap after this keeps it on screen
        npLabel.setText("NOW PLAYING");
        nowPlayingText.setText(np.title);
        nowPlayingText.setTextColor(palette.ink);
        npArtist.setText(np.artist);

        StringBuilder album = new StringBuilder(np.album);
        if (!np.year.isEmpty()) {
            if (album.length() > 0) album.append("  ·  ");
            album.append(np.year);
        }
        npAlbum.setText(album.toString());

        boolean hasShow = np.show != null && !np.show.isEmpty();
        npShowRow.setVisibility(hasShow ? View.VISIBLE : View.GONE);
        if (hasShow) {
            npShowName.setText((np.showIsDj ? "WITH " : "") + np.show.toUpperCase(Locale.US));
        }

        npStation.setText(currentStationName());
        npStatus.setText(statusLine(np.bitrate));
        setTunedTrackLine(np.artist.isEmpty() ? np.title : np.title + " — " + np.artist);

        loadCover(base, np.coverId);
    }

    /** The bitrate the panel last showed, so a playback change can redraw the line. */
    private String lastBitrate = "";

    /**
     * "playing · 320 kbps · sleep in 5h 12m", or "paused".
     *
     * Only claims a bitrate the station actually published — and says
     * nothing at all until the player has reported a state, rather than
     * calling a station "paused" on the strength of not having asked yet.
     */
    private String statusLine(String bitrate) {
        lastBitrate = bitrate == null ? "" : bitrate;
        if (!pageLoaded) return "";
        if (!audioLive) return "paused";
        StringBuilder b = new StringBuilder("playing");
        if (!lastBitrate.isEmpty()) b.append("  ·  ").append(lastBitrate).append(" kbps");
        if (sleepAt > 0) {
            long left = Math.max(0, sleepAt - android.os.SystemClock.elapsedRealtime());
            long mins = (left + 59_999) / 60_000;
            b.append("  ·  sleep in ");
            if (mins >= 60) b.append(mins / 60).append("h ");
            b.append(mins % 60).append("m");
        }
        return b.toString();
    }

    /** Tuned, but the station isn't answering its API. */
    private void showStationSilent() {
        npTrackForUrl = null;
        npLabel.setText("OFF AIR");
        nowPlayingText.setText("station not responding");
        nowPlayingText.setTextColor(palette.muted);
        npArtist.setText("");
        npAlbum.setText("");
        npShowRow.setVisibility(View.GONE);
        // Name, not address — same screenshot reasoning as the station rows.
        npStation.setText(currentStationName());
        npStatus.setText("");
        setTunedTrackLine("");
        setOnAir(false);
        setCover(null);
    }

    /**
     * The on-air lamp: a slow alpha breath, only while audio is actually live.
     * The level meter starts and stops on the same signal — both are claims
     * that sound is coming out, so neither may outlive it.
     */
    private void setOnAir(boolean live) {
        if (live) {
            onAirDot.setVisibility(View.VISIBLE);
            if (!onAirPulse.isStarted()) onAirPulse.start();
        } else {
            if (onAirPulse.isStarted()) onAirPulse.cancel();
            onAirDot.setAlpha(1f);
            onAirDot.setVisibility(View.INVISIBLE);
        }
        setMetersRunning(live);
    }

    private void setCover(android.graphics.Bitmap bmp) {
        controls.art(bmp);
        if (bmp == null) {
            shownCoverId = null;
            npArt.setImageDrawable(null);
        } else {
            npArt.setImageBitmap(bmp);
        }
    }

    /** Pull album art through the station's cover proxy; only on a track change. */
    private void loadCover(final String base, final String subsonicId) {
        if (subsonicId == null || subsonicId.isEmpty()) { setCover(null); return; }
        if (subsonicId.equals(shownCoverId)) return;
        shownCoverId = subsonicId;
        // Decoded a little past the panel's 118dp square so it stays sharp
        // on a 4K panel's scaling.
        final int artPx = dp(150);
        offThread(() -> {
            android.graphics.Bitmap bmp = null;
            HttpURLConnection c = null;
            try {
                c = Http.open(base, "api/cover/"
                        + java.net.URLEncoder.encode(subsonicId, "UTF-8"),
                        5000, store.savedAuth(base));
                byte[] data;
                try (InputStream in = c.getInputStream()) {
                    data = Http.readBytesCapped(in, Http.MAX_COVER_BYTES);
                }
                if (data != null) bmp = Http.decodeCover(data, artPx);
            } catch (Exception ignored) {
            } finally { Http.close(c); }
            final android.graphics.Bitmap out = bmp;
            ui.post(() -> {
                if (!subsonicId.equals(shownCoverId)) return; // a later track won
                npArt.setImageBitmap(out);            // null clears it
                controls.art(out);
                    });
        });
    }

    /* ------------------------------------------------------------------ */
    /* Password-protected stations (HTTP basic auth)                       */
    /* ------------------------------------------------------------------ */


    /** Whether `host` is the station currently tuned — see StationStore.sameHost. */
    private boolean isStationHost(String host) {
        return StationStore.sameHost(host, currentUrl);
    }

    /**
     * True when a navigation must be swallowed because it leaves the station.
     * Before a station is tuned there is nothing to compare against, so the
     * initial load is always allowed through.
     */
    private boolean blockOffStation(String url) {
        if (url == null || currentUrl == null) return false;
        if (isStationHost(StationStore.hostOf(url))) return false;
        ui.post(() -> Toast.makeText(this,
                "That link leaves the station — Wave TV stays on the one you tuned",
                Toast.LENGTH_SHORT).show());
        return true;
    }


    /**
     * A station behind HTTP basic auth. Ask once, optionally remember, and hand
     * the credential to the WebView; the same value is reused for the
     * now-playing and cover-art calls.
     */
    private void promptForCredentials(final android.webkit.HttpAuthHandler handler, final String url) {
        // The challenge can land after the viewer has already walked away.
        // Cancel rather than abandon the handler, and never try to raise a
        // dialog on a window that has gone.
        if (gone()) { handler.cancel(); return; }
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);

        box.addView(dlgCaption("USERNAME"));
        final EditText userIn = dlgField("username");
        box.addView(userIn, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        box.addView(dlgCaption("PASSWORD"));
        final EditText passIn = dlgField("password");
        passIn.setInputType(android.text.InputType.TYPE_CLASS_TEXT
                | android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD);
        box.addView(passIn, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        final android.widget.CheckBox remember = new android.widget.CheckBox(this);
        remember.setText("Remember on this TV");
        remember.setTextColor(palette.muted);
        remember.setTextSize(13);
        Type.prose(remember);
        remember.setChecked(true);
        remember.setButtonTintList(android.content.res.ColorStateList.valueOf(palette.accent));
        GradientDrawable rememberBg = new GradientDrawable();
        rememberBg.setCornerRadius(dp(4));
        remember.setBackground(rememberBg);
        remember.setOnFocusChangeListener((v, has) -> {
            rememberBg.setStroke(has ? dp(3) : 0, palette.accent);
            remember.setTextColor(has ? palette.ink : palette.muted);
        });
        remember.setPadding(dp(4), dp(6), dp(12), dp(6));
        LinearLayout.LayoutParams remLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        remLp.topMargin = dp(12);
        box.addView(remember, remLp);

        // Name the station rather than leaving "this station" to the viewer's
        // assumption — the prompt is worth a lot to anyone who can provoke it.
        // The name, not the address: same screenshot reasoning as the picker.
        String who = currentStationName();
        // Exactly one answer reaches the handler, whichever way the sheet ends.
        final boolean[] answered = {false};
        final Sheet sheet = new Sheet(this, palette)
                .kicker("STATION IS LOCKED")
                .title(who.isEmpty() ? "Sign in" : who)
                .text("This station asks for a username and password.")
                .view(box);
        sheet.button("Sign in", Sheet.PRIMARY, () -> {
                    answered[0] = true;
                    hideKeyboardFrom(passIn);
                    String u = userIn.getText().toString();
                    String p = passIn.getText().toString();
                    if (remember.isChecked()) {
                        String enc = android.util.Base64.encodeToString(
                                (u + ":" + p).getBytes(StandardCharsets.UTF_8),
                                android.util.Base64.NO_WRAP);
                        store.saveAuth(url, enc);
                    }
                    handler.proceed(u, p);
                })
                .button("Cancel", Sheet.PLAIN, null)
                .focusOn(userIn)
                .onDismiss(() -> {
                    if (answered[0]) return;
                    answered[0] = true;
                    hideKeyboardFrom(userIn);
                    handler.cancel();
                    showStations();
                });
        allowIme(sheet.dialog());
        sheet.show();
    }

    private void setPlayGlyph(boolean playing) {
        for (android.widget.Button b : playButtons) {
            b.setText(playing ? "❚❚" : "▶");
            // The pause mark is two glyphs wide where play is one, so it steps
            // down from whatever size that button was built at.
            float base = b.getTag() instanceof Float ? (Float) b.getTag() : 14f;
            b.setTextSize(playing ? base * 0.75f : base);
        }
    }

    /** A discrete PLAY while playing, or PAUSE while stopped: nothing to do. */
    private boolean keyAsksForCurrentState(int keyCode) {
        if (keyCode == KeyEvent.KEYCODE_MEDIA_PLAY) return audioLive;
        if (keyCode == KeyEvent.KEYCODE_MEDIA_PAUSE) return !audioLive;
        return false;
    }

    private void recoverFromRendererLoss() {
        if (gone() || web == null) return;
        WebView dead = web;
        web = null;
        if (dead.getParent() instanceof ViewGroup) ((ViewGroup) dead.getParent()).removeView(dead);
        dead.destroy();
        ui.removeCallbacks(palettePoll);
        currentUrl = null;
        pageLoaded = false;
        applyPlayback(false);
        buildWebView();
        showStations();
        showNothingTuned();
        Toast.makeText(this, "The player stopped unexpectedly. Pick the station to tune in again.",
                Toast.LENGTH_LONG).show();
    }

    /** Play/pause from the station list — tunes the highlighted station if idle. */
    private void togglePlayFromList() {
        if (currentUrl == null || !pageLoaded) {
            int sel = stationsListView.getSelectedItemPosition();
            if (sel < 0 || sel >= stations.size()) sel = indexOfUrl(lastStationUrl());
            if (sel >= 0 && sel < stations.size()) openStation(sel);
            return;
        }
        js("window.__swtvKey && __swtvKey('k')");
        ui.postDelayed(this::syncPlaybackState, 400);
    }

    /**
     * Read the player's real audio state and mirror it: the transport glyph, the
     * on-air lamp, and the sleep countdown (which only runs while sound is
     * actually coming out).
     */
    private void syncPlaybackState() {
        if (!pageLoaded) return;
        js("window.__swtvTuned ? __swtvTuned() : false",
                r -> applyPlayback(r != null && r.contains("true")));
    }

    /**
     * The one place audio state lands: from a poll of the page (above) and
     * from the page's own play/pause events (Bridge.playback), which is what
     * catches a stream that started late — after a slow LAN buffer or the
     * viewer's own press of the page's button — when no poll was due.
     */
    private void applyPlayback(boolean playing) {
        setPlayGlyph(playing);
        setOnAir(playing);
        if (playing) getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        else getWindow().clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        // Arm on the edge, not on every reading. The now-playing poll calls
        // this every 7 seconds while the picker is on screen, and
        // armSleepTimer() begins by cancelling the pending one — so sitting
        // on the station list with a station playing reset the countdown
        // before it could ever elapse, and the sleep timer never fired at
        // all. Leaving the app on the picker is exactly what someone
        // falling asleep to the radio does.
        if (playing && !audioLive) {
            armSleepTimer();
            ui.removeCallbacks(sessionPoll);
            ui.postDelayed(sessionPoll, 1500);
        } else if (!playing) cancelSleepTimer();
        boolean changed = audioLive != playing;
        audioLive = playing;
        if (controls != null) controls.playing(playing, currentUrl != null);
        if (changed && currentUrl != null && npStatus != null && npStatus.length() > 0) {
            npStatus.setText(statusLine(lastBitrate));
        }
        if (changed && stationsVisible()) refreshStationList(); // PLAYING / TUNED
    }

    /**
     * Keeps the system's now-playing card current while the picker isn't
     * doing it: in the player, and with the app in the background. Ends
     * itself once audio stops or the picker's own poll takes over.
     */
    private final Runnable sessionPoll = new Runnable() {
        @Override
        public void run() {
            if (!audioLive || currentUrl == null || (stationsVisible() && !inBackground)) return;
            final String stationUrl = currentUrl;
            final String base = currentUrl.endsWith("/") ? currentUrl : currentUrl + "/";
            offThread(() -> {
                NowPlaying np = readNowPlaying(base);
                ui.post(() -> {
                    if (np == null || !stationUrl.equals(currentUrl)) return;
                    if (np.hasTrack) {
                        controls.track(np.title, np.artist,
                                np.album.isEmpty() ? currentStationName() : np.album);
                        loadCover(base, np.coverId);
                    } else {
                        controls.track(currentStationName(), "", "");
                    }
                });
            });
            ui.postDelayed(this, 15_000);
        }
    };

    /* ------------------------------------------------------------------ */
    /* Station list state                                                  */
    /* ------------------------------------------------------------------ */

    private void refreshStationList() {
        stationsAdapter.notifyDataSetChanged();
    }

    private boolean stationsVisible() {
        return stationsPanel.getVisibility() == View.VISIBLE;
    }

    private void showStations() {
        refreshStationList();
        stationsPanel.setVisibility(View.VISIBLE);
        // An empty ListView takes no focus; on first run the address field is
        // where the viewer needs to be anyway.
        if (stations.isEmpty()) firstRunField.requestFocus();
        else stationsListView.requestFocus();
        int last = indexOfUrl(lastStationUrl());
        if (last >= 0) stationsListView.setSelection(last);
        ui.removeCallbacks(nowPlayingPoll);
        npDelayMs = NOW_PLAYING_POLL_MS; // a fresh look asks straight away
        npMisses = 0;
        ui.post(nowPlayingPoll);
        probeStations();
        refreshPalette();
        updates.autoCheck();
    }

    /**
     * Ping every station's liveness endpoint so the list can grey out the ones
     * that aren't answering — useful when a LAN station is off or the TV moved
     * networks. Cheap: /health returns as soon as the controller is up.
     */
    private void probeStations() {
        final ArrayList<String> urls = new ArrayList<>();
        for (Station st : stations) urls.add(st.url);
        for (final String url : urls) {
            offThread(() -> {
                boolean ok = false;
                HttpURLConnection c = null;
                try {
                    String base = url.endsWith("/") ? url : url + "/";
                    c = Http.open(base, "api/health", 3000, store.savedAuth(base));
                    int code = c.getResponseCode();
                    ok = code >= 200 && code < 500; // a 401 still means it's there
                } catch (Exception ignored) {
                } finally { Http.close(c); }
                final boolean reachable = ok;
                ui.post(() -> markReachable(url, reachable));
            });
        }
    }

    private void openStation(int index) {
        if (index < 0 || index >= stations.size()) return;
        Station st = stations.get(index);
        store.rememberLast(st.url);
        stationsPanel.setVisibility(View.GONE);
        ui.removeCallbacks(nowPlayingPoll);
        ui.removeCallbacks(sessionPoll);
        ui.postDelayed(sessionPoll, 1500); // the picker's poll no longer feeds the card
        boolean wasLoaded = pageLoaded; // captured before the reload clears it
        pageLoaded = false;
        if (!st.url.equals(currentUrl) || loadFailed) {
            // Reload on a different station, and also when what's currently
            // sitting in the WebView is an error page — otherwise re-picking
            // the station just re-showed the stale failure and the only way
            // back was Menu > Reload, even once the server had recovered.
            currentUrl = st.url;
            loadStation(st.url);
            showTuning();
        } else {
            // Returning to a station that is already up: keep it playing. Only
            // claim it is loaded if it genuinely finished — asserting that for
            // a page still on its way had BACK and the transport evaluating
            // hooks against a half-built document that had never run the
            // helper, so neither did anything and both looked broken.
            pageLoaded = wasLoaded;
        }
        if (web != null) web.requestFocus();
    }

    /** The tuned station's display name, for UI that must not show its address. */
    private String currentStationName() {
        if (currentUrl == null) return "";
        for (Station st : stations) {
            if (st.url.equals(currentUrl)) return st.name;
        }
        return "";
    }

    /**
     * Load a station, bypassing the HTTP cache. A proxy's 502 page can carry
     * caching headers, so a plain reload risks re-serving the stored failure
     * rather than asking the recovered server.
     */
    private void loadStation(String url) {
        if (web == null) return;
        // A saved password is answered to any challenge from the station's
        // host, and the compatibility mode lets an https page pull passive
        // content (images, audio) over plain http. Together, anyone on the
        // network path could answer one such http request with a 401 and be
        // sent the password in the clear. A station with a saved password on
        // https gets no mixed content at all; everyone else keeps the
        // lenient mode, because a station's audio served from a separate
        // http host is common and refusing it would silence them.
        boolean guard = url.startsWith("https://") && store.savedAuth(url) != null;
        web.getSettings().setMixedContentMode(guard
                ? WebSettings.MIXED_CONTENT_NEVER_ALLOW
                : WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE);
        pageLoaded = false;
        loadFailed = false;
        shownCoverId = null;
        freshStationLoad = true;
        web.getSettings().setCacheMode(WebSettings.LOAD_NO_CACHE);
        web.loadUrl(url);
        // Back to normal caching once this navigation is under way, so ordinary
        // browsing still benefits from the cache.
        ui.postDelayed(() -> {
            if (web != null) web.getSettings().setCacheMode(WebSettings.LOAD_DEFAULT);
        }, 5000);
    }

    /* ------------------------------------------------------------------ */
    /* Add / edit / delete stations                                        */
    /* ------------------------------------------------------------------ */

    /* --- small styled-widget helpers for the station dialog ------------- */

    private TextView dlgCaption(String text) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextColor(palette.muted);
        t.setTextSize(11);
        t.setTypeface(Typeface.MONOSPACE);
        t.setLetterSpacing(0.25f);
        t.setPadding(0, dp(14), 0, dp(6));
        return t;
    }

    private GradientDrawable fieldBg() {
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Colors.blend(palette.bg, palette.ink, 0.06f));
        bg.setCornerRadius(dp(6));
        bg.setStroke(dp(1), Colors.withAlpha(palette.ink, 90));
        return bg;
    }

    /** Accent outline while the view holds D-pad focus. */
    private void strokeOnFocus(View v, final GradientDrawable bg) {
        v.setOnFocusChangeListener((view, has) ->
                bg.setStroke(dp(has ? 3 : 1), has ? palette.accent : Colors.withAlpha(palette.ink, 90)));
    }

    private EditText dlgField(String hintText) {
        EditText e = new EditText(this);
        e.setSingleLine(true);
        e.setHint(hintText);
        e.setTextColor(palette.ink);
        e.setHintTextColor(Colors.withAlpha(palette.muted, 130));
        e.setTextSize(16);
        e.setTypeface(Typeface.MONOSPACE);
        GradientDrawable bg = fieldBg();
        e.setBackground(bg);
        // Focus styling is set below rather than through strokeOnFocus(): this
        // field needs the same listener to re-arm the keyboard gate.
        e.setPadding(dp(12), dp(10), dp(12), dp(10));
        // Landing on the field with the D-pad shows no keyboard; pressing OK is
        // what opens it.
        e.setShowSoftInputOnFocus(false);
        e.setOnClickListener(v -> activateField(e));
        // The click listener alone was not enough on Fire TV. A focused
        // EditText consumes DPAD_CENTER and ENTER as key events of its own and
        // never calls performClick(), so OK did nothing at all: no keyboard, no
        // way to type, and no clue why. Opening on the key press is what the
        // remote actually sends.
        e.setOnKeyListener((v, keyCode, ev) -> {
            if (ev == null || ev.getAction() != KeyEvent.ACTION_DOWN) return false;
            boolean ok = keyCode == KeyEvent.KEYCODE_DPAD_CENTER
                    || keyCode == KeyEvent.KEYCODE_ENTER
                    || keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER
                    || keyCode == KeyEvent.KEYCODE_BUTTON_A;
            if (!ok) return false;
            activateField(e);
            return true;
        });
        // Leaving the field re-arms the gate. Otherwise the first OK press
        // turned auto-show on for good, and every later pass through the field
        // on the way to the buttons threw the keyboard back up.
        e.setOnFocusChangeListener((v, has) -> {
            bg.setStroke(dp(has ? 3 : 1), has ? palette.accent : Colors.withAlpha(palette.ink, 90));
            if (!has) e.setShowSoftInputOnFocus(false);
        });
        return e;
    }

    private android.widget.Button dlgButton(String label) {
        android.widget.Button b = new android.widget.Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(14);
        b.setTypeface(Typeface.MONOSPACE);
        b.setTextColor(palette.muted);
        GradientDrawable bg = fieldBg();
        b.setBackground(bg);
        strokeOnFocus(b, bg);
        b.setPadding(dp(14), dp(8), dp(14), dp(8));
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        return b;
    }


    /** A null station means add new; otherwise edit that one. */
    private void showStationDialog(final Station editing) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);

        // The form runs in the order the answers are actually decided:
        // protocol, then the address, then the name — which is optional and can
        // be left to the station to supply. Asking for the name first meant the
        // one field nobody has to fill in was the one blocking the way to the
        // two that matter.
        //
        // --- address ----------------------------------------------------
        box.addView(dlgCaption("ADDRESS"));
        final boolean[] useHttps = {false};
        LinearLayout schemeRow = new LinearLayout(this);
        schemeRow.setOrientation(LinearLayout.HORIZONTAL);
        final android.widget.Button httpBtn = dlgButton("http://");
        final android.widget.Button httpsBtn = dlgButton("https://");
        LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sLp.rightMargin = dp(8);
        schemeRow.addView(httpBtn, sLp);
        schemeRow.addView(httpsBtn, sLp);
        box.addView(schemeRow);

        final int schemeOff = Colors.blend(palette.bg, palette.ink, 0.06f);
        final int schemeOn = Colors.withAlpha(palette.accent, 70);
        final Runnable styleScheme = () -> {
            httpBtn.setTextColor(useHttps[0] ? palette.muted : palette.ink);
            ((GradientDrawable) httpBtn.getBackground())
                    .setColor(useHttps[0] ? schemeOff : schemeOn);
            httpsBtn.setTextColor(useHttps[0] ? palette.ink : palette.muted);
            ((GradientDrawable) httpsBtn.getBackground())
                    .setColor(useHttps[0] ? schemeOn : schemeOff);
        };
        httpBtn.setOnClickListener(v -> { useHttps[0] = false; styleScheme.run(); });
        httpsBtn.setOnClickListener(v -> { useHttps[0] = true; styleScheme.run(); });

        LinearLayout.LayoutParams urlLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        urlLp.topMargin = dp(8);
        final EditText hostIn = dlgField("192.168.1.x:7700  or  radio.example.com");
        box.addView(hostIn, urlLp);

        // --- name -------------------------------------------------------
        // No mic buttons here: the TV's own keyboard already offers
        // press-and-hold-to-speak once a field is opened.
        box.addView(dlgCaption("NAME  (OPTIONAL)"));
        final EditText nameIn = dlgField("leave blank to use the station's own name");
        box.addView(nameIn, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        if (editing != null) {
            nameIn.setText(editing.name);
            useHttps[0] = editing.url.startsWith("https://");
            hostIn.setText(editing.url.replaceFirst("^https?://", ""));
        }
        styleScheme.run();

        // Done on the keyboard should save, exactly as the Save button does —
        // having to dismiss the IME and hunt for a button is a poor way to end
        // a form on a remote. NEXT moves address -> name without closing it.
        hostIn.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_NEXT);
        nameIn.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_DONE);

        final Sheet dlg = new Sheet(this, palette)
                .kicker(editing == null ? "ADD STATION" : "EDIT STATION")
                .title(editing == null ? "Add a station" : editing.name)
                .view(box)
                .width(600);

        final Runnable commit = () -> {
            String host = hostIn.getText().toString().trim().replaceFirst("^https?://", "");
            String problem = StationStore.addressProblem(host);
            if (problem != null) {
                Toast.makeText(this, problem, Toast.LENGTH_SHORT).show();
                return;
            }
            // Drop the IME while its own field still exists; once the dialog
            // window is gone there is no token to hide it from, and it sits
            // over the picker swallowing every remote key.
            hideKeyboardFrom(hostIn);
            saveStation(editing, nameIn.getText().toString().trim(), host, useHttps[0]);
            dlg.dismiss();
        };

        hostIn.setOnEditorActionListener((v, actionId, ev) -> {
            if (actionId == android.view.inputmethod.EditorInfo.IME_ACTION_NEXT) {
                activateField(nameIn);
                return true;
            }
            return false;
        });
        nameIn.setOnEditorActionListener((v, actionId, ev) -> {
            boolean done = actionId == android.view.inputmethod.EditorInfo.IME_ACTION_DONE
                    || actionId == android.view.inputmethod.EditorInfo.IME_ACTION_GO
                    || actionId == android.view.inputmethod.EditorInfo.IME_ACTION_SEND
                    // Some TV keyboards send a bare ENTER rather than an action id.
                    || (ev != null && ev.getKeyCode() == KeyEvent.KEYCODE_ENTER
                            && ev.getAction() == KeyEvent.ACTION_DOWN);
            if (done) { commit.run(); return true; }
            return false;
        });

        // Save stays open on a bad address, so the entry isn't thrown away.
        dlg.stay("Save", Sheet.PRIMARY, commit)
                .button("Cancel", Sheet.PLAIN, null)
                .focusOn(hostIn);

        // However the dialog ends — saved, cancelled or Back — the picker has
        // to be left usable. The list may have only just come into existence
        // (it replaces the first-run screen on the very first station), so
        // nothing holds focus unless it is given explicitly, and the remote
        // does nothing at all until the app is restarted.
        dlg.onDismiss(() -> stationsPanel.post(() -> {
            hideKeyboardFrom(stationsPanel);
            if (!stationsVisible() || settingsVisible()) return;
            if (stations.isEmpty()) firstRunField.requestFocus();
            else stationsListView.requestFocus();
        }));

        allowIme(dlg.dialog());
        dlg.show();
    }

    /**
     * Open a field for typing — the explicit OK press the keyboard gate wants.
     *
     * The request is EXPLICIT (flags 0), because it is: the viewer pressed
     * OK on the field. An implicit request is one the keyboard itself may
     * turn down, and Fire TV's does — InputMethodService.onShowInputRequested
     * refuses an implicit show whenever it would run fullscreen, which the
     * Fire keyboard does on a landscape screen. Worse, showSoftInput still
     * returns true in that case (the system accepted the request; only the
     * keyboard declined it), so the old SHOW_IMPLICIT call reported success,
     * the fallback below never ran, and OK did nothing. Seen on a Fire TV
     * Stick 4K, Fire OS 6.7: input service mInputShown=true, keyboard
     * mShowInputRequested=false, no keyboard window at all.
     *
     * toggleSoftInput stays as the last resort for a false return; it would
     * hide an open keyboard, so it is only reached when there isn't one.
     */
    private void activateField(final EditText e) {
        // The field already holds focus: the key listener below only fires on
        // the focused view, and a click can only land on it once focus is
        // there. So requestFocus() on its own returns true without a focus
        // change ever happening, and the framework's own show-the-IME-on-focus
        // path — the one a television keyboard actually answers — never runs.
        // Everything then rested on showSoftInput, which Fire TV may decline
        // silently by returning true and showing nothing.
        //
        // Give up focus and take it again so that path fires. Order matters:
        // the focus listener disarms setShowSoftInputOnFocus when focus is
        // lost, so the flag has to be set after clearFocus, not before it.
        if (e.hasFocus()) e.clearFocus();
        e.setShowSoftInputOnFocus(true);
        e.requestFocus();
        e.post(() -> {
            InputMethodManager imm =
                    (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
            if (imm == null) return;
            imm.restartInput(e);
            if (!imm.showSoftInput(e, 0)) {
                imm.toggleSoftInput(InputMethodManager.SHOW_FORCED, 0);
            }
        });
    }

    /**
     * Let a dialog's own window host the keyboard.
     *
     * A Dialog carries its own Window, so the soft-input mode set on the
     * Activity in onCreate does not reach it. ADJUST_RESIZE so the fields stay
     * above the keys rather than under them, and STATE_UNCHANGED so the
     * framework never opens or closes the IME behind our back.
     */
    private void allowIme(android.app.Dialog d) {
        if (d.getWindow() == null) return;
        d.getWindow().setSoftInputMode(
                android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_UNCHANGED
                        | android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
    }

    private void hideKeyboardFrom(View v) {
        InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
        if (imm != null && v != null && v.getWindowToken() != null) {
            imm.hideSoftInputFromWindow(v.getWindowToken(), 0);
        }
    }

    /** The Save half of the add/edit dialog. A null station means add new. */
    private void saveStation(Station editing, String name, String host, boolean useHttps) {
        String url = (useHttps ? "https://" : "http://") + host;
        boolean autoName = name.isEmpty();
        if (autoName) name = host; // placeholder until the station answers
        if (editing == null) {
            stations.add(new Station(name, url));
        } else {
            // Identity, not the position captured when the dialog opened: the
            // list can have been reordered or emptied underneath it, and
            // writing back by index would edit somebody else.
            if (!stations.contains(editing)) return;
            String oldUrl = editing.url;
            editing.name = name;
            editing.url = url;
            if (!oldUrl.equals(url)) {
                if (oldUrl.equals(lastStationUrl())) store.rememberLast(url);
                unreachable.remove(oldUrl); // the old address is nobody's now
                // Carry any saved password to the new address, and make
                // sure a station being edited while on air reloads rather
                // than leaving the card polling the old host.
                store.moveAuth(oldUrl, url);
                if (oldUrl.equals(currentUrl)) {
                    currentUrl = url;
                    loadStation(url); // same path as tuning it, cache-bust and all
                }
            }
        }
        store.save(stations);
        refreshStationList();
        // A station added to an empty list also needs the pollers that
        // showStations() would normally have started, and a liveness probe.
        probeStations();
        ui.removeCallbacks(nowPlayingPoll);
        npDelayMs = NOW_PLAYING_POLL_MS; // a fresh look asks straight away
        npMisses = 0;
        ui.post(nowPlayingPoll);
        if (autoName) fetchStationName(url);
    }

    /**
     * The hold-OK menu. Everything past this point works on the Station object
     * rather than the position it was opened at: the Remove path in particular
     * puts a second dialog between the choice and the deletion, and by the time
     * that is answered the captured index may belong to a different station —
     * or to none, which threw.
     */
    private void showStationOptions(final int index) {
        if (index < 0 || index >= stations.size()) return;
        final Station st = stations.get(index);
        // "Forget saved password" only appears for a station that has one.
        final boolean hasSaved = store.savedAuth(st.url) != null;
        boolean tuned = st.url.equals(currentUrl);
        String state = unreachable.contains(st.url) ? "can't reach it right now"
                : tuned && audioLive ? "playing now"
                : tuned ? "tuned in" : "ready to tune in";
        // Name and state, never the address: same screenshot reasoning as the rows.
        Sheet sh = new Sheet(this, palette).kicker("STATION").title(st.name).text(state)
                .item("Tune in", Sheet.PLAIN, () -> openStation(stations.indexOf(st)))
                .item("Edit name or address", Sheet.PLAIN, () -> showStationDialog(st));
        if (index > 0) sh.item("Move up", Sheet.PLAIN, () -> moveStation(st, -1));
        if (index < stations.size() - 1) sh.item("Move down", Sheet.PLAIN, () -> moveStation(st, 1));
        if (hasSaved) {
            sh.item("Forget saved password", Sheet.PLAIN, () -> {
                store.forgetAuth(st.url);
                Toast.makeText(this, "Saved password forgotten", Toast.LENGTH_SHORT).show();
            });
        }
        sh.item("Remove station", Sheet.DANGER, () -> new Sheet(this, palette)
                        .kicker("REMOVE STATION")
                        .title("Remove " + st.name + "?")
                        .text(hasSaved ? "Its saved password goes with it. You can add it again any time."
                                : "You can add it again any time.")
                        .button("Remove", Sheet.DANGER, () -> removeStation(st))
                        .button("Keep it", Sheet.PLAIN, null).focus()
                        .show())
                .hint("▲ ▼ CHOOSE  ·  OK SELECT  ·  BACK CLOSE")
                .width(520)
                .show();
    }

    private void removeStation(Station st) {
        if (!stations.remove(st)) return; // already gone
        if (st.url.equals(currentUrl)) {
            // It was playing: with its row gone there'd be no way to stop it,
            // and BACK would try to return to a station that no longer exists.
            currentUrl = null;
            pageLoaded = false;
            ui.removeCallbacks(palettePoll);
            if (web != null) {
                web.stopLoading();
                web.loadUrl("about:blank");
            }
            applyPlayback(false);
            showNothingTuned();
        }
        store.forgetAuth(st.url);
        unreachable.remove(st.url);
        store.save(stations);
        refreshStationList();
    }

    /**
     * Shift a station one place. The "last played" pointer is a URL now, so
     * reordering no longer has to be kept in step with it by hand.
     */
    private void moveStation(Station st, int delta) {
        int from = stations.indexOf(st);
        int to = from + delta;
        if (from < 0 || to < 0 || to >= stations.size()) return;
        stations.remove(from);
        stations.add(to, st);
        store.save(stations);
        refreshStationList();
        stationsListView.setSelection(to);
    }

    /**
     * Ask the station what it calls itself and adopt that as the list name.
     * Every Subwave station publishes it, so there's no reason to make the
     * viewer type one. Silently leaves the host placeholder if unreachable
     * (or password-gated, where the name isn't public until you're in).
     */
    private void fetchStationName(final String url) {
        final String base = url.endsWith("/") ? url : url + "/";
        offThread(() -> {
            String found = null;
            HttpURLConnection c = null;
            try {
                c = Http.open(base, "api/now-playing", 5000, store.savedAuth(base));
                String body;
                try (InputStream in = c.getInputStream()) {
                    body = Http.readTextCapped(in, Http.MAX_JSON_CHARS);
                }
                JSONObject dj = new JSONObject(body).optJSONObject("dj");
                if (dj != null) {
                    String s = dj.optString("station", "");
                    if (!s.isEmpty()) found = s;
                }
            } catch (Exception ignored) {
            } finally { Http.close(c); }
            final String name = found;
            if (name == null) return;
            ui.post(() -> {
                for (Station st : stations) {
                    if (st.url.equals(url)) {
                        st.name = name;
                        store.save(stations);
                        refreshStationList();
                        return;
                    }
                }
            });
        });
    }


    /* ------------------------------------------------------------------ */
    /* Remote keys                                                         */
    /* ------------------------------------------------------------------ */

    private boolean swallowCenterUp = false;
    /** When OK went down, and whether its long press has already fired. */
    private long centerDownAt = 0;
    private boolean centerLongFired = false;

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        // OK on a focused text field opens the (held-back) keyboard. This must
        // run before the WebView sees the key, or it would type Enter — which
        // submits the request textarea. The matching key-up is swallowed too.
        int kc = event.getKeyCode();
        if (kc == KeyEvent.KEYCODE_DPAD_CENTER || kc == KeyEvent.KEYCODE_ENTER) {
            if (event.getAction() == KeyEvent.ACTION_DOWN
                    && !stationsVisible() && editableFocused && !fieldActivated) {
                openKeyboard();
                swallowCenterUp = true;
                return true;
            }
            // Hold OK in the player for the menu.
            //
            // The Google TV Streamer's remote has no MENU button, which left
            // Reload player and Voice request with no route to them at all on
            // that device. The picker has held OK for options since v1, so this
            // is the same gesture in the other half of the app.
            //
            // Detected here rather than through onKeyLongPress: the WebView has
            // focus in the player and consumes the key down, so the Activity's
            // own key callbacks — and the framework's long-press tracking with
            // them — never run. Deliberately built so that a remote which does
            // NOT auto-repeat simply behaves as it always did: the first press
            // is never swallowed, and nothing is intercepted unless a genuine
            // long press is seen.
            if (event.getAction() == KeyEvent.ACTION_DOWN
                    && !stationsVisible() && !editableFocused) {
                if (event.getRepeatCount() == 0) {
                    centerDownAt = event.getEventTime();
                    centerLongFired = false;
                } else if (!centerLongFired && centerDownAt > 0
                        && event.getEventTime() - centerDownAt
                                >= android.view.ViewConfiguration.getLongPressTimeout()) {
                    centerLongFired = true;
                    swallowCenterUp = true;
                    showMenu();
                    return true;
                }
            }
            if (event.getAction() == KeyEvent.ACTION_UP) {
                centerDownAt = 0;
                centerLongFired = false;
                if (swallowCenterUp) {
                    swallowCenterUp = false;
                    return true;
                }
            }
        }
        return super.dispatchKeyEvent(event);
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (showReaderVisible()) {
            switch (keyCode) {
                case KeyEvent.KEYCODE_BACK:
                case KeyEvent.KEYCODE_MENU:
                case KeyEvent.KEYCODE_DPAD_LEFT:
                    closeShowReader(true);
                    return true;
                case KeyEvent.KEYCODE_DPAD_DOWN:
                case KeyEvent.KEYCODE_PAGE_DOWN:
                    if (showsReaderScroll != null) showsReaderScroll.smoothScrollBy(0, dp(140));
                    return true;
                case KeyEvent.KEYCODE_DPAD_UP:
                case KeyEvent.KEYCODE_PAGE_UP:
                    if (showsReaderScroll != null) showsReaderScroll.smoothScrollBy(0, -dp(140));
                    return true;
                case KeyEvent.KEYCODE_DPAD_RIGHT:
                case KeyEvent.KEYCODE_DPAD_CENTER:
                case KeyEvent.KEYCODE_ENTER:
                    return true;
                default:
                    break;
            }
        }
        if (showsVisible()) {
            switch (keyCode) {
                case KeyEvent.KEYCODE_BACK:
                case KeyEvent.KEYCODE_MENU:
                    hideShows();
                    return true;
                case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
                case KeyEvent.KEYCODE_MEDIA_PLAY:
                case KeyEvent.KEYCODE_MEDIA_PAUSE:
                    if (keyAsksForCurrentState(keyCode) || currentUrl == null) return true;
                    togglePlayFromList();
                    return true;
                default:
                    return super.onKeyDown(keyCode, event);
            }
        }
        if (settingsVisible()) {
            switch (keyCode) {
                case KeyEvent.KEYCODE_BACK:
                case KeyEvent.KEYCODE_MENU:
                    hideSettings();
                    return true;
                case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
                case KeyEvent.KEYCODE_MEDIA_PLAY:
                case KeyEvent.KEYCODE_MEDIA_PAUSE:
                    if (keyAsksForCurrentState(keyCode) || currentUrl == null) return true;
                    togglePlayFromList();
                    return true;
                default:
                    return super.onKeyDown(keyCode, event);
            }
        }
        if (stationsVisible()) {
            switch (keyCode) {
                case KeyEvent.KEYCODE_BACK:
                    handleBackFromStations();
                    return true;
                case KeyEvent.KEYCODE_MENU:
                    showSettings(null);
                    return true;
                case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
                case KeyEvent.KEYCODE_MEDIA_PLAY:
                case KeyEvent.KEYCODE_MEDIA_PAUSE:
                    // PLAY and PAUSE (CEC remotes, voice assistants) say which
                    // state they want; only PLAY_PAUSE is a toggle.
                    if (keyAsksForCurrentState(keyCode)) return true;
                    togglePlayFromList(); // the tuned station keeps playing behind the list
                    return true;
                default:
                    return super.onKeyDown(keyCode, event); // ListView handles D-pad
            }
        }
        switch (keyCode) {
            case KeyEvent.KEYCODE_BACK:
                handleBackFromPlayer();
                return true;
            case KeyEvent.KEYCODE_MENU:
                showMenu();
                return true;
            case KeyEvent.KEYCODE_SEARCH:
                startVoiceRequest();
                return true;
            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
            case KeyEvent.KEYCODE_MEDIA_PLAY:
            case KeyEvent.KEYCODE_MEDIA_PAUSE:
                if (editableFocused) {
                    startVoice();
                } else if (keyAsksForCurrentState(keyCode)) {
                    return true;
                } else {
                    js("window.__swtvKey && __swtvKey('k')"); // page shortcut: toggle tune-in
                    ui.postDelayed(this::syncPlaybackState, 400);
                }
                return true;
            case KeyEvent.KEYCODE_MEDIA_STOP:
                js("window.__swtvKey && __swtvKey('m')"); // mute
                return true;
            default:
                return super.onKeyDown(keyCode, event);
        }
    }

    /**
     * Unlock the focused page field, then raise the keyboard against it. The
     * unlock happens in the page first (it clears the field's read-only flag),
     * so by the time the IME opens there is a real editable target behind it —
     * otherwise the keyboard appears but keystrokes go nowhere.
     */
    private void openKeyboard() {
        js("window.__swtvActivateField ? __swtvActivateField() : false", r -> {
            if (r == null || !r.contains("true")) {
                // Focus moved on before the press landed — clear the stale flag so
                // the next OK reaches the page instead of being swallowed again.
                editableFocused = false;
                return;
            }
            fieldActivated = true;
            keyboardOpenedAt = System.currentTimeMillis();
            InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
            if (imm == null || web == null) return;
            web.requestFocus();
            imm.restartInput(web); // re-read the field now that it accepts input
            // Explicit, for the reason given on activateField: Fire TV's
            // keyboard declines an implicit request while reporting success.
            if (!imm.showSoftInput(web, 0)) {
                imm.toggleSoftInput(InputMethodManager.SHOW_FORCED, 0);
            }
        });
    }

    private void handleBackFromPlayer() {
        if (!pageLoaded) { showStations(); return; }
        js("window.__swtvBack ? __swtvBack() : false", result -> {
            if (result != null && result.contains("true")) return; // a drawer was closed
            if (web != null && web.canGoBack()) {
                // The click navigated the WebView to a real new page (an
                // external link, not an in-app drawer) rather than opening a
                // dialog — return to the exact previous page instead of
                // jumping out to the station list.
                web.goBack();
                return;
            }
            long now = System.currentTimeMillis();
            if (now - lastBackInPicker < BACK_WINDOW_MS) {
                // The second of a double BACK that began on the picker, whose
                // first press brought the playing station forward: the viewer
                // asked to exit, as the picker's legend promises.
                finish();
            } else if (now - lastBackInPlayer < BACK_WINDOW_MS) {
                showStations(); // audio keeps playing while browsing the list
            } else {
                lastBackInPlayer = now;
                Toast.makeText(this, "Press BACK again for the station list", Toast.LENGTH_SHORT).show();
            }
        });
    }

    private void handleBackFromStations() {
        long now = System.currentTimeMillis();
        if (currentUrl != null && pageLoaded) {
            // A station is playing — BACK returns to it, double-BACK exits
            // (the second press lands in the player; see handleBackFromPlayer).
            if (now - lastBackInPicker < BACK_WINDOW_MS) {
                finish();
            } else {
                lastBackInPicker = now;
                lastBackInPlayer = 0;
                // Back to what is actually playing, which is what this branch
                // is guarded on — no need to consult the remembered pointer.
                openStation(indexOfUrl(currentUrl));
            }
        } else {
            if (now - lastBackInPicker < BACK_WINDOW_MS) {
                finish();
            } else {
                lastBackInPicker = now;
                Toast.makeText(this, "Press BACK again to exit", Toast.LENGTH_SHORT).show();
            }
        }
    }

    /* ------------------------------------------------------------------ */
    /* Player menu                                                         */
    /* ------------------------------------------------------------------ */

    private void showMenu() {
        String name = currentStationName();
        new Sheet(this, palette)
                .kicker("PLAYER")
                .title(name.isEmpty() ? "Wave TV" : name)
                .item("Voice request", Sheet.PLAIN, this::startVoiceRequest)
                .item("Sleep timer  ·  " + sleepHours() + "h", Sheet.PLAIN, this::showSleepDialog)
                .item("Station list", Sheet.PLAIN, this::showStations)
                .item("Reload player", Sheet.PLAIN, () -> {
                    if (currentUrl != null) loadStation(currentUrl);
                })
                .item("Exit Wave TV", Sheet.PLAIN, this::finish)
                .hint("▲ ▼ CHOOSE  ·  OK SELECT  ·  BACK CLOSE")
                .width(480)
                .show();
    }

    /* ------------------------------------------------------------------ */
    /* Sleep timer                                                         */
    /* ------------------------------------------------------------------ */

    /**
     * A masthead chip. Square rather than a pill, in small letterspaced caps:
     * the rounded pills were the one soft shape on a screen whose every other
     * edge — rules, panel, art, transport — is a right angle.
     */
    private android.widget.Button buildChip(String label, View.OnClickListener onClick) {
        final android.widget.Button b = new android.widget.Button(this);
        b.setText(label);
        b.setAllCaps(true);
        b.setTextSize(11);
        b.setTypeface(Typeface.MONOSPACE);
        b.setLetterSpacing(0.1f);
        b.setTextColor(Colors.INK);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        b.setPadding(dp(14), dp(8), dp(14), dp(8));
        b.setStateListAnimator(null);
        final GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(4));
        b.setBackground(bg);
        b.setOnFocusChangeListener((v, has) -> styleChip(b, has));
        b.setOnClickListener(onClick);
        chips.add(b);
        chipBgs.put(b, bg);
        styleChip(b, false);
        return b;
    }

    /**
     * The app's one focus treatment, the same as in every pop-up and on the
     * settings page: the thing under the remote is tinted and ringed in the
     * accent, like a focused station row, and nothing else on screen is. At rest a chip is
     * a quiet outline; the update chip is news rather than furniture, so it
     * rests on an accent-tinted fill with its lamp instead.
     */
    private void styleChip(android.widget.Button b, boolean focused) {
        GradientDrawable bg = chipBgs.get(b);
        if (bg == null) return;
        if (focused) {
            Sheet.focusLook(this, b, bg, palette.bg, palette);
        } else if (b == updateChip) {
            bg.setColor(Colors.blend(palette.bg, palette.accent, 0.16f));
            bg.setStroke(0, Color.TRANSPARENT);
            b.setTextColor(palette.ink);
        } else {
            bg.setColor(Color.TRANSPARENT);
            bg.setStroke(dp(2), Colors.withAlpha(palette.ink, 60));
            b.setTextColor(palette.ink);
        }
        // Each mark is drawn in its button's text colour, so it follows focus
        // and the theme without any bookkeeping of its own.
        android.graphics.drawable.Drawable mark = b.getCompoundDrawables()[0];
        if (mark instanceof ThemeGlyph) ((ThemeGlyph) mark).tint(b.getCurrentTextColor());
    }

    /** Show the UPDATE READY chip exactly while a newer version is known. */
    private void refreshUpdateChip() {
        if (updateChip == null || updates == null) return;
        String v = updates.pendingVersion();
        boolean show = v != null;
        if (!show && updateChip.hasFocus()) addChip.requestFocus();
        updateChip.setContentDescription(show ? "Wave TV " + v + " is ready to install" : null);
        updateChip.setVisibility(show ? View.VISIBLE : View.GONE);
        styleChip(updateChip, updateChip.hasFocus());
        if (settingsVisible()) restyleSettingButtons();
    }

    private int sleepHours() {
        int h = prefs().getInt(KEY_SLEEP_HOURS, SLEEP_HOURS_DEFAULT);
        return h < 1 || h > SLEEP_HOURS_MAX ? SLEEP_HOURS_DEFAULT : h;
    }

    /** Stops the stream after the chosen run-time; play again to restart it. */
    private final Runnable sleepTimer = new Runnable() {
        @Override
        public void run() {
            sleepAt = 0;
            js("window.__swtvStop ? __swtvStop() : false", r -> {
                // also lets the screen sleep, which is the point of the timer
                applyPlayback(false);
                Toast.makeText(MainActivity.this,
                        "Sleep timer — stream stopped after " + sleepHours() + "h. Press play to resume.",
                        Toast.LENGTH_LONG).show();
            });
        }
    };

    /** When the sleep timer will stop the stream (elapsedRealtime), or 0 if it isn't running. */
    private long sleepAt = 0;

    /** (Re)start the countdown — called whenever playback begins. */
    private void armSleepTimer() {
        ui.removeCallbacks(sleepTimer);
        long ms = sleepHours() * 60L * 60L * 1000L;
        sleepAt = android.os.SystemClock.elapsedRealtime() + ms;
        ui.postDelayed(sleepTimer, ms);
    }

    private void cancelSleepTimer() {
        ui.removeCallbacks(sleepTimer);
        sleepAt = 0;
    }

    /** The hours as a row of buttons, the current length marked, the end time spelled out. */
    private void showSleepDialog() {
        final Sheet sh = new Sheet(this, palette).kicker("SLEEP TIMER").title("Stop the stream after")
                .width(620);
        final java.text.DateFormat clock = android.text.format.DateFormat.getTimeFormat(this);
        final int current = sleepHours();
        for (int h = 1; h <= SLEEP_HOURS_MAX; h++) {
            final int hours = h;
            sh.button(h + "H", h == current ? Sheet.CURRENT : Sheet.PLAIN, () -> {
                prefs().edit().putInt(KEY_SLEEP_HOURS, hours).apply();
                // The new length starts counting now, if anything is playing;
                // otherwise it starts when playback does.
                if (audioLive) armSleepTimer();
                if (npStatus != null && npStatus.length() > 0) npStatus.setText(statusLine(lastBitrate));
                if (settingsVisible()) restyleSettingButtons();
                if (sleepChip != null) labelChip(sleepChip);
                Toast.makeText(this, "Sleep timer set to " + hours + "h", Toast.LENGTH_SHORT).show();
            });
            // What this choice would mean, spelled out as the remote passes over it.
            sh.onFocus(() -> {
                TextView t = sh.lastText();
                if (t == null) return;
                t.setText(audioLive
                        ? "Ends at " + clock.format(new java.util.Date(
                                System.currentTimeMillis() + hours * 3_600_000L))
                                + ", then the TV can sleep."
                        : "Counts from when the stream starts.");
            });
            if (h == current) sh.focus();
        }
        sh.text(" ").hint("◀ ▶ CHOOSE  ·  OK SET  ·  " + SLEEP_HOURS_DEFAULT + "H IS THE DEFAULT")
                .show();
    }

    private Sheet errorDialog;

    private void showLoadError(String description) {
        // A failed page can report several errors in a row; one dialog is enough.
        if (gone() || (errorDialog != null && errorDialog.isShowing())) return;
        String name = currentStationName();
        errorDialog = new Sheet(this, palette)
                .kicker("CAN'T REACH THE STATION")
                .title(name.isEmpty() ? "The station didn't load" : name + " didn't load")
                .text(description
                        + "\n\nIf the station was just switched on, give it a moment and retry.")
                .button("Retry", Sheet.PRIMARY, () -> {
                    if (currentUrl != null) loadStation(currentUrl);
                })
                .button("Station list", Sheet.PLAIN, this::showStations)
                .show();
    }

    /* ------------------------------------------------------------------ */
    /* Shows & schedule                                                    */
    /* ------------------------------------------------------------------ */

    private String lastActiveShow = "";
    private FrameLayout showsPanel;
    private String showsBase;
    private Schedule showsData;
    private long showsFetchedAt;
    private int showsPicked;
    private TextView showsKicker, showsTitle, showsSubtitle, showsTopic,
            showsHostLabel, showsHostName, showsHostTagline, showsHostBio, showsHostInitial, showsNote;
    private android.widget.ImageView showsHostAvatar;
    private LinearLayout showsHostRow, showsList, showsDetail, showsHostBox;
    private FrameLayout showsReader;
    private android.widget.ScrollView showsReaderScroll;
    private final java.util.Map<String, android.graphics.Bitmap> avatarCache = new java.util.HashMap<>();
    private static final long SHOWS_FRESH_MS = 5 * 60 * 1000;

    private boolean showsVisible() {
        return showsPanel != null && showsPanel.getVisibility() == View.VISIBLE;
    }

    /** The station the show page is about: the one tuned, else the last one played. */
    private String showsStationUrl() {
        if (currentUrl != null) return currentUrl;
        String last = lastStationUrl();
        if (last != null && indexOfUrl(last) >= 0) return last;
        return stations.isEmpty() ? null : stations.get(0).url;
    }

    private String stationNameFor(String url) {
        for (Station st : stations) if (st.url.equals(url)) return st.name;
        return "";
    }

    /**
     * The show page: what is on, who is hosting, and what follows today and
     * tomorrow, from the station's published schedule. Wave TV's own screen,
     * like Settings — the station's player page is not touched.
     */
    private void showShows() {
        String url = showsStationUrl();
        String base = url == null ? null : (url.endsWith("/") ? url : url + "/");
        boolean fresh = base != null && base.equals(showsBase) && showsData != null
                && android.os.SystemClock.elapsedRealtime() - showsFetchedAt < SHOWS_FRESH_MS;
        if (!fresh) showsData = null;
        showsPicked = 0; // always open on what is on air
        showsBase = base;
        buildShowsPage(url);
        if (base == null) {
            showsNote("Add a station first, and its shows will be listed here.");
        } else if (fresh) {
            fillShows();
        } else {
            showsNote("Reading the schedule…");
            final String b = base;
            final String active = url.equals(currentUrl) ? lastActiveShow : null;
            offThread(() -> {
                Schedule sch = null;
                HttpURLConnection c = null;
                try {
                    c = Http.open(b, "api/schedule", 6000, store.savedAuth(b));
                    String body;
                    try (InputStream in = c.getInputStream()) {
                        body = Http.readTextCapped(in, Http.MAX_JSON_CHARS);
                    }
                    sch = Schedule.parse(body, active, System.currentTimeMillis());
                } catch (Exception ignored) {
                } finally { Http.close(c); }
                final Schedule got = sch;
                ui.post(() -> {
                    if (!showsVisible() || !b.equals(showsBase)) return;
                    if (got == null || got.blocks.isEmpty()) {
                        showsNote("This station doesn't publish a schedule.");
                        return;
                    }
                    showsData = got;
                    showsFetchedAt = android.os.SystemClock.elapsedRealtime();
                    fillShows();
                });
            });
        }
    }

    /** Redraw in new colours (a theme change), keeping the show the remote is on. */
    private void repaintShows() {
        if (!showsVisible()) return;
        boolean reading = showReaderVisible();
        closeShowReader(false);
        buildShowsPage(showsStationUrl());
        if (showsData != null) fillShows();
        else showsNote(showsNote != null ? showsNote.getText().toString() : "");
        if (reading) openShowReader(showsPicked);
    }

    private void hideShows() {
        closeShowReader(false);
        if (showsPanel == null) return;
        root.removeView(showsPanel);
        showsPanel = null;
        showsList = null;
        stationsPanel.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
        showsChip.requestFocus();
    }

    private TextView showsText(float sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setTextSize(sp);
        t.setTextColor(color);
        t.setTypeface(Typeface.create(Typeface.MONOSPACE, bold ? Typeface.BOLD : Typeface.NORMAL));
        return t;
    }

    /**
     * The same, for the words on a show page that are read rather than
     * scanned: a show's title and subtitle, a host's name, tagline and bio.
     * Times, kickers, side labels and key hints stay with showsText, where
     * monospace is doing a job.
     */
    private TextView showsProse(float sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setTextSize(sp);
        t.setTextColor(color);
        if (bold) Type.proseBold(t); else Type.prose(t);
        return t;
    }

    private void buildShowsPage(String url) {
        if (showsPanel != null) root.removeView(showsPanel);
        showsPanel = new FrameLayout(this);
        showsPanel.setBackgroundColor(palette.bg);
        showsPanel.setClickable(true);

        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setPadding(dp(60), dp(30), dp(60), dp(20));
        showsPanel.addView(page, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.BOTTOM);
        TextView word = showsText(29, palette.ink, true);
        word.setText("WAVE TV");
        word.setLetterSpacing(0.06f);
        header.addView(word);
        String name = url == null ? "" : stationNameFor(url);
        TextView slash = showsText(15, palette.muted, false);
        slash.setText("  /  " + (name.isEmpty() ? "SHOWS" : name.toUpperCase(Locale.US)));
        slash.setLetterSpacing(0.16f);
        slash.setSingleLine(true);
        slash.setEllipsize(android.text.TextUtils.TruncateAt.END);
        slash.setPadding(0, 0, 0, dp(5));
        header.addView(slash);
        LinearLayout.LayoutParams headerLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        headerLp.bottomMargin = dp(14);
        page.addView(header, headerLp);

        View rule = new View(this);
        rule.setBackgroundColor(palette.accent);
        page.addView(rule, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(2)));
        View hair = new View(this);
        hair.setBackgroundColor(Colors.withAlpha(palette.ink, 45));
        LinearLayout.LayoutParams hairLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(1));
        hairLp.topMargin = dp(3);
        page.addView(hair, hairLp);

        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.HORIZONTAL);
        body.setPadding(0, dp(18), 0, dp(10));
        page.addView(body, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        // Left: the show the remote is on, and its host.
        LinearLayout detail = new LinearLayout(this);
        detail.setOrientation(LinearLayout.VERTICAL);
        showsDetail = detail;
        LinearLayout.LayoutParams detailLp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.MATCH_PARENT, 1f);
        detailLp.rightMargin = dp(26);
        body.addView(detail, detailLp);

        // A hairline down the page between the show and the schedule.
        View divider = new View(this);
        divider.setBackgroundColor(Colors.withAlpha(palette.ink, 35));
        LinearLayout.LayoutParams dividerLp = new LinearLayout.LayoutParams(dp(1),
                ViewGroup.LayoutParams.MATCH_PARENT);
        dividerLp.rightMargin = dp(26);
        body.addView(divider, dividerLp);

        showsKicker = showsText(11, palette.accentText, false);
        showsKicker.setLetterSpacing(0.18f);
        detail.addView(showsKicker);
        showsTitle = showsProse(24, palette.ink, true);
        showsTitle.setPadding(0, dp(6), 0, 0);
        showsTitle.setMaxLines(2);
        showsTitle.setEllipsize(android.text.TextUtils.TruncateAt.END);
        detail.addView(showsTitle);
        showsSubtitle = showsProse(14, palette.muted, false);
        showsSubtitle.setPadding(0, dp(3), 0, 0);
        showsSubtitle.setSingleLine(true);
        showsSubtitle.setEllipsize(android.text.TextUtils.TruncateAt.END);
        detail.addView(showsSubtitle);
        showsTopic = showsProse(13, palette.ink, false);
        showsTopic.setPadding(0, dp(10), 0, 0);
        showsTopic.setLineSpacing(0, 1.3f);
        showsTopic.setEllipsize(android.text.TextUtils.TruncateAt.END);
        detail.addView(showsTopic);
        showsNote = showsProse(14, palette.muted, false);
        showsNote.setPadding(0, dp(10), 0, 0);
        showsNote.setVisibility(View.GONE);
        detail.addView(showsNote);

        showsHostRow = new LinearLayout(this);
        showsHostRow.setOrientation(LinearLayout.HORIZONTAL);
        showsHostRow.setGravity(Gravity.CENTER_VERTICAL);
        showsHostRow.setPadding(0, dp(12), 0, 0);
        LinearLayout.LayoutParams hostLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hostLp.topMargin = dp(14);
        View hostRule = new View(this);
        hostRule.setBackgroundColor(Colors.withAlpha(palette.ink, 35));
        LinearLayout hostBox = new LinearLayout(this);
        hostBox.setOrientation(LinearLayout.VERTICAL);
        showsHostBox = hostBox;
        hostBox.addView(hostRule, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(1)));
        hostBox.addView(showsHostRow);
        detail.addView(hostBox, hostLp);

        // A round portrait, or the host's initial while it loads or if there is none.
        FrameLayout portrait = new FrameLayout(this);
        GradientDrawable disc = new GradientDrawable();
        disc.setShape(GradientDrawable.OVAL);
        disc.setColor(Colors.blend(palette.bg, palette.accent, 0.28f));
        portrait.setBackground(disc);
        portrait.setOutlineProvider(new android.view.ViewOutlineProvider() {
            @Override
            public void getOutline(View v, android.graphics.Outline o) {
                o.setOval(0, 0, v.getWidth(), v.getHeight());
            }
        });
        portrait.setClipToOutline(true);
        showsHostInitial = showsText(26, palette.ink, true);
        showsHostInitial.setGravity(Gravity.CENTER);
        portrait.addView(showsHostInitial, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        showsHostAvatar = new android.widget.ImageView(this);
        showsHostAvatar.setScaleType(android.widget.ImageView.ScaleType.CENTER_CROP);
        portrait.addView(showsHostAvatar, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        LinearLayout.LayoutParams portraitLp = new LinearLayout.LayoutParams(dp(60), dp(60));
        portraitLp.rightMargin = dp(16);
        showsHostRow.addView(portrait, portraitLp);

        LinearLayout hostWords = new LinearLayout(this);
        hostWords.setOrientation(LinearLayout.VERTICAL);
        showsHostRow.addView(hostWords, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        showsHostLabel = showsText(10, palette.muted, false);
        showsHostLabel.setLetterSpacing(0.18f);
        showsHostLabel.setText("YOUR HOST");
        hostWords.addView(showsHostLabel);
        showsHostName = showsProse(18, palette.ink, true);
        showsHostName.setPadding(0, dp(3), 0, 0);
        hostWords.addView(showsHostName);
        showsHostTagline = showsProse(12, palette.muted, false);
        showsHostTagline.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.ITALIC));
        showsHostTagline.setPadding(0, dp(3), 0, 0);
        hostWords.addView(showsHostTagline);
        // The bio runs the full width under the portrait, not beside it.
        showsHostBio = showsProse(12, Colors.blend(palette.ink, palette.muted, 0.35f), false);
        showsHostBio.setPadding(0, dp(9), 0, 0);
        showsHostBio.setLineSpacing(0, 1.3f);
        showsHostBio.setEllipsize(android.text.TextUtils.TruncateAt.END);
        hostBox.addView(showsHostBio);
        hostBox.setVisibility(View.GONE);

        // Right: what is on and what follows. The remote moves down it; the
        // left side follows the show it is on.
        LinearLayout side = new LinearLayout(this);
        side.setOrientation(LinearLayout.VERTICAL);
        body.addView(side, new LinearLayout.LayoutParams(dp(268),
                ViewGroup.LayoutParams.MATCH_PARENT));
        TextView sideLabel = showsText(11, palette.muted, false);
        sideLabel.setLetterSpacing(0.18f);
        sideLabel.setText("TODAY AND TOMORROW");
        side.addView(sideLabel);
        View sideRule = new View(this);
        sideRule.setBackgroundColor(Colors.withAlpha(palette.ink, 35));
        LinearLayout.LayoutParams sideRuleLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(1));
        sideRuleLp.topMargin = dp(7);
        sideRuleLp.bottomMargin = dp(6);
        side.addView(sideRule, sideRuleLp);
        android.widget.ScrollView scroll = new android.widget.ScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);
        showsList = new LinearLayout(this);
        showsList.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(showsList);
        side.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        LinearLayout foot = new LinearLayout(this);
        foot.setOrientation(LinearLayout.HORIZONTAL);
        View footRule = new View(this);
        footRule.setBackgroundColor(Colors.withAlpha(palette.ink, 35));
        page.addView(footRule, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(1)));
        TextView keys = showsText(10, palette.muted, false);
        keys.setLetterSpacing(0.12f);
        keys.setText("▲ ▼  SCHEDULE  ·  OK  READ IN FULL");
        foot.addView(keys, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView back = showsText(10, palette.muted, false);
        back.setLetterSpacing(0.12f);
        back.setText("BACK HOME");
        foot.addView(back);
        LinearLayout.LayoutParams footLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        footLp.topMargin = dp(10);
        page.addView(foot, footLp);

        root.addView(showsPanel, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        stationsPanel.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        // Something must hold focus while the schedule loads, or the remote's
        // keys would go nowhere; the panel itself takes it until rows arrive.
        showsPanel.setFocusable(true);
        showsPanel.requestFocus();
    }

    /** A message in place of the schedule: loading, none published, no station. */
    private void showsNote(String text) {
        if (showsNote == null) return;
        showsKicker.setText("");
        showsTitle.setText("");
        showsSubtitle.setText("");
        showsTopic.setText("");
        showsHostBox.setVisibility(View.GONE);
        showsNote.setText(text);
        showsNote.setVisibility(View.VISIBLE);
    }

    private void fillShows() {
        if (showsList == null || showsData == null) return;
        showsNote.setVisibility(View.GONE);
        showsList.removeAllViews();
        View pick = null;
        for (int i = 0; i < showsData.blocks.size(); i++) {
            View row = scheduleRow(showsData.blocks.get(i), i);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.bottomMargin = dp(4);
            showsList.addView(row, lp);
            if (i == showsPicked) pick = row;
        }
        if (pick == null && showsList.getChildCount() > 0) pick = showsList.getChildAt(0);
        showsPanel.setFocusable(false);
        if (pick != null) pick.requestFocus();
        showBlockDetail(Math.min(showsPicked, showsData.blocks.size() - 1));
    }

    private View scheduleRow(final Schedule.Block b, final int index) {
        final LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setFocusable(true);
        row.setClickable(true);
        row.setPadding(dp(10), dp(7), dp(10), dp(7));
        final GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(4));
        row.setBackground(bg);

        TextView when = showsText(11, b.onAir ? palette.accentText : palette.muted, false);
        when.setLetterSpacing(0.06f);
        when.setText(b.onAir ? "ON AIR" : blockTime(b.startMs, true));
        when.setPadding(0, dp(2), 0, 0);
        row.addView(when, new LinearLayout.LayoutParams(dp(74),
                ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout words = new LinearLayout(this);
        words.setOrientation(LinearLayout.VERTICAL);
        final TextView name = showsProse(13, palette.ink, true);
        name.setText(b.show.title());
        name.setSingleLine(true);
        name.setEllipsize(android.text.TextUtils.TruncateAt.END);
        words.addView(name);
        if (b.show.host != null && !b.show.host.name.isEmpty()) {
            TextView with = showsProse(11, palette.muted, false);
            with.setText("with " + b.show.host.name);
            with.setSingleLine(true);
            with.setEllipsize(android.text.TextUtils.TruncateAt.END);
            words.addView(with);
        }
        row.addView(words, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        final int rest = b.onAir ? Colors.blend(palette.bg, palette.ink, 0.07f) : Color.TRANSPARENT;
        bg.setColor(rest);
        row.setOnFocusChangeListener((v, has) -> {
            if (has) {
                bg.setColor(Colors.blend(palette.bg, palette.accent, 0.22f));
                bg.setStroke(dp(3), palette.accent);
                showsPicked = index;
                showBlockDetail(index);
            } else {
                bg.setColor(rest);
                bg.setStroke(0, Color.TRANSPARENT);
            }
        });
        row.setOnClickListener(v -> openShowReader(index));
        return row;
    }

    /**
     * Let the write-up and the bio take whatever height the page has, rather
     * than fixed line counts that cut them short with room to spare. Both are
     * first laid out whole; if together they overflow, the write-up gives up
     * lines first (down to four), then the bio (down to two). OK opens the
     * whole of both.
     */
    private void fitShowText() {
        if (showsDetail == null) return;
        showsTopic.setMaxLines(Integer.MAX_VALUE);
        showsHostBio.setMaxLines(Integer.MAX_VALUE);
        final LinearLayout detail = showsDetail;
        detail.requestLayout();
        if (fitPending) return;
        fitPending = true;
        // Measured once the whole-text layout has happened, not before it.
        detail.getViewTreeObserver().addOnGlobalLayoutListener(
                new android.view.ViewTreeObserver.OnGlobalLayoutListener() {
            @Override
            public void onGlobalLayout() {
                detail.getViewTreeObserver().removeOnGlobalLayoutListener(this);
                fitPending = false;
                if (detail == showsDetail && detail.getHeight() > 0) fitShowTextNow(detail);
            }
        });
    }

    private boolean fitPending;

    private void fitShowTextNow(LinearLayout detail) {
        // Each part's natural height, measured on its own: the column itself
        // squeezes whatever comes last into the room left, so its laid-out
        // heights never show an overflow.
        int width = detail.getWidth() - detail.getPaddingLeft() - detail.getPaddingRight();
        int wSpec = View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY);
        int hSpec = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED);
        int used = detail.getPaddingTop() + detail.getPaddingBottom();
        for (int i = 0; i < detail.getChildCount(); i++) {
            View c = detail.getChildAt(i);
            if (c.getVisibility() == View.GONE) continue;
            ViewGroup.MarginLayoutParams lp = (ViewGroup.MarginLayoutParams) c.getLayoutParams();
            c.measure(wSpec, hSpec);
            used += c.getMeasuredHeight() + lp.topMargin + lp.bottomMargin;
        }
        // Those measurements replaced the laid-out ones; lay out again either way.
        detail.requestLayout();
        int over = used - detail.getHeight();
        if (over <= 0) return;
        int topicLines = showsTopic.getVisibility() == View.VISIBLE && showsTopic.getLayout() != null
                ? showsTopic.getLineCount() : 0;
        int bioLines = showsHostBio.getVisibility() == View.VISIBLE
                && showsHostBox.getVisibility() == View.VISIBLE && showsHostBio.getLayout() != null
                ? showsHostBio.getLineCount() : 0;
        int topicH = Math.max(1, showsTopic.getLineHeight());
        int bioH = Math.max(1, showsHostBio.getLineHeight());
        // The show's own write-up matters more on this page than the host's
        // bio: the bio gives way first (to two lines), then the write-up (to
        // three), then whatever else it takes. OK shows both whole.
        int cutBio = Math.min(Math.max(0, bioLines - 2), ceilDiv(over, bioH));
        over -= cutBio * bioH;
        int cutTopic = over > 0 ? Math.min(Math.max(0, topicLines - 3), ceilDiv(over, topicH)) : 0;
        over -= cutTopic * topicH;
        if (over > 0 && bioLines > 0) {
            int more = Math.min(bioLines - cutBio, ceilDiv(over, bioH));
            cutBio += more;
            over -= more * bioH;
        }
        if (over > 0) cutTopic = Math.min(Math.max(0, topicLines - 1), cutTopic + ceilDiv(over, topicH));
        if (topicLines > 0) showsTopic.setMaxLines(Math.max(1, topicLines - cutTopic));
        if (bioLines > 0) {
            int keep = bioLines - cutBio;
            showsHostBio.setVisibility(keep > 0 ? View.VISIBLE : View.GONE);
            if (keep > 0) showsHostBio.setMaxLines(keep);
        }
    }

    private static int ceilDiv(int a, int b) {
        return (a + b - 1) / b;
    }

    private boolean showReaderVisible() {
        return showsReader != null;
    }

    /**
     * The whole of a show's write-up and its host's bio, on a page of their
     * own that the remote scrolls. BACK returns to the schedule, on the same
     * show.
     */
    private void openShowReader(int index) {
        if (showsData == null || index < 0 || index >= showsData.blocks.size()) return;
        closeShowReader(false);
        Schedule.Block b = showsData.blocks.get(index);
        Schedule.Show s = b.show;

        showsReader = new FrameLayout(this);
        showsReader.setBackgroundColor(palette.bg);
        showsReader.setClickable(true);
        showsReaderScroll = new android.widget.ScrollView(this);
        showsReaderScroll.setVerticalScrollBarEnabled(true);
        showsReaderScroll.setFocusable(false);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(120), dp(36), dp(120), dp(40));
        showsReaderScroll.addView(col);
        showsReader.addView(showsReaderScroll, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        TextView kicker = showsText(12, palette.accentText, false);
        kicker.setLetterSpacing(0.18f);
        kicker.setText(showsKicker.getText());
        if (showsKicker.getText().length() == 0 || index != showsPicked) {
            kicker.setText(b.onAir
                    ? "ON AIR NOW  ·  UNTIL " + blockTime(b.endMs, false)
                    : blockTime(b.startMs, true) + "  –  " + blockTime(b.endMs, false));
        }
        col.addView(kicker);
        TextView title = showsProse(28, palette.ink, true);
        title.setText(s.title());
        title.setPadding(0, dp(8), 0, 0);
        col.addView(title);
        if (!s.subtitle().isEmpty()) {
            TextView sub = showsProse(16, palette.muted, false);
            sub.setText(s.subtitle());
            sub.setPadding(0, dp(4), 0, 0);
            col.addView(sub);
        }
        if (!s.topic.isEmpty()) {
            TextView topic = showsProse(15, palette.ink, false);
            topic.setText(s.topic);
            topic.setLineSpacing(0, 1.4f);
            topic.setPadding(0, dp(16), 0, 0);
            col.addView(topic);
        }
        Schedule.Host h = s.host;
        if (h != null && !h.name.isEmpty()) {
            View rule = new View(this);
            rule.setBackgroundColor(Colors.withAlpha(palette.ink, 35));
            LinearLayout.LayoutParams ruleLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(1));
            ruleLp.topMargin = dp(22);
            ruleLp.bottomMargin = dp(16);
            col.addView(rule, ruleLp);

            LinearLayout who = new LinearLayout(this);
            who.setOrientation(LinearLayout.HORIZONTAL);
            who.setGravity(Gravity.CENTER_VERTICAL);
            FrameLayout portrait = new FrameLayout(this);
            GradientDrawable disc = new GradientDrawable();
            disc.setShape(GradientDrawable.OVAL);
            disc.setColor(Colors.blend(palette.bg, palette.accent, 0.28f));
            portrait.setBackground(disc);
            portrait.setOutlineProvider(new android.view.ViewOutlineProvider() {
                @Override
                public void getOutline(View v, android.graphics.Outline o) {
                    o.setOval(0, 0, v.getWidth(), v.getHeight());
                }
            });
            portrait.setClipToOutline(true);
            TextView initial = showsText(30, palette.ink, true);
            initial.setGravity(Gravity.CENTER);
            initial.setText(h.name.substring(0, 1).toUpperCase(Locale.getDefault()));
            portrait.addView(initial, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            android.widget.ImageView pic = new android.widget.ImageView(this);
            pic.setScaleType(android.widget.ImageView.ScaleType.CENTER_CROP);
            if (h.avatarPath != null && showsBase != null) pic.setImageBitmap(avatarCache.get(showsBase + h.avatarPath));
            portrait.addView(pic, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            LinearLayout.LayoutParams pLp = new LinearLayout.LayoutParams(dp(84), dp(84));
            pLp.rightMargin = dp(20);
            who.addView(portrait, pLp);
            LinearLayout names = new LinearLayout(this);
            names.setOrientation(LinearLayout.VERTICAL);
            TextView label = showsText(11, palette.muted, false);
            label.setLetterSpacing(0.18f);
            label.setText(b.onAir ? "YOUR HOST" : "HOSTED BY");
            names.addView(label);
            TextView name = showsProse(22, palette.ink, true);
            name.setText(h.name);
            name.setPadding(0, dp(4), 0, 0);
            names.addView(name);
            if (!h.tagline.isEmpty()) {
                TextView tag = showsProse(14, palette.muted, false);
                tag.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.ITALIC));
                tag.setText("“" + h.tagline + "”");
                tag.setPadding(0, dp(4), 0, 0);
                names.addView(tag);
            }
            who.addView(names, new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            col.addView(who);
            if (!h.bio.isEmpty()) {
                TextView bio = showsProse(14, Colors.blend(palette.ink, palette.muted, 0.25f), false);
                bio.setText(h.bio);
                bio.setLineSpacing(0, 1.4f);
                bio.setPadding(0, dp(14), 0, 0);
                col.addView(bio);
            }
        }
        TextView hint = showsText(10, palette.muted, false);
        hint.setLetterSpacing(0.12f);
        hint.setText("▲ ▼  SCROLL  ·  BACK  TO THE SCHEDULE");
        hint.setPadding(0, dp(28), 0, 0);
        col.addView(hint);

        root.addView(showsReader, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        if (showsPanel != null) showsPanel.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        // The page holds focus itself, so up and down reach onKeyDown and
        // scroll it, instead of hunting for something to move to.
        showsReader.setFocusable(true);
        showsReader.requestFocus();
    }

    private void closeShowReader(boolean refocus) {
        if (showsReader == null) return;
        root.removeView(showsReader);
        showsReader = null;
        showsReaderScroll = null;
        if (showsPanel != null) showsPanel.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
        if (refocus && showsList != null && showsPicked < showsList.getChildCount()) {
            showsList.getChildAt(showsPicked).requestFocus();
        }
    }

    /** "11 PM", or "MON 6 AM" for a show on another day than today. */
    private String blockTime(long ms, boolean withDay) {
        java.util.Calendar now = java.util.Calendar.getInstance();
        java.util.Calendar at = java.util.Calendar.getInstance();
        at.setTimeInMillis(ms);
        String time = android.text.format.DateFormat.is24HourFormat(this)
                ? new java.text.SimpleDateFormat("HH:mm", Locale.getDefault()).format(at.getTime())
                : new java.text.SimpleDateFormat(at.get(java.util.Calendar.MINUTE) == 0 ? "h a" : "h:mm a",
                        Locale.getDefault()).format(at.getTime());
        boolean otherDay = at.get(java.util.Calendar.DAY_OF_YEAR) != now.get(java.util.Calendar.DAY_OF_YEAR)
                || at.get(java.util.Calendar.YEAR) != now.get(java.util.Calendar.YEAR);
        if (withDay && otherDay) {
            time = new java.text.SimpleDateFormat("EEE", Locale.getDefault()).format(at.getTime()) + " " + time;
        }
        return time.toUpperCase(Locale.getDefault());
    }

    private void showBlockDetail(int index) {
        if (showsData == null || index < 0 || index >= showsData.blocks.size()) return;
        Schedule.Block b = showsData.blocks.get(index);
        Schedule.Show s = b.show;
        showsKicker.setText(b.onAir
                ? "ON AIR NOW  ·  UNTIL " + blockTime(b.endMs, false)
                : blockTime(b.startMs, true) + "  –  " + blockTime(b.endMs, false));
        showsTitle.setText(s.title());
        showsSubtitle.setText(s.subtitle());
        showsSubtitle.setVisibility(s.subtitle().isEmpty() ? View.GONE : View.VISIBLE);
        showsTopic.setText(s.topic);
        showsTopic.setVisibility(s.topic.isEmpty() ? View.GONE : View.VISIBLE);

        final Schedule.Host h = s.host;
        boolean hasHost = h != null && !h.name.isEmpty();
        showsHostBox.setVisibility(hasHost ? View.VISIBLE : View.GONE);
        fitShowText();
        if (!hasHost) return;
        showsHostLabel.setText(b.onAir ? "YOUR HOST" : "HOSTED BY");
        showsHostName.setText(h.name);
        showsHostTagline.setText(h.tagline.isEmpty() ? "" : "“" + h.tagline + "”");
        showsHostTagline.setVisibility(h.tagline.isEmpty() ? View.GONE : View.VISIBLE);
        showsHostBio.setText(h.bio);
        showsHostBio.setVisibility(h.bio.isEmpty() ? View.GONE : View.VISIBLE);
        fitShowText();
        showsHostInitial.setText(h.name.substring(0, 1).toUpperCase(Locale.getDefault()));
        showsHostAvatar.setImageBitmap(null);
        if (h.avatarPath == null || showsBase == null) return;
        final String key = showsBase + h.avatarPath;
        if (avatarCache.containsKey(key)) {
            showsHostAvatar.setImageBitmap(avatarCache.get(key));
            return;
        }
        final String base = showsBase;
        final int px = dp(68);
        offThread(() -> {
            // Subwave lists portraits as /persona-avatar/<id> but serves them
            // under /api; the listed path is the fallback, for a station that
            // serves it as written.
            android.graphics.Bitmap bmp = null;
            String[] tries = h.avatarPath.startsWith("api/")
                    ? new String[]{h.avatarPath}
                    : new String[]{"api/" + h.avatarPath, h.avatarPath};
            for (String path : tries) {
                HttpURLConnection c = null;
                try {
                    c = Http.open(base, path, 5000, store.savedAuth(base));
                    if (c.getResponseCode() != 200) continue;
                    String type = c.getContentType();
                    if (type != null && !type.startsWith("image/")) continue;
                    byte[] data;
                    try (InputStream in = c.getInputStream()) {
                        data = Http.readBytesCapped(in, Http.MAX_COVER_BYTES);
                    }
                    if (data != null) bmp = Http.decodeCover(data, px);
                } catch (Exception ignored) {
                } finally { Http.close(c); }
                if (bmp != null) break;
            }
            final android.graphics.Bitmap out = bmp;
            ui.post(() -> {
                // Remembered even when missing, so a host with no portrait
                // isn't asked for again on every pass down the list.
                if (avatarCache.size() > 40) avatarCache.clear();
                avatarCache.put(key, out);
                if (!showsVisible() || showsHostName == null
                        || !h.name.contentEquals(showsHostName.getText())) return;
                showsHostAvatar.setImageBitmap(out);
            });
        });
    }

    /* ------------------------------------------------------------------ */
    /* Settings                                                            */
    /* ------------------------------------------------------------------ */

    /** A button whose "chosen" look depends on a setting. */
    private interface Chosen { boolean get(); }

    private static final class SetButton {
        final android.widget.Button b;
        final GradientDrawable bg;
        final Chosen chosen;
        SetButton(android.widget.Button b, GradientDrawable bg, Chosen chosen) {
            this.b = b;
            this.bg = bg;
            this.chosen = chosen;
        }
    }

    private FrameLayout settingsPanel;
    private final ArrayList<SetButton> settingButtons = new ArrayList<>();
    private TextView sleepRowValue, updatesRowText;

    private boolean settingsVisible() {
        return settingsPanel != null && settingsPanel.getVisibility() == View.VISIBLE;
    }

    /**
     * The settings page: everything the masthead used to carry as cryptic
     * chips, plus the few choices that had no home at all. A full screen of
     * Wave TV's own, over the station list — never over the station's player.
     * Rebuilt each time it opens, so it always shows the colours and values
     * of the moment.
     */
    private void showSettings(String focusRow) {
        // Rebuilt while open (a theme change): keep the remote on the same button.
        String keep = null;
        if (settingsPanel != null) {
            View f = settingsPanel.findFocus();
            if (f instanceof android.widget.Button) keep = ((android.widget.Button) f).getText().toString();
            root.removeView(settingsPanel);
        }
        settingButtons.clear();
        settingsPanel = new FrameLayout(this);
        settingsPanel.setBackgroundColor(palette.bg);
        settingsPanel.setClickable(true);

        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setPadding(dp(60), dp(30), dp(60), dp(22));
        settingsPanel.addView(page, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.BOTTOM);
        TextView word = new TextView(this);
        word.setText("WAVE TV");
        word.setTextColor(palette.ink);
        word.setTextSize(29);
        word.setLetterSpacing(0.06f);
        word.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
        header.addView(word);
        TextView slash = new TextView(this);
        slash.setText("  /  SETTINGS");
        slash.setTextColor(palette.muted);
        slash.setTextSize(15);
        slash.setLetterSpacing(0.16f);
        slash.setTypeface(Typeface.MONOSPACE);
        slash.setPadding(0, 0, 0, dp(5));
        header.addView(slash);
        LinearLayout.LayoutParams headerLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        headerLp.bottomMargin = dp(14);
        page.addView(header, headerLp);

        View rule = new View(this);
        rule.setBackgroundColor(palette.accent);
        page.addView(rule, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(2)));
        View hair = new View(this);
        hair.setBackgroundColor(Colors.withAlpha(palette.ink, 45));
        LinearLayout.LayoutParams hairLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(1));
        hairLp.topMargin = dp(3);
        page.addView(hair, hairLp);

        android.widget.ScrollView scroll = new android.widget.ScrollView(this);
        scroll.setFillViewport(true);
        LinearLayout rows = new LinearLayout(this);
        rows.setOrientation(LinearLayout.VERTICAL);
        rows.setPadding(0, dp(6), 0, dp(6));
        scroll.addView(rows);
        page.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        View first = null, wanted = null;

        // Theme
        LinearLayout r = settingRow(rows, "Theme",
                "Match station takes on the colours of whatever is tuned.");
        first = settingButton(r, "DARK", () -> THEME_DARK.equals(themeMode()),
                () -> setThemeMode(THEME_DARK));
        settingButton(r, "LIGHT", () -> THEME_LIGHT.equals(themeMode()),
                () -> setThemeMode(THEME_LIGHT));
        settingButton(r, "MATCH STATION", () -> THEME_STATION.equals(themeMode()),
                () -> setThemeMode(THEME_STATION));

        // What happens on launch
        r = settingRow(rows, "When Wave TV opens",
                "Your stations always show; should the last one start playing too?");
        settingButton(r, "PLAY LAST STATION", this::autoplayOn,
                () -> prefs().edit().putBoolean(KEY_AUTOPLAY, true).apply());
        settingButton(r, "WAIT FOR ME", () -> !autoplayOn(),
                () -> prefs().edit().putBoolean(KEY_AUTOPLAY, false).apply());

        // Sleep timer
        r = settingRow(rows, "Sleep timer",
                "Stops the stream after a while, so the TV can go to sleep too.");
        android.widget.Button sleepBtn = settingButton(r, sleepLabel(), null, this::showSleepDialog);
        sleepRowValue = sleepBtn;

        // Updates
        if (updates.enabled()) {
            r = settingRow(rows, "Updates", updatesLine());
            updatesRowText = (TextView) ((LinearLayout) r.getChildAt(0)).getChildAt(1);
            android.widget.Button check = settingButton(r,
                    updates.pendingVersion() != null ? "INSTALL " + updates.pendingVersion()
                            : "CHECK NOW", null,
                    () -> {
                        if (updates.pendingVersion() != null) updates.offerKnown();
                        else updates.checkNow();
                    });
            if ("updates".equals(focusRow)) wanted = check;
        } else {
            r = settingRow(rows, "Updates", "Version " + appVersion().replaceFirst("^v", "")
                    + "  ·  your app store keeps Wave TV up to date");
        }

        // About
        r = settingRow(rows, "About", "A community player for Subwave stations. "
                + "Wave TV collects nothing.");
        settingButton(r, "PRIVACY  ›", null, this::showPrivacy);

        // Footer legend
        View footRule = new View(this);
        footRule.setBackgroundColor(Colors.withAlpha(palette.ink, 45));
        page.addView(footRule, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(1)));
        LinearLayout foot = new LinearLayout(this);
        foot.setOrientation(LinearLayout.HORIZONTAL);
        foot.setPadding(0, dp(9), 0, 0);
        TextView legend = footLabel("▲ ▼ ROW  ·  ◀ ▶ CHOOSE  ·  OK SET", 0.08f);
        legend.setTextColor(Colors.withAlpha(palette.muted, 150));
        foot.addView(legend, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView home = footLabel("BACK HOME", 0.08f);
        home.setTextColor(Colors.withAlpha(palette.muted, 150));
        foot.addView(home);
        page.addView(foot);

        restyleSettingButtons();
        root.addView(settingsPanel, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        // The list sits underneath, still drawn. Focus search is geometric and
        // doesn't care what is covered, so without this the D-pad could walk
        // off the settings page onto a station nobody can see.
        stationsPanel.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        if (keep != null) {
            for (SetButton sb : settingButtons) {
                if (keep.contentEquals(sb.b.getText())) { wanted = sb.b; break; }
            }
        }
        View target = wanted != null ? wanted : first;
        if (target != null) target.requestFocus();
    }

    private void hideSettings() {
        if (settingsPanel == null) return;
        root.removeView(settingsPanel);
        settingsPanel = null;
        settingButtons.clear();
        sleepRowValue = null;
        updatesRowText = null;
        stationsPanel.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
        settingsChip.requestFocus();
    }

    /** One setting: its name and a line of explanation, then its choices. */
    private LinearLayout settingRow(LinearLayout parent, String title, String detail) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(11), 0, dp(11));

        LinearLayout words = new LinearLayout(this);
        words.setOrientation(LinearLayout.VERTICAL);
        TextView t = new TextView(this);
        t.setText(title);
        t.setTextColor(palette.ink);
        t.setTextSize(18);
        Type.proseBold(t);
        words.addView(t);
        TextView d = new TextView(this);
        d.setText(detail);
        d.setTextColor(palette.muted);
        d.setTextSize(13);
        Type.prose(d);
        d.setPadding(0, dp(4), dp(24), 0);
        words.addView(d);
        row.addView(words, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        parent.addView(row, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        View sep = new View(this);
        sep.setBackgroundColor(Colors.withAlpha(palette.ink, 28));
        parent.addView(sep, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(1)));
        return row;
    }

    /**
     * A choice on a settings row. With a `chosen` test it is one of a set and
     * shows which is in force; without one it is a plain action.
     */
    private android.widget.Button settingButton(LinearLayout row, String label,
                                                Chosen chosen, Runnable onPress) {
        final android.widget.Button b = new android.widget.Button(this);
        b.setText(label);
        b.setAllCaps(true);
        b.setTextSize(12);
        b.setLetterSpacing(0.1f);
        b.setTypeface(Typeface.MONOSPACE);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        b.setPadding(dp(16), dp(10), dp(16), dp(10));
        b.setStateListAnimator(null);
        final GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(4));
        b.setBackground(bg);
        final SetButton sb = new SetButton(b, bg, chosen);
        settingButtons.add(sb);
        b.setOnFocusChangeListener((v, has) -> styleSettingButton(sb));
        b.setOnClickListener(v -> {
            onPress.run();
            restyleSettingButtons();
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.leftMargin = dp(8);
        row.addView(b, lp);
        return b;
    }

    private void styleSettingButton(SetButton sb) {
        boolean on = sb.chosen != null && sb.chosen.get();
        Sheet.styleButton(this, palette, sb.b, sb.bg, on ? Sheet.CURRENT : Sheet.PLAIN,
                sb.b.hasFocus());
        // The page's own background, not a sheet's surface, sits behind these.
        if (!sb.b.hasFocus()) {
            sb.bg.setColor(on ? Colors.blend(palette.bg, palette.ink, 0.2f)
                    : Colors.blend(palette.bg, palette.ink, 0.07f));
        }
        sb.b.setTypeface(Typeface.create(Typeface.MONOSPACE, on ? Typeface.BOLD : Typeface.NORMAL));
    }

    private void restyleSettingButtons() {
        for (SetButton sb : settingButtons) styleSettingButton(sb);
        if (sleepRowValue != null) sleepRowValue.setText(sleepLabel());
        if (updatesRowText != null) updatesRowText.setText(updatesLine());
    }

    /** A theme picked on the settings page. The page itself follows the fade. */
    private void setThemeMode(String mode) {
        prefs().edit().putString(KEY_THEME_MODE, mode).apply();
        refreshThemeChip();
        refreshPalette();
    }

    /** THEME on the home screen: one press moves to the next of the three. */
    private void cycleTheme() {
        String m = themeMode();
        setThemeMode(THEME_DARK.equals(m) ? THEME_LIGHT
                : THEME_LIGHT.equals(m) ? THEME_STATION : THEME_DARK);
    }

    private String themeChipLabel() {
        String m = themeMode();
        return "THEME · " + (THEME_DARK.equals(m) ? "DARK" : THEME_LIGHT.equals(m) ? "LIGHT" : "STATION");
    }

    private void iconChip(android.widget.Button b, ThemeGlyph mark, ChipLabel label) {
        b.setCompoundDrawablesWithIntrinsicBounds(mark, null, null, null);
        chipLabels.put(b, label);
        b.setOnFocusChangeListener((v, has) -> {
            labelChip(b);
            styleChip(b, has);
        });
        labelChip(b);
        styleChip(b, b.hasFocus());
    }

    /**
     * An icon button is its mark alone; while the remote is on it, its name
     * is written in the masthead's caption beside the row.
     */
    private void labelChip(android.widget.Button b) {
        ChipLabel l = chipLabels.get(b);
        if (l == null) return;
        String words = l.text();
        b.setText("");
        b.setCompoundDrawablePadding(0);
        b.setContentDescription(words);
        if (headerCaption == null) return;
        headerCaption.setTextColor(palette.accentText);
        if (b.hasFocus()) headerCaption.setText(words);
        else if (words.contentEquals(headerCaption.getText())) headerCaption.setText("");
    }

    private void refreshThemeChip() {
        if (themeChip == null) return;
        String m = themeMode();
        labelChip(themeChip);
        themeGlyph.set(THEME_DARK.equals(m) ? ThemeGlyph.MOON
                : THEME_LIGHT.equals(m) ? ThemeGlyph.SUN : ThemeGlyph.STATION);
        themeGlyph.tint(themeChip.getCurrentTextColor());
    }

    private String sleepChipLabel() {
        return "SLEEP TIMER · " + sleepHours() + "H";
    }

    private boolean autoplayOn() {
        return prefs().getBoolean(KEY_AUTOPLAY, true);
    }

    private String sleepLabel() {
        int h = sleepHours();
        return "AFTER " + h + (h == 1 ? " HOUR" : " HOURS") + "  ›";
    }

    private String updatesLine() {
        String v = "Version " + appVersion().replaceFirst("^v", "");
        long when = updates.lastChecked();
        String checked = when <= 0 ? "not checked yet"
                : "checked " + android.text.format.DateUtils.getRelativeTimeSpanString(
                        when, System.currentTimeMillis(),
                        android.text.format.DateUtils.MINUTE_IN_MILLIS).toString().toLowerCase(Locale.US);
        String state = updates.pendingVersion() != null
                ? "version " + updates.pendingVersion() + " is ready" : "up to date";
        return v + "  ·  " + checked + "  ·  " + state;
    }

    private void showPrivacy() {
        new Sheet(this, palette).kicker("ABOUT").title("Privacy")
                .text("Wave TV collects nothing: no analytics, no accounts, no ads, "
                        + "no crash reports.\n\n"
                        + "Your stations, and any password you choose to remember, stay on "
                        + "this TV. Wave TV talks only to the stations you add"
                        + (updates.enabled()
                                ? ", and to GitHub a few times a day to ask whether a newer "
                                        + "version exists — nothing about you or your stations "
                                        + "goes with that question."
                                : ".")
                        + "\n\nThe full policy is PRIVACY.md at github.com/" + Updates.REPO + ".")
                .button("Close", Sheet.PRIMARY, null)
                .width(640)
                .show();
    }

    /* ------------------------------------------------------------------ */
    /* Voice input                                                         */
    /* ------------------------------------------------------------------ */

    /** Open the request drawer, focus the textarea, then listen. */
    private void startVoiceRequest() {
        js("window.__swtvOpenRequest && __swtvOpenRequest()");
        ui.postDelayed(this::startVoice, 700);
    }

    /** Launch the system speech recognizer; the result lands in the focused field. */
    private void startVoice() {
        Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        // EXTRA_LANGUAGE wants a BCP-47 tag. A Locale is Serializable, so
        // passing one compiled and looked right, and then getStringExtra on
        // the far side quietly returned null — the hint has never applied.
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag());
        i.putExtra(RecognizerIntent.EXTRA_PROMPT, "Speak your request to the DJ");
        try {
            startActivityForResult(i, REQ_VOICE);
        } catch (ActivityNotFoundException e) {
            Toast.makeText(this,
                    "No voice recognizer on this device — use the on-screen keyboard instead",
                    Toast.LENGTH_LONG).show();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_VOICE || resultCode != RESULT_OK || data == null) return;
        ArrayList<String> results = data.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS);
        if (results == null || results.isEmpty()) return;
        String text = results.get(0);
        js("window.__swtvInsertText ? __swtvInsertText(" + jsString(text) + ") !== false : false",
                r -> {
                    // Dictation leaves the field unlocked, so OK now sends the
                    // request rather than opening a keyboard over it.
                    if (r != null && r.contains("true")) fieldActivated = true;
                    Toast.makeText(this, "“" + text + "” — press OK to send",
                            Toast.LENGTH_LONG).show();
                });
    }

    /* ------------------------------------------------------------------ */
    /* JS bridge                                                           */
    /* ------------------------------------------------------------------ */

    private class Bridge {
        /**
         * @param focused whether a text field currently holds focus
         * @param token   identifies *which* field; a new token means focus moved
         *                to a different field, so the keyboard re-locks. The same
         *                token arriving again is a transient re-focus and must
         *                leave an open keyboard alone.
         */
        /**
         * The page's audio element started or stopped (tvhelper.js listens
         * for its play/pause/ended events). The worst a hostile page can do
         * with this is light the on-air lamp or hold the screen on.
         */
        @JavascriptInterface
        public void playback(final String key, final boolean playing) {
            if (!bridgeKey.equals(key)) return; // not our helper: see bridgeKey
            ui.post(() -> { if (web != null && currentUrl != null) applyPlayback(playing); });
        }

        @JavascriptInterface
        public void editableFocused(final String key, final boolean focused, final int token) {
            if (!bridgeKey.equals(key)) return;
            editableFocused = focused;
            ui.post(() -> {
                if (!focused) {
                    // Never pull the keyboard down in the moments right after
                    // opening it: the resize it causes can look like focus loss,
                    // and dismissing here left the viewer unable to type at all.
                    if (System.currentTimeMillis() - keyboardOpenedAt < KEYBOARD_SETTLE_MS) return;
                    fieldToken = 0;
                    fieldActivated = false;
                    // Through the same checked door as every other dismissal.
                    // This one is posted from the bridge's own thread, so it
                    // can land after onDestroy has detached and nulled the
                    // WebView — reaching for web.getWindowToken() directly was
                    // the one asynchronous caller still doing so unguarded.
                    hideKeyboardFrom(web);
                } else if (token != fieldToken) {
                    fieldToken = token;   // a different field — OK must unlock it again
                    fieldActivated = false;
                }
            });
        }
    }

    /* ------------------------------------------------------------------ */
    /* Helpers                                                             */
    /* ------------------------------------------------------------------ */

    private void js(String code) {
        js(code, null);
    }

    /**
     * Evaluate in the player, if there is still a player to evaluate in.
     *
     * Every one of these is reached from something asynchronous — a poller, a
     * page callback, a dictation result, the sleep timer — and onDestroy tears
     * the WebView down underneath all of them. Funnelling them through one
     * null-checked door is what makes that safe, rather than hoping each
     * caller was cancelled in time.
     */
    private void js(String code, android.webkit.ValueCallback<String> callback) {
        if (web == null) return;
        web.evaluateJavascript(code, callback);
    }

    private static String newBridgeKey() {
        byte[] raw = new byte[16];
        new java.security.SecureRandom().nextBytes(raw);
        StringBuilder sb = new StringBuilder();
        for (byte b : raw) sb.append(String.format(Locale.US, "%02x", b));
        return sb.toString();
    }

    private static String jsString(String raw) {
        StringBuilder sb = new StringBuilder("\"");
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            switch (c) {
                case '\\': sb.append("\\\\"); break;
                case '"': sb.append("\\\""); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                default:
                    // U+2028/U+2029 are line terminators to a JS parser even
                    // though they're printable, so a dictated phrase containing
                    // one would otherwise break out of the string literal.
                    // (compared numerically: a literal would be expanded by
                    // javac before parsing and break this source line itself)
                    if (c < 0x20 || c == 0x2028 || c == 0x2029) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
            }
        }
        return sb.append('"').toString();
    }


    private String readAsset(String name) {
        try (InputStream in = getAssets().open(name);
             BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = r.readLine()) != null) sb.append(line).append('\n');
            return sb.toString();
        } catch (Exception e) {
            return null;
        }
    }

    private SharedPreferences prefs() {
        return getSharedPreferences(PREFS, MODE_PRIVATE);
    }

    /**
     * Whether this activity's window has gone. Dialogs here are raised from
     * network and WebView callbacks, which can arrive well after the viewer
     * pressed Exit; AlertDialog.show() on a finishing activity throws
     * BadTokenException and takes the app down with it.
     */
    private boolean gone() {
        return isFinishing() || isDestroyed();
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    /** Read from the manifest so the on-screen version can never drift from the build. */
    private String appVersion() {
        try {
            return "v" + getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Exception e) {
            return "";
        }
    }

    @Override
    protected void onStop() {
        super.onStop();
        // Out of sight: the picker's now-playing poll and the palette sampler
        // have nothing to draw on, and the palette one rescheduled itself
        // forever. (Audio, if playing, carries on in the WebView.)
        ui.removeCallbacks(nowPlayingPoll);
        ui.removeCallbacks(palettePoll);
        // ...but a stream left playing still feeds the system's now-playing card.
        inBackground = true;
        ui.removeCallbacks(sessionPoll);
        if (audioLive) ui.post(sessionPoll);
    }

    @Override
    protected void onRestart() {
        super.onRestart();
        inBackground = false;
        if (pageLoaded && currentUrl != null) {
            ui.removeCallbacks(palettePoll);
            ui.post(palettePoll);
        }
        if (stationsVisible()) {
            ui.removeCallbacks(nowPlayingPoll);
            ui.post(nowPlayingPoll);
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        // Flush cookies now so a station's session survives the app being
        // killed rather than backgrounded. (A station unlock lives in the
        // page's localStorage, which the WebView persists on its own.)
        try {
            android.webkit.CookieManager.getInstance().flush();
        } catch (Exception ignored) {}
    }

    @Override
    protected void onDestroy() {
        // Everything posted to `ui` has to go, not just the three named
        // pollers. loadStation's cache-mode reset (5s out), onPageFinished's
        // playback sync (3.5s), startVoiceRequest's dictation kick (700ms) and
        // every ui.post from the network threads all outlive this method, and
        // several of them reach for a WebView that is about to stop existing.
        ui.removeCallbacksAndMessages(null);
        if (updates != null) updates.onDestroy();
        if (controls != null) controls.release();
        net.shutdownNow(); // in-flight polls have nothing left to report to
        cancelSleepTimer();
        if (onAirPulse != null) onAirPulse.cancel();
        if (paletteAnim != null) paletteAnim.cancel();
        if (web != null) {
            // Detach first: destroying a WebView that is still in the view
            // hierarchy is unsupported and crashes on some WebView builds.
            if (web.getParent() instanceof ViewGroup) {
                ((ViewGroup) web.getParent()).removeView(web);
            }
            web.destroy();
            web = null; // js() and the loadStation callbacks read this
        }
        super.onDestroy();
    }
}
