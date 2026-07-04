package com.yourcompany.parentaldns;

import android.content.Intent;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.Network;
import android.net.VpnService;
import android.os.ParcelFileDescriptor;
import android.util.Log;

import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Local VPN-based DNS filter.
 *
 * How it works:
 *  1. We establish a VpnService tunnel but only route known DNS-server
 *     IPs into it (not all traffic) - this is what keeps overhead low.
 *  2. Every UDP/53 packet that arrives in the tunnel is treated as a DNS
 *     query. We forward the raw query bytes to a filtering DNS resolver
 *     (CleanBrowsing Family Filter) which already blocks adult content
 *     server-side - we don't need to maintain our own blocklist.
 *  3. The resolver's response is wrapped back into an IP/UDP packet
 *     addressed to whichever app made the original query, and written
 *     back into the tunnel.
 *
 * KNOWN LIMITATIONS (beta scope - flag these to your dev/QA):
 *  - IPv4 only. IPv6 DNS queries are dropped, not filtered.
 *  - UDP DNS only. DNS-over-TCP (rare, used for large responses/zone
 *    transfers) is not handled.
 *  - DNS-over-HTTPS/TLS (DoH/DoT) bypasses this entirely, since it's not
 *    port-53 traffic. If the device has a Private DNS provider configured
 *    in Settings, queries skip this service. Locking Private DNS requires
 *    Profile/Device Owner (see ProfileLockdown.java).
 *  - If the user enables a *different* VPN app, Android swaps the active
 *    VPN and this service stops intercepting anything. Preventing that
 *    requires DISALLOW_CONFIG_VPN via Profile/Device Owner - this service
 *    alone cannot stop it.
 */
public class DnsFilterVpnService extends VpnService {

    private static final String TAG = "DnsFilterVpn";

    public static final String ACTION_START = "com.yourcompany.parentaldns.action.START";
    public static final String ACTION_STOP = "com.yourcompany.parentaldns.action.STOP";

    // CleanBrowsing "Family Filter" - blocks porn/adult content and enforces
    // SafeSearch on Google/Bing/YouTube at the resolver level.
    // Docs: https://cleanbrowsing.org/filters/
    private static final String UPSTREAM_DNS_PRIMARY = "185.228.168.168";
    private static final String UPSTREAM_DNS_SECONDARY = "185.228.169.168";
    private static final int DNS_PORT = 53;

    private static final String VPN_VIRTUAL_ADDRESS = "10.111.222.1";
    private static final int VPN_PREFIX_LENGTH = 32;
    private static final int MTU = 1500;

    private ParcelFileDescriptor vpnInterface;
    private DatagramSocket upstreamSocket;
    private Thread workerThread;
    private final AtomicBoolean running = new AtomicBoolean(false);

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            stopVpn();
            return START_NOT_STICKY;
        }
        startVpn();
        return START_STICKY;
    }

    private void startVpn() {
        if (running.get()) {
            Log.i(TAG, "VPN already running, ignoring duplicate start request");
            return;
        }
        try {
            Builder builder = new Builder();
            builder.setSession("Parental DNS Filter");
            builder.setMtu(MTU);
            builder.addAddress(VPN_VIRTUAL_ADDRESS, VPN_PREFIX_LENGTH);

            // Advertise ourselves as "the" DNS server so apps that ask the
            // system for the current resolver get pointed at us.
            builder.addDnsServer(VPN_VIRTUAL_ADDRESS);

            // Route only DNS-server IPs into the tunnel. Everything else
            // (actual web/app traffic) continues to flow normally outside
            // the VPN, which is why this doesn't meaningfully slow the
            // device down the way a full traffic-proxying VPN would.
            for (String dnsIp : collectDnsServerIpsToIntercept()) {
                try {
                    builder.addRoute(dnsIp, 32);
                } catch (IllegalArgumentException e) {
                    Log.w(TAG, "Could not add route for " + dnsIp, e);
                }
            }

            vpnInterface = builder.establish();
            if (vpnInterface == null) {
                // Happens if VPN permission hasn't been granted yet (or was
                // revoked). The app must call VpnService.prepare() first.
                Log.e(TAG, "VPN permission not granted - cannot establish interface");
                return;
            }

            running.set(true);
            workerThread = new Thread(this::runPacketLoop, "dns-filter-worker");
            workerThread.start();
            Log.i(TAG, "DNS filter VPN started");
        } catch (Exception e) {
            Log.e(TAG, "Failed to start VPN", e);
            stopVpn();
        }
    }

    /** Common public DNS IPs apps hardcode, plus whatever the active network actually uses. */
    private List<String> collectDnsServerIpsToIntercept() {
        List<String> ips = new ArrayList<>();
        ips.add("8.8.8.8");
        ips.add("8.8.4.4");
        ips.add("1.1.1.1");
        ips.add("1.0.0.1");
        ips.add("9.9.9.9");
        ips.add("9.9.9.10");

        try {
            ConnectivityManager cm = (ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE);
            if (cm != null) {
                Network active = cm.getActiveNetwork();
                if (active != null) {
                    LinkProperties props = cm.getLinkProperties(active);
                    if (props != null) {
                        for (InetAddress addr : props.getDnsServers()) {
                            String ip = addr.getHostAddress();
                            if (ip != null && ip.contains(".") && !ips.contains(ip)) {
                                ips.add(ip); // IPv4 only for this beta
                            }
                        }
                    }
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "Could not read active network DNS servers", e);
        }
        return ips;
    }

    private void stopVpn() {
        running.set(false);
        if (workerThread != null) {
            workerThread.interrupt();
            workerThread = null;
        }
        try {
            if (upstreamSocket != null) {
                upstreamSocket.close();
                upstreamSocket = null;
            }
        } catch (Exception ignored) {
        }
        try {
            if (vpnInterface != null) {
                vpnInterface.close();
                vpnInterface = null;
            }
        } catch (IOException ignored) {
        }
        Log.i(TAG, "DNS filter VPN stopped");
        stopSelf();
    }

    @Override
    public void onRevoke() {
        // Called by the system when VPN permission is revoked - e.g. the
        // user enabled a different VPN app, or disabled this one from
        // Settings. This is exactly the bypass case that needs Profile/
        // Device Owner's DISALLOW_CONFIG_VPN restriction to actually block;
        // this service has no way to stop the revoke itself.
        Log.w(TAG, "VPN permission revoked by system or user");
        stopVpn();
        super.onRevoke();
    }

    private void runPacketLoop() {
        try {
            upstreamSocket = new DatagramSocket();
            protect(upstreamSocket); // critical - prevents our own query from looping back into the tun

            FileInputStream in = new FileInputStream(vpnInterface.getFileDescriptor());
            FileOutputStream out = new FileOutputStream(vpnInterface.getFileDescriptor());
            byte[] buffer = new byte[MTU];

            while (running.get()) {
                int length = in.read(buffer);
                if (length <= 0) continue;
                handleIpPacket(buffer, length, out);
            }
        } catch (Exception e) {
            if (running.get()) {
                Log.e(TAG, "Packet loop terminated unexpectedly", e);
            }
        }
    }

    /**
     * Parses a raw IPv4 packet read from the TUN device. If it's a UDP/53
     * (DNS) packet, relays the query to the upstream filtering resolver and
     * writes the response back into the tunnel, addressed to the original
     * requester. Everything else is dropped (we only routed DNS-server IPs
     * into the tun, so little else should arrive here).
     */
    private void handleIpPacket(byte[] data, int length, FileOutputStream tunOut) {
        if (length < 20) return; // shorter than a minimum IPv4 header

        int version = (data[0] >> 4) & 0xF;
        if (version != 4) return; // IPv6 not handled in this beta

        int ihl = (data[0] & 0xF) * 4;
        int protocol = data[9] & 0xFF;
        if (protocol != 17) return; // not UDP

        if (length < ihl + 8) return;

        int udpSrcPort = ((data[ihl] & 0xFF) << 8) | (data[ihl + 1] & 0xFF);
        int udpDstPort = ((data[ihl + 2] & 0xFF) << 8) | (data[ihl + 3] & 0xFF);
        if (udpDstPort != DNS_PORT) return; // not a DNS query

        int udpLength = ((data[ihl + 4] & 0xFF) << 8) | (data[ihl + 5] & 0xFF);
        int dnsPayloadOffset = ihl + 8;
        int dnsPayloadLength = udpLength - 8;
        if (dnsPayloadLength <= 0 || dnsPayloadOffset + dnsPayloadLength > length) return;

        byte[] dnsQuery = new byte[dnsPayloadLength];
        System.arraycopy(data, dnsPayloadOffset, dnsQuery, 0, dnsPayloadLength);

        byte[] srcIp = new byte[]{data[12], data[13], data[14], data[15]};
        byte[] dstIp = new byte[]{data[16], data[17], data[18], data[19]};

        // NOTE: this does the upstream round-trip synchronously on the tun
        // read thread. Fine for a beta; for production, hand this off to a
        // small executor pool keyed by (srcIp, srcPort, dnsQueryId) so a
        // slow upstream reply can't stall other apps' queries.
        try {
            byte[] response = forwardToUpstream(dnsQuery);
            if (response != null) {
                byte[] replyPacket = buildUdpReplyPacket(dstIp, srcIp, DNS_PORT, udpSrcPort, response);
                tunOut.write(replyPacket);
            }
        } catch (IOException e) {
            Log.w(TAG, "Failed to relay DNS query", e);
        }
    }

    private byte[] forwardToUpstream(byte[] dnsQuery) throws IOException {
        InetAddress upstream;
        try {
            upstream = InetAddress.getByName(UPSTREAM_DNS_PRIMARY);
        } catch (Exception e) {
            upstream = InetAddress.getByName(UPSTREAM_DNS_SECONDARY);
        }

        DatagramPacket request = new DatagramPacket(dnsQuery, dnsQuery.length, upstream, DNS_PORT);
        upstreamSocket.send(request);

        byte[] buffer = new byte[512];
        DatagramPacket response = new DatagramPacket(buffer, buffer.length);
        upstreamSocket.setSoTimeout(5000);
        upstreamSocket.receive(response);

        byte[] result = new byte[response.getLength()];
        System.arraycopy(buffer, 0, result, 0, response.getLength());
        return result;
    }

    /** Builds a raw IPv4 + UDP packet wrapping the given DNS response payload. */
    private byte[] buildUdpReplyPacket(byte[] srcIp, byte[] dstIp, int srcPort, int dstPort, byte[] payload) {
        int udpLength = 8 + payload.length;
        int totalLength = 20 + udpLength;
        byte[] packet = new byte[totalLength];

        // --- IPv4 header ---
        packet[0] = (byte) 0x45; // version 4, header length 5 words (20 bytes)
        packet[1] = 0;
        packet[2] = (byte) (totalLength >> 8);
        packet[3] = (byte) totalLength;
        packet[4] = 0;
        packet[5] = 0; // identification
        packet[6] = 0x40;
        packet[7] = 0; // flags: don't fragment
        packet[8] = 64; // TTL
        packet[9] = 17; // protocol: UDP
        packet[10] = 0;
        packet[11] = 0; // checksum placeholder, filled below
        System.arraycopy(srcIp, 0, packet, 12, 4);
        System.arraycopy(dstIp, 0, packet, 16, 4);

        int ipChecksum = computeChecksum(packet, 0, 20);
        packet[10] = (byte) (ipChecksum >> 8);
        packet[11] = (byte) ipChecksum;

        // --- UDP header ---
        int o = 20;
        packet[o] = (byte) (srcPort >> 8);
        packet[o + 1] = (byte) srcPort;
        packet[o + 2] = (byte) (dstPort >> 8);
        packet[o + 3] = (byte) dstPort;
        packet[o + 4] = (byte) (udpLength >> 8);
        packet[o + 5] = (byte) udpLength;
        packet[o + 6] = 0;
        packet[o + 7] = 0; // UDP checksum 0 = not computed; valid for IPv4

        System.arraycopy(payload, 0, packet, o + 8, payload.length);
        return packet;
    }

    private int computeChecksum(byte[] buf, int offset, int length) {
        int sum = 0;
        for (int i = offset; i < offset + length; i += 2) {
            int word = (buf[i] & 0xFF) << 8;
            if (i + 1 < offset + length) word |= (buf[i + 1] & 0xFF);
            sum += word;
        }
        while ((sum >> 16) != 0) {
            sum = (sum & 0xFFFF) + (sum >> 16);
        }
        return ~sum & 0xFFFF;
    }
}
