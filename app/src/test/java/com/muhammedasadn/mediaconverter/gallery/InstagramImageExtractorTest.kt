package com.muhammedasadn.mediaconverter.gallery

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class InstagramImageExtractorTest {

    @Test
    fun extractsInstagramShortcodesFromValidUrls() {
        assertEquals(
            "DC123AbC_xy",
            InstagramImageExtractor.extractShortcode("https://www.instagram.com/p/DC123AbC_xy/?img_index=2")
        )
        assertEquals(
            "ReelCode99",
            InstagramImageExtractor.extractShortcode("https://instagram.com/user/reel/ReelCode99/")
        )
        assertEquals(
            "Short987",
            InstagramImageExtractor.extractShortcode("https://instagr.am/p/Short987/")
        )
        assertNull(InstagramImageExtractor.extractShortcode("https://youtube.com/watch?v=abc12345"))
        assertNull(InstagramImageExtractor.extractShortcode("file:///etc/passwd"))
    }

    @Test
    fun validatesInstagramCdnHostsStrictly() {
        assertTrue(InstagramImageExtractor.isAllowedCdnUrl("https://scontent.cdninstagram.com/v/t51/photo.jpg"))
        assertTrue(InstagramImageExtractor.isAllowedCdnUrl("https://instagram.fdel1-1.fna.fbcdn.net/v/photo.webp"))
        assertFalse(InstagramImageExtractor.isAllowedCdnUrl("http://scontent.cdninstagram.com/v/photo.jpg"))
        assertFalse(InstagramImageExtractor.isAllowedCdnUrl("https://evil.example.com/photo.jpg"))
        assertFalse(InstagramImageExtractor.isAllowedCdnUrl("https://127.0.0.1/photo.jpg"))
    }

    @Test
    fun detectsImageOnlyFailuresOnInstagramPosts() {
        assertTrue(
            InstagramImageExtractor.isImageOnlyFailure(
                "https://www.instagram.com/p/DC123AbC_xy/",
                "ERROR: [Instagram] DC123AbC_xy: There is no video in this post"
            )
        )
        assertFalse(
            InstagramImageExtractor.isImageOnlyFailure(
                "https://www.youtube.com/watch?v=abc12345",
                "ERROR: There is no video in this post"
            )
        )
    }

    @Test
    fun parsesCarouselAndOpenGraphPhotosWithUnescaping() {
        val carouselHtml = """
            <html><head>
            <meta property="og:title" content="Sample Carousel"/>
            </head><body>
            <span class="UsernameText">creator_name</span>
            <script>{"shortcode_media":{"is_video":false,"owner":{"username":"creator_name"},"edge_sidecar_to_children":{"edges":[
              {"node":{"is_video":false,"display_url":"https:\/\/scontent.cdninstagram.com\/p1.jpg?a=1\u0026b=2"}},
              {"node":{"is_video":true,"display_url":"https:\/\/scontent.cdninstagram.com\/vid_thumb.jpg"}},
              {"node":{"is_video":false,"display_url":"https:\/\/scontent.fna.fbcdn.net\/p2.webp?x=1&amp;y=2"}}
            ]}}}</script>
            </body></html>
        """.trimIndent()

        val listing = InstagramImageExtractor.parseHtml(
            "https://www.instagram.com/p/DC123AbC_xy/",
            "DC123AbC_xy",
            carouselHtml
        )
        assertEquals(2, listing.items.size)
        assertEquals("https://scontent.cdninstagram.com/p1.jpg?a=1&b=2", listing.items[0].url)
        assertEquals("jpg", listing.items[0].extension)
        assertEquals("https://scontent.fna.fbcdn.net/p2.webp?x=1&y=2", listing.items[1].url)
        assertEquals("webp", listing.items[1].extension)
        assertEquals("creator_name", listing.items[0].author)

        val ogHtml = """
            <html><head>
            <meta property="og:image" content="https://scontent.cdninstagram.com/single.jpg?sig=1&amp;oe=2"/>
            <meta property="og:description" content="Nice photo"/>
            </head></html>
        """.trimIndent()
        val single = InstagramImageExtractor.parseHtml(
            "https://www.instagram.com/p/Single123/",
            "Single123",
            ogHtml
        )
        assertEquals(1, single.items.size)
        assertEquals("https://scontent.cdninstagram.com/single.jpg?sig=1&oe=2", single.items[0].url)
        assertEquals("Nice photo", single.items[0].caption)
    }
}
