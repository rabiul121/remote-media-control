package com.remotemedia.control;

import androidx.activity.ComponentActivity;

import android.content.ComponentName;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.ConnectivityManager;
import android.net.DhcpInfo;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.net.wifi.WifiManager;
import android.os.Bundle;
import android.os.IBinder;
import android.text.InputFilter;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.webkit.SslErrorHandler;
import android.webkit.JavascriptInterface;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import android.provider.OpenableColumns;
import android.provider.DocumentsContract;
import android.webkit.MimeTypeMap;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.FilterInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.net.ssl.HttpsURLConnection;

public class MainActivity extends ComponentActivity {
    private static final int BG = Color.rgb(11, 13, 19), PANEL = Color.rgb(20, 24, 35);
    private static final int TEXT = Color.rgb(240, 242, 250), MUTED = Color.rgb(153, 161, 179);
    private static final int LIME = Color.rgb(201, 243, 107), RED = Color.rgb(255, 138, 114);
    private static final String KEY_HOST = "host";
    private static final String KEY_PORT = "port";
    private static final String KEY_FINGERPRINT = "fingerprint";
    private static final String KEY_TOKEN = "token_encrypted";
    private static final String KEY_OLD_TOKEN = "pairToken";
    private static final String KEY_ALIAS = "remote_deck_pairing_key";
    private static final String KEY_MOBILE_SHARE_URI = "mobile_share_uri";
    private static final String KEY_MOBILE_SHARE_LABEL = "mobile_share_label";
    private static final String KEY_MOBILE_SHARE_READ = "mobile_share_read";
    private static final String KEY_MOBILE_SHARE_WRITE = "mobile_share_write";
    private static final int DISCOVERY_PORT = 18768;
    private static final int REQUEST_UPLOAD_FILE = 2101;
    private static final int REQUEST_SAVE_FILE = 2102;
    private static final int REQUEST_MOBILE_SHARE_FOLDER = 2103;
    private static final int REQUEST_UPLOAD_FOLDER = 2104;
    private static final String DISCOVERY_REQUEST = "remote-media-control-discovery-v1";
    private static final String DISCOVERY_TYPE = "remote-media-control-discovery";
    private static final int DISCOVERY_VERSION = 1;
    private static final long DISCOVERY_DURATION_MS = 3000;
    private static final long DISCOVERY_INTERVAL_MS = 500;

    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private SharedPreferences prefs;
    private EditText passcodeInput;
    private TextView homeStatus;
    private Button connectButton;
    private WebView web;
    private LinearLayout root;
    private FrameLayout webFrame;
    private LinearLayout waitCard;
    private TextView waitTitle, waitMessage;
    private String connectedUrl = "";
    private String connectedFingerprint = "";
    private int connectedPort;
    private List<String> fallbackHosts = new ArrayList<>();
    private String selectedFingerprint = "";
    private boolean loadFailed;
    private boolean busy;
    private boolean discoveryInProgress;
    private List<DiscoveredReceiver> discoveredReceivers = new ArrayList<>();
    private String pendingUploadDestination;
    private String pendingUploadFolderDestination;
    private String pendingDownloadPath;
    private String lastUploadDestination;
    private volatile boolean transferCancelRequested;
    private volatile HttpsURLConnection activeTransferConnection;
    private final List<Uri> failedUploadUris = new ArrayList<>();
    private PlayerProxyService playerProxy;
    private boolean playerServiceBound;
    private boolean externalPlayerPending;
    private boolean externalPlayerLaunched;
    private boolean externalPlayerPaused;

    private final ServiceConnection playerProxyConnection = new ServiceConnection() {
        @Override public void onServiceConnected(ComponentName name, IBinder service) {
            playerProxy = ((PlayerProxyService.LocalBinder) service).getService();
            launchExternalPlayer();
        }

        @Override public void onServiceDisconnected(ComponentName name) {
            playerProxy = null;
            if (externalPlayerPending) {
                externalPlayerPending = false;
                notifyTransferStatus("The secure media stream stopped before the player opened.");
            }
        }
    };

    private static final class DiscoveredReceiver {
        final List<String> hosts;
        final int port;
        final String fingerprint;

        DiscoveredReceiver(List<String> hosts, int port, String fingerprint) {
            this.hosts = hosts;
            this.port = port;
            this.fingerprint = fingerprint;
        }

        String displayHost() { return hosts.isEmpty() ? "" : hosts.get(0); }
    }

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        prefs = getPreferences(MODE_PRIVATE);
        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(BG);
        String token = readStoredToken();
        String host = prefs.getString(KEY_HOST, "");
        String fingerprint = prefs.getString(KEY_FINGERPRINT, "");
        int port = prefs.getInt(KEY_PORT, 8765);
        if (!token.isEmpty() && ConnectionSecurity.isIpv4Address(host) &&
                ConnectionSecurity.isFingerprint(fingerprint) && port > 0 && port <= 65535) {
            connect(host, port, fingerprint, token, java.util.Collections.singletonList(host));
            discoverReceivers();
        } else {
            showConnect();
            discoverReceivers();
        }
    }

    @Override protected void onPause() {
        if (externalPlayerLaunched) externalPlayerPaused = true;
        super.onPause();
    }

    @Override protected void onResume() {
        super.onResume();
        if (externalPlayerPaused && externalPlayerLaunched) {
            externalPlayerPaused = false;
            externalPlayerLaunched = false;
            stopPlayerProxy();
        }
    }

    private GradientDrawable shape(int color, int stroke, int radius) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(color);
        drawable.setCornerRadius(dp(radius));
        if (stroke != 0) drawable.setStroke(dp(1), stroke);
        return drawable;
    }

    private int dp(float value) {
        return (int) (value * getResources().getDisplayMetrics().density + .5f);
    }

    private void applySystemInsets(View view, int baseTop, int baseBottom) {
        int baseLeft = view.getPaddingLeft();
        int baseRight = view.getPaddingRight();
        view.setOnApplyWindowInsetsListener((target, insets) -> {
            target.setPadding(
                    baseLeft + insets.getSystemWindowInsetLeft(),
                    baseTop + insets.getSystemWindowInsetTop(),
                    baseRight + insets.getSystemWindowInsetRight(),
                    baseBottom + insets.getSystemWindowInsetBottom());
            return insets;
        });
        view.requestApplyInsets();
    }

    private TextView text(String value, int size, int color, boolean bold) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(size);
        view.setTextColor(color);
        view.setTypeface(Typeface.create("sans-serif", bold ? Typeface.BOLD : Typeface.NORMAL));
        return view;
    }

    private LinearLayout column() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    private LinearLayout.LayoutParams params(int width, int height) {
        return new LinearLayout.LayoutParams(width, height);
    }

    private void showConnect() {
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        root = column();
        root.setBackgroundColor(BG);
        root.setPadding(dp(25), dp(32), dp(25), dp(24));
        scroll.addView(root);
        setContentView(scroll);
        applySystemInsets(root, dp(32), dp(24));

        root.addView(text("◉   REMOTE / DECK", 13, LIME, true));
        TextView title = text("Your listening,\nwithin reach.", 34, TEXT, true);
        title.setLineSpacing(dp(1), 1f);
        LinearLayout.LayoutParams titleParams = params(-1, -2);
        titleParams.topMargin = dp(45);
        root.addView(title, titleParams);
        TextView description = text(
                "Find your Windows laptop on this Wi-Fi, select it, then enter the passcode set on the laptop.",
                15, MUTED, false);
        description.setLineSpacing(dp(5), 1f);
        LinearLayout.LayoutParams descriptionParams = params(-1, -2);
        descriptionParams.topMargin = dp(15);
        root.addView(description, descriptionParams);

        Button search = button("Find laptops", false);
        LinearLayout.LayoutParams searchParams = params(-1, dp(50));
        searchParams.topMargin = dp(25);
        root.addView(search, searchParams);
        search.setOnClickListener(view -> discoverReceivers());

        homeStatus = text("Searching this Wi-Fi network…", 13, MUTED, false);
        homeStatus.setLineSpacing(dp(3), 1f);
        LinearLayout.LayoutParams statusParams = params(-1, -2);
        statusParams.topMargin = dp(12);
        root.addView(homeStatus, statusParams);

        renderReceiverChoices();

        TextView label = text("LAPTOP PASSCODE", 10, MUTED, true);
        label.setLetterSpacing(.1f);
        LinearLayout.LayoutParams labelParams = params(-1, -2);
        labelParams.topMargin = dp(20);
        root.addView(label, labelParams);
        passcodeInput = new EditText(this);
        passcodeInput.setSingleLine(true);
        passcodeInput.setTextSize(16);
        passcodeInput.setTextColor(TEXT);
        passcodeInput.setHintTextColor(Color.rgb(91, 99, 116));
        passcodeInput.setHint("4–8 digits");
        passcodeInput.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD);
        passcodeInput.setFilters(new InputFilter[]{new InputFilter.LengthFilter(9)});
        passcodeInput.setPadding(dp(13), 0, dp(11), 0);
        passcodeInput.setBackground(shape(PANEL, Color.rgb(42, 48, 64), 11));
        root.addView(passcodeInput, params(-1, dp(52)));
        passcodeInput.setImeOptions(EditorInfo.IME_ACTION_GO);
        passcodeInput.setOnEditorActionListener((view, action, event) -> {
            if (action == EditorInfo.IME_ACTION_GO) {
                connectSelected();
                return true;
            }
            return false;
        });

        connectButton = button("Connect", true);
        LinearLayout.LayoutParams connectParams = params(-1, dp(53));
        connectParams.topMargin = dp(10);
        root.addView(connectButton, connectParams);
        connectButton.setOnClickListener(view -> connectSelected());

        TextView footer = text("CONNECT ONLY ON A PRIVATE, TRUSTED WI-FI NETWORK", 10, Color.rgb(103, 111, 129), false);
        footer.setLetterSpacing(.04f);
        LinearLayout.LayoutParams footerParams = params(-1, -2);
        footerParams.topMargin = dp(22);
        root.addView(footer, footerParams);
    }

    private Button button(String label, boolean primary) {
        Button button = new Button(this);
        button.setText(label);
        button.setTextSize(14);
        button.setAllCaps(false);
        button.setTextColor(primary ? Color.rgb(19, 24, 11) : TEXT);
        button.setTypeface(null, primary ? Typeface.BOLD : Typeface.NORMAL);
        button.setBackground(shape(primary ? LIME : PANEL, primary ? 0 : Color.rgb(42, 48, 64), 12));
        return button;
    }

    private void renderReceiverChoices() {
        if (root == null || homeStatus == null) return;
        for (int i = root.getChildCount() - 1; i >= 0; i--) {
            View child = root.getChildAt(i);
            if ("receiver-choice".equals(child.getTag())) root.removeViewAt(i);
        }
        for (DiscoveredReceiver receiver : discoveredReceivers) {
            boolean selected = receiver.fingerprint.equals(selectedFingerprint);
            Button choice = button((selected ? "✓  " : "") + "Laptop  ·  " + receiver.displayHost(), false);
            choice.setTag("receiver-choice");
            LinearLayout.LayoutParams choiceParams = params(-1, dp(48));
            choiceParams.topMargin = dp(6);
            root.addView(choice, Math.min(3, root.getChildCount()), choiceParams);
            choice.setOnClickListener(view -> {
                selectedFingerprint = receiver.fingerprint;
                renderReceiverChoices();
            });
        }
    }

    private void setHomeStatus(String message, int color) {
        if (homeStatus != null) {
            homeStatus.setText(message);
            homeStatus.setTextColor(color);
        }
    }

    private void connectSelected() {
        if (busy) return;
        DiscoveredReceiver receiver = null;
        for (DiscoveredReceiver candidate : discoveredReceivers) {
            if (candidate.fingerprint.equals(selectedFingerprint)) {
                receiver = candidate;
                break;
            }
        }
        if (receiver == null && discoveredReceivers.size() == 1) receiver = discoveredReceivers.get(0);
        if (receiver == null) {
            setHomeStatus("Find and select your laptop first.", RED);
            return;
        }
        String passcode = passcodeInput.getText().toString();
        if (!ConnectionSecurity.isValidPasscode(passcode)) {
            setHomeStatus("Enter 4 to 8 ASCII digits.", RED);
            return;
        }
        pair(receiver, passcode);
    }

    private void pair(DiscoveredReceiver receiver, String passcode) {
        setBusy(true);
        setHomeStatus("Connecting securely to the laptop…", MUTED);
        Network wifiNetwork = preferredWifiNetwork();
        executor.execute(() -> {
            String savedHost = null;
            String savedToken = null;
            String errorMessage = "Could not reach the laptop. Check Wi-Fi and Windows Firewall.";
            for (String candidateHost : receiver.hosts) {
                javax.net.ssl.HttpsURLConnection connection = null;
                boolean responseReceived = false;
                try {
                    connection = PinnedHttps.open(candidateHost, receiver.port, receiver.fingerprint, "/api/pair", wifiNetwork);
                    connection.setRequestMethod("POST");
                    connection.setDoOutput(true);
                    connection.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                    byte[] body = new JSONObject().put("passcode", passcode).toString().getBytes(StandardCharsets.UTF_8);
                    try (OutputStream output = connection.getOutputStream()) {
                        output.write(body);
                    }
                    int status = connection.getResponseCode();
                    responseReceived = true;
                    String responseText = readResponse(connection, status);
                    JSONObject response = new JSONObject(responseText);
                    if (status < 200 || status >= 300) {
                        errorMessage = response.optString("error", "Pairing was rejected.");
                        break;
                    }
                    savedToken = response.optString("token", "");
                    if (savedToken.isEmpty()) throw new IllegalStateException("The laptop did not return a pairing credential.");
                    savedHost = candidateHost;
                    break;
                } catch (Exception error) {
                    errorMessage = error.getMessage() == null ? errorMessage : error.getMessage();
                    if (responseReceived) break;
                } finally {
                    if (connection != null) connection.disconnect();
                }
            }
            final String resultHost = savedHost;
            final String resultToken = savedToken;
            final String resultError = errorMessage;
            runOnUiThread(() -> {
                setBusy(false);
                if (resultHost == null) {
                    setHomeStatus(resultError, RED);
                    return;
                }
                try {
                    saveCredential(resultHost, receiver.port, receiver.fingerprint, resultToken);
                } catch (RuntimeException error) {
                    setHomeStatus(error.getMessage(), RED);
                    return;
                }
                connect(resultHost, receiver.port, receiver.fingerprint, resultToken, receiver.hosts);
            });
        });
    }

    private void discoverReceivers() {
        if (discoveryInProgress || isFinishing()) return;
        discoveryInProgress = true;
        if (homeStatus != null) setHomeStatus("Searching this Wi-Fi network…", MUTED);
        if (connectButton != null) connectButton.setEnabled(false);
        Network wifiNetwork = preferredWifiNetwork();
        executor.execute(() -> {
            LinkedHashSet<String> destinations = new LinkedHashSet<>();
            destinations.add("255.255.255.255");
            WifiManager wifi = (WifiManager) getApplicationContext().getSystemService(WIFI_SERVICE);
            DhcpInfo dhcp = wifi == null ? null : wifi.getDhcpInfo();
            if (dhcp != null && dhcp.ipAddress != 0 && dhcp.netmask != 0) {
                int broadcast = dhcp.ipAddress | ~dhcp.netmask;
                byte[] octets = new byte[4];
                for (int i = 0; i < octets.length; i++) octets[i] = (byte) (broadcast >>> (i * 8));
                try { destinations.add(InetAddress.getByAddress(octets).getHostAddress()); }
                catch (Exception ignored) { }
            }
            List<DiscoveredReceiver> receivers = new ArrayList<>();
            String discoveryError = null;
            WifiManager.MulticastLock multicastLock = null;
            try {
                if (wifi != null) {
                    multicastLock = wifi.createMulticastLock("RemoteDeckDiscovery");
                    multicastLock.setReferenceCounted(false);
                    multicastLock.acquire();
                }
                try (DatagramSocket socket = new DatagramSocket()) {
                    if (wifiNetwork != null) wifiNetwork.bindSocket(socket);
                    socket.setBroadcast(true);
                    socket.setSoTimeout(200);
                    byte[] request = DISCOVERY_REQUEST.getBytes(StandardCharsets.UTF_8);
                    long deadline = android.os.SystemClock.elapsedRealtime() + DISCOVERY_DURATION_MS;
                    long nextRequest = 0;
                    while (android.os.SystemClock.elapsedRealtime() < deadline) {
                        long now = android.os.SystemClock.elapsedRealtime();
                        if (now >= nextRequest) {
                            for (String destination : destinations) {
                                InetAddress address = InetAddress.getByName(destination);
                                socket.send(new DatagramPacket(request, request.length, address, DISCOVERY_PORT));
                            }
                            nextRequest = now + DISCOVERY_INTERVAL_MS;
                        }
                        DatagramPacket packet = new DatagramPacket(new byte[1024], 1024);
                        try {
                            socket.receive(packet);
                            DiscoveredReceiver receiver = parseDiscoveryResponse(packet, dhcp);
                            if (receiver != null) mergeReceiver(receivers, receiver);
                        } catch (SocketTimeoutException ignored) { }
                    }
                }
            } catch (Exception error) {
                discoveryError = error.getMessage() == null ? "Check Wi-Fi and local network access." : error.getMessage();
            } finally {
                if (multicastLock != null && multicastLock.isHeld()) multicastLock.release();
            }
            final String error = discoveryError;
            runOnUiThread(() -> {
                discoveryInProgress = false;
                discoveredReceivers = receivers;
                if (!connectedFingerprint.isEmpty()) {
                    for (DiscoveredReceiver receiver : receivers) {
                        if (receiver.fingerprint.equals(connectedFingerprint)) {
                            String currentHost = prefs.getString(KEY_HOST, "");
                            fallbackHosts = new ArrayList<>();
                            for (String candidate : receiver.hosts)
                                if (!candidate.equals(currentHost)) fallbackHosts.add(candidate);
                            break;
                        }
                    }
                }
                boolean selectionStillAvailable = false;
                for (DiscoveredReceiver receiver : receivers)
                    if (receiver.fingerprint.equals(selectedFingerprint)) selectionStillAvailable = true;
                if (selectedFingerprint.isEmpty() || !selectionStillAvailable) {
                    selectedFingerprint = receivers.size() == 1 ? receivers.get(0).fingerprint : "";
                }
                if (homeStatus != null) {
                    if (error != null) setHomeStatus("Network search failed: " + error, RED);
                    else if (receivers.isEmpty()) setHomeStatus("No laptop found. Check the same Wi-Fi and private-network firewall access.", MUTED);
                    else if (receivers.size() == 1) setHomeStatus("Laptop found. Enter its 4–8 digit passcode.", MUTED);
                    else setHomeStatus(receivers.size() + " laptops found. Select yours and enter its passcode.", MUTED);
                }
                if (connectButton != null) connectButton.setEnabled(true);
                renderReceiverChoices();
                if (loadFailed && web != null && !isFinishing()) loadNextAddress();
            });
        });
    }

    private void mergeReceiver(List<DiscoveredReceiver> receivers, DiscoveredReceiver incoming) {
        for (int i = 0; i < receivers.size(); i++) {
            DiscoveredReceiver previous = receivers.get(i);
            if (previous.fingerprint.equals(incoming.fingerprint)) {
                LinkedHashSet<String> hosts = new LinkedHashSet<>(previous.hosts);
                hosts.addAll(incoming.hosts);
                WifiManager wifi = (WifiManager) getApplicationContext().getSystemService(WIFI_SERVICE);
                DhcpInfo dhcp = wifi == null ? null : wifi.getDhcpInfo();
                List<String> ordered = ConnectionSecurity.prioritizeAddresses(new ArrayList<>(hosts),
                        dhcp == null ? 0 : dhcp.ipAddress, dhcp == null ? 0 : dhcp.netmask);
                receivers.set(i, new DiscoveredReceiver(ordered, incoming.port, incoming.fingerprint));
                return;
            }
        }
        receivers.add(incoming);
    }

    private DiscoveredReceiver parseDiscoveryResponse(DatagramPacket packet, DhcpInfo dhcp) {
        if (packet.getPort() != DISCOVERY_PORT) return null;
        String sender = packet.getAddress().getHostAddress();
        if (!ConnectionSecurity.isUsableIpv4Address(sender)) return null;
        try {
            JSONObject response = new JSONObject(new String(packet.getData(), packet.getOffset(), packet.getLength(), StandardCharsets.UTF_8));
            int port = response.optInt("port");
            String fingerprint = response.optString("fingerprint", "").toLowerCase();
            if (!DISCOVERY_TYPE.equals(response.optString("type")) ||
                    response.optInt("version") != DISCOVERY_VERSION ||
                    port < 1 || port > 65535 || !ConnectionSecurity.isFingerprint(fingerprint)) return null;
            Set<String> hosts = new LinkedHashSet<>();
            hosts.add(sender);
            JSONArray advertised = response.optJSONArray("hosts");
            if (advertised != null) {
                for (int i = 0; i < Math.min(advertised.length(), 16); i++) {
                    String host = advertised.optString(i);
                    if (ConnectionSecurity.isUsableIpv4Address(host)) hosts.add(host);
                }
            }
            List<String> ordered = ConnectionSecurity.prioritizeAddresses(new ArrayList<>(hosts),
                    dhcp == null ? 0 : dhcp.ipAddress, dhcp == null ? 0 : dhcp.netmask);
            return new DiscoveredReceiver(ordered, port, fingerprint);
        } catch (Exception ignored) {
            return null;
        }
    }

    private Network preferredWifiNetwork() {
        ConnectivityManager connectivity = (ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE);
        if (connectivity == null) return null;
        for (Network network : connectivity.getAllNetworks()) {
            NetworkCapabilities capabilities = connectivity.getNetworkCapabilities(network);
            if (capabilities != null && capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) return network;
        }
        return null;
    }

    private String readResponse(javax.net.ssl.HttpsURLConnection connection, int status) throws Exception {
        InputStream stream = status >= 200 && status < 300 ? connection.getInputStream() : connection.getErrorStream();
        if (stream == null) return "{}";
        try (InputStream input = stream; java.io.ByteArrayOutputStream output = new java.io.ByteArrayOutputStream()) {
            byte[] buffer = new byte[2048];
            int read;
            while ((read = input.read(buffer)) != -1) output.write(buffer, 0, read);
            return output.toString(StandardCharsets.UTF_8.name());
        }
    }

    private void saveCredential(String host, int port, String fingerprint, String token) {
        boolean saved = prefs.edit().putString(KEY_HOST, host).putInt(KEY_PORT, port)
                .putString(KEY_FINGERPRINT, fingerprint)
                .putString(KEY_TOKEN, encryptSecret(token))
                .remove(KEY_OLD_TOKEN).commit();
        if (!saved) throw new IllegalStateException("Could not save this phone's secure pairing credential.");
    }

    private String readStoredToken() {
        String encrypted = prefs.getString(KEY_TOKEN, "");
        if (encrypted != null && !encrypted.isEmpty()) {
            try { return decryptSecret(encrypted); }
            catch (Exception error) {
                prefs.edit().remove(KEY_TOKEN).apply();
                return "";
            }
        }
        String oldToken = prefs.getString(KEY_OLD_TOKEN, "");
        if (oldToken == null || oldToken.isEmpty()) return "";
        try {
            boolean saved = prefs.edit().putString(KEY_TOKEN, encryptSecret(oldToken)).remove(KEY_OLD_TOKEN).commit();
            if (!saved) {
                prefs.edit().remove(KEY_OLD_TOKEN).apply();
                return "";
            }
            return oldToken;
        } catch (Exception error) {
            prefs.edit().remove(KEY_OLD_TOKEN).apply();
            return "";
        }
    }

    private SecretKey secretKey() throws Exception {
        KeyStore keyStore = KeyStore.getInstance("AndroidKeyStore");
        keyStore.load(null);
        SecretKey existing = (SecretKey) keyStore.getKey(KEY_ALIAS, null);
        if (existing != null) return existing;
        KeyGenerator generator = KeyGenerator.getInstance("AES", "AndroidKeyStore");
        generator.init(new android.security.keystore.KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                android.security.keystore.KeyProperties.PURPOSE_ENCRYPT | android.security.keystore.KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(android.security.keystore.KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(android.security.keystore.KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .build());
        return generator.generateKey();
    }

    private String encryptSecret(String value) {
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, secretKey());
            byte[] encrypted = cipher.doFinal(value.getBytes(StandardCharsets.UTF_8));
            byte[] combined = new byte[cipher.getIV().length + encrypted.length];
            System.arraycopy(cipher.getIV(), 0, combined, 0, cipher.getIV().length);
            System.arraycopy(encrypted, 0, combined, cipher.getIV().length, encrypted.length);
            return android.util.Base64.encodeToString(combined, android.util.Base64.NO_WRAP);
        } catch (Exception error) {
            throw new IllegalStateException("Could not protect this phone's pairing credential.", error);
        }
    }

    private String decryptSecret(String value) throws Exception {
        byte[] combined = android.util.Base64.decode(value, android.util.Base64.NO_WRAP);
        byte[] iv = java.util.Arrays.copyOfRange(combined, 0, 12);
        byte[] encrypted = java.util.Arrays.copyOfRange(combined, 12, combined.length);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, secretKey(), new GCMParameterSpec(128, iv));
        return new String(cipher.doFinal(encrypted), StandardCharsets.UTF_8);
    }

    private void connect(String host, int port, String fingerprint, String token, List<String> candidates) {
        connectedUrl = "https://" + host + ":" + port;
        connectedFingerprint = fingerprint;
        connectedPort = port;
        fallbackHosts = new ArrayList<>();
        for (String candidate : candidates)
            if (!candidate.equals(host) && ConnectionSecurity.isIpv4Address(candidate)) fallbackHosts.add(candidate);
        root = column();
        root.setBackgroundColor(BG);
        setContentView(root);
        applySystemInsets(root, 0, 0);

        LinearLayout bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(17), 0, dp(12), 0);
        bar.setBackgroundColor(BG);
        TextView name = text("REMOTE / DECK", 12, LIME, true);
        bar.addView(name, new LinearLayout.LayoutParams(0, dp(52), 1));
        TextView change = text("CHANGE LAPTOP", 10, MUTED, true);
        change.setPadding(dp(12), dp(12), dp(5), dp(12));
        change.setOnClickListener(view -> {
            if (web != null) { web.stopLoading(); web.destroy(); web = null; }
            showConnect();
            discoverReceivers();
        });
        bar.addView(change);
        root.addView(bar, params(-1, dp(52)));
        webFrame = new FrameLayout(this);
        root.addView(webFrame, new LinearLayout.LayoutParams(-1, 0, 1));
        web = new WebView(this);
        web.setBackgroundColor(BG);
        web.addJavascriptInterface(new SecureCredentialBridge(), "SecureCredential");
        WebSettings settings = web.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setLoadsImagesAutomatically(true);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        web.setWebViewClient(new WebViewClient() {
            @Override public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                WebResourceResponse response = interceptTransferStream(request);
                return response == null ? super.shouldInterceptRequest(view, request) : response;
            }
            @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                Uri target = request.getUrl();
                Uri current = Uri.parse(connectedUrl);
                return !"https".equals(target.getScheme()) || !current.getHost().equals(target.getHost()) ||
                        current.getPort() != target.getPort();
            }
            @Override public void onPageStarted(WebView view, String url, android.graphics.Bitmap favicon) {
                loadFailed = false;
                showWait("Connecting…", "Reaching " + connectedUrl);
            }
            @Override public void onPageFinished(WebView view, String url) {
                if (!loadFailed && waitCard != null) waitCard.setVisibility(View.GONE);
            }
            @Override public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
                if (request.isForMainFrame()) {
                    loadFailed = true;
                    if (loadNextAddress()) return;
                    showWait("Could not reach your laptop", "Check that both devices are on the same Wi-Fi and allow the receiver through Windows Firewall.");
                }
            }
            @Override public void onReceivedHttpError(WebView view, WebResourceRequest request, android.webkit.WebResourceResponse response) {
                if (request.isForMainFrame() && response.getStatusCode() >= 400) {
                    loadFailed = true;
                    showWait("Laptop returned an error", "The receiver responded with error " + response.getStatusCode() + ".");
                }
            }
            @Override public void onReceivedSslError(WebView view, SslErrorHandler handler, android.net.http.SslError error) {
                if (matchesPinnedCertificate(error.getCertificate())) handler.proceed();
                else {
                    handler.cancel();
                    loadFailed = true;
                    showWait("Secure connection failed", "The laptop certificate does not match the discovered receiver. Find the laptop and pair again.");
                }
            }
        });
        webFrame.addView(web, new FrameLayout.LayoutParams(-1, -1));
        buildWaitCard();
        web.loadUrl(connectedUrl + "/");
    }

    private boolean loadNextAddress() {
        while (!fallbackHosts.isEmpty()) {
            String nextHost = fallbackHosts.remove(0);
            connectedUrl = "https://" + nextHost + ":" + connectedPort;
            prefs.edit().putString(KEY_HOST, nextHost).apply();
            if (web != null) {
                loadFailed = false;
                web.loadUrl(connectedUrl + "/");
                return true;
            }
        }
        return false;
    }

    private final class SecureCredentialBridge {
        @JavascriptInterface public String getToken() {
            return readStoredToken();
        }

        @JavascriptInterface public void saveToken(String token) {
            if (token == null || token.isEmpty()) return;
            prefs.edit().putString(KEY_TOKEN, encryptSecret(token)).remove(KEY_OLD_TOKEN).apply();
        }

        @JavascriptInterface public void clearToken() {
            prefs.edit().remove(KEY_TOKEN).remove(KEY_OLD_TOKEN).apply();
        }

        @JavascriptInterface public void pickUploadFile(String destination) {
            pendingUploadDestination = destination;
            lastUploadDestination = destination;
            runOnUiThread(() -> {
                try {
                    Intent picker = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                    picker.addCategory(Intent.CATEGORY_OPENABLE);
                    picker.setType("*/*");
                    picker.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
                    startActivityForResult(picker, REQUEST_UPLOAD_FILE);
                } catch (Exception error) {
                    pendingUploadDestination = null;
                    notifyTransferStatus("Could not open the phone file picker: " + error.getMessage());
                }
            });
        }

        @JavascriptInterface public void pickUploadFolder(String destination) {
            pendingUploadFolderDestination = destination;
            runOnUiThread(() -> {
                try {
                    Intent picker = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
                    picker.addCategory(Intent.CATEGORY_DEFAULT);
                    picker.putExtra(DocumentsContract.EXTRA_PROMPT, "Choose a folder to send");
                    startActivityForResult(picker, REQUEST_UPLOAD_FOLDER);
                } catch (Exception error) {
                    pendingUploadFolderDestination = null;
                    notifyTransferStatus("Could not open the phone folder picker: " + error.getMessage());
                }
            });
        }

        @JavascriptInterface public void downloadFile(String path) {
            pendingDownloadPath = path;
            String filename = path == null ? "" : path.replace('\\', '/');
            filename = filename.substring(filename.lastIndexOf('/') + 1);
            final String saveName = filename.isEmpty() ? "download" : filename;
            runOnUiThread(() -> {
                try {
                    Intent picker = new Intent(Intent.ACTION_CREATE_DOCUMENT);
                    picker.addCategory(Intent.CATEGORY_OPENABLE);
                    picker.setType("application/octet-stream");
                    picker.putExtra(Intent.EXTRA_TITLE, saveName);
                    startActivityForResult(picker, REQUEST_SAVE_FILE);
                } catch (Exception error) {
                    pendingDownloadPath = null;
                    notifyTransferStatus("Could not open the phone save dialog: " + error.getMessage());
                }
            });
        }

        @JavascriptInterface public void openFileOnPhone(String path) {
            runOnUiThread(() -> MainActivity.this.openFileOnPhone(path));
        }

        @JavascriptInterface public void chooseMobileShareFolder() {
            runOnUiThread(() -> {
                try {
                    Intent picker = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
                    picker.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION |
                            Intent.FLAG_GRANT_WRITE_URI_PERMISSION |
                            Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION |
                            Intent.FLAG_GRANT_PREFIX_URI_PERMISSION);
                    String saved = prefs.getString(KEY_MOBILE_SHARE_URI, "");
                    if (android.os.Build.VERSION.SDK_INT >= 26 && !saved.isEmpty())
                        picker.putExtra(DocumentsContract.EXTRA_INITIAL_URI, Uri.parse(saved));
                    startActivityForResult(picker, REQUEST_MOBILE_SHARE_FOLDER);
                } catch (Exception error) {
                    notifyTransferStatus("Could not open the phone folder picker: " + error.getMessage());
                }
            });
        }

        @JavascriptInterface public String getMobileShareLabel() {
            return prefs.getString(KEY_MOBILE_SHARE_LABEL, "");
        }

        @JavascriptInterface public String getMobileShareAccess() {
            JSONObject access = new JSONObject();
            try {
                access.put("read", prefs.getBoolean(KEY_MOBILE_SHARE_READ, true));
                access.put("write", prefs.getBoolean(KEY_MOBILE_SHARE_WRITE, true));
            } catch (Exception error) {
                android.util.Log.e("RemoteDeck", "Could not read mobile share access settings.", error);
            }
            return access.toString();
        }

        @JavascriptInterface public void setMobileShareAccess(boolean read, boolean write) {
            prefs.edit().putBoolean(KEY_MOBILE_SHARE_READ, read)
                    .putBoolean(KEY_MOBILE_SHARE_WRITE, write).apply();
        }

        @JavascriptInterface public void cancelTransferQueue() {
            transferCancelRequested = true;
            HttpsURLConnection connection = activeTransferConnection;
            if (connection != null) connection.disconnect();
        }

        @JavascriptInterface public void retryFailedUploads() {
            List<Uri> retry;
            synchronized (failedUploadUris) {
                retry = new ArrayList<>(failedUploadUris);
            }
            if (retry.isEmpty()) {
                notifyTransferStatus("There are no failed phone uploads to retry.");
                return;
            }
            String destination = lastUploadDestination == null ? "" : lastUploadDestination;
            if (destination.isEmpty()) {
                notifyTransferStatus("The PC upload destination is no longer available.");
                return;
            }
            uploadPhoneFiles(retry, destination, true);
        }

        @JavascriptInterface public void browseMobileFiles(String documentId) {
            browseMobileDocuments(documentId == null ? "" : documentId);
        }

        @JavascriptInterface public void openMobileFile(String documentId) {
            runOnUiThread(() -> openMobileDocument(documentId));
        }

        @JavascriptInterface public void sendMobileFileToPc(String documentId, String destination) {
            try {
                if (!prefs.getBoolean(KEY_MOBILE_SHARE_READ, true))
                    throw new IllegalStateException("Reading files from the mobile share is turned off.");
                Uri tree = mobileShareTree();
                if (tree == null) throw new IllegalStateException("Choose a phone shared folder first.");
                Uri file = DocumentsContract.buildDocumentUriUsingTree(tree, documentId);
                uploadPhoneFile(file, destination);
            } catch (Exception error) {
                notifyTransferFinished(false,
                        error.getMessage() == null ? "Could not read the phone file." : error.getMessage());
            }
        }

        @JavascriptInterface public void saveLaptopFileToMobile(String path, String name, String documentId) {
            saveLaptopFileToMobileFolder(path, name, documentId);
        }

        @JavascriptInterface public void saveLaptopFolderToMobile(String path, String name, String documentId) {
            saveLaptopFolderToMobileFolder(path, name, documentId);
        }
    }

    private Uri mobileShareTree() {
        String saved = prefs.getString(KEY_MOBILE_SHARE_URI, "");
        return saved.isEmpty() ? null : Uri.parse(saved);
    }

    private void browseMobileDocuments(String requestedDocumentId) {
        executor.execute(() -> {
            String errorMessage = null;
            JSONObject result = new JSONObject();
            try {
                if (!prefs.getBoolean(KEY_MOBILE_SHARE_READ, true))
                    throw new IllegalStateException("Reading files from the mobile share is turned off.");
                Uri tree = mobileShareTree();
                if (tree == null) throw new IllegalStateException("Choose a phone shared folder to browse.");
                String rootId = DocumentsContract.getTreeDocumentId(tree);
                String documentId = requestedDocumentId.isEmpty() ? rootId : requestedDocumentId;
                Uri childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, documentId);
                String[] columns = {
                        DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                        DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                        DocumentsContract.Document.COLUMN_MIME_TYPE,
                        DocumentsContract.Document.COLUMN_SIZE,
                };
                JSONArray folders = new JSONArray();
                JSONArray files = new JSONArray();
                try (Cursor cursor = getContentResolver().query(childrenUri, columns, null, null, null)) {
                    if (cursor == null) throw new IllegalStateException("The selected phone folder could not be read.");
                    int idColumn = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DOCUMENT_ID);
                    int nameColumn = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DISPLAY_NAME);
                    int mimeColumn = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_MIME_TYPE);
                    int sizeColumn = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE);
                    while (cursor.moveToNext()) {
                        String id = cursor.getString(idColumn);
                        String name = cursor.getString(nameColumn);
                        String mime = cursor.getString(mimeColumn);
                        if (id == null || name == null) continue;
                        JSONObject item = new JSONObject();
                        item.put("id", id);
                        item.put("name", name);
                        item.put("mimeType", mime == null ? "application/octet-stream" : mime);
                        item.put("bytes", sizeColumn < 0 || cursor.isNull(sizeColumn) ? 0 : cursor.getLong(sizeColumn));
                        if (DocumentsContract.Document.MIME_TYPE_DIR.equals(mime)) {
                            folders.put(item);
                        } else {
                            item.put("category", TransferFileTypes.category(name, mime));
                            files.put(item);
                        }
                    }
                }
                result.put("path", documentId);
                result.put("root", rootId);
                result.put("folders", folders);
                result.put("files", files);
            } catch (Exception error) {
                errorMessage = error.getMessage() == null ? "Could not browse the phone shared folder." : error.getMessage();
            }
            final String message = errorMessage;
            final String payload = result.toString();
            runOnUiThread(() -> {
                if (web != null) web.evaluateJavascript(
                        "window.remoteMobileFilesLoaded(" + JSONObject.quote(payload) + "," +
                                (message == null ? "null" : JSONObject.quote(message)) + ")", null);
            });
        });
    }

    private void openMobileDocument(String documentId) {
        try {
            if (!prefs.getBoolean(KEY_MOBILE_SHARE_READ, true))
                throw new IllegalStateException("Opening files from the mobile share is turned off.");
            Uri tree = mobileShareTree();
            if (tree == null) throw new IllegalStateException("Choose a phone shared folder first.");
            Uri file = DocumentsContract.buildDocumentUriUsingTree(tree, documentId);
            String mime = getContentResolver().getType(file);
            if (mime == null || "application/octet-stream".equalsIgnoreCase(mime)) {
                String name = documentName(file);
                int dot = name.lastIndexOf('.');
                String extension = dot < 0 ? "" : name.substring(dot + 1).toLowerCase(java.util.Locale.ROOT);
                String inferred = MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension);
                if (inferred != null) mime = inferred;
            }
            Intent open = new Intent(Intent.ACTION_VIEW);
            open.setDataAndType(file, mime == null ? "*/*" : mime);
            open.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(open);
        } catch (Exception error) {
            notifyTransferStatus("Could not open this phone file: " +
                    (error.getMessage() == null ? "no compatible app is installed." : error.getMessage()));
        }
    }

    private void saveLaptopFileToMobileFolder(String source, String name, String documentId) {
        executor.execute(() -> {
            String errorMessage = null;
            Uri destination = null;
            try {
                if (!prefs.getBoolean(KEY_MOBILE_SHARE_WRITE, true))
                    throw new IllegalStateException("Saving files to the mobile share is turned off.");
                if (name == null || name.isEmpty() || name.length() > 255 ||
                        name.equals(".") || name.equals("..") || name.contains("/") || name.contains("\\"))
                    throw new IllegalArgumentException("The selected filename is not valid.");
                Uri tree = mobileShareTree();
                if (tree == null) throw new IllegalStateException("Choose a phone shared folder first.");
                String folderId = documentId == null || documentId.isEmpty()
                        ? DocumentsContract.getTreeDocumentId(tree) : documentId;
                Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, folderId);
                String[] columns = {DocumentsContract.Document.COLUMN_DISPLAY_NAME};
                try (Cursor cursor = getContentResolver().query(children, columns, null, null, null)) {
                    if (cursor == null) throw new IllegalStateException("The selected phone folder could not be read.");
                    int nameColumn = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DISPLAY_NAME);
                    while (cursor.moveToNext()) {
                        if (name.equalsIgnoreCase(cursor.getString(nameColumn)))
                            throw new IllegalStateException("A file with that name already exists in the phone shared folder.");
                    }
                }
                String extension = name.contains(".") ? name.substring(name.lastIndexOf('.') + 1).toLowerCase(java.util.Locale.ROOT) : "";
                String mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension);
                destination = DocumentsContract.createDocument(getContentResolver(),
                        DocumentsContract.buildDocumentUriUsingTree(tree, folderId),
                        mime == null ? "application/octet-stream" : mime, name);
                if (destination == null) throw new IllegalStateException("Could not create the file in the phone shared folder.");
            } catch (Exception error) {
                errorMessage = error.getMessage() == null ? "Could not save into the phone shared folder." : error.getMessage();
            }
            if (destination != null) downloadLaptopFile(source, destination);
            else notifyTransferFinished(false, errorMessage);
        });
    }

    private void saveLaptopFolderToMobileFolder(String source, String name, String documentId) {
        executor.execute(() -> {
            HttpsURLConnection connection = null;
            int successful = 0;
            int failed = 0;
            try {
                if (!prefs.getBoolean(KEY_MOBILE_SHARE_WRITE, true))
                    throw new IllegalStateException("Saving folders to the mobile share is turned off.");
                Uri tree = mobileShareTree();
                if (tree == null) throw new IllegalStateException("Choose a phone shared folder first.");
                String folderName = safePhoneFolderName(name);
                String rootId = DocumentsContract.getTreeDocumentId(tree);
                Uri rootDocument = DocumentsContract.buildDocumentUriUsingTree(tree, rootId);
                Uri rootFolder = findOrCreatePhoneFolder(rootDocument, folderName);
                java.util.Map<String, Uri> folders = new java.util.HashMap<>();
                folders.put("", rootFolder);

                String path = "/api/transfer/folder/list?path=" + queryValue(source);
                connection = PinnedHttps.open(Uri.parse(connectedUrl).getHost(), connectedPort,
                        connectedFingerprint, path, preferredWifiNetwork());
                connection.setReadTimeout(30000);
                connection.setRequestProperty("Authorization", "Bearer " + readStoredToken());
                int status = connection.getResponseCode();
                if (status != 200)
                    throw new IllegalStateException(responseError(readResponse(connection, status),
                            "Laptop could not list this folder."));
                JSONObject manifest = new JSONObject(readResponse(connection, status));
                JSONArray folderEntries = manifest.optJSONArray("folders");
                if (folderEntries != null) {
                    for (int index = 0; index < folderEntries.length(); index++) {
                        if (transferCancelRequested) throw new IllegalStateException("Transfer cancelled.");
                        String relative = folderEntries.getString(index).replace('\\', '/');
                        int slash = relative.lastIndexOf('/');
                        String parentRelative = slash < 0 ? "" : relative.substring(0, slash);
                        String childName = slash < 0 ? relative : relative.substring(slash + 1);
                        Uri parent = folders.get(parentRelative);
                        if (parent == null) throw new IllegalStateException("Could not create phone folder structure.");
                        Uri child = findOrCreatePhoneFolder(parent, safePhoneFolderName(childName));
                        folders.put(relative, child);
                    }
                }
                JSONArray fileEntries = manifest.optJSONArray("files");
                if (fileEntries != null) {
                    notifyTransferQueueStarted(fileEntries.length());
                    for (int index = 0; index < fileEntries.length(); index++) {
                        if (transferCancelRequested) throw new IllegalStateException("Transfer cancelled.");
                        JSONObject file = fileEntries.getJSONObject(index);
                        String relative = file.getString("relativePath").replace('\\', '/');
                        String fileName = file.getString("name");
                        int slash = relative.lastIndexOf('/');
                        String parentRelative = slash < 0 ? "" : relative.substring(0, slash);
                        Uri parent = folders.get(parentRelative);
                        if (parent == null) throw new IllegalStateException("Could not find the phone destination folder.");
                        Uri destination = createPhoneFile(parent, fileName);
                        if (destination == null) throw new IllegalStateException("Could not create " + fileName + " on the phone.");
                        try {
                            downloadLaptopFileNow(file.getString("path"), destination, fileName);
                            successful++;
                            notifyTransferNativeFileFinished(true, "Saved " + fileName + " to the phone.");
                        } catch (Exception error) {
                            failed++;
                            notifyTransferNativeFileFinished(false,
                                    error.getMessage() == null ? "Could not save " + fileName : error.getMessage());
                        }
                    }
                }
            } catch (Exception error) {
                failed++;
                notifyTransferNativeFileFinished(false,
                        error.getMessage() == null ? "Could not copy the folder." : error.getMessage());
            } finally {
                activeTransferConnection = null;
                if (connection != null) connection.disconnect();
            }
            notifyTransferQueueFinished(successful, failed, transferCancelRequested);
        });
    }

    private Uri findOrCreatePhoneFolder(Uri parent, String name) throws Exception {
        try (Cursor cursor = getContentResolver().query(
                DocumentsContract.buildChildDocumentsUriUsingTree(
                        mobileShareTree(), DocumentsContract.getDocumentId(parent)),
                new String[]{DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                        DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                        DocumentsContract.Document.COLUMN_MIME_TYPE}, null, null, null)) {
            if (cursor != null) {
                int idColumn = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DOCUMENT_ID);
                int nameColumn = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DISPLAY_NAME);
                int mimeColumn = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_MIME_TYPE);
                while (cursor.moveToNext()) {
                    if (name.equalsIgnoreCase(cursor.getString(nameColumn)) &&
                            DocumentsContract.Document.MIME_TYPE_DIR.equals(cursor.getString(mimeColumn))) {
                        return DocumentsContract.buildDocumentUriUsingTree(mobileShareTree(), cursor.getString(idColumn));
                    }
                }
            }
        }
        return DocumentsContract.createDocument(getContentResolver(), parent,
                DocumentsContract.Document.MIME_TYPE_DIR, name);
    }

    private Uri createPhoneFile(Uri parent, String name) throws Exception {
        String extension = name.contains(".")
                ? name.substring(name.lastIndexOf('.') + 1).toLowerCase(java.util.Locale.ROOT) : "";
        String mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension);
        return DocumentsContract.createDocument(getContentResolver(), parent,
                mime == null ? "application/octet-stream" : mime, name);
    }

    private void downloadLaptopFileNow(String source, Uri destination, String name) throws Exception {
        HttpsURLConnection connection = null;
        try {
            String path = "/api/transfer/download?path=" + queryValue(source);
            connection = PinnedHttps.open(Uri.parse(connectedUrl).getHost(), connectedPort,
                    connectedFingerprint, path, preferredWifiNetwork());
            activeTransferConnection = connection;
            connection.setReadTimeout(30000);
            connection.setRequestProperty("Authorization", "Bearer " + readStoredToken());
            int status = connection.getResponseCode();
            if (status != 200)
                throw new IllegalStateException(responseError(readResponse(connection, status),
                        "Laptop could not provide " + name + "."));
            long received = 0;
            long length = connection.getContentLengthLong();
            long startedAt = android.os.SystemClock.elapsedRealtime();
            try (InputStream input = connection.getInputStream();
                 OutputStream output = getContentResolver().openOutputStream(destination, "w")) {
                if (output == null) throw new IllegalStateException("Could not open the phone destination.");
                byte[] buffer = new byte[64 * 1024];
                int count;
                while ((count = input.read(buffer)) != -1) {
                    if (transferCancelRequested) throw new IllegalStateException("Transfer cancelled.");
                    output.write(buffer, 0, count);
                    received += count;
                    if (received >= 256 * 1024) {
                        long elapsed = Math.max(1, android.os.SystemClock.elapsedRealtime() - startedAt);
                        notifyTransferProgress(name, received, length, received * 1000 / elapsed);
                        received = 0;
                        // A non-zero progress reset is preferable to no progress.
                    }
                }
            }
        } finally {
            activeTransferConnection = null;
            if (connection != null) connection.disconnect();
        }
    }

    private void openFileOnPhone(String path) {
        if (externalPlayerPending || externalPlayerLaunched) return;
        Uri receiver = Uri.parse(connectedUrl);
        String credential = readStoredToken();
        if (receiver.getHost() == null || connectedPort < 1 || connectedFingerprint.isEmpty() ||
                credential.isEmpty() || path == null || path.isEmpty()) {
            notifyTransferStatus("Connect and pair with a laptop before opening a media player.");
            return;
        }

        Intent service = new Intent(this, PlayerProxyService.class);
        service.putExtra(PlayerProxyService.EXTRA_HOST, receiver.getHost());
        service.putExtra(PlayerProxyService.EXTRA_PORT, connectedPort);
        service.putExtra(PlayerProxyService.EXTRA_FINGERPRINT, connectedFingerprint);
        service.putExtra(PlayerProxyService.EXTRA_CREDENTIAL, credential);
        service.putExtra(PlayerProxyService.EXTRA_FILE_PATH, path);
        externalPlayerPending = true;
        try {
            if (android.os.Build.VERSION.SDK_INT >= 26) startForegroundService(service);
            else startService(service);
            playerServiceBound = bindService(service, playerProxyConnection, BIND_AUTO_CREATE);
            if (!playerServiceBound) throw new IllegalStateException("Could not connect to the secure media stream.");
        } catch (Exception error) {
            externalPlayerPending = false;
            stopPlayerProxy();
            notifyTransferStatus("Could not open the file on the phone: " + error.getMessage());
        }
    }

    private void launchExternalPlayer() {
        if (!externalPlayerPending || playerProxy == null) return;
        try {
            Intent player = new Intent(Intent.ACTION_VIEW);
            player.setDataAndType(Uri.parse(playerProxy.getStreamUrl()), playerProxy.getContentType());
            externalPlayerLaunched = true;
            startActivity(player);
            externalPlayerPending = false;
            notifyTransferStatus("The file is ready. Choose an installed app to open it.");
        } catch (Exception error) {
            externalPlayerPending = false;
            externalPlayerLaunched = false;
            stopPlayerProxy();
            notifyTransferStatus("Could not open an installed video player: " + error.getMessage());
        }
    }

    private void stopPlayerProxy() {
        if (playerServiceBound) {
            unbindService(playerProxyConnection);
            playerServiceBound = false;
        }
        playerProxy = null;
        stopService(new Intent(this, PlayerProxyService.class));
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQUEST_UPLOAD_FILE) {
            String destination = pendingUploadDestination;
            pendingUploadDestination = null;
            if (resultCode == RESULT_OK && data != null && destination != null) {
                List<Uri> selected = new ArrayList<>();
                if (data.getClipData() != null) {
                    for (int i = 0; i < data.getClipData().getItemCount(); i++)
                        selected.add(data.getClipData().getItemAt(i).getUri());
                } else if (data.getData() != null) {
                    selected.add(data.getData());
                }
                if (selected.isEmpty()) notifyTransferStatus("No phone files were selected.");
                else uploadPhoneFiles(selected, destination, true);
            } else notifyTransferStatus("File selection cancelled.");
        } else if (requestCode == REQUEST_UPLOAD_FOLDER) {
            String destination = pendingUploadFolderDestination;
            pendingUploadFolderDestination = null;
            if (resultCode == RESULT_OK && data != null && data.getData() != null && destination != null)
                uploadPhoneFolder(data.getData(), destination);
            else notifyTransferStatus("Phone folder selection cancelled.");
        } else if (requestCode == REQUEST_SAVE_FILE) {
            String source = pendingDownloadPath;
            pendingDownloadPath = null;
            if (resultCode == RESULT_OK && data != null && data.getData() != null && source != null)
                downloadLaptopFile(source, data.getData());
            else notifyTransferStatus("Save cancelled.");
        } else if (requestCode == REQUEST_MOBILE_SHARE_FOLDER) {
            if (resultCode == RESULT_OK && data != null && data.getData() != null)
                saveMobileShareFolder(data.getData(), data.getFlags());
            else notifyTransferStatus("Phone shared-folder selection cancelled.");
        }
    }

    private void saveMobileShareFolder(Uri tree, int flags) {
        int access = flags & (Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        try {
            if ((access & Intent.FLAG_GRANT_READ_URI_PERMISSION) == 0 ||
                    (access & Intent.FLAG_GRANT_WRITE_URI_PERMISSION) == 0)
                throw new IllegalStateException("Android did not grant read and write access to that folder.");
            getContentResolver().takePersistableUriPermission(tree, access);
            Uri rootDocument = DocumentsContract.buildDocumentUriUsingTree(
                    tree, DocumentsContract.getTreeDocumentId(tree));
            String label = "Phone shared folder";
            try (Cursor cursor = getContentResolver().query(rootDocument,
                    new String[]{DocumentsContract.Document.COLUMN_DISPLAY_NAME}, null, null, null)) {
                if (cursor != null && cursor.moveToFirst()) {
                    int column = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME);
                    if (column >= 0 && cursor.getString(column) != null) label = cursor.getString(column);
                }
            }
            String previous = prefs.getString(KEY_MOBILE_SHARE_URI, "");
            prefs.edit().putString(KEY_MOBILE_SHARE_URI, tree.toString())
                    .putString(KEY_MOBILE_SHARE_LABEL, label).apply();
            if (!previous.isEmpty() && !previous.equals(tree.toString())) {
                try {
                    getContentResolver().releasePersistableUriPermission(Uri.parse(previous),
                            Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
                } catch (SecurityException error) {
                    android.util.Log.w("RemoteDeck", "Could not release the previous phone-folder permission.", error);
                }
            }
            notifyTransferStatus("Phone shared folder set to " + label + ".");
            if (web != null) web.evaluateJavascript(
                    "window.remoteMobileShareChanged(" + JSONObject.quote(label) + ")", null);
        } catch (Exception error) {
            notifyTransferStatus("Could not save phone folder access: " +
                    (error.getMessage() == null ? "grant folder access and try again." : error.getMessage()));
        }
    }

    private void uploadPhoneFile(Uri source, String destination) {
        uploadPhoneFiles(java.util.Collections.singletonList(source), destination, false);
    }

    private void uploadPhoneFolder(Uri tree, String destination) {
        transferCancelRequested = false;
        lastUploadDestination = destination;
        executor.execute(() -> {
            HttpsURLConnection connection = null;
            int successful = 0;
            int failed = 0;
            try {
                String rootId = DocumentsContract.getTreeDocumentId(tree);
                Uri rootDocument = DocumentsContract.buildDocumentUriUsingTree(tree, rootId);
                String rootName = "Phone folder";
                try (Cursor cursor = getContentResolver().query(rootDocument,
                        new String[]{DocumentsContract.Document.COLUMN_DISPLAY_NAME}, null, null, null)) {
                    if (cursor != null && cursor.moveToFirst()) {
                        String label = cursor.getString(cursor.getColumnIndexOrThrow(
                                DocumentsContract.Document.COLUMN_DISPLAY_NAME));
                        if (label != null && !label.isEmpty()) rootName = label;
                    }
                }
                rootName = safePhoneFolderName(rootName);
                createLaptopFolder(destination, rootName);
                notifyTransferQueueStarted(1);
                int[] counts = uploadPhoneFolderNow(tree, rootId, destination, rootName, "");
                successful = counts[0];
                failed = counts[1];
            } catch (Exception error) {
                failed++;
                notifyTransferNativeFileFinished(false,
                        error.getMessage() == null ? "Could not send the phone folder." : error.getMessage());
            } finally {
                if (connection != null) connection.disconnect();
            }
            notifyTransferQueueFinished(successful, failed, transferCancelRequested);
        });
    }

    private int[] uploadPhoneFolderNow(Uri tree, String documentId, String destination,
                                       String rootName, String relativeFolder) throws Exception {
        int successful = 0;
        int failed = 0;
        Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, documentId);
        try (Cursor cursor = getContentResolver().query(children,
                new String[]{
                        DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                        DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                        DocumentsContract.Document.COLUMN_MIME_TYPE,
                }, null, null, null)) {
            if (cursor == null) throw new IllegalStateException("The selected phone folder could not be read.");
            int idColumn = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DOCUMENT_ID);
            int nameColumn = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DISPLAY_NAME);
            int mimeColumn = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_MIME_TYPE);
            while (cursor.moveToNext()) {
                if (transferCancelRequested) throw new IllegalStateException("Transfer cancelled.");
                String childId = cursor.getString(idColumn);
                String name = cursor.getString(nameColumn);
                String mime = cursor.getString(mimeColumn);
                if (childId == null || name == null) continue;
                if (DocumentsContract.Document.MIME_TYPE_DIR.equals(mime)) {
                    String childRelative = relativeFolder.isEmpty()
                            ? safePhoneFolderName(name)
                            : relativeFolder + "\\" + safePhoneFolderName(name);
                    createLaptopFolder(destination, rootName + "\\" + childRelative);
                    int[] counts = uploadPhoneFolderNow(tree, childId, destination, rootName, childRelative);
                    successful += counts[0];
                    failed += counts[1];
                } else {
                    Uri source = DocumentsContract.buildDocumentUriUsingTree(tree, childId);
                    String laptopFolder = destination + "\\" + rootName;
                    if (!relativeFolder.isEmpty()) laptopFolder += "\\" + relativeFolder;
                    try {
                        String result = uploadPhoneFileNow(source, laptopFolder, name);
                        successful++;
                        notifyTransferNativeFileFinished(true, result);
                    } catch (Exception error) {
                        failed++;
                        notifyTransferNativeFileFinished(false,
                                error.getMessage() == null ? "Could not send " + name : error.getMessage());
                    }
                }
            }
        }
        return new int[]{successful, failed};
    }

    private String safePhoneFolderName(String name) {
        if (name == null) return "Phone folder";
        String safe = name.replaceAll("[<>:\"/\\\\|?*\\u0000-\\u001f]", "_").trim();
        if (safe.isEmpty() || ".".equals(safe) || "..".equals(safe)) return "Phone folder";
        if (safe.length() > 255) safe = safe.substring(0, 255);
        return safe;
    }

    private void createLaptopFolder(String destination, String relativePath) throws Exception {
        JSONObject body = new JSONObject();
        body.put("directory", destination);
        body.put("relativePath", relativePath);
        HttpsURLConnection connection = null;
        try {
            String path = "/api/transfer/folder/create";
            connection = PinnedHttps.open(Uri.parse(connectedUrl).getHost(), connectedPort,
                    connectedFingerprint, path, preferredWifiNetwork());
            connection.setReadTimeout(30000);
            connection.setRequestMethod("POST");
            connection.setDoOutput(true);
            connection.setRequestProperty("Authorization", "Bearer " + readStoredToken());
            connection.setRequestProperty("Content-Type", "application/json");
            byte[] payload = body.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8);
            connection.setFixedLengthStreamingMode(payload.length);
            try (OutputStream output = connection.getOutputStream()) {
                output.write(payload);
            }
            int status = connection.getResponseCode();
            if (status != 200)
                throw new IllegalStateException(responseError(readResponse(connection, status),
                        "Laptop rejected the folder."));
        } finally {
            if (connection != null) connection.disconnect();
        }
    }

    private void uploadPhoneFiles(List<Uri> sources, String destination, boolean reportNativeQueue) {
        if (sources == null || sources.isEmpty()) return;
        transferCancelRequested = false;
        lastUploadDestination = destination;
        synchronized (failedUploadUris) {
            failedUploadUris.clear();
        }
        executor.execute(() -> {
            int successful = 0;
            int failed = 0;
            if (reportNativeQueue) notifyTransferQueueStarted(sources.size());
            for (int index = 0; index < sources.size(); index++) {
                Uri source = sources.get(index);
                if (transferCancelRequested) {
                    for (int remaining = index; remaining < sources.size(); remaining++) {
                        synchronized (failedUploadUris) {
                            failedUploadUris.add(sources.get(remaining));
                        }
                        failed++;
                    }
                    break;
                }
                String filename = "Phone file";
                String message;
                boolean success;
                try {
                    filename = documentName(source);
                    message = uploadPhoneFileNow(source, destination, filename);
                    success = true;
                } catch (Exception error) {
                    message = error.getMessage() == null ? "Could not send this file." : error.getMessage();
                    success = false;
                }
                if (success) successful++;
                else {
                    failed++;
                    synchronized (failedUploadUris) {
                        failedUploadUris.add(source);
                    }
                }
                if (reportNativeQueue) notifyTransferNativeFileFinished(success, message);
                else notifyTransferFinished(success, message);
            }
            if (reportNativeQueue)
                notifyTransferQueueFinished(successful, failed, transferCancelRequested);
        });
    }

    private String uploadPhoneFileNow(Uri source, String destination, String filename) throws Exception {
        HttpsURLConnection connection = null;
        long sent = 0;
        long length = documentLength(source);
        try {
            String path = "/api/transfer/upload?directory=" + queryValue(destination) +
                    "&name=" + queryValue(filename);
            connection = PinnedHttps.open(Uri.parse(connectedUrl).getHost(), connectedPort,
                    connectedFingerprint, path, preferredWifiNetwork());
            activeTransferConnection = connection;
            connection.setReadTimeout(30000);
            connection.setRequestMethod("PUT");
            connection.setDoOutput(true);
            connection.setRequestProperty("Authorization", "Bearer " + readStoredToken());
            connection.setRequestProperty("Content-Type", "application/octet-stream");
            if (length >= 0) connection.setFixedLengthStreamingMode(length);
            else connection.setChunkedStreamingMode(64 * 1024);
            notifyTransferStatus("Sending " + filename + "…");
            long startedAt = android.os.SystemClock.elapsedRealtime();
            long reported = 0;
            try (InputStream input = getContentResolver().openInputStream(source);
                 OutputStream output = connection.getOutputStream()) {
                if (input == null) throw new IllegalStateException("The selected phone file could not be opened.");
                byte[] buffer = new byte[64 * 1024];
                int count;
                while ((count = input.read(buffer)) != -1) {
                    if (transferCancelRequested) throw new IllegalStateException("Transfer cancelled.");
                    output.write(buffer, 0, count);
                    sent += count;
                    if (sent - reported >= 256 * 1024 || (length > 0 && sent == length)) {
                        long elapsed = Math.max(1, android.os.SystemClock.elapsedRealtime() - startedAt);
                        notifyTransferProgress(filename, sent, length, sent * 1000 / elapsed);
                        reported = sent;
                    }
                }
            }
            int status = connection.getResponseCode();
            String response = readResponse(connection, status);
            if (status != 201) throw new IllegalStateException(responseError(response, "Laptop rejected the upload."));
            return "Sent " + filename + " (" + formatSize(sent) + ").";
        } finally {
            activeTransferConnection = null;
            if (connection != null) connection.disconnect();
        }
    }

    private void downloadLaptopFile(String source, Uri destination) {
        if (!prefs.getBoolean(KEY_MOBILE_SHARE_WRITE, true)) {
            notifyTransferFinished(false, "Saving files to the mobile share is turned off.");
            return;
        }
        transferCancelRequested = false;
        executor.execute(() -> {
            HttpsURLConnection connection = null;
            String message;
            boolean success = false;
            try {
                String path = "/api/transfer/download?path=" + queryValue(source);
                connection = PinnedHttps.open(Uri.parse(connectedUrl).getHost(), connectedPort,
                        connectedFingerprint, path, preferredWifiNetwork());
                activeTransferConnection = connection;
                connection.setReadTimeout(30000);
                connection.setRequestProperty("Authorization", "Bearer " + readStoredToken());
                notifyTransferStatus("Downloading to your phone…");
                int status = connection.getResponseCode();
                if (status != 200) throw new IllegalStateException(responseError(
                        readResponse(connection, status), "Laptop could not provide this file."));
                long received = 0;
                long reported = 0;
                long length = connection.getContentLengthLong();
                long startedAt = android.os.SystemClock.elapsedRealtime();
                try (InputStream input = connection.getInputStream();
                     OutputStream output = getContentResolver().openOutputStream(destination, "w")) {
                    if (output == null) throw new IllegalStateException("The selected phone location could not be opened.");
                    byte[] buffer = new byte[64 * 1024];
                    int count;
                    while ((count = input.read(buffer)) != -1) {
                        if (transferCancelRequested) throw new IllegalStateException("Transfer cancelled.");
                        output.write(buffer, 0, count);
                        received += count;
                        if (received - reported >= 256 * 1024 || (length > 0 && received == length)) {
                            long elapsed = Math.max(1, android.os.SystemClock.elapsedRealtime() - startedAt);
                            notifyTransferProgress("Downloading", received, length, received * 1000 / elapsed);
                            reported = received;
                        }
                    }
                }
                message = "Saved to your phone (" + formatSize(received) + ").";
                success = true;
            } catch (Exception error) {
                message = error.getMessage() == null ? "Could not download this file." : error.getMessage();
            } finally {
                activeTransferConnection = null;
                if (connection != null) connection.disconnect();
            }
            notifyTransferFinished(success, message);
        });
    }

    private WebResourceResponse interceptTransferStream(WebResourceRequest request) {
        Uri target = request.getUrl();
        Uri current = Uri.parse(connectedUrl);
        if (!"GET".equalsIgnoreCase(request.getMethod()) ||
                !"https".equals(target.getScheme()) || !"/api/transfer/stream".equals(target.getPath()) ||
                !current.getHost().equals(target.getHost()) || current.getPort() != target.getPort()) return null;
        HttpsURLConnection connection = null;
        try {
            String path = target.getEncodedPath() + (target.getEncodedQuery() == null ? "" : "?" + target.getEncodedQuery());
            connection = PinnedHttps.open(target.getHost(), target.getPort(), connectedFingerprint,
                    path, preferredWifiNetwork());
            connection.setReadTimeout(30000);
            connection.setRequestProperty("Authorization", "Bearer " + readStoredToken());
            String range = request.getRequestHeaders().get("Range");
            if (range == null) range = request.getRequestHeaders().get("range");
            if (range != null) connection.setRequestProperty("Range", range);
            int status = connection.getResponseCode();
            InputStream responseStream = status >= 400 ? connection.getErrorStream() : connection.getInputStream();
            if (responseStream == null) responseStream = new ByteArrayInputStream(new byte[0]);
            HttpsURLConnection activeConnection = connection;
            InputStream input = new FilterInputStream(responseStream) {
                @Override public void close() throws java.io.IOException {
                    try { super.close(); } finally { activeConnection.disconnect(); }
                }
            };
            java.util.Map<String, String> headers = new java.util.HashMap<>();
            for (String name : new String[]{"Accept-Ranges", "Cache-Control", "Content-Disposition", "Content-Length", "Content-Range", "Content-Type"})
                if (connection.getHeaderField(name) != null) headers.put(name, connection.getHeaderField(name));
            String mimeType = connection.getContentType();
            String reason = connection.getResponseMessage();
            return new WebResourceResponse(
                    mimeType == null ? "application/octet-stream" : mimeType.split(";", 2)[0],
                    null, status, reason == null ? "OK" : reason, headers, input);
        } catch (Exception error) {
            if (connection != null) connection.disconnect();
            String message = error.getMessage() == null ? "Could not stream this laptop file." : error.getMessage();
            notifyTransferStatus(message);
            return new WebResourceResponse("text/plain", "UTF-8", 502, "Stream failed",
                    java.util.Collections.emptyMap(),
                    new ByteArrayInputStream(message.getBytes(StandardCharsets.UTF_8)));
        }
    }

    private String documentName(Uri uri) throws Exception {
        try (Cursor cursor = getContentResolver().query(uri, null, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                int column = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (column >= 0) {
                    String name = cursor.getString(column);
                    if (name != null && !name.isEmpty()) return name;
                }
            }
        }
        String fallback = uri.getLastPathSegment();
        if (fallback == null || fallback.isEmpty()) throw new IllegalStateException("Could not read the selected phone file name.");
        return fallback;
    }

    private long documentLength(Uri uri) throws Exception {
        try (Cursor cursor = getContentResolver().query(uri, null, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                int column = cursor.getColumnIndex(OpenableColumns.SIZE);
                if (column >= 0 && !cursor.isNull(column)) return cursor.getLong(column);
            }
        }
        return -1;
    }

    private String queryValue(String value) throws Exception {
        return URLEncoder.encode(value, StandardCharsets.UTF_8.name());
    }

    private String responseError(String response, String fallback) {
        try { return new JSONObject(response).optString("error", fallback); }
        catch (Exception ignored) { return fallback; }
    }

    private String formatSize(long bytes) {
        if (bytes < 1024) return bytes + " B";
        String[] units = {"KB", "MB", "GB", "TB"};
        double size = bytes;
        int unit = -1;
        do { size /= 1024; unit++; } while (size >= 1024 && unit < units.length - 1);
        return String.format(java.util.Locale.US, "%.1f %s", size, units[unit]);
    }

    private void notifyTransferFinished(boolean success, String message) {
        runOnUiThread(() -> {
            if (web != null) web.evaluateJavascript(
                    "window.remoteTransferFinished(" + success + "," + JSONObject.quote(message) + ")", null);
        });
    }

    private void notifyTransferStatus(String message) {
        runOnUiThread(() -> {
            if (web != null) web.evaluateJavascript(
                    "window.remoteTransferStatus(" + JSONObject.quote(message) + ")", null);
        });
    }

    private void notifyTransferProgress(String name, long bytes, long totalBytes, long bytesPerSecond) {
        runOnUiThread(() -> {
            if (web != null) web.evaluateJavascript(
                    "window.remoteTransferProgress(" + JSONObject.quote(name) + "," + bytes + "," +
                            totalBytes + "," + bytesPerSecond + ")", null);
        });
    }

    private void notifyTransferQueueStarted(int total) {
        runOnUiThread(() -> {
            if (web != null) web.evaluateJavascript("window.remoteTransferQueueStarted(" + total + ")", null);
        });
    }

    private void notifyTransferNativeFileFinished(boolean success, String message) {
        runOnUiThread(() -> {
            if (web != null) web.evaluateJavascript(
                    "window.remoteTransferNativeFileFinished(" + success + "," +
                            JSONObject.quote(message) + ")", null);
        });
    }

    private void notifyTransferQueueFinished(int successful, int failed, boolean cancelled) {
        runOnUiThread(() -> {
            if (web != null) web.evaluateJavascript(
                    "window.remoteTransferQueueFinished(" + successful + "," + failed + "," + cancelled + ")", null);
        });
    }

    private boolean matchesPinnedCertificate(android.net.http.SslCertificate certificate) {
        try {
            Bundle saved = android.net.http.SslCertificate.saveState(certificate);
            byte[] encoded = saved == null ? null : saved.getByteArray("x509-certificate");
            if (encoded == null && android.os.Build.VERSION.SDK_INT >= 29) {
                X509Certificate x509 = certificate.getX509Certificate();
                if (x509 != null) encoded = x509.getEncoded();
            }
            if (encoded == null) return false;
            byte[] actual = MessageDigest.getInstance("SHA-256").digest(encoded);
            byte[] expected = ConnectionSecurity.fingerprintBytes(connectedFingerprint);
            return expected != null && MessageDigest.isEqual(actual, expected);
        } catch (Exception error) {
            return false;
        }
    }

    private void buildWaitCard() {
        waitCard = column();
        waitCard.setGravity(Gravity.CENTER);
        waitCard.setPadding(dp(25), dp(26), dp(25), dp(26));
        waitCard.setBackground(shape(BG, Color.rgb(42, 48, 64), 18));
        waitTitle = text("Connecting…", 20, TEXT, true);
        waitTitle.setGravity(Gravity.CENTER);
        waitCard.addView(waitTitle, params(-1, -2));
        waitMessage = text("Reaching " + connectedUrl, 14, MUTED, false);
        waitMessage.setGravity(Gravity.CENTER);
        waitMessage.setLineSpacing(dp(4), 1f);
        LinearLayout.LayoutParams messageParams = params(-1, -2);
        messageParams.topMargin = dp(10);
        waitCard.addView(waitMessage, messageParams);
        Button retry = button("Retry", true);
        LinearLayout.LayoutParams retryParams = params(-1, dp(46));
        retryParams.topMargin = dp(17);
        waitCard.addView(retry, retryParams);
        retry.setOnClickListener(view -> { if (web != null) web.reload(); });
        Button change = button("Find another laptop address", false);
        LinearLayout.LayoutParams changeParams = params(-1, dp(44));
        changeParams.topMargin = dp(8);
        waitCard.addView(change, changeParams);
        change.setOnClickListener(view -> {
            if (web != null) { web.stopLoading(); web.destroy(); web = null; }
            showConnect();
            discoverReceivers();
        });
        FrameLayout.LayoutParams frameParams = new FrameLayout.LayoutParams(-1, -2, Gravity.CENTER);
        frameParams.setMargins(dp(25), dp(20), dp(25), dp(20));
        webFrame.addView(waitCard, frameParams);
    }

    private void showWait(String title, String message) {
        if (waitCard == null || webFrame == null) return;
        waitTitle.setText(title);
        waitMessage.setText(message);
        waitCard.setVisibility(View.VISIBLE);
    }

    private void setBusy(boolean value) {
        busy = value;
        if (connectButton != null) {
            connectButton.setEnabled(!value);
            connectButton.setText(value ? "Connecting…" : "Connect");
        }
    }

    @Override public void onBackPressed() {
        if (web != null && web.canGoBack()) web.goBack();
        else super.onBackPressed();
    }

    @Override protected void onDestroy() {
        if (web != null) { web.destroy(); web = null; }
        executor.shutdownNow();
        super.onDestroy();
    }
}
