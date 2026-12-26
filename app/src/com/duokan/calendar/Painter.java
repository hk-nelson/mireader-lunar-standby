package com.duokan.calendar;

/**
 * 平台无关的绘图接口。
 *
 * Android 端用 Canvas 实现，桌面验证端用 Java2D 实现。
 * 坐标一律为「基准坐标系」（758x1024），由实现负责映射到实际画布。
 */
public interface Painter {

    /** 水平对齐方式。 */
    enum Align {LEFT, CENTER, RIGHT}

    /**
     * 画文本。
     *
     * @param bx 基准 x
     * @param by 基准 y（文字**顶边**，与 Python 版 anchor="lt"/"rt"/"mt" 一致）
     * @param size 基准字号
     * @param bold 是否用中等字重
     * @param color 颜色
     * @param align 水平对齐
     */
    void text(float bx, float by, String s, float size, boolean bold, int color, Align align);

    /** 水平线。 */
    void rule(float bx0, float bx1, float by, int color, float w);

    /** 竖直线。 */
    void vline(float bx, float by0, float by1, int color);

    /** 实心矩形。 */
    void fillRect(float bx0, float by0, float bx1, float by1, int color);

    /** 描边矩形。 */
    void strokeRect(float bx0, float by0, float bx1, float by1, int color, float w);

    /** 实心圆角矩形。 */
    void fillRoundRect(float bx0, float by0, float bx1, float by1, float radius, int color);

    /** 描边圆。 */
    void strokeCircle(float bcx, float bcy, float r, int color, float w);

    /** 以基准坐标测量文字宽度。 */
    float measure(String s, float size, boolean bold);
}
