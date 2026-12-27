package com.tacoma.trailcam;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;

/**
 * Launched by the system when the camera appears. Starts the recorder and closes before
 * anything is drawn. Being the launched activity is also what grants USB permission.
 */
public class MainActivity extends Activity {
    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        startForegroundService(new Intent(this, RecorderService.class));
        finish();
    }
}