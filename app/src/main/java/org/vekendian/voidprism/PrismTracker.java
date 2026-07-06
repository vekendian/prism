package org.vekendian.voidprism;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

/**
 * Represents the packages/.prism tracking file.
 * Tracks which packages have been renamed, which packs contributed what,
 * and conflict resolution state.
 *
 * Structure:
 * {
 *   "packages": {
 *     "originalName": { "prefixedName": "...", "packs": [PackRecord, ...] }
 *   },
 *   "conflicts": {
 *     "originalName": {
 *       "relPath": { "owner": "packId", "contenders": [Contender, ...] }
 *     }
 *   },
 *   "globalJson": {
 *     "bucketKey": { "packs": [PackRecord, ...] }
 *   }
 * }
 */
public class PrismTracker {

    /**
     * JSONObject.keySet() requires API 19+ and isn't present in some
     * org.json implementations (e.g. AIDE's bundled stub). Use the
     * classic keys() iterator instead for maximum compatibility.
     */
    private static List<String> jsonKeys(JSONObject obj) {
        List<String> result = new ArrayList<String>();
        Iterator it = obj.keys();
        while (it.hasNext()) {
            result.add((String) it.next());
        }
        return result;
    }

    public static class PackRecord {
        public String id;
        public int priority;
        public List<String> soloFiles = new ArrayList<String>();
        public Map<String, Integer> mergeFiles = new HashMap<String, Integer>();
    }

    public static class Contender {
        public String id;
        public int priority;
        public String stashPath;
    }

    public static class Conflict {
        public String owner;
        public List<Contender> contenders = new ArrayList<Contender>();
    }

    public static class PackageEntry {
        public String prefixedName;
        public List<PackRecord> packs = new ArrayList<PackRecord>();
    }

    public static class GlobalJsonBucket {
        public List<PackRecord> packs = new ArrayList<PackRecord>();
    }

    public Map<String, PackageEntry> packages = new HashMap<String, PackageEntry>();
    public Map<String, Map<String, Conflict>> conflicts = new HashMap<String, Map<String, Conflict>>();
    public Map<String, GlobalJsonBucket> globalJson = new HashMap<String, GlobalJsonBucket>();

    /**
     * Parses a .prism JSON string into a PrismTracker.
     * Returns an empty (but valid) tracker if content is null/invalid.
     */
    public static PrismTracker fromJson(String content) {
        PrismTracker tracker = new PrismTracker();
        if (content == null || content.length() == 0) return tracker;

        try {
            JSONObject obj = new JSONObject(content);

            // packages
            JSONObject pkgs = obj.optJSONObject("packages");
            if (pkgs != null) {
                for (String origName : jsonKeys(pkgs)) {
                    JSONObject pkgJson = pkgs.getJSONObject(origName);
                    PackageEntry pe = new PackageEntry();
                    pe.prefixedName = pkgJson.optString("prefixedName");
                    JSONArray packsArr = pkgJson.optJSONArray("packs");
                    if (packsArr != null) {
                        for (int i = 0; i < packsArr.length(); i++) {
                            JSONObject pJson = packsArr.getJSONObject(i);
                            PackRecord pr = new PackRecord();
                            pr.id = pJson.optString("id");
                            pr.priority = pJson.optInt("priority", 0);
                            JSONArray sf = pJson.optJSONArray("soloFiles");
                            if (sf != null) {
                                for (int j = 0; j < sf.length(); j++) {
                                    pr.soloFiles.add(sf.optString(j));
                                }
                            }
                            JSONObject mf = pJson.optJSONObject("mergeFiles");
                            if (mf != null) {
                                for (String key : jsonKeys(mf)) {
                                    pr.mergeFiles.put(key, mf.optInt(key, 0));
                                }
                            }
                            pe.packs.add(pr);
                        }
                    }
                    tracker.packages.put(origName, pe);
                }
            }

            // conflicts
            JSONObject confs = obj.optJSONObject("conflicts");
            if (confs != null) {
                for (String pkgName : jsonKeys(confs)) {
                    JSONObject pkgConfs = confs.getJSONObject(pkgName);
                    Map<String, Conflict> pkgMap = new HashMap<String, Conflict>();
                    for (String relPath : jsonKeys(pkgConfs)) {
                        JSONObject cJson = pkgConfs.getJSONObject(relPath);
                        Conflict c = new Conflict();
                        c.owner = cJson.optString("owner", null);
                        JSONArray conts = cJson.optJSONArray("contenders");
                        if (conts != null) {
                            for (int i = 0; i < conts.length(); i++) {
                                JSONObject contJson = conts.getJSONObject(i);
                                Contender cont = new Contender();
                                cont.id = contJson.optString("id");
                                cont.priority = contJson.optInt("priority", 0);
                                cont.stashPath = contJson.optString("stashPath");
                                c.contenders.add(cont);
                            }
                        }
                        pkgMap.put(relPath, c);
                    }
                    tracker.conflicts.put(pkgName, pkgMap);
                }
            }

            // globalJson
            JSONObject gj = obj.optJSONObject("globalJson");
            if (gj != null) {
                for (String bucketKey : jsonKeys(gj)) {
                    JSONObject bucketJson = gj.getJSONObject(bucketKey);
                    GlobalJsonBucket bucket = new GlobalJsonBucket();
                    JSONArray packsArr = bucketJson.optJSONArray("packs");
                    if (packsArr != null) {
                        for (int i = 0; i < packsArr.length(); i++) {
                            JSONObject pJson = packsArr.getJSONObject(i);
                            PackRecord pr = new PackRecord();
                            pr.id = pJson.optString("id");
                            pr.priority = pJson.optInt("priority", 0);
                            JSONArray sf = pJson.optJSONArray("soloFiles");
                            if (sf != null) {
                                for (int j = 0; j < sf.length(); j++) {
                                    pr.soloFiles.add(sf.optString(j));
                                }
                            }
                            JSONObject mf = pJson.optJSONObject("mergeFiles");
                            if (mf != null) {
                                for (String key : jsonKeys(mf)) {
                                    pr.mergeFiles.put(key, mf.optInt(key, 0));
                                }
                            }
                            bucket.packs.add(pr);
                        }
                    }
                    tracker.globalJson.put(bucketKey, bucket);
                }
            }

        } catch (Exception e) {
            // treat as empty on parse failure
        }

        return tracker;
    }

    /**
     * Serializes this tracker back to JSON.
     */
    public String toJson() {
        try {
            JSONObject obj = new JSONObject();

            // packages
            JSONObject pkgs = new JSONObject();
            for (Map.Entry<String, PackageEntry> e : packages.entrySet()) {
                JSONObject peJson = new JSONObject();
                peJson.put("prefixedName", e.getValue().prefixedName);
                JSONArray packsArr = new JSONArray();
                for (PackRecord pr : e.getValue().packs) {
                    JSONObject pJson = new JSONObject();
                    pJson.put("id", pr.id);
                    pJson.put("priority", pr.priority);
                    pJson.put("soloFiles", new JSONArray(pr.soloFiles));
                    JSONObject mf = new JSONObject();
                    for (Map.Entry<String, Integer> mfEntry : pr.mergeFiles.entrySet()) {
                        mf.put(mfEntry.getKey(), mfEntry.getValue());
                    }
                    pJson.put("mergeFiles", mf);
                    packsArr.put(pJson);
                }
                peJson.put("packs", packsArr);
                pkgs.put(e.getKey(), peJson);
            }
            obj.put("packages", pkgs);

            // conflicts
            JSONObject confs = new JSONObject();
            for (Map.Entry<String, Map<String, Conflict>> e : conflicts.entrySet()) {
                JSONObject pkgConfs = new JSONObject();
                for (Map.Entry<String, Conflict> ce : e.getValue().entrySet()) {
                    Conflict c = ce.getValue();
                    JSONObject cJson = new JSONObject();
                    if (c.owner != null) cJson.put("owner", c.owner);
                    JSONArray conts = new JSONArray();
                    for (Contender cont : c.contenders) {
                        JSONObject contJson = new JSONObject();
                        contJson.put("id", cont.id);
                        contJson.put("priority", cont.priority);
                        contJson.put("stashPath", cont.stashPath);
                        conts.put(contJson);
                    }
                    cJson.put("contenders", conts);
                    pkgConfs.put(ce.getKey(), cJson);
                }
                confs.put(e.getKey(), pkgConfs);
            }
            obj.put("conflicts", confs);

            // globalJson
            JSONObject gj = new JSONObject();
            for (Map.Entry<String, GlobalJsonBucket> e : globalJson.entrySet()) {
                JSONObject bucketJson = new JSONObject();
                JSONArray packsArr = new JSONArray();
                for (PackRecord pr : e.getValue().packs) {
                    JSONObject pJson = new JSONObject();
                    pJson.put("id", pr.id);
                    pJson.put("priority", pr.priority);
                    pJson.put("soloFiles", new JSONArray(pr.soloFiles));
                    JSONObject mf = new JSONObject();
                    for (Map.Entry<String, Integer> mfEntry : pr.mergeFiles.entrySet()) {
                        mf.put(mfEntry.getKey(), mfEntry.getValue());
                    }
                    pJson.put("mergeFiles", mf);
                    packsArr.put(pJson);
                }
                bucketJson.put("packs", packsArr);
                gj.put(e.getKey(), bucketJson);
            }
            obj.put("globalJson", gj);

            return obj.toString();
        } catch (org.json.JSONException e) {
            throw new RuntimeException("Failed to serialize PrismTracker to JSON", e);
        }
    }

    /**
     * Finds a pack by ID across all tracked packages and global JSON buckets.
     * Returns info {priority, packages[]} or null if not found.
     */
    public static class InstalledPackInfo {
        public int priority;
        public List<String> packages = new ArrayList<String>();
        public boolean priorityMismatch;
    }

    public InstalledPackInfo findInstalledPack(String packId) {
        InstalledPackInfo info = null;
        for (Map.Entry<String, PackageEntry> e : packages.entrySet()) {
            for (PackRecord pr : e.getValue().packs) {
                if (pr.id.equals(packId)) {
                    if (info == null) {
                        info = new InstalledPackInfo();
                        info.priority = pr.priority;
                    } else if (info.priority != pr.priority) {
                        info.priorityMismatch = true;
                    }
                    info.packages.add(e.getKey());
                }
            }
        }
        // also check global JSON
        for (Map.Entry<String, GlobalJsonBucket> e : globalJson.entrySet()) {
            for (PackRecord pr : e.getValue().packs) {
                if (pr.id.equals(packId)) {
                    if (info == null) {
                        info = new InstalledPackInfo();
                        info.priority = pr.priority;
                    } else if (info.priority != pr.priority) {
                        info.priorityMismatch = true;
                    }
                    info.packages.add(e.getKey());
                }
            }
        }
        return info;
    }

    /**
     * Deep-copies this tracker via JSON round-trip.
     * Used for snapshots before uninstall/reorder.
     */
    public PrismTracker deepCopy() {
        return fromJson(toJson());
    }
}
