package com.example.mobile_embedded_system.ui;

import android.graphics.Bitmap;
import android.graphics.Color;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.EncodeHintType;
import com.google.zxing.WriterException;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel;

import java.util.EnumMap;
import java.util.Map;

/**
 * QR кода подключения MES2. Код — ASCII (префикс и base64url) длиной до {@code EnrollmentCodec.MAX_CODE_CHARS},
 * поэтому нужен самый плотный QR: байтовый режим, уровень коррекции L (код показывают с экрана вплотную, а не
 * печатают, запас на повреждения не нужен), поля 2 модуля. Версия 40 при уровне L вмещает 2953 байта; берём 2900, на самом пределе encoder zxing отказывает.
 *
 * <p>Матрица и проверка размера не зависят от Android ({@link #fits}, {@link #matrix}) и проверяются на JVM;
 * {@link #encode} только рисует матрицу в {@link Bitmap}.
 */
public final class QrCodes {

    /** Предел байтового режима QR версии 40, уровень L. */
    public static final int MAX_BYTES = 2900;

    /** Ширина полей вокруг кода в модулях (стандарт требует 4, считыватели на экране справляются с 2). */
    static final int QUIET_ZONE_MODULES = 2;

    private QrCodes() {
    }

    /** Помещается ли текст в один QR: непустой, только ASCII (байты = символы), не длиннее {@link #MAX_BYTES}. */
    public static boolean fits(String text) {
        if (text == null || text.isEmpty() || text.length() > MAX_BYTES) {
            return false;
        }
        for (int i = 0; i < text.length(); i++) {
            if (text.charAt(i) > 0x7E || text.charAt(i) < 0x20) {
                return false;
            }
        }
        return true;
    }

    /**
     * Матрица модулей вместе с полями, один пиксель матрицы на модуль.
     *
     * @throws IllegalArgumentException текст не помещается ({@link #fits})
     */
    public static BitMatrix matrix(String text) {
        if (!fits(text)) {
            throw new IllegalArgumentException("Текст не помещается в QR: " + (text == null ? "null" : text.length() + " символов"));
        }
        Map<EncodeHintType, Object> hints = new EnumMap<>(EncodeHintType.class);
        hints.put(EncodeHintType.ERROR_CORRECTION, ErrorCorrectionLevel.L);
        hints.put(EncodeHintType.MARGIN, QUIET_ZONE_MODULES);
        hints.put(EncodeHintType.CHARACTER_SET, "ISO-8859-1");
        try {
            // Нулевой размер: на выходе ровно модули и поля, масштабируем сами целым числом пикселей на модуль.
            return new QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0, hints);
        } catch (WriterException e) {
            throw new IllegalArgumentException("QR не построен: " + e.getMessage(), e);
        }
    }

    /** Целое число пикселей на модуль, при котором матрица не больше {@code sizePx}; не меньше 1. */
    public static int scaleFor(int matrixWidth, int sizePx) {
        return Math.max(1, sizePx / Math.max(1, matrixWidth));
    }

    /**
     * Чёрно-белый QR не шире {@code sizePx}: целый масштаб, без сглаживания (граница модуля остаётся резкой).
     * Показывать в ImageView со {@code scaleType="center"}: любое масштабирование размоет модули.
     */
    public static Bitmap encode(String text, int sizePx) {
        BitMatrix matrix = matrix(text);
        int scale = scaleFor(matrix.getWidth(), sizePx);
        int width = matrix.getWidth() * scale;
        int height = matrix.getHeight() * scale;
        int[] pixels = new int[width * height];
        for (int y = 0; y < height; y++) {
            int row = y / scale;
            for (int x = 0; x < width; x++) {
                pixels[y * width + x] = matrix.get(x / scale, row) ? Color.BLACK : Color.WHITE;
            }
        }
        Bitmap bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        bitmap.setPixels(pixels, 0, width, 0, 0, width, height);
        return bitmap;
    }
}
