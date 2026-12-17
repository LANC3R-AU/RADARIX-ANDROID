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
 @get:Rule val compose=createAndroidComposeRule<MainActivity>()

 @Test fun browseAndManualLocationWithoutPermission(){
 compose.waitUntil(15000){compose.onAllNodesWithText("Find a channel").fetchSemanticsNodes().isNotEmpty()}
 compose.onNodeWithText("Directory").performClick()
 compose.onNodeWithText("Search channels and places").performTextInput("Cairns")
 compose.onNodeWithText("Cairns Airport (YBCS)").performScrollTo().assertExists()
 compose.onNodeWithContentDescription("Favourite Cairns Airport (YBCS)").assertHasClickAction()
 compose.onNodeWithText("Nearby").performClick()
 compose.onNodeWithText("Choose city").performClick()
 compose.onNodeWithText("Cairns").performClick()
 compose.onNodeWithText("Using a city centre.").assertExists()
 }

 @Test fun migrateAndRetainFavourites()=runBlocking{
 val ctx=ApplicationProvider.getApplicationContext<Context>()
 val file="migration-test.db"
 ctx.deleteDatabase(file)
 ctx.openOrCreateDatabase(file,0,null).use{
 it.execSQL("CREATE TABLE Entry (id TEXT NOT NULL PRIMARY KEY,name TEXT NOT NULL,payload BLOB,favourite INTEGER NOT NULL,recent INTEGER NOT NULL)")
 it.execSQL("INSERT INTO Entry VALUES('29429','',null,1,22)")
 it.version=1
 }
 val db=Room.databaseBuilder(ctx,LibraryDb::class.java,file).addMigrations(LibraryDb.collectionsMigration).build()
 try{
 val dao=db.dao()
 assertTrue(dao.entry("29429")!!.favourite)
 dao.add(Membership("29429","NSW"))
 assertEquals("NSW",dao.groups().first().single().label)
 dao.clearHistory()
 assertEquals(0L,dao.entry("29429")!!.recent)
 }finally{db.close();ctx.deleteDatabase(file)}
 }

 @Test fun encryptionAndSettingsRoundTrip(){
 val vault=Vault()
 val c=Channel("Validation","https://example.org/stream")
 val encrypted=vault.seal(c)
 val row=Entry(c.id,c.name,encrypted)
 assertEquals(c,vault.open(row))
 encrypted[15]=(encrypted[15].toInt() xor 1).toByte()
 assertTrue(runCatching{vault.open(row)}.isFailure)
 val o=Options(theme="Light",saved=setOf("Australia"))
 assertEquals(o,Options.parse(o.export()))
 assertTrue(runCatching{Options.parse(o.export().replace("Light","unknown"))}.isFailure)
 }

 @Test fun playerConnectsAndRejectsUnknownMedia()=runBlocking{
 val future=compose.activity.controller()
 val controller=withTimeout(12000){future.await()}
 withContext(Dispatchers.Main){
 controller.setMediaItem(androidx.media3.common.MediaItem.fromUri("https://example.org/unlisted"))
 }
 delay(1000)
 withContext(Dispatchers.Main){
 assertNull(controller.currentMediaItem)
 controller.release()
 }
 }
}
