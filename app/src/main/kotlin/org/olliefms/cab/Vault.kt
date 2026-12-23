package org.olliefms.cab

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Log
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import org.olliefms.cab.core.PairedTablet
import org.olliefms.sdk.OllieJson

/** Keeps the tablet's sign-in, encrypted with a key that never leaves this device's Keystore. */
class Vault(context: Context) {
    private val file = File(context.noBackupFilesDir, "paired")

    /** Null when not paired, or when the Keystore lost its key: then the tablet is paired again. */
    fun read(): PairedTablet? {
        if (!file.exists()) return null
        return try {
            val bytes = file.readBytes()
            val cipher = Cipher.getInstance(CIPHER)
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes, 0, IV))
            OllieJson.decodeFromString(PairedTablet.serializer(), String(cipher.doFinal(bytes, IV, bytes.size - IV)))
        } catch (e: Exception) {
            Log.e("Cab", "The saved pairing cannot be read", e)
            null
        }
    }

    fun write(paired: PairedTablet) {
        val cipher = Cipher.getInstance(CIPHER)
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val temp = File(file.path + ".tmp")
        temp.outputStream().use {
            it.write(cipher.iv + cipher.doFinal(OllieJson.encodeToString(PairedTablet.serializer(), paired).toByteArray()))
            it.fd.sync()
        }
        check(temp.renameTo(file)) { "Cannot save the pairing" }
    }

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(
                KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .build(),
            )
            generateKey()
        }
    }

    private companion object {
        const val ALIAS = "pairing"
        const val CIPHER = "AES/GCM/NoPadding"
        const val IV = 12
    }
}
