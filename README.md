# Cordova Scanner Scale Plugin

A Cordova plugin for integrating Zebra and Star scales/scanners into your mobile application. This plugin provides a unified interface for both Zebra and Star devices, supporting weight readings and barcode scanning capabilities.

## Installation

```bash
cordova plugin add https://github.com/curbngo/cordova-plugin-scanner-scale
```

## Supported Platforms

- Android

## Features

- Support for both Zebra and Star scales/scanners
- Real-time weight readings
- Barcode scanning
- Automatic device discovery
- Connection management
- Event-based updates

## Usage

### Initialize the Plugin

First, initialize the plugin with your preferred scale type. The callback provided to `init` will be used for all subsequent updates (weight updates, connection updates, etc.):

```javascript
// Initialize with Zebra
ScannerScale.init('Zebra', 
    function(update) {
        // This callback will receive all updates from the scale
        switch(update.update_type) {
            case 'weight_update':
                console.log('Weight:', update.weight);
                console.log('Unit:', update.unit);
                console.log('Status:', update.status);
                break;
            case 'connection_update':
                console.log('Connection status:', update.status);
                console.log('Device:', update.name);
                break;
            case 'barcode_scan':
                console.log('Barcode:', update.barcode);
                console.log('Type:', update.type);
                break;
        }
    },
    function(error) {
        console.error('Failed to initialize Zebra scale:', error);
    }
);

// Or initialize with Star
ScannerScale.init('Star',
    function(update) {
        // Same callback structure for Star devices
        switch(update.update_type) {
            case 'weight_update':
                console.log('Weight:', update.weight);
                console.log('Unit:', update.unit);
                console.log('Status:', update.status);
                break;
            // ... handle other update types
        }
    },
    function(error) {
        console.error('Failed to initialize Star scale:', error);
    }
);
```

### Start Device Discovery

```javascript
ScannerScale.startDiscovery(
    function(success) {
        console.log('Discovery started');
    },
    function(error) {
        console.error('Failed to start discovery:', error);
    }
);
```

### Connect to a Device

```javascript
// Connect using device ID from discovery
ScannerScale.connect(deviceId,
    function(success) {
        console.log('Connected to device');
    },
    function(error) {
        console.error('Failed to connect:', error);
    }
);
```

### Listen for Weight Updates

```javascript
ScannerScale.listen(
    function(success) {
        console.log('Started listening for updates');
        // Note: Actual updates will come through the init callback
    },
    function(error) {
        console.error('Error listening for updates:', error);
    }
);
```

### Stop Listening for Updates

```javascript
ScannerScale.stopListening(
    function(success) {
        console.log('Stopped listening for updates');
    },
    function(error) {
        console.error('Failed to stop listening:', error);
    }
);
```

### Check Connection Status

```javascript
ScannerScale.isConnected(
    function(isConnected) {
        console.log('Device connected:', isConnected);
    },
    function(error) {
        console.error('Error checking connection:', error);
    }
);
```

### Disconnect from Device

```javascript
ScannerScale.disconnect(
    function(success) {
        console.log('Disconnected from device');
    },
    function(error) {
        console.error('Failed to disconnect:', error);
    }
);
```

## Event Types

All events are received through the callback provided to the `init` method. The plugin emits various event types:

### Weight Updates
```javascript
{
    update_type: 'weight_update',
    weight: 1.234,
    unit: 'kg',
    status: 'STABLE'  // or 'UNSTABLE', 'INVALID', 'ERROR'
}
```

### Connection Updates
```javascript
{
    update_type: 'connection_update',
    connection_type: 'USB_SNAPI',
    serial_number: '123456789',
    scanner_id: 1,
    model: 'DS8178',
    name: 'Zebra Scanner',
    is_active: true,
    status: 'success'
}
```

### Discovery Updates
```javascript
{
    update_type: 'discovery_update',
    interface: 'BLUETOOTH_LE',
    name: 'Scale-123',
    id: '00:11:22:33:44:55',
    type: 'SCALE'
}
```

### Barcode Scans
```javascript
{
    update_type: 'barcode_scan',
    type: 'Code 128',
    barcode: '123456789'
}
```

## Error Handling

The plugin provides error callbacks for all operations. Common error scenarios include:

- Device not found
- Connection timeout
- Permission issues
- Device already connected
- Invalid device type

## Permissions

The plugin requires the following Android permissions:
- BLUETOOTH
- BLUETOOTH_ADMIN
- BLUETOOTH_SCAN
- BLUETOOTH_CONNECT
- ACCESS_FINE_LOCATION

These permissions are automatically added to your Android manifest when the plugin is installed.

## Troubleshooting

1. **Device Not Found**
   - Ensure Bluetooth is enabled
   - Check if the device is in pairing mode
   - Verify the device is within range

2. **Connection Issues**
   - Check if the device is already connected to another application
   - Verify the device ID is correct
   - Ensure all required permissions are granted

3. **Weight Reading Issues**
   - Verify the scale is properly calibrated
   - Check if the weight is within the scale's range
   - Ensure the scale is on a stable surface

## License

Apache 2.0