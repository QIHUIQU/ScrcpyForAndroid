package io.github.miuzarte.scrcpyforandroid.services.display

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

    /** 七档界面缩放；标准 = 按目标分辨率适配后的基准密度；最高 3×、最低 0.5×。 */
    enum class Zoom(val scale: Float) {
        Z050(0.5f),
        Z070(0.7f),
        Z090(0.9f),
        Z100(1.0f),
        Z130(1.3f),
        Z200(2.0f),
        Z300(3.0f),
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
        val sizeManaged: Boolean = target != null,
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
     * 自动适配：采用控制端当前屏幕的实际像素尺寸（含方向），让远控端铺满画面。
     * 分辨率比例由控制端决定；缩放滑块只改密度，不改这里的宽高比。
     */
    fun autoTarget(controlledPhysical: Size, controllerBounds: Size): Size? {
        if (controlledPhysical.width <= 0 || controlledPhysical.height <= 0) return null
        if (controllerBounds.width <= 0 || controllerBounds.height <= 0) return null
        // 默认竖屏：无论控制端当前是否横握，自动适配都先以短边为宽、长边为高，
        // 这样首次连接不会因控制端/旧视频帧方向直接变成横屏。
        val short = minOf(controllerBounds.width, controllerBounds.height)
        val long = maxOf(controllerBounds.width, controllerBounds.height)
        return Size(short, long)
    }

    /**
     * 适配目标分辨率的基准密度：保持原逻辑短边（min(width,height)）不变。
     * 例如原机 2200×2480 / 520dpi 切到 768×1024 时，基准密度 = 520×768/2200 ≈ 182dpi，
     * 桌面图标/文字不会被放得过大；缩放滑块再以它为 1.0× 往上/往下调整。
     */
    fun standardDensity(
        baselineSize: SizeState,
        baselineDensity: DensityState,
        target: Size?,
    ): Int? {
        // 目标分辨率下的标准密度以物理屏为参照，避免被旧会话残留的 override 带偏。
        val base = (if (target == null) baselineDensity.effective else baselineDensity.physical ?: baselineDensity.effective)
            ?: return null
        val screen = (if (target == null) baselineSize.effective else baselineSize.physical ?: baselineSize.effective)
            ?: return base
        val targetSize = target ?: return base
        val baseShort = minOf(screen.width, screen.height)
        val targetShort = minOf(targetSize.width, targetSize.height)
        if (baseShort <= 0 || targetShort <= 0) return base
        return maxOf(1, (base.toDouble() * targetShort / baseShort).roundToInt())
    }

    /** 期望 `wm density` override；标准缩放且无分辨率变化时保留用户原有 override。 */
    fun desiredDensityOverride(
        baselineSize: SizeState,
        baselineDensity: DensityState,
        target: Size?,
        zoom: Zoom,
    ): Int? {
        val base = baselineDensity.effective ?: return null
        if (target == null && zoom == Zoom.Z100) return baselineDensity.override
        val standard = standardDensity(baselineSize, baselineDensity, target) ?: base
        if (zoom == Zoom.Z100) {
            return if (target != null && standard == base) baselineDensity.override else standard
        }
        return maxOf(1, (standard * zoom.scale).roundToInt())
    }

    /** 兼容仅缩放（无分辨率变化）的旧调用方。 */
    fun desiredDensityOverride(baseline: DensityState, zoom: Zoom): Int? =
        desiredDensityOverride(SizeState(null, null), baseline, null, zoom)

    private fun desiredDensity(owned: Owned): Int? =
        desiredDensityOverride(owned.baseline, owned.densityBaseline, owned.target, owned.zoom)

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
        return desiredDensity(owned) != baseline.override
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
        val baseDensity = densityBaseline.takeIf { it.effective != null } ?: DensityState(null, null)
        val densityNeed = baseDensity.effective != null &&
            desiredDensityOverride(current, baseDensity, target, zoom) != baseDensity.override
        if (!needSize && !densityNeed) return null
        return Owned(
            phase = Phase.ARMED,
            preset = preset,
            baseline = current,
            target = target,
            sizeManaged = needSize,
            zoom = zoom,
            densityBaseline = baseDensity,
        )
    }

    fun applyCommand(preset: Preset): String? = preset.size?.let { "wm size $it" }

    fun applyCommands(owned: Owned): List<String> {
        val commands = mutableListOf<String>()
        if (owned.sizeManaged) owned.target?.let { commands += "wm size $it" }
        val baseline = owned.densityBaseline
        if (baseline.effective != null) {
            val desired = desiredDensity(owned)
            if (desired != baseline.override) commands += densityCommand(desired)
        }
        return commands
    }

    /**
     * 初始视频包可能仍是 wm size 生效前的物理尺寸（scrcpy server 已启动），
     * 等显示尺寸变更后的新视频包即可；不要把它误判为目标不支持而降级 max_size。
     */
    fun isStaleBaselineFrame(owned: Owned, width: Int, height: Int): Boolean {
        if (owned.phase != Phase.APPLIED || !owned.sizeManaged) return false
        val target = owned.target ?: return false
        // 以“变更前的物理屏或基线”作参照：旧会话可能把基线一起覆盖成别的尺寸。
        val prior = listOfNotNull(owned.baseline.effective, owned.baseline.physical)
        if (prior.isEmpty()) return false
        val submitted = Size(width, height)
        val swap = Size(height, width)
        val matchesPrior = prior.any { it == submitted || it == swap }
        if (!matchesPrior) return false
        return target != submitted && target != swap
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
        val sizeOk = if (owned.sizeManaged) owned.target?.let { readBack.effective == it } ?: true else true
        val densityOk = if (densityManaged(owned)) {
            // 写到与物理值相等时 Android 会清掉 override，用 effective 比较二者等价。
            densityReadBack.effective == desiredDensity(owned)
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
        val sizeOk = if (owned.sizeManaged) owned.target != null && readBack.effective == owned.baseline.effective else true
        val densityOk = !densityManaged(owned) ||
            densityReadBack.effective == owned.densityBaseline.effective
        return if (sizeOk && densityOk) {
            if (suspend) owned.copy(phase = Phase.SUSPENDED) else Owned()
        } else {
            owned
        }
    }

    /** 锁屏恢复后的基线是否仍未被外部改动（外部 override 变更不覆盖、不重新应用）。 */
    fun baselineIntact(owned: Owned, readBack: SizeState, densityReadBack: DensityState): Boolean {
        val sizeOk = if (owned.sizeManaged) owned.target != null && readBack.effective == owned.baseline.effective else true
        val densityOk = !densityManaged(owned) ||
            densityReadBack.effective == owned.densityBaseline.effective
        return sizeOk && densityOk
    }

    /** 已接管期间有人改了 override：不能把外部设置当成自己的状态覆盖/恢复。 */
    fun externallyChanged(
        owned: Owned,
        readBack: SizeState,
        densityReadBack: DensityState,
    ): Boolean {
        if (owned.phase != Phase.APPLIED) return false
        val sizeChanged = owned.sizeManaged && owned.target != null && readBack.effective != owned.target
        val densityChanged = densityManaged(owned) &&
            densityReadBack.effective != desiredDensity(owned)
        return sizeChanged || densityChanged
    }
}
