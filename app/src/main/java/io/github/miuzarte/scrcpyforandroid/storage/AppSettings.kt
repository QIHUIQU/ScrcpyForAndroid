package io.github.miuzarte.scrcpyforandroid.storage

import io.github.miuzarte.scrcpyforandroid.scrcpy.DisplayFilterMode
import io.github.miuzarte.scrcpyforandroid.scrcpy.DisplayFilterSettings
import io.github.miuzarte.scrcpyforandroid.scrcpy.TransferOptions
import io.github.miuzarte.scrcpyforandroid.scrcpy.VideoScaleSettings
import io.github.miuzarte.scrcpyforandroid.services.blackout.PaymentBlackoutConfig
import android.content.Context
import android.os.Parcelable
import androidx.annotation.StringRes
import androidx.datastore.preferences.core.*
import io.github.miuzarte.scrcpyforandroid.R
import io.github.miuzarte.scrcpyforandroid.scrcpy.GamepadHid
import io.github.miuzarte.scrcpyforandroid.scrcpy.Scrcpy
import kotlinx.coroutines.flow.StateFlow
import kotlinx.parcelize.Parcelize
import top.yukonga.miuix.kmp.theme.ColorSchemeMode

class AppSettings(context: Context): Settings(context, "AppSettings") {
    object BlurMode {
        const val NONE = 0
        const val GAUSSIAN = 1
        const val PROGRESSIVE = 2
    }

    object ThemeModes {
        data class Option(
            @field:StringRes val labelResId: Int,
            val mode: ColorSchemeMode,
        )

        val baseOptions = listOf(
            Option(R.string.theme_follow_system, ColorSchemeMode.System),
            Option(R.string.theme_light, ColorSchemeMode.Light),
            Option(R.string.theme_dark, ColorSchemeMode.Dark),
        )
    }

    enum class FullscreenVirtualButtonDock(
        val rawValue: String,
        val isFixed: Boolean,
        @field:StringRes val directionLabelResId: Int,
    ) {
        FOLLOW_TOP("FOLLOW_TOP", false, R.string.dock_top),
        FOLLOW_BOTTOM("FOLLOW_BOTTOM", false, R.string.dock_bottom),
        FOLLOW_LEFT("FOLLOW_LEFT", false, R.string.dock_left),
        FOLLOW_RIGHT("FOLLOW_RIGHT", false, R.string.dock_right),
        FIXED_TOP("FIXED_TOP", true, R.string.dock_top),
        FIXED_BOTTOM("FIXED_BOTTOM", true, R.string.dock_bottom),
        FIXED_LEFT("FIXED_LEFT", true, R.string.dock_left),
        FIXED_RIGHT("FIXED_RIGHT", true, R.string.dock_right);

        fun toStoredValue(): String = rawValue

        val modeIndex: Int
            get() = if (!isFixed) 0 else 1

        val directionIndex: Int
            get() = when (this) {
                FOLLOW_TOP, FIXED_TOP -> 0
                FOLLOW_BOTTOM, FIXED_BOTTOM -> 1
                FOLLOW_LEFT, FIXED_LEFT -> 2
                FOLLOW_RIGHT, FIXED_RIGHT -> 3
            }

        companion object {
            val modeItemsResIds = listOf(
                R.string.dock_follow,
                R.string.dock_fixed,
            )
            val directionItemsResIds = listOf(
                R.string.dock_top,
                R.string.dock_bottom,
                R.string.dock_left,
                R.string.dock_right,
            )

            fun fromBundle(bundle: Bundle) =
                entries.firstOrNull { it.rawValue == bundle.fullscreenVirtualButtonDock }
                    ?: FOLLOW_BOTTOM

            fun fromStoredValue(value: String) =
                entries.firstOrNull { it.rawValue == value }
                    ?: FOLLOW_BOTTOM

            fun fromModeAndDirection(modeIndex: Int, directionIndex: Int) =
                when (directionIndex) {
                    0 -> if (modeIndex == 0) FOLLOW_TOP else FIXED_TOP
                    1 -> if (modeIndex == 0) FOLLOW_BOTTOM else FIXED_BOTTOM
                    2 -> if (modeIndex == 0) FOLLOW_LEFT else FIXED_LEFT
                    3 -> if (modeIndex == 0) FOLLOW_RIGHT else FIXED_RIGHT
                    else -> if (modeIndex == 0) FOLLOW_BOTTOM else FIXED_BOTTOM
                }
        }
    }

    companion object {
        // Theme
        val THEME_BASE_INDEX = Pair(
            intPreferencesKey("theme_base_index"),
            0,
        )
        val MONET = Pair(
            booleanPreferencesKey("monet"),
            false,
        )
        val MONET_SEED_INDEX = Pair(
            intPreferencesKey("monet_seed_index"),
            0,
        )
        val MONET_PALETTE_STYLE = Pair(
            intPreferencesKey("monet_palette_style"),
            0,
        )
        val MONET_COLOR_SPEC = Pair(
            intPreferencesKey("monet_color_spec"),
            0,
        )
        val SQUIRCLE = Pair(
            booleanPreferencesKey("squircle"),
            true,
        )
        val BLUR_MODE = Pair(
            intPreferencesKey("blur_mode"),
            BlurMode.NONE,
        )
        val NAV_TRANSITION_STYLE = Pair(
            intPreferencesKey("nav_transition_style"),
            0,
        )
        val SWIPE_BACK = Pair(
            booleanPreferencesKey("swipe_back"),
            true,
        )
        val FLOATING_BOTTOM_BAR = Pair(
            booleanPreferencesKey("floating_bottom_bar"),
            false,
        )
        val FLOATING_BOTTOM_BAR_BLUR = Pair(
            booleanPreferencesKey("floating_bottom_bar_blur"),
            false,
        )

        // Scrcpy
        val LOW_LATENCY = Pair(
            booleanPreferencesKey("low_latency"),
            false,
        )
        // P0: 平板麦克风注入被控端（独立 helper 进程，默认关闭，需显式开启 + 录音权限）
        val MIC_INJECTION_ENABLED = Pair(
            booleanPreferencesKey("mic_injection_enabled"),
            false,
        )
        val DOWNSIZE_ON_DECODE_ERROR = Pair(
            booleanPreferencesKey("downsize_on_decode_error"),
            true,
        )
        val DISPLAY_FILTER_ENABLED = Pair(
            booleanPreferencesKey("display_filter_enabled"),
            DisplayFilterSettings.DEFAULT.enabled,
        )
        val DISPLAY_FILTER_MODE = Pair(
            stringPreferencesKey("display_filter_mode"),
            DisplayFilterSettings.DEFAULT.mode.name,
        )
        val DISPLAY_FILTER_CONTRAST = Pair(
            intPreferencesKey("display_filter_contrast"),
            DisplayFilterSettings.DEFAULT.contrast,
        )
        val DISPLAY_FILTER_THRESHOLD = Pair(
            intPreferencesKey("display_filter_threshold"),
            DisplayFilterSettings.DEFAULT.threshold,
        )
        val DISPLAY_FILTER_INVERT = Pair(
            booleanPreferencesKey("display_filter_invert"),
            DisplayFilterSettings.DEFAULT.invert,
        )
        val VIDEO_SCALE = Pair(
            floatPreferencesKey("video_scale"),
            VideoScaleSettings.DEFAULT_SCALE,
        )
        val AUTO_JUMP_ON_UNLOCK = Pair(
            booleanPreferencesKey("auto_jump_on_unlock"),
            true,
        )
        val PAY_BLACKOUT_DELAY_SEC = Pair(
            intPreferencesKey("pay_blackout_delay_sec"),
            PaymentBlackoutConfig.DELAY_DEFAULT_SEC,
        )
        val PAY_BLACKOUT_FALLBACK_ENABLED = Pair(
            booleanPreferencesKey("pay_blackout_fallback_enabled"),
            PaymentBlackoutConfig.FALLBACK_ENABLED_DEFAULT,
        )
        val PAY_BLACKOUT_FALLBACK_SEC = Pair(
            intPreferencesKey("pay_blackout_fallback_sec"),
            PaymentBlackoutConfig.FALLBACK_THRESHOLD_DEFAULT_SEC,
        )
        val PROCESS_KEEP_ALIVE_ENABLED = Pair(
            booleanPreferencesKey("process_keep_alive_enabled"),
            true,
        )
        val CONTROLLED_LOCK_WAKE_ENABLED = Pair(
            booleanPreferencesKey("controlled_lock_wake_enabled"),
            true,
        )
        val CONTROLLED_LOCK_AUTO_PASSWORD_ENABLED = Pair(
            booleanPreferencesKey("controlled_lock_auto_password_enabled"),
            // 用户口径: 建议默认开、可关。生效前提 = 密码库存在“名称与设备序列号完全相同、
            // 创建时未启用认证”的唯一条目 (等同一次显式登记), 否则一律降级为手动输入提示。
            true,
        )
        val VIDEO_SCALE_LOCKED = Pair(booleanPreferencesKey("video_scale_locked"), false)
        val CRASH_RECOVERY_ENABLED = Pair(
            booleanPreferencesKey("crash_recovery_enabled"),
            true,
        )
        val FULLSCREEN_DEBUG_INFO = Pair(
            booleanPreferencesKey("fullscreen_debug_info"),
            false,
        )
        val HIDE_SIMPLE_CONFIG_ITEMS = Pair(
            booleanPreferencesKey("hide_simple_config_items"),
            false,
        )
        val PREVIEW_CARD_ON_TOP = Pair(
            booleanPreferencesKey("preview_card_on_top"),
            false,
        )
        val DEVICE_PREVIEW_CARD_HEIGHT_DP = Pair(
            intPreferencesKey("device_preview_card_height_dp"),
            1080 / 3,
        )
        val REALTIME_CLIPBOARD_SYNC_TO_DEVICE = Pair(
            booleanPreferencesKey("realtime_clipboard_sync_to_device"),
            true,
        )
        val AUTO_DISPLAY_RESOLUTION = Pair(
            booleanPreferencesKey("auto_display_resolution"),
            true,
        )
        val AUTO_DISPLAY_RESOLUTION_PRESET = Pair(
            stringPreferencesKey("auto_display_resolution_preset"),
            "AUTO",
        )
        val AUTO_DISPLAY_RESOLUTION_CUSTOM_WIDTH = Pair(
            intPreferencesKey("auto_display_resolution_custom_width"),
            1600,
        )
        val AUTO_DISPLAY_RESOLUTION_CUSTOM_HEIGHT = Pair(
            intPreferencesKey("auto_display_resolution_custom_height"),
            1000,
        )
        val AUTO_DISPLAY_RESOLUTION_ZOOM = Pair(
            floatPreferencesKey("auto_display_resolution_zoom"),
            1.0f,
        )

        // Fullscreen
        val FULLSCREEN_CONTROL_IGNORE_SYSTEM_ROTATION_LOCK = Pair(
            booleanPreferencesKey("fullscreen_control_ignore_system_rotation_lock"),
            true,
        )
        val FULLSCREEN_CONTROL_BACK_TO_DEVICE = Pair(
            booleanPreferencesKey("fullscreen_control_back_to_device"),
            false,
        )
        val STRETCH_FILL = Pair(
            booleanPreferencesKey("stretch_fill"),
            true,
        )
        val VIEWPORT_MODE = Pair(
            stringPreferencesKey("viewport_mode"),
            "expand",
        )
        val SHOW_FULLSCREEN_VIRTUAL_BUTTONS = Pair(
            booleanPreferencesKey("show_fullscreen_virtual_buttons"),
            true,
        )
        val FULLSCREEN_VIRTUAL_BUTTON_HEIGHT_DP = Pair(
            intPreferencesKey("fullscreen_virtual_button_height_dp"),
            16,
        )
        val FULLSCREEN_VIRTUAL_BUTTON_DOCK = Pair(
            stringPreferencesKey("fullscreen_virtual_button_dock"),
            FullscreenVirtualButtonDock.FIXED_BOTTOM.toStoredValue(),
        )
        val SHOW_FULLSCREEN_FLOATING_BUTTON = Pair(
            booleanPreferencesKey("show_fullscreen_floating_button"),
            true,
        )
        val FULLSCREEN_FLOATING_BUTTON_SIZE_DP = Pair(
            intPreferencesKey("fullscreen_floating_button_size_dp"),
            48,
        )
        val FULLSCREEN_FLOATING_BUTTON_BACKGROUND_ALPHA_PERCENT = Pair(
            intPreferencesKey("fullscreen_floating_button_background_alpha_percent"),
            25,
        )
        val FULLSCREEN_FLOATING_BUTTON_RING_ALPHA_PERCENT = Pair(
            intPreferencesKey("fullscreen_floating_button_ring_alpha_percent"),
            100,
        )
        val FULLSCREEN_COMPATIBILITY_MODE = Pair(
            booleanPreferencesKey("fullscreen_compatibility_mode"),
            false,
        )

        val FULLSCREEN_FLOATING_BUTTON_X_FRACTION = Pair(
            floatPreferencesKey("fullscreen_floating_button_x_fraction"),
            0.84f,
        )
        val FULLSCREEN_FLOATING_BUTTON_Y_FRACTION = Pair(
            floatPreferencesKey("fullscreen_floating_button_y_fraction"),
            0.72f,
        )
        val PREVIEW_VIRTUAL_BUTTON_SHOW_TEXT = Pair(
            booleanPreferencesKey("preview_virtual_button_show_text"),
            false,
        )
        val VIRTUAL_BUTTONS_LAYOUT = Pair(
            stringPreferencesKey("virtual_buttons_layout"),
            "more:1" +

                    ",app_switch:1,home:0,back:1" +

                    ",password_input:0" +
                    ",all_apps:0" +
                    ",recent_tasks:0" +
                    ",toggle_ime:0" +
                    ",paste_local_clipboard:0" +

                    ",menu:0,notification:0" +
                    ",volume_up:0,volume_down:0,volume_mute:0" +
                    ",power:0,screenshot:0" +

                    "",
        )
        val DEVICE_TWO_PANE_CONFIG_ON_RIGHT = Pair(
            booleanPreferencesKey("device_two_pane_config_on_right"),
            false,
        )

        // Scrcpy Server
        val CUSTOM_SERVER_URI = Pair(
            stringPreferencesKey("custom_server_uri"),
            "",
        )
        val CUSTOM_SERVER_VERSION = Pair(
            stringPreferencesKey("custom_server_version"),
            "",
        )
        val SERVER_REMOTE_PATH = Pair(
            stringPreferencesKey("server_remote_path"),
            Scrcpy.DEFAULT_REMOTE_PATH,
        )

        // ADB
        val ADB_KEY_NAME = Pair(
            stringPreferencesKey("adb_key_name"),
            "scrcpy",
        )
        val ADB_PAIRING_AUTO_DISCOVER_ON_DIALOG_OPEN = Pair(
            booleanPreferencesKey("adb_pairing_auto_discover_on_dialog_open"),
            true,
        )
        val ADB_AUTO_RECONNECT_PAIRED_DEVICE = Pair(
            booleanPreferencesKey("adb_auto_reconnect_paired_device"),
            true,
        )
        val ADB_MDNS_LAN_DISCOVERY = Pair(
            // 没必要加开关, 保持启用
            booleanPreferencesKey("adb_mdns_lan_discovery"),
            true,
        )
        val ADB_AUTO_LOAD_APP_LIST_ON_CONNECT = Pair(
            booleanPreferencesKey("adb_auto_load_app_list_on_connect"),
            false,
        )
        val ADB_FLOW_CONTROL_WINDOW = Pair(
            intPreferencesKey("adb_flow_control_window"),
            0,
        )

        // Terminal
        val TERMINAL_FONT_SIZE_SP = Pair(
            floatPreferencesKey("terminal_font_size_sp"),
            12f,
        )
        val TERMINAL_FONT_DISPLAY_NAME = Pair(
            stringPreferencesKey("terminal_font_display_name"),
            "",
        )

        val PASSWORD_REQUIRE_AUTH = Pair(
            booleanPreferencesKey("password_require_auth"),
            true,
        )

        // 应用流转虚拟显示尺寸（全屏「虚拟屏幕分辨率」面板可改；进入流转时生效）
        val TRANSFER_VD_SIZE = Pair(
            stringPreferencesKey("transfer_vd_size"),
            TransferOptions.DEFAULT_VD_SIZE,
        )

        val FILE_MANAGER_SORT_BY = Pair(
            stringPreferencesKey("file_manager_sort_by"),
            "NAME",
        )
        val FILE_MANAGER_SORT_DESCENDING = Pair(
            booleanPreferencesKey("file_manager_sort_descending"),
            false,
        )
        val LAST_UPDATE_CHECK_AT = Pair(
            longPreferencesKey("last_update_check_at"),
            0L,
        )
        val CLEAR_LOGS_ON_EXIT = Pair(
            booleanPreferencesKey("clear_logs_on_exit"),
            true,
        )
        val HIDE_DEVICE_LOGS = Pair(
            booleanPreferencesKey("hide_device_logs"),
            false,
        )
        val GAMEPAD_DEVICE_NAME = Pair(
            stringPreferencesKey("gamepad_device_name"),
            GamepadHid.NAME,
        )
    }

    @Parcelize
    data class Bundle(
        // Theme
        val themeBaseIndex: Int,
        val monet: Boolean,
        val monetSeedIndex: Int,
        val monetPaletteStyle: Int,
        val monetColorSpec: Int,
        val squircle: Boolean,
        val blur: Int,
        val navTransitionStyle: Int,
        val swipeBack: Boolean,
        val floatingBottomBar: Boolean,
        val floatingBottomBarBlur: Boolean,

        // Scrcpy
        val lowLatency: Boolean,
        val micInjectionEnabled: Boolean,
        val downsizeOnDecodeError: Boolean,
        val filterEnabled: Boolean,
        val filterMode: String,
        val filterContrast: Int,
        val filterThreshold: Int,
        val filterInvert: Boolean,
        val videoScale: Float,
        val videoScaleLocked: Boolean,
        val transferVdSize: String,
        val autoJumpOnUnlock: Boolean,
        val payBlackoutDelaySec: Int,
        val payBlackoutFallbackEnabled: Boolean,
        val payBlackoutFallbackSec: Int,
        val processKeepAliveEnabled: Boolean,
        val controlledLockWakeEnabled: Boolean,
        val controlledLockAutoPasswordEnabled: Boolean,
        val crashRecoveryEnabled: Boolean,
        val fullscreenDebugInfo: Boolean,
        val hideSimpleConfigItems: Boolean,
        val previewCardOnTop: Boolean,
        val devicePreviewCardHeightDp: Int,
        val realtimeClipboardSyncToDevice: Boolean,
        val autoDisplayResolution: Boolean,
        val autoDisplayResolutionPreset: String,
        val autoDisplayResolutionCustomWidth: Int,
        val autoDisplayResolutionCustomHeight: Int,
        val autoDisplayResolutionZoom: Float,

        // Fullscreen
        val fullscreenControlIgnoreSystemRotationLock: Boolean,
        val fullscreenControlBackToDevice: Boolean,
        val stretchFill: Boolean,
        val viewportMode: String,
        val showFullscreenVirtualButtons: Boolean,
        val fullscreenVirtualButtonHeightDp: Int,
        val fullscreenVirtualButtonDock: String,
        val showFullscreenFloatingButton: Boolean,
        val fullscreenFloatingButtonSizeDp: Int,
        val fullscreenFloatingButtonBackgroundAlphaPercent: Int,
        val fullscreenFloatingButtonRingAlphaPercent: Int,
        val fullscreenCompatibilityMode: Boolean,

        val fullscreenFloatingButtonXFraction: Float,
        val fullscreenFloatingButtonYFraction: Float,
        val previewVirtualButtonShowText: Boolean,
        val virtualButtonsLayout: String,
        val deviceTwoPaneConfigOnRight: Boolean,

        // Scrcpy Server
        val customServerUri: String,
        val customServerVersion: String,
        val serverRemotePath: String,

        // ADB
        val adbKeyName: String,
        val adbPairingAutoDiscoverOnDialogOpen: Boolean,
        val adbAutoReconnectPairedDevice: Boolean,
        val adbMdnsLanDiscovery: Boolean,
        val adbAutoLoadAppListOnConnect: Boolean,
        val adbFlowControlWindow: Int,

        // Terminal
        val terminalFontSizeSp: Float,
        val terminalFontDisplayName: String,

        val passwordRequireAuth: Boolean,

        val fileManagerSortBy: String,
        val fileManagerSortDescending: Boolean,
        val lastUpdateCheckAt: Long,
        val clearLogsOnExit: Boolean,
        val hideDeviceLogs: Boolean,
        val gamepadDeviceName: String,
    ): Parcelable {
        /** Display filter persisted across the individual preference keys. */
        val displayFilter: DisplayFilterSettings
            get() = DisplayFilterSettings(
                enabled = filterEnabled,
                mode = DisplayFilterMode.fromStored(filterMode),
                contrast = filterContrast,
                threshold = filterThreshold,
                invert = filterInvert,
            ).normalized()

        fun withDisplayFilter(filter: DisplayFilterSettings): Bundle {
            val normalized = filter.normalized()
            return copy(
                filterEnabled = normalized.enabled,
                filterMode = normalized.mode.name,
                filterContrast = normalized.contrast,
                filterThreshold = normalized.threshold,
                filterInvert = normalized.invert,
            )
        }
    }

    private val bundleFields = arrayOf<BundleField<Bundle>>(
        // Theme
        bundleField(THEME_BASE_INDEX) { it.themeBaseIndex },
        bundleField(MONET) { it.monet },
        bundleField(MONET_SEED_INDEX) { it.monetSeedIndex },
        bundleField(MONET_PALETTE_STYLE) { it.monetPaletteStyle },
        bundleField(MONET_COLOR_SPEC) { it.monetColorSpec },
        bundleField(SQUIRCLE) { it.squircle },
        bundleField(BLUR_MODE) { it.blur },
        bundleField(NAV_TRANSITION_STYLE) { it.navTransitionStyle },
        bundleField(SWIPE_BACK) { it.swipeBack },
        bundleField(FLOATING_BOTTOM_BAR) { it.floatingBottomBar },
        bundleField(FLOATING_BOTTOM_BAR_BLUR) { it.floatingBottomBarBlur },

        // Scrcpy
        bundleField(LOW_LATENCY) { it.lowLatency },
        bundleField(MIC_INJECTION_ENABLED) { it.micInjectionEnabled },
        bundleField(DOWNSIZE_ON_DECODE_ERROR) { it.downsizeOnDecodeError },
        bundleField(DISPLAY_FILTER_ENABLED) { it.filterEnabled },
        bundleField(DISPLAY_FILTER_MODE) { it.filterMode },
        bundleField(DISPLAY_FILTER_CONTRAST) { it.filterContrast },
        bundleField(DISPLAY_FILTER_THRESHOLD) { it.filterThreshold },
        bundleField(DISPLAY_FILTER_INVERT) { it.filterInvert },
        bundleField(VIDEO_SCALE) { it.videoScale },
        bundleField(VIDEO_SCALE_LOCKED) { it.videoScaleLocked },
        bundleField(TRANSFER_VD_SIZE) { it.transferVdSize },
        bundleField(AUTO_JUMP_ON_UNLOCK) { it.autoJumpOnUnlock },
        bundleField(PAY_BLACKOUT_DELAY_SEC) { it.payBlackoutDelaySec },
        bundleField(PAY_BLACKOUT_FALLBACK_ENABLED) { it.payBlackoutFallbackEnabled },
        bundleField(PAY_BLACKOUT_FALLBACK_SEC) { it.payBlackoutFallbackSec },
        bundleField(PROCESS_KEEP_ALIVE_ENABLED) { it.processKeepAliveEnabled },
        bundleField(CONTROLLED_LOCK_WAKE_ENABLED) { it.controlledLockWakeEnabled },
        bundleField(CONTROLLED_LOCK_AUTO_PASSWORD_ENABLED) { it.controlledLockAutoPasswordEnabled },
        bundleField(CRASH_RECOVERY_ENABLED) { it.crashRecoveryEnabled },
        bundleField(FULLSCREEN_DEBUG_INFO) { it.fullscreenDebugInfo },
        bundleField(HIDE_SIMPLE_CONFIG_ITEMS) { it.hideSimpleConfigItems },
        bundleField(PREVIEW_CARD_ON_TOP) { it.previewCardOnTop },
        bundleField(DEVICE_PREVIEW_CARD_HEIGHT_DP) { it.devicePreviewCardHeightDp },
        bundleField(REALTIME_CLIPBOARD_SYNC_TO_DEVICE) { it.realtimeClipboardSyncToDevice },
        bundleField(AUTO_DISPLAY_RESOLUTION) { it.autoDisplayResolution },
        bundleField(AUTO_DISPLAY_RESOLUTION_PRESET) { it.autoDisplayResolutionPreset },
        bundleField(AUTO_DISPLAY_RESOLUTION_CUSTOM_WIDTH) { it.autoDisplayResolutionCustomWidth },
        bundleField(AUTO_DISPLAY_RESOLUTION_CUSTOM_HEIGHT) { it.autoDisplayResolutionCustomHeight },
        bundleField(AUTO_DISPLAY_RESOLUTION_ZOOM) { it.autoDisplayResolutionZoom },

        // Fullscreen
        bundleField(FULLSCREEN_CONTROL_IGNORE_SYSTEM_ROTATION_LOCK) { it.fullscreenControlIgnoreSystemRotationLock },
        bundleField(FULLSCREEN_CONTROL_BACK_TO_DEVICE) { it.fullscreenControlBackToDevice },
        bundleField(STRETCH_FILL) { it.stretchFill },
        bundleField(VIEWPORT_MODE) { it.viewportMode },
        bundleField(SHOW_FULLSCREEN_VIRTUAL_BUTTONS) { it.showFullscreenVirtualButtons },
        bundleField(FULLSCREEN_VIRTUAL_BUTTON_HEIGHT_DP) { it.fullscreenVirtualButtonHeightDp },
        bundleField(FULLSCREEN_VIRTUAL_BUTTON_DOCK) { it.fullscreenVirtualButtonDock },
        bundleField(SHOW_FULLSCREEN_FLOATING_BUTTON) { it.showFullscreenFloatingButton },
        bundleField(FULLSCREEN_FLOATING_BUTTON_SIZE_DP) { it.fullscreenFloatingButtonSizeDp },
        bundleField(FULLSCREEN_FLOATING_BUTTON_BACKGROUND_ALPHA_PERCENT) { it.fullscreenFloatingButtonBackgroundAlphaPercent },
        bundleField(FULLSCREEN_FLOATING_BUTTON_RING_ALPHA_PERCENT) { it.fullscreenFloatingButtonRingAlphaPercent },
        bundleField(FULLSCREEN_COMPATIBILITY_MODE) { it.fullscreenCompatibilityMode },

        bundleField(FULLSCREEN_FLOATING_BUTTON_X_FRACTION) { it.fullscreenFloatingButtonXFraction },
        bundleField(FULLSCREEN_FLOATING_BUTTON_Y_FRACTION) { it.fullscreenFloatingButtonYFraction },
        bundleField(PREVIEW_VIRTUAL_BUTTON_SHOW_TEXT) { it.previewVirtualButtonShowText },
        bundleField(VIRTUAL_BUTTONS_LAYOUT) { it.virtualButtonsLayout },
        bundleField(DEVICE_TWO_PANE_CONFIG_ON_RIGHT) { it.deviceTwoPaneConfigOnRight },

        // Scrcpy Server
        bundleField(CUSTOM_SERVER_URI) { it.customServerUri },
        bundleField(CUSTOM_SERVER_VERSION) { it.customServerVersion },
        bundleField(SERVER_REMOTE_PATH) { it.serverRemotePath },

        // ADB
        bundleField(ADB_KEY_NAME) { it.adbKeyName },
        bundleField(ADB_PAIRING_AUTO_DISCOVER_ON_DIALOG_OPEN) { it.adbPairingAutoDiscoverOnDialogOpen },
        bundleField(ADB_AUTO_RECONNECT_PAIRED_DEVICE) { it.adbAutoReconnectPairedDevice },
        bundleField(ADB_MDNS_LAN_DISCOVERY) { it.adbMdnsLanDiscovery },
        bundleField(ADB_AUTO_LOAD_APP_LIST_ON_CONNECT) { it.adbAutoLoadAppListOnConnect },
        bundleField(ADB_FLOW_CONTROL_WINDOW) { it.adbFlowControlWindow },

        // Terminal
        bundleField(TERMINAL_FONT_SIZE_SP) { it.terminalFontSizeSp },
        bundleField(TERMINAL_FONT_DISPLAY_NAME) { it.terminalFontDisplayName },

        bundleField(PASSWORD_REQUIRE_AUTH) { it.passwordRequireAuth },

        bundleField(FILE_MANAGER_SORT_BY) { it.fileManagerSortBy },
        bundleField(FILE_MANAGER_SORT_DESCENDING) { it.fileManagerSortDescending },
        bundleField(LAST_UPDATE_CHECK_AT) { it.lastUpdateCheckAt },
        bundleField(CLEAR_LOGS_ON_EXIT) { it.clearLogsOnExit },
        bundleField(HIDE_DEVICE_LOGS) { it.hideDeviceLogs },
        bundleField(GAMEPAD_DEVICE_NAME) { it.gamepadDeviceName },
    )

    val bundleState: StateFlow<Bundle> = createBundleState(::bundleFromPreferences)

    private fun bundleFromPreferences(preferences: Preferences) = Bundle(
        // Theme
        themeBaseIndex = preferences.read(THEME_BASE_INDEX),
        monet = preferences.read(MONET),
        monetSeedIndex = preferences.read(MONET_SEED_INDEX),
        monetPaletteStyle = preferences.read(MONET_PALETTE_STYLE),
        monetColorSpec = preferences.read(MONET_COLOR_SPEC),
        squircle = preferences.read(SQUIRCLE),
        blur = preferences.read(BLUR_MODE),
        navTransitionStyle = preferences.read(NAV_TRANSITION_STYLE),
        swipeBack = preferences.read(SWIPE_BACK),
        floatingBottomBar = preferences.read(FLOATING_BOTTOM_BAR),
        floatingBottomBarBlur = preferences.read(FLOATING_BOTTOM_BAR_BLUR),

        // Scrcpy
        lowLatency = preferences.read(LOW_LATENCY),
        micInjectionEnabled = preferences.read(MIC_INJECTION_ENABLED),
        downsizeOnDecodeError = preferences.read(DOWNSIZE_ON_DECODE_ERROR),
        filterEnabled = preferences.read(DISPLAY_FILTER_ENABLED),
        filterMode = preferences.read(DISPLAY_FILTER_MODE),
        filterContrast = preferences.read(DISPLAY_FILTER_CONTRAST),
        filterThreshold = preferences.read(DISPLAY_FILTER_THRESHOLD),
        filterInvert = preferences.read(DISPLAY_FILTER_INVERT),
        videoScale = preferences.read(VIDEO_SCALE),
        videoScaleLocked = preferences.read(VIDEO_SCALE_LOCKED),
        transferVdSize = preferences.read(TRANSFER_VD_SIZE),
        autoJumpOnUnlock = preferences.read(AUTO_JUMP_ON_UNLOCK),
        payBlackoutDelaySec = preferences.read(PAY_BLACKOUT_DELAY_SEC),
        payBlackoutFallbackEnabled = preferences.read(PAY_BLACKOUT_FALLBACK_ENABLED),
        payBlackoutFallbackSec = preferences.read(PAY_BLACKOUT_FALLBACK_SEC),
        processKeepAliveEnabled = preferences.read(PROCESS_KEEP_ALIVE_ENABLED),
        controlledLockWakeEnabled = preferences.read(CONTROLLED_LOCK_WAKE_ENABLED),
        controlledLockAutoPasswordEnabled = preferences.read(CONTROLLED_LOCK_AUTO_PASSWORD_ENABLED),
        crashRecoveryEnabled = preferences.read(CRASH_RECOVERY_ENABLED),
        fullscreenDebugInfo = preferences.read(FULLSCREEN_DEBUG_INFO),
        hideSimpleConfigItems = preferences.read(HIDE_SIMPLE_CONFIG_ITEMS),
        previewCardOnTop = preferences.read(PREVIEW_CARD_ON_TOP),
        devicePreviewCardHeightDp = preferences.read(DEVICE_PREVIEW_CARD_HEIGHT_DP),
        realtimeClipboardSyncToDevice = preferences.read(REALTIME_CLIPBOARD_SYNC_TO_DEVICE),
        autoDisplayResolution = preferences.read(AUTO_DISPLAY_RESOLUTION),
        autoDisplayResolutionPreset = preferences.read(AUTO_DISPLAY_RESOLUTION_PRESET),
        autoDisplayResolutionCustomWidth = preferences.read(AUTO_DISPLAY_RESOLUTION_CUSTOM_WIDTH),
        autoDisplayResolutionCustomHeight = preferences.read(AUTO_DISPLAY_RESOLUTION_CUSTOM_HEIGHT),
        autoDisplayResolutionZoom = preferences.read(AUTO_DISPLAY_RESOLUTION_ZOOM),

        // Fullscreen
        fullscreenControlIgnoreSystemRotationLock =
            preferences.read(FULLSCREEN_CONTROL_IGNORE_SYSTEM_ROTATION_LOCK),
        fullscreenControlBackToDevice = preferences.read(FULLSCREEN_CONTROL_BACK_TO_DEVICE),
        stretchFill = preferences.read(STRETCH_FILL),
        viewportMode = preferences.read(VIEWPORT_MODE),
        showFullscreenVirtualButtons = preferences.read(SHOW_FULLSCREEN_VIRTUAL_BUTTONS),
        fullscreenVirtualButtonHeightDp = preferences.read(FULLSCREEN_VIRTUAL_BUTTON_HEIGHT_DP),
        fullscreenVirtualButtonDock = preferences.read(FULLSCREEN_VIRTUAL_BUTTON_DOCK),
        showFullscreenFloatingButton = preferences.read(SHOW_FULLSCREEN_FLOATING_BUTTON),
        fullscreenFloatingButtonSizeDp = preferences.read(FULLSCREEN_FLOATING_BUTTON_SIZE_DP),
        fullscreenFloatingButtonBackgroundAlphaPercent =
            preferences.read(FULLSCREEN_FLOATING_BUTTON_BACKGROUND_ALPHA_PERCENT),
        fullscreenFloatingButtonRingAlphaPercent =
            preferences.read(FULLSCREEN_FLOATING_BUTTON_RING_ALPHA_PERCENT),
        fullscreenCompatibilityMode = preferences.read(FULLSCREEN_COMPATIBILITY_MODE),

        fullscreenFloatingButtonXFraction = preferences.read(FULLSCREEN_FLOATING_BUTTON_X_FRACTION),
        fullscreenFloatingButtonYFraction = preferences.read(FULLSCREEN_FLOATING_BUTTON_Y_FRACTION),
        previewVirtualButtonShowText = preferences.read(PREVIEW_VIRTUAL_BUTTON_SHOW_TEXT),
        virtualButtonsLayout = preferences.read(VIRTUAL_BUTTONS_LAYOUT),
        deviceTwoPaneConfigOnRight = preferences.read(DEVICE_TWO_PANE_CONFIG_ON_RIGHT),

        // Scrcpy Server
        customServerUri = preferences.read(CUSTOM_SERVER_URI),
        customServerVersion = preferences.read(CUSTOM_SERVER_VERSION),
        serverRemotePath = preferences.read(SERVER_REMOTE_PATH),

        // ADB
        adbKeyName = preferences.read(ADB_KEY_NAME),
        adbPairingAutoDiscoverOnDialogOpen =
            preferences.read(ADB_PAIRING_AUTO_DISCOVER_ON_DIALOG_OPEN),
        adbAutoReconnectPairedDevice = preferences.read(ADB_AUTO_RECONNECT_PAIRED_DEVICE),
        adbMdnsLanDiscovery = preferences.read(ADB_MDNS_LAN_DISCOVERY),
        adbAutoLoadAppListOnConnect = preferences.read(ADB_AUTO_LOAD_APP_LIST_ON_CONNECT),
        adbFlowControlWindow = preferences.read(ADB_FLOW_CONTROL_WINDOW),

        // Terminal
        terminalFontSizeSp = preferences.read(TERMINAL_FONT_SIZE_SP),
        terminalFontDisplayName = preferences.read(TERMINAL_FONT_DISPLAY_NAME),

        passwordRequireAuth = preferences.read(PASSWORD_REQUIRE_AUTH),
        fileManagerSortBy = preferences.read(FILE_MANAGER_SORT_BY),
        fileManagerSortDescending = preferences.read(FILE_MANAGER_SORT_DESCENDING),
        lastUpdateCheckAt = preferences.read(LAST_UPDATE_CHECK_AT),
        clearLogsOnExit = preferences.read(CLEAR_LOGS_ON_EXIT),
        hideDeviceLogs = preferences.read(HIDE_DEVICE_LOGS),
        gamepadDeviceName = preferences.read(GAMEPAD_DEVICE_NAME),
    )

    suspend fun loadBundle() = loadBundle(::bundleFromPreferences)

    suspend fun saveBundle(new: Bundle) = saveBundle(bundleState.value, new, bundleFields)

    suspend fun updateBundle(transform: (Bundle) -> Bundle) {
        saveBundle(transform(bundleState.value))
    }

    // TODO?
    // fun validate(): Boolean = true
}
