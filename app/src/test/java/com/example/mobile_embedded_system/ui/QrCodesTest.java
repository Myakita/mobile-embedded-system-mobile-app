package com.example.mobile_embedded_system.ui;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import com.google.zxing.BinaryBitmap;
import com.google.zxing.DecodeHintType;
import com.google.zxing.LuminanceSource;
import com.google.zxing.RGBLuminanceSource;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.qrcode.QRCodeReader;

import org.junit.Test;

import java.util.Collections;
import java.util.Random;

/** Чистая часть QR кода подключения: что помещается, размер матрицы, обратное считывание. */
public class QrCodesTest {

    private static final String BASE64URL = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_";

    /** Строка вида кода подключения: префикс и случайный base64url заданной длины. */
    private static String fakeCode(int length, long seed) {
        Random random = new Random(seed);
        StringBuilder sb = new StringBuilder("MES2.");
        while (sb.length() < length) {
            sb.append(BASE64URL.charAt(random.nextInt(BASE64URL.length())));
        }
        return sb.toString();
    }

    @Test
    public void codeOf2500CharactersEncodesIntoAMatrix() {
        String code = fakeCode(2500, 1L);
        assertEquals(2500, code.length());
        assertTrue(QrCodes.fits(code));
        BitMatrix matrix = QrCodes.matrix(code);
        // Версия 40 — 177 модулей; короче код — меньше версия, но не меньше 21.
        assertTrue(matrix.getWidth() >= 21 + 2 * QrCodes.QUIET_ZONE_MODULES);
        assertTrue(matrix.getWidth() <= 177 + 2 * QrCodes.QUIET_ZONE_MODULES);
        assertEquals(matrix.getWidth(), matrix.getHeight());
    }

    @Test
    public void limitIsTheByteModeCapacityOfVersion40() {
        assertTrue(QrCodes.fits(fakeCode(QrCodes.MAX_BYTES, 2L)));
        assertEquals(177 + 2 * QrCodes.QUIET_ZONE_MODULES, QrCodes.matrix(fakeCode(QrCodes.MAX_BYTES, 2L)).getWidth());
        assertFalse(QrCodes.fits(fakeCode(QrCodes.MAX_BYTES + 1, 3L)));
    }

    @Test
    public void tooLongTextIsRejectedWithoutEncoding() {
        String tooLong = fakeCode(3000, 4L);
        assertFalse(QrCodes.fits(tooLong));
        try {
            QrCodes.matrix(tooLong);
            fail("слишком длинный текст должен отвергаться");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("3000"));
        }
    }

    @Test
    public void emptyNullAndNonAsciiAreRejected() {
        assertFalse(QrCodes.fits(null));
        assertFalse(QrCodes.fits(""));
        assertFalse(QrCodes.fits("MES2.код"));
        assertFalse(QrCodes.fits("MES2.\n"));
        assertTrue(QrCodes.fits("MES2.abc-_"));
    }

    @Test
    public void scaleIsWholeNumberOfPixelsPerModuleAndNeverBelowOne() {
        assertEquals(5, QrCodes.scaleFor(181, 1080));
        assertEquals(1, QrCodes.scaleFor(181, 181));
        assertEquals(1, QrCodes.scaleFor(181, 100));
        assertEquals(1, QrCodes.scaleFor(0, 0));
    }

    /** Матрица читается обратно считывателем zxing: то, что нарисовано, — это тот самый код. */
    @Test
    public void matrixDecodesBackToTheSameText() throws Exception {
        String code = fakeCode(2200, 5L);
        BitMatrix matrix = QrCodes.matrix(code);
        int scale = 4;
        int width = matrix.getWidth() * scale;
        int[] pixels = new int[width * width];
        for (int y = 0; y < width; y++) {
            for (int x = 0; x < width; x++) {
                pixels[y * width + x] = matrix.get(x / scale, y / scale) ? 0xFF000000 : 0xFFFFFFFF;
            }
        }
        LuminanceSource source = new RGBLuminanceSource(width, width, pixels);
        String decoded = new QRCodeReader()
                .decode(new BinaryBitmap(new HybridBinarizer(source)),
                        Collections.singletonMap(DecodeHintType.PURE_BARCODE, Boolean.TRUE))
                .getText();
        assertEquals(code, decoded);
    }
}
