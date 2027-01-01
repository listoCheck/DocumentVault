package ru.documentvault.sync;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.*;

/** Only server ciphertext and opaque document IDs cross the cache boundary. */
public final class MetadataSync {
    public interface Remote {
        byte[] delta(byte[] known) throws Exception; // null for pre-sync deployments
        List<String> ids() throws Exception;
        byte[] get(String id) throws Exception;
    }
    public interface Row { void accept(String id, byte[] ciphertext) throws Exception; }
    private static final int LIMIT = 8 * 1024 * 1024;
    private final Path file;
    private final Map<String,byte[]> cached = new LinkedHashMap<>();

    private static String hash(byte[] bytes) throws Exception {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(bytes));
    }

    public MetadataSync(Path directory, String account) throws Exception {
        file = directory.resolve(hash(account.getBytes(StandardCharsets.UTF_8)) + ".bin");
        try {
            if (Files.size(file) > LIMIT + 512 * 1024) return;
            try (DataInputStream in = new DataInputStream(new BufferedInputStream(Files.newInputStream(file)))) {
                for (String id; !(id = in.readUTF()).isEmpty();) cached.put(valid(id), read(in, in.readInt()));
            }
        } catch (IOException | RuntimeException e) { cached.clear(); }
    }

    private static String valid(String id) throws IOException {
        if (!UUID.fromString(id).toString().equals(id)) throw new IOException("Invalid document ID");
        return id;
    }

    private static byte[] read(DataInputStream in, int n) throws IOException {
        if (n < 29 || n > 1024 * 1024) throw new IOException("Invalid encrypted metadata size");
        byte[] data = new byte[n];
        in.readFully(data);
        return data;
    }

    // The v1 envelope starts with a format byte and a fresh random nonce.
    // Use this public prefix only as a poll hint. Sync verifies the full ciphertext hash.
    public static String revision(byte[] bytes) {
        if (bytes == null) return "";
        String digits = "0123456789ABCDEF";
        StringBuilder out = new StringBuilder(26);
        for (int i = 0; i < 13; i++)
            out.append(digits.charAt((bytes[i] & 255) >>> 4)).append(digits.charAt(bytes[i] & 15));
        return out.toString();
    }

    public boolean preview(Row row) {
        try {
            for (Map.Entry<String,byte[]> entry : cached.entrySet()) row.accept(entry.getKey(), entry.getValue());
            return !cached.isEmpty();
        } catch (Exception e) { cached.clear(); return false; }
    }

    public void sync(Remote remote, Row row) throws Exception {
        StringBuilder known = new StringBuilder();
        for (Map.Entry<String,byte[]> e : cached.entrySet())
            known.append(e.getKey()).append(':').append(hash(e.getValue())).append('\n');
        byte[] delta = remote.delta(known.toString().getBytes(StandardCharsets.US_ASCII));
        Map<String,byte[]> next = new LinkedHashMap<>();
        int[] size = {0};
        Row collect = (id, data) -> {
            row.accept(id, data);
            if (data != null && size[0] + data.length <= LIMIT) {
                size[0] += data.length;
                next.put(id, data);
            }
        };
        if (delta == null) {
            fetch(remote.ids(), remote, collect);
        } else {
            // Ordered UTF UUID + length + envelope. Zero = absent, -1 = cached,
            // -2 = beyond batch budget. An empty UTF string commits the snapshot.
            try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(delta))) {
                List<String> pending = new ArrayList<>();
                for (String id; !(id = in.readUTF()).isEmpty();) {
                    valid(id);
                    int n = in.readInt();
                    if (n == -2) { pending.add(id); continue; }
                    // Preserve list order when only some envelopes exceed the batch budget.
                    fetch(pending, remote, collect);
                    pending.clear();
                    if (n == -1 && !cached.containsKey(id)) throw new IOException("Missing cached metadata");
                    collect.accept(id, n == -1 ? cached.get(id) : n == 0 ? null : read(in, n));
                }
                if (in.available() != 0) throw new IOException("Trailing metadata");
                fetch(pending, remote, collect);
            }
        }
        if (!next.equals(cached)) save(next);
        cached.clear();
        cached.putAll(next);
    }

    private static void fetch(List<String> ids, Remote remote, Row row) throws Exception {
        if (ids.isEmpty()) return;
        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            for (int i = 0; i < ids.size(); i += 4) {
                List<Future<byte[]>> tasks = new ArrayList<>();
                for (String id : ids.subList(i, Math.min(i + 4, ids.size()))) {
                    valid(id);
                    tasks.add(pool.submit(() -> remote.get(id)));
                }
                for (int j = 0; j < tasks.size(); j++) {
                    try { row.accept(ids.get(i + j), tasks.get(j).get()); }
                    catch (ExecutionException e) {
                        if (e.getCause() instanceof Exception) throw (Exception)e.getCause();
                        throw e;
                    }
                }
            }
        } finally { pool.shutdownNow(); }
    }

    private void save(Map<String,byte[]> snapshot) {
        try {
            Files.createDirectories(file.getParent());
            Path tmp = Files.createTempFile(file.getParent(), "sync-", ".tmp");
            try {
                try (DataOutputStream out = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(tmp)))) {
                    for (Map.Entry<String,byte[]> e : snapshot.entrySet()) {
                        out.writeUTF(e.getKey()); out.writeInt(e.getValue().length); out.write(e.getValue());
                    }
                    out.writeUTF("");
                }
                Files.move(tmp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } finally { Files.deleteIfExists(tmp); }
        } catch (IOException | SecurityException ignored) { /* read-only or full disk: network still works */ }
    }
}
