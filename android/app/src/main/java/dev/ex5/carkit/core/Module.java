package dev.ex5.carkit.core;

import android.content.Intent;

import java.util.List;

import dev.ex5.carkit.vhal.Proto;

/**
 * One function of the app (the charge limit is the first). CoreService starts each module once, hands it what the
 * car's vehicle service sends, and stops it with the service. Everything here is called on the service's one
 * worker thread.
 */
public interface Module {
    void start();
    void stop();
    void onVhalConnected();
    void onVhalDisconnected(String why);
    void onValues(List<Proto.PropValue> values);
    /** An intent sent to the service for this module (a settings change, an alarm). False when it is not its own. */
    boolean onCommand(Intent intent);
}
