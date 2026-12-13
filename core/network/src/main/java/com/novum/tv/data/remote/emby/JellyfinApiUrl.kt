package com.novum.tv.data.remote.emby

import okhttp3.HttpUrl

// Jellyfin OpenAPI 10.10+ uses a userId query and a restricted ItemFields enum. Adapt only
// Retrofit API calls, before redirects. Streaming URLs and signed image URLs remain untouched.
internal fun HttpUrl.jellyfinApiUrl(base: HttpUrl): HttpUrl {
    if (scheme != base.scheme || host != base.host || port != base.port || !encodedPath.startsWith(base.encodedPath)) return this
    val path = encodedPath.removePrefix(base.encodedPath)
    val builder = newBuilder()
    var supportsFields = true
    if (path.startsWith("Users/") && path.count { it == '/' } >= 2) {
        val resource = path.substringAfter("Users/").substringAfter('/')
        val target = when {
            resource == "Views" -> { supportsFields = false; "UserViews" }
            resource == "Items" || resource == "Items/Latest" -> resource
            resource == "Items/Resume" -> "UserItems/Resume"
            resource.startsWith("Items/") && resource.endsWith("/UserData") -> "User$resource"
            resource.startsWith("Items/") -> { supportsFields = false; resource }
            resource.startsWith("FavoriteItems/") || resource.startsWith("PlayedItems/") -> "User$resource"
            else -> return this
        }
        builder.encodedPath(base.encodedPath + target)
            .setEncodedQueryParameter("userId", path.substringAfter("Users/").substringBefore('/'))
    }
    queryParameter("Fields")?.let { requested ->
        builder.removeAllQueryParameters("Fields")
        if (supportsFields) {
            val supported = requested.split(',').filter { it in jellyfinFields }.distinct()
            if (supported.isNotEmpty()) builder.addQueryParameter("Fields", supported.joinToString(","))
        }
    }
    return builder.build()
}

private val jellyfinFields = setOf(
    "PrimaryImageAspectRatio", "Genres", "Tags", "Overview", "ChildCount", "DateCreated", "DateLastMediaAdded",
    "MediaStreams", "People", "Studios", "Taglines", "MediaSources", "RecursiveItemCount", "ParentId", "Chapters",
)
