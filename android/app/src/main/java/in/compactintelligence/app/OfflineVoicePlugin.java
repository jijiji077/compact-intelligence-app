package in.compactintelligence.app;

import android.Manifest;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.speech.ModelDownloadListener;
import android.speech.RecognitionListener;
import android.speech.RecognitionSupport;
import android.speech.RecognitionSupportCallback;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.speech.tts.Voice;
import android.util.Log;

import com.getcapacitor.JSObject;
import com.getcapacitor.PermissionState;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;
import com.getcapacitor.annotation.Permission;
import com.getcapacitor.annotation.PermissionCallback;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Native Capacitor bridge exposing zero-cost offline Android TTS ({@link TextToSpeech})
 * and on-device STT ({@link SpeechRecognizer}) via Google Speech Services.
 */
@CapacitorPlugin(
    name = "OfflineVoice",
    permissions = {
        @Permission(
            strings = { Manifest.permission.RECORD_AUDIO },
            alias = "microphone"
        )
    }
)
public class OfflineVoicePlugin extends Plugin {
    private static final String TAG = "OfflineVoicePlugin";
    private static final String GOOGLE_TTS_PACKAGE = "com.google.android.tts";
    private static final int TTS_CHUNK_MAX_CHARS = 3400;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final AtomicInteger idSeq = new AtomicInteger(1);

    private final Object ttsLock = new Object();
    private TextToSpeech tts;
    private boolean ttsInitializing = false;
    private boolean ttsReady = false;
    private Runnable pendingSpeakTask = null;
    private volatile String activeTtsBatchId = null;
    private volatile String activeTtsFinalChunkId = null;
    private volatile boolean activeTtsStarted = false;

    private SpeechRecognizer speechRecognizer;
    private volatile String activeSttSessionId = null;
    private volatile String sttLastPartial = "";
    private volatile boolean sttStopRequested = false;

    @PluginMethod
    public void getCapabilities(PluginCall call) {
        mainHandler.post(() -> {
            Context ctx = getContext();
            boolean sttAvailable = SpeechRecognizer.isRecognitionAvailable(ctx);
            boolean onDeviceStt = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
                && SpeechRecognizer.isOnDeviceRecognitionAvailable(ctx);

            JSObject out = new JSObject();
            out.put("ttsSupported", true);
            out.put("sttSupported", sttAvailable || onDeviceStt);
            out.put("onDeviceSttSupported", onDeviceStt);
            out.put("micPermission", getPermissionState("microphone").toString().toLowerCase(Locale.US));
            call.resolve(out);
        });
    }

    @PluginMethod
    public void speak(PluginCall call) {
        final String rawText = call.getString("text", "");
        final String text = rawText != null ? rawText.trim() : "";
        final String lang = call.getString("language", Locale.getDefault().toLanguageTag());

        if (text.isEmpty()) {
            call.reject("Speak text is empty");
            return;
        }

        final String batchId = "tts_" + idSeq.getAndIncrement();
        mainHandler.post(() -> ensureTtsInitialized(
            () -> enqueueTtsSpeak(batchId, text, lang, call),
            () -> {
                emitTtsEvent(batchId, "ended", "error", "Offline speech synthesis unavailable on device");
                call.reject("Text-to-speech engine failed to initialize");
            }
        ));
    }

    @PluginMethod
    public void stopSpeaking(PluginCall call) {
        mainHandler.post(() -> {
            String prevBatch = activeTtsBatchId;
            clearTtsBatchState();
            synchronized (ttsLock) {
                pendingSpeakTask = null;
                if (tts != null) {
                    try {
                        tts.stop();
                    } catch (Exception ignored) {
                        // Ignore teardown race
                    }
                }
            }
            if (prevBatch != null) {
                emitTtsEvent(prevBatch, "ended", "cancelled", null);
            }
            JSObject out = new JSObject();
            out.put("ok", true);
            call.resolve(out);
        });
    }

    @PluginMethod
    public void startDictation(PluginCall call) {
        if (getPermissionState("microphone") != PermissionState.GRANTED) {
            requestPermissionForAlias("microphone", call, "handleMicrophonePermission");
            return;
        }
        startDictationWithPermission(call);
    }

    @PermissionCallback
    private void handleMicrophonePermission(PluginCall call) {
        if (getPermissionState("microphone") == PermissionState.GRANTED) {
            startDictationWithPermission(call);
        } else {
            call.reject("Microphone permission denied. Enable Microphone access in Android Settings.");
        }
    }

    @PluginMethod
    public void stopDictation(PluginCall call) {
        final String sessionId = call.getString("sessionId");
        mainHandler.post(() -> {
            if (speechRecognizer != null && (sessionId == null || sessionId.equals(activeSttSessionId))) {
                sttStopRequested = true;
                try {
                    speechRecognizer.stopListening();
                } catch (Exception e) {
                    Log.w(TAG, "stopListening failed: " + e.getMessage());
                }
            }
            JSObject out = new JSObject();
            out.put("ok", true);
            call.resolve(out);
        });
    }

    @PluginMethod
    public void cancelDictation(PluginCall call) {
        final String sessionId = call.getString("sessionId");
        mainHandler.post(() -> {
            String cancelledId = activeSttSessionId;
            if (sessionId == null || sessionId.equals(activeSttSessionId)) {
                teardownRecognizerLocked();
                if (cancelledId != null) {
                    emitSttEnded(cancelledId, "cancelled", sttLastPartial, null);
                }
            }
            JSObject out = new JSObject();
            out.put("ok", true);
            call.resolve(out);
        });
    }

    private void ensureTtsInitialized(Runnable onReady, Runnable onFailed) {
        synchronized (ttsLock) {
            if (ttsReady && tts != null) {
                onReady.run();
                return;
            }
            pendingSpeakTask = onReady;
            if (ttsInitializing) {
                return;
            }
            ttsInitializing = true;
        }

        final Context appCtx = getContext().getApplicationContext();
        TextToSpeech.OnInitListener listener = new TextToSpeech.OnInitListener() {
            private boolean triedSystemFallback = false;

            @Override
            public void onInit(int status) {
                if (status != TextToSpeech.SUCCESS) {
                    if (!triedSystemFallback) {
                        triedSystemFallback = true;
                        TextToSpeech retry = new TextToSpeech(appCtx, this);
                        synchronized (ttsLock) {
                            tts = retry;
                        }
                        return;
                    }
                    Runnable failTask;
                    synchronized (ttsLock) {
                        ttsInitializing = false;
                        ttsReady = false;
                        pendingSpeakTask = null;
                        failTask = onFailed;
                    }
                    mainHandler.post(failTask);
                    return;
                }

                Runnable readyTask;
                synchronized (ttsLock) {
                    ttsInitializing = false;
                    ttsReady = true;
                    attachTtsProgressListenerLocked(tts);
                    readyTask = pendingSpeakTask;
                    pendingSpeakTask = null;
                }
                if (readyTask != null) {
                    mainHandler.post(readyTask);
                }
            }
        };

        TextToSpeech instance = new TextToSpeech(appCtx, listener, GOOGLE_TTS_PACKAGE);
        synchronized (ttsLock) {
            tts = instance;
        }
    }

    private void attachTtsProgressListenerLocked(TextToSpeech engine) {
        if (engine == null) return;
        engine.setOnUtteranceProgressListener(new UtteranceProgressListener() {
            @Override
            public void onStart(String utteranceId) {
                String batch = activeTtsBatchId;
                if (batch != null && utteranceId != null && utteranceId.startsWith(batch + "_") && !activeTtsStarted) {
                    activeTtsStarted = true;
                    emitTtsEvent(batch, "running", null, null);
                }
            }

            @Override
            public void onDone(String utteranceId) {
                String batch = activeTtsBatchId;
                if (batch != null && utteranceId != null && utteranceId.equals(activeTtsFinalChunkId)) {
                    clearTtsBatchState();
                    emitTtsEvent(batch, "ended", "finished", null);
                }
            }

            @Override
            @SuppressWarnings("deprecation")
            public void onError(String utteranceId) {
                onError(utteranceId, TextToSpeech.ERROR);
            }

            @Override
            public void onError(String utteranceId, int errorCode) {
                String batch = activeTtsBatchId;
                if (batch != null && utteranceId != null && utteranceId.startsWith(batch + "_")) {
                    clearTtsBatchState();
                    emitTtsEvent(batch, "ended", "error", "TTS error " + errorCode);
                }
            }

            @Override
            public void onStop(String utteranceId, boolean interrupted) {
                String batch = activeTtsBatchId;
                if (batch != null && utteranceId != null && utteranceId.startsWith(batch + "_")) {
                    clearTtsBatchState();
                    emitTtsEvent(batch, "ended", "cancelled", null);
                }
            }
        });
    }

    private void enqueueTtsSpeak(String batchId, String text, String langTag, PluginCall call) {
        TextToSpeech engine;
        synchronized (ttsLock) {
            engine = tts;
            if (engine == null || !ttsReady) {
                call.reject("TTS engine not ready");
                return;
            }
        }

        Locale locale = (langTag != null && !langTag.isEmpty())
            ? Locale.forLanguageTag(langTag)
            : Locale.getDefault();
        selectBestOfflineVoice(engine, locale);

        List<String> chunks = splitSpeechChunks(text, Math.min(TTS_CHUNK_MAX_CHARS, TextToSpeech.getMaxSpeechInputLength() - 100));
        if (chunks.isEmpty()) {
            call.reject("Nothing to speak");
            return;
        }

        activeTtsBatchId = batchId;
        activeTtsStarted = false;
        activeTtsFinalChunkId = batchId + "_" + (chunks.size() - 1);

        try {
            engine.stop();
        } catch (Exception ignored) {
            // Safe reset
        }

        for (int i = 0; i < chunks.size(); i++) {
            String chunkId = batchId + "_" + i;
            int queueMode = (i == 0) ? TextToSpeech.QUEUE_FLUSH : TextToSpeech.QUEUE_ADD;
            int rc = engine.speak(chunks.get(i), queueMode, null, chunkId);
            if (rc != TextToSpeech.SUCCESS) {
                clearTtsBatchState();
                emitTtsEvent(batchId, "ended", "error", "Failed to queue offline speech");
                call.reject("Failed to speak text");
                return;
            }
        }

        JSObject res = new JSObject();
        res.put("utteranceId", batchId);
        res.put("chunks", chunks.size());
        call.resolve(res);
    }

    private void selectBestOfflineVoice(TextToSpeech engine, Locale targetLocale) {
        try {
            Set<Voice> voices = engine.getVoices();
            if (voices != null) {
                Voice exactOffline = null;
                Voice languageOffline = null;
                for (Voice v : voices) {
                    if (v == null || v.getLocale() == null) continue;
                    if (v.isNetworkConnectionRequired()) continue;
                    Set<String> features = v.getFeatures();
                    if (features != null && features.contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED)) {
                        continue;
                    }
                    if (!v.getLocale().getLanguage().equalsIgnoreCase(targetLocale.getLanguage())) {
                        continue;
                    }
                    if (v.getLocale().getCountry().equalsIgnoreCase(targetLocale.getCountry())) {
                        exactOffline = v;
                        break;
                    }
                    if (languageOffline == null) {
                        languageOffline = v;
                    }
                }
                Voice chosen = exactOffline != null ? exactOffline : languageOffline;
                if (chosen != null) {
                    engine.setVoice(chosen);
                    return;
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "Offline voice lookup fallback: " + e.getMessage());
        }

        int avail = engine.isLanguageAvailable(targetLocale);
        if (avail >= TextToSpeech.LANG_AVAILABLE) {
            engine.setLanguage(targetLocale);
        } else {
            engine.setLanguage(Locale.US);
        }
    }

    private void startDictationWithPermission(PluginCall call) {
        final String lang = call.getString("language", Locale.getDefault().toLanguageTag());
        final String sessionId = "stt_" + idSeq.getAndIncrement();

        mainHandler.post(() -> {
            teardownRecognizerLocked();

            final Context ctx = getContext();
            boolean useOnDevice = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
                && SpeechRecognizer.isOnDeviceRecognitionAvailable(ctx);

            if (!useOnDevice && !SpeechRecognizer.isRecognitionAvailable(ctx)) {
                call.reject("Speech recognition is not available on this device.");
                return;
            }

            SpeechRecognizer recognizer = useOnDevice
                ? SpeechRecognizer.createOnDeviceSpeechRecognizer(ctx)
                : SpeechRecognizer.createSpeechRecognizer(ctx);
            speechRecognizer = recognizer;
            activeSttSessionId = sessionId;
            sttLastPartial = "";
            sttStopRequested = false;

            final Intent intent = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
            intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
            intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE, (lang != null && !lang.isEmpty()) ? lang : Locale.US.toLanguageTag());
            intent.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true);
            intent.putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true);

            recognizer.setRecognitionListener(new RecognitionListener() {
                @Override
                public void onReadyForSpeech(Bundle params) {
                    if (!sessionId.equals(activeSttSessionId)) return;
                    JSObject ev = new JSObject();
                    ev.put("sessionId", sessionId);
                    ev.put("type", "start");
                    notifyListeners("sttEvent", ev);
                }

                @Override
                public void onBeginningOfSpeech() {
                    if (!sessionId.equals(activeSttSessionId)) return;
                    JSObject ev = new JSObject();
                    ev.put("sessionId", sessionId);
                    ev.put("type", "speechStart");
                    notifyListeners("sttEvent", ev);
                }

                @Override
                public void onRmsChanged(float rmsdB) {}

                @Override
                public void onBufferReceived(byte[] buffer) {}

                @Override
                public void onEndOfSpeech() {}

                @Override
                public void onPartialResults(Bundle partialResults) {
                    if (!sessionId.equals(activeSttSessionId)) return;
                    String text = extractFirstResult(partialResults);
                    if (text != null && !text.isEmpty()) {
                        sttLastPartial = text;
                        JSObject ev = new JSObject();
                        ev.put("sessionId", sessionId);
                        ev.put("type", "partial");
                        ev.put("transcript", text);
                        notifyListeners("sttEvent", ev);
                    }
                }

                @Override
                public void onResults(Bundle results) {
                    if (!sessionId.equals(activeSttSessionId)) return;
                    String text = extractFirstResult(results);
                    if ((text == null || text.isEmpty()) && !sttLastPartial.isEmpty()) {
                        text = sttLastPartial;
                    }
                    String finalText = text != null ? text : "";
                    activeSttSessionId = null;
                    JSObject ev = new JSObject();
                    ev.put("sessionId", sessionId);
                    ev.put("type", "result");
                    ev.put("transcript", finalText);
                    notifyListeners("sttEvent", ev);
                    emitSttEnded(sessionId, "stopped", finalText, null);
                }

                @Override
                public void onError(int error) {
                    if (!sessionId.equals(activeSttSessionId)) return;
                    activeSttSessionId = null;
                    if (error == SpeechRecognizer.ERROR_CLIENT && !sttStopRequested) {
                        emitSttEnded(sessionId, "cancelled", sttLastPartial, null);
                        return;
                    }
                    if ((error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT)
                        && (sttStopRequested || !sttLastPartial.isEmpty())) {
                        emitSttEnded(sessionId, "stopped", sttLastPartial, null);
                        return;
                    }
                    emitSttEnded(sessionId, "error", sttLastPartial, describeSttError(error));
                }

                @Override
                public void onEvent(int eventType, Bundle params) {}
            });

            if (useOnDevice && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                checkAndStartOnDevice(ctx, recognizer, intent, sessionId, lang);
            } else {
                recognizer.startListening(intent);
            }

            JSObject out = new JSObject();
            out.put("sessionId", sessionId);
            out.put("onDevice", useOnDevice);
            call.resolve(out);
        });
    }

    private void checkAndStartOnDevice(
        Context ctx,
        SpeechRecognizer recognizer,
        Intent intent,
        String sessionId,
        String requestedLang
    ) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            recognizer.startListening(intent);
            return;
        }
        final String targetPrefix = (requestedLang != null && !requestedLang.isEmpty())
            ? requestedLang.split("[-_]")[0].toLowerCase(Locale.US)
            : Locale.getDefault().getLanguage().toLowerCase(Locale.US);

        recognizer.checkRecognitionSupport(intent, ctx.getMainExecutor(), new RecognitionSupportCallback() {
            @Override
            public void onSupportResult(RecognitionSupport support) {
                if (!sessionId.equals(activeSttSessionId)) return;
                if (hasMatchingLanguage(support.getInstalledOnDeviceLanguages(), targetPrefix)) {
                    recognizer.startListening(intent);
                    return;
                }
                if (hasMatchingLanguage(support.getSupportedOnDeviceLanguages(), targetPrefix)) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                        recognizer.triggerModelDownload(intent, ctx.getMainExecutor(), new ModelDownloadListener() {
                            @Override
                            public void onProgress(int progress) {}

                            @Override
                            public void onScheduled() {}

                            @Override
                            public void onSuccess() {
                                if (sessionId.equals(activeSttSessionId)) {
                                    recognizer.startListening(intent);
                                }
                            }

                            @Override
                            public void onError(int error) {
                                if (sessionId.equals(activeSttSessionId)) {
                                    activeSttSessionId = null;
                                    emitSttEnded(sessionId, "error", "", "Offline speech model unavailable (" + error + ")");
                                }
                            }
                        });
                    } else {
                        recognizer.triggerModelDownload(intent);
                        recognizer.startListening(intent);
                    }
                    return;
                }
                recognizer.startListening(intent);
            }

            @Override
            public void onError(int error) {
                if (sessionId.equals(activeSttSessionId)) {
                    recognizer.startListening(intent);
                }
            }
        });
    }

    private static boolean hasMatchingLanguage(List<String> tags, String langPrefix) {
        if (tags == null) return false;
        for (String tag : tags) {
            if (tag != null && tag.toLowerCase(Locale.US).startsWith(langPrefix)) {
                return true;
            }
        }
        return false;
    }

    private static String extractFirstResult(Bundle bundle) {
        if (bundle == null) return null;
        ArrayList<String> list = bundle.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
        return (list != null && !list.isEmpty()) ? list.get(0) : null;
    }

    private static List<String> splitSpeechChunks(String text, int maxChars) {
        int limit = Math.max(400, maxChars);
        List<String> out = new ArrayList<>();
        int idx = 0;
        while (idx < text.length()) {
            int end = Math.min(text.length(), idx + limit);
            if (end < text.length()) {
                int sentenceBreak = Math.max(
                    text.lastIndexOf(". ", end),
                    Math.max(text.lastIndexOf("! ", end), text.lastIndexOf("? ", end))
                );
                int lineBreak = text.lastIndexOf('\n', end);
                int splitAt = Math.max(sentenceBreak + 1, lineBreak);
                if (splitAt > idx + (limit / 3)) {
                    end = splitAt;
                } else {
                    int space = text.lastIndexOf(' ', end);
                    if (space > idx + 40) end = space;
                }
            }
            String piece = text.substring(idx, end).trim();
            if (!piece.isEmpty()) out.add(piece);
            idx = Math.max(end, idx + 1);
        }
        return out;
    }

    private static String describeSttError(int code) {
        switch (code) {
            case SpeechRecognizer.ERROR_AUDIO:
                return "Audio capture error";
            case SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS:
                return "Microphone permission required";
            case SpeechRecognizer.ERROR_NETWORK:
            case SpeechRecognizer.ERROR_NETWORK_TIMEOUT:
                return "Network error during fallback recognition";
            case SpeechRecognizer.ERROR_NO_MATCH:
                return "No speech detected";
            case SpeechRecognizer.ERROR_SPEECH_TIMEOUT:
                return "Listening timed out with no speech";
            case SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED:
            case SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE:
                return "Offline language pack not yet installed";
            case SpeechRecognizer.ERROR_RECOGNIZER_BUSY:
                return "Speech recognizer is busy";
            default:
                return "Speech recognition error (" + code + ")";
        }
    }

    private void clearTtsBatchState() {
        activeTtsBatchId = null;
        activeTtsFinalChunkId = null;
        activeTtsStarted = false;
    }

    private void teardownRecognizerLocked() {
        activeSttSessionId = null;
        if (speechRecognizer != null) {
            try {
                speechRecognizer.cancel();
                speechRecognizer.destroy();
            } catch (Exception ignored) {
                // Safe teardown
            }
            speechRecognizer = null;
        }
    }

    private void emitTtsEvent(String utteranceId, String status, String reason, String error) {
        JSObject ev = new JSObject();
        ev.put("utteranceId", utteranceId);
        ev.put("status", status);
        if (reason != null) ev.put("reason", reason);
        if (error != null) ev.put("error", error);
        notifyListeners("ttsState", ev);
    }

    private void emitSttEnded(String sessionId, String reason, String transcript, String error) {
        JSObject ev = new JSObject();
        ev.put("sessionId", sessionId);
        ev.put("type", "ended");
        ev.put("reason", reason);
        if (transcript != null && !transcript.isEmpty()) ev.put("transcript", transcript);
        if (error != null) ev.put("error", error);
        notifyListeners("sttEvent", ev);
    }

    @Override
    protected void handleOnDestroy() {
        mainHandler.post(() -> {
            clearTtsBatchState();
            teardownRecognizerLocked();
            synchronized (ttsLock) {
                pendingSpeakTask = null;
                if (tts != null) {
                    try {
                        tts.stop();
                        tts.shutdown();
                    } catch (Exception ignored) {
                        // Safe shutdown
                    }
                    tts = null;
                    ttsReady = false;
                }
            }
        });
        super.handleOnDestroy();
    }
}
