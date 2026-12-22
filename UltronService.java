package com.example.ultron;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.MediaStore;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.widget.Toast;
import java.util.ArrayList;
import java.util.Locale;

public class UltronService extends Service {
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable startTask = this::startListening;
    private TextToSpeech tts;
    private SpeechRecognizer recognizer;
    private boolean clapMode = false;
    private boolean active = false;
    private boolean speaking = false;
    private boolean awaitingCommand = false;
    private long commandUntil = 0;
    private volatile int clapSession = 0;
    private Thread clapThread;

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onCreate() {
        super.onCreate();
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
                    if (awaitingCommand) commandUntil = SystemClock.elapsedRealtime() + 20000;
                    schedule(awaitingCommand ? 100 : 500);
                });
            }
        });

    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? null : intent.getAction();
        if ("stop".equals(action)) {
            stopSelf();
            return START_NOT_STICKY;
        }
        NotificationManager manager = getSystemService(NotificationManager.class);
        manager.createNotificationChannel(new NotificationChannel("ultron", "Ultron", NotificationManager.IMPORTANCE_LOW));
        PendingIntent stop = PendingIntent.getService(this, 1,
                new Intent(this, UltronService.class).setAction("stop"), PendingIntent.FLAG_IMMUTABLE);
        Notification note = new Notification.Builder(this, "ultron")
                .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .setContentTitle("अल्ट्रॉन सुन रहा है")
                .setContentText("बंद करने के लिए यहाँ दबाइए")
                .setContentIntent(stop)
                .setOngoing(true)
                .build();
        if (Build.VERSION.SDK_INT >= 30) {
            startForeground(1, note, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE);
        } else {
            startForeground(1, note);
        }
        clapMode = "clap".equals(action);
        awaitingCommand = false;
        speaking = false;
        active = true;
        stopListening();
        schedule(800);
        return START_NOT_STICKY;
    }

    @Override
    public void onDestroy() {
        active = false;
        stopListening();
        if (tts != null) tts.shutdown();
        super.onDestroy();
    }

    private void show(String words) {
        Toast.makeText(this, words, Toast.LENGTH_SHORT).show();
    }

    private void schedule(long delay) {
        handler.removeCallbacks(startTask);
        handler.postDelayed(startTask, delay);
    }

    private void startListening() {
        if (!active || speaking) return;
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            show("माइक की अनुमति दीजिए");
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
        commandUntil = SystemClock.elapsedRealtime() + 20000;
        say("जी सर");
    }

    private void say(String words) {
        speaking = true;
        stopListening();
        show(words);
        if (tts.speak(words, TextToSpeech.QUEUE_FLUSH, null, "ji") != TextToSpeech.SUCCESS) {
            speaking = false;
            schedule(1000);
        }
    }

    private void startVoice() {
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            show("फ़ोन में आवाज़ पहचान बंद है");
            return;
        }
        recognizer = SpeechRecognizer.createSpeechRecognizer(this);
        recognizer.setRecognitionListener(new RecognitionListener() {
            @Override public void onReadyForSpeech(Bundle params) {
                if (awaitingCommand) show("अब काम बोलिए");
            }
            @Override public void onBeginningOfSpeech() { }
            @Override public void onRmsChanged(float value) { }
            @Override public void onBufferReceived(byte[] buffer) { }
            @Override public void onEndOfSpeech() { }
            @Override public void onPartialResults(Bundle partial) { }
            @Override public void onEvent(int type, Bundle params) { }
            @Override public void onError(int error) {
                if (SystemClock.elapsedRealtime() > commandUntil) awaitingCommand = false;
                schedule(awaitingCommand ? 300 : 1000);
            }
            @Override public void onResults(Bundle results) {
                ArrayList<String> words = results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                if (words != null) {
                    if (awaitingCommand && !words.isEmpty()) show("सुना: " + words.get(0));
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
                if (SystemClock.elapsedRealtime() > commandUntil) awaitingCommand = false;
                schedule(awaitingCommand ? 300 : 500);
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
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(intent);
        } catch (ActivityNotFoundException e) {
            say("ये ऐप नहीं मिला सर");
        }
        if (!speaking) schedule(2000);
        return true;
    }

    private Intent app(String name) {
        return getPackageManager().getLaunchIntentForPackage(name);
    }

    private void startClap() {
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
                handler.post(() -> show("माइक चालू नहीं हुआ"));
            } finally {
                record.release();
            }
        });
        clapThread.start();
    }
}
