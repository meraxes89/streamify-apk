package com.streamify.notifications

import java.util.concurrent.TimeUnit

/**
 * Native OS notification dispatcher for Desktop (Linux, macOS, Windows),
 * avoiding AWT TrayIcon.displayMessage limitations (Wayland, modern Windows Toasts).
 */
object DesktopNotificationDispatcher {
    private enum class Os { LINUX, MACOS, WINDOWS, OTHER }

    private fun detectOs(): Os {
        val name = System.getProperty("os.name").orEmpty().lowercase()
        return when {
            "win" in name -> Os.WINDOWS
            "mac" in name || "darwin" in name -> Os.MACOS
            "nux" in name || "nix" in name -> Os.LINUX
            else -> Os.OTHER
        }
    }

    fun post(item: NotificationItem, locale: String): Boolean {
        val localized = NotificationEvaluator.resolveContent(item.content, locale) ?: return false
        return when (detectOs()) {
            Os.LINUX -> postLinux(localized.title, localized.body, item.priority >= 500)
            Os.MACOS -> postMacOs(localized.title, localized.body)
            Os.WINDOWS -> postWindows(localized.title, localized.body)
            Os.OTHER -> false
        }
    }

    private fun postLinux(title: String, body: String, urgent: Boolean): Boolean {
        val urgency = if (urgent) "critical" else "normal"
        return runCommand(listOf("notify-send", "--app-name=Streamify", "--urgency=$urgency", "--expire-time=8000", title, body))
    }

    private fun postMacOs(title: String, body: String): Boolean =
        runCommand(buildMacOsCommand(title, body))

    private fun postWindows(title: String, body: String): Boolean {
        val (cmd, env) = buildWindowsCommand(title, body)
        return runCommand(cmd, env)
    }

    internal fun buildMacOsCommand(title: String, body: String): List<String> {
        val script = "on run argv\ndisplay notification (item 2 of argv) with title (item 1 of argv) subtitle \"Streamify\"\nend run"
        return listOf("osascript", "-e", script, title, body)
    }

    internal fun buildWindowsCommand(title: String, body: String): Pair<List<String>, Map<String, String>> {
        val ps = """
            [Windows.UI.Notifications.ToastNotificationManager, Windows.UI.Notifications, ContentType = WindowsRuntime] | Out-Null
            [Windows.Data.Xml.Dom.XmlDocument, Windows.Data.Xml.Dom.XmlDocument, ContentType = WindowsRuntime] | Out-Null
            ${'$'}xml = New-Object Windows.Data.Xml.Dom.XmlDocument
            ${'$'}xml.LoadXml("<toast><visual><binding template='ToastText02'><text id='1'></text><text id='2'></text></binding></visual></toast>")
            ${'$'}nodes = ${'$'}xml.GetElementsByTagName('text')
            ${'$'}nodes.Item(0).InnerText = ${'$'}env:STREAMIFY_NOTIF_TITLE
            ${'$'}nodes.Item(1).InnerText = ${'$'}env:STREAMIFY_NOTIF_BODY
            ${'$'}toast = [Windows.UI.Notifications.ToastNotification]::new(${'$'}xml)
            [Windows.UI.Notifications.ToastNotificationManager]::CreateToastNotifier("Streamify").Show(${'$'}toast)
        """.trimIndent()
        val cmd = listOf("powershell.exe", "-NoProfile", "-NonInteractive", "-WindowStyle", "Hidden", "-Command", ps)
        val env = mapOf(
            "STREAMIFY_NOTIF_TITLE" to title,
            "STREAMIFY_NOTIF_BODY" to body,
        )
        return cmd to env
    }

    private fun runCommand(cmd: List<String>, env: Map<String, String> = emptyMap()): Boolean =
        runCatching {
            val pb = ProcessBuilder(cmd).redirectErrorStream(true)
            if (env.isNotEmpty()) {
                pb.environment().putAll(env)
            }
            val proc = pb.start()
            proc.waitFor(3, TimeUnit.SECONDS) && proc.exitValue() == 0
        }.getOrDefault(false)
}
