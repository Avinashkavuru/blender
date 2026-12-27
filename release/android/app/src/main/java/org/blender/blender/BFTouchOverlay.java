package org.blender.blender;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.util.DisplayMetrics;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.RelativeLayout;
import android.widget.TextView;

import com.google.mlkit.common.MlKitException;
import com.google.mlkit.common.model.DownloadConditions;
import com.google.mlkit.common.model.RemoteModelManager;
import com.google.mlkit.vision.digitalink.DigitalInkRecognition;
import com.google.mlkit.vision.digitalink.DigitalInkRecognitionModel;
import com.google.mlkit.vision.digitalink.DigitalInkRecognitionModelIdentifier;
import com.google.mlkit.vision.digitalink.DigitalInkRecognizer;
import com.google.mlkit.vision.digitalink.DigitalInkRecognizerOptions;
import com.google.mlkit.vision.digitalink.Ink;
import com.google.mlkit.vision.digitalink.RecognitionCandidate;

import java.util.List;

/**
 * Native Android overlay attached directly to SDLActivity's root RelativeLayout:
 *   - Compact floating toggle bar (KEYS + MIC) that never blocks Blender menus.
 *   - Google ML Kit Digital Ink offline handwriting canvas (CMD & TXT modes + candidates).
 *   - Left sticky modifiers (CTRL, SHIFT, ALT, TAB).
 *   - Dedicated low-vision Numpad + quick Blender shortcut tab.
 *   - On-demand offline Voice Commands with brief TTS feedback.
 */
public final class BFTouchOverlay implements BFVoiceController.Listener {
    private static final String TAG = "BFTouchOverlay";
    private static final long RECOGNIZE_DELAY_MS = 780L;

    private final Activity activity;
    private final Runnable enforceFullscreen;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final float density;

    private LinearLayout floatingBar;
    private TextView floatKeysBtn;
    private TextView floatMicBtn;
    private TextView floatStatusPill;

    private LinearLayout padContainer;
    private TextView tabDrawBtn;
    private TextView tabNumBtn;
    private TextView modeToggleBtn;
    private TextView ttsToggleBtn;
    private TextView statusTextView;
    private LinearLayout candidateRow;

    private TextView modCtrlBtn;
    private TextView modShiftBtn;
    private TextView modAltBtn;

    private FrameLayout contentHost;
    private LinearLayout drawPane;
    private LinearLayout numpadPane;
    private BFInkCanvasView inkCanvas;

    private boolean padVisible = false;
    private boolean showingNumpad = false;
    private boolean textInputMode = false; // false = CMD shortcuts, true = TXT typing/F3
    private boolean modCtrl = false;
    private boolean modShift = false;
    private boolean modAlt = false;

    private DigitalInkRecognitionModel mlModel;
    private DigitalInkRecognizer mlRecognizer;
    private boolean mlReady = false;
    private Ink pendingInk;
    private Runnable recognizeTask;

    private final BFVoiceController voiceController;

    public BFTouchOverlay(Activity activity, ViewGroup rootLayout, Runnable enforceFullscreen) {
        this.activity = activity;
        this.enforceFullscreen = enforceFullscreen;
        this.density = activity.getResources().getDisplayMetrics().density;
        this.voiceController = new BFVoiceController(activity, this);

        buildFloatingBar(rootLayout);
        buildPadPanel(rootLayout);
        initMlKitDigitalInk();
    }

    private int dp(int v) {
        return Math.round(v * density);
    }

    private GradientDrawable roundedBg(String hexColor, int radiusDp, String strokeHex) {
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(Color.parseColor(hexColor));
        gd.setCornerRadius(dp(radiusDp));
        if (strokeHex != null) {
            gd.setStroke(dp(1), Color.parseColor(strokeHex));
        }
        return gd;
    }

    private TextView makeBtn(String label, String bgHex, String textHex, int textSp, View.OnClickListener onClick) {
        TextView tv = new TextView(activity);
        tv.setText(label);
        tv.setTextColor(Color.parseColor(textHex));
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, textSp);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setGravity(Gravity.CENTER);
        tv.setBackground(roundedBg(bgHex, 8, "#454E61"));
        tv.setPadding(dp(8), dp(4), dp(8), dp(4));
        tv.setSingleLine(true);
        if (onClick != null) {
            tv.setOnClickListener(onClick);
        }
        return tv;
    }

    private void buildFloatingBar(ViewGroup rootLayout) {
        floatingBar = new LinearLayout(activity);
        floatingBar.setOrientation(LinearLayout.HORIZONTAL);
        floatingBar.setGravity(Gravity.CENTER_VERTICAL);
        floatingBar.setPadding(dp(4), dp(4), dp(4), dp(4));

        floatStatusPill = new TextView(activity);
        floatStatusPill.setTextColor(Color.parseColor("#FFF59D"));
        floatStatusPill.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        floatStatusPill.setTypeface(Typeface.DEFAULT_BOLD);
        floatStatusPill.setBackground(roundedBg("#CC1A1E26", 12, "#546078"));
        floatStatusPill.setPadding(dp(10), dp(5), dp(10), dp(5));
        floatStatusPill.setVisibility(View.GONE);
        LinearLayout.LayoutParams spLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        spLp.rightMargin = dp(6);
        floatingBar.addView(floatStatusPill, spLp);

        floatMicBtn = makeBtn("MIC", "#D9233042", "#FFFFFF", 13, v -> voiceController.toggleListening());
        LinearLayout.LayoutParams micLp = new LinearLayout.LayoutParams(dp(56), dp(36));
        micLp.rightMargin = dp(6);
        floatingBar.addView(floatMicBtn, micLp);

        floatKeysBtn = makeBtn("KEYS", "#E62A5C9A", "#FFFFFF", 13, v -> setPadVisible(!padVisible));
        LinearLayout.LayoutParams keysLp = new LinearLayout.LayoutParams(dp(64), dp(36));
        floatingBar.addView(floatKeysBtn, keysLp);

        RelativeLayout.LayoutParams lp = new RelativeLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.addRule(RelativeLayout.ALIGN_PARENT_BOTTOM);
        lp.addRule(RelativeLayout.ALIGN_PARENT_END);
        lp.rightMargin = dp(10);
        lp.bottomMargin = dp(38);
        rootLayout.addView(floatingBar, lp);
    }

    private void buildPadPanel(ViewGroup rootLayout) {
        DisplayMetrics dm = activity.getResources().getDisplayMetrics();
        int screenH = Math.min(dm.widthPixels, dm.heightPixels);
        int padH = Math.max(dp(185), Math.min(Math.round(screenH * 0.44f), dp(270)));

        padContainer = new LinearLayout(activity);
        padContainer.setOrientation(LinearLayout.VERTICAL);
        padContainer.setBackground(roundedBg("#EB12151B", 12, "#4B566B"));
        padContainer.setPadding(dp(6), dp(5), dp(6), dp(5));
        padContainer.setVisibility(View.GONE);
        padContainer.setClickable(true); // prevent touches passing through to 3D viewport

        // --- TOP TOOLBAR ---
        LinearLayout topBar = new LinearLayout(activity);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams topBarLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(36));
        topBarLp.bottomMargin = dp(5);

        tabDrawBtn = makeBtn("DRAW", "#2E6BC6", "#FFFFFF", 13, v -> showTab(false));
        tabNumBtn = makeBtn("NUMPAD", "#242A36", "#CFD8E6", 13, v -> showTab(true));
        modeToggleBtn = makeBtn("CMD", "#2E523A", "#C8F7D6", 12, v -> toggleInputMode());
        ttsToggleBtn = makeBtn("TTS", "#293140", "#B3E5FC", 12, v -> {
            voiceController.toggleSpeakEnabled();
            refreshTtsBtn();
        });

        statusTextView = new TextView(activity);
        statusTextView.setText("ML Kit: Initializing...");
        statusTextView.setTextColor(Color.parseColor("#FFD54F"));
        statusTextView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        statusTextView.setTypeface(Typeface.DEFAULT_BOLD);
        statusTextView.setSingleLine(true);
        statusTextView.setGravity(Gravity.CENTER_VERTICAL);
        statusTextView.setPadding(dp(8), 0, dp(6), 0);

        TextView undoBtn = makeBtn("UNDO", "#2B3240", "#FFFFFF", 12, v -> {
            BFKeyInjector.sendChord(KeyEvent.KEYCODE_Z, true, false, false);
            setStatus("✓ Undo (Ctrl+Z)");
        });
        TextView redoBtn = makeBtn("REDO", "#2B3240", "#FFFFFF", 12, v -> {
            BFKeyInjector.sendChord(KeyEvent.KEYCODE_Z, true, true, false);
            setStatus("✓ Redo (Ctrl+Shift+Z)");
        });
        TextView okBtn = makeBtn("OK", "#1E7E45", "#FFFFFF", 12, v -> {
            BFKeyInjector.sendKey(KeyEvent.KEYCODE_ENTER);
            setStatus("✓ Enter");
        });
        TextView escBtn = makeBtn("ESC", "#7A2E2E", "#FFFFFF", 12, v -> {
            BFKeyInjector.sendKey(KeyEvent.KEYCODE_ESCAPE);
            setStatus("✓ Escape");
        });
        TextView clrBtn = makeBtn("CLR", "#3A3122", "#FFD54F", 12, v -> {
            cancelPendingRecognize();
            inkCanvas.clearInk();
            candidateRow.removeAllViews();
            setStatus("Cleared");
        });
        TextView hideBtn = makeBtn("▼", "#353C4B", "#FFFFFF", 13, v -> setPadVisible(false));

        addFixed(topBar, tabDrawBtn, dp(66), dp(34), dp(4));
        addFixed(topBar, tabNumBtn, dp(76), dp(34), dp(4));
        addFixed(topBar, modeToggleBtn, dp(48), dp(34), dp(4));
        addFixed(topBar, ttsToggleBtn, dp(44), dp(34), dp(4));

        LinearLayout.LayoutParams stLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
        topBar.addView(statusTextView, stLp);

        addFixed(topBar, undoBtn, dp(54), dp(34), dp(4));
        addFixed(topBar, redoBtn, dp(54), dp(34), dp(4));
        addFixed(topBar, okBtn, dp(44), dp(34), dp(4));
        addFixed(topBar, escBtn, dp(46), dp(34), dp(4));
        addFixed(topBar, clrBtn, dp(46), dp(34), dp(4));
        addFixed(topBar, hideBtn, dp(38), dp(34), 0);

        padContainer.addView(topBar, topBarLp);

        // --- BODY: LEFT MODIFIERS + RIGHT CONTENT (DRAW / NUMPAD) ---
        LinearLayout body = new LinearLayout(activity);
        body.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams bodyLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);

        // Left modifier column (CTRL, SHIFT, ALT, TAB)
        LinearLayout modCol = new LinearLayout(activity);
        modCol.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams modColLp = new LinearLayout.LayoutParams(
            dp(68), ViewGroup.LayoutParams.MATCH_PARENT);
        modColLp.rightMargin = dp(6);

        modCtrlBtn = makeBtn("CTRL", "#232936", "#E0E6F0", 13, v -> {
            modCtrl = !modCtrl;
            refreshModifiers();
        });
        modShiftBtn = makeBtn("SHIFT", "#232936", "#E0E6F0", 13, v -> {
            modShift = !modShift;
            refreshModifiers();
        });
        modAltBtn = makeBtn("ALT", "#232936", "#E0E6F0", 13, v -> {
            modAlt = !modAlt;
            refreshModifiers();
        });
        TextView tabKeyBtn = makeBtn("TAB", "#2A394D", "#90CAF9", 13, v -> {
            BFKeyInjector.sendKey(KeyEvent.KEYCODE_TAB);
            setStatus("✓ Tab (Edit/Obj)");
        });

        addWeightedV(modCol, modCtrlBtn, dp(4));
        addWeightedV(modCol, modShiftBtn, dp(4));
        addWeightedV(modCol, modAltBtn, dp(4));
        addWeightedV(modCol, tabKeyBtn, 0);
        body.addView(modCol, modColLp);

        // Content host
        contentHost = new FrameLayout(activity);
        LinearLayout.LayoutParams hostLp = new LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
        body.addView(contentHost, hostLp);

        buildDrawPane();
        buildNumpadPane();
        contentHost.addView(drawPane);
        contentHost.addView(numpadPane);
        numpadPane.setVisibility(View.GONE);

        padContainer.addView(body, bodyLp);

        RelativeLayout.LayoutParams padLp = new RelativeLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, padH);
        padLp.addRule(RelativeLayout.ALIGN_PARENT_BOTTOM);
        padLp.leftMargin = dp(6);
        padLp.rightMargin = dp(6);
        padLp.bottomMargin = dp(4);
        rootLayout.addView(padContainer, padLp);
    }

    private void buildDrawPane() {
        drawPane = new LinearLayout(activity);
        drawPane.setOrientation(LinearLayout.VERTICAL);

        // Candidate bar (top of draw pane)
        candidateRow = new LinearLayout(activity);
        candidateRow.setOrientation(LinearLayout.HORIZONTAL);
        candidateRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams candLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(30));
        candLp.bottomMargin = dp(4);
        drawPane.addView(candidateRow, candLp);

        // Ink writing canvas
        inkCanvas = new BFInkCanvasView(activity);
        inkCanvas.setStrokeListener(new BFInkCanvasView.StrokeListener() {
            @Override
            public void onStrokeStarted() {
                cancelPendingRecognize();
            }

            @Override
            public void onStrokeFinished(Ink inkSnapshot) {
                pendingInk = inkSnapshot;
                scheduleRecognize();
            }
        });
        LinearLayout.LayoutParams cvLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        drawPane.addView(inkCanvas, cvLp);
    }

    private void buildNumpadPane() {
        numpadPane = new LinearLayout(activity);
        numpadPane.setOrientation(LinearLayout.VERTICAL);

        final String[][] labels = {
            {"7 Top",   "8 Up",    "9 Opp",   "/ Iso",   "F3 Srch", "DEL"},
            {"4 Left",  "5 Ortho", "6 Right", "+ In",    "1 Vtx",   "2 Edg"},
            {"1 Front", "2 Down",  "3 Side",  "- Out",   "3 Fac",   "A All"},
            {"0 Cam",   ". Aim",   "G Move",  "R Rot",   "S Scale", "E Ext"},
        };
        final int[][] codes = {
            {KeyEvent.KEYCODE_NUMPAD_7, KeyEvent.KEYCODE_NUMPAD_8, KeyEvent.KEYCODE_NUMPAD_9,
             KeyEvent.KEYCODE_NUMPAD_DIVIDE, KeyEvent.KEYCODE_F3, KeyEvent.KEYCODE_X},
            {KeyEvent.KEYCODE_NUMPAD_4, KeyEvent.KEYCODE_NUMPAD_5, KeyEvent.KEYCODE_NUMPAD_6,
             KeyEvent.KEYCODE_NUMPAD_ADD, KeyEvent.KEYCODE_1, KeyEvent.KEYCODE_2},
            {KeyEvent.KEYCODE_NUMPAD_1, KeyEvent.KEYCODE_NUMPAD_2, KeyEvent.KEYCODE_NUMPAD_3,
             KeyEvent.KEYCODE_NUMPAD_SUBTRACT, KeyEvent.KEYCODE_3, KeyEvent.KEYCODE_A},
            {KeyEvent.KEYCODE_NUMPAD_0, KeyEvent.KEYCODE_NUMPAD_DOT, KeyEvent.KEYCODE_G,
             KeyEvent.KEYCODE_R, KeyEvent.KEYCODE_S, KeyEvent.KEYCODE_E},
        };

        for (int r = 0; r < labels.length; r++) {
            LinearLayout row = new LinearLayout(activity);
            row.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
            if (r < labels.length - 1) rowLp.bottomMargin = dp(4);

            for (int c = 0; c < labels[r].length; c++) {
                final String lbl = labels[r][c];
                final int kc = codes[r][c];
                String bg = (c < 3) ? "#1F2633" : (c == 3 ? "#293345" : "#253A34");
                if ("DEL".equals(lbl)) bg = "#5C2626";
                TextView btn = makeBtn(lbl, bg, "#FFFFFF", 13, v -> {
                    BFKeyInjector.sendChord(kc, modCtrl, modShift, modAlt);
                    setStatus("✓ " + lbl);
                    clearModifiers();
                });
                LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
                if (c < labels[r].length - 1) bLp.rightMargin = dp(4);
                row.addView(btn, bLp);
            }
            numpadPane.addView(row, rowLp);
        }
    }

    private void initMlKitDigitalInk() {
        try {
            DigitalInkRecognitionModelIdentifier id =
                DigitalInkRecognitionModelIdentifier.fromLanguageTag("en-US");
            if (id == null) {
                setStatus("ML Kit: en-US model not found");
                return;
            }
            mlModel = DigitalInkRecognitionModel.builder(id).build();
            RemoteModelManager mgr = RemoteModelManager.getInstance();
            mgr.isModelDownloaded(mlModel)
                .addOnSuccessListener(downloaded -> {
                    if (Boolean.TRUE.equals(downloaded)) {
                        createRecognizer();
                    } else {
                        setStatus("ML Kit: Downloading offline ink model (~20MB)...");
                        DownloadConditions cond = new DownloadConditions.Builder().build();
                        mgr.download(mlModel, cond)
                            .addOnSuccessListener(unused -> createRecognizer())
                            .addOnFailureListener(e -> {
                                Log.e(TAG, "ML Kit download failed", e);
                                setStatus("ML Kit: Connect internet once to download ink model");
                            });
                    }
                })
                .addOnFailureListener(e -> {
                    Log.e(TAG, "ML Kit check failed", e);
                    setStatus("ML Kit init error");
                });
        } catch (MlKitException e) {
            Log.e(TAG, "ML Kit identifier error", e);
            setStatus("ML Kit error");
        }
    }

    private void createRecognizer() {
        try {
            mlRecognizer = DigitalInkRecognition.getClient(
                DigitalInkRecognizerOptions.builder(mlModel).build());
            mlReady = true;
            setStatus("ML Kit Ready (Offline) — Write shortcut");
        } catch (Throwable t) {
            Log.e(TAG, "Recognizer creation failed", t);
            setStatus("ML Kit recognizer error");
        }
    }

    private void cancelPendingRecognize() {
        if (recognizeTask != null) {
            handler.removeCallbacks(recognizeTask);
            recognizeTask = null;
        }
    }

    private void scheduleRecognize() {
        cancelPendingRecognize();
        recognizeTask = () -> {
            if (pendingInk == null) return;
            if (!mlReady || mlRecognizer == null) {
                setStatus("ML Kit still downloading... try again in a moment");
                return;
            }
            final Ink inkToRecognize = pendingInk;
            mlRecognizer.recognize(inkToRecognize)
                .addOnSuccessListener(result -> {
                    List<RecognitionCandidate> cands = result.getCandidates();
                    if (cands == null || cands.isEmpty()) {
                        setStatus("Could not read — try again");
                        inkCanvas.clearInk();
                        return;
                    }
                    String top = cands.get(0).getText().trim();
                    populateCandidateChips(cands);
                    dispatchRecognized(top);
                    inkCanvas.clearInk();
                })
                .addOnFailureListener(e -> {
                    Log.e(TAG, "Recognition error", e);
                    setStatus("Recognition failed");
                    inkCanvas.clearInk();
                });
        };
        handler.postDelayed(recognizeTask, RECOGNIZE_DELAY_MS);
    }

    private void populateCandidateChips(List<RecognitionCandidate> cands) {
        candidateRow.removeAllViews();
        TextView lbl = new TextView(activity);
        lbl.setText("Alt: ");
        lbl.setTextColor(Color.parseColor("#90A4AE"));
        lbl.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        candidateRow.addView(lbl);

        int limit = Math.min(4, cands.size());
        for (int i = 0; i < limit; i++) {
            final String candText = cands.get(i).getText().trim();
            if (candText.isEmpty()) continue;
            TextView chip = makeBtn(candText, i == 0 ? "#284B7A" : "#222936", "#FFFFFF", 12, v -> {
                // Re-send chosen alternative candidate
                dispatchRecognized(candText);
            });
            LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(28));
            cLp.rightMargin = dp(6);
            candidateRow.addView(chip, cLp);
        }
    }

    private void dispatchRecognized(String text) {
        if (text == null || text.trim().isEmpty()) return;
        if (textInputMode) {
            BFKeyInjector.sendText(text);
            setStatus("✓ Typed: " + text);
        } else {
            String sent = BFKeyInjector.sendCommandSequence(text, modCtrl, modShift, modAlt, false);
            if (!sent.isEmpty()) {
                setStatus("✓ Sent: " + sent);
                clearModifiers();
            } else {
                setStatus("Ignored: " + text);
            }
        }
    }

    private void toggleInputMode() {
        textInputMode = !textInputMode;
        if (textInputMode) {
            modeToggleBtn.setText("TXT");
            modeToggleBtn.setBackground(roundedBg("#5A3E1B", 8, "#FFCA28"));
            inkCanvas.setHintText("Text Mode (F3 Search / Rename): write any word...");
            setStatus("Text typing mode ON");
        } else {
            modeToggleBtn.setText("CMD");
            modeToggleBtn.setBackground(roundedBg("#2E523A", 8, "#66BB6A"));
            inkCanvas.setHintText("Write shortcuts: G, S, R, SX1.5, RZ45, Ctrl+R...");
            setStatus("Shortcut command mode ON");
        }
    }

    private void showTab(boolean numpad) {
        showingNumpad = numpad;
        drawPane.setVisibility(numpad ? View.GONE : View.VISIBLE);
        numpadPane.setVisibility(numpad ? View.VISIBLE : View.GONE);
        tabDrawBtn.setBackground(roundedBg(numpad ? "#242A36" : "#2E6BC6", 8, "#5A6A85"));
        tabNumBtn.setBackground(roundedBg(numpad ? "#2E6BC6" : "#242A36", 8, "#5A6A85"));
    }

    private void refreshModifiers() {
        modCtrlBtn.setBackground(roundedBg(modCtrl ? "#D97706" : "#232936", 8, modCtrl ? "#FDE68A" : "#454E61"));
        modShiftBtn.setBackground(roundedBg(modShift ? "#D97706" : "#232936", 8, modShift ? "#FDE68A" : "#454E61"));
        modAltBtn.setBackground(roundedBg(modAlt ? "#D97706" : "#232936", 8, modAlt ? "#FDE68A" : "#454E61"));
    }

    private void clearModifiers() {
        if (modCtrl || modShift || modAlt) {
            modCtrl = false;
            modShift = false;
            modAlt = false;
            refreshModifiers();
        }
    }

    private void refreshTtsBtn() {
        boolean on = voiceController.isSpeakEnabled();
        ttsToggleBtn.setText(on ? "TTS" : "MUTE");
        ttsToggleBtn.setBackground(roundedBg(on ? "#293140" : "#4A2525", 8, "#454E61"));
    }

    public void setPadVisible(boolean visible) {
        padVisible = visible;
        padContainer.setVisibility(visible ? View.VISIBLE : View.GONE);
        floatKeysBtn.setBackground(roundedBg(visible ? "#E61E7E45" : "#E62A5C9A", 8, "#5A6A85"));
        // Move floating toggle bar above pad when open, back to bottom corner when closed
        RelativeLayout.LayoutParams lp = (RelativeLayout.LayoutParams) floatingBar.getLayoutParams();
        if (lp != null) {
            lp.bottomMargin = visible ? (padContainer.getLayoutParams().height + dp(8)) : dp(38);
            floatingBar.setLayoutParams(lp);
        }
        if (enforceFullscreen != null) {
            handler.postDelayed(enforceFullscreen, 120);
        }
    }

    private void setStatus(String msg) {
        handler.post(() -> {
            if (statusTextView != null) {
                statusTextView.setText(msg);
            }
            if (!padVisible && floatStatusPill != null && msg != null && !msg.isEmpty()) {
                floatStatusPill.setText(msg);
                floatStatusPill.setVisibility(View.VISIBLE);
                handler.removeCallbacks(hideFloatStatusTask);
                handler.postDelayed(hideFloatStatusTask, 3200);
            }
        });
    }

    private final Runnable hideFloatStatusTask = () -> {
        if (floatStatusPill != null) {
            floatStatusPill.setVisibility(View.GONE);
        }
    };

    private static void addFixed(LinearLayout parent, View child, int w, int h, int rightMargin) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(w, h);
        lp.rightMargin = rightMargin;
        parent.addView(child, lp);
    }

    private static void addWeightedV(LinearLayout parent, View child, int bottomMargin) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        lp.bottomMargin = bottomMargin;
        parent.addView(child, lp);
    }

    @Override
    public void onVoiceStateChanged(boolean listening, String statusText) {
        handler.post(() -> {
            floatMicBtn.setText(listening ? "STOP" : "MIC");
            floatMicBtn.setBackground(roundedBg(listening ? "#E6C62828" : "#D9233042", 8, listening ? "#FF8A80" : "#454E61"));
            setStatus(statusText);
        });
    }

    @Override
    public void onToggleKeyboardRequested(boolean open) {
        handler.post(() -> setPadVisible(open));
    }

    public void onRequestPermissionsResult(int requestCode, int[] grantResults) {
        boolean granted = grantResults != null && grantResults.length > 0 && grantResults[0] == android.content.pm.PackageManager.PERMISSION_GRANTED;
        voiceController.onPermissionResult(requestCode, granted);
    }

    public void destroy() {
        cancelPendingRecognize();
        voiceController.destroy();
        if (mlRecognizer != null) {
            try { mlRecognizer.close(); } catch (Throwable ignored) {}
            mlRecognizer = null;
        }
    }
}
