package com.sntoolbar;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The two apps the pen writes in: NOTE, and Supernote's Document app (PDFs and other documents). Both use the same pen service and
 * log their tools in nearly the same words, so what one of them says mustn't be taken for the other's. A log line gives its
 * process number; see fromDoc. The Document app counts only while docs is on (Settings > Show in PDFs); else it's left out.
 */
final class HostApps {
    static final String NOTE = "com.ratta.supernote.note", DOC = "com.supernote.document";

    /** Settings > Show in PDFs. */
    static volatile boolean docs = false;
    /** The one of the two that was in front last is the Document app. */
    static volatile boolean docLast = false;
    /** Its text tool (select text) is in use: the pen doesn't write there then. */
    static volatile boolean docText = false;

    /** To look into problems. */
    private static volatile int docLines = 0, docPicks = 0, docStrokes = 0;
    private static volatile String docTool = "none seen";

    private static final Pattern PID = Pattern.compile("^\\w/([^(]*)\\(\\s*(\\d+)\\)");
    private static final Pattern MODE = Pattern.compile("\\bchangeEditModel\\s+selectModel:\\s*(-?\\d+)");
    private static final Pattern TEXT = Pattern.compile("\\bonSelectTextClick\\s+b:\\s*(true|false)");
    private static int docPid = -1;

    private HostApps() {}

    /** The tools now chosen are for the Document app. */
    static boolean toDoc() {
        return docs && docLast;
    }

    /**
     * Whether the Document app wrote this line ("brief" format). The system hides which app a process number belongs to, so that's
     * learned from the lines only it writes: under its own names, or signed with its name for the pen service.
     */
    static synchronized boolean fromDoc(String line) {
        Matcher m = PID.matcher(line);
        if (!m.find()) return false;
        int pid = Integer.parseInt(m.group(2));
        String tag = m.group(1).trim();
        if (tag.equals("Document") || tag.equals("DocumentActivity") || line.contains(HostPen.DOC_APP)) {
            if (pid != docPid) { // it was started (again)
                docPid = pid;
                docText = false;
            }
        } else if (pid != docPid) return false;
        docLines++;
        return true;
    }

    /** A line of the Document app's own: true if its text tool was turned on or off. */
    static boolean textTool(String line) {
        Matcher m = MODE.matcher(line);
        boolean now;
        if (m.find()) {
            int mode = Integer.parseInt(m.group(1));
            if (mode < -1 || mode > 1) return false;
            now = mode >= 0;
        } else if ((m = TEXT.matcher(line)).find()) now = "true".equals(m.group(1));
        else return false;
        if (now == docText) return false;
        docText = now;
        return true;
    }

    static void docTool(String line, boolean picked) {
        docTool = line.replaceFirst("^.*?\\)\\] ?: ?", "") + (picked ? " (picked there)" : " (said again)");
        if (picked) docPicks++;
    }

    static void docStroke() {
        docStrokes++;
    }

    static String words() {
        return (docs ? "on" : "off") + ", in front last: " + (docLast ? "the Document app" : "NOTE") + (docText ? ", its text tool is on" : "")
                + "; its tool lines: " + docLines + ", picked in its tool bar: " + docPicks + ", last tool: " + docTool + ", strokes: " + docStrokes + "; " + HostPen.docWords();
    }
}
