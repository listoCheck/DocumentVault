package ru.documentvault.android;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.content.res.Configuration;
import androidx.core.graphics.ColorUtils;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.TextView;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.Before;
import org.junit.After;
import org.junit.runner.RunWith;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.Assert.*;
import static org.junit.Assume.assumeTrue;

@RunWith(AndroidJUnit4.class)
public final class DeviceUiTest {
    @Before public void clearSavedSessionBeforeTest() {
        new SessionStore(InstrumentationRegistry.getInstrumentation().getTargetContext()).clear();
    }
    @After public void clearSavedSessionAfterTest() {
        new SessionStore(InstrumentationRegistry.getInstrumentation().getTargetContext()).clear();
    }
    @Test public void textAndActionsRemainReadableInBothThemes() {
        Context app = InstrumentationRegistry.getInstrumentation().getTargetContext();
        for (int mode : new int[]{Configuration.UI_MODE_NIGHT_NO, Configuration.UI_MODE_NIGHT_YES}) {
            Configuration config = new Configuration(app.getResources().getConfiguration());
            config.uiMode = (config.uiMode & ~Configuration.UI_MODE_NIGHT_MASK) | mode;
            Context theme = app.createConfigurationContext(config);
            int surface = theme.getColor(R.color.vault_surface);
            assertEquals(mode == Configuration.UI_MODE_NIGHT_YES, ColorUtils.calculateLuminance(surface) < .5);
            for (int[] pair : new int[][]{
                    {R.color.vault_ink, R.color.vault_canvas}, {R.color.vault_muted, R.color.vault_field},
                    {R.color.vault_accent, R.color.vault_selected}, {R.color.vault_on_accent, R.color.vault_accent},
                    {R.color.vault_danger, R.color.vault_danger_bg}}) {
                double contrast = ColorUtils.calculateContrast(theme.getColor(pair[0]), theme.getColor(pair[1]));
                assertTrue(theme.getResources().getResourceEntryName(pair[0]) + " contrast " + contrast, contrast >= 4.5);
            }
        }
    }

    @Test public void registersNewAccountAndRecoversKey() throws Exception {
        Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
        assumeTrue("true".equals(InstrumentationRegistry.getArguments().getString("network")));
        String root = "http://127.0.0.1:17070", username = "reg" + UUID.randomUUID().toString().replace("-", ""), pass = "login-password-123", recovery = "recovery-password-123";
        Intent intent = new Intent(instrumentation.getTargetContext(), MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        Activity activity = instrumentation.startActivitySync(intent);
        try {
            instrumentation.runOnMainSync(() -> activity.getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON));
            waitFor(instrumentation, activity, "Создать аккаунт");
            instrumentation.runOnMainSync(() -> findByText(activity.getWindow().getDecorView(), "Создать аккаунт").performClick());
            waitFor(instrumentation, activity, "Зарегистрироваться");
            instrumentation.runOnMainSync(() -> {
                View view = activity.getWindow().getDecorView();
                ((EditText)findByHint(view, "https://example.com")).setText(root);
                ((EditText)findByHint(view, "От 3 до 40 латинских символов")).setText(username);
                ((EditText)findByHint(view, "Не менее 12 символов")).setText(pass);
                ((EditText)findByHint(view, "Отдельный пароль")).setText(recovery);
                ((EditText)findByHint(view, "Повторите пароль")).setText(recovery);
                findByText(view, "Зарегистрироваться").performClick();
            });
            waitFor(instrumentation, activity, "Войти");
            VaultApi api = new VaultApi(root); String token = api.login(username, pass);
            assertEquals(32, api.unlock(token, recovery.toCharArray()).length);
        } finally { activity.finish(); }
    }
    @Test public void loginUnlockAndDisplayEncryptedDocumentName() throws Exception {
        Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
        assumeTrue("true".equals(InstrumentationRegistry.getArguments().getString("network")));
        String root = "http://127.0.0.1:17070", username = "ui" + UUID.randomUUID().toString().replace("-", ""), pass = "test-login-password", recovery = "recovery-password-123";
        byte[] key = new byte[32], salt = new byte[16]; new SecureRandom().nextBytes(key); new SecureRandom().nextBytes(salt);
        byte[] wrapped = VaultCrypto.encrypt(VaultCrypto.derive(recovery.toCharArray(), salt), key, "master-key");
        byte[] body = new JSONObject().put("username", username).put("password", pass).put("recoverySalt", Base64.getEncoder().encodeToString(salt)).put("wrappedKey", Base64.getEncoder().encodeToString(wrapped)).toString().getBytes(StandardCharsets.UTF_8);
        HttpURLConnection conn = (HttpURLConnection) new URL(root + "/v1/accounts").openConnection();
        conn.setRequestMethod("POST"); conn.setRequestProperty("Content-Type", "application/json"); conn.setDoOutput(true);
        try { conn.getOutputStream().write(body); assertEquals(201, conn.getResponseCode()); } finally { conn.disconnect(); }
        VaultApi api = new VaultApi(root); String token = api.login(username, pass); String id = UUID.randomUUID().toString();
        api.upload(token, id, VaultCrypto.encrypt(key, "synthetic".getBytes(StandardCharsets.UTF_8), "document:" + id));
        byte[] metadata = new JSONObject().put("name", "Пример документа.pdf").put("text", "Тестовая запись Иванов").put("expiry", "").toString().getBytes(StandardCharsets.UTF_8);
        api.saveMetadata(token, id, VaultCrypto.encrypt(key, metadata, "metadata:" + id));

        Intent intent = new Intent(instrumentation.getTargetContext(), MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        Activity activity = instrumentation.startActivitySync(intent);
        try {
            instrumentation.runOnMainSync(() -> activity.getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON));
            waitFor(instrumentation, activity, "Войти");
            instrumentation.runOnMainSync(() -> {
                ((EditText)findByHint(activity.getWindow().getDecorView(), "https://example.com")).setText(root);
                ((EditText)findByHint(activity.getWindow().getDecorView(), "Ваш логин")).setText(username);
                ((EditText)findByHint(activity.getWindow().getDecorView(), "Пароль входа")).setText(pass);
                findByText(activity.getWindow().getDecorView(), "Войти").performClick();
            });
            waitFor(instrumentation, activity, "Разблокировать");
            instrumentation.runOnMainSync(() -> {
                ((EditText)findByHint(activity.getWindow().getDecorView(), "Ваш пароль восстановления")).setText(recovery);
                findByText(activity.getWindow().getDecorView(), "Разблокировать").performClick();
            });
            waitFor(instrumentation, activity, "Пример документа.pdf");
            instrumentation.runOnMainSync(() -> {
                assertNotNull(findByText(activity.getWindow().getDecorView(), "Мои документы"));
                assertNotNull(findByText(activity.getWindow().getDecorView(), "Камера"));
                EditText search = (EditText) findByHint(activity.getWindow().getDecorView(), "Поиск по документам");
                search.setText("1ванов");
                assertNotNull(findByText(activity.getWindow().getDecorView(), "Пример документа.pdf"));
                search.setText("отсутствует");
                assertNotNull(findByText(activity.getWindow().getDecorView(), "Ничего не найдено. Попробуйте другой запрос."));
                MainActivity main = (MainActivity) activity;
                main.getOnBackPressedDispatcher().onBackPressed();
                assertEquals("", search.getText().toString());
                View content = activity.getWindow().getDecorView();
                assertNull(findByText(content, "Настроить биометрию"));
                content.findViewWithTag("account-menu").performClick();
                assertNotNull(findByText(content, "Настроить биометрию"));
                main.getOnBackPressedDispatcher().onBackPressed();
                assertNull(findByText(content, "Настроить биометрию"));
                findByText(activity.getWindow().getDecorView(), "Заблокировать").performClick();
                assertNull(findByText(activity.getWindow().getDecorView(), "Пример документа.pdf"));
            });
        } finally { activity.finish(); }
    }
    static void waitFor(Instrumentation instrumentation, Activity activity, String text) throws Exception {
        long until = System.currentTimeMillis() + 30000;
        while (System.currentTimeMillis() < until) {
            AtomicReference<View> found = new AtomicReference<>();
            instrumentation.runOnMainSync(() -> found.set(findByText(activity.getWindow().getDecorView(), text)));
            if (found.get() != null) return;
            Thread.sleep(100);
        }
        fail("View not found: " + text);
    }
    static View findByText(View root, String text) {
        if (root instanceof TextView && root.isShown() && text.contentEquals(((TextView)root).getText())) return root;
        if (root instanceof ViewGroup) for (int i = 0; i < ((ViewGroup)root).getChildCount(); i++) { View found = findByText(((ViewGroup)root).getChildAt(i), text); if (found != null) return found; }
        return null;
    }
    static View findByHint(View root, String hint) {
        if (root instanceof EditText && root.isShown() && hint.contentEquals(((EditText)root).getHint())) return root;
        if (root instanceof ViewGroup) for (int i = 0; i < ((ViewGroup)root).getChildCount(); i++) { View found = findByHint(((ViewGroup)root).getChildAt(i), hint); if (found != null) return found; }
        return null;
    }
}
