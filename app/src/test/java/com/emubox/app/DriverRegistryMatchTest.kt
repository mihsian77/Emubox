package com.emubox.app

import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 驱动匹配器对新版 Mali / Xclipse 条目的回归。
 * 新增注册表条目如果没有对应的型号归一化和架构映射，即使数据在库里也会被匹配器过滤掉。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DriverRegistryMatchTest {

    private fun entry(
        id: String,
        vendor: String,
        arch: List<String>,
        models: List<String>,
        driverType: String,
        frontend: String? = null
    ) = DriverRegistryEntry(
        id = id,
        name = id,
        owner = "owner",
        repo = "repo",
        apiUrl = "https://api.github.com/repos/owner/repo/releases",
        gpuVendor = vendor,
        gpuArch = arch,
        gpuModels = models,
        driverType = driverType,
        frontend = frontend,
        targetEmulator = "generic",
        packageFormat = "zip",
        maturity = "experimental",
        stars = 1,
        description = "",
        notes = "",
        companion = emptyList(),
        filters = emptyMap()
    )

    private fun device(vendor: GpuVendor, model: String, renderer: String, series: String = "unknown") =
        DeviceInfo(
            androidVersion = "15 (SDK 35)",
            ram = "12 GB",
            gpuRenderer = renderer,
            adrenoSeries = series,
            gpuModel = model,
            gpuVendor = vendor
        )

    @Test
    fun `Mali-G1-Ultra 命中 DanishSalute 与 VegaVK`() {
        val entries = listOf(
            entry("danishsalute-g1-ultra", "mali", listOf("valhall-v10"), listOf("G1-Ultra"), "panvk", "CSF"),
            entry("vega-vk", "mali", listOf("valhall-v10"), listOf("G1-Ultra"), "panvk", "CSF")
        )
        val matched = DriverRegistryRepository.match(
            device(GpuVendor.MALI, "G1-Ultra", "Mali-G1-Ultra MC12"),
            entries
        )
        assertTrue(matched.any { it.entry.id == "danishsalute-g1-ultra" && it.score >= 100 })
        assertTrue(matched.any { it.entry.id == "vega-vk" && it.score >= 100 })
    }

    @Test
    fun `Mali-G2-Ultra-NX 命中 G2 预览驱动`() {
        val entries = listOf(
            entry("freefrank-mali-g2", "mali", listOf("valhall-v10"), listOf("G2-Ultra-NX"), "panvk", "CSF")
        )
        val matched = DriverRegistryRepository.match(
            device(GpuVendor.MALI, "G2-Ultra-NX", "Mali-G2-Ultra-NX"),
            entries
        )
        assertTrue(matched.any { it.entry.id == "freefrank-mali-g2" && it.score >= 100 })
    }

    @Test
    fun `HonoVK 同时覆盖 Bifrost 与 Valhall`() {
        val entries = listOf(
            entry(
                "honovk", "mali",
                listOf("bifrost", "valhall-v9", "valhall-v10"),
                listOf("G52", "G57", "G610"), "panvk"
            )
        )
        val g57 = DriverRegistryRepository.match(
            device(GpuVendor.MALI, "57", "Mali-G57 MC2"),
            entries
        )
        val g52 = DriverRegistryRepository.match(
            device(GpuVendor.MALI, "52", "Mali-G52"),
            entries
        )
        assertTrue(g57.any { it.entry.id == "honovk" })
        assertTrue(g52.any { it.entry.id == "honovk" })
    }

    @Test
    fun `Xclipse 940 命中 RadvQuasar`() {
        val entries = listOf(
            entry("radv-quasar", "xclipse", listOf("rdna"), listOf("530", "540", "550", "920", "940", "950", "960"), "radv")
        )
        val matched = DriverRegistryRepository.match(
            device(GpuVendor.XCLIPSE, "940", "Xclipse 940"),
            entries
        )
        assertTrue(matched.any { it.entry.id == "radv-quasar" && it.score >= 100 })
    }
}
