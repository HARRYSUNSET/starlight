package com.starlight.app;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import androidx.activity.result.ActivityResult;
import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.ActivityCallback;
import com.getcapacitor.annotation.CapacitorPlugin;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.UUID;

/** Stage locally before opening the system picker. Capacitor persists activity
 * call arguments in the activity Bundle, so those must never contain the text. */
@CapacitorPlugin(name = "StarlightArchive")
public class ArchivePlugin extends Plugin {
    private static final int MAX_CHARS = 200 * 1024 * 1024;
    private static final int MAX_PART = 128 * 1024;
    private static final long MAX_BYTES = 256L * 1024 * 1024;

    private File staged(String token) throws IOException {
        if (token == null || !token.matches("[0-9a-f]{32}")) throw new IOException("临时编号无效");
        return new File(getContext().getCacheDir(), "export-" + token + ".part");
    }

    @Override public void load() {
        File[] old = getContext().getCacheDir().listFiles(f -> f.getName().matches("export-[0-9a-f]{32}\\.part"));
        if (old != null) for (File f : old) {
            if (f.lastModified() < System.currentTimeMillis() - 86400000L) f.delete();
        }
    }

    @PluginMethod
    public void saveBackup(PluginCall call) {
        String text = call.getString("text");
        call.getData().remove("text");
        int total = call.getInt("total", 0);
        int offset = call.getInt("offset", -1);
        long bytes = call.getInt("bytes", 0);
        if (text == null || text.isEmpty() || text.length() > MAX_PART || total > MAX_CHARS ||
            offset < 0 || offset > total - text.length() || bytes < 0 || bytes > MAX_BYTES) {
            call.reject("导出分段不完整或过大，请重新导出或按作品分别导出");
            return;
        }
        File file = null;
        try {
            String token = offset == 0 ? UUID.randomUUID().toString().replace("-", "") : call.getString("token");
            file = staged(token);
            if (offset == 0 && !file.createNewFile()) throw new IOException("无法新建临时文件");
            if (!file.isFile() || file.length() != bytes) throw new IOException("上一个分段未保存");
            byte[] data = text.getBytes(StandardCharsets.UTF_8);
            if (bytes + data.length > MAX_BYTES) throw new IOException("备份超过 256 MB，请按作品导出");
            try (FileOutputStream out = new FileOutputStream(file, true)) {
                out.write(data);
            }
            int size = (int)(bytes + data.length);
            if (file.length() != size) throw new IOException("临时文件写入不完整");
            if (offset + text.length() < total) {
                JSObject next = new JSObject();
                next.put("token", token);
                next.put("bytes", size);
                call.resolve(next);
                return;
            }
            call.getData().put("token", token);
            call.getData().put("bytes", size);
            String name = call.getString("name", "starlight-backup.json");
            String mime = call.getString("mime", "application/json");
            if (!"text/markdown".equals(mime) && !"text/plain".equals(mime)) mime = "application/json";
            Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
            intent.addCategory(Intent.CATEGORY_OPENABLE);
            intent.setType(mime);
            intent.putExtra(Intent.EXTRA_TITLE, name.replaceAll("[\\\\/:*?\"<>|]", "_"));
            startActivityForResult(call, intent, "saveDocument");
        } catch (Exception error) {
            if (file != null) file.delete();
            call.reject("备份准备失败，请检查手机剩余空间。" + error.getMessage(), error);
        }
    }

    @ActivityCallback
    private void saveDocument(PluginCall call, ActivityResult result) {
        if (call == null) return;
        getBridge().execute(() -> {
            File source = null;
            try {
                source = staged(call.getString("token"));
                if (result.getResultCode() != Activity.RESULT_OK || result.getData() == null || result.getData().getData() == null) {
                    call.reject("已取消导出");
                    return;
                }
                int size = call.getInt("bytes", 0);
                if (size <= 0 || !source.isFile() || source.length() != size) {
                    call.reject("临时备份不完整，请保持应用打开并重新导出");
                    return;
                }
                Uri uri = result.getData().getData();
                byte[] buffer = new byte[65536];
                MessageDigest expected = MessageDigest.getInstance("SHA-256");
                try (InputStream in = new FileInputStream(source);
                     OutputStream out = getContext().getContentResolver().openOutputStream(uri, "wt")) {
                    if (out == null) throw new IOException("无法打开目标文件");
                    int n, written = 0;
                    while ((n = in.read(buffer)) != -1) {
                        out.write(buffer, 0, n);
                        expected.update(buffer, 0, n);
                        written += n;
                    }
                    if (written != size) throw new IOException("文件不完整");
                }
                MessageDigest actual = MessageDigest.getInstance("SHA-256");
                try (InputStream input = getContext().getContentResolver().openInputStream(uri)) {
                    if (input == null) throw new IOException("无法重新读取");
                    int n;
                    while ((n = input.read(buffer)) != -1) actual.update(buffer, 0, n);
                } catch (Exception error) {
                    call.reject("文件已写入，但无法回读核对。请换到本机下载目录重试", error);
                    return;
                }
                if (!MessageDigest.isEqual(expected.digest(), actual.digest())) {
                    call.reject("目标文件不完整，请检查剩余空间，换到本机下载目录重新导出");
                    return;
                }
                call.resolve();
            } catch (Exception error) {
                call.reject("备份写入失败，请检查剩余空间并换到下载目录重试", error);
            } finally {
                if (source != null) source.delete();
            }
        });
    }
}
