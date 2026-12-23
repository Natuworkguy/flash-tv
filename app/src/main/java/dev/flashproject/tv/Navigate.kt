package dev.flashproject.tv

import android.accessibilityservice.AccessibilityService
import android.app.SearchManager
import android.content.Intent
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.KeyEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import org.json.JSONArray
import org.json.JSONObject

/**
 * Advanced TV control: Flash uses the TV as someone holding its remote would. It moves around (up, down, left,
 * right, OK), selects what it reads on the screen, opens apps, searches in them, types in boxes and skips through
 * what is playing. After each step the TV reads its screen again (the app in front, what is selected, what can be
 * selected) and sends it back, so Flash can find its way. It never selects anything that would buy, rent, pay or
 * erase something, and never types in a password box: those stay the user's.
 */
class Navigate(private val service: TVControlService) {
    class Done(val ok: Boolean, val said: String)

    /** Carries out ACTION with DATA's details, off the main thread; what came of it, in a few words. */
    fun run(action: String, data: JSONObject): Done {
        ListenService.letThrough()
        val times = data.optInt("times", 1).coerceIn(1, MAX_MOVES)
        return when (action) {
            "up", "down", "left", "right" -> move(action, times)
            "select" -> select(data.optString("target").trim())
            "open" -> open(data.optString("app").trim())
            "search" -> search(data.optString("text").trim(), data.optString("app").trim())
            "type" -> type(data.optString("text"), data.optBoolean("enter", false))
            "rewind", "fast-forward", "next", "previous" -> media(action, minOf(times, 10))
            "look" -> Done(true, "")
            else -> Done(false, "There's no \"$action\" on this TV.")
        }
    }

    // ---------------------------------------------------------------- moving around

    private fun move(direction: String, times: Int): Done {
        for (k in 0 until times) {
            if (!step(direction)) {
                return if (k == 0) Done(false, "Couldn't move $direction from here.")
                else Done(true, "Moved $direction $k of $times times; it went no further.")
            }
            if (k + 1 < times) Thread.sleep(180)
        }
        return Done(true, if (times == 1) "Moved $direction." else "Moved $direction $times times.")
    }

    /** One press of the remote's arrows: Android 13 and up presses it; before that, the focus is moved. */
    private fun step(direction: String): Boolean {
        if (Build.VERSION.SDK_INT >= 33) {
            val press = when (direction) {
                "up" -> AccessibilityService.GLOBAL_ACTION_DPAD_UP
                "down" -> AccessibilityService.GLOBAL_ACTION_DPAD_DOWN
                "left" -> AccessibilityService.GLOBAL_ACTION_DPAD_LEFT
                else -> AccessibilityService.GLOBAL_ACTION_DPAD_RIGHT
            }
            if (service.performGlobalAction(press)) return true
        }
        val root = service.appRoot() ?: return false
        val focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            ?: return first(root, 0)?.performAction(AccessibilityNodeInfo.ACTION_FOCUS) ?: false
        val way = when (direction) {
            "up" -> View.FOCUS_UP
            "down" -> View.FOCUS_DOWN
            "left" -> View.FOCUS_LEFT
            else -> View.FOCUS_RIGHT
        }
        val next = focused.focusSearch(way) ?: return false
        return next.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
    }

    // ---------------------------------------------------------------- choosing things

    /** Selects TARGET, the words of something on the screen; with none, presses OK on what is selected now. */
    private fun select(target: String): Done {
        val root = service.appRoot() ?: return Done(false, "There's nothing on the screen to select.")
        if (target.isEmpty()) {
            val focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            val name = focused?.let { labelOf(it).ifEmpty { inner(it) } }.orEmpty()
            if (guarded(name)) return refuse(name)
            val said = if (name.isEmpty()) "Pressed OK." else "Selected \"$name\"."
            if (Build.VERSION.SDK_INT >= 33 &&
                service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_DPAD_CENTER)) return Done(true, said)
            val node = focused ?: return Done(false, "Nothing is selected on the screen to press.")
            return if (click(node)) Done(true, said) else Done(false, "It didn't take the press.")
        }
        val found = find(root, norm(target)) ?: return Done(false, "Couldn't find \"$target\" on the screen.")
        val name = labelOf(found).ifEmpty { target }
        if (guarded(name)) return refuse(name)
        return if (click(found)) Done(true, "Selected \"$name\".")
        else Done(false, "\"$name\" is on the screen but didn't take the press.")
    }

    /** Presses NODE, or what holds it that can be pressed; failing that, moves to it and presses OK. */
    private fun click(node: AccessibilityNodeInfo): Boolean {
        var at: AccessibilityNodeInfo? = node
        var depth = 0
        while (at != null && depth < 8) {
            if (at.isClickable && at.isEnabled) {
                if (guarded(labelOf(at))) return false
                if (at.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
            }
            at = at.parent
            depth++
        }
        if (Build.VERSION.SDK_INT >= 33 && node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)) {
            Thread.sleep(150)
            return service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_DPAD_CENTER)
        }
        return node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
    }

    /** What on the screen is called WANTED (put as norm() puts it): the closest match, things that can be pressed
     *  first, then the first in reading order. */
    private fun find(root: AccessibilityNodeInfo, wanted: String): AccessibilityNodeInfo? {
        if (wanted.isEmpty()) return null
        var best: AccessibilityNodeInfo? = null
        var bestScore = 0
        fun visit(node: AccessibilityNodeInfo, depth: Int) {
            if (depth > 40 || !node.isVisibleToUser) return
            val name = norm(labelOf(node))
            if (name.isNotEmpty()) {
                var score = match(name, wanted) * 2
                if (score > 0 && (node.isClickable || node.isFocusable)) score++
                if (score > bestScore) { best = node; bestScore = score }
            }
            for (i in 0 until node.childCount) node.getChild(i)?.let { visit(it, depth + 1) }
        }
        visit(root, 0)
        return best
    }

    // ---------------------------------------------------------------- apps

    /** The TV's apps that can be opened: package to name, TV apps first. */
    private fun apps(): LinkedHashMap<String, String> {
        val pm = service.packageManager
        val apps = LinkedHashMap<String, String>()
        for (category in listOf(Intent.CATEGORY_LEANBACK_LAUNCHER, Intent.CATEGORY_LAUNCHER)) {
            val found = try {
                pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(category), 0)
            } catch (_: Exception) { emptyList() }
            for (info in found) {
                val pkg = info.activityInfo?.packageName ?: continue
                if (pkg == service.packageName || pkg in apps) continue
                apps[pkg] = info.loadLabel(pm).toString()
            }
        }
        return apps
    }

    /** The app called NAME: its package and name, or null with the apps there are. */
    private fun app(name: String): Pair<String, String>? {
        val wanted = norm(name)
        val all = apps()
        val best = all.entries.maxByOrNull { match(norm(it.value), wanted) } ?: return null
        return if (match(norm(best.value), wanted) > 0) best.key to best.value else null
    }

    private fun noApp(name: String): Done {
        val some = apps().values.sorted().take(15).joinToString(", ")
        return Done(false, "There's no app called \"$name\" on this TV." + if (some.isEmpty()) "" else " It has: $some.")
    }

    private fun open(name: String): Done {
        if (name.isEmpty()) return Done(false, "Say which app to open.")
        if (norm(name) in listOf("settings", "tv settings")) return launch(Intent(Settings.ACTION_SETTINGS), "Settings", "")
        val (pkg, label) = app(name) ?: return noApp(name)
        val pm = service.packageManager
        val intent = pm.getLeanbackLaunchIntentForPackage(pkg) ?: pm.getLaunchIntentForPackage(pkg)
            ?: return Done(false, "$label can't be opened from here.")
        return launch(intent, label, pkg)
    }

    /** Searches for TEXT in APP (by its own search, which most TV apps take), or the TV's own search with none. */
    private fun search(text: String, app: String): Done {
        if (text.isEmpty()) return Done(false, "Say what to search for.")
        if (app.isEmpty()) {
            val all = Intent("android.search.action.GLOBAL_SEARCH").putExtra(SearchManager.QUERY, text)
            val done = launch(all, "the TV's search", "")
            return if (done.ok) Done(true, "Searched the TV for \"$text\".") else done
        }
        val (pkg, label) = app(app) ?: return noApp(app)
        val done = launch(Intent(Intent.ACTION_SEARCH).setPackage(pkg).putExtra(SearchManager.QUERY, text), label, pkg)
        if (done.ok) return Done(true, "Searched $label for \"$text\".")
        return Done(false, "$label doesn't take a search from outside. Open it, select its search, then type.")
    }

    private fun launch(intent: Intent, label: String, pkg: String): Done {
        return try {
            service.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            if (pkg.isNotEmpty()) waitFor(pkg, 6000)
            Done(true, "Opened $label.")
        } catch (e: Exception) {
            Done(false, "$label didn't open.")
        }
    }

    /** Waits, up to MS, for PKG to come to the front. */
    private fun waitFor(pkg: String, ms: Long) {
        val until = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < until) {
            if (service.appRoot()?.packageName?.toString() == pkg) return
            Thread.sleep(250)
        }
    }

    // ---------------------------------------------------------------- typing and playing

    private fun type(text: String, enter: Boolean): Done {
        if (text.isBlank()) return Done(false, "Say what to type.")
        val root = service.appRoot() ?: return Done(false, "There's no box to type in on the screen.")
        val box = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.takeIf { it.isEditable } ?: editable(root, 0)
            ?: return Done(false, "There's no box to type in on the screen. Select the search box first, or search.")
        if (box.isPassword) return Done(false, "That's a password box. Flash doesn't type passwords; that stays yours.")
        box.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val words = text.take(MAX_TYPED)
        val args = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, words) }
        if (!box.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) {
            return Done(false, "The box didn't take the words. Try search with the app's name instead.")
        }
        if (!enter) return Done(true, "Typed \"$words\".")
        Thread.sleep(150)
        val sent = Build.VERSION.SDK_INT >= 30 &&
            box.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
        return if (sent) Done(true, "Typed \"$words\" and pressed Enter.")
        else Done(true, "Typed \"$words\", but couldn't press Enter; select a result or the search button.")
    }

    private fun media(action: String, times: Int): Done {
        val code = when (action) {
            "rewind" -> KeyEvent.KEYCODE_MEDIA_REWIND
            "fast-forward" -> KeyEvent.KEYCODE_MEDIA_FAST_FORWARD
            "next" -> KeyEvent.KEYCODE_MEDIA_NEXT
            else -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
        }
        val audio = service.getSystemService(AudioManager::class.java)
        for (k in 0 until times) {
            audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
            audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
            if (k + 1 < times) Thread.sleep(250)
        }
        val what = when (action) {
            "rewind" -> "Rewound"
            "fast-forward" -> "Fast-forwarded"
            "next" -> "Skipped to the next one"
            else -> "Went back to the one before"
        }
        return Done(true, if (times > 1) "$what ($times presses)." else "$what.")
    }

    // ---------------------------------------------------------------- the screen

    /** The screen as Flash finds its way by it: the app in front, what is selected, what can be selected, and the
     *  rest of its words, kept short. */
    fun look(): JSONObject {
        val out = JSONObject()
        val root = service.appRoot() ?: return out.put("missing", "no window")
        val pkg = root.packageName?.toString().orEmpty()
        if (pkg.isNotEmpty()) out.put("app", if (pkg == service.packageName) "Flash" else NowPlaying.label(service, pkg))
        val items = ArrayList<String>()
        val words = StringBuilder()
        var selected = ""
        fun visit(node: AccessibilityNodeInfo, depth: Int) {
            if (depth > 40 || !node.isVisibleToUser || items.size >= MAX_ITEMS) return
            val own = labelOf(node)
            if (node.isEditable) {
                val name = "box: " + when {
                    node.isPassword -> "(password)"
                    own.isNotEmpty() -> own
                    else -> node.hintText?.toString()?.trim()?.take(MAX_ITEM_CHARS).orEmpty().ifEmpty { "(empty)" }
                }
                items.add(name)
                if (node.isFocused) selected = name
            } else if (node.isClickable || node.isFocusable) {
                val name = own.ifEmpty { inner(node) }
                if (name.isNotEmpty() && items.lastOrNull() != name) items.add(name)
                if (node.isFocused && name.isNotEmpty()) selected = name
            } else if (own.isNotEmpty() && words.length < MAX_WORDS && items.none { own in it }) {
                words.append(own.take(MAX_WORDS - words.length)).append('\n')
            }
            for (i in 0 until node.childCount) node.getChild(i)?.let { visit(it, depth + 1) }
        }
        visit(root, 0)
        if (selected.isNotEmpty()) out.put("selected", selected)
        if (items.isNotEmpty()) out.put("items", JSONArray(items.distinct()))
        val rest = words.toString().trim()
        if (rest.isNotEmpty()) out.put("text", rest)
        return out
    }

    /** What NODE says of itself, on one line, cut short; nothing for a password box. */
    private fun labelOf(node: AccessibilityNodeInfo): String {
        if (node.isPassword) return ""
        val said = node.text?.toString().orEmpty().ifBlank { node.contentDescription?.toString().orEmpty() }
        return said.split(Regex("\\s+")).filter { it.isNotEmpty() }.joinToString(" ").take(MAX_ITEM_CHARS)
    }

    /** The first few words inside NODE, for a tile or row that names itself only by what is in it. */
    private fun inner(node: AccessibilityNodeInfo): String {
        val parts = ArrayList<String>()
        fun visit(n: AccessibilityNodeInfo, depth: Int) {
            if (parts.size >= 3 || depth > 6) return
            val own = if (n === node) "" else labelOf(n)
            if (own.isNotEmpty() && own !in parts) parts.add(own)
            for (i in 0 until n.childCount) n.getChild(i)?.let { visit(it, depth + 1) }
        }
        visit(node, 0)
        return parts.joinToString(" · ").take(MAX_ITEM_CHARS)
    }

    private fun first(node: AccessibilityNodeInfo, depth: Int): AccessibilityNodeInfo? {
        if (depth > 40 || !node.isVisibleToUser) return null
        if (node.isFocusable) return node
        for (i in 0 until node.childCount) node.getChild(i)?.let { child -> first(child, depth + 1)?.let { return it } }
        return null
    }

    private fun editable(node: AccessibilityNodeInfo, depth: Int): AccessibilityNodeInfo? {
        if (depth > 40 || !node.isVisibleToUser) return null
        if (node.isEditable) return node
        for (i in 0 until node.childCount) node.getChild(i)?.let { child -> editable(child, depth + 1)?.let { return it } }
        return null
    }

    private fun refuse(name: String) = Done(false, "\"$name\" would buy, rent, pay for or erase something, so " +
        "Flash leaves it to you: press it with the remote.")

    companion object {
        const val MAX_MOVES = 20
        const val MAX_ITEMS = 40
        const val MAX_ITEM_CHARS = 60
        const val MAX_WORDS = 500
        const val MAX_TYPED = 200

        /** Words for what spends money or can't be undone: Flash never presses these for the user. */
        private val GUARDED = Regex(
            "\\b(buy|rent|purchase|pay|subscribe|upgrade|order|checkout|factory reset|reset|erase|uninstall|" +
                "delete|clear data|clear storage)\\b|[$£€¥]\\s?\\d", RegexOption.IGNORE_CASE)

        fun guarded(name: String) = name.isNotEmpty() && GUARDED.containsMatchIn(name)

        /** NAME put plainly for matching: small letters and digits, "+" as "plus", "&" as "and". */
        fun norm(name: String): String = name.lowercase().replace("&", " and ").replace("+", " plus ")
            .replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()

        /** How well NAME is what WANTED says (both as norm() puts them): 3 the same, 2 starts with it, 1 has it in
         *  it, 0 not at all. */
        fun match(name: String, wanted: String): Int = when {
            name.isEmpty() || wanted.isEmpty() -> 0
            name == wanted -> 3
            name.startsWith("$wanted ") || name.startsWith(wanted) -> 2
            " $name ".contains(" $wanted ") || name.contains(wanted) -> 1
            else -> 0
        }
    }
}
