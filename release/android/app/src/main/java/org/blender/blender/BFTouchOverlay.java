package org.blender.blender;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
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
import android.view.MotionEvent;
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
import com.google.mlkit.vision.digitalink.RecognitionContext;
import com.google.mlkit.vision.digitalink.WritingArea;

import org.libsdl.app.SDLActivity;

import java.util.List;

/**
 * V12 Bridge-Powered Gboard-Style Overlay for Blender 5.3 Android:
 *   - Keeps the loved V11 Gboard layout + draggable top-left KEYS button + bordered canvas!
 *   - Routes ALL shortcuts, multi-letter transforms (SX9, SZ5, RZ45), and Numpad keys
 *     through BFBlenderBridge -> bf_native_bridge.py (100% cursor-independent, exact math,
 *     full Blender toolbar tool sync, zero stuck modal!).
 *   - Smart multi-candidate OCR: scans top 5 ML Kit candidates + fixes SXS->SX5 / 5x5->SX5!
 *   - Tapping an Alt candidate chip in CMD mode after a wrong transform (e.g. SX1 -> SX9)
 *     automatically undoes the wrong transform first and applies the tapped chip!
 *   - SPACE in CMD mode only sends pending ink (never accidentally plays Timeline animation!).
 *   - Continuous MIC listening stays ON until user taps STOP!
 */
public final class BFTouchOverlay implements BFVoiceController.Listener, SDLActivity.BFTextInputHook {
    private static final String TAG = "BFTouchOverlay";
    private static final String PREFS_NAME = "bf_touch_overlay_prefs_v11";
    private static final String KEY_PAD_HEIGHT_PX = "pad_height_px";
    private static final String KEY_KEYS_X = "keys_btn_x";
    private static final String KEY_KEYS_Y = "keys_btn_y";

    private static final long CMD_RECOGNIZE_DELAY_MS = 1150L;
    private static final long TXT_RECOGNIZE_DELAY_MS = 1050L;

    private final Activity activity;
    private final Runnable enforceFullscreen;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final SharedPreferences prefs;
    private final float density;
    private final int screenW;
    private final int screenH;

    private TextView floatingKeysBtn;

    private LinearLayout padContainer;
    private TextView modeToggleBtn;
    private LinearLayout candidateStrip;
    private TextView statusTextView;
    private TextView dockToggleBtn;
    private TextView padMicBtn;

    private TextView modCtrlBtn;
    private TextView modShiftBtn;
    private TextView modAltBtn;

    private FrameLayout contentHost;
    private BFInkCanvasView inkCanvas;
    private LinearLayout numpadPane;

    private TextView numToggleBtn;
    private TextView spaceBarBtn;
    private TextView bkspBtn;
    private TextView enterBtn;

    private boolean padVisible = false;
    private boolean dockedAtTop = false;
    private boolean autoOpenedForTextInput = false;
    private boolean showingNumpad = false;
    private boolean textInputMode = false;
    private boolean modCtrl = false;
    private boolean modShift = false;
    private boolean modAlt = false;

    private String currentWordBuffer = "";
    private int lastCommittedChunkLen = 0;
    private long lastTransformAppliedMs = 0L;

    private DigitalInkRecognitionModel mlModel;
    private DigitalInkRecognizer mlRecognizer;
    private boolean mlReady = false;
    private Ink pendingInk;
    private Runnable recognizeTask;

    private final BFVoiceController voiceController;
    private final Runnable clearStatusTask = this::clearTransientStatus;

    public BFTouchOverlay(Activity activity, ViewGroup rootLayout, Runnable enforceFullscreen) {
        this.activity = activity;
        this.enforceFullscreen = enforceFullscreen;
        this.prefs = activity.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        DisplayMetrics dm = activity.getResources().getDisplayMetrics();
        this.density = dm.density;
        this.screenW = Math.max(dm.widthPixels, dm.heightPixels);
        this.screenH = Math.min(dm.widthPixels, dm.heightPixels);

        BFBlenderBridge.init(activity);
        this.voiceController = new BFVoiceController(activity, this);

        buildTopLeftKeysButton(rootLayout);
        buildPadPanel(rootLayout);
        SDLActivity.bfTextInputHook = this;
        initMlKitDigitalInk();
    }

    private void clearTransientStatus() {
        boolean isListeningNow = voiceController != null && voiceController.isListening();
        if (statusTextView != null && !isListeningNow) {
            statusTextView.setText("");
            statusTextView.setVisibility(View.GONE);
        }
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
        tv.setBackground(roundedBg(bgHex, 7, "#475569"));
        tv.setPadding(dp(6), dp(2), dp(6), dp(2));
        tv.setSingleLine(true);
        if (onClick != null) {
            tv.setOnClickListener(onClick);
        }
        return tv;
    }

    private void buildTopLeftKeysButton(ViewGroup rootLayout) {
        floatingKeysBtn = makeBtn("KEYS", "#EB2563EB", "#FFFFFF", 12, null);

        int defaultX = dp(38);
        int defaultY = dp(28);
        int savedX = prefs.getInt(KEY_KEYS_X, defaultX);
        int savedY = prefs.getInt(KEY_KEYS_Y, defaultY);
        savedX = Math.max(dp(2), Math.min(savedX, screenW - dp(64)));
        savedY = Math.max(dp(2), Math.min(savedY, screenH - dp(36)));

        RelativeLayout.LayoutParams lp = new RelativeLayout.LayoutParams(dp(54), dp(26));
        lp.leftMargin = savedX;
        lp.topMargin = savedY;
        rootLayout.addView(floatingKeysBtn, lp);

        floatingKeysBtn.setOnTouchListener(new View.OnTouchListener() {
            float downRawX, downRawY;
            int startLeft, startTop;
            boolean dragged;

            @Override
            public boolean onTouch(View v, MotionEvent event) {
                RelativeLayout.LayoutParams cur = (RelativeLayout.LayoutParams) floatingKeysBtn.getLayoutParams();
                switch (event.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        downRawX = event.getRawX();
                        downRawY = event.getRawY();
                        startLeft = cur.leftMargin;
                        startTop = cur.topMargin;
                        dragged = false;
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        float dx = event.getRawX() - downRawX;
                        float dy = event.getRawY() - downRawY;
                        if (Math.hypot(dx, dy) > dp(8)) {
                            dragged = true;
                        }
                        if (dragged) {
                            cur.leftMargin = Math.max(dp(2), Math.min(Math.round(startLeft + dx), screenW - dp(64)));
                            cur.topMargin = Math.max(dp(2), Math.min(Math.round(startTop + dy), screenH - dp(36)));
                            floatingKeysBtn.setLayoutParams(cur);
                        }
                        return true;
                    case MotionEvent.ACTION_UP:
                        if (dragged) {
                            prefs.edit()
                                .putInt(KEY_KEYS_X, cur.leftMargin)
                                .putInt(KEY_KEYS_Y, cur.topMargin)
                                .apply();
                        } else {
                            autoOpenedForTextInput = false;
                            setPadVisible(true);
                        }
                        return true;
                }
                return false;
            }
        });
    }

    private void buildPadPanel(ViewGroup rootLayout) {
        final int minPadH = dp(170);
        final int maxPadH = Math.max(dp(240), Math.round(screenH * 0.66f));
        int defaultPadH = Math.max(dp(205), Math.min(Math.round(screenH * 0.48f), dp(270)));
        int savedPadH = Math.max(minPadH, Math.min(prefs.getInt(KEY_PAD_HEIGHT_PX, defaultPadH), maxPadH));

        padContainer = new LinearLayout(activity);
        padContainer.setOrientation(LinearLayout.VERTICAL);
        padContainer.setBackground(roundedBg("#F011151E", 11, "#475569"));
        padContainer.setPadding(dp(6), dp(2), dp(6), dp(5));
        padContainer.setVisibility(View.GONE);
        padContainer.setClickable(true);

        // --- 1. DRAG-RESIZE HANDLE ---
        FrameLayout dragStrip = new FrameLayout(activity);
        LinearLayout.LayoutParams dragLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(14));
        final View handleBar = new View(activity);
        handleBar.setBackground(roundedBg("#7B89A3", 3, null));
        FrameLayout.LayoutParams hbLp = new FrameLayout.LayoutParams(dp(58), dp(4));
        hbLp.gravity = Gravity.CENTER;
        dragStrip.addView(handleBar, hbLp);
        padContainer.addView(dragStrip, dragLp);

        dragStrip.setOnTouchListener(new View.OnTouchListener() {
            float downRawY;
            int startHeight;

            @Override
            public boolean onTouch(View v, MotionEvent event) {
                RelativeLayout.LayoutParams cur = (RelativeLayout.LayoutParams) padContainer.getLayoutParams();
                switch (event.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        downRawY = event.getRawY();
                        startHeight = cur.height;
                        handleBar.setBackground(roundedBg("#FFD54F", 3, null));
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        float dy = dockedAtTop ? (event.getRawY() - downRawY) : (downRawY - event.getRawY());
                        int newH = Math.max(minPadH, Math.min(Math.round(startHeight + dy), maxPadH));
                        if (newH != cur.height) {
                            cur.height = newH;
                            padContainer.setLayoutParams(cur);
                        }
                        return true;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        handleBar.setBackground(roundedBg("#7B89A3", 3, null));
                        prefs.edit().putInt(KEY_PAD_HEIGHT_PX, cur.height).apply();
                        return true;
                }
                return false;
            }
        });

        // --- 2. GBOARD-STYLE TOP BAR ---
        LinearLayout topBar = new LinearLayout(activity);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams topBarLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(31));
        topBarLp.bottomMargin = dp(4);

        modeToggleBtn = makeBtn("CMD", "#2E523A", "#C8F7D6", 12, v -> setTextInputMode(!textInputMode, true));

        LinearLayout centerSlot = new LinearLayout(activity);
        centerSlot.setOrientation(LinearLayout.HORIZONTAL);
        centerSlot.setGravity(Gravity.CENTER_VERTICAL);

        candidateStrip = new LinearLayout(activity);
        candidateStrip.setOrientation(LinearLayout.HORIZONTAL);
        candidateStrip.setGravity(Gravity.CENTER_VERTICAL);
        centerSlot.addView(candidateStrip, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT));

        statusTextView = new TextView(activity);
        statusTextView.setText("");
        statusTextView.setTextColor(Color.parseColor("#FFD54F"));
        statusTextView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        statusTextView.setTypeface(Typeface.DEFAULT_BOLD);
        statusTextView.setSingleLine(true);
        statusTextView.setGravity(Gravity.CENTER_VERTICAL);
        statusTextView.setPadding(dp(8), 0, dp(4), 0);
        statusTextView.setVisibility(View.GONE);
        centerSlot.addView(statusTextView, new LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));

        dockToggleBtn = makeBtn("⬆", "#253042", "#93C5FD", 13, v -> toggleDockPosition());
        padMicBtn = makeBtn("MIC", "#233042", "#FFFFFF", 12, v -> voiceController.toggleListening());
        padMicBtn.setOnLongClickListener(v -> {
            voiceController.toggleSpeakEnabled();
            return true;
        });
        TextView hideBtn = makeBtn("▼", "#353C4B", "#FFFFFF", 13, v -> {
            autoOpenedForTextInput = false;
            setPadVisible(false);
        });

        addFixed(topBar, modeToggleBtn, dp(48), dp(30), dp(6));
        topBar.addView(centerSlot, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        addFixed(topBar, dockToggleBtn, dp(38), dp(30), dp(4));
        addFixed(topBar, padMicBtn, dp(50), dp(30), dp(4));
        addFixed(topBar, hideBtn, dp(38), dp(30), 0);
        padContainer.addView(topBar, topBarLp);

        // --- 3. MIDDLE BODY: LEFT MODIFIERS + BORDERED WRITING CANVAS / NUMPAD ---
        LinearLayout body = new LinearLayout(activity);
        body.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams bodyLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        bodyLp.bottomMargin = dp(4);

        LinearLayout modCol = new LinearLayout(activity);
        modCol.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams modColLp = new LinearLayout.LayoutParams(
            dp(54), ViewGroup.LayoutParams.MATCH_PARENT);
        modColLp.rightMargin = dp(6);

        modCtrlBtn = makeBtn("CTRL", "#232936", "#E0E6F0", 11, v -> {
            modCtrl = !modCtrl;
            refreshModifiers();
        });
        modShiftBtn = makeBtn("SHIFT", "#232936", "#E0E6F0", 11, v -> {
            modShift = !modShift;
            refreshModifiers();
        });
        modAltBtn = makeBtn("ALT", "#232936", "#E0E6F0", 11, v -> {
            modAlt = !modAlt;
            refreshModifiers();
        });
        TextView tabKeyBtn = makeBtn("TAB", "#26364A", "#90CAF9", 11, v -> {
            BFKeyInjector.executeShortcut("TAB", false, false, false);
            flashStatus("✓ Tab");
        });
        TextView escKeyBtn = makeBtn("ESC", "#5F2424", "#FECACA", 11, v -> {
            cancelPendingRecognize();
            inkCanvas.clearInk();
            BFKeyInjector.sendKey(KeyEvent.KEYCODE_ESCAPE);
            flashStatus("✓ ESC");
        });

        addWeightedV(modCol, modCtrlBtn, dp(3));
        addWeightedV(modCol, modShiftBtn, dp(3));
        addWeightedV(modCol, modAltBtn, dp(3));
        addWeightedV(modCol, tabKeyBtn, dp(3));
        addWeightedV(modCol, escKeyBtn, 0);
        body.addView(modCol, modColLp);

        contentHost = new FrameLayout(activity);
        body.addView(contentHost, new LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));

        buildInkCanvas();
        buildNumpadPane();
        contentHost.addView(inkCanvas, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        contentHost.addView(numpadPane, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        numpadPane.setVisibility(View.GONE);

        padContainer.addView(body, bodyLp);

        // --- 4. GBOARD-STYLE BOTTOM ROW ---
        LinearLayout bottomBar = new LinearLayout(activity);
        bottomBar.setOrientation(LinearLayout.HORIZONTAL);
        bottomBar.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams botLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(34));

        numToggleBtn = makeBtn("123", "#253042", "#E2E8F0", 13, v -> showTab(!showingNumpad));
        spaceBarBtn = makeBtn("SEND / SPACE", "#222938", "#CBD5E1", 12, v -> handleSpacePressed());

        bkspBtn = makeBtn("⌫", "#2B3240", "#FFFFFF", 15, v -> {
            if (inkCanvas.hasStrokes()) {
                cancelPendingRecognize();
                inkCanvas.clearInk();
                flashStatus("Cleared ink");
            } else {
                BFKeyInjector.sendBackspace(1);
                if (!currentWordBuffer.isEmpty()) {
                    currentWordBuffer = currentWordBuffer.substring(0, currentWordBuffer.length() - 1);
                }
                if (lastCommittedChunkLen > 0) lastCommittedChunkLen--;
            }
        });
        bkspBtn.setOnLongClickListener(v -> {
            cancelPendingRecognize();
            inkCanvas.clearInk();
            currentWordBuffer = "";
            lastCommittedChunkLen = 0;
            BFKeyInjector.sendClearTextField();
            flashStatus("Field Cleared");
            return true;
        });

        enterBtn = makeBtn("↵", "#1E6F43", "#FFFFFF", 16, v -> handleEnterPressed());

        addFixed(bottomBar, numToggleBtn, dp(72), dp(33), dp(6));
        LinearLayout.LayoutParams spLp = new LinearLayout.LayoutParams(0, dp(33), 1f);
        spLp.rightMargin = dp(6);
        bottomBar.addView(spaceBarBtn, spLp);
        addFixed(bottomBar, bkspBtn, dp(64), dp(33), dp(6));
        addFixed(bottomBar, enterBtn, dp(68), dp(33), 0);

        padContainer.addView(bottomBar, botLp);

        RelativeLayout.LayoutParams padLp = new RelativeLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, savedPadH);
        padLp.addRule(RelativeLayout.ALIGN_PARENT_BOTTOM);
        padLp.leftMargin = dp(56);
        padLp.rightMargin = dp(6);
        padLp.bottomMargin = dp(4);
        rootLayout.addView(padContainer, padLp);
    }

    private void buildInkCanvas() {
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
        final String[][] actions = {
            {"N:7", "N:8", "N:9", "N:/", "K:F3", "K:X"},
            {"N:4", "N:5", "N:6", "N:+", "K:1",  "K:2"},
            {"N:1", "N:2", "N:3", "N:-", "K:3",  "K:A"},
            {"N:0", "N:.", "K:G", "K:R", "K:S",  "K:E"},
        };
        final int[][] fallbacks = {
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
                final String act = actions[r][c];
                final int fb = fallbacks[r][c];
                String bg = (c < 3) ? "#1F2633" : (c == 3 ? "#293345" : "#253A34");
                if ("DEL".equals(lbl)) bg = "#5C2626";
                TextView btn = makeBtn(lbl, bg, "#FFFFFF", 12, v -> {
                    if (act.startsWith("N:")) {
                        BFKeyInjector.executeNumpad(act.substring(2), modCtrl, fb);
                    } else {
                        BFKeyInjector.executeShortcut(act.substring(2), modCtrl, modShift, modAlt);
                    }
                    flashStatus("✓ " + lbl);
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

    private void toggleDockPosition() {
        dockedAtTop = !dockedAtTop;
        RelativeLayout.LayoutParams lp = (RelativeLayout.LayoutParams) padContainer.getLayoutParams();
        if (lp != null) {
            if (dockedAtTop) {
                lp.removeRule(RelativeLayout.ALIGN_PARENT_BOTTOM);
                lp.addRule(RelativeLayout.ALIGN_PARENT_TOP);
                lp.topMargin = dp(28);
                lp.bottomMargin = 0;
                dockToggleBtn.setText("⬇");
                flashStatus("Keyboard Top (Timeline visible)");
            } else {
                lp.removeRule(RelativeLayout.ALIGN_PARENT_TOP);
                lp.addRule(RelativeLayout.ALIGN_PARENT_BOTTOM);
                lp.topMargin = 0;
                lp.bottomMargin = dp(4);
                dockToggleBtn.setText("⬆");
                flashStatus("Keyboard Bottom");
            }
            padContainer.setLayoutParams(lp);
        }
    }

    private void handleSpacePressed() {
        if (inkCanvas.hasStrokes() && pendingInk != null) {
            final boolean appendSpace = textInputMode;
            cancelPendingRecognize();
            recognizeNow(pendingInk, appendSpace, false);
            return;
        }
        if (textInputMode) {
            BFKeyInjector.sendText(" ");
            currentWordBuffer = "";
            lastCommittedChunkLen = 0;
        } else {
            // In CMD mode, do NOT send KEYCODE_SPACE (that accidentally starts Timeline animation!)
            flashStatus("Write shortcut first");
        }
    }

    private void handleEnterPressed() {
        if (inkCanvas.hasStrokes() && pendingInk != null) {
            cancelPendingRecognize();
            recognizeNow(pendingInk, false, true);
            return;
        }
        currentWordBuffer = "";
        lastCommittedChunkLen = 0;
        BFKeyInjector.sendKey(KeyEvent.KEYCODE_ENTER);
        flashStatus("✓ Enter");
    }

    @Override
    public boolean onShowTextInput() {
        handler.post(() -> {
            if (!padVisible) {
                autoOpenedForTextInput = true;
                setPadVisible(true);
            }
            showTab(false);
            setTextInputMode(true, false);
            currentWordBuffer = "";
            lastCommittedChunkLen = 0;
        });
        return true;
    }

    @Override
    public void onHideTextInput() {
        handler.post(() -> {
            currentWordBuffer = "";
            lastCommittedChunkLen = 0;
            if (textInputMode) {
                setTextInputMode(false, false);
            }
            if (autoOpenedForTextInput) {
                autoOpenedForTextInput = false;
                setPadVisible(false);
            }
        });
    }

    private void initMlKitDigitalInk() {
        try {
            DigitalInkRecognitionModelIdentifier id =
                DigitalInkRecognitionModelIdentifier.fromLanguageTag("en-US");
            if (id == null) return;
            mlModel = DigitalInkRecognitionModel.builder(id).build();
            RemoteModelManager mgr = RemoteModelManager.getInstance();
            mgr.isModelDownloaded(mlModel)
                .addOnSuccessListener(downloaded -> {
                    if (Boolean.TRUE.equals(downloaded)) {
                        createRecognizer();
                    } else {
                        flashStatus("Downloading ink model...");
                        DownloadConditions cond = new DownloadConditions.Builder().build();
                        mgr.download(mlModel, cond)
                            .addOnSuccessListener(unused -> createRecognizer())
                            .addOnFailureListener(e -> {
                                Log.e(TAG, "ML Kit download failed", e);
                                flashStatus("Connect net once for ink model");
                            });
                    }
                })
                .addOnFailureListener(e -> Log.e(TAG, "ML Kit check failed", e));
        } catch (MlKitException e) {
            Log.e(TAG, "ML Kit identifier error", e);
        }
    }

    private void createRecognizer() {
        try {
            mlRecognizer = DigitalInkRecognition.getClient(
                DigitalInkRecognizerOptions.builder(mlModel).build());
            mlReady = true;
        } catch (Throwable t) {
            Log.e(TAG, "Recognizer creation failed", t);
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
        long delay = textInputMode ? TXT_RECOGNIZE_DELAY_MS : CMD_RECOGNIZE_DELAY_MS;
        recognizeTask = () -> {
            if (pendingInk != null) {
                recognizeNow(pendingInk, false, false);
            }
        };
        handler.postDelayed(recognizeTask, delay);
    }

    private void recognizeNow(final Ink inkToRecognize, final boolean appendSpaceAfter, final boolean sendEnterAfter) {
        if (!mlReady || mlRecognizer == null) {
            flashStatus("Ink model loading...");
            return;
        }
        pendingInk = null;
        float cw = Math.max(100f, inkCanvas.getWidth());
        float ch = Math.max(80f, inkCanvas.getHeight());
        String preCtx = textInputMode ? currentWordBuffer : "";

        RecognitionContext ctx = RecognitionContext.builder()
            .setPreContext(preCtx)
            .setWritingArea(new WritingArea(cw, ch))
            .build();

        mlRecognizer.recognize(inkToRecognize, ctx)
            .addOnSuccessListener(result -> {
                List<RecognitionCandidate> cands = result.getCandidates();
                inkCanvas.clearInk();
                if (cands == null || cands.isEmpty()) {
                    return;
                }
                String chosen = pickBestCandidate(cands);
                populateCandidateChips(cands);
                dispatchRecognized(chosen, false);

                if (appendSpaceAfter && textInputMode) {
                    handler.postDelayed(() -> {
                        BFKeyInjector.sendText(" ");
                        currentWordBuffer = "";
                        lastCommittedChunkLen = 0;
                    }, 90);
                }
                if (sendEnterAfter && textInputMode) {
                    handler.postDelayed(() -> {
                        BFKeyInjector.sendKey(KeyEvent.KEYCODE_ENTER);
                        currentWordBuffer = "";
                        lastCommittedChunkLen = 0;
                    }, 150);
                }
            })
            .addOnFailureListener(e -> {
                Log.e(TAG, "Recognition error", e);
                inkCanvas.clearInk();
            });
    }

    /**
     * Smart multi-candidate selector for CMD mode:
     *   1. Checks top 5 candidates for a clean exact transform (e.g. SX5, SX9, RZ45, GZ-2).
     *   2. Automatically fixes SXS -> SX5, 5x5 -> SX5, SXD -> SX0 via sanitizeCmdCandidate().
     *   3. Resolves single-letter '5' -> 'S' (Scale) when candidate #2 is 'S'/'s'.
     */
    private String pickBestCandidate(List<RecognitionCandidate> cands) {
        String top = cands.get(0).getText().trim();
        if (textInputMode) {
            return top;
        }

        // Single-char S vs 5 fix
        if ("5".equals(top) && cands.size() > 1) {
            String second = cands.get(1).getText().trim();
            if ("S".equalsIgnoreCase(second)) {
                return "S";
            }
        }

        // Multi-character CMD input: prefer first candidate that parses as a valid exact transform!
        if (top.length() >= 2) {
            int limit = Math.min(5, cands.size());
            // Pass 1: exact un-mutated transform match among top 5
            for (int i = 0; i < limit; i++) {
                String t = cands.get(i).getText().trim().replaceAll("\\s+", "").toUpperCase();
                if (BFKeyInjector.parseExactTransform(t) != null && t.equals(BFKeyInjector.sanitizeCmdCandidate(t))) {
                    return t;
                }
            }
            // Pass 2: sanitized transform match (e.g. SXS -> SX5, 5x5 -> SX5)
            for (int i = 0; i < limit; i++) {
                String raw = cands.get(i).getText().trim();
                BFKeyInjector.ParsedTransform pt = BFKeyInjector.parseExactTransform(raw);
                if (pt != null) {
                    return pt.displayLabel;
                }
            }
        }
        return top;
    }

    private void populateCandidateChips(List<RecognitionCandidate> cands) {
        candidateStrip.removeAllViews();
        int limit = Math.min(3, cands.size());
        for (int i = 0; i < limit; i++) {
            final String rawText = cands.get(i).getText().trim();
            if (rawText.isEmpty()) continue;
            final String display = textInputMode ? rawText : BFKeyInjector.sanitizeCmdCandidate(rawText);
            TextView chip = makeBtn(display, i == 0 ? "#254E8A" : "#1E2534", "#FFFFFF", 11, v -> {
                dispatchRecognized(display, true);
            });
            LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(26));
            cLp.rightMargin = dp(4);
            candidateStrip.addView(chip, cLp);
        }
    }

    private void dispatchRecognized(String text, boolean fromAltChip) {
        if (text == null || text.trim().isEmpty()) return;
        String clean = text.trim();

        if (textInputMode) {
            if (fromAltChip && lastCommittedChunkLen > 0) {
                BFKeyInjector.replaceLastText(lastCommittedChunkLen, clean);
                if (currentWordBuffer.length() >= lastCommittedChunkLen) {
                    currentWordBuffer = currentWordBuffer.substring(0, currentWordBuffer.length() - lastCommittedChunkLen) + clean;
                } else {
                    currentWordBuffer = clean;
                }
            } else {
                BFKeyInjector.sendText(clean);
                currentWordBuffer = currentWordBuffer + clean;
            }
            lastCommittedChunkLen = clean.length();
            return;
        }

        // CMD mode:
        // 1. Exact Multi-Letter Transform (e.g. SX9, SZ5, SY-1.5, RZ45, GZ2) -> Blender Python Bridge!
        BFKeyInjector.ParsedTransform pt = BFKeyInjector.parseExactTransform(clean);
        if (pt != null && !modCtrl && !modShift && !modAlt) {
            boolean undoPrevFirst = fromAltChip && (System.currentTimeMillis() - lastTransformAppliedMs) < 10000L;
            if (undoPrevFirst) {
                BFBlenderBridge.sendSimple("undo");
                handler.postDelayed(() -> {
                    BFKeyInjector.executeTransform(pt.op, pt.axis, pt.value);
                    lastTransformAppliedMs = System.currentTimeMillis();
                    flashStatus("✓ " + pt.displayLabel);
                }, 90);
            } else {
                BFKeyInjector.executeTransform(pt.op, pt.axis, pt.value);
                lastTransformAppliedMs = System.currentTimeMillis();
                flashStatus("✓ " + pt.displayLabel);
            }
            return;
        }

        // 2. Single-Letter Blender Shortcut (G, R, S, W, N, T, X, Z, Ctrl+R, Shift+A, etc.) -> Tool-Synced Bridge!
        String norm = BFKeyInjector.sanitizeCmdCandidate(clean);
        if (BFKeyInjector.isSingleKey(norm)) {
            String sent = BFKeyInjector.executeShortcut(norm, modCtrl, modShift, modAlt);
            if (!sent.isEmpty()) {
                flashStatus("✓ " + sent);
                clearModifiers();
            }
            return;
        }

        // 3. Natural command word written in CMD mode (e.g. "Add cube", "Undo", "Wireframe")
        if (voiceController.tryExecuteNaturalCommand(clean, false)) {
            clearModifiers();
            return;
        }

        flashStatus("Tap TXT for: " + clean);
    }

    private void setTextInputMode(boolean txtMode, boolean showToast) {
        textInputMode = txtMode;
        currentWordBuffer = "";
        lastCommittedChunkLen = 0;
        inkCanvas.setTxtModeVisual(txtMode);
        if (textInputMode) {
            modeToggleBtn.setText("TXT");
            modeToggleBtn.setBackground(roundedBg("#92400E", 7, "#FCD34D"));
            inkCanvas.setHintText("TXT Mode — write words (Res -> olu -> tion) • SPACE for next word");
            spaceBarBtn.setText("SPACE");
            if (showToast) flashStatus("TXT Mode");
        } else {
            modeToggleBtn.setText("CMD");
            modeToggleBtn.setBackground(roundedBg("#2E523A", 7, "#66BB6A"));
            inkCanvas.setHintText("CMD Mode — G, R, S, N, T, SX9, SZ5, RZ45, Ctrl+R");
            spaceBarBtn.setText("SEND");
            if (showToast) flashStatus("CMD Mode");
        }
    }

    private void showTab(boolean numpad) {
        showingNumpad = numpad;
        inkCanvas.setVisibility(numpad ? View.GONE : View.VISIBLE);
        numpadPane.setVisibility(numpad ? View.VISIBLE : View.GONE);
        numToggleBtn.setText(numpad ? "ABC" : "123");
        numToggleBtn.setBackground(roundedBg(numpad ? "#2563EB" : "#253042", 7, "#60A5FA"));
    }

    private void refreshModifiers() {
        modCtrlBtn.setBackground(roundedBg(modCtrl ? "#D97706" : "#232936", 7, modCtrl ? "#FDE68A" : "#475569"));
        modShiftBtn.setBackground(roundedBg(modShift ? "#D97706" : "#232936", 7, modShift ? "#FDE68A" : "#475569"));
        modAltBtn.setBackground(roundedBg(modAlt ? "#D97706" : "#232936", 7, modAlt ? "#FDE68A" : "#475569"));
    }

    private void clearModifiers() {
        if (modCtrl || modShift || modAlt) {
            modCtrl = false;
            modShift = false;
            modAlt = false;
            refreshModifiers();
        }
    }

    public void setPadVisible(boolean visible) {
        padVisible = visible;
        padContainer.setVisibility(visible ? View.VISIBLE : View.GONE);
        floatingKeysBtn.setVisibility(visible ? View.GONE : View.VISIBLE);
        if (!visible) {
            cancelPendingRecognize();
            inkCanvas.clearInk();
            candidateStrip.removeAllViews();
            // Prevent getting accidentally trapped in TXT mode when re-opening keyboard!
            if (textInputMode && !autoOpenedForTextInput) {
                setTextInputMode(false, false);
            }
        }
        if (enforceFullscreen != null) {
            handler.postDelayed(enforceFullscreen, 120);
        }
    }

    private void flashStatus(String msg) {
        handler.post(() -> {
            handler.removeCallbacks(clearStatusTask);
            if (statusTextView != null) {
                if (msg == null || msg.isEmpty()) {
                    statusTextView.setText("");
                    statusTextView.setVisibility(View.GONE);
                } else {
                    statusTextView.setText(msg);
                    statusTextView.setVisibility(View.VISIBLE);
                }
            }
            if (!voiceController.isListening() && msg != null && !msg.isEmpty()) {
                handler.postDelayed(clearStatusTask, 2600);
            }
        });
    }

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
    public void onVoiceStateChanged(boolean active, String statusText) {
        handler.post(() -> {
            if (padMicBtn != null) {
                padMicBtn.setText(active ? "STOP" : "MIC");
                padMicBtn.setBackground(roundedBg(
                    active ? "#DC2626" : "#233042",
                    7,
                    active ? "#FCA5A5" : "#475569"));
            }
            flashStatus(statusText);
        });
    }

    @Override
    public void onToggleKeyboardRequested(boolean open) {
        handler.post(() -> {
            autoOpenedForTextInput = false;
            setPadVisible(open);
        });
    }

    @Override
    public boolean isTextDictationMode() {
        return textInputMode;
    }

    @Override
    public void onDictatedText(String text) {
        if (text == null || text.isEmpty()) return;
        BFKeyInjector.sendText(text);
        currentWordBuffer = "";
        lastCommittedChunkLen = text.length();
    }

    public void onRequestPermissionsResult(int requestCode, int[] grantResults) {
        boolean granted = grantResults != null && grantResults.length > 0
            && grantResults[0] == android.content.pm.PackageManager.PERMISSION_GRANTED;
        voiceController.onPermissionResult(requestCode, granted);
    }

    public boolean onActivityResult(int requestCode, int resultCode, Intent data) {
        return voiceController.onActivityResult(requestCode, resultCode, data);
    }

    public void destroy() {
        SDLActivity.bfTextInputHook = null;
        cancelPendingRecognize();
        handler.removeCallbacks(clearStatusTask);
        voiceController.destroy();
        if (mlRecognizer != null) {
            try { mlRecognizer.close(); } catch (Throwable ignored) {}
            mlRecognizer = null;
        }
    }
}
