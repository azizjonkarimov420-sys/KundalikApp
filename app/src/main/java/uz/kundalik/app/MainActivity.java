package uz.kundalik.app;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import org.json.JSONArray;
import org.json.JSONObject;

import com.google.mlkit.common.MlKitException;
import com.google.mlkit.common.model.DownloadConditions;
import com.google.mlkit.common.model.RemoteModelManager;
import com.google.mlkit.vision.digitalink.DigitalInkRecognition;
import com.google.mlkit.vision.digitalink.DigitalInkRecognitionModel;
import com.google.mlkit.vision.digitalink.DigitalInkRecognitionModelIdentifier;
import com.google.mlkit.vision.digitalink.DigitalInkRecognizer;
import com.google.mlkit.vision.digitalink.DigitalInkRecognizerOptions;
import com.google.mlkit.vision.digitalink.Ink;
import com.google.mlkit.vision.digitalink.RecognitionContext;
import com.google.mlkit.vision.digitalink.WritingArea;

public class MainActivity extends Activity {
    private static final int PICK = 7;
    private WebView web;
    private ValueCallback<Uri[]> pending;
    private DigitalInkRecognizer recognizer;
    private boolean preparing = false;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        web = new WebView(this);
        setContentView(web);
        hideBars();
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setAllowFileAccess(true);
        s.setAllowFileAccessFromFileURLs(true);
        web.addJavascriptInterface(new Bridge(), "Pen");
        web.setWebViewClient(new WebViewClient());
        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onShowFileChooser(WebView v, ValueCallback<Uri[]> cb, FileChooserParams p) {
                if (pending != null) pending.onReceiveValue(null);
                pending = cb;
                Intent i = new Intent(Intent.ACTION_GET_CONTENT);
                i.addCategory(Intent.CATEGORY_OPENABLE);
                i.setType("image/*");
                try {
                    startActivityForResult(Intent.createChooser(i, "Rasm tanlang"), PICK);
                } catch (Exception e) {
                    pending = null;
                    return false;
                }
                return true;
            }
        });
        if (state != null) web.restoreState(state);
        else web.loadUrl("file:///android_asset/index.html");
    }

    private void hideBars() {
        if (Build.VERSION.SDK_INT >= 30) {
            WindowInsetsController c = getWindow().getInsetsController();
            if (c != null) {
                c.hide(WindowInsets.Type.statusBars() | WindowInsets.Type.navigationBars());
                c.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            }
        } else {
            getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY | View.SYSTEM_UI_FLAG_FULLSCREEN
                | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN);
        }
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) hideBars();
    }

    private void js(final String code) {
        runOnUiThread(() -> web.evaluateJavascript(code, null));
    }

    private void state(String st) {
        js("window.onPenState && window.onPenState(" + JSONObject.quote(st) + ")");
    }

    /* Prepare the handwriting model: Uzbek first, then fallbacks. */
    private void prepare(final String[] tags, final int i) {
        if (i >= tags.length) { preparing = false; state("error"); return; }
        DigitalInkRecognitionModelIdentifier id = null;
        try { id = DigitalInkRecognitionModelIdentifier.fromLanguageTag(tags[i]); } catch (MlKitException e) { id = null; }
        if (id == null) { prepare(tags, i + 1); return; }
        final DigitalInkRecognitionModel model = DigitalInkRecognitionModel.builder(id).build();
        final String tag = tags[i];
        state("downloading:" + tag);
        RemoteModelManager.getInstance().download(model, new DownloadConditions.Builder().build())
            .addOnSuccessListener(v -> {
                recognizer = DigitalInkRecognition.getClient(DigitalInkRecognizerOptions.builder(model).build());
                preparing = false;
                state("ready:" + tag);
            })
            .addOnFailureListener(e -> {
                preparing = false;
                state("nonet");
            });
    }

    class Bridge {
        @JavascriptInterface
        public void prepare() {
            if (recognizer != null) { state("ready"); return; }
            if (preparing) return;
            preparing = true;
            MainActivity.this.prepare(new String[]{"uz-Latn", "uz", "tr", "en"}, 0);
        }

        @JavascriptInterface
        public void recognize(String json, String pre, float w, float h, final int reqId) {
            if (recognizer == null) { js("window.onPenText(" + reqId + ",null)"); return; }
            try {
                JSONArray strokes = new JSONArray(json);
                Ink.Builder ib = Ink.builder();
                for (int a = 0; a < strokes.length(); a++) {
                    JSONArray pts = strokes.getJSONArray(a);
                    if (pts.length() == 0) continue;
                    Ink.Stroke.Builder sb = Ink.Stroke.builder();
                    for (int b = 0; b < pts.length(); b++) {
                        JSONArray p = pts.getJSONArray(b);
                        sb.addPoint(Ink.Point.create((float) p.getDouble(0), (float) p.getDouble(1), p.getLong(2)));
                    }
                    ib.addStroke(sb.build());
                }
                RecognitionContext ctx = RecognitionContext.builder()
                    .setPreContext(pre == null ? "" : pre)
                    .setWritingArea(new WritingArea(w, h)).build();
                recognizer.recognize(ib.build(), ctx)
                    .addOnSuccessListener(r -> {
                        String t = r.getCandidates().isEmpty() ? "" : r.getCandidates().get(0).getText();
                        js("window.onPenText(" + reqId + "," + JSONObject.quote(t) + ")");
                    })
                    .addOnFailureListener(e -> js("window.onPenText(" + reqId + ",null)"));
            } catch (Exception e) {
                js("window.onPenText(" + reqId + ",null)");
            }
        }
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == PICK && pending != null) {
            Uri[] r = null;
            if (res == RESULT_OK && data != null && data.getData() != null) r = new Uri[]{data.getData()};
            pending.onReceiveValue(r);
            pending = null;
        }
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        web.saveState(out);
    }

    @Override
    public void onBackPressed() {
        if (web.canGoBack()) web.goBack();
        else super.onBackPressed();
    }
}
