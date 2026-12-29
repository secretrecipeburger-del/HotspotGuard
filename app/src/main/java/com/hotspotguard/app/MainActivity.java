package com.hotspotguard.app;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.LayoutInflater;
import android.view.View;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import com.hotspotguard.app.data.AppStorage;
import com.hotspotguard.app.model.BlockedEntry;
import com.hotspotguard.app.model.ConnectedDevice;
import com.hotspotguard.app.net.BlockerEngine;
import com.hotspotguard.app.net.ClientScanner;
import com.hotspotguard.app.net.HotspotDetector;
import com.hotspotguard.app.net.OemHelper;
import com.hotspotguard.app.service.MonitorService;
import com.hotspotguard.app.ui.DeviceDetailDialog;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends Activity {

    private static final int REQ_NOTIF_PERM = 101;
    private static final int[] INTERVAL_OPTIONS = {5, 10, 30, 0}; // 0 = Manual

    private AppStorage storage;
    private ExecutorService executor;
    private Handler mainHandler;

    private int activeTab = 0; // 0=Devices, 1=Blocked, 2=Settings
    private String activeFilter = "all"; // all, online, trusted, blocked
    private String searchQuery = "";
    private boolean scanning = false;

    private ClientScanner.ScanResult latestScan = new ClientScanner.ScanResult();
    private List<ConnectedDevice> currentDevices = new ArrayList<>();

    // Views
    private TextView tvModeBadge, tvHeroTitle, tvHeroMeta, tvDemoChip;
    private TextView tvCountConnected, tvCountBlocked, tvScanSource, tvLastScan;
    private TextView tvNoticeBanner, tvEmptyTitle, tvEmptySub, tvBlockedSubtitle;
    private TextView tvRootStatusDesc, tvOemTitle, tvOemGuide;
    private LinearLayout heroCard, listDevicesContainer, emptyDevices;
    private LinearLayout listBlockedContainer, emptyBlocked;
    private LinearLayout tabDevices, tabBlocked, tabSettings;
    private ImageView navIconDevices, navIconBlocked, navIconSettings;
    private TextView navLabelDevices, navLabelBlocked, navLabelSettings;
    private TextView chipAll, chipOnline, chipTrusted, chipBlocked;
    private ProgressBar progressScan;
    private Switch swMonitor, swAlertNew, swAlertBlocked, swDemoMode;
    private Button btnInterval;

    private final Runnable autoRefreshRunnable = new Runnable() {
        @Override
        public void run() {
            int sec = storage.getRefreshIntervalSec();
            if (sec > 0 && activeTab == 0) {
                triggerScan();
                mainHandler.postDelayed(this, sec * 1000L);
            }
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        storage = new AppStorage(this);
        executor = Executors.newFixedThreadPool(2);
        mainHandler = new Handler(Looper.getMainLooper());

        applySystemBarInsets();
        bindViews();
        wireEvents();
        updateFilterChips();
        updateSettingsUi();
        switchTab(0);
        triggerScan();
    }

    @Override
    protected void onResume() {
        super.onResume();
        scheduleAutoRefresh();
    }

    @Override
    protected void onPause() {
        mainHandler.removeCallbacks(autoRefreshRunnable);
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        mainHandler.removeCallbacksAndMessages(null);
        executor.shutdownNow();
        super.onDestroy();
    }

    private void applySystemBarInsets() {
        View root = findViewById(R.id.root_container);
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                android.graphics.Insets sys = insets.getInsets(WindowInsets.Type.systemBars());
                v.setPadding(sys.left, sys.top, sys.right, sys.bottom);
            } else {
                v.setPadding(
                        insets.getSystemWindowInsetLeft(),
                        insets.getSystemWindowInsetTop(),
                        insets.getSystemWindowInsetRight(),
                        insets.getSystemWindowInsetBottom()
                );
            }
            return insets;
        });
    }

    private void bindViews() {
        tvModeBadge = findViewById(R.id.tv_mode_badge);
        tvHeroTitle = findViewById(R.id.tv_hero_title);
        tvHeroMeta = findViewById(R.id.tv_hero_meta);
        tvDemoChip = findViewById(R.id.tv_demo_chip);
        tvCountConnected = findViewById(R.id.tv_count_connected);
        tvCountBlocked = findViewById(R.id.tv_count_blocked);
        tvScanSource = findViewById(R.id.tv_scan_source);
        tvLastScan = findViewById(R.id.tv_last_scan);
        tvNoticeBanner = findViewById(R.id.tv_notice_banner);
        tvEmptyTitle = findViewById(R.id.tv_empty_title);
        tvEmptySub = findViewById(R.id.tv_empty_sub);
        tvBlockedSubtitle = findViewById(R.id.tv_blocked_subtitle);
        tvRootStatusDesc = findViewById(R.id.tv_root_status_desc);
        tvOemTitle = findViewById(R.id.tv_oem_title);
        tvOemGuide = findViewById(R.id.tv_oem_guide);

        heroCard = findViewById(R.id.hero_card);
        listDevicesContainer = findViewById(R.id.list_devices_container);
        emptyDevices = findViewById(R.id.empty_devices);
        listBlockedContainer = findViewById(R.id.list_blocked_container);
        emptyBlocked = findViewById(R.id.empty_blocked);

        tabDevices = findViewById(R.id.tab_content_devices);
        tabBlocked = findViewById(R.id.tab_content_blocked);
        tabSettings = findViewById(R.id.tab_content_settings);

        navIconDevices = findViewById(R.id.nav_icon_devices);
        navIconBlocked = findViewById(R.id.nav_icon_blocked);
        navIconSettings = findViewById(R.id.nav_icon_settings);
        navLabelDevices = findViewById(R.id.nav_label_devices);
        navLabelBlocked = findViewById(R.id.nav_label_blocked);
        navLabelSettings = findViewById(R.id.nav_label_settings);

        chipAll = findViewById(R.id.chip_all);
        chipOnline = findViewById(R.id.chip_online);
        chipTrusted = findViewById(R.id.chip_trusted);
        chipBlocked = findViewById(R.id.chip_blocked);

        progressScan = findViewById(R.id.progress_scan);
        swMonitor = findViewById(R.id.sw_monitor);
        swAlertNew = findViewById(R.id.sw_alert_new);
        swAlertBlocked = findViewById(R.id.sw_alert_blocked);
        swDemoMode = findViewById(R.id.sw_demo_mode);
        btnInterval = findViewById(R.id.btn_interval);
    }

    private void wireEvents() {
        ImageButton btnRefreshTop = findViewById(R.id.btn_refresh_top);
        btnRefreshTop.setOnClickListener(v -> forceLiveScan());
        findViewById(R.id.btn_scan_now).setOnClickListener(v -> forceLiveScan());
        findViewById(R.id.btn_hotspot_settings).setOnClickListener(v -> OemHelper.openHotspotSettings(this));
        findViewById(R.id.btn_open_hotspot_settings_tab).setOnClickListener(v -> OemHelper.openHotspotSettings(this));

        findViewById(R.id.btn_preview_demo).setOnClickListener(v -> {
            storage.setDemoMode(true);
            swDemoMode.setChecked(true);
            triggerScan();
        });

        // Search
        EditText etSearch = findViewById(R.id.et_search);
        etSearch.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                searchQuery = s == null ? "" : s.toString().trim().toLowerCase(Locale.US);
                renderDevices();
            }
            @Override public void afterTextChanged(Editable s) {}
        });

        // Filter chips
        chipAll.setOnClickListener(v -> setFilter("all"));
        chipOnline.setOnClickListener(v -> setFilter("online"));
        chipTrusted.setOnClickListener(v -> setFilter("trusted"));
        chipBlocked.setOnClickListener(v -> setFilter("blocked"));

        // Bottom navigation
        findViewById(R.id.nav_devices).setOnClickListener(v -> switchTab(0));
        findViewById(R.id.nav_blocked).setOnClickListener(v -> switchTab(1));
        findViewById(R.id.nav_settings).setOnClickListener(v -> switchTab(2));

        // Blocked tab actions
        findViewById(R.id.btn_add_manual_block).setOnClickListener(v -> showAddManualDialog());
        findViewById(R.id.btn_clear_rules).setOnClickListener(v -> {
            executor.execute(() -> {
                BlockerEngine.ActionResult res = BlockerEngine.clearAllFirewallRules();
                runOnUiThread(() -> Toast.makeText(this, res.message, Toast.LENGTH_LONG).show());
            });
        });
        findViewById(R.id.btn_unblock_all).setOnClickListener(v -> confirmUnblockAll());

        // Settings actions
        findViewById(R.id.btn_test_root).setOnClickListener(v -> testRootAccess());
        findViewById(R.id.btn_diagnostics).setOnClickListener(v -> showDiagnosticsDialog());
        findViewById(R.id.btn_export_history).setOnClickListener(v -> exportHistoryJson());

        swMonitor.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (!buttonView.isPressed()) return;
            if (isChecked && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                    && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_NOTIF_PERM);
                return;
            }
            storage.setMonitorEnabled(isChecked);
            if (isChecked) {
                MonitorService.start(this);
                Toast.makeText(this, "Background monitoring enabled", Toast.LENGTH_SHORT).show();
            } else {
                MonitorService.stop(this);
                Toast.makeText(this, "Background monitoring stopped", Toast.LENGTH_SHORT).show();
            }
        });

        swAlertNew.setOnCheckedChangeListener((btn, checked) -> {
            if (btn.isPressed()) storage.setAlertNewDevice(checked);
        });
        swAlertBlocked.setOnCheckedChangeListener((btn, checked) -> {
            if (btn.isPressed()) storage.setAlertBlockedDevice(checked);
        });
        swDemoMode.setOnCheckedChangeListener((btn, checked) -> {
            if (btn.isPressed()) {
                storage.setDemoMode(checked);
                triggerScan();
            }
        });

        btnInterval.setOnClickListener(v -> {
            int cur = storage.getRefreshIntervalSec();
            int nextIdx = 0;
            for (int i = 0; i < INTERVAL_OPTIONS.length; i++) {
                if (INTERVAL_OPTIONS[i] == cur) {
                    nextIdx = (i + 1) % INTERVAL_OPTIONS.length;
                    break;
                }
            }
            int next = INTERVAL_OPTIONS[nextIdx];
            storage.setRefreshIntervalSec(next);
            btnInterval.setText(next == 0 ? "Manual" : next + "s");
            scheduleAutoRefresh();
        });
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_NOTIF_PERM) {
            boolean granted = grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED;
            swMonitor.setChecked(granted);
            storage.setMonitorEnabled(granted);
            if (granted) {
                MonitorService.start(this);
            } else {
                Toast.makeText(this, "Notification permission denied", Toast.LENGTH_SHORT).show();
            }
        }
    }

    private void switchTab(int index) {
        activeTab = index;
        tabDevices.setVisibility(index == 0 ? View.VISIBLE : View.GONE);
        tabBlocked.setVisibility(index == 1 ? View.VISIBLE : View.GONE);
        tabSettings.setVisibility(index == 2 ? View.VISIBLE : View.GONE);

        int activeColor = getColor(R.color.accent_text);
        int idleColor = getColor(R.color.text_tertiary);

        navLabelDevices.setTextColor(index == 0 ? activeColor : idleColor);
        navLabelBlocked.setTextColor(index == 1 ? activeColor : idleColor);
        navLabelSettings.setTextColor(index == 2 ? activeColor : idleColor);
        navIconDevices.setAlpha(index == 0 ? 1f : 0.5f);
        navIconBlocked.setAlpha(index == 1 ? 1f : 0.5f);
        navIconSettings.setAlpha(index == 2 ? 1f : 0.5f);

        if (index == 1) {
            renderBlockedList();
        } else if (index == 2) {
            updateSettingsUi();
        }
        scheduleAutoRefresh();
    }

    private void setFilter(String filter) {
        activeFilter = filter;
        updateFilterChips();
        renderDevices();
    }

    private void updateFilterChips() {
        styleChip(chipAll, "all".equals(activeFilter));
        styleChip(chipOnline, "online".equals(activeFilter));
        styleChip(chipTrusted, "trusted".equals(activeFilter));
        styleChip(chipBlocked, "blocked".equals(activeFilter));
    }

    private void styleChip(TextView chip, boolean selected) {
        if (selected) {
            chip.setBackgroundResource(R.drawable.bg_chip_selected);
            chip.setTextColor(getColor(R.color.white));
        } else {
            chip.setBackgroundResource(R.drawable.bg_pill);
            chip.setTextColor(getColor(R.color.text_secondary));
        }
    }

    private void scheduleAutoRefresh() {
        mainHandler.removeCallbacks(autoRefreshRunnable);
        int sec = storage.getRefreshIntervalSec();
        if (sec > 0 && activeTab == 0) {
            mainHandler.postDelayed(autoRefreshRunnable, sec * 1000L);
        }
    }

    private void triggerScan() {
        if (scanning) return;
        scanning = true;
        progressScan.setVisibility(View.VISIBLE);

        final boolean demo = storage.isDemoMode();
        executor.execute(() -> {
            ClientScanner.ScanResult res;
            if (demo) {
                res = new ClientScanner.ScanResult();
                res.hotspot = new HotspotDetector.HotspotInfo();
                res.hotspot.active = true;
                res.hotspot.iface = "swlan0";
                res.hotspot.gatewayIp = "192.168.43.1";
                res.hotspot.subnetPrefix = "192.168.43.";
                res.hotspot.ssid = "Sample Hotspot";
                res.devices = ClientScanner.getSampleDevices(storage);
                res.scanSource = "Sample Preview";
                res.macRestricted = false;
            } else {
                res = ClientScanner.scan(this, storage, BlockerEngine.isRootAvailableCached());
            }

            runOnUiThread(() -> {
                scanning = false;
                progressScan.setVisibility(View.GONE);
                latestScan = res;
                currentDevices = res.devices;
                renderHeroAndBanner(demo);
                renderDevices();
                if (activeTab == 1) renderBlockedList();
            });
        });
    }

    private void renderHeroAndBanner(boolean demo) {
        HotspotDetector.HotspotInfo hs = latestScan.hotspot;
        heroCard.setBackgroundResource(hs.active ? R.drawable.bg_hero_active : R.drawable.bg_hero_off);
        tvHeroTitle.setText(hs.getSummaryLabel());
        if (hs.active) {
            String meta = hs.gatewayIp.isEmpty() ? "SoftAP active" : "Gateway " + hs.gatewayIp;
            if (!hs.iface.isEmpty()) meta += "  •  " + hs.iface;
            tvHeroMeta.setText(meta);
        } else {
            tvHeroMeta.setText("Turn on mobile hotspot to detect clients");
        }

        tvDemoChip.setVisibility(demo ? View.VISIBLE : View.GONE);
        tvCountConnected.setText(String.valueOf(currentDevices.size()));
        tvCountBlocked.setText(String.valueOf(storage.getBlockedEntries().size()));
        tvScanSource.setText(latestScan.scanSource);
        String timeStr = new SimpleDateFormat("hh:mm:ss a", Locale.getDefault())
                .format(new Date(latestScan.scannedAtMs));
        tvLastScan.setText("Scanned " + timeStr);

        if (demo) {
            tvNoticeBanner.setVisibility(View.VISIBLE);
            tvNoticeBanner.setText("DEMO preview is ON (showing sample devices). Tap here or press Scan Now for real hotspot devices.");
            tvNoticeBanner.setOnClickListener(v -> forceLiveScan());
        } else if (latestScan.macRestricted && !BlockerEngine.isRootAvailableCached()) {
            tvNoticeBanner.setVisibility(View.VISIBLE);
            tvNoticeBanner.setText("Android 10+ hides MAC addresses & firewall access from non-root apps. Active Scan finds live IPs & hostnames; Blocking uses Watchlist alerts + 1-tap Hotspot Settings.");
            tvNoticeBanner.setOnClickListener(null);
        } else {
            tvNoticeBanner.setVisibility(View.GONE);
            tvNoticeBanner.setOnClickListener(null);
        }
    }

    private void renderDevices() {
        listDevicesContainer.removeAllViews();
        List<ConnectedDevice> filtered = new ArrayList<>();
        for (ConnectedDevice d : currentDevices) {
            d.blocked = storage.isBlocked(d.getStableKey(), d.mac, d.ip);
            d.trusted = storage.isTrusted(d.getStableKey());
            if ("online".equals(activeFilter) && !d.online) continue;
            if ("trusted".equals(activeFilter) && !d.trusted) continue;
            if ("blocked".equals(activeFilter) && !d.blocked) continue;
            if (!searchQuery.isEmpty()) {
                String hay = (d.getDisplayName() + " " + d.ip + " " + d.mac + " " + d.vendor + " " + d.hostname)
                        .toLowerCase(Locale.US);
                if (!hay.contains(searchQuery)) continue;
            }
            filtered.add(d);
        }

        if (filtered.isEmpty()) {
            emptyDevices.setVisibility(View.VISIBLE);
            if (!latestScan.hotspot.active) {
                tvEmptyTitle.setText(R.string.empty_hotspot_off_title);
                tvEmptySub.setText(R.string.empty_hotspot_off_sub);
            } else {
                tvEmptyTitle.setText(R.string.empty_no_devices_title);
                tvEmptySub.setText(R.string.empty_no_devices_sub);
            }
            return;
        }

        emptyDevices.setVisibility(View.GONE);
        LayoutInflater inflater = LayoutInflater.from(this);
        for (ConnectedDevice d : filtered) {
            View card = inflater.inflate(R.layout.item_device, listDevicesContainer, false);
            ImageView icon = card.findViewById(R.id.iv_device_icon);
            TextView tvName = card.findViewById(R.id.tv_device_name);
            TextView tvBadge = card.findViewById(R.id.tv_badge_tag);
            TextView tvVendor = card.findViewById(R.id.tv_device_vendor);
            TextView tvAddr = card.findViewById(R.id.tv_device_addr);
            Button btnBlock = card.findViewById(R.id.btn_quick_block);

            String type = d.getDeviceType();
            if ("laptop".equals(type)) icon.setImageResource(R.drawable.ic_laptop);
            else if ("iot".equals(type)) icon.setImageResource(R.drawable.ic_iot);
            else icon.setImageResource(R.drawable.ic_phone);

            tvName.setText(d.getDisplayName());

            if (d.blocked) {
                styleBadge(tvBadge, "BLOCKED", getColor(R.color.danger), getColor(R.color.danger_soft));
            } else if (d.trusted) {
                styleBadge(tvBadge, "TRUSTED", getColor(R.color.success), getColor(R.color.success_soft));
            } else if (d.sample) {
                styleBadge(tvBadge, "DEMO", getColor(R.color.warning), getColor(R.color.warning_soft));
            } else {
                tvBadge.setVisibility(View.GONE);
            }

            String vendorMeta = d.vendor;
            if (d.latencyMs >= 0) vendorMeta += "  •  " + d.latencyMs + " ms";
            else vendorMeta += "  •  " + d.state;
            if (d.discoveryMethod != null && !d.discoveryMethod.isEmpty()) {
                vendorMeta += "  •  " + d.discoveryMethod;
            }
            tvVendor.setText(vendorMeta);

            String macText = d.hasValidMac() ? d.mac.toUpperCase(Locale.US) : "MAC restricted";
            tvAddr.setText(d.ip + "  •  " + macText);

            if (d.blocked) {
                btnBlock.setText("Unblock");
                btnBlock.setTextColor(getColor(R.color.accent_text));
                btnBlock.setBackgroundResource(R.drawable.bg_btn_secondary);
            } else {
                btnBlock.setText("Block");
                btnBlock.setTextColor(getColor(R.color.danger));
                btnBlock.setBackgroundResource(R.drawable.bg_btn_danger);
            }

            btnBlock.setOnClickListener(v -> toggleBlock(d));
            card.setOnClickListener(v -> DeviceDetailDialog.show(
                    this, storage, executor, d, new DeviceDetailDialog.Callback() {
                        @Override public void onToggleBlock(ConnectedDevice dev) { toggleBlock(dev); }
                        @Override public void onSaved() { renderDevices(); }
                    }));

            listDevicesContainer.addView(card);
        }
    }

    private void toggleBlock(ConnectedDevice d) {
        if (d.blocked) {
            executor.execute(() -> {
                BlockedEntry target = null;
                for (BlockedEntry e : storage.getBlockedEntries()) {
                    if (e.key.equalsIgnoreCase(d.getStableKey())
                            || (!d.mac.isEmpty() && d.mac.equalsIgnoreCase(e.mac))) {
                        target = e;
                        break;
                    }
                }
                if (target != null) {
                    BlockerEngine.unblockEntry(storage, target);
                } else {
                    storage.removeBlocked(d.getStableKey());
                }
                d.blocked = false;
                runOnUiThread(() -> {
                    Toast.makeText(this, "Unblocked " + d.getDisplayName(), Toast.LENGTH_SHORT).show();
                    tvCountBlocked.setText(String.valueOf(storage.getBlockedEntries().size()));
                    renderDevices();
                    if (activeTab == 1) renderBlockedList();
                });
            });
            return;
        }

        executor.execute(() -> {
            BlockerEngine.ActionResult res = BlockerEngine.blockDevice(
                    storage, d, BlockerEngine.isRootAvailableCached());
            runOnUiThread(() -> {
                tvCountBlocked.setText(String.valueOf(storage.getBlockedEntries().size()));
                renderDevices();
                if (activeTab == 1) renderBlockedList();

                if (res.usedRootFirewall) {
                    Toast.makeText(this, res.message, Toast.LENGTH_LONG).show();
                } else {
                    showNonRootAssistDialog(d, res.message);
                }
            });
        });
    }

    private void showNonRootAssistDialog(ConnectedDevice d, String msg) {
        String copyTarget = d.hasValidMac() ? d.mac.toUpperCase(Locale.US) : d.ip;
        new AlertDialog.Builder(this)
                .setTitle("Added to Watchlist")
                .setMessage(msg + "\n\n" + OemHelper.getNativeBlockGuide())
                .setPositiveButton("Copy & Open Settings", (dialog, which) -> {
                    OemHelper.copyToClipboard(this, "Blocked Device", copyTarget);
                    OemHelper.openHotspotSettings(this);
                })
                .setNegativeButton("Done", null)
                .show();
    }

    private void renderBlockedList() {
        listBlockedContainer.removeAllViews();
        List<BlockedEntry> entries = storage.getBlockedEntries();
        tvCountBlocked.setText(String.valueOf(entries.size()));
        tvBlockedSubtitle.setText(entries.size() + " entry(s) • Watchlist & firewall rules");

        if (entries.isEmpty()) {
            emptyBlocked.setVisibility(View.VISIBLE);
            return;
        }
        emptyBlocked.setVisibility(View.GONE);
        LayoutInflater inflater = LayoutInflater.from(this);
        for (BlockedEntry e : entries) {
            View card = inflater.inflate(R.layout.item_blocked, listBlockedContainer, false);
            TextView tvLabel = card.findViewById(R.id.tv_blocked_label);
            TextView tvTarget = card.findViewById(R.id.tv_blocked_target);
            TextView tvMode = card.findViewById(R.id.tv_blocked_mode);
            Button btnUnblock = card.findViewById(R.id.btn_unblock_item);

            tvLabel.setText(e.label);
            tvTarget.setText(e.getTargetSummary());
            if ("ROOT_IPTABLES".equals(e.mode) && e.activeRule) {
                tvMode.setText("ACTIVE IPTABLES DROP");
                tvMode.setTextColor(getColor(R.color.danger));
            } else {
                tvMode.setText("WATCHLIST • ALERT ON CONNECT");
                tvMode.setTextColor(getColor(R.color.warning));
            }

            btnUnblock.setOnClickListener(v -> executor.execute(() -> {
                BlockerEngine.ActionResult res = BlockerEngine.unblockEntry(storage, e);
                runOnUiThread(() -> {
                    Toast.makeText(this, res.message, Toast.LENGTH_SHORT).show();
                    renderBlockedList();
                    renderDevices();
                });
            }));

            card.setOnClickListener(v -> {
                String val = e.hasValidMac() ? e.mac : e.ip;
                OemHelper.copyToClipboard(this, "Blocked Address", val);
            });

            listBlockedContainer.addView(card);
        }
    }

    private void showAddManualDialog() {
        View view = LayoutInflater.from(this).inflate(R.layout.dialog_add_manual, null);
        EditText etAddr = view.findViewById(R.id.manual_et_addr);
        EditText etLabel = view.findViewById(R.id.manual_et_label);

        new AlertDialog.Builder(this)
                .setView(view)
                .setPositiveButton("Block", (dialog, which) -> {
                    String addr = etAddr.getText().toString().trim();
                    String label = etLabel.getText().toString().trim();
                    executor.execute(() -> {
                        BlockerEngine.ActionResult res = BlockerEngine.blockManual(
                                storage, addr, label, BlockerEngine.isRootAvailableCached());
                        runOnUiThread(() -> {
                            Toast.makeText(this, res.message, Toast.LENGTH_LONG).show();
                            renderBlockedList();
                            renderDevices();
                        });
                    });
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void confirmUnblockAll() {
        List<BlockedEntry> entries = storage.getBlockedEntries();
        if (entries.isEmpty()) {
            Toast.makeText(this, "Blocklist is already empty", Toast.LENGTH_SHORT).show();
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("Unblock all devices?")
                .setMessage("This will remove all " + entries.size() + " entries and any active HotspotGuard firewall rules.")
                .setPositiveButton("Unblock All", (d, w) -> executor.execute(() -> {
                    for (BlockedEntry e : entries) {
                        BlockerEngine.unblockEntry(storage, e);
                    }
                    runOnUiThread(() -> {
                        Toast.makeText(this, "All devices unblocked", Toast.LENGTH_SHORT).show();
                        renderBlockedList();
                        renderDevices();
                    });
                }))
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void testRootAccess() {
        tvRootStatusDesc.setText("Checking root (su) access...");
        executor.execute(() -> {
            boolean ok = BlockerEngine.checkRootAccess(true);
            runOnUiThread(() -> {
                updateSettingsUi();
                Toast.makeText(this,
                        ok ? "Root ready! Real iptables blocking enabled."
                                : "No root access detected. Using Standard Watchlist + Settings assist.",
                        Toast.LENGTH_LONG).show();
            });
        });
    }

    private void updateSettingsUi() {
        boolean root = BlockerEngine.isRootAvailableCached();
        tvModeBadge.setText(root ? "Root Ready" : "Standard");
        tvModeBadge.setTextColor(getColor(root ? R.color.success : R.color.text_secondary));
        tvRootStatusDesc.setText(root
                ? "Root access verified. HotspotGuard can read full ARP/neighbor tables and apply real iptables DROP rules."
                : "Standard (Non-Root) mode. Devices are monitored safely; blocking uses Watchlist alerts + 1-tap Hotspot Settings assist.");

        swMonitor.setChecked(storage.isMonitorEnabled());
        swAlertNew.setChecked(storage.isAlertNewDevice());
        swAlertBlocked.setChecked(storage.isAlertBlockedDevice());
        swDemoMode.setChecked(storage.isDemoMode());
        int sec = storage.getRefreshIntervalSec();
        btnInterval.setText(sec == 0 ? "Manual" : sec + "s");

        tvOemTitle.setText("Native Block Guide (" + OemHelper.getManufacturerLabel() + ")");
        tvOemGuide.setText(OemHelper.getNativeBlockGuide());
    }

    private void forceLiveScan() {
        if (storage.isDemoMode()) {
            storage.setDemoMode(false);
            if (swDemoMode != null) swDemoMode.setChecked(false);
            Toast.makeText(this, "Exited DEMO mode — scanning real hotspot devices...", Toast.LENGTH_SHORT).show();
        }
        triggerScan();
    }

    private void styleBadge(TextView tv, String text, int fgColor, int bgColor) {
        tv.setVisibility(View.VISIBLE);
        tv.setText(text);
        tv.setTextColor(fgColor);
        android.graphics.drawable.GradientDrawable gd = new android.graphics.drawable.GradientDrawable();
        gd.setShape(android.graphics.drawable.GradientDrawable.RECTANGLE);
        gd.setColor(bgColor);
        gd.setCornerRadius(999f);
        tv.setBackground(gd);
    }

    private void showDiagnosticsDialog() {
        executor.execute(() -> {
            HotspotDetector.HotspotInfo hs = HotspotDetector.inspect(this);
            String msg = "Detected Hotspot: " + (hs.active ? "ACTIVE" : "OFF") + "\n"
                    + "Source: " + (hs.detectionSource.isEmpty() ? "—" : hs.detectionSource) + "\n"
                    + "Interface: " + (hs.iface.isEmpty() ? "—" : hs.iface) + "\n"
                    + "Gateway: " + (hs.gatewayIp.isEmpty() ? "—" : hs.gatewayIp + "/" + hs.prefixLength) + "\n"
                    + "Last Scan Method: " + latestScan.scanSource + "\n"
                    + "Root Mode: " + (BlockerEngine.isRootAvailableCached() ? "Yes" : "No") + "\n\n"
                    + "Interfaces:\n" + (hs.diagnostics.isEmpty() ? "None" : hs.diagnostics);
            runOnUiThread(() -> new AlertDialog.Builder(this)
                    .setTitle("Network Diagnostics")
                    .setMessage(msg)
                    .setPositiveButton("Copy", (d, w) -> OemHelper.copyToClipboard(this, "Diagnostics", msg))
                    .setNegativeButton("Close", null)
                    .show());
        });
    }

    private void exportHistoryJson() {
        String json = storage.getHistoryJsonPretty();
        Intent share = new Intent(Intent.ACTION_SEND);
        share.setType("text/plain");
        share.putExtra(Intent.EXTRA_SUBJECT, "HotspotGuard Device History");
        share.putExtra(Intent.EXTRA_TEXT, json);
        startActivity(Intent.createChooser(share, "Export device history"));
    }
}
