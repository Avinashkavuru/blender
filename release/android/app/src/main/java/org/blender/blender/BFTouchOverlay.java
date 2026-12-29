package org.blender.blender;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import org.libsdl.app.SDLActivity;

import java.util.Locale;

/**
 * BFTouchOverlay — V18 Studio HUD Overlay for Blender 5.3.0 Android.
 * Features:
 *   - Compact Floating HUD Pill (KEYS | CLIP | STEPS | SCRIPTS | MIC | Status Dot)
 *   - Fast Batch Queue RUN ALL from CLIP & SCRIPTS (1-shot native write, zero ANR)
 *   - STEPS panel next to CLIP with live search, step #, object badge, command text,
 *     EDIT button (auto-selects & glows exact object in Blender), and Blue Chip REBUILD
 *   - SQLite Saved Scripts tab (load / run / save / delete)
 *   - Full V17 compatibility with SDLActivity.BFTextInputHook & BFVoiceController.Listener
 */
public class BFTouchOverlay implements SDLActivity.BFTextInputHook, BFVoiceController.Listener {

    private static final int PANEL_NONE = 0;
    private static final int PANEL_KEYS = 1;
    private static final int PANEL_CLIP = 2;
    private static final int PANEL_STEPS = 3;
    private static final int PANEL_SCRIPTS = 4;

    private static final int STATUS_READY = 0;
    private static final int STATUS_LISTENING = 1;
    private static final int STATUS_BATCH = 2;
    private static final int STATUS_EDIT = 3;
    private static final int STATUS_ERROR = 4;

    private final Activity mActivity;
    private final ViewGroup mRootLayout;
    private final Runnable mEnforceFullscreen;
    private final Handler mHandler;
    private final BFStepStore mStepStore;

    private BFVoiceController mVoiceController;
    private FrameLayout mOverlayRoot;
    private LinearLayout mHudBar;
    private TextView mBtnKeys;
    private TextView mBtnClip;
    private TextView mBtnSteps;
    private TextView mBtnScripts;
    private TextView mBtnMic;
    private View mStatusDot;
    private TextView mStatusLabel;

    private LinearLayout mDrawerContainer;
    private LinearLayout mKeysPanel;
    private LinearLayout mClipPanel;
    private LinearLayout mStepsPanel;
    private LinearLayout mScriptsPanel;

    private EditText mClipInput;
    private EditText mScriptTitleInput;
    private EditText mStepsSearchInput;
    private LinearLayout mStepsListContainer;
    private LinearLayout mEditBanner;
    private TextView mEditHeaderLabel;
    private EditText mEditCommandInput;

    private EditText mScriptsSearchInput;
    private LinearLayout mScriptsListContainer;

    private BFStepStore.StepRecord mEditingStep;
    private int mActivePanel = PANEL_NONE;
    private boolean mCtrlHeld = false;
    private boolean mShiftHeld = false;
    private boolean mAltHeld = false;
    private boolean mTextInputMode = false;
    private boolean mDestroyed = false;

    private TextView mModCtrlBtn;
    private TextView mModShiftBtn;
    private TextView mModAltBtn;

    private final Runnable mPollRunnable;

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
                mHandler.postDelayed(this, 250L);
            }
        };

        this.mVoiceController = new BFVoiceController(activity, this);
        buildOverlayUi();
        mHandler.postDelayed(mPollRunnable, 300L);
    }

    // --------------------------------------------------------------------------
    // UI Construction Helpers
    // --------------------------------------------------------------------------

    private int dp(int v) {
        return Math.round(TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP, v, mActivity.getResources().getDisplayMetrics()
        ));
    }

    private GradientDrawable pillBg(int fillColor, int strokeColor, int radiusDp) {
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(fillColor);
        gd.setCornerRadius(dp(radiusDp));
        if (strokeColor != 0) {
            gd.setStroke(dp(1), strokeColor);
        }
        return gd;
    }

    private TextView makeChip(String text, int bgColor, int textColor, int padH, int padV) {
        TextView tv = new TextView(mActivity);
        tv.setText(text);
        tv.setTextColor(textColor);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(dp(padH), dp(padV), dp(padH), dp(padV));
        tv.setBackground(pillBg(bgColor, 0x33FFFFFF, 14));
        return tv;
    }

    private void buildOverlayUi() {
        mOverlayRoot = new FrameLayout(mActivity);
        FrameLayout.LayoutParams rootLp = new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        );
        mOverlayRoot.setLayoutParams(rootLp);

        // Top Floating HUD Pill Bar
        mHudBar = new LinearLayout(mActivity);
        mHudBar.setOrientation(LinearLayout.HORIZONTAL);
        mHudBar.setGravity(Gravity.CENTER_VERTICAL);
        mHudBar.setPadding(dp(8), dp(4), dp(8), dp(4));
        mHudBar.setBackground(pillBg(0xD8151A22, 0x4458A6FF, 20));

        mBtnKeys = makeChip("KEYS", 0xFF232B38, Color.WHITE, 10, 5);
        mBtnClip = makeChip("CLIP", 0xFF232B38, Color.WHITE, 10, 5);
        mBtnSteps = makeChip("STEPS", 0xFF232B38, Color.WHITE, 10, 5);
        mBtnScripts = makeChip("SCRIPTS", 0xFF232B38, Color.WHITE, 10, 5);
        mBtnMic = makeChip("MIC", 0xFF263829, 0xFF8FFFA0, 10, 5);

        mStatusDot = new View(mActivity);
        LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams(dp(9), dp(9));
        dotLp.setMargins(dp(8), 0, dp(5), 0);
        mStatusDot.setLayoutParams(dotLp);
        mStatusDot.setBackground(pillBg(0xFF2ECC71, 0, 5));

        mStatusLabel = new TextView(mActivity);
        mStatusLabel.setText("V18 Ready");
        mStatusLabel.setTextColor(0xFFE6EDF3);
        mStatusLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        mStatusLabel.setSingleLine(true);
        mStatusLabel.setMaxWidth(dp(220));

        addHudChild(mBtnKeys, 3);
        addHudChild(mBtnClip, 3);
        addHudChild(mBtnSteps, 3);
        addHudChild(mBtnScripts, 3);
        addHudChild(mBtnMic, 4);
        mHudBar.addView(mStatusDot);
        mHudBar.addView(mStatusLabel);

        FrameLayout.LayoutParams hudLp = new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        );
        hudLp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
        hudLp.topMargin = dp(6);
        mOverlayRoot.addView(mHudBar, hudLp);

        // Docked Drawer Panel below HUD Pill
        mDrawerContainer = new LinearLayout(mActivity);
        mDrawerContainer.setOrientation(LinearLayout.VERTICAL);
        mDrawerContainer.setPadding(dp(10), dp(8), dp(10), dp(10));
        mDrawerContainer.setBackground(pillBg(0xEB11161E, 0x554DA3FF, 16));
        mDrawerContainer.setVisibility(View.GONE);

        FrameLayout.LayoutParams drawerLp = new FrameLayout.LayoutParams(
            dp(540),
            dp(290)
        );
        drawerLp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
        drawerLp.topMargin = dp(48);
        mOverlayRoot.addView(mDrawerContainer, drawerLp);

        buildKeysPanel();
        buildClipPanel();
        buildStepsPanel();
        buildScriptsPanel();

        mDrawerContainer.addView(mKeysPanel);
        mDrawerContainer.addView(mClipPanel);
        mDrawerContainer.addView(mStepsPanel);
        mDrawerContainer.addView(mScriptsPanel);

        wireHudListeners();
        mRootLayout.addView(mOverlayRoot);
    }

    private void addHudChild(View v, int rightMarginDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        );
        lp.rightMargin = dp(rightMarginDp);
        mHudBar.addView(v, lp);
    }

    private void wireHudListeners() {
        mBtnKeys.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                togglePanel(PANEL_KEYS);
            }
        });
        mBtnClip.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                togglePanel(PANEL_CLIP);
            }
        });
        mBtnSteps.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                togglePanel(PANEL_STEPS);
            }
        });
        mBtnScripts.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                togglePanel(PANEL_SCRIPTS);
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
    }

    private void togglePanel(int panel) {
        if (mActivePanel == panel) {
            mActivePanel = PANEL_NONE;
            mDrawerContainer.setVisibility(View.GONE);
            hideSoftKeyboard();
            if (mEnforceFullscreen != null) {
                mEnforceFullscreen.run();
            }
        } else {
            mActivePanel = panel;
            mDrawerContainer.setVisibility(View.VISIBLE);
            mKeysPanel.setVisibility(panel == PANEL_KEYS ? View.VISIBLE : View.GONE);
            mClipPanel.setVisibility(panel == PANEL_CLIP ? View.VISIBLE : View.GONE);
            mStepsPanel.setVisibility(panel == PANEL_STEPS ? View.VISIBLE : View.GONE);
            mScriptsPanel.setVisibility(panel == PANEL_SCRIPTS ? View.VISIBLE : View.GONE);
            if (panel == PANEL_STEPS) {
                refreshStepsList();
            } else if (panel == PANEL_SCRIPTS) {
                refreshScriptsList();
            }
        }
        updateHudHighlights();
    }

    private void updateHudHighlights() {
        int idle = 0xFF232B38;
        int active = 0xFF1E88E5;
        mBtnKeys.setBackground(pillBg(mActivePanel == PANEL_KEYS ? active : idle, 0x33FFFFFF, 14));
        mBtnClip.setBackground(pillBg(mActivePanel == PANEL_CLIP ? active : idle, 0x33FFFFFF, 14));
        mBtnSteps.setBackground(pillBg(mActivePanel == PANEL_STEPS ? active : idle, 0x33FFFFFF, 14));
        mBtnScripts.setBackground(pillBg(mActivePanel == PANEL_SCRIPTS ? active : idle, 0x33FFFFFF, 14));
    }

    private void setHudStatus(String msg, int kind) {
        if (mStatusLabel != null && msg != null) {
            mStatusLabel.setText(msg);
        }
        if (mStatusDot != null) {
            int color = 0xFF2ECC71;
            if (kind == STATUS_LISTENING) {
                color = 0xFFFF5252;
            } else if (kind == STATUS_BATCH) {
                color = 0xFFFFB300;
            } else if (kind == STATUS_EDIT) {
                color = 0xFF29B6F6;
            } else if (kind == STATUS_ERROR) {
                color = 0xFFE53935;
            }
            mStatusDot.setBackground(pillBg(color, 0, 5));
        }
    }

    // --------------------------------------------------------------------------
    // PANEL 1: KEYS (Blender Shortcuts & Modifiers)
    // --------------------------------------------------------------------------

    private void buildKeysPanel() {
        mKeysPanel = new LinearLayout(mActivity);
        mKeysPanel.setOrientation(LinearLayout.VERTICAL);
        mKeysPanel.setLayoutParams(new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ));

        LinearLayout modRow = new LinearLayout(mActivity);
        modRow.setOrientation(LinearLayout.HORIZONTAL);
        mModCtrlBtn = makeChip("CTRL", 0xFF2B3442, Color.WHITE, 12, 6);
        mModShiftBtn = makeChip("SHIFT", 0xFF2B3442, Color.WHITE, 12, 6);
        mModAltBtn = makeChip("ALT", 0xFF2B3442, Color.WHITE, 12, 6);
        TextView btnUndo = makeChip("UNDO", 0xFF3A2D1E, 0xFFFFD180, 12, 6);
        TextView btnRedo = makeChip("REDO", 0xFF3A2D1E, 0xFFFFD180, 12, 6);
        TextView btnEsc = makeChip("ESC", 0xFF422226, 0xFFFF8A80, 12, 6);
        TextView btnEnter = makeChip("ENTER", 0xFF1B4332, 0xFF8FFFA0, 12, 6);

        mModCtrlBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                mCtrlHeld = !mCtrlHeld;
                mModCtrlBtn.setBackground(pillBg(mCtrlHeld ? 0xFF1E88E5 : 0xFF2B3442, 0x33FFFFFF, 14));
            }
        });
        mModShiftBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                mShiftHeld = !mShiftHeld;
                mModShiftBtn.setBackground(pillBg(mShiftHeld ? 0xFF1E88E5 : 0xFF2B3442, 0x33FFFFFF, 14));
            }
        });
        mModAltBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                mAltHeld = !mAltHeld;
                mModAltBtn.setBackground(pillBg(mAltHeld ? 0xFF1E88E5 : 0xFF2B3442, 0x33FFFFFF, 14));
            }
        });
        btnUndo.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                BFBlenderBridge.sendSimple("undo");
                setHudStatus("Undo", STATUS_READY);
            }
        });
        btnRedo.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                BFBlenderBridge.sendSimple("redo");
                setHudStatus("Redo", STATUS_READY);
            }
        });
        btnEsc.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                BFKeyInjector.sendKey(KeyEvent.KEYCODE_ESCAPE);
            }
        });
        btnEnter.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                BFKeyInjector.sendKey(KeyEvent.KEYCODE_ENTER);
            }
        });

        addRowItems(modRow, new View[]{mModCtrlBtn, mModShiftBtn, mModAltBtn, btnUndo, btnRedo, btnEsc, btnEnter});
        mKeysPanel.addView(modRow);

        String[][] rows = new String[][]{
            {"G", "R", "S", "E", "I", "X", "A", "TAB"},
            {"CTRL+B", "CTRL+R", "SHIFT+D", "SHIFT+A", "M", "F", "K", "Z"},
            {"NUM1", "NUM3", "NUM7", "NUM0", "NUM5", "NUM.", "DEL", "BKSP"}
        };
        for (int r = 0; r < rows.length; r++) {
            LinearLayout row = new LinearLayout(mActivity);
            row.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            );
            rlp.topMargin = dp(8);
            row.setLayoutParams(rlp);
            for (int c = 0; c < rows[r].length; c++) {
                final String label = rows[r][c];
                TextView btn = makeChip(label, 0xFF1D2633, Color.WHITE, 8, 9);
                LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                blp.rightMargin = dp(4);
                btn.setLayoutParams(blp);
                btn.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        dispatchKeyLabel(label);
                    }
                });
                row.addView(btn);
            }
            mKeysPanel.addView(row);
        }
    }

    private void addRowItems(LinearLayout row, View[] views) {
        for (int i = 0; i < views.length; i++) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            );
            lp.rightMargin = dp(5);
            row.addView(views[i], lp);
        }
    }

    private void dispatchKeyLabel(String label) {
        boolean ctrl = mCtrlHeld;
        boolean shift = mShiftHeld;
        boolean alt = mAltHeld;
        if ("CTRL+B".equals(label)) {
            BFKeyInjector.executeShortcut("B", true, false, false);
        } else if ("CTRL+R".equals(label)) {
            BFKeyInjector.executeShortcut("R", true, false, false);
        } else if ("SHIFT+D".equals(label)) {
            BFKeyInjector.executeShortcut("D", false, true, false);
        } else if ("SHIFT+A".equals(label)) {
            BFKeyInjector.executeShortcut("A", false, true, false);
        } else if ("TAB".equals(label)) {
            BFKeyInjector.sendKey(KeyEvent.KEYCODE_TAB);
        } else if ("DEL".equals(label)) {
            BFKeyInjector.sendKey(KeyEvent.KEYCODE_FORWARD_DEL);
        } else if ("BKSP".equals(label)) {
            BFKeyInjector.sendBackspace(1);
        } else if (label.startsWith("NUM")) {
            String code = label.substring(3);
            BFKeyInjector.executeNumpad(code, ctrl, shift, alt, 1);
        } else {
            BFKeyInjector.executeShortcut(label, ctrl, shift, alt);
        }
        mCtrlHeld = false;
        mShiftHeld = false;
        mAltHeld = false;
        mModCtrlBtn.setBackground(pillBg(0xFF2B3442, 0x33FFFFFF, 14));
        mModShiftBtn.setBackground(pillBg(0xFF2B3442, 0x33FFFFFF, 14));
        mModAltBtn.setBackground(pillBg(0xFF2B3442, 0x33FFFFFF, 14));
        setHudStatus("Key: " + label, STATUS_READY);
    }

    // --------------------------------------------------------------------------
    // PANEL 2: CLIP (Clipboard Paste + Fast Batch RUN ALL + Save to SQLite)
    // --------------------------------------------------------------------------

    private void buildClipPanel() {
        mClipPanel = new LinearLayout(mActivity);
        mClipPanel.setOrientation(LinearLayout.VERTICAL);
        mClipPanel.setLayoutParams(new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ));

        LinearLayout topBar = new LinearLayout(mActivity);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);

        TextView btnPaste = makeChip("PASTE", 0xFF263245, Color.WHITE, 10, 6);
        TextView btnRunAll = makeChip("\u25B6 RUN ALL", 0xFF1E88E5, Color.WHITE, 12, 6);
        TextView btnSave = makeChip("SAVE SCRIPT", 0xFF1F4E3D, 0xFFA7FFEB, 10, 6);
        TextView btnClear = makeChip("CLEAR", 0xFF422226, 0xFFFF8A80, 10, 6);

        mScriptTitleInput = new EditText(mActivity);
        mScriptTitleInput.setHint("Script title...");
        mScriptTitleInput.setHintTextColor(0x88CCCCCC);
        mScriptTitleInput.setTextColor(Color.WHITE);
        mScriptTitleInput.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        mScriptTitleInput.setSingleLine(true);
        mScriptTitleInput.setPadding(dp(8), dp(4), dp(8), dp(4));
        mScriptTitleInput.setBackground(pillBg(0xFF1B2330, 0x44FFFFFF, 10));
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tlp.rightMargin = dp(5);
        mScriptTitleInput.setLayoutParams(tlp);

        addRowItems(topBar, new View[]{btnPaste, btnRunAll, btnSave, btnClear});
        topBar.addView(mScriptTitleInput, 0);
        mClipPanel.addView(topBar);

        mClipInput = new EditText(mActivity);
        mClipInput.setHint("Paste multi-step Blender commands (1 per line)...\nExample:\nAdd arch width 3 height 3.5\nMaterial stone\nGolden hour");
        mClipInput.setHintTextColor(0x77B0BEC5);
        mClipInput.setTextColor(0xFFE6EDF3);
        mClipInput.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        mClipInput.setTypeface(Typeface.MONOSPACE);
        mClipInput.setGravity(Gravity.TOP | Gravity.START);
        mClipInput.setPadding(dp(10), dp(8), dp(10), dp(8));
        mClipInput.setBackground(pillBg(0xFF0D1117, 0x3358A6FF, 10));
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        );
        clp.topMargin = dp(8);
        mClipPanel.addView(mClipInput, clp);

        btnPaste.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                ClipboardManager cm = (ClipboardManager) mActivity.getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm != null && cm.hasPrimaryClip()) {
                    ClipData cd = cm.getPrimaryClip();
                    if (cd != null && cd.getItemCount() > 0 && cd.getItemAt(0).getText() != null) {
                        mClipInput.setText(cd.getItemAt(0).getText().toString());
                        setHudStatus("Pasted from clipboard", STATUS_READY);
                    }
                }
            }
        });
        btnRunAll.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                String body = mClipInput.getText().toString();
                runBatchScript(body, "clip");
            }
        });
        btnSave.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                String body = mClipInput.getText().toString().trim();
                if (body.isEmpty()) {
                    setHudStatus("Nothing to save", STATUS_ERROR);
                    return;
                }
                String title = mScriptTitleInput.getText().toString().trim();
                mStepStore.saveScript(title, body);
                mScriptTitleInput.setText("");
                setHudStatus("Saved script to SQLite", STATUS_READY);
            }
        });
        btnClear.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                mClipInput.setText("");
            }
        });
    }

    private void runBatchScript(String scriptBody, String tag) {
        if (scriptBody == null || scriptBody.trim().isEmpty()) {
            setHudStatus("Empty script", STATUS_ERROR);
            return;
        }
        String[] rawLines = scriptBody.split("\\r?\\n");
        List<String> cmds = new ArrayList<>();
        for (int i = 0; i < rawLines.length; i++) {
            String line = rawLines[i].trim();
            if (!line.isEmpty() && !line.startsWith("#") && !line.startsWith("//")) {
                cmds.add(BFBlenderBridge.fixCommandTypos(line));
            }
        }
        if (cmds.isEmpty()) {
            setHudStatus("No valid commands", STATUS_ERROR);
            return;
        }
        String batchId = tag + "_" + System.currentTimeMillis();
        List<Long> stepIds = mStepStore.insertBatchSteps(batchId, cmds);
        boolean sent = BFBlenderBridge.sendBatch(batchId, cmds, stepIds);
        if (sent) {
            setHudStatus("Batch queued: " + cmds.size() + " steps", STATUS_BATCH);
            hideSoftKeyboard();
            if (mActivePanel == PANEL_STEPS) {
                refreshStepsList();
            }
        } else {
            setHudStatus("Bridge not ready", STATUS_ERROR);
        }
    }

    // --------------------------------------------------------------------------
    // PANEL 3: STEPS (SQLite Step History + Search + EDIT Glow + Blue Chip REBUILD)
    // --------------------------------------------------------------------------

    private void buildStepsPanel() {
        mStepsPanel = new LinearLayout(mActivity);
        mStepsPanel.setOrientation(LinearLayout.VERTICAL);
        mStepsPanel.setLayoutParams(new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ));

        // Search & Clear top bar
        LinearLayout searchBar = new LinearLayout(mActivity);
        searchBar.setOrientation(LinearLayout.HORIZONTAL);
        searchBar.setGravity(Gravity.CENTER_VERTICAL);

        mStepsSearchInput = new EditText(mActivity);
        mStepsSearchInput.setHint("Search step #, object name, or command...");
        mStepsSearchInput.setHintTextColor(0x88B0BEC5);
        mStepsSearchInput.setTextColor(Color.WHITE);
        mStepsSearchInput.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        mStepsSearchInput.setSingleLine(true);
        mStepsSearchInput.setPadding(dp(10), dp(5), dp(10), dp(5));
        mStepsSearchInput.setBackground(pillBg(0xFF1B2330, 0x4458A6FF, 12));
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        slp.rightMargin = dp(6);
        mStepsSearchInput.setLayoutParams(slp);

        TextView btnRefresh = makeChip("SYNC", 0xFF263245, Color.WHITE, 9, 5);
        TextView btnClearSteps = makeChip("CLEAR", 0xFF422226, 0xFFFF8A80, 9, 5);

        searchBar.addView(mStepsSearchInput);
        addRowItems(searchBar, new View[]{btnRefresh, btnClearSteps});
        mStepsPanel.addView(searchBar);

        // Inline EDIT + Blue Chip REBUILD banner (hidden until EDIT is tapped)
        mEditBanner = new LinearLayout(mActivity);
        mEditBanner.setOrientation(LinearLayout.VERTICAL);
        mEditBanner.setPadding(dp(8), dp(6), dp(8), dp(6));
        mEditBanner.setBackground(pillBg(0xFF0E2439, 0xFF29B6F6, 12));
        LinearLayout.LayoutParams eblp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        );
        eblp.topMargin = dp(6);
        mEditBanner.setLayoutParams(eblp);
        mEditBanner.setVisibility(View.GONE);

        mEditHeaderLabel = new TextView(mActivity);
        mEditHeaderLabel.setTextColor(0xFF81D4FA);
        mEditHeaderLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        mEditHeaderLabel.setTypeface(Typeface.DEFAULT_BOLD);
        mEditBanner.addView(mEditHeaderLabel);

        LinearLayout editActionRow = new LinearLayout(mActivity);
        editActionRow.setOrientation(LinearLayout.HORIZONTAL);
        editActionRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams earLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        );
        earLp.topMargin = dp(4);
        editActionRow.setLayoutParams(earLp);

        mEditCommandInput = new EditText(mActivity);
        mEditCommandInput.setTextColor(Color.WHITE);
        mEditCommandInput.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        mEditCommandInput.setSingleLine(true);
        mEditCommandInput.setPadding(dp(8), dp(5), dp(8), dp(5));
        mEditCommandInput.setBackground(pillBg(0xFF0B1420, 0x664FC3F7, 10));
        LinearLayout.LayoutParams ecLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        ecLp.rightMargin = dp(6);
        mEditCommandInput.setLayoutParams(ecLp);

        // Prominent Blue Chip REBUILD button
        TextView btnRebuild = makeChip("\u25B6 REBUILD", 0xFF1E88E5, Color.WHITE, 12, 6);
        btnRebuild.setBackground(pillBg(0xFF1E88E5, 0xFF90CAF9, 16));
        TextView btnCancelEdit = makeChip("CANCEL", 0xFF2C3542, 0xFFCFD8DC, 9, 6);

        editActionRow.addView(mEditCommandInput);
        addRowItems(editActionRow, new View[]{btnRebuild, btnCancelEdit});
        mEditBanner.addView(editActionRow);
        mStepsPanel.addView(mEditBanner);

        // Scrollable Step Cards Container
        ScrollView sv = new ScrollView(mActivity);
        LinearLayout.LayoutParams svLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        );
        svLp.topMargin = dp(6);
        sv.setLayoutParams(svLp);

        mStepsListContainer = new LinearLayout(mActivity);
        mStepsListContainer.setOrientation(LinearLayout.VERTICAL);
        sv.addView(mStepsListContainer);
        mStepsPanel.addView(sv);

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
        btnRefresh.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                pollBridgeUpdates();
                refreshStepsList();
            }
        });
        btnClearSteps.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                mStepStore.clearAllSteps();
                cancelStepEdit();
                refreshStepsList();
                setHudStatus("Step history cleared", STATUS_READY);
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

    private void startStepEdit(BFStepStore.StepRecord step) {
        if (step == null) {
            return;
        }
        mEditingStep = step;
        String targetObj = (step.objName == null || step.objName.isEmpty()) ? "(Scene)" : step.objName;
        mEditHeaderLabel.setText("Editing #" + step.stepNum + "  \u2022  " + targetObj + " (Glowing in Blender)");
        mEditCommandInput.setText(step.command);
        mEditCommandInput.setSelection(mEditCommandInput.getText().length());
        mEditBanner.setVisibility(View.VISIBLE);

        if (step.objName != null && !step.objName.trim().isEmpty()) {
            BFBlenderBridge.sendHighlightObject(step.objName);
            setHudStatus("Highlighted: " + step.objName, STATUS_EDIT);
        } else {
            setHudStatus("Editing #" + step.stepNum, STATUS_EDIT);
        }
    }

    private void cancelStepEdit() {
        mEditingStep = null;
        if (mEditBanner != null) {
            mEditBanner.setVisibility(View.GONE);
        }
        BFBlenderBridge.sendClearHighlight();
        setHudStatus("V18 Ready", STATUS_READY);
    }

    private void executeBlueChipRebuild() {
        if (mEditingStep == null) {
            return;
        }
        String updatedCmd = BFBlenderBridge.fixCommandTypos(mEditCommandInput.getText().toString().trim());
        if (updatedCmd.isEmpty()) {
            setHudStatus("Command cannot be empty", STATUS_ERROR);
            return;
        }
        mStepStore.updateStepCommand(mEditingStep.id, updatedCmd);

        String targetObj = mEditingStep.objName;
        if (targetObj != null && !targetObj.trim().isEmpty()) {
            List<String> objRecipe = mStepStore.getRecipeForObject(targetObj);
            if (!objRecipe.isEmpty()) {
                BFBlenderBridge.sendRebuildObject(targetObj, objRecipe, mEditingStep.id, updatedCmd);
                setHudStatus("Rebuilding " + targetObj + " (" + objRecipe.size() + " steps)...", STATUS_BATCH);
            } else {
                BFBlenderBridge.sendNaturalCommand(updatedCmd, mEditingStep.id);
                setHudStatus("Re-running #" + mEditingStep.stepNum, STATUS_BATCH);
            }
        } else {
            BFBlenderBridge.sendNaturalCommand(updatedCmd, mEditingStep.id);
            setHudStatus("Re-running #" + mEditingStep.stepNum, STATUS_BATCH);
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
        String filter = mStepsSearchInput != null ? mStepsSearchInput.getText().toString() : "";
        List<BFStepStore.StepRecord> records = mStepStore.getSteps(filter, 200);
        if (records.isEmpty()) {
            TextView empty = new TextView(mActivity);
            empty.setText("No steps yet. Run commands from CLIP, SCRIPTS, or MIC.");
            empty.setTextColor(0x99B0BEC5);
            empty.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
            empty.setPadding(dp(8), dp(14), dp(8), dp(14));
            mStepsListContainer.addView(empty);
            return;
        }

        for (int i = 0; i < records.size(); i++) {
            final BFStepStore.StepRecord rec = records.get(i);
            LinearLayout card = new LinearLayout(mActivity);
            card.setOrientation(LinearLayout.HORIZONTAL);
            card.setGravity(Gravity.CENTER_VERTICAL);
            card.setPadding(dp(8), dp(6), dp(8), dp(6));
            card.setBackground(pillBg(0xFF171E29, 0x26FFFFFF, 10));
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            );
            clp.bottomMargin = dp(5);
            card.setLayoutParams(clp);

            TextView tvNum = makeChip("#" + rec.stepNum, 0xFF233044, 0xFF90CAF9, 7, 3);
            LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            );
            nlp.rightMargin = dp(6);
            card.addView(tvNum, nlp);

            String objLabel = (rec.objName == null || rec.objName.isEmpty()) ? "Scene" : rec.objName;
            TextView tvObj = makeChip(objLabel, 0xFF153448, 0xFF4FC3F7, 7, 3);
            LinearLayout.LayoutParams olp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            );
            olp.rightMargin = dp(6);
            card.addView(tvObj, olp);

            TextView tvCmd = new TextView(mActivity);
            tvCmd.setText(rec.command);
            tvCmd.setTextColor(0xFFE6EDF3);
            tvCmd.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
            tvCmd.setSingleLine(true);
            LinearLayout.LayoutParams cmdLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            cmdLp.rightMargin = dp(6);
            card.addView(tvCmd, cmdLp);

            TextView btnEdit = makeChip("EDIT", 0xFF1E88E5, Color.WHITE, 9, 4);
            btnEdit.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    startStepEdit(rec);
                }
            });
            card.addView(btnEdit);
            mStepsListContainer.addView(card);
        }
    }

    // --------------------------------------------------------------------------
    // PANEL 4: SCRIPTS (SQLite Saved Scripts Tab)
    // --------------------------------------------------------------------------

    private void buildScriptsPanel() {
        mScriptsPanel = new LinearLayout(mActivity);
        mScriptsPanel.setOrientation(LinearLayout.VERTICAL);
        mScriptsPanel.setLayoutParams(new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ));

        mScriptsSearchInput = new EditText(mActivity);
        mScriptsSearchInput.setHint("Search saved SQLite scripts...");
        mScriptsSearchInput.setHintTextColor(0x88B0BEC5);
        mScriptsSearchInput.setTextColor(Color.WHITE);
        mScriptsSearchInput.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        mScriptsSearchInput.setSingleLine(true);
        mScriptsSearchInput.setPadding(dp(10), dp(5), dp(10), dp(5));
        mScriptsSearchInput.setBackground(pillBg(0xFF1B2330, 0x4458A6FF, 12));
        mScriptsPanel.addView(mScriptsSearchInput);

        ScrollView sv = new ScrollView(mActivity);
        LinearLayout.LayoutParams svLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        );
        svLp.topMargin = dp(6);
        sv.setLayoutParams(svLp);

        mScriptsListContainer = new LinearLayout(mActivity);
        mScriptsListContainer.setOrientation(LinearLayout.VERTICAL);
        sv.addView(mScriptsListContainer);
        mScriptsPanel.addView(sv);

        mScriptsSearchInput.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                refreshScriptsList();
            }

            @Override
            public void afterTextChanged(Editable s) {
            }
        });
    }

    private void refreshScriptsList() {
        if (mScriptsListContainer == null) {
            return;
        }
        mScriptsListContainer.removeAllViews();
        String filter = mScriptsSearchInput != null ? mScriptsSearchInput.getText().toString() : "";
        List<BFStepStore.SavedScript> scripts = mStepStore.getAllScripts(filter);
        if (scripts.isEmpty()) {
            TextView empty = new TextView(mActivity);
            empty.setText("No saved scripts found. Use SAVE SCRIPT in CLIP tab.");
            empty.setTextColor(0x99B0BEC5);
            empty.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
            empty.setPadding(dp(8), dp(14), dp(8), dp(14));
            mScriptsListContainer.addView(empty);
            return;
        }

        for (int i = 0; i < scripts.size(); i++) {
            final BFStepStore.SavedScript sc = scripts.get(i);
            LinearLayout card = new LinearLayout(mActivity);
            card.setOrientation(LinearLayout.HORIZONTAL);
            card.setGravity(Gravity.CENTER_VERTICAL);
            card.setPadding(dp(8), dp(7), dp(8), dp(7));
            card.setBackground(pillBg(0xFF171E29, 0x26FFFFFF, 10));
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            );
            clp.bottomMargin = dp(5);
            card.setLayoutParams(clp);

            LinearLayout info = new LinearLayout(mActivity);
            info.setOrientation(LinearLayout.VERTICAL);
            LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            ilp.rightMargin = dp(6);
            info.setLayoutParams(ilp);

            TextView tvTitle = new TextView(mActivity);
            tvTitle.setText(sc.title + " (" + sc.stepCount + " steps)");
            tvTitle.setTextColor(Color.WHITE);
            tvTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
            tvTitle.setTypeface(Typeface.DEFAULT_BOLD);
            info.addView(tvTitle);

            TextView tvPrev = new TextView(mActivity);
            tvPrev.setText(sc.body.replace("\n", "  |  "));
            tvPrev.setTextColor(0xFF90A4AE);
            tvPrev.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
            tvPrev.setSingleLine(true);
            info.addView(tvPrev);

            card.addView(info);

            TextView btnLoad = makeChip("LOAD", 0xFF263245, Color.WHITE, 9, 4);
            TextView btnRun = makeChip("\u25B6 RUN", 0xFF1E88E5, Color.WHITE, 10, 4);
            TextView btnDel = makeChip("DEL", 0xFF422226, 0xFFFF8A80, 8, 4);

            btnLoad.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    mClipInput.setText(sc.body);
                    mScriptTitleInput.setText(sc.title);
                    togglePanel(PANEL_CLIP);
                    setHudStatus("Loaded: " + sc.title, STATUS_READY);
                }
            });
            btnRun.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    runBatchScript(sc.body, "script");
                }
            });
            btnDel.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    mStepStore.deleteScript(sc.id);
                    refreshScriptsList();
                }
            });

            addRowItems(card, new View[]{btnLoad, btnRun, btnDel});
            mScriptsListContainer.addView(card);
        }
    }

    // --------------------------------------------------------------------------
    // Bridge Status & Step Ack Polling Loop
    // --------------------------------------------------------------------------

    private void pollBridgeUpdates() {
        String st = BFBlenderBridge.consumeStatus();
        if (st != null && !st.isEmpty()) {
            int kind = STATUS_READY;
            String low = st.toLowerCase(Locale.US);
            if (low.contains("error") || low.contains("failed")) {
                kind = STATUS_ERROR;
            } else if (low.contains("batch ") && !low.contains("done")) {
                kind = STATUS_BATCH;
            } else if (low.contains("editing") || low.contains("glowing")) {
                kind = STATUS_EDIT;
            }
            setHudStatus(st, kind);
        }

        List<BFBlenderBridge.StepAck> acks = BFBlenderBridge.consumeStepAcks();
        if (!acks.isEmpty()) {
            for (int i = 0; i < acks.size(); i++) {
                BFBlenderBridge.StepAck a = acks.get(i);
                if (a.stepId > 0) {
                    mStepStore.updateStepResult(a.stepId, a.objName, a.ok ? "OK" : "ERR");
                }
            }
            if (mActivePanel == PANEL_STEPS) {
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
    // SDLActivity.BFTextInputHook & Activity Lifecycle (V17 Compatible)
    // --------------------------------------------------------------------------

    @Override
    public boolean onShowTextInput() {
        mTextInputMode = true;
        return false;
    }

    @Override
    public void onHideTextInput() {
        mTextInputMode = false;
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
                    mBtnMic.setBackground(pillBg(active ? 0xFFB71C1C : 0xFF263829, 0x44FFFFFF, 14));
                    mBtnMic.setText(active ? "REC" : "MIC");
                }
                setHudStatus(
                    (statusText == null || statusText.isEmpty()) ? (active ? "Listening..." : "V18 Ready") : statusText,
                    active ? STATUS_LISTENING : (statusKind < 0 ? STATUS_ERROR : STATUS_READY)
                );
            }
        });
    }

    @Override
    public void onToggleKeyboardRequested(final boolean open) {
        mHandler.post(new Runnable() {
            @Override
            public void run() {
                if (open && mActivePanel != PANEL_KEYS) {
                    togglePanel(PANEL_KEYS);
                } else if (!open && mActivePanel == PANEL_KEYS) {
                    togglePanel(PANEL_KEYS);
                }
            }
        });
    }

    @Override
    public boolean isTextDictationMode() {
        return mTextInputMode;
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
                if (mTextInputMode) {
                    BFKeyInjector.sendText(fixed);
                    setHudStatus("Dictated: " + fixed, STATUS_READY);
                    return;
                }
                long sid = mStepStore.insertStep("voice", "", fixed, "QUEUED");
                BFBlenderBridge.sendNaturalCommand(fixed, sid);
                setHudStatus("Voice: " + fixed, STATUS_READY);
                if (mActivePanel == PANEL_STEPS) {
                    refreshStepsList();
                }
            }
        });
    }
}
