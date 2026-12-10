package com.emubox.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 正文链接解析单测：详情页把 [文字](网址) 渲染为可点链接，解析必须确定性。
 * 形态来源：refresh-news.py 抓取时把 <a href> 转成 Markdown 链接保留。
 */
class NewsBodySegmentsTest {

    @Test
    fun `纯文本切成单段`() {
        val segs = parseBodySegments("今天模拟器圈有一条大新闻。")
        assertEquals(1, segs.size)
        assertEquals(BodySegment.Text("今天模拟器圈有一条大新闻。"), segs[0])
    }

    @Test
    fun `链接被切出并保留标签与网址`() {
        val segs = parseBodySegments("详见 [官方公告](https://example.com/a) 了解更多。")
        assertEquals(3, segs.size)
        assertEquals(BodySegment.Text("详见 "), segs[0])
        assertEquals(BodySegment.Link("官方公告", "https://example.com/a"), segs[1])
        assertEquals(BodySegment.Text(" 了解更多。"), segs[2])
    }

    @Test
    fun `多个链接保持顺序`() {
        val segs = parseBodySegments("[甲](https://a.com) 和 [乙](https://b.com/x)")
        assertEquals(3, segs.size)
        assertEquals(BodySegment.Link("甲", "https://a.com"), segs[0])
        assertEquals(BodySegment.Text(" 和 "), segs[1])
        assertEquals(BodySegment.Link("乙", "https://b.com/x"), segs[2])
    }

    @Test
    fun `非 http 协议不识别为链接`() {
        // 相对路径/锚点不是可信跳转目标，按文本保留
        val segs = parseBodySegments("[首页](/index.html)")
        assertEquals(1, segs.size)
        assertTrue(segs[0] is BodySegment.Text)
    }

    @Test
    fun `图片标记剔除不留空括号`() {
        val segs = parseBodySegments("![截图](https://img.example.com/1.png)\n正文")
        val joined = segs.joinToString("") {
            (it as? BodySegment.Text)?.value ?: (it as? BodySegment.Link)?.label ?: ""
        }
        assertTrue(!joined.contains("!["))
        assertTrue(joined.contains("正文"))
    }

    @Test
    fun `空串返回空列表`() {
        assertTrue(parseBodySegments("").isEmpty())
        assertTrue(parseBodySegments("   ").isEmpty() || parseBodySegments("   ").all { it is BodySegment.Text })
    }
}
