package dev.ex5.carkit.charge;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

import dev.ex5.carkit.core.CoreService;

/**
 * DzB Patch's "Charging" tile asks for the charging state (dev.ex5.carkit.CHARGE_STATE_REQUEST) when it starts and
 * after a tap; the service answers with the CHARGE_STATE broadcast to DzB's package (ChargeButton.tellDzb). Open to any
 * sender: the answer only goes to DzB and says only what the tile shows.
 */
public final class StateRequestReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) {
        CoreService.start(context, new Intent(ChargeLimitModule.ACTION_STATE_ASKED));
    }
}
