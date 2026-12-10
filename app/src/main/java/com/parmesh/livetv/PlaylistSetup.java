package com.parmesh.livetv;

import static android.view.ViewGroup.LayoutParams.WRAP_CONTENT;

import android.content.res.ColorStateList;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import okhttp3.HttpUrl;

import org.json.JSONObject;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.function.Consumer;

final class PlaylistSetup {
    private final MainActivity activity;
    private final ExecutorService worker;
    private Map<String, String> gistFiles = Map.of();
    private String gistPage = "";
    private String selectedPlaylist;
    private String name = "";
    private String location = "";
    private String guide = "";
    private final boolean xtream;
    private String username = "";
    private String password = "";

    PlaylistSetup(MainActivity activity, ExecutorService worker, boolean xtream) {
        this.activity = activity;
        this.worker = worker;
        this.xtream = xtream;
    }

    void fromPhone(JSONObject form) {
        name = form.optString("name");
        location = form.optString("address");
        guide = form.optString("guide");
        username = form.optString("user");
        password = form.optString("password");
        show(true);
    }

    void show() {
        show(false, "");
    }

    private void show(boolean submitted) {
        show(submitted, "");
    }

    private void show(boolean submitted, String initialError) {
        TvDialog dialog =
                new TvDialog(
                        activity,
                        activity.getString(xtream ? R.string.add_xtream : R.string.add_playlist));
        EditText title = field(dialog, R.string.profile_name, name, false);
        EditText address =
                field(
                        dialog,
                        xtream ? R.string.xtream_server : R.string.playlist_url,
                        location,
                        true);
        EditText detail =
                field(
                        dialog,
                        xtream ? R.string.username : R.string.playlist_guide_url,
                        xtream ? username : guide,
                        !xtream);
        EditText secret = xtream ? field(dialog, R.string.password, password, false) : null;
        chainNext(title, address);
        chainNext(address, detail);
        if (secret != null) {
            secret.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
            chainNext(detail, secret);
        }
        TextView feedback = activity.text(initialError, 15, MainActivity.ACCENT);
        feedback.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        feedback.setVisibility(initialError.isBlank() ? View.GONE : View.VISIBLE);
        dialog.add(feedback, 8);
        Consumer<String> showError =
                message -> {
                    feedback.setText(message);
                    feedback.setVisibility(View.VISIBLE);
                };
        Button next =
                activity.button(
                        R.string.profile_continue,
                        () -> {
                            feedback.setVisibility(View.GONE);
                            name = title.getText().toString().trim();
                            if (name.isEmpty()) {
                                showError.accept(
                                        activity.getString(R.string.profile_name_required));
                                title.requestFocus();
                                return;
                            }
                            location = address.getText().toString().trim();
                            String parsedLocation =
                                    xtream && !location.isEmpty() && !location.contains("://")
                                            ? "http://" + location
                                            : location;
                            HttpUrl base = HttpUrl.parse(parsedLocation);
                            if (base == null) {
                                showError.accept(
                                        activity.getString(R.string.playlist_url_required));
                                address.requestFocus();
                                return;
                            }
                            if (xtream) {
                                if (base.query() != null
                                        || base.fragment() != null
                                        || !base.username().isEmpty()
                                        || !base.password().isEmpty()) {
                                    showError.accept(
                                            activity.getString(R.string.xtream_server_required));
                                    address.requestFocus();
                                    return;
                                }
                                location = parsedLocation;
                                username = detail.getText().toString().trim();
                                password = secret.getText().toString();
                                if (username.isEmpty()) {
                                    showError.accept(activity.getString(R.string.enter_username));
                                    detail.requestFocus();
                                    return;
                                }
                                if (password.isEmpty()) {
                                    showError.accept(activity.getString(R.string.enter_password));
                                    secret.requestFocus();
                                    return;
                                }
                            } else {
                                guide = detail.getText().toString().trim();
                                if (!guide.isEmpty() && HttpUrl.parse(guide) == null) {
                                    showError.accept(
                                            activity.getString(R.string.playlist_url_required));
                                    detail.requestFocus();
                                    return;
                                }
                            }
                            dialog.dismiss();
                            activity.requestLocalNetwork(ok -> {
                                if (!ok)
                                    show(false, activity.getString(R.string.local_network_access));
                                else if (xtream)
                                    checkPlaylist(
                                            Jellyfin.Session.xtream(
                                                    name, base, username, password));
                                else choose(location, false);
                            });
                        });
        next.setBackground(activity.focusBackground(MainActivity.PRIMARY));
        MainActivity.submitOnDone(xtream ? secret : detail, next);
        if (secret != null) {
            LinearLayout actions = new LinearLayout(activity);
            Button reveal = MainActivity.passwordToggle(activity, secret);
            LinearLayout.LayoutParams primarySize =
                    new LinearLayout.LayoutParams(0, activity.dp(44), 1);
            primarySize.rightMargin = activity.dp(8);
            actions.addView(next, primarySize);
            actions.addView(reveal, new LinearLayout.LayoutParams(WRAP_CONTENT, activity.dp(44)));
            dialog.add(actions, 10);
        } else {
            dialog.add(next, 10);
        }
        dialog.show(title);
        if (submitted) next.performClick();
    }

    private static void chainNext(EditText current, EditText next) {
        current.setImeOptions(EditorInfo.IME_ACTION_NEXT | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        current.setNextFocusForwardId(next.getId());
        current.setNextFocusDownId(next.getId());
    }

    private EditText field(TvDialog dialog, int label, String initial, boolean url) {
        EditText field =
                activity.edit(
                        activity.getString(label),
                        InputType.TYPE_CLASS_TEXT | (url ? InputType.TYPE_TEXT_VARIATION_URI : 0));
        field.setId(View.generateViewId());
        field.setText(initial);
        TextView caption = activity.text(activity.getString(label), 14, MainActivity.DIM);
        caption.setLabelFor(field.getId());
        caption.setOnClickListener(view -> field.requestFocusFromTouch());
        caption.setFocusable(false);
        dialog.add(caption, 6);
        dialog.add(field, 2);
        field.getLayoutParams().height = activity.dp(42);
        return field;
    }

    private void choose(String address, boolean guideStep) {
        HttpUrl url = HttpUrl.get(address);
        if (!url.host().equals("gist.github.com") || url.pathSegments().contains("raw")) {
            selected(address, guideStep);
            return;
        }
        if (address.equals(gistPage)) {
            pickFile(guideStep);
            return;
        }
        load(
                R.string.reading_gist,
                R.string.gist_read_failed,
                cancel -> gistFiles(url, cancel),
                files -> {
                    gistPage = address;
                    gistFiles = files;
                    pickFile(guideStep);
                });
    }

    static HttpUrl gistApiUrl(HttpUrl url) throws IOException {
        List<String> parts = new ArrayList<>(url.pathSegments());
        parts.removeIf(String::isEmpty);
        if (parts.isEmpty() || parts.size() > 3) throw new IOException();
        String id = parts.get(parts.size() == 1 ? 0 : 1);
        String revision = parts.size() == 3 ? parts.get(2) : "";
        if (!id.matches("[a-fA-F0-9]+") || !revision.isEmpty() && !revision.matches("[a-fA-F0-9]+"))
            throw new IOException();
        return HttpUrl.get(
                "https://api.github.com/gists/" + id + (revision.isEmpty() ? "" : "/" + revision));
    }

    private static Map<String, String> gistFiles(HttpUrl url, PlaylistSource.Cancel cancel)
            throws Exception {
        HttpUrl apiUrl = gistApiUrl(url);
        boolean pinned = apiUrl.pathSegments().size() > 2;
        JSONObject gist = new JSONObject(PlaylistSource.text(apiUrl, 8_000_000, cancel));
        if (gist.optBoolean("truncated")) throw new IOException();
        JSONObject files = gist.getJSONObject("files");
        Map<String, String> result = new TreeMap<>();
        Iterator<String> filenames = files.keys();
        while (filenames.hasNext()) {
            String filename = filenames.next();
            HttpUrl raw = HttpUrl.get(files.getJSONObject(filename).getString("raw_url"));
            if (!raw.host().equals("gist.githubusercontent.com") || !raw.isHttps())
                throw new IOException();
            // GitHub returns a revision-pinned raw URL. Follow edits for an unpinned page.
            if (!pinned && raw.pathSize() == 5 && raw.pathSegments().get(2).equals("raw"))
                raw = raw.newBuilder().removePathSegment(3).build();
            result.put(filename, raw.toString());
        }
        if (result.isEmpty()) throw new IOException();
        return result;
    }

    private void pickFile(boolean guideStep) {
        TvDialog picker =
                new TvDialog(
                        activity,
                        guideStep
                                ? activity.getString(R.string.choose_guide_file)
                                : activity.getString(R.string.choose_playlist_file));
        LinearLayout rows = activity.vertical();
        picker.scroll(rows, 190);
        for (Map.Entry<String, String> file : gistFiles.entrySet()) {
            String raw = file.getValue();
            if (guideStep && guide.isEmpty() && raw.equals(selectedPlaylist)) continue;
            Button item =
                    picker.action(
                            file.getKey(),
                            () -> {
                                if (!guideStep && guide.isEmpty()) {
                                    selectedPlaylist = raw;
                                    if (gistFiles.size() == 1) selected("", true);
                                    else pickFile(true);
                                } else selected(raw, guideStep);
                            });
            item.setMinimumHeight(activity.dp(44));
            rows.addView(item);
        }
        Button skip =
                guideStep ? picker.action(R.string.skip_guide, () -> selected("", true)) : null;
        if (skip != null) picker.add(skip, 8);
        picker.onCancel(() -> {
            if (guideStep && guide.isEmpty()) pickFile(false);
            else show();
        });
        picker.show(rows.getChildCount() > 0 ? rows.getChildAt(0) : skip);
    }

    private void selected(String url, boolean guideStep) {
        if (!guideStep) {
            selectedPlaylist = url;
            if (!guide.isEmpty()) {
                choose(guide, true);
                return;
            }
        }
        checkPlaylist(
                new Jellyfin.Session(
                        "",
                        "",
                        UUID.randomUUID().toString(),
                        "",
                        name,
                        selectedPlaylist,
                        guideStep ? url : "",
                        false));
    }

    private void checkPlaylist(Jellyfin.Session session) {
        load(
                R.string.checking_playlist,
                xtream ? R.string.xtream_read_failed : R.string.playlist_read_failed,
                cancel -> PlaylistSource.download(session, cancel),
                channels -> {
                    activity.checkedPlaylist().set(session, channels);
                    activity.signedIn(session);
                });
    }

    @FunctionalInterface
    private interface SetupTask<T> {
        T run(PlaylistSource.Cancel cancel) throws Exception;
    }

    private <T> void load(int title, int error, SetupTask<T> request, Consumer<T> success) {
        TvDialog dialog = new TvDialog(activity, activity.getString(title));
        LinearLayout status = new LinearLayout(activity);
        status.setGravity(Gravity.CENTER_VERTICAL);
        ProgressBar spinner = new ProgressBar(activity);
        spinner.setIndeterminateTintList(ColorStateList.valueOf(MainActivity.ACCENT));
        LinearLayout.LayoutParams spinSize =
                new LinearLayout.LayoutParams(activity.dp(22), activity.dp(22));
        spinSize.rightMargin = activity.dp(10);
        status.addView(spinner, spinSize);
        status.addView(activity.text(activity.getString(title), 16, MainActivity.DIM));
        dialog.add(status, 12);
        Button cancelButton = dialog.action(R.string.cancel, this::show);
        dialog.add(cancelButton, 12);
        dialog.onCancel(this::show);
        dialog.show(cancelButton);
        PlaylistSource.Cancel cancel = new PlaylistSource.Cancel();
        boolean[] completed = {false};
        Future<?> task =
                worker.submit(() -> {
                    Runnable finish;
                    try {
                        T value = request.run(cancel);
                        finish = () -> success.accept(value);
                    } catch (Exception failure) {
                        String message = formatError(error, failure);
                        finish = () -> show(false, message);
                    }
                    Runnable result = finish;
                    activity.runOnUiThread(() -> {
                        if (activity.isDestroyed() || !dialog.isShowing()) return;
                        completed[0] = true;
                        dialog.dismiss();
                        result.run();
                    });
                });
        dialog.onDismiss(() -> {
            if (!completed[0]) {
                cancel.cancel();
                task.cancel(true);
            }
        });
    }

    private String formatError(int fallback, Exception failure) {
        String detail = failure.getMessage();
        if (detail != null && !detail.isBlank() && fallback != R.string.gist_read_failed) {
            if (detail.startsWith("Could not download source (") && detail.endsWith(").")) {
                String reason = detail.substring(27, detail.length() - 2);
                return activity.getString(
                        xtream
                                ? R.string.xtream_read_failed_detail
                                : R.string.playlist_read_failed_detail,
                        reason);
            }
            if (detail.equals("File is too large.")
                    || detail.equals("Playlist contains no playable channels.")
                    || detail.equals("Xtream returned no live channels.")) {
                return activity.getString(
                        xtream
                                ? R.string.xtream_read_failed_detail
                                : R.string.playlist_read_failed_detail,
                        detail.substring(0, detail.length() - 1));
            }
        }
        return activity.getString(fallback);
    }
}
