package com.parmesh.livetv;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.os.Bundle;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.nio.charset.StandardCharsets;

public final class SeedSession extends Instrumentation {
    @Override
    public void onCreate(Bundle args) {
        super.onCreate(args);
        start();
    }

    @Override
    public void onStart() {
        Context context = getTargetContext();
        File file = new File(context.getFilesDir(), "qa-session.json");
        Bundle outcome = new Bundle();
        int result = Activity.RESULT_OK;
        try (FileInputStream stream = new FileInputStream(file)) {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            byte[] buffer = new byte[1024];
            int size;
            while ((size = stream.read(buffer)) != -1) bytes.write(buffer, 0, size);
            JSONObject data =
                    new JSONObject(new String(bytes.toByteArray(), StandardCharsets.UTF_8));
            SessionStore store = new SessionStore(context);
            store.save(
                    new Jellyfin.Session(
                            data.getString("base"),
                            data.getString("token"),
                            data.getString("userId"),
                            store.device()));
        } catch (Exception error) {
            result = Activity.RESULT_CANCELED;
            outcome.putString("error", error.getClass().getSimpleName());
        } finally {
            file.delete();
        }
        finish(result, outcome);
    }
}
