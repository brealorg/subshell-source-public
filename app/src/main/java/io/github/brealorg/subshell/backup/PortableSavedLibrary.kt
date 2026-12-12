package io.github.brealorg.subshell.backup

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * SAVEDLIBRARY02_SAVED_LIBRARY_SCHEMA_V12_OPT_IN_V1 (owner 2026-12-10): the folders of one account
 * and, for each saved item, its id, title, community, author and link. Never the text or pictures:
 * those are on Reddit, and a backup must not keep what an author deletes there.
 */
data class PortableSavedLibrary(
    val folders: List<PortableSavedFolder> = emptyList(),
    /** Newest save first. */
    val items: List<PortableSavedItem> = emptyList(),
)

data class PortableSavedFolder(val id: String, val name: String)

data class PortableSavedItem(
    /** `t3_…` a post, `t1_…` a comment. */
    val fullname: String,
    val title: String,
    val community: String,
    val author: String,
    /** A path on Reddit, never an address on another site. */
    val permalink: String?,
    val folderIds: List<String> = emptyList(),
    /** A reader who hides NSFW must not meet it because it came from a backup. */
    val nsfw: Boolean = false,
    val deletedOnReddit: Boolean = false,
) {
    val isComment: Boolean get() = fullname.startsWith("t1_")

    /** The post it is, or is a comment on; null when a comment's link does not say. */
    val postId: String? get() =
        if (isComment) permalink?.let(REDDIT_THREAD_PATH::matchEntire)?.groupValues?.get(1) else fullname.removePrefix("t3_")
}

/** The same account-id rules as the other per-account modules; a backup file is untrusted text. */
internal fun normalizePortableSavedLibraryByAccount(
    value: Map<String, PortableSavedLibrary>,
): Map<String, PortableSavedLibrary> = buildMap {
    value.entries.sortedBy { (account, _) -> account.trim() }.forEach { (rawAccount, library) ->
        val account = rawAccount.trim().takeIf { it.isNotEmpty() && it.length <= MAX_ACCOUNT_ID } ?: return@forEach
        put(account, normalizePortableSavedLibrary(library))
    }
}

internal fun normalizePortableSavedLibrary(library: PortableSavedLibrary): PortableSavedLibrary {
    val folders = library.folders.mapNotNull { folder ->
        val id = folder.id.trim().takeIf { it.isNotEmpty() && it.length <= MAX_FOLDER_ID }
        val name = folder.name.replace(SPACES, " ").trim().take(MAX_FOLDER_NAME).trim().takeIf(String::isNotEmpty)
        if (id == null || name == null) null else PortableSavedFolder(id, name)
    }.distinctBy { it.id }.distinctBy { it.name.lowercase() }
    val folderIds = folders.mapTo(hashSetOf()) { it.id }
    val items = library.items.mapNotNull { raw ->
        val item = raw.copy(
            fullname = raw.fullname.trim().lowercase(),
            title = raw.title.replace(SPACES, " ").trim().take(MAX_TITLE),
            community = raw.community.trim().take(MAX_NAME),
            author = raw.author.trim().take(MAX_NAME),
            permalink = raw.permalink?.trim()?.takeIf { it.length <= MAX_LINK && REDDIT_THREAD_PATH.matches(it) },
            folderIds = raw.folderIds.map(String::trim).filter(folderIds::contains).distinct().sorted(),
        )
        item.takeIf { SAVED_FULLNAME.matches(it.fullname) && it.postId != null }
    }.distinctBy { it.fullname }
    return PortableSavedLibrary(folders, items)
}

internal fun savedLibraryToJson(value: Map<String, PortableSavedLibrary>): JsonObject = buildJsonObject {
    normalizePortableSavedLibraryByAccount(value).forEach { (account, library) ->
        put(
            account,
            buildJsonObject {
                put(
                    "folders",
                    buildJsonArray {
                        library.folders.forEach { folder ->
                            add(
                                buildJsonObject {
                                    put("id", folder.id)
                                    put("name", folder.name)
                                },
                            )
                        }
                    },
                )
                put(
                    "items",
                    buildJsonArray {
                        library.items.forEach { item ->
                            add(
                                buildJsonObject {
                                    put("id", item.fullname)
                                    put("title", item.title)
                                    put("community", item.community)
                                    put("author", item.author)
                                    item.permalink?.let { put("link", REDDIT_WEB + it) }
                                    if (item.folderIds.isNotEmpty()) {
                                        put("folders", buildJsonArray { item.folderIds.forEach { add(it) } })
                                    }
                                    if (item.nsfw) put("nsfw", true)
                                    if (item.deletedOnReddit) put("deleted", true)
                                },
                            )
                        }
                    },
                )
            },
        )
    }
}

/**
 * Null: the module is missing or corrupt, and a restore leaves the library alone (BACKUP06). An
 * account whose value is not readable is dropped, so it is left alone too.
 */
internal fun savedLibraryFromJson(raw: JsonElement?): Map<String, PortableSavedLibrary>? {
    if (raw == null || raw === JsonNull) return null
    val accounts = raw as? JsonObject ?: return null
    val read = accounts.mapNotNull { (account, value) ->
        val library = value as? JsonObject ?: return@mapNotNull null
        val folders = library["folders"] as? JsonArray ?: return@mapNotNull null
        val items = library["items"] as? JsonArray ?: return@mapNotNull null
        account to PortableSavedLibrary(
            folders = folders.filterIsInstance<JsonObject>().map { PortableSavedFolder(it.text("id"), it.text("name")) },
            items = items.filterIsInstance<JsonObject>().map { item ->
                PortableSavedItem(
                    fullname = item.text("id"),
                    title = item.text("title"),
                    community = item.text("community"),
                    author = item.text("author"),
                    permalink = item.text("link").removePrefix(REDDIT_WEB).takeIf(String::isNotEmpty),
                    folderIds = (item["folders"] as? JsonArray).orEmpty()
                        .mapNotNull { (it as? JsonPrimitive)?.takeIf(JsonPrimitive::isString)?.content },
                    nsfw = (item["nsfw"] as? JsonPrimitive)?.content == "true",
                    deletedOnReddit = (item["deleted"] as? JsonPrimitive)?.content == "true",
                )
            },
        )
    }.toMap()
    // Accounts were there and none could be read: corrupt, not "no folders anywhere".
    if (read.isEmpty() && accounts.isNotEmpty()) return null
    return normalizePortableSavedLibraryByAccount(read)
}

private fun JsonObject.text(name: String): String =
    (this[name] as? JsonPrimitive)?.takeIf(JsonPrimitive::isString)?.content.orEmpty()

private const val REDDIT_WEB = "https://www.reddit.com"
private const val MAX_ACCOUNT_ID = 256
private const val MAX_FOLDER_ID = 100
/** As the library's own limit (SAVED_FOLDER_NAME_MAX_LENGTH). */
private const val MAX_FOLDER_NAME = 50
private const val MAX_TITLE = 500
private const val MAX_NAME = 100
private const val MAX_LINK = 1_000
private val SPACES = Regex("\\s+")
private val SAVED_FULLNAME = Regex("t[13]_[a-z0-9]{1,20}")
private val REDDIT_THREAD_PATH = Regex("/(?:(?:r|u|user)/[A-Za-z0-9_.-]{1,60}/)?comments/([A-Za-z0-9]{1,20})(?:/[^\\s?#\\\\]*)?")
