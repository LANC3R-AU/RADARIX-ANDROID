package com.radarix.app

import android.app.Application
import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import androidx.datastore.preferences.core.*
import androidx.datastore.preferences.preferencesDataStore
import androidx.room.*
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.json.JSONArray
import org.json.JSONObject

@Entity
data class Entry(
    @PrimaryKey val id: String,
    val name: String = "",
    val payload: ByteArray? = null,
    val favourite: Boolean = false,
    val recent: Long = 0,
)

@Entity(primaryKeys = ["id", "label"]) data class Membership(val id: String, val label: String)

@Dao
interface LibraryDao {
    @Query("SELECT * FROM Entry") fun entries(): Flow<List<Entry>>

    @Query("SELECT * FROM Membership") fun groups(): Flow<List<Membership>>

    @Query("SELECT * FROM Entry WHERE id=:id") suspend fun entry(id: String): Entry?

    @Upsert suspend fun save(entry: Entry)

    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun add(item: Membership)

    @Delete suspend fun remove(item: Membership)

    @Query("DELETE FROM Membership WHERE id=:id") suspend fun detach(id: String)

    @Query("DELETE FROM Entry WHERE id=:id") suspend fun delete(id: String)

    @Query("UPDATE Entry SET recent=0 WHERE recent>0") suspend fun clearHistory()

    @Query(
        "UPDATE Entry SET recent=0 WHERE id NOT IN (SELECT id FROM Entry ORDER BY recent DESC LIMIT 40)"
    )
    suspend fun trim()

    @Query("DELETE FROM Entry") suspend fun clear()

    @Query("DELETE FROM Membership") suspend fun clearGroups()
}

@Database(entities = [Entry::class, Membership::class], version = 2)
abstract class LibraryDb : RoomDatabase() {
    abstract fun dao(): LibraryDao

    companion object {
        val collectionsMigration =
            object : Migration(1, 2) {
                override fun migrate(db: SupportSQLiteDatabase) {
                    db.execSQL(
                        "CREATE TABLE IF NOT EXISTS Membership (id TEXT NOT NULL, label TEXT NOT NULL, PRIMARY KEY(id, label))"
                    )
                }
            }
    }
}

class Vault {
    private val store by lazy { KeyStore.getInstance("AndroidKeyStore").apply { load(null) } }
    private val alias = "radarix.streams"

    private fun key() =
        store.getKey(alias, null) as? SecretKey
            ?: KeyGenerator.getInstance("AES", "AndroidKeyStore")
                .apply {
                    init(
                        KeyGenParameterSpec.Builder(
                                alias,
                                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                            )
                            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                            .build()
                    )
                }
                .generateKey()

    @Synchronized
    fun seal(channel: Channel): ByteArray {
        require(!channel.hosted && validStream(channel.url))
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        cipher.updateAAD(channel.id.toByteArray())
        return cipher.iv + cipher.doFinal(channel.url.toByteArray())
    }

    @Synchronized
    fun open(entry: Entry): Channel {
        val bytes = requireNotNull(entry.payload)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes, 0, 12))
        cipher.updateAAD(entry.id.toByteArray())
        val url = String(cipher.doFinal(bytes, 12, bytes.size - 12), Charsets.UTF_8)
        return Channel(entry.name, url).also { require(validStream(url) && it.id == entry.id) }
    }

    @Synchronized
    fun destroy() {
        store.deleteEntry(alias)
    }
}

val Context.preferences by preferencesDataStore("options")

object Keys {
    val origin = stringPreferencesKey("origin")
    val city = stringPreferencesKey("city")
    val startPage = stringPreferencesKey("startPage")
    val alerts = booleanPreferencesKey("alerts")
    val preview = booleanPreferencesKey("preview")
    val automatic = booleanPreferencesKey("automatic")
    val economy = booleanPreferencesKey("economy")
    val wifi = booleanPreferencesKey("wifi")
    val radius = intPreferencesKey("radius")
    val area = stringPreferencesKey("area")
    val theme = stringPreferencesKey("theme")
    val reconnect = booleanPreferencesKey("reconnect")
    val buffer = intPreferencesKey("buffer")
    val startup = stringPreferencesKey("startup")
    val saved = stringSetPreferencesKey("regions")
    val migrated = booleanPreferencesKey("imported")
}

val themes = listOf("Dark", "AMOLED", "Light")
val buffers = listOf(5, 15, 30)

data class Options(
    val origin: String = "",
    val city: String = "",
    val startPage: String = "Home",
    val alerts: Boolean = true,
    val preview: Boolean = false,
    val automatic: Boolean = false,
    val economy: Boolean = false,
    val wifi: Boolean = false,
    val radius: Int = 50,
    val theme: String = "Dark",
    val area: String = "All regions",
    val reconnect: Boolean = true,
    val buffer: Int = 15,
    val startup: String = "",
    val saved: Set<String> = emptySet(),
) {
    fun export() =
        JSONObject()
            .put("format", 1)
            .put("city", city)
            .put("startPage", startPage)
            .put("alerts", alerts)
            .put("preview", preview)
            .put("automatic", automatic)
            .put("economy", economy)
            .put("wifi", wifi)
            .put("radius", radius)
            .put("theme", theme)
            .put("area", area)
            .put("reconnect", reconnect)
            .put("buffer", buffer)
            .put("saved", JSONArray(saved.toList()))
            .put("startup", startup)
            .toString(2)

    companion object {
        fun from(p: Preferences) =
            Options(
                p[Keys.origin] ?: "",
                p[Keys.city] ?: "",
                p[Keys.startPage] ?: "Home",
                p[Keys.alerts] ?: true,
                p[Keys.preview] ?: false,
                p[Keys.automatic] ?: false,
                p[Keys.economy] ?: false,
                p[Keys.wifi] ?: false,
                p[Keys.radius] ?: 50,
                p[Keys.theme] ?: "Dark",
                p[Keys.area] ?: "All regions",
                p[Keys.reconnect] ?: true,
                p[Keys.buffer] ?: 15,
                p[Keys.startup].orEmpty(),
                p[Keys.saved].orEmpty(),
            )

        fun parse(text: String): Options {
            val json = JSONObject(text)
            require(json.getInt("format") == 1)
            val saved = json.getJSONArray("saved")
            return Options(
                    "",
                    json.optString("city", ""),
                    json.optString("startPage", "Home"),
                    json.optBoolean("alerts", true),
                    json.optBoolean("preview", false),
                    json.optBoolean("automatic", false),
                    json.optBoolean("economy", false),
                    json.optBoolean("wifi", false),
                    json.optInt("radius", 50),
                    json.getString("theme"),
                    json.getString("area"),
                    json.getBoolean("reconnect"),
                    json.getInt("buffer"),
                    json.optString("startup"),
                    (0 until saved.length()).map { saved.getString(it) }.toSet(),
                )
                .also {
                    require(
                        it.radius in 5..250 &&
                            it.startPage in listOf("Home", "Browse", "Map", "Saved") &&
                            (it.city.isEmpty() || places.values.any { p -> p.name == it.city }) &&
                            it.theme in themes &&
                            it.area in regions &&
                            it.buffer in buffers &&
                            regions.containsAll(it.saved)
                    )
                    require(it.startup.isEmpty() || it.startup.matches(Regex("[0-9a-f]{64}")))
                }
        }
    }
}

data class Library(
    val channels: List<Channel> = emptyList(),
    val entries: Map<String, Entry> = emptyMap(),
    val groups: List<Membership> = emptyList(),
    val unreadable: Int = 0,
) {
    val recent
        get() =
            channels
                .filter { (entries[it.id]?.recent ?: 0) > 0 }
                .sortedByDescending { entries[it.id]?.recent }

    val direct
        get() = channels.filterNot { it.hosted }

    fun find(id: String?) = channels.find { it.id == id }
}

class Repository(
    private val context: Context,
    private val db: LibraryDb,
    private val vault: Vault,
    private val provider: FeedProvider,
    scope: CoroutineScope,
) {
    val dao = db.dao()
    private val store = context.preferences
    val error = MutableStateFlow<String?>(null)
    val options =
        store.data
            .map(Options::from)
            .catch {
                error.value = "Settings unavailable"
                emit(Options())
            }
            .stateIn(scope, SharingStarted.Eagerly, Options())
    val remote = ExternalDirectory(context, options, scope)
    val library =
        flow {
                migrate()
                val listed = provider.cached()
                emitAll(
                    combine(dao.entries(), dao.groups(), remote.channels) { rows, groups, extra ->
                        val encrypted = rows.filter { it.payload != null }
                        val custom =
                            encrypted.mapNotNull { runCatching { vault.open(it) }.getOrNull() }
                        Library(
                            listed + extra + custom,
                            rows.associateBy { it.id },
                            groups,
                            encrypted.size - custom.size,
                        )
                    }
                )
            }
            .flowOn(Dispatchers.IO)
            .catch { error.value = "Library unavailable. Restart or clear local data." }
            .stateIn(scope, SharingStarted.Eagerly, null)

    suspend fun update(transform: (Options) -> Options) {
        store.edit { p ->
            val o = transform(Options.from(p))
            p[Keys.radius] = o.radius
            p[Keys.wifi] = o.wifi
            p[Keys.economy] = o.economy
            p[Keys.automatic] = o.automatic
            p[Keys.preview] = o.preview
            p[Keys.alerts] = o.alerts
            p[Keys.startPage] = o.startPage
            p[Keys.city] = o.city
            p[Keys.origin] = o.origin
            p[Keys.area] = o.area
            p[Keys.theme] = o.theme
            p[Keys.saved] = o.saved
            p[Keys.startup] = o.startup
            p[Keys.reconnect] = o.reconnect
            p[Keys.buffer] = o.buffer
        }
    }

    suspend fun change(id: String, transform: (Entry) -> Entry) =
        db.withTransaction { dao.save(transform(dao.entry(id) ?: Entry(id))) }

    suspend fun add(c: Channel) {
        val payload = withContext(Dispatchers.IO) { vault.seal(c) }
        change(c.id) { it.copy(name = c.name, payload = payload) }
    }

    suspend fun record(id: String) =
        db.withTransaction {
            val row =
                dao.entry(id)
                    ?: if (library.value?.find(id)?.hosted == true) Entry(id)
                    else return@withTransaction
            dao.save(row.copy(recent = System.currentTimeMillis()))
            dao.trim()
        }

    suspend fun remove(id: String) {
        db.withTransaction {
            dao.detach(id)
            dao.delete(id)
        }
        update { if (it.startup == id) it.copy(startup = "") else it }
    }

    suspend fun wipe() =
        withContext(Dispatchers.IO) {
            db.withTransaction {
                dao.clear()
                dao.clearGroups()
            }
            remote.clear()
            vault.destroy()
            context.getSharedPreferences("radio", 0).edit().clear().commit()
            store.edit {
                it.clear()
                it[Keys.migrated] = true
            }
        }

    private suspend fun migrate() {
        val legacy = context.getSharedPreferences("radio", 0)
        if (store.data.first()[Keys.migrated] == true) return
        val custom = JSONObject(legacy.getString("custom", "{}")!!)
        legacy.getString("last_url", null)?.let { custom.put(it, "Saved stream") }
        val stars = legacy.getStringSet("stars", emptySet()).orEmpty()
        val history = JSONArray(legacy.getString("history", "[]"))
        val urls = (0 until history.length()).map { history.optString(it) }
        val channels =
            provider.cached() +
                custom
                    .keys()
                    .asSequence()
                    .filter(::validStream)
                    .map { Channel(custom.getString(it), it) }
                    .toList()
        db.withTransaction {
            for (c in channels) {
                val index = urls.indexOf(c.url)
                if (c.hosted && index < 0 && c.url !in stars) continue
                dao.save(
                    Entry(
                        c.id,
                        c.name,
                        if (c.hosted) null else vault.seal(c),
                        c.url in stars,
                        if (index < 0) 0L else System.currentTimeMillis() - index,
                    )
                )
            }
        }
        store.edit {
            it[Keys.area] =
                legacy.getString("area", null)?.takeIf { r -> r in regions } ?: "All regions"
            it[Keys.reconnect] = legacy.getBoolean("reconnect", true)
            it[Keys.migrated] = true
        }
        legacy.edit().clear().commit()
    }
}

class RadarApp : Application() {
    val engine = Engine()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val repository by lazy {
        Repository(
            this,
            Room.databaseBuilder(this, LibraryDb::class.java, "library.db")
                .addMigrations(LibraryDb.collectionsMigration)
                .build(),
            Vault(),
            Broadcastify,
            scope,
        )
    }
}
