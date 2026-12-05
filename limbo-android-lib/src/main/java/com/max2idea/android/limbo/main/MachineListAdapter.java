package com.max2idea.android.limbo.main;

import android.content.Context;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.ImageView;
import android.widget.TextView;

import com.limbo.emu.lib.R;
import com.max2idea.android.limbo.machine.Machine;

import java.util.ArrayList;

public class MachineListAdapter extends BaseAdapter {

    public interface OnMachineActionListener {
        void onStart(String machineName);
        void onConfig(String machineName);
    }

    private final Context context;
    private final ArrayList<Machine> machines;
    private final OnMachineActionListener listener;

    public MachineListAdapter(Context context, ArrayList<Machine> machines,
                              OnMachineActionListener listener) {
        this.context = context;
        this.machines = machines;
        this.listener = listener;
    }

    @Override
    public int getCount() { return machines.size(); }

    @Override
    public Object getItem(int position) { return machines.get(position); }

    @Override
    public long getItemId(int position) { return position; }

    @Override
    public View getView(int position, View convertView, ViewGroup parent) {
        ViewHolder holder;
        if (convertView == null) {
            convertView = LayoutInflater.from(context)
                    .inflate(R.layout.machine_list_item, parent, false);
            holder = new ViewHolder(convertView);
            convertView.setTag(holder);
        } else {
            holder = (ViewHolder) convertView.getTag();
        }

        Machine m = machines.get(position);
        String name = m.getName() == null ? "" : m.getName();
        String arch = m.getArch();
        if (arch == null || arch.isEmpty()) {
            arch = "x86_64";
        }

        holder.name.setText(name);
        holder.arch.setText(context.getString(R.string.machine_meta,
                arch, m.getCpuNum(), m.getMemory()));

        final String machineName = name;

        convertView.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (listener != null) listener.onStart(machineName);
            }
        });
        holder.start.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (listener != null) listener.onStart(machineName);
            }
        });
        holder.more.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (listener != null) listener.onConfig(machineName);
            }
        });

        return convertView;
    }

    private static class ViewHolder {
        final TextView name;
        final TextView arch;
        final ImageView start;
        final ImageView more;

        ViewHolder(View v) {
            name = v.findViewById(R.id.machine_item_name);
            arch = v.findViewById(R.id.machine_item_arch);
            start = v.findViewById(R.id.machine_item_start);
            more = v.findViewById(R.id.machine_item_more);
        }
    }
}
