package org.blender.blender;

import android.content.Context;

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
 * BFBlenderBridge — V18 Native IPC Bridge to bf_native_bridge.py.
 * Preserves all V17 public static methods + adds:
 *   - 1-shot atomic Fast Batch Queue dispatch (zero ANR)
 *   - Object highlight/glow & non-destructive single-object rebuild commands
 *   - Step Ack consumer for live SQLite object-name syncing
 *   - Fuzzy typo auto-fix helper
 */
public final class BFBlenderBridge {

    private static volatile File sBridgeDir = null;
    private static final Object FILE_LOCK = new Object();
    private static final ExecutorService IO_EXEC = Executors.newSingleThreadExecutor();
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

    private BFBlenderBridge() {
    }

    public static void init(Context context) {
        if (context == null) {
            return;
        }
        File cacheDir = context.getCacheDir();
        if (cacheDir != null) {
            if (!cacheDir.exists()) {
                cacheDir.mkdirs();
            }
            sBridgeDir = cacheDir;
        }
    }

    public static boolean isReady() {
        return sBridgeDir != null && sBridgeDir.exists();
    }

    public static File getBridgeDir() {
        return sBridgeDir;
    }

    private static File queueFile() {
        return new File(sBridgeDir, "bf_cmd_queue.jsonl");
    }

    private static File statusFile() {
        return new File(sBridgeDir, "bf_status.txt");
    }

    private static File ackFile() {
        return new File(sBridgeDir, "bf_step_ack.jsonl");
    }

    private static boolean enqueueJsonAsync(final String jsonLine) {
        if (!isReady() || jsonLine == null || jsonLine.isEmpty()) {
            return false;
        }
        IO_EXEC.execute(new Runnable() {
            @Override
            public void run() {
                synchronized (FILE_LOCK) {
                    FileOutputStream fos = null;
                    try {
                        fos = new FileOutputStream(queueFile(), true);
                        fos.write((jsonLine + "\n").getBytes(StandardCharsets.UTF_8));
                        fos.flush();
                    } catch (Exception ignored) {
                    } finally {
                        if (fos != null) {
                            try {
                                fos.close();
                            } catch (Exception ignored2) {
                            }
                        }
                    }
                }
            }
        });
        return true;
    }

    public static String fixCommandTypos(String raw) {
        if (raw == null) {
            return "";
        }
        String trimmed = raw.trim().replaceAll("\\s+", " ");
        if (trimmed.isEmpty()) {
            return "";
        }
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
            if (i > 0) {
                sb.append(' ');
            }
            sb.append(tok);
        }
        return sb.toString();
    }

    // --------------------------------------------------------------------------
    // V17 Backward-Compatible Public API
    // --------------------------------------------------------------------------

    public static boolean sendTransform(String op, String axis, double value) {
        if (!isReady()) {
            return false;
        }
        try {
            JSONObject obj = new JSONObject();
            obj.put("type", "transform");
            obj.put("op", op == null ? "G" : op);
            obj.put("axis", axis == null ? "" : axis);
            obj.put("value", value);
            return enqueueJsonAsync(obj.toString());
        } catch (Exception e) {
            return false;
        }
    }

    public static boolean sendShortcut(String key, boolean ctrl, boolean shift, boolean alt) {
        if (!isReady()) {
            return false;
        }
        try {
            JSONObject obj = new JSONObject();
            obj.put("type", "shortcut");
            obj.put("key", key == null ? "" : key);
            obj.put("ctrl", ctrl);
            obj.put("shift", shift);
            obj.put("alt", alt);
            return enqueueJsonAsync(obj.toString());
        } catch (Exception e) {
            return false;
        }
    }

    public static boolean sendNumpad(String code, boolean ctrl, boolean shift, boolean alt) {
        if (!isReady()) {
            return false;
        }
        try {
            JSONObject obj = new JSONObject();
            obj.put("type", "numpad");
            obj.put("code", code == null ? "" : code);
            obj.put("ctrl", ctrl);
            obj.put("shift", shift);
            obj.put("alt", alt);
            return enqueueJsonAsync(obj.toString());
        } catch (Exception e) {
            return false;
        }
    }

    public static boolean sendNaturalCommand(String query) {
        return sendNaturalCommand(query, -1L);
    }

    public static boolean sendNaturalCommand(String query, long stepId) {
        if (!isReady() || query == null || query.trim().isEmpty()) {
            return false;
        }
        try {
            JSONObject obj = new JSONObject();
            obj.put("type", "natural");
            obj.put("query", fixCommandTypos(query));
            obj.put("step_id", stepId);
            return enqueueJsonAsync(obj.toString());
        } catch (Exception e) {
            return false;
        }
    }

    public static boolean sendSimple(String type) {
        if (!isReady() || type == null) {
            return false;
        }
        try {
            JSONObject obj = new JSONObject();
            obj.put("type", "simple");
            obj.put("action", type);
            return enqueueJsonAsync(obj.toString());
        } catch (Exception e) {
            return false;
        }
    }

    public static void clearStatus() {
        if (!isReady()) {
            return;
        }
        synchronized (FILE_LOCK) {
            File f = statusFile();
            if (f.exists()) {
                f.delete();
            }
        }
    }

    public static String consumeStatus() {
        if (!isReady()) {
            return null;
        }
        synchronized (FILE_LOCK) {
            File f = statusFile();
            if (!f.exists() || f.length() == 0) {
                return null;
            }
            BufferedReader br = null;
            try {
                br = new BufferedReader(new InputStreamReader(new FileInputStream(f), StandardCharsets.UTF_8));
                StringBuilder sb = new StringBuilder();
                String line;
                while ((line = br.readLine()) != null) {
                    if (sb.length() > 0) {
                        sb.append(' ');
                    }
                    sb.append(line);
                }
                f.delete();
                return sb.toString().trim();
            } catch (Exception e) {
                return null;
            } finally {
                if (br != null) {
                    try {
                        br.close();
                    } catch (Exception ignored) {
                    }
                }
            }
        }
    }

    // --------------------------------------------------------------------------
    // V18 Fast Batch Queue + Highlight + Non-Destructive Rebuild + Step Acks
    // --------------------------------------------------------------------------

    public static boolean sendBatch(String batchId, List<String> commands, List<Long> stepIds) {
        if (!isReady() || commands == null || commands.isEmpty()) {
            return false;
        }
        try {
            JSONObject payload = new JSONObject();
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
            return enqueueJsonAsync(payload.toString());
        } catch (Exception e) {
            return false;
        }
    }

    public static boolean sendHighlightObject(String objName) {
        if (!isReady() || objName == null || objName.trim().isEmpty()) {
            return false;
        }
        try {
            JSONObject payload = new JSONObject();
            payload.put("type", "highlight_obj");
            payload.put("obj_name", objName.trim());
            return enqueueJsonAsync(payload.toString());
        } catch (Exception e) {
            return false;
        }
    }

    public static boolean sendClearHighlight() {
        if (!isReady()) {
            return false;
        }
        try {
            JSONObject payload = new JSONObject();
            payload.put("type", "clear_highlight");
            return enqueueJsonAsync(payload.toString());
        } catch (Exception e) {
            return false;
        }
    }

    public static boolean sendRebuildObject(
            String objName,
            List<String> recipeCmds,
            long editedStepId,
            String newCmd) {
        if (!isReady() || objName == null || objName.trim().isEmpty() || recipeCmds == null || recipeCmds.isEmpty()) {
            return false;
        }
        try {
            JSONObject payload = new JSONObject();
            payload.put("type", "rebuild_obj");
            payload.put("obj_name", objName.trim());
            payload.put("edited_step_id", editedStepId);
            payload.put("new_cmd", fixCommandTypos(newCmd));
            JSONArray arr = new JSONArray();
            for (int i = 0; i < recipeCmds.size(); i++) {
                arr.put(fixCommandTypos(recipeCmds.get(i)));
            }
            payload.put("recipe", arr);
            return enqueueJsonAsync(payload.toString());
        } catch (Exception e) {
            return false;
        }
    }

    public static List<StepAck> consumeStepAcks() {
        List<StepAck> out = new ArrayList<>();
        if (!isReady()) {
            return out;
        }
        synchronized (FILE_LOCK) {
            File f = ackFile();
            if (!f.exists() || f.length() == 0) {
                return out;
            }
            File proc = new File(sBridgeDir, "bf_step_ack.proc");
            if (!f.renameTo(proc)) {
                return out;
            }
            BufferedReader br = null;
            try {
                br = new BufferedReader(new InputStreamReader(new FileInputStream(proc), StandardCharsets.UTF_8));
                String line;
                while ((line = br.readLine()) != null) {
                    String s = line.trim();
                    if (s.isEmpty()) {
                        continue;
                    }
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
                    } catch (Exception ignoredParse) {
                    }
                }
            } catch (Exception ignoredRead) {
            } finally {
                if (br != null) {
                    try {
                        br.close();
                    } catch (Exception ignoredClose) {
                    }
                }
                proc.delete();
            }
        }
        return out;
    }
}
