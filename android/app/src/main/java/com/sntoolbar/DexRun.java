package com.sntoolbar;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Works out what a method of another app would send to a service, given its arguments: its instructions (Android's dex
 * format) are gone through one by one here, on made-up objects. Nothing of the app itself runs, and nothing is
 * sent. What can't be known (the state of the app, answers of the system) is "unknown"; where the way on hangs on that,
 * every way is followed. For EraserCommand.
 */
final class DexRun {
    static final int STEPS = 60000, WAYS = 600, MORE = 400, DEPTH = 14;
    static final long TIME = 5000; // ms for one method with one set of arguments

    // ------------------------------------------------------------------ the files

    static final class Method {
        Dex dex;
        String type, name, returns;
        int code;
        boolean isStatic;
        List<String> params;
        String key() { return name + params + returns; }
        @Override public String toString() { return type + "->" + name + params + returns; }
    }

    static final class Field {
        String type, name, kind;
        boolean isFinal;
        @Override public String toString() { return type + "->" + name; }
    }

    static final class Dex {
        final byte[] b;
        final int strings, types, protos, fields, methods, classDefs, classes;

        Dex(byte[] bytes) {
            b = bytes;
            strings = i4(0x3c);
            types = i4(0x44);
            protos = i4(0x4c);
            fields = i4(0x54);
            methods = i4(0x5c);
            classes = i4(0x60);
            classDefs = i4(0x64);
        }

        int u2(int o) { return (b[o] & 255) | (b[o + 1] & 255) << 8; }
        int i4(int o) { return u2(o) | u2(o + 2) << 16; }

        int at; // where uleb goes on
        int uleb() {
            int r = 0, s = 0, x;
            do {
                x = b[at++] & 255;
                r |= (x & 127) << s;
                s += 7;
            } while (x > 127);
            return r;
        }

        String string(int i) {
            int o = i4(strings + 4 * i);
            while ((b[o++] & 128) != 0) { } // its length
            int end = o;
            while (b[end] != 0) end++;
            return new String(b, o, end - o, StandardCharsets.UTF_8);
        }

        Set<Integer> stringsWith(String s) {
            Set<Integer> out = new HashSet<>();
            for (int i = 0, n = i4(0x38); i < n; i++) if (string(i).contains(s)) out.add(i);
            return out;
        }

        String type(int i) { return string(i4(types + 4 * i)); }
        String classType(int c) { return type(i4(classDefs + 32 * c)); }
        String superOf(int c) {
            int s = i4(classDefs + 32 * c + 8);
            return s == -1 ? null : type(s);
        }

        Field field(int f) {
            Field out = new Field();
            out.type = type(u2(fields + 8 * f));
            out.kind = type(u2(fields + 8 * f + 2));
            out.name = string(i4(fields + 8 * f + 4));
            return out;
        }

        Method method(int m) {
            Method out = new Method();
            int proto = protos + 12 * u2(methods + 8 * m + 2), list = i4(proto + 8);
            out.dex = this;
            out.type = type(u2(methods + 8 * m));
            out.name = string(i4(methods + 8 * m + 4));
            out.returns = type(i4(proto + 4));
            out.params = new ArrayList<>();
            if (list != 0) for (int i = 0, n = i4(list); i < n; i++) out.params.add(type(u2(list + 4 + 2 * i)));
            return out;
        }

        List<Method> methodsOf(int c) {
            List<Method> out = new ArrayList<>();
            at = i4(classDefs + 32 * c + 24);
            if (at == 0) return out;
            int sf = uleb(), inf = uleb(), direct = uleb(), virtual = uleb();
            for (int i = 0; i < 2 * (sf + inf); i++) uleb();
            for (int part = 0; part < 2; part++) {
                int id = 0;
                for (int i = 0, n = part == 0 ? direct : virtual; i < n; i++) {
                    id += uleb();
                    int flags = uleb(), code = uleb();
                    Method m = method(id);
                    m.code = code;
                    m.isStatic = (flags & 8) != 0;
                    out.add(m);
                }
            }
            return out;
        }

        /** The numbers of the methods this one calls. */
        Set<Integer> calls(Method m) {
            Set<Integer> out = new HashSet<>();
            if (m.code == 0) return out;
            int size = i4(m.code + 12), at = m.code + 16;
            for (int pc = 0; pc < size; ) {
                int w = u2(at + pc * 2), op = w & 0xff;
                if (op == 0 && w != 0) break; // a table after the code
                if (op >= 0x6e && op <= 0x72 || op >= 0x74 && op <= 0x78) out.add(u2(at + pc * 2 + 2));
                pc += WIDTH[op];
            }
            return out;
        }

        /** Whether a method has one of these texts in it. */
        boolean says(Method m, Set<Integer> texts) {
            if (texts.isEmpty() || m.code == 0) return false;
            int size = i4(m.code + 12), at = m.code + 16;
            for (int pc = 0; pc < size; ) {
                int w = u2(at + pc * 2), op = w & 0xff;
                if (op == 0 && w != 0) return false; // a table after the code
                if (op == 0x1a && texts.contains(u2(at + pc * 2 + 2)) || op == 0x1b && texts.contains(i4(at + pc * 2 + 2))) return true;
                pc += WIDTH[op];
            }
            return false;
        }
    }

    /** A class of the app: which file it's in, and what's known of it. */
    static final class Kind {
        Dex dex;
        int no;
        String type, above;
        Map<String, Method> methods;
        Map<String, Field> statics;
        Map<String, Object> values; // of its fixed fields
    }

    /** An installed app's code. */
    static DexRun of(android.content.Context ctx, String pkg) throws Exception {
        android.content.pm.ApplicationInfo app = ctx.getPackageManager().getApplicationInfo(pkg, 0);
        List<String> from = new ArrayList<>();
        from.add(app.sourceDir);
        if (app.splitSourceDirs != null) from.addAll(Arrays.asList(app.splitSourceDirs));
        DexRun run = new DexRun();
        for (String f : from) {
            try (java.util.zip.ZipFile z = new java.util.zip.ZipFile(f)) {
                for (java.util.Enumeration<? extends java.util.zip.ZipEntry> e = z.entries(); e.hasMoreElements(); ) {
                    java.util.zip.ZipEntry entry = e.nextElement();
                    if (!entry.getName().matches("classes\\d*\\.dex")) continue;
                    try (java.io.InputStream in = z.getInputStream(entry)) {
                        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
                        byte[] b = new byte[1 << 16];
                        for (int n; (n = in.read(b)) > 0; ) out.write(b, 0, n);
                        run.files.add(new Dex(out.toByteArray()));
                    }
                }
            }
        }
        return run;
    }

    final List<Dex> files = new ArrayList<>();
    private Map<String, Kind> kinds;

    Kind kind(String type) {
        if (kinds == null) {
            kinds = new HashMap<>();
            for (Dex d : files) {
                for (int c = 0; c < d.classes; c++) {
                    Kind k = new Kind();
                    k.dex = d;
                    k.no = c;
                    k.type = d.classType(c);
                    if (!kinds.containsKey(k.type)) kinds.put(k.type, k);
                }
            }
        }
        Kind k = kinds.get(type);
        if (k != null && k.methods == null) {
            k.above = k.dex.superOf(k.no);
            k.methods = new HashMap<>();
            for (Method m : k.dex.methodsOf(k.no)) k.methods.put(m.key(), m);
        }
        return k;
    }

    /** The method that is run for a call on an object of this type, or null when it isn't the app's. */
    Method find(String type, String key) {
        for (Kind k = kind(type); k != null; k = kind(k.above)) {
            Method m = k.methods.get(key);
            if (m != null) return m;
            if (k.above == null) break;
        }
        return null;
    }

    // ------------------------------------------------------------------ values
    // Integer (also short, char, boolean, and a float that was just loaded), Long, Float, Double, String, Object[] (an
    // array), Thing, Unknown. Null is Integer 0, as in the instructions.

    static class Unknown {
        final String what;
        Unknown(String what) { this.what = what; }
        @Override public String toString() { return "?" + what; }
    }

    static class Thing {
        final String type;
        final Map<String, Object> has = new HashMap<>();
        Thing(String type) { this.type = type; }
        @Override public String toString() { return "?" + type; }
    }

    /** A message being written. */
    static final class Parcel extends Thing {
        String token;
        final List<Object> parts = new ArrayList<>();
        String why;
        Parcel() { super("Landroid/os/Parcel;"); }
    }

    /** A message that was sent. */
    static final class Message {
        String token, why; // why: something in it isn't known
        int code = -1;
        List<Object> parts;
        @Override public String toString() {
            StringBuilder s = new StringBuilder("code ").append(code < 0 ? "?" : code).append(" [");
            for (int i = 0; i < parts.size(); i++) s.append(i > 0 ? ", " : "").append(parts.get(i));
            return s.append("]").append(why == null ? "" : " (" + why + ")").toString();
        }
    }

    // ------------------------------------------------------------------ every way through a method

    static final class Result {
        final Map<String, Message> sent = new LinkedHashMap<>(); // the different messages, over all ways
        boolean twice = false; // one way sent two different ones
        int ways = 0, failed = 0;
        boolean all = true; // every way was followed
        String problem;
        final Set<Method> used = new java.util.LinkedHashSet<>();

        @Override public String toString() {
            return (sent.isEmpty() ? "nothing sent" : sent.values().toString()) + ", ways " + ways + (all ? "" : " (not all)") + (twice ? ", more than one at a time" : "") + (failed > 0 ? ", " + failed + " failed: " + problem : "");
        }
    }

    Result run(Method m, List<Object> args) {
        Result r = new Result();
        long until = System.currentTimeMillis() + TIME;
        List<Boolean> choices = new ArrayList<>();
        java.util.Random dice = null; // too many ways to follow them all: then some more, here and there
        do {
            if (r.ways >= WAYS + MORE || System.currentTimeMillis() > until) break;
            if (dice == null && r.ways >= WAYS) {
                r.all = false;
                dice = new java.util.Random(7);
            }
            if (dice != null) {
                choices.clear();
                for (int k = 0; k <= 60; k++) choices.add(dice.nextBoolean());
            }
            Way w = new Way(choices, r);
            r.ways++;
            try {
                w.go(m, m.isStatic ? null : new Thing(m.type), args, 0);
            } catch (Ended e) {
                if (e.getMessage() != null) {
                    r.failed++;
                    r.problem = e.getMessage();
                    r.all = false;
                }
            } catch (RuntimeException e) {
                r.failed++;
                r.problem = String.valueOf(e);
                r.all = false;
            }
            if (w.sent.size() > 1) r.twice = true;
            for (Message x : w.sent.values()) r.sent.put(x.toString(), x);
            if (dice != null) continue;
            while (!choices.isEmpty() && choices.get(choices.size() - 1)) choices.remove(choices.size() - 1);
            if (!choices.isEmpty()) choices.set(choices.size() - 1, true);
        } while (!choices.isEmpty());
        if (!choices.isEmpty()) r.all = false;
        return r;
    }

    /** This way is over: the app would have stopped with an error here (no message), or it can't be followed (a message). */
    private static final class Ended extends RuntimeException {
        Ended(String why) { super(why); }
    }

    /** A fixed field's value, from the class's own start-up. */
    private Object fixed(Field f) {
        if (f.type.equals("Landroid/os/Build;") && f.kind.equals("Ljava/lang/String;")) { // which tablet this is
            try {
                Object v = android.os.Build.class.getField(f.name).get(null);
                return v instanceof String ? v : new Unknown(f.name);
            } catch (Throwable t) {
                return new Unknown(f.name);
            }
        }
        Kind k = kind(f.type);
        while (k != null) {
            values(k);
            Field own = k.statics.get(f.name);
            if (own != null) {
                Object v = own.isFinal ? k.values.get(f.name) : null;
                return v != null ? v : new Unknown(f.name);
            }
            k = k.above == null ? null : kind(k.above);
        }
        return new Unknown(f.name);
    }

    private void values(Kind k) {
        if (k.statics != null) return;
        k.statics = new HashMap<>();
        k.values = new HashMap<>();
        Dex d = k.dex;
        d.at = d.i4(d.classDefs + 32 * k.no + 24);
        List<Field> order = new ArrayList<>();
        if (d.at != 0) {
            int n = d.uleb(), id = 0;
            d.uleb();
            d.uleb();
            d.uleb();
            for (int i = 0; i < n; i++) {
                id += d.uleb();
                int flags = d.uleb();
                Field f = d.field(id);
                f.isFinal = (flags & 16) != 0;
                order.add(f);
                k.statics.put(f.name, f);
            }
        }
        int list = d.i4(d.classDefs + 32 * k.no + 28);
        int given = 0;
        if (list != 0) {
            d.at = list;
            for (int i = 0, n = d.uleb(); i < n && i < order.size(); i++) {
                int head = d.b[d.at++] & 255, type = head & 31, size = (head >> 5) + 1;
                Object v;
                if (type == 0x1f) v = head >> 5;
                else if (type == 0x1e) v = 0;
                else if (type == 0x1c || type == 0x1d) break;
                else {
                    long x = 0;
                    for (int j = 0; j < size; j++) x |= (d.b[d.at + j] & 255L) << 8 * j;
                    int gone = 64 - 8 * size;
                    d.at += size;
                    if (type == 0 || type == 2 || type == 4) v = (int) (x << gone >> gone);
                    else if (type == 3) v = (int) x;
                    else if (type == 6) v = x << gone >> gone;
                    else if (type == 0x10) v = Float.intBitsToFloat((int) (x << 32 - 8 * size));
                    else if (type == 0x11) v = Double.longBitsToDouble(x << gone);
                    else if (type == 0x17) v = d.string((int) x);
                    else v = new Unknown(order.get(i).name);
                }
                k.values.put(order.get(i).name, v);
                given++;
            }
        }
        Method start = k.methods.get("<clinit>[]V");
        for (int i = given; i < order.size(); i++) if (start == null) k.values.put(order.get(i).name, zero(order.get(i).kind));
        if (start == null) return;
        // What it sets counts only when there's one way through it.
        Map<String, Object> before = new HashMap<>(k.values);
        List<Boolean> choices = new ArrayList<>();
        Way w = new Way(choices, new Result());
        w.starting = k;
        boolean ok = true;
        try {
            w.go(start, null, new ArrayList<>(), 1);
        } catch (RuntimeException e) {
            ok = false;
        }
        if (!ok || !choices.isEmpty()) {
            for (Field f : order) if (w.set.contains(f.name) || !before.containsKey(f.name)) k.values.remove(f.name);
        } else for (Field f : order) if (!k.values.containsKey(f.name)) k.values.put(f.name, zero(f.kind));
    }

    private static Object zero(String kind) {
        return kind.equals("J") ? (Object) 0L : kind.equals("D") ? (Object) 0.0 : kind.equals("F") ? (Object) 0f : (Object) 0;
    }

    private final Map<String, Boolean> sends = new HashMap<>();

    /** Whether a method has to do with messages, itself or in what it calls. */
    private boolean sends(Method m, int depth) {
        if (m.code == 0) return false;
        String id = m.toString();
        Boolean known = sends.get(id);
        if (known != null) return known;
        sends.put(id, false); // while looking: it may call itself
        boolean yes = false;
        Dex d = m.dex;
        int size = d.i4(m.code + 12), at = m.code + 16;
        for (int pc = 0; pc < size && !yes; ) {
            int w = d.u2(at + pc * 2), op = w & 0xff;
            if (op == 0 && w != 0) break;
            if (op == 0x22 && depth < 4) { // something made to be run elsewhere (see system())
                Method run = find(d.type(d.u2(at + pc * 2 + 2)), "run[]V");
                yes = run != null && sends(run, depth + 1);
            } else if (op >= 0x6e && op <= 0x72 || op >= 0x74 && op <= 0x78) {
                Method c = d.method(d.u2(at + pc * 2 + 2));
                if (c.type.equals("Landroid/os/Parcel;") || c.name.equals("transact")) yes = true;
                else if (depth < 4) {
                    Method own = find(c.type, c.key());
                    yes = own != null && sends(own, depth + 1);
                }
            }
            pc += WIDTH[op];
        }
        if (yes || depth == 0) sends.put(id, yes);
        else sends.remove(id);
        return yes;
    }

    // ------------------------------------------------------------------ one way

    private final class Way {
        final List<Boolean> choices;
        final Result result;
        final Map<String, Message> sent = new LinkedHashMap<>();
        final Set<String> set = new HashSet<>();
        Kind starting; // the class whose start-up this is
        int next = 0, steps = 0;

        Way(List<Boolean> choices, Result result) {
            this.choices = choices;
            this.result = result;
        }

        /** What can't be known: first no, then (another time through) yes. */
        boolean either() {
            if (next == choices.size()) {
                if (next > 60) throw new Ended("too many unknowns");
                choices.add(false);
            }
            return choices.get(next++);
        }

        int i(Object o) {
            if (o instanceof Integer) return (Integer) o;
            if (o instanceof Float) return Float.floatToRawIntBits((Float) o);
            throw new NotKnown();
        }
        long l(Object o) {
            if (o instanceof Long) return (Long) o;
            if (o instanceof Double) return Double.doubleToRawLongBits((Double) o);
            throw new NotKnown();
        }
        float f(Object o) {
            if (o instanceof Float) return (Float) o;
            return Float.intBitsToFloat(i(o));
        }
        double d(Object o) {
            if (o instanceof Double) return (Double) o;
            return Double.longBitsToDouble(l(o));
        }

        Object go(Method m, Object self, List<Object> args, int depth) {
            if (depth > DEPTH) throw new Ended("too deep");
            Dex d = m.dex;
            result.used.add(m);
            int regs = d.u2(m.code), ins = d.u2(m.code + 2), at = m.code + 16;
            Object[] v = new Object[regs];
            Arrays.fill(v, new Unknown("empty"));
            int p = regs - ins;
            if (!m.isStatic) v[p++] = self;
            for (int k = 0; k < m.params.size(); k++) {
                v[p] = args.get(k);
                p += wide(m.params.get(k)) ? 2 : 1;
            }
            Object result = 0;
            int pc = 0;
            while (true) {
                if (++steps > STEPS) throw new Ended("too long");
                int here = at + pc * 2, w = d.u2(here), op = w & 0xff, hi = w >> 8, a = hi & 15, b = hi >> 4, n = here + 2;
                int to = pc + WIDTH[op];
                switch (op) {
                    case 0x00: break;
                    case 0x01: case 0x04: case 0x07: v[a] = v[b]; break;
                    case 0x02: case 0x05: case 0x08: v[hi] = v[d.u2(n)]; break;
                    case 0x03: case 0x06: case 0x09: v[d.u2(n)] = v[d.u2(n + 2)]; break;
                    case 0x0a: case 0x0b: case 0x0c: v[hi] = result; break;
                    case 0x0d: v[hi] = new Unknown("error"); break;
                    case 0x0e: return 0;
                    case 0x0f: case 0x10: case 0x11: return v[hi];
                    case 0x12: v[a] = (b << 28) >> 28; break;
                    case 0x13: v[hi] = (int) (short) d.u2(n); break;
                    case 0x14: v[hi] = d.i4(n); break;
                    case 0x15: v[hi] = d.u2(n) << 16; break;
                    case 0x16: v[hi] = (long) (short) d.u2(n); break;
                    case 0x17: v[hi] = (long) d.i4(n); break;
                    case 0x18: v[hi] = (d.i4(n) & 0xffffffffL) | (long) d.i4(n + 4) << 32; break;
                    case 0x19: v[hi] = (long) d.u2(n) << 48; break;
                    case 0x1a: v[hi] = d.string(d.u2(n)); break;
                    case 0x1b: v[hi] = d.string(d.i4(n)); break;
                    case 0x1c: v[hi] = new Unknown("class"); break;
                    case 0x1d: case 0x1e: case 0x1f: break;
                    case 0x20: v[a] = none(v[b]) ? (Object) 0 : new Unknown("kind"); break;
                    case 0x21: v[a] = v[b] instanceof Object[] ? (Object) ((Object[]) v[b]).length : new Unknown("length"); break;
                    case 0x22: {
                        String type = d.type(d.u2(n));
                        v[hi] = new Thing(type);
                        break;
                    }
                    case 0x23: {
                        Object size = v[b];
                        if (!(size instanceof Integer) || (Integer) size < 0 || (Integer) size > 5000) v[a] = new Unknown("array");
                        else {
                            Object[] x = new Object[(Integer) size];
                            Arrays.fill(x, zero(d.type(d.u2(n)).substring(1)));
                            v[a] = x;
                        }
                        break;
                    }
                    case 0x24: case 0x25: {
                        Object[] x = new Object[op == 0x24 ? b : hi];
                        for (int k = 0; k < x.length; k++) x[k] = v[op == 0x25 ? d.u2(n + 2) + k : k == 4 ? a : d.u2(n + 2) >> 4 * k & 15];
                        result = x;
                        break;
                    }
                    case 0x26: {
                        int t = here + 2 * d.i4(n), size = d.u2(t + 2), count = d.i4(t + 4);
                        if (v[hi] instanceof Object[]) {
                            Object[] x = (Object[]) v[hi];
                            boolean whole = x.length > 0 && (x[0] instanceof Integer);
                            for (int k = 0; k < count && k < x.length; k++) {
                                int q = t + 8 + k * size;
                                if (size == 1) x[k] = (int) d.b[q];
                                else if (size == 2) x[k] = (int) (short) d.u2(q);
                                else if (size == 4) x[k] = whole ? (Object) d.i4(q) : (Object) Float.intBitsToFloat(d.i4(q));
                                else {
                                    long y = (d.i4(q) & 0xffffffffL) | (long) d.i4(q + 4) << 32;
                                    x[k] = x[k] instanceof Double ? (Object) Double.longBitsToDouble(y) : (Object) y;
                                }
                            }
                        }
                        break;
                    }
                    case 0x27: throw new Ended(null); // an error of its own
                    case 0x28: to = pc + (byte) hi; break;
                    case 0x29: to = pc + (short) d.u2(n); break;
                    case 0x2a: to = pc + d.i4(n); break;
                    case 0x2b: case 0x2c: {
                        int t = here + 2 * d.i4(n), size = d.u2(t + 2);
                        int[] keys = new int[size], goes = new int[size];
                        for (int k = 0; k < size; k++) {
                            keys[k] = op == 0x2b ? d.i4(t + 4) + k : d.i4(t + 4 + 4 * k);
                            goes[k] = op == 0x2b ? d.i4(t + 8 + 4 * k) : d.i4(t + 4 + 4 * size + 4 * k);
                        }
                        for (int k = 0; k < size; k++) {
                            if (v[hi] instanceof Integer ? (Integer) v[hi] == keys[k] : either()) {
                                to = pc + goes[k];
                                break;
                            }
                        }
                        break;
                    }
                    case 0x32: case 0x33: case 0x34: case 0x35: case 0x36: case 0x37:
                        if (is(op - 0x32, v[a], v[b])) to = pc + (short) d.u2(n);
                        break;
                    case 0x38: case 0x39: case 0x3a: case 0x3b: case 0x3c: case 0x3d:
                        if (is(op - 0x38, v[hi], 0)) to = pc + (short) d.u2(n);
                        break;
                    case 0x60: case 0x61: case 0x62: case 0x63: case 0x64: case 0x65: case 0x66: {
                        Field x = d.field(d.u2(n));
                        v[hi] = starting != null && x.type.equals(starting.type) ? had(x) : fixed(x);
                        break;
                    }
                    case 0x67: case 0x68: case 0x69: case 0x6a: case 0x6b: case 0x6c: case 0x6d: {
                        Field x = d.field(d.u2(n));
                        if (starting != null && x.type.equals(starting.type)) {
                            starting.values.put(x.name, v[hi]);
                            set.add(x.name);
                        }
                        break;
                    }
                    case 0x6e: case 0x6f: case 0x70: case 0x71: case 0x72: case 0x74: case 0x75: case 0x76: case 0x77: case 0x78: {
                        Method c = d.method(d.u2(n));
                        boolean fix = op == 0x71 || op == 0x77;
                        List<Object> raw = new ArrayList<>();
                        for (int k = 0, count = op < 0x74 ? b : hi; k < count; k++) raw.add(v[op >= 0x74 ? d.u2(n + 2) + k : k == 4 ? a : d.u2(n + 2) >> 4 * k & 15]);
                        List<Object> with = new ArrayList<>();
                        int k = fix ? 0 : 1;
                        for (String t : c.params) {
                            with.add(raw.get(k));
                            k += wide(t) ? 2 : 1;
                        }
                        result = call(c, fix ? null : raw.get(0), with, op == 0x6e || op == 0x72 || op == 0x74 || op == 0x78, depth);
                        break;
                    }
                    case 0xfa: case 0xfb: case 0xfc: case 0xfd: result = new Unknown("call"); break;
                    case 0xfe: case 0xff: v[hi] = new Unknown("handle"); break;
                    default:
                        if (op >= 0x44 && op <= 0x51) {
                            Object array = v[d.b[n] & 255], no = v[d.b[n + 1] & 255];
                            boolean in = array instanceof Object[] && no instanceof Integer;
                            if (in && ((Integer) no < 0 || (Integer) no >= ((Object[]) array).length)) throw new Ended(null);
                            if (op <= 0x4a) v[hi] = in ? ((Object[]) array)[(Integer) no] : new Unknown("item");
                            else if (in) ((Object[]) array)[(Integer) no] = v[hi];
                            else if (array instanceof Object[]) Arrays.fill((Object[]) array, new Unknown("item"));
                        } else if (op >= 0x52 && op <= 0x5f) {
                            Field x = d.field(d.u2(n));
                            if (none(v[b])) throw new Ended(null);
                            Map<String, Object> has = v[b] instanceof Thing ? ((Thing) v[b]).has : null;
                            if (op >= 0x59) {
                                if (has != null) has.put(x.name, v[a]);
                            } else {
                                Object y = has == null ? null : has.get(x.name);
                                if (y == null) {
                                    y = new Unknown(x.name);
                                    if (has != null) has.put(x.name, y);
                                }
                                v[a] = y;
                            }
                        } else sum(op, hi, a, b, v, d, n);
                }
                pc = to;
            }
        }

        private Object had(Field x) {
            Object y = starting.values.get(x.name);
            return y != null ? y : zero(x.kind);
        }

        boolean none(Object o) { return o instanceof Integer && (Integer) o == 0; }

        /** if-eq, -ne, -lt, -ge, -gt, -le. */
        boolean is(int how, Object x, Object y) {
            if (how > 1 && !(x instanceof Integer && y instanceof Integer)) return either();
            if (how <= 1 && !(x instanceof Integer && y instanceof Integer)) {
                if (x == y) return how == 0;
                boolean known = !(x instanceof Unknown) && !(y instanceof Unknown);
                if (!known) return either();
                return how == 1; // an object and null, or two objects
            }
            int p = (Integer) x, q = (Integer) y;
            return how == 0 ? p == q : how == 1 ? p != q : how == 2 ? p < q : how == 3 ? p >= q : how == 4 ? p > q : p <= q;
        }

        /** Arithmetic. */
        void sum(int op, int hi, int a, int b, Object[] v, Dex d, int n) {
            int into = op >= 0x7b && op <= 0x8f || op >= 0xb0 && op <= 0xd7 ? a : hi;
            try {
                if (op >= 0x2d && op <= 0x31) {
                    Object x = v[d.b[n] & 255], y = v[d.b[n + 1] & 255];
                    int less = op == 0x2d || op == 0x2f ? -1 : 1; // what "not a number" gives
                    if (op == 0x31) v[hi] = Long.compare(l(x), l(y));
                    else {
                        double p = op <= 0x2e ? f(x) : d(x), q = op <= 0x2e ? f(y) : d(y);
                        v[hi] = p < q ? -1 : p == q ? (Integer) 0 : p > q ? 1 : less;
                    }
                } else if (op >= 0x7b && op <= 0x8f) v[a] = turn(op, v[b]);
                else if (op >= 0x90 && op <= 0xaf) v[hi] = two(op - 0x90, v[d.b[n] & 255], v[d.b[n + 1] & 255]);
                else if (op >= 0xb0 && op <= 0xcf) v[a] = two(op - 0xb0, v[a], v[b]);
                else if (op >= 0xd0 && op <= 0xd7) v[a] = whole(op - 0xd0, i(v[b]), (short) d.u2(n));
                else if (op >= 0xd8 && op <= 0xe2) v[hi] = whole(op - 0xd8, i(v[d.b[n] & 255]), d.b[n + 1]);
                else throw new Ended("instruction " + op);
            } catch (NotKnown e) {
                v[into] = new Unknown("worked out from an unknown");
            } catch (ArithmeticException e) {
                throw new Ended(null);
            }
        }

        private Object turn(int op, Object x) {
            switch (op) {
                case 0x7b: return -i(x);
                case 0x7c: return ~i(x);
                case 0x7d: return -l(x);
                case 0x7e: return ~l(x);
                case 0x7f: return -f(x);
                case 0x80: return -d(x);
                case 0x81: return (long) i(x);
                case 0x82: return (float) i(x);
                case 0x83: return (double) i(x);
                case 0x84: return (int) l(x);
                case 0x85: return (float) l(x);
                case 0x86: return (double) l(x);
                case 0x87: return (int) f(x);
                case 0x88: return (long) f(x);
                case 0x89: return (double) f(x);
                case 0x8a: return (int) d(x);
                case 0x8b: return (long) d(x);
                case 0x8c: return (float) d(x);
                case 0x8d: return (int) (byte) i(x);
                case 0x8e: return (int) (char) i(x);
                default: return (int) (short) i(x);
            }
        }

        /** add, rsub, mul, div, rem, and, or, xor, shl, shr, ushr with a number in the instruction. */
        private Object whole(int op, int x, int y) {
            return op == 1 ? (Object) (y - x) : number(op, x, y);
        }

        /** The same for two whole numbers (1: sub). */
        private int number(int op, int x, int y) {
            switch (op) {
                case 0: return x + y;
                case 1: return x - y;
                case 2: return x * y;
                case 3: return x / y;
                case 4: return x % y;
                case 5: return x & y;
                case 6: return x | y;
                case 7: return x ^ y;
                case 8: return x << y;
                case 9: return x >> y;
                default: return x >>> y;
            }
        }

        private Object two(int op, Object x, Object y) {
            if (op <= 10) return number(op, i(x), i(y));
            if (op <= 21) {
                long p = l(x);
                if (op >= 19) {
                    int s = i(y);
                    return op == 19 ? p << s : op == 20 ? p >> s : p >>> s;
                }
                long q = l(y);
                switch (op) {
                    case 11: return p + q;
                    case 12: return p - q;
                    case 13: return p * q;
                    case 14: return p / q;
                    case 15: return p % q;
                    case 16: return p & q;
                    case 17: return p | q;
                    default: return p ^ q;
                }
            }
            if (op <= 26) {
                float p = f(x), q = f(y);
                return op == 22 ? p + q : op == 23 ? p - q : op == 24 ? p * q : op == 25 ? p / q : p % q;
            }
            double p = d(x), q = d(y);
            return op == 27 ? p + q : op == 28 ? p - q : op == 29 ? p * q : op == 30 ? p / q : p % q;
        }

        // -------------------------------------------------------------- calls

        private Object call(Method c, Object self, List<Object> with, boolean virtual, int depth) {
            if (self instanceof Integer && (Integer) self == 0) throw new Ended(null); // called on null
            if (c.type.equals("Landroid/os/Parcel;")) return parcel(c, self, with);
            // Android's own (number, message, answer, flags), or a helper of the app's that is given the binder too.
            int no = c.params.indexOf("I");
            if (c.name.equals("transact") && no >= 0 && no + 1 < with.size() && c.params.get(no + 1).equals("Landroid/os/Parcel;")) {
                send(with.get(no), with.get(no + 1));
                return new Unknown("transact");
            }
            String on = virtual && self instanceof Thing ? ((Thing) self).type : c.type;
            Method own = find(on, c.key());
            if (own == null && !on.equals(c.type)) own = find(c.type, c.key());
            if (own == null && c.type.endsWith("/IMyService;")) own = find(c.type.substring(0, c.type.length() - 1) + "$Stub$Proxy;", c.key());
            if (own != null && own.code != 0) {
                boolean given = false;
                for (Object x : with) if (x instanceof Parcel) given = true;
                boolean words = own.returns.equals("V") || own.returns.equals("Ljava/lang/String;") || own.returns.equals("Landroid/os/IBinder;");
                // Logging and the like has nothing to do with it.
                if (!words || given || own.name.equals("<init>") || own.dex.i4(own.code + 12) <= 16 || sends(own, 0)) return go(own, self, with, depth + 1);
                return own.returns.equals("V") ? 0 : new Unknown(c.name);
            }
            return system(c, self, with, depth);
        }

        private Object parcel(Method c, Object self, List<Object> with) {
            if (c.name.equals("obtain")) return new Parcel();
            if (!(self instanceof Parcel)) return c.returns.equals("V") ? (Object) 0 : new Unknown(c.name);
            Parcel p = (Parcel) self;
            Object x = with.isEmpty() ? null : with.get(0);
            if (c.name.equals("writeInterfaceToken")) p.token = x instanceof String ? (String) x : String.valueOf(x);
            else if (c.name.startsWith("write")) {
                boolean known = c.name.equals("writeInt") ? x instanceof Integer : c.name.equals("writeString") && x instanceof String;
                p.parts.add(known ? x : c.name + " " + x);
                if (!known && p.why == null) p.why = c.name + " of " + x;
            }
            return c.returns.equals("V") ? (Object) 0 : new Unknown(c.name);
        }

        private void send(Object code, Object what) {
            if (!(what instanceof Parcel)) return;
            Parcel p = (Parcel) what;
            Message m = new Message();
            m.token = p.token;
            m.parts = new ArrayList<>(p.parts);
            m.why = p.why;
            if (code instanceof Integer) m.code = (Integer) code;
            else if (m.why == null) m.why = "its number: " + code;
            sent.put(m.toString(), m);
        }

        /** Android's and Java's own: the few that matter for numbers. */
        private Object system(Method c, Object self, List<Object> with, int depth) {
            String t = c.type, k = c.name;
            try {
                if (t.equals("Ljava/lang/Math;")) {
                    Object x = with.get(0), y = with.size() > 1 ? with.get(1) : null;
                    String p = c.params.get(0);
                    if (k.equals("round")) return p.equals("F") ? (Object) Math.round(f(x)) : (Object) Math.round(d(x));
                    if (k.equals("ceil")) return Math.ceil(d(x));
                    if (k.equals("floor")) return Math.floor(d(x));
                    if (k.equals("abs")) return p.equals("I") ? (Object) Math.abs(i(x)) : p.equals("F") ? (Object) Math.abs(f(x)) : p.equals("D") ? (Object) Math.abs(d(x)) : (Object) Math.abs(l(x));
                    if (k.equals("max") || k.equals("min")) {
                        boolean max = k.equals("max");
                        if (p.equals("I")) return max ? Math.max(i(x), i(y)) : Math.min(i(x), i(y));
                        if (p.equals("F")) return max ? Math.max(f(x), f(y)) : Math.min(f(x), f(y));
                        if (p.equals("J")) return max ? Math.max(l(x), l(y)) : Math.min(l(x), l(y));
                        if (p.equals("D")) return max ? Math.max(d(x), d(y)) : Math.min(d(x), d(y));
                    }
                } else if (t.matches("Ljava/lang/(Integer|Boolean|Long|Float|Double|Short|Byte|Number);")) {
                    if (k.equals("valueOf") && with.size() == 1 && !c.params.get(0).startsWith("L")) return box(c, with.get(0));
                    if (k.endsWith("Value") && self instanceof Thing) {
                        Object x = ((Thing) self).has.get("value");
                        if (x == null) throw new NotKnown();
                        double y = x instanceof Integer ? (Integer) x : x instanceof Long ? (Long) x : x instanceof Float ? (Float) x : (Double) x;
                        return k.equals("intValue") || k.equals("booleanValue") ? (Object) (int) y : k.equals("floatValue") ? (Object) (float) y : k.equals("doubleValue") ? (Object) y : k.equals("longValue") ? (Object) (long) y : new Unknown(k);
                    }
                } else if (self instanceof String && with.size() == 1 && with.get(0) instanceof String) {
                    String x = (String) self, y = (String) with.get(0);
                    if (k.equals("equals")) return x.equals(y) ? 1 : 0;
                    if (k.equals("equalsIgnoreCase")) return x.equalsIgnoreCase(y) ? 1 : 0;
                    if (k.equals("contains")) return x.contains(y) ? 1 : 0;
                    if (k.equals("startsWith")) return x.startsWith(y) ? 1 : 0;
                    if (k.equals("endsWith")) return x.endsWith(y) ? 1 : 0;
                }
            } catch (NotKnown e) {
                return new Unknown(k);
            }
            // Something handed over to be run (another thread, a handler): it is.
            for (Object x : with) {
                if (!(x instanceof Thing) || x instanceof Parcel) continue;
                Method run = find(((Thing) x).type, "run[]V");
                if (run != null && run.code != 0 && sends(run, 0)) go(run, x, new ArrayList<>(), depth + 1);
            }
            return c.returns.equals("V") ? (Object) 0 : new Unknown(k);
        }

        private Object box(Method c, Object x) {
            if (x instanceof Unknown) return x;
            Thing out = new Thing(c.type);
            String p = c.params.get(0);
            out.has.put("value", p.equals("F") ? (Object) f(x) : p.equals("D") ? (Object) d(x) : x);
            return out;
        }
    }

    private static final class NotKnown extends RuntimeException { }

    private static boolean wide(String type) { return type.equals("J") || type.equals("D"); }

    // ------------------------------------------------------------------ writing it down

    /** A method's instructions, to look into problems: where, the instruction in hex, and what it's about. */
    static void write(Method m, StringBuilder out, int most) {
        out.append(m).append('\n');
        if (m.code == 0) return;
        Dex d = m.dex;
        int size = d.i4(m.code + 12), at = m.code + 16;
        out.append("  registers ").append(d.u2(m.code)).append(", of them arguments ").append(d.u2(m.code + 2)).append('\n');
        for (int pc = 0, lines = 0; pc < size; lines++) {
            if (lines >= most) {
                out.append("  …\n");
                return;
            }
            int w = d.u2(at + pc * 2), op = w & 0xff, n = at + pc * 2 + 2, long_ = WIDTH[op];
            if (op == 0 && w != 0) { // a table
                int count = d.u2(n);
                long_ = w == 0x100 ? 4 + 2 * count : w == 0x200 ? 2 + 4 * count : 4 + (count * d.i4(n + 2) + 1) / 2;
            }
            out.append("  ").append(pc).append(':');
            for (int k = 0; k < long_ && k < 200; k++) out.append(' ').append(String.format("%04x", d.u2(at + (pc + k) * 2)));
            if (op == 0x1a) out.append("  \"").append(d.string(d.u2(n))).append('"');
            else if (op == 0x1b) out.append("  \"").append(d.string(d.i4(n))).append('"');
            else if (op == 0x1c || op == 0x1f || op == 0x22) out.append("  ").append(d.type(d.u2(n)));
            else if (op == 0x20 || op == 0x23 || op == 0x24 || op == 0x25) out.append("  ").append(d.type(d.u2(n)));
            else if (op >= 0x52 && op <= 0x6d) out.append("  ").append(d.field(d.u2(n)));
            else if (op >= 0x6e && op <= 0x72 || op >= 0x74 && op <= 0x78) out.append("  ").append(d.method(d.u2(n)));
            out.append('\n');
            pc += long_;
        }
    }

    /** How long each instruction is, in units of two bytes. */
    static final int[] WIDTH = new int[256];
    static {
        Arrays.fill(WIDTH, 1);
        int[][] two = {{0x02}, {0x05}, {0x08}, {0x13}, {0x15}, {0x16}, {0x19}, {0x1a}, {0x1c}, {0x1f}, {0x20}, {0x22}, {0x23}, {0x29},
                {0x2d, 0x3d}, {0x44, 0x6d}, {0x90, 0xaf}, {0xd0, 0xe2}, {0xfe, 0xff}};
        for (int[] t : two) for (int i = t[0]; i <= t[t.length - 1]; i++) WIDTH[i] = 2;
        int[][] three = {{0x03}, {0x06}, {0x09}, {0x14}, {0x17}, {0x1b}, {0x24, 0x26}, {0x2a, 0x2c}, {0x6e, 0x72}, {0x74, 0x78}, {0xfc, 0xfd}};
        for (int[] t : three) for (int i = t[0]; i <= t[t.length - 1]; i++) WIDTH[i] = 3;
        WIDTH[0xfa] = WIDTH[0xfb] = 4;
        WIDTH[0x18] = 5;
    }
}
