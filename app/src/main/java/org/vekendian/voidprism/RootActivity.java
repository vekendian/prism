package org.vekendian.voidprism;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.util.Log;
import android.view.View;
import android.view.View.OnClickListener;
import android.widget.Button;
import android.widget.TextView;

import java.io.File;

/**
 * ROOT mode setup.
 *
 * Checks for root access, then makes HCR2's content_cache accessible
 * to the app process by changing permissions via su. The original
 * ownership and permissions are restored when ModLoaderActivity
 * finishes (onBackPressed / onDestroy).
 *
 * HCR2 data:    /data/data/com.fingersoft.hcr2/
 * Content cache: /data/data/com.fingersoft.hcr2/files/content_cache/
 *
 * Flow:
 *   1. Check root (su available + granted)
 *   2. Verify HCR2 is installed (pm list packages)
 *   3. Verify content_cache/ exists (might need HCR2 launched first)
 *   4. Save original ownership (stat -c '%u:%g')
 *   5. chmod the directory chain so the app can read/write
 *   6. Verify the app can now access content_cache
 *   7. Launch ModLoaderActivity with MODE_ROOT
 *   8. On exit, ModLoaderActivity restores original ownership + perms
 */
public class RootActivity extends Activity implements OnClickListener {

    private static final String TAG = "RootActivity";
    private static final String HCR2_PKG = "com.fingersoft.hcr2";
    private static final String HCR2_DATA_DIR = "/data/data/" + HCR2_PKG;
    private static final String HCR2_FILES_DIR = HCR2_DATA_DIR + "/files";
    private static final String HCR2_CONTENT_CACHE = HCR2_FILES_DIR + "/content_cache/";

    private TextView statusText;
    private Button checkButton;
    private Button continueButton;
    private TextView closeButton;

    private boolean rootAvailable = false;
    private boolean hcr2Installed = false;
    private boolean contentCacheReady = false;
    private String originalOwnership = null;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_root);

        statusText = (TextView) findViewById(R.id.root_status);
        checkButton = (Button) findViewById(R.id.root_btn_check);
        continueButton = (Button) findViewById(R.id.root_btn_continue);
        closeButton = (TextView) findViewById(R.id.root_btn_close);

        checkButton.setOnClickListener(this);
        continueButton.setOnClickListener(this);
        closeButton.setOnClickListener(this);
        continueButton.setEnabled(false);

        checkRoot();
    }

    @Override
    public void onClick(View v) {
        int id = v.getId();
        if (id == R.id.root_btn_close) {
            // No chmod has happened yet at this point (that only runs
            // once "Continue" is pressed), so a plain finish() is safe.
            finish();
        } else if (id == R.id.root_btn_check) {
            checkRoot();
        } else if (id == R.id.root_btn_continue) {
            if (rootAvailable) {
                setupRootAccess();
            }
        }
    }

    /**
     * Checks root access and HCR2 installation status.
     */
    private void checkRoot() {
        statusText.setText("Checking root access...");
        continueButton.setEnabled(false);

        new Thread(new Runnable() {
            @Override
            public void run() {
                final boolean hasRoot = RootShell.hasRoot();
                rootAvailable = hasRoot;

                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        if (!hasRoot) {
                            statusText.setText("Root access denied or unavailable.\n\n"
                                + "Make sure your device is rooted and the su prompt was accepted.\n"
                                + "Alternatively, use Virtual Space mode instead.");
                            continueButton.setEnabled(false);
                            return;
                        }

                        // Root is available — check HCR2 installation
                        statusText.setText("Root granted! Checking HCR2...");
                        checkHcr2Installation();
                    }
                });
            }
        }).start();
    }

    /**
     * Checks if HCR2 is installed and content_cache exists.
     */
    private void checkHcr2Installation() {
        new Thread(new Runnable() {
            @Override
            public void run() {
                // Check if HCR2 package is installed
                RootShell.CommandResult pmResult =
                    RootShell.execute("pm list packages " + HCR2_PKG);
                hcr2Installed = pmResult.success()
                    && pmResult.stdout.contains(HCR2_PKG);

                // Check if content_cache directory exists
                RootShell.CommandResult dirResult =
                    RootShell.execute("test -d " + HCR2_CONTENT_CACHE + " && echo EXISTS");
                contentCacheReady = dirResult.stdout.contains("EXISTS");

                // Get original ownership for later restoration
                if (hcr2Installed) {
                    originalOwnership = RootShell.getOwnership(HCR2_DATA_DIR);
                    Log.i(TAG, "Original ownership: " + originalOwnership);
                }

                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        StringBuilder sb = new StringBuilder();
                        sb.append("Root access granted\n\n");
                        sb.append("HCR2 package: ");
                        if (hcr2Installed) {
                            sb.append("installed\n");
                        } else {
                            sb.append("NOT FOUND\n");
                            sb.append("\nInstall HCR2 first, then come back.");
                            statusText.setText(sb.toString());
                            continueButton.setEnabled(false);
                            return;
                        }

                        sb.append("Data dir: ").append(HCR2_DATA_DIR).append("\n");
                        sb.append("Content cache: ").append(HCR2_CONTENT_CACHE).append("\n\n");

                        if (contentCacheReady) {
                            sb.append("content_cache/ exists\n");
                            sb.append("Original ownership: ").append(originalOwnership).append("\n\n");
                            sb.append("Tap Continue to set permissions and start modding.");
                            continueButton.setEnabled(true);
                        } else {
                            sb.append("content_cache/ not found.\n\n");
                            sb.append("Launch HCR2 at least once to generate it,\n");
                            sb.append("then come back and tap Check again.");
                            continueButton.setEnabled(false);
                        }

                        statusText.setText(sb.toString());
                    }
                });
            }
        }).start();
    }

    /**
     * Makes HCR2 content_cache accessible to the app process.
     * Stores original ownership for restoration when exiting.
     *
     * Strategy: make the directory chain traversable and read/writable
     * by the app's UID. We chmod the data dir to 751 (owner rwx, group
     * rx, other x for traversal), and the files/content_cache to 777
     * so the app can freely read and write mod files.
     */
    private void setupRootAccess() {
        statusText.setText("Setting up root access...");
        continueButton.setEnabled(false);

        new Thread(new Runnable() {
            @Override
            public void run() {
                // Save original ownership if not already saved
                if (originalOwnership == null) {
                    originalOwnership = RootShell.getOwnership(HCR2_DATA_DIR);
                    Log.i(TAG, "Original ownership (saved during setup): " + originalOwnership);
                }

                // Set permissions so the app can traverse and read/write
                // the content_cache directory without needing su for every
                // file operation.
                //
                // /data/data/com.fingersoft.hcr2          -> 751 (traversable)
                // /data/data/com.fingersoft.hcr2/files     -> 755 (readable+traversable)
                // /data/data/com.fingersoft.hcr2/files/content_cache -> 777 (full access)
                //
                // content_cache/packages/ and everything under it needs to
                // be writable by the app for mod installation to work.
                RootShell.executeBatch(new String[] {
                    "chmod 751 " + HCR2_DATA_DIR,
                    "chmod -R 755 " + HCR2_FILES_DIR,
                    "chmod -R 777 " + HCR2_CONTENT_CACHE
                });

                // Verify the app can now access content_cache directly
                File contentDir = new File(HCR2_CONTENT_CACHE);
                File packagesDir = new File(HCR2_CONTENT_CACHE + "packages/");
                final boolean canAccess = contentDir.exists() && contentDir.canRead();
                final boolean canWrite = packagesDir.exists() && packagesDir.canWrite();

                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        if (canAccess && canWrite) {
                            statusText.setText("Root access ready!\n"
                                + "Content path: " + HCR2_CONTENT_CACHE + "\n\n"
                                + "Permissions will be restored when you exit.");

                            Intent intent = new Intent(RootActivity.this, ModLoaderActivity.class);
                            intent.putExtra(ModLoaderActivity.EXTRA_CONTENT_PATH, HCR2_CONTENT_CACHE);
                            intent.putExtra(ModLoaderActivity.EXTRA_MODE, ModLoaderActivity.MODE_ROOT);
                            intent.putExtra(ModLoaderActivity.EXTRA_ORIGINAL_OWNERSHIP, originalOwnership);
                            startActivity(intent);
                        } else if (canAccess) {
                            // Can read but not write — still try, some operations might work
                            statusText.setText("Partial access (read only).\n"
                                + "Content path: " + HCR2_CONTENT_CACHE + "\n\n"
                                + "WARNING: Write access may be limited.\n"
                                + "Continuing anyway...");

                            Intent intent = new Intent(RootActivity.this, ModLoaderActivity.class);
                            intent.putExtra(ModLoaderActivity.EXTRA_CONTENT_PATH, HCR2_CONTENT_CACHE);
                            intent.putExtra(ModLoaderActivity.EXTRA_MODE, ModLoaderActivity.MODE_ROOT);
                            intent.putExtra(ModLoaderActivity.EXTRA_ORIGINAL_OWNERSHIP, originalOwnership);
                            startActivity(intent);
                        } else {
                            statusText.setText("Failed to access content_cache even with root.\n"
                                + "Try launching HCR2 first, then come back.\n\n"
                                + "Path: " + HCR2_CONTENT_CACHE);
                        }
                    }
                });
            }
        }).start();
    }
}
