package t.mma.hooks.items.chatinputmenu

import bsh.Interpreter
import java.io.File

/** Executes only the supplied pure compatibility rewrite, never the payload. */
fun main(args: Array<String>) {
    val assets = File(args[0])
    val patcher = Interpreter()
    patcher.eval(File(assets, "sound_tools_compat.java").readText(Charsets.UTF_8))
    patcher.set("__hchat_program_source", File(assets, "sound_payload.java").readText(Charsets.UTF_8))
    val patched = patcher.eval("GM_S_basePatch(__hchat_program_source);") as String
    val prepared = TiantianMusicSourceAdapter.prepare(patched)
    File(args[1]).writeText(prepared, Charsets.UTF_8)
}
