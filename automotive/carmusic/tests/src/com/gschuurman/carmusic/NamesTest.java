package com.gschuurman.carmusic;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class NamesTest {
    @Test
    public void known_dropsUnknownAndEmpty() {
        assertNull(Names.known(null));
        assertNull(Names.known(""));
        assertNull(Names.known("  "));
        assertNull(Names.known("<unknown>"));
        assertEquals("Daft Punk", Names.known(" Daft Punk "));
    }

    @Test
    public void title_untaggedLosesTrackNumberAndCopySuffix() {
        assertEquals("Road 500", Names.title("01 - Road 500", "01 - Road 500.wav"));
        assertEquals("One More Time",
                Names.title("01 - One More Time (1)", "01 - One More Time (1).wav"));
        assertEquals("Song", Names.title("01. Song", "01. Song.mp3"));
        assertEquals("Song", Names.title("1) Song", "1) Song.mp3"));
        assertEquals("Song", Names.title("07_Song", "07_Song.flac"));
        assertEquals("Song", Names.title("12 Song", "12 Song.ogg"));
        assertEquals("Song", Names.title(null, "03 - Song.mp3"));
    }

    @Test
    public void title_taggedIsKept() {
        // Differs from the file name: a real tag, even if it starts with digits
        assertEquals("1999", Names.title("1999", "05 - Prince - 1999.mp3"));
        assertEquals("99 Luftballons", Names.title("99 Luftballons", "track05.mp3"));
        assertEquals("Song (1)", Names.title("Song (1)", "a.mp3"));
    }

    @Test
    public void title_neverEmpty() {
        assertEquals("01", Names.title("01", "01.mp3"));
        assertEquals("1999", Names.title("1999", "1999.mp3"));
    }

    @Test
    public void isCopy() {
        assertTrue(Names.isCopy("01 - One More Time (1).wav"));
        assertFalse(Names.isCopy("01 - One More Time.wav"));
        assertFalse(Names.isCopy("Live (Remastered).wav"));
    }

    @Test
    public void folderArtist_fromArtistAlbumFolders() {
        assertEquals("Road Artist", Names.folderArtist("Music/Road Artist/Highway/", "Highway"));
        assertEquals("Road Artist", Names.folderArtist("Music/Road Artist/highway", "Highway"));
        assertNull(Names.folderArtist("Music/Highway/", "Highway"));
        assertNull(Names.folderArtist("Music/Road Artist/Other/", "Highway"));
        assertNull(Names.folderArtist(null, "Highway"));
        assertNull(Names.folderArtist("Music/Road Artist/Highway/", null));
    }

    @Test
    public void playlist_dropsPlaylistExtensions() {
        assertEquals("Mix", Names.playlist("Mix.m3u8.m3u"));
        assertEquals("Road trip", Names.playlist("Road trip.M3U"));
        assertEquals("Party", Names.playlist("Party.pls"));
        assertEquals("Best of 2.0", Names.playlist("Best of 2.0"));
        assertEquals(".m3u", Names.playlist(".m3u"));
    }

    @Test
    public void duplicateKey() {
        assertEquals(Names.duplicateKey("One More Time", "Daft Punk", "Discovery"),
                Names.duplicateKey("one more time", "DAFT PUNK", "Discovery"));
        assertNotEquals(Names.duplicateKey("One More Time", "Daft Punk", "Discovery"),
                Names.duplicateKey("One More Time", "Daft Punk", "Alive 2007"));
        assertEquals(Names.duplicateKey("Song", null, null), Names.duplicateKey("song", null, null));
    }

    @Test
    public void sameLength() {
        assertTrue(Names.sameLength(320_400, 320_100));
        assertTrue(Names.sameLength(0, 8_000));
        assertFalse(Names.sameLength(320_000, 412_000));
    }
}
