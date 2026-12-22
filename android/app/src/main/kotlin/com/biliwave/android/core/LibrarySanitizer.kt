package com.biliwave.android.core

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Handles cross-platform `library.json` v1 export/import with strict credential redaction (ADR-002 / ADR-003).
 *
 * Sensitive fields (`sessdata`, `biliJct`, `SESSDATA`, `bili_jct`, `SessionToken`) are stripped
 * on both export and import so cookies never leak across devices or into shared playlist backups.
 */
object LibrarySanitizer {

    val SENSITIVE_KEYS = setOf(
        "sessdata",
        "SESSDATA",
        "biliJct",
        "bili_jct",
        "SessionToken",
        "sessionToken",
        "cookie",
        "Cookie",
    )

    val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
        coerceInputValues = true
    }

    /**
     * Serializes a [LibraryDocumentV1] into a sanitized `library.json` v1 string.
     * Guarantees zero sensitive cookie/token fields in output.
     */
    fun exportSanitized(document: LibraryDocumentV1): String {
        val sanitizedSettings = document.settings.copy(
            dedeUserId = "",
            user = null,
            hasCookie = false,
        )
        val cleanDoc = document.copy(
            version = 1,
            settings = sanitizedSettings,
        )
        val raw = json.encodeToString(cleanDoc)
        val parsed = json.parseToJsonElement(raw).jsonObject
        val stripped = stripSensitiveKeysRecursive(parsed)
        return json.encodeToString(JsonObject.serializer(), stripped)
    }

    /**
     * Parses an imported `library.json` v1 string while discarding any sensitive cookie fields.
     * Throws [IllegalArgumentException] if the document is not valid JSON or has an unsupported version.
     */
    fun parseSanitizedImport(rawJson: String): LibraryDocumentV1 {
        require(rawJson.isNotBlank()) { "导入的 library.json 不能为空" }
        val root = runCatching { json.parseToJsonElement(rawJson).jsonObject }
            .getOrElse { throw IllegalArgumentException("无法解析 library.json：JSON 格式无效", it) }

        val version = root["version"]?.jsonPrimitive?.intOrNull ?: 1
        require(version == 1) { "不支持的 library.json 版本：$version（仅支持 v1）" }

        val stripped = stripSensitiveKeysRecursive(root)
        val doc = json.decodeFromJsonElement(LibraryDocumentV1.serializer(), stripped)
        return doc.copy(
            version = 1,
            settings = doc.settings.copy(
                dedeUserId = "",
                user = null,
                hasCookie = false,
                priorityUps = doc.settings.priorityUps.ifEmpty { SettingsViewData.defaultPriorityUps() },
            ),
        )
    }

    private fun stripSensitiveKeysRecursive(obj: JsonObject): JsonObject = buildJsonObject {
        for ((key, value) in obj) {
            if (key in SENSITIVE_KEYS) continue
            when (value) {
                is JsonObject -> put(key, stripSensitiveKeysRecursive(value))
                else -> put(key, value)
            }
        }
    }
}
