package com.emubox.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 五轴榜单解析与指标文案单测。
 *
 * 口径是榜单可信度的一半：展示的数必须和榜头写的是同一回事。
 * 用例覆盖排名设计稿规则 2/3/4 的关键形态：多轴无综合分、口径可读、
 * 无数据不冒充「今天」、latest-lower-bound 要带 ≥。
 */
class RankingBoardsTest {

    private fun sampleJson(): String = """
        {
          "updated_at": "2026-12-10T00:00:00+00:00",
          "methodology": "family-aggregated / multi-axis / no-composite-score",
          "coverage": {"entries": 853, "families": 743, "with_downloads": 565, "downloads_visible_pct": 66.2},
          "boards": [
            {
              "key": "rising",
              "label": "涨得最快",
              "note": "近 14 天新增下载（家族合计）。",
              "status": "ok",
              "rows": [
                {
                  "family": "citra", "label": "Citra 系", "rep_id": "citra",
                  "repo_url": "https://github.com/citra-emu/citra",
                  "logo_url": "", "section": "console-emulation",
                  "platforms": ["3ds"], "method": "emulation",
                  "members": 3, "member_ids": ["citra", "a", "b"],
                  "downloads_sum": 1000000, "downloads_basis": "lifetime",
                  "stars_max": 4000, "days_since_release": 5,
                  "family_days_since_push": 1, "official": false, "status": "active",
                  "downloads_delta": 1910721, "growth_pct": 23.7
                }
              ]
            },
            {
              "key": "fresh",
              "label": "最新发版",
              "note": "距最后一次正式发版的天数。",
              "status": "accumulating",
              "status_text": "历史快照只有 1 天",
              "rows": []
            }
          ]
        }
    """.trimIndent()

    @Test
    fun `解析五轴与家族行字段`() {
        val data = parseRankingBoards(sampleJson())
        assertEquals(853, data.coverageEntries)
        assertEquals(743, data.coverageFamilies)
        assertEquals(66.2, data.downloadsVisiblePct, 0.01)
        assertEquals("family-aggregated / multi-axis / no-composite-score", data.methodology)
        assertEquals(2, data.boards.size)

        val rising = data.boards[0]
        assertEquals("ok", rising.status)
        assertTrue(rising.note.contains("14 天"))
        assertEquals(1, rising.rows.size)

        val row = rising.rows[0]
        assertEquals("Citra 系", row.label)
        assertEquals(3, row.members)
        assertEquals(1910721L, row.downloadsDelta)
        assertEquals(23.7, row.growthPct!!, 0.01)
        assertEquals(listOf("3ds"), row.platforms)
        assertEquals(5, row.daysSinceRelease)
        assertEquals(1, row.familyDaysSincePush)
    }

    @Test
    fun `攒数中的轴保留说明且行为空`() {
        val data = parseRankingBoards(sampleJson())
        val fresh = data.boards[1]
        assertEquals("accumulating", fresh.status)
        assertEquals("历史快照只有 1 天", fresh.statusText)
        assertTrue(fresh.rows.isEmpty())
    }

    @Test
    fun `默认选中第一根有数据的轴`() {
        val data = parseRankingBoards(sampleJson())
        assertEquals(0, data.defaultBoardIndex())
    }

    @Test
    fun `涨得最快显示增量与增幅`() {
        val row = RankingRow(downloadsDelta = 1910721L, growthPct = 23.7)
        val text = rankingMetricText("rising", row)
        assertTrue("got: $text", text.startsWith("+"))
        assertTrue("got: $text", text.contains("191.1万") || text.contains("1911721") || text.contains("1.9"))
        assertTrue("got: $text", text.contains("24%") || text.contains("23.7"))
    }

    @Test
    fun `总下载下限口径带大于等于`() {
        assertEquals("≥1.0万", rankingMetricText("downloads", RankingRow(downloadsSum = 1_000_000, downloadsBasis = "latest-lower-bound")))
        assertEquals("1.0万", rankingMetricText("downloads", RankingRow(downloadsSum = 1_000_000, downloadsBasis = "lifetime")))
    }

    @Test
    fun `无数据天数不冒充今天`() {
        assertEquals(R.string.time_today.toLong(), daysAgoRes(0)?.toLong())
        assertEquals(R.string.time_days_ago.toLong(), daysAgoRes(3)?.toLong())
        assertNull(daysAgoRes(null))
        assertEquals("—", rankingMetricText("fresh", RankingRow(daysSinceRelease = null)))
    }

    @Test
    fun `星标轴用家族内最高星`() {
        assertEquals("156.9k", rankingMetricText("stars", RankingRow(starsMax = 156915)))
    }
}
