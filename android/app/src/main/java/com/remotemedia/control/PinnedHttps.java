package com.remotemedia.control;

import android.net.Network;

import java.net.URL;
import java.security.MessageDigest;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;

import javax.net.ssl.HostnameVerifier;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

final class PinnedHttps {
    private PinnedHttps() { }

    static HttpsURLConnection open(String host, int port, String fingerprint, String path, Network network) throws Exception {
        byte[] expected = ConnectionSecurity.fingerprintBytes(fingerprint);
        if (expected == null) throw new IllegalArgumentException("Invalid laptop certificate fingerprint.");
        X509TrustManager manager = new X509TrustManager() {
            @Override public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
            @Override public void checkClientTrusted(X509Certificate[] chain, String authType) { }
            @Override public void checkServerTrusted(X509Certificate[] chain, String authType) throws CertificateException {
                if (chain == null || chain.length == 0) throw new CertificateException("Laptop did not present a certificate.");
                try {
                    byte[] actual = MessageDigest.getInstance("SHA-256").digest(chain[0].getEncoded());
                    if (!MessageDigest.isEqual(actual, expected))
                        throw new CertificateException("Laptop certificate changed; find it and pair this phone again.");
                } catch (CertificateException error) {
                    throw error;
                } catch (Exception error) {
                    throw new CertificateException("Could not verify the laptop certificate.", error);
                }
            }
        };
        SSLContext context = SSLContext.getInstance("TLS");
        context.init(null, new TrustManager[]{manager}, new java.security.SecureRandom());
        URL url = new URL("https://" + host + ":" + port + path);
        java.net.URLConnection opened = network == null ? url.openConnection() : network.openConnection(url);
        HttpsURLConnection connection = (HttpsURLConnection) opened;
        connection.setSSLSocketFactory(context.getSocketFactory());
        HostnameVerifier pinOnlyVerifier = (hostname, session) -> true;
        connection.setHostnameVerifier(pinOnlyVerifier);
        connection.setConnectTimeout(5000);
        connection.setReadTimeout(5000);
        return connection;
    }
}
