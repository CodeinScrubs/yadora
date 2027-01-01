package com.example.data

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.OutputStream
import java.time.LocalDateTime
import java.util.UUID

/** The automatic backup's rules ([AutoBackup]): what is written, what is kept, what is never touched. */
class AutoBackupTest {

    /** A folder on the JVM file system, standing in for the learner's chosen folder. */
    private open class DirFolder(val dir: java.io.File) : AutoBackup.Folder {
        override fun list() = dir.listFiles().orEmpty().map { AutoBackup.Folder.Entry(it.name, it) }
        override fun create(name: String): AutoBackup.Folder.Entry? =
            java.io.File(dir, name).takeIf { it.createNewFile() }?.let { AutoBackup.Folder.Entry(name, it) }
        override fun openOutput(entry: AutoBackup.Folder.Entry): OutputStream = (entry.handle as java.io.File).outputStream()
        override fun delete(entry: AutoBackup.Folder.Entry) = (entry.handle as java.io.File).delete()
        override fun canRename(entry: AutoBackup.Folder.Entry) = true
        override fun rename(entry: AutoBackup.Folder.Entry, name: String): AutoBackup.Folder.Entry? {
            val to = java.io.File(dir, name)
            return if (!to.exists() && (entry.handle as java.io.File).renameTo(to)) AutoBackup.Folder.Entry(name, to) else null
        }
        fun names() = dir.list().orEmpty().sorted()
    }

    private fun folder() = DirFolder(kotlin.io.path.createTempDirectory("yadora-autobackup").toFile())
    private val owner = UUID.fromString("12345678-1234-4321-8123-123456789abc")
    private val t0: LocalDateTime = LocalDateTime.of(2026, 9, 24, 21, 30)

    @Test fun `a backup is a new dated file with the full contents`() = runBlocking {
        val f = folder()
        val out = AutoBackup.writeInto(f, owner, t0, topicCount = 12) { it.write("{\"backupVersion\":9}".toByteArray()) }
        assertEquals(AutoBackup.Outcome.Written("yadora_backup_2026-09-24_213000_$owner.json"), out)
        assertEquals("{\"backupVersion\":9}", java.io.File(f.dir, "yadora_backup_2026-09-24_213000_$owner.json").readText())
    }

    @Test fun `a write that fails part-way leaves no file behind and deletes nothing`() = runBlocking {
        val f = folder()
        AutoBackup.writeInto(f, owner, t0.minusDays(1), 12) { it.write(1) }
        val out = AutoBackup.writeInto(f, owner, t0, 12) { it.write("{\"half".toByteArray()); throw java.io.IOException("disk full") }
        assertTrue(out is AutoBackup.Outcome.Failed)
        assertEquals("only yesterday's good backup remains", listOf("yadora_backup_2026-09-23_213000_$owner.json"), f.names())
    }

    @Test fun `a backup that fails leaves the same day's earlier one in place`() = runBlocking {
        val f = folder()
        val old = AutoBackup.writeInto(f, owner, t0, 1) { it.write("previous".toByteArray()) }
        assertTrue(old is AutoBackup.Outcome.Written)
        val outcome = AutoBackup.writeInto(f, owner, t0.plusHours(1), 1) { out -> out.write(1); throw java.io.IOException("full") }
        assertEquals(AutoBackup.Outcome.Failed("full"), outcome)
        assertEquals(listOf(AutoBackup.fileName(t0, owner)), f.names())
        assertEquals("previous", f.dir.resolve(f.names().single()).readText())
    }

    /**
     * What a review leaves in a backup: its row and two events, the forecast (up to ~520 ASCII characters) and the
     * action beside it (~20). The budget of 2026-12-12 ran out at about 40,000 of them, two years at the default daily
     * limit, whatever the phone. A phone that gives an app 256 MB must hold several times that.
     */
    @Test fun `years of heavy study fit the restore budget of an ordinary phone`() {
        fun reviewsThatFit(maxMemory: Long): Int {
            val limits = BackupInput.Limits(BackupInput.heapBudget(maxMemory), enforce = false)
            limits.rows("studyUnits", 6_000)
            repeat(6_000) { limits.text("یادداشت ".repeat(40)) }
            val forecast = "x".repeat(460)
            var n = 0
            while (true) {
                limits.rows("reviewLogs", 1); limits.rows("eventLogs", 2); limits.text(forecast); limits.text("rating=Good session=PLAN")
                if (!limits.withinLimits) return n
                n++
            }
        }
        val ordinary = reviewsThatFit(256L * 1024 * 1024)
        assertTrue("a 256 MB phone restores $ordinary reviews", ordinary >= 100_000)
        val small = reviewsThatFit(128L * 1024 * 1024)
        assertTrue("a 128 MB phone restores $small reviews", small in 45_000 until ordinary)
    }

    @Test fun `the budget counts rows and text, and a record too large for the database is refused`() {
        val limits = BackupInput.Limits(budget = 10_000)
        limits.rows("studyUnits", 1)
        limits.text("a".repeat(8_000))
        assertTrue(limits.withinLimits)
        assertTrue("Persian text takes two bytes a character", runCatching { limits.text("ی".repeat(1_000)) }.exceptionOrNull() is BackupInput.Limit)
        assertFalse(limits.withinLimits)

        assertEquals(1L + 2 + 3 + 4, BackupInput.utf8Size("aی…😀"))
        assertEquals("aی…😀".toByteArray().size.toLong(), BackupInput.utf8Size("aی…😀"))
        BackupInput.Limits().recordText(BackupInput.MAX_RECORD_TEXT_BYTES.toLong())
        assertTrue(runCatching { BackupInput.Limits().recordText(BackupInput.MAX_RECORD_TEXT_BYTES + 1L) }.exceptionOrNull() is BackupInput.Limit)
    }

    @Test fun `an empty library is never backed up, so old backups are never rotated out by empty ones`() = runBlocking {
        val f = folder()
        AutoBackup.writeInto(f, owner, t0, 12) { it.write(1) }
        for (d in 1..40) {
            assertTrue(AutoBackup.writeInto(f, owner, t0.plusDays(d.toLong()), topicCount = 0) { it.write(1) } is AutoBackup.Outcome.Skipped)
        }
        assertEquals(listOf("yadora_backup_2026-09-24_213000_$owner.json"), f.names())
    }

    @Test fun `rotation keeps a week of days and six months, and never touches other files`() = runBlocking {
        val f = folder()
        java.io.File(f.dir, "notes.txt").writeText("mine")
        java.io.File(f.dir, "yadora_backup.json").writeText("a manual export")
        // A year of daily backups, two on some days.
        for (d in 0 until 365) {
            val at = t0.minusDays(364L - d)
            AutoBackup.writeInto(f, owner, at, 12) { it.write(1) }
            if (d % 10 == 0) AutoBackup.writeInto(f, owner, at.plusMinutes(30), 12) { it.write(2) }
        }
        val backups = f.names().filter { it.startsWith("yadora_backup_2") }
        assertTrue("foreign files untouched", "notes.txt" in f.names() && "yadora_backup.json" in f.names())
        // The last 7 days (one file each, the newest of the day) plus one per month for 6 months (the
        // current month's newest is already among the 7 days).
        val days = backups.map { it.substring(14, 24) }.toSet()
        assertEquals(backups.size, days.size)
        (0L until 7L).forEach { assertTrue("day -$it kept", t0.minusDays(it).toLocalDate().toString() in days) }
        val months = backups.map { it.substring(14, 21) }.toSet()
        assertEquals("six monthly checkpoints", 6, months.size)
        assertTrue("and nothing older than six months", backups.none { it.substring(14, 21) < "2026-04" })
        assertTrue("bounded", backups.size <= AutoBackup.KEEP_DAYS + AutoBackup.KEEP_MONTHS)
    }

    @Test fun `two installations sharing a folder rotate only their own backups and partials`() = runBlocking {
        val f = folder()
        val other = UUID.fromString("87654321-4321-4321-8123-cba987654321")
        val legacy = "yadora_backup_2026-09-24_080000.json"
        val foreignPartial = "yadora_partial_2026-09-24_080000_$other.json"
        val ownDuplicate = "yadora_backup_2026-09-24_080000_$owner (1).json"
        for (name in listOf(legacy, ownDuplicate)) java.io.File(f.dir, name).writeText(name)
        AutoBackup.writeInto(f, owner, t0, 1) { it.write("A1".toByteArray()) }
        AutoBackup.writeInto(f, other, t0, 1) { it.write("B1".toByteArray()) }
        java.io.File(f.dir, foreignPartial).writeText("B partial")
        AutoBackup.writeInto(f, owner, t0.plusHours(1), 1) { it.write("A2".toByteArray()) }
        assertFalse(ownDuplicate in f.names())
        assertFalse(AutoBackup.fileName(t0, owner) in f.names())
        assertEquals("B1", java.io.File(f.dir, AutoBackup.fileName(t0, other)).readText())
        assertEquals("A2", java.io.File(f.dir, AutoBackup.fileName(t0.plusHours(1), owner)).readText())
        assertEquals(legacy, java.io.File(f.dir, legacy).readText())
        assertEquals("B partial", java.io.File(f.dir, foreignPartial).readText())
    }

    @Test fun `the rotation rule alone`() {
        val names = listOf(
            "yadora_backup_2026-09-24_2130.json", "yadora_backup_2026-09-24_0800.json",
            "yadora_backup_2026-09-23_2130.json", "yadora_backup_2026-08-31_2130.json",
            "yadora_backup_2026-08-02_2130.json", "photo.jpg", "yadora_backup_2026-13-01_0000.json",
        )
        val doomed = AutoBackup.toDelete(names)
        assertEquals(listOf("yadora_backup_2026-09-24_0800.json"), doomed)
    }

    @Test fun `rotation recognizes minute-only dates and provider copies after ownership is checked`() {
        val names = listOf(
            "yadora_backup_2026-09-27_190312.json",      // current: to the second
            "yadora_backup_2026-09-27_1903.json",        // an older build's minute-only name, same day
            "yadora_backup_2026-09-27_1903 (1).json",    // the clash copy a storage provider renamed
            "yadora_backup_2026-09-26_2100.json",
            "yadora_backup (1).json", "notes (1).json",  // not backups: never touched
        )
        val doomed = AutoBackup.toDelete(names).toSet()
        assertEquals(setOf("yadora_backup_2026-09-27_1903.json", "yadora_backup_2026-09-27_1903 (1).json"), doomed)
    }

    /** Two backups seconds apart (the daily job and "Back up now") leave ONE file: the newer, holding the most. */
    @Test fun `two backups moments apart leave one file, the newer`() = runBlocking {
        val f = folder()
        AutoBackup.writeInto(f, owner, t0, 12) { it.write("{\"older\":1}".toByteArray()) }
        val out = AutoBackup.writeInto(f, owner, t0.plusSeconds(40), 12) { it.write("{\"newer\":1}".toByteArray()) }
        assertEquals(AutoBackup.Outcome.Written("yadora_backup_2026-09-24_213040_$owner.json"), out)
        assertEquals(listOf("yadora_backup_2026-09-24_213040_$owner.json"), f.names())
        assertEquals("{\"newer\":1}", java.io.File(f.dir, "yadora_backup_2026-09-24_213040_$owner.json").readText())
    }

    /**
     * A backup is written under a staged name and renamed only once complete, so a write the system kills half-way
     * can never leave a truncated file named like the day's backup, which the pruning would then keep in place of a
     * good one (an outside audit, 2026-10-02).
     */
    @Test fun `while a backup is written nothing is named like a backup`() = runBlocking {
        val f = folder()
        var during = emptyList<String>()
        val out = AutoBackup.writeInto(f, owner, t0, 12) { during = f.names(); it.write("{\"backupVersion\":9}".toByteArray()) }
        assertEquals(listOf("yadora_partial_2026-09-24_213000_$owner.json"), during)
        assertEquals(AutoBackup.Outcome.Written("yadora_backup_2026-09-24_213000_$owner.json"), out)
        assertEquals(listOf("yadora_backup_2026-09-24_213000_$owner.json"), f.names())
        assertEquals("{\"backupVersion\":9}", java.io.File(f.dir, "yadora_backup_2026-09-24_213000_$owner.json").readText())
    }

    @Test fun `a write killed half-way never displaces a good backup, and is cleaned up later`() = runBlocking {
        val f = folder()
        AutoBackup.writeInto(f, owner, t0.withHour(8), 12) { it.write("good".toByteArray()) }
        java.io.File(f.dir, "yadora_partial_2026-09-24_213000_$owner.json").writeText("{\"trunc") // what a killed write leaves
        AutoBackup.writeInto(f, owner, t0.plusDays(1), 12) { it.write("next".toByteArray()) }
        assertEquals(
            "the day keeps its good backup, and the stale staged file is gone",
            listOf("yadora_backup_2026-09-24_083000_$owner.json", "yadora_backup_2026-09-25_213000_$owner.json"), f.names(),
        )
    }

    @Test fun `a staged file younger than an hour is left alone`() = runBlocking {
        val f = folder()
        java.io.File(f.dir, "yadora_partial_2026-09-24_210000_$owner.json").writeText("{\"busy") // a recent write from this installation
        AutoBackup.writeInto(f, owner, t0, 12) { it.write(1) }
        assertTrue(f.names().contains("yadora_partial_2026-09-24_210000_$owner.json"))
    }

    @Test fun `a folder that cannot be listed afterwards does not turn a finished backup into a failure`() = runBlocking {
        val dir = kotlin.io.path.createTempDirectory("yadora-autobackup").toFile()
        val f = object : DirFolder(dir) { override fun list(): List<AutoBackup.Folder.Entry> = throw java.io.IOException("offline") }
        val outcome = AutoBackup.writeInto(f, owner, t0, 1) { it.write("whole".toByteArray()) }
        assertEquals(AutoBackup.Outcome.Written(AutoBackup.fileName(t0, owner)), outcome)
        assertEquals("whole", dir.resolve(AutoBackup.fileName(t0, owner)).readText())
    }

    @Test fun `a folder that cannot rename gets the backup under its real name`() = runBlocking {
        val f = object : DirFolder(kotlin.io.path.createTempDirectory("yadora-autobackup").toFile()) {
            override fun canRename(entry: AutoBackup.Folder.Entry) = false
        }
        val out = AutoBackup.writeInto(f, owner, t0, 12) { it.write("{}".toByteArray()) }
        assertEquals(AutoBackup.Outcome.Written("yadora_backup_2026-09-24_213000_$owner.json"), out)
        assertEquals(listOf("yadora_backup_2026-09-24_213000_$owner.json"), f.names())
    }

    @Test fun `a rename that fails after the write writes the real name instead`() = runBlocking {
        val f = object : DirFolder(kotlin.io.path.createTempDirectory("yadora-autobackup").toFile()) {
            override fun rename(entry: AutoBackup.Folder.Entry, name: String): AutoBackup.Folder.Entry? = null
        }
        val out = AutoBackup.writeInto(f, owner, t0, 12) { it.write("{\"full\":1}".toByteArray()) }
        assertEquals(AutoBackup.Outcome.Written("yadora_backup_2026-09-24_213000_$owner.json"), out)
        assertEquals(listOf("yadora_backup_2026-09-24_213000_$owner.json"), f.names())
        assertEquals("{\"full\":1}", java.io.File(f.dir, "yadora_backup_2026-09-24_213000_$owner.json").readText())
    }

    @Test fun `Back up now always writes, the daily job once a day`() {
        val now = 1_800_000_000_000L
        val min = 60_000L
        assertTrue("nothing yet: write", AutoBackup.shouldWrite(false, now, 0L))
        assertTrue("Back up now a minute after another: write, it must hold everything up to now",
            AutoBackup.shouldWrite(true, now, now - min))
        assertFalse("the daily job the same day: skip", AutoBackup.shouldWrite(false, now, now - min))
        assertTrue("the daily job a day later: write", AutoBackup.shouldWrite(false, now, now - 25 * 60 * min))
        assertTrue("a clock set back: write rather than trust a future stamp", AutoBackup.shouldWrite(false, now, now + 60 * min))
    }

    @Test fun `Today suggests automatic backup only when there is something to lose and at most monthly`() {
        val day = 86_400_000L
        val now = 1_800_000_000_000L
        assertFalse("too few topics", AutoBackup.shouldNudge(19, false, now, 0, 0))
        assertTrue(AutoBackup.shouldNudge(20, false, now, 0, 0))
        assertFalse("already on", AutoBackup.shouldNudge(500, true, now, 0, 0))
        assertFalse("a manual backup last week", AutoBackup.shouldNudge(500, false, now, now - 7 * day, 0))
        assertFalse("dismissed last week", AutoBackup.shouldNudge(500, false, now, 0, now - 7 * day))
        assertTrue("a month later it asks again", AutoBackup.shouldNudge(500, false, now, now - 31 * day, now - 31 * day))
    }
}
