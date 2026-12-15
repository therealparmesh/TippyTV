package com.parmesh.livetv;

import static android.view.ViewGroup.LayoutParams.MATCH_PARENT;
import static android.view.ViewGroup.LayoutParams.WRAP_CONTENT;

import android.Manifest;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.support.v4.media.MediaMetadataCompat;
import android.support.v4.media.session.MediaSessionCompat;
import android.support.v4.media.session.PlaybackStateCompat;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.ComponentActivity;
import androidx.activity.OnBackPressedCallback;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;
import androidx.lifecycle.ViewModelProvider;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.FileDescriptor;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.IntConsumer;
import java.util.stream.Collectors;

public final class MainActivity extends ComponentActivity {
    static final int BG = 0xff2b2b2b;
    static final int PANEL = 0xff3c3f41;
    static final int EDGE = 0xff646464;
    private static final int BAR = 0xff4c5052;
    private static final int ACTIVE = 0xff0d293e;
    private static final int FOCUS = 0xff214283;
    private static final int DANGER = 0xff593d41;
    private static final int DANGER_FOCUS = 0xff8b3c3c;
    private static final int DANGER_EDGE = 0xffe74848;
    static final int TEXT = 0xffdedede;
    static final int DIM = 0xffa9b7c6;
    static final int ACCENT = 0xff589df6;
    static final int PRIMARY = 0xff365880;
    private static final int DISABLED = 0xff777777;
    private static final int VIDEO_BG = 0xff171719;
    static final int GUIDE_HOURS = 3;
    static final int GUIDE_DAYS = 7;
    private static final int GUIDE_BATCH = 16;
    private static final int WATCH_BAR_HEIGHT = 112;
    private static final long LOADING_REFRESH_MS = 1_000;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService accounts = Executors.newSingleThreadExecutor();
    private final ExecutorService catalog = Executors.newSingleThreadExecutor();
    private final ExecutorService search = Executors.newSingleThreadExecutor();
    private final ExecutorService guide = Executors.newSingleThreadExecutor();
    private final GuideCache epg = new GuideCache(384);

    private record FavoriteEdit(String name, boolean value, long revision) {}

    private final Map<String, FavoriteEdit> favoriteOverrides = new HashMap<>();
    private long favoriteRevision;
    private final Set<String> pendingFavorites = new HashSet<>();
    private final DateFormat clock = DateFormat.getTimeInstance(DateFormat.SHORT);
    private final DateFormat guideDate = DateFormat.getDateInstance(DateFormat.MEDIUM);
    private SessionStore store;
    private LineupCache lineupCache;
    private SignInScreen signIn;
    final List<TvDialog> dialogs = new ArrayList<>();
    private final PhoneSetup phone = new PhoneSetup(this);
    private TvSource api;
    private Jellyfin.Session profile;
    private Playback player;
    private MediaSessionCompat mediaSession;
    private String playingPrimaryId = "";
    private String playingSecondaryId = "";
    private boolean qualityFilter;
    private List<Channels.Channel> fullLineup = List.of();
    private List<Channels.Channel> filteredLineup = List.of();
    private Set<String> favorites = Set.of();
    private Map<String, Integer> jumps = Map.of();
    private Channels.Channel selected;
    private Channels.Channel resumeMain;
    private Channels.Channel resumeInset;
    private boolean resumeMainPaused;
    private boolean resumeInsetPaused;
    private boolean resumeMainFallback;
    private boolean resumeInsetFallback;
    private String query = "";
    private String category = "";
    private Channels.Channel beforeFavorites;
    private Map<String, Integer> categories = Map.of();
    private List<Channels.Channel> indexedLineup;
    private String loadProblem;
    private boolean favoritesOnly;
    private boolean catalogBusy;
    private boolean guideBusy;
    private boolean fullscreen;
    private boolean foreground;
    private volatile boolean destroyed;
    private boolean signingOut;
    private volatile int accountGeneration;
    private volatile int visibleGeneration;
    private int focusedPosition;
    private boolean resetSelection;
    private String pendingJump;
    private long guideWindow = Long.MIN_VALUE;
    private long noGuideUntil;
    private long guideCheckedUntil;
    private long guideBackoffUntil;
    private int guideGeneration;
    private volatile long catalogGeneration;
    private FrameLayout root;
    private FrameLayout video;
    private FrameLayout inset;
    private LinearLayout shell;
    private LinearLayout emptyState;
    private LinearLayout pager;
    private View previewSlot;
    private FrameLayout mainPicture;
    private View watchOverlay;
    private int revealKey = KeyEvent.KEYCODE_UNKNOWN;
    private TextView count;
    private TextView empty;
    private TextView selectedName;
    private TextView programText;
    private TextView mainMessage;
    private TextView insetMessage;
    private TextView watchTitle;
    private TextView watchStatus;
    private TextView previewLabel;
    private Button filterButton;
    private Button queryButton;
    private Button categoryButton;
    private Button guideButton;
    private Button profileButton;
    private boolean queryButtonActive;
    private boolean filterButtonActive;
    private boolean categoryButtonActive;
    private Button watchSwap;
    private Button watchClose;
    private Button watchRetry;
    private Button watchRetryInset;
    private Button watchCompatible;
    private Button watchGuide;
    private Button watchPause;
    private Button returnToChannels;
    private Button emptyAction;
    private Consumer<Boolean> pendingNetworkAction;
    private final ActivityResultLauncher<String> networkPermission =
            registerForActivityResult(
                    new ActivityResultContracts.RequestPermission(),
                    granted -> {
                        if (granted) finishNetworkRequest(true);
                        else if (!destroyed && pendingNetworkAction != null) showNetworkSettings();
                    });
    private final ActivityResultLauncher<Intent> networkSettings =
            registerForActivityResult(
                    new ActivityResultContracts.StartActivityForResult(),
                    result -> finishNetworkRequest(!needsLocalNetworkPermission()));
    private RecyclerView list;
    private LinearLayoutManager rows;
    private ChannelAdapter adapter;

    private final Runnable hideWatchControls =
            () -> {
                if (!fullscreen
                        || !foreground
                        || player == null
                        || !player.primaryStatus().live()
                        || player.secondaryStatus().failed()
                        || !hasWindowFocus()) return;
                video.requestFocus();
                watchOverlay.setVisibility(View.GONE);
                layoutInset();
            };
    private final Runnable loadingRefresh =
            new Runnable() {
                @Override
                public void run() {
                    if (!foreground || destroyed || player == null || api == null) return;
                    updatePlaybackDetails();
                    if (loading(player.primaryStatus()) || loading(player.secondaryStatus()))
                        ui.postDelayed(this, LOADING_REFRESH_MS);
                }
            };

    private static boolean loading(Playback.Status status) {
        return status != Playback.Status.IDLE
                && status != Playback.Status.PAUSED
                && !status.live()
                && !status.failed();
    }

    private final Runnable guideRefresh = this::visibleGuide;
    private final Runnable minute =
            new Runnable() {
                @Override
                public void run() {
                    if (!foreground || destroyed || signIn != null || api == null) return;
                    refreshGuideDisplay();
                    scheduleGuide();
                    ui.postDelayed(this, 30_000);
                }
            };

    @Override
    public void onCreate(Bundle state) {
        super.onCreate(state);
        getOnBackPressedDispatcher()
                .addCallback(
                        this,
                        new OnBackPressedCallback(true) {
                            @Override
                            public void handleOnBackPressed() {
                                back();
                            }
                        });
        WindowInsetsControllerCompat bars =
                WindowCompat.getInsetsController(getWindow(), getWindow().getDecorView());
        bars.setSystemBarsBehavior(
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
        bars.hide(WindowInsetsCompat.Type.systemBars());
        store = new SessionStore(this);
        qualityFilter = getPreferences(MODE_PRIVATE).getBoolean("qualityFilter", true);
        TextView opening = text(getString(R.string.opening), 19, TEXT);
        opening.setGravity(Gravity.CENTER);
        setContentView(opening);
        accounts.execute(() -> {
            Jellyfin.Session saved = store.read();
            ui.post(() -> {
                if (destroyed) return;
                if (saved == null || getIntent().getBooleanExtra("addAccount", false))
                    showLogin("");
                else
                    requestLocalNetwork(granted -> {
                        if (granted) connected(saved);
                        else showLogin(getString(R.string.local_network_access));
                    });
            });
        });
    }

    int dp(float value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    boolean needsLocalNetworkPermission() {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.CINNAMON_BUN
                && checkSelfPermission(Manifest.permission.ACCESS_LOCAL_NETWORK)
                        != PackageManager.PERMISSION_GRANTED;
    }

    void requestLocalNetwork(Consumer<Boolean> next) {
        if (needsLocalNetworkPermission()) {
            pendingNetworkAction = next;
            networkPermission.launch(Manifest.permission.ACCESS_LOCAL_NETWORK);
        } else next.accept(true);
    }

    private void finishNetworkRequest(boolean granted) {
        Consumer<Boolean> action = pendingNetworkAction;
        pendingNetworkAction = null;
        if (action != null && !destroyed) action.accept(granted);
    }

    private void showNetworkSettings() {
        TvDialog dialog = new TvDialog(this, getString(R.string.network_permission_title));
        dialog.add(text(getString(R.string.local_network_access), 17, DIM), 12);
        boolean[] openingSettings = {false};
        Button settings =
                button(
                        R.string.open_settings,
                        () -> {
                            openingSettings[0] = true;
                            dialog.dismiss();
                            try {
                                networkSettings.launch(
                                        new Intent(
                                                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                                Uri.parse("package:" + getPackageName())));
                            } catch (ActivityNotFoundException unavailable) {
                                finishNetworkRequest(false);
                            }
                        });
        dialog.add(settings, 16);
        dialog.add(button(R.string.cancel, dialog::dismiss), 8);
        dialog.onDismiss(() -> {
            if (!openingSettings[0]) finishNetworkRequest(false);
        });
        dialog.show(settings);
    }

    private void dismissDialogs() {
        // A disappearing screen cannot receive focus when its dialogs finish dismissing.
        while (!dialogs.isEmpty()) dialogs.remove(dialogs.size() - 1).dismiss();
    }

    void showScreen(FrameLayout screen) {
        dismissDialogs();
        ViewCompat.setOnApplyWindowInsetsListener(
                screen,
                (view, insets) -> {
                    Insets safe =
                            insets.getInsets(
                                    WindowInsetsCompat.Type.displayCutout()
                                            | WindowInsetsCompat.Type.ime());
                    view.setPadding(safe.left, safe.top, safe.right, safe.bottom);
                    return insets;
                });
        setContentView(screen);
    }

    private HorizontalScrollView scrollBar(LinearLayout row) {
        HorizontalScrollView bar = new HorizontalScrollView(this);
        bar.setFillViewport(true);
        bar.setHorizontalScrollBarEnabled(false);
        bar.addView(row);
        return bar;
    }

    private void returnToSelectedChannel() {
        if (adapter.getItemCount() == 0) focusAvailableHeader();
        else {
            int position = Channels.jumpPage(focusedPosition, adapter.getItemCount(), 0);
            RecyclerView.ViewHolder row = list.findViewHolderForAdapterPosition(position);
            if (row == null || !row.itemView.requestFocusFromTouch()) jump(position);
        }
    }

    View dialogOpener() {
        for (int i = dialogs.size() - 1; i >= 0; i--) {
            TvDialog dialog = dialogs.get(i);
            if (dialog.isShowing()) return dialog.window().getCurrentFocus();
        }
        View focused = getCurrentFocus();
        if (focused != null) return focused;
        if (fullscreen) return returnToChannels;
        return queryButton;
    }

    TextView text(String value, int size, int color) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(size);
        view.setTextColor(color);
        return view;
    }

    private static int withAlpha(int color, int alpha) {
        return (color & 0x00ffffff) | (alpha << 24);
    }

    GradientDrawable box(int color, int border, int radius) {
        return box(color, border, radius, 2);
    }

    GradientDrawable box(int color, int border, int radius, int strokeDp) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(color);
        shape.setCornerRadius(dp(radius));
        if (border != 0) shape.setStroke(dp(strokeDp), border);
        return shape;
    }

    StateListDrawable focusBackground(int normal) {
        StateListDrawable states = new StateListDrawable();
        states.addState(new int[] {-android.R.attr.state_enabled}, box(BG, 0, 5));
        states.addState(new int[] {android.R.attr.state_focused}, box(FOCUS, ACCENT, 5, 3));
        states.addState(new int[] {android.R.attr.state_pressed}, box(FOCUS, ACCENT, 5, 3));
        states.addState(new int[0], box(normal, 0, 5));
        return states;
    }

    StateListDrawable dangerBackground() {
        StateListDrawable states = new StateListDrawable();
        states.addState(new int[] {-android.R.attr.state_enabled}, box(BG, 0, 5));
        states.addState(
                new int[] {android.R.attr.state_focused}, box(DANGER_FOCUS, DANGER_EDGE, 5, 3));
        states.addState(
                new int[] {android.R.attr.state_pressed}, box(DANGER_FOCUS, DANGER_EDGE, 5, 3));
        states.addState(new int[0], box(DANGER, 0, 5));
        return states;
    }

    static Button passwordToggle(MainActivity activity, EditText password) {
        boolean[] visible = {false};
        Button toggle = activity.button(R.string.show_password, null);
        toggle.setTextSize(14);
        toggle.setOnClickListener(view -> {
            visible[0] = !visible[0];
            int cursor = password.getSelectionEnd();
            password.setInputType(
                    InputType.TYPE_CLASS_TEXT
                            | (visible[0]
                                    ? InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                                    : InputType.TYPE_TEXT_VARIATION_PASSWORD));
            if (cursor >= 0) password.setSelection(Math.min(cursor, password.length()));
            toggle.setText(visible[0] ? R.string.hide_password : R.string.show_password);
        });
        return toggle;
    }

    Button button(int label, Runnable action) {
        return button(getString(label), action);
    }

    Button button(String label, Runnable action) {
        Button v = new Button(this);
        v.setText(label);
        v.setTextSize(15);
        v.setAllCaps(false);
        v.setTextColor(
                new ColorStateList(
                        new int[][] {new int[] {-android.R.attr.state_enabled}, new int[0]},
                        new int[] {DISABLED, TEXT}));
        v.setBackground(focusBackground(BAR));
        v.setMinWidth(0);
        v.setMinimumWidth(0);
        v.setMinHeight(0);
        v.setMinimumHeight(0);
        v.setPadding(dp(12), 0, dp(12), 0);
        v.setFocusable(true);
        if (action != null) v.setOnClickListener(view -> action.run());
        return v;
    }

    private void addButton(LinearLayout parent, Button v) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(WRAP_CONTENT, dp(42));
        lp.rightMargin = dp(8);
        parent.addView(v, lp);
    }

    LinearLayout vertical() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    boolean hasSavedProfiles() {
        return !store.ids().isEmpty();
    }

    private void showLogin(String message) {
        if (signIn == null)
            signIn =
                    new SignInScreen(this, accounts, UUID.randomUUID().toString(), store.address());
        if (getIntent().getBooleanExtra("addAccount", false)) signIn.serverPage(message, true);
        else signIn.sources(message, signingOut, false);
    }

    private interface ProfileSave {
        Jellyfin.Session save(BooleanSupplier stillValid) throws Exception;
    }

    void signedIn(Jellyfin.Session session) {
        saveProfiles(
                valid -> store.save(session, valid) ? session : null,
                session,
                R.string.sign_in_not_saved);
    }

    private void saveProfiles(ProfileSave operation, Jellyfin.Session checked, int errorMessage) {
        dismissDialogs();
        if (signIn != null) signIn.cancel();
        signIn = null;
        int generation = ++accountGeneration;
        accounts.execute(() -> {
            Jellyfin.Session result;
            try {
                result = operation.save(() -> !destroyed && accountGeneration == generation);
            } catch (Exception failure) {
                result = null;
            }
            Jellyfin.Session saved = result;
            ui.post(() -> {
                boolean stale = destroyed || accountGeneration != generation;
                if ((stale || saved == null) && checked != null && checked.direct())
                    checkedPlaylist().take(checked);
                if (stale) return;
                if (saved == null) {
                    if (api == null || getIntent().getBooleanExtra("addAccount", false))
                        showLogin(getString(errorMessage));
                    else toast(getString(errorMessage));
                    return;
                }
                releaseMediaSession();
                getIntent().removeExtra("addAccount");
                if (api == null) connected(saved);
                else recreate();
            });
        });
    }

    EditText edit(String hint, int type) {
        EditText field = new EditText(this);
        field.setSingleLine();
        field.setInputType(type);
        field.setHint(hint);
        field.setTextSize(16);
        field.setImeOptions(EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        field.setTextColor(TEXT);
        field.setHintTextColor(DIM);
        field.setPadding(dp(12), 0, dp(12), 0);
        field.setBackground(focusBackground(BG));
        return field;
    }

    static void submitOnDone(EditText field, Button submit) {
        field.setImeOptions(EditorInfo.IME_ACTION_DONE | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        field.setOnEditorActionListener((view, action, event) -> {
            if ((action == EditorInfo.IME_ACTION_GO || action == EditorInfo.IME_ACTION_DONE)
                    && submit.isEnabled()) {
                submit.performClick();
                return true;
            }
            return false;
        });
    }

    PlaylistSource.CheckedPlaylist checkedPlaylist() {
        return new ViewModelProvider(this).get(PlaylistSource.CheckedPlaylist.class);
    }

    private void connected(Jellyfin.Session session) {
        profile = session;
        lineupCache = new LineupCache(this, session);
        api =
                session.direct()
                        ? new PlaylistSource(this, session, checkedPlaylist().take(session))
                        : new Jellyfin(session);
        root = new FrameLayout(this);
        root.setBackgroundColor(BG);
        shell = vertical();
        shell.setPadding(dp(48), dp(27), dp(48), dp(27));
        root.addView(shell, new FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT));
        buildHeader();
        LinearLayout body = new LinearLayout(this);
        LinearLayout.LayoutParams content = new LinearLayout.LayoutParams(MATCH_PARENT, 0, 1);
        content.topMargin = dp(8);
        shell.addView(body, content);
        LinearLayout browser = buildChannelBrowser(body);
        buildVideoStage(body, browser);
        setupMediaSession();
        showScreen(root);
        profileButton.requestFocusFromTouch();
        updateSelection();
        updatePlayback();
        loadCatalog();
        ui.removeCallbacks(minute);
        if (foreground) ui.postDelayed(minute, 30_000);
    }

    private void setupMediaSession() {
        releaseMediaSession();
        mediaSession = new MediaSessionCompat(this, "TippyTV");
        mediaSession.setCallback(
                new MediaSessionCompat.Callback() {
                    @Override
                    public void onPlay() {
                        if (foreground && signIn == null && player != null && player.canPause())
                            player.setPlaying(true);
                    }

                    @Override
                    public void onPause() {
                        if (foreground && signIn == null && player != null && player.canPause())
                            player.setPlaying(false);
                    }

                    @Override
                    public void onStop() {
                        if (foreground && signIn == null && player != null) {
                            player.stopAll();
                            setFullscreen(false);
                        }
                    }

                    @Override
                    public void onSkipToNext() {
                        if (foreground
                                && signIn == null
                                && player != null
                                && player.primary() != null) zapChannel(1);
                    }

                    @Override
                    public void onSkipToPrevious() {
                        if (foreground
                                && signIn == null
                                && player != null
                                && player.primary() != null) zapChannel(-1);
                    }
                });
    }

    private void releaseMediaSession() {
        if (mediaSession != null) {
            mediaSession.setActive(false);
            mediaSession.release();
            mediaSession = null;
        }
    }

    private void updateMediaSession(Channels.Channel main, Playback.Status status) {
        if (mediaSession == null) return;
        if (main == null) {
            mediaSession.setActive(false);
            mediaSession.setPlaybackState(
                    new PlaybackStateCompat.Builder()
                            .setState(PlaybackStateCompat.STATE_NONE, 0, 0f)
                            .build());
            return;
        }
        int state =
                status == Playback.Status.PAUSED
                        ? PlaybackStateCompat.STATE_PAUSED
                        : status.live()
                                ? PlaybackStateCompat.STATE_PLAYING
                                : status.failed()
                                        ? PlaybackStateCompat.STATE_ERROR
                                        : PlaybackStateCompat.STATE_BUFFERING;
        long actions =
                PlaybackStateCompat.ACTION_PLAY
                        | PlaybackStateCompat.ACTION_PAUSE
                        | PlaybackStateCompat.ACTION_PLAY_PAUSE
                        | PlaybackStateCompat.ACTION_STOP
                        | PlaybackStateCompat.ACTION_SKIP_TO_NEXT
                        | PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS;
        mediaSession.setPlaybackState(
                new PlaybackStateCompat.Builder()
                        .setActions(actions)
                        .setState(state, PlaybackStateCompat.PLAYBACK_POSITION_UNKNOWN, 1f)
                        .build());
        String program = currentProgramTitle(main.id());
        mediaSession.setMetadata(
                new MediaMetadataCompat.Builder()
                        .putString(MediaMetadataCompat.METADATA_KEY_TITLE, main.label())
                        .putString(MediaMetadataCompat.METADATA_KEY_DISPLAY_SUBTITLE, program)
                        .build());
        mediaSession.setActive(true);
    }

    private void buildHeader() {
        LinearLayout header = new LinearLayout(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        TextView brand = text(getString(R.string.app_name), 22, TEXT);
        brand.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        brand.setSingleLine();
        brand.setEllipsize(TextUtils.TruncateAt.END);
        header.addView(brand, new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1));
        queryButton = button(R.string.search, this::searchDialog);
        addButton(header, queryButton);
        filterButton =
                button(
                        R.string.favorites,
                        () -> {
                            query = "";
                            if (favoritesOnly) category = "";
                            beforeFavorites = favoritesOnly ? null : selected;
                            favoritesOnly = !favoritesOnly;
                            renderFilter(true);
                        });
        addButton(header, filterButton);
        categoryButton = button(R.string.categories, this::categoryDialog);
        guideButton = button(R.string.guide, () -> scheduleDialog(selected));
        addButton(header, categoryButton);
        addButton(header, guideButton);
        profileButton = button(R.string.server, this::serverDialog);
        addButton(header, profileButton);
        shell.addView(scrollBar(header), new LinearLayout.LayoutParams(MATCH_PARENT, dp(50)));
    }

    private LinearLayout buildChannelBrowser(LinearLayout body) {
        LinearLayout browser = vertical();
        browser.setBackground(box(PANEL, EDGE, 12));
        browser.setPadding(dp(2), dp(2), dp(2), dp(2));
        body.addView(browser, new LinearLayout.LayoutParams(0, MATCH_PARENT, .42f));
        count = text("", 15, DIM);
        count.setSingleLine();
        count.setEllipsize(TextUtils.TruncateAt.END);
        count.setPadding(dp(12), dp(8), dp(4), dp(8));
        browser.addView(count);
        FrameLayout listArea = new FrameLayout(this);
        browser.addView(listArea, new LinearLayout.LayoutParams(MATCH_PARENT, 0, 1));
        list =
                new RecyclerView(this) {
                    @Override
                    public boolean dispatchKeyEvent(KeyEvent event) {
                        if (event.getAction() == KeyEvent.ACTION_UP
                                && isPageKey(event.getKeyCode())) return true;
                        if (event.getAction() == KeyEvent.ACTION_DOWN
                                && event.getKeyCode() == KeyEvent.KEYCODE_DPAD_RIGHT
                                && video != null
                                && video.isFocusable()) {
                            return video.requestFocus() || super.dispatchKeyEvent(event);
                        }
                        if (event.getAction() == KeyEvent.ACTION_DOWN
                                && event.getKeyCode() == KeyEvent.KEYCODE_DPAD_LEFT
                                && pager != null
                                && pager.isShown()) return pager.getChildAt(0).requestFocus();
                        return handleRemoteKey(event) || super.dispatchKeyEvent(event);
                    }
                };
        list.setId(View.generateViewId());
        list.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
        list.setHasFixedSize(true);
        list.setItemAnimator(null);
        list.setPreserveFocusAfterLayout(false);
        rows =
                new LinearLayoutManager(this) {
                    @Override
                    public void onLayoutCompleted(RecyclerView.State state) {
                        super.onLayoutCompleted(state);
                        String id = pendingJump;
                        if (id == null) return;
                        list.postOnAnimation(() -> {
                            if (destroyed || !id.equals(pendingJump) || fullscreen) return;
                            List<Channels.Channel> channels = adapter.channels;
                            if (focusedPosition >= channels.size()
                                    || !id.equals(channels.get(focusedPosition).id())) return;
                            RecyclerView.ViewHolder holder =
                                    list.findViewHolderForAdapterPosition(focusedPosition);
                            if (holder != null && holder.itemView.requestFocusFromTouch())
                                pendingJump = null;
                        });
                    }
                };
        list.setLayoutManager(rows);
        adapter = new ChannelAdapter();
        list.setAdapter(adapter);
        listArea.addView(list, new FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT));
        emptyState = vertical();
        emptyState.setGravity(Gravity.CENTER);
        emptyState.setPadding(dp(20), dp(12), dp(20), dp(12));
        empty = text("", 17, DIM);
        empty.setGravity(Gravity.CENTER);
        emptyState.addView(empty, new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT));
        emptyAction =
                button(
                        R.string.clear_search,
                        () -> {
                            if (fullLineup.isEmpty() && loadProblem != null) loadCatalog();
                            else if (!query.isBlank()) applySearch("");
                            else chooseCategory("");
                        });
        emptyAction.setId(View.generateViewId());
        LinearLayout.LayoutParams recovery = new LinearLayout.LayoutParams(WRAP_CONTENT, dp(44));
        recovery.topMargin = dp(18);
        emptyState.addView(emptyAction, recovery);
        listArea.addView(emptyState, new FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT));
        pager = new LinearLayout(this);
        pager.setPadding(dp(8), dp(3), dp(4), dp(5));
        addJumpControls(
                pager,
                R.string.skip_backward,
                R.string.skip_forward,
                this::page,
                this::jumpDialog,
                this::returnToSelectedChannel);
        TextView channelHelp = text(getString(R.string.channel_actions_hint), 15, DIM);
        channelHelp.setGravity(Gravity.CENTER_VERTICAL | Gravity.END);
        channelHelp.setSingleLine();
        channelHelp.setEllipsize(TextUtils.TruncateAt.END);
        channelHelp.setPadding(0, 0, dp(8), 0);
        pager.addView(channelHelp, new LinearLayout.LayoutParams(0, MATCH_PARENT, 1));
        browser.addView(pager);
        list.addOnScrollListener(
                new RecyclerView.OnScrollListener() {
                    @Override
                    public void onScrolled(RecyclerView view, int dx, int dy) {
                        scheduleGuide();
                    }
                });
        return browser;
    }

    private void buildVideoStage(LinearLayout body, LinearLayout browser) {
        LinearLayout stage = vertical();
        LinearLayout.LayoutParams stageSize = new LinearLayout.LayoutParams(0, MATCH_PARENT, .58f);
        stageSize.leftMargin = dp(12);
        body.addView(stage, stageSize);
        video =
                new FrameLayout(this) {
                    @Override
                    public boolean dispatchKeyEvent(KeyEvent event) {
                        return handleWatchKey(event) || super.dispatchKeyEvent(event);
                    }
                };
        video.setBackground(box(VIDEO_BG, 0, 12));
        video.setOnClickListener(view -> {
            if (fullscreen) showWatchControls();
            else if (player.primary() != null || selected != null) {
                if (player.primary() == null) tune(selected, false);
                setFullscreen(true);
            }
        });
        video.setFocusable(true);
        video.setContentDescription(getString(R.string.full_screen));
        video.setOnFocusChangeListener((view, focused) ->
                video.setForeground(focused && !fullscreen ? box(0, ACCENT, 12) : null));
        video.setOnKeyListener((view, key, event) -> {
            if (fullscreen
                    || event.getAction() != KeyEvent.ACTION_DOWN
                    || key != KeyEvent.KEYCODE_DPAD_LEFT) return false;
            returnToSelectedChannel();
            return true;
        });
        previewSlot = new View(this);
        stage.addView(previewSlot, new LinearLayout.LayoutParams(MATCH_PARENT, 0, 1));
        root.addView(video, new FrameLayout.LayoutParams(0, 0));
        root.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> layoutVideo());
        previewSlot.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> layoutVideo());
        // Swapping pictures changes their order within this layer, below the caption and controls.
        FrameLayout pictures = new FrameLayout(this);
        video.addView(pictures, new FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT));
        MpvView mainSurface = new MpvView(this);
        mainPicture = new FrameLayout(this);
        pictures.addView(mainPicture, new FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT));
        mainPicture.addView(
                mainSurface,
                new FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.CENTER));
        mainMessage = text("", 18, TEXT);
        mainMessage.setGravity(Gravity.CENTER);
        mainMessage.setPadding(dp(22), dp(12), dp(22), dp(12));
        mainPicture.addView(mainMessage, new FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT));
        previewLabel = text("", 15, TEXT);
        previewLabel.setSingleLine();
        previewLabel.setEllipsize(TextUtils.TruncateAt.END);
        previewLabel.setBackground(box(withAlpha(VIDEO_BG, 0xcc), 0, 5));
        previewLabel.setPadding(dp(10), dp(6), dp(10), dp(6));
        FrameLayout.LayoutParams previewCaption =
                new FrameLayout.LayoutParams(
                        WRAP_CONTENT, WRAP_CONTENT, Gravity.TOP | Gravity.START);
        previewCaption.setMargins(dp(12), dp(12), dp(12), 0);
        video.addView(previewLabel, previewCaption);
        inset = new FrameLayout(this);
        inset.setBackground(box(VIDEO_BG, ACCENT, 0));
        inset.setContentDescription(getString(R.string.muted_inset));
        inset.setPadding(dp(2), dp(2), dp(2), dp(2));
        MpvView insetSurface = new MpvView(this);
        inset.addView(
                insetSurface,
                new FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.CENTER));
        insetMessage = text("", 14, TEXT);
        insetMessage.setGravity(Gravity.CENTER);
        inset.addView(insetMessage, new FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT));
        pictures.addView(inset, new FrameLayout.LayoutParams(0, 0, Gravity.BOTTOM | Gravity.END));
        video.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> layoutInset());

        selectedName = text("", 20, TEXT);
        selectedName.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        selectedName.setSingleLine();
        selectedName.setEllipsize(TextUtils.TruncateAt.END);
        selectedName.setPadding(0, dp(7), 0, 0);
        stage.addView(selectedName);
        programText = text("", 15, DIM);
        programText.setMaxLines(2);
        programText.setEllipsize(TextUtils.TruncateAt.END);
        stage.addView(programText, new LinearLayout.LayoutParams(MATCH_PARENT, dp(43)));
        shell.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if (r - l == or - ol) return;
            boolean compact = r - l < dp(700);
            body.setOrientation(compact ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
            browser.setLayoutParams(
                    compact
                            ? new LinearLayout.LayoutParams(MATCH_PARENT, 0, .58f)
                            : new LinearLayout.LayoutParams(0, MATCH_PARENT, .42f));
            LinearLayout.LayoutParams size =
                    compact
                            ? new LinearLayout.LayoutParams(MATCH_PARENT, 0, .42f)
                            : new LinearLayout.LayoutParams(0, MATCH_PARENT, .58f);
            if (compact) size.topMargin = dp(8);
            else size.leftMargin = dp(12);
            stage.setLayoutParams(size);
        });
        buildWatchControls();
        player =
                new Playback(
                        this, mainSurface, insetSurface, this::updatePlayback, this::swapPictures);
    }

    private void buildWatchControls() {
        LinearLayout watchBar = vertical();
        watchBar.setBackgroundColor(withAlpha(BG, 0xdf));
        watchBar.setPadding(dp(48), dp(12), dp(48), dp(22));
        LinearLayout header = new LinearLayout(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        watchTitle = text("", 16, TEXT);
        watchTitle.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        watchTitle.setSingleLine();
        watchTitle.setEllipsize(TextUtils.TruncateAt.END);
        header.addView(watchTitle, new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1));
        watchStatus = text("", 15, DIM);
        watchStatus.setSingleLine();
        watchStatus.setEllipsize(TextUtils.TruncateAt.END);
        watchStatus.setMaxWidth(dp(380));
        watchStatus.setPadding(dp(16), 0, 0, 0);
        header.addView(watchStatus);
        watchBar.addView(header, new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT));
        LinearLayout actions = new LinearLayout(this);
        actions.setGravity(Gravity.CENTER_VERTICAL);
        returnToChannels = button(R.string.channels, () -> setFullscreen(false));
        addButton(actions, returnToChannels);
        watchPause =
                button(
                        R.string.pause,
                        () -> player.setPlaying(player.primaryStatus() == Playback.Status.PAUSED));
        addButton(actions, watchPause);
        watchRetry = button(R.string.retry, () -> player.retry(false));
        addButton(actions, watchRetry);
        watchSwap = button(R.string.swap, () -> player.swap());
        addButton(actions, watchSwap);
        watchClose = button(R.string.close_inset, () -> player.stopInset());
        addButton(actions, watchClose);
        watchRetryInset = button(R.string.retry_inset, () -> player.retry(true));
        addButton(actions, watchRetryInset);
        watchCompatible =
                button(
                        R.string.compatible_short,
                        () -> {
                            Channels.Channel current = availableChannel(player.primary());
                            if (current != null) player.tuneCompatible(api, current);
                        });
        addButton(actions, watchCompatible);
        watchGuide =
                button(
                        R.string.guide,
                        () -> {
                            if (player.primary() != null) scheduleDialog(player.primary());
                        });
        addButton(actions, watchGuide);
        LinearLayout.LayoutParams actionRow =
                new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT);
        actionRow.topMargin = dp(10);
        watchBar.addView(scrollBar(actions), actionRow);
        FrameLayout.LayoutParams bottom =
                new FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.BOTTOM);
        watchOverlay = watchBar;
        watchOverlay.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if (b - t != ob - ot) layoutInset();
        });
        video.addView(watchOverlay, bottom);
        watchOverlay.setVisibility(View.GONE);
    }

    private void loadCatalog() {
        if (api == null || catalogBusy) return;
        TvSource server = api;
        long generation = ++catalogGeneration;
        long favoriteBaseline = favoriteRevision;
        LineupCache saved = lineupCache;
        boolean hasLineup = !fullLineup.isEmpty();
        catalogBusy = true;
        loadProblem = null;
        updateCount();
        catalog.execute(() -> {
            boolean replace = hasLineup;
            if (!replace) {
                List<Channels.Channel> cached = saved.read(server);
                if (catalogGeneration != generation) return;
                if (!cached.isEmpty()) {
                    publishCatalog(server, generation, favoriteBaseline, cached, false, null);
                    replace = true;
                }
            }
            Map<String, Channels.Channel> accumulated = new LinkedHashMap<>();
            int cursor = 0;
            int pages = 0;
            int expectedTotal = -1;
            try {
                while (catalogGeneration == generation) {
                    TvSource.Page page = server.channels(cursor);
                    if (catalogGeneration != generation) return;
                    cursor = page.nextStart();
                    boolean done = cursor < 0;
                    List<Channels.Channel> snapshot;
                    if (server instanceof PlaylistSource) {
                        snapshot = page.channels();
                    } else {
                        if (page.total() >= 0) {
                            if (expectedTotal >= 0 && page.total() != expectedTotal)
                                throw new IOException(
                                        "Jellyfin changed the lineup while it was loading.");
                            expectedTotal = page.total();
                        }
                        for (Channels.Channel c : page.channels()) {
                            if (accumulated.putIfAbsent(c.id(), c) != null)
                                throw new IOException("Jellyfin repeated a channel.");
                        }
                        if (expectedTotal >= 0
                                && (accumulated.size() > expectedTotal
                                        || (done && accumulated.size() != expectedTotal)))
                            throw new IOException("Jellyfin returned an incomplete channel list.");
                        if (!done && (replace || pages++ % 3 != 0)) continue;
                        snapshot = List.copyOf(accumulated.values());
                    }
                    publishCatalog(server, generation, favoriteBaseline, snapshot, done, null);
                    if (done) {
                        if (catalogGeneration == generation) saved.write(snapshot, server);
                        return;
                    }
                }
            } catch (Exception failure) {
                boolean expired =
                        failure instanceof Jellyfin.HttpFailure http && http.status == 401;
                boolean denied = failure instanceof Jellyfin.HttpFailure http && http.status == 403;
                String error =
                        denied
                                ? getString(R.string.no_live_tv_access)
                                : needsLocalNetworkPermission()
                                        ? getString(R.string.local_network_access)
                                        : getString(R.string.channels_load_failed);
                if (catalogGeneration != generation) return;
                if (denied) {
                    saved.clear();
                    publishCatalog(server, generation, favoriteBaseline, List.of(), true, error);
                } else if (expired || replace) {
                    ui.post(() -> {
                        if (destroyed || api != server || catalogGeneration != generation) return;
                        if (expired) {
                            signOut(false);
                            return;
                        }
                        catalogBusy = false;
                        loadProblem = error;
                        updateCount();
                        toast(loadProblem);
                    });
                } else
                    publishCatalog(
                            server,
                            generation,
                            favoriteBaseline,
                            List.copyOf(accumulated.values()),
                            true,
                            error);
            }
        });
    }

    private void publishCatalog(
            TvSource server,
            long generation,
            long favoriteBaseline,
            List<Channels.Channel> snapshot,
            boolean done,
            String error) {
        List<Channels.Channel> filtered =
                snapshot.stream().filter(c -> !c.adult()).collect(Collectors.toList());
        List<Channels.Channel> safe = filtered.size() == snapshot.size() ? snapshot : filtered;
        ui.post(() -> {
            if (destroyed || api != server || catalogGeneration != generation) return;
            fullLineup = snapshot;
            filteredLineup = safe;
            catalogBusy = !done;
            loadProblem = error;
            if (done && (error == null || snapshot.isEmpty())) {
                ++guideGeneration;
                epg.clear();
                noGuideUntil = guideCheckedUntil = guideBackoffUntil = 0;
                favoriteOverrides.values().removeIf(edit -> edit.revision() <= favoriteBaseline);
                reconcilePlayback();
            }
            rebuildFavorites();
            renderFilter(false);
        });
    }

    private List<Channels.Channel> visibleLineup() {
        return qualityFilter ? filteredLineup : fullLineup;
    }

    private void reconcilePlayback() {
        List<Channels.Channel> all = visibleLineup();
        player.reconcileChannels(all);
        if (fullscreen && player.primary() == null && foreground) setFullscreen(false);
        resumeMain = currentChannel(resumeMain);
        resumeInset = currentChannel(resumeInset);
        if (resumeMain == null) resumeMainFallback = false;
        if (resumeInset == null) resumeInsetFallback = false;
        if (resumeMain == null && resumeInset != null) {
            resumeMain = resumeInset;
            resumeMainPaused = resumeInsetPaused;
            resumeMainFallback = resumeInsetFallback;
            resumeInset = null;
            resumeInsetFallback = false;
        }
    }

    private Channels.Channel currentChannel(Channels.Channel channel) {
        if (channel == null) return null;
        List<Channels.Channel> lineup = visibleLineup();
        int position = Channels.indexOf(lineup, channel.id());
        if (position < 0) return null;
        Channels.Channel current = lineup.get(position);
        return profile.direct() && !channel.name().equals(current.name()) ? null : current;
    }

    private Channels.Channel availableChannel(Channels.Channel channel) {
        if (api == null || channel == null) return null;
        Channels.Channel current = currentChannel(channel);
        if (current == null) toast(getString(R.string.channel_unavailable));
        return current;
    }

    private void rebuildFavorites() {
        HashSet<String> set = new HashSet<>();
        for (Channels.Channel c : visibleLineup()) {
            FavoriteEdit edit = favoriteOverrides.get(c.id());
            if (edit == null || !edit.name().equals(c.name()) ? c.favorite() : edit.value())
                set.add(c.id());
        }
        favorites = Set.copyOf(set);
    }

    private void renderFilter(boolean resetPosition) {
        resetSelection |= resetPosition;
        int generation = ++visibleGeneration;
        List<Channels.Channel> channels = visibleLineup();
        Set<String> stars = favorites;
        boolean starred = favoritesOnly;
        String term = query;
        Map<String, Integer> known = indexedLineup == channels ? categories : null;
        String requestedCategory = category;
        queryButton.setText(term.isBlank() ? R.string.search : R.string.search_active);
        setToolbarActive(queryButton, !term.isBlank(), 0);
        filterButton.setText(starred ? R.string.all_channels : R.string.favorites);
        setToolbarActive(filterButton, starred, 1);
        setToolbarActive(categoryButton, !starred && !requestedCategory.isEmpty(), 2);
        search.execute(() -> {
            if (generation != visibleGeneration) return;
            Map<String, Integer> options =
                    known == null ? Channels.categoryCounts(channels) : known;
            String active = options.containsKey(requestedCategory) ? requestedCategory : "";
            List<Channels.Channel> filtered =
                    Channels.filter(channels, stars, starred, starred ? "" : active, term);
            Map<String, Integer> index = Channels.jumpTargets(filtered);
            ui.post(() -> {
                if (destroyed || api == null || generation != visibleGeneration) return;
                indexedLineup = channels;
                categories = options;
                category = active;
                setToolbarActive(categoryButton, !starred && !active.isEmpty(), 2);
                View focus = list.getFocusedChild();
                int focusPosition =
                        focus == null
                                ? RecyclerView.NO_POSITION
                                : list.getChildAdapterPosition(focus);
                adapter.replaceChannels(filtered);
                jumps = index;
                int position = selected == null ? -1 : Channels.indexOf(filtered, selected.id());
                int restoredPosition =
                        position >= 0
                                ? position
                                : Channels.jumpPage(focusedPosition, filtered.size(), 0);
                if (filtered.isEmpty()) {
                    if (list.hasFocus())
                        (starred && term.isBlank() ? filterButton : queryButton)
                                .requestFocusFromTouch();
                    selected = null;
                    pendingJump = null;
                    focusedPosition = 0;
                } else if (resetSelection
                        || pendingJump != null
                        || (focus != null && restoredPosition != focusPosition)) {
                    jump(resetSelection ? 0 : restoredPosition);
                } else {
                    focusedPosition = restoredPosition;
                    selected = filtered.get(focusedPosition);
                }
                boolean focusRecovery = resetSelection && filtered.isEmpty();
                resetSelection = false;
                updateCount();
                if (focusRecovery && emptyAction.isShown()) emptyAction.requestFocus();
                updateSelection();
                scheduleGuide();
            });
        });
    }

    private void updateCount() {
        int n = adapter.getItemCount();
        boolean hasLineup = !fullLineup.isEmpty();
        boolean canClear = !query.isBlank() || favoritesOnly;
        boolean canRetry = !hasLineup && loadProblem != null;
        boolean canSearch = !visibleLineup().isEmpty() || !query.isBlank();
        setHeaderAction(queryButton, canSearch);
        setHeaderAction(filterButton, !visibleLineup().isEmpty() || favoritesOnly);
        setHeaderAction(categoryButton, !categories.isEmpty());
        if (n == 0 && pager.hasFocus()) focusAvailableHeader();
        String label =
                getResources()
                        .getQuantityString(
                                favoritesOnly ? R.plurals.favorite_count : R.plurals.channel_count,
                                n,
                                n);
        if (!hasLineup && (catalogBusy || canRetry)) label = getString(R.string.channels);
        else if (catalogBusy) label = getString(R.string.refreshing_channel_count, label);
        else if (loadProblem != null && hasLineup)
            label = getString(R.string.partial_channel_count, label);
        if (!query.isBlank()) label = getString(R.string.search_channel_count, label, query);
        if (!favoritesOnly && !category.isEmpty())
            label = getString(R.string.category_count, category, label);
        count.setText(label);
        emptyState.setVisibility(n == 0 ? View.VISIBLE : View.GONE);
        pager.setVisibility(n == 0 ? View.GONE : View.VISIBLE);
        boolean canRecover = n == 0 && (hasLineup || !catalogBusy) && (canRetry || canClear);
        if (!canRecover && emptyAction.hasFocus()) focusAvailableHeader();
        emptyAction.setVisibility(canRecover ? View.VISIBLE : View.GONE);
        emptyAction.setText(
                canRetry
                        ? R.string.retry
                        : !query.isBlank() ? R.string.clear_search : R.string.all_channels);
        int downTarget = canRecover ? emptyAction.getId() : list.getId();
        queryButton.setNextFocusDownId(downTarget);
        categoryButton.setNextFocusDownId(downTarget);
        filterButton.setNextFocusDownId(downTarget);
        guideButton.setNextFocusDownId(downTarget);
        profileButton.setNextFocusDownId(downTarget);
        empty.setText(
                canRetry
                        ? loadProblem
                        : getString(
                                catalogBusy && !hasLineup
                                        ? R.string.loading_channels
                                        : !query.isBlank()
                                                ? R.string.no_matching_channels
                                                : favoritesOnly
                                                        ? R.string.no_favorites
                                                        : qualityFilter && !fullLineup.isEmpty()
                                                                ? R.string.no_filtered_channels
                                                                : R.string.no_channels));
    }

    private void focusAvailableHeader() {
        (queryButton.isEnabled() ? queryButton : profileButton).requestFocusFromTouch();
    }

    private void setHeaderAction(Button action, boolean enabled) {
        if (!enabled && action.hasFocus())
            (action != queryButton && queryButton.isEnabled() ? queryButton : profileButton)
                    .requestFocusFromTouch();
        action.setEnabled(enabled);
        action.setFocusable(enabled);
    }

    private void searchDialog() {
        EditText field =
                edit(
                        getString(R.string.search_hint),
                        InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        field.setText(query);
        field.setSelectAllOnFocus(true);
        field.setMinimumHeight(dp(52));
        field.setImeOptions(EditorInfo.IME_ACTION_SEARCH | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        TvDialog dialog = new TvDialog(this, getString(R.string.find_channel));
        dialog.add(field, 16);
        LinearLayout actions = new LinearLayout(this);
        Button submit =
                dialog.action(R.string.search, () -> applySearch(field.getText().toString()));
        submit.setId(View.generateViewId());
        field.setNextFocusDownId(submit.getId());
        addButton(actions, submit);
        if (!query.isBlank())
            addButton(actions, dialog.action(R.string.clear_search, () -> applySearch("")));
        addButton(actions, button(R.string.cancel, dialog::dismiss));
        dialog.add(actions, 12);
        field.setOnEditorActionListener((view, action, event) -> {
            if (action != EditorInfo.IME_ACTION_SEARCH) return false;
            submit.performClick();
            return true;
        });
        dialog.show(field);
        WindowCompat.getInsetsController(dialog.window(), field)
                .show(WindowInsetsCompat.Type.ime());
    }

    private void applySearch(String value) {
        query = value.trim();
        renderFilter(true);
    }

    private void chooseCategory(String value) {
        category = value;
        query = "";
        favoritesOnly = false;
        beforeFavorites = null;
        renderFilter(true);
    }

    private void categoryDialog() {
        List<String> names = new ArrayList<>(categories.keySet());
        List<String> labels = new ArrayList<>();
        labels.add(getString(R.string.all_channels));
        for (String name : names)
            labels.add(
                    getString(R.string.category_count, name, String.valueOf(categories.get(name))));
        TvDialog dialog = new TvDialog(this, getString(R.string.categories));
        int current = favoritesOnly ? 0 : names.indexOf(category) + 1;
        int[] selectedPos = {current};
        GradientDrawable activeRowBg = box(ACTIVE, 0, 5);
        Typeface mediumTypeface = Typeface.create("sans-serif-medium", Typeface.NORMAL);
        Typeface normalTypeface = Typeface.create("sans", Typeface.NORMAL);
        ListView choices = new ListView(this);
        choices.setBackground(box(BG, 0, 8));
        choices.setPadding(dp(4), dp(4), dp(4), dp(4));
        choices.setDivider(null);
        choices.setDividerHeight(dp(4));
        choices.setSelector(box(withAlpha(ACCENT, 0x38), ACCENT, 5, 3));
        choices.setDrawSelectorOnTop(true);
        choices.setAdapter(
                new ArrayAdapter<>(this, 0, labels) {
                    @Override
                    public View getView(int position, View convertView, ViewGroup parent) {
                        TextView item =
                                convertView instanceof TextView view ? view : text("", 16, TEXT);
                        item.setText(labels.get(position));
                        item.setSingleLine();
                        item.setEllipsize(TextUtils.TruncateAt.END);
                        item.setGravity(Gravity.CENTER_VERTICAL);
                        item.setMinHeight(dp(46));
                        item.setPadding(dp(14), dp(8), dp(14), dp(8));
                        boolean active = position == current;
                        item.setTextColor(TEXT);
                        item.setTypeface(active ? mediumTypeface : normalTypeface);
                        item.setBackground(active ? activeRowBg : null);
                        return item;
                    }
                });
        choices.setChoiceMode(ListView.CHOICE_MODE_SINGLE);
        choices.setItemChecked(current, true);
        choices.setSelection(current);
        choices.setOnItemSelectedListener(
                new AdapterView.OnItemSelectedListener() {
                    @Override
                    public void onItemSelected(AdapterView<?> parent, View view, int pos, long id) {
                        selectedPos[0] = pos;
                    }

                    @Override
                    public void onNothingSelected(AdapterView<?> parent) {}
                });
        choices.setOnItemClickListener((parent, view, position, id) -> {
            dialog.onDismiss(() -> chooseCategory(position == 0 ? "" : names.get(position - 1)));
            dialog.dismiss();
        });
        dialog.add(choices, 12);
        choices.getLayoutParams().height = dp(Math.min(250, labels.size() * 50));
        if (names.size() > 50) {
            LinearLayout bar = new LinearLayout(this);
            IntConsumer goTo =
                    position -> {
                        selectedPos[0] = position;
                        choices.requestFocusFromTouch();
                        choices.setSelection(position);
                    };
            addJumpControls(
                    bar,
                    R.string.skip_categories_backward,
                    R.string.skip_categories_forward,
                    delta -> {
                        int cur = choices.getSelectedItemPosition();
                        int base = cur >= 0 ? cur : selectedPos[0];
                        int target = Channels.jumpPage(base, labels.size(), delta);
                        selectedPos[0] = target;
                        choices.setSelection(target);
                    },
                    () -> {
                        Map<String, Integer> targets = Channels.categoryJumpTargets(names);
                        TvDialog index = new TvDialog(this, getString(R.string.jump_to_category));
                        showJumpIndex(
                                index,
                                index.action(R.string.first_category, () -> goTo.accept(1)),
                                index.action(
                                        R.string.last_category, () -> goTo.accept(names.size())),
                                targets.keySet(),
                                letter -> goTo.accept(targets.get(letter) + 1));
                    },
                    () -> {
                        choices.requestFocus();
                        choices.setSelection(selectedPos[0]);
                    });
            choices.setOnKeyListener((v, key, event) ->
                    event.getAction() == KeyEvent.ACTION_DOWN
                            && key == KeyEvent.KEYCODE_DPAD_LEFT
                            && bar.getChildAt(0).requestFocus());
            dialog.add(bar, 8);
        }
        dialog.show(choices);
    }

    private void addJumpControls(
            LinearLayout bar,
            int backLabel,
            int forwardLabel,
            IntConsumer page,
            Runnable showIndex,
            Runnable focusList) {
        Button previous = button("−50", () -> page.accept(-50));
        previous.setContentDescription(getString(backLabel));
        addButton(bar, previous);
        Button next = button("+50", () -> page.accept(50));
        next.setContentDescription(getString(forwardLabel));
        addButton(bar, next);
        Button jumpButton = button(R.string.jump, showIndex);
        addButton(bar, jumpButton);
        for (Button pageButton : List.of(previous, next, jumpButton)) {
            pageButton.setOnKeyListener((view, key, event) -> {
                if (event.getAction() != KeyEvent.ACTION_DOWN || key != KeyEvent.KEYCODE_DPAD_UP)
                    return false;
                focusList.run();
                return true;
            });
        }
    }

    private void jumpDialog() {
        if (adapter.getItemCount() == 0) return;
        TvDialog dialog = new TvDialog(this, getString(R.string.jump_to_channel));
        showJumpIndex(
                dialog,
                dialog.action(R.string.first_channel, () -> jump(0)),
                dialog.action(R.string.last_channel, () -> jump(adapter.getItemCount() - 1)),
                jumps.keySet(),
                letter -> {
                    Integer position = jumps.get(letter);
                    if (position != null) jump(position);
                });
    }

    private void showJumpIndex(
            TvDialog dialog, Button first, Button last, Set<String> keys, Consumer<String> select) {
        LinearLayout edges = new LinearLayout(this);
        addButton(edges, first);
        addButton(edges, last);
        dialog.add(edges, 14);
        int column = 0;
        int columns = root.getWidth() >= dp(620) ? 6 : 4;
        LinearLayout grid = vertical();
        LinearLayout letters = null;
        for (String letter : keys) {
            if (column++ % columns == 0) {
                letters = new LinearLayout(this);
                LinearLayout.LayoutParams rowSize =
                        new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT);
                rowSize.topMargin = dp(7);
                grid.addView(letters, rowSize);
            }
            Button choice = dialog.action(letter, () -> select.accept(letter));
            choice.setContentDescription(getString(R.string.jump_to_letter, letter));
            LinearLayout.LayoutParams cell = new LinearLayout.LayoutParams(0, dp(44), 1);
            cell.rightMargin = dp(8);
            letters.addView(choice, cell);
        }
        while (letters != null && column++ % columns != 0) {
            LinearLayout.LayoutParams cell = new LinearLayout.LayoutParams(0, dp(44), 1);
            cell.rightMargin = dp(8);
            letters.addView(new View(this), cell);
        }
        if (columns == 4 && keys.size() > 16) dialog.scroll(grid, 220);
        else dialog.add(grid, 4);
        dialog.show(first);
    }

    private void page(int delta) {
        jump(Channels.jumpPage(focusedPosition, adapter.getItemCount(), delta), !pager.hasFocus());
    }

    private void jump(int index) {
        jump(index, true);
    }

    private void jump(int index, boolean focusRow) {
        if (adapter.getItemCount() == 0 || index < 0 || index >= adapter.getItemCount()) return;
        focusedPosition = index;
        selected = adapter.channels.get(index);
        updateSelection();
        // Park focus outside the recycled rows until the target has been laid out.
        // Otherwise RecyclerView can scroll the previously focused row back into view.
        pendingJump = focusRow ? selected.id() : null;
        list.stopScroll();
        if (list.hasFocus()) queryButton.requestFocus();
        rows.scrollToPositionWithOffset(index, 0);
        scheduleGuide();
    }

    private boolean isPlayingSelection() {
        return selected != null
                && player.primary() != null
                && selected.id().equals(player.primary().id());
    }

    private void updateSelection() {
        if (api == null || selectedName == null) return;
        selectedName.setText(
                selected == null ? getString(R.string.no_channel_selected) : selected.label());
        programText.setText(selected == null ? "" : guideLine(selected.id(), true));
        setHeaderAction(guideButton, selected != null);
        boolean tuned = isPlayingSelection();
        Channels.Channel playing = player.primary();
        boolean paused = player.primaryStatus() == Playback.Status.PAUSED;
        previewLabel.setText(
                playing == null
                        ? ""
                        : getString(
                                paused ? R.string.paused_channel : R.string.watching_channel,
                                playing.label()));
        previewLabel.setVisibility(
                !fullscreen
                                && playing != null
                                && (paused || (!tuned && player.primaryStatus().live()))
                        ? View.VISIBLE
                        : View.GONE);
    }

    private void setFavorite(Channels.Channel channel, boolean value) {
        Channels.Channel current = availableChannel(channel);
        if (current == null) return;
        TvSource server = api;
        if (!pendingFavorites.add(current.id())) return;
        Runnable save =
                () -> {
                    boolean ok;
                    try {
                        server.favorite(current, value);
                        ok = true;
                    } catch (Exception failure) {
                        ok = false;
                    }
                    boolean saved = ok;
                    ui.post(() -> {
                        if (destroyed || api != server) return;
                        pendingFavorites.remove(current.id());
                        if (saved) {
                            favoriteOverrides.put(
                                    current.id(),
                                    new FavoriteEdit(current.name(), value, ++favoriteRevision));
                            rebuildFavorites();
                            if (favoritesOnly) renderFilter(false);
                            else refreshGuideRows();
                        } else toast(getString(R.string.favorite_update_failed));
                    });
                };
        // Playlist favorites only update SharedPreferences. Apply before a switch can
        // destroy this activity and cancel its queued account work.
        if (server instanceof PlaylistSource) save.run();
        else accounts.execute(save);
    }

    private void channelActions(Channels.Channel selection) {
        Channels.Channel channel = availableChannel(selection);
        if (channel == null) return;
        int position = Channels.indexOf(adapter.channels, channel.id());
        if (position >= 0) focusedPosition = position;
        selected = channel;
        updateSelection();
        TvDialog dialog = new TvDialog(this, channel.label());
        Button watch = dialog.action(R.string.play_channel, () -> tune(channel, false));
        dialog.add(watch, 16);
        if (player.primary() != null && !player.primary().id().equals(channel.id())) {
            Channels.Channel insetChannel = player.secondary();
            boolean inInset = insetChannel != null && insetChannel.id().equals(channel.id());
            if (!inInset || player.secondaryStatus().failed()) {
                dialog.add(
                        dialog.action(
                                inInset ? R.string.retry_inset : R.string.play_in_inset,
                                () -> tune(channel, true)),
                        8);
            }
            if (inInset)
                dialog.add(dialog.action(R.string.close_inset, () -> player.stopInset()), 8);
        }
        dialog.add(dialog.action(R.string.guide, () -> scheduleDialog(channel)), 8);
        boolean starred = favorites.contains(channel.id());
        Button favorite =
                dialog.action(
                        starred ? R.string.remove_favorite : R.string.add_favorite,
                        () -> setFavorite(channel, !starred));
        favorite.setEnabled(!pendingFavorites.contains(channel.id()));
        dialog.add(favorite, 8);
        if (!profile.direct())
            dialog.add(
                    dialog.action(
                            R.string.compatible_stream,
                            () -> {
                                Channels.Channel current = availableChannel(channel);
                                if (current != null) player.tuneCompatible(api, current);
                            }),
                    8);
        dialog.show(watch);
    }

    private void tune(Channels.Channel channel, boolean small) {
        Channels.Channel current = availableChannel(channel);
        if (current == null) return;
        if (small && player.primary() == null) small = false;
        player.tune(api, current, small);
    }

    private void updatePlaybackDetails() {
        Channels.Channel main = player.primary(), small = player.secondary();
        mainMessage.setText(
                main == null
                        ? getString(R.string.choose_channel)
                        : getString(
                                R.string.playback_message, main.label(), player.primaryDetail()));
        insetMessage.setText(
                small == null
                        ? ""
                        : getString(
                                R.string.playback_message,
                                small.label(),
                                player.secondaryDetail()));
    }

    private void updatePlayback() {
        if (api == null || player == null) return;
        Channels.Channel main = player.primary(), small = player.secondary();
        Playback.Status status = player.primaryStatus(), smallStatus = player.secondaryStatus();
        ui.removeCallbacks(loadingRefresh);
        updatePlaybackDetails();
        if (foreground && (loading(status) || loading(smallStatus)))
            ui.postDelayed(loadingRefresh, LOADING_REFRESH_MS);
        mainMessage.setGravity(main == null ? Gravity.CENTER : Gravity.TOP | Gravity.START);
        mainMessage.setBackgroundColor(main == null ? 0x00000000 : withAlpha(VIDEO_BG, 0xaa));
        mainMessage.setVisibility(
                status.live() || status == Playback.Status.PAUSED ? View.GONE : View.VISIBLE);
        inset.setVisibility(small == null ? View.GONE : View.VISIBLE);
        insetMessage.setBackgroundColor(withAlpha(VIDEO_BG, 0xaa));
        insetMessage.setVisibility(smallStatus.live() ? View.GONE : View.VISIBLE);
        watchTitle.setText(
                main == null
                        ? ""
                        : small == null
                                ? main.label()
                                : getString(R.string.watch_title, main.label(), small.label()));
        updateWatchStatus(main, status);
        if (!status.failed() && watchRetry.hasFocus()) returnToChannels.requestFocus();
        watchRetry.setVisibility(status.failed() ? View.VISIBLE : View.GONE);
        if (!player.canPause() && watchPause.hasFocus()) returnToChannels.requestFocus();
        watchPause.setEnabled(player.canPause());
        watchPause.setText(
                status == Playback.Status.PAUSED ? R.string.resume_live : R.string.pause);
        if (small == null && (watchSwap.hasFocus() || watchClose.hasFocus()))
            returnToChannels.requestFocus();
        watchSwap.setVisibility(small == null ? View.GONE : View.VISIBLE);
        watchClose.setVisibility(small == null ? View.GONE : View.VISIBLE);
        boolean canRetryInset = small != null && smallStatus.failed();
        if (!canRetryInset && watchRetryInset.hasFocus()) returnToChannels.requestFocus();
        watchRetryInset.setVisibility(canRetryInset ? View.VISIBLE : View.GONE);
        boolean canCompatible =
                main != null && !profile.direct() && status.failed() && !player.primaryFallback();
        if (!canCompatible && watchCompatible.hasFocus()) returnToChannels.requestFocus();
        watchCompatible.setVisibility(canCompatible ? View.VISIBLE : View.GONE);
        if (main == null && watchGuide.hasFocus()) returnToChannels.requestFocus();
        watchGuide.setVisibility(main == null ? View.GONE : View.VISIBLE);
        String nextPrimary = main == null ? "" : main.id();
        String nextSecondary = small == null ? "" : small.id();
        if (!nextPrimary.equals(playingPrimaryId) || !nextSecondary.equals(playingSecondaryId)) {
            boolean primaryChanged = !nextPrimary.equals(playingPrimaryId);
            playingPrimaryId = nextPrimary;
            playingSecondaryId = nextSecondary;
            refreshGuideRows();
            if (fullscreen && primaryChanged) scheduleGuide();
        }
        root.setKeepScreenOn(foreground && player.hasVideo());
        updateMediaSession(main, status);
        updateSelection();
        if (fullscreen) {
            if (status.failed() || smallStatus.failed() || status == Playback.Status.PAUSED)
                showWatchControls();
            else scheduleWatchControls();
        }
    }

    private void scheduleWatchControls() {
        ui.removeCallbacks(hideWatchControls);
        if (fullscreen && foreground && watchOverlay.isShown())
            ui.postDelayed(hideWatchControls, 5_000);
    }

    private void updateWatchStatus(Channels.Channel main, Playback.Status status) {
        String statusText =
                main == null
                        ? ""
                        : getString(
                                status.failed()
                                        ? R.string.unavailable
                                        : status == Playback.Status.LIVE_COMPATIBLE
                                                ? R.string.live_compatible_short
                                                : status.label);
        if (main != null && status.live()) {
            String program = currentProgramTitle(main.id());
            if (!program.isEmpty()) statusText = statusText + " · " + program;
        }
        watchStatus.setText(statusText);
    }

    private void setToolbarActive(Button button, boolean active, int slot) {
        boolean previous =
                slot == 0
                        ? queryButtonActive
                        : slot == 1 ? filterButtonActive : categoryButtonActive;
        if (previous == active) return;
        if (slot == 0) queryButtonActive = active;
        else if (slot == 1) filterButtonActive = active;
        else categoryButtonActive = active;
        button.setBackground(focusBackground(active ? ACTIVE : BAR));
    }

    private void showWatchControls() {
        if (!fullscreen) return;
        if (player != null) updateWatchStatus(player.primary(), player.primaryStatus());
        scheduleGuide();
        boolean hidden = watchOverlay.getVisibility() != View.VISIBLE;
        watchOverlay.setVisibility(View.VISIBLE);
        layoutInset();
        if (hidden || video.isFocused()) returnToChannels.requestFocus();
        scheduleWatchControls();
    }

    private void swapPictures() {
        FrameLayout previous = mainPicture;
        mainPicture = inset;
        inset = previous;
        TextView message = mainMessage;
        mainMessage = insetMessage;
        insetMessage = message;
        mainPicture.setPadding(0, 0, 0, 0);
        mainPicture.setBackground(null);
        mainPicture.setContentDescription(null);
        mainPicture.setLayoutParams(new FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT));
        mainMessage.setTextSize(18);
        mainMessage.setPadding(
                dp(fullscreen ? 48 : 22),
                dp(fullscreen ? 27 : 12),
                dp(fullscreen ? 48 : 22),
                dp(fullscreen ? 27 : 12));
        inset.setPadding(dp(2), dp(2), dp(2), dp(2));
        inset.setBackground(box(VIDEO_BG, ACCENT, 0));
        inset.setContentDescription(getString(R.string.muted_inset));
        inset.setLayoutParams(new FrameLayout.LayoutParams(0, 0, Gravity.BOTTOM | Gravity.END));
        insetMessage.setTextSize(14);
        insetMessage.setPadding(0, 0, 0, 0);
        inset.bringToFront();
        layoutInset();
    }

    private void layoutInset() {
        FrameLayout.LayoutParams size = (FrameLayout.LayoutParams) inset.getLayoutParams();
        int width = Math.round(video.getWidth() / (float) Math.sqrt(8));
        int height = Math.round(video.getHeight() / (float) Math.sqrt(8));
        int margin = dp(12);
        int barHeight =
                watchOverlay.getHeight() > 0 ? watchOverlay.getHeight() : dp(WATCH_BAR_HEIGHT);
        int bottom =
                margin
                        + (fullscreen && watchOverlay.getVisibility() == View.VISIBLE
                                ? barHeight
                                : 0);
        if (size.width == width
                && size.height == height
                && size.rightMargin == margin
                && size.bottomMargin == bottom) return;
        size.width = width;
        size.height = height;
        size.rightMargin = margin;
        size.bottomMargin = bottom;
        inset.setLayoutParams(size);
    }

    private void layoutVideo() {
        // Keep both native surfaces attached while changing the video area's bounds.
        int width = Math.max(0, root.getWidth() - root.getPaddingLeft() - root.getPaddingRight());
        int height = Math.max(0, root.getHeight() - root.getPaddingTop() - root.getPaddingBottom());
        int left = 0, top = 0;
        if (!fullscreen) {
            int[] anchor = new int[2], origin = new int[2];
            previewSlot.getLocationInWindow(anchor);
            root.getLocationInWindow(origin);
            left = anchor[0] - origin[0] - root.getPaddingLeft();
            top = anchor[1] - origin[1] - root.getPaddingTop();
            width = previewSlot.getWidth();
            height = previewSlot.getHeight();
        }
        FrameLayout.LayoutParams size = (FrameLayout.LayoutParams) video.getLayoutParams();
        if (size.width == width
                && size.height == height
                && size.leftMargin == left
                && size.topMargin == top) return;
        size.width = width;
        size.height = height;
        size.leftMargin = left;
        size.topMargin = top;
        video.setLayoutParams(size);
    }

    private void setFullscreen(boolean enabled) {
        if (fullscreen == enabled || video == null) return;
        fullscreen = enabled;
        if (player != null) player.setFullscreen(enabled);
        video.setForeground(null);
        revealKey = KeyEvent.KEYCODE_UNKNOWN;
        ui.removeCallbacks(hideWatchControls);
        shell.setVisibility(enabled ? View.INVISIBLE : View.VISIBLE);
        watchOverlay.setVisibility(View.GONE);
        layoutVideo();
        if (enabled) video.requestFocus();
        else returnToSelectedChannel();
        layoutInset();
        mainMessage.setPadding(
                dp(fullscreen ? 48 : 22),
                dp(fullscreen ? 27 : 12),
                dp(fullscreen ? 48 : 22),
                dp(fullscreen ? 27 : 12));
        updatePlayback();
        if (!enabled) refreshGuideRows();
        scheduleGuide();
    }

    private void scheduleGuide() {
        ui.removeCallbacks(guideRefresh);
        if (foreground && api != null) ui.postDelayed(guideRefresh, 220);
    }

    private void visibleGuide() {
        if (api == null || signIn != null || guideBusy || !foreground) return;
        long elapsed = SystemClock.elapsedRealtime();
        long window = GuideCache.window(System.currentTimeMillis());
        if (window != guideWindow) {
            guideWindow = window;
            noGuideUntil = guideCheckedUntil = guideBackoffUntil = 0;
        }
        if (elapsed < noGuideUntil || elapsed < guideBackoffUntil) return;
        List<String> ids = new ArrayList<>(GUIDE_BATCH);
        if (fullscreen) {
            Channels.Channel main = player == null ? null : player.primary();
            if (main != null && epg.get(window, main.id(), elapsed) == null) ids.add(main.id());
        } else {
            int first = rows.findFirstVisibleItemPosition(),
                    last = rows.findLastVisibleItemPosition();
            if (first < 0 || last < first) return;
            List<Channels.Channel> snapshot = adapter.channels;
            for (int i = first; i <= last && i < snapshot.size() && ids.size() < GUIDE_BATCH; i++) {
                String id = snapshot.get(i).id();
                if (epg.get(window, id, elapsed) == null) ids.add(id);
            }
        }
        if (ids.isEmpty()) return;
        boolean probe = elapsed >= guideCheckedUntil;
        int generation = guideGeneration;
        TvSource server = api;
        guideBusy = true;
        guide.execute(
                () -> {
                    try {
                        boolean available = !probe || server.hasGuide(window, GUIDE_HOURS);
                        Map<String, List<Channels.Program>> result =
                                available ? server.programs(ids, window, GUIDE_HOURS) : Map.of();
                        ui.post(
                                () -> {
                                    if (destroyed || api != server) return;
                                    guideBusy = false;
                                    if (generation != guideGeneration) {
                                        scheduleGuide();
                                        return;
                                    }
                                    long time = SystemClock.elapsedRealtime();
                                    if (probe) guideCheckedUntil = time + GuideCache.FRESH;
                                    if (!available) noGuideUntil = time + GuideCache.FRESH;
                                    else
                                        result.forEach(
                                                (id, programs) ->
                                                        epg.put(window, id, programs, time));
                                    refreshGuideDisplay();
                                    if (available) scheduleGuide();
                                });
                    } catch (Exception | OutOfMemoryError failure) {
                        ui.post(
                                () -> {
                                    if (destroyed || api != server) return;
                                    guideBusy = false;
                                    if (generation != guideGeneration) {
                                        scheduleGuide();
                                        return;
                                    }
                                    guideBackoffUntil = SystemClock.elapsedRealtime() + 15_000;
                                    refreshGuideDisplay();
                                });
                    }
                });
    }

    private void refreshGuideDisplay() {
        if (fullscreen) {
            if (player != null) updateWatchStatus(player.primary(), player.primaryStatus());
        } else {
            refreshGuideRows();
        }
    }

    private void refreshGuideRows() {
        if (adapter == null || rows == null) return;
        int first = rows.findFirstVisibleItemPosition(), last = rows.findLastVisibleItemPosition();
        if (first >= 0 && last >= first && last < adapter.getItemCount()) {
            adapter.notifyItemRangeChanged(first, last - first + 1);
        }
        updateSelection();
    }

    private String currentProgramTitle(String id) {
        long time = System.currentTimeMillis(), elapsed = SystemClock.elapsedRealtime();
        List<Channels.Program> schedule = epg.get(GuideCache.window(time), id, elapsed);
        if (schedule == null) return "";
        Channels.Program current = Channels.now(schedule, time);
        return current == null ? "" : current.title();
    }

    private String guideLine(String id, boolean details) {
        long time = System.currentTimeMillis(), elapsed = SystemClock.elapsedRealtime();
        long window = GuideCache.window(time);
        List<Channels.Program> schedule = epg.get(window, id, elapsed);
        if (schedule == null) {
            if (window == guideWindow && elapsed < noGuideUntil)
                return details ? getString(R.string.no_server_guide) : "";
            if (window == guideWindow && elapsed < guideBackoffUntil)
                return details ? getString(R.string.guide_unavailable) : "";
            return "";
        }
        Channels.Program current = Channels.now(schedule, time),
                next = Channels.next(schedule, time);
        if (current == null && next == null) return details ? getString(R.string.no_listings) : "";
        String info =
                current == null
                        ? nextProgram(next)
                        : getString(R.string.guide_now, current.title());
        return details && current != null && next != null ? info + '\n' + nextProgram(next) : info;
    }

    private String nextProgram(Channels.Program program) {
        return getString(
                R.string.guide_next, clock.format(new Date(program.start())), program.title());
    }

    private void scheduleDialog(Channels.Channel selection) {
        Channels.Channel channel = availableChannel(selection);
        if (channel == null) return;
        TvSource server = api;
        long initial = GuideCache.window(System.currentTimeMillis());
        long step = GUIDE_HOURS * 3_600_000L;
        long limit = initial + GUIDE_DAYS * 86_400_000L;
        TvDialog dialog = new TvDialog(this, channel.label());
        TextView caption = text("", 16, ACCENT);
        dialog.add(caption, 8);
        LinearLayout entries = vertical();
        ScrollView schedule = dialog.scroll(entries, 160);
        LinearLayout actions = new LinearLayout(this);
        Button earlier = button(R.string.earlier, null);
        Button later = button(R.string.later, null);
        Button now = button(R.string.guide_current, null);
        Button close = button(R.string.close, dialog::dismiss);
        Button retry = button(R.string.retry, null);
        addButton(actions, earlier);
        addButton(actions, now);
        addButton(actions, later);
        addButton(actions, close);
        boolean alreadyPlaying =
                player != null
                        && player.primary() != null
                        && player.primary().id().equals(channel.id());
        if (!alreadyPlaying)
            addButton(actions, dialog.action(R.string.watch_channel, () -> tune(channel, false)));
        dialog.add(scrollBar(actions), 14);
        class Schedule implements Runnable {
            private long window;
            private int revision;
            private Future<?> request;

            void cancel() {
                ++revision;
                ui.removeCallbacks(this);
                if (request != null) request.cancel(false);
            }

            void display(List<Channels.Program> programs) {
                showSchedule(entries, programs);
                schedule.post(
                        () -> schedule.setFocusable(entries.getHeight() > schedule.getHeight()));
            }

            @Override
            public void run() {
                if (destroyed || server != api || !dialog.isShowing()) return;
                long from = window;
                int generation = guideGeneration;
                int started = revision;
                request =
                        guide.submit(
                                () -> {
                                    try {
                                        var programs =
                                                server.programs(
                                                                List.of(channel.id()),
                                                                from,
                                                                GUIDE_HOURS)
                                                        .get(channel.id());
                                        ui.post(() -> complete(started, generation, programs));
                                    } catch (Exception | OutOfMemoryError failure) {
                                        ui.post(() -> complete(started, generation, null));
                                    }
                                });
            }

            private void complete(int started, int generation, List<Channels.Program> programs) {
                if (destroyed || server != api || !dialog.isShowing() || revision != started)
                    return;
                if (generation != guideGeneration) {
                    run();
                } else if (programs == null) {
                    scheduleMessage(entries, R.string.guide_load_failed);
                    LinearLayout.LayoutParams size =
                            new LinearLayout.LayoutParams(WRAP_CONTENT, dp(44));
                    size.topMargin = dp(12);
                    entries.addView(retry, size);
                } else {
                    epg.put(window, channel.id(), programs, SystemClock.elapsedRealtime());
                    display(programs);
                }
            }

            void load(long target) {
                cancel();
                long from = Math.max(initial, Math.min(limit, target));
                window = from;
                boolean current = from == GuideCache.window(System.currentTimeMillis());
                if ((from == initial && earlier.hasFocus()) || (current && now.hasFocus()))
                    later.requestFocus();
                if (from == limit && later.hasFocus()) earlier.requestFocus();
                earlier.setEnabled(from > initial);
                later.setEnabled(from < limit);
                now.setEnabled(!current);
                Date date = new Date(from);
                Date end = new Date(from + step);
                String startDate = guideDate.format(date), endDate = guideDate.format(end);
                caption.setText(
                        startDate.equals(endDate)
                                ? getString(
                                        R.string.guide_window,
                                        startDate,
                                        clock.format(date),
                                        clock.format(end))
                                : getString(
                                        R.string.guide_window_overnight,
                                        startDate,
                                        clock.format(date),
                                        endDate,
                                        clock.format(end)));
                if (retry.hasFocus() || schedule.hasFocus())
                    (later.isEnabled() ? later : earlier).requestFocus();
                schedule.scrollTo(0, 0);
                List<Channels.Program> cached =
                        epg.get(from, channel.id(), SystemClock.elapsedRealtime());
                schedule.setFocusable(false);
                if (cached != null) display(cached);
                else {
                    scheduleMessage(entries, R.string.guide_loading);
                    ui.postDelayed(this, 150);
                }
            }
        }
        Schedule page = new Schedule();
        retry.setOnClickListener(view -> page.load(page.window));
        earlier.setOnClickListener(view -> page.load(page.window - step));
        later.setOnClickListener(view -> page.load(page.window + step));
        now.setOnClickListener(view -> page.load(GuideCache.window(System.currentTimeMillis())));
        dialog.onDismiss(page::cancel);
        page.load(initial);
        dialog.show(later);
    }

    private void showSchedule(LinearLayout entries, List<Channels.Program> programs) {
        if (programs.isEmpty()) {
            scheduleMessage(entries, R.string.no_listings);
            return;
        }
        entries.removeAllViews();
        long now = System.currentTimeMillis();
        for (Channels.Program program : programs) {
            LinearLayout row = new LinearLayout(this);
            row.setPadding(0, dp(5), 0, dp(5));
            boolean live = program.onAir(now);
            TextView time = text(clock.format(new Date(program.start())), 15, live ? ACCENT : DIM);
            row.addView(time, new LinearLayout.LayoutParams(dp(98), WRAP_CONTENT));
            LinearLayout info = vertical();
            TextView title = text(program.title(), 17, TEXT);
            title.setMaxLines(2);
            title.setEllipsize(TextUtils.TruncateAt.END);
            info.addView(title);
            if (!program.description().isEmpty()) {
                TextView summary = text(program.description(), 14, DIM);
                summary.setMaxLines(2);
                summary.setEllipsize(TextUtils.TruncateAt.END);
                summary.setPadding(0, dp(2), 0, 0);
                info.addView(summary);
            }
            row.addView(info, new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1));
            if (live) {
                TextView badge = text(getString(R.string.now), 14, ACCENT);
                badge.setPadding(dp(8), 0, 0, 0);
                row.addView(badge);
            }
            entries.addView(row);
        }
    }

    private void scheduleMessage(LinearLayout entries, int message) {
        entries.removeAllViews();
        entries.addView(text(getString(message), 17, DIM));
    }

    void openPhoneSetup() {
        phone.show(null);
    }

    void phoneSubmitted(JSONObject form) {
        String method = form.optString("method");
        if (method.equals("cancel")) return;
        if (method.equals("backup")) {
            toast(getString(R.string.backup_sent));
            return;
        }
        if (method.equals("restore")) {
            saveProfiles(
                    valid -> store.restore(this, form.getJSONArray("profiles"), valid),
                    null,
                    R.string.restore_failed);
            return;
        }
        if (method.equals("expired")) {
            toast(getString(R.string.phone_expired));
            return;
        }
        if (method.equals("playlist") || method.equals("xtream")) {
            new PlaylistSetup(this, accounts, method.equals("xtream")).fromPhone(form);
        } else {
            if (api != null) {
                ++catalogGeneration;
                ++visibleGeneration;
                ui.removeCallbacks(loadingRefresh);
                ui.removeCallbacks(minute);
                ui.removeCallbacks(guideRefresh);
                ui.removeCallbacks(hideWatchControls);
                if (player != null) player.stopAll();
                getIntent().putExtra("addAccount", true);
            }
            if (signIn == null)
                signIn = new SignInScreen(this, accounts, UUID.randomUUID().toString(), "");
            signIn.fromPhone(form);
        }
    }

    void addPlaylist(boolean xtream) {
        new PlaylistSetup(this, accounts, xtream).show();
    }

    void profiles() {
        TvDialog dialog = new TvDialog(this, getString(R.string.profiles));
        LinearLayout rows = vertical();
        View initial = null;
        String active = api == null ? "" : store.activeId();
        for (String id : store.ids()) {
            boolean current = id.equals(active);
            String label = store.label(id);
            Button item =
                    dialog.action(
                            current ? getString(R.string.current_profile, label) : label,
                            () -> {
                                if (current) return;
                                int generation = ++accountGeneration;
                                accounts.execute(() -> {
                                    boolean ok = store.readById(id) != null;
                                    ui.post(() -> {
                                        if (destroyed || accountGeneration != generation) return;
                                        if (!ok) {
                                            confirmRemoveUnreadableProfile(id, label);
                                            return;
                                        }
                                        if (!store.activate(id)) {
                                            toast(getString(R.string.profile_removed));
                                            return;
                                        }
                                        ++catalogGeneration;
                                        getIntent().removeExtra("addAccount");
                                        recreate();
                                    });
                                });
                            });
            item.setMinimumHeight(dp(44));
            rows.addView(item);
            if (current || initial == null) initial = item;
        }
        if (initial != null) dialog.scroll(rows, Math.min(185, rows.getChildCount() * 44 + 16));
        if (api != null) {
            dialog.add(text(getString(R.string.add_profile), 16, DIM), 16);
            dialog.add(button(R.string.phone_setup, this::openPhoneSetup), 8);
            dialog.add(
                    dialog.action(
                            R.string.source_jellyfin,
                            () -> {
                                getIntent().putExtra("addAccount", true);
                                recreate();
                            }),
                    8);
            dialog.add(button(R.string.source_xtream, () -> addPlaylist(true)), 8);
            dialog.add(button(R.string.source_playlist, () -> addPlaylist(false)), 8);
        }
        dialog.show(initial);
    }

    private void confirmRemoveUnreadableProfile(String id, String label) {
        TvDialog dialog = new TvDialog(this, getString(R.string.profile_unreadable_title));
        dialog.add(text(getString(R.string.profile_unreadable_detail, label), 17, DIM), 8);
        LinearLayout actions = new LinearLayout(this);
        Button cancel = button(R.string.cancel, dialog::dismiss);
        addButton(actions, cancel);
        Button remove =
                dialog.action(
                        R.string.remove_profile,
                        () -> {
                            ++accountGeneration;
                            store.removeId(id);
                            LineupCache.remove(this, id);
                            if (api == null && signIn != null)
                                signIn.sources(getString(R.string.profile_removed), false, false);
                            else toast(getString(R.string.profile_removed));
                        });
        remove.setBackground(dangerBackground());
        addButton(actions, remove);
        dialog.add(actions, 16);
        dialog.show(cancel);
    }

    void showPrivacyPolicy() {
        TvDialog dialog = new TvDialog(this, getString(R.string.privacy_policy));
        TextView policy =
                text(
                        TextUtils.join(
                                "\n\n",
                                getResources().getStringArray(R.array.privacy_policy_sections)),
                        17,
                        TEXT);
        ScrollView scroll = dialog.scroll(policy, 280);
        scroll.setFocusable(true);
        dialog.add(button(R.string.close, dialog::dismiss), 8);
        dialog.show(scroll);
    }

    private void showLicenses() {
        TvDialog dialog = new TvDialog(this, getString(R.string.open_source_licenses));
        TextView body = text(getString(R.string.guide_loading), 15, TEXT);
        ScrollView scroll = dialog.scroll(body, 280);
        scroll.setFocusable(true);
        Button close = button(R.string.close, dialog::dismiss);
        dialog.add(close, 8);
        dialog.show(scroll);
        accounts.execute(() -> {
            StringBuilder notices = new StringBuilder();
            for (String dir : new String[] {"licenses", "phone-licenses"}) {
                try {
                    String[] files = getAssets().list(dir);
                    if (files == null) continue;
                    Arrays.sort(files);
                    for (String name : files) {
                        if (notices.length() > 0)
                            notices.append("\n\n────────────────────────\n\n");
                        notices.append(name).append("\n\n");
                        try (InputStream in = getAssets().open(dir + "/" + name)) {
                            ByteArrayOutputStream out = new ByteArrayOutputStream();
                            byte[] buf = new byte[4096];
                            for (int n; (n = in.read(buf)) != -1; ) out.write(buf, 0, n);
                            notices.append(
                                    new String(out.toByteArray(), StandardCharsets.UTF_8).trim());
                        }
                    }
                } catch (IOException ignored) {
                    /* Missing optional notice folder. */
                }
            }
            String text = notices.toString();
            ui.post(() -> {
                if (!destroyed && dialog.isShowing()) body.setText(text);
            });
        });
    }

    private void serverDialog() {
        if (api == null) return;
        TvDialog dialog = new TvDialog(this, getString(R.string.server));
        TextView address = text(profile.label(), 17, DIM);
        address.setSingleLine();
        address.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        dialog.add(address, 8);
        dialog.add(text(getString(R.string.version_label, BuildConfig.VERSION_NAME), 14, DIM), 2);
        Button refresh =
                dialog.action(
                        R.string.refresh_channels,
                        () ->
                                requestLocalNetwork(granted -> {
                                    if (!granted) {
                                        toast(getString(R.string.local_network_access));
                                        return;
                                    }
                                    if (api instanceof PlaylistSource playlist)
                                        playlist.invalidateGuide();
                                    loadCatalog();
                                }));
        Button switchProfile = dialog.action(R.string.switch_profile, this::profiles);
        dialog.add(switchProfile, 14);
        dialog.add(refresh, 8);
        dialog.add(dialog.action(R.string.back_up_profiles, () -> phone.show(store)), 8);
        Button filter = button(qualityFilterLabel(), null);
        filter.setOnClickListener(view -> {
            if (qualityFilter) confirmDisableQualityFilter(filter);
            else setQualityFilter(true, filter);
        });
        dialog.add(filter, 8);
        dialog.add(button(R.string.privacy_policy, this::showPrivacyPolicy), 8);
        dialog.add(button(R.string.open_source_licenses, this::showLicenses), 8);
        dialog.add(button(R.string.close, dialog::dismiss), 8);
        Button signOut =
                dialog.action(
                        profile.direct() ? R.string.remove_profile : R.string.sign_out,
                        this::confirmSignOut);
        signOut.setBackground(dangerBackground());
        dialog.add(signOut, 14);
        dialog.show(switchProfile);
    }

    private int qualityFilterLabel() {
        return qualityFilter ? R.string.quality_filter_on : R.string.quality_filter_off;
    }

    private void confirmDisableQualityFilter(Button filter) {
        TvDialog dialog = new TvDialog(this, getString(R.string.disable_quality_filter_title));
        dialog.add(text(getString(R.string.disable_quality_filter_detail), 17, DIM), 8);
        LinearLayout actions = new LinearLayout(this);
        Button keep = button(R.string.keep_filter_on, dialog::dismiss);
        addButton(actions, keep);
        Button turnOff =
                dialog.action(R.string.turn_filter_off, () -> setQualityFilter(false, filter));
        turnOff.setBackground(dangerBackground());
        addButton(actions, turnOff);
        dialog.add(actions, 16);
        dialog.show(keep);
    }

    private void setQualityFilter(boolean enabled, Button filter) {
        qualityFilter = enabled;
        filter.setText(qualityFilterLabel());
        getPreferences(MODE_PRIVATE).edit().putBoolean("qualityFilter", enabled).apply();
        reconcilePlayback();
        rebuildFavorites();
        renderFilter(false);
    }

    private void confirmSignOut() {
        TvDialog dialog =
                new TvDialog(
                        this,
                        profile.direct()
                                ? getString(R.string.remove_profile_title)
                                : getString(R.string.sign_out_title, profile.name()));
        dialog.add(
                text(
                        profile.direct()
                                ? getString(R.string.remove_profile_detail, profile.name())
                                : getString(R.string.sign_out_description),
                        17,
                        DIM),
                8);
        LinearLayout actions = new LinearLayout(this);
        Button cancel =
                button(
                        profile.direct() ? R.string.cancel : R.string.stay_signed_in,
                        dialog::dismiss);
        addButton(actions, cancel);
        Button signOut =
                dialog.action(
                        profile.direct() ? R.string.remove_profile : R.string.sign_out,
                        () -> signOut(true));
        signOut.setBackground(dangerBackground());
        addButton(actions, signOut);
        dialog.add(actions, 16);
        dialog.show(cancel);
    }

    private void signOut(boolean revoke) {
        int generation = ++accountGeneration;
        ++catalogGeneration;
        ++visibleGeneration;
        ui.removeCallbacks(loadingRefresh);
        ui.removeCallbacks(minute);
        ui.removeCallbacks(guideRefresh);
        ui.removeCallbacks(hideWatchControls);
        TvSource server = api;
        signingOut = revoke && server instanceof Jellyfin;
        player.destroy(
                revoke && server instanceof Jellyfin jellyfin
                        ? () -> {
                            String message;
                            try {
                                jellyfin.logout();
                                message = getString(R.string.signed_out);
                            } catch (IOException failure) {
                                message =
                                        getString(
                                                failure instanceof Jellyfin.HttpFailure http
                                                                && http.status == 401
                                                        ? R.string.signed_out
                                                        : R.string.signed_out_locally);
                            }
                            String result = message;
                            ui.post(
                                    () -> {
                                        if (destroyed
                                                || api != null
                                                || accountGeneration != generation) return;
                                        signingOut = false;
                                        showLogin(result);
                                    });
                        }
                        : null);
        releaseMediaSession();
        player = null;
        api = null;
        selected = null;
        playingPrimaryId = "";
        playingSecondaryId = "";
        resumeMain = null;
        resumeInset = null;
        resumeMainFallback = false;
        resumeInsetFallback = false;
        fullLineup = filteredLineup = List.of();
        favorites = Set.of();
        favoriteOverrides.clear();
        pendingFavorites.clear();
        pendingJump = null;
        focusedPosition = 0;
        resetSelection = false;
        category = "";
        categories = Map.of();
        indexedLineup = null;
        beforeFavorites = null;
        query = "";
        favoritesOnly = false;
        fullscreen = false;
        catalogBusy = false;
        guideBusy = false;
        ++guideGeneration;
        noGuideUntil = guideCheckedUntil = guideBackoffUntil = 0;
        epg.clear();
        lineupCache.close(true);
        lineupCache = null;
        store.clear(this, profile);
        int pending = profile.direct() ? R.string.profile_removed : R.string.signing_out;
        showLogin(getString(revoke ? pending : R.string.sign_in_expired));
    }

    private void toast(String message) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }

    @Override
    protected void onStart() {
        super.onStart();
        foreground = true;
        if (api != null && signIn == null && player != null) {
            if (resumeMain != null)
                player.tune(api, resumeMain, false, resumeMainPaused, resumeMainFallback);
            if (resumeInset != null && resumeMain != null)
                player.tune(api, resumeInset, true, resumeInsetPaused, resumeInsetFallback);
            if (fullscreen && player.primary() == null && resumeMain == null) setFullscreen(false);
            resumeMain = null;
            resumeInset = null;
            resumeMainFallback = false;
            resumeInsetFallback = false;
            scheduleGuide();
        }
        if (api != null && signIn == null) ui.postDelayed(minute, 30_000);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (signIn == null && loadProblem != null && !needsLocalNetworkPermission()) loadCatalog();
    }

    @Override
    protected void onStop() {
        phone.onStop();
        foreground = false;
        ui.removeCallbacks(loadingRefresh);
        ui.removeCallbacks(minute);
        ui.removeCallbacks(guideRefresh);
        ui.removeCallbacks(hideWatchControls);
        if (player != null) {
            resumeMain = player.primary();
            resumeInset = player.secondary();
            resumeMainPaused = player.primaryStatus() == Playback.Status.PAUSED;
            resumeInsetPaused = player.secondaryStatus() == Playback.Status.PAUSED;
            resumeMainFallback = player.primaryFallback();
            resumeInsetFallback = player.secondaryFallback();
            player.stopAll();
        }
        super.onStop();
    }

    @Override
    public void dump(String prefix, FileDescriptor fd, PrintWriter writer, String[] args) {
        super.dump(prefix, fd, writer, args);
        if (player != null) player.dump(writer);
    }

    @Override
    protected void onDestroy() {
        destroyed = true;
        ++accountGeneration;
        dismissDialogs();
        phone.close();
        if (lineupCache != null) lineupCache.close(false);
        ui.removeCallbacks(loadingRefresh);
        ++catalogGeneration;
        ++visibleGeneration;
        ui.removeCallbacks(hideWatchControls);
        releaseMediaSession();
        if (signIn != null) signIn.cancel();
        if (player != null) player.destroy(null);
        accounts.shutdownNow();
        catalog.shutdownNow();
        search.shutdownNow();
        guide.shutdownNow();
        super.onDestroy();
    }

    private boolean handleWatchKey(KeyEvent event) {
        if (signIn != null) return false;
        if (handleMediaKey(event)) return true;
        int key = event.getKeyCode();
        if (revealKey != KeyEvent.KEYCODE_UNKNOWN && key == revealKey) {
            if (event.getAction() == KeyEvent.ACTION_UP) revealKey = KeyEvent.KEYCODE_UNKNOWN;
            return true;
        }
        if (fullscreen && event.getAction() == KeyEvent.ACTION_DOWN) {
            if (event.getRepeatCount() == 0
                    && (key == KeyEvent.KEYCODE_CHANNEL_UP
                            || key == KeyEvent.KEYCODE_CHANNEL_DOWN)) {
                zapChannel(key == KeyEvent.KEYCODE_CHANNEL_DOWN ? 1 : -1);
                return true;
            }
            boolean navigation =
                    key == KeyEvent.KEYCODE_MENU
                            || key == KeyEvent.KEYCODE_DPAD_CENTER
                            || key == KeyEvent.KEYCODE_ENTER
                            || key == KeyEvent.KEYCODE_DPAD_UP
                            || key == KeyEvent.KEYCODE_DPAD_DOWN
                            || key == KeyEvent.KEYCODE_DPAD_LEFT
                            || key == KeyEvent.KEYCODE_DPAD_RIGHT;
            if (navigation && watchOverlay.getVisibility() != View.VISIBLE) {
                revealKey = key;
                showWatchControls();
                return true;
            }
            scheduleWatchControls();
        }
        return false;
    }

    private void zapChannel(int delta) {
        if (api == null || player == null || adapter == null || adapter.channels.size() < 2) return;
        List<Channels.Channel> channels = adapter.channels;
        Channels.Channel current = player.primary();
        int idx = current == null ? focusedPosition : Channels.indexOf(channels, current.id());
        if (idx < 0) idx = focusedPosition;
        int next = Math.floorMod(idx + delta, channels.size());
        focusedPosition = next;
        selected = channels.get(next);
        updateSelection();
        tune(selected, false);
        if (fullscreen) showWatchControls();
    }

    @Override
    public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        if (focused) scheduleWatchControls();
        else {
            revealKey = KeyEvent.KEYCODE_UNKNOWN;
            ui.removeCallbacks(hideWatchControls);
        }
    }

    @Override
    public boolean onKeyDown(int key, KeyEvent event) {
        return handleRemoteKey(event) || super.onKeyDown(key, event);
    }

    private static boolean isPageKey(int key) {
        return key == KeyEvent.KEYCODE_PAGE_DOWN || key == KeyEvent.KEYCODE_PAGE_UP;
    }

    private boolean handleMediaKey(KeyEvent event) {
        int key = event.getKeyCode();
        if (player == null
                || player.primary() == null
                || (key != KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
                        && key != KeyEvent.KEYCODE_MEDIA_PLAY
                        && key != KeyEvent.KEYCODE_MEDIA_PAUSE)) return false;
        if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
            player.setPlaying(
                    key == KeyEvent.KEYCODE_MEDIA_PLAY
                            || (key == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
                                    && player.primaryStatus() == Playback.Status.PAUSED));
        }
        return true;
    }

    private boolean handleRemoteKey(KeyEvent event) {
        if (signIn != null) return false;
        if (handleMediaKey(event)) return true;
        if (event.getAction() == KeyEvent.ACTION_DOWN && api != null && !fullscreen) {
            int key = event.getKeyCode();
            if (key == KeyEvent.KEYCODE_PAGE_DOWN
                    || key == KeyEvent.KEYCODE_CHANNEL_DOWN
                    || key == KeyEvent.KEYCODE_MEDIA_FAST_FORWARD) {
                page(50);
                return true;
            }
            if (key == KeyEvent.KEYCODE_PAGE_UP
                    || key == KeyEvent.KEYCODE_CHANNEL_UP
                    || key == KeyEvent.KEYCODE_MEDIA_REWIND) {
                page(-50);
                return true;
            }
            if (key == KeyEvent.KEYCODE_MENU) {
                if (selected != null) channelActions(selected);
                else jumpDialog();
                return true;
            }
            if (key == KeyEvent.KEYCODE_GUIDE) {
                scheduleDialog(selected);
                return true;
            }
            if (key == KeyEvent.KEYCODE_SEARCH) {
                if (queryButton.isEnabled()) searchDialog();
                return true;
            }
        }
        return false;
    }

    private void back() {
        if (signIn != null && signIn.back()) return;
        if (getIntent().getBooleanExtra("addAccount", false)) {
            getIntent().removeExtra("addAccount");
            recreate();
            return;
        }
        if (fullscreen) {
            setFullscreen(false);
            return;
        }
        if (!query.isBlank()) {
            applySearch("");
            return;
        }
        if (favoritesOnly) {
            favoritesOnly = false;
            selected = beforeFavorites;
            beforeFavorites = null;
            pendingJump = selected == null ? null : selected.id();
            renderFilter(selected == null);
            return;
        }
        if (!category.isEmpty()) {
            chooseCategory("");
            return;
        }
        if (player != null && player.primary() != null) {
            player.stopAll();
            return;
        }
        finish();
    }

    private final class ChannelAdapter extends RecyclerView.Adapter<ChannelRow> {
        private List<Channels.Channel> channels = List.of();

        void replaceChannels(List<Channels.Channel> replacement) {
            if (channels == replacement) return;
            int oldSize = channels.size();
            channels = replacement;
            // Filtering replaces the rows by position. A move-detecting diff can take
            // quadratic time when switching between a full lineup and a few matches.
            int common = Math.min(oldSize, channels.size());
            if (common > 0) notifyItemRangeChanged(0, common);
            if (oldSize > common) notifyItemRangeRemoved(common, oldSize - common);
            if (channels.size() > common) notifyItemRangeInserted(common, channels.size() - common);
        }

        @Override
        public int getItemCount() {
            return channels.size();
        }

        @Override
        public ChannelRow onCreateViewHolder(ViewGroup parent, int type) {
            LinearLayout row = vertical();
            row.setLayoutParams(new RecyclerView.LayoutParams(MATCH_PARENT, dp(56)));
            row.setPadding(dp(14), dp(7), dp(10), dp(5));
            row.setBackground(focusBackground(PANEL));
            row.setFocusable(true);
            row.setClickable(true);
            TextView title = text("", 16, TEXT);
            title.setSingleLine();
            title.setEllipsize(TextUtils.TruncateAt.END);
            TextView info = text("", 14, DIM);
            info.setSingleLine();
            info.setEllipsize(TextUtils.TruncateAt.END);
            row.addView(title);
            row.addView(info);
            ChannelRow holder = new ChannelRow(row, title, info);
            row.setOnFocusChangeListener((view, focused) -> {
                int p = holder.getBindingAdapterPosition();
                if (focused && p != RecyclerView.NO_POSITION) {
                    if (pendingJump != null && !pendingJump.equals(channels.get(p).id())) return;
                    focusedPosition = p;
                    selected = channels.get(p);
                    updateSelection();
                    scheduleGuide();
                }
            });
            row.setOnClickListener(v -> {
                int p = holder.getBindingAdapterPosition();
                if (p != RecyclerView.NO_POSITION) {
                    pendingJump = null;
                    focusedPosition = p;
                    selected = channels.get(p);
                    updateSelection();
                    if (isPlayingSelection() && !player.primaryStatus().failed())
                        setFullscreen(true);
                    else tune(selected, false);
                }
            });
            row.setOnLongClickListener(v -> {
                int p = holder.getBindingAdapterPosition();
                if (p == RecyclerView.NO_POSITION) return false;
                channelActions(channels.get(p));
                return true;
            });
            return holder;
        }

        @Override
        public void onBindViewHolder(ChannelRow holder, int position) {
            Channels.Channel channel = channels.get(position);
            String label = channel.label();
            boolean starred = favorites.contains(channel.id());
            boolean playing =
                    channel.id().equals(playingPrimaryId)
                            || channel.id().equals(playingSecondaryId);
            if (holder.playingStyle != playing) {
                holder.playingStyle = playing;
                holder.itemView.setBackground(focusBackground(playing ? ACTIVE : PANEL));
            }
            holder.title.setText(
                    starred ? getString(R.string.favorite_channel_label, label) : label);
            holder.title.setContentDescription(
                    starred ? getString(R.string.favorite_channel_description, label) : label);
            holder.guide.setText(guideLine(channel.id(), false));
        }
    }

    private static final class ChannelRow extends RecyclerView.ViewHolder {
        final TextView title, guide;
        boolean playingStyle;

        ChannelRow(View item, TextView title, TextView guide) {
            super(item);
            this.title = title;
            this.guide = guide;
        }
    }
}
