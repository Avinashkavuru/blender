package org.blender.blender;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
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
 * Low-power, on-demand offline voice command engine for Blender Android.
 * Only activates the microphone when the user taps MIC (zero background heat).
 */
public final class BFVoiceController {
    public static final int REQ_RECORD_AUDIO = 9401;
    private static final String TAG = "BFVoice";

    public interface Listener {
        void onVoiceStateChanged(boolean listening, String statusText);
        void onToggleKeyboardRequested(boolean open);
    }

    private final Activity activity;
    private final Listener listener;
    private SpeechRecognizer recognizer;
    private TextToSpeech tts;
    private boolean ttsReady = false;
    private boolean speakEnabled = true;
    private boolean listening = false;
    private boolean pendingStartAfterPermission = false;

    private static final Pattern NUMBER_PAT = Pattern.compile("(-?\\d+(?:\\.\\d+)?)");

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
        }
    }

    public boolean isListening() {
        return listening;
    }

    public void toggleListening() {
        if (listening) {
            stopListening();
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

    private void startListeningInternal() {
        try {
            if (!SpeechRecognizer.isRecognitionAvailable(activity)) {
                notifyState(false, "Speech service unavailable");
                return;
            }
            if (recognizer != null) {
                try { recognizer.destroy(); } catch (Throwable ignored) {}
                recognizer = null;
            }
            recognizer = SpeechRecognizer.createSpeechRecognizer(activity);
            recognizer.setRecognitionListener(new RecognitionListener() {
                @Override public void onReadyForSpeech(Bundle params) {
                    listening = true;
                    notifyState(true, "Listening...");
                }
                @Override public void onBeginningOfSpeech() {}
                @Override public void onRmsChanged(float rmsdB) {}
                @Override public void onBufferReceived(byte[] buffer) {}
                @Override public void onEndOfSpeech() {
                    listening = false;
                    notifyState(false, "Processing...");
                }
                @Override public void onError(int error) {
                    listening = false;
                    notifyState(false, "Voice: " + errorLabel(error));
                }
                @Override public void onResults(Bundle results) {
                    listening = false;
                    ArrayList<String> matches = results != null
                        ? results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        : null;
                    if (matches != null && !matches.isEmpty()) {
                        handleSpokenCommand(matches.get(0));
                    } else {
                        notifyState(false, "No speech heard");
                    }
                }
                @Override public void onPartialResults(Bundle partialResults) {}
                @Override public void onEvent(int eventType, Bundle params) {}
            });

            Intent intent = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
            intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
            intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-US");
            intent.putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3);
            intent.putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true);

            listening = true;
            notifyState(true, "Listening...");
            recognizer.startListening(intent);
        } catch (Throwable t) {
            listening = false;
            Log.e(TAG, "Speech start failed", t);
            notifyState(false, "Mic error");
        }
    }

    public void stopListening() {
        listening = false;
        if (recognizer != null) {
            try { recognizer.cancel(); } catch (Throwable ignored) {}
        }
        notifyState(false, "Mic idle");
    }

    public void destroy() {
        stopListening();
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
     * Pure local rule-based Blender command parser (zero AI, instant execution).
     */
    private void handleSpokenCommand(String rawSpoken) {
        if (rawSpoken == null || rawSpoken.trim().isEmpty()) {
            notifyState(false, "Empty voice input");
            return;
        }
        String norm = normalizeSpokenText(rawSpoken);
        Log.i(TAG, "Spoken: '" + rawSpoken + "' -> '" + norm + "'");

        // 1. Keyboard open/close
        if (norm.contains("open keyboard") || norm.contains("show keyboard")) {
            if (listener != null) listener.onToggleKeyboardRequested(true);
            ack("Keyboard opened");
            return;
        }
        if (norm.contains("close keyboard") || norm.contains("hide keyboard")) {
            if (listener != null) listener.onToggleKeyboardRequested(false);
            ack("Keyboard hidden");
            return;
        }

        // 2. Transforms with optional axis & numeric value (Scale / Rotate / Move / Grab / Extrude)
        if (startsOrContainsWord(norm, "scale") || startsOrContainsWord(norm, "resize")) {
            runTransform("S", "Scale", norm);
            return;
        }
        if (startsOrContainsWord(norm, "rotate") || startsOrContainsWord(norm, "turn")) {
            runTransform("R", "Rotate", norm);
            return;
        }
        if (startsOrContainsWord(norm, "move") || startsOrContainsWord(norm, "grab")) {
            runTransform("G", "Move", norm);
            return;
        }
        if (startsOrContainsWord(norm, "extrude")) {
            runTransform("E", "Extrude", norm);
            return;
        }

        // 3. Undo / Redo / Save
        if (norm.contains("redo")) {
            BFKeyInjector.sendChord(KeyEvent.KEYCODE_Z, true, true, false);
            ack("Redo");
            return;
        }
        if (norm.contains("undo")) {
            BFKeyInjector.sendChord(KeyEvent.KEYCODE_Z, true, false, false);
            ack("Undo");
            return;
        }
        if (norm.contains("save")) {
            BFKeyInjector.sendChord(KeyEvent.KEYCODE_S, true, false, false);
            ack("Save");
            return;
        }

        // 4. Modeling & Editing Shortcuts
        if (norm.contains("loop cut") || norm.contains("loop")) {
            BFKeyInjector.sendChord(KeyEvent.KEYCODE_R, true, false, false);
            ack("Loop Cut");
            return;
        }
        if (norm.contains("bevel")) {
            BFKeyInjector.sendChord(KeyEvent.KEYCODE_B, true, false, false);
            ack("Bevel");
            return;
        }
        if (norm.contains("inset")) {
            BFKeyInjector.sendKey(KeyEvent.KEYCODE_I);
            ack("Inset");
            return;
        }
        if (norm.contains("knife")) {
            BFKeyInjector.sendKey(KeyEvent.KEYCODE_K);
            ack("Knife");
            return;
        }
        if (norm.contains("fill")) {
            BFKeyInjector.sendKey(KeyEvent.KEYCODE_F);
            ack("Fill Face");
            return;
        }
        if (norm.contains("merge")) {
            BFKeyInjector.sendKey(KeyEvent.KEYCODE_M);
            ack("Merge");
            return;
        }
        if (norm.contains("separate")) {
            BFKeyInjector.sendKey(KeyEvent.KEYCODE_P);
            ack("Separate");
            return;
        }
        if (norm.contains("duplicate") || norm.contains("copy")) {
            BFKeyInjector.sendChord(KeyEvent.KEYCODE_D, false, true, false);
            ack("Duplicate");
            return;
        }
        if (norm.contains("delete") || norm.contains("remove")) {
            BFKeyInjector.sendKey(KeyEvent.KEYCODE_X);
            ack("Delete");
            return;
        }
        if (norm.contains("add menu") || norm.equals("add")) {
            BFKeyInjector.sendChord(KeyEvent.KEYCODE_A, false, true, false);
            ack("Add Menu");
            return;
        }
        if (norm.contains("apply")) {
            BFKeyInjector.sendChord(KeyEvent.KEYCODE_A, true, false, false);
            ack("Apply Menu");
            return;
        }
        if (norm.contains("join")) {
            BFKeyInjector.sendChord(KeyEvent.KEYCODE_J, true, false, false);
            ack("Join");
            return;
        }
        if (norm.contains("unhide") || norm.contains("show all")) {
            BFKeyInjector.sendChord(KeyEvent.KEYCODE_H, false, false, true);
            ack("Unhide");
            return;
        }
        if (norm.equals("hide") || norm.contains("hide selected")) {
            BFKeyInjector.sendKey(KeyEvent.KEYCODE_H);
            ack("Hide");
            return;
        }
        if (norm.contains("x-ray") || norm.contains("xray") || norm.contains("x ray")) {
            BFKeyInjector.sendChord(KeyEvent.KEYCODE_Z, false, false, true);
            ack("X-Ray");
            return;
        }
        if (norm.contains("shading") || norm.contains("wireframe") || norm.contains("solid")) {
            BFKeyInjector.sendKey(KeyEvent.KEYCODE_Z);
            ack("Shading Pie");
            return;
        }
        if (norm.contains("snap")) {
            BFKeyInjector.sendChord(KeyEvent.KEYCODE_S, false, true, false);
            ack("Snap Menu");
            return;
        }

        // 5. Modes & Selection
        if (norm.contains("edit mode") || norm.contains("object mode") || norm.contains("toggle mode") || norm.equals("tab")) {
            BFKeyInjector.sendKey(KeyEvent.KEYCODE_TAB);
            ack("Toggle Mode");
            return;
        }
        if (norm.contains("vertex")) {
            BFKeyInjector.sendKey(KeyEvent.KEYCODE_1);
            ack("Vertex Mode");
            return;
        }
        if (norm.contains("edge")) {
            BFKeyInjector.sendKey(KeyEvent.KEYCODE_2);
            ack("Edge Mode");
            return;
        }
        if (norm.contains("face")) {
            BFKeyInjector.sendKey(KeyEvent.KEYCODE_3);
            ack("Face Mode");
            return;
        }
        if (norm.contains("deselect") || norm.contains("select none")) {
            BFKeyInjector.sendChord(KeyEvent.KEYCODE_A, false, false, true);
            ack("Deselect All");
            return;
        }
        if (norm.contains("select all")) {
            BFKeyInjector.sendKey(KeyEvent.KEYCODE_A);
            ack("Select All");
            return;
        }
        if (norm.contains("invert")) {
            BFKeyInjector.sendChord(KeyEvent.KEYCODE_I, true, false, false);
            ack("Invert Selection");
            return;
        }

        // 6. Camera & Numpad Views
        if (norm.contains("top")) {
            BFKeyInjector.sendKey(KeyEvent.KEYCODE_NUMPAD_7);
            ack("Top View");
            return;
        }
        if (norm.contains("front")) {
            BFKeyInjector.sendKey(KeyEvent.KEYCODE_NUMPAD_1);
            ack("Front View");
            return;
        }
        if (norm.contains("right") || norm.contains("side")) {
            BFKeyInjector.sendKey(KeyEvent.KEYCODE_NUMPAD_3);
            ack("Right View");
            return;
        }
        if (norm.contains("camera")) {
            BFKeyInjector.sendKey(KeyEvent.KEYCODE_NUMPAD_0);
            ack("Camera View");
            return;
        }
        if (norm.contains("focus") || norm.contains("aim") || norm.contains("frame")) {
            BFKeyInjector.sendKey(KeyEvent.KEYCODE_NUMPAD_DOT);
            ack("Focus Selected");
            return;
        }
        if (norm.contains("isolate") || norm.contains("local view")) {
            BFKeyInjector.sendKey(KeyEvent.KEYCODE_NUMPAD_DIVIDE);
            ack("Isolate");
            return;
        }
        if (norm.contains("ortho") || norm.contains("perspective")) {
            BFKeyInjector.sendKey(KeyEvent.KEYCODE_NUMPAD_5);
            ack("Toggle Ortho");
            return;
        }
        if (norm.contains("zoom in")) {
            BFKeyInjector.sendKey(KeyEvent.KEYCODE_NUMPAD_ADD);
            ack("Zoom In");
            return;
        }
        if (norm.contains("zoom out")) {
            BFKeyInjector.sendKey(KeyEvent.KEYCODE_NUMPAD_SUBTRACT);
            ack("Zoom Out");
            return;
        }

        // 7. System / UI / Confirm / Cancel
        if (norm.contains("search")) {
            BFKeyInjector.sendKey(KeyEvent.KEYCODE_F3);
            ack("Search");
            return;
        }
        if (norm.contains("sidebar")) {
            BFKeyInjector.sendKey(KeyEvent.KEYCODE_N);
            ack("Sidebar");
            return;
        }
        if (norm.contains("toolbar")) {
            BFKeyInjector.sendKey(KeyEvent.KEYCODE_T);
            ack("Toolbar");
            return;
        }
        if (norm.contains("confirm") || norm.equals("ok") || norm.equals("enter") || norm.equals("done")) {
            BFKeyInjector.sendKey(KeyEvent.KEYCODE_ENTER);
            ack("Confirm");
            return;
        }
        if (norm.contains("cancel") || norm.contains("escape")) {
            BFKeyInjector.sendKey(KeyEvent.KEYCODE_ESCAPE);
            ack("Cancel");
            return;
        }

        notifyState(false, "Unknown: " + rawSpoken);
    }

    private void runTransform(String key, String label, String norm) {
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
        ack(spokenAck);
    }

    private void ack(String msg) {
        notifyState(false, "✓ " + msg);
        speak(msg);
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
        // Re-join spaces around decimal points like "1 . 5" -> "1.5"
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
            case SpeechRecognizer.ERROR_NETWORK_TIMEOUT: return "No network/offline pack";
            default: return "Error " + code;
        }
    }
}
