package io.jimmy.usbpower;

import android.app.PendingIntent;
import android.content.Intent;
import android.os.Build;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

public final class PowerTile extends TileService {
    @Override public void onStartListening() {
        super.onStartListening();
        update(RootClient.visibleMode());
    }

    @Override public void onClick() {
        super.onClick();
        if (isLocked()) unlockAndRun(this::openApp);
        else openApp();
    }

    private void openApp() {
        Intent intent = new Intent(this, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        if (Build.VERSION.SDK_INT >= 34) {
            startActivityAndCollapse(PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_IMMUTABLE));
        } else {
            startActivityAndCollapse(intent);
        }
    }

    private void update(RootClient.Mode mode) {
        Tile tile = getQsTile();
        if (tile == null) return;
        String label = getString(R.string.tile_name);
        if (Build.VERSION.SDK_INT >= 29) {
            tile.setLabel(label);
            tile.setSubtitle(mode.label);
        } else {
            tile.setLabel(label + " · " + mode.label);
        }
        tile.setState(mode.selectable() && mode != RootClient.Mode.NORMAL
                ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE);
        tile.updateTile();
    }
}
