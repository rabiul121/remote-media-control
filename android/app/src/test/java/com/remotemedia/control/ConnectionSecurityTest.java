package com.remotemedia.control;

import org.junit.Test;

import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class ConnectionSecurityTest {
    @Test public void acceptsOnlyFourToEightAsciiDigits() {
        assertTrue(ConnectionSecurity.isValidPasscode("0000"));
        assertTrue(ConnectionSecurity.isValidPasscode("12345678"));
        assertFalse(ConnectionSecurity.isValidPasscode("123"));
        assertFalse(ConnectionSecurity.isValidPasscode("123456789"));
        assertFalse(ConnectionSecurity.isValidPasscode("１２３４"));
        assertFalse(ConnectionSecurity.isValidPasscode("12a4"));
        assertFalse(ConnectionSecurity.isValidPasscode("1234\n"));
        assertTrue(ConnectionSecurity.isUsableIpv4Address("192.168.1.8"));
        assertFalse(ConnectionSecurity.isUsableIpv4Address("255.255.255.255"));
        assertFalse(ConnectionSecurity.isUsableIpv4Address("127.0.0.1"));
    }

    @Test public void ordersSameSubnetReceiverFirstAndRetainsFallbacks() {
        List<String> ordered = ConnectionSecurity.prioritizeAddresses(
                Arrays.asList("10.0.0.8", "192.168.1.50", "192.168.1.50", "invalid"),
                0x0101a8c0, 0x00ffffff);
        assertEquals(Arrays.asList("192.168.1.50", "10.0.0.8"), ordered);
    }
}
