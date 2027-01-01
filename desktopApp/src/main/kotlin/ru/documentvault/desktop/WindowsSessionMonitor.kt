package ru.documentvault.desktop

import com.sun.jna.platform.win32.Kernel32
import com.sun.jna.platform.win32.User32
import com.sun.jna.platform.win32.WinDef
import com.sun.jna.platform.win32.WinUser
import com.sun.jna.platform.win32.Wtsapi32
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** WTS notifications arrive on a dedicated hidden window, never on the JavaFX thread. */
internal class WindowsSessionMonitor(private val onLock: () -> Unit) : AutoCloseable {
    @Volatile private var window: WinDef.HWND? = null
    private val ready = CountDownLatch(1)
    @Volatile private var closed = false
    @Volatile private var failure: Throwable? = null
    // Keep the callback strongly referenced until DestroyWindow finishes.
    private val callback = WinUser.WindowProc { hwnd, message, wParam, lParam ->
        when (message) {
            0x02B1 -> {
                if (wParam.toInt() in listOf(Wtsapi32.WTS_SESSION_LOCK, Wtsapi32.WTS_SESSION_LOGOFF,
                        Wtsapi32.WTS_CONSOLE_DISCONNECT, Wtsapi32.WTS_REMOTE_DISCONNECT)) onLock()
                WinDef.LRESULT(0)
            }
            WinUser.WM_CLOSE -> { User32.INSTANCE.DestroyWindow(hwnd); WinDef.LRESULT(0) }
            WinUser.WM_DESTROY -> { User32.INSTANCE.PostQuitMessage(0); WinDef.LRESULT(0) }
            else -> User32.INSTANCE.DefWindowProc(hwnd, message, wParam, lParam)
        }
    }
    fun start() {
        val thread = Thread({
            val user = User32.INSTANCE
            val instance = Kernel32.INSTANCE.GetModuleHandle(null)
            val name = "DocumentVault.Session." + UUID.randomUUID()
            var registered = false
            var hwnd: WinDef.HWND? = null
            try {
                val definition = WinUser.WNDCLASSEX().apply {
                    hInstance = instance; lpszClassName = name; lpfnWndProc = callback
                }
                check(user.RegisterClassEx(definition).toInt() != 0) { "Не удалось создать окно уведомлений Windows." }
                registered = true
                hwnd = user.CreateWindowEx(0, name, name, 0, 0, 0, 0, 0, null, null, instance, null)
                check(hwnd != null)
                check(Wtsapi32.INSTANCE.WTSRegisterSessionNotification(hwnd, Wtsapi32.NOTIFY_FOR_THIS_SESSION)) { "Уведомления блокировки Windows недоступны." }
                window = hwnd; ready.countDown()
                if (closed) user.PostMessage(hwnd, WinUser.WM_CLOSE, WinDef.WPARAM(0), WinDef.LPARAM(0))
                val message = WinUser.MSG()
                while (true) {
                    val code = user.GetMessage(message, null, 0, 0)
                    if (code <= 0) break
                    user.TranslateMessage(message); user.DispatchMessage(message)
                }
            } catch (error: Throwable) { failure = error; ready.countDown() }
            finally {
                window = null
                hwnd?.let { Wtsapi32.INSTANCE.WTSUnRegisterSessionNotification(it); if (user.IsWindow(it)) user.DestroyWindow(it) }
                if (registered) user.UnregisterClass(name, instance)
            }
        }, "vault-windows-session").apply { isDaemon = true }
        thread.start()
        check(ready.await(3, TimeUnit.SECONDS)) { close(); "Нет ответа службы сеансов Windows." }
        failure?.let { throw IllegalStateException("Автоблокировка Windows недоступна.", it) }
    }
    override fun close() {
        closed = true
        window?.let { User32.INSTANCE.PostMessage(it, WinUser.WM_CLOSE, WinDef.WPARAM(0), WinDef.LPARAM(0)) }
    }
}
