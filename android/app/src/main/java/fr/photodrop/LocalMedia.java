package fr.photodrop;

import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import org.json.JSONObject;

final class LocalMedia {
    record Prepared(Uri uri, String name, long size, long modified, String hash) {
        JSONObject manifest() throws Exception {
            return new JSONObject().put("name", name).put("size", size).put("modified", modified).put("hash", hash);
        }
    }

    static Prepared prepare(Context context, Uri uri, AtomicBoolean paused) throws Exception {
        ContentResolver resolver = context.getContentResolver();
        String name = "fichier";
        long modified = 0;
        try (Cursor cursor = resolver.query(uri, null, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                int column = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (column >= 0 && !cursor.isNull(column)) name = cursor.getString(column);
                column = cursor.getColumnIndex(MediaStore.MediaColumns.DATE_MODIFIED);
                if (column >= 0 && !cursor.isNull(column)) modified = cursor.getLong(column) * 1000;
                else {
                    column = cursor.getColumnIndex(android.provider.DocumentsContract.Document.COLUMN_LAST_MODIFIED);
                    if (column >= 0 && !cursor.isNull(column)) modified = cursor.getLong(column);
                }
            }
        }
        Uri source = original(context, uri);
        MessageDigest sha = MessageDigest.getInstance("SHA-256");
        long count = 0;
        try (InputStream input = open(resolver, source)) {
            byte[] buffer = new byte[128 * 1024];
            for (int n; (n = input.read(buffer)) != -1;) {
                if (paused.get()) throw new IOException("Transfert en pause.");
                count += n;
                if (count > (1L << 40)) throw new IOException("Fichier trop volumineux.");
                sha.update(buffer, 0, n);
            }
        } catch (SecurityException removed) {
            throw new IOException("Android a retiré l’accès à ce fichier. Sélectionne-le à nouveau.", removed);
        }
        return new Prepared(source, name, count, Math.max(0, modified), Protocol.hex(sha.digest()));
    }

    static Uri original(Context context, Uri uri) {
        if ("media".equals(uri.getAuthority())
            && !uri.getPathSegments().isEmpty()
            && !uri.getPathSegments().get(0).startsWith("picker")
            && context.checkSelfPermission("android.permission.ACCESS_MEDIA_LOCATION") == android.content.pm.PackageManager.PERMISSION_GRANTED) {
            String type = context.getContentResolver().getType(uri);
            if (type != null && (type.startsWith("image/") || type.startsWith("video/"))) return MediaStore.setRequireOriginal(uri);
        }
        return uri;
    }

    static InputStream open(ContentResolver resolver, Uri uri) throws IOException {
        InputStream input = resolver.openInputStream(uri);
        if (input == null) throw new IOException("Un fichier sélectionné est indisponible.");
        return input;
    }

    static Map<String, List<Uri>> albums(ContentResolver resolver) {
        Map<String, List<Uri>> albums = new LinkedHashMap<>();
        queryAlbums(resolver, MediaStore.Images.Media.EXTERNAL_CONTENT_URI, albums);
        queryAlbums(resolver, MediaStore.Video.Media.EXTERNAL_CONTENT_URI, albums);
        return albums;
    }

    private static void queryAlbums(ContentResolver resolver, Uri uri, Map<String, List<Uri>> albums) {
        String[] columns = {"_id", "bucket_display_name", "bucket_id", "volume_name"};
        try (Cursor cursor = resolver.query(uri, columns, null, null, "date_added DESC")) {
            if (cursor == null) return;
            while (cursor.moveToNext()) {
                String label = cursor.isNull(1) ? "Sans album" : cursor.getString(1);
                String key = label + "\n" + cursor.getString(2) + "\n" + cursor.getString(3);
                albums.computeIfAbsent(key, ignored -> new ArrayList<>()).add(ContentUris.withAppendedId(uri, cursor.getLong(0)));
            }
        } catch (SecurityException ignored) { /* Partial photo access is valid. */ }
    }
}
