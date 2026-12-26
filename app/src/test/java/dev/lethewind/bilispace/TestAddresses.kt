package dev.lethewind.bilispace

import java.net.Inet4Address
import java.net.InetAddress

/** Build fixtures from octets without hostname resolution, even on IPv6-first hosts. */
internal fun testIpv4(a: Int, b: Int, c: Int, d: Int): Inet4Address =
    InetAddress.getByAddress(byteArrayOf(a.toByte(), b.toByte(), c.toByte(), d.toByte())) as Inet4Address

internal val loopbackV4 = testIpv4(127, 0, 0, 1)
