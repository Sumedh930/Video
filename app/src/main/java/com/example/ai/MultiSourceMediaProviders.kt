package com.example.ai

import android.util.Log
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.net.URLEncoder

private const val PROVIDERS_TAG = "MultiSourceMedia"
private const val BROWSER_UA =
    "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"
private const val APP_UA = "BideoAndroid/1.0 (https://example.com)"

private val BING_META_REGEX = Regex("""m="(\{[^"]+?\})"""")
private val DDG_VQD_REGEX = Regex("""vqd=['"]?([0-9-]+)['"]?""")

private val SPACE_TOPIC_HINTS = setOf(
    "space", "planet", "mars", "moon", "earth", "galaxy", "nebula", "star", "stars",
    "astronaut", "rocket", "orbit", "universe", "cosmos", "solar", "saturn", "jupiter",
    "blackhole", "telescope", "asteroid", "comet", "eclipse", "sun", "milky",
)

private val ART_STYLE_HINTS = setOf(
    "painting", "medieval", "kingdom", "castle", "ancient", "history", "mythology",
    "temple", "emperor", "warrior", "forest", "storybook", "fairy", "vintage", "royal",
)

/**
 * Parallel zero-key multi-source visual provider suite feeding Bideo's semantic scene matcher:
 * 1. Bing Visual HD Search (native portrait/landscape + large-image filters)
 * 2. DuckDuckGo HD Image Search (vqd -> i.js)
 * 3. Unsplash HD Photography (cinematic high-resolution photos)
 * 4. Openverse Creative Commons Photography (strict + relaxed orientation)
 * 5. Flickr Public HD Photography (upgraded _b 1024px photos)
 * 6. NASA Image & Video Library (auto-triggered for space/science beats)
 * 7. Art Institute of Chicago IIIF HD Artworks (auto-triggered for storybook/historical beats)
 * 8. Wikimedia Commons HD Photography
 * 9. Wikipedia Lead HD Photo (exact named subjects/landmarks/characters)
 */
internal class MultiSourceMediaProviders(
    private val client: OkHttpClient,
    private val minPhotoEdge: Int = 420,
) {

    fun shouldQueryNasa(queryTokens: List<String>): Boolean =
        queryTokens.any { it in SPACE_TOPIC_HINTS }

    fun shouldQueryArtInstitute(queryTokens: List<String>, preferArtistic: Boolean): Boolean =
        preferArtistic || queryTokens.any { it in ART_STYLE_HINTS }

    /**
     * Source 1: Bing Visual HD Search with native large-image + portrait/landscape aspect filters.
     */
    fun searchBingImagesHd(query: String, isPortrait: Boolean): List<PhotoCandidate> {
        return runCatching {
            val aspectFilter = if (isPortrait) "aspect-tall" else "aspect-wide"
            val qft = "+filterui:imagesize-large+filterui:$aspectFilter+filterui:photo-photo"
            val url = "https://www.bing.com/images/async".toHttpUrl().newBuilder()
                .addQueryParameter("q", query)
                .addQueryParameter("first", "1")
                .addQueryParameter("count", "20")
                .addQueryParameter("adlt", "moderate")
                .addQueryParameter("qft", qft)
                .build()

            val req = Request.Builder()
                .url(url)
                .header("User-Agent", BROWSER_UA)
                .header("Accept-Language", "en-US,en;q=0.9")
                .build()

            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching emptyList()
                val html = resp.body?.string() ?: return@runCatching emptyList()
                parseBingAsyncHtml(html)
            }
        }.onFailure { Log.d(PROVIDERS_TAG, "Bing HD search failed for '$query': ${it.message}") }
            .getOrDefault(emptyList())
    }

    /**
     * Source 2: DuckDuckGo HD Image Search (2-step vqd token -> /i.js JSON API).
     */
    fun searchDuckDuckGoImagesHd(query: String, isPortrait: Boolean): List<PhotoCandidate> {
        return runCatching {
            val tokenUrl = "https://duckduckgo.com/".toHttpUrl().newBuilder()
                .addQueryParameter("q", query)
                .addQueryParameter("iax", "images")
                .addQueryParameter("ia", "images")
                .build()

            val tokenReq = Request.Builder()
                .url(tokenUrl)
                .header("User-Agent", BROWSER_UA)
                .build()

            val vqd = client.newCall(tokenReq).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching emptyList()
                val body = resp.body?.string().orEmpty()
                DDG_VQD_REGEX.find(body)?.groupValues?.getOrNull(1)
            } ?: return@runCatching emptyList()

            val layoutFilter = if (isPortrait) "Tall" else "Wide"
            val apiUrl = "https://duckduckgo.com/i.js".toHttpUrl().newBuilder()
                .addQueryParameter("l", "us-en")
                .addQueryParameter("o", "json")
                .addQueryParameter("q", query)
                .addQueryParameter("vqd", vqd)
                .addQueryParameter("p", "1")
                .addQueryParameter("f", ",,,size:Large,layout:$layoutFilter")
                .build()

            val apiReq = Request.Builder()
                .url(apiUrl)
                .header("User-Agent", BROWSER_UA)
                .header("Referer", "https://duckduckgo.com/")
                .header("Accept", "application/json")
                .build()

            client.newCall(apiReq).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching emptyList()
                val body = resp.body?.string() ?: return@runCatching emptyList()
                val results = JSONObject(body).optJSONArray("results") ?: return@runCatching emptyList()
                buildList {
                    for (i in 0 until minOf(results.length(), 18)) {
                        val item = results.optJSONObject(i) ?: continue
                        val imgUrl = item.optString("image", "").trim()
                        if (!imgUrl.startsWith("https://")) continue
                        val title = item.optString("title", "")
                        val w = item.optInt("width", 0)
                        val h = item.optInt("height", 0)
                        add(
                            PhotoCandidate(
                                url = imgUrl,
                                title = title,
                                tags = emptyList(),
                                width = w,
                                height = h,
                                source = "duckduckgo",
                            )
                        )
                    }
                }
            }
        }.onFailure { Log.d(PROVIDERS_TAG, "DuckDuckGo HD search failed for '$query': ${it.message}") }
            .getOrDefault(emptyList())
    }

    /**
     * Source 3: Unsplash public high-resolution editorial photography search.
     */
    fun searchUnsplashPhotosHd(query: String, isPortrait: Boolean): List<PhotoCandidate> {
        return runCatching {
            val url = "https://unsplash.com/napi/search/photos".toHttpUrl().newBuilder()
                .addQueryParameter("query", query)
                .addQueryParameter("per_page", "15")
                .addQueryParameter("orientation", if (isPortrait) "portrait" else "landscape")
                .build()

            val req = Request.Builder()
                .url(url)
                .header("User-Agent", BROWSER_UA)
                .header("Accept", "application/json")
                .header("Referer", "https://unsplash.com/")
                .build()

            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching emptyList()
                val body = resp.body?.string() ?: return@runCatching emptyList()
                val results = JSONObject(body).optJSONArray("results") ?: return@runCatching emptyList()
                buildList {
                    for (i in 0 until results.length()) {
                        val item = results.optJSONObject(i) ?: continue
                        // Skip watermarked Unsplash+ premium photos
                        if (item.optBoolean("plus", false)) continue
                        val urls = item.optJSONObject("urls") ?: continue
                        val imgUrl = urls.optString("regular", "").ifBlank {
                            urls.optString("full", "")
                        }.trim()
                        if (!imgUrl.startsWith("https://") || "plus.unsplash.com" in imgUrl) continue
                        val w = item.optInt("width", 0)
                        val h = item.optInt("height", 0)
                        val alt = item.optString("alt_description", "").ifBlank {
                            item.optString("description", "")
                        }
                        val slug = item.optString("slug", "").replace("-", " ")
                        val tagsArr = item.optJSONArray("tags")
                        val tags = buildList {
                            if (slug.isNotBlank()) add(slug)
                            if (tagsArr != null) {
                                for (t in 0 until tagsArr.length()) {
                                    val tTitle = tagsArr.optJSONObject(t)?.optString("title", "").orEmpty().trim()
                                    if (tTitle.isNotBlank()) add(tTitle)
                                }
                            }
                        }
                        add(
                            PhotoCandidate(
                                url = imgUrl,
                                title = alt.ifBlank { slug },
                                tags = tags,
                                width = w,
                                height = h,
                                source = "unsplash",
                            )
                        )
                    }
                }
            }
        }.onFailure { Log.d(PROVIDERS_TAG, "Unsplash search failed for '$query': ${it.message}") }
            .getOrDefault(emptyList())
    }

    /**
     * Source 4: Openverse Creative Commons HD Photography.
     */
    fun searchOpenverseImages(query: String, aspectRatioParam: String?): List<PhotoCandidate> {
        return runCatching {
            val builder = "https://api.openverse.org/v1/images/".toHttpUrl().newBuilder()
                .addQueryParameter("q", query)
                .addQueryParameter("page_size", "15")
                .addQueryParameter("mature", "false")
                .addQueryParameter("extension", "jpg,png")
            if (!aspectRatioParam.isNullOrBlank()) {
                builder.addQueryParameter("aspect_ratio", aspectRatioParam)
            }
            val req = Request.Builder()
                .url(builder.build())
                .header("User-Agent", APP_UA)
                .header("Accept", "application/json")
                .build()

            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching emptyList()
                val body = resp.body?.string() ?: return@runCatching emptyList()
                val results = JSONObject(body).optJSONArray("results") ?: return@runCatching emptyList()
                buildList {
                    for (i in 0 until results.length()) {
                        val item = results.optJSONObject(i) ?: continue
                        val imgUrl = item.optString("url", "").trim()
                        if (!imgUrl.startsWith("https://")) continue
                        val w = item.optInt("width", 0)
                        val h = item.optInt("height", 0)
                        val title = item.optString("title", "")
                        val tagsArr = item.optJSONArray("tags")
                        val tags = buildList {
                            if (tagsArr != null) {
                                for (t in 0 until tagsArr.length()) {
                                    val name = tagsArr.optJSONObject(t)?.optString("name", "").orEmpty().trim()
                                    if (name.isNotBlank()) add(name)
                                }
                            }
                        }
                        add(
                            PhotoCandidate(
                                url = imgUrl,
                                title = title,
                                tags = tags,
                                width = w,
                                height = h,
                                source = "openverse",
                            )
                        )
                    }
                }
            }
        }.onFailure { Log.d(PROVIDERS_TAG, "Openverse search failed for '$query': ${it.message}") }
            .getOrDefault(emptyList())
    }

    /**
     * Source 5: Flickr Public HD Photography Feed (auto-upgrades _m.jpg to 1024px _b.jpg).
     */
    fun searchFlickrPublicHd(query: String): List<PhotoCandidate> {
        return runCatching {
            val tagParam = query.lowercase()
                .replace(Regex("[^a-z0-9\\s]"), " ")
                .trim()
                .split(Regex("\\s+"))
                .filter { it.length >= 2 }
                .take(4)
                .joinToString(",")
            if (tagParam.isBlank()) return@runCatching emptyList()

            val url = "https://www.flickr.com/services/feeds/photos_public.gne".toHttpUrl().newBuilder()
                .addQueryParameter("format", "json")
                .addQueryParameter("nojsoncallback", "1")
                .addQueryParameter("tagmode", "all")
                .addQueryParameter("tags", tagParam)
                .build()

            val req = Request.Builder()
                .url(url)
                .header("User-Agent", APP_UA)
                .build()

            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching emptyList()
                val body = resp.body?.string() ?: return@runCatching emptyList()
                val items = JSONObject(body).optJSONArray("items") ?: return@runCatching emptyList()
                buildList {
                    for (i in 0 until minOf(items.length(), 15)) {
                        val item = items.optJSONObject(i) ?: continue
                        val rawUrl = item.optJSONObject("media")?.optString("m", "").orEmpty().trim()
                        if (!rawUrl.startsWith("https://")) continue
                        val hdUrl = if (rawUrl.endsWith("_m.jpg", ignoreCase = true)) {
                            rawUrl.dropLast(6) + "_b.jpg"
                        } else {
                            rawUrl
                        }
                        val title = item.optString("title", "")
                        val tags = item.optString("tags", "")
                            .split(Regex("\\s+"))
                            .filter { it.isNotBlank() }
                        add(
                            PhotoCandidate(
                                url = hdUrl,
                                title = title,
                                tags = tags,
                                width = 1024,
                                height = 768,
                                source = "flickr",
                            )
                        )
                    }
                }
            }
        }.onFailure { Log.d(PROVIDERS_TAG, "Flickr feed search failed for '$query': ${it.message}") }
            .getOrDefault(emptyList())
    }

    /**
     * Source 6: Official NASA Image & Video Library (ultra-crisp space/earth/science imagery).
     */
    fun searchNasaImagesHd(query: String): List<PhotoCandidate> {
        return runCatching {
            val url = "https://images-api.nasa.gov/search".toHttpUrl().newBuilder()
                .addQueryParameter("q", query)
                .addQueryParameter("media_type", "image")
                .addQueryParameter("page_size", "10")
                .build()

            val req = Request.Builder()
                .url(url)
                .header("User-Agent", APP_UA)
                .build()

            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching emptyList()
                val body = resp.body?.string() ?: return@runCatching emptyList()
                val items = JSONObject(body)
                    .optJSONObject("collection")
                    ?.optJSONArray("items")
                    ?: return@runCatching emptyList()
                buildList {
                    for (i in 0 until minOf(items.length(), 10)) {
                        val item = items.optJSONObject(i) ?: continue
                        val data = item.optJSONArray("data")?.optJSONObject(0) ?: continue
                        val links = item.optJSONArray("links") ?: continue
                        var href = ""
                        for (l in 0 until links.length()) {
                            val linkObj = links.optJSONObject(l) ?: continue
                            val candidateHref = linkObj.optString("href", "").trim()
                            if (candidateHref.startsWith("https://") &&
                                (candidateHref.endsWith(".jpg", ignoreCase = true) ||
                                    candidateHref.endsWith(".png", ignoreCase = true))
                            ) {
                                href = candidateHref.replace("~thumb.", "~medium.")
                                break
                            }
                        }
                        if (href.isBlank()) continue
                        val title = data.optString("title", "")
                        val kwArr = data.optJSONArray("keywords")
                        val tags = buildList {
                            if (kwArr != null) {
                                for (k in 0 until kwArr.length()) {
                                    val kw = kwArr.optString(k, "").trim()
                                    if (kw.isNotBlank()) add(kw)
                                }
                            }
                        }
                        add(
                            PhotoCandidate(
                                url = href,
                                title = title,
                                tags = tags,
                                width = 1280,
                                height = 960,
                                source = "nasa",
                            )
                        )
                    }
                }
            }
        }.onFailure { Log.d(PROVIDERS_TAG, "NASA image search failed for '$query': ${it.message}") }
            .getOrDefault(emptyList())
    }

    /**
     * Source 7: Art Institute of Chicago Open IIIF HD Artwork Library (painterly/historical/storybook).
     */
    fun searchArtInstituteHd(query: String): List<PhotoCandidate> {
        return runCatching {
            val encoded = URLEncoder.encode(query, "UTF-8")
            val url =
                "https://api.artic.edu/api/v1/artworks/search?q=$encoded&limit=10&fields=id,title,image_id,thumbnail,term_titles"
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", APP_UA)
                .build()

            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching emptyList()
                val body = resp.body?.string() ?: return@runCatching emptyList()
                val data = JSONObject(body).optJSONArray("data") ?: return@runCatching emptyList()
                buildList {
                    for (i in 0 until data.length()) {
                        val item = data.optJSONObject(i) ?: continue
                        val imageId = item.optString("image_id", "").trim()
                        if (imageId.isBlank() || imageId == "null") continue
                        val thumb = item.optJSONObject("thumbnail")
                        val w = thumb?.optInt("width", 1000) ?: 1000
                        val h = thumb?.optInt("height", 1000) ?: 1000
                        val title = item.optString("title", "")
                        val termsArr = item.optJSONArray("term_titles")
                        val tags = buildList {
                            if (termsArr != null) {
                                for (t in 0 until termsArr.length()) {
                                    val term = termsArr.optString(t, "").trim()
                                    if (term.isNotBlank()) add(term)
                                }
                            }
                        }
                        add(
                            PhotoCandidate(
                                url = "https://www.artic.edu/iiif/2/$imageId/full/1200,/0/default.jpg",
                                title = title,
                                tags = tags,
                                width = w,
                                height = h,
                                source = "artic",
                            )
                        )
                    }
                }
            }
        }.onFailure { Log.d(PROVIDERS_TAG, "Art Institute search failed for '$query': ${it.message}") }
            .getOrDefault(emptyList())
    }

    /**
     * Source 8: Wikimedia Commons HD Photography Search.
     */
    fun searchWikimediaCommonsHd(query: String): List<PhotoCandidate> {
        return runCatching {
            val url = "https://commons.wikimedia.org/w/api.php".toHttpUrl().newBuilder()
                .addQueryParameter("action", "query")
                .addQueryParameter("generator", "search")
                .addQueryParameter("gsrnamespace", "6")
                .addQueryParameter("gsrsearch", "$query filetype:bitmap")
                .addQueryParameter("gsrlimit", "10")
                .addQueryParameter("prop", "imageinfo")
                .addQueryParameter("iiprop", "url|mime|size")
                .addQueryParameter("iiurlwidth", "1280")
                .addQueryParameter("format", "json")
                .build()

            val req = Request.Builder()
                .url(url)
                .header("User-Agent", APP_UA)
                .build()

            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching emptyList()
                val body = resp.body?.string() ?: return@runCatching emptyList()
                val pages = JSONObject(body).optJSONObject("query")?.optJSONObject("pages")
                    ?: return@runCatching emptyList()
                buildList {
                    val keys = pages.keys()
                    while (keys.hasNext()) {
                        val page = pages.optJSONObject(keys.next()) ?: continue
                        val pageTitle = page.optString("title", "")
                        val infoArr = page.optJSONArray("imageinfo") ?: continue
                        if (infoArr.length() == 0) continue
                        val info = infoArr.optJSONObject(0) ?: continue
                        val mime = info.optString("mime", "")
                        if (mime != "image/jpeg" && mime != "image/png") continue
                        val thumbUrl = info.optString("thumburl", "").ifBlank {
                            info.optString("url", "")
                        }
                        if (!thumbUrl.startsWith("https://")) continue
                        val w = info.optInt("thumbwidth", info.optInt("width", 0))
                        val h = info.optInt("thumbheight", info.optInt("height", 0))
                        add(
                            PhotoCandidate(
                                url = thumbUrl,
                                title = pageTitle,
                                tags = emptyList(),
                                width = w,
                                height = h,
                                source = "wikimedia",
                            )
                        )
                    }
                }
            }
        }.onFailure { Log.d(PROVIDERS_TAG, "Commons HD search failed for '$query': ${it.message}") }
            .getOrDefault(emptyList())
    }

    /**
     * Source 9: Wikipedia Lead HD Photo (exact subjects, characters, places, landmarks).
     */
    fun searchWikipediaLeadHd(query: String): List<PhotoCandidate> {
        return runCatching {
            val url = "https://en.wikipedia.org/w/api.php".toHttpUrl().newBuilder()
                .addQueryParameter("action", "query")
                .addQueryParameter("generator", "search")
                .addQueryParameter("gsrsearch", query)
                .addQueryParameter("gsrlimit", "6")
                .addQueryParameter("prop", "pageimages")
                .addQueryParameter("piprop", "thumbnail")
                .addQueryParameter("pithumbsize", "1280")
                .addQueryParameter("format", "json")
                .build()

            val req = Request.Builder()
                .url(url)
                .header("User-Agent", APP_UA)
                .build()

            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching emptyList()
                val body = resp.body?.string() ?: return@runCatching emptyList()
                val pages = JSONObject(body).optJSONObject("query")?.optJSONObject("pages")
                    ?: return@runCatching emptyList()
                buildList {
                    val keys = pages.keys()
                    while (keys.hasNext()) {
                        val page = pages.optJSONObject(keys.next()) ?: continue
                        val pageTitle = page.optString("title", "")
                        val thumb = page.optJSONObject("thumbnail") ?: continue
                        val src = thumb.optString("source", "").trim()
                        val w = thumb.optInt("width", 0)
                        val h = thumb.optInt("height", 0)
                        if (src.startsWith("https://") && w >= minPhotoEdge && h >= minPhotoEdge) {
                            add(
                                PhotoCandidate(
                                    url = src,
                                    title = pageTitle,
                                    tags = emptyList(),
                                    width = w,
                                    height = h,
                                    source = "wikipedia",
                                )
                            )
                        }
                    }
                }
            }
        }.onFailure { Log.d(PROVIDERS_TAG, "Wikipedia HD search failed for '$query': ${it.message}") }
            .getOrDefault(emptyList())
    }

    companion object {
        internal fun parseBingAsyncHtml(html: String): List<PhotoCandidate> {
            val out = mutableListOf<PhotoCandidate>()
            for (match in BING_META_REGEX.findAll(html)) {
                val rawJson = match.groupValues[1]
                    .replace("&quot;", "\"")
                    .replace("&amp;", "&")
                    .replace("&#39;", "'")
                    .replace("&lt;", "<")
                    .replace("&gt;", ">")
                val obj = runCatching { JSONObject(rawJson) }.getOrNull() ?: continue
                val imgUrl = obj.optString("murl", "").trim()
                if (!imgUrl.startsWith("https://")) continue
                val title = obj.optString("t", "").trim()
                val w = obj.optInt("w", 0)
                val h = obj.optInt("h", 0)
                out.add(
                    PhotoCandidate(
                        url = imgUrl,
                        title = title,
                        tags = emptyList(),
                        width = w,
                        height = h,
                        source = "bing",
                    )
                )
                if (out.size >= 20) break
            }
            return out
        }
    }
}
