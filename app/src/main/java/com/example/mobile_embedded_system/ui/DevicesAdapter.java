package com.example.mobile_embedded_system.ui;

import android.content.Context;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.DiffUtil;
import androidx.recyclerview.widget.ListAdapter;
import androidx.recyclerview.widget.RecyclerView;

import com.example.mobile_embedded_system.R;
import com.example.mobile_embedded_system.data.local.DeviceEntity;

import java.util.Objects;

/**
 * Список устройств сети: серийный номер, закреплённый боец, последний сигнал.
 * Долгое нажатие на строке запускает переназначение, кнопка справа открывает настройку датчиков.
 */
public class DevicesAdapter extends ListAdapter<DeviceEntity, DevicesAdapter.Holder> {

    /** Устройство без сигнала дольше этого срока рисуется серым индикатором. */
    private static final long ONLINE_WINDOW_MS = 2 * 60 * 1000L;

    public interface Listener {
        void onConfigure(DeviceEntity device);

        void onReassign(DeviceEntity device);
    }

    private static final DiffUtil.ItemCallback<DeviceEntity> DIFF = new DiffUtil.ItemCallback<DeviceEntity>() {
        @Override
        public boolean areItemsTheSame(@NonNull DeviceEntity a, @NonNull DeviceEntity b) {
            return a.id.equals(b.id);
        }

        @Override
        public boolean areContentsTheSame(@NonNull DeviceEntity a, @NonNull DeviceEntity b) {
            return a.serial == b.serial
                    && a.lastSeenMs == b.lastSeenMs
                    && Objects.equals(a.subjectId, b.subjectId)
                    && Objects.equals(a.networkId, b.networkId);
        }
    };

    private final DeviceUiText.SubjectNames names;
    private final Listener listener;
    private boolean reassignEnabled = true;

    public DevicesAdapter(DeviceUiText.SubjectNames names, Listener listener) {
        super(DIFF);
        this.names = names;
        this.listener = listener;
    }

    /** Права на переназначение (TelemetryViewModel.canManageDevices): без них долгое нажатие молчит. */
    public void setReassignEnabled(boolean enabled) {
        if (reassignEnabled != enabled) {
            reassignEnabled = enabled;
            notifyDataSetChanged();
        }
    }

    @NonNull
    @Override
    public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View view = LayoutInflater.from(parent.getContext()).inflate(R.layout.item_device_row, parent, false);
        return new Holder(view);
    }

    @Override
    public void onBindViewHolder(@NonNull Holder holder, int position) {
        DeviceEntity device = getItem(position);
        Context context = holder.itemView.getContext();
        long now = System.currentTimeMillis();

        holder.serial.setText(context.getString(R.string.devices_row_serial_format, device.serial));
        holder.subject.setText(context.getString(R.string.devices_row_subject_format, names.label(device.subjectId)));
        holder.lastSeen.setText(context.getString(R.string.devices_row_last_seen_format,
                DeviceUiText.lastSeenAge(device.lastSeenMs, now)));

        boolean online = device.lastSeenMs > 0 && now - device.lastSeenMs <= ONLINE_WINDOW_MS;
        holder.indicator.setBackgroundColor(ThemeManager.color(context,
                online ? R.attr.appStatusOk : R.attr.appStatusOffline));

        holder.configure.setOnClickListener(v -> listener.onConfigure(device));
        if (reassignEnabled) {
            holder.itemView.setOnLongClickListener(v -> {
                listener.onReassign(device);
                return true;
            });
        } else {
            holder.itemView.setOnLongClickListener(null);
            holder.itemView.setLongClickable(false);
        }
    }

    static final class Holder extends RecyclerView.ViewHolder {
        final View indicator;
        final TextView serial;
        final TextView subject;
        final TextView lastSeen;
        final TextView configure;

        Holder(@NonNull View itemView) {
            super(itemView);
            indicator = itemView.findViewById(R.id.viewDeviceIndicator);
            serial = itemView.findViewById(R.id.textDeviceSerial);
            subject = itemView.findViewById(R.id.textDeviceSubject);
            lastSeen = itemView.findViewById(R.id.textDeviceLastSeen);
            configure = itemView.findViewById(R.id.btnDeviceConfigure);
        }
    }
}
