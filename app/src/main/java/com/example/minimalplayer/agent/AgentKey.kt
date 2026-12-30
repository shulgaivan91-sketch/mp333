package com.example.minimalplayer.agent

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONObject
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Ключ Qwen берётся из JSON-файла и хранится зашифрованным ключом Android Keystore. */
object AgentKey {
    data class Config(val apiKey: String, val baseUrl: String, val model: String)

    private fun prefs(c: Context) = c.getSharedPreferences("agent", Context.MODE_PRIVATE)

    private fun secret(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey("agent_key", null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder("agent_key", KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build()
        )
        return gen.generateKey()
    }

    /**
     * Сохраняет ключ из JSON-файла.
     * @return null — всё хорошо; иначе текст ошибки для экрана настроек.
     */
    fun importJson(c: Context, text: String): String? = runCatching {
        val json = JSONObject(text.removePrefix("\uFEFF"))
        if (json.optString("qwen_api_key").isBlank()) return@runCatching "В файле нет qwen_api_key"
        val base = json.optString("base_url").trim()
        // ключ уходит только на защищённый адрес
        if (base.isNotEmpty() && !base.startsWith("https://")) return@runCatching "Адрес base_url должен начинаться с https://"
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, secret()) }
        val data = cipher.doFinal(json.toString().toByteArray())
        prefs(c).edit()
            .putString("iv", Base64.encodeToString(cipher.iv, Base64.NO_WRAP))
            .putString("data", Base64.encodeToString(data, Base64.NO_WRAP))
            .apply()
        ""
    }.getOrElse { "Не получилось прочитать файл" }.ifEmpty { null }

    fun load(c: Context): Config? = runCatching {
        val iv = Base64.decode(prefs(c).getString("iv", null)!!, Base64.NO_WRAP)
        val data = Base64.decode(prefs(c).getString("data", null)!!, Base64.NO_WRAP)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, secret(), GCMParameterSpec(128, iv)) }
        val json = JSONObject(String(cipher.doFinal(data)))
        val base = json.optString("base_url").ifBlank { "https://dashscope-intl.aliyuncs.com/compatible-mode/v1" }.trim().trimEnd('/')
        require(base.startsWith("https://")) { "base_url должен начинаться с https://" }
        Config(
            json.getString("qwen_api_key").trim(),
            base,
            json.optString("model").ifBlank { "qwen-plus" }
        )
    }.getOrNull()
}
