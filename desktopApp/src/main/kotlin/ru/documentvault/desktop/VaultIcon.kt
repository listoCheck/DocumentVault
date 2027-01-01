package ru.documentvault.desktop

/** Keep tray notifications usable without starting the JavaFX toolkit. */
internal object VaultIcon {
    val sizes = listOf(16, 20, 24, 32, 40, 48, 64, 96, 128, 256)
    fun resource(size: Int) = requireNotNull(javaClass.getResource("/icons/vault-$size.png"))
    fun awt(size: Int) = javax.imageio.ImageIO.read(resource(size))
}
