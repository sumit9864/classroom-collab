package com.classroom;

import com.classroom.model.FileShareData;
import com.classroom.util.SharedFiles;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.zip.ZipFile;

import static org.junit.jupiter.api.Assertions.*;

class SharedFilesTest {
    @TempDir Path dir;

    @Test void requiresOrderedChunksAndExactCompletionSize() {
        var receipt = new SharedFiles.Receipt(FileShareData.start("t", "a", 5, 2));
        var first = FileShareData.chunk("t", "a", 5, 2, 0, new byte[3]);
        var last = FileShareData.chunk("t", "a", 5, 2, 1, new byte[2]);
        var done = FileShareData.complete("t", "a", 5);
        assertFalse(receipt.accept(last));
        assertTrue(receipt.accept(first));
        assertFalse(receipt.accept(first));
        assertEquals(0.6, receipt.progress());
        assertFalse(receipt.complete(done));
        assertFalse(receipt.accept(FileShareData.chunk("t", "a", 5, 2, 1, new byte[3])));
        assertTrue(receipt.accept(last));
        assertFalse(receipt.complete(FileShareData.complete("t", "a", -1)));
        assertTrue(receipt.complete(done));
    }

    @Test void archiveKeepsAllCollidingNamesAndRemovesFolders() throws Exception {
        Path src = Files.writeString(dir.resolve("data"), "sample bytes");
        Path zip = dir.resolve("out.zip");
        var entries = List.of("sensor.txt", "sensor (2).txt", "sub/sensor.txt", "sub\\SENSOR.TXT")
                .stream().map(name -> new SharedFiles.Item(name, src)).toList();
        SharedFiles.save(zip, output -> SharedFiles.zip(entries, output));
        try (ZipFile file = new ZipFile(zip.toFile())) {
            assertEquals(4, file.size());
            for (String name : List.of("sensor.txt","sensor (2).txt","sensor (3).txt","SENSOR (4).TXT")) {
                assertEquals("sample bytes", new String(file.getInputStream(file.getEntry(name)).readAllBytes()));
            }
        }
    }

    @Test void failedSavePreservesExistingDestination() throws Exception {
        Path original = Files.writeString(dir.resolve("notes.txt"), "keep");
        assertThrows(IOException.class, () -> SharedFiles.save(original, out -> {
            out.write(1);
            throw new IOException("Interrupted write");
        }));
        assertEquals("keep", Files.readString(original));
        try (var items = Files.list(dir)) { assertEquals(1, items.count()); }
    }
}
