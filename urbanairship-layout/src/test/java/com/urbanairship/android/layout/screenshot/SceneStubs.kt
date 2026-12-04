/* Copyright Airship and Contributors */
package com.urbanairship.android.layout.screenshot

import com.urbanairship.android.layout.util.UI_TEST_RANDOM_SEED
import com.urbanairship.json.JsonMap
import com.urbanairship.json.JsonValue

/**
 * Rewrites a scene payload so it renders the same way every time, without the network.
 *
 * This mirrors `stubbingRemoteContent` in the iOS DevApp (`DevApp/Dev App/Thomas/Layouts.swift`).
 * Rewriting the payload before it is decoded, rather than stubbing the loader alone, is what lets a
 * screenshot exercise sizing and cropping for content the renderer could not otherwise draw here:
 *
 *  - image, video, YouTube and Vimeo media all become image media pointing at [PLACEHOLDER_URL], so
 *    a frame never lands at a random playback phase. A sized `test-layout.internal` image URL is
 *    kept, since [FakeImageLoader] draws it locally. On Android this is load-bearing rather than
 *    cosmetic: video/Vimeo/YouTube media and any `.svg` image are routed to a WebView by
 *    `MediaView`, and Robolectric draws no WebView content at all.
 *  - pager `automated_actions` are dropped, so stories hold their first page.
 *
 * `web_view` nodes are deliberately left alone. Their content cannot render, but keeping the node
 * still exercises the container geometry around it, which is the part a layout regression shows up
 * in. [Stubs.WEB_VIEW] records that so a green screenshot never claims more than it exercised.
 */
internal object SceneStubs {

    /** Any non-`.svg` URL works: [FakeImageLoader] ignores it and paints a fixed placeholder. */
    const val PLACEHOLDER_URL: String = "https://airship.test/uitest-placeholder.png"

    /** The seed every capture's `randomize_children` orders come from: web's and iOS's UI-test seed. */
    const val SHUFFLE_SEED: String = UI_TEST_RANDOM_SEED

    object Stubs {
        const val IMAGES = "images are placeholders"
        const val ANIMATED = "video shown as a placeholder image"
        const val WEB_VIEW = "web view renders blank"
        const val AUTO_ADVANCE = "auto-advance disabled, first page held"
    }

    private val STILL_MEDIA = setOf("image")
    private val ANIMATED_MEDIA = setOf("video", "youtube", "vimeo")

    data class Result(val payload: JsonMap, val stubs: List<String>)

    fun apply(payload: JsonMap): Result {
        val stubs = linkedSetOf<String>()
        return Result(rewriteMap(payload, stubs), stubs.toList())
    }

    private fun rewriteValue(value: JsonValue, stubs: MutableSet<String>): JsonValue = when {
        value.isJsonMap -> JsonValue.wrap(rewriteMap(value.optMap(), stubs))
        value.isJsonList -> JsonValue.wrap(value.optList().list.map { rewriteValue(it, stubs) })
        else -> value
    }

    private fun rewriteMap(map: JsonMap, stubs: MutableSet<String>): JsonMap {
        val entries = map.map.toMutableMap()

        when (map.opt("type").string) {
            "media" -> {
                val mediaType = entries["media_type"]?.string
                if (mediaType in STILL_MEDIA || mediaType in ANIMATED_MEDIA) {
                    val note = if (mediaType in ANIMATED_MEDIA) Stubs.ANIMATED else Stubs.IMAGES
                    if (note == Stubs.ANIMATED) stubs += note
                    entries["media_type"] = JsonValue.wrap("image")
                    entries["url"] = stubUrl(entries["url"], stubs, note)
                    entries["url_selectors"]?.let { entries["url_selectors"] = rewriteSelectors(it, stubs, note) }
                }
            }
            "url" -> if (entries["url"]?.isString == true) {
                entries["url"] = stubUrl(entries["url"], stubs)
            }
            "web_view" -> stubs += Stubs.WEB_VIEW
        }

        // A view override carries a bare `{value, when_state_matches}` with no `type` of its own,
        // so the cases above never see it and `MediaModel.resolveUrl` would hand the real remote
        // URL to the renderer. An `.svg` there is routed to a WebView and draws nothing, leaving a
        // blank screenshot whose manifest still claims the images were placeholders.
        entries["view_overrides"]?.let { entries["view_overrides"] = rewriteOverrides(it, stubs) }

        if (entries.remove("automated_actions") != null) {
            stubs += Stubs.AUTO_ADVANCE
        }

        val builder = JsonMap.newBuilder()
        entries.forEach { (key, value) -> builder.put(key, rewriteValue(value, stubs)) }
        return builder.build()
    }

    /**
     * Points every `url` and `url_selectors` anywhere under a `view_overrides` block at the
     * placeholder, whatever shape the override wraps them in.
     */
    private fun rewriteOverrides(node: JsonValue, stubs: MutableSet<String>): JsonValue = when {
        node.isJsonList -> JsonValue.wrap(node.optList().list.map { rewriteOverrides(it, stubs) })
        node.isJsonMap -> {
            val entries = node.optMap().map.toMutableMap()
            if (entries["url"]?.isString == true) {
                entries["url"] = stubUrl(entries["url"], stubs)
            }
            entries["url_selectors"]?.let { entries["url_selectors"] = rewriteSelectors(it, stubs) }
            val builder = JsonMap.newBuilder()
            entries.forEach { (key, value) -> builder.put(key, rewriteOverrides(value, stubs)) }
            JsonValue.wrap(builder.build())
        }
        else -> node
    }

    /** A media node can carry per-locale or per-orientation URLs; each is stubbed like a lone `url`. */
    private fun rewriteSelectors(
        selectors: JsonValue,
        stubs: MutableSet<String>,
        note: String = Stubs.IMAGES,
    ): JsonValue =
        JsonValue.wrap(
            selectors.optList().list.map { selector ->
                val entries = selector.optMap().map.toMutableMap()
                entries["url"] = stubUrl(entries["url"], stubs, note)
                val builder = JsonMap.newBuilder()
                entries.forEach { (key, value) -> builder.put(key, value) }
                JsonValue.wrap(builder.build())
            }
        )

    /**
     * Returns [url] unchanged when [FakeImageLoader] draws it to the size it names, otherwise
     * [PLACEHOLDER_URL], recording [note] in [stubs].
     *
     * A `test-layout.internal/{width}/{height}/...` URL keeps the picture iOS and web draw, so a
     * scene about an image's aspect ratio isn't flattened to the default placeholder's.
     *
     * @param url the node's `url` value, if any
     * @param stubs the stub notes collected for this scene
     * @param note the note a replaced URL records
     * @returns the URL the capture should load
     */
    private fun stubUrl(url: JsonValue?, stubs: MutableSet<String>, note: String = Stubs.IMAGES): JsonValue {
        if (url?.string?.let(TestLayoutSpec::parse) != null) return url
        stubs += note
        return JsonValue.wrap(PLACEHOLDER_URL)
    }
}
