package org.blender.blender;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.speech.tts.TextToSpeech;
import android.util.Log;

import java.util.ArrayList;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * V13 Universal Voice Engine — ZERO fake subset!
 *   1. Spoken shortcuts ("Shift A", "Control R", "Control Tab", "Alt Z", "F3", "Numpad 7")
 *      -> directly dispatched to Blender's REAL active Keymaps!
 *   2. Exact numeric transforms ("Scale X 5", "Rotate Y 45", "Grab Z -2", "Extrude 0.5")
 *      -> exact Blender Python execution with tool sync & Undo!
 *   3. ANY OTHER spoken Blender command ("Spin", "Subdivide", "Shade Smooth", "Add Cube",
 *      "Bridge Edge Loops", "Origin to Geometry", "Smart UV Project", "Zoom In", etc.)
 *      -> sent directly to bf_native_bridge.py's dynamic ~2,000+ REAL Blender operator index!
 *   4. Continuous listening until STOP + auto-recovery from Error 11/5/8 + live bridge feedback!
 */
public final class BFVoiceController {
    public static final int REQ_RECORD_AUDIO = 9401;
    private static final String TAG = "BFVoice";
    private static final long LISTEN_WATCHDOG_MS = 10000L;

    public interface Listener {
        void onVoiceStateChanged(boolean active, String statusText);
        void onToggleKeyboardRequested(boolean open);
        boolean isTextDictationMode();
        void onDictatedText(String text);
    }

    private final Activity activity;
    private final Listener listener;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private SpeechRecognizer recognizer;
    private TextToSpeech tts;
    private boolean ttsReady = false;
    private boolean speakEnabled = false;
    private boolean continuousActive = false;
    private boolean sessionListening = false;
    private boolean pendingStartAfterPermission = false;
    private int consecutiveHardErrors = 0;
    private String lastPartialText = "";

    private static final Pattern AXIS_PAT =
        Pattern.compile("\\b(?:(x|ex|eggs)|(y|why)|(z|zed|zee))(?=[\\s\\d.+-]|$)");
    private static final Pattern NUMBER_PAT =
        Pattern.compile("(-?\\d+(?:\\.\\d+)?)");

    // Matches spoken keyboard shortcuts: "shift a", "control r", "ctrl shift z", "alt z", "control tab", "f3", "numpad 7"
    private static final Pattern SPOKEN_CHORD_PAT =
        Pattern.compile("^((?:(?:control|ctrl|shift|alt)\\s+)+)([a-z0-9]|tab|space|enter|escape|delete|home|f(?:1[0-2]|[1-9]))$");
    private static final Pattern SPOKEN_NUMPAD_PAT =
        Pattern.compile("^(?:(?:(control|ctrl)\\s+)?(?:numpad|num pad)\\s+([0-9]|dot|point|slash|plus|minus))$");

    private final Runnable listenWatchdog = this::onWatchdogTimeout;
    private final Runnable restartSessionTask = this::startSessionNow;
    private final Runnable pollBridgeStatusTask = this::pollBridgeStatus;

    public BFVoiceController(Activity activity, Listener listener) {
        this.activity = activity;
        this.listener = listener;
        initTts();
    }

    private void initTts() {
        try {
            tts = new TextToSpeech(activity.getApplicationContext(), status -> {
                if (status == TextToSpeech.SUCCESS && tts != null) {
                    int res = tts.setLanguage(Locale.getDefault());
                    if (res == TextToSpeech.LANG_MISSING_DATA || res == TextToSpeech.LANG_NOT_SUPPORTED) {
                        tts.setLanguage(Locale.US);
                    }
                    tts.setSpeechRate(1.2f);
                    ttsReady = true;
                }
            });
        } catch (Throwable t) {
            Log.w(TAG, "TTS init skipped", t);
        }
    }

    private void pollBridgeStatus() {
        String st = BFBlenderBridge.consumeStatus();
        if (st != null && !st.isEmpty()) {
            notifyState(continuousActive, st);
            if (st.startsWith("✓ ")) {
                speak(st.substring(2));
            }
        }
    }

    private void scheduleStatusPoll() {
        handler.removeCallbacks(pollBridgeStatusTask);
        handler.postDelayed(pollBridgeStatusTask, 140);
    }

    public boolean isSpeakEnabled() {
        return speakEnabled;
    }

    public void toggleSpeakEnabled() {
        speakEnabled = !speakEnabled;
        if (speakEnabled) {
            speak("Voice feedback on");
            notifyState(continuousActive, "TTS On");
        } else {
            notifyState(continuousActive, "TTS Off");
        }
    }

    public boolean isListening() {
        return continuousActive;
    }

    public void toggleListening() {
        if (continuousActive) {
            String captured = lastPartialText != null ? lastPartialText.trim() : "";
            stopListening();
            if (!captured.isEmpty()) {
                handleSpokenResult(captured);
            }
            return;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M &&
            activity.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            pendingStartAfterPermission = true;
            activity.requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_RECORD_AUDIO);
            notifyState(false, "Allow Mic permission...");
            return;
        }
        continuousActive = true;
        consecutiveHardErrors = 0;
        notifyState(true, "MIC ON — Speak...");
        scheduleRestart(120);
    }

    public void onPermissionResult(int requestCode, boolean granted) {
        if (requestCode == REQ_RECORD_AUDIO && pendingStartAfterPermission) {
            pendingStartAfterPermission = false;
            if (granted) {
                continuousActive = true;
                consecutiveHardErrors = 0;
                notifyState(true, "MIC ON — Speak...");
                scheduleRestart(120);
            } else {
                notifyState(false, "Mic permission denied");
            }
        }
    }

    public boolean onActivityResult(int requestCode, int resultCode, Intent data) {
        return false;
    }

    private void scheduleRestart(long delayMs) {
        handler.removeCallbacks(restartSessionTask);
        if (!continuousActive) return;
        handler.postDelayed(restartSessionTask, delayMs);
    }

    private void onWatchdogTimeout() {
        if (!sessionListening) return;
        String captured = lastPartialText != null ? lastPartialText.trim() : "";
        teardownRecognizer();
        if (!captured.isEmpty()) {
            handleSpokenResult(captured);
        }
        if (continuousActive) {
            scheduleRestart(450);
        }
    }

    private void teardownRecognizer() {
        sessionListening = false;
        handler.removeCallbacks(listenWatchdog);
        if (recognizer != null) {
            try { recognizer.cancel(); } catch (Throwable ignored) {}
            try { recognizer.destroy(); } catch (Throwable ignored) {}
            recognizer = null;
        }
    }

    private void startSessionNow() {
        if (!continuousActive) return;
        lastPartialText = "";
        teardownRecognizer();

        try {
            if (!SpeechRecognizer.isRecognitionAvailable(activity)) {
                continuousActive = false;
                notifyState(false, "Enable Google Speech in Settings");
                return;
            }
            recognizer = SpeechRecognizer.createSpeechRecognizer(activity);
            recognizer.setRecognitionListener(new RecognitionListener() {
                @Override public void onReadyForSpeech(Bundle params) {
                    if (!continuousActive) return;
                    sessionListening = true;
                    consecutiveHardErrors = 0;
                    notifyState(true, "Listening...");
                }
                @Override public void onBeginningOfSpeech() {
                    if (!continuousActive) return;
                    notifyState(true, "Hearing...");
                }
                @Override public void onRmsChanged(float rmsdB) {}
                @Override public void onBufferReceived(byte[] buffer) {}
                @Override public void onEndOfSpeech() {}
                @Override public void onError(int error) {
                    String partial = lastPartialText != null ? lastPartialText.trim() : "";
                    teardownRecognizer();
                    if (!partial.isEmpty()) {
                        handleSpokenResult(partial);
                    }
                    if (!continuousActive) return;

                    if (error == SpeechRecognizer.ERROR_NO_MATCH ||
                        error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT) {
                        consecutiveHardErrors = 0;
                        scheduleRestart(350);
                        return;
                    }

                    consecutiveHardErrors++;
                    if (consecutiveHardErrors <= 5 &&
                        (error == 11 || error == SpeechRecognizer.ERROR_CLIENT ||
                         error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY ||
                         error == SpeechRecognizer.ERROR_SERVER)) {
                        Log.w(TAG, "Recovering from SpeechRecognizer error " + error + " (try " + consecutiveHardErrors + ")");
                        notifyState(true, "Reconnecting mic...");
                        scheduleRestart(550);
                        return;
                    }

                    continuousActive = false;
                    notifyState(false, errorLabel(error));
                }
                @Override public void onResults(Bundle results) {
                    teardownRecognizer();
                    ArrayList<String> matches = results != null
                        ? results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        : null;
                    String spoken = (matches != null && !matches.isEmpty())
                        ? matches.get(0)
                        : lastPartialText;
                    if (spoken != null && !spoken.trim().isEmpty()) {
                        handleSpokenResult(spoken.trim());
                    }
                    if (continuousActive) {
                        scheduleRestart(speakEnabled ? 1100 : 420);
                    }
                }
                @Override public void onPartialResults(Bundle partialResults) {
                    if (!continuousActive || partialResults == null) return;
                    ArrayList<String> partial = partialResults.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                    if (partial != null && !partial.isEmpty()) {
                        String text = partial.get(0);
                        if (text != null && !text.trim().isEmpty()) {
                            lastPartialText = text.trim();
                            notifyState(true, "Heard: " + lastPartialText);
                        }
                    }
                }
                @Override public void onEvent(int eventType, Bundle params) {}
            });

            Intent intent = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
            intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
            intent.putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, activity.getPackageName());
            intent.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true);
            intent.putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3);
            intent.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1500L);
            intent.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 1200L);

            sessionListening = true;
            recognizer.startListening(intent);
            handler.postDelayed(listenWatchdog, LISTEN_WATCHDOG_MS);
        } catch (Throwable t) {
            Log.e(TAG, "Speech start failed", t);
            teardownRecognizer();
            continuousActive = false;
            notifyState(false, "Mic error — tap MIC");
        }
    }

    public void stopListening() {
        continuousActive = false;
        handler.removeCallbacks(restartSessionTask);
        teardownRecognizer();
        notifyState(false, "MIC stopped");
    }

    public void destroy() {
        continuousActive = false;
        handler.removeCallbacks(restartSessionTask);
        handler.removeCallbacks(pollBridgeStatusTask);
        teardownRecognizer();
        if (tts != null) {
            try { tts.stop(); tts.shutdown(); } catch (Throwable ignored) {}
            tts = null;
        }
    }

    private void speak(String msg) {
        if (!speakEnabled || !ttsReady || tts == null || msg == null || msg.isEmpty()) {
            return;
        }
        try {
            tts.speak(msg, TextToSpeech.QUEUE_FLUSH, null, "bf_voice_ack");
        } catch (Throwable ignored) {
        }
    }

    private void notifyState(boolean active, String text) {
        if (listener != null) {
            listener.onVoiceStateChanged(active, text);
        }
    }

    private void handleSpokenResult(String rawSpoken) {
        if (rawSpoken == null || rawSpoken.trim().isEmpty()) return;
        String lower = rawSpoken.toLowerCase(Locale.US).trim();
        if (lower.equals("stop mic") || lower.equals("stop listening") || lower.equals("mic off")) {
            stopListening();
            return;
        }
        if (listener != null && listener.isTextDictationMode()) {
            listener.onDictatedText(rawSpoken.trim());
            notifyState(continuousActive, "✓ " + rawSpoken.trim());
            return;
        }
        executePotentiallyChainedCommand(rawSpoken, true);
    }

    /**
     * Supports natural multi-step voice commands like:
     *   "Duplicate and rotate Y 90", "Duplicate scale X 5", "Shift D and move Z 2".
     */
    private void executePotentiallyChainedCommand(String rawSpoken, boolean speakAck) {
        String norm = normalizeSpokenText(rawSpoken);
        // Case 1: explicit " and " / " then " separator
        String[] parts = norm.split("\\s+(?:and|then)\\s+");
        if (parts.length == 2 && !parts[0].trim().isEmpty() && !parts[1].trim().isEmpty()) {
            tryExecuteUniversalCommand(parts[0].trim(), false);
            final String second = parts[1].trim();
            handler.postDelayed(() -> tryExecuteUniversalCommand(second, speakAck), 260);
            return;
        }
        // Case 2: implicit "duplicate <transform>" or "shift d <transform>"
        if (norm.startsWith("duplicate ") && norm.length() > 10) {
            final String rest = norm.substring("duplicate ".length()).trim();
            if (rest.startsWith("scale") || rest.startsWith("rotate") || rest.startsWith("move") || rest.startsWith("grab")) {
                tryExecuteUniversalCommand("duplicate", false);
                handler.postDelayed(() -> tryExecuteUniversalCommand(rest, speakAck), 260);
                return;
            }
        }
        if (norm.startsWith("shift d ") && norm.length() > 8) {
            final String rest = norm.substring("shift d ".length()).trim();
            if (rest.startsWith("scale") || rest.startsWith("rotate") || rest.startsWith("move") || rest.startsWith("grab")) {
                tryExecuteUniversalCommand("duplicate", false);
                handler.postDelayed(() -> tryExecuteUniversalCommand(rest, speakAck), 260);
                return;
            }
        }
        tryExecuteUniversalCommand(rawSpoken, speakAck);
    }

    /**
     * Universal Command Executor shared by Voice & Handwriting:
     *   1. Keyboard toggle
     *   2. Spoken Keymap Chords ("Shift A", "Control R", "Control Tab", "Alt Z", "Numpad 7")
     *   3. Exact Numeric Transforms ("Scale X 5", "Rotate Y 45", "Grab Z -2", "Extrude 0.5")
     *   4. Dynamic Real Blender Operator Search across ALL ~2,000+ bpy.ops operators!
     */
    public boolean tryExecuteUniversalCommand(String rawSpoken, boolean speakAck) {
        if (rawSpoken == null || rawSpoken.trim().isEmpty()) {
            return false;
        }
        String norm = normalizeSpokenText(rawSpoken);
        Log.i(TAG, "Universal command: '" + rawSpoken + "' -> '" + norm + "'");

        // 1. Overlay keyboard open/close
        if (norm.contains("open keyboard") || norm.contains("show keyboard")) {
            if (listener != null) listener.onToggleKeyboardRequested(true);
            ack("Keyboard opened", speakAck);
            return true;
        }
        if (norm.contains("close keyboard") || norm.contains("hide keyboard")) {
            if (listener != null) listener.onToggleKeyboardRequested(false);
            ack("Keyboard hidden", speakAck);
            return true;
        }

        // 2. Spoken Keymap Chords ("shift a", "control r", "ctrl shift z", "alt z", "control tab")
        Matcher cm = SPOKEN_CHORD_PAT.matcher(norm);
        if (cm.matches()) {
            String mods = cm.group(1);
            String key = cm.group(2).toUpperCase(Locale.US);
            if ("DELETE".equals(key)) key = "DEL";
            if ("ESCAPE".equals(key)) key = "ESC";
            boolean ctrl = mods.contains("control") || mods.contains("ctrl");
            boolean shift = mods.contains("shift");
            boolean alt = mods.contains("alt");
            BFBlenderBridge.clearStatus();
            String lbl = BFKeyInjector.executeShortcut(key, ctrl, shift, alt);
            if (!lbl.isEmpty()) {
                ack(lbl, speakAck);
                scheduleStatusPoll();
                return true;
            }
        }

        // 3. Spoken Numpad ("numpad 7", "control numpad 1", "numpad dot")
        Matcher nm = SPOKEN_NUMPAD_PAT.matcher(norm);
        if (nm.matches()) {
            boolean ctrl = nm.group(1) != null;
            String code = nm.group(2);
            if ("dot".equals(code) || "point".equals(code)) code = ".";
            else if ("slash".equals(code)) code = "/";
            else if ("plus".equals(code)) code = "+";
            else if ("minus".equals(code)) code = "-";
            BFBlenderBridge.clearStatus();
            BFKeyInjector.executeNumpad(code, ctrl, false, false, 0);
            ack((ctrl ? "Ctrl+" : "") + "Numpad " + code, speakAck);
            scheduleStatusPoll();
            return true;
        }

        // 4. Exact Numeric Transforms (Scale / Rotate / Move / Grab / Extrude)
        if (startsOrContainsWord(norm, "scale") || startsOrContainsWord(norm, "resize")) {
            runTransform("S", "Scale", norm, speakAck);
            return true;
        }
        if (startsOrContainsWord(norm, "rotate") || startsOrContainsWord(norm, "turn")) {
            runTransform("R", "Rotate", norm, speakAck);
            return true;
        }
        if (startsOrContainsWord(norm, "move") || startsOrContainsWord(norm, "grab")) {
            runTransform("G", "Move", norm, speakAck);
            return true;
        }
        if (startsOrContainsWord(norm, "extrude")) {
            runTransform("E", "Extrude", norm, speakAck);
            return true;
        }

        // 5. Direct single-word key commands ("tab", "escape", "cancel", "confirm", "enter", "f3", "f2")
        if (norm.equals("tab")) {
            BFKeyInjector.executeShortcut("TAB", false, false, false);
            ack("Tab", speakAck);
            return true;
        }
        if (norm.equals("confirm") || norm.equals("enter") || norm.equals("ok") || norm.equals("done")) {
            BFKeyInjector.sendKey(android.view.KeyEvent.KEYCODE_ENTER);
            ack("Confirm", speakAck);
            return true;
        }
        if (norm.equals("cancel") || norm.equals("escape")) {
            BFKeyInjector.sendKey(android.view.KeyEvent.KEYCODE_ESCAPE);
            ack("Cancel", speakAck);
            return true;
        }
        if (norm.matches("^f(?:1[0-2]|[1-9])$")) {
            BFKeyInjector.executeShortcut(norm.toUpperCase(Locale.US), false, false, false);
            ack(norm.toUpperCase(Locale.US), speakAck);
            return true;
        }

        // 6. Universal REAL Blender ~2,000+ Operator Index in bf_native_bridge.py!
        if (BFBlenderBridge.isReady()) {
            BFBlenderBridge.clearStatus();
            BFBlenderBridge.sendNaturalCommand(norm);
            notifyState(continuousActive, "→ " + rawSpoken);
            scheduleStatusPoll();
            return true;
        }

        notifyState(continuousActive, "Bridge loading: " + rawSpoken);
        return false;
    }

    private void runTransform(String key, String label, String norm, boolean speakAck) {
        String axis = "";
        Matcher am = AXIS_PAT.matcher(norm);
        if (am.find()) {
            if (am.group(1) != null) axis = "X";
            else if (am.group(2) != null) axis = "Y";
            else if (am.group(3) != null) axis = "Z";
        }

        String numStr = "";
        Matcher nm = NUMBER_PAT.matcher(norm);
        if (nm.find()) {
            numStr = nm.group(1);
        }

        if (!numStr.isEmpty()) {
            try {
                double val = Double.parseDouble(numStr);
                BFKeyInjector.executeTransform(key, axis, val);
                String ackMsg = label + (axis.isEmpty() ? "" : " " + axis) + " " + numStr;
                ack(ackMsg, speakAck);
                return;
            } catch (NumberFormatException ignored) {
            }
        }

        BFKeyInjector.executeShortcut(key, false, false, false);
        ack(label + " Tool", speakAck);
    }

    private void ack(String msg, boolean speakAck) {
        notifyState(continuousActive, "✓ " + msg);
        if (speakAck) {
            speak(msg);
        }
    }

    private static boolean startsOrContainsWord(String text, String word) {
        return text.equals(word) || text.startsWith(word + " ") || text.contains(" " + word + " ") || text.endsWith(" " + word);
    }

    private static String normalizeSpokenText(String s) {
        String t = s.toLowerCase(Locale.US).trim();
        t = t.replace("minus ", "-").replace("negative ", "-");
        t = t.replace(" point ", ".").replace(" dot ", ".");
        t = t.replaceAll("\\bzero\\b", "0")
             .replaceAll("\\bone\\b", "1")
             .replaceAll("\\btwo\\b", "2")
             .replaceAll("\\bthree\\b", "3")
             .replaceAll("\\bfour\\b", "4")
             .replaceAll("\\bfive\\b", "5")
             .replaceAll("\\bsix\\b", "6")
             .replaceAll("\\bseven\\b", "7")
             .replaceAll("\\beight\\b", "8")
             .replaceAll("\\bnine\\b", "9")
             .replaceAll("\\bten\\b", "10")
             .replaceAll("\\bhalf\\b", "0.5")
             .replaceAll("\\bdouble\\b", "2");
        t = t.replaceAll("(\\d)\\s*\\.\\s*(\\d)", "$1.$2");
        t = t.replaceAll("-\\s+(\\d)", "-$1");
        return t;
    }

    private static String errorLabel(int code) {
        switch (code) {
            case SpeechRecognizer.ERROR_NO_MATCH: return "No match";
            case SpeechRecognizer.ERROR_SPEECH_TIMEOUT: return "No speech";
            case SpeechRecognizer.ERROR_AUDIO: return "Mic busy (recorder/call)";
            case SpeechRecognizer.ERROR_RECOGNIZER_BUSY: return "Mic busy — tap MIC";
            case SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS: return "Allow Mic permission";
            case SpeechRecognizer.ERROR_NETWORK:
            case SpeechRecognizer.ERROR_NETWORK_TIMEOUT: return "Need internet/offline voice";
            case 11: return "Voice service disconnected";
            case 12:
            case 13: return "Enable English Voice in Settings";
            default: return "Mic error " + code;
        }
    }
}
