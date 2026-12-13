package com.wave.tv;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.PendingIntent;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInstaller;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.OutputStream;

/**
 * The screens around {@link Updates}: the background check, the offer, the
 * download, and the hand-over to Android's installer.
 *
 * Nothing interrupts. A check that finds a newer version raises an UPDATE chip
 * in the picker's masthead and says so once in a toast; the viewer installs
 * when they choose to, from that chip or from MENU › Check for updates. The
 * install itself always ends at Android's own confirmation screen — an app
 * can't replace itself without the viewer pressing Install there.
 *
 * The installer is fed through a PackageInstaller session rather than an
 * ACTION_VIEW of the file, because that needs no FileProvider (no AndroidX
 * here) and behaves the same from Android 5.1 to 15.
 */
final class UpdateFlow {

    /** What the activity has to provide. */
    interface Host {
        /** A newer version became known, or stopped being newer. Main thread. */
        void updateStateChanged();
        /** Whether the picker is on screen, so a toast about it makes sense. */
        boolean pickerShowing();
    }

    static final String ACTION_INSTALL_STATUS = "com.wave.tv.UPDATE_INSTALL_STATUS";

    private static final String KEY_LAST_CHECK = "updLastCheck";
    private static final String KEY_RETRY_AT = "updRetryAt";
    private static final String KEY_FOUND = "updFound";
    private static final String KEY_ANNOUNCED = "updAnnounced";
    /** Releases are infrequent; four checks a day is plenty and far inside GitHub's limits. */
    private static final long CHECK_EVERY_MS = 6L * 60 * 60 * 1000;
    /** Offline or GitHub unreachable: try again in a while, not on every return to the picker. */
    private static final long RETRY_AFTER_MS = 2L * 60 * 60 * 1000;
    private static final int NOTES_MAX_CHARS = 1400;

    private final Activity a;
    private final Host host;
    private final SharedPreferences prefs;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final File dir;

    /** The release behind the chip, once fetched during this run. */
    private Updates.Release known;
    /** Waiting on the viewer to allow installs in Settings, then carry on. */
    private Updates.Release resumeAfterSettings;
    private AlertDialog dialog;
    private volatile boolean busy, cancelled;

    UpdateFlow(Activity a, SharedPreferences prefs, Host host) {
        this.a = a;
        this.prefs = prefs;
        this.host = host;
        this.dir = new File(a.getCacheDir(), "updates");
    }

    boolean enabled() {
        return Updates.selfUpdating(a);
    }

    /** The newer version known to exist, or null. */
    String pendingVersion() {
        if (!enabled()) return null;
        String f = prefs.getString(KEY_FOUND, "");
        return !f.isEmpty() && Updates.compare(f, installedVersion()) > 0 ? f : null;
    }

    String installedVersion() {
        try {
            return a.getPackageManager().getPackageInfo(a.getPackageName(), 0).versionName;
        } catch (Exception e) {
            return "0";
        }
    }

    /* ------------------------------------------------------------------ */
    /* Background check                                                    */
    /* ------------------------------------------------------------------ */

    /** Look for a newer release if it's been a while. Cheap to call often. */
    void autoCheck() {
        if (!enabled()) {
            // a store copy: nothing to look for, nothing left over to show
            if (!prefs.getString(KEY_FOUND, "").isEmpty()) prefs.edit().remove(KEY_FOUND).apply();
            return;
        }
        if (pendingVersion() == null && !prefs.getString(KEY_FOUND, "").isEmpty()) {
            prefs.edit().remove(KEY_FOUND).apply(); // installed since
            host.updateStateChanged();
        }
        long now = System.currentTimeMillis();
        long last = prefs.getLong(KEY_LAST_CHECK, 0);
        // a clock that jumped backwards (a TV that booted without network time)
        // would otherwise hold the check off for as long as the jump
        if (last > now) last = 0;
        if (busy || now - last < CHECK_EVERY_MS || now < prefs.getLong(KEY_RETRY_AT, 0)) return;
        prefs.edit().putLong(KEY_RETRY_AT, now + RETRY_AFTER_MS).apply();
        background(() -> {
            Updates.tidy(a, dir);
            final Updates.Release r;
            try {
                r = Updates.newest(installedVersion());
            } catch (Exception e) {
                return; // quietly: ask again after RETRY_AFTER_MS
            }
            prefs.edit().putLong(KEY_LAST_CHECK, System.currentTimeMillis())
                    .putString(KEY_FOUND, r == null ? "" : r.version).apply();
            ui.post(() -> {
                known = r;
                host.updateStateChanged();
                if (r != null && !r.version.equals(prefs.getString(KEY_ANNOUNCED, ""))
                        && host.pickerShowing() && !gone()) {
                    prefs.edit().putString(KEY_ANNOUNCED, r.version).apply();
                    Toast.makeText(a, "Wave TV " + r.version
                            + " is available — select UPDATE at the top of the screen",
                            Toast.LENGTH_LONG).show();
                }
            });
        });
    }

    /* ------------------------------------------------------------------ */
    /* Asked for: the chip, or MENU › Check for updates                    */
    /* ------------------------------------------------------------------ */

    /** Look now, and say what was found either way. */
    void checkNow() {
        if (!enabled() || busy) return;
        show(new AlertDialog.Builder(a)
                .setTitle("Checking for updates…")
                .setMessage("Asking GitHub for the latest Wave TV.")
                .setNegativeButton("Cancel", (d, w) -> cancelled = true)
                .create());
        cancelled = false;
        background(() -> {
            Updates.Release r = null;
            String problem = null;
            try {
                r = Updates.newest(installedVersion());
            } catch (Exception e) {
                problem = "Couldn't reach GitHub to check for updates. "
                        + "Check the television's internet connection and try again.";
            }
            final Updates.Release found = r;
            final String said = problem;
            if (problem == null) {
                prefs.edit().putLong(KEY_LAST_CHECK, System.currentTimeMillis())
                        .putString(KEY_FOUND, r == null ? "" : r.version)
                        .putString(KEY_ANNOUNCED, r == null ? "" : r.version).apply();
            }
            ui.post(() -> {
                if (cancelled || gone()) return;
                known = found;
                host.updateStateChanged();
                if (said != null) {
                    message("Couldn't check", said);
                } else if (found == null) {
                    message("You're up to date", "Wave TV v" + installedVersion()
                            + " is the latest version.");
                } else {
                    offer(found);
                }
            });
        });
    }

    /** The chip: offer what's known, fetching its details first if this run hasn't yet. */
    void offerKnown() {
        if (known != null && Updates.compare(known.version, installedVersion()) > 0) offer(known);
        else checkNow();
    }

    private void offer(final Updates.Release r) {
        String notes = r.notes == null ? "" : r.notes;
        if (notes.length() > NOTES_MAX_CHARS) {
            int cut = notes.lastIndexOf('\n', NOTES_MAX_CHARS);
            notes = notes.substring(0, cut > 200 ? cut : NOTES_MAX_CHARS).trim() + "\n…";
        }
        String size = r.size > 0 ? "  ·  " + Math.max(1, Math.round(r.size / 1024.0)) + " KB" : "";
        show(new AlertDialog.Builder(a)
                .setTitle("Wave TV " + r.version + " is available")
                .setMessage("You have v" + installedVersion() + size
                        + (notes.isEmpty() ? "" : "\n\n" + notes)
                        + "\n\nYour stations and settings are kept.")
                .setPositiveButton("Install", (d, w) -> install(r))
                .setNegativeButton("Later", null)
                .create());
    }

    /* ------------------------------------------------------------------ */
    /* Download, check, install                                            */
    /* ------------------------------------------------------------------ */

    private void install(final Updates.Release r) {
        if (busy) return;
        // Android 8+ asks once whether this app may install apps. Ask before
        // downloading, so the viewer isn't sent to Settings halfway through.
        if (Build.VERSION.SDK_INT >= 26 && !a.getPackageManager().canRequestPackageInstalls()) {
            show(new AlertDialog.Builder(a)
                    .setTitle("One-time permission")
                    .setMessage("To update itself, Wave TV needs your permission to install apps.\n\n"
                            + "On the next screen, turn on “Allow from this source” for Wave TV, "
                            + "then press BACK. The update carries on from there.")
                    .setPositiveButton("Open settings", (d, w) -> {
                        resumeAfterSettings = r;
                        try {
                            a.startActivity(new Intent(
                                    android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                    Uri.parse("package:" + a.getPackageName())));
                        } catch (ActivityNotFoundException e) {
                            // Some TVs have no such screen; the installer asks instead.
                            resumeAfterSettings = null;
                            download(r);
                        }
                    })
                    .setNegativeButton("Not now", null)
                    .create());
            return;
        }
        download(r);
    }

    /** Back from Settings: carry on if the permission was given. */
    void onResume() {
        final Updates.Release r = resumeAfterSettings;
        if (r == null) return;
        resumeAfterSettings = null;
        if (Build.VERSION.SDK_INT >= 26 && !a.getPackageManager().canRequestPackageInstalls()) {
            message("Update not installed", "Wave TV wasn't allowed to install apps, so the update "
                    + "wasn't downloaded. Select UPDATE to try again.");
            return;
        }
        download(r);
    }

    private void download(final Updates.Release r) {
        if (busy) return;
        busy = true;
        cancelled = false;
        final AlertDialog progress = new AlertDialog.Builder(a)
                .setTitle("Updating to " + r.version)
                .setMessage("Downloading…")
                .setNegativeButton("Cancel", (d, w) -> cancelled = true)
                .setCancelable(false)
                .create();
        show(progress);
        background(() -> {
            File apk = null;
            String problem;
            try {
                apk = Updates.download(r, dir, new Updates.Progress() {
                    @Override public void onProgress(int pct) {
                        ui.post(() -> {
                            if (progress.isShowing()) {
                                progress.setMessage(pct < 0 ? "Downloading…" : "Downloading…  " + pct + "%");
                            }
                        });
                    }
                    @Override public boolean cancelled() { return cancelled; }
                });
                ui.post(() -> { if (progress.isShowing()) progress.setMessage("Checking the download…"); });
                problem = Updates.verify(a, apk, r);
                if (problem == null) {
                    ui.post(() -> { if (progress.isShowing()) progress.setMessage("Opening the installer…"); });
                    commit(apk);
                }
            } catch (InterruptedException e) {
                problem = null;
                cancelled = true;
            } catch (Exception e) {
                problem = e.getMessage() != null ? e.getMessage()
                        : "The download didn't finish. Try again.";
            } finally {
                busy = false;
            }
            if (problem != null && apk != null) apk.delete();
            final String said = problem;
            ui.post(() -> {
                if (gone()) return;
                if (progress.isShowing() && (said != null || cancelled)) progress.dismiss();
                if (said != null) {
                    show(new AlertDialog.Builder(a)
                            .setTitle("Update not installed")
                            .setMessage(said)
                            .setPositiveButton("Try again", (d, w) -> download(r))
                            .setNegativeButton("Close", null)
                            .create());
                }
            });
        });
    }

    /** Hand the checked file to Android's installer. The confirmation comes back through onNewIntent. */
    private void commit(File apk) throws Exception {
        PackageInstaller pi = a.getPackageManager().getPackageInstaller();
        PackageInstaller.SessionParams params =
                new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        params.setAppPackageName(a.getPackageName());
        params.setSize(apk.length());
        int id = pi.createSession(params);
        PackageInstaller.Session s = pi.openSession(id);
        try {
            try (InputStream in = new FileInputStream(apk);
                 OutputStream out = s.openWrite("base.apk", 0, apk.length())) {
                byte[] buf = new byte[32768];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                s.fsync(out);
            }
            Intent back = new Intent(a, MainActivity.class).setAction(ACTION_INSTALL_STATUS);
            // The installer writes its status into this intent, so it must be
            // mutable on Android 12+ (and explicit, which it is, on 14+).
            int flags = PendingIntent.FLAG_UPDATE_CURRENT
                    | (Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0);
            PendingIntent pending = PendingIntent.getActivity(a, 7, back, flags);
            s.commit(pending.getIntentSender());
        } catch (Exception e) {
            s.abandon();
            throw e;
        } finally {
            s.close();
        }
    }

    /** The installer reporting back. Returns true when the intent was its. */
    boolean onNewIntent(Intent intent) {
        if (intent == null || !ACTION_INSTALL_STATUS.equals(intent.getAction())) return false;
        int status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
        if (dialog != null && dialog.isShowing()) dialog.dismiss();
        switch (status) {
            case PackageInstaller.STATUS_PENDING_USER_ACTION:
                Intent confirm = intent.getParcelableExtra(Intent.EXTRA_INTENT);
                if (confirm != null) {
                    try {
                        a.startActivity(confirm);
                    } catch (Exception e) {
                        message("Update not installed", "This television's installer couldn't be opened.");
                    }
                }
                break;
            case PackageInstaller.STATUS_SUCCESS:
                // Android replaces the app and ends this process; nothing to do.
                break;
            case PackageInstaller.STATUS_FAILURE_ABORTED:
                Toast.makeText(a, "Update cancelled", Toast.LENGTH_SHORT).show();
                break;
            default:
                String why = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
                message("Update not installed", "Android's installer refused the update"
                        + (why == null || why.isEmpty() ? "." : ":\n\n" + why)
                        + "\n\nYou can also get it from " + Updates.RELEASES_PAGE);
                break;
        }
        return true;
    }

    /* ------------------------------------------------------------------ */

    private void message(String title, String body) {
        show(new AlertDialog.Builder(a).setTitle(title).setMessage(body)
                .setPositiveButton("OK", null).create());
    }

    private void show(AlertDialog d) {
        if (gone()) return;
        if (dialog != null && dialog.isShowing()) dialog.dismiss();
        dialog = d;
        d.show();
    }

    private boolean gone() {
        return a.isFinishing() || a.isDestroyed();
    }

    private static void background(Runnable r) {
        Thread t = new Thread(r, "wavetv-update");
        t.setDaemon(true);
        t.start();
    }

    void onDestroy() {
        cancelled = true;
        ui.removeCallbacksAndMessages(null);
        if (dialog != null && dialog.isShowing()) dialog.dismiss();
    }
}
