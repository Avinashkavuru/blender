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
 * V12 Continuous On-Demand Voice Command Engine for Blender Android.
 * Key V12 upgrades:
 *   1. CONTINUOUS MODE: stays ON and automatically restarts listening after every command
 *      or silence until the user explicitly taps STOP!
 *   2. AUTO-RECOVERY from Android 12-17 Mic Error 11 (ERROR_SERVER_DISCONNECTED) & Error 5
 *      (ERROR_CLIENT): cleanly tears down recognizer, waits 500ms, and re-binds seamlessly.
 *   3. FIXED NO-SPACE AXIS REGEX: "Scale X1", "Scale X5", "Scale Y9", "Scale Z10" ALL extract
 *      both the axis AND the exact number (previously \b failed on "x1"!).
 *   4. DIRECT PYTHON BRIDGE EXECUTION: "Add a cube", "Add sphere", "Scale Z 10", "Wireframe",
 *      "Solid", "Sidebar", "Toolbar", "Reset scale" run directly & accurately inside Blender!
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
    private boolean speakEnabled = false; // Silent by default in continuous mode so mic never hears TTS; long-press MIC to enable
    private boolean continuousActive = false;
    private boolean sessionListening = false;
    private boolean pendingStartAfterPermission = false;
    private int consecutiveHardErrors = 0;
    private String lastPartialText = "";

    // Matches axis even when glued to digits: "scale x5", "scale y9", "scale z10", "scale x 1.5", "rotate z-45"
    private static final Pattern AXIS_PAT =
        Pattern.compile("\\b(?:(x|ex|eggs)|(y|why)|(z|zed|zee))(?=[\\s\\d.+-]|$)");
    private static final Pattern NUMBER_PAT =
        Pattern.compile("(-?\\d+(?:\\.\\d+)?)");

    private final Runnable listenWatchdog = this::onWatchdogTimeout;
    private final Runnable restartSessionTask = this::startSessionNow;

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

                    // Soft silence/no-match errors: restart cleanly without nagging!
                    if (error == SpeechRecognizer.ERROR_NO_MATCH ||
                        error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT) {
                        consecutiveHardErrors = 0;
                        scheduleRestart(350);
                        return;
                    }

                    // Transient Android 12-17 service disconnects (Error 11, Error 5, Error 8):
                    // Auto-recover smoothly up to 5 times!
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

                    // Hard failure (e.g. mic hardware locked by screen recorder or no permission)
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
                        // Brief pause (longer if TTS is on so mic doesn't hear itself) then keep listening!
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
        // Voice stop phrase so user can stop hands-free too!
        if (lower.equals("stop mic") || lower.equals("stop listening") || lower.equals("mic off")) {
            stopListening();
            return;
        }
        if (listener != null && listener.isTextDictationMode()) {
            listener.onDictatedText(rawSpoken.trim());
            notifyState(continuousActive, "✓ " + rawSpoken.trim());
            return;
        }
        if (!tryExecuteNaturalCommand(rawSpoken, true)) {
            notifyState(continuousActive, "Heard: " + rawSpoken);
        }
    }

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

        // 2. Direct Primitive Object Addition ("Add a cube", "Add sphere", "Add cylinder"...)
        if (norm.contains("add") || norm.contains("create") || norm.contains("new ")) {
            if (norm.contains("cube") || norm.contains("box")) {
                BFBlenderBridge.sendAddPrimitive("CUBE");
                ack("Added Cube", speakAck);
                return true;
            }
            if (norm.contains("icosphere") || norm.contains("ico sphere")) {
                BFBlenderBridge.sendAddPrimitive("ICOSPHERE");
                ack("Added Icosphere", speakAck);
                return true;
            }
            if (norm.contains("sphere") || norm.contains("ball")) {
                BFBlenderBridge.sendAddPrimitive("SPHERE");
                ack("Added Sphere", speakAck);
                return true;
            }
            if (norm.contains("cylinder")) {
                BFBlenderBridge.sendAddPrimitive("CYLINDER");
                ack("Added Cylinder", speakAck);
                return true;
            }
            if (norm.contains("plane") || norm.contains("floor") || norm.contains("ground")) {
                BFBlenderBridge.sendAddPrimitive("PLANE");
                ack("Added Plane", speakAck);
                return true;
            }
            if (norm.contains("cone")) {
                BFBlenderBridge.sendAddPrimitive("CONE");
                ack("Added Cone", speakAck);
                return true;
            }
            if (norm.contains("torus") || norm.contains("donut")) {
                BFBlenderBridge.sendAddPrimitive("TORUS");
                ack("Added Torus", speakAck);
                return true;
            }
            if (norm.contains("circle")) {
                BFBlenderBridge.sendAddPrimitive("CIRCLE");
                ack("Added Circle", speakAck);
                return true;
            }
            if (norm.contains("monkey") || norm.contains("suzanne")) {
                BFBlenderBridge.sendAddPrimitive("MONKEY");
                ack("Added Monkey", speakAck);
                return true;
            }
            if (norm.contains("light") || norm.contains("lamp")) {
                BFBlenderBridge.sendAddPrimitive("LIGHT");
                ack("Added Light", speakAck);
                return true;
            }
            if (norm.contains("camera")) {
                BFBlenderBridge.sendAddPrimitive("CAMERA");
                ack("Added Camera", speakAck);
                return true;
            }
            if (norm.equals("add") || norm.contains("add menu")) {
                BFKeyInjector.executeShortcut("A", false, true, false);
                ack("Add Menu", speakAck);
                return true;
            }
        }

        // 3. Reset Transforms ("Reset scale", "Reset rotation", "Reset location")
        if (norm.contains("reset scale") || norm.contains("clear scale")) {
            BFKeyInjector.executeShortcut("S", false, false, true);
            ack("Reset Scale", speakAck);
            return true;
        }
        if (norm.contains("reset rotation") || norm.contains("clear rotation")) {
            BFKeyInjector.executeShortcut("R", false, false, true);
            ack("Reset Rotation", speakAck);
            return true;
        }
        if (norm.contains("reset location") || norm.contains("clear location") || norm.contains("reset position")) {
            BFKeyInjector.executeShortcut("G", false, false, true);
            ack("Reset Location", speakAck);
            return true;
        }

        // 4. Exact Transforms (Scale / Rotate / Move / Grab / Extrude)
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

        // 5. Undo / Redo / Save / Play
        if (norm.contains("redo")) {
            BFKeyInjector.executeShortcut("Z", true, true, false);
            ack("Redo", speakAck);
            return true;
        }
        if (norm.contains("undo")) {
            BFKeyInjector.executeShortcut("Z", true, false, false);
            ack("Undo", speakAck);
            return true;
        }
        if (norm.contains("save")) {
            BFKeyInjector.executeShortcut("S", true, false, false);
            ack("Save", speakAck);
            return true;
        }
        if (norm.equals("play") || norm.equals("pause") || norm.contains("play animation") || norm.contains("stop animation")) {
            BFBlenderBridge.sendSimple("play_toggle");
            ack("Play/Pause", speakAck);
            return true;
        }

        // 6. Direct Shading Modes
        if (norm.contains("wireframe")) {
            BFBlenderBridge.sendShading("WIREFRAME");
            ack("Wireframe", speakAck);
            return true;
        }
        if (norm.contains("solid")) {
            BFBlenderBridge.sendShading("SOLID");
            ack("Solid Mode", speakAck);
            return true;
        }
        if (norm.contains("material preview") || norm.contains("material mode")) {
            BFBlenderBridge.sendShading("MATERIAL");
            ack("Material Preview", speakAck);
            return true;
        }
        if (norm.contains("rendered")) {
            BFBlenderBridge.sendShading("RENDERED");
            ack("Rendered Mode", speakAck);
            return true;
        }
        if (norm.contains("x-ray") || norm.contains("xray") || norm.contains("x ray")) {
            BFBlenderBridge.sendShading("XRAY");
            ack("X-Ray", speakAck);
            return true;
        }
        if (norm.contains("shading")) {
            BFKeyInjector.executeShortcut("Z", false, false, false);
            ack("Shading Pie", speakAck);
            return true;
        }

        // 7. Modeling & Tool Shortcuts (Synced to Blender Toolbar!)
        if (norm.contains("loop cut") || norm.contains("loop")) {
            BFKeyInjector.executeShortcut("R", true, false, false);
            ack("Loop Cut", speakAck);
            return true;
        }
        if (norm.contains("bevel")) {
            BFKeyInjector.executeShortcut("B", true, false, false);
            ack("Bevel", speakAck);
            return true;
        }
        if (norm.contains("inset")) {
            BFKeyInjector.executeShortcut("I", false, false, false);
            ack("Inset", speakAck);
            return true;
        }
        if (norm.contains("knife")) {
            BFKeyInjector.executeShortcut("K", false, false, false);
            ack("Knife", speakAck);
            return true;
        }
        if (norm.contains("select tool") || norm.contains("select box")) {
            BFKeyInjector.executeShortcut("W", false, false, false);
            ack("Select Tool", speakAck);
            return true;
        }
        if (norm.contains("fill")) {
            BFKeyInjector.executeShortcut("F", false, false, false);
            ack("Fill Face", speakAck);
            return true;
        }
        if (norm.contains("merge")) {
            BFKeyInjector.executeShortcut("M", false, false, false);
            ack("Merge", speakAck);
            return true;
        }
        if (norm.contains("separate")) {
            BFKeyInjector.executeShortcut("P", false, false, false);
            ack("Separate", speakAck);
            return true;
        }
        if (norm.contains("duplicate") || norm.contains("copy")) {
            BFKeyInjector.executeShortcut("D", false, true, false);
            ack("Duplicate", speakAck);
            return true;
        }
        if (norm.contains("delete") || norm.contains("remove")) {
            BFKeyInjector.executeShortcut("X", false, false, false);
            ack("Delete", speakAck);
            return true;
        }
        if (norm.contains("apply")) {
            BFKeyInjector.executeShortcut("A", true, false, false);
            ack("Apply Menu", speakAck);
            return true;
        }
        if (norm.contains("join")) {
            BFKeyInjector.executeShortcut("J", true, false, false);
            ack("Join", speakAck);
            return true;
        }
        if (norm.contains("unhide") || norm.contains("show all")) {
            BFKeyInjector.executeShortcut("H", false, false, true);
            ack("Unhide", speakAck);
            return true;
        }
        if (norm.equals("hide") || norm.contains("hide selected")) {
            BFKeyInjector.executeShortcut("H", false, false, false);
            ack("Hide", speakAck);
            return true;
        }
        if (norm.contains("snap")) {
            BFKeyInjector.executeShortcut("S", false, true, false);
            ack("Snap Menu", speakAck);
            return true;
        }

        // 8. Modes & Selection
        if (norm.contains("edit mode") || norm.contains("object mode") || norm.contains("toggle mode") || norm.equals("tab")) {
            BFKeyInjector.executeShortcut("TAB", false, false, false);
            ack("Toggle Mode", speakAck);
            return true;
        }
        if (norm.contains("vertex")) {
            BFKeyInjector.executeShortcut("1", false, false, false);
            ack("Vertex Mode", speakAck);
            return true;
        }
        if (norm.contains("edge")) {
            BFKeyInjector.executeShortcut("2", false, false, false);
            ack("Edge Mode", speakAck);
            return true;
        }
        if (norm.contains("face")) {
            BFKeyInjector.executeShortcut("3", false, false, false);
            ack("Face Mode", speakAck);
            return true;
        }
        if (norm.contains("deselect") || norm.contains("select none")) {
            BFKeyInjector.executeShortcut("A", false, false, true);
            ack("Deselect All", speakAck);
            return true;
        }
        if (norm.contains("select all")) {
            BFKeyInjector.executeShortcut("A", false, false, false);
            ack("Select All", speakAck);
            return true;
        }
        if (norm.contains("invert")) {
            BFKeyInjector.executeShortcut("I", true, false, false);
            ack("Invert Selection", speakAck);
            return true;
        }

        // 9. Camera & Numpad Views (100% cursor-independent via Bridge!)
        if (norm.contains("top")) {
            BFKeyInjector.executeNumpad("7", false, KeyEvent.KEYCODE_NUMPAD_7);
            ack("Top View", speakAck);
            return true;
        }
        if (norm.contains("front")) {
            BFKeyInjector.executeNumpad("1", false, KeyEvent.KEYCODE_NUMPAD_1);
            ack("Front View", speakAck);
            return true;
        }
        if (norm.contains("right") || norm.contains("side")) {
            BFKeyInjector.executeNumpad("3", false, KeyEvent.KEYCODE_NUMPAD_3);
            ack("Right View", speakAck);
            return true;
        }
        if (norm.contains("camera")) {
            BFKeyInjector.executeNumpad("0", false, KeyEvent.KEYCODE_NUMPAD_0);
            ack("Camera View", speakAck);
            return true;
        }
        if (norm.contains("focus") || norm.contains("aim") || norm.contains("frame")) {
            BFKeyInjector.executeNumpad(".", false, KeyEvent.KEYCODE_NUMPAD_DOT);
            ack("Focus Selected", speakAck);
            return true;
        }
        if (norm.contains("isolate") || norm.contains("local view")) {
            BFKeyInjector.executeNumpad("/", false, KeyEvent.KEYCODE_NUMPAD_DIVIDE);
            ack("Isolate", speakAck);
            return true;
        }
        if (norm.contains("ortho") || norm.contains("perspective")) {
            BFKeyInjector.executeNumpad("5", false, KeyEvent.KEYCODE_NUMPAD_5);
            ack("Toggle Ortho", speakAck);
            return true;
        }
        if (norm.contains("zoom in")) {
            BFKeyInjector.executeNumpad("+", false, KeyEvent.KEYCODE_NUMPAD_ADD);
            ack("Zoom In", speakAck);
            return true;
        }
        if (norm.contains("zoom out")) {
            BFKeyInjector.executeNumpad("-", false, KeyEvent.KEYCODE_NUMPAD_SUBTRACT);
            ack("Zoom Out", speakAck);
            return true;
        }

        // 10. System / UI
        if (norm.contains("search")) {
            BFKeyInjector.executeShortcut("F3", false, false, false);
            ack("Search", speakAck);
            return true;
        }
        if (norm.contains("sidebar")) {
            BFKeyInjector.executeShortcut("N", false, false, false);
            ack("Sidebar", speakAck);
            return true;
        }
        if (norm.contains("toolbar")) {
            BFKeyInjector.executeShortcut("T", false, false, false);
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

        // No number spoken (e.g. just "Scale", "Move", "Rotate") -> activate Blender toolbar tool cleanly!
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
