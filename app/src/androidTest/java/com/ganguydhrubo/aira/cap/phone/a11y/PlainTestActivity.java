package com.ganguydhrubo.aira.cap.phone.a11y;

import android.app.Activity;
import android.os.Bundle;
import android.widget.TextView;

/**
 * An ordinary page, used to simulate another app grabbing the foreground.
 * The test APK's pages run in the test package's own process without the Kotlin standard library, so they are written in Java.
 */
public class PlainTestActivity extends Activity {
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        TextView text = new TextView(this);
        text.setText("plain page");
        text.setTextSize(32f);
        setContentView(text);
    }
}
