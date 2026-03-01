package com.example.samangharprint

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.os.Bundle
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.OutputStream
import java.util.UUID

class MainActivity : AppCompatActivity() {
    private var outputStream: OutputStream? = null
    private var usbManager: UsbManager? = null
    private var usbConnection: UsbDeviceConnection? = null
    private var usbInterface: UsbInterface? = null
    private var isUsbMode = false
    private var isLabelModeEnabled = true

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        usbManager = getSystemService(Context.USB_SERVICE) as UsbManager

        val btnConnectUsb = findViewById<Button>(R.id.btnConnectUsb)
        val btnToggleLabel = findViewById<Button>(R.id.btnToggleLabelMode)
        val btnCheckMode = findViewById<Button>(R.id.btnCheckMode)
        val btnPrint = findViewById<Button>(R.id.btnPrint)
        val statusText = findViewById<TextView>(R.id.status)
        val btnWakeBT = findViewById<Button>(R.id.btnWakeBluetooth)

        btnWakeBT.setOnClickListener {
            if (isUsbMode) {
                wakeUpBluetooth()
            } else {
                Toast.makeText(this, "Connect USB first to send wake command", Toast.LENGTH_SHORT).show()
            }
        }

        btnConnectUsb.setOnClickListener {
            val deviceList = usbManager?.deviceList
            val device = deviceList?.values?.find { it.vendorId == 19267 || it.productId == 14384 }

            if (device != null) {
                if (usbManager?.hasPermission(device) == true) {
                    setupUsb(device, statusText, btnPrint)
                } else {
                    val permissionIntent = PendingIntent.getBroadcast(this, 0, Intent("com.android.example.USB_PERMISSION"), PendingIntent.FLAG_IMMUTABLE)
                    usbManager?.requestPermission(device, permissionIntent)
                }
            } else {
                Toast.makeText(this, "USB Printer not detected", Toast.LENGTH_SHORT).show()
            }
        }

        btnToggleLabel.setOnClickListener {
            lifecycleScope.launch(Dispatchers.IO) {
                try {
                    if (isLabelModeEnabled) {
                        sendToPrinter(byteArrayOf(0x1F.toByte(), 0x1B.toByte(), 0x1F.toByte(), 0x4E.toByte()))
                        isLabelModeEnabled = false
                    } else {
                        sendToPrinter(byteArrayOf(0x1F.toByte(), 0x1B.toByte(), 0x1F.toByte(), 0x53.toByte()))
                        isLabelModeEnabled = true
                    }
                    sendToPrinter(byteArrayOf(0x1B.toByte(), 0x40.toByte()))
                    withContext(Dispatchers.Main) {
                        statusText.text = if (isLabelModeEnabled) "Mode: LABEL" else "Mode: RECEIPT"
                    }
                } catch (e: Exception) { /* Log error */ }
            }
        }

        btnCheckMode.setOnClickListener {
            lifecycleScope.launch(Dispatchers.IO) {
                try {
                    // 1. Reset Line Spacing to Default
                    // This ensures the FF command isn't "shrunk" by a small line height
                    sendToPrinter(byteArrayOf(0x1B.toByte(), 0x32.toByte()))

                    // 2. The "True" Form Feed
                    // On many P80H models, 0x1D 0x0C is the "Hardware Button" equivalent
                    sendToPrinter(byteArrayOf(0x1D.toByte(), 0x0C.toByte()))

                    // 3. Optional: Small Nudge to Blade if it stops a bit short
                    // sendToPrinter(byteArrayOf(0x1B.toByte(), 0x4A.toByte(), 0x80.toByte()))

                    withContext(Dispatchers.Main) {
                        statusText.text = "Sent Hardware-Level FF"
                    }
                } catch (e: Exception) { /* Handle error */ }
            }
        }

        btnPrint.setOnClickListener {
            lifecycleScope.launch(Dispatchers.IO) {
                try {
                    sendToPrinter(byteArrayOf(0x1B.toByte(), 0x40.toByte()))
                    delay(200)

                    val center = byteArrayOf(0x1B.toByte(), 0x61.toByte(), 0x01.toByte())
                    val jumboFont = byteArrayOf(0x1B.toByte(), 0x21.toByte(), 0x38.toByte())
                    val smallFont = byteArrayOf(0x1B.toByte(), 0x21.toByte(), 0x00.toByte())
                    val feedToGap = byteArrayOf(0x0C.toByte())

                    // Final Nudge Value (0xC0 is approx 24mm)
                    val nudgeToBlade = byteArrayOf(0x1B.toByte(), 0x4A.toByte(), 0xC0.toByte())

                    for (i in 1..2) {
                        sendToPrinter(center)
                        sendToPrinter("\n".toByteArray())
                        sendToPrinter(jumboFont)
                        sendToPrinter("0025\n".toByteArray())
                        sendToPrinter(smallFont)
                        sendToPrinter("BAG $i of 2\n".toByteArray())

                        delay(500)
                        sendToPrinter(feedToGap)    // Find Gap
                        sendToPrinter(nudgeToBlade) // Push to Blade
                        sendToPrinter(byteArrayOf(0x0A.toByte())) // Flush
                        delay(1200)
                    }

                    withContext(Dispatchers.Main) {
                        Toast.makeText(this@MainActivity, "Labels Printed", Toast.LENGTH_SHORT).show()
                    }
                } catch (e: Exception) {
                    withContext(Dispatchers.Main) {
                        Toast.makeText(this@MainActivity, "Error: ${e.message}", Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
    }

    private fun sendToPrinter(data: ByteArray) {
        if (isUsbMode) {
            val endpoint = usbInterface?.getEndpoint(0)
            usbConnection?.bulkTransfer(endpoint, data, data.size, 5000)
        } else {
            outputStream?.write(data)
            outputStream?.flush()
        }
    }

    private fun setupUsb(device: UsbDevice, status: TextView, printBtn: Button) {
        usbInterface = device.getInterface(0)
        usbConnection = usbManager?.openDevice(device)
        usbConnection?.claimInterface(usbInterface, true)
        val endpoint = usbInterface?.getEndpoint(0)
        usbConnection?.bulkTransfer(endpoint, byteArrayOf(0x0A.toByte()), 1, 1000)
        isUsbMode = true
        status.text = "USB Ready - P80H"
        printBtn.isEnabled = true
    }

    private fun wakeUpBluetooth() {
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                sendToPrinter(byteArrayOf(0x1F.toByte(), 0x1B.toByte(), 0x1F.toByte(), 0x57.toByte(), 0x01.toByte()))
                delay(500)
                sendToPrinter(byteArrayOf(0x1B.toByte(), 0x40.toByte()))
                withContext(Dispatchers.Main) {
                    Toast.makeText(this@MainActivity, "Bluetooth Wake Command Sent", Toast.LENGTH_SHORT).show()
                }
            } catch (e: Exception) { /* Handle error */ }
        }
    }
}