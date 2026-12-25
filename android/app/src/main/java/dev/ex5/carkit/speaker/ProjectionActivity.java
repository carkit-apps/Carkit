package dev.ex5.carkit.speaker;

import android.app.Activity;
import android.content.Intent;
import android.media.projection.MediaProjectionManager;
import android.os.Bundle;

import dev.ex5.carkit.core.AppLog;
import dev.ex5.carkit.core.CoreService;

/** 0.11.0: Android's own question before an app may copy the other apps' sound, then the start. No screen of its own. */
public final class ProjectionActivity extends Activity {
    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        if (saved != null) return;      // (the question is open already)
        MediaProjectionManager m = getSystemService(MediaProjectionManager.class);
        try {
            if (m == null) throw new IllegalStateException("no media projection");
            startActivityForResult(m.createScreenCaptureIntent(), 1);
        } catch (RuntimeException e) {
            AppLog.write("speaker", "Android's question about the car's sound could not be shown: " + e);
            finish();
        }
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        if (result == RESULT_OK && data != null) {
            CoreService.start(this, new Intent(SpeakerModule.ACTION_TALK).putExtra(SpeakerModule.EXTRA_ON, true)
                    .putExtra(SpeakerModule.EXTRA_WHO, "the button").putExtra(SpeakerModule.EXTRA_PROJECTION, data));
        } else AppLog.write("speaker", "Android's question about the car's sound was answered with no");
        finish();
    }
}
