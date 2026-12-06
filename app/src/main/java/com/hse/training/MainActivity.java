package com.hse.training;

import android.Manifest;
import android.app.Activity;
import android.content.ClipData;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Matrix;
import android.media.ExifInterface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.print.PrintManager;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.util.Base64;
import android.view.View;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;

import androidx.core.content.FileProvider;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

public class MainActivity extends Activity {
    private WebView web;
    private ValueCallback<Uri[]> chooser;
    private Uri camUri;
    private long lastBack = 0;
    private static final int REQ_FILE = 1;
    private static final int REQ_CAM = 2;
    private static final int REQ_PERM = 3;
    private static final int REQ_PICK = 4;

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
        s.setSupportZoom(false);
        s.setBuiltInZoomControls(false);
        s.setDisplayZoomControls(false);
        s.setTextZoom(100);
        web.setOverScrollMode(View.OVER_SCROLL_NEVER);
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
        if (req == REQ_PERM) launchPicker();
    }

    private void launchPicker() {
        Intent[] tries = new Intent[3];
        if (Build.VERSION.SDK_INT >= 33) {
            Intent pi = new Intent(MediaStore.ACTION_PICK_IMAGES);
            pi.putExtra(MediaStore.EXTRA_PICK_IMAGES_MAX, 12);
            tries[0] = pi;
        }
        Intent od = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        od.setType("image/*");
        od.addCategory(Intent.CATEGORY_OPENABLE);
        od.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        tries[1] = od;
        Intent gc = new Intent(Intent.ACTION_GET_CONTENT);
        gc.setType("image/*");
        gc.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        tries[2] = gc;
        Exception last = null;
        for (Intent it : tries) {
            if (it == null) continue;
            try {
                startActivityForResult(it, REQ_PICK);
                return;
            } catch (Exception e) {
                last = e;
            }
        }
        Toast.makeText(this, "باز کردن گالری ممکن نشد: " + last, Toast.LENGTH_LONG).show();
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == REQ_CAM && chooser != null) {
            chooser.onReceiveValue(res == RESULT_OK && camUri != null ? new Uri[]{camUri} : null);
            chooser = null;
        } else if (req == REQ_PICK) {
            if (res != RESULT_OK || data == null) return;
            final List<Uri> list = new ArrayList<>();
            ClipData cd = data.getClipData();
            if (cd != null) {
                for (int i = 0; i < cd.getItemCount(); i++) list.add(cd.getItemAt(i).getUri());
            } else if (data.getData() != null) {
                list.add(data.getData());
            }
            Toast.makeText(this, "در حال پردازش تصویر...", Toast.LENGTH_SHORT).show();
            new Thread(() -> {
                JSONArray arr = new JSONArray();
                String err = "";
                for (Uri u : list) {
                    try {
                        arr.put(processImage(u));
                    } catch (Throwable e) {
                        err = String.valueOf(e);
                    }
                }
                final String js = "window.hseImgs&&window.hseImgs(" + JSONObject.quote(arr.toString()) + "," + JSONObject.quote(err) + ")";
                runOnUiThread(() -> web.evaluateJavascript(js, null));
            }).start();
        } else if (req == REQ_FILE && chooser != null) {
            chooser.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(res, data));
            chooser = null;
        }
    }

    private String displayName(Uri u) {
        String name = "image.jpg";
        try {
            Cursor c = getContentResolver().query(u, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null);
            if (c != null) {
                try {
                    if (c.moveToFirst() && !c.isNull(0)) name = c.getString(0);
                } finally {
                    c.close();
                }
            }
        } catch (Exception e) {
        }
        return name;
    }

    // Reads a picked image, fixes its rotation, shrinks it (max 1280px) and returns it as a JPEG data URL.
    private JSONObject processImage(Uri u) throws Exception {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        InputStream in = getContentResolver().openInputStream(u);
        if (in == null) throw new Exception("open");
        BitmapFactory.decodeStream(in, null, o);
        in.close();
        int max = Math.max(o.outWidth, o.outHeight);
        int ss = 1;
        while (max / (ss * 2) >= 1280) ss *= 2;
        o = new BitmapFactory.Options();
        o.inSampleSize = ss;
        in = getContentResolver().openInputStream(u);
        if (in == null) throw new Exception("open");
        Bitmap bm = BitmapFactory.decodeStream(in, null, o);
        in.close();
        if (bm == null) throw new Exception("decode");
        int deg = 0;
        try {
            in = getContentResolver().openInputStream(u);
            if (in != null) {
                int ori = new ExifInterface(in).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1);
                in.close();
                if (ori == 6) deg = 90;
                else if (ori == 3) deg = 180;
                else if (ori == 8) deg = 270;
            }
        } catch (Exception e) {
        }
        float k = Math.min(1f, 1280f / Math.max(bm.getWidth(), bm.getHeight()));
        Matrix m = new Matrix();
        m.postScale(k, k);
        if (deg != 0) m.postRotate(deg);
        Bitmap r = Bitmap.createBitmap(bm, 0, 0, bm.getWidth(), bm.getHeight(), m, true);
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        r.compress(Bitmap.CompressFormat.JPEG, 72, bo);
        JSONObject j = new JSONObject();
        j.put("name", displayName(u));
        j.put("d", "data:image/jpeg;base64," + Base64.encodeToString(bo.toByteArray(), Base64.NO_WRAP));
        return j;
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
        public void pickGallery() {
            runOnUiThread(() -> {
                SharedPreferences sp = getSharedPreferences("hse", MODE_PRIVATE);
                if (!hasMediaPerm() && !sp.getBoolean("asked", false)) {
                    sp.edit().putBoolean("asked", true).apply();
                    requestPermissions(new String[]{mediaPerm()}, REQ_PERM);
                } else {
                    launchPicker();
                }
            });
        }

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
