package com.example.ultron;

import android.Manifest;
import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.view.Gravity;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.Locale;

public class MainActivity extends Activity {
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable startTask = this::startListening;
    private TextToSpeech tts;
    private SpeechRecognizer recognizer;
    private TextView status;
    private Button modeButton;
    private boolean clapMode = false;
    private boolean active = false;
    private boolean speaking = false;
    private boolean awaitingCommand = false;
    private volatile int clapSession = 0;
    private Thread clapThread;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER);
        status = new TextView(this);
        status.setTextSize(24);
        status.setGravity(Gravity.CENTER);
        modeButton = new Button(this);
        modeButton.setText("ताली वाला चालू करें");
        modeButton.setOnClickListener(v -> {
            clapMode = !clapMode;
            awaitingCommand = false;
            modeButton.setText(clapMode ? "हे अल्ट्रॉन वाला चालू करें" : "ताली वाला चालू करें");
            stopListening();
            schedule(500);
        });
        box.addView(status);
        box.addView(modeButton);
        setContentView(box);

        tts = new TextToSpeech(this, result -> {
            if (result == TextToSpeech.SUCCESS) {
                tts.setLanguage(new Locale("hi", "IN"));
            }
        });
        tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
            @Override public void onStart(String id) { }
            @Override public void onDone(String id) { finished(); }
            @Override public void onError(String id) { finished(); }
            private void finished() {
                handler.post(() -> {
                    speaking = false;
                    schedule(500);
                });
            }
        });

        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, 1);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        active = true;
        schedule(800);
    }

    @Override
    protected void onPause() {
        active = false;
        awaitingCommand = false;
        speaking = false;
        if (tts != null) tts.stop();
        stopListening();
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        if (tts != null) tts.shutdown();
        super.onDestroy();
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] permissions, int[] results) {
        schedule(500);
    }

    private void schedule(long delay) {
        handler.removeCallbacks(startTask);
        handler.postDelayed(startTask, delay);
    }

    private void startListening() {
        if (!active || speaking) return;
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            status.setText("माइक की अनुमति दीजिए");
            return;
        }
        stopListening();
        if (clapMode && !awaitingCommand) startClap(); else startVoice();
    }

    private void stopListening() {
        handler.removeCallbacks(startTask);
        clapSession++;
        if (clapThread != null) {
            try { clapThread.join(500); } catch (InterruptedException ignored) { }
            clapThread = null;
        }
        if (recognizer != null) {
            recognizer.destroy();
            recognizer = null;
        }
    }

    private void answer() {
        if (!active) return;
        awaitingCommand = true;
        say("जी सर");
    }

    private void say(String words) {
        speaking = true;
        stopListening();
        status.setText(words);
        if (tts.speak(words, TextToSpeech.QUEUE_FLUSH, null, "ji") != TextToSpeech.SUCCESS) {
            speaking = false;
            schedule(1000);
        }
    }

    private void startVoice() {
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            status.setText("फ़ोन में आवाज़ पहचान बंद है");
            return;
        }
        status.setText(awaitingCommand ? "काम बोलिए: कैमरा, वीडियो, यूट्यूब, व्हाट्सऐप, इंस्टाग्राम, फ़ोन" : "बोलिए: हे अल्ट्रॉन");
        recognizer = SpeechRecognizer.createSpeechRecognizer(this);
        recognizer.setRecognitionListener(new RecognitionListener() {
            @Override public void onReadyForSpeech(Bundle params) { }
            @Override public void onBeginningOfSpeech() { }
            @Override public void onRmsChanged(float value) { }
            @Override public void onBufferReceived(byte[] buffer) { }
            @Override public void onEndOfSpeech() { }
            @Override public void onPartialResults(Bundle partial) { }
            @Override public void onEvent(int type, Bundle params) { }
            @Override public void onError(int error) {
                awaitingCommand = false;
                schedule(1000);
            }
            @Override public void onResults(Bundle results) {
                ArrayList<String> words = results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                if (words != null) {
                    for (String word : words) {
                        String text = word.toLowerCase(Locale.ROOT);
                        boolean called = text.contains("अल्ट्र") || text.contains("ultron") || text.contains("ultra");
                        if ((awaitingCommand || called) && runCommand(text)) return;
                        if (!awaitingCommand && called) {
                            answer();
                            return;
                        }
                    }
                }
                awaitingCommand = false;
                schedule(500);
            }
        });
        Intent intent = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE, "hi-IN");
        intent.putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5);
        recognizer.startListening(intent);
    }

    private static boolean has(String text, String... words) {
        for (String w : words) if (text.contains(w)) return true;
        return false;
    }

    private boolean runCommand(String text) {
        Intent intent;
        if (has(text, "वीडियो बना", "वीडियो रिकॉर्ड", "record video")) {
            intent = new Intent(MediaStore.INTENT_ACTION_VIDEO_CAMERA);
        } else if (has(text, "कैमरा", "फोटो", "फ़ोटो", "camera", "photo")) {
            intent = new Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA);
        } else if (has(text, "यूट्यूब", "youtube")) {
            intent = app("com.google.android.youtube");
        } else if (has(text, "व्हाट्स", "वाट्स", "वॉट्स", "whatsapp")) {
            intent = app("com.whatsapp");
        } else if (has(text, "इंस्टा", "insta")) {
            intent = app("com.instagram.android");
        } else if (has(text, "फोन", "फ़ोन", "कॉल", "call", "phone")) {
            intent = new Intent(Intent.ACTION_DIAL);
        } else {
            return false;
        }
        awaitingCommand = false;
        try {
            if (intent == null) throw new ActivityNotFoundException();
            startActivity(intent);
        } catch (ActivityNotFoundException e) {
            say("ये ऐप नहीं मिला सर");
        }
        return true;
    }

    private Intent app(String name) {
        return getPackageManager().getLaunchIntentForPackage(name);
    }

    private void startClap() {
        status.setText("एक ताली बजाइए");
        final int session = ++clapSession;
        clapThread = new Thread(() -> {
            int min = AudioRecord.getMinBufferSize(16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
            AudioRecord record = new AudioRecord(MediaRecorder.AudioSource.MIC, 16000,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, Math.max(min, 4096));
            try {
                record.startRecording();
                short[] data = new short[512];
                int last = 32767;
                while (session == clapSession) {
                    int count = record.read(data, 0, data.length);
                    if (count <= 0) break;
                    int peak = 0;
                    for (int i = 0; i < count; i++) peak = Math.max(peak, Math.abs((int) data[i]));
                    // अचानक तेज़ आवाज़ = ताली
                    if (peak > 14000 && last < 5000) {
                        handler.post(() -> { if (session == clapSession) answer(); });
                        break;
                    }
                    last = peak;
                }
            } catch (IllegalStateException e) {
                handler.post(() -> status.setText("माइक चालू नहीं हुआ"));
            } finally {
                record.release();
            }
        });
        clapThread.start();
    }
}
