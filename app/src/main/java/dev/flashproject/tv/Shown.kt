package dev.flashproject.tv

/**
 * Words as the TV shows them. Flash's answers carry voice directions in square brackets ([happy], [laughs softly]) for
 * its voice to act on; they are read by the voice, never put on the screen. A tag still arriving at the end of a
 * streaming answer ("[hap") is held back too.
 */
object Shown {
    private val tag = Regex("""\s*\[[A-Za-z][A-Za-z ,'-]{0,30}]""")
    private val opening = Regex("""\s*\[[A-Za-z ,'-]{0,30}$""")
    private val spaces = Regex("""[ \t]{2,}""")

    fun text(s: String): String =
        s.replace(tag, "").replace(opening, "").replace(spaces, " ").trim()

    // what the TV's own voice would read out wrongly: an extension's cue ([tv:glow]), a stage direction (*laughs*),
    // marks of bold, code and headings, a link's address, pictographs
    private val cue = Regex("""\[[A-Za-z][A-Za-z0-9_]{0,40}:[A-Za-z][A-Za-z0-9_-]{0,40}]""")
    private val stage = Regex("""\*(?:laughs?|chuckles?|sighs?|smiles?|grins?)\*|\((?:laughs?|chuckles?|sighs?|smiles?)\)""",
        RegexOption.IGNORE_CASE)
    private val link = Regex("""\[([^\]]+)]\([^)]*\)""")
    private val address = Regex("""<?https?://\S+>?""")
    private val marks = Regex("""\*\*|__|`+|~~""")
    private val heading = Regex("""(?m)^\s{0,3}#{1,6}\s*""")
    private val bullet = Regex("""(?m)^\s*(?:[-*+]|\d+[.)])\s+""")
    private val pictograph = Regex("""[\x{1F000}-\x{1FAFF}☀-➿⬀-⯿︎️‍⃣]""")

    /** Words for the TV's own voice to say: what is shown, and none of what a voice would read out as marks. */
    fun spoken(s: String): String =
        text(s.replace(cue, "").replace(stage, "").replace(link, "$1").replace(address, "a link"))
            .replace(marks, "").replace(heading, "").replace(bullet, "").replace(pictograph, "")
            .replace(spaces, " ").trim()
}
