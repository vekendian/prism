package org.vekendian.voidprism;

import android.util.Log;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.List;

/**
 * Executes shell commands via su for ROOT mode.
 */
public class RootShell {

    private static final String TAG = "RootShell";

    /**
     * Checks if root access is available.
     * @return true if su is available and granted
     */
    public static boolean hasRoot() {
        try {
            Process process = Runtime.getRuntime().exec("su");
            process.getOutputStream().write("id\n".getBytes());
            process.getOutputStream().write("exit\n".getBytes());
            process.getOutputStream().flush();
            int exitCode = process.waitFor();
            return exitCode == 0;
        } catch (Exception e) {
            Log.e(TAG, "Root check failed: " + e.getMessage());
            return false;
        }
    }

    /**
     * Executes a single command as root.
     * @param command the shell command to execute
     * @return CommandResult with output and exit code
     */
    public static CommandResult execute(String command) {
        List<String> stdout = new ArrayList<String>();
        List<String> stderr = new ArrayList<String>();
        try {
            Process process = Runtime.getRuntime().exec("su");
            process.getOutputStream().write((command + "\n").getBytes());
            process.getOutputStream().write("exit\n".getBytes());
            process.getOutputStream().flush();

            BufferedReader outReader = new BufferedReader(
                new InputStreamReader(process.getInputStream()));
            BufferedReader errReader = new BufferedReader(
                new InputStreamReader(process.getErrorStream()));

            String line;
            while ((line = outReader.readLine()) != null) {
                stdout.add(line);
            }
            while ((line = errReader.readLine()) != null) {
                stderr.add(line);
            }

            int exitCode = process.waitFor();

            String out = joinLines(stdout);
            String err = joinLines(stderr);

            if (exitCode != 0) {
                Log.w(TAG, "Command exited " + exitCode + ": " + command
                    + (err.length() > 0 ? " stderr: " + err : ""));
            }

            return new CommandResult(exitCode, out, err);

        } catch (Exception e) {
            Log.e(TAG, "execute failed: " + e.getMessage());
            return new CommandResult(-1, "", e.getMessage());
        }
    }

    /**
     * Executes multiple commands as root in a single su session.
     */
    public static CommandResult executeBatch(String[] commands) {
        List<String> stdout = new ArrayList<String>();
        List<String> stderr = new ArrayList<String>();
        try {
            Process process = Runtime.getRuntime().exec("su");
            StringBuilder sb = new StringBuilder();
            for (String cmd : commands) {
                sb.append(cmd).append("\n");
            }
            sb.append("exit\n");
            process.getOutputStream().write(sb.toString().getBytes());
            process.getOutputStream().flush();

            BufferedReader outReader = new BufferedReader(
                new InputStreamReader(process.getInputStream()));
            BufferedReader errReader = new BufferedReader(
                new InputStreamReader(process.getErrorStream()));

            String line;
            while ((line = outReader.readLine()) != null) {
                stdout.add(line);
            }
            while ((line = errReader.readLine()) != null) {
                stderr.add(line);
            }

            int exitCode = process.waitFor();
            return new CommandResult(exitCode, joinLines(stdout), joinLines(stderr));

        } catch (Exception e) {
            Log.e(TAG, "executeBatch failed: " + e.getMessage());
            return new CommandResult(-1, "", e.getMessage());
        }
    }

    /**
     * Recursively copies a directory using root.
     */
    public static boolean copyDir(String src, String dest) {
        CommandResult r = execute("cp -R -f " + shellQuote(src) + "/. " + shellQuote(dest));
        return r.exitCode == 0;
    }

    /**
     * Recursively deletes a directory using root.
     */
    public static boolean deleteDir(String path) {
        CommandResult r = execute("rm -rf " + shellQuote(path));
        return r.exitCode == 0;
    }

    /**
     * Changes permissions recursively to 777 (make accessible to the app).
     */
    public static boolean chmodRecursive(String path, String mode) {
        CommandResult r = execute("chmod -R " + mode + " " + shellQuote(path));
        return r.exitCode == 0;
    }

    /**
     * Gets the UID:GID of a path.
     */
    public static String getOwnership(String path) {
        CommandResult r = execute("stat -c '%u:%g' " + shellQuote(path));
        if (r.exitCode == 0 && r.stdout.length() > 0) {
            return r.stdout.trim();
        }
        return null;
    }

    /**
     * Restores ownership of a directory.
     */
    public static boolean chownRecursive(String path, String uidGid) {
        CommandResult r = execute("chown -R " + uidGid + " " + shellQuote(path));
        return r.exitCode == 0;
    }

    private static String shellQuote(String s) {
        return "'" + s.replace("'", "'\\''") + "'";
    }

    private static String joinLines(List<String> lines) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < lines.size(); i++) {
            if (i > 0) sb.append("\n");
            sb.append(lines.get(i));
        }
        return sb.toString();
    }

    public static class CommandResult {
        public final int exitCode;
        public final String stdout;
        public final String stderr;

        public CommandResult(int exitCode, String stdout, String stderr) {
            this.exitCode = exitCode;
            this.stdout = stdout != null ? stdout : "";
            this.stderr = stderr != null ? stderr : "";
        }

        public boolean success() {
            return exitCode == 0;
        }
    }
}
