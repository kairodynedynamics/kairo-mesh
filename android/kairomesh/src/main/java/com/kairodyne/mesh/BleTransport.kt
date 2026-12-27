package com.kairodyne.mesh

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattServer
import android.bluetooth.BluetoothGattServerCallback
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertisingSetCallback
import android.bluetooth.le.AdvertisingSetParameters
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.ParcelUuid
import android.os.SystemClock
import android.util.Log
import java.util.UUID

/**
 * Broadcast-style frame transport over Bluetooth LE GATT. Every phone advertises one service with one writable
 * characteristic and also connects to every phone it sees; `send` writes the frame to all connected peers.
 * Each connection carries one GATT operation at a time, so frames wait in a bounded per-peer queue.
 */
@SuppressLint("MissingPermission") // MeshService checks the Bluetooth permissions before starting this
internal class BleTransport(private val context: Context, private val onFrame: (ByteArray) -> Unit) {
    private class Peer(val gatt: BluetoothGatt, val phy: String) {
        var characteristic: BluetoothGattCharacteristic? = null
        val queue = ArrayDeque<ByteArray>()
        var busy = false
        var fast = false // connection interval shortened for a transfer
        var gorulme = SystemClock.elapsedRealtime() // last advertisement seen from this address
        val baslangic = SystemClock.elapsedRealtime()
    }

    private val manager: BluetoothManager? = context.getSystemService(BluetoothManager::class.java) // null: no Bluetooth
    private val adapter = manager?.adapter
    /** Keyed by the advertised node nonce when there is one (Android), otherwise by Bluetooth address (iPhone). */
    private val peers = HashMap<String, Peer>()
    /** Peers let go so that others get a turn -> until when they are not connected to again (unless slots are free). */
    private val dinlenen = HashMap<String, Long>()
    private var server: BluetoothGattServer? = null
    private var lowPower: Boolean? = null
    /** When the scan failed to start (Android refuses a fifth start within 30 s), or 0: a phone that does not scan is deaf. */
    @Volatile private var taramaHatasi = 0L
    private val reklamlar = ArrayList<AdvertisingSetCallback>()
    /**
     * Random 4 bytes in every advertisement of this phone. Each advertising set (normal, long range) gets its own
     * Bluetooth address, so without it a scanner would connect to the same phone twice. It changes every 15 minutes
     * like the address does, so it cannot be used to follow the phone.
     */
    private var nonce = ByteArray(4)
    private var nonceZamani = 0L
    /** Bluetooth 5 long range (Coded PHY): about four times the range of the normal radio, Android only. */
    val uzunMenzil get() = adapter?.let { it.isLeCodedPhySupported && it.isLeExtendedAdvertisingSupported } == true
    /** Called when a new peer is ready, so the node can greet it without waiting for its next tick. */
    var onPeer: () -> Unit = {}

    val peerCount get() = synchronized(peers) { peers.values.count { it.characteristic != null } }
    /** Whether the radio is up. With Bluetooth off nothing is sent, and mail waits in the node until it comes back. */
    @Volatile var acik = false
        private set
    /** Called (on the main thread) when Bluetooth is switched on or off, so the screen can ask the user to turn it on. */
    var onDurum: (Boolean) -> Unit = {}

    // Bluetooth may be off when the service starts, or be switched off and on later: the radio follows it instead of
    // crashing (every LE object is null while Bluetooth is off).
    private val durumAlici = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            when (i.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)) {
                BluetoothAdapter.STATE_ON -> ac()
                BluetoothAdapter.STATE_TURNING_OFF, BluetoothAdapter.STATE_OFF -> kapat()
            }
        }
    }

    fun start() {
        context.registerReceiver(durumAlici, IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED))
        if (adapter?.isEnabled == true) ac() else { Log.i(TAG, "BLUETOOTH_KAPALI"); onDurum(false) }
    }

    private fun ac() {
        if (acik) return
        val service = BluetoothGattService(SERVICE, BluetoothGattService.SERVICE_TYPE_PRIMARY)
        service.addCharacteristic(BluetoothGattCharacteristic(FRAME,
            BluetoothGattCharacteristic.PROPERTY_WRITE or BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE,
            BluetoothGattCharacteristic.PERMISSION_WRITE))
        server = runCatching { manager?.openGattServer(context, serverCallback) }.getOrNull()?.apply { addService(service) }
        if (server == null) { Log.i(TAG, "BLUETOOTH_KAPALI"); onDurum(false); return }
        acik = true
        lowPower = null
        setLowPower(false)
        Log.i(TAG, "transport started uzun_menzil=$uzunMenzil")
        onDurum(true)
    }

    private fun kapat() {
        if (!acik) return
        acik = false
        runCatching { adapter?.bluetoothLeScanner?.stopScan(scanCallback) }
        reklamDurdur()
        synchronized(peers) { peers.values.forEach { runCatching { it.gatt.close() } }; peers.clear() }
        runCatching { server?.close() }
        server = null
        Log.i(TAG, "BLUETOOTH_KAPALI")
        onDurum(false)
    }

    /**
     * Scanning and advertising are most of the radio's battery cost. Low power scans about a tenth of the time and
     * advertises once a second: a passing phone is still found, a few seconds later.
     */
    fun setLowPower(on: Boolean) {
        if (!acik || on == lowPower) return
        // the advertiser and scanner vanish (null, or throwing) if Bluetooth goes off between two checks
        val reklam = adapter?.bluetoothLeAdvertiser
        val tarayici = adapter?.bluetoothLeScanner
        if (reklam == null || tarayici == null) return kapat()
        lowPower = on
        runCatching {
            tarayici.stopScan(scanCallback)
            reklamBaslat(reklam, on)
            val ayar = ScanSettings.Builder().setScanMode(if (on) ScanSettings.SCAN_MODE_LOW_POWER else ScanSettings.SCAN_MODE_LOW_LATENCY)
            // extended scanning hears the long-range advertisements too (and the normal ones, as before)
            if (uzunMenzil) ayar.setLegacy(false).setPhy(ScanSettings.PHY_LE_ALL_SUPPORTED)
            tarayici.startScan(listOf(ScanFilter.Builder().setServiceUuid(ParcelUuid(SERVICE)).build()), ayar.build(), scanCallback)
        }.onFailure { Log.i(TAG, "ERROR radyo: ${it.message}"); kapat() }
    }

    /**
     * Up to three advertisements at the highest transmit power (the old single advertisement used the default,
     * medium power):
     *  1. normal, connectable: every phone sees it, including iPhones and Android phones without Bluetooth 5;
     *  2. long range (Coded PHY), connectable: only where the radio supports it; reaches phones the normal one cannot;
     *  3. iBeacon: carries nothing but a fixed identifier, so a locked iPhone with the app is woken by iOS when it comes
     *     near (region monitoring works with the screen off and even after iOS has ended the app).
     * All three hold only the service identifier and the rotating nonce; mail always travels sealed, over GATT.
     */
    private fun reklamBaslat(reklam: android.bluetooth.le.BluetoothLeAdvertiser, dusukGuc: Boolean) {
        reklamDurdur()
        if (SystemClock.elapsedRealtime() - nonceZamani > NONCE_MS || nonceZamani == 0L) {
            java.security.SecureRandom().nextBytes(nonce)
            nonceZamani = SystemClock.elapsedRealtime()
        }
        val aralik = if (dusukGuc) AdvertisingSetParameters.INTERVAL_HIGH else AdvertisingSetParameters.INTERVAL_LOW
        val veri = AdvertiseData.Builder().addServiceUuid(ParcelUuid(SERVICE)).addManufacturerData(NONCE_SIRKET, nonce)
            .setIncludeDeviceName(false).build()
        fun baslat(ad: String, p: AdvertisingSetParameters, d: AdvertiseData) {
            val cb = object : AdvertisingSetCallback() {
                override fun onAdvertisingSetStarted(set: android.bluetooth.le.AdvertisingSet?, txPower: Int, status: Int) {
                    Log.i(TAG, if (status == ADVERTISE_SUCCESS) "reklam $ad tx=$txPower" else "advertise failed $ad $status")
                }
            }
            reklamlar += cb
            reklam.startAdvertisingSet(p, d, null, null, null, cb)
        }
        baslat("normal", AdvertisingSetParameters.Builder().setLegacyMode(true).setConnectable(true).setScannable(true)
            .setInterval(aralik).setTxPowerLevel(AdvertisingSetParameters.TX_POWER_HIGH).build(), veri)
        if (uzunMenzil) baslat("uzun", AdvertisingSetParameters.Builder().setLegacyMode(false).setConnectable(true)
            .setScannable(false).setPrimaryPhy(BluetoothDevice.PHY_LE_CODED).setSecondaryPhy(BluetoothDevice.PHY_LE_CODED)
            .setInterval(aralik).setTxPowerLevel(AdvertisingSetParameters.TX_POWER_HIGH).build(), veri)
        baslat("ibeacon", AdvertisingSetParameters.Builder().setLegacyMode(true).setConnectable(false).setScannable(false)
            .setInterval(AdvertisingSetParameters.INTERVAL_MEDIUM).setTxPowerLevel(AdvertisingSetParameters.TX_POWER_HIGH).build(),
            AdvertiseData.Builder().addManufacturerData(APPLE, ibeacon()).build())
    }

    private fun reklamDurdur() {
        val r = adapter?.bluetoothLeAdvertiser
        reklamlar.forEach { runCatching { r?.stopAdvertisingSet(it) } }
        reklamlar.clear()
    }

    /**
     * Closes connections to addresses no longer advertising. A phone changes its Bluetooth address every ~15 min for
     * privacy; the connection to the old address stays up while the scan connects again to the new one, so without
     * this one phone ends up with several connections, each frame is sent to it several times and the battery pays.
     */
    fun temizle() {
        val esik = SystemClock.elapsedRealtime() - SESSIZ_MS
        val kurulma = SystemClock.elapsedRealtime() - KURULMA_MS
        synchronized(peers) {
            peers.values.filter { it.gorulme < esik }.forEach { runCatching { it.gatt.disconnect() } }
            // a connection that never became ready holds a slot and reports nothing: closed here, not waited for
            peers.entries.removeAll { (_, p) -> (p.characteristic == null && p.baslangic < kurulma).also { if (it) runCatching { p.gatt.disconnect(); p.gatt.close() } } }
        }
        // new nonce every 15 minutes: the advertisements restart with it
        val taramaYok = taramaHatasi != 0L && SystemClock.elapsedRealtime() - taramaHatasi > TARAMA_ARA_MS
        if (acik && (taramaYok || SystemClock.elapsedRealtime() - nonceZamani > NONCE_MS)) {
            taramaHatasi = 0L
            lowPower?.let { lowPower = null; setLowPower(it) }
        }
    }

    /**
     * Every slot is taken and a phone we are not connected to is waiting: the longest-held connection with nothing left
     * to send makes way, after [TUR_MS]. Without this a phone in a crowd would talk to the same seven for ever, and
     * seven silent devices could cut it off from everyone else. Call with [peers] locked.
     */
    private fun siradakineYer(simdi: Long) {
        val (key, peer) = peers.entries.filter { it.value.queue.isEmpty() && !it.value.busy && simdi - it.value.baslangic > TUR_MS }
            .minByOrNull { it.value.baslangic } ?: return
        dinlenen.values.removeAll { it <= simdi }
        dinlenen[key] = simdi + DINLENME_MS
        Log.i(TAG, "rotate ${peer.gatt.device.address}")
        runCatching { peer.gatt.disconnect() }
    }

    fun stop() {
        runCatching { context.unregisterReceiver(durumAlici) }
        kapat()
    }

    fun send(frame: ByteArray) {
        synchronized(peers) {
            for (peer in peers.values) {
                if (peer.characteristic == null) continue
                if (peer.queue.size >= MAX_QUEUE) peer.queue.removeFirst() // the fountain code tolerates loss
                peer.queue.addLast(frame)
                if (!peer.fast && peer.queue.size > BURST) peer.fast = priority(peer, BluetoothGatt.CONNECTION_PRIORITY_HIGH)
                pump(peer)
            }
        }
    }

    private fun pump(peer: Peer) {
        val c = peer.characteristic ?: return
        if (peer.busy) return
        val frame = peer.queue.removeFirstOrNull() ?: return
        peer.busy = if (Build.VERSION.SDK_INT >= 33)
            peer.gatt.writeCharacteristic(c, frame, BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE) == BluetoothStatusCodes.SUCCESS
        else eskiYaz(peer.gatt, c, frame)
        if (!peer.busy) peer.queue.addFirst(frame) // the stack is busy: retried on the next send
    }

    @Suppress("DEPRECATION") // the only way to write before Android 13
    private fun eskiYaz(gatt: BluetoothGatt, c: BluetoothGattCharacteristic, frame: ByteArray): Boolean {
        c.writeType = BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        c.value = frame
        return gatt.writeCharacteristic(c)
    }

    private fun priority(peer: Peer, level: Int) = peer.gatt.requestConnectionPriority(level) && level == BluetoothGatt.CONNECTION_PRIORITY_HIGH

    private fun peerOf(gatt: BluetoothGatt) = peers.values.firstOrNull { it.gatt.device.address == gatt.device.address }

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val address = result.device.address
            if (result.scanRecord?.getManufacturerSpecificData(NONCE_SIRKET)?.contentEquals(nonce) == true) return // our own
            // the same Android phone is heard through two advertisements (normal and long range) with two addresses
            val key = result.scanRecord?.getManufacturerSpecificData(NONCE_SIRKET)?.let { n -> n.joinToString("") { "%02x".format(it) } } ?: address
            val coded = result.primaryPhy == BluetoothDevice.PHY_LE_CODED
            synchronized(peers) {
                // each open connection wakes the radio every interval; a crowd would drain the battery for little gain
                peers[key]?.let { it.gorulme = SystemClock.elapsedRealtime(); return }
                val simdi = SystemClock.elapsedRealtime()
                if (peers.size >= MAX_PEERS) {
                    if ((dinlenen[key] ?: 0L) <= simdi) siradakineYer(simdi)
                    return // it is connected when it is heard again, if a slot came free
                }
                if ((dinlenen[key] ?: 0L) > simdi && peers.size >= MAX_PEERS - 1) return // the free slot is for someone new
                val phy = if (coded) BluetoothDevice.PHY_LE_CODED_MASK else BluetoothDevice.PHY_LE_1M_MASK
                peers[key] = Peer(result.device.connectGatt(context, false, clientCallback, BluetoothDevice.TRANSPORT_LE, phy),
                    if (coded) "uzun" else "normal")
            }
            // rssi and phy are logged for the field test: they are the range measurement
            Log.i(TAG, "connecting $address phy=${if (coded) "uzun" else "normal"} rssi=${result.rssi}")
        }
        override fun onScanFailed(errorCode: Int) { Log.w(TAG, "scan failed $errorCode"); taramaHatasi = SystemClock.elapsedRealtime() }
    }

    private val clientCallback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED) gatt.requestMtu(517)
            else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                synchronized(peers) { peers.values.removeAll { it.gatt.device.address == gatt.device.address } }
                gatt.close()
                Log.i(TAG, "lost ${gatt.device.address}")
            }
        }
        override fun onMtuChanged(gatt: BluetoothGatt, mtu: Int, status: Int) {
            if (mtu < MIN_MTU) { Log.w(TAG, "mtu $mtu too small for ${gatt.device.address}"); gatt.disconnect(); return }
            gatt.discoverServices()
        }
        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            val c = gatt.getService(SERVICE)?.getCharacteristic(FRAME)
            if (c == null) { gatt.disconnect(); return }
            val phy = synchronized(peers) { peerOf(gatt)?.also { it.characteristic = c }?.phy }
            // idle connections only carry a HELLO every few seconds: the slowest interval costs least
            gatt.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_LOW_POWER)
            Log.i(TAG, "peer ready ${gatt.device.address} phy=$phy")
            onPeer()
        }
        override fun onCharacteristicWrite(gatt: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            synchronized(peers) {
                peerOf(gatt)?.let {
                    it.busy = false
                    pump(it)
                    if (it.fast && it.queue.isEmpty()) it.fast = priority(it, BluetoothGatt.CONNECTION_PRIORITY_LOW_POWER)
                }
            }
        }
    }

    private val serverCallback = object : BluetoothGattServerCallback() {
        override fun onCharacteristicWriteRequest(device: BluetoothDevice, requestId: Int, c: BluetoothGattCharacteristic,
                                                  preparedWrite: Boolean, responseNeeded: Boolean, offset: Int, value: ByteArray) {
            if (responseNeeded) server?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, 0, null)
            if (!preparedWrite && offset == 0) onFrame(value)
        }
    }

    companion object {
        /** What the user must allow before the radio may be used: "Nearby devices" since Android 12, location before. */
        val IZINLER: Array<String> = if (Build.VERSION.SDK_INT >= 31) arrayOf(android.Manifest.permission.BLUETOOTH_SCAN,
            android.Manifest.permission.BLUETOOTH_CONNECT, android.Manifest.permission.BLUETOOTH_ADVERTISE)
            else arrayOf(android.Manifest.permission.ACCESS_FINE_LOCATION)
        const val TAG = "Kairo"
        val SERVICE: UUID = UUID.fromString("6b616972-6f00-4d65-7368-000000000001")
        val FRAME: UUID = UUID.fromString("6b616972-6f00-4d65-7368-000000000002")
        /** iBeacon identifier the iPhone app monitors (ios/App/Sources/BleTransport.swift `beacon`). */
        val BEACON: UUID = UUID.fromString("6b616972-6f00-4d65-7368-0000000000be")
        private const val APPLE = 0x004C // iBeacon is Apple manufacturer data
        private const val NONCE_SIRKET = 0xFFFF // "no company" identifier, reserved for internal use
        private const val NONCE_MS = 15 * 60_000L

        /** iBeacon payload: type 0x02, length 0x15, UUID, major 0, minor 0, measured power -59 dBm at 1 m. */
        fun ibeacon(): ByteArray {
            val b = java.nio.ByteBuffer.allocate(23)
            b.put(0x02).put(0x15).putLong(BEACON.mostSignificantBits).putLong(BEACON.leastSignificantBits)
            b.putShort(0).putShort(0).put((-59).toByte())
            return b.array()
        }
        private const val MIN_MTU = 467 // largest frame (464 bytes) plus the 3-byte ATT header
        private const val MAX_QUEUE = 600
        private const val MAX_PEERS = 7
        private const val BURST = 20 // queued frames that make a transfer worth a faster connection
        // a phone advertises at least once a second, and even a low-power scan hears it every few seconds
        private const val SESSIZ_MS = 60_000L
        private const val KURULMA_MS = 20_000L
        private const val TARAMA_ARA_MS = 35_000L // past Android's 30-second window
        private const val TUR_MS = 60_000L // a HELLO round and its transfers take seconds
        private const val DINLENME_MS = 120_000L
    }
}
