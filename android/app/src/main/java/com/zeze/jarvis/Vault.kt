package com.zeze.jarvis

import android.content.Context
import android.security.keystore.*
import java.security.KeyStore
import javax.crypto.*
import javax.crypto.spec.GCMParameterSpec

class Vault(ctx: Context) {
    private val file = ctx.noBackupFilesDir.resolve("credential")
    private val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    val configured get() = file.exists()
    fun clear() {
        if (file.exists()) check(file.delete())
        store.deleteEntry("jarvis")
    }
    fun save(value: String) {
        val key = store.getKey("jarvis", null) ?: KeyGenerator.getInstance("AES","AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder("jarvis", KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes("GCM").setEncryptionPaddings("NoPadding").build())
            generateKey()
        }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        val temp = file.resolveSibling("credential.tmp")
        temp.writeBytes(cipher.iv + cipher.doFinal(value.toByteArray()))
        check(temp.renameTo(file))
    }
    fun read(): String {
        val bytes = file.readBytes()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, store.getKey("jarvis",null), GCMParameterSpec(128,bytes,0,12))
        return String(cipher.doFinal(bytes,12,bytes.size-12))
    }
}
