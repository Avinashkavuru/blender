package org.blender.blender;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.media.AudioManager;
import android.media.ToneGenerator;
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
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * V16 Universal Continuous Voice Engine:
 *   - Phonetic speech correction ("crab"->"grab", "level"->"bevel", "exclude"->"extrude", etc.)
 *   - Unlimited multi-step sentence chaining (splits on "and"/"then" AND implicit verb boundaries
 *     while keeping "select cube and light" intact!).
 *   - Structured success/error feedback for the big bright floating HUD pill (Green ✓ vs Yellow ✕).
 */
public final class BFVoiceController {
    public static final int REQ_RECORD_AUDIO = 9401;
    public static final int STATUS_INFO = 0;
    public static final int STATUS_OK = 1;
    public static final int STATUS_ERR = 2;

    private static final String TAG = "BFVoice";
    private static final long LISTEN_WATCHDOG_MS = 25000L;

    public interface Listener {
        void onVoiceStateChanged(boolean active, String statusText, int statusKind);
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
    private boolean teluguVoiceMode = false;
    private final BFTeluguTranslator teluguTranslator;
    private final BFStepStore stepStore;
    private final AudioManager audioManager;
    private boolean mutedNotifForRestart = false;
    private boolean mutedSystemForRestart = false;
    private boolean mutedMusicForRestart = false;
    private final Runnable unmuteAfterRestartTask = this::restoreRestartMute;

    private static final Pattern AXIS_PAT =
        Pattern.compile("\\b(?:(x|ex|eggs)|(y|why)|(z|zed|zee))(?=[\\s\\d.+-]|$)");
    private static final Pattern NUMBER_PAT =
        Pattern.compile("(-?\\d+(?:\\.\\d+)?)");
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
        this.teluguTranslator = new BFTeluguTranslator();
        this.stepStore = BFStepStore.getInstance(activity);
        this.audioManager = (AudioManager) activity.getSystemService(Context.AUDIO_SERVICE);
        initTts();
    }

    public boolean isTeluguVoiceMode() {
        return teluguVoiceMode;
    }

    public void toggleVoiceLanguage() {
        teluguVoiceMode = !teluguVoiceMode;
        if (teluguVoiceMode) {
            notifyState(continuousActive, "తెలుగు (ML Kit)...", STATUS_INFO);
            if (teluguTranslator != null) {
                teluguTranslator.ensureModelDownloaded((msg, ready) ->
                    handler.post(() -> notifyState(continuousActive, msg, ready ? STATUS_OK : STATUS_INFO))
                );
            }
        } else {
            notifyState(continuousActive, "English Voice (en-IN)", STATUS_INFO);
        }
        if (continuousActive) {
            teardownRecognizer();
            scheduleRestart(180);
        }
    }

    private void playSoftCue(boolean startOn) {
        try {
            final ToneGenerator tg = new ToneGenerator(AudioManager.STREAM_MUSIC, 42);
            tg.startTone(startOn ? ToneGenerator.TONE_PROP_ACK : ToneGenerator.TONE_PROP_NACK, 70);
            handler.postDelayed(() -> {
                try { tg.release(); } catch (Throwable ignored) {}
            }, 140L);
        } catch (Throwable ignored) {
        }
    }

    private void muteSystemRestartBeep() {
        if (audioManager == null) return;
        handler.removeCallbacks(unmuteAfterRestartTask);
        try {
            if (!mutedNotifForRestart && !audioManager.isStreamMute(AudioManager.STREAM_NOTIFICATION)) {
                audioManager.adjustStreamVolume(AudioManager.STREAM_NOTIFICATION, AudioManager.ADJUST_MUTE, 0);
                mutedNotifForRestart = true;
            }
        } catch (Throwable ignored) {}
        try {
            if (!mutedSystemForRestart && !audioManager.isStreamMute(AudioManager.STREAM_SYSTEM)) {
                audioManager.adjustStreamVolume(AudioManager.STREAM_SYSTEM, AudioManager.ADJUST_MUTE, 0);
                mutedSystemForRestart = true;
            }
        } catch (Throwable ignored) {}
        try {
            if (!mutedMusicForRestart && !audioManager.isStreamMute(AudioManager.STREAM_MUSIC)) {
                audioManager.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_MUTE, 0);
                mutedMusicForRestart = true;
            }
        } catch (Throwable ignored) {}
        // Safety restore so device audio is NEVER left muted even if callback is skipped
        handler.postDelayed(unmuteAfterRestartTask, 420L);
    }

    private void restoreRestartMute() {
        handler.removeCallbacks(unmuteAfterRestartTask);
        if (audioManager == null) return;
        try {
            if (mutedNotifForRestart) {
                audioManager.adjustStreamVolume(AudioManager.STREAM_NOTIFICATION, AudioManager.ADJUST_UNMUTE, 0);
                mutedNotifForRestart = false;
            }
        } catch (Throwable ignored) {}
        try {
            if (mutedSystemForRestart) {
                audioManager.adjustStreamVolume(AudioManager.STREAM_SYSTEM, AudioManager.ADJUST_UNMUTE, 0);
                mutedSystemForRestart = false;
            }
        } catch (Throwable ignored) {}
        try {
            if (mutedMusicForRestart) {
                audioManager.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_UNMUTE, 0);
                mutedMusicForRestart = false;
            }
        } catch (Throwable ignored) {}
    }

    public BFTeluguTranslator getTranslator() {
        return teluguTranslator;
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
        if (st == null || st.isEmpty()) return;
        if (st.startsWith("OK|")) {
            String msg = st.substring(3).trim();
            notifyState(continuousActive, msg, STATUS_OK);
            speak(msg);
        } else if (st.startsWith("ERR|")) {
            String msg = st.substring(4).trim();
            notifyState(continuousActive, msg, STATUS_ERR);
        } else if (st.startsWith("✓ ")) {
            String msg = st.substring(2).trim();
            notifyState(continuousActive, msg, STATUS_OK);
            speak(msg);
        } else {
            notifyState(continuousActive, st, STATUS_INFO);
        }
    }

    private void scheduleStatusPoll() {
        handler.removeCallbacks(pollBridgeStatusTask);
        handler.postDelayed(pollBridgeStatusTask, 150);
    }

    public boolean isSpeakEnabled() {
        return speakEnabled;
    }

    public void toggleSpeakEnabled() {
        speakEnabled = !speakEnabled;
        if (speakEnabled) {
            speak("Voice feedback on");
            notifyState(continuousActive, "TTS On", STATUS_OK);
        } else {
            notifyState(continuousActive, "TTS Off", STATUS_INFO);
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
            notifyState(false, "Allow Mic permission...", STATUS_INFO);
            return;
        }
        continuousActive = true;
        consecutiveHardErrors = 0;
        playSoftCue(true);
        notifyState(true, teluguVoiceMode ? "MIC ON (తెలుగు)..." : "MIC ON — Speak...", STATUS_INFO);
        scheduleRestart(180);
    }

    public void onPermissionResult(int requestCode, boolean granted) {
        if (requestCode == REQ_RECORD_AUDIO && pendingStartAfterPermission) {
            pendingStartAfterPermission = false;
            if (granted) {
                continuousActive = true;
                consecutiveHardErrors = 0;
                notifyState(true, "MIC ON — Speak...", STATUS_INFO);
                scheduleRestart(120);
            } else {
                notifyState(false, "Mic permission denied", STATUS_ERR);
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
            muteSystemRestartBeep();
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
                notifyState(false, "Enable Google Speech in Settings", STATUS_ERR);
                return;
            }
            recognizer = SpeechRecognizer.createSpeechRecognizer(activity);
            recognizer.setRecognitionListener(new RecognitionListener() {
                @Override public void onReadyForSpeech(Bundle params) {
                    handler.postDelayed(unmuteAfterRestartTask, 120L);
                    if (!continuousActive) return;
                    sessionListening = true;
                    consecutiveHardErrors = 0;
                    handler.removeCallbacks(listenWatchdog);
                    handler.postDelayed(listenWatchdog, LISTEN_WATCHDOG_MS);
                    notifyState(true, teluguVoiceMode ? "Listening (తె)..." : "Listening...", STATUS_INFO);
                }
                @Override public void onBeginningOfSpeech() {
                    if (!continuousActive) return;
                    handler.removeCallbacks(listenWatchdog);
                    handler.postDelayed(listenWatchdog, LISTEN_WATCHDOG_MS);
                    notifyState(true, "Hearing...", STATUS_INFO);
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

                    if (error == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) {
                        continuousActive = false;
                        notifyState(false, "Allow Mic permission", STATUS_ERR);
                        return;
                    }

                    // If te-IN language pack is unavailable on device, smoothly keep listening in en-IN (Tenglish works!)
                    if ((error == 12 || error == 13) && teluguVoiceMode) {
                        teluguVoiceMode = false;
                        notifyState(true, "te-IN missing: using Tenglish (en-IN)", STATUS_INFO);
                        scheduleRestart(350);
                        return;
                    }

                    if (error == SpeechRecognizer.ERROR_NO_MATCH ||
                        error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT) {
                        consecutiveHardErrors = 0;
                        scheduleRestart(750);
                        return;
                    }

                    // Keep continuous MIC alive until user taps STOP (with gentle backoff on repeated errors)
                    consecutiveHardErrors++;
                    long backoffMs = Math.min(1800L, 350L + (consecutiveHardErrors * 200L));
                    Log.w(TAG, "Auto-recovering SpeechRecognizer error " + error + " in " + backoffMs + "ms");
                    scheduleRestart(backoffMs);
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
                        scheduleRestart(speakEnabled ? 900 : 240);
                    }
                }
                @Override public void onPartialResults(Bundle partialResults) {
                    if (!continuousActive || partialResults == null) return;
                    handler.removeCallbacks(listenWatchdog);
                    handler.postDelayed(listenWatchdog, LISTEN_WATCHDOG_MS);
                    ArrayList<String> partial = partialResults.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                    if (partial != null && !partial.isEmpty()) {
                        String text = partial.get(0);
                        if (text != null && !text.trim().isEmpty()) {
                            lastPartialText = text.trim();
                            notifyState(true, "Heard: " + lastPartialText, STATUS_INFO);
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
            if (teluguVoiceMode) {
                intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE, "te-IN");
                intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "te-IN");
            } else {
                intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-IN");
            }
            long completeSil = teluguVoiceMode ? 5000L : 3500L;
            long possibleSil = teluguVoiceMode ? 4000L : 2500L;
            intent.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, completeSil);
            intent.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, possibleSil);
            intent.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 20000L);

            muteSystemRestartBeep();
            sessionListening = true;
            recognizer.startListening(intent);
            handler.postDelayed(listenWatchdog, LISTEN_WATCHDOG_MS);
        } catch (Throwable t) {
            Log.e(TAG, "Speech start failed", t);
            teardownRecognizer();
            continuousActive = false;
            notifyState(false, "Mic error — tap MIC", STATUS_ERR);
        }
    }

    public void stopListening() {
        boolean wasActive = continuousActive;
        continuousActive = false;
        handler.removeCallbacks(restartSessionTask);
        teardownRecognizer();
        restoreRestartMute();
        if (wasActive) {
            playSoftCue(false);
        }
        notifyState(false, "MIC stopped", STATUS_INFO);
    }

    public void destroy() {
        continuousActive = false;
        handler.removeCallbacks(restartSessionTask);
        handler.removeCallbacks(pollBridgeStatusTask);
        teardownRecognizer();
        restoreRestartMute();
        if (teluguTranslator != null) {
            teluguTranslator.close();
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

    private void notifyState(boolean active, String text, int kind) {
        if (listener != null) {
            listener.onVoiceStateChanged(active, text, kind);
        }
    }

    private void handleSpokenResult(String rawSpoken) {
        if (rawSpoken == null || rawSpoken.trim().isEmpty()) return;
        final String trimmed = rawSpoken.trim();
        String lower = trimmed.toLowerCase(Locale.US);
        if (lower.equals("stop mic") || lower.equals("stop listening") || lower.equals("mic off")
                || trimmed.contains("మైక్ ఆపు") || trimmed.equals("ఆపు")) {
            stopListening();
            return;
        }
        if (listener != null && listener.isTextDictationMode()) {
            if (BFTeluguTranslator.containsTeluguScript(trimmed) || BFTeluguTranslator.looksLikeTenglish(trimmed)) {
                teluguTranslator.translateToBlenderEnglish(trimmed, (eng, wasTr) -> {
                    String finalTxt = (eng != null && !eng.isEmpty()) ? eng : trimmed;
                    listener.onDictatedText(finalTxt);
                    notifyState(continuousActive, finalTxt, STATUS_OK);
                });
            } else {
                listener.onDictatedText(trimmed);
                notifyState(continuousActive, trimmed, STATUS_OK);
            }
            return;
        }
        if (BFTeluguTranslator.containsTeluguScript(trimmed) || BFTeluguTranslator.looksLikeTenglish(trimmed)) {
            teluguTranslator.translateToBlenderEnglish(trimmed, (eng, wasTr) -> {
                String finalCmd = (eng != null && !eng.isEmpty()) ? eng : trimmed;
                if (wasTr) {
                    notifyState(continuousActive, "తె→EN: " + finalCmd, STATUS_INFO);
                }
                executeChainedSteps(finalCmd, true);
            });
            return;
        }
        executeChainedSteps(trimmed, true);
    }

    /**
     * Splits natural multi-step sentences cleanly while keeping object lists like
     * "select cube and light" together!
     */
    private List<String> splitMultiStepCommands(String norm) {
        List<String> steps = new ArrayList<>();
        // First split on " then " or " and <verb>"
        String[] rawParts = norm.split("\\s+then\\s+|\\s+and\\s+(?=(?:add|create|make|build|scale|rotate|move|grab|extrude|duplicate|delete|select|go|open|switch|put|snap|apply|remove|fill|grid|bridge|join|connect|color|reset|edit|object|shade|subdivide|mirror|copy|shift|control|ctrl|alt)\\b)");
        for (String p : rawParts) {
            String trimmed = p.trim();
            if (trimmed.isEmpty()) continue;
            // Handle implicit "duplicate <transform>" / "shift d <transform>"
            if (trimmed.startsWith("duplicate ") && trimmed.length() > 10) {
                String rest = trimmed.substring("duplicate ".length()).trim();
                if (rest.startsWith("scale") || rest.startsWith("rotate") || rest.startsWith("move") || rest.startsWith("grab")) {
                    steps.add("duplicate");
                    steps.add(rest);
                    continue;
                }
            }
            if (trimmed.startsWith("shift d ") && trimmed.length() > 8) {
                String rest = trimmed.substring("shift d ".length()).trim();
                if (rest.startsWith("scale") || rest.startsWith("rotate") || rest.startsWith("move") || rest.startsWith("grab")) {
                    steps.add("duplicate");
                    steps.add(rest);
                    continue;
                }
            }
            steps.add(trimmed);
        }
        if (steps.isEmpty() && !norm.trim().isEmpty()) {
            steps.add(norm.trim());
        }
        return steps;
    }

    /**
     * Public entry point used by BOTH Voice MIC and the Clipboard Paste/Run Panel!
     * Supports single commands, chained sentences ("add cube then size 4 by 2 by 0.2"),
     * AND multi-line batches copied from notes/chat (strips leading "1. ", "- ", etc.).
     */
    public void executeCommandText(String rawText, boolean speakAck) {
        if (rawText == null || rawText.trim().isEmpty()) {
            return;
        }
        String[] rawLines = rawText.split("[\\r\\n]+");
        List<String> allSteps = new ArrayList<>();
        for (String line : rawLines) {
            String cleaned = line.trim();
            if (cleaned.isEmpty() || cleaned.startsWith("#") || cleaned.startsWith("//")) {
                continue;
            }
            // Strip optional list prefixes like "1. ", "2) ", "- ", "* ", "• "
            cleaned = cleaned.replaceFirst("^(?:\\d+[.)]\\s+|[-*•]\\s+)", "").trim();
            if (cleaned.isEmpty()) {
                continue;
            }
            String norm = normalizeSpokenText(cleaned);
            allSteps.addAll(splitMultiStepCommands(norm));
        }
        if (allSteps.isEmpty()) {
            return;
        }
        long stepGapMs = (allSteps.size() > 3) ? 480L : 300L;
        for (int i = 0; i < allSteps.size(); i++) {
            final String stepCmd = allSteps.get(i);
            final boolean isLast = (i == allSteps.size() - 1);
            if (i == 0) {
                tryExecuteUniversalCommand(stepCmd, isLast && speakAck);
            } else {
                handler.postDelayed(() -> tryExecuteUniversalCommand(stepCmd, isLast && speakAck), i * stepGapMs);
            }
        }
    }

    private void executeChainedSteps(String rawSpoken, boolean speakAck) {
        executeCommandText(rawSpoken, speakAck);
    }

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
            int kc = BFKeyInjector.nameToKeyCode(key);
            if (kc == 0 && key.length() == 1) {
                kc = BFKeyInjector.charToKeyCode(key.charAt(0));
            }
            if (kc > 0) {
                if (ctrl && !shift && !alt && kc == android.view.KeyEvent.KEYCODE_Q) {
                    ack("Ctrl+Q blocked (Safety)", speakAck);
                    return true;
                }
                BFKeyInjector.sendChord(kc, ctrl, shift, alt);
                String lbl = (ctrl ? "Ctrl+" : "") + (shift ? "Shift+" : "") + (alt ? "Alt+" : "") + key;
                ack(lbl, speakAck);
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

        // 4. Exact Numeric Transforms (skip if user said "apply scale" / "reset scale" / "move to collection" / "move to corner" / "move under")
        boolean isSpecialTransformPhrase =
            norm.contains("apply") || norm.contains("reset") || norm.contains("clear") ||
            norm.contains("collection") || norm.contains("corner") || norm.contains("under") ||
            norm.contains("on top") || norm.contains("center");
        if (!isSpecialTransformPhrase) {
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
        }

        // 5. Direct single-word key commands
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

        // 6. Universal 5-Layer Blender RNA + bmesh Engine in bf_native_bridge.py!
        if (BFBlenderBridge.isReady()) {
            BFBlenderBridge.clearStatus();
            long sid = stepStore != null ? stepStore.insertStep("voice", "", norm, "QUEUED") : -1L;
            BFBlenderBridge.sendNaturalCommand(norm, sid);
            notifyState(continuousActive, "→ " + rawSpoken, STATUS_INFO);
            scheduleStatusPoll();
            return true;
        }

        notifyState(continuousActive, "Bridge loading: " + rawSpoken, STATUS_ERR);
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
                if ("S".equals(key) && Math.abs(val) < 1e-4) {
                    notifyState(continuousActive, "Blocked Scale 0", STATUS_ERR);
                    return;
                }
                BFBlenderBridge.clearStatus();
                String ackMsg = label + (axis.isEmpty() ? "" : " " + axis) + " " + numStr;
                if (stepStore != null) {
                    stepStore.insertStep("voice", "", ackMsg, "OK");
                }
                BFKeyInjector.executeTransform(key, axis, val);
                ack(ackMsg, speakAck);
                return;
            } catch (NumberFormatException ignored) {
            }
        }

        BFKeyInjector.executeShortcut(key, false, false, false);
        ack(label + " Tool", speakAck);
    }

    private void ack(String msg, boolean speakAck) {
        notifyState(continuousActive, msg, STATUS_OK);
        if (speakAck) {
            speak(msg);
        }
    }

    private static boolean startsOrContainsWord(String text, String word) {
        return text.equals(word) || text.startsWith(word + " ") || text.contains(" " + word + " ") || text.endsWith(" " + word);
    }

    /**
     * Phonetic speech cleaner + number word converter tailored for Blender 3D vocabulary!
     */
    private static String normalizeSpokenText(String s) {
        String t = s.toLowerCase(Locale.US).trim();
        // Phonetic Blender fixes (handles fast speech & Indian-English accent cleanly!)
        t = t.replaceAll("\\bcrab\\b", "grab")
             .replaceAll("\\blevel\\b", "bevel")
             .replaceAll("\\bbabble\\b", "bevel")
             .replaceAll("\\bexclude\\b", "extrude")
             .replaceAll("\\bextro\\b", "extrude")
             .replaceAll("\\binsect\\b", "inset")
             .replaceAll("\\bshift hey\\b", "shift a")
             .replaceAll("\\bshift day\\b", "shift d")
             .replaceAll("\\bcontrol are\\b", "control r")
             .replaceAll("\\bcontrol be\\b", "control b")
             .replaceAll("\\badd cute\\b", "add cube")
             .replaceAll("\\badd tube\\b", "add cube")
             .replaceAll("\\b(?:high court|eco|icon|i go|micro|eye)\\s*sphere\\b", "icosphere")
             .replaceAll("\\b(?:you v|uv|movie)\\s*(?:sphere|spear)\\b", "uv sphere")
             .replaceAll("\\bspear\\b", "sphere")
             .replaceAll("\\badd corn\\b", "add cone")
             .replaceAll("\\badd calendar\\b", "add cylinder")
             .replaceAll("\\bloop card\\b", "loop cut")
             .replaceAll("\\bloop cart\\b", "loop cut")
             .replaceAll("\\bsub divide\\b", "subdivide")
             .replaceAll("\\bselect phase\\b", "select face")
             .replaceAll("\\bphase mode\\b", "face mode")
             .replaceAll("\\bshade menu\\b", "shading")
             .replaceAll("\\bmodifier tab\\b", "go to modifiers")
             .replaceAll("\\bmaterial tab\\b", "go to materials")
             .replaceAll("\\buv tab\\b", "go to uv editing")
             .replaceAll("\\banimation tab\\b", "go to animation")
             .replaceAll("\\bshading tab\\b", "go to shading")
             .replaceAll("\\bmodelling\\b", "modeling")
             .replaceAll("\\binsert key frame\\b", "insert keyframe")
             .replaceAll("\\badd key frame\\b", "add keyframe")
             .replaceAll("\\bauto wait\\b", "automatic weights")
             .replaceAll("\\bauto weight\\b", "automatic weights")
             .replaceAll("\\bun wrap\\b", "unwrap")
             .replaceAll("\\bmark seem\\b", "mark seam")
             .replaceAll("\\bclear seem\\b", "clear seam")
             .replaceAll("\\barm chair\\b", "armature")
             .replaceAll("\\barm mature\\b", "armature")
             .replaceAll("\\b(?:ev|e v|easy)\\s+render\\b", "eevee render")
             .replaceAll("^(-?\\d+(?:\\.\\d+)?)\\s+degrees?$", "rotate $1")
             .replaceAll("\\bdegrees?\\b", "");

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
        t = t.replaceAll("\\s+", " ").trim();
        return t;
    }

    private static String errorLabel(int code) {
        switch (code) {
            case SpeechRecognizer.ERROR_NO_MATCH: return "No match";
            case SpeechRecognizer.ERROR_SPEECH_TIMEOUT: return "No speech";
            case SpeechRecognizer.ERROR_AUDIO: return "Mic busy";
            case SpeechRecognizer.ERROR_RECOGNIZER_BUSY: return "Mic busy";
            case SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS: return "Allow Mic";
            case SpeechRecognizer.ERROR_NETWORK:
            case SpeechRecognizer.ERROR_NETWORK_TIMEOUT: return "Need net/offline voice";
            case 11: return "Voice reconnecting";
            case 12:
            case 13: return "Enable English Voice";
            default: return "Mic error " + code;
        }
    }
}
