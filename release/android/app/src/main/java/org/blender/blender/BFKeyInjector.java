package org.blender.blender;

import android.os.Handler;
import android.os.Looper;
import android.view.KeyEvent;

import org.libsdl.app.SDLActivity;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Clean, thread-safe SDL3 keyboard & shortcut injector for Blender Android.
 * Spaces key down/up events by ~24ms so Blender's SDL event pump always
 * receives modifiers, shortcuts, and modal numeric values in exact order.
 */
public final class BFKeyInjector {
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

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
        if (ctrl)  { steps.add(new Step(KeyEvent.KEYCODE_CTRL_LEFT, true, t));  t += 18; }
        if (shift) { steps.add(new Step(KeyEvent.KEYCODE_SHIFT_LEFT, true, t)); t += 18; }
        if (alt)   { steps.add(new Step(KeyEvent.KEYCODE_ALT_LEFT, true, t));   t += 18; }

        steps.add(new Step(keyCode, true, t));
        t += 26;
        steps.add(new Step(keyCode, false, t));
        t += 18;

        if (alt)   { steps.add(new Step(KeyEvent.KEYCODE_ALT_LEFT, false, t));   t += 14; }
        if (shift) { steps.add(new Step(KeyEvent.KEYCODE_SHIFT_LEFT, false, t)); t += 14; }
        if (ctrl)  { steps.add(new Step(KeyEvent.KEYCODE_CTRL_LEFT, false, t)); }

        scheduleSteps(steps);
    }

    public static void sendKey(int keyCode) {
        sendChord(keyCode, false, false, false);
    }

    /**
     * Sends a sequence of key taps (e.g. "SX1.5" -> S, X, 1, ., 5; optional Enter).
     * Supports modifiers applied to the FIRST key when sending a single-letter shortcut.
     */
    public static String sendCommandSequence(String raw, boolean ctrl, boolean shift, boolean alt, boolean autoEnter) {
        if (SDLActivity.mBrokenLibraries || raw == null) {
            return "";
        }
        String cleaned = raw.trim().replaceAll("\\s+", "");
        if (cleaned.isEmpty()) {
            return "";
        }
        String upper = cleaned.toUpperCase(Locale.US);

        // Normalize common handwriting ambiguities for Blender shortcuts
        // e.g. "5X1.5" -> "SX1.5", "0" alone stays 0
        if (upper.length() >= 2 && upper.charAt(0) == '5' &&
            (upper.charAt(1) == 'X' || upper.charAt(1) == 'Y' || upper.charAt(1) == 'Z')) {
            upper = "S" + upper.substring(1);
        }

        // Single-character with modifiers (e.g. Ctrl+R, Shift+A, Alt+Z, G, S, R, E)
        if (upper.length() == 1) {
            int kc = charToKeyCode(upper.charAt(0));
            if (kc != KeyEvent.KEYCODE_UNKNOWN) {
                sendChord(kc, ctrl, shift, alt);
                return formatChordLabel(upper, ctrl, shift, alt);
            }
            return "";
        }

        // Multi-character shortcut sequence (e.g. SX1.5, RZ45, GZ-2, XX, YY, ZZ)
        List<Step> steps = new ArrayList<>();
        long t = 0;
        boolean hasDigit = false;
        StringBuilder sent = new StringBuilder();

        for (int i = 0; i < upper.length(); i++) {
            char c = upper.charAt(i);
            if (c >= '0' && c <= '9') {
                hasDigit = true;
            }
            int kc = charToKeyCode(c);
            if (kc == KeyEvent.KEYCODE_UNKNOWN) {
                continue;
            }
            if (i == 0 && (ctrl || shift || alt)) {
                if (ctrl)  { steps.add(new Step(KeyEvent.KEYCODE_CTRL_LEFT, true, t));  t += 16; }
                if (shift) { steps.add(new Step(KeyEvent.KEYCODE_SHIFT_LEFT, true, t)); t += 16; }
                if (alt)   { steps.add(new Step(KeyEvent.KEYCODE_ALT_LEFT, true, t));   t += 16; }
                steps.add(new Step(kc, true, t));  t += 26;
                steps.add(new Step(kc, false, t)); t += 18;
                if (alt)   { steps.add(new Step(KeyEvent.KEYCODE_ALT_LEFT, false, t));   t += 14; }
                if (shift) { steps.add(new Step(KeyEvent.KEYCODE_SHIFT_LEFT, false, t)); t += 14; }
                if (ctrl)  { steps.add(new Step(KeyEvent.KEYCODE_CTRL_LEFT, false, t));  t += 24; }
            } else {
                steps.add(new Step(kc, true, t));
                t += 24;
                steps.add(new Step(kc, false, t));
                t += 36;
            }
            sent.append(c);
        }

        if (autoEnter && hasDigit && !steps.isEmpty()) {
            t += 20;
            steps.add(new Step(KeyEvent.KEYCODE_ENTER, true, t));
            t += 24;
            steps.add(new Step(KeyEvent.KEYCODE_ENTER, false, t));
        }

        if (!steps.isEmpty()) {
            scheduleSteps(steps);
        }
        return sent.toString();
    }

    /**
     * Commits text into Blender's focused text input box (e.g. F3 search or object rename).
     */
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
