package com.syncdows.app.platform

import com.syncdows.app.mesh.WindowsDeviceIdentity
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.AclEntry
import java.nio.file.attribute.AclEntryPermission
import java.nio.file.attribute.AclEntryType
import java.nio.file.attribute.AclFileAttributeView
import java.util.Base64
import java.util.EnumSet
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class IdentityAccessRepairTest {
    private val folder: Path = Files.createTempDirectory("syncdows-identity-repair")
    private val identity: Path = folder.resolve("identity.p12")
    private val windows = System.getProperty("os.name").startsWith("Windows", ignoreCase = true)
    private val account = WindowsAccount("S-1-5-21-1-2-3-1001", "PC", "someone")

    @AfterTest fun cleanUp() {
        if (Files.exists(identity)) unlock(identity)
        folder.toFile().deleteRecursively()
    }

    @Test fun aMissingOrReadableIdentityNeedsNoRepair() {
        assertFalse(IdentityAccessRepair.isLocked(identity))
        Files.write(identity, byteArrayOf(1, 2, 3))
        assertFalse(IdentityAccessRepair.isLocked(identity))
        var asked = false
        assertTrue(IdentityAccessRepair.ensureAccessible(identity, account, ask = { asked = true; true }, tell = {}, repair = { _, _ -> }, load = {}))
        assertFalse(asked, "nothing to ask about")
    }

    @Test fun aDirectoryOrLinkIsNotTreatedAsLocked() {
        Files.createDirectory(identity)
        assertFalse(IdentityAccessRepair.isLocked(identity), "the repair can't help with a folder")
    }

    @Test fun anUnreadableIdentityAsksAndCarriesOnOnlyOnceRepaired() {
        if (!windows) return
        Files.write(identity, byteArrayOf(1, 2, 3))
        lock(identity)
        assertTrue(IdentityAccessRepair.isLocked(identity))

        var told = ""
        assertFalse(IdentityAccessRepair.ensureAccessible(identity, account, ask = { false }, tell = { told = it }, repair = { _, _ -> }, load = {}),
            "Quit closes SyncDows")
        assertEquals("", told)

        assertFalse(IdentityAccessRepair.ensureAccessible(identity, account, ask = { true }, tell = { told = it }, repair = { _, _ -> }, load = {}),
            "a repair that changed nothing does not count")
        assertTrue("icacls" in told && identity.toString() in told && "PC\\someone" in told, told)

        var repaired: Pair<Path, String>? = null
        assertTrue(IdentityAccessRepair.ensureAccessible(identity, account, ask = { true }, tell = {}, repair = { file, sid ->
            repaired = file to sid
            unlock(identity)
        }, load = {}))
        assertEquals(identity to account.sid, repaired, "only the identity is repaired, for this account's SID")
    }

    @Test fun anIdentityThatFailsToLoadIsExplainedNotSilent() {
        Files.write(identity, byteArrayOf(1, 2, 3))
        var told = ""
        assertFalse(IdentityAccessRepair.ensureAccessible(identity, account, ask = { true }, tell = { told = it }, repair = { _, _ -> },
            load = { error("broken key store") }))
        assertTrue("broken key store" in told, told)
    }

    @Test fun theRepairScriptCarriesThePathEncodedAndTouchesOnlyThatFile() {
        val path = Path.of("C:\\Users\\o’brien';calc;'\\AppData\\Local\\Fullm3t41\\SyncDows\\identity.p12")
        val script = IdentityAccessRepair.repairScript(path, account.sid)
        assertFalse("calc" in script, "the path never appears as text")
        val encodedPath = Regex("FromBase64String\\('([A-Za-z0-9+/=]+)'\\)").find(script)!!.groupValues[1]
        assertEquals(path.toString(), String(Base64.getDecoder().decode(encodedPath), StandardCharsets.UTF_16LE))
        assertTrue("'*${account.sid}'" in script && "/inheritance:r" in script && "ReparsePoint" in script, script)
        assertFalse("/T" in script, "never recursive")
        assertFailsWith<IllegalArgumentException> { IdentityAccessRepair.repairScript(path, "S-1-5'; calc; '") }

        val command = IdentityAccessRepair.elevatedCommand(script)
        assertEquals("powershell.exe", command.first())
        val encoded = Regex("'-EncodedCommand','([A-Za-z0-9+/=]+)'").find(command.last())!!.groupValues[1]
        assertEquals(script, String(Base64.getDecoder().decode(encoded), StandardCharsets.UTF_16LE))
        assertTrue("-Verb RunAs" in command.last() && "exit 1223" in command.last())
    }

    @Test fun theIdentityIsLockedToTheSignedInUser() {
        if (!windows) return
        val current = assertNotNull(WindowsAccount.current(), "the token names this account")
        Files.write(identity, byteArrayOf(1, 2, 3))
        WindowsDeviceIdentity.enforceOwnerOnlyPermissions(identity)
        val view = Files.getFileAttributeView(identity, AclFileAttributeView::class.java)
        val user = identity.fileSystem.userPrincipalLookupService.lookupPrincipalByName(current.qualifiedName)
        assertEquals(listOf(user), view.acl.map { it.principal() })
        assertEquals(user, view.owner)
        assertFalse(IdentityAccessRepair.isLocked(identity))
    }

    /** No access for anyone; as the owner this test can still put access back. */
    private fun lock(path: Path) {
        Files.getFileAttributeView(path, AclFileAttributeView::class.java).acl = emptyList()
    }

    private fun unlock(path: Path) {
        val view = Files.getFileAttributeView(path, AclFileAttributeView::class.java) ?: return
        view.acl = listOf(AclEntry.newBuilder().setType(AclEntryType.ALLOW).setPrincipal(view.owner)
            .setPermissions(EnumSet.allOf(AclEntryPermission::class.java)).build())
    }
}
