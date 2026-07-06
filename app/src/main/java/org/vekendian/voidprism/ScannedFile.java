package org.vekendian.voidprism;

/**
 * A single file entry from scanning a mod pack.
 * absolutePath = full filesystem path to the source file in the pack
 * relativePath = path relative to the package/base directory
 */
public class ScannedFile {
    public final String absolutePath;
    public final String relativePath;

    public ScannedFile(String absolutePath, String relativePath) {
        this.absolutePath = absolutePath;
        this.relativePath = relativePath;
    }
}
