package com.brouken.player;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.Nullable;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.color.MaterialColors;

/**
 * The prompt that asks before the next episode: low on the right, over the credits that keep
 * playing, with Watch counting down and Cancel. A window of its own, as {@link ResumePrompt} is, so the
 * D-pad moves between the two answers and Back cancels instead of seeking the film behind it.
 */
final class NextEpisodeCard {

    interface Listener {
        /** Watch pressed, or the countdown ran out. */
        void onWatch();

        /** Cancel or Back. */
        void onCancel();
    }

    private final Dialog dialog;
    private final MaterialButton watch;
    @Nullable private final ResumePrompt.ProgressLine progress;
    private final int countdownSec;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Context ctx;
    private int remaining;
    private boolean done;
    private final Listener listener;

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (done) {
                return;
            }
            remaining--;
            if (remaining <= 0) {
                finish(true);
                return;
            }
            watch.setText(ctx.getString(R.string.next_episode_watch_in, remaining));
            if (progress != null) {
                progress.setShare(remaining / (float) countdownSec);
            }
            handler.postDelayed(this, 1000);
        }
    };

    /**
     * @param details      the series, episode number and date, when known
     * @param name         the episode title or the name of the file
     * @param countdownSec seconds before it moves on by itself; 0 waits for a press
     */
    static NextEpisodeCard show(final Activity activity, final UiMetrics ui,
                                @Nullable final CharSequence details, @Nullable final CharSequence name,
                                final int countdownSec, final Listener listener) {
        return new NextEpisodeCard(activity, ui, details, name, countdownSec, listener);
    }

    private NextEpisodeCard(final Activity activity, final UiMetrics ui,
                            @Nullable final CharSequence details, @Nullable final CharSequence name,
                            final int countdownSec, final Listener listener) {
        this.listener = listener;
        this.countdownSec = countdownSec;
        // Dark whatever the appearance choice: the ground is the film, never the app's.
        ctx = Dialogs.dialogContext(activity, false);
        final int ink = MaterialColors.getColor(ctx, R.attr.colorOnSurface, Color.WHITE);
        final int quiet = MaterialColors.getColor(ctx, R.attr.colorOnSurfaceVariant, Color.LTGRAY);

        final FrameLayout root = new FrameLayout(ctx);
        final int screenW = activity.getResources().getDisplayMetrics().widthPixels;
        final int screenH = activity.getResources().getDisplayMetrics().heightPixels;
        final View shade = new View(ctx);
        final GradientDrawable gradient = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR, new int[] {0xE6000000, 0xB3000000, 0x00000000});
        gradient.setGradientType(GradientDrawable.RADIAL_GRADIENT);
        gradient.setGradientCenter(1f, 1f);
        gradient.setGradientRadius(Math.max(screenW * 0.62f, screenH * 0.55f));
        shade.setBackground(gradient);
        root.addView(shade, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        final LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setGravity(Gravity.RIGHT);

        final TextView over = new TextView(ctx);
        over.setText(R.string.next_episode_title);
        over.setTextColor(quiet);
        over.setTextSize(TypedValue.COMPLEX_UNIT_SP, ui.textPanelRow());
        over.setGravity(Gravity.RIGHT);
        card.addView(over);

        if (!TextUtils.isEmpty(details)) {
            final TextView subtitle = new TextView(ctx);
            subtitle.setText(details);
            subtitle.setTextColor(quiet);
            subtitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, ui.textPanelRow());
            subtitle.setSingleLine(true);
            subtitle.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            subtitle.setGravity(Gravity.RIGHT);
            final LinearLayout.LayoutParams subtitleLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            subtitleLp.topMargin = ui.dp(4);
            card.addView(subtitle, subtitleLp);
        }

        if (!TextUtils.isEmpty(name)) {
            final TextView title = new TextView(ctx);
            title.setText(name);
            title.setTextColor(ink);
            title.setTextSize(TypedValue.COMPLEX_UNIT_SP, ui.textPromptTitle());
            title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            title.setMaxLines(2);
            title.setEllipsize(TextUtils.TruncateAt.END);
            title.setGravity(Gravity.RIGHT);
            ViewCompat.setAccessibilityHeading(title, true);
            final LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            titleLp.topMargin = ui.dp(4);
            card.addView(title, titleLp);
        }

        if (countdownSec > 0) {
            progress = new ResumePrompt.ProgressLine(ctx, ink, ui.dp(4), true);
            progress.setShare(1f);
            final LinearLayout.LayoutParams progressLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(4));
            progressLp.topMargin = ui.dp(12);
            card.addView(progress, progressLp);
        } else {
            progress = null;
        }

        dialog = new Dialog(activity, android.R.style.Theme_Translucent_NoTitleBar_Fullscreen);
        remaining = countdownSec;
        watch = ResumePrompt.answer(ctx, ui, countdownSec > 0
                ? ctx.getString(R.string.next_episode_watch_in, countdownSec)
                : ctx.getString(R.string.next_episode_watch), true, () -> finish(true));
        watch.setIconResource(R.drawable.ic_play_arrow_24dp);
        watch.setIconGravity(MaterialButton.ICON_GRAVITY_TEXT_START);
        watch.setIconTint(watch.getTextColors());
        final MaterialButton cancel = ResumePrompt.answer(ctx, ui, ctx.getString(R.string.next_episode_cancel), false,
                () -> finish(false));
        final LinearLayout answers = new LinearLayout(ctx);
        answers.setOrientation(LinearLayout.HORIZONTAL);
        answers.addView(watch);
        final LinearLayout.LayoutParams cancelLp = (LinearLayout.LayoutParams) cancel.getLayoutParams();
        cancelLp.setMarginStart(ui.dp(16));
        answers.addView(cancel, cancelLp);
        final LinearLayout.LayoutParams answersLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        answersLp.topMargin = ui.dp(20);
        card.addView(answers, answersLp);

        final int side = ResumePrompt.sideInset(ui);
        final int bottom = ResumePrompt.bottomInset(ui);
        final FrameLayout.LayoutParams cardLp = new FrameLayout.LayoutParams(
                ResumePrompt.contentWidth(ui, screenW), ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.RIGHT);
        cardLp.rightMargin = side;
        cardLp.bottomMargin = bottom;
        root.addView(card, cardLp);
        ViewCompat.setOnApplyWindowInsetsListener(root, (v, insets) -> {
            cardLp.bottomMargin = bottom + insets.getInsets(WindowInsetsCompat.Type.systemBars()).bottom;
            card.setLayoutParams(cardLp);
            return insets;
        });

        dialog.setContentView(root);
        dialog.setTitle(ctx.getString(R.string.next_episode_title));
        dialog.setOnCancelListener(d -> finish(false));
        final Window window = dialog.getWindow();
        if (window != null) {
            window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
            window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            // Only our local shade is needed; the credits keep playing behind it.
            window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
            window.setStatusBarColor(Color.TRANSPARENT);
            window.setNavigationBarColor(Color.TRANSPARENT);
            WindowCompat.setDecorFitsSystemWindows(window, false);
            if (Build.VERSION.SDK_INT >= 28) {
                window.getAttributes().layoutInDisplayCutoutMode =
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            }
        }
        // One press of OK watches; see ResumePrompt for why both are set.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            watch.setFocusedByDefault(true);
        }
        dialog.setOnShowListener(d -> watch.requestFocus());
        dialog.show();
        if (countdownSec > 0) {
            handler.postDelayed(tick, 1000);
        }
    }

    boolean isShowing() {
        return !done && dialog.isShowing();
    }

    /** Takes the card away without an answer: the episode changed under it, or the player is closing. */
    void dismiss() {
        done = true;
        handler.removeCallbacks(tick);
        if (dialog.isShowing()) {
            dialog.dismiss();
        }
    }

    private void finish(final boolean watchNext) {
        if (done) {
            return;
        }
        dismiss();
        if (watchNext) {
            listener.onWatch();
        } else {
            listener.onCancel();
        }
    }

}
