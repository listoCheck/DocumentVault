package ru.documentvault.desktop

import javafx.scene.Group
import javafx.scene.Node
import javafx.scene.layout.StackPane
import javafx.scene.paint.Color
import javafx.scene.shape.SVGPath
import javafx.scene.shape.StrokeLineCap
import javafx.scene.shape.StrokeLineJoin

/** Resolution-independent artwork shared by the access screen, navigation and empty states. */
internal object VaultArtwork {
    private fun shape(path: String, color: String) = SVGPath().apply {
        content = path
        fill = Color.web(color)
    }

    fun brand() = StackPane(
        shape("M0 10 Q0 0 10 0 H28 Q38 0 38 10 V28 Q38 38 28 38 H10 Q0 38 0 28Z", "#146854"),
        shape("M10 7 H22 L28 13 V31 H10 Z", "#f5fff9"),
        shape("M22 7 V13 H28 Z M14 17 H24 V19 H14 Z M14 22 H21 V24 H14 Z", "#69baa1").apply { translateX = 2.0; translateY = -3.5 },
        shape("M0 5 A5 5 0 1 0 10 5 A5 5 0 1 0 0 5", "#ffca72").apply { translateX = 8.0; translateY = 9.0 }
    )

    fun icon(kind: String): Node = SVGPath().apply {
        content = when (kind) {
            "lock" -> "M3 8 H17 V19 H3 Z M6 8 V5 A4 4 0 0 1 14 5 V8 M10 12 V15"
            "sync" -> "M18 8 A8 8 0 0 0 3 6 M3 1 V6 H8 M2 12 A8 8 0 0 0 17 14 M17 19 V14 H12"
            "search" -> "M15 8 A7 7 0 1 1 1 8 A7 7 0 1 1 15 8 M13 13 L19 19"
            "date" -> "M2 4 H18 V18 H2 Z M6 1 V6 M14 1 V6 M2 9 H18 M6 13 H9"
            "sun" -> "M15 10 A5 5 0 1 1 5 10 A5 5 0 1 1 15 10 M10 0 V2 M10 18 V20 M0 10 H2 M18 10 H20 M3 3 L5 5 M15 15 L17 17 M3 17 L5 15 M15 5 L17 3"
            "moon" -> "M16 14 A9 9 0 1 1 7 1 A10 10 0 0 0 16 14 Z"
            "files" -> "M4 1 H13 L18 6 V19 H4 Z M13 1 V6 H18 M8 11 H14 M8 15 H12"
            "folder" -> "M1 4 H8 L10 6 H19 V17 H1 Z"
            "bell" -> "M2 15 H18 L16 12 V8 A6 6 0 0 0 4 8 V12 Z M8 18 Q10 20 12 18"
            "exit" -> "M9 2 H2 V18 H9 M8 10 H19 M15 6 L19 10 L15 14"
            "key" -> "M10 8 A5 5 0 1 1 8 6 L15 0 H19 V4 H16 V7 H13 L10 10 Z"
            "more" -> "M2 10 h.1 M10 10 h.1 M18 10 h.1"
            else -> error("Unknown icon $kind")
        }
        strokeLineJoin = StrokeLineJoin.ROUND
        strokeLineCap = StrokeLineCap.ROUND
        strokeWidth = if (kind == "more") 3.4 else 1.7
        styleClass.add("glyph")
    }

    fun folder() = Group(
        shape("M5 113 A143 94 0 1 0 291 113 A143 94 0 1 0 5 113", "#216756"),
        shape("M35 71 Q35 58 49 58 H111 L129 75 H240 Q255 75 255 90 V187 H35 Z", "#68c4a4"),
        shape("M63 30 L191 7 L216 149 L88 172 Z", "#b4ddc9"),
        shape("M94 20 H203 L233 50 V156 H94 Z", "#f8f9ed"),
        shape("M203 20 V50 H233 Z M111 72 H206 V77 H111 Z M111 88 H183 V93 H111 Z", "#bedbd1"),
        shape("M111 43 H171 V51 H111 Z", "#23735f"),
        shape("M22 112 Q20 100 35 100 H260 Q273 100 270 113 L254 185 Q252 198 238 198 H52 Q39 198 37 185 Z", "#91e3bf"),
        shape("M51 118 H96 Q101 118 101 123 Q101 128 96 128 H51 Q46 128 46 123 Q46 118 51 118", "#35856e"),
        shape("M213 132 L253 146 V171 Q253 198 213 215 Q173 198 173 171 V146 Z", "#f8c975"),
        shape("M192 169 L205 182 L232 154 L238 160 L205 194 L186 175 Z", "#154c40"),
        shape("M31 14 L35 26 L46 30 L35 34 L31 46 L27 34 L16 30 L27 26 Z M272 47 L275 56 L284 59 L275 62 L272 71 L269 62 L260 59 L269 56 Z", "#f8d693")
    )
}
