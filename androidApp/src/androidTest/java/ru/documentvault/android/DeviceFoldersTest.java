package ru.documentvault.android;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Instrumentation;
import android.content.Intent;
import android.graphics.Bitmap;
import android.view.View;
import android.widget.EditText;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.Before;
import org.junit.After;
import org.junit.runner.RunWith;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.Assert.*;
import static org.junit.Assume.assumeTrue;

@RunWith(AndroidJUnit4.class)
public final class DeviceFoldersTest {
    @Before public void clearSavedSessionBeforeTest() {
        new SessionStore(InstrumentationRegistry.getInstrumentation().getTargetContext()).clear();
    }
    @After public void clearSavedSessionAfterTest() {
        new SessionStore(InstrumentationRegistry.getInstrumentation().getTargetContext()).clear();
    }
    @Test public void folderFilteringAndPreviewUseEncryptedMetadata() throws Exception {
        Instrumentation runner = InstrumentationRegistry.getInstrumentation();
        assumeTrue("true".equals(InstrumentationRegistry.getArguments().getString("network")));
        String root = "http://127.0.0.1:17070", user = "folder" + UUID.randomUUID().toString().replace("-", "");
        String password = "test-login-password", recovery = "recovery-password-123";
        VaultApi api = new VaultApi(root); api.register(user, password, recovery.toCharArray()); String token = api.login(user, password);
        byte[] key = api.unlock(token, recovery.toCharArray()); String id = UUID.randomUUID().toString();
        String folderId = UUID.randomUUID().toString(); byte[] folderName = "folder".getBytes(StandardCharsets.UTF_8);
        byte[] folderPayload = ByteBuffer.allocate(4 + folderName.length).putInt(folderName.length).put(folderName).array();
        api.upload(token, folderId, VaultCrypto.encrypt(key, folderPayload, "document:" + folderId));
        byte[] folderMetadata = new JSONObject().put("recordType", "documentvault.folder.v1").put("folder", "Пустая").toString().getBytes(StandardCharsets.UTF_8);
        api.saveMetadata(token, folderId, VaultCrypto.encrypt(key, folderMetadata, "metadata:" + folderId));
        Bitmap bitmap = Bitmap.createBitmap(1400, 350, Bitmap.Config.ARGB_8888); bitmap.eraseColor(android.graphics.Color.WHITE);
        android.graphics.Canvas canvas = new android.graphics.Canvas(bitmap); android.graphics.Paint paint = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG); paint.setColor(android.graphics.Color.BLACK); paint.setTextSize(100); canvas.drawText("DOCUMENT 2030", 40, 180, paint);
        ByteArrayOutputStream stream = new ByteArrayOutputStream(); assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream)); bitmap.recycle();
        byte[] name = "Пример.png".getBytes(StandardCharsets.UTF_8), content = stream.toByteArray();
        byte[] payload = ByteBuffer.allocate(4 + name.length + content.length).putInt(name.length).put(name).put(content).array();
        api.upload(token, id, VaultCrypto.encrypt(key, payload, "document:" + id));
        LocalOcr.ImageResult recognized = LocalOcr.recognizeImage(runner.getTargetContext(), content);
        assertTrue(recognized.layout.getJSONArray("words").length() > 0);
        byte[] metadata = new JSONObject().put("name", "Пример.png").put("text", "тестовый договор").put("expiry", "").put("folder", "Работа").put("ocrLayout", recognized.layout).toString().getBytes(StandardCharsets.UTF_8);
        api.saveMetadata(token, id, VaultCrypto.encrypt(key, metadata, "metadata:" + id));
        Activity activity = runner.startActivitySync(new Intent(runner.getTargetContext(), MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
        runner.runOnMainSync(() -> activity.getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON));
        try {
            DeviceUiTest.waitFor(runner, activity, "Войти");
            runner.runOnMainSync(() -> {
                ((EditText) DeviceUiTest.findByHint(activity.getWindow().getDecorView(), "https://example.com")).setText(root);
                ((EditText) DeviceUiTest.findByHint(activity.getWindow().getDecorView(), "Ваш логин")).setText(user);
                ((EditText) DeviceUiTest.findByHint(activity.getWindow().getDecorView(), "Пароль входа")).setText(password);
                DeviceUiTest.findByText(activity.getWindow().getDecorView(), "Войти").performClick();
            });
            DeviceUiTest.waitFor(runner, activity, "Разблокировать");
            runner.runOnMainSync(() -> {
                ((EditText) DeviceUiTest.findByHint(activity.getWindow().getDecorView(), "Ваш пароль восстановления")).setText(recovery);
                DeviceUiTest.findByText(activity.getWindow().getDecorView(), "Разблокировать").performClick();
            });
            DeviceUiTest.waitFor(runner, activity, "Пример.png");
            DeviceUiTest.waitFor(runner, activity, "Пустая");
            waitIdle(runner, activity);
            runner.runOnMainSync(() -> DeviceUiTest.findByText(activity.getWindow().getDecorView(), "☆").performClick());
            waitIdle(runner, activity);
            DeviceUiTest.waitFor(runner, activity, "★");
            assertTrue(new JSONObject(new String(VaultCrypto.decrypt(key, api.metadata(token, id),
                    "metadata:" + id), StandardCharsets.UTF_8)).getBoolean("favorite"));
            java.lang.reflect.Field dialogs = MainActivity.class.getDeclaredField("vaultDialogs");
            dialogs.setAccessible(true);
            for (String target : new String[]{"Без текста", "Все файлы"}) {
                boolean reset = target.equals("Все файлы");
                runner.runOnMainSync(() -> DeviceUiTest.findByText(activity.getWindow().getDecorView(),
                        reset ? "Без текста ▾" : "Все файлы ▾").performClick());
                runner.waitForIdleSync();
                runner.runOnMainSync(() -> {
                    try {
                        for (Object value : new java.util.ArrayList<>((java.util.Set<?>)dialogs.get(activity))) {
                            AlertDialog dialog = (AlertDialog)value;
                            if (!dialog.isShowing() || dialog.getListView() == null) continue;
                            android.widget.ListView list = dialog.getListView();
                            for (int j = 0; j < list.getCount(); j++) {
                                if (target.equals(list.getItemAtPosition(j))) {
                                    list.performItemClick(list.getChildAt(j), j, j);
                                    return;
                                }
                            }
                        }
                        throw new AssertionError(target);
                    } catch (IllegalAccessException e) { throw new AssertionError(e); }
                });
                runner.waitForIdleSync();
                runner.runOnMainSync(() -> assertTrue(reset == (DeviceUiTest.findByText(
                        activity.getWindow().getDecorView(), "Пример.png") != null)));
            }
            api.moveToTrash(token, id);
            runner.runOnMainSync(() -> DeviceUiTest.findByText(activity.getWindow().getDecorView(), "Корзина").performClick());
            waitIdle(runner, activity);
            java.lang.reflect.Field trash = MainActivity.class.getDeclaredField("trashDialog");
            trash.setAccessible(true);
            runner.runOnMainSync(() -> {
                try {
                    android.app.AlertDialog dialog = (android.app.AlertDialog)trash.get(activity);
                    assertTrue(dialog.isShowing());
                    assertTrue(dialog.getListView().getItemAtPosition(0).toString().startsWith("Пример.png"));
                    dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick();
                } catch (IllegalAccessException e) { throw new AssertionError(e); }
            });
            waitIdle(runner, activity);
            assertTrue(api.trash(token, key).isEmpty());
            assertTrue(api.list(token).toString().contains(id));
            String remoteId = UUID.randomUUID().toString();
            api.upload(token, remoteId, VaultCrypto.encrypt(key, folderPayload, "document:" + remoteId));
            byte[] remoteMetadata = new JSONObject().put("recordType", "documentvault.folder.v1").put("folder", "С другого устройства").toString().getBytes(StandardCharsets.UTF_8);
            api.saveMetadata(token, remoteId, VaultCrypto.encrypt(key, remoteMetadata, "metadata:" + remoteId));
            DeviceUiTest.waitFor(runner, activity, "С другого устройства");
            runner.runOnMainSync(() -> assertNull("Encrypted folder records must not be shown as files", DeviceUiTest.findByText(activity.getWindow().getDecorView(), folderId)));
            runner.runOnMainSync(() -> {
                assertNotNull(DeviceUiTest.findByText(activity.getWindow().getDecorView(), "Работа"));
                DeviceUiTest.findByText(activity.getWindow().getDecorView(), "Без папки").performClick();
                assertNull(DeviceUiTest.findByText(activity.getWindow().getDecorView(), "Пример.png"));
                EditText search = (EditText) DeviceUiTest.findByHint(activity.getWindow().getDecorView(), "Поиск по документам");
                search.setText("договор"); assertNotNull(DeviceUiTest.findByText(activity.getWindow().getDecorView(), "Пример.png")); search.setText("");
                DeviceUiTest.findByText(activity.getWindow().getDecorView(), "Работа").performClick();
                assertNotNull(DeviceUiTest.findByText(activity.getWindow().getDecorView(), "Пример.png"));
                ((EditText) DeviceUiTest.findByHint(activity.getWindow().getDecorView(), "Поиск по документам")).setText("договор");
                assertNotNull(DeviceUiTest.findByText(activity.getWindow().getDecorView(), "Пример.png"));
                try {
                    java.lang.reflect.Method actions = MainActivity.class.getDeclaredMethod("showDocumentActions", String.class, String.class); actions.setAccessible(true);
                    AlertDialog dialog = (AlertDialog) actions.invoke(activity, id, "Пример.png");
                    assertNotNull(DeviceUiTest.findByText(dialog.getWindow().getDecorView(), "Переименовать")); dialog.dismiss();
                } catch (ReflectiveOperationException e) { throw new AssertionError(e); }
                try { java.lang.reflect.Method preview = MainActivity.class.getDeclaredMethod("preview", String.class); preview.setAccessible(true); preview.invoke(activity, id); }
                catch (ReflectiveOperationException e) { throw new AssertionError(e); }
            });
            java.lang.reflect.Field field = MainActivity.class.getDeclaredField("previewDialog"); field.setAccessible(true);
            boolean opened = false; long deadline = System.currentTimeMillis() + 15000;
            while (System.currentTimeMillis() < deadline && !opened) {
                AtomicReference<Boolean> shown = new AtomicReference<>(false);
                runner.runOnMainSync(() -> { try { AlertDialog dialog = (AlertDialog) field.get(activity); shown.set(dialog != null && dialog.isShowing()); } catch (IllegalAccessException e) { throw new AssertionError(e); } });
                opened = shown.get(); if (!opened) Thread.sleep(100);
            }
            assertTrue("Image preview must open", opened);
            runner.runOnMainSync(() -> {
                try {
                    ((AlertDialog) field.get(activity)).dismiss();
                    java.lang.reflect.Method overlay = MainActivity.class.getDeclaredMethod("previewWithOcr", String.class); overlay.setAccessible(true); overlay.invoke(activity, id);
                } catch (ReflectiveOperationException e) { throw new AssertionError(e); }
            });
            opened = false; deadline = System.currentTimeMillis() + 15000;
            while (System.currentTimeMillis() < deadline && !opened) {
                AtomicReference<Boolean> shown = new AtomicReference<>(false);
                runner.runOnMainSync(() -> { try { AlertDialog dialog = (AlertDialog) field.get(activity); shown.set(dialog != null && dialog.isShowing()); } catch (IllegalAccessException e) { throw new AssertionError(e); } });
                opened = shown.get(); if (!opened) Thread.sleep(100);
            }
            assertTrue("OCR overlay must open", opened);
            runner.runOnMainSync(() -> {
                try {
                    ((AlertDialog) field.get(activity)).dismiss();
                    java.lang.reflect.Method move = MainActivity.class.getDeclaredMethod("saveFolder", String.class, String.class); move.setAccessible(true); move.invoke(activity, id, "Личное");
                } catch (ReflectiveOperationException e) { throw new AssertionError(e); }
            });
            JSONObject stored = null; deadline = System.currentTimeMillis() + 15000;
            while (System.currentTimeMillis() < deadline) {
                byte[] encrypted = api.metadata(token, id);
                byte[] plain = VaultCrypto.decrypt(key, encrypted, "metadata:" + id);
                try { stored = new JSONObject(new String(plain, StandardCharsets.UTF_8)); } finally { java.util.Arrays.fill(plain, (byte) 0); }
                if ("Личное".equals(stored.optString("folder"))) break;
                Thread.sleep(100);
            }
            assertNotNull(stored); assertEquals("Личное", stored.getString("folder")); assertEquals("тестовый договор", stored.getString("text"));
            DeviceUiTest.waitFor(runner, activity, "Личное");
            runner.runOnMainSync(() -> { try { java.lang.reflect.Method rename = MainActivity.class.getDeclaredMethod("saveName", String.class, String.class); rename.setAccessible(true); rename.invoke(activity, id, "Новый.png"); } catch (ReflectiveOperationException e) { throw new AssertionError(e); } });
            deadline = System.currentTimeMillis() + 15000;
            while (System.currentTimeMillis() < deadline) {
                byte[] plain = VaultCrypto.decrypt(key, api.metadata(token, id), "metadata:" + id);
                try { stored = new JSONObject(new String(plain, StandardCharsets.UTF_8)); } finally { java.util.Arrays.fill(plain, (byte) 0); }
                if ("Новый.png".equals(stored.optString("name"))) break;
                Thread.sleep(100);
            }
            assertEquals("Новый.png", stored.getString("name")); assertEquals("Личное", stored.getString("folder")); assertEquals("тестовый договор", stored.getString("text"));
            DeviceUiTest.waitFor(runner, activity, "Новый.png");
            Class<?> uploadClass = Class.forName("ru.documentvault.android.MainActivity$UploadResult");
            java.lang.reflect.Constructor<?> upload = uploadClass.getDeclaredConstructor(String.class, String.class, String.class, String.class); upload.setAccessible(true);
            Object corrected = upload.newInstance(id, "Новый.png", "исправленный договор", "");
            runner.runOnMainSync(() -> { try { java.lang.reflect.Method save = MainActivity.class.getDeclaredMethod("saveOcr", uploadClass, String.class); save.setAccessible(true); save.invoke(activity, corrected, ""); } catch (ReflectiveOperationException e) { throw new AssertionError(e); } });
            deadline = System.currentTimeMillis() + 15000;
            while (System.currentTimeMillis() < deadline) {
                byte[] plain = VaultCrypto.decrypt(key, api.metadata(token, id), "metadata:" + id);
                try { stored = new JSONObject(new String(plain, StandardCharsets.UTF_8)); } finally { java.util.Arrays.fill(plain, (byte) 0); }
                if ("исправленный договор".equals(stored.optString("text"))) break;
                Thread.sleep(100);
            }
            assertEquals("исправленный договор", stored.getString("text")); assertEquals("Личное", stored.getString("folder")); assertEquals("Новый.png", stored.getString("name")); assertFalse(stored.has("ocrLayout"));
            DeviceUiTest.waitFor(runner,activity,"Новый.png");
            waitIdle(runner,activity);
            byte[] ciphertextBefore=api.download(token,id);
            java.lang.reflect.Method beginDrag=MainActivity.class.getDeclaredMethod("prepareDocumentDrag",String.class);beginDrag.setAccessible(true);
            java.lang.reflect.Method drop=MainActivity.class.getDeclaredMethod("completeDocumentDrop",Object.class,String.class);drop.setAccessible(true);
            runner.runOnMainSync(() -> { try {
                Object drag=beginDrag.invoke(activity,id);assertNotNull(drag);
                assertEquals(false,drop.invoke(activity,new Object(),""));
                assertEquals(false,drop.invoke(activity,drag,"Личное"));
                assertEquals(true,drop.invoke(activity,drag,""));
            } catch(ReflectiveOperationException error) { throw new AssertionError(error); } });
            DeviceUiTest.waitFor(runner,activity,"Новый.png");
            deadline=System.currentTimeMillis()+15000;
            while(System.currentTimeMillis()<deadline) {
                byte[] plain=VaultCrypto.decrypt(key,api.metadata(token,id),"metadata:"+id);
                try { stored=new JSONObject(new String(plain,StandardCharsets.UTF_8)); } finally { java.util.Arrays.fill(plain,(byte)0); }
                if (stored.optString("folder").isEmpty()) break;
                Thread.sleep(100);
            }
            assertEquals("",stored.getString("folder"));assertEquals("исправленный договор",stored.getString("text"));
            assertArrayEquals(ciphertextBefore,api.download(token,id));
            waitIdle(runner,activity);
            // Exercise the real picker callback with two provider URIs and a duplicate.
            java.io.File camera = new java.io.File(activity.getCacheDir(), "camera");
            camera.mkdirs();
            Intent picked = new Intent();
            android.content.ClipData clips = null;
            for (String filename : new String[]{"BatchA.png", "BatchB.png"}) {
                java.io.File local = new java.io.File(camera, filename);
                java.nio.file.Files.write(local.toPath(), content);
                android.net.Uri uri = androidx.core.content.FileProvider.getUriForFile(activity, activity.getPackageName()+".files", local);
                if (clips == null) { clips = android.content.ClipData.newRawUri("files", uri); picked.setData(uri); }
                else clips.addItem(new android.content.ClipData.Item(uri));
            }
            picked.setClipData(clips);
            int beforeCount = api.list(token).length();
            runner.runOnMainSync(() -> ((MainActivity)activity).onActivityResult(100, Activity.RESULT_OK, picked));
            waitIdle(runner, activity);
            assertEquals(beforeCount + 2, api.list(token).length());
            int thumbs = 0;
            org.json.JSONArray rows = api.list(token);
            for (int r = 0; r < rows.length(); r++) {
                String uploaded = rows.getJSONObject(r).getString("id");
                byte[] enc = api.metadata(token, uploaded);
                if (enc == null) continue;
                JSONObject info = new JSONObject(new String(VaultCrypto.decrypt(key, enc, "metadata:"+uploaded), StandardCharsets.UTF_8));
                if (!info.optString("name").startsWith("Batch")) continue;
                assertNotNull(DocumentThumbnail.decode(info.getString("thumbnail")));
                assertFalse(info.getString("text").isEmpty());
                thumbs++;
            }
            assertEquals(2, thumbs);
            // The persistent empty directory remains a valid target after returning to the root.
            DeviceUiTest.waitFor(runner,activity,"Новый.png");
            runner.runOnMainSync(() -> { try {
                Object drag=beginDrag.invoke(activity,id);assertNotNull(drag);assertEquals(true,drop.invoke(activity,drag,"Пустая"));
            } catch(ReflectiveOperationException error) { throw new AssertionError(error); } });
            deadline=System.currentTimeMillis()+15000;
            while(System.currentTimeMillis()<deadline) {
                byte[] plain=VaultCrypto.decrypt(key,api.metadata(token,id),"metadata:"+id);
                try { stored=new JSONObject(new String(plain,StandardCharsets.UTF_8)); } finally { java.util.Arrays.fill(plain,(byte)0); }
                if ("Пустая".equals(stored.optString("folder"))) break;
                Thread.sleep(100);
            }
            assertEquals("Пустая",stored.getString("folder"));assertEquals("Новый.png",stored.getString("name"));
            waitIdle(runner,activity);DeviceUiTest.waitFor(runner,activity,"Новый.png");
            runner.runOnMainSync(() -> { try {
                View title=DeviceUiTest.findByText(activity.getWindow().getDecorView(),"Новый.png");
                assertTrue(((View)title.getParent().getParent()).isLongClickable());
                Object drag=beginDrag.invoke(activity,id);assertNotNull(drag);
                java.lang.reflect.Method lock=MainActivity.class.getDeclaredMethod("lock");lock.setAccessible(true);lock.invoke(activity);
                assertEquals(false,drop.invoke(activity,drag,""));
            } catch(ReflectiveOperationException error) { throw new AssertionError(error); } });
        } finally { activity.finish(); java.util.Arrays.fill(key, (byte) 0); java.util.Arrays.fill(payload, (byte) 0); }
    }
    private static void waitIdle(Instrumentation runner,Activity activity) throws Exception {
        java.lang.reflect.Field busy=MainActivity.class.getDeclaredField("busy");busy.setAccessible(true);
        long deadline=System.currentTimeMillis()+90000;
        while(System.currentTimeMillis()<deadline) {
            java.util.concurrent.atomic.AtomicBoolean value=new java.util.concurrent.atomic.AtomicBoolean(true);
            runner.runOnMainSync(() -> { try { value.set(busy.getBoolean(activity)); } catch(IllegalAccessException error) { throw new AssertionError(error); } });
            if (!value.get()) return;
            Thread.sleep(50);
        }
        fail("Folder operation did not finish");
    }

}
