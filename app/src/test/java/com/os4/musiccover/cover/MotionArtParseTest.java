package com.os4.musiccover.cover;

import org.junit.Test;

import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.*;

public class MotionArtParseTest {

    private static final String SAMPLE_SEARCH_HTML =
            "<html><script id=\"serialized-server-data\">"
                    + "{\"data\":[{\"data\":{\"sections\":["
                    + "{\"id\":\"top-search-section - top\",\"items\":["
                    + "{\"title\":\"Speak Now (Taylor's Version)\","
                    + "\"subtitle\":\"专辑 · Taylor Swift\","
                    + "\"contentDescriptor\":{\"kind\":\"album\",\"url\":\"https://music.apple.com/cn/album/speak-now-taylors-version/1690839749\"}}"
                    + ",{\"title\":\"Speak Now (Bonus Track Version)\","
                    + "\"subtitle\":\"专辑 · Taylor Swift\","
                    + "\"contentDescriptor\":{\"kind\":\"album\",\"url\":\"https://music.apple.com/cn/album/speak-now-bonus-track-version/1440724790\"}}"
                    + "]},"
                    + "{\"id\":\"square-section - album\",\"items\":["
                    + "{\"titleLinks\":[{\"title\":\"Speak Now (Taylor's Version)\"}],"
                    + "\"subtitleLinks\":[{\"title\":\"Taylor Swift\"}],"
                    + "\"contentDescriptor\":{\"kind\":\"album\",\"url\":\"https://music.apple.com/cn/album/speak-now-taylors-version/1690839749\"}}"
                    + ",{\"titleLinks\":[{\"title\":\"Speak Now\"}],"
                    + "\"subtitleLinks\":[{\"title\":\"Taylor Swift\"}],"
                    + "\"artwork\":{\"dictionary\":{\"url\":\"https://is1-ssl.mzstatic.com/image/thumb/a/{w}x{h}{c}.{f}\"}},"
                    + "\"contentDescriptor\":{\"kind\":\"album\",\"url\":\"https://music.apple.com/cn/album/speak-now/1440493756\"}}"
                    + ",{\"titleLinks\":[{\"title\":\"Speak Now\"}],"
                    + "\"subtitleLinks\":[{\"title\":\"Taylor Swift\"}],"
                    + "\"artwork\":{\"dictionary\":{\"url\":\"https://is1-ssl.mzstatic.com/image/thumb/b/{w}x{h}{c}.{f}\"}},"
                    + "\"contentDescriptor\":{\"kind\":\"album\",\"url\":\"https://music.apple.com/cn/album/speak-now/1440920310\"}}"
                    + "]}"
                    + "]}}]}"
                    + "</script></html>";

    @Test
    public void albumsOfReadsTitleLinksInSquareSection() {
        List<String> ids = MotionArt.albumsOf(SAMPLE_SEARCH_HTML, "Speak Now", "Taylor Swift");
        assertEquals(Arrays.asList("1440493756", "1440920310"), ids);
    }

    @Test
    public void hdArtDirectAlbumReadsTitleLinksInSquareSection() {
        String url = HdArt.findAppleDirectAlbumArt(
                SAMPLE_SEARCH_HTML, "Speak Now", "Taylor Swift", 2000);
        assertEquals("https://is1-ssl.mzstatic.com/image/thumb/a/2000x2000bb.jpg", url);
    }

    @Test
    public void albumMatchSeparatesEditionsStrictly() {
        assertTrue(AlbumMatch.matches("Speak Now", "Speak Now"));
        assertFalse(AlbumMatch.matches("Speak Now (Taylor's Version)", "Speak Now"));
        assertFalse(AlbumMatch.matches("Speak Now (Bonus Track Version)", "Speak Now"));
        assertTrue(AlbumMatch.matches("Speak Now (Deluxe Edition)", "Speak Now (Deluxe)"));
    }
}
