package com.laundry.staff;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.media.AudioAttributes;
import android.media.RingtoneManager;
import android.media.AudioManager;
import android.os.Build;
import android.os.Bundle;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;

import com.google.firebase.FirebaseApp;
import com.google.firebase.messaging.FirebaseMessaging;
import com.google.firebase.messaging.FirebaseMessagingService;
import com.google.firebase.messaging.RemoteMessage;

import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Order alerts ("New pickup: order #49", "Order #49 is ready") from the shop's website.
 * The website sends them through Firebase Cloud Messaging as data messages, so this class draws the
 * alert the same way whether the app is open, in the background or closed. Tapping it opens the app.
 */
public class PushService extends FirebaseMessagingService {

    static final String CHANNEL = "orders";
    /** Same alerts, but silent: the app speaks instead ("New order to pickup"). */
    static final String VOICE_CHANNEL = "orders_spoken";
    static final String PREFS = "app";
    static final String TOKEN_KEY = "push_token";

    /** false when the app was built without Firebase's settings file (no alerts, everything else works). */
    static boolean available(Context c) {
        try {
            return !FirebaseApp.getApps(c).isEmpty();
        } catch (Throwable t) {
            return false;
        }
    }

    static String savedToken(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(TOKEN_KEY, "");
    }

    static void saveToken(Context c, String token) {
        SharedPreferences p = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        if (token != null && !token.equals(p.getString(TOKEN_KEY, ""))) p.edit().putString(TOKEN_KEY, token).apply();
    }

    /** Ask Firebase for this phone's address; tell the open page when it arrives. */
    static void fetchToken(Context c) {
        if (!available(c)) return;
        try {
            FirebaseMessaging.getInstance().getToken().addOnCompleteListener(t -> {
                if (t.isSuccessful() && t.getResult() != null) {
                    saveToken(c, t.getResult());
                    MainActivity.tellPage("laundryapp-pushtoken", null);
                }
            });
        } catch (Throwable ignored) {
            // Firebase not ready on this phone (no Google Play services): no alerts
        }
    }

    @Override
    public void onNewToken(String token) {
        saveToken(this, token);
        MainActivity.tellPage("laundryapp-pushtoken", null);
    }

    @Override
    public void onMessageReceived(RemoteMessage msg) {
        Map<String, String> d = msg.getData();
        String title = d.get("title");
        String body = d.get("body");
        if ((title == null || title.isEmpty()) && msg.getNotification() != null) {
            title = msg.getNotification().getTitle();
            body = msg.getNotification().getBody();
        }
        if (title == null || title.isEmpty()) return;
        String url = d.get("url");
        int id;
        try {
            id = Integer.parseInt(d.get("id"));
        } catch (Exception e) {
            id = (int) (System.currentTimeMillis() & 0x7fffffff);
        }
        String say = d.get("say");
        boolean speak = say != null && !say.trim().isEmpty();
        show(this, id, title, body == null ? "" : body, url, speak ? VOICE_CHANNEL : CHANNEL);
        if (speak && !speak(this, say.trim())) {
            // Speech isn't available on this phone: play the usual alert sound instead.
            try {
                RingtoneManager.getRingtone(this, RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)).play();
            } catch (Exception ignored) {
            }
        }
        // The app is open: show the new order on the page straight away.
        MainActivity.tellPage("laundryapp-push", d.get("kind"));
    }

    /**
     * Says the text out loud with the phone's text-to-speech, on the alarm-free notification volume.
     * Runs on Firebase's background thread, so it can wait here until the words are spoken (at most 12 s).
     * Returns false when the phone has no text-to-speech.
     */
    static boolean speak(Context c, String text) {
        final CountDownLatch ready = new CountDownLatch(1);
        final CountDownLatch done = new CountDownLatch(1);
        final boolean[] ok = {false};
        final TextToSpeech[] holder = new TextToSpeech[1];
        try {
            holder[0] = new TextToSpeech(c.getApplicationContext(), status -> {
                ok[0] = status == TextToSpeech.SUCCESS;
                ready.countDown();
            });
            if (!ready.await(5, TimeUnit.SECONDS) || !ok[0]) return false;
            TextToSpeech tts = holder[0];
            int lang = tts.setLanguage(new Locale("en", "IN"));
            if (lang == TextToSpeech.LANG_MISSING_DATA || lang == TextToSpeech.LANG_NOT_SUPPORTED) tts.setLanguage(Locale.ENGLISH);
            tts.setSpeechRate(0.95f);
            tts.setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_NOTIFICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build());
            tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
                @Override public void onStart(String id) { }
                @Override public void onDone(String id) { done.countDown(); }
                @Override public void onError(String id) { done.countDown(); }
            });
            Bundle params = new Bundle();
            params.putInt(TextToSpeech.Engine.KEY_PARAM_STREAM, AudioManager.STREAM_NOTIFICATION);
            // Said twice, so it is heard even if the phone is in a pocket.
            tts.speak(text, TextToSpeech.QUEUE_FLUSH, params, "alert1");
            tts.playSilentUtterance(400, TextToSpeech.QUEUE_ADD, "gap");
            tts.speak(text, TextToSpeech.QUEUE_ADD, params, "alert2");
            done.await(6, TimeUnit.SECONDS);   // first one spoken
            CountDownLatch rest = new CountDownLatch(1);
            tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
                @Override public void onStart(String id) { }
                @Override public void onDone(String id) { if ("alert2".equals(id)) rest.countDown(); }
                @Override public void onError(String id) { rest.countDown(); }
            });
            rest.await(6, TimeUnit.SECONDS);
            return true;
        } catch (Exception e) {
            return false;
        } finally {
            if (holder[0] != null) {
                try {
                    holder[0].shutdown();
                } catch (Exception ignored) {
                }
            }
        }
    }

    static void makeChannel(Context c) {
        if (Build.VERSION.SDK_INT < 26) return;
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        if (nm == null) return;
        if (nm.getNotificationChannel(VOICE_CHANNEL) == null) {
            NotificationChannel v = new NotificationChannel(VOICE_CHANNEL, "Spoken order alerts", NotificationManager.IMPORTANCE_HIGH);
            v.setDescription("New pickups: the phone says \"New order to pickup\"");
            v.enableVibration(true);
            v.setVibrationPattern(new long[]{0, 300, 200, 300});
            v.setSound(null, null);
            nm.createNotificationChannel(v);
        }
        if (nm.getNotificationChannel(CHANNEL) != null) return;
        NotificationChannel ch = new NotificationChannel(CHANNEL, "Order alerts", NotificationManager.IMPORTANCE_HIGH);
        ch.setDescription("New pickups, ready orders and money to collect");
        ch.enableVibration(true);
        ch.setVibrationPattern(new long[]{0, 300, 200, 300});
        ch.setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION),
                new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION).build());
        nm.createNotificationChannel(ch);
    }

    static void show(Context c, int id, String title, String body, String url) {
        show(c, id, title, body, url, CHANNEL);
    }

    static void show(Context c, int id, String title, String body, String url, String channel) {
        makeChannel(c);
        Intent open = new Intent(c, MainActivity.class)
                .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(MainActivity.EXTRA_URL, url == null ? "" : url);
        PendingIntent tap = PendingIntent.getActivity(c, id, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder b = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(c, channel) : new Notification.Builder(c);
        b.setSmallIcon(R.drawable.ic_notify)
                .setContentTitle(title)
                .setContentText(body)
                .setStyle(new Notification.BigTextStyle().bigText(body))
                .setContentIntent(tap)
                .setAutoCancel(true)
                .setCategory(Notification.CATEGORY_MESSAGE)
                .setColor(0xFF1769AA)
                .setWhen(System.currentTimeMillis())
                .setShowWhen(true);
        if (Build.VERSION.SDK_INT < 26) {
            b.setPriority(Notification.PRIORITY_HIGH)
                    .setDefaults(VOICE_CHANNEL.equals(channel) ? Notification.DEFAULT_VIBRATE : Notification.DEFAULT_ALL);
        }
        NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
        try {
            if (nm != null) nm.notify(id, b.build());
        } catch (SecurityException ignored) {
            // alerts switched off by the runner
        }
    }
}
