package com.example.ultron;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.view.Gravity;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

public class MainActivity extends Activity {
    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER);
        TextView title = new TextView(this);
        title.setText("अल्ट्रॉन");
        title.setTextSize(30);
        title.setGravity(Gravity.CENTER);
        box.addView(title);
        add(box, "हे अल्ट्रॉन वाला चालू करें", "voice");
        add(box, "ताली वाला चालू करें", "clap");
        add(box, "बंद करें", "stop");
        setContentView(box);
        askPermissions();
    }

    private void add(LinearLayout box, String label, String action) {
        Button button = new Button(this);
        button.setText(label);
        button.setOnClickListener(v -> run(action));
        box.addView(button);
    }

    private void askPermissions() {
        java.util.List<String> list = new java.util.ArrayList<>();
        list.add(Manifest.permission.RECORD_AUDIO);
        list.add(Manifest.permission.READ_CONTACTS);
        list.add(Manifest.permission.CALL_PHONE);
        list.add(Manifest.permission.ANSWER_PHONE_CALLS);
        if (Build.VERSION.SDK_INT >= 33) list.add(Manifest.permission.POST_NOTIFICATIONS);
        requestPermissions(list.toArray(new String[0]), 1);
    }

    private void run(String action) {
        Intent service = new Intent(this, UltronService.class).setAction(action);
        if (action.equals("stop")) {
            stopService(service);
            return;
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            askPermissions();
            return;
        }
        // दूसरे ऐप के ऊपर से ऐप खोलने के लिए ज़रूरी
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "Ultron New को चालू करें, फिर वापस आएँ", Toast.LENGTH_LONG).show();
            startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:" + getPackageName())));
            return;
        }
        startForegroundService(service);
        Toast.makeText(this, "अल्ट्रॉन चालू है", Toast.LENGTH_SHORT).show();
    }
}
