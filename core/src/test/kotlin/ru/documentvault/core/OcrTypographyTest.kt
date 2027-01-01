package ru.documentvault.core

import ru.documentvault.ocr.OcrLines.Box
import ru.documentvault.ocr.OcrTypography
import kotlin.test.*

class OcrTypographyTest {
    private val metrics = OcrTypography.Metrics { text, size -> OcrTypography.Bounds(0.0, -size*.7, text.length*size*.6, size*.7) }
    @Test fun `long edits fit their own line and never change the canvas or a neighbouring line`() {
        val normal = Box("NORMAL",10.0,60.0,110.0,80.0)
        val base = OcrTypography.arrange(listOf(normal),120,100,metrics)
        val result = OcrTypography.arrange(listOf(Box("LONG WORDS DO NOT PUSH THE NEXT LINE",10.0,10.0,60.0,30.0),normal),120,100,metrics)
        assertEquals(120,result.width)
        assertEquals(100,result.height)
        assertEquals(base.lines[0].fontSize,result.lines[1].fontSize)
        result.lines.forEach {
            val ink = metrics.measure(it.source.text,it.fontSize)
            assertTrue(ink.width <= it.right-it.left + 1e-6 && ink.height <= it.bottom-it.top + 1e-6)
        }
    }
    @Test fun `overlapping rows at the photo boundary share space without overlap`() {
        val result=OcrTypography.arrange(listOf(Box("upper",5.0,0.0,75.0,24.0),Box("lower",0.0,20.0,80.0,40.0)),80,40,metrics)
        assertEquals(2,result.lines.size)
        assertTrue(result.lines[0].bottom<=result.lines[1].top)
        assertEquals(40.0,result.lines.last().bottom)
    }
    @Test fun `slanted words follow their original line and stay within the photo`() {
        val words = (0..1).flatMap { row -> (0..6).map { col ->
            val x=10.0+col*24; val y=5+row*18+.125*x
            Box("w$col",x,y,x+20,y+12)
        } }
        val layout=OcrTypography.arrange(words,180,60,metrics)
        assertEquals(2,layout.lines.size)
        layout.lines.forEach {
            assertEquals(20.5,it.rise,.01)
            assertTrue(it.top-it.rise/2 >= 0 && it.bottom+it.rise/2 <= layout.height)
        }
    }
    @Test fun `large clipped noise does not obscure page edges or overwrite the stored words`() {
        val body=(1..12).map { Box("Regular line",10.0,80.0+it*20,120.0,90.0+it*20) }
        val layout=OcrTypography.arrange(listOf(Box("artifact",0.0,0.0,500.0,60.0))+body,500,360,metrics)
        assertEquals(13,layout.lines.size)
        assertTrue(layout.keepOriginal(layout.lines.first()))
        assertTrue(layout.lines.drop(1).none(layout::keepOriginal))
    }
    @Test fun `distant columns remain distinct and selections stay in canvas bounds`() {
        val result=OcrTypography.arrange(listOf(Box("LONG LEFT COLUMN",10.0,10.0,50.0,30.0),Box("RIGHT",180.0,10.0,195.0,30.0)),200,60,metrics)
        assertEquals(2,result.lines.size)
        assertTrue(result.lines[1].left > result.lines[0].right)
        assertTrue(result.lines.all { it.left>=0 && it.top>=0 && it.right<=result.width && it.bottom<=result.height })
    }
}
