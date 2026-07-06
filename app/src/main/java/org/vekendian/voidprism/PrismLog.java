package org.vekendian.voidprism;

import java.io.FileWriter;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Simple file logger for Prism operations.
 */
public class PrismLog {
    private final String logPath;
    private final SimpleDateFormat timeFmt =
        new SimpleDateFormat("HH:mm:ss", Locale.US);

    public PrismLog(String logPath) {
        this.logPath = logPath;
    }

    public void log(String msg) {
        if (logPath == null) return;
        String timestamp = timeFmt.format(new Date());
        String line = "[" + timestamp + "] " + msg;
        try {
            PrintWriter pw = new PrintWriter(new FileWriter(logPath, true));
            pw.println(line);
            pw.close();
        } catch (Exception e) {
            // can't log about logging failures
        }
    }

    public void log(String tag, String msg) {
        log(tag + ": " + msg);
    }

    public void error(String tag, String msg, Throwable t) {
        StringWriter sw = new StringWriter();
        PrintWriter pw = new PrintWriter(sw);
        t.printStackTrace(pw);
        log(tag + ": " + msg + "\n" + sw.toString());
    }
}
