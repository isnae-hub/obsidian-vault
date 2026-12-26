package com.soundcutter;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.net.Uri;
import android.os.Environment;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;
import android.provider.MediaStore;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** 저장 폴더. 사용자가 고른 폴더(SAF) 또는 기본 폴더(음악/SoundCutter). */
final class Store {
    static final class Item {
        Uri uri;
        String name;
        long size, modified;
        String title() { return name.replaceFirst("(?i)\\.mp3$", ""); }
    }

    private static final String DEFAULT_PATH = "Music/SoundCutter/";
    private final Context context;
    private final ContentResolver resolver;
    private final SharedPreferences prefs;

    Store(Context c) {
        context = c.getApplicationContext();
        resolver = context.getContentResolver();
        prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE);
    }

    int kbps() { return prefs.getInt("kbps", 192); }
    void setKbps(int k) { prefs.edit().putInt("kbps", k).apply(); }

    boolean mic() { return prefs.getBoolean("mic", false); }
    void setMic(boolean on) { prefs.edit().putBoolean("mic", on).apply(); }

    int quietSeconds() { return prefs.getInt("quiet", 10); }
    void setQuietSeconds(int s) { prefs.edit().putInt("quiet", s).apply(); }

    /** 파일 이름으로 쓸 수 없는 글자를 바꾸고 길이를 제한한다. */
    static String safeName(String title) {
        String s = title.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_").trim();
        if (s.length() > 70) s = s.substring(0, Character.isHighSurrogate(s.charAt(69)) ? 69 : 70).trim();
        return s;
    }

    private Uri tree() {
        String s = prefs.getString("tree", null);
        return s == null ? null : Uri.parse(s);
    }

    boolean isCustomFolder() { return tree() != null; }

    void setFolder(Uri tree) {
        int flags = Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION;
        if (tree != null) resolver.takePersistableUriPermission(tree, flags);
        prefs.edit().putString("tree", tree == null ? null : tree.toString()).apply();
    }

    String folderName() {
        Uri t = tree();
        if (t == null) return "내장 메모리 / Music / SoundCutter";
        String[] id = DocumentsContract.getTreeDocumentId(t).split(":", 2);
        String path = id.length > 1 ? id[1] : "";
        String root = id[0].equals("primary") ? "내장 메모리" : id[0].equals("home") ? "내장 메모리 / Documents" : "SD 카드";
        return path.isEmpty() ? root : root + " / " + path.replace("/", " / ");
    }

    private Uri folderDocument() {
        return DocumentsContract.buildDocumentUriUsingTree(tree(), DocumentsContract.getTreeDocumentId(tree()));
    }

    /** 최신순. 폴더가 지워졌거나 SD 카드가 빠졌으면 IOException. */
    List<Item> list() throws IOException {
        List<Item> items = new ArrayList<>();
        Uri tree = tree();
        try (Cursor c = tree != null
                ? resolver.query(DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree)),
                    new String[]{Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED},
                    null, null, null)
                : resolver.query(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                    new String[]{MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.SIZE, MediaStore.MediaColumns.DATE_MODIFIED},
                    MediaStore.MediaColumns.RELATIVE_PATH + "=?", new String[]{DEFAULT_PATH}, null)) {
            if (c == null) throw new IOException("폴더를 열 수 없습니다");
            while (c.moveToNext()) {
                Item i = new Item();
                i.name = c.getString(1);
                if (i.name == null || !i.name.toLowerCase(Locale.ROOT).endsWith(".mp3")) continue;
                i.size = c.getLong(2);
                i.modified = c.getLong(3) * (tree != null ? 1 : 1000);
                i.uri = tree != null ? DocumentsContract.buildDocumentUriUsingTree(tree, c.getString(0))
                        : Uri.withAppendedPath(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, c.getString(0));
                items.add(i);
            }
        } catch (RuntimeException e) {
            throw new IOException("폴더를 열 수 없습니다", e);
        }
        items.sort((a, b) -> Long.compare(b.modified, a.modified));
        return items;
    }

    /** 저장 폴더에 넣는다. 고른 폴더를 못 쓰면 기본 폴더에 저장하고 false. */
    boolean save(File mp3, String title) throws IOException {
        String name = safeName(title) + ".mp3";
        if (tree() != null) {
            Uri doc = null;
            try {
                doc = DocumentsContract.createDocument(resolver, folderDocument(), "audio/mpeg", name);
                if (doc == null) throw new IOException();
                copyTo(mp3, doc);
                return true;
            } catch (IOException | RuntimeException e) {
                if (doc != null) try { DocumentsContract.deleteDocument(resolver, doc); } catch (Exception ignored) { }
            }
        }
        ContentValues v = new ContentValues();
        v.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
        v.put(MediaStore.MediaColumns.MIME_TYPE, "audio/mpeg");
        v.put(MediaStore.MediaColumns.RELATIVE_PATH, DEFAULT_PATH);
        v.put(MediaStore.MediaColumns.IS_PENDING, 1);
        Uri uri = resolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, v);
        if (uri == null) throw new IOException("파일을 만들 수 없습니다");
        try {
            copyTo(mp3, uri);
        } catch (IOException e) {
            resolver.delete(uri, null, null);
            throw e;
        }
        v.clear();
        v.put(MediaStore.MediaColumns.IS_PENDING, 0);
        resolver.update(uri, v, null, null);
        return tree() == null;
    }

    void rename(Item i, String title) throws IOException {
        String name = safeName(title) + ".mp3";
        try {
            if (tree() != null) {
                DocumentsContract.renameDocument(resolver, i.uri, name);
            } else {
                ContentValues v = new ContentValues();
                v.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
                if (resolver.update(i.uri, v, null, null) == 0) throw new IOException("파일이 없습니다");
            }
        } catch (RuntimeException e) {
            throw new IOException("같은 이름이 있거나 바꿀 수 없는 파일입니다", e);
        }
    }

    void delete(Item i) throws IOException {
        try {
            if (tree() != null ? !DocumentsContract.deleteDocument(resolver, i.uri) : resolver.delete(i.uri, null, null) == 0)
                throw new IOException("삭제하지 못했습니다");
        } catch (RuntimeException e) {
            throw new IOException("삭제하지 못했습니다", e);
        }
    }

    File copyToCache(Uri uri, String folder, String name) throws IOException {
        File dir = new File(context.getCacheDir(), folder);
        File[] old = dir.listFiles();
        if (old != null) for (File f : old) f.delete();
        dir.mkdirs();
        File out = new File(dir, name);
        try (InputStream in = resolver.openInputStream(uri); OutputStream o = new FileOutputStream(out)) {
            if (in == null) throw new FileNotFoundException("파일이 없습니다");
            copy(in, o);
        }
        return out;
    }

    private void copyTo(File src, Uri dst) throws IOException {
        try (InputStream in = new FileInputStream(src); OutputStream out = resolver.openOutputStream(dst, "w")) {
            if (out == null) throw new IOException("파일을 쓸 수 없습니다");
            copy(in, out);
        }
    }

    private static void copy(InputStream in, OutputStream out) throws IOException {
        byte[] buf = new byte[1 << 16];
        for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
    }

    static File pendingFolder(Context c) {
        File d = new File(c.getFilesDir(), "pending");
        d.mkdirs();
        return d;
    }

    /** 녹음 중 꺼져서 남은 파일과 1.0 버전의 WAV 녹음을 저장 폴더로 옮긴다. 옮긴 개수를 돌려준다. */
    int recover() throws IOException {
        int moved = 0;
        File[] left = pendingFolder(context).listFiles();
        if (left != null) for (File f : left) {
            if (f.length() > 0) { save(f, f.getName().replaceFirst("\\.mp3$", "")); moved++; }
            f.delete();
        }
        File old = context.getExternalFilesDir(Environment.DIRECTORY_MUSIC);
        File[] wavs = old == null ? null : old.listFiles((d, n) -> n.endsWith(".wav"));
        if (wavs != null) for (File wav : wavs) {
            File mp3 = new File(context.getCacheDir(), "convert.mp3");
            encodeOldWav(wav, mp3);
            save(mp3, wav.getName().replaceFirst("\\.wav$", ""));
            mp3.delete();
            wav.delete();
            moved++;
        }
        return moved;
    }

    /** 1.0이 만든 WAV: 헤더 44바이트, 44.1kHz 16bit 스테레오. */
    private void encodeOldWav(File wav, File mp3) throws IOException {
        long h = Lame.open(44100, kbps());
        byte[] in = new byte[4 * 4096], out = new byte[16384];
        short[] pcm = new short[in.length / 2];
        try (java.io.DataInputStream i = new java.io.DataInputStream(new java.io.BufferedInputStream(new FileInputStream(wav)));
             OutputStream o = new FileOutputStream(mp3)) {
            i.skipBytes(44);
            for (long left = Math.max(0, wav.length() - 44) / 4 * 4; left > 0; ) {
                int n = (int) Math.min(in.length, left);
                i.readFully(in, 0, n);
                left -= n;
                java.nio.ByteBuffer.wrap(in, 0, n).order(java.nio.ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(pcm, 0, n / 2);
                o.write(out, 0, Math.max(0, Lame.encode(h, pcm, n / 4, out)));
            }
            o.write(out, 0, Math.max(0, Lame.flush(h, out)));
        } finally {
            Lame.close(h);
        }
    }
}
