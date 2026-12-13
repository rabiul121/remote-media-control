package com.remotemedia.control;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class TransferFileTypesTest {
    @Test public void identifiesCommonPhoneFileTypesFromMimeOrName() {
        assertEquals("Photos", TransferFileTypes.category("photo.heic", null));
        assertEquals("Video", TransferFileTypes.category("movie.mkv", null));
        assertEquals("Audio", TransferFileTypes.category("track.flac", "audio/flac"));
        assertEquals("Documents", TransferFileTypes.category("report.docx", null));
        assertEquals("Documents", TransferFileTypes.category("book.epub", "application/epub+zip"));
        assertEquals("Archives", TransferFileTypes.category("backup.7z", null));
        assertEquals("Other", TransferFileTypes.category("unknown.bin", "application/octet-stream"));
    }
}
