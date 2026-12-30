package offline.gboard.runtime;

import android.content.ComponentName;
import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Icon;
import android.inputmethodservice.InputMethodService;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.ExtractedText;
import android.view.inputmethod.ExtractedTextRequest;
import android.view.inputmethod.InputConnection;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.PopupWindow;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import app.johninnl.modelhost.api.ConnectionListener;
import app.johninnl.modelhost.api.HostCapabilities;
import app.johninnl.modelhost.api.HostException;
import app.johninnl.modelhost.api.HostSession;
import app.johninnl.modelhost.api.HostStatus;
import app.johninnl.modelhost.api.ModelHostClient;
import app.johninnl.modelhost.api.ProviderDiscovery;
import app.johninnl.modelhost.api.RequestHandle;
import app.johninnl.modelhost.api.SessionOptions;
import app.johninnl.modelhost.api.TaskRequests;

import org.json.JSONObject;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;

/**
 * Local-only Translate Access Point for the cloned Gboard 18.8.3.
 * There is deliberately no HTTP/Google fallback. Input is sent only to
 * the explicitly verified Local Model Host Binder service.
 */
public final class GboardOfflineTranslateRuntime {
    private static final String TAG = "GboardOffline";
    private static final String CLONE_PACKAGE = "com.google.android.inputmethod.latin.offline";
    private static final String TOKEN = "gboard_offline_ai_translate";
    private static final String HOST_PACKAGE = "app.johninnl.modelhost";
    private static final String HOST_SERVICE = "app.johninnl.modelhost.service.ModelHostService";
    private static final String HOST_SIGNER = "1c45e972f387160e6994391954d0f1ebd983a2b0ab506e444645f4ca9f47bdc4";
    private static final int ICON_RESOURCE = 0x7f0804b7;

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ExecutorService WORK = Executors.newSingleThreadExecutor(new WorkerThreadFactory());

    private static volatile WeakReference<InputMethodService> activeService = new WeakReference<>(null);
    private static volatile ModelHostClient client;
    private static volatile HostSession session;
    private static volatile boolean connecting;
    private static volatile PopupWindow activePanel;

    private GboardOfflineTranslateRuntime() {}

    private static final class WorkerThreadFactory implements ThreadFactory {
        @Override
        public Thread newThread(Runnable runnable) {
            return new Thread(runnable, "gboard-offline-local-ai");
        }
    }

    public static Object includeOrderCatalog(Context context, Object original) {
        if (context == null || !CLONE_PACKAGE.equals(context.getPackageName())
                || !(original instanceof java.util.Collection<?>)) return original;
        try {
            java.util.ArrayList<Object> items = new java.util.ArrayList<>((java.util.Collection<?>) original);
            if (!items.contains(TOKEN)) items.add(TOKEN);
            Class<?> catalog = Class.forName("xaf", false, original.getClass().getClassLoader());
            Method copy = catalog.getDeclaredMethod("n", java.util.Collection.class);
            copy.setAccessible(true);
            return copy.invoke(null, items);
        } catch (Throwable ignored) {
            return original;
        }
    }

    /** Called after the native Access Point controller is constructed. */
    public static void afterControllerCreated(Object controller, Context context) {
        if (controller == null || context == null
                || !CLONE_PACKAGE.equals(context.getPackageName())) return;
        try {
            if (!"drawable".equals(context.getResources().getResourceTypeName(ICON_RESOURCE))) {
                android.util.Log.w(TAG, "Gboard Translate icon resource is not a drawable in this APK.");
                return;
            }
            ClassLoader loader = controller.getClass().getClassLoader();
            Class<?> descriptor = Class.forName("mvd", false, loader);
            Class<?> builderType = Class.forName("muy", false, loader);
            Class<?> controllerType = Class.forName("myf", false, loader);

            Method factory = descriptor.getDeclaredMethod("c");
            Method setToken = builderType.getDeclaredMethod("l", String.class);
            Method setIcon = builderType.getDeclaredMethod("i", int.class);
            Method setClick = builderType.getDeclaredMethod("q", Runnable.class);
            Method build = builderType.getDeclaredMethod("a");
            Method register = controllerType.getDeclaredMethod("g", descriptor, boolean.class);
            Field iconField = builderType.getDeclaredField("c");
            Field titleField = builderType.getDeclaredField("d");
            for (AccessibleObjectHolder holder : new AccessibleObjectHolder[] {
                    new AccessibleObjectHolder(factory), new AccessibleObjectHolder(setToken),
                    new AccessibleObjectHolder(setIcon), new AccessibleObjectHolder(setClick),
                    new AccessibleObjectHolder(build), new AccessibleObjectHolder(register),
                    new AccessibleObjectHolder(iconField), new AccessibleObjectHolder(titleField) }) {
                holder.makeAccessible();
            }

            Object builder = factory.invoke(null);
            setToken.invoke(builder, TOKEN);
            setIcon.invoke(builder, 0);
            iconField.set(builder, Icon.createWithResource(context, ICON_RESOURCE));
            titleField.set(builder, "AI Translate");
            setClick.invoke(builder, (Runnable) () -> MAIN.post(GboardOfflineTranslateRuntime::openTranslatePanel));
            Object accessPoint = build.invoke(builder);
            register.invoke(controller, accessPoint, false);
        } catch (Throwable error) {
            android.util.Log.w(TAG, "Could not register Local AI Translate Access Point", error);
        }
    }

    public static void onInputStarted(Object receiver) {
        if (receiver instanceof InputMethodService) {
            activeService = new WeakReference<>((InputMethodService) receiver);
        }
    }

    public static void onInputFinished(Object receiver) {
        InputMethodService current = activeService.get();
        if (current == receiver) {
            activeService.clear();
            closePanel();
            releaseHost();
        }
    }

    private static void openTranslatePanel() {
        InputMethodService ime = activeService.get();
        if (ime == null || !ime.isInputViewShown()) {
            toast(ime, "Open the keyboard and select text to translate.");
            return;
        }
        Snapshot snapshot = Snapshot.capture(ime);
        if (snapshot == null) {
            toast(ime, "Select text first. Local translation never reads the whole conversation.");
            return;
        }

        LinearLayout root = panelRoot(ime);
        addLabel(ime, root, "AI Translate · Local Model Host", 18, true);
        addLabel(ime, root, "Selected text: " + truncate(snapshot.text, 180), 14, false);

        Spinner languages = new Spinner(ime);
        String[] names = { "Russian", "English", "Kazakh", "German", "French", "Spanish" };
        ArrayAdapter<String> adapter = new ArrayAdapter<>(ime,
            android.R.layout.simple_spinner_item, names);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        languages.setAdapter(adapter);
        languages.setSelection(0);
        root.addView(languages, new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, dp(48, ime)));

        LinearLayout actions = new LinearLayout(ime);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        Button translate = button(ime, "Translate");
        Button cancel = button(ime, "Cancel");
        actions.addView(translate, new LinearLayout.LayoutParams(0, dp(48, ime), 1));
        actions.addView(cancel, new LinearLayout.LayoutParams(0, dp(48, ime), 1));
        root.addView(actions);

        PopupWindow panel = showPanel(ime, root);
        translate.setOnClickListener(v -> startTranslate(snapshot,
            String.valueOf(languages.getSelectedItem()), panel));
        cancel.setOnClickListener(v -> panel.dismiss());
    }

    private static void startTranslate(Snapshot snapshot, String language, PopupWindow panel) {
        if (!snapshot.isCurrent()) {
            panel.dismiss();
            toast(snapshot.ime, "The selected text changed. Select it again.");
            return;
        }
        LinearLayout progress = panelRoot(snapshot.ime);
        addLabel(snapshot.ime, progress, "Connecting to Local Model Host…", 16, true);
        Button cancel = button(snapshot.ime, "Cancel");
        progress.addView(cancel);
        replacePanelContent(panel, progress);
        Job job = new Job(snapshot, language, panel);
        panel.setOnDismissListener(() -> {
            RequestHandle request = job.request;
            if (request != null && !request.isComplete()) request.cancel();
        });
        ensureSession(job);
        cancel.setOnClickListener(v -> panel.dismiss());
    }

    private static void ensureSession(Job job) {
        HostSession current = session;
        if (current != null) {
            submit(job, current);
            return;
        }
        synchronized (GboardOfflineTranslateRuntime.class) {
            if (session != null) {
                submit(job, session);
                return;
            }
            if (connecting) {
                showError(job, "Local Model Host is still connecting. Tap AI Translate again.");
                return;
            }
            connecting = true;
        }

        InputMethodService ime = job.snapshot.ime;
        ComponentName component = new ComponentName(HOST_PACKAGE, HOST_SERVICE);
        try {
            ProviderDiscovery.verifySigner(ime, component, HOST_SIGNER);
        } catch (HostException untrusted) {
            connecting = false;
            showError(job, "Local Model Host is missing or has an untrusted signature. No online fallback is used.");
            return;
        }

        ModelHostClient made = new ModelHostClient(component, command -> MAIN.post(command));
        client = made;
        made.connect(ime.getApplicationContext(), new ConnectionListener() {
            @Override public void onConnected(HostStatus status, HostCapabilities capabilities) {
                if (!capabilities.supports("translate")) {
                    connecting = false;
                    showError(job, "The installed Local Model Host does not advertise translation support.");
                    closeHostConnection();
                    return;
                }
                if (!status.enabled || !status.isReady()) {
                    connecting = false;
                    showError(job, "Local Model Host is installed, but it is disabled or its text model is not ready. Enable/download a text model in Host first.");
                    closeHostConnection();
                    return;
                }
                WORK.execute(() -> {
                    try {
                        HostSession opened = made.openSession(new SessionOptions("Gboard Offline", "en", 2048));
                        session = opened;
                        connecting = false;
                        MAIN.post(() -> submit(job, opened));
                    } catch (HostException unavailable) {
                        connecting = false;
                        MAIN.post(() -> showError(job, "Could not open a local model session: " + unavailable.code));
                        closeHostConnection();
                    }
                });
            }

            @Override public void onDisconnected(HostException error) {
                connecting = false;
                session = null;
                client = null;
                MAIN.post(() -> showError(job, "Local Model Host disconnected: " + error.code));
            }
        });
    }

    private static void submit(Job job, HostSession activeSession) {
        if (!job.snapshot.isCurrent()) {
            job.panel.dismiss();
            toast(job.snapshot.ime, "The editor changed. Nothing was applied.");
            return;
        }
        try {
            // Use the SDK's canonical translation request factory. It supplies the
            // operation-specific options expected by Local Model Host instead of a
            // manually assembled generic TextRequest.
            job.request = activeSession.submitText(
                TaskRequests.translate(job.snapshot.text, job.language), json -> {
                try {
                    JSONObject event = new JSONObject(json);
                    if (!event.optBoolean("terminal", false)) return;
                    if ("ok".equals(event.optString("status"))) {
                        String output = event.getString("text");
                        MAIN.post(() -> showPreview(job, output));
                    } else {
                        String code = event.optString("code", "INFERENCE_FAILED");
                        MAIN.post(() -> showError(job, "Local translation failed: " + code));
                    }
                } catch (Exception malformed) {
                    MAIN.post(() -> showError(job, "Local Model Host returned an invalid response."));
                }
            });
        } catch (Throwable failure) {
            showError(job, "Could not submit local translation.");
        }
    }

    private static void showPreview(Job job, String output) {
        if (!job.snapshot.isCurrent()) {
            job.panel.dismiss();
            toast(job.snapshot.ime, "The editor changed while translating. Nothing was applied.");
            return;
        }
        LinearLayout root = panelRoot(job.snapshot.ime);
        addLabel(job.snapshot.ime, root, "Translation preview · " + job.language, 16, true);
        ScrollView scroll = new ScrollView(job.snapshot.ime);
        TextView text = new TextView(job.snapshot.ime);
        text.setText(output);
        text.setTextColor(Color.rgb(32, 33, 36));
        text.setTextSize(16);
        text.setPadding(dp(12, job.snapshot.ime), dp(8, job.snapshot.ime),
            dp(12, job.snapshot.ime), dp(8, job.snapshot.ime));
        scroll.addView(text);
        root.addView(scroll, new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, dp(160, job.snapshot.ime)));

        LinearLayout actions = new LinearLayout(job.snapshot.ime);
        Button apply = button(job.snapshot.ime, "Apply");
        Button cancel = button(job.snapshot.ime, "Cancel");
        actions.addView(apply, new LinearLayout.LayoutParams(0, dp(48, job.snapshot.ime), 1));
        actions.addView(cancel, new LinearLayout.LayoutParams(0, dp(48, job.snapshot.ime), 1));
        root.addView(actions);
        replacePanelContent(job.panel, root);
        cancel.setOnClickListener(v -> job.panel.dismiss());
        apply.setOnClickListener(v -> {
            if (!job.snapshot.isCurrent()) {
                job.panel.dismiss();
                toast(job.snapshot.ime, "The selected text changed. Nothing was applied.");
                return;
            }
            boolean applied = job.snapshot.connection.commitText(output, 1);
            job.panel.dismiss();
            toast(job.snapshot.ime, applied ? "Translation inserted." : "Could not apply the translation.");
        });
    }

    private static void showError(Job job, String message) {
        if (job.panel == null || !job.panel.isShowing()) {
            toast(job.snapshot.ime, message);
            return;
        }
        LinearLayout root = panelRoot(job.snapshot.ime);
        addLabel(job.snapshot.ime, root, message, 15, false);
        Button close = button(job.snapshot.ime, "Close");
        root.addView(close);
        replacePanelContent(job.panel, root);
        close.setOnClickListener(v -> job.panel.dismiss());
    }

    private static void closeHostConnection() {
        WORK.execute(() -> {
            HostSession oldSession = session;
            session = null;
            if (oldSession != null) oldSession.close();
            ModelHostClient oldClient = client;
            client = null;
            if (oldClient != null) oldClient.close();
        });
    }

    private static void releaseHost() {
        WORK.execute(() -> {
            HostSession oldSession = session;
            session = null;
            if (oldSession != null) oldSession.close();
            ModelHostClient oldClient = client;
            client = null;
            if (oldClient != null) oldClient.close();
        });
    }

    private static void closePanel() {
        MAIN.post(() -> {
            PopupWindow panel = activePanel;
            activePanel = null;
            if (panel != null && panel.isShowing()) panel.dismiss();
        });
    }

    private static PopupWindow showPanel(InputMethodService ime, LinearLayout content) {
        Window window = ime.getWindow() == null ? null : ime.getWindow().getWindow();
        if (window == null || !ime.isInputViewShown()) {
            toast(ime, "Keyboard window is not visible.");
            return new PopupWindow(content);
        }
        View decor = window.getDecorView();
        PopupWindow panel = new PopupWindow(content,
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT, true);
        panel.setBackgroundDrawable(new ColorDrawable(Color.WHITE));
        panel.setOutsideTouchable(true);
        panel.setTouchable(true);
        panel.setElevation(dp(10, ime));
        panel.setOnDismissListener(() -> {
            if (activePanel == panel) activePanel = null;
        });
        panel.showAtLocation(decor, Gravity.BOTTOM, 0, dp(8, ime));
        activePanel = panel;
        return panel;
    }

    private static void replacePanelContent(PopupWindow panel, View view) {
        if (panel == null || !panel.isShowing()) return;
        panel.setContentView(view);
        panel.update();
    }

    private static LinearLayout panelRoot(Context context) {
        LinearLayout root = new LinearLayout(context);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16, context), dp(12, context), dp(16, context), dp(12, context));
        root.setBackgroundColor(Color.WHITE);
        return root;
    }

    private static void addLabel(Context context, LinearLayout parent, String value, int size, boolean bold) {
        TextView label = new TextView(context);
        label.setText(value);
        label.setTextColor(Color.rgb(32, 33, 36));
        label.setTextSize(size);
        if (bold) label.setTypeface(null, android.graphics.Typeface.BOLD);
        label.setPadding(0, dp(6, context), 0, dp(8, context));
        parent.addView(label, new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
    }

    private static Button button(Context context, String text) {
        Button button = new Button(context);
        button.setText(text);
        button.setAllCaps(false);
        return button;
    }

    private static void toast(Context context, String value) {
        if (context == null) return;
        MAIN.post(() -> Toast.makeText(context, value, Toast.LENGTH_LONG).show());
    }

    private static int dp(float value, Context context) {
        return (int) (value * context.getResources().getDisplayMetrics().density + 0.5f);
    }

    private static String truncate(String value, int max) {
        return value.length() <= max ? value : value.substring(0, max) + "…";
    }

    private static final class Snapshot {
        final InputMethodService ime;
        final InputConnection connection;
        final EditorInfo editor;
        final String text;
        final String documentText;
        final int selectionStart, selectionEnd;

        Snapshot(InputMethodService ime, InputConnection connection, EditorInfo editor,
                 String text, String documentText, int start, int end) {
            this.ime = ime;
            this.connection = connection;
            this.editor = editor;
            this.text = text;
            this.documentText = documentText;
            this.selectionStart = start;
            this.selectionEnd = end;
        }

        static Snapshot capture(InputMethodService ime) {
            try {
                InputConnection connection = ime.getCurrentInputConnection();
                EditorInfo editor = ime.getCurrentInputEditorInfo();
                if (connection == null || editor == null || isPassword(editor.inputType)) return null;
                CharSequence selected = connection.getSelectedText(0);
                if (selected == null || selected.length() == 0 || selected.toString().trim().isEmpty()) return null;
                ExtractedTextRequest request = new ExtractedTextRequest();
                request.hintMaxChars = 8192;
                request.hintMaxLines = 100;
                ExtractedText extracted = connection.getExtractedText(request, 0);
                int start = extracted == null ? -1 : extracted.selectionStart;
                int end = extracted == null ? -1 : extracted.selectionEnd;
                String documentText = extracted == null || extracted.text == null
                    ? null : extracted.text.toString();
                return new Snapshot(ime, connection, editor, selected.toString(),
                    documentText, start, end);
            } catch (Throwable ignored) {
                return null;
            }
        }

        boolean isCurrent() {
            try {
                if (activeService.get() != ime || ime.getCurrentInputConnection() != connection
                        || ime.getCurrentInputEditorInfo() != editor) return false;
                CharSequence selected = connection.getSelectedText(0);
                if (selected == null || !text.contentEquals(selected)) return false;
                ExtractedTextRequest request = new ExtractedTextRequest();
                request.hintMaxChars = 8192;
                request.hintMaxLines = 100;
                ExtractedText extracted = connection.getExtractedText(request, 0);
                if (extracted == null) return documentText == null
                    && selectionStart < 0 && selectionEnd < 0;
                if (extracted.selectionStart != selectionStart
                        || extracted.selectionEnd != selectionEnd) return false;
                if (documentText == null || extracted.text == null) return true;
                return documentText.contentEquals(extracted.text);
            } catch (Throwable ignored) {
                return false;
            }
        }

        private static boolean isPassword(int inputType) {
            int type = inputType & InputType.TYPE_MASK_CLASS;
            int variation = inputType & InputType.TYPE_MASK_VARIATION;
            if (type == InputType.TYPE_CLASS_TEXT) {
                return variation == InputType.TYPE_TEXT_VARIATION_PASSWORD
                    || variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                    || variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD;
            }
            return type == InputType.TYPE_CLASS_NUMBER
                && variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD;
        }
    }

    private static final class Job {
        final Snapshot snapshot;
        final String language;
        final PopupWindow panel;
        volatile RequestHandle request;
        Job(Snapshot snapshot, String language, PopupWindow panel) {
            this.snapshot = snapshot;
            this.language = language;
            this.panel = panel;
        }
    }

    private static final class AccessibleObjectHolder {
        final java.lang.reflect.AccessibleObject value;
        AccessibleObjectHolder(java.lang.reflect.AccessibleObject value) { this.value = value; }
        void makeAccessible() { value.setAccessible(true); }
    }
}
