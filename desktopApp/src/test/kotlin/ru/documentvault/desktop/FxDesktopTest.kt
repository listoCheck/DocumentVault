package ru.documentvault.desktop

import javafx.application.Platform
import javafx.scene.Node
import javafx.scene.SnapshotParameters
import javafx.scene.control.Button
import javafx.scene.control.Label
import javafx.scene.control.ListView
import javafx.scene.control.TextField
import javafx.scene.image.WritableImage
import javafx.stage.Stage
import org.junit.jupiter.api.io.TempDir
import ru.documentvault.core.VaultCrypto
import ru.documentvault.server.VaultServer
import java.awt.image.BufferedImage
import java.nio.file.Path
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import java.util.prefs.Preferences
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class FxDesktopTest {
    @TempDir lateinit var temp: Path
    private fun fx(action: () -> Unit) {
        val latch = CountDownLatch(1); val error = AtomicReference<Throwable>()
        Platform.runLater { try { action() } catch (e: Throwable) { error.set(e) } finally { latch.countDown() } }
        check(latch.await(20, TimeUnit.SECONDS)); error.get()?.let { throw it }
    }
    @Test fun `javafx app switches theme and reads encrypted test document`() {
        val server = VaultServer(temp.resolve("server.db")).app(); server.start("127.0.0.1", 0)
        val address = "http://127.0.0.1:${server.port()}"; val api = VaultApi(address)
        val password = "test-login-password"; val recovery = "recovery-password-123"
        api.register("fxuser", password, recovery.toCharArray())
        val token = api.login("fxuser", password); val master = api.unlock(token, recovery.toCharArray()); val id = UUID.randomUUID().toString()
        val pdf = java.io.ByteArrayOutputStream()
        org.apache.pdfbox.pdmodel.PDDocument().use { document ->
            val first = org.apache.pdfbox.pdmodel.PDPage(); document.addPage(first); document.addPage(org.apache.pdfbox.pdmodel.PDPage())
            org.apache.pdfbox.pdmodel.PDPageContentStream(document, first).use { stream ->
                stream.beginText(); stream.setFont(org.apache.pdfbox.pdmodel.font.PDType1Font(org.apache.pdfbox.pdmodel.font.Standard14Fonts.FontName.HELVETICA), 24f)
                stream.newLineAtOffset(60f, 700f); stream.showText("FIRST DOCUMENT"); stream.endText()
            }
            document.save(pdf)
        }
        val payload = DocumentPayload.encode("пример.pdf", pdf.toByteArray())
        try { api.upload(token, id, VaultCrypto.encrypt(master, payload, "document:$id".toByteArray())); api.saveMetadata(token, id, VaultCrypto.encrypt(master, "{\"name\":\"пример.pdf\",\"text\":\"договор\",\"expiry\":\"2030-12-31\"}".toByteArray(), "metadata:$id".toByteArray())) } finally { payload.fill(0) }
        val prefs = Preferences.userRoot().node("/documentvault-fx-test/" + UUID.randomUUID())
        val ready = CountDownLatch(1); try { Platform.startup { ready.countDown() } } catch (_: IllegalStateException) { ready.countDown() }; check(ready.await(20, TimeUnit.SECONDS))
        Platform.setImplicitExit(false)
        lateinit var window: Stage; lateinit var app: VaultFxApp
        fun nodes(): Set<Node> = window.scene.root.lookupAll("*")
        fun capture(name: String) {
            val root = window.scene.root
            root.applyCss(); root.layout()
            val image = root.snapshot(SnapshotParameters(), null as WritableImage?)
            val out = BufferedImage(image.width.toInt(), image.height.toInt(), BufferedImage.TYPE_INT_ARGB)
            for (y in 0 until out.height) for (x in 0 until out.width) out.setRGB(x, y, image.pixelReader.getArgb(x, y))
            val repoDir = java.io.File("build/reports/ui"); repoDir.mkdirs(); ImageIO.write(out, "png", repoDir.resolve(name))
        }
        fun button(text: String): Button = nodes().filterIsInstance<Button>().first { it.text == text }
        fun awaitStatus(value: String) {
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
            while (System.nanoTime() < deadline) {
                var found = false; fx { found = nodes().filterIsInstance<Label>().any { it.text.contains(value) } }
                if (found) return
                Thread.sleep(100)
            }
            error("Status not found: $value")
        }
        try {
            fx {
                window = Stage(); app = VaultFxApp(address, prefs); app.start(window)
                if (System.getProperty("os.name").startsWith("Windows")) {
                    val hwnd = checkNotNull(HelloWindow.activate(window.title))
                    val bytes = checkNotNull(HelloWindow.property(hwnd))
                    assertEquals(com.sun.jna.Native.POINTER_SIZE, bytes.size)
                    val value = java.nio.ByteBuffer.wrap(bytes).order(java.nio.ByteOrder.nativeOrder())
                    val address = if (bytes.size == 8) value.long else value.int.toLong() and 0xffffffffL
                    assertEquals(com.sun.jna.Pointer.nativeValue(hwnd.pointer), address)
                    assertEquals(null, HelloWindow.activate("missing-" + UUID.randomUUID()))
                }
                assertEquals(VaultIcon.sizes, window.icons.map { it.width.toInt() })
                assertTrue(window.icons.all { !it.isError && it.height == it.width })
                window.scene.root.applyCss(); window.scene.root.layout()
                fun verifyErrorDialog() {
                    val failure = AtomicReference<Throwable>()
                    Platform.runLater {
                        try {
                            val dialog = javafx.stage.Window.getWindows().first { it !== window && it.isShowing && it.scene?.root is javafx.scene.control.DialogPane }
                            val pane = dialog.scene.root as javafx.scene.control.DialogPane; pane.applyCss(); pane.layout()
                            val message = pane.lookupAll(".label").filterIsInstance<Label>().first { it.text.contains("Сначала войдите") }
                            val color = message.textFill as javafx.scene.paint.Color
                            if (prefs.getBoolean("lightTheme", false)) assertTrue(color.red < 0.5, "Light dialog must have dark text") else assertTrue(color.red > 0.7, "Dark dialog must have light text")
                            dialog.hide()
                        } catch (error: Throwable) { failure.set(error); javafx.stage.Window.getWindows().filter { it !== window }.toList().forEach { it.hide() } }
                    }
                    val method = VaultFxApp::class.java.getDeclaredMethod("error", String::class.java); method.isAccessible = true; method.invoke(app, "Сначала войдите в аккаунт.")
                    failure.get()?.let { throw it }
                }
                capture("javafx-login.png")
                button("Создать аккаунт").fire()
                assertTrue(button("Зарегистрироваться").isVisible)
                capture("javafx-register.png")
                button("Уже есть аккаунт").fire()
                verifyErrorDialog()
                button("Светлая тема").fire(); assertTrue(prefs.getBoolean("lightTheme", false)); verifyErrorDialog(); button("Тёмная тема").fire()
                val fields = nodes().filterIsInstance<TextField>()
                fields.first { it.accessibleText == "Логин" }.text = "fxuser"
                fields.first { it.accessibleText == "Пароль входа" }.text = password
                button("Войти").fire()
            }
            awaitStatus("Вход выполнен")
            fx {
                val fields = nodes().filterIsInstance<TextField>()
                assertTrue(fields.none { it.accessibleText == "Пароль входа" && it.parent.isVisible })
                capture("javafx-unlock.png")
                fields.first { it.accessibleText == "Пароль восстановления" }.text = recovery
                button("Открыть хранилище").fire()
            }
            awaitStatus("Документы обновлены")
            fx {
                val list = nodes().filterIsInstance<ListView<*>>().first(); assertEquals(listOf(id), list.items.toList())
                val root = window.scene.root; root.applyCss(); root.layout()
                capture("javafx-dark.png"); button("Светлая тема").fire(); root.applyCss(); root.layout(); capture("javafx-light.png")
            }
            val resized = CountDownLatch(1)
            var oldWidth = 0.0
            var oldHeight = 0.0
            fx {
                oldWidth = window.width
                oldHeight = window.height
                window.scene.widthProperty().addListener { _, _, width ->
                    if (width.toDouble() <= 900.0) resized.countDown()
                }
                window.width = 900.0
                window.height = 660.0
            }
            assertTrue(resized.await(20, TimeUnit.SECONDS), "Compact window did not finish resizing")
            fx {
                capture("javafx-compact.png")
                for (title in listOf("+ Добавить файл", "Заблокировать", "Тёмная тема")) {
                    val action = button(title)
                    val bounds = action.localToScene(action.boundsInLocal)
                    assertTrue(bounds.minX >= 0 && bounds.minY >= 0 &&
                        bounds.maxX <= window.scene.width && bounds.maxY <= window.scene.height, title)
                }
                window.width = oldWidth
                window.height = oldHeight
            }
            fun menuItem(title: String): javafx.scene.control.MenuItem {
                window.scene.root.applyCss(); window.scene.root.layout()
                val cell = nodes().filterIsInstance<javafx.scene.control.ListCell<*>>().first { it.item == id }
                return cell.contextMenu.items.first { it.text == title }
            }
            fx {
                val list = nodes().filterIsInstance<ListView<*>>().first()
                javafx.event.Event.fireEvent(list, javafx.scene.input.ContextMenuEvent(javafx.scene.input.ContextMenuEvent.CONTEXT_MENU_REQUESTED, 40.0, 250.0, 400.0, 400.0, false, null))
                val popup = javafx.stage.Window.getWindows().first { it !== window && it.isShowing && it.scene?.root?.lookupAll(".menu-item")?.isNotEmpty() == true }
                popup.scene.root.applyCss()
                assertTrue(popup.scene.root.lookupAll(".label").filterIsInstance<Label>().any { it.text == "Создать папку" })
                popup.hide()
            }
            fx {
                Platform.runLater {
                    val popup = javafx.stage.Window.getWindows().first { it !== window && it.scene?.root is javafx.scene.control.DialogPane }
                    val pane = popup.scene.root as javafx.scene.control.DialogPane
                    pane.lookupAll(".text-field").filterIsInstance<TextField>().first().text = "Работа"
                    (pane.lookupButton(javafx.scene.control.ButtonType.OK) as Button).fire()
                }
                button("+ Папка").fire()
            }
            awaitStatus("Папка создана")
            assertEquals(2, api.list(token).size)
            val folderRecord = api.list(token).filter { it != id }.single()
            val folderMetadata = VaultCrypto.decrypt(master, api.metadata(token, folderRecord)!!, "metadata:$folderRecord".toByteArray())
            try {
                val meta = com.fasterxml.jackson.databind.ObjectMapper().readTree(folderMetadata)
                assertEquals("documentvault.folder.v1", meta["recordType"].asText()); assertEquals("Работа", meta["folder"].asText())
            } finally { folderMetadata.fill(0) }
            fx {
                assertTrue(nodes().filterIsInstance<Button>().any { it.text == "Работа" && it.styleClass.contains("folder-active") }); button("Все документы").fire()
                val tile = nodes().filterIsInstance<Button>().first { it.text == "Работа" && it.styleClass.contains("folder-tile") }; assertTrue(tile.isVisible && tile.graphic is javafx.scene.shape.SVGPath && tile.onDragDropped != null && tile.onDragOver != null)
                window.scene.root.applyCss(); window.scene.root.layout()
                val shot = window.scene.root.snapshot(SnapshotParameters(), null as WritableImage?); val out = BufferedImage(shot.width.toInt(), shot.height.toInt(), BufferedImage.TYPE_INT_ARGB)
                for (y in 0 until out.height) for (x in 0 until out.width) out.setRGB(x, y, shot.pixelReader.getArgb(x, y))
                val ui = java.io.File("build/reports/ui"); ui.mkdirs(); ImageIO.write(out, "png", ui.resolve("javafx-folders.png"))
            }
            fx {
                Platform.runLater {
                    val popup = javafx.stage.Window.getWindows().first { it !== window && it.scene?.root is javafx.scene.control.DialogPane }
                    val pane = popup.scene.root as javafx.scene.control.DialogPane
                    @Suppress("UNCHECKED_CAST") val choices = pane.lookupAll(".combo-box").filterIsInstance<javafx.scene.control.ComboBox<Any>>().first()
                    choices.selectionModel.select(choices.items.first { it.toString() == "Работа" })
                    (pane.lookupButton(javafx.scene.control.ButtonType.OK) as Button).fire()
                }
                menuItem("Переместить в папку").fire()
            }
            awaitStatus("Документ перемещён")
            val moved = VaultCrypto.decrypt(master, api.metadata(token, id)!!, "metadata:$id".toByteArray())
            try { assertEquals("Работа", com.fasterxml.jackson.databind.ObjectMapper().readTree(moved)["folder"].asText()) } finally { moved.fill(0) }
            fx {
                val begin=VaultFxApp::class.java.getDeclaredMethod("beginDocumentDrag",String::class.java).apply { isAccessible=true }
                val drop=VaultFxApp::class.java.getDeclaredMethod("completeDocumentDrop",String::class.java,String::class.java).apply { isAccessible=true }
                assertEquals(true,begin.invoke(app,id))
                assertEquals(false,drop.invoke(app,"not-a-document",""))
                assertEquals(false,drop.invoke(app,id,"Работа"))
                val generation=VaultFxApp::class.java.getDeclaredField("accessGeneration").apply { isAccessible=true }
                val original=generation.getLong(app)
                try { generation.setLong(app,original+1);assertEquals(false,drop.invoke(app,id,"")) } finally { generation.setLong(app,original) }
                assertEquals(true,drop.invoke(app,id,""))
            }
            awaitStatus("Документ перемещён")
            val rootMetadata=VaultCrypto.decrypt(master,api.metadata(token,id)!!,"metadata:$id".toByteArray())
            try { assertEquals("",com.fasterxml.jackson.databind.ObjectMapper().readTree(rootMetadata)["folder"].asText()) } finally { rootMetadata.fill(0) }
            fx {
                val begin=VaultFxApp::class.java.getDeclaredMethod("beginDocumentDrag",String::class.java).apply { isAccessible=true }
                val drop=VaultFxApp::class.java.getDeclaredMethod("completeDocumentDrop",String::class.java,String::class.java).apply { isAccessible=true }
                assertEquals(true,begin.invoke(app,id));assertEquals(true,drop.invoke(app,id,"Работа"))
            }
            awaitStatus("Документ перемещён")
            fx {
                button("Без папки").fire()
                val list = nodes().filterIsInstance<ListView<*>>().first()
                assertTrue(list.items.isEmpty(), "Moved document must not remain in the root folder")
                val tile = nodes().filterIsInstance<Button>().first { it.text == "Работа" && it.styleClass.contains("folder-tile") }
                assertTrue(tile.isVisible, "Root must show folder tiles")
                tile.fire()
                assertEquals(listOf(id), list.items.toList())
                button("Без папки").fire(); assertTrue(list.items.isEmpty(), "Parent returns to the root")
            }
            fx { nodes().filterIsInstance<Button>().first { it.text == "Работа" && it.styleClass.contains("folder-tile") }.fire(); val list = nodes().filterIsInstance<ListView<*>>().first(); assertEquals(listOf(id), list.items.toList()); button("Обновить").fire() }
            awaitStatus("Документы обновлены")
            val remoteFolderId = UUID.randomUUID().toString()
            val remotePayload = DocumentPayload.encode("folder", byteArrayOf())
            try { api.upload(token, remoteFolderId, VaultCrypto.encrypt(master, remotePayload, "document:$remoteFolderId".toByteArray())) } finally { remotePayload.fill(0) }
            api.saveMetadata(token, remoteFolderId, VaultCrypto.encrypt(master, "{\"recordType\":\"documentvault.folder.v1\",\"folder\":\"Удалённая\"}".toByteArray(), "metadata:$remoteFolderId".toByteArray()))
            val syncDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
            var synced = false
            while (!synced && System.nanoTime() < syncDeadline) {
                fx { synced = nodes().filterIsInstance<Button>().any { it.text == "Удалённая" } }
                if (!synced) Thread.sleep(100)
            }
            assertTrue(synced, "Remote folder should appear without a manual refresh")
            fx {
                assertTrue(nodes().filterIsInstance<Button>().any { it.text == "Работа" && it.styleClass.contains("folder-active") }); button("Все документы").fire()
                val tile = nodes().filterIsInstance<Button>().first { it.text == "Работа" && it.styleClass.contains("folder-tile") }; assertTrue(tile.isVisible && tile.graphic is javafx.scene.shape.SVGPath && tile.onDragDropped != null && tile.onDragOver != null)
                window.scene.root.applyCss(); window.scene.root.layout()
                val shot = window.scene.root.snapshot(SnapshotParameters(), null as WritableImage?); val out = BufferedImage(shot.width.toInt(), shot.height.toInt(), BufferedImage.TYPE_INT_ARGB)
                for (y in 0 until out.height) for (x in 0 until out.width) out.setRGB(x, y, shot.pixelReader.getArgb(x, y))
                val ui = java.io.File("build/reports/ui"); ui.mkdirs(); ImageIO.write(out, "png", ui.resolve("javafx-folders.png"))
            }

            fx {
                val source = BufferedImage(64, 48, BufferedImage.TYPE_INT_RGB)
                val encoded = java.io.ByteArrayOutputStream().also { ImageIO.write(source, "png", it) }.toByteArray()
                val method = VaultFxApp::class.java.getDeclaredMethod("renderPreview", ByteArray::class.java, String::class.java, Int::class.javaPrimitiveType); method.isAccessible = true
                val page = method.invoke(app, encoded, "image.png", 0)
                val width = page.javaClass.getDeclaredField("width"); width.isAccessible = true
                val height = page.javaClass.getDeclaredField("height"); height.isAccessible = true
                assertEquals(64, width.getInt(page)); assertEquals(48, height.getInt(page)); source.flush()
            }
            fx {
                val cell = nodes().filterIsInstance<javafx.scene.control.ListCell<*>>().first { it.item == id }
                val list = nodes().filterIsInstance<ListView<*>>().first(); list.selectionModel.clearSelection()
                javafx.event.Event.fireEvent(cell, javafx.scene.input.ContextMenuEvent(javafx.scene.input.ContextMenuEvent.CONTEXT_MENU_REQUESTED, 5.0, 5.0, 20.0, 20.0, false, null))
                assertEquals(id, list.selectionModel.selectedItem)
                val menu = cell.contextMenu; menu.show(cell, javafx.geometry.Side.RIGHT, 0.0, 0.0)
                menu.scene.root.applyCss(); menu.scene.root.layout()
                val menuText = menu.scene.root.lookupAll(".label").filterIsInstance<Label>().first { it.text == "Открыть документ" }
                val menuColor = menuText.textFill as javafx.scene.paint.Color
                assertTrue(menuColor.red < 0.4, "Light menu needs dark text: $menuColor")
                val menuRegions = menu.scene.root.lookupAll("*").filterIsInstance<javafx.scene.layout.Region>().filter { it.background != null && it.background.fills.isNotEmpty() }; val menuBackground = menuRegions.first().background.fills.first().fill as javafx.scene.paint.Color
                assertTrue(menuBackground.red > 0.8, "Light menu needs light background: $menuBackground")
                menu.hide(); button("Тёмная тема").fire(); menu.show(cell, javafx.geometry.Side.RIGHT, 0.0, 0.0); menu.scene.root.applyCss()
                val darkText = menu.scene.root.lookupAll(".label").filterIsInstance<Label>().first { it.text == "Открыть документ" }.textFill as javafx.scene.paint.Color
                val darkBackground = menu.scene.root.lookupAll("*").filterIsInstance<javafx.scene.layout.Region>().first { it.background != null && it.background.fills.isNotEmpty() }.background.fills.first().fill as javafx.scene.paint.Color
                assertTrue(darkText.red > 0.7 && darkBackground.red < 0.4, "Menu must be legible in dark theme: $darkText on $darkBackground")
                menu.hide()
                assertTrue(listOf("Открыть документ", "Просмотр с текстом OCR", "Переименовать", "Редактировать текст OCR", "Удалить").all { title -> menu.items.any { it.text == title } })
                menuItem("Открыть документ").fire()
            }
            awaitStatus("Документ открыт")
            fx {
                val preview = javafx.stage.Window.getWindows().filterIsInstance<Stage>().first { it !== window && it.title == "пример.pdf" }
                assertEquals(window.icons, preview.icons)
                val pageImage = preview.scene.root.lookupAll("*").filterIsInstance<javafx.scene.image.ImageView>().first { it.image != null }
                val position = org.apache.pdfbox.Loader.loadPDF(pdf.toByteArray()).use { OcrTextSelection(PdfTextLayer.page(it, 0)).words.first() }
                val x = (position.left + position.right) * pageImage.boundsInLocal.width / 2; val y = (position.top + position.bottom) * pageImage.boundsInLocal.height / 2
                pageImage.onMousePressed.handle(javafx.scene.input.MouseEvent(javafx.scene.input.MouseEvent.MOUSE_PRESSED, x, y, x, y, javafx.scene.input.MouseButton.PRIMARY, 1, false, false, false, false, true, false, false, false, false, true, null))
                preview.scene.root.lookupAll("*").filterIsInstance<Button>().first { it.text == "Копировать выделенное" }.fire()
                assertEquals(1, javafx.scene.input.Clipboard.getSystemClipboard().string.length)
                pageImage.onMousePressed.handle(javafx.scene.input.MouseEvent(javafx.scene.input.MouseEvent.MOUSE_PRESSED, x, y, x, y, javafx.scene.input.MouseButton.PRIMARY, 2, false, false, false, false, true, false, false, false, false, true, null))
                preview.scene.root.lookupAll("*").filterIsInstance<Button>().first { it.text == "Копировать выделенное" }.fire()
                assertEquals("FIRST", javafx.scene.input.Clipboard.getSystemClipboard().string)
                assertTrue(preview.scene.root.lookupAll("*").filterIsInstance<Label>().any { it.text == "Страница 1 из 2" })
                preview.scene.root.lookupAll("*").filterIsInstance<Button>().first { it.text == "Далее" }.fire()
            }
            awaitStatus("Документ открыт")
            fx {
                val preview = javafx.stage.Window.getWindows().filterIsInstance<Stage>().first { it !== window && it.title == "пример.pdf" }
                assertTrue(preview.scene.root.lookupAll("*").filterIsInstance<Label>().any { it.text == "Страница 2 из 2" })
                preview.close()
            }
            fx {
                val failure = AtomicReference<Throwable>()
                Platform.runLater {
                    val pane = javafx.stage.Window.getWindows().first { it !== window && it.scene?.root is javafx.scene.control.DialogPane }.scene.root as javafx.scene.control.DialogPane
                    try {
                        val picker = pane.lookup(".date-picker") as javafx.scene.control.DatePicker
                        val save = pane.lookupButton(javafx.scene.control.ButtonType.OK) as Button
                        assertEquals("31.12.2030", picker.editor.text)
                        picker.editor.text = "31.02.2030"
                        assertTrue(save.isDisable)
                        picker.editor.text = "2030-12-31"
                        assertTrue(!save.isDisable)
                        save.fire()
                    } catch (e: Throwable) {
                        failure.set(e)
                        (pane.lookupButton(javafx.scene.control.ButtonType.CANCEL) as Button).fire()
                    }
                }
                menuItem("Изменить срок").fire()
                failure.get()?.let { throw it }
            }
            awaitStatus("Срок сохранён")
            fx {
                Platform.runLater {
                    val popup = javafx.stage.Window.getWindows().first { it !== window && it.scene?.root is javafx.scene.control.DialogPane }
                    val pane = popup.scene.root as javafx.scene.control.DialogPane
                    pane.lookupAll(".text-field").filterIsInstance<TextField>().first().text = "новый"
                    (pane.lookupButton(javafx.scene.control.ButtonType.OK) as Button).fire()
                }
                menuItem("Переименовать").fire()
            }
            awaitStatus("Название сохранено")
            val renamed = VaultCrypto.decrypt(master, api.metadata(token, id)!!, "metadata:$id".toByteArray())
            try { assertEquals("новый.pdf", com.fasterxml.jackson.databind.ObjectMapper().readTree(renamed)["name"].asText()) } finally { renamed.fill(0) }
            fx {
                Platform.runLater {
                    val popup = javafx.stage.Window.getWindows().first { it !== window && it.scene?.root is javafx.scene.control.DialogPane }
                    val pane = popup.scene.root as javafx.scene.control.DialogPane
                    pane.lookupAll(".text-area").filterIsInstance<javafx.scene.control.TextArea>().first().text = "исправленный текст"
                    (pane.lookupButton(javafx.scene.control.ButtonType.OK) as Button).fire()
                }
                menuItem("Редактировать текст OCR").fire()
            }
            awaitStatus("Текст OCR сохранён")
            val edited = VaultCrypto.decrypt(master, api.metadata(token, id)!!, "metadata:$id".toByteArray())
            try { assertEquals("исправленный текст", com.fasterxml.jackson.databind.ObjectMapper().readTree(edited)["text"].asText()) } finally { edited.fill(0) }
            fx {
                Platform.runLater {
                    val popup = javafx.stage.Window.getWindows().first { it !== window && it.scene?.root is javafx.scene.control.DialogPane }
                    val pane = popup.scene.root as javafx.scene.control.DialogPane
                    (pane.lookupButton(javafx.scene.control.ButtonType.CANCEL) as Button).fire()
                }
                menuItem("Удалить").fire()
            }
            assertTrue(api.list(token).contains(id))
            fx {
                Platform.runLater {
                    val popup = javafx.stage.Window.getWindows().first { it !== window && it.scene?.root is javafx.scene.control.DialogPane }
                    val pane = popup.scene.root as javafx.scene.control.DialogPane
                    (pane.lookupButton(javafx.scene.control.ButtonType.OK) as Button).fire()
                }
                menuItem("Удалить").fire()
            }
            awaitStatus("Документ удалён")
            assertTrue(!api.list(token).contains(id))
            val imageId = UUID.randomUUID().toString()
            val image = BufferedImage(1200, 1000, BufferedImage.TYPE_INT_RGB)
            image.createGraphics().also { it.color = java.awt.Color.WHITE; it.fillRect(0, 0, image.width, image.height); it.color = java.awt.Color.BLACK; it.font = java.awt.Font("Arial", java.awt.Font.PLAIN, 100); it.drawString("DOCUMENT", 120, 300); it.dispose() }
            val imageBytes = java.io.ByteArrayOutputStream().also { ImageIO.write(image, "png", it) }.toByteArray(); image.flush()
            val batchFiles = listOf("first.png", "second.png").map { temp.resolve(it).toFile().apply { writeBytes(imageBytes) } }
            val imagePayload = DocumentPayload.encode("ocr.png", imageBytes); imageBytes.fill(0)
            try { api.upload(token, imageId, VaultCrypto.encrypt(master, imagePayload, "document:$imageId".toByteArray())) } finally { imagePayload.fill(0) }
            val imageMeta = """{"name":"ocr.png","text":"DOCUMENT","ocrLayout":{"version":1,"words":[["DOCUMENT",0.1,0.2,0.7,0.32]]}}""".toByteArray()
            api.saveMetadata(token, imageId, VaultCrypto.encrypt(master, imageMeta, "metadata:$imageId".toByteArray())); imageMeta.fill(0)
            fx { button("Обновить").fire() }; awaitStatus("Документы обновлены")
            fx {
                window.scene.root.applyCss(); window.scene.root.layout()
                val cell = nodes().filterIsInstance<javafx.scene.control.ListCell<*>>().first { it.item == imageId }
                cell.contextMenu.items.first { it.text == "Просмотр с текстом OCR" }.fire()
                val active = VaultFxApp::class.java.getDeclaredField("activeOcrId"); active.isAccessible = true; assertEquals(imageId, active.get(app))
                window.scene.root.applyCss(); window.scene.root.layout(); assertTrue(nodes().filterIsInstance<javafx.scene.control.ProgressIndicator>().any { it.accessibleText == "Распознавание документа" })
            }
            awaitStatus("Документ открыт")
            fx {
                val preview = javafx.stage.Window.getWindows().filterIsInstance<Stage>().first { it !== window && it.title == "ocr.png" }
                val imageView = preview.scene.root.lookupAll("*").filterIsInstance<javafx.scene.image.ImageView>().first()
                val scroll = preview.scene.root.lookupAll("*").filterIsInstance<javafx.scene.control.ScrollPane>().first()
                assertTrue(preview.scene.root.lookupAll("*").filterIsInstance<javafx.scene.control.TextArea>().isEmpty())
                val hover = javafx.scene.input.MouseEvent(javafx.scene.input.MouseEvent.MOUSE_MOVED, imageView.boundsInLocal.width * .2, imageView.boundsInLocal.height * .25, 0.0, 0.0, javafx.scene.input.MouseButton.NONE, 0, false, false, false, false, false, false, false, false, false, false, null)
                imageView.onMouseMoved.handle(hover); assertEquals(javafx.scene.Cursor.TEXT, imageView.cursor)
                // fireEvent takes scene coordinates. Toolbar height may vary with font and scale.
                val press = imageView.localToScene(imageView.boundsInLocal.width * .2, imageView.boundsInLocal.height * .25)
                val select = javafx.scene.input.MouseEvent(javafx.scene.input.MouseEvent.MOUSE_PRESSED, press.x, press.y, 0.0, 0.0, javafx.scene.input.MouseButton.PRIMARY, 1, false, false, false, false, true, false, false, false, false, true, null)
                javafx.event.Event.fireEvent(imageView, select)
                preview.scene.root.lookupAll("*").filterIsInstance<Button>().first { it.text == "Копировать выделенное" }.fire()
                assertEquals("O", javafx.scene.input.Clipboard.getSystemClipboard().string)
                val end = imageView.localToScene(imageView.boundsInLocal.width * .37, imageView.boundsInLocal.height * .25)
                javafx.event.Event.fireEvent(imageView, javafx.scene.input.MouseEvent(javafx.scene.input.MouseEvent.MOUSE_DRAGGED, end.x, end.y, 0.0, 0.0, javafx.scene.input.MouseButton.PRIMARY, 1, false, false, false, false, true, false, false, false, false, true, null))
                preview.scene.root.lookupAll("*").filterIsInstance<Button>().first { it.text == "Копировать выделенное" }.fire()
                assertEquals("OCU", javafx.scene.input.Clipboard.getSystemClipboard().string)
                preview.scene.root.applyCss(); preview.scene.root.layout()
                val screen = preview.scene.root.snapshot(SnapshotParameters(), null as WritableImage?)
                val screenshot = BufferedImage(screen.width.toInt(), screen.height.toInt(), BufferedImage.TYPE_INT_ARGB)
                for (y in 0 until screenshot.height) for (x in 0 until screenshot.width) screenshot.setRGB(x, y, screen.pixelReader.getArgb(x, y))
                val uiDir = java.io.File("build/reports/ui"); uiDir.mkdirs(); ImageIO.write(screenshot, "png", uiDir.resolve("javafx-ocr-copy.png"))
                assertEquals(javafx.scene.paint.Color.rgb(224, 226, 225), imageView.image.pixelReader.getColor(118, 198))
                val before = imageView.fitWidth
                fun wheel(delta: Double) = javafx.scene.input.ScrollEvent(javafx.scene.input.ScrollEvent.SCROLL, 300.0, 300.0, 300.0, 300.0, false, false, false, false, false, false, 0.0, delta, 0.0, delta, javafx.scene.input.ScrollEvent.HorizontalTextScrollUnits.NONE, 0.0, javafx.scene.input.ScrollEvent.VerticalTextScrollUnits.NONE, 0.0, 0, null)
                repeat(9) { javafx.event.Event.fireEvent(scroll, wheel(120.0)) }
                assertTrue(imageView.fitWidth > before, "Wheel should increase zoom")
                scroll.hvalue = 0.5; scroll.vvalue = 0.5
                fun mouse(type: javafx.event.EventType<javafx.scene.input.MouseEvent>, x: Double, y: Double) = javafx.scene.input.MouseEvent(type, x, y, x, y, javafx.scene.input.MouseButton.PRIMARY, 1, false, false, false, false, true, false, false, false, false, true, null)
                javafx.event.Event.fireEvent(imageView, mouse(javafx.scene.input.MouseEvent.MOUSE_PRESSED, 300.0, 300.0))
                javafx.event.Event.fireEvent(imageView, mouse(javafx.scene.input.MouseEvent.MOUSE_DRAGGED, 220.0, 220.0))
                assertTrue(scroll.hvalue > 0.5 && scroll.vvalue > 0.5, "Dragging should pan zoomed image")
                javafx.event.Event.fireEvent(imageView, mouse(javafx.scene.input.MouseEvent.MOUSE_RELEASED, 220.0, 220.0))
                preview.close()
            }

            fx {
                window.scene.root.applyCss(); window.scene.root.layout()
                val cell = nodes().filterIsInstance<javafx.scene.control.ListCell<*>>().first { it.item == imageId }
                cell.contextMenu.items.first { it.text == "Распознать заново" }.fire()
                val active = VaultFxApp::class.java.getDeclaredField("activeOcrId"); active.isAccessible = true; assertEquals(imageId, active.get(app))
                window.scene.root.applyCss(); window.scene.root.layout(); assertTrue(nodes().filterIsInstance<javafx.scene.control.ProgressIndicator>().any { it.accessibleText == "Распознавание документа" })
            }
            awaitStatus("Текст сохранён")
            val extras = List(2) { UUID.randomUUID().toString() }
            for (extra in extras) {
                api.upload(token, extra, VaultCrypto.encrypt(master, byteArrayOf(1), "document:$extra".toByteArray()))
                api.saveMetadata(token, extra, VaultCrypto.encrypt(master, """{"name":"$extra.pdf","text":"keep"}""".toByteArray(), "metadata:$extra".toByteArray()))
            }
            fx { button("Все документы").fire(); button("Обновить").fire() }
            awaitStatus("Документы обновлены")
            fun selectPair() {
                val list = nodes().filterIsInstance<ListView<*>>().first()
                list.selectionModel.clearSelection()
                for (extra in extras) list.selectionModel.select(list.items.indexOf(extra))
                assertEquals(extras.toSet(), list.selectionModel.selectedItems.toSet())
                assertTrue(button("Переместить").isVisible)
            }
            fx {
                selectPair()
                val begin = VaultFxApp::class.java.getDeclaredMethod("beginDocumentDrag", String::class.java).apply { isAccessible = true }
                val drop = VaultFxApp::class.java.getDeclaredMethod("completeDocumentDrop", String::class.java, String::class.java).apply { isAccessible = true }
                assertEquals(true, begin.invoke(app, extras.first()))
                assertEquals(true, drop.invoke(app, extras.first(), "Работа"))
            }
            awaitStatus("Перемещено файлов: 2")
            for (extra in extras) {
                val plain = VaultCrypto.decrypt(master, api.metadata(token, extra)!!, "metadata:$extra".toByteArray())
                val data = com.fasterxml.jackson.databind.ObjectMapper().readTree(plain)
                assertEquals("Работа", data["folder"].asText())
                assertEquals("keep", data["text"].asText())
            }
            fx {
                selectPair()
                Platform.runLater {
                    val pane = javafx.stage.Window.getWindows().map { it.scene.root }.filterIsInstance<javafx.scene.control.DialogPane>().first()
                    (pane.lookupButton(pane.buttonTypes.first { it.text == "Удалить" }) as Button).fire()
                }
                button("Удалить").fire()
            }
            awaitStatus("Удалено файлов: 2")
            val remaining = api.list(token)
            assertTrue(imageId in remaining && extras.none { it in remaining })
            fx { button("Корзина").fire() }
            val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
            var restored = false
            while (!restored && System.nanoTime() < until) {
                fx {
                    val pane = javafx.stage.Window.getWindows().map { it.scene.root }
                        .filterIsInstance<javafx.scene.control.DialogPane>().firstOrNull()
                    if (pane != null) {
                        val choices = pane.lookupAll("*").filterIsInstance<javafx.scene.control.ComboBox<*>>().first()
                        choices.selectionModel.select(choices.items.indexOfFirst { it.toString().startsWith(extras.first()) })
                        (pane.lookupButton(javafx.scene.control.ButtonType.OK) as Button).fire()
                        restored = true
                    }
                }
                Thread.sleep(100)
            }
            assertTrue(restored)
            awaitStatus("Файл восстановлен")
            assertTrue(extras.first() in api.list(token))
            assertTrue(extras.last() !in api.list(token))
            val before = api.list(token).toSet()
            fx {
                val upload = VaultFxApp::class.java.getDeclaredMethod("uploadFiles", List::class.java)
                upload.isAccessible = true
                upload.invoke(app, batchFiles)
            }
            awaitStatus("Загружено: 2 из 2")
            val added = api.list(token).filterNot(before::contains)
            assertEquals(2, added.size)
            fun metadataOf(id: String): com.fasterxml.jackson.databind.JsonNode {
                val data = VaultCrypto.decrypt(master, api.metadata(token, id)!!, "metadata:$id".toByteArray())
                return try { com.fasterxml.jackson.databind.ObjectMapper().readTree(data) } finally { data.fill(0) }
            }
            added.forEach { id ->
                val data = metadataOf(id)
                assertTrue(data.path("text").asText().isNotBlank())
                val bytes = java.util.Base64.getDecoder().decode(data.path("thumbnail").asText())
                assertEquals(112, ImageIO.read(bytes.inputStream()).width)
            }
            fx {
                window.scene.root.applyCss(); window.scene.root.layout()
                val cell = nodes().filterIsInstance<javafx.scene.control.ListCell<*>>().first { it.item == added.first() }
                cell.lookupAll("*").filterIsInstance<Button>().first { it.text == "☆" }.fire()
            }
            awaitStatus("Добавлено в избранное")
            assertTrue(metadataOf(added.first()).path("favorite").asBoolean())
        } finally { fx { app.stop(); window.close() }; master.fill(0); prefs.removeNode(); server.stop() }
    }
}
