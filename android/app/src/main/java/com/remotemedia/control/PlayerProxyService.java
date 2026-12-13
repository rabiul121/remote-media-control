package com.remotemedia.control;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.util.Base64;
import android.os.Binder;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.webkit.MimeTypeMap;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import javax.net.ssl.HttpsURLConnection;

public final class PlayerProxyService extends Service {
    static final String EXTRA_HOST = "host";
    static final String EXTRA_PORT = "port";
    static final String EXTRA_FINGERPRINT = "fingerprint";
    static final String EXTRA_CREDENTIAL = "credential";
    static final String EXTRA_FILE_PATH = "filePath";
    private static final String TAG = "RemoteDeckPlayerProxy";
    private static final String CHANNEL_ID = "media_proxy";
    private static final int NOTIFICATION_ID = 18769;
    private static final long IDLE_TIMEOUT_MS = 30 * 60 * 1000L;

    private final IBinder binder = new LocalBinder();
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ExecutorService clients = new ThreadPoolExecutor(
            4, 4, 0, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(8));
    private final AtomicInteger activeClients = new AtomicInteger();
    private volatile long lastActivity;
    private volatile boolean stopping;
    private ServerSocket listener;
    private String receiverHost;
    private int receiverPort;
    private String fingerprint;
    private String credential;
    private String filePath;
    private String accessKey;
    private String contentType;
    private String startupError;

    public final class LocalBinder extends Binder {
        PlayerProxyService getService() { return PlayerProxyService.this; }
    }

    private final Runnable idleCheck = new Runnable() {
        @Override public void run() {
            if (listener == null || stopping) return;
            if (activeClients.get() == 0 && SystemClock.elapsedRealtime() - lastActivity >= IDLE_TIMEOUT_MS) {
                stopProxy();
                stopSelf();
                return;
            }
            handler.postDelayed(this, 60_000L);
        }
    };

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        try {
            startForegroundNow();
            if (listener == null) startProxy(intent);
            return START_NOT_STICKY;
        } catch (Exception error) {
            startupError = error.getMessage() == null ? "Could not start the media proxy." : error.getMessage();
            Log.e(TAG, "Could not start local media proxy", error);
            stopSelf(startId);
            return START_NOT_STICKY;
        }
    }

    private void startForegroundNow() {
        NotificationManager manager = getSystemService(NotificationManager.class);
        if (Build.VERSION.SDK_INT >= 26) {
            manager.createNotificationChannel(new NotificationChannel(
                    CHANNEL_ID, "Open PC files on your phone", NotificationManager.IMPORTANCE_LOW));
        }
        Notification.Builder builder = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CHANNEL_ID) : new Notification.Builder(this);
        Notification notification = builder
                .setSmallIcon(android.R.drawable.ic_media_play)
                .setContentTitle("RemoteDeck file transfer")
                .setContentText("Securely opening a PC file on your phone")
                .setOngoing(true)
                .build();
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        } else {
            startForeground(NOTIFICATION_ID, notification);
        }
    }

    private void startProxy(Intent intent) throws Exception {
        if (intent == null) throw new IllegalArgumentException("No media request was provided.");
        receiverHost = intent.getStringExtra(EXTRA_HOST);
        receiverPort = intent.getIntExtra(EXTRA_PORT, 0);
        fingerprint = intent.getStringExtra(EXTRA_FINGERPRINT);
        credential = intent.getStringExtra(EXTRA_CREDENTIAL);
        filePath = intent.getStringExtra(EXTRA_FILE_PATH);
        if (receiverHost == null || receiverHost.isEmpty() || receiverPort < 1 || receiverPort > 65535 ||
                !ConnectionSecurity.isFingerprint(fingerprint) || credential == null || credential.isEmpty() ||
                filePath == null || filePath.isEmpty()) {
            throw new IllegalArgumentException("The laptop connection or media file is not available.");
        }

        byte[] random = new byte[32];
        new SecureRandom().nextBytes(random);
        accessKey = Base64.encodeToString(random, Base64.URL_SAFE | Base64.NO_WRAP | Base64.NO_PADDING);
        contentType = mediaType(filePath);
        listener = new ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"));
        listener.setSoTimeout(1000);
        lastActivity = SystemClock.elapsedRealtime();
        new Thread(this::acceptClients, "RemoteDeck-media-proxy").start();
        handler.postDelayed(idleCheck, 60_000L);
    }

    private String mediaType(String path) {
        int separator = Math.max(path.lastIndexOf('/'), path.lastIndexOf('\\'));
        String filename = path.substring(separator + 1);
        int dot = filename.lastIndexOf('.');
        if (dot < 0 || dot == filename.length() - 1) return "application/octet-stream";
        String type = MimeTypeMap.getSingleton().getMimeTypeFromExtension(
                filename.substring(dot + 1).toLowerCase(Locale.ROOT));
        return type == null ? "application/octet-stream" : type;
    }

    String getStreamUrl() {
        if (listener == null || listener.isClosed() || accessKey == null)
            throw new IllegalStateException(startupError == null ? "The local media proxy is not ready." : startupError);
        return "http://127.0.0.1:" + listener.getLocalPort() + "/" + accessKey;
    }

    String getContentType() { return contentType; }

    @Override public IBinder onBind(Intent intent) { return binder; }

    private void acceptClients() {
        while (!stopping) {
            try {
                Socket socket = listener.accept();
                lastActivity = SystemClock.elapsedRealtime();
                activeClients.incrementAndGet();
                try {
                    clients.execute(() -> handleClient(socket));
                } catch (RejectedExecutionException error) {
                    activeClients.decrementAndGet();
                    Log.w(TAG, "Local media request limit reached.", error);
                    try { writeSimpleResponse(socket.getOutputStream(), 503, "Service Unavailable"); }
                    catch (IOException writeError) { Log.w(TAG, "Could not return a busy response.", writeError); }
                    try { socket.close(); }
                    catch (IOException closeError) { Log.w(TAG, "Could not close a rejected media request.", closeError); }
                }
            } catch (SocketTimeoutException ignored) {
                // The timeout lets service shutdown interrupt the accept loop.
            } catch (IOException error) {
                if (!stopping) Log.e(TAG, "Local media listener failed.", error);
                break;
            }
        }
    }

    private void handleClient(Socket socket) {
        lastActivity = SystemClock.elapsedRealtime();
        try (Socket client = socket) {
            client.setSoTimeout(30_000);
            InputStream input = client.getInputStream();
            OutputStream output = client.getOutputStream();
            String requestLine = readLine(input, 4096);
            if (requestLine == null) return;
            String[] request = requestLine.split(" ", -1);
            if (request.length != 3 || !("GET".equals(request[0]) || "HEAD".equals(request[0])) ||
                    !("HTTP/1.0".equals(request[2]) || "HTTP/1.1".equals(request[2]))) {
                writeSimpleResponse(output, 400, "Bad Request");
                return;
            }

            Map<String, String> headers = new HashMap<>();
            int headerBytes = 0;
            while (true) {
                String line = readLine(input, 8192);
                if (line == null) {
                    writeSimpleResponse(output, 400, "Bad Request");
                    return;
                }
                headerBytes += line.length() + 2;
                if (headerBytes > 16_384) {
                    writeSimpleResponse(output, 431, "Request Header Fields Too Large");
                    return;
                }
                if (line.isEmpty()) break;
                int colon = line.indexOf(':');
                if (colon < 1) {
                    writeSimpleResponse(output, 400, "Bad Request");
                    return;
                }
                headers.put(line.substring(0, colon).trim().toLowerCase(Locale.ROOT),
                        line.substring(colon + 1).trim());
            }

            String target = request[1];
            int query = target.indexOf('?');
            String requestedPath = query < 0 ? target : target.substring(0, query);
            if (!("/" + accessKey).equals(requestedPath)) {
                writeSimpleResponse(output, 404, "Not Found");
                return;
            }
            String range = headers.get("range");
            if (range != null && (range.length() > 256 || range.indexOf('\r') >= 0 || range.indexOf('\n') >= 0)) {
                writeSimpleResponse(output, 400, "Bad Request");
                return;
            }
            proxyRequest(request[0], range, output);
        } catch (SocketTimeoutException error) {
            Log.w(TAG, "Timed out reading a local media-player request.", error);
        } catch (Exception error) {
            Log.e(TAG, "Could not handle a local media-player request.", error);
        } finally {
            activeClients.decrementAndGet();
            lastActivity = SystemClock.elapsedRealtime();
        }
    }

    private void proxyRequest(String method, String range, OutputStream output) throws Exception {
        String urlPath = "/api/transfer/stream?path=" + URLEncoder.encode(filePath, "UTF-8");
        HttpsURLConnection connection = null;
        boolean responseStarted = false;
        try {
            connection = PinnedHttps.open(receiverHost, receiverPort, fingerprint, urlPath, preferredWifiNetwork());
            connection.setConnectTimeout(10_000);
            connection.setReadTimeout(30_000);
            connection.setRequestMethod(method);
            connection.setRequestProperty("Authorization", "Bearer " + credential);
            connection.setRequestProperty("Accept-Encoding", "identity");
            if (range != null) connection.setRequestProperty("Range", range);
            int status = connection.getResponseCode();
            String reason = safeHeader(connection.getResponseMessage());
            String type = safeHeader(connection.getContentType());
            String length = safeHeader(connection.getHeaderField("Content-Length"));
            String contentRange = safeHeader(connection.getHeaderField("Content-Range"));
            String disposition = safeHeader(connection.getHeaderField("Content-Disposition"));
            String lastModified = safeHeader(connection.getHeaderField("Last-Modified"));

            StringBuilder response = new StringBuilder("HTTP/1.1 ").append(status).append(' ')
                    .append(reason == null || reason.isEmpty() ? "Response" : reason).append("\r\n")
                    .append("Connection: close\r\n")
                    .append("Cache-Control: no-store\r\n")
                    .append("X-Content-Type-Options: nosniff\r\n");
            if (type != null && !"application/octet-stream".equalsIgnoreCase(type))
                response.append("Content-Type: ").append(type).append("\r\n");
            else response.append("Content-Type: ").append(contentType).append("\r\n");
            if (length != null) response.append("Content-Length: ").append(length).append("\r\n");
            if (contentRange != null) response.append("Content-Range: ").append(contentRange).append("\r\n");
            if (disposition != null) response.append("Content-Disposition: ").append(disposition).append("\r\n");
            if (lastModified != null) response.append("Last-Modified: ").append(lastModified).append("\r\n");
            response.append("Accept-Ranges: bytes\r\n\r\n");
            output.write(response.toString().getBytes(StandardCharsets.ISO_8859_1));
            output.flush();
            responseStarted = true;

            if ("GET".equals(method)) {
                InputStream body = status >= 400 ? connection.getErrorStream() : connection.getInputStream();
                if (body != null) {
                    try (InputStream stream = body) {
                        byte[] buffer = new byte[32 * 1024];
                        int count;
                        while ((count = stream.read(buffer)) != -1) {
                            output.write(buffer, 0, count);
                            output.flush();
                        }
                    }
                }
            }
        } catch (Exception error) {
            if (responseStarted) throw error;
            Log.e(TAG, "Could not connect to the paired laptop media endpoint.", error);
            writeSimpleResponse(output, 502, "Bad Gateway");
        } finally {
            if (connection != null) connection.disconnect();
        }
    }

    private Network preferredWifiNetwork() {
        ConnectivityManager connectivity = getSystemService(ConnectivityManager.class);
        if (connectivity == null) return null;
        for (Network network : connectivity.getAllNetworks()) {
            NetworkCapabilities capabilities = connectivity.getNetworkCapabilities(network);
            if (capabilities != null && capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) return network;
        }
        return null;
    }

    private String readLine(InputStream input, int maximumBytes) throws IOException {
        ByteArrayOutputStream line = new ByteArrayOutputStream();
        while (line.size() <= maximumBytes) {
            int value = input.read();
            if (value == -1) return line.size() == 0 ? null : line.toString("ISO-8859-1");
            if (value == '\n') {
                byte[] bytes = line.toByteArray();
                int length = bytes.length > 0 && bytes[bytes.length - 1] == '\r' ? bytes.length - 1 : bytes.length;
                return new String(bytes, 0, length, StandardCharsets.ISO_8859_1);
            }
            line.write(value);
        }
        throw new IOException("Local media request line exceeded its size limit.");
    }

    private String safeHeader(String value) {
        if (value == null) return null;
        StringBuilder safe = new StringBuilder(Math.min(value.length(), 1024));
        for (int i = 0; i < value.length() && safe.length() < 1024; i++) {
            char character = value.charAt(i);
            if (character >= 0x20 && character != 0x7f) safe.append(character);
        }
        return safe.toString();
    }

    private void writeSimpleResponse(OutputStream output, int status, String reason) throws IOException {
        String response = "HTTP/1.1 " + status + " " + reason +
                "\r\nConnection: close\r\nContent-Length: 0\r\n\r\n";
        output.write(response.getBytes(StandardCharsets.ISO_8859_1));
        output.flush();
    }

    @Override public void onDestroy() {
        stopProxy();
        clients.shutdownNow();
        super.onDestroy();
    }

    private void stopProxy() {
        if (stopping) return;
        stopping = true;
        handler.removeCallbacks(idleCheck);
        if (listener != null) {
            try { listener.close(); }
            catch (IOException error) { Log.w(TAG, "Could not close the local media listener.", error); }
        }
        if (Build.VERSION.SDK_INT >= 24) stopForeground(STOP_FOREGROUND_REMOVE);
        else stopForeground(true);
    }
}
