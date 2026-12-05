package com.hse.training;

import android.Manifest;
import android.app.Activity;
import android.content.ClipData;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.print.PrintManager;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.util.Base64;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;

import androidx.core.content.FileProvider;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;

public class MainActivity extends Activity {
    private WebView web;
    private ValueCallback<Uri[]> chooser;
    private Intent pendingGallery;
    private Uri camUri;
    private long lastBack = 0;
    private static final int REQ_FILE = 1;
    private static final int REQ_CAM = 2;
    private static final int REQ_PERM = 3;
    private static final int REQ_GAL = 4;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        deleteRec(new File(getCacheDir(), "out"));
        web = new WebView(this);
        web.setBackgroundColor(0xFFFFF8DC);
        setContentView(web);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                Uri u = r.getUrl();
                if ("file".equals(u.getScheme())) return false;
                try {
                    startActivity(new Intent("mailto".equals(u.getScheme()) ? Intent.ACTION_SENDTO : Intent.ACTION_VIEW, u));
                } catch (Exception e) {
                }
                return true;
            }
        });
        web.addJavascriptInterface(new Bridge(), "AB");
        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onShowFileChooser(WebView v, ValueCallback<Uri[]> cb, FileChooserParams p) {
                if (chooser != null) chooser.onReceiveValue(null);
                chooser = cb;
                try {
                    String[] acc = p.getAcceptTypes();
                    boolean img = acc != null && acc.length > 0 && acc[0] != null && acc[0].startsWith("image");
                    if (p.isCaptureEnabled()) {
                        File dir = new File(getCacheDir(), "out");
                        dir.mkdirs();
                        File f = new File(dir, "cap_" + System.currentTimeMillis() + ".jpg");
                        camUri = FileProvider.getUriForFile(MainActivity.this, getPackageName() + ".fileprovider", f);
                        Intent ci = new Intent(MediaStore.ACTION_IMAGE_CAPTURE);
                        ci.putExtra(MediaStore.EXTRA_OUTPUT, camUri);
                        ci.setClipData(ClipData.newRawUri("", camUri));
                        ci.addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION | Intent.FLAG_GRANT_READ_URI_PERMISSION);
                        startActivityForResult(ci, REQ_CAM);
                    } else if (img) {
                        Intent gi = new Intent(Intent.ACTION_GET_CONTENT);
                        gi.setType("image/*");
                        gi.addCategory(Intent.CATEGORY_OPENABLE);
                        gi.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, p.getMode() == FileChooserParams.MODE_OPEN_MULTIPLE);
                        pendingGallery = gi;
                        SharedPreferences sp = getSharedPreferences("hse", MODE_PRIVATE);
                        if (!hasMediaPerm() && !sp.getBoolean("asked", false)) {
                            sp.edit().putBoolean("asked", true).apply();
                            requestPermissions(new String[]{mediaPerm()}, REQ_PERM);
                        } else {
                            startActivityForResult(gi, REQ_GAL);
                        }
                    } else {
                        startActivityForResult(p.createIntent(), REQ_FILE);
                    }
                } catch (Exception e) {
                    chooser = null;
                    return false;
                }
                return true;
            }
        });
        web.loadUrl("file:///android_asset/index.html");
    }

    private String mediaPerm() {
        return Build.VERSION.SDK_INT >= 33 ? Manifest.permission.READ_MEDIA_IMAGES : Manifest.permission.READ_EXTERNAL_STORAGE;
    }

    private boolean hasMediaPerm() {
        return checkSelfPermission(mediaPerm()) == PackageManager.PERMISSION_GRANTED;
    }

    @Override
    public void onRequestPermissionsResult(int req, String[] perms, int[] res) {
        super.onRequestPermissionsResult(req, perms, res);
        if (req != REQ_PERM) return;
        Intent gi = pendingGallery;
        pendingGallery = null;
        if (chooser == null || gi == null) return;
        try {
            startActivityForResult(gi, REQ_GAL);
        } catch (Exception e) {
            chooser.onReceiveValue(null);
            chooser = null;
        }
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == REQ_CAM && chooser != null) {
            chooser.onReceiveValue(res == RESULT_OK && camUri != null ? new Uri[]{camUri} : null);
            chooser = null;
        } else if (req == REQ_GAL && chooser != null) {
            final ValueCallback<Uri[]> cb = chooser;
            chooser = null;
            final Uri[] uris = res == RESULT_OK ? WebChromeClient.FileChooserParams.parseResult(res, data) : null;
            if (uris == null || uris.length == 0) {
                cb.onReceiveValue(null);
                return;
            }
            new Thread(() -> {
                final Uri[] out = new Uri[uris.length];
                for (int i = 0; i < uris.length; i++) out[i] = copyIn(uris[i]);
                runOnUiThread(() -> cb.onReceiveValue(out));
            }).start();
        } else if (req == REQ_FILE && chooser != null) {
            chooser.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(res, data));
            chooser = null;
        }
    }

    // Copies a picked image into the app's own cache so the WebView can read it without any storage permission.
    private Uri copyIn(Uri u) {
        try {
            String name = "img.jpg";
            Cursor c = getContentResolver().query(u, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null);
            if (c != null) {
                try {
                    if (c.moveToFirst() && !c.isNull(0)) name = c.getString(0);
                } finally {
                    c.close();
                }
            }
            name = name.replaceAll("[^\\p{L}\\p{N}._-]", "_");
            File dir = new File(getCacheDir(), "out/pick" + System.nanoTime());
            dir.mkdirs();
            File f = new File(dir, name);
            InputStream in = getContentResolver().openInputStream(u);
            if (in == null) return u;
            FileOutputStream o = new FileOutputStream(f);
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) o.write(buf, 0, n);
            in.close();
            o.close();
            return FileProvider.getUriForFile(this, getPackageName() + ".fileprovider", f);
        } catch (Exception e) {
            return u;
        }
    }

    private void deleteRec(File f) {
        try {
            File[] k = f.listFiles();
            if (k != null) for (File x : k) deleteRec(x);
            f.delete();
        } catch (Exception e) {
        }
    }

    @Override
    public void onBackPressed() {
        web.evaluateJavascript("window.hseBack?window.hseBack():false", v -> {
            if ("true".equals(v)) return;
            long n = System.currentTimeMillis();
            if (n - lastBack < 2000) {
                finish();
            } else {
                lastBack = n;
                Toast.makeText(MainActivity.this, "برای خروج ۲ بار روی کلید عقب لمس کنید", Toast.LENGTH_SHORT).show();
            }
        });
    }

    private File imgFile(String id) {
        File dir = new File(getFilesDir(), "img");
        dir.mkdirs();
        return new File(dir, id.replaceAll("[^A-Za-z0-9_-]", "") + ".jpg");
    }

    private class Bridge {
        @JavascriptInterface
        public boolean imgPut(String id, String dataUrl) {
            try {
                String b = dataUrl.substring(dataUrl.indexOf(',') + 1);
                byte[] d = Base64.decode(b, Base64.DEFAULT);
                FileOutputStream o = new FileOutputStream(imgFile(id));
                o.write(d);
                o.close();
                return true;
            } catch (Exception e) {
                return false;
            }
        }

        @JavascriptInterface
        public String imgGet(String id) {
            try {
                File f = imgFile(id);
                if (!f.exists()) return "";
                FileInputStream in = new FileInputStream(f);
                ByteArrayOutputStream bo = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
                in.close();
                return "data:image/jpeg;base64," + Base64.encodeToString(bo.toByteArray(), Base64.NO_WRAP);
            } catch (Exception e) {
                return "";
            }
        }

        @JavascriptInterface
        public void imgDel(String id) {
            try {
                imgFile(id).delete();
            } catch (Exception e) {
            }
        }

        @JavascriptInterface
        public void save(String name, String b64) {
            try {
                byte[] d = Base64.decode(b64, Base64.DEFAULT);
                File dir = new File(getCacheDir(), "out");
                dir.mkdirs();
                File f = new File(dir, name);
                FileOutputStream o = new FileOutputStream(f);
                o.write(d);
                o.close();
                final Uri u = FileProvider.getUriForFile(MainActivity.this, getPackageName() + ".fileprovider", f);
                runOnUiThread(() -> {
                    Intent i = new Intent(Intent.ACTION_SEND);
                    i.setType(name.endsWith(".zip") ? "application/zip" : "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");
                    i.putExtra(Intent.EXTRA_STREAM, u);
                    i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    startActivity(Intent.createChooser(i, "ذخیره یا ارسال فایل"));
                });
            } catch (Exception e) {
                e.printStackTrace();
            }
        }

        @JavascriptInterface
        public void print() {
            runOnUiThread(() -> {
                PrintManager pm = (PrintManager) getSystemService(PRINT_SERVICE);
                pm.print("HSE-Report", web.createPrintDocumentAdapter("HSE-Report"), null);
            });
        }
    }
}
