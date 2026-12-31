package org.blender.blender;

import android.content.Context;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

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
                byte[] buf = new byte[(int) Math.min(f.length(), 512)];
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

    private static final ExecutorService BATCH_IO = Executors.newSingleThreadExecutor();
    private static final Map<String, String> TYPO_MAP = new HashMap<>();

    static {
        TYPO_MAP.put("bavel", "bevel");
        TYPO_MAP.put("bevl", "bevel");
        TYPO_MAP.put("widht", "width");
        TYPO_MAP.put("heigth", "height");
        TYPO_MAP.put("hight", "height");
        TYPO_MAP.put("lenght", "length");
        TYPO_MAP.put("cyllinder", "cylinder");
        TYPO_MAP.put("cylnder", "cylinder");
        TYPO_MAP.put("spher", "sphere");
        TYPO_MAP.put("extude", "extrude");
        TYPO_MAP.put("subdivde", "subdivide");
        TYPO_MAP.put("bolean", "boolean");
        TYPO_MAP.put("materal", "material");
        TYPO_MAP.put("stares", "stairs");
        TYPO_MAP.put("curvd", "curved");
        TYPO_MAP.put("pype", "pipe");
        TYPO_MAP.put("arhc", "arch");
        TYPO_MAP.put("sunst", "sunset");
        TYPO_MAP.put("daylite", "daylight");
        TYPO_MAP.put("moonlite", "moonlight");
        TYPO_MAP.put("marbel", "marble");
        TYPO_MAP.put("brik", "brick");
        TYPO_MAP.put("woter", "water");
        TYPO_MAP.put("stne", "stone");
        TYPO_MAP.put("gras", "grass");
    }

    public static class StepAck {
        public long stepId;
        public String batchId;
        public String objName;
        public String cmd;
        public boolean ok;
        public String msg;
    }

    public static String fixCommandTypos(String raw) {
        if (raw == null) return "";
        String trimmed = raw.trim().replaceAll("\\s+", " ");
        if (trimmed.isEmpty()) return "";
        String[] parts = trimmed.split(" ");
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < parts.length; i++) {
            String tok = parts[i];
            String low = tok.toLowerCase(Locale.US);
            if ("with".equals(low)) {
                String prev = i > 0 ? parts[i - 1].toLowerCase(Locale.US) : "";
                String next = (i + 1 < parts.length) ? parts[i + 1] : "";
                boolean nextNum = next.matches("-?\\d+(\\.\\d+)?");
                if (!"cut".equals(prev) && !"boolean".equals(prev) && nextNum) {
                    tok = "width";
                }
            } else if (TYPO_MAP.containsKey(low)) {
                tok = TYPO_MAP.get(low);
            }
            if (i > 0) sb.append(' ');
            sb.append(tok);
        }
        return sb.toString();
    }

    public static boolean sendNaturalCommand(String query, long stepId) {
        try {
            JSONObject obj = new JSONObject();
            obj.put("type", "natural");
            obj.put("query", fixCommandTypos(query));
            obj.put("step_id", stepId);
            return enqueue(obj);
        } catch (Throwable t) {
            Log.e(TAG, "sendNaturalCommand(stepId) failed", t);
            return false;
        }
    }

    public static boolean sendBatch(final String batchId, final List<String> commands, final List<Long> stepIds) {
        if (cacheDir == null || commands == null || commands.isEmpty()) {
            return false;
        }
        try {
            final JSONObject payload = new JSONObject();
            payload.put("type", "batch");
            payload.put("batch_id", batchId == null ? ("b_" + System.currentTimeMillis()) : batchId);
            JSONArray arr = new JSONArray();
            for (int i = 0; i < commands.size(); i++) {
                JSONObject item = new JSONObject();
                item.put("cmd", fixCommandTypos(commands.get(i)));
                long sid = (stepIds != null && i < stepIds.size()) ? stepIds.get(i) : -1L;
                item.put("step_id", sid);
                arr.put(item);
            }
            payload.put("items", arr);
            BATCH_IO.execute(new Runnable() {
                @Override
                public void run() {
                    enqueue(payload);
                }
            });
            return true;
        } catch (Throwable t) {
            Log.e(TAG, "sendBatch failed", t);
            return false;
        }
    }

    public static boolean sendHighlightObject(String objName) {
        if (objName == null || objName.trim().isEmpty()) return false;
        try {
            JSONObject obj = new JSONObject();
            obj.put("type", "highlight_obj");
            obj.put("obj_name", objName.trim());
            return enqueue(obj);
        } catch (Throwable t) {
            Log.e(TAG, "sendHighlightObject failed", t);
            return false;
        }
    }

    public static boolean sendClearHighlight() {
        try {
            JSONObject obj = new JSONObject();
            obj.put("type", "clear_highlight");
            return enqueue(obj);
        } catch (Throwable t) {
            return false;
        }
    }

    public static boolean sendRebuildObject(String objName, List<String> recipeCmds, long editedStepId, String newCmd) {
        if (objName == null || objName.trim().isEmpty() || recipeCmds == null || recipeCmds.isEmpty()) {
            return false;
        }
        try {
            final JSONObject payload = new JSONObject();
            payload.put("type", "rebuild_obj");
            payload.put("obj_name", objName.trim());
            payload.put("edited_step_id", editedStepId);
            payload.put("new_cmd", fixCommandTypos(newCmd));
            JSONArray arr = new JSONArray();
            for (int i = 0; i < recipeCmds.size(); i++) {
                arr.put(fixCommandTypos(recipeCmds.get(i)));
            }
            payload.put("recipe", arr);
            BATCH_IO.execute(new Runnable() {
                @Override
                public void run() {
                    enqueue(payload);
                }
            });
            return true;
        } catch (Throwable t) {
            Log.e(TAG, "sendRebuildObject failed", t);
            return false;
        }
    }

    public static List<StepAck> consumeStepAcks() {
        List<StepAck> out = new ArrayList<>();
        if (cacheDir == null) return out;
        synchronized (LOCK) {
            File f = new File(cacheDir, "bf_step_ack.jsonl");
            if (!f.isFile() || f.length() == 0) return out;
            File proc = new File(cacheDir, "bf_step_ack.proc");
            if (!f.renameTo(proc)) return out;
            BufferedReader br = null;
            try {
                br = new BufferedReader(new InputStreamReader(new FileInputStream(proc), StandardCharsets.UTF_8));
                String line;
                while ((line = br.readLine()) != null) {
                    String s = line.trim();
                    if (s.isEmpty()) continue;
                    try {
                        JSONObject jo = new JSONObject(s);
                        StepAck ack = new StepAck();
                        ack.stepId = jo.optLong("step_id", -1L);
                        ack.batchId = jo.optString("batch_id", "");
                        ack.objName = jo.optString("obj_name", "");
                        ack.cmd = jo.optString("cmd", "");
                        ack.ok = jo.optBoolean("ok", true);
                        ack.msg = jo.optString("msg", "");
                        out.add(ack);
                    } catch (Throwable ignoredParse) {
                    }
                }
            } catch (Throwable ignoredRead) {
            } finally {
                if (br != null) {
                    try { br.close(); } catch (Throwable ignoredClose) {}
                }
                try { proc.delete(); } catch (Throwable ignoredDel) {}
            }
        }
        return out;
    }

    public static boolean sendRequestPartsReport() {
        try {
            JSONObject obj = new JSONObject();
            obj.put("type", "parts_report");
            return enqueue(obj);
        } catch (Throwable t) {
            Log.e(TAG, "sendRequestPartsReport failed", t);
            return false;
        }
    }

    public static String consumePartsReportJson() {
        if (cacheDir == null) return null;
        synchronized (LOCK) {
            File f = new File(cacheDir, "bf_parts_report.json");
            if (!f.isFile() || f.length() == 0) return null;
            File proc = new File(cacheDir, "bf_parts_report.proc");
            if (!f.renameTo(proc)) return null;
            StringBuilder sb = new StringBuilder();
            BufferedReader br = null;
            try {
                br = new BufferedReader(new InputStreamReader(new FileInputStream(proc), StandardCharsets.UTF_8));
                String line;
                while ((line = br.readLine()) != null) {
                    sb.append(line);
                }
                return sb.toString();
            } catch (Throwable ignoredRead) {
                return null;
            } finally {
                if (br != null) {
                    try { br.close(); } catch (Throwable ignoredClose) {}
                }
                try { proc.delete(); } catch (Throwable ignoredDel) {}
            }
        }
    }

    public static boolean sendIsolateObject(String objName) {
        if (objName == null || objName.trim().isEmpty()) return false;
        try {
            JSONObject obj = new JSONObject();
            obj.put("type", "isolate_obj");
            obj.put("obj_name", objName.trim());
            return enqueue(obj);
        } catch (Throwable t) {
            Log.e(TAG, "sendIsolateObject failed", t);
            return false;
        }
    }

    public static boolean sendUnisolateAll() {
        try {
            JSONObject obj = new JSONObject();
            obj.put("type", "unisolate_all");
            return enqueue(obj);
        } catch (Throwable t) {
            return false;
        }
    }

    public static boolean sendResizePart(String objName, double wMm, double dMm, double hMm) {
        if (objName == null || objName.trim().isEmpty()) return false;
        try {
            JSONObject obj = new JSONObject();
            obj.put("type", "resize_part");
            obj.put("obj_name", objName.trim());
            obj.put("w_mm", wMm);
            obj.put("d_mm", dMm);
            obj.put("h_mm", hMm);
            return enqueue(obj);
        } catch (Throwable t) {
            Log.e(TAG, "sendResizePart failed", t);
            return false;
        }
    }

    public static boolean sendWalkVec(float mx, float my, float mz, float yaw) {
        try {
            JSONObject obj = new JSONObject();
            obj.put("type", "walk_vec");
            obj.put("mx", Math.round(mx * 1000.0) / 1000.0);
            obj.put("my", Math.round(my * 1000.0) / 1000.0);
            obj.put("mz", Math.round(mz * 1000.0) / 1000.0);
            obj.put("yaw", Math.round(yaw * 1000.0) / 1000.0);
            return enqueue(obj);
        } catch (Throwable t) {
            return false;
        }
    }

    public static boolean sendBuildControl(String action, double speed) {
        try {
            JSONObject obj = new JSONObject();
            obj.put("type", "build_ctrl");
            obj.put("action", action != null ? action : "stop");
            obj.put("speed", speed);
            return enqueue(obj);
        } catch (Throwable t) {
            Log.e(TAG, "sendBuildControl failed", t);
            return false;
        }
    }

    public static String consumeBuildHudJson() {
        if (cacheDir == null) return null;
        synchronized (LOCK) {
            File f = new File(cacheDir, "bf_build_hud.json");
            if (!f.isFile() || f.length() == 0) return null;
            File proc = new File(cacheDir, "bf_build_hud.proc");
            if (!f.renameTo(proc)) return null;
            StringBuilder sb = new StringBuilder();
            BufferedReader br = null;
            try {
                br = new BufferedReader(new InputStreamReader(new FileInputStream(proc), StandardCharsets.UTF_8));
                String line;
                while ((line = br.readLine()) != null) {
                    sb.append(line);
                }
                return sb.toString();
            } catch (Throwable ignoredRead) {
                return null;
            } finally {
                if (br != null) {
                    try { br.close(); } catch (Throwable ignoredClose) {}
                }
                try { proc.delete(); } catch (Throwable ignoredDel) {}
            }
        }
    }

    public static boolean sendStressTest(double loadKg, String spot) {
        try {
            JSONObject obj = new JSONObject();
            obj.put("type", "stress_test");
            obj.put("load_kg", loadKg);
            obj.put("spot", spot != null ? spot : "center");
            return enqueue(obj);
        } catch (Throwable t) {
            Log.e(TAG, "sendStressTest failed", t);
            return false;
        }
    }

    public static boolean sendClearStress() {
        try {
            JSONObject obj = new JSONObject();
            obj.put("type", "clear_stress");
            return enqueue(obj);
        } catch (Throwable t) {
            return false;
        }
    }

    public static String consumeStressHudJson() {
        if (cacheDir == null) return null;
        synchronized (LOCK) {
            File f = new File(cacheDir, "bf_stress_hud.json");
            if (!f.isFile() || f.length() == 0) return null;
            File proc = new File(cacheDir, "bf_stress_hud.proc");
            if (!f.renameTo(proc)) return null;
            StringBuilder sb = new StringBuilder();
            BufferedReader br = null;
            try {
                br = new BufferedReader(new InputStreamReader(new FileInputStream(proc), StandardCharsets.UTF_8));
                String line;
                while ((line = br.readLine()) != null) {
                    sb.append(line);
                }
                return sb.toString();
            } catch (Throwable ignoredRead) {
                return null;
            } finally {
                if (br != null) {
                    try { br.close(); } catch (Throwable ignoredClose) {}
                }
                try { proc.delete(); } catch (Throwable ignoredDel) {}
            }
        }
    }

    public static boolean sendVcamControl(String action) {
        try {
            JSONObject obj = new JSONObject();
            obj.put("type", "vcam_ctrl");
            obj.put("action", action != null ? action : "exit");
            return enqueue(obj);
        } catch (Throwable t) {
            Log.e(TAG, "sendVcamControl failed", t);
            return false;
        }
    }

    public static boolean sendVcamPose(float pitchRad, float yawRad, float rollRad, boolean recording) {
        try {
            JSONObject obj = new JSONObject();
            obj.put("type", "vcam_pose");
            obj.put("pitch", Math.round(pitchRad * 10000.0) / 10000.0);
            obj.put("yaw", Math.round(yawRad * 10000.0) / 10000.0);
            obj.put("roll", Math.round(rollRad * 10000.0) / 10000.0);
            obj.put("rec", recording);
            return enqueue(obj);
        } catch (Throwable t) {
            return false;
        }
    }

    public static File getCacheDir() {
        return cacheDir;
    }

    public static boolean sendExplodeCmd(String scope, double factor) {
        try {
            JSONObject obj = new JSONObject();
            obj.put("type", "explode_ctrl");
            obj.put("scope", scope != null ? scope : "selected");
            obj.put("factor", factor);
            return enqueue(obj);
        } catch (Throwable t) {
            Log.e(TAG, "sendExplodeCmd failed", t);
            return false;
        }
    }

    public static boolean sendMovePart(String objName, double dx, double dy, double dz) {
        if (objName == null || objName.trim().isEmpty()) return false;
        try {
            JSONObject obj = new JSONObject();
            obj.put("type", "move_part");
            obj.put("obj_name", objName.trim());
            obj.put("dx", dx);
            obj.put("dy", dy);
            obj.put("dz", dz);
            return enqueue(obj);
        } catch (Throwable t) {
            return false;
        }
    }

    public static boolean sendRotatePart(String objName, double rxDeg, double ryDeg, double rzDeg) {
        if (objName == null || objName.trim().isEmpty()) return false;
        try {
            JSONObject obj = new JSONObject();
            obj.put("type", "rotate_part");
            obj.put("obj_name", objName.trim());
            obj.put("rx", rxDeg);
            obj.put("ry", ryDeg);
            obj.put("rz", rzDeg);
            return enqueue(obj);
        } catch (Throwable t) {
            return false;
        }
    }

    public static boolean sendHingeControl(String action, String scope, String kind) {
        try {
            JSONObject obj = new JSONObject();
            obj.put("type", "hinge_ctrl");
            obj.put("action", action != null ? action : "toggle");
            obj.put("scope", scope != null ? scope : "all");
            obj.put("kind", kind != null ? kind : "auto");
            return enqueue(obj);
        } catch (Throwable t) {
            Log.e(TAG, "sendHingeControl failed", t);
            return false;
        }
    }

    public static boolean sendVcamDolly(float fwd, float right, float up) {
        try {
            JSONObject obj = new JSONObject();
            obj.put("type", "vcam_dolly");
            obj.put("fwd", Math.round(fwd * 1000.0) / 1000.0);
            obj.put("right", Math.round(right * 1000.0) / 1000.0);
            obj.put("up", Math.round(up * 1000.0) / 1000.0);
            return enqueue(obj);
        } catch (Throwable t) {
            return false;
        }
    }

    public static boolean sendImage3D(String mode, String frontPng, String sidePng, String frontGrid, String sideGrid, String axis) {
        try {
            JSONObject obj = new JSONObject();
            obj.put("type", "image_3d");
            obj.put("mode", mode != null ? mode : "ref_plane");
            obj.put("front_png", frontPng != null ? frontPng : "");
            obj.put("side_png", sidePng != null ? sidePng : "");
            obj.put("front_grid", frontGrid != null ? frontGrid : "");
            obj.put("side_grid", sideGrid != null ? sideGrid : "");
            obj.put("axis", axis != null ? axis : "FRONT");
            return enqueue(obj);
        } catch (Throwable t) {
            Log.e(TAG, "sendImage3D failed", t);
            return false;
        }
    }

    public static String consumeActivePartJson() {
        if (cacheDir == null) return null;
        synchronized (LOCK) {
            File f = new File(cacheDir, "bf_active_part.json");
            if (!f.isFile() || f.length() == 0) return null;
            File proc = new File(cacheDir, "bf_active_part.proc");
            if (!f.renameTo(proc)) return null;
            StringBuilder sb = new StringBuilder();
            BufferedReader br = null;
            try {
                br = new BufferedReader(new InputStreamReader(new FileInputStream(proc), StandardCharsets.UTF_8));
                String line;
                while ((line = br.readLine()) != null) {
                    sb.append(line);
                }
                return sb.toString();
            } catch (Throwable ignoredRead) {
                return null;
            } finally {
                if (br != null) {
                    try { br.close(); } catch (Throwable ignoredClose) {}
                }
                try { proc.delete(); } catch (Throwable ignoredDel) {}
            }
        }
    }
}
