package ru.documentvault.sync;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Arrays;
import java.util.UUID;

/** Only client code decrypts a trash label. Never retain the decrypted OCR payload. */
public final class TrashEntry {
    public final String id;
    private final String label;
    public interface Decrypt { byte[] read(String id) throws Exception; }
    public interface Title { String read(byte[] plain) throws Exception; }

    public TrashEntry(String id, long expires, boolean hasMetadata, Decrypt decrypt, Title title) throws Exception {
        this.id = UUID.fromString(id).toString();
        String name = "";
        if (hasMetadata) {
            byte[] plain = decrypt.read(this.id);
            try { name = title.read(plain); } finally { Arrays.fill(plain, (byte)0); }
        }
        String date = Instant.ofEpochSecond(expires).atZone(ZoneId.systemDefault())
            .format(DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm"));
        label = (name.trim().isEmpty() ? this.id : name) + "  ·  до " + date;
    }
    @Override public String toString() { return label; }
}
