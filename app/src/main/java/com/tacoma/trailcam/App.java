package com.tacoma.trailcam;

import android.app.Application;

import com.serenegiant.utils.UVCUtils;

public class App extends Application {
    @Override
    public void onCreate() {
        super.onCreate();
        UVCUtils.init(this);
        Storage.init(this);
    }
}
