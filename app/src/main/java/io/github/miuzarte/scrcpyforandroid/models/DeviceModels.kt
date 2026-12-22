package io.github.miuzarte.scrcpyforandroid.models

import android.content.Context
import android.net.ConnectivityManager
import android.net.wifi.WifiManager
import android.os.Parcelable
import io.github.miuzarte.scrcpyforandroid.constants.Defaults
import io.github.miuzarte.scrcpyforandroid.services.AppRuntime
import io.github.miuzarte.scrcpyforandroid.storage.ScrcpyOptions
import kotlinx.parcelize.Parcelize
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.net.Inet4Address

/**
 * 设备连接类型枚举
 */
enum class DeviceConnectionType {
    /** 无线 LAN 连接 */
    LAN,

    /** 有线 USB 连接 */
    USB
}

class DeviceShortcuts(val devices: List<DeviceShortcut>): List<DeviceShortcut> by devices {
    fun marshalToString(): String = DeviceShortcut.json.encodeToString(devices)

    companion object {
        fun unmarshalFrom(s: String): DeviceShortcuts {
            if (s.isBlank()) return DeviceShortcuts(emptyList())
            val trimmed = s.trim()
            if (trimmed.startsWith("[")) {
                return runCatching {
                    val list = DeviceShortcut.json.decodeFromString<List<DeviceShortcut>>(trimmed)
                        .map {
                            if (it.addresses.isEmpty()) it.copy(addresses = listOf(""))
                            else it
                        }
                    DeviceShortcuts(list)
                }.getOrDefault(DeviceShortcuts(emptyList()))
            }
            return unmarshalFromPipe(s)
        }

        private fun unmarshalFromPipe(s: String): DeviceShortcuts {
            var nextLegacyId = 1
            val list = s.lines()
                .mapNotNull { raw ->
                    val firstValue = raw.split("|", limit = 2)
                        .firstOrNull()
                        ?.trim()
                        .orEmpty()
                    if (firstValue.toIntOrNull() != null) {
                        unmarshalDeviceFromPipe(raw)
                    } else {
                        unmarshalDeviceFromPipe(
                            raw,
                            fallbackId = nextLegacyId.toString(),
                        ).also {
                            if (it != null) nextLegacyId++
                        }
                    }
                }
            return DeviceShortcuts(list)
        }

        private fun unmarshalDeviceFromPipe(
            s: String,
            fallbackId: String? = null,
        ): DeviceShortcut? {
            val parts = s.split("|")
            val idInData = parts.firstOrNull()
                ?.trim()
                ?.takeIf { it.toIntOrNull() != null }

            return if (idInData != null) {
                if (parts.size == 7) {
                    val name = parts[1].trim()
                    val host = parts[2].trim()
                    val port = parts[3].trim().toIntOrNull() ?: Defaults.ADB_PORT
                    val startScrcpyOnConnect = parts.getOrNull(4)?.trim() == "1"
                    val openFullscreenOnStart = startScrcpyOnConnect
                            && parts.getOrNull(5)?.trim() == "1"
                    val scrcpyProfileId = parts.getOrNull(6)
                        ?.trim()
                        ?.takeUnless { it.isNullOrBlank() }
                        ?: ScrcpyOptions.GLOBAL_PROFILE_ID

                    if (host.isNotBlank()) DeviceShortcut(
                        id = idInData,
                        name = name,
                        addresses = listOf("$host:$port"),
                        startScrcpyOnConnect = startScrcpyOnConnect,
                        openFullscreenOnStart = openFullscreenOnStart,
                        scrcpyProfileId = scrcpyProfileId,
                    )
                    else null
                } else null
            } else if (fallbackId != null && parts.size == 6) {
                val name = parts[0].trim()
                val host = parts[1].trim()
                val port = parts[2].trim().toIntOrNull() ?: Defaults.ADB_PORT
                val startScrcpyOnConnect = parts.getOrNull(3)?.trim() == "1"
                val openFullscreenOnStart = startScrcpyOnConnect
                        && parts.getOrNull(4)?.trim() == "1"
                val scrcpyProfileId = parts.getOrNull(5)
                    ?.trim()
                    ?.takeUnless { it.isNullOrBlank() }
                    ?: ScrcpyOptions.GLOBAL_PROFILE_ID

                if (host.isNotBlank()) DeviceShortcut(
                    id = fallbackId,
                    name = name,
                    addresses = listOf("$host:$port"),
                    startScrcpyOnConnect = startScrcpyOnConnect,
                    openFullscreenOnStart = openFullscreenOnStart,
                    scrcpyProfileId = scrcpyProfileId,
                )
                else null
            } else null
        }
    }

    private fun getIndex(id: String) = devices.indexOfFirst { it.id == id }
    private fun getIndex(host: String, port: Int) = devices.indexOfFirst {
        it.host == host && it.port == port
    }

    fun get(id: String) = devices.firstOrNull { it.id == id }
    fun get(host: String, port: Int) = devices.firstOrNull {
        it.host == host && it.port == port
    }

    fun update(
        id: String? = null,
        host: String? = null,
        port: Int? = null,
        name: String? = null,
        startScrcpyOnConnect: Boolean? = null,
        openFullscreenOnStart: Boolean? = null,
        scrcpyProfileId: String? = null,
        newPort: Int? = null,
        updateNameOnlyWhenEmpty: Boolean = false,
        addresses: List<String>? = null,
    ): DeviceShortcuts {
        val idx = if (id != null) getIndex(id)
        else if (host != null && port != null) getIndex(host, port)
        else -1

        if (idx < 0) return this
        val old = devices[idx]
        val updateById = id != null

        val updatedAddresses = when {
            // 地址列表是编辑器的完整快照, 必须整体写入 (备选地址不能在这里被丢掉)
            addresses != null -> addresses
                .map { it.trim() }
                .filter { it.isNotBlank() }
                .ifEmpty { listOf("") }

            updateById && host != null -> {
                // 只换主地址, 其余备选地址原样保留
                val p = port ?: old.port
                if (old.addresses.isEmpty()) listOf("$host:$p")
                else old.addresses.toMutableList().apply { this[0] = "$host:$p" }
            }

            updateById -> old.addresses

            newPort != null -> {
                old.addresses.map { addr ->
                    val parsed = ConnectionTarget.unmarshalFrom(addr)
                    if (parsed != null && parsed.host == host && parsed.port == port) {
                        // 根据连接类型生成正确的地址格式
                        when (parsed.connectionType) {
                            DeviceConnectionType.LAN -> "${parsed.host}:$newPort"
                            DeviceConnectionType.USB -> parsed.toString()  // USB 地址保持不变
                        }
                    } else addr
                }
            }

            else -> old.addresses
        }

        val updated = DeviceShortcut(
            id = old.id,
            name = when {
                name == null -> old.name
                updateNameOnlyWhenEmpty && old.name.isNotBlank() -> old.name
                else -> name
            },
            addresses = updatedAddresses,
            startScrcpyOnConnect = startScrcpyOnConnect ?: old.startScrcpyOnConnect,
            openFullscreenOnStart = openFullscreenOnStart ?: old.openFullscreenOnStart,
            scrcpyProfileId = scrcpyProfileId ?: old.scrcpyProfileId,
        )

        if (updated == old) return this

        val newList = devices.toMutableList()
            .apply {
                this[idx] = updated
            }
        return DeviceShortcuts(
            if ((updateById && (updated.addresses != old.addresses))
                || (newPort != null && newPort != old.port)
            )
                newList.distinctBy { it.id }
            else newList,
        )
    }

    fun upsert(
        shortcut: DeviceShortcut,
        index: Int? = null,
    ): DeviceShortcuts {
        val normalizedShortcut = normalizeId(shortcut)
        val existingById = getIndex(normalizedShortcut.id)
        val existingIdx = if (existingById >= 0) {
            existingById
        } else {
            getIndex(normalizedShortcut.host, normalizedShortcut.port)
        }
        val newList = devices.toMutableList()
        if (existingIdx >= 0) {
            val existingId = devices[existingIdx].id
            newList[existingIdx] = normalizedShortcut.copy(id = existingId)
        } else {
            if (index != null) newList.add(index, normalizedShortcut)
            else newList.add(normalizedShortcut)
        }
        return DeviceShortcuts(newList)
    }

    /**
     * 记录一次连接/配对得到的 LAN 地址: 同一 host 的条目只更新端口 (端口是临时的,
     * 且保留该条目的其它地址与用户配置), 没有该 host 的条目时新增一条
     */
    fun upsertByHost(host: String, port: Int): DeviceShortcuts {
        if (host.isBlank()) return this
        val idx = devices.indexOfFirst { it.matchesHost(host) }
        if (idx < 0) {
            val address = ConnectionTarget(host = host, port = port).toString()
            return upsert(DeviceShortcut(addresses = listOf(address)))
        }

        val old = devices[idx]
        val updatedAddresses = old.addresses.map { addr ->
            val parsed = ConnectionTarget.unmarshalFrom(addr)
            if (parsed != null &&
                parsed.host == host &&
                parsed.connectionType == DeviceConnectionType.LAN &&
                !ConnectionTarget.isSpecialAddress(addr)
            ) {
                ConnectionTarget(host = host, port = port).toString()
            } else {
                addr
            }
        }
        if (updatedAddresses == old.addresses) return this

        val newList = devices.toMutableList().apply {
            this[idx] = old.copy(addresses = updatedAddresses)
        }
        return DeviceShortcuts(newList)
    }

    /**
     * 按 host 定位条目并写回设备名: 端口是临时的, 用 (host, port) 定位时一旦端口不一致
     * 就会静默找不到条目 (`update` 直接返回原值), 名字写不进去
     */
    fun updateNameByHost(
        host: String,
        name: String,
        updateNameOnlyWhenEmpty: Boolean = false,
    ): DeviceShortcuts {
        if (host.isBlank()) return this
        val idx = devices.indexOfFirst { it.matchesHost(host) }
        if (idx < 0) return this

        val old = devices[idx]
        if (old.name == name) return this
        if (updateNameOnlyWhenEmpty && old.name.isNotBlank()) return this

        val newList = devices.toMutableList().apply {
            this[idx] = old.copy(name = name)
        }
        return DeviceShortcuts(newList)
    }

    private fun normalizeId(shortcut: DeviceShortcut): DeviceShortcut {
        if (shortcut.id.toIntOrNull() != null) return shortcut
        return shortcut.copy(id = nextId())
    }

    private fun nextId(): String {
        val maxId = devices.maxOfOrNull { it.id.toIntOrNull() ?: 0 } ?: 0
        return (maxId + 1).toString()
    }

    fun move(fromIndex: Int, toIndex: Int): DeviceShortcuts {
        if (fromIndex !in devices.indices || toIndex !in devices.indices) return this
        if (fromIndex == toIndex) return this
        val mutable = devices.toMutableList()
        val item = mutable.removeAt(fromIndex)
        val target = if (toIndex > fromIndex) toIndex - 1 else toIndex
        mutable.add(target, item)
        return DeviceShortcuts(mutable)
    }

    fun remove(id: String) = DeviceShortcuts(devices.filterNot { it.id == id })

    fun clear() = DeviceShortcuts(emptyList())

    fun copy(devices: List<DeviceShortcut> = this.devices): DeviceShortcuts =
        DeviceShortcuts(devices)
}

@Serializable
data class DeviceShortcut(
    val id: String = "",
    val name: String = "",
    val addresses: List<String> = listOf(""),
    val startScrcpyOnConnect: Boolean = false,
    val openFullscreenOnStart: Boolean = false,
    val scrcpyProfileId: String = ScrcpyOptions.GLOBAL_PROFILE_ID,
) {
    val host: String
        get() {
            val first = addresses.firstOrNull() ?: return ""
            return ConnectionTarget.unmarshalFrom(first)?.host ?: ""
        }

    val port: Int
        get() {
            val first = addresses.firstOrNull() ?: return Defaults.ADB_PORT
            return ConnectionTarget.unmarshalFrom(first)?.port ?: Defaults.ADB_PORT
        }

    fun matchesAddress(target: ConnectionTarget) = addresses.any { addr ->
        val ct = ConnectionTarget.unmarshalFrom(addr)
        ct != null && ct.host == target.host && ct.port == target.port
    }

    fun matchesHost(host: String) = addresses.any { addr ->
        ConnectionTarget.unmarshalFrom(addr)?.host == host
    }

    companion object {
        val json = Json { ignoreUnknownKeys = true }
    }
}

@Parcelize
data class ConnectionTarget(
    val host: String,
    val port: Int = Defaults.ADB_PORT,
    val deviceId: Int? = null,  // USB 设备 ID, LAN 连接时为 null
    val connectionType: DeviceConnectionType = DeviceConnectionType.LAN,
): Parcelable {
    /**
     * 输出连接目标的字符串表示
     * LAN 格式: host:port 或 [host]:port
     * USB 格式: usb:0x{VID}/0x{PID}#{deviceId}
     */
    override fun toString(): String = when (connectionType) {
        DeviceConnectionType.LAN -> {
            if (':' in host) "[$host]:$port"
            else "$host:$port"
        }

        DeviceConnectionType.USB -> {
            // USB 格式: usb:0x{VID}/0x{PID}#{deviceId}
            // host 存储 VID:PID 格式, deviceId 单独存储
            val devicePart = if (deviceId != null) "#$deviceId" else ""
            "usb:$host$devicePart"
        }
    }

    companion object {
        /**
         * 从字符串解析连接目标
         * 支持格式:
         * - LAN: host:port, [host]:port；host 为易控车机特殊地址 `*gateway*` 或
         *   `*netAddress*`+尾段（如 `*netAddress*.1`）时按当前 IPv4 网络解析，无网络或格式非法返回 null
         * - USB: usb:0x{VID}/0x{PID}#{deviceId}
         *
         * @param network 本机 IPv4 网络信息提供者（测试注入；默认读系统网络）
         */
        fun unmarshalFrom(
            s: String,
            network: () -> LocalIpv4Network? = ::androidIpv4Network,
        ): ConnectionTarget? {
            val input = s.trim()

            // 检测 USB 格式
            if (input.startsWith("usb:", ignoreCase = true)) {
                return parseUsbTarget(input)
            }

            // 解析 LAN 格式
            return parseLanTarget(input, network)
        }

        private const val GATEWAY_ADDRESS = "*gateway*"
        private const val NET_ADDRESS_PREFIX = "*netAddress*"

        private fun isSpecialHost(host: String): Boolean =
            host == GATEWAY_ADDRESS || host.startsWith(NET_ADDRESS_PREFIX)

        /** 易控车机特殊地址（区分大小写，仅字面 `*gateway*` / `*netAddress*` 前缀）。 */
        fun isSpecialAddress(input: String): Boolean {
            val host = input.trim().trimStart('[').substringBefore(']').substringBefore(':')
            return isSpecialHost(host)
        }

        /**
         * 保存设备地址时保留用户输入的特殊地址串（如 `*netAddress*.1:5555`），避免固化成静态 IP；
         * 普通 host:port 仍保存规范化后的 target。
         */
        fun storageAddress(input: String, target: ConnectionTarget): String {
            val trimmed = input.trim()
            return if (isSpecialAddress(trimmed)) trimmed else target.toString()
        }

        /**
         * 解析 USB 连接目标
         * 格式: usb:0x{VID}/0x{PID}#{deviceId}
         */
        private fun parseUsbTarget(input: String): ConnectionTarget? {
            // 移除 "usb:" 前缀
            val usbPart = input.substring(4)

            // 分离 deviceId 部分 (#后面的部分)
            val hashIndex = usbPart.indexOf('#')
            val vidPidPart: String
            val deviceId: Int?

            if (hashIndex >= 0) {
                vidPidPart = usbPart.substring(0, hashIndex)
                deviceId = usbPart.substring(hashIndex + 1).toIntOrNull()
            } else {
                vidPidPart = usbPart
                deviceId = null
            }

            // 验证 VID/PID 格式 (0x{VID}/0x{PID})
            if (!vidPidPart.matches(Regex("^0x[0-9A-Fa-f]{4}/0x[0-9A-Fa-f]{4}$"))) {
                return null
            }

            return ConnectionTarget(
                host = vidPidPart,  // 存储 VID:PID 格式
                port = 0,  // USB 连接不使用端口
                deviceId = deviceId,
                connectionType = DeviceConnectionType.USB,
            )
        }

        /**
         * 解析 LAN 连接目标
         * 格式: host:port, [host]:port
         */
        private fun parseLanTarget(input: String, network: () -> LocalIpv4Network?): ConnectionTarget? {
            val host: String
            val port: Int

            if (input.startsWith('[')) {
                val closeBracket = input.indexOf(']')
                if (closeBracket < 1) return null
                host = input.substring(1, closeBracket)
                port = if (input.length > closeBracket + 1 && input[closeBracket + 1] == ':')
                    input.substring(closeBracket + 2).toIntOrNull() ?: Defaults.ADB_PORT
                else
                    Defaults.ADB_PORT
            } else {
                val colonCount = input.count { it == ':' }
                if (colonCount > 1) {
                    host = input
                    port = Defaults.ADB_PORT
                } else {
                    val parts = input.split(":", limit = 2)
                    host = parts[0].trim()
                    port = if (parts.size >= 2)
                        parts[1].trim().toIntOrNull() ?: Defaults.ADB_PORT
                    else
                        Defaults.ADB_PORT
                }
            }

            val resolvedHost = if (!isSpecialHost(host)) host else resolveSpecialHost(host, network) ?: return null

            return ConnectionTarget(
                host = resolvedHost,
                port = port,
                deviceId = null,
                connectionType = DeviceConnectionType.LAN,
            )
        }

        private fun resolveSpecialHost(
            host: String,
            network: () -> LocalIpv4Network?,
        ): String? {
            val local = network() ?: return null
            val resolved = if (host == GATEWAY_ADDRESS) {
                local.gateway
            } else {
                val tail = host.removePrefix(NET_ADDRESS_PREFIX)
                if (!tail.startsWith('.')) return null
                val tailOctets = tail.substring(1).split('.')
                if (tailOctets.size > 3 || tailOctets.any { parseOctet(it) == null }) return null
                val octets = local.ipv4.split('.').map { parseOctet(it) ?: return null }
                if (octets.size != 4) return null
                val prefixLength = local.prefixLength.coerceIn(0, 32)
                val fullOctets = prefixLength / 8
                val partialBits = prefixLength % 8
                val baseOctets = octets.take(fullOctets) +
                    if (partialBits > 0) listOf(octets[fullOctets] and (0xff shl (8 - partialBits)))
                    else emptyList()
                if (baseOctets.size + tailOctets.size > 4) return null
                val zeros = List(4 - baseOctets.size - tailOctets.size) { "0" }
                (baseOctets.map(Int::toString) + zeros + tailOctets).joinToString(".")
            }
            return resolved.takeIf(::isValidIpv4)
        }

        private fun parseOctet(part: String): Int? =
            if (part.isNotEmpty() && (part.length == 1 || !part.startsWith('0')) && part.all(Char::isDigit)) {
                part.toIntOrNull()?.takeIf { it in 0..255 }
            } else {
                null
            }

        private fun isValidIpv4(value: String): Boolean {
            val parts = value.split('.')
            return parts.size == 4 && parts.all { parseOctet(it) != null }
        }
    }
}

/** 本机当前 IPv4 网络信息（网关、地址、前缀长度）；无网络/无权限/未初始化 ⇒ null。 */
data class LocalIpv4Network(
    val gateway: String,
    val ipv4: String,
    val prefixLength: Int,
)

private fun androidIpv4Network(): LocalIpv4Network? = runCatching {
    val context = AppRuntime.context.applicationContext
    val connectivity = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
    val linkProperties = connectivity?.activeNetwork?.let { connectivity.getLinkProperties(it) }
    val gateway = linkProperties?.routes
        ?.firstOrNull { it.isDefaultRoute && it.gateway is Inet4Address }
        ?.gateway?.hostAddress
        ?.takeUnless { it == "0.0.0.0" }
    val linkAddress = linkProperties?.linkAddresses?.firstOrNull { it.address is Inet4Address }
    if (gateway != null && linkAddress != null) {
        return@runCatching LocalIpv4Network(
            gateway = gateway,
            ipv4 = linkAddress.address.hostAddress ?: return@runCatching null,
            prefixLength = linkAddress.prefixLength,
        )
    }
    wifiDhcpNetwork(context)
}.getOrNull()

@Suppress("DEPRECATION")
private fun wifiDhcpNetwork(context: Context): LocalIpv4Network? {
    val wifi = context.getSystemService(Context.WIFI_SERVICE) as? WifiManager ?: return null
    val dhcp = wifi.dhcpInfo ?: return null
    val gateway = dhcp.gateway
    val ip = dhcp.ipAddress
    if (gateway == 0 || ip == 0) return null
    // ponytail: netmask 不可靠时按易控车机同款八位段比较兜底，非八位段前缀只能靠 netmask
    val prefixLength = when {
        dhcp.netmask != 0 -> Integer.bitCount(dhcp.netmask)
        ((gateway shr 8) and 0xff) == ((ip shr 8) and 0xff) -> 24
        ((gateway shr 16) and 0xff) == ((ip shr 16) and 0xff) -> 16
        else -> 8
    }
    return LocalIpv4Network(
        gateway = decodeIntToIp(gateway),
        ipv4 = decodeIntToIp(ip),
        prefixLength = prefixLength,
    )
}

private fun decodeIntToIp(ip: Int): String =
    "${ip and 0xff}.${(ip shr 8) and 0xff}.${(ip shr 16) and 0xff}.${(ip shr 24) and 0xff}"
