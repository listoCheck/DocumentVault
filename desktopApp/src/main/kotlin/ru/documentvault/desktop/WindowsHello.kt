package ru.documentvault.desktop

import com.fasterxml.jackson.databind.ObjectMapper
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.WString
import com.sun.jna.platform.win32.Advapi32
import com.sun.jna.platform.win32.Advapi32Util
import com.sun.jna.platform.win32.Kernel32
import com.sun.jna.platform.win32.WinNT
import com.sun.jna.platform.win32.User32
import com.sun.jna.platform.win32.WinDef.HWND
import com.sun.jna.ptr.IntByReference
import com.sun.jna.ptr.PointerByReference
import com.sun.jna.win32.StdCallLibrary
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.Base64
import java.util.UUID

internal interface HelloKeyProvider {
    fun create(): String
    fun encrypt(alias: String, plaintext: ByteArray): ByteArray
    fun decrypt(alias: String, ciphertext: ByteArray, silent: Boolean = false): ByteArray
    fun delete(alias: String)
}
internal class HelloGestureRequired : IllegalStateException("Windows Hello требует подтверждения пользователя.")

/** Capture the JavaFX owner on the UI thread, before dispatching to the crypto worker. */
internal object HelloWindow {
    private fun ours(window: HWND): Boolean {
        val pid = IntByReference()
        val user = User32.INSTANCE
        return user.GetWindowThreadProcessId(window, pid) != 0 &&
            pid.value == Kernel32.INSTANCE.GetCurrentProcessId() && user.IsWindowVisible(window)
    }

    fun activate(title: String): HWND? {
        if (!System.getProperty("os.name").startsWith("Windows")) return null
        val user = User32.INSTANCE
        fun matches(hwnd: HWND): Boolean {
            if (!ours(hwnd)) return false
            val buffer = CharArray(title.length + 2)
            return user.GetWindowText(hwnd, buffer, buffer.size) == title.length && Native.toString(buffer) == title
        }
        var owner = user.GetActiveWindow()?.takeIf(::matches)
        // The confirmation dialog may just have closed, leaving no active HWND yet.
        if (owner == null) user.EnumWindows({ hwnd, _ ->
            if (matches(hwnd)) owner = hwnd
            owner == null
        }, null)
        return owner?.also { user.SetForegroundWindow(it) }
    }

    fun property(window: HWND): ByteArray? {
        if (!ours(window)) return null
        val address = Pointer.nativeValue(window.pointer)
        // NCRYPT_WINDOW_HANDLE_PROPERTY takes a pointer-sized HWND, not a DWORD.
        return ByteBuffer.allocate(Native.POINTER_SIZE).order(ByteOrder.nativeOrder()).apply {
            if (Native.POINTER_SIZE == 8) putLong(address) else putInt(address.toInt())
        }.array()
    }
}

/** No DPAPI fallback: only Passport KSP can use the non-exportable private key. */
internal class PassportHelloProvider(
    private val prompt: String = "DocumentVault — открыть хранилище",
    private val owner: HWND? = null
) : HelloKeyProvider {
    private interface Cng : StdCallLibrary {
        fun NCryptOpenStorageProvider(result: PointerByReference, name: WString, flags: Int): Int
        fun NCryptCreatePersistedKey(provider: Pointer, result: PointerByReference, algorithm: WString, name: WString, spec: Int, flags: Int): Int
        fun NCryptOpenKey(provider: Pointer, result: PointerByReference, name: WString, spec: Int, flags: Int): Int
        fun NCryptSetProperty(handle: Pointer, name: WString, data: ByteArray, size: Int, flags: Int): Int
        fun NCryptGetProperty(handle: Pointer, name: WString, data: ByteArray, size: Int, result: IntByReference, flags: Int): Int
        fun NCryptFinalizeKey(key: Pointer, flags: Int): Int
        fun NCryptEncrypt(key: Pointer, input: ByteArray, size: Int, padding: Pointer?, output: ByteArray, capacity: Int, result: IntByReference, flags: Int): Int
        fun NCryptDecrypt(key: Pointer, input: ByteArray, size: Int, padding: Pointer?, output: ByteArray, capacity: Int, result: IntByReference, flags: Int): Int
        fun NCryptDeleteKey(key: Pointer, flags: Int): Int
        fun NCryptFreeObject(handle: Pointer): Int
    }
    companion object {
        const val PROVIDER = "Microsoft Passport Key Storage Provider"
        private const val SILENT = 0x40
        private val cng by lazy { Native.load("ncrypt", Cng::class.java) }
        private fun check(code: Int) {
            if (code == 0) return
            if (code == 0x80090036.toInt() || code == 0x800704c7.toInt())
                throw IllegalStateException("Подтверждение Windows Hello отменено. Хранилище остаётся заблокированным.")
            throw IllegalStateException("Windows Hello недоступен или ключ устройства изменился (0x${code.toUInt().toString(16)}). Используйте пароль восстановления; проверьте PIN в параметрах входа Windows.")
        }
        private fun sid(): String {
            val token = WinNT.HANDLEByReference()
            check(Advapi32.INSTANCE.OpenProcessToken(Kernel32.INSTANCE.GetCurrentProcess(), WinNT.TOKEN_QUERY, token))
            return try { Advapi32Util.getTokenAccount(token.value).sidString }
            finally { Kernel32.INSTANCE.CloseHandle(token.value) }
        }
    }
    private fun <T> provider(block: (Pointer) -> T): T {
        check(System.getProperty("os.name").startsWith("Windows")) { "Windows Hello доступен только в Windows." }
        val handle = PointerByReference()
        check(cng.NCryptOpenStorageProvider(handle, WString(PROVIDER), 0))
        return try { block(handle.value) } finally { cng.NCryptFreeObject(handle.value) }
    }
    private fun attachOwner(key: Pointer) {
        val bytes = owner?.let(HelloWindow::property) ?: return
        val result = cng.NCryptSetProperty(key, WString("HWND Handle"), bytes, bytes.size, 0)
        // Older providers may not support a parent. Keep their normal system prompt.
        if (result != 0x80090029.toInt()) check(result)
    }
    private fun setInt(key: Pointer, property: String, value: Int) {
        val bytes = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(value).array()
        check(cng.NCryptSetProperty(key, WString(property), bytes, bytes.size, 0))
    }
    private fun getInt(key: Pointer, property: String): Int {
        val data = ByteArray(4); val count = IntByReference()
        check(cng.NCryptGetProperty(key, WString(property), data, data.size, count, 0))
        check(count.value == 4) { "Некорректное свойство ключа Windows Hello." }
        return ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN).int
    }
    private fun verify(key: Pointer) {
        check(getInt(key, "NgcCacheType") == 1) { "Windows Hello: ключ не требует обязательного подтверждения." }
        val usage = getInt(key, "Key Usage")
        check(usage and 1 != 0 && usage and 8 == 0) { "Windows Hello: неподдерживаемая политика ключа." }
        check(getInt(key, "Export Policy") == 0) { "Windows Hello: экспорт закрытого ключа запрещён." }
    }
    private fun <T> key(alias: String, allowUi: Boolean = false, block: (Pointer) -> T): T = provider { provider ->
        require(alias.startsWith(sid() + "//DocumentVault/")) { "Ключ Windows Hello принадлежит другому пользователю." }
        val handle = PointerByReference()
        check(cng.NCryptOpenKey(provider, handle, WString(alias), 0, if (allowUi) 0 else SILENT))
        try { verify(handle.value); block(handle.value) } finally { cng.NCryptFreeObject(handle.value) }
    }
    override fun create(): String = provider { provider ->
        val alias = sid() + "//DocumentVault/v1/" + UUID.randomUUID()
        val handle = PointerByReference()
        check(cng.NCryptCreatePersistedKey(provider, handle, WString("RSA"), WString(alias), 0, 0))
        var finalized = false
        try {
            attachOwner(handle.value)
            setInt(handle.value, "Length", 2048)
            setInt(handle.value, "Key Usage", 1)
            setInt(handle.value, "NgcCacheType", 1)
            check(cng.NCryptFinalizeKey(handle.value, 0)); finalized = true
            verify(handle.value)
            alias
        } catch (e: Exception) {
            if (finalized && cng.NCryptDeleteKey(handle.value, SILENT) == 0) handle.value = null
            throw e
        } finally { handle.value?.let { cng.NCryptFreeObject(it) } }
    }
    override fun encrypt(alias: String, plaintext: ByteArray): ByteArray = key(alias) { key ->
        val output = ByteArray(512); val count = IntByReference()
        try {
            check(cng.NCryptEncrypt(key, plaintext, plaintext.size, null, output, output.size, count, 2))
            require(count.value in 1..output.size)
            output.copyOf(count.value)
        } finally { output.fill(0) }
    }
    override fun decrypt(alias: String, ciphertext: ByteArray, silent: Boolean): ByteArray = key(alias, allowUi = !silent) { key ->
        if (!silent) attachOwner(key)
        setInt(key, "PinCacheIsGestureRequired", 1)
        val context = prompt.toByteArray(Charsets.UTF_16LE) + byteArrayOf(0, 0)
        check(cng.NCryptSetProperty(key, WString("Use Context"), context, context.size, 0))
        val output = ByteArray(512); val count = IntByReference()
        try {
            val code = cng.NCryptDecrypt(key, ciphertext, ciphertext.size, null, output, output.size, count, 2 or if (silent) SILENT else 0)
            if (silent && code == 0x80090022.toInt()) throw HelloGestureRequired()
            check(code)
            require(count.value in 1..output.size)
            output.copyOf(count.value)
        } finally { output.fill(0) }
    }
    override fun delete(alias: String) = provider { provider ->
        require(alias.startsWith(sid() + "//DocumentVault/"))
        val handle = PointerByReference()
        val code = cng.NCryptOpenKey(provider, handle, WString(alias), 0, SILENT)
        if (code == 0x80090016.toInt() || code == 0x8009000d.toInt()) return@provider
        check(code)
        val result = cng.NCryptDeleteKey(handle.value, SILENT)
        if (result != 0) { cng.NCryptFreeObject(handle.value); check(result) }
    }
}

/** Account/server-bound envelope; enrolment is committed only after a Hello round trip. */
internal class WindowsHelloStore(
    private val directory: Path = Path.of(System.getenv("LOCALAPPDATA") ?: System.getProperty("user.home"), "DocumentVault", "hello"),
    private val provider: HelloKeyProvider = PassportHelloProvider()
) {
    private val json = ObjectMapper()
    private fun digest(identity: String) = MessageDigest.getInstance("SHA-256").digest(identity.toByteArray(Charsets.UTF_8))
    private fun path(identity: String) = directory.resolve(digest(identity).joinToString("") { "%02x".format(it) } + ".json")
    private data class Record(val alias: String, val ciphertext: ByteArray)
    private fun read(identity: String): Record {
        val file = path(identity)
        require(Files.size(file) in 1..8192) { "Повреждена настройка Windows Hello. Используйте пароль восстановления." }
        val node = json.readTree(Files.readAllBytes(file))
        require(node.path("version").asInt() == 1)
        val alias = node.path("alias").asText(); require(alias.length in 1..1024)
        val bytes = Base64.getDecoder().decode(node.path("ciphertext").asText()); require(bytes.size == 256)
        return Record(alias, bytes)
    }
    fun configured(identity: String): Boolean = Files.isRegularFile(path(identity))
    fun enable(identity: String, master: ByteArray) {
        require(master.size == 32)
        Files.createDirectories(directory)
        val previous = if (configured(identity)) runCatching { read(identity) }.getOrNull() else null
        val alias = provider.create()
        var committed = false
        try {
            val plain = digest(identity) + master
            val encrypted = try { provider.encrypt(alias, plain) } finally { plain.fill(0) }
            val verified = provider.decrypt(alias, encrypted)
            val expected = digest(identity) + master
            try { require(MessageDigest.isEqual(verified, expected)) { "Проверка Windows Hello не пройдена." } }
            finally { verified.fill(0); expected.fill(0) }
            // A provider which allows silent reuse is not acceptable, even after a successful gesture.
            try {
                provider.decrypt(alias, encrypted, silent = true).fill(0)
                error("Провайдер допускает доступ без подтверждения Windows Hello. Настройка отменена.")
            } catch (_: HelloGestureRequired) { /* Only NTE_SILENT_CONTEXT proves interaction is required. */ }
            val record = json.createObjectNode().put("version", 1).put("alias", alias).put("ciphertext", Base64.getEncoder().encodeToString(encrypted))
            val temp = Files.createTempFile(directory, "hello-", ".tmp")
            try {
                Files.write(temp, json.writeValueAsBytes(record))
                Files.move(temp, path(identity), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
                committed = true
            } finally { Files.deleteIfExists(temp) }
            previous?.let { runCatching { provider.delete(it.alias) } }
        } finally { if (!committed) runCatching { provider.delete(alias) } }
    }
    fun unlock(identity: String): ByteArray {
        val record = read(identity)
        val plain = provider.decrypt(record.alias, record.ciphertext)
        return try {
            require(plain.size == 64 && MessageDigest.isEqual(plain.copyOfRange(0, 32), digest(identity))) { "Ключ Windows Hello не соответствует аккаунту и серверу." }
            plain.copyOfRange(32, 64)
        } finally { plain.fill(0) }
    }
    fun disable(identity: String) {
        if (!configured(identity)) return
        val record = read(identity)
        provider.delete(record.alias)
        Files.deleteIfExists(path(identity))
    }
}
