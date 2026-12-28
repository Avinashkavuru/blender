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
import android.view.KeyEvent;

import java.util.ArrayList;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * V9 Reliable On-Demand Voice Command Engine for Blender Android.
 * Fixes the V8 "stuck on Listening..." bug by:
 *   1. Not forcing EXTRA_PREFER_OFFLINE=true (which hangs silently when offline pack is missing).
 *   2. Enabling EXTRA_PARTIAL_RESULTS=true so live spoken words appear immediately.
 *   3. Adding a 6.5s watchdog that commits partial speech or falls back to Android's native
 *      RecognizerIntent voice dialog if the background SpeechRecognizer service fails/hangs.
 */
public final class BFVoiceController {
    public static final int REQ_RECORD_AUDIO = 9401;
    public static final int REQ_VOICE_DIALOG = 9402;
    private static final String TAG = "BFVoice";
    private static final long READY_WATCHDOG_MS = 2500L;
    private static final long LISTEN_WATCHDOG_MS = 7000L;

    public interface Listener {
        void onVoiceStateChanged(boolean listening, String statusText);
        void onToggleKeyboardRequested(boolean open);
    }

    private final Activity activity;
    private final Listener listener;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private SpeechRecognizer recognizer;
    private TextToSpeech tts;
    private boolean ttsReady = false;
    private boolean speakEnabled = true;
    private boolean listening = false;
    private boolean readyReceived = false;
    private boolean pendingStartAfterPermission = false;
    private String lastPartialText = "";

    private static final Pattern NUMBER_PAT = Pattern.compile("(-?\\d+(?:\\.\\d+)?)");

    private final Runnable readyWatchdog = () -> {
        if (listening && !readyReceived) {
            Log.w(TAG, "Inline SpeechRecognizer never became ready — launching system voice dialog fallback");
            cancelInlineOnly();
            launchSystemVoiceDialog();
        }
    };

    private final Runnable listenWatchdog = () -> {
        if (!listening) return;
        String captured = lastPartialText != null ? lastPartialText.trim() : "";
        cancelInlineOnly();
        if (!captured.isEmpty()) {
            handleSpokenCommand(captured);
        } else {
            notifyState(false, "Voice timeout — tap MIC again");
        }
    };

    public BFVoiceController(Activity activity, Listener listener) {
        this.activity = activity;
        this.listener = listener;
        initTts();
    }

    private void initTts() {
        try {
            tts = new TextToSpeech(activity.getApplicationContext(), status -> {
                if (status == TextToSpeech.SUCCESS && tts != null) {
                    tts.setLanguage(Locale.US);
                    tts.setSpeechRate(1.15f);
                    ttsReady = true;
                }
            });
        } catch (Throwable t) {
            Log.w(TAG, "TTS init skipped", t);
        }
    }

    public boolean isSpeakEnabled() {
        return speakEnabled;
    }

    public void toggleSpeakEnabled() {
        speakEnabled = !speakEnabled;
        if (speakEnabled) {
            speak("Voice feedback on");
            notifyState(listening, "TTS On");
        } else {
            notifyState(listening, "TTS Muted");
        }
    }

    public boolean isListening() {
        return listening;
    }

    public void toggleListening() {
        if (listening) {
            String captured = lastPartialText != null ? lastPartialText.trim() : "";
            stopListening();
            if (!captured.isEmpty()) {
                handleSpokenCommand(captured);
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
        startListeningInternal();
    }

    public void onPermissionResult(int requestCode, boolean granted) {
        if (requestCode == REQ_RECORD_AUDIO && pendingStartAfterPermission) {
            pendingStartAfterPermission = false;
            if (granted) {
                startListeningInternal();
            } else {
                notifyState(false, "Mic permission denied");
            }
        }
    }

    public boolean onActivityResult(int requestCode, int resultCode, Intent data) {
        if (requestCode != REQ_VOICE_DIALOG) {
            return false;
        }
        listening = false;
        if (resultCode == Activity.RESULT_OK && data != null) {
            ArrayList<String> matches = data.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS);
            if (matches != null && !matches.isEmpty()) {
                handleSpokenCommand(matches.get(0));
                return true;
            }
        }
        notifyState(false, "Voice cancelled");
        return true;
    }

    private void startListeningInternal() {
        readyReceived = false;
        lastPartialText = "";
        handler.removeCallbacks(readyWatchdog);
        handler.removeCallbacks(listenWatchdog);

        try {
            if (!SpeechRecognizer.isRecognitionAvailable(activity)) {
                launchSystemVoiceDialog();
                return;
            }
            if (recognizer != null) {
                try { recognizer.destroy(); } catch (Throwable ignored) {}
                recognizer = null;
            }
            recognizer = SpeechRecognizer.createSpeechRecognizer(activity);
            recognizer.setRecognitionListener(new RecognitionListener() {
                @Override public void onReadyForSpeech(Bundle params) {
                    readyReceived = true;
                    handler.removeCallbacks(readyWatchdog);
                    listening = true;
                    notifyState(true, "Speak command...");
                }
                @Override public void onBeginningOfSpeech() {
                    readyReceived = true;
                    handler.removeCallbacks(readyWatchdog);
                    notifyState(true, "Hearing...");
                }
                @Override public void onRmsChanged(float rmsdB) {}
                @Override public void onBufferReceived(byte[] buffer) {}
                @Override public void onEndOfSpeech() {
                    notifyState(true, "Processing...");
                }
                @Override public void onError(int error) {
                    String partial = lastPartialText != null ? lastPartialText.trim() : "";
                    boolean wasReady = readyReceived;
                    cancelInlineOnly();
                    if (!partial.isEmpty()) {
                        handleSpokenCommand(partial);
                        return;
                    }
                    // If the inline service itself errored before hearing anything, fall back to Android voice popup
                    if (!wasReady || error == SpeechRecognizer.ERROR_CLIENT ||
                        error == SpeechRecognizer.ERROR_SERVER ||
                        error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY ||
                        error == SpeechRecognizer.ERROR_AUDIO) {
                        Log.w(TAG, "Inline speech error " + error + " -> trying system dialog");
                        launchSystemVoiceDialog();
                        return;
                    }
                    notifyState(false, "Voice: " + errorLabel(error));
                }
                @Override public void onResults(Bundle results) {
                    cancelInlineOnly();
                    ArrayList<String> matches = results != null
                        ? results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        : null;
                    if (matches != null && !matches.isEmpty()) {
                        handleSpokenCommand(matches.get(0));
                    } else if (!lastPartialText.isEmpty()) {
                        handleSpokenCommand(lastPartialText);
                    } else {
                        notifyState(false, "No speech heard");
                    }
                }
                @Override public void onPartialResults(Bundle partialResults) {
                    if (partialResults == null) return;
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
            intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-US");
            intent.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true);
            intent.putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3);
            intent.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1400L);
            intent.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 1200L);
            // NOTE: Do NOT force EXTRA_PREFER_OFFLINE=true — Android uses offline automatically when available
            // and seamlessly falls back instead of hanging silently!

            listening = true;
            notifyState(true, "Listening...");
            recognizer.startListening(intent);
            handler.postDelayed(readyWatchdog, READY_WATCHDOG_MS);
            handler.postDelayed(listenWatchdog, LISTEN_WATCHDOG_MS);
        } catch (Throwable t) {
            Log.e(TAG, "Inline speech start failed -> fallback dialog", t);
            cancelInlineOnly();
            launchSystemVoiceDialog();
        }
    }

    private void launchSystemVoiceDialog() {
        try {
            Intent intent = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
            intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
            intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-US");
            intent.putExtra(RecognizerIntent.EXTRA_PROMPT, "Say Blender command (e.g. Scale X 1.5, Loop Cut, Top View)");
            activity.startActivityForResult(intent, REQ_VOICE_DIALOG);
        } catch (Throwable t) {
            Log.e(TAG, "System voice dialog unavailable", t);
            notifyState(false, "Install/enable Google Speech Services");
        }
    }

    private void cancelInlineOnly() {
        listening = false;
        readyReceived = false;
        handler.removeCallbacks(readyWatchdog);
        handler.removeCallbacks(listenWatchdog);
        if (recognizer != null) {
            try { recognizer.cancel(); } catch (Throwable ignored) {}
        }
    }

    public void stopListening() {
        cancelInlineOnly();
        notifyState(false, "");
    }

    public void destroy() {
        cancelInlineOnly();
        if (recognizer != null) {
            try { recognizer.destroy(); } catch (Throwable ignored) {}
            recognizer = null;
        }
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

    private void notifyState(boolean isListening, String text) {
        if (listener != null) {
            listener.onVoiceStateChanged(isListening, text);
        }
    }

    /**
     * Shared local natural-command parser used by BOTH Voice MIC and CMD handwriting word-guard!
     * Returns true if a Blender command matched and fired.
     */
    public boolean tryExecuteNaturalCommand(String rawSpoken, boolean speakAck) {
        if (rawSpoken == null || rawSpoken.trim().isEmpty()) {
            return false;
        }
        String norm = normalizeSpokenText(rawSpoken);
        Log.i(TAG, "Command parse: '" + rawSpoken + "' -> '" + norm + "'");

        // 1. Keyboard open/close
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

        // 2. Transforms with optional axis & numeric value (Scale / Rotate / Move / Grab / Extrude)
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

        // 3. Undo / Redo / Save
        if (norm.contains("redo")) {
            BFKeyInjector.sendChord(KeyEvent.KEYCODE_Z, true, true, false);
            ack("Redo", speakAck);
            return true;
        }
        if (norm.contains("undo")) {
            BFKeyInjector.sendChord(KeyEvent.KEYCODE_Z, true, false, false);
            ack("Undo", speakAck);
            return true;
        }
        if (norm.contains("save")) {
            BFKeyInjector.sendChord(KeyEvent.KEYCODE_S, true, false, false);
            ack("Save", speakAck);
            return true;
        }

        // 4. Modeling & Editing Shortcuts
        if (norm.contains("loop cut") || norm.contains("loop")) {
            BFKeyInjector.sendChord(KeyEvent.KEYCODE_R, true, false, false);
            ack("Loop Cut", speakAck);
            return true;
        }
        if (norm.contains("bevel")) {
            BFKeyInjector.sendChord(KeyEvent.KEYCODE_B, true, false, false);
            ack("Bevel", speakAck);
            return true;
        }
        if (norm.contains("inset")) {
            BFKeyInjector.sendKey(KeyEvent.KEYCODE_I);
            ack("Inset", speakAck);
            return true;
        }
        if (norm.contains("knife")) {
            BFKeyInjector.sendKey(KeyEvent.KEYCODE_K);
            ack("Knife", speakAck);
            return true;
        }
        if (norm.contains("fill")) {
            BFKeyInjector.sendKey(KeyEvent.KEYCODE_F);
            ack("Fill Face", speakAck);
            return true;
        }
        if (norm.contains("merge")) {
            BFKeyInjector.sendKey(KeyEvent.KEYCODE_M);
            ack("Merge", speakAck);
            return true;
        }
        if (norm.contains("separate")) {
            BFKeyInjector.sendKey(KeyEvent.KEYCODE_P);
            ack("Separate", speakAck);
            return true;
        }
        if (norm.contains("duplicate") || norm.contains("copy")) {
            BFKeyInjector.sendChord(KeyEvent.KEYCODE_D, false, true, false);
            ack("Duplicate", speakAck);
            return true;
        }
        if (norm.contains("delete") || norm.contains("remove")) {
            BFKeyInjector.sendKey(KeyEvent.KEYCODE_X);
            ack("Delete", speakAck);
            return true;
        }
        if (norm.contains("add menu") || norm.equals("add") || norm.startsWith("add ")) {
            BFKeyInjector.sendChord(KeyEvent.KEYCODE_A, false, true, false);
            ack("Add Menu", speakAck);
            return true;
        }
        if (norm.contains("apply")) {
            BFKeyInjector.sendChord(KeyEvent.KEYCODE_A, true, false, false);
            ack("Apply Menu", speakAck);
            return true;
        }
        if (norm.contains("join")) {
            BFKeyInjector.sendChord(KeyEvent.KEYCODE_J, true, false, false);
            ack("Join", speakAck);
            return true;
        }
        if (norm.contains("unhide") || norm.contains("show all")) {
            BFKeyInjector.sendChord(KeyEvent.KEYCODE_H, false, false, true);
            ack("Unhide", speakAck);
            return true;
        }
        if (norm.equals("hide") || norm.contains("hide selected")) {
            BFKeyInjector.sendKey(KeyEvent.KEYCODE_H);
            ack("Hide", speakAck);
            return true;
        }
        if (norm.contains("x-ray") || norm.contains("xray") || norm.contains("x ray")) {
            BFKeyInjector.sendChord(KeyEvent.KEYCODE_Z, false, false, true);
            ack("X-Ray", speakAck);
            return true;
        }
        if (norm.contains("shading") || norm.contains("wireframe") || norm.contains("solid")) {
            BFKeyInjector.sendKey(KeyEvent.KEYCODE_Z);
            ack("Shading Pie", speakAck);
            return true;
        }
        if (norm.contains("snap")) {
            BFKeyInjector.sendChord(KeyEvent.KEYCODE_S, false, true, false);
            ack("Snap Menu", speakAck);
            return true;
        }

        // 5. Modes & Selection
        if (norm.contains("edit mode") || norm.contains("object mode") || norm.contains("toggle mode") || norm.equals("tab")) {
            BFKeyInjector.sendKey(KeyEvent.KEYCODE_TAB);
            ack("Toggle Mode", speakAck);
            return true;
        }
        if (norm.contains("vertex")) {
            BFKeyInjector.sendKey(KeyEvent.KEYCODE_1);
            ack("Vertex Mode", speakAck);
            return true;
        }
        if (norm.contains("edge")) {
            BFKeyInjector.sendKey(KeyEvent.KEYCODE_2);
            ack("Edge Mode", speakAck);
            return true;
        }
        if (norm.contains("face")) {
            BFKeyInjector.sendKey(KeyEvent.KEYCODE_3);
            ack("Face Mode", speakAck);
            return true;
        }
        if (norm.contains("deselect") || norm.contains("select none")) {
            BFKeyInjector.sendChord(KeyEvent.KEYCODE_A, false, false, true);
            ack("Deselect All", speakAck);
            return true;
        }
        if (norm.contains("select all")) {
            BFKeyInjector.sendKey(KeyEvent.KEYCODE_A);
            ack("Select All", speakAck);
            return true;
        }
        if (norm.contains("invert")) {
            BFKeyInjector.sendChord(KeyEvent.KEYCODE_I, true, false, false);
            ack("Invert Selection", speakAck);
            return true;
        }

        // 6. Camera & Numpad Views
        if (norm.contains("top")) {
            BFKeyInjector.sendKey(KeyEvent.KEYCODE_NUMPAD_7);
            ack("Top View", speakAck);
            return true;
        }
        if (norm.contains("front")) {
            BFKeyInjector.sendKey(KeyEvent.KEYCODE_NUMPAD_1);
            ack("Front View", speakAck);
            return true;
        }
        if (norm.contains("right") || norm.contains("side")) {
            BFKeyInjector.sendKey(KeyEvent.KEYCODE_NUMPAD_3);
            ack("Right View", speakAck);
            return true;
        }
        if (norm.contains("camera")) {
            BFKeyInjector.sendKey(KeyEvent.KEYCODE_NUMPAD_0);
            ack("Camera View", speakAck);
            return true;
        }
        if (norm.contains("focus") || norm.contains("aim") || norm.contains("frame")) {
            BFKeyInjector.sendKey(KeyEvent.KEYCODE_NUMPAD_DOT);
            ack("Focus Selected", speakAck);
            return true;
        }
        if (norm.contains("isolate") || norm.contains("local view")) {
            BFKeyInjector.sendKey(KeyEvent.KEYCODE_NUMPAD_DIVIDE);
            ack("Isolate", speakAck);
            return true;
        }
        if (norm.contains("ortho") || norm.contains("perspective")) {
            BFKeyInjector.sendKey(KeyEvent.KEYCODE_NUMPAD_5);
            ack("Toggle Ortho", speakAck);
            return true;
        }
        if (norm.contains("zoom in")) {
            BFKeyInjector.sendKey(KeyEvent.KEYCODE_NUMPAD_ADD);
            ack("Zoom In", speakAck);
            return true;
        }
        if (norm.contains("zoom out")) {
            BFKeyInjector.sendKey(KeyEvent.KEYCODE_NUMPAD_SUBTRACT);
            ack("Zoom Out", speakAck);
            return true;
        }

        // 7. System / UI / Confirm / Cancel
        if (norm.contains("search")) {
            BFKeyInjector.sendKey(KeyEvent.KEYCODE_F3);
            ack("Search", speakAck);
            return true;
        }
        if (norm.contains("sidebar")) {
            BFKeyInjector.sendKey(KeyEvent.KEYCODE_N);
            ack("Sidebar", speakAck);
            return true;
        }
        if (norm.contains("toolbar")) {
            BFKeyInjector.sendKey(KeyEvent.KEYCODE_T);
            ack("Toolbar", speakAck);
            return true;
        }
        if (norm.contains("confirm") || norm.equals("ok") || norm.equals("enter") || norm.equals("done")) {
            BFKeyInjector.sendKey(KeyEvent.KEYCODE_ENTER);
            ack("Confirm", speakAck);
            return true;
        }
        if (norm.contains("cancel") || norm.contains("escape")) {
            BFKeyInjector.sendKey(KeyEvent.KEYCODE_ESCAPE);
            ack("Cancel", speakAck);
            return true;
        }

        return false;
    }

    private void handleSpokenCommand(String rawSpoken) {
        if (!tryExecuteNaturalCommand(rawSpoken, true)) {
            notifyState(false, "Unknown: " + rawSpoken);
        }
    }

    private void runTransform(String key, String label, String norm, boolean speakAck) {
        String axis = "";
        if (norm.matches(".*\\b(x|ex|eggs)\\b.*")) axis = "X";
        else if (norm.matches(".*\\b(y|why)\\b.*")) axis = "Y";
        else if (norm.matches(".*\\b(z|zed|zee)\\b.*")) axis = "Z";

        String num = "";
        Matcher m = NUMBER_PAT.matcher(norm);
        if (m.find()) {
            num = m.group(1);
        }

        String seq = key + axis + num;
        boolean hasNum = !num.isEmpty();
        BFKeyInjector.sendCommandSequence(seq, false, false, false, hasNum);

        String spokenAck = label + (axis.isEmpty() ? "" : " " + axis) + (num.isEmpty() ? "" : " " + num);
        ack(spokenAck, speakAck);
    }

    private void ack(String msg, boolean speakAck) {
        notifyState(false, "✓ " + msg);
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
            case SpeechRecognizer.ERROR_SPEECH_TIMEOUT: return "Timeout";
            case SpeechRecognizer.ERROR_AUDIO: return "Audio error";
            case SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS: return "No mic permission";
            case SpeechRecognizer.ERROR_NETWORK:
            case SpeechRecognizer.ERROR_NETWORK_TIMEOUT: return "Network error";
            default: return "Error " + code;
        }
    }
}
