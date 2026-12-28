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
 * V9 Polished Native Overlay for Blender Android (SDL3):
 *   - Compact draggable top-bar KEYS + MIC pill (NEVER covers right Properties panel!).
 *   - Keyboard leaves 56dp left margin so Blender's left Toolbar is NEVER overlapped!
 *   - Smooth top drag-resize handle (drag up/down to resize keyboard height; saved across sessions).
 *   - Clean uncluttered top bar: DRAW | NUMPAD | CMD/TXT  [status]  ⌫ | ESC | MIC | ▼
 *     (Removed UNDO, REDO, OK, CLR, permanent ML Kit text; long-press ⌫ clears text box; long-press MIC toggles TTS).
 *   - Auto-opens in TXT mode whenever user taps ANY Blender text box (Preferences Search, F3, Rename)
 *     and auto-returns to CMD mode when exiting the text box!
 *   - WritingArea context + 1450ms pause in TXT mode so long words ("Resolution") never get cut off!
 *   - Safe CMD guard + auto-Enter on numeric transforms (SX1.5, RZ45, GZ5) -> zero stuck modal bugs!
 */
public final class BFTouchOverlay implements BFVoiceController.Listener, SDLActivity.BFTextInputHook {
    private static final String TAG = "BFTouchOverlay";
    private static final String PREFS_NAME = "bf_touch_overlay_prefs";
    private static final String KEY_PAD_HEIGHT_PX = "pad_height_px";
    private static final String KEY_TOP_PILL_X = "top_pill_x";
    private static final String KEY_TOP_PILL_Y = "top_pill_y";

    private static final long CMD_RECOGNIZE_DELAY_MS = 820L;
    private static final long TXT_RECOGNIZE_DELAY_MS = 1450L;

    private final Activity activity;
    private final Runnable enforceFullscreen;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final SharedPreferences prefs;
    private final float density;
    private final int screenW;
    private final int screenH;

    // Slim top-bar pill (visible when keyboard is closed)
    private LinearLayout topPillBar;
    private TextView topKeysBtn;
    private TextView topMicBtn;
    private TextView topStatusPill;

    // Main keyboard panel
    private LinearLayout padContainer;
    private TextView tabDrawBtn;
    private TextView tabNumBtn;
    private TextView modeToggleBtn;
    private TextView padMicBtn;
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
    private boolean autoOpenedForTextInput = false;
    private boolean showingNumpad = false;
    private boolean textInputMode = false; // false = CMD shortcuts, true = TXT typing
    private boolean modCtrl = false;
    private boolean modShift = false;
    private boolean modAlt = false;
    private int lastTypedLen = 0;

    private DigitalInkRecognitionModel mlModel;
    private DigitalInkRecognizer mlRecognizer;
    private boolean mlReady = false;
    private Ink pendingInk;
    private Runnable recognizeTask;

    private final BFVoiceController voiceController;

    private final Runnable clearStatusTask = this::clearTransientStatus;

    private void clearTransientStatus() {
        boolean isListeningNow = voiceController != null && voiceController.isListening();
        if (statusTextView != null && !isListeningNow) {
            statusTextView.setText("");
        }
        if (topStatusPill != null && !isListeningNow) {
            topStatusPill.setVisibility(View.GONE);
        }
    }

    public BFTouchOverlay(Activity activity, ViewGroup rootLayout, Runnable enforceFullscreen) {
        this.activity = activity;
        this.enforceFullscreen = enforceFullscreen;
        this.prefs = activity.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        DisplayMetrics dm = activity.getResources().getDisplayMetrics();
        this.density = dm.density;
        this.screenW = Math.max(dm.widthPixels, dm.heightPixels);
        this.screenH = Math.min(dm.widthPixels, dm.heightPixels);
        this.voiceController = new BFVoiceController(activity, this);

        buildTopPillBar(rootLayout);
        buildPadPanel(rootLayout);
        SDLActivity.bfTextInputHook = this;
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
        tv.setBackground(roundedBg(bgHex, 7, "#465066"));
        tv.setPadding(dp(7), dp(2), dp(7), dp(2));
        tv.setSingleLine(true);
        if (onClick != null) {
            tv.setOnClickListener(onClick);
        }
        return tv;
    }

    /**
     * Compact, draggable top-bar KEYS + MIC pill positioned in the empty top-header gap
     * between UV Editing and Scene (NEVER blocks right Properties panel or File/Edit menus!).
     */
    private void buildTopPillBar(ViewGroup rootLayout) {
        topPillBar = new LinearLayout(activity);
        topPillBar.setOrientation(LinearLayout.HORIZONTAL);
        topPillBar.setGravity(Gravity.CENTER_VERTICAL);

        topKeysBtn = makeBtn("KEYS", "#E62A5C9A", "#FFFFFF", 12, null);
        LinearLayout.LayoutParams kLp = new LinearLayout.LayoutParams(dp(54), dp(28));
        kLp.rightMargin = dp(5);
        topPillBar.addView(topKeysBtn, kLp);

        topMicBtn = makeBtn("MIC", "#E6233042", "#FFFFFF", 12, v -> voiceController.toggleListening());
        topMicBtn.setOnLongClickListener(v -> {
            voiceController.toggleSpeakEnabled();
            return true;
        });
        LinearLayout.LayoutParams mLp = new LinearLayout.LayoutParams(dp(48), dp(28));
        mLp.rightMargin = dp(5);
        topPillBar.addView(topMicBtn, mLp);

        topStatusPill = new TextView(activity);
        topStatusPill.setTextColor(Color.parseColor("#FFF59D"));
        topStatusPill.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        topStatusPill.setTypeface(Typeface.DEFAULT_BOLD);
        topStatusPill.setBackground(roundedBg("#D9181C24", 10, "#546078"));
        topStatusPill.setPadding(dp(8), dp(4), dp(8), dp(4));
        topStatusPill.setSingleLine(true);
        topStatusPill.setVisibility(View.GONE);
        topPillBar.addView(topStatusPill);

        // Default position: empty top-bar gap right after UV Editing (~52% across, 2dp from top)
        int defaultX = Math.max(dp(120), Math.round(screenW * 0.50f));
        int defaultY = dp(2);
        int savedX = prefs.getInt(KEY_TOP_PILL_X, defaultX);
        int savedY = prefs.getInt(KEY_TOP_PILL_Y, defaultY);
        savedX = Math.max(dp(4), Math.min(savedX, screenW - dp(120)));
        savedY = Math.max(dp(0), Math.min(savedY, screenH - dp(40)));

        RelativeLayout.LayoutParams lp = new RelativeLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.leftMargin = savedX;
        lp.topMargin = savedY;
        rootLayout.addView(topPillBar, lp);

        // Tap KEYS to open keyboard; drag KEYS to reposition pill anywhere along top/edges
        topKeysBtn.setOnTouchListener(new View.OnTouchListener() {
            float downRawX, downRawY;
            int startLeft, startTop;
            boolean dragged;

            @Override
            public boolean onTouch(View v, MotionEvent event) {
                RelativeLayout.LayoutParams cur = (RelativeLayout.LayoutParams) topPillBar.getLayoutParams();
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
                            int nx = Math.max(dp(4), Math.min(Math.round(startLeft + dx), screenW - dp(120)));
                            int ny = Math.max(dp(0), Math.min(Math.round(startTop + dy), screenH - dp(40)));
                            cur.leftMargin = nx;
                            cur.topMargin = ny;
                            topPillBar.setLayoutParams(cur);
                        }
                        return true;
                    case MotionEvent.ACTION_UP:
                        if (dragged) {
                            prefs.edit()
                                .putInt(KEY_TOP_PILL_X, cur.leftMargin)
                                .putInt(KEY_TOP_PILL_Y, cur.topMargin)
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
        int minPadH = dp(140);
        int maxPadH = Math.max(dp(220), Math.round(screenH * 0.62f));
        int defaultPadH = Math.max(dp(175), Math.min(Math.round(screenH * 0.42f), dp(245)));
        int savedPadH = Math.max(minPadH, Math.min(prefs.getInt(KEY_PAD_HEIGHT_PX, defaultPadH), maxPadH));

        padContainer = new LinearLayout(activity);
        padContainer.setOrientation(LinearLayout.VERTICAL);
        padContainer.setBackground(roundedBg("#EC12151B", 11, "#4B566B"));
        padContainer.setPadding(dp(6), dp(2), dp(6), dp(5));
        padContainer.setVisibility(View.GONE);
        padContainer.setClickable(true);

        // --- RESIZABLE TOP DRAG HANDLE (Drag up/down to change keyboard size!) ---
        FrameLayout dragStrip = new FrameLayout(activity);
        LinearLayout.LayoutParams dragLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(16));
        View handleBar = new View(activity);
        handleBar.setBackground(roundedBg("#7B89A3", 3, null));
        FrameLayout.LayoutParams hbLp = new FrameLayout.LayoutParams(dp(56), dp(4));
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
                        float dy = downRawY - event.getRawY(); // dragging UP increases height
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

        // --- CLEAN UNCLUTTERED TOP BAR ---
        // DRAW | NUMPAD | CMD/TXT   [auto-fading status]   ⌫ | ESC | MIC | ▼
        LinearLayout topBar = new LinearLayout(activity);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams topBarLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(33));
        topBarLp.bottomMargin = dp(4);

        tabDrawBtn = makeBtn("DRAW", "#2E6BC6", "#FFFFFF", 12, v -> showTab(false));
        tabNumBtn = makeBtn("NUMPAD", "#242A36", "#CFD8E6", 12, v -> showTab(true));
        modeToggleBtn = makeBtn("CMD", "#2E523A", "#C8F7D6", 12, v -> setTextInputMode(!textInputMode, true));

        statusTextView = new TextView(activity);
        statusTextView.setText("");
        statusTextView.setTextColor(Color.parseColor("#FFD54F"));
        statusTextView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        statusTextView.setTypeface(Typeface.DEFAULT_BOLD);
        statusTextView.setSingleLine(true);
        statusTextView.setGravity(Gravity.CENTER_VERTICAL);
        statusTextView.setPadding(dp(8), 0, dp(6), 0);

        TextView bkspBtn = makeBtn("⌫", "#2B3240", "#FFFFFF", 14, v -> {
            BFKeyInjector.sendBackspace(1);
            if (lastTypedLen > 0) lastTypedLen--;
            flashStatus("⌫");
        });
        bkspBtn.setOnLongClickListener(v -> {
            BFKeyInjector.sendClearTextField();
            lastTypedLen = 0;
            flashStatus("Field Cleared");
            return true;
        });

        TextView escBtn = makeBtn("ESC", "#7A2E2E", "#FFFFFF", 12, v -> {
            cancelPendingRecognize();
            inkCanvas.clearInk();
            BFKeyInjector.sendKey(KeyEvent.KEYCODE_ESCAPE);
            flashStatus("✓ ESC");
        });

        padMicBtn = makeBtn("MIC", "#233042", "#FFFFFF", 12, v -> voiceController.toggleListening());
        padMicBtn.setOnLongClickListener(v -> {
            voiceController.toggleSpeakEnabled();
            return true;
        });

        TextView hideBtn = makeBtn("▼", "#353C4B", "#FFFFFF", 13, v -> {
            autoOpenedForTextInput = false;
            setPadVisible(false);
        });

        addFixed(topBar, tabDrawBtn, dp(62), dp(32), dp(4));
        addFixed(topBar, tabNumBtn, dp(72), dp(32), dp(4));
        addFixed(topBar, modeToggleBtn, dp(48), dp(32), dp(4));

        LinearLayout.LayoutParams stLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
        topBar.addView(statusTextView, stLp);

        addFixed(topBar, bkspBtn, dp(44), dp(32), dp(4));
        addFixed(topBar, escBtn, dp(46), dp(32), dp(4));
        addFixed(topBar, padMicBtn, dp(52), dp(32), dp(4));
        addFixed(topBar, hideBtn, dp(38), dp(32), 0);

        padContainer.addView(topBar, topBarLp);

        // --- BODY: LEFT MODIFIERS + RIGHT CONTENT (DRAW / NUMPAD) ---
        LinearLayout body = new LinearLayout(activity);
        body.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams bodyLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);

        LinearLayout modCol = new LinearLayout(activity);
        modCol.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams modColLp = new LinearLayout.LayoutParams(
            dp(62), ViewGroup.LayoutParams.MATCH_PARENT);
        modColLp.rightMargin = dp(6);

        modCtrlBtn = makeBtn("CTRL", "#232936", "#E0E6F0", 12, v -> {
            modCtrl = !modCtrl;
            refreshModifiers();
        });
        modShiftBtn = makeBtn("SHIFT", "#232936", "#E0E6F0", 12, v -> {
            modShift = !modShift;
            refreshModifiers();
        });
        modAltBtn = makeBtn("ALT", "#232936", "#E0E6F0", 12, v -> {
            modAlt = !modAlt;
            refreshModifiers();
        });
        TextView tabKeyBtn = makeBtn("TAB", "#2A394D", "#90CAF9", 12, v -> {
            BFKeyInjector.sendKey(KeyEvent.KEYCODE_TAB);
            flashStatus("✓ Tab");
        });

        addWeightedV(modCol, modCtrlBtn, dp(4));
        addWeightedV(modCol, modShiftBtn, dp(4));
        addWeightedV(modCol, modAltBtn, dp(4));
        addWeightedV(modCol, tabKeyBtn, 0);
        body.addView(modCol, modColLp);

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

        // CRITICAL: 56dp left margin so Blender's left Toolbar is NEVER covered!
        RelativeLayout.LayoutParams padLp = new RelativeLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, savedPadH);
        padLp.addRule(RelativeLayout.ALIGN_PARENT_BOTTOM);
        padLp.leftMargin = dp(56);
        padLp.rightMargin = dp(6);
        padLp.bottomMargin = dp(4);
        rootLayout.addView(padContainer, padLp);
    }

    private void buildDrawPane() {
        drawPane = new LinearLayout(activity);
        drawPane.setOrientation(LinearLayout.VERTICAL);

        // Compact candidate bar (hidden until alternatives exist -> max writing space!)
        candidateRow = new LinearLayout(activity);
        candidateRow.setOrientation(LinearLayout.HORIZONTAL);
        candidateRow.setGravity(Gravity.CENTER_VERTICAL);
        candidateRow.setVisibility(View.GONE);
        LinearLayout.LayoutParams candLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(26));
        candLp.bottomMargin = dp(3);
        drawPane.addView(candidateRow, candLp);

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
                TextView btn = makeBtn(lbl, bg, "#FFFFFF", 12, v -> {
                    BFKeyInjector.sendChord(kc, modCtrl, modShift, modAlt);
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

    // --- SDL3 Automatic Text-Field Hook (Preferences Search / F3 / Rename) ---
    @Override
    public boolean onShowTextInput() {
        handler.post(() -> {
            if (!padVisible) {
                autoOpenedForTextInput = true;
                setPadVisible(true);
            }
            showTab(false);
            setTextInputMode(true, false);
            lastTypedLen = 0;
        });
        return true; // Handled by our ML Kit keyboard (prevents Android soft keyboard collision)
    }

    @Override
    public void onHideTextInput() {
        handler.post(() -> {
            lastTypedLen = 0;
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
            if (pendingInk == null) return;
            if (!mlReady || mlRecognizer == null) {
                flashStatus("Ink model loading...");
                return;
            }
            final Ink inkToRecognize = pendingInk;
            float cw = Math.max(100f, inkCanvas.getWidth());
            float ch = Math.max(80f, inkCanvas.getHeight());
            RecognitionContext ctx = RecognitionContext.builder()
                .setPreContext("")
                .setWritingArea(new WritingArea(cw, ch))
                .build();

            mlRecognizer.recognize(inkToRecognize, ctx)
                .addOnSuccessListener(result -> {
                    List<RecognitionCandidate> cands = result.getCandidates();
                    if (cands == null || cands.isEmpty()) {
                        inkCanvas.clearInk();
                        return;
                    }
                    String chosen = pickBestCandidate(cands);
                    populateCandidateChips(cands);
                    dispatchRecognized(chosen, false);
                    inkCanvas.clearInk();
                })
                .addOnFailureListener(e -> {
                    Log.e(TAG, "Recognition error", e);
                    inkCanvas.clearInk();
                });
        };
        handler.postDelayed(recognizeTask, delay);
    }

    /**
     * In CMD mode, if top candidate is '5' and candidate #2 is 'S'/'s', prefer 'S' (Scale)
     * when modifiers are not active (fixes common handwriting S vs 5 confusion).
     */
    private String pickBestCandidate(List<RecognitionCandidate> cands) {
        String top = cands.get(0).getText().trim();
        if (!textInputMode && "5".equals(top) && cands.size() > 1) {
            String second = cands.get(1).getText().trim();
            if ("S".equalsIgnoreCase(second)) {
                return "S";
            }
        }
        return top;
    }

    private void populateCandidateChips(List<RecognitionCandidate> cands) {
        candidateRow.removeAllViews();
        int added = 0;
        int limit = Math.min(4, cands.size());
        for (int i = 0; i < limit; i++) {
            final String candText = cands.get(i).getText().trim();
            if (candText.isEmpty()) continue;
            TextView chip = makeBtn(candText, i == 0 ? "#284B7A" : "#222936", "#FFFFFF", 11, v -> {
                dispatchRecognized(candText, true);
            });
            LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(24));
            cLp.rightMargin = dp(5);
            candidateRow.addView(chip, cLp);
            added++;
        }
        candidateRow.setVisibility(added > 0 ? View.VISIBLE : View.GONE);
    }

    private void dispatchRecognized(String text, boolean fromAltChip) {
        if (text == null || text.trim().isEmpty()) return;
        String clean = text.trim();

        if (textInputMode) {
            if (fromAltChip && lastTypedLen > 0) {
                BFKeyInjector.replaceLastText(lastTypedLen, clean);
            } else {
                BFKeyInjector.sendText(clean);
            }
            lastTypedLen = clean.length();
            flashStatus("✓ " + clean);
            return;
        }

        // CMD mode:
        // 1. If it's a valid shortcut/transform sequence (G, Ctrl+R, SX1.5, RZ45, GZ5), execute!
        //    Auto-confirm (Enter) when a complete numeric transform like SX1.5 or GZ5 is written.
        if (BFKeyInjector.isValidShortcutSequence(clean)) {
            boolean shouldAutoEnter = clean.length() >= 2 && !modCtrl && !modShift && !modAlt;
            String sent = BFKeyInjector.sendCommandSequence(clean, modCtrl, modShift, modAlt, shouldAutoEnter);
            if (!sent.isEmpty()) {
                flashStatus("✓ " + sent);
                clearModifiers();
            }
            return;
        }

        // 2. If user wrote an English command word ("add cube", "undo", "bevel", "delete"),
        //    run it cleanly via the natural command parser instead of firing random keys like 'C'!
        if (voiceController.tryExecuteNaturalCommand(clean, false)) {
            clearModifiers();
            return;
        }

        // 3. Otherwise safely block random letters so Blender never gets trapped in Circle Select!
        flashStatus("Tap TXT to type: " + clean);
    }

    private void setTextInputMode(boolean txtMode, boolean showToast) {
        textInputMode = txtMode;
        if (textInputMode) {
            modeToggleBtn.setText("TXT");
            modeToggleBtn.setBackground(roundedBg("#6E4B1F", 7, "#FFCA28"));
            inkCanvas.setHintText("Text Mode — write full words (Search / Rename)");
            if (showToast) flashStatus("TXT Mode");
        } else {
            modeToggleBtn.setText("CMD");
            modeToggleBtn.setBackground(roundedBg("#2E523A", 7, "#66BB6A"));
            inkCanvas.setHintText("Shortcuts: G, S, R, SX1.5, RZ45, Ctrl+R...");
            if (showToast) flashStatus("CMD Mode");
        }
    }

    private void showTab(boolean numpad) {
        showingNumpad = numpad;
        drawPane.setVisibility(numpad ? View.GONE : View.VISIBLE);
        numpadPane.setVisibility(numpad ? View.VISIBLE : View.GONE);
        tabDrawBtn.setBackground(roundedBg(numpad ? "#242A36" : "#2E6BC6", 7, "#5A6A85"));
        tabNumBtn.setBackground(roundedBg(numpad ? "#2E6BC6" : "#242A36", 7, "#5A6A85"));
    }

    private void refreshModifiers() {
        modCtrlBtn.setBackground(roundedBg(modCtrl ? "#D97706" : "#232936", 7, modCtrl ? "#FDE68A" : "#465066"));
        modShiftBtn.setBackground(roundedBg(modShift ? "#D97706" : "#232936", 7, modShift ? "#FDE68A" : "#465066"));
        modAltBtn.setBackground(roundedBg(modAlt ? "#D97706" : "#232936", 7, modAlt ? "#FDE68A" : "#465066"));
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
        // Hide top floating bar while keyboard is open (MIC and ▼ are inside keyboard top bar!)
        topPillBar.setVisibility(visible ? View.GONE : View.VISIBLE);
        if (!visible) {
            cancelPendingRecognize();
            inkCanvas.clearInk();
            candidateRow.setVisibility(View.GONE);
        }
        if (enforceFullscreen != null) {
            handler.postDelayed(enforceFullscreen, 120);
        }
    }

    private void flashStatus(String msg) {
        handler.post(() -> {
            handler.removeCallbacks(clearStatusTask);
            if (statusTextView != null) {
                statusTextView.setText(msg != null ? msg : "");
            }
            if (!padVisible && topStatusPill != null && msg != null && !msg.isEmpty()) {
                topStatusPill.setText(msg);
                topStatusPill.setVisibility(View.VISIBLE);
            }
            if (!voiceController.isListening() && msg != null && !msg.isEmpty()) {
                handler.postDelayed(clearStatusTask, 2400);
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
    public void onVoiceStateChanged(boolean listening, String statusText) {
        handler.post(() -> {
            String lbl = listening ? "STOP" : "MIC";
            String bg = listening ? "#E6C62828" : "#E6233042";
            String stroke = listening ? "#FF8A80" : "#465066";
            if (padMicBtn != null) {
                padMicBtn.setText(lbl);
                padMicBtn.setBackground(roundedBg(bg, 7, stroke));
            }
            if (topMicBtn != null) {
                topMicBtn.setText(lbl);
                topMicBtn.setBackground(roundedBg(bg, 7, stroke));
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
