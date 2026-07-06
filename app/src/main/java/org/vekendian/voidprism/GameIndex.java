package org.vekendian.voidprism;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Represents the decrypted game .packages index.
 * Holds the raw JSONObject (preserved for safe re-encoding), the package
 * list, a by-name lookup map, and the Crypto metadata needed for re-encryption.
 */
public class GameIndex {
    public JSONArray list;
    public Map<String, JSONObject> byName = new HashMap<String, JSONObject>();
    public JSONObject raw;
    public long lastAssetUpdated;
    public long listUpdated;
    public int originalSize;
    public java.util.HashMap<String, Object> cryptoMeta;

    /**
     * Builds the byName lookup from the package list.
     */
    public void buildByNameMap() {
        byName.clear();
        if (list == null) return;
        for (int i = 0; i < list.length(); i++) {
            JSONObject entry = list.optJSONObject(i);
            if (entry != null && entry.has("name")) {
                byName.put(entry.optString("name"), entry);
            }
        }
    }

    /**
     * Builds a relativePath -> packageName lookup from the index.
     * Used to auto-resolve flat-layout pack files against real game packages.
     */
    public Map<String, String> buildPathToPackageMap() {
        Map<String, String> map = new HashMap<String, String>();
        if (list == null) return map;
        for (int i = 0; i < list.length(); i++) {
            JSONObject entry = list.optJSONObject(i);
            if (entry == null || !entry.has("name")) continue;
            String pkgName = entry.optString("name");
            JSONArray filelist = entry.optJSONArray("filelist");
            if (filelist == null) continue;
            for (int j = 0; j < filelist.length(); j++) {
                String relPath = filelist.optString(j);
                if (relPath != null && !map.containsKey(relPath)) {
                    map.put(relPath, pkgName);
                }
            }
        }
        return map;
    }
}
