package dev.paseo.drive

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

data class Host(val name: String, val url: String, val password: String)

/** Authenticated records. A failed read must never become an empty replacement record. */
class Vault(context: Context) {
    private val prefs = context.getSharedPreferences("drive-private", Context.MODE_PRIVATE)

    var hosts: List<Host>
        get() = read("hosts").let { array ->
            List(array.length()) { i ->
                val item = array.getJSONObject(i)
                Host(item.getString("name"), item.getString("url"), item.getString("password"))
            }
        }
        set(value) = write("hosts", JSONArray(value.map {
            JSONObject().put("name", it.name).put("url", it.url).put("password", it.password)
        }))

    var notes: List<String>
        get() = read("notes").let { array -> List(array.length()) { array.getString(it) } }
        set(value) = write("notes", JSONArray(value))

    private fun read(name: String): JSONArray {
        val payload = prefs.getString(name, null) ?: return JSONArray()
        val bytes = Base64.decode(payload, Base64.NO_WRAP)
        require(bytes.size >= IV_SIZE + 16)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes, 0, IV_SIZE))
        cipher.updateAAD(name.toByteArray())
        return JSONArray(String(cipher.doFinal(bytes, IV_SIZE, bytes.size - IV_SIZE), Charsets.UTF_8))
    }

    private fun write(name: String, value: JSONArray) {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key())
        check(cipher.iv.size == IV_SIZE)
        cipher.updateAAD(name.toByteArray())
        val bytes = cipher.iv + cipher.doFinal(value.toString().toByteArray())
        check(prefs.edit().putString(name, Base64.encodeToString(bytes, Base64.NO_WRAP)).commit())
    }

    private companion object {
        const val ALIAS = "paseo-drive-v1"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_SIZE = 12

        @Synchronized
        fun key(): SecretKey {
            val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            if (store.containsAlias(ALIAS)) return store.getKey(ALIAS, null) as SecretKey
            val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
            generator.init(
                KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setKeySize(256)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .build()
            )
            return generator.generateKey()
        }
    }
}
