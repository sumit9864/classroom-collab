package com.classroom.util;

import com.classroom.model.FileShareData;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** Ordered receive checks and local file operations, independent of JavaFX. */
public final class SharedFiles {
    private SharedFiles() {}

    public record Item(String name, Path path) {}

    public static String safeName(String name) {
        String base = name.replace('\\', '/');
        base = base.substring(base.lastIndexOf('/') + 1).replaceAll("[\\p{Cntrl}:*?\"<>|]", "_").strip();
        return base.isEmpty() || base.equals(".") || base.equals("..") ? "download" : base;
    }

    public static final class Receipt {
        private final FileShareData start;
        private long bytes;
        private int chunks;

        public Receipt(FileShareData start) { this.start = start; }

        public boolean accept(FileShareData part) {
            byte[] data = part.getChunkData();
            if (!start.getTransferId().equals(part.getTransferId()) || data == null
                    || data.length == 0 || data.length > FileShareData.CHUNK_SIZE
                    || part.getChunkIndex() != chunks || chunks >= start.getTotalChunks()
                    || part.getTotalChunks() != start.getTotalChunks()
                    || part.getTotalBytes() != start.getTotalBytes()
                    || data.length > start.getTotalBytes() - bytes) return false;
            chunks++;
            bytes += data.length;
            return true;
        }

        public double progress() { return bytes / (double) start.getTotalBytes(); }

        public boolean complete(FileShareData end) {
            return end.isComplete() && start.getTransferId().equals(end.getTransferId())
                    && chunks == start.getTotalChunks() && bytes == start.getTotalBytes()
                    && bytes > 0 && bytes == end.getTotalBytes();
        }
    }

    @FunctionalInterface
    public interface Writer { void write(OutputStream out) throws IOException; }

    /** Only replace the chosen destination after the entire output has been written. */
    public static void save(Path destination, Writer write) throws IOException {
        Path temp = Files.createTempFile(destination.toAbsolutePath().getParent(), ".classroom-", ".part");
        try {
            try (OutputStream out = Files.newOutputStream(temp)) {
                write.write(out);
            }
            Files.move(temp, destination, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    public static void zip(List<Item> files, OutputStream out) throws IOException {
        Set<String> used = new HashSet<>();
        try (ZipOutputStream zip = new ZipOutputStream(out)) {
            for (Item item : files) {
                String base = safeName(item.name());
                int dot = base.lastIndexOf('.');
                if (dot <= 0) dot = base.length();
                String name = base;
                for (int n = 2; !used.add(name.toLowerCase(Locale.ROOT)); n++) {
                    name = base.substring(0, dot) + " (" + n + ")" + base.substring(dot);
                }
                zip.putNextEntry(new ZipEntry(name));
                Files.copy(item.path(), zip);
                zip.closeEntry();
            }
        }
    }
}
