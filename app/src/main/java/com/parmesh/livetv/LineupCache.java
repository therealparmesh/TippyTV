package com.parmesh.livetv;

import android.content.Context;
import android.util.AtomicFile;
import android.util.Log;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

import javax.crypto.Cipher;
import javax.crypto.CipherOutputStream;
import javax.crypto.spec.GCMParameterSpec;

/** One replaceable, encrypted snapshot per signed-in profile. Stream URLs can contain passwords. */
final class LineupCache {
    // Compressed snapshots are optional. Bound heap use on low-memory TVs.
    static final int MAX_BYTES = 25 * 1024 * 1024;
    private static final int IO_BUFFER_BYTES = 64 * 1024;
    // AtomicFile requires per-file coordination across activity instances sharing a profile.
    private static final ConcurrentHashMap<String, Object> LOCKS = new ConcurrentHashMap<>();
    private final AtomicFile file;
    private final Object lock;
    private volatile boolean closed;
    private volatile boolean removed;
    private byte[] savedDigest;

    LineupCache(Context context, Jellyfin.Session profile) {
        String name = "lineup-v1-" + SessionStore.profileId(profile);
        file = new AtomicFile(new File(context.getCacheDir(), name));
        lock = LOCKS.computeIfAbsent(name, key -> new Object());
    }

    List<Channels.Channel> read(TvSource source) {
        try (FileInputStream input = open();
                DataInputStream raw = new DataInputStream(input)) {
            byte[] iv = new byte[12];
            raw.readFully(iv);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, SessionStore.key(), new GCMParameterSpec(128, iv));
            long length = input.getChannel().size() - iv.length;
            if (length < 16 || length > MAX_BYTES) return List.of();
            // Decrypt in 64 KiB chunks and avoid copying the full buffer when doFinal() emits
            // the authenticated plaintext in one array (Android Conscrypt).
            ByteArrayOutputStream plain = null;
            byte[] buf = new byte[65536];
            for (int n; (n = input.read(buf)) != -1; ) {
                byte[] chunk = cipher.update(buf, 0, n);
                if (chunk != null && chunk.length > 0) {
                    if (plain == null)
                        plain =
                                new ByteArrayOutputStream(
                                        (int) Math.max(chunk.length, length - 16));
                    plain.write(chunk);
                }
            }
            byte[] tail = cipher.doFinal();
            byte[] compressed;
            if (plain == null) {
                compressed = tail != null ? tail : new byte[0];
            } else {
                if (tail != null && tail.length > 0) plain.write(tail);
                compressed = plain.toByteArray();
                plain = null;
            }
            try (DataInputStream data =
                    new DataInputStream(
                            new BufferedInputStream(
                                    new GZIPInputStream(
                                            new ByteArrayInputStream(compressed), IO_BUFFER_BYTES),
                                    IO_BUFFER_BYTES))) {
                int header = data.readInt();
                // Older snapshots start with a nonnegative channel count and have no categories.
                int size = header < 0 ? ~header : header;
                List<Channels.Channel> channels = new ArrayList<>();
                Map<String, PlaylistSource.Entry> entries = new LinkedHashMap<>();
                for (int i = 0; i < size; i++) {
                    String id = data.readUTF();
                    String name = data.readUTF();
                    String number = data.readUTF();
                    boolean adult = data.readBoolean();
                    List<String> groups = List.of();
                    if (header < 0) {
                        int count = data.readUnsignedShort();
                        if (count > 0) {
                            groups = new ArrayList<>();
                            for (int g = 0; g < count; g++) groups.add(data.readUTF());
                        }
                    }
                    if (source instanceof PlaylistSource) {
                        entries.put(
                                id,
                                new PlaylistSource.Entry(
                                        name,
                                        number,
                                        data.readUTF(),
                                        data.readUTF(),
                                        adult,
                                        groups));
                    } else {
                        channels.add(
                                new Channels.Channel(
                                        id, name, number, data.readBoolean(), adult, groups));
                    }
                }
                if (data.read() != -1) throw new IOException("Invalid lineup snapshot");
                savedDigest = digest(compressed);
                return source instanceof PlaylistSource playlist
                        ? playlist.channelList(entries)
                        : channels;
            }
        } catch (FileNotFoundException missing) {
            return List.of();
        } catch (Exception | OutOfMemoryError unreadable) {
            Log.w("LineupCache", "Saved lineup unavailable");
            return List.of();
        }
    }

    private FileInputStream open() throws FileNotFoundException {
        synchronized (lock) {
            return file.openRead();
        }
    }

    private void encode(
            List<Channels.Channel> channels, TvSource source, DataOutputStream data)
            throws IOException {
        data.writeInt(~channels.size());
        for (int i = 0; i < channels.size(); i++) {
            if ((i & 255) == 0 && closed) throw new ClosedLineup();
            Channels.Channel c = channels.get(i);
            data.writeUTF(c.id());
            data.writeUTF(c.name());
            data.writeUTF(c.number());
            data.writeBoolean(c.adult());
            if (c.categories().size() > 65535) throw new IOException("Too many channel categories");
            data.writeShort(c.categories().size());
            for (String group : c.categories()) data.writeUTF(group);
            if (source instanceof PlaylistSource playlist) {
                PlaylistSource.Entry e = playlist.entry(c.id());
                data.writeUTF(e.guide());
                data.writeUTF(e.url());
            } else {
                data.writeBoolean(c.favorite());
            }
        }
    }

    private static final class BoundedOutputStream extends FilterOutputStream {
        private final int limit;
        private int count;

        BoundedOutputStream(OutputStream out, int limit) {
            super(out);
            this.limit = limit;
        }

        @Override
        public void write(int b) throws IOException {
            if (++count > limit) throw new OversizedLineup();
            out.write(b);
        }

        @Override
        public void write(byte[] b, int off, int len) throws IOException {
            count += len;
            if (count > limit) throw new OversizedLineup();
            out.write(b, off, len);
        }
    }

    private static final class OversizedLineup extends IOException {}

    private static final class ClosedLineup extends IOException {}

    void write(List<Channels.Channel> channels, TvSource source) {
        if (closed) return;
        try {
            // Hash the compressed stream directly into a discarding sink to check size and skip
            // unchanged rewrites without buffering megabytes of compressed bytes in RAM.
            MessageDigest sha = MessageDigest.getInstance("SHA-256");
            OutputStream sink =
                    new OutputStream() {
                        @Override
                        public void write(int b) {}

                        @Override
                        public void write(byte[] b, int off, int len) {}
                    };
            try (DataOutputStream measure =
                    new DataOutputStream(
                            new BufferedOutputStream(
                                    new GZIPOutputStream(
                                            new BoundedOutputStream(
                                                    new DigestOutputStream(sink, sha),
                                                    MAX_BYTES - 16),
                                            IO_BUFFER_BYTES),
                                    IO_BUFFER_BYTES))) {
                encode(channels, source, measure);
            }
            if (closed) return;
            byte[] digest = sha.digest();
            if (Arrays.equals(digest, savedDigest) && file.getBaseFile().isFile()) return;
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, SessionStore.key());
            synchronized (lock) {
                if (closed) return;
                FileOutputStream output = file.startWrite();
                try {
                    output.write(cipher.getIV());
                    // Leave output open for AtomicFile.finishWrite() to fsync and close it.
                    OutputStream unclosed =
                            new FilterOutputStream(
                                    new BufferedOutputStream(output, IO_BUFFER_BYTES)) {
                                @Override
                                public void write(byte[] b, int off, int len) throws IOException {
                                    out.write(b, off, len);
                                }

                                @Override
                                public void close() throws IOException {
                                    out.flush();
                                }
                            };
                    // Buffer compressed bytes in 64 KiB chunks before Keystore CipherOutputStream
                    // so hardware Keymaster is not invoked per 512-byte GZIP block.
                    try (DataOutputStream data =
                            new DataOutputStream(
                                    new BufferedOutputStream(
                                            new GZIPOutputStream(
                                                    new BufferedOutputStream(
                                                            new CipherOutputStream(
                                                                    unclosed, cipher),
                                                            IO_BUFFER_BYTES),
                                                    IO_BUFFER_BYTES),
                                            IO_BUFFER_BYTES))) {
                        encode(channels, source, data);
                    }
                    if (closed) throw new ClosedLineup();
                    file.finishWrite(output);
                    savedDigest = digest;
                } catch (IOException | RuntimeException failure) {
                    file.failWrite(output);
                    if (removed) file.delete();
                    throw failure;
                }
            }
        } catch (ClosedLineup ignored) {
            // Activity closed or profile removed mid-write; cleanup already queued.
        } catch (OversizedLineup oversized) {
            clear();
        } catch (Exception | OutOfMemoryError unavailable) {
            clear();
            Log.w("LineupCache", "Could not save lineup");
        }
    }

    private static byte[] digest(byte[] bytes) throws NoSuchAlgorithmException {
        return MessageDigest.getInstance("SHA-256").digest(bytes);
    }

    void close(boolean remove) {
        closed = true;
        if (!remove) return;
        removed = true;
        new Thread(this::deleteFile, "lineup-delete").start();
    }

    private void deleteFile() {
        synchronized (lock) {
            file.delete();
        }
    }

    void clear() {
        synchronized (lock) {
            if (!closed) file.delete();
        }
    }
}
