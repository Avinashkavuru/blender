package org.blender.blender;

import android.os.Handler;
import android.os.Looper;
import android.view.KeyEvent;

import org.libsdl.app.SDLActivity;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * V11 Thread-safe SDL3 keyboard, shortcut, backspace & text injector for Blender Android.
 * Key V11 fixes:
 *   - Generous frame-safe timing for modal transforms: 150ms after G/R/S/E operator key,
 *     100ms after X/Y/Z axis key, 85ms between digits, 150ms before auto-Enter.
 *     Fixes SZ5 / SX1.5 / RX9 dropping axis or digits or staying stuck in modal!
 *   - Smart CMD guard prevents English sentences from firing 'C' (Circle Select).
 *   - Space, Backspace, Enter, ClearField, and ReplaceLastText helpers for Gboard-like flow.
 */
public final class BFKeyInjector {
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    // Valid multi-character Blender transform / axis / number sequences in CMD mode
    private static final Pattern VALID_TRANSFORM_SEQ =
        Pattern.compile("^(?:[GRSE][XYZ]{0,2}[-+]?(?:\\d+(?:\\.\\d*)?|\\.\\d+)?|[XYZ]{1,2}[-+]?(?:\\d+(?:\\.\\d*)?|\\.\\d+)?|[-+]?(?:\\d+(?:\\.\\d*)?|\\.\\d+))$");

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
        t += 32;
        steps.add(new Step(keyCode, false, t));
        t += 22;

        if (alt)   { steps.add(new Step(KeyEvent.KEYCODE_ALT_LEFT, false, t));   t += 18; }
        if (shift) { steps.add(new Step(KeyEvent.KEYCODE_SHIFT_LEFT, false, t)); t += 18; }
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
            t += 20;
            steps.add(new Step(KeyEvent.KEYCODE_DEL, false, t));
            t += 22;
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
        steps.add(new Step(KeyEvent.KEYCODE_A, true, t));          t += 28;
        steps.add(new Step(KeyEvent.KEYCODE_A, false, t));         t += 22;
        steps.add(new Step(KeyEvent.KEYCODE_CTRL_LEFT, false, t)); t += 30;
        steps.add(new Step(KeyEvent.KEYCODE_DEL, true, t));        t += 28;
        steps.add(new Step(KeyEvent.KEYCODE_DEL, false, t));
        scheduleSteps(steps);
    }

    public static boolean isValidShortcutSequence(String raw) {
        if (raw == null) return false;
        String cleaned = normalizeSequence(raw);
        if (cleaned.isEmpty()) return false;
        if (cleaned.length() == 1) {
            return charToKeyCode(cleaned.charAt(0)) != KeyEvent.KEYCODE_UNKNOWN;
        }
        return VALID_TRANSFORM_SEQ.matcher(cleaned).matches();
    }

    public static boolean isTransformStartWithoutNumber(String raw) {
        if (raw == null) return false;
        String c = normalizeSequence(raw);
        if (c.isEmpty()) return false;
        char first = c.charAt(0);
        if (first != 'G' && first != 'R' && first != 'S' && first != 'E') {
            return false;
        }
        for (int i = 0; i < c.length(); i++) {
            if (c.charAt(i) >= '0' && c.charAt(i) <= '9') {
                return false;
            }
        }
        return true;
    }

    private static String normalizeSequence(String raw) {
        String cleaned = raw.trim().replaceAll("\\s+", "").toUpperCase(Locale.US);
        // Common handwriting fixes: "5X1.5" -> "SX1.5", "5Z5" -> "SZ5", "S25" -> keep if digit
        if (cleaned.length() >= 2 && cleaned.charAt(0) == '5' &&
            (cleaned.charAt(1) == 'X' || cleaned.charAt(1) == 'Y' || cleaned.charAt(1) == 'Z')) {
            cleaned = "S" + cleaned.substring(1);
        }
        return cleaned;
    }

    /**
     * Sends a validated shortcut or transform sequence (e.g. "G", "Ctrl+R", "SX1.5", "SZ5", "RX9").
     * Uses frame-safe spacing so Blender's SDL3 modal operator never drops axis/digits/Enter.
     */
    public static String sendCommandSequence(String raw, boolean ctrl, boolean shift, boolean alt, boolean autoEnter) {
        if (SDLActivity.mBrokenLibraries || raw == null) {
            return "";
        }
        String upper = normalizeSequence(raw);
        if (upper.isEmpty()) {
            return "";
        }

        // Single character with optional modifiers (e.g. G, S, R, E, X, Ctrl+R, Shift+A, Alt+Z)
        if (upper.length() == 1) {
            int kc = charToKeyCode(upper.charAt(0));
            if (kc != KeyEvent.KEYCODE_UNKNOWN) {
                sendChord(kc, ctrl, shift, alt);
                return formatChordLabel(upper, ctrl, shift, alt);
            }
            return "";
        }

        // Multi-character sequence (e.g. SX1.5, SZ5, RX9, GZ-2, GX)
        List<Step> steps = new ArrayList<>();
        long t = 0;
        boolean endsWithDigit = false;
        StringBuilder sent = new StringBuilder();

        for (int i = 0; i < upper.length(); i++) {
            char c = upper.charAt(i);
            endsWithDigit = (c >= '0' && c <= '9');
            int kc = charToKeyCode(c);
            if (kc == KeyEvent.KEYCODE_UNKNOWN) {
                continue;
            }
            if (i == 0 && (ctrl || shift || alt)) {
                if (ctrl)  { steps.add(new Step(KeyEvent.KEYCODE_CTRL_LEFT, true, t));  t += 20; }
                if (shift) { steps.add(new Step(KeyEvent.KEYCODE_SHIFT_LEFT, true, t)); t += 20; }
                if (alt)   { steps.add(new Step(KeyEvent.KEYCODE_ALT_LEFT, true, t));   t += 20; }
                steps.add(new Step(kc, true, t));  t += 30;
                steps.add(new Step(kc, false, t)); t += 22;
                if (alt)   { steps.add(new Step(KeyEvent.KEYCODE_ALT_LEFT, false, t));   t += 16; }
                if (shift) { steps.add(new Step(KeyEvent.KEYCODE_SHIFT_LEFT, false, t)); t += 16; }
                if (ctrl)  { steps.add(new Step(KeyEvent.KEYCODE_CTRL_LEFT, false, t));  t += 120; }
            } else {
                steps.add(new Step(kc, true, t));
                t += 30;
                steps.add(new Step(kc, false, t));
                // Frame-safe pause so Blender enters modal / locks axis before next key arrives!
                if (i == 0 && (c == 'G' || c == 'R' || c == 'S' || c == 'E')) {
                    t += 150;
                } else if (c == 'X' || c == 'Y' || c == 'Z') {
                    t += 100;
                } else {
                    t += 85;
                }
            }
            sent.append(c);
        }

        if (autoEnter && endsWithDigit && !steps.isEmpty()) {
            t += 140;
            steps.add(new Step(KeyEvent.KEYCODE_ENTER, true, t));
            t += 35;
            steps.add(new Step(KeyEvent.KEYCODE_ENTER, false, t));
        }

        if (!steps.isEmpty()) {
            scheduleSteps(steps);
        }
        return sent.toString();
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
        t += 28;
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

    public static int charToKeyCode(char c) {
        if (c >= 'A' && c <= 'Z') {
            return KeyEvent.KEYCODE_A + (c - 'A');
        }
        if (c >= 'a' && c <= 'z') {
            return KeyEvent.KEYCODE_A + (c - 'a');
        }
        if (c >= '0' && c <= '9') {
            return KeyEvent.KEYCODE_0 + (c - '0');
        }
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
