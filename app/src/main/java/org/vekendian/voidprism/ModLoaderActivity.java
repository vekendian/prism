package org.vekendian.voidprism;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ContentResolver;
import android.content.DialogInterface;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;
import android.text.InputType;
import android.util.Log;
import android.view.View;
import android.view.View.OnClickListener;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.FileReader;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * Main mod loader UI.
 *
 * Receives the content_cache path and mode from the setup activity,
 * initializes the PrismEngine, and provides buttons for:
 *   - Install mod pack (from folder path or .zip)
 *   - Uninstall mod pack (pick from installed list)
 *   - Validate mod pack (dry-run install)
 *   - Status (show installed packs)
 *   - Change priority (reorder installed pack)
 *   - Console (view prism.log output)
 *
 * All Prism operations run on a background thread. Results are shown
 * in the status text area and/or dialogs on the UI thread.
 *
 * On exit (back press), ROOT mode restores original permissions.
 */
public class ModLoaderActivity extends Activity implements OnClickListener {

    private static final String TAG = "ModLoaderActivity";

    public static final String EXTRA_CONTENT_PATH = "content_path";
    public static final String EXTRA_MODE = "mode";
    public static final String EXTRA_ORIGINAL_OWNERSHIP = "original_ownership";

    public static final int MODE_VIRTUAL_SPACE = 0;
    public static final int MODE_ROOT = 1;

    private String contentPath;
    private int mode;
    private String originalOwnership;

    private PrismEngine engine;

    private TextView statusText;
    private TextView pathText;
    private ProgressBar progressBar;
    private Button btnInstall;
    private Button btnUninstall;
    private Button btnValidate;
    private Button btnStatus;
    private Button btnChangeOrder;
    private Button btnConsole;
    private TextView btnClose;
    private ListView packListView;

    private Handler uiHandler = new Handler(Looper.getMainLooper());

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_modloader);

        contentPath = getIntent().getStringExtra(EXTRA_CONTENT_PATH);
        mode = getIntent().getIntExtra(EXTRA_MODE, MODE_VIRTUAL_SPACE);
        originalOwnership = getIntent().getStringExtra(EXTRA_ORIGINAL_OWNERSHIP);

        pathText = (TextView) findViewById(R.id.ml_path);
        statusText = (TextView) findViewById(R.id.ml_status);
        progressBar = (ProgressBar) findViewById(R.id.ml_progress);
        btnInstall = (Button) findViewById(R.id.ml_btn_install);
        btnUninstall = (Button) findViewById(R.id.ml_btn_uninstall);
        btnValidate = (Button) findViewById(R.id.ml_btn_validate);
        btnStatus = (Button) findViewById(R.id.ml_btn_status);
        btnChangeOrder = (Button) findViewById(R.id.ml_btn_changeorder);
        btnConsole = (Button) findViewById(R.id.ml_btn_console);
        btnClose = (TextView) findViewById(R.id.ml_btn_close);
        packListView = (ListView) findViewById(R.id.ml_pack_list);

        btnInstall.setOnClickListener(this);
        btnUninstall.setOnClickListener(this);
        btnValidate.setOnClickListener(this);
        btnStatus.setOnClickListener(this);
        btnChangeOrder.setOnClickListener(this);
        btnConsole.setOnClickListener(this);
        btnClose.setOnClickListener(this);

        pathText.setText("Content: " + contentPath
            + "\nMode: " + (mode == MODE_ROOT ? "ROOT" : "Virtual Space"));

        // Initialize Prism engine on background thread
        setBusy(true, "Initializing Prism engine...");
        new Thread(new Runnable() {
            @Override
            public void run() {
                String logPath = contentPath + "prism.log";
                try {
                    engine = new PrismEngine(ModLoaderActivity.this);
                    engine.init(contentPath, logPath);
                } catch (final Exception e) {
                    Log.e(TAG, "PrismEngine init failed", e);
                    throw new RuntimeException(e);
                }

                uiHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        setBusy(false, null);
                        statusText.setText("Prism engine ready.\n"
                            + "Log: " + contentPath + "prism.log");
                        refreshPackList();
                    }
                });
            }
        }).start();
    }

    @Override
    public void onClick(View v) {
        int id = v.getId();
        if (id == R.id.ml_btn_close) {
            // Some devices/launchers have no reliable physical/gesture
            // back - the X gives everyone a way out. Reuses the exact
            // same exit path as the back button so ROOT-mode ownership
            // cleanup always runs.
            onBackPressed();
            return;
        }
        if (id == R.id.ml_btn_install) {
            showInstallDialog();
        } else if (id == R.id.ml_btn_uninstall) {
            showUninstallDialog();
        } else if (id == R.id.ml_btn_validate) {
            showValidateDialog();
        } else if (id == R.id.ml_btn_status) {
            showStatus();
        } else if (id == R.id.ml_btn_changeorder) {
            showChangeOrderDialog();
        } else if (id == R.id.ml_btn_console) {
            showConsole();
        }
    }

    // ====================================================================
    // INSTALL
    // ====================================================================

    private static final int REQ_PICK_FOLDER = 1001;
    private static final int REQ_PICK_ZIP = 1002;
    private static final int REQ_PICK_FOLDER_VALIDATE = 1003;
    private static final int REQ_PICK_ZIP_VALIDATE = 1004;

    private void showInstallDialog() {
        boolean folderPickerAvailable = Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP;
        final String[] options = folderPickerAvailable
            ? new String[] { "Browse folder…", "Browse ZIP file…", "Enter path manually" }
            : new String[] { "Browse ZIP file…", "Enter path manually" };

        AlertDialog.Builder builder = new AlertDialog.Builder(this, R.style.VPDialog);
        builder.setTitle("Install");
        builder.setItems(options, new DialogInterface.OnClickListener() {
            @Override
            public void onClick(DialogInterface dialog, int which) {
                String choice = options[which];
                if ("Browse folder…".equals(choice)) {
                    Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
                    startActivityForResult(intent, REQ_PICK_FOLDER);
                } else if ("Browse ZIP file…".equals(choice)) {
                    Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                    intent.addCategory(Intent.CATEGORY_OPENABLE);
                    // Cloud/file-manager providers mis-tag zips constantly — accept
                    // anything openable and let the .zip name check downstream decide.
                    intent.setType("*/*");
                    startActivityForResult(intent, REQ_PICK_ZIP);
                } else {
                    showManualInstallDialog();
                }
            }
        });
        builder.setNegativeButton("Cancel", null);
        builder.show();
    }

    private void showManualInstallDialog() {
        final EditText input = new EditText(this);
        input.setInputType(InputType.TYPE_CLASS_TEXT);
        input.setText("/sdcard/void-prism/CoolModPack");
        input.setSingleLine(false);
        input.setLines(2);

        AlertDialog.Builder builder = new AlertDialog.Builder(this, R.style.VPDialog);
        builder.setTitle("Install");
        builder.setMessage("Enter the path to a mod pack folder or .zip:");
        builder.setView(input);
        builder.setPositiveButton("Install", new DialogInterface.OnClickListener() {
            @Override
            public void onClick(DialogInterface dialog, int which) {
                final String packPath = input.getText().toString().trim();
                if (packPath.isEmpty()) return;
                runPrismOperation("install", packPath);
            }
        });
        builder.setNegativeButton("Cancel", null);
        builder.show();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != Activity.RESULT_OK || data == null || data.getData() == null) {
            return;
        }
        final Uri uri = data.getData();

        if (requestCode == REQ_PICK_FOLDER) {
            try {
                getContentResolver().takePersistableUriPermission(uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION);
            } catch (Exception e) {
                Log.w(TAG, "takePersistableUriPermission failed: " + e.getMessage());
            }
            installFromFolderUri(uri);
        } else if (requestCode == REQ_PICK_ZIP) {
            installFromZipUri(uri);
        } else if (requestCode == REQ_PICK_FOLDER_VALIDATE) {
            try {
                getContentResolver().takePersistableUriPermission(uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION);
            } catch (Exception e) {
                Log.w(TAG, "takePersistableUriPermission failed: " + e.getMessage());
            }
            validateFromFolderUri(uri);
        } else if (requestCode == REQ_PICK_ZIP_VALIDATE) {
            validateFromZipUri(uri);
        }
    }

    /**
     * Imports a SAF folder tree into a local cache directory, then installs
     * it exactly like a manually-typed folder path. Needed because
     * PrismLoader/PrismBuilder work with real filesystem paths only —
     * scoped storage means a content:// tree Uri can't be read directly
     * with File/FileInputStream, so we mirror it into our own app-private
     * storage first (no permission needed for that).
     */
    private void installFromFolderUri(final Uri treeUri) {
        if (engine == null) {
            toast("Engine not ready");
            return;
        }
        setBusy(true, "Importing folder...");
        new Thread(new Runnable() {
            @Override
            public void run() {
                final String localPath = copyTreeToLocal(treeUri,
                    "prism_import_" + System.currentTimeMillis());

                if (localPath == null) {
                    uiHandler.post(new Runnable() {
                        @Override
                        public void run() {
                            setBusy(false, null);
                            toast("Failed to import folder from SAF");
                        }
                    });
                    return;
                }

                final PrismApi.ApiResult result = engine.install(localPath);
                PrismLoader.deleteDirRecursive(localPath);

                uiHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        setBusy(false, null);
                        statusText.setText(PrismEngine.formatInstall(result));
                        refreshPackList();
                    }
                });
            }
        }).start();
    }

    /**
     * Copies a single SAF document (the picked .zip) into a local cache
     * file, then installs it exactly like a manually-typed .zip path —
     * PrismApi.install() already knows how to extract and clean up a
     * real .zip file, it just can't read a content:// Uri directly.
     */
    private void installFromZipUri(final Uri zipUri) {
        if (engine == null) {
            toast("Engine not ready");
            return;
        }
        setBusy(true, "Importing zip...");
        new Thread(new Runnable() {
            @Override
            public void run() {
                String displayName = getDisplayName(zipUri);
                String fileName = (displayName != null && displayName.length() > 0)
                    ? displayName : "import.zip";
                if (!fileName.toLowerCase().endsWith(".zip")) {
                    fileName = fileName + ".zip";
                }
                final File destFile = new File(getCacheDir(),
                    "prism_import_" + System.currentTimeMillis() + "_" + fileName);

                boolean copied = copyUriToFile(zipUri, destFile);
                if (!copied) {
                    uiHandler.post(new Runnable() {
                        @Override
                        public void run() {
                            setBusy(false, null);
                            toast("Failed to import zip from SAF");
                        }
                    });
                    return;
                }

                final PrismApi.ApiResult result = engine.install(destFile.getAbsolutePath());
                destFile.delete();

                uiHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        setBusy(false, null);
                        statusText.setText(PrismEngine.formatInstall(result));
                        refreshPackList();
                    }
                });
            }
        }).start();
    }

    // ====================================================================
    // SAF HELPERS
    // ====================================================================

    /**
     * Recursively mirrors a SAF tree Uri into a real local directory under
     * this activity's cache dir, using DocumentsContract directly (no
     * androidx/DocumentFile dependency needed).
     */
    private String copyTreeToLocal(Uri treeUri, String destDirName) {
        try {
            String rootDocId = DocumentsContract.getTreeDocumentId(treeUri);
            File destDir = new File(getCacheDir(), destDirName);
            if (destDir.exists()) {
                PrismLoader.deleteDirRecursive(destDir.getAbsolutePath());
            }
            destDir.mkdirs();
            boolean ok = copyTreeRecursive(treeUri, rootDocId, destDir);
            return ok ? destDir.getAbsolutePath() : null;
        } catch (Exception e) {
            Log.e(TAG, "copyTreeToLocal failed: " + e.getMessage());
            return null;
        }
    }

    private boolean copyTreeRecursive(Uri treeUri, String parentDocId, File destDir) {
        ContentResolver resolver = getContentResolver();
        Uri childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId);

        Cursor cursor = resolver.query(childrenUri, new String[] {
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE
        }, null, null, null);

        if (cursor == null) return false;

        try {
            while (cursor.moveToNext()) {
                String docId = cursor.getString(0);
                String name = cursor.getString(1);
                String mime = cursor.getString(2);
                boolean isDir = DocumentsContract.Document.MIME_TYPE_DIR.equals(mime);
                File outFile = new File(destDir, name);

                if (isDir) {
                    outFile.mkdirs();
                    if (!copyTreeRecursive(treeUri, docId, outFile)) return false;
                } else {
                    Uri fileUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId);
                    if (!copyUriToFile(fileUri, outFile)) return false;
                }
            }
        } finally {
            cursor.close();
        }
        return true;
    }

    private boolean copyUriToFile(Uri uri, File dest) {
        InputStream in = null;
        OutputStream out = null;
        try {
            in = getContentResolver().openInputStream(uri);
            if (in == null) return false;
            File parent = dest.getParentFile();
            if (parent != null && !parent.exists()) parent.mkdirs();
            out = new FileOutputStream(dest);
            byte[] buffer = new byte[8192];
            int bytesRead;
            while ((bytesRead = in.read(buffer)) != -1) {
                out.write(buffer, 0, bytesRead);
            }
            out.flush();
            return true;
        } catch (Exception e) {
            Log.e(TAG, "copyUriToFile failed: " + e.getMessage());
            return false;
        } finally {
            try { if (in != null) in.close(); } catch (Exception ignored) {}
            try { if (out != null) out.close(); } catch (Exception ignored) {}
        }
    }

    private String getDisplayName(Uri uri) {
        String name = null;
        Cursor cursor = getContentResolver().query(uri, null, null, null, null);
        if (cursor != null) {
            try {
                int idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (idx >= 0 && cursor.moveToFirst()) {
                    name = cursor.getString(idx);
                }
            } finally {
                cursor.close();
            }
        }
        return name;
    }

    // ====================================================================
    // UNINSTALL
    // ====================================================================

    private void showUninstallDialog() {
        final List<PrismEngine.PackInfo> packs = engine != null ? engine.getInstalledPacks() : new ArrayList<PrismEngine.PackInfo>();
        if (packs.isEmpty()) {
            toast("No packs installed");
            return;
        }

        String[] labels = new String[packs.size()];
        for (int i = 0; i < packs.size(); i++) {
            labels[i] = packs.get(i).id + "  [priority " + packs.get(i).priority
                + ", " + packs.get(i).packageCount + " pkg]";
        }

        AlertDialog.Builder builder = new AlertDialog.Builder(this, R.style.VPDialog);
        builder.setTitle("Select pack to UNINSTALL");
        builder.setItems(labels, new DialogInterface.OnClickListener() {
            @Override
            public void onClick(DialogInterface dialog, final int which) {
                final String packId = packs.get(which).id;
                new AlertDialog.Builder(ModLoaderActivity.this, R.style.VPDialog)
                    .setTitle("Confirm Uninstall")
                    .setMessage("Uninstall " + packId + "?")
                    .setPositiveButton("Yes", new DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(DialogInterface d, int w) {
                            runPrismOperation("uninstall", packId);
                        }
                    })
                    .setNegativeButton("No", null)
                    .show();
            }
        });
        builder.setNegativeButton("Cancel", null);
        builder.show();
    }

    // ====================================================================
    // VALIDATE
    // ====================================================================

    private void showValidateDialog() {
        boolean folderPickerAvailable = Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP;
        final String[] options = folderPickerAvailable
            ? new String[] { "Browse folder…", "Browse ZIP file…", "Enter path manually" }
            : new String[] { "Browse ZIP file…", "Enter path manually" };

        AlertDialog.Builder builder = new AlertDialog.Builder(this, R.style.VPDialog);
        builder.setTitle("Validate (dry run)");
        builder.setItems(options, new DialogInterface.OnClickListener() {
            @Override
            public void onClick(DialogInterface dialog, int which) {
                String choice = options[which];
                if ("Browse folder…".equals(choice)) {
                    Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
                    startActivityForResult(intent, REQ_PICK_FOLDER_VALIDATE);
                } else if ("Browse ZIP file…".equals(choice)) {
                    Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                    intent.addCategory(Intent.CATEGORY_OPENABLE);
                    intent.setType("*/*");
                    startActivityForResult(intent, REQ_PICK_ZIP_VALIDATE);
                } else {
                    showManualValidateDialog();
                }
            }
        });
        builder.setNegativeButton("Cancel", null);
        builder.show();
    }

    private void showManualValidateDialog() {
        final EditText input = new EditText(this);
        input.setInputType(InputType.TYPE_CLASS_TEXT);
        input.setText("/sdcard/void-prism/CoolModPack");
        input.setSingleLine(false);
        input.setLines(2);

        AlertDialog.Builder builder = new AlertDialog.Builder(this, R.style.VPDialog);
        builder.setTitle("Validate (dry run)");
        builder.setMessage("Enter the path to a mod pack folder or .zip:");
        builder.setView(input);
        builder.setPositiveButton("Validate", new DialogInterface.OnClickListener() {
            @Override
            public void onClick(DialogInterface dialog, int which) {
                final String packPath = input.getText().toString().trim();
                if (packPath.isEmpty()) return;
                runPrismOperation("validate", packPath);
            }
        });
        builder.setNegativeButton("Cancel", null);
        builder.show();
    }

    /**
     * Validates a SAF folder tree — mirrors installFromFolderUri but calls
     * engine.validate() instead of engine.install().
     */
    private void validateFromFolderUri(final Uri treeUri) {
        if (engine == null) {
            toast("Engine not ready");
            return;
        }
        setBusy(true, "Importing folder...");
        new Thread(new Runnable() {
            @Override
            public void run() {
                final String localPath = copyTreeToLocal(treeUri,
                    "prism_import_" + System.currentTimeMillis());

                if (localPath == null) {
                    uiHandler.post(new Runnable() {
                        @Override
                        public void run() {
                            setBusy(false, null);
                            toast("Failed to import folder from SAF");
                        }
                    });
                    return;
                }

                final PrismApi.ApiResult result = engine.validate(localPath);
                PrismLoader.deleteDirRecursive(localPath);

                uiHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        setBusy(false, null);
                        statusText.setText(PrismEngine.formatValidate(result));
                        refreshPackList();
                    }
                });
            }
        }).start();
    }

    /**
     * Validates a SAF .zip pick — mirrors installFromZipUri but calls
     * engine.validate() instead of engine.install().
     */
    private void validateFromZipUri(final Uri zipUri) {
        if (engine == null) {
            toast("Engine not ready");
            return;
        }
        setBusy(true, "Importing zip...");
        new Thread(new Runnable() {
            @Override
            public void run() {
                String displayName = getDisplayName(zipUri);
                String fileName = (displayName != null && displayName.length() > 0)
                    ? displayName : "import.zip";
                if (!fileName.toLowerCase().endsWith(".zip")) {
                    fileName = fileName + ".zip";
                }
                final File destFile = new File(getCacheDir(),
                    "prism_import_" + System.currentTimeMillis() + "_" + fileName);

                boolean copied = copyUriToFile(zipUri, destFile);
                if (!copied) {
                    uiHandler.post(new Runnable() {
                        @Override
                        public void run() {
                            setBusy(false, null);
                            toast("Failed to import zip from SAF");
                        }
                    });
                    return;
                }

                final PrismApi.ApiResult result = engine.validate(destFile.getAbsolutePath());
                destFile.delete();

                uiHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        setBusy(false, null);
                        statusText.setText(PrismEngine.formatValidate(result));
                        refreshPackList();
                    }
                });
            }
        }).start();
    }

    // ====================================================================
    // STATUS
    // ====================================================================

    private void showStatus() {
        if (engine == null) {
            toast("Engine not ready");
            return;
        }
        setBusy(true, "Getting status...");
        new Thread(new Runnable() {
            @Override
            public void run() {
                final PrismApi.ApiResult result = engine.status();
                uiHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        setBusy(false, null);
                        statusText.setText(PrismEngine.formatStatus(result));
                        refreshPackList();
                    }
                });
            }
        }).start();
    }

    // ====================================================================
    // CONSOLE
    // ====================================================================

    private void showConsole() {
        if (engine == null) {
            toast("Engine not ready");
            return;
        }
        setBusy(true, "Loading console...");
        new Thread(new Runnable() {
            @Override
            public void run() {
                final String logContent = readLogFile();
                uiHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        setBusy(false, null);
                        statusText.setText(logContent);
                    }
                });
            }
        }).start();
    }

    private String readLogFile() {
        String logPath = contentPath + "prism.log";
        try {
            File logFile = new File(logPath);
            if (!logFile.exists()) {
                return "No log file found at:\n" + logPath;
            }
            StringBuilder sb = new StringBuilder();
            BufferedReader reader = new BufferedReader(new FileReader(logFile));
            try {
                String line;
                while ((line = reader.readLine()) != null) {
                    sb.append(line).append("\n");
                }
            } finally {
                reader.close();
            }
            String full = sb.toString();
            // Show last portion if too long to avoid memory issues
            if (full.length() > 10000) {
                return "...(truncated, showing last 10000 chars)...\n"
                    + full.substring(full.length() - 10000);
            }
            return full;
        } catch (Exception e) {
            return "Error reading log:\n" + e.getMessage();
        }
    }

    // ====================================================================
    // CHANGE ORDER
    // ====================================================================

    private void showChangeOrderDialog() {
        final List<PrismEngine.PackInfo> packs = engine != null ? engine.getInstalledPacks() : new ArrayList<PrismEngine.PackInfo>();
        if (packs.isEmpty()) {
            toast("No packs installed");
            return;
        }

        String[] labels = new String[packs.size()];
        for (int i = 0; i < packs.size(); i++) {
            labels[i] = packs.get(i).id + "  [current priority " + packs.get(i).priority + "]";
        }

        AlertDialog.Builder builder = new AlertDialog.Builder(this, R.style.VPDialog);
        builder.setTitle("Select pack to REORDER");
        builder.setItems(labels, new DialogInterface.OnClickListener() {
            @Override
            public void onClick(DialogInterface dialog, final int which) {
                final String packId = packs.get(which).id;

                final EditText input = new EditText(ModLoaderActivity.this);
                input.setInputType(InputType.TYPE_CLASS_NUMBER);
                input.setHint("New priority (higher wins conflicts)");
                input.setText(String.valueOf(packs.get(which).priority));

                new AlertDialog.Builder(ModLoaderActivity.this, R.style.VPDialog)
                    .setTitle("New priority for " + packId)
                    .setView(input)
                    .setPositiveButton("Set", new DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(DialogInterface d, int w) {
                            final int newPriority;
                            try {
                                newPriority = Integer.parseInt(input.getText().toString().trim());
                            } catch (NumberFormatException e) {
                                toast("Invalid number");
                                return;
                            }
                            runPrismChangeOrder(packId, newPriority);
                        }
                    })
                    .setNegativeButton("Cancel", null)
                    .show();
            }
        });
        builder.setNegativeButton("Cancel", null);
        builder.show();
    }

    // ====================================================================
    // PRISM OPERATION RUNNER
    // ====================================================================

    private void runPrismOperation(final String funcName, final String arg) {
        if (engine == null) {
            toast("Engine not ready");
            return;
        }
        setBusy(true, funcName + "...");
        new Thread(new Runnable() {
            @Override
            public void run() {
                final PrismApi.ApiResult result;
                if ("install".equals(funcName)) {
                    result = engine.install(arg);
                } else if ("uninstall".equals(funcName)) {
                    result = engine.uninstall(arg);
                } else if ("validate".equals(funcName)) {
                    result = engine.validate(arg);
                } else {
                    result = new PrismApi.ApiResult();
                    result.err = "Unknown operation: " + funcName;
                }

                uiHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        setBusy(false, null);
                        String message;
                        if ("install".equals(funcName)) {
                            message = PrismEngine.formatInstall(result);
                        } else if ("uninstall".equals(funcName)) {
                            message = PrismEngine.formatUninstall(result);
                        } else if ("validate".equals(funcName)) {
                            message = PrismEngine.formatValidate(result);
                        } else {
                            message = result.err != null ? result.err : "done";
                        }
                        statusText.setText(message);
                        refreshPackList();
                    }
                });
            }
        }).start();
    }

    private void runPrismChangeOrder(final String packId, final int newPriority) {
        if (engine == null) {
            toast("Engine not ready");
            return;
        }
        setBusy(true, "Changing priority...");
        new Thread(new Runnable() {
            @Override
            public void run() {
                final PrismApi.ApiResult result = engine.changeOrder(packId, newPriority);
                uiHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        setBusy(false, null);
                        statusText.setText(PrismEngine.formatChangeOrder(result));
                        refreshPackList();
                    }
                });
            }
        }).start();
    }

    // ====================================================================
    // PACK LIST REFRESH
    // ====================================================================

    private void refreshPackList() {
        if (engine == null) return;
        List<PrismEngine.PackInfo> packs = engine.getInstalledPacks();
        List<String> items = new ArrayList<String>();
        for (PrismEngine.PackInfo p : packs) {
            items.add(p.id + "  [priority " + p.priority
                + ", " + p.packageCount + " pkg]");
        }
        if (items.isEmpty()) {
            items.add("(no packs installed)");
        }
        ArrayAdapter<String> adapter = new ArrayAdapter<String>(this,
            android.R.layout.simple_list_item_1, items);
        packListView.setAdapter(adapter);
    }

    // ====================================================================
    // UI HELPERS
    // ====================================================================

    private void setBusy(boolean busy, String message) {
        progressBar.setVisibility(busy ? View.VISIBLE : View.GONE);
        btnInstall.setEnabled(!busy);
        btnUninstall.setEnabled(!busy);
        btnValidate.setEnabled(!busy);
        btnStatus.setEnabled(!busy);
        btnChangeOrder.setEnabled(!busy);
        btnConsole.setEnabled(!busy);
        if (busy && message != null) {
            statusText.setText(message);
        }
    }

    private void toast(String msg) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
    }

    // ====================================================================
    // EXIT / CLEANUP
    // ====================================================================

    @Override
    public void onBackPressed() {
        if (mode == MODE_ROOT) {
            restoreRootPermissions();
        }
        super.onBackPressed();
    }

    @Override
    protected void onDestroy() {
        if (mode == MODE_ROOT && originalOwnership != null) {
            restoreRootPermissions();
        }
        super.onDestroy();
    }

    private static final String HCR2_DATA_DIR = "/data/data/com.fingersoft.hcr2";

    private void restoreRootPermissions() {
        Log.i(TAG, "Restoring root permissions...");
        new Thread(new Runnable() {
            @Override
            public void run() {
                if (originalOwnership != null) {
                    RootShell.chownRecursive(HCR2_DATA_DIR, originalOwnership);
                }
                RootShell.execute("chmod 700 " + HCR2_DATA_DIR);
                RootShell.execute("chmod -R 700 " + HCR2_DATA_DIR + "/files");
            }
        }).start();
    }
}
