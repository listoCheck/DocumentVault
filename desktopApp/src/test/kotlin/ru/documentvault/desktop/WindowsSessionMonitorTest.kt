package ru.documentvault.desktop

import com.sun.jna.platform.win32.User32
import com.sun.jna.platform.win32.WinDef
import com.sun.jna.platform.win32.WinUser
import org.junit.jupiter.api.condition.EnabledOnOs
import org.junit.jupiter.api.condition.OS
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertTrue

@EnabledOnOs(OS.WINDOWS)
class WindowsSessionMonitorTest {
    @Test fun `native listener receives session lock without locking real Windows session`() {
        val locked = CountDownLatch(1)
        val monitor = WindowsSessionMonitor { locked.countDown() }
        try {
            monitor.start()
            val field = WindowsSessionMonitor::class.java.getDeclaredField("window").apply { isAccessible = true }
            val hwnd = field.get(monitor) as WinDef.HWND
            User32.INSTANCE.PostMessage(hwnd, 0x02B1, WinDef.WPARAM(7), WinDef.LPARAM(0))
            assertTrue(locked.await(3, TimeUnit.SECONDS))
        } finally { monitor.close() }
    }
}
