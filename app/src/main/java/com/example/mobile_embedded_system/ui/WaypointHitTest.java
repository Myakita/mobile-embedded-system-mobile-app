package com.example.mobile_embedded_system.ui;

/**
 * Попадание долгого нажатия по метке ориентира, считанное в пикселях экрана (чистая функция).
 * Метка рисуется битмапом {@link #ICON_PX} x {@link #ICON_PX} с нижним центром в точке ориентира,
 * поэтому её видимый центр на половину иконки выше спроецированной точки. Радиус попадания
 * привязан к размеру иконки (половина стороны), а не к метрам: метры на экране зависят от масштаба,
 * и на стандартном зуме радиус в метрах накрывал бы сотни метров вокруг метки.
 */
public final class WaypointHitTest {

    /** Сторона битмапа метки ориентира, px (см. MapFragment.createWaypointBitmap). */
    public static final int ICON_PX = 56;

    /** Радиус попадания, px: половина иконки. */
    public static final float HIT_RADIUS_PX = ICON_PX / 2f;

    private WaypointHitTest() {
    }

    /**
     * Индекс ближайшей метки, в которую попало нажатие, или -1, если нажатие вне всех меток
     * (тогда ставится новая цель).
     *
     * @param xs экранные X спроецированных точек ориентиров
     * @param ys экранные Y спроецированных точек ориентиров (низ иконки)
     */
    public static int nearestHit(float tapX, float tapY, float[] xs, float[] ys) {
        int best = -1;
        double bestDist = HIT_RADIUS_PX;
        for (int i = 0; i < xs.length; i++) {
            double dx = tapX - xs[i];
            double dy = tapY - (ys[i] - ICON_PX / 2f);
            double dist = Math.hypot(dx, dy);
            if (dist <= bestDist) {
                bestDist = dist;
                best = i;
            }
        }
        return best;
    }
}
