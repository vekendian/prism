package org.vekendian;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashMap;
import java.util.zip.Deflater;
import java.util.zip.Inflater;

public class Crypto {

    // 2-arg overload for luajava calls that don't pass 'pretty'
    public static HashMap<String,Object> decrypt(String inputPath, String outputPath) {
        return decrypt(inputPath, outputPath, false);
    }


    private static final byte[] NEW_KEY = {
        (byte)0xCD,(byte)0xBE,(byte)0xCD,0x72,0x30,(byte)0x85,0x65,0x19,
        0x56,(byte)0x9C,(byte)0x9A,(byte)0x92,0x2E,0x2D,(byte)0xD9,0x3C,
        0x7D,(byte)0xB0,(byte)0x81,0x78,0x79,0x15,(byte)0xB7,0x4E,
        (byte)0xBA,0x43,(byte)0xBA,(byte)0x9C,(byte)0xD3,(byte)0x80,(byte)0xD2,0x7C
    };

    private static final byte[] BIN_KEY = {
        (byte)0xF6,0x03,0x4B,0x3C,0x3E,0x0E,0x5F,(byte)0x87,
        (byte)0xE8,0x54,(byte)0xC3,0x15,0x7F,0x7F,0x24,(byte)0x83,
        0x7D,(byte)0xE1,0x28,(byte)0xA6,0x70,0x75,(byte)0xF0,(byte)0xE9,
        0x62,0x5B,(byte)0xFA,0x41,(byte)0xEA,0x4F,(byte)0x8F,(byte)0x95
    };

    private static final byte[] COMPRESSION_MAGIC = {
        (byte)0x98,(byte)0x98,(byte)0x99,(byte)0x99,
        (byte)0x99,(byte)0x99,(byte)0x99,(byte)0x99
    };

    private static final byte[] GAMESTATUS_MAGIC = {0x0A,0x24};

    // ============================================================
    // DECRYPT
    // ============================================================

    public static HashMap<String,Object> decrypt(String inputPath,
                                                 String outputPath,
                                                 boolean pretty) {
        try {
            byte[] fileData = readFile(inputPath);
            if (fileData == null || fileData.length < 136) return null;

            boolean isGamestatus = inputPath.toLowerCase().endsWith(".bin")
                && inputPath.toLowerCase().contains("gamestatus");

            byte[] key = isGamestatus ? BIN_KEY : NEW_KEY;

            byte[] headerBytes = Arrays.copyOfRange(fileData,0,136);
            byte[] ciphertext = Arrays.copyOfRange(fileData,136,fileData.length);

            for (int i=0;i<=136-16;i++) {

                byte[] iv = Arrays.copyOfRange(headerBytes,i,i+16);

                try {
                    Cipher cipher = Cipher.getInstance("AES/CBC/PKCS5Padding");
                    cipher.init(Cipher.DECRYPT_MODE,
                                new SecretKeySpec(key,"AES"),
                                new IvParameterSpec(iv));

                    byte[] decrypted = cipher.doFinal(ciphertext);

                    boolean found = false;
                    byte[] finalData = decrypted;
                    boolean compressed = false;

                    if (isGamestatus) {

                        if (startsWith(decrypted,GAMESTATUS_MAGIC))
                            found = true;

                    } else {

                        if (startsWith(decrypted,COMPRESSION_MAGIC)) {

                            byte[] raw = zlibDecompress(
                                Arrays.copyOfRange(decrypted,8,decrypted.length)
                            );

                            if (raw != null && looksLikeJson(raw)) {
                                finalData = raw;
                                compressed = true;
                                found = true;
                            }

                        } else if (looksLikeJson(decrypted)) {
                            found = true;
                        }
                    }

                    if (found) {
                        
                        if (!isGamestatus && pretty && looksLikeJson(finalData)) {
                            try {
                                String json = new String(finalData, StandardCharsets.UTF_8);
                                org.json.JSONObject obj = new org.json.JSONObject(json);
                                String formatted = obj.toString(4); // 4-space indent
                                finalData = formatted.getBytes(StandardCharsets.UTF_8);
                            } catch (Exception ignored) {}
                        }

                        writeFile(outputPath,finalData);

                        HashMap<String,Object> meta = new HashMap<String,Object>();
                        meta.put("iv_pos", Integer.valueOf(i));
                        meta.put("iv", iv);
                        meta.put("key", key);
                        meta.put("header_bytes", headerBytes);
                        meta.put("compressed", Boolean.valueOf(compressed));
                        meta.put("gamestatus", Boolean.valueOf(isGamestatus));

                        return meta;
                    }

                } catch (Exception ignored){}
            }

        } catch (Exception e){ e.printStackTrace(); }

        return null;
    }

    // ============================================================
    // ENCRYPT
    // ============================================================

    public static boolean encrypt(String inputPath, String outputPath,
                                  HashMap<String,Object> meta) {

        try {
            byte[] plainText = readFile(inputPath);

            boolean compressed = ((Boolean)meta.get("compressed")).booleanValue();
            byte[] header = ((byte[])meta.get("header_bytes")).clone();
            byte[] iv = (byte[])meta.get("iv");
            byte[] key = (byte[])meta.get("key");
            int ivPos = ((Integer)meta.get("iv_pos")).intValue();

            byte[] payload;

            if (compressed) {

                byte[] zlib = zlibCompress(plainText);
                if (zlib == null) return false;

                payload = new byte[COMPRESSION_MAGIC.length + zlib.length];

                System.arraycopy(COMPRESSION_MAGIC,0,payload,0,8);
                System.arraycopy(zlib,0,payload,8,zlib.length);

            } else {
                payload = plainText;
            }

            Cipher cipher = Cipher.getInstance("AES/CBC/PKCS5Padding");
            cipher.init(Cipher.ENCRYPT_MODE,
                        new SecretKeySpec(key,"AES"),
                        new IvParameterSpec(iv));

            byte[] ciphertext = cipher.doFinal(payload);

            System.arraycopy(iv,0,header,ivPos,16);

            byte[] out = new byte[header.length + ciphertext.length];

            System.arraycopy(header,0,out,0,header.length);
            System.arraycopy(ciphertext,0,out,header.length,ciphertext.length);

            writeFile(outputPath,out);
            return true;

        } catch (Exception e){
            e.printStackTrace();
            return false;
        }
    }

    // ============================================================
    // ZLIB (Python compatible)
    // ============================================================

    private static byte[] zlibCompress(byte[] data){
        try{
            Deflater def = new Deflater(6,false);
            def.setInput(data);
            def.finish();

            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];

            while(!def.finished()){
                int count = def.deflate(buf);
                bos.write(buf,0,count);
            }

            def.end();
            return bos.toByteArray();

        }catch(Exception e){
            return null;
        }
    }

    private static byte[] zlibDecompress(byte[] data){
        try{
            Inflater inf = new Inflater(false);
            inf.setInput(data);

            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];

            while(!inf.finished()){
                int count = inf.inflate(buf);

                if(count==0){
                    if(inf.needsInput() || inf.needsDictionary())
                        return null;
                } else {
                    bos.write(buf,0,count);
                }
            }

            inf.end();
            return bos.toByteArray();

        }catch(Exception e){
            return null;
        }
    }

    // ============================================================
    // HELPERS
    // ============================================================

    private static boolean looksLikeJson(byte[] data){
        if(data==null || data.length<4) return false;
        if(data[0] != '{') return false;
        try{
            String s = new String(data, StandardCharsets.UTF_8);
            new org.json.JSONObject(s);
            return true;
        }catch(Exception e){
            return false;
        }
    }

    private static boolean startsWith(byte[] data, byte[] magic){
        if(data.length < magic.length) return false;
        for(int i=0;i<magic.length;i++)
            if(data[i]!=magic[i]) return false;
        return true;
    }

    private static byte[] readFile(String p){
        try{
            File f = new File(p);
            byte[] b = new byte[(int)f.length()];
            FileInputStream in = new FileInputStream(f);
            in.read(b);
            in.close();
            return b;
        }catch(Exception e){
            return null;
        }
    }

    private static void writeFile(String p, byte[] b){
        try{
            FileOutputStream out = new FileOutputStream(p);
            out.write(b);
            out.close();
        }catch(Exception ignored){}
    }
}
