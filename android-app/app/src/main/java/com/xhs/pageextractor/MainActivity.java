package com.xhs.pageextractor;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.MediaStore;
import android.util.Base64;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Iterator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class MainActivity extends Activity {
    private static final int FILE_CHOOSER_RESULT_CODE = 1001;
    private WebView webView;
    private ValueCallback<Uri[]> filePathCallback;
    private boolean pageLoaded = false;
    private Intent pendingIntent = null;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        webView = new WebView(this);
        setContentView(webView);

        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setAllowFileAccess(true);
        settings.setAllowContentAccess(true);
        settings.setAllowFileAccessFromFileURLs(true);
        settings.setAllowUniversalAccessFromFileURLs(true);
        settings.setMediaPlaybackRequiresUserGesture(false);

        webView.addJavascriptInterface(new AndroidBridge(), "AndroidBridge");

        webView.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageFinished(WebView view, String url) {
                super.onPageFinished(view, url);
                pageLoaded = true;
                if (pendingIntent != null) {
                    handleIncomingShareIntent(pendingIntent);
                    pendingIntent = null;
                }
            }
        });

        webView.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onShowFileChooser(
                    WebView webView,
                    ValueCallback<Uri[]> filePathCallback,
                    FileChooserParams fileChooserParams
            ) {
                if (MainActivity.this.filePathCallback != null) {
                    MainActivity.this.filePathCallback.onReceiveValue(null);
                }
                MainActivity.this.filePathCallback = filePathCallback;

                Intent intent = new Intent(Intent.ACTION_GET_CONTENT);
                intent.addCategory(Intent.CATEGORY_OPENABLE);
                intent.setType("video/*");
                startActivityForResult(Intent.createChooser(intent, "选择翻页视频或录屏"), FILE_CHOOSER_RESULT_CODE);
                return true;
            }
        });

        pendingIntent = getIntent();
        webView.loadUrl("file:///android_asset/index.html");
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (pageLoaded) {
            handleIncomingShareIntent(intent);
        } else {
            pendingIntent = intent;
        }
    }

    private void handleIncomingShareIntent(Intent intent) {
        if (intent == null) return;
        String action = intent.getAction();
        String type = intent.getType();
        if (!Intent.ACTION_SEND.equals(action) || type == null) return;

        if ("text/plain".equals(type)) {
            final String sharedText = intent.getStringExtra(Intent.EXTRA_TEXT);
            if (sharedText != null && !sharedText.isEmpty()) {
                final String escaped = JSONObject.quote(sharedText);
                webView.post(() -> webView.evaluateJavascript("window.onReceiveSharedText(" + escaped + ");", null));
            }
        } else if (type.startsWith("video/")) {
            Uri videoUri = intent.getParcelableExtra(Intent.EXTRA_STREAM);
            if (videoUri != null) {
                try {
                    File cacheFile = new File(getCacheDir(), "shared_video.mp4");
                    try (InputStream in = getContentResolver().openInputStream(videoUri);
                         FileOutputStream out = new FileOutputStream(cacheFile)) {
                        byte[] buf = new byte[65536];
                        int len;
                        while ((len = in.read(buf)) > 0) {
                            out.write(buf, 0, len);
                        }
                    }
                    final String fileUrl = "file://" + cacheFile.getAbsolutePath();
                    webView.post(() -> webView.evaluateJavascript(
                            "window.onReceiveSharedVideo(" + JSONObject.quote(fileUrl) + ", '手机分享视频');",
                            null
                    ));
                } catch (Exception ignored) {}
            }
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        if (requestCode == FILE_CHOOSER_RESULT_CODE) {
            if (filePathCallback == null) return;
            Uri[] results = null;
            if (resultCode == Activity.RESULT_OK && data != null) {
                String dataString = data.getDataString();
                if (dataString != null) {
                    results = new Uri[]{Uri.parse(dataString)};
                }
            }
            filePathCallback.onReceiveValue(results);
            filePathCallback = null;
        } else {
            super.onActivityResult(requestCode, resultCode, data);
        }
    }

    public class AndroidBridge {
        @JavascriptInterface
        public String getClipboardText() {
            try {
                ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm != null && cm.hasPrimaryClip()) {
                    ClipData clip = cm.getPrimaryClip();
                    if (clip != null && clip.getItemCount() > 0) {
                        CharSequence text = clip.getItemAt(0).coerceToText(MainActivity.this);
                        return text != null ? text.toString() : "";
                    }
                }
            } catch (Exception ignored) {}
            return "";
        }

        @JavascriptInterface
        public boolean saveImageToGallery(String dataUrl, String fileName, String folderName) {
            try {
                int comma = dataUrl.indexOf(',');
                String base64 = comma >= 0 ? dataUrl.substring(comma + 1) : dataUrl;
                byte[] bytes = Base64.decode(base64, Base64.DEFAULT);

                boolean isJpg = fileName.toLowerCase().endsWith(".jpg") || fileName.toLowerCase().endsWith(".jpeg");
                String mime = isJpg ? "image/jpeg" : "image/png";
                String cleanFolder = (folderName == null || folderName.trim().isEmpty())
                        ? "小红书翻页图集"
                        : folderName.replaceAll("[\\\\/:*?\"<>|]", "_");

                ContentResolver resolver = getContentResolver();
                ContentValues values = new ContentValues();
                values.put(MediaStore.Images.Media.DISPLAY_NAME, fileName);
                values.put(MediaStore.Images.Media.MIME_TYPE, mime);
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    values.put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/小红书扒图/" + cleanFolder);
                }

                Uri uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values);
                if (uri != null) {
                    try (OutputStream out = resolver.openOutputStream(uri)) {
                        if (out != null) {
                            out.write(bytes);
                            out.flush();
                            return true;
                        }
                    }
                }
            } catch (Exception e) {
                e.printStackTrace();
            }
            return false;
        }

        private String fetchHtmlString(String urlStr, String ua, String cookie) {
            try {
                HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
                conn.setInstanceFollowRedirects(true);
                conn.setConnectTimeout(15000);
                conn.setReadTimeout(15000);
                conn.setRequestProperty("User-Agent", ua);
                conn.setRequestProperty("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8");
                if (cookie != null && !cookie.trim().isEmpty()) {
                    conn.setRequestProperty("Cookie", cookie.trim());
                }
                StringBuilder sb = new StringBuilder();
                try (BufferedReader reader = new BufferedReader(new InputStreamReader(conn.getInputStream(), "UTF-8"))) {
                    String line;
                    while ((line = reader.readLine()) != null) {
                        sb.append(line).append("\n");
                    }
                }
                return sb.toString();
            } catch (Exception e) {
                return "";
            }
        }

        private JSONObject extractNoteFromHtml(String html) {
            if (html == null || html.isEmpty()) return null;
            Matcher m = Pattern.compile("window\\.__INITIAL_STATE__\\s*=\\s*(\\{.*?\\})\\s*</script>", Pattern.DOTALL).matcher(html);
            if (!m.find()) return null;
            try {
                String jsonStr = m.group(1).replaceAll(":\\s*undefined\\b", ":null");
                JSONObject state = new JSONObject(jsonStr);
                JSONObject noteDataWrap = state.optJSONObject("noteData");
                if (noteDataWrap != null) {
                    JSONObject dataObj = noteDataWrap.optJSONObject("data");
                    if (dataObj != null && dataObj.optJSONObject("noteData") != null) {
                        return dataObj.optJSONObject("noteData");
                    }
                }
                JSONObject noteWrap = state.optJSONObject("note");
                if (noteWrap != null && noteWrap.optJSONObject("noteDetailMap") != null) {
                    JSONObject map = noteWrap.optJSONObject("noteDetailMap");
                    Iterator<String> keys = map.keys();
                    while (keys.hasNext()) {
                        JSONObject entry = map.optJSONObject(keys.next());
                        if (entry != null && entry.optJSONObject("note") != null) {
                            return entry.optJSONObject("note");
                        }
                    }
                }
            } catch (Exception ignored) {}
            return null;
        }

        private boolean downloadFileTo(String urlStr, File destFile, String ua) {
            if (urlStr == null || urlStr.isEmpty()) return false;
            try {
                HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
                conn.setInstanceFollowRedirects(true);
                conn.setConnectTimeout(15000);
                conn.setReadTimeout(20000);
                conn.setRequestProperty("User-Agent", ua);
                conn.setRequestProperty("Referer", "https://www.xiaohongshu.com/");
                if (conn.getResponseCode() >= 400) return false;
                try (InputStream in = conn.getInputStream();
                     FileOutputStream out = new FileOutputStream(destFile)) {
                    byte[] buf = new byte[65536];
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        out.write(buf, 0, n);
                    }
                }
                return destFile.length() > 512;
            } catch (Exception e) {
                return false;
            }
        }

        @JavascriptInterface
        public String parseXhsShare(String inputText, String cookie) {
            JSONObject res = new JSONObject();
            try {
                Matcher urlMatcher = Pattern.compile("https?://[^\\s\"'<>]+").matcher(inputText);
                if (!urlMatcher.find()) {
                    res.put("ok", false);
                    res.put("error", "未在输入文本中识别到有效链接");
                    return res.toString();
                }
                String targetUrl = urlMatcher.group(0).replaceAll("[，。！？,.!)】\\]]+$", "");
                String mobileUA = "Mozilla/5.0 (iPhone; CPU iPhone OS 17_4 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.4 Mobile/15E148 Safari/604.1";
                String desktopUA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36";

                String fetchUrl = targetUrl;
                Matcher expM = Pattern.compile("xiaohongshu\\.com/explore/([a-zA-Z0-9]+)(.*)").matcher(fetchUrl);
                if (expM.find()) {
                    fetchUrl = "https://www.xiaohongshu.com/discovery/item/" + expM.group(1) + expM.group(2);
                }

                String html = fetchHtmlString(fetchUrl, mobileUA, cookie);
                JSONObject noteObj = extractNoteFromHtml(html);
                if (noteObj == null) {
                    String html2 = fetchHtmlString(targetUrl, desktopUA, cookie);
                    JSONObject noteObj2 = extractNoteFromHtml(html2);
                    if (noteObj2 != null) {
                        noteObj = noteObj2;
                        html = html2;
                    }
                }

                String title = "小红书翻页笔记";
                if (noteObj != null && !noteObj.optString("title", "").trim().isEmpty()) {
                    title = noteObj.optString("title").trim();
                } else {
                    Matcher tm = Pattern.compile("<meta\\s+name=\"og:title\"\\s+content=\"([^\"]+)\"", Pattern.CASE_INSENSITIVE).matcher(html);
                    if (tm.find()) {
                        title = tm.group(1).replaceAll("\\s*-\\s*小红书.*$", "").trim();
                    }
                }

                if (noteObj != null) {
                    String originVideoKey = "";
                    JSONObject vObj = noteObj.optJSONObject("video");
                    if (vObj != null && vObj.optJSONObject("consumer") != null) {
                        originVideoKey = vObj.optJSONObject("consumer").optString("originVideoKey", "");
                    }
                    boolean isSlides = originVideoKey.startsWith("slides_simulate_post/");
                    JSONArray imageList = noteObj.optJSONArray("imageList");
                    String noteType = noteObj.optString("type", "");

                    // 优先提取无水印 4K 原图（支持翻页配乐影集 slides_simulate_post 和图文笔记）
                    if (imageList != null && imageList.length() > 0 && (imageList.length() >= 2 || "normal".equals(noteType) || isSlides)) {
                        JSONArray outImgs = new JSONArray();
                        for (int i = 0; i < imageList.length(); i++) {
                            JSONObject imgObj = imageList.optJSONObject(i);
                            if (imgObj == null) continue;
                            String rawUrl = imgObj.optString("urlDefault", imgObj.optString("url", imgObj.optString("urlPre", "")));
                            String key = imgObj.optString("fileId", imgObj.optString("traceId", "")).replaceAll("^/+", "");
                            if (key.isEmpty()) {
                                Matcher km = Pattern.compile("xhscdn\\.com/\\d+/[a-f0-9]+/([^!?]+)").matcher(rawUrl);
                                if (km.find()) key = km.group(1).replaceAll("^/+", "");
                            }
                            File localImg = new File(getCacheDir(), "xhs_img_" + System.currentTimeMillis() + "_" + i + ".img");
                            boolean ok = false;
                            if (!key.isEmpty()) {
                                ok = downloadFileTo("https://sns-img-bd.xhscdn.com/" + key, localImg, desktopUA);
                                if (!ok) ok = downloadFileTo("https://ci.xiaohongshu.com/" + key + "?imageView2/2/w/0/format/png", localImg, desktopUA);
                            }
                            if (!ok && !rawUrl.isEmpty()) {
                                ok = downloadFileTo(rawUrl, localImg, desktopUA);
                            }
                            if (ok) {
                                JSONObject item = new JSONObject();
                                item.put("originalUrl", "file://" + localImg.getAbsolutePath());
                                item.put("width", imgObj.optInt("width", 0));
                                item.put("height", imgObj.optInt("height", 0));
                                outImgs.put(item);
                            }
                        }
                        if (outImgs.length() > 0) {
                            res.put("ok", true);
                            res.put("mode", "images");
                            res.put("isSlidesNote", isSlides);
                            res.put("title", title);
                            res.put("images", outImgs);
                            return res.toString();
                        }
                    }

                    // 真正的视频笔记：优先下载无水印原画流 originVideoKey，并缓存 h264 备用流
                    String primaryPath = "";
                    String fallbackPath = "";
                    if (!originVideoKey.isEmpty()) {
                        File cleanVid = new File(getCacheDir(), "xhs_clean.mp4");
                        if (downloadFileTo("https://sns-video-bd.xhscdn.com/" + originVideoKey.replaceAll("^/+", ""), cleanVid, desktopUA)) {
                            primaryPath = "file://" + cleanVid.getAbsolutePath();
                        }
                    }
                    String h264Url = "";
                    if (vObj != null && vObj.optJSONObject("media") != null && vObj.optJSONObject("media").optJSONObject("stream") != null) {
                        JSONObject stream = vObj.optJSONObject("media").optJSONObject("stream");
                        JSONArray h264Arr = stream.optJSONArray("h264");
                        if (h264Arr != null && h264Arr.length() > 0) {
                            h264Url = h264Arr.optJSONObject(0).optString("masterUrl", "");
                        }
                    }
                    if (!h264Url.isEmpty()) {
                        File h264Vid = new File(getCacheDir(), "xhs_h264.mp4");
                        if (downloadFileTo(h264Url, h264Vid, desktopUA)) {
                            if (primaryPath.isEmpty()) primaryPath = "file://" + h264Vid.getAbsolutePath();
                            else fallbackPath = "file://" + h264Vid.getAbsolutePath();
                        }
                    }
                    if (!primaryPath.isEmpty()) {
                        res.put("ok", true);
                        res.put("mode", "video");
                        res.put("title", title);
                        res.put("videoUrl", primaryPath);
                        res.put("fallbackVideoUrl", fallbackPath);
                        return res.toString();
                    }
                }

                res.put("ok", false);
                res.put("error", "未提取到无水印原图或视频流（可能触发了网页登录验证，可配置 Cookie 或直接从手机相册选择录屏/下载的视频）");
            } catch (Exception e) {
                try {
                    res.put("ok", false);
                    res.put("error", "解析出错: " + e.getMessage());
                } catch (Exception ignored) {}
            }
            return res.toString();
        }
    }
}
