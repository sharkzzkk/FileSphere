package io.github.abdurazaaqmohammed.feature.ai;

import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.text.InputType;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.animation.AlphaAnimation;
import android.view.animation.Animation;
import android.view.inputmethod.EditorInfo;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;

import androidx.annotation.Nullable;

import java.io.File;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

import io.github.abdurazaaqmohammed.ui.common.base.BaseActivity;

/**
 * TUI-style coding assistant inspired by OpenCode.
 * Black canvas, centered logo when idle, monospace transcript, bottom prompt bar.
 * Config (provider / key / model / workspace) lives in a settings dialog.
 */
public final class AiAssistantActivity extends BaseActivity {
    public static final String EXTRA_WORKSPACE = "ai_workspace";
    public static final String EXTRA_PROMPT = "ai_prompt";
    public static final String EXTRA_AUTORUN = "ai_autorun";
    public static final String EXTRA_GUEST_CWD = "ai_guest_cwd";
    public static final String EXTRA_RESULT = "ai_transcript";

    // Monochrome TUI palette: the content, not decoration, is the focus.
    private static final int BG = 0xff000000;
    private static final int PANEL = 0xff090909;
    private static final int BAR = 0xff000000;
    private static final int BORDER = 0xff2b2b2b;
    private static final int FG = 0xfff5f5f5;
    private static final int DIM = 0xff8a8a8a;
    private static final int ACCENT = 0xffffffff;
    private static final int USER_BUBBLE = 0xff151515;
    private static final int AI_BUBBLE = 0xff080808;
    private static final int SYSTEM_BUBBLE = 0xff101010;

    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final AiProvider[] providers = AiProvider.PRESETS.toArray(new AiProvider[0]);

    private TextView statusLine;
    private TextView workspaceLine;
    private ScrollView transcriptScroll;
    private LinearLayout messagesContainer;
    private EditText promptInput;
    private LinearLayout idleCenter;
    private TextView currentAssistantMessage;
    private TextView activityIndicator;
    private final StringBuilder conversationTranscript = new StringBuilder();
    private int lastAgentResponseStart;
    private AiCredentialStore credentialStore;

    // Settings state (loaded / saved, not always on screen)
    private String cfgProviderId = "openrouter";
    private String cfgUrl = "";
    private String cfgKey = "";
    private String cfgModel = "";
    private String cfgWorkspace = "";

    @Override
    protected void onCreate(@Nullable Bundle state) {
        super.onCreate(state);
        credentialStore = new AiCredentialStore(this);
        setTitle("XFM AI");
        if (getSupportActionBar() != null) getSupportActionBar().hide();
        getWindow().setStatusBarColor(Color.BLACK);
        getWindow().setNavigationBarColor(Color.BLACK);
        getWindow().setFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN,
                WindowManager.LayoutParams.FLAG_FULLSCREEN);
        loadSettings();

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);
        root.setLayoutParams(new ViewGroup.LayoutParams(-1, -1));

        LinearLayout topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setPadding(dp(18), dp(12), dp(12), dp(12));
        topBar.setBackgroundColor(BAR);

        LinearLayout brand = new LinearLayout(this);
        brand.setOrientation(LinearLayout.VERTICAL);
        brand.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = new TextView(this);
        title.setText("XFM AI  /  CODE AGENT");
        title.setTextColor(FG);
        title.setTextSize(14);
        title.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        brand.addView(title);
        statusLine = new TextView(this);
        statusLine.setTextColor(DIM);
        statusLine.setTextSize(11);
        statusLine.setSingleLine(true);
        statusLine.setEllipsize(android.text.TextUtils.TruncateAt.END);
        refreshStatusLine();
        brand.addView(statusLine);
        topBar.addView(brand, new LinearLayout.LayoutParams(0, -2, 1f));

        ImageButton settingsBtn = new ImageButton(this);
        settingsBtn.setImageResource(android.R.drawable.ic_menu_preferences);
        settingsBtn.setBackground(makeRounded(0xff111111, dp(7)));
        settingsBtn.setColorFilter(FG);
        settingsBtn.setContentDescription("Configurações da IA");
        settingsBtn.setPadding(dp(9), dp(7), dp(9), dp(7));
        settingsBtn.setOnClickListener(v -> showSettingsDialog());
        topBar.addView(settingsBtn, new LinearLayout.LayoutParams(dp(42), dp(42)));
        root.addView(topBar, new LinearLayout.LayoutParams(-1, -2));

        View divider = new View(this);
        divider.setBackgroundColor(BORDER);
        root.addView(divider, new LinearLayout.LayoutParams(-1, dp(1)));

        LinearLayout workspaceBar = new LinearLayout(this);
        workspaceBar.setOrientation(LinearLayout.HORIZONTAL);
        workspaceBar.setGravity(Gravity.CENTER_VERTICAL);
        workspaceBar.setPadding(dp(18), dp(8), dp(18), dp(8));
        workspaceBar.setBackgroundColor(0xff0e1621);
        TextView workspaceIcon = new TextView(this);
        workspaceIcon.setText("◆");
        workspaceIcon.setTextColor(ACCENT);
        workspaceIcon.setTextSize(13);
        workspaceBar.addView(workspaceIcon);
        workspaceLine = new TextView(this);
        workspaceLine.setTextColor(DIM);
        workspaceLine.setTextSize(11);
        workspaceLine.setSingleLine(true);
        workspaceLine.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        workspaceLine.setPadding(dp(8), 0, 0, 0);
        workspaceBar.addView(workspaceLine, new LinearLayout.LayoutParams(0, -2, 1f));
        root.addView(workspaceBar, new LinearLayout.LayoutParams(-1, -2));
        refreshWorkspaceLine();

        FrameLayout stage = new FrameLayout(this);
        stage.setBackgroundColor(BG);
        transcriptScroll = new ScrollView(this);
        transcriptScroll.setFillViewport(true);
        transcriptScroll.setClipToPadding(false);
        transcriptScroll.setVerticalScrollBarEnabled(true);
        transcriptScroll.setBackgroundColor(BG);
        messagesContainer = new LinearLayout(this);
        messagesContainer.setOrientation(LinearLayout.VERTICAL);
        messagesContainer.setPadding(dp(16), dp(18), dp(16), dp(24));
        transcriptScroll.addView(messagesContainer, new ScrollView.LayoutParams(-1, -2));
        stage.addView(transcriptScroll, new FrameLayout.LayoutParams(-1, -1));

        idleCenter = new LinearLayout(this);
        idleCenter.setOrientation(LinearLayout.VERTICAL);
        idleCenter.setGravity(Gravity.CENTER);
        idleCenter.setPadding(dp(22), dp(18), dp(22), dp(18));
        idleCenter.setBackgroundColor(BG);
        TextView mark = new TextView(this);
        mark.setText("XFM AI");
        mark.setTextColor(FG);
        mark.setTextSize(30);
        mark.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        mark.setGravity(Gravity.CENTER);
        idleCenter.addView(mark);
        TextView welcome = new TextView(this);
        welcome.setText("Seu assistente de desenvolvimento");
        welcome.setTextColor(DIM);
        welcome.setTextSize(14);
        welcome.setGravity(Gravity.CENTER);
        welcome.setPadding(0, dp(5), 0, dp(4));
        idleCenter.addView(welcome);
        TextView scope = new TextView(this);
        scope.setText("Analisa arquivos e executa comandos somente com sua aprovação.");
        scope.setTextColor(DIM);
        scope.setTextSize(12);
        scope.setGravity(Gravity.CENTER);
        scope.setPadding(dp(12), dp(3), dp(12), dp(20));
        idleCenter.addView(scope);
        addSuggestion(idleCenter, "Explique este projeto", "Explique a estrutura deste projeto e os principais pontos de entrada.");
        addSuggestion(idleCenter, "Encontre possíveis bugs", "Analise o projeto em busca de bugs prováveis e explique como reproduzi-los.");
        addSuggestion(idleCenter, "Revise o código", "Faça uma revisão técnica do código e liste melhorias prioritárias.");
        stage.addView(idleCenter, new FrameLayout.LayoutParams(-1, -1));
        root.addView(stage, new LinearLayout.LayoutParams(-1, 0, 1f));

        View inputDivider = new View(this);
        inputDivider.setBackgroundColor(BORDER);
        root.addView(inputDivider, new LinearLayout.LayoutParams(-1, dp(1)));

        LinearLayout inputPanel = new LinearLayout(this);
        inputPanel.setOrientation(LinearLayout.VERTICAL);
        inputPanel.setPadding(dp(14), dp(10), dp(14), dp(10));
        inputPanel.setBackgroundColor(PANEL);

        LinearLayout compose = new LinearLayout(this);
        compose.setOrientation(LinearLayout.HORIZONTAL);
        compose.setGravity(Gravity.CENTER_VERTICAL);
        compose.setPadding(dp(12), dp(6), dp(7), dp(6));
        compose.setBackground(makeRounded(0xff0b0b0b, dp(7)));
        promptInput = new EditText(this);
        promptInput.setBackgroundColor(Color.TRANSPARENT);
        promptInput.setTextColor(FG);
        promptInput.setHintTextColor(0xff718198);
        promptInput.setHint("Escreva sua mensagem…");
        promptInput.setTextSize(14);
        promptInput.setTypeface(Typeface.DEFAULT);
        promptInput.setMinLines(1);
        promptInput.setMaxLines(5);
        promptInput.setPadding(0, dp(7), dp(8), dp(7));
        promptInput.setImeOptions(EditorInfo.IME_ACTION_SEND);
        promptInput.setRawInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        promptInput.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_SEND
                    || (event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER && event.getAction() == KeyEvent.ACTION_DOWN && !event.isShiftPressed())) {
                submit();
                return true;
            }
            return false;
        });
        compose.addView(promptInput, new LinearLayout.LayoutParams(0, -2, 1f));
        Button sendBtn = new Button(this);
        sendBtn.setText("↑");
        sendBtn.setContentDescription("Enviar mensagem");
        sendBtn.setTextColor(Color.WHITE);
        sendBtn.setTextSize(12);
        sendBtn.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        sendBtn.setAllCaps(false);
        sendBtn.setMinWidth(0);
        sendBtn.setMinimumWidth(0);
        sendBtn.setPadding(dp(14), dp(3), dp(14), dp(3));
        sendBtn.setBackground(makeRounded(0xff202020, dp(7)));
        sendBtn.setOnClickListener(v -> submit());
        compose.addView(sendBtn, new LinearLayout.LayoutParams(-2, dp(40)));
        inputPanel.addView(compose, new LinearLayout.LayoutParams(-1, -2));
        TextView shortcuts = new TextView(this);
        shortcuts.setText("ENTER enviar   ·   SHIFT+ENTER nova linha   ·   CONFIG");
        shortcuts.setTextColor(0xff718198);
        shortcuts.setTextSize(10);
        shortcuts.setPadding(dp(4), dp(7), dp(4), 0);
        inputPanel.addView(shortcuts);
        root.addView(inputPanel, new LinearLayout.LayoutParams(-1, -2));

        setContentView(root);

        String inheritedWorkspace = getIntent().getStringExtra(EXTRA_WORKSPACE);
        if (inheritedWorkspace != null && !inheritedWorkspace.isEmpty()) {
            cfgWorkspace = inheritedWorkspace;
            persistSettings();
        }
        refreshWorkspaceLine();
        String initialPrompt = getIntent().getStringExtra(EXTRA_PROMPT);
        if (initialPrompt != null) {
            promptInput.setText(initialPrompt);
            if (getIntent().getBooleanExtra(EXTRA_AUTORUN, false)) promptInput.post(this::submit);
        }
        updateIdleVisibility();
    }

    private void addSuggestion(LinearLayout parent, String title, String prompt) {
        TextView chip = new TextView(this);
        chip.setText("[ " + title + " ]");
        chip.setTextColor(FG);
        chip.setTextSize(13);
        chip.setGravity(Gravity.CENTER_VERTICAL);
        chip.setPadding(dp(15), dp(12), dp(15), dp(12));
        chip.setBackground(makeRounded(0xff111111, dp(6)));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.leftMargin = dp(8);
        lp.rightMargin = dp(8);
        lp.topMargin = dp(5);
        lp.bottomMargin = dp(5);
        parent.addView(chip, lp);
        chip.setOnClickListener(v -> {
            promptInput.setText(prompt);
            promptInput.setSelection(promptInput.length());
            promptInput.requestFocus();
        });
    }

    private GradientDrawable makeRounded(int color, int radius) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(color);
        drawable.setCornerRadius(radius);
        drawable.setStroke(dp(1), BORDER);
        return drawable;
    }

    private Animation pulseAnimation() {
        AlphaAnimation pulse = new AlphaAnimation(0.42f, 1f);
        pulse.setDuration(720L);
        pulse.setRepeatMode(Animation.REVERSE);
        pulse.setRepeatCount(Animation.INFINITE);
        return pulse;
    }

    private void showActivityIndicator() {
        if (activityIndicator != null) return;
        activityIndicator = messageText("· THINKING", DIM, true);
        activityIndicator.setTextSize(12);
        activityIndicator.setTypeface(Typeface.MONOSPACE);
        activityIndicator.startAnimation(pulseAnimation());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(10);
        lp.bottomMargin = dp(10);
        messagesContainer.addView(activityIndicator, lp);
        scrollBottom();
    }

    private void hideActivityIndicator() {
        if (activityIndicator == null) return;
        activityIndicator.clearAnimation();
        messagesContainer.removeView(activityIndicator);
        activityIndicator = null;
    }

    private void refreshStatusLine() {
        AiProvider p = AiProvider.byId(cfgProviderId);
        String model = cfgModel == null || cfgModel.isEmpty() ? "modelo não configurado" : cfgModel;
        if (statusLine != null) statusLine.setText(p.label + "  ·  " + model);
    }

    private void refreshWorkspaceLine() {
        if (workspaceLine != null) workspaceLine.setText("Workspace  ·  " + (cfgWorkspace == null || cfgWorkspace.isEmpty() ? "não definido" : cfgWorkspace));
    }

    private void updateIdleVisibility() {
        boolean empty = conversationTranscript.length() == 0;
        idleCenter.setVisibility(empty ? View.VISIBLE : View.GONE);
        transcriptScroll.setVisibility(empty ? View.INVISIBLE : View.VISIBLE);
    }

    private void loadSettings() {
        android.content.SharedPreferences prefs = getSharedPreferences("ai_assistant_private", MODE_PRIVATE);
        cfgProviderId = prefs.getString("provider", "openrouter");
        AiProvider p = AiProvider.byId(cfgProviderId);
        cfgUrl = prefs.getString("url", p.baseUrl);
        cfgKey = credentialStore.get("api_key_" + cfgProviderId);
        cfgModel = prefs.getString("model", "");
        cfgWorkspace = prefs.getString("workspace", getFilesDir().getAbsolutePath());
    }

    private void persistSettings() {
        try {
            credentialStore.put("api_key_" + cfgProviderId, cfgKey == null ? "" : cfgKey);
        } catch (RuntimeException e) {
            // keep going; surface later if user tries to run
        }
        getSharedPreferences("ai_assistant_private", MODE_PRIVATE).edit()
                .putString("provider", cfgProviderId)
                .putString("url", cfgUrl)
                .putString("model", cfgModel)
                .putString("workspace", cfgWorkspace)
                .apply();
        refreshStatusLine();
        refreshWorkspaceLine();
    }

    private void showSettingsDialog() {
        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(dp(20), dp(12), dp(20), dp(8));
        form.setBackgroundColor(PANEL);

        Spinner providerSpinner = new Spinner(this);
        String[] names = new String[providers.length];
        int selected = 0;
        for (int i = 0; i < providers.length; i++) {
            names[i] = providers[i].label;
            if (providers[i].id.equals(cfgProviderId)) selected = i;
        }
        ArrayAdapter<String> adapter = new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, names);
        providerSpinner.setAdapter(adapter);
        providerSpinner.setSelection(selected);
        form.addView(labelView("Provedor", DIM));
        form.addView(providerSpinner);

        EditText urlInput = field("URL base da API");
        urlInput.setText(cfgUrl);
        form.addView(labelView("Endpoint", DIM));
        form.addView(urlInput);

        EditText keyInput = field("Chave de API");
        keyInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        keyInput.setText(cfgKey);
        form.addView(labelView("Chave de API (cifrada no dispositivo)", DIM));
        form.addView(keyInput);

        EditText modelInput = field("ID do modelo");
        modelInput.setText(cfgModel);
        form.addView(labelView("Modelo", DIM));
        form.addView(modelInput);

        EditText workspaceInput = field("Caminho do workspace");
        workspaceInput.setText(cfgWorkspace);
        form.addView(labelView("Workspace", DIM));
        form.addView(workspaceInput);

        providerSpinner.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(android.widget.AdapterView<?> parent, View view, int position, long id) {
                AiProvider p = providers[position];
                if (!p.baseUrl.isEmpty()) urlInput.setText(p.baseUrl);
                keyInput.setText(credentialStore.get("api_key_" + p.id));
            }
            @Override public void onNothingSelected(android.widget.AdapterView<?> parent) { }
        });

        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Configuração")
                .setView(form)
                .setPositiveButton("Salvar", (d, w) -> {
                    AiProvider p = providers[providerSpinner.getSelectedItemPosition()];
                    cfgProviderId = p.id;
                    cfgUrl = text(urlInput).trim();
                    cfgKey = text(keyInput);
                    cfgModel = text(modelInput).trim();
                    cfgWorkspace = text(workspaceInput).trim();
                    if (cfgUrl.isEmpty() || cfgModel.isEmpty() || cfgWorkspace.isEmpty()) {
                        appendSystem("Informe URL, modelo e workspace.");
                        return;
                    }
                    try {
                        credentialStore.put("api_key_" + cfgProviderId, cfgKey);
                    } catch (RuntimeException e) {
                        appendSystem(e.getMessage() == null ? "Falha ao cifrar chave" : e.getMessage());
                        return;
                    }
                    persistSettings();
                    refreshWorkspaceLine();
                    appendSystem("Configuração salva.");
                })
                .setNegativeButton("Cancelar", null)
                .show();
    }

    private void submit() {
        String prompt = text(promptInput).trim();
        if (prompt.isEmpty()) return;

        if (cfgUrl.isEmpty() || cfgModel.isEmpty() || cfgWorkspace.isEmpty()) {
            appendSystem("Configure provedor, modelo e workspace (ícone de engrenagem).");
            showSettingsDialog();
            return;
        }

        promptInput.setText("");
        currentAssistantMessage = null;
        appendUser(prompt);
        showActivityIndicator();
        statusLine.startAnimation(pulseAnimation());
        lastAgentResponseStart = conversationTranscript.length();
        updateIdleVisibility();

        final String path = cfgWorkspace;
        final String guestCwd = getIntent().getStringExtra(EXTRA_GUEST_CWD);
        final AiProvider provider = AiProvider.byId(cfgProviderId);
        final String url = cfgUrl;
        final String key = cfgKey;
        final String model = cfgModel;

        worker.execute(() -> {
            try {
                runOnUiThread(() -> statusLine.setText("running…  ·  " + model));
                new AiCodeAgent(
                        new File(path),
                        provider,
                        url,
                        key,
                        model,
                        new AiCodeAgent.Output() {
                            @Override public void append(String text) {
                                runOnUiThread(() -> appendAgent(text));
                            }
                            @Override public boolean confirm(String title, String details) {
                                CountDownLatch latch = new CountDownLatch(1);
                                AtomicBoolean ok = new AtomicBoolean(false);
                                runOnUiThread(() -> new AlertDialog.Builder(AiAssistantActivity.this)
                                        .setTitle(title)
                                        .setMessage(details)
                                        .setPositiveButton("Permitir", (d, w) -> { ok.set(true); latch.countDown(); })
                                        .setNegativeButton("Negar", (d, w) -> latch.countDown())
                                        .setCancelable(false)
                                        .show());
                                try { latch.await(); } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
                                return ok.get();
                            }
                        },
                        guestCwd == null ? null : new AiDebianCommandRunner(AiAssistantActivity.this, guestCwd),
                        guestCwd == null ? path : guestCwd
                ).run(prompt);
                runOnUiThread(() -> {
                    refreshStatusLine();
                    currentAssistantMessage = null;
                    finishTerminalRequestIfNeeded();
                });
            } catch (Exception e) {
                runOnUiThread(() -> {
                    appendSystem("[Erro] " + safeMessage(e));
                    refreshStatusLine();
                    currentAssistantMessage = null;
                    finishTerminalRequestIfNeeded();
                });
            }
        });
    }

    private void finishTerminalRequestIfNeeded() {
        if (statusLine != null) statusLine.clearAnimation();
        hideActivityIndicator();
        if (!getIntent().getBooleanExtra(EXTRA_AUTORUN, false)) return;
        String conversation = conversationTranscript.length() >= lastAgentResponseStart
                ? conversationTranscript.substring(lastAgentResponseStart).trim()
                : conversationTranscript.toString().trim();
        Intent result = new Intent().putExtra(EXTRA_RESULT, conversation);
        setResult(RESULT_OK, result);
        finish();
    }

    private void appendUser(String value) {
        conversationTranscript.append("› ").append(value).append('\n');
        LinearLayout bubble = createMessageBubble("VOCÊ", USER_BUBBLE, Gravity.END);
        TextView body = messageText(value, FG, false);
        bubble.addView(body);
        scrollBottom();
        updateIdleVisibility();
    }

    private void appendAgent(String value) {
        hideActivityIndicator();
        String normalized = normalizeAiText(value);
        if (normalized.isEmpty()) return;
        conversationTranscript.append(normalized);
        if (currentAssistantMessage == null) {
            LinearLayout bubble = createMessageBubble("XFM AI", AI_BUBBLE, Gravity.START);
            currentAssistantMessage = messageText("", FG, true);
            bubble.addView(currentAssistantMessage);
        }
        currentAssistantMessage.append(normalized);
        String rendered = currentAssistantMessage.getText().toString();
        if (rendered.contains("```") || looksLikeAsciiArt(rendered)) {
            currentAssistantMessage.setTypeface(Typeface.MONOSPACE);
            currentAssistantMessage.setTextSize(13);
        }
        scrollBottom();
        updateIdleVisibility();
    }

    private String normalizeAiText(String value) {
        return AiTextSanitizer.normalize(value);
    }

    private boolean looksLikeAsciiArt(String value) {
        String[] lines = value.split("\\n");
        int artLines = 0;
        for (String line : lines) {
            if (line.length() < 4) continue;
            int symbols = 0;
            for (int i = 0; i < line.length(); i++) {
                char c = line.charAt(i);
                if (!Character.isLetterOrDigit(c) && !Character.isWhitespace(c)) symbols++;
            }
            if (symbols >= Math.max(3, (line.length() * 2) / 3)) artLines++;
        }
        return artLines >= 2;
    }

    private void appendSystem(String value) {
        conversationTranscript.append("· ").append(value).append('\n');
        LinearLayout bubble = createMessageBubble("SISTEMA", SYSTEM_BUBBLE, Gravity.START);
        TextView body = messageText(value, DIM, false);
        body.setTextSize(12);
        bubble.addView(body);
        scrollBottom();
        updateIdleVisibility();
    }

    private LinearLayout createMessageBubble(String label, int color, int gravity) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(14), dp(11), dp(14), dp(12));
        card.setBackground(makeRounded(color, dp(6)));
        TextView header = new TextView(this);
        header.setText(label);
        header.setTextColor(label.equals("VOCÊ") ? 0xffa9d6ff : ACCENT);
        header.setTextSize(10);
        header.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        header.setLetterSpacing(0.08f);
        card.addView(header, new LinearLayout.LayoutParams(-1, -2));
        int availableWidth = getResources().getDisplayMetrics().widthPixels - dp(32);
        int bubbleWidth = label.equals("VOCÊ") ? (int) (availableWidth * 0.86f) : (int) (availableWidth * 0.98f);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(bubbleWidth, -2);
        lp.gravity = gravity;
        lp.topMargin = dp(7);
        lp.bottomMargin = dp(7);
        messagesContainer.addView(card, lp);
        card.setAlpha(0f);
        card.setTranslationY(dp(6));
        card.animate().alpha(1f).translationY(0f).setDuration(180L)
                .setInterpolator(new android.view.animation.DecelerateInterpolator()).start();
        return card;
    }

    private TextView messageText(String value, int color, boolean assistant) {
        TextView body = new TextView(this);
        body.setText(value);
        body.setTextColor(color);
        body.setTextSize(14);
        body.setTypeface(assistant ? Typeface.create("sans-serif", Typeface.NORMAL) : Typeface.DEFAULT);
        body.setIncludeFontPadding(false);
        body.setLineSpacing(dp(3), 1.0f);
        body.setTextIsSelectable(true);
        body.setBreakStrategy(android.text.Layout.BREAK_STRATEGY_SIMPLE);
        return body;
    }

    private void scrollBottom() {
        transcriptScroll.post(() -> transcriptScroll.fullScroll(View.FOCUS_DOWN));
    }

    private TextView labelView(String text, int color) {
        TextView v = new TextView(this);
        v.setText(text);
        v.setTextSize(11);
        v.setTextColor(color);
        v.setTypeface(Typeface.MONOSPACE);
        v.setPadding(0, dp(10), 0, dp(4));
        return v;
    }

    private EditText field(String hint) {
        EditText e = new EditText(this);
        e.setSingleLine(true);
        e.setTextColor(FG);
        e.setHintTextColor(0xff666666);
        e.setHint(hint);
        e.setTextSize(13);
        e.setTypeface(Typeface.MONOSPACE);
        e.setPadding(dp(10), dp(8), dp(10), dp(8));
        e.setBackground(makeRounded(0xff0b0b0b, dp(5)));
        return e;
    }

    private int dp(int value) {
        return (int) (value * getResources().getDisplayMetrics().density + 0.5f);
    }

    private String text(EditText edit) {
        return edit.getText() == null ? "" : edit.getText().toString();
    }

    private static String safeMessage(Exception e) {
        if (e == null) return "erro desconhecido";
        String message = e.getMessage();
        return message == null || message.trim().isEmpty()
                ? e.getClass().getSimpleName()
                : message;
    }

    @Override
    protected void onDestroy() {
        worker.shutdownNow();
        super.onDestroy();
    }
}
