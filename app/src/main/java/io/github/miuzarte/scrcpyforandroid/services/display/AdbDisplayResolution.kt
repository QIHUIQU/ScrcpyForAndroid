package io.github.miuzarte.scrcpyforandroid.services.display

import kotlin.math.max
import kotlin.math.roundToInt

/**
 * 被控端整机分辨率与界面缩放切换 —— 纯逻辑，JVM-testable。
 *
 * 只做整机 `wm size` / `wm density`（与 scrcpy 虚拟显示/`maxSize` 编码尺寸无关）。
 * 状态机：arm（记录基线，见 [arm]）→ apply（发命令后回读，[verify]）→ APPLIED；
 * 控制端锁屏/熄屏时恢复到基线并进入 SUSPENDED（保留记录，解锁可重新应用）；
 * restore 走 [restoreCommand]/[restoreDensityCommand]：基线有 override 就写回它，否则 reset。
 */
object AdbDisplayResolution {
    const val CMD_SIZE = "wm size"
    const val CMD_DENSITY = "wm density"
    const val CMD_SIZE_RESET = "wm size reset"
    const val CMD_DENSITY_RESET = "wm density reset"
    const val CUSTOM_MIN = 100
    const val CUSTOM_MAX = 8192

    data class Size(val width: Int, val height: Int) {
        override fun toString(): String = "${width}x$height"
    }

    /** `wm size` 读数；physical 解析失败为 null，override 未设置时为 null。 */
    data class SizeState(val physical: Size?, val override: Size?) {
        val effective: Size? get() = override ?: physical

        fun describe(): String = "physical=${physical ?: "n/a"},override=${override ?: "n/a"}"
    }

    data class DensityState(val physical: Int?, val override: Int?) {
        val effective: Int? get() = override ?: physical

        fun describe(): String = "physical=${physical ?: "n/a"},override=${override ?: "n/a"}"
    }

    enum class Preset(val size: Size?) {
        AUTO(null),
        NATIVE(null),
        P1280X800(Size(1280, 800)),
        P1600X1000(Size(1600, 1000)),
        P1920X1200(Size(1920, 1200)),
        CUSTOM(null),
    }

    /** 全屏快捷按钮保持原有四档循环（不把自动/自定义卷进去，也不丢自定义值）。 */
    val CYCLE_PRESETS = listOf(Preset.NATIVE, Preset.P1280X800, Preset.P1600X1000, Preset.P1920X1200)

    /** 七档缩放；multiplier 作用在用户原有有效密度上，1.0 = 恢复原有密度。 */
    enum class Zoom(val scale: Float) {
        Z070(0.7f),
        Z080(0.8f),
        Z090(0.9f),
        Z100(1.0f),
        Z110(1.1f),
        Z120(1.2f),
        Z130(1.3f),
        ;

        companion object {
            val DEFAULT = Z100

            fun fromScale(value: Float): Zoom =
                entries.minByOrNull { kotlin.math.abs(it.scale - value) } ?: DEFAULT
        }
    }

    enum class Phase { IDLE, ARMED, APPLIED, SUSPENDED }

    /** 接管记录；baseline = arm 时的读数（含用户原有 override），恢复以它为基准。 */
    data class Owned(
        val phase: Phase = Phase.IDLE,
        val preset: Preset = Preset.NATIVE,
        val baseline: SizeState = SizeState(null, null),
        val target: Size? = preset.size,
        val zoom: Zoom = Zoom.Z100,
        val densityBaseline: DensityState = DensityState(null, null),
    ) {
        val isOwned: Boolean get() = phase != Phase.IDLE
    }

    private val SIZE_RE = Regex("""(physical|override)\s+size:\s*(\d+)x(\d+)""", RegexOption.IGNORE_CASE)
    private val DENSITY_RE = Regex("""(physical|override)\s+density:\s*(\d+)""", RegexOption.IGNORE_CASE)

    fun parseWmSize(output: String?): SizeState {
        var physical: Size? = null
        var override: Size? = null
        output?.lineSequence()?.forEach { line ->
            val match = SIZE_RE.find(line) ?: return@forEach
            val size = Size(match.groupValues[2].toInt(), match.groupValues[3].toInt())
            if (match.groupValues[1].equals("physical", ignoreCase = true)) {
                if (physical == null) physical = size
            } else {
                if (override == null) override = size
            }
        }
        return SizeState(physical, override)
    }

    fun parseWmDensity(output: String?): DensityState {
        var physical: Int? = null
        var override: Int? = null
        output?.lineSequence()?.forEach { line ->
            val match = DENSITY_RE.find(line) ?: return@forEach
            val density = match.groupValues[2].toInt()
            if (match.groupValues[1].equals("physical", ignoreCase = true)) {
                if (physical == null) physical = density
            } else {
                if (override == null) override = density
            }
        }
        return DensityState(physical, override)
    }

    /** 自定义宽高：只接受 100..8192 的十进制整数；零/负数/非数值/空值一律 null。 */
    fun parseCustomSize(widthText: String?, heightText: String?): Size? {
        val width = widthText?.trim()?.toIntOrNull() ?: return null
        val height = heightText?.trim()?.toIntOrNull() ?: return null
        return Size(width, height).takeIf(::isValidCustomSize)
    }

    fun isValidCustomSize(size: Size): Boolean =
        size.width in CUSTOM_MIN..CUSTOM_MAX && size.height in CUSTOM_MIN..CUSTOM_MAX

    /**
     * 自动适配目标：保持被控端物理屏幕长宽比，缩放并旋转到与控制端屏幕一致的方向
     * （控制端横屏 ⇒ 目标横屏；控制端竖屏 ⇒ 目标竖屏），不拉伸变形。
     */
    fun autoTarget(controlledPhysical: Size, controllerBounds: Size): Size? {
        if (controlledPhysical.width <= 0 || controlledPhysical.height <= 0) return null
        if (controllerBounds.width <= 0 || controllerBounds.height <= 0) return null
        val phoneLong = max(controlledPhysical.width, controlledPhysical.height).toDouble()
        val phoneShort = kotlin.math.min(controlledPhysical.width, controlledPhysical.height).toDouble()
        val boundsLong = max(controllerBounds.width, controllerBounds.height).toDouble()
        val boundsShort = kotlin.math.min(controllerBounds.width, controllerBounds.height).toDouble()
        val ratio = phoneLong / phoneShort
        val targetLong: Int
        val targetShort: Int
        if (boundsLong / boundsShort >= ratio) {
            targetShort = boundsShort.roundToInt().coerceAtLeast(1)
            targetLong = (boundsShort * ratio).roundToInt().coerceAtLeast(1)
        } else {
            targetLong = boundsLong.roundToInt().coerceAtLeast(1)
            targetShort = (boundsLong / ratio).roundToInt().coerceAtLeast(1)
        }
        return if (controllerBounds.width >= controllerBounds.height) {
            Size(targetLong, targetShort)
        } else {
            Size(targetShort, targetLong)
        }
    }

    /** 期望的 `wm density` override；zoom=1.0 时返回基线原有 override（null 表示 reset）。 */
    fun desiredDensityOverride(baseline: DensityState, zoom: Zoom): Int? {
        val base = baseline.effective ?: return null
        if (zoom == Zoom.Z100) return baseline.override
        return max(1, (base * zoom.scale).roundToInt())
    }

    fun densityCommand(override: Int?): String =
        override?.let { "wm density $it" } ?: CMD_DENSITY_RESET

    /** 只有密度目标不同于基线 override 时才需要命令。 */
    fun applyDensityCommand(baseline: DensityState, zoom: Zoom): String? {
        if (baseline.effective == null) return null
        val desired = desiredDensityOverride(baseline, zoom) ?: return null
        if (desired == baseline.override) return null
        return densityCommand(desired)
    }

    fun densityManaged(owned: Owned): Boolean {
        val baseline = owned.densityBaseline
        if (baseline.effective == null) return false
        return desiredDensityOverride(baseline, owned.zoom) != baseline.override
    }

    /** arm 门：读取失败 / 原生 / 已是目标 / 无任何改动 ⇒ null（不接管、不发命令）。 */
    fun arm(current: SizeState, preset: Preset): Owned? =
        arm(current, preset, preset.size, Zoom.Z100, DensityState(null, null))

    fun arm(
        current: SizeState,
        preset: Preset,
        target: Size?,
        zoom: Zoom,
        densityBaseline: DensityState,
    ): Owned? {
        if (current.physical == null) return null
        val needSize = target != null && current.effective != target
        val effectiveTarget = if (needSize) target else null
        val baseDensity = densityBaseline.takeIf { it.effective != null } ?: DensityState(null, null)
        val densityNeed = baseDensity.effective != null &&
            desiredDensityOverride(baseDensity, zoom) != baseDensity.override
        if (effectiveTarget == null && !densityNeed) return null
        return Owned(
            phase = Phase.ARMED,
            preset = preset,
            baseline = current,
            target = effectiveTarget,
            zoom = zoom,
            densityBaseline = baseDensity,
        )
    }

    fun applyCommand(preset: Preset): String? = preset.size?.let { "wm size $it" }

    fun applyCommands(owned: Owned): List<String> {
        val commands = mutableListOf<String>()
        owned.target?.let { commands += "wm size $it" }
        val baseline = owned.densityBaseline
        if (baseline.effective != null) {
            val desired = desiredDensityOverride(baseline, owned.zoom)
            if (desired != baseline.override) commands += densityCommand(desired)
        }
        return commands
    }

    /** 当前实际尺寸已是该预设：登记 APPLIED 所有权，下一次循环才能继续推进并可恢复。 */
    fun adoptEffective(current: SizeState, preset: Preset): Owned? {
        val target = preset.size ?: return null
        if (current.effective != target) return null
        return Owned(phase = Phase.APPLIED, preset = preset, baseline = current)
    }

    fun verify(
        owned: Owned,
        readBack: SizeState,
        densityReadBack: DensityState = owned.densityBaseline,
    ): Boolean {
        if (!owned.isOwned) return false
        val sizeOk = owned.target?.let { readBack.override == it } ?: true
        val densityOk = if (densityManaged(owned)) {
            densityReadBack.override == desiredDensityOverride(owned.densityBaseline, owned.zoom)
        } else {
            true
        }
        return sizeOk && densityOk
    }

    fun afterApply(
        owned: Owned,
        readBack: SizeState,
        densityReadBack: DensityState = owned.densityBaseline,
    ): Owned =
        if (verify(owned, readBack, densityReadBack)) owned.copy(phase = Phase.APPLIED) else owned

    /** 恢复命令：基线有 override 写回它，否则 reset。 */
    fun restoreCommand(owned: Owned): String =
        owned.baseline.override?.let { "wm size $it" } ?: CMD_SIZE_RESET

    fun restoreDensityCommand(owned: Owned): String =
        densityCommand(owned.densityBaseline.override)

    /** 恢复后回读：受管项都回到基线 ⇒ 归还接管（IDLE）或保留为 SUSPENDED（锁屏恢复）。 */
    fun afterRestore(
        owned: Owned,
        readBack: SizeState,
        densityReadBack: DensityState = owned.densityBaseline,
        suspend: Boolean = false,
    ): Owned {
        val sizeOk = owned.target == null || readBack.override == owned.baseline.override
        val densityOk = !densityManaged(owned) ||
            densityReadBack.override == owned.densityBaseline.override
        return if (sizeOk && densityOk) {
            if (suspend) owned.copy(phase = Phase.SUSPENDED) else Owned()
        } else {
            owned
        }
    }

    /** 锁屏恢复后的基线是否仍未被外部改动（外部 override 变更不覆盖、不重新应用）。 */
    fun baselineIntact(owned: Owned, readBack: SizeState, densityReadBack: DensityState): Boolean {
        val sizeOk = owned.target == null || readBack.override == owned.baseline.override
        val densityOk = !densityManaged(owned) ||
            densityReadBack.override == owned.densityBaseline.override
        return sizeOk && densityOk
    }

    /** 已接管期间有人改了 override：不能把外部设置当成自己的状态覆盖/恢复。 */
    fun externallyChanged(
        owned: Owned,
        readBack: SizeState,
        densityReadBack: DensityState,
    ): Boolean {
        if (owned.phase != Phase.APPLIED) return false
        val sizeChanged = owned.target != null && readBack.override != owned.target
        val densityChanged = densityManaged(owned) &&
            densityReadBack.override != desiredDensityOverride(owned.densityBaseline, owned.zoom)
        return sizeChanged || densityChanged
    }
}
