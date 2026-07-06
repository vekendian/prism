package org.vekendian.voidprism;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.text.InputType;
import android.util.Log;
import android.view.View;
import android.view.View.OnClickListener;
import android.widget.Button;
import android.widget.EditText;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Virtual Space mode setup.
 *
 * Uses the VirtualBackup technique (github.com/Enyby/VirtualBackup):
 *
 *   filesDir = getFilesDir().getAbsolutePath()
 *   ownPkg   = getPackageName()
 *   root     = filesDir.substring(0, filesDir.indexOf(ownPkg))
 *
 * In a virtual space, all guest apps share a sandboxed filesystem.
 * By stripping our own package name from getFilesDir(), we get the
 * parent directory that contains ALL guest apps' data directories.
 *
 * Two methods are used to find HCR2:
 *
 *   Method A (replace — most reliable, matches VirtualBackup exactly):
 *     hcr2FilesDir = filesDir.replace(ownPkg, "com.fingersoft.hcr2")
 *     contentCache = hcr2FilesDir + "/content_cache/"
 *
 *   Method B (root listing — fallback):
 *     List directories in root, find one named "com.fingersoft.hcr2"
 *     contentCache = root + "/com.fingersoft.hcr2/files/content_cache/"
 *
 * A manual path entry dialog is offered as a last resort.
 */
public class VirtualSpaceActivity extends Activity implements OnClickListener {

    private static final String TAG = "VirtualSpaceActivity";
    private static final String HCR2_PKG = "com.fingersoft.hcr2";
    private static final int MAX_SCAN_DEPTH = 8;

    private TextView statusText;
    private Button scanButton;
    private Button continueButton;
    private TextView closeButton;
    private String discoveredContentPath = null;

    // uid -> content_cache path, populated when the VM host mirrors the
    // real Android layout (/data/user/<uid>/<pkg>) and has more than one
    // user slot (e.g. clone/dual-app features inside the same VM host).
    private Map<String, String> discoveredByUid = null;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_virtualspace);

        statusText = (TextView) findViewById(R.id.vs_status);
        scanButton = (Button) findViewById(R.id.vs_btn_scan);
        continueButton = (Button) findViewById(R.id.vs_btn_continue);
        closeButton = (TextView) findViewById(R.id.vs_btn_close);
        scanButton.setOnClickListener(this);
        continueButton.setOnClickListener(this);
        closeButton.setOnClickListener(this);
        continueButton.setEnabled(false);

        // Auto-scan on create
        scanForApps();
    }

    @Override
    public void onClick(View v) {
        int id = v.getId();
        if (id == R.id.vs_btn_close) {
            finish();
        } else if (id == R.id.vs_btn_scan) {
            scanForApps();
        } else if (id == R.id.vs_btn_continue) {
            if (discoveredByUid != null && discoveredByUid.size() > 1) {
                // Multiple user slots found HCR2 (clone/dual-app case) — let
                // the user pick which one to mod.
                showUserPickerDialog();
            } else if (discoveredContentPath != null) {
                launchModLoader(discoveredContentPath);
            } else {
                // Auto-detection failed — show manual path entry dialog
                showManualPathDialog();
            }
        }
    }

    /**
     * Scans the virtual space's data directory for HCR2.
     *
     * Uses the VirtualBackup replace method first (most reliable),
     * then falls back to root directory listing.
     */
    private void scanForApps() {
        discoveredContentPath = null;
        discoveredByUid = null;
        continueButton.setEnabled(false);
        continueButton.setText("Continue");

        String filesDir = getFilesDir().getAbsolutePath();
        String ownPkg = getPackageName();

        Log.i(TAG, "filesDir=" + filesDir + " ownPkg=" + ownPkg);

        StringBuilder sb = new StringBuilder();

        // ── Method A: replace (VirtualBackup style) ──────────────────
        // Directly construct HCR2's files dir by swapping our package
        // name for HCR2's in our own filesDir path.
        String hcr2FilesDir = filesDir.replace(ownPkg, HCR2_PKG);
        Log.i(TAG, "Method A — hcr2FilesDir=" + hcr2FilesDir);

        String contentPathA = hcr2FilesDir + "/content_cache/";
        File contentDirA = new File(contentPathA);

        if (contentDirA.exists() && contentDirA.isDirectory()) {
            Log.i(TAG, "Method A — content_cache found at " + contentPathA);
            discoveredContentPath = contentPathA;
            sb.append("✓ HCR2 content_cache found\n");
            sb.append("  ").append(contentPathA).append("\n\n");

            // Verify packages dir exists
            File packagesDir = new File(contentPathA + "packages/");
            if (packagesDir.exists() && packagesDir.isDirectory()) {
                sb.append("  packages/ ready\n");
            } else {
                sb.append("  packages/ missing — launch HCR2 once first\n");
            }

            // Still list other apps for display
            listAppsFromRoot(filesDir, ownPkg, sb);

            statusText.setText(sb.toString());
            continueButton.setEnabled(true);
            return;
        }

        sb.append("Method A: content_cache not at ");
        sb.append(contentPathA).append("\n\n");

        // ── Method B: /data/user/<uid>/ aware scan ────────────────────
        // Some VM hosts (parallel-space / app-cloner style, e.g. rootfs
        // containers) mirror the *real* Android layout inside their own
        // sandbox, nesting guest apps under a full
        //   /data/data/<vmPkg>/rootfs/data/user/<uid>/<guestPkg>
        // path instead of a flat one. They may also expose MULTIPLE user
        // slots (0, 1, 2...) if the host supports app cloning, so HCR2
        // could live in a different slot than we do. Root mode already
        // finds packages regardless of which /data/user/<n>/ they're in;
        // this mirrors that behavior for VM mode.
        String vmPkg = findVmHostPkg(filesDir, sb);
        Map<String, String> byUid = new LinkedHashMap<String, String>();

        if (vmPkg != null) {
            String vmDataRoot = "/data/data/" + vmPkg;

            if (RootShell.hasRoot()) {
                sb.append("Root available — scanning ").append(vmDataRoot).append("\n\n");
                byUid = findHcr2ViaRoot(vmDataRoot, sb);
            }

            if (byUid.isEmpty()) {
                // No root (or nothing found with it) — walk /data/user/<uid>/
                // manually. Try the rootfs-nested layout first (built
                // directly from the discovered VM host package, so it
                // works even when our own getFilesDir()/getPackageName()
                // are being spoofed by the VM's Context hooks), then fall
                // back to deriving it from our own filesDir in case the
                // host uses a flat (non-rootfs) layout instead.
                String usersRoot = vmDataRoot + "/rootfs/data/user/";
                byUid = scanUsersRootJava(usersRoot, sb);

                if (byUid.isEmpty()) {
                    String altUsersRoot = findUsersRoot(filesDir);
                    if (altUsersRoot != null && !altUsersRoot.equals(usersRoot)) {
                        byUid = scanUsersRootJava(altUsersRoot, sb);
                    }
                }
            }
        }

        if (!byUid.isEmpty()) {
            resolveMultiUserResult(byUid, sb);
            return;
        }

        sb.append("Trying flat root directory listing...\n\n");

        boolean found = listAppsFromRoot(filesDir, ownPkg, sb);

        if (found) {
            statusText.setText(sb.toString());
            continueButton.setEnabled(true);
            return;
        }

        // ── Method C: try common virtual space paths ─────────────────
        sb.append("\nTrying common virtual space paths...\n\n");
        boolean foundCommon = tryCommonPaths(sb);

        if (foundCommon) {
            statusText.setText(sb.toString());
            continueButton.setEnabled(true);
            return;
        }

        // ── Fallback: manual path entry ──────────────────────────────
        sb.append("\nCould not auto-detect HCR2.\n");
        sb.append("Tap Continue to enter the path manually.\n");
        statusText.setText(sb.toString());

        // Enable continue with manual entry
        discoveredContentPath = null;
        continueButton.setEnabled(true);
        continueButton.setText("Enter Path Manually");
    }

    /**
     * Extracts the outermost package segment from a data-dir-style path,
     * e.g.
     *   /data/data/com.waxmoon.ma.gp/rootfs/data/user/0/bin.mt.plus
     *     -> com.waxmoon.ma.gp
     *   /data/user/0/com.fingersoft.hcr2
     *     -> com.fingersoft.hcr2
     *
     * When our own filesDir is nested inside a VM host's sandbox, this
     * segment is the HOST app's package (the container we need to search
     * inside), not our own. When we're not virtualized at all, it's just
     * our own package, which is harmless to search (find will simply not
     * match anything useful and the caller falls through to other methods).
     */
    private String extractFirstPkgSegment(String path) {
        Matcher m1 = Pattern.compile("^/data/data/([^/]+)").matcher(path);
        if (m1.find()) return m1.group(1);
        Matcher m2 = Pattern.compile("^/data/user/\\d+/([^/]+)").matcher(path);
        if (m2.find()) return m2.group(1);
        return null;
    }

    /**
     * Finds the VM host package name.
     *
     * The previous approach (extractFirstPkgSegment on our own
     * getFilesDir()) is fooled whenever the VM hooks Context so our own
     * app "sees" a normal-looking /data/(data|user)/.../<ownPkg> path —
     * in that case the regex just extracts our OWN package, so we end up
     * reporting ourselves as the VM host and scanning our own (empty,
     * harmless) data dir instead of the real container.
     *
     * ApplicationInfo.dataDir from PackageManager is a better signal:
     * many VM hosts don't bother spoofing it the same way they spoof
     * Context, so it can leak the true physical path, e.g.
     *   /data/data/com.waxmoon.ma.gp/rootfs/data/user/0/bin.mt.plus
     * which unambiguously identifies "com.waxmoon.ma.gp" as the host —
     * the "rootfs" segment is the tell, and it can't be confused with a
     * normal, non-virtualized dataDir.
     *
     * We check our own package first (cheap), then fall back to
     * scanning every installed app's ApplicationInfo (still cheap; this
     * is a local PackageManager query, not a filesystem walk) in case
     * only OTHER guests' info leaks the real path.
     */
    private String findVmHostPkg(String filesDir, StringBuilder sb) {
        String ownPkg = getPackageName();

        String ownDataDir = getRealDataDir(ownPkg);
        Log.i(TAG, "PackageManager dataDir (self) = " + ownDataDir);
        String vmPkg = extractVmHostFromRootfsPath(ownDataDir);
        if (vmPkg != null) {
            sb.append("VM host package (via own dataDir): ").append(vmPkg).append("\n\n");
            return vmPkg;
        }

        try {
            List<ApplicationInfo> apps = getPackageManager().getInstalledApplications(0);
            for (int i = 0; i < apps.size(); i++) {
                ApplicationInfo ai = apps.get(i);
                if (ai.dataDir == null || ownPkg.equals(ai.packageName)) continue;
                vmPkg = extractVmHostFromRootfsPath(ai.dataDir);
                if (vmPkg != null) {
                    Log.i(TAG, "VM host leaked via " + ai.packageName + " dataDir=" + ai.dataDir);
                    sb.append("VM host package (via ").append(ai.packageName)
                      .append(" dataDir): ").append(vmPkg).append("\n\n");
                    return vmPkg;
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "getInstalledApplications failed: " + e);
        }

        // Neither PackageManager signal leaked a rootfs host. Fall back to
        // the old filesDir-segment guess, but only trust it when it's NOT
        // just our own package — that case is the "not actually virtualized"
        // scenario, and reporting ourselves as the "VM host" is misleading
        // (and pointless, since scanning our own data dir won't find HCR2).
        String guess = extractFirstPkgSegment(filesDir);
        if (guess != null && !guess.equals(ownPkg)) {
            sb.append("VM host package (via filesDir guess): ").append(guess).append("\n\n");
            return guess;
        }

        return null;
    }

    /** Looks up ApplicationInfo.dataDir for a package via PackageManager. */
    private String getRealDataDir(String pkg) {
        try {
            ApplicationInfo ai = getPackageManager().getApplicationInfo(pkg, 0);
            return ai.dataDir;
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * Extracts the VM host package from a dataDir that follows the
     * parallel-space "rootfs" nesting convention, e.g.
     *   /data/data/com.waxmoon.ma.gp/rootfs/data/user/0/bin.mt.plus
     *     -> com.waxmoon.ma.gp
     * Returns null for a normal, non-virtualized dataDir (no "rootfs"
     * segment), so it never mistakes a real device path for a VM host.
     */
    private String extractVmHostFromRootfsPath(String dataDir) {
        if (dataDir == null) return null;
        Matcher m = Pattern.compile("^/data/data/([^/]+)/rootfs/").matcher(dataDir);
        if (m.find()) return m.group(1);
        return null;
    }

    /**
     * Finds the "/data/user/" root within a filesDir path, if present,
     * e.g. for
     *   /data/data/com.waxmoon.ma.gp/rootfs/data/user/0/org.vekendian.voidprism/files
     * returns
     *   /data/data/com.waxmoon.ma.gp/rootfs/data/user/
     * Returns null if the path doesn't follow the /data/user/<uid>/ convention.
     */
    private String findUsersRoot(String filesDir) {
        int idx = filesDir.indexOf("/data/user/");
        if (idx < 0) return null;
        return filesDir.substring(0, idx) + "/data/user/";
    }

    /**
     * Uses root (via RootShell) to search every uid under vmDataRoot for
     * HCR2, exactly like ROOT mode's package lookup but scoped to the VM
     * host's own data dir. Direct Java port of the find-based scan used
     * in void-imp: collect all matches, skip user_de, group by uid, and
     * keep the shortest (topmost) path per uid — deeper matches are
     * nested backups/caches, not the live install.
     */
    private Map<String, String> findHcr2ViaRoot(String vmDataRoot, StringBuilder sb) {
        Map<String, String> byUid = new LinkedHashMap<String, String>();

        RootShell.CommandResult result = RootShell.execute(
            "find " + vmDataRoot + " -maxdepth " + MAX_SCAN_DEPTH
            + " -name '" + HCR2_PKG + "' -type d 2>/dev/null");

        if (result.stdout != null && result.stdout.contains("Permission denied by user")) {
            sb.append("Root permission denied.\n\n");
            return byUid;
        }

        if (result.stdout == null || result.stdout.trim().length() == 0) {
            sb.append("No HCR2 match under ").append(vmDataRoot).append("\n\n");
            return byUid;
        }

        Map<String, String> byUidRaw = new HashMap<String, String>();
        String[] lines = result.stdout.split("\n");
        for (int i = 0; i < lines.length; i++) {
            String path = lines[i].trim();
            if (path.length() == 0) continue;
            if (path.indexOf(HCR2_PKG) < 0) continue;
            if (path.indexOf("/user/") < 0) continue;
            if (path.indexOf("/user_de/") >= 0) continue;

            String uid = extractUid(path);
            if (uid == null) uid = "?";

            String existing = byUidRaw.get(uid);
            if (existing == null || path.length() < existing.length()) {
                byUidRaw.put(uid, path);
            }
        }

        List<String> uids = new ArrayList<String>(byUidRaw.keySet());
        Collections.sort(uids, new Comparator<String>() {
            @Override
            public int compare(String a, String b) {
                return parseUidSafe(a) - parseUidSafe(b);
            }
        });

        for (int i = 0; i < uids.size(); i++) {
            String uid = uids.get(i);
            String base = byUidRaw.get(uid);
            String content = null;
            String[] candidates = { base + "/files/content_cache/", base + "/content_cache/" };
            for (int j = 0; j < candidates.length; j++) {
                RootShell.CommandResult check = RootShell.execute("test -d " + candidates[j] + " && echo EXISTS");
                if (check.stdout.contains("EXISTS")) {
                    content = candidates[j];
                    break;
                }
            }
            sb.append("  user ").append(uid).append(": ").append(base).append("\n");
            if (content != null) {
                sb.append("    content_cache ready\n");
                byUid.put(uid, content);
            } else {
                sb.append("    content_cache missing — launch HCR2 once in that slot\n");
                byUid.put(uid, base + "/files/content_cache/");
            }
        }
        sb.append("\n");
        return byUid;
    }

    /**
     * Non-root fallback for the same job: walks every numeric /data/user/<uid>/
     * slot under usersRoot using plain Java File listing. Only sees what our
     * own process UID can read — works when we share the VM host's UID with
     * the guest apps (the common case for sandboxed virtual spaces).
     */
    private Map<String, String> scanUsersRootJava(String usersRoot, StringBuilder sb) {
        Map<String, String> byUid = new LinkedHashMap<String, String>();
        File usersDir = new File(usersRoot);
        File[] userSlots = usersDir.listFiles();

        if (userSlots == null || userSlots.length == 0) {
            sb.append("No user slots found at:\n").append(usersRoot).append("\n\n");
            return byUid;
        }

        List<File> sortedSlots = new ArrayList<File>();
        for (int i = 0; i < userSlots.length; i++) {
            File f = userSlots[i];
            if (f.isDirectory() && isNumeric(f.getName())) {
                sortedSlots.add(f);
            }
        }
        Collections.sort(sortedSlots, new Comparator<File>() {
            @Override
            public int compare(File a, File b) {
                return Integer.parseInt(a.getName()) - Integer.parseInt(b.getName());
            }
        });

        sb.append("User slots found: ").append(sortedSlots.size()).append("\n\n");

        for (int i = 0; i < sortedSlots.size(); i++) {
            File slot = sortedSlots.get(i);
            String uid = slot.getName();
            sb.append("  user ").append(uid).append(": ").append(slot.getAbsolutePath()).append("\n");

            File direct = new File(slot, HCR2_PKG);
            File matched = direct.isDirectory() ? direct : findShortestMatch(slot, HCR2_PKG, MAX_SCAN_DEPTH);

            if (matched != null) {
                String base = matched.getAbsolutePath();
                String[] candidates = { base + "/files/content_cache/", base + "/content_cache/" };
                String content = null;
                for (int j = 0; j < candidates.length; j++) {
                    File cd = new File(candidates[j]);
                    if (cd.exists() && cd.isDirectory()) {
                        content = candidates[j];
                        break;
                    }
                }
                if (content != null) {
                    sb.append("    content_cache ready\n");
                    byUid.put(uid, content);
                } else {
                    sb.append("    HCR2 found but content_cache missing — launch HCR2 once\n");
                    byUid.put(uid, base + "/files/content_cache/");
                }
            } else {
                sb.append("    HCR2 not present\n");
            }
        }
        sb.append("\n");
        return byUid;
    }

    /**
     * Depth-limited breadth-first search for a directory named targetName
     * under root, skipping user_de branches. If multiple matches exist,
     * the shortest path (closest to root) wins, same tie-break as the
     * root-shell version.
     */
    private File findShortestMatch(File root, String targetName, int maxDepth) {
        File best = null;
        List<File> currentLevel = new ArrayList<File>();
        currentLevel.add(root);
        int depth = 0;

        while (!currentLevel.isEmpty() && depth < maxDepth) {
            List<File> nextLevel = new ArrayList<File>();
            for (int i = 0; i < currentLevel.size(); i++) {
                File dir = currentLevel.get(i);
                File[] children = dir.listFiles();
                if (children == null) continue;
                for (int j = 0; j < children.length; j++) {
                    File child = children[j];
                    if (!child.isDirectory()) continue;
                    if ("user_de".equals(child.getName())) continue;
                    if (targetName.equals(child.getName())) {
                        if (best == null || child.getAbsolutePath().length() < best.getAbsolutePath().length()) {
                            best = child;
                        }
                        continue;
                    }
                    nextLevel.add(child);
                }
            }
            currentLevel = nextLevel;
            depth++;
        }
        return best;
    }

    private String extractUid(String path) {
        Matcher m = Pattern.compile("/user/(\\d+)/").matcher(path);
        if (m.find()) return m.group(1);
        return null;
    }

    private int parseUidSafe(String uid) {
        try {
            return Integer.parseInt(uid);
        } catch (Exception e) {
            return 0;
        }
    }

    private boolean isNumeric(String s) {
        if (s == null || s.length() == 0) return false;
        for (int i = 0; i < s.length(); i++) {
            if (!Character.isDigit(s.charAt(i))) return false;
        }
        return true;
    }

    /**
     * Resolves a uid -> content_cache map into either a direct pick
     * (single slot) or a pending multi-choice state (Continue button
     * will prompt via showUserPickerDialog).
     */
    private void resolveMultiUserResult(Map<String, String> byUid, StringBuilder sb) {
        if (byUid.size() == 1) {
            discoveredContentPath = byUid.values().iterator().next();
            discoveredByUid = null;
        } else {
            discoveredByUid = byUid;
            discoveredContentPath = null;
            sb.append(byUid.size()).append(" user slots have HCR2 — pick one on Continue.\n");
        }
        statusText.setText(sb.toString());
        continueButton.setEnabled(true);
    }

    /**
     * Lets the user pick which user slot's HCR2 to mod when more than
     * one was found (clone/dual-app case).
     */
    private void showUserPickerDialog() {
        final List<String> uids = new ArrayList<String>(discoveredByUid.keySet());
        String[] labels = new String[uids.size()];
        for (int i = 0; i < uids.size(); i++) {
            labels[i] = "User " + uids.get(i) + " — " + discoveredByUid.get(uids.get(i));
        }

        AlertDialog.Builder builder = new AlertDialog.Builder(this, R.style.VPDialog);
        builder.setTitle("Multiple HCR2 installs found");
        builder.setItems(labels, new DialogInterface.OnClickListener() {
            @Override
            public void onClick(DialogInterface dialog, int which) {
                String uid = uids.get(which);
                launchModLoader(discoveredByUid.get(uid));
            }
        });
        builder.setNegativeButton("Cancel", null);
        builder.show();
    }

    /**
     * Lists apps from the virtual space root directory.
     * Returns true if HCR2 was found with content_cache.
     */
    private boolean listAppsFromRoot(String filesDir, String ownPkg, StringBuilder sb) {
        // Use lastIndexOf to handle paths where package name might appear
        // multiple times (e.g. nested virtual space paths).
        int pos = filesDir.lastIndexOf(ownPkg);
        if (pos <= 0) {
            sb.append("Could not determine root from:\n");
            sb.append(filesDir).append("\n\n");
            return false;
        }

        String root = filesDir.substring(0, pos);
        Log.i(TAG, "Root listing — root=" + root);

        File rootDir = new File(root);
        File[] dirs = rootDir.listFiles();

        if (dirs == null || dirs.length == 0) {
            sb.append("No apps found at:\n").append(root).append("\n\n");
            return false;
        }

        PackageManager pm = getPackageManager();
        boolean foundHcr2 = false;
        boolean hcr2ContentReady = false;
        int appCount = 0;

        sb.append("Virtual space root:\n").append(root).append("\n\n");

        for (File dir : dirs) {
            if (!dir.isDirectory()) continue;
            String pkg = dir.getName();

            // Resolve app label (like VirtualBackup does)
            String label = pkg;
            try {
                ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
                String loadedLabel = ai.loadLabel(pm).toString();
                if (loadedLabel != null && loadedLabel.length() > 0) {
                    label = loadedLabel;
                }
            } catch (PackageManager.NameNotFoundException e) {
                // Normal in virtual spaces — guest apps aren't in host's PackageManager
            }

            sb.append("  ").append(label).append(" — ").append(pkg).append("\n");
            appCount++;

            if (HCR2_PKG.equals(pkg)) {
                foundHcr2 = true;
                // Check content_cache — try multiple path patterns
                String[] candidatePaths = {
                    dir.getAbsolutePath() + "/files/content_cache/",
                    dir.getAbsolutePath() + "/content_cache/",
                };

                for (String candidate : candidatePaths) {
                    File contentDir = new File(candidate);
                    if (contentDir.exists() && contentDir.isDirectory()) {
                        discoveredContentPath = candidate;
                        hcr2ContentReady = true;
                        sb.append("✓ HCR2 found!\n");
                        sb.append("  ").append(candidate).append("\n\n");

                        File packagesIndex = new File(candidate + "packages/.packages");
                        if (packagesIndex.exists()) {
                            sb.append("  packages/.packages ready\n");
                        } else {
                            sb.append("  packages/.packages not found yet\n");
                        }
                        break;
                    }
                }

                if (!hcr2ContentReady) {
                    sb.append("✓ HCR2 found but content_cache/ missing.\n");
                    sb.append("  Launch HCR2 in the virtual space first.\n\n");
                    // Still set a best-guess path
                    discoveredContentPath = dir.getAbsolutePath() + "/files/content_cache/";
                }
            }
        }

        sb.append("Apps found: ").append(appCount).append("\n");

        if (foundHcr2 && hcr2ContentReady) {
            sb.append("\nReady to continue!\n");
            return true;
        } else if (foundHcr2 && !hcr2ContentReady) {
            sb.append("\nHCR2 found but content_cache not ready.\n");
            sb.append("Launch HCR2 once, then rescan.\n");
            return false;
        } else if (appCount > 0) {
            sb.append("\nHCR2 not found among ").append(appCount).append(" apps.\n");
            sb.append("Install HCR2 in the same virtual space.\n");
            return false;
        } else {
            return false;
        }
    }

    /**
     * Tries common virtual space path patterns.
     */
    private boolean tryCommonPaths(StringBuilder sb) {
        String[] roots = {
            "/data/data/" + HCR2_PKG,
            "/data/user/0/" + HCR2_PKG,
        };

        String[] suffixes = {
            "/files/content_cache/",
            "/content_cache/",
        };

        for (String root : roots) {
            for (String suffix : suffixes) {
                String path = root + suffix;
                File dir = new File(path);
                if (dir.exists() && dir.isDirectory()) {
                    Log.i(TAG, "Common path found: " + path);
                    discoveredContentPath = path;
                    sb.append("✓ Found at: ").append(path).append("\n\n");
                    sb.append("Ready to continue!\n");
                    return true;
                }
            }
        }

        sb.append("No common paths found either.\n");
        return false;
    }

    /**
     * Shows a manual path entry dialog, then launches ModLoaderActivity.
     */
    private void showManualPathDialog() {
        final EditText input = new EditText(this);
        input.setInputType(InputType.TYPE_CLASS_TEXT);
        input.setHint("/data/data/com.fingersoft.hcr2/files/content_cache/");
        input.setSingleLine(false);
        input.setLines(2);
        input.setText("/data/data/com.fingersoft.hcr2/files/content_cache/");

        AlertDialog.Builder builder = new AlertDialog.Builder(this, R.style.VPDialog);
        builder.setTitle("Enter HCR2 content_cache path");
        builder.setMessage("Auto-detection failed. Enter the path manually:");
        builder.setView(input);
        builder.setPositiveButton("Continue", new DialogInterface.OnClickListener() {
            @Override
            public void onClick(DialogInterface dialog, int which) {
                String path = input.getText().toString().trim();
                if (path.isEmpty()) {
                    toast("Path cannot be empty");
                    return;
                }
                if (!path.endsWith("/")) path = path + "/";
                File dir = new File(path);
                if (!dir.exists() || !dir.isDirectory()) {
                    toast("Directory does not exist: " + path);
                    return;
                }
                launchModLoader(path);
            }
        });
        builder.setNegativeButton("Cancel", null);
        builder.show();
    }

    private void launchModLoader(String contentPath) {
        Intent intent = new Intent(this, ModLoaderActivity.class);
        intent.putExtra(ModLoaderActivity.EXTRA_CONTENT_PATH, contentPath);
        intent.putExtra(ModLoaderActivity.EXTRA_MODE, ModLoaderActivity.MODE_VIRTUAL_SPACE);
        startActivity(intent);
    }

    private void toast(String msg) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
    }
}
