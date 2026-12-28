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
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.os.Build;
import android.telecom.TelecomManager;
import android.provider.ContactsContract;
import android.net.Uri;
import android.icu.text.Transliterator;
import android.database.Cursor;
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
    private boolean muted = false;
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
                int lang = tts.setLanguage(new Locale("hi", "IN"));
                if (lang == TextToSpeech.LANG_MISSING_DATA || lang == TextToSpeech.LANG_NOT_SUPPORTED) {
                    tts.setLanguage(Locale.getDefault());
                    show("फ़ोन में हिंदी आवाज़ डाउनलोड कीजिए");
                }
            } else {
                show("फ़ोन की बोलने वाली सेवा चालू नहीं है");
            }
        });
        tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
            @Override public void onStart(String id) { }
            @Override public void onDone(String id) { finished(); }
            @Override public void onError(String id) { finished(); }
            private void finished() {
                handler.post(UltronService.this::speechDone);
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
        if ("hangup".equals(action)) {
            endCall();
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
                .addAction(new Notification.Action.Builder(null, "कॉल काटें",
                        PendingIntent.getService(this, 2, new Intent(this, UltronService.class).setAction("hangup"),
                                PendingIntent.FLAG_IMMUTABLE)).build())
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
        handler.removeCallbacks(unmuteTask);
        handler.removeCallbacks(speechTimeout);
        mute(false);
        if (tts != null) tts.shutdown();
        super.onDestroy();
    }

    private final Runnable unmuteTask = () -> mute(false);

    private void mute(boolean on) {
        AudioManager audio = getSystemService(AudioManager.class);
        if (on) {
            handler.removeCallbacks(unmuteTask);
            if (muted || audio.isMusicActive()) return;
        } else if (!muted) {
            return;
        }
        audio.adjustStreamVolume(AudioManager.STREAM_MUSIC,
                on ? AudioManager.ADJUST_MUTE : AudioManager.ADJUST_UNMUTE, 0);
        muted = on;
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
        // टुन पूरी होने के बाद ही आवाज़ वापस
        handler.postDelayed(unmuteTask, 700);
    }

    private void answer() {
        if (!active) return;
        awaitingCommand = true;
        commandUntil = SystemClock.elapsedRealtime() + 20000;
        say("जी सर");
    }

    private final Runnable speechTimeout = this::speechDone;

    private void speechDone() {
        handler.removeCallbacks(speechTimeout);
        if (!speaking) return;
        speaking = false;
        if (awaitingCommand) commandUntil = SystemClock.elapsedRealtime() + 20000;
        schedule(awaitingCommand ? 100 : 500);
    }

    private void say(String words) {
        speaking = true;
        stopListening();
        handler.removeCallbacks(unmuteTask);
        mute(false);
        show(words);
        if (getSystemService(AudioManager.class).getStreamVolume(AudioManager.STREAM_MUSIC) == 0 && !muted) {
            show("आवाज़ बंद है, मीडिया वॉल्यूम बढ़ाइए");
        }
        handler.removeCallbacks(speechTimeout);
        handler.postDelayed(speechTimeout, 8000);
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
                        boolean direct = has(text, "ओपन", "open", "खोलो", "कॉल कट", "call cut");
                        if ((awaitingCommand || called || direct) && runCommand(text)) return;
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
        mute(true);
        recognizer.startListening(intent);
    }

    private static boolean has(String text, String... words) {
        for (String w : words) if (text.contains(w)) return true;
        return false;
    }

    private boolean runCommand(String text) {
        if (has(text, "कॉल कट", "कॉल काट", "फोन काट", "फ़ोन काट", "call cut", "end call", "कट कर")) {
            awaitingCommand = false;
            say(endCall() ? "कॉल काट दी" : "कॉल नहीं कट पाई");
            return true;
        }
        boolean message = has(text, "मैसेज", "message", "संदेश");
        boolean call = has(text, "कॉल", "call", "फोन लगा", "फ़ोन लगा", "फोन कर", "फ़ोन कर");
        if ((message || call) && text.contains(" को ")) {
            String name = text.substring(0, text.indexOf(" को ")).replace("हे ", "").replace("अल्ट्रॉन", "").trim();
            awaitingCommand = false;
            Contact person = find(name);
            if (person == null) {
                say(name + " नाम का एक नंबर पक्का नहीं मिला");
                return true;
            }
            if (message) {
                String body = text.substring(text.indexOf(" को ") + 4)
                        .replaceFirst("^.*?(मैसेज|message|संदेश)\\s*(करो|कर दो|भेजो|भेज दो)?\\s*(कि )?", "").trim();
                Intent sms = new Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:" + Uri.encode(person.number)));
                sms.putExtra("sms_body", body);
                open(sms, person.name + " को मैसेज लिख दिया, भेजें दबाइए");
            } else if (checkSelfPermission(Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED) {
                open(new Intent(Intent.ACTION_CALL, Uri.parse("tel:" + Uri.encode(person.number))),
                        person.name + " को कॉल लगा रहा हूँ");
            } else {
                say("कॉल की अनुमति दीजिए");
            }
            return true;
        }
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
        String[] replies = {"जी अभी लीजिए", "तुरंत करता हूँ", "एक सेकंड"};
        open(intent, replies[(int) (SystemClock.elapsedRealtime() % replies.length)]);
        return true;
    }

    // पहले जवाब बोलता है, फिर ऐप खोलता है
    private void open(Intent intent, String reply) {
        if (intent == null) {
            say("ये ऐप नहीं मिला");
            return;
        }
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        say(reply);
        handler.postDelayed(() -> {
            try {
                startActivity(intent);
            } catch (ActivityNotFoundException | SecurityException e) {
                say("ये काम नहीं हो पाया");
            }
        }, 1200);
    }

    @SuppressWarnings("deprecation")
    private boolean endCall() {
        if (Build.VERSION.SDK_INT < 28
                || checkSelfPermission(Manifest.permission.ANSWER_PHONE_CALLS) != PackageManager.PERMISSION_GRANTED) {
            return false;
        }
        return getSystemService(TelecomManager.class).endCall();
    }

    private static final class Contact {
        final String name;
        final String number;
        Contact(String name, String number) { this.name = name; this.number = number; }
    }

    // हिंदी और अंग्रेज़ी में लिखे नाम को मिलाने के लिए
    private static String key(String name) {
        if (Build.VERSION.SDK_INT >= 29) {
            name = Transliterator.getInstance("Any-Latin; Latin-ASCII").transliterate(name);
        }
        return name.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9\\u0900-\\u097f]", "")
                .replace("w", "v").replace("ee", "i").replace("oo", "u").replace("a", "");
    }

    // सिर्फ़ एक ही पक्का मेल हो तभी लौटाता है, ताकि गलत आदमी को कॉल न लगे
    private Contact find(String spoken) {
        if (checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) return null;
        String wanted = key(spoken);
        if (wanted.isEmpty()) return null;
        Contact found = null;
        try (Cursor c = getContentResolver().query(ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                new String[]{ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                        ContactsContract.CommonDataKinds.Phone.NUMBER}, null, null, null)) {
            while (c != null && c.moveToNext()) {
                if (c.getString(0) == null || c.getString(1) == null || !key(c.getString(0)).equals(wanted)) continue;
                String number = c.getString(1).replaceAll("[^0-9+]", "");
                if (found != null && !last10(found.number).equals(last10(number))) return null;
                found = new Contact(c.getString(0), number);
            }
        }
        return found;
    }

    private static String last10(String number) {
        return number.substring(Math.max(0, number.length() - 10));
    }

    private Intent app(String name) {
        return getPackageManager().getLaunchIntentForPackage(name);
    }

    private void startClap() {
        final int session = ++clapSession;
        clapThread = new Thread(() -> {
            int min = AudioRecord.getMinBufferSize(16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
            AudioRecord record = new AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, 16000,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, Math.max(min, 4096));
            try {
                record.startRecording();
                short[] data = new short[512];
                double background = -1;
                while (session == clapSession) {
                    int count = record.read(data, 0, data.length);
                    if (count <= 0) break;
                    int peak = 0;
                    long sum = 0;
                    for (int i = 0; i < count; i++) {
                        int v = Math.abs((int) data[i]);
                        peak = Math.max(peak, v);
                        sum += v;
                    }
                    double average = (double) sum / count;
                    // पहला टुकड़ा सिर्फ़ आसपास का शोर नापने के लिए
                    if (background < 0) {
                        background = Math.min(average, 1000);
                        continue;
                    }
                    // ताली = आसपास के शोर से बहुत तेज़, और एकदम छोटी चोट जैसी आवाज़
                    if (peak > 7000 && peak > background * 8 && peak > average * 4) {
                        handler.post(() -> { if (session == clapSession) answer(); });
                        break;
                    }
                    background = background * 0.9 + average * 0.1;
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
