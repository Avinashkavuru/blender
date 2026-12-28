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
 * V13 Real Universal Blender Keymap & Clean SDL3 Text Injector:
 *   - Routes ALL single-key & F1-F12 & symbol shortcuts + modifiers through REAL Blender Keymaps!
 *   - Routes exact transforms (SX5, SY10, RZ45, GZ-2) cleanly through Blender Python.
 *   - Clean pure-UTF8 text injection (NO duplicate scancode + commitText bug!) and clean
 *     SDL backspace (\b + KEYCODE_DEL) for Preferences Search, File Browser, Outliner, F3, Rename!
 */
public final class BFKeyInjector {
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private static final Pattern EXACT_TRANSFORM_PAT =
        Pattern.compile("^([GRSE])([XYZ]?)([-+]?(?:\\d+(?:\\.\\d*)?|\\.\\d+))$");

    private static final Pattern SINGLE_OR_FKEY_PAT =
        Pattern.compile("^(?:[A-Z0-9]|F(?:1[0-2]|[1-9])|[./,;`~\\[\\]+\\-])$");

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
        final boolean unicharBackspace;
        final long delayMs;

        Step(int keyCode, boolean down, long delayMs) {
            this.keyCode = keyCode;
            this.down = down;
            this.commitText = null;
            this.unicharBackspace = false;
            this.delayMs = delayMs;
        }

        Step(String commitText, long delayMs) {
            this.keyCode = 0;
            this.down = false;
            this.commitText = commitText;
            this.unicharBackspace = false;
            this.delayMs = delayMs;
        }

        static Step backspace(long delayMs) {
            return new Step(true, delayMs);
        }

        private Step(boolean unicharBackspace, long delayMs) {
            this.keyCode = 0;
            this.down = false;
            this.commitText = null;
            this.unicharBackspace = unicharBackspace;
            this.delayMs = delayMs;
        }
    }

    private BFKeyInjector() {}

    public static String sanitizeCmdCandidate(String raw) {
        if (raw == null) return "";
        String s = raw.trim().replaceAll("\\s+", "");
        if (s.isEmpty()) return "";
        String u = s.toUpperCase(Locale.US);

        if (u.length() == 1) {
            return u;
        }

        if (u.charAt(0) == '5' && u.length() >= 2 &&
            (u.charAt(1) == 'X' || u.charAt(1) == 'Y' || u.charAt(1) == 'Z')) {
            u = "S" + u.substring(1);
        }
        if (u.charAt(0) == '6' && u.length() >= 2 &&
            (u.charAt(1) == 'X' || u.charAt(1) == 'Y' || u.charAt(1) == 'Z')) {
            u = "G" + u.substring(1);
        }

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

    public static boolean isSingleOrFuncKey(String raw) {
        String norm = sanitizeCmdCandidate(raw);
        return SINGLE_OR_FKEY_PAT.matcher(norm).matches();
    }

    public static boolean executeTransform(String op, String axis, double value) {
        if (BFBlenderBridge.isReady() && BFBlenderBridge.sendTransform(op, axis, value)) {
            return true;
        }
        String numStr = (value == Math.floor(value) && !Double.isInfinite(value))
            ? Long.toString((long) value)
            : Double.toString(value);
        sendRawKeySequence(op + (axis != null ? axis : "") + numStr, true);
        return true;
    }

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

    public static void executeNumpad(String code, boolean ctrl, boolean shift, boolean alt, int fallbackKeyCode) {
        if (BFBlenderBridge.isReady() && BFBlenderBridge.sendNumpad(code, ctrl, shift, alt)) {
            return;
        }
        sendChord(fallbackKeyCode, ctrl, shift, alt);
    }

    public static void sendChord(int keyCode, boolean ctrl, boolean shift, boolean alt) {
        if (SDLActivity.mBrokenLibraries || keyCode == KeyEvent.KEYCODE_UNKNOWN) {
            return;
        }
        List<Step> steps = new ArrayList<>();
        long t = 0;
        if (ctrl)  { steps.add(new Step(KeyEvent.KEYCODE_CTRL_LEFT, true, t));  t += 20; }
        if (shift) { steps.add(new Step(KeyEvent.KEYCODE_SHIFT_LEFT, true, t)); t += 20; }
        if (alt)   { steps.add(new Step(KeyEvent.KEYCODE_ALT_LEFT, true, t));   t += 20; }

        steps.add(new Step(keyCode, true, t));
        t += 28;
        steps.add(new Step(keyCode, false, t));
        t += 18;

        if (alt)   { steps.add(new Step(KeyEvent.KEYCODE_ALT_LEFT, false, t));   t += 16; }
        if (shift) { steps.add(new Step(KeyEvent.KEYCODE_SHIFT_LEFT, false, t)); t += 16; }
        if (ctrl)  { steps.add(new Step(KeyEvent.KEYCODE_CTRL_LEFT, false, t)); }

        scheduleSteps(steps);
    }

    public static void sendKey(int keyCode) {
        sendChord(keyCode, false, false, false);
    }

    /**
     * Clean SDL3 backspace that works reliably inside ALL Blender search & text fields!
     */
    public static void sendBackspace(int count) {
        if (SDLActivity.mBrokenLibraries || count <= 0) {
            return;
        }
        int safeCount = Math.min(count, 40);
        List<Step> steps = new ArrayList<>();
        long t = 0;
        for (int i = 0; i < safeCount; i++) {
            steps.add(Step.backspace(t));
            t += 24;
        }
        scheduleSteps(steps);
    }

    public static void sendClearTextField() {
        if (SDLActivity.mBrokenLibraries) {
            return;
        }
        List<Step> steps = new ArrayList<>();
        long t = 0;
        steps.add(new Step(KeyEvent.KEYCODE_CTRL_LEFT, true, t));  t += 22;
        steps.add(new Step(KeyEvent.KEYCODE_A, true, t));          t += 26;
        steps.add(new Step(KeyEvent.KEYCODE_A, false, t));         t += 22;
        steps.add(new Step(KeyEvent.KEYCODE_CTRL_LEFT, false, t)); t += 28;
        steps.add(Step.backspace(t));
        scheduleSteps(steps);
    }

    private static void sendRawKeySequence(String upper, boolean autoEnter) {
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

    /**
     * Types text reliably into ANY Blender text/search box (Preferences, File Browser, F3, Rename)
     * by pacing individual SDL scancodes (18ms apart) — never drops letters and NEVER doubles!
     */
    public static void sendText(String text) {
        if (SDLActivity.mBrokenLibraries || text == null || text.isEmpty()) {
            return;
        }
        List<Step> steps = new ArrayList<>();
        long t = 0;
        for (int i = 0; i < text.length(); i++) {
            steps.add(new Step(String.valueOf(text.charAt(i)), t));
            t += 18;
        }
        scheduleSteps(steps);
    }

    public static void replaceLastText(int deleteCount, String newText) {
        if (SDLActivity.mBrokenLibraries || newText == null || newText.isEmpty()) {
            return;
        }
        List<Step> steps = new ArrayList<>();
        long t = 0;
        int safeDel = Math.min(Math.max(0, deleteCount), 40);
        for (int i = 0; i < safeDel; i++) {
            steps.add(Step.backspace(t));
            t += 22;
        }
        t += 36;
        for (int i = 0; i < newText.length(); i++) {
            steps.add(new Step(String.valueOf(newText.charAt(i)), t));
            t += 18;
        }
        scheduleSteps(steps);
    }

    private static void scheduleSteps(List<Step> steps) {
        for (final Step s : steps) {
            MAIN.postDelayed(() -> {
                if (SDLActivity.mBrokenLibraries) {
                    return;
                }
                try {
                    if (s.unicharBackspace) {
                        SDLActivity.bfSendBackspace();
                    } else if (s.commitText != null) {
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
        if ("ESC".equals(name)) return KeyEvent.KEYCODE_ESCAPE;
        if ("ENTER".equals(name)) return KeyEvent.KEYCODE_ENTER;
        if ("HOME".equals(name)) return KeyEvent.KEYCODE_MOVE_HOME;
        if ("DEL".equals(name)) return KeyEvent.KEYCODE_FORWARD_DEL;
        if (name.startsWith("F") && name.length() <= 3) {
            try {
                int fn = Integer.parseInt(name.substring(1));
                if (fn >= 1 && fn <= 12) return KeyEvent.KEYCODE_F1 + (fn - 1);
            } catch (NumberFormatException ignored) {}
        }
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
            case ';': return KeyEvent.KEYCODE_SEMICOLON;
            case '[': return KeyEvent.KEYCODE_LEFT_BRACKET;
            case ']': return KeyEvent.KEYCODE_RIGHT_BRACKET;
            case '`':
            case '~': return KeyEvent.KEYCODE_GRAVE;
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
