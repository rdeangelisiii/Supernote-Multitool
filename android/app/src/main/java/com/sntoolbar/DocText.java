package com.sntoolbar;

import org.xml.sax.Attributes;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import org.xml.sax.helpers.DefaultHandler;

import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import javax.xml.parsers.SAXParserFactory;

/**
 * The words of a text file (.txt) or a Word file (.docx), at most max characters. From a Word file
 * only the text comes along: no pictures, fonts or page layout; a table's cells are set apart by tabs.
 */
final class DocText {

    private DocText() {}

    static String read(String path, int max) throws Exception {
        try (InputStream in = new FileInputStream(path)) {
            return path.toLowerCase(java.util.Locale.ROOT).endsWith(".docx") ? docx(in, max) : plain(in, max);
        }
    }

    private static String plain(InputStream in, int max) throws IOException {
        Reader r = new InputStreamReader(in, StandardCharsets.UTF_8);
        StringBuilder sb = new StringBuilder();
        char[] buf = new char[8192];
        int n;
        while (sb.length() < max && (n = r.read(buf)) > 0) sb.append(buf, 0, n);
        return sb.length() > max ? sb.substring(0, max) : sb.toString();
    }

    /** Ends the reading early, once there's enough text. */
    private static final class Enough extends SAXException {
        Enough() {
            super("enough");
        }
    }

    private static String docx(InputStream file, int max) throws Exception {
        ZipInputStream zip = new ZipInputStream(file);
        for (ZipEntry e; (e = zip.getNextEntry()) != null; ) {
            if (!"word/document.xml".equals(e.getName())) continue;
            Words words = new Words(max);
            try {
                SAXParserFactory.newInstance().newSAXParser().parse(new InputSource(zip), words);
            } catch (Enough done) {
                // as much as was asked for
            }
            return words.out.length() > max ? words.out.substring(0, max) : words.out.toString();
        }
        throw new IOException("it isn't a Word file this can read");
    }

    private static final class Words extends DefaultHandler {
        final StringBuilder out = new StringBuilder();
        final int max;
        boolean inText = false;
        int cell = 0, fallback = 0;

        Words(int max) {
            this.max = max;
        }

        private static String name(String local, String q) {
            String s = q == null || q.isEmpty() ? local : q;
            return s.substring(s.indexOf(':') + 1);
        }

        @Override
        public void startElement(String uri, String local, String q, Attributes a) {
            switch (name(local, q)) {
                case "Fallback": fallback++; break; // the same words a second time, for old programs
                case "t": inText = fallback == 0; break;
                case "tab": if (fallback == 0 && inRun > 0) out.append('\t'); break;
                case "br": case "cr": if (fallback == 0) out.append('\n'); break;
                case "r": inRun++; break;
                case "tc": cell++; break;
                default: break;
            }
        }

        int inRun = 0; // a tab outside a run is only a setting (where the tab stops are)

        @Override
        public void endElement(String uri, String local, String q) throws SAXException {
            switch (name(local, q)) {
                case "Fallback": fallback--; break;
                case "t": inText = false; break;
                case "r": inRun--; break;
                case "p": if (fallback == 0) out.append(cell > 0 ? ' ' : '\n'); break;
                case "tc": cell--; out.append('\t'); break;
                case "tr": if (cell == 0) out.append('\n'); break;
                default: break;
            }
            if (out.length() > max) throw new Enough();
        }

        @Override
        public void characters(char[] ch, int start, int length) {
            if (inText) out.append(ch, start, length);
        }

        @Override
        public InputSource resolveEntity(String publicId, String systemId) {
            return new InputSource(new StringReader("")); // never opens another file
        }
    }
}
