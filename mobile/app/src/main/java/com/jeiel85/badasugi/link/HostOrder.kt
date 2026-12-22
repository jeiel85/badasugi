package com.jeiel85.badasugi.link

import java.net.Inet4Address
import java.net.NetworkInterface

/**
 * PC 주소를 어떤 순서로 시도할지. 마지막에 됐던 주소 → 휴대폰과 같은 대역(/24) → 나머지(QR 순서).
 * 지금 PC 는 Tailscale 주소만 알리지만, 그렇게 바뀌기 전에 등록한 PC 는 같은 Wi-Fi 주소도 함께 들고 있어 이 순서가 필요하다.
 */
object HostOrder {
    fun order(hosts: List<String>, localIps: List<String>, last: String?): List<String> {
        val prefixes = localIps.mapNotNull(::prefix24).toSet()
        val rest = hosts.distinct().sortedBy { h -> if (prefix24(h) in prefixes) 0 else 1 } // 안정 정렬 — 같은 순위는 QR 순서
        return if (last != null && last in rest) listOf(last) + (rest - last) else rest
    }

    /** PC 가 알려 준 주소에서 Tailscale 주소(100.64.0.0/10)만 — PC 가 알리는 것은 이것뿐이다 */
    fun reported(hosts: List<String>): List<String> = hosts.map { it.trim() }.filter { h ->
        prefix24(h) != null && h.split('.').let { it[0] == "100" && it[1].toInt() in 64..127 }
    }.distinct().take(8)

    /**
     * 적어 둔 주소를 PC 가 알려 준 것으로 바꾼다. 마지막에 됐던 주소는 남긴다 — 새 주소가 휴대폰에서 닿지 않아도
     * 길을 잃지 않게. PC 가 알려 줄 주소가 없으면(Tailscale 이 꺼짐 · 예전 PC) 그대로
     */
    fun refreshed(current: List<String>, reported: List<String>, last: String?): List<String> {
        val now = reported(reported).ifEmpty { return current }
        return if (last != null && last in current && last !in now) now + last else now
    }

    internal fun prefix24(ip: String): String? {
        val parts = ip.split('.')
        if (parts.size != 4 || parts.any { p -> p.toIntOrNull()?.let { it in 0..255 } != true }) return null
        return parts.take(3).joinToString(".")
    }

    /** 이 휴대폰의 IPv4 주소들 (루프백 제외) */
    fun localIpv4(): List<String> = runCatching {
        NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback }
            .flatMap { it.inetAddresses.toList() }
            .filterIsInstance<Inet4Address>()
            .mapNotNull { it.hostAddress }
    }.getOrDefault(emptyList())
}
