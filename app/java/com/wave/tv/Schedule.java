package com.wave.tv;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TimeZone;

/**
 * A station's programme, read from its public /api/schedule: the shows, their
 * hosts, and which show holds each hour of the week. Turned here into the
 * run of blocks from now on — the show on air, then whatever follows — so the
 * show page only has to lay them out.
 *
 * Everything in it is the station's own published text, shown as plain text.
 */
final class Schedule {

    static final class Host {
        String name = "", tagline = "", bio = "", avatarPath = null;
    }

    static final class Show {
        String name = "", topic = "";
        Host host;

        /** "THE CANYON" out of "THE CANYON · Bass Driven, Festival Born". */
        String title() {
            int i = name.indexOf(" · ");
            return i > 0 ? name.substring(0, i).trim() : name.trim();
        }

        /** "Bass Driven, Festival Born", or empty. */
        String subtitle() {
            int i = name.indexOf(" · ");
            return i > 0 ? name.substring(i + 3).trim() : "";
        }
    }

    static final class Block {
        Show show;
        long startMs, endMs;
        boolean onAir;
    }

    /** From the show on air onward, in order; at most MAX_BLOCKS. */
    final List<Block> blocks = new ArrayList<>();

    static final int MAX_BLOCKS = 8;
    /** How far ahead to look: the rest of today and all of tomorrow, roughly. */
    private static final int LOOKAHEAD_HOURS = 36;

    /**
     * Parse a schedule response. activeShowName is the name the station's
     * now-playing reports, when known: a special or an override can take an
     * hour the weekly grid gave to something else, and the station's own
     * word on what is on now beats the grid.
     */
    static Schedule parse(String body, String activeShowName, long nowMs) throws Exception {
        JSONObject o = new JSONObject(body);
        boolean biosPublished = o.optBoolean("soulsPublished", false);

        Map<String, Host> hosts = new HashMap<>();
        JSONArray personas = o.optJSONArray("personas");
        if (personas != null) {
            for (int i = 0; i < personas.length(); i++) {
                JSONObject p = personas.optJSONObject(i);
                if (p == null) continue;
                Host h = new Host();
                h.name = text(p, "name");
                h.tagline = text(p, "tagline").replaceAll("\\s+", " ");
                // The host's character as the station describes it. Shown only
                // while the station says it publishes these.
                if (biosPublished) h.bio = text(p, "soul").replaceAll("\\s+", " ");
                h.avatarPath = safePath(text(p, "avatar"));
                hosts.put(text(p, "id"), h);
            }
        }

        Map<String, Show> shows = new HashMap<>();
        JSONArray list = o.optJSONArray("shows");
        if (list != null) {
            for (int i = 0; i < list.length(); i++) {
                JSONObject s = list.optJSONObject(i);
                if (s == null) continue;
                Show show = new Show();
                show.name = text(s, "name");
                show.topic = text(s, "topic");
                if (show.topic.isEmpty()) show.topic = text(s, "description");
                show.topic = show.topic.replaceAll("\\s+", " ");
                show.host = hosts.get(text(s, "personaId"));
                shows.put(text(s, "id"), show);
            }
        }

        Schedule out = new Schedule();
        JSONObject grid = o.optJSONObject("schedule");
        if (grid == null || shows.isEmpty()) return out;

        TimeZone tz = TimeZone.getTimeZone(o.optString("timezone", "UTC"));
        Calendar c = Calendar.getInstance(tz);
        c.setTimeInMillis(nowMs);
        c.set(Calendar.MINUTE, 0);
        c.set(Calendar.SECOND, 0);
        c.set(Calendar.MILLISECOND, 0);

        String prevId = null;
        Block cur = null;
        for (int h = 0; h < LOOKAHEAD_HOURS; h++) {
            int day = c.get(Calendar.DAY_OF_WEEK) - 1; // the grid's 0 is Sunday
            JSONArray hours = grid.optJSONArray(String.valueOf(day));
            String id = hours == null ? null : hours.optString(c.get(Calendar.HOUR_OF_DAY), null);
            if (id != null && id.isEmpty()) id = null;
            if (id == null || !id.equals(prevId)) {
                if (cur != null) cur.endMs = c.getTimeInMillis();
                cur = null;
                if (out.blocks.size() >= MAX_BLOCKS) break;
                Show s = id == null ? null : shows.get(id);
                if (s != null) {
                    cur = new Block();
                    cur.show = s;
                    cur.startMs = c.getTimeInMillis();
                    out.blocks.add(cur);
                }
                prevId = id;
            }
            c.add(Calendar.HOUR_OF_DAY, 1);
        }
        if (cur != null && cur.endMs == 0) cur.endMs = c.getTimeInMillis();

        if (!out.blocks.isEmpty()) {
            Block first = out.blocks.get(0);
            if (first.startMs <= nowMs) first.onAir = true;
            // The station says something else is on: trust it for this hour.
            if (first.onAir && activeShowName != null && !activeShowName.isEmpty()
                    && !activeShowName.equals(first.show.name)) {
                Show named = null;
                for (Show s : shows.values()) {
                    if (activeShowName.equals(s.name)) { named = s; break; }
                }
                if (named == null) {
                    named = new Show();
                    named.name = activeShowName;
                }
                first.show = named;
            }
        }
        return out;
    }

    private static String text(JSONObject o, String key) {
        Object v = o.opt(key);
        if (v == null || v == JSONObject.NULL) return "";
        return String.valueOf(v).trim();
    }

    /**
     * An avatar path the station gave, reduced to one that can only point at
     * the same station: no scheme, no host, no climbing out with "..".
     * Anything else is dropped and the host shows their initial instead.
     */
    static String safePath(String raw) {
        if (raw == null) return null;
        String p = raw.startsWith("/") ? raw.substring(1) : raw;
        if (p.isEmpty() || p.contains("..")) return null;
        return p.matches("[A-Za-z0-9._~-]+(/[A-Za-z0-9._~-]+)*") ? p : null;
    }
}
