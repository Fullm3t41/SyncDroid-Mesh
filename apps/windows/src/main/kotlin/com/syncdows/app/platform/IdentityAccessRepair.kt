package com.syncdows.app.platform

import com.syncdows.app.mesh.WindowsDeviceIdentity
import java.awt.GraphicsEnvironment
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.nio.file.AccessDeniedException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.attribute.AclFileAttributeView
import java.util.Base64
import java.util.concurrent.TimeUnit
import java.awt.Image
import javax.imageio.ImageIO
import javax.swing.BorderFactory
import javax.swing.JFrame
import javax.swing.JLabel
import javax.swing.JOptionPane
import javax.swing.JTextArea

/**
 * A copy of SyncDows run as administrator leaves its data owned by the Administrators group, and
 * older versions then locked the device identity to that owner. Started normally, SyncDows could
 * not read its own identity and closed without a word. This finds that and offers to give the
 * identity back to the signed-in user, through the Windows administrator prompt.
 */
internal object IdentityAccessRepair {
    /** True when the identity exists but this account is denied reading it or its permissions. */
    fun isLocked(identity: Path = WindowsAppPaths.identity): Boolean {
        if (!Files.isRegularFile(identity, LinkOption.NOFOLLOW_LINKS)) return false
        return try {
            Files.newInputStream(identity, LinkOption.NOFOLLOW_LINKS).close()
            Files.getFileAttributeView(identity, AclFileAttributeView::class.java, LinkOption.NOFOLLOW_LINKS)?.owner
            false
        } catch (_: AccessDeniedException) {
            true
        } catch (_: IOException) {
            // Anything else, such as another program holding the file, is not a permissions
            // problem; loading the identity reports it.
            false
        }
    }

    /**
     * PowerShell, run as administrator, that gives [identity] to the account with [sid]: it
     * becomes the owner with full access. Entries already on the file stay until SyncDows next
     * loads it and narrows it to that account alone.
     * The path travels encoded so no character in it can end the string, and a link is refused
     * so the administrator's rights never reach anything outside SyncDows' data.
     */
    fun repairScript(identity: Path, sid: String): String {
        require(Regex("S-1-[0-9]+(-[0-9]+)+").matches(sid)) { "Not a Windows SID: $sid" }
        val encodedPath = Base64.getEncoder().encodeToString(identity.toString().toByteArray(StandardCharsets.UTF_16LE))
        return """
            |${'$'}f = [Text.Encoding]::Unicode.GetString([Convert]::FromBase64String('$encodedPath'))
            |${'$'}item = Get-Item -LiteralPath ${'$'}f -Force -ErrorAction Stop
            |if (${'$'}item.PSIsContainer -or (${'$'}item.Attributes -band [IO.FileAttributes]::ReparsePoint)) { exit 2 }
            |& icacls.exe ${'$'}f /setowner '*$sid' /L /C /Q | Out-Null
            |& icacls.exe ${'$'}f /inheritance:r /grant:r '*$sid:F' /L /C /Q | Out-Null
            |if (${'$'}LASTEXITCODE -ne 0) { exit 1 }
            |exit 0
        """.trimMargin()
    }

    /** The command that raises the administrator prompt and runs [script], waiting for it. */
    fun elevatedCommand(script: String): List<String> {
        val encoded = Base64.getEncoder().encodeToString(script.toByteArray(StandardCharsets.UTF_16LE))
        // A cancelled prompt makes Start-Process fail; report that as ERROR_CANCELLED.
        val launcher = "try { \$p = Start-Process -FilePath powershell.exe -Verb RunAs -Wait -PassThru -WindowStyle Hidden " +
            "-ArgumentList '-NoProfile','-NonInteractive','-EncodedCommand','$encoded' -ErrorAction Stop } " +
            "catch { exit 1223 }; exit \$p.ExitCode"
        return listOf("powershell.exe", "-NoProfile", "-NonInteractive", "-Command", launcher)
    }

    /** The commands a user can run as administrator if the repair does not work. */
    fun manualCommands(identity: Path, account: String) =
        "icacls \"$identity\" /setowner \"$account\" /L\n" +
            "icacls \"$identity\" /inheritance:r /grant:r \"$account:F\" /L"

    /**
     * Checks the identity before SyncDows uses it. Returns true when SyncDows can go on: the
     * identity loads, or the user let SyncDows repair it. Otherwise says why and returns false.
     */
    fun ensureAccessible(
        identity: Path = WindowsAppPaths.identity,
        account: WindowsAccount? = WindowsAccount.current(),
        ask: (String) -> Boolean = ::askToRepair,
        tell: (String) -> Unit = ::showError,
        repair: (Path, String) -> Unit = ::runRepair,
        load: () -> Unit = { WindowsDeviceIdentity(identityPath = identity).deviceId },
    ): Boolean {
        if (isLocked(identity)) {
            val who = account?.qualifiedName ?: System.getProperty("user.name")
            System.err.println("SyncDows identity is not readable by $who: $identity")
            if (account == null || !ask(who)) {
                if (account == null) tell(lockedMessage(identity, who))
                return false
            }
            repair(identity, account.sid)
            if (isLocked(identity)) {
                tell(lockedMessage(identity, who))
                return false
            }
        }
        return try {
            load()
            true
        } catch (error: Exception) {
            System.err.println("SyncDows could not load its device identity: $error")
            tell("SyncDows can't open its device identity:\n${error.message ?: error}\n\nFile: $identity")
            false
        }
    }

    private fun lockedMessage(identity: Path, who: String) =
        "SyncDows can't open its device identity.\n\n" +
            "Open PowerShell as administrator and run:\n\n" +
            manualCommands(identity, who) + "\n\nThen start SyncDows again."

    private fun runRepair(identity: Path, sid: String) {
        // A small window stays up while Windows asks for permission, so SyncDows keeps the
        // foreground for the prompt and does not look stuck while it waits.
        val waiting = if (GraphicsEnvironment.isHeadless()) null else JFrame("SyncDows").apply {
            iconImage = appIcon
            isAlwaysOnTop = true
            defaultCloseOperation = JFrame.DO_NOTHING_ON_CLOSE
            contentPane.add(JLabel("Waiting for Windows permission to repair SyncDows…").apply {
                border = BorderFactory.createEmptyBorder(16, 20, 16, 20)
            })
            pack()
            setLocationRelativeTo(null)
            isVisible = true
            toFront()
        }
        try {
            runCatching {
                val process = ProcessBuilder(elevatedCommand(repairScript(identity, sid)))
                    .redirectErrorStream(true)
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .start()
                process.waitFor(5, TimeUnit.MINUTES)
            }
        } finally {
            waiting?.dispose()
        }
    }

    private val appIcon: Image? by lazy {
        runCatching {
            IdentityAccessRepair::class.java.classLoader.getResourceAsStream("syncdows-icon-source.png")?.use(ImageIO::read)
        }.getOrNull()
    }

    private fun askToRepair(user: String): Boolean = withOwnerWindow { owner ->
        val options = arrayOf("Repair", "Quit")
        JOptionPane.showOptionDialog(
            owner,
            "SyncDows can't open its device identity.\n\n" +
                "This happens when SyncDows has run as administrator: its identity then belongs to\n" +
                "administrators instead of $user.\n\n" +
                "SyncDows can give it back to $user now. Windows will ask for permission.\n" +
                "Your device identity, folders and pairings are kept.",
            "SyncDows can't start",
            JOptionPane.DEFAULT_OPTION,
            JOptionPane.WARNING_MESSAGE,
            null,
            options,
            options[0],
        ) == 0
    } ?: false

    private fun showError(message: String) {
        // A read-only text area, so the commands can be selected and copied.
        val text = JTextArea(message).apply {
            isEditable = false
            lineWrap = false
            background = null
            border = null
        }
        withOwnerWindow { owner -> JOptionPane.showMessageDialog(owner, text, "SyncDows can't start", JOptionPane.ERROR_MESSAGE) }
    }

    /**
     * Runs [show] with a window that has a taskbar button and stays on top, so the message is
     * seen even when SyncDows starts in the background at sign-in.
     */
    private fun <T> withOwnerWindow(show: (JFrame) -> T): T? {
        if (GraphicsEnvironment.isHeadless()) return null
        val owner = JFrame("SyncDows").apply {
            iconImage = appIcon
            isUndecorated = true
            isAlwaysOnTop = true
            setLocationRelativeTo(null)
            isVisible = true
            toFront()
        }
        return try { show(owner) } finally { owner.dispose() }
    }
}
