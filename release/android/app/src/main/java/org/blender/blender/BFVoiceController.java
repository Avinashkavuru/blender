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
 * V11 Reliable Inline Voice Command Engine for Blender Android.
 * Exact fixes from video_2.mp4:
 *   1. Fixed SpeechRecognizer Error 13 (ERROR_LANGUAGE_NOT_SUPPORTED):
 *      No longer forces hardcoded "en-US"! Uses device default language first,
 *      with automatic fallback retry to Locale.getDefault() / "en-IN" if Error 12/13 occurs.
 *   2. Removed startActivityForResult() popup fallback:
 *      BlenderActivity uses launchMode="singleInstance", which breaks startActivityForResult
 *      and splits Google Voice into a separate background task! Everything now stays cleanly
 *      inline inside Blender with zero task-switching or freezes.
 *   3. Also supports TXT mode dictation when user is in a Blender search/text box!
 */
public final class BFVoiceController {
    public static final int REQ_RECORD_AUDIO = 9401;
    private static final String TAG = "BFVoice";
    private static final long LISTEN_WATCHDOG_MS = 7500L;

    public interface Listener {
        void onVoiceStateChanged(boolean listening, String statusText);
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
    private boolean speakEnabled = true;
    private boolean listening = false;
    private boolean pendingStartAfterPermission = false;
    private int langAttempt = 0; // 0 = system default (no EXTRA_LANGUAGE), 1 = Locale.getDefault(), 2 = en-IN
    private String lastPartialText = "";

    private static final Pattern NUMBER_PAT = Pattern.compile("(-?\\d+(?:\\.\\d+)?)");

    private final Runnable listenWatchdog = this::onWatchdogTimeout;

    public BFVoiceController(Activity activity, Listener listener) {
        this.activity = activity;
        this.listener = listener;
        initTts();
    }

    private void onWatchdogTimeout() {
        if (!listening) return;
        String captured = lastPartialText != null ? lastPartialText.trim() : "";
        cancelInlineOnly();
        if (!captured.isEmpty()) {
            handleSpokenResult(captured);
        } else {
            notifyState(false, "Voice timeout — tap MIC");
        }
    }

    private void initTts() {
        try {
            tts = new TextToSpeech(activity.getApplicationContext(), status -> {
                if (status == TextToSpeech.SUCCESS && tts != null) {
                    int res = tts.setLanguage(Locale.getDefault());
                    if (res == TextToSpeech.LANG_MISSING_DATA || res == TextToSpeech.LANG_NOT_SUPPORTED) {
                        tts.setLanguage(Locale.US);
                    }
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
        langAttempt = 0;
        startListeningInternal();
    }

    public void onPermissionResult(int requestCode, boolean granted) {
        if (requestCode == REQ_RECORD_AUDIO && pendingStartAfterPermission) {
            pendingStartAfterPermission = false;
            if (granted) {
                langAttempt = 0;
                startListeningInternal();
            } else {
                notifyState(false, "Mic permission denied");
            }
        }
    }

    public boolean onActivityResult(int requestCode, int resultCode, Intent data) {
        // Kept for binary/source compatibility with BlenderActivity.java; inline recognizer needs no activity result.
        return false;
    }

    private void startListeningInternal() {
        lastPartialText = "";
        handler.removeCallbacks(listenWatchdog);

        try {
            if (!SpeechRecognizer.isRecognitionAvailable(activity)) {
                notifyState(false, "Enable Google Speech in Settings");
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
                    notifyState(true, "Speak now...");
                }
                @Override public void onBeginningOfSpeech() {
                    notifyState(true, "Hearing...");
                }
                @Override public void onRmsChanged(float rmsdB) {}
                @Override public void onBufferReceived(byte[] buffer) {}
                @Override public void onEndOfSpeech() {
                    notifyState(true, "Processing...");
                }
                @Override public void onError(int error) {
                    String partial = lastPartialText != null ? lastPartialText.trim() : "";
                    cancelInlineOnly();
                    if (!partial.isEmpty()) {
                        handleSpokenResult(partial);
                        return;
                    }
                    // Auto-retry with alternate language tag on Error 12 (LANG_UNAVAILABLE) or 13 (LANG_NOT_SUPPORTED)
                    if ((error == 12 || error == 13) && langAttempt < 2) {
                        langAttempt++;
                        Log.w(TAG, "Speech error " + error + " -> retrying inline with attempt " + langAttempt);
                        handler.postDelayed(BFVoiceController.this::startListeningInternal, 150);
                        return;
                    }
                    notifyState(false, errorLabel(error));
                }
                @Override public void onResults(Bundle results) {
                    cancelInlineOnly();
                    ArrayList<String> matches = results != null
                        ? results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        : null;
                    if (matches != null && !matches.isEmpty()) {
                        handleSpokenResult(matches.get(0));
                    } else if (!lastPartialText.isEmpty()) {
                        handleSpokenResult(lastPartialText);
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
            intent.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true);
            intent.putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3);
            intent.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1500L);
            intent.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 1200L);

            // Attempt 0: omit EXTRA_LANGUAGE completely so Android uses device's active installed voice model!
            if (langAttempt == 1) {
                intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag());
            } else if (langAttempt == 2) {
                intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-IN");
            }

            listening = true;
            notifyState(true, "Listening...");
            recognizer.startListening(intent);
            handler.postDelayed(listenWatchdog, LISTEN_WATCHDOG_MS);
        } catch (Throwable t) {
            Log.e(TAG, "Inline speech start failed", t);
            cancelInlineOnly();
            notifyState(false, "Mic error — check Voice Input");
        }
    }

    private void cancelInlineOnly() {
        listening = false;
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

    private void handleSpokenResult(String rawSpoken) {
        if (rawSpoken == null || rawSpoken.trim().isEmpty()) {
            notifyState(false, "No speech heard");
            return;
        }
        // If user is currently in TXT mode (Search / Rename), dictate text directly!
        if (listener != null && listener.isTextDictationMode()) {
            listener.onDictatedText(rawSpoken.trim());
            notifyState(false, "✓ " + rawSpoken.trim());
            return;
        }
        if (!tryExecuteNaturalCommand(rawSpoken, true)) {
            notifyState(false, "Unknown: " + rawSpoken);
        }
    }

    public boolean tryExecuteNaturalCommand(String rawSpoken, boolean speakAck) {
        if (rawSpoken == null || rawSpoken.trim().isEmpty()) {
            return false;
        }
        String norm = normalizeSpokenText(rawSpoken);
        Log.i(TAG, "Command parse: '" + rawSpoken + "' -> '" + norm + "'");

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
            case SpeechRecognizer.ERROR_NO_MATCH: return "Didn't catch that — tap MIC";
            case SpeechRecognizer.ERROR_SPEECH_TIMEOUT: return "No speech heard";
            case SpeechRecognizer.ERROR_AUDIO: return "Mic busy (recorder/call?)";
            case SpeechRecognizer.ERROR_RECOGNIZER_BUSY: return "Mic busy — tap again";
            case SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS: return "Allow Mic permission";
            case SpeechRecognizer.ERROR_NETWORK:
            case SpeechRecognizer.ERROR_NETWORK_TIMEOUT: return "Need internet or offline voice";
            case 12:
            case 13: return "Enable English in Phone Voice Settings";
            default: return "Mic error " + code;
        }
    }
}
