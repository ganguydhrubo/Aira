package com.ganguydhrubo.aira.core.workspace

import java.io.File
import java.nio.file.Files

/** The model sees only paths inside the sandbox; here they are normalised and checked for going out of bounds. */
object SandboxPaths {
    const val WORKSPACE = "/workspace"
    const val SKILLS = "/opt/aira/skills"
    /** The MCP package cache shared by all workspaces and writable by the sandbox (written by commands only through a bind mount, and not shared through the bridge of normalize/isWritable). */
    const val MCP_CACHE = "/opt/aira/mcp-cache"

    /** A single file name: contains no path separator, control character, format character (direction overrides, zero-width and so on, which can make the shown name differ from the real one) or line/paragraph separator. */
    fun plainName(n: String): Boolean =
        n.isNotEmpty() && '/' !in n && '\\' !in n && n != "." && n != ".." &&
            n.codePoints().noneMatch(::hiddenChar)

    /** Control characters, format characters (Cf) and U+2028/U+2029. */
    fun hiddenChar(cp: Int): Boolean =
        Character.isISOControl(cp) || Character.getType(cp) == Character.FORMAT.toInt() || cp == 0x2028 || cp == 0x2029

    /** A relative path is based on [cwd]; after normalisation, returns null if it is not under [WORKSPACE] or [SKILLS]. */
    fun normalize(path: String, cwd: String = WORKSPACE): String? {
        if (path.isEmpty() || '\u0000' in path) return null
        val parts = ArrayDeque<String>()
        for (seg in (if (path.startsWith("/")) path else "$cwd/$path").split('/')) when (seg) {
            "", "." -> Unit
            ".." -> parts.removeLastOrNull() ?: return null
            else -> parts.addLast(seg)
        }
        val n = "/" + parts.joinToString("/")
        return n.takeIf { under(it, WORKSPACE) || under(it, SKILLS) }
    }

    /** Only the workspace is writable; the skills directory is read-only. */
    fun isWritable(normalized: String): Boolean = under(normalized, WORKSPACE)

    /**
     * [sandboxRel] under [root]; symbolic links are checked segment by segment: any that point outside [root] or whose target does not exist (where a write would land cannot be seen) give null,
     * and the final canonicalFile must also still be under [root].
     */
    fun resolveHost(root: File, sandboxRel: String): File? {
        val base = root.canonicalFile
        var cur = base
        for (seg in sandboxRel.split('/')) {
            if (seg.isEmpty() || seg == ".") continue
            if (seg == "..") return null
            cur = File(cur, seg)
            val p = cur.toPath()
            if (Files.isSymbolicLink(p)) {
                if (!Files.exists(p)) return null
                cur = cur.canonicalFile
                if (!inside(cur, base)) return null
            }
        }
        return cur.canonicalFile.takeIf { inside(it, base) }
    }

    private fun under(p: String, root: String) = p == root || p.startsWith("$root/")
    private fun inside(f: File, base: File) = f == base || f.path.startsWith(base.path + File.separator)
}
