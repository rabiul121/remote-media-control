package com.remotemedia.control;

import java.net.InetAddress;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

final class ConnectionSecurity {
    private ConnectionSecurity() { }

    static boolean isValidPasscode(String value) {
        if (value == null || value.length() < 4 || value.length() > 8) return false;
        for (int i = 0; i < value.length(); i++) {
            char character = value.charAt(i);
            if (character < '0' || character > '9') return false;
        }
        return true;
    }

    static boolean isIpv4Address(String value) {
        if (value == null) return false;
        String[] parts = value.split("\\.", -1);
        if (parts.length != 4) return false;
        for (String part : parts) {
            if (part.isEmpty() || part.length() > 3) return false;
            int octet = 0;
            for (int i = 0; i < part.length(); i++) {
                char character = part.charAt(i);
                if (character < '0' || character > '9') return false;
                octet = octet * 10 + character - '0';
            }
            if (octet > 255 || (part.length() > 1 && part.charAt(0) == '0')) return false;
        }
        return true;
    }

    static boolean isUsableIpv4Address(String value) {
        if (!isIpv4Address(value)) return false;
        String[] parts = value.split("\\.");
        int first = Integer.parseInt(parts[0]);
        return first != 0 && first != 127 && first < 224 && !value.equals("255.255.255.255");
    }

    static boolean isFingerprint(String value) {
        if (value == null || value.length() != 64) return false;
        for (int i = 0; i < value.length(); i++) {
            char character = value.charAt(i);
            if (!((character >= '0' && character <= '9') ||
                    (character >= 'a' && character <= 'f') ||
                    (character >= 'A' && character <= 'F'))) return false;
        }
        return true;
    }

    static byte[] fingerprintBytes(String value) {
        if (!isFingerprint(value)) return null;
        byte[] bytes = new byte[32];
        for (int i = 0; i < bytes.length; i++)
            bytes[i] = (byte) Integer.parseInt(value.substring(i * 2, i * 2 + 2), 16);
        return bytes;
    }

    static List<String> prioritizeAddresses(List<String> hosts, int wifiAddress, int netmask) {
        LinkedHashSet<String> unique = new LinkedHashSet<>();
        for (String host : hosts) if (isIpv4Address(host)) unique.add(host);
        ArrayList<String> result = new ArrayList<>(unique);
        if (wifiAddress == 0 || netmask == 0) return result;
        result.sort((left, right) -> Boolean.compare(!sameSubnet(left, wifiAddress, netmask), !sameSubnet(right, wifiAddress, netmask)));
        return result;
    }

    private static boolean sameSubnet(String host, int wifiAddress, int netmask) {
        try {
            byte[] address = InetAddress.getByName(host).getAddress();
            if (address.length != 4) return false;
            int candidate = (address[0] & 255) | ((address[1] & 255) << 8) |
                    ((address[2] & 255) << 16) | ((address[3] & 255) << 24);
            return (candidate & netmask) == (wifiAddress & netmask);
        } catch (Exception error) {
            return false;
        }
    }
}
