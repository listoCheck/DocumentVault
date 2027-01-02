package ru.documentvault.desktop

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.node.ObjectNode
import ru.documentvault.sync.DocumentOrder
import ru.documentvault.sync.DocumentFilter
import ru.documentvault.sync.UploadBatch
import ru.documentvault.sync.IdleLock
import javafx.application.Application
import javafx.application.Platform
import javafx.collections.FXCollections
import javafx.geometry.Insets
import javafx.geometry.Pos
import javafx.scene.Scene
import javafx.scene.control.*
import javafx.scene.layout.*
import javafx.stage.FileChooser
import javafx.stage.Stage
import ru.documentvault.core.DocumentDates
import ru.documentvault.core.OcrSearch
import ru.documentvault.core.VaultCrypto
import java.nio.file.Files
import java.time.LocalDate
import java.util.UUID
import java.util.concurrent.Executors
import java.util.prefs.Preferences

private val SERVER = System.getenv("VAULT_SERVER_URL") ?: "https://95.174.95.143"
private val mapper = ObjectMapper()
private const val FILE_LIMIT = 15L * 1024 * 1024

/** JavaFX shell over the encrypted API and local OCR. */
class VaultFxApp(private val server: String = SERVER, private val prefs: Preferences = Preferences.userNodeForPackage(VaultWindow::class.java)) : Application() {
    private val api = VaultApi(server)
    private val executor = Executors.newSingleThreadExecutor { r -> Thread(r, "vault-worker").apply { isDaemon = true } }
    private var token: String? = null
    private var identity: String? = null
    private var key: ByteArray? = null
    private var busy = false
    private var reminderDay: LocalDate? = null
    private var light = prefs.getBoolean("lightTheme", false)
    private val documents = FXCollections.observableArrayList<String>()
    private val favorites = mutableSetOf<String>()
    private val thumbnails = mutableMapOf<String, javafx.scene.image.Image>()
    private val names = mutableMapOf<String, String>()
    private val texts = mutableMapOf<String, String>()
    private val dates = mutableMapOf<String, LocalDate>()
    private val folders = mutableMapOf<String, String>()
    private val savedFolders = sortedSetOf<String>()
    // null is the explicit all-documents view; the empty string is the root folder.
    private var selectedFolder: String? = null
    private val folderBar = VBox(4.0)
    private val folderCards = HBox(10.0)
    private val folderStrip = ScrollPane(folderCards)
    private val emptyTitle = Label()
    private val emptyHint = Label()
    private val pageHeading = Label("Документы")
    private lateinit var accessPane: StackPane
    private lateinit var lockButton: Button
    private val registration = VBox(7.0)
    private val newRecovery = PasswordField()
    private val confirmRecovery = PasswordField()
    private val accessTitle = Label()
    private val accessHint = Label()
    private lateinit var submit: Button
    private lateinit var changeMode: Button
    private val documentDragFormat = (javafx.scene.input.DataFormat.lookupMimeType("application/x-documentvault-document") ?: javafx.scene.input.DataFormat("application/x-documentvault-document"))
    private var draggedDocument: String? = null
    private var dragIds = emptyList<String>()
    private var draggedAccount: String? = null
    private var draggedGeneration = -1L
    private var activeOcrId: String? = null
    private val knownRevisions = mutableMapOf<String, String>()
    private var syncChecking = false
    private var fileFilter = DocumentFilter.ALL
    private var sortOrder = DocumentOrder.NEWEST
    private val idle = IdleLock()
    private fun nowMs() = System.nanoTime() / 1_000_000L
    private fun watchInput(scene: Scene) {
        scene.addEventFilter(javafx.scene.input.InputEvent.ANY) { idle.touch(nowMs()) }
    }
    private var syncTimer: javafx.animation.Timeline? = null
    private lateinit var stage: Stage
    private lateinit var root: BorderPane
    private val username = TextField()
    private val password = PasswordField()
    private val recoveryInput = PasswordField()
    private val hello = WindowsHelloStore()
    private lateinit var helloUnlock: Button
    private lateinit var helloEnable: Button
    private lateinit var helloDisable: Button
    private var accessGeneration = 0L
    private var sessionMonitor: WindowsSessionMonitor? = null
    private lateinit var authPane: VBox
    private lateinit var unlockPane: VBox
    private lateinit var openPane: VBox
    private lateinit var documentArea: VBox
    private val previewWindows = mutableSetOf<Stage>()
    private val search = TextField()
    private val status = Label("Войдите в аккаунт, чтобы открыть хранилище.")
    private val list = ListView<String>(documents)
    private val count = Label("0 документов")
    private lateinit var themeButton: Button
    private val actionButtons = mutableListOf<Button>()

    override fun start(stage: Stage) {
        this.stage = stage
        stage.icons.setAll(VaultArtwork.icons)
        stage.title = "DocumentVault"
        root = BorderPane().apply { styleClass.add("app") }
        val brand = Label("DocumentVault", VaultArtwork.brand()).apply { styleClass.add("brand"); graphicTextGap = 11.0 }
        themeButton = button("", false) { light = !light; prefs.putBoolean("lightTheme", light); applyTheme() }
        themeButton.styleClass.add("quiet")
        lockButton = button("Заблокировать", false, ::lock).apply { graphic = VaultArtwork.icon("lock") }
        root.top = HBox(12.0, brand, spring(), themeButton, lockButton).apply {
            alignment = Pos.CENTER_LEFT; styleClass.add("app-bar")
        }
        username.promptText = "Ваш логин"; username.accessibleText = "Логин"
        username.setOnAction { password.requestFocus() }
        password.promptText = "Пароль входа"; password.accessibleText = "Пароль входа"
        password.setOnAction { if (registration.isVisible) newRecovery.requestFocus() else login() }
        recoveryInput.promptText = "Пароль восстановления"; recoveryInput.accessibleText = "Пароль восстановления"
        recoveryInput.setOnAction { unlock() }
        newRecovery.promptText = "Отдельный пароль от 12 символов"
        newRecovery.accessibleText = "Новый пароль восстановления"
        confirmRecovery.promptText = "Повторите пароль восстановления"
        confirmRecovery.accessibleText = "Повтор пароля восстановления"
        newRecovery.setOnAction { confirmRecovery.requestFocus() }
        confirmRecovery.setOnAction { register() }
        registration.children.addAll(label("Пароль восстановления"), newRecovery, confirmRecovery)
        accessTitle.styleClass.add("title")
        accessHint.styleClass.add("muted"); accessHint.isWrapText = true; accessHint.minHeight = Region.USE_PREF_SIZE
        submit = button("Войти", true) { if (registration.isVisible) register() else login() }
        changeMode = button("", false) { switchRegistration(!registration.isVisible) }.apply { styleClass.add("link") }
        authPane = VBox(8.0, accessTitle, accessHint, label("Логин"), username, label("Пароль входа"),
            password, registration, submit, changeMode)
        VBox.setMargin(accessHint, Insets(0.0, 0.0, 10.0, 0.0))
        VBox.setMargin(submit, Insets(8.0, 0.0, 0.0, 0.0))
        switchRegistration(false)
        helloUnlock = button("Открыть через Windows Hello", true, ::unlockHello)
        helloEnable = button("Включить Windows Hello", false, ::enableHello)
        helloDisable = button("Отключить Windows Hello", false, ::disableHello)
        unlockPane = VBox(12.0, Label("Разблокировка").apply { styleClass.add("title") },
            label("Для доступа к файлам нужен отдельный пароль восстановления.").apply { isWrapText = true },
            helloUnlock, label("Пароль восстановления"), recoveryInput, button("Открыть хранилище", true, ::unlock),
            button("Выйти из аккаунта", false, ::logout).apply { styleClass.add("link") })
        val illustration = VBox(22.0, VaultArtwork.folder(),
            Label("Личное хранилище").apply { styleClass.add("hero-title") },
            Label("Файлы шифруются на устройстве.\nПоиск работает и по тексту на фото.").apply { styleClass.add("hero-copy") }
        ).apply { alignment = Pos.CENTER; styleClass.add("hero"); prefWidth = 392.0; minWidth = 342.0 }
        val formBox = VBox(authPane, unlockPane).apply { minHeight = Region.USE_PREF_SIZE; alignment = Pos.CENTER_LEFT; styleClass.add("forms") }
        val forms = ScrollPane(formBox).apply {
            isFitToWidth = true; isFitToHeight = true; hbarPolicy = ScrollPane.ScrollBarPolicy.NEVER
            styleClass.add("folder-scroll"); prefWidth = 456.0; minWidth = 0.0; HBox.setHgrow(this, Priority.ALWAYS)
        }
        val access = HBox(illustration, forms).apply { styleClass.add("access"); maxWidth = 870.0; maxHeight = Region.USE_PREF_SIZE; prefHeightProperty().bind(javafx.beans.binding.Bindings.`when`(registration.visibleProperty()).then(560.0).otherwise(486.0)) }
        accessPane = StackPane(access).apply { padding = Insets(12.0, 28.0, 12.0, 28.0) }

        fun nav(text: String, icon: String, action: () -> Unit) = button(text, false, action).apply {
            styleClass.add("nav"); graphic = VaultArtwork.icon(icon)
        }
        listOf(helloEnable, helloDisable).forEach {
            it.styleClass.add("nav"); it.graphic = VaultArtwork.icon("key"); it.isWrapText = true
        }
        val folderNavigation = ScrollPane(folderBar).apply {
            isFitToWidth = true; hbarPolicy = ScrollPane.ScrollBarPolicy.NEVER; styleClass.add("folder-scroll")
            minHeight = 96.0; VBox.setVgrow(this, Priority.ALWAYS)
        }
        openPane = VBox(7.0, eyebrow("ХРАНИЛИЩЕ"), folderNavigation, Separator(), nav("Сроки", "date", ::showExpiries), nav("Корзина", "files", ::showTrash),
            nav("Фоновые уведомления", "bell", ::installReminders), Separator(), helloEnable, helloDisable,
            nav("Выйти из аккаунта", "exit", ::logout)).apply {
            styleClass.add("sidebar"); prefWidth = 252.0; minWidth = 252.0; maxWidth = 252.0
        }
        pageHeading.styleClass.add("title"); pageHeading.minWidth = 0.0
        search.promptText = "Поиск по названию и тексту во всех папках"; search.accessibleText = "Поиск по документам"
        search.textProperty().addListener { _, _, _ -> filter() }
        search.setOnKeyPressed { if (it.code == javafx.scene.input.KeyCode.ESCAPE) search.clear() }
        val reset = Button("×").apply {
            styleClass.add("clear"); accessibleText = "Очистить поиск"; setOnAction { search.clear(); search.requestFocus() }
            visibleProperty().bind(search.textProperty().isNotEmpty); managedProperty().bind(visibleProperty())
        }
        HBox.setHgrow(search, Priority.ALWAYS)
        val searchBar = HBox(10.0, VaultArtwork.icon("search"), search, reset).apply {
            styleClass.add("search"); alignment = Pos.CENTER_LEFT; HBox.setHgrow(this, Priority.ALWAYS)
            search.focusedProperty().addListener { _, _, f -> pseudoClassStateChanged(javafx.css.PseudoClass.getPseudoClass("active"), f) }
        }
        val tools = HBox(10.0, searchBar, button("Обновить", false, ::refresh).apply { graphic = VaultArtwork.icon("sync") })
        val heading = HBox(12.0, pageHeading, spring(), button("+ Добавить файл", true, ::upload)).apply { alignment = Pos.CENTER_LEFT }
        emptyTitle.styleClass.add("section-title"); emptyHint.styleClass.add("muted")
        list.placeholder = VBox(8.0, VaultArtwork.icon("files"), emptyTitle, emptyHint).apply { alignment = Pos.CENTER }
        list.selectionModel.selectionMode = SelectionMode.MULTIPLE
        list.setOnKeyPressed { event ->
            if (!busy && list.selectionModel.selectedItem != null) when (event.code) {
                javafx.scene.input.KeyCode.ENTER -> preview()
                javafx.scene.input.KeyCode.DELETE -> confirmDelete()
                javafx.scene.input.KeyCode.ESCAPE -> list.selectionModel.clearSelection()
                else -> Unit
            }
        }
        list.setCellFactory {
            object : ListCell<String>() {
                private fun targetRow() {
                    if (!list.selectionModel.isSelected(index)) list.selectionModel.clearAndSelect(index)
                }
                private val menu = ContextMenu().apply {
                    vaultStyle()
                    setOnShowing {
                        val group = list.selectionModel.selectedItems.size > 1
                        items.forEach { it.isVisible = !group || it.text in setOf("Переместить в папку", "Удалить") }
                    }
                    fun item(title: String, action: () -> Unit) = MenuItem(title).apply { setOnAction { if (!isEmpty && !busy) { targetRow(); action() } } }
                    items.addAll(item("Открыть документ", ::preview), item("Просмотр с текстом OCR", ::previewWithOcr), SeparatorMenuItem(), item("Переименовать", ::renameDocument), item("Редактировать текст OCR", ::editOcr),
                        item("Переместить в папку", ::chooseFolder), item("Изменить срок", ::editExpiry), item("Распознать заново", ::analyze), item("Сохранить файл", ::download), item("Экспорт PDF / PNG / JPG", ::exportDocument), SeparatorMenuItem(), item("Удалить", ::confirmDelete).apply { styleClass.add("danger") })
                }
                init {
                    setOnDragDetected { event -> if (!isEmpty && beginDocumentDrag(item)) {
                        targetRow(); val content = javafx.scene.input.ClipboardContent(); content[documentDragFormat] = item
                        startDragAndDrop(javafx.scene.input.TransferMode.MOVE).setContent(content); event.consume()
                    } }
                    setOnDragDone { clearDocumentDrag() }
                    setOnContextMenuRequested { if (!isEmpty) targetRow() }
                    setOnMouseClicked { event -> if (!isEmpty && event.button == javafx.scene.input.MouseButton.PRIMARY && event.clickCount == 2 && !busy) { list.selectionModel.clearAndSelect(index); preview() } }
                }
                override fun updateItem(item: String?, empty: Boolean) {
                    super.updateItem(item, empty)
                    text = null; graphic = null; contextMenu = null; accessibleText = null
                    if (empty || item == null) return
                    val name = names[item] ?: item
                    val pdf = name.endsWith(".pdf", true)
                    accessibleText = name
                    contextMenu = menu
                    val symbol = if (item == activeOcrId) ProgressIndicator().apply {
                        prefWidth = 34.0; prefHeight = 34.0; accessibleText = "Распознавание документа"
                    } else thumbnails[item]?.let { thumbnail ->
                        javafx.scene.image.ImageView(thumbnail).apply { fitWidth = 42.0; fitHeight = 48.0; isPreserveRatio = true }
                    } ?: Label(if (pdf) "PDF" else "IMG").apply { styleClass.add(if (pdf) "pdf" else "image-type") }
                    val title = Label(name).apply { styleClass.add("filename"); tooltip = Tooltip(name); minWidth = 0.0 }
                    val info = VBox(4.0, title, label(folders[item].orEmpty().ifEmpty { "Без папки" })).apply {
                        minWidth = 0.0; HBox.setHgrow(this, Priority.ALWAYS)
                    }
                    val expiry = dates[item]
                    val whenDue = label(expiry?.let { "До " + it.format(dateFormat) } ?: "Без срока").apply {
                        if (expiry != null && !expiry.isAfter(LocalDate.now().plusDays(30))) styleClass.add("warning")
                    }
                    val more = Button("", VaultArtwork.icon("more")).apply {
                        styleClass.add("quiet"); accessibleText = "Действия с файлом $name"; tooltip = Tooltip("Действия")
                        setOnAction { if (!busy) { targetRow(); menu.show(this, javafx.geometry.Side.BOTTOM, 0.0, 2.0) } }
                    }
                    val marked = item in favorites
                    val star = Button(if (marked) "★" else "☆").apply {
                        styleClass.add("quiet"); style = "-fx-font-size: 20px;"
                        accessibleText = if (marked) "Убрать из избранного" else "В избранное"
                        tooltip = Tooltip(accessibleText)
                        setOnAction {
                            if (!busy) saveMetadata(item, "Обновляем избранное…", { it.put("favorite", !marked) }) {
                                if (marked) favorites.remove(item) else favorites.add(item)
                                filter(); list.refresh()
                                status.text = if (marked) "Убрано из избранного." else "Добавлено в избранное."
                            }
                        }
                    }
                    graphic = HBox(10.0, symbol, info, whenDue, star, more).apply {
                        alignment = Pos.CENTER_LEFT; prefWidthProperty().bind(list.widthProperty().subtract(52.0))
                    }
                }
            }
        }
        val emptyMenu = ContextMenu().apply {
            vaultStyle()
            items.add(MenuItem("Создать папку").apply { setOnAction { createFolderDialog() } })
        }
        list.addEventHandler(javafx.scene.input.ContextMenuEvent.CONTEXT_MENU_REQUESTED) { event ->
            var node = event.target as? javafx.scene.Node; var fileCell = false
            while (node != null && node !== list) { if (node is ListCell<*> && !node.isEmpty) { fileCell = true; break }; node = node.parent }
            if (!fileCell && key != null && !busy) { emptyMenu.show(list, event.screenX, event.screenY); event.consume() }
        }
        folderStrip.apply {
            styleClass.add("folder-scroll"); isFitToHeight = true; vbarPolicy = ScrollPane.ScrollBarPolicy.NEVER
            prefHeight = 78.0; minHeight = 72.0; maxHeight = 78.0
            visibleProperty().bind(folderCards.visibleProperty()); managedProperty().bind(visibleProperty())
        }
        renderFolders(); filter()
        VBox.setVgrow(list, Priority.ALWAYS)
        count.styleClass.add("muted")
        val sort = MenuButton(sortOrder.toString()).apply sortButton@{
            styleClass.add("secondary")
            accessibleText = "Порядок файлов"
            DocumentOrder.values().forEach { order ->
                items.add(MenuItem(order.toString()).apply {
                    setOnAction { sortOrder = order; this@sortButton.text = order.toString(); filter() }
                })
            }
        }
        val filters = MenuButton(fileFilter.toString()).apply filterButton@{
            styleClass.add("secondary")
            accessibleText = "Фильтр документов"
            DocumentFilter.values().forEach { mode ->
                items.add(MenuItem(mode.toString()).apply {
                    setOnAction { fileFilter = mode; this@filterButton.text = mode.toString(); filter() }
                })
            }
        }
        val docHeader = HBox(10.0, Label("Файлы").apply { styleClass.add("section-title") }, count, spring(),
            filters, sort).apply { alignment = Pos.CENTER_LEFT }
        val card = VBox(10.0, docHeader, list).apply { styleClass.add("card"); VBox.setVgrow(this, Priority.ALWAYS); minHeight = 110.0 }
        val actions = FlowPane(8.0, 8.0).apply {
            children.addAll(button("Открыть", false, ::preview), button("Сохранить файл", false, ::download),
                button("Распознать текст", false, ::analyze), button("Изменить срок", false, ::editExpiry))
            val single = children.toList()
            val summary = Label()
            val group = listOf(summary, button("Переместить", false, ::chooseFolder),
                button("Удалить", false, ::confirmDelete).apply { styleClass.add("danger") },
                button("Снять выделение", false) { list.selectionModel.clearSelection() })
            fun updateActions() {
                val n = list.selectionModel.selectedItems.size
                summary.text = "Выбрано файлов: $n"
                children.setAll(if (n > 1) group else single)
            }
            list.selectionModel.selectedItems.addListener(javafx.collections.ListChangeListener { updateActions() })
            visibleProperty().bind(list.selectionModel.selectedItemProperty().isNotNull)
            managedProperty().bind(visibleProperty())
        }
        documentArea = VBox(17.0, heading, tools, folderStrip, card, actions).apply {
            padding = Insets(26.0, 30.0, 20.0, 30.0); minWidth = 0.0; HBox.setHgrow(this, Priority.ALWAYS)
        }
        root.center = StackPane(accessPane, HBox(openPane, documentArea).apply {
            visibleProperty().bind(openPane.visibleProperty()); managedProperty().bind(visibleProperty())
        })
        updateAuthState()
        status.styleClass.add("status"); status.isWrapText = true
        root.bottom = HBox(10.0, status).apply { styleClass.add("statusbar"); alignment = Pos.CENTER_LEFT }
        val screen = javafx.stage.Screen.getPrimary().visualBounds
        stage.scene = Scene(root, minOf(1160.0, screen.width - 40), minOf(760.0, screen.height - 54)).apply {
            stylesheets.add(VaultFxApp::class.java.getResource("/vault-fx.css")!!.toExternalForm())
            accelerators[javafx.scene.input.KeyCombination.keyCombination("Shortcut+F")] = Runnable {
                if (key != null) { search.requestFocus(); search.selectAll() }
            }
        }
        stage.minWidth = 890.0; stage.minHeight = 640.0; applyTheme(); stage.show(); username.requestFocus()
        javafx.animation.Timeline(javafx.animation.KeyFrame(javafx.util.Duration.minutes(1.0), { notifyExpiries() })).apply { cycleCount = javafx.animation.Animation.INDEFINITE; play() }
        watchInput(stage.scene)
        syncTimer = javafx.animation.Timeline(javafx.animation.KeyFrame(javafx.util.Duration.seconds(5.0), {
            if (key != null && idle.expired(nowMs())) lock() else checkForRemoteChanges()
        })).apply { cycleCount = javafx.animation.Animation.INDEFINITE; play() }
        if (System.getProperty("os.name").startsWith("Windows")) {
            val monitor = WindowsSessionMonitor { Platform.runLater { if (stage.isShowing) lock() } }
            try { monitor.start(); sessionMonitor = monitor }
            catch (e: Exception) { monitor.close(); status.text = "Автоблокировка Windows недоступна. Блокируйте хранилище перед уходом." }
        }
    }
    override fun stop() { accessGeneration++; sessionMonitor?.close(); syncTimer?.stop(); previewWindows.toList().forEach { it.close() }; key?.fill(0); key = null; executor.shutdownNow() }
    private val dateFormat = java.time.format.DateTimeFormatter.ofPattern("dd.MM.uuuu")
    private fun spring() = Region().apply { HBox.setHgrow(this, Priority.ALWAYS) }
    private fun switchRegistration(create: Boolean) {
        registration.isVisible = create; registration.isManaged = create
        accessTitle.text = if (create) "Новый аккаунт" else "Вход в аккаунт"
        accessHint.text = if (create) "Создайте два разных пароля. Сохраните пароль восстановления отдельно." else "Введите логин и пароль от DocumentVault."
        username.promptText = if (create) "От 3 до 40 латинских символов" else "Ваш логин"
        password.promptText = if (create) "Не менее 12 символов" else "Пароль входа"
        password.clear(); newRecovery.clear(); confirmRecovery.clear()
        submit.text = if (create) "Зарегистрироваться" else "Войти"
        changeMode.text = if (create) "Уже есть аккаунт" else "Создать аккаунт"
        status.text = if (create) "Пароль восстановления понадобится для доступа к документам." else "Файлы доступны только после разблокировки."
        username.requestFocus()
    }
    private fun updateAuthState() {
        fun visible(node: javafx.scene.Node, shown: Boolean) { node.isVisible = shown; node.isManaged = shown }
        visible(authPane, token == null); visible(unlockPane, token != null && key == null); visible(openPane, token != null && key != null)
        val windows = System.getProperty("os.name").startsWith("Windows")
        val enrolled = identity?.let { hello.configured(it) } == true
        visible(helloUnlock, windows && enrolled)
        visible(helloEnable, windows)
        helloEnable.text = if (enrolled) "Настроить Windows Hello заново" else "Включить Windows Hello"
        visible(helloDisable, windows && enrolled)
        visible(accessPane, key == null); visible(lockButton, key != null)
        documentArea.isDisable = key == null
    }
    private fun applyTheme() {
        val state = javafx.css.PseudoClass.getPseudoClass("light")
        root.pseudoClassStateChanged(state, light)
        previewWindows.forEach { it.scene.root.pseudoClassStateChanged(state, light) }
        themeButton.text = if (light) "Тёмная тема" else "Светлая тема"
        themeButton.graphic = VaultArtwork.icon(if (light) "moon" else "sun")
    }
    private fun ContextMenu.vaultStyle() {
        styleClass.add("vault-context-menu")
        scene.stylesheets.add(VaultFxApp::class.java.getResource("/vault-fx.css")!!.toExternalForm())
        setOnShown {
            val menu = skin.node
            menu.styleClass.removeAll("vault-menu-light", "vault-menu-dark")
            menu.styleClass.add(if (light) "vault-menu-light" else "vault-menu-dark")
            menu.applyCss()
        }
    }
    private fun label(value: String) = Label(value).apply { styleClass.add("muted") }
    private fun eyebrow(value: String) = Label(value).apply { styleClass.add("eyebrow") }
    private fun button(text: String, primary: Boolean, action: () -> Unit): Button = Button(text).apply {
        styleClass.add(if (primary) "primary" else "secondary"); maxWidth = Double.MAX_VALUE
        setOnAction { if (!busy) action() }; actionButtons.add(this)
    }
    private fun <T> themeDialog(dialog: Dialog<T>) {
        val pane = dialog.dialogPane
        pane.styleClass.addAll("vault-dialog", if (light) "vault-dialog-light" else "vault-dialog-dark")
        pane.stylesheets.add(VaultFxApp::class.java.getResource("/vault-fx.css")!!.toExternalForm())
        pane.minWidth = 420.0
        dialog.graphic = null
        dialog.setOnShowing {
            (pane.scene?.window as? Stage)?.icons?.setAll(VaultArtwork.icons)
            val ok = pane.lookupButton(ButtonType.OK) as? Button
            (pane.lookupButton(ButtonType.CANCEL) as? Button)?.text = "Отмена"
            ok?.text = when (dialog.title) {
                "Новая папка" -> "Создать"
                "Переместить документ" -> "Переместить"
                "Экспорт документа" -> "Экспортировать"
                "Редактирование текста OCR", "Переименовать документ", "Срок документа" -> "Сохранить"
                "Корзина" -> "Восстановить"
                "Удалить документ?" -> "Удалить"
                else -> "ОК"
            }
            if (dialog.title == "Удалить документ?") {
                ok?.styleClass?.add("danger"); ok?.isDefaultButton = false
                (pane.lookupButton(ButtonType.CANCEL) as? Button)?.isDefaultButton = true
            }
        }
    }
    private fun error(message: String) { Alert(Alert.AlertType.ERROR, message, ButtonType.OK).apply { initOwner(stage); headerText = "Операция не выполнена"; themeDialog(this) }.showAndWait() }
    private fun <T> task(message: String, work: () -> T, ocrId: String? = null, done: (T) -> Unit) {
        if (busy) return
        val generation = accessGeneration
        busy = true; activeOcrId = ocrId; list.refresh(); actionButtons.forEach { it.isDisable = true }; status.text = message
        executor.execute {
            try {
                val value = work()
                Platform.runLater {
                    busy = false; activeOcrId = null; list.refresh(); actionButtons.forEach { it.isDisable = false }
                    if (generation == accessGeneration && stage.isShowing) done(value)
                    else {
                        if (value is ByteArray) value.fill(0)
                        if (value is Pair<*, *> && value.second is ByteArray) (value.second as ByteArray).fill(0)
                    }
                }
            } catch (e: Exception) {
                Platform.runLater { busy = false; activeOcrId = null; list.refresh(); actionButtons.forEach { it.isDisable = false }; if (generation != accessGeneration || !stage.isShowing) return@runLater; status.text = "Операция не выполнена."; error(when (e) {
                    is ApiException -> if (e.status == 401) "Неверный пароль или сессия завершена." else e.message ?: "Ошибка сервера"
                    is javax.crypto.AEADBadTagException -> "Неверный пароль восстановления или данные повреждены."
                    else -> e.message ?: e.javaClass.simpleName
                }) }
            }
        }
    }
    private fun login() {
        if (token != null) { error("Сначала выйдите из текущего аккаунта."); return }
        val name = username.text.trim(); val pass = password.text
        if (name.isEmpty() || pass.isEmpty()) {
            (if (name.isEmpty()) username else password).requestFocus()
            status.text = "Введите логин и пароль входа."; return
        }
        password.clear()
        task("Выполняем вход…", { api.login(name, pass) }) { token = it; identity = server + "\u0000" + name.lowercase(java.util.Locale.ROOT); username.clear(); updateAuthState(); status.text = if (hello.configured(identity!!)) "Вход выполнен. Откройте хранилище через Windows Hello или пароль восстановления." else "Вход выполнен. Введите пароль восстановления."; recoveryInput.requestFocus() }
    }
    private fun register() {
        val name = username.text.trim(); val pass = password.text
        if (!name.matches(Regex("[a-zA-Z0-9_.-]{3,40}"))) {
            username.requestFocus(); return error("Логин должен содержать от 3 до 40 латинских букв, цифр или знаков _ . -")
        }
        if (pass.length < 12 || pass.toByteArray().size > 72) {
            password.requestFocus(); return error("Пароль входа должен содержать не менее 12 символов и занимать до 72 байт в UTF-8.")
        }
        if (newRecovery.text.length < 12 || newRecovery.text == pass) {
            newRecovery.requestFocus(); return error("Пароль восстановления должен содержать не менее 12 символов и отличаться от пароля входа.")
        }
        if (newRecovery.text != confirmRecovery.text) {
            confirmRecovery.requestFocus(); return error("Пароли восстановления не совпадают.")
        }
        val recovery = newRecovery.text.toCharArray()
        password.clear(); newRecovery.clear(); confirmRecovery.clear()
        task("Создаём аккаунт…", { try { api.register(name, pass, recovery) } finally { recovery.fill('\u0000') } }) {
            switchRegistration(false); password.requestFocus(); status.text = "Аккаунт создан. Войдите и разблокируйте хранилище."
        }
    }
    private fun unlock() {
        val current = token ?: return error("Сначала войдите в аккаунт.")
        val recovery = recoveryInput.text.toCharArray(); recoveryInput.clear()
        if (recovery.isEmpty()) return error("Введите пароль восстановления.")
        task("Разблокируем хранилище…", { api.unlock(current, recovery) }) { key?.fill(0); key = it; idle.touch(nowMs()); updateAuthState(); status.text = "Хранилище разблокировано."; refresh() }
    }
    private fun lock() {
        clearDocumentDrag()
        accessGeneration++
        javafx.stage.Window.getWindows().toList().filterIsInstance<Stage>().filter { it.owner === stage }.forEach { it.hide() }
        previewWindows.toList().forEach { it.close() }; recoveryInput.clear(); key?.fill(0); key = null
        favorites.clear(); thumbnails.clear(); names.clear(); texts.clear(); dates.clear(); folders.clear(); savedFolders.clear(); knownRevisions.clear(); selectedFolder = null; documents.clear(); allIds.clear(); search.clear(); renderFolders(); count.text = "0 документов"
        updateAuthState(); status.text = "Хранилище заблокировано."
    }
    private fun interactiveHello(): WindowsHelloStore {
        stage.toFront()
        stage.requestFocus()
        val owner = HelloWindow.activate(stage.title)
        return WindowsHelloStore(provider = PassportHelloProvider(owner = owner))
    }

    private fun enableHello() {
        val account = identity ?: return
        val secret = key?.copyOf() ?: return
        val answer = Alert(Alert.AlertType.CONFIRMATION,
            "На этом компьютере хранилище можно будет открывать отпечатком или PIN Windows Hello. Способ выбирается в системном окне Windows. Пароль восстановления сохраните для других устройств и восстановления доступа.", ButtonType.OK, ButtonType.CANCEL).apply {
            initOwner(stage); headerText = "Включить Windows Hello?"; themeDialog(this)
        }.showAndWait().orElse(ButtonType.CANCEL)
        if (answer != ButtonType.OK) { secret.fill(0); return }
        val interactive = interactiveHello()
        task("Подтвердите настройку в Windows Hello…", {
            try { interactive.enable(account, secret) } finally { secret.fill(0) }
        }) { updateAuthState(); status.text = "Windows Hello включён. При следующей разблокировке пароль восстановления не потребуется." }
    }
    private fun unlockHello() {
        val account = identity ?: return
        val generation = accessGeneration
        val interactive = interactiveHello()
        task("Подтвердите открытие хранилища в Windows Hello…", { interactive.unlock(account) }) { opened ->
            if (generation != accessGeneration || account != identity || !stage.isShowing) { opened.fill(0); return@task }
            key?.fill(0); key = opened; idle.touch(nowMs()); updateAuthState(); status.text = "Хранилище открыто через Windows Hello."; refresh()
        }
    }
    private fun disableHello() {
        val account = identity ?: return
        task("Отключаем Windows Hello…", { hello.disable(account) }) {
            updateAuthState(); status.text = "Windows Hello отключён. Используйте пароль восстановления."
        }
    }
    private fun logout() {
        val current = token ?: return
        task("Выходим из аккаунта…", { api.logout(current) }) { token = null; identity = null; lock(); status.text = "Вы вышли из аккаунта." }
    }
    private data class Listing(val ids: List<String>, val metadata: Map<String, com.fasterxml.jackson.databind.JsonNode>, val remindersOk: Boolean, val revisions: Map<String, String>)
    private fun refresh() = refreshWithStatus(null)
    private fun refreshWithStatus(summary: String?) {
        val current = token ?: return error("Сначала войдите в аккаунт.")
        val secret = key?.copyOf(); val account = identity
        val preview = allIds.isEmpty()
        val generation = accessGeneration
        task("Обновляем документы…", {
            try {
                val ids = mutableListOf<String>()
                val revisions = mutableMapOf<String, String>()
                val meta = linkedMapOf<String, com.fasterxml.jackson.databind.JsonNode>()
                if (secret == null || account == null) ids.addAll(api.list(current))
                else {
                    val cache = ru.documentvault.sync.MetadataSync(
                        java.nio.file.Path.of(System.getProperty("user.home"), ".documentvault", "metadata"), account)
                    val read = ru.documentvault.sync.MetadataSync.Row { id, encrypted ->
                        ids.add(id)
                        revisions[id] = ru.documentvault.sync.MetadataSync.revision(encrypted)
                        if (encrypted != null) {
                            val plain = VaultCrypto.decrypt(secret, encrypted, "metadata:$id".toByteArray())
                            try { meta[id] = mapper.readTree(plain) } finally { plain.fill(0) }
                        }
                    }
                    if (preview && cache.preview(read)) {
                        val snapshot = Listing(ids.toList(), meta.toMap(), true, revisions.toMap())
                        Platform.runLater {
                            if (generation == accessGeneration && token == current && key != null && stage.isShowing) {
                                showListing(snapshot)
                                status.text = "Сохранённый список. Проверяем изменения…"
                            }
                        }
                    }
                    ids.clear(); meta.clear(); revisions.clear()
                    cache.sync(api.inventory(current), read)
                }
                val ok = if (secret != null && account != null && System.getProperty("os.name").startsWith("Windows")) runCatching {
                    WindowsReminderStore().replaceAccount(account, meta.mapNotNull { (id, v) -> v.path("expiry").asText("").takeIf(String::isNotBlank)?.let { id to LocalDate.parse(it) } }.toMap())
                }.isSuccess else true
                Listing(ids, meta, ok, revisions)
            } finally { secret?.fill(0) }
        }) { result ->
            showListing(result)
            status.text = (summary ?: "Документы обновлены.") + if (result.remindersOk) "" else " Напоминания не синхронизированы."
            notifyExpiries()
        }
    }

    private fun showListing(result: Listing) {
        knownRevisions.clear(); knownRevisions.putAll(result.revisions)
        favorites.clear(); thumbnails.clear(); names.clear(); texts.clear(); dates.clear(); folders.clear(); savedFolders.clear()
        result.metadata.forEach { (id, value) ->
            val folder = value.path("folder").asText("")
            if (value.path("recordType").asText("") == "documentvault.folder.v1") { if (folder.isNotBlank()) savedFolders.add(folder); return@forEach }
            if (value.path("favorite").asBoolean(false)) favorites.add(id)
            value.path("thumbnail").asText("").takeIf { it.length in 1..32768 }?.let { encoded ->
                runCatching {
                    val bytes = java.util.Base64.getDecoder().decode(encoded)
                    javafx.scene.image.Image(bytes.inputStream(), 96.0, 96.0, true, true)
                }.getOrNull()?.takeUnless { it.isError }?.let { thumbnails[id] = it }
            }
            if (folder.isNotBlank()) folders[id] = folder
            value.path("name").asText("").takeIf(String::isNotBlank)?.let { names[id] = it }
            value.path("text").asText("").takeIf(String::isNotBlank)?.let { texts[id] = it }
            value.path("expiry").asText("").takeIf(String::isNotBlank)?.let { dates[id] = LocalDate.parse(it) }
        }
        allIds.clear(); allIds.addAll(result.ids.filter { result.metadata[it]?.path("recordType")?.asText() != "documentvault.folder.v1" }); renderFolders(); filter()
    }
    private fun checkForRemoteChanges() {
        val current = token ?: return
        if (key == null || busy || syncChecking || draggedDocument != null) return
        val known = knownRevisions.toMap(); syncChecking = true
        executor.execute {
            val changed = runCatching {
                val remote = api.revisions(current)
                // Older servers omit revisions. New documents can arrive before their metadata.
                val changed = remote.keys != known.keys || remote.any { (id, rev) -> rev != null && known[id] != rev }
                changed && (remote.keys - known.keys).all { id ->
                    remote[id]?.isNotEmpty() ?: (api.metadata(current, id) != null)
                }
            }.getOrDefault(false)
            Platform.runLater {
                syncChecking = false
                if (changed && token == current && key != null && !busy && draggedDocument == null) refresh()
            }
        }
    }
    private val allIds = mutableListOf<String>()
    private fun filter() {
        val q = search.text.trim()
        folderCards.isVisible = selectedFolder.isNullOrEmpty() && q.isEmpty() && folderCards.children.isNotEmpty()
        folderCards.isManaged = folderCards.isVisible
        pageHeading.text = when {
            q.isNotEmpty() -> "Результаты поиска"
            selectedFolder == null -> "Все документы"
            selectedFolder == "" -> "Без папки"
            else -> selectedFolder
        }
        list.selectionModel.clearSelection()
        val today = LocalDate.now()
        documents.setAll(allIds.filter { id ->
            if (!fileFilter.matches(dates[id]?.toString(), texts[id], today, id in favorites)) return@filter false
            if (q.isEmpty()) selectedFolder == null || folders.getOrDefault(id, "") == selectedFolder
            else OcrSearch.matches("${names[id] ?: id} ${texts[id] ?: ""}", q)
        }.sortedWith(sortOrder.comparator<String>({ names[it] ?: it }, { dates[it]?.toString() })))
        count.text = documents.size.toString()
        emptyTitle.text = if (q.isNotEmpty() || fileFilter != DocumentFilter.ALL) "Ничего не найдено" else "Здесь пока нет файлов"
        emptyHint.text = when {
            fileFilter != DocumentFilter.ALL -> "Выберите «Все файлы», чтобы сбросить фильтр."
            q.isNotEmpty() -> "Попробуйте другой запрос или очистите поиск."
            allIds.isEmpty() -> "Добавьте изображение или PDF до 15 МиБ."
            else -> "Добавьте файл или переместите его из другой папки."
        }
    }
    private fun renderFolders() {
        folderBar.children.clear(); folderCards.children.clear()
        fun configureDrop(target: Button, folder: String) {
            val highlight = javafx.css.PseudoClass.getPseudoClass("drop-target")
            target.tooltip = Tooltip("Перетащите сюда документ")
            target.setOnDragEntered { event -> target.pseudoClassStateChanged(highlight, canDropDocument(event.dragboard.getContent(documentDragFormat) as? String, folder)) }
            target.setOnDragExited { target.pseudoClassStateChanged(highlight, false) }
            target.setOnDragOver { event ->
                val id = event.dragboard.getContent(documentDragFormat) as? String
                if (canDropDocument(id, folder) && event.gestureSource is ListCell<*>) event.acceptTransferModes(javafx.scene.input.TransferMode.MOVE)
                event.consume()
            }
            target.setOnDragDropped { event ->
                val id = event.dragboard.getContent(documentDragFormat) as? String
                val valid = event.gestureSource is ListCell<*> && completeDocumentDrop(id, folder)
                target.pseudoClassStateChanged(highlight, false)
                event.isDropCompleted = valid; event.consume()
            }
        }
        fun chip(title: String, folder: String?, acceptFiles: Boolean) {
            val chip = Button(title).apply {
                styleClass.add(if (selectedFolder == folder) "folder-active" else "folder-chip")
                maxWidth = Double.MAX_VALUE
                graphic = VaultArtwork.icon(if (folder == null) "files" else "folder")
                accessibleText = title
                setOnAction { selectedFolder = folder; search.clear(); renderFolders(); filter() }
            }
            if (acceptFiles) configureDrop(chip, folder.orEmpty())
            folderBar.children.add(chip)
        }
        chip("Все документы", null, false); chip("Без папки", "", true)
        (savedFolders + folders.values).filter(String::isNotBlank).distinct().sorted().forEach { name ->
            chip(name, name, true)
            val tile = Button(name).apply {
                styleClass.add("folder-tile"); accessibleText = "Открыть папку $name"
                graphic = folderIcon()
                contentDisplay = ContentDisplay.LEFT; graphicTextGap = 10.0
                setOnAction { selectedFolder = name; renderFolders(); filter() }
            }
            configureDrop(tile, name); folderCards.children.add(tile)
        }
        folderCards.isVisible = (selectedFolder == null || selectedFolder == "") && search.text.isNullOrBlank() && folderCards.children.isNotEmpty(); folderCards.isManaged = folderCards.isVisible
        folderBar.children.add(0, Button("+ Папка").apply { maxWidth = Double.MAX_VALUE; styleClass.add("new-folder"); setOnAction { if (!busy) createFolderDialog() } })
    }
    private fun beginDocumentDrag(id: String?): Boolean {
        if (id == null || id !in allIds || key == null || token == null || identity == null || busy) return false
        dragIds = list.selectionModel.selectedItems.toList().takeIf { id in it } ?: listOf(id)
        draggedDocument = id; draggedAccount = identity; draggedGeneration = accessGeneration
        return true
    }
    private fun canDropDocument(id: String?, folder: String): Boolean =
        id != null && id == draggedDocument && id in allIds && draggedAccount == identity && draggedGeneration == accessGeneration &&
            token != null && key != null && !busy && (folder.isEmpty() || folder in savedFolders || folder in folders.values) &&
            dragIds.all { it in allIds } && dragIds.any { folders.getOrDefault(it, "") != folder }
    private fun completeDocumentDrop(id: String?, folder: String): Boolean {
        if (!canDropDocument(id, folder)) return false
        val ids = dragIds
        clearDocumentDrag(); moveDocuments(ids, folder); return true
    }
    private fun clearDocumentDrag() {
        dragIds = emptyList(); draggedDocument = null; draggedAccount = null; draggedGeneration = -1L
        val highlight = javafx.css.PseudoClass.getPseudoClass("drop-target")
        (folderBar.children + folderCards.children).forEach { it.pseudoClassStateChanged(highlight, false) }
    }
    private fun folderIcon() = javafx.scene.shape.SVGPath().apply { content = "M2 5 C2 3.9 2.9 3 4 3 H14 L18 7 H34 C35.1 7 36 7.9 36 9 V25 C36 26.1 35.1 27 34 27 H4 C2.9 27 2 26.1 2 25 Z"; styleClass.add("folder-icon") }
    private fun createFolderDialog() {
        if (key == null || token == null) return error("Сначала разблокируйте хранилище.")
        val input = TextInputDialog().apply { initOwner(stage); title = "Новая папка"; headerText = "Название папки"; themeDialog(this) }.showAndWait().orElse(null) ?: return
        createFolder(input.trim())
    }
    private fun createFolder(name: String) {
        if (name.isEmpty() || name.length > 80 || name.contains('/') || name.contains('\\')) return error("Название папки: от 1 до 80 символов, без слешей.")
        if (name in savedFolders) { selectedFolder = name; renderFolders(); filter(); status.text = "Папка уже существует."; return }
        val current = token ?: return error("Сначала войдите в аккаунт."); val secret = key?.copyOf() ?: return error("Сначала разблокируйте хранилище.")
        task("Создаём зашифрованную папку…", {
            try {
                val id = UUID.randomUUID().toString(); val payload = DocumentPayload.encode("folder", byteArrayOf())
                try { api.upload(current, id, VaultCrypto.encrypt(secret, payload, "document:$id".toByteArray())) } finally { payload.fill(0) }
                val metadata = mapper.writeValueAsBytes(mapOf("recordType" to "documentvault.folder.v1", "folder" to name))
                try {
                    try { api.saveMetadata(current, id, VaultCrypto.encrypt(secret, metadata, "metadata:$id".toByteArray())) }
                    catch (failure: Exception) { try { api.delete(current, id) } catch (_: Exception) { }; throw failure }
                } finally { metadata.fill(0) }
            } finally { secret.fill(0) }
        }) { savedFolders.add(name); selectedFolder = name; renderFolders(); filter(); status.text = "Папка создана и синхронизирована." }
    }
    private data class FolderChoice(val folder: String, val label: String) { override fun toString() = label }
    private fun chooseFolder() {
        val ids = list.selectionModel.selectedItems.toList()
        if (ids.isEmpty()) return
        val options = listOf(FolderChoice("", "Без папки (корень)")) + (savedFolders + folders.values).filter(String::isNotBlank).distinct().sorted().map { FolderChoice(it, it) }
        val dialog = ChoiceDialog(options.first(), options).apply { initOwner(stage); title = "Переместить документ"; headerText = "Выберите папку"; themeDialog(this) }
        val chosen = dialog.showAndWait().orElse(null) ?: return
        moveDocuments(ids, chosen.folder)
    }
    private fun moveDocuments(ids: List<String>, folder: String) {
        if (ids.size == 1) return moveDocument(ids.single(), folder)
        batchDocuments(ids.filter { folders.getOrDefault(it, "") != folder }, folder)
    }
    private fun moveDocument(id: String, folder: String) {
        if (id !in allIds || key == null || token == null || busy) return
        saveMetadata(id, "Перемещаем документ…", { it.put("folder", folder) }) {
            if (folder.isEmpty()) folders.remove(id) else folders[id] = folder
            renderFolders(); filter(); status.text = "Документ перемещён."
        }
    }

    private fun selected(): String? = list.selectionModel.selectedItems.singleOrNull() ?: run { error("Выберите один документ."); null }
    private fun upload() {
        val files = FileChooser().apply { title = "Выберите один или несколько документов" }
            .showOpenMultipleDialog(stage) ?: return
        uploadFiles(files.distinct())
    }
    private fun uploadFiles(files: List<java.io.File>) {
        if (busy || files.isEmpty()) return
        val current = token ?: return error("Сначала войдите в аккаунт.")
        val secret = key?.copyOf() ?: return error("Сначала разблокируйте хранилище.")
        val destination = selectedFolder.orEmpty()
        val account = identity
        val generation = accessGeneration
        task("Шифруем и загружаем файлы…", {
            try {
                UploadBatch.run(files, { file ->
                    require(Files.size(file.toPath()) <= FILE_LIMIT) { "Размер файла превышает 15 МиБ." }
                    val id = UUID.randomUUID().toString()
                    val content = Files.readAllBytes(file.toPath())
                    try {
                        val payload = DocumentPayload.encode(file.name, content)
                        try { api.upload(current, id, VaultCrypto.encrypt(secret, payload, "document:$id".toByteArray())) }
                        finally { payload.fill(0) }
                        val meta = mapper.writeValueAsBytes(mapOf("name" to file.name, "text" to "", "expiry" to "",
                            "folder" to destination, "thumbnail" to DocumentThumbnail.create(file.name, content)))
                        try { api.saveMetadata(current, id, VaultCrypto.encrypt(secret, meta, "metadata:$id".toByteArray())) }
                        catch (_: Exception) { return@run UploadBatch.Result.NO_METADATA }
                        finally { meta.fill(0) }
                        try {
                            Platform.runLater { if (accessGeneration == generation) status.text = "Распознаём: ${file.name}" }
                            recognizeAndSave(current, secret, id, file.name, content, null, account, file.name)
                            UploadBatch.Result.COMPLETE
                        } catch (_: Exception) { UploadBatch.Result.NO_OCR }
                        catch (_: LinkageError) { UploadBatch.Result.NO_OCR }
                    } finally { content.fill(0) }
                }, { message -> Platform.runLater { if (accessGeneration == generation) status.text = message } })
            } finally { secret.fill(0) }
        }) { summary -> refreshWithStatus(summary) }
    }
    private fun download() {
        val current = token ?: return error("Сначала войдите в аккаунт."); val id = selected() ?: return
        val secret = key?.copyOf() ?: return error("Сначала разблокируйте хранилище.")
        val target = FileChooser().apply { title = "Сохранить документ"; initialFileName = names[id] ?: "document" }.showSaveDialog(stage) ?: run { secret.fill(0); return }
        task("Загружаем и расшифровываем…", {
            try {
                val plain = VaultCrypto.decrypt(secret, api.download(current, id), "document:$id".toByteArray())
                val file = try { DocumentPayload.decode(plain) } finally { plain.fill(0) }
                try { Files.write(target.toPath(), file.second) } finally { file.second.fill(0) }
            } finally { secret.fill(0) }
        }) { status.text = "Файл сохранён: ${target.name}" }
    }
    private fun exportDocument() {
        val current = token ?: return error("Сначала войдите в аккаунт."); val id = selected() ?: return
        if (key == null) return error("Сначала разблокируйте хранилище.")
        val format = ComboBox<DocumentExport.Format>().apply { items.addAll(DocumentExport.Format.entries); value = DocumentExport.Format.PDF }
        val withOcr = CheckBox("С распознанным текстом поверх документа").apply { isSelected = true }
        val page = Spinner<Int>(1, 20, 1)
        page.disableProperty().bind(format.valueProperty().isEqualTo(DocumentExport.Format.PDF))
        format.maxWidth = Double.MAX_VALUE
        val dialog = Dialog<ButtonType>().apply {
            initOwner(stage); title = "Экспорт документа"; headerText = "Выберите формат и содержимое"
            dialogPane.content = VBox(10.0, label("Формат"), format, withOcr, label("Страница для PNG/JPG (PDF сохраняет все страницы)"), page)
            dialogPane.buttonTypes.addAll(ButtonType.OK, ButtonType.CANCEL); themeDialog(this)
        }
        if (dialog.showAndWait().orElse(ButtonType.CANCEL) != ButtonType.OK) return
        val chosen = format.value; val ocr = withOcr.isSelected; val index = page.value
        val target = FileChooser().apply {
            title = "Экспорт ${chosen.name}"; initialFileName = DocumentExport.filename(names[id] ?: "document", chosen)
            extensionFilters.add(FileChooser.ExtensionFilter(chosen.name, "*.${chosen.extension}"))
        }.showSaveDialog(stage) ?: return
        val secret = key?.copyOf() ?: return
        task("Готовим экспорт ${chosen.name}…", {
            try {
                val plain = VaultCrypto.decrypt(secret, api.download(current, id), "document:$id".toByteArray())
                val file = try { DocumentPayload.decode(plain) } finally { plain.fill(0) }
                try {
                    val positions = if (ocr) api.metadata(current, id)?.let { encrypted ->
                        val metadata = VaultCrypto.decrypt(secret, encrypted, "metadata:$id".toByteArray())
                        try { mapper.readTree(metadata).get("ocrLayout") } finally { metadata.fill(0) }
                    } else null
                    val bytes = DocumentExport.convert(file.first, file.second, chosen, ocr, positions, index)
                    try { Files.write(target.toPath(), bytes) } finally { bytes.fill(0) }
                } finally { file.second.fill(0) }
            } finally { secret.fill(0) }
        }) { status.text = "Экспорт сохранён: ${target.name}" }
    }
    private fun analyze() {
        val current = token ?: return error("Сначала войдите в аккаунт."); val id = selected() ?: return
        val secret = key?.copyOf() ?: return error("Сначала разблокируйте хранилище."); val previous = dates[id]; val account = identity; val displayName = names[id]
        task("Распознаём текст…", {
            try {
                val plain = VaultCrypto.decrypt(secret, api.download(current, id), "document:$id".toByteArray())
                val document = try { DocumentPayload.decode(plain) } finally { plain.fill(0) }
                try { recognizeAndSave(current, secret, id, document.first, document.second, previous, account, displayName) }
                finally { document.second.fill(0) }
            } finally { secret.fill(0) }
        }, id) { (text, expiry, reminderOk) ->
            texts[id] = text; if (expiry == null) dates.remove(id) else dates[id] = expiry; filter(); list.refresh()
            status.text = if (!reminderOk) "Текст сохранён, но напоминание не обновлено." else if (expiry == null) "Текст сохранён. Срок не найден." else "Текст сохранён. Срок: $expiry. Проверьте дату в документе."
        }
    }
    private data class PreviewPage(val width: Int, val height: Int, val pixels: IntArray, val pageCount: Int, val textLayer: com.fasterxml.jackson.databind.JsonNode? = null)
    private fun recognizeAndSave(current: String, secret: ByteArray, id: String, name: String, content: ByteArray,
                                 previous: LocalDate?, account: String?, displayName: String?): Triple<String, LocalDate?, Boolean> {
        val recognition = LocalOcr.recognizeDetailed(name, content)
        val text = recognition.text
        val original = api.metadata(current, id)
        val existing = original?.let { encrypted ->
            val bytes = VaultCrypto.decrypt(secret, encrypted, "metadata:$id".toByteArray()); try { mapper.readTree(bytes) } finally { bytes.fill(0) }
        }
        val data = if (existing is ObjectNode) existing.deepCopy() else mapper.createObjectNode()
        if (!data.hasNonNull("name")) data.put("name", displayName ?: name)
        val expiry = if (!data.has("expiry")) previous ?: DocumentDates.automaticExpiry(text)
            else data.path("expiry").asText().takeIf(String::isNotBlank)?.let { LocalDate.parse(it) }
                ?: if (previous == null) DocumentDates.automaticExpiry(text) else null
        data.put("text", text)
        data.put("expiry", expiry?.toString() ?: "")
        if (recognition.layout == null) data.remove("ocrLayout") else data.set<com.fasterxml.jackson.databind.JsonNode>("ocrLayout", recognition.layout)
        val bytes = mapper.writeValueAsBytes(data); try { api.updateMetadata(current, id, VaultCrypto.encrypt(secret, bytes, "metadata:$id".toByteArray()), original) } finally { bytes.fill(0) }
        val reminderOk = if (account != null && System.getProperty("os.name").startsWith("Windows")) runCatching { WindowsReminderStore().put(account, id, expiry) }.isSuccess else true
        return Triple(text, expiry, reminderOk)
    }
    private fun renderPreview(bytes: ByteArray, name: String, pageIndex: Int): PreviewPage {
        fun pixels(image: java.awt.image.BufferedImage, pages: Int): PreviewPage {
            val values = image.getRGB(0, 0, image.width, image.height, null, 0, image.width)
            return PreviewPage(image.width, image.height, values, pages)
        }
        if (name.endsWith(".pdf", true)) {
            org.apache.pdfbox.Loader.loadPDF(bytes).use { pdf ->
                require(pdf.numberOfPages in 1..20) { "Поддерживаются PDF не более 20 страниц." }
                require(pageIndex in 0 until pdf.numberOfPages) { "Страница PDF не найдена." }
                val box = pdf.getPage(pageIndex).cropBox
                val rendered = org.apache.pdfbox.rendering.PDFRenderer(pdf).renderImage(pageIndex, LocalOcr.pdfScale(box.width, box.height), org.apache.pdfbox.rendering.ImageType.RGB)
                try { return pixels(rendered, pdf.numberOfPages).copy(textLayer = runCatching { PdfTextLayer.page(pdf, pageIndex) }.getOrNull()) } finally { rendered.flush() }
            }
        }
        val image = LocalOcr.decodeImage(bytes); var oriented: java.awt.image.BufferedImage? = null
        try { oriented = LocalOcr.orientImage(image, LocalOcr.readOrientation(bytes)); return pixels(oriented, 1) }
        finally { if (oriented !== image) oriented?.flush(); image.flush() }
    }
    private data class LoadedPreview(val name: String, val contents: ByteArray, val layout: com.fasterxml.jackson.databind.JsonNode?, val text: String?)
    private fun preview() = openPreview(false)
    private fun previewWithOcr() = openPreview(true)
    private fun openPreview(withOcr: Boolean) {
        val current = token ?: return error("Сначала войдите в аккаунт."); val id = selected() ?: return
        val secret = key?.copyOf() ?: return error("Сначала разблокируйте хранилище."); val displayName = names[id]
        val needsThumbnail = id !in thumbnails
        task("Загружаем документ для просмотра…", {
            var contents: ByteArray? = null
            try {
                val plain = VaultCrypto.decrypt(secret, api.download(current, id), "document:$id".toByteArray())
                val document = try { DocumentPayload.decode(plain) } finally { plain.fill(0) }; contents = document.second
                val name = displayName ?: document.first
                if (needsThumbnail) {
                    val thumbnail = DocumentThumbnail.create(document.first, document.second)
                    if (thumbnail.isNotEmpty()) try {
                        writeMetadata(current, secret, id) { it.put("thumbnail", thumbnail) }
                    } catch (_: Exception) { /* Thumbnail sync is optional for preview. */ }
                }
                var recognizedText: String? = null
                val layout = if (!withOcr || name.endsWith(".pdf", true)) null else {
                    val encrypted = api.metadata(current, id) ?: throw IllegalStateException("Сначала распознайте документ заново.")
                    val metadata = VaultCrypto.decrypt(secret, encrypted, "metadata:$id".toByteArray())
                    try { val data = mapper.readTree(metadata); recognizedText = data.path("text").asText(""); data.path("ocrLayout").takeUnless { it.isMissingNode || it.isNull || it.path("words").size() == 0 } ?: throw IllegalStateException("Координаты текста не найдены. Распознайте изображение заново.") }
                    finally { metadata.fill(0) }
                }
                LoadedPreview(name, document.second, layout, recognizedText).also { contents = null }
            } finally { contents?.fill(0); secret.fill(0) }
        }, if (withOcr) id else null) { document ->
            if (key == null) { document.contents.fill(0); return@task }
            showPreview(document.name, document.contents, document.layout, document.text, if (withOcr) id else null)
        }
    }
    private fun renderOcrPreview(bytes: ByteArray, layout: com.fasterxml.jackson.databind.JsonNode): PreviewPage {
        val source = LocalOcr.decodeImage(bytes); var oriented: java.awt.image.BufferedImage? = null; var overlay: java.awt.image.BufferedImage? = null
        try {
            oriented = LocalOcr.orientImage(source, LocalOcr.readOrientation(bytes))
            val rendered = OcrImageOverlay.renderResult(oriented, layout); overlay = rendered.image
            return PreviewPage(overlay.width, overlay.height, overlay.getRGB(0, 0, overlay.width, overlay.height, null, 0, overlay.width), 1, rendered.layout)
        } finally { overlay?.flush(); if (oriented !== source) oriented?.flush(); source.flush() }
    }
    private fun showPreview(name: String, contents: ByteArray, layout: com.fasterxml.jackson.databind.JsonNode?, recognizedText: String?, ocrId: String?) {
        val window = Stage(); window.initOwner(stage); window.icons.setAll(VaultArtwork.icons); window.title = name; previewWindows.add(window)
        val image = javafx.scene.image.ImageView().apply { isPreserveRatio = true; isSmooth = true; fitWidth = 720.0 }
        val highlights = javafx.scene.Group().apply { isMouseTransparent = true }
        val page = javafx.scene.Group(image, highlights)
        val scroll = ScrollPane(page).apply { isFitToWidth = false; isFitToHeight = false; isPannable = false; prefViewportWidth = 760.0; prefViewportHeight = 620.0; styleClass.add("preview-pane") }
        var selection = layout?.let(::OcrTextSelection); var selectionStart = -1; var selectionEnd = -1; var selecting = false
        var anchorChar = -1; var focusChar = -1
        fun drawSelection() {
            highlights.children.clear()
            val width = image.boundsInLocal.width; val height = image.boundsInLocal.height
            selection?.selected(selectionStart, selectionEnd, anchorChar, focusChar)?.forEach { word ->
                val x = word.left * width; val y = word.top * height
                val highlight = javafx.scene.shape.Rectangle(x, y, (word.right - word.left) * width, (word.bottom - word.top) * height)
                highlight.fill = javafx.scene.paint.Color.rgb(100, 150, 255, 0.38)
                if (word.rise != 0.0) highlight.transforms.add(javafx.scene.transform.Shear(0.0,
                    word.rise * height / highlight.width, x + highlight.width / 2, y))
                highlights.children.add(highlight)
            }
        }
        image.boundsInLocalProperty().addListener { _, _, _ -> drawSelection() }
        fun copySelection() {
            val text = selection?.text(selectionStart, selectionEnd, anchorChar, focusChar).orEmpty()
            if (text.isNotEmpty()) { val content = javafx.scene.input.ClipboardContent(); content.putString(text); javafx.scene.input.Clipboard.getSystemClipboard().setContent(content); status.text = "Текст скопирован." }
        }
        val pageLabel = Label(""); val previous = Button("Назад"); val next = Button("Далее"); val smaller = Button("−"); val larger = Button("+"); val fit = Button("По ширине")
        val pageControls = HBox(8.0, previous, pageLabel, next).apply { alignment = Pos.CENTER }
        val zoomControls = FlowPane(8.0, 6.0, smaller, fit, larger).apply { alignment = Pos.CENTER }
        smaller.accessibleText = "Уменьшить"; larger.accessibleText = "Увеличить"
        scroll.tooltip = Tooltip("Колесо меняет масштаб. Перетаскивайте страницу мышью.")
        var currentPage = 0; var totalPages = 1; var closed = false
        fun render() {
            if (closed || busy) return
            val copy = contents.copyOf(); val index = currentPage
            task("Открываем страницу…", { try { if (layout == null) renderPreview(copy, name, index) else renderOcrPreview(copy, layout) } finally { copy.fill(0) } }, ocrId) { result ->
                try {
                    if (!closed) {
                        val frame = javafx.scene.image.WritableImage(result.width, result.height)
                        frame.pixelWriter.setPixels(0, 0, result.width, result.height, javafx.scene.image.PixelFormat.getIntArgbInstance(), result.pixels, 0, result.width)
                        image.image = frame; totalPages = result.pageCount; pageLabel.text = "Страница ${index + 1} из $totalPages"
                        image.fitWidth = 720.0; scroll.hvalue = 0.0; scroll.vvalue = 0.0
                        selection = result.textLayer?.let(::OcrTextSelection); selectionStart = -1; selectionEnd = -1; drawSelection()
                        previous.isDisable = index == 0; next.isDisable = index + 1 >= totalPages
                        pageControls.isVisible = totalPages > 1; pageControls.isManaged = totalPages > 1
                        status.text = "Документ открыт."
                    }
                } finally { result.pixels.fill(0) }
            }
        }
        previous.setOnAction { if (!busy && currentPage > 0) { currentPage--; render() } }
        next.setOnAction { if (!busy && currentPage + 1 < totalPages) { currentPage++; render() } }
        fun changeZoom(newWidth: Double, anchorX: Double, anchorY: Double) {
            val viewport = scroll.viewportBounds; val oldWidth = image.boundsInParent.width; val oldHeight = image.boundsInParent.height
            if (oldWidth <= 0.0 || oldHeight <= 0.0 || viewport.width <= 0 || viewport.height <= 0) return
            val oldOverflowX = (oldWidth - viewport.width).coerceAtLeast(0.0); val oldOverflowY = (oldHeight - viewport.height).coerceAtLeast(0.0)
            val imageX = (scroll.hvalue * oldOverflowX + anchorX.coerceIn(0.0, viewport.width)) / oldWidth
            val imageY = (scroll.vvalue * oldOverflowY + anchorY.coerceIn(0.0, viewport.height)) / oldHeight
            image.fitWidth = newWidth.coerceIn(180.0, 5000.0); image.applyCss(); image.parent?.layout()
            val newWidthActual = image.boundsInParent.width; val newHeightActual = image.boundsInParent.height
            val overflowX = (newWidthActual - viewport.width).coerceAtLeast(0.0); val overflowY = (newHeightActual - viewport.height).coerceAtLeast(0.0)
            scroll.hvalue = if (overflowX > 0) ((imageX * newWidthActual - anchorX) / overflowX).coerceIn(0.0, 1.0) else 0.0
            scroll.vvalue = if (overflowY > 0) ((imageY * newHeightActual - anchorY) / overflowY).coerceIn(0.0, 1.0) else 0.0
        }
        fun centerZoom(value: Double) = changeZoom(value, scroll.viewportBounds.width / 2, scroll.viewportBounds.height / 2)
        smaller.setOnAction { centerZoom(image.fitWidth / 1.25) }
        larger.setOnAction { centerZoom(image.fitWidth * 1.25) }
        fit.setOnAction { centerZoom((scroll.viewportBounds.width - 20).coerceAtLeast(180.0)) }
        scroll.addEventFilter(javafx.scene.input.ScrollEvent.SCROLL) { event ->
            if (image.image != null && event.deltaY != 0.0) {
                val point = scroll.sceneToLocal(event.sceneX, event.sceneY)
                changeZoom(image.fitWidth * if (event.deltaY > 0) 1.15 else 1.0 / 1.15, point.x, point.y); event.consume()
            }
        }
        var dragX = 0.0; var dragY = 0.0; var startH = 0.0; var startV = 0.0
        image.setOnMousePressed { event -> if (event.button == javafx.scene.input.MouseButton.PRIMARY) {
            val hit = if (image.boundsInLocal.width > 0 && image.boundsInLocal.height > 0) selection?.hit(event.x / image.boundsInLocal.width, event.y / image.boundsInLocal.height) ?: -1 else -1
            if (hit >= 0) {
                val layer = selection ?: return@setOnMousePressed
                selectionStart = hit; selectionEnd = hit
                anchorChar = layer.character(hit, event.x / image.boundsInLocal.width)
                focusChar = anchorChar
                if (event.clickCount >= 2) {
                    val range = layer.wordRange(hit, anchorChar)
                    anchorChar = range.first; focusChar = range.last
                }
                selecting = true; drawSelection(); image.cursor = javafx.scene.Cursor.TEXT
                event.consume(); return@setOnMousePressed
            }
            selectionStart = -1; selectionEnd = -1; drawSelection()
            selecting = false
            dragX = event.sceneX; dragY = event.sceneY; startH = scroll.hvalue; startV = scroll.vvalue
            image.cursor = javafx.scene.Cursor.CLOSED_HAND; event.consume()
        } }
        image.setOnMouseDragged { event -> if (event.isPrimaryButtonDown) {
            if (selecting) {
                val x = event.x / image.boundsInLocal.width
                selection?.let { layer ->
                    selectionEnd = layer.nearest(x, event.y / image.boundsInLocal.height)
                    if (selectionEnd >= 0) focusChar = layer.character(selectionEnd, x)
                }
                drawSelection(); event.consume(); return@setOnMouseDragged
            }
            val overflowX = (image.boundsInParent.width - scroll.viewportBounds.width).coerceAtLeast(0.0)
            val overflowY = (image.boundsInParent.height - scroll.viewportBounds.height).coerceAtLeast(0.0)
            if (overflowX > 0) scroll.hvalue = (startH - (event.sceneX - dragX) / overflowX).coerceIn(0.0, 1.0)
            if (overflowY > 0) scroll.vvalue = (startV - (event.sceneY - dragY) / overflowY).coerceIn(0.0, 1.0)
            event.consume()
        } }
        image.setOnMouseMoved { event ->
            val hit = if (image.boundsInLocal.width > 0 && image.boundsInLocal.height > 0) selection?.hit(event.x / image.boundsInLocal.width, event.y / image.boundsInLocal.height) ?: -1 else -1
            image.cursor = if (hit >= 0) javafx.scene.Cursor.TEXT else javafx.scene.Cursor.OPEN_HAND
        }
        image.setOnMouseReleased { event ->
            selecting = false
            val hit = if (image.boundsInLocal.width > 0 && image.boundsInLocal.height > 0) selection?.hit(event.x / image.boundsInLocal.width, event.y / image.boundsInLocal.height) ?: -1 else -1
            image.cursor = if (hit >= 0) javafx.scene.Cursor.TEXT else javafx.scene.Cursor.OPEN_HAND
        }
        image.cursor = javafx.scene.Cursor.OPEN_HAND
        val display: javafx.scene.Node = scroll
        if (selection != null || name.endsWith(".pdf", true)) {
            val copy = Button("Копировать выделенное").apply { styleClass.add("secondary"); setOnAction { copySelection() } }
            zoomControls.children.add(copy)
            window.addEventHandler(javafx.scene.input.KeyEvent.KEY_PRESSED) { event -> if (event.isShortcutDown && event.code == javafx.scene.input.KeyCode.C) { copySelection(); event.consume() } }
        }
        val previewTitle = Label(name).apply { styleClass.add("section-title"); maxWidth = Double.MAX_VALUE; tooltip = Tooltip(name) }
        val content = VBox(12.0, previewTitle, display, zoomControls, pageControls).apply { padding = Insets(18.0); VBox.setVgrow(display, Priority.ALWAYS) }
        content.styleClass.add("app"); content.pseudoClassStateChanged(javafx.css.PseudoClass.getPseudoClass("light"), light)
        listOf(previous, next, smaller, larger, fit).forEach { it.styleClass.add("secondary") }
        window.scene = Scene(content, 820.0, 760.0).apply { stylesheets.add(VaultFxApp::class.java.getResource("/vault-fx.css")!!.toExternalForm()) }; window.minWidth = 420.0; window.minHeight = 400.0
        window.setOnHidden { closed = true; image.image = null; highlights.children.clear(); contents.fill(0); previewWindows.remove(window) }
        watchInput(window.scene)
        window.show(); render()
    }
    private fun renameDocument() {
        val id = selected() ?: return; val old = names[id] ?: id
        val chosen = TextInputDialog(old).apply { initOwner(stage); title = "Переименовать документ"; headerText = "Новое название"; themeDialog(this) }.showAndWait().orElse(null) ?: return
        var name = chosen.trim()
        if (name.isEmpty() || name == "." || name == ".." || name.contains('/') || name.contains('\\') || name.toByteArray(Charsets.UTF_8).size > 240) return error("Укажите название до 240 байт без слешей.")
        val ext = old.substringAfterLast('.', ""); if (ext.isNotEmpty() && !name.endsWith(".$ext", true)) name += ".$ext"
        if (name.toByteArray(Charsets.UTF_8).size > 240) return error("Название слишком длинное.")
        val newName = name
        saveMetadata(id, "Переименовываем документ…", { it.put("name", newName) }) { names[id] = newName; filter(); list.selectionModel.select(id); list.refresh(); status.text = "Название сохранено." }
    }
    private fun editOcr() {
        val id = selected() ?: return; if (key == null) return error("Сначала разблокируйте хранилище.")
        val input = TextArea(texts[id] ?: "").apply { prefRowCount = 14; prefColumnCount = 60; isWrapText = true }
        val dialog = Dialog<String>().apply {
            initOwner(stage); title = "Редактирование текста OCR"; headerText = "Изменения относятся к распознанному тексту, исходный файл не меняется."; themeDialog(this)
            dialogPane.content = input; dialogPane.buttonTypes.addAll(ButtonType.OK, ButtonType.CANCEL); setResultConverter { if (it == ButtonType.OK) input.text else null }
        }
        val corrected = dialog.showAndWait().orElse(null) ?: return
        saveMetadata(id, "Сохраняем текст…", { data ->
            if (data.path("text").asText("") != corrected) {
                val layout = data.path("ocrLayout"); val words = layout.path("words")
                val tokens = corrected.trim().takeIf { it.isNotEmpty() }?.split(Regex("\\s+")) ?: emptyList()
                val visibleWords = if (words.isArray) words.filter { it.isArray && it.size() == 5 && it[0].asText().isNotEmpty() } else emptyList()
                if (words.isArray && words.all { it.isArray && it.size() == 5 } && visibleWords.size == tokens.size) {
                    visibleWords.forEachIndexed { index, word -> (word as com.fasterxml.jackson.databind.node.ArrayNode).set(0, mapper.nodeFactory.textNode(tokens[index])) }
                } else data.remove("ocrLayout")
            }
            data.put("text", corrected)
        }) { texts[id] = corrected; filter(); list.selectionModel.select(id); status.text = "Текст OCR сохранён. Если число слов изменилось, распознайте изображение заново для наложения." }
    }
    private fun saveMetadata(id: String, message: String, update: (ObjectNode) -> Unit, complete: () -> Unit) {
        val current = token ?: return error("Сначала войдите в аккаунт.")
        val secret = key?.copyOf() ?: return error("Сначала разблокируйте хранилище.")
        task(message, {
            try {
                writeMetadata(current, secret, id, update)
            } finally { secret.fill(0) }
        }) { complete() }
    }
    private fun writeMetadata(current: String, secret: ByteArray, id: String, update: (ObjectNode) -> Unit) {
        val original = api.metadata(current, id)
        val existing = original?.let { encrypted -> val plain = VaultCrypto.decrypt(secret, encrypted, "metadata:$id".toByteArray()); try { mapper.readTree(plain) } finally { plain.fill(0) } }
        val data = if (existing is ObjectNode) existing.deepCopy() else mapper.createObjectNode(); update(data)
        val plain = mapper.writeValueAsBytes(data); try { api.updateMetadata(current, id, VaultCrypto.encrypt(secret, plain, "metadata:$id".toByteArray()), original) } finally { plain.fill(0) }
    }

    private fun batchDocuments(ids: List<String>, folder: String?) {
        val current = token ?: return
        if (busy || ids.isEmpty() || ids.any { it !in allIds }) return
        val secret = key?.copyOf() ?: return
        task(if (folder == null) "Удаляем документы…" else "Перемещаем документы…", {
            var completed = 0
            try {
                for (id in ids) {
                    if (Thread.currentThread().isInterrupted) break
                    if (folder == null) api.moveToTrash(current, id)
                    else writeMetadata(current, secret, id) { it.put("folder", folder) }
                    completed++
                }
            } catch (e: Exception) {
                if (completed == 0) throw e
            } finally { secret.fill(0) }
            completed
        }) { completed ->
            val summary = if (completed < ids.size) "Операция прервана. Выполнено: $completed из ${ids.size}."
                else if (folder == null) "Удалено файлов: $completed." else "Перемещено файлов: $completed."
            refreshWithStatus(summary)
        }
    }

    private fun showTrash() {
        val current = token ?: return
        val secret = key?.copyOf() ?: return
        val generation = accessGeneration
        task("Открываем корзину…", {
            try { api.trash(current, secret) } finally { secret.fill(0) }
        }) { entries ->
            if (entries.isEmpty()) { status.text = "Корзина пуста."; return@task }
            val dialog = ChoiceDialog(entries.first(), entries).apply {
                initOwner(stage); title = "Корзина"; headerText = "Выберите файл для восстановления"
                contentText = "Хранение 30 дней"; themeDialog(this)
            }
            val chosen = dialog.showAndWait().orElse(null) ?: return@task
            if (generation != accessGeneration || current != token || key == null) return@task
            task("Восстанавливаем файл…", { api.restore(current, chosen.id) }) {
                selectedFolder = null; search.clear(); refreshWithStatus("Файл восстановлен.")
            }
        }
    }

    private fun confirmDelete() {
        val ids = list.selectionModel.selectedItems.toList()
        if (ids.size > 1) {
            val remove = ButtonType("Удалить", ButtonBar.ButtonData.OK_DONE)
            val dialog = Alert(Alert.AlertType.CONFIRMATION,
                "Файлы будут перемещены в корзину на 30 дней.",
                ButtonType.CANCEL, remove).apply {
                initOwner(stage); title = "Удаление файлов"; headerText = "Удалить выбранные файлы (${ids.size})?"
                themeDialog(this)
            }
            if (dialog.showAndWait().orElse(ButtonType.CANCEL) == remove) batchDocuments(ids, null)
            return
        }
        val id = selected() ?: return; if (key == null) return error("Сначала разблокируйте хранилище.")
        val answer = Alert(Alert.AlertType.CONFIRMATION, "«${names[id] ?: id}» будет перемещён в корзину на 30 дней.", ButtonType.CANCEL, ButtonType.OK).apply { initOwner(stage); title = "Удалить документ?"; headerText = "Удалить документ?"; themeDialog(this) }.showAndWait().orElse(ButtonType.CANCEL)
        if (answer != ButtonType.OK) return
        deleteDocument(id)
    }
    private fun deleteDocument(id: String) {
        val current = token ?: return error("Сначала войдите в аккаунт."); val account = identity
        task("Удаляем документ…", {
            api.moveToTrash(current, id)
            if (account != null && System.getProperty("os.name").startsWith("Windows")) runCatching { WindowsReminderStore().put(account, id, null) }.isSuccess else true
        }) { reminderOk ->
            allIds.remove(id); thumbnails.remove(id); favorites.remove(id); names.remove(id); texts.remove(id); dates.remove(id); folders.remove(id); renderFolders(); filter()
            status.text = if (reminderOk) "Документ удалён." else "Документ удалён, но напоминание не обновлено."
        }
    }

    private fun showExpiries() {
        if (key == null) return error("Сначала разблокируйте хранилище.")
        val body = VBox(10.0)
        if (dates.isEmpty()) body.children.add(label("У документов пока нет сроков действия."))
        for ((id, date) in dates.entries.sortedBy { it.value }) {
            val due = Label(date.format(dateFormat)).apply {
                minWidth = Region.USE_PREF_SIZE
                if (!date.isAfter(LocalDate.now().plusDays(30))) styleClass.add("warning")
            }
            body.children.add(HBox(16.0, due, Label(names[id] ?: id).apply { isWrapText = true }))
        }
        Dialog<ButtonType>().apply {
            initOwner(stage); title = "Сроки документов"; headerText = "Сроки документов"
            dialogPane.content = ScrollPane(body).apply { isFitToWidth = true; prefViewportWidth = 440.0; maxHeight = 360.0; styleClass.add("folder-scroll") }
            dialogPane.buttonTypes.add(ButtonType.OK); themeDialog(this)
        }.showAndWait()
    }
    private fun editExpiry() {
        val current = token ?: return error("Сначала войдите в аккаунт."); val id = selected() ?: return
        val picker = DatePicker(dates[id]).apply {
            promptText = "ДД.ММ.ГГГГ"
            accessibleText = "Срок действия"
            maxWidth = Double.MAX_VALUE
            HBox.setHgrow(this, Priority.ALWAYS)
        }
        val strictDate = dateFormat.withResolverStyle(java.time.format.ResolverStyle.STRICT)
        fun parseDate(text: String): LocalDate? {
            val value = text.trim()
            return if (value.isEmpty()) null else LocalDate.parse(value,
                if ('.' in value) strictDate else java.time.format.DateTimeFormatter.ISO_LOCAL_DATE)
        }
        picker.converter = object : javafx.util.StringConverter<LocalDate>() {
            override fun toString(date: LocalDate?) = date?.format(dateFormat).orEmpty()
            override fun fromString(text: String): LocalDate? = try { parseDate(text) }
                catch (_: java.time.DateTimeException) { picker.value }
        }
        val clear = Button("Без срока").apply {
            setOnAction { picker.value = null; picker.editor.clear() }
        }
        val hint = Label("Выберите дату в календаре или введите её вручную.").apply { styleClass.add("muted") }
        val dialog = Dialog<ButtonType>().apply {
            initOwner(stage); title = "Срок документа"; headerText = "Срок действия документа"
            dialogPane.content = VBox(10.0, HBox(10.0, picker, clear).apply { alignment = Pos.CENTER_LEFT }, hint)
            dialogPane.buttonTypes.addAll(ButtonType.OK, ButtonType.CANCEL)
            themeDialog(this)
        }
        val save = dialog.dialogPane.lookupButton(ButtonType.OK)
        picker.editor.textProperty().addListener { _, _, text ->
            val valid = try { parseDate(text); true } catch (_: java.time.DateTimeException) { false }
            save.isDisable = !valid
            hint.text = if (valid) "Выберите дату в календаре или введите её вручную." else "Проверьте дату. Пример — 31.12.2030"
            hint.styleClass.setAll("label", if (valid) "muted" else "warning")
        }
        if (dialog.showAndWait().orElse(null) != ButtonType.OK || token != current) return
        val date = parseDate(picker.editor.text)
        val secret = key?.copyOf() ?: return error("Сначала разблокируйте хранилище.")
        val account = identity
        task("Сохраняем срок…", {
            try {
                val original = api.metadata(current, id)
                val existing = original?.let { encrypted -> val plain = VaultCrypto.decrypt(secret, encrypted, "metadata:$id".toByteArray()); try { mapper.readTree(plain) } finally { plain.fill(0) } }
                val data = if (existing is ObjectNode) existing.deepCopy() else mapper.createObjectNode(); data.put("expiry", date?.toString() ?: "")
                val bytes = mapper.writeValueAsBytes(data); try { api.updateMetadata(current, id, VaultCrypto.encrypt(secret, bytes, "metadata:$id".toByteArray()), original) } finally { bytes.fill(0) }
                if (account != null && System.getProperty("os.name").startsWith("Windows")) runCatching { WindowsReminderStore().put(account, id, date) }.isSuccess else true
            } finally { secret.fill(0) }
        }) { ok -> if (date == null) dates.remove(id) else dates[id] = date; reminderDay = null; list.refresh(); status.text = if (ok) "Срок сохранён." else "Срок сохранён, но напоминание не обновлено." }
    }
    private fun notifyExpiries() {
        if (key == null || busy) return
        val today = LocalDate.now(); if (reminderDay == today) return
        if (dates.values.none { !it.isAfter(today.plusDays(30)) }) return
        reminderDay = today
        Alert(Alert.AlertType.INFORMATION, "Срок действия документов истёк или скоро истечёт. Откройте раздел «Сроки».", ButtonType.OK).apply {
            initOwner(stage); title = "Напоминание"; headerText = null; themeDialog(this)
        }.show()
    }
    private fun installReminders() { task("Настраиваем уведомления Windows…", { WindowsReminderTask.install() }) { status.text = if (it) "Фоновые уведомления включены." else "Фоновые уведомления уже настроены." } }
}

fun main(args: Array<String>) { Application.launch(VaultFxApp::class.java, *args) }
