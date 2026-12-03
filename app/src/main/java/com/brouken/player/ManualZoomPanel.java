package com.brouken.player;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.graphics.Color;
import android.util.TypedValue;
import android.view.KeyEvent;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.core.content.ContextCompat;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.color.MaterialColors;
import com.google.android.material.slider.LabelFormatter;
import com.google.android.material.slider.Slider;

import java.text.NumberFormat;

final class ManualZoomPanel {
    interface Listener {
        void onZoomChanged(ManualZoom zoom);
    }

    static Dialog create(Activity activity, UiMetrics ui, ManualZoom initial, Listener listener) {
        final Context context = Dialogs.dialogContext(activity);
        final String title = context.getString(R.string.video_manual_zoom);
        final LinearLayout column = new LinearLayout(context);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setPadding(ui.dp(16), ui.dp(8), ui.dp(16), ui.dp(8));

        final TextView header = new TextView(context);
        header.setText(title);
        header.setTextColor(MaterialColors.getColor(context, R.attr.colorOnSurface, Color.WHITE));
        header.setTextSize(TypedValue.COMPLEX_UNIT_SP, ui.textTitle());
        final MaterialButton reset = Dialogs.headerAction(context, ui,
                context.getString(R.string.skip_offset_reset));
        column.addView(Dialogs.pickerHeader(context, ui, header, null, reset));

        final Slider zoom = addSlider(column, ui, R.string.video_zoom_uniform, initial.zoom);
        final Slider width = addSlider(column, ui, R.string.video_zoom_width, initial.width);
        final Slider height = addSlider(column, ui, R.string.video_zoom_height, initial.height);
        final Runnable apply = () -> listener.onZoomChanged(new ManualZoom(
                (int) zoom.getValue(), (int) width.getValue(), (int) height.getValue()));
        for (final Slider slider : new Slider[]{zoom, width, height}) {
            slider.addOnChangeListener((view, percent, fromUser) -> {
                if (fromUser) {
                    apply.run();
                }
            });
            slider.setOnKeyListener((view, keyCode, event) -> {
                if (keyCode != KeyEvent.KEYCODE_DPAD_LEFT && keyCode != KeyEvent.KEYCODE_DPAD_RIGHT) {
                    return false;
                }
                if (event.getAction() == KeyEvent.ACTION_DOWN) {
                    final boolean right = keyCode == KeyEvent.KEYCODE_DPAD_RIGHT;
                    final boolean rtl = view.getLayoutDirection() == View.LAYOUT_DIRECTION_RTL;
                    final float current = slider.getValue();
                    final float next = Math.max(ManualZoom.MIN, Math.min(ManualZoom.MAX,
                            current + (right != rtl ? 1 : -1)));
                    if (next != current) {
                        slider.setValue(next);
                        apply.run();
                    }
                }
                return true;
            });
        }
        reset.setOnClickListener(view -> {
            zoom.setValue(ManualZoom.FIT.zoom);
            width.setValue(ManualZoom.FIT.width);
            height.setValue(ManualZoom.FIT.height);
            apply.run();
        });

        final ScrollView scroller = new ScrollView(context);
        scroller.addView(column);
        final Dialog dialog = new Dialog(activity, android.R.style.Theme_Translucent_NoTitleBar);
        Dialogs.pickerWindow(activity, ui, dialog, scroller);
        dialog.setTitle(title);
        zoom.post(zoom::requestFocus);
        return dialog;
    }

    private static Slider addSlider(LinearLayout column, UiMetrics ui, int labelRes, int initial) {
        final Context context = column.getContext();
        final String label = context.getString(labelRes);
        final NumberFormat percent = NumberFormat.getPercentInstance(
                context.getResources().getConfiguration().getLocales().get(0));
        final TextView caption = new TextView(context);
        caption.setTextSize(TypedValue.COMPLEX_UNIT_SP, ui.textPanelRow());
        caption.setTextColor(MaterialColors.getColor(context, R.attr.colorOnSurface, Color.WHITE));
        column.addView(caption);

        final Slider slider = new Slider(context);
        slider.setContentDescription(label);
        slider.setValueFrom(ManualZoom.MIN);
        slider.setValueTo(ManualZoom.MAX);
        slider.setStepSize(1f);
        slider.setValue(initial);
        slider.setTickVisible(false);
        slider.setLabelBehavior(LabelFormatter.LABEL_GONE);
        slider.setHaloTintList(ContextCompat.getColorStateList(context, R.color.focus_halo));
        caption.setText(context.getString(R.string.video_zoom_value, label, percent.format(initial / 100d)));
        slider.addOnChangeListener((view, value, fromUser) ->
                caption.setText(context.getString(R.string.video_zoom_value, label, percent.format(value / 100d))));
        column.addView(slider);
        return slider;
    }
}
