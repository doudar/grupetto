package org.afferfree;

import android.hardware.usb.UsbConstants;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbDeviceConnection;
import android.hardware.usb.UsbEndpoint;
import android.hardware.usb.UsbInterface;
import android.hardware.usb.UsbManager;
import android.os.SystemClock;

import org.afferfree.protocol.Prism;
import org.afferfree.protocol.Titan;
import org.afferfree.protocol.Transport;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

final class UsbPort implements Transport {
    private final UsbDeviceConnection connection;
    private final UsbInterface control, data;
    private final UsbEndpoint in, out;
    private final boolean ftdi;

    UsbPort(UsbManager manager, UsbDevice device) throws IOException {
        Machine type = Machine.usb(device.getVendorId(), device.getProductId());
        if (type == Machine.NONE) throw new IOException("Unsupported USB device");
        ftdi = type == Machine.BIKE;
        control = ftdi ? null : usbInterface(device, UsbConstants.USB_CLASS_COMM);
        data = usbInterface(device, ftdi ? UsbConstants.USB_CLASS_VENDOR_SPEC : UsbConstants.USB_CLASS_CDC_DATA);
        in = endpoint(data, UsbConstants.USB_DIR_IN);
        out = endpoint(data, UsbConstants.USB_DIR_OUT);
        connection = manager.openDevice(device);
        if (connection == null) throw new IOException("Could not open " + type.label);
        try {
            // Never detach the current driver from a running machine.
            if ((control != null && !connection.claimInterface(control, false))
                    || !connection.claimInterface(data, false)) {
                throw new IOException("USB interface busy");
            }
            if (ftdi) {
                ftdiRequest(0, 0); // Reset UART.
                ftdiRequest(2, 0); // No flow control.
                ftdiRequest(3, 0x809c); // 3 MHz / 156.25 = 19200 baud.
                ftdiRequest(4, 8); // 8N1.
                ftdiRequest(9, 2); // Flush short replies after 2 ms.
                return;
            }
            byte[] coding = ByteBuffer.allocate(7).order(ByteOrder.LITTLE_ENDIAN)
                    .putInt(type == Machine.TREAD ? Prism.BAUD : Titan.BAUD)
                    .put((byte) 0).put((byte) 0).put((byte) 8).array();
            configure(0x20, 0, coding); // CDC SET_LINE_CODING
            configure(0x22, 3, new byte[0]); // DTR + RTS
        } catch (IOException | RuntimeException e) {
            connection.close();
            throw e;
        }
    }

    private static UsbInterface usbInterface(UsbDevice d, int kind) throws IOException {
        for (int i = 0; i < d.getInterfaceCount(); i++) {
            UsbInterface port = d.getInterface(i);
            if (port.getInterfaceClass() == kind) return port;
        }
        throw new IOException("Missing USB interface " + kind);
    }

    private static UsbEndpoint endpoint(UsbInterface port, int direction) throws IOException {
        for (int i = 0; i < port.getEndpointCount(); i++) {
            UsbEndpoint endpoint = port.getEndpoint(i);
            if (endpoint.getType() == UsbConstants.USB_ENDPOINT_XFER_BULK
                    && endpoint.getDirection() == direction) return endpoint;
        }
        throw new IOException("Missing USB bulk endpoint");
    }

    private void ftdiRequest(int request, int value) throws IOException {
        if (connection.controlTransfer(0x40, request, value, 0, null, 0, Titan.TIMEOUT_MS) != 0) {
            throw new IOException("FTDI configuration failed at request " + request);
        }
    }

    private void configure(int request, int value, byte[] params) throws IOException {
        if (connection.controlTransfer(0x21, request, value, control.getId(), params,
                params.length, Titan.TIMEOUT_MS) != params.length) {
            throw new IOException("CDC configuration failed at request " + request);
        }
    }

    @Override public void write(byte[] request) throws IOException {
        if (connection.bulkTransfer(out, request, request.length, Titan.TIMEOUT_MS) != request.length) {
            throw new IOException("Incomplete USB write");
        }
    }

    @Override public int read(byte[] buffer, int timeoutMs) throws IOException {
        long deadline = SystemClock.elapsedRealtime() + timeoutMs;
        int size = ftdi ? Math.min(buffer.length, in.getMaxPacketSize()) : buffer.length;
        // Read a single FTDI packet at a time. Each one begins with two modem status bytes.
        do {
            int count = connection.bulkTransfer(in, buffer, size, timeoutMs);
            if (count < 0) throw new IOException("USB timeout or disconnect");
            if (!ftdi) return count;
            if (count < 2 || (buffer[1] & 0x1e) != 0) throw new IOException("FTDI line error");
            if (count > 2) {
                System.arraycopy(buffer, 2, buffer, 0, count - 2);
                return count - 2;
            }
            timeoutMs = (int) (deadline - SystemClock.elapsedRealtime());
        } while (timeoutMs > 0);
        return 0;
    }

    @Override public void close() {
        connection.releaseInterface(data);
        if (control != null) connection.releaseInterface(control);
        connection.close();
    }
}
