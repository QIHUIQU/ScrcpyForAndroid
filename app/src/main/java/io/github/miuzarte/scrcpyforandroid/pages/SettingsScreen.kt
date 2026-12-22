package io.github.miuzarte.scrcpyforandroid.pages

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.Manifest
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Clear
import androidx.compose.material.icons.rounded.FileOpen
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.github.miuzarte.scrcpyforandroid.BuildConfig
import io.github.miuzarte.scrcpyforandroid.LockscreenPasswordActivity
import io.github.miuzarte.scrcpyforandroid.NativeCoreFacade
import io.github.miuzarte.scrcpyforandroid.R
import io.github.miuzarte.scrcpyforandroid.scrcpy.DisplayFilterMode
import io.github.miuzarte.scrcpyforandroid.scrcpy.DisplayFilterSettings
import io.github.miuzarte.scrcpyforandroid.services.blackout.PaymentBlackoutConfig
import io.github.miuzarte.scrcpyforandroid.services.keepalive.ProcessKeepAliveScheduler
import io.github.miuzarte.scrcpyforandroid.services.keepalive.ProcessKeepAliveService
import io.github.miuzarte.scrcpyforandroid.services.recovery.CrashRecoveryAccessibilityService
import io.github.miuzarte.scrcpyforandroid.constants.UiSpacing
import io.github.miuzarte.scrcpyforandroid.i18n.AppLocale
import io.github.miuzarte.scrcpyforandroid.nativecore.DirectAdbTransport
import io.github.miuzarte.scrcpyforandroid.scaffolds.ArrowSlider
import io.github.miuzarte.scrcpyforandroid.scaffolds.LazyColumn
import io.github.miuzarte.scrcpyforandroid.scaffolds.SectionSmallTitle
import io.github.miuzarte.scrcpyforandroid.scaffolds.SuperTextField
import io.github.miuzarte.scrcpyforandroid.scrcpy.Scrcpy
import io.github.miuzarte.scrcpyforandroid.services.AppRuntime
import io.github.miuzarte.scrcpyforandroid.services.AppUpdateChecker
import io.github.miuzarte.scrcpyforandroid.services.LocalInputService
import io.github.miuzarte.scrcpyforandroid.services.display.AdbDisplayResolution
import io.github.miuzarte.scrcpyforandroid.services.display.AdbDisplayResolutionController
import io.github.miuzarte.scrcpyforandroid.storage.AppSettings
import io.github.miuzarte.scrcpyforandroid.storage.AppSettings.FullscreenVirtualButtonDock
import io.github.miuzarte.scrcpyforandroid.storage.Settings
import io.github.miuzarte.scrcpyforandroid.storage.Storage.adbClientData
import io.github.miuzarte.scrcpyforandroid.storage.Storage.appSettings
import io.github.miuzarte.scrcpyforandroid.ui.*
import kotlinx.coroutines.*
import top.yukonga.miuix.kmp.basic.*
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.Download
import top.yukonga.miuix.kmp.icon.extended.Share
import top.yukonga.miuix.kmp.overlay.OverlayDialog
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.preference.OverlayDropdownPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme.colorScheme
import java.io.File
import kotlin.math.roundToInt
import android.provider.Settings as AndroidSettings

private val languageLabelRes = mapOf(
    AppLocale.FOLLOW_SYSTEM to R.string.language_follow_system,
    "en" to R.string.language_english,
    "zh" to R.string.language_chinese,
)

internal fun DisplayFilterMode.labelRes(): Int = when (this) {
    DisplayFilterMode.ORIGINAL -> R.string.filter_mode_original
    DisplayFilterMode.GRAY -> R.string.filter_mode_gray
    DisplayFilterMode.TEXT -> R.string.filter_mode_text
    DisplayFilterMode.MONO -> R.string.filter_mode_mono
}
private val languages = listOf(AppLocale.FOLLOW_SYSTEM) + AppLocale.SUPPORTED_TAGS
private const val TERMINAL_FONT_RELATIVE_PATH = "terminal/font.ttf"

suspend fun clearTerminalFont(context: Context) =
    withContext(Dispatchers.IO) {
        val target = File(
            context.filesDir,
            TERMINAL_FONT_RELATIVE_PATH,
        )
        target.exists() && target.delete()
    }

suspend fun readTextFromUri(context: Context, uri: Uri): String =
    withContext(Dispatchers.IO) {
        context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
            ?: error("Cannot open selected file")
    }

fun queryAdbKeyDisplayName(context: Context, uri: Uri): String? =
    context.contentResolver
        .query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
        ?.use { cursor ->
            val columnIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (columnIndex >= 0 && cursor.moveToFirst()) cursor.getString(columnIndex)
            else null
        }

@Composable
fun SettingsScreen(
    scrollBehavior: ScrollBehavior,
    bottomInnerPadding: Dp,
    onOpenReorderDevices: () -> Unit,
) {
    val blurBackdrop = rememberBlurBackdrop(LocalEnableBlur.current)
    val blurActive = blurBackdrop != null

    Scaffold(
        topBar = {
            BlurredBar(backdrop = blurBackdrop) {
                TopAppBar(
                    title = stringResource(R.string.settings_title),
                    color =
                        if (blurActive) Color.Transparent
                        else colorScheme.surface,
                    scrollBehavior = scrollBehavior,
                )
            }
        },
    ) { pagePadding ->
        Box(
            modifier =
                if (blurActive) Modifier.layerBackdrop(blurBackdrop)
                else Modifier,
        ) {
            SettingsPage(
                contentPadding = pagePadding,
                scrollBehavior = scrollBehavior,
                bottomInnerPadding = bottomInnerPadding,
                onOpenReorderDevices = onOpenReorderDevices,
            )
        }
    }
}

@Composable
fun SettingsPage(
    contentPadding: PaddingValues,
    scrollBehavior: ScrollBehavior,
    bottomInnerPadding: Dp,
    onOpenReorderDevices: () -> Unit,
) {
    val activity = LocalActivity.current
    val context = LocalContext.current
    val updateState by AppUpdateChecker.state.collectAsState()

    val taskScope = remember { CoroutineScope(SupervisorJob() + Dispatchers.IO) }
    val scope = rememberCoroutineScope()

    val haptic = LocalHapticFeedback.current
    val navigator = LocalRootNavigator.current
    val serverPicker = LocalServerPicker.current
    val terminalFontPicker = LocalTerminalFontPicker.current
    val isScrcpyStreaming = AppRuntime.scrcpy?.isStarted() == true

    val acBundle by adbClientData.bundleState.collectAsState()

    val asBundleShared by appSettings.bundleState.collectAsState()
    val asBundleSharedLatest by rememberUpdatedState(asBundleShared)
    var asBundle by rememberSaveable(asBundleShared) { mutableStateOf(asBundleShared) }
    val asBundleLatest by rememberUpdatedState(asBundle)
    LaunchedEffect(asBundleShared) {
        if (asBundle != asBundleShared)
            asBundle = asBundleShared
    }
    LaunchedEffect(asBundle) {
        delay(Settings.BUNDLE_SAVE_DELAY)
        if (asBundle != asBundleSharedLatest)
            appSettings.saveBundle(asBundle)
    }
    DisposableEffect(Unit) {
        onDispose {
            taskScope.launch {
                appSettings.saveBundle(asBundleLatest)
            }
        }
    }

    // 分辨率/缩放控件不走延迟保存：立即落库并显式传值给控制器，避免控制器读到旧设置
    val commitResolution: (AppSettings.Bundle, Boolean) -> Unit = { updated, applyDevice ->
        asBundle = updated
        val preset = AdbDisplayResolution.Preset.entries
            .firstOrNull { it.name == updated.autoDisplayResolutionPreset }
            ?: AdbDisplayResolution.Preset.AUTO
        val custom = AdbDisplayResolution.parseCustomSize(
            updated.autoDisplayResolutionCustomWidth.toString(),
            updated.autoDisplayResolutionCustomHeight.toString(),
        )
        val zoom = AdbDisplayResolution.Zoom.fromScale(updated.autoDisplayResolutionZoom)
        scope.launch {
            appSettings.saveBundle(updated)
            if (applyDevice) {
                val ok = withContext(Dispatchers.IO) {
                    runCatching {
                        if (updated.autoDisplayResolution) {
                            AdbDisplayResolutionController.applySelection(preset, custom, zoom)
                        } else {
                            AdbDisplayResolutionController.onAutoResolutionDisabled()
                        }
                    }.getOrDefault(false)
                }
                if (!ok) AppRuntime.snackbar(R.string.fullscreen_resolution_failed)
            }
        }
    }

    var customWidthInput by rememberSaveable(asBundle.autoDisplayResolutionCustomWidth) {
        mutableStateOf(asBundle.autoDisplayResolutionCustomWidth.toString())
    }
    var customHeightInput by rememberSaveable(asBundle.autoDisplayResolutionCustomHeight) {
        mutableStateOf(asBundle.autoDisplayResolutionCustomHeight.toString())
    }

    val fullscreenVirtualButtonDock = remember(asBundle.fullscreenVirtualButtonDock) {
        FullscreenVirtualButtonDock.fromStoredValue(asBundle.fullscreenVirtualButtonDock)
    }

    // P0: 平板麦克风注入需要先拿到本机录音权限；拒绝则保持关闭
    val micPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            asBundle = asBundle.copy(micInjectionEnabled = true)
        } else {
            AppRuntime.snackbar(R.string.pref_mic_injection_permission_denied)
        }
    }

    val customServerVersionShowInput = rememberSaveable(asBundle.customServerUri) {
        asBundle.customServerUri.isNotBlank()
    }
    var customServerVersionInput by rememberSaveable(asBundle.customServerVersion) {
        mutableStateOf(asBundle.customServerVersion)
    }
    var serverRemotePathInput by rememberSaveable(asBundle.serverRemotePath) {
        mutableStateOf(
            if (asBundle.serverRemotePath == AppSettings.SERVER_REMOTE_PATH.defaultValue) ""
            else asBundle.serverRemotePath,
        )
    }

    var adbKeyNameInput by rememberSaveable(asBundle.adbKeyName) {
        mutableStateOf(
            if (asBundle.adbKeyName == AppSettings.ADB_KEY_NAME.defaultValue) ""
            else asBundle.adbKeyName,
        )
    }

    var gamepadDeviceNameInput by rememberSaveable(asBundle.gamepadDeviceName) {
        mutableStateOf(
            if (asBundle.gamepadDeviceName == AppSettings.GAMEPAD_DEVICE_NAME.defaultValue) ""
            else asBundle.gamepadDeviceName,
        )
    }

    val adbPrivateKeyPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            runCatching {
                val fileName = queryAdbKeyDisplayName(context, uri)
                    ?.takeIf { it.isNotBlank() }
                    ?: uri.lastPathSegment.orEmpty()
                DirectAdbTransport.importPrivateKey(readTextFromUri(context, uri), fileName)
            }.onSuccess {
                AppRuntime.snackbar(R.string.pref_adb_private_key_imported, it.fingerprint)
            }.onFailure { e ->
                AppRuntime.snackbar(
                    R.string.pref_adb_key_import_failed,
                    e.message ?: e.javaClass.simpleName,
                )
            }
        }
    }
    val adbPublicKeyPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            runCatching {
                val fileName = queryAdbKeyDisplayName(context, uri)
                    ?.takeIf { it.isNotBlank() }
                    ?: uri.lastPathSegment.orEmpty()
                DirectAdbTransport.importPublicKey(readTextFromUri(context, uri), fileName)
            }.onSuccess {
                AppRuntime.snackbar(R.string.pref_adb_public_key_imported_snackbar, it.fingerprint)
            }.onFailure { e ->
                AppRuntime.snackbar(
                    R.string.pref_adb_key_import_failed,
                    e.message ?: e.javaClass.simpleName,
                )
            }
        }
    }

    var exportingKey by rememberSaveable { mutableStateOf<String?>(null) }
    var showResetKeyConfirm by rememberSaveable { mutableStateOf(false) }

    val exportPrivateKeyPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("*/*"),
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    DirectAdbTransport.privateKey
                    val pem = DirectAdbTransport.getPrivateKeyPem()
                        ?: error("Private key not available")
                    context.contentResolver.openOutputStream(uri)?.use { os ->
                        os.write(pem.toByteArray())
                    } ?: error("Cannot open output stream")
                }
            }.onSuccess {
                AppRuntime.snackbar(R.string.pref_adb_key_exported_file)
            }.onFailure { e ->
                AppRuntime.snackbar(
                    R.string.pref_adb_key_export_failed,
                    e.message ?: e.javaClass.simpleName,
                )
            }
        }
    }

    val exportPublicKeyPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("*/*"),
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    DirectAdbTransport.publicKeyX509
                    val pem = DirectAdbTransport.getPublicKeyPem()
                        ?: error("Public key not available")
                    context.contentResolver.openOutputStream(uri)?.use { os ->
                        os.write(pem.toByteArray())
                    } ?: error("Cannot open output stream")
                }
            }.onSuccess {
                AppRuntime.snackbar(R.string.pref_adb_key_exported_file)
            }.onFailure { e ->
                AppRuntime.snackbar(
                    R.string.pref_adb_key_export_failed,
                    e.message ?: e.javaClass.simpleName,
                )
            }
        }
    }

    val updateSummary = stringResource(R.string.pref_update_current, BuildConfig.VERSION_NAME) +
            when (val state = updateState) {
                AppUpdateChecker.State.Idle -> ""
                AppUpdateChecker.State.Checking -> stringResource(R.string.pref_update_checking)
                AppUpdateChecker.State.Error -> stringResource(R.string.pref_update_failed)

                is AppUpdateChecker.State.Ready -> when {
                    state.release.hasUpdate ->
                        stringResource(R.string.pref_update_found, state.release.latestVersion)

                    state.release.currentVersion == state.release.latestVersion.removePrefix("v")
                            || state.release.currentVersion == state.release.latestVersion ->
                        stringResource(R.string.pref_update_latest)

                    else -> stringResource(R.string.pref_update_newer, state.release.latestVersion)
                }
            }

    val listState = rememberSaveable(saver = LazyListState.Saver) {
        LazyListState()
    }

    // 语言选择不走 bundle: AppLocale 是唯一来源
    var selectedLanguageTag by rememberSaveable { mutableStateOf(AppLocale.currentTag(context)) }

    // 设置
    LazyColumn(
        contentPadding = contentPadding,
        scrollBehavior = scrollBehavior,
        state = listState,
        bottomInnerPadding = bottomInnerPadding,
    ) {
        item {
            SectionSmallTitle(stringResource(R.string.section_theme))
            Card {
                OverlayDropdownPreference(
                    title = stringResource(R.string.pref_title_language),
                    summary = stringResource(R.string.pref_summary_language),
                    entries = listOf(
                        DropdownEntry(
                            items = languages.map { tag ->
                                DropdownItem(
                                    text = languageLabelRes[tag]?.let { stringResource(it) } ?: tag,
                                    selected = tag == selectedLanguageTag,
                                    onClick = {
                                        selectedLanguageTag = tag
                                        AppLocale.setTag(context, tag)
                                        // API 33+ 的 locale 配置变更由 MainActivity 就地处理 (见 manifest), 不重建
                                        // 低于 33 必须重建, 才能换掉 attachBaseContext 里包装的 base context
                                        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU)
                                            activity?.recreate()
                                    },
                                )
                            },
                        ),
                    ),
                )
                ArrowPreference(
                    title = stringResource(R.string.pref_title_theme_settings),
                    summary = stringResource(R.string.pref_summary_theme_settings),
                    onClick = {
                        haptic.contextClick()
                        navigator.push(RootScreen.ThemeSettings)
                    },
                )
            }
        }

        item {
            SectionSmallTitle(stringResource(R.string.section_screen_mirroring))
            Card {
                SwitchPreference(
                    title = stringResource(R.string.pref_title_low_latency_audio),
                    summary = stringResource(R.string.pref_summary_low_latency_audio),
                    enabled = !isScrcpyStreaming,
                    checked = asBundle.lowLatency,
                    onCheckedChange = {
                        if (!isScrcpyStreaming)
                            asBundle = asBundle.copy(
                                lowLatency = it,
                            )
                    },
                )
                SwitchPreference(
                    title = stringResource(R.string.pref_title_mic_injection),
                    summary = stringResource(R.string.pref_summary_mic_injection),
                    enabled = !isScrcpyStreaming,
                    checked = asBundle.micInjectionEnabled,
                    onCheckedChange = { checked ->
                        if (isScrcpyStreaming) return@SwitchPreference
                        if (!checked) {
                            asBundle = asBundle.copy(micInjectionEnabled = false)
                        } else if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) ==
                            PackageManager.PERMISSION_GRANTED
                        ) {
                            asBundle = asBundle.copy(micInjectionEnabled = true)
                        } else {
                            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                        }
                    },
                )
                SwitchPreference(
                    title = stringResource(R.string.pref_title_downsize_on_decode_error),
                    summary = stringResource(R.string.pref_summary_downsize_on_decode_error),
                    checked = asBundle.downsizeOnDecodeError,
                    onCheckedChange = {
                        asBundle = asBundle.copy(
                            downsizeOnDecodeError = it,
                        )
                    },
                )
                SwitchPreference(
                    title = stringResource(R.string.pref_title_debug_info),
                    summary = stringResource(R.string.pref_summary_debug_info),
                    checked = asBundle.fullscreenDebugInfo,
                    onCheckedChange = {
                        asBundle = asBundle.copy(
                            fullscreenDebugInfo = it,
                        )
                    },
                )
                SwitchPreference(
                    title = stringResource(R.string.pref_title_hide_simple_settings),
                    summary = stringResource(R.string.pref_summary_hide_simple_settings),
                    checked = asBundle.hideSimpleConfigItems,
                    onCheckedChange = {
                        asBundle = asBundle.copy(
                            hideSimpleConfigItems = it,
                        )
                    },
                )
                SwitchPreference(
                    title = stringResource(R.string.pref_title_preview_card_on_top),
                    summary = stringResource(R.string.pref_summary_preview_card_on_top),
                    checked = asBundle.previewCardOnTop,
                    onCheckedChange = {
                        asBundle = asBundle.copy(
                            previewCardOnTop = it,
                        )
                        if (it) AppRuntime.snackbar(R.string.pref_tips_preview_card_on_top)
                    },
                )
                ArrowSlider(
                    title = stringResource(R.string.pref_title_preview_card_height),
                    summary = stringResource(R.string.pref_summary_preview_card_height),
                    value = asBundle.devicePreviewCardHeightDp.toFloat(),
                    onValueChange = {
                        asBundle = asBundle.copy(
                            devicePreviewCardHeightDp =
                                it.roundToInt().coerceAtLeast(120),
                        )
                    },
                    valueRange = 160f..600f,
                    steps = 600 - 160 - 1,
                    unit = "dp",
                    displayFormatter = { it.roundToInt().toString() },
                    inputInitialValue = asBundle.devicePreviewCardHeightDp.toString(),
                    inputFilter = { it.filter(Char::isDigit) },
                    inputValueRange = 120f..UShort.MAX_VALUE.toFloat(),
                    onInputConfirm = { input ->
                        input.toIntOrNull()?.let {
                            asBundle = asBundle.copy(
                                devicePreviewCardHeightDp = it.coerceAtLeast(120),
                            )
                        }
                    },
                )
                ArrowPreference(
                    title = stringResource(R.string.pref_title_quick_device_sort),
                    summary = stringResource(R.string.pref_summary_quick_device_sort),
                    onClick = {
                        haptic.contextClick()
                        onOpenReorderDevices()
                    },
                )
                ArrowPreference(
                    title = stringResource(R.string.pref_title_virtual_button_sort),
                    summary = stringResource(R.string.pref_summary_virtual_button_sort),
                    onClick = {
                        haptic.contextClick()
                        navigator.push(RootScreen.VirtualButtonOrder)
                    },
                )
                ArrowPreference(
                    title = stringResource(R.string.pref_title_password_autofill),
                    summary = stringResource(R.string.pref_summary_password_autofill),
                    onClick = {
                        haptic.contextClick()
                        context.startActivity(LockscreenPasswordActivity.createIntent(context))
                    },
                )
                SwitchPreference(
                    title = stringResource(R.string.pref_title_clipboard_sync),
                    summary = stringResource(R.string.pref_summary_clipboard_sync),
                    checked = asBundle.realtimeClipboardSyncToDevice,
                    onCheckedChange = {
                        asBundle = asBundle.copy(
                            realtimeClipboardSyncToDevice = it,
                        )
                    },
                )
            }
        }

        item {
            SectionSmallTitle(stringResource(R.string.section_fullscreen))
            Card {
                SwitchPreference(
                    title = stringResource(R.string.pref_title_ignore_rotation_lock),
                    summary = stringResource(R.string.pref_summary_ignore_rotation_lock),
                    checked = asBundle.fullscreenControlIgnoreSystemRotationLock,
                    onCheckedChange = {
                        asBundle = asBundle.copy(
                            fullscreenControlIgnoreSystemRotationLock = it,
                        )
                    },
                )
                SwitchPreference(
                    title = stringResource(R.string.pref_title_back_to_device),
                    summary = stringResource(R.string.pref_summary_back_to_device),
                    checked = asBundle.fullscreenControlBackToDevice,
                    onCheckedChange = {
                        asBundle = asBundle.copy(
                            fullscreenControlBackToDevice = it,
                        )
                    },
                )
                OverlayDropdownPreference(
                    title = stringResource(R.string.pref_title_viewport_mode),
                    summary = stringResource(
                        when (io.github.miuzarte.scrcpyforandroid.scrcpy.ViewportMode.fromStored(asBundle.viewportMode)) {
                            io.github.miuzarte.scrcpyforandroid.scrcpy.ViewportMode.FIT -> R.string.viewport_mode_fit
                            io.github.miuzarte.scrcpyforandroid.scrcpy.ViewportMode.EXPAND -> R.string.viewport_mode_expand
                            io.github.miuzarte.scrcpyforandroid.scrcpy.ViewportMode.CROP -> R.string.viewport_mode_crop
                            io.github.miuzarte.scrcpyforandroid.scrcpy.ViewportMode.PIXEL -> R.string.viewport_mode_pixel
                        },
                    ),
                    entries = listOf(
                        DropdownEntry(
                            items = io.github.miuzarte.scrcpyforandroid.scrcpy.ViewportMode.entries.map { mode ->
                                DropdownItem(
                                    text = stringResource(
                                        when (mode) {
                                            io.github.miuzarte.scrcpyforandroid.scrcpy.ViewportMode.FIT -> R.string.viewport_mode_fit
                                            io.github.miuzarte.scrcpyforandroid.scrcpy.ViewportMode.EXPAND -> R.string.viewport_mode_expand
                                            io.github.miuzarte.scrcpyforandroid.scrcpy.ViewportMode.CROP -> R.string.viewport_mode_crop
                                            io.github.miuzarte.scrcpyforandroid.scrcpy.ViewportMode.PIXEL -> R.string.viewport_mode_pixel
                                        },
                                    ),
                                    selected = mode.id == asBundle.viewportMode,
                                    onClick = { asBundle = asBundle.copy(viewportMode = mode.id) },
                                )
                            },
                        ),
                    ),
                )
                SwitchPreference(
                    title = stringResource(R.string.pref_title_auto_resolution),
                    summary = stringResource(R.string.pref_summary_auto_resolution),
                    checked = asBundle.autoDisplayResolution,
                    onCheckedChange = { enabled ->
                        commitResolution(
                            asBundleLatest.copy(autoDisplayResolution = enabled),
                            true,
                        )
                    },
                )
                AnimatedVisibility(asBundle.autoDisplayResolution) {
                    Column {
                        val presets = AdbDisplayResolution.Preset.entries
                        val autoLabel = stringResource(R.string.resolution_preset_auto)
                        val customLabel = stringResource(R.string.resolution_preset_custom)
                        val nativeLabel = stringResource(R.string.resolution_preset_native)
                        val selectedPreset = presets.firstOrNull {
                            it.name == asBundle.autoDisplayResolutionPreset
                        } ?: AdbDisplayResolution.Preset.AUTO
                        val customSummary =
                            "${asBundle.autoDisplayResolutionCustomWidth}×${asBundle.autoDisplayResolutionCustomHeight}"
                        val presetLabel: (AdbDisplayResolution.Preset) -> String = { preset ->
                            when (preset) {
                                AdbDisplayResolution.Preset.AUTO -> autoLabel
                                AdbDisplayResolution.Preset.NATIVE -> nativeLabel
                                AdbDisplayResolution.Preset.CUSTOM -> "$customLabel $customSummary"
                                else -> preset.size?.toString() ?: nativeLabel
                            }
                        }
                        OverlayDropdownPreference(
                            title = stringResource(R.string.pref_title_resolution_preset),
                            summary = presetLabel(selectedPreset),
                            entries = listOf(
                                DropdownEntry(
                                    items = presets.map { preset ->
                                        DropdownItem(
                                            text = presetLabel(preset),
                                            selected = preset.name == asBundle.autoDisplayResolutionPreset,
                                            onClick = {
                                                val updated = asBundleLatest.copy(
                                                    autoDisplayResolutionPreset = preset.name,
                                                )
                                                // 自定义只展开输入框，确认尺寸后才写设备
                                                commitResolution(
                                                    updated,
                                                    preset != AdbDisplayResolution.Preset.CUSTOM,
                                                )
                                            },
                                        )
                                    },
                                ),
                            ),
                        )
                        if (selectedPreset == AdbDisplayResolution.Preset.CUSTOM) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(horizontal = 12.dp),
                            ) {
                                SuperTextField(
                                    value = customWidthInput,
                                    onValueChange = {
                                        customWidthInput = it.filter(Char::isDigit).take(5)
                                    },
                                    label = stringResource(R.string.vd_resolution_width),
                                    useLabelAsPlaceholder = true,
                                    singleLine = true,
                                    modifier = Modifier.weight(1f),
                                )
                                Text(
                                    text = "×",
                                    modifier = Modifier.padding(horizontal = 8.dp),
                                )
                                SuperTextField(
                                    value = customHeightInput,
                                    onValueChange = {
                                        customHeightInput = it.filter(Char::isDigit).take(5)
                                    },
                                    label = stringResource(R.string.vd_resolution_height),
                                    useLabelAsPlaceholder = true,
                                    singleLine = true,
                                    modifier = Modifier.weight(1f),
                                )
                                TextButton(
                                    text = stringResource(R.string.resolution_custom_confirm),
                                    onClick = {
                                        val size = AdbDisplayResolution.parseCustomSize(
                                            customWidthInput,
                                            customHeightInput,
                                        )
                                        if (size == null) {
                                            AppRuntime.snackbar(R.string.vd_resolution_invalid)
                                        } else {
                                            commitResolution(
                                                asBundleLatest.copy(
                                                    autoDisplayResolutionPreset =
                                                        AdbDisplayResolution.Preset.CUSTOM.name,
                                                    autoDisplayResolutionCustomWidth = size.width,
                                                    autoDisplayResolutionCustomHeight = size.height,
                                                ),
                                                true,
                                            )
                                        }
                                    },
                                )
                            }
                        }
                        val zoomLevels = AdbDisplayResolution.Zoom.entries
                        val currentZoom = AdbDisplayResolution.Zoom.fromScale(
                            asBundle.autoDisplayResolutionZoom,
                        )
                        var pendingZoom by remember { mutableStateOf(currentZoom) }
                        LaunchedEffect(asBundle.autoDisplayResolutionZoom) {
                            pendingZoom = currentZoom
                        }
                        ArrowSlider(
                            title = stringResource(R.string.pref_title_resolution_zoom),
                            summary = stringResource(R.string.pref_summary_resolution_zoom),
                            value = zoomLevels.indexOf(currentZoom).coerceAtLeast(0).toFloat(),
                            onValueChange = { index ->
                                val zoom = zoomLevels[index.roundToInt().coerceIn(0, zoomLevels.lastIndex)]
                                pendingZoom = zoom
                                asBundle = asBundleLatest.copy(autoDisplayResolutionZoom = zoom.scale)
                            },
                            valueRange = 0f..6f,
                            steps = 5,
                            displayText = String.format(java.util.Locale.US, "%.1f×", currentZoom.scale),
                            displayFormatter = { index ->
                                val zoom = zoomLevels[index.roundToInt().coerceIn(0, zoomLevels.lastIndex)]
                                String.format(java.util.Locale.US, "%.1f×", zoom.scale)
                            },
                            inputInitialValue = String.format(java.util.Locale.US, "%.1f", currentZoom.scale),
                            inputFilter = { it.filter { ch -> ch.isDigit() || ch == '.' } },
                            inputValueRange = 0.5f..3.0f,
                            // 拖动过程只选档，松手才提交并写 ADB
                            onValueChangeFinished = {
                                commitResolution(
                                    asBundleLatest.copy(autoDisplayResolutionZoom = pendingZoom.scale),
                                    true,
                                )
                            },
                            onInputConfirm = { input ->
                                input.toFloatOrNull()?.let { scale ->
                                    val zoom = AdbDisplayResolution.Zoom.fromScale(scale)
                                    commitResolution(
                                        asBundleLatest.copy(autoDisplayResolutionZoom = zoom.scale),
                                        true,
                                    )
                                }
                            },
                        )
                    }
                }
                SwitchPreference(
                    title = stringResource(R.string.pref_title_auto_jump),
                    summary = stringResource(R.string.pref_summary_auto_jump),
                    checked = asBundle.autoJumpOnUnlock,
                    onCheckedChange = {
                        asBundle = asBundle.copy(
                            autoJumpOnUnlock = it,
                        )
                    },
                )
                SwitchPreference(
                    title = stringResource(R.string.pref_title_controlled_lock_wake),
                    summary = stringResource(R.string.pref_summary_controlled_lock_wake),
                    checked = asBundle.controlledLockWakeEnabled,
                    onCheckedChange = {
                        asBundle = asBundle.copy(
                            controlledLockWakeEnabled = it,
                        )
                    },
                )
                SwitchPreference(
                    title = stringResource(R.string.pref_title_video_scale_locked),
                    summary = stringResource(R.string.pref_summary_video_scale_locked),
                    checked = asBundle.videoScaleLocked,
                    onCheckedChange = { asBundle = asBundle.copy(videoScaleLocked = it) },
                )
                SwitchPreference(
                    title = stringResource(R.string.pref_title_controlled_lock_auto_password),
                    summary = stringResource(R.string.pref_summary_controlled_lock_auto_password),
                    checked = asBundle.controlledLockAutoPasswordEnabled,
                    onCheckedChange = { asBundle = asBundle.copy(controlledLockAutoPasswordEnabled = it) },
                )
                ArrowSlider(
                    title = stringResource(R.string.pref_title_pay_blackout_delay),
                    summary = stringResource(R.string.pref_summary_pay_blackout_delay),
                    value = asBundle.payBlackoutDelaySec.toFloat(),
                    onValueChange = {
                        asBundle = asBundle.copy(
                            payBlackoutDelaySec = it.roundToInt().coerceIn(
                                PaymentBlackoutConfig.DELAY_MIN_SEC,
                                PaymentBlackoutConfig.DELAY_MAX_SEC,
                            ),
                        )
                    },
                    valueRange = PaymentBlackoutConfig.DELAY_MIN_SEC.toFloat()..
                        PaymentBlackoutConfig.DELAY_MAX_SEC.toFloat(),
                    steps = PaymentBlackoutConfig.DELAY_MAX_SEC - PaymentBlackoutConfig.DELAY_MIN_SEC - 1,
                    unit = "s",
                    displayFormatter = { it.roundToInt().toString() },
                    inputInitialValue = asBundle.payBlackoutDelaySec.toString(),
                    inputFilter = { it.filter(Char::isDigit) },
                    inputValueRange = 0f..30f,
                    onInputConfirm = { input ->
                        input.toIntOrNull()?.let {
                            asBundle = asBundle.copy(
                                payBlackoutDelaySec = it.coerceIn(
                                    PaymentBlackoutConfig.DELAY_MIN_SEC,
                                    PaymentBlackoutConfig.DELAY_MAX_SEC,
                                ),
                            )
                        }
                    },
                )
                SwitchPreference(
                    title = stringResource(R.string.pref_title_pay_blackout_fallback),
                    summary = stringResource(R.string.pref_summary_pay_blackout_fallback),
                    checked = asBundle.payBlackoutFallbackEnabled,
                    onCheckedChange = {
                        asBundle = asBundle.copy(
                            payBlackoutFallbackEnabled = it,
                        )
                    },
                )
                ArrowSlider(
                    title = stringResource(R.string.pref_title_pay_blackout_fallback_sec),
                    summary = stringResource(R.string.pref_summary_pay_blackout_fallback_sec),
                    value = PaymentBlackoutConfig.FALLBACK_THRESHOLD_OPTIONS_SEC
                        .indexOf(asBundle.payBlackoutFallbackSec)
                        .coerceAtLeast(0)
                        .toFloat(),
                    onValueChange = {
                        val index = it.roundToInt().coerceIn(
                            0,
                            PaymentBlackoutConfig.FALLBACK_THRESHOLD_OPTIONS_SEC.size - 1,
                        )
                        asBundle = asBundle.copy(
                            payBlackoutFallbackSec =
                                PaymentBlackoutConfig.FALLBACK_THRESHOLD_OPTIONS_SEC[index],
                        )
                    },
                    valueRange = 0f..(PaymentBlackoutConfig.FALLBACK_THRESHOLD_OPTIONS_SEC.size - 1).toFloat(),
                    steps = PaymentBlackoutConfig.FALLBACK_THRESHOLD_OPTIONS_SEC.size - 2,
                    unit = "s",
                    displayFormatter = {
                        PaymentBlackoutConfig.FALLBACK_THRESHOLD_OPTIONS_SEC[
                            it.roundToInt().coerceIn(
                                0,
                                PaymentBlackoutConfig.FALLBACK_THRESHOLD_OPTIONS_SEC.size - 1,
                            )
                        ].toString()
                    },
                    inputInitialValue = asBundle.payBlackoutFallbackSec.toString(),
                    inputFilter = { it.filter(Char::isDigit) },
                    inputValueRange = 0f..300f,
                    onInputConfirm = { input ->
                        input.toIntOrNull()?.let {
                            asBundle = asBundle.copy(
                                payBlackoutFallbackSec = PaymentBlackoutConfig.normalizeFallbackSec(it),
                            )
                        }
                    },
                )
                SwitchPreference(
                    title = stringResource(R.string.pref_title_show_virtual_buttons),
                    summary = stringResource(R.string.pref_summary_show_virtual_buttons),
                    checked = asBundle.showFullscreenVirtualButtons,
                    onCheckedChange = {
                        asBundle = asBundle.copy(
                            showFullscreenVirtualButtons = it,
                        )
                    },
                )
                AnimatedVisibility(asBundle.showFullscreenVirtualButtons) {
                    Column {
                        OverlayDropdownPreference(
                            entries = listOf(
                                DropdownEntry(
                                    items = FullscreenVirtualButtonDock
                                        .modeItemsResIds.mapIndexed { index, id ->
                                            DropdownItem(
                                                text = stringResource(id),
                                                selected = index == fullscreenVirtualButtonDock.modeIndex,
                                                onClick = {
                                                    asBundle = asBundle.copy(
                                                        fullscreenVirtualButtonDock = FullscreenVirtualButtonDock
                                                            .fromModeAndDirection(
                                                                modeIndex = index,
                                                                directionIndex = fullscreenVirtualButtonDock.directionIndex,
                                                            )
                                                            .toStoredValue(),
                                                    )
                                                },
                                            )
                                        },
                                ),
                                DropdownEntry(
                                    items = FullscreenVirtualButtonDock
                                        .directionItemsResIds.mapIndexed { index, id ->
                                            DropdownItem(
                                                text = stringResource(id),
                                                selected = index == fullscreenVirtualButtonDock.directionIndex,
                                                onClick = {
                                                    asBundle = asBundle.copy(
                                                        fullscreenVirtualButtonDock = FullscreenVirtualButtonDock
                                                            .fromModeAndDirection(
                                                                modeIndex = fullscreenVirtualButtonDock.modeIndex,
                                                                directionIndex = index,
                                                            )
                                                            .toStoredValue(),
                                                    )
                                                },
                                            )
                                        },
                                ),
                            ),
                            title = stringResource(R.string.pref_title_virtual_button_direction),
                            summary = stringResource(
                                if (fullscreenVirtualButtonDock.isFixed) R.string.dock_fixed
                                else R.string.dock_follow,
                            ) +
                                    stringResource(R.string.dock_display_on) +
                                    stringResource(fullscreenVirtualButtonDock.directionLabelResId),
                        )
                        ArrowSlider(
                            title = stringResource(R.string.pref_title_virtual_button_height),
                            value = asBundle.fullscreenVirtualButtonHeightDp.toFloat(),
                            onValueChange = {
                                asBundle = asBundle.copy(
                                    fullscreenVirtualButtonHeightDp =
                                        it.roundToInt().coerceIn(16, 80),
                                )
                            },
                            valueRange = 16f..80f,
                            steps = 80 - 16 - 1,
                            unit = "dp",
                            displayFormatter = { it.roundToInt().toString() },
                            inputInitialValue = asBundle.fullscreenVirtualButtonHeightDp.toString(),
                            inputFilter = { it.filter(Char::isDigit) },
                            inputValueRange = 1f..160f,
                            onInputConfirm = { input ->
                                input.toIntOrNull()?.let {
                                    asBundle = asBundle.copy(
                                        fullscreenVirtualButtonHeightDp =
                                            it.coerceIn(1, 160),
                                    )
                                }
                            },
                        )
                    }
                }
                SwitchPreference(
                    title = stringResource(R.string.pref_title_show_floating_button),
                    summary = stringResource(R.string.pref_summary_show_floating_button),
                    checked = asBundle.showFullscreenFloatingButton,
                    onCheckedChange = {
                        asBundle = asBundle.copy(
                            showFullscreenFloatingButton = it,
                        )
                    },
                )
                AnimatedVisibility(asBundle.showFullscreenFloatingButton) {
                    Column {
                        ArrowSlider(
                            title = stringResource(R.string.pref_title_floating_button_size),
                            value = asBundle.fullscreenFloatingButtonSizeDp.toFloat(),
                            onValueChange = {
                                asBundle = asBundle.copy(
                                    fullscreenFloatingButtonSizeDp =
                                        it.roundToInt().coerceIn(32, 64),
                                )
                            },
                            valueRange = 32f..64f,
                            steps = 64 - 32 - 1,
                            unit = "dp",
                            displayFormatter = { it.roundToInt().toString() },
                            inputInitialValue = asBundle.fullscreenFloatingButtonSizeDp.toString(),
                            inputFilter = { it.filter(Char::isDigit) },
                            inputValueRange = 16f..96f,
                            onInputConfirm = { input ->
                                input.toIntOrNull()?.let {
                                    asBundle = asBundle.copy(
                                        fullscreenFloatingButtonSizeDp =
                                            it.coerceIn(16, 96),
                                    )
                                }
                            },
                        )
                        ArrowSlider(
                            title = stringResource(R.string.pref_title_floating_button_bg_opacity),
                            value = asBundle.fullscreenFloatingButtonBackgroundAlphaPercent.toFloat(),
                            onValueChange = {
                                asBundle = asBundle.copy(
                                    fullscreenFloatingButtonBackgroundAlphaPercent =
                                        it.roundToInt().coerceIn(10, 100),
                                )
                            },
                            valueRange = 10f..100f,
                            steps = 100 - 10 - 1,
                            unit = "%",
                            displayFormatter = { it.roundToInt().toString() },
                            inputInitialValue = asBundle.fullscreenFloatingButtonBackgroundAlphaPercent.toString(),
                            inputFilter = { it.filter(Char::isDigit) },
                            inputValueRange = 10f..100f,
                            onInputConfirm = { input ->
                                input.toIntOrNull()?.let {
                                    asBundle = asBundle.copy(
                                        fullscreenFloatingButtonBackgroundAlphaPercent =
                                            it.coerceIn(10, 100),
                                    )
                                }
                            },
                        )
                        ArrowSlider(
                            title = stringResource(R.string.pref_title_floating_button_ring_opacity),
                            value = asBundle.fullscreenFloatingButtonRingAlphaPercent.toFloat(),
                            onValueChange = {
                                asBundle = asBundle.copy(
                                    fullscreenFloatingButtonRingAlphaPercent =
                                        it.roundToInt().coerceIn(0, 100),
                                )
                            },
                            valueRange = 0f..100f,
                            steps = 100 - 0 - 1,
                            unit = "%",
                            displayFormatter = { it.roundToInt().toString() },
                            inputInitialValue = asBundle.fullscreenFloatingButtonRingAlphaPercent.toString(),
                            inputFilter = { it.filter(Char::isDigit) },
                            inputValueRange = 0f..100f,
                            onInputConfirm = { input ->
                                input.toIntOrNull()?.let {
                                    asBundle = asBundle.copy(
                                        fullscreenFloatingButtonRingAlphaPercent =
                                            it.coerceIn(0, 100),
                                    )
                                }
                            },
                        )
                    }
                }
                SwitchPreference(
                    title = stringResource(R.string.pref_title_fullscreen_compat_mode),
                    summary = stringResource(R.string.pref_summary_fullscreen_compat_mode),
                    checked = asBundle.fullscreenCompatibilityMode,
                    onCheckedChange = {
                        asBundle = asBundle.copy(
                            fullscreenCompatibilityMode = it,
                        )
                    },
                )
            }
        }

        item {
            SectionSmallTitle(stringResource(R.string.section_display_filter))
            Card {
                SwitchPreference(
                    title = stringResource(R.string.pref_title_filter_enabled),
                    summary = stringResource(R.string.pref_summary_filter_enabled),
                    checked = asBundle.filterEnabled,
                    onCheckedChange = { enabled ->
                        asBundle = asBundle.copy(filterEnabled = enabled)
                        NativeCoreFacade.setDisplayFilter(asBundle.displayFilter)
                    },
                )
                AnimatedVisibility(asBundle.filterEnabled) {
                    Column {
                        OverlayDropdownPreference(
                            title = stringResource(R.string.pref_title_filter_mode),
                            summary = stringResource(asBundle.displayFilter.mode.labelRes()),
                            entries = listOf(
                                DropdownEntry(
                                    items = DisplayFilterMode.entries.map { mode ->
                                        DropdownItem(
                                            text = stringResource(mode.labelRes()),
                                            selected = mode == asBundle.displayFilter.mode,
                                            onClick = {
                                                asBundle = asBundle.copy(filterMode = mode.name)
                                                NativeCoreFacade.setDisplayFilter(asBundle.displayFilter)
                                            },
                                        )
                                    },
                                ),
                            ),
                        )
                        ArrowSlider(
                            title = stringResource(R.string.pref_title_filter_contrast),
                            summary = stringResource(R.string.pref_summary_filter_contrast),
                            value = asBundle.filterContrast.toFloat(),
                            onValueChange = {
                                asBundle = asBundle.copy(
                                    filterContrast = it.roundToInt().coerceIn(
                                        DisplayFilterSettings.MIN_CONTRAST,
                                        DisplayFilterSettings.MAX_CONTRAST,
                                    ),
                                )
                                NativeCoreFacade.setDisplayFilter(asBundle.displayFilter)
                            },
                            valueRange = DisplayFilterSettings.MIN_CONTRAST.toFloat()..
                                DisplayFilterSettings.MAX_CONTRAST.toFloat(),
                            steps = DisplayFilterSettings.MAX_CONTRAST - DisplayFilterSettings.MIN_CONTRAST - 1,
                            displayFormatter = { it.roundToInt().toString() },
                            inputInitialValue = asBundle.filterContrast.toString(),
                            inputFilter = { it.filter { c -> c.isDigit() || c == '-' } },
                            inputValueRange = DisplayFilterSettings.MIN_CONTRAST.toFloat()..
                                DisplayFilterSettings.MAX_CONTRAST.toFloat(),
                            onInputConfirm = { input ->
                                input.toIntOrNull()?.let {
                                    asBundle = asBundle.copy(
                                        filterContrast = it.coerceIn(
                                            DisplayFilterSettings.MIN_CONTRAST,
                                            DisplayFilterSettings.MAX_CONTRAST,
                                        ),
                                    )
                                    NativeCoreFacade.setDisplayFilter(asBundle.displayFilter)
                                }
                            },
                        )
                        ArrowSlider(
                            title = stringResource(R.string.pref_title_filter_threshold),
                            summary = stringResource(R.string.pref_summary_filter_threshold),
                            value = asBundle.filterThreshold.toFloat(),
                            onValueChange = {
                                asBundle = asBundle.copy(
                                    filterThreshold = it.roundToInt().coerceIn(
                                        DisplayFilterSettings.MIN_THRESHOLD,
                                        DisplayFilterSettings.MAX_THRESHOLD,
                                    ),
                                )
                                NativeCoreFacade.setDisplayFilter(asBundle.displayFilter)
                            },
                            valueRange = DisplayFilterSettings.MIN_THRESHOLD.toFloat()..
                                DisplayFilterSettings.MAX_THRESHOLD.toFloat(),
                            steps = DisplayFilterSettings.MAX_THRESHOLD - DisplayFilterSettings.MIN_THRESHOLD - 1,
                            displayFormatter = { it.roundToInt().toString() },
                            inputInitialValue = asBundle.filterThreshold.toString(),
                            inputFilter = { it.filter(Char::isDigit) },
                            inputValueRange = DisplayFilterSettings.MIN_THRESHOLD.toFloat()..
                                DisplayFilterSettings.MAX_THRESHOLD.toFloat(),
                            onInputConfirm = { input ->
                                input.toIntOrNull()?.let {
                                    asBundle = asBundle.copy(
                                        filterThreshold = it.coerceIn(
                                            DisplayFilterSettings.MIN_THRESHOLD,
                                            DisplayFilterSettings.MAX_THRESHOLD,
                                        ),
                                    )
                                    NativeCoreFacade.setDisplayFilter(asBundle.displayFilter)
                                }
                            },
                        )
                        SwitchPreference(
                            title = stringResource(R.string.pref_title_filter_invert),
                            summary = stringResource(R.string.pref_summary_filter_invert),
                            checked = asBundle.filterInvert,
                            onCheckedChange = { invert ->
                                asBundle = asBundle.copy(filterInvert = invert)
                                NativeCoreFacade.setDisplayFilter(asBundle.displayFilter)
                            },
                        )
                        ArrowPreference(
                            title = stringResource(R.string.pref_title_filter_reset),
                            summary = stringResource(R.string.pref_summary_filter_reset),
                            onClick = {
                                haptic.contextClick()
                                asBundle = asBundle.withDisplayFilter(DisplayFilterSettings())
                                NativeCoreFacade.setDisplayFilter(DisplayFilterSettings())
                            },
                        )
                    }
                }
            }
        }

        item {
            SectionSmallTitle(stringResource(R.string.section_scrcpy_server))
            Card {
                Column(
                    modifier = Modifier.padding(vertical = UiSpacing.Large),
                    verticalArrangement = Arrangement.spacedBy(UiSpacing.ContentVertical),
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = UiSpacing.Large),
                        verticalArrangement = Arrangement.spacedBy(UiSpacing.Medium),
                    ) {
                        Text(
                            text = stringResource(R.string.pref_title_custom_binary),
                            fontWeight = FontWeight.Medium,
                        )
                        TextField(
                            value = asBundle.customServerUri,
                            onValueChange = {},
                            readOnly = true,
                            label = Scrcpy.DEFAULT_SERVER_ASSET_NAME,
                            useLabelAsPlaceholder = true,
                            modifier = Modifier.fillMaxWidth(),
                            trailingIcon = {
                                Row(
                                    modifier = Modifier
                                        .padding(end = UiSpacing.Medium),
                                ) {
                                    if (asBundle.customServerUri.isNotBlank())
                                        IconButton(
                                            onClick = {
                                                haptic.contextClick()
                                                asBundle = asBundle.copy(
                                                    customServerUri = "",
                                                    customServerVersion = "",
                                                )
                                            },
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.Clear,
                                                contentDescription = stringResource(R.string.cd_clear),
                                            )
                                        }
                                    IconButton(
                                        onClick = {
                                            haptic.contextClick()
                                            serverPicker.pick()
                                        },
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.FileOpen,
                                            contentDescription = stringResource(R.string.cd_select_file),
                                        )
                                    }
                                }
                            },
                        )
                    }
                    AnimatedVisibility(customServerVersionShowInput) {
                        Column(
                            modifier = Modifier.padding(horizontal = UiSpacing.Large),
                            verticalArrangement = Arrangement.spacedBy(UiSpacing.Medium),
                        ) {
                            Text(
                                text = stringResource(R.string.pref_title_custom_binary_version),
                                fontWeight = FontWeight.Medium,
                            )
                            SuperTextField(
                                value = customServerVersionInput,
                                onValueChange = { customServerVersionInput = it },
                                onFocusLost = {
                                    if (customServerVersionInput == AppSettings.CUSTOM_SERVER_VERSION.defaultValue)
                                        customServerVersionInput = ""
                                    asBundle = asBundle.copy(
                                        customServerVersion = customServerVersionInput
                                            .ifBlank { AppSettings.CUSTOM_SERVER_VERSION.defaultValue },
                                    )
                                },
                                label = Scrcpy.DEFAULT_SERVER_VERSION,
                                useLabelAsPlaceholder = true,
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                    Column(
                        modifier = Modifier.padding(horizontal = UiSpacing.Large),
                        verticalArrangement = Arrangement.spacedBy(UiSpacing.Medium),
                    ) {
                        Text(
                            text = "Remote Path",
                            fontWeight = FontWeight.Medium,
                        )
                        SuperTextField(
                            value = serverRemotePathInput,
                            onValueChange = { serverRemotePathInput = it },
                            onFocusLost = {
                                if (serverRemotePathInput == AppSettings.SERVER_REMOTE_PATH.defaultValue)
                                    serverRemotePathInput = ""
                                asBundle = asBundle.copy(
                                    serverRemotePath = serverRemotePathInput
                                        .ifBlank { AppSettings.SERVER_REMOTE_PATH.defaultValue },
                                )
                            },
                            label = Scrcpy.DEFAULT_REMOTE_PATH,
                            useLabelAsPlaceholder = true,
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
        }

        item {
            SectionSmallTitle(stringResource(R.string.section_adb))
            Card {
                val textTitleAppInfo = stringResource(R.string.pref_title_app_info)
                ArrowPreference(
                    title = stringResource(R.string.pref_title_battery_optimization),
                    summary = stringResource(R.string.pref_summary_battery_optimization),
                    onClick = {
                        haptic.contextClick()
                        val appInfoArgs = Bundle().apply {
                            putString("package", context.packageName)
                            putInt("uid", context.applicationInfo.uid)
                        }
                        val appDetailsIntent = Intent(Intent.ACTION_MAIN).apply {
                            setClassName(
                                "com.android.settings",
                                "com.android.settings.SubSettings",
                            )
                            putExtra(
                                ":settings:show_fragment",
                                "com.android.settings.applications.appinfo.AppInfoDashboardFragment",
                            )
                            putExtra(
                                ":settings:show_fragment_title",
                                textTitleAppInfo,
                            )
                            putExtra(":settings:show_fragment_args", appInfoArgs)
                            putExtra("package", context.packageName)
                            putExtra("uid", context.applicationInfo.uid)
                            putExtra("android.provider.extra.APP_PACKAGE", context.packageName)
                        }
                        val requestIntent = Intent(
                            AndroidSettings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                            "package:${context.packageName}".toUri(),
                        )
                        val fallbackIntent = Intent(
                            AndroidSettings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS,
                        )
                        runCatching { context.startActivity(appDetailsIntent) }
                            .recoverCatching { context.startActivity(requestIntent) }
                            .recoverCatching { context.startActivity(fallbackIntent) }
                            .onFailure { AppRuntime.snackbar(R.string.pref_cannot_open_settings) }
                    },
                )
                SwitchPreference(
                    title = stringResource(R.string.pref_title_process_keep_alive),
                    summary = stringResource(R.string.pref_summary_process_keep_alive),
                    checked = asBundle.processKeepAliveEnabled,
                    onCheckedChange = {
                        asBundle = asBundle.copy(
                            processKeepAliveEnabled = it,
                        )
                        if (it) {
                            ProcessKeepAliveScheduler.ensureScheduled(context)
                        } else {
                            ProcessKeepAliveScheduler.cancel(context)
                            ProcessKeepAliveService.stop(context)
                        }
                    },
                )
                SwitchPreference(
                    title = stringResource(R.string.pref_title_crash_recovery),
                    summary = stringResource(R.string.pref_summary_crash_recovery),
                    checked = asBundle.crashRecoveryEnabled,
                    onCheckedChange = { asBundle = asBundle.copy(crashRecoveryEnabled = it) },
                )
                // 崩溃后自动拉起的主机制: 无障碍。系统检测启用/已连接状态, 一键跳系统无障碍设置。
                // 首次必须用户手动授权 (不用 adb settings/appops 代授权)。
                val lifecycleOwner = LocalLifecycleOwner.current
                var accessibilityEnabled by remember {
                    mutableStateOf(CrashRecoveryAccessibilityService.isEnabled(context))
                }
                var accessibilityConnected by remember {
                    mutableStateOf(CrashRecoveryAccessibilityService.isConnected(context))
                }
                DisposableEffect(lifecycleOwner) {
                    val observer = LifecycleEventObserver { _, event ->
                        if (event == Lifecycle.Event.ON_RESUME) {
                            accessibilityEnabled = CrashRecoveryAccessibilityService.isEnabled(context)
                            accessibilityConnected = CrashRecoveryAccessibilityService.isConnected(context)
                        }
                    }
                    lifecycleOwner.lifecycle.addObserver(observer)
                    onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
                }
                val notificationsVisible = NotificationManagerCompat.from(context).areNotificationsEnabled()
                ArrowPreference(
                    title = stringResource(R.string.pref_title_crash_recovery_accessibility),
                    summary = buildString {
                        append(
                            stringResource(
                                when {
                                    !accessibilityEnabled ->
                                        R.string.pref_summary_crash_recovery_accessibility_off
                                    !accessibilityConnected ->
                                        R.string.pref_summary_crash_recovery_accessibility_enabled_disconnected
                                    else -> R.string.pref_summary_crash_recovery_accessibility_on
                                },
                            ),
                        )
                        if (!notificationsVisible) {
                            append('\n')
                            append(stringResource(R.string.pref_crash_recovery_notification_denied))
                        }
                    },
                    onClick = {
                        haptic.contextClick()
                        runCatching {
                            context.startActivity(Intent(AndroidSettings.ACTION_ACCESSIBILITY_SETTINGS))
                        }.onFailure { AppRuntime.snackbar(R.string.pref_cannot_open_settings) }
                    },
                )
                Column(
                    modifier = Modifier.padding(vertical = UiSpacing.Large),
                    verticalArrangement = Arrangement.spacedBy(UiSpacing.ContentVertical),
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = UiSpacing.Large),
                        verticalArrangement = Arrangement.spacedBy(UiSpacing.Medium),
                    ) {
                        Text(
                            text = stringResource(R.string.pref_title_custom_adb_key),
                            fontWeight = FontWeight.Medium,
                        )
                        SuperTextField(
                            value = adbKeyNameInput,
                            onValueChange = { adbKeyNameInput = it },
                            onFocusLost = {
                                if (adbKeyNameInput == AppSettings.ADB_KEY_NAME.defaultValue)
                                    adbKeyNameInput = ""
                                asBundle = asBundle.copy(
                                    adbKeyName = adbKeyNameInput
                                        .ifBlank { AppSettings.ADB_KEY_NAME.defaultValue },
                                )
                            },
                            label = AppSettings.ADB_KEY_NAME.defaultValue,
                            useLabelAsPlaceholder = true,
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    Column(
                        modifier = Modifier.padding(horizontal = UiSpacing.Large),
                        verticalArrangement = Arrangement.spacedBy(UiSpacing.Medium),
                    ) {
                        val hasImportedAdbKey =
                            acBundle.importedPrivateKey.isNotBlank() ||
                                    acBundle.importedPublicKeyX509.isNotBlank()
                        Text(
                            text = stringResource(R.string.pref_title_adb_private_key),
                            fontWeight = FontWeight.Medium,
                        )
                        TextField(
                            value = acBundle.importedPrivateKeyFileName,
                            onValueChange = {},
                            readOnly = true,
                            label = stringResource(
                                when {
                                    acBundle.importedPrivateKey.isBlank() &&
                                            acBundle.rsaPrivateKey.isBlank() ->
                                        R.string.pref_adb_key_not_imported

                                    acBundle.importedPrivateKey.isNotBlank() ->
                                        R.string.pref_adb_key_imported

                                    else -> R.string.pref_adb_key_generated
                                },
                            ),
                            useLabelAsPlaceholder = true,
                            modifier = Modifier.fillMaxWidth(),
                            trailingIcon = {
                                Row(modifier = Modifier.padding(end = UiSpacing.Medium)) {
                                    IconButton(
                                        onClick = {
                                            haptic.contextClick()
                                            showResetKeyConfirm = true
                                        },
                                    ) {
                                        Icon(
                                            imageVector =
                                                if (hasImportedAdbKey) Icons.Rounded.Clear
                                                else Icons.Rounded.Refresh,
                                            contentDescription = stringResource(
                                                if (hasImportedAdbKey) R.string.pref_adb_key_remove
                                                else R.string.pref_adb_key_regenerate,
                                            ),
                                        )
                                    }
                                    IconButton(
                                        onClick = {
                                            haptic.contextClick()
                                            exportingKey = "private"
                                        },
                                    ) {
                                        Icon(
                                            imageVector = MiuixIcons.Share,
                                            contentDescription = stringResource(R.string.cd_export_adb_key),
                                        )
                                    }
                                    IconButton(
                                        onClick = {
                                            haptic.contextClick()
                                            adbPrivateKeyPicker.launch(arrayOf("*/*"))
                                        },
                                    ) {
                                        Icon(
                                            imageVector = MiuixIcons.Download,
                                            contentDescription = stringResource(R.string.cd_select_file),
                                        )
                                    }
                                }
                            },
                        )
                    }
                    Column(
                        modifier = Modifier.padding(horizontal = UiSpacing.Large),
                        verticalArrangement = Arrangement.spacedBy(UiSpacing.Medium),
                    ) {
                        val publicKeyLabel = stringResource(
                            when {
                                acBundle.importedPublicKeyX509.isBlank() &&
                                        acBundle.rsaPublicKeyX509.isBlank() ->
                                    R.string.pref_adb_key_not_imported

                                acBundle.importedPublicKeyFileName.isNotBlank() ->
                                    R.string.pref_adb_key_imported

                                else -> R.string.pref_adb_key_generated
                            },
                        )
                        Text(
                            text = stringResource(R.string.pref_title_adb_public_key),
                            fontWeight = FontWeight.Medium,
                        )
                        TextField(
                            value = acBundle.importedPublicKeyFileName,
                            onValueChange = {},
                            readOnly = true,
                            label = publicKeyLabel,
                            useLabelAsPlaceholder = true,
                            modifier = Modifier.fillMaxWidth(),
                            trailingIcon = {
                                Row(modifier = Modifier.padding(end = UiSpacing.Medium)) {
                                    IconButton(
                                        onClick = {
                                            haptic.contextClick()
                                            exportingKey = "public"
                                        },
                                    ) {
                                        Icon(
                                            imageVector = MiuixIcons.Share,
                                            contentDescription = stringResource(R.string.cd_export_adb_key),
                                        )
                                    }
                                    IconButton(
                                        onClick = {
                                            haptic.contextClick()
                                            adbPublicKeyPicker.launch(arrayOf("*/*"))
                                        },
                                    ) {
                                        Icon(
                                            imageVector = MiuixIcons.Download,
                                            contentDescription = stringResource(R.string.cd_select_file),
                                        )
                                    }
                                }
                            },
                        )
                    }
                }
                SwitchPreference(
                    title = stringResource(R.string.pref_title_auto_discovery),
                    summary = stringResource(R.string.pref_summary_auto_discovery),
                    checked = asBundle.adbPairingAutoDiscoverOnDialogOpen,
                    onCheckedChange = {
                        asBundle = asBundle.copy(
                            adbPairingAutoDiscoverOnDialogOpen = it,
                        )
                    },
                )
                SwitchPreference(
                    title = stringResource(R.string.pref_title_auto_reconnect),
                    summary = stringResource(R.string.pref_summary_auto_reconnect),
                    checked = asBundle.adbAutoReconnectPairedDevice,
                    onCheckedChange = {
                        asBundle = asBundle.copy(
                            adbAutoReconnectPairedDevice = it,
                        )
                    },
                )
                SwitchPreference(
                    title = stringResource(R.string.pref_title_auto_load_apps),
                    summary = stringResource(R.string.pref_summary_auto_load_apps),
                    checked = asBundle.adbAutoLoadAppListOnConnect,
                    onCheckedChange = {
                        asBundle = asBundle.copy(
                            adbAutoLoadAppListOnConnect = it,
                        )
                        if (it) AppRuntime.snackbar(
                            R.string.pref_warning_list_apps,
                        )
                    },
                )
                ArrowSlider(
                    title = stringResource(R.string.pref_title_adb_flow_control),
                    summary = stringResource(R.string.pref_summary_adb_flow_control),
                    value = asBundle.adbFlowControlWindow.toFloat(),
                    onValueChange = {
                        asBundle = asBundle.copy(
                            adbFlowControlWindow = it.roundToInt(),
                        )
                    },
                    valueRange = 0f..4f,
                    steps = 4 - 0 - 1,
                    zeroStateText = stringResource(R.string.pref_adb_flow_control_disabled),
                    displayFormatter = { it.roundToInt().toString() },
                    inputInitialValue = asBundle.adbFlowControlWindow.toString(),
                    inputFilter = { input -> input.filter(Char::isDigit) },
                    inputValueRange = 0f..4f,
                    onInputConfirm = { input ->
                        input.toIntOrNull()?.let {
                            asBundle = asBundle.copy(
                                adbFlowControlWindow = it.coerceIn(0, 4),
                            )
                        }
                    },
                )
            }
        }

        item {
            SectionSmallTitle(stringResource(R.string.section_terminal))
            Card {
                ArrowSlider(
                    title = stringResource(R.string.pref_title_terminal_font_size),
                    summary = stringResource(R.string.pref_summary_terminal_font_size),
                    value = asBundle.terminalFontSizeSp,
                    onValueChange = {
                        asBundle = asBundle.copy(
                            terminalFontSizeSp = it.roundToInt().toFloat(),
                        )
                    },
                    valueRange = 1f..32f,
                    steps = 32 - 1 - 1,
                    unit = "sp",
                    displayFormatter = { it.roundToInt().toString() },
                    inputInitialValue = asBundle.terminalFontSizeSp.roundToInt().toString(),
                    inputFilter = { input -> input.filter(Char::isDigit) },
                    inputValueRange = 1f..32f,
                    onInputConfirm = { input ->
                        input.toIntOrNull()?.let {
                            asBundle = asBundle.copy(
                                terminalFontSizeSp = it.coerceIn(1, 32).toFloat(),
                            )
                        }
                    },
                )
                Column(
                    modifier = Modifier.padding(vertical = UiSpacing.Large),
                    verticalArrangement = Arrangement.spacedBy(UiSpacing.ContentVertical),
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = UiSpacing.Large),
                        verticalArrangement = Arrangement.spacedBy(UiSpacing.Medium),
                    ) {
                        Text(
                            text = stringResource(R.string.pref_title_custom_font),
                            fontWeight = FontWeight.Medium,
                        )
                        TextField(
                            value = asBundle.terminalFontDisplayName,
                            onValueChange = {},
                            readOnly = true,
                            label = stringResource(R.string.pref_hint_builtin_font),
                            useLabelAsPlaceholder = true,
                            modifier = Modifier.fillMaxWidth(),
                            trailingIcon = {
                                Row(modifier = Modifier.padding(end = UiSpacing.Medium)) {
                                    if (asBundle.terminalFontDisplayName.isNotBlank()) {
                                        IconButton(
                                            onClick = {
                                                haptic.contextClick()
                                                scope.launch {
                                                    val cleared = clearTerminalFont(context)
                                                    asBundle = asBundle.copy(
                                                        terminalFontDisplayName = "",
                                                    )
                                                    AppRuntime.snackbar(
                                                        if (cleared) R.string.pref_font_restored
                                                        else R.string.pref_no_custom_font,
                                                    )
                                                }
                                            },
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.Clear,
                                                contentDescription = stringResource(R.string.cd_clear),
                                            )
                                        }
                                    }
                                    IconButton(
                                        onClick = {
                                            haptic.contextClick()
                                            terminalFontPicker.pick()
                                        },
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.FileOpen,
                                            contentDescription = stringResource(R.string.cd_select_font),
                                        )
                                    }
                                }
                            },
                        )
                    }
                }
            }
        }

        item {
            SectionSmallTitle(stringResource(R.string.section_misc))
            Card {
                SwitchPreference(
                    title = stringResource(R.string.pref_title_clear_logs_on_exit),
                    summary = stringResource(R.string.pref_summary_clear_logs_on_exit),
                    checked = asBundle.clearLogsOnExit,
                    onCheckedChange = {
                        asBundle = asBundle.copy(
                            clearLogsOnExit = it,
                        )
                    },
                )
                SwitchPreference(
                    title = stringResource(R.string.pref_title_hide_log_box),
                    summary = stringResource(R.string.pref_summary_hide_log_box),
                    checked = asBundle.hideDeviceLogs,
                    onCheckedChange = {
                        asBundle = asBundle.copy(
                            hideDeviceLogs = it,
                        )
                    },
                )
                Column(
                    modifier = Modifier.padding(vertical = UiSpacing.Large),
                    verticalArrangement = Arrangement.spacedBy(UiSpacing.ContentVertical),
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = UiSpacing.Large),
                        verticalArrangement = Arrangement.spacedBy(UiSpacing.Medium),
                    ) {
                        Text(
                            text = stringResource(R.string.pref_title_gamepad_device_name),
                            fontWeight = FontWeight.Medium,
                        )
                        SuperTextField(
                            value = gamepadDeviceNameInput,
                            onValueChange = { gamepadDeviceNameInput = it },
                            onFocusLost = {
                                if (gamepadDeviceNameInput == AppSettings.GAMEPAD_DEVICE_NAME.defaultValue)
                                    gamepadDeviceNameInput = ""
                                asBundle = asBundle.copy(
                                    gamepadDeviceName = gamepadDeviceNameInput
                                        .ifBlank { AppSettings.GAMEPAD_DEVICE_NAME.defaultValue },
                                )
                            },
                            label = AppSettings.GAMEPAD_DEVICE_NAME.defaultValue,
                            useLabelAsPlaceholder = true,
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
        }

        item {
            SectionSmallTitle("")
            Card {
                ArrowPreference(
                    title = stringResource(R.string.about_title),
                    summary = updateSummary,
                    onClick = {
                        haptic.contextClick()
                        navigator.push(RootScreen.About)
                    },
                )
            }
        }
    }

    ExportAdbKeyDialog(
        show = exportingKey != null,
        isPrivateKey = exportingKey == "private",
        onDismissRequest = { exportingKey = null },
        onDismissFinished = { exportingKey = null },
        onExportToClipboard = {
            val target = exportingKey
            scope.launch {
                runCatching {
                    withContext(Dispatchers.IO) {
                        if (target == "private") {
                            DirectAdbTransport.privateKey
                            DirectAdbTransport.getPrivateKeyPem()
                        } else {
                            DirectAdbTransport.publicKeyX509
                            DirectAdbTransport.getPublicKeyPem()
                        } ?: error("Key not available")
                    }
                }.onSuccess { pem ->
                    LocalInputService.setClipboardText(context, pem, sensitive = target == "private")
                    AppRuntime.snackbar(R.string.pref_adb_key_exported_clipboard)
                }.onFailure { e ->
                    AppRuntime.snackbar(
                        R.string.pref_adb_key_export_failed,
                        e.message ?: e.javaClass.simpleName,
                    )
                }
            }
        },
        onExportToFile = {
            if (exportingKey == "private") {
                exportPrivateKeyPicker.launch("adbkey")
            } else {
                exportPublicKeyPicker.launch("adbkey.pub")
            }
        },
    )

    OverlayDialog(
        show = showResetKeyConfirm,
        title = stringResource(R.string.pref_adb_key_reset_confirm_title),
        summary = stringResource(R.string.pref_adb_key_reset_confirm_summary),
        defaultWindowInsetsPadding = false,
        onDismissRequest = { showResetKeyConfirm = false },
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(UiSpacing.ContentHorizontal),
        ) {
            TextButton(
                text = stringResource(R.string.button_cancel),
                onClick = {
                    haptic.contextClick()
                    showResetKeyConfirm = false
                },
                modifier = Modifier.weight(1f),
            )
            TextButton(
                text = stringResource(R.string.button_confirm),
                onClick = {
                    haptic.confirm()
                    showResetKeyConfirm = false
                    scope.launch {
                        runCatching {
                            withContext(Dispatchers.IO) {
                                DirectAdbTransport.resetKeys()
                            }
                        }.onSuccess {
                            AppRuntime.snackbar(
                                if (it.removedImportedKey)
                                    R.string.pref_adb_key_removed
                                else
                                    R.string.pref_adb_key_reset,
                                it.fingerprint,
                            )
                        }.onFailure { e ->
                            AppRuntime.snackbar(
                                R.string.pref_adb_key_import_failed,
                                e.message ?: e.javaClass.simpleName,
                            )
                        }
                    }
                },
                modifier = Modifier.weight(1f),
                colors = ButtonDefaults.textButtonColorsPrimary(),
            )
        }
    }
}

@Composable
private fun ExportAdbKeyDialog(
    show: Boolean,
    isPrivateKey: Boolean,
    onDismissRequest: () -> Unit,
    onDismissFinished: () -> Unit,
    onExportToClipboard: () -> Unit,
    onExportToFile: () -> Unit,
) {
    val haptic = LocalHapticFeedback.current
    OverlayDialog(
        show = show,
        title = stringResource(R.string.pref_adb_key_export),
        summary = stringResource(
            if (isPrivateKey) R.string.pref_adb_key_export_private_summary
            else R.string.pref_adb_key_export_public_summary,
        ),
        defaultWindowInsetsPadding = false,
        onDismissRequest = onDismissRequest,
        onDismissFinished = onDismissFinished,
    ) {
        Spacer(Modifier.height(UiSpacing.ContentVertical * 2))
        Column(
            verticalArrangement = Arrangement.spacedBy(UiSpacing.ContentVertical),
        ) {
            TextButton(
                text = stringResource(R.string.pref_adb_key_export_to_clipboard),
                onClick = {
                    haptic.contextClick()
                    onExportToClipboard()
                    onDismissRequest()
                },
                modifier = Modifier.fillMaxWidth(),
            )
            TextButton(
                text = stringResource(R.string.pref_adb_key_export_to_file),
                onClick = {
                    haptic.contextClick()
                    onExportToFile()
                    onDismissRequest()
                },
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}
