package com.emubox.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * MirrorHub 节点清单安全门单测：Ed25519 验签 + 域名后缀白名单。
 * 测试向量用真实签名密钥离线生成（只含签名样本，不含私钥）。
 */
class AcceleratorSecurityTest {

    // "emubox-signature-test-v1" 由 MirrorHub 数据签名私钥签出
    private val testMsgB64 = "ZW11Ym94LXNpZ25hdHVyZS10ZXN0LXYx"
    private val testSigB64 =
        "hhsE8YI8SYXBm+UK/d+T+fsSNKWW/WUkXQDrdAOnPme+s/D0/4JM7bxGnwrJ2VEiRKzsrnUmu9tRv9EwCoVqBg=="

    @Test
    fun `真实签名向量验签通过`() {
        val data = java.util.Base64.getDecoder().decode(testMsgB64)
        assertTrue(Accelerator.verifyNodesSignature(data, testSigB64))
    }

    @Test
    fun `篡改内容后验签失败`() {
        val data = java.util.Base64.getDecoder().decode(testMsgB64) + byteArrayOf(0x20)
        assertFalse(Accelerator.verifyNodesSignature(data, testSigB64))
    }

    @Test
    fun `错误签名验签失败`() {
        val data = java.util.Base64.getDecoder().decode(testMsgB64)
        val badSig = java.util.Base64.getEncoder().encodeToString(ByteArray(64) { 1 })
        assertFalse(Accelerator.verifyNodesSignature(data, badSig))
    }

    @Test
    fun `非法 base64 签名按失败处理`() {
        val data = java.util.Base64.getDecoder().decode(testMsgB64)
        assertFalse(Accelerator.verifyNodesSignature(data, "!!!not-base64!!!"))
    }

    @Test
    fun `白名单注册域放行`() {
        assertTrue(Accelerator.isDomainSuffixAllowed("gh-proxy.org"))
        assertTrue(Accelerator.isDomainSuffixAllowed("cdn.gh-proxy.com"))
        assertTrue(Accelerator.isDomainSuffixAllowed("github.mlmle.cn"))
        assertTrue(Accelerator.isDomainSuffixAllowed("1ms.xx.kg"))
    }

    @Test
    fun `陌生注册域拒绝`() {
        assertFalse(Accelerator.isDomainSuffixAllowed("evil.com"))
        assertFalse(Accelerator.isDomainSuffixAllowed("github.evil-steal.net"))
        assertFalse(Accelerator.isDomainSuffixAllowed("gh-proxy.org.evil.com"))
    }

    @Test
    fun `IP 与内网后缀拒绝`() {
        assertFalse(Accelerator.isDomainSuffixAllowed("192.168.1.1"))
        assertFalse(Accelerator.isDomainSuffixAllowed("127.0.0.1"))
        assertFalse(Accelerator.isDomainSuffixAllowed("node.local"))
        assertFalse(Accelerator.isDomainSuffixAllowed("mirror.internal"))
        assertFalse(Accelerator.isDomainSuffixAllowed("gh-proxy.org.localhost"))
        assertFalse(Accelerator.isDomainSuffixAllowed(""))
    }

    @Test
    fun `注册域归一与 MirrorHub domain_utils 同口径`() {
        assertTrue(Accelerator.apexOf("cdn.gh-proxy.org") == "gh-proxy.org")
        assertTrue(Accelerator.apexOf("1ms.xx.kg") == "xx.kg")
        assertTrue(Accelerator.apexOf("a.b.com.cn") == "b.com.cn")
    }
}
