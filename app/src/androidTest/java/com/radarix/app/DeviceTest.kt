package com.radarix.app

import android.content.Context
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.guava.await
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DeviceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun browseAndManualLocationWithoutPermission() {
        compose.waitUntil(15000) {
            compose.onAllNodesWithText("Find a channel").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("Directory").performClick()
        compose.onNodeWithText("Search channels and places").performTextInput("Cairns")
        compose.onNodeWithText("Cairns Airport (YBCS)").performScrollTo().assertExists()
        compose
            .onNodeWithContentDescription("Favourite Cairns Airport (YBCS)")
            .assertHasClickAction()
        compose.onNodeWithText("Nearby").performClick()
        compose.onNodeWithText("Choose city").performClick()
        compose.onNodeWithText("Cairns").performClick()
        compose.onNodeWithText("Using a city centre.").assertExists()
    }

    @Test
    fun migrateAndRetainFavourites() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val file = "migration-test.db"
        ctx.deleteDatabase(file)
        ctx.openOrCreateDatabase(file, 0, null).use {
            it.execSQL(
                "CREATE TABLE Entry (id TEXT NOT NULL PRIMARY KEY,name TEXT NOT NULL,payload BLOB,favourite INTEGER NOT NULL,recent INTEGER NOT NULL)"
            )
            it.execSQL("INSERT INTO Entry VALUES('29429','',null,1,22)")
            it.version = 1
        }
        val db =
            Room.databaseBuilder(ctx, LibraryDb::class.java, file)
                .addMigrations(LibraryDb.collectionsMigration)
                .build()
        try {
            val dao = db.dao()
            assertTrue(dao.entry("29429")!!.favourite)
            dao.add(Membership("29429", "NSW"))
            assertEquals("NSW", dao.groups().first().single().label)
            dao.clearHistory()
            assertEquals(0L, dao.entry("29429")!!.recent)
        } finally {
            db.close()
            ctx.deleteDatabase(file)
        }
    }

    @Test
    fun encryptionAndSettingsRoundTrip() {
        val vault = Vault()
        val c = Channel("Validation", "https://example.org/stream")
        val encrypted = vault.seal(c)
        val row = Entry(c.id, c.name, encrypted)
        assertEquals(c, vault.open(row))
        encrypted[15] = (encrypted[15].toInt() xor 1).toByte()
        assertTrue(runCatching { vault.open(row) }.isFailure)
        val o = Options(theme = "Light", saved = setOf("Australia"))
        assertEquals(o, Options.parse(o.export()))
        assertTrue(runCatching { Options.parse(o.export().replace("Light", "unknown")) }.isFailure)
    }

    @Test
    fun playerConnectsAndRejectsUnknownMedia() = runBlocking {
        val app = compose.activity.application as RadarApp
        val fixture = Channel("URI validation", "https://example.org/test")
        val controller = withTimeout(12000) { app.controller().await() }
        try {
            app.repository.add(fixture)
            withTimeout(10000) { app.repository.library.first { it?.find(fixture.id) != null } }
            // Select only. Never prepare, play or connect to the test URI.
            withContext(Dispatchers.Main) { controller.setMediaItem(fixture.media()) }
            withTimeout(10000) { app.engine.health.first { it.id == fixture.id } }
            withContext(Dispatchers.Main) {
                controller.setMediaItem(
                    androidx.media3.common.MediaItem.fromUri("https://example.org/unlisted")
                )
            }
            // MediaController masks pending commands locally. Verify ExoPlayer's transition
            // and the queue seen by a newly connected observer.
            withTimeout(10000) { app.engine.health.first { it.id == null } }
            val observer = withTimeout(12000) { app.controller().await() }
            withContext(Dispatchers.Main) {
                try {
                    assertEquals(0, observer.mediaItemCount)
                } finally {
                    observer.release()
                }
            }
        } finally {
            withContext(Dispatchers.Main) {
                controller.clearMediaItems()
                controller.release()
            }
            app.repository.remove(fixture.id)
        }
    }

    @Test
    fun refusedConnectionRetriesThenCancelsOnStop() = runBlocking {
        val app = compose.activity.application as RadarApp
        // Reserve then close an ephemeral loopback port. No external requests or test audio.
        val port =
            java.net.ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1")).use {
                it.localPort
            }
        val fixture = Channel("Transport test", "https://127.0.0.1:$port/")
        val controller = withTimeout(12000) { app.controller().await() }
        try {
            app.repository.add(fixture)
            withTimeout(10000) { app.repository.library.first { it?.find(fixture.id) != null } }
            withContext(Dispatchers.Main) {
                controller.setMediaItem(fixture.media())
                controller.prepare()
                controller.play()
            }
            val failure =
                withTimeout(45000) {
                    app.engine.health.first {
                        it.id == fixture.id && it.retry.startsWith("Retry 2 ")
                    }
                }
            assertTrue(failure.error.isNotBlank())
            assertFalse(failure.playing)
            withContext(Dispatchers.Main) {
                controller.pause()
                controller.stop()
                controller.clearMediaItems()
            }
            withTimeout(5000) { app.engine.health.first { it.id == null } }
            delay(2300)
            assertTrue(app.engine.health.value.retry.isEmpty())
            assertNull(app.engine.health.value.id)
            assertFalse(app.repository.library.value!!.recent.contains(fixture))
        } finally {
            withContext(Dispatchers.Main) {
                controller.pause()
                controller.clearMediaItems()
                controller.release()
            }
            app.repository.remove(fixture.id)
        }
    }

    @Test
    fun releaseChannelsAndPackageCheck() {
        val raw =
            """[{"tag_name":"v2.0.0-rc.1","prerelease":true,"assets":[{"name":"RADARIX-v2.0.0-rc.1.apk"},{"name":"SHA256SUMS"}]},{"tag_name":"v1.1.0","assets":[{"name":"RADARIX-v1.1.0.apk"},{"name":"SHA256SUMS"}]}]"""
        assertEquals("v1.1.0", releases(raw, false)?.tag)
        assertEquals("v2.0.0-rc.1", releases(raw, true)?.tag)
        assertNull(releases(raw.replace("SHA256SUMS", "invalid"), true))
        val app = compose.activity.application
        assertFalse(
            compatible(app, java.io.File(app.applicationInfo.sourceDir), BuildConfig.VERSION_NAME)
        )
    }
}
