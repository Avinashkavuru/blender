package org.blender.blender;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.net.Uri;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import android.graphics.Color;
import android.graphics.Paint;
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
import android.text.Editable;
import android.text.TextWatcher;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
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
import org.json.JSONObject;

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
    private static final String KEY_STEPS_X = "steps_popup_x";
    private static final String KEY_STEPS_Y = "steps_popup_y";
    private static final String KEY_CLIP_HISTORY = "clip_history_json";
    private static final int MAX_CLIP_HISTORY = 15;

    private static final long CMD_RECOGNIZE_DELAY_MS = 1250L;
    private static final long TXT_RECOGNIZE_DELAY_MS = 1550L;

    private final Activity activity;
    private final ViewGroup rootLayout;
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
    private TextView modesMenuBtn;
    private LinearLayout modesDropdown;
    private LinearLayout modesSubBranch;
    private String activeBranchKey = "";
    private LinearLayout partsPane;
    private TextView partsSummaryLabel;
    private ScrollView partsScrollView;
    private LinearLayout partsListContainer;
    private boolean showingPartsList = false;
    private LinearLayout walkPad;
    private boolean showingModesDropdown = false;
    private boolean showingPartsPane = false;
    private boolean showingWalkPad = false;
    private boolean explodedToggleState = false;
    private boolean batchRunningNow = false;
    private boolean partsIsolateMode = false;
    private TextView partsModeHlBtn;
    private TextView partsModeIsoBtn;
    private LinearLayout partsResizeRow;
    private TextView partsSelectedLabel;
    private TextView partsCoordLabel;
    private TextView partsDimWLabel;
    private TextView partsDimDLabel;
    private TextView partsDimHLabel;
    private TextView partsTabSizeBtn;
    private TextView partsTabMoveBtn;
    private TextView partsTabRotBtn;
    private int partsTransformTab = 0; // 0=SIZE, 1=MOVE, 2=ROT
    private String selectedPartName = "";
    private double selectedPartW = 0.0;
    private double selectedPartD = 0.0;
    private double selectedPartH = 0.0;
    private double selectedPartX = 0.0;
    private double selectedPartY = 0.0;
    private double selectedPartZ = 0.0;
    private LinearLayout buildPlayerBar;
    private TextView buildHudMainText;
    private TextView buildHudSubText;
    private TextView buildPauseBtn;
    private TextView buildSpeedBtn;
    private int buildSpeedIdx = 2;
    private final double[] BUILD_SPEEDS = {0.25, 0.5, 1.0, 2.0, 3.0};
    private boolean buildPlayerActive = false;
    private boolean buildPlayerPaused = false;
    private boolean buildPlayerDone = false;
    private BFWalkJoystickView walkJoystick;
    private TextView walkSpeedBtn;
    private int walkSpeedIdx = 1;
    private final float[] WALK_SPEEDS = {0.35f, 0.75f, 1.35f, 2.4f};
    private final String[] WALK_SPEED_LBLS = {"0.25x", "0.5x", "1x", "2x"};
    private float walkJoyX = 0f;
    private float walkJoyY = 0f;
    private float walkBtnZ = 0f;
    private float walkBtnYaw = 0f;
    private final Runnable walkTickTask;
    private LinearLayout stressBar;
    private TextView stressHudMain;
    private TextView stressHudSub;
    private TextView stressSpotBtn;
    private final TextView[] stressLoadBtns = new TextView[5];
    private final double[] stressPresetKgs = {20, 50, 100, 250, 500};
    private double stressLoadKg = 0.0;
    private String stressSpot = "center";
    private boolean stressActive = false;
    private LinearLayout hingeBar;
    private TextView hingeScopeBtn;
    private TextView hingeKindBtn;
    private String hingeScope = "all";
    private String hingeKind = "auto";
    private boolean hingeActive = false;
    private LinearLayout vcamBar;
    private TextView vcamStatusText;
    private TextView vcamRecBtn;
    private TextView vcamSensBtn;
    private SensorManager sensorManager;
    private Sensor rotationSensor;
    private SensorEventListener vcamSensorListener;
    private boolean vcamActive = false;
    private boolean vcamRecording = false;
    private boolean vcamHasBase = false;
    private float vcamBasePitch = 0f;
    private float vcamBaseYaw = 0f;
    private float vcamBaseRoll = 0f;
    private float vcamSmoothPitch = 0f;
    private float vcamSmoothYaw = 0f;
    private float vcamSmoothRoll = 0f;
    private int vcamSensIdx = 1;
    private final float[] VCAM_SENS = {0.6f, 1.0f, 1.6f};
    private long lastVcamSendMs = 0L;
    private float vcamDollyFwd = 0f;
    private float vcamDollyRight = 0f;
    private float vcamDollyUp = 0f;
    private final Runnable vcamDollyTask;
    private static final int REQ_PICK_IMG_FRONT = 9402;
    private static final int REQ_PICK_IMG_SIDE = 9403;
    private String pendingImgMode = "";
    private String pendingImgAxis = "FRONT";
    private String pickedFrontPng = "";
    private String pickedFrontGrid = "";
        private LinearLayout candidateStrip;
    private TextView statusTextView;
    private TextView dockToggleBtn;
    private TextView clipToggleBtn;
    private TextView stepsToggleBtn;
    private TextView langToggleBtn;
    private TextView padMicBtn;

    private TextView modCtrlBtn;
    private TextView modShiftBtn;
    private TextView modAltBtn;

    private FrameLayout contentHost;
    private BFInkCanvasView inkCanvas;
    private LinearLayout numpadPane;
    private LinearLayout clipboardPane;
    private TextView clipHeaderLabel;
    private TextView clipScriptsToggleBtn;
    private EditText scriptTitleInput;
    private LinearLayout clipListContainer;
    private LinearLayout stepsPane;
    private EditText stepsSearchInput;
    private LinearLayout stepEditBanner;
    private TextView stepEditHeader;
    private EditText stepEditInput;
    private TextView stepsMicBtn;
    private ScrollView stepsScrollView;
    private LinearLayout stepsPagerBar;
    private LinearLayout stepsListContainer;
    private TextView stepsPageLabel;
    private long lastShowTextInputMs = 0L;
    private TextView stepsPrevBtn;
    private TextView stepsNextBtn;
    private static final int STEPS_PAGE_SIZE = 50;
    private int stepsPage = 0;
    private BFStepStore.StepRecord editingStep;
    private LinearLayout inkTargetBanner;
    private TextView inkTargetLabel;
    private EditText activeOverlayInput = null;
    private String activeOverlayInputTitle = "";
    private int overlayReturnTab = 0; // 0=none, 1=clip, 2=steps

    private TextView numToggleBtn;
    private TextView spaceBarBtn;
    private TextView bkspBtn;
    private TextView enterBtn;

    private boolean padVisible = false;
    private boolean dockedAtTop = false;
    private boolean autoOpenedForTextInput = false;
    private boolean showingNumpad = false;
    private boolean showingClipboard = false;
    private boolean showingSteps = false;
    private boolean showingSavedScripts = false;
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

    private final BFStepStore stepStore;
    private final BFVoiceController voiceController;
    private final Runnable clearStatusTask = this::clearTransientStatus;
    private final Runnable pollBridgeFeedbackTask = this::pollBridgeFeedback;
    private final Runnable pollStepAcksTask;

    public BFTouchOverlay(Activity activity, ViewGroup rootLayout, Runnable enforceFullscreen) {
        this.activity = activity;
        this.rootLayout = rootLayout;
        this.enforceFullscreen = enforceFullscreen;
        this.prefs = activity.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        DisplayMetrics dm = activity.getResources().getDisplayMetrics();
        this.density = dm.density;
        this.screenW = Math.max(dm.widthPixels, dm.heightPixels);
        this.screenH = Math.min(dm.widthPixels, dm.heightPixels);

        BFBlenderBridge.init(activity);
        this.stepStore = BFStepStore.getInstance(activity);
        this.voiceController = new BFVoiceController(activity, this);
        this.pollStepAcksTask = new Runnable() {
            @Override
            public void run() {
                pollStepAcksAndStatus();
                handler.postDelayed(this, 240L);
            }
        };
        this.walkTickTask = new Runnable() {
            @Override
            public void run() {
                if (!showingWalkPad) return;
                if (Math.abs(walkJoyX) > 0.04f || Math.abs(walkJoyY) > 0.04f
                        || Math.abs(walkBtnZ) > 0.01f || Math.abs(walkBtnYaw) > 0.01f) {
                    float sp = WALK_SPEEDS[walkSpeedIdx];
                    // Quadratic analog curve: tiny thumb pull = millimeter precision, full pull = brisk walk!
                    float qx = Math.signum(walkJoyX) * walkJoyX * walkJoyX * sp;
                    float qy = Math.signum(walkJoyY) * walkJoyY * walkJoyY * sp;
                    BFBlenderBridge.sendWalkVec(qx, qy, walkBtnZ * sp, walkBtnYaw);
                }
                handler.postDelayed(this, 55L);
            }
        };
        this.vcamDollyTask = new Runnable() {
            @Override
            public void run() {
                if (!vcamActive) return;
                if (Math.abs(vcamDollyFwd) > 0.01f || Math.abs(vcamDollyRight) > 0.01f || Math.abs(vcamDollyUp) > 0.01f) {
                    BFBlenderBridge.sendVcamDolly(vcamDollyFwd, vcamDollyRight, vcamDollyUp);
                }
                handler.postDelayed(this, 55L);
            }
        };

        buildTopLeftKeysButton(rootLayout);
        buildFloatingHudPill(rootLayout);
        loadClipHistory();
        buildPadPanel(rootLayout);
        buildFloatingStepsPopup(rootLayout);
        buildModesDropdownMenu(rootLayout);
        buildFloatingPartsPopup(rootLayout);
        buildFloatingWalkPad(rootLayout);
        buildFloatingBuildPlayerBar(rootLayout);
        buildFloatingStressBar(rootLayout);
        buildFloatingVcamBar(rootLayout);
        buildFloatingHingeBar(rootLayout);
        SDLActivity.bfTextInputHook = this;
        initMlKitDigitalInk();
        handler.postDelayed(pollStepAcksTask, 500L);
    }

    private void clearTransientStatus() {
        if (batchRunningNow) {
            return;
        }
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
        padContainer.setFocusable(false);
        padContainer.setFocusableInTouchMode(false);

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
                            if (showingSteps) {
                                layoutFloatingStepsAbovePad(editingStep != null);
                            }
                            if (showingPartsPane) {
                                layoutFloatingPartsAbovePad();
                            }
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

        modeToggleBtn = makeBtn("CMD", "#2E523A", "#C8F7D6", 10, 13, v -> {
            clearOverlayInputTarget();
            setTextInputMode(!textInputMode, true);
        });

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
        stepsToggleBtn = makeBtn("STEPS", "#233042", "#7DD3FC", 9, 12, v -> toggleStepsPane());
        langToggleBtn = makeBtn("EN", "#233042", "#FDE68A", 9, 12, v -> toggleVoiceLang());
        padMicBtn = makeBtn("MIC", "#233042", "#FFFFFF", 10, 13, v -> voiceController.toggleListening());
        padMicBtn.setOnLongClickListener(v -> {
            voiceController.toggleSpeakEnabled();
            return true;
        });
        TextView hideBtn = makeBtn("▼", "#353C4B", "#FFFFFF", 12, 15, v -> {
            autoOpenedForTextInput = false;
            setPadVisible(false);
        });

        modesMenuBtn = makeBtn("▾", "#1E3A5F", "#7DD3FC", 11, 14, v -> toggleModesDropdown());
        addFixed(topBar, modeToggleBtn, dp(44), dp(31), dp(2));
        addFixed(topBar, modesMenuBtn, dp(26), dp(31), dp(4));
        topBar.addView(centerSlot, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        addFixed(topBar, dockToggleBtn, dp(32), dp(31), dp(3));
        addFixed(topBar, clipToggleBtn, dp(44), dp(31), dp(3));
        addFixed(topBar, stepsToggleBtn, dp(50), dp(31), dp(3));
        addFixed(topBar, langToggleBtn, dp(32), dp(31), dp(3));
        addFixed(topBar, padMicBtn, dp(46), dp(31), dp(3));
        addFixed(topBar, hideBtn, dp(32), dp(31), 0);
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

        LinearLayout rightCol = new LinearLayout(activity);
        rightCol.setOrientation(LinearLayout.VERTICAL);
        rightCol.setFocusable(false);

        inkTargetBanner = new LinearLayout(activity);
        inkTargetBanner.setOrientation(LinearLayout.HORIZONTAL);
        inkTargetBanner.setGravity(Gravity.CENTER_VERTICAL);
        inkTargetBanner.setPadding(dp(8), dp(2), dp(6), dp(2));
        inkTargetBanner.setBackground(roundedBg("#451A03", 7, "#F59E0B"));
        inkTargetBanner.setVisibility(View.GONE);
        inkTargetBanner.setFocusable(false);
        LinearLayout.LayoutParams tbBannerLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(26));
        tbBannerLp.bottomMargin = dp(3);

        inkTargetLabel = new TextView(activity);
        inkTargetLabel.setTextColor(Color.parseColor("#FDE68A"));
        inkTargetLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        inkTargetLabel.setTypeface(Typeface.DEFAULT_BOLD);
        inkTargetLabel.setIncludeFontPadding(false);
        inkTargetLabel.setSingleLine(true);
        inkTargetBanner.addView(inkTargetLabel, new LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView doneWriteBtn = makeBtn("DONE ✓", "#15803D", "#FFFFFF", 9, 11, v -> finishOverlayInkWrite());
        addFixed(inkTargetBanner, doneWriteBtn, dp(62), dp(22), 0);
        rightCol.addView(inkTargetBanner, tbBannerLp);

        contentHost = new FrameLayout(activity);
        contentHost.setFocusable(false);
        rightCol.addView(contentHost, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        body.addView(rightCol, new LinearLayout.LayoutParams(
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
            } else if (activeOverlayInput != null) {
                backspaceActiveOverlayInput(1);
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
            if (activeOverlayInput != null) {
                activeOverlayInput.setText("");
                refreshInkTargetBanner();
            } else {
                BFKeyInjector.sendClearTextField();
            }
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
        inkCanvas.setFocusable(false);
        inkCanvas.setFocusableInTouchMode(false);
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

        clipScriptsToggleBtn = makeBtn("SAVED", "#1E3A5F", "#93C5FD", 9, 12, v -> {
            showingSavedScripts = !showingSavedScripts;
            clipScriptsToggleBtn.setBackground(roundedBg(
                showingSavedScripts ? "#2563EB" : "#1E3A5F", 7, showingSavedScripts ? "#93C5FD" : "#475569"));
            refreshClipboardList();
        });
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

        addFixed(header, clipScriptsToggleBtn, dp(52), dp(26), dp(4));
        addFixed(header, runTopBtn, dp(44), dp(26), dp(4));
        addFixed(header, refreshBtn, dp(32), dp(26), dp(4));
        addFixed(header, clearClipBtn, dp(42), dp(26), 0);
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

        if (showingSavedScripts) {
            if (clipHeaderLabel != null) {
                clipHeaderLabel.setText("SQLite Saved Scripts — Tap ▶ RUN or LOAD");
            }
            renderSavedScriptsIntoClipContainer();
            return;
        }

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

            int previewCap = Math.min(20, validLines.size());
            for (int i = 0; i < previewCap; i++) {
                final String lineCmd = validLines.get(i);
                addClipCard((i + 1) + ". " + lineCmd, lineCmd, "#1E293B", "#38BDF8");
            }
            if (validLines.size() > previewCap) {
                TextView moreNote = new TextView(activity);
                moreNote.setText("... +" + (validLines.size() - previewCap) + " more steps (Tap ▶ RUN ALL above)");
                moreNote.setTextColor(Color.parseColor("#93C5FD"));
                moreNote.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
                moreNote.setTypeface(Typeface.DEFAULT_BOLD);
                moreNote.setGravity(Gravity.CENTER);
                moreNote.setPadding(dp(6), dp(6), dp(6), dp(6));
                clipListContainer.addView(moreNote);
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
            clearOverlayInputTarget();
            inkCanvas.setVisibility(View.GONE);
            numpadPane.setVisibility(View.GONE);
            clipboardPane.setVisibility(View.VISIBLE);
            clipToggleBtn.setBackground(roundedBg("#B45309", 7, "#FDE68A"));
            numToggleBtn.setText("123");
            numToggleBtn.setBackground(roundedBg("#253042", 7, "#60A5FA"));
        } else {
            clearOverlayInputTarget();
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
            runNativeFastBatch(trimmed, "clip");
            return;
        }

        String cleanLine = trimmed.replaceFirst("^(?:\\d+[.)]\\s+|[-*•]\\s+)", "").trim();
        if (cleanLine.isEmpty()) return;

        if (BFKeyInjector.parseExactTransform(cleanLine) != null || BFKeyInjector.isSingleOrFuncKey(cleanLine)) {
            dispatchRecognized(cleanLine, false);
            return;
        }

        if (cleanLine.toLowerCase(java.util.Locale.US).contains(" then ")) {
            String[] chainParts = cleanLine.split("(?i)\\s+then\\s+");
            StringBuilder multi = new StringBuilder();
            for (int i = 0; i < chainParts.length; i++) {
                String cp = chainParts[i].trim();
                if (!cp.isEmpty()) {
                    if (multi.length() > 0) multi.append("\n");
                    multi.append(cp);
                }
            }
            if (multi.length() > 0) {
                runNativeFastBatch(multi.toString(), "clip");
                return;
            }
        }

        String fixedSingle = BFBlenderBridge.fixCommandTypos(cleanLine);
        long sid = stepStore.insertStep("clip1", "", fixedSingle, "QUEUED");
        BFBlenderBridge.clearStatus();
        if (BFBlenderBridge.isReady() && BFBlenderBridge.sendNaturalCommand(fixedSingle, sid)) {
            flashFeedback("→ " + fixedSingle, BFVoiceController.STATUS_INFO);
            scheduleBridgeFeedback();
        } else {
            voiceController.executeCommandText(fixedSingle, false);
        }
    }


    private void runNativeFastBatch(String scriptBody, String tag) {
        if (scriptBody == null || scriptBody.trim().isEmpty()) {
            flashFeedback("Empty script", BFVoiceController.STATUS_ERR);
            return;
        }
        String[] rawLines = scriptBody.split("[\\r\\n]+");
        List<String> cmds = new ArrayList<>();
        for (int i = 0; i < rawLines.length; i++) {
            String l = rawLines[i].trim();
            if (l.isEmpty() || l.startsWith("#") || l.startsWith("//")) continue;
            l = l.replaceFirst("^(?:\\d+[.)]\\s+|[-*•]\\s+)", "").trim();
            if (!l.isEmpty()) {
                if (BFTeluguTranslator.looksLikeTenglish(l)) {
                    l = BFTeluguTranslator.translateTenglishSync(l);
                }
                cmds.add(BFBlenderBridge.fixCommandTypos(l));
            }
        }
        if (cmds.isEmpty()) {
            flashFeedback("No valid commands", BFVoiceController.STATUS_ERR);
            return;
        }
        if (!BFBlenderBridge.isReady()) {
            flashFeedback("Bridge starting... retry", BFVoiceController.STATUS_ERR);
            return;
        }
        String batchId = tag + "_" + System.currentTimeMillis();
        List<Long> stepIds = stepStore.insertBatchSteps(batchId, cmds);
        BFBlenderBridge.clearStatus();
        BFBlenderBridge.sendBatch(batchId, cmds, stepIds);
        batchRunningNow = true;
        flashFeedback("Building 0/" + cmds.size() + "...", BFVoiceController.STATUS_INFO);
        hideSoftKeyboard();
        if (showingSteps) {
            refreshStepsList();
        }
    }

    private void renderSavedScriptsIntoClipContainer() {
        // Save-current-clipboard mini bar
        LinearLayout saveRow = new LinearLayout(activity);
        saveRow.setOrientation(LinearLayout.HORIZONTAL);
        saveRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams srLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(30));
        srLp.bottomMargin = dp(5);

        scriptTitleInput = new EditText(activity);
        scriptTitleInput.setHint("Tap + MIC or ✎ for script title...");
        scriptTitleInput.setHintTextColor(Color.parseColor("#94A3B8"));
        scriptTitleInput.setTextColor(Color.parseColor("#FFFFFF"));
        scriptTitleInput.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        scriptTitleInput.setSingleLine(true);
        scriptTitleInput.setShowSoftInputOnFocus(false);
        scriptTitleInput.setFocusable(false);
        scriptTitleInput.setFocusableInTouchMode(false);
        scriptTitleInput.setPadding(dp(8), dp(2), dp(8), dp(2));
        scriptTitleInput.setBackground(roundedBg("#0F172A", 6, "#475569"));
        scriptTitleInput.setOnClickListener(v -> targetOverlayInput(scriptTitleInput, "Script Title", 1, false));
        LinearLayout.LayoutParams tiLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
        tiLp.rightMargin = dp(4);
        saveRow.addView(scriptTitleInput, tiLp);

        TextView writeTitleBtn = makeBtn("✎", "#92400E", "#FDE68A", 12, 14, v ->
            targetOverlayInput(scriptTitleInput, "Script Title", 1, true));
        addFixed(saveRow, writeTitleBtn, dp(32), dp(28), dp(4));

        TextView saveBtn = makeBtn("SAVE", "#15803D", "#FFFFFF", 10, 12, v -> {
            syncSystemClipboard();
            if (clipHistory.isEmpty()) {
                flashFeedback("Copy a script first", BFVoiceController.STATUS_ERR);
                return;
            }
            String title = scriptTitleInput != null ? scriptTitleInput.getText().toString().trim() : "";
            stepStore.saveScript(title, clipHistory.get(0));
            if (scriptTitleInput != null) scriptTitleInput.setText("");
            hideSoftKeyboard();
            refreshClipboardList();
            flashFeedback("Script saved to SQLite", BFVoiceController.STATUS_OK);
        });
        addFixed(saveRow, saveBtn, dp(52), dp(28), 0);
        clipListContainer.addView(saveRow, srLp);

        List<BFStepStore.SavedScript> scripts = stepStore.getAllScripts("");
        for (int i = 0; i < scripts.size(); i++) {
            final BFStepStore.SavedScript sc = scripts.get(i);
            LinearLayout row = new LinearLayout(activity);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(8), dp(5), dp(6), dp(5));
            row.setBackground(roundedBg("#1E293B", 7, "#475569"));
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rlp.bottomMargin = dp(4);

            TextView tvTitle = new TextView(activity);
            tvTitle.setText(sc.title + " (" + sc.stepCount + ")");
            tvTitle.setTextColor(Color.parseColor("#F8FAFC"));
            tvTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            tvTitle.setTypeface(Typeface.DEFAULT_BOLD);
            tvTitle.setIncludeFontPadding(false);
            tvTitle.setSingleLine(true);
            row.addView(tvTitle, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            TextView btnLoad = makeBtn("LOAD", "#334155", "#FFFFFF", 9, 11, v -> {
                clipHistory.remove(sc.body);
                clipHistory.add(0, sc.body);
                saveClipHistory();
                showingSavedScripts = false;
                if (clipScriptsToggleBtn != null) {
                    clipScriptsToggleBtn.setBackground(roundedBg("#1E3A5F", 7, "#475569"));
                }
                refreshClipboardList();
                flashFeedback("Loaded: " + sc.title, BFVoiceController.STATUS_OK);
            });
            TextView btnRun = makeBtn("▶ RUN", "#15803D", "#FFFFFF", 9, 11, v -> runNativeFastBatch(sc.body, "script"));
            TextView btnDel = makeBtn("×", "#5C2626", "#FECACA", 11, 13, v -> {
                stepStore.deleteScript(sc.id);
                refreshClipboardList();
            });
            addFixed(row, btnLoad, dp(46), dp(26), dp(4));
            addFixed(row, btnRun, dp(52), dp(26), dp(4));
            addFixed(row, btnDel, dp(28), dp(26), 0);
            clipListContainer.addView(row, rlp);
        }
    }

    private void buildFloatingStepsPopup(ViewGroup rootLayout) {
        int popW = Math.max(dp(340), Math.min(Math.round(screenW * 0.64f), dp(580)));
        int popH = Math.max(dp(210), Math.min(Math.round(screenH * 0.64f), dp(340)));

        stepsPane = new LinearLayout(activity);
        stepsPane.setOrientation(LinearLayout.VERTICAL);
        stepsPane.setBackground(roundedBg("#F2111827", 12, "#38BDF8"));
        stepsPane.setPadding(dp(8), dp(6), dp(8), dp(6));
        stepsPane.setVisibility(View.GONE);
        stepsPane.setClickable(true);
        stepsPane.setFocusable(false);
        stepsPane.setFocusableInTouchMode(false);

        // --- 1. DRAGGABLE HEADER BAR (Drag anywhere like KEYS!) ---
        LinearLayout titleBar = new LinearLayout(activity);
        titleBar.setOrientation(LinearLayout.HORIZONTAL);
        titleBar.setGravity(Gravity.CENTER_VERTICAL);
        titleBar.setBackground(roundedBg("#1E293B", 8, "#334155"));
        titleBar.setPadding(dp(8), dp(3), dp(5), dp(3));
        LinearLayout.LayoutParams tbLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(34));
        tbLp.bottomMargin = dp(5);

        TextView dragTitle = new TextView(activity);
        dragTitle.setText("☰  STEPS  (Drag to move)");
        dragTitle.setTextColor(Color.parseColor("#7DD3FC"));
        dragTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        dragTitle.setTypeface(Typeface.DEFAULT_BOLD);
        dragTitle.setIncludeFontPadding(false);
        dragTitle.setSingleLine(true);
        titleBar.addView(dragTitle, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView syncBtn = makeBtn("↻", "#1E3A5F", "#93C5FD", 12, 15, v -> {
            pollStepAcksAndStatus();
            refreshStepsList();
            flashFeedback("Steps synced", BFVoiceController.STATUS_INFO);
        });
        TextView clrStepsBtn = makeBtn("CLR ALL", "#5C2626", "#FECACA", 9, 11, v -> {
            stepStore.clearAllSteps();
            if (stepsSearchInput != null) stepsSearchInput.setText("");
            stepsPage = 0;
            cancelStepEdit();
            refreshStepsList();
            flashFeedback("Steps cleared", BFVoiceController.STATUS_INFO);
        });
        TextView closePopBtn = makeBtn("×", "#334155", "#FFFFFF", 13, 16, v -> showStepsPane(false));

        stepsMicBtn = makeBtn("MIC", "#1E3A5F", "#FFFFFF", 9, 12, v -> voiceController.toggleListening());
        addFixed(titleBar, stepsMicBtn, dp(46), dp(26), dp(4));
        addFixed(titleBar, syncBtn, dp(32), dp(26), dp(4));
        addFixed(titleBar, clrStepsBtn, dp(54), dp(26), dp(4));
        addFixed(titleBar, closePopBtn, dp(30), dp(26), 0);
        stepsPane.addView(titleBar, tbLp);

        titleBar.setOnTouchListener(new View.OnTouchListener() {
            float downRawX, downRawY;
            int startLeft, startTop;

            @Override
            public boolean onTouch(View v, MotionEvent event) {
                RelativeLayout.LayoutParams cur = (RelativeLayout.LayoutParams) stepsPane.getLayoutParams();
                switch (event.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        downRawX = event.getRawX();
                        downRawY = event.getRawY();
                        startLeft = cur.leftMargin;
                        startTop = cur.topMargin;
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        float dx = event.getRawX() - downRawX;
                        float dy = event.getRawY() - downRawY;
                        cur.leftMargin = Math.max(dp(4), Math.min(Math.round(startLeft + dx), screenW - cur.width - dp(4)));
                        cur.topMargin = Math.max(dp(4), Math.min(Math.round(startTop + dy), screenH - cur.height - dp(4)));
                        stepsPane.setLayoutParams(cur);
                        return true;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        prefs.edit()
                            .putInt(KEY_STEPS_X, cur.leftMargin)
                            .putInt(KEY_STEPS_Y, cur.topMargin)
                            .apply();
                        return true;
                }
                return false;
            }
        });

        // --- 2. SEARCH BAR (Zero Gboard + 1-tap Clear Search × + ML Kit ✎) ---
        LinearLayout searchRow = new LinearLayout(activity);
        searchRow.setOrientation(LinearLayout.HORIZONTAL);
        searchRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams srLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(32));
        srLp.bottomMargin = dp(5);

        stepsSearchInput = new EditText(activity);
        stepsSearchInput.setHint("Search #step, object, or command (Tap ✎ or MIC)...");
        stepsSearchInput.setHintTextColor(Color.parseColor("#94A3B8"));
        stepsSearchInput.setTextColor(Color.WHITE);
        stepsSearchInput.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        stepsSearchInput.setSingleLine(true);
        stepsSearchInput.setShowSoftInputOnFocus(false);
        stepsSearchInput.setFocusable(false);
        stepsSearchInput.setFocusableInTouchMode(false);
        stepsSearchInput.setPadding(dp(8), dp(2), dp(8), dp(2));
        stepsSearchInput.setBackground(roundedBg("#0F172A", 6, "#475569"));
        stepsSearchInput.setOnClickListener(v -> targetOverlayInput(stepsSearchInput, "Search Steps", 2, true));
        LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
        sLp.rightMargin = dp(4);
        searchRow.addView(stepsSearchInput, sLp);

        TextView clearSearchBtn = makeBtn("×", "#334155", "#FCA5A5", 12, 14, v -> {
            stepsSearchInput.setText("");
            stepsPage = 0;
            if (activeOverlayInput == stepsSearchInput) {
                clearOverlayInputTarget();
            }
            refreshStepsList();
        });
        TextView writeSearchBtn = makeBtn("✎", "#92400E", "#FDE68A", 12, 15, v ->
            targetOverlayInput(stepsSearchInput, "Search Steps", 2, true));
        addFixed(searchRow, clearSearchBtn, dp(30), dp(28), dp(4));
        addFixed(searchRow, writeSearchBtn, dp(36), dp(28), 0);
        stepsPane.addView(searchRow, srLp);

        // --- 3. SPACIOUS INLINE EDIT + BLUE CHIP ▶ REBUILD CARD (Shown when EDIT is tapped!) ---
        stepEditBanner = new LinearLayout(activity);
        stepEditBanner.setOrientation(LinearLayout.VERTICAL);
        stepEditBanner.setPadding(dp(8), dp(6), dp(8), dp(6));
        stepEditBanner.setBackground(roundedBg("#0F2942", 8, "#38BDF8"));
        stepEditBanner.setVisibility(View.GONE);
        LinearLayout.LayoutParams ebLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ebLp.bottomMargin = dp(6);

        LinearLayout editTopRow = new LinearLayout(activity);
        editTopRow.setOrientation(LinearLayout.HORIZONTAL);
        editTopRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams etLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(24));
        etLp.bottomMargin = dp(4);

        stepEditHeader = new TextView(activity);
        stepEditHeader.setTextColor(Color.parseColor("#7DD3FC"));
        stepEditHeader.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        stepEditHeader.setTypeface(Typeface.DEFAULT_BOLD);
        stepEditHeader.setIncludeFontPadding(false);
        editTopRow.addView(stepEditHeader, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView clearEditBtn = makeBtn("CLR", "#334155", "#FCA5A5", 9, 11, v -> {
            if (stepEditInput != null) {
                stepEditInput.setText("");
                refreshInkTargetBanner();
            }
        });
        TextView cancelEditBtn = makeBtn("×", "#334155", "#FFFFFF", 12, 14, v -> cancelStepEdit());
        addFixed(editTopRow, clearEditBtn, dp(42), dp(22), dp(4));
        addFixed(editTopRow, cancelEditBtn, dp(28), dp(22), 0);
        stepEditBanner.addView(editTopRow, etLp);

        LinearLayout editInputRow = new LinearLayout(activity);
        editInputRow.setOrientation(LinearLayout.HORIZONTAL);
        editInputRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams eirLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(36));

        stepEditInput = new EditText(activity);
        stepEditInput.setTextColor(Color.WHITE);
        stepEditInput.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        stepEditInput.setSingleLine(true);
        stepEditInput.setShowSoftInputOnFocus(false);
        stepEditInput.setFocusable(false);
        stepEditInput.setFocusableInTouchMode(false);
        stepEditInput.setPadding(dp(8), dp(2), dp(8), dp(2));
        stepEditInput.setBackground(roundedBg("#09121E", 6, "#F59E0B"));
        stepEditInput.setOnClickListener(v -> targetOverlayInput(stepEditInput, "Edit Step", 2, true));
        LinearLayout.LayoutParams eiLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
        eiLp.rightMargin = dp(5);
        editInputRow.addView(stepEditInput, eiLp);

        TextView writeEditBtn = makeBtn("✎", "#92400E", "#FDE68A", 12, 15, v ->
            targetOverlayInput(stepEditInput, "Edit Step", 2, true));
        TextView rebuildChip = makeBtn("▶ REBUILD", "#2563EB", "#FFFFFF", 10, 13, v -> executeBlueChipRebuild());
        rebuildChip.setBackground(roundedBg("#2563EB", 14, "#93C5FD"));
        addFixed(editInputRow, writeEditBtn, dp(36), dp(34), dp(5));
        addFixed(editInputRow, rebuildChip, dp(90), dp(34), 0);
        stepEditBanner.addView(editInputRow, eirLp);

        stepsPane.addView(stepEditBanner, ebLp);

        // --- 4. SPACIOUS SCROLLABLE STEPS LIST ---
        stepsScrollView = new ScrollView(activity);
        stepsScrollView.setVerticalScrollBarEnabled(true);
        stepsScrollView.setFocusable(false);
        stepsListContainer = new LinearLayout(activity);
        stepsListContainer.setOrientation(LinearLayout.VERTICAL);
        stepsScrollView.addView(stepsListContainer, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        stepsPane.addView(stepsScrollView, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        // --- 5. PAGINATION FOOTER (Handles 2,000+ Steps Effortlessly) ---
        stepsPagerBar = new LinearLayout(activity);
        stepsPagerBar.setOrientation(LinearLayout.HORIZONTAL);
        stepsPagerBar.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout pagerBar = stepsPagerBar;
        LinearLayout.LayoutParams pgLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(28));
        pgLp.topMargin = dp(5);

        stepsPrevBtn = makeBtn("◀ PREV", "#1E293B", "#93C5FD", 10, 12, v -> {
            if (stepsPage > 0) {
                stepsPage--;
                refreshStepsList();
            }
        });
        stepsPageLabel = new TextView(activity);
        stepsPageLabel.setText("0 steps");
        stepsPageLabel.setTextColor(Color.parseColor("#CBD5E1"));
        stepsPageLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        stepsPageLabel.setTypeface(Typeface.DEFAULT_BOLD);
        stepsPageLabel.setGravity(Gravity.CENTER);
        stepsPageLabel.setIncludeFontPadding(false);
        stepsNextBtn = makeBtn("NEXT ▶", "#1E293B", "#93C5FD", 10, 12, v -> {
            stepsPage++;
            refreshStepsList();
        });
        addFixed(pagerBar, stepsPrevBtn, dp(68), dp(26), dp(6));
        pagerBar.addView(stepsPageLabel, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        addFixed(pagerBar, stepsNextBtn, dp(68), dp(26), 0);
        stepsPane.addView(pagerBar, pgLp);

        stepsSearchInput.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                stepsPage = 0;
                refreshStepsList();
            }
            @Override public void afterTextChanged(Editable s) {}
        });

        int defX = Math.max(dp(58), (screenW - popW) / 2);
        int defY = dp(26);
        int savedX = Math.max(dp(4), Math.min(prefs.getInt(KEY_STEPS_X, defX), screenW - popW - dp(4)));
        int savedY = Math.max(dp(4), Math.min(prefs.getInt(KEY_STEPS_Y, defY), screenH - popH - dp(4)));

        RelativeLayout.LayoutParams popLp = new RelativeLayout.LayoutParams(popW, popH);
        popLp.leftMargin = savedX;
        popLp.topMargin = savedY;
        rootLayout.addView(stepsPane, popLp);
    }

    private void toggleStepsPane() {
        showStepsPane(!showingSteps);
    }

    private void layoutFloatingStepsAbovePad(boolean compactForEditing) {
        if (stepsPane == null) return;
        RelativeLayout.LayoutParams lp = (RelativeLayout.LayoutParams) stepsPane.getLayoutParams();
        if (lp == null) return;

        // Show compact Edit-only card when actively editing so 3D viewport + keyboard MIC bar stay 100% unobstructed!
        if (stepsScrollView != null) {
            stepsScrollView.setVisibility(compactForEditing ? View.GONE : View.VISIBLE);
        }
        if (stepsPagerBar != null) {
            stepsPagerBar.setVisibility(compactForEditing ? View.GONE : View.VISIBLE);
        }

        int padH = 0;
        if (padVisible && padContainer != null && !dockedAtTop) {
            ViewGroup.LayoutParams plp = padContainer.getLayoutParams();
            padH = (plp != null && plp.height > 0) ? plp.height : dp(220);
        }

        if (compactForEditing) {
            lp.height = ViewGroup.LayoutParams.WRAP_CONTENT;
            lp.topMargin = dp(6);
        } else if (padVisible && !dockedAtTop) {
            // Strictly fit ABOVE padContainer with an 8dp gap so MIC, EN/తె, CLIP, STEPS, ▼ are NEVER covered!
            int availH = Math.max(dp(116), screenH - padH - dp(14));
            lp.height = availH;
            lp.topMargin = dp(4);
        } else {
            int fullH = Math.max(dp(210), Math.min(Math.round(screenH * 0.64f), dp(340)));
            lp.height = fullH;
            int savedY = prefs.getInt(KEY_STEPS_Y, dp(26));
            lp.topMargin = Math.max(dp(4), Math.min(savedY, screenH - fullH - dp(4)));
        }
        stepsPane.setLayoutParams(lp);
        stepsPane.bringToFront();
    }

    private void showStepsPane(boolean show) {
        showingSteps = show;
        if (show) {
            pollStepAcksAndStatus();
            if (stepsPane != null) {
                stepsPane.setVisibility(View.VISIBLE);
                layoutFloatingStepsAbovePad(editingStep != null);
            }
            if (stepsToggleBtn != null) {
                stepsToggleBtn.setBackground(roundedBg("#2563EB", 7, "#93C5FD"));
            }
            refreshStepsList();
        } else {
            cancelStepEdit();
            if (activeOverlayInput == stepsSearchInput) {
                clearOverlayInputTarget();
            }
            if (stepsPane != null) {
                stepsPane.setVisibility(View.GONE);
            }
            if (stepsToggleBtn != null) {
                stepsToggleBtn.setBackground(roundedBg("#233042", 7, "#475569"));
            }
        }
    }

    private void startStepEdit(BFStepStore.StepRecord step) {
        if (step == null) return;
        editingStep = step;
        String objLbl = (step.objName == null || step.objName.isEmpty()) ? "Scene" : step.objName;
        stepEditHeader.setText("Editing #" + step.stepNum + "  •  " + objLbl);
        stepEditInput.setText(step.command);
        stepEditInput.setSelection(stepEditInput.getText().length());
        stepEditBanner.setVisibility(View.VISIBLE);
        if (step.objName != null && !step.objName.trim().isEmpty()) {
            BFBlenderBridge.sendHighlightObject(step.objName);
        }
        if (!padVisible) {
            setPadVisible(true);
        }
        targetOverlayInput(stepEditInput, "#" + step.stepNum + " " + objLbl, 2, true);
        layoutFloatingStepsAbovePad(true);
    }

    private void cancelStepEdit() {
        editingStep = null;
        if (activeOverlayInput == stepEditInput) {
            clearOverlayInputTarget();
        }
        if (stepEditBanner != null) {
            stepEditBanner.setVisibility(View.GONE);
        }
        if (showingSteps) {
            layoutFloatingStepsAbovePad(false);
        }
        BFBlenderBridge.sendClearHighlight();
    }

    private void executeBlueChipRebuild() {
        if (editingStep == null) return;
        String updated = BFBlenderBridge.fixCommandTypos(stepEditInput.getText().toString().trim());
        if (updated.isEmpty()) return;
        stepStore.updateStepCommand(editingStep.id, updated);
        String targetObj = editingStep.objName;
        if (targetObj != null && !targetObj.trim().isEmpty()) {
            List<String> recipe = stepStore.getRecipeForObject(targetObj);
            if (!recipe.isEmpty()) {
                BFBlenderBridge.sendRebuildObject(targetObj, recipe, editingStep.id, updated);
                flashFeedback("Rebuilding " + targetObj + " (" + recipe.size() + " steps)...", BFVoiceController.STATUS_INFO);
            } else {
                BFBlenderBridge.sendNaturalCommand(updated, editingStep.id);
                flashFeedback("Re-ran #" + editingStep.stepNum, BFVoiceController.STATUS_INFO);
            }
        } else {
            BFBlenderBridge.sendNaturalCommand(updated, editingStep.id);
            flashFeedback("Re-ran #" + editingStep.stepNum, BFVoiceController.STATUS_INFO);
        }
        editingStep = null;
        clearOverlayInputTarget();
        if (stepEditBanner != null) {
            stepEditBanner.setVisibility(View.GONE);
        }
        setTextInputMode(false, false);
        if (showingSteps) {
            layoutFloatingStepsAbovePad(false);
        }
        refreshStepsList();
    }

    private void refreshStepsList() {
        if (stepsListContainer == null) return;
        stepsListContainer.removeAllViews();
        String q = stepsSearchInput != null ? stepsSearchInput.getText().toString().trim() : "";
        int total = stepStore.getStepCount(q);
        int maxPage = Math.max(0, (total - 1) / STEPS_PAGE_SIZE);
        if (stepsPage > maxPage) stepsPage = maxPage;
        if (stepsPageLabel != null) {
            stepsPageLabel.setText(total == 0
                ? (q.isEmpty() ? "0 steps" : "0 matches for '" + q + "'")
                : ("Page " + (stepsPage + 1) + "/" + (maxPage + 1) + "  •  " + total + " steps"));
        }
        if (stepsPrevBtn != null) stepsPrevBtn.setAlpha(stepsPage > 0 ? 1.0f : 0.35f);
        if (stepsNextBtn != null) stepsNextBtn.setAlpha(stepsPage < maxPage ? 1.0f : 0.35f);
        List<BFStepStore.StepRecord> records = stepStore.getStepsPage(q, STEPS_PAGE_SIZE, stepsPage * STEPS_PAGE_SIZE);
        if (records.isEmpty()) {
            TextView empty = new TextView(activity);
            empty.setText(q.isEmpty()
                ? "No steps recorded yet. Run commands from CLIP, MIC, or Handwriting."
                : "No steps match '" + q + "'. Tap × in search bar to show all steps.");
            empty.setTextColor(Color.parseColor("#94A3B8"));
            empty.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
            empty.setGravity(Gravity.CENTER);
            empty.setPadding(dp(12), dp(22), dp(12), dp(22));
            stepsListContainer.addView(empty);
            return;
        }
        for (int i = 0; i < records.size(); i++) {
            final BFStepStore.StepRecord rec = records.get(i);
            LinearLayout row = new LinearLayout(activity);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setMinimumHeight(dp(42));
            row.setPadding(dp(7), dp(5), dp(7), dp(5));
            row.setBackground(roundedBg("#1E293B", 8, "#334155"));
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rlp.bottomMargin = dp(5);

            TextView tvNum = makeBtn("#" + rec.stepNum, "#0F172A", "#93C5FD", 10, 12, null);
            String objLbl = (rec.objName == null || rec.objName.isEmpty()) ? "Scene" : rec.objName;
            TextView tvObj = makeBtn(objLbl, "#1E3A5F", "#38BDF8", 10, 12, null);
            addFixed(row, tvNum, dp(42), dp(30), dp(5));
            addFixed(row, tvObj, dp(84), dp(30), dp(7));

            TextView tvCmd = new TextView(activity);
            tvCmd.setText(rec.command);
            tvCmd.setTextColor(Color.parseColor("#F8FAFC"));
            tvCmd.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
            tvCmd.setTypeface(Typeface.DEFAULT_BOLD);
            tvCmd.setIncludeFontPadding(false);
            tvCmd.setMaxLines(2);
            row.addView(tvCmd, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            TextView btnEdit = makeBtn("EDIT", "#2563EB", "#FFFFFF", 11, 13, v -> startStepEdit(rec));
            btnEdit.setBackground(roundedBg("#2563EB", 8, "#93C5FD"));
            addFixed(row, btnEdit, dp(60), dp(34), 0);
            stepsListContainer.addView(row, rlp);
        }
    }
    private void pollStepAcksAndStatus() {
        List<BFBlenderBridge.StepAck> acks = BFBlenderBridge.consumeStepAcks();
        if (!acks.isEmpty()) {
            for (int i = 0; i < acks.size(); i++) {
                BFBlenderBridge.StepAck a = acks.get(i);
                if (a.stepId > 0) {
                    stepStore.updateStepResult(a.stepId, a.objName, a.ok ? "OK" : "ERR");
                }
            }
            if (showingSteps) {
                refreshStepsList();
            }
        }
        String partsJson = BFBlenderBridge.consumePartsReportJson();
        if (partsJson != null && !partsJson.isEmpty()) {
            populatePartsPopupFromJson(partsJson);
        }
        String buildHudJson = BFBlenderBridge.consumeBuildHudJson();
        if (buildHudJson != null && !buildHudJson.isEmpty()) {
            updateBuildPlayerHud(buildHudJson);
        }
        String stressHudJson = BFBlenderBridge.consumeStressHudJson();
        if (stressHudJson != null && !stressHudJson.isEmpty()) {
            updateStressHud(stressHudJson);
        }
        String activePartJson = BFBlenderBridge.consumeActivePartJson();
        if (activePartJson != null && !activePartJson.isEmpty()) {
            updateActivePartHud(activePartJson);
        }
        String st = BFBlenderBridge.consumeStatus();
        if (st != null && !st.isEmpty()) {
            if (st.startsWith("PROG|")) {
                batchRunningNow = true;
                flashFeedback(st.substring(5).trim(), BFVoiceController.STATUS_INFO);
            } else if (st.startsWith("OK|")) {
                batchRunningNow = false;
                flashFeedback(st.substring(3).trim(), BFVoiceController.STATUS_OK);
            } else if (st.startsWith("ERR|")) {
                batchRunningNow = false;
                flashFeedback(st.substring(4).trim(), BFVoiceController.STATUS_ERR);
            } else {
                flashFeedback(st, BFVoiceController.STATUS_INFO);
            }
        }
    }

    private void toggleVoiceLang() {
        if (voiceController == null) return;
        voiceController.toggleVoiceLanguage();
        boolean te = voiceController.isTeluguVoiceMode();
        if (langToggleBtn != null) {
            langToggleBtn.setText(te ? "తె" : "EN");
            langToggleBtn.setBackground(roundedBg(te ? "#0F766E" : "#233042", 7, te ? "#5EEAD4" : "#475569"));
        }
    }

    private void targetOverlayInput(EditText target, String title, int returnTab, boolean openInkNow) {
        if (target == null) return;
        if (activeOverlayInput != null && activeOverlayInput != target) {
            activeOverlayInput.setBackground(roundedBg("#0F172A", 6, "#475569"));
        }
        activeOverlayInput = target;
        activeOverlayInputTitle = title != null ? title : "Field";
        overlayReturnTab = returnTab;
        target.setShowSoftInputOnFocus(false);
        target.setBackground(roundedBg("#0F172A", 6, "#F59E0B"));
        hideSystemImeOnly();
        refreshInkTargetBanner();
        if (openInkNow) {
            if (!padVisible) {
                setPadVisible(true);
            }
            showingClipboard = false;
            showingNumpad = false;
            if (clipboardPane != null) clipboardPane.setVisibility(View.GONE);
            if (numpadPane != null) numpadPane.setVisibility(View.GONE);
            if (clipToggleBtn != null) clipToggleBtn.setBackground(roundedBg("#233042", 7, "#475569"));
            if (inkCanvas != null) inkCanvas.setVisibility(View.VISIBLE);
            if (inkTargetBanner != null) inkTargetBanner.setVisibility(View.VISIBLE);
            setTextInputMode(true, false);
            flashFeedback("Write or speak into: " + activeOverlayInputTitle, BFVoiceController.STATUS_INFO);
        } else {
            flashFeedback("Target: " + activeOverlayInputTitle + " (Tap MIC or ✎)", BFVoiceController.STATUS_INFO);
        }
    }

    private void refreshInkTargetBanner() {
        if (inkTargetLabel == null) return;
        if (activeOverlayInput != null) {
            String cur = activeOverlayInput.getText() != null ? activeOverlayInput.getText().toString() : "";
            inkTargetLabel.setText("✎ " + activeOverlayInputTitle + ": " + (cur.isEmpty() ? "(empty)" : cur));
        }
    }

    private void appendToActiveOverlayInput(String text, boolean replaceLast) {
        if (activeOverlayInput == null || text == null) return;
        String cur = activeOverlayInput.getText() != null ? activeOverlayInput.getText().toString() : "";
        if (replaceLast && lastCommittedChunkLen > 0 && cur.length() >= lastCommittedChunkLen) {
            cur = cur.substring(0, cur.length() - lastCommittedChunkLen);
        }
        String next = cur + text;
        activeOverlayInput.setText(next);
        activeOverlayInput.setSelection(next.length());
        refreshInkTargetBanner();
    }

    private void backspaceActiveOverlayInput(int count) {
        if (activeOverlayInput == null || count <= 0) return;
        String cur = activeOverlayInput.getText() != null ? activeOverlayInput.getText().toString() : "";
        int cut = Math.min(cur.length(), count);
        if (cut > 0) {
            String next = cur.substring(0, cur.length() - cut);
            activeOverlayInput.setText(next);
            activeOverlayInput.setSelection(next.length());
            if (lastCommittedChunkLen > 0) lastCommittedChunkLen = Math.max(0, lastCommittedChunkLen - cut);
            refreshInkTargetBanner();
        }
    }

    private void finishOverlayInkWrite() {
        int back = overlayReturnTab;
        clearOverlayInputTarget();
        setTextInputMode(false, false);
        if (back == 2) {
            if (stepsPane != null) stepsPane.bringToFront();
            refreshStepsList();
        } else if (back == 1) {
            showClipboardPane(true);
            refreshClipboardList();
        }
    }

    private void clearOverlayInputTarget() {
        if (activeOverlayInput != null) {
            activeOverlayInput.setBackground(roundedBg("#0F172A", 6, "#475569"));
        }
        activeOverlayInput = null;
        activeOverlayInputTitle = "";
        overlayReturnTab = 0;
        if (inkTargetBanner != null) inkTargetBanner.setVisibility(View.GONE);
    }

    private void hideSystemImeOnly() {
        try {
            InputMethodManager imm = (InputMethodManager) activity.getSystemService(Context.INPUT_METHOD_SERVICE);
            View focus = activity.getCurrentFocus();
            if (imm != null && focus != null) {
                imm.hideSoftInputFromWindow(focus.getWindowToken(), 0);
            }
        } catch (Throwable ignored) {
        }
    }

    private void returnFocusToBlenderSurface() {
        try {
            if (rootLayout != null) {
                for (int i = 0; i < rootLayout.getChildCount(); i++) {
                    View ch = rootLayout.getChildAt(i);
                    if (ch instanceof org.libsdl.app.SDLSurface) {
                        ch.requestFocus();
                        break;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private void hideSoftKeyboard() {
        try {
            if (stepsSearchInput != null) {
                stepsSearchInput.clearFocus();
                stepsSearchInput.setFocusable(false);
            }
            if (stepEditInput != null) {
                stepEditInput.clearFocus();
                stepEditInput.setFocusable(false);
            }
            if (scriptTitleInput != null) {
                scriptTitleInput.clearFocus();
                scriptTitleInput.setFocusable(false);
            }
            hideSystemImeOnly();
            returnFocusToBlenderSurface();
        } catch (Throwable ignored) {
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
            recognizeNow(pendingInk, pendingInkGen, appendSpace, false);
            return;
        }
        if (activeOverlayInput != null) {
            appendToActiveOverlayInput(" ", false);
            currentWordBuffer = "";
            lastCommittedChunk = "";
            lastCommittedChunkLen = 0;
        } else if (textInputMode) {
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
        if (activeOverlayInput != null && inkTargetBanner != null && inkTargetBanner.getVisibility() == View.VISIBLE) {
            if (inkCanvas.hasStrokes() && pendingInk != null) {
                cancelPendingRecognize();
                recognizeNow(pendingInk, pendingInkGen, false, false);
                handler.postDelayed(this::finishOverlayInkWrite, 220L);
            } else {
                finishOverlayInkWrite();
            }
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
        lastShowTextInputMs = System.currentTimeMillis();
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
        final long hideTs = System.currentTimeMillis();
        handler.post(() -> {
            // Ignore stray rapid hide events right after tapping Preferences Search
            if ((hideTs - lastShowTextInputMs) < 450L) {
                return;
            }
            // Keep TXT mode & keyboard open smoothly while inside Preferences/File Browser!
            if (BFBlenderBridge.isTextUiActive()) {
                return;
            }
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

        if (activeOverlayInput != null) {
            boolean replace = fromAltChip && lastCommittedChunkLen > 0;
            String toWrite = clean;
            if (!replace) {
                String existing = activeOverlayInput.getText() != null ? activeOverlayInput.getText().toString() : "";
                if (!existing.isEmpty() && !existing.endsWith(" ")) {
                    toWrite = " " + clean;
                }
            }
            appendToActiveOverlayInput(toWrite, replace);
            currentWordBuffer = currentWordBuffer + clean;
            lastCommittedChunk = toWrite;
            lastCommittedChunkLen = toWrite.length();
            return;
        }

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
                stepStore.insertStep("ink", "", pt.displayLabel, "OK");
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
        clearOverlayInputTarget();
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
            showModesDropdown(false);
            clearOverlayInputTarget();
            hideSoftKeyboard();
            if (hudPill != null && batchRunningNow) {
                String curTxt = (statusTextView != null && statusTextView.getText() != null && statusTextView.getText().length() > 0)
                    ? statusTextView.getText().toString()
                    : "Building batch...";
                showHudPill("⚙", "#38BDF8", curTxt, "#E0F2FE", voiceController != null && voiceController.isListening());
            } else if (hudPill != null && voiceController != null && voiceController.isListening()) {
                showHudPill("●", "#38BDF8", "Listening...", "#E0F2FE", true);
            }
            cancelPendingRecognize();
            inkCanvas.clearInk();
            candidateStrip.removeAllViews();
            if (textInputMode && !autoOpenedForTextInput) {
                setTextInputMode(false, false);
            }
        }
        if (showingSteps) {
            layoutFloatingStepsAbovePad(editingStep != null);
        }
        if (showingPartsPane) {
            layoutFloatingPartsAbovePad();
        }
        if (!visible && enforceFullscreen != null) {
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

            if (msg != null && !msg.isEmpty() && !batchRunningNow) {
                handler.postDelayed(clearStatusTask, isErr ? 3200 : 2600);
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
            if (stepsMicBtn != null) {
                stepsMicBtn.setText(active ? "STOP" : "MIC");
                stepsMicBtn.setBackground(roundedBg(
                    active ? "#0284C7" : "#1E3A5F",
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
        return activeOverlayInput != null || textInputMode || BFBlenderBridge.isTextUiActive();
    }

    @Override
    public void onDictatedText(String text) {
        if (text == null || text.isEmpty()) return;
        if (activeOverlayInput != null) {
            handler.post(() -> {
                String existing = activeOverlayInput.getText() != null ? activeOverlayInput.getText().toString() : "";
                String toWrite = (!existing.isEmpty() && !existing.endsWith(" ")) ? (" " + text) : text;
                appendToActiveOverlayInput(toWrite, false);
                lastCommittedChunk = toWrite;
                lastCommittedChunkLen = toWrite.length();
            });
            return;
        }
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
        if (requestCode == REQ_PICK_IMG_FRONT || requestCode == REQ_PICK_IMG_SIDE) {
            if (resultCode == Activity.RESULT_OK && data != null && data.getData() != null) {
                handlePickedReferenceImage(requestCode, data.getData());
            } else {
                flashFeedback("Image pick cancelled", BFVoiceController.STATUS_INFO);
            }
            return true;
        }
        return voiceController.onActivityResult(requestCode, resultCode, data);
    }


    // =========================================================================
    // V26 TRANSPARENT BLENDER PIE-STYLE CORNER BRANCH MENUS,
    // UNIFIED EXPLODE + PARTS + LIVE RESIZE/MOVE/ROTATE + HAPTICS,
    // ADAPTIVE HINGE / STRESS / BUILD / WALK / LOCKED VCAM + ZERO-AI IMAGE-3D!
    // =========================================================================
    private TextView makeBranchPill(String label, String bgHex, String textHex, String strokeHex, View.OnClickListener onClick) {
        TextView tv = makeBtn(label, bgHex, textHex, 10, 12, onClick);
        tv.setBackground(roundedBg(bgHex, 14, strokeHex));
        tv.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        tv.setPadding(dp(11), 0, dp(10), 0);
        return tv;
    }

    private void triggerTactileHaptic(String kind) {
        if (padContainer == null || kind == null || "none".equals(kind)) return;
        try {
            if ("bump".equals(kind)) {
                padContainer.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            } else {
                padContainer.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
            }
        } catch (Throwable ignored) {
        }
    }

    private void buildModesDropdownMenu(ViewGroup rootLayout) {
        // ZERO opaque center box: sleek transparent column of floating translucent pills along the left edge!
        modesDropdown = new LinearLayout(activity);
        modesDropdown.setOrientation(LinearLayout.VERTICAL);
        modesDropdown.setBackgroundColor(Color.TRANSPARENT);
        modesDropdown.setVisibility(View.GONE);
        modesDropdown.setClickable(false);
        modesDropdown.setFocusable(false);

        modesSubBranch = new LinearLayout(activity);
        modesSubBranch.setOrientation(LinearLayout.VERTICAL);
        modesSubBranch.setBackgroundColor(Color.TRANSPARENT);
        modesSubBranch.setVisibility(View.GONE);
        modesSubBranch.setClickable(false);
        modesSubBranch.setFocusable(false);

        RelativeLayout.LayoutParams dLp = new RelativeLayout.LayoutParams(dp(168), ViewGroup.LayoutParams.WRAP_CONTENT);
        dLp.leftMargin = dp(58);
        dLp.topMargin = dp(24);
        rootLayout.addView(modesDropdown, dLp);

        RelativeLayout.LayoutParams sLp = new RelativeLayout.LayoutParams(dp(178), ViewGroup.LayoutParams.WRAP_CONTENT);
        sLp.leftMargin = dp(232);
        sLp.topMargin = dp(24);
        rootLayout.addView(modesSubBranch, sLp);

        rebuildModesMainColumn();
    }

    private void rebuildModesMainColumn() {
        if (modesDropdown == null) return;
        modesDropdown.removeAllViews();

        final Object[][] cats = {
            { (showingPartsPane || explodedToggleState) ? "● Explode & Parts" : "Explode & Parts", "OPEN_UNIFIED", (showingPartsPane || explodedToggleState) },
            { "Cut & View  ▸",   "BRANCH:cut",  "cut".equals(activeBranchKey) },
            { (hingeActive || stressActive || buildPlayerActive || showingWalkPad || vcamActive) ? "● Simulate  ▸" : "Simulate  ▸", "BRANCH:sim", "sim".equals(activeBranchKey) || hingeActive || stressActive || buildPlayerActive || showingWalkPad || vcamActive },
            { "Image → 3D  ▸",   "BRANCH:img",  "img".equals(activeBranchKey) },
            { "Export .STL",     "CMD:export stl", false },
            { "Reset All",       "RESET_ALL", false },
        };

        for (int i = 0; i < cats.length; i++) {
            final String lbl = (String) cats[i][0];
            final String act = (String) cats[i][1];
            final boolean isOn = Boolean.TRUE.equals(cats[i][2]);
            String bg = isOn ? "#D90E7490" : "#C40F172A";
            String stroke = isOn ? "#38BDF8" : "#475569";
            String txt = isOn ? "#FFFFFF" : "#E2E8F0";
            if ("RESET_ALL".equals(act)) {
                stroke = "#EF4444";
                txt = "#FECACA";
            }
            TextView pill = makeBranchPill(lbl, bg, txt, stroke, v -> handleModeDropdownAction(act));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(30));
            lp.bottomMargin = dp(4);
            modesDropdown.addView(pill, lp);
        }
    }

    private void openModeSubBranch(String key) {
        if (modesSubBranch == null) return;
        if (key != null && key.equals(activeBranchKey) && modesSubBranch.getVisibility() == View.VISIBLE) {
            activeBranchKey = "";
            modesSubBranch.setVisibility(View.GONE);
            rebuildModesMainColumn();
            return;
        }
        activeBranchKey = key != null ? key : "";
        modesSubBranch.removeAllViews();
        rebuildModesMainColumn();

        String[][] items;
        if ("cut".equals(activeBranchKey)) {
            items = new String[][]{
                {"Adaptive Floor Plan", "CMD:floor plan"},
                {"Section Cut X",       "CMD:section x"},
                {"Section Cut Y",       "CMD:section y"},
                {"Section Cut Z",       "CMD:section z"},
                {"Flip Cut Side",       "CMD:flip section"},
                {"Clear Glass X-Ray",   "CMD:transparent view"},
                {"Camera View",         "CMD:view camera center"},
            };
        } else if ("sim".equals(activeBranchKey)) {
            items = new String[][]{
                {hingeActive ? "● Adaptive Hinges" : "Adaptive Hinges", "OPEN_HINGE"},
                {stressActive ? "● Stress Test" : "Stress Test (Adaptive)", "OPEN_STRESS"},
                {buildPlayerActive ? "● Build Player" : "Build Step Player", "PLAY_BUILD"},
                {showingWalkPad ? "● Walk Joystick" : "Walk Joystick", "OPEN_WALK"},
                {vcamActive ? "● Gyro VCam" : "Gyro VCam (Locked)", "OPEN_VCAM"},
            };
        } else if ("img".equals(activeBranchKey)) {
            items = new String[][]{
                {"Ref Plane (Front)",   "IMG:ref_plane:FRONT"},
                {"Ref Plane (Side)",    "IMG:ref_plane:SIDE"},
                {"Auto-Trace GP + 3D",  "IMG:trace_gp:FRONT"},
                {"3D Relief / Emboss",  "IMG:relief:FRONT"},
                {"360° Lathe Spin",     "IMG:lathe:FRONT"},
                {"2-View Carve (F+S)",  "IMG:carve_2view:FRONT"},
            };
        } else {
            modesSubBranch.setVisibility(View.GONE);
            return;
        }

        for (int i = 0; i < items.length; i++) {
            final String lbl = items[i][0];
            final String act = items[i][1];
            boolean on = lbl.startsWith("●");
            TextView pill = makeBranchPill(lbl, on ? "#D915803D" : "#C80F172A", "#F8FAFC", on ? "#4ADE80" : "#38BDF8", v -> handleModeDropdownAction(act));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(29));
            lp.bottomMargin = dp(4);
            modesSubBranch.addView(pill, lp);
        }

        RelativeLayout.LayoutParams mLp = (RelativeLayout.LayoutParams) modesDropdown.getLayoutParams();
        RelativeLayout.LayoutParams sLp = (RelativeLayout.LayoutParams) modesSubBranch.getLayoutParams();
        if (mLp != null && sLp != null) {
            sLp.topMargin = mLp.topMargin;
            modesSubBranch.setLayoutParams(sLp);
        }
        modesSubBranch.setVisibility(View.VISIBLE);
        modesSubBranch.bringToFront();
    }

    private void toggleModesDropdown() {
        showModesDropdown(!showingModesDropdown);
    }

    private void showModesDropdown(boolean show) {
        showingModesDropdown = show;
        if (modesDropdown == null) return;
        if (show) {
            activeBranchKey = "";
            if (modesSubBranch != null) modesSubBranch.setVisibility(View.GONE);
            rebuildModesMainColumn();
            RelativeLayout.LayoutParams dLp = (RelativeLayout.LayoutParams) modesDropdown.getLayoutParams();
            if (dLp != null) {
                int padH = dp(220);
                if (padContainer != null && padContainer.getLayoutParams() != null && padContainer.getLayoutParams().height > 0) {
                    padH = padContainer.getLayoutParams().height;
                }
                if (dockedAtTop) {
                    dLp.topMargin = dp(68);
                } else {
                    int colH = dp(210);
                    dLp.topMargin = Math.max(dp(8), screenH - padH - colH - dp(8));
                }
                modesDropdown.setLayoutParams(dLp);
            }
            modesDropdown.setVisibility(View.VISIBLE);
            modesDropdown.bringToFront();
            if (modesMenuBtn != null) {
                modesMenuBtn.setText("▴");
                modesMenuBtn.setBackground(roundedBg("#2563EB", 7, "#93C5FD"));
            }
        } else {
            activeBranchKey = "";
            modesDropdown.setVisibility(View.GONE);
            if (modesSubBranch != null) modesSubBranch.setVisibility(View.GONE);
            if (modesMenuBtn != null) {
                modesMenuBtn.setText("▾");
                modesMenuBtn.setBackground(roundedBg("#1E3A5F", 7, "#475569"));
            }
        }
    }

    private void sendDirectBridgeModeCmd(String cmd) {
        if (!BFBlenderBridge.isReady()) {
            flashFeedback("Bridge loading...", BFVoiceController.STATUS_ERR);
            return;
        }
        BFBlenderBridge.clearStatus();
        long sid = stepStore != null ? stepStore.insertStep("mode", "", cmd, "QUEUED") : -1L;
        BFBlenderBridge.sendNaturalCommand(cmd, sid);
        flashFeedback("→ " + cmd, BFVoiceController.STATUS_INFO);
        scheduleBridgeFeedback();
    }

    private void handleModeDropdownAction(String action) {
        if (action == null) return;
        if (action.startsWith("BRANCH:")) {
            openModeSubBranch(action.substring(7));
            return;
        }
        showModesDropdown(false);
        if ("OPEN_UNIFIED".equals(action)) {
            setPadVisible(false);
            showPartsPane(true);
            BFBlenderBridge.sendRequestPartsReport();
            return;
        }
        if ("OPEN_HINGE".equals(action)) {
            setPadVisible(false);
            hingeActive = true;
            showHingeBar(true);
            BFBlenderBridge.sendHingeControl("toggle", hingeScope, hingeKind);
            return;
        }
        if ("PLAY_BUILD".equals(action)) {
            setPadVisible(false);
            showBuildPlayerBar(true);
            BFBlenderBridge.sendBuildControl("start", BUILD_SPEEDS[buildSpeedIdx]);
            return;
        }
        if ("OPEN_WALK".equals(action)) {
            setPadVisible(false);
            showWalkPad(true);
            sendDirectBridgeModeCmd("walk enter");
            return;
        }
        if ("OPEN_STRESS".equals(action)) {
            setPadVisible(false);
            stressActive = true;
            stressLoadKg = 0.0; // Let Blender adaptively pick optimal starting test load for this slab!
            showStressBar(true);
            BFBlenderBridge.sendStressTest(0.0, stressSpot);
            return;
        }
        if ("OPEN_VCAM".equals(action)) {
            setPadVisible(false);
            startGyroVcam();
            return;
        }
        if (action.startsWith("IMG:")) {
            String[] ps = action.split(":");
            pendingImgMode = ps.length > 1 ? ps[1] : "ref_plane";
            pendingImgAxis = ps.length > 2 ? ps[2] : "FRONT";
            pickedFrontPng = "";
            pickedFrontGrid = "";
            launchGalleryImagePicker(REQ_PICK_IMG_FRONT, "carve_2view".equals(pendingImgMode)
                ? "Pick FRONT Reference Photo..." : "Pick Reference Photo...");
            return;
        }
        if ("RESET_ALL".equals(action)) {
            explodedToggleState = false;
            stressActive = false;
            hingeActive = false;
            showWalkPad(false);
            showPartsPane(false);
            showBuildPlayerBar(false);
            showStressBar(false);
            showHingeBar(false);
            stopGyroVcam(false);
            sendDirectBridgeModeCmd("reset views");
            return;
        }
        if (action.startsWith("CMD:")) {
            sendDirectBridgeModeCmd(action.substring(4));
        }
    }

    // =========================================================================
    // ANDROID GALLERY PICKER + ADAPTIVE PIXEL GRID EXPORTER (ZERO-AI IMAGE-3D)
    // =========================================================================
    private void launchGalleryImagePicker(int reqCode, String toastMsg) {
        try {
            flashFeedback(toastMsg, BFVoiceController.STATUS_INFO);
            Intent pick = new Intent(Intent.ACTION_GET_CONTENT);
            pick.setType("image/*");
            pick.addCategory(Intent.CATEGORY_OPENABLE);
            activity.startActivityForResult(Intent.createChooser(pick, toastMsg), reqCode);
        } catch (Throwable t) {
            Log.e(TAG, "Image picker failed", t);
            flashFeedback("Gallery picker error", BFVoiceController.STATUS_ERR);
        }
    }

    private void handlePickedReferenceImage(final int reqCode, final Uri uri) {
        new Thread(() -> {
            try {
                File dir = BFBlenderBridge.getCacheDir();
                if (dir == null) dir = activity.getCacheDir();
                BitmapFactory.Options bounds = new BitmapFactory.Options();
                bounds.inJustDecodeBounds = true;
                try (InputStream is1 = activity.getContentResolver().openInputStream(uri)) {
                    BitmapFactory.decodeStream(is1, null, bounds);
                }
                int maxDim = Math.max(bounds.outWidth, bounds.outHeight);
                int sample = 1;
                while ((maxDim / sample) > 1024) sample *= 2;
                BitmapFactory.Options opts = new BitmapFactory.Options();
                opts.inSampleSize = sample;
                Bitmap bmp;
                try (InputStream is2 = activity.getContentResolver().openInputStream(uri)) {
                    bmp = BitmapFactory.decodeStream(is2, null, opts);
                }
                if (bmp == null) {
                    flashFeedback("Could not decode image", BFVoiceController.STATUS_ERR);
                    return;
                }
                boolean isSide = (reqCode == REQ_PICK_IMG_SIDE);
                File pngFile = new File(dir, isSide ? "bf_ref_side.png" : "bf_ref_front.png");
                try (FileOutputStream fos = new FileOutputStream(pngFile)) {
                    bmp.compress(Bitmap.CompressFormat.PNG, 92, fos);
                }

                // Export compact adaptive grayscale grid (max 88px on longest side) for blazing-fast Otsu/Sobel/Relief/Lathe!
                int bw = bmp.getWidth();
                int bh = bmp.getHeight();
                float scale = 88.0f / Math.max(1, Math.max(bw, bh));
                int gw = Math.max(8, Math.round(bw * scale));
                int gh = Math.max(8, Math.round(bh * scale));
                Bitmap small = Bitmap.createScaledBitmap(bmp, gw, gh, true);
                int[] px = new int[gw * gh];
                small.getPixels(px, 0, gw, 0, 0, gw, gh);
                StringBuilder sb = new StringBuilder(gw * gh * 4 + 48);
                sb.append("{\"w\":").append(gw).append(",\"h\":").append(gh).append(",\"gray\":[");
                for (int i = 0; i < px.length; i++) {
                    int c = px[i];
                    int r = (c >> 16) & 0xFF;
                    int g = (c >> 8) & 0xFF;
                    int b = c & 0xFF;
                    int gray = (r * 77 + g * 150 + b * 29) >> 8;
                    if (i > 0) sb.append(',');
                    sb.append(gray);
                }
                sb.append("]}");
                File gridFile = new File(dir, isSide ? "bf_img_side_grid.json" : "bf_img_front_grid.json");
                try (FileOutputStream gf = new FileOutputStream(gridFile)) {
                    gf.write(sb.toString().getBytes(StandardCharsets.UTF_8));
                }
                if (small != bmp) small.recycle();
                bmp.recycle();

                if (!isSide) {
                    pickedFrontPng = pngFile.getAbsolutePath();
                    pickedFrontGrid = gridFile.getAbsolutePath();
                    if ("carve_2view".equals(pendingImgMode)) {
                        handler.post(() -> launchGalleryImagePicker(REQ_PICK_IMG_SIDE, "Now pick SIDE Photo (2/2)..."));
                        return;
                    }
                    BFBlenderBridge.sendImage3D(pendingImgMode, pickedFrontPng, "", pickedFrontGrid, "", pendingImgAxis);
                    flashFeedback("Building 3D from Image (" + pendingImgMode + ")...", BFVoiceController.STATUS_INFO);
                } else {
                    BFBlenderBridge.sendImage3D("carve_2view", pickedFrontPng, pngFile.getAbsolutePath(), pickedFrontGrid, gridFile.getAbsolutePath(), "FRONT");
                    flashFeedback("Carving 2-View 3D Solid...", BFVoiceController.STATUS_INFO);
                }
            } catch (Throwable t) {
                Log.e(TAG, "Image processing error", t);
                flashFeedback("Image load failed", BFVoiceController.STATUS_ERR);
            }
        }).start();
    }

    // =========================================================================
    // UNIFIED EXPLODE + PARTS + LIVE RESIZE / MOVE / ROTATE CORNER BRANCH!
    // =========================================================================
    private void buildFloatingPartsPopup(ViewGroup rootLayout) {
        int popW = Math.max(dp(260), Math.min(Math.round(screenW * 0.44f), dp(355)));

        partsPane = new LinearLayout(activity);
        partsPane.setOrientation(LinearLayout.VERTICAL);
        partsPane.setBackground(roundedBg("#BA0F172A", 12, "#38BDF8"));
        partsPane.setPadding(dp(7), dp(5), dp(7), dp(6));
        partsPane.setVisibility(View.GONE);
        partsPane.setClickable(true);
        partsPane.setFocusable(false);

        // Draggable compact top handle
        LinearLayout hdr = new LinearLayout(activity);
        hdr.setOrientation(LinearLayout.HORIZONTAL);
        hdr.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams hLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(26));
        hLp.bottomMargin = dp(4);

        partsSummaryLabel = new TextView(activity);
        partsSummaryLabel.setText("☰ EXPLODE & PARTS");
        partsSummaryLabel.setTextColor(Color.parseColor("#67E8F9"));
        partsSummaryLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        partsSummaryLabel.setTypeface(Typeface.DEFAULT_BOLD);
        partsSummaryLabel.setIncludeFontPadding(false);
        partsSummaryLabel.setSingleLine(true);
        hdr.addView(partsSummaryLabel, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView listToggleBtn = makeBtn("LIST", "#1E293B", "#93C5FD", 9, 11, v -> {
            showingPartsList = !showingPartsList;
            if (partsScrollView != null) {
                partsScrollView.setVisibility(showingPartsList ? View.VISIBLE : View.GONE);
            }
            if (showingPartsList) BFBlenderBridge.sendRequestPartsReport();
            layoutFloatingPartsAbovePad();
        });
        TextView clsBtn = makeBtn("×", "#334155", "#FFFFFF", 12, 15, v -> showPartsPane(false));
        addFixed(hdr, listToggleBtn, dp(42), dp(23), dp(4));
        addFixed(hdr, clsBtn, dp(26), dp(23), 0);
        partsPane.addView(hdr, hLp);

        hdr.setOnTouchListener(new View.OnTouchListener() {
            float downRawX, downRawY;
            int startLeft, startTop;
            @Override
            public boolean onTouch(View v, MotionEvent event) {
                RelativeLayout.LayoutParams cur = (RelativeLayout.LayoutParams) partsPane.getLayoutParams();
                switch (event.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        downRawX = event.getRawX(); downRawY = event.getRawY();
                        startLeft = cur.leftMargin; startTop = cur.topMargin;
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        int curW = Math.max(dp(240), partsPane.getWidth());
                        int curH = Math.max(dp(120), partsPane.getHeight());
                        cur.leftMargin = Math.max(dp(4), Math.min(Math.round(startLeft + (event.getRawX() - downRawX)), screenW - curW - dp(4)));
                        cur.topMargin = Math.max(dp(4), Math.min(Math.round(startTop + (event.getRawY() - downRawY)), screenH - curH - dp(4)));
                        partsPane.setLayoutParams(cur);
                        return true;
                }
                return false;
            }
        });

        // Row 1: Unified Collision-Aware Explode / All / Assemble
        LinearLayout expRow = new LinearLayout(activity);
        expRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams erLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(27));
        erLp.bottomMargin = dp(4);

        TextView expSelBtn = makeBtn("EXPLODE", "#1E3A5F", "#7DD3FC", 9, 11, v -> {
            explodedToggleState = true;
            BFBlenderBridge.sendExplodeCmd("selected", 1.35);
        });
        TextView expAllBtn = makeBtn("EXP ALL", "#1E293B", "#E2E8F0", 9, 11, v -> {
            explodedToggleState = true;
            BFBlenderBridge.sendExplodeCmd("all", 1.35);
        });
        TextView asmBtn = makeBtn("ASSEMBLE", "#14532D", "#86EFAC", 9, 11, v -> {
            explodedToggleState = false;
            BFBlenderBridge.sendExplodeCmd("reset", 1.0);
        });
        expRow.addView(expSelBtn, new LinearLayout.LayoutParams(0, dp(26), 1f));
        LinearLayout.LayoutParams eaLp = new LinearLayout.LayoutParams(0, dp(26), 1f);
        eaLp.leftMargin = dp(4); eaLp.rightMargin = dp(4);
        expRow.addView(expAllBtn, eaLp);
        expRow.addView(asmBtn, new LinearLayout.LayoutParams(0, dp(26), 1f));
        partsPane.addView(expRow, erLp);

        // Row 2: Active Part Info + Highlight / Isolate / All + Live SIZE / MOVE / ROT!
        partsResizeRow = new LinearLayout(activity);
        partsResizeRow.setOrientation(LinearLayout.VERTICAL);
        partsResizeRow.setBackground(roundedBg("#AA0B1626", 8, "#334155"));
        partsResizeRow.setPadding(dp(6), dp(4), dp(6), dp(4));
        LinearLayout.LayoutParams rrLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rrLp.bottomMargin = dp(4);

        partsSelectedLabel = new TextView(activity);
        partsSelectedLabel.setText("Tap any part in 3D view or LIST...");
        partsSelectedLabel.setTextColor(Color.parseColor("#7DD3FC"));
        partsSelectedLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        partsSelectedLabel.setTypeface(Typeface.DEFAULT_BOLD);
        partsSelectedLabel.setIncludeFontPadding(false);
        partsSelectedLabel.setSingleLine(true);
        partsResizeRow.addView(partsSelectedLabel);

        partsCoordLabel = new TextView(activity);
        partsCoordLabel.setText("Size: -- mm  •  Pos: -- m");
        partsCoordLabel.setTextColor(Color.parseColor("#CBD5E1"));
        partsCoordLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f);
        partsCoordLabel.setIncludeFontPadding(false);
        partsCoordLabel.setSingleLine(true);
        partsResizeRow.addView(partsCoordLabel);

        LinearLayout hlRow = new LinearLayout(activity);
        hlRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams hlLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(25));
        hlLp.topMargin = dp(4); hlLp.bottomMargin = dp(4);

        partsModeHlBtn = makeBtn("HIGHLIGHT", "#0E7490", "#FFFFFF", 9, 11, v -> {
            partsIsolateMode = false;
            if (!selectedPartName.isEmpty()) {
                BFBlenderBridge.sendUnisolateAll();
                BFBlenderBridge.sendHighlightObject(selectedPartName);
            }
            flashFeedback("Highlight: " + selectedPartName, BFVoiceController.STATUS_OK);
        });
        partsModeIsoBtn = makeBtn("ISOLATE", "#5B21B6", "#FFFFFF", 9, 11, v -> {
            partsIsolateMode = true;
            if (!selectedPartName.isEmpty()) {
                BFBlenderBridge.sendIsolateObject(selectedPartName);
            }
            flashFeedback("Isolated: " + selectedPartName, BFVoiceController.STATUS_OK);
        });
        TextView showAllBtn = makeBtn("SHOW ALL", "#334155", "#E2E8F0", 9, 11, v -> {
            partsIsolateMode = false;
            BFBlenderBridge.sendUnisolateAll();
            BFBlenderBridge.sendClearHighlight();
            flashFeedback("All parts visible", BFVoiceController.STATUS_INFO);
        });
        hlRow.addView(partsModeHlBtn, new LinearLayout.LayoutParams(0, dp(24), 1f));
        LinearLayout.LayoutParams isoLp = new LinearLayout.LayoutParams(0, dp(24), 1f);
        isoLp.leftMargin = dp(4); isoLp.rightMargin = dp(4);
        hlRow.addView(partsModeIsoBtn, isoLp);
        hlRow.addView(showAllBtn, new LinearLayout.LayoutParams(0, dp(24), 1f));
        partsResizeRow.addView(hlRow, hlLp);

        // Mode selector: SIZE | MOVE | ROT
        LinearLayout tabRow = new LinearLayout(activity);
        tabRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams trLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(23));
        trLp.bottomMargin = dp(3);

        partsTabSizeBtn = makeBtn("SIZE (mm)", "#2563EB", "#FFFFFF", 8, 10, v -> setPartsTransformTab(0));
        partsTabMoveBtn = makeBtn("MOVE (X/Y/Z)", "#1E293B", "#CBD5E1", 8, 10, v -> setPartsTransformTab(1));
        partsTabRotBtn = makeBtn("ROT (deg)", "#1E293B", "#CBD5E1", 8, 10, v -> setPartsTransformTab(2));
        tabRow.addView(partsTabSizeBtn, new LinearLayout.LayoutParams(0, dp(22), 1f));
        LinearLayout.LayoutParams mvLp = new LinearLayout.LayoutParams(0, dp(22), 1f);
        mvLp.leftMargin = dp(3); mvLp.rightMargin = dp(3);
        tabRow.addView(partsTabMoveBtn, mvLp);
        tabRow.addView(partsTabRotBtn, new LinearLayout.LayoutParams(0, dp(22), 1f));
        partsResizeRow.addView(tabRow, trLp);

        // Axis Nudge Row (drives SIZE, MOVE, or ROT depending on active tab!)
        LinearLayout dimsRow = new LinearLayout(activity);
        dimsRow.setOrientation(LinearLayout.HORIZONTAL);
        dimsRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams drLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(26));

        partsDimWLabel = makeBtn("W:0", "#0F172A", "#F8FAFC", 8, 10, null);
        partsDimDLabel = makeBtn("D:0", "#0F172A", "#F8FAFC", 8, 10, null);
        partsDimHLabel = makeBtn("H:0", "#0F172A", "#F8FAFC", 8, 10, null);

        addFixed(dimsRow, makeBtn("-", "#334155", "#FCA5A5", 11, 13, v -> nudgeSelectedPartAxis(0, -1)), dp(24), dp(25), dp(2));
        dimsRow.addView(partsDimWLabel, new LinearLayout.LayoutParams(0, dp(25), 1f));
        addFixed(dimsRow, makeBtn("+", "#1E3A5F", "#86EFAC", 11, 13, v -> nudgeSelectedPartAxis(0, 1)), dp(24), dp(25), dp(4));

        addFixed(dimsRow, makeBtn("-", "#334155", "#FCA5A5", 11, 13, v -> nudgeSelectedPartAxis(1, -1)), dp(24), dp(25), dp(2));
        dimsRow.addView(partsDimDLabel, new LinearLayout.LayoutParams(0, dp(25), 1f));
        addFixed(dimsRow, makeBtn("+", "#1E3A5F", "#86EFAC", 11, 13, v -> nudgeSelectedPartAxis(1, 1)), dp(24), dp(25), dp(4));

        addFixed(dimsRow, makeBtn("-", "#334155", "#FCA5A5", 11, 13, v -> nudgeSelectedPartAxis(2, -1)), dp(24), dp(25), dp(2));
        dimsRow.addView(partsDimHLabel, new LinearLayout.LayoutParams(0, dp(25), 1f));
        addFixed(dimsRow, makeBtn("+", "#1E3A5F", "#86EFAC", 11, 13, v -> nudgeSelectedPartAxis(2, 1)), dp(24), dp(25), 0);

        partsResizeRow.addView(dimsRow, drLp);
        partsPane.addView(partsResizeRow, rrLp);

        // Collapsible Parts List (collapsed by default so 3D viewport stays 100% open!)
        partsScrollView = new ScrollView(activity);
        partsScrollView.setVerticalScrollBarEnabled(true);
        partsScrollView.setFocusable(false);
        partsScrollView.setVisibility(View.GONE);
        partsListContainer = new LinearLayout(activity);
        partsListContainer.setOrientation(LinearLayout.VERTICAL);
        partsScrollView.addView(partsListContainer, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        partsPane.addView(partsScrollView, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(135)));

        // Docked cleanly to Left-Top corner so center viewport stays completely open!
        RelativeLayout.LayoutParams lp = new RelativeLayout.LayoutParams(popW, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.leftMargin = dp(10);
        lp.topMargin = dp(34);
        rootLayout.addView(partsPane, lp);
    }

    private void setPartsTransformTab(int tab) {
        partsTransformTab = tab;
        if (partsTabSizeBtn != null) partsTabSizeBtn.setBackground(roundedBg(tab == 0 ? "#2563EB" : "#1E293B", 7, "#475569"));
        if (partsTabMoveBtn != null) partsTabMoveBtn.setBackground(roundedBg(tab == 1 ? "#2563EB" : "#1E293B", 7, "#475569"));
        if (partsTabRotBtn != null) partsTabRotBtn.setBackground(roundedBg(tab == 2 ? "#2563EB" : "#1E293B", 7, "#475569"));
        refreshSelectedPartResizeLabels();
    }

    private void nudgeSelectedPartAxis(int axisIdx, int dir) {
        if (selectedPartName == null || selectedPartName.isEmpty()) return;
        if (partsTransformTab == 0) {
            double cur = (axisIdx == 0) ? selectedPartW : (axisIdx == 1 ? selectedPartD : selectedPartH);
            double step = cur >= 500.0 ? 50.0 : (cur >= 100.0 ? 20.0 : 5.0);
            double next = Math.max(5.0, cur + dir * step);
            if (axisIdx == 0) selectedPartW = next;
            else if (axisIdx == 1) selectedPartD = next;
            else selectedPartH = next;
            refreshSelectedPartResizeLabels();
            BFBlenderBridge.sendResizePart(selectedPartName, selectedPartW, selectedPartD, selectedPartH);
        } else if (partsTransformTab == 1) {
            double stepM = Math.max(0.05, Math.min(0.40, Math.max(selectedPartW, Math.max(selectedPartD, selectedPartH)) / 4000.0));
            double dx = (axisIdx == 0) ? dir * stepM : 0.0;
            double dy = (axisIdx == 1) ? dir * stepM : 0.0;
            double dz = (axisIdx == 2) ? dir * stepM : 0.0;
            BFBlenderBridge.sendMovePart(selectedPartName, dx, dy, dz);
        } else {
            double rx = (axisIdx == 0) ? dir * 15.0 : 0.0;
            double ry = (axisIdx == 1) ? dir * 15.0 : 0.0;
            double rz = (axisIdx == 2) ? dir * 15.0 : 0.0;
            BFBlenderBridge.sendRotatePart(selectedPartName, rx, ry, rz);
        }
    }

    private void refreshSelectedPartResizeLabels() {
        if (partsSelectedLabel != null && !selectedPartName.isEmpty()) {
            partsSelectedLabel.setText("Active: " + selectedPartName);
        }
        if (partsCoordLabel != null && !selectedPartName.isEmpty()) {
            partsCoordLabel.setText(Math.round(selectedPartW) + "×" + Math.round(selectedPartD) + "×" + Math.round(selectedPartH)
                + "mm  •  (" + String.format(java.util.Locale.US, "%.2f, %.2f, %.2f", selectedPartX, selectedPartY, selectedPartZ) + "m)");
        }
        if (partsTransformTab == 0) {
            if (partsDimWLabel != null) partsDimWLabel.setText("W " + Math.round(selectedPartW));
            if (partsDimDLabel != null) partsDimDLabel.setText("D " + Math.round(selectedPartD));
            if (partsDimHLabel != null) partsDimHLabel.setText("H " + Math.round(selectedPartH));
        } else if (partsTransformTab == 1) {
            if (partsDimWLabel != null) partsDimWLabel.setText("X");
            if (partsDimDLabel != null) partsDimDLabel.setText("Y");
            if (partsDimHLabel != null) partsDimHLabel.setText("Z");
        } else {
            if (partsDimWLabel != null) partsDimWLabel.setText("RX");
            if (partsDimDLabel != null) partsDimDLabel.setText("RY");
            if (partsDimHLabel != null) partsDimHLabel.setText("RZ");
        }
    }

    private void updateActivePartHud(String jsonStr) {
        try {
            JSONObject jo = new JSONObject(jsonStr);
            String hap = jo.optString("haptic", "none");
            if (!"none".equals(hap)) triggerTactileHaptic(hap);
            explodedToggleState = jo.optBoolean("exploded", explodedToggleState);
            if (!jo.optBoolean("has_part", false)) return;
            selectedPartName = jo.optString("name", "");
            selectedPartW = jo.optDouble("w_mm", 0.0);
            selectedPartD = jo.optDouble("d_mm", 0.0);
            selectedPartH = jo.optDouble("h_mm", 0.0);
            selectedPartX = jo.optDouble("x_m", 0.0);
            selectedPartY = jo.optDouble("y_m", 0.0);
            selectedPartZ = jo.optDouble("z_m", 0.0);
            refreshSelectedPartResizeLabels();
            // Auto-surface compact part inspector when user taps a part while exploded!
            if (explodedToggleState && !showingPartsPane && !padVisible) {
                showPartsPane(true);
            }
        } catch (Throwable ignored) {
        }
    }

    private void layoutFloatingPartsAbovePad() {
        if (partsPane == null) return;
        RelativeLayout.LayoutParams lp = (RelativeLayout.LayoutParams) partsPane.getLayoutParams();
        if (lp == null) return;
        lp.height = ViewGroup.LayoutParams.WRAP_CONTENT;
        partsPane.setLayoutParams(lp);
        partsPane.bringToFront();
    }

    private void showPartsPane(boolean show) {
        showingPartsPane = show;
        if (partsPane == null) return;
        if (show) {
            partsPane.setVisibility(View.VISIBLE);
            layoutFloatingPartsAbovePad();
        } else {
            // Keep Highlight / Isolate active in viewport so user can inspect freely!
            partsPane.setVisibility(View.GONE);
        }
    }

    private void populatePartsPopupFromJson(String jsonStr) {
        if (partsListContainer == null || jsonStr == null) return;
        try {
            JSONObject root = new JSONObject(jsonStr);
            int total = root.optInt("total_parts", 0);
            double sw = root.optDouble("scene_w_m", 0.0);
            double sd = root.optDouble("scene_d_m", 0.0);
            double sh = root.optDouble("scene_h_m", 0.0);
            if (partsSummaryLabel != null) {
                partsSummaryLabel.setText("☰ PARTS (" + total + ") " + sw + "×" + sd + "×" + sh + "m");
            }
            partsListContainer.removeAllViews();
            JSONArray arr = root.optJSONArray("parts");
            if (arr == null || arr.length() == 0) return;
            int limit = Math.min(arr.length(), 120);
            for (int i = 0; i < limit; i++) {
                JSONObject p = arr.optJSONObject(i);
                if (p == null) continue;
                final String pname = p.optString("name", "Part");
                final double w = p.optDouble("w_mm", 0.0);
                final double d = p.optDouble("d_mm", 0.0);
                final double h = p.optDouble("h_mm", 0.0);
                String mat = p.optString("material", "None");
                String label = (i + 1) + ". " + pname + " • " + Math.round(w) + "×" + Math.round(d) + "×" + Math.round(h) + " [" + mat + "]";

                boolean isSel = pname.equals(selectedPartName);
                TextView card = new TextView(activity);
                card.setText(label);
                card.setTextColor(Color.parseColor("#F8FAFC"));
                card.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
                card.setTypeface(Typeface.DEFAULT_BOLD);
                card.setIncludeFontPadding(false);
                card.setPadding(dp(7), dp(5), dp(7), dp(5));
                card.setBackground(roundedBg(isSel ? "#1E3A5F" : "#CC1E293B", 7, isSel ? "#38BDF8" : "#334155"));
                card.setOnClickListener(v -> {
                    selectedPartName = pname;
                    selectedPartW = w; selectedPartD = d; selectedPartH = h;
                    refreshSelectedPartResizeLabels();
                    if (partsIsolateMode) {
                        BFBlenderBridge.sendIsolateObject(pname);
                    } else {
                        BFBlenderBridge.sendHighlightObject(pname);
                    }
                });
                LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                cLp.bottomMargin = dp(3);
                partsListContainer.addView(card, cLp);
            }
        } catch (Throwable t) {
            Log.w(TAG, "Parts report parse error", t);
        }
    }

    // =========================================================================
    // PERSISTENT BUILD PLAYER BAR (SEPARATE PAUSE & REPLAY — NEVER AUTO-RESTARTS!)
    // =========================================================================
    private void buildFloatingBuildPlayerBar(ViewGroup rootLayout) {
        buildPlayerBar = new LinearLayout(activity);
        buildPlayerBar.setOrientation(LinearLayout.VERTICAL);
        buildPlayerBar.setBackground(roundedBg("#C80F172A", 12, "#22C55E"));
        buildPlayerBar.setPadding(dp(9), dp(5), dp(9), dp(5));
        buildPlayerBar.setVisibility(View.GONE);
        buildPlayerBar.setClickable(true);
        buildPlayerBar.setFocusable(false);

        buildHudMainText = new TextView(activity);
        buildHudMainText.setText("BUILD STEP 1/1 • Preparing...");
        buildHudMainText.setTextColor(Color.parseColor("#4ADE80"));
        buildHudMainText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        buildHudMainText.setTypeface(Typeface.DEFAULT_BOLD);
        buildHudMainText.setIncludeFontPadding(false);
        buildHudMainText.setSingleLine(true);
        buildPlayerBar.addView(buildHudMainText);

        buildHudSubText = new TextView(activity);
        buildHudSubText.setText("Size: -- mm  •  Material: --  •  00:00");
        buildHudSubText.setTextColor(Color.parseColor("#E2E8F0"));
        buildHudSubText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        buildHudSubText.setIncludeFontPadding(false);
        buildHudSubText.setSingleLine(true);
        LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        subLp.topMargin = dp(2); subLp.bottomMargin = dp(4);
        buildPlayerBar.addView(buildHudSubText, subLp);

        LinearLayout ctrlRow = new LinearLayout(activity);
        ctrlRow.setOrientation(LinearLayout.HORIZONTAL);
        ctrlRow.setGravity(Gravity.CENTER_VERTICAL);

        TextView prevStepBtn = makeBtn("◀", "#1E293B", "#93C5FD", 10, 13, v ->
            BFBlenderBridge.sendBuildControl("prev", BUILD_SPEEDS[buildSpeedIdx]));
        buildPauseBtn = makeBtn("⏸ PAUSE", "#1D4ED8", "#FFFFFF", 9, 11, v ->
            BFBlenderBridge.sendBuildControl("pause_toggle", BUILD_SPEEDS[buildSpeedIdx]));
        TextView nextStepBtn = makeBtn("▶", "#1E293B", "#93C5FD", 10, 13, v ->
            BFBlenderBridge.sendBuildControl("next", BUILD_SPEEDS[buildSpeedIdx]));
        TextView replayBtn = makeBtn("↺ REPLAY", "#14532D", "#86EFAC", 9, 11, v ->
            BFBlenderBridge.sendBuildControl("replay", BUILD_SPEEDS[buildSpeedIdx]));
        buildSpeedBtn = makeBtn("1x", "#0F4C5C", "#FDE68A", 9, 11, v -> {
            buildSpeedIdx = (buildSpeedIdx + 1) % BUILD_SPEEDS.length;
            double sp = BUILD_SPEEDS[buildSpeedIdx];
            buildSpeedBtn.setText((sp == Math.floor(sp) ? String.valueOf((int) sp) : String.valueOf(sp)) + "x");
            BFBlenderBridge.sendBuildControl("speed", sp);
        });
        TextView stopBtn = makeBtn("✕ EXIT", "#7F1D1D", "#FECACA", 9, 11, v -> {
            showBuildPlayerBar(false);
            BFBlenderBridge.sendBuildControl("stop", BUILD_SPEEDS[buildSpeedIdx]);
        });

        addFixed(ctrlRow, prevStepBtn, dp(32), dp(27), dp(3));
        addFixed(ctrlRow, buildPauseBtn, dp(68), dp(27), dp(3));
        addFixed(ctrlRow, nextStepBtn, dp(32), dp(27), dp(3));
        addFixed(ctrlRow, replayBtn, dp(66), dp(27), dp(3));
        addFixed(ctrlRow, buildSpeedBtn, dp(42), dp(27), dp(3));
        addFixed(ctrlRow, stopBtn, dp(54), dp(27), 0);
        buildPlayerBar.addView(ctrlRow);

        RelativeLayout.LayoutParams lp = new RelativeLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.addRule(RelativeLayout.CENTER_HORIZONTAL);
        lp.addRule(RelativeLayout.ALIGN_PARENT_BOTTOM);
        lp.bottomMargin = dp(10);
        rootLayout.addView(buildPlayerBar, lp);
    }

    private void showBuildPlayerBar(boolean show) {
        buildPlayerActive = show;
        if (buildPlayerBar != null) {
            buildPlayerBar.setVisibility(show ? View.VISIBLE : View.GONE);
            if (show) buildPlayerBar.bringToFront();
        }
    }

    private void updateBuildPlayerHud(String jsonStr) {
        try {
            JSONObject jo = new JSONObject(jsonStr);
            boolean active = jo.optBoolean("active", false);
            if (!active) {
                showBuildPlayerBar(false);
                return;
            }
            showBuildPlayerBar(true);
            int step = jo.optInt("step", 1);
            int total = jo.optInt("total", 1);
            String name = jo.optString("name", "");
            long w = Math.round(jo.optDouble("w_mm", 0.0));
            long d = Math.round(jo.optDouble("d_mm", 0.0));
            long h = Math.round(jo.optDouble("h_mm", 0.0));
            String mat = jo.optString("material", "None");
            String elapsed = jo.optString("elapsed", "00:00");
            boolean paused = jo.optBoolean("paused", false);
            boolean done = jo.optBoolean("done", false);
            buildPlayerPaused = paused;
            buildPlayerDone = done;
            if (buildHudMainText != null) {
                buildHudMainText.setText((done ? "DONE " : "BUILD STEP ") + step + "/" + total + "  •  " + name);
            }
            if (buildHudSubText != null) {
                buildHudSubText.setText(w + "×" + d + "×" + h + " mm  [" + mat + "]  •  " + elapsed);
            }
            if (buildPauseBtn != null) {
                buildPauseBtn.setText(paused ? "▶ PLAY" : "⏸ PAUSE");
                buildPauseBtn.setBackground(roundedBg(paused ? "#15803D" : "#1D4ED8", 7, "#93C5FD"));
            }
        } catch (Throwable ignored) {
        }
    }

    // =========================================================================
    // QUADRATIC SMOOTH DRAGGABLE WALK JOYSTICK + SPEED TOGGLE
    // =========================================================================
    private final class BFWalkJoystickView extends View {
        private final Paint ringPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint crossPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint knobPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private float knobX = 0f;
        private float knobY = 0f;

        BFWalkJoystickView(Context ctx) {
            super(ctx);
            ringPaint.setStyle(Paint.Style.STROKE);
            ringPaint.setStrokeWidth(dp(2));
            ringPaint.setColor(Color.parseColor("#60A5FA"));
            crossPaint.setStyle(Paint.Style.FILL);
            crossPaint.setColor(Color.parseColor("#331E293B"));
            knobPaint.setStyle(Paint.Style.FILL);
            knobPaint.setColor(Color.parseColor("#CC38BDF8"));
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float cx = getWidth() * 0.5f;
            float cy = getHeight() * 0.5f;
            float maxR = Math.min(cx, cy) - dp(6);
            canvas.drawCircle(cx, cy, maxR, crossPaint);
            canvas.drawCircle(cx, cy, maxR, ringPaint);
            float kx = cx + knobX * (maxR * 0.72f);
            float ky = cy - knobY * (maxR * 0.72f);
            canvas.drawCircle(kx, ky, dp(17), knobPaint);
        }

        @Override
        public boolean onTouchEvent(MotionEvent event) {
            float cx = getWidth() * 0.5f;
            float cy = getHeight() * 0.5f;
            float maxR = Math.max(20f, Math.min(cx, cy) - dp(6));
            int act = event.getActionMasked();
            if (act == MotionEvent.ACTION_DOWN || act == MotionEvent.ACTION_MOVE) {
                float dx = (event.getX() - cx) / maxR;
                float dy = (cy - event.getY()) / maxR;
                float mag = (float) Math.hypot(dx, dy);
                if (mag > 1.0f) { dx /= mag; dy /= mag; }
                knobX = dx; knobY = dy;
                walkJoyX = dx; walkJoyY = dy;
                invalidate();
                return true;
            }
            if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) {
                knobX = 0f; knobY = 0f;
                walkJoyX = 0f; walkJoyY = 0f;
                invalidate();
                return true;
            }
            return super.onTouchEvent(event);
        }
    }

    private void attachHoldWalkBtn(View btn, final float zVal, final float yawVal) {
        btn.setOnTouchListener((v, event) -> {
            int act = event.getActionMasked();
            if (act == MotionEvent.ACTION_DOWN) { walkBtnZ = zVal; walkBtnYaw = yawVal; return true; }
            if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) { walkBtnZ = 0f; walkBtnYaw = 0f; return true; }
            return false;
        });
    }

    private void buildFloatingWalkPad(ViewGroup rootLayout) {
        walkPad = new LinearLayout(activity);
        walkPad.setOrientation(LinearLayout.VERTICAL);
        walkPad.setBackground(roundedBg("#BA0F172A", 14, "#60A5FA"));
        walkPad.setPadding(dp(7), dp(5), dp(7), dp(6));
        walkPad.setVisibility(View.GONE);
        walkPad.setClickable(true);
        walkPad.setFocusable(false);

        LinearLayout dragHdr = new LinearLayout(activity);
        dragHdr.setOrientation(LinearLayout.HORIZONTAL);
        dragHdr.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams dhLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(23));
        dhLp.bottomMargin = dp(4);

        TextView wTitle = new TextView(activity);
        wTitle.setText("☰ WALK");
        wTitle.setTextColor(Color.parseColor("#93C5FD"));
        wTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f);
        wTitle.setTypeface(Typeface.DEFAULT_BOLD);
        wTitle.setIncludeFontPadding(false);
        dragHdr.addView(wTitle, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        walkSpeedBtn = makeBtn(WALK_SPEED_LBLS[walkSpeedIdx], "#0F4C5C", "#FDE68A", 9, 10, v -> {
            walkSpeedIdx = (walkSpeedIdx + 1) % WALK_SPEEDS.length;
            walkSpeedBtn.setText(WALK_SPEED_LBLS[walkSpeedIdx]);
        });
        TextView exitWalk = makeBtn("EXIT", "#7F1D1D", "#FECACA", 9, 10, v -> {
            showWalkPad(false);
            sendDirectBridgeModeCmd("walk exit");
        });
        addFixed(dragHdr, walkSpeedBtn, dp(42), dp(20), dp(4));
        addFixed(dragHdr, exitWalk, dp(38), dp(20), 0);
        walkPad.addView(dragHdr, dhLp);

        dragHdr.setOnTouchListener(new View.OnTouchListener() {
            float downRawX, downRawY;
            int startLeft, startTop;
            @Override
            public boolean onTouch(View v, MotionEvent event) {
                RelativeLayout.LayoutParams cur = (RelativeLayout.LayoutParams) walkPad.getLayoutParams();
                switch (event.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        downRawX = event.getRawX(); downRawY = event.getRawY();
                        startLeft = cur.leftMargin; startTop = cur.topMargin;
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        int w = Math.max(dp(170), walkPad.getWidth());
                        int h = Math.max(dp(140), walkPad.getHeight());
                        cur.leftMargin = Math.max(dp(4), Math.min(Math.round(startLeft + (event.getRawX() - downRawX)), screenW - w - dp(4)));
                        cur.topMargin = Math.max(dp(4), Math.min(Math.round(startTop + (event.getRawY() - downRawY)), screenH - h - dp(4)));
                        walkPad.setLayoutParams(cur);
                        return true;
                }
                return false;
            }
        });

        LinearLayout body = new LinearLayout(activity);
        body.setOrientation(LinearLayout.HORIZONTAL);
        body.setGravity(Gravity.CENTER_VERTICAL);

        walkJoystick = new BFWalkJoystickView(activity);
        LinearLayout.LayoutParams jLp = new LinearLayout.LayoutParams(dp(108), dp(108));
        jLp.rightMargin = dp(6);
        body.addView(walkJoystick, jLp);

        LinearLayout sideCol = new LinearLayout(activity);
        sideCol.setOrientation(LinearLayout.VERTICAL);

        LinearLayout turnRow = new LinearLayout(activity);
        turnRow.setOrientation(LinearLayout.HORIZONTAL);
        TextView btnTL = makeBtn("↺", "#1E293B", "#C7D2FE", 12, 15, null);
        TextView btnTR = makeBtn("↻", "#1E293B", "#C7D2FE", 12, 15, null);
        attachHoldWalkBtn(btnTL, 0f, 1.0f);
        attachHoldWalkBtn(btnTR, 0f, -1.0f);
        addFixed(turnRow, btnTL, dp(33), dp(32), dp(4));
        addFixed(turnRow, btnTR, dp(33), dp(32), 0);
        sideCol.addView(turnRow);

        LinearLayout elevRow = new LinearLayout(activity);
        elevRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams erLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        erLp.topMargin = dp(4);
        TextView btnUp = makeBtn("↑", "#0F4C5C", "#FFFFFF", 12, 15, null);
        TextView btnDn = makeBtn("↓", "#0F4C5C", "#FFFFFF", 12, 15, null);
        attachHoldWalkBtn(btnUp, 1.0f, 0f);
        attachHoldWalkBtn(btnDn, -1.0f, 0f);
        addFixed(elevRow, btnUp, dp(33), dp(32), dp(4));
        addFixed(elevRow, btnDn, dp(33), dp(32), 0);
        sideCol.addView(elevRow, erLp);

        TextView focusBtn = makeBtn("◎ AIM", "#1D4ED8", "#FFFFFF", 9, 11, v -> sendDirectBridgeModeCmd("walk focus"));
        LinearLayout.LayoutParams fLp = new LinearLayout.LayoutParams(dp(70), dp(30));
        fLp.topMargin = dp(4);
        sideCol.addView(focusBtn, fLp);

        body.addView(sideCol);
        walkPad.addView(body);

        RelativeLayout.LayoutParams wpLp = new RelativeLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        wpLp.leftMargin = dp(12);
        wpLp.topMargin = Math.max(dp(40), screenH - dp(164));
        rootLayout.addView(walkPad, wpLp);
    }

    private void showWalkPad(boolean show) {
        showingWalkPad = show;
        walkJoyX = 0f; walkJoyY = 0f; walkBtnZ = 0f; walkBtnYaw = 0f;
        handler.removeCallbacks(walkTickTask);
        if (walkPad != null) {
            walkPad.setVisibility(show ? View.VISIBLE : View.GONE);
            if (show) {
                walkPad.bringToFront();
                handler.postDelayed(walkTickTask, 55L);
            }
        }
    }

    // =========================================================================
    // ADAPTIVE HINGE CONTROL BAR (ALL/SEL + AUTO/DOOR/FLAP/LEG!)
    // =========================================================================
    private void buildFloatingHingeBar(ViewGroup rootLayout) {
        hingeBar = new LinearLayout(activity);
        hingeBar.setOrientation(LinearLayout.HORIZONTAL);
        hingeBar.setGravity(Gravity.CENTER_VERTICAL);
        hingeBar.setBackground(roundedBg("#C80F172A", 12, "#38BDF8"));
        hingeBar.setPadding(dp(8), dp(5), dp(8), dp(5));
        hingeBar.setVisibility(View.GONE);
        hingeBar.setClickable(true);
        hingeBar.setFocusable(false);

        TextView foldBtn = makeBtn("FOLD / OPEN", "#1D4ED8", "#FFFFFF", 9, 11, v ->
            BFBlenderBridge.sendHingeControl("toggle", hingeScope, hingeKind));
        hingeScopeBtn = makeBtn("ALL", "#0F4C5C", "#FDE68A", 9, 11, v -> {
            hingeScope = "all".equals(hingeScope) ? "selected" : "all";
            hingeScopeBtn.setText("all".equals(hingeScope) ? "ALL" : "SEL");
            BFBlenderBridge.sendHingeControl("fold", hingeScope, hingeKind);
        });
        hingeKindBtn = makeBtn("AUTO", "#334155", "#E2E8F0", 9, 11, v -> {
            if ("auto".equals(hingeKind)) hingeKind = "door";
            else if ("door".equals(hingeKind)) hingeKind = "flap";
            else if ("flap".equals(hingeKind)) hingeKind = "leg";
            else hingeKind = "auto";
            hingeKindBtn.setText(hingeKind.toUpperCase(java.util.Locale.US));
            BFBlenderBridge.sendHingeControl("fold", hingeScope, hingeKind);
        });
        TextView rstHinge = makeBtn("RESET", "#334155", "#93C5FD", 9, 11, v ->
            BFBlenderBridge.sendHingeControl("reset", hingeScope, hingeKind));
        TextView exitHinge = makeBtn("✕ EXIT", "#7F1D1D", "#FECACA", 9, 11, v -> {
            hingeActive = false;
            showHingeBar(false);
            BFBlenderBridge.sendHingeControl("reset", hingeScope, hingeKind);
        });

        addFixed(hingeBar, foldBtn, dp(84), dp(27), dp(4));
        addFixed(hingeBar, hingeScopeBtn, dp(42), dp(27), dp(4));
        addFixed(hingeBar, hingeKindBtn, dp(52), dp(27), dp(4));
        addFixed(hingeBar, rstHinge, dp(50), dp(27), dp(4));
        addFixed(hingeBar, exitHinge, dp(52), dp(27), 0);

        RelativeLayout.LayoutParams lp = new RelativeLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.addRule(RelativeLayout.CENTER_HORIZONTAL);
        lp.addRule(RelativeLayout.ALIGN_PARENT_BOTTOM);
        lp.bottomMargin = dp(10);
        rootLayout.addView(hingeBar, lp);
    }

    private void showHingeBar(boolean show) {
        if (hingeBar != null) {
            hingeBar.setVisibility(show ? View.VISIBLE : View.GONE);
            if (show) hingeBar.bringToFront();
        }
    }

    // =========================================================================
    // ADAPTIVE 2-ROW STRESS TEST BAR (DYNAMIC LOAD PRESETS + NEVER CLIPS!)
    // =========================================================================
    private static String formatLoadLabel(double kg) {
        if (kg >= 1000.0) {
            double t = kg / 1000.0;
            return (t == Math.floor(t) ? String.valueOf((int) t) : String.format(java.util.Locale.US, "%.1f", t)) + "t";
        }
        return Math.round(kg) + "kg";
    }

    private void buildFloatingStressBar(ViewGroup rootLayout) {
        stressBar = new LinearLayout(activity);
        stressBar.setOrientation(LinearLayout.VERTICAL);
        stressBar.setBackground(roundedBg("#C80F172A", 12, "#F97316"));
        stressBar.setPadding(dp(9), dp(5), dp(9), dp(5));
        stressBar.setVisibility(View.GONE);
        stressBar.setClickable(true);
        stressBar.setFocusable(false);

        stressHudMain = new TextView(activity);
        stressHudMain.setText("STRESS TEST • Analyzing slab...");
        stressHudMain.setTextColor(Color.parseColor("#FDBA74"));
        stressHudMain.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        stressHudMain.setTypeface(Typeface.DEFAULT_BOLD);
        stressHudMain.setIncludeFontPadding(false);
        stressHudMain.setSingleLine(true);
        stressBar.addView(stressHudMain);

        stressHudSub = new TextView(activity);
        stressHudSub.setText("Adaptive load presets calibrating...");
        stressHudSub.setTextColor(Color.parseColor("#E2E8F0"));
        stressHudSub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
        stressHudSub.setIncludeFontPadding(false);
        stressHudSub.setSingleLine(true);
        LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sLp.topMargin = dp(1); sLp.bottomMargin = dp(4);
        stressBar.addView(stressHudSub, sLp);

        // Row 1: 5 Adaptive Load Preset Buttons
        LinearLayout row1 = new LinearLayout(activity);
        row1.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams r1Lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(26));
        r1Lp.bottomMargin = dp(4);
        for (int i = 0; i < 5; i++) {
            final int idx = i;
            stressLoadBtns[i] = makeBtn(formatLoadLabel(stressPresetKgs[i]), "#1E293B", "#F8FAFC", 9, 11, v -> {
                stressLoadKg = stressPresetKgs[idx];
                BFBlenderBridge.sendStressTest(stressLoadKg, stressSpot);
            });
            addFixed(row1, stressLoadBtns[i], dp(48), dp(26), i < 4 ? dp(4) : 0);
        }
        stressBar.addView(row1, r1Lp);

        // Row 2: Spot Toggle + Exit (ALWAYS visible, never clipped!)
        LinearLayout row2 = new LinearLayout(activity);
        row2.setOrientation(LinearLayout.HORIZONTAL);
        row2.setGravity(Gravity.CENTER_VERTICAL);
        stressSpotBtn = makeBtn("SPOT: CENTER", "#0E7490", "#FFFFFF", 9, 11, v -> {
            if ("center".equals(stressSpot)) stressSpot = "edge";
            else if ("edge".equals(stressSpot)) stressSpot = "leg";
            else stressSpot = "center";
            stressSpotBtn.setText("leg".equals(stressSpot) ? "SPOT: OVER LEG" : ("SPOT: " + stressSpot.toUpperCase(java.util.Locale.US)));
            BFBlenderBridge.sendStressTest(stressLoadKg, stressSpot);
        });
        TextView exitStressBtn = makeBtn("✕ EXIT STRESS", "#7F1D1D", "#FECACA", 9, 11, v -> {
            stressActive = false;
            showStressBar(false);
            BFBlenderBridge.sendClearStress();
        });
        addFixed(row2, stressSpotBtn, dp(132), dp(26), dp(6));
        addFixed(row2, exitStressBtn, dp(116), dp(26), 0);
        stressBar.addView(row2);

        RelativeLayout.LayoutParams lp = new RelativeLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.addRule(RelativeLayout.CENTER_HORIZONTAL);
        lp.addRule(RelativeLayout.ALIGN_PARENT_BOTTOM);
        lp.bottomMargin = dp(10);
        rootLayout.addView(stressBar, lp);
    }

    private void showStressBar(boolean show) {
        if (stressBar != null) {
            stressBar.setVisibility(show ? View.VISIBLE : View.GONE);
            if (show) stressBar.bringToFront();
        }
    }

    private void updateStressHud(String jsonStr) {
        try {
            JSONObject jo = new JSONObject(jsonStr);
            boolean active = jo.optBoolean("active", false);
            stressActive = active;
            if (!active) {
                showStressBar(false);
                return;
            }
            showStressBar(true);
            String obj = jo.optString("obj", "Part");
            double kg = jo.optDouble("load_kg", 100.0);
            stressLoadKg = kg;
            String spot = jo.optString("spot", "center").toUpperCase(java.util.Locale.US);
            double peak = jo.optDouble("peak_mpa", 0.0);
            double yld = jo.optDouble("yield_mpa", 34.0);
            double sf = jo.optDouble("safety_factor", 1.0);
            String verdict = jo.optString("verdict", "SAFE");
            String colHex = "OVERLOAD!".equals(verdict) ? "#F87171" : ("WARNING".equals(verdict) ? "#FACC15" : "#4ADE80");
            if (stressHudMain != null) {
                stressHudMain.setTextColor(Color.parseColor(colHex));
                stressHudMain.setText(verdict + " • SF " + sf + "x • " + obj);
            }
            if (stressHudSub != null) {
                stressHudSub.setText(formatLoadLabel(kg) + " @ " + spot + " • " + peak + "/" + yld + " MPa");
            }
            JSONArray pre = jo.optJSONArray("presets");
            if (pre != null) {
                for (int i = 0; i < Math.min(5, pre.length()); i++) {
                    double pv = pre.optDouble(i, stressPresetKgs[i]);
                    stressPresetKgs[i] = pv;
                    if (stressLoadBtns[i] != null) {
                        stressLoadBtns[i].setText(formatLoadLabel(pv));
                        boolean isCur = Math.abs(pv - kg) < 1.0;
                        stressLoadBtns[i].setBackground(roundedBg(isCur ? "#0E7490" : "#1E293B", 7, isCur ? "#67E8F9" : "#475569"));
                    }
                }
            }
            if (stressBar != null) {
                stressBar.setBackground(roundedBg("#C80F172A", 12, colHex));
            }
            if ("OVERLOAD!".equals(verdict)) triggerTactileHaptic("bump");
        } catch (Throwable ignored) {
        }
    }

    // =========================================================================
    // LOCKED GYROSCOPE VCAM BAR + LIVE LOCAL DOLLY + PLAY SHOT
    // =========================================================================
    private void attachHoldDollyBtn(View btn, final float fwd, final float right, final float up) {
        btn.setOnTouchListener((v, event) -> {
            int act = event.getActionMasked();
            if (act == MotionEvent.ACTION_DOWN) {
                vcamDollyFwd = fwd; vcamDollyRight = right; vcamDollyUp = up;
                return true;
            }
            if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) {
                vcamDollyFwd = 0f; vcamDollyRight = 0f; vcamDollyUp = 0f;
                return true;
            }
            return false;
        });
    }

    private void buildFloatingVcamBar(ViewGroup rootLayout) {
        vcamBar = new LinearLayout(activity);
        vcamBar.setOrientation(LinearLayout.VERTICAL);
        vcamBar.setBackground(roundedBg("#C80F172A", 12, "#A78BFA"));
        vcamBar.setPadding(dp(9), dp(5), dp(9), dp(5));
        vcamBar.setVisibility(View.GONE);
        vcamBar.setClickable(true);
        vcamBar.setFocusable(false);

        vcamStatusText = new TextView(activity);
        vcamStatusText.setText("GYRO VCAM LOCKED • Tilt Phone + Hold Dolly");
        vcamStatusText.setTextColor(Color.parseColor("#C4B5FD"));
        vcamStatusText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        vcamStatusText.setTypeface(Typeface.DEFAULT_BOLD);
        vcamStatusText.setIncludeFontPadding(false);
        vcamStatusText.setSingleLine(true);
        LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tLp.bottomMargin = dp(4);
        vcamBar.addView(vcamStatusText, tLp);

        // Row 1: Recenter, Record, Play Shot, Sensitivity, Exit
        LinearLayout row1 = new LinearLayout(activity);
        row1.setOrientation(LinearLayout.HORIZONTAL);
        row1.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams r1Lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(27));
        r1Lp.bottomMargin = dp(4);

        TextView recenterBtn = makeBtn("◎ CTR", "#1E3A5F", "#93C5FD", 9, 11, v -> {
            vcamHasBase = false;
            BFBlenderBridge.sendVcamControl("recenter");
            flashFeedback("VCam Recentered", BFVoiceController.STATUS_INFO);
        });
        vcamRecBtn = makeBtn("● REC", "#991B1B", "#FFFFFF", 9, 11, v -> {
            vcamRecording = !vcamRecording;
            vcamRecBtn.setText(vcamRecording ? "■ STOP" : "● REC");
            vcamRecBtn.setBackground(roundedBg(vcamRecording ? "#DC2626" : "#991B1B", 7, "#FCA5A5"));
            BFBlenderBridge.sendVcamControl(vcamRecording ? "rec_start" : "rec_stop");
            if (vcamStatusText != null) {
                vcamStatusText.setText(vcamRecording ? "● RECORDING KEYFRAMES..." : "GYRO VCAM LOCKED • Ready");
            }
        });
        TextView playShotBtn = makeBtn("▶ PLAY", "#14532D", "#86EFAC", 9, 11, v -> {
            vcamRecording = false;
            if (vcamRecBtn != null) vcamRecBtn.setText("● REC");
            BFBlenderBridge.sendVcamControl("play_shot");
        });
        vcamSensBtn = makeBtn("1.0x", "#0F4C5C", "#FDE68A", 9, 11, v -> {
            vcamSensIdx = (vcamSensIdx + 1) % VCAM_SENS.length;
            vcamSensBtn.setText(VCAM_SENS[vcamSensIdx] + "x");
        });
        TextView exitVcamBtn = makeBtn("✕ EXIT", "#334155", "#FFFFFF", 9, 11, v -> stopGyroVcam(true));

        addFixed(row1, recenterBtn, dp(52), dp(26), dp(3));
        addFixed(row1, vcamRecBtn, dp(58), dp(26), dp(3));
        addFixed(row1, playShotBtn, dp(54), dp(26), dp(3));
        addFixed(row1, vcamSensBtn, dp(42), dp(26), dp(3));
        addFixed(row1, exitVcamBtn, dp(50), dp(26), 0);
        vcamBar.addView(row1, r1Lp);

        // Row 2: Live Dolly Pad (fly straight through doorways while panning!)
        LinearLayout row2 = new LinearLayout(activity);
        row2.setOrientation(LinearLayout.HORIZONTAL);
        row2.setGravity(Gravity.CENTER_VERTICAL);
        TextView dFwd = makeBtn("▲ FWD", "#1E293B", "#7DD3FC", 9, 10, null);
        TextView dBak = makeBtn("▼ BACK", "#1E293B", "#7DD3FC", 9, 10, null);
        TextView dLft = makeBtn("◀ L", "#1E293B", "#CBD5E1", 9, 10, null);
        TextView dRgt = makeBtn("▶ R", "#1E293B", "#CBD5E1", 9, 10, null);
        TextView dUp  = makeBtn("↑ UP", "#0F4C5C", "#FFFFFF", 9, 10, null);
        TextView dDn  = makeBtn("↓ DN", "#0F4C5C", "#FFFFFF", 9, 10, null);
        attachHoldDollyBtn(dFwd, 1.0f, 0f, 0f);
        attachHoldDollyBtn(dBak, -1.0f, 0f, 0f);
        attachHoldDollyBtn(dLft, 0f, -1.0f, 0f);
        attachHoldDollyBtn(dRgt, 0f, 1.0f, 0f);
        attachHoldDollyBtn(dUp, 0f, 0f, 1.0f);
        attachHoldDollyBtn(dDn, 0f, 0f, -1.0f);
        addFixed(row2, dFwd, dp(48), dp(26), dp(3));
        addFixed(row2, dBak, dp(50), dp(26), dp(3));
        addFixed(row2, dLft, dp(38), dp(26), dp(3));
        addFixed(row2, dRgt, dp(38), dp(26), dp(3));
        addFixed(row2, dUp,  dp(42), dp(26), dp(3));
        addFixed(row2, dDn,  dp(42), dp(26), 0);
        vcamBar.addView(row2);

        RelativeLayout.LayoutParams lp = new RelativeLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.addRule(RelativeLayout.CENTER_HORIZONTAL);
        lp.addRule(RelativeLayout.ALIGN_PARENT_BOTTOM);
        lp.bottomMargin = dp(10);
        rootLayout.addView(vcamBar, lp);
    }

    private void startGyroVcam() {
        try {
            if (sensorManager == null) {
                sensorManager = (SensorManager) activity.getSystemService(Context.SENSOR_SERVICE);
            }
            if (sensorManager == null) {
                flashFeedback("Gyroscope sensor unavailable", BFVoiceController.STATUS_ERR);
                return;
            }
            rotationSensor = sensorManager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR);
            if (rotationSensor == null) {
                rotationSensor = sensorManager.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR);
            }
            if (rotationSensor == null) {
                flashFeedback("No Gyro/Rotation sensor on device", BFVoiceController.STATUS_ERR);
                return;
            }
            vcamActive = true;
            vcamRecording = false;
            vcamHasBase = false;
            vcamSmoothPitch = 0f; vcamSmoothYaw = 0f; vcamSmoothRoll = 0f;
            vcamDollyFwd = 0f; vcamDollyRight = 0f; vcamDollyUp = 0f;
            if (vcamRecBtn != null) vcamRecBtn.setText("● REC");
            if (vcamStatusText != null) vcamStatusText.setText("GYRO VCAM LOCKED • Tilt Phone + Hold Dolly");
            if (vcamBar != null) {
                vcamBar.setVisibility(View.VISIBLE);
                vcamBar.bringToFront();
            }
            BFBlenderBridge.sendVcamControl("enter");
            handler.removeCallbacks(vcamDollyTask);
            handler.postDelayed(vcamDollyTask, 55L);

            if (vcamSensorListener == null) {
                vcamSensorListener = new SensorEventListener() {
                    private final float[] rotMat = new float[9];
                    private final float[] remapMat = new float[9];
                    private final float[] orient = new float[3];
                    @Override
                    public void onSensorChanged(SensorEvent event) {
                        if (!vcamActive || event == null || event.values == null) return;
                        long now = System.currentTimeMillis();
                        if ((now - lastVcamSendMs) < 50L) return;
                        lastVcamSendMs = now;
                        try {
                            SensorManager.getRotationMatrixFromVector(rotMat, event.values);
                            SensorManager.remapCoordinateSystem(rotMat, SensorManager.AXIS_Y, SensorManager.AXIS_MINUS_X, remapMat);
                            SensorManager.getOrientation(remapMat, orient);
                            float yaw = -orient[0];
                            float pitch = -orient[1];
                            float roll = orient[2];
                            if (!vcamHasBase) {
                                vcamBasePitch = pitch; vcamBaseYaw = yaw; vcamBaseRoll = roll;
                                vcamHasBase = true;
                                return;
                            }
                            float sens = VCAM_SENS[vcamSensIdx];
                            float dpitch = wrapAngleRad(pitch - vcamBasePitch) * sens;
                            float dyaw = wrapAngleRad(yaw - vcamBaseYaw) * sens;
                            float droll = wrapAngleRad(roll - vcamBaseRoll) * (sens * 0.45f);
                            vcamSmoothPitch += (dpitch - vcamSmoothPitch) * 0.35f;
                            vcamSmoothYaw += (dyaw - vcamSmoothYaw) * 0.35f;
                            vcamSmoothRoll += (droll - vcamSmoothRoll) * 0.30f;
                            BFBlenderBridge.sendVcamPose(vcamSmoothPitch, vcamSmoothYaw, vcamSmoothRoll, vcamRecording);
                        } catch (Throwable ignored) {
                        }
                    }
                    @Override
                    public void onAccuracyChanged(Sensor sensor, int accuracy) {}
                };
            }
            sensorManager.unregisterListener(vcamSensorListener);
            sensorManager.registerListener(vcamSensorListener, rotationSensor, SensorManager.SENSOR_DELAY_GAME);
        } catch (Throwable t) {
            Log.e(TAG, "VCam start failed", t);
            flashFeedback("VCam error", BFVoiceController.STATUS_ERR);
        }
    }

    private static float wrapAngleRad(float a) {
        while (a > (float) Math.PI) a -= (float) (2.0 * Math.PI);
        while (a < -(float) Math.PI) a += (float) (2.0 * Math.PI);
        return a;
    }

    private void stopGyroVcam(boolean notifyBridge) {
        vcamActive = false;
        vcamRecording = false;
        vcamDollyFwd = 0f; vcamDollyRight = 0f; vcamDollyUp = 0f;
        handler.removeCallbacks(vcamDollyTask);
        if (sensorManager != null && vcamSensorListener != null) {
            try { sensorManager.unregisterListener(vcamSensorListener); } catch (Throwable ignored) {}
        }
        if (vcamBar != null) vcamBar.setVisibility(View.GONE);
        if (notifyBridge) BFBlenderBridge.sendVcamControl("exit");
    }

    public void destroy() {
        SDLActivity.bfTextInputHook = null;
        cancelPendingRecognize();
        handler.removeCallbacks(clearStatusTask);
        handler.removeCallbacks(pollBridgeFeedbackTask);
        handler.removeCallbacks(pollStepAcksTask);
        BFBlenderBridge.sendClearHighlight();
        if (stepsPane != null && rootLayout != null) {
            try { rootLayout.removeView(stepsPane); } catch (Throwable ignored) {}
        }
        if (modesDropdown != null && rootLayout != null) {
            try { rootLayout.removeView(modesDropdown); } catch (Throwable ignored) {}
        }
        if (modesSubBranch != null && rootLayout != null) {
            try { rootLayout.removeView(modesSubBranch); } catch (Throwable ignored) {}
        }
        if (hingeBar != null && rootLayout != null) {
            try { rootLayout.removeView(hingeBar); } catch (Throwable ignored) {}
        }
        if (partsPane != null && rootLayout != null) {
            try { rootLayout.removeView(partsPane); } catch (Throwable ignored) {}
        }
        handler.removeCallbacks(walkTickTask);
        if (walkPad != null && rootLayout != null) {
            try { rootLayout.removeView(walkPad); } catch (Throwable ignored) {}
        }
        stopGyroVcam(false);
        if (buildPlayerBar != null && rootLayout != null) {
            try { rootLayout.removeView(buildPlayerBar); } catch (Throwable ignored) {}
        }
        if (stressBar != null && rootLayout != null) {
            try { rootLayout.removeView(stressBar); } catch (Throwable ignored) {}
        }
        if (vcamBar != null && rootLayout != null) {
            try { rootLayout.removeView(vcamBar); } catch (Throwable ignored) {}
        }
        voiceController.destroy();
        if (mlRecognizer != null) {
            try { mlRecognizer.close(); } catch (Throwable ignored) {}
            mlRecognizer = null;
        }
    }
}
