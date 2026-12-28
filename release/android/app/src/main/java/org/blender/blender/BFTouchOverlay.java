package org.blender.blender;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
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
import android.view.HapticFeedbackConstants;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.RelativeLayout;
import android.widget.ScrollView;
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

import org.json.JSONArray;

import java.util.ArrayList;
import java.util.List;

/**
 * V13 Universal Real-Blender Keyboard & Voice Overlay:
 *   1. ZERO clipped letters on ALL buttons: setIncludeFontPadding(false) + zero vertical padding
 *      + Android uniform auto-sizing so CTRL/SHIFT/ALT/TAB/ESC & Numpad (7 Top, 8 Up...) are
 *      razor-sharp, centered, and low-vision friendly at EVERY keyboard height!
 *   2. Generation-locked ink recognition: async ML Kit never erases live strokes mid-draw!
 *   3. Clean Search/Text typing (Preferences, File Browser, Outliner, F3, Rename):
 *      - Pure UTF-8 nativeCommitText (no duplicate characters!).
 *      - Tapping chip #0 never re-types the already committed word; tapping alt chips replaces cleanly!
 *      - 1550ms TXT pause + 1250ms CMD pause so long words & multi-letter transforms finish cleanly!
 *   4. Universal Real Blender Keymaps + ~2,000+ Operator Engine shared by BOTH Keyboard & Voice!
 */
public final class BFTouchOverlay implements BFVoiceController.Listener, SDLActivity.BFTextInputHook {
    private static final String TAG = "BFTouchOverlay";
    private static final String PREFS_NAME = "bf_touch_overlay_prefs_v13";
    private static final String KEY_PAD_HEIGHT_PX = "pad_height_px";
    private static final String KEY_KEYS_X = "keys_btn_x";
    private static final String KEY_KEYS_Y = "keys_btn_y";
    private static final String KEY_CLIP_HISTORY = "clip_history_json";
    private static final int MAX_CLIP_HISTORY = 15;

    private static final long CMD_RECOGNIZE_DELAY_MS = 1250L;
    private static final long TXT_RECOGNIZE_DELAY_MS = 1550L;

    private final Activity activity;
    private final Runnable enforceFullscreen;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final SharedPreferences prefs;
    private final float density;
    private final int screenW;
    private final int screenH;

    private TextView floatingKeysBtn;
    private LinearLayout hudPill;
    private TextView hudIconView;
    private TextView hudTextView;
    private TextView hudStopBtn;

    private LinearLayout padContainer;
    private TextView modeToggleBtn;
    private LinearLayout candidateStrip;
    private TextView statusTextView;
    private TextView dockToggleBtn;
    private TextView clipToggleBtn;
    private TextView padMicBtn;

    private TextView modCtrlBtn;
    private TextView modShiftBtn;
    private TextView modAltBtn;

    private FrameLayout contentHost;
    private BFInkCanvasView inkCanvas;
    private LinearLayout numpadPane;
    private LinearLayout clipboardPane;
    private TextView clipHeaderLabel;
    private LinearLayout clipListContainer;

    private TextView numToggleBtn;
    private TextView spaceBarBtn;
    private TextView bkspBtn;
    private TextView enterBtn;

    private boolean padVisible = false;
    private boolean dockedAtTop = false;
    private boolean autoOpenedForTextInput = false;
    private boolean showingNumpad = false;
    private boolean showingClipboard = false;
    private final List<String> clipHistory = new ArrayList<>();
    private boolean textInputMode = false;
    private boolean modCtrl = false;
    private boolean modShift = false;
    private boolean modAlt = false;

    private String currentWordBuffer = "";
    private String lastCommittedChunk = "";
    private int lastCommittedChunkLen = 0;
    private long lastTransformAppliedMs = 0L;

    private DigitalInkRecognitionModel mlModel;
    private DigitalInkRecognizer mlRecognizer;
    private boolean mlReady = false;
    private Ink pendingInk;
    private int pendingInkGen = -1;
    private Runnable recognizeTask;

    private final BFVoiceController voiceController;
    private final Runnable clearStatusTask = this::clearTransientStatus;
    private final Runnable pollBridgeFeedbackTask = this::pollBridgeFeedback;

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
        buildFloatingHudPill(rootLayout);
        loadClipHistory();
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
        if (hudPill != null) {
            if (!isListeningNow) {
                hudPill.setVisibility(View.GONE);
            } else if (!padVisible) {
                showHudPill("●", "#38BDF8", "Listening...", "#E0F2FE", true);
            }
        }
    }

    private void pollBridgeFeedback() {
        String st = BFBlenderBridge.consumeStatus();
        if (st == null || st.isEmpty()) return;
        if (st.startsWith("OK|")) {
            flashFeedback(st.substring(3).trim(), BFVoiceController.STATUS_OK);
        } else if (st.startsWith("ERR|")) {
            flashFeedback(st.substring(4).trim(), BFVoiceController.STATUS_ERR);
        } else {
            flashFeedback(st, BFVoiceController.STATUS_INFO);
        }
    }

    private void scheduleBridgeFeedback() {
        handler.removeCallbacks(pollBridgeFeedbackTask);
        handler.postDelayed(pollBridgeFeedbackTask, 140);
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

    /**
     * Crisp, ZERO-CLIPPING button factory:
     *   - setIncludeFontPadding(false) + zero vertical padding fixes the bottom-cut text bug!
     *   - Uniform auto-size keeps labels large & sharp for low-vision users at ANY button height!
     */
    private TextView makeBtn(String label, String bgHex, String textHex, int minSp, int maxSp, View.OnClickListener onClick) {
        TextView tv = new TextView(activity);
        tv.setText(label);
        tv.setTextColor(Color.parseColor(textHex));
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setGravity(Gravity.CENTER);
        tv.setIncludeFontPadding(false);
        tv.setMinHeight(0);
        tv.setMinimumHeight(0);
        tv.setPadding(dp(4), 0, dp(4), 0);
        tv.setMaxLines(1);
        tv.setFocusable(false);
        tv.setFocusableInTouchMode(false);
        tv.setBackground(roundedBg(bgHex, 7, "#475569"));
        if (minSp < maxSp) {
            tv.setAutoSizeTextTypeUniformWithConfiguration(minSp, maxSp, 1, TypedValue.COMPLEX_UNIT_SP);
        } else {
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, maxSp);
        }
        if (onClick != null) {
            tv.setOnClickListener(onClick);
        }
        return tv;
    }

    private void buildTopLeftKeysButton(ViewGroup rootLayout) {
        floatingKeysBtn = makeBtn("KEYS", "#EB2563EB", "#FFFFFF", 10, 13, null);

        int defaultX = dp(38);
        int defaultY = dp(28);
        int savedX = prefs.getInt(KEY_KEYS_X, defaultX);
        int savedY = prefs.getInt(KEY_KEYS_Y, defaultY);
        savedX = Math.max(dp(2), Math.min(savedX, screenW - dp(66)));
        savedY = Math.max(dp(2), Math.min(savedY, screenH - dp(38)));

        RelativeLayout.LayoutParams lp = new RelativeLayout.LayoutParams(dp(58), dp(28));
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
                            cur.leftMargin = Math.max(dp(2), Math.min(Math.round(startLeft + dx), screenW - dp(66)));
                            cur.topMargin = Math.max(dp(2), Math.min(Math.round(startTop + dy), screenH - dp(38)));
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


    /**
     * High-visibility Floating Voice Feedback Pill (visible when keyboard is CLOSED!):
     *   - BIG Bright Green ✓ (#22C55E) on command success
     *   - BIG Bright Yellow ✕ (#FACC15) on unrecognized / failed command (never dark red/black!)
     *   - Compact STOP button when continuous MIC is active so user never needs to reopen KEYS!
     */
    private void buildFloatingHudPill(ViewGroup rootLayout) {
        hudPill = new LinearLayout(activity);
        hudPill.setOrientation(LinearLayout.HORIZONTAL);
        hudPill.setGravity(Gravity.CENTER_VERTICAL);
        hudPill.setBackground(roundedBg("#E8131A26", 14, "#38BDF8"));
        hudPill.setPadding(dp(10), dp(4), dp(8), dp(4));
        hudPill.setVisibility(View.GONE);
        hudPill.setFocusable(false);

        hudIconView = new TextView(activity);
        hudIconView.setText("✓");
        hudIconView.setTextColor(Color.parseColor("#22C55E"));
        hudIconView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        hudIconView.setTypeface(Typeface.DEFAULT_BOLD);
        hudIconView.setIncludeFontPadding(false);
        hudIconView.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams icLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        icLp.rightMargin = dp(7);
        hudPill.addView(hudIconView, icLp);

        hudTextView = new TextView(activity);
        hudTextView.setText("");
        hudTextView.setTextColor(Color.parseColor("#FFFFFF"));
        hudTextView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        hudTextView.setTypeface(Typeface.DEFAULT_BOLD);
        hudTextView.setIncludeFontPadding(false);
        hudTextView.setSingleLine(true);
        hudTextView.setMaxWidth(dp(260));
        LinearLayout.LayoutParams txLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        txLp.rightMargin = dp(8);
        hudPill.addView(hudTextView, txLp);

        hudStopBtn = makeBtn("STOP", "#0284C7", "#FFFFFF", 10, 12, v -> voiceController.stopListening());
        LinearLayout.LayoutParams stLp = new LinearLayout.LayoutParams(dp(48), dp(24));
        hudPill.addView(hudStopBtn, stLp);

        RelativeLayout.LayoutParams lp = new RelativeLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.addRule(RelativeLayout.CENTER_HORIZONTAL);
        lp.addRule(RelativeLayout.ALIGN_PARENT_TOP);
        lp.topMargin = dp(28);
        rootLayout.addView(hudPill, lp);
    }

    private void showHudPill(String icon, String iconHex, String text, String textHex, boolean showStop) {
        if (hudPill == null) return;
        hudIconView.setText(icon);
        hudIconView.setTextColor(Color.parseColor(iconHex));
        hudTextView.setText(text != null ? text : "");
        hudTextView.setTextColor(Color.parseColor(textHex));
        hudStopBtn.setVisibility(showStop ? View.VISIBLE : View.GONE);
        String borderHex = "#22C55E".equals(iconHex) ? "#22C55E" : ("#FACC15".equals(iconHex) ? "#FACC15" : "#38BDF8");
        hudPill.setBackground(roundedBg("#EB131A26", 14, borderHex));
        hudPill.setVisibility(View.VISIBLE);
    }

    private void buildPadPanel(ViewGroup rootLayout) {
        final int minPadH = dp(185);
        final int maxPadH = Math.max(dp(260), Math.round(screenH * 0.68f));
        int defaultPadH = Math.max(dp(220), Math.min(Math.round(screenH * 0.50f), dp(285)));
        int savedPadH = Math.max(minPadH, Math.min(prefs.getInt(KEY_PAD_HEIGHT_PX, defaultPadH), maxPadH));

        padContainer = new LinearLayout(activity);
        padContainer.setOrientation(LinearLayout.VERTICAL);
        padContainer.setBackground(roundedBg("#F211151E", 11, "#475569"));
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
            ViewGroup.LayoutParams.MATCH_PARENT, dp(32));
        topBarLp.bottomMargin = dp(4);

        modeToggleBtn = makeBtn("CMD", "#2E523A", "#C8F7D6", 10, 13, v -> setTextInputMode(!textInputMode, true));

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
        statusTextView.setIncludeFontPadding(false);
        statusTextView.setSingleLine(true);
        statusTextView.setGravity(Gravity.CENTER_VERTICAL);
        statusTextView.setPadding(dp(8), 0, dp(4), 0);
        statusTextView.setVisibility(View.GONE);
        centerSlot.addView(statusTextView, new LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));

        dockToggleBtn = makeBtn("⬆", "#253042", "#93C5FD", 12, 15, v -> toggleDockPosition());
        clipToggleBtn = makeBtn("CLIP", "#233042", "#FDE68A", 10, 13, v -> toggleClipboardPane());
        clipToggleBtn.setOnLongClickListener(v -> {
            quickPasteAndRunLatest();
            return true;
        });
        padMicBtn = makeBtn("MIC", "#233042", "#FFFFFF", 10, 13, v -> voiceController.toggleListening());
        padMicBtn.setOnLongClickListener(v -> {
            voiceController.toggleSpeakEnabled();
            return true;
        });
        TextView hideBtn = makeBtn("▼", "#353C4B", "#FFFFFF", 12, 15, v -> {
            autoOpenedForTextInput = false;
            setPadVisible(false);
        });

        addFixed(topBar, modeToggleBtn, dp(50), dp(31), dp(5));
        topBar.addView(centerSlot, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        addFixed(topBar, dockToggleBtn, dp(36), dp(31), dp(4));
        addFixed(topBar, clipToggleBtn, dp(48), dp(31), dp(4));
        addFixed(topBar, padMicBtn, dp(50), dp(31), dp(4));
        addFixed(topBar, hideBtn, dp(36), dp(31), 0);
        padContainer.addView(topBar, topBarLp);

        // --- 3. MIDDLE BODY: CRISP UNCLIPPED LEFT MODIFIERS + SPACIOUS BORDERED CANVAS / NUMPAD ---
        LinearLayout body = new LinearLayout(activity);
        body.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams bodyLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        bodyLp.bottomMargin = dp(4);

        LinearLayout modCol = new LinearLayout(activity);
        modCol.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams modColLp = new LinearLayout.LayoutParams(
            dp(64), ViewGroup.LayoutParams.MATCH_PARENT);
        modColLp.rightMargin = dp(6);

        modCtrlBtn = makeBtn("CTRL", "#232936", "#E0E6F0", 10, 14, v -> {
            modCtrl = !modCtrl;
            refreshModifiers();
        });
        modShiftBtn = makeBtn("SHIFT", "#232936", "#E0E6F0", 10, 14, v -> {
            modShift = !modShift;
            refreshModifiers();
        });
        modAltBtn = makeBtn("ALT", "#232936", "#E0E6F0", 10, 14, v -> {
            modAlt = !modAlt;
            refreshModifiers();
        });
        TextView tabKeyBtn = makeBtn("TAB", "#26364A", "#90CAF9", 10, 14, v -> {
            BFBlenderBridge.clearStatus();
            BFKeyInjector.executeShortcut("TAB", modCtrl, modShift, modAlt);
            clearModifiers();
            scheduleBridgeFeedback();
        });
        TextView escKeyBtn = makeBtn("ESC", "#5F2424", "#FECACA", 10, 14, v -> {
            cancelPendingRecognize();
            inkCanvas.clearInk();
            BFKeyInjector.sendKey(KeyEvent.KEYCODE_ESCAPE);
            flashStatus("✓ ESC");
        });

        addWeightedV(modCol, modCtrlBtn, dp(4));
        addWeightedV(modCol, modShiftBtn, dp(4));
        addWeightedV(modCol, modAltBtn, dp(4));
        addWeightedV(modCol, tabKeyBtn, dp(4));
        addWeightedV(modCol, escKeyBtn, 0);
        body.addView(modCol, modColLp);

        contentHost = new FrameLayout(activity);
        body.addView(contentHost, new LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));

        buildInkCanvas();
        buildNumpadPane();
        buildClipboardPane();
        contentHost.addView(inkCanvas, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        contentHost.addView(numpadPane, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        contentHost.addView(clipboardPane, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        numpadPane.setVisibility(View.GONE);
        clipboardPane.setVisibility(View.GONE);

        padContainer.addView(body, bodyLp);

        // --- 4. GBOARD-STYLE BOTTOM ROW ---
        LinearLayout bottomBar = new LinearLayout(activity);
        bottomBar.setOrientation(LinearLayout.HORIZONTAL);
        bottomBar.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams botLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(36));

        numToggleBtn = makeBtn("123", "#253042", "#E2E8F0", 11, 15, v -> showTab(!showingNumpad));
        spaceBarBtn = makeBtn("SEND", "#222938", "#CBD5E1", 11, 14, v -> handleSpacePressed());

        bkspBtn = makeBtn("⌫", "#2B3240", "#FFFFFF", 14, 18, v -> {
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
            lastCommittedChunk = "";
            lastCommittedChunkLen = 0;
            BFKeyInjector.sendClearTextField();
            flashStatus("Field Cleared");
            return true;
        });

        enterBtn = makeBtn("↵", "#1E6F43", "#FFFFFF", 15, 19, v -> handleEnterPressed());

        addFixed(bottomBar, numToggleBtn, dp(74), dp(35), dp(6));
        LinearLayout.LayoutParams spLp = new LinearLayout.LayoutParams(0, dp(35), 1f);
        spLp.rightMargin = dp(6);
        bottomBar.addView(spaceBarBtn, spLp);
        addFixed(bottomBar, bkspBtn, dp(66), dp(35), dp(6));
        addFixed(bottomBar, enterBtn, dp(70), dp(35), 0);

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
            public void onStrokeFinished(Ink inkSnapshot, int generation) {
                pendingInk = inkSnapshot;
                pendingInkGen = generation;
                scheduleRecognize();
            }
        });
    }

    private void buildNumpadPane() {
        numpadPane = new LinearLayout(activity);
        numpadPane.setOrientation(LinearLayout.VERTICAL);

        final String[][] labels = {
            {"7 Top",   "8 Up",    "9 Opp",   "/ Iso",   "F3 Srch", "F2 Ren"},
            {"4 Left",  "5 Ortho", "6 Right", "+ In",    "1 Vtx",   "2 Edg"},
            {"1 Front", "2 Down",  "3 Side",  "- Out",   "3 Fac",   "Home"},
            {"0 Cam",   ". Aim",   "~ View",  "G Move",  "R Rot",   "DEL"},
        };
        final String[][] actions = {
            {"N:7", "N:8", "N:9", "N:/", "K:F3", "K:F2"},
            {"N:4", "N:5", "N:6", "N:+", "K:1",  "K:2"},
            {"N:1", "N:2", "N:3", "N:-", "K:3",  "K:HOME"},
            {"N:0", "N:.", "K:~", "K:G", "K:R",  "K:X"},
        };
        final int[][] fallbacks = {
            {KeyEvent.KEYCODE_NUMPAD_7, KeyEvent.KEYCODE_NUMPAD_8, KeyEvent.KEYCODE_NUMPAD_9,
             KeyEvent.KEYCODE_NUMPAD_DIVIDE, KeyEvent.KEYCODE_F3, KeyEvent.KEYCODE_F2},
            {KeyEvent.KEYCODE_NUMPAD_4, KeyEvent.KEYCODE_NUMPAD_5, KeyEvent.KEYCODE_NUMPAD_6,
             KeyEvent.KEYCODE_NUMPAD_ADD, KeyEvent.KEYCODE_1, KeyEvent.KEYCODE_2},
            {KeyEvent.KEYCODE_NUMPAD_1, KeyEvent.KEYCODE_NUMPAD_2, KeyEvent.KEYCODE_NUMPAD_3,
             KeyEvent.KEYCODE_NUMPAD_SUBTRACT, KeyEvent.KEYCODE_3, KeyEvent.KEYCODE_MOVE_HOME},
            {KeyEvent.KEYCODE_NUMPAD_0, KeyEvent.KEYCODE_NUMPAD_DOT, KeyEvent.KEYCODE_GRAVE,
             KeyEvent.KEYCODE_G, KeyEvent.KEYCODE_R, KeyEvent.KEYCODE_X},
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
                TextView btn = makeBtn(lbl, bg, "#FFFFFF", 10, 15, v -> {
                    BFBlenderBridge.clearStatus();
                    if (act.startsWith("N:")) {
                        BFKeyInjector.executeNumpad(act.substring(2), modCtrl, modShift, modAlt, fb);
                    } else {
                        BFKeyInjector.executeShortcut(act.substring(2), modCtrl, modShift, modAlt);
                    }
                    flashStatus("✓ " + lbl);
                    clearModifiers();
                    scheduleBridgeFeedback();
                });
                LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
                if (c < labels[r].length - 1) bLp.rightMargin = dp(4);
                row.addView(btn, bLp);
            }
            numpadPane.addView(row, rowLp);
        }
    }


    private void loadClipHistory() {
        clipHistory.clear();
        String raw = prefs.getString(KEY_CLIP_HISTORY, "");
        if (raw == null || raw.isEmpty()) return;
        try {
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length() && i < MAX_CLIP_HISTORY; i++) {
                String item = arr.optString(i, "").trim();
                if (!item.isEmpty() && !clipHistory.contains(item)) {
                    clipHistory.add(item);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private void saveClipHistory() {
        try {
            JSONArray arr = new JSONArray();
            for (int i = 0; i < clipHistory.size() && i < MAX_CLIP_HISTORY; i++) {
                arr.put(clipHistory.get(i));
            }
            prefs.edit().putString(KEY_CLIP_HISTORY, arr.toString()).apply();
        } catch (Throwable ignored) {
        }
    }

    private String readAndroidSystemClipboard() {
        try {
            ClipboardManager cm = (ClipboardManager) activity.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null && cm.hasPrimaryClip()) {
                ClipData clip = cm.getPrimaryClip();
                if (clip != null && clip.getItemCount() > 0) {
                    CharSequence cs = clip.getItemAt(0).coerceToText(activity);
                    if (cs != null) {
                        String text = cs.toString().trim();
                        if (!text.isEmpty()) {
                            return text;
                        }
                    }
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "Clipboard read skipped", t);
        }
        return null;
    }

    private void syncSystemClipboard() {
        String latest = readAndroidSystemClipboard();
        if (latest != null && !latest.isEmpty()) {
            clipHistory.remove(latest);
            clipHistory.add(0, latest);
            while (clipHistory.size() > MAX_CLIP_HISTORY) {
                clipHistory.remove(clipHistory.size() - 1);
            }
            saveClipHistory();
        }
    }

    private void buildClipboardPane() {
        clipboardPane = new LinearLayout(activity);
        clipboardPane.setOrientation(LinearLayout.VERTICAL);
        clipboardPane.setBackground(roundedBg("#161D2B", 9, "#38BDF8"));
        clipboardPane.setPadding(dp(6), dp(5), dp(6), dp(5));

        LinearLayout header = new LinearLayout(activity);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams hLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(28));
        hLp.bottomMargin = dp(4);

        clipHeaderLabel = new TextView(activity);
        clipHeaderLabel.setText("Clipboard — Tap item or press ↵ to Run");
        clipHeaderLabel.setTextColor(Color.parseColor("#93C5FD"));
        clipHeaderLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        clipHeaderLabel.setTypeface(Typeface.DEFAULT_BOLD);
        clipHeaderLabel.setIncludeFontPadding(false);
        clipHeaderLabel.setSingleLine(true);
        header.addView(clipHeaderLabel, new LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView runTopBtn = makeBtn("RUN", "#15803D", "#FFFFFF", 10, 12, v -> runTopClipboardItem());
        TextView refreshBtn = makeBtn("↻", "#1E3A5F", "#93C5FD", 12, 15, v -> {
            syncSystemClipboard();
            refreshClipboardList();
            flashFeedback("Clipboard refreshed", BFVoiceController.STATUS_INFO);
        });
        TextView clearClipBtn = makeBtn("CLR", "#5C2626", "#FECACA", 10, 12, v -> {
            clipHistory.clear();
            saveClipHistory();
            refreshClipboardList();
            flashFeedback("History cleared", BFVoiceController.STATUS_INFO);
        });

        addFixed(header, runTopBtn, dp(48), dp(26), dp(4));
        addFixed(header, refreshBtn, dp(34), dp(26), dp(4));
        addFixed(header, clearClipBtn, dp(44), dp(26), 0);
        clipboardPane.addView(header, hLp);

        ScrollView scroll = new ScrollView(activity);
        scroll.setVerticalScrollBarEnabled(true);
        scroll.setFocusable(false);

        clipListContainer = new LinearLayout(activity);
        clipListContainer.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(clipListContainer, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        clipboardPane.addView(scroll, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
    }

    private void refreshClipboardList() {
        if (clipListContainer == null) return;
        clipListContainer.removeAllViews();

        if (clipHeaderLabel != null) {
            clipHeaderLabel.setText(textInputMode
                ? "Clipboard (TXT Mode) — Tap to Paste in Search"
                : "Clipboard (CMD Mode) — Tap or press ↵ to Run");
        }

        if (clipHistory.isEmpty()) {
            TextView empty = new TextView(activity);
            empty.setText("Copy any command (e.g. 'Add cube then size 4 by 2 by 0.2') from chat/notes, then tap ↻");
            empty.setTextColor(Color.parseColor("#94A3B8"));
            empty.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            empty.setGravity(Gravity.CENTER);
            empty.setPadding(dp(8), dp(18), dp(8), dp(18));
            clipListContainer.addView(empty);
            return;
        }

        final String topItem = clipHistory.get(0);
        String[] rawLines = topItem.split("[\\r\\n]+");
        List<String> validLines = new ArrayList<>();
        for (String rl : rawLines) {
            String t = rl.trim();
            if (!t.isEmpty() && !t.startsWith("#") && !t.startsWith("//")) {
                validLines.add(t);
            }
        }

        if (!textInputMode && validLines.size() > 1) {
            TextView runAllBtn = makeBtn(
                "▶ RUN ALL (" + validLines.size() + " commands)",
                "#15803D", "#FFFFFF", 11, 14,
                v -> executeClipboardItem(topItem));
            LinearLayout.LayoutParams raLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(34));
            raLp.bottomMargin = dp(5);
            clipListContainer.addView(runAllBtn, raLp);

            for (int i = 0; i < validLines.size(); i++) {
                final String lineCmd = validLines.get(i);
                addClipCard((i + 1) + ". " + lineCmd, lineCmd, "#1E293B", "#38BDF8");
            }
        }

        int startIdx = (!textInputMode && validLines.size() > 1) ? 1 : 0;
        for (int i = startIdx; i < clipHistory.size(); i++) {
            final String item = clipHistory.get(i);
            String preview = item.replace("\r", " ").replace("\n", " ↵ ");
            if (preview.length() > 78) {
                preview = preview.substring(0, 75) + "...";
            }
            String bg = (i == 0) ? "#1E3A5F" : "#1F2636";
            String stroke = (i == 0) ? "#38BDF8" : "#475569";
            String prefix = (i == 0) ? "★ " : "";
            addClipCard(prefix + preview, item, bg, stroke);
        }
    }

    private void addClipCard(String displayLabel, final String payload, String bgHex, String strokeHex) {
        TextView card = new TextView(activity);
        card.setText(displayLabel);
        card.setTextColor(Color.parseColor("#F8FAFC"));
        card.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        card.setTypeface(Typeface.DEFAULT_BOLD);
        card.setIncludeFontPadding(false);
        card.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        card.setPadding(dp(10), dp(7), dp(10), dp(7));
        card.setMaxLines(2);
        card.setFocusable(false);
        card.setFocusableInTouchMode(false);
        card.setBackground(roundedBg(bgHex, 7, strokeHex));
        card.setOnClickListener(v -> executeClipboardItem(payload));

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(4);
        clipListContainer.addView(card, lp);
    }

    private void toggleClipboardPane() {
        if (showingClipboard) {
            showClipboardPane(false);
        } else {
            syncSystemClipboard();
            showClipboardPane(true);
            refreshClipboardList();
        }
    }

    private void showClipboardPane(boolean show) {
        showingClipboard = show;
        if (show) {
            showingNumpad = false;
            inkCanvas.setVisibility(View.GONE);
            numpadPane.setVisibility(View.GONE);
            clipboardPane.setVisibility(View.VISIBLE);
            clipToggleBtn.setBackground(roundedBg("#B45309", 7, "#FDE68A"));
            numToggleBtn.setText("123");
            numToggleBtn.setBackground(roundedBg("#253042", 7, "#60A5FA"));
        } else {
            clipboardPane.setVisibility(View.GONE);
            inkCanvas.setVisibility(showingNumpad ? View.GONE : View.VISIBLE);
            numpadPane.setVisibility(showingNumpad ? View.VISIBLE : View.GONE);
            clipToggleBtn.setBackground(roundedBg("#233042", 7, "#475569"));
        }
    }

    private void runTopClipboardItem() {
        syncSystemClipboard();
        if (clipHistory.isEmpty()) {
            flashFeedback("Clipboard is empty", BFVoiceController.STATUS_ERR);
            return;
        }
        refreshClipboardList();
        executeClipboardItem(clipHistory.get(0));
    }

    private void quickPasteAndRunLatest() {
        syncSystemClipboard();
        if (clipHistory.isEmpty()) {
            flashFeedback("Clipboard is empty", BFVoiceController.STATUS_ERR);
            return;
        }
        executeClipboardItem(clipHistory.get(0));
    }

    private void executeClipboardItem(String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            flashFeedback("Empty clipboard item", BFVoiceController.STATUS_ERR);
            return;
        }
        String trimmed = raw.trim();

        if (textInputMode) {
            String singleLine = trimmed.replace("\r", " ").replace("\n", " ");
            BFKeyInjector.sendText(singleLine);
            currentWordBuffer = currentWordBuffer + singleLine;
            lastCommittedChunk = singleLine;
            lastCommittedChunkLen = singleLine.length();
            flashFeedback("Pasted: " + singleLine, BFVoiceController.STATUS_OK);
            return;
        }

        if (trimmed.contains("\n") || trimmed.contains("\r")) {
            voiceController.executeCommandText(trimmed, false);
            return;
        }

        String cleanLine = trimmed.replaceFirst("^(?:\\d+[.)]\\s+|[-*•]\\s+)", "").trim();
        if (cleanLine.isEmpty()) return;

        if (BFKeyInjector.parseExactTransform(cleanLine) != null || BFKeyInjector.isSingleOrFuncKey(cleanLine)) {
            dispatchRecognized(cleanLine, false);
            return;
        }

        voiceController.executeCommandText(cleanLine, false);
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
            recognizeNow(pendingInk, pendingInkGen, appendSpace, false);
            return;
        }
        if (textInputMode) {
            BFKeyInjector.sendText(" ");
            currentWordBuffer = "";
            lastCommittedChunk = "";
            lastCommittedChunkLen = 0;
        } else {
            flashStatus("Write shortcut first");
        }
    }

    private void handleEnterPressed() {
        if (showingClipboard) {
            runTopClipboardItem();
            return;
        }
        if (inkCanvas.hasStrokes() && pendingInk != null) {
            cancelPendingRecognize();
            recognizeNow(pendingInk, pendingInkGen, false, true);
            return;
        }
        currentWordBuffer = "";
        lastCommittedChunk = "";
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
            lastCommittedChunk = "";
            lastCommittedChunkLen = 0;
        });
        return true;
    }

    @Override
    public void onHideTextInput() {
        handler.post(() -> {
            currentWordBuffer = "";
            lastCommittedChunk = "";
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
            if (pendingInk != null && !inkCanvas.isActivelyDrawing()) {
                recognizeNow(pendingInk, pendingInkGen, false, false);
            }
        };
        handler.postDelayed(recognizeTask, delay);
    }

    private void recognizeNow(final Ink inkToRecognize, final int gen, final boolean appendSpaceAfter, final boolean sendEnterAfter) {
        if (!mlReady || mlRecognizer == null) {
            flashStatus("Ink model loading...");
            return;
        }
        // Clear canvas synchronously NOW (only if user is NOT actively drawing a new stroke!)
        // so async ML Kit callbacks can NEVER kill a live stroke mid-draw!
        if (!inkCanvas.clearInkIfGeneration(gen)) {
            return;
        }
        pendingInk = null;
        pendingInkGen = -1;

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
                if (cands == null || cands.isEmpty()) {
                    return;
                }
                String chosen = pickBestCandidate(cands);
                populateCandidateChips(cands, chosen);
                dispatchRecognized(chosen, false);

                if (appendSpaceAfter && textInputMode) {
                    handler.postDelayed(() -> {
                        BFKeyInjector.sendText(" ");
                        currentWordBuffer = "";
                        lastCommittedChunk = "";
                        lastCommittedChunkLen = 0;
                    }, 90);
                }
                if (sendEnterAfter && textInputMode) {
                    handler.postDelayed(() -> {
                        BFKeyInjector.sendKey(KeyEvent.KEYCODE_ENTER);
                        currentWordBuffer = "";
                        lastCommittedChunk = "";
                        lastCommittedChunkLen = 0;
                    }, 150);
                }
            })
            .addOnFailureListener(e -> Log.e(TAG, "Recognition error", e));
    }

    private String pickBestCandidate(List<RecognitionCandidate> cands) {
        String top = cands.get(0).getText().trim();
        if (textInputMode) {
            return top;
        }

        if ("5".equals(top) && cands.size() > 1) {
            String second = cands.get(1).getText().trim();
            if ("S".equalsIgnoreCase(second)) {
                return "S";
            }
        }

        if (top.length() >= 2) {
            int limit = Math.min(5, cands.size());
            for (int i = 0; i < limit; i++) {
                String t = cands.get(i).getText().trim().replaceAll("\\s+", "").toUpperCase();
                if (BFKeyInjector.parseExactTransform(t) != null && t.equals(BFKeyInjector.sanitizeCmdCandidate(t))) {
                    return t;
                }
            }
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

    private void populateCandidateChips(List<RecognitionCandidate> cands, final String committedText) {
        candidateStrip.removeAllViews();
        java.util.LinkedHashSet<String> seen = new java.util.LinkedHashSet<>();
        int added = 0;
        for (int i = 0; i < cands.size() && added < 3; i++) {
            final String rawText = cands.get(i).getText().trim();
            if (rawText.isEmpty()) continue;
            final String display = textInputMode ? rawText : BFKeyInjector.sanitizeCmdCandidate(rawText);
            String dedupKey = display.toLowerCase(java.util.Locale.US);
            if (!seen.add(dedupKey)) continue;
            added++;
            final boolean isAlreadyActive = display.equalsIgnoreCase(committedText);
            TextView chip = makeBtn(display, isAlreadyActive ? "#254E8A" : "#1E2534", "#FFFFFF", 10, 12, v -> {
                // In TXT mode: tapping the active blue chip re-inserts it (great when user places cursor after writing!),
                // while tapping an alternate chip replaces the previous chunk cleanly!
                if (textInputMode && display.equals(lastCommittedChunk)) {
                    BFKeyInjector.sendText(display);
                    currentWordBuffer = currentWordBuffer + display;
                    flashFeedback(display, BFVoiceController.STATUS_OK);
                    return;
                }
                dispatchRecognized(display, true);
            });
            LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(28));
            cLp.rightMargin = dp(4);
            chip.setPadding(dp(8), 0, dp(8), 0);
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
            lastCommittedChunk = clean;
            lastCommittedChunkLen = clean.length();
            return;
        }

        // CMD mode:
        // 1. Exact Multi-Letter Transform (e.g. SX5, SY10, SZ-2, RZ45, GZ3)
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

        // 2. ANY Real Blender Keymap Shortcut (A-Z, 0-9, F1-F12, symbols + Ctrl/Shift/Alt!)
        String norm = BFKeyInjector.sanitizeCmdCandidate(clean);
        if (BFKeyInjector.isSingleOrFuncKey(norm)) {
            BFBlenderBridge.clearStatus();
            String sent = BFKeyInjector.executeShortcut(norm, modCtrl, modShift, modAlt);
            if (!sent.isEmpty()) {
                flashStatus("✓ " + sent);
                clearModifiers();
                scheduleBridgeFeedback();
            }
            return;
        }

        // 3. ANY Real Blender Operator written by name in CMD mode (e.g. "Spin", "Subdivide", "Add cube")
        if (voiceController.tryExecuteUniversalCommand(clean, false)) {
            clearModifiers();
            return;
        }

        flashStatus("Tap TXT for: " + clean);
    }

    private void setTextInputMode(boolean txtMode, boolean showToast) {
        textInputMode = txtMode;
        currentWordBuffer = "";
        lastCommittedChunk = "";
        lastCommittedChunkLen = 0;
        inkCanvas.setTxtModeVisual(txtMode);
        if (textInputMode) {
            modeToggleBtn.setText("TXT");
            modeToggleBtn.setBackground(roundedBg("#92400E", 7, "#FCD34D"));
            inkCanvas.setHintText("TXT Mode — write words (Search / File / Rename) • SPACE for next word");
            spaceBarBtn.setText("SPACE");
            if (showToast) flashStatus("TXT Mode");
        } else {
            modeToggleBtn.setText("CMD");
            modeToggleBtn.setBackground(roundedBg("#2E523A", 7, "#66BB6A"));
            inkCanvas.setHintText("CMD — Any Blender shortcut (G, R, S, Ctrl+Tab, SX5, F3)");
            spaceBarBtn.setText("SEND");
            if (showToast) flashStatus("CMD Mode");
        }
        if (showingClipboard) {
            refreshClipboardList();
        }
    }

    private void showTab(boolean numpad) {
        showingClipboard = false;
        if (clipboardPane != null) {
            clipboardPane.setVisibility(View.GONE);
        }
        if (clipToggleBtn != null) {
            clipToggleBtn.setBackground(roundedBg("#233042", 7, "#475569"));
        }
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
        if (visible) {
            syncSystemClipboard();
            if (showingClipboard) {
                refreshClipboardList();
            }
            if (hudPill != null) {
                hudPill.setVisibility(View.GONE);
            }
            if (BFBlenderBridge.isTextUiActive() && !textInputMode) {
                showTab(false);
                setTextInputMode(true, false);
            }
        } else {
            if (hudPill != null && voiceController != null && voiceController.isListening()) {
                showHudPill("●", "#38BDF8", "Listening...", "#E0F2FE", true);
            }
            cancelPendingRecognize();
            inkCanvas.clearInk();
            candidateStrip.removeAllViews();
            if (textInputMode && !autoOpenedForTextInput) {
                setTextInputMode(false, false);
            }
        }
        if (enforceFullscreen != null) {
            handler.postDelayed(enforceFullscreen, 120);
        }
    }

    private void flashStatus(String msg) {
        int kind = (msg != null && msg.startsWith("✓")) ? BFVoiceController.STATUS_OK : BFVoiceController.STATUS_INFO;
        String clean = (msg != null && msg.startsWith("✓ ")) ? msg.substring(2) : msg;
        flashFeedback(clean, kind);
    }

    private void flashFeedback(String msg, int statusKind) {
        handler.post(() -> {
            handler.removeCallbacks(clearStatusTask);
            boolean isOk = (statusKind == BFVoiceController.STATUS_OK);
            boolean isErr = (statusKind == BFVoiceController.STATUS_ERR);
            String prefix = isOk ? "✓ " : (isErr ? "✕ " : "");
            String textColor = isOk ? "#4ADE80" : (isErr ? "#FACC15" : "#E0F2FE");

            if (isOk && padContainer != null) {
                try {
                    padContainer.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                } catch (Throwable ignored) {}
            }

            if (statusTextView != null) {
                if (msg == null || msg.isEmpty()) {
                    statusTextView.setText("");
                    statusTextView.setVisibility(View.GONE);
                } else {
                    statusTextView.setTextColor(Color.parseColor(textColor));
                    statusTextView.setText(prefix + msg);
                    statusTextView.setVisibility(View.VISIBLE);
                }
            }

            // When keyboard is CLOSED, show the high-contrast Floating Voice Pill!
            if (!padVisible && hudPill != null) {
                boolean micOn = voiceController != null && voiceController.isListening();
                if (msg != null && !msg.isEmpty()) {
                    String icon = isOk ? "✓" : (isErr ? "✕" : "●");
                    String iconHex = isOk ? "#22C55E" : (isErr ? "#FACC15" : "#38BDF8");
                    showHudPill(icon, iconHex, msg, textColor, micOn);
                } else if (micOn) {
                    showHudPill("●", "#38BDF8", "Listening...", "#E0F2FE", true);
                } else {
                    hudPill.setVisibility(View.GONE);
                }
            }

            if (msg != null && !msg.isEmpty()) {
                handler.postDelayed(clearStatusTask, isErr ? 3000 : 2200);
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
    public void onVoiceStateChanged(boolean active, String statusText, int statusKind) {
        handler.post(() -> {
            if (padMicBtn != null) {
                padMicBtn.setText(active ? "STOP" : "MIC");
                padMicBtn.setBackground(roundedBg(
                    active ? "#0284C7" : "#233042",
                    7,
                    active ? "#7DD3FC" : "#475569"));
            }
            flashFeedback(statusText, statusKind);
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
        lastCommittedChunk = text;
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
        handler.removeCallbacks(pollBridgeFeedbackTask);
        voiceController.destroy();
        if (mlRecognizer != null) {
            try { mlRecognizer.close(); } catch (Throwable ignored) {}
            mlRecognizer = null;
        }
    }
}
