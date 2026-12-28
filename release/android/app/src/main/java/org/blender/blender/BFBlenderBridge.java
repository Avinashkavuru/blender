package org.blender.blender;

import android.content.Context;
import android.util.Log;

import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;

/**
 * Sends instant, zero-drift JSON commands directly to Blender's built-in
 * 5.3/scripts/startup/bf_native_bridge.py via $TMPDIR/bf_cmd_queue.jsonl.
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

    public static boolean sendNumpad(String code, boolean ctrl) {
        try {
            JSONObject obj = new JSONObject();
            obj.put("type", "numpad");
            obj.put("code", code);
            obj.put("ctrl", ctrl);
            return enqueue(obj);
        } catch (Throwable t) {
            Log.e(TAG, "sendNumpad failed", t);
            return false;
        }
    }

    public static boolean sendAddPrimitive(String primitive) {
        try {
            JSONObject obj = new JSONObject();
            obj.put("type", "add");
            obj.put("primitive", primitive);
            return enqueue(obj);
        } catch (Throwable t) {
            Log.e(TAG, "sendAddPrimitive failed", t);
            return false;
        }
    }

    public static boolean sendShading(String mode) {
        try {
            JSONObject obj = new JSONObject();
            obj.put("type", "shading");
            obj.put("mode", mode);
            return enqueue(obj);
        } catch (Throwable t) {
            Log.e(TAG, "sendShading failed", t);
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
