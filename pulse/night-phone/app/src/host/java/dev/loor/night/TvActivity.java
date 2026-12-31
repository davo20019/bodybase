package dev.loor.night;

import android.app.Activity;
import android.os.Bundle;
import android.view.*;
import android.webkit.*;
import android.widget.*;
import java.util.concurrent.*;

/** Explicit, display-only TV client. No pairing information survives leaving the screen. */
public final class TvActivity extends Activity {
    private static final ExecutorService work=Executors.newSingleThreadExecutor();
    private WebView browser;
    private boolean stopped;
    private TextView message;
    private EditText field;
    private Button action;
    private boolean verified;

    @Override public void onCreate(Bundle state){
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        var layout=new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setGravity(Gravity.CENTER);
        layout.setPadding(80,40,80,40);
        message=new TextView(this);message.setTextSize(21);message.setGravity(Gravity.CENTER);
        field=new EditText(this);field.setSingleLine();field.setGravity(Gravity.CENTER);
        field.setSaveEnabled(false);field.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        action=new Button(this);action.setOnClickListener(v->submit());
        layout.addView(message);layout.addView(field);layout.addView(action);
        setContentView(layout);
        reset("Open Phone server on your phone and choose Sharing → Google TV.");
    }
    private void reset(String text){
        verified=false;message.setText(text);field.setText("");
        field.setInputType(android.text.InputType.TYPE_CLASS_TEXT|android.text.InputType.TYPE_TEXT_VARIATION_URI);
        field.setHint("Phone address and port");action.setText("Check phone");action.setEnabled(true);field.requestFocus();
    }
    private void submit(){
        String input=field.getText().toString().trim();
        if(input.isEmpty()){field.setError(verified?"Enter the one-time code.":"Enter the address and port shown on your phone.");return;}
        boolean pairing=verified;
        action.setEnabled(false);action.setText(pairing?"Connecting…":"Checking phone…");field.setText("");
        work.execute(()->{
            try{
                String result=PhoneHost.call(this,pairing?"screen_pair":"screen_check",input);
                runOnUiThread(()->{
                    if(stopped)return;
                    if(pairing){show(result);return;}
                    verified=true;
                    message.setText("Compare with your phone\n"+result+"\nEnter the one-time code only if both fingerprints match.");
                    field.setInputType(android.text.InputType.TYPE_CLASS_NUMBER|android.text.InputType.TYPE_NUMBER_VARIATION_PASSWORD);
                    field.setHint("One-time code");field.requestFocus();
                    action.setText("Fingerprints match · Show workout");action.setEnabled(true);
                });
            }catch(Exception failure){
                runOnUiThread(()->{if(!stopped)reset("Could not connect. Check the pairing code and private Wi-Fi.");});
            }
        });
    }
    private void show(String url){
        String base=url.substring(0,url.lastIndexOf('/')+1);
        browser=new WebView(this);
        var settings=browser.getSettings();
        settings.setAllowContentAccess(false);
        settings.setAllowFileAccess(false);
        settings.setCacheMode(WebSettings.LOAD_NO_CACHE);
        settings.setJavaScriptEnabled(true);
        browser.setWebViewClient(new WebViewClient(){
            @Override public boolean shouldOverrideUrlLoading(WebView v,WebResourceRequest r){return true;}
            @Override public WebResourceResponse shouldInterceptRequest(WebView v,WebResourceRequest r){
                return r.getUrl().toString().startsWith(base)?null:new WebResourceResponse("text/plain","UTF-8",null);
            }
            @Override public void onReceivedHttpError(WebView v,WebResourceRequest r,WebResourceResponse response){
                if(r.getUrl().getPath().endsWith("/state"))finish();
            }
        });
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        setContentView(browser);
        browser.loadUrl(url);
    }
    @Override protected void onStop(){
        stopped=true;
        if(browser!=null){browser.stopLoading();browser.destroy();browser=null;}
        work.execute(()->PhoneHost.call(this,"screen_close"));
        super.onStop();
        finish();
    }
}
