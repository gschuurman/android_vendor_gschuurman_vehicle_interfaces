package com.gschuurman.carmusic;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.text.TextUtils;

import java.io.File;
import java.util.List;

/** Draws covers: a generated one for music without art, and collages for playlists. */
final class CoverArt {
    static final int SIZE_PX = 512;

    /** Muted, dark tones that keep white text readable; picked by the title's hash. */
    private static final int[] COLORS = {
            0xFF37474F, 0xFF4E342E, 0xFF283593, 0xFF00695C, 0xFF6A1B9A,
            0xFF2E7D32, 0xFFAD1457, 0xFF1565C0, 0xFFEF6C00, 0xFF5D4037};
    private static final int PADDING = 44;

    private CoverArt() {
    }

    /**
     * A cover with the title (and the artist below it) on a colour picked from the title, so the
     * same album always looks the same. Text follows the script's direction (right-to-left too).
     */
    static Bitmap generated(Context context, String title, String subtitle) {
        final Bitmap bitmap = Bitmap.createBitmap(SIZE_PX, SIZE_PX, Bitmap.Config.ARGB_8888);
        final Canvas canvas = new Canvas(bitmap);
        final String name = title == null ? "" : title;
        canvas.drawColor(COLORS[Math.floorMod(name.hashCode(), COLORS.length)]);

        // A large, faint note in the corner
        final Drawable note = context.getDrawable(R.drawable.ic_music);
        if (note != null) {
            note.setTint(Color.WHITE);
            note.setAlpha(40);
            final int s = SIZE_PX / 2;
            note.setBounds(SIZE_PX - s - PADDING / 2, SIZE_PX - s - PADDING / 2,
                    SIZE_PX - PADDING / 2, SIZE_PX - PADDING / 2);
            note.draw(canvas);
        }

        final int width = SIZE_PX - 2 * PADDING;
        final TextPaint titlePaint = new TextPaint(TextPaint.ANTI_ALIAS_FLAG);
        titlePaint.setColor(Color.WHITE);
        titlePaint.setTextSize(60);
        titlePaint.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        final StaticLayout titleLayout = text(name, titlePaint, width, 4);

        StaticLayout subtitleLayout = null;
        if (!TextUtils.isEmpty(subtitle)) {
            final TextPaint subtitlePaint = new TextPaint(TextPaint.ANTI_ALIAS_FLAG);
            subtitlePaint.setColor(Color.WHITE);
            subtitlePaint.setAlpha(200);
            subtitlePaint.setTextSize(38);
            subtitleLayout = text(subtitle, subtitlePaint, width, 2);
        }

        canvas.save();
        canvas.translate(PADDING, PADDING);
        titleLayout.draw(canvas);
        if (subtitleLayout != null) {
            canvas.translate(0, titleLayout.getHeight() + 16);
            subtitleLayout.draw(canvas);
        }
        canvas.restore();
        return bitmap;
    }

    /** Four covers in a 2x2 grid. */
    static Bitmap collage(List<File> covers) {
        final Bitmap bitmap = Bitmap.createBitmap(SIZE_PX, SIZE_PX, Bitmap.Config.ARGB_8888);
        final Canvas canvas = new Canvas(bitmap);
        final int half = SIZE_PX / 2;
        for (int i = 0; i < 4 && i < covers.size(); ++i) {
            final Bitmap cover = BitmapFactory.decodeFile(covers.get(i).getPath());
            if (cover == null) continue;
            final int x = (i % 2) * half, y = (i / 2) * half;
            canvas.drawBitmap(cover, centerSquare(cover), new Rect(x, y, x + half, y + half), null);
        }
        return bitmap;
    }

    private static Rect centerSquare(Bitmap b) {
        final int s = Math.min(b.getWidth(), b.getHeight());
        final int x = (b.getWidth() - s) / 2, y = (b.getHeight() - s) / 2;
        return new Rect(x, y, x + s, y + s);
    }

    private static StaticLayout text(String text, TextPaint paint, int width, int maxLines) {
        return StaticLayout.Builder.obtain(text, 0, text.length(), paint, width)
                .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                .setMaxLines(maxLines)
                .setEllipsize(TextUtils.TruncateAt.END)
                .build();
    }
}
