package app.locus.phone

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import app.locus.agent.Phone
import app.locus.agent.PhoneElement
import app.locus.agent.PhoneException
import app.locus.agent.Screen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * Locus's accessibility service. It only acts when the agent calls a phone_* tool; it does not record or send
 * anything by itself. The user turns it on in Android Settings > Accessibility and can turn it off there any time.
 */
class PhoneControlService : AccessibilityService() {
    override fun onServiceConnected() { instance = this }
    override fun onUnbind(intent: Intent?): Boolean { instance = null; return super.onUnbind(intent) }
    override fun onDestroy() { instance = null; super.onDestroy() }
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    companion object { @Volatile var instance: PhoneControlService? = null }
}

/** [Phone] backed by [PhoneControlService]. Node references are kept from the last snapshot until the next one. */
class PhoneControl(private val app: android.content.Context) : Phone {
    private val svc get() = PhoneControlService.instance ?: throw PhoneException("Phone control is off. Turn on Locus in Settings > Accessibility.")
    override val enabled get() = PhoneControlService.instance != null

    @Volatile private var nodes: Map<Int, AccessibilityNodeInfo> = emptyMap()
    @Volatile private var els: Map<Int, PhoneElement> = emptyMap()

    override fun element(id: Int) = els[id]

    override suspend fun screen(): Screen = withContext(Dispatchers.Main) {
        val s = svc
        var root: AccessibilityNodeInfo? = null
        for (i in 0 until 10) { root = s.rootInActiveWindow; if (root != null) break; delay(150) }
        root ?: throw PhoneException("Cannot read the screen right now (no active window). Try again.")
        val pkg = root.packageName?.toString().orEmpty()
        val label = labelOf(pkg)
        val text = StringBuilder()
        val found = LinkedHashMap<Int, AccessibilityNodeInfo>()
        val found2 = LinkedHashMap<Int, PhoneElement>()
        val seen = HashSet<String>()
        fun walk(n: AccessibilityNodeInfo, depth: Int) {
            if (depth > 60 || !n.isVisibleToUser) return
            val editable = n.isEditable
            val actionable = n.isClickable || n.isLongClickable || n.isCheckable || editable
            val own = listOfNotNull(n.text?.toString(), n.contentDescription?.toString())
                .map { it.trim() }.filter { it.isNotEmpty() }.distinct().joinToString(" ")
            if (actionable) {
                val lbl = own.ifEmpty { if (Build.VERSION.SDK_INT >= 26) n.hintText?.toString().orEmpty() else "" }
                    .ifEmpty { childText(n) }.ifEmpty { n.viewIdResourceName?.substringAfterLast('/')?.replace('_', ' ').orEmpty() }
                val kind = when {
                    editable -> "input"
                    n.isCheckable -> if (n.isChecked) "switch(on)" else "switch(off)"
                    else -> "button"
                }
                val id = found.size + 1
                found[id] = n
                // Password text is never read back.
                found2[id] = PhoneElement(id, kind, if (n.isPassword) lbl.takeUnless { n.text?.toString() == it }.orEmpty().ifEmpty { "password" } else lbl.take(120), label, n.isPassword)
            } else if (own.isNotEmpty() && !n.isPassword && seen.add(own)) {
                text.append(own.take(300)).append('\n')
            }
            for (i in 0 until n.childCount) n.getChild(i)?.let { walk(it, depth + 1) }
        }
        walk(root, 0)
        nodes = found; els = found2
        Screen(label, text.toString(), found2.values.toList())
    }

    private fun childText(n: AccessibilityNodeInfo): String {
        val out = ArrayList<String>()
        fun walk(c: AccessibilityNodeInfo, d: Int) {
            if (d > 6 || out.size >= 4) return
            listOfNotNull(c.text?.toString(), c.contentDescription?.toString()).map { it.trim() }.filter { it.isNotEmpty() }.forEach { out += it }
            for (i in 0 until c.childCount) c.getChild(i)?.let { walk(it, d + 1) }
        }
        for (i in 0 until n.childCount) n.getChild(i)?.let { walk(it, 0) }
        return out.distinct().joinToString(" ").take(120)
    }

    private fun node(id: Int) = nodes[id] ?: throw PhoneException("No element $id. Call phone_read_screen again.")

    override suspend fun tap(id: Int) {
        val n = node(id)
        val ok = withContext(Dispatchers.Main) {
            var t: AccessibilityNodeInfo? = n
            while (t != null && !t.isClickable) t = t.parent
            t?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true || gestureTap(n)
        }
        if (!ok) throw PhoneException("The tap did not work on that element.")
        settle()
    }

    private fun gestureTap(n: AccessibilityNodeInfo): Boolean {
        val r = Rect().also { n.getBoundsInScreen(it) }
        if (r.isEmpty) return false
        val p = Path().apply { moveTo(r.exactCenterX(), r.exactCenterY()) }
        return svc.dispatchGesture(GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(p, 0, 60)).build(), null, null)
    }

    override suspend fun type(id: Int, text: String, submit: Boolean) {
        val n = node(id)
        if (n.isPassword) throw PhoneException("Locus never types passwords.")
        val ok = withContext(Dispatchers.Main) {
            n.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            n.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
            })
        }
        if (!ok) throw PhoneException("This field does not accept typed text.")
        if (submit) {
            delay(200)
            val sent = Build.VERSION.SDK_INT >= 30 && withContext(Dispatchers.Main) {
                n.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
            }
            if (!sent) throw PhoneException("Typed, but could not press Enter here. Tap the send button instead.")
        }
        settle()
    }

    override suspend fun scroll(down: Boolean) {
        val ok = withContext(Dispatchers.Main) {
            val root = svc.rootInActiveWindow ?: return@withContext false
            val target = findScrollable(root)
            target?.performAction(if (down) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD) == true || swipe(down)
        }
        if (!ok) throw PhoneException("Nothing to scroll here.")
        settle()
    }

    private fun findScrollable(n: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val q = ArrayDeque(listOf(n))
        while (q.isNotEmpty()) {
            val c = q.removeFirst()
            if (c.isScrollable && c.isVisibleToUser) return c
            for (i in 0 until c.childCount) c.getChild(i)?.let { q.add(it) }
        }
        return null
    }

    private fun swipe(down: Boolean): Boolean {
        val dm = app.resources.displayMetrics
        val x = dm.widthPixels / 2f
        val (from, to) = if (down) dm.heightPixels * 0.75f to dm.heightPixels * 0.3f else dm.heightPixels * 0.3f to dm.heightPixels * 0.75f
        val p = Path().apply { moveTo(x, from); lineTo(x, to) }
        return svc.dispatchGesture(GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(p, 0, 300)).build(), null, null)
    }

    override suspend fun back() { withContext(Dispatchers.Main) { svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK) }; settle() }
    override suspend fun home() { withContext(Dispatchers.Main) { svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME) }; settle() }

    private fun launchers() = app.packageManager.queryIntentActivities(
        Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), PackageManager.MATCH_DEFAULT_ONLY)

    override fun appLabels() = launchers().map { it.loadLabel(app.packageManager).toString() }.distinct()

    override suspend fun openApp(name: String): String? {
        val q = name.trim().lowercase()
        val all = launchers().map { it to it.loadLabel(app.packageManager).toString() }
        val hit = all.firstOrNull { it.second.lowercase() == q } ?: all.firstOrNull { it.second.lowercase().startsWith(q) }
            ?: all.firstOrNull { it.second.lowercase().contains(q) } ?: return null
        val i = app.packageManager.getLaunchIntentForPackage(hit.first.activityInfo.packageName) ?: return null
        // Started from the accessibility service context, which may start activities from the background.
        svc.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED))
        delay(1500)
        return hit.second
    }

    override suspend fun openUrl(url: String, app: String): String? {
        val q = app.trim().lowercase()
        val view = Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url))
        val handlers = this.app.packageManager.queryIntentActivities(view, PackageManager.MATCH_ALL)
            .map { it to it.loadLabel(this.app.packageManager).toString() }
        val hit = handlers.firstOrNull { it.second.lowercase() == q } ?: handlers.firstOrNull { it.second.lowercase().startsWith(q) }
            ?: handlers.firstOrNull { it.second.lowercase().contains(q) || it.first.activityInfo.packageName.contains(q) } ?: return null
        svc.startActivity(view.setPackage(hit.first.activityInfo.packageName).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        delay(2500)   // page load
        return hit.second
    }

    private suspend fun settle() = delay(900)

    private fun labelOf(pkg: String): String = runCatching {
        app.packageManager.getApplicationLabel(app.packageManager.getApplicationInfo(pkg, 0)).toString()
    }.getOrDefault(pkg.ifEmpty { "unknown app" })
}
