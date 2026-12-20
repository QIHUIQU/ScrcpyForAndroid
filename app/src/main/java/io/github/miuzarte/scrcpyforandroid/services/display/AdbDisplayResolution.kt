package io.github.miuzarte.scrcpyforandroid.services.display

/**
 * 被控端整机分辨率切换（R17 P1）——纯逻辑，JVM-testable。
 *
 * 只做整机 `wm size`（与 scrcpy 虚拟显示/`maxSize` 编码尺寸无关）；`wm density` 只读诊断，不改写。
 * 状态机：arm（记录基线，见 [arm]）→ apply（发命令后回读，[verify]）→ APPLIED；
 * restore 走 [restoreCommand]：基线有 override 就写回它，否则 `wm size reset`（不覆盖用户自己的设置）。
 */
object AdbDisplayResolution {
    const val CMD_SIZE = "wm size"
    const val CMD_DENSITY = "wm density"
    const val CMD_SIZE_RESET = "wm size reset"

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
        NATIVE(null),
        P1280X800(Size(1280, 800)),
        P1600X1000(Size(1600, 1000)),
        P1920X1200(Size(1920, 1200)),
    }

    enum class Phase { IDLE, ARMED, APPLIED }

    /** 接管记录；baseline = arm 时的读数（含用户原有 override），恢复以它为基准。 */
    data class Owned(
        val phase: Phase = Phase.IDLE,
        val preset: Preset = Preset.NATIVE,
        val baseline: SizeState = SizeState(null, null),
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

    /** arm 门：读取失败 / 原生 / 已是目标 ⇒ null（不接管、不发命令）。 */
    fun arm(current: SizeState, preset: Preset): Owned? {
        val target = preset.size ?: return null
        if (current.physical == null) return null
        if (current.effective == target) return null
        return Owned(phase = Phase.ARMED, preset = preset, baseline = current)
    }

    fun applyCommand(preset: Preset): String? = preset.size?.let { "wm size $it" }

    /** 当前实际尺寸已是该预设：登记 APPLIED 所有权，下一次循环才能继续推进并可恢复。 */
    fun adoptEffective(current: SizeState, preset: Preset): Owned? {
        val target = preset.size ?: return null
        if (current.effective != target) return null
        return Owned(phase = Phase.APPLIED, preset = preset, baseline = current)
    }

    fun verify(owned: Owned, readBack: SizeState): Boolean =
        owned.isOwned && readBack.override == owned.preset.size

    fun afterApply(owned: Owned, readBack: SizeState): Owned =
        if (verify(owned, readBack)) owned.copy(phase = Phase.APPLIED) else owned

    /** 恢复命令：基线有 override 写回它，否则 reset。 */
    fun restoreCommand(owned: Owned): String =
        owned.baseline.override?.let { "wm size $it" } ?: CMD_SIZE_RESET

    /** 恢复后回读：override 回到基线 ⇒ 归还接管（IDLE）。 */
    fun afterRestore(owned: Owned, readBack: SizeState): Owned =
        if (readBack.override == owned.baseline.override) Owned() else owned
}
