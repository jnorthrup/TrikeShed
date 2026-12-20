@file:OptIn(ExperimentalForeignApi::class, ExperimentalNativeApi::class)

package borg.trikeshed.host

import borg.trikeshed.lib.*
import borg.trikeshed.userspace.nio.channels.*
import kotlinx.cinterop.*
import platform.linux.RB_POWER_OFF
import platform.linux.mount
import platform.linux.reboot
import platform.posix.*
import kotlin.experimental.ExperimentalNativeApi
import kotlin.system.exitProcess

/** Mounts [type] on [path], creating it, unless something is mounted there already: a mount point is on another device than `/`. */
fun mountMissing(type: String, path: String): Unit = memScoped {
    mkdir(path, 0b111_101_101.convert())
    val root = alloc<stat>()
    val at = alloc<stat>()
    if (stat("/", root.ptr) == 0 && stat(path, at.ptr) == 0 && root.st_dev != at.st_dev) return@memScoped
    if (mount(type, path, type, 0.convert(), null) != 0) stderr.put("init: mount $type on $path: errno $errno\n")
}

/** One interface or route request; a refusal is one line on stderr naming [step] and errno, and the init carries on. */
fun control(fd: Int, step: String, request: Int, argument: CPointer<*>): Boolean =
    (ioctl(fd, request.toULong(), argument) == 0).also { if (!it) stderr.put("init: $step: errno $errno\n") }

/** A zeroed interface request naming [device]. */
fun NativePlacement.interfaceRequest(device: String): ifreq = alloc<ifreq>().also {
    memset(it.ptr, 0, sizeOf<ifreq>().convert())
    strncpy(it.ifr_ifrn.ifrn_name, device, (IFNAMSIZ - 1).convert())
}

/** [address] as the AF_INET socket address of a zeroed interface or route request. */
fun sockaddr.put(address: Ipv4) {
    val inet = reinterpret<sockaddr_in>()
    inet.sin_family = AF_INET.convert()
    address.usePinned { memcpy(inet.sin_addr.ptr, it.addressOf(0), 4.convert()) }
}

/** `ip link set <device> up`: the flags of [device] with IFF_UP added, where it is not up already. */
fun NativePlacement.linkUp(fd: Int, device: String): Boolean {
    val request = interfaceRequest(device)
    if (!control(fd, "$device flags", SIOCGIFFLAGS, request.ptr)) return false
    val flags = request.ifr_ifru.ifru_flags.toInt()
    if (flags and IFF_UP.convert<Int>() != 0) return true
    request.ifr_ifru.ifru_flags = (flags or IFF_UP.convert<Int>()).toShort()
    return control(fd, "$device up", SIOCSIFFLAGS, request.ptr)
}

/** field = { any char but ':' }      one field of the kernel's `ip=` parameter: a slice of the input, possibly empty */
fun CharSeries.field(): Series<Char> {
    val start = pos
    while (hasRemaining && this[pos] != ':') pos++
    return this[start j pos]
}

/**
 * The kernel's own `ip=` parameter (Documentation/admin-guide/nfs/nfsroot.rst), which a kernel without CONFIG_IP_PNP
 * hands to its init's environment untouched:
 *
 *     ip = [client] ':' [server] ':' [gateway] ':' [netmask] ':' hostname ':' device [ ':' autoconf ... ]  |  autoconf
 *
 * The static form only (autoconf empty, `off` or `none`), with client, netmask and device given: the address and the
 * netmask go on the device, the device comes up, and the default route goes through the gateway when there is one,
 * as the kernel's own `ic_setup_routes` adds it: destination, mask, gateway and flags, no device named, so the kernel
 * refuses a gateway that is not on the client's network.
 */
fun NativePlacement.ipParameter(fd: Int, parameter: String) {
    val text = CharSeries(parameter)
    val client = text.ipv4()
    val separated = text.consume(':')
    if (separated) text.ipv4() // server: the NFS root's, no interface's
    val gateway = if (text.consume(':')) text.ipv4() else null
    val netmask = if (text.consume(':')) text.ipv4() else null
    if (text.consume(':')) text.field() // hostname
    val device = if (text.consume(':')) text.field().asString() else ""
    val autoconf = if (!separated || text.consume(':')) text.field().asString() else ""
    if (autoconf !in s_["", "off", "none"]) return stderr.put("init: ip=: the static form only; there is no DHCP client here\n")
    if (client == null && !separated) return
    if (client == null || netmask == null || device.isEmpty())
        return stderr.put("init: ip=: the static form needs a client address, a netmask and a device\n")
    val request = interfaceRequest(device)
    request.ifr_ifru.ifru_addr.put(client)
    if (!control(fd, "$device address", SIOCSIFADDR, request.ptr)) return
    request.ifr_ifru.ifru_netmask.put(netmask)
    if (!control(fd, "$device netmask", SIOCSIFNETMASK, request.ptr) || !linkUp(fd, device) || gateway == null) return
    val route = alloc<rtentry>()
    memset(route.ptr, 0, sizeOf<rtentry>().convert())
    route.rt_dst.put(Ipv4(4))
    route.rt_genmask.put(Ipv4(4))
    route.rt_gateway.put(gateway)
    route.rt_flags = (RTF_UP or RTF_GATEWAY).convert()
    control(fd, "default route", SIOCADDRT, route.ptr)
}

/** The interfaces of the machine this process is the init of: loopback up, then what `ip=` in the environment asks. */
fun interfaces(): Unit = memScoped {
    val fd = socket(AF_INET, SOCK_DGRAM.convert(), 0)
    if (fd < 0) return@memScoped stderr.put("init: socket: errno $errno\n")
    linkUp(fd, "lo")
    getenv("ip")?.toKString()?.let { ipParameter(fd, it) }
    close(fd)
}

/**
 * The host as a Linux machine's init: `entryPoint = "borg.trikeshed.host.initMain"`. Under any other process id it is
 * [hostMain]. As process 1 it mounts proc, sysfs and devtmpfs where they are missing, brings the loopback interface up,
 * gives a device the static address of the kernel's `ip=` parameter where the kernel left that to its init
 * ([ipParameter]), runs the lines, then syncs and powers the machine off with reboot(2), because the kernel panics when
 * its init ends.
 * Where the kernel refuses - process 1 of a container has no CAP_SYS_BOOT - the process ends with the session's last
 * code, which ends the container. An exception no thread handled is one line on stderr, not the end of process 1.
 *
 * A fuller init would also reap the orphans it inherits (SIGCHLD, waitpid), answer signals (SIGTERM, SIGINT from
 * ctrl-alt-del, SIGPWR), configure the network beyond one static address (DHCP, more routes, a resolver), hold a
 * session on each console, and unmount what it mounted before the power goes. None of that is here.
 */
fun initMain(args: Array<String>) {
    if (getpid() != 1) return hostMain(args)
    setUnhandledExceptionHook { failure -> stderr.put("init: unhandled: ${printable(failure)}\n") }
    val code = try {
        mountMissing("proc", "/proc")
        mountMissing("sysfs", "/sys")
        mountMissing("devtmpfs", "/dev")
        interfaces()
        hostLines(args)
    } catch (failure: Throwable) {
        stderr.put("init: ${printable(failure)}\n")
        1
    }
    sync()
    reboot(RB_POWER_OFF.convert())
    // Reached only where the kernel refused to power off.
    exitProcess(code)
}
