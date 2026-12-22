# 当前回顾（CURRENT_STATE）— ScrcpyForAndroid × EasyControl E-Ink 移植

- 最后更新：2026-12-23 04:10 PST
- 当前阶段：**Round21 修正包 0.7.7-r21（versionCode 8）已装 Paper 7（2026-12-23 04:06:59，设备 MD5 `0651285a…`＝主机；`2e246d92…`，38,967,567 B）；代码分支 `feat/round20-filter-20261220` @ `72b781f`；26 套件 173 例全绿；独立包名 `io.github.qihui.scrcpyforandroid.round20`。**
- 本轮已真机验证：自动适配首连在 server 前应用（`wm size 768x1024` + `wm density 164` @0.9×、基准182dpi），视频首包 768×1024、无降级；默认竖屏；熄屏缩放短唤醒；停止投屏停靠栏按钮（点按后 `restore(session_stopped)`）；自定义 2480×2200 首包旧物理帧曾被降级（0.7.5 已加 physical stale 参照）；写回物理目标时 `override n/a` 的 verify 已改 effective（0.7.6）。**最后仍待用户目视复验：0.5×/1.0×/3.0× 在 Vivo launcher 上图标/文字的实际缩放**（0.9× 只比标准小 10%，不足以代表 0.5×）。
- 分支：`feat/round20-filter-20261220`；上一阶段 v16.2 稳定分支为 `feat/eink-port-20261013`（原包 `io.github.miuzarte.scrcpyforandroid` 仍在设备上未动）
- 主要阻碍：Vivo 折叠屏 launcher 在大逻辑宽度下会使用 96dp 级桌面图标（7 列大图标+桌面布局），可能让 0.5× 的缩小观感不如预期；若用户复验仍不跟随密度，下一步需在 `AdbDisplayResolutionController` 改变策略或确认其 launcher 是否响应（非显示错误）。P0 麦克风、锁屏恢复、B1 60s、Round20 滤镜/画面适配仍未最终真机验收。
- 交付实际根：/Users/qifam/Documents/scrcpy-port-artifacts/；最终候选 `findings-20261222-round21h/ScrcpyForAndroid-Round21h-arm64-debug.apk`（SHA256 `2e246d92…`）；中间包 round21b–g 勿分发
- 接手者先读：`flow/进展.md`（顶部第21轮修正版）→ `flow/踩坑记录.md`（顶部 Round20/21 相关）→ `flow/HANDOFF.md` 第 0 节 → 本文件 → `flow/VISION.md`
- 最容易继续的一项：让用户在已装 0.7.7-r21 上把「分辨率预设」设为自动适配（或 0.5×/1.0×/3.0× 缩放眼观对照），抓 `AdbDisplayResolution` logcat 与截图；Round20 构建与证据见 `findings-20261220-round20/`。

## 逐项回应愿景

> 下表为 2026-10-15 v16.2 阶段快照；Round20/Round21 候选（滤镜/画面适配/P0/B1/B3/P1/B4、自动分辨率/密度缩放/锁屏恢复/车机特殊地址）另有验证记录，见 `flow/进展.md` 顶部，真机项全部待验证。

| 愿景编号 | 目标 | 当前状态 | 事实或证据 | 尚存差距 | 下一步 |
|---|---|---|---|---|---|
| V01 | 平板稳定当控制端：画面不糊、触控不误触 | 部分实现（历史回归均已修，用户已自测关键项） | v11 双指拖动误触/旋转模糊两个回归真机闭环；本次代理复现操作中画面正常（帧率 10~22fps 波动） | e-ink 截图不可靠、FCS 按钮栏位置随场景变，操作前必须 dump | 回归 P1/P17/P18（用户可免 P18.1） |
| V02 | 支付/临时使用后自动黑屏可重复 | **修复已实现；面板信号路径真机通过，完整流程待验** | v14复现；初稿v15两轮；最终cb87b57f…设备12:57:15.449面板复位→12:57:18.633 fire→12:57:20.590 SF Off，power仍Awake，final-device-steps.log | 完整本人使用、快速窗、D>0、折叠态、调度故障注入待验 | 用户按 P22.1 自然复验 |
| V03 | 被控端锁屏时控制端自动唤醒（真安全锁不绕过） | 已实现（历史真机验证） | `ControlledLockWake` 日志链 + 判据 v3（真安全锁拒 dismiss） | 自动解锁「提交→解锁成功」按安全边界不代验 | 用户实测端到端解锁 |
| V04 | 常用动作真机可用 | 大部分已实现 | 旋转（P17 v10）、流转（P9/P10/P16）、虚拟键（P13）、IME（P16.4）、剪贴板/密码（P12/P16.3） | 各点历史未测项仍挂在对应 P 段 | 按各自 P 段复测 |
| V05 | 会话异常（崩溃/断连/被划掉）后能安全回到远控或明确降级，不误连、不惊扰 | **部分实现（v16.2：活跃会话崩溃→自动回全屏远控页真机通过；连续两次/无会话/划掉均实测）** | `:a11y` 看门狗 16 ms 触发 → `recovery attempt 1/3 source=watchdog` → `recovery launch dispatched` → `recovery launch arrived` → `recovery MainActivity arrival observed`（无降级通知）→ `session established` → `fullscreen route requested` → `fullscreen control page visible (sessionReady=true routeResumed=true windowFocused=true)`，前台=全屏页、被控端 display=3；真实划掉 → `task removed by user` + `gate declined` 不拉起；无会话崩溃无动作、`reconnecting` 计数 0 | 用户侧「停在设备列表」未在修复前独立复现（四级日志已补齐）；系统崩溃弹窗在 v16.2 上仍需一次点按（探针证明可自动关闭但未落地）；跨 OEM/`:a11y` 重武装时序未测 | 用户按 P23 自然复验 |
| V06 | 长期可接手、每次交付可回退可核实 | 已实现 | `flow/` 四份核心文档（进展/踩坑/VISION/CURRENT_STATE）+ `flow/round15-payment-blackout.md`；候选四件套 + rollback/ 逐字节留档 + final-verification.json | 每轮仍靠人（AI）主动维护 | 每轮收口跑 `project_team.py docs-check --root ~/Documents/scrcpy-port` |

## 最终复核权威入口

`flow/round19-final-review.md`：构建源b9dcad7，最终hash7d08d716；最终两次崩溃于CST18:19复验，全屏路由RESUMED+窗口焦点+会话为成功判据。B仅能力探针：人工广播后手势能关框，自动提前触发闭环未验，待用户决定。C结论仅限已查包，不推断用户混淆。最终补改为主会话自审，不是独立QA。

## 本次新增（第19轮）一句话

v16.2：崩溃恢复的判据从「MainActivity 到达」升为「会话建立且全屏远控页前台/可见」，并补齐四级可审计日志；同时真机定位并修掉两条缺陷——①到达信号又踩「SharedPreferences 不跨进程」（`:a11y` 写、主进程清 ⇒ 已到达仍误报 `not observed` 多发降级通知），改普通文件 `files/recovery_arrival`；②重建出来的 `:a11y` 进程里 `isEnabled` 误判无障碍未启用导致已授权恢复错误降级，改三级回退（本进程连接标志 → 管理器列表 → `Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES`，只读不代授权）。未新造导航（复用既有全屏入口）、未改 UnlockJump。真机：活跃崩溃→自动回全屏页、连续两次、无会话、真实划掉全部通过；未授权仅只读复核。任务 B 探针证明无障碍手势可在 <1 s 自动关闭系统崩溃弹窗，但**按授权边界未落地产品**（v16.2 上仍需一次点按）。完整证据在 `findings-20261015-round19/`。

## 本次新增（第16轮续）一句话

只读审计确认「同进程无障碍在崩溃后不会被系统重绑」（AOSP `mCrashedServices`），且粘性服务在崩溃对话框路径被 `allowRestart=false` 掐掉 ⇒ 主进程一死无任何触发源。修法：无障碍服务 + 新增看门狗放**独立进程 `:a11y`**，会话期间主进程绑定它，主进程死亡由 AMS 解绑/销毁触发的 `onUnbind`/`onDestroy` 在仍存活的 `:a11y` 里接手（真机 24 ms，旧链约 74 s），并走同一 `CrashRecovery` 判据与拉起入口；跨进程门槛/去重用普通文件（SharedPreferences 跨进程不可见，真机已实测导致「划掉后仍恢复」与「同次崩溃重复计数」，均已修）。只改崩溃恢复接线 + 设置引导 + manifest/XML/strings，PB-1（P22）与其它交互逐字节冻结。双 clean 各 22 套件 123 例全绿、五包一致，守卫/签名/server/装机回读通过；未授权崩溃、真实点通知、连续两次、真实划掉、无会话崩溃全部真机实测。完整证据在 /Users/qifam/Documents/scrcpy-port-artifacts/findings-20261014-round16/；旧 v16 原字节留同目录 initial-v16/。

## 本次新增（第15轮）一句话

最终源8053b79：同一PB-1状态机由真实SF物理面板复位，补齐首次OFF采样前快速点亮的永久卡死窗口（五秒命令宽限后仍需真实ON），采样与决策串行、未知显示保守。只改3源+2测试，双clean各22套件120例全绿、五包一致；签名/server/范围守卫通过。首稿独立QA，最终主会话补改与自审，不宣称第二次独立审查。完整证据在 /Users/qifam/Documents/scrcpy-port-artifacts/findings-20261014-round15/，交接与未测按P22。源码与交付报告推送锚点见final-verification.json。
