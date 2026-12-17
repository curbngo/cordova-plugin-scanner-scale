package scannerscale.cordova;

import android.annotation.SuppressLint;
import android.content.res.Configuration;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.Display;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.RelativeLayout;
import android.graphics.Point;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.util.Base64;
import android.view.ViewTreeObserver;
import java.io.ByteArrayOutputStream;

import org.apache.cordova.CallbackContext;
import org.apache.cordova.CordovaPlugin;
import org.apache.cordova.PluginResult;
import org.json.JSONException;
import org.json.JSONObject;

import com.zebra.scannercontrol.FirmwareUpdateEvent;
import com.zebra.scannercontrol.BarCodeView;
import com.zebra.scannercontrol.DCSSDKDefs;
import com.zebra.scannercontrol.DCSScannerInfo;
import com.zebra.scannercontrol.SDKHandler;
import com.zebra.scannercontrol.IDcsSdkApiDelegate;
import com.zebra.barcode.sdk.sms.ConfigurationUpdateEvent;

import java.io.IOException;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.xmlpull.v1.XmlPullParser;
import org.xmlpull.v1.XmlPullParserException;
import android.util.Xml;

public class Zebra implements ScannerScaleInterface, IDcsSdkApiDelegate {

    private static final String LOG_TAG = "Zebra";

    private SDKHandler sdkHandler;
    private int currentConnectedScannerID = -1;
    private HandlerThread handlerThread;
    private Handler handler;
    private Runnable weightRunnable;
    private Double lastWeight = null;
    private String lastUnit = null;
    private volatile boolean listeningForWeight = false;
    private volatile boolean isConnecting = false;
    private static final double TOLERANCE = 0.0001;

    private ArrayList<DCSScannerInfo> mSNAPIList = new ArrayList<>();
    private ArrayList<DCSScannerInfo> mScannerInfoList = new ArrayList<>();

    private ExecutorService executorService;
    private ScannerScale scannerScale;

    public Zebra(ScannerScale scannerScale) {
        this.scannerScale = scannerScale;
        this.executorService = Executors.newSingleThreadExecutor();
        Log.d(LOG_TAG, "Zebra initialized with ScannerScale.");
    }

    public boolean isConnected() {
        return currentConnectedScannerID > -1;
    }

    public void initialize(CallbackContext callbackContext) {
        scannerScale.cordova.getActivity().runOnUiThread(() -> {
            Log.d(LOG_TAG, "initialize called.");
            if (sdkHandler == null) {
                handlerThread = new HandlerThread("handlerThread");
                handlerThread.start();
                handler = new Handler(handlerThread.getLooper());

                sdkHandler = new SDKHandler(scannerScale.cordova.getActivity().getApplicationContext(), true);
                Log.d(LOG_TAG, "SDKHandler created.");
            }
            sdkHandler.dcssdkSetDelegate(Zebra.this);
            sdkHandler.dcssdkEnableAvailableScannersDetection(true);
            sdkHandler.dcssdkSetOperationalMode(DCSSDKDefs.DCSSDK_MODE.DCSSDK_OPMODE_SNAPI);

            int notificationsMask = DCSSDKDefs.DCSSDK_EVENT.DCSSDK_EVENT_SCANNER_APPEARANCE.value |
                                    DCSSDKDefs.DCSSDK_EVENT.DCSSDK_EVENT_SCANNER_DISAPPEARANCE.value |
                                    DCSSDKDefs.DCSSDK_EVENT.DCSSDK_EVENT_SESSION_ESTABLISHMENT.value |
                                    DCSSDKDefs.DCSSDK_EVENT.DCSSDK_EVENT_SESSION_TERMINATION.value |
                                    DCSSDKDefs.DCSSDK_EVENT.DCSSDK_EVENT_BARCODE.value;

            sdkHandler.dcssdkSubsribeForEvents(notificationsMask);
            Log.d(LOG_TAG, "SDKHandler subscribed for events with mask: " + notificationsMask);
            
            // Ensure executor service is available
            if (executorService == null || executorService.isShutdown()) {
                executorService = Executors.newSingleThreadExecutor();
                Log.d(LOG_TAG, "ExecutorService initialized.");
            }
        });
    }

    public void startDiscovery(CallbackContext callbackContext) {
        Log.d(LOG_TAG, "startDiscovery called. No operation needed.");
        callbackContext.success();
    }

    public void stopDiscovery(CallbackContext callbackContext) {
        Log.d(LOG_TAG, "stopDiscovery called. No operation needed.");
        callbackContext.success();
    }

    public void connect(String index, CallbackContext callbackContext) {
        Log.d(LOG_TAG, "connect called with index: " + index);
        connect(callbackContext);
    }

    public void listen(CallbackContext callbackContext) {
        if(!isConnected()){
            callbackContext.error("Not connected to any scale");
            return;  // Add return statement to prevent further execution
        }

        scannerScale.cordova.getActivity().runOnUiThread(() -> {
            stopWeightPolling();

            if(!listeningForWeight){
                listeningForWeight = true;
                String inXml = "<inArgs><scannerID>" + currentConnectedScannerID + "</scannerID></inArgs>";
                weightRunnable = new Runnable() {
                    @Override
                    public void run() {
                        if (!listeningForWeight) {
                            return;  // Stop if we're no longer listening
                        }
                        
                        StringBuilder sbOutXml = new StringBuilder();
                        boolean result = executeCommand(DCSSDKDefs.DCSSDK_COMMAND_OPCODE.DCSSDK_READ_WEIGHT, inXml, sbOutXml, currentConnectedScannerID);
                        if (result) {
                            try {
                                JSONObject readScaleDataJson = getWeightInfo(sbOutXml.toString());
                                Log.d(LOG_TAG, "readScaleDataJson IS: "+readScaleDataJson.toString());
                                readScaleDataJson.put("update_type", "weight_update");

                                if (readScaleDataJson.has("weight") && readScaleDataJson.has("unit")) {
                                    Double newWeight = readScaleDataJson.getDouble("weight");
                                    String newUnit = readScaleDataJson.getString("unit");

                                    // Always send the first weight update
                                    if (lastWeight == null) {
                                        lastWeight = newWeight;
                                        lastUnit = newUnit;
                                        sendWeightUpdate(readScaleDataJson);
                                    } else {
                                        // For subsequent updates, check for changes
                                        boolean weightChanged = Math.abs(lastWeight - newWeight) > TOLERANCE;
                                        boolean unitChanged = !newUnit.equals(lastUnit);
                                        
                                        if (weightChanged || unitChanged) {
                                            Log.d(LOG_TAG, "Weight changed - newWeight: "+newWeight+", lastWeight: "+lastWeight);
                                            Log.d(LOG_TAG, "Unit changed - newUnit: "+newUnit+", lastUnit: "+lastUnit);
                                            lastWeight = newWeight;
                                            lastUnit = newUnit;
                                            sendWeightUpdate(readScaleDataJson);
                                        } else {
                                            Log.d(LOG_TAG, "No change in weight");
                                        }
                                    }
                                }
                            } catch (JSONException e) {
                                Log.e(LOG_TAG, "JSONException occurred: " + e.getMessage(), e);
                            }

                            // Schedule next poll only if still listening
                            if (listeningForWeight) {
                                handler.postDelayed(this, 500); // 1 second
                            }
                        }
                    }
                };

                // Start polling
                handler.post(weightRunnable);
            }
        });
        callbackContext.success();
    }

    public void stopListening(CallbackContext callbackContext) {
        if(listeningForWeight){
            stopWeightPolling();
        }
        listeningForWeight = false;
        callbackContext.success();
    }

    public void connect(CallbackContext callbackContext) {
        Log.d(LOG_TAG, "connect method called.");
        if(isConnected() && listeningForWeight){
            stopWeightPolling();
        }
        scannerScale.cordova.getActivity().runOnUiThread(() -> {
            // If already connected, return success with current scanner info
            if(isConnected()){
                try {
                    JSONObject result = new JSONObject();
                    result.put("status", "already_connected");
                    result.put("scanner_id", currentConnectedScannerID);
                    callbackContext.success(result);
                } catch (JSONException e) {
                    Log.e(LOG_TAG, "Error creating already connected response", e);
                    callbackContext.error("Error creating connection response");
                }
                return;
            }
            
            // If connection is already in progress, return early
            if(isConnecting){
                Log.d(LOG_TAG, "Connection already in progress, ignoring duplicate connect call");
                try {
                    JSONObject result = new JSONObject();
                    result.put("status", "connecting");
                    callbackContext.success(result);
                } catch (JSONException e) {
                    Log.e(LOG_TAG, "Error creating connecting response", e);
                    callbackContext.error("Connection in progress");
                }
                return;
            }
            
            // Set connecting flag
            isConnecting = true;
            
            mScannerInfoList.clear();
            mSNAPIList.clear();
            
            // Reinitialize SDK handler if it's null (e.g., after cleanup/disconnect)
            if (sdkHandler == null) {
                Log.d(LOG_TAG, "SDKHandler is null, reinitializing...");
                handlerThread = new HandlerThread("handlerThread");
                handlerThread.start();
                handler = new Handler(handlerThread.getLooper());
                
                sdkHandler = new SDKHandler(scannerScale.cordova.getActivity().getApplicationContext(), true);
                sdkHandler.dcssdkSetDelegate(Zebra.this);
                sdkHandler.dcssdkEnableAvailableScannersDetection(true);
                sdkHandler.dcssdkSetOperationalMode(DCSSDKDefs.DCSSDK_MODE.DCSSDK_OPMODE_SNAPI);
                
                int notificationsMask = DCSSDKDefs.DCSSDK_EVENT.DCSSDK_EVENT_SCANNER_APPEARANCE.value |
                                        DCSSDKDefs.DCSSDK_EVENT.DCSSDK_EVENT_SCANNER_DISAPPEARANCE.value |
                                        DCSSDKDefs.DCSSDK_EVENT.DCSSDK_EVENT_SESSION_ESTABLISHMENT.value |
                                        DCSSDKDefs.DCSSDK_EVENT.DCSSDK_EVENT_SESSION_TERMINATION.value |
                                        DCSSDKDefs.DCSSDK_EVENT.DCSSDK_EVENT_BARCODE.value;
                
                sdkHandler.dcssdkSubsribeForEvents(notificationsMask);
                Log.d(LOG_TAG, "SDKHandler reinitialized successfully.");
            }
            
            // Reinitialize executor service if it's shutdown (e.g., after cleanup/disconnect)
            if (executorService == null || executorService.isShutdown()) {
                Log.d(LOG_TAG, "ExecutorService is shutdown or null, reinitializing...");
                executorService = Executors.newSingleThreadExecutor();
            }
            
            sdkHandler.dcssdkGetAvailableScannersList(mScannerInfoList);

            for (DCSScannerInfo device : mScannerInfoList) {
                Log.d(LOG_TAG, "device Scanner Name: "+device.getConnectionType());
                if (device.getConnectionType() == DCSSDKDefs.DCSSDK_CONN_TYPES.DCSSDK_CONNTYPE_USB_SNAPI) {
                    mSNAPIList.add(device);
                    sendConnectionUpdate(device, device.isActive());
                }
            }

            if (!mSNAPIList.isEmpty()) {
                int deviceCount = mSNAPIList.size();
                DCSScannerInfo tempDevice = mSNAPIList.get(0);
                boolean deviceIsActive = tempDevice.isActive();
                Log.d(LOG_TAG, "device list size: "+deviceCount);
                Log.d(LOG_TAG, "is active: "+deviceIsActive);
                
                boolean connectionSuccess = false;
                
                if (deviceCount == 1 && deviceIsActive) {
                    // Device is already active
                    currentConnectedScannerID = tempDevice.getScannerID();
                    connectionSuccess = true;
                } else {
                    // Try to connect to an inactive scanner
                    for (DCSScannerInfo scanner : mSNAPIList) {
                        if (!scanner.isActive()) {
                            Log.d(LOG_TAG, "Connecting to scanner ID: " + scanner.getScannerID());
                            connectionSuccess = connectToScannerSync(scanner);
                            if (connectionSuccess) {
                                break;
                            }
                        }
                    }
                }
                
                if (connectionSuccess) {
                    try {
                        JSONObject result = new JSONObject();
                        result.put("status", "connected");
                        result.put("scanner_id", currentConnectedScannerID);
                        callbackContext.success(result);
                    } catch (JSONException e) {
                        Log.e(LOG_TAG, "Error creating connection success response", e);
                        callbackContext.error("Error creating connection response");
                    } finally {
                        isConnecting = false;
                    }
                } else {
                    isConnecting = false;
                    callbackContext.error("Failed to connect to scanner");
                }
            } else {
                // No SNAPI devices found, need to show pairing barcode
                isConnecting = false;
                getSnapiBarcode();
                callbackContext.error("No scanner found. Please scan the pairing barcode.");
            }
        });
    }

    private boolean connectToScannerSync(DCSScannerInfo scanner) {
        Log.d(LOG_TAG, "Connecting to scanner with ID: " + scanner.getScannerID());
        Callable<Boolean> callable = () -> {
            boolean result = sdkHandler.dcssdkEstablishCommunicationSession(scanner.getScannerID()) ==
                            DCSSDKDefs.DCSSDK_RESULT.DCSSDK_RESULT_SUCCESS;
            if (result) {
                currentConnectedScannerID = scanner.getScannerID();
                Log.d(LOG_TAG, "Successfully connected to scanner ID: " + scanner.getScannerID());
            } else {
                Log.e(LOG_TAG, "Failed to connect to scanner ID: " + scanner.getScannerID());
            }
            return result;
        };

        Future<Boolean> future = executorService.submit(callable);
        try {
            boolean result = future.get();
            if (result) {
                sendConnectionUpdate(scanner, true);
            } else {
                Log.e(LOG_TAG, "Failed to connect to scanner");
            }
            return result;
        } catch (InterruptedException | ExecutionException e) {
            Log.e(LOG_TAG, "Error connecting to scanner", e);
            return false;
        }
    }

    private void getSnapiBarcode() {
        Log.d(LOG_TAG, "Getting SNAPI barcode.");
        BarCodeView barCodeView = sdkHandler.dcssdkGetUSBSNAPIWithImagingBarcode();
        int width = 500;
        int height = 500;
        barCodeView.setSize(width,height);
        Bitmap bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bitmap);
        barCodeView.draw(canvas);
        String base64String = convertBitmapToBase64(bitmap);
        sendBarcodeToJavaScript(base64String);
    }

    private String convertBitmapToBase64(Bitmap bitmap) {
        ByteArrayOutputStream byteArrayOutputStream = new ByteArrayOutputStream();
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, byteArrayOutputStream);
        byte[] byteArray = byteArrayOutputStream.toByteArray();
        return Base64.encodeToString(byteArray, Base64.NO_WRAP);
    }

    private void sendBarcodeToJavaScript(String base64String) {
        JSONObject result = new JSONObject();
        try {
            result.put("update_type", "pairing_barcode");
            result.put("barcode", base64String);
        } catch (JSONException e) {
            e.printStackTrace();
        }
        if (scannerScale != null) {
            scannerScale.broadcastEvent(result);
        }
    }

    private void sendBarcodeScan(JSONObject barcodeJson) {
        Log.d(LOG_TAG, "sendBarcodeScan called");
        if (scannerScale != null) {
            scannerScale.broadcastEvent(barcodeJson);
        }
    }

    @Override
    public void disconnect(CallbackContext callbackContext) {
        Log.d(LOG_TAG, "disconnect called");
        cleanup();
        if (callbackContext == null) {
            return;
        }
        try {
            callbackContext.success();
        } catch (Exception e) {
            Log.e(LOG_TAG, "Error sending disconnect result", e);
        }
    }

    private void stopWeightPolling() {
        if (handler != null && weightRunnable != null) {
            handler.removeCallbacks(weightRunnable);
            weightRunnable = null;
        }
    }

    @Override
    public void cleanup() {
        Log.d(LOG_TAG, "Cleaning up Zebra resources");
        
        // Stop weight polling
        stopWeightPolling();
        
        // Disconnect from scanner if connected
        if (isConnected() && sdkHandler != null) {
            try {
                sdkHandler.dcssdkTerminateCommunicationSession(currentConnectedScannerID);
            } catch (Exception e) {
                Log.e(LOG_TAG, "Error terminating communication session", e);
            }
            currentConnectedScannerID = -1;
        }

        // Clean up SDK handler
        if (sdkHandler != null) {
            try {
                int notificationsMask = DCSSDKDefs.DCSSDK_EVENT.DCSSDK_EVENT_SCANNER_APPEARANCE.value |
                                      DCSSDKDefs.DCSSDK_EVENT.DCSSDK_EVENT_SCANNER_DISAPPEARANCE.value |
                                      DCSSDKDefs.DCSSDK_EVENT.DCSSDK_EVENT_SESSION_ESTABLISHMENT.value |
                                      DCSSDKDefs.DCSSDK_EVENT.DCSSDK_EVENT_SESSION_TERMINATION.value |
                                      DCSSDKDefs.DCSSDK_EVENT.DCSSDK_EVENT_BARCODE.value;
                sdkHandler.dcssdkUnsubsribeForEvents(notificationsMask);
                sdkHandler.dcssdkSetDelegate(null);
            } catch (Exception e) {
                Log.e(LOG_TAG, "Error unsubscribing from events", e);
            } finally {
                sdkHandler = null;
            }
        }

        // Clean up handler thread
        if (handlerThread != null) {
            try {
                handlerThread.quit();
            } catch (Exception e) {
                Log.e(LOG_TAG, "Error quitting handler thread", e);
            } finally {
                handlerThread = null;
                handler = null;
            }
        }

        // Clean up executor service
        if (executorService != null) {
            try {
                executorService.shutdown();
            } catch (Exception e) {
                Log.e(LOG_TAG, "Error shutting down executor service", e);
            }
        }

        // Reset state
        lastWeight = null;
        lastUnit = null;
        listeningForWeight = false;
        isConnecting = false;
        mSNAPIList.clear();
        mScannerInfoList.clear();
    }

    @Override
    public void onPause() {
        Log.d(LOG_TAG, "onPause called");
        // Stop weight polling
        stopWeightPolling();
        
        // Pause SDK operations if connected
        if (isConnected() && sdkHandler != null) {
            try {
                // Temporarily unsubscribe from events to pause operations
                int notificationsMask = DCSSDKDefs.DCSSDK_EVENT.DCSSDK_EVENT_SCANNER_APPEARANCE.value |
                                      DCSSDKDefs.DCSSDK_EVENT.DCSSDK_EVENT_SCANNER_DISAPPEARANCE.value |
                                      DCSSDKDefs.DCSSDK_EVENT.DCSSDK_EVENT_SESSION_ESTABLISHMENT.value |
                                      DCSSDKDefs.DCSSDK_EVENT.DCSSDK_EVENT_SESSION_TERMINATION.value |
                                      DCSSDKDefs.DCSSDK_EVENT.DCSSDK_EVENT_BARCODE.value;
                sdkHandler.dcssdkUnsubsribeForEvents(notificationsMask);
            } catch (Exception e) {
                Log.e(LOG_TAG, "Error pausing SDK operations", e);
            }
        }
    }

    public void onResume() {
        Log.d(LOG_TAG, "onResume called");
        // Resubscribe to events if still connected
        if (isConnected() && sdkHandler != null) {
            try {
                int notificationsMask = DCSSDKDefs.DCSSDK_EVENT.DCSSDK_EVENT_SCANNER_APPEARANCE.value |
                                      DCSSDKDefs.DCSSDK_EVENT.DCSSDK_EVENT_SCANNER_DISAPPEARANCE.value |
                                      DCSSDKDefs.DCSSDK_EVENT.DCSSDK_EVENT_SESSION_ESTABLISHMENT.value |
                                      DCSSDKDefs.DCSSDK_EVENT.DCSSDK_EVENT_SESSION_TERMINATION.value |
                                      DCSSDKDefs.DCSSDK_EVENT.DCSSDK_EVENT_BARCODE.value;
                sdkHandler.dcssdkSubsribeForEvents(notificationsMask);
                Log.d(LOG_TAG, "Resubscribed to scanner events on resume");
            } catch (Exception e) {
                Log.e(LOG_TAG, "Error resuming SDK operations", e);
            }
        }
    }

    @Override
    public void onReset() {
        Log.d(LOG_TAG, "onReset called");
        // Perform full cleanup to reset all state
        cleanup();
        
        // Reinitialize SDK if needed
        if (sdkHandler == null) {
            try {
                handlerThread = new HandlerThread("handlerThread");
                handlerThread.start();
                handler = new Handler(handlerThread.getLooper());
                sdkHandler = new SDKHandler(scannerScale.cordova.getActivity().getApplicationContext(), true);
                sdkHandler.dcssdkSetDelegate(Zebra.this);
            } catch (Exception e) {
                Log.e(LOG_TAG, "Error reinitializing SDK after reset", e);
            }
        }
        
        // Reinitialize executor service if shutdown
        if (executorService == null || executorService.isShutdown()) {
            try {
                executorService = Executors.newSingleThreadExecutor();
                Log.d(LOG_TAG, "ExecutorService reinitialized after reset");
            } catch (Exception e) {
                Log.e(LOG_TAG, "Error reinitializing ExecutorService after reset", e);
            }
        }
    }

    private String getScaleStatus(int status) {
        switch (status) {
            case 1: // Scale not enabled
            case 2: // Scale not ready
                return "INVALID"; // or "Invalid value" depending on how you want to interpret these statuses

            case 3: // Stable weight over limit
            case 4: // Stable weight under zero
            case 6: // Stable zero weight
            case 7: // Stable non-zero weight
                return "STABLE"; // All stable weight conditions

            case 5: // Non-stable weight
                return "UNSTABLE"; // Non-stable weight condition

            default:
                return "ERROR"; // Unknown status or error condition
        }
    }

    private boolean executeCommand(DCSSDKDefs.DCSSDK_COMMAND_OPCODE opCode, String inXml, StringBuilder outXml, int scannerId) {
        Log.d(LOG_TAG, "executeCommand called with opcode: " + opCode + ", XML: " + inXml + ", ScannerID: " + scannerId);
        if (sdkHandler != null) {
            DCSSDKDefs.DCSSDK_RESULT result = sdkHandler.dcssdkExecuteCommandOpCodeInXMLForScanner(opCode, inXml, outXml, scannerId);
            boolean success = result == DCSSDKDefs.DCSSDK_RESULT.DCSSDK_RESULT_SUCCESS;
            Log.d(LOG_TAG, "Command executed. Result: " + result + ", Success: " + success);
            return success;
        }
        Log.e(LOG_TAG, "SDKHandler is null.");
        return false;
    }

    private JSONObject getWeightInfo(String xmlData) {
        JSONObject obj = new JSONObject();
        try {
            XmlPullParser parser = Xml.newPullParser();
            parser.setInput(new StringReader(xmlData));
            int event = parser.getEventType();
            String elementName = null;

            while (event != XmlPullParser.END_DOCUMENT) {
                switch (event) {
                    case XmlPullParser.START_TAG:
                        elementName = parser.getName();
                        break;
                    case XmlPullParser.TEXT:
                        String elementValue = parser.getText();
                            if (elementName != null) {
                                if ("weight_mode".equals(elementName)) {
                                    obj.put("unit", "English".equals(elementValue.trim()) ? "lb" : "kg");
                                } else if ("weight".equals(elementName)) {
                                    // Parse weight as a Double
                                    try {
                                        double weight = Double.parseDouble(elementValue.trim());
                                        obj.put("weight", weight);
                                    } catch (NumberFormatException e) {
                                        Log.e(LOG_TAG, "Error parsing weight value: " + elementValue, e);
                                    }
                                } else if ("status".equals(elementName)) {
                                    obj.put("status", getScaleStatus(Integer.parseInt(elementValue.trim())));
                                } else {
                                    obj.put(elementName, elementValue.trim());
                                }
                            }
                            break;
                    case XmlPullParser.END_TAG:
                        elementName = null;
                        break;
                }
                event = parser.next();
            }
        } catch (IOException | XmlPullParserException | JSONException e) {
            Log.e(LOG_TAG, "Error processing weight data: " + e.getMessage(), e);
        }
        return obj;
    }

    private void sendWeightUpdate(JSONObject weightJson) {
        Log.d(LOG_TAG, "sendWeightUpdate called with JSON: " + weightJson.toString());
        if (scannerScale != null) {
            try {
                Log.d(LOG_TAG, "Broadcasting weight update event");
                scannerScale.broadcastEvent(weightJson);
                Log.d(LOG_TAG, "Weight update event broadcasted successfully");
            } catch (Exception e) {
                Log.e(LOG_TAG, "Error broadcasting weight update event: " + e.getMessage(), e);
            }
        } else {
            Log.e(LOG_TAG, "scannerScale is null, cannot broadcast weight update");
        }
    }

    private void sendConnectionUpdate(DCSScannerInfo scannerInfo, boolean status) {
        Log.d(LOG_TAG, "sendConnectionUpdate called with scannerInfo: " + scannerInfo.toString() + ", Status: " + status);
        JSONObject result = new JSONObject();
        try {
            result.put("update_type", "connection_update");
            result.put("connection_type", scannerInfo.getConnectionType());
            result.put("serial_number", scannerInfo.getScannerHWSerialNumber());
            result.put("scanner_id", scannerInfo.getScannerID());
            result.put("model", scannerInfo.getScannerModel());
            result.put("name", scannerInfo.getScannerName());
            result.put("is_active", scannerInfo.isActive());
            result.put("status", "success");
        } catch (JSONException e) {
            Log.e(LOG_TAG, "Error creating connection update JSON", e);
        }
        if (scannerScale != null) {
            scannerScale.broadcastEvent(result);
        }
    }

    @Override
    public void dcssdkEventScannerAppeared(DCSScannerInfo availableScanner) {
        Log.d(LOG_TAG, "dcssdkEventScannerAppeared called with scannerInfo: " + availableScanner.toString());
        mScannerInfoList.add(availableScanner);
    }

    @Override
    public void dcssdkEventScannerDisappeared(int scannerID) {
        Log.d(LOG_TAG, "dcssdkEventScannerDisappeared called with scannerID: " + scannerID);
        mScannerInfoList.removeIf(scanner -> scanner.getScannerID() == scannerID);
    }

    @Override
    public void dcssdkEventCommunicationSessionEstablished(DCSScannerInfo activeScanner) {
        Log.d(LOG_TAG, "dcssdkEventCommunicationSessionEstablished called with scannerInfo: " + activeScanner.toString());
        currentConnectedScannerID = activeScanner.getScannerID();
    }

    @Override
    public void dcssdkEventCommunicationSessionTerminated(int scannerID) {
        Log.d(LOG_TAG, "dcssdkEventCommunicationSessionTerminated called with scannerID: " + scannerID);
        if (currentConnectedScannerID == scannerID) {
            currentConnectedScannerID = -1;
            listeningForWeight = false;
            isConnecting = false;
        }
    }

    @Override
    public void dcssdkEventBarcode(byte[] barcodeData, int barcodeType, int fromScannerID) {
        Log.d(LOG_TAG, "dcssdkEventBarcode");
        JSONObject result = new JSONObject();
        try {
            result.put("update_type", "barcode_scan");
            result.put("type", getBarcodeTypeName(barcodeType));
            result.put("barcode", new String(barcodeData));
        } catch (JSONException e) {
            Log.e(LOG_TAG, "JSONException occurred: " + e.getMessage(), e);
        }
        sendBarcodeScan(result);
    }

    @Override
    public void dcssdkEventImage(byte[] imageData, int fromScannerID) {
        Log.d(LOG_TAG, "dcssdkEventImage called with fromScannerID: " + fromScannerID);
        // Handle image event if required
    }

    @Override
    public void dcssdkEventVideo(byte[] videoData, int fromScannerID) {
        Log.d(LOG_TAG, "dcssdkEventVideo called with fromScannerID: " + fromScannerID);
        // Handle video event if required
    }

    @Override
    public void dcssdkEventFirmwareUpdate(FirmwareUpdateEvent firmwareUpdateEvent) {
        Log.d(LOG_TAG, "dcssdkEventFirmwareUpdate called with event: " + firmwareUpdateEvent.toString());
        // Handle firmware update event if required
    }

    @Override
    public void dcssdkEventAuxScannerAppeared(DCSScannerInfo newTopology, DCSScannerInfo auxScanner) {
        Log.d(LOG_TAG, "dcssdkEventAuxScannerAppeared called with newTopology: " + newTopology.toString() + ", auxScanner: " + auxScanner.toString());
        // Handle auxiliary scanner appearance event if required
    }

    @Override
    public void dcssdkEventConfigurationUpdate(ConfigurationUpdateEvent configUpdateEvent) {
        Log.d(LOG_TAG, "dcssdkEventConfigurationUpdate called with event: " + configUpdateEvent.toString());
        // Handle configuration update event if required
    }

    @Override
    public void dcssdkEventBinaryData(byte[] binaryData, int fromScannerID) {
        Log.d(LOG_TAG, "dcssdkEventBinaryData called with fromScannerID: " + fromScannerID);
        // Handle binary data event if required
    }

    private static String getBarcodeTypeName(int code) {
        switch (code) {
            case 1:
                return "Code 39";
            case 2:
                return "Codabar";
            case 3:
                return "Code 128";
            case 4:
                return "Discrete (Standard) 2 of 5";
            case 5:
                return "IATA";
            case 6:
                return "Interleaved 2 of 5";
            case 7:
                return "Code 93";
            case 8:
                return "UPC-A";
            case 9:
                return "UPC-E0";
            case 10:
                return "EAN-8";
            case 11:
                return "EAN-13";
            case 12:
                return "Code 11";
            case 13:
                return "Code 49";
            case 14:
                return "MSI";
            case 15:
                return "EAN-128";
            case 16:
                return "UPC-E1";
            case 17:
                return "PDF-417";
            case 18:
                return "Code 16K";
            case 19:
                return "Code 39 Full ASCII";
            case 20:
                return "UPC-D";
            case 21:
                return "Code 39 Trioptic";
            case 22:
                return "Bookland";
            case 23:
                return "Coupon Code";
            case 24:
                return "NW-7";
            case 25:
                return "ISBT-128";
            case 26:
                return "Micro PDF";
            case 27:
                return "DataMatrix";
            case 28:
                return "QR Code";
            case 29:
                return "Micro PDF CCA";
            case 30:
                return "PostNet US";
            case 31:
                return "Planet Code";
            case 32:
                return "Code 32";
            case 33:
                return "ISBT-128 Con";
            case 34:
                return "Japan Postal";
            case 35:
                return "Australian Postal";
            case 36:
                return "Dutch Postal";
            case 37:
                return "MaxiCode";
            case 38:
                return "Canadian Postal";
            case 39:
                return "UK Postal";
            case 40:
                return "Macro PDF";
            case 44:
                return "Micro QR code";
            case 45:
                return "Aztec";
            case 48:
                return "GS1 Databar (RSS-14)";
            case 49:
                return "RSS Limited";
            case 50:
                return "GS1 Databar Expanded (RSS Expanded)";
            case 55:
                return "Scanlet";
            case 72:
                return "UPC-A + 2 Supplemental";
            case 73:
                return "UPC-E0 + 2 Supplemental";
            case 74:
                return "EAN-8 + 2 Supplemental";
            case 75:
                return "EAN-13 + 2 Supplemental";
            case 80:
                return "UPC-E1 + 2 Supplemental";
            case 81:
                return "CCA EAN-128";
            case 82:
                return "CCA EAN-13";
            case 83:
                return "CCA EAN-8";
            case 84:
                return "CCA RSS Expanded";
            case 85:
                return "CCA RSS Limited";
            case 86:
                return "CCA RSS-14";
            case 87:
                return "CCA UPC-A";
            case 88:
                return "CCA UPC-E";
            case 89:
                return "CCC EAN-128";
            case 90:
                return "TLC-39";
            case 97:
                return "CCB EAN-128";
            case 98:
                return "CCB EAN-13";
            case 99:
                return "CCB EAN-8";
            case 100:
                return "CCB RSS Expanded";
            case 101:
                return "CCB RSS Limited";
            case 102:
                return "CCB RSS-14";
            case 103:
                return "CCB UPC-A";
            case 104:
                return "CCB UPC-E";
            case 105:
                return "Signature Capture";
            case 113:
                return "Matrix 2 of 5";
            case 114:
                return "Chinese 2 of 5";
            case 136:
                return "UPC-A + 5 Supplemental";
            case 137:
                return "UPC-E0 + 5 Supplemental";
            case 138:
                return "EAN-8 + 5 Supplemental";
            case 139:
                return "EAN-13 + 5 Supplemental";
            case 144:
                return "UPC-E1 + 5 Supplemental";
            case 154:
                return "Macro Micro PDF";
            default:
                return "Unknown barcode type";
        }
    }
}
