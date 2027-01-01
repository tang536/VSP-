package com.vsp.app;

import android.app.PendingIntent;
import android.content.Intent;
import android.os.Build;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

/** 控制中心快捷磁贴：解析剪贴板链接。 */
public class VspQuickTileService extends TileService {
    @Override
    public void onStartListening() {
        super.onStartListening();
        try {
            Tile tile = getQsTile();
            if (tile != null) {
                tile.setLabel(getString(R.string.tile_parse_clipboard));
                tile.setState(Tile.STATE_INACTIVE);
                tile.updateTile();
            }
        } catch (Throwable ignored) { }
    }

    @Override
    @SuppressWarnings("deprecation")
    @android.annotation.SuppressLint("StartActivityAndCollapseDeprecated")
    public void onClick() {
        super.onClick();
        try {
            Intent intent = new Intent(this, MainActivity.class)
                    .setAction("com.vsp.app.action.SHORTCUT_CLIPBOARD")
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            if (Build.VERSION.SDK_INT >= 34) {
                PendingIntent pi = PendingIntent.getActivity(this, 0, intent,
                        PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
                startActivityAndCollapse(pi);
            } else {
                startActivityAndCollapse(intent);
            }
        } catch (Throwable ignored) { }
    }
}
