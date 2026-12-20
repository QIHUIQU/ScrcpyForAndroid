package io.github.miuzarte.scrcpyforandroid.services.display

import io.github.miuzarte.scrcpyforandroid.services.display.AdbDisplayResolution.Phase
import io.github.miuzarte.scrcpyforandroid.services.display.AdbDisplayResolution.Preset
import io.github.miuzarte.scrcpyforandroid.services.display.AdbDisplayResolution.Size
import io.github.miuzarte.scrcpyforandroid.services.display.AdbDisplayResolution.SizeState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AdbDisplayResolutionTest {
    private val wmSizePlain = "Physical size: 1080x2400\n"
    private val wmSizeOverride = "Physical size: 1080x2400\nOverride size: 720x1600\n"

    @Test
    fun parseWmSizeMatrix() {
        assertEquals(SizeState(Size(1080, 2400), null), AdbDisplayResolution.parseWmSize(wmSizePlain))
        assertEquals(
            SizeState(Size(1080, 2400), Size(720, 1600)),
            AdbDisplayResolution.parseWmSize(wmSizeOverride),
        )
        assertEquals(SizeState(null, null), AdbDisplayResolution.parseWmSize(""))
        assertEquals(SizeState(null, null), AdbDisplayResolution.parseWmSize(null))
        assertEquals(SizeState(null, null), AdbDisplayResolution.parseWmSize("error: no shell"))
        assertEquals(Size(720, 1600), AdbDisplayResolution.parseWmSize(wmSizeOverride).effective)
    }

    @Test
    fun parseWmDensityMatrix() {
        val state = AdbDisplayResolution.parseWmDensity(
            "Physical density: 420\nOverride density: 320\n",
        )
        assertEquals(420, state.physical)
        assertEquals(320, state.override)
        assertEquals(320, state.effective)

        val plain = AdbDisplayResolution.parseWmDensity("Physical density: 420\n")
        assertEquals(420, plain.physical)
        assertNull(plain.override)
        assertEquals(420, plain.effective)
        assertEquals(0, AdbDisplayResolution.parseWmDensity("junk").physical ?: 0)
    }

    @Test
    fun armGate() {
        val physicalOnly = SizeState(Size(1080, 2400), null)
        val target = Preset.P1280X800

        // 正常: 捕获基线
        val owned = AdbDisplayResolution.arm(physicalOnly, target)
        assertNotNull(owned)
        assertEquals(Phase.ARMED, owned!!.phase)
        assertEquals(physicalOnly, owned.baseline)

        // 原生无需切换
        assertNull(AdbDisplayResolution.arm(physicalOnly, Preset.NATIVE))
        // 读不到 physical 不接管
        assertNull(AdbDisplayResolution.arm(SizeState(null, null), target))
        // 已是目标(物理即目标)不接管
        assertNull(AdbDisplayResolution.arm(SizeState(Size(1280, 800), null), target))
        // 已是目标(override 即目标)不接管 — 比如上一次会话遗留
        assertNull(
            AdbDisplayResolution.arm(SizeState(Size(1080, 2400), Size(1280, 800)), target),
        )
    }

    @Test
    fun applyVerifyAndRollback() {
        val baseline = SizeState(Size(1080, 2400), null)
        val owned = AdbDisplayResolution.arm(baseline, Preset.P1600X1000)!!
        assertEquals("wm size 1600x1000", AdbDisplayResolution.applyCommand(Preset.P1600X1000))
        assertNull(AdbDisplayResolution.applyCommand(Preset.NATIVE))

        // 回读命中 ⇒ APPLIED
        val applied = AdbDisplayResolution.afterApply(
            owned,
            SizeState(Size(1080, 2400), Size(1600, 1000)),
        )
        assertTrue(AdbDisplayResolution.verify(owned, SizeState(Size(1080, 2400), Size(1600, 1000))))
        assertEquals(Phase.APPLIED, applied.phase)

        // 回读不符 ⇒ 仍 ARMED（调用方回滚），verify=false
        val failed = SizeState(Size(1080, 2400), Size(1600, 1000))
        assertFalse(AdbDisplayResolution.verify(owned, SizeState(Size(1080, 2400), Size(1600, 900))))
        assertEquals(Phase.ARMED, AdbDisplayResolution.afterApply(owned, SizeState(Size(1080, 2400), null)).phase)
        assertFalse(AdbDisplayResolution.verify(AdbDisplayResolution.Owned(), failed))
    }

    @Test
    fun alreadyEffectivePresetCanBeAdopted() {
        val physicalTarget = SizeState(Size(1280, 800), null)
        val adopted = AdbDisplayResolution.adoptEffective(physicalTarget, Preset.P1280X800)!!
        assertEquals(Phase.APPLIED, adopted.phase)
        assertEquals(Preset.P1280X800, adopted.preset)
        assertEquals(physicalTarget, adopted.baseline)

        assertNotNull(
            AdbDisplayResolution.adoptEffective(
                SizeState(Size(1080, 2400), Size(1920, 1200)),
                Preset.P1920X1200,
            ),
        )
        assertNull(AdbDisplayResolution.adoptEffective(physicalTarget, Preset.P1600X1000))
        assertNull(AdbDisplayResolution.adoptEffective(physicalTarget, Preset.NATIVE))
    }

    @Test
    fun restoreCommandHonorsBaseline() {
        val noOverride = AdbDisplayResolution.arm(SizeState(Size(1080, 2400), null), Preset.P1280X800)!!
        assertEquals("wm size reset", AdbDisplayResolution.restoreCommand(noOverride))

        // 用户原本有 override: 恢复写回原值, 不无条件 reset
        val hadOverride = AdbDisplayResolution.arm(
            SizeState(Size(1080, 2400), Size(720, 1600)),
            Preset.P1920X1200,
        )!!
        assertEquals("wm size 720x1600", AdbDisplayResolution.restoreCommand(hadOverride))

        // 恢复后读回基线 ⇒ 归还接管
        val released = AdbDisplayResolution.afterRestore(
            hadOverride,
            SizeState(Size(1080, 2400), Size(720, 1600)),
        )
        assertEquals(Phase.IDLE, released.phase)
        assertFalse(released.isOwned)
        // 恢复后仍不符 ⇒ 仍持有, 可重试
        val stillOwned = AdbDisplayResolution.afterRestore(
            hadOverride,
            SizeState(Size(1080, 2400), Size(1920, 1200)),
        )
        assertTrue(stillOwned.isOwned)
    }

    @Test
    fun fullLifecycle() {
        var owned = AdbDisplayResolution.arm(
            AdbDisplayResolution.parseWmSize(wmSizePlain),
            Preset.P1280X800,
        )!!
        val afterApply = AdbDisplayResolution.parseWmSize(
            "Physical size: 1080x2400\nOverride size: 1280x800\n",
        )
        owned = AdbDisplayResolution.afterApply(owned, afterApply)
        assertEquals(Phase.APPLIED, owned.phase)
        val afterRestore = AdbDisplayResolution.parseWmSize(wmSizePlain)
        owned = AdbDisplayResolution.afterRestore(owned, afterRestore)
        assertEquals(Phase.IDLE, owned.phase)
        assertFalse(owned.isOwned)
    }
}
