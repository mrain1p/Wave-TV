package com.wave.tv;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.os.Build;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Finding, fetching and checking a newer Wave TV from the project's GitHub
 * releases. A television that was sideloaded has no store to keep it current,
 * so the GitHub build looks after itself. Everything here blocks: call it off
 * the main thread. The screens that use it are in {@link UpdateFlow}.
 *
 * A store's copy never does any of this. Google Play and the Amazon Appstore
 * both forbid an app updating itself, and both update it anyway; the store
 * builds (build.ps1 -Store, build-aab.ps1) leave the install permission out of
 * the manifest, and {@link #selfUpdating} reads that.
 */
final class Updates {

    private Updates() {}

    static final String REPO = "mrain1p/Wave-TV";
    static final String RELEASES_PAGE = "https://github.com/" + REPO + "/releases/latest";

    private static Boolean selfUpdating;

    /**
     * Whether this copy may install its own updates: only the GitHub build
     * asks for REQUEST_INSTALL_PACKAGES. Asking the manifest rather than a
     * build flag means the store build cannot be told apart by anything but
     * the one line a store's review actually looks at.
     */
    static synchronized boolean selfUpdating(Context c) {
        if (selfUpdating == null) {
            boolean has = false;
            try {
                String[] asked = c.getPackageManager().getPackageInfo(c.getPackageName(),
                        PackageManager.GET_PERMISSIONS).requestedPermissions;
                if (asked != null) {
                    for (String p : asked) {
                        has |= "android.permission.REQUEST_INSTALL_PACKAGES".equals(p);
                    }
                }
            } catch (Exception ignored) {}
            selfUpdating = has;
        }
        return selfUpdating;
    }

    /** What a look at the releases found. */
    static final class Release {
        String version;   // "1.6.0", the tag without its "v"
        String apkUrl;    // the release's WaveTV.apk
        String sha256;    // GitHub's own SHA-256 digest of that asset, when it records one
        String sumUrl;    // a WaveTV.apk.sha256 asset, when the release carries one
        long size;        // bytes, 0 when GitHub didn't say
        String notes;     // every skipped version's notes, newest first, as plain text
        /** The viewer-facing lines from each release's "What's new" section, newest first. */
        final java.util.List<String> highlights = new java.util.ArrayList<>();
    }

    /**
     * The newest published release, or null when there is none newer than
     * `installed`. Throws when GitHub can't be reached or answers oddly, so a
     * caller can tell "up to date" from "couldn't look".
     */
    static Release newest(String installed) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(
                "https://api.github.com/repos/" + REPO + "/releases?per_page=10").openConnection();
        try {
            c.setConnectTimeout(8000);
            c.setReadTimeout(8000);
            c.setRequestProperty("Accept", "application/vnd.github+json");
            c.setRequestProperty("User-Agent", "Wave-TV-updater");
            int code = c.getResponseCode();
            if (code != 200) throw new Exception("GitHub answered " + code);
            JSONArray all = new JSONArray(Http.readTextCapped(c.getInputStream(), 1024 * 1024));

            Release r = null;
            StringBuilder notes = new StringBuilder();
            for (int i = 0; i < all.length(); i++) {
                JSONObject rel = all.getJSONObject(i);
                if (rel.optBoolean("draft") || rel.optBoolean("prerelease")) continue;
                String v = rel.optString("tag_name", "").replaceFirst("^[vV]", "");
                if (compare(v, installed) <= 0) break; // releases come newest first
                if (r == null) {
                    r = new Release();
                    r.version = v;
                    JSONArray assets = rel.optJSONArray("assets");
                    for (int k = 0; assets != null && k < assets.length(); k++) {
                        JSONObject a = assets.getJSONObject(k);
                        String n = a.optString("name", "").toLowerCase(Locale.ROOT);
                        // the store build is never attached, but a name with
                        // "store" in it is never the one to install
                        if (n.endsWith(".apk") && !n.contains("store") && r.apkUrl == null) {
                            r.apkUrl = a.optString("browser_download_url", null);
                            r.size = a.optLong("size", 0);
                            String d = a.optString("digest", "");
                            if (d.startsWith("sha256:")) r.sha256 = d.substring(7);
                        } else if (n.endsWith(".apk.sha256") && r.sumUrl == null) {
                            r.sumUrl = a.optString("browser_download_url", null);
                        }
                    }
                    if (r.apkUrl == null) return null; // a release with nothing to install
                }
                String raw = rel.optString("body", "");
                for (String h : highlights(raw)) {
                    if (r.highlights.size() < HIGHLIGHTS_MAX) r.highlights.add(h);
                }
                String body = plain(raw);
                if (!body.isEmpty() && notes.length() < 4000) {
                    if (notes.length() > 0) notes.append("\n\n");
                    notes.append("VERSION ").append(v).append('\n').append(body);
                }
            }
            if (r != null) r.notes = notes.toString();
            return r;
        } finally {
            Http.close(c);
        }
    }

    private static final int HIGHLIGHTS_MAX = 6;

    /**
     * The bullets under a release's "What's new" heading, as plain text.
     *
     * Release notes are written for whoever reads GitHub — build details,
     * file layouts, how to verify a checksum. The update offer is read from a
     * sofa by someone deciding whether to press Install, so a release can
     * carry a short section for them and the offer shows only that. Empty
     * when the release has no such section; the caller falls back to the
     * full notes.
     */
    static java.util.List<String> highlights(String body) {
        java.util.List<String> out = new java.util.ArrayList<>();
        boolean in = false;
        for (String line : body.replace("\r", "").split("\n")) {
            String t = line.trim();
            if (t.startsWith("#")) {
                String h = t.replaceFirst("^#+\\s*", "").toLowerCase(Locale.ROOT)
                        .replace('\u2019', '\'');
                if (h.startsWith("what's new") || h.startsWith("whats new")) { in = true; continue; }
                if (in) break;
                continue;
            }
            if (!in || t.isEmpty() || t.startsWith("```")) continue;
            String clean = t.replaceFirst("^[-*]\\s+", "").replace("**", "").replace("`", "")
                    .replaceAll("\\[([^\\]]+)\\]\\(([^)]+)\\)", "$1").trim();
            if (t.matches("^[-*]\\s+.*")) out.add(clean);
            else if (!out.isEmpty()) out.set(out.size() - 1, out.get(out.size() - 1) + " " + clean);
        }
        return out;
    }

    /** Release notes as plain lines: no markdown marks, no checksum block. */
    static String plain(String body) {
        StringBuilder sb = new StringBuilder();
        boolean blank = true, inCode = false, flowing = false;
        for (String line : body.replace("\r", "").split("\n")) {
            String t = line.trim();
            if (t.startsWith("```")) { inCode = !inCode; continue; }
            // indented blocks are the verification commands; nobody types those on a TV
            if (inCode || line.startsWith("    ") || line.startsWith("\t")) continue;
            String low = t.toLowerCase(Locale.ROOT);
            if (low.contains("sha-256") || low.contains("sha256")) continue;
            boolean heading = t.startsWith("#");
            if (heading) {
                t = t.replaceFirst("^#+\\s*", "");
                if (t.equalsIgnoreCase("verifying this build")) break; // the rest is for humans with a shell
                t = t.toUpperCase(Locale.ROOT);
            }
            boolean bullet = t.matches("^[-*]\\s+.*");
            t = t.replaceFirst("^[-*]\\s+", "• ").replace("**", "").replace("`", "")
                    .replaceAll("\\[([^\\]]+)\\]\\(([^)]+)\\)", "$1");
            if (t.isEmpty()) {
                if (!blank) sb.append("\n\n");
                blank = true;
                flowing = false;
                continue;
            }
            // Markdown wraps its source at ~78 columns; a dialog wraps for
            // itself, so a continuation line joins its paragraph or bullet.
            if (flowing && !heading && !bullet) sb.append(' ');
            else if (!blank) sb.append('\n');
            sb.append(t);
            blank = false;
            flowing = !heading;
        }
        return sb.toString().trim();
    }

    interface Progress {
        /** percent 0-100, or -1 when the size isn't known. */
        void onProgress(int percent);
        boolean cancelled();
    }

    /** Fetch the release's APK into dir. Returns the file, or throws with plain words. */
    static File download(Release r, File dir, Progress progress) throws Exception {
        if (!dir.isDirectory() && !dir.mkdirs()) throw new Exception("No room to save the download.");
        File out = new File(dir, "WaveTV-" + r.version + ".apk");
        File part = new File(dir, "WaveTV-" + r.version + ".apk.part");
        URL u = new URL(r.apkUrl);
        // Every hop on HTTPS, the first included: the signer check would still
        // refuse a substituted APK, but the checksum is only worth anything
        // if nobody on the way could have swapped it too.
        if (!"https".equals(u.getProtocol())) throw new Exception("The download isn't on HTTPS.");
        for (int hop = 0; hop < 5; hop++) { // GitHub redirects to its file host
            HttpURLConnection c = (HttpURLConnection) u.openConnection();
            try {
                c.setInstanceFollowRedirects(false);
                c.setConnectTimeout(10000);
                c.setReadTimeout(20000);
                c.setRequestProperty("User-Agent", "Wave-TV-updater");
                int code = c.getResponseCode();
                if (code >= 300 && code < 400) {
                    String to = c.getHeaderField("Location");
                    if (to == null) break;
                    u = new URL(u, to);
                    if (!"https".equals(u.getProtocol())) throw new Exception("The download was redirected off HTTPS.");
                    continue;
                }
                if (code != 200) throw new Exception("GitHub answered " + code + ".");
                long total = c.getContentLength(), got = 0;
                if (total > 64L * 1024 * 1024) throw new Exception("The download is far too large to be Wave TV.");
                int lastPct = -2;
                try (InputStream in = c.getInputStream(); OutputStream fo = new FileOutputStream(part)) {
                    byte[] buf = new byte[32768];
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        if (progress.cancelled()) throw new InterruptedException();
                        fo.write(buf, 0, n);
                        got += n;
                        if (got > 64L * 1024 * 1024) throw new Exception("The download is far too large to be Wave TV.");
                        int pct = total > 0 ? (int) (got * 100 / total) : -1;
                        if (pct != lastPct) { lastPct = pct; progress.onProgress(pct); }
                    }
                }
                if (total > 0 && got != total) throw new Exception("The download stopped part-way.");
                if (out.exists() && !out.delete()) throw new Exception("Couldn't replace an earlier download.");
                if (!part.renameTo(out)) throw new Exception("Couldn't save the download.");
                return out;
            } finally {
                Http.close(c);
                part.delete(); // gone after a rename, and a half-file is never worth keeping
            }
        }
        throw new Exception("GitHub sent the download round in circles.");
    }

    /**
     * Everything that must be true before Android's installer sees the file:
     * it is Wave TV, it is newer than this copy, it is signed by the same key
     * as this copy, and it matches the checksum GitHub published for it.
     * Returns null when it's fine, otherwise the reason in plain words.
     *
     * Android itself refuses an update signed by a different key, so the
     * signer test is belt to that brace — but it fails here, early, with a
     * reason, instead of in the installer with "App not installed".
     */
    static String verify(Context c, File apk, Release r) {
        try {
            PackageManager pm = c.getPackageManager();
            // Both flags on Android 9+: for an uninstalled archive, 9 and 10 fill
            // only the old `signatures` and leave signingInfo empty.
            int flags = PackageManager.GET_SIGNATURES
                    | (Build.VERSION.SDK_INT >= 28 ? PackageManager.GET_SIGNING_CERTIFICATES : 0);
            PackageInfo got = pm.getPackageArchiveInfo(apk.getPath(), flags);
            if (got == null) return "The download isn't a valid Android app.";
            if (!c.getPackageName().equals(got.packageName)) return "The download isn't Wave TV.";
            PackageInfo mine = pm.getPackageInfo(c.getPackageName(), flags);
            if (versionCode(got) <= versionCode(mine)) return "The download isn't newer than this version.";
            if (!sameSigner(signers(got), signers(mine))) {
                return "The download isn't signed by the same developer as this copy of Wave TV, "
                        + "so it wasn't installed.";
            }
            String want = r.sha256;
            if (want == null && r.sumUrl != null) want = fetchSum(r.sumUrl);
            if (want != null && !want.equalsIgnoreCase(sha256(apk))) {
                return "The download was damaged on the way (its checksum doesn't match). Try again.";
            }
            return null;
        } catch (Exception e) {
            return "Couldn't check the download (" + e.getClass().getSimpleName() + ").";
        }
    }

    @SuppressWarnings("deprecation")
    static long versionCode(PackageInfo p) {
        return Build.VERSION.SDK_INT >= 28 ? p.getLongVersionCode() : p.versionCode;
    }

    @SuppressWarnings("deprecation")
    private static Signature[] signers(PackageInfo p) {
        if (Build.VERSION.SDK_INT >= 28 && p.signingInfo != null) {
            return p.signingInfo.hasMultipleSigners() ? p.signingInfo.getApkContentsSigners()
                    : p.signingInfo.getSigningCertificateHistory();
        }
        return p.signatures;
    }

    private static boolean sameSigner(Signature[] a, Signature[] b) {
        if (a == null || b == null || a.length == 0 || b.length == 0) return false;
        Set<String> mine = new HashSet<>();
        for (Signature s : b) mine.add(s.toCharsString());
        for (Signature s : a) if (mine.contains(s.toCharsString())) return true; // history may hold a rotated key
        return false;
    }

    static String sha256(File f) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        try (InputStream in = new FileInputStream(f)) {
            byte[] buf = new byte[32768];
            int n;
            while ((n = in.read(buf)) > 0) md.update(buf, 0, n);
        }
        StringBuilder sb = new StringBuilder();
        for (byte b : md.digest()) sb.append(String.format(Locale.ROOT, "%02x", b));
        return sb.toString();
    }

    /** The first 64-hex-digit run in a .sha256 asset, or null. */
    private static String fetchSum(String url) {
        try {
            URL u = new URL(url);
            for (int hop = 0; hop < 5; hop++) {
                if (!"https".equals(u.getProtocol())) return null;
                HttpURLConnection c = (HttpURLConnection) u.openConnection();
                try {
                    c.setInstanceFollowRedirects(false);
                    c.setConnectTimeout(8000);
                    c.setReadTimeout(8000);
                    c.setRequestProperty("User-Agent", "Wave-TV-updater");
                    int code = c.getResponseCode();
                    if (code >= 300 && code < 400 && c.getHeaderField("Location") != null) {
                        u = new URL(u, c.getHeaderField("Location"));
                        continue;
                    }
                    if (code != 200) return null;
                    Matcher m = Pattern.compile("[0-9a-fA-F]{64}")
                            .matcher(Http.readTextCapped(c.getInputStream(), 4096));
                    return m.find() ? m.group() : null;
                } finally {
                    Http.close(c);
                }
            }
        } catch (Exception ignored) {}
        return null;
    }

    /** Numeric compare of dotted versions: 1.10.0 > 1.9.3, and 1.5 == 1.5.0. */
    static int compare(String a, String b) {
        String[] x = a.split("[.-]"), y = b.split("[.-]");
        for (int i = 0; i < Math.max(x.length, y.length); i++) {
            int p = i < x.length ? num(x[i]) : 0, q = i < y.length ? num(y[i]) : 0;
            if (p != q) return p < q ? -1 : 1;
        }
        return 0;
    }

    private static int num(String s) {
        try { return Integer.parseInt(s.replaceAll("\\D.*", "")); } catch (Exception e) { return 0; }
    }

    /**
     * Throw away downloads that are no use any more: anything not newer than
     * this copy (it has been installed) and anything a day old. Nothing is kept
     * after an update.
     */
    static void tidy(Context c, File dir) {
        File[] files = dir.listFiles();
        if (files == null) return;
        long mineCode;
        try {
            mineCode = versionCode(c.getPackageManager().getPackageInfo(c.getPackageName(), 0));
        } catch (Exception e) { mineCode = Long.MAX_VALUE; }
        for (File f : files) {
            boolean stale = System.currentTimeMillis() - f.lastModified() > 24L * 60 * 60 * 1000
                    || !f.getName().endsWith(".apk");
            if (!stale) {
                PackageInfo got = c.getPackageManager().getPackageArchiveInfo(f.getPath(), 0);
                stale = got == null || versionCode(got) <= mineCode;
            }
            if (stale) f.delete();
        }
    }
}
