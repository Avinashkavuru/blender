package org.blender.blender;

import android.content.Context;
import android.util.Log;

import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;

/**
 * V13 Atomic JSONL Bridge <-> Blender's real universal bf_native_bridge.py.
 */
public final class BFBlenderBridge {
    private static final String TAG = "BFBridge";
    private static final Object LOCK = new Object();
    private static File cacheDir;

    private BFBlenderBridge() {}

    public static void init(Context context) {
        if (context != null) {
            cacheDir = context.getCacheDir();
        }
    }

    public static boolean isReady() {
        if (cacheDir == null) return false;
        return new File(cacheDir, "bf_bridge_ready").isFile();
    }

    public static boolean sendTransform(String op, String axis, double value) {
        try {
            JSONObject obj = new JSONObject();
            obj.put("type", "transform");
            obj.put("op", op);
            obj.put("axis", axis != null ? axis : "");
            obj.put("value", value);
            return enqueue(obj);
        } catch (Throwable t) {
            Log.e(TAG, "sendTransform failed", t);
            return false;
        }
    }

    public static boolean sendShortcut(String key, boolean ctrl, boolean shift, boolean alt) {
        try {
            JSONObject obj = new JSONObject();
            obj.put("type", "shortcut");
            obj.put("key", key);
            obj.put("ctrl", ctrl);
            obj.put("shift", shift);
            obj.put("alt", alt);
            return enqueue(obj);
        } catch (Throwable t) {
            Log.e(TAG, "sendShortcut failed", t);
            return false;
        }
    }

    public static boolean sendNumpad(String code, boolean ctrl, boolean shift, boolean alt) {
        try {
            JSONObject obj = new JSONObject();
            obj.put("type", "numpad");
            obj.put("code", code);
            obj.put("ctrl", ctrl);
            obj.put("shift", shift);
            obj.put("alt", alt);
            return enqueue(obj);
        } catch (Throwable t) {
            Log.e(TAG, "sendNumpad failed", t);
            return false;
        }
    }

    public static boolean sendNaturalCommand(String query) {
        try {
            JSONObject obj = new JSONObject();
            obj.put("type", "natural");
            obj.put("query", query);
            return enqueue(obj);
        } catch (Throwable t) {
            Log.e(TAG, "sendNaturalCommand failed", t);
            return false;
        }
    }

    public static boolean sendSimple(String type) {
        try {
            JSONObject obj = new JSONObject();
            obj.put("type", type);
            return enqueue(obj);
        } catch (Throwable t) {
            Log.e(TAG, "sendSimple failed", t);
            return false;
        }
    }

    public static void clearStatus() {
        if (cacheDir == null) return;
        File f = new File(cacheDir, "bf_cmd_status.txt");
        if (f.exists()) {
            try { f.delete(); } catch (Throwable ignored) {}
        }
    }

    public static String consumeStatus() {
        if (cacheDir == null) return null;
        File f = new File(cacheDir, "bf_cmd_status.txt");
        if (!f.isFile()) return null;
        synchronized (LOCK) {
            try (FileInputStream fis = new FileInputStream(f)) {
                byte[] buf = new byte[(int) Math.min(f.length(), 256)];
                int n = fis.read(buf);
                f.delete();
                if (n > 0) {
                    return new String(buf, 0, n, StandardCharsets.UTF_8).trim();
                }
            } catch (Throwable ignored) {
            }
        }
        return null;
    }


    public static boolean isTextUiActive() {
        if (cacheDir == null) return false;
        File f = new File(cacheDir, "bf_editor_mode.txt");
        if (!f.isFile()) return false;
        try (FileInputStream fis = new FileInputStream(f)) {
            byte[] buf = new byte[(int) Math.min(f.length(), 32)];
            int n = fis.read(buf);
            if (n > 0) {
                return "TEXT_UI".equals(new String(buf, 0, n, StandardCharsets.UTF_8).trim());
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static boolean enqueue(JSONObject obj) {
        if (cacheDir == null) {
            return false;
        }
        File queueFile = new File(cacheDir, "bf_cmd_queue.jsonl");
        byte[] bytes = (obj.toString() + "\n").getBytes(StandardCharsets.UTF_8);
        synchronized (LOCK) {
            try (FileOutputStream fos = new FileOutputStream(queueFile, true)) {
                fos.write(bytes);
                fos.flush();
                return true;
            } catch (Throwable t) {
                Log.e(TAG, "enqueue failed", t);
                return false;
            }
        }
    }
}
