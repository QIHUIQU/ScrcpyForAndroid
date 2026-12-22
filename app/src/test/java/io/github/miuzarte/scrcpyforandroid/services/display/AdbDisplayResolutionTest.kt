package io.github.miuzarte.scrcpyforandroid.services.display

import io.github.miuzarte.scrcpyforandroid.services.display.AdbDisplayResolution.DensityState
import io.github.miuzarte.scrcpyforandroid.services.display.AdbDisplayResolution.Phase
import io.github.miuzarte.scrcpyforandroid.services.display.AdbDisplayResolution.Preset
import io.github.miuzarte.scrcpyforandroid.services.display.AdbDisplayResolution.Size
import io.github.miuzarte.scrcpyforandroid.services.display.AdbDisplayResolution.SizeState
import io.github.miuzarte.scrcpyforandroid.services.display.AdbDisplayResolution.Zoom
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

    @Test
    fun customSizeBoundaries() {
        assertEquals(Size(100, 100), AdbDisplayResolution.parseCustomSize("100", "100"))
        assertEquals(Size(8192, 8192), AdbDisplayResolution.parseCustomSize("8192", "8192"))
        assertEquals(Size(1280, 720), AdbDisplayResolution.parseCustomSize(" 1280 ", "720"))
        assertNull(AdbDisplayResolution.parseCustomSize("99", "800"))
        assertNull(AdbDisplayResolution.parseCustomSize("800", "8193"))
        assertNull(AdbDisplayResolution.parseCustomSize("0", "800"))
        assertNull(AdbDisplayResolution.parseCustomSize("abc", "800"))
        assertNull(AdbDisplayResolution.parseCustomSize("", "800"))
        assertNull(AdbDisplayResolution.parseCustomSize("800", null))
        assertNull(AdbDisplayResolution.parseCustomSize("-800", "600"))
    }

    @Test
    fun autoTargetUsesControllerScreenSize() {
        // 自动适配 = 控制端像素尺寸，但默认竖屏（短边为宽），不随控制端当前横竖方向自动变横屏
        assertEquals(Size(768, 1024), AdbDisplayResolution.autoTarget(Size(1080, 2400), Size(768, 1024)))
        assertEquals(Size(768, 1024), AdbDisplayResolution.autoTarget(Size(1080, 2400), Size(1024, 768)))
        assertEquals(Size(1600, 2560), AdbDisplayResolution.autoTarget(Size(1080, 2400), Size(2560, 1600)))
        assertEquals(Size(1600, 2560), AdbDisplayResolution.autoTarget(Size(2400, 1080), Size(1600, 2560)))
        assertNull(AdbDisplayResolution.autoTarget(Size(0, 2400), Size(1600, 1000)))
        assertNull(AdbDisplayResolution.autoTarget(Size(1080, 2400), Size(0, 0)))
    }

    @Test
    fun sevenZoomLevelsDriveDensityMultipliers() {
        assertEquals(
            listOf(0.5f, 0.7f, 0.9f, 1.0f, 1.3f, 2.0f, 3.0f),
            Zoom.entries.map { it.scale },
        )
        val baseline = DensityState(420, null)
        assertEquals(listOf(210, 294, 378, null, 546, 840, 1260), Zoom.entries.map {
            AdbDisplayResolution.desiredDensityOverride(baseline, it)
        })
        // Multipliers are relative to the user's effective baseline density and preserve its override
        val overridden = DensityState(420, 320)
        assertEquals(160, AdbDisplayResolution.desiredDensityOverride(overridden, Zoom.Z050))
        assertEquals(224, AdbDisplayResolution.desiredDensityOverride(overridden, Zoom.Z070))
        assertEquals(320, AdbDisplayResolution.desiredDensityOverride(overridden, Zoom.Z100))
        assertEquals(416, AdbDisplayResolution.desiredDensityOverride(overridden, Zoom.Z130))

        // Standard restores the original density: no override -> reset/no command, existing override -> keep it
        assertNull(AdbDisplayResolution.desiredDensityOverride(DensityState(420, null), Zoom.Z100))
        assertNull(AdbDisplayResolution.applyDensityCommand(DensityState(420, null), Zoom.Z100))
        assertNull(AdbDisplayResolution.applyDensityCommand(DensityState(420, 320), Zoom.Z100))
        assertEquals("wm density 546", AdbDisplayResolution.applyDensityCommand(baseline, Zoom.Z130))
        assertEquals("wm density reset", AdbDisplayResolution.densityCommand(null))
        assertEquals("wm density 320", AdbDisplayResolution.densityCommand(320))
    }

    @Test
    fun standardDensityFitsTargetResolutionAndZoomReachesThreeX() {
        val baselineSize = SizeState(Size(2200, 2480), null)
        val baselineDensity = DensityState(520, null)
        val portrait = Size(768, 1024)
        val landscape = Size(1024, 768)

        // 目标短边 768 / 原短边 2200 => 520 * 768 / 2200 = 181.5 -> 182
        assertEquals(182, AdbDisplayResolution.standardDensity(baselineSize, baselineDensity, portrait))
        assertEquals(182, AdbDisplayResolution.standardDensity(baselineSize, baselineDensity, landscape))
        assertEquals(520, AdbDisplayResolution.standardDensity(baselineSize, baselineDensity, null))
        assertEquals(182, AdbDisplayResolution.desiredDensityOverride(baselineSize, baselineDensity, portrait, Zoom.Z100))
        assertEquals(237, AdbDisplayResolution.desiredDensityOverride(baselineSize, baselineDensity, portrait, Zoom.Z130))
        assertEquals(546, AdbDisplayResolution.desiredDensityOverride(baselineSize, baselineDensity, portrait, Zoom.Z300))
        assertEquals(91, AdbDisplayResolution.desiredDensityOverride(baselineSize, baselineDensity, portrait, Zoom.Z050))

        // An existing target-size override (e.g. leftover from a killed session) must not become the
        // density baseline; physical size/density still determine the fit-aware standard.
        val pollutedSize = SizeState(Size(2200, 2480), Size(768, 1024))
        val pollutedDensity = DensityState(520, 676)
        assertEquals(182, AdbDisplayResolution.standardDensity(pollutedSize, pollutedDensity, portrait))
        assertEquals(91, AdbDisplayResolution.desiredDensityOverride(
            pollutedSize, pollutedDensity, portrait, Zoom.Z050,
        ))

        val alreadySized = AdbDisplayResolution.arm(
            pollutedSize,
            Preset.AUTO,
            target = portrait,
            zoom = Zoom.Z050,
            densityBaseline = pollutedDensity,
        )!!
        assertFalse(alreadySized.sizeManaged)
        assertEquals(portrait, alreadySized.target)
        assertEquals(listOf("wm density 91"), AdbDisplayResolution.applyCommands(alreadySized))
    }

    @Test
    fun clearingOverrideToPhysicalStillVerifies() {
        val baselineSize = AdbDisplayResolution.SizeState(Size(2200, 2480), Size(1600, 1000))
        val baselineDensity = AdbDisplayResolution.DensityState(520, 440)
        val owned = AdbDisplayResolution.arm(
            baselineSize,
            Preset.CUSTOM,
            target = Size(2200, 2480),
            zoom = Zoom.Z100,
            densityBaseline = baselineDensity,
        )!!
        assertEquals(
            listOf("wm size 2200x2480", "wm density 520"),
            AdbDisplayResolution.applyCommands(owned),
        )
        // 写到与物理值相同，系统会清空 override：回读 effective 仍等于目标。
        assertTrue(
            AdbDisplayResolution.verify(
                owned,
                AdbDisplayResolution.SizeState(Size(2200, 2480), null),
                AdbDisplayResolution.DensityState(520, null),
            ),
        )
    }

    @Test
    fun staleBaselineFrameIsIgnoredOnlyWhileSizeChangeIsApplied() {
        val baseline = SizeState(Size(2200, 2480), null)
        val applied = AdbDisplayResolution.arm(
            baseline,
            Preset.AUTO,
            target = Size(768, 1024),
            zoom = Zoom.Z100,
            densityBaseline = DensityState(520, null),
        )!!.copy(phase = Phase.APPLIED)
        assertTrue(AdbDisplayResolution.isStaleBaselineFrame(applied, 2480, 2200))
        assertTrue(AdbDisplayResolution.isStaleBaselineFrame(applied, 2200, 2480))
        assertFalse(AdbDisplayResolution.isStaleBaselineFrame(applied, 768, 1024))
        assertFalse(AdbDisplayResolution.isStaleBaselineFrame(applied.copy(phase = Phase.ARMED), 2480, 2200))
        assertFalse(AdbDisplayResolution.isStaleBaselineFrame(applied.copy(target = null), 2480, 2200))

        // 基线被旧会话覆盖成别的尺寸时，变前物理屏仍是陈旧帧参照。
        val overriddenBaseline = applied.copy(
            baseline = AdbDisplayResolution.SizeState(Size(1600, 1000), Size(2200, 2480)),
        )
        assertTrue(AdbDisplayResolution.isStaleBaselineFrame(overriddenBaseline, 2200, 2480))
        assertTrue(AdbDisplayResolution.isStaleBaselineFrame(overriddenBaseline, 1600, 1000))
        assertFalse(AdbDisplayResolution.isStaleBaselineFrame(overriddenBaseline, 768, 1024))
    }

    @Test
    fun combinedArmPersistsSizeDensityBaselineAndRestoresOriginalOverrides() {
        val size = SizeState(Size(1080, 2400), Size(720, 1600))
        val density = DensityState(420, 320)
        val owned = AdbDisplayResolution.arm(
            size,
            Preset.P1600X1000,
            target = Size(1600, 1000),
            zoom = Zoom.Z130,
            densityBaseline = density,
        )!!
        assertEquals(Phase.ARMED, owned.phase)
        assertEquals(Size(1600, 1000), owned.target)
        assertEquals(density, owned.densityBaseline)
        assertEquals(
            listOf("wm size 1600x1000", "wm density 506"),
            AdbDisplayResolution.applyCommands(owned),
        )
        // Baseline original overrides are written back, not reset
        assertEquals("wm size 720x1600", AdbDisplayResolution.restoreCommand(owned))
        assertEquals("wm density 320", AdbDisplayResolution.restoreDensityCommand(owned))

        // A zoom-only change still takes ownership even when the size is native
        val zoomOnly = AdbDisplayResolution.arm(
            SizeState(Size(1080, 2400), null),
            Preset.NATIVE,
            target = null,
            zoom = Zoom.Z130,
            densityBaseline = DensityState(420, null),
        )!!
        assertNull(zoomOnly.target)
        assertEquals(listOf("wm density 546"), AdbDisplayResolution.applyCommands(zoomOnly))
        assertEquals("wm density reset", AdbDisplayResolution.restoreDensityCommand(zoomOnly))
    }

    @Test
    fun verifyRequiresBothSizeAndDensityReadBacks() {
        val owned = AdbDisplayResolution.arm(
            SizeState(Size(1080, 2400), null),
            Preset.P1600X1000,
            target = Size(1600, 1000),
            zoom = Zoom.Z090,
            densityBaseline = DensityState(420, null),
        )!!
        val appliedSize = SizeState(Size(1080, 2400), Size(1600, 1000))
        val appliedDensity = DensityState(420, 350)
        assertTrue(AdbDisplayResolution.verify(owned, appliedSize, appliedDensity))
        assertFalse(AdbDisplayResolution.verify(owned, appliedSize, DensityState(420, null)))
        assertFalse(AdbDisplayResolution.verify(owned, SizeState(Size(1080, 2400), Size(1600, 900)), appliedDensity))
        assertEquals(Phase.APPLIED, AdbDisplayResolution.afterApply(owned, appliedSize, appliedDensity).phase)
        assertEquals(Phase.ARMED, AdbDisplayResolution.afterApply(owned, appliedSize, DensityState(420, null)).phase)
    }

    @Test
    fun lockSuspendsOwnershipAndUnlockReappliesStoredSelection() {
        val baselineSize = SizeState(Size(1080, 2400), null)
        val baselineDensity = DensityState(420, null)
        val owned = AdbDisplayResolution.arm(
            baselineSize,
            Preset.P1920X1200,
            target = Size(1920, 1200),
            zoom = Zoom.Z090,
            densityBaseline = baselineDensity,
        )!!.copy(phase = Phase.APPLIED)
        val appliedSize = SizeState(Size(1080, 2400), Size(1920, 1200))
        val appliedDensity = DensityState(420, 420)

        // Lock restores the baseline but keeps the record so unlock can reapply it
        val suspended = AdbDisplayResolution.afterRestore(
            owned,
            baselineSize,
            baselineDensity,
            suspend = true,
        )
        assertEquals(Phase.SUSPENDED, suspended.phase)
        assertTrue(suspended.isOwned)
        assertTrue(AdbDisplayResolution.baselineIntact(suspended, baselineSize, baselineDensity))

        // Unlock re-applies the stored target, not whatever the current settings happen to be
        val rearmed = suspended.copy(phase = Phase.ARMED)
        assertTrue(AdbDisplayResolution.verify(rearmed, appliedSize, appliedDensity))
        assertEquals(Phase.APPLIED, AdbDisplayResolution.afterApply(rearmed, appliedSize, appliedDensity).phase)
        assertEquals(listOf("wm size 1920x1200", "wm density 420"), AdbDisplayResolution.applyCommands(rearmed))

        // Session stop from SUSPENDED finally releases the record (baseline already restored)
        assertEquals(Phase.IDLE, AdbDisplayResolution.afterRestore(suspended, baselineSize, baselineDensity).phase)
    }

    @Test
    fun externalOverrideChangesAreDetectedAndNeverTreatedAsOurs() {
        val owned = AdbDisplayResolution.arm(
            SizeState(Size(1080, 2400), null),
            Preset.P1600X1000,
            target = Size(1600, 1000),
            zoom = Zoom.Z130,
            densityBaseline = DensityState(420, null),
        )!!.copy(phase = Phase.APPLIED)
        val targetSize = SizeState(Size(1080, 2400), Size(1600, 1000))
        val targetDensity = DensityState(420, 506)
        assertFalse(AdbDisplayResolution.externallyChanged(owned, targetSize, targetDensity))

        val externalSize = SizeState(Size(1080, 2400), Size(800, 600))
        assertTrue(AdbDisplayResolution.externallyChanged(owned, externalSize, targetDensity))
        val externalDensity = DensityState(420, 500)
        assertTrue(AdbDisplayResolution.externallyChanged(owned, targetSize, externalDensity))
        // Same override as baseline means an external restore already happened
        assertTrue(AdbDisplayResolution.externallyChanged(owned, SizeState(Size(1080, 2400), null), targetDensity))

        // Before any write (ARMED) mismatches are our own partial writes, not external edits
        assertFalse(AdbDisplayResolution.externallyChanged(owned.copy(phase = Phase.ARMED), externalSize, externalDensity))
    }
}
