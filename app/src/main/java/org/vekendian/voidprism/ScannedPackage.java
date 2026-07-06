package org.vekendian.voidprism;

import java.util.ArrayList;
import java.util.List;

/**
 * Data for one package within a scanned mod pack.
 * files = list of ScannedFile entries
 */
public class ScannedPackage {
    public List<ScannedFile> files = new ArrayList<ScannedFile>();
}
