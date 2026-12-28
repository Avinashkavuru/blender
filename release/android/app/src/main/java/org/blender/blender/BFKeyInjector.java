package org.blender.blender;

import android.os.Handler;
import android.os.Looper;
import android.view.KeyEvent;

import org.libsdl.app.SDLActivity;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * V12 Hybrid Dispatcher:
 *   - Routes Blender shortcuts & exact multi-letter transforms (SX9, SZ5, RZ45, GZ-2)
 *     directly through BFBlenderBridge (zero cursor bugs, zero modal traps, full tool sync!).
 *   - Smart handwriting OCR sanitizer fixes SXS->SX5, 5X5->SX5, SXD->SX0, SZI->SZ1 automatically!
 *   - Keeps direct SDL key/text injection for TXT mode (Preferences Search, F3, Rename) & fallback.
 */
public final class BFKeyInjector {
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    // Parses exact multi-letter numeric transforms: e.g. SX9, SZ5, SY-1.5, RZ45, GX2, S0.5, E2
    private static final Pattern EXACT_TRANSFORM_PAT =
        Pattern.compile("^([GRSE])([XYZ]?)([-+]?(?:\\d+(?:\\.\\d*)?|\\.\\d+))$");

    // Single-letter shortcut (A-Z, 0-9)
    private static final Pattern SINGLE_KEY_PAT = Pattern.compile("^[A-Z0-9]$");

    public static final class ParsedTransform {
        public final String op;
        public final String axis;
        public final double value;
        public final String displayLabel;

        ParsedTransform(String op, String axis, double value, String displayLabel) {
            this.op = op;
            this.axis = axis;
            this.value = value;
            this.displayLabel = displayLabel;
        }
    }

    private static final class Step {
        final int keyCode;
        final boolean down;
        final String commitText;
        final long delayMs;

        Step(int keyCode, boolean down, long delayMs) {
            this.keyCode = keyCode;
            this.down = down;
            this.commitText = null;
            this.delayMs = delayMs;
        }

        Step(String commitText, long delayMs) {
            this.keyCode = 0;
            this.down = false;
            this.commitText = commitText;
            this.delayMs = delayMs;
        }
    }

    private BFKeyInjector() {}

    /**
     * Normalizes common handwriting OCR ambiguities in Blender CMD shortcuts:
     *   "SXS" -> "SX5", "5x5" -> "SX5", "5Z10" -> "SZ10", "SZS" -> "SZ5",
     *   "SXO"/"SXD" -> "SX0", "RZg0" -> "RZ90", "S X 9" -> "SX9".
     */
    public static String sanitizeCmdCandidate(String raw) {
        if (raw == null) return "";
        String s = raw.trim().replaceAll("\\s+", "");
        if (s.isEmpty()) return "";
        String u = s.toUpperCase(Locale.US);

        if (u.length() == 1) {
            return u;
        }

        // Fix first char '5' -> 'S' when followed by X/Y/Z or digits (e.g. 5X5 -> SX5)
        if (u.charAt(0) == '5' && u.length() >= 2 &&
            (u.charAt(1) == 'X' || u.charAt(1) == 'Y' || u.charAt(1) == 'Z')) {
            u = "S" + u.substring(1);
        }
        // Fix first char '6' -> 'G' when followed by X/Y/Z (e.g. 6Z5 -> GZ5)
        if (u.charAt(0) == '6' && u.length() >= 2 &&
            (u.charAt(1) == 'X' || u.charAt(1) == 'Y' || u.charAt(1) == 'Z')) {
            u = "G" + u.substring(1);
        }

        // If starts with G/R/S/E, normalize trailing OCR-confused digits after optional X/Y/Z
        char op = u.charAt(0);
        if (op == 'G' || op == 'R' || op == 'S' || op == 'E') {
            int idx = 1;
            String axis = "";
            if (idx < u.length() && (u.charAt(idx) == 'X' || u.charAt(idx) == 'Y' || u.charAt(idx) == 'Z')) {
                axis = String.valueOf(u.charAt(idx));
                idx++;
            }
            if (idx < u.length()) {
                String tailOrig = s.substring(Math.min(idx, s.length()));
                StringBuilder numBuf = new StringBuilder();
                boolean allConvertible = true;
                for (int i = 0; i < tailOrig.length(); i++) {
                    char ch = tailOrig.charAt(i);
                    char uch = Character.toUpperCase(ch);
                    if ((ch >= '0' && ch <= '9') || ch == '.' || ch == '-' || ch == '+') {
                        numBuf.append(ch);
                    } else if (uch == 'S') {
                        numBuf.append('5');
                    } else if (uch == 'O' || uch == 'D') {
                        numBuf.append('0');
                    } else if (uch == 'I' || uch == 'L' || ch == '|') {
                        numBuf.append('1');
                    } else if (uch == 'Z') {
                        numBuf.append('2');
                    } else if (uch == 'B') {
                        numBuf.append('8');
                    } else if (ch == 'g' || ch == 'q' || uch == 'Q') {
                        numBuf.append('9');
                    } else {
                        allConvertible = false;
                        break;
                    }
                }
                if (allConvertible && numBuf.length() > 0) {
                    return op + axis + numBuf.toString();
                }
            }
        }
        return u;
    }

    public static ParsedTransform parseExactTransform(String raw) {
        String norm = sanitizeCmdCandidate(raw);
        Matcher m = EXACT_TRANSFORM_PAT.matcher(norm);
        if (!m.matches()) {
            return null;
        }
        String op = m.group(1);
        String axis = m.group(2);
        String numStr = m.group(3);
        try {
            double val = Double.parseDouble(numStr);
            return new ParsedTransform(op, axis, val, op + axis + numStr);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    public static boolean isSingleKey(String raw) {
        String norm = sanitizeCmdCandidate(raw);
        return SINGLE_KEY_PAT.matcher(norm).matches();
    }

    /**
     * Executes an exact transform via Blender Python bridge (zero drift, tool-synced, undo-safe!),
     * with automatic SDL key fallback if bridge isn't ready yet.
     */
    public static boolean executeTransform(String op, String axis, double value) {
        if (BFBlenderBridge.isReady() && BFBlenderBridge.sendTransform(op, axis, value)) {
            return true;
        }
        String numStr = (value == Math.floor(value) && !Double.isInfinite(value))
            ? Long.toString((long) value)
            : Double.toString(value);
        String seq = op + (axis != null ? axis : "") + numStr;
        sendRawKeySequence(seq, false, false, false, true);
        return true;
    }

    /**
     * Executes a single shortcut via Blender Python bridge (cursor-independent + tool-synced!),
     * with SDL fallback when bridge isn't ready.
     */
    public static String executeShortcut(String key, boolean ctrl, boolean shift, boolean alt) {
        if (key == null || key.trim().isEmpty()) return "";
        String k = key.trim().toUpperCase(Locale.US);
        if (BFBlenderBridge.isReady() && BFBlenderBridge.sendShortcut(k, ctrl, shift, alt)) {
            return formatChordLabel(k, ctrl, shift, alt);
        }
        int kc = nameToKeyCode(k);
        if (kc != KeyEvent.KEYCODE_UNKNOWN) {
            sendChord(kc, ctrl, shift, alt);
            return formatChordLabel(k, ctrl, shift, alt);
        }
        return "";
    }

    public static void executeNumpad(String code, boolean ctrl, int fallbackKeyCode) {
        if (BFBlenderBridge.isReady() && BFBlenderBridge.sendNumpad(code, ctrl)) {
            return;
        }
        sendChord(fallbackKeyCode, ctrl, false, false);
    }

    public static void sendChord(int keyCode, boolean ctrl, boolean shift, boolean alt) {
        if (SDLActivity.mBrokenLibraries || keyCode == KeyEvent.KEYCODE_UNKNOWN) {
            return;
        }
        List<Step> steps = new ArrayList<>();
        long t = 0;
        if (ctrl)  { steps.add(new Step(KeyEvent.KEYCODE_CTRL_LEFT, true, t));  t += 22; }
        if (shift) { steps.add(new Step(KeyEvent.KEYCODE_SHIFT_LEFT, true, t)); t += 22; }
        if (alt)   { steps.add(new Step(KeyEvent.KEYCODE_ALT_LEFT, true, t));   t += 22; }

        steps.add(new Step(keyCode, true, t));
        t += 30;
        steps.add(new Step(keyCode, false, t));
        t += 20;

        if (alt)   { steps.add(new Step(KeyEvent.KEYCODE_ALT_LEFT, false, t));   t += 16; }
        if (shift) { steps.add(new Step(KeyEvent.KEYCODE_SHIFT_LEFT, false, t)); t += 16; }
        if (ctrl)  { steps.add(new Step(KeyEvent.KEYCODE_CTRL_LEFT, false, t)); }

        scheduleSteps(steps);
    }

    public static void sendKey(int keyCode) {
        sendChord(keyCode, false, false, false);
    }

    public static void sendBackspace(int count) {
        if (SDLActivity.mBrokenLibraries || count <= 0) {
            return;
        }
        int safeCount = Math.min(count, 40);
        List<Step> steps = new ArrayList<>();
        long t = 0;
        for (int i = 0; i < safeCount; i++) {
            steps.add(new Step(KeyEvent.KEYCODE_DEL, true, t));
            t += 18;
            steps.add(new Step(KeyEvent.KEYCODE_DEL, false, t));
            t += 20;
        }
        scheduleSteps(steps);
    }

    public static void sendClearTextField() {
        if (SDLActivity.mBrokenLibraries) {
            return;
        }
        List<Step> steps = new ArrayList<>();
        long t = 0;
        steps.add(new Step(KeyEvent.KEYCODE_CTRL_LEFT, true, t));  t += 20;
        steps.add(new Step(KeyEvent.KEYCODE_A, true, t));          t += 26;
        steps.add(new Step(KeyEvent.KEYCODE_A, false, t));         t += 20;
        steps.add(new Step(KeyEvent.KEYCODE_CTRL_LEFT, false, t)); t += 26;
        steps.add(new Step(KeyEvent.KEYCODE_DEL, true, t));        t += 26;
        steps.add(new Step(KeyEvent.KEYCODE_DEL, false, t));
        scheduleSteps(steps);
    }

    private static void sendRawKeySequence(String upper, boolean ctrl, boolean shift, boolean alt, boolean autoEnter) {
        if (SDLActivity.mBrokenLibraries || upper == null || upper.isEmpty()) return;
        List<Step> steps = new ArrayList<>();
        long t = 0;
        for (int i = 0; i < upper.length(); i++) {
            char c = upper.charAt(i);
            int kc = charToKeyCode(c);
            if (kc == KeyEvent.KEYCODE_UNKNOWN) continue;
            steps.add(new Step(kc, true, t));
            t += 28;
            steps.add(new Step(kc, false, t));
            if (i == 0 && (c == 'G' || c == 'R' || c == 'S' || c == 'E')) t += 150;
            else if (c == 'X' || c == 'Y' || c == 'Z') t += 100;
            else t += 80;
        }
        if (autoEnter && !steps.isEmpty()) {
            t += 130;
            steps.add(new Step(KeyEvent.KEYCODE_ENTER, true, t));
            t += 30;
            steps.add(new Step(KeyEvent.KEYCODE_ENTER, false, t));
        }
        if (!steps.isEmpty()) scheduleSteps(steps);
    }

    public static void sendText(String text) {
        if (SDLActivity.mBrokenLibraries || text == null || text.isEmpty()) {
            return;
        }
        MAIN.post(() -> {
            try {
                SDLActivity.bfCommitText(text);
            } catch (Throwable ignored) {
            }
        });
    }

    public static void replaceLastText(int deleteCount, String newText) {
        if (SDLActivity.mBrokenLibraries || newText == null || newText.isEmpty()) {
            return;
        }
        List<Step> steps = new ArrayList<>();
        long t = 0;
        int safeDel = Math.min(Math.max(0, deleteCount), 40);
        for (int i = 0; i < safeDel; i++) {
            steps.add(new Step(KeyEvent.KEYCODE_DEL, true, t));
            t += 16;
            steps.add(new Step(KeyEvent.KEYCODE_DEL, false, t));
            t += 18;
        }
        t += 26;
        steps.add(new Step(newText, t));
        scheduleSteps(steps);
    }

    private static void scheduleSteps(List<Step> steps) {
        for (final Step s : steps) {
            MAIN.postDelayed(() -> {
                if (SDLActivity.mBrokenLibraries) {
                    return;
                }
                try {
                    if (s.commitText != null) {
                        SDLActivity.bfCommitText(s.commitText);
                    } else if (s.down) {
                        SDLActivity.onNativeKeyDown(s.keyCode);
                    } else {
                        SDLActivity.onNativeKeyUp(s.keyCode);
                    }
                } catch (Throwable ignored) {
                }
            }, s.delayMs);
        }
    }

    public static int nameToKeyCode(String name) {
        if ("TAB".equals(name)) return KeyEvent.KEYCODE_TAB;
        if ("F3".equals(name)) return KeyEvent.KEYCODE_F3;
        if ("ESC".equals(name)) return KeyEvent.KEYCODE_ESCAPE;
        if ("ENTER".equals(name)) return KeyEvent.KEYCODE_ENTER;
        if (name.length() == 1) return charToKeyCode(name.charAt(0));
        return KeyEvent.KEYCODE_UNKNOWN;
    }

    public static int charToKeyCode(char c) {
        if (c >= 'A' && c <= 'Z') return KeyEvent.KEYCODE_A + (c - 'A');
        if (c >= 'a' && c <= 'z') return KeyEvent.KEYCODE_A + (c - 'a');
        if (c >= '0' && c <= '9') return KeyEvent.KEYCODE_0 + (c - '0');
        switch (c) {
            case '.': return KeyEvent.KEYCODE_PERIOD;
            case '-': return KeyEvent.KEYCODE_MINUS;
            case '+': return KeyEvent.KEYCODE_EQUALS;
            case '/': return KeyEvent.KEYCODE_SLASH;
            case ',': return KeyEvent.KEYCODE_COMMA;
            case ' ': return KeyEvent.KEYCODE_SPACE;
            case '\n': return KeyEvent.KEYCODE_ENTER;
            default: return KeyEvent.KEYCODE_UNKNOWN;
        }
    }

    private static String formatChordLabel(String key, boolean ctrl, boolean shift, boolean alt) {
        StringBuilder sb = new StringBuilder();
        if (ctrl) sb.append("Ctrl+");
        if (shift) sb.append("Shift+");
        if (alt) sb.append("Alt+");
        sb.append(key);
        return sb.toString();
    }
}
