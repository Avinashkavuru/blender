package org.blender.blender;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import com.google.android.gms.tasks.OnFailureListener;
import com.google.android.gms.tasks.OnSuccessListener;
import com.google.mlkit.common.model.DownloadConditions;
import com.google.mlkit.common.model.RemoteModelManager;
import com.google.mlkit.vision.digitalink.DigitalInkRecognition;
import com.google.mlkit.vision.digitalink.DigitalInkRecognitionModel;
import com.google.mlkit.vision.digitalink.DigitalInkRecognitionModelIdentifier;
import com.google.mlkit.vision.digitalink.DigitalInkRecognizer;
import com.google.mlkit.vision.digitalink.DigitalInkRecognizerOptions;
import com.google.mlkit.vision.digitalink.Ink;
import com.google.mlkit.vision.digitalink.RecognitionCandidate;
import com.google.mlkit.vision.digitalink.RecognitionResult;

import org.libsdl.app.SDLActivity;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * BFTouchOverlay — V17 Exact Bottom-Docked Layout + ML Kit Digital Ink + V18 Studio Upgrades:
 *   - Top-left floating blue KEYS pill when collapsed (never blocks viewport)
 *   - Bottom-docked studio panel when expanded (top 58% viewport unobstructed):
 *     * Top Bar: [CMD/TXT] | Candidate & Live Status Strip | [↑] [CLIP] [STEPS] [MIC] [▼]
 *     * Left Modifier Stack: [CTRL] [SHIFT] [ALT] [TAB] [ESC]
 *     * Center-Right Workspace:
 *         1. Glowing Cyan-Bordered ML Kit Digital Ink Handwriting Canvas (default)
 *         2. 123 Numpad & Quick Blender Keys Grid (toggled by bottom-left 123 button)
 *         3. CLIP Panel: "Clipboard (CMD Mode)", [RUN] [↻] [CLR], full-width green
 *            "▶ RUN ALL (N commands)", multi-line editor, and Saved Scripts drawer
 *         4. STEPS Panel (next to CLIP): search filter, #step, object badge, command,
 *            EDIT button (glows object in Blender) + Blue Chip "▶ REBUILD"
 *     * Bottom Action Bar: [123] | [ SEND ] | [⌫] | [↵]
 */
public class BFTouchOverlay implements SDLActivity.BFTextInputHook, BFVoiceController.Listener {

    private static final int WORKSPACE_INK = 0;
    private static final int WORKSPACE_NUMPAD = 1;
    private static final int WORKSPACE_CLIP = 2;
    private static final int WORKSPACE_STEPS = 3;

    private final Activity mActivity;
    private final ViewGroup mRootLayout;
    private final Runnable mEnforceFullscreen;
    private final Handler mHandler;
    private final BFStepStore mStepStore;

    private BFVoiceController mVoiceController;
    private DigitalInkRecognizer mInkRecognizer;
    private boolean mInkModelReady = false;

    private FrameLayout mOverlayRoot;
    private TextView mCollapsedKeysBtn;
    private LinearLayout mBottomDock;

    // Top control bar views
    private TextView mBtnModeCmdTxt;
    private LinearLayout mCandidateStrip;
    private TextView mLiveStatusText;
    private TextView mBtnShiftUp;
    private TextView mBtnClipTab;
    private TextView mBtnStepsTab;
    private TextView mBtnMic;
    private TextView mBtnMinimize;

    // Left modifier buttons
    private TextView mModCtrl;
    private TextView mModShift;
    private TextView mModAlt;

    // Center-right workspace containers
    private FrameLayout mWorkspaceHost;
    private FrameLayout mInkPanel;
    private InkCanvasView mInkCanvas;
    private TextView mInkHintLabel;
    private LinearLayout mNumpadPanel;

    // CLIP workspace views
    private LinearLayout mClipPanel;
    private TextView mClipHeaderLabel;
    private TextView mBtnClipSavedToggle;
    private TextView mBtnRunAll;
    private EditText mClipEditor;
    private EditText mScriptTitleInput;
    private LinearLayout mSavedScriptsDrawer;
    private LinearLayout mSavedScriptsList;
    private boolean mShowingSavedScripts = false;

    // STEPS workspace views
    private LinearLayout mStepsPanel;
    private EditText mStepsSearchInput;
    private LinearLayout mEditBanner;
    private TextView mEditHeaderLabel;
    private EditText mEditCommandInput;
    private LinearLayout mStepsListContainer;

    // Bottom bar views
    private TextView mBtnNumToggle;
    private TextView mBtnSendSpace;
    private TextView mBtnBackspace;
    private TextView mBtnEnter;

    private BFStepStore.StepRecord mEditingStep;
    private int mWorkspaceMode = WORKSPACE_INK;
    private boolean mPanelExpanded = false;
    private boolean mDockTall = false;
    private boolean mTxtMode = false;
    private boolean mTextInputHookActive = false;
    private boolean mCtrlHeld = false;
    private boolean mShiftHeld = false;
    private boolean mAltHeld = false;
    private boolean mDestroyed = false;

    private final StringBuilder mTypedBuffer = new StringBuilder();
    private final List<String> mCurrentCandidates = new ArrayList<>();
    private final Runnable mPollRunnable;
    private final Runnable mRecognizeRunnable;

    public BFTouchOverlay(Activity activity, ViewGroup rootLayout, Runnable enforceFullscreen) {
        this.mActivity = activity;
        this.mRootLayout = rootLayout;
        this.mEnforceFullscreen = enforceFullscreen;
        this.mHandler = new Handler(Looper.getMainLooper());
        this.mStepStore = BFStepStore.getInstance(activity);

        BFBlenderBridge.init(activity);

        this.mPollRunnable = new Runnable() {
            @Override
            public void run() {
                if (mDestroyed) {
                    return;
                }
                pollBridgeUpdates();
                mHandler.postDelayed(this, 240L);
            }
        };

        this.mRecognizeRunnable = new Runnable() {
            @Override
            public void run() {
                runInkRecognition();
            }
        };

        this.mVoiceController = new BFVoiceController(activity, this);
        initDigitalInk();
        buildV17RestoredLayout();
        mHandler.postDelayed(mPollRunnable, 300L);
    }

    // --------------------------------------------------------------------------
    // Google ML Kit Digital Ink Setup
    // --------------------------------------------------------------------------

    private void initDigitalInk() {
        try {
            DigitalInkRecognitionModelIdentifier modelId =
                DigitalInkRecognitionModelIdentifier.fromLanguageTag("en-US");
            if (modelId == null) {
                return;
            }
            final DigitalInkRecognitionModel model =
                DigitalInkRecognitionModel.builder(modelId).build();
            RemoteModelManager rmm = RemoteModelManager.getInstance();
            rmm.download(model, new DownloadConditions.Builder().build())
                .addOnSuccessListener(new OnSuccessListener<Void>() {
                    @Override
                    public void onSuccess(Void unused) {
                        try {
                            mInkRecognizer = DigitalInkRecognition.getClient(
                                DigitalInkRecognizerOptions.builder(model).build()
                            );
                            mInkModelReady = true;
                        } catch (Exception ignored) {
                        }
                    }
                })
                .addOnFailureListener(new OnFailureListener() {
                    @Override
                    public void onFailure(Exception e) {
                        mInkModelReady = false;
                    }
                });
        } catch (Exception ignored) {
        }
    }

    private void runInkRecognition() {
        if (mInkCanvas == null || !mInkCanvas.hasStrokes()) {
            return;
        }
        Ink ink = mInkCanvas.buildInk();
        if (mInkRecognizer == null || !mInkModelReady) {
            return;
        }
        mInkRecognizer.recognize(ink)
            .addOnSuccessListener(new OnSuccessListener<RecognitionResult>() {
                @Override
                public void onSuccess(RecognitionResult result) {
                    if (result == null || result.getCandidates().isEmpty()) {
                        return;
                    }
                    mCurrentCandidates.clear();
                    List<RecognitionCandidate> cands = result.getCandidates();
                    int max = Math.min(5, cands.size());
                    for (int i = 0; i < max; i++) {
                        String t = cands.get(i).getText();
                        if (t != null && !t.trim().isEmpty()) {
                            mCurrentCandidates.add(t.trim());
                        }
                    }
                    if (!mCurrentCandidates.isEmpty()) {
                        String top = mCurrentCandidates.get(0);
                        mTypedBuffer.setLength(0);
                        mTypedBuffer.append(top);
                        updateInkHintAndCandidates();
                    }
                }
            });
    }

    // --------------------------------------------------------------------------
    // UI Styling Helpers (Exact V17 Dark Navy + Cyan Glow Palette)
    // --------------------------------------------------------------------------

    private int dp(int v) {
        return Math.round(TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP, v, mActivity.getResources().getDisplayMetrics()
        ));
    }

    private GradientDrawable boxBg(int fill, int stroke, int strokeDp, int radiusDp) {
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(fill);
        gd.setCornerRadius(dp(radiusDp));
        if (stroke != 0 && strokeDp > 0) {
            gd.setStroke(dp(strokeDp), stroke);
        }
        return gd;
    }

    private TextView makeBtn(String label, int fill, int textColor, int padH, int padV, int radiusDp) {
        TextView tv = new TextView(mActivity);
        tv.setText(label);
        tv.setTextColor(textColor);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(dp(padH), dp(padV), dp(padH), dp(padV));
        tv.setBackground(boxBg(fill, 0x33475569, 1, radiusDp));
        return tv;
    }

    // --------------------------------------------------------------------------
    // Build V17 Exact Layout + V18 STEPS & Fast Batch Integration
    // --------------------------------------------------------------------------

    private void buildV17RestoredLayout() {
        mOverlayRoot = new FrameLayout(mActivity);
        mOverlayRoot.setLayoutParams(new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        ));

        // 1. Collapsed Top-Left Floating Blue KEYS Pill (Exact V17 position next to Blender top menus)
        mCollapsedKeysBtn = new TextView(mActivity);
        mCollapsedKeysBtn.setText("KEYS");
        mCollapsedKeysBtn.setTextColor(Color.WHITE);
        mCollapsedKeysBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        mCollapsedKeysBtn.setTypeface(Typeface.DEFAULT_BOLD);
        mCollapsedKeysBtn.setGravity(Gravity.CENTER);
        mCollapsedKeysBtn.setPadding(dp(14), dp(5), dp(14), dp(5));
        mCollapsedKeysBtn.setBackground(boxBg(0xFF2563EB, 0x8893C5FD, 1, 8));
        FrameLayout.LayoutParams keysLp = new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        );
        keysLp.gravity = Gravity.TOP | Gravity.START;
        keysLp.leftMargin = dp(56);
        keysLp.topMargin = dp(42);
        mOverlayRoot.addView(mCollapsedKeysBtn, keysLp);

        // 2. Expanded Bottom-Docked Studio Panel (Leaves top ~58% viewport 100% unobstructed!)
        mBottomDock = new LinearLayout(mActivity);
        mBottomDock.setOrientation(LinearLayout.VERTICAL);
        mBottomDock.setPadding(dp(6), dp(5), dp(6), dp(5));
        mBottomDock.setBackground(boxBg(0xF0141A26, 0x88334155, 1, 12));
        mBottomDock.setVisibility(View.GONE);

        int screenH = mActivity.getResources().getDisplayMetrics().heightPixels;
        int dockH = Math.max(dp(178), Math.min(dp(230), Math.round(screenH * 0.44f)));
        FrameLayout.LayoutParams dockLp = new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            dockH
        );
        dockLp.gravity = Gravity.BOTTOM;
        dockLp.leftMargin = dp(54);
        dockLp.rightMargin = dp(4);
        dockLp.bottomMargin = dp(3);
        mOverlayRoot.addView(mBottomDock, dockLp);

        buildTopControlBar();
        buildMiddleWorkspace();
        buildBottomActionBar();

        wireAllListeners();
        mRootLayout.addView(mOverlayRoot);
        refreshModeVisuals();
    }

    private void buildTopControlBar() {
        LinearLayout topBar = new LinearLayout(mActivity);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams barLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(30)
        );
        barLp.bottomMargin = dp(4);
        topBar.setLayoutParams(barLp);

        mBtnModeCmdTxt = makeBtn("CMD", 0xFF16A34A, Color.WHITE, 10, 4, 6);
        LinearLayout.LayoutParams modeLp = new LinearLayout.LayoutParams(dp(48), ViewGroup.LayoutParams.MATCH_PARENT);
        modeLp.rightMargin = dp(5);
        topBar.addView(mBtnModeCmdTxt, modeLp);

        // Candidate pills + live status strip
        mCandidateStrip = new LinearLayout(mActivity);
        mCandidateStrip.setOrientation(LinearLayout.HORIZONTAL);
        mCandidateStrip.setGravity(Gravity.CENTER_VERTICAL);
        topBar.addView(mCandidateStrip);

        mLiveStatusText = new TextView(mActivity);
        mLiveStatusText.setText("V18 Ready");
        mLiveStatusText.setTextColor(0xFF4ADE80);
        mLiveStatusText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        mLiveStatusText.setTypeface(Typeface.DEFAULT_BOLD);
        mLiveStatusText.setSingleLine(true);
        mLiveStatusText.setPadding(dp(6), 0, dp(6), 0);
        LinearLayout.LayoutParams stLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        topBar.addView(mLiveStatusText, stLp);

        // Right-side action tabs: [↑] [CLIP] [STEPS] [MIC] [▼]
        mBtnShiftUp = makeBtn("\u2191", 0xFF222B3E, Color.WHITE, 9, 4, 6);
        mBtnClipTab = makeBtn("CLIP", 0xFF222B3E, Color.WHITE, 10, 4, 6);
        mBtnStepsTab = makeBtn("STEPS", 0xFF222B3E, Color.WHITE, 10, 4, 6);
        mBtnMic = makeBtn("MIC", 0xFF1E3A5F, 0xFF93C5FD, 10, 4, 6);
        mBtnMinimize = makeBtn("\u25BC", 0xFF222B3E, Color.WHITE, 9, 4, 6);

        View[] rightBtns = new View[]{mBtnShiftUp, mBtnClipTab, mBtnStepsTab, mBtnMic, mBtnMinimize};
        for (int i = 0; i < rightBtns.length; i++) {
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT
            );
            if (i < rightBtns.length - 1) {
                rlp.rightMargin = dp(4);
            }
            topBar.addView(rightBtns[i], rlp);
        }

        mBottomDock.addView(topBar);
        populateDefaultCandidates();
    }

    private void populateDefaultCandidates() {
        mCandidateStrip.removeAllViews();
        String[] defaults = mCurrentCandidates.isEmpty()
            ? new String[]{"X", "T", "Y"}
            : mCurrentCandidates.toArray(new String[0]);
        for (int i = 0; i < defaults.length; i++) {
            final String token = defaults[i];
            TextView chip = makeBtn(token, 0xFF222B3E, 0xFFE2E8F0, 8, 3, 5);
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT
            );
            clp.rightMargin = dp(4);
            chip.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    mTypedBuffer.setLength(0);
                    mTypedBuffer.append(token);
                    if (mInkCanvas != null) {
                        mInkCanvas.clear();
                    }
                    updateInkHintAndCandidates();
                }
            });
            mCandidateStrip.addView(chip, clp);
        }
    }

    private void buildMiddleWorkspace() {
        LinearLayout midRow = new LinearLayout(mActivity);
        midRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams midLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        );
        midRow.setLayoutParams(midLp);

        // Left vertical modifier stack: CTRL, SHIFT, ALT, TAB, ESC
        LinearLayout leftCol = new LinearLayout(mActivity);
        leftCol.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams leftLp = new LinearLayout.LayoutParams(
            dp(56), ViewGroup.LayoutParams.MATCH_PARENT
        );
        leftLp.rightMargin = dp(5);
        leftCol.setLayoutParams(leftLp);

        mModCtrl = makeBtn("CTRL", 0xFF222B3E, Color.WHITE, 4, 2, 6);
        mModShift = makeBtn("SHIFT", 0xFF222B3E, Color.WHITE, 4, 2, 6);
        mModAlt = makeBtn("ALT", 0xFF222B3E, Color.WHITE, 4, 2, 6);
        TextView btnTab = makeBtn("TAB", 0xFF222B3E, Color.WHITE, 4, 2, 6);
        TextView btnEsc = makeBtn("ESC", 0xFF222B3E, Color.WHITE, 4, 2, 6);

        View[] leftKeys = new View[]{mModCtrl, mModShift, mModAlt, btnTab, btnEsc};
        for (int i = 0; i < leftKeys.length; i++) {
            LinearLayout.LayoutParams klp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            );
            if (i < leftKeys.length - 1) {
                klp.bottomMargin = dp(3);
            }
            leftCol.addView(leftKeys[i], klp);
        }

        mModCtrl.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                mCtrlHeld = !mCtrlHeld;
                mModCtrl.setBackground(boxBg(mCtrlHeld ? 0xFF2563EB : 0xFF222B3E, 0x33475569, 1, 6));
            }
        });
        mModShift.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                mShiftHeld = !mShiftHeld;
                mModShift.setBackground(boxBg(mShiftHeld ? 0xFF2563EB : 0xFF222B3E, 0x33475569, 1, 6));
            }
        });
        mModAlt.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                mAltHeld = !mAltHeld;
                mModAlt.setBackground(boxBg(mAltHeld ? 0xFF2563EB : 0xFF222B3E, 0x33475569, 1, 6));
            }
        });
        btnTab.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                BFKeyInjector.sendKey(KeyEvent.KEYCODE_TAB);
                setLiveStatus("\u2192 TAB (Mode Toggle)", true);
            }
        });
        btnEsc.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                BFKeyInjector.sendKey(KeyEvent.KEYCODE_ESCAPE);
                setLiveStatus("\u2192 ESC", true);
            }
        });

        midRow.addView(leftCol);

        // Center-Right Workspace Host
        mWorkspaceHost = new FrameLayout(mActivity);
        mWorkspaceHost.setLayoutParams(new LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.MATCH_PARENT, 1f
        ));

        buildInkWorkspace();
        buildNumpadWorkspace();
        buildClipWorkspace();
        buildStepsWorkspace();

        mWorkspaceHost.addView(mInkPanel);
        mWorkspaceHost.addView(mNumpadPanel);
        mWorkspaceHost.addView(mClipPanel);
        mWorkspaceHost.addView(mStepsPanel);

        midRow.addView(mWorkspaceHost);
        mBottomDock.addView(midRow);
    }

    private void buildInkWorkspace() {
        mInkPanel = new FrameLayout(mActivity);
        mInkPanel.setLayoutParams(new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ));
        mInkPanel.setBackground(boxBg(0xFF101726, 0xFF38BDF8, 2, 10));

        mInkHintLabel = new TextView(mActivity);
        mInkHintLabel.setText("CMD \u2014 Any Blender shortcut (G, R, S, Ctrl+Tab, SX5, F3)");
        mInkHintLabel.setTextColor(0x9994A3B8);
        mInkHintLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        mInkHintLabel.setGravity(Gravity.CENTER);
        mInkPanel.addView(mInkHintLabel, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ));

        mInkCanvas = new InkCanvasView(mActivity);
        mInkPanel.addView(mInkCanvas, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ));

        TextView btnClearInk = makeBtn("\u00D7", 0x661E293B, 0xFF94A3B8, 8, 2, 6);
        FrameLayout.LayoutParams clrLp = new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        );
        clrLp.gravity = Gravity.TOP | Gravity.END;
        clrLp.topMargin = dp(4);
        clrLp.rightMargin = dp(6);
        btnClearInk.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                mTypedBuffer.setLength(0);
                mCurrentCandidates.clear();
                if (mInkCanvas != null) {
                    mInkCanvas.clear();
                }
                populateDefaultCandidates();
                updateInkHintAndCandidates();
            }
        });
        mInkPanel.addView(btnClearInk, clrLp);
    }

    private void buildNumpadWorkspace() {
        mNumpadPanel = new LinearLayout(mActivity);
        mNumpadPanel.setOrientation(LinearLayout.VERTICAL);
        mNumpadPanel.setPadding(dp(4), dp(4), dp(4), dp(4));
        mNumpadPanel.setBackground(boxBg(0xFF101726, 0x5538BDF8, 1, 10));
        mNumpadPanel.setVisibility(View.GONE);

        String[][] grid = new String[][]{
            {"7", "8", "9", "G", "R", "S", "E", "I"},
            {"4", "5", "6", "X", "Y", "Z", "A", "M"},
            {"1", "2", "3", "0", ".", "-", "NUM1", "NUM3"},
            {"NUM7", "NUM0", "NUM.", "CTRL+B", "CTRL+R", "SHIFT+D", "UNDO", "REDO"}
        };
        for (int r = 0; r < grid.length; r++) {
            LinearLayout row = new LinearLayout(mActivity);
            row.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            );
            if (r < grid.length - 1) {
                rlp.bottomMargin = dp(3);
            }
            row.setLayoutParams(rlp);
            for (int c = 0; c < grid[r].length; c++) {
                final String tok = grid[r][c];
                TextView key = makeBtn(tok, 0xFF1E293B, Color.WHITE, 2, 2, 5);
                LinearLayout.LayoutParams klp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
                if (c < grid[r].length - 1) {
                    klp.rightMargin = dp(3);
                }
                key.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        handleNumpadKey(tok);
                    }
                });
                row.addView(key, klp);
            }
            mNumpadPanel.addView(row);
        }
    }

    private void buildClipWorkspace() {
        mClipPanel = new LinearLayout(mActivity);
        mClipPanel.setOrientation(LinearLayout.VERTICAL);
        mClipPanel.setPadding(dp(6), dp(4), dp(6), dp(4));
        mClipPanel.setBackground(boxBg(0xFF111827, 0xFF38BDF8, 1, 10));
        mClipPanel.setVisibility(View.GONE);

        // Top CLIP bar: "Clipboard (CMD Mode) — Tap or press ↵ to Run" + [SAVED] [RUN] [↻] [CLR]
        LinearLayout clipTop = new LinearLayout(mActivity);
        clipTop.setOrientation(LinearLayout.HORIZONTAL);
        clipTop.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams ctLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(24)
        );
        ctLp.bottomMargin = dp(3);
        clipTop.setLayoutParams(ctLp);

        mClipHeaderLabel = new TextView(mActivity);
        mClipHeaderLabel.setText("Clipboard (CMD Mode) \u2014 Tap or press \u21B5 to Run");
        mClipHeaderLabel.setTextColor(0xFFE2E8F0);
        mClipHeaderLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
        mClipHeaderLabel.setTypeface(Typeface.DEFAULT_BOLD);
        mClipHeaderLabel.setSingleLine(true);
        clipTop.addView(mClipHeaderLabel, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        mBtnClipSavedToggle = makeBtn("SAVED", 0xFF1E3A5F, 0xFF93C5FD, 7, 2, 5);
        TextView btnClipRun = makeBtn("RUN", 0xFF16A34A, Color.WHITE, 8, 2, 5);
        TextView btnClipReload = makeBtn("\u21BB", 0xFF2563EB, Color.WHITE, 8, 2, 5);
        TextView btnClipClr = makeBtn("CLR", 0xFF2B1620, 0xFFF87171, 8, 2, 5);
        btnClipClr.setBackground(boxBg(0xFF2B1620, 0xFFDC2626, 1, 5));

        View[] cBtns = new View[]{mBtnClipSavedToggle, btnClipRun, btnClipReload, btnClipClr};
        for (int i = 0; i < cBtns.length; i++) {
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT
            );
            blp.leftMargin = dp(4);
            clipTop.addView(cBtns[i], blp);
        }
        mClipPanel.addView(clipTop);

        // Full-width Green Button: ▶ RUN ALL (N commands)
        mBtnRunAll = makeBtn("\u25B6 RUN ALL (0 commands)", 0xFF16A34A, Color.WHITE, 10, 4, 12);
        LinearLayout.LayoutParams runAllLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(26)
        );
        runAllLp.bottomMargin = dp(3);
        mClipPanel.addView(mBtnRunAll, runAllLp);

        // Multi-line command editor
        mClipEditor = new EditText(mActivity);
        mClipEditor.setHint("Paste commands (1 per line) or tap \u21BB to load clipboard...");
        mClipEditor.setHintTextColor(0x7794A3B8);
        mClipEditor.setTextColor(0xFFF8FAFC);
        mClipEditor.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        mClipEditor.setTypeface(Typeface.MONOSPACE);
        mClipEditor.setGravity(Gravity.TOP | Gravity.START);
        mClipEditor.setPadding(dp(6), dp(4), dp(6), dp(4));
        mClipEditor.setBackground(boxBg(0xFF0B111E, 0x44475569, 1, 6));
        mClipPanel.addView(mClipEditor, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        ));

        // Saved SQLite Scripts Sub-drawer (toggled by SAVED button inside CLIP)
        mSavedScriptsDrawer = new LinearLayout(mActivity);
        mSavedScriptsDrawer.setOrientation(LinearLayout.VERTICAL);
        mSavedScriptsDrawer.setVisibility(View.GONE);
        mSavedScriptsDrawer.setLayoutParams(new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        ));

        LinearLayout saveBar = new LinearLayout(mActivity);
        saveBar.setOrientation(LinearLayout.HORIZONTAL);
        saveBar.setGravity(Gravity.CENTER_VERTICAL);
        mScriptTitleInput = new EditText(mActivity);
        mScriptTitleInput.setHint("Save current CLIP script as...");
        mScriptTitleInput.setHintTextColor(0x8894A3B8);
        mScriptTitleInput.setTextColor(Color.WHITE);
        mScriptTitleInput.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
        mScriptTitleInput.setSingleLine(true);
        mScriptTitleInput.setPadding(dp(6), dp(2), dp(6), dp(2));
        mScriptTitleInput.setBackground(boxBg(0xFF0B111E, 0x44475569, 1, 5));
        saveBar.addView(mScriptTitleInput, new LinearLayout.LayoutParams(0, dp(24), 1f));
        TextView btnSaveNow = makeBtn("SAVE", 0xFF16A34A, Color.WHITE, 8, 2, 5);
        LinearLayout.LayoutParams snLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(24));
        snLp.leftMargin = dp(4);
        saveBar.addView(btnSaveNow, snLp);
        mSavedScriptsDrawer.addView(saveBar);

        ScrollView scSv = new ScrollView(mActivity);
        mSavedScriptsList = new LinearLayout(mActivity);
        mSavedScriptsList.setOrientation(LinearLayout.VERTICAL);
        scSv.addView(mSavedScriptsList);
        mSavedScriptsDrawer.addView(scSv, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        ));
        mClipPanel.addView(mSavedScriptsDrawer);

        mClipEditor.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                updateRunAllButtonCount();
            }

            @Override
            public void afterTextChanged(Editable s) {
            }
        });

        btnClipReload.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                loadFromSystemClipboard(true);
            }
        });
        btnClipRun.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                runFirstOrAllClipLines(false);
            }
        });
        mBtnRunAll.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                runFirstOrAllClipLines(true);
            }
        });
        btnClipClr.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                mClipEditor.setText("");
                updateRunAllButtonCount();
            }
        });
        mBtnClipSavedToggle.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                mShowingSavedScripts = !mShowingSavedScripts;
                mClipEditor.setVisibility(mShowingSavedScripts ? View.GONE : View.VISIBLE);
                mSavedScriptsDrawer.setVisibility(mShowingSavedScripts ? View.VISIBLE : View.GONE);
                mBtnClipSavedToggle.setBackground(boxBg(
                    mShowingSavedScripts ? 0xFF2563EB : 0xFF1E3A5F, 0x33475569, 1, 5
                ));
                if (mShowingSavedScripts) {
                    refreshSavedScriptsList();
                }
            }
        });
        btnSaveNow.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                String body = mClipEditor.getText().toString().trim();
                if (!body.isEmpty()) {
                    mStepStore.saveScript(mScriptTitleInput.getText().toString().trim(), body);
                    mScriptTitleInput.setText("");
                    refreshSavedScriptsList();
                    setLiveStatus("\u2192 Saved script to SQLite", true);
                }
            }
        });
    }

    private void buildStepsWorkspace() {
        mStepsPanel = new LinearLayout(mActivity);
        mStepsPanel.setOrientation(LinearLayout.VERTICAL);
        mStepsPanel.setPadding(dp(6), dp(4), dp(6), dp(4));
        mStepsPanel.setBackground(boxBg(0xFF111827, 0xFF38BDF8, 1, 10));
        mStepsPanel.setVisibility(View.GONE);

        // Search + SYNC + CLEAR
        LinearLayout sTop = new LinearLayout(mActivity);
        sTop.setOrientation(LinearLayout.HORIZONTAL);
        sTop.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams stLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(24)
        );
        stLp.bottomMargin = dp(3);
        sTop.setLayoutParams(stLp);

        mStepsSearchInput = new EditText(mActivity);
        mStepsSearchInput.setHint("Search step #, object, or command...");
        mStepsSearchInput.setHintTextColor(0x8894A3B8);
        mStepsSearchInput.setTextColor(Color.WHITE);
        mStepsSearchInput.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
        mStepsSearchInput.setSingleLine(true);
        mStepsSearchInput.setPadding(dp(6), dp(2), dp(6), dp(2));
        mStepsSearchInput.setBackground(boxBg(0xFF0B111E, 0x44475569, 1, 5));
        sTop.addView(mStepsSearchInput, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));

        TextView btnSync = makeBtn("SYNC", 0xFF222B3E, Color.WHITE, 7, 2, 5);
        TextView btnClrSteps = makeBtn("CLR", 0xFFDC2626, Color.WHITE, 7, 2, 5);
        LinearLayout.LayoutParams b1 = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT);
        b1.leftMargin = dp(4);
        LinearLayout.LayoutParams b2 = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT);
        b2.leftMargin = dp(4);
        sTop.addView(btnSync, b1);
        sTop.addView(btnClrSteps, b2);
        mStepsPanel.addView(sTop);

        // Inline EDIT + Blue Chip ▶ REBUILD Banner
        mEditBanner = new LinearLayout(mActivity);
        mEditBanner.setOrientation(LinearLayout.HORIZONTAL);
        mEditBanner.setGravity(Gravity.CENTER_VERTICAL);
        mEditBanner.setPadding(dp(5), dp(3), dp(5), dp(3));
        mEditBanner.setBackground(boxBg(0xFF0F2942, 0xFF38BDF8, 1, 6));
        mEditBanner.setVisibility(View.GONE);
        LinearLayout.LayoutParams ebLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(28)
        );
        ebLp.bottomMargin = dp(3);
        mEditBanner.setLayoutParams(ebLp);

        mEditHeaderLabel = new TextView(mActivity);
        mEditHeaderLabel.setTextColor(0xFF7DD3FC);
        mEditHeaderLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f);
        mEditHeaderLabel.setTypeface(Typeface.DEFAULT_BOLD);
        LinearLayout.LayoutParams ehLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        );
        ehLp.rightMargin = dp(4);
        mEditBanner.addView(mEditHeaderLabel, ehLp);

        mEditCommandInput = new EditText(mActivity);
        mEditCommandInput.setTextColor(Color.WHITE);
        mEditCommandInput.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
        mEditCommandInput.setSingleLine(true);
        mEditCommandInput.setPadding(dp(5), dp(1), dp(5), dp(1));
        mEditCommandInput.setBackground(boxBg(0xFF09121E, 0x6638BDF8, 1, 5));
        mEditBanner.addView(mEditCommandInput, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));

        // Blue Chip ▶ REBUILD
        TextView btnRebuild = makeBtn("\u25B6 REBUILD", 0xFF2563EB, Color.WHITE, 8, 2, 12);
        btnRebuild.setBackground(boxBg(0xFF2563EB, 0xFF93C5FD, 1, 12));
        TextView btnCancelEdit = makeBtn("\u00D7", 0xFF334155, Color.WHITE, 7, 2, 6);
        LinearLayout.LayoutParams rbLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT);
        rbLp.leftMargin = dp(4);
        LinearLayout.LayoutParams ceLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT);
        ceLp.leftMargin = dp(3);
        mEditBanner.addView(btnRebuild, rbLp);
        mEditBanner.addView(btnCancelEdit, ceLp);
        mStepsPanel.addView(mEditBanner);

        ScrollView sv = new ScrollView(mActivity);
        mStepsListContainer = new LinearLayout(mActivity);
        mStepsListContainer.setOrientation(LinearLayout.VERTICAL);
        sv.addView(mStepsListContainer);
        mStepsPanel.addView(sv, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        ));

        mStepsSearchInput.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                refreshStepsList();
            }

            @Override
            public void afterTextChanged(Editable s) {
            }
        });
        btnSync.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                pollBridgeUpdates();
                refreshStepsList();
            }
        });
        btnClrSteps.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                mStepStore.clearAllSteps();
                cancelStepEdit();
                refreshStepsList();
            }
        });
        btnRebuild.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                executeBlueChipRebuild();
            }
        });
        btnCancelEdit.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                cancelStepEdit();
            }
        });
    }

    private void buildBottomActionBar() {
        LinearLayout botBar = new LinearLayout(mActivity);
        botBar.setOrientation(LinearLayout.HORIZONTAL);
        botBar.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams botLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(32)
        );
        botLp.topMargin = dp(4);
        botBar.setLayoutParams(botLp);

        mBtnNumToggle = makeBtn("123", 0xFF222B3E, Color.WHITE, 6, 4, 6);
        LinearLayout.LayoutParams numLp = new LinearLayout.LayoutParams(dp(56), ViewGroup.LayoutParams.MATCH_PARENT);
        numLp.rightMargin = dp(5);
        botBar.addView(mBtnNumToggle, numLp);

        mBtnSendSpace = makeBtn("SEND", 0xFF222B3E, Color.WHITE, 12, 4, 6);
        LinearLayout.LayoutParams sendLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
        sendLp.rightMargin = dp(5);
        botBar.addView(mBtnSendSpace, sendLp);

        mBtnBackspace = makeBtn("\u232B", 0xFF222B3E, Color.WHITE, 10, 4, 6);
        LinearLayout.LayoutParams bkLp = new LinearLayout.LayoutParams(dp(50), ViewGroup.LayoutParams.MATCH_PARENT);
        bkLp.rightMargin = dp(5);
        botBar.addView(mBtnBackspace, bkLp);

        mBtnEnter = makeBtn("\u21B5", 0xFF16A34A, Color.WHITE, 10, 4, 6);
        LinearLayout.LayoutParams entLp = new LinearLayout.LayoutParams(dp(54), ViewGroup.LayoutParams.MATCH_PARENT);
        botBar.addView(mBtnEnter, entLp);

        mBottomDock.addView(botBar);
    }

    // --------------------------------------------------------------------------
    // Event Wiring & Workspace Switching
    // --------------------------------------------------------------------------

    private void wireAllListeners() {
        mCollapsedKeysBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                setPanelExpanded(true);
            }
        });
        mBtnShiftUp.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                toggleDockHeight();
            }
        });
        mBtnMinimize.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                setPanelExpanded(false);
            }
        });
        mBtnModeCmdTxt.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                mTxtMode = !mTxtMode;
                refreshModeVisuals();
            }
        });
        mBtnClipTab.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (mWorkspaceMode == WORKSPACE_CLIP) {
                    switchWorkspace(WORKSPACE_INK);
                } else {
                    loadFromSystemClipboard(false);
                    switchWorkspace(WORKSPACE_CLIP);
                }
            }
        });
        mBtnStepsTab.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (mWorkspaceMode == WORKSPACE_STEPS) {
                    switchWorkspace(WORKSPACE_INK);
                } else {
                    switchWorkspace(WORKSPACE_STEPS);
                    refreshStepsList();
                }
            }
        });
        mBtnMic.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (mVoiceController != null) {
                    mVoiceController.toggleListening();
                }
            }
        });
        mBtnNumToggle.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (mWorkspaceMode == WORKSPACE_NUMPAD) {
                    switchWorkspace(WORKSPACE_INK);
                } else {
                    switchWorkspace(WORKSPACE_NUMPAD);
                }
            }
        });
        mBtnSendSpace.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (mTxtMode) {
                    BFKeyInjector.sendText(" ");
                } else {
                    commitCurrentBufferOrTopCandidate();
                }
            }
        });
        mBtnBackspace.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (mTypedBuffer.length() > 0) {
                    mTypedBuffer.deleteCharAt(mTypedBuffer.length() - 1);
                    updateInkHintAndCandidates();
                } else {
                    BFKeyInjector.sendBackspace(1);
                }
            }
        });
        mBtnEnter.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (mWorkspaceMode == WORKSPACE_CLIP) {
                    runFirstOrAllClipLines(true);
                } else if (mTypedBuffer.length() > 0) {
                    commitCurrentBufferOrTopCandidate();
                } else {
                    BFKeyInjector.sendKey(KeyEvent.KEYCODE_ENTER);
                }
            }
        });
    }

    private void toggleDockHeight() {
        mDockTall = !mDockTall;
        int screenH = mActivity.getResources().getDisplayMetrics().heightPixels;
        int h = mDockTall
            ? Math.max(dp(230), Math.min(dp(310), Math.round(screenH * 0.60f)))
            : Math.max(dp(178), Math.min(dp(230), Math.round(screenH * 0.44f)));
        ViewGroup.LayoutParams lp = mBottomDock.getLayoutParams();
        if (lp != null) {
            lp.height = h;
            mBottomDock.setLayoutParams(lp);
        }
        mBtnShiftUp.setText(mDockTall ? "\u2193" : "\u2191");
    }

    private void setPanelExpanded(boolean expanded) {
        mPanelExpanded = expanded;
        mCollapsedKeysBtn.setVisibility(expanded ? View.GONE : View.VISIBLE);
        mBottomDock.setVisibility(expanded ? View.VISIBLE : View.GONE);
        if (!expanded) {
            hideSoftKeyboard();
            if (mEnforceFullscreen != null) {
                mEnforceFullscreen.run();
            }
        }
    }

    private void switchWorkspace(int mode) {
        mWorkspaceMode = mode;
        mInkPanel.setVisibility(mode == WORKSPACE_INK ? View.VISIBLE : View.GONE);
        mNumpadPanel.setVisibility(mode == WORKSPACE_NUMPAD ? View.VISIBLE : View.GONE);
        mClipPanel.setVisibility(mode == WORKSPACE_CLIP ? View.VISIBLE : View.GONE);
        mStepsPanel.setVisibility(mode == WORKSPACE_STEPS ? View.VISIBLE : View.GONE);

        mBtnClipTab.setBackground(boxBg(mode == WORKSPACE_CLIP ? 0xFFD97706 : 0xFF222B3E, 0x33475569, 1, 6));
        mBtnStepsTab.setBackground(boxBg(mode == WORKSPACE_STEPS ? 0xFF2563EB : 0xFF222B3E, 0x33475569, 1, 6));
        mBtnNumToggle.setText(mode == WORKSPACE_NUMPAD ? "ABC" : "123");
        mBtnNumToggle.setBackground(boxBg(mode == WORKSPACE_NUMPAD ? 0xFF2563EB : 0xFF222B3E, 0x33475569, 1, 6));
    }

    private void refreshModeVisuals() {
        if (mTxtMode) {
            mBtnModeCmdTxt.setText("TXT");
            mBtnModeCmdTxt.setBackground(boxBg(0xFF2563EB, 0x33475569, 1, 6));
            mBtnSendSpace.setText("SPACE");
            if (mClipHeaderLabel != null) {
                mClipHeaderLabel.setText("Clipboard (TXT Mode) \u2014 Tap or press \u21B5 to Type");
            }
        } else {
            mBtnModeCmdTxt.setText("CMD");
            mBtnModeCmdTxt.setBackground(boxBg(0xFF16A34A, 0x33475569, 1, 6));
            mBtnSendSpace.setText("SEND");
            if (mClipHeaderLabel != null) {
                mClipHeaderLabel.setText("Clipboard (CMD Mode) \u2014 Tap or press \u21B5 to Run");
            }
        }
        updateInkHintAndCandidates();
    }

    private void updateInkHintAndCandidates() {
        if (mInkHintLabel == null) {
            return;
        }
        if (mTypedBuffer.length() > 0) {
            mInkHintLabel.setText(mTypedBuffer.toString());
            mInkHintLabel.setTextColor(0xFF38BDF8);
            mInkHintLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f);
        } else {
            mInkHintLabel.setText(
                mTxtMode
                    ? "TXT \u2014 Write text to type into Blender"
                    : "CMD \u2014 Any Blender shortcut (G, R, S, Ctrl+Tab, SX5, F3)"
            );
            mInkHintLabel.setTextColor(0x9994A3B8);
            mInkHintLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        }
        populateDefaultCandidates();
    }

    private void commitCurrentBufferOrTopCandidate() {
        String text = mTypedBuffer.toString().trim();
        if (text.isEmpty() && !mCurrentCandidates.isEmpty()) {
            text = mCurrentCandidates.get(0);
        }
        if (text.isEmpty()) {
            return;
        }
        mTypedBuffer.setLength(0);
        mCurrentCandidates.clear();
        if (mInkCanvas != null) {
            mInkCanvas.clear();
        }
        updateInkHintAndCandidates();

        if (mTxtMode) {
            BFKeyInjector.sendText(text);
            setLiveStatus("\u2192 Typed: " + text, true);
            return;
        }

        // In CMD mode: shortcut/transform sequence -> verified BFKeyInjector/Bridge; natural command -> Bridge + SQLite
        if (isLocalShortcutSequence(text)) {
            dispatchLocalShortcutSequence(text, mCtrlHeld, mShiftHeld, mAltHeld);
            clearStickyModifiers();
            setLiveStatus("\u2192 " + text, true);
        } else {
            String fixed = BFBlenderBridge.fixCommandTypos(text);
            long sid = mStepStore.insertStep("cmd", "", fixed, "QUEUED");
            BFBlenderBridge.sendNaturalCommand(fixed, sid);
            setLiveStatus("\u2192 " + fixed, true);
        }
    }

    private boolean isLocalShortcutSequence(String raw) {
        if (raw == null) {
            return false;
        }
        String up = raw.trim().toUpperCase(Locale.US);
        if (up.isEmpty() || up.contains(" ")) {
            return false;
        }
        if ("TAB".equals(up) || "ESC".equals(up) || "ENTER".equals(up) || "DEL".equals(up)) {
            return true;
        }
        if (up.matches("^[A-Z]$")) {
            return true;
        }
        if (up.matches("^F([1-9]|1[0-2])$")) {
            return true;
        }
        if (up.matches("^NUM([0-9]|\\.)$")) {
            return true;
        }
        if (up.matches("^[GRS][XYZ]?(-?\\d+(\\.\\d+)?)?$")) {
            return true;
        }
        if (up.matches("^(CTRL|SHIFT|ALT)(\\+(CTRL|SHIFT|ALT))*\\+([A-Z0-9]|TAB|ESC|F([1-9]|1[0-2]))$")) {
            return true;
        }
        return false;
    }

    private void dispatchLocalShortcutSequence(String raw, boolean ctrl, boolean shift, boolean alt) {
        String up = raw.trim().toUpperCase(Locale.US);
        boolean c = ctrl;
        boolean s = shift;
        boolean a = alt;

        // Modifier combo e.g. CTRL+TAB, CTRL+B, SHIFT+A
        if (up.contains("+")) {
            String[] parts = up.split("\\+");
            String key = parts[parts.length - 1];
            for (int i = 0; i < parts.length - 1; i++) {
                if ("CTRL".equals(parts[i])) {
                    c = true;
                } else if ("SHIFT".equals(parts[i])) {
                    s = true;
                } else if ("ALT".equals(parts[i])) {
                    a = true;
                }
            }
            if ("TAB".equals(key)) {
                BFKeyInjector.executeShortcut("TAB", c, s, a);
            } else if ("ESC".equals(key)) {
                BFKeyInjector.sendKey(KeyEvent.KEYCODE_ESCAPE);
            } else {
                BFKeyInjector.executeShortcut(key, c, s, a);
            }
            return;
        }

        if ("TAB".equals(up)) {
            if (c || s || a) {
                BFKeyInjector.executeShortcut("TAB", c, s, a);
            } else {
                BFKeyInjector.sendKey(KeyEvent.KEYCODE_TAB);
            }
            return;
        }
        if ("ESC".equals(up)) {
            BFKeyInjector.sendKey(KeyEvent.KEYCODE_ESCAPE);
            return;
        }
        if ("ENTER".equals(up)) {
            BFKeyInjector.sendKey(KeyEvent.KEYCODE_ENTER);
            return;
        }
        if ("DEL".equals(up)) {
            BFKeyInjector.sendKey(KeyEvent.KEYCODE_FORWARD_DEL);
            return;
        }
        if (up.startsWith("NUM")) {
            BFKeyInjector.executeNumpad(up.substring(3), c, s, a, 1);
            return;
        }
        // Transform with numeric value e.g. SX5, GZ-2.5, R45 -> direct native bridge transform
        if (up.matches("^[GRS][XYZ]?-?\\d+(\\.\\d+)?$")) {
            String op = up.substring(0, 1);
            int idx = 1;
            String axis = "";
            if (idx < up.length() && (up.charAt(idx) == 'X' || up.charAt(idx) == 'Y' || up.charAt(idx) == 'Z')) {
                axis = up.substring(idx, idx + 1);
                idx++;
            }
            try {
                double val = Double.parseDouble(up.substring(idx));
                BFBlenderBridge.sendTransform(op, axis, val);
                return;
            } catch (Exception ignored) {
            }
        }
        // 2-letter transform+axis e.g. GX, RY, SZ
        if (up.matches("^[GRS][XYZ]$") && !c && !s && !a) {
            BFKeyInjector.executeShortcut(up.substring(0, 1), false, false, false);
            BFKeyInjector.executeShortcut(up.substring(1, 2), false, false, false);
            return;
        }
        BFKeyInjector.executeShortcut(up, c, s, a);
    }

    private void handleNumpadKey(String tok) {
        if (tok.length() == 1 && "0123456789.-".contains(tok)) {
            mTypedBuffer.append(tok);
            updateInkHintAndCandidates();
            return;
        }
        if ("UNDO".equals(tok)) {
            BFBlenderBridge.sendSimple("undo");
            setLiveStatus("\u2192 Undo", true);
        } else if ("REDO".equals(tok)) {
            BFBlenderBridge.sendSimple("redo");
            setLiveStatus("\u2192 Redo", true);
        } else if ("CTRL+B".equals(tok)) {
            BFKeyInjector.executeShortcut("B", true, false, false);
            setLiveStatus("\u2192 Ctrl+B", true);
        } else if ("CTRL+R".equals(tok)) {
            BFKeyInjector.executeShortcut("R", true, false, false);
            setLiveStatus("\u2192 Ctrl+R", true);
        } else if ("SHIFT+D".equals(tok)) {
            BFKeyInjector.executeShortcut("D", false, true, false);
            setLiveStatus("\u2192 Shift+D", true);
        } else if (tok.startsWith("NUM")) {
            BFKeyInjector.executeNumpad(tok.substring(3), mCtrlHeld, mShiftHeld, mAltHeld, 1);
            clearStickyModifiers();
            setLiveStatus("\u2192 " + tok, true);
        } else {
            BFKeyInjector.executeShortcut(tok, mCtrlHeld, mShiftHeld, mAltHeld);
            clearStickyModifiers();
            setLiveStatus("\u2192 " + tok, true);
        }
    }

    private void clearStickyModifiers() {
        mCtrlHeld = false;
        mShiftHeld = false;
        mAltHeld = false;
        mModCtrl.setBackground(boxBg(0xFF222B3E, 0x33475569, 1, 6));
        mModShift.setBackground(boxBg(0xFF222B3E, 0x33475569, 1, 6));
        mModAlt.setBackground(boxBg(0xFF222B3E, 0x33475569, 1, 6));
    }

    // --------------------------------------------------------------------------
    // CLIP & Fast Batch Execution
    // --------------------------------------------------------------------------

    private void loadFromSystemClipboard(boolean forceOverwrite) {
        try {
            ClipboardManager cm = (ClipboardManager) mActivity.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null && cm.hasPrimaryClip()) {
                ClipData cd = cm.getPrimaryClip();
                if (cd != null && cd.getItemCount() > 0 && cd.getItemAt(0).getText() != null) {
                    String clipTxt = cd.getItemAt(0).getText().toString();
                    if (forceOverwrite || mClipEditor.getText().toString().trim().isEmpty()) {
                        mClipEditor.setText(clipTxt);
                        updateRunAllButtonCount();
                        setLiveStatus("\u2192 Clipboard loaded", true);
                    }
                }
            }
        } catch (Exception ignored) {
        }
    }

    private List<String> parseValidCommands(String raw) {
        List<String> cmds = new ArrayList<>();
        if (raw == null || raw.trim().isEmpty()) {
            return cmds;
        }
        String[] lines = raw.split("\\r?\\n");
        for (int i = 0; i < lines.length; i++) {
            String l = lines[i].trim();
            if (!l.isEmpty() && !l.startsWith("#") && !l.startsWith("//")) {
                cmds.add(BFBlenderBridge.fixCommandTypos(l));
            }
        }
        return cmds;
    }

    private void updateRunAllButtonCount() {
        if (mBtnRunAll == null || mClipEditor == null) {
            return;
        }
        List<String> cmds = parseValidCommands(mClipEditor.getText().toString());
        mBtnRunAll.setText("\u25B6 RUN ALL (" + cmds.size() + " commands)");
    }

    private void runFirstOrAllClipLines(boolean runAll) {
        String raw = mClipEditor.getText().toString();
        if (mTxtMode) {
            if (!raw.isEmpty()) {
                BFKeyInjector.sendText(raw);
                setLiveStatus("\u2192 Typed clipboard text", true);
            }
            return;
        }
        List<String> cmds = parseValidCommands(raw);
        if (cmds.isEmpty()) {
            setLiveStatus("\u2192 Clipboard empty", false);
            return;
        }
        if (!runAll && cmds.size() > 1) {
            String first = cmds.get(0);
            long sid = mStepStore.insertStep("clip1", "", first, "QUEUED");
            BFBlenderBridge.sendNaturalCommand(first, sid);
            setLiveStatus("\u2192 " + first, true);
            return;
        }
        String batchId = "clip_" + System.currentTimeMillis();
        List<Long> stepIds = mStepStore.insertBatchSteps(batchId, cmds);
        BFBlenderBridge.sendBatch(batchId, cmds, stepIds);
        setLiveStatus("\u2192 Running " + cmds.size() + " commands...", true);
        hideSoftKeyboard();
    }

    private void refreshSavedScriptsList() {
        if (mSavedScriptsList == null) {
            return;
        }
        mSavedScriptsList.removeAllViews();
        List<BFStepStore.SavedScript> list = mStepStore.getAllScripts("");
        for (int i = 0; i < list.size(); i++) {
            final BFStepStore.SavedScript sc = list.get(i);
            LinearLayout row = new LinearLayout(mActivity);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(6), dp(4), dp(6), dp(4));
            row.setBackground(boxBg(0xFF1E293B, 0x33475569, 1, 5));
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            );
            rlp.topMargin = dp(3);
            row.setLayoutParams(rlp);

            TextView title = new TextView(mActivity);
            title.setText(sc.title + " (" + sc.stepCount + ")");
            title.setTextColor(Color.WHITE);
            title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
            title.setSingleLine(true);
            row.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            TextView btnLoad = makeBtn("LOAD", 0xFF334155, Color.WHITE, 7, 2, 4);
            TextView btnRun = makeBtn("\u25B6 RUN", 0xFF16A34A, Color.WHITE, 8, 2, 4);
            TextView btnDel = makeBtn("\u00D7", 0xFF991B1B, Color.WHITE, 7, 2, 4);
            LinearLayout.LayoutParams l1 = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            l1.leftMargin = dp(4);
            LinearLayout.LayoutParams l2 = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            l2.leftMargin = dp(4);
            LinearLayout.LayoutParams l3 = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            l3.leftMargin = dp(4);

            btnLoad.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    mClipEditor.setText(sc.body);
                    updateRunAllButtonCount();
                    mShowingSavedScripts = false;
                    mSavedScriptsDrawer.setVisibility(View.GONE);
                    mClipEditor.setVisibility(View.VISIBLE);
                }
            });
            btnRun.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    List<String> cmds = parseValidCommands(sc.body);
                    String bid = "script_" + System.currentTimeMillis();
                    List<Long> sids = mStepStore.insertBatchSteps(bid, cmds);
                    BFBlenderBridge.sendBatch(bid, cmds, sids);
                    setLiveStatus("\u2192 Running " + sc.title, true);
                }
            });
            btnDel.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    mStepStore.deleteScript(sc.id);
                    refreshSavedScriptsList();
                }
            });

            row.addView(btnLoad, l1);
            row.addView(btnRun, l2);
            row.addView(btnDel, l3);
            mSavedScriptsList.addView(row);
        }
    }

    // --------------------------------------------------------------------------
    // STEPS Panel (EDIT Glow + Blue Chip ▶ REBUILD)
    // --------------------------------------------------------------------------

    private void startStepEdit(BFStepStore.StepRecord step) {
        if (step == null) {
            return;
        }
        mEditingStep = step;
        String objLbl = (step.objName == null || step.objName.isEmpty()) ? "Scene" : step.objName;
        mEditHeaderLabel.setText("#" + step.stepNum + " " + objLbl);
        mEditCommandInput.setText(step.command);
        mEditCommandInput.setSelection(mEditCommandInput.getText().length());
        mEditBanner.setVisibility(View.VISIBLE);

        if (step.objName != null && !step.objName.trim().isEmpty()) {
            BFBlenderBridge.sendHighlightObject(step.objName);
            setLiveStatus("\u2192 Glowing: " + step.objName, true);
        }
    }

    private void cancelStepEdit() {
        mEditingStep = null;
        if (mEditBanner != null) {
            mEditBanner.setVisibility(View.GONE);
        }
        BFBlenderBridge.sendClearHighlight();
    }

    private void executeBlueChipRebuild() {
        if (mEditingStep == null) {
            return;
        }
        String updated = BFBlenderBridge.fixCommandTypos(mEditCommandInput.getText().toString().trim());
        if (updated.isEmpty()) {
            return;
        }
        mStepStore.updateStepCommand(mEditingStep.id, updated);
        String targetObj = mEditingStep.objName;
        if (targetObj != null && !targetObj.trim().isEmpty()) {
            List<String> recipe = mStepStore.getRecipeForObject(targetObj);
            if (!recipe.isEmpty()) {
                BFBlenderBridge.sendRebuildObject(targetObj, recipe, mEditingStep.id, updated);
                setLiveStatus("\u2192 Rebuilding " + targetObj, true);
            } else {
                BFBlenderBridge.sendNaturalCommand(updated, mEditingStep.id);
                setLiveStatus("\u2192 " + updated, true);
            }
        } else {
            BFBlenderBridge.sendNaturalCommand(updated, mEditingStep.id);
            setLiveStatus("\u2192 " + updated, true);
        }
        mEditingStep = null;
        mEditBanner.setVisibility(View.GONE);
        hideSoftKeyboard();
        refreshStepsList();
    }

    private void refreshStepsList() {
        if (mStepsListContainer == null) {
            return;
        }
        mStepsListContainer.removeAllViews();
        String q = mStepsSearchInput != null ? mStepsSearchInput.getText().toString() : "";
        List<BFStepStore.StepRecord> list = mStepStore.getSteps(q, 200);
        for (int i = 0; i < list.size(); i++) {
            final BFStepStore.StepRecord rec = list.get(i);
            LinearLayout row = new LinearLayout(mActivity);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(5), dp(3), dp(5), dp(3));
            row.setBackground(boxBg(0xFF1E293B, 0x33475569, 1, 5));
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            );
            rlp.bottomMargin = dp(3);
            row.setLayoutParams(rlp);

            TextView tvNum = makeBtn("#" + rec.stepNum, 0xFF0F172A, 0xFF93C5FD, 5, 1, 4);
            String objLbl = (rec.objName == null || rec.objName.isEmpty()) ? "Scene" : rec.objName;
            TextView tvObj = makeBtn(objLbl, 0xFF1E3A5F, 0xFF38BDF8, 5, 1, 4);
            LinearLayout.LayoutParams nLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            nLp.rightMargin = dp(4);
            LinearLayout.LayoutParams oLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            oLp.rightMargin = dp(5);
            row.addView(tvNum, nLp);
            row.addView(tvObj, oLp);

            TextView tvCmd = new TextView(mActivity);
            tvCmd.setText(rec.command);
            tvCmd.setTextColor(0xFFF1F5F9);
            tvCmd.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
            tvCmd.setSingleLine(true);
            row.addView(tvCmd, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            TextView btnEdit = makeBtn("EDIT", 0xFF2563EB, Color.WHITE, 7, 2, 5);
            LinearLayout.LayoutParams eLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            eLp.leftMargin = dp(4);
            btnEdit.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    startStepEdit(rec);
                }
            });
            row.addView(btnEdit, eLp);
            mStepsListContainer.addView(row);
        }
    }

    // --------------------------------------------------------------------------
    // Bridge Status & Ack Polling
    // --------------------------------------------------------------------------

    private void setLiveStatus(String text, boolean ok) {
        if (mLiveStatusText != null && text != null) {
            mLiveStatusText.setText(text);
            mLiveStatusText.setTextColor(ok ? 0xFF4ADE80 : 0xFFF87171);
        }
    }

    private void pollBridgeUpdates() {
        String st = BFBlenderBridge.consumeStatus();
        if (st != null && !st.isEmpty()) {
            String low = st.toLowerCase(Locale.US);
            boolean isErr = low.contains("error") || low.contains("failed") || low.contains("unrecognized");
            setLiveStatus("\u2192 " + st, !isErr);
        }
        List<BFBlenderBridge.StepAck> acks = BFBlenderBridge.consumeStepAcks();
        if (!acks.isEmpty()) {
            for (int i = 0; i < acks.size(); i++) {
                BFBlenderBridge.StepAck a = acks.get(i);
                if (a.stepId > 0) {
                    mStepStore.updateStepResult(a.stepId, a.objName, a.ok ? "OK" : "ERR");
                }
            }
            if (mWorkspaceMode == WORKSPACE_STEPS) {
                refreshStepsList();
            }
        }
    }

    private void hideSoftKeyboard() {
        try {
            InputMethodManager imm = (InputMethodManager) mActivity.getSystemService(Context.INPUT_METHOD_SERVICE);
            View focus = mActivity.getCurrentFocus();
            if (imm != null && focus != null) {
                imm.hideSoftInputFromWindow(focus.getWindowToken(), 0);
            }
        } catch (Exception ignored) {
        }
    }

    // --------------------------------------------------------------------------
    // Custom Digital Ink Drawing View (Gold/Cyan Glow Stroke)
    // --------------------------------------------------------------------------

    private class InkCanvasView extends View {
        private final Paint mStrokePaint;
        private final Path mDisplayPath;
        private Ink.Builder mInkBuilder;
        private Ink.Stroke.Builder mStrokeBuilder;
        private boolean mHasStrokes = false;

        InkCanvasView(Context ctx) {
            super(ctx);
            mStrokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            mStrokePaint.setColor(0xFFFACC15);
            mStrokePaint.setStyle(Paint.Style.STROKE);
            mStrokePaint.setStrokeJoin(Paint.Join.ROUND);
            mStrokePaint.setStrokeCap(Paint.Cap.ROUND);
            mStrokePaint.setStrokeWidth(dp(3));
            mDisplayPath = new Path();
            mInkBuilder = Ink.builder();
        }

        boolean hasStrokes() {
            return mHasStrokes;
        }

        Ink buildInk() {
            return mInkBuilder.build();
        }

        void clear() {
            mDisplayPath.reset();
            mInkBuilder = Ink.builder();
            mStrokeBuilder = null;
            mHasStrokes = false;
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            canvas.drawPath(mDisplayPath, mStrokePaint);
        }

        @Override
        public boolean onTouchEvent(MotionEvent event) {
            float x = event.getX();
            float y = event.getY();
            long t = System.currentTimeMillis();
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                mHandler.removeCallbacks(mRecognizeRunnable);
                mDisplayPath.moveTo(x, y);
                mStrokeBuilder = Ink.Stroke.builder();
                mStrokeBuilder.addPoint(Ink.Point.create(x, y, t));
                mHasStrokes = true;
                invalidate();
                return true;
            } else if (action == MotionEvent.ACTION_MOVE) {
                mDisplayPath.lineTo(x, y);
                if (mStrokeBuilder != null) {
                    mStrokeBuilder.addPoint(Ink.Point.create(x, y, t));
                }
                invalidate();
                return true;
            } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                if (mStrokeBuilder != null) {
                    mStrokeBuilder.addPoint(Ink.Point.create(x, y, t));
                    mInkBuilder.addStroke(mStrokeBuilder.build());
                    mStrokeBuilder = null;
                }
                invalidate();
                mHandler.postDelayed(mRecognizeRunnable, 420L);
                return true;
            }
            return super.onTouchEvent(event);
        }
    }

    // --------------------------------------------------------------------------
    // SDLActivity.BFTextInputHook & Activity Lifecycle (V17 Compatible)
    // --------------------------------------------------------------------------

    @Override
    public boolean onShowTextInput() {
        mTextInputHookActive = true;
        return false;
    }

    @Override
    public void onHideTextInput() {
        mTextInputHookActive = false;
    }

    public void onRequestPermissionsResult(int requestCode, int[] grantResults) {
        boolean granted = grantResults != null && grantResults.length > 0 && grantResults[0] == 0;
        if (mVoiceController != null) {
            mVoiceController.onPermissionResult(requestCode, granted);
        }
    }

    public boolean onActivityResult(int requestCode, int resultCode, Intent data) {
        if (mVoiceController != null) {
            mVoiceController.onActivityResult(requestCode, resultCode, data);
            return true;
        }
        return false;
    }

    public void destroy() {
        mDestroyed = true;
        mHandler.removeCallbacks(mPollRunnable);
        mHandler.removeCallbacks(mRecognizeRunnable);
        BFBlenderBridge.sendClearHighlight();
        if (mVoiceController != null) {
            mVoiceController.destroy();
            mVoiceController = null;
        }
        if (mOverlayRoot != null && mRootLayout != null) {
            mRootLayout.removeView(mOverlayRoot);
        }
    }

    // --------------------------------------------------------------------------
    // BFVoiceController.Listener (V17 Compatible)
    // --------------------------------------------------------------------------

    @Override
    public void onVoiceStateChanged(final boolean active, final String statusText, final int statusKind) {
        mHandler.post(new Runnable() {
            @Override
            public void run() {
                if (mBtnMic != null) {
                    mBtnMic.setBackground(boxBg(active ? 0xFFDC2626 : 0xFF1E3A5F, 0x33475569, 1, 6));
                }
                if (statusText != null && !statusText.isEmpty()) {
                    setLiveStatus("\u2192 " + statusText, statusKind >= 0);
                }
            }
        });
    }

    @Override
    public void onToggleKeyboardRequested(final boolean open) {
        mHandler.post(new Runnable() {
            @Override
            public void run() {
                setPanelExpanded(open);
            }
        });
    }

    @Override
    public boolean isTextDictationMode() {
        return mTxtMode || mTextInputHookActive;
    }

    @Override
    public void onDictatedText(final String text) {
        if (text == null || text.trim().isEmpty()) {
            return;
        }
        mHandler.post(new Runnable() {
            @Override
            public void run() {
                String fixed = BFBlenderBridge.fixCommandTypos(text);
                if (isTextDictationMode()) {
                    BFKeyInjector.sendText(fixed);
                    setLiveStatus("\u2192 Typed: " + fixed, true);
                    return;
                }
                long sid = mStepStore.insertStep("voice", "", fixed, "QUEUED");
                BFBlenderBridge.sendNaturalCommand(fixed, sid);
                setLiveStatus("\u2192 " + fixed, true);
                if (mWorkspaceMode == WORKSPACE_STEPS) {
                    refreshStepsList();
                }
            }
        });
    }
}
