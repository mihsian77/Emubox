package com.emubox.app

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 反馈中继配置解析、Ed25519 验签与请求体字段开关单测。 */
class FeedbackRelayTest {

    // 由 EmuBox 反馈配置签名私钥离线签出；只含公钥/签名样本，不含私钥。
    private val testMsg = "emubox-feedback-config-test-v1"
    private val testSig =
        "pEmYq1qcUyUhyvczU4DVNN0Qd4JN24BQ9IHzRwT7RryWfYaXtZKdtGeMCHQpIkYDIJjgpkTrfFLzGsSYYaGnAw=="

    @Test
    fun `反馈配置真实签名向量验签通过`() {
        assertTrue(FeedbackConfig.verifySignature(testMsg, testSig))
    }

    @Test
    fun `反馈配置篡改缺签名非法签名一律失败`() {
        assertFalse(FeedbackConfig.verifySignature(testMsg + " ", testSig))
        assertFalse(FeedbackConfig.verifySignature(testMsg, null))
        assertFalse(FeedbackConfig.verifySignature(testMsg, ""))
        assertFalse(FeedbackConfig.verifySignature(testMsg, "!!!bad!!!"))
        assertFalse(FeedbackConfig.verifySignature(null, testSig))
    }

    @Test
    fun `解析合法中继地址并补全接口路径`() {
        val cfg = FeedbackConfig.parse(
            """{"relay_urls":["https://relay.example.com","https://relay2.example.com/v1/feedback/"]}"""
        )
        assertNotNull(cfg)
        assertEquals(
            listOf("https://relay.example.com/v1/feedback", "https://relay2.example.com/v1/feedback"),
            cfg!!.relayUrls
        )
    }

    @Test
    fun `拒绝非https带账号查询串锚点及缺失字段`() {
        assertNull(FeedbackConfig.endpointFor("http://relay.example.com"))
        assertNull(FeedbackConfig.endpointFor("https://user:pw@relay.example.com"))
        assertNull(FeedbackConfig.endpointFor("https://relay.example.com/?a=1"))
        assertNull(FeedbackConfig.endpointFor("https://relay.example.com/#x"))
        assertNull(FeedbackConfig.endpointFor("not a url"))
        assertNull(FeedbackConfig.parse("""{"other":[]}"""))
        assertNull(FeedbackConfig.parse("""{"relay_urls":"https://a.example.com"}"""))
        assertNull(FeedbackConfig.parse(""))
    }

    @Test
    fun `地址去重并最多保留五个`() {
        val cfg = FeedbackConfig.parse(
            """{"relay_urls":["https://a.example.com","https://a.example.com/","https://b.example.com","https://c.example.com","https://d.example.com","https://e.example.com","https://f.example.com"]}"""
        )
        assertEquals(5, cfg!!.relayUrls.size)
        assertEquals("https://a.example.com/v1/feedback", cfg.relayUrls[0])
        assertEquals("https://e.example.com/v1/feedback", cfg.relayUrls[4])
    }

    @Test
    fun `请求体在开关关闭时不带设备字段与日志`() {
        val payload = FeedbackPayload(
            kind = "bug", title = " 标题 ", body = " 详情内容 ",
            entry = "some-entry", section = "分区",
            attachDevice = false, attachLogs = false,
            deviceModel = "Xiaomi 14", soc = "taro", androidRelease = "15", androidApi = 35,
            abis = "arm64-v8a", appVersion = "1.2.3", appVersionCode = 12,
            logs = "log line", requestId = "req-1"
        )
        val json = payload.toJson()
        assertEquals("bug", json.getString("kind"))
        assertEquals("标题", json.getString("title"))
        assertEquals("详情内容", json.getString("body"))
        assertEquals("req-1", json.getString("request_id"))
        assertFalse(json.has("attach_device"))
        assertFalse(json.has("device_model"))
        assertFalse(json.has("android_api"))
        assertFalse(json.has("attach_logs"))
        assertFalse(json.has("logs"))
    }

    @Test
    fun `请求体在开关打开时带结构化设备信息与日志`() {
        val payload = FeedbackPayload(
            kind = "data", title = "t", body = "body text",
            attachDevice = true, attachLogs = true,
            deviceModel = "Xiaomi 14", soc = "taro (houji)", androidRelease = "15", androidApi = 35,
            abis = "arm64-v8a", appVersion = "1.2.3", appVersionCode = 12,
            logs = "line1\nline2", requestId = "req-2"
        )
        val json = payload.toJson()
        assertTrue(json.getBoolean("attach_device"))
        assertEquals("Xiaomi 14", json.getString("device_model"))
        assertEquals("taro (houji)", json.getString("soc"))
        assertEquals(35, json.getInt("android_api"))
        assertEquals(12L, json.getLong("app_version_code"))
        assertTrue(json.getBoolean("attach_logs"))
        assertEquals("line1\nline2", json.getString("logs"))
    }

    @Test
    fun `请求体开关打开但日志为空时不发送日志字段`() {
        val json = FeedbackPayload(
            kind = "feature", title = "t", body = "body text",
            attachLogs = true, logs = "  ", requestId = "r"
        ).toJson()
        assertFalse(json.has("attach_logs"))
        assertFalse(json.has("logs"))
        assertTrue(json is JSONObject)
    }
}