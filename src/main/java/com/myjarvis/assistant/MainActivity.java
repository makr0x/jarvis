package com.myjarvis.assistant;

import android.Manifest;
import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.ClipData;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.BlurMaskFilter;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.speech.RecognitionListener;
import android.speech.RecognitionService;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.speech.tts.Voice;
import android.provider.MediaStore;
import androidx.core.content.FileProvider;
import java.io.File;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

public class MainActivity extends Activity {

    private static final int REQ_AUDIO = 1;
    private static final int REQ_CHATGPT_PHOTO = 2;
    private static final String CHATGPT_PACKAGE = "com.openai.chatgpt";
    private static final int BG = 0xFF03080F;
    private static final int CYAN = 0xFF00E5FF;

    private static final String[] WAKE_WORDS = {
            "джарвис", "джарвес", "жарвис", "чарвис", "джервис", "jarvis"
    };

    private OrbView orb;
    private TextView status;
    private TextView heard;
    private Button modeBtn;
    private Button prefixBtn;

    private SpeechRecognizer recognizer;
    private Intent recIntent;
    private TextToSpeech tts;
    private boolean ttsReady = false;

    private boolean continuous = false; // режим «всегда слушать»
    private boolean prefixEnabled = true; // требовать слово «Джарвис» перед командой
    private boolean active = false;     // идёт распознавание
    private boolean speaking = false;   // Джарвис говорит
    private boolean resumed = false;    // приложение на экране
    private boolean manual = false;     // запуск нажатием на сферу (слово Джарвис не нужно)
    private int clientErrorRetries = 0;
    private boolean starting = false;
    private int languageFallbackStage = 0; // 0=ru-RU, 1=ru, 2=язык по умолчанию службы
    private Runnable afterSpeech;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private Uri chatGptPhotoUri;

    // ------------------------------------------------------------------ lifecycle

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(BG);
        prefixEnabled = getPreferences(MODE_PRIVATE).getBoolean("prefix_enabled", true);
        buildUi();

        // Prefer Google's TTS engine when installed; otherwise use the system default.
        try {
            getPackageManager().getPackageInfo("com.google.android.tts", 0);
            tts = new TextToSpeech(this, this::onTtsInit, "com.google.android.tts");
        } catch (Exception ignored) {
            tts = new TextToSpeech(this, this::onTtsInit);
        }

        if (!hasMic()) {
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_AUDIO);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        if (continuous && hasMic() && !speaking) {
            startListening(false);
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        resumed = false;
        ui.removeCallbacksAndMessages(null);
        active = false;
        starting = false;
        if (recognizer != null) recognizer.cancel();
        if (tts != null && speaking) tts.stop();
        speaking = false;
        afterSpeech = null;
        if (orb != null) orb.setState(0);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (recognizer != null) {
            recognizer.destroy();
            recognizer = null;
        }
        if (tts != null) {
            tts.stop();
            tts.shutdown();
            tts = null;
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_AUDIO) {
            if (hasMic()) {
                setStatus("Микрофон разрешён. Нажмите на сферу и говорите.");
            } else {
                setStatus("Без доступа к микрофону я вас не услышу.");
            }
        }
    }

    // ------------------------------------------------------------------ UI

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);
        root.setPadding(dp(20), dp(16), dp(20), dp(16));

        TextView title = new TextView(this);
        title.setText("J.A.R.V.I.S");
        title.setTextColor(CYAN);
        title.setTextSize(28);
        title.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        title.setLetterSpacing(0.25f);
        title.setGravity(Gravity.CENTER);
        root.addView(title, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView sub = new TextView(this);
        sub.setText("ГОЛОСОВОЙ АССИСТЕНТ");
        sub.setTextColor(0x8800E5FF);
        sub.setTextSize(11);
        sub.setTypeface(Typeface.MONOSPACE);
        sub.setLetterSpacing(0.35f);
        sub.setGravity(Gravity.CENTER);
        root.addView(sub, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        prefixBtn = new Button(this);
        prefixBtn.setAllCaps(false);
        prefixBtn.setStateListAnimator(null);
        prefixBtn.setTextColor(CYAN);
        prefixBtn.setTextSize(12);
        prefixBtn.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        GradientDrawable prefixBg = new GradientDrawable();
        prefixBg.setCornerRadius(dp(12));
        prefixBg.setStroke(dp(1), CYAN);
        prefixBg.setColor(0x2200E5FF);
        prefixBtn.setBackground(prefixBg);
        updatePrefixButton();
        prefixBtn.setOnClickListener(v -> togglePrefix());
        LinearLayout.LayoutParams prefixP = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(44));
        prefixP.topMargin = dp(10);
        root.addView(prefixBtn, prefixP);

        orb = new OrbView(this);
        orb.setOnClickListener(v -> {
            if (speaking) return;
            if (active) {
                stopListening();
                setStatus("Нажмите на сферу и говорите");
            } else {
                startListening(true);
            }
        });
        root.addView(orb, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        status = new TextView(this);
        status.setText("Инициализация систем...");
        status.setTextColor(0xFFE0FBFF);
        status.setTextSize(16);
        status.setTypeface(Typeface.MONOSPACE);
        status.setGravity(Gravity.CENTER);
        root.addView(status, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        heard = new TextView(this);
        heard.setText(" ");
        heard.setTextColor(0x9900E5FF);
        heard.setTextSize(13);
        heard.setTypeface(Typeface.MONOSPACE, Typeface.ITALIC);
        heard.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams hp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hp.topMargin = dp(6);
        root.addView(heard, hp);

        TextView hints = new TextView(this);
        hints.setText("«Джарвис, открой нейронку»\n«Джарвис, открой ChatGPT»\n«Джарвис, открой впн»\n«Джарвис, закрой приложение»");
        hints.setTextColor(0x6600E5FF);
        hints.setTextSize(12);
        hints.setTypeface(Typeface.MONOSPACE);
        hints.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams hintP = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hintP.topMargin = dp(14);
        root.addView(hints, hintP);

        modeBtn = new Button(this);
        modeBtn.setAllCaps(false);
        modeBtn.setStateListAnimator(null);
        modeBtn.setTextColor(CYAN);
        modeBtn.setTextSize(13);
        modeBtn.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        GradientDrawable gd = new GradientDrawable();
        gd.setCornerRadius(dp(14));
        gd.setStroke(dp(1), CYAN);
        gd.setColor(0x2200E5FF);
        modeBtn.setBackground(gd);
        updateModeButton();
        modeBtn.setOnClickListener(v -> toggleContinuous());
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(52));
        bp.topMargin = dp(16);
        root.addView(modeBtn, bp);

        setContentView(root);
    }

    private void updatePrefixButton() {
        prefixBtn.setText(prefixEnabled
                ? "ПРЕФИКС «ДЖАРВИС»: ВКЛ"
                : "ПРЕФИКС «ДЖАРВИС»: ВЫКЛ");
    }

    private void togglePrefix() {
        prefixEnabled = !prefixEnabled;
        getPreferences(MODE_PRIVATE).edit().putBoolean("prefix_enabled", prefixEnabled).apply();
        updatePrefixButton();
        setStatus(prefixEnabled
                ? "Для команд нужно слово «Джарвис»"
                : "Префикс отключён. Можно говорить команды сразу");
    }

    private void updateModeButton() {
        modeBtn.setText(continuous
                ? "ВСЕГДА СЛУШАТЬ («Джарвис…»): ВКЛ"
                : "ВСЕГДА СЛУШАТЬ («Джарвис…»): ВЫКЛ");
    }

    private void setStatus(String s) {
        if (status != null) status.setText(s);
    }

    private boolean hasMic() {
        return checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
    }

    private void toggleContinuous() {
        if (!hasMic()) {
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_AUDIO);
            return;
        }
        continuous = !continuous;
        updateModeButton();
        if (continuous) {
            if (!speaking) startListening(false);
        } else {
            stopListening();
            setStatus("Нажмите на сферу и говорите");
        }
    }

    // ------------------------------------------------------------------ голос (TTS)

    private void onTtsInit(int st) {
        if (tts == null) return;
        if (st != TextToSpeech.SUCCESS) {
            setStatus("Голосовой движок недоступен");
            return;
        }
        int r = tts.setLanguage(new Locale("ru", "RU"));
        ttsReady = (r != TextToSpeech.LANG_MISSING_DATA && r != TextToSpeech.LANG_NOT_SUPPORTED);
        if (!ttsReady) {
            setStatus("Установите русский голос: Настройки → Синтез речи");
        }
        pickRussianVoice();
        tts.setPitch(0.88f);       // спокойный низкий тембр в пределах выбранного голоса
        tts.setSpeechRate(0.88f);  // ровная, спокойная подача
        tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
            @Override
            public void onStart(String utteranceId) {
            }

            @Override
            public void onDone(String utteranceId) {
                ui.post(MainActivity.this::speechFinished);
            }

            @Override
            public void onError(String utteranceId) {
                ui.post(MainActivity.this::speechFinished);
            }
        });

        ui.postDelayed(() -> {
            if (resumed && hasMic() && !active && !speaking) {
                say("Системы запущены. Я слушаю вас.", () -> startListening(true));
            }
        }, 400);
    }

    private void pickRussianVoice() {
        try {
            Set<Voice> voices = tts.getVoices();
            if (voices == null) return;
            Voice best = null;
            int bestScore = Integer.MIN_VALUE;
            for (Voice v : voices) {
                if (!"ru".equals(v.getLocale().getLanguage())) continue;
                String name = v.getName().toLowerCase(Locale.ROOT);
                if (name.contains("female") || name.contains("ruf")
                        || name.contains("standard-a") || name.contains("standard-c")
                        || name.contains("standard-e") || name.contains("wavenet-a")
                        || name.contains("wavenet-c") || name.contains("wavenet-e")) continue;
                // Google Android TTS Russian male voices commonly contain "rud".
                boolean explicitMale = name.contains("rud") || name.contains("male")
                        || name.contains("standard-d") || name.contains("wavenet-d");
                if (!explicitMale) continue;
                int score = (name.contains("rud") ? 100 : 50)
                        + (v.isNetworkConnectionRequired() ? 0 : 20)
                        + v.getQuality();
                if (score > bestScore) {
                    best = v;
                    bestScore = score;
                }
            }
            if (best != null) {
                // setLanguage() resets the selected voice to the engine default,
                // so set the explicit voice only after choosing its locale.
                tts.setLanguage(best.getLocale());
                tts.setVoice(best);
                tts.setPitch(0.88f);
                tts.setSpeechRate(0.88f);
            } else {
                setStatus("В Google TTS не найден установленный русский мужской голос. Его нужно загрузить в настройках синтеза речи.");
            }
        } catch (Exception ignored) {
        }
    }

    private void say(String text, Runnable after) {
        setStatus(text);
        if (!ttsReady || tts == null) {
            if (after != null) ui.post(after);
            else ui.post(this::afterListen);
            return;
        }
        speaking = true;
        afterSpeech = after;
        active = false;
        if (recognizer != null) recognizer.cancel();
        orb.setState(2);
        int res = tts.speak(text, TextToSpeech.QUEUE_FLUSH, new Bundle(), "jv" + System.nanoTime());
        if (res == TextToSpeech.ERROR) speechFinished();
    }

    private void speechFinished() {
        speaking = false;
        orb.setState(0);
        Runnable r = afterSpeech;
        afterSpeech = null;
        if (r != null) r.run();
        else afterListen();
    }

    // ------------------------------------------------------------------ распознавание речи

    private void startListening(boolean isManual) {
        if (active || starting || speaking) return;
        if (!hasMic()) {
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_AUDIO);
            return;
        }
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            setStatus("Распознавание речи недоступно. Установите приложение «Google».");
            return;
        }
        manual = isManual;
        if (recognizer == null) {
            // Use Android's selected default recognition provider. Do not force
            // the Google component: OEM firmware may expose it but reject direct binding.
            recognizer = SpeechRecognizer.createSpeechRecognizer(this);
            recognizer.setRecognitionListener(listener);
        }
        recIntent = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        recIntent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        if (languageFallbackStage == 0) {
            recIntent.putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ru-RU");
            recIntent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "ru-RU");
        } else if (languageFallbackStage == 1) {
            recIntent.putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ru");
            recIntent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "ru");
        } else {
            // Final fallback: omit both locale extras and let the system-selected
            // recognition provider use its own configured/default language.
        }
        recIntent.putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, false);
        recIntent.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true);
        recIntent.putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 4);
        active = true;
        starting = true;
        orb.setState(1);
        setStatus(isManual ? "Слушаю..." : "Жду слово «Джарвис»...");
        // On some Realme firmware the recognition service needs a moment to bind.
        ui.postDelayed(() -> {
            if (!active || !starting || recognizer == null || !resumed) return;
            starting = false;
            try {
                recognizer.startListening(recIntent);
            } catch (RuntimeException e) {
                active = false;
                recreateRecognizer();
                setStatus("Не удалось запустить распознавание. Нажмите на сферу ещё раз.");
                orb.setState(0);
            }
        }, 350);
    }

    private ComponentName findGoogleRecognitionService() {
        if (android.os.Build.VERSION.SDK_INT < 31) return null;
        try {
            Intent query = new Intent(RecognitionService.SERVICE_INTERFACE);
            List<ResolveInfo> services = getPackageManager().queryIntentServices(query, PackageManager.MATCH_ALL);
            for (ResolveInfo info : services) {
                if (info.serviceInfo != null
                        && "com.google.android.googlequicksearchbox".equals(info.serviceInfo.packageName)) {
                    return new ComponentName(info.serviceInfo.packageName, info.serviceInfo.name);
                }
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    private void recreateRecognizer() {
        starting = false;
        active = false;
        if (recognizer != null) {
            try { recognizer.cancel(); } catch (Exception ignored) { }
            try { recognizer.destroy(); } catch (Exception ignored) { }
            recognizer = null;
        }
    }

    private void stopListening() {
        active = false;
        starting = false;
        if (recognizer != null) recognizer.cancel();
        orb.setState(speaking ? 2 : 0);
    }

    private void afterListen() {
        orb.setState(speaking ? 2 : 0);
        if (continuous && resumed && !speaking) {
            setStatus("Жду слово «Джарвис»...");
            ui.postDelayed(() -> {
                if (continuous && resumed && !speaking && !active) startListening(false);
            }, 400);
        } else if (!speaking) {
            setStatus("Нажмите на сферу и говорите");
        }
    }

    private final RecognitionListener listener = new RecognitionListener() {
        @Override
        public void onReadyForSpeech(Bundle params) {
            starting = false;
            clientErrorRetries = 0;
            setStatus("Микрофон готов. Говорите...");
        }

        @Override
        public void onBeginningOfSpeech() {
            setStatus("Речь обнаружена, распознаю...");
        }

        @Override
        public void onRmsChanged(float rmsdB) {
            orb.setLevel(rmsdB);
        }

        @Override
        public void onBufferReceived(byte[] buffer) {
        }

        @Override
        public void onEndOfSpeech() {
        }

        @Override
        public void onEvent(int eventType, Bundle params) {
        }

        @Override
        public void onPartialResults(Bundle partialResults) {
            ArrayList<String> p = partialResults.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
            if (p != null && !p.isEmpty()) heard.setText("«" + p.get(0) + "»");
        }

        @Override
        public void onError(int error) {
            active = false;
            starting = false;
            if (speaking) return;
            if (error == SpeechRecognizer.ERROR_CLIENT) {
                orb.setState(0);
                // Recreate the recognizer: ERROR_CLIENT may leave its service connection unusable.
                recreateRecognizer();
                if (clientErrorRetries < 2 && resumed && (continuous || manual)) {
                    clientErrorRetries++;
                    setStatus("Перезапускаю службу распознавания (" + clientErrorRetries + "/2)...");
                    ui.postDelayed(() -> {
                        if (resumed && !speaking && !active && (continuous || manual)) {
                            startListening(manual && !continuous);
                        }
                    }, 1500);
                } else {
                    setStatus("Служба распознавания завершилась с ошибкой. Перезапустите Jarvis.");
                }
                return;
            }
            if (error == 12 || error == 13) {
                // 12 = LANGUAGE_NOT_SUPPORTED, 13 = LANGUAGE_UNAVAILABLE.
                // Try ru-RU, then ru, then let the recognition provider choose
                // its installed locale instead of retrying the same unavailable tag.
                orb.setState(0);
                if (languageFallbackStage < 2 && resumed && (continuous || manual)) {
                    languageFallbackStage++;
                    recreateRecognizer();
                    recIntent = null;
                    String fallback = languageFallbackStage == 1 ? "ru" : "автоопределение службы";
                    setStatus("Язык недоступен. Пробую вариант: " + fallback + "...");
                    ui.postDelayed(() -> {
                        if (resumed && !speaking && !active && (continuous || manual)) startListening(manual && !continuous);
                    }, 700);
                } else {
                    setStatus("Служба распознавания отклонила русский язык (ошибка " + error + "). Проверьте язык службы распознавания Android.");
                }
                return;
            }
            if (error == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) {
                orb.setState(0);
                setStatus("Нет доступа к микрофону. Разрешите его в настройках Android.");
                return;
            }
            if (error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT) {
                if (manual && !continuous) {
                    orb.setState(0);
                    setStatus("Не расслышал. Нажмите на сферу и повторите.");
                } else {
                    afterListen();
                }
                return;
            }
            if (error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY) {
                if (recognizer != null) recognizer.cancel();
                ui.postDelayed(() -> {
                    if (resumed && !speaking && !active && (continuous || manual)) startListening(manual);
                }, 800);
                return;
            }
            orb.setState(0);
            setStatus("Ошибка распознавания (" + error + "). Нужен интернет или приложение Google.");
            if (continuous && resumed) {
                ui.postDelayed(() -> {
                    if (continuous && resumed && !speaking && !active) startListening(false);
                }, 2000);
            }
        }

        @Override
        public void onResults(Bundle results) {
            active = false;
            starting = false;
            ArrayList<String> r = results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
            if (r == null || r.isEmpty()) {
                if (manual && !continuous) {
                    orb.setState(0);
                    setStatus("Не удалось распознать речь. Проверьте язык и службу Google.");
                } else {
                    afterListen();
                }
                return;
            }
            handleSpeech(r);
        }
    };

    // ------------------------------------------------------------------ команды

    private static String norm(String s) {
        s = s.toLowerCase(Locale.ROOT).replace('ё', 'е');
        s = s.replaceAll("[^a-zа-я0-9 ]", " ");
        return s.replaceAll("\\s+", " ").trim();
    }

    private static boolean hasWake(String t) {
        for (String w : WAKE_WORDS) if (t.contains(w)) return true;
        return false;
    }

    private static String stripWake(String t) {
        for (String w : WAKE_WORDS) {
            int i = t.indexOf(w);
            if (i >= 0) return t.substring(i + w.length()).trim();
        }
        return t;
    }

    /** 1 = закрыть приложение, 2 = ChatGPT с камерой, 3 = VPN (Incy), 0 = не команда */
    private static int match(String c) {
        boolean open = c.contains("откр") || c.contains("запуст") || c.contains("включ");
        if (c.contains("закр") && (c.contains("прилож") || c.contains("себя") || c.contains("джарвис"))) {
            return 1;
        }
        if (c.contains("нейро") || c.contains("chatgpt") || c.contains("чат гпт")
                || c.contains("чатгпт") || c.contains("искусственный интеллект")) {
            return open ? 2 : 0;
        }
        if (open && (c.contains("ассистент") || c.contains("assistant")
                || c.contains("голосовой помощник"))) {
            return 4;
        }
        if (open && (c.contains("впн") || c.contains("vpn") || c.contains("в п н")
                || c.contains("вэпэен") || c.contains("вэпээн"))) {
            return 3;
        }
        return 0;
    }

    private void handleSpeech(List<String> alternatives) {
        String first = alternatives.get(0);
        heard.setText("«" + first + "»");

        for (String a : alternatives) {
            String t = norm(a);
            boolean wake = hasWake(t);
            String withoutWake = stripWake(t);
            boolean greeting = withoutWake.contains("привет") || withoutWake.contains("здравствуй")
                    || withoutWake.contains("доброе утро") || withoutWake.contains("как дела")
                    || withoutWake.contains("как ты") || withoutWake.contains("спасибо");
            if (continuous && !manual && prefixEnabled && !wake && !greeting) continue;
            int id = match(withoutWake);
            if (id != 0) {
                runCommand(id);
                return;
            }
        }

        String t = norm(stripWake(norm(first)));
        if (t.contains("привет") || t.contains("здравствуй") || t.contains("доброе утро")
                || t.contains("добрый день") || t.contains("добрый вечер")) {
            say("Здравствуйте. Рад вас слышать. Все системы работают штатно. Чем могу помочь?", null);
        } else if (t.contains("как дела") || t.contains("как ты") || t.contains("как поживаешь")) {
            say("Благодарю за вопрос. Все системы в норме. Готов к выполнению ваших команд.", null);
        } else if (t.contains("что нового") || t.contains("как обстановка")) {
            say("Ничего чрезвычайного. Системы функционируют штатно. Ожидаю ваших указаний.", null);
        } else if (t.contains("кто ты") || t.contains("что ты такое")) {
            say("Я Джарвис, ваш голосовой помощник. Могу запускать приложения и выполнять доступные команды.", null);
        } else if (t.contains("что умеешь") || t.contains("твои функции")) {
            say("Я умею распознавать ваши команды, открывать приложения и отвечать на простые вопросы.", null);
        } else if (t.contains("спасибо")) {
            say("Всегда к вашим услугам.", null);
        } else if (t.contains("пока") || t.contains("до свидания")) {
            say("До связи. Буду готов, когда понадоблюсь.", null);
        } else if (manual || hasWake(norm(first))) {
            say("Не понял команду. Повторите, пожалуйста.", null);
        } else {
            afterListen();
        }
    }

    private void runCommand(int id) {
        switch (id) {
            case 1:
                say("Закрываю приложение. До связи.", this::finishAndRemoveTask);
                break;
            case 2:
                say("Выполняю. Открываю камеру. После снимка передам фотографию в ChatGPT.", this::openChatGPTCamera);
                // Если движок озвучки зависнет, не оставляем команду без действия.
                ui.postDelayed(() -> {
                    if (speaking && afterSpeech != null) {
                        if (tts != null) tts.stop();
                        speechFinished();
                    }
                }, 2200);
                break;
            case 3:
                say("Выполняю. Запускаю VPN.", this::openVpn);
                break;
            case 4:
                say("Выполняю. Запускаю Google Assistant.", this::openGoogleAssistant);
                break;
            default:
                afterListen();
        }
    }

    /** Opens the phone camera, then shares the captured photo directly into ChatGPT. */
    private void openChatGPTCamera() {
        try {
            File pictures = getExternalFilesDir(android.os.Environment.DIRECTORY_PICTURES);
            if (pictures == null) {
                setStatus("Не удалось подготовить место для фотографии.");
                return;
            }
            if (!pictures.exists() && !pictures.mkdirs()) {
                setStatus("Не удалось создать папку для фотографии.");
                return;
            }
            File photo = File.createTempFile("jarvis_chatgpt_", ".jpg", pictures);
            chatGptPhotoUri = FileProvider.getUriForFile(
                    this, getPackageName() + ".fileprovider", photo);

            Intent camera = new Intent(MediaStore.ACTION_IMAGE_CAPTURE);
            camera.putExtra(MediaStore.EXTRA_OUTPUT, chatGptPhotoUri);
            camera.setClipData(ClipData.newUri(getContentResolver(), "JARVIS photo", chatGptPhotoUri));
            camera.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
            startActivityForResult(camera, REQ_CHATGPT_PHOTO);
            setStatus("Камера открыта. Сделайте снимок — я передам его в ChatGPT.");
        } catch (ActivityNotFoundException e) {
            setStatus("На телефоне не найдено приложение камеры.");
        } catch (Exception e) {
            setStatus("Не удалось открыть камеру: " + e.getMessage());
        }
    }

    private void sharePhotoToChatGPT() {
        if (chatGptPhotoUri == null) {
            setStatus("Фотография не найдена. Повторите команду.");
            return;
        }
        try {
            Intent share = new Intent(Intent.ACTION_SEND);
            share.setType("image/jpeg");
            share.putExtra(Intent.EXTRA_STREAM, chatGptPhotoUri);
            share.setClipData(ClipData.newUri(getContentResolver(), "Фото для ChatGPT", chatGptPhotoUri));
            share.setPackage(CHATGPT_PACKAGE);
            share.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(share);
            setStatus("Фотография передана в ChatGPT. Нажмите «Отправить» в чате.");
        } catch (ActivityNotFoundException e) {
            setStatus("Приложение ChatGPT не установлено. Установите его и повторите команду.");
        } catch (Exception e) {
            setStatus("Не удалось передать фотографию в ChatGPT.");
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_CHATGPT_PHOTO) {
            if (resultCode == RESULT_OK) {
                sharePhotoToChatGPT();
            } else {
                setStatus("Съёмка отменена. Скажите «Джарвис, открой нейронку», чтобы повторить.");
            }
        }
    }

    /** Opens the Android assistant handler, preferring the Google app. */
    private void openGoogleAssistant() {
        final String googlePackage = "com.google.android.googlequicksearchbox";
        try {
            Intent assist = new Intent(Intent.ACTION_ASSIST);
            assist.setPackage(googlePackage);
            assist.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(assist);
            setStatus("Запускаю Google Assistant...");
            return;
        } catch (Exception ignored) {
        }
        try {
            Intent voice = new Intent("android.intent.action.VOICE_COMMAND");
            voice.setPackage(googlePackage);
            voice.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(voice);
            setStatus("Запускаю голосовой помощник Google...");
            return;
        } catch (Exception ignored) {
        }
        try {
            Intent launch = getPackageManager().getLaunchIntentForPackage(googlePackage);
            if (launch != null) {
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(launch);
                setStatus("Google открыт. Запустите Assistant кнопкой микрофона.");
                return;
            }
            setStatus("Google Assistant недоступен. Проверьте, что Google включён.");
        } catch (Exception e) {
            setStatus("Не удалось запустить Google Assistant.");
        }
    }

    /** Сначала ищет Incy, затем установленное приложение с названием VPN. */
    private void openVpn() {
        PackageManager pm = getPackageManager();
        Intent main = new Intent(Intent.ACTION_MAIN);
        main.addCategory(Intent.CATEGORY_LAUNCHER);
        List<ResolveInfo> apps = pm.queryIntentActivities(main, 0);
        ResolveInfo vpnFallback = null;
        for (ResolveInfo ri : apps) {
            String label = String.valueOf(ri.loadLabel(pm)).toLowerCase(Locale.ROOT);
            String pkg = ri.activityInfo.packageName.toLowerCase(Locale.ROOT);
            if (label.contains("incy") || label.contains("инси") || pkg.contains("incy")) {
                launchApp(ri.activityInfo.packageName);
                return;
            }
            if (vpnFallback == null && (label.contains("vpn") || label.contains("впн") || pkg.contains("vpn"))) {
                vpnFallback = ri;
            }
        }
        if (vpnFallback != null) {
            launchApp(vpnFallback.activityInfo.packageName);
            return;
        }
        say("Не нашёл установленное VPN-приложение.", null);
    }

    private void launchApp(String packageName) {
        try {
            Intent launch = getPackageManager().getLaunchIntentForPackage(packageName);
            if (launch != null) {
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(launch);
            } else {
                say("Не удалось запустить приложение.", null);
            }
        } catch (ActivityNotFoundException e) {
            say("Не удалось запустить приложение.", null);
        }
    }

    // ------------------------------------------------------------------ анимированная сфера

    static class OrbView extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path tri = new Path();
        private float t = 0f;
        private float level = 0f;
        private float target = 0f;
        private int state = 0; // 0 покой, 1 слушаю, 2 говорю
        private long last = 0;

        OrbView(Context c) {
            super(c);
            setLayerType(LAYER_TYPE_SOFTWARE, null);
        }

        void setState(int s) {
            state = s;
        }

        void setLevel(float rms) {
            target = Math.max(0f, Math.min(1f, (rms + 2f) / 12f));
        }

        private static int alpha(int color, float a) {
            a = Math.max(0f, Math.min(1f, a));
            return (Math.round(a * 255) << 24) | (color & 0x00FFFFFF);
        }

        @Override
        protected void onDraw(Canvas c) {
            long now = SystemClock.uptimeMillis();
            float dt = last == 0 ? 0.016f : Math.min(0.05f, (now - last) / 1000f);
            last = now;
            t += dt;
            level += (target - level) * 0.2f;
            target *= 0.95f;

            float cx = getWidth() / 2f;
            float cy = getHeight() / 2f;
            float R = Math.min(getWidth(), getHeight()) * 0.40f;
            if (R <= 0) {
                postInvalidateOnAnimation();
                return;
            }

            float speed = state == 0 ? 18f : (state == 1 ? 55f : 90f);
            float pulse;
            if (state == 0) pulse = 0.45f + 0.15f * (float) Math.sin(t * 1.5f);
            else if (state == 1) pulse = 0.55f + level * 0.9f;
            else pulse = 0.65f + 0.3f * Math.abs((float) Math.sin(t * 7f));
            int color = state == 2 ? 0xFF7DF3FF : 0xFF00E5FF;

            // свечение
            p.setStyle(Paint.Style.FILL);
            p.setMaskFilter(null);
            p.setShader(new RadialGradient(cx, cy, R * 1.25f,
                    new int[]{alpha(color, 0.55f * pulse), alpha(color, 0.16f * pulse), 0x00000000},
                    new float[]{0f, 0.6f, 1f}, Shader.TileMode.CLAMP));
            c.drawCircle(cx, cy, R * 1.25f, p);
            p.setShader(null);

            // ядро
            p.setColor(alpha(0xFFFFFFFF, 0.85f));
            p.setMaskFilter(new BlurMaskFilter(R * 0.10f, BlurMaskFilter.Blur.NORMAL));
            c.drawCircle(cx, cy, R * 0.20f * (0.9f + 0.25f * pulse), p);
            p.setMaskFilter(null);

            // треугольник реактора
            tri.reset();
            float tr = R * 0.42f;
            float ta = -t * speed * 0.8f;
            for (int i = 0; i < 3; i++) {
                double ang = Math.toRadians(ta + i * 120 - 90);
                float x = cx + tr * (float) Math.cos(ang);
                float y = cy + tr * (float) Math.sin(ang);
                if (i == 0) tri.moveTo(x, y);
                else tri.lineTo(x, y);
            }
            tri.close();
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(R * 0.012f + 1.5f);
            p.setColor(alpha(color, 0.8f));
            c.drawPath(tri, p);

            // внутреннее тонкое кольцо
            p.setStrokeWidth(2f);
            p.setColor(alpha(color, 0.35f));
            c.drawCircle(cx, cy, R * 0.62f, p);

            // кольцо 2 — против часовой
            RectF o2 = new RectF(cx - R * 0.80f, cy - R * 0.80f, cx + R * 0.80f, cy + R * 0.80f);
            p.setStrokeWidth(R * 0.022f);
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setColor(alpha(color, 0.75f));
            for (int k = 0; k < 6; k++) {
                c.drawArc(o2, -t * speed * 1.4f + k * 60f, 34f, false, p);
            }

            // кольцо 1 — по часовой
            RectF o1 = new RectF(cx - R, cy - R, cx + R, cy + R);
            p.setStrokeWidth(R * 0.035f);
            p.setColor(alpha(color, 0.95f));
            for (int k = 0; k < 4; k++) {
                c.drawArc(o1, t * speed + k * 90f, 62f, false, p);
            }
            p.setStrokeCap(Paint.Cap.BUTT);

            // риски по окружности
            p.setStrokeWidth(2f);
            float rot = t * speed * 0.25f;
            for (int i = 0; i < 72; i++) {
                boolean major = (i % 6 == 0);
                double ang = Math.toRadians(rot + i * 5);
                float r1 = R * 1.08f;
                float r2 = R * (major ? 1.16f : 1.12f);
                p.setColor(alpha(color, major ? 0.7f : 0.3f));
                c.drawLine(cx + r1 * (float) Math.cos(ang), cy + r1 * (float) Math.sin(ang),
                        cx + r2 * (float) Math.cos(ang), cy + r2 * (float) Math.sin(ang), p);
            }

            postInvalidateOnAnimation();
        }
    }
}
