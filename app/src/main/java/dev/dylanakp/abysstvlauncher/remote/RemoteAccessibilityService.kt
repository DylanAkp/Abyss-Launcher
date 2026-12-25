package dev.dylanakp.abysstvlauncher.remote

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import dev.dylanakp.abysstvlauncher.remote.RemotePairingAndKeyHelper.FocusRect
import dev.dylanakp.abysstvlauncher.remote.RemotePairingAndKeyHelper.NavDirection
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class RemoteAccessibilityService : AccessibilityService() {

    @Volatile
    private var latestWindowPackage: String? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        _isConnected.value = true
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            val pkg = event.packageName?.toString()?.takeIf { it.isNotBlank() }
            if (pkg != null && pkg != latestWindowPackage) {
                latestWindowPackage = pkg
                RemoteMediaListenerService.instance?.onForegroundPackageChanged()
            }
        }
    }

    override fun onInterrupt() {}

    override fun onUnbind(intent: Intent?): Boolean {
        if (instance === this) {
            instance = null
            _isConnected.value = false
        }
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        if (instance === this) {
            instance = null
            _isConnected.value = false
        }
        super.onDestroy()
    }

    fun activePackageName(): String? {
        val fromWindow = activeRootNode()?.packageName?.toString()?.takeIf { it.isNotBlank() }
        return fromWindow ?: latestWindowPackage
    }

    fun performGlobalKey(key: String, longPress: Boolean = false): Boolean {
        val name = key.uppercase()
        val globalAction = when (name) {
            "BACK" -> GLOBAL_ACTION_BACK
            "HOME" -> GLOBAL_ACTION_HOME
            "RECENTS" -> GLOBAL_ACTION_RECENTS
            "NOTIFICATIONS", "SHADE" -> GLOBAL_ACTION_NOTIFICATIONS
            "QUICK_SETTINGS" -> GLOBAL_ACTION_QUICK_SETTINGS
            "POWER" -> GLOBAL_ACTION_POWER_DIALOG
            "LOCK_SCREEN" -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) GLOBAL_ACTION_LOCK_SCREEN else null
            "SPLIT_SCREEN" -> GLOBAL_ACTION_TOGGLE_SPLIT_SCREEN
            "MENU" -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) GLOBAL_ACTION_MENU else null
            "PLAY_PAUSE" -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) GLOBAL_ACTION_MEDIA_PLAY_PAUSE else null
            else -> null
        }
        if (globalAction != null) return performGlobalAction(globalAction)

        return when (name) {
            "DPAD_UP" -> performDirectionKey(NavDirection.UP)
            "DPAD_DOWN" -> performDirectionKey(NavDirection.DOWN)
            "DPAD_LEFT" -> performDirectionKey(NavDirection.LEFT)
            "DPAD_RIGHT" -> performDirectionKey(NavDirection.RIGHT)
            "DPAD_CENTER", "OK", "ENTER" -> performConfirmKey(isEnter = name == "ENTER", longPress = longPress)
            "PAGE_UP" -> {
                val root = activeRootNode()
                val focused = findFocusedNode(root)
                performDirectionalScroll(focused, root, NavDirection.UP)
            }
            "PAGE_DOWN" -> {
                val root = activeRootNode()
                val focused = findFocusedNode(root)
                performDirectionalScroll(focused, root, NavDirection.DOWN)
            }
            "DEL", "DELETE" -> performBackspace()
            else -> false
        }
    }

    fun injectText(text: String): Boolean {
        if (text.isEmpty()) return false
        val root = activeRootNode()
        val editable = findFocusedEditableNode(root) ?: findFirstEditableNode(root) ?: return false
        if (!editable.isFocused) {
            editable.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        }
        val existing = currentEditableText(editable)
        val combined = (existing + text).take(256)
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, combined)
        }
        val ok = editable.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        if (ok) {
            val selArgs = Bundle().apply {
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, combined.length)
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, combined.length)
            }
            editable.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, selArgs)
        }
        return ok
    }

    private fun performDirectionKey(direction: NavDirection): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val action = when (direction) {
                NavDirection.UP -> GLOBAL_ACTION_DPAD_UP
                NavDirection.DOWN -> GLOBAL_ACTION_DPAD_DOWN
                NavDirection.LEFT -> GLOBAL_ACTION_DPAD_LEFT
                NavDirection.RIGHT -> GLOBAL_ACTION_DPAD_RIGHT
            }
            if (performGlobalAction(action)) return true
        }
        return navigateTreeDirection(direction)
    }

    private fun performConfirmKey(isEnter: Boolean, longPress: Boolean): Boolean {
        val root = activeRootNode()
        val focused = findFocusedNode(root)

        if (isEnter && !longPress && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && focused?.isEditable == true) {
            if (focused.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)) {
                return true
            }
        }

        if (!longPress && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (performGlobalAction(GLOBAL_ACTION_DPAD_CENTER)) return true
        }

        if (focused != null) {
            val actionId = if (longPress) {
                AccessibilityNodeInfo.ACTION_LONG_CLICK
            } else {
                AccessibilityNodeInfo.ACTION_CLICK
            }
            if (performActionUpAncestors(focused, actionId, checkClickable = !longPress, checkLongClickable = longPress)) {
                return true
            }
            val bounds = Rect()
            focused.getBoundsInScreen(bounds)
            if (dispatchTapGesture(bounds, if (longPress) 650L else 60L)) {
                return true
            }
        }

        if (longPress && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (performGlobalAction(GLOBAL_ACTION_DPAD_CENTER)) return true
        }
        return false
    }

    private fun performBackspace(): Boolean {
        val root = activeRootNode()
        val editable = findFocusedEditableNode(root) ?: return false
        val existing = currentEditableText(editable)
        if (existing.isEmpty()) return true
        val updated = existing.dropLast(1)
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, updated)
        }
        return editable.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    private fun navigateTreeDirection(direction: NavDirection): Boolean {
        val root = activeRootNode() ?: return false
        val focused = findFocusedNode(root)
        if (focused == null) {
            return focusFirstVisibleNode(root)
        }

        val viewDir = when (direction) {
            NavDirection.UP -> View.FOCUS_UP
            NavDirection.DOWN -> View.FOCUS_DOWN
            NavDirection.LEFT -> View.FOCUS_LEFT
            NavDirection.RIGHT -> View.FOCUS_RIGHT
        }
        val searched = runCatching { focused.focusSearch(viewDir) }.getOrNull()
        if (searched != null && searched != focused && tryFocusNode(searched)) {
            return true
        }

        val currentRect = Rect().also { focused.getBoundsInScreen(it) }.toFocusRect()
        val focusables = collectFocusableNodes(root)
        val rects = focusables.map { node -> Rect().also { node.getBoundsInScreen(it) }.toFocusRect() }
        val ranked = RemotePairingAndKeyHelper.rankFocusCandidates(currentRect, rects, direction)

        for (idx in ranked.aligned.take(MAX_FOCUS_ATTEMPTS)) {
            val candidate = focusables[idx]
            if (candidate != focused && tryFocusNode(candidate)) return true
        }

        if (performDirectionalScroll(focused, root, direction)) {
            return true
        }

        for (idx in ranked.unaligned.take(MAX_FOCUS_ATTEMPTS)) {
            val candidate = focusables[idx]
            if (candidate != focused && tryFocusNode(candidate)) return true
        }

        return false
    }

    private fun performDirectionalScroll(
        focused: AccessibilityNodeInfo?,
        root: AccessibilityNodeInfo?,
        direction: NavDirection
    ): Boolean {
        val primaryAction = when (direction) {
            NavDirection.UP -> AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_UP
            NavDirection.DOWN -> AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN
            NavDirection.LEFT -> AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_LEFT
            NavDirection.RIGHT -> AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_RIGHT
        }
        val fallbackActionId = when (direction) {
            NavDirection.UP, NavDirection.LEFT -> AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
            NavDirection.DOWN, NavDirection.RIGHT -> AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
        }

        var cursor = focused
        var depth = 0
        while (cursor != null && depth < MAX_ANCESTOR_DEPTH) {
            if (cursor.actionList.contains(primaryAction) && cursor.performAction(primaryAction.id)) {
                return true
            }
            if (cursor.isScrollable && cursor.performAction(fallbackActionId)) {
                return true
            }
            cursor = cursor.parent
            depth++
        }

        if (root != null) {
            val scrollable = findFirstScrollable(root, primaryAction)
            if (scrollable != null) {
                if (scrollable.actionList.contains(primaryAction) && scrollable.performAction(primaryAction.id)) {
                    return true
                }
                if (scrollable.isScrollable && scrollable.performAction(fallbackActionId)) {
                    return true
                }
            }
        }
        return false
    }

    private fun activeRootNode(): AccessibilityNodeInfo? {
        val activeWindowRoot = runCatching { rootInActiveWindow }.getOrNull()
        if (activeWindowRoot != null) return activeWindowRoot
        val allWindows = runCatching { windows }.getOrNull().orEmpty()
        val preferred = allWindows.firstOrNull {
            it.type == AccessibilityWindowInfo.TYPE_APPLICATION && (it.isActive || it.isFocused)
        } ?: allWindows.firstOrNull {
            it.type == AccessibilityWindowInfo.TYPE_APPLICATION && it.root != null
        } ?: allWindows.firstOrNull { it.isActive || it.isFocused }
        return preferred?.root
    }

    private fun findFocusedNode(root: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        return runCatching { findFocus(AccessibilityNodeInfo.FOCUS_INPUT) }.getOrNull()
            ?: root?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            ?: runCatching { findFocus(AccessibilityNodeInfo.FOCUS_ACCESSIBILITY) }.getOrNull()
            ?: root?.findFocus(AccessibilityNodeInfo.FOCUS_ACCESSIBILITY)
    }

    private fun findFocusedEditableNode(root: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        var cur = findFocusedNode(root)
        var depth = 0
        while (cur != null && depth < MAX_ANCESTOR_DEPTH) {
            if (cur.isEditable) return cur
            cur = cur.parent
            depth++
        }
        return null
    }

    private fun findFirstEditableNode(root: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        if (root == null) return null
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var visited = 0
        while (queue.isNotEmpty() && visited < MAX_TREE_NODES) {
            val node = queue.removeFirst()
            visited++
            if (node.isVisibleToUser && node.isEditable) return node
            for (i in 0 until node.childCount) {
                node.getChild(i)?.let { queue.add(it) }
            }
        }
        return null
    }

    private fun findFirstScrollable(
        root: AccessibilityNodeInfo,
        preferredAction: AccessibilityNodeInfo.AccessibilityAction
    ): AccessibilityNodeInfo? {
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var fallback: AccessibilityNodeInfo? = null
        var visited = 0
        while (queue.isNotEmpty() && visited < MAX_TREE_NODES) {
            val node = queue.removeFirst()
            visited++
            if (node.isVisibleToUser) {
                if (node.actionList.contains(preferredAction)) return node
                if (fallback == null && node.isScrollable) fallback = node
            }
            for (i in 0 until node.childCount) {
                node.getChild(i)?.let { queue.add(it) }
            }
        }
        return fallback
    }

    private fun collectFocusableNodes(root: AccessibilityNodeInfo): List<AccessibilityNodeInfo> {
        val out = mutableListOf<AccessibilityNodeInfo>()
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var visited = 0
        while (queue.isNotEmpty() && visited < MAX_TREE_NODES) {
            val node = queue.removeFirst()
            visited++
            if (node.isVisibleToUser && node.isEnabled && (node.isFocusable || node.isClickable)) {
                out.add(node)
            }
            for (i in 0 until node.childCount) {
                node.getChild(i)?.let { queue.add(it) }
            }
        }
        return out
    }

    private fun focusFirstVisibleNode(root: AccessibilityNodeInfo): Boolean {
        for (node in collectFocusableNodes(root).take(MAX_FOCUS_ATTEMPTS)) {
            if (tryFocusNode(node)) return true
        }
        return false
    }

    private fun tryFocusNode(node: AccessibilityNodeInfo): Boolean {
        if (node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)) return true
        return node.performAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS)
    }

    private fun performActionUpAncestors(
        start: AccessibilityNodeInfo,
        actionId: Int,
        checkClickable: Boolean,
        checkLongClickable: Boolean
    ): Boolean {
        var cur: AccessibilityNodeInfo? = start
        var depth = 0
        while (cur != null && depth < MAX_ANCESTOR_DEPTH) {
            val supportsAction = cur.actionList.any { it.id == actionId }
            val matchesFlag = (checkClickable && cur.isClickable) || (checkLongClickable && cur.isLongClickable)
            if ((matchesFlag || supportsAction) && cur.performAction(actionId)) {
                return true
            }
            cur = cur.parent
            depth++
        }
        return false
    }

    private fun dispatchTapGesture(rect: Rect, durationMs: Long): Boolean {
        if (rect.isEmpty || rect.centerX() < 0 || rect.centerY() < 0) return false
        val path = Path().apply { moveTo(rect.centerX().toFloat(), rect.centerY().toFloat()) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        return runCatching { dispatchGesture(gesture, null, null) }.getOrDefault(false)
    }

    private fun currentEditableText(node: AccessibilityNodeInfo): String {
        if (node.isShowingHintText) return ""
        return node.text?.toString().orEmpty()
    }

    private fun Rect.toFocusRect(): FocusRect = FocusRect(left, top, right, bottom)

    companion object {
        private const val MAX_TREE_NODES = 400
        private const val MAX_ANCESTOR_DEPTH = 16
        private const val MAX_FOCUS_ATTEMPTS = 5

        @Volatile
        var instance: RemoteAccessibilityService? = null
            private set

        private val _isConnected = MutableStateFlow(false)
        val isConnected: StateFlow<Boolean> = _isConnected.asStateFlow()
    }
}
