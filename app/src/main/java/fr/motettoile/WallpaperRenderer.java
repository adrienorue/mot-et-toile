package fr.motettoile;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.text.LineBreaker;
import android.os.Build;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.text.TextUtils;



public final class WallpaperRenderer {
    private static final int PAPER = Color.rgb(250, 247, 239);
    private static final int INK = Color.rgb(36, 31, 25);
    private static final int BRONZE = Color.rgb(115, 77, 41);
    private static final int ATTRIBUTION = Color.rgb(103, 101, 98);
    private static final Typeface SERIF = Typeface.create("serif", Typeface.NORMAL);
    private static final Typeface ITALIC = Typeface.create("serif", Typeface.ITALIC);
    private static final Typeface CATEGORY = Typeface.create("sans-serif-medium", Typeface.NORMAL);

    private WallpaperRenderer() { }

    public static void draw(Canvas canvas, Bitmap artImage, String word, String category,
                            String definition, String artwork, String artist, boolean lockLayout, boolean lowLayout, boolean fit) {
        draw(canvas, canvas.getWidth(), canvas.getHeight(), artImage, word, category,
                definition, artwork, artist, lockLayout, lowLayout, fit);
    }

    public static void draw(Canvas canvas, int width, int height, Bitmap artImage, String word,
                            String category, String definition, String artwork, String artist,
                            boolean lockLayout, boolean lowLayout, boolean fit) {
        if (width <= 0 || height <= 0) {
            return;
        }
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        if (fit) canvas.drawColor(0xff20231f);
        else drawBackdrop(canvas, width, height, paint, artImage);

        float designWidth = Math.min(width, height * 0.66f);
        float unit = designWidth / 420f;
        if (lowLayout && height > width) {
            drawLowLabel(canvas, width, height, paint, safe(word), safe(definition),
                    safe(artwork), safe(artist), fit ? artImage : null);
            return;
        }
        float cardWidth = designWidth * 0.85f;
        float margin = 24f * unit;
        float textWidth = cardWidth - 2f * margin;
        float roundedCorner = 2f * unit;

        String label = safe(category).trim();
        StaticLayout categoryLayout = textLayout(label, CATEGORY, 12f * unit, BRONZE, textWidth, 1, 1f);
        StaticLayout termLayout = titleLayout(safe(word), designWidth, textWidth, unit);
        StaticLayout definitionLayout = textLayout(safe(definition), SERIF, 20f * unit, INK,
                textWidth, 5, 1.12f);
        StaticLayout[] credits = creditLayouts(safe(artwork).trim(), safe(artist).trim(), textWidth, unit);

        float ruleGap = 12f * unit;
        float categoryHeight = label.isEmpty() ? 0f : categoryLayout.getHeight() + 8f * unit;
        float creditHeight = credits.length == 0 ? 0f : ruleGap * 2f;
        for (StaticLayout credit : credits) {
            creditHeight += credit.getHeight();
        }
        float cardHeight = 2f * margin + categoryHeight + termLayout.getHeight()
                + 8f * unit + definitionLayout.getHeight() + creditHeight;
        float left = (width - cardWidth) / 2f;
        float preferredTop = height * (lockLayout ? 0.56f : 0.45f);
        float bottomInset = height * (lockLayout ? 0.15f : 0.09f);
        float top = Math.max(12f * unit, Math.min(preferredTop, height - bottomInset - cardHeight));
        if (fit) fitAbove(canvas, paint, artImage, width, top, lockLayout);
        RectF card = new RectF(left, top, left + cardWidth, top + cardHeight);

        paint.setColor(PAPER);
        canvas.drawRoundRect(card, roundedCorner, roundedCorner, paint);

        float cursor = top + margin;
        float center = width / 2f;
        if (!label.isEmpty()) {
            drawLayout(canvas, categoryLayout, center, cursor);
            cursor += categoryHeight;
        }
        drawLayout(canvas, termLayout, center, cursor);
        cursor += termLayout.getHeight() + 8f * unit;
        drawLayout(canvas, definitionLayout, center, cursor);
        cursor += definitionLayout.getHeight();
        if (credits.length > 0) {
            cursor += ruleGap;
            paint.setColor(0x77835F3E);
            canvas.drawLine(center - 16f * unit, cursor, center + 16f * unit, cursor, paint);
            cursor += ruleGap;
            for (StaticLayout credit : credits) {
                drawLayout(canvas, credit, center, cursor);
                cursor += credit.getHeight();
            }
        }
    }

    // Keep the text below a tall two-line clock. Reflow before reducing type.
    private static void drawLowLabel(Canvas canvas, int width, int height, Paint paint,
                                     String word, String definition, String title, String artist, Bitmap whole) {
        float unit = width / 360f;
        float inner = width - 48 * unit;
        float bottom = height * 0.96f;
        for (int step = 0; step <= 8; step++) {
            float scale = unit * (1f - step * 0.045f);
            StaticLayout heading = textLayout(word, SERIF, 24 * scale, INK, inner, 2, 1f);
            StaticLayout meaning = textLayout(definition, SERIF, 16 * scale, INK, inner, 6, 1f);
            StaticLayout[] credits = creditLayouts(title, artist, inner, scale * 0.91f);
            float total = heading.getHeight() + meaning.getHeight() + 24 * scale;
            for (StaticLayout line : credits) total += line.getHeight();
            if (total > height * 0.17f && step < 8) continue;
            float y = bottom - total;
            fitAbove(canvas, paint, whole, width, y, true);
            float center = width / 2f;
            paint.setColor(PAPER);
            canvas.drawRoundRect(12 * unit, y, width - 12 * unit, bottom, 2 * unit, 2 * unit, paint);
            y += 8 * scale;
            drawLayout(canvas, heading, center, y);
            y += heading.getHeight() + 4 * scale;
            drawLayout(canvas, meaning, center, y);
            y += meaning.getHeight() + 4 * scale;
            for (StaticLayout line : credits) {
                drawLayout(canvas, line, center, y);
                y += line.getHeight();
            }
            return;
        }
    }

    private static StaticLayout[] creditLayouts(String artwork, String artist, float width, float unit) {
        float size = 14f * unit;
        if (artwork.isEmpty() && artist.isEmpty()) {
            return new StaticLayout[0];
        }
        if (artwork.isEmpty() || artist.isEmpty()) {
            return new StaticLayout[]{textLayout(artwork + artist, ITALIC, size, ATTRIBUTION, width, 2, 1.05f)};
        }
        TextPaint measure = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        measure.setTypeface(ITALIC);
        measure.setTextSize(size);
        String inline = artwork + " · " + artist;
        if (measure.measureText(inline) <= width - 1f) {
            return new StaticLayout[]{textLayout(inline, ITALIC, size, ATTRIBUTION, width, 1, 1.05f)};
        }
        return new StaticLayout[]{
                textLayout(artwork, ITALIC, size, ATTRIBUTION, width, 2, 1.05f),
                textLayout(artist, ITALIC, size, ATTRIBUTION, width, 2, 1.05f)
        };
    }

    private static void fitAbove(Canvas canvas, Paint paint, Bitmap image, int width, float bottom, boolean reserveClock) {
        if (image == null || image.isRecycled() || bottom <= 0) return;
        float gap = Math.min(width * 0.035f, bottom * 0.04f);
        float height = canvas.getHeight();
        float start = reserveClock && height > width ? height * 0.25f : 0f;
        float available = bottom - gap - start;
        if (available <= 0f) return;
        float scale = Math.min((float) width / image.getWidth(), available / image.getHeight());
        float w = image.getWidth() * scale;
        float h = image.getHeight() * scale;
        float x = (width - w) / 2f;
        // Leave surplus space above the painting for the system clock.
        float y = start + available - h;
        canvas.drawBitmap(image, null, new RectF(x, y, x + w, y + h), paint);
    }

    private static void drawBackdrop(Canvas canvas, int width, int height, Paint paint, Bitmap image) {
        if (image != null && !image.isRecycled()) {
            float scale = Math.max((float) width / image.getWidth(), (float) height / image.getHeight());
            float drawnWidth = image.getWidth() * scale;
            float drawnHeight = image.getHeight() * scale;
            float left = (width - drawnWidth) / 2f;
            float top = (height - drawnHeight) / 2f;
            canvas.drawBitmap(image, null, new RectF(left, top, left + drawnWidth, top + drawnHeight), paint);
        } else {
            paint.setColor(0xff27342b);
            canvas.drawRect(0f, 0f, width, height, paint);
        }
        paint.setShader(new LinearGradient(0f, 0f, 0f, height,
                new int[]{0x6B1B1615, 0x06100B08, 0x0B100B08, 0x30120E0C},
                new float[]{0f, 0.30f, 0.53f, 1f}, Shader.TileMode.CLAMP));
        canvas.drawRect(0f, 0f, width, height, paint);
        paint.setShader(null);
    }

    private static StaticLayout titleLayout(String word, float designWidth, float textWidth, float unit) {
        float size = Math.min(51f * unit, designWidth * 0.129f);
        TextPaint measure = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        measure.setTypeface(SERIF);
        measure.setTextSize(size);
        float measured = measure.measureText(word);
        if (measured > textWidth) {
            size = Math.max(34f * unit, size * textWidth / measured);
        }
        return textLayout(word, SERIF, size, INK, textWidth, 3, 1.02f);
    }

    private static StaticLayout textLayout(String text, Typeface typeface, float size, int color,
                                           float width, int maxLines, float lineHeight) {
        TextPaint paint = new TextPaint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
        paint.setTypeface(typeface);
        paint.setTextSize(size);
        paint.setColor(color);
        StaticLayout.Builder builder = StaticLayout.Builder.obtain(text, 0, text.length(), paint,
                        Math.max(1, (int) width))
                .setAlignment(Layout.Alignment.ALIGN_CENTER)
                .setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NONE)
                .setIncludePad(true)
                .setEllipsize(TextUtils.TruncateAt.END)
                .setMaxLines(maxLines)
                .setLineSpacing(0f, lineHeight);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            builder.setBreakStrategy(LineBreaker.BREAK_STRATEGY_BALANCED);
        }
        return builder.build();
    }

    private static void drawLayout(Canvas canvas, StaticLayout layout, float center, float top) {
        canvas.save();
        canvas.translate(center - layout.getWidth() / 2f, top);
        layout.draw(canvas);
        canvas.restore();
    }

    private static String safe(String value) {
        return value == null ? "" : value;
    }
}
