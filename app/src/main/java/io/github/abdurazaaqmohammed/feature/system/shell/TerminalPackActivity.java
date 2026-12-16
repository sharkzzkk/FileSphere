package io.github.abdurazaaqmohammed.feature.system.shell;

import android.Manifest;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Bundle;
import android.os.IBinder;
import android.text.Editable;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.BackgroundColorSpan;
import android.text.style.ForegroundColorSpan;
import android.text.style.LineHeightSpan;
import android.text.style.RelativeSizeSpan;
import android.text.style.StyleSpan;
import android.text.TextWatcher;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import android.view.inputmethod.InputMethodManager;

import androidx.activity.OnBackPressedCallback;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.textfield.TextInputEditText;

import io.github.abdurazaaqmohammed.MPManager.R;
import io.github.abdurazaaqmohammed.ui.common.base.BaseActivity;

/** A non-root Debian terminal backed by one persistent PRoot shell process. */
public final class TerminalPackActivity extends BaseActivity implements TerminalActionLockService.Listener {
    public static final String EXTRA_TERMINAL_PACK = "terminal_pack_mode";
    public static final String EXTRA_INITIAL_COMMAND = "terminal_initial_command";
    private static final int REQUEST_NOTIFICATIONS = 7463;

    /** Termux-style accent (green) used for the prompt sigil. */
    private static final int ACCENT_TERMUX = 0xFF00FF00;
    private static final String PREFS = "terminal_pack_session";
    private static final String PREF_BATTERY_PROMPT = "battery_optimization_prompt_shown";
    private static final String PREF_ACKNOWLEDGED = "debian_environment_warning_acknowledged";

    private TextInputEditText commandEdit;
    private TextView outputView;
    private TextView statusView;
    private TextView promptView;
    private androidx.core.widget.NestedScrollView outputScroll;
    private MaterialButton runButton;
    private MaterialButton lockButton;
    private MaterialButton restartButton;
    private TerminalActionLockService service;
    private ActivityResultLauncher<Intent> aiLauncher;
    private boolean bound;
    private boolean shellReady;
    private boolean commandRunning;
    private boolean actionLocked;
    private boolean sessionEnded;
    private boolean ctrlSticky;
    private boolean altSticky;
    private int historyIndex = -1;
    private String historyDraft = "";
    private final java.util.ArrayList<String> history = new java.util.ArrayList<>();
    private final TerminalScreen screen = new TerminalScreen();
    private final android.os.Handler renderHandler = new android.os.Handler(android.os.Looper.getMainLooper());
    private final Runnable renderRunnable = this::renderTerminal;
    private boolean renderScheduled;
    private boolean forceScrollToBottom = true;
    private boolean followOutput = true;
    private boolean userDraggingOutput;
    private String initialCommand;

    private final ServiceConnection connection = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName name, IBinder binder) {
            TerminalActionLockService.LocalBinder local = (TerminalActionLockService.LocalBinder) binder;
            service = local.getService();
            bound = true;
            service.setListener(TerminalPackActivity.this);
            shellReady = service.isShellReady();
            updateColumns();
            updateControls();
        }

        @Override
        public void onServiceDisconnected(ComponentName name) {
            service = null;
            bound = false;
            shellReady = false;
            commandRunning = false;
            updateControls();
        }
    };

    private final TextWatcher modifierWatcher = new TextWatcher() {
        private int changeStart;
        private int removed;
        private int inserted;
        private boolean applying;

        @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            changeStart = start;
            removed = count;
            inserted = after;
        }
        @Override public void onTextChanged(CharSequence s, int start, int before, int count) { }
        @Override public void afterTextChanged(Editable editable) {
            if (applying || (!ctrlSticky && !altSticky) || inserted - removed != 1
                    || changeStart < 0 || changeStart + inserted > editable.length()) return;
            changeStart += inserted - 1;
            char original = editable.charAt(changeStart);
            char transformed = ctrlSticky && Character.isLetter(original)
                    ? (char) (Character.toUpperCase(original) & 0x1f) : original;
            if (altSticky) {
                applying = true;
                editable.insert(changeStart, "\u001b");
                applying = false;
                changeStart++;
            }
            if (transformed != original) {
                applying = true;
                editable.replace(changeStart, changeStart + 1, String.valueOf(transformed));
                applying = false;
            }
            if (commandRunning && transformed == 3) {
                applying = true;
                editable.delete(changeStart, Math.min(changeStart + 1, editable.length()));
                applying = false;
                sendTerminalInput("\u0003");
            }
            ctrlSticky = false;
            altSticky = false;
            refreshModifierLabels();
        }
    };

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        aiLauncher = registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), result -> {
            if (result.getData() != null) {
                String transcript = result.getData().getStringExtra(io.github.abdurazaaqmohammed.feature.ai.AiAssistantActivity.EXTRA_RESULT);
                if (transcript != null && !transcript.isEmpty()) {
                    String bounded = transcript.substring(Math.max(0, transcript.length() - 16000));
                    if (service != null) service.reportHostOutput(bounded);
                    else onOutput(bounded + "\n");
                }
            }
        });
        setContentView(R.layout.activity_terminal_pack);
        setTitle(R.string.terminal_pack_title);
        Window window = getWindow();
        // Pure black everywhere, exactly like Termux. The window background is black too, so
        // nothing but our own (single) inset handling can ever show through while the keyboard moves.
        window.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Color.BLACK));
        window.setStatusBarColor(Color.BLACK);
        window.setNavigationBarColor(Color.BLACK);
        if (Build.VERSION.SDK_INT >= 29) {
            window.setStatusBarContrastEnforced(false);
            window.setNavigationBarContrastEnforced(false);
        }
        // IMPORTANT: no FLAG_FULLSCREEN. Combined with adjustResize + edge-to-edge it makes the
        // framework AND our listener both reserve room for the keyboard (the "black screen on top").
        window.clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
        // Like Termux: open the keyboard on start (only once the first-use warning was accepted,
        // otherwise the dialog would fight the keyboard for focus).
        final boolean startWithKeyboard = getSharedPreferences(PREFS, MODE_PRIVATE)
                .getBoolean(PREF_ACKNOWLEDGED, false);
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                | (startWithKeyboard ? WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE
                : WindowManager.LayoutParams.SOFT_INPUT_STATE_UNCHANGED));
        WindowCompat.setDecorFitsSystemWindows(window, false);
        WindowCompat.getInsetsController(window, window.getDecorView()).setAppearanceLightStatusBars(false);
        WindowCompat.getInsetsController(window, window.getDecorView()).setAppearanceLightNavigationBars(false);

        commandEdit = findViewById(R.id.terminal_pack_command);
        // Material themes may inject a filled EditText background even when XML says
        // transparent. Remove every drawable/tint here so the terminal remains visible
        // behind the input on all Android versions and theme overlays.
        commandEdit.setBackground(null);
        commandEdit.setBackgroundTintList(android.content.res.ColorStateList.valueOf(Color.TRANSPARENT));
        commandEdit.setPadding(0, 0, 0, 0);
        if (Build.VERSION.SDK_INT >= 26) {
            commandEdit.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        }
        initialCommand = getIntent().getStringExtra(EXTRA_INITIAL_COMMAND);
        if (startWithKeyboard) commandEdit.requestFocus();
        outputView = findViewById(R.id.terminal_pack_output);
        promptView = findViewById(R.id.terminal_pack_prompt);
        statusView = findViewById(R.id.terminal_pack_status);
        outputView.setTextColor(0xFFFFFFFF);
        outputView.setTypeface(Typeface.MONOSPACE);
        outputView.setHorizontallyScrolling(true);
        outputView.setIncludeFontPadding(false);
        if (android.os.Build.VERSION.SDK_INT >= 23) {
            outputView.setBreakStrategy(android.text.Layout.BREAK_STRATEGY_SIMPLE);
            outputView.setHyphenationFrequency(android.text.Layout.HYPHENATION_FREQUENCY_NONE);
        }
        promptView.setTypeface(Typeface.MONOSPACE);
        promptView.setTextColor(0xFFFFFFFF);
        promptView.setOnLongClickListener(v -> {
            showTerminalMenu();
            return true;
        });
        updatePrompt("/root");
        outputScroll = findViewById(R.id.terminal_pack_scroll);
        View terminalRoot = findViewById(R.id.terminal_pack_root);
        // Keyboard handling that cannot double count. Some ROMs (MIUI...) resize the window for
        // adjustResize AND report IME insets, so adding the IME inset again leaves a huge black gap.
        // Instead we measure what REALLY covers the bottom of our content: the part of the content
        // frame that lies below the visible display frame (keyboard + navigation bar).
        final int[] sideInsets = new int[3]; // left, top, right
        final int[] imeInsetBottom = new int[1];
        final boolean[] imeVisible = new boolean[1];
        final Runnable applyPadding = () -> {
            View frame = findViewById(android.R.id.content);
            if (frame == null || frame.getHeight() == 0) return;
            int[] loc = new int[2];
            frame.getLocationOnScreen(loc);
            android.graphics.Rect visible = new android.graphics.Rect();
            frame.getWindowVisibleDisplayFrame(visible);
            int overlap = Math.max(0, loc[1] + frame.getHeight() - visible.bottom);
            // On some Xiaomi/MIUI configs the visible-frame delta is 0 while IME insets are reported.
            // Use IME inset only as fallback to avoid the "keyboard covers terminal / black gap" cases.
            int bottom = overlap;
            if (bottom <= 0 && imeVisible[0]) bottom = imeInsetBottom[0];
            // If overlap looks like nav-bar-only (keyboard hidden), don't reserve it.
            if (!imeVisible[0] && overlap > 0 && overlap <= dp(96)) bottom = 0;
            // Never reserve more than ~70% of screen for bottom inset (guards bogus values).
            int maxBottom = Math.max(0, frame.getHeight() * 7 / 10);
            if (bottom > maxBottom) bottom = overlap > 0 ? Math.min(overlap, maxBottom) : 0;
            if (bottom < 0) bottom = 0;
            if (terminalRoot.getPaddingBottom() == bottom && terminalRoot.getPaddingTop() == sideInsets[1]
                    && terminalRoot.getPaddingLeft() == sideInsets[0] && terminalRoot.getPaddingRight() == sideInsets[2]) return;
            preserveViewport();
            terminalRoot.setPadding(sideInsets[0], sideInsets[1], sideInsets[2], bottom);
            restoreViewportBeforeDraw();
        };
        View contentFrame = findViewById(android.R.id.content);
        ViewCompat.setOnApplyWindowInsetsListener(contentFrame, (view, insets) -> {
            androidx.core.graphics.Insets bars = insets.getInsets(
                    WindowInsetsCompat.Type.statusBars() | WindowInsetsCompat.Type.displayCutout());
            androidx.core.graphics.Insets sides = insets.getInsets(WindowInsetsCompat.Type.systemBars());
            androidx.core.graphics.Insets ime = insets.getInsets(WindowInsetsCompat.Type.ime());
            int navBottom = insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom;
            sideInsets[0] = Math.max(bars.left, sides.left);
            sideInsets[1] = bars.top;
            sideInsets[2] = Math.max(bars.right, sides.right);
            imeVisible[0] = insets.isVisible(WindowInsetsCompat.Type.ime()) && ime.bottom > 0;
            // IME inset may include nav bar on some devices; keep only keyboard portion when visible.
            imeInsetBottom[0] = imeVisible[0] ? Math.max(0, ime.bottom - navBottom) : 0;
            applyPadding.run();
            return WindowInsetsCompat.CONSUMED;
        });
        contentFrame.getViewTreeObserver().addOnGlobalLayoutListener(applyPadding::run);
        promptView.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            int max = Math.max(dp(40), findViewById(R.id.terminal_pack_prompt_row).getWidth() * 60 / 100);
            if (promptView.getMaxWidth() != max) promptView.setMaxWidth(max);
        });
        contentFrame.post(() -> ViewCompat.requestApplyInsets(contentFrame));
        runButton = findViewById(R.id.terminal_pack_run);
        lockButton = findViewById(R.id.terminal_pack_lock);
        restartButton = findViewById(R.id.terminal_pack_restart);

        findViewById(R.id.terminal_pack_ai).setOnClickListener(v -> {
            try { aiLauncher.launch(aiIntentForCurrentDirectory()); }
            catch (Exception error) { if (service != null) service.reportHostOutput("ai: " + error.getMessage()); }
        });
        try {
            org.json.JSONArray saved = new org.json.JSONArray(getSharedPreferences(PREFS, MODE_PRIVATE)
                    .getString("command_history", "[]"));
            for (int i = Math.max(0, saved.length() - 100); i < saved.length(); i++) history.add(saved.getString(i));
        } catch (org.json.JSONException ignored) { }
        commandEdit.setOnKeyListener((v, key, event) -> {
            if (event.getAction() != android.view.KeyEvent.ACTION_DOWN) return false;
            // Hardware/physical keyboards can still interrupt a running process
            // naturally; the in-app CTRL key is intentionally gone.
            if (event.isCtrlPressed() && key == android.view.KeyEvent.KEYCODE_C
                    && commandRunning && service != null && service.canAcceptInput()) {
                sendTerminalInput("\u0003");
                return true;
            }
            switch (key) {
                case android.view.KeyEvent.KEYCODE_TAB:
                    if (commandRunning) { if (service != null && service.canAcceptInput()) sendTerminalInput("\t"); }
                    else completeCommand();
                    return true;
                case android.view.KeyEvent.KEYCODE_DPAD_UP:
                    if (commandRunning) { if (service != null && service.canAcceptInput()) sendTerminalInput("\u001b[A"); }
                    else browseHistory(-1);
                    return true;
                case android.view.KeyEvent.KEYCODE_DPAD_DOWN:
                    if (commandRunning) { if (service != null && service.canAcceptInput()) sendTerminalInput("\u001b[B"); }
                    else browseHistory(1);
                    return true;
                case android.view.KeyEvent.KEYCODE_DPAD_LEFT:
                    if (commandRunning && service != null && service.canAcceptInput()) sendTerminalInput("\u001b[D");
                    else if (!commandRunning) return false;
                    return true;
                case android.view.KeyEvent.KEYCODE_DPAD_RIGHT:
                    if (commandRunning && service != null && service.canAcceptInput()) sendTerminalInput("\u001b[C");
                    else if (!commandRunning) return false;
                    return true;
                case android.view.KeyEvent.KEYCODE_ENTER: runCommand(); return true;
                default: return false;
            }
        });

        findViewById(R.id.terminal_pack_back).setOnClickListener(v -> finish());
        findViewById(R.id.terminal_pack_clear).setOnClickListener(v -> {
            if (service != null) service.clearOutput();
            else onOutput("\u0000CLEAR\u0000");
        });
        lockButton.setOnClickListener(v -> {
            if (service != null) service.toggleActionLock();
        });
        restartButton.setOnClickListener(v -> restartSession());
        runButton.setOnClickListener(v -> runCommand());
        commandEdit.addTextChangedListener(modifierWatcher);
        commandEdit.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { }
            @Override public void afterTextChanged(Editable e) {
                // Typing while scrolled up jumps back to the prompt, like Termux.
                if (!commandEdit.isFocused() || followOutput || userDraggingOutput) return;
                followOutput = true;
                View down = findViewById(R.id.terminal_pack_bottom);
                if (down != null) down.setVisibility(View.GONE);
                scrollToEndAfterLayout();
            }
        });
        commandEdit.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_SEND || actionId == EditorInfo.IME_ACTION_DONE) {
                runCommand();
                return true;
            }
            return false;
        });

        // Termux extra-keys (2 rows) above the Android keyboard.
        createKeyStrip();
        outputScroll.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if (b - t != ob - ot || r - l != or - ol) restoreViewportBeforeDraw();
            if (r - l != or - ol) updateColumns();
        });
        outputScroll.setOnTouchListener((v, event) -> {
            switch (event.getActionMasked()) {
                case android.view.MotionEvent.ACTION_DOWN:
                case android.view.MotionEvent.ACTION_MOVE:
                    userDraggingOutput = true;
                    break;
                case android.view.MotionEvent.ACTION_UP:
                case android.view.MotionEvent.ACTION_CANCEL:
                    userDraggingOutput = false;
                    break;
            }
            return false;
        });
        outputScroll.setOnScrollChangeListener((androidx.core.widget.NestedScrollView.OnScrollChangeListener)
                (v, x, y, oldX, oldY) -> {
                    // Only a real finger drag may change follow mode. Keyboard resize,
                    // transcript relayout and incoming output must never steal the scroll position.
                    if (userDraggingOutput) {
                        followOutput = isScrolledNearBottom();
                    }
                    if (userDraggingOutput) recordViewport();
                    findViewById(R.id.terminal_pack_bottom).setVisibility(followOutput ? View.GONE : View.VISIBLE);
                });
        View.OnClickListener focusInput = v -> {
            if (outputView.hasSelection()) return;
            commandEdit.requestFocus();
            InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
            if (imm != null) imm.showSoftInput(commandEdit, InputMethodManager.SHOW_IMPLICIT);
        };
        outputView.setOnClickListener(focusInput);
        findViewById(R.id.terminal_pack_transcript).setOnClickListener(focusInput);
        setUpToolbar();
        if (savedInstanceState != null) {
            followOutput = savedInstanceState.getBoolean("ui_follow_output", true);
            forceScrollToBottom = followOutput;
            viewportOffset = savedInstanceState.getInt("ui_viewport_offset", 0);
            viewportDelta = savedInstanceState.getInt("ui_viewport_delta", 0);
            viewportY = savedInstanceState.getInt("ui_viewport_y", 0);
            viewportValid = !followOutput;
            viewportPending = !followOutput;
            String draft = savedInstanceState.getString("ui_command_draft", "");
            commandEdit.setText(draft);
            commandEdit.setSelection(Math.min(draft.length(),
                    savedInstanceState.getInt("ui_command_cursor", draft.length())));
            restoreViewportBeforeDraw();
        }
        showFirstUseWarning();
        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override public void handleOnBackPressed() {
                if (commandEdit.hasFocus()) {
                    commandEdit.clearFocus();
                    hideKeyboard();
                } else {
                    finish();
                }
            }
        });
    }

    /** Loads a real printable-ASCII wordmark behind the terminal output. */
    private void showBanner() {
        TextView banner = findViewById(R.id.terminal_pack_banner);
        if (banner == null) return;
        banner.setTypeface(Typeface.MONOSPACE);
        banner.setGravity(android.view.Gravity.CENTER);
        banner.setIncludeFontPadding(false);
        banner.setClickable(false);
        banner.setFocusable(false);
        try (java.io.BufferedReader reader = new java.io.BufferedReader(new java.io.InputStreamReader(
                getAssets().open("terminal_banner.txt"), java.nio.charset.StandardCharsets.US_ASCII))) {
            StringBuilder art = new StringBuilder();
            String line;
            while ((line = reader.readLine()) != null) {
                // Refuse hidden control characters: the artwork must remain printable ASCII.
                for (int i = 0; i < line.length(); i++) {
                    if (line.charAt(i) < 0x20 || line.charAt(i) > 0x7e) {
                        banner.setVisibility(View.GONE);
                        return;
                    }
                }
                if (art.length() > 0) art.append('\n');
                art.append(line);
            }
            if (art.length() == 0) {
                banner.setVisibility(View.GONE);
                return;
            }
            banner.setText(art.toString());
            banner.setTextSize(12);
            banner.setVisibility(View.VISIBLE);
        } catch (java.io.IOException ignored) {
            banner.setVisibility(View.GONE);
        }
    }

    private void startTerminalServiceAndBind() {
        TerminalActionLockService.start(this);
        try {
            bound = bindService(new Intent(this, TerminalActionLockService.class), connection,
                    Context.BIND_AUTO_CREATE);
        } catch (RuntimeException failure) {
            statusView.setText(R.string.terminal_pack_service_unavailable);
        }
    }

    private void showFirstUseWarning() {
        android.content.SharedPreferences prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        if (prefs.getBoolean(PREF_ACKNOWLEDGED, false)) {
            ensureNotificationPermission();
            startTerminalServiceAndBind();
            return;
        }
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.terminal_pack_warning_title)
                .setMessage(R.string.terminal_pack_warning_message)
                .setCancelable(false)
                .setNegativeButton(android.R.string.cancel, (dialog, which) -> {
                    TerminalActionLockService.stop(this);
                    finish();
                })
                .setPositiveButton(R.string.terminal_pack_continue, (dialog, which) ->
                        {
                            prefs.edit().putBoolean(PREF_ACKNOWLEDGED, true).apply();
                            ensureNotificationPermission();
                            startTerminalServiceAndBind();
                        })
                .show();
    }

    private void ensureNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33
                && ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQUEST_NOTIFICATIONS);
        }
    }

    private float fontSp = 14f;
    private boolean zooming;
    private android.view.ScaleGestureDetector zoom;
    private Boolean chipsRunning;

    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }

    private void setUpToolbar() {
        setFontSize(getSharedPreferences(PREFS, MODE_PRIVATE).getFloat("font_sp", 14f));
        findViewById(R.id.terminal_pack_menu).setOnClickListener(v -> showTerminalMenu());
        findViewById(R.id.terminal_pack_smaller).setOnClickListener(v -> setFontSize(fontSp - 1f));
        findViewById(R.id.terminal_pack_bigger).setOnClickListener(v -> setFontSize(fontSp + 1f));
        findViewById(R.id.terminal_pack_bottom).setOnClickListener(v -> {
            followOutput = true;
            v.setVisibility(View.GONE);
            scrollToEndAfterLayout();
        });
        zoom = new android.view.ScaleGestureDetector(this,
                new android.view.ScaleGestureDetector.SimpleOnScaleGestureListener() {
                    @Override public boolean onScale(android.view.ScaleGestureDetector detector) {
                        setFontSize(fontSp * detector.getScaleFactor());
                        return true;
                    }
                });
        refreshChips();
    }

    /** Pinch with two fingers to zoom, without also scrolling or selecting text. */
    @Override
    public boolean dispatchTouchEvent(android.view.MotionEvent event) {
        if (zoom == null) return super.dispatchTouchEvent(event);
        zoom.onTouchEvent(event);
        int action = event.getActionMasked();
        if (!zooming && event.getPointerCount() > 1) {
            zooming = true;
            android.view.MotionEvent cancel = android.view.MotionEvent.obtain(event);
            cancel.setAction(android.view.MotionEvent.ACTION_CANCEL);
            super.dispatchTouchEvent(cancel);
            cancel.recycle();
        }
        if (!zooming) return super.dispatchTouchEvent(event);
        if (action == android.view.MotionEvent.ACTION_UP || action == android.view.MotionEvent.ACTION_CANCEL) zooming = false;
        return true;
    }

    private void setFontSize(float size) {
        float next = Math.max(8f, Math.min(32f, size));
        boolean changed = next != fontSp;
        preserveViewport();
        fontSp = next;
        outputView.setTextSize(next);
        promptView.setTextSize(next);
        commandEdit.setTextSize(next);
        applyBlockCursor();
        restoreViewportBeforeDraw();
        if (!changed) return;
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putFloat("font_sp", next).apply();
        outputView.post(() -> {
            updateColumns();
            if (!renderScheduled) renderTerminal();
        });
    }

    /** Termux-style block cursor: one character cell wide (API 29+; older versions keep the XML block). */
    private void applyBlockCursor() {
        if (Build.VERSION.SDK_INT < 29 || commandEdit == null) return;
        android.graphics.drawable.GradientDrawable cursor = new android.graphics.drawable.GradientDrawable();
        cursor.setColor(0xB3FFFFFF);
        int width = Math.max(dp(2), Math.round(commandEdit.getPaint().measureText("M")));
        int height = Math.max(dp(8), commandEdit.getLineHeight());
        cursor.setSize(width, height);
        commandEdit.setTextCursorDrawable(cursor);
    }

    /** The terminal intentionally has no CTRL-C/Colar action chips. */
    private void refreshChips() {
        View chips = findViewById(R.id.terminal_pack_chips_scroll);
        if (chips != null) chips.setVisibility(View.GONE);
    }

    private void copyTranscript() {
        android.content.ClipboardManager clipboard =
                (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        if (clipboard == null) return;
        String all = buildTranscript().toString();
        // Very large clips crash the system clipboard, so keep the most recent part.
        if (all.length() > 100_000) all = all.substring(all.length() - 100_000);
        clipboard.setPrimaryClip(android.content.ClipData.newPlainText("terminal", all));
        Toast.makeText(this, "Copiado", Toast.LENGTH_SHORT).show();
    }

    private void pasteClipboard() {
        android.content.ClipboardManager clipboard =
                (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        if (clipboard == null || actionLocked) return;
        android.content.ClipData clip = clipboard.getPrimaryClip();
        if (clip == null || clip.getItemCount() == 0) return;
        CharSequence text = clip.getItemAt(0).coerceToText(this);
        if (text == null) return;
        int start = Math.max(0, commandEdit.getSelectionStart());
        int end = Math.max(start, commandEdit.getSelectionEnd());
        // One line only: pasted line breaks must not run commands by surprise.
        commandEdit.getText().replace(start, end, text.toString().trim().replaceAll("[\\r\\n]+", " "));
    }

    private void repeatWhileHeld(View view, String key) {
        Runnable repeat = new Runnable() {
            @Override public void run() {
                if (!view.isPressed()) return;
                onExtraKey(key);
                view.postDelayed(this, 80);
            }
        };
        view.setOnLongClickListener(v -> {
            v.post(repeat);
            return true;
        });
    }

    private final java.util.ArrayList<TextView> keyViews = new java.util.ArrayList<>();

    private void createKeyStrip() {
        LinearLayout firstRow = findViewById(R.id.terminal_pack_keys_row_one);
        LinearLayout secondRow = findViewById(R.id.terminal_pack_keys_row_two);
        if (firstRow == null || secondRow == null) return;
        firstRow.removeAllViews();
        secondRow.removeAllViews();
        keyViews.clear();
        // Termux default extra-keys:  ESC / - HOME UP END PGUP  |  TAB CTRL ALT LEFT DOWN RIGHT PGDN
        // {label, tag, row}
        String[][] keys = {
                {"ESC", "ESC", "1"}, {"/", "/", "1"}, {"\u2015", "-", "1"}, {"HOME", "HOME", "1"},
                {"\u2191", "UP", "1"}, {"END", "END", "1"}, {"PGUP", "PGUP", "1"},
                {"TAB", "TAB", "2"}, {"CTRL", "CTRL", "2"}, {"ALT", "ALT", "2"}, {"\u2190", "LEFT", "2"},
                {"\u2193", "DOWN", "2"}, {"\u2192", "RIGHT", "2"}, {"PGDN", "PGDN", "2"}
        };
        for (String[] key : keys) {
            TextView view = new TextView(this);
            view.setText(key[0]);
            view.setTag(key[1]);
            view.setTextSize(14f);
            view.setBackgroundResource(R.drawable.terminal_key_bg);
            view.setTextColor(0xFFFFFFFF);
            view.setTypeface(Typeface.DEFAULT_BOLD);
            view.setAllCaps(false);
            view.setIncludeFontPadding(false);
            view.setGravity(android.view.Gravity.CENTER);
            view.setSingleLine(true);
            view.setClickable(true);
            view.setFocusable(false);
            view.setContentDescription(key[1]);
            LinearLayout row = "1".equals(key[2]) ? firstRow : secondRow;
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
            row.addView(view, params);
            view.setOnClickListener(v -> {
                v.performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP);
                onExtraKey((String) v.getTag());
            });
            if (key[1].equals("UP") || key[1].equals("DOWN") || key[1].equals("LEFT") || key[1].equals("RIGHT")
                    || key[1].equals("PGUP") || key[1].equals("PGDN")) {
                repeatWhileHeld(view, key[1]);
            }
            keyViews.add(view);
        }
        updateControls();
    }

    private void onExtraKey(String key) {
        if (actionLocked || !shellReady) return;
        if ("CTRL".equals(key)) {
            ctrlSticky = !ctrlSticky;
            refreshModifierLabels();
            return;
        }
        if ("ALT".equals(key)) {
            altSticky = !altSticky;
            refreshModifierLabels();
            return;
        }
        if ("PGUP".equals(key)) {
            if (commandRunning && service != null && service.canAcceptInput()) sendTerminalInput("\u001b[5~");
            else scrollViewportBy(-outputScroll.getHeight() * 3 / 4);
            return;
        }
        if ("PGDN".equals(key)) {
            if (commandRunning && service != null && service.canAcceptInput()) sendTerminalInput("\u001b[6~");
            else scrollViewportBy(outputScroll.getHeight() * 3 / 4);
            return;
        }
        // Printable keys insert / send themselves.
        boolean printable = key.length() == 1
                && key.charAt(0) >= 0x20 && key.charAt(0) < 0x7f;
        if (commandRunning) {
            if (service == null || !service.canAcceptInput()) return;
            if (printable) { sendTerminalInput(key); return; }
            switch (key) {
                case "INT" -> sendTerminalInput("\u0003");
                case "ESC" -> sendTerminalInput("\u001b");
                case "TAB" -> sendTerminalInput("\t");
                case "UP" -> sendTerminalInput("\u001b[A");
                case "DOWN" -> sendTerminalInput("\u001b[B");
                case "LEFT" -> sendTerminalInput("\u001b[D");
                case "RIGHT" -> sendTerminalInput("\u001b[C");
                case "HOME" -> sendTerminalInput("\u001b[H");
                case "END" -> sendTerminalInput("\u001b[F");
                default -> { }
            }
            return;
        }
        Editable text = commandEdit.getText();
        if (text == null) return;
        int start = Math.max(0, commandEdit.getSelectionStart());
        int end = Math.max(start, commandEdit.getSelectionEnd());
        if (printable) {
            text.replace(start, end, key);
            commandEdit.setSelection(start + key.length());
            return;
        }
        switch (key) {
            case "INT" -> commandEdit.setText("");
            case "ESC" -> text.replace(start, end, "\u001b");
            case "TAB" -> completeCommand();
            case "HOME" -> commandEdit.setSelection(0);
            case "END" -> commandEdit.setSelection(text.length());
            case "LEFT" -> commandEdit.setSelection(Math.max(0, start - 1));
            case "RIGHT" -> commandEdit.setSelection(Math.min(text.length(), end + 1));
            case "UP" -> browseHistory(-1);
            case "DOWN" -> browseHistory(1);
            default -> { }
        }
    }

    private void sendTerminalInput(String input) {
        if (service != null) service.sendInput(input);
    }

    /** Really replaces the shell process; merely calling start() would reuse a live session. */
    private void restartSession() {
        if (actionLocked) return;
        sessionEnded = false;
        shellReady = false;
        commandRunning = false;
        statusView.setText(R.string.terminal_pack_connecting);
        if (service != null) service.restartShell();
        else TerminalActionLockService.start(this);
        updateControls();
    }

    private void showTerminalMenu() {
        String lockLabel = actionLocked ? "Desbloquear ações" : "Bloquear ações";
        String[] items = {"Limpar terminal", lockLabel, "Reiniciar sessão", "Assistente de código IA", "Copiar tudo"};
        new MaterialAlertDialogBuilder(this)
                .setItems(items, (dialog, which) -> {
                    switch (which) {
                        case 0 -> { if (service != null) service.clearOutput(); }
                        case 1 -> { if (service != null) service.toggleActionLock(); }
                        case 2 -> restartSession();
                        case 4 -> copyTranscript();
                        case 3 -> {
                            try { aiLauncher.launch(aiIntentForCurrentDirectory()); }
                            catch (Exception error) {
                                if (service != null) service.reportHostOutput("ai: " + error.getMessage());
                            }
                        }
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void updatePrompt(String directory) {
        if (promptView == null) return;
        String cwd = directory == null || directory.trim().isEmpty() ? "/root" : directory.trim();
        String path;
        if ("/root".equals(cwd)) path = "~";
        else if (cwd.startsWith("/root/")) path = "~" + cwd.substring("/root".length());
        else path = cwd;
        // Termux default prompt: green working directory, bright-white "$".
        String prompt = path + " $ ";
        SpannableStringBuilder styled = new SpannableStringBuilder(prompt);
        styled.setSpan(new ForegroundColorSpan(0xFF00CD00), 0, path.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        styled.setSpan(new ForegroundColorSpan(0xFFFFFFFF), path.length() + 1, path.length() + 2,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        promptView.setText(styled);
    }

    private void refreshModifierLabels() {
        for (TextView view : keyViews) {
            boolean active = (ctrlSticky && "CTRL".equals(view.getTag()))
                    || (altSticky && "ALT".equals(view.getTag()));
            view.setTextColor(active ? 0xFF80DEEA : 0xFFFFFFFF);
            if (active) view.setBackgroundColor(0xFF7F7F7F);
            else view.setBackgroundResource(R.drawable.terminal_key_bg);
        }
    }

    private void browseHistory(int direction) {
        if (history.isEmpty()) return;
        if (direction < 0 && historyIndex < 0) historyDraft = commandEdit.getText().toString();
        if (direction < 0) historyIndex = Math.min(historyIndex + 1, history.size() - 1);
        else historyIndex = Math.max(historyIndex - 1, -1);
        String value = historyIndex < 0 ? historyDraft : history.get(history.size() - 1 - historyIndex);
        commandEdit.setText(value);
        commandEdit.setSelection(value.length());
    }

    /** Keeps one hundred recent commands and persists them whether the shell was ready or not. */
    private void rememberCommand(String command) {
        history.add(command);
        if (history.size() > 100) history.remove(0);
        historyIndex = -1;
        historyDraft = "";
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                .putString("command_history", new org.json.JSONArray(history).toString()).apply();
    }

    private void runCommand() {
        if (actionLocked || service == null) return;
        if (sessionEnded && !shellReady) { restartSession(); return; }
        String command = commandEdit.getText() == null ? "" : commandEdit.getText().toString();
        if (commandRunning && shellReady) {
            if (service.canAcceptInput()) {
                service.sendInput(command + "\n");
                commandEdit.setText("");
                commandEdit.requestFocus();
            }
            return;
        }
        if (command.trim().isEmpty()) return;
        if (!shellReady) {
            // Service queues the command and (re)starts the shell; do not drop user input.
            rememberCommand(command);
            commandEdit.setText("");
            service.executeCommand(command);
            commandEdit.requestFocus();
            return;
        }
        rememberCommand(command);
        commandEdit.setText("");
        forceScrollToBottom = true;
        updateColumns();
        if (command.trim().matches("(?s)bot\\s+(?:start|restart|resume)\\b.*")) maybeRequestBatteryExemption();
        if (!handleAiCommand(command)) service.executeCommand(command);
        commandEdit.requestFocus();
    }

    private boolean handleAiCommand(String command) {
        java.util.List<String> args;
        try { args = io.github.abdurazaaqmohammed.plugins.ipc.PluginCommandLine.parse(command); }
        catch (IllegalArgumentException error) { return false; }
        if (args.isEmpty() || !"ai".equals(args.get(0))) return false;
        if (service != null) service.reportHostOutput("$ " + command);
        if (args.size() == 2 && ("help".equals(args.get(1)) || "--help".equals(args.get(1)))) {
            if (service != null) service.reportHostOutput("Uso: ai \"descreva a tarefa\" | ai setup | ai help. O projeto-alvo é sempre o diretório atual (pwd).");
            return true;
        }
        try {
            Intent intent = aiIntentForCurrentDirectory();
            boolean setup = args.size() == 1 || (args.size() == 2 && ("setup".equals(args.get(1)) || "config".equals(args.get(1))));
            if (!setup) {
                StringBuilder prompt = new StringBuilder();
                for (int i = 1; i < args.size(); i++) { if (prompt.length() > 0) prompt.append(' '); prompt.append(args.get(i)); }
                intent.putExtra(io.github.abdurazaaqmohammed.feature.ai.AiAssistantActivity.EXTRA_PROMPT, prompt.toString())
                        .putExtra(io.github.abdurazaaqmohammed.feature.ai.AiAssistantActivity.EXTRA_AUTORUN, true);
            }
            aiLauncher.launch(intent);
        } catch (Exception error) {
            if (service != null) service.reportHostOutput("ai: " + error.getMessage());
        }
        return true;
    }

    private Intent aiIntentForCurrentDirectory() throws java.io.IOException {
        if (service == null) throw new java.io.IOException("Sessão Debian indisponível");
        String cwd = service.getWorkingDirectory();
        java.io.File workspace;
        String safeCwd = cwd == null ? "" : cwd;
        if (safeCwd.equals("/downloads") || safeCwd.startsWith("/downloads/")) {
            // `/downloads` is an app-created guest symlink to Android shared Download.
            // Host-side mapGuestPath cannot see the PRoot /storage bind mount.
            String suffix = safeCwd.substring("/downloads".length());
            while (suffix.startsWith("/")) suffix = suffix.substring(1);
            java.io.File base = new java.io.File("/storage/emulated/0/Download");
            if (!base.isDirectory() && new java.io.File("/sdcard/Download").isDirectory()) {
                base = new java.io.File("/sdcard/Download");
            }
            java.io.File baseCanonical = base.getCanonicalFile();
            java.io.File candidate = suffix.isEmpty() ? baseCanonical : new java.io.File(baseCanonical, suffix).getCanonicalFile();
            if (!candidate.equals(baseCanonical) && !candidate.toPath().startsWith(baseCanonical.toPath())) {
                throw new java.io.IOException("O diretório atual não está disponível para o app: " + cwd);
            }
            workspace = candidate;
        } else if (safeCwd.equals("/storage") || safeCwd.startsWith("/storage/")
                || safeCwd.equals("/sdcard") || safeCwd.startsWith("/sdcard/")) {
            workspace = new java.io.File(safeCwd).getCanonicalFile();
        } else {
            workspace = DebianRootfsManager.mapGuestPath(this, cwd);
        }
        if (!workspace.isDirectory()) throw new java.io.IOException("O diretório atual não está disponível para o app: " + cwd);
        return new Intent(this, io.github.abdurazaaqmohammed.feature.ai.AiAssistantActivity.class)
                .putExtra(io.github.abdurazaaqmohammed.feature.ai.AiAssistantActivity.EXTRA_WORKSPACE, workspace.getAbsolutePath())
                .putExtra(io.github.abdurazaaqmohammed.feature.ai.AiAssistantActivity.EXTRA_GUEST_CWD, cwd);
    }

    private void completeCommand() {
        if (service == null || !shellReady || commandRunning || actionLocked) return;
        String original = commandEdit.getText().toString();
        int cursor = commandEdit.getSelectionStart();
        if (cursor < 0 || cursor != commandEdit.getSelectionEnd()) return;
        TerminalCompletion.Word word = TerminalCompletion.word(original, cursor);
        if (word == null) return;
        service.complete(word.prefix(), word.command(), candidates -> {
            if (isDestroyed() || !original.equals(commandEdit.getText().toString())
                    || cursor != commandEdit.getSelectionStart() || candidates.isEmpty()) return;
            String prefix = TerminalCompletion.commonPrefix(candidates);
            if (candidates.size() == 1 || prefix.length() > word.prefix().length()) {
                String replacement = TerminalCompletion.escape(prefix);
                if (candidates.size() == 1 && !prefix.endsWith("/")) replacement += " ";
                commandEdit.getText().replace(word.start(), cursor, replacement);
                commandEdit.setSelection(word.start() + replacement.length());
            } else if (service != null) service.reportHostOutput(String.join("  ", candidates));
        });
    }

    private void hideKeyboard() {
        android.view.inputmethod.InputMethodManager imm =
                (android.view.inputmethod.InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
        if (imm != null && commandEdit != null) imm.hideSoftInputFromWindow(commandEdit.getWindowToken(), 0);
    }

    private void updateControls() {
        boolean canSendInput = commandRunning && service != null && service.canAcceptInput();
        boolean enabled = service != null && !actionLocked && ((shellReady && (!commandRunning || canSendInput)) || !shellReady);
        if (commandEdit != null) {
            commandEdit.setEnabled(true);
            commandEdit.setHint("");
        }
        if (runButton != null) runButton.setEnabled(enabled);
        if (promptView != null) promptView.setVisibility(commandRunning && shellReady ? View.GONE : View.VISIBLE);
        if (lockButton != null) {
            lockButton.setIconResource(actionLocked ? R.drawable.lock_open_24px : R.drawable.lock_24px);
            lockButton.setContentDescription(getString(actionLocked
                    ? R.string.terminal_pack_unlock : R.string.terminal_pack_action_lock));
        }
        if (restartButton != null) {
            restartButton.setVisibility(sessionEnded ? View.VISIBLE : View.GONE);
            restartButton.setEnabled(!actionLocked);
            restartButton.setAlpha(actionLocked ? 0.35f : 1f);
        }
        refreshChips();
        for (TextView view : keyViews) {
            boolean scrollKey = "PGUP".equals(view.getTag()) || "PGDN".equals(view.getTag());
            boolean keyEnabled = service != null && shellReady && !actionLocked
                    && (!commandRunning || canSendInput || scrollKey);
            view.setEnabled(keyEnabled);
            view.setAlpha(keyEnabled ? 1f : 0.5f);
        }
    }

    @Override
    public void onOutput(String text) {
        if (text == null || outputView == null || outputScroll == null
                || isFinishing() || (Build.VERSION.SDK_INT >= 17 && isDestroyed())) return;
        if ("\u0000CLEAR\u0000".equals(text)) {
            screen.reset();
            renderHandler.removeCallbacks(renderRunnable);
            renderScheduled = false;
            followOutput = true;
            outputView.setText("");
            outputScroll.scrollTo(0, 0);
            return;
        }
        screen.write(text);
        // Chatty programs emit hundreds of chunks per second: coalesce them into one frame.
        if (!renderScheduled) {
            renderScheduled = true;
            renderHandler.postDelayed(renderRunnable, 64);
        }
    }

    private void renderTerminal() {
        renderScheduled = false;
        if (outputView == null || outputScroll == null
                || isFinishing() || (Build.VERSION.SDK_INT >= 17 && isDestroyed())) return;
        // Do not destroy a text selection the user is making; draw once it is dismissed.
        if (outputView.hasSelection()) {
            renderScheduled = true;
            renderHandler.postDelayed(renderRunnable, 250);
            return;
        }
        boolean follow = forceScrollToBottom || followOutput;
        forceScrollToBottom = false;
        followOutput = follow;
        preserveViewport();
        outputView.setText(buildTranscript());
        if (follow) {
            scrollToEndAfterLayout();
        } else {
            restoreViewportBeforeDraw();
        }
    }

    private int viewportOffset;
    private int viewportDelta;
    private int viewportY;
    private boolean viewportValid;
    private boolean viewportPending;
    private android.view.ViewTreeObserver.OnPreDrawListener viewportListener;

    /** Character anchor survives reflow; a pixel offset alone cannot survive font/width changes. */
    private void recordViewport() {
        if (outputScroll == null || outputView == null) return;
        android.text.Layout layout = outputView.getLayout();
        viewportY = outputScroll.getScrollY();
        if (layout == null || outputView.length() == 0) return;
        int y = viewportY - outputTop() - outputView.getTotalPaddingTop();
        int line = layout.getLineForVertical(Math.max(0, y));
        viewportOffset = layout.getLineStart(line);
        viewportDelta = y - layout.getLineTop(line);
        viewportValid = true;
    }

    private int outputTop() {
        int top = 0;
        View current = outputView;
        while (current != outputScroll && current.getParent() instanceof View) {
            top += current.getTop();
            current = (View) current.getParent();
        }
        return top;
    }

    private void scrollViewportBy(int delta) {
        outputScroll.scrollBy(0, delta);
        followOutput = isScrolledNearBottom();
        viewportPending = false;
        recordViewport();
        findViewById(R.id.terminal_pack_bottom).setVisibility(followOutput ? View.GONE : View.VISIBLE);
    }

    private void preserveViewport() {
        if (!viewportPending) recordViewport();
        viewportPending = true;
    }

    /** One pre-draw callback handles IME, output and font updates together. */
    private void restoreViewportBeforeDraw() {
        if (outputScroll == null || viewportListener != null || isFinishing() || isDestroyed()) return;
        viewportListener = () -> {
            outputScroll.getViewTreeObserver().removeOnPreDrawListener(viewportListener);
            viewportListener = null;
            // A recreated Activity waits for the service's transcript replay before resolving its anchor.
            if (!followOutput && viewportValid && outputView.length() == 0) return true;
            View content = outputScroll.getChildAt(0);
            int max = content == null ? 0 : Math.max(0,
                    content.getHeight() + outputScroll.getPaddingTop() + outputScroll.getPaddingBottom()
                            - outputScroll.getHeight());
            int target = viewportY;
            android.text.Layout layout = outputView.getLayout();
            if (viewportValid && layout != null) {
                int line = layout.getLineForOffset(Math.min(viewportOffset, outputView.length()));
                target = outputTop() + outputView.getTotalPaddingTop()
                        + layout.getLineTop(line) + viewportDelta;
            }
            outputScroll.scrollTo(0, TerminalViewportMath.scrollTarget(followOutput, target, max));
            viewportPending = false;
            recordViewport();
            return true;
        };
        outputScroll.getViewTreeObserver().addOnPreDrawListener(viewportListener);
        outputScroll.invalidate();
    }

    /** No fullScroll, smoothScroll, focus transfer or translations. */
    private void scrollToEndAfterLayout() {
        restoreViewportBeforeDraw();
    }

    @Override
    protected void onSaveInstanceState(@NonNull Bundle outState) {
        if (!viewportPending) recordViewport();
        outState.putBoolean("ui_follow_output", followOutput);
        outState.putInt("ui_viewport_offset", viewportOffset);
        outState.putInt("ui_viewport_delta", viewportDelta);
        outState.putInt("ui_viewport_y", viewportY);
        outState.putString("ui_command_draft", commandEdit.getText() == null ? "" : commandEdit.getText().toString());
        outState.putInt("ui_command_cursor", Math.max(0, commandEdit.getSelectionStart()));
        super.onSaveInstanceState(outState);
    }

    private boolean isScrolledNearBottom() {
        View content = outputScroll.getChildAt(0);
        if (content == null) return true;
        int distance = content.getBottom() - (outputScroll.getScrollY() + outputScroll.getHeight());
        return distance <= Math.round(48 * getResources().getDisplayMetrics().density);
    }

    private SpannableStringBuilder buildTranscript() {
        SpannableStringBuilder out = new SpannableStringBuilder();
        int count = screen.lines.size();
        while (count > 0 && screen.lines.get(count - 1).text.length() == 0) count--;
        for (int row = 0; row < count; row++) {
            TerminalScreen.Line line = screen.lines.get(row);
            if (row > 0) out.append('\n');
            int start = out.length();
            out.append(line.text);
            int length = line.text.length();
            for (int from = 0, i = 1; i <= length; i++) {
                if (i < length && line.fg[i] == line.fg[from] && line.bg[i] == line.bg[from]
                        && line.bold[i] == line.bold[from]) continue;
                if (line.fg[from] != 0) span(out, new ForegroundColorSpan(line.fg[from]), start + from, start + i);
                if (line.bg[from] != 0) span(out, new BackgroundColorSpan(line.bg[from]), start + from, start + i);
                if (line.bold[from]) span(out, new StyleSpan(Typeface.BOLD), start + from, start + i);
                from = i;
            }
            fitQrCodeLine(out, line.text.toString(), start);
        }
        return out;
    }

    private static void span(SpannableStringBuilder out, Object what, int start, int end) {
        out.setSpan(what, start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
    }

    /** Tells the PTY how wide the console really is, so progress bars do not wrap. */
    private void updateColumns() {
        if (service == null || outputView == null) return;
        int available = outputView.getWidth() - outputView.getPaddingLeft() - outputView.getPaddingRight();
        float cell = outputView.getPaint().measureText("M");
        if (available > 0 && cell > 0) service.setColumns((int) (available / cell));
    }

    /**
     * WhatsApp/Telegram bot libraries print login QR codes as block characters or coloured spaces.
     * Shrink each QR row to fit the width and remove the gap between rows so it can be scanned.
     */
    private void fitQrCodeLine(SpannableStringBuilder out, String line, int start) {
        int end = start + line.length();
        if (!isQrCodeLine(out, line, start, end)) return;
        int available = outputView.getWidth() - outputView.getPaddingLeft() - outputView.getPaddingRight();
        if (available <= 0) available = getResources().getDisplayMetrics().widthPixels;
        float width = outputView.getPaint().measureText(line);
        if (width > 0) span(out, new RelativeSizeSpan(Math.min(1f, (available - 2f) / width)), start, end);
        span(out, new TightLineSpan(Math.round(outputView.getLineSpacingExtra())), start, end);
    }

    private boolean isQrCodeLine(SpannableStringBuilder out, String line, int start, int end) {
        if (line.length() < 17) return false;
        int blocks = 0;
        boolean onlySpaces = true;
        for (int i = 0; i < line.length(); i++) {
            char ch = line.charAt(i);
            if (ch == '\u2588' || ch == '\u2580' || ch == '\u2584' || ch == '\u258C' || ch == '\u2590') {
                blocks++;
                onlySpaces = false;
            } else if (ch != ' ' && ch != '\u00A0') {
                return false;
            }
        }
        if (blocks >= 6) return true;
        // qrcode-terminal's large mode draws modules as spaces with ANSI background colours.
        return onlySpaces && line.length() >= 34
                && out.getSpans(start, end, BackgroundColorSpan.class).length > 0;
    }

    /** Removes the transcript's extra line spacing so QR rows touch, as scanners expect. */
    private static final class TightLineSpan implements LineHeightSpan {
        private final int extra;

        TightLineSpan(int extra) { this.extra = extra; }

        @Override
        public void chooseHeight(CharSequence text, int start, int end, int spanstartv, int lineHeight,
                                 android.graphics.Paint.FontMetricsInt fm) {
            if (extra <= 0) return;
            fm.descent -= extra;
            fm.bottom -= extra;
        }
    }

    @Override
    public void onState(boolean running, String directory, Integer exitCode, boolean locked) {
        commandRunning = running;
        actionLocked = locked;
        shellReady = service != null && service.isShellReady();
        updatePrompt(directory);
        View dot = findViewById(R.id.terminal_pack_dot);
        // Keep the circular drawable; tint it rather than replacing it with a square.
        ViewCompat.setBackgroundTintList(dot, android.content.res.ColorStateList.valueOf(
                !shellReady ? 0xFF999999 : running ? ACCENT_TERMUX
                : exitCode != null && exitCode != 0 ? 0xFFEF5350 : 0xFFA9A9A9));
        if (shellReady) sessionEnded = false;
        if (shellReady && commandEdit != null && !commandRunning && initialCommand != null && !initialCommand.trim().isEmpty()) {
            String command = initialCommand;
            initialCommand = null;
            commandEdit.setText(command);
            commandEdit.setSelection(command.length());
            commandEdit.post(this::runCommand);
        }
        if (statusView != null) {
            if (locked) statusView.setText(getString(R.string.terminal_pack_status_locked, directory));
            else if (running) statusView.setText(getString(R.string.terminal_pack_status_running, directory));
            else if (shellReady && exitCode != null) {
                statusView.setText(getString(R.string.terminal_pack_status_exit, exitCode, directory));
            } else if (shellReady) {
                statusView.setText(getString(R.string.terminal_pack_status_ready, directory));
            } else if (!sessionEnded) {
                statusView.setText(R.string.terminal_pack_connecting);
            }
            if (shellReady && service != null) {
                statusView.append(service.isPtyAvailable() ? " · PTY" : " · básico");
            }
        }
        updateControls();
    }

    @Override
    public void onShellEnded() {
        shellReady = false;
        commandRunning = false;
        // Keep controls usable; service auto-restarts once. Show restart if it stays down.
        sessionEnded = true;
        ViewCompat.setBackgroundTintList(findViewById(R.id.terminal_pack_dot),
                android.content.res.ColorStateList.valueOf(0xFFF85149));
        statusView.setText(R.string.terminal_pack_shell_ended);
        updateControls();
        statusView.postDelayed(() -> {
            if (!sessionEnded || shellReady) return;
            TerminalActionLockService.start(this);
            statusView.setText(R.string.terminal_pack_connecting);
        }, 800);
    }

    @Override
    public void onSessionStopped() {
        sessionEnded = true;
        shellReady = false;
        commandRunning = false;
        finish();
    }

    /**
     * Battery optimisation (Doze, app standby) can freeze a background bot even with a foreground
     * service. Ask once, at the moment the user starts a bot, to exempt the app.
     */
    private void maybeRequestBatteryExemption() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return;
        android.os.PowerManager power = (android.os.PowerManager) getSystemService(Context.POWER_SERVICE);
        if (power == null || power.isIgnoringBatteryOptimizations(getPackageName())) return;
        android.content.SharedPreferences prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        if (prefs.getBoolean(PREF_BATTERY_PROMPT, false)) return;
        prefs.edit().putBoolean(PREF_BATTERY_PROMPT, true).apply();
        new MaterialAlertDialogBuilder(this)
                .setTitle("Manter bots ativos")
                .setMessage("Para o bot continuar conectado com a tela desligada, permita que o app "
                        + "ignore a otimização de bateria. Sem isso, o Android pode pausar o bot.")
                .setPositiveButton("Permitir", (dialog, which) -> openBatteryExemptionSettings())
                .setNegativeButton("Agora não", null)
                .show();
    }

    private void openBatteryExemptionSettings() {
        try {
            startActivity(new Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    android.net.Uri.parse("package:" + getPackageName())));
        } catch (RuntimeException direct) {
            try {
                startActivity(new Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
            } catch (RuntimeException ignored) {
                Toast.makeText(this, "Abra as configurações de bateria do app manualmente.", Toast.LENGTH_LONG).show();
            }
        }
    }

    private void showPermissionSettingsHint() {
        Toast.makeText(this, R.string.terminal_pack_notifications_disabled, Toast.LENGTH_LONG).show();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions,
                                           @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQUEST_NOTIFICATIONS && (grantResults.length == 0
                || grantResults[0] != PackageManager.PERMISSION_GRANTED)) showPermissionSettingsHint();
    }

    @Override
    protected void onDestroy() {
        renderHandler.removeCallbacks(renderRunnable);
        if (service != null) service.setListener(null);
        if (bound) {
            try { unbindService(connection); } catch (IllegalArgumentException ignored) { }
            bound = false;
        }
        if (viewportListener != null && outputScroll != null
                && outputScroll.getViewTreeObserver().isAlive()) {
            outputScroll.getViewTreeObserver().removeOnPreDrawListener(viewportListener);
            viewportListener = null;
        }
        super.onDestroy();
    }
}
