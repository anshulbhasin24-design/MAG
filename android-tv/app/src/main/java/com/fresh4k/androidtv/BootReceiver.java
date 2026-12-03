package com.fresh4k.androidtv;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * Starts the MAG portal (PortalService) when the TV boots, before anyone opens the app,
 * and again after the app is updated (an install stops it).
 */
public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context ctx, Intent intent) {
        PortalService.start(ctx);
    }
}
