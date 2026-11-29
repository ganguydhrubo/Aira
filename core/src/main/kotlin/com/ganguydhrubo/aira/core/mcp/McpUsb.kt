package com.ganguydhrubo.aira.core.mcp

import com.ganguydhrubo.aira.core.remote.RemoteAccess
import kotlinx.serialization.json.Json
import com.ganguydhrubo.aira.core.remote.RemoteTaskApi
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/**
 * The computer connection over USB: the computer opens it with adb, it listens only on the local loopback, and the computer connects in through `adb forward`.
 * This holds the agreement with the computer: the contents of the connection info file and the script that runs on the computer. They use only commands present in stock Android sh and toybox.
 */
object McpUsb {
    /** The connection info file name, placed in the App's external files directory: from Android 11 other Apps cannot read it, and the computer reads it as the shell identity over USB debugging. */
    const val INFO_FILE = "mcp-usb.json"

    /** The name of the script file run on the computer, kept together with the "start from computer" script. */
    const val SCRIPT = "connect-computer.sh"

    private val pretty = Json { prettyPrint = true }

    /**
     * Connection info: the address and request headers the MCP client on the computer must fill in, plus the port forwarding that must be run first.
     * [boot] is the number of this boot (the same as what `settings get global boot_count` reads in the shell), and the script uses it to tell that this is not an old file left over from the last boot.
     */
    fun info(port: Int, token: String, boot: String): String = pretty.encodeToString(
        kotlinx.serialization.json.JsonObject.serializer(),
        buildJsonObject {
            put("api_version", 1)
            put("api_url", "http://127.0.0.1:$port${RemoteTaskApi.ROOT}")
            put("transport", "streamable-http")
            put("url", "http://127.0.0.1:$port${McpRpc.PATH}")
            putJsonObject("headers") { put("Authorization", "Bearer $token") }
            put("token", token)
            put("port", port)
            put("forward", forward(port))
            put("boot", boot)
        },
    ) + "\n"

    /** The command on the computer that forwards a local port to the phone's loopback port; it must be run again after the cable is unplugged and replugged. */
    fun forward(port: Int) = "adb forward tcp:$port tcp:$port"

    /**
     * The script the computer runs over USB debugging (`adb shell sh <scriptPath>`, with `off` added at the end when turning it off). It carries no passphrase or token, and can be left in place permanently.
     * Turn on: first run the "start from computer" script [helperScript] once (start the phone helper if it is not there, say a word if it is),
     * then start Aira's foreground service [component] with action [onAction] as the shell identity, wait until the connection info file [infoPath] for this boot is written, and print it.
     * Turn off: start the same service with action [offAction], and wait until the connection info file is deleted (the token is invalidated with it).
     * It does not run when not the shell identity: the service accepts only callers holding shell-level permission, and an ordinary App cannot start it.
     */
    fun script(scriptPath: String, helperScript: String, infoPath: String, component: String, onAction: String, offAction: String, port: Int): String {
        val again = "adb shell sh $scriptPath"
        return """
            |#!/system/bin/sh
            |# Written by Aira. Lets AI tools on a computer use Aira over USB: $again   (turn off: $again off)
            |if [ "${'$'}(id -u)" != "2000" ]; then
            |  echo "Run this from a computer over USB: $again"
            |  exit 1
            |fi
            |info=${quote(infoPath)}
            |if [ "${'$'}1" = "off" ]; then
            |  out=${'$'}(am start-foreground-service -n ${quote(component)} -a ${quote(offAction)} 2>&1)
            |  case "${'$'}out" in *rror*|*xception*) echo "${'$'}out"; exit 1 ;; esac
            |  i=0
            |  while [ -f "${'$'}info" ]; do
            |    i=${'$'}((i + 1))
            |    if [ ${'$'}i -gt 10 ]; then echo "Aira did not confirm. Open Aira > Settings > Computer access (MCP) and turn off USB there."; exit 1; fi
            |    sleep 1
            |  done
            |  echo "Computer access over USB is off. The old token no longer works."
            |  exit 0
            |fi
            |if [ -f ${quote(helperScript)} ]; then
            |  sh ${quote(helperScript)} || echo "Phone control is not ready yet; tasks that operate apps wait until it is."
            |fi
            |boot=${'$'}(settings get global boot_count 2>/dev/null)
            |out=${'$'}(am start-foreground-service -n ${quote(component)} -a ${quote(onAction)} 2>&1)
            |case "${'$'}out" in *rror*|*xception*) echo "${'$'}out"; echo "Is Aira installed and up to date?"; exit 1 ;; esac
            |i=0
            |until grep -q "\"boot\": *\"${'$'}boot\"" "${'$'}info" 2>/dev/null; do
            |  i=${'$'}((i + 1))
            |  if [ ${'$'}i -gt 15 ]; then echo "Aira did not open the connection. Open Aira > Settings > Computer access (MCP) to see why, then run this again."; exit 1; fi
            |  sleep 1
            |done
            |echo "Computer access over USB is on. On the computer, run: ${forward(port)}"
            |echo "Then add this MCP server (Streamable HTTP) to your AI tool:"
            |cat "${'$'}info"
            |""".trimMargin()
    }

    private fun quote(s: String) = "'" + s.replace("'", "'\\''") + "'"
}
