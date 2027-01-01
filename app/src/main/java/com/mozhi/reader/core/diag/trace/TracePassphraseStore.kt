package com.mozhi.reader.core.diag.trace

import com.mozhi.reader.core.security.ApiKeyStore
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 用户自定义的默认追踪口令，保存在 Android 加密存储里；不写日志、不进追踪包、
 * 不进入 WorkManager 输入，也不写入仓库。修改后旧密文仍需旧口令解密。
 */
@Singleton
class TracePassphraseStore @Inject constructor(
    private val apiKeyStore: ApiKeyStore
) {
    fun defaultPassphrase(): String? =
        apiKeyStore.get(ALIAS)?.takeIf { it.length >= MIN_LENGTH }

    fun saveDefault(value: String) {
        require(value.length >= MIN_LENGTH) { "默认口令至少 $MIN_LENGTH 位" }
        apiKeyStore.put(ALIAS, value)
    }

    fun clearDefault() {
        apiKeyStore.remove(ALIAS)
    }

    companion object {
        const val MIN_LENGTH = 8
        private const val ALIAS = "trace_default_passphrase"
    }
}
