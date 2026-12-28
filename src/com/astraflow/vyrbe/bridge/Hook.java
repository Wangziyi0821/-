package com.astraflow.vyrbe.bridge;

import android.app.BroadcastOptions;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Bundle;
import android.os.SystemClock;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

public class Hook implements de.robv.android.xposed.IXposedHookLoadPackage {
    private static final String PKG = "com.vyrbe.music";
    private static final String ACTION_LYRICS = "com.astraflow.tool.action.PLAYER_LYRICS";
    private static final String ACTION_REQUEST = "com.astraflow.lyrics.ACTION_REQUEST_PLAYER_LYRICS";
    private static final String TAG = "VyrbeAstraLyric: ";

    private static Context appContext;
    private static boolean receiverRegistered;
    private static volatile String title = "";
    private static volatile String artist = "";
    private static volatile String lastKey = "";
    private static volatile String lastLrc = "";
    private static volatile String lastTrans = "";
    private static volatile long lastLrcAt = 0L;
    private static volatile boolean sent = false;
    private static volatile long lastSendAt = 0L;
    private static final HashMap<String, String> lrcCache = new HashMap<String, String>();
    private static final HashMap<String, String> transCache = new HashMap<String, String>();
    private static final HashMap<String, HashSet<String>> gramsCache = new HashMap<String, HashSet<String>>();

    private static String trackKey(String t, String a) {
        return (t == null ? "" : t) + "\u0001" + (a == null ? "" : a);
    }

    private static HashSet<String> lyricGrams(String lrc) {
        HashSet<String> set = new HashSet<String>();
        if (lrc == null) return set;
        StringBuilder norm = new StringBuilder();
        String[] arr = lrc.split("\n");
        for (String line : arr) {
            if (line == null) continue;
            int idx = line.indexOf(']');
            String text = idx >= 0 ? line.substring(idx + 1) : line;
            for (int i = 0; i < text.length(); i++) {
                char c = text.charAt(i);
                if (Character.isLetterOrDigit(c)) norm.append(Character.toLowerCase(c));
            }
        }
        for (int i = 0; i + 7 < norm.length(); i++) {
            set.add(norm.substring(i, i + 8));
        }
        return set;
    }

    private static boolean isSameLyricFamily(HashSet<String> a, HashSet<String> b) {
        if (a == null || b == null) return false;
        int min = Math.min(a.size(), b.size());
        if (min < 30) return false;
        int shared = 0;
        for (String s : a) if (b.contains(s)) shared++;
        return shared * 2L * 100 >= (long) (a.size() + b.size()) * 50L; // Dice >= 0.50
    }

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) throws Throwable {
        if (!PKG.equals(lpparam.packageName)) return;

        try {
            Class<?> appCls = XposedHelpers.findClass("android.app.Application", lpparam.classLoader);
            XposedBridge.hookAllMethods(appCls, "attach", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (param.args != null && param.args.length > 0 && param.args[0] instanceof Context) {
                        appContext = (Context) param.args[0];
                        registerRequestReceiver();
                        sendNow(false);
                    }
                }
            });
        } catch (Throwable t) {
            XposedBridge.log(TAG + "attach hook fail " + t);
        }

        try {
            Class<?> msCls = XposedHelpers.findClass("android.media.session.MediaSession", lpparam.classLoader);
            XposedBridge.hookAllMethods(msCls, "setMetadata", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        if (param.args == null || param.args.length == 0 || param.args[0] == null) return;
                        Object md = param.args[0];
                        String t = str(md, "getText", "android.media.metadata.TITLE");
                        if (t == null || t.isEmpty()) t = str(md, "getString", "android.media.metadata.TITLE");
                        String a = str(md, "getText", "android.media.metadata.ARTIST");
                        if (a == null || a.isEmpty()) a = str(md, "getString", "android.media.metadata.ARTIST");
                        if (t == null) t = "";
                        if (a == null) a = "";
                        String oldT = title;
                        String oldA = artist;
                        boolean trackChanged = (!oldT.isEmpty() || !oldA.isEmpty()) && (!t.equals(oldT) || !a.equals(oldA));
                        title = t;
                        artist = a;
                        if (trackChanged) {
                            // New track: drop the previous song's lyric so it can never be
                            // paired with the new title/artist; if we already parsed this
                            // track's lyric before, reuse it, otherwise tell the island to clear.
                            lastLrc = "";
                            lastTrans = "";
                            lastKey = "";
                            sent = false;
                            String k = trackKey(t, a);
                            String cached = lrcCache.get(k);
                            if (cached != null && !cached.isEmpty()) {
                                lastLrc = cached;
                                String tr = transCache.get(k);
                                lastTrans = tr == null ? "" : tr;
                                lastLrcAt = SystemClock.elapsedRealtime();
                                sendNow(true);
                            } else {
                                sendClear();
                            }
                        } else {
                            sendNow(false);
                        }
                    } catch (Throwable t) {
                        XposedBridge.log(TAG + "setMetadata hook err " + t);
                    }
                }
            });
        } catch (Throwable t) {
            XposedBridge.log(TAG + "meta hook fail " + t);
        }

        try {
            Class<?> parser = XposedHelpers.findClass("oa3", lpparam.classLoader);
            XposedBridge.hookAllMethods(parser, "l", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        Object res = param.getResult();
                        if (res == null) return;
                        String lrc = buildLrc(res);
                        if (lrc == null || lrc.isEmpty()) return;
                        XposedBridge.log(TAG + "oa3.l parsed title=" + title + " artist=" + artist + " len=" + lrc.length());
                        String tr = buildTranslation(res);
                        String k = trackKey(title, artist);
                        HashSet<String> newGrams = lyricGrams(lrc);
                        synchronized (lrcCache) {
                            // Vyrbe may fetch several lyric candidates for one song; it uses the
                            // first valid one. Keep the first accepted lyric and ignore later
                            // alternates (which often belong to a different song with same title).
                            String existing = lrcCache.get(k);
                            if (existing != null && !existing.isEmpty()) {
                                XposedBridge.log(TAG + "ignored alternate lyric title=" + title);
                                return;
                            }
                            // Reject late parse results that actually belong to another
                            // (previous) track: they share most of the lyric text with it.
                            String dupOf = null;
                            for (String oldKey : lrcCache.keySet()) {
                                if (oldKey.equals(k)) continue;
                                if (isSameLyricFamily(newGrams, gramsCache.get(oldKey))) {
                                    dupOf = oldKey;
                                    break;
                                }
                            }
                            if (dupOf != null) {
                                // Refresh that other track's cached variant but do not bind it
                                // to the song that is playing now.
                                if (lrc.length() >= lrcCache.get(dupOf).length()) {
                                    lrcCache.put(dupOf, lrc);
                                    transCache.put(dupOf, tr == null ? "" : tr);
                                    gramsCache.put(dupOf, newGrams);
                                }
                                XposedBridge.log(TAG + "ignored stale lyric title=" + title + " matches=" + dupOf.replace('\u0001', '/'));
                                return;
                            }
                            lrcCache.put(k, lrc);
                            transCache.put(k, tr == null ? "" : tr);
                            gramsCache.put(k, newGrams);
                        }
                        lastLrc = lrc;
                        lastTrans = tr;
                        lastLrcAt = SystemClock.elapsedRealtime();
                        sendNow(false);
                    } catch (Throwable t) {
                        XposedBridge.log(TAG + "lyric hook err " + t);
                    }
                }
            });
        } catch (Throwable t) {
            XposedBridge.log(TAG + "lyric hook fail " + t);
        }
    }

    private static void registerRequestReceiver() {
        if (receiverRegistered || appContext == null) return;
        try {
            BroadcastReceiver recv = new BroadcastReceiver() {
                @Override
                public void onReceive(Context context, Intent intent) {
                    try {
                        if (intent != null && ACTION_REQUEST.equals(intent.getAction())) {
                            XposedBridge.log(TAG + "request received");
                            sendNow(true);
                        }
                    } catch (Throwable t) {
                        XposedBridge.log(TAG + "request recv err " + t);
                    }
                }
            };
            IntentFilter filter = new IntentFilter(ACTION_REQUEST);
            appContext.registerReceiver(recv, filter, 2);
            receiverRegistered = true;
            XposedBridge.log(TAG + "request receiver registered");
        } catch (Throwable t) {
            XposedBridge.log(TAG + "register receiver fail " + t);
        }
    }

    private static String str(Object md, String method, String key) {
        try {
            Method m = md.getClass().getMethod(method, String.class);
            Object v = m.invoke(md, key);
            return v == null ? null : v.toString();
        } catch (Throwable t) {
            return null;
        }
    }

    private static String buildLrc(Object lyrics) throws Exception {
        Field fa = lyrics.getClass().getDeclaredField("a");
        fa.setAccessible(true);
        Object listObj = fa.get(lyrics);
        if (!(listObj instanceof List)) return null;
        List<?> list = (List<?>) listObj;
        if (list.isEmpty()) return null;
        StringBuilder sb = new StringBuilder();
        for (Object line : list) {
            if (line == null) continue;
            long t = fieldLong(line, "a");
            String text = fieldStr(line, "b");
            if (text == null) text = "";
            sb.append(fmt(t)).append(text).append('\n');
        }
        return sb.toString();
    }

    private static String buildTranslation(Object lyrics) throws Exception {
        Field fa = lyrics.getClass().getDeclaredField("a");
        fa.setAccessible(true);
        Object listObj = fa.get(lyrics);
        if (!(listObj instanceof List)) return "";
        List<?> list = (List<?>) listObj;
        StringBuilder sb = new StringBuilder();
        boolean any = false;
        for (Object line : list) {
            if (line == null) continue;
            String tr = fieldStr(line, "c");
            if (tr == null || tr.trim().isEmpty()) continue;
            any = true;
            long t = fieldLong(line, "a");
            sb.append(fmt(t)).append(tr).append('\n');
        }
        return any ? sb.toString() : "";
    }

    private static long fieldLong(Object o, String name) {
        try {
            Field f = o.getClass().getDeclaredField(name);
            f.setAccessible(true);
            return f.getLong(o);
        } catch (Throwable t) {
            return 0;
        }
    }

    private static String fieldStr(Object o, String name) {
        try {
            Field f = o.getClass().getDeclaredField(name);
            f.setAccessible(true);
            Object v = f.get(o);
            return v == null ? null : v.toString();
        } catch (Throwable t) {
            return null;
        }
    }

    private static String fmt(long ms) {
        if (ms < 0) ms = 0;
        long m = ms / 60000;
        long s = (ms % 60000) / 1000;
        long cs = (ms % 1000) / 10;
        return String.format(Locale.ROOT, "[%02d:%02d.%02d]", m, s, cs);
    }

    private static void sendBroadcastJson(String json, String logTag) {
        try {
            if (appContext == null) return;
            Intent intent = new Intent(ACTION_LYRICS);
            intent.setPackage("com.android.systemui");
            intent.putExtra("lyrics", json);
            Bundle opts = null;
            try {
                BroadcastOptions bo = BroadcastOptions.makeBasic();
                bo.setShareIdentityEnabled(true);
                opts = bo.toBundle();
            } catch (Throwable ignore) {
            }
            if (opts != null) appContext.sendBroadcast(intent, null, opts);
            else appContext.sendBroadcast(intent);
            lastSendAt = SystemClock.elapsedRealtime();
            XposedBridge.log(TAG + logTag + " title=" + title + " artist=" + artist + " opts=" + (opts != null));
        } catch (Throwable t) {
            XposedBridge.log(TAG + "send err " + t);
        }
    }

    private static synchronized void sendClear() {
        try {
            if (appContext == null) return;
            StringBuilder sb = new StringBuilder();
            sb.append('{');
            sb.append("\"songName\":").append(q(title == null ? "" : title)).append(',');
            sb.append("\"artist\":").append(q(artist == null ? "" : artist)).append(',');
            sb.append("\"lyric\":\"\",\"noLyric\":true}");
            sendBroadcastJson(sb.toString(), "cleared");
        } catch (Throwable t) {
            XposedBridge.log(TAG + "clear err " + t);
        }
    }

    private static synchronized void sendNow(boolean force) {
        try {
            if (appContext == null || lastLrc == null || lastLrc.isEmpty()) return;
            String key = title + "\u0001" + artist + "\u0001" + lastLrc;
            if (!force && sent && key.equals(lastKey)) return;
            long now = SystemClock.elapsedRealtime();
            if (force && now - lastSendAt < 150) return;

            StringBuilder sb = new StringBuilder();
            sb.append('{');
            sb.append("\"songName\":").append(q(title == null ? "" : title)).append(',');
            sb.append("\"artist\":").append(q(artist == null ? "" : artist)).append(',');
            sb.append("\"lyric\":").append(q(lastLrc));
            if (lastTrans != null && !lastTrans.isEmpty()) {
                sb.append(",\"translation\":").append(q(lastTrans));
            }
            sb.append('}');
            String json = sb.toString();

            sendBroadcastJson(json, "sent title");
            sent = true;
            lastKey = key;
            XposedBridge.log(TAG + "sent len=" + lastLrc.length());
        } catch (Throwable t) {
            XposedBridge.log(TAG + "send err " + t);
        }
    }

    private static String q(String s) {
        if (s == null) s = "";
        StringBuilder sb = new StringBuilder(s.length() + 16);
        sb.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"': sb.append("\\\""); break;
                case '\\': sb.append("\\\\"); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                case '\t': sb.append("\\t"); break;
                case '\b': sb.append("\\b"); break;
                case '\f': sb.append("\\f"); break;
                default:
                    if (c < 0x20) {
                        sb.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
            }
        }
        sb.append('"');
        return sb.toString();
    }
}
