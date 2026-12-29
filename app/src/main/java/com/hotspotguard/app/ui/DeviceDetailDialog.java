package com.hotspotguard.app.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import com.hotspotguard.app.R;
import com.hotspotguard.app.data.AppStorage;
import com.hotspotguard.app.model.ConnectedDevice;
import com.hotspotguard.app.net.ClientScanner;
import com.hotspotguard.app.net.OemHelper;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.ExecutorService;

public class DeviceDetailDialog {

    public interface Callback {
        void onToggleBlock(ConnectedDevice device);
        void onSaved();
    }

    public static void show(Activity activity,
                            AppStorage storage,
                            ExecutorService executor,
                            ConnectedDevice device,
                            Callback callback) {
        View view = LayoutInflater.from(activity).inflate(R.layout.dialog_device_detail, null);

        TextView tvTitle = view.findViewById(R.id.dlg_title);
        TextView tvDetails = view.findViewById(R.id.dlg_details_text);
        EditText etNick = view.findViewById(R.id.dlg_et_nickname);
        EditText etNote = view.findViewById(R.id.dlg_et_note);
        Switch swTrusted = view.findViewById(R.id.dlg_sw_trusted);
        Button btnCopyIp = view.findViewById(R.id.dlg_btn_copy_ip);
        Button btnCopyMac = view.findViewById(R.id.dlg_btn_copy_mac);
        Button btnPing = view.findViewById(R.id.dlg_btn_ping);
        TextView tvPingResult = view.findViewById(R.id.dlg_ping_result);
        Button btnBlock = view.findViewById(R.id.dlg_btn_block);
        Button btnSave = view.findViewById(R.id.dlg_btn_save);

        tvTitle.setText(device.getDisplayName() + (device.sample ? "  [DEMO]" : ""));

        SimpleDateFormat fmt = new SimpleDateFormat("dd MMM, hh:mm:ss a", Locale.getDefault());
        String macLine = device.hasValidMac()
                ? device.mac.toUpperCase(Locale.US) + (device.isRandomizedMac() ? " (Private/Random)" : "")
                : "Restricted (Android 10+ OS privacy)";
        String hostLine = (device.hostname == null || device.hostname.isEmpty()) ? "—" : device.hostname;
        String ifaceLine = (device.iface == null || device.iface.isEmpty()) ? "—" : device.iface;
        String methodLine = (device.discoveryMethod == null || device.discoveryMethod.isEmpty()) ? "—" : device.discoveryMethod;
        String serviceLine = (device.serviceInfo == null || device.serviceInfo.isEmpty()) ? "" : "\nService    : " + device.serviceInfo;
        String rttLine = device.latencyMs >= 0 ? device.latencyMs + " ms" : "—";
        String duration = formatDuration(Math.max(0, device.lastSeenMs - device.firstSeenMs));

        String info = "IP Address : " + device.ip + "\n"
                + "MAC Address: " + macLine + "\n"
                + "Vendor     : " + device.vendor + "\n"
                + "Hostname   : " + hostLine + "\n"
                + "Interface  : " + ifaceLine + "\n"
                + "Found Via  : " + methodLine + serviceLine + "\n"
                + "Status     : " + device.state + " (" + rttLine + ")\n"
                + "First Seen : " + fmt.format(new Date(device.firstSeenMs)) + "\n"
                + "Last Seen  : " + fmt.format(new Date(device.lastSeenMs)) + "\n"
                + "Seen For   : " + duration;
        tvDetails.setText(info);

        etNick.setText(device.customName == null ? "" : device.customName);
        etNote.setText(device.note == null ? "" : device.note);
        swTrusted.setChecked(device.trusted);

        btnCopyIp.setOnClickListener(v -> OemHelper.copyToClipboard(activity, "Device IP", device.ip));
        btnCopyMac.setEnabled(device.hasValidMac());
        btnCopyMac.setAlpha(device.hasValidMac() ? 1f : 0.45f);
        btnCopyMac.setOnClickListener(v -> OemHelper.copyToClipboard(activity, "Device MAC", device.mac));

        btnPing.setOnClickListener(v -> {
            tvPingResult.setVisibility(View.VISIBLE);
            tvPingResult.setText("Pinging " + device.ip + "...");
            btnPing.setEnabled(false);
            executor.execute(() -> {
                if (device.sample) {
                    int sampleRtt = Math.max(4, device.latencyMs);
                    activity.runOnUiThread(() -> {
                        tvPingResult.setText("Sample ping: reachable in " + sampleRtt + " ms (DEMO)");
                        btnPing.setEnabled(true);
                    });
                    return;
                }
                int rtt = ClientScanner.pingOnceMs(device.ip, 800);
                activity.runOnUiThread(() -> {
                    if (rtt >= 0) {
                        device.latencyMs = rtt;
                        tvPingResult.setText("Reachable: responded in " + rtt + " ms");
                    } else {
                        tvPingResult.setText("No response (device may be sleeping or blocking probes)");
                    }
                    btnPing.setEnabled(true);
                });
            });
        });

        AlertDialog dialog = new AlertDialog.Builder(activity)
                .setView(view)
                .create();

        if (device.blocked) {
            btnBlock.setText("Unblock Device");
            btnBlock.setTextColor(activity.getColor(R.color.accent_text));
            btnBlock.setBackgroundResource(R.drawable.bg_btn_secondary);
        } else {
            btnBlock.setText("Block Device");
        }

        btnBlock.setOnClickListener(v -> {
            dialog.dismiss();
            callback.onToggleBlock(device);
        });

        btnSave.setOnClickListener(v -> {
            String key = device.getStableKey();
            String nick = etNick.getText().toString().trim();
            String note = etNote.getText().toString().trim();
            boolean trusted = swTrusted.isChecked();

            storage.setNickname(key, nick);
            storage.setNote(key, note);
            storage.setTrusted(key, trusted);

            device.customName = nick;
            device.note = note;
            device.trusted = trusted;

            Toast.makeText(activity, "Device details saved", Toast.LENGTH_SHORT).show();
            dialog.dismiss();
            callback.onSaved();
        });

        dialog.show();
    }

    private static String formatDuration(long ms) {
        long sec = ms / 1000L;
        if (sec < 60) return sec + "s";
        long min = sec / 60L;
        if (min < 60) return min + "m " + (sec % 60) + "s";
        long hr = min / 60L;
        return hr + "h " + (min % 60) + "m";
    }
}
