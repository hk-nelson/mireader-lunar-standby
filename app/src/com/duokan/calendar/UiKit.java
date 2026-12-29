package com.duokan.calendar;

import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * 熄屏壁纸 App 的浅色 UI 构件（2026-12-29 正式版 v1.0.0 方案 B）。
 *
 * 设计依据：
 *   1. 对齐 ROM 真实风格 —— 白底黑字、细线分隔、大留白、浅灰选中态；
 *   2. e-ink 特性 —— 仅 16 级灰阶，不使用彩色；
 *      页面大面积白底是 e-ink 上最省电、最清晰的形态；
 *      反相（黑底白字）只留给真正的主操作按钮；
 *   3. M3 Lists 规范 —— 主文案 + 辅助文案分层，当前行右侧显示当前值。
 *
 * 全部用代码构建（App 没有 res 资源目录），不依赖任何图片素材。
 */
final class UiKit {

    // —— 灰阶（16 级墨水屏安全范围）——
    //
    // ★ 2026-12-29 实机后由暗底改白底。
    //   暗底在 e-ink 上其实更费电（背光类墨水屏需刷白），
    //   白底黑字是墨水屏最省电也最清晰的形态。
    static final int BG          = 0xFFFFFFFF;   // 页面底（纯白）
    static final int CARD        = 0xFFFFFFFF;   // 卡片底（同页底，靠分割线分区）
    static final int CHIP        = 0xFFF0F0F0;   // 芯片 / 未选中值底（极浅灰）
    static final int INK_1       = 0xFF1A1A1A;   // 主文案（近黑）
    static final int INK_2       = 0xFF6B6B6B;   // 辅助文案（中灰）
    static final int INK_3       = 0xFF9E9E9E;   // 三级 / 分组标签（浅灰）
    static final int HAIRLINE    = 0xFFE4E4E4;   // 分割线
    static final int SELECTED    = 0xFFE0E0E0;   // 选中值底（浅灰）
    static final int SELECTED_INK= 0xFF000000;   // 选中值文字（纯黑）
    static final int PREVIEW_BOX = 0xFF1A1A1A;   // 预览占位底（内容区，保持深色）
    static final int INVERSE_BG  = 0xFF1A1A1A;   // 主按钮底（黑）
    static final int INVERSE_INK = 0xFFFFFFFF;   // 主按钮字（白）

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

    /**
     * 卡片容器。
     *
     * ★ 白底版本：卡片底与页面底同色（纯白），
     *   分区靠内部的细分隔线实现 —— 这是 Android Settings 的做法，
     *   也避免在 e-ink 上出现多余的灰块和反光。
     */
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
     * ★ 2026-12-29 按 Android 官方 Settings 规范优化：
     *   1. 图标用「浅灰圆角底 + 中灰符号」——
     *      白底页面上没有底色会让图标看起来是脏点；
     *   2. 右侧当前值：选中态用浅灰底 + 纯黑字（比页面底略深，有层次）；
     *      未选中（可点击进入）用极浅灰底 + 中灰字；
     *   3. 箭头用浅灰，与主文案拉开层级，不抢视线；
     *   4. 行内边距 14/13dp，保证 e-ink 上 42dp+ 的可点区域。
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
     * ★ 2026-12-29 白底优化：
     *   容器底改极浅灰（F0F0F0），选中项底改纯白 + 中灰描边，
     *   形成「浮起」的经典分段控件观感 —— 白底页面上若容器也是白色，
     *   分段控件会整个消失。
     *
     * @return 容器；两个子 TextView 的索引分别是 0 / 1
     */
    static LinearLayout segmented(Context c, String[] labels, int selected) {
        LinearLayout seg = new LinearLayout(c);
        seg.setOrientation(LinearLayout.HORIZONTAL);
        seg.setBackground(round(CHIP, dp(c, 10)));
        seg.setPadding(dp(c, 4), dp(c, 4), dp(c, 4), dp(c, 4));

        for (int i = 0; i < labels.length; i++) {
            TextView t = new TextView(c);
            t.setText(labels[i]);
            t.setTextSize(15);
            t.setGravity(Gravity.CENTER);
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                    0, dp(c, 42), 1f);
            t.setLayoutParams(p);
            seg.addView(t);
        }
        applySegmentState(c, segChildren(seg), selected);
        return seg;
    }

    /** 取容器里的子 TextView（分段控件用）。 */
    private static TextView[] segChildren(LinearLayout seg) {
        int n = seg.getChildCount();
        TextView[] out = new TextView[n];
        for (int i = 0; i < n; i++) {
            out[i] = (TextView) seg.getChildAt(i);
        }
        return out;
    }

    /**
     * 应用分段控件的选中态。
     *
     * ★ 2026-12-29 白底优化后新增：
     *   选中项 = 纯白底 + 浅灰描边（浮起观感），
     *   未选中 = 透明（透出容器的极浅灰底）。
     *   抽成方法是为了让 StatusActivity 的状态刷新
     *   和首次构建用同一套规则，避免两处不一致。
     */
    static void applySegmentState(Context c, TextView[] segs, int selected) {
        for (int i = 0; i < segs.length; i++) {
            TextView t = segs[i];
            if (t == null) continue;
            boolean on = (i == selected);
            t.setTextColor(on ? INK_1 : INK_2);
            if (on) {
                GradientDrawable gd = round(BG, dp(c, 7));
                gd.setStroke(Math.max(1, dp(c, 0.5f)), 0xFFDCDCDC);
                t.setBackground(gd);
            } else {
                t.setBackground(null);
            }
        }
    }

    /**
     * 主按钮：反相（黑底白字）。
     *
     * ★ 全页唯一的反相元素 —— e-ink 上大面积纯黑会拖慢翻页刷新，
     *   所以反相只给真正的主操作。
     */
    static TextView primaryButton(Context c, String text) {
        TextView t = new TextView(c);
        t.setText(text);
        t.setTextSize(16);
        t.setTextColor(INVERSE_INK);
        t.setBackground(round(INVERSE_BG, dp(c, 8)));
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(c, 16), dp(c, 13), dp(c, 16), dp(c, 13));
        return t;
    }

    /**
     * 次按钮：浅灰底 + 深色字。
     *
     * ★ 2026-12-29 老大要求「按钮加背景色」——
     *   原来这里是纯描边（透明底），在白底页面上几乎看不出是按钮。
     *   改成浅灰实底，与主按钮形成明确的层级差异
     *   （主=黑底白字 / 次=浅灰底黑字）。
     */
    static TextView ghostButton(Context c, String text) {
        TextView t = new TextView(c);
        t.setText(text);
        t.setTextSize(16);
        t.setTextColor(INK_1);
        t.setBackground(round(CHIP, dp(c, 8)));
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
