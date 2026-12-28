package com.example.ui.components

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.ui.theme.JetBrainsMonoFamily
import com.example.ui.theme.OcError
import com.example.ui.theme.OcHackBorder
import com.example.ui.theme.OcHackGreen
import com.example.ui.theme.OcMuted
import kotlinx.coroutines.delay
import kotlin.random.Random

private class GhostShellGenerator {
    private val hosts = listOf("mainframe", "gateway-7", "nexus-core", "vault-02", "relay-x", "darknode")
    private val dirs = listOf(
        "/srv/vault", "/opt/ghost", "/var/lib/nexus",
        "/mnt/archive", "/home/admin/.ssh", "/etc/shadow.d", "/root/.cache/tunnel",
    )
    private val files = listOf(
        "keystore.enc", "passwd.shadow.bak", "ledger_q3.db", "blackbox.log",
        "node_map.json", "payload.bin", "tunnel.cfg", "creds.vault", "cluster.key", "audit_trail.log",
    )
    private val glyphChars = ".:#@%&*x01=+"
    private var host = hosts.random()
    private var cwd = "/"
    private var lastScene = -1

    private fun hx(n: Int): String = (0 until n).joinToString("") { Random.nextInt(16).toString(16) }
    private fun ip(): String = "10.${Random.nextInt(255)}.${Random.nextInt(255)}.${1 + Random.nextInt(253)}"
    private fun run(cmd: String, out: String = ""): String =
        "root@$host:$cwd# $cmd\n" + if (out.isNotEmpty()) "$out\n" else ""

    private fun bar(p: Int): String {
        val filled = p / 5
        return "[" + "#".repeat(filled) + ".".repeat(20 - filled) + "] " + "$p%".padEnd(5)
    }

    private fun hexRows(rows: Int): String = (0 until rows).joinToString("\n") { row ->
        val addr = (row * 16).toString(16).padStart(8, '0')
        val blocks = (0 until 8).joinToString(" ") { hx(4) }
        val ascii = (0 until 16).joinToString("") { glyphChars.random().toString() }
        "$addr: $blocks  $ascii"
    }

    fun reset(): String {
        host = hosts.random()
        cwd = "/"
        lastScene = -1
        return "[ghostshell v4.2] establishing encrypted tunnel ...\n" +
            "[*] routing through 3 proxy nodes ...... OK\n" +
            "[*] randomizing session id ........... OK\n" +
            "[*] handshake ........................ OK\n" +
            "[+] connected to $host as root\n\n"
    }

    fun next(): String {
        var idx: Int
        do {
            idx = Random.nextInt(6)
        } while (idx == lastScene)
        lastScene = idx
        return when (idx) {
            0 -> {
                val d = dirs.random()
                val fs = files.shuffled().take(4)
                val lsOut = "total ${8 * fs.size}\ndrwxr-xr-x  3 root root  4096 Nov 28 09:21 .\n" +
                    fs.joinToString("\n") { "-rw-------  1 root root ${400 + Random.nextInt(90000)} Nov 28 09:21 $it" }
                val cdLine = run("cd $d")
                cwd = d
                cdLine + run("ls -la", lsOut) + run("cat ${fs[0]} | xxd | head -5", hexRows(5))
            }
            1 -> {
                val target = ip()
                val ports = listOf("22/tcp" to "ssh", "80/tcp" to "http", "443/tcp" to "https", "5432/tcp" to "postgresql", "6379/tcp" to "redis")
                    .shuffled().take(4)
                val scanOut = "Starting scan of $target ...\nHost is up (0.012s latency).\nPORT       STATE  SERVICE\n" +
                    ports.joinToString("\n") { "${it.first.padEnd(11)}open   ${it.second}" } +
                    "\n\n[!] weak auth module detected (NX-${1000 + Random.nextInt(9000)})"
                run("nmap -sS -T4 $target", scanOut) +
                    run("./exploit --target $target --payload shell.bin", "[*] injecting payload ........ OK\n[*] spawning shell .......... OK\n[+] session ${hx(8)} opened") +
                    "\u0001"
            }
            2 -> {
                val header = run("./bruteforce --target auth.$host --wordlist words.lst --threads 64", "[*] loading wordlist ... ${100000 + Random.nextInt(900000)} entries")
                val prog = listOf(8, 19, 33, 47, 62, 78, 91, 100).joinToString("\n") { bar(it) + hx(12) }
                header + prog + "\n[+] KEY FOUND: ${hx(32).uppercase()}\n\u0001"
            }
            3 -> {
                val f = files.random()
                val mb = 100 + Random.nextInt(900)
                val prog = listOf(25, 52, 77, 100).joinToString("\n") { p ->
                    "${f.padEnd(22)} ${"$p%".padEnd(5)} ${"${mb * p / 100}MB".padEnd(8)} ${5 + Random.nextInt(40)}.${Random.nextInt(10)}MB/s"
                }
                run("scp -r $f ghost@${ip()}:/drop") + prog + "\n[+] transfer complete, $mb MB\n"
            }
            4 -> {
                val f = files.random()
                run("openssl enc -d -aes-256-cbc -in $f -out $f.dec", "bad decrypt") +
                    run("./keygen --recover $f", "[*] recovering key schedule ... ${hx(16)}\n[+] key recovered") +
                    run("head -3 $f.dec", "USER=admin\nTOKEN=${hx(40)}\nNODE=${ip()}") + "\u0001"
            }
            else -> {
                val pid = 1000 + Random.nextInt(8000)
                run("ps aux | grep -i watchdog", "root  $pid  0.3  1.2  48212  9120 ?  Ssl  09:21  watchdogd --monitor") +
                    run("kill -9 $pid") +
                    run("systemctl stop firewall-guard", "[ OK ] stopped firewall-guard.service") + "\u0001"
            }
        } + "\n"
    }
}

@Composable
fun HackModeOverlay(
    onExit: () -> Unit,
) {
    BackHandler { onExit() }

    val generator = remember { GhostShellGenerator() }
    var output by remember { mutableStateOf("") }
    var pendingBuf by remember { mutableStateOf("") }
    var autoMode by remember { mutableStateOf(true) }
    var bannerText by remember { mutableStateOf<String?>(null) }
    var bannerBad by remember { mutableStateOf(false) }
    var cursorVisible by remember { mutableStateOf(true) }

    fun pumpChars(count: Int) {
        val sb = StringBuilder(output)
        var left = count
        while (left-- > 0) {
            if (pendingBuf.isEmpty()) pendingBuf = generator.next()
            val ch = pendingBuf[0]
            pendingBuf = pendingBuf.substring(1)
            if (ch == '\u0001') {
                val isBad = Random.nextFloat() < 0.12f
                bannerBad = isBad
                bannerText = if (isBad) {
                    listOf("ACCESS DENIED", "INTRUSION DETECTED — REROUTING").random()
                } else {
                    listOf("ACCESS GRANTED", "ROOT SHELL OBTAINED", "FIREWALL BYPASSED", "ENCRYPTION BROKEN").random()
                }
                continue
            }
            sb.append(ch)
        }
        val full = sb.toString()
        output = if (full.length > 5000) full.takeLast(4200) else full
    }

    LaunchedEffect(Unit) {
        pendingBuf = generator.reset()
        pumpChars(180)
    }

    LaunchedEffect(autoMode) {
        while (autoMode) {
            pumpChars(3)
            delay(30L)
        }
    }

    LaunchedEffect(bannerText) {
        if (bannerText != null) {
            delay(1300L)
            bannerText = null
        }
    }

    LaunchedEffect(Unit) {
        while (true) {
            delay(500L)
            cursorVisible = !cursorVisible
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .statusBarsPadding()
            .navigationBarsPadding()
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            ) {
                pumpChars(24)
            },
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Top bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .border(BorderStroke(1.dp, OcHackBorder))
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "GHOSTSHELL v4.2",
                        color = OcHackGreen,
                        fontFamily = JetBrainsMonoFamily,
                        fontWeight = FontWeight.Bold,
                        fontSize = 13.sp,
                    )
                    Text(
                        text = "tap screen to burst · offline fiction",
                        color = OcMuted,
                        fontFamily = JetBrainsMonoFamily,
                        fontSize = 11.sp,
                    )
                }
                Surface(
                    onClick = { autoMode = !autoMode },
                    color = Color.Transparent,
                    border = BorderStroke(1.dp, OcHackBorder),
                    shape = RoundedCornerShape(6.dp),
                    modifier = Modifier.minimumInteractiveComponentSize(),
                ) {
                    Text(
                        text = "[ AUTO: ${if (autoMode) "ON" else "OFF"} ]",
                        color = OcHackGreen,
                        fontFamily = JetBrainsMonoFamily,
                        fontSize = 11.sp,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                    )
                }
                Surface(
                    onClick = onExit,
                    color = Color.Transparent,
                    border = BorderStroke(1.dp, OcHackBorder),
                    shape = RoundedCornerShape(6.dp),
                    modifier = Modifier.minimumInteractiveComponentSize(),
                ) {
                    Text(
                        text = "[ EXIT ]",
                        color = OcHackGreen,
                        fontFamily = JetBrainsMonoFamily,
                        fontSize = 11.sp,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                    )
                }
            }

            // Output area anchored at bottom
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(14.dp),
                contentAlignment = Alignment.BottomStart,
            ) {
                Text(
                    text = output + if (cursorVisible) "█" else " ",
                    color = OcHackGreen,
                    fontFamily = JetBrainsMonoFamily,
                    fontSize = 13.sp,
                    lineHeight = 19.sp,
                )
            }
        }

        val banner = bannerText
        if (banner != null) {
            val bColor = if (bannerBad) OcError else OcHackGreen
            Box(
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(20.dp)
                    .background(Color.Black.copy(alpha = 0.92f))
                    .border(2.dp, bColor)
                    .padding(horizontal = 24.dp, vertical = 16.dp),
            ) {
                Text(
                    text = banner,
                    color = bColor,
                    fontFamily = JetBrainsMonoFamily,
                    fontWeight = FontWeight.Bold,
                    fontSize = 20.sp,
                    letterSpacing = 2.sp,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}
