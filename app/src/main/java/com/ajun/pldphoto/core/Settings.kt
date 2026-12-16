package com.ajun.pldphoto.core

import android.content.Context

/**
 * 本地设置。只存两样：DeepSeek API Key 和模型名。
 *
 * Key 保存在应用私有 SharedPreferences 里（/data/data/<包名>/shared_prefs），
 * 不进相册、不进日志、不随分享外发。换手机或重装需要重新填。
 */
class Settings(context: Context) {

    private val sp = context.applicationContext
        .getSharedPreferences("pldphoto", Context.MODE_PRIVATE)

    var apiKey: String
        get() = sp.getString(KEY_API, "") ?: ""
        set(value) {
            sp.edit().putString(KEY_API, value.trim()).apply()
        }

    var model: String
        get() = sp.getString(KEY_MODEL, DEFAULT_MODEL) ?: DEFAULT_MODEL
        set(value) {
            sp.edit().putString(KEY_MODEL, value.ifBlank { DEFAULT_MODEL }).apply()
        }

    val hasKey: Boolean get() = apiKey.isNotBlank()

    companion object {
        private const val KEY_API = "deepseek_api_key"
        private const val KEY_MODEL = "deepseek_model"
        const val DEFAULT_MODEL = "deepseek-chat"
        const val BASE_URL = "https://api.deepseek.com"
    }
}
