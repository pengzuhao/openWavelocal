package io.wavelocal.app.data

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import io.wavelocal.core.WavePersistedSnapshot
import io.wavelocal.core.WavePersistenceCodec

interface WaveStateStore {
    fun loadSnapshot(): WavePersistedSnapshot?
    fun saveSnapshot(snapshot: WavePersistedSnapshot)
    fun clear()
}

/**
 * Simple key-value storage abstraction so [WaveLocalPersistence] can run on real Android
 * SharedPreferences in production and on a pure JVM backing map in unit tests.
 */
interface KeyValueBacking {
    fun getString(key: String): String?
    fun allKeys(): Set<String>
    fun putString(key: String, value: String)
    fun remove(key: String)
    fun clearAll()
}

class SharedPrefsBacking(private val prefs: SharedPreferences) : KeyValueBacking {
    override fun getString(key: String): String? = prefs.getString(key, null)
    override fun allKeys(): Set<String> = prefs.all.keys
    override fun putString(key: String, value: String) {
        prefs.edit { putString(key, value) }
    }
    override fun remove(key: String) {
        prefs.edit { remove(key) }
    }
    override fun clearAll() {
        prefs.edit { clear() }
    }
}

class InMemoryKeyValueBacking : KeyValueBacking {
    val map: MutableMap<String, String> = linkedMapOf()
    override fun getString(key: String): String? = map[key]
    override fun allKeys(): Set<String> = map.keys.toSet()
    override fun putString(key: String, value: String) {
        map[key] = value
    }
    override fun remove(key: String) {
        map.remove(key)
    }
    override fun clearAll() {
        map.clear()
    }
}

/**
 * Disk persistence for WaveLocal using SharedPreferences/JSON for library, playlists,
 * custom EQ presets, active EQ preset, ReplayGain settings, and playback queue, paired
 * with Android Keystore AES-256-GCM encryption for server credentials.
 */
class WaveLocalPersistence(
    private val stateBacking: KeyValueBacking,
    private val credentialBacking: KeyValueBacking,
    private val cipher: CredentialCipher
) : WaveStateStore {

    constructor(
        context: Context,
        cipher: CredentialCipher = AndroidKeystoreAesGcmCipher()
    ) : this(
        stateBacking = SharedPrefsBacking(
            context.applicationContext.getSharedPreferences(PREFS_STATE, Context.MODE_PRIVATE)
        ),
        credentialBacking = SharedPrefsBacking(
            context.applicationContext.getSharedPreferences(PREFS_CREDS, Context.MODE_PRIVATE)
        ),
        cipher = cipher
    )

    override fun loadSnapshot(): WavePersistedSnapshot? {
        val rawJson = stateBacking.getString(KEY_SNAPSHOT_JSON) ?: return null
        val decoded = runCatching { WavePersistenceCodec.decode(rawJson) }.getOrNull() ?: return null
        val hydratedServers = decoded.servers.map { srv ->
            val enc = credentialBacking.getString(credKey(srv.id))
            val password = if (!enc.isNullOrEmpty()) cipher.decrypt(enc).orEmpty() else ""
            srv.copy(password = password)
        }
        return decoded.copy(servers = hydratedServers)
    }

    override fun saveSnapshot(snapshot: WavePersistedSnapshot) {
        // WavePersistenceCodec.encode strictly omits plaintext passwords
        val json = WavePersistenceCodec.encode(snapshot)
        stateBacking.putString(KEY_SNAPSHOT_JSON, json)

        val validCredKeys = mutableSetOf<String>()
        for (srv in snapshot.servers) {
            val key = credKey(srv.id)
            validCredKeys.add(key)
            if (srv.password.isEmpty()) {
                credentialBacking.remove(key)
            } else {
                val encrypted = runCatching { cipher.encrypt(srv.password) }.getOrNull()
                if (!encrypted.isNullOrEmpty()) {
                    credentialBacking.putString(key, encrypted)
                }
            }
        }

        // Remove stale credential entries for deleted servers
        for (existingKey in credentialBacking.allKeys()) {
            if (existingKey.startsWith(CRED_PREFIX) && existingKey !in validCredKeys) {
                credentialBacking.remove(existingKey)
            }
        }
    }

    override fun clear() {
        stateBacking.clearAll()
        credentialBacking.clearAll()
    }

    private fun credKey(serverId: String): String = "$CRED_PREFIX$serverId"

    companion object {
        private const val PREFS_STATE = "wavelocal_persisted_state_v1"
        private const val PREFS_CREDS = "wavelocal_encrypted_creds_v1"
        private const val KEY_SNAPSHOT_JSON = "snapshot_json"
        private const val CRED_PREFIX = "srv_pwd_"
    }
}

class InMemoryWaveStateStore(
    initial: WavePersistedSnapshot? = null
) : WaveStateStore {
    private var snapshot: WavePersistedSnapshot? = initial
    var saveCount: Int = 0
        private set

    override fun loadSnapshot(): WavePersistedSnapshot? = snapshot

    override fun saveSnapshot(snapshot: WavePersistedSnapshot) {
        this.snapshot = snapshot
        saveCount++
    }

    override fun clear() {
        snapshot = null
    }
}
