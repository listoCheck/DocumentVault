package ru.documentvault.android;

import ru.documentvault.sync.DocumentOrder;
import ru.documentvault.sync.DocumentFilter;
import ru.documentvault.sync.UploadBatch;
import ru.documentvault.sync.IdleLock;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.ClipData;
import android.content.ActivityNotFoundException;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.provider.OpenableColumns;
import android.provider.MediaStore;
import android.text.InputType;
import android.view.View;
import android.view.Gravity;
import android.widget.Button;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.io.File;
import androidx.core.content.FileProvider;
import androidx.core.content.ContextCompat;
import androidx.fragment.app.FragmentActivity;
import androidx.biometric.BiometricManager;
import androidx.biometric.BiometricPrompt;
import androidx.annotation.NonNull;
import javax.crypto.Cipher;

public final class MainActivity extends FragmentActivity {
    private static final int PICK_DOCUMENT = 100;
    private static final int SAVE_DOCUMENT = 101;
    private static final int CAPTURE_DOCUMENT = 102;
    private static final int NOTIFICATION_PERMISSION = 103;
    private static final int MAX_FILE_BYTES = 15 * 1024 * 1024;
    private static final String DEFAULT_SERVER = "https://95.174.95.143";
    private final ExecutorService executor = Executors.newSingleThreadExecutor(r -> new Thread(() -> { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND); r.run(); }, "vault-worker"));
    private EditText serverField, usernameField, passwordField, recoveryField;
    private EditText registerServer, registerUsername, registerPassword, registerRecovery, registerConfirm;
    private EditText searchField;
    private TextView status, heroTitle, heroSubtitle, documentCount, sectionTitle;
    private LinearLayout progressPanel, hero, accountTools, accountPanel;
    private final androidx.activity.OnBackPressedCallback navigateBack = new androidx.activity.OnBackPressedCallback(false) {
        @Override public void handleOnBackPressed() {
            if (choosingFiles) exitSelection();
            else if (accountPanel.isShown()) setAccountOpen(false);
            else if (creatingAccount && !busy) showLogin();
            else if (searchField.length() > 0) searchField.setText("");
        }
    };
    private void setAccountOpen(boolean open) {
        accountPanel.setVisibility(open ? View.VISIBLE : View.GONE);
        updateBackAction();
    }
    private void updateBackAction() {
        navigateBack.setEnabled(choosingFiles || creatingAccount || accountPanel.getVisibility() == View.VISIBLE ||
                (masterKey != null && searchField.length() > 0));
    }
    private ScrollView screenScroll;
    private ImageView cover;
    private TextView clearSearch;
    private static final java.time.format.DateTimeFormatter DISPLAY_DATE =
            java.time.format.DateTimeFormatter.ofPattern("dd.MM.uuuu");
    private TextView progressText;
    private LinearLayout loginPanel, registerPanel, unlockPanel, vaultPanel, documentList, folderBar;
    private VaultApi api;
    private String token;
    private byte[] masterKey;
    private byte[] pendingDocument;
    private String[] documentIds = new String[0];
    private String[] documentNames = new String[0];
    private final java.util.Map<String, String> documentExpiry = new java.util.HashMap<>();
    private final java.util.Map<String, String> documentText = new java.util.HashMap<>();
    private final java.util.Map<String, String> documentFolders = new java.util.HashMap<>();
    private final java.util.Set<String> savedFolders = new java.util.TreeSet<>();
    private String selectedFolder = null;
    private final java.util.Set<String> favorites = new java.util.HashSet<>();
    private final java.util.Map<String, android.graphics.Bitmap> thumbnails = new java.util.HashMap<>();
    private DocumentFilter fileFilter = DocumentFilter.ALL;
    private DocumentOrder sortOrder = DocumentOrder.NEWEST;
    private final IdleLock idle = new IdleLock();
    private boolean choosingFiles;
    private final java.util.Set<String> checkedFiles = new java.util.LinkedHashSet<>();
    private LinearLayout batchBar;
    private Button selectFiles, batchMove, batchDelete;
    private TextView batchCount;
    private static final class DocumentDrag {
        final String id, account;
        final java.util.List<String> ids;
        DocumentDrag(String id, String account, java.util.List<String> ids) {
            this.id=id; this.account=account; this.ids=ids;
        }
    }
    private DocumentDrag activeDocumentDrag;
    private String activeOcrId;
    private AlertDialog previewDialog;
    private AlertDialog trashDialog;
    private final java.util.Set<AlertDialog> vaultDialogs =
        java.util.Collections.newSetFromMap(new java.util.WeakHashMap<>());

    private AlertDialog.Builder privateDialog() {
        return new AlertDialog.Builder(this) {
            @Override public AlertDialog create() {
                AlertDialog dialog = super.create();
                vaultDialogs.add(dialog);
                return dialog;
            }
        };
    }

    private void dismissVaultDialogs() {
        for (AlertDialog dialog : new java.util.ArrayList<>(vaultDialogs))
            if (dialog.isShowing()) dialog.dismiss();
        vaultDialogs.clear();
        trashDialog = null;
    }
    private File pendingCapture;
    private BiometricKeyStore biometricStore;
    private SessionStore sessionStore;
    private String accountIdentity;
    private Button biometricUnlock;
    private volatile boolean busy;
    private final android.os.Handler syncHandler = new android.os.Handler(android.os.Looper.getMainLooper());
    private final java.util.Map<String, String> knownRevisions = new java.util.HashMap<>();
    private boolean syncChecking;
    private final Runnable syncTick = new Runnable() {
        @Override public void run() { if (!lockIfIdle()) checkForRemoteChanges(); syncHandler.postDelayed(this, 5000); }
    };
    private boolean creatingAccount;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        biometricStore = new BiometricKeyStore(this);
        sessionStore = new SessionStore(this);
        String pendingName = state == null ? null : state.getString("cameraFile");
        File cameraDir = new File(getCacheDir(), "camera");
        if (pendingName != null && pendingName.matches("capture-[a-zA-Z0-9-]+\\.jpg")) pendingCapture = new File(cameraDir, pendingName);
        File[] stale = cameraDir.listFiles();
        if (stale != null) for (File file : stale) if (pendingCapture == null || !file.equals(pendingCapture)) file.delete();
        File[] stalePdf = new File(getCacheDir(), "ocr-pdf").listFiles();
        if (stalePdf != null) for (File file : stalePdf) if (file.isFile() && file.getName().startsWith("document-")) file.delete();
        File[] stalePreviews = new File(getCacheDir(), "preview").listFiles();
        if (stalePreviews != null) for (File file : stalePreviews) if (file.isFile() && file.getName().startsWith("preview-")) file.delete();
        boolean light = (getResources().getConfiguration().uiMode & android.content.res.Configuration.UI_MODE_NIGHT_MASK)
                != android.content.res.Configuration.UI_MODE_NIGHT_YES;
        androidx.core.view.WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        androidx.core.view.WindowInsetsControllerCompat bars =
                androidx.core.view.WindowCompat.getInsetsController(getWindow(), getWindow().getDecorView());
        bars.setAppearanceLightStatusBars(light);
        bars.setAppearanceLightNavigationBars(light);
        getWindow().setStatusBarColor(Color.TRANSPARENT);
        getWindow().setNavigationBarColor(Color.TRANSPARENT);
        LinearLayout layout = column();
        int gutter = Math.max(dp(18), (getResources().getDisplayMetrics().widthPixels - dp(640)) / 2);
        layout.setPadding(gutter, dp(12), gutter, dp(32));
        LinearLayout brand = new LinearLayout(this);
        brand.setGravity(Gravity.CENTER_VERTICAL);
        brand.setBaselineAligned(false);
        ImageView mark = new ImageView(this);
        mark.setImageResource(R.drawable.ic_launcher);
        brand.addView(mark, new LinearLayout.LayoutParams(dp(42), dp(42)));
        TextView brandText = label("DocumentVault", 19, ink(), true);
        brandText.setMaxLines(1);
        brandText.setAutoSizeTextTypeUniformWithConfiguration(12, 19, 1, android.util.TypedValue.COMPLEX_UNIT_SP);
        brandText.setEllipsize(android.text.TextUtils.TruncateAt.END);
        brandText.setPadding(dp(9), 0, 0, 0);
        brand.addView(brandText, new LinearLayout.LayoutParams(0, -2, 1));
        accountTools = new LinearLayout(this);
        accountTools.setBaselineAligned(false);
        accountTools.setGravity(Gravity.CENTER_VERTICAL);
        Button lockNow = button(accountTools, "Заблокировать", false, this::lock);
        lockNow.setTextSize(12);
        lockNow.setPadding(dp(8), 0, dp(8), 0);
        lockNow.setLayoutParams(new LinearLayout.LayoutParams(-2, -2));
        Button account = button(accountTools, "⋮", false, () -> setAccountOpen(!accountPanel.isShown()));
        account.setTag("account-menu");
        account.setContentDescription("Настройки аккаунта");
        account.setTextSize(22);
        account.setPadding(0, 0, 0, 0);
        account.setBackground(pressable(Color.TRANSPARENT, 12));
        account.setLayoutParams(new LinearLayout.LayoutParams(dp(48), dp(48)));
        brand.addView(accountTools);
        layout.addView(brand);
        accountPanel = card();
        accountPanel.addView(label("Аккаунт", 18, ink(), true));
        space(accountPanel, 12);
        button(accountPanel, "Настроить биометрию", false, () -> { setAccountOpen(false); enableBiometrics(); });
        space(accountPanel, 8);
        button(accountPanel, "Выйти из аккаунта", false, this::logout);
        layout.addView(accountPanel);
        ((LinearLayout.LayoutParams)accountPanel.getLayoutParams()).topMargin = dp(12);
        space(layout, 14);
        hero = new LinearLayout(this);
        hero.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout intro = column();
        heroTitle = label("", 24, Color.WHITE, true);
        heroSubtitle = label("", 14, 0xffc4e5d9, false);
        intro.addView(heroTitle); space(intro, 6); intro.addView(heroSubtitle);
        hero.addView(intro, new LinearLayout.LayoutParams(0, -2, 1));
        cover = new ImageView(this);
        cover.setImageResource(R.drawable.vault_art);
        hero.addView(cover, new LinearLayout.LayoutParams(dp(106), dp(88)));
        hero.setPadding(dp(18), dp(18), dp(18), dp(18));
        hero.setBackground(round(0xff144b3f, 18));
        layout.addView(hero);
        ((LinearLayout.LayoutParams)hero.getLayoutParams()).bottomMargin = dp(14);
        status = new TextView(this) {
            @Override protected void onTextChanged(CharSequence text, int start, int before, int count) {
                super.onTextChanged(text, start, before, count);
                setVisibility(text.length() == 0 ? GONE : VISIBLE);
            }
        };
        status.setTextColor(muted());
        status.setTextSize(13);
        status.setText("");
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        status.setPadding(dp(2), 0, dp(2), 0);
        layout.addView(status);
        ((LinearLayout.LayoutParams)status.getLayoutParams()).bottomMargin = dp(10);
        loginPanel = card();
        loginPanel.addView(label("Вход в аккаунт", 21, ink(), true));
        space(loginPanel, 16);
        loginPanel.addView(label("Адрес сервера", 12, ink(), true)); serverField = field(loginPanel, "https://example.com", false);
        serverField.setText(getPreferences(MODE_PRIVATE).getString("server_address", DEFAULT_SERVER));
        loginPanel.addView(label("Логин", 12, ink(), true)); usernameField = field(loginPanel, "Ваш логин", false);
        loginPanel.addView(label("Пароль", 12, ink(), true)); passwordField = field(loginPanel, "Пароль входа", true);
        button(loginPanel, "Войти", true, this::login);
        space(loginPanel, 8); button(loginPanel, "Создать аккаунт", false, this::showRegistration);
        if (getSharedPreferences("session", MODE_PRIVATE).contains("data")) { space(loginPanel, 8); button(loginPanel, "Повторить сохранённый вход", false, this::restoreSession); }
        layout.addView(loginPanel);

        registerPanel = card(); registerPanel.addView(label("Новый аккаунт", 19, ink(), true));
        space(registerPanel, 5); registerPanel.addView(label("Пароль восстановления защищает ключ к документам. Сохраните его отдельно.", 13, muted(), false));
        space(registerPanel, 18);
        registerPanel.addView(label("Адрес сервера", 12, ink(), true)); registerServer = field(registerPanel, "https://example.com", false);
        registerPanel.addView(label("Логин", 12, ink(), true)); registerUsername = field(registerPanel, "От 3 до 40 латинских символов", false);
        registerPanel.addView(label("Пароль входа", 12, ink(), true)); registerPassword = field(registerPanel, "Не менее 12 символов", true);
        registerPanel.addView(label("Пароль восстановления", 12, ink(), true)); registerRecovery = field(registerPanel, "Отдельный пароль", true);
        registerPanel.addView(label("Повторите пароль восстановления", 12, ink(), true)); registerConfirm = field(registerPanel, "Повторите пароль", true);
        button(registerPanel, "Зарегистрироваться", true, this::register);
        space(registerPanel, 8); button(registerPanel, "Уже есть аккаунт", false, this::showLogin);
        layout.addView(registerPanel);

        unlockPanel = card(); unlockPanel.addView(label("Откройте хранилище", 19, ink(), true));
        space(unlockPanel, 7); unlockPanel.addView(label("Введите пароль восстановления, чтобы получить доступ к документам.", 14, muted(), false));
        space(unlockPanel, 18); unlockPanel.addView(label("Пароль восстановления", 12, ink(), true));
        recoveryField = field(unlockPanel, "Ваш пароль восстановления", true);
        button(unlockPanel, "Разблокировать", true, this::unlock);
        space(unlockPanel, 8); biometricUnlock = button(unlockPanel, "Войти по биометрии", false, this::unlockWithBiometrics);
        space(unlockPanel, 8); button(unlockPanel, "Выйти из аккаунта", false, this::logout);
        layout.addView(unlockPanel);

        vaultPanel = column();
        LinearLayout actions = new LinearLayout(this); actions.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout left = column(); LinearLayout right = column();
        button(left, "+  Добавить файл", true, this::chooseFile); button(right, "Камера", false, this::capturePhoto);
        LinearLayout.LayoutParams leftParams = new LinearLayout.LayoutParams(0, -2, 1); leftParams.setMargins(0, 0, dp(8), 0);
        actions.addView(left, leftParams); actions.addView(right, new LinearLayout.LayoutParams(0, -2, 1)); vaultPanel.addView(actions);
        space(vaultPanel, 10);
        android.widget.FrameLayout searchBox = new android.widget.FrameLayout(this);
        LinearLayout searchContent = column();
        searchField = field(searchContent, "Поиск по документам", false);
        searchField.setPadding(dp(14), 0, dp(54), 0);
        searchContent.removeView(searchField);
        searchBox.addView(searchField, new android.widget.FrameLayout.LayoutParams(-1, -2));
        clearSearch = label("×", 25, color(R.color.vault_accent), false);
        clearSearch.setGravity(Gravity.CENTER);
        clearSearch.setContentDescription("Очистить поиск");
        clearSearch.setVisibility(View.GONE);
        clearSearch.setOnClickListener(v -> searchField.setText(""));
        searchBox.addView(clearSearch, new android.widget.FrameLayout.LayoutParams(dp(48), dp(48), Gravity.END | Gravity.CENTER_VERTICAL));
        vaultPanel.addView(searchBox); space(vaultPanel, 6);
        searchField.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence text, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence text, int start, int before, int count) {
                clearSearch.setVisibility(text.length() == 0 ? View.GONE : View.VISIBLE);
                renderDocuments();
            }
            @Override public void afterTextChanged(android.text.Editable text) { }
        });
        LinearLayout ordering = new LinearLayout(this);
        ordering.setGravity(Gravity.CENTER_VERTICAL);
        Button filters = new Button(this); styleCompactButton(filters);
        filters.setText(fileFilter + " ▾");
        filters.setOnClickListener(v -> {
            DocumentFilter[] modes = DocumentFilter.values();
            String[] labels = new String[modes.length];
            for (int i = 0; i < modes.length; i++) labels[i] = modes[i].toString();
            privateDialog().setTitle("Фильтр документов").setSingleChoiceItems(labels, fileFilter.ordinal(), (dialog, index) -> {
                fileFilter = modes[index]; filters.setText(fileFilter + " ▾"); dialog.dismiss(); renderDocuments();
            }).show();
        });
        ordering.addView(filters, new LinearLayout.LayoutParams(0, -2, 1));
        Button order = new Button(this); styleCompactButton(order);
        order.setText(sortOrder.toString() + " ▾");
        order.setOnClickListener(v -> {
            DocumentOrder[] modes = DocumentOrder.values();
            String[] labels = new String[modes.length];
            for (int i = 0; i < modes.length; i++) labels[i] = modes[i].toString();
            privateDialog().setTitle("Порядок файлов").setSingleChoiceItems(labels, sortOrder.ordinal(), (dialog, index) -> {
                sortOrder = modes[index]; order.setText(sortOrder.toString() + " ▾"); dialog.dismiss(); renderDocuments();
            }).show();
        });
        ordering.addView(order); vaultPanel.addView(ordering);
        space(vaultPanel, 4);
        LinearLayout folderHeader = new LinearLayout(this);
        folderHeader.setGravity(Gravity.CENTER_VERTICAL);
        folderHeader.addView(label("Папки", 17, ink(), true), new LinearLayout.LayoutParams(0, -2, 1));
        Button trash = button(folderHeader, "Корзина", false, this::showTrash);
        trash.setLayoutParams(new LinearLayout.LayoutParams(-2, -2));
        Button refresh = button(folderHeader, "Обновить", false, this::refresh);
        refresh.setLayoutParams(new LinearLayout.LayoutParams(-2, -2));
        refresh.setTextColor(color(R.color.vault_accent)); refresh.setBackground(pressable(Color.TRANSPARENT, 10));
        vaultPanel.addView(folderHeader);
        space(vaultPanel, 8); HorizontalScrollView folders = new HorizontalScrollView(this); folders.setHorizontalScrollBarEnabled(false);
        folderBar = new LinearLayout(this); folderBar.setOrientation(LinearLayout.HORIZONTAL); folders.addView(folderBar); vaultPanel.addView(folders);
        space(vaultPanel, 16);
        LinearLayout section = new LinearLayout(this); section.setGravity(Gravity.CENTER_VERTICAL);
        sectionTitle = label("Мои документы", 20, ink(), true);
        sectionTitle.setMaxLines(2); sectionTitle.setEllipsize(android.text.TextUtils.TruncateAt.END);
        section.addView(sectionTitle, new LinearLayout.LayoutParams(0, -2, 1));
        documentCount = label("0", 13, color(R.color.vault_accent), true);
        documentCount.setGravity(Gravity.CENTER);
        documentCount.setBackground(round(color(R.color.vault_selected), 12));
        documentCount.setMinWidth(dp(34)); documentCount.setPadding(dp(9), dp(5), dp(9), dp(5));
        section.addView(documentCount);
        selectFiles = new Button(this); styleCompactButton(selectFiles);
        selectFiles.setOnClickListener(v -> {
            if (busy) return;
            if (choosingFiles) exitSelection();
            else { choosingFiles = true; renderDocuments(); }
        });
        section.addView(selectFiles);
        vaultPanel.addView(section);
        space(vaultPanel, 12); documentList = column(); vaultPanel.addView(documentList);
        layout.addView(vaultPanel);

        screenScroll = new ScrollView(this); screenScroll.setFillViewport(true); screenScroll.addView(layout);
        android.widget.FrameLayout frame = new android.widget.FrameLayout(this); frame.addView(screenScroll);
        frame.setBackgroundColor(color(R.color.vault_canvas));
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(frame, (v, insets) -> {
            androidx.core.graphics.Insets edges = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars()
                    | androidx.core.view.WindowInsetsCompat.Type.displayCutout() | androidx.core.view.WindowInsetsCompat.Type.ime());
            v.setPadding(edges.left, edges.top, edges.right, edges.bottom);
            return insets;
        });
        batchBar = new LinearLayout(this);
        batchBar.setGravity(Gravity.CENTER_VERTICAL);
        batchBar.setPadding(dp(12), dp(6), dp(8), dp(6));
        batchBar.setBackgroundColor(color(R.color.vault_surface));
        batchCount = label("", 15, ink(), true);
        batchBar.addView(batchCount, new LinearLayout.LayoutParams(0, -2, 1));
        batchMove = batchButton("В папку", () -> chooseDestination(new java.util.ArrayList<>(checkedFiles)));
        batchDelete = batchButton("Удалить", this::confirmBatchDelete);
        batchDelete.setTextColor(color(R.color.vault_danger));
        batchButton("×", this::exitSelection).setContentDescription("Снять выделение");
        batchBar.setVisibility(View.GONE);
        frame.addView(batchBar, new android.widget.FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));
        progressPanel = new LinearLayout(this); progressPanel.setGravity(Gravity.CENTER_VERTICAL); progressPanel.setPadding(dp(16), dp(12), dp(16), dp(12)); progressPanel.setBackground(round(0xff10392f, 16));
        android.widget.ProgressBar spinner = new android.widget.ProgressBar(this); spinner.setIndeterminate(true); spinner.setIndeterminateTintList(android.content.res.ColorStateList.valueOf(0xff91e3bf)); progressPanel.addView(spinner, new LinearLayout.LayoutParams(dp(28), dp(28)));
        progressText = label("", 14, Color.WHITE, true); progressText.setPadding(dp(12), 0, 0, 0); progressPanel.addView(progressText);
        android.widget.FrameLayout.LayoutParams progressParams = new android.widget.FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM); progressParams.setMargins(dp(16), 0, dp(16), dp(20)); frame.addView(progressPanel, progressParams); progressPanel.setVisibility(View.GONE); setContentView(frame);
        getOnBackPressedDispatcher().addCallback(this, navigateBack);
        renderDocuments(); updateScreen();
        if (getSharedPreferences("session", MODE_PRIVATE).contains("data")) restoreSession();
    }
    private int dp(float value) { return Math.round(value * getResources().getDisplayMetrics().density); }
    private int color(int id) { return ContextCompat.getColor(this, id); }
    private int ink() { return color(R.color.vault_ink); }
    private int muted() { return color(R.color.vault_muted); }
    private android.graphics.drawable.Drawable pressable(int background, int radius) {
        return new android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(0x4078bda1),
                round(background, radius), round(Color.WHITE, radius));
    }
    private GradientDrawable surface(int radius) {
        GradientDrawable bg = round(color(R.color.vault_surface), radius);
        bg.setStroke(dp(1), color(R.color.vault_line)); return bg;
    }
    private GradientDrawable round(int color, int radius) { GradientDrawable drawable = new GradientDrawable(); drawable.setColor(color); drawable.setCornerRadius(dp(radius)); return drawable; }
    private LinearLayout column() { LinearLayout view = new LinearLayout(this); view.setOrientation(LinearLayout.VERTICAL); return view; }
    private LinearLayout card() { LinearLayout view = column(); view.setPadding(dp(20), dp(22), dp(20), dp(22)); view.setBackground(surface(18)); return view; }
    private TextView label(String text, int size, int color, boolean bold) { TextView view = new TextView(this); view.setText(text); view.setTextSize(size); view.setTextColor(color); if (bold) view.setTypeface(Typeface.DEFAULT, Typeface.BOLD); return view; }
    private void space(LinearLayout parent, int height) { parent.addView(new View(this), new LinearLayout.LayoutParams(1, dp(height))); }
    private EditText field(LinearLayout layout, String hint, boolean secret) {
        EditText input = new EditText(this);
        input.setHint(hint); input.setSingleLine(true); styleDialogField(input);
        if (secret) input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        else input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.setMargins(0, dp(6), 0, dp(14)); layout.addView(input, params); return input;
    }
    private Button button(LinearLayout layout, String text, boolean primary, Runnable action) {
        Button button = new Button(this);
        button.setText(text); styleCompactButton(button);
        if (primary) {
            button.setTextColor(color(R.color.vault_on_accent));
            button.setBackground(pressable(color(R.color.vault_accent), 12));
        }
        button.setOnClickListener(v -> { if (!busy) action.run(); });
        layout.addView(button, new LinearLayout.LayoutParams(-1, -2));
        return button;
    }
    private void styleDialogField(EditText input) {
        input.setTextSize(15); input.setTextColor(ink()); input.setHintTextColor(muted());
        input.setMinHeight(dp(50)); input.setPadding(dp(14), dp(10), dp(14), dp(10));
        android.graphics.drawable.StateListDrawable states = new android.graphics.drawable.StateListDrawable();
        GradientDrawable active = round(color(R.color.vault_field), 12);
        active.setStroke(dp(2), color(R.color.vault_accent));
        GradientDrawable normal = round(color(R.color.vault_field), 12);
        normal.setStroke(dp(1), color(R.color.vault_line));
        states.addState(new int[]{android.R.attr.state_focused}, active);
        states.addState(new int[0], normal);
        input.setBackground(states);
    }
    private void styleCompactButton(Button button) {
        button.setAllCaps(false); button.setTextSize(14); button.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        button.setPadding(dp(10), dp(9), dp(10), dp(9)); button.setMinHeight(dp(48));
        button.setMinimumWidth(0); button.setMinWidth(0); button.setElevation(0); button.setStateListAnimator(null);
        button.setTextColor(color(R.color.vault_accent)); button.setBackground(pressable(color(R.color.vault_selected), 12));
    }
    private void updateScreen() {
        boolean loggedIn = token != null, unlocked = masterKey != null;
        loginPanel.setVisibility(!loggedIn && !creatingAccount ? View.VISIBLE : View.GONE);
        registerPanel.setVisibility(!loggedIn && creatingAccount ? View.VISIBLE : View.GONE);
        unlockPanel.setVisibility(loggedIn && !unlocked ? View.VISIBLE : View.GONE);
        vaultPanel.setVisibility(unlocked ? View.VISIBLE : View.GONE);
        biometricUnlock.setVisibility(loggedIn && accountIdentity != null && biometricStore.hasKey(accountIdentity) ? View.VISIBLE : View.GONE);
        accountTools.setVisibility(unlocked ? View.VISIBLE : View.GONE);
        setAccountOpen(false);
        hero.setVisibility(unlocked || creatingAccount ? View.GONE : View.VISIBLE);
        cover.setVisibility(getResources().getConfiguration().screenWidthDp < 350 ? View.GONE : View.VISIBLE);
        heroTitle.setText(loggedIn ? "Разблокировка" : "Личное хранилище");
        heroSubtitle.setText(loggedIn ? "Вход в аккаунт выполнен." : "Файлы шифруются на устройстве.");
        screenScroll.post(() -> screenScroll.scrollTo(0, 0));
    }
    private void showRegistration() {
        registerServer.setText(serverField.getText()); registerUsername.setText(usernameField.getText()); creatingAccount = true; updateScreen();
        status.setText("");
    }
    private void showLogin() {
        serverField.setText(registerServer.getText()); usernameField.setText(registerUsername.getText());
        registerPassword.setText(""); registerRecovery.setText(""); registerConfirm.setText(""); creatingAccount = false; updateScreen();
        status.setText("");
    }
    private void register() {
        String address = registerServer.getText().toString().trim();
        String name = registerUsername.getText().toString().trim();
        String password = registerPassword.getText().toString();
        char[] recovery = registerRecovery.getText().toString().toCharArray();
        char[] confirmation = registerConfirm.getText().toString().toCharArray();
        try {
            if (!name.matches("[a-zA-Z0-9_.-]{3,40}")) { registerUsername.setError("От 3 до 40 латинских букв, цифр или символов _ . -"); registerUsername.requestFocus(); Arrays.fill(recovery, '\0'); return; }
            if (password.length() < 12 || password.getBytes(StandardCharsets.UTF_8).length > 72) { registerPassword.setError("От 12 символов до 72 байт UTF-8"); registerPassword.requestFocus(); Arrays.fill(recovery, '\0'); return; }
            if (recovery.length < 12 || !Arrays.equals(recovery, confirmation) || Arrays.equals(recovery, password.toCharArray())) {
                if (recovery.length < 12 || Arrays.equals(recovery, password.toCharArray())) {
                    registerRecovery.setError("Минимум 12 символов. Придумайте пароль, отличный от пароля входа.");
                    registerRecovery.requestFocus();
                } else {
                    registerConfirm.setError("Пароли восстановления не совпадают");
                    registerConfirm.requestFocus();
                }
                Arrays.fill(recovery, '\0'); return;
            }
        } finally { Arrays.fill(confirmation, '\0'); }
        registerPassword.setText(""); registerRecovery.setText(""); registerConfirm.setText("");
        runTask("Создаём аккаунт…", () -> {
            try { new VaultApi(address).register(name, password, recovery); return true; }
            finally { Arrays.fill(recovery, '\0'); }
        }, success -> {
            rememberServer(address); serverField.setText(address); usernameField.setText(name); creatingAccount = false; updateScreen();
            status.setText("Аккаунт создан. Войдите с паролем входа.");
        });
    }
    private Button batchButton(String text, Runnable action) {
        Button b = new Button(this);
        styleCompactButton(b); b.setText(text); b.setMinWidth(dp(48)); b.setMinimumWidth(dp(48));
        b.setOnClickListener(v -> { if (!busy) action.run(); });
        batchBar.addView(b);
        return b;
    }
    private void exitSelection() {
        checkedFiles.clear(); choosingFiles = false; renderDocuments();
    }
    private void toggleFile(String id) {
        if (busy) return;
        choosingFiles = true;
        if (!checkedFiles.add(id)) checkedFiles.remove(id);
        renderDocuments();
    }
    private void renderDocuments() {
        renderFolders();
        documentList.removeAllViews();
        String query = searchField.getText().toString().trim();
        updateBackAction();
        sectionTitle.setText(!query.isEmpty() ? "Результаты поиска" : selectedFolder == null ? "Мои документы" :
                selectedFolder.isEmpty() ? "Без папки" : selectedFolder);
        java.util.List<Integer> visible = new java.util.ArrayList<>();
        java.time.LocalDate today = java.time.LocalDate.now();
        for (int i = 0; i < documentIds.length; i++) {
            String id = documentIds[i];
            String name = i < documentNames.length ? documentNames[i] : id;
            if (!fileFilter.matches(documentExpiry.get(id), documentText.get(id), today, favorites.contains(id))) continue;
            if (query.isEmpty() ? selectedFolder == null || selectedFolder.equals(documentFolders.getOrDefault(id, ""))
                    : OcrSearch.matches(name + " " + documentText.getOrDefault(id, ""), query)) visible.add(i);
        }
        if (sortOrder != DocumentOrder.NEWEST) visible.sort(sortOrder.comparator(
            i -> i < documentNames.length ? documentNames[i] : documentIds[i], i -> documentExpiry.get(documentIds[i])));
        int matches = visible.size();
        if (masterKey == null || matches == 0) choosingFiles = false;
        java.util.Set<String> shown = new java.util.HashSet<>();
        for (int i : visible) shown.add(documentIds[i]);
        checkedFiles.retainAll(shown);
        if (!choosingFiles) checkedFiles.clear();
        selectFiles.setVisibility(matches == 0 ? View.GONE : View.VISIBLE);
        selectFiles.setText(choosingFiles ? "Отмена" : "Выбрать");
        batchBar.setVisibility(choosingFiles ? View.VISIBLE : View.GONE);
        screenScroll.setPadding(0, 0, 0, choosingFiles ? dp(72) : 0);
        batchCount.setText(String.valueOf(checkedFiles.size()));
        batchCount.setContentDescription("Выбрано файлов: " + checkedFiles.size());
        batchMove.setEnabled(!checkedFiles.isEmpty()); batchDelete.setEnabled(!checkedFiles.isEmpty());
        updateBackAction();
        documentCount.setText(String.valueOf(matches));
        if (matches == 0 && fileFilter != DocumentFilter.ALL) {
            LinearLayout empty = card();
            empty.addView(label("Ничего не найдено. Выберите «Все файлы», чтобы сбросить фильтр.", 14, muted(), false));
            documentList.addView(empty); return;
        }
        if (matches == 0 && !query.isEmpty()) {
            LinearLayout empty = card(); TextView hint = label("Ничего не найдено. Попробуйте другой запрос.", 14, muted(), false); hint.setGravity(Gravity.CENTER); empty.addView(hint); documentList.addView(empty); return;
        }
        if (documentIds.length == 0) {
            LinearLayout empty = card(); TextView title = label("Здесь пока пусто", 16, ink(), true); title.setGravity(Gravity.CENTER); empty.addView(title);
            space(empty, 6); TextView hint = label("Добавьте файл или сделайте снимок документа.", 13, muted(), false); hint.setGravity(Gravity.CENTER); empty.addView(hint); documentList.addView(empty); return;
        }
        if (matches == 0) { LinearLayout empty = card(); empty.addView(label("В этой папке пока нет документов.", 14, muted(), false)); documentList.addView(empty); return; }
        for (int i : visible) {
            final String id = documentIds[i];
            String name = i < documentNames.length ? documentNames[i] : id;
            LinearLayout row = new LinearLayout(this);
            row.setPadding(dp(14), dp(12), dp(4), dp(12)); row.setGravity(Gravity.CENTER_VERTICAL);
            row.setBackground(pressable(color(R.color.vault_surface), 15));
            String type = name.toLowerCase(java.util.Locale.ROOT).endsWith(".pdf") ? "PDF" : "IMG";
            if (choosingFiles) {
                android.widget.CheckBox check = new android.widget.CheckBox(this);
                check.setChecked(checkedFiles.contains(id)); check.setContentDescription("Выбрать " + name);
                check.setOnClickListener(v -> toggleFile(id));
                row.addView(check, new LinearLayout.LayoutParams(dp(46), dp(48)));
                if (checkedFiles.contains(id)) row.setBackground(pressable(color(R.color.vault_selected), 15));
            } else if (id.equals(activeOcrId)) { android.widget.ProgressBar progress = new android.widget.ProgressBar(this); progress.setIndeterminate(true); progress.setContentDescription("Распознавание документа"); row.addView(progress, new LinearLayout.LayoutParams(dp(46), dp(46))); }
            else if (thumbnails.containsKey(id)) {
                android.widget.ImageView image = new android.widget.ImageView(this);
                image.setImageBitmap(thumbnails.get(id)); image.setContentDescription("Выбрать " + name);
                image.setOnClickListener(v -> toggleFile(id));
                row.addView(image, new LinearLayout.LayoutParams(dp(44), dp(48)));
            } else {
                boolean pdf = type.equals("PDF");
                TextView icon = label(type, 12, color(pdf ? R.color.vault_danger : R.color.vault_accent), true);
                icon.setGravity(Gravity.CENTER);
                icon.setBackground(round(color(pdf ? R.color.vault_danger_bg : R.color.vault_selected), 11));
                icon.setOnClickListener(v -> toggleFile(id));
                icon.setContentDescription("Выбрать " + name);
                row.addView(icon, new LinearLayout.LayoutParams(dp(44), dp(46)));
            }
            LinearLayout detail = column(); detail.setPadding(dp(12), 0, dp(2), 0);
            TextView title = label(name, 15, ink(), true);
            title.setMaxLines(2); title.setEllipsize(android.text.TextUtils.TruncateAt.END); detail.addView(title);
            String expiry = documentExpiry.get(id);
            String folder = documentFolders.getOrDefault(id, "");
            space(detail, 3);
            TextView meta = label(details(folder, expiry), 12, muted(), false);
            if (expiry != null) {
                try {
                    if (!java.time.LocalDate.parse(expiry).isAfter(java.time.LocalDate.now().plusDays(30)))
                        meta.setTextColor(color(R.color.vault_warning));
                } catch (java.time.DateTimeException ignored) { /* old metadata */ }
            }
            detail.addView(meta);
            row.addView(detail, new LinearLayout.LayoutParams(0, -2, 1));
            if (!choosingFiles) {
                boolean marked = favorites.contains(id);
                Button star = new Button(this); styleCompactButton(star);
                star.setPadding(0,0,0,0); star.setText(marked ? "★" : "☆"); star.setTextSize(23);
                star.setTextColor(marked ? color(R.color.vault_accent) : muted());
                star.setBackground(pressable(Color.TRANSPARENT, 14));
                star.setContentDescription((marked ? "Убрать из избранного " : "В избранное ") + name);
                star.setOnClickListener(v -> {
                    if (busy || masterKey == null) return;
                    byte[] copy = masterKey.clone(); VaultApi client = api; String session = token;
                    runTask("Обновляем избранное…", () -> {
                        try { writeProperty(client, session, copy, id, "favorite", !marked); return true; }
                        finally { Arrays.fill(copy, (byte)0); }
                    }, ok -> { if (session.equals(token) && masterKey != null) refresh(marked ? "Убрано из избранного." : "Добавлено в избранное."); });
                });
                row.addView(star, new LinearLayout.LayoutParams(dp(44), dp(48)));
            }
            Button more = new Button(this); styleCompactButton(more); more.setText("•••");
            more.setTextColor(muted()); more.setBackground(pressable(Color.TRANSPARENT, 14));
            more.setContentDescription("Действия с файлом " + name);
            more.setOnClickListener(v -> { if (!busy) showDocumentActions(id, name); });
            more.setVisibility(choosingFiles ? View.GONE : View.VISIBLE);
            row.addView(more, new LinearLayout.LayoutParams(dp(48), dp(48)));
            row.setOnClickListener(v -> { if (choosingFiles) toggleFile(id); else if (!busy) preview(id); });
            row.setOnLongClickListener(v -> {
                DocumentDrag drag=prepareDocumentDrag(id); if (drag==null) return false;
                boolean started=v.startDragAndDrop(android.content.ClipData.newPlainText("DocumentVault",id),new android.view.View.DragShadowBuilder(v),drag,0);
                if (!started) activeDocumentDrag=null;
                else status.setText("Перетащите документ на папку в верхней строке.");
                return started;
            });
            // The source receives ENDED even if there is no eligible destination or the drag is cancelled outside a folder.
            row.setOnDragListener((source,event) -> {
                Object payload=event.getLocalState();
                if (!(payload instanceof DocumentDrag) || !id.equals(((DocumentDrag)payload).id)) return false;
                if (event.getAction()==android.view.DragEvent.ACTION_DRAG_ENDED) { if (activeDocumentDrag==payload) activeDocumentDrag=null;return true; }
                if (event.getAction()==android.view.DragEvent.ACTION_DROP) return false;
                return payload==activeDocumentDrag;
            });
            documentList.addView(row); space(documentList, 8);
        }
    }
    private void renderFolders() {
        folderBar.removeAllViews();
        java.util.Set<String> names = new java.util.TreeSet<>(savedFolders); names.addAll(documentFolders.values()); names.remove("");

        addFolderChip("Все", null); addFolderChip("Без папки", "");
        for (String name : names) addFolderChip(name, name);
    }
    private void addFolderChip(String title, String folder) {
        boolean selected = java.util.Objects.equals(selectedFolder, folder) && searchField.getText().toString().trim().isEmpty();
        TextView chip = label(title, 13, selected ? color(R.color.vault_on_accent) : ink(), true);
        chip.setSelected(selected);
        chip.setMinHeight(dp(48)); chip.setGravity(Gravity.CENTER);
        chip.setMaxWidth(dp(220)); chip.setSingleLine(true); chip.setEllipsize(android.text.TextUtils.TruncateAt.END);
        if (folder != null && !folder.isEmpty()) { android.graphics.drawable.Drawable icon = ContextCompat.getDrawable(this, ru.documentvault.android.R.drawable.ic_folder); if (icon != null) { icon = icon.mutate(); icon.setBounds(0, 0, dp(20), dp(16)); chip.setCompoundDrawables(icon, null, null, null); chip.setCompoundDrawablePadding(dp(7)); } }
        chip.setPadding(dp(16), dp(10), dp(16), dp(10));
        chip.setBackground(pressable(color(selected ? R.color.vault_accent : R.color.vault_surface), 12));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-2, -2); params.setMargins(0, 0, dp(8), 0); folderBar.addView(chip, params);
        chip.setOnClickListener(v -> {
            selectedFolder = folder;
            if (searchField.length() > 0) searchField.setText(""); else renderDocuments();
        });
        if (folder!=null) chip.setOnDragListener((target,event) -> {
            Object payload=event.getLocalState();
            switch(event.getAction()) {
                case android.view.DragEvent.ACTION_DRAG_STARTED: return canDropDocument(payload,folder);
                case android.view.DragEvent.ACTION_DRAG_ENTERED:
                    if (canDropDocument(payload,folder)) { target.setAlpha(.65f);target.setScaleX(1.04f);target.setScaleY(1.04f); } return true;
                case android.view.DragEvent.ACTION_DRAG_EXITED:
                    target.setAlpha(1);target.setScaleX(1);target.setScaleY(1);return true;
                case android.view.DragEvent.ACTION_DROP:
                    target.setAlpha(1);target.setScaleX(1);target.setScaleY(1);return completeDocumentDrop(payload,folder);
                case android.view.DragEvent.ACTION_DRAG_ENDED:
                    activeDocumentDrag=null;target.setAlpha(1);target.setScaleX(1);target.setScaleY(1);return true;
                default: return true;
            }
        });
    }
    private DocumentDrag prepareDocumentDrag(String id) {
        if (masterKey==null || token==null || accountIdentity==null || busy || !java.util.Arrays.asList(documentIds).contains(id)) return null;
        if (choosingFiles && !checkedFiles.contains(id)) return null;
        activeDocumentDrag=new DocumentDrag(id, accountIdentity, choosingFiles
            ? new java.util.ArrayList<>(checkedFiles) : java.util.Collections.singletonList(id));return activeDocumentDrag;
    }
    private boolean canDropDocument(Object payload,String folder) {
        if (!(payload instanceof DocumentDrag) || payload!=activeDocumentDrag || masterKey==null || token==null || busy) return false;
        DocumentDrag drag=(DocumentDrag)payload;
        return java.util.Objects.equals(drag.account,accountIdentity) && java.util.Arrays.asList(documentIds).contains(drag.id)
            && folder!=null && (folder.isEmpty() || savedFolders.contains(folder) || documentFolders.containsValue(folder)) && java.util.Arrays.asList(documentIds).containsAll(drag.ids)
            && drag.ids.stream().anyMatch(id -> !folder.equals(documentFolders.getOrDefault(id,"")));
    }
    private boolean completeDocumentDrop(Object payload,String folder) {
        if (!canDropDocument(payload,folder)) return false;
        DocumentDrag drag = (DocumentDrag)payload;
        activeDocumentDrag=null;
        saveFolders(drag.ids, folder);
        return true;
    }
    private String details(String folder, String expiry) {
        String date = "Без срока";
        if (expiry != null && !expiry.isEmpty()) {
            try { date = "До " + java.time.LocalDate.parse(expiry).format(DISPLAY_DATE); }
            catch (java.time.DateTimeException ignored) { date = expiry; }
        }
        return (folder.isEmpty() ? "Без папки" : folder) + " · " + date;
    }
    private ScrollView scrollable(View body) {
        ScrollView scroll = new ScrollView(this);
        scroll.addView(body); return scroll;
    }
    private LinearLayout dialogBody() {
        LinearLayout content = column();
        content.setPadding(dp(22), dp(10), dp(22), dp(12));
        return content;
    }
    private LinearLayout inputBody(EditText field) {
        LinearLayout body = dialogBody(); body.addView(field); return body;
    }
    private void section(LinearLayout body, String name) {
        space(body, 14);
        body.addView(label(name, 12, color(R.color.vault_accent), true));
        space(body, 4);
    }
    private void menuAction(LinearLayout body, AlertDialog dialog, String name, Runnable onClick) {
        Button item = button(body, name, false, () -> { dialog.dismiss(); onClick.run(); });
        item.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        item.setTextColor(ink()); item.setTypeface(Typeface.DEFAULT, Typeface.NORMAL);
        item.setTextSize(15); item.setBackground(pressable(Color.TRANSPARENT, 10));
    }
    private AlertDialog showDocumentActions(String id, String name) {
        LinearLayout content = dialogBody();
        TextView title = label(name, 19, ink(), true);
        title.setMaxLines(3); title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        space(content, 8); content.addView(title); space(content, 5);
        content.addView(label(details(documentFolders.getOrDefault(id, ""), documentExpiry.get(id)), 13, muted(), false));
        space(content, 14);
        AlertDialog dialog = privateDialog().setView(scrollable(content)).setNegativeButton("Закрыть", null).create();
        button(content, "Открыть документ", true, () -> { dialog.dismiss(); preview(id); });
        section(content, "Организация");
        menuAction(content, dialog, "Переименовать", () -> renameDocument(id, name));
        menuAction(content, dialog, "Переместить в папку", () -> moveToFolder(id));
        menuAction(content, dialog, "Изменить срок", () -> editExpiry(id));
        section(content, "Распознавание текста");
        boolean pdf = name.toLowerCase(java.util.Locale.ROOT).endsWith(".pdf");
        if (!pdf) menuAction(content, dialog, "Просмотр с текстом OCR", () -> previewWithOcr(id));
        menuAction(content, dialog, "Редактировать текст OCR", () -> editRecognizedText(id, name));
        menuAction(content, dialog, "Распознать текст заново", () -> reanalyze(id, true));
        if (!pdf) menuAction(content, dialog, "Распознать без обрезки", () -> reanalyze(id, false));
        section(content, "Копия документа");
        menuAction(content, dialog, "Сохранить на устройство", () -> download(id));
        menuAction(content, dialog, "Экспорт PDF / PNG / JPG", () -> exportDocument(id));
        space(content, 10);
        Button delete = button(content, "Удалить документ", false, () -> { dialog.dismiss(); confirmDelete(id, name); });
        delete.setTextColor(color(R.color.vault_danger)); delete.setBackground(pressable(color(R.color.vault_danger_bg), 12));
        dialog.show(); return dialog;
    }
    private void showTrash() {
        if (masterKey == null || token == null || busy) return;
        VaultApi client = api;
        String session = token;
        byte[] key = masterKey.clone();
        runTask("Открываем корзину…", () -> {
            try { return client.trash(session, key); } finally { Arrays.fill(key, (byte)0); }
        }, entries -> {
            if (!session.equals(token) || masterKey == null) return;
            if (entries.isEmpty()) { status.setText("Корзина пуста."); return; }
            String[] labels = new String[entries.size()];
            for (int i = 0; i < entries.size(); i++) labels[i] = entries.get(i).toString();
            trashDialog = privateDialog().setTitle("Корзина · 30 дней")
                .setSingleChoiceItems(labels, 0, null).setNegativeButton("Отмена", null)
                .setPositiveButton("Восстановить", (dialog, which) -> {
                    if (!session.equals(token) || masterKey == null || busy) return;
                    int index = ((AlertDialog)dialog).getListView().getCheckedItemPosition();
                    if (index < 0) return;
                    runTask("Восстанавливаем файл…", () -> {
                        client.restore(session, entries.get(index).id); return true;
                    }, ok -> {
                        if (session.equals(token) && masterKey != null) {
                            selectedFolder = null; searchField.setText(""); refresh("Файл восстановлен.");
                        }
                    });
                }).show();
        });
    }
    private void confirmDelete(String id, String name) {
        AlertDialog confirm = privateDialog().setTitle("Удалить документ?")
            .setMessage("«" + name + "» будет перемещён в корзину на 30 дней.")
            .setNegativeButton("Отмена", null).setPositiveButton("Удалить", (dialog, which) -> deleteDocument(id)).show();
        confirm.getButton(AlertDialog.BUTTON_POSITIVE).setTextColor(color(R.color.vault_danger));
    }
    private void deleteDocument(String id) {
        if (masterKey == null || token == null) return;
        VaultApi selectedApi = api; String selectedToken = token, identity = accountIdentity;
        runTask("Удаляем документ…", () -> {
            selectedApi.moveToTrash(selectedToken, id);
            try { if (identity != null) new ReminderStore(getApplicationContext()).put(identity, id, ""); return true; }
            catch (Exception ignored) { return false; }
        }, reminderRemoved -> refresh(reminderRemoved ? "Документ удалён." : "Документ удалён. Не удалось обновить напоминания."));
    }
    private void renameDocument(String id, String oldName) {
        EditText input = new EditText(this); styleDialogField(input); input.setSingleLine(true); input.setText(oldName); input.selectAll();
        AlertDialog dialog = privateDialog().setTitle("Переименовать документ").setView(inputBody(input)).setNegativeButton("Отмена", null).setPositiveButton("Сохранить", null).create();
        dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String name = input.getText().toString().trim();
            if (name.isEmpty() || name.equals(".") || name.equals("..") || name.contains("/") || name.contains("\\") || name.getBytes(StandardCharsets.UTF_8).length > 240) { input.setError("Введите название до 240 байт без слешей."); return; }
            int dot = oldName.lastIndexOf('.'); String extension = dot > 0 ? oldName.substring(dot) : "";
            if (!extension.isEmpty() && !name.toLowerCase(java.util.Locale.ROOT).endsWith(extension.toLowerCase(java.util.Locale.ROOT))) name += extension;
            dialog.dismiss(); saveName(id, name);
        })); dialog.show();
    }
    private void saveName(String id, String name) {
        if (masterKey == null || token == null) return;
        byte[] key = masterKey.clone(); VaultApi selectedApi = api; String selectedToken = token;
        runTask("Переименовываем…", () -> {
            byte[] plain = null, updated = null;
            try {
                byte[] encrypted = selectedApi.metadata(selectedToken, id);
                JSONObject data;
                if (encrypted == null) data = new JSONObject();
                else { plain = VaultCrypto.decrypt(key, encrypted, "metadata:" + id); data = new JSONObject(new String(plain, StandardCharsets.UTF_8)); }
                data.put("name", name); updated = data.toString().getBytes(StandardCharsets.UTF_8);
                selectedApi.updateMetadata(selectedToken, id, VaultCrypto.encrypt(key, updated, "metadata:" + id), encrypted); return true;
            } finally { Arrays.fill(key, (byte) 0); if (plain != null) Arrays.fill(plain, (byte) 0); if (updated != null) Arrays.fill(updated, (byte) 0); }
        }, ignored -> refresh("Документ переименован."));
    }
    private interface Task<T> { T run() throws Exception; }
    private interface Done<T> { void accept(T value); }
    private <T> void runTask(String message, Task<T> task, Done<T> done) {
        if (busy) return;
        busy = true; status.setText(message); progressText.setText(message); progressPanel.setVisibility(View.VISIBLE);
        executor.execute(() -> {
            try {
                T value = task.run();
                runOnUiThread(() -> {
                    busy = false; progressPanel.setVisibility(View.GONE);
                    if (!isFinishing() && !isDestroyed()) done.accept(value);
                    else if (value instanceof byte[]) Arrays.fill((byte[]) value, (byte) 0);
                    else if (value instanceof FileData) Arrays.fill(((FileData) value).content, (byte) 0);
                });
            } catch (Exception e) {
                runOnUiThread(() -> { busy = false; activeOcrId = null; if (!isFinishing() && !isDestroyed()) { renderDocuments(); progressPanel.setVisibility(View.GONE); String error = "Ошибка: " + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()); status.setText(error); android.widget.Toast.makeText(this, error, android.widget.Toast.LENGTH_LONG).show(); } });
            }
        });
    }
    private void taskMessage(String message) { runOnUiThread(() -> { if (!isFinishing() && !isDestroyed() && busy) { progressText.setText(message); status.setText(message); } }); }
    private void login() {
        if (token != null) { status.setText("Сначала выйдите из аккаунта."); return; }
        if (usernameField.getText().toString().trim().isEmpty()) {
            usernameField.setError("Введите логин"); usernameField.requestFocus(); return;
        }
        if (passwordField.length() == 0) {
            passwordField.setError("Введите пароль входа"); passwordField.requestFocus(); return;
        }
        String address = serverField.getText().toString().trim();
        String username = usernameField.getText().toString().trim();
        String password = passwordField.getText().toString(); passwordField.setText("");
        runTask("Вход…", () -> {
            VaultApi selectedApi = new VaultApi(address);
            String newToken = selectedApi.login(username, password);
            boolean saved; try { sessionStore.save(new SessionStore.Session(address, username, newToken)); saved = true; } catch (Exception e) { sessionStore.clear(); saved = false; }
            return new LoginResult(selectedApi, newToken, address + "\u0000" + username.toLowerCase(java.util.Locale.ROOT), saved);
        }, result -> { rememberServer(address); api = result.api; token = result.token; accountIdentity = result.identity; updateScreen(); status.setText(result.saved ? "" : "Вход выполнен, но сохранить сессию не удалось."); });
    }
    private void rememberServer(String address) {
        if (address.regionMatches(true, 0, "https://", 0, 8)) getPreferences(MODE_PRIVATE).edit().putString("server_address", address).apply();
    }
    private static final class LoginResult {
        final VaultApi api; final String token, identity; final boolean saved;
        LoginResult(VaultApi api, String token, String identity, boolean saved) { this.api = api; this.token = token; this.identity = identity; this.saved = saved; }
    }
    private void restoreSession() {
        runTask("Восстанавливаем вход…", () -> {
            SessionStore.Session saved;
            try { saved = sessionStore.load(); } catch (Exception e) { sessionStore.clear(); return null; }
            if (saved == null) return null;
            VaultApi selectedApi = new VaultApi(saved.address);
            try { selectedApi.list(saved.token); }
            catch (VaultApi.HttpFailure e) { if (e.status == 401 || e.status == 403) { sessionStore.clear(); return null; } throw e; }
            return new LoginResult(selectedApi, saved.token, saved.address + "\u0000" + saved.username.toLowerCase(java.util.Locale.ROOT), true);
        }, result -> {
            if (result == null) { status.setText(""); return; }
            api = result.api; token = result.token; accountIdentity = result.identity; updateScreen();
            status.setText("");
        });
    }
    private void unlock() {
        if (token == null) { status.setText("Сначала войдите в аккаунт."); return; }
        if (recoveryField.length() == 0) { recoveryField.setError("Введите пароль восстановления"); recoveryField.requestFocus(); return; }
        char[] password = recoveryField.getText().toString().toCharArray(); recoveryField.setText("");
        VaultApi selectedApi = api; String selectedToken = token;
        runTask("Разблокировка…", () -> selectedApi.unlock(selectedToken, password), key -> {
            if (masterKey != null) Arrays.fill(masterKey, (byte) 0);
            masterKey = key; idle.touch(android.os.SystemClock.elapsedRealtime()); updateScreen(); status.setText("Хранилище разблокировано."); refresh();
        });
    }
    private void logout() {
        if (token == null) return;
        VaultApi selectedApi = api; String selectedToken = token;
        runTask("Выход…", () -> { boolean revoked; try { selectedApi.logout(selectedToken); revoked = true; } catch (Exception e) { revoked = false; } sessionStore.clear(); return revoked; }, revoked -> {
            if (masterKey != null) Arrays.fill(masterKey, (byte) 0);
            dismissVaultDialogs(); masterKey = null; token = null; api = null; accountIdentity = null; documentIds = new String[0]; documentNames = new String[0]; favorites.clear(); thumbnails.clear(); documentExpiry.clear(); documentText.clear(); documentFolders.clear(); savedFolders.clear(); selectedFolder = null; searchField.setText("");
            renderDocuments(); updateScreen(); status.setText(revoked ? "Вы вышли из аккаунта." : "Вы вышли на этом устройстве. Сервер не подтвердил завершение сессии.");
        });
    }
    private void refresh() { refresh(null); }
    private void refresh(String completionMessage) {
        if (token == null) { status.setText("Сначала войдите в аккаунт."); return; }
        VaultApi selectedApi = api; String selectedToken = token; byte[] key = masterKey == null ? null : masterKey.clone(); String identity = accountIdentity;
        boolean preview = documentIds.length == 0;
        runTask("Обновляем документы…", () -> {
            try {
                ListingBuilder result = new ListingBuilder();
                if (key == null || identity == null) {
                    for (String id : selectedApi.inventory(selectedToken).ids()) result.add(id, null, null);
                } else {
                    ru.documentvault.sync.MetadataSync cache = new ru.documentvault.sync.MetadataSync(getCacheDir().toPath().resolve("metadata"), identity);
                    if (preview) {
                        ListingBuilder saved = new ListingBuilder();
                        if (cache.preview((id, bytes) -> saved.add(id, bytes, key))) {
                            DocumentListing snapshot = saved.build(false);
                            runOnUiThread(() -> {
                                if (!isFinishing() && !isDestroyed() && selectedToken.equals(token) && masterKey != null) {
                                    showListing(snapshot);
                                    taskMessage("Сохранённый список. Проверяем изменения…");
                                }
                            });
                        }
                    }
                    cache.sync(selectedApi.inventory(selectedToken), (id, bytes) -> result.add(id, bytes, key));
                }
                boolean reminderError = false;
                if (key != null && identity != null) try { new ReminderStore(getApplicationContext()).replaceAccount(identity, result.dates); } catch (Exception e) { reminderError = true; }
                return result.build(reminderError);
            } finally { if (key != null) Arrays.fill(key, (byte) 0); }
        }, listing -> {
            if (!selectedToken.equals(token) || (key != null && masterKey == null)) return;
            showListing(listing);
            String resultMessage = completionMessage == null ? "Документы обновлены." : completionMessage;
            status.setText(listing.reminderError ? resultMessage + " Напоминания не обновлены." : resultMessage);
            if (!listing.reminderError && !listing.dates.isEmpty()) enableReminders();
        });
    }
    private void showListing(DocumentListing listing) {
        knownRevisions.clear(); knownRevisions.putAll(listing.revisions);
        favorites.clear(); favorites.addAll(listing.favorites);
        thumbnails.clear(); thumbnails.putAll(listing.thumbnails);
        documentIds = listing.ids; documentNames = listing.names; documentExpiry.clear(); documentExpiry.putAll(listing.dates); documentText.clear(); documentText.putAll(listing.texts); documentFolders.clear(); documentFolders.putAll(listing.folders); savedFolders.clear(); savedFolders.addAll(listing.savedFolders); renderDocuments();
    }

    private static final class ListingBuilder {
        java.util.List<String> idList = new java.util.ArrayList<>(), nameList = new java.util.ArrayList<>();
        final java.util.Set<String> favorites = new java.util.HashSet<>();
        final java.util.Map<String, android.graphics.Bitmap> thumbnails = new java.util.HashMap<>();
        java.util.Set<String> saved = new java.util.TreeSet<>();
        final java.util.Map<String, String> revisions = new java.util.HashMap<>();
        java.util.Map<String, String> dates = new java.util.HashMap<>();
        java.util.Map<String, String> texts = new java.util.HashMap<>();
        java.util.Map<String, String> folders = new java.util.HashMap<>();
        void add(String id, byte[] encrypted, byte[] key) throws Exception {
            String name = id;
            revisions.put(id, ru.documentvault.sync.MetadataSync.revision(encrypted));
            boolean folderRecord = false;
            if (encrypted != null) {
                byte[] plain = VaultCrypto.decrypt(key, encrypted, "metadata:" + id);
                try { JSONObject data = new JSONObject(new String(plain, StandardCharsets.UTF_8));
                    String folder = data.optString("folder", "");
                    folderRecord = "documentvault.folder.v1".equals(data.optString("recordType", ""));
                    if (folderRecord) { if (!folder.isEmpty()) saved.add(folder); }
                    else {
                        if (data.optBoolean("favorite", false)) favorites.add(id);
                        android.graphics.Bitmap thumbnail = DocumentThumbnail.decode(data.optString("thumbnail", ""));
                        if (thumbnail != null) thumbnails.put(id, thumbnail);
                        String title = data.optString("name", ""); if (!title.trim().isEmpty()) name = title;
                        String text = data.optString("text", ""); if (!text.isEmpty()) texts.put(id, text);
                        if (!folder.isEmpty()) folders.put(id, folder);
                        String date = data.optString("expiry", ""); if (!date.isEmpty()) { java.time.LocalDate.parse(date); dates.put(id, date); }
                    }
                } finally { Arrays.fill(plain, (byte) 0); }
            }
            if (!folderRecord) { idList.add(id); nameList.add(name); }
        }
        DocumentListing build(boolean error) {
            return new DocumentListing(idList.toArray(new String[0]), nameList.toArray(new String[0]),
                dates, texts, folders, saved, revisions, error, favorites, thumbnails);
        }
    }
    private static final class DocumentListing {
        final String[] ids, names; final java.util.Map<String, String> dates, texts, folders; final java.util.Set<String> savedFolders; final java.util.Map<String, String> revisions; final boolean reminderError;
        final java.util.Set<String> favorites;
        final java.util.Map<String, android.graphics.Bitmap> thumbnails;
        DocumentListing(String[] ids, String[] names, java.util.Map<String, String> dates, java.util.Map<String, String> texts, java.util.Map<String, String> folders, java.util.Set<String> savedFolders, java.util.Map<String, String> revisions, boolean reminderError, java.util.Set<String> favorites, java.util.Map<String, android.graphics.Bitmap> thumbnails) { this.favorites = favorites; this.thumbnails = thumbnails; this.ids = ids; this.names = names; this.dates = dates; this.texts = texts; this.folders = folders; this.savedFolders = savedFolders; this.revisions = revisions; this.reminderError = reminderError; }
    }
    private void checkForRemoteChanges() {
        if (token == null || masterKey == null || busy || syncChecking || activeDocumentDrag!=null) return;
        VaultApi selectedApi = api; String selectedToken = token;
        java.util.Map<String, String> known = new java.util.HashMap<>(knownRevisions); syncChecking = true;
        executor.execute(() -> {
            boolean changed = false;
            try {
                JSONArray list = selectedApi.list(selectedToken);
                java.util.Set<String> remote = new java.util.HashSet<>();
                boolean pending = false;
                for (int i = 0; i < list.length(); i++) {
                    JSONObject item = list.getJSONObject(i);
                    String id = item.getString("id");
                    remote.add(id);
                    if (item.has("revision")) {
                        String revision = item.getString("revision");
                        if (!revision.equals(known.get(id))) changed = true;
                        if (!known.containsKey(id) && revision.isEmpty()) pending = true;
                    } else if (!known.containsKey(id) && selectedApi.metadata(selectedToken, id) == null) pending = true;
                }
                changed = !pending && (changed || !remote.equals(known.keySet()));
            } catch (Exception ignored) { changed = false; }
            final boolean needsRefresh = changed;
            runOnUiThread(() -> {
                syncChecking = false;
                if (needsRefresh && !isFinishing() && !isDestroyed() && selectedToken.equals(token) && masterKey != null && !busy && activeDocumentDrag==null) refresh();
            });
        });
    }
    private boolean lockIfIdle() {
        if (masterKey == null || busy || !idle.expired(android.os.SystemClock.elapsedRealtime())) return false;
        lock();
        return true;
    }
    @Override public void onUserInteraction() {
        super.onUserInteraction();
        if (!lockIfIdle()) idle.touch(android.os.SystemClock.elapsedRealtime());
    }
    @Override protected void onResume() { super.onResume(); lockIfIdle(); syncHandler.removeCallbacks(syncTick); syncHandler.post(syncTick); }
    @Override protected void onPause() { syncHandler.removeCallbacks(syncTick); super.onPause(); }
    private void moveToFolder(String id) { chooseDestination(java.util.Collections.singletonList(id)); }
    private void chooseDestination(java.util.List<String> ids) {
        if (masterKey == null || token == null) return;
        java.util.Set<String> existing = new java.util.TreeSet<>(savedFolders); existing.addAll(documentFolders.values()); existing.remove("");
        java.util.List<String> choices = new java.util.ArrayList<>(); choices.add("Без папки"); choices.addAll(existing); choices.add("+ Новая папка");
        privateDialog().setTitle(ids.size() == 1 ? "Переместить документ" : "Переместить файлов: " + ids.size()).setItems(choices.toArray(new String[0]), (dialog, which) -> {
            if (which == choices.size() - 1) {
                EditText input = new EditText(this); styleDialogField(input); input.setSingleLine(true); input.setHint("Название папки");
                privateDialog().setTitle("Новая папка").setView(inputBody(input)).setNegativeButton("Отмена", null).setPositiveButton("Переместить", (d, w) -> {
                    String value = input.getText().toString().trim();
                    if (value.isEmpty() || value.length() > 80 || value.contains("/") || value.contains("\\")) { status.setText("Название папки: от 1 до 80 символов, без слешей."); return; }
                    saveFolders(ids, value);
                }).show();
            } else saveFolders(ids, which == 0 ? "" : choices.get(which));
        }).setNegativeButton("Отмена", null).show();
    }
    private void saveFolder(String id, String folder) {
        saveFolders(java.util.Collections.singletonList(id), folder);
    }
    private void saveFolders(java.util.List<String> ids, String folder) {
        applyBatch(ids, folder);
    }
    private void confirmBatchDelete() {
        java.util.List<String> ids = new java.util.ArrayList<>(checkedFiles);
        if (ids.isEmpty()) return;
        privateDialog().setTitle("Удалить файлов: " + ids.size() + "?")
            .setMessage("Файлы будут перемещены в корзину на 30 дней.")
            .setNegativeButton("Отмена", null)
            .setPositiveButton("Удалить", (dialog, which) -> applyBatch(ids, null)).show();
    }
    private void applyBatch(java.util.List<String> ids, String folder) {
        if (busy || masterKey == null || token == null || ids.isEmpty()
                || !Arrays.asList(documentIds).containsAll(ids)) return;
        byte[] key = masterKey.clone();
        VaultApi selectedApi = api; String selectedToken = token;
        runTask(folder == null ? "Удаляем документы…" : "Сохраняем папку…", () -> {
            int completed = 0;
            try {
                for (String id : ids) {
                    if (Thread.currentThread().isInterrupted()) break;
                    if (folder == null) selectedApi.moveToTrash(selectedToken, id);
                    else writeProperty(selectedApi, selectedToken, key, id, "folder", folder);
                    completed++;
                }
            } catch (Exception e) {
                if (completed == 0) throw e;
            } finally { Arrays.fill(key, (byte) 0); }
            return completed;
        }, completed -> {
            if (!selectedToken.equals(token) || masterKey == null) return;
            checkedFiles.clear(); choosingFiles = false;
            if (completed < ids.size()) refresh("Операция прервана. Выполнено: " + completed + " из " + ids.size() + ".");
            else if (folder == null) refresh("Удалено файлов: " + completed + ".");
            else {
                selectedFolder = folder;
                refresh(completed == 1 ? "Документ перемещён." : "Перемещено файлов: " + completed + ".");
            }
        });
    }
    private static void writeProperty(VaultApi api, String token, byte[] key, String id, String field, Object value) throws Exception {
        byte[] plain = null, updated = null;
        try {
            byte[] encrypted = api.metadata(token, id);
            JSONObject data;
            if (encrypted == null) data = new JSONObject();
            else { plain = VaultCrypto.decrypt(key, encrypted, "metadata:" + id); data = new JSONObject(new String(plain, StandardCharsets.UTF_8)); }
            data.put(field, value); updated = data.toString().getBytes(StandardCharsets.UTF_8);
            api.updateMetadata(token, id, VaultCrypto.encrypt(key, updated, "metadata:" + id), encrypted);
        } finally {
            if (plain != null) Arrays.fill(plain, (byte) 0);
            if (updated != null) Arrays.fill(updated, (byte) 0);
        }
    }
    private void editExpiry(String id) {
        if (masterKey == null || token == null) { status.setText("Сначала разблокируйте хранилище."); return; }
        EditText input = new EditText(this); styleDialogField(input); input.setSingleLine(true); input.setHint("ГГГГ-ММ-ДД"); input.setText(documentExpiry.getOrDefault(id, ""));
        LinearLayout body = inputBody(input);
        space(body, 8);
        button(body, "Выбрать в календаре", false, () -> pickDate(input));
        AlertDialog dialog = privateDialog().setTitle("Срок действия")
                .setMessage("Укажите дату или очистите поле, чтобы убрать срок.")
                .setView(scrollable(body)).setNegativeButton("Отмена", null).setPositiveButton("Сохранить", null).create();
        dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
                String expiry = input.getText().toString().trim();
                if (!expiry.isEmpty()) try { java.time.LocalDate.parse(expiry); } catch (java.time.DateTimeException e) { input.setError("Укажите дату в формате ГГГГ-ММ-ДД"); return; }
                dialog.dismiss();
                if (masterKey == null || token == null) { status.setText("Хранилище заблокировано."); return; }
                byte[] key = masterKey.clone(); VaultApi selectedApi = api; String selectedToken = token, identity = accountIdentity;
                runTask("Сохраняем срок…", () -> {
                    byte[] plain = null, updated = null;
                    try {
                        byte[] encrypted = selectedApi.metadata(selectedToken, id);
                        JSONObject data;
                        if (encrypted == null) data = new JSONObject().put("name", "").put("text", "");
                        else { plain = VaultCrypto.decrypt(key, encrypted, "metadata:" + id); data = new JSONObject(new String(plain, StandardCharsets.UTF_8)); }
                        data.put("expiry", expiry); updated = data.toString().getBytes(StandardCharsets.UTF_8);
                        selectedApi.updateMetadata(selectedToken, id, VaultCrypto.encrypt(key, updated, "metadata:" + id), encrypted);
                        if (identity != null) try { new ReminderStore(getApplicationContext()).put(identity, id, expiry); }
                        catch (Exception e) { return "Срок сохранён, но напоминание не настроено."; }
                        return "Срок сохранён.";
                    } finally { Arrays.fill(key, (byte) 0); if (plain != null) Arrays.fill(plain, (byte) 0); if (updated != null) Arrays.fill(updated, (byte) 0); }
                }, message -> { if (!expiry.isEmpty() && !message.contains("не настроено")) enableReminders(); refresh(message); });
            }));
        dialog.show();
    }
    private void pickDate(EditText input) {
        java.time.LocalDate initial;
        try { initial = java.time.LocalDate.parse(input.getText().toString()); }
        catch (java.time.DateTimeException ignored) { initial = java.time.LocalDate.now(); }
        new android.app.DatePickerDialog(this, (picker, year, month, day) ->
                input.setText(java.time.LocalDate.of(year, month + 1, day).toString()),
                initial.getYear(), initial.getMonthValue() - 1, initial.getDayOfMonth()).show();
    }
    private void enableReminders() {
        ReminderScheduler.schedule(getApplicationContext());
        if (android.os.Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(this, android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED)
            requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS}, NOTIFICATION_PERMISSION);
    }
    @Override public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions, @NonNull int[] results) {
        super.onRequestPermissionsResult(requestCode, permissions, results);
        if (requestCode == NOTIFICATION_PERMISSION && results.length > 0 && results[0] == android.content.pm.PackageManager.PERMISSION_GRANTED)
            ReminderScheduler.schedule(getApplicationContext());
    }
    private boolean biometricAvailable() {
        if (BiometricManager.from(this).canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG) == BiometricManager.BIOMETRIC_SUCCESS) return true;
        status.setText("Надёжная биометрия недоступна или не настроена. Используйте пароль восстановления."); return false;
    }
    private BiometricPrompt.PromptInfo biometricPromptInfo(String title) {
        return new BiometricPrompt.PromptInfo.Builder().setTitle(title).setSubtitle("Подтвердите личность на этом устройстве")
            .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG).setNegativeButtonText("Отмена").build();
    }
    private void enableBiometrics() {
        if (masterKey == null || accountIdentity == null || !biometricAvailable()) return;
        final String alias;
        final Cipher cipher;
        try { alias = biometricStore.createAlias(); cipher = biometricStore.encryptionCipher(alias); }
        catch (Exception e) { status.setText("Не удалось подготовить защищённый ключ устройства."); return; }
        byte[] copy = masterKey.clone(); String identity = accountIdentity; busy = true;
        BiometricPrompt prompt = new BiometricPrompt(this, ContextCompat.getMainExecutor(this), new BiometricPrompt.AuthenticationCallback() {
            @Override public void onAuthenticationSucceeded(@NonNull BiometricPrompt.AuthenticationResult result) {
                try {
                    Cipher authorized = result.getCryptoObject() == null ? null : result.getCryptoObject().getCipher();
                    if (authorized == null) throw new IllegalStateException("Нет подтверждённого шифра");
                    biometricStore.store(identity, alias, authorized.getIV(), authorized.doFinal(copy));
                    status.setText("Биометрия настроена для этого устройства."); updateScreen();
                } catch (Exception e) { try { biometricStore.removeAlias(alias); } catch (Exception ignored) { } status.setText("Не удалось сохранить биометрический ключ."); }
                finally { Arrays.fill(copy, (byte) 0); busy = false; }
            }
            @Override public void onAuthenticationError(int code, @NonNull CharSequence message) {
                Arrays.fill(copy, (byte) 0); try { biometricStore.removeAlias(alias); } catch (Exception ignored) { }
                busy = false; status.setText("Биометрия не настроена: " + message);
            }
        });
        try { prompt.authenticate(biometricPromptInfo("Настроить биометрию"), new BiometricPrompt.CryptoObject(cipher)); }
        catch (RuntimeException e) { Arrays.fill(copy, (byte) 0); try { biometricStore.removeAlias(alias); } catch (Exception ignored) { } busy = false; status.setText("Не удалось открыть биометрическое подтверждение."); }
    }
    private void unlockWithBiometrics() {
        if (accountIdentity == null || !biometricAvailable()) return;
        String identity = accountIdentity;
        final Cipher cipher;
        final byte[] encrypted;
        try { cipher = biometricStore.decryptionCipher(identity); encrypted = biometricStore.encryptedKey(identity); }
        catch (Exception e) { status.setText("Ключ устройства недоступен. Разблокируйте пароль восстановления и настройте биометрию заново."); return; }
        busy = true;
        BiometricPrompt prompt = new BiometricPrompt(this, ContextCompat.getMainExecutor(this), new BiometricPrompt.AuthenticationCallback() {
            @Override public void onAuthenticationSucceeded(@NonNull BiometricPrompt.AuthenticationResult result) {
                try {
                    Cipher authorized = result.getCryptoObject() == null ? null : result.getCryptoObject().getCipher();
                    if (authorized == null) throw new IllegalStateException("Нет подтверждённого шифра");
                    byte[] recovered = authorized.doFinal(encrypted);
                    if (recovered.length != 32) { Arrays.fill(recovered, (byte) 0); throw new IllegalStateException("Некорректный ключ"); }
                    if (masterKey != null) Arrays.fill(masterKey, (byte) 0);
                    masterKey = recovered; idle.touch(android.os.SystemClock.elapsedRealtime()); busy = false; updateScreen(); status.setText("Хранилище разблокировано."); refresh();
                } catch (Exception e) { busy = false; status.setText("Не удалось разблокировать. Используйте пароль восстановления."); }
            }
            @Override public void onAuthenticationError(int code, @NonNull CharSequence message) { busy = false; status.setText("Биометрическое подтверждение: " + message); }
        });
        try { prompt.authenticate(biometricPromptInfo("Открыть хранилище"), new BiometricPrompt.CryptoObject(cipher)); }
        catch (RuntimeException e) { busy = false; status.setText("Не удалось открыть биометрическое подтверждение."); }
    }
    private void chooseFile() {
        if (token == null || masterKey == null) { status.setText("Войдите и разблокируйте хранилище."); return; }
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT); intent.addCategory(Intent.CATEGORY_OPENABLE); intent.setType("*/*");
        intent.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"image/*", "application/pdf"});
        intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        startActivityForResult(intent, PICK_DOCUMENT);
    }
    private void capturePhoto() {
        if (token == null || masterKey == null) { status.setText("Войдите и разблокируйте хранилище."); return; }
        File directory = new File(getCacheDir(), "camera");
        if (!directory.isDirectory() && !directory.mkdirs()) { status.setText("Не удалось подготовить камеру."); return; }
        pendingCapture = new File(directory, "capture-" + UUID.randomUUID() + ".jpg");
        try {
            Uri uri = FileProvider.getUriForFile(this, getPackageName() + ".files", pendingCapture);
            Intent intent = new Intent(MediaStore.ACTION_IMAGE_CAPTURE);
            intent.putExtra(MediaStore.EXTRA_OUTPUT, uri);
            intent.setClipData(ClipData.newRawUri("camera", uri));
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
            startActivityForResult(intent, CAPTURE_DOCUMENT);
        } catch (ActivityNotFoundException | IllegalArgumentException e) {
            pendingCapture.delete(); pendingCapture = null; status.setText("Приложение камеры недоступно.");
        }
    }
    @Override protected void onSaveInstanceState(Bundle state) {
        if (pendingCapture != null) state.putString("cameraFile", pendingCapture.getName());
        super.onSaveInstanceState(state);
    }
    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == CAPTURE_DOCUMENT) {
            File capture = pendingCapture; pendingCapture = null;
            if (capture == null) return;
            if (resultCode != RESULT_OK || token == null || masterKey == null) {
                capture.delete(); status.setText("Съёмка отменена или сессия завершена. При необходимости войдите снова."); return;
            }
            Uri uri = FileProvider.getUriForFile(this, getPackageName() + ".files", capture);
            uploadUri(uri, capture);
            return;
        }
        if (requestCode == SAVE_DOCUMENT) {
            byte[] content = pendingDocument; pendingDocument = null;
            if (content == null) return;
            if (resultCode != RESULT_OK || data == null || data.getData() == null) { Arrays.fill(content, (byte) 0); return; }
            Uri destination = data.getData();
            runTask("Сохранение файла…", () -> {
                try (java.io.OutputStream out = getContentResolver().openOutputStream(destination, "wt")) {
                    if (out == null) throw new IllegalStateException("Не удалось открыть файл для записи");
                    out.write(content); return "Файл сохранён без шифрования в выбранном месте.";
                } finally { Arrays.fill(content, (byte) 0); }
            }, message -> status.setText(message));
            return;
        }
        if (requestCode != PICK_DOCUMENT || resultCode != RESULT_OK || data == null || token == null || masterKey == null) return;
        java.util.Set<Uri> uris = new java.util.LinkedHashSet<>();
        if (data.getClipData() != null) {
            for (int i = 0; i < data.getClipData().getItemCount(); i++) uris.add(data.getClipData().getItemAt(i).getUri());
        }
        if (data.getData() != null) uris.add(data.getData());
        uris.remove(null);
        if (uris.size() == 1) uploadUri(uris.iterator().next(), null);
        else if (!uris.isEmpty()) uploadMany(new java.util.ArrayList<>(uris));
    }
    private void uploadMany(java.util.List<Uri> uris) {
        byte[] key = masterKey.clone(); VaultApi client = api; String session = token;
        String folder = selectedFolder == null ? "" : selectedFolder;
        String account = accountIdentity;
        runTask("Загрузка файлов…", () -> {
            try {
                return UploadBatch.run(uris, uri -> {
                    UploadResult result = uploadOne(uri, key, client, session, folder);
                    if (result.text == null) return result.metadataSaved ? UploadBatch.Result.NO_OCR : UploadBatch.Result.NO_METADATA;
                    try {
                        java.time.LocalDate date = DateSuggestions.findExpiry(result.text);
                        persistOcr(result, date == null ? "" : date.toString(), key, client, session, account);
                        return UploadBatch.Result.COMPLETE;
                    } catch (Exception e) { return UploadBatch.Result.NO_OCR; }
                }, this::taskMessage);
            } finally { Arrays.fill(key, (byte)0); }
        }, summary -> { if (session.equals(token) && masterKey != null) refresh(summary); });
    }
    private void uploadUri(Uri uri, File temporaryCapture) {
        byte[] key = masterKey.clone(); VaultApi selectedApi = api; String selectedToken = token;
        String folder = selectedFolder == null ? "" : selectedFolder;
        runTask("Шифрование и загрузка…", () -> {
            try { return uploadOne(uri, key, selectedApi, selectedToken, folder); }
            finally { Arrays.fill(key, (byte)0); if (temporaryCapture != null) temporaryCapture.delete(); }
        }, result -> {
            if (!selectedToken.equals(token) || masterKey == null) return;
            status.setText(result.message);
            if (result.text != null) saveRecognizedAutomatically(result); else refresh(result.message);
        });
    }
    private UploadResult uploadOne(Uri uri, byte[] key, VaultApi selectedApi, String selectedToken, String folder) throws Exception {
        byte[] file = null; byte[] payload = null;
        try {
            String name = fileName(uri); file = readBounded(uri);
            byte[] nameBytes = name.getBytes(StandardCharsets.UTF_8);
            if (nameBytes.length < 1 || nameBytes.length > 4096) throw new IllegalArgumentException("Некорректное имя файла");
            payload = ByteBuffer.allocate(4 + nameBytes.length + file.length).putInt(nameBytes.length).put(nameBytes).put(file).array();
            String id = UUID.randomUUID().toString();
            selectedApi.upload(selectedToken, id, VaultCrypto.encrypt(key, payload, "document:" + id));
            if (name.toLowerCase(java.util.Locale.ROOT).endsWith(".pdf")) PdfTextLayer.init(getApplicationContext());
            byte[] metadata = new JSONObject().put("name", name).put("text", "").put("expiry", "").put("folder", folder).put("thumbnail", DocumentThumbnail.create(name, file)).toString().getBytes(StandardCharsets.UTF_8);
            try { selectedApi.saveMetadata(selectedToken, id, VaultCrypto.encrypt(key, metadata, "metadata:" + id)); }
            catch (Exception error) { UploadResult partial = new UploadResult(id, name, null, error instanceof VaultApi.HttpFailure && ((VaultApi.HttpFailure) error).status == 413 ? "Документ загружен, но для названия нет места в хранилище." : "Документ загружен. Сохранить название не удалось."); partial.metadataSaved = false; return partial; }
            finally { Arrays.fill(metadata, (byte) 0); }
            String mime = getContentResolver().getType(uri);
            boolean isPdf = (mime != null && mime.equals("application/pdf")) || name.toLowerCase(java.util.Locale.ROOT).endsWith(".pdf");
            taskMessage("Распознаём текст…");
            try {
                if (isPdf) return new UploadResult(id, name, LocalOcr.recognizePdf(getApplicationContext(), file, (page, total) -> taskMessage("Распознаём страницу " + page + " из " + total + "…")), "Документ загружен и распознан.");
                LocalOcr.ImageResult result = LocalOcr.recognizeImage(getApplicationContext(), file);
                return new UploadResult(id, name, result.text, result.cropped ? "Границы документа найдены. Проверьте результат." : "Границы не найдены: распознано исходное фото.", result.layout.toString());
            }
            catch (Exception | LinkageError error) { return new UploadResult(id, name, null, "Документ загружен, но OCR не сработал: " + error.getClass().getSimpleName()); }
        } finally { if (file != null) Arrays.fill(file, (byte)0); if (payload != null) Arrays.fill(payload, (byte)0); }
    }
    private static final class UploadResult {
        boolean metadataSaved = true;
        final String id, name, text, message, layout;
        UploadResult(String id, String name, String text, String message) { this(id, name, text, message, null); }
        UploadResult(String id, String name, String text, String message, String layout) { this.id = id; this.name = name; this.text = text; this.message = message; this.layout = layout; }
    }
    private void reanalyze(String id, boolean detectPage) {
        activeOcrId = id; renderDocuments();
        loadFile(id, file -> runTask("Распознаём текст…", () -> {
            try {
                boolean pdf = file.name.toLowerCase(java.util.Locale.ROOT).endsWith(".pdf");
                if (pdf) return new UploadResult(id, file.name, LocalOcr.recognizePdf(getApplicationContext(), file.content, (page, total) -> taskMessage("Распознаём страницу " + page + " из " + total + "…")), "Распознавание завершено.");
                LocalOcr.ImageResult result = LocalOcr.recognizeImage(getApplicationContext(), file.content, detectPage);
                return new UploadResult(id, file.name, result.text, result.cropped ? "Границы документа найдены. Проверьте результат." : detectPage ? "Границы не найдены: распознано исходное фото." : "Распознано исходное фото без обрезки.", result.layout.toString());
            } finally { Arrays.fill(file.content, (byte) 0); }
        }, this::saveRecognizedAutomatically));
    }
    private void editRecognizedText(String id, String name) {
        if (masterKey == null || token == null) return;
        byte[] key = masterKey.clone(); VaultApi selectedApi = api; String selectedToken = token;
        runTask("Загружаем текст…", () -> {
            byte[] plain = null;
            try {
                byte[] encrypted = selectedApi.metadata(selectedToken, id);
                if (encrypted == null) throw new IllegalStateException("Сначала распознайте документ.");
                plain = VaultCrypto.decrypt(key, encrypted, "metadata:" + id);
                JSONObject metadata = new JSONObject(new String(plain, StandardCharsets.UTF_8));
                JSONObject layout = metadata.optJSONObject("ocrLayout");
                return new UploadResult(id, name, metadata.optString("text", ""), "Исправьте текст и при необходимости срок действия.", layout == null ? null : layout.toString());
            } finally { Arrays.fill(key, (byte) 0); if (plain != null) Arrays.fill(plain, (byte) 0); }
        }, this::confirmOcr);
    }
    private void saveRecognizedAutomatically(UploadResult result) {
        java.time.LocalDate detected = DateSuggestions.findExpiry(result.text);
        String previous = documentExpiry.getOrDefault(result.id, "");
        String expiry = previous.isEmpty() && detected != null ? detected.toString() : previous;
        saveOcr(result, expiry);
    }
    private AlertDialog confirmOcr(UploadResult result) {
        LinearLayout content = dialogBody();
        content.addView(label(result.message, 14, muted(), false));
        java.util.List<java.time.LocalDate> dates = DateSuggestions.find(result.text);
        section(content, "Срок действия");
        EditText expiry = new EditText(this); styleDialogField(expiry); expiry.setHint("ГГГГ-ММ-ДД"); expiry.setSingleLine(true); expiry.setText(documentExpiry.getOrDefault(result.id, "")); content.addView(expiry);
        if (!dates.isEmpty()) {
            HorizontalScrollView dateScroll = new HorizontalScrollView(this);
            LinearLayout choices = new LinearLayout(this); choices.setOrientation(LinearLayout.HORIZONTAL);
            for (int i = 0; i < Math.min(dates.size(), 12); i++) {
                String value = dates.get(i).toString(); Button choice = new Button(this); styleCompactButton(choice); choice.setText(value);
                choice.setOnClickListener(view -> expiry.setText(value)); choices.addView(choice);
            }
            dateScroll.addView(choices); content.addView(dateScroll);
            if (dates.size() > 12) { TextView more = new TextView(this); more.setText("Показаны первые 12 дат. Другую дату можно ввести вручную."); content.addView(more); }
        }
        space(content, 8);
        button(content, "Выбрать в календаре", false, () -> pickDate(expiry));
        section(content, "Распознанный текст");
        content.addView(label("Если изменить число слов, для наложения понадобится повторное распознавание.", 13, muted(), false));
        space(content, 8);
        EditText text = new EditText(this); styleDialogField(text); text.setText(result.text); text.setGravity(Gravity.TOP | Gravity.START); text.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES); content.addView(text, new LinearLayout.LayoutParams(-1, dp(180)));
        AlertDialog dialog = privateDialog().setTitle("Проверьте текст").setView(scrollable(content))
            .setNegativeButton("Не сохранять", (ignoredDialog, which) -> refresh("Текст OCR не сохранён."))
            .setPositiveButton("Сохранить", null).create();
        dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            String value = expiry.getText().toString().trim();
            if (!value.isEmpty()) try { java.time.LocalDate.parse(value); }
            catch (java.time.DateTimeException error) { expiry.setError("Укажите дату в формате ГГГГ-ММ-ДД"); return; }
            String corrected = text.getText().toString(); String layout = corrected.equals(result.text) ? result.layout : OcrOverlay.correctedLayout(result.layout, corrected);
            dialog.dismiss(); saveOcr(new UploadResult(result.id, result.name, corrected, result.message, layout), value);
        }));
        dialog.show();
        return dialog;
    }
    private void saveOcr(UploadResult result, String expiry) {
        if (masterKey == null || token == null) { status.setText("Хранилище заблокировано."); return; }
        if (!expiry.isEmpty()) try { java.time.LocalDate.parse(expiry); } catch (java.time.DateTimeException e) { status.setText("Неверная дата. Текст OCR не сохранён."); return; }
        byte[] key = masterKey.clone(); VaultApi selectedApi = api; String selectedToken = token; String identity = accountIdentity;
        runTask("Шифрование текста OCR…", () -> {
            try { return persistOcr(result, expiry, key, selectedApi, selectedToken, identity); }
            finally { Arrays.fill(key, (byte)0); }
        }, message -> { activeOcrId = null; renderDocuments(); if (!expiry.isEmpty() && !message.contains("не настроено")) enableReminders(); refresh(message); });
    }
    private String persistOcr(UploadResult result, String expiry, byte[] key, VaultApi selectedApi, String selectedToken, String identity) throws Exception {
        byte[] bytes = null, plain = null;
        try {
            byte[] old = selectedApi.metadata(selectedToken, result.id); JSONObject data;
            if (old == null) data = new JSONObject(); else { plain = VaultCrypto.decrypt(key, old, "metadata:" + result.id); data = new JSONObject(new String(plain, StandardCharsets.UTF_8)); }
            if (!data.has("name")) data.put("name", result.name);
            data.put("text", result.text).put("expiry", expiry);
            if (result.layout == null) data.remove("ocrLayout"); else data.put("ocrLayout", new JSONObject(result.layout));
            bytes = data.toString().getBytes(StandardCharsets.UTF_8);
            selectedApi.updateMetadata(selectedToken, result.id, VaultCrypto.encrypt(key, bytes, "metadata:" + result.id), old);
            if (identity != null) try { new ReminderStore(getApplicationContext()).put(identity, result.id, expiry); }
                catch (Exception e) { return "Данные сохранены, но напоминание не настроено."; }
            return expiry.isEmpty() ? "Текст сохранён. Срок действия автоматически не найден." : "Текст сохранён. Срок действия: " + expiry + ". Проверьте его в документе.";
        } finally { if (bytes != null) Arrays.fill(bytes, (byte) 0); if (plain != null) Arrays.fill(plain, (byte) 0); }
    }
    private void chooseDocument() {
        if (token == null || masterKey == null) { status.setText("Войдите и разблокируйте хранилище."); return; }
        if (documentIds.length == 0) { status.setText("Обновите список документов."); return; }
        privateDialog().setTitle("Выберите документ")
            .setItems(documentIds, (dialog, selected) -> download(documentIds[selected])).setNegativeButton("Отмена", null).show();
    }
    private void download(String id) {
        loadFile(id, file -> {
            if (pendingDocument != null) Arrays.fill(pendingDocument, (byte) 0);
            pendingDocument = file.content;
            Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT); intent.addCategory(Intent.CATEGORY_OPENABLE); intent.setType("application/octet-stream"); intent.putExtra(Intent.EXTRA_TITLE, file.name);
            startActivityForResult(intent, SAVE_DOCUMENT);
        });
    }
    private void preview(String id) { loadFile(id, this::showPreview); }
    private void exportDocument(String id) {
        LinearLayout panel = dialogBody();
        panel.addView(label("Формат файла", 13, muted(), true));
        android.widget.Spinner format = new android.widget.Spinner(this);
        format.setAdapter(new android.widget.ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, new String[]{"PDF", "PNG", "JPG"}));
        android.widget.CheckBox ocr = new android.widget.CheckBox(this); ocr.setText("С распознанным текстом поверх документа"); ocr.setChecked(true);
        TextView hint = label("Сохранятся все страницы.", 14, muted(), false);
        EditText page = new EditText(this); styleDialogField(page); page.setSingleLine(true);
        page.setInputType(InputType.TYPE_CLASS_NUMBER); page.setText("1"); page.setVisibility(View.GONE);
        page.setContentDescription("Номер страницы");
        format.setMinimumHeight(dp(48));
        panel.addView(format); panel.addView(ocr); space(panel, 10); panel.addView(hint); space(panel, 6); panel.addView(page);
        format.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(android.widget.AdapterView<?> parent, View view, int position, long itemId) {
                boolean pdf = DocumentExport.Format.values()[position] == DocumentExport.Format.PDF;
                page.setVisibility(pdf ? View.GONE : View.VISIBLE);
                hint.setText(pdf ? "Сохранятся все страницы." : "Номер страницы для экспорта");
            }
            @Override public void onNothingSelected(android.widget.AdapterView<?> parent) { }
        });
        AlertDialog export = privateDialog().setTitle("Экспорт документа").setView(scrollable(panel))
                .setNegativeButton("Отмена", null).setPositiveButton("Экспорт", null).create();
        export.setOnShowListener(ignored -> export.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            DocumentExport.Format chosen = DocumentExport.Format.values()[format.getSelectedItemPosition()];
            boolean withOcr = ocr.isChecked();
            final int index;
            try {
                index = chosen == DocumentExport.Format.PDF ? 1 : Integer.parseInt(page.getText().toString());
                if (index < 1 || index > 20) throw new IllegalArgumentException();
            } catch (IllegalArgumentException error) { page.setError("Укажите страницу от 1 до 20"); return; }
            export.dismiss();
            if (masterKey == null || token == null) return;
            loadFile(id, file -> {
                if (masterKey == null || token == null) { Arrays.fill(file.content, (byte) 0); return; }
                byte[] key = masterKey.clone(); VaultApi selectedApi = api; String selectedToken = token;
                runTask("Готовим экспорт " + chosen.name() + "…", () -> {
                    try {
                        JSONObject positions = null;
                        if (withOcr) {
                            byte[] encrypted = selectedApi.metadata(selectedToken, id);
                            if (encrypted != null) {
                                byte[] plain = VaultCrypto.decrypt(key, encrypted, "metadata:" + id);
                                try { positions = new JSONObject(new String(plain, StandardCharsets.UTF_8)).optJSONObject("ocrLayout"); }
                                finally { Arrays.fill(plain, (byte) 0); }
                            }
                        }
                        return new FileData(DocumentExport.filename(file.name, chosen), DocumentExport.convert(this, file.name, file.content, chosen, withOcr, positions, index));
                    } finally { Arrays.fill(key, (byte) 0); Arrays.fill(file.content, (byte) 0); }
                }, result -> {
                    if (masterKey == null) { Arrays.fill(result.content, (byte) 0); return; }
                    if (pendingDocument != null) Arrays.fill(pendingDocument, (byte) 0); pendingDocument = result.content;
                    Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT); intent.addCategory(Intent.CATEGORY_OPENABLE); intent.setType(chosen.mime); intent.putExtra(Intent.EXTRA_TITLE, result.name);
                    startActivityForResult(intent, SAVE_DOCUMENT);
                });
            });
        }));
        export.show();
    }
    private void previewWithOcr(String id) {
        if (masterKey == null || token == null) return;
        activeOcrId = id; renderDocuments();
        loadFile(id, file -> {
            if (masterKey == null || token == null) { Arrays.fill(file.content, (byte) 0); return; }
            if (file.name.toLowerCase(java.util.Locale.ROOT).endsWith(".pdf")) { activeOcrId = null; renderDocuments(); showPreview(file); return; }
            byte[] key = masterKey.clone(); VaultApi selectedApi = api; String selectedToken = token;
            runTask("Готовим просмотр с текстом…", () -> {
            byte[] plain = null; android.graphics.Bitmap image = null, overlay = null;
            try {
                if (file.name.toLowerCase(java.util.Locale.ROOT).endsWith(".pdf")) throw new IllegalArgumentException("Наложение OCR пока доступно для изображений.");
                byte[] encrypted = selectedApi.metadata(selectedToken, id);
                if (encrypted == null) throw new IllegalArgumentException("Сначала распознайте документ заново.");
                plain = VaultCrypto.decrypt(key, encrypted, "metadata:" + id); JSONObject metadata = new JSONObject(new String(plain, StandardCharsets.UTF_8)); JSONObject layout = metadata.optJSONObject("ocrLayout");
                if (layout == null || layout.optJSONArray("words") == null || layout.optJSONArray("words").length() == 0) throw new IllegalArgumentException("Нет координат текста. Распознайте документ заново и сохраните без правок.");
                image = LocalOcr.decodeImage(file.content); OcrOverlay.Rendered rendered = OcrOverlay.renderResult(image, layout); overlay = rendered.image;
                ByteArrayOutputStream output = new ByteArrayOutputStream(); if (!overlay.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, output)) throw new IllegalStateException("Не удалось подготовить просмотр.");
                return new FileData("Распознанный текст.png", output.toByteArray(), metadata.optString("text", ""), rendered.layout.toString());
            } finally { Arrays.fill(key, (byte) 0); Arrays.fill(file.content, (byte) 0); if (plain != null) Arrays.fill(plain, (byte) 0); if (image != null) image.recycle(); if (overlay != null) overlay.recycle(); }
            }, preview -> { activeOcrId = null; renderDocuments(); showPreview(preview); });
        });
    }
    private void loadFile(String id, Done<FileData> done) {
        byte[] key = masterKey.clone(); VaultApi selectedApi = api; String selectedToken = token;
        String displayName = null; for (int i = 0; i < documentIds.length; i++) if (documentIds[i].equals(id) && i < documentNames.length && !documentNames[i].equals(id)) { displayName = documentNames[i]; break; }
        final String selectedName = displayName;
        boolean needsThumbnail = !thumbnails.containsKey(id);
        runTask("Загрузка и расшифровка…", () -> {
            byte[] plain = null;
            try {
                plain = VaultCrypto.decrypt(key, selectedApi.download(selectedToken, id), "document:" + id);
                ByteBuffer buffer = ByteBuffer.wrap(plain);
                if (buffer.remaining() < 5) throw new IllegalArgumentException("Повреждён документ");
                int length = buffer.getInt();
                if (length < 1 || length > 4096 || length > buffer.remaining()) throw new IllegalArgumentException("Повреждён документ");
                byte[] nameBytes = new byte[length]; buffer.get(nameBytes);
                String name = new String(nameBytes, StandardCharsets.UTF_8).replace('\\', '/');
                name = name.substring(name.lastIndexOf('/') + 1);
                if (name.trim().isEmpty() || name.equals(".") || name.equals("..")) name = "document";
                byte[] content = new byte[buffer.remaining()]; buffer.get(content);
                if (needsThumbnail) {
                    try {
                        if (name.toLowerCase(java.util.Locale.ROOT).endsWith(".pdf")) PdfTextLayer.init(getApplicationContext());
                        String thumbnail = DocumentThumbnail.create(name, content);
                        if (!thumbnail.isEmpty()) writeProperty(selectedApi, selectedToken, key, id, "thumbnail", thumbnail);
                    } catch (Exception ignored) { /* A preview must also work without a metadata write. */ }
                }
                return new FileData(selectedName == null ? name : selectedName, content);
            } finally { Arrays.fill(key, (byte) 0); if (plain != null) Arrays.fill(plain, (byte) 0); }
        }, done);
    }
    private void showPreview(FileData file) {
        try {
            if (file.name.toLowerCase(java.util.Locale.ROOT).endsWith(".pdf")) { showPdfPreview(file); return; }
            android.graphics.BitmapFactory.Options bounds = new android.graphics.BitmapFactory.Options(); bounds.inJustDecodeBounds = true;
            android.graphics.BitmapFactory.decodeByteArray(file.content, 0, file.content.length, bounds);
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) throw new IllegalArgumentException("Формат не поддерживает просмотр. Сохраните файл на устройство.");
            android.graphics.BitmapFactory.Options options = new android.graphics.BitmapFactory.Options();
            JSONObject previewLayout = file.ocrLayout == null ? null : new JSONObject(file.ocrLayout);
            int referenceWidth = previewLayout == null ? bounds.outWidth : Math.max(1, Math.min(bounds.outWidth, previewLayout.optInt("sourceWidth", bounds.outWidth)));
            int referenceHeight = previewLayout == null ? bounds.outHeight : Math.max(1, Math.min(bounds.outHeight, previewLayout.optInt("sourceHeight", bounds.outHeight)));
            int sample = 1; while (((long) Math.max(referenceWidth, referenceHeight) + sample - 1) / sample > 2000) sample *= 2;
            options.inSampleSize = sample;
            android.graphics.Bitmap decoded = android.graphics.BitmapFactory.decodeByteArray(file.content, 0, file.content.length, options);
            if (decoded == null) throw new IllegalArgumentException("Не удалось открыть изображение.");
            int orientation = 1;
            try { orientation = new android.media.ExifInterface(new java.io.ByteArrayInputStream(file.content)).getAttributeInt(android.media.ExifInterface.TAG_ORIENTATION, 1); } catch (java.io.IOException ignored) { }
            android.graphics.Bitmap image;
            try { image = LocalOcr.orientBitmap(decoded, orientation); } catch (Throwable e) { decoded.recycle(); throw e; }
            if (image != decoded) decoded.recycle();
            ZoomImageView view = new ZoomImageView(this); view.setImageBitmap(image);
            if (previewLayout != null) view.setOcrLayout(previewLayout);
            LinearLayout content = previewBody(view, false);
            addZoomControls(content, view);
            if (file.ocrLayout != null) content.addView(label("Удерживайте слово и проведите по тексту, чтобы выделить.", 12, muted(), false));
            previewDialog = privateDialog().setTitle(file.name).setView(content).setPositiveButton("Закрыть", null).create();
            previewDialog.setOnDismissListener(d -> { view.setOcrLayout(null); view.setImageDrawable(null); image.recycle(); previewDialog = null; }); previewDialog.show();
        } catch (Exception e) { status.setText("Просмотр: " + e.getMessage()); }
        finally { Arrays.fill(file.content, (byte) 0); }
    }
    private LinearLayout previewBody(ZoomImageView image, boolean pdf) {
        LinearLayout content = column();
        content.setPadding(dp(12), dp(6), dp(12), dp(6));
        int available = getResources().getConfiguration().screenHeightDp - (pdf ? 320 : 272);
        image.setBackgroundColor(color(R.color.vault_field));
        content.addView(image, new LinearLayout.LayoutParams(-1, dp(Math.max(128, Math.min(660, available)))));
        space(content, 10);
        return content;
    }
    private void addZoomControls(LinearLayout content, ZoomImageView image) {
        LinearLayout controls = new LinearLayout(this); controls.setGravity(Gravity.CENTER);
        Button out = new Button(this); styleCompactButton(out); out.setText("−"); out.setContentDescription("Уменьшить документ");
        Button reset = new Button(this); styleCompactButton(reset); reset.setText("По размеру экрана");
        Button in = new Button(this); styleCompactButton(in); in.setText("+"); in.setContentDescription("Увеличить документ");
        out.setOnClickListener(v -> image.zoomOut()); reset.setOnClickListener(v -> image.resetZoom()); in.setOnClickListener(v -> image.zoomIn());
        controls.addView(out, new LinearLayout.LayoutParams(0, -2, 1));
        LinearLayout.LayoutParams middle = new LinearLayout.LayoutParams(0, -2, 3);
        middle.setMargins(dp(6), 0, dp(6), 0);
        controls.addView(reset, middle);
        controls.addView(in, new LinearLayout.LayoutParams(0, -2, 1)); content.addView(controls); space(content, 6);
    }
    private void showPdfPreview(FileData file) throws Exception {
        File directory = new File(getCacheDir(), "preview");
        if (!directory.isDirectory() && !directory.mkdirs()) throw new IllegalStateException("Не удалось подготовить просмотр");
        File temporary = File.createTempFile("preview-", ".pdf", directory);
        android.os.ParcelFileDescriptor descriptor = null; android.graphics.pdf.PdfRenderer renderer = null;
        try {
            try (java.io.FileOutputStream out = new java.io.FileOutputStream(temporary)) { out.write(file.content); }
            descriptor = android.os.ParcelFileDescriptor.open(temporary, android.os.ParcelFileDescriptor.MODE_READ_ONLY);
            renderer = new android.graphics.pdf.PdfRenderer(descriptor);
            if (renderer.getPageCount() < 1) throw new IllegalArgumentException("PDF не содержит страниц.");
            final android.os.ParcelFileDescriptor opened = descriptor; final android.graphics.pdf.PdfRenderer pdf = renderer;
            ZoomImageView image = new ZoomImageView(this);
            LinearLayout content = previewBody(image, true);
            addZoomControls(content, image);
            TextView pageLabel = label("", 14, muted(), true);
            pageLabel.setGravity(Gravity.CENTER); content.addView(pageLabel); space(content, 6);
            LinearLayout controls = new LinearLayout(this); Button previous = new Button(this), next = new Button(this); styleCompactButton(previous); styleCompactButton(next); previous.setText("Назад"); next.setText("Далее");
            controls.addView(previous, new LinearLayout.LayoutParams(0, -2, 1));
            controls.addView(new View(this), new LinearLayout.LayoutParams(dp(6), 1));
            controls.addView(next, new LinearLayout.LayoutParams(0, -2, 1)); content.addView(controls);
            int[] page = {0}; boolean[] closed = {false}; android.graphics.Bitmap[] shown = {null};
            Runnable render = () -> { try (android.graphics.pdf.PdfRenderer.Page current = pdf.openPage(page[0])) {
                float scale = Math.min(2f, 1800f / Math.max(current.getWidth(), current.getHeight()));
                android.graphics.Bitmap bitmap = android.graphics.Bitmap.createBitmap(Math.max(1, Math.round(current.getWidth() * scale)), Math.max(1, Math.round(current.getHeight() * scale)), android.graphics.Bitmap.Config.ARGB_8888);
                bitmap.eraseColor(Color.WHITE); current.render(bitmap, null, null, android.graphics.pdf.PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
                image.setOcrLayout(null); image.setImageBitmap(bitmap); if (shown[0] != null) shown[0].recycle(); shown[0] = bitmap;
                pageLabel.setText("Страница " + (page[0] + 1) + " из " + pdf.getPageCount()); previous.setEnabled(page[0] > 0); next.setEnabled(page[0] + 1 < pdf.getPageCount());
                final int index = page[0];
                executor.execute(() -> {
                    try {
                        PdfTextLayer.init(getApplicationContext());
                        try (com.tom_roush.pdfbox.pdmodel.PDDocument document = com.tom_roush.pdfbox.pdmodel.PDDocument.load(temporary)) {
                            JSONObject textLayout = PdfTextLayer.page(document, index);
                            runOnUiThread(() -> { if (!closed[0] && page[0] == index) image.setOcrLayout(textLayout); });
                        }
                    } catch (Exception ignored) { }
                });
            } catch (Exception e) { status.setText("Не удалось открыть страницу PDF."); } };
            previous.setOnClickListener(v -> { if (page[0] > 0) { page[0]--; render.run(); } }); next.setOnClickListener(v -> { if (page[0] + 1 < pdf.getPageCount()) { page[0]++; render.run(); } });
            previewDialog = privateDialog().setTitle(file.name).setView(content).setPositiveButton("Закрыть", null).create();
            previewDialog.setOnDismissListener(d -> { closed[0] = true; image.setOcrLayout(null); image.setImageDrawable(null); if (shown[0] != null) shown[0].recycle(); pdf.close(); try { opened.close(); } catch (java.io.IOException ignored) { } temporary.delete(); previewDialog = null; });
            previewDialog.show(); render.run();
        } catch (Exception e) { if (renderer != null) renderer.close(); if (descriptor != null) try { descriptor.close(); } catch (java.io.IOException ignored) { } temporary.delete(); throw e; }
    }
    private static final class FileData {
        final String name, ocrText, ocrLayout; final byte[] content;
        FileData(String name, byte[] content) { this(name, content, null); }
        FileData(String name, byte[] content, String ocrText) { this(name, content, ocrText, null); }
        FileData(String name, byte[] content, String ocrText, String ocrLayout) { this.name = name; this.content = content; this.ocrText = ocrText; this.ocrLayout = ocrLayout; }
    }
    private String fileName(Uri uri) {
        try (Cursor cursor = getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst() && cursor.getString(0) != null) return cursor.getString(0);
        }
        return "document";
    }
    private byte[] readBounded(Uri uri) throws Exception {
        try (InputStream in = getContentResolver().openInputStream(uri); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            if (in == null) throw new IllegalStateException("Не удалось открыть файл");
            byte[] buffer = new byte[8192]; int n; int total = 0;
            while ((n = in.read(buffer)) != -1) { total += n; if (total > MAX_FILE_BYTES) throw new IllegalArgumentException("Размер файла превышает 15 МиБ"); out.write(buffer, 0, n); }
            return out.toByteArray();
        }
    }
    private void lock() { dismissVaultDialogs(); activeDocumentDrag=null; if (previewDialog != null) previewDialog.dismiss(); if (masterKey != null) Arrays.fill(masterKey, (byte) 0); if (pendingDocument != null) Arrays.fill(pendingDocument, (byte) 0); masterKey = null; pendingDocument = null; activeOcrId = null; documentIds = new String[0]; documentNames = new String[0]; favorites.clear(); thumbnails.clear(); documentExpiry.clear(); documentText.clear(); documentFolders.clear(); savedFolders.clear(); selectedFolder = null; searchField.setText(""); renderDocuments(); updateScreen(); status.setText("Хранилище заблокировано."); }
    @Override protected void onDestroy() { dismissVaultDialogs(); activeDocumentDrag=null; if (previewDialog != null) previewDialog.dismiss(); if (masterKey != null) Arrays.fill(masterKey, (byte) 0); if (pendingDocument != null) Arrays.fill(pendingDocument, (byte) 0); masterKey = null; pendingDocument = null; token = null; executor.shutdownNow(); super.onDestroy(); }
}
