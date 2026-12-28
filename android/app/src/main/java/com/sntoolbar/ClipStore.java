package com.sntoolbar;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.ArrayList;
import java.util.Map;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * The files of the Multitool Clipboard (src/undoclip.ts). Each item has a number that only goes up, and up to four
 * kinds of files: N.json (what the list shows; written last, so an item without it doesn't count), N.gz (what was
 * erased), N.png (its small picture) and N-1.png, N-2.jpg... (copies of erased pictures). Used from one thread.
 */
final class ClipStore {
    static final int MOST = 100;
    static final long MOST_BYTES = 50L << 20;

    private final File dir;
    private long last = 0; // the highest number given out

    ClipStore(File dir) {
        this.dir = dir;
        dir.mkdirs();
        Map<Long, Long> whole = sizes();
        for (File f : files()) {
            long no = number(f);
            if (whole.containsKey(no)) last = Math.max(last, no);
            else f.delete(); // left from an item that was never finished
        }
    }

    private File[] files() {
        File[] all = dir.listFiles();
        return all == null ? new File[0] : all;
    }

    private static long number(File f) {
        String n = f.getName();
        int end = 0;
        while (end < n.length() && Character.isDigit(n.charAt(end))) end++;
        return end == 0 || end > 18 ? -1 : Long.parseLong(n.substring(0, end));
    }

    /** The finished items and how many bytes each takes. */
    private Map<Long, Long> sizes() {
        Map<Long, Long> out = new HashMap<>();
        for (File f : files()) if (f.getName().endsWith(".json")) out.put(number(f), 0L);
        out.remove(-1L);
        for (File f : files()) {
            Long had = out.get(number(f));
            if (had != null) out.put(number(f), had + f.length());
        }
        return out;
    }

    String next() {
        last = Math.max(last + 1, System.currentTimeMillis());
        return String.valueOf(last);
    }

    /** Keep a copy of a picture's file for an item that isn't finished yet. Its name, or "" when it can't be read. */
    String addFile(String id, int no, String from) {
        File src = new File(from);
        int dot = from.lastIndexOf('.');
        String name = safe(id) + "-" + no + (dot > from.lastIndexOf('/') && from.length() - dot <= 5 ? from.substring(dot).toLowerCase(java.util.Locale.ROOT) : ".png");
        if (!name.matches("[0-9]+-[0-9]+\\.[a-z0-9]+")) return "";
        try {
            copy(src, new File(dir, name));
            return name;
        } catch (IOException e) {
            new File(dir, name).delete();
            return "";
        }
    }

    /** Finish an item; the oldest ones make room for it. */
    void save(String id, String info, String data, byte[] picture) throws IOException {
        String n = safe(id);
        try {
            try (OutputStream out = new GZIPOutputStream(new FileOutputStream(new File(dir, n + ".gz")))) {
                out.write(data.getBytes(StandardCharsets.UTF_8));
            }
            if (picture != null) write(new File(dir, n + ".png"), picture);
            File part = new File(dir, n + ".part");
            write(part, info.getBytes(StandardCharsets.UTF_8));
            if (!part.renameTo(new File(dir, n + ".json"))) throw new IOException("couldn't finish the item");
        } catch (IOException e) {
            delete(id);
            throw e;
        }
        makeRoom(MOST, MOST_BYTES);
    }

    void makeRoom(int most, long mostBytes) {
        Map<Long, Long> all = sizes();
        List<Long> order = new ArrayList<>(all.keySet());
        Collections.sort(order);
        long bytes = 0;
        for (long b : all.values()) bytes += b;
        for (int i = 0; i < order.size() - 1 && (order.size() - i > most || bytes > mostBytes); i++) {
            bytes -= all.get(order.get(i));
            delete(String.valueOf(order.get(i)));
        }
    }

    /** All items, newest first, as a JSON list: what was given to save(), with "id" and "bytes". */
    String list() {
        Map<Long, Long> all = sizes();
        List<Long> order = new ArrayList<>(all.keySet());
        Collections.sort(order, Collections.reverseOrder());
        StringBuilder out = new StringBuilder("[");
        for (long no : order) {
            try {
                String info = new String(read(new FileInputStream(new File(dir, no + ".json"))), StandardCharsets.UTF_8).trim();
                if (!info.startsWith("{") || info.length() < 3) continue;
                if (out.length() > 1) out.append(',');
                out.append("{\"id\":\"").append(no).append("\",\"bytes\":").append(all.get(no)).append(',').append(info, 1, info.length());
            } catch (IOException e) {
                // left out
            }
        }
        return out.append(']').toString();
    }

    String data(String id) throws IOException {
        return new String(read(new GZIPInputStream(new FileInputStream(new File(dir, safe(id) + ".gz")))), StandardCharsets.UTF_8);
    }

    byte[] picture(String id) throws IOException {
        return read(new FileInputStream(new File(dir, safe(id) + ".png")));
    }

    /** Copy an erased picture's file (a name from addFile) to where NOTE can read it. */
    void copyOut(String name, File to) throws IOException {
        if (!name.matches("[0-9]+-[0-9]+\\.[a-z0-9]+")) throw new IOException("not a picture of the clipboard");
        copy(new File(dir, name), to);
    }

    void delete(String id) {
        long no = Long.parseLong(safe(id));
        new File(dir, no + ".json").delete(); // first: without it the item is gone
        for (File f : files()) if (number(f) == no) f.delete();
    }

    void clear() {
        for (File f : files()) f.delete();
    }

    private static String safe(String id) {
        if (!id.matches("[0-9]{1,18}")) throw new IllegalArgumentException("not an item");
        return id;
    }

    private static void write(File f, byte[] b) throws IOException {
        try (OutputStream out = new FileOutputStream(f)) {
            out.write(b);
        }
    }

    private static void copy(File from, File to) throws IOException {
        try (InputStream in = new FileInputStream(from); OutputStream out = new FileOutputStream(to)) {
            byte[] b = new byte[65536];
            for (int n; (n = in.read(b)) > 0; ) out.write(b, 0, n);
        }
    }

    private static byte[] read(InputStream from) throws IOException {
        try (InputStream in = from) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] b = new byte[65536];
            for (int n; (n = in.read(b)) > 0; ) out.write(b, 0, n);
            return out.toByteArray();
        }
    }
}
