package org.olliefms.cab

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.util.Log
import java.io.File
import java.security.KeyStore
import java.security.UnrecoverableKeyException
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import org.olliefms.cab.core.PairedTablet
import org.olliefms.sdk.OllieJson

/** Keeps the tablet's sign-in, encrypted with a key that never leaves this device's Keystore. */
class Vault(context: Context) {
    private val file = File(context.noBackupFilesDir, "paired")

    fun exists(): Boolean = file.exists()

    /**
     * Null when not paired, or when what was saved is lost for good: then the
     * tablet is paired again. Throws when the Keystore or disk fails, which may pass.
     */
    fun read(): PairedTablet? {
        if (!file.exists()) return null
        val bytes = file.readBytes()
        return try {
            val key = saved() ?: return null
            val cipher = Cipher.getInstance(CIPHER)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, bytes, 0, IV))
            OllieJson.decodeFromString(PairedTablet.serializer(), String(cipher.doFinal(bytes, IV, bytes.size - IV)))
        } catch (e: AEADBadTagException) {
            lost(e)
        } catch (e: KeyPermanentlyInvalidatedException) {
            lost(e)
        } catch (e: IllegalArgumentException) {
            // Cut short, or not what this app wrote.
            lost(e)
        }
    }

    private fun lost(e: Exception): PairedTablet? {
        Log.e("Cab", "The saved pairing is damaged", e)
        return null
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

    private fun saved(): SecretKey? =
        KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.getKey(ALIAS, null) as? SecretKey

    // To save with. A key that cannot be read is of no use to what is written now.
    private fun key(): SecretKey {
        val old = try {
            saved()
        } catch (e: UnrecoverableKeyException) {
            Log.w("Cab", "The old key is lost", e)
            KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry(ALIAS)
            null
        }
        return old ?: KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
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
