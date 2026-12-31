package com.sntoolbar;

import androidx.annotation.NonNull;

import com.facebook.react.ReactPackage;
import com.facebook.react.bridge.NativeModule;
import com.facebook.react.bridge.ReactApplicationContext;
import com.facebook.react.uimanager.ViewManager;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Listed in PluginConfig.json's reactPackages by buildPlugin.sh (it scans MainApplication). */
public class ToolbarPackage implements ReactPackage {
    @NonNull
    @Override
    public List<NativeModule> createNativeModules(@NonNull ReactApplicationContext context) {
        List<NativeModule> list = new ArrayList<>();
        list.add(new ToolbarLog(context)); // first: it tells what's wrong with the rest
        try {
            ToolbarModule m = new ToolbarModule(context);
            // React Native does this later, and then everything stops if a class is missing on this Android.
            m.getClass().getDeclaredMethods();
            list.add(m);
        } catch (Throwable e) {
            ToolbarLog.failed("the toolbar's Android side can't be loaded", e);
        }
        return list;
    }

    @NonNull
    @Override
    public List<ViewManager> createViewManagers(@NonNull ReactApplicationContext context) {
        return Collections.<ViewManager>singletonList(new QuickPadManager());
    }
}
