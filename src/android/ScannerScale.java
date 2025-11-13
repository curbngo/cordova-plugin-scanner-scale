package scannerscale.cordova;

import org.apache.cordova.CallbackContext;
import org.apache.cordova.CordovaPlugin;
import org.apache.cordova.PluginResult;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import android.util.Log;

import scannerscale.cordova.Star;
import scannerscale.cordova.Zebra;
import scannerscale.cordova.ScannerScaleInterface;

public class ScannerScale extends CordovaPlugin {

    private static final String LOG_TAG = "ScannerScale";
    private ScannerScaleInterface scannerScale = null;
    private CallbackContext callback = null;
    
    @Override
    public boolean execute(String action, JSONArray args, CallbackContext callbackContext) throws JSONException {
        Log.e(LOG_TAG, "execute called " + action);
        if (action.equals("init")) {
            init(args.getString(0), callbackContext);
            return true;
        }
        if (scannerScale == null) {
            if ("isConnected".equals(action)){
                callbackContext.success(0);
                return true;
            }
            return false;
        }
        if ("startDiscovery".equals(action)) {
            scannerScale.startDiscovery(callbackContext);
            return true;
        } else if ("stopDiscovery".equals(action)) {
            scannerScale.stopDiscovery(callbackContext);
            return true;
        } else if ("connect".equals(action)) {
            String id = args.getString(0);
            scannerScale.connect(id, callbackContext);
            return true;
        } else if ("disconnect".equals(action)) {
            scannerScale.disconnect(callbackContext);
            return true;
        } else if ("isConnected".equals(action)) {
            callbackContext.success(scannerScale.isConnected() ? 1 : 0);
            return true;
        } else if ("listen".equals(action)) {
            scannerScale.listen(callbackContext);
            return true;
        } else if ("stopListening".equals(action)) {
            scannerScale.stopListening(callbackContext);
            return true;
        }
        return false;
    }

    private void init(String scaleType, CallbackContext callbackContext) {
        Log.d(LOG_TAG, "init called with scaleType: " + scaleType);
        // Clean up existing instance if it exists
        cleanup();
        
        if ("Star".equals(scaleType)) {
            scannerScale = new Star(this);
        } else if ("Zebra".equals(scaleType)) {
            scannerScale = new Zebra(this);
        } else {
            callbackContext.error("Unsupported scanner type: " + scaleType);
            return;
        }

        // Initialize the scannerScale
        scannerScale.initialize(callbackContext);
        this.callback = callbackContext;

        // Send a success result to resolve the JavaScript promise
        PluginResult successResult = new PluginResult(PluginResult.Status.OK, "Initialization successful");
        successResult.setKeepCallback(true); // Keep the callback active
        callbackContext.sendPluginResult(successResult);
    }
    
    protected void clearCallback() {
        Log.d(LOG_TAG, "clearCallback called");
        if (this.callback != null) {
            try {
                PluginResult result = new PluginResult(PluginResult.Status.NO_RESULT);
                result.setKeepCallback(false);
                this.callback.sendPluginResult(result);
            } catch (Exception e) {
                Log.e(LOG_TAG, "Error clearing callback", e);
            } finally {
                this.callback = null;
            }
        }
    }

    protected void broadcastEvent(JSONObject result) {
        Log.d(LOG_TAG, "broadcastEvent called");
        if (this.callback != null) {
            try {
                PluginResult pluginResult = new PluginResult(PluginResult.Status.OK, result);
                pluginResult.setKeepCallback(true);
                this.callback.sendPluginResult(pluginResult);
                Log.d(LOG_TAG, "broadcastEvent sent");
            } catch (Exception e) {
                Log.e(LOG_TAG, "Error broadcasting event", e);
                clearCallback(); // Clear callback on error to prevent further issues
            }
        }
    }

    @Override
    public void onDestroy() {
        Log.d(LOG_TAG, "onDestroy called");
        cleanup();
        super.onDestroy();
    }

    @Override
    public void onReset() {
        Log.d(LOG_TAG, "onReset called");
        cleanup();
        super.onReset();
    }

    @Override
    public void onPause(boolean multitasking) {
        Log.d(LOG_TAG, "onPause called - pausing operations without disconnecting");
        if (scannerScale != null) {
            try {
                scannerScale.onPause();
            } catch (Exception e) {
                Log.e(LOG_TAG, "Error during pause", e);
            }
        }
        super.onPause(multitasking);
    }

    @Override
    public void onResume(boolean multitasking) {
        Log.d(LOG_TAG, "onResume called - resuming operations");
        super.onResume(multitasking);
        if (scannerScale != null) {
            try {
                // Call onResume on Zebra to resubscribe to events
                // Star doesn't need resume as it disconnects on pause
                if (scannerScale instanceof Zebra) {
                    ((Zebra) scannerScale).onResume();
                }
            } catch (Exception e) {
                Log.e(LOG_TAG, "Error during resume", e);
            }
        }
    }

    private void cleanup() {
        Log.d(LOG_TAG, "Cleaning up resources");
        if (scannerScale != null) {
            try {
                if (scannerScale.isConnected()) {
                    scannerScale.disconnect(new CallbackContext("", null));
                }
                scannerScale.cleanup();
            } catch (Exception e) {
                Log.e(LOG_TAG, "Error during cleanup", e);
            } finally {
                scannerScale = null;
            }
        }
        clearCallback();
    }
}
