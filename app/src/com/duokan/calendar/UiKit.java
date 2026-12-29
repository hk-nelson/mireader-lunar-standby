package com.duokan.calendar;

import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * 熄屏壁纸 App 的暗色 UI 构件（2026-12-29 正式版 v1.0.0 方案 B）。
 *
 * 设计依据：
 *   1. 对齐 ROM 真实风格 —— 暗底浅字、细线分隔、大留白、黑白反相选中态；
 *   2. e-ink 特性 —— 仅 16 级灰阶，不使用彩色；
 *      大面积纯白会高亮 + 残影，故选中值用浅灰底，只有主按钮才反白；
 *   3. M3 Lists 规范 —— 主文案 + 辅助文案分层，当前行右侧显示当前值。
 *
 * 全部用代码构建（App 没有 res 资源目录），不依赖任何图片素材。
 */
final class UiKit {

    // —— 灰阶（16 级墨水屏安全范围）——
    static final int BG          = 0xFF000000;
    static final int CARD        = 0xFF141414;
    static final int CHIP        = 0xFF262626;
    static final int INK_1       = 0xFFFFFFFF;   // 主文案
    static final int INK_2       = 0xFF9A9A9A;   // 辅助文案
    static final int INK_3       = 0xFF5E5E5E;   // 三级 / 分组标签
    static final int HAIRLINE    = 0xFF1C1C1C;   // 卡片内分割线
    static final int SELECTED    = 0xFFE8E8E8;   // 选中值底（浅灰，非纯白）
    static final int SELECTED_INK= 0xFF000000;

    private UiKit() {}

    /** 圆角矩形背景。 */
    static GradientDrawable round(int color, int radiusPx) {
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(color);
        gd.setCornerRadius(radiusPx);
        return gd;
    }

    /** 页面根容器：黑底，垂直布局。 */
    static LinearLayout page(Context c) {
        LinearLayout root = new LinearLayout(c);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);
        root.setPadding(dp(c, 24), dp(c, 26), dp(c, 24), dp(c, 18));
        return root;
    }

    /** 顶部大标题。 */
    static TextView title(Context c, String text) {
        TextView t = new TextView(c);
        t.setText(text);
        t.setTextSize(22);
        t.setTextColor(INK_1);
        t.setLetterSpacing(0.12f);
        t.setPadding(0, 0, 0, dp(c, 4));
        return t;
    }

    /** 分组小标签。 */
    static TextView section(Context c, String text) {
        TextView t = new TextView(c);
        t.setText(text);
        t.setTextSize(12);
        t.setTextColor(INK_3);
        t.setLetterSpacing(0.2f);
        t.setPadding(dp(c, 1), 0, 0, dp(c, 8));
        return t;
    }

    /** 卡片容器：深灰底 + 圆角，内部由调用方加行。 */
    static LinearLayout card(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setBackground(round(CARD, dp(c, 8)));
        return l;
    }

    /** 卡片内的一条细分隔线。 */
    static View divider(Context c) {
        View v = new View(c);
        v.setBackgroundColor(HAIRLINE);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, Math.max(1, dp(c, 0.5f)));
        v.setLayoutParams(p);
        return v;
    }

    /**
     * 一行列表项：图标 + 主文案 + 辅助文案 + 右侧当前值 + 箭头。
     *
     * @return 该行的容器
     */
    static LinearLayout item(Context c, String icon, String label, String support,
                            String value, boolean valueSelected) {
        LinearLayout row = new LinearLayout(c);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(c, 14), dp(c, 13), dp(c, 12), dp(c, 13));

        // 前置图标
        TextView lead = new TextView(c);
        lead.setText(icon);
        lead.setTextSize(15);
        lead.setTextColor(INK_2);
        lead.setGravity(Gravity.CENTER);
        lead.setBackground(round(CHIP, dp(c, 6)));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(c, 36), dp(c, 36));
        row.addView(lead, lp);

        // 主文案 + 辅助文案
        LinearLayout textBox = new LinearLayout(c);
        textBox.setOrientation(LinearLayout.VERTICAL);
        TextView lbl = new TextView(c);
        lbl.setText(label);
        lbl.setTextSize(16);
        lbl.setTextColor(INK_1);
        textBox.addView(lbl);
        if (support != null && support.length() > 0) {
            TextView sup = new TextView(c);
            sup.setText(support);
            sup.setTextSize(13);
            sup.setTextColor(INK_2);
            sup.setPadding(0, dp(c, 3), 0, 0);
            textBox.addView(sup);
        }
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        tp.leftMargin = dp(c, 13);
        row.addView(textBox, tp);

        // 右侧当前值
        TextView val = new TextView(c);
        val.setText(value);
        val.setTextSize(14);
        if (valueSelected) {
            val.setTextColor(SELECTED_INK);
            val.setBackground(round(SELECTED, dp(c, 5)));
        } else {
            val.setTextColor(INK_2);
            val.setBackground(round(CHIP, dp(c, 5)));
        }
        val.setPadding(dp(c, 10), dp(c, 5), dp(c, 10), dp(c, 5));
        LinearLayout.LayoutParams vp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        row.addView(val, vp);

        // 箭头
        TextView chev = new TextView(c);
        chev.setText("›");
        chev.setTextSize(17);
        chev.setTextColor(INK_3);
        chev.setPadding(dp(c, 4), 0, 0, 0);
        row.addView(chev);

        return row;
    }

    /**
     * 分段控件（壁纸种类用）。
     *
     * @return 容器；两个子 TextView 的索引分别是 0 / 1
     */
    static LinearLayout segmented(Context c, String[] labels, int selected) {
        LinearLayout seg = new LinearLayout(c);
        seg.setOrientation(LinearLayout.HORIZONTAL);
        seg.setBackground(round(CARD, dp(c, 8)));
        seg.setPadding(dp(c, 4), dp(c, 4), dp(c, 4), dp(c, 4));

        for (int i = 0; i < labels.length; i++) {
            TextView t = new TextView(c);
            t.setText(labels[i]);
            t.setTextSize(15);
            t.setGravity(Gravity.CENTER);
            boolean on = (i == selected);
            t.setTextColor(on ? INK_1 : INK_2);
            t.setBackground(on ? round(CHIP, dp(c, 6)) : null);
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                    0, dp(c, 42), 1f);
            t.setLayoutParams(p);
            seg.addView(t);
        }
        return seg;
    }

    /** 主按钮：反白。墨水屏上大面积纯白仅用于这一处。 */
    static TextView primaryButton(Context c, String text) {
        TextView t = new TextView(c);
        t.setText(text);
        t.setTextSize(16);
        t.setTextColor(0xFF000000);
        t.setBackground(round(INK_1, dp(c, 8)));
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(c, 16), dp(c, 13), dp(c, 16), dp(c, 13));
        return t;
    }

    /** 次按钮：描边。 */
    static TextView ghostButton(Context c, String text) {
        TextView t = new TextView(c);
        t.setText(text);
        t.setTextSize(16);
        t.setTextColor(INK_1);
        GradientDrawable gd = round(0x00000000, dp(c, 8));
        gd.setStroke(Math.max(1, dp(c, 0.5f)), 0xFF2B2B2B);
        t.setBackground(gd);
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(c, 16), dp(c, 13), dp(c, 16), dp(c, 13));
        return t;
    }

    /** 底部脚注。 */
    static TextView footnote(Context c, String text) {
        TextView t = new TextView(c);
        t.setText(text);
        t.setTextSize(12);
        t.setTextColor(INK_3);
        t.setPadding(dp(c, 1), dp(c, 10), dp(c, 1), 0);
        t.setLineSpacing(0, 1.25f);
        return t;
    }

    static int dp(Context c, float v) {
        return (int) (v * c.getResources().getDisplayMetrics().density + 0.5f);
    }
}
